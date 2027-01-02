package com.blazify.desktop.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.awt.Desktop
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.StandardProtocolFamily
import java.net.URI
import java.net.UnixDomainSocketAddress
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SocketChannel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pookify Project (C) 2026
 * Licensed under GPL-3.0
 */

/**
 * Telling the chat app what you're listening to.
 *
 * It talks to the client already running on this machine rather than to any
 * server — a named pipe on Windows, a socket in the runtime directory on Linux.
 * That means no account, no token and no login here: if the client is open the
 * presence appears, and if it isn't, nothing happens and nothing is sent
 * anywhere.
 *
 * Off by default. Announcing what somebody is listening to, to everyone who can
 * see them, is not a thing to switch on for them.
 */
object Presence {

    /** Target platform for Discord clickable links and listen button. */
    enum class Platform(val id: String, val label: String, val buttonLabel: String) {
        Pookify("pookify", "Get + Play Pookify", "Get Pookify"),
        YtMusic("ytmusic", "YouTube Music", "Listen on YouTube Music"),
        Spotify("spotify", "Spotify", "Listen on Spotify"),
        Both("both", "YouTube Music + Spotify", "Listen on YouTube Music"),
        AppleMusic("applemusic", "Apple Music", "Listen on Apple Music"),
        ;

        companion object {
            fun fromId(id: String?): Platform =
                entries.firstOrNull { it.id == id?.trim()?.lowercase() } ?: Pookify
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val ipcMutex = Mutex()
    private val store = File(Store.folder, "presence")
    private val spotifyStore = File(Store.folder, "spotify_tracks")
    private val json = Json { ignoreUnknownKeys = true }
    private val appleMusicCache = ConcurrentHashMap<String, String>()
    private val spotifyById = ConcurrentHashMap<String, String>()
    private val spotifyByMeta = ConcurrentHashMap<String, String>()
    private val spotifyLookupAttempted = ConcurrentHashMap.newKeySet<String>()
    private val spotifySaveQueued = AtomicBoolean(false)
    private val SPOTIFY_ID_REGEX = Regex("""^[A-Za-z0-9]{22}$""")
    private val SPOTIFY_LINK_REGEX = Regex("""open\.spotify\.com/(?:intl-[a-z-]+/)?track/([A-Za-z0-9]{22})""")
    private val JUNK_SUFFIX =
        Regex("""\s*(?:\[(?:[^\[\]]*(?:lyrics?|official|video|audio|hd|4k|hq|mv|x)[^\[\]]*)]|\((?:[^()]*(?:lyrics?|official|video|audio|visualizer|hd|4k|hq|mv)[^()]*)\))""", RegexOption.IGNORE_CASE)

    /**
     * The application this presence belongs to.
     *
     * Editable because the name and artwork shown beside the song come from
     * whichever application id is used, and somebody running their own build
     * may well want their own.
     */
    var appId by mutableStateOf("1587907210414129346")
        private set

    var enabled by mutableStateOf(false)
        private set

    /** Whether the album cover is sent along with the names. */
    var showArtwork by mutableStateOf(true)
        private set

    /** Whether a link back to the song is offered as a button. */
    var showLink by mutableStateOf(true)
        private set

    /** Selected platform for Discord clickable track/artist/cover/button links. */
    var platform by mutableStateOf(Platform.Pookify)
        private set

    /** Whether to keep showing Paused status instead of clearing when paused. */
    var showWhenPaused by mutableStateOf(false)
        private set

    var connected by mutableStateOf(false)
        private set
    var trouble by mutableStateOf<String?>(null)
        private set

    private var pipe: AutoCloseable? = null
    private var channel: SocketChannel? = null
    private var windowsPipe: RandomAccessFile? = null
    private var watchdogJob: Job? = null

    @Volatile private var lastTrack: Track? = null
    @Volatile private var lastPlaying: Boolean = false
    @Volatile private var lastPositionSeconds: Double = 0.0
    @Volatile private var lastUpdatedAtMs: Long = 0L

    init {
        runCatching {
            if (!store.exists()) return@runCatching
            val lines = store.readLines()
            enabled = lines.getOrNull(0) == "true"
            appId = lines.getOrNull(1)?.takeIf { it.isNotBlank() } ?: appId
            showArtwork = lines.getOrNull(2) != "false"
            showLink = lines.getOrNull(3) != "false"
            platform = Platform.fromId(lines.getOrNull(4))
            showWhenPaused = lines.getOrNull(5) == "true"
        }
        runCatching {
            if (!spotifyStore.exists()) return@runCatching
            spotifyStore.readLines().forEach { line ->
                val parts = line.split('\t')
                if (parts.size >= 3 && SPOTIFY_ID_REGEX.matches(parts[1])) {
                    spotifyById[parts[0]] = parts[1]
                    if (parts[2].isNotBlank()) spotifyByMeta[parts[2]] = parts[1]
                }
            }
        }
        if (enabled) {
            scope.launch {
                ipcMutex.withLock {
                    open()
                }
            }
            startWatchdog()
        }
    }

    private fun startWatchdog() {
        watchdogJob?.cancel()
        watchdogJob = scope.launch {
            while (isActive && enabled) {
                delay(8_000L)
                if (!isActive || !enabled) break
                if (!connected) {
                    var reconnected = false
                    ipcMutex.withLock {
                        if (enabled && !connected && open()) {
                            reconnected = true
                        }
                    }
                    if (reconnected) {
                        refreshCurrent()
                    }
                }
            }
        }
    }

    private fun normalizeMetaKey(artist: String, title: String): String =
        cleanSpotifyQuery(artist, title).lowercase().replace(Regex("""[^a-z0-9\p{L}]+"""), " ").trim()

    fun rememberSpotifyTrack(songId: String, spotifyId: String, title: String, artist: String) {
        val cleanId = spotifyId.trim()
        if (songId.isBlank() || !SPOTIFY_ID_REGEX.matches(cleanId)) return
        spotifyById[songId] = cleanId
        val key = normalizeMetaKey(artist, title)
        if (key.isNotBlank()) spotifyByMeta[key] = cleanId
        SpotifyTrackCache.put(songId, cleanId, title, artist)
        if (!spotifySaveQueued.compareAndSet(false, true)) return
        scope.launch {
            spotifySaveQueued.set(false)
            runCatching {
                val lines = spotifyById.entries.take(2000).map { (sid, sp) ->
                    val k = if (sid == songId) key else spotifyByMeta.entries.firstOrNull { it.value == sp }?.key.orEmpty()
                    "$sid\t$sp\t$k"
                }
                spotifyStore.writeText(lines.joinToString("\n"))
            }
        }
    }

    fun cachedSpotifyId(track: Track): String? {
        SpotifyTrackCache.get(track.id, track.artist, track.title)?.spotifyId
            ?.takeIf { it.length == 22 }
            ?.let { return it }
        spotifyById[track.id]?.let { return it }
        val key = normalizeMetaKey(track.artist, track.title)
        return if (key.isNotBlank()) spotifyByMeta[key] else null
    }

    fun spotifyUrlFor(track: Track): String =
        cachedSpotifyId(track)?.let { "https://open.spotify.com/track/$it" }
            ?: spotifySearchUrl(track.artist, track.title)

    fun openOnSpotify(track: Track) {
        val existing = cachedSpotifyId(track)
        if (existing != null) {
            runCatching { Desktop.getDesktop().browse(URI("https://open.spotify.com/track/$existing")) }
            return
        }
        scope.launch {
            val resolved = resolveSpotifyTrackId(track)
            val url = resolved?.let { "https://open.spotify.com/track/$it" } ?: spotifySearchUrl(track.artist, track.title)
            runCatching { Desktop.getDesktop().browse(URI(url)) }
            if (resolved != null && lastTrack?.id == track.id) refreshCurrent()
        }
    }

    private fun resolveSpotifyTrackId(track: Track): String? {
        if (track.id.isBlank() || track.title.isBlank()) return null
        cachedSpotifyId(track)?.let { return it }
        if (!spotifyLookupAttempted.add(track.id)) return null

        val cleanTitle = track.title.replace(JUNK_SUFFIX, "").trim().ifBlank { track.title }
        val cleanArtist = track.artist.replace(Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE), "").trim()

        val mbId = runCatching {
            val q = buildString {
                append("recording:\"").append(cleanTitle.replace("\"", "")).append('"')
                if (cleanArtist.isNotBlank()) append(" AND artist:\"").append(cleanArtist.replace("\"", "")).append('"')
            }
            val body = httpGetJson("https://musicbrainz.org/ws/2/recording?query=${URLEncoder.encode(q, Charsets.UTF_8.name())}&inc=url-rels&fmt=json&limit=4")
            body?.let { SPOTIFY_LINK_REGEX.find(it)?.groupValues?.getOrNull(1) }
        }.getOrNull()
        if (mbId != null) {
            rememberSpotifyTrack(track.id, mbId, cleanTitle, cleanArtist)
            return mbId
        }

        val wdId = runCatching {
            val sBody = httpGetJson("https://www.wikidata.org/w/api.php?action=wbsearchentities&search=${URLEncoder.encode(cleanTitle, Charsets.UTF_8.name())}&language=en&format=json&limit=6")
                ?: return@runCatching null
            val arr = json.parseToJsonElement(sBody).jsonObject["search"]?.jsonArray ?: return@runCatching null
            val firstArtist = cleanArtist.split(",", "&", "feat.", "ft.").firstOrNull()?.trim()?.lowercase().orEmpty()
            val qids = arr.mapNotNull { elem ->
                val obj = elem.jsonObject
                val qid = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val desc = obj["description"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
                val label = obj["label"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
                val looksMusic = desc.contains("song") || desc.contains("single") || desc.contains("track") ||
                    (firstArtist.isNotBlank() && desc.contains(firstArtist))
                if (looksMusic && label.contains(cleanTitle.lowercase().take(12))) qid else null
            }
            if (qids.isEmpty()) return@runCatching null
            val eBody = httpGetJson("https://www.wikidata.org/w/api.php?action=wbgetentities&ids=${qids.joinToString("|")}&props=claims&format=json")
                ?: return@runCatching null
            val ents = json.parseToJsonElement(eBody).jsonObject["entities"]?.jsonObject ?: return@runCatching null
            for (qid in qids) {
                val p2207 = ents[qid]?.jsonObject?.get("claims")?.jsonObject?.get("P2207")?.jsonArray ?: continue
                val raw = p2207.firstOrNull()?.jsonObject?.get("mainsnak")?.jsonObject
                    ?.get("datavalue")?.jsonObject?.get("value")?.jsonPrimitive?.contentOrNull
                if (raw != null && SPOTIFY_ID_REGEX.matches(raw)) return@runCatching raw
            }
            null
        }.getOrNull()
        if (wdId != null) {
            rememberSpotifyTrack(track.id, wdId, cleanTitle, cleanArtist)
            return wdId
        }
        return null
    }

    private fun httpGetJson(url: String): String? = runCatching {
        val conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 5000
            readTimeout = 6000
            setRequestProperty("User-Agent", "Pookify/0.0.10 (https://github.com/yukinaizanami/Pookify)")
            setRequestProperty("Accept", "application/json")
        }
        if (conn.responseCode in 200..299) conn.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8) else null
    }.getOrNull()

    private fun save() {
        runCatching {
            store.writeText(
                listOf(
                    enabled.toString(),
                    appId,
                    showArtwork.toString(),
                    showLink.toString(),
                    platform.id,
                    showWhenPaused.toString(),
                ).joinToString("\n"),
            )
        }
    }

    fun choose(value: Boolean) {
        enabled = value
        save()
        if (value) {
            startWatchdog()
            scope.launch {
                val opened = ipcMutex.withLock { open() }
                if (opened) refreshCurrent()
            }
        } else {
            watchdogJob?.cancel()
            watchdogJob = null
            trouble = null
            scope.launch {
                ipcMutex.withLock {
                    if (connected) {
                        send(buildJsonObject { put("pid", handle()) })
                    }
                    close()
                }
            }
        }
    }

    fun shutdown() {
        enabled = false
        watchdogJob?.cancel()
        watchdogJob = null
        runCatching {
            if (connected) {
                send(buildJsonObject { put("pid", handle()) })
            }
            close()
        }
        runCatching { scope.cancel() }
    }

    fun chooseAppId(value: String) {
        appId = value.trim()
        save()
        if (enabled) {
            scope.launch {
                val reopened = ipcMutex.withLock {
                    close()
                    open()
                }
                if (reopened) refreshCurrent()
            }
        }
    }

    fun chooseArtwork(value: Boolean) {
        showArtwork = value
        save()
        refreshCurrent()
    }

    fun chooseLink(value: Boolean) {
        showLink = value
        save()
        refreshCurrent()
    }

    fun choosePlatform(value: Platform) {
        platform = value
        save()
        refreshCurrent()
    }

    fun chooseShowWhenPaused(value: Boolean) {
        showWhenPaused = value
        save()
        if (!value && !lastPlaying) {
            scope.launch {
                ipcMutex.withLock {
                    if (connected) send(buildJsonObject { put("pid", handle()) })
                }
            }
        } else {
            refreshCurrent()
        }
    }

    private fun refreshCurrent() {
        val track = lastTrack ?: return
        val elapsed = if (lastPlaying && lastUpdatedAtMs > 0L) {
            (System.currentTimeMillis() - lastUpdatedAtMs).coerceAtLeast(0L) / 1000.0
        } else {
            0.0
        }
        show(track, lastPlaying, lastPositionSeconds + elapsed)
    }

    // ── the pipe ─────────────────────────────────────────────────────────────

    /**
     * Where the client listens.
     *
     * Up to ten of them can be open at once, numbered — the first that answers
     * is the one to use. On Linux the directory depends on how the client was
     * installed, which is why several are tried rather than one.
     */
    private fun candidates(): List<String> {
        val windows = System.getProperty("os.name").orEmpty().startsWith("Windows", true)
        if (windows) return (0..9).map { """\\.\pipe\discord-ipc-$it""" }

        val roots = listOfNotNull(
            System.getenv("XDG_RUNTIME_DIR"),
            System.getenv("TMPDIR"),
            "/tmp",
        ).distinct()
        // Flatpak and Snap put the socket a level or two deeper.
        val nests = listOf("", "app/com.discordapp.Discord/", "snap.discord/")
        return roots.flatMap { root ->
            nests.flatMap { nest -> (0..9).map { "$root/$nest" + "discord-ipc-$it" } }
        }
    }

    private fun open(): Boolean {
        if (connected) return true
        val windows = System.getProperty("os.name").orEmpty().startsWith("Windows", true)

        for (path in candidates()) {
            val opened = runCatching {
                if (windows) {
                    if (!File(path).exists()) return@runCatching false
                    windowsPipe = RandomAccessFile(path, "rw")
                    true
                } else {
                    val file = File(path)
                    if (!file.exists()) return@runCatching false
                    channel = SocketChannel.open(StandardProtocolFamily.UNIX).apply {
                        connect(UnixDomainSocketAddress.of(file.toPath()))
                    }
                    true
                }
            }.getOrDefault(false)

            if (opened) {
                // Say hello, or every frame after this is ignored.
                val hello = buildJsonObject {
                    put("v", 1)
                    put("client_id", appId)
                }
                if (write(0, hello.toString())) {
                    connected = true
                    trouble = null
                    return true
                }
                close()
            }
        }
        trouble = "No running Discord found on this computer."
        return false
    }

    private fun close() {
        runCatching { channel?.close() }
        runCatching { windowsPipe?.close() }
        runCatching { pipe?.close() }
        channel = null
        windowsPipe = null
        pipe = null
        connected = false
    }

    /**
     * One frame: an opcode, a length, then the JSON.
     *
     * Both numbers are little-endian regardless of the machine, because the
     * client on the other end decided that and it is not ours to argue with.
     */
    private fun write(opcode: Int, body: String): Boolean = runCatching {
        val payload = body.toByteArray(Charsets.UTF_8)
        val frame = ByteBuffer.allocate(8 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
        frame.putInt(opcode)
        frame.putInt(payload.size)
        frame.put(payload)
        frame.flip()

        val out = windowsPipe
        if (out != null) {
            out.write(frame.array())
        } else {
            val socket = channel ?: return@runCatching false
            while (frame.hasRemaining()) socket.write(frame)
        }
        true
    }.getOrElse {
        close()
        false
    }

    // ── what it says ─────────────────────────────────────────────────────────

    /**
     * Show a song, or clear the presence when there isn't one.
     *
     * The end time is sent rather than a countdown, so the client does the
     * ticking — a message per second to say the same song is still playing
     * would be a message per second.
     */
    fun show(track: Track?, playing: Boolean, positionSeconds: Double) {
        lastTrack = track
        lastPlaying = playing
        lastPositionSeconds = positionSeconds
        lastUpdatedAtMs = System.currentTimeMillis()
        if (!enabled) return
        scope.launch {
            ipcMutex.withLock {
                if (!enabled) return@withLock
                if (!connected && !open()) return@withLock

                // Re-read the latest desired state after acquiring the lock so rapid
                // play/pause/seek transitions never send stale packets out of order.
                val currentTrack = lastTrack
                val currentPlaying = lastPlaying
                val currentPos = lastPositionSeconds

                val payload = if (currentTrack == null || (!currentPlaying && !showWhenPaused)) {
                    buildJsonObject { put("pid", handle()) }
                } else {
                    val cachedApple = appleMusicCache[currentTrack.id]
                    val activity = buildActivityJson(
                        track = currentTrack,
                        positionSeconds = currentPos,
                        playing = currentPlaying,
                        platform = platform,
                        showArtwork = showArtwork,
                        showLink = showLink,
                        appleMusicUrl = cachedApple,
                    )
                    buildJsonObject {
                        put("pid", handle())
                        put("activity", activity)
                    }
                }

                // If Discord restarted since the last packet, write() closes the stale pipe;
                // immediately reopen once and retry so the update isn't dropped.
                if (!send(payload) && open()) {
                    send(payload)
                }
            }

            if (track != null && playing && enabled &&
                ((platform == Platform.AppleMusic && appleMusicCache[track.id] == null) ||
                    ((platform == Platform.Spotify || platform == Platform.Both) && cachedSpotifyId(track) == null))
            ) {
                val resolvedApple = if (platform == Platform.AppleMusic && appleMusicCache[track.id] == null) resolveAppleMusicUrl(track) else appleMusicCache[track.id]
                val resolvedSpotify = if (platform == Platform.Spotify || platform == Platform.Both) {
                    SpotifyTrackCache.resolveSpotifyTrackId(track.id, track.artist, track.title)
                } else null
                if ((resolvedApple != null || resolvedSpotify != null) && enabled && lastTrack?.id == track.id && lastPlaying) {
                    ipcMutex.withLock {
                        if (!enabled || lastTrack?.id != track.id || !lastPlaying) return@withLock
                        val elapsed = if (lastUpdatedAtMs > 0L) {
                            (System.currentTimeMillis() - lastUpdatedAtMs).coerceAtLeast(0L) / 1000.0
                        } else {
                            0.0
                        }
                        val refreshed = buildActivityJson(
                            track = track,
                            positionSeconds = lastPositionSeconds + elapsed,
                            playing = true,
                            platform = platform,
                            showArtwork = showArtwork,
                            showLink = showLink,
                            appleMusicUrl = resolvedApple,
                        )
                        val refreshPayload = buildJsonObject {
                            put("pid", handle())
                            put("activity", refreshed)
                        }
                        if (!send(refreshPayload) && open()) {
                            send(refreshPayload)
                        }
                    }
                }
            }
        }
    }

    private fun cleanSpotifyQuery(artist: String, title: String): String {
        val cleanArtist = artist.replace(Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE), "").trim()
        val cleanTitle = title.replace(JUNK_SUFFIX, "").trim()
        return "$cleanArtist $cleanTitle".trim().ifEmpty { title.ifBlank { cleanArtist } }
    }

    private fun spotifySearchUrl(artist: String, title: String): String {
        val encodedPath = URLEncoder.encode(cleanSpotifyQuery(artist, title), Charsets.UTF_8.name()).replace("+", "%20")
        return "https://open.spotify.com/search/$encodedPath"
    }

    /**
     * Builds a Spotify-style Listening Discord activity payload with clickable
     * song (`details_url`), artist (`state_url`), artwork (`large_url`), button,
     * and `status_display_type = 2`.
     */
    internal fun buildActivityJson(
        track: Track,
        positionSeconds: Double,
        playing: Boolean = true,
        platform: Platform = Platform.YtMusic,
        showArtwork: Boolean = true,
        showLink: Boolean = true,
        appleMusicUrl: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): JsonObject {
        val baseArtist = track.artist.take(128).ifBlank { "Unknown artist" }
        val artistText = if (playing) baseArtist else "Paused • $baseArtist"
        val cleanQuery = cleanSpotifyQuery(track.artist, track.title)
        val encodedQuery = URLEncoder.encode(cleanQuery, Charsets.UTF_8.name())
        val encodedArtist = URLEncoder.encode(
            track.artist.trim().ifEmpty { track.title },
            Charsets.UTF_8.name(),
        )
        val ytUrl = if (!LocalMusic.isLocal(track.id) && track.id.isNotBlank() && track.stream == null) {
            "https://music.youtube.com/watch?v=${track.id}"
        } else {
            "https://music.youtube.com/search?q=$encodedQuery"
        }
        val spotifySearch = spotifyUrlFor(track)
        val pookifyPlayUrl = buildPookifyPlayUrl(
            videoId = track.id.takeIf { !LocalMusic.isLocal(it) && it.length == 11 && track.stream == null },
            query = cleanQuery,
            title = track.title.trim(),
            artist = track.artist.trim(),
        )
        val primaryTargetUrl = when (platform) {
            Platform.Pookify -> pookifyPlayUrl
            Platform.Spotify -> spotifySearch
            Platform.AppleMusic -> appleMusicUrl?.takeIf { it.startsWith("https://") }
                ?: "https://music.apple.com/search?term=$encodedQuery"
            Platform.YtMusic, Platform.Both -> ytUrl
        }
        val artistTargetUrl = when (platform) {
            Platform.Spotify -> spotifySearchUrl(track.artist.ifBlank { track.title }, "")
            Platform.AppleMusic -> "https://music.apple.com/search?term=$encodedArtist"
            Platform.Pookify, Platform.YtMusic, Platform.Both -> "https://music.youtube.com/search?q=$encodedArtist"
        }

        return buildJsonObject {
            // Type 2 is "Listening to", with status_display_type = 2 for Spotify-like status title.
            put("type", 2)
            put("name", "Pookify")
            put("status_display_type", 2)
            put("details", track.title.take(128))
            put("details_url", primaryTargetUrl)
            put("state", artistText)
            put("state_url", artistTargetUrl)

            if (playing) {
                track.durationSeconds?.takeIf { it > 0 }?.let { length ->
                    put(
                        "timestamps",
                        buildJsonObject {
                            put("start", nowMs - (positionSeconds * 1000).toLong())
                            put("end", nowMs + ((length - positionSeconds) * 1000).toLong())
                        },
                    )
                }
            }

            if (showArtwork) {
                val safeThumb = track.thumbnail
                    ?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                    ?: "pookify"
                put(
                    "assets",
                    buildJsonObject {
                        put("large_image", safeThumb)
                        put("large_text", track.title.take(128))
                        put("large_url", primaryTargetUrl)
                    },
                )
            }

            if (showLink) {
                put(
                    "buttons",
                    buildJsonArray {
                        if (platform == Platform.Pookify) {
                            add(
                                buildJsonObject {
                                    put("label", "Get Pookify")
                                    put("url", "https://yukinaizanami.github.io/pookify")
                                },
                            )
                            add(
                                buildJsonObject {
                                    put("label", "Play on Pookify")
                                    put("url", pookifyPlayUrl)
                                },
                            )
                        } else if (platform == Platform.Both) {
                            add(
                                buildJsonObject {
                                    put("label", platform.buttonLabel)
                                    put("url", primaryTargetUrl)
                                },
                            )
                            add(
                                buildJsonObject {
                                    put("label", "Listen on Spotify")
                                    put("url", spotifySearch)
                                },
                            )
                        } else {
                            add(
                                buildJsonObject {
                                    put("label", platform.buttonLabel)
                                    put("url", primaryTargetUrl)
                                },
                            )
                            add(
                                buildJsonObject {
                                    put("label", "Play on Pookify")
                                    put("url", pookifyPlayUrl)
                                },
                            )
                        }
                    },
                )
            }
        }
    }

    /**
     * Resolves and caches a direct Apple Music track URL (`https://music.apple.com/...`)
     * via the public iTunes Search API so Apple Music links redirect straight to the song.
     */
    private fun resolveAppleMusicUrl(track: Track): String? {
        if (track.id.isBlank() || track.title.isBlank()) return null
        appleMusicCache[track.id]?.let { return it }
        return runCatching {
            val query = URLEncoder.encode("${track.artist} ${track.title}".trim(), Charsets.UTF_8.name())
            val connection = (URI("https://itunes.apple.com/search?term=$query&entity=song&limit=1").toURL().openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 8000
                readTimeout = 8000
                setRequestProperty("User-Agent", "Pookify/1.0")
                setRequestProperty("Accept", "application/json")
            }
            val body = connection.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)
            val parsed = json.decodeFromString<ITunesSearchResponse>(body)
            val url = parsed.results.firstOrNull()?.trackViewUrl
                ?.takeIf { it.startsWith("https://music.apple.com/") }
                ?: return null
            appleMusicCache[track.id] = url
            url
        }.getOrNull()
    }

    @Serializable
    private data class ITunesSearchResponse(
        val results: List<ITunesTrack> = emptyList(),
    )

    @Serializable
    private data class ITunesTrack(
        val trackViewUrl: String? = null,
    )

    private fun buildPookifyPlayUrl(
        videoId: String?,
        query: String,
        title: String,
        artist: String,
    ): String {
        val encTitle = URLEncoder.encode(title.take(100), Charsets.UTF_8.name())
        val encArtist = URLEncoder.encode(artist.take(80), Charsets.UTF_8.name())
        val url = if (videoId != null) {
            "https://yukinaizanami.github.io/pookify/play.html?v=$videoId&t=$encTitle&a=$encArtist"
        } else {
            val encQuery = URLEncoder.encode(query.take(100), Charsets.UTF_8.name())
            "https://yukinaizanami.github.io/pookify/play.html?q=$encQuery&t=$encTitle&a=$encArtist"
        }
        return if (url.length <= 512) {
            url
        } else if (videoId != null) {
            "https://yukinaizanami.github.io/pookify/play.html?v=$videoId"
        } else {
            "https://yukinaizanami.github.io/pookify/play.html?q=${URLEncoder.encode(query.take(100), Charsets.UTF_8.name())}"
        }
    }

    private fun send(args: JsonObject): Boolean {
        val frame = buildJsonObject {
            put("cmd", "SET_ACTIVITY")
            put("args", args)
            put("nonce", java.util.UUID.randomUUID().toString())
        }
        return write(1, frame.toString())
    }

    private fun handle(): Int = runCatching {
        ProcessHandle.current().pid().toInt()
    }.getOrDefault(0)
}

private fun kotlinx.serialization.json.JsonObjectBuilder.put(key: String, value: Int) {
    put(key, JsonPrimitive(value))
}

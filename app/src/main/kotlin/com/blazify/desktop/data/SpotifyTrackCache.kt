package com.blazify.desktop.data

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pookify Project (C) 2026
 * Licensed under GPL-3.0
 *
 * Persistent multi-source Spotify Track ID & canonical metadata cache/recognizer:
 *  1. Checks local cache + normalized artist/title index (populated from Spotify playlist imports,
 *     Shazam acoustic recognition, or manual user linking)
 *  2. Queries MusicBrainz recording URL relations (`open.spotify.com/track/<id>`)
 *  3. Falls back to Wikidata P2207 Spotify track ID property
 *  4. Normalizes official track metadata & direct Apple Music link via iTunes Search
 *  5. Resolves official Spotify track title via Spotify's public oEmbed endpoint
 */
object SpotifyTrackCache {

    @Serializable
    data class Entry(
        val spotifyId: String = "",
        val spotifyName: String = "",
        val artists: String = "",
        val appleMusicUrl: String = "",
    )

    private const val FILE_NAME = "spotify_tracks.json"
    private const val LEGACY_FILE_NAME = "spotify_tracks"
    private const val MAX_ENTRIES = 2000

    private val TRACK_LINK =
        Regex("""(?:open\.spotify\.com/(?:intl-[a-z-]+/)?track/|spotify:track:)([A-Za-z0-9]{22})""")
    private val BARE_ID = Regex("""^[A-Za-z0-9]{22}$""")
    private val JUNK_SUFFIX =
        Regex(
            """\s*(?:\[(?:[^\[\]]*(?:lyrics?|official|video|audio|hd|4k|hq|mv|x)[^\[\]]*)]|\((?:[^()]*(?:lyrics?|official|video|audio|visualizer|hd|4k|hq|mv)[^()]*)\))""",
            RegexOption.IGNORE_CASE,
        )

    private val json = Json { ignoreUnknownKeys = true }
    private val client by lazy {
        HttpClient(OkHttp) {
            install(HttpTimeout) {
                requestTimeoutMillis = 6_000L
                connectTimeoutMillis = 4_000L
                socketTimeoutMillis = 6_000L
            }
            expectSuccess = false
        }
    }

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val memory = ConcurrentHashMap<String, Entry>()
    private val normalizedIndex = ConcurrentHashMap<String, Entry>()
    private val spotifyLookupAttempted = ConcurrentHashMap.newKeySet<String>()
    private val persistQueued = AtomicBoolean(false)
    private val mbMutex = Mutex()
    @Volatile
    private var lastMbRequestMs = 0L

    @Volatile
    private var loaded = false

    fun init() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            loaded = true
            runCatching {
                val jsonFile = File(Store.folder, FILE_NAME)
                if (jsonFile.exists()) {
                    val decoded = json.decodeFromString<Map<String, Entry>>(jsonFile.readText())
                    memory.putAll(decoded)
                    decoded.values.forEach(::indexNormalized)
                } else {
                    val legacy = File(Store.folder, LEGACY_FILE_NAME)
                    if (legacy.exists()) {
                        legacy.readLines().forEach { line ->
                            val parts = line.split('\t')
                            if (parts.size >= 2 && BARE_ID.matches(parts[1])) {
                                val entry = Entry(
                                    spotifyId = parts[1],
                                    spotifyName = "",
                                    artists = "",
                                )
                                memory[parts[0]] = entry
                                val legacyMeta = parts.getOrNull(2).orEmpty().trim()
                                if (legacyMeta.isNotBlank()) {
                                    normalizedIndex[legacyMeta] = entry
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun indexNormalized(entry: Entry) {
        val key = normalizeMetaKey(entry.artists, entry.spotifyName)
        if (key.isNotBlank() && entry.spotifyId.length == 22) {
            normalizedIndex[key] = entry
        }
    }

    internal fun normalizeMetaKey(artist: String, title: String): String =
        cleanTrackQuery(artist, title)
            .lowercase()
            .replace(Regex("""[^a-z0-9\p{L}]+"""), " ")
            .trim()

    fun get(
        songId: String?,
        artist: String = "",
        title: String = "",
    ): Entry? {
        init()
        if (!songId.isNullOrBlank()) {
            memory[songId]?.let { return it }
        }
        if (title.isNotBlank()) {
            val key = normalizeMetaKey(artist, title)
            if (key.isNotBlank()) {
                normalizedIndex[key]?.let { return it }
            }
        }
        return null
    }

    fun put(
        songId: String,
        spotifyId: String,
        spotifyName: String,
        artists: String = "",
    ) {
        init()
        val cleanId = spotifyId.trim()
        val cleanName = spotifyName.trim()
        if (songId.isBlank() || (cleanId.isBlank() && cleanName.isBlank())) return
        if (memory.size >= MAX_ENTRIES && !memory.containsKey(songId)) {
            memory.keys.firstOrNull()?.let { memory.remove(it) }
        }
        val existing = memory[songId]
        val updated = Entry(
            spotifyId = cleanId.ifBlank { existing?.spotifyId.orEmpty() },
            spotifyName = cleanName.ifBlank { existing?.spotifyName.orEmpty() },
            artists = artists.trim().ifBlank { existing?.artists.orEmpty() },
            appleMusicUrl = existing?.appleMusicUrl.orEmpty(),
        )
        memory[songId] = updated
        indexNormalized(updated)
        schedulePersist()
    }

    fun remove(songId: String) {
        init()
        val removed = memory.remove(songId)
        if (removed != null) {
            val key = normalizeMetaKey(removed.artists, removed.spotifyName)
            if (key.isNotBlank() && normalizedIndex[key]?.spotifyId == removed.spotifyId) {
                normalizedIndex.remove(key)
            }
            schedulePersist()
        }
    }

    fun parseTrackId(input: String): String? {
        val trimmed = input.trim()
        TRACK_LINK.find(trimmed)?.let { return it.groupValues[1] }
        if (BARE_ID.matches(trimmed)) return trimmed
        return null
    }

    fun cleanTrackQuery(artist: String, title: String): String {
        val cleanArtist = artist.replace(Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE), "").trim()
        val cleanTitle = title.replace(JUNK_SUFFIX, "").trim()
        return "$cleanArtist $cleanTitle".trim().ifEmpty { title.ifBlank { cleanArtist } }
    }

    /**
     * Spotify's web search path (`/search/<query>`) treats `+` as a literal character
     * instead of a space, so we must encode spaces as `%20`.
     */
    fun encodeSpotifySearchUrl(artist: String, title: String): String {
        val q = cleanTrackQuery(artist, title)
        val encodedPath = URLEncoder.encode(q, Charsets.UTF_8.name()).replace("+", "%20")
        return "https://open.spotify.com/search/$encodedPath"
    }

    fun spotifyUrlFor(songId: String?, artist: String, title: String): String {
        val id = get(songId, artist, title)?.spotifyId?.takeIf { it.length == 22 }
        return if (id != null) {
            "https://open.spotify.com/track/$id"
        } else {
            encodeSpotifySearchUrl(artist, title)
        }
    }

    suspend fun fetchPublicTrackName(trackId: String): Result<String> = runCatching {
        val encoded = URLEncoder.encode("https://open.spotify.com/track/$trackId", Charsets.UTF_8.name())
        val body = client.get("https://open.spotify.com/oembed?url=$encoded") {
            header("Accept", "application/json")
        }.bodyAsText()
        val payload = json.decodeFromString<OEmbedResponse>(body)
        payload.title?.trim()?.takeIf { it.isNotEmpty() }
            ?: error("Spotify returned no song name for $trackId")
    }

    suspend fun resolveAppleMusicUrl(
        songId: String,
        artist: String,
        title: String,
    ): String? {
        init()
        if (songId.isBlank() || title.isBlank()) return null
        memory[songId]?.appleMusicUrl?.takeIf { it.isNotBlank() }?.let { return it }
        return runCatching {
            val query = URLEncoder.encode("$artist $title".trim(), Charsets.UTF_8.name())
            val body = client.get("https://itunes.apple.com/search?term=$query&entity=song&limit=1") {
                header("Accept", "application/json")
            }.bodyAsText()
            val payload = json.decodeFromString<ITunesSearchResponse>(body)
            val url = payload.results.firstOrNull()?.trackViewUrl
                ?.takeIf { it.startsWith("https://music.apple.com/") }
                ?: return null
            val existing = memory[songId]
            memory[songId] = Entry(
                spotifyId = existing?.spotifyId.orEmpty(),
                spotifyName = existing?.spotifyName?.ifBlank { title } ?: title,
                artists = existing?.artists?.ifBlank { artist } ?: artist,
                appleMusicUrl = url,
            )
            schedulePersist()
            url
        }.getOrNull()
    }

    /** Paces MusicBrainz requests cleanly (~1 req/sec) across all resolvers. */
    suspend fun throttleMusicBrainz() {
        mbMutex.withLock {
            val wait = 1_100L - (System.currentTimeMillis() - lastMbRequestMs)
            if (wait > 0) delay(wait)
            lastMbRequestMs = System.currentTimeMillis()
        }
    }

    suspend fun resolveSpotifyTrackId(
        songId: String,
        artist: String,
        title: String,
        retryIfMissed: Boolean = false,
    ): String? {
        init()
        if (songId.isBlank() || title.isBlank()) return null
        get(songId, artist, title)?.spotifyId?.takeIf { it.length == 22 }?.let { cachedId ->
            if (memory[songId] == null) {
                val meta = get(songId, artist, title)!!
                put(songId, cachedId, meta.spotifyName.ifBlank { title }, meta.artists.ifBlank { artist })
            }
            return cachedId
        }
        if (!retryIfMissed && !spotifyLookupAttempted.add(songId)) return null

        val cleanTitle = title.replace(JUNK_SUFFIX, "").trim().ifBlank { title }
        val cleanArtist = artist.replace(Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE), "").trim()

        // 1. MusicBrainz recording url-rels (throttled to ~1 req/s so batch exports never hit 503)
        throttleMusicBrainz()
        val mbId = runCatching {
            val luceneQuery = buildString {
                append("recording:\"")
                append(cleanTitle.replace("\"", ""))
                append('"')
                if (cleanArtist.isNotBlank() && !cleanArtist.equals("Unknown Artist", ignoreCase = true)) {
                    append(" AND artist:\"")
                    append(cleanArtist.replace("\"", ""))
                    append('"')
                }
            }
            val encoded = URLEncoder.encode(luceneQuery, Charsets.UTF_8.name())
            val body = client.get(
                "https://musicbrainz.org/ws/2/recording?query=$encoded&inc=url-rels&fmt=json&limit=4",
            ) {
                header("User-Agent", "Pookify/0.0.20 (https://github.com/yukinaizanami/Pookify-Desktop)")
                header("Accept", "application/json")
            }.bodyAsText()
            TRACK_LINK.find(body)?.groupValues?.getOrNull(1)
        }.getOrNull()

        if (!mbId.isNullOrBlank()) {
            val officialName = fetchPublicTrackName(mbId).getOrNull() ?: cleanTitle
            put(songId = songId, spotifyId = mbId, spotifyName = officialName, artists = cleanArtist)
            return mbId
        }

        // 2. Wikidata P2207 lookup
        val wdId = runCatching {
            val searchEncoded = URLEncoder.encode(cleanTitle, Charsets.UTF_8.name())
            val searchBody = client.get(
                "https://www.wikidata.org/w/api.php?action=wbsearchentities&search=$searchEncoded&language=en&format=json&limit=6",
            ) {
                header("User-Agent", "Pookify/0.0.11 (https://github.com/yukinaizanami/Pookify-Desktop)")
                header("Accept", "application/json")
            }.bodyAsText()
            val searchArr = json.parseToJsonElement(searchBody).jsonObject["search"]?.jsonArray ?: return@runCatching null
            val firstWordArtist = cleanArtist.split(",", "&", "feat.", "ft.").firstOrNull()?.trim()?.lowercase().orEmpty()
            val candidateQids = searchArr.mapNotNull { elem ->
                val obj = elem.jsonObject
                val qid = obj["id"]?.jsonPrimitive?.content ?: return@mapNotNull null
                val desc = obj["description"]?.jsonPrimitive?.content?.lowercase().orEmpty()
                val label = obj["label"]?.jsonPrimitive?.content?.lowercase().orEmpty()
                val looksMusic = desc.contains("song") || desc.contains("single") || desc.contains("track") ||
                    (firstWordArtist.isNotBlank() && desc.contains(firstWordArtist))
                if (looksMusic && label.contains(cleanTitle.lowercase().take(12))) qid else null
            }
            if (candidateQids.isEmpty()) return@runCatching null
            val entsBody = client.get(
                "https://www.wikidata.org/w/api.php?action=wbgetentities&ids=${candidateQids.joinToString("|")}&props=claims&format=json",
            ) {
                header("User-Agent", "Pookify/0.0.11 (https://github.com/yukinaizanami/Pookify-Desktop)")
                header("Accept", "application/json")
            }.bodyAsText()
            val entities = json.parseToJsonElement(entsBody).jsonObject["entities"]?.jsonObject ?: return@runCatching null
            for (qid in candidateQids) {
                val p2207 = entities[qid]?.jsonObject?.get("claims")?.jsonObject?.get("P2207")?.jsonArray ?: continue
                val rawId = p2207.firstOrNull()?.jsonObject?.get("mainsnak")?.jsonObject
                    ?.get("datavalue")?.jsonObject?.get("value")?.jsonPrimitive?.content
                if (rawId != null && BARE_ID.matches(rawId)) return@runCatching rawId
            }
            null
        }.getOrNull()

        if (!wdId.isNullOrBlank()) {
            val officialName = fetchPublicTrackName(wdId).getOrNull() ?: cleanTitle
            put(songId = songId, spotifyId = wdId, spotifyName = officialName, artists = cleanArtist)
            return wdId
        }

        // 3. Canonical metadata normalization via iTunes Search
        runCatching {
            val query = URLEncoder.encode("$cleanArtist $cleanTitle".trim(), Charsets.UTF_8.name())
            val body = client.get(
                "https://itunes.apple.com/search?term=$query&country=US&media=music&entity=song&limit=1",
            ) {
                header("Accept", "application/json")
            }.bodyAsText()
            val payload = json.decodeFromString<ITunesSearchResponse>(body)
            val hit = payload.results.firstOrNull()
            if (hit?.trackName != null && memory[songId]?.spotifyName.isNullOrBlank()) {
                val existing = memory[songId]
                memory[songId] = Entry(
                    spotifyId = existing?.spotifyId.orEmpty(),
                    spotifyName = hit.trackName.trim(),
                    artists = hit.artistName?.trim()?.ifBlank { cleanArtist } ?: cleanArtist,
                    appleMusicUrl = hit.trackViewUrl?.takeIf { it.startsWith("https://music.apple.com/") }
                        ?: existing?.appleMusicUrl.orEmpty(),
                )
                schedulePersist()
            }
        }
        return null
    }

    fun openOnSpotify(
        track: Track,
        onResolved: (() -> Unit)? = null,
    ) {
        init()
        val cached = get(track.id, track.artist, track.title)
        val knownId = cached?.spotifyId?.takeIf { it.length == 22 }
        if (knownId != null) {
            Browse.open("https://open.spotify.com/track/$knownId")
            return
        }
        ioScope.launch {
            val resolvedId = withTimeoutOrNull(1_400L) {
                resolveSpotifyTrackId(track.id, track.artist, track.title)
            }
            val meta = get(track.id, track.artist, track.title)
            val url = if (resolvedId != null) {
                onResolved?.invoke()
                "https://open.spotify.com/track/$resolvedId"
            } else {
                encodeSpotifySearchUrl(track.artist, meta?.spotifyName?.ifBlank { track.title } ?: track.title)
            }
            Browse.open(url)
        }
    }

    private fun schedulePersist() {
        if (!persistQueued.compareAndSet(false, true)) return
        ioScope.launch {
            delay(250L)
            persistQueued.set(false)
            runCatching {
                val snapshot = memory.toMap()
                File(Store.folder, FILE_NAME).writeText(json.encodeToString(snapshot))
            }
        }
    }

    @Serializable
    private data class OEmbedResponse(
        val title: String? = null,
    )

    @Serializable
    private data class ITunesSearchResponse(
        val results: List<ITunesTrack> = emptyList(),
    )

    @Serializable
    private data class ITunesTrack(
        val trackViewUrl: String? = null,
        val trackName: String? = null,
        val artistName: String? = null,
    )
}

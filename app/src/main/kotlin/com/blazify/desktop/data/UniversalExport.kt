package com.blazify.desktop.data

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * Target music platforms supported by Pookify Desktop Universal Playlist Cross-Share & Export.
 */
enum class CrossShareTarget(
    val id: String,
    val label: String,
    val subtitle: String,
    val supportsBatchPlaylistUrl: Boolean = false,
) {
    YOUTUBE_MUSIC("youtube_music", "YouTube Music", "Instant playable YouTube playlist link + track URLs", true),
    SPOTIFY("spotify", "Spotify", "Direct track links + TuneMyMusic / Soundiiz CSV"),
    APPLE_MUSIC("apple_music", "Apple Music", "Resolved Apple Music URLs + ISRC catalog CSV"),
    TIDAL("tidal", "Tidal", "ISRC-matched CSV + Tidal search links"),
    DEEZER("deezer", "Deezer", "Direct Deezer track links + ISRC CSV"),
    JIOSAAVN("jiosaavn", "JioSaavn", "Resolved JioSaavn song URLs + tracklist"),
    GAANA("gaana", "Gaana", "Gaana song links + universal CSV"),
    AMAZON_MUSIC("amazon_music", "Amazon Music", "ISRC-enriched CSV + Amazon Music track links"),
    SOUNDCLOUD("soundcloud", "SoundCloud", "SoundCloud track search links + tracklist"),
    QOBUZ("qobuz", "Qobuz", "ISRC-matched CSV + Qobuz track search links"),
}

enum class UniversalFileFormat(
    val label: String,
    val extension: String,
    val subtitle: String,
) {
    CSV("Universal CSV (Spotify / Soundiiz / TuneMyMusic)", "csv", "Title, Artist, Album, Duration, ISRC & URLs"),
    M3U8("M3U8 Playlist (VLC / Poweramp / Foobar)", "m3u8", "UTF-8 extended playlist with durations & URLs"),
    XSPF("XSPF XML (Clementine / Strawberry / VLC)", "xspf", "Open XML Shareable Playlist Format"),
    TXT("Plain Tracklist & Links (.txt)", "txt", "Clean Artist - Title + direct links for sharing"),
}

data class ExportTrack(
    val title: String,
    val artist: String = "",
    val album: String = "",
    val durationSec: Int = 0,
    val youtubeId: String = "",
    val isrc: String = "",
    val spotifyUrl: String = "",
    val appleMusicUrl: String = "",
    val deezerUrl: String = "",
    val jiosaavnUrl: String = "",
)

object UniversalExport {
    const val SHARE_HUB_BASE = "https://yukinaizanami.github.io/pookify/share.html"
    private const val YT_WATCH_VIDEOS = "https://www.youtube.com/watch_videos?video_ids="
    private const val YT_BATCH_LIMIT = 50
    private val YT_ID = Regex("^[A-Za-z0-9_-]{11}$")

    @Serializable
    private data class CompactPayload(val n: String, val k: List<CompactTrack>)

    @Serializable
    private data class CompactTrack(
        val t: String,
        val a: String = "",
        val al: String = "",
        val d: Int = 0,
        val id: String = "",
        @kotlinx.serialization.SerialName("is") val isrc: String = "",
        val sp: String = "",
        val am: String = "",
        val dz: String = "",
        val js: String = "",
    )

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val client by lazy {
        HttpClient(OkHttp) {
            install(HttpTimeout) { requestTimeoutMillis = 7_000L; connectTimeoutMillis = 4_000L }
            expectSuccess = false
        }
    }

    fun fromPlaylist(playlist: OwnPlaylist): List<ExportTrack> =
        playlist.tracks.map { tr ->
            ExportTrack(
                title = tr.title,
                artist = tr.artist,
                durationSec = tr.durationSeconds ?: 0,
                youtubeId = if (YT_ID.matches(tr.id)) tr.id else "",
            )
        }

    fun trackUrl(track: ExportTrack, target: CrossShareTarget): String {
        val q = urlEncode(cleanQuery(track))
        return when (target) {
            CrossShareTarget.YOUTUBE_MUSIC ->
                if (YT_ID.matches(track.youtubeId)) "https://music.youtube.com/watch?v=${track.youtubeId}"
                else "https://music.youtube.com/search?q=$q"
            CrossShareTarget.SPOTIFY -> track.spotifyUrl.ifBlank { "https://open.spotify.com/search/$q" }
            CrossShareTarget.APPLE_MUSIC -> track.appleMusicUrl.ifBlank { "https://music.apple.com/search?term=$q" }
            CrossShareTarget.TIDAL -> "https://listen.tidal.com/search?q=$q"
            CrossShareTarget.DEEZER -> track.deezerUrl.ifBlank { "https://www.deezer.com/search/$q" }
            CrossShareTarget.JIOSAAVN -> track.jiosaavnUrl.ifBlank { "https://www.jiosaavn.com/search/song/$q" }
            CrossShareTarget.GAANA -> "https://gaana.com/search/$q"
            CrossShareTarget.AMAZON_MUSIC -> "https://music.amazon.com/search/$q"
            CrossShareTarget.SOUNDCLOUD -> "https://soundcloud.com/search/sounds?q=$q"
            CrossShareTarget.QOBUZ -> "https://play.qobuz.com/search?q=$q"
        }
    }

    fun youtubeBatchPlaylistUrls(tracks: List<ExportTrack>): List<String> {
        val ids = tracks.map { it.youtubeId }.filter { YT_ID.matches(it) }.distinct()
        if (ids.isEmpty()) return emptyList()
        return ids.chunked(YT_BATCH_LIMIT).map { chunk -> YT_WATCH_VIDEOS + chunk.joinToString(",") }
    }

    fun isDirectMatch(track: ExportTrack, target: CrossShareTarget): Boolean = when (target) {
        CrossShareTarget.YOUTUBE_MUSIC -> YT_ID.matches(track.youtubeId)
        CrossShareTarget.SPOTIFY -> track.spotifyUrl.contains("/track/")
        CrossShareTarget.APPLE_MUSIC -> track.appleMusicUrl.contains("music.apple.com/") && !track.appleMusicUrl.contains("/search?")
        CrossShareTarget.DEEZER -> track.deezerUrl.contains("deezer.com/track/")
        CrossShareTarget.JIOSAAVN -> track.jiosaavnUrl.contains("jiosaavn.com/song/")
        else -> track.isrc.isNotBlank()
    }

    suspend fun resolveTracks(
        tracks: List<ExportTrack>,
        target: CrossShareTarget,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): List<ExportTrack> = withContext(Dispatchers.IO) {
        if (tracks.isEmpty()) return@withContext emptyList()
        if (target == CrossShareTarget.YOUTUBE_MUSIC ||
            target == CrossShareTarget.GAANA ||
            target == CrossShareTarget.SOUNDCLOUD
        ) {
            onProgress(tracks.size, tracks.size)
            return@withContext tracks
        }
        val sem = Semaphore(4)
        val done = AtomicInteger(0)
        coroutineScope {
            tracks.map { track ->
                async {
                    sem.withPermit {
                        resolveSingle(track, target).also {
                            onProgress(done.incrementAndGet(), tracks.size)
                        }
                    }
                }
            }.awaitAll()
        }
    }

    private suspend fun resolveSingle(track: ExportTrack, target: CrossShareTarget): ExportTrack {
        val query = cleanQuery(track)
        if (query.isBlank()) return track
        return when (target) {
            CrossShareTarget.SPOTIFY -> {
                val cached = SpotifyTrackCache.get(track.youtubeId.ifBlank { null }, track.artist, track.title)
                val resolvedId = cached?.spotifyId?.takeIf { it.length == 22 }
                    ?: runCatching {
                        SpotifyTrackCache.resolveSpotifyTrackId(
                            songId = track.youtubeId.ifBlank { query },
                            artist = track.artist,
                            title = track.title,
                            retryIfMissed = true,
                        )
                    }.getOrNull()
                val apple = cached?.appleMusicUrl?.takeIf { it.isNotBlank() } ?: track.appleMusicUrl
                val url = resolvedId?.takeIf { it.length == 22 }?.let { "https://open.spotify.com/track/$it" }.orEmpty()
                track.copy(
                    spotifyUrl = url.ifBlank { track.spotifyUrl },
                    appleMusicUrl = apple,
                )
            }
            CrossShareTarget.APPLE_MUSIC -> {
                val (url, isrc) = lookupAppleMusic(query)
                track.copy(appleMusicUrl = url.ifBlank { track.appleMusicUrl }, isrc = track.isrc.ifBlank { isrc })
            }
            CrossShareTarget.DEEZER,
            CrossShareTarget.TIDAL,
            CrossShareTarget.AMAZON_MUSIC,
            CrossShareTarget.QOBUZ -> {
                val (dzUrl, isrc) = lookupDeezer(query)
                val fallbackIsrc = if (isrc.isBlank()) lookupMusicBrainzIsrc(track.artist, track.title) else isrc
                val (amUrl, _) = if (track.appleMusicUrl.isBlank()) lookupAppleMusic(query) else ("" to "")
                track.copy(
                    deezerUrl = dzUrl.ifBlank { track.deezerUrl },
                    appleMusicUrl = track.appleMusicUrl.ifBlank { amUrl },
                    isrc = track.isrc.ifBlank { fallbackIsrc },
                )
            }
            CrossShareTarget.JIOSAAVN -> {
                val jsUrl = lookupJioSaavn(query, track.title)
                track.copy(jiosaavnUrl = jsUrl.ifBlank { track.jiosaavnUrl })
            }
            else -> track
        }
    }

    private suspend fun lookupMusicBrainzIsrc(artist: String, title: String): String = runCatching {
        val cleanTitle = title.replace("\"", "").trim()
        if (cleanTitle.isBlank()) return@runCatching ""
        val cleanArtist = artist.replace(Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE), "").replace("\"", "").trim()
        val lucene = buildString {
            append("recording:\"").append(cleanTitle).append('"')
            if (cleanArtist.isNotBlank() && !cleanArtist.equals("Unknown Artist", ignoreCase = true)) {
                append(" AND artist:\"").append(cleanArtist).append('"')
            }
        }
        SpotifyTrackCache.throttleMusicBrainz()
        val body = client.get("https://musicbrainz.org/ws/2/recording?query=${urlEncode(lucene)}&fmt=json&limit=2") {
            header("User-Agent", "Pookify/0.0.20 (https://github.com/yukinaizanami/Pookify-Desktop)")
            header("Accept", "application/json")
        }.bodyAsText()
        json.parseToJsonElement(body).jsonObject["recordings"]?.jsonArray
            ?.firstNotNullOfOrNull { rec ->
                rec.jsonObject["isrcs"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            }.orEmpty()
    }.getOrDefault("")

    private suspend fun lookupAppleMusic(query: String): Pair<String, String> = runCatching {
        val body = client.get("https://itunes.apple.com/search?term=${urlEncode(query)}&entity=song&limit=1") {
            header("Accept", "application/json")
        }.bodyAsText()
        val first = json.parseToJsonElement(body).jsonObject["results"]?.jsonArray?.firstOrNull()?.jsonObject
            ?: return@runCatching "" to ""
        val url = first["trackViewUrl"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val isrc = first["isrc"]?.jsonPrimitive?.contentOrNull.orEmpty()
        url to isrc
    }.getOrDefault("" to "")

    private suspend fun lookupDeezer(query: String): Pair<String, String> = runCatching {
        val body = client.get("https://api.deezer.com/search?q=${urlEncode(query)}&limit=5") {
            header("Accept", "application/json")
        }.bodyAsText()
        val first = json.parseToJsonElement(body).jsonObject["data"]?.jsonArray
            ?.firstNotNullOfOrNull { el ->
                val obj = el.jsonObject
                obj["link"]?.jsonPrimitive?.contentOrNull?.takeIf { it.contains("deezer.com/track/") }?.let { obj }
            }
            ?: return@runCatching "" to ""
        val link = first["link"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val id = first["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val isrc = if (id.isNotBlank()) {
            runCatching {
                val detail = client.get("https://api.deezer.com/track/$id") {
                    header("Accept", "application/json")
                }.bodyAsText()
                json.parseToJsonElement(detail).jsonObject["isrc"]?.jsonPrimitive?.contentOrNull.orEmpty()
            }.getOrDefault("")
        } else ""
        link to isrc
    }.getOrDefault("" to "")

    private suspend fun lookupJioSaavn(query: String, titleHint: String = ""): String = runCatching {
        val url =
            "https://www.jiosaavn.com/api.php?__call=search.getResults&_format=json&_marker=0&cc=in&includeMetaTags=1&n=5&p=1&q=${urlEncode(query)}"
        val body = client.get(url) {
            header("Accept", "application/json")
            header("User-Agent", "Mozilla/5.0")
        }.bodyAsText()
        val results = json.parseToJsonElement(body).jsonObject["results"]?.jsonArray ?: return@runCatching ""
        val needle = titleHint.lowercase().trim()
        val preferred = results.firstOrNull { el ->
            val songName = el.jsonObject["song"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase()
            val perma = el.jsonObject["perma_url"]?.jsonPrimitive?.contentOrNull.orEmpty()
            perma.contains("jiosaavn.com/song/") &&
                !songName.contains("lofi") &&
                !songName.contains("slowed") &&
                (needle.isBlank() || songName.contains(needle.take(10)))
        } ?: results.firstOrNull()
        preferred?.jsonObject?.get("perma_url")?.jsonPrimitive?.contentOrNull.orEmpty()
    }.getOrDefault("")

    fun transferImporterUrl(target: CrossShareTarget): String? = when (target) {
        CrossShareTarget.YOUTUBE_MUSIC -> null
        CrossShareTarget.SPOTIFY -> "https://www.tunemymusic.com/transfer/file-to-spotify"
        CrossShareTarget.APPLE_MUSIC -> "https://www.tunemymusic.com/transfer/file-to-apple-music"
        CrossShareTarget.TIDAL -> "https://www.tunemymusic.com/transfer/file-to-tidal"
        CrossShareTarget.DEEZER -> "https://www.tunemymusic.com/transfer/file-to-deezer"
        CrossShareTarget.AMAZON_MUSIC -> "https://www.tunemymusic.com/transfer/file-to-amazon-music"
        CrossShareTarget.SOUNDCLOUD -> "https://www.tunemymusic.com/transfer/file-to-soundcloud"
        CrossShareTarget.QOBUZ -> "https://www.tunemymusic.com/transfer/file-to-qobuz"
        CrossShareTarget.JIOSAAVN -> "https://www.jiosaavn.com/"
        CrossShareTarget.GAANA -> "https://gaana.com/"
    }

    fun buildQrShareUrl(playlistName: String, tracks: List<ExportTrack>, maxQrChars: Int = 2150): String {
        val full = buildUniversalShareUrl(playlistName, tracks)
        if (full.length <= maxQrChars || tracks.size <= 1) return full
        var hi = tracks.size.coerceAtMost(200)
        var lo = 1
        var best = buildUniversalShareUrl(playlistName, tracks.take(1))
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            val candidate = buildUniversalShareUrl(playlistName, tracks.take(mid))
            if (candidate.length <= maxQrChars) {
                best = candidate
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return best
    }

    fun buildUniversalShareUrl(playlistName: String, tracks: List<ExportTrack>, maxTracks: Int = 200): String {
        val compact = CompactPayload(
            n = playlistName.trim().ifBlank { "Pookify Playlist" }.take(90),
            k = tracks.take(maxTracks).map { t ->
                CompactTrack(
                    t = t.title.trim().take(120),
                    a = t.artist.trim().take(100),
                    al = t.album.trim().take(100),
                    d = t.durationSec.coerceAtLeast(0),
                    id = t.youtubeId,
                    isrc = t.isrc,
                    sp = t.spotifyUrl,
                    am = t.appleMusicUrl,
                    dz = t.deezerUrl,
                    js = t.jiosaavnUrl,
                )
            },
        )
        val raw = json.encodeToString(compact).toByteArray(Charsets.UTF_8)
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(deflate(raw))
        return "$SHARE_HUB_BASE#d1.$encoded"
    }

    fun parseUniversalShareUrl(url: String): Pair<String, List<ExportTrack>>? {
        val idx = url.indexOf("#d1.")
        if (idx < 0) return null
        val token = url.substring(idx + 4).trim().takeWhile { !it.isWhitespace() }
        if (token.isBlank()) return null
        return runCatching {
            val inflated = inflate(Base64.getUrlDecoder().decode(token))
            val decoded = json.decodeFromString<CompactPayload>(String(inflated, Charsets.UTF_8))
            decoded.n to decoded.k.map { c ->
                ExportTrack(c.t, c.a, c.al, c.d, c.id, c.isrc, c.sp, c.am, c.dz, c.js)
            }
        }.getOrNull()
    }

    fun formatContent(
        playlistName: String,
        tracks: List<ExportTrack>,
        format: UniversalFileFormat,
        target: CrossShareTarget,
    ): String = when (format) {
        UniversalFileFormat.CSV -> buildCsv(tracks, target)
        UniversalFileFormat.M3U8 -> buildM3u8(playlistName, tracks, target)
        UniversalFileFormat.XSPF -> buildXspf(playlistName, tracks, target)
        UniversalFileFormat.TXT -> buildPlainText(playlistName, tracks, target)
    }

    fun buildCsv(tracks: List<ExportTrack>, target: CrossShareTarget): String = buildString {
        append("Title,Artist,Album,Duration,ISRC,YouTube Video ID,${target.label} URL\r\n")
        tracks.forEach { t ->
            append(
                listOf(
                    t.title, t.artist, t.album,
                    if (t.durationSec > 0) t.durationSec.toString() else "",
                    t.isrc, t.youtubeId, trackUrl(t, target),
                ).joinToString(",") { cell(it) },
            )
            append("\r\n")
        }
    }

    fun buildM3u8(playlistName: String, tracks: List<ExportTrack>, target: CrossShareTarget): String = buildString {
        append("#EXTM3U\n#PLAYLIST:").append(oneLine(playlistName)).append('\n')
        tracks.forEach { t ->
            val label = listOf(t.artist, t.title).filter { it.isNotBlank() }.joinToString(" - ").ifBlank { t.title }
            append("#EXTINF:").append(if (t.durationSec > 0) t.durationSec else -1).append(',').append(oneLine(label)).append('\n')
            append(trackUrl(t, target)).append('\n')
        }
    }

    fun buildXspf(playlistName: String, tracks: List<ExportTrack>, target: CrossShareTarget): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        append("<playlist version=\"1\" xmlns=\"http://xspf.org/ns/0/\">\n")
        append("  <title>").append(xmlEscape(playlistName)).append("</title>\n  <trackList>\n")
        tracks.forEach { t ->
            append("    <track>\n      <title>").append(xmlEscape(t.title)).append("</title>\n")
            if (t.artist.isNotBlank()) append("      <creator>").append(xmlEscape(t.artist)).append("</creator>\n")
            if (t.album.isNotBlank()) append("      <album>").append(xmlEscape(t.album)).append("</album>\n")
            if (t.durationSec > 0) append("      <duration>").append(t.durationSec * 1000L).append("</duration>\n")
            append("      <location>").append(xmlEscape(trackUrl(t, target))).append("</location>\n    </track>\n")
        }
        append("  </trackList>\n</playlist>\n")
    }

    fun buildPlainText(playlistName: String, tracks: List<ExportTrack>, target: CrossShareTarget): String = buildString {
        append(playlistName).append(" (").append(tracks.size).append(" tracks — ").append(target.label).append(")\n\n")
        if (target == CrossShareTarget.YOUTUBE_MUSIC) {
            youtubeBatchPlaylistUrls(tracks).forEachIndexed { idx, batch ->
                append(if (idx == 0) "Open Playlist Queue:" else "Part ${idx + 1}:").append(' ').append(batch).append('\n')
            }
            append('\n')
        }
        tracks.forEachIndexed { i, t ->
            append(i + 1).append(". ").append(listOf(t.title, t.artist).filter { it.isNotBlank() }.joinToString(" — ")).append('\n')
            append("   ").append(trackUrl(t, target)).append('\n')
        }
        if (tracks.isNotEmpty()) {
            append("\nUniversal Cross-Share Hub:\n").append(buildUniversalShareUrl(playlistName, tracks)).append('\n')
        }
    }

    private fun cleanQuery(track: ExportTrack): String =
        listOf(track.artist, track.title)
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .replace(Regex("""\s*(?:\[[^\]]*]|\([^)]*(?:official|lyrics?|audio|video|visualizer|hd|4k)[^)]*\))""", RegexOption.IGNORE_CASE), "")
            .trim()
            .ifBlank { track.youtubeId }

    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    private fun oneLine(s: String): String = s.replace('\n', ' ').replace('\r', ' ')
    private fun cell(s: String): String =
        if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
    private fun xmlEscape(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")

    private fun deflate(input: ByteArray): ByteArray {
        val d = Deflater(Deflater.BEST_COMPRESSION).apply { setInput(input); finish() }
        val out = ByteArrayOutputStream(input.size)
        val buf = ByteArray(1024)
        while (!d.finished()) {
            val n = d.deflate(buf)
            if (n == 0) break
            out.write(buf, 0, n)
        }
        d.end()
        return out.toByteArray()
    }

    private fun inflate(input: ByteArray): ByteArray {
        val i = Inflater().apply { setInput(input) }
        val out = ByteArrayOutputStream(input.size * 2)
        val buf = ByteArray(1024)
        while (!i.finished()) {
            val n = i.inflate(buf)
            if (n == 0) break
            out.write(buf, 0, n)
        }
        i.end()
        return out.toByteArray()
    }
}

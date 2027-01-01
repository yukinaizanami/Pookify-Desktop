package com.blazify.desktop.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.Month
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import java.util.prefs.Preferences

/**
 * Blazify Project (C) 2026
 * Licensed under GPL-3.0
 */

/**
 * Forever Auto-Year Pookify Wrapped engine (2027, 2028, 2029, ...):
 * - Jan 1 .. Nov 15: Building phase ("Your {year} Wrapped is building... X/30 songs")
 * - Nov 16 .. Nov 30: Cooking phase ("Your {year} Wrapped is cooking... Coming Dec 1")
 * - Dec 1 .. Dec 31: Auto-generates wrapped result, saves to `wrapped-results.json`, creates
 *   non-duplicate `"Your Top Songs {year}"` Top 50 playlist, and handles <30 songs / <5 artists.
 * - Jan 1 next year: Locks prior year as archive and starts fresh counter cleanly.
 */
object Wrapped {

    const val MIN_UNIQUE_SONGS = 30
    const val MIN_UNIQUE_ARTISTS = 5
    const val TOP_PLAYLIST_LIMIT = 50
    private const val RESULTS_FILE = "wrapped-results.json"

    enum class Phase {
        BUILDING,
        COOKING,
        READY,
        INSUFFICIENT_DATA,
    }

    @Serializable
    data class SavedResult(
        val year: Int,
        val userId: String = "local",
        val totalMinutes: Long = 0L,
        val topSongIds: List<String> = emptyList(),
        val topArtists: List<String> = emptyList(),
        val soundStatus: String = "Building",
        val firstSong: String = "",
        val uniqueSongs: Int = 0,
        val uniqueArtists: Int = 0,
        val isFullWrapped: Boolean = false,
        val isLocked: Boolean = false,
        val generatedAt: Long = 0L,
    )

    data class AutoStatus(
        val year: Int,
        val phase: Phase,
        val songsListened: Int,
        val targetSongs: Int = MIN_UNIQUE_SONGS,
        val uniqueArtists: Int,
        val totalMinutesSoFar: Long,
        val isGenerated: Boolean,
        val isFullWrapped: Boolean,
        val isSimulated: Boolean = false,
        val top3Fallback: List<Pair<Track, Int>> = emptyList(),
    )

    data class Year(
        val year: Int,
        val plays: Int,
        val seconds: Long,
        val songs: Int,
        val artists: Int,
        val topSongs: List<Pair<Track, Int>>,
        val topArtists: List<Plays.Tally>,
        val bestMonth: Pair<Month, Int>?,
        val months: List<Int>,
        val isLocked: Boolean = false,
        val soundStatus: String = "",
        val firstSong: Track? = null,
    )

    private val store by lazy { Preferences.userRoot().node("com/blazify/desktop/wrapped") }

    var savedResults by mutableStateOf(Store.read<SavedResult>(RESULTS_FILE))
        private set

    var simulatedDec1Year by mutableStateOf<Int?>(null)
        private set

    var dismissedYear by mutableStateOf(runCatching { store.getInt("dismissedYear", 0) }.getOrDefault(0))
        private set

    fun localToday(): LocalDate = LocalDate.now(ZoneId.systemDefault())

    fun defaultYear(today: LocalDate = localToday()): Int = today.year

    fun phase(today: LocalDate = localToday()): Phase = when {
        today.monthValue < Month.NOVEMBER.value ||
            (today.month == Month.NOVEMBER && today.dayOfMonth <= 15) -> Phase.BUILDING
        today.month == Month.NOVEMBER -> Phase.COOKING
        else -> Phase.READY
    }

    fun isSeason(today: LocalDate = localToday()): Boolean = today.month == Month.DECEMBER

    fun trackingStart(year: Int): LocalDateTime = LocalDateTime.of(year, 1, 1, 0, 0, 0)
    fun trackingEnd(year: Int): LocalDateTime = LocalDateTime.of(year, 11, 15, 23, 59, 59)
    fun autoPlaylistName(year: Int): String = "Your Top Songs $year"
    fun youtubePlaybackUrl(songId: String): String = "https://music.youtube.com/watch?v=$songId"

    fun years(
        all: List<Play> = Plays.all,
        zone: ZoneId = ZoneId.systemDefault(),
        today: LocalDate = localToday(),
    ): List<Int> =
        (all.map { it.yearIn(zone) } + savedResults.map { it.year } + defaultYear(today))
            .filter { it > 2000 }
            .distinct()
            .sortedDescending()

    fun caption(year: Int, today: LocalDate = localToday()): String = when {
        year < today.year -> "Locked Archive · $year"
        year > today.year -> "$year hasn't started yet"
        today.month == Month.DECEMBER -> "$year Wrapped · Tracks Jan 1 – Nov 15"
        today.month == Month.NOVEMBER && today.dayOfMonth >= 16 -> "$year Cooking · Coming Dec 1"
        else -> "$year Building · Tracks Jan 1 – Nov 15"
    }

    fun monthName(month: Month): String = month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)

    fun shouldShowOnHome(today: LocalDate = localToday()): Boolean {
        val st = checkWrappedStatus(today)
        return when (st.phase) {
            Phase.READY -> dismissedYear != st.year
            Phase.BUILDING, Phase.COOKING, Phase.INSUFFICIENT_DATA -> true
        }
    }

    fun dismissHomeCard(year: Int = defaultYear()) {
        dismissedYear = year
        runCatching { store.putInt("dismissedYear", year) }
    }

    fun checkWrappedStatus(
        today: LocalDate = localToday(),
        all: List<Play> = Plays.all,
        known: List<Track> = Library.known(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): AutoStatus {
        val currentYear = defaultYear(today)
        lockYearsBefore(currentYear)

        val simulated = simulatedDec1Year == currentYear
        val naturalPhase = phase(today)
        val wrap = of(currentYear, all, known, zone, upToNov15 = !simulated)
        val totalMinutes = wrap.seconds / 60L

        if (!simulated && (naturalPhase == Phase.BUILDING || naturalPhase == Phase.COOKING)) {
            return AutoStatus(
                year = currentYear,
                phase = naturalPhase,
                songsListened = wrap.songs,
                uniqueArtists = wrap.artists,
                totalMinutesSoFar = totalMinutes,
                isGenerated = false,
                isFullWrapped = false,
            )
        }

        val existing = savedResults.firstOrNull { it.year == currentYear }
        val result = if (existing == null || (simulated && !existing.isFullWrapped && wrap.songs >= MIN_UNIQUE_SONGS)) {
            generateWrapped(currentYear, all, known, zone, includePostCutoff = simulated)
        } else {
            existing
        }

        val eligible = result.isFullWrapped && wrap.songs >= MIN_UNIQUE_SONGS && wrap.artists >= MIN_UNIQUE_ARTISTS
        return AutoStatus(
            year = currentYear,
            phase = if (eligible) Phase.READY else Phase.INSUFFICIENT_DATA,
            songsListened = wrap.songs,
            uniqueArtists = wrap.artists,
            totalMinutesSoFar = result.totalMinutes,
            isGenerated = true,
            isFullWrapped = eligible,
            isSimulated = simulated,
            top3Fallback = if (eligible) emptyList() else wrap.topSongs.take(3),
        )
    }

    fun simulateDec1(today: LocalDate = localToday()): AutoStatus {
        val currentYear = defaultYear(today)
        simulatedDec1Year = currentYear
        dismissedYear = 0
        generateWrapped(currentYear, Plays.all, Library.known(), includePostCutoff = true)
        return checkWrappedStatus(today)
    }

    fun generateWrapped(
        year: Int = defaultYear(),
        all: List<Play> = Plays.all,
        known: List<Track> = Library.known(),
        zone: ZoneId = ZoneId.systemDefault(),
        includePostCutoff: Boolean = true,
    ): SavedResult {
        val wrap = of(year, all, known, zone, upToNov15 = !includePostCutoff)
        val eligible = wrap.songs >= MIN_UNIQUE_SONGS && wrap.artists >= MIN_UNIQUE_ARTISTS
        val top50 = of(year, all, known, zone, upToNov15 = !includePostCutoff, songLimit = TOP_PLAYLIST_LIMIT).topSongs
        val totalMinutes = wrap.seconds / 60L

        val result = SavedResult(
            year = year,
            userId = if (Account.signedIn) "account" else "local",
            totalMinutes = totalMinutes,
            topSongIds = top50.map { it.first.id },
            topArtists = wrap.topArtists.take(5).map { it.name },
            soundStatus = wrap.soundStatus,
            firstSong = wrap.firstSong?.title.orEmpty(),
            uniqueSongs = wrap.songs,
            uniqueArtists = wrap.artists,
            isFullWrapped = eligible,
            isLocked = year < defaultYear(),
            generatedAt = System.currentTimeMillis(),
        )

        savedResults = (listOf(result) + savedResults.filterNot { it.year == year }).sortedByDescending { it.year }
        Store.write(RESULTS_FILE, savedResults)

        if (eligible && top50.isNotEmpty()) {
            val playlistTitle = autoPlaylistName(year)
            if (Playlists.all.none { it.name.equals(playlistTitle, ignoreCase = true) }) {
                Playlists.create(playlistTitle, top50.map { it.first })
            }
        }
        return result
    }

    private fun lockYearsBefore(year: Int) {
        var changed = false
        val updated = savedResults.map { r ->
            if (r.year < year && !r.isLocked) {
                changed = true
                r.copy(isLocked = true)
            } else r
        }
        if (changed) {
            savedResults = updated
            Store.write(RESULTS_FILE, savedResults)
        }
    }

    fun of(
        year: Int,
        all: List<Play> = Plays.all,
        known: List<Track> = Library.known(),
        zone: ZoneId = ZoneId.systemDefault(),
        upToNov15: Boolean = false,
        songLimit: Int = 5,
    ): Year {
        val within = all.filter { play ->
            val zdt = Instant.ofEpochMilli(play.at).atZone(zone)
            val y = play.yearIn(zone)
            if (y != year) return@filter false
            if (play.durationMs > 0L && play.durationMs <= 30_000L) return@filter false
            if (!upToNov15) true
            else zdt.monthValue < Month.NOVEMBER.value || (zdt.month == Month.NOVEMBER && zdt.dayOfMonth <= 15)
        }
        val byId = known.associateBy { it.id }

        val counts = within.groupingBy { it.id }.eachCount()
        val latest = within.groupBy { it.id }.mapValues { (_, plays) -> plays.maxOf { it.at } }

        val topSongs = counts.mapNotNull { (id, count) -> byId[id]?.let { it to count } }
            .sortedWith(
                compareByDescending<Pair<Track, Int>> { it.second }
                    .thenByDescending { latest[it.first.id] ?: 0L },
            )

        val topArtists = topSongs
            .filter { it.first.artist.isNotBlank() }
            .groupBy { it.first.artist.substringBefore(",").trim() }
            .map { (name, rows) ->
                Plays.Tally(
                    name = name,
                    id = rows.firstNotNullOfOrNull { it.first.artistId },
                    thumbnail = rows.firstNotNullOfOrNull { it.first.thumbnail },
                    plays = rows.sumOf { it.second },
                    songs = rows.size,
                )
            }
            .sortedWith(compareByDescending<Plays.Tally> { it.plays }.thenByDescending { it.songs })

        val months = MutableList(12) { 0 }
        within.forEach { months[Instant.ofEpochMilli(it.at).atZone(zone).monthValue - 1]++ }
        val busiest = months.indices.maxByOrNull { months[it] }?.takeIf { months[it] > 0 }

        val totalSeconds = within.sumOf { play ->
            when {
                play.durationMs > 0L -> play.durationMs / 1000L
                else -> (byId[play.id]?.durationSeconds ?: 0).toLong()
            }
        }
        val eligible = counts.size >= MIN_UNIQUE_SONGS && topArtists.size >= MIN_UNIQUE_ARTISTS
        val soundStatus = when {
            !eligible -> "Not enough data"
            totalSeconds / 60 >= 20_000 -> "Sound Explorer"
            topArtists.size >= 40 -> "Genre Voyager"
            counts.size >= 150 -> "Curator"
            else -> "Loyal Listener"
        }
        val firstTrack = within.minByOrNull { it.at }?.let { byId[it.id] }

        return Year(
            year = year,
            plays = within.size,
            seconds = totalSeconds,
            songs = counts.size,
            artists = topArtists.size,
            topSongs = topSongs.take(songLimit),
            topArtists = topArtists.take(5),
            bestMonth = busiest?.let { Month.of(it + 1) to months[it] },
            months = months,
            isLocked = year < defaultYear(),
            soundStatus = soundStatus,
            firstSong = firstTrack,
        )
    }
}

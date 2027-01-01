package com.blazify.desktop.data

import java.time.LocalDate
import java.time.Month
import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WrappedTest {

    private val zone = ZoneOffset.UTC

    private fun at(year: Int, month: Int, day: Int) =
        ZonedDateTime.of(year, month, day, 12, 0, 0, 0, zone).toInstant().toEpochMilli()

    private fun track(id: String, artist: String, seconds: Int?) =
        Track(id = id, title = "Song $id", artist = artist, thumbnail = null, durationSeconds = seconds)

    @Test
    fun dynamicYearAndPhasesWorkForever() {
        assertEquals(Wrapped.Phase.BUILDING, Wrapped.phase(LocalDate.of(2027, 1, 1)))
        assertEquals(Wrapped.Phase.BUILDING, Wrapped.phase(LocalDate.of(2028, 11, 15)))
        assertEquals(Wrapped.Phase.COOKING, Wrapped.phase(LocalDate.of(2028, 11, 16)))
        assertEquals(Wrapped.Phase.COOKING, Wrapped.phase(LocalDate.of(2028, 11, 30)))
        assertEquals(Wrapped.Phase.READY, Wrapped.phase(LocalDate.of(2029, 12, 1)))
        assertFalse(Wrapped.isSeason(LocalDate.of(2027, 11, 30)))
        assertTrue(Wrapped.isSeason(LocalDate.of(2027, 12, 1)))
        assertFalse(Wrapped.shouldShowOnHome(LocalDate.of(2027, 1, 1)))
        assertFalse(Wrapped.shouldShowOnHome(LocalDate.of(2027, 11, 20)))
        assertEquals("Your Top Songs 2028", Wrapped.autoPlaylistName(2028))
        assertEquals("https://music.youtube.com/watch?v=abc123XYZ00", Wrapped.youtubePlaybackUrl("abc123XYZ00"))
    }

    @Test
    fun aYearAddsUpAndFiltersShortPlays() {
        val a = track("a", "Alpha, Guest", 200)
        val b = track("b", "Beta", 100)
        val plays = listOf(
            Play("a", at(2027, 3, 1), wrappedYear = 2027, durationMs = 200_000L),
            Play("a", at(2027, 3, 2), wrappedYear = 2027, durationMs = 200_000L),
            Play("b", at(2027, 5, 1), wrappedYear = 2027, durationMs = 100_000L),
            // <= 30 seconds must be ignored for Wrapped counting
            Play("b", at(2027, 5, 2), wrappedYear = 2027, durationMs = 25_000L),
            Play("a", at(2026, 3, 1), wrappedYear = 2026, durationMs = 200_000L),
        )
        val year = Wrapped.of(2027, plays, listOf(a, b), zone)

        assertEquals(3, year.plays)
        assertEquals(500, year.seconds)
        assertEquals(2, year.songs)
        assertEquals(2, year.artists)
        assertEquals("a", year.topSongs.first().first.id)
        assertEquals("Alpha", year.topArtists.first().name)
        assertEquals(Month.MARCH to 2, year.bestMonth)
        assertEquals(listOf(2027, 2026), Wrapped.years(plays, zone, LocalDate.of(2027, 6, 1)))
    }
}

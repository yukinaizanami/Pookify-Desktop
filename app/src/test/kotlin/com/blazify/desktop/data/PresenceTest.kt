package com.blazify.desktop.data

import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Blazify Project (C) 2026
 * Licensed under GPL-3.0
 */
class PresenceTest {

    @Test
    fun `builds Spotify-like clickable Discord activity for YouTube Music`() {
        val track = Track(
            id = "dQw4w9WgXcQ",
            title = "Let Her Go",
            artist = "Passenger",
            thumbnail = "https://example.com/art.jpg",
            durationSeconds = 252,
        )

        val payload = Presence.buildActivityJson(
            track = track,
            positionSeconds = 10.0,
            platform = Presence.Platform.YtMusic,
            showArtwork = true,
            showLink = true,
            nowMs = 1_000_000L,
        )

        assertEquals(2, payload["type"]?.jsonPrimitive?.int)
        assertEquals("Pookify", payload["name"]?.jsonPrimitive?.content)
        assertEquals(2, payload["status_display_type"]?.jsonPrimitive?.int)
        assertEquals("https://music.youtube.com/watch?v=dQw4w9WgXcQ", payload["details_url"]?.jsonPrimitive?.content)
        assertEquals("https://music.youtube.com/search?q=Passenger", payload["state_url"]?.jsonPrimitive?.content)

        val assets = payload["assets"]!!.jsonObject
        assertEquals("https://music.youtube.com/watch?v=dQw4w9WgXcQ", assets["large_url"]?.jsonPrimitive?.content)

        val btn = payload["buttons"]!!.jsonArray.first().jsonObject
        assertEquals("Listen on YouTube Music", btn["label"]?.jsonPrimitive?.content)
        assertEquals("https://music.youtube.com/watch?v=dQw4w9WgXcQ", btn["url"]?.jsonPrimitive?.content)
    }

    @Test
    fun `uses resolved Apple Music URL when Apple Music platform is selected`() {
        val track = Track(
            id = "abc123",
            title = "Let Her Go",
            artist = "Passenger",
            thumbnail = null,
            durationSeconds = 252,
        )

        val payload = Presence.buildActivityJson(
            track = track,
            positionSeconds = 0.0,
            platform = Presence.Platform.AppleMusic,
            showArtwork = true,
            showLink = true,
            appleMusicUrl = "https://music.apple.com/us/album/let-her-go/123?i=456",
        )

        assertEquals(
            "https://music.apple.com/us/album/let-her-go/123?i=456",
            payload["details_url"]?.jsonPrimitive?.content,
        )
        assertEquals(
            "https://music.apple.com/search?term=Passenger",
            payload["state_url"]?.jsonPrimitive?.content,
        )
        assertEquals(
            "https://music.apple.com/us/album/let-her-go/123?i=456",
            payload["assets"]!!.jsonObject["large_url"]?.jsonPrimitive?.content,
        )
        assertEquals(
            "Listen on Apple Music",
            payload["buttons"]!!.jsonArray.first().jsonObject["label"]?.jsonPrimitive?.content,
        )
    }

    @Test
    fun `builds clean Both YouTube Music and Spotify buttons and paused state`() {
        val nonce = System.nanoTime()
        val track = Track(
            id = "testUncachedId_$nonce",
            title = "Test Uncached Song $nonce (Official Video)",
            artist = "Test Artist",
            thumbnail = "https://example.com/art.jpg",
            durationSeconds = 213,
        )

        val payload = Presence.buildActivityJson(
            track = track,
            positionSeconds = 12.0,
            playing = false,
            platform = Presence.Platform.Both,
            showArtwork = true,
            showLink = true,
        )

        assertEquals("Paused • Test Artist", payload["state"]?.jsonPrimitive?.content)
        val buttons = payload["buttons"]!!.jsonArray
        assertEquals(2, buttons.size)
        assertEquals("Listen on YouTube Music", buttons[0].jsonObject["label"]?.jsonPrimitive?.content)
        assertEquals("Listen on Spotify", buttons[1].jsonObject["label"]?.jsonPrimitive?.content)
        val spUrl = buttons[1].jsonObject["url"]?.jsonPrimitive?.content.orEmpty()
        assertEquals("https://open.spotify.com/search/Test%20Artist%20Test%20Uncached%20Song%20$nonce", spUrl)

        Presence.rememberSpotifyTrack("otherTestId_$nonce", "4PTG3Z6ehGkBFwjybzWkR8", "Test Uncached Song $nonce", "Test Artist")
        assertEquals("4PTG3Z6ehGkBFwjybzWkR8", Presence.cachedSpotifyId(track))
        assertEquals("https://open.spotify.com/track/4PTG3Z6ehGkBFwjybzWkR8", Presence.spotifyUrlFor(track))
    }

    @Test
    fun `builds Play on Pookify button with smart redirect and GitHub fallback button`() {
        val track = Track(
            id = "dQw4w9WgXcQ",
            title = "Never Gonna Give You Up",
            artist = "Rick Astley",
            thumbnail = "https://example.com/art.jpg",
            durationSeconds = 213,
        )

        val payload = Presence.buildActivityJson(
            track = track,
            positionSeconds = 10.0,
            playing = true,
            platform = Presence.Platform.Pookify,
        )

        val buttons = payload["buttons"]!!.jsonArray
        assertEquals(2, buttons.size)
        assertEquals("Listen on Pookify", buttons[0].jsonObject["label"]?.jsonPrimitive?.content)
        val playUrl = buttons[0].jsonObject["url"]?.jsonPrimitive?.content.orEmpty()
        assertTrue(playUrl.startsWith("https://yukinaizanami.github.io/pookify/play.html?v=dQw4w9WgXcQ"))
        assertEquals("Listen to Gaytube", buttons[1].jsonObject["label"]?.jsonPrimitive?.content)
        assertEquals("https://music.youtube.com/watch?v=dQw4w9WgXcQ", buttons[1].jsonObject["url"]?.jsonPrimitive?.content)
        assertEquals(Presence.Platform.Pookify, Presence.Platform.fromId(null))
    }

    @Test
    fun `sanitizes non-http artwork and caps long Play on Pookify URL`() {
        val track = Track(
            id = "dQw4w9WgXcQ",
            title = "Song ".repeat(100),
            artist = "Artist ".repeat(80),
            thumbnail = "/local/path/cover.jpg",
            durationSeconds = 200,
        )

        val payload = Presence.buildActivityJson(
            track = track,
            positionSeconds = 10.0,
            playing = true,
            platform = Presence.Platform.Pookify,
        )

        assertEquals("pookify", payload["assets"]!!.jsonObject["large_image"]?.jsonPrimitive?.content)
        val playUrl = payload["buttons"]!!.jsonArray[0].jsonObject["url"]?.jsonPrimitive?.content.orEmpty()
        assertTrue(playUrl.length <= 512)
        assertTrue(playUrl.startsWith("https://yukinaizanami.github.io/pookify/play.html?v=dQw4w9WgXcQ"))
    }
}

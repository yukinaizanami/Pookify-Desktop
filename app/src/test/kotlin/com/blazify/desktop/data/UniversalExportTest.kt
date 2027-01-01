package com.blazify.desktop.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class UniversalExportTest {

    private val tracks = listOf(
        ExportTrack(
            title = "Run Away With Me",
            artist = "Carly Rae Jepsen",
            album = "Emotion",
            durationSec = 251,
            youtubeId = "TeccAtqd5K8",
            isrc = "USUM71506667",
            spotifyUrl = "https://open.spotify.com/track/5e0vgBWfwP4p1V4W4gG2mZ",
        ),
        ExportTrack(
            title = "Starlight",
            artist = "Yuki",
            durationSec = 180,
            youtubeId = "ZyX98765432",
        ),
    )

    @Test
    fun generatesCrossPlatformUrlsAndCompressedWebHub() {
        val ytBatches = UniversalExport.youtubeBatchPlaylistUrls(tracks)
        assertEquals(listOf("https://www.youtube.com/watch_videos?video_ids=TeccAtqd5K8,ZyX98765432"), ytBatches)
        assertEquals(
            "https://open.spotify.com/track/5e0vgBWfwP4p1V4W4gG2mZ",
            UniversalExport.trackUrl(tracks[0], CrossShareTarget.SPOTIFY),
        )
        assertTrue(UniversalExport.trackUrl(tracks[1], CrossShareTarget.JIOSAAVN).startsWith("https://www.jiosaavn.com/search/song/"))
        assertTrue(UniversalExport.trackUrl(tracks[1], CrossShareTarget.GAANA).startsWith("https://gaana.com/search/"))
        assertTrue(UniversalExport.trackUrl(tracks[1], CrossShareTarget.TIDAL).startsWith("https://listen.tidal.com/search?q="))

        val hub = UniversalExport.buildUniversalShareUrl("Synth Dreams", tracks)
        val roundTrip = UniversalExport.parseUniversalShareUrl(hub)
        assertNotNull(roundTrip)
        assertEquals("Synth Dreams", roundTrip.first)
        assertEquals("USUM71506667", roundTrip.second[0].isrc)

        val largePlaylist = (1..120).map { idx ->
            ExportTrack(
                title = "Long Track Title Number $idx",
                artist = "Artist $idx",
                album = "Album $idx",
                durationSec = 200,
                youtubeId = "dX3k_QDnzHE",
            )
        }
        val qrSafe = UniversalExport.buildQrShareUrl("Mega Playlist", largePlaylist)
        assertTrue(qrSafe.length <= 2150)
        assertNotNull(UniversalExport.parseUniversalShareUrl(qrSafe))
    }
}

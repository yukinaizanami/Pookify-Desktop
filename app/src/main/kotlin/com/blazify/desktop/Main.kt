package com.blazify.desktop

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.rememberWindowState
import com.blazify.desktop.data.Account
import com.blazify.desktop.data.Catalogue
import com.blazify.desktop.data.Library
import com.blazify.desktop.data.MediaKeys
import com.blazify.desktop.data.Offline
import com.blazify.desktop.data.Panel
import com.blazify.desktop.data.Paxsenix
import com.blazify.desktop.data.Presence
import com.blazify.desktop.data.Track
import com.blazify.desktop.together.Together
import com.blazify.desktop.ui.TitleBar
import com.blazify.desktop.ui.AppShell
import com.blazify.desktop.ui.Blaze
import com.blazify.desktop.ui.BlazifyTheme
import com.blazify.desktop.ui.DesktopScale
import com.blazify.desktop.ui.blazifyMark
import com.blazify.desktop.ui.MiniPlayer
import com.blazify.desktop.ui.ThemeState
import com.blazify.desktop.ui.WindowMode

/**
 * Blazify Project (C) 2026
 * Licensed under GPL-3.0
 */

fun main(args: Array<String>) {
    // Before the window, so the very first fetch already knows whose it is.
    Account.restore()
    // Apple's key takes a while to read and everything else waits on it. Read
    // now, while the window is still being built and nobody is looking at an
    // empty lyric sheet.
    Paxsenix.warmKey()
    // Covers and lyrics for anything kept before those were saved alongside.
    Offline.catchUp()
    // Answer the desktop when it asks what is playing, so the media key on a
    // keyboard reaches this rather than nothing.
    Panel.start()
    // Read before the first frame, not during it — a restored song makes the
    // shell ask whether it is liked while it is still being composed.
    Library.warm()
    // Put back the queue the window closed on, paused where it stopped.
    PlayerState.restore()
    // Play any song opened via pookify://play deep-link from Discord / browser.
    launchPlayLinkIfPresent(args)
    // A kill, a crash or a power cut skips the close handler; this does not.
    Runtime.getRuntime().addShutdownHook(
        Thread {
            PlayerState.remember()
            Presence.shutdown()
        },
    )
    run()
}

private fun launchPlayLinkIfPresent(args: Array<String>) {
    val listenRaw = args.firstOrNull {
        it.startsWith("pookify://listen", ignoreCase = true) ||
            it.startsWith("https://yukinaizanami.github.io/pookify/listen", ignoreCase = true)
    }
    if (listenRaw != null) {
        runCatching {
            val uri = java.net.URI(listenRaw)
            val code = uri.rawQuery.orEmpty().split('&').mapNotNull { pair ->
                val idx = pair.indexOf('=')
                if (idx <= 0) null
                else pair.take(idx) to java.net.URLDecoder.decode(pair.substring(idx + 1), Charsets.UTF_8.name())
            }.toMap().let { it["code"] ?: it["room"] }?.trim()
            if (!code.isNullOrBlank()) {
                Together.join(code)
            }
        }
        return
    }
    val raw = args.firstOrNull {
        it.startsWith("pookify://play", ignoreCase = true) ||
            it.startsWith("https://yukinaizanami.github.io/pookify/play", ignoreCase = true)
    } ?: return
    Thread({
        runCatching {
            val uri = java.net.URI(raw)
            val params = uri.rawQuery.orEmpty().split('&').mapNotNull { pair ->
                val idx = pair.indexOf('=')
                if (idx <= 0) null
                else {
                    val k = java.net.URLDecoder.decode(pair.take(idx), Charsets.UTF_8.name())
                    val v = java.net.URLDecoder.decode(pair.substring(idx + 1), Charsets.UTF_8.name())
                    k to v
                }
            }.toMap()
            val videoId = params["v"]?.trim()?.takeIf { it.length == 11 }
            val title = params["t"]?.trim().orEmpty()
            val artist = params["a"]?.trim().orEmpty()
            val query = params["q"]?.trim().orEmpty().ifBlank { "$artist $title".trim() }
            if (videoId != null) {
                val resolved = kotlinx.coroutines.runBlocking {
                    Catalogue.songs(listOf(videoId)).getOrNull()?.firstOrNull()
                }
                PlayerState.startRadio(
                    resolved ?: Track(
                        id = videoId,
                        title = title.ifBlank { "Pookify Track" },
                        artist = artist,
                        thumbnail = null,
                        durationSeconds = null,
                    ),
                )
            } else if (query.isNotBlank()) {
                val track = kotlinx.coroutines.runBlocking {
                    Catalogue.search(query).getOrDefault(emptyList()).firstOrNull()
                }
                if (track != null) PlayerState.startRadio(track)
            }
        }
    }, "pookify-deeplink").apply {
        isDaemon = true
        start()
    }
}

private fun run() = application {
    val state = rememberWindowState(
        // Opened at the size of the screen. Every page here is rails of
        // artwork and lists of songs, and both are the sort of thing where a
        // window covering two thirds of a monitor is two thirds of a page —
        // the first thing anybody did was drag it bigger.
        placement = WindowPlacement.Maximized,
        // What it goes back to when it stops being maximised: wide enough for
        // the rail, the content and the queue panel side by side, which is the
        // layout the whole app is built around.
        size = DesktopScale.size(DpSize(1180.dp, 760.dp)),
    )

    // Closing the window ends the application.
    //
    // It used to hide instead, and stay alive behind an icon in the bar. That
    // is a reasonable thing for a music player to do and it was the wrong
    // thing here: closing the window looks like quitting, so people then
    // opened it again from the launcher — which started a second copy, with
    // the first still playing somewhere they could not see. A player you have
    // to hunt for in order to stop is worse than one that stops when you
    // close it.

    // The small window replaces the big one rather than joining it. Two windows
    // of the same player, both live, is a confusion — which one is in charge?
    val mini = WindowMode.mini

    val miniState = rememberWindowState(
        size = DesktopScale.size(DpSize(430.dp, 118.dp)),
        position = WindowPosition.Aligned(Alignment.BottomEnd),
    )

    // Told to whoever needs to know when nobody can see the window.
    LaunchedEffect(state) {
        snapshotFlow { state.isMinimized }.collect(WindowMode::noteMinimised)
    }

    if (mini) {
        Window(
            onCloseRequest = WindowMode::full,
            icon = blazifyMark,
            state = miniState,
            title = "Pookify",
            resizable = false,
            alwaysOnTop = true,
            onKeyEvent = { Shortcuts.handle(it, typing = false) },
        ) {
            val dark = ThemeState.isDark()
            LaunchedEffect(dark) { TitleBar.follow(window, dark) }
            DesktopScale.Apply {
                BlazifyTheme(dark = dark) {
                    MiniPlayer(onExpand = WindowMode::full)
                }
            }
        }
    }

    Window(
        onCloseRequest = {
            // Written before the process goes, so the next launch opens on
            // exactly what this one closed on.
            PlayerState.remember()
            // Hand the keyboard's media keys back to Windows before going.
            MediaKeys.stop()
            Presence.shutdown()
            exitApplication()
        },
        state = state,
        visible = !mini,
        title = "Pookify",
        // The dock, the switcher and the title bar all ask the window itself
        // what it looks like, and get nothing unless it is told.
        icon = blazifyMark,
        // Claimed at the window rather than on any one control, so the keys
        // work wherever you happen to be looking.
        onKeyEvent = { Shortcuts.handle(it, typing = Typing.active) },
    ) {
        window.minimumSize = java.awt.Dimension(DesktopScale.pixels(940), DesktopScale.pixels(600))

        val dark = ThemeState.isDark()
        LaunchedEffect(dark) { TitleBar.follow(window, dark) }
        // At 150% and the like, drawn at that size rather than at 100%.
        DesktopScale.Apply {
            BlazifyTheme(dark = dark) { AppShell() }
        }
    }
}

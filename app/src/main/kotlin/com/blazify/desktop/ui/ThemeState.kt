package com.blazify.desktop.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.prefs.Preferences

/**
 * Blazify Project (C) 2026
 * Licensed under GPL-3.0
 */

/**
 * Which appearance the window uses, remembered between runs.
 *
 * Stored in the platform preference store rather than a file of our own — it
 * lands in the registry on Windows and under ~/.java on Linux, and needs no
 * path handling on either.
 */
object ThemeState {
    private val store = Preferences.userRoot().node("com/blazify/desktop")
    private const val KEY = "themeMode"

    var mode: ThemeMode by mutableStateOf(
        runCatching { ThemeMode.valueOf(store.get(KEY, ThemeMode.System.name)) }
            .getOrDefault(ThemeMode.System),
    )
        private set

    fun set(value: ThemeMode) {
        mode = value
        runCatching { store.put(KEY, value.name) }
    }

    /** Step through the three, which is what a single toggle button does. */
    fun cycle() = set(
        when (mode) {
            ThemeMode.System -> ThemeMode.Dark
            ThemeMode.Dark -> ThemeMode.Light
            ThemeMode.Light -> ThemeMode.System
        },
    )

    /**
     * Whether to draw dark right now.
     *
     * For [ThemeMode.System], queries the OS appearance (macOS, Windows, Linux
     * GNOME/GTK) with a short cache so recompositions never block on a process.
     */
    fun isDark(): Boolean = when (mode) {
        ThemeMode.System -> detectSystemDark()
        ThemeMode.Dark -> true
        ThemeMode.Light -> false
    }

    @Volatile private var cachedSystemDark: Boolean = true
    @Volatile private var lastDetectMs: Long = 0L
    private const val DETECT_TTL_MS = 10_000L

    private fun detectSystemDark(): Boolean {
        val now = System.currentTimeMillis()
        if (lastDetectMs != 0L && now - lastDetectMs < DETECT_TTL_MS) {
            return cachedSystemDark
        }
        val os = System.getProperty("os.name").orEmpty().lowercase()
        val detected = runCatching {
            when {
                os.contains("mac") -> {
                    val out = runCommand("defaults", "read", "-g", "AppleInterfaceStyle")
                    out.contains("dark", ignoreCase = true)
                }
                os.contains("win") -> {
                    val out = runCommand(
                        "reg", "query",
                        """HKCU\Software\Microsoft\Windows\CurrentVersion\Themes\Personalize""",
                        "/v", "AppsUseLightTheme",
                    )
                    // 0x0 = dark, 0x1 = light
                    !out.contains("0x1")
                }
                else -> {
                    val gsettings = runCommand("gsettings", "get", "org.gnome.desktop.interface", "color-scheme")
                    when {
                        gsettings.contains("prefer-dark", ignoreCase = true) -> true
                        gsettings.contains("prefer-light", ignoreCase = true) -> false
                        else -> {
                            val gtk = System.getenv("GTK_THEME").orEmpty()
                            if (gtk.contains("dark", ignoreCase = true)) true
                            else if (gtk.contains("light", ignoreCase = true)) false
                            else true
                        }
                    }
                }
            }
        }.getOrDefault(true)
        cachedSystemDark = detected
        lastDetectMs = now
        return detected
    }

    private fun runCommand(vararg cmd: String): String {
        val proc = ProcessBuilder(*cmd)
            .redirectErrorStream(true)
            .start()
        val text = proc.inputStream.bufferedReader().readText()
        proc.waitFor()
        return text
    }
}

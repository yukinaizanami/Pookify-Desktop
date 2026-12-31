package com.blazify.desktop.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.TargetDataLine

/**
 * Pookify Project (C) 2026
 * Licensed under GPL-3.0
 *
 * Key-free progressive acoustic song recognition (Shazam DejaVu FFT engine):
 * - Captures mono PCM from the system microphone (trying 44.1 kHz, 48 kHz, or 16 kHz)
 * - Runs progressive probes at 4.2 s and 8.0 s while recording continues, falling back
 *   to the full 12.0 s sample only if needed
 * - Stores local recognition history and remembers matched Spotify track metadata
 */
object Recognise {

    private const val HISTORY_FILE = "recognise-history.json"
    private const val MAX_HISTORY = 30
    private const val MAX_RECORDING_MS = 10_500L
    private const val STAGE_1_MS = 3_200L
    private const val STAGE_2_MS = 6_500L
    private const val SILENCE_PEAK_THRESHOLD = 45

    private val CANDIDATE_RATES = listOf(44100f, 48000f, 16000f)

    /** Built-in acoustic recognition requires no external API key. */
    val ready: Boolean = true

    /** Whether any supported microphone capture line can be opened on this machine. */
    val canListen: Boolean
        get() = bestSupportedFormat() != null

    var stageLabel by mutableStateOf("Listening…")
        private set

    var history by mutableStateOf(Store.read<Heard>(HISTORY_FILE))
        private set

    @Serializable
    data class Heard(
        val title: String,
        val artist: String,
        val album: String? = null,
        val artwork: String? = null,
        val genre: String? = null,
        val releaseDate: String? = null,
        val spotifyUrl: String? = null,
        val youtubeVideoId: String? = null,
        val isrc: String? = null,
        val recognizedAt: Long = System.currentTimeMillis(),
    )

    sealed interface Answer {
        data class Found(val song: Heard) : Answer
        data object Unknown : Answer
        data class Trouble(val why: String) : Answer
    }

    fun clearHistory() {
        history = emptyList()
        Store.write(HISTORY_FILE, history)
    }

    private fun recordHit(song: Heard) {
        val updated = (listOf(song) + history.filterNot {
            it.title.equals(song.title, ignoreCase = true) &&
                it.artist.equals(song.artist, ignoreCase = true)
        }).take(MAX_HISTORY)
        history = updated
        Store.write(HISTORY_FILE, updated)
    }

    suspend fun listen(): Answer = withContext(Dispatchers.IO) {
        val format = bestSupportedFormat()
            ?: return@withContext Answer.Trouble("No microphone input is available")

        val info = DataLine.Info(TargetDataLine::class.java, format)
        val line = runCatching { (AudioSystem.getLine(info) as TargetDataLine).apply { open(format); start() } }
            .getOrElse { return@withContext Answer.Trouble("Couldn't open the microphone: ${it.message ?: "permission or device busy"}") }

        val sampleRate = format.sampleRate.toInt()
        val captured = ByteArrayOutputStream(sampleRate * 2 * 12)
        val chunk = ByteArray(4096)
        var earlyHit: Heard? = null
        var lastError: Throwable? = null
        var activeProbe: Deferred<Result<Heard>>? = null
        var stage1Sent = false
        var stage2Sent = false

        stageLabel = "Listening…"

        try {
            coroutineScope {
                val startTime = System.currentTimeMillis()
                try {
                    while (isActive) {
                        val elapsed = System.currentTimeMillis() - startTime
                        if (elapsed >= MAX_RECORDING_MS) break

                        val read = line.read(chunk, 0, chunk.size)
                        if (read > 0) captured.write(chunk, 0, read)

                        val probe = activeProbe
                        if (probe != null && probe.isCompleted) {
                            activeProbe = null
                            probe.await().fold(
                                onSuccess = { earlyHit = it },
                                onFailure = { lastError = it },
                            )
                            if (earlyHit != null) break
                        }

                        if (activeProbe == null) {
                            if (!stage1Sent && elapsed >= STAGE_1_MS) {
                                stage1Sent = true
                                val snapshot = captured.toByteArray()
                                val (_, peak) = ShazamFingerprinter.computeRmsAndPeak(snapshot)
                                if (peak >= SILENCE_PEAK_THRESHOLD) {
                                    stageLabel = "Matching sample…"
                                    activeProbe = async(Dispatchers.Default) {
                                        querySnapshot(snapshot, sampleRate)
                                    }
                                }
                            } else if (!stage2Sent && elapsed >= STAGE_2_MS) {
                                stage2Sent = true
                                val snapshot = captured.toByteArray()
                                val (_, peak) = ShazamFingerprinter.computeRmsAndPeak(snapshot)
                                if (peak >= SILENCE_PEAK_THRESHOLD) {
                                    stageLabel = "Matching extended sample…"
                                    activeProbe = async(Dispatchers.Default) {
                                        querySnapshot(snapshot, sampleRate)
                                    }
                                }
                            }
                        }
                    }
                } finally {
                    runCatching { line.stop() }
                    runCatching { line.close() }
                }

                if (earlyHit == null && activeProbe != null) {
                    stageLabel = "Finishing match…"
                    activeProbe!!.await().fold(
                        onSuccess = { earlyHit = it },
                        onFailure = { lastError = it },
                    )
                }

                if (earlyHit == null) {
                    val fullPcm = captured.toByteArray()
                    val (_, fullPeak) = ShazamFingerprinter.computeRmsAndPeak(fullPcm)
                    if (fullPeak < SILENCE_PEAK_THRESHOLD) {
                        return@coroutineScope Answer.Trouble(
                            "No audio detected. Move the microphone closer to the speaker and try again.",
                        )
                    }
                    stageLabel = "Matching full sample…"
                    val finalResult = querySnapshot(fullPcm, sampleRate)
                    finalResult.fold(
                        onSuccess = { hit -> earlyHit = hit },
                        onFailure = { err -> lastError = err },
                    )
                }

                val match = earlyHit
                if (match != null) {
                    recordHit(match)
                    val spotifyId = match.spotifyUrl?.let { SpotifyTrackCache.parseTrackId(it) }
                    if (!spotifyId.isNullOrBlank()) {
                        val keyId = match.youtubeVideoId
                            ?: "shazam:${SpotifyTrackCache.normalizeMetaKey(match.artist, match.title)}"
                        Presence.rememberSpotifyTrack(keyId, spotifyId, match.title, match.artist)
                    }
                    return@coroutineScope Answer.Found(match)
                }

                val message = lastError?.message.orEmpty()
                if (message.contains("No match", ignoreCase = true)) {
                    Answer.Unknown
                } else {
                    Answer.Trouble(message.ifBlank { "No match found" })
                }
            }
        } finally {
            runCatching { line.stop() }
            runCatching { line.close() }
        }
    }

    private suspend fun querySnapshot(rawPcm: ByteArray, sampleRateHz: Int): Result<Heard> {
        val conditioned16k = ShazamFingerprinter.resampleAndCondition16kMono(rawPcm, sampleRateHz)
        if (conditioned16k.size < 3200) {
            return Result.failure(IllegalStateException("Sample too short"))
        }
        val durationMs = ((conditioned16k.size / 2) * 1000L) / 16_000L
        val signature = ShazamFingerprinter.signatureFrom16kPcm(conditioned16k)
        return ShazamApiClient.recognize(signature, durationMs)
    }

    private fun bestSupportedFormat(): AudioFormat? =
        CANDIDATE_RATES.firstNotNullOfOrNull { rate ->
            val candidate = AudioFormat(rate, 16, 1, true, false)
            if (runCatching { AudioSystem.isLineSupported(DataLine.Info(TargetDataLine::class.java, candidate)) }.getOrDefault(false)) {
                candidate
            } else {
                null
            }
        }
}

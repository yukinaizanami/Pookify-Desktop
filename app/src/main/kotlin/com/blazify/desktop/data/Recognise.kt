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
import java.io.InputStream
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.Mixer
import javax.sound.sampled.TargetDataLine

/**
 * Pookify Project (C) 2026
 * Licensed under GPL-3.0
 *
 * Key-free progressive acoustic song & rhythm recognition:
 * - Supports External microphone and Internal ("In this device") system loopback capture
 * - Supports Music (Shazam DejaVu FFT), Rhythm (BPM/beat analysis + smart search), or Both
 * - Runs progressive probes at 3.2 s and 6.5 s, plus band-pass noise-filtered fallback at 10.5 s
 */
object Recognise {

    private const val HISTORY_FILE = "recognise-history.json"
    private const val MAX_HISTORY = 30
    private const val MAX_RECORDING_MS = 10_500L
    private const val STAGE_1_MS = 3_200L
    private const val STAGE_2_MS = 6_500L
    private const val SILENCE_PEAK_THRESHOLD = 20

    private val CANDIDATE_RATES = listOf(44100f, 48000f, 16000f)

    enum class Source {
        DEVICE,
        EXTERNAL,
    }

    enum class Mode {
        MUSIC,
        RHYTHM,
        BOTH,
    }

    val ready: Boolean = true

    val canListen: Boolean
        get() = bestSupportedFormat() != null || canCaptureDeviceLoopback()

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
        data class Rhythm(val bpm: Int, val energyLabel: String, val suggestedQuery: String) : Answer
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

    suspend fun listen(
        source: Source = Source.EXTERNAL,
        mode: Mode = Mode.BOTH,
    ): Answer = withContext(Dispatchers.IO) {
        if (source == Source.DEVICE) {
            return@withContext listenDeviceLoopback(mode)
        }

        val format = bestSupportedFormat()
            ?: return@withContext Answer.Trouble("No microphone input is available")

        val info = DataLine.Info(TargetDataLine::class.java, format)
        val line = runCatching { (AudioSystem.getLine(info) as TargetDataLine).apply { open(format); start() } }
            .getOrElse { return@withContext Answer.Trouble("Couldn't open the microphone: ${it.message ?: "permission or device busy"}") }

        val sampleRate = format.sampleRate.toInt()
        val chunk = ByteArray(4096)
        try {
            runProgressiveRecognition(sampleRate, mode) { line.read(chunk, 0, chunk.size) to chunk }
        } finally {
            runCatching { line.stop() }
            runCatching { line.close() }
        }
    }

    private suspend fun listenDeviceLoopback(mode: Mode): Answer = withContext(Dispatchers.IO) {
        // 1. Try Java Sound loopback / Stereo Mix / BlackHole / Monitor mixer if available
        val loopbackMixer = findLoopbackMixer()
        if (loopbackMixer != null) {
            val format = CANDIDATE_RATES.firstNotNullOfOrNull { rate ->
                val f = AudioFormat(rate, 16, 1, true, false)
                val info = DataLine.Info(TargetDataLine::class.java, f)
                if (runCatching { loopbackMixer.isLineSupported(info) }.getOrDefault(false)) f to info else null
            }
            if (format != null) {
                val line = runCatching {
                    (loopbackMixer.getLine(format.second) as TargetDataLine).apply { open(format.first); start() }
                }.getOrNull()
                if (line != null) {
                    val chunk = ByteArray(4096)
                    return@withContext try {
                        runProgressiveRecognition(format.first.sampleRate.toInt(), mode) {
                            line.read(chunk, 0, chunk.size) to chunk
                        }
                    } finally {
                        runCatching { line.stop() }
                        runCatching { line.close() }
                    }
                }
            }
        }

        // 2. Try PulseAudio / PipeWire monitor via `parec` on Linux
        val monitorDevice = findLinuxMonitorSource()
        if (monitorDevice != null) {
            val proc = runCatching {
                ProcessBuilder(
                    "parec",
                    "--format=s16le",
                    "--rate=44100",
                    "--channels=1",
                    "--device=$monitorDevice",
                ).redirectErrorStream(false).start()
            }.getOrNull()

            if (proc != null) {
                val stream: InputStream = proc.inputStream
                val chunk = ByteArray(4096)
                return@withContext try {
                    runProgressiveRecognition(44_100, mode) {
                        val n = stream.read(chunk, 0, chunk.size)
                        n to chunk
                    }
                } finally {
                    runCatching { proc.destroyForcibly() }
                }
            }
        }

        Answer.Trouble(
            "No internal device audio loopback found. On Linux ensure PipeWire/PulseAudio `parec` is installed; on Windows enable Stereo Mix; on macOS install BlackHole.",
        )
    }

    private suspend fun runProgressiveRecognition(
        sampleRate: Int,
        mode: Mode,
        readChunk: () -> Pair<Int, ByteArray>,
    ): Answer = coroutineScope {
        val captured = ByteArrayOutputStream(sampleRate * 2 * 12)
        var earlyHit: Heard? = null
        var lastError: Throwable? = null
        var activeProbe: Deferred<Result<Heard>>? = null
        var stage1Sent = false
        var stage2Sent = false

        stageLabel = "Listening…"
        val startTime = System.currentTimeMillis()

        while (isActive) {
            val elapsed = System.currentTimeMillis() - startTime
            if (elapsed >= MAX_RECORDING_MS) break

            val (read, chunk) = readChunk()
            if (read > 0) {
                captured.write(chunk, 0, read)
            } else if (read < 0) {
                break
            }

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
                            querySnapshot(snapshot, sampleRate, bandPass = false)
                        }
                    }
                } else if (!stage2Sent && elapsed >= STAGE_2_MS) {
                    stage2Sent = true
                    val snapshot = captured.toByteArray()
                    val (_, peak) = ShazamFingerprinter.computeRmsAndPeak(snapshot)
                    if (peak >= SILENCE_PEAK_THRESHOLD) {
                        stageLabel = "Matching extended sample…"
                        activeProbe = async(Dispatchers.Default) {
                            querySnapshot(snapshot, sampleRate, bandPass = false)
                        }
                    }
                }
            }
        }

        if (earlyHit == null && activeProbe != null) {
            stageLabel = "Finishing match…"
            activeProbe!!.await().fold(
                onSuccess = { earlyHit = it },
                onFailure = { lastError = it },
            )
        }

        val fullPcm = captured.toByteArray()
        if (earlyHit == null) {
            val (_, fullPeak) = ShazamFingerprinter.computeRmsAndPeak(fullPcm)
            if (fullPeak < SILENCE_PEAK_THRESHOLD) {
                return@coroutineScope Answer.Trouble(
                    "No audio detected. Play audio louder or move closer and try again.",
                )
            }
            stageLabel = "Matching full sample…"
            querySnapshot(fullPcm, sampleRate, bandPass = false).fold(
                onSuccess = { earlyHit = it },
                onFailure = { lastError = it },
            )
        }

        if (earlyHit == null && mode != Mode.MUSIC) {
            stageLabel = "Smart noise-filtered match…"
            querySnapshot(fullPcm, sampleRate, bandPass = true).fold(
                onSuccess = { earlyHit = it },
                onFailure = { lastError = it },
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

        if (mode != Mode.MUSIC) {
            val pcm16k = ShazamFingerprinter.resampleAndCondition16kMono(fullPcm, sampleRate)
            val rhythm = RhythmAnalyzer.analyze(pcm16k)
            if (rhythm != null) {
                return@coroutineScope Answer.Rhythm(
                    bpm = rhythm.bpm,
                    energyLabel = rhythm.energyLabel,
                    suggestedQuery = rhythm.suggestedQuery,
                )
            }
        }

        val message = lastError?.message.orEmpty()
        if (message.contains("No match", ignoreCase = true)) {
            Answer.Unknown
        } else {
            Answer.Trouble(message.ifBlank { "No match found" })
        }
    }

    private suspend fun querySnapshot(
        rawPcm: ByteArray,
        sampleRateHz: Int,
        bandPass: Boolean,
    ): Result<Heard> {
        var conditioned16k = ShazamFingerprinter.resampleAndCondition16kMono(rawPcm, sampleRateHz)
        if (conditioned16k.size < 3200) {
            return Result.failure(IllegalStateException("Sample too short"))
        }
        if (bandPass) {
            conditioned16k = ShazamFingerprinter.applyMusicBandPass16k(conditioned16k)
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

    private fun canCaptureDeviceLoopback(): Boolean =
        findLoopbackMixer() != null || findLinuxMonitorSource() != null

    private fun findLoopbackMixer(): Mixer? {
        val keywords = listOf("monitor", "loopback", "stereo mix", "what u hear", "wave out", "blackhole", "soundflower")
        return AudioSystem.getMixerInfo()
            .firstOrNull { info ->
                val text = "${info.name} ${info.description}".lowercase()
                keywords.any { text.contains(it) }
            }
            ?.let { runCatching { AudioSystem.getMixer(it) }.getOrNull() }
    }

    private fun findLinuxMonitorSource(): String? {
        if (!System.getProperty("os.name").orEmpty().lowercase().contains("linux")) return null
        val defaultSink = runCatching {
            val proc = ProcessBuilder("pactl", "get-default-sink").start()
            val out = proc.inputStream.bufferedReader().readText().trim()
            if (proc.waitFor() == 0 && out.isNotBlank()) out else null
        }.getOrNull() ?: return null
        val monitor = "$defaultSink.monitor"
        val hasParec = runCatching { ProcessBuilder("which", "parec").start().waitFor() == 0 }.getOrDefault(false)
        return if (hasParec) monitor else null
    }
}

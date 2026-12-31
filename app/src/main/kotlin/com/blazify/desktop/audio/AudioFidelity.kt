package com.blazify.desktop.audio

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.blazify.desktop.data.Catalogue
import com.blazify.desktop.data.Levelling
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pookify Project (C) 2026
 * Licensed under GPL-3.0
 *
 * Evaluates real local lossless headers (FLAC / WAV / AIFF), network stream
 * container formats, and live LibVLC decoded PCM / output hardware telemetry to compute:
 *  1. Fidelity Score (0-100): honest source truth (never inflated by upsampling)
 *  2. SP Score (0-100): live Signal Path & DSP integrity (float precision,
 *     output driver & device route, sample-rate clock match, and headroom safety)
 */
object AudioFidelity {

    data class StreamMeta(
        val mimeType: String?,
        val codec: String?,
        val bitrateBps: Int?,
        val sampleRateHz: Int?,
        val channels: Int?,
        val loudnessDb: Double?,
    )

    data class LocalSpec(
        val codec: String,
        val sampleRateHz: Int?,
        val bitDepth: Int?,
        val channels: Int?,
        val bitrateKbps: Int?,
    )

    data class Report(
        val score: Int,
        val tier: String,
        val codec: String,
        val isLossless: Boolean,
        val bitDepth: Int?,
        val sampleRateHz: Int?,
        val bitrateKbps: Int?,
        val channels: Int?,
        val loudnessDb: Double?,
    ) {
        val sampleRateLabel: String?
            get() = formatSampleRate(sampleRateHz)

        val bitDepthLabel: String?
            get() = bitDepth?.takeIf { it > 0 }?.let { "$it-bit" }

        val bitrateLabel: String?
            get() = bitrateKbps?.takeIf { it > 0 }?.let { "$it kbps" }

        val channelLabel: String?
            get() = when (channels) {
                1 -> "Mono"
                2 -> "Stereo"
                in 3..32 -> "${channels}ch"
                else -> null
            }

        val summaryChips: List<String>
            get() = buildList {
                add(codec)
                bitDepthLabel?.let(::add)
                sampleRateLabel?.let(::add)
                bitrateLabel?.let(::add)
                channelLabel?.let(::add)
            }
    }

    data class SignalPathReport(
        val spScore: Int,
        val tier: String,
        val pipelineStage: String,
        val bottleneckNote: String?,
        val clipRisk: Boolean,
        val bitPerfect: Boolean,
    )

    enum class DacKind(val label: String) {
        UsbDac("USB / External DAC"),
        HiResInternal("Hi-Res Internal DAC"),
        Bluetooth("Bluetooth Audio"),
        Hdmi("HDMI / DisplayPort"),
        System("System Output"),
    }

    data class DacCapabilities(
        val kind: DacKind,
        val deviceName: String,
        val driver: String,
        val maxSampleRateHz: Int,
        val maxBitDepth: Int,
        val supportedRatesHz: List<Int>,
        val supportsDirectPath: Boolean,
        val detailNote: String,
    ) {
        val maxSpecLabel: String
            get() = "${maxBitDepth}-bit / ${formatSampleRate(maxSampleRateHz) ?: "${maxSampleRateHz} Hz"}"
    }

    data class ClarityProfile(
        val id: String,
        val label: String,
        val description: String,
        val gains: List<Float>,
        val preampDb: Float,
    )

    val CLARITY_PROFILES = listOf(
        ClarityProfile(
            id = "poweramp",
            label = "Poweramp",
            description = "Signature punch, crisp highs & studio loudness",
            gains = listOf(3.0f, 2.5f, 0.5f, -0.5f, 0.0f, 1.0f, 2.0f, 3.0f, 3.0f, 2.5f),
            preampDb = 3.5f,
        ),
        ClarityProfile(
            id = "clarity",
            label = "Clarity",
            description = "Crisp vocals, airy highs, clean low-mids",
            gains = listOf(0.5f, 0.0f, -1.0f, -1.5f, 0.5f, 1.5f, 2.5f, 3.0f, 2.5f, 2.0f),
            preampDb = 1.5f,
        ),
        ClarityProfile(
            id = "hifi",
            label = "Hi-Fi",
            description = "Balanced studio curve with gentle treble shimmer",
            gains = listOf(1.5f, 1.0f, 0.0f, -0.5f, 0.0f, 0.5f, 1.0f, 1.8f, 2.0f, 1.5f),
            preampDb = 2.0f,
        ),
        ClarityProfile(
            id = "punch",
            label = "Punch",
            description = "Tight sub-bass kick with sparkling detail",
            gains = listOf(3.5f, 3.0f, 1.0f, -1.0f, -0.5f, 0.5f, 1.5f, 2.5f, 2.5f, 2.0f),
            preampDb = 2.5f,
        ),
        ClarityProfile(
            id = "reference",
            label = "Bit-Exact",
            description = "Flat 0 dB reference path with EQ bypassed",
            gains = List(10) { 0f },
            preampDb = 0f,
        ),
    )

    data class LegalSource(
        val name: String,
        val description: String,
        val url: String,
    )

    val LEGAL_FLAC_SOURCES = listOf(
        LegalSource("Bandcamp", "DRM-free FLAC purchases straight from artists", "https://bandcamp.com"),
        LegalSource("Qobuz Store", "Hi-Res & CD-quality purchased FLAC downloads", "https://www.qobuz.com/shop"),
        LegalSource("7digital", "CD-quality & Hi-Res FLAC digital store", "https://www.7digital.com"),
        LegalSource("HDtracks", "Audiophile 24-bit FLAC albums you own", "https://www.hdtracks.com"),
        LegalSource("Internet Archive", "Public-domain & Creative Commons FLAC recordings", "https://archive.org/details/audio"),
        LegalSource("Free Music Archive", "Legal indie & CC-licensed library", "https://freemusicarchive.org"),
    )

    var report by mutableStateOf<Report?>(null)
        private set

    private var activeLocalSpec: LocalSpec? = null
    private var activeStreamMeta: StreamMeta? = null
    private val localSpecCache = ConcurrentHashMap<String, LocalSpec>()

    fun Catalogue.Stream.asFidelityMeta(): StreamMeta =
        StreamMeta(
            mimeType = mimeType,
            codec = null,
            bitrateBps = bitrateBps,
            sampleRateHz = sampleRateHz,
            channels = channels,
            loudnessDb = loudnessDb,
        )

    fun isClipRisk(
        bandGains: List<Float>,
        preampDb: Float,
        toneBassDb: Float = 0f,
        toneTrebleDb: Float = 0f,
    ): Boolean {
        val peakEqBoost = bandGains.maxOrNull()?.coerceAtLeast(0f) ?: 0f
        val peakToneBoost = max(toneBassDb.coerceAtLeast(0f), toneTrebleDb.coerceAtLeast(0f))
        return peakEqBoost + peakToneBoost + preampDb > 0.5f
    }

    fun setLocalTrack(path: String) {
        val file = File(path)
        activeLocalSpec = runCatching { inspectLocalFile(file) }.getOrNull()
        activeStreamMeta = null
        recomputeSourceReport()
    }

    fun setStreamTrack(meta: StreamMeta?) {
        activeLocalSpec = null
        activeStreamMeta = meta
        recomputeSourceReport()
    }

    fun onLiveTelemetry() {
        recomputeSourceReport()
    }

    fun clear() {
        activeLocalSpec = null
        activeStreamMeta = null
        report = null
    }

    private fun recomputeSourceReport() {
        val liveCodec = AudioEngine.liveCodec
        val liveRate = AudioEngine.liveSampleRateHz
        val liveChannels = AudioEngine.liveChannels
        val liveBitrate = AudioEngine.liveBitrateKbps

        activeLocalSpec?.let { spec ->
            report = fromLocal(spec, liveRate, liveChannels, liveBitrate)
            return
        }
        activeStreamMeta?.let { meta ->
            report = fromStream(meta, liveCodec, liveRate, liveChannels, liveBitrate)
            return
        }
        if (liveRate != null || !liveCodec.isNullOrBlank()) {
            val codec = normalizeCodec(liveCodec, null)
            val lossless = isLosslessCodec(codec)
            val bits = if (lossless) 16 else null
            val score = computeScore(codec, lossless, bits, liveRate, liveBitrate)
            report = Report(
                score = score,
                tier = tierFor(score, lossless),
                codec = codec,
                isLossless = lossless,
                bitDepth = bits,
                sampleRateHz = liveRate,
                bitrateKbps = liveBitrate,
                channels = liveChannels,
                loudnessDb = null,
            )
        } else {
            report = null
        }
    }

    fun fromLocal(
        spec: LocalSpec,
        liveSampleRateHz: Int? = null,
        liveChannels: Int? = null,
        liveBitrateKbps: Int? = null,
    ): Report {
        val lossless = isLosslessCodec(spec.codec)
        val bits = spec.bitDepth ?: if (lossless) 16 else null
        val sr = spec.sampleRateHz ?: liveSampleRateHz
        val ch = spec.channels ?: liveChannels
        val kbps = spec.bitrateKbps ?: liveBitrateKbps
        val score = computeScore(spec.codec, lossless, bits, sr, kbps)
        return Report(
            score = score,
            tier = tierFor(score, lossless),
            codec = spec.codec,
            isLossless = lossless,
            bitDepth = bits,
            sampleRateHz = sr,
            bitrateKbps = kbps,
            channels = ch,
            loudnessDb = null,
        )
    }

    fun fromStream(
        meta: StreamMeta,
        liveCodec: String? = null,
        liveSampleRateHz: Int? = null,
        liveChannels: Int? = null,
        liveBitrateKbps: Int? = null,
    ): Report {
        val codec = normalizeCodec(meta.codec ?: liveCodec, meta.mimeType)
        val lossless = isLosslessMimeOrCodec(meta.mimeType, codec)
        val kbps = meta.bitrateBps?.takeIf { it > 0 }?.let { (it / 1000.0).roundToInt() } ?: liveBitrateKbps
        val sr = meta.sampleRateHz?.takeIf { it > 0 } ?: liveSampleRateHz
        val ch = meta.channels ?: liveChannels ?: 2
        val bits = if (lossless) {
            if (kbps != null && sr != null && sr > 0 && kbps * 1000.0 / (sr * ch.coerceAtLeast(1)) > 16.5) 24 else 16
        } else {
            null
        }
        val score = computeScore(codec, lossless, bits, sr, kbps)
        return Report(
            score = score,
            tier = tierFor(score, lossless),
            codec = codec,
            isLossless = lossless,
            bitDepth = bits,
            sampleRateHz = sr,
            bitrateKbps = kbps,
            channels = ch,
            loudnessDb = meta.loudnessDb,
        )
    }

    fun evaluateSignalPath(
        source: Report? = report,
        eqEnabled: Boolean = Equaliser.on,
        bandGains: List<Float> = Equaliser.gains,
        preampDb: Float = Equaliser.appliedPreamp(),
        headroomGuard: Boolean = Equaliser.headroomGuard,
        outputModule: String = AudioEngine.activeOutputModule ?: "",
        outputDeviceLabel: String = AudioEngine.activeOutputLabel,
    ): SignalPathReport {
        val hasToneActive = eqEnabled && (abs(Equaliser.bassDb) > 0.05f || abs(Equaliser.trebleDb) > 0.05f)
        val hasEqActive = (eqEnabled && (bandGains.any { abs(it) > 0.05f } || abs(preampDb) > 0.05f)) || hasToneActive
        val bitExact = !hasEqActive && !Levelling.on

        val peakEqBoost = if (eqEnabled) (bandGains.maxOrNull()?.coerceAtLeast(0f) ?: 0f) else 0f
        val peakToneBoost = if (eqEnabled) max(Equaliser.bassDb.coerceAtLeast(0f), Equaliser.trebleDb.coerceAtLeast(0f)) else 0f
        val peakBoost = peakEqBoost + peakToneBoost
        val clipRisk = eqEnabled && !headroomGuard && (peakBoost + preampDb > 0.5f)

        val notes = mutableListOf<String>()

        // 1. Arithmetic & DSP path integrity (max 35)
        // LibVLC runs an internal 32-bit float audio filter pipeline cleanly when no saturation occurs.
        val precisionScore = when {
            bitExact -> 35
            !Levelling.on -> 32
            else -> {
                notes += "Volume levelling compressor alters dynamic range"
                26
            }
        }

        // 2. Output driver & hardware route (max 30)
        val lowerLabel = outputDeviceLabel.lowercase()
        val lowerMod = outputModule.lowercase()
        val isBluetooth = lowerLabel.contains("bluetooth") || lowerLabel.contains("bluez") ||
            lowerLabel.contains("airpods") || lowerLabel.contains("buds") || lowerLabel.contains("headset")
        val isUsbDac = lowerLabel.contains("usb") || lowerLabel.contains("dac") ||
            lowerLabel.contains("fiio") || lowerLabel.contains("focusrite") || lowerLabel.contains("scarlett")
        val isDirectDriver = lowerMod in setOf("alsa", "jack", "mmdevice", "auhal")
        val routeScore = when {
            isUsbDac && isDirectDriver -> 30
            isUsbDac || isDirectDriver -> 27
            isBluetooth -> {
                notes += "Bluetooth wireless codec re-encodes the stream"
                15
            }
            else -> 24
        }

        // 3. Clock / sample-rate alignment (max 20)
        val srcRate = source?.sampleRateHz ?: 44_100
        val liveRate = AudioEngine.liveSampleRateHz ?: srcRate
        val rateScore = if (srcRate == liveRate) {
            20
        } else {
            val high = max(srcRate, liveRate)
            val low = min(srcRate, liveRate).coerceAtLeast(1)
            if (high % low == 0) 15 else {
                notes += "Decoded ${formatSampleRate(liveRate)} differs from source ${formatSampleRate(srcRate)}"
                10
            }
        }

        // 4. Headroom & anti-clip safety (max 15; genuine -20 penalty on digital clipping risk)
        val headroomScore = when {
            clipRisk -> {
                notes.add(0, "Clipping risk: positive EQ gain exceeds headroom (enable Headroom Guard)")
                -20
            }
            bitExact -> 15
            (peakBoost + preampDb) <= 0.5f -> 15
            else -> 12
        }

        val spScore = (precisionScore + routeScore + rateScore + headroomScore).coerceIn(0, 100)
        val tier = when {
            clipRisk -> "Clip Risk"
            bitExact && isUsbDac -> "Bit-Perfect DAC"
            spScore >= 92 -> "Studio Signal Path"
            spScore >= 80 -> "Hi-Res Clean"
            spScore >= 62 -> "Standard Path"
            else -> "Bottleneck"
        }

        val dspStage = when {
            bitExact -> "32-bit Bit-Exact"
            clipRisk -> "Float DSP (Clipping!)"
            else -> "32-bit Float DSP"
        }
        val srcStage = source?.let {
            listOfNotNull(it.codec, it.bitDepthLabel ?: it.bitrateLabel, it.sampleRateLabel)
                .distinct()
                .joinToString(" ")
        } ?: "Idle"
        val outStage = outputDeviceLabel.ifBlank { "System Output" }

        return SignalPathReport(
            spScore = spScore,
            tier = tier,
            pipelineStage = "$srcStage  →  $dspStage  →  $outStage",
            bottleneckNote = notes.firstOrNull(),
            clipRisk = clipRisk,
            bitPerfect = bitExact,
        )
    }

    /**
     * Poweramp-style DAC & hardware capability recognition.
     *
     * Inspects the active LibVLC output module/device, Java Sound hardware
     * mixers (`SourceDataLine` format support across 44.1–384 kHz and 16–32 bit),
     * and Linux `/proc/asound` USB-Audio descriptors when present.
     */
    fun detectDacCapabilities(
        outputLabel: String = AudioEngine.activeOutputLabel,
        outputModule: String? = AudioEngine.activeOutputModule,
    ): DacCapabilities {
        val lower = outputLabel.lowercase()
        val modLower = outputModule.orEmpty().lowercase()

        val alsaUsb = probeLinuxAlsaUsbDac()
        val isUsb = lower.contains("usb") || lower.contains("dac") || lower.contains("fiio") ||
            lower.contains("ifI".lowercase()) || lower.contains("focusrite") ||
            lower.contains("scarlett") || lower.contains("topping") || lower.contains("s.m.s.l") ||
            lower.contains("smsl") || lower.contains("chord") || lower.contains("dragonfly") ||
            lower.contains("schiit") || lower.contains("moondrop") || lower.contains("shanling") ||
            lower.contains("hidizs") || lower.contains("qudelix") || lower.contains("khadas") ||
            (alsaUsb != null && (lower.contains("default") || lower.contains(alsaUsb.cardName.lowercase())))
        val isBt = lower.contains("bluetooth") || lower.contains("bluez") || lower.contains("ldac") ||
            lower.contains("aptx") || lower.contains("aac") || lower.contains("airpods") ||
            lower.contains("wh-1000") || lower.contains("buds")
        val isHdmi = lower.contains("hdmi") || lower.contains("displayport") || lower.contains("dp-")

        val kind = when {
            isUsb -> DacKind.UsbDac
            isBt -> DacKind.Bluetooth
            isHdmi -> DacKind.Hdmi
            modLower.contains("alsa") || modLower.contains("wasapi") || modLower.contains("auhal") ||
                modLower.contains("coreaudio") -> DacKind.HiResInternal
            else -> DacKind.System
        }

        val candidateRates = listOf(44100, 48000, 88200, 96000, 176400, 192000, 384000)
        val mixerProbed = probeJavaSoundRates(outputLabel, candidateRates)

        val supportedRates = when {
            isUsb && alsaUsb != null && alsaUsb.ratesHz.isNotEmpty() -> alsaUsb.ratesHz
            mixerProbed.ratesHz.isNotEmpty() -> mixerProbed.ratesHz
            else -> listOf(44100, 48000)
        }
        val maxRate = supportedRates.maxOrNull() ?: 48000
        val maxBits = maxOf(
            if (isUsb && alsaUsb != null) alsaUsb.maxBits else 16,
            mixerProbed.maxBits,
        )

        val finalKind = if (kind == DacKind.System && (maxRate >= 96000 || maxBits >= 24)) {
            DacKind.HiResInternal
        } else {
            kind
        }

        val driver = when {
            modLower.contains("alsa") -> "ALSA Direct"
            modLower.contains("pipewire") -> "PipeWire"
            modLower.contains("pulse") -> "PulseAudio"
            modLower.contains("wasapi") -> "WASAPI"
            modLower.contains("directsound") -> "DirectSound"
            modLower.contains("auhal") || modLower.contains("coreaudio") -> "CoreAudio"
            alsaUsb != null && finalKind == DacKind.UsbDac -> "ALSA / USB-Audio"
            else -> outputModule?.uppercase()?.ifBlank { "System Mixer" } ?: "System Mixer"
        }

        val supportsDirect = finalKind == DacKind.UsbDac || finalKind == DacKind.HiResInternal ||
            modLower.contains("alsa") || modLower.contains("wasapi") ||
            modLower.contains("auhal") || modLower.contains("coreaudio")

        val note = when (finalKind) {
            DacKind.UsbDac ->
                alsaUsb?.let { "USB Audio Class (${it.cardName}) • up to ${maxBits}-bit / ${formatSampleRate(maxRate)}" }
                    ?: "External USB DAC detected • up to ${maxBits}-bit / ${formatSampleRate(maxRate)}"
            DacKind.HiResInternal ->
                "Hi-Res capable output • up to ${maxBits}-bit / ${formatSampleRate(maxRate)}"
            DacKind.Bluetooth ->
                "Wireless codec path • resampled by OS Bluetooth stack"
            DacKind.Hdmi ->
                "Digital HDMI/DP audio • typically 48–192 kHz PCM"
            DacKind.System ->
                "Standard OS mixer • ${formatSampleRate(maxRate)} max detected"
        }

        val cleanName = outputLabel
            .takeIf { it.isNotBlank() && it != "System Default" }
            ?: alsaUsb?.cardName
            ?: mixerProbed.mixerName
            ?: "System Default"

        return DacCapabilities(
            kind = finalKind,
            deviceName = cleanName,
            driver = driver,
            maxSampleRateHz = maxRate,
            maxBitDepth = maxBits,
            supportedRatesHz = supportedRates,
            supportsDirectPath = supportsDirect,
            detailNote = note,
        )
    }

    private data class ProbedHardware(
        val mixerName: String?,
        val ratesHz: List<Int>,
        val maxBits: Int,
    )

    private fun probeJavaSoundRates(preferredLabel: String, candidates: List<Int>): ProbedHardware {
        val mixers = runCatching { AudioSystem.getMixerInfo().toList() }.getOrDefault(emptyList())
        val lowerPref = preferredLabel.lowercase()
        val chosen = mixers.firstOrNull { info ->
            val n = info.name.lowercase()
            lowerPref.isNotBlank() && lowerPref != "system default" &&
                (lowerPref.contains(n) || n.contains(lowerPref.substringAfter("•").trim()))
        } ?: mixers.firstOrNull { info ->
            val m = runCatching { AudioSystem.getMixer(info) }.getOrNull()
            m?.sourceLineInfo?.any { it.lineClass == SourceDataLine::class.java } == true
        }

        val mixer = chosen?.let { runCatching { AudioSystem.getMixer(it) }.getOrNull() }
        val supported = mutableListOf<Int>()
        var bestBits = 16
        for (rate in candidates) {
            var rateOk = false
            for (bits in listOf(32, 24, 16)) {
                val fmt = AudioFormat(rate.toFloat(), bits, 2, true, false)
                val info = DataLine.Info(SourceDataLine::class.java, fmt)
                val ok = if (mixer != null) mixer.isLineSupported(info) else AudioSystem.isLineSupported(info)
                if (ok) {
                    rateOk = true
                    if (bits > bestBits) bestBits = bits
                    break
                }
            }
            if (rateOk) supported += rate
        }
        return ProbedHardware(chosen?.name, supported, bestBits)
    }

    private data class AlsaUsbInfo(val cardName: String, val ratesHz: List<Int>, val maxBits: Int)

    private fun probeLinuxAlsaUsbDac(): AlsaUsbInfo? {
        val asound = File("/proc/asound")
        if (!asound.isDirectory) return null
        return runCatching {
            val streamFiles = asound.listFiles { f -> f.isDirectory && f.name.startsWith("card") }
                ?.mapNotNull { dir -> File(dir, "stream0").takeIf { it.isFile && it.canRead() } }
                .orEmpty()
            for (stream in streamFiles) {
                val text = stream.readText()
                if (!text.contains("Playback:", ignoreCase = true)) continue
                val cardName = text.lineSequence().firstOrNull()?.substringBefore(" at usb")?.trim()
                    ?.takeIf { it.isNotBlank() } ?: "USB Audio DAC"
                val rates = Regex("""Rates:\s*([0-9,\s]+)""")
                    .findAll(text)
                    .flatMap { m -> m.groupValues[1].split(',').mapNotNull { it.trim().toIntOrNull() } }
                    .distinct()
                    .sorted()
                    .toList()
                val bits = Regex("""Bits:\s*(\d+)""")
                    .findAll(text)
                    .mapNotNull { it.groupValues[1].toIntOrNull() }
                    .maxOrNull() ?: 24
                if (rates.isNotEmpty()) {
                    return@runCatching AlsaUsbInfo(cardName, rates, bits)
                }
            }
            null
        }.getOrNull()
    }

    /** Parse real container headers from local FLAC / WAV / AIFF files (cached per path+mtime). */
    fun inspectLocalFile(file: File): LocalSpec? {
        if (!file.isFile || !file.canRead()) return null
        val cacheKey = "${file.absolutePath}|${file.length()}|${file.lastModified()}"
        localSpecCache[cacheKey]?.let { return it }
        val ext = file.extension.lowercase()
        val parsed = when (ext) {
            "flac" -> parseFlacHeader(file)
            "wav" -> parseWavHeader(file)
            "aiff", "aif" -> parseAiffHeader(file)
            else -> null
        }
        if (parsed != null) {
            if (localSpecCache.size > 512) localSpecCache.clear()
            localSpecCache[cacheKey] = parsed
            return parsed
        }

        val codec = when (ext) {
            "flac" -> "FLAC"
            "alac" -> "ALAC"
            "wav" -> "WAV/PCM"
            "aiff", "aif" -> "AIFF"
            "opus" -> "OPUS"
            "ogg", "oga" -> "VORBIS"
            "m4a", "aac" -> "AAC"
            "mp3" -> "MP3"
            else -> ext.uppercase().ifBlank { "AUDIO" }
        }
        return LocalSpec(codec = codec, sampleRateHz = null, bitDepth = null, channels = null, bitrateKbps = null).also {
            if (localSpecCache.size > 512) localSpecCache.clear()
            localSpecCache[cacheKey] = it
        }
    }

    private fun parseFlacHeader(file: File): LocalSpec? = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            val buf = ByteArray(42)
            if (raf.read(buf) < 42) return@runCatching null
            if (buf[0] != 'f'.code.toByte() || buf[1] != 'L'.code.toByte() ||
                buf[2] != 'a'.code.toByte() || buf[3] != 'C'.code.toByte()
            ) return@runCatching null

            val blockType = buf[4].toInt() and 0x7F
            if (blockType != 0) return@runCatching LocalSpec("FLAC", null, null, null, null)

            // STREAMINFO starts at byte 8; bytes 18..25 pack SR(20b), ch-1(3b), bps-1(5b), totalSamples(36b)
            val b18 = buf[18].toLong() and 0xFF
            val b19 = buf[19].toLong() and 0xFF
            val b20 = buf[20].toLong() and 0xFF
            val b21 = buf[21].toLong() and 0xFF
            val b22 = buf[22].toLong() and 0xFF
            val b23 = buf[23].toLong() and 0xFF
            val b24 = buf[24].toLong() and 0xFF
            val b25 = buf[25].toLong() and 0xFF

            val sampleRate = ((b18 shl 12) or (b19 shl 4) or (b20 ushr 4)).toInt()
            val channels = (((b20 ushr 1) and 0x07) + 1).toInt()
            val bitDepth = ((((b20 and 0x01) shl 4) or (b21 ushr 4)) + 1).toInt()
            val totalSamples = ((b21 and 0x0F) shl 32) or (b22 shl 24) or (b23 shl 16) or (b24 shl 8) or b25

            val durationSec = if (sampleRate > 0 && totalSamples > 0) totalSamples.toDouble() / sampleRate else 0.0
            val kbps = if (durationSec > 0.2) ((file.length() * 8.0 / durationSec) / 1000.0).roundToInt() else null

            LocalSpec("FLAC", sampleRate, bitDepth, channels, kbps)
        }
    }.getOrNull()

    private fun parseWavHeader(file: File): LocalSpec? = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            val header = ByteArray(12)
            if (raf.read(header) < 12) return@runCatching null
            if (String(header, 0, 4) != "RIFF" || String(header, 8, 4) != "WAVE") return@runCatching null
            var pos = 12L
            val len = raf.length()
            while (pos + 8 <= len) {
                raf.seek(pos)
                val chunk = ByteArray(8)
                if (raf.read(chunk) < 8) break
                val id = String(chunk, 0, 4)
                val size = (chunk[4].toLong() and 0xFF) or
                    ((chunk[5].toLong() and 0xFF) shl 8) or
                    ((chunk[6].toLong() and 0xFF) shl 16) or
                    ((chunk[7].toLong() and 0xFF) shl 24)
                if (id == "fmt " && size >= 16) {
                    val fmt = ByteArray(16)
                    if (raf.read(fmt) < 16) break
                    val channels = (fmt[2].toInt() and 0xFF) or ((fmt[3].toInt() and 0xFF) shl 8)
                    val sampleRate = (fmt[4].toInt() and 0xFF) or
                        ((fmt[5].toInt() and 0xFF) shl 8) or
                        ((fmt[6].toInt() and 0xFF) shl 16) or
                        ((fmt[7].toInt() and 0xFF) shl 24)
                    val byteRate = (fmt[8].toInt() and 0xFF) or
                        ((fmt[9].toInt() and 0xFF) shl 8) or
                        ((fmt[10].toInt() and 0xFF) shl 16) or
                        ((fmt[11].toInt() and 0xFF) shl 24)
                    val bitDepth = (fmt[14].toInt() and 0xFF) or ((fmt[15].toInt() and 0xFF) shl 8)
                    return@runCatching LocalSpec(
                        "WAV/PCM",
                        sampleRate.takeIf { it > 0 },
                        bitDepth.takeIf { it > 0 },
                        channels.takeIf { it > 0 },
                        byteRate.takeIf { it > 0 }?.let { (it * 8) / 1000 },
                    )
                }
                pos += 8 + size + (size and 1L)
            }
            null
        }
    }.getOrNull()

    private fun parseAiffHeader(file: File): LocalSpec? = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            val header = ByteArray(12)
            if (raf.read(header) < 12) return@runCatching null
            val formType = String(header, 8, 4)
            if (String(header, 0, 4) != "FORM" || (formType != "AIFF" && formType != "AIFC")) return@runCatching null
            var pos = 12L
            val len = raf.length()
            while (pos + 8 <= len) {
                raf.seek(pos)
                val chunk = ByteArray(8)
                if (raf.read(chunk) < 8) break
                val id = String(chunk, 0, 4)
                val size = ((chunk[4].toLong() and 0xFF) shl 24) or
                    ((chunk[5].toLong() and 0xFF) shl 16) or
                    ((chunk[6].toLong() and 0xFF) shl 8) or
                    (chunk[7].toLong() and 0xFF)
                if (id == "COMM" && size >= 18) {
                    val comm = ByteArray(18)
                    if (raf.read(comm) < 18) break
                    val channels = ((comm[0].toInt() and 0xFF) shl 8) or (comm[1].toInt() and 0xFF)
                    val bitDepth = ((comm[6].toInt() and 0xFF) shl 8) or (comm[7].toInt() and 0xFF)
                    val exp = (((comm[8].toInt() and 0x7F) shl 8) or (comm[9].toInt() and 0xFF)) - 16383
                    var mantissa = 0L
                    for (i in 0 until 8) {
                        mantissa = (mantissa shl 8) or (comm[10 + i].toLong() and 0xFF)
                    }
                    val sr = if (exp in 0..30) (mantissa ushr (63 - exp)).toInt() else null
                    val kbps = if (sr != null && channels > 0 && bitDepth > 0) (sr * channels * bitDepth) / 1000 else null
                    return@runCatching LocalSpec("AIFF", sr, bitDepth.takeIf { it > 0 }, channels.takeIf { it > 0 }, kbps)
                }
                pos += 8 + size + (size and 1L)
            }
            null
        }
    }.getOrNull()

    internal fun computeScore(
        codec: String,
        isLossless: Boolean,
        bitDepth: Int?,
        sampleRateHz: Int?,
        bitrateKbps: Int?,
    ): Int {
        if (isLossless) {
            var s = 82
            val bits = bitDepth ?: 16
            val sr = sampleRateHz ?: 44_100
            if (bits >= 24) s += 9
            if (bits >= 32) s += 2
            when {
                sr >= 176_400 -> s += 9
                sr >= 88_200 -> s += 7
                sr >= 48_000 -> s += 2
            }
            return s.coerceIn(78, 100)
        }
        val kbps = bitrateKbps ?: 128
        val opusBonus = if (codec == "OPUS") 10 else 0
        val raw = when {
            kbps >= 300 -> 76
            kbps >= 240 -> 71
            kbps >= 160 -> 63
            kbps >= 120 -> 56
            kbps >= 96 -> 46
            else -> 36
        } + opusBonus
        return raw.coerceIn(20, 77)
    }

    internal fun tierFor(score: Int, isLossless: Boolean): String = when {
        isLossless && score >= 95 -> "Studio Master"
        isLossless && score >= 86 -> "Hi-Res Lossless"
        isLossless -> "CD Lossless"
        score >= 66 -> "High Quality"
        score >= 48 -> "Standard"
        else -> "Data Saver"
    }

    private fun normalizeCodec(rawCodec: String?, rawMime: String?): String {
        val m = rawMime?.lowercase().orEmpty()
        val c = rawCodec?.lowercase().orEmpty()
        return when {
            m.contains("flac") || c.contains("flac") -> "FLAC"
            m.contains("alac") || c.contains("alac") -> "ALAC"
            m.contains("wav") || c.contains("pcm") || c == "s16l" || c == "s24l" || c == "f32l" -> "WAV/PCM"
            m.contains("aiff") || c.contains("aiff") -> "AIFF"
            c.contains("opus") || m.contains("opus") -> "OPUS"
            c.contains("mp4a") || m.contains("mp4") || c.contains("aac") -> "AAC"
            m.contains("mpeg") || c.contains("mp3") || c.contains("mpga") -> "MP3"
            c.contains("vorb") || m.contains("ogg") -> "VORBIS"
            else -> rawCodec?.substringBefore('.')?.uppercase()?.ifBlank { "AUDIO" } ?: "AUDIO"
        }
    }

    private fun isLosslessCodec(codec: String): Boolean =
        codec in setOf("FLAC", "ALAC", "WAV/PCM", "AIFF")

    private fun isLosslessMimeOrCodec(mime: String?, codec: String): Boolean {
        val m = mime?.lowercase().orEmpty()
        return isLosslessCodec(codec) || listOf("flac", "alac", "wav", "aiff").any { m.contains(it) }
    }

    fun formatSampleRate(hz: Int?): String? = hz?.takeIf { it > 0 }?.let {
        val khz = it / 1000.0
        if (khz % 1.0 == 0.0) "${khz.toInt()} kHz" else "%.1f kHz".format(khz)
    }
}

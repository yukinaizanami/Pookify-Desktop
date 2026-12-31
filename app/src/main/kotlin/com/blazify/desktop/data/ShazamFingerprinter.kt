package com.blazify.desktop.data

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.CRC32
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Pookify Project (C) 2026
 * Licensed under GPL-3.0
 *
 * Pure JVM audio conditioning, Shazam DejaVu FFT acoustic fingerprinting,
 * and key-free progressive match client.
 */
internal object ShazamFingerprinter {

    private const val SAMPLE_RATE = 16_000
    private const val FFT_SIZE = 2048
    private const val FFT_OUTPUT_SIZE = FFT_SIZE / 2 + 1
    private const val MAX_PEAKS = 255
    private const val MAX_TIME_SECONDS = 12.0
    private const val RING_BUF_SIZE = 256

    private const val BAND_250_520 = 0
    private const val BAND_520_1450 = 1
    private const val BAND_1450_3500 = 2
    private const val BAND_3500_5500 = 3

    private val HANNING = DoubleArray(FFT_SIZE) { i ->
        0.5 * (1.0 - cos(2.0 * PI * (i + 1).toDouble() / 2049.0))
    }

    private val BIT_REV = IntArray(FFT_SIZE).apply {
        var j = 0
        for (i in 1 until FFT_SIZE) {
            var bit = FFT_SIZE ushr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit ushr 1
            }
            j = j xor bit
            this[i] = j
        }
    }

    private val STAGE_STEP_RE = DoubleArray(11) { stage ->
        cos(-PI / (1 shl stage))
    }

    private val STAGE_STEP_IM = DoubleArray(11) { stage ->
        sin(-PI / (1 shl stage))
    }

    fun computeRmsAndPeak(pcm16Le: ByteArray, lengthBytes: Int = pcm16Le.size): Pair<Double, Int> {
        val count = (lengthBytes / 2).coerceAtLeast(1)
        var sumSq = 0.0
        var peak = 0
        var i = 0
        while (i + 1 < lengthBytes) {
            val s = ((pcm16Le[i].toInt() and 0xFF) or (pcm16Le[i + 1].toInt() shl 8)).toShort().toInt()
            val a = if (s < 0) -s else s
            if (a > peak) peak = a
            sumSq += s.toDouble() * s.toDouble()
            i += 2
        }
        return sqrt(sumSq / count) to peak
    }

    fun resampleAndCondition16kMono(
        rawPcm16Le: ByteArray,
        inputSampleRateHz: Int,
        outputSampleRateHz: Int = SAMPLE_RATE,
    ): ByteArray {
        val inputSamples = rawPcm16Le.size / 2
        if (inputSamples <= 0) return ByteArray(0)

        var sum = 0L
        var peak = 0
        var idx = 0
        while (idx + 1 < rawPcm16Le.size) {
            val s = ((rawPcm16Le[idx].toInt() and 0xFF) or (rawPcm16Le[idx + 1].toInt() shl 8)).toShort().toInt()
            sum += s
            val absS = if (s < 0) -s else s
            if (absS > peak) peak = absS
            idx += 2
        }
        val dcOffset = sum.toDouble() / inputSamples
        val gain = if (peak in 20..6000) (14_000.0 / peak).coerceAtMost(12.0) else 1.0

        val invRatio = inputSampleRateHz.toDouble() / outputSampleRateHz.toDouble()
        val outputSamples = if (inputSampleRateHz == outputSampleRateHz) {
            inputSamples
        } else {
            (inputSamples.toDouble() / invRatio).toInt().coerceAtLeast(1)
        }
        val out = ByteArray(outputSamples * 2)

        for (i in 0 until outputSamples) {
            val srcPos = if (inputSampleRateHz == outputSampleRateHz) i.toDouble() else i * invRatio
            val srcIdx = srcPos.toInt().coerceAtMost(inputSamples - 1)
            val bytePos = srcIdx * 2
            val s0 = ((rawPcm16Le[bytePos].toInt() and 0xFF) or (rawPcm16Le[bytePos + 1].toInt() shl 8)).toShort().toDouble()
            val sampleVal = if (bytePos + 3 < rawPcm16Le.size && inputSampleRateHz != outputSampleRateHz) {
                val frac = srcPos - srcIdx
                val s1 = ((rawPcm16Le[bytePos + 2].toInt() and 0xFF) or (rawPcm16Le[bytePos + 3].toInt() shl 8)).toShort().toDouble()
                s0 * (1.0 - frac) + s1 * frac
            } else {
                s0
            }
            val conditioned = ((sampleVal - dcOffset) * gain).toInt().coerceIn(-32768, 32767)
            val o = i * 2
            out[o] = (conditioned and 0xFF).toByte()
            out[o + 1] = ((conditioned ushr 8) and 0xFF).toByte()
        }
        return out
    }

    fun applyMusicBandPass16k(pcm16kLe: ByteArray): ByteArray {
        val samples = pcm16kLe.size / 2
        if (samples < 2) return pcm16kLe

        val alphaHp = 0.927
        val alphaLp = 0.683
        val out = ByteArray(samples * 2)
        var prevIn = 0.0
        var prevHp = 0.0
        var prevLp = 0.0

        for (i in 0 until samples) {
            val idx = i * 2
            val x = ((pcm16kLe[idx].toInt() and 0xFF) or (pcm16kLe[idx + 1].toInt() shl 8)).toShort().toDouble()
            val hp = alphaHp * (prevHp + x - prevIn)
            prevIn = x
            prevHp = hp
            val lp = prevLp + alphaLp * (hp - prevLp)
            prevLp = lp
            val clamped = lp.toInt().coerceIn(-32768, 32767)
            out[idx] = (clamped and 0xFF).toByte()
            out[idx + 1] = ((clamped ushr 8) and 0xFF).toByte()
        }
        return out
    }

    fun signatureFrom16kPcm(samples: ByteArray): String {
        require(samples.size >= 2 && samples.size % 2 == 0) {
            "PCM buffer must contain an even non-empty number of 16-bit samples"
        }
        val pcm = ShortArray(samples.size / 2)
        ByteBuffer.wrap(samples).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm)
        return GeneratorState().process(pcm)
    }

    private data class FrequencyPeak(
        val fftPassNumber: Int,
        val peakMagnitude: Int,
        val correctedPeakFrequencyBin: Int,
    )

    private class GeneratorState {
        private val samplesRing = IntArray(FFT_SIZE)
        private var samplesPos = 0
        private val fftOutputs = Array(RING_BUF_SIZE) { DoubleArray(FFT_OUTPUT_SIZE) }
        private var fftPos = 0
        private val spreadFfts = Array(RING_BUF_SIZE) { DoubleArray(FFT_OUTPUT_SIZE) }
        private var spreadPos = 0
        private var spreadNumWritten = 0
        private var numSamples = 0
        private val bandPeaks = Array(4) { mutableListOf<FrequencyPeak>() }
        private var totalPeaks = 0

        private val fftRe = DoubleArray(FFT_SIZE)
        private val fftIm = DoubleArray(FFT_SIZE)
        private val spreadScratch = DoubleArray(FFT_OUTPUT_SIZE)

        fun process(pcm: ShortArray): String {
            var offset = 0
            while (offset + 128 <= pcm.size) {
                val elapsedSec = numSamples.toDouble() / SAMPLE_RATE
                if (elapsedSec >= MAX_TIME_SECONDS && totalPeaks >= MAX_PEAKS) break
                numSamples += 128
                feedSamples(pcm, offset, 128)
                doFFT()
                doPeakSpreadingAndRecognition()
                offset += 128
            }
            return encodeSignature()
        }

        private fun feedSamples(pcm: ShortArray, start: Int, count: Int) {
            for (k in start until start + count) {
                samplesRing[samplesPos] = pcm[k].toInt()
                samplesPos = (samplesPos + 1) % FFT_SIZE
            }
        }

        private fun doFFT() {
            for (i in 0 until FFT_SIZE) {
                fftRe[BIT_REV[i]] = samplesRing[(samplesPos + i) % FFT_SIZE].toDouble() * HANNING[i]
                fftIm[BIT_REV[i]] = 0.0
            }
            computeRfftInPlace(fftRe, fftIm, fftOutputs[fftPos])
            fftPos = (fftPos + 1) % RING_BUF_SIZE
        }

        private fun doPeakSpreadingAndRecognition() {
            doPeakSpreading()
            if (spreadNumWritten >= 47) doPeakRecognition()
        }

        private fun doPeakSpreading() {
            val lastFftIdx = (fftPos - 1 + RING_BUF_SIZE) % RING_BUF_SIZE
            fftOutputs[lastFftIdx].copyInto(spreadScratch)

            for (pos in 0 until FFT_OUTPUT_SIZE - 2) {
                spreadScratch[pos] = maxOf(spreadScratch[pos], spreadScratch[pos + 1], spreadScratch[pos + 2])
            }

            for (pos in 0 until FFT_OUTPUT_SIZE) {
                var maxVal = spreadScratch[pos]
                for (offset in intArrayOf(-1, -3, -6)) {
                    val idx = ((spreadPos + offset) % RING_BUF_SIZE + RING_BUF_SIZE) % RING_BUF_SIZE
                    val oldVal = spreadFfts[idx][pos]
                    if (oldVal > maxVal) maxVal = oldVal
                    spreadFfts[idx][pos] = maxVal
                }
            }

            spreadScratch.copyInto(spreadFfts[spreadPos])
            spreadPos = (spreadPos + 1) % RING_BUF_SIZE
            spreadNumWritten++
        }

        private fun doPeakRecognition() {
            val fftMinus46 = fftOutputs[(fftPos - 46 + RING_BUF_SIZE * 2) % RING_BUF_SIZE]
            val spreadMinus49 = spreadFfts[(spreadPos - 49 + RING_BUF_SIZE * 2) % RING_BUF_SIZE]
            val otherOffsets = intArrayOf(-53, -45, 165, 172, 179, 186, 193, 200, 214, 221, 228, 235, 242, 249)

            for (binPos in 10 until FFT_OUTPUT_SIZE - 8) {
                val fftVal = fftMinus46[binPos]
                if (fftVal < 1.0 / 64.0 || fftVal < spreadMinus49[binPos]) continue

                var maxNeighborSpread49 = 0.0
                for (neighborOffset in intArrayOf(-10, -7, -4, -3, 1, 2, 5, 8)) {
                    val v = spreadMinus49[binPos + neighborOffset]
                    if (v > maxNeighborSpread49) maxNeighborSpread49 = v
                }
                if (fftVal <= maxNeighborSpread49) continue

                var maxNeighborOther = maxNeighborSpread49
                for (otherOffset in otherOffsets) {
                    val spreadIdx = ((spreadPos + otherOffset) % RING_BUF_SIZE + RING_BUF_SIZE) % RING_BUF_SIZE
                    val v = spreadFfts[spreadIdx][binPos - 1]
                    if (v > maxNeighborOther) maxNeighborOther = v
                }
                if (fftVal <= maxNeighborOther) continue

                val fftNumber = spreadNumWritten - 46
                val peakMag = ln(max(1.0 / 64.0, fftVal)) * 1477.3 + 6144
                val peakMagBefore = ln(max(1.0 / 64.0, fftMinus46[binPos - 1])) * 1477.3 + 6144
                val peakMagAfter = ln(max(1.0 / 64.0, fftMinus46[binPos + 1])) * 1477.3 + 6144

                val peakVariation1 = peakMag * 2 - peakMagBefore - peakMagAfter
                if (peakVariation1 == 0.0) continue
                val peakVariation2 = (peakMagAfter - peakMagBefore) * 32 / peakVariation1

                val correctedBin = binPos * 64.0 + peakVariation2
                val frequencyHz = correctedBin * (16_000.0 / 2.0 / 1024.0 / 64.0)

                val band = when {
                    frequencyHz < 250.0 -> continue
                    frequencyHz < 520.0 -> BAND_250_520
                    frequencyHz < 1450.0 -> BAND_520_1450
                    frequencyHz < 3500.0 -> BAND_1450_3500
                    frequencyHz <= 5500.0 -> BAND_3500_5500
                    else -> continue
                }

                bandPeaks[band].add(
                    FrequencyPeak(
                        fftPassNumber = fftNumber,
                        peakMagnitude = peakMag.toInt(),
                        correctedPeakFrequencyBin = correctedBin.toInt(),
                    ),
                )
                totalPeaks++
            }
        }

        private fun encodeSignature(): String {
            val contentsStream = ByteArrayOutputStream()
            for (bandId in 0..3) {
                val peaks = bandPeaks[bandId]
                if (peaks.isEmpty()) continue
                val peakBuf = ByteArrayOutputStream()
                var prevFftPassNumber = 0
                for (peak in peaks) {
                    val diff = peak.fftPassNumber - prevFftPassNumber
                    if (diff >= 255) {
                        peakBuf.write(0xFF)
                        writeLittleEndian32(peakBuf, peak.fftPassNumber)
                        prevFftPassNumber = peak.fftPassNumber
                    }
                    peakBuf.write(peak.fftPassNumber - prevFftPassNumber)
                    writeLittleEndian16(peakBuf, peak.peakMagnitude)
                    writeLittleEndian16(peakBuf, peak.correctedPeakFrequencyBin)
                    prevFftPassNumber = peak.fftPassNumber
                }
                val peakBytes = peakBuf.toByteArray()
                writeLittleEndian32(contentsStream, 0x60030040 + bandId)
                writeLittleEndian32(contentsStream, peakBytes.size)
                contentsStream.write(peakBytes)
                repeat((4 - peakBytes.size % 4) % 4) { contentsStream.write(0) }
            }

            val contents = contentsStream.toByteArray()
            val sizeMinusHeader = contents.size + 8
            val samplesAndOffset = (numSamples + SAMPLE_RATE * 0.24).toInt()

            val headerBytes = ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN).apply {
                putInt(0xcafe2580.toInt())
                putInt(0)
                putInt(sizeMinusHeader)
                putInt(0x94119c00.toInt())
                putInt(0); putInt(0); putInt(0)
                putInt(3 shl 27)
                putInt(0); putInt(0)
                putInt(samplesAndOffset)
                putInt((15 shl 19) + 0x40000)
            }.array()

            val fullBuf = ByteArrayOutputStream(56 + contents.size)
            fullBuf.write(headerBytes)
            writeLittleEndian32(fullBuf, 0x40000000)
            writeLittleEndian32(fullBuf, contents.size + 8)
            fullBuf.write(contents)

            val fullBytes = fullBuf.toByteArray()
            val crc = CRC32().apply { update(fullBytes, 8, fullBytes.size - 8) }.value.toInt()
            fullBytes[4] = (crc and 0xFF).toByte()
            fullBytes[5] = ((crc shr 8) and 0xFF).toByte()
            fullBytes[6] = ((crc shr 16) and 0xFF).toByte()
            fullBytes[7] = ((crc shr 24) and 0xFF).toByte()

            val base64 = Base64.getEncoder().encodeToString(fullBytes)
            return "data:audio/vnd.shazam.sig;base64,$base64"
        }
    }

    private fun writeLittleEndian32(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }

    private fun writeLittleEndian16(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
    }

    private fun computeRfftInPlace(re: DoubleArray, im: DoubleArray, outMag: DoubleArray) {
        val n = FFT_SIZE
        var stage = 0
        var len = 2
        while (len <= n) {
            val halfLen = len ushr 1
            val wBaseRe = STAGE_STEP_RE[stage]
            val wBaseIm = STAGE_STEP_IM[stage]
            var i = 0
            while (i < n) {
                var wRe = 1.0
                var wIm = 0.0
                for (k in 0 until halfLen) {
                    val u = i + k
                    val v = u + halfLen
                    val evenRe = re[u]
                    val evenIm = im[u]
                    val oddRe = re[v] * wRe - im[v] * wIm
                    val oddIm = re[v] * wIm + im[v] * wRe
                    re[u] = evenRe + oddRe
                    im[u] = evenIm + oddIm
                    re[v] = evenRe - oddRe
                    im[v] = evenIm - oddIm
                    val nextRe = wRe * wBaseRe - wIm * wBaseIm
                    wIm = wRe * wBaseIm + wIm * wBaseRe
                    wRe = nextRe
                }
                i += len
            }
            len = len shl 1
            stage++
        }
        val scaleFactor = 1.0 / (1 shl 17)
        val minVal = 1e-10
        for (idx in 0 until FFT_OUTPUT_SIZE) {
            val r = re[idx]
            val img = im[idx]
            val mag = (r * r + img * img) * scaleFactor
            outMag[idx] = if (mag < minVal) minVal else mag
        }
    }
}

internal object ShazamApiClient {

    private const val MAX_CONCURRENT = 3
    private const val MIN_INTERVAL_MS = 300L
    private const val MAX_RETRIES = 3
    private const val INITIAL_RETRY_DELAY_MS = 1000L
    private const val CACHE_TTL_MS = 300_000L

    private val semaphore = Semaphore(MAX_CONCURRENT)
    private val rateMutex = Mutex()
    private var lastRequestAt = 0L
    private val cache = ConcurrentHashMap<String, CachedHit>()

    private data class CachedHit(val at: Long, val heard: Recognise.Heard)

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val http by lazy {
        HttpClient(OkHttp) {
            install(HttpTimeout) {
                requestTimeoutMillis = 10_000
                connectTimeoutMillis = 8_000
            }
            expectSuccess = false
        }
    }

    private val userAgents = listOf(
        "Dalvik/2.1.0 (Linux; U; Android 14; Pixel 8 Build/AP2A.240805.005)",
        "Dalvik/2.1.0 (Linux; U; Android 13; SM-S918B Build/TP1A.220624.014)",
        "Dalvik/2.1.0 (Linux; U; Android 12; Pixel 6 Build/SQ3A.220705.004)",
        "Dalvik/2.1.0 (Linux; U; Android 14; OnePlus CPH2573 Build/UKQ1.230924.001)",
    )

    private val timezones = listOf(
        "Europe/Paris", "Europe/London", "America/New_York",
        "America/Los_Angeles", "Asia/Tokyo", "Asia/Dubai",
    )

    suspend fun recognize(signature: String, sampleDurationMs: Long): Result<Recognise.Heard> {
        val key = signature.hashCode().toString()
        cache[key]?.takeIf { System.currentTimeMillis() - it.at <= CACHE_TTL_MS }?.let {
            return Result.success(it.heard)
        }
        return semaphore.withPermit {
            runCatching { executeWithRetry(signature, sampleDurationMs, key) }
        }
    }

    private suspend fun executeWithRetry(
        signature: String,
        sampleDurationMs: Long,
        cacheKey: String,
    ): Recognise.Heard {
        var lastError: Exception? = null
        for (attempt in 0 until MAX_RETRIES) {
            try {
                enforceRateLimit()
                val hit = perform(signature, sampleDurationMs)
                cache[cacheKey] = CachedHit(System.currentTimeMillis(), hit)
                return hit
            } catch (e: Exception) {
                lastError = e
                val rateLimited = e.message?.contains("Too many", ignoreCase = true) == true
                if (rateLimited && attempt < MAX_RETRIES - 1) {
                    delay(INITIAL_RETRY_DELAY_MS * (1 shl attempt))
                    continue
                }
                throw e
            }
        }
        throw lastError ?: IllegalStateException("Recognition failed")
    }

    private suspend fun enforceRateLimit() = rateMutex.withLock {
        val now = System.currentTimeMillis()
        val elapsed = now - lastRequestAt
        if (lastRequestAt > 0L && elapsed < MIN_INTERVAL_MS) {
            delay(MIN_INTERVAL_MS - elapsed)
        }
        lastRequestAt = System.currentTimeMillis()
    }

    private suspend fun perform(signature: String, sampleDurationMs: Long): Recognise.Heard {
        val timestamp = System.currentTimeMillis() / 1000
        val uuid1 = UUID.randomUUID().toString().uppercase()
        val uuid2 = UUID.randomUUID().toString()

        val payload = buildJsonObject {
            putJsonObject("geolocation") {
                put("altitude", Random.nextDouble() * 400 + 100)
                put("latitude", Random.nextDouble() * 180 - 90)
                put("longitude", Random.nextDouble() * 360 - 180)
            }
            putJsonObject("signature") {
                put("samplems", sampleDurationMs)
                put("timestamp", timestamp)
                put("uri", signature)
            }
            put("timestamp", timestamp)
            put("timezone", timezones.random())
        }.toString()

        val response = http.post("https://amp.shazam.com/discovery/v5/en/US/android/-/tag/$uuid1/$uuid2") {
            parameter("sync", "true")
            parameter("webv3", "true")
            parameter("sampling", "true")
            parameter("connected", "")
            parameter("shazamapiversion", "v3")
            parameter("sharehub", "true")
            parameter("video", "v3")
            header("User-Agent", userAgents.random())
            header("Content-Language", "en_US")
            contentType(ContentType.Application.Json)
            setBody(payload)
        }

        val statusCode = response.status.value
        if (!response.status.isSuccess()) {
            when (statusCode) {
                429 -> error("Too many requests — try again in a moment")
                404 -> error("No match found")
                in 500..599 -> error("Shazam service temporarily unavailable")
                else -> error("Recognition failed ($statusCode)")
            }
        }

        val root = json.parseToJsonElement(response.bodyAsText()).jsonObject
        val track = root["track"] as? JsonObject ?: error("No match found")
        val title = track["title"]?.plain() ?: error("No match found")
        val artist = track["subtitle"]?.plain().orEmpty()

        val images = track["images"] as? JsonObject
        val artwork = images?.get("coverarthq")?.plain() ?: images?.get("coverart")?.plain()

        val sections = track["sections"] as? JsonArray
        val songSection = sections?.firstNotNullOfOrNull { element ->
            (element as? JsonObject)?.takeIf { it["type"]?.plain() == "SONG" }
        }
        val metadata = songSection?.get("metadata") as? JsonArray
        val album = metadata?.firstNotNullOfOrNull { item ->
            (item as? JsonObject)?.takeIf { it["title"]?.plain() == "Album" }?.get("text")?.plain()
        }
        val releaseDate = metadata?.firstNotNullOfOrNull { item ->
            (item as? JsonObject)?.takeIf { it["title"]?.plain() == "Released" }?.get("text")?.plain()
        }

        val genres = track["genres"] as? JsonObject
        val genre = genres?.get("primary")?.plain()

        val hub = track["hub"] as? JsonObject
        val spotifyProvider = (hub?.get("providers") as? JsonArray)?.firstNotNullOfOrNull { element ->
            val obj = element as? JsonObject ?: return@firstNotNullOfOrNull null
            val caption = obj["caption"]?.plain().orEmpty()
            if (caption.contains("spotify", ignoreCase = true)) obj else null
        }
        val spotifyUrl = (spotifyProvider?.get("actions") as? JsonArray)
            ?.firstNotNullOfOrNull { (it as? JsonObject)?.get("uri")?.plain() }

        val videoOption = (hub?.get("options") as? JsonArray)?.firstNotNullOfOrNull { element ->
            val obj = element as? JsonObject ?: return@firstNotNullOfOrNull null
            val type = obj["type"]?.plain().orEmpty()
            if (type.contains("video", ignoreCase = true)) obj else null
        }
        val videoUri = (videoOption?.get("actions") as? JsonArray)
            ?.firstNotNullOfOrNull { (it as? JsonObject)?.get("uri")?.plain() }
        val youtubeVideoId = videoUri?.let { uri ->
            uri.substringAfter("v=", "").substringBefore("&").takeIf { it.length == 11 }
                ?: uri.substringAfterLast("/").substringBefore("?").takeIf { it.length == 11 }
        }

        return Recognise.Heard(
            title = title,
            artist = artist,
            album = album,
            artwork = artwork,
            genre = genre,
            releaseDate = releaseDate,
            spotifyUrl = spotifyUrl,
            youtubeVideoId = youtubeVideoId,
            isrc = track["isrc"]?.plain(),
            recognizedAt = System.currentTimeMillis(),
        )
    }

    private fun kotlinx.serialization.json.JsonElement?.plain(): String? =
        (this as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
}

package com.blazify.desktop.data

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Lightweight 16 kHz mono PCM rhythm & tempo analyzer for Rhythm / Both modes.
 */
internal object RhythmAnalyzer {

    data class RhythmProfile(
        val bpm: Int,
        val energyLabel: String,
        val suggestedQuery: String,
    )

    private const val SAMPLE_RATE = 16_000
    private const val HOP_SAMPLES = 320
    private const val FRAMES_PER_SEC = SAMPLE_RATE / HOP_SAMPLES
    private const val MIN_BPM = 65
    private const val MAX_BPM = 178

    fun analyze(pcm16kLe: ByteArray): RhythmProfile? {
        val totalSamples = pcm16kLe.size / 2
        val numFrames = totalSamples / HOP_SAMPLES
        if (numFrames < FRAMES_PER_SEC * 2) return null

        val energies = DoubleArray(numFrames)
        var meanRms = 0.0
        for (f in 0 until numFrames) {
            val baseSample = f * HOP_SAMPLES
            var sumSq = 0.0
            for (k in 0 until HOP_SAMPLES) {
                val idx = (baseSample + k) * 2
                val s = ((pcm16kLe[idx].toInt() and 0xFF) or (pcm16kLe[idx + 1].toInt() shl 8)).toShort().toDouble()
                sumSq += s * s
            }
            val rms = sqrt(sumSq / HOP_SAMPLES)
            energies[f] = rms
            meanRms += rms
        }
        meanRms /= numFrames
        if (meanRms < 15.0) return null

        val onsets = DoubleArray(numFrames)
        var onsetSum = 0.0
        for (f in 1 until numFrames) {
            val diff = (energies[f] - energies[f - 1]).coerceAtLeast(0.0)
            onsets[f] = diff
            onsetSum += diff
        }
        val onsetMean = onsetSum / numFrames
        for (f in 0 until numFrames) {
            onsets[f] = (onsets[f] - onsetMean).coerceAtLeast(0.0)
        }

        val minLag = (FRAMES_PER_SEC * 60.0 / MAX_BPM).roundToInt().coerceAtLeast(4)
        val maxLag = (FRAMES_PER_SEC * 60.0 / MIN_BPM).roundToInt().coerceAtMost(numFrames / 2)
        if (maxLag <= minLag) return null

        var bestLag = minLag
        var bestScore = -1.0
        for (lag in minLag..maxLag) {
            var corr = 0.0
            val count = numFrames - lag
            for (i in 0 until count) {
                corr += onsets[i] * onsets[i + lag]
            }
            corr /= count
            val candidateBpm = FRAMES_PER_SEC * 60.0 / lag
            val tempoWeight = if (candidateBpm in 88.0..142.0) 1.08 else 1.0
            val weighted = corr * tempoWeight
            if (weighted > bestScore) {
                bestScore = weighted
                bestLag = lag
            }
        }

        val bpm = (FRAMES_PER_SEC * 60.0 / bestLag).roundToInt().coerceIn(MIN_BPM, MAX_BPM)

        var variance = 0.0
        for (e in energies) {
            variance += abs(e - meanRms)
        }
        val relDynamics = (variance / numFrames) / meanRms.coerceAtLeast(1.0)

        val (energyLabel, moodTag) = when {
            bpm >= 132 && relDynamics >= 0.35 -> "Fast Percussive Beat" to "upbeat electronic dance"
            bpm >= 118 -> "Upbeat Dance Groove" to "upbeat pop dance"
            bpm >= 96 && relDynamics >= 0.32 -> "Mid-Tempo Beat" to "groove hip hop pop"
            bpm >= 90 -> "Steady Mid-Tempo" to "indie pop chill"
            else -> "Slow / Chill Rhythm" to "slow chill acoustic"
        }

        return RhythmProfile(
            bpm = bpm,
            energyLabel = energyLabel,
            suggestedQuery = "$bpm bpm $moodTag",
        )
    }
}

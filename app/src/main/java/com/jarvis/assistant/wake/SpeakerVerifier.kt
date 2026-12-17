package com.jarvis.assistant.wake

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

sealed class VoiceMatchResult {
    data class Verified(val score: Float) : VoiceMatchResult()
    data class NeedsPinFallback(val score: Float, val noisyOrBorderline: Boolean) : VoiceMatchResult()
    data class Rejected(val score: Float, val reason: String) : VoiceMatchResult()
}

/**
 * Lightweight, 100% offline text-dependent speaker verifier over 16 kHz mono 16-bit PCM.
 * Extracts active speech frames and computes an L2-normalized 31-dim acoustic embedding
 * combining 13 MFCC means, 13 MFCC stddevs, log-pitch F0 statistics, voiced ratio,
 * spectral centroid, and zero-crossing rate.
 */
object SpeakerVerifier {

    private const val SAMPLE_RATE = 16000
    private const val FRAME_LEN = 400 // 25 ms
    private const val HOP_LEN = 160   // 10 ms
    private const val FFT_SIZE = 512
    private const val NUM_MEL_FILTERS = 24
    private const val NUM_MFCC = 13
    const val EMBEDDING_SIZE = 31

    // Balanced similarity threshold: strong protection against strangers while allowing
    // slight mic distance / tone changes; borderline noisy hits route to 4-digit PIN fallback.
    private const val VERIFY_ACCEPT_THRESHOLD = 0.84f
    private const val NOISY_BORDERLINE_THRESHOLD = 0.72f
    private const val MIN_ACTIVE_FRAMES = 10

    private val hammingWindow = FloatArray(FRAME_LEN) { n ->
        (0.54 - 0.46 * cos(2.0 * PI * n / (FRAME_LEN - 1))).toFloat()
    }

    private val melBank: Array<FloatArray> by lazy { buildMelFilterbank() }
    private val dctMatrix: Array<FloatArray> by lazy { buildDctMatrix() }

    fun extractEmbedding(pcm16Le: ByteArray): Pair<FloatArray, Float>? {
        val sampleCount = pcm16Le.size / 2
        if (sampleCount < FRAME_LEN * 4) return null

        val samples = FloatArray(sampleCount)
        val bb = ByteBuffer.wrap(pcm16Le).order(ByteOrder.LITTLE_ENDIAN)
        var peakAbs = 0f
        for (i in 0 until sampleCount) {
            val v = bb.short.toFloat() / 32768f
            samples[i] = v
            val a = abs(v)
            if (a > peakAbs) peakAbs = a
        }
        if (peakAbs < 0.012f) return null

        // Pre-pass: compute RMS per frame for adaptive VAD
        val totalFrames = (sampleCount - FRAME_LEN) / HOP_LEN + 1
        if (totalFrames < MIN_ACTIVE_FRAMES) return null

        val frameRms = FloatArray(totalFrames)
        var maxRms = 0f
        var sumLowRms = 0f
        var lowCount = 0
        for (f in 0 until totalFrames) {
            val start = f * HOP_LEN
            var sumSq = 0.0
            for (i in 0 until FRAME_LEN) {
                val s = samples[start + i]
                sumSq += s * s
            }
            val rms = sqrt(sumSq / FRAME_LEN).toFloat()
            frameRms[f] = rms
            if (rms > maxRms) maxRms = rms
        }

        val vadThreshold = max(0.010f, maxRms * 0.16f)
        for (f in 0 until totalFrames) {
            if (frameRms[f] <= vadThreshold) {
                sumLowRms += frameRms[f]
                lowCount++
            }
        }
        val noiseFloor = if (lowCount > 0) sumLowRms / lowCount else 0.004f
        val snrApprox = maxRms / max(noiseFloor, 0.001f)

        val activeIndices = ArrayList<Int>(totalFrames)
        for (f in 0 until totalFrames) {
            if (frameRms[f] >= vadThreshold) {
                activeIndices.add(f)
            }
        }
        if (activeIndices.size < MIN_ACTIVE_FRAMES) return null

        val mfccSum = DoubleArray(NUM_MFCC)
        val mfccSqSum = DoubleArray(NUM_MFCC)
        val f0Values = ArrayList<Double>(activeIndices.size)
        var voicedFrames = 0
        var centroidSum = 0.0
        var zcrSum = 0.0

        val real = FloatArray(FFT_SIZE)
        val imag = FloatArray(FFT_SIZE)
        val power = FloatArray(FFT_SIZE / 2 + 1)
        val melEnergies = FloatArray(NUM_MEL_FILTERS)
        val rawFrame = FloatArray(FRAME_LEN)

        for (frameIdx in activeIndices) {
            val start = frameIdx * HOP_LEN
            real.fill(0f)
            imag.fill(0f)

            var zeroCrossings = 0
            for (i in 0 until FRAME_LEN) {
                val cur = samples[start + i]
                rawFrame[i] = cur
                val prev = if (start + i > 0) samples[start + i - 1] else cur
                val preEmph = cur - 0.97f * prev
                real[i] = preEmph * hammingWindow[i]
                if (i > 0 && ((cur >= 0f && rawFrame[i - 1] < 0f) || (cur < 0f && rawFrame[i - 1] >= 0f))) {
                    zeroCrossings++
                }
            }
            zcrSum += zeroCrossings.toDouble() / FRAME_LEN

            fft512(real, imag)

            var totalPower = 1e-9
            var weightedFreq = 0.0
            for (k in 0..FFT_SIZE / 2) {
                val p = real[k] * real[k] + imag[k] * imag[k]
                power[k] = p
                totalPower += p
                weightedFreq += k.toDouble() * p
            }
            centroidSum += (weightedFreq / totalPower) / (FFT_SIZE / 2.0)

            for (m in 0 until NUM_MEL_FILTERS) {
                var e = 1e-7
                val bank = melBank[m]
                for (k in 0..FFT_SIZE / 2) {
                    e += power[k] * bank[k]
                }
                melEnergies[m] = ln(e).toFloat()
            }

            // Extract c1..c13 (skipping c0 loudness)
            for (c in 1..NUM_MFCC) {
                var coeff = 0.0
                val row = dctMatrix[c]
                for (m in 0 until NUM_MEL_FILTERS) {
                    coeff += melEnergies[m] * row[m]
                }
                val idx = c - 1
                mfccSum[idx] += coeff
                mfccSqSum[idx] += coeff * coeff
            }

            val pitchHz = estimatePitchHz(rawFrame)
            if (pitchHz != null) {
                voicedFrames++
                f0Values.add(ln(pitchHz / 120.0)) // normalized around 120 Hz center
            }
        }

        val count = activeIndices.size.toDouble()
        val vec = FloatArray(EMBEDDING_SIZE)

        // 0..12: MFCC means
        for (i in 0 until NUM_MFCC) {
            val mean = mfccSum[i] / count
            vec[i] = (mean * 0.22).toFloat()
        }
        // 13..25: MFCC stddevs
        for (i in 0 until NUM_MFCC) {
            val mean = mfccSum[i] / count
            val variance = max(0.0, (mfccSqSum[i] / count) - mean * mean)
            vec[NUM_MFCC + i] = (sqrt(variance) * 0.12).toFloat()
        }

        // 26..28: Pitch stats (mean log-F0, std log-F0, voiced ratio)
        val f0Mean = if (f0Values.isNotEmpty()) f0Values.average() else 0.0
        val f0Std = if (f0Values.size > 1) {
            sqrt(f0Values.sumOf { (it - f0Mean) * (it - f0Mean) } / f0Values.size)
        } else {
            0.0
        }
        vec[26] = (f0Mean * 1.15).toFloat()
        vec[27] = (f0Std * 0.75).toFloat()
        vec[28] = ((voicedFrames.toDouble() / count) * 0.85).toFloat()

        // 29..30: Spectral centroid & ZCR
        vec[29] = ((centroidSum / count) * 1.4).toFloat()
        vec[30] = ((zcrSum / count) * 1.4).toFloat()

        normalizeL2(vec)
        return vec to snrApprox
    }

    fun buildCentroid(embeddings: List<FloatArray>): FloatArray? {
        if (embeddings.isEmpty()) return null
        val dim = embeddings.first().size
        val sum = FloatArray(dim)
        for (emb in embeddings) {
            if (emb.size != dim) continue
            for (i in 0 until dim) {
                sum[i] += emb[i]
            }
        }
        normalizeL2(sum)
        return sum
    }

    fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            normA += a[i] * a[i]
            normB += b[i] * b[i]
        }
        val denom = sqrt(normA) * sqrt(normB)
        return if (denom > 1e-9) (dot / denom).toFloat() else 0f
    }

    fun verify(
        enrolledCentroid: FloatArray,
        candidatePcm16Le: ByteArray,
        hasFallbackPin: Boolean
    ): VoiceMatchResult {
        val extracted = extractEmbedding(candidatePcm16Le)
            ?: return if (hasFallbackPin) {
                VoiceMatchResult.NeedsPinFallback(0f, noisyOrBorderline = true)
            } else {
                VoiceMatchResult.Rejected(0f, "voice unclear")
            }

        val (embedding, snrApprox) = extracted
        val score = cosineSimilarity(enrolledCentroid, embedding)
        val isNoisy = snrApprox < 4.5f

        return when {
            score >= VERIFY_ACCEPT_THRESHOLD -> VoiceMatchResult.Verified(score)
            hasFallbackPin && (isNoisy || score >= NOISY_BORDERLINE_THRESHOLD) ->
                VoiceMatchResult.NeedsPinFallback(score, noisyOrBorderline = isNoisy)
            hasFallbackPin ->
                VoiceMatchResult.NeedsPinFallback(score, noisyOrBorderline = false)
            else ->
                VoiceMatchResult.Rejected(score, "voice not recognized")
        }
    }

    private fun estimatePitchHz(frame: FloatArray): Double? {
        val minLag = SAMPLE_RATE / 450 // ~35 samples (450 Hz max)
        val maxLag = SAMPLE_RATE / 65  // ~246 samples (65 Hz min)
        if (maxLag >= frame.size) return null

        var zeroLagEnergy = 0.0
        for (i in frame.indices) {
            zeroLagEnergy += frame[i] * frame[i]
        }
        if (zeroLagEnergy < 1e-4) return null

        var bestLag = -1
        var bestCorr = 0.0
        for (lag in minLag..maxLag) {
            var cross = 0.0
            var e1 = 0.0
            var e2 = 0.0
            val limit = frame.size - lag
            for (i in 0 until limit) {
                val a = frame[i]
                val b = frame[i + lag]
                cross += a * b
                e1 += a * a
                e2 += b * b
            }
            val denom = sqrt(e1 * e2)
            val normCorr = if (denom > 1e-9) cross / denom else 0.0
            if (normCorr > bestCorr) {
                bestCorr = normCorr
                bestLag = lag
            }
        }

        return if (bestLag > 0 && bestCorr >= 0.42) {
            SAMPLE_RATE.toDouble() / bestLag
        } else {
            null
        }
    }

    private fun normalizeL2(vec: FloatArray) {
        var normSq = 0.0
        for (v in vec) normSq += v * v
        val norm = sqrt(normSq).toFloat()
        if (norm > 1e-6f) {
            for (i in vec.indices) vec[i] /= norm
        }
    }

    private fun buildMelFilterbank(): Array<FloatArray> {
        val lowMel = hzToMel(80.0)
        val highMel = hzToMel(7600.0)
        val melPoints = DoubleArray(NUM_MEL_FILTERS + 2) { i ->
            lowMel + (highMel - lowMel) * i / (NUM_MEL_FILTERS + 1)
        }
        val binIndices = IntArray(NUM_MEL_FILTERS + 2) { i ->
            val hz = melToHz(melPoints[i])
            ((FFT_SIZE + 1) * hz / SAMPLE_RATE).toInt().coerceIn(0, FFT_SIZE / 2)
        }
        return Array(NUM_MEL_FILTERS) { m ->
            val filter = FloatArray(FFT_SIZE / 2 + 1)
            val left = binIndices[m]
            val center = binIndices[m + 1]
            val right = binIndices[m + 2]
            for (k in left until center) {
                if (center > left) filter[k] = (k - left).toFloat() / (center - left)
            }
            for (k in center..right) {
                if (right > center) filter[k] = (right - k).toFloat() / (right - center)
            }
            filter
        }
    }

    private fun buildDctMatrix(): Array<FloatArray> {
        val scale = sqrt(2.0 / NUM_MEL_FILTERS).toFloat()
        return Array(NUM_MFCC + 1) { c ->
            FloatArray(NUM_MEL_FILTERS) { m ->
                (scale * cos(PI * c * (m + 0.5) / NUM_MEL_FILTERS)).toFloat()
            }
        }
    }

    private fun hzToMel(hz: Double): Double = 2595.0 * log10(1.0 + hz / 700.0)
    private fun melToHz(mel: Double): Double = 700.0 * (10.0.pow(mel / 2595.0) - 1.0)

    private fun fft512(real: FloatArray, imag: FloatArray) {
        val n = FFT_SIZE
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
            }
        }

        var len = 2
        while (len <= n) {
            val half = len shr 1
            val angle = -2.0 * PI / len
            val wLenR = cos(angle).toFloat()
            val wLenI = sin(angle).toFloat()
            var i = 0
            while (i < n) {
                var wR = 1f
                var wI = 0f
                for (k in 0 until half) {
                    val uR = real[i + k]
                    val uI = imag[i + k]
                    val vR = real[i + k + half] * wR - imag[i + k + half] * wI
                    val vI = real[i + k + half] * wI + imag[i + k + half] * wR
                    real[i + k] = uR + vR
                    imag[i + k] = uI + vI
                    real[i + k + half] = uR - vR
                    imag[i + k + half] = uI - vI
                    val nextWR = wR * wLenR - wI * wLenI
                    wI = wR * wLenI + wI * wLenR
                    wR = nextWR
                }
                i += len
            }
            len = len shl 1
        }
    }
}

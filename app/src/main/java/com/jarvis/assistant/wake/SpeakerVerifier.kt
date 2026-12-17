package com.jarvis.assistant.wake

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class EnrolledVoiceProfile(
    val meanVec: FloatArray,
    val stdVec: FloatArray,
    val samples: List<FloatArray>,
    val medianPitchHz: Float,
    val pitchStdHz: Float,
    val anchorCount: Int = samples.size
)

data class ExtractedUtterance(
    val embedding: FloatArray,
    val medianPitchHz: Float,
    val snrApprox: Float,
    val voicedFrameCount: Int
)

sealed class VoiceMatchResult {
    data class Verified(val confidence: Float, val utterance: ExtractedUtterance? = null) : VoiceMatchResult()
    data class BorderlineNoisy(val confidence: Float, val utterance: ExtractedUtterance? = null) : VoiceMatchResult()
    data class StrangerRejected(val confidence: Float, val reason: String) : VoiceMatchResult()
}

/**
 * Offline text-dependent speaker verifier operating on 16 kHz mono 16-bit PCM.
 *
 * Uses DC-filtered speech burst isolation + 16 liftered MFCCs + 12 MFCC stddevs +
 * 4 delta-MFCCs + fundamental pitch (F0) & spectral features, evaluated via
 * nearest-neighbor + centroid cosine similarity, regularized variance Z-distance,
 * and musical semitone pitch consistency, with sensitivity tuning and adaptive updates.
 */
object SpeakerVerifier {

    private const val SAMPLE_RATE = 16000
    private const val FRAME_LEN = 400 // 25 ms
    private const val HOP_LEN = 160   // 10 ms
    private const val FFT_SIZE = 512
    private const val NUM_MEL_FILTERS = 26
    private const val NUM_MFCC = 16
    private const val NUM_DELTA = 4
    const val EMBEDDING_SIZE = 36 // 16 MFCC mean + 12 MFCC std + 4 delta mean + 4 pitch/spectral

    const val DEFAULT_SENSITIVITY = 0.60f
    private const val STD_FLOOR = 0.068f
    private const val MAX_ADAPTIVE_SAMPLES = 8
    private const val MIN_ACTIVE_FRAMES = 14

    fun verifyThreshold(sensitivity: Float = DEFAULT_SENSITIVITY): Float =
        (0.70f - sensitivity.coerceIn(0f, 1f) * 0.24f).coerceIn(0.45f, 0.72f)

    fun borderlineThreshold(sensitivity: Float = DEFAULT_SENSITIVITY): Float =
        (verifyThreshold(sensitivity) - 0.16f).coerceAtLeast(0.30f)

    private val hammingWindow = FloatArray(FRAME_LEN) { n ->
        (0.54 - 0.46 * cos(2.0 * PI * n / (FRAME_LEN - 1))).toFloat()
    }

    // Liftering boosts mid/higher cepstral coefficients (c5..c16) that capture
    // unique speaker vocal-tract resonances rather than generic vowel shape.
    private val lifterWeights = FloatArray(NUM_MFCC) { idx ->
        val c = idx + 1
        val lift = 1.0 + 9.0 * sin(PI * c / 18.0)
        val c1Damping = if (c == 1) 0.45 else 1.0
        (lift * c1Damping).toFloat()
    }

    private val melBank: Array<FloatArray> by lazy { buildMelFilterbank() }
    private val dctMatrix: Array<FloatArray> by lazy { buildDctMatrix() }

    fun extractUtterance(pcm16Le: ByteArray): ExtractedUtterance? {
        val sampleCount = pcm16Le.size / 2
        if (sampleCount < FRAME_LEN * 8) return null

        val raw = FloatArray(sampleCount)
        val bb = ByteBuffer.wrap(pcm16Le).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until sampleCount) {
            raw[i] = bb.short.toFloat() / 32768f
        }

        // DC removal / high-pass filter (~60 Hz cutoff) to eliminate rumble and DC offset
        val clean = FloatArray(sampleCount)
        var prevIn = 0f
        var prevOut = 0f
        for (i in 0 until sampleCount) {
            val cur = raw[i]
            val y = cur - prevIn + 0.985f * prevOut
            clean[i] = y
            prevIn = cur
            prevOut = y
        }

        val totalFrames = (sampleCount - FRAME_LEN) / HOP_LEN + 1
        if (totalFrames < MIN_ACTIVE_FRAMES) return null

        val frameRms = FloatArray(totalFrames)
        var maxRms = 0f
        for (f in 0 until totalFrames) {
            val start = f * HOP_LEN
            var sumSq = 0.0
            for (i in 0 until FRAME_LEN) {
                val s = clean[start + i]
                sumSq += s * s
            }
            val rms = sqrt(sumSq / FRAME_LEN).toFloat()
            frameRms[f] = rms
            if (rms > maxRms) maxRms = rms
        }
        if (maxRms < 0.012f) return null

        // Estimate noise floor from quietest 10% of frames (capped at 10 frames)
        val sortedRms = frameRms.sortedArray()
        val noiseSamples = min(10, max(1, (totalFrames * 0.10f).toInt()))
        var noiseSum = 0.0
        for (i in 0 until noiseSamples) noiseSum += sortedRms[i]
        val noiseFloor = (noiseSum / noiseSamples).toFloat().coerceAtLeast(0.001f)
        val continuousSpeech = sortedRms[0] > maxRms * 0.45f
        val snrApprox = if (continuousSpeech) 10f else (maxRms / noiseFloor)

        val rawVad = maxOf(0.008f, noiseFloor * 1.8f, maxRms * 0.15f)
        val vadThreshold = min(maxRms * 0.45f, rawVad)

        // Isolate ONLY the final contiguous wake burst (bridging <=180ms inter-word gaps)
        // so preceding chatter or long trailing silence doesn't pollute the voiceprint.
        val activeFrames = isolateLatestWakeBurst(frameRms, vadThreshold)
        if (activeFrames.size < MIN_ACTIVE_FRAMES) return null

        val numActive = activeFrames.size
        val frameMfccs = Array(numActive) { FloatArray(NUM_MFCC) }
        val f0Values = ArrayList<Double>(numActive)
        var centroidSum = 0.0
        var zcrSum = 0.0

        val real = FloatArray(FFT_SIZE)
        val imag = FloatArray(FFT_SIZE)
        val power = FloatArray(FFT_SIZE / 2 + 1)
        val melEnergies = FloatArray(NUM_MEL_FILTERS)
        val rawFrame = FloatArray(FRAME_LEN)

        for ((idx, frameIdx) in activeFrames.withIndex()) {
            val start = frameIdx * HOP_LEN
            real.fill(0f)
            imag.fill(0f)

            var zeroCrossings = 0
            for (i in 0 until FRAME_LEN) {
                val cur = clean[start + i]
                rawFrame[i] = cur
                val prev = if (start + i > 0) clean[start + i - 1] else cur
                real[i] = (cur - 0.97f * prev) * hammingWindow[i]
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

            val mfcc = frameMfccs[idx]
            for (c in 1..NUM_MFCC) {
                var coeff = 0.0
                val row = dctMatrix[c]
                for (m in 0 until NUM_MEL_FILTERS) {
                    coeff += melEnergies[m] * row[m]
                }
                mfcc[c - 1] = (coeff * lifterWeights[c - 1]).toFloat()
            }

            estimatePitchHz(rawFrame)?.let { f0 -> f0Values.add(f0) }
        }

        // Require genuinely voiced frames so percussive/click noise can't enroll or pass
        if (f0Values.size < 4) return null

        val vec = FloatArray(EMBEDDING_SIZE)
        val mfccMean = DoubleArray(NUM_MFCC)
        val mfccSq = DoubleArray(NUM_MFCC)

        for (t in 0 until numActive) {
            val mfcc = frameMfccs[t]
            for (c in 0 until NUM_MFCC) {
                val v = mfcc[c].toDouble()
                mfccMean[c] += v
                mfccSq[c] += v * v
            }
        }

        // 0..15: Liftered MFCC means
        for (c in 0 until NUM_MFCC) {
            vec[c] = ((mfccMean[c] / numActive) * 0.045).toFloat()
        }

        // 16..27: First 12 MFCC stddevs
        for (c in 0 until 12) {
            val mean = mfccMean[c] / numActive
            val varVal = max(0.0, (mfccSq[c] / numActive) - mean * mean)
            vec[16 + c] = (sqrt(varVal) * 0.032).toFloat()
        }

        // 28..31: Delta-MFCC means (c1..c4 speech transition dynamics)
        val deltaSteps = max(1, numActive - 2)
        for (c in 0 until NUM_DELTA) {
            var dSum = 0.0
            for (t in 1 until numActive - 1) {
                dSum += abs(frameMfccs[t + 1][c] - frameMfccs[t - 1][c]) * 0.5
            }
            vec[28 + c] = ((dSum / deltaSteps) * 0.06).toFloat()
        }

        // 32..35: Pitch F0, Pitch spread, voiced ratio, spectral centroid
        val sortedF0 = f0Values.sorted()
        val medianPitch = sortedF0[sortedF0.size / 2].toFloat()
        val logPitches = f0Values.map { ln(it / 120.0) }
        val logPitchMean = logPitches.average()
        val logPitchStd = if (logPitches.size > 1) {
            sqrt(logPitches.sumOf { (it - logPitchMean) * (it - logPitchMean) } / logPitches.size)
        } else {
            0.0
        }

        vec[32] = (logPitchMean * 1.45).toFloat()
        vec[33] = (logPitchStd * 0.80).toFloat()
        vec[34] = ((f0Values.size.toDouble() / numActive) * 0.75).toFloat()
        vec[35] = ((centroidSum / numActive) * 1.25).toFloat()

        normalizeL2(vec)
        return ExtractedUtterance(
            embedding = vec,
            medianPitchHz = medianPitch,
            snrApprox = snrApprox,
            voicedFrameCount = f0Values.size
        )
    }

    fun buildProfile(utterances: List<ExtractedUtterance>): EnrolledVoiceProfile? {
        if (utterances.isEmpty()) return null
        val embeddings = utterances.map { it.embedding }
        val pitches = utterances.map { it.medianPitchHz }.filter { it > 0f }.sorted()
        val medPitch = if (pitches.isNotEmpty()) pitches[pitches.size / 2] else 0f
        val pitchMean = if (pitches.isNotEmpty()) pitches.average().toFloat() else 0f
        val pitchStd = if (pitches.size > 1) {
            sqrt(pitches.sumOf { ((it - pitchMean) * (it - pitchMean)).toDouble() } / pitches.size).toFloat()
        } else {
            22f
        }
        return recomputeProfileStats(
            samples = embeddings,
            medianPitchHz = medPitch,
            pitchStdHz = pitchStd.coerceIn(12f, 40f),
            anchorCount = embeddings.size
        )
    }

    /**
     * Blends a newly verified (or PIN-confirmed) owner sample into the rolling adaptive pool
     * while keeping the initial enrollment anchors intact so the voiceprint never drifts.
     */
    fun adaptProfile(profile: EnrolledVoiceProfile, newUtterance: ExtractedUtterance): EnrolledVoiceProfile {
        val anchorsCount = profile.anchorCount.coerceIn(1, profile.samples.size)
        val anchors = profile.samples.take(anchorsCount)
        val existingAdaptive = profile.samples.drop(anchorsCount)

        // Skip near-identical embeddings so the adaptive pool captures genuine acoustic variety
        val maxExistingCos = profile.samples.maxOfOrNull { cosineSimilarity(it, newUtterance.embedding) } ?: 0f
        if (maxExistingCos >= 0.985f && existingAdaptive.isNotEmpty()) {
            return profile
        }

        val updatedAdaptive = (existingAdaptive + newUtterance.embedding).takeLast(MAX_ADAPTIVE_SAMPLES)
        val combinedSamples = anchors + updatedAdaptive

        val nextMedianPitch = if (profile.medianPitchHz > 0f && newUtterance.medianPitchHz > 0f) {
            (profile.medianPitchHz * 0.85f) + (newUtterance.medianPitchHz * 0.15f)
        } else {
            max(profile.medianPitchHz, newUtterance.medianPitchHz)
        }

        return recomputeProfileStats(
            samples = combinedSamples,
            medianPitchHz = nextMedianPitch,
            pitchStdHz = profile.pitchStdHz,
            anchorCount = anchorsCount
        )
    }

    private fun recomputeProfileStats(
        samples: List<FloatArray>,
        medianPitchHz: Float,
        pitchStdHz: Float,
        anchorCount: Int
    ): EnrolledVoiceProfile {
        val dim = samples.first().size
        val mean = FloatArray(dim)
        val std = FloatArray(dim)

        for (s in samples) {
            for (i in 0 until dim) mean[i] += s[i]
        }
        val n = samples.size.toFloat()
        for (i in 0 until dim) mean[i] /= n

        for (s in samples) {
            for (i in 0 until dim) {
                val d = s[i] - mean[i]
                std[i] += d * d
            }
        }
        for (i in 0 until dim) {
            std[i] = sqrt(std[i] / max(1f, n)).coerceAtLeast(STD_FLOOR)
        }
        normalizeL2(mean)

        return EnrolledVoiceProfile(
            meanVec = mean,
            stdVec = std,
            samples = samples,
            medianPitchHz = medianPitchHz,
            pitchStdHz = pitchStdHz,
            anchorCount = anchorCount.coerceIn(1, samples.size)
        )
    }

    fun verify(
        profile: EnrolledVoiceProfile,
        candidatePcm16Le: ByteArray,
        hasFallbackPin: Boolean,
        strictDeviceAudioMode: Boolean = false,
        sensitivity: Float = DEFAULT_SENSITIVITY
    ): VoiceMatchResult {
        val utt = extractUtterance(candidatePcm16Le)
            ?: return if (strictDeviceAudioMode) {
                VoiceMatchResult.StrangerRejected(0f, "unclear audio")
            } else if (hasFallbackPin) {
                VoiceMatchResult.BorderlineNoisy(0f, null)
            } else {
                VoiceMatchResult.StrangerRejected(0f, "voice unclear")
            }

        val confidence = scoreCandidate(profile, utt)
        val isNoisy = utt.snrApprox < 3.6f
        val verifyThresh = verifyThreshold(sensitivity)
        val borderlineThresh = borderlineThreshold(sensitivity)
        val strictMediaThresh = (verifyThresh + 0.16f).coerceIn(0.72f, 0.84f)

        if (strictDeviceAudioMode) {
            return if (confidence >= strictMediaThresh) {
                VoiceMatchResult.Verified(confidence, utt)
            } else {
                VoiceMatchResult.StrangerRejected(confidence, "device audio mismatch")
            }
        }

        return when {
            confidence >= verifyThresh -> VoiceMatchResult.Verified(confidence, utt)
            hasFallbackPin && confidence >= borderlineThresh && (isNoisy || confidence >= borderlineThresh + 0.05f) ->
                VoiceMatchResult.BorderlineNoisy(confidence, utt)
            else ->
                VoiceMatchResult.StrangerRejected(confidence, "access denied")
        }
    }

    fun scoreCandidate(profile: EnrolledVoiceProfile, utt: ExtractedUtterance): Float {
        val cand = utt.embedding
        val meanCos = cosineSimilarity(profile.meanVec, cand)
        val maxSampleCos = profile.samples.maxOfOrNull { cosineSimilarity(it, cand) } ?: meanCos
        val cosScore = (0.40f * meanCos + 0.60f * maxSampleCos).coerceIn(-1f, 1f)

        var zSqSum = 0.0
        for (i in cand.indices) {
            val sigma = max(profile.stdVec.getOrElse(i) { STD_FLOOR }, STD_FLOOR)
            val z = (cand[i] - profile.meanVec[i]) / sigma
            zSqSum += min(z * z.toDouble(), 20.0)
        }
        val rmsZ = sqrt(zSqSum / cand.size).toFloat()

        val semitoneDiff = if (profile.medianPitchHz > 0f && utt.medianPitchHz > 0f) {
            abs(12.0 * ln((utt.medianPitchHz / profile.medianPitchHz).toDouble()) / ln(2.0)).toFloat()
        } else {
            0f
        }

        val cosComponent = ((cosScore - 0.70f) / (0.95f - 0.70f)).coerceIn(0f, 1f)
        val zComponent = exp(-0.24 * max(0.0, rmsZ - 1.15)).toFloat().coerceIn(0f, 1f)
        val pitchComponent = exp(-0.15 * max(0.0, semitoneDiff - 3.2)).toFloat().coerceIn(0f, 1f)

        return (0.48f * cosComponent + 0.32f * zComponent + 0.20f * pitchComponent).coerceIn(0f, 1f)
    }

    private fun isolateLatestWakeBurst(frameRms: FloatArray, threshold: Float): List<Int> {
        var lastActive = frameRms.lastIndex
        while (lastActive >= 0 && frameRms[lastActive] < threshold) {
            lastActive--
        }
        if (lastActive < 0) return emptyList()

        // Walk backward from lastActive allowing small gaps <= 18 frames (180 ms) between "hey" & "jarvis"
        // and capping burst window at ~150 frames (1.5 seconds).
        val minStart = max(0, lastActive - 150)
        var start = lastActive
        var gap = 0
        for (i in lastActive downTo minStart) {
            if (frameRms[i] >= threshold) {
                start = i
                gap = 0
            } else {
                gap++
                if (gap > 18) break
            }
        }

        val active = ArrayList<Int>(lastActive - start + 1)
        for (i in start..lastActive) {
            if (frameRms[i] >= threshold) {
                active.add(i)
            }
        }
        return active
    }

    private fun estimatePitchHz(frame: FloatArray): Double? {
        val minLag = SAMPLE_RATE / 420 // ~38 samples (420 Hz max)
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

        return if (bestLag > 0 && bestCorr >= 0.48) {
            SAMPLE_RATE.toDouble() / bestLag
        } else {
            null
        }
    }

    private fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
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

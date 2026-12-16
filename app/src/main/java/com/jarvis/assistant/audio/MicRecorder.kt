package com.jarvis.assistant.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

class MicRecorder {

    private val running = AtomicBoolean(false)
    private var audioRecord: AudioRecord? = null
    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null
    private var workerThread: Thread? = null

    @SuppressLint("MissingPermission")
    fun start(
        muteFirstMs: Long = 180L,
        onChunk: (pcmBytes: ByteArray, level: Float) -> Unit,
        onError: (String) -> Unit
    ): Boolean {
        if (!running.compareAndSet(false, true)) return true

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) {
            running.set(false)
            onError("mic buffer error")
            return false
        }

        val bufferSize = maxOf(minBuf, CHUNK_BYTES * 6)
        val record = openAndStartRecord(bufferSize)
        if (record == null) {
            running.set(false)
            onError("mic unavailable")
            return false
        }
        audioRecord = record

        val sessionId = record.audioSessionId
        if (AcousticEchoCanceler.isAvailable()) {
            aec = runCatching { AcousticEchoCanceler.create(sessionId)?.apply { enabled = true } }.getOrNull()
        }
        if (NoiseSuppressor.isAvailable()) {
            ns = runCatching { NoiseSuppressor.create(sessionId)?.apply { enabled = true } }.getOrNull()
        }

        val startTime = System.currentTimeMillis()
        workerThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val buffer = ByteArray(CHUNK_BYTES)
            while (running.get()) {
                val read = record.read(buffer, 0, buffer.size)
                if (read > 0) {
                    val elapsed = System.currentTimeMillis() - startTime
                    if (elapsed >= muteFirstMs) {
                        val copy = buffer.copyOf(read)
                        val level = computeNormalizedRms(copy, read)
                        onChunk(copy, level)
                    }
                } else if (read < 0) {
                    if (running.get()) {
                        onError("mic read failed")
                    }
                    break
                }
            }
        }, "JarvisMicThread").apply { start() }

        return true
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        runCatching { audioRecord?.stop() }
        workerThread?.let { t ->
            runCatching { t.join(400) }
        }
        workerThread = null
        runCatching { aec?.release() }
        aec = null
        runCatching { ns?.release() }
        ns = null
        runCatching { audioRecord?.release() }
        audioRecord = null
    }

    @SuppressLint("MissingPermission")
    private fun openAndStartRecord(bufferSize: Int): AudioRecord? {
        val sources = intArrayOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.MIC
        )
        for (source in sources) {
            val candidate = runCatching {
                AudioRecord(
                    source,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize
                )
            }.getOrNull() ?: continue

            if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                runCatching { candidate.startRecording() }
                if (candidate.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    return candidate
                }
            }
            runCatching { candidate.release() }
        }
        return null
    }

    private fun computeNormalizedRms(bytes: ByteArray, length: Int): Float {
        var sumSq = 0.0
        val sampleCount = length / 2
        if (sampleCount == 0) return 0f
        var i = 0
        while (i + 1 < length) {
            val lo = bytes[i].toInt() and 0xFF
            val hi = bytes[i + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort().toDouble()
            sumSq += sample * sample
            i += 2
        }
        val rms = sqrt(sumSq / sampleCount)
        return (rms / 7500.0).toFloat().coerceIn(0f, 1f)
    }

    companion object {
        const val SAMPLE_RATE = 16000
        const val CHUNK_BYTES = 640 // 20 ms at 16 kHz mono 16-bit PCM
    }
}

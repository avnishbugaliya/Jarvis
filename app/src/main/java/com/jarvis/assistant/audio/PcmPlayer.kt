package com.jarvis.assistant.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt

class PcmPlayer(
    private val onAudioLevel: (Float) -> Unit = {}
) {
    private data class AudioChunk(val generation: Long, val bytes: ByteArray)

    private val running = AtomicBoolean(false)
    private val generation = AtomicLong(0L)
    private val queue = LinkedBlockingQueue<AudioChunk>()

    @Volatile
    private var audioTrack: AudioTrack? = null
    private var workerThread: Thread? = null

    @Volatile
    private var activelyWriting = false

    fun start() {
        if (!running.compareAndSet(false, true)) return

        val minBuf = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4800)

        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        val format = AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()

        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()
        }.getOrElse {
            AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }
        audioTrack = track
        track.play()

        workerThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            while (running.get()) {
                val chunk = runCatching { queue.poll(50, TimeUnit.MILLISECONDS) }.getOrNull()
                if (chunk == null) {
                    if (activelyWriting) {
                        activelyWriting = false
                        onAudioLevel(0f)
                    }
                    continue
                }
                if (chunk.generation != generation.get()) continue
                val currentTrack = audioTrack ?: continue
                activelyWriting = true
                onAudioLevel(computeNormalizedRms(chunk.bytes))
                var offset = 0
                while (offset < chunk.bytes.size && running.get() && chunk.generation == generation.get()) {
                    val written = currentTrack.write(
                        chunk.bytes,
                        offset,
                        chunk.bytes.size - offset,
                        AudioTrack.WRITE_BLOCKING
                    )
                    if (written <= 0) break
                    offset += written
                }
            }
        }, "JarvisPcmPlayer").apply { start() }
    }

    fun enqueue(pcmBytes: ByteArray) {
        if (!running.get() || pcmBytes.isEmpty()) return
        queue.offer(AudioChunk(generation.get(), pcmBytes))
    }

    fun interrupt() {
        generation.incrementAndGet()
        queue.clear()
        activelyWriting = false
        onAudioLevel(0f)
        val track = audioTrack ?: return
        runCatching {
            track.pause()
            track.flush()
            track.play()
        }
    }

    fun awaitDrain(timeoutMs: Long = 5000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (running.get() && System.currentTimeMillis() < deadline) {
            if (queue.isEmpty() && !activelyWriting) {
                Thread.sleep(160)
                if (queue.isEmpty() && !activelyWriting) break
            }
            Thread.sleep(40)
        }
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        generation.incrementAndGet()
        queue.clear()
        activelyWriting = false
        onAudioLevel(0f)
        runCatching {
            audioTrack?.pause()
            audioTrack?.flush()
            audioTrack?.stop()
        }
        workerThread?.let { t -> runCatching { t.join(400) } }
        workerThread = null
        runCatching { audioTrack?.release() }
        audioTrack = null
    }

    private fun computeNormalizedRms(bytes: ByteArray): Float {
        var sumSq = 0.0
        val sampleCount = bytes.size / 2
        if (sampleCount == 0) return 0f
        var i = 0
        while (i + 1 < bytes.size) {
            val lo = bytes[i].toInt() and 0xFF
            val hi = bytes[i + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort().toDouble()
            sumSq += sample * sample
            i += 2
        }
        val rms = sqrt(sumSq / sampleCount)
        return (rms / 8500.0).toFloat().coerceIn(0f, 1f)
    }

    companion object {
        const val SAMPLE_RATE = 24000
    }
}

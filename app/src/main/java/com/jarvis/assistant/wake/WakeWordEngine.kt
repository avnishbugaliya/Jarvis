package com.jarvis.assistant.wake

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import com.google.gson.JsonParser
import com.jarvis.assistant.audio.DeviceAudioMonitor
import com.jarvis.assistant.data.JarvisConstants
import org.vosk.Model
import org.vosk.Recognizer
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

data class WakeDetectionEvent(
    val phrase: String,
    val recentPcm16k: ByteArray,
    val speakerPlaybackActiveRecently: Boolean
)

class WakeWordEngine(private val context: Context) {

    private val running = AtomicBoolean(false)
    private val lock = Any()

    private var audioRecord: AudioRecord? = null
    private var recognizer: Recognizer? = null
    private var workerThread: Thread? = null

    fun start(
        onWakeDetected: (WakeDetectionEvent) -> Unit,
        onError: (String) -> Unit
    ): Boolean {
        synchronized(lock) {
            if (!running.compareAndSet(false, true)) return true

            val model: Model = runCatching {
                VoskModelLoader.loadModel(context)
            }.getOrElse {
                running.set(false)
                onError("wake model failed")
                return false
            }

            val rec = runCatching {
                Recognizer(model, SAMPLE_RATE_F, GRAMMAR_JSON)
            }.getOrElse {
                running.set(false)
                onError("wake recognizer failed")
                return false
            }

            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) {
                runCatching { rec.close() }
                running.set(false)
                onError("mic buffer error")
                return false
            }

            val record = openAndStartRecord(maxOf(minBuf, READ_BYTES * 4))
            if (record == null) {
                runCatching { rec.close() }
                running.set(false)
                onError("mic unavailable")
                return false
            }

            recognizer = rec
            audioRecord = record

            val ring = PcmRingBuffer(RING_BUFFER_BYTES)

            val thread = Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                val buffer = ByteArray(READ_BYTES)
                var lastPlaybackCheckMs = 0L
                var lastSpeakerPlaybackActiveMs = 0L
                var lastPartialCheckMs = 0L
                var wakePhraseCandidatePcm: ByteArray? = null

                while (running.get()) {
                    val bytesRead = record.read(buffer, 0, buffer.size)
                    if (bytesRead <= 0) {
                        if (bytesRead < 0 && running.get()) {
                            onError("wake mic read failed")
                            break
                        }
                        continue
                    }

                    val now = System.currentTimeMillis()
                    if (now - lastPlaybackCheckMs >= 100L) {
                        lastPlaybackCheckMs = now
                        if (DeviceAudioMonitor.isSpeakerPlaybackActive(context)) {
                            lastSpeakerPlaybackActiveMs = now
                        }
                    }

                    ring.write(buffer, bytesRead)

                    val isFinal = rec.acceptWaveForm(buffer, bytesRead)
                    if (isFinal) {
                        val phrase = extractMatchedPhrase(rec.result)
                        if (phrase != null && running.get()) {
                            val recentAudioPlayed =
                                (System.currentTimeMillis() - lastSpeakerPlaybackActiveMs) <= PLAYBACK_GUARD_WINDOW_MS
                            val alignedPcm = wakePhraseCandidatePcm ?: ring.snapshot()
                            wakePhraseCandidatePcm = null
                            onWakeDetected(
                                WakeDetectionEvent(
                                    phrase = phrase,
                                    recentPcm16k = alignedPcm,
                                    speakerPlaybackActiveRecently = recentAudioPlayed
                                )
                            )
                            break
                        }
                        wakePhraseCandidatePcm = null
                    } else if (wakePhraseCandidatePcm == null && now - lastPartialCheckMs >= 90L) {
                        lastPartialCheckMs = now
                        if (extractMatchedPhrase(rec.partialResult) != null) {
                            wakePhraseCandidatePcm = ring.snapshot()
                        }
                    }
                }
            }, "JarvisWakeWordThread")

            workerThread = thread
            thread.start()
            return true
        }
    }

    /**
     * Captures a ~2.4s enrollment or verification sample synchronously while holding mic mutex.
     */
    @SuppressLint("MissingPermission")
    fun captureSpeechSample(
        durationMs: Long = 2400L,
        requireWakeWord: Boolean = true,
        onLevel: (Float) -> Unit
    ): ExtractedUtterance? {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return null

        val record = openAndStartRecord(maxOf(minBuf, READ_BYTES * 4)) ?: return null
        val out = ByteArrayOutputStream(SAMPLE_RATE * 2 * 3)
        val buffer = ByteArray(READ_BYTES)
        val targetBytes = ((SAMPLE_RATE * 2 * durationMs) / 1000L).toInt()

        try {
            while (out.size() < targetBytes) {
                val read = record.read(buffer, 0, buffer.size)
                if (read <= 0) break
                out.write(buffer, 0, read)
                onLevel(computeRms(buffer, read))
            }
            onLevel(0f)
        } finally {
            runCatching { record.stop() }
            runCatching { record.release() }
        }

        val pcm = out.toByteArray()
        if (requireWakeWord) {
            val recognizedWake = runCatching {
                val model = VoskModelLoader.loadModel(context)
                val rec = Recognizer(model, SAMPLE_RATE_F, GRAMMAR_JSON)
                try {
                    rec.acceptWaveForm(pcm, pcm.size)
                    extractMatchedPhrase(rec.finalResult) != null
                } finally {
                    rec.close()
                }
            }.getOrDefault(true)
            if (!recognizedWake) return null
        }

        return SpeakerVerifier.extractUtterance(pcm)
    }

    /**
     * Synchronously stops and releases AudioRecord and closes Recognizer
     * so LiveVoiceSession, enrollment, or TTS replies never contend with WakeWordEngine.
     */
    fun stopSync() {
        synchronized(lock) {
            if (!running.getAndSet(false)) return
            runCatching { audioRecord?.stop() }
            workerThread?.let { t ->
                runCatching { t.join(700) }
            }
            workerThread = null
            runCatching { audioRecord?.release() }
            audioRecord = null
            runCatching { recognizer?.close() }
            recognizer = null
        }
    }

    @SuppressLint("MissingPermission")
    private fun openAndStartRecord(bufferSize: Int): AudioRecord? {
        val sources = intArrayOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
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

    private fun computeRms(buf: ByteArray, len: Int): Float {
        var sum = 0.0
        var count = 0
        var i = 0
        while (i + 1 < len) {
            val sample = ((buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xFF)).toShort().toFloat() / 32768f
            sum += sample * sample
            count++
            i += 2
        }
        val rms = if (count > 0) kotlin.math.sqrt(sum / count).toFloat() else 0f
        return (rms * 4.5f).coerceIn(0f, 1f)
    }

    private fun extractMatchedPhrase(jsonStr: String): String? {
        val raw = runCatching {
            JsonParser.parseString(jsonStr).asJsonObject.get("text")?.asString
        }.getOrNull()?.trim()?.lowercase().orEmpty()
        if (raw.isEmpty()) return null
        val cleaned = raw.split(Regex("\\s+"))
            .filter { it.isNotBlank() && it != "[unk]" }
            .joinToString(" ")
        if (cleaned.isEmpty()) return null
        return JarvisConstants.WAKE_PHRASES.firstOrNull { phrase ->
            cleaned == phrase || cleaned.startsWith("$phrase ") || cleaned.endsWith(" $phrase")
        }
    }

    private class PcmRingBuffer(private val capacity: Int) {
        private val data = ByteArray(capacity)
        private var writePos = 0
        private var filled = 0

        fun write(src: ByteArray, len: Int) {
            var offset = 0
            var remaining = len
            while (remaining > 0) {
                val space = capacity - writePos
                val chunk = minOf(remaining, space)
                System.arraycopy(src, offset, data, writePos, chunk)
                writePos = (writePos + chunk) % capacity
                filled = minOf(capacity, filled + chunk)
                offset += chunk
                remaining -= chunk
            }
        }

        fun snapshot(): ByteArray {
            val out = ByteArray(filled)
            if (filled < capacity) {
                System.arraycopy(data, 0, out, 0, filled)
            } else {
                val tail = capacity - writePos
                System.arraycopy(data, writePos, out, 0, tail)
                System.arraycopy(data, 0, out, tail, writePos)
            }
            return out
        }
    }

    companion object {
        private const val SAMPLE_RATE = 16000
        private const val SAMPLE_RATE_F = 16000f
        private const val READ_BYTES = 1600 // 50 ms chunks at 16 kHz mono 16-bit PCM
        private const val RING_BUFFER_BYTES = SAMPLE_RATE * 2 * 26 / 10 // 2.6 seconds PCM
        private const val PLAYBACK_GUARD_WINDOW_MS = 2600L
        private const val GRAMMAR_JSON = """["hey jarvis","ok jarvis","jarvis","[unk]"]"""
    }
}

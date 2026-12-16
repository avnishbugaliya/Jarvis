package com.jarvis.assistant.wake

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import com.google.gson.JsonParser
import com.jarvis.assistant.data.JarvisConstants
import org.vosk.Model
import org.vosk.Recognizer
import java.util.concurrent.atomic.AtomicBoolean

class WakeWordEngine(private val context: Context) {

    private val running = AtomicBoolean(false)
    private val lock = Any()

    private var audioRecord: AudioRecord? = null
    private var recognizer: Recognizer? = null
    private var workerThread: Thread? = null

    fun start(
        onWakeDetected: (String) -> Unit,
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

            val thread = Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                val buffer = ByteArray(READ_BYTES)
                while (running.get()) {
                    val bytesRead = record.read(buffer, 0, buffer.size)
                    if (bytesRead <= 0) {
                        if (bytesRead < 0 && running.get()) {
                            onError("wake mic read failed")
                            break
                        }
                        continue
                    }

                    // Ignore partialResult completely; only evaluate finalized recognizer output.
                    val isFinal = rec.acceptWaveForm(buffer, bytesRead)
                    if (isFinal) {
                        val phrase = extractMatchedPhrase(rec.result)
                        if (phrase != null && running.get()) {
                            onWakeDetected(phrase)
                            break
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
     * Synchronously stops and releases AudioRecord and closes Recognizer
     * so LiveVoiceSession never contends for microphone ownership.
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

    private fun extractMatchedPhrase(jsonStr: String): String? {
        val text = runCatching {
            JsonParser.parseString(jsonStr).asJsonObject.get("text")?.asString
        }.getOrNull()?.trim()?.lowercase().orEmpty()
        return JarvisConstants.WAKE_PHRASES.firstOrNull { it == text }
    }

    companion object {
        private const val SAMPLE_RATE = 16000
        private const val SAMPLE_RATE_F = 16000f
        private const val READ_BYTES = 3200 // 100 ms chunks at 16 kHz mono 16-bit PCM
        private const val GRAMMAR_JSON = """["hey jarvis","ok jarvis","jarvis","[unk]"]"""
    }
}

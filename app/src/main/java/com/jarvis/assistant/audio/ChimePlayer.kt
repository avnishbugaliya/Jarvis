package com.jarvis.assistant.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.sin

object ChimePlayer {

    private const val SAMPLE_RATE = 24000

    fun playConnectChime() {
        Thread({
            runCatching {
                val tone1 = synthTone(587.33, 75, 0.16)
                val gap = ShortArray((SAMPLE_RATE * 0.025).toInt())
                val tone2 = synthTone(880.0, 95, 0.18)
                val samples = tone1 + gap + tone2

                val minBuf = AudioTrack.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(samples.size * 2)

                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(SAMPLE_RATE)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()

                track.write(samples, 0, samples.size)
                track.play()
                Thread.sleep(260)
                track.stop()
                track.release()
            }
        }, "JarvisChime").start()
    }

    private fun synthTone(freqHz: Double, durationMs: Int, volume: Double): ShortArray {
        val count = (SAMPLE_RATE * durationMs) / 1000
        val out = ShortArray(count)
        val fadeSamples = (count * 0.25).toInt().coerceAtLeast(1)
        for (i in 0 until count) {
            val env = when {
                i < fadeSamples -> i.toDouble() / fadeSamples
                i > count - fadeSamples -> (count - i).toDouble() / fadeSamples
                else -> 1.0
            }
            val s = sin(2.0 * PI * freqHz * i / SAMPLE_RATE) * env * volume * Short.MAX_VALUE
            out[i] = s.toInt().toShort()
        }
        return out
    }
}

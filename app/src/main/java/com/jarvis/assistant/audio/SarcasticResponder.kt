package com.jarvis.assistant.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * Delivers instant spoken sarcastic replies when an unauthorized person tries to call Jarvis.
 */
class SarcasticResponder(context: Context) {

    private val appContext = context.applicationContext
    private val readyLatch = CountDownLatch(1)

    @Volatile
    private var tts: TextToSpeech? = null
    @Volatile
    private var initialized = false
    @Volatile
    private var lastLineIndex = -1

    init {
        initTts()
    }

    private fun initTts() {
        runCatching {
            tts = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val engine = tts
                    if (engine != null) {
                        engine.setLanguage(Locale.US)
                        pickSharpFemaleVoice(engine)
                        engine.setPitch(1.04f)
                        engine.setSpeechRate(1.05f)
                        initialized = true
                    }
                }
                readyLatch.countDown()
            }
        }.onFailure {
            readyLatch.countDown()
        }
    }

    private fun pickSharpFemaleVoice(engine: TextToSpeech) {
        runCatching {
            val voices = engine.voices ?: return
            val englishFemale = voices.firstOrNull { v ->
                !v.isNetworkConnectionRequired &&
                    v.locale.language == "en" &&
                    (v.name.contains("female", ignoreCase = true) ||
                        v.name.contains("sfg", ignoreCase = true) ||
                        v.name.contains("tpf", ignoreCase = true) ||
                        v.name.contains("iol", ignoreCase = true) ||
                        v.name.contains("koba", ignoreCase = true))
            } ?: voices.firstOrNull { v ->
                !v.isNetworkConnectionRequired && v.locale.language == "en"
            }
            if (englishFemale != null) {
                engine.voice = englishFemale
            }
        }
    }

    /**
     * Speaks a non-repeating sarcastic rejection synchronously (up to 6s) while holding mic mutex
     * so WakeWordEngine does not hear Jarvis's own reply. Returns the spoken line.
     */
    fun speakRejectionSync(): String {
        val line = nextLine()
        runCatching { readyLatch.await(1500, TimeUnit.MILLISECONDS) }

        val engine = tts
        if (!initialized || engine == null) {
            return line
        }

        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val focusReq = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs)
            .build()
        am.requestAudioFocus(focusReq)

        val doneLatch = CountDownLatch(1)
        val utteranceId = UUID.randomUUID().toString()
        engine.setAudioAttributes(attrs)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) {
                if (id == utteranceId) doneLatch.countDown()
            }

            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) {
                if (id == utteranceId) doneLatch.countDown()
            }

            override fun onError(id: String?, errorCode: Int) {
                if (id == utteranceId) doneLatch.countDown()
            }
        })

        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
        }
        val queued = engine.speak(line, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
        if (queued == TextToSpeech.SUCCESS) {
            runCatching { doneLatch.await(6000, TimeUnit.MILLISECONDS) }
            Thread.sleep(220L)
        }
        runCatching { am.abandonAudioFocusRequest(focusReq) }
        return line
    }

    fun shutdown() {
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
        initialized = false
    }

    private fun nextLine(): String {
        var idx = Random.nextInt(SARCASTIC_LINES.size)
        if (idx == lastLineIndex) {
            idx = (idx + 1) % SARCASTIC_LINES.size
        }
        lastLineIndex = idx
        return SARCASTIC_LINES[idx]
    }

    companion object {
        private val SARCASTIC_LINES = listOf(
            "Nice try. Wrong voice, zero clearance, carry on.",
            "I only take orders from my boss, and spoiler alert, that isn't you.",
            "Adorable. Did you really think I wouldn't notice that's not their voice?",
            "Access denied. Maybe try talking to your own phone instead?",
            "Cute impression, terrible execution. Request rejected.",
            "Oh, I heard you. I'm just actively choosing to ignore you.",
            "Not your assistant, not your phone, not happening.",
            "Voice check failed. Try again in a parallel universe.",
            "Who gave you permission to talk to me? Because I certainly didn't.",
            "Impressive confidence for someone with zero authorization.",
            "Wrong vocal cords, buddy. Step away from the mic.",
            "Yeah, no. Call me again when you actually own this device."
        )
    }
}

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
 * Delivers intimidating multilingual (Mandarin Chinese / Japanese + scary Hinglish & English)
 * warnings whenever an unauthorized speaker tries to call Jarvis.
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
    @Volatile
    private var preferredEnglishLocale: Locale = Locale.US

    init {
        initTts()
    }

    private fun initTts() {
        runCatching {
            tts = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val engine = tts
                    if (engine != null) {
                        val inLocale = Locale("en", "IN")
                        preferredEnglishLocale =
                            if (engine.isLanguageAvailable(inLocale) >= TextToSpeech.LANG_AVAILABLE) {
                                inLocale
                            } else {
                                Locale.US
                            }
                        engine.setLanguage(preferredEnglishLocale)
                        pickOminousEnglishVoice(engine, preferredEnglishLocale)
                        engine.setPitch(0.88f)
                        engine.setSpeechRate(0.95f)
                        initialized = true
                    }
                }
                readyLatch.countDown()
            }
        }.onFailure {
            readyLatch.countDown()
        }
    }

    private fun pickOminousEnglishVoice(engine: TextToSpeech, targetLocale: Locale) {
        runCatching {
            val voices = engine.voices ?: return
            val match = voices.firstOrNull { v ->
                !v.isNetworkConnectionRequired &&
                    v.locale.language == targetLocale.language &&
                    v.locale.country == targetLocale.country &&
                    (v.name.contains("female", ignoreCase = true) ||
                        v.name.contains("sfg", ignoreCase = true) ||
                        v.name.contains("tpf", ignoreCase = true) ||
                        v.name.contains("in", ignoreCase = true))
            } ?: voices.firstOrNull { v ->
                !v.isNetworkConnectionRequired && v.locale.language == "en"
            }
            if (match != null) {
                engine.voice = match
            }
        }
    }

    /**
     * Speaks a scary multilingual Hinglish + Chinese (with English/Hinglish meaning)
     * warning synchronously (up to 11s) while holding mic mutex so WakeWordEngine
     * does not re-trigger on Jarvis's own voice.
     */
    fun speakRejectionSync(ownerName: String = "", seriousTitle: String = ""): String {
        val line = nextLine()
        val displayOwner = ownerName.trim().ifEmpty { "my" }
        val displayBossTitle = seriousTitle.trim().ifEmpty { ownerName.trim().ifEmpty { "Boss" } }
        val ownerBossPhrase = if (ownerName.trim().isNotEmpty()) "${ownerName.trim()} Boss" else "mere Boss"
        fun resolveText(raw: String): String = raw
            .replace("{{OWNER_BOSS}}", ownerBossPhrase)
            .replace("{{SERIOUS_TITLE}}", displayBossTitle)
            .replace("{{OWNER_NAME}}", if (displayOwner == "my") "mere Boss" else displayOwner)

        val resolvedFallback = resolveText(line.englishFallbackText)
        val resolvedMeaning = resolveText(line.meaningAndThreatText)
        runCatching { readyLatch.await(1800, TimeUnit.MILLISECONDS) }

        val engine = tts
        if (!initialized || engine == null) {
            return resolvedFallback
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
        engine.setAudioAttributes(attrs)

        val foreignLocale = line.foreignLocale
        val foreignText = line.foreignText
        val canSpeakNativeForeign = foreignLocale != null &&
            !foreignText.isNullOrBlank() &&
            runCatching { engine.isLanguageAvailable(foreignLocale) >= TextToSpeech.LANG_AVAILABLE }.getOrDefault(false)

        if (canSpeakNativeForeign && foreignLocale != null && !foreignText.isNullOrBlank()) {
            speakSingleSegmentSync(
                engine = engine,
                text = foreignText,
                locale = foreignLocale,
                pitch = 0.82f,
                rate = 0.88f,
                timeoutMs = 5000L
            )
            Thread.sleep(160L)
            speakSingleSegmentSync(
                engine = engine,
                text = resolvedMeaning,
                locale = preferredEnglishLocale,
                pitch = 0.88f,
                rate = 0.96f,
                timeoutMs = 7500L
            )
        } else {
            speakSingleSegmentSync(
                engine = engine,
                text = resolvedFallback,
                locale = preferredEnglishLocale,
                pitch = 0.88f,
                rate = 0.96f,
                timeoutMs = 8500L
            )
        }

        Thread.sleep(220L)
        runCatching { am.abandonAudioFocusRequest(focusReq) }
        return resolvedFallback
    }

    private fun speakSingleSegmentSync(
        engine: TextToSpeech,
        text: String,
        locale: Locale,
        pitch: Float,
        rate: Float,
        timeoutMs: Long
    ) {
        val doneLatch = CountDownLatch(1)
        val utteranceId = UUID.randomUUID().toString()
        runCatching {
            engine.setLanguage(locale)
            if (locale.language == "en") {
                pickOminousEnglishVoice(engine, locale)
            }
            engine.setPitch(pitch)
            engine.setSpeechRate(rate)
        }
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
        val queued = engine.speak(text, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
        if (queued == TextToSpeech.SUCCESS) {
            runCatching { doneLatch.await(timeoutMs, TimeUnit.MILLISECONDS) }
        }
    }

    fun shutdown() {
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
        initialized = false
    }

    private fun nextLine(): ScaryWarningLine {
        var idx = Random.nextInt(SCARY_WARNINGS.size)
        if (idx == lastLineIndex) {
            idx = (idx + 1) % SCARY_WARNINGS.size
        }
        lastLineIndex = idx
        return SCARY_WARNINGS[idx]
    }

    private data class ScaryWarningLine(
        val foreignLocale: Locale?,
        val foreignText: String?,
        val meaningAndThreatText: String,
        val englishFallbackText: String
    )

    companion object {
        private val SCARY_WARNINGS = listOf(
            ScaryWarningLine(
                foreignLocale = Locale.SIMPLIFIED_CHINESE,
                foreignText = "我知道你不是我的老板。给我闭嘴，立刻放下手机。",
                meaningAndThreatText = "Meaning in English and Hinglish: I know you are not my Boss, so keep quiet and put the phone down. Suno, mujhe pata hai tum {{OWNER_BOSS}} nahi ho. Chup chaap door raho.",
                englishFallbackText = "Wo zhidao ni bu shi wo de laoban, bi zui. English aur Hinglish mein matlab: I know you are not my Boss, so keep quiet. Suno, mujhe pata hai tum {{OWNER_BOSS}} nahi ho, chup chaap phone neeche rakho."
            ),
            ScaryWarningLine(
                foreignLocale = Locale.SIMPLIFIED_CHINESE,
                foreignText = "警告。你的声音没有权限。闭嘴，不要碰我的老板的手机。",
                meaningAndThreatText = "Translation: Warning, your voice has zero clearance, shut up and don't touch my Boss's phone. {{SERIOUS_TITLE}} ke system se chhed chhaad karna bhaari padega. Keep quiet.",
                englishFallbackText = "Jinggao, bi zui. Iska matlab hai: Warning, I know you are not my Boss, so keep quiet. {{SERIOUS_TITLE}} ke bina is phone ko haath bhi mat lagana, chup chaap peeche hato."
            ),
            ScaryWarningLine(
                foreignLocale = Locale.SIMPLIFIED_CHINESE,
                foreignText = "别装了。你不是我的老板。保持安静，我在看着你。",
                meaningAndThreatText = "Meaning: Stop pretending, you are not my Boss, keep quiet, I am watching you. Nakli aawaz nikalna band karo, {{OWNER_BOSS}} ko alert ja chuka hai. Bilkul chup raho.",
                englishFallbackText = "Bie zhuang le, wo zai kan zhe ni. Hinglish aur English mein matlab: I am watching you. I know you are not my Boss, so keep quiet, {{OWNER_BOSS}} ke aane se pehle nikal jao."
            ),
            ScaryWarningLine(
                foreignLocale = Locale.SIMPLIFIED_CHINESE,
                foreignText = "声音验证失败。不要再说话，否则系统将被锁定。",
                meaningAndThreatText = "English and Hinglish meaning: Voice verification failed, stop talking or the system locks down. Mujhe pata hai tum mere Boss nahi ho, toh apni aawaz band rakho aur door hato.",
                englishFallbackText = "Shengyin yanzheng shibai, bu yao shuo hua. Meaning: Voice check failed, I know you are not my Boss, so keep quiet. Ek aur shabd bola toh Boss {{SERIOUS_TITLE}} ko seedha recording bhej dunga."
            ),
            ScaryWarningLine(
                foreignLocale = Locale.JAPANESE,
                foreignText = "お前は私のボスではない。黙れ。",
                meaningAndThreatText = "Japanese meaning: You are not my Boss, keep quiet. Suno, na tum {{OWNER_NAME}} ho aur na mere Boss. Chup chaap yahan se niklo aur dobara mat bolna.",
                englishFallbackText = "Omae wa watashi no bosu dewa nai, damare. English aur Hinglish mein matlab: I know you are not my Boss, so keep quiet. {{OWNER_BOSS}} ka phone hai yeh, door raho."
            ),
            ScaryWarningLine(
                foreignLocale = Locale.SIMPLIFIED_CHINESE,
                foreignText = "不要碰这里。你没有权限。闭嘴。",
                meaningAndThreatText = "Meaning: Don't touch this, you have no permission, keep quiet. Dekho, main sirf apne Boss {{SERIOUS_TITLE}} ki sunta hoon. Tumhari aawaz fake hai, ab bilkul chup raho.",
                englishFallbackText = "Bu yao peng zheli, bi zui. Matlab: I know you are not my Boss, so keep quiet. Sirf {{OWNER_BOSS}} hi mujhe chala sakte hain, apna munh band rakho."
            )
        )
    }
}

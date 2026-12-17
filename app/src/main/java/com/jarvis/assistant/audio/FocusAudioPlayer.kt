package com.jarvis.assistant.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import com.jarvis.assistant.R
import kotlin.random.Random

/**
 * Plays normalized discipline/motivation audio clips extracted from the user's
 * uploaded videos whenever Focus Mode blocks a distraction.
 */
object FocusAudioPlayer {

    private val CLIPS = intArrayOf(
        R.raw.focus_clip_01,
        R.raw.focus_clip_02,
        R.raw.focus_clip_03,
        R.raw.focus_clip_04,
        R.raw.focus_clip_05,
        R.raw.focus_clip_06,
        R.raw.focus_clip_07,
        R.raw.focus_clip_08,
        R.raw.focus_clip_09,
        R.raw.focus_clip_10,
        R.raw.focus_clip_11,
        R.raw.focus_clip_12,
        R.raw.focus_clip_13
    )

    val CLIP_COUNT: Int get() = CLIPS.size

    private val lock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var mediaPlayer: MediaPlayer? = null
    @Volatile
    private var focusRequest: AudioFocusRequest? = null
    @Volatile
    private var lastIndex: Int = -1
    @Volatile
    private var lastTriggerMs: Long = 0L

    fun playIntervention(context: Context) {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            if (mediaPlayer?.isPlaying == true && (now - lastTriggerMs) < 2500L) {
                return
            }
            lastTriggerMs = now
        }

        val nextIdx = pickNextIndex()
        playResource(context.applicationContext, CLIPS[nextIdx])
    }

    fun playPreviewClip(context: Context, index: Int = 0) {
        val safeIdx = index.coerceIn(0, CLIPS.lastIndex)
        lastIndex = safeIdx
        playResource(context.applicationContext, CLIPS[safeIdx])
    }

    fun stop() {
        mainHandler.post {
            synchronized(lock) {
                stopLocked(context = null)
            }
        }
    }

    fun isPlaying(): Boolean = synchronized(lock) {
        runCatching { mediaPlayer?.isPlaying == true }.getOrDefault(false)
    }

    private fun pickNextIndex(): Int {
        if (CLIPS.size <= 1) return 0
        var candidate = Random.nextInt(CLIPS.size)
        if (candidate == lastIndex) {
            candidate = (candidate + 1 + Random.nextInt(CLIPS.size - 1)) % CLIPS.size
        }
        lastIndex = candidate
        return candidate
    }

    private fun playResource(appContext: Context, resId: Int) {
        mainHandler.post {
            synchronized(lock) {
                stopLocked(appContext)

                val am = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()

                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(attrs)
                    .setAcceptsDelayedFocusGain(false)
                    .setOnAudioFocusChangeListener { }
                    .build()
                am.requestAudioFocus(req)
                focusRequest = req

                val mp = runCatching {
                    MediaPlayer.create(appContext, resId, attrs, AudioManager.AUDIO_SESSION_ID_GENERATE)
                }.getOrNull() ?: runCatching {
                    MediaPlayer.create(appContext, resId)
                }.getOrNull()

                if (mp == null) {
                    abandonFocusLocked(appContext)
                    return@post
                }

                mp.setAudioAttributes(attrs)
                mp.setVolume(1.0f, 1.0f)
                mp.setOnCompletionListener {
                    synchronized(lock) {
                        stopLocked(appContext)
                    }
                }
                mp.setOnErrorListener { _, _, _ ->
                    synchronized(lock) {
                        stopLocked(appContext)
                    }
                    true
                }

                mediaPlayer = mp
                runCatching { mp.start() }.onFailure {
                    stopLocked(appContext)
                }
            }
        }
    }

    private fun stopLocked(context: Context?) {
        mediaPlayer?.let { mp ->
            runCatching {
                if (mp.isPlaying) mp.stop()
            }
            runCatching { mp.release() }
        }
        mediaPlayer = null
        if (context != null) {
            abandonFocusLocked(context)
        }
    }

    private fun abandonFocusLocked(context: Context) {
        focusRequest?.let { req ->
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            runCatching { am.abandonAudioFocusRequest(req) }
        }
        focusRequest = null
    }
}

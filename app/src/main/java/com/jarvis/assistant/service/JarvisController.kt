package com.jarvis.assistant.service

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.jarvis.assistant.MainActivity
import com.jarvis.assistant.audio.FocusAudioPlayer
import com.jarvis.assistant.data.JarvisPreferences
import com.jarvis.assistant.data.JarvisSettingsState
import com.jarvis.assistant.live.LiveVoiceSession
import com.jarvis.assistant.live.VoicePreviewPlayer
import com.jarvis.assistant.tools.ToolDispatcher
import com.jarvis.assistant.ui.orb.OrbState
import com.jarvis.assistant.wake.SpeakerVerifier
import com.jarvis.assistant.wake.VoiceMatchResult
import com.jarvis.assistant.wake.WakeWordEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

data class JarvisUiState(
    val orbState: OrbState = OrbState.STANDBY,
    val audioLevel: Float = 0f,
    val transientError: String? = null,
    val isTaskRunning: Boolean = false,
    val accessibilityEnabled: Boolean = false,
    val settings: JarvisSettingsState = JarvisSettingsState(),
    val pinChallengeActive: Boolean = false,
    val pinChallengeHint: String = "voice mismatch — enter pin",
    val isRecordingSample: Boolean = false,
    val enrollingSampleLevel: Float = 0f,
    val debugVisible: Boolean = false,
    val debugStateOverride: OrbState? = null,
    val debugAudioLevel: Float = 0.5f,
    val debugPulseEnabled: Boolean = true
) {
    val effectiveOrbState: OrbState
        get() = debugStateOverride ?: orbState

    val effectiveAudioLevel: Float
        get() = if (debugStateOverride != null) debugAudioLevel else audioLevel

    val statusText: String
        get() = when {
            transientError != null -> transientError
            debugStateOverride != null -> debugStateOverride.label
            pinChallengeActive -> "enter fallback pin"
            !settings.hasApiKey && orbState == OrbState.STANDBY -> "add your api key in settings"
            settings.focusModeEnabled && orbState == OrbState.STANDBY -> "standby · focus on"
            else -> orbState.label
        }
}

class JarvisController private constructor(context: Context) {

    private val appContext = context.applicationContext
    val prefs = JarvisPreferences(appContext)
    val voicePreviewPlayer = VoicePreviewPlayer(appContext)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val micExecutor = Executors.newSingleThreadExecutor()

    private val wakeWordEngine = WakeWordEngine(appContext)
    private val toolDispatcher = ToolDispatcher(
        context = appContext,
        prefs = prefs,
        onVoiceUpdated = { prefs.refresh() },
        onFocusBlocked = { cat ->
            FocusAudioPlayer.playIntervention(appContext)
            showTransientError("focus blocked: ${cat.shortLabel}")
        }
    )

    private val _uiState = MutableStateFlow(
        JarvisUiState(
            accessibilityEnabled = JarvisAccessibilityService.isConnected(),
            settings = prefs.state.value
        )
    )
    val uiState: StateFlow<JarvisUiState> = _uiState.asStateFlow()

    @Volatile
    private var liveSession: LiveVoiceSession? = null
    @Volatile
    private var serviceActive = false
    @Volatile
    private var pendingPinWakePhrase: String? = null
    private var errorClearJob: Job? = null
    private var pinTimeoutJob: Job? = null

    init {
        JarvisAccessibilityService.onFocusBlockedEvent = { cat ->
            showTransientError("focus blocked: ${cat.shortLabel}")
        }
        scope.launch {
            prefs.state.collect { settings ->
                _uiState.update { it.copy(settings = settings) }
            }
        }
    }

    fun onServiceStarted() {
        serviceActive = true
        syncWakeWordState()
    }

    fun onServiceStopped() {
        serviceActive = false
        micExecutor.execute {
            wakeWordEngine.stopSync()
            liveSession?.stop()
            liveSession = null
        }
    }

    fun syncWakeWordState() {
        micExecutor.execute {
            if (!serviceActive || !prefs.isWakeWordEnabled() || !hasMicPermission()) {
                wakeWordEngine.stopSync()
                return@execute
            }
            if (liveSession != null || _uiState.value.pinChallengeActive || _uiState.value.isRecordingSample) {
                return@execute
            }
            startWakeWordInternal()
        }
    }

    fun setWakeWordEnabled(enabled: Boolean) {
        prefs.setWakeWordEnabled(enabled)
        syncWakeWordState()
    }

    fun setDarkTheme(isDark: Boolean) {
        prefs.setDarkTheme(isDark)
    }

    fun setFocusModeEnabled(enabled: Boolean) {
        prefs.setFocusModeEnabled(enabled)
        if (!enabled) {
            FocusAudioPlayer.stop()
        }
    }

    fun setVoiceAuthEnabled(enabled: Boolean) {
        if (enabled && prefs.getVoiceprint() == null) {
            showTransientError("enroll voice first")
            return
        }
        prefs.setVoiceAuthEnabled(enabled)
    }

    fun clearVoiceAuth() {
        prefs.clearVoiceprint()
    }

    fun startVoiceSampleCapture(onResult: (FloatArray?) -> Unit) {
        if (!hasMicPermission()) {
            showTransientError("mic permission needed")
            onResult(null)
            return
        }
        micExecutor.execute {
            wakeWordEngine.stopSync()
            _uiState.update { it.copy(isRecordingSample = true, enrollingSampleLevel = 0f) }

            val pcm = wakeWordEngine.captureEnrollmentSample(durationMs = 2200L) { lvl ->
                _uiState.update { it.copy(enrollingSampleLevel = lvl) }
            }

            _uiState.update { it.copy(isRecordingSample = false, enrollingSampleLevel = 0f) }

            val embedding = pcm?.let { SpeakerVerifier.extractEmbedding(it)?.first }
            if (serviceActive && prefs.isWakeWordEnabled() && liveSession == null) {
                startWakeWordInternal()
            }
            scope.launch {
                onResult(embedding)
            }
        }
    }

    fun completeVoiceEnrollment(embeddings: List<FloatArray>, pin: String?): Boolean {
        val centroid = SpeakerVerifier.buildCentroid(embeddings) ?: return false
        if (!pin.isNullOrBlank() && !prefs.setFallbackPin(pin)) {
            return false
        }
        prefs.saveVoiceprint(centroid, embeddings.size)
        prefs.setVoiceAuthEnabled(true)
        return true
    }

    fun submitPinChallenge(pin: String): Boolean {
        if (!prefs.verifyFallbackPin(pin)) {
            _uiState.update { it.copy(pinChallengeHint = "wrong pin — try again") }
            return false
        }
        val phrase = pendingPinWakePhrase ?: "Hey Jarvis"
        pendingPinWakePhrase = null
        pinTimeoutJob?.cancel()
        _uiState.update { it.copy(pinChallengeActive = false) }
        micExecutor.execute {
            launchLiveSessionLocked(phrase)
        }
        return true
    }

    fun cancelPinChallenge() {
        pendingPinWakePhrase = null
        pinTimeoutJob?.cancel()
        _uiState.update { it.copy(pinChallengeActive = false) }
        syncWakeWordState()
    }

    fun refreshAccessibilityStatus() {
        _uiState.update { it.copy(accessibilityEnabled = JarvisAccessibilityService.isConnected()) }
    }

    fun cancelActiveTask() {
        liveSession?.cancelActiveTask()
        toolDispatcher.cancelActiveTask()
    }

    fun showTransientError(message: String) {
        val cleaned = message.trim().lowercase().take(48)
        if (cleaned.isEmpty()) return
        errorClearJob?.cancel()
        _uiState.update { it.copy(transientError = cleaned) }
        errorClearJob = scope.launch {
            delay(4500L)
            _uiState.update { it.copy(transientError = null) }
        }
    }

    fun toggleDebugRow() {
        _uiState.update { current ->
            val nextVisible = !current.debugVisible
            current.copy(
                debugVisible = nextVisible,
                debugStateOverride = if (nextVisible) current.debugStateOverride else null
            )
        }
    }

    fun setDebugStateOverride(state: OrbState?) {
        _uiState.update { it.copy(debugStateOverride = state) }
    }

    fun setDebugAudioLevel(level: Float) {
        _uiState.update { it.copy(debugAudioLevel = level.coerceIn(0f, 1f)) }
    }

    fun toggleDebugPulse() {
        _uiState.update { it.copy(debugPulseEnabled = !it.debugPulseEnabled) }
    }

    private fun startWakeWordInternal() {
        wakeWordEngine.start(
            onWakeDetected = { phrase, recentPcm ->
                handleWakeWordHit(phrase, recentPcm)
            },
            onError = { err ->
                showTransientError(err)
            }
        )
    }

    private fun handleWakeWordHit(wakePhrase: String, recentPcm16k: ByteArray) {
        micExecutor.execute {
            // Strictly release Vosk AudioRecord & Recognizer before starting Gemini Live.
            wakeWordEngine.stopSync()

            if (!hasMicPermission()) {
                showTransientError("mic permission needed")
                return@execute
            }
            if (prefs.getApiKey().isBlank()) {
                showTransientError("add your api key in settings")
                if (serviceActive && prefs.isWakeWordEnabled()) {
                    startWakeWordInternal()
                }
                return@execute
            }
            if (liveSession != null) return@execute

            // Speaker verification gate when Voice Auth is enabled & enrolled
            val enrolled = prefs.getVoiceprint()
            if (prefs.isVoiceAuthEnabled() && enrolled != null) {
                when (val result = SpeakerVerifier.verify(enrolled, recentPcm16k, prefs.hasFallbackPin())) {
                    is VoiceMatchResult.Verified -> {
                        // Authorized owner voice -> launch Gemini Live immediately.
                    }
                    is VoiceMatchResult.NeedsPinFallback -> {
                        val pm = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager
                        if (!pm.isInteractive && !result.noisyOrBorderline) {
                            // Unattended mismatch with screen off -> stay locked silently.
                            if (serviceActive && prefs.isWakeWordEnabled()) {
                                startWakeWordInternal()
                            }
                            return@execute
                        }
                        triggerPinChallenge(
                            wakePhrase = wakePhrase,
                            hint = if (result.noisyOrBorderline) {
                                "noisy background — enter pin"
                            } else {
                                "voice unrecognized — enter pin"
                            }
                        )
                        return@execute
                    }
                    is VoiceMatchResult.Rejected -> {
                        showTransientError(result.reason)
                        if (serviceActive && prefs.isWakeWordEnabled()) {
                            startWakeWordInternal()
                        }
                        return@execute
                    }
                }
            }

            launchLiveSessionLocked(wakePhrase)
        }
    }

    private fun triggerPinChallenge(wakePhrase: String, hint: String) {
        pendingPinWakePhrase = wakePhrase
        _uiState.update {
            it.copy(
                pinChallengeActive = true,
                pinChallengeHint = hint
            )
        }
        runCatching {
            val intent = Intent(appContext, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            appContext.startActivity(intent)
        }
        pinTimeoutJob?.cancel()
        pinTimeoutJob = scope.launch {
            delay(15_000L)
            if (_uiState.value.pinChallengeActive) {
                cancelPinChallenge()
            }
        }
    }

    private fun launchLiveSessionLocked(wakePhrase: String) {
        if (liveSession != null) return
        FocusAudioPlayer.stop()

        val session = LiveVoiceSession(
            context = appContext,
            prefs = prefs,
            toolDispatcher = toolDispatcher,
            wakePhrase = wakePhrase,
            onStateChange = { state ->
                _uiState.update { it.copy(orbState = state) }
            },
            onAudioLevel = { level ->
                _uiState.update { it.copy(audioLevel = level) }
            },
            onTransientError = { err ->
                showTransientError(err)
            },
            onTaskActiveChange = { running ->
                _uiState.update { it.copy(isTaskRunning = running) }
            },
            onSessionEnded = {
                micExecutor.execute {
                    liveSession = null
                    _uiState.update {
                        it.copy(
                            orbState = OrbState.STANDBY,
                            audioLevel = 0f,
                            isTaskRunning = false
                        )
                    }
                    if (serviceActive && prefs.isWakeWordEnabled() && hasMicPermission()) {
                        startWakeWordInternal()
                    }
                }
            }
        )

        liveSession = session
        if (!session.start()) {
            liveSession = null
            if (serviceActive && prefs.isWakeWordEnabled()) {
                startWakeWordInternal()
            }
        }
    }

    fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    companion object {
        @Volatile
        private var instance: JarvisController? = null

        fun get(context: Context): JarvisController =
            instance ?: synchronized(this) {
                instance ?: JarvisController(context).also { instance = it }
            }
    }
}

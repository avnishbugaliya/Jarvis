package com.jarvis.assistant.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.jarvis.assistant.data.JarvisPreferences
import com.jarvis.assistant.data.JarvisSettingsState
import com.jarvis.assistant.live.LiveVoiceSession
import com.jarvis.assistant.live.VoicePreviewPlayer
import com.jarvis.assistant.tools.ToolDispatcher
import com.jarvis.assistant.ui.orb.OrbState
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
            !settings.hasApiKey && orbState == OrbState.STANDBY -> "add your api key in settings"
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
        onVoiceUpdated = { prefs.refresh() }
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
    private var errorClearJob: Job? = null

    init {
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
            if (liveSession != null) return@execute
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
            onWakeDetected = {
                handleWakeWordHit()
            },
            onError = { err ->
                showTransientError(err)
            }
        )
    }

    private fun handleWakeWordHit() {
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

            val session = LiveVoiceSession(
                context = appContext,
                prefs = prefs,
                toolDispatcher = toolDispatcher,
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

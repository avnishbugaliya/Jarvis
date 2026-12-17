package com.jarvis.assistant.live

import android.content.Context
import com.google.gson.JsonObject
import com.jarvis.assistant.audio.AudioSessionRouter
import com.jarvis.assistant.audio.ChimePlayer
import com.jarvis.assistant.audio.MicRecorder
import com.jarvis.assistant.audio.PcmPlayer
import com.jarvis.assistant.data.JarvisPreferences
import com.jarvis.assistant.tools.ToolDispatcher
import com.jarvis.assistant.ui.orb.OrbState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class LiveVoiceSession(
    private val context: Context,
    private val prefs: JarvisPreferences,
    private val toolDispatcher: ToolDispatcher,
    private val wakePhrase: String = "Hey Jarvis",
    private val onStateChange: (OrbState) -> Unit,
    private val onAudioLevel: (Float) -> Unit,
    private val onTransientError: (String) -> Unit,
    private val onTaskActiveChange: (Boolean) -> Unit,
    private val onSessionEnded: () -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val router = AudioSessionRouter(context)
    private val micRecorder = MicRecorder()
    private val pcmPlayer = PcmPlayer { level ->
        if (!ended.get() && currentOrbState == OrbState.SPEAKING) {
            onAudioLevel(level)
        }
    }
    private val client = GeminiLiveClient()

    private val ended = AtomicBoolean(false)
    private val setupCompleted = AtomicBoolean(false)
    private val lastActivityMs = AtomicLong(System.currentTimeMillis())

    @Volatile
    private var currentOrbState = OrbState.LISTENING
    @Volatile
    private var reconnectAttempts = 0
    @Volatile
    private var pendingVoiceSwitch: String? = null
    @Volatile
    private var toolRunning = false
    @Volatile
    private var sentWakeGreeting = false

    private var silenceWatchdogJob: Job? = null

    fun start(): Boolean {
        val apiKey = prefs.getApiKey()
        if (apiKey.isBlank()) {
            onTransientError("add your api key in settings")
            return false
        }

        ended.set(false)
        setupCompleted.set(false)
        sentWakeGreeting = false
        reconnectAttempts = 0
        lastActivityMs.set(System.currentTimeMillis())
        toolDispatcher.resetForSession()

        router.acquire()
        ChimePlayer.playConnectChime()
        pcmPlayer.start()

        val micStarted = micRecorder.start(
            muteFirstMs = 180L,
            onChunk = { pcm, level ->
                if (ended.get()) return@start
                if (level > 0.015f) {
                    lastActivityMs.set(System.currentTimeMillis())
                }
                if (currentOrbState == OrbState.LISTENING) {
                    onAudioLevel(level)
                }
                // Wait for setupComplete before streaming realtimeInput audio frames.
                if (setupCompleted.get()) {
                    client.sendPcmChunk(pcm)
                }
            },
            onError = { err ->
                if (!ended.get()) {
                    onTransientError(err)
                    stop()
                }
            }
        )

        if (!micStarted) {
            cleanupResources()
            return false
        }

        setOrb(OrbState.LISTENING)
        connectSocket(apiKey, prefs.getVoiceName())
        startSilenceWatchdog()
        return true
    }

    fun cancelActiveTask() {
        toolDispatcher.cancelActiveTask()
        onTaskActiveChange(false)
    }

    fun stop() {
        if (!ended.compareAndSet(false, true)) return
        setupCompleted.set(false)
        silenceWatchdogJob?.cancel()
        cleanupResources()
        onAudioLevel(0f)
        onTaskActiveChange(false)
        onStateChange(OrbState.STANDBY)
        scope.cancel()
        onSessionEnded()
    }

    private fun connectSocket(apiKey: String, voiceName: String) {
        if (ended.get()) return
        setupCompleted.set(false)
        val systemPrompt = PromptBuilder.build(
            userName = prefs.getUserName(),
            seriousTitle = prefs.getSeriousTitle(),
            language = "auto",
            appAliases = prefs.getAppAliases(),
            focusModeEnabled = prefs.isFocusModeEnabled()
        )
        client.connect(
            apiKey = apiKey,
            voiceName = voiceName,
            systemInstruction = systemPrompt,
            includeTools = true,
            listener = object : GeminiLiveListener {
                override fun onSetupComplete() {
                    if (ended.get()) return
                    setupCompleted.set(true)
                    lastActivityMs.set(System.currentTimeMillis())
                    setOrb(OrbState.LISTENING)
                    if (!sentWakeGreeting) {
                        sentWakeGreeting = true
                        // Send the detected wake phrase once so Jarvis greets immediately if the user paused.
                        client.sendUserTextTurn(wakePhrase)
                    }
                }

                override fun onAudioChunk(pcm24k: ByteArray) {
                    if (ended.get()) return
                    lastActivityMs.set(System.currentTimeMillis())
                    setOrb(OrbState.SPEAKING)
                    pcmPlayer.enqueue(pcm24k)
                }

                override fun onInterrupted() {
                    if (ended.get()) return
                    lastActivityMs.set(System.currentTimeMillis())
                    pcmPlayer.interrupt()
                    pendingVoiceSwitch = null
                    setOrb(OrbState.LISTENING)
                }

                override fun onTurnComplete() {
                    if (ended.get()) return
                    lastActivityMs.set(System.currentTimeMillis())
                    val switchVoice = pendingVoiceSwitch
                    if (switchVoice != null) {
                        pendingVoiceSwitch = null
                        scope.launch {
                            pcmPlayer.awaitDrain(4500)
                            lastActivityMs.set(System.currentTimeMillis())
                            if (!ended.get()) {
                                reconnectWithVoice(switchVoice)
                            }
                        }
                    } else {
                        scope.launch {
                            pcmPlayer.awaitDrain(3000)
                            lastActivityMs.set(System.currentTimeMillis())
                            if (!ended.get() && currentOrbState == OrbState.SPEAKING) {
                                setOrb(OrbState.LISTENING)
                            }
                        }
                    }
                }

                override fun onToolCalls(calls: List<LiveFunctionCall>) {
                    if (ended.get()) return
                    lastActivityMs.set(System.currentTimeMillis())
                    scope.launch {
                        handleToolCalls(calls)
                    }
                }

                override fun onGoAway() {
                    if (!ended.get()) {
                        attemptQuietReconnect("session refreshing")
                    }
                }

                override fun onClosedOrFailed(code: Int?, reason: String, isFailure: Boolean) {
                    if (ended.get()) return
                    if (isFailure && code in listOf(401, 403, 1007, 1008)) {
                        onTransientError(reason)
                        stop()
                        return
                    }
                    if (isFailure && reconnectAttempts < MAX_RECONNECT_RETRIES) {
                        attemptQuietReconnect(reason)
                    } else {
                        if (isFailure) onTransientError(reason)
                        stop()
                    }
                }
            }
        )
    }

    private fun handleToolCalls(calls: List<LiveFunctionCall>) {
        toolRunning = true
        onTaskActiveChange(true)
        setOrb(OrbState.THINKING)

        val responses = ArrayList<Pair<LiveFunctionCall, JsonObject>>(calls.size)
        for (call in calls) {
            if (ended.get()) break
            val result = toolDispatcher.dispatch(call.name, call.args)
            if (call.name == "set_voice" && result.get("ok")?.asBoolean == true) {
                pendingVoiceSwitch = result.get("voice")?.asString
            }
            if (call.name == "task_done") {
                onTaskActiveChange(false)
            }
            responses.add(call to result)
        }

        toolRunning = false
        onTaskActiveChange(false)
        lastActivityMs.set(System.currentTimeMillis())
        if (!ended.get()) {
            client.sendToolResponses(responses)
        }
    }

    private fun attemptQuietReconnect(reason: String) {
        if (ended.get()) return
        if (reconnectAttempts >= MAX_RECONNECT_RETRIES) {
            onTransientError(reason)
            stop()
            return
        }
        reconnectAttempts += 1
        setupCompleted.set(false)
        client.disconnect()
        connectSocket(prefs.getApiKey(), prefs.getVoiceName())
    }

    private fun reconnectWithVoice(newVoice: String) {
        if (ended.get()) return
        setupCompleted.set(false)
        client.disconnect()
        connectSocket(prefs.getApiKey(), newVoice)
    }

    private fun startSilenceWatchdog() {
        silenceWatchdogJob?.cancel()
        silenceWatchdogJob = scope.launch {
            while (!ended.get()) {
                delay(500)
                if (currentOrbState == OrbState.SPEAKING || currentOrbState == OrbState.THINKING || toolRunning) {
                    lastActivityMs.set(System.currentTimeMillis())
                    continue
                }
                val idleMs = System.currentTimeMillis() - lastActivityMs.get()
                if (idleMs >= INACTIVITY_TIMEOUT_MS) {
                    stop()
                    break
                }
            }
        }
    }

    private fun setOrb(state: OrbState) {
        currentOrbState = state
        onStateChange(state)
    }

    private fun cleanupResources() {
        runCatching { micRecorder.stop() }
        runCatching { client.disconnect() }
        runCatching { pcmPlayer.stop() }
        runCatching { router.release() }
    }

    companion object {
        private const val INACTIVITY_TIMEOUT_MS = 10_000L
        private const val MAX_RECONNECT_RETRIES = 2
    }
}

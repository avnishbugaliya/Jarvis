package com.jarvis.assistant.termux

import android.content.Context
import com.jarvis.assistant.data.JarvisPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

data class TermuxUiState(
    val diagnostics: TermuxDiagnostics = TermuxDiagnostics(),
    val currentWorkdir: String = TermuxCommandValidator.TERMUX_HOME,
    val modePreference: TermuxModePreference = TermuxModePreference.AUTO,
    val isRunning: Boolean = false,
    val entries: List<TermuxConsoleEntry> = emptyList(),
    val pendingConfirmation: PendingTermuxConfirmation? = null,
    val statusNotice: String? = null
)

/**
 * Shared stateful coordinator for both Voice tool execution and the Settings Termux Console,
 * preserving active working directory and real stdout/stderr history for follow-ups.
 */
class TermuxSessionManager(
    context: Context,
    private val prefs: JarvisPreferences
) {
    private val appContext = context.applicationContext

    private val _state = MutableStateFlow(
        TermuxUiState(diagnostics = TermuxBridge.diagnose(appContext))
    )
    val state: StateFlow<TermuxUiState> = _state.asStateFlow()

    @Volatile
    var lastResult: TermuxExecResult? = null
        private set

    fun refreshDiagnostics(): TermuxDiagnostics {
        val diag = TermuxBridge.diagnose(appContext)
        _state.update { it.copy(diagnostics = diag) }
        return diag
    }

    fun cycleModePreference() {
        _state.update { current ->
            val next = when (current.modePreference) {
                TermuxModePreference.AUTO -> TermuxModePreference.BACKGROUND
                TermuxModePreference.BACKGROUND -> TermuxModePreference.FOREGROUND
                TermuxModePreference.FOREGROUND -> TermuxModePreference.AUTO
            }
            current.copy(modePreference = next)
        }
    }

    fun clearHistory() {
        _state.update { it.copy(entries = emptyList(), statusNotice = null) }
    }

    fun dismissConfirmation() {
        _state.update { it.copy(pendingConfirmation = null) }
    }

    fun testConnection(): TermuxExecResult {
        _state.update { it.copy(isRunning = true, statusNotice = "testing termux connection...") }
        val res = try {
            val validation = TermuxCommandValidator.validate(
                executable = "pwd",
                arguments = emptyList(),
                requestedWorkdir = _state.value.currentWorkdir,
                currentWorkdir = _state.value.currentWorkdir,
                modePreference = TermuxModePreference.BACKGROUND
            )
            when (validation) {
                is TermuxValidationResult.Invalid -> TermuxExecResult(
                    ok = false,
                    command = "pwd",
                    workdir = _state.value.currentWorkdir,
                    errorMessage = validation.reason,
                    diagnosticStatus = TermuxDiagnosticStatus.ERROR
                )
                is TermuxValidationResult.Valid -> TermuxBridge.execute(appContext, validation.command)
            }
        } finally {
            _state.update { it.copy(isRunning = false) }
        }

        recordEntry("test connection", validationCmd = "pwd", result = res)
        val diag = TermuxBridge.diagnose(appContext)
        val notice = if (res.ok) {
            "connected (${res.stdout.trim().ifEmpty { "ok" }})"
        } else {
            res.diagnosticHint ?: res.errorMessage ?: "connection failed"
        }
        _state.update { it.copy(diagnostics = diag, statusNotice = notice) }
        return res
    }

    /**
     * Used by the Settings Termux Console (supports Hindi, Hinglish, English, and raw Linux CLI).
     */
    fun submitConsoleText(rawInput: String) {
        val cleaned = rawInput.trim()
        if (cleaned.isEmpty()) return

        _state.update { it.copy(isRunning = true, statusNotice = null, pendingConfirmation = null) }
        try {
            val parsed = TermuxNaturalLanguageParser.parseLocal(cleaned)
                ?: TermuxNaturalLanguageParser.translateOnlineIfAvailable(
                    apiKey = prefs.getApiKey(),
                    rawInput = cleaned,
                    currentWorkdir = _state.value.currentWorkdir
                )

            if (parsed == null) {
                _state.update {
                    it.copy(
                        isRunning = false,
                        statusNotice = "could not understand instruction — try phrasing or Linux command"
                    )
                }
                return
            }

            when (val validation = TermuxCommandValidator.validate(
                executable = parsed.executable,
                arguments = parsed.arguments,
                requestedWorkdir = parsed.workdir,
                currentWorkdir = _state.value.currentWorkdir,
                modePreference = _state.value.modePreference,
                foregroundHint = parsed.foregroundHint
            )) {
                is TermuxValidationResult.Invalid -> {
                    _state.update { it.copy(isRunning = false, statusNotice = validation.reason) }
                }
                is TermuxValidationResult.Valid -> {
                    val cmd = validation.command
                    if (cmd.safetyTier == TermuxSafetyTier.REQUIRES_CONFIRMATION) {
                        _state.update {
                            it.copy(
                                isRunning = false,
                                pendingConfirmation = PendingTermuxConfirmation(cleaned, cmd)
                            )
                        }
                        return
                    }
                    executeValidatedSync(cleaned, cmd)
                }
            }
        } catch (t: Throwable) {
            _state.update { it.copy(isRunning = false, statusNotice = t.message ?: "execution error") }
        }
    }

    fun confirmAndExecutePending() {
        val pending = _state.value.pendingConfirmation ?: return
        _state.update { it.copy(pendingConfirmation = null, isRunning = true) }
        executeValidatedSync(pending.inputText, pending.command)
    }

    /**
     * Used by Gemini Live tool dispatcher for structured voice-driven execution.
     */
    fun executeFromVoiceTool(
        executable: String,
        arguments: List<String>,
        requestedWorkdir: String?,
        backgroundPreference: Boolean?,
        userConfirmed: Boolean
    ): TermuxExecResult {
        val mode = when (backgroundPreference) {
            true -> TermuxModePreference.BACKGROUND
            false -> TermuxModePreference.FOREGROUND
            null -> TermuxModePreference.AUTO
        }

        val validation = TermuxCommandValidator.validate(
            executable = executable,
            arguments = arguments,
            requestedWorkdir = requestedWorkdir,
            currentWorkdir = _state.value.currentWorkdir,
            modePreference = mode
        )

        if (validation is TermuxValidationResult.Invalid) {
            return TermuxExecResult(
                ok = false,
                command = executable,
                workdir = _state.value.currentWorkdir,
                errorMessage = validation.reason,
                diagnosticStatus = TermuxDiagnosticStatus.ERROR
            )
        }

        val cmd = (validation as TermuxValidationResult.Valid).command
        if (cmd.safetyTier == TermuxSafetyTier.REQUIRES_CONFIRMATION && !userConfirmed) {
            return TermuxExecResult(
                ok = false,
                command = cmd.displayCommand,
                workdir = cmd.workdir,
                errorMessage = "confirmation_required",
                diagnosticHint = cmd.safetyReason ?: "Ask the user to confirm this exact command before running.",
                diagnosticStatus = TermuxBridge.diagnose(appContext).status
            )
        }

        return executeValidatedSync(cmd.displayCommand, cmd)
    }

    fun changeDirectoryFromVoice(path: String): TermuxExecResult {
        val validation = TermuxCommandValidator.validate(
            executable = "cd",
            arguments = listOf(path),
            requestedWorkdir = null,
            currentWorkdir = _state.value.currentWorkdir
        )
        return when (validation) {
            is TermuxValidationResult.Invalid -> TermuxExecResult(
                ok = false,
                command = "cd $path",
                workdir = _state.value.currentWorkdir,
                errorMessage = validation.reason
            )
            is TermuxValidationResult.Valid -> executeValidatedSync("cd $path", validation.command)
        }
    }

    private fun executeValidatedSync(inputText: String, cmd: ValidatedTermuxCommand): TermuxExecResult {
        _state.update { it.copy(isRunning = true) }
        val result = try {
            val res = TermuxBridge.execute(appContext, cmd)
            if (cmd.isCdOnly && cmd.newWorkdir != null && res.ok) {
                val realPath = res.stdout.trim().takeIf { it.startsWith("/") } ?: cmd.newWorkdir
                _state.update { it.copy(currentWorkdir = realPath) }
            }
            res
        } finally {
            _state.update { it.copy(isRunning = false) }
        }

        recordEntry(inputText, cmd.displayCommand, result)
        _state.update {
            it.copy(
                diagnostics = TermuxBridge.diagnose(appContext),
                statusNotice = if (!result.ok) (result.diagnosticHint ?: result.errorMessage) else null
            )
        }
        return result
    }

    private fun recordEntry(inputText: String, validationCmd: String, result: TermuxExecResult) {
        lastResult = result
        val entry = TermuxConsoleEntry(
            id = UUID.randomUUID().toString(),
            timestampMs = System.currentTimeMillis(),
            inputText = inputText,
            resolvedCommand = validationCmd,
            workdir = result.workdir,
            result = result
        )
        _state.update { current ->
            current.copy(entries = (listOf(entry) + current.entries).take(MAX_HISTORY))
        }
    }

    companion object {
        private const val MAX_HISTORY = 40
    }
}

package com.jarvis.assistant.termux

enum class TermuxDiagnosticStatus(val label: String) {
    READY("ready"),
    NOT_INSTALLED("not installed"),
    SERVICE_UNAVAILABLE("service unavailable"),
    PERMISSION_DENIED("permission denied"),
    EXTERNAL_APPS_DISABLED("external apps disabled"),
    ERROR("error"),
    UNKNOWN("setup")
}

enum class TermuxSafetyTier {
    SAFE,
    REQUIRES_CONFIRMATION,
    BLOCKED
}

enum class TermuxModePreference(val label: String) {
    AUTO("auto"),
    BACKGROUND("bg"),
    FOREGROUND("fg")
}

data class TermuxDiagnostics(
    val isInstalled: Boolean = false,
    val serviceResolved: Boolean = false,
    val permissionGranted: Boolean = false,
    val status: TermuxDiagnosticStatus = TermuxDiagnosticStatus.UNKNOWN,
    val summary: String = "checking termux status",
    val setupCommand: String = DEFAULT_SETUP_COMMAND,
    val lastTestedAtMs: Long = 0L
) {
    companion object {
        const val DEFAULT_SETUP_COMMAND =
            "mkdir -p ~/.termux && grep -qxF 'allow-external-apps=true' ~/.termux/termux.properties 2>/dev/null || echo 'allow-external-apps=true' >> ~/.termux/termux.properties && termux-reload-settings"
    }
}

data class ValidatedTermuxCommand(
    val displayCommand: String,
    val executablePath: String,
    val arguments: List<String>,
    val workdir: String,
    val runInBackground: Boolean,
    val safetyTier: TermuxSafetyTier,
    val safetyReason: String? = null,
    val isCdOnly: Boolean = false,
    val newWorkdir: String? = null,
    val isOpenTermuxOnly: Boolean = false
)

data class TermuxExecResult(
    val ok: Boolean,
    val command: String,
    val workdir: String,
    val stdout: String = "",
    val stderr: String = "",
    val exitCode: Int? = null,
    val errorCode: Int? = null,
    val errorMessage: String? = null,
    val diagnosticStatus: TermuxDiagnosticStatus = TermuxDiagnosticStatus.UNKNOWN,
    val diagnosticHint: String? = null,
    val background: Boolean = true,
    val durationMs: Long = 0L
)

data class TermuxConsoleEntry(
    val id: String,
    val timestampMs: Long,
    val inputText: String,
    val resolvedCommand: String,
    val workdir: String,
    val result: TermuxExecResult
)

data class PendingTermuxConfirmation(
    val inputText: String,
    val command: ValidatedTermuxCommand
)

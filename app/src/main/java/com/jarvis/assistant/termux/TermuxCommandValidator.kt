package com.jarvis.assistant.termux

import java.util.ArrayDeque

sealed class TermuxValidationResult {
    data class Valid(val command: ValidatedTermuxCommand) : TermuxValidationResult()
    data class Invalid(val reason: String) : TermuxValidationResult()
}

object TermuxCommandValidator {

    const val TERMUX_HOME = "/data/data/com.termux/files/home"
    const val TERMUX_BIN = "/data/data/com.termux/files/usr/bin"
    const val TERMUX_FILES_ROOT = "/data/data/com.termux/files"

    private val INTERACTIVE_BINARIES = setOf("top", "htop", "nano", "vim", "vi", "less", "man")
    private val REPL_IF_NO_ARGS = setOf("python", "python3", "node", "sh", "bash")
    private val DESTRUCTIVE_BINARIES = setOf("rm", "rmdir", "mv", "chmod", "chown", "kill", "pkill", "killall", "dd", "truncate", "sh", "bash")

    private val KNOWN_BINARIES = setOf(
        "ls", "pwd", "mkdir", "rmdir", "touch", "cp", "mv", "rm", "chmod", "chown",
        "cat", "head", "tail", "grep", "find", "df", "free", "ps", "top", "htop",
        "uname", "whoami", "id", "echo", "date", "du", "stat", "which", "env", "printenv",
        "wc", "sort", "uniq", "tar", "unzip", "zip", "ip", "ping", "clear",
        "pkg", "apt", "pip", "pip3", "python", "python3", "node", "npm", "git",
        "curl", "wget", "nano", "vim", "vi", "less", "man", "sh", "bash", "sleep",
        "termux-info", "termux-battery-status", "termux-clipboard-get",
        "termux-clipboard-set", "termux-reload-settings", "termux-open-url"
    )

    private val SHELL_META_REGEX = Regex("""(;|&&|\|\||\||`|\$\(|>>|>|<|\n|\r)""")
    private val SIMPLE_NAME_REGEX = Regex("""^[a-zA-Z0-9._-]+$""")

    fun validate(
        executable: String,
        arguments: List<String>,
        requestedWorkdir: String?,
        currentWorkdir: String,
        modePreference: TermuxModePreference = TermuxModePreference.AUTO,
        foregroundHint: Boolean = false
    ): TermuxValidationResult {
        val cleanExec = executable.trim()
        if (cleanExec.isEmpty()) {
            return TermuxValidationResult.Invalid("Empty command.")
        }
        if (containsUnsafeChars(cleanExec) || arguments.any { containsUnsafeChars(it) }) {
            return TermuxValidationResult.Invalid(
                "Shell chaining or injection characters (;, &&, |, >, \$(...), backticks) are not allowed. Use structured commands."
            )
        }

        val resolvedWorkdir = resolveWorkdir(requestedWorkdir, currentWorkdir)
            ?: return TermuxValidationResult.Invalid("Working directory must stay inside Termux home or shared storage.")

        if (cleanExec == "open_termux") {
            return TermuxValidationResult.Valid(
                ValidatedTermuxCommand(
                    displayCommand = "open termux",
                    executablePath = TERMUX_BIN,
                    arguments = emptyList(),
                    workdir = resolvedWorkdir,
                    runInBackground = false,
                    safetyTier = TermuxSafetyTier.SAFE,
                    isOpenTermuxOnly = true
                )
            )
        }

        if (cleanExec == "cd") {
            val target = arguments.firstOrNull()?.takeIf { it.isNotBlank() } ?: TERMUX_HOME
            val nextDir = resolveWorkdir(target, resolvedWorkdir)
                ?: return TermuxValidationResult.Invalid("Target directory is outside allowed Termux or storage paths.")
            return TermuxValidationResult.Valid(
                ValidatedTermuxCommand(
                    displayCommand = "cd $nextDir",
                    executablePath = "$TERMUX_BIN/pwd",
                    arguments = emptyList(),
                    workdir = nextDir,
                    runInBackground = true,
                    safetyTier = TermuxSafetyTier.SAFE,
                    isCdOnly = true,
                    newWorkdir = nextDir
                )
            )
        }

        val resolvedPath = resolveExecutablePath(cleanExec)
            ?: return TermuxValidationResult.Invalid("Unsupported or unsafe executable path: $cleanExec")

        val expandedArgs = arguments.map { expandHomeArg(it) }
        val binName = resolvedPath.substringAfterLast('/').lowercase()

        val safety = classifySafety(binName, expandedArgs)
        if (safety.first == TermuxSafetyTier.BLOCKED) {
            return TermuxValidationResult.Invalid(safety.second ?: "Blocked dangerous command.")
        }

        val runBg = when (modePreference) {
            TermuxModePreference.BACKGROUND -> true
            TermuxModePreference.FOREGROUND -> false
            TermuxModePreference.AUTO -> {
                if (foregroundHint || binName in INTERACTIVE_BINARIES || (binName in REPL_IF_NO_ARGS && expandedArgs.isEmpty())) {
                    false
                } else {
                    true
                }
            }
        }

        val display = buildString {
            append(binName)
            for (arg in expandedArgs) {
                append(' ')
                append(if (arg.contains(' ')) "\"$arg\"" else arg)
            }
        }

        return TermuxValidationResult.Valid(
            ValidatedTermuxCommand(
                displayCommand = display,
                executablePath = resolvedPath,
                arguments = expandedArgs,
                workdir = resolvedWorkdir,
                runInBackground = runBg,
                safetyTier = safety.first,
                safetyReason = safety.second
            )
        )
    }

    fun resolveWorkdir(requested: String?, currentWorkdir: String): String? {
        val base = currentWorkdir.trim().ifEmpty { TERMUX_HOME }
        val raw = requested?.trim().orEmpty()
        if (raw.isEmpty()) return normalizeAllowedPath(base)
        if (containsUnsafeChars(raw)) return null

        val unnormalized = when {
            raw == "~" || raw == "\$HOME" -> TERMUX_HOME
            raw.startsWith("~/") -> "$TERMUX_HOME/${raw.removePrefix("~/")}"
            raw.startsWith("\$HOME/") -> "$TERMUX_HOME/${raw.removePrefix("\$HOME/")}"
            raw.startsWith("/") -> raw
            else -> "${base.trimEnd('/')}/$raw"
        }
        return normalizeAllowedPath(unnormalized)
    }

    private fun normalizeAllowedPath(path: String): String? {
        val stack = ArrayDeque<String>()
        for (part in path.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (stack.isNotEmpty()) stack.removeLast()
                else -> stack.addLast(part)
            }
        }
        val normalized = "/" + stack.joinToString("/")
        val allowed = normalized == TERMUX_FILES_ROOT ||
            normalized.startsWith("$TERMUX_FILES_ROOT/") ||
            normalized == "/sdcard" ||
            normalized.startsWith("/sdcard/") ||
            normalized == "/storage/emulated/0" ||
            normalized.startsWith("/storage/emulated/0/")
        return if (allowed) normalized else null
    }

    private fun resolveExecutablePath(exec: String): String? {
        if (exec.contains("..")) return null
        if (exec.startsWith("/")) {
            val validRoot = exec.startsWith("$TERMUX_FILES_ROOT/") || exec.startsWith("/system/bin/")
            return if (validRoot) exec else null
        }
        val lower = exec.lowercase()
        if (lower in KNOWN_BINARIES) {
            return "$TERMUX_BIN/$lower"
        }
        return if (SIMPLE_NAME_REGEX.matches(exec)) {
            "$TERMUX_BIN/$exec"
        } else {
            null
        }
    }

    private fun expandHomeArg(arg: String): String = when {
        arg == "~" || arg == "\$HOME" -> TERMUX_HOME
        arg.startsWith("~/") -> "$TERMUX_HOME/${arg.removePrefix("~/")}"
        arg.startsWith("\$HOME/") -> "$TERMUX_HOME/${arg.removePrefix("\$HOME/")}"
        else -> arg
    }

    private fun containsUnsafeChars(text: String): Boolean {
        if (text.indexOf('\u0000') >= 0) return true
        return SHELL_META_REGEX.containsMatchIn(text)
    }

    private fun classifySafety(binName: String, args: List<String>): Pair<TermuxSafetyTier, String?> {
        val lowerArgs = args.map { it.lowercase() }

        // Hard-block catastrophic system wipe patterns
        if (binName == "mkfs" || binName.startsWith("mkfs.")) {
            return TermuxSafetyTier.BLOCKED to "Filesystem formatting commands are blocked."
        }
        if (binName == "rm" && lowerArgs.any { it == "/" || it == "/*" || it == "/data" || it == TERMUX_FILES_ROOT }) {
            return TermuxSafetyTier.BLOCKED to "Deleting root or entire Termux installation directory is blocked."
        }
        if (binName == "dd" && lowerArgs.any { it.contains("/dev/block") }) {
            return TermuxSafetyTier.BLOCKED to "Raw block device writes are blocked."
        }

        // Sensitive / destructive actions requiring explicit approval
        if (binName in DESTRUCTIVE_BINARIES) {
            return TermuxSafetyTier.REQUIRES_CONFIRMATION to "Modifies, deletes, or executes sensitive system/file operations ($binName)."
        }
        if ((binName == "pkg" || binName == "apt" || binName == "pip" || binName == "pip3" || binName == "npm") &&
            lowerArgs.any { it in setOf("uninstall", "remove", "purge", "autoremove") }
        ) {
            return TermuxSafetyTier.REQUIRES_CONFIRMATION to "Removes installed packages."
        }
        if (binName == "cp" && lowerArgs.any { it == "-f" || it == "--force" }) {
            return TermuxSafetyTier.REQUIRES_CONFIRMATION to "Forced file overwrite requested."
        }
        if (lowerArgs.any {
                it.contains("termux.properties") ||
                    it.endsWith(".bashrc") ||
                    it.endsWith(".zshrc") ||
                    it.endsWith(".profile")
            } && binName !in setOf("cat", "head", "tail", "ls", "grep")
        ) {
            return TermuxSafetyTier.REQUIRES_CONFIRMATION to "Modifies shell or Termux configuration file."
        }

        return TermuxSafetyTier.SAFE to null
    }

    fun tokenizeCli(raw: String): List<String>? {
        val tokens = ArrayList<String>()
        val current = StringBuilder()
        var inSingle = false
        var inDouble = false
        var escaping = false

        for (ch in raw.trim()) {
            when {
                escaping -> {
                    current.append(ch)
                    escaping = false
                }
                ch == '\\' && !inSingle -> escaping = true
                ch == '\'' && !inDouble -> inSingle = !inSingle
                ch == '"' && !inSingle -> inDouble = !inDouble
                ch.isWhitespace() && !inSingle && !inDouble -> {
                    if (current.isNotEmpty()) {
                        tokens.add(current.toString())
                        current.setLength(0)
                    }
                }
                else -> current.append(ch)
            }
        }
        if (inSingle || inDouble || escaping) return null
        if (current.isNotEmpty()) tokens.add(current.toString())
        return tokens
    }
}

package com.jarvis.assistant.tools

import android.content.Context
import com.google.gson.JsonObject
import com.jarvis.assistant.data.JarvisConstants
import com.jarvis.assistant.data.JarvisPreferences
import com.jarvis.assistant.service.JarvisAccessibilityService
import com.jarvis.assistant.termux.TermuxBridge
import com.jarvis.assistant.termux.TermuxExecResult
import com.jarvis.assistant.termux.TermuxSessionManager
import java.util.ArrayDeque
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

data class ToolLogEntry(
    val timestampMs: Long,
    val tool: String,
    val ok: Boolean
)

class ToolDispatcher(
    context: Context,
    private val prefs: JarvisPreferences,
    private val onVoiceUpdated: (String) -> Unit,
    onFocusBlocked: (FocusBlockCategory) -> Unit = {},
    private val termuxManager: TermuxSessionManager = TermuxSessionManager(context.applicationContext, prefs)
) {
    private val appContext = context.applicationContext
    private val directTools = DirectTools(appContext, prefs, onFocusBlocked)
    private val cancelled = AtomicBoolean(false)
    private val actionLog = ArrayDeque<ToolLogEntry>(MAX_LOG_ENTRIES)

    private var taskStepCount = 0
    private var lastCallSignature = ""
    private var repeatCount = 0

    fun resetForSession() {
        cancelled.set(false)
        taskStepCount = 0
        lastCallSignature = ""
        repeatCount = 0
    }

    fun cancelActiveTask() {
        cancelled.set(true)
    }

    fun getRecentLogs(): List<ToolLogEntry> = synchronized(actionLog) { actionLog.toList() }

    fun dispatch(name: String, args: JsonObject): JsonObject {
        if (cancelled.get()) {
            return err("cancelled", "Task cancelled by user.")
        }

        if (name != "task_done") {
            taskStepCount += 1
            if (taskStepCount > STEP_BUDGET) {
                recordLog(name, false)
                return err("step_limit", "Reached the 25-step task limit; tell the user where you got to.")
            }

            val sig = buildCallSignature(name, args)
            if (sig == lastCallSignature) {
                repeatCount += 1
                if (repeatCount >= MAX_REPEATS) {
                    recordLog(name, false)
                    return err("stuck", "Same action repeated 3 times without progress; try a different path or stop.")
                }
            } else {
                lastCallSignature = sig
                repeatCount = 1
            }
        }

        val future = CompletableFuture<JsonObject>()
        val worker = Thread({
            val res = runCatching { executeInternal(name, args) }
                .getOrElse { t -> err("tool_error", t.message ?: "Execution failed.") }
            future.complete(res)
        }, "JarvisTool-$name")
        worker.start()

        val timeoutLimit = if (name.startsWith("run_termux") || name == "change_termux_directory") {
            TERMUX_TOOL_TIMEOUT_MS
        } else {
            TOOL_TIMEOUT_MS
        }
        val result = try {
            future.get(timeoutLimit, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            err("timeout", "Tool timed out after ${timeoutLimit / 1000} seconds.")
        } catch (t: Throwable) {
            err("tool_error", t.message ?: "Tool interrupted.")
        }

        if (cancelled.get() && name != "task_done") {
            recordLog(name, false)
            return err("cancelled", "Task cancelled by user.")
        }

        val ok = result.get("ok")?.asBoolean == true
        recordLog(name, ok)
        return result
    }

    private fun executeInternal(name: String, args: JsonObject): JsonObject {
        return when (name) {
            "open_app" -> directTools.openApp(args.str("app_name"))
            "open_url" -> directTools.openUrl(args.str("url"))
            "media_control" -> directTools.mediaControl(args.str("action"))
            "set_volume" -> directTools.setVolume(args.intOrNull("percent"), args.strOrNull("direction"))
            "set_flashlight" -> directTools.setFlashlight(args.bool("on", true))
            "set_alarm" -> directTools.setAlarm(args.int("hour", 7), args.int("minute", 0), args.strOrNull("label"))
            "set_timer" -> directTools.setTimer(args.int("seconds", 60), args.strOrNull("label"))
            "call_contact" -> directTools.callContact(args.str("name"), args.bool("user_confirmed", false))
            "set_app_alias" -> directTools.setAppAlias(args.str("alias"), args.str("target_app"))
            "remove_app_alias" -> directTools.removeAppAlias(args.str("alias"))
            "set_focus_mode" -> directTools.setFocusMode(args.bool("enabled", true))
            "set_user_name" -> handleSetUserName(args.str("name"), args.strOrNull("serious_title"))
            "set_voice" -> handleSetVoice(args.str("name"))
            "run_termux_command" -> handleRunTermux(args)
            "change_termux_directory" -> termuxResultToJson(
                termuxManager.changeDirectoryFromVoice(args.str("path")),
                maxOutputChars = 1500
            )
            "open_termux" -> {
                val installed = TermuxBridge.isTermuxInstalled(appContext)
                val opened = installed && TermuxBridge.openTermuxApp(appContext)
                JsonObject().apply {
                    addProperty("ok", opened)
                    if (!installed) {
                        addProperty("error", "not_installed")
                        addProperty("hint", "Termux (com.termux) is not installed on this device.")
                    } else if (!opened) {
                        addProperty("error", "launch_failed")
                        addProperty("hint", "Could not launch Termux.")
                    } else {
                        addProperty("app", "Termux")
                    }
                }
            }
            "get_termux_last_output" -> {
                val last = termuxManager.lastResult
                if (last == null) {
                    err("no_output", "No Termux command has been executed yet in this session.")
                } else {
                    termuxResultToJson(last, maxOutputChars = 6000)
                }
            }
            "diagnose_termux" -> {
                val diag = termuxManager.refreshDiagnostics()
                JsonObject().apply {
                    addProperty("ok", diag.isInstalled && diag.serviceResolved && diag.permissionGranted)
                    addProperty("installed", diag.isInstalled)
                    addProperty("service_resolved", diag.serviceResolved)
                    addProperty("permission_granted", diag.permissionGranted)
                    addProperty("status", diag.status.name)
                    addProperty("summary", diag.summary)
                    addProperty("setup_property", "allow-external-apps=true in ~/.termux/termux.properties")
                }
            }
            "task_done" -> {
                taskStepCount = 0
                lastCallSignature = ""
                repeatCount = 0
                JsonObject().apply {
                    addProperty("ok", true)
                    addProperty("summary", args.str("summary"))
                }
            }
            "inspect_screen", "tap", "type_text", "scroll", "press_key", "wait" -> {
                val service = JarvisAccessibilityService.instance
                    ?: return err("accessibility_off", "Phone control is off; ask the user to enable Jarvis accessibility in Settings.")
                val snap = when (name) {
                    "inspect_screen" -> service.inspectScreen()
                    "tap" -> service.tapElement(
                        number = args.int("number", -1),
                        label = args.str("label"),
                        mode = args.strOrNull("mode") ?: "click",
                        userConfirmed = args.bool("user_confirmed", false)
                    )
                    "type_text" -> service.typeText(
                        number = args.int("number", -1),
                        label = args.str("label"),
                        text = args.str("text"),
                        submit = args.bool("submit", false),
                        clearFirst = args.bool("clear_first", false)
                    )
                    "scroll" -> service.scrollScreen(
                        direction = args.strOrNull("direction") ?: "down",
                        amount = args.int("amount", 1)
                    )
                    "press_key" -> service.pressNavKey(args.str("key"))
                    "wait" -> service.waitAndInspect(args.long("ms", 1000L))
                    else -> return err("unknown_tool", "Unknown screen tool.")
                }
                snapshotToJson(snap)
            }
            else -> err("unknown_tool", "Unknown tool: $name")
        }
    }

    private fun handleSetVoice(name: String): JsonObject {
        val option = JarvisConstants.isValidVoice(name)
            ?: return err("invalid_voice", "Choose one of: ${JarvisConstants.AVAILABLE_VOICES.joinToString { it.name }}")
        prefs.setVoiceName(option.name)
        onVoiceUpdated(option.name)
        return JsonObject().apply {
            addProperty("ok", true)
            addProperty("voice", option.name)
        }
    }

    private fun handleSetUserName(name: String, seriousTitle: String?): JsonObject {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) {
            return err("invalid_name", "Please ask the user for a non-empty name.")
        }
        prefs.setUserName(cleanName)
        seriousTitle?.trim()?.let { prefs.setSeriousTitle(it) }
        return JsonObject().apply {
            addProperty("ok", true)
            addProperty("name", cleanName)
            val savedTitle = prefs.getSeriousTitle()
            if (savedTitle.isNotEmpty()) {
                addProperty("serious_title", savedTitle)
            }
        }
    }

    private fun snapshotToJson(snap: ScreenSnapshot): JsonObject = JsonObject().apply {
        addProperty("ok", snap.ok)
        addProperty("screen_changed", snap.screenChanged)
        addProperty("app", snap.app)
        addProperty("package", snap.packageName)
        addProperty("title", snap.title)
        addProperty("keyboard_open", snap.keyboardOpen)
        addProperty("loading", snap.loading)
        addProperty("elements", snap.elementsText)
        snap.error?.let { addProperty("error", it) }
        snap.hint?.let { addProperty("hint", it) }
    }

    private fun buildCallSignature(name: String, args: JsonObject): String {
        val sanitized = if (name == "type_text") {
            "${args.int("number", -1)}:${args.str("label")}"
        } else {
            args.toString()
        }
        return "$name|$sanitized"
    }

    private fun recordLog(tool: String, ok: Boolean) {
        synchronized(actionLog) {
            if (actionLog.size >= MAX_LOG_ENTRIES) {
                actionLog.removeFirst()
            }
            actionLog.addLast(ToolLogEntry(System.currentTimeMillis(), tool, ok))
        }
    }

    private fun err(code: String, hint: String) = JsonObject().apply {
        addProperty("ok", false)
        addProperty("error", code)
        addProperty("hint", hint)
    }

    private fun handleRunTermux(args: JsonObject): JsonObject {
        val executable = args.str("executable")
        val arguments = args.strList("arguments")
        val workdir = args.strOrNull("workdir")
        val bgPref = args.boolOrNull("background")
        val confirmed = args.bool("user_confirmed", false)

        val result = termuxManager.executeFromVoiceTool(
            executable = executable,
            arguments = arguments,
            requestedWorkdir = workdir,
            backgroundPreference = bgPref,
            userConfirmed = confirmed
        )
        return termuxResultToJson(result, maxOutputChars = 2500)
    }

    private fun termuxResultToJson(res: TermuxExecResult, maxOutputChars: Int): JsonObject = JsonObject().apply {
        addProperty("ok", res.ok)
        addProperty("command", res.command)
        addProperty("workdir", res.workdir)
        addProperty("background", res.background)
        res.exitCode?.let { addProperty("exit_code", it) }
        res.errorCode?.let { addProperty("error_code", it) }
        addProperty("diagnostic_status", res.diagnosticStatus.name)
        if (res.stdout.isNotEmpty()) {
            val trimmedOut = res.stdout.take(maxOutputChars)
            addProperty("stdout", trimmedOut)
            if (res.stdout.length > maxOutputChars) {
                addProperty("stdout_truncated", true)
            }
        } else {
            addProperty("stdout", "")
        }
        if (res.stderr.isNotEmpty()) {
            addProperty("stderr", res.stderr.take(maxOutputChars))
        }
        res.errorMessage?.let {
            addProperty("error", it)
            if (it == "confirmation_required") {
                addProperty("requires_confirmation", true)
            }
        }
        res.diagnosticHint?.let { addProperty("hint", it) }
    }

    private fun JsonObject.str(key: String): String =
        runCatching { get(key)?.asString }.getOrNull().orEmpty()

    private fun JsonObject.strOrNull(key: String): String? =
        runCatching { if (has(key) && !get(key).isJsonNull) get(key).asString else null }.getOrNull()

    private fun JsonObject.strList(key: String): List<String> {
        val arr = runCatching { if (has(key) && get(key).isJsonArray) getAsJsonArray(key) else null }.getOrNull()
            ?: return emptyList()
        return arr.mapNotNull { el -> runCatching { el.asString }.getOrNull() }
    }

    private fun JsonObject.int(key: String, default: Int): Int =
        runCatching { if (has(key) && !get(key).isJsonNull) get(key).asInt else default }.getOrDefault(default)

    private fun JsonObject.intOrNull(key: String): Int? =
        runCatching { if (has(key) && !get(key).isJsonNull) get(key).asInt else null }.getOrNull()

    private fun JsonObject.long(key: String, default: Long): Long =
        runCatching { if (has(key) && !get(key).isJsonNull) get(key).asLong else default }.getOrDefault(default)

    private fun JsonObject.bool(key: String, default: Boolean): Boolean =
        runCatching { if (has(key) && !get(key).isJsonNull) get(key).asBoolean else default }.getOrDefault(default)

    private fun JsonObject.boolOrNull(key: String): Boolean? =
        runCatching { if (has(key) && !get(key).isJsonNull) get(key).asBoolean else null }.getOrNull()

    companion object {
        private const val STEP_BUDGET = 25
        private const val MAX_REPEATS = 3
        private const val TOOL_TIMEOUT_MS = 5000L
        private const val TERMUX_TOOL_TIMEOUT_MS = 20_000L
        private const val MAX_LOG_ENTRIES = 50
    }
}

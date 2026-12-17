package com.jarvis.assistant.termux

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/**
 * Official com.termux.RUN_COMMAND Intent bridge handling installation detection,
 * runtime permission checks, foreground/background dispatch, PendingIntent result
 * correlation, and diagnostic error classification.
 */
object TermuxBridge {

    const val TERMUX_PACKAGE = "com.termux"
    const val RUN_COMMAND_SERVICE = "com.termux.app.RunCommandService"
    const val ACTION_RUN_COMMAND = "com.termux.RUN_COMMAND"
    const val PERMISSION_RUN_COMMAND = "com.termux.permission.RUN_COMMAND"

    const val EXTRA_COMMAND_PATH = "com.termux.RUN_COMMAND_PATH"
    const val EXTRA_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
    const val EXTRA_WORKDIR = "com.termux.RUN_COMMAND_WORKDIR"
    const val EXTRA_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"
    const val EXTRA_SESSION_ACTION = "com.termux.RUN_COMMAND_SESSION_ACTION"
    const val EXTRA_PENDING_INTENT = "com.termux.RUN_COMMAND_PENDING_INTENT"

    const val BUNDLE_KEY_RESULT = "result"
    const val BUNDLE_KEY_PLUGIN_FALLBACK = "com.termux.intent.extra.PLUGIN_RESULT_BUNDLE"
    const val BUNDLE_EXTRA_STDOUT = "stdout"
    const val BUNDLE_EXTRA_STDERR = "stderr"
    const val BUNDLE_EXTRA_EXIT_CODE = "exitCode"
    const val BUNDLE_EXTRA_ERR = "err"
    const val BUNDLE_EXTRA_ERRMSG = "errmsg"

    const val EXTRA_REQUEST_ID = "jarvis_termux_request_id"
    private const val ACTION_CALLBACK = "com.jarvis.assistant.TERMUX_RESULT"

    private data class RawCallbackPayload(
        val stdout: String,
        val stderr: String,
        val exitCode: Int?,
        val errCode: Int?,
        val errMsg: String?
    )

    private val pendingFutures = ConcurrentHashMap<String, CompletableFuture<RawCallbackPayload>>()
    private val requestCodeSeq = AtomicInteger(4100)

    @Volatile
    private var lastConfirmedStatus: TermuxDiagnosticStatus? = null

    fun deliverRawResult(
        requestId: String,
        stdout: String,
        stderr: String,
        exitCode: Int?,
        errCode: Int?,
        errMsg: String?
    ) {
        pendingFutures.remove(requestId)?.complete(
            RawCallbackPayload(
                stdout = stdout,
                stderr = stderr,
                exitCode = exitCode,
                errCode = errCode,
                errMsg = errMsg
            )
        )
    }

    fun isTermuxInstalled(context: Context): Boolean {
        val pm = context.packageManager
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(TERMUX_PACKAGE, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(TERMUX_PACKAGE, 0)
            }
            true
        }.getOrDefault(false)
    }

    fun isRunCommandServiceResolved(context: Context): Boolean {
        val pm = context.packageManager
        val intent = Intent(ACTION_RUN_COMMAND).apply {
            setClassName(TERMUX_PACKAGE, RUN_COMMAND_SERVICE)
        }
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.resolveService(intent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.resolveService(intent, 0)
        }
        return resolved != null
    }

    fun hasRunCommandPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, PERMISSION_RUN_COMMAND) ==
            PackageManager.PERMISSION_GRANTED

    fun diagnose(context: Context): TermuxDiagnostics {
        val installed = isTermuxInstalled(context)
        val serviceOk = installed && isRunCommandServiceResolved(context)
        val permGranted = hasRunCommandPermission(context)

        val status = when {
            !installed -> TermuxDiagnosticStatus.NOT_INSTALLED
            !serviceOk -> TermuxDiagnosticStatus.SERVICE_UNAVAILABLE
            !permGranted -> TermuxDiagnosticStatus.PERMISSION_DENIED
            lastConfirmedStatus != null -> lastConfirmedStatus!!
            else -> TermuxDiagnosticStatus.UNKNOWN
        }

        val summary = when (status) {
            TermuxDiagnosticStatus.NOT_INSTALLED -> "termux is not installed (install from f-droid or github)"
            TermuxDiagnosticStatus.SERVICE_UNAVAILABLE -> "termux RunCommandService not found — open termux once"
            TermuxDiagnosticStatus.PERMISSION_DENIED -> "grant com.termux.permission.RUN_COMMAND permission"
            TermuxDiagnosticStatus.EXTERNAL_APPS_DISABLED -> "set allow-external-apps=true in ~/.termux/termux.properties"
            TermuxDiagnosticStatus.READY -> "connected and verified"
            TermuxDiagnosticStatus.ERROR -> "last check returned an error — run test"
            TermuxDiagnosticStatus.UNKNOWN -> "permission granted — tap test to verify allow-external-apps=true"
        }

        return TermuxDiagnostics(
            isInstalled = installed,
            serviceResolved = serviceOk,
            permissionGranted = permGranted,
            status = status,
            summary = summary,
            lastTestedAtMs = System.currentTimeMillis()
        )
    }

    fun openTermuxApp(context: Context): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(TERMUX_PACKAGE)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        } ?: return false
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun execute(
        context: Context,
        cmd: ValidatedTermuxCommand,
        timeoutMs: Long = 16_000L
    ): TermuxExecResult {
        val appContext = context.applicationContext
        val startMs = System.currentTimeMillis()

        if (cmd.isOpenTermuxOnly) {
            if (!isTermuxInstalled(appContext)) {
                return failResult(
                    cmd = cmd,
                    status = TermuxDiagnosticStatus.NOT_INSTALLED,
                    errorMsg = "Termux is not installed on this device.",
                    hint = "Install Termux from F-Droid or GitHub Releases.",
                    durationMs = System.currentTimeMillis() - startMs
                )
            }
            val opened = openTermuxApp(appContext)
            return if (opened) {
                TermuxExecResult(
                    ok = true,
                    command = cmd.displayCommand,
                    workdir = cmd.workdir,
                    stdout = "Opened Termux app.",
                    exitCode = 0,
                    diagnosticStatus = lastConfirmedStatus ?: TermuxDiagnosticStatus.UNKNOWN,
                    background = false,
                    durationMs = System.currentTimeMillis() - startMs
                )
            } else {
                failResult(
                    cmd = cmd,
                    status = TermuxDiagnosticStatus.ERROR,
                    errorMsg = "Could not launch Termux activity.",
                    hint = null,
                    durationMs = System.currentTimeMillis() - startMs
                )
            }
        }

        if (!isTermuxInstalled(appContext)) {
            lastConfirmedStatus = TermuxDiagnosticStatus.NOT_INSTALLED
            return failResult(
                cmd = cmd,
                status = TermuxDiagnosticStatus.NOT_INSTALLED,
                errorMsg = "Termux (com.termux) is not installed.",
                hint = "Install Termux from F-Droid or GitHub, then open it once to initialize.",
                durationMs = System.currentTimeMillis() - startMs
            )
        }
        if (!isRunCommandServiceResolved(appContext)) {
            lastConfirmedStatus = TermuxDiagnosticStatus.SERVICE_UNAVAILABLE
            return failResult(
                cmd = cmd,
                status = TermuxDiagnosticStatus.SERVICE_UNAVAILABLE,
                errorMsg = "Termux RunCommandService is unavailable.",
                hint = "Open Termux once so its environment initializes.",
                durationMs = System.currentTimeMillis() - startMs
            )
        }
        if (!hasRunCommandPermission(appContext)) {
            lastConfirmedStatus = TermuxDiagnosticStatus.PERMISSION_DENIED
            return failResult(
                cmd = cmd,
                status = TermuxDiagnosticStatus.PERMISSION_DENIED,
                errorMsg = "Missing com.termux.permission.RUN_COMMAND permission.",
                hint = "Grant the Termux Run Command permission in Settings -> Termux or Android App Settings.",
                durationMs = System.currentTimeMillis() - startMs
            )
        }

        val requestId = UUID.randomUUID().toString()
        val future = CompletableFuture<RawCallbackPayload>()
        pendingFutures[requestId] = future

        val callbackIntent = Intent(appContext, TermuxResultReceiver::class.java).apply {
            action = ACTION_CALLBACK
            putExtra(EXTRA_REQUEST_ID, requestId)
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val pendingIntent = PendingIntent.getBroadcast(
            appContext,
            requestCodeSeq.incrementAndGet(),
            callbackIntent,
            piFlags
        )

        val runIntent = Intent().apply {
            component = ComponentName(TERMUX_PACKAGE, RUN_COMMAND_SERVICE)
            action = ACTION_RUN_COMMAND
            putExtra(EXTRA_COMMAND_PATH, cmd.executablePath)
            if (cmd.arguments.isNotEmpty()) {
                putExtra(EXTRA_ARGUMENTS, cmd.arguments.toTypedArray())
            }
            putExtra(EXTRA_WORKDIR, cmd.workdir)
            putExtra(EXTRA_BACKGROUND, cmd.runInBackground)
            if (!cmd.runInBackground) {
                putExtra(EXTRA_SESSION_ACTION, "0")
            }
            putExtra(EXTRA_PENDING_INTENT, pendingIntent)
        }

        try {
            ContextCompat.startForegroundService(appContext, runIntent)
        } catch (se: SecurityException) {
            pendingFutures.remove(requestId)
            lastConfirmedStatus = TermuxDiagnosticStatus.PERMISSION_DENIED
            return failResult(
                cmd = cmd,
                status = TermuxDiagnosticStatus.PERMISSION_DENIED,
                errorMsg = se.message ?: "SecurityException starting Termux RunCommandService.",
                hint = "Grant com.termux.permission.RUN_COMMAND permission.",
                durationMs = System.currentTimeMillis() - startMs
            )
        } catch (t: Throwable) {
            pendingFutures.remove(requestId)
            lastConfirmedStatus = TermuxDiagnosticStatus.ERROR
            return failResult(
                cmd = cmd,
                status = TermuxDiagnosticStatus.ERROR,
                errorMsg = t.message ?: "Failed to start Termux RunCommandService.",
                hint = "Open Termux once and retry.",
                durationMs = System.currentTimeMillis() - startMs
            )
        }

        // For foreground terminal sessions, wait briefly for immediate configuration errors;
        // interactive tools stay open in Termux without timing out Jarvis.
        val effectiveTimeout = if (cmd.runInBackground) timeoutMs else 1400L

        return try {
            val payload = future.get(effectiveTimeout, TimeUnit.MILLISECONDS)
            val elapsed = System.currentTimeMillis() - startMs
            interpretPayload(cmd, payload, elapsed)
        } catch (_: TimeoutException) {
            pendingFutures.remove(requestId)
            val elapsed = System.currentTimeMillis() - startMs
            if (!cmd.runInBackground) {
                lastConfirmedStatus = TermuxDiagnosticStatus.READY
                TermuxExecResult(
                    ok = true,
                    command = cmd.displayCommand,
                    workdir = cmd.workdir,
                    stdout = "Started in Termux foreground session.",
                    exitCode = 0,
                    diagnosticStatus = TermuxDiagnosticStatus.READY,
                    background = false,
                    durationMs = elapsed
                )
            } else {
                lastConfirmedStatus = TermuxDiagnosticStatus.EXTERNAL_APPS_DISABLED
                failResult(
                    cmd = cmd,
                    status = TermuxDiagnosticStatus.EXTERNAL_APPS_DISABLED,
                    errorMsg = "Timed out waiting for Termux output.",
                    hint = "Ensure allow-external-apps=true is saved in ~/.termux/termux.properties and run termux-reload-settings.",
                    durationMs = elapsed
                )
            }
        } catch (t: Throwable) {
            pendingFutures.remove(requestId)
            failResult(
                cmd = cmd,
                status = TermuxDiagnosticStatus.ERROR,
                errorMsg = t.message ?: "Execution interrupted.",
                hint = null,
                durationMs = System.currentTimeMillis() - startMs
            )
        }
    }

    private fun interpretPayload(
        cmd: ValidatedTermuxCommand,
        payload: RawCallbackPayload,
        elapsedMs: Long
    ): TermuxExecResult {
        val errText = listOfNotNull(payload.errMsg, payload.stderr).joinToString(" ").lowercase()
        val isExternalAppsError = errText.contains("allow-external-apps") ||
            errText.contains("external apps") ||
            errText.contains("not allowed to run")

        if (isExternalAppsError) {
            lastConfirmedStatus = TermuxDiagnosticStatus.EXTERNAL_APPS_DISABLED
            return TermuxExecResult(
                ok = false,
                command = cmd.displayCommand,
                workdir = cmd.workdir,
                stdout = payload.stdout,
                stderr = payload.stderr,
                exitCode = payload.exitCode,
                errorCode = payload.errCode,
                errorMessage = payload.errMsg ?: "External apps disabled in Termux.",
                diagnosticStatus = TermuxDiagnosticStatus.EXTERNAL_APPS_DISABLED,
                diagnosticHint = "Add allow-external-apps=true to ~/.termux/termux.properties and run termux-reload-settings.",
                background = cmd.runInBackground,
                durationMs = elapsedMs
            )
        }

        val serviceErr = payload.errCode != null && payload.errCode != 0
        if (serviceErr) {
            lastConfirmedStatus = TermuxDiagnosticStatus.ERROR
            return TermuxExecResult(
                ok = false,
                command = cmd.displayCommand,
                workdir = cmd.workdir,
                stdout = payload.stdout,
                stderr = payload.stderr,
                exitCode = payload.exitCode,
                errorCode = payload.errCode,
                errorMessage = payload.errMsg ?: "Termux service error ${payload.errCode}.",
                diagnosticStatus = TermuxDiagnosticStatus.ERROR,
                diagnosticHint = payload.errMsg,
                background = cmd.runInBackground,
                durationMs = elapsedMs
            )
        }

        lastConfirmedStatus = TermuxDiagnosticStatus.READY
        val succeeded = (payload.exitCode ?: -1) == 0
        return TermuxExecResult(
            ok = succeeded,
            command = cmd.displayCommand,
            workdir = cmd.workdir,
            stdout = payload.stdout,
            stderr = payload.stderr,
            exitCode = payload.exitCode,
            errorCode = payload.errCode,
            errorMessage = if (!succeeded && payload.stderr.isBlank() && !payload.errMsg.isNullOrBlank()) {
                payload.errMsg
            } else {
                null
            },
            diagnosticStatus = TermuxDiagnosticStatus.READY,
            background = cmd.runInBackground,
            durationMs = elapsedMs
        )
    }

    private fun failResult(
        cmd: ValidatedTermuxCommand,
        status: TermuxDiagnosticStatus,
        errorMsg: String,
        hint: String?,
        durationMs: Long
    ) = TermuxExecResult(
        ok = false,
        command = cmd.displayCommand,
        workdir = cmd.workdir,
        errorMessage = errorMsg,
        diagnosticStatus = status,
        diagnosticHint = hint,
        background = cmd.runInBackground,
        durationMs = durationMs
    )
}

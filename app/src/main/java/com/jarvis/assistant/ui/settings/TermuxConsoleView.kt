package com.jarvis.assistant.ui.settings

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.termux.TermuxBridge
import com.jarvis.assistant.termux.TermuxConsoleEntry
import com.jarvis.assistant.termux.TermuxUiState
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.StatusMonoStyle

@Composable
fun TermuxConsoleView(
    state: TermuxUiState,
    onRefreshDiagnostics: () -> Unit,
    onTestConnection: () -> Unit,
    onSubmitCommand: (String) -> Unit,
    onConfirmPending: () -> Unit,
    onDismissPending: () -> Unit,
    onCycleMode: () -> Unit,
    onClearHistory: () -> Unit,
    onOpenTermux: () -> Unit,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    val colors = JarvisTheme.colors
    val hairline = with(LocalDensity.current) { 1.toDp() }
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    var commandInput by remember { mutableStateOf("") }
    var showSetupGuide by remember { mutableStateOf(false) }
    var copiedFeedback by remember { mutableStateOf(false) }

    val permLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        onRefreshDiagnostics()
    }

    LaunchedEffect(Unit) {
        onRefreshDiagnostics()
    }

    val diag = state.diagnostics

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 24.dp, vertical = 16.dp)
            .widthIn(max = 600.dp)
            .verticalScroll(rememberScrollState())
    ) {
        SettingsSubHeader(title = "termux", onBack = onBack)
        Spacer(modifier = Modifier.height(20.dp))

        // Diagnostics Rows
        HorizontalDivider(thickness = hairline, color = colors.divider)
        TermuxDiagRow(
            label = "termux app",
            value = if (diag.isInstalled) "installed · open" else "not installed",
            tag = "termux_app_row",
            clickable = diag.isInstalled,
            onClick = onOpenTermux
        )
        HorizontalDivider(thickness = hairline, color = colors.divider)
        TermuxDiagRow(
            label = "run_command perm",
            value = if (diag.permissionGranted) "granted" else "grant",
            tag = "termux_permission_row",
            clickable = true,
            onClick = {
                if (!diag.permissionGranted) {
                    permLauncher.launch(TermuxBridge.PERMISSION_RUN_COMMAND)
                } else {
                    val intent = Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null)
                    )
                    context.startActivity(intent)
                }
            }
        )
        HorizontalDivider(thickness = hairline, color = colors.divider)
        TermuxDiagRow(
            label = "connection",
            value = if (state.isRunning) "running..." else "${diag.status.label} · test",
            tag = "termux_test_row",
            clickable = !state.isRunning,
            onClick = onTestConnection
        )
        HorizontalDivider(thickness = hairline, color = colors.divider)

        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = diag.summary,
            style = StatusMonoStyle,
            color = colors.secondary,
            modifier = Modifier.testTag("termux_diag_summary")
        )

        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clickable(role = Role.Button) { showSetupGuide = !showSetupGuide }
                    .padding(vertical = 8.dp)
                    .testTag("termux_toggle_guide")
            ) {
                Text(
                    text = if (showSetupGuide) "hide setup guide" else "allow-external-apps guide",
                    style = StatusMonoStyle,
                    color = colors.secondary
                )
            }
            if (!diag.permissionGranted) {
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable(role = Role.Button) {
                            val intent = Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null)
                            )
                            context.startActivity(intent)
                        }
                        .padding(vertical = 8.dp)
                        .testTag("termux_app_settings")
                ) {
                    Text(
                        text = "app info perms",
                        style = StatusMonoStyle,
                        color = colors.secondary
                    )
                }
            }
        }

        if (showSetupGuide) {
            HorizontalDivider(thickness = hairline, color = colors.divider)
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "1. Grant Termux RUN_COMMAND permission above (or App info -> Permissions -> Additional permissions).\n2. Inside Termux, add allow-external-apps=true to ~/.termux/termux.properties and run termux-reload-settings:",
                style = TextStyle(
                    fontFamily = FontFamily.SansSerif,
                    fontWeight = FontWeight.Light,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    color = colors.primary
                )
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = diag.setupCommand,
                style = StatusMonoStyle,
                color = colors.secondary
            )
            Spacer(modifier = Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clickable(role = Role.Button) {
                        clipboard.setText(AnnotatedString(diag.setupCommand))
                        copiedFeedback = true
                    }
                    .padding(vertical = 10.dp)
                    .testTag("termux_copy_setup")
            ) {
                Text(
                    text = if (copiedFeedback) "copied setup command" else "copy setup command",
                    style = StatusMonoStyle,
                    color = colors.primary
                )
            }
            HorizontalDivider(thickness = hairline, color = colors.divider)
        }

        Spacer(modifier = Modifier.height(18.dp))

        // Console Input
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "cwd: ${state.currentWorkdir.replace("/data/data/com.termux/files/home", "~")}",
                style = StatusMonoStyle,
                color = colors.secondary,
                modifier = Modifier.weight(1f)
            )
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clickable(role = Role.Button, onClick = onCycleMode)
                    .padding(horizontal = 4.dp, vertical = 8.dp)
                    .testTag("termux_mode_cycle")
            ) {
                Text(
                    text = "mode: ${state.modePreference.label}",
                    style = StatusMonoStyle,
                    color = colors.primary
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp)
            ) {
                if (commandInput.isEmpty()) {
                    Text(
                        text = "hindi, hinglish, english, or linux cmd",
                        style = TextStyle(
                            fontFamily = FontFamily.SansSerif,
                            fontWeight = FontWeight.Light,
                            fontSize = 15.sp,
                            color = colors.secondary
                        )
                    )
                }
                BasicTextField(
                    value = commandInput,
                    onValueChange = { commandInput = it },
                    singleLine = true,
                    cursorBrush = SolidColor(colors.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            val cmd = commandInput.trim()
                            if (cmd.isNotEmpty() && !state.isRunning) {
                                onSubmitCommand(cmd)
                                commandInput = ""
                            }
                        }
                    ),
                    textStyle = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Normal,
                        fontSize = 14.sp,
                        color = colors.primary
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("termux_command_input")
                )
            }

            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clickable(
                        enabled = commandInput.isNotBlank() && !state.isRunning,
                        role = Role.Button
                    ) {
                        val cmd = commandInput.trim()
                        onSubmitCommand(cmd)
                        commandInput = ""
                    }
                    .padding(horizontal = 8.dp, vertical = 10.dp)
                    .testTag("termux_run_button"),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (state.isRunning) "..." else "run",
                    style = StatusMonoStyle,
                    color = if (commandInput.isNotBlank() && !state.isRunning) colors.primary else colors.secondary
                )
            }
        }
        HorizontalDivider(thickness = hairline, color = colors.divider)

        // Pending Destructive/Sensitive Command Confirmation
        state.pendingConfirmation?.let { pending ->
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "confirm sensitive command",
                style = StatusMonoStyle,
                color = colors.primary
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "${pending.command.executablePath} ${pending.command.arguments.joinToString(" ")}".trim(),
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    color = colors.primary
                )
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "${pending.command.safetyReason ?: "Sensitive operation"} (cwd: ${pending.command.workdir})",
                style = StatusMonoStyle,
                color = colors.secondary
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable(role = Role.Button, onClick = onDismissPending)
                        .padding(vertical = 10.dp)
                        .testTag("termux_confirm_cancel")
                ) {
                    Text(text = "cancel", style = StatusMonoStyle, color = colors.secondary)
                }
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable(role = Role.Button, onClick = onConfirmPending)
                        .padding(vertical = 10.dp)
                        .testTag("termux_confirm_execute")
                ) {
                    Text(text = "confirm & run", style = StatusMonoStyle, color = colors.primary)
                }
            }
            HorizontalDivider(thickness = hairline, color = colors.divider)
        }

        state.statusNotice?.let { notice ->
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = notice,
                style = StatusMonoStyle,
                color = colors.primary,
                modifier = Modifier.testTag("termux_status_notice")
            )
        }

        // Execution Output History
        if (state.entries.isNotEmpty()) {
            Spacer(modifier = Modifier.height(20.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "output log (${state.entries.size})",
                    style = StatusMonoStyle,
                    color = colors.secondary
                )
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable(role = Role.Button, onClick = onClearHistory)
                        .padding(vertical = 8.dp)
                        .testTag("termux_clear_log")
                ) {
                    Text(text = "clear", style = StatusMonoStyle, color = colors.secondary)
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            state.entries.forEach { entry ->
                HorizontalDivider(thickness = hairline, color = colors.divider)
                TermuxEntryBlock(entry)
            }
            HorizontalDivider(thickness = hairline, color = colors.divider)
        }
    }
}

@Composable
private fun TermuxDiagRow(
    label: String,
    value: String,
    tag: String,
    clickable: Boolean,
    onClick: () -> Unit
) {
    val colors = JarvisTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .then(if (clickable) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(vertical = 14.dp)
            .testTag(tag),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Light,
                fontSize = 16.sp,
                color = colors.primary
            )
        )
        Text(
            text = value,
            style = StatusMonoStyle,
            color = colors.secondary
        )
    }
}

@Composable
private fun TermuxEntryBlock(entry: TermuxConsoleEntry) {
    val colors = JarvisTheme.colors
    val res = entry.result
    val exitTag = when {
        res.exitCode != null -> "exit ${res.exitCode}"
        res.errorCode != null -> "err ${res.errorCode}"
        res.ok -> "ok"
        else -> "failed"
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "$ ${entry.resolvedCommand}",
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    color = colors.primary
                ),
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "$exitTag · ${if (res.background) "bg" else "fg"}",
                style = StatusMonoStyle,
                color = colors.secondary
            )
        }
        if (entry.inputText != entry.resolvedCommand) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "input: ${entry.inputText}",
                style = StatusMonoStyle,
                color = colors.secondary
            )
        }
        if (res.stdout.isNotBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = res.stdout.trimEnd(),
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = colors.primary
                )
            )
        }
        if (res.stderr.isNotBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "stderr: ${res.stderr.trimEnd()}",
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = colors.secondary
                )
            )
        }
        if (!res.ok && res.errorMessage != null && res.stderr.isBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = res.errorMessage,
                style = StatusMonoStyle,
                color = colors.secondary
            )
        }
    }
}

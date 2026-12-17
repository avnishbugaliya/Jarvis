package com.jarvis.assistant.ui.settings

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.live.VoicePreviewPlayer
import com.jarvis.assistant.service.JarvisUiState
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.StatusMonoStyle

private enum class SettingsSubPage {
    MAIN,
    USER_NAME,
    API_KEY,
    VOICE_PICKER,
    VOICE_AUTH,
    FOCUS_MODE,
    TERMUX,
    ACCESSIBILITY_EXPLAINER
}

@Composable
fun SettingsScreen(
    uiState: JarvisUiState,
    currentApiKey: String,
    previewPlayer: VoicePreviewPlayer,
    onSaveUserProfile: (String, String) -> Unit,
    onSaveApiKey: (String) -> Unit,
    onSelectVoice: (String) -> Unit,
    onToggleWakeWord: (Boolean) -> Unit,
    onToggleTheme: (Boolean) -> Unit,
    onToggleVoiceAuth: (Boolean) -> Unit,
    onVoiceSensitivityChange: (Float) -> Unit,
    onCaptureVoiceSample: (((com.jarvis.assistant.wake.ExtractedUtterance?) -> Unit) -> Unit),
    onCompleteVoiceEnrollment: (List<com.jarvis.assistant.wake.ExtractedUtterance>, String?) -> Boolean,
    onTestVoiceMatch: (((String) -> Unit) -> Unit),
    onClearVoiceAuth: () -> Unit,
    onToggleFocusMode: (Boolean) -> Unit,
    onRefreshTermuxDiagnostics: () -> Unit,
    onTestTermuxConnection: () -> Unit,
    onSubmitTermuxCommand: (String) -> Unit,
    onConfirmTermuxPending: () -> Unit,
    onDismissTermuxPending: () -> Unit,
    onCycleTermuxMode: () -> Unit,
    onClearTermuxHistory: () -> Unit,
    onOpenTermuxApp: () -> Unit,
    onBack: () -> Unit
) {
    var subPage by remember { mutableStateOf(SettingsSubPage.MAIN) }
    val context = LocalContext.current

    AnimatedContent(
        targetState = subPage,
        transitionSpec = {
            fadeIn(tween(220)) togetherWith fadeOut(tween(180))
        },
        label = "settings_subpage_fade"
    ) { page ->
        when (page) {
            SettingsSubPage.MAIN -> {
                BackHandler(onBack = onBack)
                SettingsMainRows(
                    uiState = uiState,
                    onBack = onBack,
                    onClickUserName = { subPage = SettingsSubPage.USER_NAME },
                    onClickApiKey = { subPage = SettingsSubPage.API_KEY },
                    onClickVoice = { subPage = SettingsSubPage.VOICE_PICKER },
                    onToggleWakeWord = onToggleWakeWord,
                    onClickVoiceAuth = { subPage = SettingsSubPage.VOICE_AUTH },
                    onClickFocusMode = { subPage = SettingsSubPage.FOCUS_MODE },
                    onClickTermux = { subPage = SettingsSubPage.TERMUX },
                    onToggleTheme = onToggleTheme,
                    onClickPhoneControl = {
                        if (uiState.accessibilityEnabled) {
                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        } else {
                            subPage = SettingsSubPage.ACCESSIBILITY_EXPLAINER
                        }
                    }
                )
            }
            SettingsSubPage.USER_NAME -> {
                UserNameEntryView(
                    initialName = uiState.settings.userName,
                    initialTitle = uiState.settings.seriousTitle,
                    onSave = { name, title ->
                        onSaveUserProfile(name, title)
                        subPage = SettingsSubPage.MAIN
                    },
                    onCancel = { subPage = SettingsSubPage.MAIN }
                )
            }
            SettingsSubPage.API_KEY -> {
                ApiKeyEntryView(
                    initialKey = currentApiKey,
                    onSave = { key ->
                        onSaveApiKey(key)
                        subPage = SettingsSubPage.MAIN
                    },
                    onCancel = { subPage = SettingsSubPage.MAIN }
                )
            }
            SettingsSubPage.VOICE_PICKER -> {
                VoicePickerView(
                    selectedVoice = uiState.settings.voiceName,
                    apiKey = currentApiKey,
                    previewPlayer = previewPlayer,
                    onSelectVoice = onSelectVoice,
                    onBack = { subPage = SettingsSubPage.MAIN }
                )
            }
            SettingsSubPage.VOICE_AUTH -> {
                VoiceAuthView(
                    settings = uiState.settings,
                    isRecordingSample = uiState.isRecordingSample,
                    enrollingLevel = uiState.enrollingSampleLevel,
                    onToggleVoiceAuth = onToggleVoiceAuth,
                    onSensitivityChange = onVoiceSensitivityChange,
                    onCaptureSample = onCaptureVoiceSample,
                    onCompleteEnrollment = onCompleteVoiceEnrollment,
                    onTestVoiceMatch = onTestVoiceMatch,
                    onClearVoiceAuth = onClearVoiceAuth,
                    onBack = { subPage = SettingsSubPage.MAIN }
                )
            }
            SettingsSubPage.FOCUS_MODE -> {
                FocusModeView(
                    focusModeEnabled = uiState.settings.focusModeEnabled,
                    accessibilityEnabled = uiState.accessibilityEnabled,
                    onToggleFocusMode = onToggleFocusMode,
                    onOpenAccessibilityExplainer = { subPage = SettingsSubPage.ACCESSIBILITY_EXPLAINER },
                    onBack = { subPage = SettingsSubPage.MAIN }
                )
            }
            SettingsSubPage.TERMUX -> {
                TermuxConsoleView(
                    state = uiState.termuxState,
                    onRefreshDiagnostics = onRefreshTermuxDiagnostics,
                    onTestConnection = onTestTermuxConnection,
                    onSubmitCommand = onSubmitTermuxCommand,
                    onConfirmPending = onConfirmTermuxPending,
                    onDismissPending = onDismissTermuxPending,
                    onCycleMode = onCycleTermuxMode,
                    onClearHistory = onClearTermuxHistory,
                    onOpenTermux = onOpenTermuxApp,
                    onBack = { subPage = SettingsSubPage.MAIN }
                )
            }
            SettingsSubPage.ACCESSIBILITY_EXPLAINER -> {
                AccessibilityExplainerView(
                    onBack = { subPage = SettingsSubPage.MAIN }
                )
            }
        }
    }
}

@Composable
private fun SettingsMainRows(
    uiState: JarvisUiState,
    onBack: () -> Unit,
    onClickUserName: () -> Unit,
    onClickApiKey: () -> Unit,
    onClickVoice: () -> Unit,
    onToggleWakeWord: (Boolean) -> Unit,
    onClickVoiceAuth: () -> Unit,
    onClickFocusMode: () -> Unit,
    onClickTermux: () -> Unit,
    onToggleTheme: (Boolean) -> Unit,
    onClickPhoneControl: () -> Unit
) {
    val colors = JarvisTheme.colors
    val hairline = with(LocalDensity.current) { 1.toDp() }
    val settings = uiState.settings

    val voiceAuthStatus = when {
        settings.voiceAuthEnabled && settings.voiceEnrolledCount > 0 -> "on"
        settings.voiceEnrolledCount > 0 -> "off"
        else -> "setup"
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 24.dp, vertical = 16.dp),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 600.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "settings",
                    style = StatusMonoStyle,
                    color = colors.secondary
                )
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable(role = Role.Button, onClick = onBack)
                        .padding(horizontal = 8.dp, vertical = 12.dp)
                        .testTag("settings_back"),
                    contentAlignment = Alignment.CenterEnd
                ) {
                    Text(
                        text = "back",
                        style = StatusMonoStyle,
                        color = colors.secondary
                    )
                }
            }

            Spacer(modifier = Modifier.height(24.dp))

            SettingsRow(
                label = "your name",
                value = settings.userName.ifBlank { "not set" }.lowercase(),
                tag = "settings_row_user_name",
                onClick = onClickUserName
            )
            HorizontalDivider(thickness = hairline, color = colors.divider)

            SettingsRow(
                label = "api key",
                value = settings.maskedApiKey,
                tag = "settings_row_api_key",
                onClick = onClickApiKey
            )
            HorizontalDivider(thickness = hairline, color = colors.divider)

            SettingsRow(
                label = "voice",
                value = settings.voiceName.lowercase(),
                tag = "settings_row_voice",
                onClick = onClickVoice
            )
            HorizontalDivider(thickness = hairline, color = colors.divider)

            SettingsRow(
                label = "wake word",
                value = if (settings.wakeWordEnabled) "on" else "off",
                tag = "settings_row_wake_word",
                onClick = { onToggleWakeWord(!settings.wakeWordEnabled) }
            )
            HorizontalDivider(thickness = hairline, color = colors.divider)

            SettingsRow(
                label = "voice auth",
                value = voiceAuthStatus,
                tag = "settings_row_voice_auth",
                onClick = onClickVoiceAuth
            )
            HorizontalDivider(thickness = hairline, color = colors.divider)

            SettingsRow(
                label = "focus mode",
                value = if (settings.focusModeEnabled) "on" else "off",
                tag = "settings_row_focus_mode",
                onClick = onClickFocusMode
            )
            HorizontalDivider(thickness = hairline, color = colors.divider)

            SettingsRow(
                label = "termux",
                value = uiState.termuxState.diagnostics.status.label,
                tag = "settings_row_termux",
                onClick = onClickTermux
            )
            HorizontalDivider(thickness = hairline, color = colors.divider)

            SettingsRow(
                label = "theme",
                value = if (settings.isDarkTheme) "black" else "white",
                tag = "settings_row_theme",
                onClick = { onToggleTheme(!settings.isDarkTheme) }
            )
            HorizontalDivider(thickness = hairline, color = colors.divider)

            SettingsRow(
                label = "phone control",
                value = if (uiState.accessibilityEnabled) "on" else "off",
                tag = "settings_row_phone_control",
                onClick = onClickPhoneControl
            )
        }
    }
}

@Composable
private fun SettingsRow(
    label: String,
    value: String,
    tag: String,
    onClick: () -> Unit
) {
    val colors = JarvisTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 20.dp)
            .testTag(tag),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Light,
                fontSize = 17.sp,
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

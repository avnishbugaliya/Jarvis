package com.jarvis.assistant.ui.settings

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.data.JarvisConstants
import com.jarvis.assistant.live.GeminiLiveClient
import com.jarvis.assistant.live.VoicePreviewPlayer
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.StatusMonoStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ApiKeyEntryView(
    initialKey: String,
    onSave: (String) -> Unit,
    onCancel: () -> Unit
) {
    BackHandler(onBack = onCancel)

    val colors = JarvisTheme.colors
    val hairline = with(LocalDensity.current) { 1.toDp() }
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    var keyInput by remember { mutableStateOf(initialKey) }
    var testStatus by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 24.dp, vertical = 16.dp)
            .widthIn(max = 600.dp)
    ) {
        SettingsSubHeader(title = "api key", onBack = onCancel)
        Spacer(modifier = Modifier.height(32.dp))

        Text(
            text = "stored encrypted on this device only",
            style = StatusMonoStyle,
            color = colors.secondary
        )
        Spacer(modifier = Modifier.height(20.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp)
        ) {
            if (keyInput.isEmpty()) {
                Text(
                    text = "paste gemini api key",
                    style = TextStyle(
                        fontFamily = FontFamily.SansSerif,
                        fontWeight = FontWeight.Light,
                        fontSize = 15.sp,
                        color = colors.secondary
                    )
                )
            }
            BasicTextField(
                value = keyInput,
                onValueChange = {
                    keyInput = it
                    testStatus = null
                },
                singleLine = true,
                cursorBrush = SolidColor(colors.primary),
                textStyle = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Normal,
                    fontSize = 14.sp,
                    color = colors.primary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("api_key_input")
            )
        }
        HorizontalDivider(thickness = hairline, color = colors.divider)

        Spacer(modifier = Modifier.height(24.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MonoActionText(
                label = "paste",
                tag = "api_key_paste",
                color = colors.secondary,
                onClick = {
                    val clip = clipboard.getText()?.text?.trim().orEmpty()
                    if (clip.isNotEmpty()) {
                        keyInput = clip
                        testStatus = null
                    }
                }
            )
            MonoActionText(
                label = "clear",
                tag = "api_key_clear",
                color = colors.secondary,
                onClick = {
                    keyInput = ""
                    testStatus = null
                }
            )
            MonoActionText(
                label = if (testing) "testing" else "test",
                tag = "api_key_test",
                color = colors.primary,
                onClick = {
                    if (testing) return@MonoActionText
                    val candidate = keyInput.trim()
                    if (candidate.isEmpty()) {
                        testStatus = "failed"
                        return@MonoActionText
                    }
                    testing = true
                    testStatus = null
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            GeminiLiveClient.testConnection(candidate)
                        }
                        testing = false
                        testStatus = if (ok) "ok" else "failed"
                    }
                }
            )
        }

        if (testStatus != null) {
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = testStatus!!,
                style = StatusMonoStyle,
                color = colors.primary,
                modifier = Modifier.testTag("api_key_test_result")
            )
        }

        Spacer(modifier = Modifier.weight(1f))
        HorizontalDivider(thickness = hairline, color = colors.divider)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            MonoActionText(
                label = "cancel",
                tag = "api_key_cancel",
                color = colors.secondary,
                onClick = onCancel
            )
            MonoActionText(
                label = "save",
                tag = "api_key_save",
                color = colors.primary,
                onClick = { onSave(keyInput.trim()) }
            )
        }
    }
}

@Composable
fun VoicePickerView(
    selectedVoice: String,
    apiKey: String,
    previewPlayer: VoicePreviewPlayer,
    onSelectVoice: (String) -> Unit,
    onBack: () -> Unit
) {
    BackHandler {
        previewPlayer.stop()
        onBack()
    }

    val colors = JarvisTheme.colors
    val hairline = with(LocalDensity.current) { 1.toDp() }
    var previewingVoice by remember { mutableStateOf<String?>(null) }
    var previewError by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 24.dp, vertical = 16.dp)
            .widthIn(max = 600.dp)
            .verticalScroll(rememberScrollState())
    ) {
        SettingsSubHeader(
            title = "voice",
            onBack = {
                previewPlayer.stop()
                onBack()
            }
        )
        Spacer(modifier = Modifier.height(20.dp))

        if (previewError != null) {
            Text(
                text = previewError!!,
                style = StatusMonoStyle,
                color = colors.secondary
            )
            Spacer(modifier = Modifier.height(12.dp))
        }

        JarvisConstants.AVAILABLE_VOICES.forEach { voice ->
            val isSelected = voice.name.equals(selectedVoice, ignoreCase = true)
            val isPlaying = previewingVoice == voice.name

            HorizontalDivider(thickness = hairline, color = colors.divider)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .clickable {
                        onSelectVoice(voice.name)
                    }
                    .padding(vertical = 18.dp)
                    .testTag("voice_row_${voice.name.lowercase()}"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = voice.name.lowercase() + if (isSelected) "  *" else "",
                        style = TextStyle(
                            fontFamily = FontFamily.SansSerif,
                            fontWeight = FontWeight.Light,
                            fontSize = 18.sp,
                            color = colors.primary
                        )
                    )
                    if (voice.isFemale) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "female",
                            style = StatusMonoStyle,
                            color = colors.secondary
                        )
                    }
                }

                MonoActionText(
                    label = if (isPlaying) "playing" else "play",
                    tag = "voice_play_${voice.name.lowercase()}",
                    color = if (isPlaying) colors.primary else colors.secondary,
                    onClick = {
                        onSelectVoice(voice.name)
                        if (apiKey.isBlank()) {
                            previewError = "add api key first"
                            return@MonoActionText
                        }
                        previewError = null
                        previewingVoice = voice.name
                        previewPlayer.playPreview(apiKey, voice.name) { ok ->
                            previewingVoice = null
                            if (!ok) {
                                previewError = "preview failed"
                            }
                        }
                    }
                )
            }
        }
        HorizontalDivider(thickness = hairline, color = colors.divider)
    }
}

@Composable
fun AccessibilityExplainerView(
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    val colors = JarvisTheme.colors
    val hairline = with(LocalDensity.current) { 1.toDp() }
    val context = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 24.dp, vertical = 16.dp)
            .widthIn(max = 600.dp)
            .verticalScroll(rememberScrollState())
    ) {
        SettingsSubHeader(title = "phone control", onBack = onBack)
        Spacer(modifier = Modifier.height(28.dp))

        Text(
            text = "Jarvis needs Android Accessibility access to read on-screen buttons and perform taps, text entry, and scrolling only when you ask.",
            style = TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Light,
                fontSize = 16.sp,
                lineHeight = 24.sp,
                color = colors.primary
            )
        )
        Spacer(modifier = Modifier.height(24.dp))
        HorizontalDivider(thickness = hairline, color = colors.divider)
        Spacer(modifier = Modifier.height(24.dp))

        Text(
            text = "android 13+ sideloaded apk steps",
            style = StatusMonoStyle,
            color = colors.secondary
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "1. Open App info below\n2. Tap the three-dot menu top-right\n3. Choose Allow restricted settings\n4. Return and open Accessibility to turn Jarvis on",
            style = TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Light,
                fontSize = 15.sp,
                lineHeight = 24.sp,
                color = colors.primary
            )
        )

        Spacer(modifier = Modifier.height(36.dp))
        HorizontalDivider(thickness = hairline, color = colors.divider)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .clickable {
                    val intent = Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null)
                    )
                    context.startActivity(intent)
                }
                .padding(vertical = 20.dp)
                .testTag("accessibility_app_info"),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "app info",
                style = StatusMonoStyle,
                color = colors.primary
            )
            Text(
                text = "open",
                style = StatusMonoStyle,
                color = colors.secondary
            )
        }
        HorizontalDivider(thickness = hairline, color = colors.divider)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .clickable {
                    context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
                .padding(vertical = 20.dp)
                .testTag("accessibility_open_settings"),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "open accessibility",
                style = StatusMonoStyle,
                color = colors.primary
            )
            Text(
                text = "open",
                style = StatusMonoStyle,
                color = colors.secondary
            )
        }
        HorizontalDivider(thickness = hairline, color = colors.divider)
    }
}

@Composable
fun VoiceAuthView(
    settings: com.jarvis.assistant.data.JarvisSettingsState,
    isRecordingSample: Boolean,
    enrollingLevel: Float,
    onToggleVoiceAuth: (Boolean) -> Unit,
    onSensitivityChange: (Float) -> Unit,
    onCaptureSample: (((com.jarvis.assistant.wake.ExtractedUtterance?) -> Unit) -> Unit),
    onCompleteEnrollment: (List<com.jarvis.assistant.wake.ExtractedUtterance>, String?) -> Boolean,
    onTestVoiceMatch: (((String) -> Unit) -> Unit),
    onClearVoiceAuth: () -> Unit,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    val colors = JarvisTheme.colors
    val hairline = with(LocalDensity.current) { 1.toDp() }

    var capturedSamples by remember { mutableStateOf<List<com.jarvis.assistant.wake.ExtractedUtterance>>(emptyList()) }
    var pinInput by remember { mutableStateOf("") }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    val requiredCount = JarvisConstants.REQUIRED_VOICE_SAMPLES

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 24.dp, vertical = 16.dp)
            .widthIn(max = 600.dp)
            .verticalScroll(rememberScrollState())
    ) {
        SettingsSubHeader(title = "voice auth", onBack = onBack)
        Spacer(modifier = Modifier.height(24.dp))

        if (settings.voiceEnrolledCount > 0) {
            HorizontalDivider(thickness = hairline, color = colors.divider)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .clickable { onToggleVoiceAuth(!settings.voiceAuthEnabled) }
                    .padding(vertical = 20.dp)
                    .testTag("voice_auth_toggle"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "owner voice lock",
                    style = TextStyle(
                        fontFamily = FontFamily.SansSerif,
                        fontWeight = FontWeight.Light,
                        fontSize = 17.sp,
                        color = colors.primary
                    )
                )
                Text(
                    text = if (settings.voiceAuthEnabled) "on" else "off",
                    style = StatusMonoStyle,
                    color = colors.secondary
                )
            }
            HorizontalDivider(thickness = hairline, color = colors.divider)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .clickable(enabled = !isRecordingSample) {
                        statusMessage = "speak now to test..."
                        onTestVoiceMatch { verdict ->
                            statusMessage = verdict
                        }
                    }
                    .padding(vertical = 18.dp)
                    .testTag("voice_auth_test"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "test voice match",
                    style = TextStyle(
                        fontFamily = FontFamily.SansSerif,
                        fontWeight = FontWeight.Light,
                        fontSize = 16.sp,
                        color = colors.primary
                    )
                )
                Text(
                    text = if (isRecordingSample) "listening" else "test",
                    style = StatusMonoStyle,
                    color = colors.secondary
                )
            }
            HorizontalDivider(thickness = hairline, color = colors.divider)
            val needPct = (com.jarvis.assistant.wake.SpeakerVerifier.verifyThreshold(settings.voiceAuthSensitivity) * 100f)
                .toInt()
                .coerceIn(0, 100)
            val modeLabel = when {
                settings.voiceAuthSensitivity < 0.35f -> "strict ($needPct%)"
                settings.voiceAuthSensitivity <= 0.72f -> "balanced ($needPct%)"
                else -> "forgiving ($needPct%)"
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "match sensitivity",
                        style = TextStyle(
                            fontFamily = FontFamily.SansSerif,
                            fontWeight = FontWeight.Light,
                            fontSize = 16.sp,
                            color = colors.primary
                        )
                    )
                    Text(
                        text = modeLabel,
                        style = StatusMonoStyle,
                        color = colors.secondary,
                        modifier = Modifier.testTag("voice_auth_sensitivity_label")
                    )
                }
                Slider(
                    value = settings.voiceAuthSensitivity,
                    onValueChange = { onSensitivityChange(it) },
                    valueRange = 0f..1f,
                    colors = SliderDefaults.colors(
                        thumbColor = colors.primary,
                        activeTrackColor = colors.primary,
                        inactiveTrackColor = colors.divider,
                        activeTickColor = colors.primary,
                        inactiveTickColor = colors.divider
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("voice_auth_sensitivity_slider")
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(text = "strict", style = StatusMonoStyle, color = colors.secondary)
                    Text(text = "forgiving", style = StatusMonoStyle, color = colors.secondary)
                }
            }
            HorizontalDivider(thickness = hairline, color = colors.divider)
            Spacer(modifier = Modifier.height(24.dp))
        }

        Text(
            text = "enroll voiceprint ($requiredCount samples · adaptive ${settings.voiceEnrolledCount})",
            style = StatusMonoStyle,
            color = colors.secondary
        )
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = "Tap record and say \"Hey Jarvis\" naturally each time. Jarvis auto-adapts to your voice over time, falls back to PIN in noisy rooms, and warns intruders in Hinglish & Mandarin.",
            style = TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Light,
                fontSize = 15.sp,
                lineHeight = 22.sp,
                color = colors.primary
            )
        )
        Spacer(modifier = Modifier.height(20.dp))

        // Sample progress bar (1 px monochrome segments)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            for (idx in 0 until requiredCount) {
                val filled = idx < capturedSamples.size
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(3.dp)
                        .background(if (filled) colors.primary else colors.divider)
                )
            }
        }
        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = if (isRecordingSample) {
                "listening..."
            } else {
                "captured ${capturedSamples.size} / $requiredCount"
            },
            style = StatusMonoStyle,
            color = colors.secondary,
            modifier = Modifier.testTag("voice_auth_progress")
        )

        if (isRecordingSample) {
            Spacer(modifier = Modifier.height(10.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(colors.divider)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(enrollingLevel.coerceIn(0.05f, 1f))
                        .height(2.dp)
                        .background(colors.primary)
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
        HorizontalDivider(thickness = hairline, color = colors.divider)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .clickable(enabled = !isRecordingSample && capturedSamples.size < requiredCount) {
                    statusMessage = null
                    onCaptureSample { utterance ->
                        if (utterance == null) {
                            statusMessage = "didn't hear 'hey jarvis' clearly — try again"
                        } else {
                            capturedSamples = capturedSamples + utterance
                            statusMessage = if (capturedSamples.size >= requiredCount) {
                                "samples ready — set pin and save"
                            } else {
                                "sample ${capturedSamples.size} recorded (${utterance.medianPitchHz.toInt()} hz)"
                            }
                        }
                    }
                }
                .padding(vertical = 18.dp)
                .testTag("voice_auth_record"),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = when {
                    isRecordingSample -> "recording..."
                    capturedSamples.size >= requiredCount -> "all $requiredCount samples captured"
                    else -> "record sample ${capturedSamples.size + 1}"
                },
                style = StatusMonoStyle,
                color = if (capturedSamples.size >= requiredCount) colors.secondary else colors.primary
            )
            Text(
                text = if (isRecordingSample) "wait" else "mic",
                style = StatusMonoStyle,
                color = colors.secondary
            )
        }
        HorizontalDivider(thickness = hairline, color = colors.divider)

        Spacer(modifier = Modifier.height(28.dp))
        Text(
            text = if (settings.hasFallbackPin) "fallback 4-digit pin (set)" else "fallback 4-digit pin",
            style = StatusMonoStyle,
            color = colors.secondary
        )
        Spacer(modifier = Modifier.height(10.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp)
        ) {
            if (pinInput.isEmpty()) {
                Text(
                    text = if (settings.hasFallbackPin) "enter new 4-digit pin (optional)" else "enter 4-digit pin",
                    style = TextStyle(
                        fontFamily = FontFamily.SansSerif,
                        fontWeight = FontWeight.Light,
                        fontSize = 15.sp,
                        color = colors.secondary
                    )
                )
            }
            BasicTextField(
                value = pinInput,
                onValueChange = { raw ->
                    pinInput = raw.filter { it.isDigit() }.take(4)
                    statusMessage = null
                },
                singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword
                ),
                cursorBrush = SolidColor(colors.primary),
                textStyle = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Normal,
                    fontSize = 16.sp,
                    letterSpacing = 6.sp,
                    color = colors.primary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("voice_auth_pin_input")
            )
        }
        HorizontalDivider(thickness = hairline, color = colors.divider)

        if (statusMessage != null) {
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = statusMessage!!,
                style = StatusMonoStyle,
                color = colors.primary,
                modifier = Modifier.testTag("voice_auth_status")
            )
        }

        Spacer(modifier = Modifier.height(28.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            MonoActionText(
                label = "reset",
                tag = "voice_auth_reset",
                color = colors.secondary,
                onClick = {
                    capturedSamples = emptyList()
                    pinInput = ""
                    onClearVoiceAuth()
                    statusMessage = "voiceprint cleared"
                }
            )
            MonoActionText(
                label = "save voiceprint",
                tag = "voice_auth_save",
                color = colors.primary,
                onClick = {
                    if (capturedSamples.size < requiredCount) {
                        statusMessage = "record all $requiredCount samples first"
                        return@MonoActionText
                    }
                    val pinToSave = pinInput.takeIf { it.isNotEmpty() }
                    if (!settings.hasFallbackPin && (pinToSave == null || pinToSave.length != 4)) {
                        statusMessage = "enter a 4-digit fallback pin"
                        return@MonoActionText
                    }
                    if (pinToSave != null && pinToSave.length != 4) {
                        statusMessage = "pin must be 4 digits"
                        return@MonoActionText
                    }
                    val ok = onCompleteEnrollment(capturedSamples, pinToSave)
                    if (ok) {
                        pinInput = ""
                        statusMessage = "voice lock enabled"
                    } else {
                        statusMessage = "enrollment failed"
                    }
                }
            )
        }
    }
}

@Composable
fun FocusModeView(
    focusModeEnabled: Boolean,
    accessibilityEnabled: Boolean,
    onToggleFocusMode: (Boolean) -> Unit,
    onOpenAccessibilityExplainer: () -> Unit,
    onBack: () -> Unit
) {
    BackHandler {
        com.jarvis.assistant.audio.FocusAudioPlayer.stop()
        onBack()
    }

    val colors = JarvisTheme.colors
    val hairline = with(LocalDensity.current) { 1.toDp() }
    val context = LocalContext.current
    var previewIndex by remember { mutableStateOf(0) }
    val clipCount = com.jarvis.assistant.audio.FocusAudioPlayer.CLIP_COUNT

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 24.dp, vertical = 16.dp)
            .widthIn(max = 600.dp)
            .verticalScroll(rememberScrollState())
    ) {
        SettingsSubHeader(
            title = "focus mode",
            onBack = {
                com.jarvis.assistant.audio.FocusAudioPlayer.stop()
                onBack()
            }
        )
        Spacer(modifier = Modifier.height(24.dp))

        HorizontalDivider(thickness = hairline, color = colors.divider)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .clickable { onToggleFocusMode(!focusModeEnabled) }
                .padding(vertical = 20.dp)
                .testTag("focus_mode_toggle"),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "strict focus lock",
                style = TextStyle(
                    fontFamily = FontFamily.SansSerif,
                    fontWeight = FontWeight.Light,
                    fontSize = 17.sp,
                    color = colors.primary
                )
            )
            Text(
                text = if (focusModeEnabled) "on" else "off",
                style = StatusMonoStyle,
                color = colors.secondary
            )
        }
        HorizontalDivider(thickness = hairline, color = colors.divider)

        Spacer(modifier = Modifier.height(24.dp))
        Text(
            text = "automatically exits to home and plays your motivation audio when opened",
            style = TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Light,
                fontSize = 15.sp,
                lineHeight = 22.sp,
                color = colors.primary
            )
        )
        Spacer(modifier = Modifier.height(20.dp))

        val shields = listOf(
            "instagram" to "app & web blocked",
            "adult content" to "porn sites & searches blocked",
            "games" to "all installed games blocked",
            "youtube shorts" to "shorts feed blocked (videos ok)"
        )
        shields.forEach { (name, detail) ->
            HorizontalDivider(thickness = hairline, color = colors.divider)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = name,
                    style = TextStyle(
                        fontFamily = FontFamily.SansSerif,
                        fontWeight = FontWeight.Light,
                        fontSize = 16.sp,
                        color = colors.primary
                    )
                )
                Text(
                    text = detail,
                    style = StatusMonoStyle,
                    color = colors.secondary
                )
            }
        }
        HorizontalDivider(thickness = hairline, color = colors.divider)

        Spacer(modifier = Modifier.height(24.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .clickable {
                    com.jarvis.assistant.audio.FocusAudioPlayer.playPreviewClip(context, previewIndex)
                    previewIndex = (previewIndex + 1) % clipCount
                }
                .padding(vertical = 16.dp)
                .testTag("focus_audio_preview"),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "preview next video audio",
                style = StatusMonoStyle,
                color = colors.primary
            )
            Text(
                text = "play ${previewIndex + 1}/$clipCount",
                style = StatusMonoStyle,
                color = colors.secondary
            )
        }
        HorizontalDivider(thickness = hairline, color = colors.divider)

        if (!accessibilityEnabled) {
            Spacer(modifier = Modifier.height(24.dp))
            Text(
                text = "phone control is off — enable accessibility to enforce blocking when you open apps manually",
                style = StatusMonoStyle,
                color = colors.secondary
            )
            Spacer(modifier = Modifier.height(10.dp))
            MonoActionText(
                label = "enable phone control",
                tag = "focus_enable_accessibility",
                color = colors.primary,
                onClick = onOpenAccessibilityExplainer
            )
        }
    }
}

@Composable
fun UserNameEntryView(
    initialName: String,
    initialTitle: String,
    onSave: (String, String) -> Unit,
    onCancel: () -> Unit
) {
    BackHandler(onBack = onCancel)

    val colors = JarvisTheme.colors
    val hairline = with(LocalDensity.current) { 1.toDp() }

    var nameInput by remember { mutableStateOf(initialName) }
    var titleInput by remember { mutableStateOf(initialTitle) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 24.dp, vertical = 16.dp)
            .widthIn(max = 600.dp)
    ) {
        SettingsSubHeader(title = "your name", onBack = onCancel)
        Spacer(modifier = Modifier.height(32.dp))

        Text(
            text = "jarvis mixes your name with 'boss' in speech and uses your title in focus or security alerts",
            style = StatusMonoStyle,
            color = colors.secondary
        )
        Spacer(modifier = Modifier.height(24.dp))

        Text(
            text = "preferred name",
            style = StatusMonoStyle,
            color = colors.secondary
        )
        Spacer(modifier = Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp)
        ) {
            if (nameInput.isEmpty()) {
                Text(
                    text = "enter your name",
                    style = TextStyle(
                        fontFamily = FontFamily.SansSerif,
                        fontWeight = FontWeight.Light,
                        fontSize = 15.sp,
                        color = colors.secondary
                    )
                )
            }
            BasicTextField(
                value = nameInput,
                onValueChange = { nameInput = it.take(40) },
                singleLine = true,
                cursorBrush = SolidColor(colors.primary),
                textStyle = TextStyle(
                    fontFamily = FontFamily.SansSerif,
                    fontWeight = FontWeight.Light,
                    fontSize = 17.sp,
                    color = colors.primary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("user_name_input")
            )
        }
        HorizontalDivider(thickness = hairline, color = colors.divider)

        Spacer(modifier = Modifier.height(24.dp))
        Text(
            text = "serious / focus title (optional)",
            style = StatusMonoStyle,
            color = colors.secondary
        )
        Spacer(modifier = Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp)
        ) {
            if (titleInput.isEmpty()) {
                Text(
                    text = "e.g. Sir or Commander",
                    style = TextStyle(
                        fontFamily = FontFamily.SansSerif,
                        fontWeight = FontWeight.Light,
                        fontSize = 15.sp,
                        color = colors.secondary
                    )
                )
            }
            BasicTextField(
                value = titleInput,
                onValueChange = { titleInput = it.take(40) },
                singleLine = true,
                cursorBrush = SolidColor(colors.primary),
                textStyle = TextStyle(
                    fontFamily = FontFamily.SansSerif,
                    fontWeight = FontWeight.Light,
                    fontSize = 17.sp,
                    color = colors.primary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("user_title_input")
            )
        }
        HorizontalDivider(thickness = hairline, color = colors.divider)

        Spacer(modifier = Modifier.height(16.dp))
        MonoActionText(
            label = "clear",
            tag = "user_name_clear",
            color = colors.secondary,
            onClick = {
                nameInput = ""
                titleInput = ""
            }
        )

        Spacer(modifier = Modifier.weight(1f))
        HorizontalDivider(thickness = hairline, color = colors.divider)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            MonoActionText(
                label = "cancel",
                tag = "user_name_cancel",
                color = colors.secondary,
                onClick = onCancel
            )
            MonoActionText(
                label = "save",
                tag = "user_name_save",
                color = colors.primary,
                onClick = { onSave(nameInput.trim(), titleInput.trim()) }
            )
        }
    }
}

@Composable
internal fun SettingsSubHeader(
    title: String,
    onBack: () -> Unit
) {
    val colors = JarvisTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = StatusMonoStyle,
            color = colors.secondary
        )
        MonoActionText(
            label = "back",
            tag = "subview_back",
            color = colors.secondary,
            onClick = onBack
        )
    }
}

@Composable
private fun MonoActionText(
    label: String,
    tag: String,
    color: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 12.dp)
            .testTag(tag),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = StatusMonoStyle,
            color = color
        )
    }
}

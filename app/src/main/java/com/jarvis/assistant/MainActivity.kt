package com.jarvis.assistant

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jarvis.assistant.service.JarvisController
import com.jarvis.assistant.service.JarvisForegroundService
import com.jarvis.assistant.ui.home.HomeScreen
import com.jarvis.assistant.ui.settings.SettingsScreen
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.StatusMonoStyle

private enum class AppPage {
    HOME,
    SETTINGS
}

class MainActivity : ComponentActivity() {

    private lateinit var controller: JarvisController

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        syncForegroundService()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        controller = JarvisController.get(this)
        requestStartupPermissions()

        setContent {
            val uiState by controller.uiState.collectAsStateWithLifecycle()
            var currentPage by remember { mutableStateOf(AppPage.HOME) }
            var showBatteryPrompt by remember {
                mutableStateOf(
                    !uiState.settings.batteryPromptShown && !isIgnoringBatteryOptimizations()
                )
            }

            val showNamePrompt = !uiState.settings.namePromptShown && uiState.settings.userName.isBlank()

            JarvisTheme(isDark = uiState.settings.isDarkTheme) {
                Box(modifier = Modifier.fillMaxSize()) {
                    AnimatedContent(
                        targetState = currentPage,
                        transitionSpec = {
                            fadeIn(tween(220)) togetherWith fadeOut(tween(180))
                        },
                        label = "root_page_fade"
                    ) { page ->
                        when (page) {
                            AppPage.HOME -> {
                                HomeScreen(
                                    uiState = uiState,
                                    onOpenSettings = { currentPage = AppPage.SETTINGS },
                                    onLongPressStatus = { controller.toggleDebugRow() },
                                    onSelectDebugState = { controller.setDebugStateOverride(it) },
                                    onDebugAudioChange = { controller.setDebugAudioLevel(it) },
                                    onToggleDebugPulse = { controller.toggleDebugPulse() },
                                    onSubmitPin = { pin -> controller.submitPinChallenge(pin) },
                                    onCancelPin = { controller.cancelPinChallenge() }
                                )
                            }
                            AppPage.SETTINGS -> {
                                SettingsScreen(
                                    uiState = uiState,
                                    currentApiKey = controller.prefs.getApiKey(),
                                    previewPlayer = controller.voicePreviewPlayer,
                                    onSaveUserProfile = { name, title -> controller.setUserProfile(name, title) },
                                    onSaveApiKey = { key -> controller.prefs.setApiKey(key) },
                                    onSelectVoice = { voice -> controller.prefs.setVoiceName(voice) },
                                    onToggleWakeWord = { enabled ->
                                        controller.setWakeWordEnabled(enabled)
                                        syncForegroundService()
                                    },
                                    onToggleTheme = { isDark -> controller.setDarkTheme(isDark) },
                                    onToggleVoiceAuth = { enabled -> controller.setVoiceAuthEnabled(enabled) },
                                    onVoiceSensitivityChange = { value -> controller.setVoiceAuthSensitivity(value) },
                                    onCaptureVoiceSample = { callback -> controller.startVoiceSampleCapture(callback) },
                                    onCompleteVoiceEnrollment = { samples, pin ->
                                        controller.completeVoiceEnrollment(samples, pin)
                                    },
                                    onTestVoiceMatch = { callback -> controller.testVoiceMatch(callback) },
                                    onClearVoiceAuth = { controller.clearVoiceAuth() },
                                    onToggleFocusMode = { enabled -> controller.setFocusModeEnabled(enabled) },
                                    onRefreshTermuxDiagnostics = { controller.refreshTermuxDiagnostics() },
                                    onTestTermuxConnection = { controller.testTermuxConnection() },
                                    onSubmitTermuxCommand = { cmd -> controller.submitTermuxCommand(cmd) },
                                    onConfirmTermuxPending = { controller.confirmTermuxPending() },
                                    onDismissTermuxPending = { controller.dismissTermuxPending() },
                                    onCycleTermuxMode = { controller.cycleTermuxMode() },
                                    onClearTermuxHistory = { controller.clearTermuxHistory() },
                                    onOpenTermuxApp = { controller.openTermuxApp() },
                                    onBack = { currentPage = AppPage.HOME }
                                )
                            }
                        }
                    }

                    if (showNamePrompt) {
                        NamePromptOverlay(
                            onSave = { name, title ->
                                controller.setUserProfile(name, title)
                            },
                            onDismiss = {
                                controller.markNamePromptShown()
                            }
                        )
                    } else if (showBatteryPrompt) {
                        BatteryExemptionOverlay(
                            onOpenBatterySettings = {
                                controller.prefs.markBatteryPromptShown()
                                showBatteryPrompt = false
                                runCatching {
                                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                                }
                            },
                            onDismiss = {
                                controller.prefs.markBatteryPromptShown()
                                showBatteryPrompt = false
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        controller.refreshAccessibilityStatus()
        syncForegroundService()
    }

    private fun requestStartupPermissions() {
        val needed = ArrayList<String>(2)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        } else {
            syncForegroundService()
        }
    }

    private fun syncForegroundService() {
        val wakeEnabled = controller.prefs.isWakeWordEnabled()
        val hasMic = controller.hasMicPermission()
        if (wakeEnabled && hasMic) {
            JarvisForegroundService.start(this)
        } else if (!wakeEnabled) {
            JarvisForegroundService.stop(this)
        }
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }
}

@Composable
private fun NamePromptOverlay(
    onSave: (String, String) -> Unit,
    onDismiss: () -> Unit
) {
    BackHandler(onBack = onDismiss)

    val colors = JarvisTheme.colors
    val hairline = with(LocalDensity.current) { 1.toDp() }
    var nameInput by remember { mutableStateOf("") }
    var titleInput by remember { mutableStateOf("") }
    var errorHint by remember { mutableStateOf<String?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background.copy(alpha = 0.96f))
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 420.dp)
                .fillMaxWidth()
        ) {
            HorizontalDivider(thickness = hairline, color = colors.divider)
            Spacer(modifier = Modifier.height(20.dp))
            Text(
                text = "welcome · jarvis",
                style = StatusMonoStyle,
                color = colors.secondary
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "What should Jarvis call you?",
                style = TextStyle(
                    fontFamily = FontFamily.SansSerif,
                    fontWeight = FontWeight.Light,
                    fontSize = 18.sp,
                    color = colors.primary
                )
            )
            Spacer(modifier = Modifier.height(20.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 10.dp)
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
                    onValueChange = {
                        nameInput = it.take(40)
                        errorHint = null
                    },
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
                        .testTag("startup_name_input")
                )
            }
            HorizontalDivider(thickness = hairline, color = colors.divider)

            Spacer(modifier = Modifier.height(16.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 10.dp)
            ) {
                if (titleInput.isEmpty()) {
                    Text(
                        text = "serious / focus title (optional)",
                        style = TextStyle(
                            fontFamily = FontFamily.SansSerif,
                            fontWeight = FontWeight.Light,
                            fontSize = 14.sp,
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
                        fontSize = 16.sp,
                        color = colors.primary
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("startup_title_input")
                )
            }
            HorizontalDivider(thickness = hairline, color = colors.divider)

            if (errorHint != null) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = errorHint!!,
                    style = StatusMonoStyle,
                    color = colors.primary
                )
            }

            Spacer(modifier = Modifier.height(24.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable(onClick = onDismiss)
                        .padding(vertical = 10.dp)
                        .testTag("startup_name_later")
                ) {
                    Text(
                        text = "later",
                        style = StatusMonoStyle,
                        color = colors.secondary
                    )
                }
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable {
                            val clean = nameInput.trim()
                            if (clean.isEmpty()) {
                                errorHint = "enter your name first"
                            } else {
                                onSave(clean, titleInput.trim())
                            }
                        }
                        .padding(vertical = 10.dp)
                        .testTag("startup_name_save")
                ) {
                    Text(
                        text = "save",
                        style = StatusMonoStyle,
                        color = colors.primary
                    )
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(thickness = hairline, color = colors.divider)
        }
    }
}

@Composable
private fun BatteryExemptionOverlay(
    onOpenBatterySettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = JarvisTheme.colors
    val hairline = with(LocalDensity.current) { 1.toDp() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background.copy(alpha = 0.94f))
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 420.dp)
                .fillMaxWidth()
        ) {
            HorizontalDivider(thickness = hairline, color = colors.divider)
            Spacer(modifier = Modifier.height(20.dp))
            Text(
                text = "background wake word",
                style = StatusMonoStyle,
                color = colors.secondary
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "Allow unrestricted battery usage so Jarvis can hear \"Hey Jarvis\" reliably with the screen off.",
                style = TextStyle(
                    fontFamily = FontFamily.SansSerif,
                    fontWeight = FontWeight.Light,
                    fontSize = 15.sp,
                    lineHeight = 22.sp,
                    color = colors.primary
                )
            )
            Spacer(modifier = Modifier.height(24.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable(onClick = onDismiss)
                        .padding(vertical = 10.dp)
                        .testTag("battery_prompt_later")
                ) {
                    Text(
                        text = "later",
                        style = StatusMonoStyle,
                        color = colors.secondary
                    )
                }
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable(onClick = onOpenBatterySettings)
                        .padding(vertical = 10.dp)
                        .testTag("battery_prompt_open")
                ) {
                    Text(
                        text = "open battery settings",
                        style = StatusMonoStyle,
                        color = colors.primary
                    )
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(thickness = hairline, color = colors.divider)
        }
    }
}

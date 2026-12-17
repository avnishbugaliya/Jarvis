package com.jarvis.assistant.ui.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.service.JarvisUiState
import com.jarvis.assistant.ui.orb.JarvisOrb
import com.jarvis.assistant.ui.orb.OrbState
import com.jarvis.assistant.ui.theme.JarvisTheme
import com.jarvis.assistant.ui.theme.StatusMonoStyle

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    uiState: JarvisUiState,
    onOpenSettings: () -> Unit,
    onLongPressStatus: () -> Unit,
    onSelectDebugState: (OrbState?) -> Unit,
    onDebugAudioChange: (Float) -> Unit,
    onToggleDebugPulse: () -> Unit,
    onSubmitPin: (String) -> Boolean,
    onCancelPin: () -> Unit
) {
    val colors = JarvisTheme.colors
    val hairline = with(LocalDensity.current) { 1.toDp() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 24.dp, vertical = 16.dp)
    ) {
        // Plain text link "settings" top-right (word only, no gear icon).
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .minimumInteractiveComponentSize()
                .clickable(
                    role = Role.Button,
                    onClick = onOpenSettings
                )
                .padding(horizontal = 8.dp, vertical = 12.dp)
                .testTag("settings_link"),
            contentAlignment = Alignment.CenterEnd
        ) {
            Text(
                text = "settings",
                style = StatusMonoStyle,
                color = colors.secondary
            )
        }

        // Centered 3D orb (visual-only) + single monospace status line beneath.
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .widthIn(max = 420.dp)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .size(280.dp)
                    .testTag("jarvis_orb_container"),
                contentAlignment = Alignment.Center
            ) {
                JarvisOrb(
                    state = uiState.effectiveOrbState,
                    audioLevel = uiState.effectiveAudioLevel,
                    pulseEnabled = uiState.debugPulseEnabled
                )
            }

            Spacer(modifier = Modifier.height(24.dp))

            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .combinedClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                        onLongClick = onLongPressStatus
                    )
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .testTag("status_line"),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = uiState.statusText,
                    style = StatusMonoStyle,
                    color = colors.secondary,
                    textAlign = TextAlign.Center
                )
            }

            AnimatedVisibility(
                visible = uiState.debugVisible,
                enter = fadeIn(tween(220)),
                exit = fadeOut(tween(180))
            ) {
                DebugStrip(
                    selectedState = uiState.debugStateOverride,
                    audioLevel = uiState.debugAudioLevel,
                    pulseEnabled = uiState.debugPulseEnabled,
                    hairline = hairline,
                    onSelectState = onSelectDebugState,
                    onAudioChange = onDebugAudioChange,
                    onTogglePulse = onToggleDebugPulse
                )
            }
        }

        AnimatedVisibility(
            visible = uiState.pinChallengeActive,
            enter = fadeIn(tween(220)),
            exit = fadeOut(tween(180))
        ) {
            PinChallengeOverlay(
                hint = uiState.pinChallengeHint,
                onSubmitPin = onSubmitPin,
                onCancel = onCancelPin
            )
        }
    }
}

@Composable
private fun PinChallengeOverlay(
    hint: String,
    onSubmitPin: (String) -> Boolean,
    onCancel: () -> Unit
) {
    val colors = JarvisTheme.colors
    val hairline = with(LocalDensity.current) { 1.toDp() }
    var entered by remember { mutableStateOf("") }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background.copy(alpha = 0.97f))
            .testTag("pin_challenge_overlay"),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 320.dp)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = hint,
                style = StatusMonoStyle,
                color = colors.secondary,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(28.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                for (i in 0 until 4) {
                    val filled = i < entered.length
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .background(
                                color = if (filled) colors.primary else colors.divider,
                                shape = CircleShape
                            )
                    )
                }
            }

            Spacer(modifier = Modifier.height(32.dp))
            HorizontalDivider(thickness = hairline, color = colors.divider)
            Spacer(modifier = Modifier.height(16.dp))

            val rows = listOf(
                listOf("1", "2", "3"),
                listOf("4", "5", "6"),
                listOf("7", "8", "9"),
                listOf("cancel", "0", "del")
            )

            rows.forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    row.forEach { key ->
                        Box(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .width(84.dp)
                                .clickable(role = Role.Button) {
                                    when (key) {
                                        "cancel" -> {
                                            entered = ""
                                            onCancel()
                                        }
                                        "del" -> {
                                            if (entered.isNotEmpty()) {
                                                entered = entered.dropLast(1)
                                            }
                                        }
                                        else -> {
                                            if (entered.length < 4) {
                                                val next = entered + key
                                                if (next.length == 4) {
                                                    val ok = onSubmitPin(next)
                                                    entered = if (ok) "" else ""
                                                } else {
                                                    entered = next
                                                }
                                            }
                                        }
                                    }
                                }
                                .padding(vertical = 16.dp)
                                .testTag("pin_key_$key"),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = key,
                                style = if (key.length == 1) {
                                    TextStyle(
                                        fontFamily = FontFamily.SansSerif,
                                        fontWeight = FontWeight.Light,
                                        fontSize = 24.sp,
                                        color = colors.primary
                                    )
                                } else {
                                    StatusMonoStyle.copy(color = colors.secondary)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DebugStrip(
    selectedState: OrbState?,
    audioLevel: Float,
    pulseEnabled: Boolean,
    hairline: androidx.compose.ui.unit.Dp,
    onSelectState: (OrbState?) -> Unit,
    onAudioChange: (Float) -> Unit,
    onTogglePulse: () -> Unit
) {
    val colors = JarvisTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 16.dp)
            .testTag("debug_strip"),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        HorizontalDivider(thickness = hairline, color = colors.divider)
        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            OrbState.entries.forEach { state ->
                val isSelected = selectedState == state
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable {
                            onSelectState(if (isSelected) null else state)
                        }
                        .padding(horizontal = 6.dp, vertical = 8.dp)
                        .testTag("debug_state_${state.label}"),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = state.label,
                        style = StatusMonoStyle,
                        color = if (isSelected) colors.primary else colors.secondary
                    )
                }
            }
        }

        Slider(
            value = audioLevel,
            onValueChange = onAudioChange,
            valueRange = 0f..1f,
            colors = SliderDefaults.colors(
                thumbColor = colors.primary,
                activeTrackColor = colors.primary,
                inactiveTrackColor = colors.divider
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .testTag("debug_audio_slider")
        )

        Box(
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .clickable(onClick = onTogglePulse)
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .testTag("debug_pulse_toggle"),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = if (pulseEnabled) "pulse:on" else "pulse:off",
                style = StatusMonoStyle,
                color = colors.primary
            )
        }
    }
}

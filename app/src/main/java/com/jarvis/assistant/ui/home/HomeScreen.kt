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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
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
    onToggleDebugPulse: () -> Unit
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

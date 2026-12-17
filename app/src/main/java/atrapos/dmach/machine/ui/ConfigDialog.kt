package atrapos.dmach.machine.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import atrapos.dmach.R
import atrapos.dmach.core.AppIcons
import atrapos.dmach.core.LightMediumLabel
import atrapos.dmach.core.PredictiveBackProgress
import atrapos.dmach.data.Steps
import atrapos.dmach.data.Swing
import atrapos.dmach.data.Tempo
import atrapos.dmach.data.TempoHold
import atrapos.dmach.settings.BooleanSetting
import atrapos.dmach.settings.Settings
import atrapos.dmach.theme.AppTheme

@Composable
fun ConfigDialog(
    configId: Int,
    tempo: Tempo,
    swing: Swing,
    steps: Steps,
    settings: Settings,
    onTempoChange: (Tempo) -> Unit,
    onSwingChange: (Swing) -> Unit,
    onStepsChange: (Steps) -> Unit,
    onSettingsChange: (BooleanSetting, Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onDismiss: () -> Unit
) {
    val surface = MaterialTheme.colorScheme.onSurface
    val primary = MaterialTheme.colorScheme.surfaceContainer
    val onPrimary = MaterialTheme.colorScheme.surfaceContainerHigh
    val shapeMedium = MaterialTheme.shapes.medium
    val paddingSmall = AppTheme.dimens.paddingSmall
    val paddingLarge = AppTheme.dimens.paddingLarge
    val configHeightSmall = AppTheme.dimens.configHeightSmall
    var showSettings by rememberSaveable { mutableStateOf(false) }
    val navigateBack: () -> Unit = {
        if (showSettings) showSettings = false else onDismiss()
    }

    Dialog(
        properties = DialogProperties(
            dismissOnBackPress = !showSettings,
            usePlatformDefaultWidth = showSettings
        ),
        onDismissRequest = onDismiss
    ) {
        var backProgress by remember { mutableFloatStateOf(0f) }
        PredictiveBackProgress(
            onProgress = { backProgress = it },
            onBack = navigateBack
        )

        Column(
            modifier = modifier
                .scale((1f - backProgress).coerceAtLeast(0.85f))
                .background(
                    color = primary,
                    shape = shapeMedium
                )
                .widthIn(min = 320.dp)
                .width(IntrinsicSize.Max)
                .verticalScroll(rememberScrollState())
                .padding(paddingSmall),
            verticalArrangement = Arrangement.spacedBy(paddingSmall)
        ) {
            if (showSettings) {
                Row(
                    modifier = Modifier
                        .background(
                            color = onPrimary,
                            shape = shapeMedium
                        )
                        .fillMaxWidth()
                        .height(configHeightSmall)
                        .clickable(onClick = navigateBack)
                        .padding(horizontal = paddingLarge),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Icon(
                        imageVector = AppIcons.chevronLeft,
                        contentDescription = null,
                        tint = surface,
                        modifier = Modifier.size(24.dp)
                    )
                    LightMediumLabel(stringResource(R.string.back))
                }
                ConfigCheckbox(
                    text = stringResource(R.string.four_note_synth),
                    checked = settings.fourNoteSynth,
                    onCheckedChange = { onSettingsChange(BooleanSetting.FOUR_NOTE_SYNTH, it) }
                )
                ConfigCheckbox(
                    text = stringResource(R.string.audiofocus),
                    checked = settings.ignoreAudioFocus,
                    onCheckedChange = { checked ->
                        onSettingsChange(BooleanSetting.IGNORE_AUDIO_FOCUS, checked)
                    }
                )
                ConfigCheckbox(
                    text = stringResource(R.string.sequencer_setting),
                    checked = settings.sequenceEnabled,
                    onCheckedChange = { checked ->
                        onSettingsChange(BooleanSetting.SEQUENCE_ENABLED, checked)
                    }
                )
                ConfigCheckbox(
                    text = stringResource(R.string.sound_setting),
                    checked = settings.soundEnabled,
                    onCheckedChange = { checked ->
                        onSettingsChange(BooleanSetting.SOUND_ENABLED, checked)
                    }
                )
                ConfigCheckbox(
                    text = stringResource(R.string.pan_setting),
                    checked = settings.panEnabled,
                    onCheckedChange = { checked ->
                        onSettingsChange(BooleanSetting.PAN_ENABLED, checked)
                    }
                )
            } else {
                ConfigValue(
                    configId = configId,
                    label = R.string.bpm,
                    configValue = tempo.value,
                    minValue = 1,
                    maxValue = 1000,
                    holdStep = TempoHold::step,
                    onValueChange = { value -> onTempoChange(Tempo(value)) }
                )
                ConfigValue(
                    configId = configId,
                    label = R.string.swing,
                    configValue = swing.value,
                    minValue = 0,
                    maxValue = 50,
                    onValueChange = { value -> onSwingChange(Swing(value)) }
                )
                ConfigValue(
                    configId = configId,
                    label = R.string.steps,
                    configValue = steps.value,
                    minValue = 8,
                    maxValue = 64,
                    onValueChange = { value -> onStepsChange(Steps(value)) }
                )
                Row(
                    modifier = Modifier
                        .background(
                            color = onPrimary,
                            shape = shapeMedium
                        )
                        .fillMaxWidth()
                        .height(configHeightSmall)
                        .clickable(onClick = { showSettings = true })
                        .padding(horizontal = paddingLarge),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    LightMediumLabel(stringResource(R.string.more_settings))
                    Icon(
                        imageVector = AppIcons.chevronRight,
                        contentDescription = null,
                        tint = surface,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        }
    }
}

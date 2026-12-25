package atrapos.dmach.machine.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import atrapos.dmach.R
import atrapos.dmach.core.AppIcons
import atrapos.dmach.core.PredictiveBackProgress
import atrapos.dmach.machine.state.DraftAction
import atrapos.dmach.settings.BooleanSetting
import atrapos.dmach.settings.Settings

@Composable
internal fun TimingDialog(
    configId: Int,
    tempo: Int,
    swing: Int,
    steps: Int,
    onAction: (DraftAction, Long?) -> Unit,
    onDismiss: () -> Unit
) {
    MenuDialog(stringResource(R.string.pattern_timing), onDismiss) {
        ConfigValue(configId, TimingControl.STEPS, steps, onAction)
        ConfigValue(configId, TimingControl.BPM, tempo, onAction)
        ConfigValue(configId, TimingControl.SWING, swing, onAction)
    }
}

@Composable
internal fun SettingsDialog(
    settings: Settings,
    onChange: (BooleanSetting, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val settingsWidth = 264.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
    MenuDialog(stringResource(R.string.menu_settings), onDismiss, width = settingsWidth, showScrollbar = true) {
        ConfigCheckbox(stringResource(R.string.light_mode), settings.lightMode) {
            onChange(BooleanSetting.LIGHT_MODE, it)
        }
        SettingsGroup(stringResource(R.string.playback_settings))
        ConfigCheckbox(stringResource(R.string.four_note_synth), settings.fourNoteSynth) {
            onChange(BooleanSetting.FOUR_NOTE_SYNTH, it)
        }
        ConfigCheckbox(stringResource(R.string.audiofocus), settings.ignoreAudioFocus) {
            onChange(BooleanSetting.IGNORE_AUDIO_FOCUS, it)
        }
        SettingsGroup(stringResource(R.string.reset_scope))
        ConfigCheckbox(stringResource(R.string.sequencer_setting), settings.sequenceEnabled) {
            onChange(BooleanSetting.SEQUENCE_ENABLED, it)
        }
        ConfigCheckbox(stringResource(R.string.sound_setting), settings.soundEnabled) {
            onChange(BooleanSetting.SOUND_ENABLED, it)
        }
        ConfigCheckbox(stringResource(R.string.pan_setting), settings.panEnabled) {
            onChange(BooleanSetting.PAN_ENABLED, it)
        }
    }
}

@Composable
private fun SettingsGroup(label: String) {
    Text(
        label,
        Modifier.padding(start = 10.dp, top = 3.dp, bottom = 1.dp),
        color = LocalSequencerPalette.current.accent,
        fontFamily = sequencerFont,
        fontSize = 13.sp,
        lineHeight = 16.sp
    )
}

internal fun Modifier.menuFrame(palette: SequencerPalette): Modifier {
    val shape = RoundedCornerShape(6.dp)
    return clip(shape).background(palette.body).border(1.dp, palette.voiceOutline, shape)
}

@Composable
internal fun MenuDialog(
    title: String?,
    onDismiss: () -> Unit,
    compact: Boolean = false,
    dismissible: Boolean = true,
    width: Dp = if (compact) 340.dp else 460.dp,
    showScrollbar: Boolean = false,
    showCloseFooter: Boolean = true,
    content: @Composable () -> Unit
) {
    val palette = LocalSequencerPalette.current
    val properties = DialogProperties(
        dismissOnBackPress = dismissible,
        dismissOnClickOutside = dismissible,
        usePlatformDefaultWidth = false
    )
    Dialog(onDismissRequest = onDismiss, properties = properties) {
        var backProgress by remember { mutableFloatStateOf(0f) }
        PredictiveBackProgress(onProgress = { backProgress = it }, onBack = onDismiss, enabled = dismissible)
        FocusTheme {
            Column(
                Modifier.padding(6.dp).width(width)
                    .scale((1f - backProgress).coerceAtLeast(.85f)).menuFrame(palette)
            ) {
                if (title != null) {
                    MenuHeading(title, if (compact || !dismissible) null else onDismiss)
                }
                val scroll = rememberScrollState()
                val inset = if (compact) 10.dp else 6.dp
                Box(Modifier.weight(1f, fill = false).fillMaxWidth().padding(vertical = inset)) {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = inset).verticalScroll(scroll),
                        verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 2.dp)
                    ) {
                        content()
                    }
                    if (showScrollbar) {
                        MenuScrollbar(scroll, Modifier.matchParentSize().wrapContentWidth(Alignment.End))
                    }
                }
                if (showCloseFooter && !compact && dismissible) {
                    Box(Modifier.fillMaxWidth().background(palette.panel).padding(6.dp)) {
                        MenuAction(stringResource(R.string.close), onDismiss, Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}

@Composable
private fun MenuScrollbar(scroll: ScrollState, modifier: Modifier = Modifier) {
    val range = scroll.maxValue
    val viewport = scroll.viewportSize.toFloat()
    if (range == 0 || range == Int.MAX_VALUE || viewport <= 0f) return

    val accent = LocalSequencerPalette.current.accent
    val minThumb = with(LocalDensity.current) { 24.dp.toPx() }
    val thumb = (viewport * viewport / (viewport + range)).coerceAtLeast(minOf(minThumb, viewport / 2))
    val travel = viewport - thumb
    val drag = rememberDraggableState { delta ->
        scroll.dispatchRawDelta(delta * range / travel)
    }
    // Keep the visible track in the menu padding and extend its hit area towards the rows.
    Canvas(
        modifier.width(16.dp).draggable(
            state = drag,
            orientation = Orientation.Vertical,
            onDragStarted = { scroll.stopScroll(MutatePriority.UserInput) }
        )
    ) {
        val inset = 3.dp.toPx()
        val x = if (layoutDirection == LayoutDirection.Ltr) size.width - inset else inset
        val top = travel * scroll.value / range
        val radius = minOf(inset, thumb) / 2
        drawLine(
            accent.copy(alpha = .18f),
            Offset(x, radius),
            Offset(x, size.height - radius),
            inset,
            StrokeCap.Round
        )
        drawLine(
            accent.copy(alpha = .85f),
            Offset(x, top + radius),
            Offset(x, top + thumb - radius),
            inset,
            StrokeCap.Round
        )
    }
}

@Composable
internal fun MenuHeading(title: String, onDismiss: (() -> Unit)? = null) {
    val palette = LocalSequencerPalette.current
    Row(
        Modifier.fillMaxWidth().background(palette.voice).heightIn(min = 40.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onDismiss != null) {
            Icon(
                AppIcons.chevronLeft,
                stringResource(R.string.back),
                Modifier.size(40.dp).clickable(role = Role.Button, onClick = onDismiss).padding(11.dp),
                tint = palette.selection
            )
        }
        Text(
            title,
            Modifier.weight(1f).padding(horizontal = if (onDismiss == null) 12.dp else 0.dp),
            color = palette.selection,
            fontFamily = sequencerFont,
            fontSize = 17.sp
        )
        if (onDismiss != null) {
            Icon(
                Icons.Filled.Close,
                stringResource(R.string.close),
                Modifier.size(40.dp).clickable(role = Role.Button, onClick = onDismiss).padding(11.dp),
                tint = palette.selection
            )
        }
    }
}

@Composable
internal fun ParameterChoice(label: String, active: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val palette = LocalSequencerPalette.current
    Text(
        label,
        Modifier.fillMaxWidth()
            .background(if (active) palette.voiceSelected else palette.panel)
            .semantics { selected = active }
            .clickable(enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        color = when {
            active -> palette.selection
            enabled -> palette.label
            else -> palette.voiceLabel.copy(alpha = .55f)
        },
        style = MaterialTheme.typography.bodySmall
    )
}

@Composable
internal fun MenuAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    enabled: Boolean = true
) {
    TextButton(
        text = text,
        selected = selected,
        onClick = onClick,
        modifier = modifier.heightIn(min = 38.dp),
        enabled = enabled,
        uppercase = false,
        maxLines = 2,
        textAlign = TextAlign.Center,
        textStyle = MaterialTheme.typography.bodyMedium
    )
}

@Composable
internal fun ConfirmChoice(
    text: String,
    option1Text: String,
    option2Text: String,
    onDismiss: () -> Unit,
    onOption1: () -> Unit,
    onOption2: () -> Unit,
    centered: Boolean = false
) {
    MenuDialog(null, onDismiss, compact = true, width = if (centered) 460.dp else 340.dp) {
        Text(
            text,
            if (centered) Modifier.fillMaxWidth() else Modifier.padding(6.dp),
            textAlign = if (centered) TextAlign.Center else TextAlign.Unspecified,
            style = MaterialTheme.typography.bodyMedium
        )
        Row(
            Modifier.fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally).width(320.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            MenuAction(option1Text, onOption1, Modifier.weight(1f))
            MenuAction(option2Text, onOption2, Modifier.weight(1f))
        }
    }
}

package atrapos.dmach.machine.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import atrapos.dmach.R
import atrapos.dmach.data.Pan
import atrapos.dmach.data.TrackSettings
import atrapos.dmach.machine.state.Action
import atrapos.dmach.machine.state.ChangePanAction
import atrapos.dmach.machine.state.TrackVolumeAction
import atrapos.dmach.machine.state.ViewState
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt

internal fun panLabel(value: Float): String {
    val distance = (abs(value - .5f) * 200).roundToInt()
    return if (value == .5f) "Center" else "$distance${if (value < .5f) "L" else "R"}"
}

internal fun volumeLabel(value: Float): String {
    val gain = TrackSettings.mixerGain(value)
    if (gain == 0f) return "−∞dB"
    val magnitude = (200 * abs(log10(gain))).roundToInt() / 10f
    return "${if (gain > 1f) {
        "+"
    } else if (gain < 1f) {
        "−"
    } else {
        ""
    }}${magnitude}dB"
}

@Composable
internal fun LiveMixerControls(
    channel: Int,
    state: ViewState,
    onAction: (Action) -> Unit,
    width: Dp,
    meter: LiveKnobMeterState
) {
    val volume = state.performance.tracks.getOrNull(channel)?.volume
    val pan = state.voicePans.getOrNull(channel)
    Row(Modifier.background(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.shapes.small)) {
        MixerKnob(
            controlId = channel,
            initialValue = volume ?: .5f,
            description = stringResource(R.string.description_volume),
            valueDescription = ::volumeLabel,
            enabled = volume != null,
            onTouch = meter::start,
            onChange = {
                meter.level = it
                onAction(TrackVolumeAction(channel, it))
            },
            iconSize = width,
            idleCaption = "Vol"
        )
        MixerKnob(
            controlId = channel,
            initialValue = pan?.value ?: .5f,
            description = stringResource(R.string.description_pan_hold),
            valueDescription = ::panLabel,
            enabled = pan != null,
            onTouch = meter::start,
            onChange = {
                meter.level = it
                onAction(ChangePanAction(Pan(it), channel))
            },
            iconSize = width,
            idleCaption = "Pan"
        )
    }
}

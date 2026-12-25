package atrapos.dmach.machine.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import atrapos.dmach.R
import atrapos.dmach.data.Steps
import atrapos.dmach.data.Swing
import atrapos.dmach.data.Tempo
import atrapos.dmach.machine.state.Action
import atrapos.dmach.machine.state.ChangeStepsAction
import atrapos.dmach.machine.state.ChangeSwingAction
import atrapos.dmach.machine.state.ChangeTempoAction
import atrapos.dmach.machine.state.DraftAction
import atrapos.dmach.machine.state.FinishTempoAction
import kotlin.math.roundToInt

internal enum class TimingControl(
    val label: Int,
    val min: Int,
    val max: Int,
    val suffix: String = ""
) {
    STEPS(R.string.steps, 8, 64),
    BPM(R.string.bpm, 1, Tempo.MAX),
    SWING(R.string.swing, 0, 50, "%");

    val scale = ControlScale(suffix) { min + it * (max - min) }
    fun position(value: Int) = (value - min).toFloat() / (max - min)
    fun value(position: Float) = (min + position * (max - min)).roundToInt().coerceIn(min, max)

    fun edit(value: Int): DraftAction = when (this) {
        STEPS -> ChangeStepsAction(Steps(value))
        BPM -> ChangeTempoAction(Tempo.bounded(value))
        SWING -> ChangeSwingAction(Swing(value))
    }
}

internal class TimingDrag {
    var control by mutableStateOf<TimingControl?>(null)
        private set
    var value by mutableIntStateOf(0)
        private set

    fun start(target: TimingControl, position: Float) {
        if (control != null) return
        value = target.value(position)
        control = target
    }

    fun move(target: TimingControl, position: Float, onAction: (Action) -> Unit) {
        if (control != target) return
        val next = target.value(position)
        if (next != value) {
            value = next
            onAction(target.edit(next))
        }
    }

    fun finish(target: TimingControl) {
        if (control == target) control = null
    }
}

@Composable
internal fun TimingColumn(
    control: TimingControl,
    value: Int,
    width: Dp,
    travelPx: Float,
    drag: TimingDrag,
    onAction: (Action) -> Unit,
    onOpenTiming: () -> Unit
) {
    val palette = LocalSequencerPalette.current
    val label = stringResource(control.label).uppercase()
    Column(
        Modifier.width(width).fillMaxHeight()
            .clickable(role = Role.Button, onClick = onOpenTiming)
            .relativeDrag(
                control,
                control.position(value),
                travelPx = travelPx,
                onStart = { drag.start(control, it) },
                onChange = { drag.move(control, it, onAction) },
                onEnd = {
                    if (control == TimingControl.BPM && drag.control == control) onAction(FinishTempoAction)
                    drag.finish(control)
                }
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(label, color = palette.label, fontFamily = sequencerFont, fontSize = 11.sp, maxLines = 1)
        Text(
            "$value${control.suffix}",
            color = palette.accent,
            fontFamily = sequencerFont,
            fontSize = 16.sp,
            maxLines = 1
        )
    }
}

@Composable
internal fun TimingSlider(drag: TimingDrag, modifier: Modifier = Modifier) {
    val palette = LocalSequencerPalette.current
    val target = drag.control ?: return
    Box(
        modifier.background(palette.panel)
            .pointerInput(Unit) { detectTapGestures {} }
            .drawBehind {
                drawRect(palette.depressed, size = Size(size.width * target.position(drag.value), size.height))
            },
        contentAlignment = Alignment.Center
    ) {
        Text(
            "${stringResource(target.label).uppercase()}  ${drag.value}${target.suffix}",
            color = palette.label,
            fontFamily = sequencerFont,
            fontSize = 20.sp
        )
    }
}

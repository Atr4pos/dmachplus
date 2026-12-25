package atrapos.dmach.machine.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import atrapos.dmach.R
import atrapos.dmach.data.BassControls
import atrapos.dmach.data.LfoDestinations
import atrapos.dmach.data.LivePadAssignment
import atrapos.dmach.data.Position
import atrapos.dmach.data.SynthControls
import atrapos.dmach.machine.state.AssignLivePadAction
import atrapos.dmach.machine.state.ViewState
import atrapos.dmach.playback.NativeSequencer
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.toPersistentMap

private val compactPadGroups = mapOf(
    "OSC 1" to "Osc1",
    "OSC 2" to "Osc2",
    "OSC 3" to "Osc3",
    "Filter 1" to "Flt1",
    "Filter 2" to "Flt2",
    "Filter" to "Flt"
)

private val compactPadNames = mapOf(
    "Band-pass Q" to "BP Q",
    "Body Attack" to "Body Atk",
    "Body Decay" to "Body Dec",
    "Env mod" to "Env Amt",
    "Filter Start" to "Flt Start",
    "Frequency Ratio" to "Freq Ratio",
    "Noise Level" to "Noise Lvl",
    "Octave" to "Oct",
    "Oscillator Mix" to "Osc Mix",
    "Release" to "Rel",
    "Resonance" to "Res",
    "Sustain" to "Sus",
    "Vel > filter" to "Vel→Flt",
    "Waveshape" to "Shape",
    "Wavefold" to "Fold"
)

private class PadParameterName(
    name: String,
    group: String = ""
) {
    val full = if (group.isEmpty()) name else "$group $name"
    private val prefix = if (group.isEmpty()) "" else "${compactPadGroups[group] ?: group} "
    val compact = prefix + (compactPadNames[name] ?: name)
}

// OSC pulse width, oscillator/sub levels, velocity to amp, filter type, key tracking, drive and ADSR, amp sustain and release,
// trigger and glide modes, note priority, allocation, voice count and output mode.
private val excludedBassPadIds = setOf(6, 7, 11, 14, 16, 17, 18, 20, 21, 22, 23, 26, 27, 28, 30, 31, 34, 48, 49, 53)

private val bassAxes = BassControls.pages.flatMap { (_, controls) ->
    controls.mapNotNull { control ->
        if (control.id in excludedBassPadIds) return@mapNotNull null
        val group = when (control.id) {
            1, 2, 3 -> "Filter"
            4, 5 -> "OSC 1"
            in 8..10 -> "OSC 2"
            12, 13 -> "Sub"
            24, 25, 44 -> "Amp"
            else -> ""
        }
        val name = if (control.id == 15) "Noise Level" else control.label
        control.id to PadParameterName(name, group)
    }
}.toMap()

private val excludedPolyOscPadOffsets = setOf(2, 3, 4, 10) // Fine, Level, Pulse width and Source.
private val excludedPolyFilterPadIds = setOf(
    SynthControls.FILTER2_TYPE,
    SynthControls.FILTER2_DRIVE,
    SynthControls.FILTER2_TRACK,
    SynthControls.FILTER_ROUTING,
    SynthControls.FILTER1_SATURATION
)

private val polyAxes = SynthControls.parameters.mapIndexedNotNull { id, control ->
    if (id in 8..9) return@mapIndexedNotNull null // OSC 1 has no modulation source for FM or Ring.
    if (control.kind == "switch") return@mapIndexedNotNull null
    if (id == SynthControls.GAIN + 1) return@mapIndexedNotNull null // Reserved Gate slot.
    if (id in excludedPolyFilterPadIds) return@mapIndexedNotNull null
    // Skip amp sustain and release, the four filter-envelope stages, and output gain.
    if (id in (SynthControls.AMP + 2)..SynthControls.GAIN) return@mapIndexedNotNull null
    if (id < SynthControls.FILTER && id % SynthControls.OSC_SIZE in excludedPolyOscPadOffsets) {
        return@mapIndexedNotNull null
    }
    val group = when (id) {
        in 0 until SynthControls.FILTER -> "OSC ${id / SynthControls.OSC_SIZE + 1}"
        in SynthControls.FILTER until SynthControls.AMP -> "Filter ${(id - SynthControls.FILTER) / 3 + 1}"
        in SynthControls.AMP until SynthControls.ENVELOPE -> "Amp"
        else -> ""
    }
    id to PadParameterName(control.label, group)
}.toMap()

private data class PadParameter(
    val name: PadParameterName,
    val value: Float
)

@Composable
internal fun LiveVoicePads(
    state: ViewState,
    channel: Int,
    onAssign: (AssignLivePadAction) -> Unit,
    modifier: Modifier = Modifier
) {
    val drums = state.voiceSettings.getOrNull(channel).orEmpty()
    val parameters: ImmutableMap<Int, PadParameter> = when (channel) {
        6 -> {
            val values = state.performance.bass.values
            remember(values) {
                bassAxes.mapValues { (id, name) ->
                    PadParameter(name, values.getOrElse(id) { BassControls.defaults[id] })
                }.toPersistentMap()
            }
        }
        7 -> {
            val values = state.performance.synth.values
            remember(values) {
                polyAxes.mapValues { (id, name) ->
                    PadParameter(name, values.getOrElse(id) { SynthControls.parameters[id].default })
                }.toPersistentMap()
            }
        }
        else -> remember(channel, drums) {
            val names = LfoDestinations.voiceTargets[channel].toMap()
            buildMap {
                drums.forEach { setting ->
                    val horizontal = names[setting.hIndex] ?: setting.hText
                    val vertical = names[setting.vIndex] ?: setting.vText
                    putIfAbsent(setting.hIndex, PadParameter(PadParameterName(horizontal), setting.x))
                    putIfAbsent(setting.vIndex, PadParameter(PadParameterName(vertical), setting.y))
                }
            }.toPersistentMap()
        }
    }
    if (parameters.isEmpty()) return

    val assignments = state.performance.tracks[channel].livePads
    val selectParam = stringResource(R.string.live_select_param)
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.small
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(2) { pad ->
            val defaults = when (channel) {
                6 -> if (pad == 0) LivePadAssignment(1, 2) else LivePadAssignment(24, 25)
                7 -> if (pad == 0) LivePadAssignment(33, 34) else LivePadAssignment(36, 37)
                else -> drums.getOrElse(pad) { drums.last() }.let { LivePadAssignment(it.hIndex, it.vIndex) }
            }
            val stored = assignments[pad]
            val (selectedX, selectedY) = stored ?: defaults
            val axisX = selectedX.takeIf { it in parameters }
                ?: defaults.x.takeIf { channel < 6 && it in parameters }
                ?: parameters.keys.first()
            // Null deliberately clears Y when X takes its destination. Only repair obsolete IDs.
            val axisY = selectedY?.takeIf { it != axisX && it in parameters }
                ?: if (channel < 6 && selectedY != null) {
                    defaults.y?.takeIf { it != axisX && it in parameters }
                        ?: parameters.keys.firstOrNull { it != axisX }
                } else {
                    null
                }
            val x = parameters.getValue(axisX)
            val y = axisY?.let(parameters::getValue)

            fun assign(horizontal: Boolean, id: Int) {
                val displayed = LivePadAssignment(axisX, axisY)
                onAssign(AssignLivePadAction(state.presetKey, channel, pad, horizontal, id, displayed, stored))
            }

            Column(
                Modifier.weight(1f).fillMaxWidth().background(colors.surfaceContainerHigh, shape)
                    .border(1.dp, colors.outlineVariant, shape).padding(2.dp)
            ) {
                key(state.presetKey, channel, pad) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        PadParameterMenu(
                            selectedId = axisX,
                            axisPrefix = "X: ",
                            prompt = selectParam,
                            axisLabel = stringResource(R.string.live_select_x_param),
                            parameters = parameters,
                            onSelect = { id -> assign(horizontal = true, id = id) },
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(1.dp).height(10.dp).background(colors.outlineVariant))
                        PadParameterMenu(
                            selectedId = axisY,
                            axisPrefix = "Y: ",
                            prompt = selectParam,
                            axisLabel = stringResource(R.string.live_select_y_param),
                            parameters = parameters,
                            excluded = axisX,
                            onSelect = { id -> assign(horizontal = false, id = id) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                val position = y?.let { Position(x.value, it.value) }
                key(channel, pad, axisX, axisY, state.presetKey) {
                    var held by remember { mutableStateOf(false) }
                    var releasePosition by remember(position) { mutableStateOf<Position?>(null) }
                    var gestureId by remember { mutableIntStateOf(0) }
                    fun release() {
                        if (!held) return
                        releasePosition = NativeSequencer.livePad(pad, -1, 0, 0, 0f, 0f)?.let {
                            Position(it[0], it[1])
                        }
                        held = false
                        // Reset the local touch marker even when two releases yield identical values.
                        gestureId++
                    }
                    LifecycleResumeEffect(Unit) { onPauseOrDispose { release() } }
                    PadCircle(
                        settingId = gestureId,
                        position = if (held) null else releasePosition ?: position,
                        modifier = Modifier.weight(1f).fillMaxWidth().background(colors.surface, shape),
                        circleScale = .55f,
                        precisionControl = false,
                        onPrecisionChange = {},
                        crosshairs = true,
                        onTouchEnd = ::release,
                        onPositionChange = { next ->
                            if (axisY != null) {
                                NativeSequencer.livePad(pad, channel, axisX, axisY, next.x, next.y)
                                held = true
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun PadParameterMenu(
    selectedId: Int?,
    axisPrefix: String,
    prompt: String,
    axisLabel: String,
    parameters: ImmutableMap<Int, PadParameter>,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    excluded: Int? = null
) {
    var expanded by remember { mutableStateOf(false) }
    val palette = LocalSequencerPalette.current
    val name = selectedId?.let { parameters[it]?.name }
    Box(modifier) {
        Box(
            Modifier.fillMaxWidth()
                .clickable(onClickLabel = axisLabel, role = Role.Button) { expanded = true }
                .semantics { contentDescription = name?.full ?: axisLabel }
                .padding(horizontal = 2.dp),
            contentAlignment = Alignment.Center
        ) {
            BasicText(
                "$axisPrefix${name?.compact ?: stringResource(R.string.live_select_param_short)}",
                Modifier.clearAndSetSemantics {},
                style = LocalTextStyle.current.copy(color = LocalContentColor.current, lineHeight = 14.sp),
                autoSize = TextAutoSize.StepBased(minFontSize = 6.sp, maxFontSize = 10.sp, stepSize = .25.sp),
                softWrap = false,
                maxLines = 1,
                overflow = TextOverflow.Clip
            )
        }
        DropdownMenu(
            expanded,
            { expanded = false },
            Modifier.width(184.dp),
            shape = MaterialTheme.shapes.small,
            border = BorderStroke(1.dp, palette.voiceOutline),
            containerColor = palette.panel
        ) {
            Text(
                prompt,
                Modifier.fillMaxWidth().background(palette.voice).padding(horizontal = 12.dp, vertical = 6.dp),
                color = palette.accent,
                style = MaterialTheme.typography.labelMedium
            )
            parameters.forEach { (id, parameter) ->
                if (id != excluded) {
                    ParameterChoice(parameter.name.full, id == selectedId) {
                        onSelect(id)
                        expanded = false
                    }
                }
            }
        }
    }
}

package atrapos.dmach.machine.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import atrapos.dmach.data.Effects
import atrapos.dmach.data.FocusEffect
import atrapos.dmach.machine.state.Action
import atrapos.dmach.machine.state.ChangeEffectsAction
import atrapos.dmach.machine.state.ViewState
import kotlin.math.roundToInt

// IDs follow Effects.withParameter, independently of the visible row order.
private data class FxDial(
    val id: Int,
    val label: String,
    val name: String = label
)

private enum class FxLayout(
    val title: String,
    val switchId: Int,
    val switchLabel: String,
    val rows: List<List<FxDial>>
) {
    REV(
        "REVERB",
        12,
        "INPUT DIFFUSION",
        listOf(
            listOf(
                FxDial(5, "SIZE"),
                FxDial(3, "DECAY", "Decay target"),
                FxDial(4, "PRE DLY", "Predelay"),
                FxDial(1, "DIFF", "Diffusion"),
                FxDial(0, "DAMP", "Damping"),
                FxDial(7, "RETURN")
            ),
            listOf(
                FxDial(2, "BAND", "Bandwidth"),
                FxDial(10, "IN CUT", "Input low-cut"),
                FxDial(11, "TAIL CUT", "Tail low-cut"),
                FxDial(6, "MOD", "Modulation"),
                FxDial(8, "SPEED", "Mod speed"),
                FxDial(9, "SHAPE", "Mod shape")
            )
        )
    ),
    DELAY(
        "DELAY",
        0,
        "BPM SYNC",
        listOf(
            listOf(FxDial(1, "TIME", "Base time"), FxDial(2, "FEEDBACK"), FxDial(6, "RETURN")),
            listOf(FxDial(3, "FREQUENCY"), FxDial(4, "RESONANCE"), FxDial(5, "FLUTTER"))
        )
    ),
    SAT(
        "SATURATION",
        2,
        "MASTER BYPASS",
        listOf(listOf(FxDial(0, "DRIVE"), FxDial(1, "MIX"), FxDial(3, "OUTPUT", "Output trim")))
    ),
    MODAL(
        "MODAL",
        0,
        "MODEL",
        listOf(
            listOf(FxDial(1, "TUNE"), FxDial(2, "BODY"), FxDial(4, "RETURN")),
            listOf(FxDial(5, "ECHO"), FxDial(3, "DECAY"))
        )
    )
}

private fun Effects.positions(effect: FocusEffect): List<Float> = when (effect) {
    FocusEffect.PLATEAU -> reverbParameters() + plateauControls.parameters()
    FocusEffect.DELAY -> delay
    FocusEffect.SAT -> saturation.parameters()
    FocusEffect.MODAL -> with(modal) {
        listOf(model.toFloat(), (pitch - 24) / 231f, body / 255f, decay, returnLevel, echo / 24f)
    }
}

private fun percent(value: Float) = "${(value * 100).roundToInt()}%"

private fun Effects.fxDisplay(effect: FocusEffect, tempo: Int, index: Int, value: Float): String = when (effect) {
    FocusEffect.PLATEAU, FocusEffect.DELAY -> effectReadout(this, tempo, effect == FocusEffect.PLATEAU, index, value)
    FocusEffect.SAT -> when (index) {
        0 -> "${(saturation.driveDb * 10).roundToInt() / 10f} dB"
        3 -> "${(saturation.outputTrimDb * 10).roundToInt() / 10f} dB"
        else -> percent(value)
    }
    FocusEffect.MODAL -> when (index) {
        1 -> modal.pitch.toString()
        2 -> modal.body.toString()
        5 -> when {
            modal.echo == 0 -> "0 · Off"
            modal.requestedEchoSeconds(tempo) > 8.0 -> "${modal.echo} · 8 s max"
            else -> "${modal.echo} · ${modalEchoBeats[modal.echo]} " + if (modal.echo <= 6) "beat" else "beats"
        }
        else -> percent(value)
    }
}

@Composable
internal fun FocusEffectsPanel(
    effect: FocusEffect,
    voice: Int,
    state: ViewState,
    onAction: (Action) -> Unit,
    modifier: Modifier = Modifier
) {
    val layout = when (effect) {
        FocusEffect.PLATEAU -> FxLayout.REV
        FocusEffect.DELAY -> FxLayout.DELAY
        FocusEffect.SAT -> FxLayout.SAT
        FocusEffect.MODAL -> FxLayout.MODAL
    }
    val palette = LocalSequencerPalette.current
    val shape = MaterialTheme.shapes.medium
    val frame = Modifier.background(palette.panel, shape).border(1.dp, palette.voiceOutline, shape)
    val effects = state.effects
    val positions = remember(effect, effects) { effects.positions(effect) }
    val defaults = remember(effect) { Effects().positions(effect) }
    val send = state.voiceSends.getOrNull(voice)?.get(effect) ?: 0f
    val bypassed = state.bypassedEffects and effect.bypassBit != 0
    val status = when {
        bypassed && effect == FocusEffect.SAT -> "MASTER + SENDS OFF"
        bypassed -> "BYPASSED"
        effect == FocusEffect.SAT && effects.saturation.bypassed -> "SENDS ACTIVE"
        else -> ""
    }
    fun change(id: Int, value: Float) = onAction(ChangeEffectsAction(effect, id, value, voice))

    Row(modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Column(
            Modifier.width(54.dp).fillMaxHeight().then(frame).padding(vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            FittedLabel("SEND", palette.label)
            VerticalParameter(
                send,
                "${ChannelName.entries[voice].name} ${effect.panel} send",
                { change(-1, it) },
                Modifier.weight(1f).fillMaxWidth(),
                resetValue = 0f
            )
            FittedLabel(percent(send), palette.accent)
        }
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                Modifier.fillMaxWidth().height(36.dp).then(frame).padding(start = 8.dp, end = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FittedLabel(layout.title, palette.label)
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    if (status.isNotEmpty()) FittedLabel(status, palette.selection)
                }
                val selected = positions[layout.switchId] >= .5f
                if (effect == FocusEffect.MODAL) {
                    for (model in 0..1) {
                        TextButton(
                            if (model == 0) "TUBE" else "STRING",
                            effects.modal.model == model,
                            { change(layout.switchId, model.toFloat()) },
                            Modifier.width(78.dp).fillMaxHeight(),
                            radioButton = true
                        )
                    }
                } else {
                    TextButton(
                        layout.switchLabel,
                        selected,
                        { change(layout.switchId, if (selected) 0f else 1f) },
                        Modifier.width(160.dp).fillMaxHeight()
                    ) { ink ->
                        FittedLabel(layout.switchLabel + if (selected) " ON" else " OFF", ink)
                    }
                }
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().then(frame), contentAlignment = Alignment.Center) {
                val columns = layout.rows.first().size
                val height = minOf(96.dp, maxHeight / layout.rows.size)
                val diameter = focusKnobDiameter(maxWidth / columns, height)
                Column {
                    for (row in layout.rows) {
                        Row(Modifier.fillMaxWidth().height(height)) {
                            for (dial in row) {
                                val id = dial.id
                                val intervals = when {
                                    effect == FocusEffect.DELAY && id == 1 && effects.delay[0] >= .5f ->
                                        Effects.divisions.size - 1
                                    effect == FocusEffect.MODAL && id == 5 -> 24
                                    effect == FocusEffect.MODAL && id == 1 -> 231
                                    effect == FocusEffect.MODAL && id == 2 -> 255
                                    else -> 0
                                }
                                val enabled = when {
                                    effect == FocusEffect.MODAL && id == 1 ->
                                        effects.modal.canEditPitch(state.performance.lfos)
                                    else -> true
                                }
                                val display = effects.fxDisplay(effect, state.tempo.value, id, positions[id])
                                FocusKnob(
                                    dial.name,
                                    dial.label,
                                    positions[id],
                                    diameter,
                                    defaults[id],
                                    { display },
                                    { change(id, it) },
                                    Modifier.weight(1f).fillMaxHeight(),
                                    intervals = intervals,
                                    enabled = enabled
                                )
                            }
                            if (row.size < columns) Spacer(Modifier.weight((columns - row.size).toFloat()))
                        }
                    }
                }
            }
        }
    }
}

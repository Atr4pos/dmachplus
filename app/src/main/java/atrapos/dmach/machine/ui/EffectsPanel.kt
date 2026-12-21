package atrapos.dmach.machine.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import atrapos.dmach.data.Effects
import atrapos.dmach.data.FocusEffect
import atrapos.dmach.machine.state.Action
import atrapos.dmach.machine.state.ChangeEffectsAction
import atrapos.dmach.machine.state.ViewState
import atrapos.dmach.machine.state.VoiceSends
import atrapos.dmach.theme.AppTheme
import kotlin.math.pow
import kotlin.math.roundToInt

private val effectRowHeight = 48.dp

private val modalEchoBeats = listOf(
    "", "¼", "⅓", "½", "⅔", "¾", "1", "1¼", "1⅓", "1½", "1⅔", "1¾", "2",
    "2¼", "2⅓", "2½", "2⅔", "2¾", "3", "3¼", "3⅓", "3½", "3⅔", "3¾", "4"
)

@Composable
internal fun EffectsPanel(
    effect: FocusEffect,
    voice: Int,
    state: ViewState,
    onAction: (Action) -> Unit,
    modifier: Modifier = Modifier
) {
    val panel = when (effect) {
        FocusEffect.MODAL, FocusEffect.SAT -> effect
        else -> null
    }
    key(panel) {
        EffectsColumn(modifier) {
            val effects = state.effects
            val tempo = state.tempo.value
            val voiceName = ChannelName.entries[voice].name
            val send = state.voiceSends.getOrElse(voice) { VoiceSends() }[effect]
            val onChange: (Int, Float) -> Unit = { parameter, value ->
                onAction(ChangeEffectsAction(effect, parameter, value, voice))
            }
            if (effect == FocusEffect.MODAL) {
                val controls = effects.modal
                Text(
                    "MODAL RESONATOR",
                    modifier = Modifier.padding(top = 4.dp),
                    color = MaterialTheme.colorScheme.secondary
                )
                EffectSlider("$voiceName send", send, "${(send * 100).roundToInt()}%", { onChange(-1, it) })
                EffectSlider(
                    "Return",
                    controls.returnLevel,
                    "${(controls.returnLevel * 100).roundToInt()}%",
                    { onChange(4, it) }
                )
                Text(
                    if (state.bypassedEffects and effect.bypassBit != 0) {
                        "MODAL bypassed · Changes apply on restore"
                    } else {
                        "Shared resonator settings"
                    },
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.labelSmall
                )
                Row(
                    modifier = Modifier.fillMaxWidth().height(effectRowHeight)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.shapes.small)
                        .padding(horizontal = AppTheme.dimens.paddingSmall),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(effectGap())
                ) {
                    Text("Model", Modifier.width(100.dp), style = MaterialTheme.typography.bodySmall)
                    TextButton(
                        "Tube",
                        controls.model == 0,
                        { onChange(0, 0f) },
                        Modifier.weight(1f).height(effectRowHeight),
                        uppercase = false
                    )
                    TextButton(
                        "String",
                        controls.model == 1,
                        { onChange(0, 1f) },
                        Modifier.weight(1f).height(effectRowHeight),
                        uppercase = false
                    )
                }
                val echo = controls.echo
                val unit = if (echo <= 6) "beat" else "beats"
                EffectSlider(
                    "Echo",
                    echo / 24f,
                    when {
                        echo == 0 -> "0 · Off"
                        controls.requestedEchoSeconds(tempo) > 8.0 -> "$echo · 8 s max"
                        else -> "$echo · ${modalEchoBeats[echo]} $unit"
                    },
                    { onChange(5, it) },
                    steps = 23,
                    activeTickColor = MaterialTheme.colorScheme.onSecondary,
                    inactiveTickColor = MaterialTheme.colorScheme.onSurface
                )
                EffectSlider(
                    "Tune",
                    (controls.pitch - 24) / 231f,
                    "Pitch ${controls.pitch}",
                    { onChange(1, it) },
                    enabled = controls.canEditPitch(state.performance.lfos)
                )
                EffectSlider("Body", controls.body / 255f, controls.body.toString(), { onChange(2, it) })
                EffectSlider(
                    "Decay",
                    controls.decay,
                    "${(controls.decay * 100).roundToInt()}%",
                    { onChange(3, it) }
                )
                return@EffectsColumn
            }
            if (effect == FocusEffect.SAT) {
                val controls = effects.saturation
                Text(
                    "SATURATION (ChowDSP)",
                    modifier = Modifier.padding(top = 4.dp),
                    color = MaterialTheme.colorScheme.secondary
                )
                EffectSlider("$voiceName send", send, "${(send * 100).roundToInt()}%", { onChange(-1, it) })
                Text(
                    if (state.bypassedEffects and effect.bypassBit != 0) {
                        "Sat bypassed · Master and sends off"
                    } else if (controls.bypassed) {
                        "Master bypassed · Sends still active"
                    } else {
                        "Shared master settings for all voices"
                    },
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.labelSmall
                )
                EffectSlider(
                    "Drive",
                    controls.drive,
                    "${(controls.driveDb * 10).roundToInt() / 10f} dB",
                    { onChange(0, it) }
                )
                EffectSlider(
                    "Mix",
                    controls.mix,
                    "${(controls.mix * 100).roundToInt()}%",
                    { onChange(1, it) }
                )
                EffectSlider(
                    "Output trim",
                    controls.outputTrim,
                    "${(controls.outputTrimDb * 10).roundToInt() / 10f} dB",
                    { onChange(3, it) }
                )
                EffectSwitch("Master bypass", controls.bypassed) { onChange(2, if (it) 1f else 0f) }
                return@EffectsColumn
            }
            val reverb = effect == FocusEffect.PLATEAU
            val values = if (reverb) {
                effects.reverbParameters() + effects.plateauControls.parameters()
            } else {
                effects.delay
            }
            val labels = if (reverb) {
                listOf(
                    "Damping", "Diffusion", "Bandwidth", "Decay target", "Predelay", "Size", "Modulation", "Return",
                    "Mod speed", "Mod shape", "Input low-cut", "Tail low-cut", "Input diffusion"
                )
            } else {
                listOf("BPM sync", "Base time", "Feedback", "Frequency", "Resonance", "Flutter", "Return")
            }
            Text(
                if (reverb) "REVERB (Plateau)" else "DELAY (TapeDelay2)",
                modifier = Modifier.padding(top = 4.dp),
                color = MaterialTheme.colorScheme.secondary
            )
            EffectSlider("$voiceName send", send, "${(send * 100).roundToInt()}%", { onChange(-1, it) })
            Text(
                when {
                    state.bypassedEffects and effect.bypassBit != 0 ->
                        "${if (reverb) "Rev" else "Delay"} bypassed · Changes apply on restore"
                    reverb -> "Shared Plateau settings"
                    else -> "Shared settings for all voices"
                },
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.labelSmall
            )
            val returnIndex = if (reverb) 7 else 6
            val returnValue = values[returnIndex]
            EffectSlider(
                labels[returnIndex],
                returnValue,
                "${(returnValue * 100).roundToInt()}%",
                { onChange(returnIndex, it) }
            )
            labels.forEachIndexed { index, label ->
                if (index == returnIndex) return@forEachIndexed
                val value = values[index]
                val display = when {
                    !reverb && index == 2 && value >= .97f -> "${(value * 1000).roundToInt() / 10f}% base · 97% max"
                    !reverb && index == 1 -> if (effects.delay[0] >= .5f) {
                        val division = Effects.divisions[effects.divisionIndex()].first
                        if (effects.delayMs(tempo) != effects.requestedDelayMs(tempo)) {
                            "$division → ${effects.delayMs(tempo).roundToInt()} ms"
                        } else {
                            division
                        }
                    } else {
                        "${effects.delayMs(tempo).roundToInt()} ms"
                    }
                    reverb && index == 3 -> "${(effects.reverbDecaySeconds() * 10).roundToInt() / 10f} s"
                    reverb && index == 4 -> "${(value * 200).roundToInt()} ms"
                    reverb && index == 8 -> "${(2.0.pow(4.0 * value - 2.0) * 100).roundToInt() / 100f}×"
                    reverb && index == 9 && value == .5f -> "Triangle"
                    reverb && index in 10..11 -> "${(20.0 * 100.0.pow(value.toDouble())).roundToInt()} Hz"
                    else -> "${(value * 100).roundToInt()}%"
                }
                if ((reverb && index == 12) || (!reverb && index == 0)) {
                    EffectSwitch(label, value >= .5f) { onChange(index, if (it) 1f else 0f) }
                } else {
                    EffectSlider(
                        label,
                        value,
                        display,
                        { onChange(index, it) },
                        steps = when {
                            !reverb && index == 1 && effects.delay[0] >= .5f -> Effects.divisions.size - 2
                            else -> 0
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun effectGap() = if (LocalFocusPalette.current == null) AppTheme.dimens.paddingSmall else 2.dp

@Composable
private fun EffectsColumn(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier = modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.shapes.small)
            .verticalScroll(rememberScrollState()).padding(AppTheme.dimens.paddingSmall),
        verticalArrangement = Arrangement.spacedBy(effectGap())
    ) { content() }
}

@Composable
private fun EffectSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = effectRowHeight)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.shapes.small)
            .toggleable(checked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = AppTheme.dimens.paddingSmall, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, Modifier.width(100.dp), style = MaterialTheme.typography.bodySmall)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            Switch(checked = checked, onCheckedChange = null)
        }
        Text(
            if (checked) "On" else "Off",
            Modifier.width(94.dp).padding(start = 8.dp),
            color = LocalFocusPalette.current?.accent ?: Color.Unspecified,
            style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
internal fun EffectSlider(
    label: String,
    value: Float,
    display: String,
    onChange: (Float) -> Unit,
    steps: Int = 0,
    activeTickColor: Color = Color.Unspecified,
    inactiveTickColor: Color = Color.Unspecified,
    enabled: Boolean = true,
    accessibilityLabel: String = label,
    onValueChangeFinished: (() -> Unit)? = null
) {
    val focus = LocalFocusPalette.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = effectRowHeight)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.shapes.small)
            .padding(horizontal = AppTheme.dimens.paddingSmall),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            label,
            Modifier.width(100.dp),
            color = MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.bodySmall
        )
        Slider(
            value = value,
            onValueChange = onChange,
            onValueChangeFinished = onValueChangeFinished,
            enabled = enabled,
            steps = steps,
            modifier = Modifier.weight(1f).semantics {
                contentDescription = accessibilityLabel
                stateDescription = display
            },
            colors = SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.secondary,
                activeTrackColor = focus?.accent ?: MaterialTheme.colorScheme.secondary,
                inactiveTrackColor = focus?.edge ?: MaterialTheme.colorScheme.onSurfaceVariant,
                activeTickColor = activeTickColor,
                inactiveTickColor = inactiveTickColor
            )
        )
        Text(
            display,
            Modifier.width(94.dp).padding(start = 8.dp),
            color = focus?.accent ?: MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.bodySmall
        )
    }
}

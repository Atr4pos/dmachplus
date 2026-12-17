package atrapos.dmach.machine.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import atrapos.dmach.data.BassControl
import atrapos.dmach.data.BassControls
import atrapos.dmach.data.BassPitch
import atrapos.dmach.data.BassSynth
import atrapos.dmach.data.Position
import atrapos.dmach.machine.state.Action
import atrapos.dmach.machine.state.BassGainAction
import atrapos.dmach.machine.state.BassParameterAction
import atrapos.dmach.machine.state.BassPerformanceAction
import atrapos.dmach.machine.state.BassTouchesAction
import atrapos.dmach.machine.state.SelectSettingAction
import atrapos.dmach.theme.AppTheme
import kotlin.math.roundToInt
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList

@Composable
fun BassPanel(
    bass: BassSynth,
    settingId: Int,
    position: Position?,
    onAction: (Action) -> Unit,
    modifier: Modifier = Modifier,
    debug: Boolean = false,
    menuHeight: Dp = 36.dp,
    page: Int = -1,
    source: Long = 0L,
    onPageChange: (Int) -> Unit = {}
) {
    var scroll by remember { mutableFloatStateOf(0f) }
    val firstNote = scroll.roundToInt().coerceIn(0, 35)
    val scrollStep = with(LocalDensity.current) { 16.dp.toPx() }
    var playPosition by remember(settingId) { mutableStateOf(position) }
    var gain by remember(settingId) { mutableFloatStateOf(position?.y ?: .8f) }
    val currentAction by rememberUpdatedState(onAction)
    var activeTouches by remember { mutableStateOf(emptyList<Position?>()) }
    fun releaseTouches() {
        if (activeTouches.isNotEmpty()) {
            activeTouches = emptyList()
            currentAction(BassTouchesAction(emptyList()))
        }
    }
    DisposableEffect(Unit) {
        currentAction(SelectSettingAction(0))
        // Initialize the legacy flags once. This panel never enables either one.
        currentAction(BassPerformanceAction(false, false))
        onDispose { releaseTouches() }
    }
    // Machine handles pause. A new fretboard or allocation must also drop pending touches.
    DisposableEffect(page, settingId, bass.values[31], bass.values[48], bass.values[49]) {
        onDispose { releaseTouches() }
    }
    val spacing = AppTheme.dimens.paddingSmall
    val menuTextStyle = MaterialTheme.typography.labelMedium
    Column(
        modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.shapes.small)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing / 4),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BassControls.pages.forEachIndexed { index, (label, _) ->
                if (label == "OSC1+2") return@forEachIndexed
                TextButton(
                    label,
                    selected = page == index,
                    onClick = { onPageChange(index) },
                    modifier = Modifier.weight(1f).height(menuHeight),
                    textStyle = menuTextStyle,
                    textAlign = TextAlign.Center
                )
            }
        }
        if (page == -1) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                ChaosPad(
                    settingId = settingId,
                    position = playPosition?.let { it.copy(x = BassPitch.toPadPosition(it.x)) },
                    horizontalText = "Pitch",
                    verticalText = "",
                    debug = debug,
                    voice = 6,
                    pad = 0,
                    quantizeBassPitch = true,
                    bassFirstNote = firstNote,
                    bottomLabelPadding = 56.dp,
                    onTouchesChange = { touches ->
                        if (touches.none { it != null }) {
                            releaseTouches()
                        } else {
                            // Vertical motion changes the marker only. Compare slots
                            // individually so a release and reuse still reach the engine.
                            if (touches.indices.any { touches[it]?.x != activeTouches.getOrNull(it)?.x }) {
                                activeTouches = touches
                                val stored = touches.map { it?.copy(x = BassPitch.toStoredPosition(it.x)) }
                                playPosition = stored.last { it != null }
                                currentAction(BassTouchesAction(stored))
                            } else {
                                touches.lastOrNull { it != null }?.let { playPosition = playPosition?.copy(y = it.y) }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                    onPositionChange = {}
                )
                Box(
                    Modifier.align(Alignment.BottomCenter)
                        .fillMaxWidth(.5f).height(56.dp)
                        .pointerInput(scrollStep) {
                            detectHorizontalDragGestures { change, amount ->
                                change.consume()
                                scroll = (scroll + amount / scrollStep).coerceIn(0f, 35f)
                            }
                        }
                )
            }
        } else {
            val (title, controls) = BassControls.pages[page]
            val groups = when (title) {
                "MIXER" -> {
                    val oscillatorControls = BassControls.pages.first { it.first == "OSC1+2" }.second
                    listOf(
                        "OSC 1" to listOf(
                            oscillatorControls[0],
                            controls[0].copy(label = "Level"),
                            oscillatorControls[1],
                            oscillatorControls[2],
                            controls[2].copy(label = "Sub")
                        ),
                        "OSC 2" to listOf(
                            oscillatorControls[3],
                            controls[1].copy(label = "Level"),
                            oscillatorControls[4],
                            oscillatorControls[5]
                        ),
                        "NOISE" to listOf(controls[3].copy(label = "Level"))
                    )
                }
                "ADSR" -> listOf(
                    "AMP" to controls.take(4),
                    "FILTER" to controls.subList(4, 8),
                    "VELOCITY" to controls.drop(8)
                )
                "AMP+SUB" -> listOf(
                    "SUB" to controls.take(5),
                    "AMP" to (controls.drop(5) + BassControl(-1, "Gain"))
                )
                "VOICES" -> listOf(
                    "ARTICULATION" to controls.take(4),
                    "VOICES" to controls.drop(4)
                )
                else -> listOf("FILTER" to controls)
            }
            val onChange: (BassControl, Float) -> Unit = { control, value ->
                if (control.id == -1) {
                    gain = value
                    onAction(BassGainAction(value))
                } else {
                    val steps = control.choices.size
                    val normalized = if (steps == 0) {
                        value
                    } else {
                        ((value * steps).toInt().coerceIn(0, steps - 1) + .5f) / steps
                    }
                    onAction(BassParameterAction(control.id, normalized))
                }
            }
            androidx.compose.runtime.key(source, page) {
                if (title == "FILTER") {
                    BassFilter(bass, controls.toPersistentList(), onChange, Modifier.weight(1f))
                } else {
                    BassFaders(
                        groups = groups.toPersistentList(),
                        bass = bass,
                        gain = gain,
                        onChange = onChange,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun BassFilter(
    bass: BassSynth,
    controls: ImmutableList<BassControl>,
    onChange: (BassControl, Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val spacing = AppTheme.dimens.paddingSmall
    val cutoff = controls.first { it.id == 1 }
    val resonance = controls.first { it.id == 2 }
    val bottomGap = with(LocalDensity.current) { 10.toDp() }.coerceAtLeast(4.dp)
    Row(modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(spacing)) {
        BassFaders(
            groups = persistentListOf(
                "FILTER" to listOf(controls.first { it.id == 16 }, controls.first { it.id == 18 })
            ),
            bass = bass,
            gain = .8f,
            onChange = onChange,
            modifier = Modifier.weight(.5f),
            showGroupHeaders = false,
            spacingScale = .5f
        )
        ChaosPad(
            settingId = cutoff.id,
            position = Position(bass.values[cutoff.id], bass.values[resonance.id]),
            horizontalText = "Cutoff",
            verticalText = "Resonance",
            debug = false,
            onPositionChange = {
                onChange(cutoff, it.x)
                onChange(resonance, it.y)
            },
            modifier = Modifier.weight(3f),
            circleScale = .625f,
            textStyle = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
            bottomLabelPadding = bottomGap,
            readoutText = "Cutoff: ${BassControls.display(cutoff, bass.values[cutoff.id])}" +
                "\nResonance: ${BassControls.display(resonance, bass.values[resonance.id])}"
        )
        BassFaders(
            groups = persistentListOf(
                "FILTER" to listOf(controls.first { it.id == 3 }, controls.first { it.id == 17 })
            ),
            bass = bass,
            gain = .8f,
            onChange = onChange,
            modifier = Modifier.weight(.5f),
            showGroupHeaders = false,
            spacingScale = .5f
        )
    }
}

@Composable
private fun BassFaders(
    groups: ImmutableList<Pair<String, List<BassControl>>>,
    bass: BassSynth,
    gain: Float,
    onChange: (BassControl, Float) -> Unit,
    modifier: Modifier = Modifier,
    showGroupHeaders: Boolean = true,
    spacingScale: Float = 1f
) {
    val spacing = AppTheme.dimens.paddingSmall * spacingScale
    val labelStyle = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp)
    val bottomGap = with(LocalDensity.current) { 10.toDp() }.coerceAtLeast(4.dp)
    BoxWithConstraints(modifier.fillMaxSize()) {
        val (headerHeight, valueHeight, footerHeight) = parameterFaderSpacing(maxHeight)
        val count = groups.sumOf { it.second.size }
        val groupWidth = (maxWidth - 1.dp * (groups.size - 1) - spacing * (groups.size - 1) * 2) / count
        val labels = remember(groups) {
            groups.flatMap { it.second }.associateWith(::bassFooterLabel)
        }
        val footerWidths = remember(groups, groupWidth, spacing) {
            groups.flatMap { (_, controls) ->
                val width = groupWidth - spacing * (controls.size - 1) / controls.size
                controls.filter { it.choices.isEmpty() }.map { labels.getValue(it) to width }
            }.toPersistentList()
        }
        val compactFooterHeight = parameterFooterHeight(footerWidths)
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(spacing)) {
            groups.forEachIndexed { index, (label, controls) ->
                if (index > 0) {
                    Box(Modifier.width(1.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outlineVariant))
                }
                Column(Modifier.weight(controls.size.toFloat()).fillMaxHeight()) {
                    if (showGroupHeaders) {
                        Text(
                            label,
                            Modifier.fillMaxWidth().height(headerHeight),
                            style = labelStyle,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    } else {
                        Spacer(Modifier.height(headerHeight))
                    }
                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(spacing)) {
                        controls.forEach { control ->
                            val value = if (control.id == -1) gain else bass.values[control.id]
                            val steps = control.choices.size
                            val sliderValue = if (steps == 0) {
                                value
                            } else {
                                ((value * steps).toInt().coerceIn(0, steps - 1) + .5f) / steps
                            }
                            Column(
                                Modifier.weight(1f).fillMaxHeight(),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Box(
                                    Modifier.fillMaxWidth().height(valueHeight),
                                    contentAlignment = Alignment.BottomCenter
                                ) {
                                    Text(
                                        BassControls.display(control, value),
                                        style = labelStyle,
                                        textAlign = TextAlign.Center,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                VerticalParameter(
                                    value = sliderValue,
                                    label = "BASS $label ${control.label}",
                                    onChange = { onChange(control, it) },
                                    modifier = Modifier.weight(1f).fillMaxWidth(),
                                    trackWidthScale = 1.1f,
                                    resetValue = if (control.id == -1) .8f else BassControls.defaults[control.id],
                                    discreteSteps = steps,
                                    choiceNames = control.choices
                                )
                                Box(
                                    Modifier.fillMaxWidth().height(if (steps > 0) footerHeight else compactFooterHeight)
                                        .padding(bottom = if (steps > 0) bottomGap else 12.dp),
                                    contentAlignment = if (steps > 0) Alignment.TopCenter else Alignment.BottomCenter
                                ) {
                                    Text(
                                        labels.getValue(control),
                                        style = labelStyle,
                                        textAlign = TextAlign.Center,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun bassFooterLabel(control: BassControl): String = when (control.id) {
    34 -> "VEL>AMP"
    19 -> "VEL>FLT"
    else -> control.label.uppercase()
}

package atrapos.dmach.machine.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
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
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import atrapos.dmach.core.hapticClick
import atrapos.dmach.data.FocusEffect
import atrapos.dmach.machine.state.Action
import atrapos.dmach.machine.state.ViewState
import kotlin.math.abs
import kotlin.math.roundToInt

internal val quickHandleWidth = 24.dp * 1.1f
internal val quickHandleGap = 28.dp - quickHandleWidth
private val rowHeight = 38.dp
private val trackShape = RoundedCornerShape(5.dp)
private val oscillatorNames = listOf("OSC 1", "OSC 2", "OSC 3")
private val bassNames = listOf("OSC 1", "OSC 2", "SUB")

private enum class QuickSection(
    private val label: String?
) {
    MIXER("Mixer"),
    SENDS("FX Sends"),
    SOUND(null),
    FILTER("Filter"),
    FLT1("FLT1"),
    FLT2("FLT2"),
    VOICE("Voice");

    fun title(voice: Int) = label ?: ChannelName.entries[voice].name
}

private val drumSections = listOf(QuickSection.MIXER, QuickSection.SENDS, QuickSection.SOUND)
private val bassSections = drumSections + listOf(QuickSection.FILTER, QuickSection.VOICE)
private val polySections = drumSections + listOf(QuickSection.FLT1, QuickSection.FLT2, QuickSection.VOICE)

// Keep the requested width while the keyboard temporarily limits panel travel.
internal class QuickPanel(
    private val width: MutableFloatState,
    available: Dp,
    voiceRail: Dp,
    keyboardOpen: Boolean
) {
    private val reserved = if (keyboardOpen) maxOf(voiceRail, minimumKeyboardWidth) else voiceRail
    val maximum = (available - reserved - quickHandleWidth).value.coerceAtLeast(0f)
    var visible: Float
        get() = width.floatValue.coerceIn(0f, maximum)
        set(value) {
            width.floatValue = value.coerceIn(0f, maximum)
        }
}

@Composable
internal fun QuickHandle(modifier: Modifier = Modifier) {
    val palette = LocalSequencerPalette.current
    Box(modifier.background(palette.panel), contentAlignment = Alignment.Center) {
        Spacer(Modifier.width(4.dp).fillMaxHeight(.42f).background(palette.accent, trackShape))
    }
}

@Composable
internal fun QuickControls(
    state: ViewState,
    controls: QuickPanel,
    keys: SequencerKeys,
    memory: SaveableStateHolder,
    onAction: (Action) -> Unit,
    onEffect: (FocusEffect) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalSequencerPalette.current
    val voice = state.selectedChannel
    if (voice !in state.voiceSettings.indices) return
    Box(
        modifier.fillMaxSize(),
        contentAlignment = Alignment.CenterEnd
    ) {
        val maximum = controls.maximum
        val density = LocalDensity.current
        val panel = controls.visible
        val scale = density.fontScale.coerceAtLeast(1f)
        val sidebar = minOf(88f * scale, maximum * .36f)
        val minimum = minOf(maximum, sidebar + 164f * scale)
        val openWidth = maxOf(minimum, sidebar + 240f)
        val drag = rememberDraggableState { delta ->
            controls.visible -= delta / density.density
        }
        Row(Modifier.fillMaxHeight()) {
            QuickHandle(
                Modifier.width(quickHandleWidth).fillMaxHeight()
                    .padding(bottom = maxOf(keyboardTabHeight, keys.height.dp))
                    .semantics {
                        contentDescription = "Quick Controls width"
                        progressBarRangeInfo = ProgressBarRangeInfo(panel, 0f..maximum)
                        setProgress {
                            if (!it.isFinite()) return@setProgress false
                            controls.visible = it
                            true
                        }
                    }
                    .draggable(drag, Orientation.Horizontal)
                    .clickable(role = Role.Button) {
                        controls.visible = if (panel >= minimum) 0f else openWidth
                    }
            )
            if (panel > 0f) {
                // Even the gutters and the sliver during opening must win hit testing over the grid.
                Box(
                    Modifier.width(panel.dp).fillMaxHeight().background(palette.panel)
                        .clipToBounds().pointerInput(Unit) {
                            awaitEachGesture { awaitFirstDown(requireUnconsumed = false) }
                        }
                ) {
                    // Reveal the narrow layout progressively. Do not squeeze its text or recreate
                    // the controls when the handle crosses the minimum usable width.
                    Box(
                        Modifier.wrapContentWidth(Alignment.Start, unbounded = true)
                            .width(maxOf(minimum, panel).dp)
                    ) {
                        memory.SaveableStateProvider(voice) {
                            QuickList(
                                voice,
                                state,
                                onAction,
                                onEffect,
                                sidebarWidth = sidebar.dp,
                                wide = panel - sidebar >= 264f * scale,
                                onExpand = { if (panel < minimum) controls.visible = openWidth }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickList(
    voice: Int,
    state: ViewState,
    onAction: (Action) -> Unit,
    onEffect: (FocusEffect) -> Unit,
    sidebarWidth: Dp,
    wide: Boolean,
    onExpand: () -> Unit
) {
    val palette = LocalSequencerPalette.current
    val latest = rememberUpdatedState(state)
    val sections = when (voice) {
        6 -> bassSections
        7 -> polySections
        else -> drumSections
    }
    // The enclosing saveable state provider owns one set of choices and scroll positions per voice.
    var section by rememberSaveable { mutableStateOf(QuickSection.MIXER) }
    var oscillator by rememberSaveable { mutableIntStateOf(0) }
    Row(Modifier.fillMaxSize()) {
        Column(
            Modifier.width(sidebarWidth).fillMaxHeight().selectableGroup().verticalScroll(rememberScrollState())
                .padding(4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            sections.forEach { page ->
                val active = page == section
                Box(
                    Modifier.fillMaxWidth().height(rowHeight).clip(trackShape)
                        .background(if (active) palette.selection else palette.panel)
                        .selectable(active, role = Role.Tab) {
                            section = page
                            onExpand()
                        }
                        .padding(horizontal = 6.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    BasicText(
                        page.title(voice),
                        style = TextStyle(
                            color = if (active) palette.body else palette.label,
                            fontFamily = sequencerFont
                        ),
                        autoSize = TextAutoSize.StepBased(10.sp, 14.sp, .5.sp),
                        softWrap = false,
                        maxLines = 1
                    )
                }
            }
        }
        Spacer(Modifier.width(1.dp).fillMaxHeight().background(palette.voiceOutline))
        BoxWithConstraints(Modifier.weight(1f).fillMaxHeight().padding(4.dp)) {
            val viewport = maxHeight
            val names = when {
                section != QuickSection.SOUND -> null
                voice == 6 -> bassNames
                voice == 7 -> oscillatorNames
                else -> null
            }
            val parameters = when (section) {
                QuickSection.MIXER -> QuickParameters.mixer
                QuickSection.SENDS -> QuickParameters.sends
                QuickSection.SOUND -> when (voice) {
                    6 -> QuickParameters.bassOscillators[oscillator]
                    7 -> QuickParameters.polyOscillators[oscillator]
                    else -> QuickParameters.drums[voice]
                }
                QuickSection.FILTER -> QuickParameters.bassFilter
                QuickSection.FLT1 -> QuickParameters.polyFilterOne
                QuickSection.FLT2 -> QuickParameters.polyFilterTwo
                QuickSection.VOICE -> if (voice == 6) {
                    QuickParameters.bassVoice
                } else {
                    remember(state.tempo, state.steps) {
                        QuickParameters.polyVoice(state.tempo.value, state.steps.value)
                    }
                }
            }
            key(section) {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    val rows = parameters.size + if (names == null) 0 else 1
                    if (rowHeight * rows + 2.dp * (rows - 1) > viewport) {
                        Text(
                            section.title(voice),
                            color = palette.selection,
                            fontFamily = sequencerFont,
                            fontSize = 14.sp
                        )
                    }
                    if (names != null) {
                        Selector("Oscillator", names, oscillator, wide) { oscillator = it }
                    }
                    for (parameter in parameters) {
                        // Recall cancels active touches without resetting the section choices.
                        key(voice, state.lfoSource, parameter) {
                            QuickRow(voice, parameter, latest, wide, onAction, onEffect)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickRow(
    voice: Int,
    parameter: QuickParameter,
    latest: State<ViewState>,
    wide: Boolean,
    onAction: (Action) -> Unit,
    onEffect: (FocusEffect) -> Unit
) {
    val observed by remember(parameter, voice, latest) {
        derivedStateOf(structuralEqualityPolicy()) { parameter.read(latest.value, voice) }
    }
    val value = observed ?: return
    val change: (Float) -> Unit = { onAction(parameter.edit(voice, it)) }
    if (parameter.choices.isNotEmpty()) {
        val index = parameter.choice(value)
        Selector(parameter.name, parameter.choices, index, wide) {
            if (it != index) change(parameter.choiceValue(it))
        }
    } else {
        val effect = parameter.effect
        QuickFader(parameter, value, wide, change, if (effect == null) null else ({ onEffect(effect) }))
    }
}

@Composable
private fun Selector(name: String, choices: List<String>, index: Int, wide: Boolean, select: (Int) -> Unit) {
    val palette = LocalSequencerPalette.current
    val compact = !wide && choices.size > 3
    val showLabel = name != "Oscillator"
    Column {
        if (showLabel) Text(name, color = palette.label, fontSize = 14.sp, fontFamily = sequencerFont)
        Row(Modifier.fillMaxWidth().height(rowHeight), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            if (compact) {
                FineArrow(false, name) { select((index + choices.lastIndex) % choices.size) }
            }
            choices.forEachIndexed { i, label ->
                if (!compact || i == index) {
                    val active = i == index
                    Box(
                        Modifier.weight(1f).fillMaxHeight()
                            .background(if (active) palette.selection else palette.face, trackShape)
                            .semantics {
                                selected = active
                                contentDescription = "$name $label"
                            }
                            .clickable(role = Role.RadioButton) { select(i) },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            label,
                            fontFamily = sequencerFont,
                            fontSize = 13.sp,
                            color = if (active) palette.body else palette.label,
                            maxLines = 1
                        )
                    }
                }
            }
            if (compact) FineArrow(true, name) { select((index + 1) % choices.size) }
        }
    }
}

@Composable
private fun FineArrow(up: Boolean, name: String, onClick: () -> Unit) {
    val palette = LocalSequencerPalette.current
    Box(
        Modifier.width(36.dp).fillMaxHeight().background(palette.face, trackShape)
            .semantics { contentDescription = (if (up) "Increase " else "Decrease ") + name }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(if (up) "\u203A" else "\u2039", color = palette.accent, fontSize = 22.sp)
    }
}

// Once a drag wins the direction lock it belongs to that pointer until release or cancellation.
// Incremental motion lets a finger reverse immediately after pushing beyond either limit.
@Composable
internal fun Modifier.relativeDrag(
    control: Any,
    position: Float,
    onStart: (Float) -> Unit,
    onChange: (Float) -> Unit,
    onEnd: () -> Unit,
    travelPx: Float? = null
): Modifier {
    val latest by rememberUpdatedState(position)
    val start by rememberUpdatedState(onStart)
    val change by rememberUpdatedState(onChange)
    val end by rememberUpdatedState(onEnd)
    return pointerInput(control, travelPx) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var current = latest
            val slop = viewConfiguration.touchSlop
            val travel = (travelPx ?: size.width.toFloat()).coerceAtLeast(1f)
            var dragging = false
            try {
                while (true) {
                    val p = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (p.isConsumed) break
                    val dx = if (!dragging) {
                        val delta = p.position - down.position
                        if (abs(delta.y) >= slop && abs(delta.y) >= abs(delta.x)) break
                        if (abs(delta.x) <= slop) {
                            if (!p.pressed) break
                            continue
                        }
                        dragging = true
                        start(current)
                        delta.x - if (delta.x < 0f) -slop else slop
                    } else {
                        p.position.x - p.previousPosition.x
                    }
                    val next = (current + dx / travel).coerceIn(0f, 1f)
                    if (next != current) {
                        current = next
                        change(next)
                    }
                    p.consume()
                    if (!p.pressed) break
                }
            } finally {
                if (dragging) end()
            }
        }
    }
}

internal fun quickFaderPosition(x: Float, width: Int): Float = (x / width.coerceAtLeast(1)).coerceIn(0f, 1f)

@Composable
private fun QuickFader(
    parameter: QuickParameter,
    value: Float,
    wide: Boolean,
    change: (Float) -> Unit,
    hold: (() -> Unit)?
) {
    val palette = LocalSequencerPalette.current
    val actual by rememberUpdatedState(value)
    val send by rememberUpdatedState(change)
    val openEffect by rememberUpdatedState(hapticClick(hold))
    var pressValue by remember { mutableFloatStateOf(Float.NaN) }
    var dragValue by remember { mutableFloatStateOf(Float.NaN) }
    val shown = when {
        !dragValue.isNaN() -> dragValue
        !pressValue.isNaN() -> pressValue
        else -> value
    }
    val scale = parameter.scale
    val readout = remember(scale, shown) { scale.text(shown) }
    fun set(next: Float) = parameter.setProgress(actual, next, send)
    Row(Modifier.fillMaxWidth().height(rowHeight), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            Modifier.weight(1f).fillMaxHeight().clip(trackShape).background(palette.body)
                .drawBehind { drawRect(palette.depressed, size = Size(size.width * shown, size.height)) }
                .semantics(mergeDescendants = true) {
                    contentDescription = parameter.name
                    stateDescription = readout
                    progressBarRangeInfo = ProgressBarRangeInfo(
                        shown,
                        0f..1f,
                        (parameter.intervals - 1).coerceAtLeast(0)
                    )
                    if (hold != null) {
                        onLongClick {
                            hold()
                            true
                        }
                    }
                    setProgress { set(it) }
                }
                .pointerInput(parameter, hold != null) {
                    detectTapGestures(
                        // Preview immediately. Scroll, reset and FX holds must not write a temporary value.
                        onPress = { point ->
                            pressValue = parameter.snap(quickFaderPosition(point.x, size.width))
                            if (!tryAwaitRelease()) pressValue = Float.NaN
                        },
                        onTap = { point ->
                            pressValue = Float.NaN
                            set(quickFaderPosition(point.x, size.width))
                        },
                        onDoubleTap = {
                            pressValue = Float.NaN
                            set(parameter.default)
                        },
                        onLongPress = if (hold == null) {
                            null
                        } else {
                            {
                                pressValue = Float.NaN
                                openEffect?.invoke()
                            }
                        }
                    )
                }
                .pointerInput(parameter) {
                    detectHorizontalDragGestures(
                        onDragEnd = { dragValue = Float.NaN },
                        onDragCancel = { dragValue = Float.NaN }
                    ) { pointer, _ ->
                        pointer.consume()
                        val next = parameter.snap(quickFaderPosition(pointer.position.x, size.width))
                        if (next != dragValue) {
                            dragValue = next
                            send(next)
                        }
                    }
                }
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                if (wide) parameter.name else parameter.compact,
                modifier = Modifier.weight(1f, fill = false).padding(end = 4.dp),
                color = palette.label,
                fontSize = 14.sp,
                fontFamily = sequencerFont,
                overflow = TextOverflow.Ellipsis,
                maxLines = 1
            )
            Text(readout, color = palette.accent, fontSize = 14.sp, fontFamily = sequencerFont, maxLines = 1)
        }
        if (wide) {
            fun adjust(direction: Int) {
                set(parameter.adjusted(actual, direction))
            }
            FineArrow(false, parameter.name) { adjust(-1) }
            FineArrow(true, parameter.name) { adjust(1) }
        }
    }
}

@Composable
internal fun NumberEntry(
    title: String,
    scale: ControlScale,
    value: Float,
    onDismiss: () -> Unit,
    onValue: (Float) -> Unit
) {
    fun format(number: Double): String = when {
        !number.isFinite() -> "\u2212\u221E"
        scale.increment == 1.0 -> number.roundToInt().toString()
        else -> ((number * 100).roundToInt() / 100.0).toString()
    }
    val min = scale.number(0.0)
    val max = scale.number(1.0)
    val original = remember { format(scale.number(value.toDouble())) }
    val requester = remember { FocusRequester() }
    var field by remember { mutableStateOf(TextFieldValue(original, TextRange(0, original.length))) }
    val text = field.text
    val n = text.replace(',', '.').toDoubleOrNull()
    val valid = n != null && n.isFinite() && n >= kotlin.math.floor(min) && n <= kotlin.math.ceil(max)
    MenuDialog(title, onDismiss, compact = true) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = field,
                onValueChange = { field = it },
                singleLine = true,
                modifier = Modifier.weight(1f).focusRequester(requester),
                label = { Text("${format(min)} \u2026 ${format(max)}${scale.unit}") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
            )
            LaunchedEffect(requester) { requester.requestFocus() }
            if (min < 0) {
                MenuAction("\u00B1", {
                    val signed = if (text.startsWith("-")) text.drop(1) else "-" + text
                    field = TextFieldValue(signed, TextRange(signed.length))
                }, Modifier.padding(start = 6.dp).width(40.dp))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (scale === ControlScale.volume) {
                MenuAction("Mute", {
                    onValue(0f)
                    onDismiss()
                }, Modifier.weight(1f))
            }
            MenuAction("Cancel", onDismiss, Modifier.weight(1f))
            MenuAction("OK", {
                if (n != null && text != original) onValue(scale.position(n))
                onDismiss()
            }, Modifier.weight(1f), selected = true, enabled = valid)
        }
    }
}

@Composable
internal fun VoiceMenu(voice: Int, onDismiss: () -> Unit, onBank: () -> Unit, onChange: (Boolean) -> Unit) {
    val name = ChannelName.entries[voice].name
    var randomize by remember(voice) { mutableStateOf<Boolean?>(null) }
    val action = randomize
    MenuDialog("$name settings", onDismiss, compact = true) {
        if (action == null) {
            if (voice >= 6) {
                MenuAction("Load / Save", {
                    onBank()
                    onDismiss()
                }, Modifier.fillMaxWidth())
            }
            MenuAction("Randomize", { randomize = true }, Modifier.fillMaxWidth())
            MenuAction("Reset", { randomize = false }, Modifier.fillMaxWidth())
            MenuAction("Cancel", onDismiss, Modifier.fillMaxWidth())
        } else {
            val verb = if (action) "Randomize" else "Reset"
            Text("$verb the $name sound? The pattern, mixer and sends will stay unchanged.")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MenuAction("Cancel", onDismiss, Modifier.weight(1f))
                MenuAction(verb, {
                    onChange(action)
                    onDismiss()
                }, Modifier.weight(1f), selected = true)
            }
        }
    }
}

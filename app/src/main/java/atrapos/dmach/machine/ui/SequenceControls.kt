package atrapos.dmach.machine.ui

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import atrapos.dmach.R
import atrapos.dmach.data.FocusEffect
import atrapos.dmach.data.Patch
import atrapos.dmach.data.PresetKey
import atrapos.dmach.data.StepExpression
import atrapos.dmach.data.Steps
import atrapos.dmach.machine.state.ChangeSequenceAction
import atrapos.dmach.theme.AppTheme
import atrapos.dmach.util.FollowTrace
import kotlin.math.abs
import kotlinx.collections.immutable.PersistentList
import kotlinx.coroutines.delay

@Composable
fun SequenceControls(
    modifier: Modifier = Modifier,
    effectsPanel: String? = null,
    bypassedEffects: Int = 0,
    onBypassChange: (FocusEffect, Boolean) -> Unit = { _, _ -> },
    onEffectsPanel: (String) -> Unit = {}
) {
    FocusEffectRail(modifier) {
        val configuration = LocalViewConfiguration.current
        CompositionLocalProvider(
            LocalViewConfiguration provides remember(configuration) {
                object : ViewConfiguration by configuration {
                    override val longPressTimeoutMillis = 500L
                }
            }
        ) {
            for (effect in FocusEffect.entries) {
                val bypassed = (bypassedEffects and effect.bypassBit) != 0
                val bypassDescription = stringResource(R.string.effect_bypassed)
                val label = when (effect) {
                    FocusEffect.PLATEAU -> "Rev"
                    FocusEffect.DELAY -> "Delay"
                    FocusEffect.SAT -> "Sat"
                    FocusEffect.MODAL -> "Modal"
                }
                val fittingLabel: (@Composable (Color) -> Unit)? = if (label.length >= 5) {
                    { color ->
                        val style = MaterialTheme.typography.bodyMedium
                        BasicText(
                            text = label,
                            style = style.copy(color = color),
                            maxLines = 1,
                            softWrap = false,
                            autoSize = TextAutoSize.StepBased(8.sp, style.fontSize, .25.sp)
                        )
                    }
                } else {
                    null
                }
                TextButton(
                    text = label,
                    uppercase = false,
                    selected = !bypassed && effectsPanel == effect.panel,
                    buttonGroup = effect.ordinal,
                    onClick = { if (bypassed) onBypassChange(effect, false) else onEffectsPanel(effect.panel) },
                    onLongClick = { onBypassChange(effect, true) },
                    modifier = Modifier.weight(1f).fillMaxSize().alpha(if (bypassed) .45f else 1f)
                        .semantics {
                            if (effect == FocusEffect.SAT) contentDescription = "Master saturation"
                            if (effect == FocusEffect.MODAL) contentDescription = "Modal resonator settings"
                            if (bypassed) stateDescription = bypassDescription
                        },
                    content = fittingLabel
                )
            }
        }
    }
}

private val effectRailSpacing = 2.dp
internal val effectRailMinHeight = (48.dp + effectRailSpacing) * FocusEffect.entries.size

@Composable
private fun FocusEffectRail(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(modifier.width(AppTheme.dimens.buttonMedium).fillMaxHeight()) {
        val railModifier = if (maxHeight < effectRailMinHeight) {
            Modifier.verticalScroll(rememberScrollState()).height(effectRailMinHeight)
        } else {
            Modifier.fillMaxHeight()
        }
        Column(
            railModifier.padding(top = effectRailSpacing),
            verticalArrangement = Arrangement.spacedBy(effectRailSpacing),
            content = content
        )
    }
}

// Each page dot shows the strongest programmed voice at that step.
internal fun previewVelocities(sequence: List<Int>, expression: StepExpression): IntArray {
    val levels = IntArray(Patch.STEPS) { -1 }
    for (channel in 0 until Patch.CHANNELS) {
        val start = Patch.sequenceIndex(channel, 0)
        val mask = Patch.sequenceMask(channel)
        for (step in levels.indices) {
            if (sequence[start + step] and mask != 0) {
                levels[step] = maxOf(levels[step], expression.velocity(channel, step))
            }
        }
    }
    return levels
}

// Only the old and new outlines and their accessibility properties need to change.
internal fun patternSelection(page: State<Int>, index: Int): State<Boolean> =
    derivedStateOf(structuralEqualityPolicy()) { page.value == index }

@Composable
private fun PatternRow(
    page: State<Int>,
    modifier: Modifier = Modifier,
    buttons: @Composable (State<Int>) -> Unit
) {
    // Read the page in composition alongside SequencerPage. Like cellPage in StepSequencer,
    // publish it to drawing and semantics only when that snapshot applies.
    val composedPage = rememberUpdatedState(page.value)
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        buttons(composedPage)
    }
}

@Composable
fun PatternControls(
    sequence: PersistentList<Int>,
    expression: StepExpression,
    page: State<Int>,
    length: Int,
    playhead: SequencerPlayhead,
    source: Long,
    presetKey: PresetKey,
    committedSteps: Steps,
    onPageDelete: ((Int) -> Unit)?,
    onPageChange: (Int) -> Unit,
    onPageAdd: (Int) -> Unit,
    onPagePaste: (ChangeSequenceAction.Paste) -> Unit,
    buttonHeight: Dp,
    modifier: Modifier = Modifier
) {
    val palette = LocalSequencerPalette.current
    var copyWindow by remember(source, presetKey, committedSteps, length) {
        mutableStateOf<PageCopyWindow?>(null)
    }
    var lastTapPage by remember(source, presetKey, committedSteps, length) { mutableStateOf<Int?>(null) }
    var deletePage by remember(source, length, onPageDelete != null) { mutableStateOf<Int?>(null) }
    val pending = deletePage
    if (pending != null && onPageDelete != null) {
        ConfirmChoice(
            text = stringResource(R.string.delete_pattern_confirmation),
            option1Text = stringResource(R.string.yes),
            option2Text = stringResource(R.string.no),
            onDismiss = { deletePage = null },
            onOption1 = {
                deletePage = null
                copyWindow = null
                onPageDelete(pending)
            },
            onOption2 = { deletePage = null }
        )
    }
    var lastTapMillis by remember(length) { mutableLongStateOf(0L) }
    val viewConfiguration = LocalViewConfiguration.current
    val outlineAlpha = remember { Animatable(.15f) }
    var completedPulse by remember { mutableStateOf<Long?>(null) }
    val currentOnPageAdd by rememberUpdatedState(onPageAdd)
    val startedAtMillis = copyWindow?.startedAtMillis
    LaunchedEffect(startedAtMillis) {
        val started = startedAtMillis ?: return@LaunchedEffect
        delay((PageCopyWindow.DURATION_MILLIS - (SystemClock.uptimeMillis() - started)).coerceAtLeast(0L))
        if (copyWindow?.startedAtMillis == started) {
            copyWindow = null
            lastTapPage = null
        }
    }
    LaunchedEffect(startedAtMillis) {
        completedPulse = null
        if (startedAtMillis != null) {
            outlineAlpha.snapTo(.15f)
            outlineAlpha.animateTo(
                .15f,
                keyframes {
                    durationMillis = PageCopyWindow.SOURCE_PULSE_MILLIS
                    1f at PageCopyWindow.SOURCE_PULSE_MILLIS / 2
                }
            )
            completedPulse = startedAtMillis
        }
    }
    val sourcePulse = startedAtMillis != null && completedPulse != startedAtMillis
    val animateTargets = !sourcePulse && !copyWindow?.pendingPages.isNullOrEmpty()
    LaunchedEffect(startedAtMillis, animateTargets) {
        if (animateTargets) {
            outlineAlpha.animateTo(1f, infiniteRepeatable(tween(625), RepeatMode.Reverse))
        }
    }
    val levels = remember(sequence, expression.velocities) {
        val timing = FollowTrace.work?.previewLevels?.start()
        previewVelocities(sequence, expression).also { timing?.end(it.size) }
    }
    val shape = MaterialTheme.shapes.small
    PatternRow(page, modifier) { composedPage ->
        repeat(4) { index ->
            val buttonTiming = FollowTrace.work?.buttonStart(index)
            val selected = remember(composedPage, index) { patternSelection(composedPage, index) }
            val firstStep = index * Patch.PAGE_STEPS
            val enabled = firstStep < length
            val indicatorStep by remember(playhead, firstStep, length) {
                derivedStateOf(structuralEqualityPolicy()) {
                    val step = playhead.step
                    if (step < length && step in firstStep until firstStep + Patch.PAGE_STEPS) step - firstStep else -1
                }
            }
            val canAdd = !enabled && index > 0 && (index - 1) * Patch.PAGE_STEPS < length
            val description = stringResource(
                R.string.description_sequence_page,
                index * Patch.PAGE_STEPS + 1,
                (index + 1) * Patch.PAGE_STEPS
            )
            TextButton(
                text = "",
                // The face draws the step lights and the button supplies the spoken range.
                content = {},
                // The toolbar has fixed faces and empty labels. Only Focus styles a selected border.
                selected = LocalFocusPalette.current != null && selected.value,
                semanticsSelected = selected,
                enabled = enabled,
                enabledBackground = palette.pageFace(index),
                disabledBackground = palette.body,
                onDisabledDoubleClick = if (canAdd) ({ currentOnPageAdd(index) }) else null,
                onLongClick = if (onPageDelete != null && Steps(length).canDeletePage(index)) {
                    {
                        lastTapPage = null
                        deletePage = index
                    }
                } else {
                    null
                },
                flashAlpha = if (sourcePulse && copyWindow?.source == index) ({ outlineAlpha.value }) else null,
                onClick = {
                    onPageChange(index)
                    val now = SystemClock.uptimeMillis()
                    val interval = now - lastTapMillis
                    val doubleTap = lastTapPage == index &&
                        interval >= viewConfiguration.doubleTapMinTimeMillis &&
                        interval <= viewConfiguration.doubleTapTimeoutMillis
                    lastTapPage = if (doubleTap) null else index
                    lastTapMillis = now
                    if (doubleTap) {
                        val window = copyWindow
                        if (window != null && window.isActive(now)) {
                            if (window.canPaste(index, now)) {
                                onPagePaste(window.paste(index))
                                copyWindow = window.pasted(index)
                            }
                        } else {
                            copyWindow = PageCopyWindow.start(
                                index,
                                (length + Patch.PAGE_STEPS - 1) / Patch.PAGE_STEPS,
                                now,
                                sequence,
                                expression
                            )
                        }
                    }
                },
                modifier = Modifier
                    .size(width = buttonHeight + 2.dp, height = buttonHeight)
                    .semantics {
                        contentDescription = description
                        // The next page still accepts a double tap to extend the pattern.
                        if (!enabled) disabled()
                    },
                faceModifier = Modifier
                    .padding(horizontal = 1.dp)
                    .graphicsLayer(clip = false)
                    .drawWithCache {
                        val geometryTiming = FollowTrace.work?.geometry?.get(index)?.start()
                        val stroke = 1.dp.toPx()
                        val outline = Stroke(stroke)
                        val corner = CornerRadius(shape.topStart.toPx(size, this))
                        val inset = Offset(stroke / 2f, stroke / 2f)
                        val bounds = Size(size.width - stroke, size.height - stroke)
                        val arraySide = minOf(32.dp.toPx(), size.minDimension - 2f * stroke).coerceAtLeast(0f)
                        val gap = arraySide * (3f / 32f)
                        val diameter = (arraySide - 3f * gap) / 4f
                        val radius = diameter / 2f
                        val pitch = diameter + gap
                        val firstX = (size.width - arraySide) / 2f + radius
                        val firstY = (size.height - arraySide) / 2f + radius
                        val positions = Array(Patch.PAGE_STEPS) { light ->
                            Offset(firstX + light % 4 * pitch, firstY + light / 4 * pitch)
                        }
                        geometryTiming?.end()
                        // The draw cache owns the recorded dots. Only the overlay reads the playback clock.
                        val baseTiming = FollowTrace.work?.previewBase?.start()
                        val dots = obtainGraphicsLayer()
                        dots.record {
                            repeat(Patch.PAGE_STEPS) { light ->
                                val step = firstStep + light
                                val color = when {
                                    step < length -> palette.patternLight(levels[step])
                                    enabled && palette.lightMode -> palette.unlit.copy(alpha = .4f)
                                    else -> palette.face
                                }
                                drawCircle(color, radius, positions[light])
                            }
                        }
                        baseTiming?.end()
                        onDrawWithContent {
                            drawContent()
                            val drawTiming = FollowTrace.work?.preview?.get(index)?.start()
                            drawLayer(dots)
                            val playing = if (enabled) indicatorStep else -1
                            if (playing >= 0) {
                                val glow = playhead.previewGlow
                                val alpha = glow * glow * (3f - 2f * glow)
                                drawCircle(palette.stepFlash, radius, positions[playing], alpha = alpha)
                            }
                            if (enabled && selected.value) {
                                drawRoundRect(palette.pageOutline, inset, bounds, corner, style = outline)
                            }
                            val window = copyWindow
                            if (enabled && !sourcePulse && window != null && index in window.pendingPages) {
                                drawRoundRect(
                                    Color.Red.copy(alpha = outlineAlpha.value),
                                    -inset,
                                    Size(size.width + stroke, size.height + stroke),
                                    corner,
                                    style = outline
                                )
                            }
                            drawTiming?.end()
                        }
                    }
            )
            buttonTiming?.end()
        }
    }
}

internal val mixerKnobDragRange = 90.dp

@Composable
fun MixerKnob(
    controlId: Int,
    initialValue: Float,
    description: String,
    valueDescription: (Float) -> String,
    enabled: Boolean,
    onChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    iconSize: Dp = 32.dp,
    idleCaption: String? = null,
    onTouch: (Float) -> Unit = {}
) {
    val currentOnTouch by rememberUpdatedState(onTouch)
    val currentOnChange by rememberUpdatedState(onChange)
    var value by remember(controlId) { mutableFloatStateOf(initialValue) }
    val currentInitial by rememberUpdatedState(initialValue)
    var adjusting by remember(controlId) { mutableStateOf(false) }
    val displayed = if (idleCaption != null && !adjusting) initialValue else value
    val knobColor = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    val markerColor = MaterialTheme.colorScheme.surface
    val label = remember(displayed, valueDescription) { valueDescription(displayed) }
    val gesture = Modifier
        .semantics {
            contentDescription = description
            stateDescription = label
            progressBarRangeInfo = ProgressBarRangeInfo(displayed, 0f..1f)
            if (enabled) {
                setProgress { requested ->
                    val next = requested.coerceIn(0f, 1f)
                    if (!next.isFinite() || next == displayed) return@setProgress false
                    value = next
                    currentOnChange(next)
                    true
                }
            } else {
                disabled()
            }
        }
        .pointerInput(controlId, enabled) {
            if (!enabled) return@pointerInput
            val fullRange = mixerKnobDragRange.toPx()
            var lastTapUpTime: Long? = null
            try {
                awaitEachGesture {
                    // Claim the knob before the enclosing toolbar handles horizontal scrolling.
                    val down = awaitFirstDown(pass = PointerEventPass.Initial)
                    down.consume()
                    if (idleCaption != null) value = currentInitial
                    currentOnTouch(value)
                    adjusting = true
                    var previousX = down.position.x
                    var rawValue = value
                    var isTap = true
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (pointer.isConsumed || !pointer.position.x.isFinite()) break
                        if ((pointer.position - down.position).getDistance() > viewConfiguration.touchSlop ||
                            event.changes.size > 1
                        ) {
                            isTap = false
                        }
                        if (!pointer.pressed && isTap) {
                            val pressDuration = pointer.uptimeMillis - down.uptimeMillis
                            if (pressDuration < viewConfiguration.longPressTimeoutMillis) {
                                val interval = lastTapUpTime?.let { down.uptimeMillis - it }
                                if (interval != null &&
                                    interval >= viewConfiguration.doubleTapMinTimeMillis &&
                                    interval <= viewConfiguration.doubleTapTimeoutMillis
                                ) {
                                    value = .5f
                                    currentOnChange(.5f)
                                    lastTapUpTime = null
                                } else {
                                    lastTapUpTime = pointer.uptimeMillis
                                }
                            } else {
                                lastTapUpTime = null
                            }
                            pointer.consume()
                            break
                        }
                        if (!isTap) lastTapUpTime = null
                        rawValue = (rawValue + (pointer.position.x - previousX) / fullRange).coerceIn(0f, 1f)
                        previousX = pointer.position.x
                        val next = if (abs(rawValue - .5f) <= .015f) .5f else rawValue
                        if (next != value) {
                            value = next
                            currentOnChange(next)
                        }
                        pointer.consume()
                    } while (pointer.pressed)
                    adjusting = false
                }
            } finally {
                adjusting = false
            }
        }
    if (idleCaption != null) {
        LiveLabeledKnob(
            if (adjusting) label else idleCaption,
            displayed,
            modifier.width(iconSize).fillMaxHeight().then(gesture),
            knobColor = knobColor,
            fitValue = adjusting
        )
    } else {
        Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(iconSize).then(gesture), contentAlignment = Alignment.Center) {
                MixerKnobFace(displayed, knobColor, markerColor, Modifier.size(iconSize * .75f))
            }
            Text(
                text = label,
                modifier = Modifier.width(iconSize).wrapContentWidth(Alignment.CenterHorizontally, unbounded = true),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 9.sp,
                lineHeight = 11.sp,
                maxLines = 1
            )
        }
    }
}

@Composable
internal fun MixerKnobFace(value: Float, knobColor: Color, markerColor: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val rimStroke = .75.dp.toPx()
        val radius = (minOf(size.width, size.height) / 2f - rimStroke / 2f).coerceAtLeast(0f)
        drawCircle(knobColor, radius)
        drawCircle(markerColor, radius, style = Stroke(rimStroke))
        drawCircle(markerColor, (radius - 1.8.dp.toPx()).coerceAtLeast(0f), style = Stroke(rimStroke))
        // Rotate the outlined index from 7 o'clock through noon to 5 o'clock.
        rotate(-150f + value * 300f) {
            val markerSize = Size(2.dp.toPx(), 12.dp.toPx().coerceAtMost(radius))
            val markerPosition = Offset(center.x - markerSize.width / 2f, center.y - radius)
            drawRect(knobColor, markerPosition, markerSize)
            drawRect(markerColor, markerPosition, markerSize, style = Stroke(1.3.dp.toPx()))
        }
    }
}

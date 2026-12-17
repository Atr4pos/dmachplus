package atrapos.dmach.machine.ui

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.ui.graphics.lerp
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
import atrapos.dmach.theme.AppTheme
import atrapos.dmach.theme.MutedChannel
import kotlin.math.abs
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
                val fittingLabel: (@Composable (Color) -> Unit)? = if (effect == FocusEffect.MODAL) {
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
        TextButton("LFOs", effectsPanel == "LFO", {
            onEffectsPanel("LFO")
        }, Modifier.weight(1f).fillMaxSize(), uppercase = false)
    }
}

@Composable
private fun FocusEffectRail(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val spacing = 2.dp
    val buttonCount = FocusEffect.entries.size + 1 // LFOs
    val minimumHeight = (48.dp + spacing) * buttonCount
    BoxWithConstraints(modifier.width(AppTheme.dimens.buttonMedium).fillMaxHeight()) {
        val railModifier = if (maxHeight < minimumHeight) {
            Modifier.verticalScroll(rememberScrollState()).height(minimumHeight)
        } else {
            Modifier.fillMaxHeight()
        }
        Column(
            railModifier.padding(top = spacing),
            verticalArrangement = Arrangement.spacedBy(spacing),
            content = content
        )
    }
}

@Composable
fun PatternControls(
    page: Int,
    length: Int,
    playhead: SequencerPlayhead,
    onPageChange: (Int) -> Unit,
    onPageAdd: (Int) -> Unit,
    onPageCopy: (Int) -> Unit,
    onPagePaste: (Int) -> Unit,
    onPageCopyClear: () -> Unit,
    buttonHeight: Dp,
    modifier: Modifier = Modifier
) {
    var copyWindow by remember(length) { mutableStateOf<PageCopyWindow?>(null) }
    var lastTapPage by remember(length) { mutableStateOf<Int?>(null) }
    var lastTapMillis by remember(length) { mutableLongStateOf(0L) }
    val viewConfiguration = LocalViewConfiguration.current
    val outlineAlpha = remember { Animatable(.15f) }
    var completedPulse by remember { mutableStateOf<Long?>(null) }
    val currentOnPageCopyClear by rememberUpdatedState(onPageCopyClear)
    val currentOnPageAdd by rememberUpdatedState(onPageAdd)
    val startedAtMillis = copyWindow?.startedAtMillis
    LaunchedEffect(startedAtMillis) {
        val started = startedAtMillis ?: return@LaunchedEffect
        delay((PageCopyWindow.DURATION_MILLIS - (SystemClock.uptimeMillis() - started)).coerceAtLeast(0L))
        if (copyWindow?.startedAtMillis == started) {
            copyWindow = null
            lastTapPage = null
            currentOnPageCopyClear()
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
    val glowColor = MaterialTheme.colorScheme.secondary
    val shape = MaterialTheme.shapes.small
    val fillColor = MaterialTheme.colorScheme.primary
    val lightInterior = lerp(fillColor, Color.White, .65f)
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        repeat(4) { index ->
            val firstStep = index * Patch.PAGE_STEPS
            val enabled = firstStep < length
            val previewStep = if (index == 0) length - 1 else firstStep - 1
            // Only this page and its immediate predecessor tick affect its face.
            val indicatorStep by remember(playhead, firstStep, length) {
                derivedStateOf(structuralEqualityPolicy()) {
                    val step = playhead.step
                    if (step == previewStep || step in firstStep until firstStep + Patch.PAGE_STEPS) step else -1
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
                selected = page == index,
                enabled = enabled,
                enabledBackground = MaterialTheme.colorScheme.surface,
                disabledBackground = Color.Transparent,
                onDisabledDoubleClick = if (canAdd) ({ currentOnPageAdd(index) }) else null,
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
                                onPagePaste(index)
                                copyWindow = window.pasted(index)
                            }
                        } else {
                            copyWindow = PageCopyWindow.start(
                                index,
                                (length + Patch.PAGE_STEPS - 1) / Patch.PAGE_STEPS,
                                now
                            )
                            if (copyWindow != null) onPageCopy(index)
                        }
                    }
                },
                modifier = Modifier
                    .size(width = 28.dp, height = buttonHeight)
                    .semantics {
                        contentDescription = description
                        // The next page still accepts a double tap to extend the pattern.
                        if (!enabled) disabled()
                    },
                faceModifier = Modifier
                    .padding(horizontal = 1.dp)
                    .graphicsLayer(clip = false)
                    .drawWithCache {
                        val background = Color(0xFF78858B)
                        val gap = 1.dp.toPx()
                        val inset = 2.dp.toPx()
                        val columns = 2
                        val rows = Patch.PAGE_STEPS / columns
                        val lightSize = Size(
                            ((size.width - 2 * inset - (columns - 1) * gap) / columns).coerceAtLeast(0f),
                            ((size.height - 2 * inset - (rows - 1) * gap) / rows).coerceAtLeast(0f)
                        )
                        val lightStroke = 1.dp.toPx().coerceAtMost(lightSize.minDimension)
                        val lightOutlineInset = Offset(lightStroke / 2f, lightStroke / 2f)
                        val lightOutlineSize = Size(lightSize.width - lightStroke, lightSize.height - lightStroke)
                        val arrayWidth = columns * lightSize.width + (columns - 1) * gap
                        val arrayHeight = rows * lightSize.height + (rows - 1) * gap
                        val origin = Offset((size.width - arrayWidth) / 2f, (size.height - arrayHeight) / 2f)
                        val inactiveStroke = 1.dp.toPx()
                        val inactiveInset = origin + Offset(inactiveStroke / 2f, inactiveStroke / 2f)
                        val inactiveSize = Size(arrayWidth - inactiveStroke, arrayHeight - inactiveStroke)
                        val outlineWidth = 1.dp.toPx()
                        val lightStyle = Stroke(lightStroke)
                        val outlineStyle = Stroke(outlineWidth)
                        val selectedOffset = Offset(outlineWidth / 2f, outlineWidth / 2f)
                        val selectedSize = Size(size.width - outlineWidth, size.height - outlineWidth)
                        val selectedRadius = shape.topStart.toPx(size, this)
                        val positions = Array(Patch.PAGE_STEPS) { light ->
                            origin + Offset(
                                light / rows * (lightSize.width + gap),
                                light % rows * (lightSize.height + gap)
                            )
                        }
                        onDrawWithContent {
                            drawContent()
                            val step = if (enabled) indicatorStep else -1
                            val playing = step >= 0 && step / Patch.PAGE_STEPS == index
                            if (enabled) {
                                val playingStep = if (playing && step < length) step - firstStep else -1
                                // Preview the next page's first step, wrapping at the active sequence length.
                                val flashFirstStep = step == previewStep
                                val flash = flashFirstStep && playhead.pageBoundaryFlash
                                val endFlash = if (flash) Color.White else lightInterior
                                repeat(Patch.PAGE_STEPS) { light ->
                                    val color = when {
                                        light == 0 && flashFirstStep -> endFlash
                                        light == playingStep -> Color(0xFF69E879)
                                        else -> lightInterior
                                    }
                                    if (light == playingStep || light == 0 && flashFirstStep) {
                                        drawRect(color, positions[light], lightSize)
                                    }
                                    drawRect(
                                        background,
                                        positions[light] + lightOutlineInset,
                                        lightOutlineSize,
                                        style = lightStyle
                                    )
                                }
                            }
                            if (!enabled) {
                                drawRect(
                                    MutedChannel,
                                    inactiveInset,
                                    inactiveSize,
                                    style = outlineStyle
                                )
                            }
                            if (enabled && page == index) {
                                drawRoundRect(
                                    glowColor,
                                    selectedOffset,
                                    selectedSize,
                                    CornerRadius(selectedRadius, selectedRadius),
                                    style = outlineStyle
                                )
                            }
                            val window = copyWindow
                            val showDestination = !sourcePulse && window != null && index in window.pendingPages
                            if (enabled && (showDestination || playing)) {
                                // Keep the full stroke outside; paste feedback takes priority over playback.
                                drawRoundRect(
                                    if (showDestination) Color.Red.copy(alpha = outlineAlpha.value) else glowColor,
                                    Offset(-outlineWidth / 2f, -outlineWidth / 2f),
                                    Size(size.width + outlineWidth, size.height + outlineWidth),
                                    CornerRadius(selectedRadius + outlineWidth / 2f),
                                    style = outlineStyle
                                )
                            }
                        }
                    }
            )
        }
    }
}

internal val mixerKnobDragRange = 60.dp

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
    idleCaption: String? = null
) {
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
            drawRect(Color.Black, markerPosition, markerSize, style = Stroke(1.3.dp.toPx()))
        }
    }
}

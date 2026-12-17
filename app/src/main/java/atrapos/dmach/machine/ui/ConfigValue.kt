package atrapos.dmach.machine.ui

import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import atrapos.dmach.core.AppIcons
import atrapos.dmach.core.LightLargeText
import atrapos.dmach.core.LightMediumLabel
import atrapos.dmach.theme.AppTheme
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Composable
fun ConfigValue(
    configId: Int,
    @StringRes label: Int,
    configValue: Int,
    minValue: Int,
    maxValue: Int,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    holdStep: (Long) -> Int = { 1 }
) {
    val surface = MaterialTheme.colorScheme.onSurface
    val onPrimary = MaterialTheme.colorScheme.surfaceContainerHigh
    val shapeMedium = MaterialTheme.shapes.medium
    val paddingLarge = AppTheme.dimens.paddingLarge
    val configHeight = AppTheme.dimens.configHeight
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentHoldStep by rememberUpdatedState(holdStep)
    var value by remember(configId) { mutableIntStateOf(configValue.coerceIn(minValue, maxValue)) }

    fun update(requested: Int): Boolean {
        val next = requested.coerceIn(minValue, maxValue)
        if (next == value) return false
        value = next
        currentOnValueChange(next)
        return true
    }

    Row(
        modifier = modifier
            .background(
                color = onPrimary,
                shape = shapeMedium
            )
            .fillMaxWidth()
            .heightIn(min = configHeight)
            .padding(horizontal = paddingLarge)
            .semantics(mergeDescendants = true) {
                progressBarRangeInfo = ProgressBarRangeInfo(
                    value.toFloat(),
                    minValue.toFloat()..maxValue.toFloat(),
                    maxValue - minValue - 1
                )
                setProgress { it.isFinite() && update(it.roundToInt()) }
            }
            .pointerInput(configId) {
                var delayMs = 500L
                var change = 1
                var directionSinceMs = SystemClock.uptimeMillis()

                fun calculateChangeAndDelay(x: Float) {
                    val width = size.width.toFloat().coerceAtLeast(1f)
                    val center = width / 2f
                    val validX = x.coerceIn(0f, width)

                    val newChange = if (validX > center) 1 else -1
                    if (newChange != change) directionSinceMs = SystemClock.uptimeMillis()
                    change = newChange

                    val delayMultiplier = if (validX <= center) {
                        validX / center
                    } else {
                        1 - ((validX - center) / (width - center))
                    }

                    delayMs = (((MAX_DELAY - MIN_DELAY) * delayMultiplier) + MIN_DELAY).toLong()
                }

                coroutineScope {
                    awaitEachGesture {
                        val firstPointer = awaitFirstDown()
                        if (firstPointer.changedToDown()) {
                            firstPointer.consume()
                        }
                        calculateChangeAndDelay(firstPointer.position.x)
                        directionSinceMs = SystemClock.uptimeMillis()

                        val job = this@coroutineScope.launch(start = CoroutineStart.LAZY) {
                            while (isActive) {
                                val step = currentHoldStep(SystemClock.uptimeMillis() - directionSinceMs)
                                update(value + change * step)
                                delay(delayMs.milliseconds)
                            }
                        }
                        job.start()

                        try {
                            while (true) {
                                val owner = awaitPointerEvent().changes
                                    .firstOrNull { it.id == firstPointer.id } ?: break
                                if (!owner.pressed || owner.isConsumed) break
                                if (owner.positionChanged()) {
                                    calculateChangeAndDelay(owner.position.x)
                                    owner.consume()
                                }
                            }
                        } finally {
                            job.cancel()
                        }
                    }
                }
            },
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Icon(
            imageVector = AppIcons.remove,
            contentDescription = null,
            tint = surface,
            modifier = Modifier
                .align(Alignment.CenterVertically)
                .size(36.dp)
        )
        Spacer(modifier = Modifier.weight(1f))
        Icon(
            imageVector = AppIcons.remove,
            contentDescription = null,
            tint = surface,
            modifier = Modifier
                .align(Alignment.CenterVertically)
                .size(18.dp)
        )
        Column(
            modifier = Modifier
                .align(Alignment.CenterVertically)
                .defaultMinSize(minWidth = 64.dp)
        ) {
            LightMediumLabel(
                text = stringResource(label).uppercase(),
                modifier = Modifier.align(Alignment.CenterHorizontally)
            )
            LightLargeText(
                text = value.toString(),
                modifier = Modifier.align(Alignment.CenterHorizontally)
            )
        }
        Icon(
            imageVector = Icons.Filled.Add,
            contentDescription = null,
            tint = surface,
            modifier = Modifier
                .align(Alignment.CenterVertically)
                .size(18.dp)
        )
        Spacer(modifier = Modifier.weight(1f))
        Icon(
            imageVector = Icons.Filled.Add,
            contentDescription = null,
            tint = surface,
            modifier = Modifier
                .align(Alignment.CenterVertically)
                .size(36.dp)
        )
    }
}

private const val MAX_DELAY = 400f
private const val MIN_DELAY = 32f

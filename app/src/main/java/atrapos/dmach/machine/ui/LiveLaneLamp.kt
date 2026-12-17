package atrapos.dmach.machine.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import kotlinx.coroutines.delay

@Composable
internal fun LiveLaneLamp(
    channel: Int,
    playhead: SequencerPlayhead,
    auditionPulse: Int,
    triggerPulse: Int,
    selected: Boolean,
    modifier: Modifier = Modifier
) {
    val triggerFlash = remember(channel) { Animatable(0f) }
    val initialTrigger = remember(channel) { triggerPulse }
    LaunchedEffect(channel, triggerPulse) {
        if (triggerPulse != initialTrigger) {
            triggerFlash.snapTo(1f)
            triggerFlash.animateTo(0f, tween(250, easing = LinearEasing))
        }
    }
    val initialPulse = remember(channel) { auditionPulse }
    var auditioning by remember(channel) { mutableStateOf(false) }
    LaunchedEffect(channel, auditionPulse) {
        if (auditionPulse != initialPulse) {
            auditioning = true
            delay(85)
            auditioning = false
        }
    }

    val colors = MaterialTheme.colorScheme
    Canvas(modifier) {
        val programmed = if (playhead.triggeredLanes and (1 shl channel) != 0) playhead.glow else 0f
        val glow = if (auditioning) 1f else maxOf(programmed, playhead.ratchetGlow[channel].floatValue)
        val radius = size.minDimension / 2f
        val flash = triggerFlash.value
        val green = Color(0xFF39FF65)
        val ring = if (selected) colors.primary else colors.outline
        drawCircle(if (flash > 0f) lerp(colors.surfaceVariant, green, flash) else ring, radius)
        drawCircle(colors.surface, radius * .78f)
        val lamp = if (flash > 0f) {
            lerp(colors.surfaceVariant, green, flash)
        } else {
            lerp(colors.surfaceVariant, colors.primary, glow)
        }
        drawCircle(lamp, radius * .58f)
    }
}

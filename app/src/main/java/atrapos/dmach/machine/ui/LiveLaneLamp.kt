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
import androidx.compose.ui.graphics.graphicsLayer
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

    val triggered by remember(playhead, channel) { playhead.observeLaneTrigger(channel) }
    val colors = MaterialTheme.colorScheme
    Canvas(modifier.graphicsLayer()) {
        val radius = size.minDimension / 2f
        val flash = triggerFlash.value
        val ring: Color
        val lamp: Color
        if (flash > 0f) {
            ring = lerp(colors.surfaceVariant, Color(0xFF39FF65), flash)
            lamp = ring
        } else {
            ring = if (selected) colors.primary else colors.outline
            val glow = if (auditioning) {
                1f
            } else {
                val programmed = if (triggered) playhead.glow else 0f
                maxOf(programmed, playhead.ratchetGlow[channel].floatValue)
            }
            lamp = lerp(colors.surfaceVariant, colors.primary, glow)
        }
        drawCircle(ring, radius)
        drawCircle(colors.surface, radius * .78f)
        drawCircle(lamp, radius * .58f)
    }
}

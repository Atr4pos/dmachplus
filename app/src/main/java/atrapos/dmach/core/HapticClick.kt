package atrapos.dmach.core

import androidx.compose.runtime.Composable
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback

@Composable
fun hapticClick(block: (() -> Unit)?): (() -> Unit)? {
    if (block == null) return null
    val haptic = LocalHapticFeedback.current
    return {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        block()
    }
}

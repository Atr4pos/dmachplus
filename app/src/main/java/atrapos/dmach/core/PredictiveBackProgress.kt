package atrapos.dmach.core

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState

@Composable
fun PredictiveBackProgress(
    onProgress: (Float) -> Unit,
    onBack: () -> Unit,
    enabled: Boolean = true
) {
    val currentOnProgress by rememberUpdatedState(onProgress)
    val currentOnBack by rememberUpdatedState(onBack)

    PredictiveBackHandler(enabled = enabled) { backEvents ->
        try {
            backEvents.collect { event ->
                currentOnProgress(event.progress)
            }
            currentOnBack()
        } finally {
            currentOnProgress(0f)
        }
    }
}

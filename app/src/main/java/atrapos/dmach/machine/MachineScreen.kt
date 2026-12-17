package atrapos.dmach.machine

import androidx.activity.compose.LocalActivity
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import atrapos.dmach.BuildConfig
import atrapos.dmach.MainActivity
import atrapos.dmach.machine.state.DraftAction
import atrapos.dmach.machine.state.DraftEdit
import atrapos.dmach.machine.state.FocusAction
import atrapos.dmach.machine.state.RetryAudioAction
import atrapos.dmach.machine.state.RetryFocusAction
import atrapos.dmach.machine.state.RetryLoadAction
import atrapos.dmach.machine.ui.Machine
import atrapos.dmach.playback.NativeSequencer
import atrapos.dmach.playback.RatchetCommand

@Composable
fun MachineScreen(
    navigateToPatch: (String?) -> Unit,
    viewModel: MachineViewModel = hiltViewModel()
) {
    val state by viewModel.viewState.collectAsStateWithLifecycle()
    val presetInfo by viewModel.presetInfo.collectAsStateWithLifecycle(initialValue = null)
    val currentState = presetInfo?.takeIf { it.second == state.lfoSource }?.let { (info, _) ->
        state.copy(title = info.title, bank = info.bank, tempo = info.tempo, swing = info.swing)
    } ?: state

    if (BuildConfig.DEBUG) {
        val activity = LocalActivity.current as? MainActivity
        val latest by rememberUpdatedState(currentState)
        DisposableEffect(activity) {
            val readState = { latest }
            activity?.benchmarkState = readState
            onDispose {
                if (activity != null && activity.benchmarkState === readState) activity.benchmarkState = null
            }
        }
    }

    val streamFailed by viewModel.audioStartFailed.collectAsStateWithLifecycle()
    val focusFailed by viewModel.focusFailed.collectAsStateWithLifecycle()
    val settingsFailed by viewModel.settingsFailed.collectAsStateWithLifecycle()
    if (state.loadFailed || streamFailed || focusFailed || settingsFailed) {
        val (message, retry) = when {
            state.loadFailed -> "Could not load the preset or open the audio engine." to RetryLoadAction
            streamFailed -> "Could not start audio." to RetryAudioAction
            settingsFailed -> "Could not read audio settings." to RetryFocusAction
            else -> "Could not monitor audio focus." to RetryFocusAction
        }
        AlertDialog(
            onDismissRequest = {},
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = { viewModel.onAction(retry) }) {
                    Text("Retry")
                }
            }
        )
        return
    }

    val soundNames by viewModel.recalledSoundNames.collectAsStateWithLifecycle()
    // Apply initial navigation after the preset has supplied its selected voice.
    var pendingFocus by remember(viewModel) { mutableStateOf<FocusAction?>(null) }
    val loaded = state.voiceSettings.isNotEmpty()
    val displayedSource = currentState.lfoSource
    LaunchedEffect(loaded, pendingFocus) {
        if (loaded) {
            pendingFocus?.let {
                pendingFocus = null
                viewModel.onAction(it)
            }
        }
    }
    Machine(
        confirmationSession = viewModel.confirmationSession,
        exports = viewModel.exports,
        soundName = soundNames[state.selectedChannel],
        state = currentState,
        onAction = { action ->
            if (action is FocusAction && (!loaded || pendingFocus != null)) {
                pendingFocus = action
            } else if (action is DraftAction) {
                if (loaded) viewModel.onAction(DraftEdit(displayedSource, action))
            } else {
                viewModel.onAction(action)
            }
        },
        onRatchetCommand = { channel, command, rate ->
            if (command != RatchetCommand.RATE || viewModel.isCurrentDraft(displayedSource)) {
                NativeSequencer.liveRatchet(channel, command.ordinal, rate)
            }
        },
        onClickPatch = navigateToPatch
    )
}

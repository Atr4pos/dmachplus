package atrapos.dmach.machine

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Snackbar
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Popup
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import atrapos.dmach.BuildConfig
import atrapos.dmach.MainActivity
import atrapos.dmach.R
import atrapos.dmach.machine.state.DraftAction
import atrapos.dmach.machine.state.DraftEdit
import atrapos.dmach.machine.state.FocusAction
import atrapos.dmach.machine.state.MachineProcessor.PlayRejection
import atrapos.dmach.machine.state.RetryAudioAction
import atrapos.dmach.machine.state.RetryFocusAction
import atrapos.dmach.machine.state.RetryLoadAction
import atrapos.dmach.machine.state.RetryNotificationAction
import atrapos.dmach.machine.ui.Machine
import atrapos.dmach.machine.ui.MachineTheme
import atrapos.dmach.machine.ui.MenuAction
import atrapos.dmach.machine.ui.MenuDialog
import atrapos.dmach.machine.ui.palette
import atrapos.dmach.playback.NativeSequencer
import atrapos.dmach.playback.RatchetCommand
import atrapos.dmach.settings.ThemeChoice

private class EditTouch {
    var start: Long? = null
}

@Composable
fun MachineScreen(
    navigateToPatch: (String?, ThemeChoice, Boolean) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: MachineViewModel = hiltViewModel()
) {
    val state by viewModel.viewState.collectAsStateWithLifecycle()
    val requestedPlay by viewModel.requestedPlay.collectAsStateWithLifecycle()
    val presetInfo by viewModel.presetInfo.collectAsStateWithLifecycle(initialValue = null)
    val currentState = presetInfo?.let { (info, source) -> state.withPresetInfo(info, source) } ?: state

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
    val palette = state.settings.theme.palette(state.settings.lightMode)
    if (state.loadFailed || streamFailed || focusFailed || settingsFailed) {
        val (message, retry) = when {
            state.loadFailed -> "Could not load the preset or open the audio engine." to RetryLoadAction
            streamFailed -> "Could not start audio." to RetryAudioAction
            settingsFailed -> "Could not load or apply audio settings." to RetryFocusAction
            else -> "Could not monitor audio focus." to RetryFocusAction
        }
        MachineTheme(palette) {
            MenuDialog(null, onDismiss = {}, compact = true, dismissible = false) {
                Text(message)
                MenuAction("Retry", { viewModel.onAction(retry) }, Modifier.fillMaxWidth())
            }
        }
        return
    }

    val soundNames by viewModel.recalledSoundNames.collectAsStateWithLifecycle()
    // Apply initial navigation after the preset has supplied its selected voice.
    var pendingFocus by remember(viewModel) { mutableStateOf<FocusAction?>(null) }
    val loaded = state.voiceSettings.isNotEmpty()
    val displayedSource = currentState.lfoSource
    val history by viewModel.editStatus.collectAsStateWithLifecycle()
    val touch = remember { EditTouch() }
    LaunchedEffect(loaded, pendingFocus) {
        if (loaded) {
            pendingFocus?.let {
                pendingFocus = null
                viewModel.onAction(it)
            }
        }
    }
    MachineTheme(palette) {
        Machine(
            // Observe without consuming. All updates from one stroke share a history entry.
            modifier = modifier.pointerInput(touch) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    touch.start = down.uptimeMillis
                    try {
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Final)
                        } while (event.changes.any { it.pressed })
                    } finally {
                        touch.start = null
                    }
                }
            },
            history = history?.takeIf { it.source == displayedSource },
            confirmationSession = viewModel.confirmationSession,
            exports = viewModel.exports,
            soundName = soundNames[state.selectedChannel],
            state = currentState,
            playRequested = requestedPlay != null,
            onTransport = viewModel.toggleTransport,
            onAction = { action ->
                if (action is FocusAction && (!loaded || pendingFocus != null)) {
                    pendingFocus = action
                } else if (action is DraftAction) {
                    if (loaded) viewModel.onAction(DraftEdit(displayedSource, action, touch.start))
                } else {
                    viewModel.onAction(action)
                }
            },
            onRatchetCommand = { channel, command, rate ->
                if (command != RatchetCommand.RATE || viewModel.isCurrentDraft(displayedSource)) {
                    NativeSequencer.liveRatchet(channel, command.ordinal, rate)
                }
            },
            onClickPatch = { bank -> navigateToPatch(bank, state.settings.theme, palette.lightMode) }
        )
        val notificationFailed by viewModel.notificationFailed.collectAsStateWithLifecycle()
        val rejection by viewModel.playRejection.collectAsStateWithLifecycle()
        val reason = rejection
        if (reason != null) {
            LaunchedEffect(reason) {
                kotlinx.coroutines.delay(3000L)
                viewModel.playRejection.compareAndSet(reason, null)
            }
            Popup(alignment = Alignment.BottomCenter) {
                Snackbar {
                    val message = when (reason) {
                        PlayRejection.FOCUS -> R.string.play_focus_denied
                        PlayRejection.SERVICE -> R.string.play_service_unavailable
                        PlayRejection.AUDIO -> R.string.play_audio_unavailable
                    }
                    Text(stringResource(message))
                }
            }
        } else if (notificationFailed) {
            var dismissed by remember { mutableStateOf(false) }
            if (!dismissed) {
                Popup(alignment = Alignment.BottomCenter) {
                    Snackbar(
                        action = {
                            TextButton(onClick = { viewModel.onAction(RetryNotificationAction) }) {
                                Text(stringResource(R.string.preset_retry))
                            }
                        },
                        dismissAction = {
                            TextButton(onClick = { dismissed = true }) {
                                Text(stringResource(R.string.notification_dismiss))
                            }
                        }
                    ) {
                        Text(stringResource(R.string.notification_outdated))
                    }
                }
            }
        }
    }
}

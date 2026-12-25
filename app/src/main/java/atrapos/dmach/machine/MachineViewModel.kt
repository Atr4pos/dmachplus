package atrapos.dmach.machine

import android.content.ContentResolver
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import atrapos.dmach.BuildConfig
import atrapos.dmach.StateViewModel
import atrapos.dmach.db.PatchRepository
import atrapos.dmach.machine.state.Action
import atrapos.dmach.machine.state.ErrorResult
import atrapos.dmach.machine.state.FailedPlaybackAction
import atrapos.dmach.machine.state.LoadAction
import atrapos.dmach.machine.state.MachineProcessor
import atrapos.dmach.machine.state.MachineStateReducer
import atrapos.dmach.machine.state.PlaybackAction
import atrapos.dmach.machine.state.PlaybackStartedAction
import atrapos.dmach.machine.state.Result
import atrapos.dmach.machine.state.SettingsAction
import atrapos.dmach.machine.state.ViewState
import atrapos.dmach.playback.ExportTiming
import atrapos.dmach.playback.RenderSnapshot
import atrapos.dmach.playback.RenderedWave
import atrapos.dmach.util.StartupDiagnostics
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel
class MachineViewModel @Inject constructor(
    processor: MachineProcessor,
    private val repository: PatchRepository
) : StateViewModel<Action, Result, ViewState>(
    processor = processor,
    reducer = MachineStateReducer,
    onError = { ErrorResult(it) },
    startViewState = ViewState(),
    LoadAction,
    PlaybackAction,
    SettingsAction
) {
    val exports = ExportSession(repository, processor, viewModelScope)
    val editStatus = processor.editStatus
    val audioStartFailed = processor.audioStartFailed
    val notificationFailed = processor.notificationFailed
    internal val requestedPlay = processor.requestedPlay
    internal val playRejection = processor.playRejection
    internal val toggleTransport: (StartupDiagnostics.PlayAttempt?) -> Unit = {
        onAction(processor.toggleTransport(it))
    }
    val focusFailed = processor.focusFailed
    val settingsFailed = processor.settingsFailed

    init {
        viewModelScope.launch {
            processor.deferredStarts.collect { target ->
                if (target != null) onAction(PlaybackStartedAction(target))
            }
        }
        viewModelScope.launch {
            processor.playbackFailures.collect { request ->
                if (request != null) onAction(FailedPlaybackAction(request))
            }
        }
    }

    val confirmationSession = java.util.UUID.randomUUID().toString()
    val recalledSoundNames = repository.recalledSoundNames
    val presetInfo = repository.presetInfoWithSource()

    fun isCurrentDraft(source: Long) = repository.draftRevision == source
}

// Keep the request across rotation without putting an entire preset in the saved-state Bundle.
class ExportSession(
    private val repository: PatchRepository,
    private val processor: MachineProcessor,
    private val scope: CoroutineScope
) {
    enum class Save { IDLE, COPYING, SAVED, FAILED }

    var save by mutableStateOf(Save.IDLE)
        private set

    fun cancelRender() = processor.cancelRender()

    // The ViewModel owns the writer and its terminal result across Activity recreation.
    fun saveTo(resolver: ContentResolver, uri: Uri, wave: RenderedWave?, source: File?) {
        if (save != Save.IDLE) return
        val expected = request
        val timing = if (BuildConfig.EXPORT_DIAGNOSTICS) ExportTiming() else null
        save = Save.COPYING
        scope.launch {
            save = try {
                check(expected != null && wave?.source == expected && wave.file == source)
                check(isCurrent(expected))
                timing?.mark("check")
                withContext(Dispatchers.IO) {
                    checkNotNull(source).inputStream().use { input ->
                        checkNotNull(resolver.openOutputStream(uri, "wt")).use { output ->
                            timing?.mark("open")
                            input.copyTo(output)
                            timing?.mark("copy")
                        }
                    }
                }
                timing?.mark("close")
                timing?.report("save", checkNotNull(source))
                Save.SAVED
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Save.FAILED
            }
        }
    }

    fun acknowledgeSave() {
        if (save == Save.SAVED || save == Save.FAILED) save = Save.IDLE
    }

    var request: RenderSnapshot? = null
        private set

    fun capture(state: ViewState) {
        request = repository.workingPatch?.let {
            RenderSnapshot(it, state.settings.fourNoteSynth, state.bypassedEffects, state.lfoSource)
        }
    }

    suspend fun isCurrent(source: RenderSnapshot): Boolean = try {
        processor.isCurrentRender(source)
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    fun clear() {
        request = null
    }
}

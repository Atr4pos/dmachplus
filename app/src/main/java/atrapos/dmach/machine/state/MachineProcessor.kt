package atrapos.dmach.machine.state

import atrapos.dmach.data.BassPitch
import atrapos.dmach.data.Channel
import atrapos.dmach.data.FocusEffect
import atrapos.dmach.data.Pan
import atrapos.dmach.data.Patch
import atrapos.dmach.data.Position
import atrapos.dmach.data.StepExpression
import atrapos.dmach.data.StepParameterChange
import atrapos.dmach.data.Synth
import atrapos.dmach.data.bassGate
import atrapos.dmach.data.defaultPatch
import atrapos.dmach.data.drumAxes
import atrapos.dmach.data.mutedSequence
import atrapos.dmach.data.withChanges
import atrapos.dmach.data.withPan
import atrapos.dmach.data.withSelectedSetting
import atrapos.dmach.db.PatchRepository
import atrapos.dmach.playback.AudioFocus
import atrapos.dmach.playback.PlayTarget
import atrapos.dmach.playback.PlaybackController
import atrapos.dmach.playback.PureData
import atrapos.dmach.playback.RenderedWave
import atrapos.dmach.playback.UnsupportedExportRate
import atrapos.dmach.playback.WaveExporter
import atrapos.dmach.playback.deleteUnclaimedExport
import atrapos.dmach.playback.editSequence
import atrapos.dmach.playback.recallInstrument
import atrapos.dmach.playback.recallPreset
import atrapos.dmach.settings.SettingsRepository
import atrapos.dmach.util.StartupDiagnostics
import kotlin.math.roundToInt
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapConcat
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flatMapMerge
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.retry
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class MachineProcessor(
    private val playbackController: PlaybackController,
    private val pureData: PureData,
    private val waveExporter: WaveExporter,
    private val audioFocus: AudioFocus,
    private val patchRepository: PatchRepository,
    private val settingsRepository: SettingsRepository,
    private val random: Randomizer = Randomizer.DEFAULT
) : (Flow<Action>) -> Flow<Result> {

    @Volatile
    private var renderJob: kotlinx.coroutines.Job? = null

    internal fun cancelRender() {
        renderJob?.cancel()
    }

    internal suspend fun isCurrentRender(source: atrapos.dmach.playback.RenderSnapshot) = waveExporter.isCurrent(source)
    internal val audioStartFailed get() = playbackController.audioStartFailed
    internal val notificationFailed get() = playbackController.notificationFailed
    internal val playbackFailures get() = playbackController.playbackFailures
    internal val focusFailed = MutableStateFlow(false)
    internal val settingsFailed = MutableStateFlow(false)

    private val channelTaps = ChannelTapTracker()
    private val transportMutex = Mutex()
    private val draftMutex = Mutex()
    private val history = EditHistory()
    internal val editStatus get() = history.status
    private var appliedSource = -1L
    private val pendingInstruments = mutableSetOf<Int>()

    @Volatile
    private var currentPlay: PlayTarget? = null
    private val transportRequested get() = currentPlay != null
    private val playAttempt get() = currentPlay?.attempt
    internal val requestedPlay = MutableStateFlow<PlayTarget?>(null)
    internal enum class PlayRejection { FOCUS, SERVICE, AUDIO }
    internal val playRejection = MutableStateFlow<PlayRejection?>(null)
    internal val deferredStarts get() = playbackController.deferredStarts

    // Called on the UI thread before enqueue. A queued Stop must never become a retry.
    internal fun toggleTransport(attempt: StartupDiagnostics.PlayAttempt? = null): TransportAction {
        playRejection.value = null
        val previous = requestedPlay.value
        if (previous != null) {
            previous.cancelled = true
            requestedPlay.compareAndSet(previous, null)
            return TransportAction(null, attempt)
        }
        val target = PlayTarget(attempt)
        requestedPlay.value = target
        return TransportAction(target, attempt)
    }

    private fun clearPlay(rejected: Boolean = false) {
        val previous = currentPlay ?: return
        if (rejected && !previous.cancelled) {
            playRejection.value = when {
                previous.serviceRejected -> PlayRejection.SERVICE
                audioFocus.denied() -> PlayRejection.FOCUS
                else -> PlayRejection.AUDIO
            }
        }
        previous.cancelled = true
        requestedPlay.compareAndSet(previous, null)
        currentPlay = null
    }

    private var stopPending = false
    private var playLossCount = 0L

    @Volatile
    private var hasAudioFocus = false
    private val touchMutex = Mutex()
    private var drumPressChannel = -1
    private data class PendingBass(
        val focus: AudioFocus.DelayedTouch,
        val send: () -> Unit
    )
    private var pendingBass: PendingBass? = null
    private data class PendingLiveNotes(
        val focus: AudioFocus.DelayedTouch,
        val notes: List<Int>
    )
    private val pendingLiveNotes = mutableMapOf<Int, PendingLiveNotes>()

    @Volatile
    private var fourNoteSynth = false
    private var appliedFourNoteSynth: Boolean? = null
    private var armedStepChannel = -1
    private var armedStep = -1
    private var liveKeys: List<Int> = emptyList()
    private var bassTouches: List<Position?> = emptyList()
    private var heldKeys: List<Int> = emptyList()
    private var copiedStep: Triple<Int, Int, StepExpression>? = null
    private var gainDragRemainder = 0f

    override fun invoke(actions: Flow<Action>): Flow<Result> = dispatchActions(actions, ::branches)

    private fun branches(actions: Flow<Action>): List<Flow<Result>> = listOf(
        actions.filterIsInstance<LoadAction>().flatMapMerge {
            // Drain notifications even while an edit is waiting for the repository lock.
            patchRepository.instrumentRecalls.buffer(kotlinx.coroutines.channels.Channel.UNLIMITED)
        }.processDraft { input ->
            input.filter {
                // A recall cannot initialize the rest of a pending full preset.
                // Its edits are already included when load reads the latest draft.
                appliedSource >= patchRepository.fullLoadSource && it.third > appliedSource
            }.onEach { (patch, channel, source) ->
                pendingInstruments.add(channel)
                // Retry only undelivered voices, never the import or the full preset.
                val pending = pendingInstruments.iterator()
                while (pending.hasNext()) {
                    val voice = pending.next()
                    val sent = try {
                        deliverInstrument(patch, voice, source)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        deliverInstrument(patch, voice, source)
                    }
                    if (!sent) return@onEach
                    pending.remove()
                }
            }.filter { it.third == patchRepository.draftRevision }.computeResult { (patch, _, source) ->
                channelTaps.reset()
                appliedSource = source
                history.select(source)
                patchResult(patch, source)
            }
        },
        // One subscription orders capture, working-copy edits, audio sends and results.
        // Capture hits inside their handlers before waiting on the repository.
        actions.filter {
            it is DraftEdit ||
                it is DraftAction ||
                it is TransportAction ||
                it is ReleaseBassPadAction ||
                it is BassPerformanceAction ||
                it is SynthKeyboardAction ||
                it is FocusAction ||
                it is SelectChannelAction ||
                it is SelectSettingAction ||
                it is LiveDrumAction
        }.processDraft { input ->
            input.transform<Action, Result> { incoming ->
                val edit = incoming as? DraftEdit
                val action = edit?.action ?: incoming
                val revision = edit?.source ?: when (action) {
                    is LiveNotesAction, is DrumHitAction, is BassTouchesAction, is SynthNotesAction ->
                        patchRepository.draftRevision
                    else -> null
                }
                val draftSource = patchRepository.draftRevision
                if (revision != null && revision != draftSource) return@transform
                val previousDraft = patchRepository.workingPatch
                when (action) {
                    is ChangeTempoAction -> emitAll(changeTempo(action, revision, edit?.gesture == null))
                    FinishTempoAction -> {
                        updatePlaybackInfo()
                        return@transform
                    }
                    is RestoreEditAction -> {
                        var tempoChanged = false
                        val restored = patchRepository.updateDraft(draftSource) { previous ->
                            val target = history.restore(draftSource, action.redo, previous) ?: return@updateDraft null
                            // A rejected batch must leave both the diff baseline and history intact.
                            pureData.restoreEdit(previous, target, history.singleCell)
                            tempoChanged = previous.tempo != target.tempo
                            target
                        } ?: return@transform
                        history.applied()
                        if (tempoChanged) updatePlaybackInfo()
                        emit(
                            patchResult(restored, draftSource).copy(
                                steps = restored.steps,
                                tempo = restored.tempo,
                                swing = restored.swing
                            )
                        )
                        return@transform
                    }
                    is TransportAction -> transportMutex.withLock {
                        if (action.target?.cancelled == true) {
                            action.attempt?.log("cancelled before dispatch")
                            emit(PlaybackResult(false))
                            return@withLock
                        }
                        playbackController.consumePlaybackFailure()
                        action.attempt?.log(if (action.target != null) "play" else "stop target=${playAttempt?.id}")
                        if (action.target == null) {
                            clearPlay()
                        } else {
                            currentPlay = action.target
                            if (stopPending) clearPlay()
                        }
                        if (transportRequested) playLossCount = audioFocus.permanentLosses
                        updatePlayback(hasAudioFocus, requestFocus = transportRequested)
                    }
                    is BassTouchesAction -> {
                        val positions = action.positions.take(4)
                        val active = positions.any { it != null }
                        // Pause and pointer cancellation can both finish the same gesture.
                        if (!active && bassTouches.none { it != null }) return@transform
                        val changed = positions.withIndex().lastOrNull { (index, position) ->
                            position != null && position.x != bassTouches.getOrNull(index)?.x
                        }?.value
                        val pressed = positions.indices.any {
                            positions[it] != null && bassTouches.getOrNull(it) == null
                        }
                        bassTouches = positions
                        if (pressed) {
                            val notes = positions.mapNotNull {
                                it?.let { position ->
                                    BassPitch.LOWEST_MIDI_NOTE + BassPitch.index(BassPitch.toPadPosition(position.x))
                                }
                            }.distinct()
                            editArmedBassStep(notes, revision)?.let { patch ->
                                // Preserve the shared random stream formerly used for the sequence ID.
                                random.nextInt()
                                emit(PerformanceResult(patch.performance))
                            }
                        }
                        val performance = if (changed != null) {
                            val patch = patchRepository.updateDraft(revision) { old ->
                                val bass = old.channels[6]
                                old.copy(
                                    channels = old.channels.set(
                                        6,
                                        bass.copy(
                                            settings = bass.settings.map {
                                                if (it.hIndex == 0) it.copy(x = changed.x) else it
                                            }
                                        )
                                    )
                                )
                            } ?: return@transform
                            pureData.changeExpression(patch.performance.expression)
                            // Fretboard touches use fixed level; channel gain stays the master.
                            patch.channels[6].settings.firstOrNull { it.hIndex == 0 }?.let {
                                pureData.changeSetting("bas", it)
                            }
                            patch.performance
                        } else {
                            null
                        }
                        previewBass(active, pressed || changed != null) {
                            pureData.bassTouches(positions)
                        }
                        performance?.let { emit(PerformanceResult(it)) }
                    }
                    is LiveNotesAction -> {
                        // Only audition and capture need to be atomic with focus changes.
                        val recorded = touchMutex.withLock {
                            if (!prepareLiveNotes(action)) return@withLock emptyList<Int>()
                            if (action.recording && action.attack && action.notes.isNotEmpty()) {
                                // The native call auditions and captures before the next lane tick.
                                val notes = liveChord(action.notes)
                                val sounding = if (action.soundingNotes === action.notes) {
                                    notes
                                } else {
                                    liveChord(action.soundingNotes)
                                }
                                pureData.recordLiveNotes(action.channel, notes, sounding, action.overdub)
                            } else {
                                sendLiveNotes(action.channel, action.soundingNotes)
                                emptyList()
                            }
                        }
                        if (recorded.isNotEmpty()) {
                            lateinit var before: Patch
                            val patch = patchRepository.updateDraft(revision) {
                                before = it
                                it.withStepNotes(action.channel, recorded.first(), recorded.drop(1), recorded = true)
                            } ?: return@transform
                            pureData.changeSingleStep(before, patch, action.channel, recorded.first())
                            emit(ChangeSequenceResult(random.nextInt(), patch.sequence))
                            emit(PerformanceResult(patch.performance))
                        }
                    }
                    DisarmStepAction -> {
                        armedStepChannel = -1
                        armedStep = -1
                        emit(DisarmStepResult)
                    }
                    is KeyboardStepAction -> {
                        val (channel, step) = action.target
                        if (channel !in 6..7 || channel != armedStepChannel || step != armedStep) return@transform
                        lateinit var before: Patch
                        val patch = patchRepository.updateDraft(revision) {
                            before = it
                            it.editKeyboardStep(action)
                        } ?: return@transform
                        if (patch.sequence !== before.sequence) {
                            pureData.changeSingleStep(before, patch, channel, step)
                            emit(ChangeSequenceResult(random.nextInt(), patch.sequence))
                        } else {
                            pureData.changeEditedStep(
                                before.performance.expression,
                                patch.performance.expression,
                                channel,
                                step
                            )
                        }
                        emit(PerformanceResult(patch.performance))
                    }
                    is ArmStepAction -> {
                        if (action.copyStep) {
                            val (patch, source) = patchRepository.currentDraft()
                            if (revision != null && revision != source) return@transform
                            copiedStep = Triple(action.channel, action.step, patch.performance.expression)
                        }
                        val target = if (action.channel in 6..7 && action.step in 0 until Patch.STEPS) {
                            armedStepChannel = action.channel
                            armedStep = action.step
                            ArmedStep(action.channel, action.step)
                        } else {
                            null
                        }
                        emit(ArmStepResult(target, clipboardReady = copiedStep != null))
                    }
                    ReleaseBassPadAction -> {
                        touchMutex.withLock {
                            pendingLiveNotes.clear()
                            pureData.releaseBassPad()
                        }
                        emit(ChangePositionResult)
                    }
                    is CopyStepAction -> {
                        val (patch, source) = patchRepository.currentDraft()
                        if (revision != null && revision != source) return@transform
                        copiedStep = Triple(action.channel, action.step, patch.performance.expression)
                    }
                    is PasteStepAction -> {
                        val source = copiedStep
                        if (source != null) {
                            val (from, sourceStep, expression) = source
                            val channel = action.channel
                            val step = action.step
                            val changes = buildList<StepParameterChange> {
                                add(StepParameterChange.Gain(channel, step, expression.velocity(from, sourceStep)))
                                if (channel < 6 && from < 6) {
                                    add(
                                        StepParameterChange.DrumPitch(
                                            channel,
                                            step,
                                            expression.drumPitchOffset(from, sourceStep),
                                            expression.drumSemitone(from, sourceStep)
                                        )
                                    )
                                } else if (channel >= 6 && from >= 6) {
                                    val note = expression.note(from, sourceStep)
                                    val notes = when {
                                        channel == from -> expression.pitchedNotes(from, sourceStep)
                                        note < 0 -> emptyList()
                                        channel == 6 -> listOf(note.coerceIn(24, 96))
                                        else -> listOf(note.coerceIn(Synth.LOWEST_MIDI_NOTE, Synth.HIGHEST_MIDI_NOTE))
                                    }
                                    add(StepParameterChange.Notes(channel, step, notes))
                                }
                            }
                            lateinit var before: StepExpression
                            val patch = patchRepository.updateDraft(revision) { patch ->
                                if (revision != null && !patch.hasHit(channel, step)) return@updateDraft null
                                before = patch.performance.expression
                                val updated = before.withChanges(changes)
                                patch.copy(performance = patch.performance.copy(expression = updated))
                            } ?: return@transform
                            pureData.editSequence {
                                changeEditedStep(before, patch.performance.expression, channel, step)
                            }
                            emit(PerformanceResult(patch.performance))
                        } else {
                            emit(PerformanceResult(patchRepository.unsavedPatch().performance))
                        }
                    }
                    is BassPerformanceAction -> pureData.bassPerformance(action.hold, action.sustain)
                    is StepGainDragAction -> {
                        // A hold can paste and start dragging before Compose sees the new gain.
                        // Apply each movement after the paste, keeping only sub-unit motion.
                        if (action.first) gainDragRemainder = 0f
                        var changed = false
                        val patch = changeStepParameters(revision, action.channel, action.step) { current ->
                            val gain = current.performance.expression.velocity(action.channel, action.step)
                            val raw = (gain + gainDragRemainder + action.delta).coerceIn(0f, 100f)
                            val next = raw.roundToInt()
                            gainDragRemainder = raw - next
                            if (next == gain) return@changeStepParameters emptyList()
                            changed = true
                            listOf(StepParameterChange.Gain(action.channel, action.step, next))
                        } ?: return@transform
                        if (changed) emit(PerformanceResult(patch.performance))
                    }
                    is StepVelocityAction -> {
                        val patch = changeStepParameters(revision, action.channel, action.step) { current ->
                            if (action.livePreset != null) {
                                val index = Patch.sequenceIndex(action.channel, action.step)
                                if (current.presetKey != action.livePreset ||
                                    current.sequence[index] and Patch.sequenceMask(action.channel) == 0
                                ) {
                                    return@changeStepParameters emptyList()
                                }
                            }
                            listOf(StepParameterChange.Gain(action.channel, action.step, action.velocity))
                        } ?: return@transform
                        emit(PerformanceResult(patch.performance))
                    }
                    is StepNoteAction -> {
                        val patch = changeStepParameters(revision, action.channel, action.step) { patch ->
                            listOf(stepNoteChange(patch, action))
                        } ?: return@transform
                        emit(PerformanceResult(patch.performance))
                    }
                    is SynthNotesAction -> {
                        val previousKeys = if (action.held) heldKeys else liveKeys
                        val pressed = action.notes.lastOrNull { it !in previousKeys }
                        if (action.held) heldKeys = action.notes else liveKeys = action.notes
                        if (pressed != null) {
                            var targeted = false
                            val step = armedStep
                            lateinit var before: StepExpression
                            val patch = patchRepository.updateDraft(revision) { patch ->
                                before = patch.performance.expression
                                targeted = !action.held && hasArmedStep(patch, 7)
                                val expression = if (targeted) before.withSynthNotes(step, action.notes) else before
                                patch.copy(
                                    performance = patch.performance.copy(
                                        expression = expression,
                                        synth = patch.performance.synth.copy(lastNote = pressed)
                                    )
                                )
                            } ?: return@transform
                            history.audition()
                            pureData.changeSynthFallback(pressed)
                            if (targeted) {
                                pureData.changeEditedStep(before, patch.performance.expression, 7, step)
                            } else {
                                pureData.changeExpression(patch.performance.expression)
                            }
                            emit(PerformanceResult(patch.performance))
                        }
                        if (action.notes.isNotEmpty()) audioFocus.requestAudioFocus()
                        if (action.held) {
                            val patch = patchRepository.updateDraft(revision) {
                                it.copy(
                                    performance = it.performance.copy(
                                        synth = it.performance.synth.copy(notes = action.notes)
                                    )
                                )
                            } ?: return@transform
                            val performance = patch.performance
                            pureData.synthNotes(if (performance.synth.hold) action.notes else emptyList(), true)
                            emit(PerformanceResult(performance))
                        } else {
                            pureData.synthNotes(action.notes, false)
                        }
                    }
                    else -> emitAll(orderedEdit(action, revision))
                }
                val updated = patchRepository.workingPatch
                if (previousDraft != null && updated != null && draftSource == patchRepository.draftRevision) {
                    history.record(draftSource, edit?.gesture, action, previousDraft, updated)
                }
            }
        },
        actions.filterIsInstance<PanicAction>().process { input ->
            input.transform<PanicAction, Result> {
                transportMutex.withLock {
                    clearPendingTouches()
                    try {
                        playbackController.panic()
                    } catch (error: PlaybackController.PanicRestartException) {
                        playAttempt?.log("panic.failed")
                        clearPlay()
                        emit(PlaybackResult(false))
                        throw error
                    }
                }
            }
        },
        actions.filterIsInstance<CutEffectsAction>().process { input ->
            input.transform<CutEffectsAction, Result> { playbackController.cutEffects() }
        },
        actions.filterIsInstance<SetEffectBypassAction>().process { input ->
            input.map { EffectBypassResult(playbackController.setEffectBypass(it.effect, it.bypass)) }
        },
        actions.filterIsInstance<DebugAction>().process(debug),
        actions.filter { it == LoadAction || it == RetryLoadAction }
            .onStart { StartupDiagnostics.event("load.subscribed") }
            .flatMapLatest {
                load(flowOf(LoadAction)).catch { error ->
                    if (error is CancellationException || error !is Exception) throw error
                    playbackController.markPresetFailed()
                    emit(LoadFailedResult(error))
                }
            },
        actions.filterIsInstance<RetryAudioAction>().process { input ->
            input.transform { playbackController.retryAudio() }
        },
        actions.filterIsInstance<RetryNotificationAction>().process { input ->
            input.transform { playbackController.retryNotification() }
        },
        actions.filterIsInstance<PlaybackStartedAction>().transform { action ->
            transportMutex.withLock {
                val target = action.target
                if (currentPlay === target && !target.cancelled && !target.waiting && hasAudioFocus) {
                    emit(PlaybackResult(true))
                }
            }
        },
        actions.filterIsInstance<FailedPlaybackAction>().transform { action ->
            transportMutex.withLock {
                if (playbackController.consumePlaybackFailure(action.request) && transportRequested) {
                    playAttempt?.log("request.failed")
                    clearPlay(rejected = true)
                    emit(PlaybackResult(false))
                }
            }
        },
        actions.filterIsInstance<ResumeAction>().flatMapLatest { action -> flowOf(action).process(resume) },
        playback(actions.filter { it == PlaybackAction || it == RetryFocusAction }.map { PlaybackAction }),
        settings(actions.filter { it == SettingsAction || it == RetryFocusAction }.map { SettingsAction }),
        actions.filterIsInstance<SettingsEdit>().process(changeSettings),
        actions.filterIsInstance<ConfigAction>().process(config),
        actions.filterIsInstance<ExportAction>().process(export),
        actions.filterIsInstance<ExportFileAction>().process(exportFile),
        actions.filterIsInstance<DismissAction>().process(dismiss)
    )

    // Refresh IDs shared the randomizer with musical edits. Keep subsequent draws in order.
    private fun advanceEditorDraws(count: Int) {
        repeat(count) { random.nextInt() }
    }

    private fun patchResult(patch: Patch, source: Long): ChangePatchResult =
        ChangePatchResult(
            lfoSource = source,
            voiceSettings = patch.channels.map { it.settings },
            voicePans = patch.channels.map { it.pan },
            effects = patch.effects,
            voiceSends = patch.channels.map {
                it.voiceSends()
            },
            performance = patch.performance,
            sequenceId = random.nextInt().also { advanceEditorDraws(2) },
            sequence = patch.sequence,
            pan = patch.channel.pan,
            position = patch.channel.setting.position,
            bassGate = patch.bassGate()
        )

    private fun orderedEdit(action: Action, revision: Long?): Flow<Result> = when (action) {
        is VoiceSoundAction -> changeVoiceSound(action, revision)
        is BassGainAction -> changeVoiceAxis(6, 9, action.value, revision)
        is DrumParameterAction -> changeVoiceAxis(action.channel, action.parameter, action.value, revision)
        is AssignDrumPadAction -> flowOf(action)
            .modifyPatch(revision) { edit, patch ->
                if (edit.channel !in 0..5) return@modifyPatch patch
                val axes = edit.axes
                val settings = patch.channels[edit.channel].settings
                if (axes != null && !axes.availableIn(settings)) return@modifyPatch patch
                val tracks = patch.performance.tracks.toMutableList()
                tracks[edit.channel] = tracks[edit.channel].copy(drumPad = axes)
                patch.copy(performance = patch.performance.copy(tracks = tracks))
            }
            .map { PerformanceResult(it.patch.performance) }
        is MoveDrumPadAction -> moveDrumPad(action, revision)
        is BassParameterAction -> flow {
            val patch = patchRepository.updateDraft(revision) {
                it.copy(
                    performance = it.performance.copy(
                        bass = it.performance.bass.withValue(action.parameter, action.value)
                    )
                )
            } ?: return@flow
            pureData.changeBassParameter(action.parameter, patch.performance.bass.values[action.parameter])
            emit(PerformanceResult(patch.performance))
        }
        is SynthParameterAction -> flow {
            val patch = patchRepository.updateDraft(revision) {
                it.copy(
                    performance = it.performance.copy(
                        synth = it.performance.synth.withValue(action.parameter, action.value)
                    )
                )
            } ?: return@flow
            pureData.changeSynthParameter(action.parameter, patch.performance.synth.values[action.parameter])
            emit(PerformanceResult(patch.performance))
        }
        is SynthKeyboardAction -> flow {
            var holdChanged = false
            val patch = patchRepository.updatePatch {
                holdChanged = it.performance.synth.hold != action.hold
                it.copy(
                    performance = it.performance.copy(
                        synth = it.performance.synth.copy(hold = action.hold, octave = action.octave)
                    )
                )
            }
            val synth = patch.performance.synth
            // Moving the keyboard viewport must leave live and latched notes untouched.
            if (holdChanged) {
                pureData.synthNotes(emptyList(), false)
                pureData.synthNotes(if (synth.hold) synth.notes else emptyList(), true)
                if (synth.hold && synth.notes.isNotEmpty()) audioFocus.requestAudioFocus()
            }
            emit(PerformanceResult(patch.performance))
        }
        is ChangeLfoAction -> flow {
            val updated = patchRepository.updateLfo(action.source, action.index, action.edit) {
                pureData.changeLfo(action.index, it)
            }
            if (updated != null) emit(LfoResult(action.source, updated.lfos))
        }
        is ChangeEffectsAction -> changeEffects(action, revision)
        is FocusAction -> focus(flowOf(action))
        is ChangeSequenceAction -> changeSequence(action, revision)
        is ToggleLiveStepAction -> flow {
            val channel = action.channel
            val step = action.step
            lateinit var before: Patch
            val patch = patchRepository.updateDraft(revision) { current ->
                if (current.presetKey != action.presetKey ||
                    step >= current.performance.tracks[channel].effectiveLength(current.steps)
                ) {
                    return@updateDraft null
                }
                val index = Patch.sequenceIndex(channel, step)
                val mask = Patch.sequenceMask(channel)
                val bits = current.sequence[index] xor mask
                before = current
                val changes = buildList {
                    add(StepParameterChange.Gain(channel, step, StepExpression.DEFAULT_VELOCITY))
                    val removed = bits and mask == 0
                    if (channel < 6 && removed) {
                        add(StepParameterChange.DrumPitch(channel, step, 0, 0))
                    } else if (channel >= 6 && removed) {
                        add(StepParameterChange.Notes(channel, step, emptyList()))
                    } else if (channel >= 6 && current.performance.expression.note(channel, step) == -1) {
                        add(StepParameterChange.Notes(channel, step, listOf(defaultStepNote(current, channel))))
                    }
                }
                val expression = current.performance.expression.withChanges(changes)
                current.copy(
                    sequence = current.sequence.set(index, bits),
                    performance = current.performance.copy(expression = expression)
                )
            } ?: return@flow
            pureData.changeSingleStep(before, patch, channel, step)
            emit(ChangeSequenceResult(random.nextInt(), patch.sequence))
            emit(PerformanceResult(patch.performance))
        }
        is SelectChannelAction -> selectChannel(flowOf(action))
        is ChannelTapAction -> tapChannel(action, revision)
        is SelectSettingAction -> selectSetting(flowOf(action))
        is ChangePanAction -> changePan(action, revision)
        is ChangeSwingAction -> changeSwing(action, revision)
        is LiveDrumAction -> flow {
            touchMutex.withLock {
                if (audioFocus.requestTouchFocus().granted) {
                    enableTouchAudio()
                    pureData.liveDrumHit(action.channel, action.semitone)
                }
            }
        }
        is DrumHitAction -> flow {
            // Timing belongs to this press. A delayed or denied focus request must not replay a drum hit later.
            val press = action.gesture == DrumHitGesture.PRESS
            val filled = if (press || action.gesture == DrumHitGesture.TAP) {
                touchMutex.withLock {
                    if (press) drumPressChannel = -1
                    if (!audioFocus.requestTouchFocus().granted) return@flow
                    enableTouchAudio()
                    if (press) drumPressChannel = action.channel
                    pureData.drumHit(action.channel, action.gesture.command, action.semitone)
                }
            } else {
                if (action.gesture == DrumHitGesture.HOLD && drumPressChannel != action.channel) return@flow
                if (action.gesture == DrumHitGesture.RELEASE && drumPressChannel == action.channel) {
                    drumPressChannel = -1
                }
                pureData.drumHit(action.channel, action.gesture.command, action.semitone)
            }
            if (filled == 0L) return@flow
            val channel = action.channel
            val mask = Patch.sequenceMask(channel)
            var changes = emptyList<StepParameterChange>()
            val patch = patchRepository.updateDraft(revision) { current ->
                if (current.presetKey != action.presetKey) return@updateDraft null
                val sequence = current.sequence.builder()
                changes = buildList {
                    for (step in 0 until Patch.STEPS) {
                        if ((filled ushr step) and 1L == 0L) continue
                        val index = Patch.sequenceIndex(channel, step)
                        if (sequence[index] and mask != 0) continue
                        sequence[index] = sequence[index] or mask
                        add(StepParameterChange.Gain(channel, step, 100))
                        add(StepParameterChange.DrumPitch(channel, step, 0, action.semitone))
                    }
                }
                val expression = current.performance.expression.withChanges(changes)
                current.copy(
                    sequence = sequence.build(),
                    performance = current.performance.copy(expression = expression)
                )
            } ?: return@flow
            if (changes.isEmpty()) return@flow
            pureData.editSequence {
                changeStepExpressions(patch.performance.expression, changes)
                changeSequence(patch.mutedSequence(), patch.sequence)
            }
            emit(ChangeSequenceResult(random.nextInt(), patch.sequence))
            emit(PerformanceResult(patch.performance))
        }
        is TrackVolumeAction -> flowOf(action)
            .modifyPatch(revision) { edit, patch ->
                val tracks = patch.performance.tracks.toMutableList()
                tracks[edit.channel] = tracks[edit.channel].copy(volume = edit.volume)
                patch.copy(performance = patch.performance.copy(tracks = tracks))
            }
            .sendToPureData { updated ->
                pureData.changeMixerGain(action.channel, updated.patch.performance.tracks[action.channel].mixerGain())
            }
            .map { PerformanceResult(it.patch.performance) }
        is RatchetRateAction -> flowOf(action)
            .modifyPatch(revision) { edit, patch ->
                if (patch.presetKey != edit.presetKey) return@modifyPatch patch
                val tracks = patch.performance.tracks.toMutableList()
                tracks[edit.channel] = tracks[edit.channel].copy(ratchetRate = edit.rate)
                patch.copy(performance = patch.performance.copy(tracks = tracks))
            }
            .map { PerformanceResult(it.patch.performance) }
        is LiveArmAction -> flow {
            val updated = patchRepository.updateDraft(revision) { patch ->
                if (patch.presetKey != action.presetKey) return@updateDraft null
                val track = patch.performance.tracks[action.channel]
                val next = when (action.control) {
                    LiveArm.RATCHET -> track.copy(ratchetArmed = action.armed)
                    LiveArm.RANDOM -> track.copy(randomArmed = action.armed)
                }
                if (next == track) return@updateDraft null
                val tracks = patch.performance.tracks.toMutableList()
                tracks[action.channel] = next
                val performance = patch.performance.copy(tracks = tracks)
                if (action.control == LiveArm.RANDOM) pureData.changeRandomArms(performance)
                patch.copy(performance = performance)
            } ?: return@flow
            emit(PerformanceResult(updated.performance))
        }
        is AssignLivePadAction -> flowOf(action)
            .modifyPatch(revision) { edit, patch ->
                if (patch.presetKey != edit.presetKey) return@modifyPatch patch
                val tracks = patch.performance.tracks.toMutableList()
                val track = tracks[edit.channel]
                // Repair obsolete IDs from the visible axes, unless another queued edit already changed them.
                val latest = track.livePads[edit.pad]
                val current = if (latest == null || latest == edit.stored) edit.displayed else latest
                val assignment = if (edit.horizontal) {
                    current.copy(x = edit.destination, y = current.y?.takeUnless { it == edit.destination })
                } else {
                    if (edit.destination == current.x) return@modifyPatch patch
                    current.copy(y = edit.destination)
                }
                tracks[edit.channel] = track.copy(livePads = track.livePads + (edit.pad to assignment))
                patch.copy(performance = patch.performance.copy(tracks = tracks))
            }
            .map { PerformanceResult(it.patch.performance) }
        is TrackLengthAction -> flow {
            var expanded = false
            val patch = patchRepository.updateDraft(revision) { current ->
                val steps = current.steps.expandedForLane(action.length)
                expanded = steps != current.steps
                val tracks = current.performance.tracks.mapIndexed { channel, track ->
                    when {
                        channel == action.channel -> track.copy(lengthOverride = action.length)
                        expanded -> track.copy(lengthOverride = track.effectiveLength(current.steps))
                        else -> track
                    }
                }
                current.copy(steps = steps, performance = current.performance.copy(tracks = tracks))
            } ?: return@flow
            if (expanded) {
                pureData.editSequence {
                    patch.performance.tracks.forEachIndexed { channel, track ->
                        changeTrackLength(channel, track.lengthOverride)
                    }
                    changeSteps(patch.steps)
                }
                emit(ChangeStepsResult(patch.steps, random.nextInt(), patch.performance))
            } else {
                pureData.changeTrackLength(action.channel, action.length)
                emit(PerformanceResult(patch.performance))
            }
        }
        is DeletePageAction -> flow {
            val patch = patchRepository.updateDraft(revision) { current ->
                if (current.steps != action.expectedSteps || !current.steps.canDeletePage(action.page)) {
                    return@updateDraft null
                }
                current.deletePage(action.page)
            } ?: return@flow
            armedStepChannel = -1
            armedStep = -1
            pureData.editSequence {
                changeExpression(patch.performance.expression)
                changeSequence(patch.mutedSequence(), patch.sequence)
                if (patch.steps != action.expectedSteps) changeSteps(patch.steps)
            }
            emit(DeletePageResult(random.nextInt(), patch.sequence, patch.steps, patch.performance))
        }
        is ChangeStepsAction -> changeSteps(action, revision)
        is ChangePatchAction -> changePatch(action, revision)
        else -> error("Not an ordered edit: $action")
    }

    private suspend fun deliverInstrument(patch: Patch, channel: Int, source: Long) = touchMutex.withLock {
        // A later instrument event carries both voices. A full load supersedes the pending set.
        if (source != patchRepository.draftRevision) return@withLock false
        pendingLiveNotes.remove(channel)
        if (channel == 7) {
            liveKeys = emptyList()
            heldKeys = emptyList()
        } else {
            pendingBass = null
            bassTouches = emptyList()
        }
        pureData.recallInstrument(patch, channel)
        true
    }

    private val debug: (Flow<DebugAction>) -> Flow<DebugResult> = { actions ->
        actions
            .computeResult { action ->
                DebugResult(debug = !action.debug)
            }
    }

    private val load: (Flow<LoadAction>) -> Flow<Result> = { actions ->
        actions
            .onEach {
                StartupDiagnostics.event("load.received patch.open.request")
                playbackController.openPatch()
                StartupDiagnostics.event("load.patch.opened")
            }
            .retry(1) { it is Exception && it !is CancellationException }
            .flatMapMerge {
                StartupDiagnostics.event("load.activePatch.collect")
                patchRepository.activePatchWithSource()
            }
            .processDraft { input ->
                input
                    .mapNotNull { snapshot ->
                        // A newer full selection has its own emission. Include any instrument
                        // edits already committed to this selection before sending the batch.
                        if (snapshot.second < patchRepository.fullLoadSource) return@mapNotNull null
                        if (snapshot.second == patchRepository.draftRevision) {
                            snapshot
                        } else {
                            patchRepository.currentDraft()
                        }
                    }
                    .onEach {
                        StartupDiagnostics.event("load.activePatch.received")
                        drumPressChannel = -1
                        channelTaps.reset()
                        clearPendingTouches()
                        armedStepChannel = -1
                        armedStep = -1
                        liveKeys = emptyList()
                        bassTouches = emptyList()
                        heldKeys = it.first.performance.synth.notes
                    }
                    .filter { (patch, source) ->
                        touchMutex.withLock {
                            if (source < patchRepository.fullLoadSource) return@withLock false
                            StartupDiagnostics.timed("load.preset.recall") {
                                pureData.recallPreset(patch, fourNoteSynth, hasAudioFocus)
                            }
                            true
                        }
                    }
                    .retry(1) { it is Exception && it !is CancellationException }
                    .filter { (_, source) -> source >= patchRepository.fullLoadSource }
                    .onEach { (patch, _) ->
                        playbackController.markPresetReady()
                        playbackController.updateInfo(patch.title, patch.tempo)
                        try {
                            playbackController.resumeAudio()
                        } catch (_: PlaybackController.StreamStartException) {
                            // The controller exposes stream retry separately. The preset was applied.
                        }
                        StartupDiagnostics.event("load.audio.resumed")
                    }
                    .computeResult<Pair<Patch, Long>, Result> { (patch, source) ->
                        appliedSource = source
                        pendingInstruments.clear()
                        history.select(source)
                        val channel = patch.channel
                        LoadResult(
                            lfoSource = source,
                            voiceSettings = patch.channels.map { it.settings },
                            voicePans = patch.channels.map { it.pan },
                            bypassedEffects = playbackController.bypassedEffects,
                            performance = patch.performance,
                            effects = patch.effects,
                            voiceSends = patch.channels.map {
                                it.voiceSends()
                            },
                            title = patch.title,
                            bank = patch.bank,
                            sequenceId = random.nextInt().also { advanceEditorDraws(2) },
                            sequence = patch.sequence,
                            mutedChannels = patch.mutedChannels,
                            selectedChannel = patch.selectedChannel,
                            selectedSetting = channel.selectedSetting,
                            settingsSize = channel.settings.size,
                            hText = channel.setting.hText,
                            vText = channel.setting.vText,
                            position = channel.setting.position,
                            pan = channel.pan,
                            tempo = patch.tempo,
                            swing = patch.swing,
                            steps = patch.steps,
                            bassGate = patch.bassGate()
                        )
                    }
                    .catch { error ->
                        if (error is CancellationException || error !is Exception) throw error
                        playbackController.markPresetFailed()
                        emit(LoadFailedResult(error))
                    }
            }
    }

    private val resume: (Flow<ResumeAction>) -> Flow<ResumeResult> = { actions ->
        actions
            .computeResult {
                touchMutex.withLock { applyAudioFocus(hasAudioFocus) }
                playbackController.resumeAudio()
                val patch = patchRepository.unsavedPatch()
                advanceEditorDraws(2)
                ResumeResult(
                    position = patch.channel.setting.position,
                    pan = patch.channel.pan,
                    bassGate = patch.bassGate()
                )
            }
    }

    private val playback: (Flow<PlaybackAction>) -> Flow<Result> = { actions ->
        actions
            .flatMapLatest {
                flow { emitAll(audioFocus.audioFocus) }
                    .retry(1) { it is Exception && it !is CancellationException }
                    .map { kotlin.Result.success(it) }
                    .catch { error ->
                        if (error is CancellationException || error !is Exception) throw error
                        emit(kotlin.Result.failure(error))
                    }
            }
            .process { input ->
                input.transform { update ->
                    transportMutex.withLock {
                        if (update.isFailure) {
                            playAttempt?.log("focus.failed")
                            focusFailed.value = true
                            clearPlay()
                            try {
                                touchMutex.withLock {
                                    hasAudioFocus = false
                                    pendingBass = null
                                    pendingLiveNotes.clear()
                                    applyAudioFocus(false)
                                }
                            } finally {
                                try {
                                    audioFocus.abandonAudioFocus()
                                } finally {
                                    stopTransport()
                                    emit(PlaybackResult(false))
                                }
                            }
                            return@transform
                        }
                        focusFailed.value = false
                        val hasFocus = update.getOrThrow()
                        touchMutex.withLock {
                            if (audioFocus.isOutdated(hasFocus)) {
                                playAttempt?.log("focus.stale granted=$hasFocus")
                                return@transform
                            }
                            if (playbackController.consumePlaybackFailure()) clearPlay(rejected = true)
                            if (playLossCount != audioFocus.permanentLosses ||
                                (!hasFocus && audioFocus.transportRequestEnded())
                            ) {
                                clearPlay(rejected = !hasFocus && audioFocus.denied())
                            }
                            hasAudioFocus = hasFocus
                            playAttempt?.log(
                                "focus grant=$hasFocus active=$transportRequested system=${audioFocus.focusState()}"
                            )
                            applyAudioFocus(hasFocus)
                            if (hasFocus) {
                                val waiting = pendingBass
                                pendingBass = null
                                if (waiting != null && waiting.focus.granted) waiting.send()
                                for ((channel, pending) in pendingLiveNotes) {
                                    if (pending.focus.granted) sendLiveNotes(channel, pending.notes)
                                }
                                pendingLiveNotes.clear()
                            }
                        }
                        updatePlayback(hasFocus, requestFocus = false)
                    }
                }
            }
    }

    private suspend fun updatePlaybackInfo() {
        patchRepository.workingPatch?.let { playbackController.updateInfo(it.title, it.tempo) }
    }

    // A failed Stop must never become an automatic Play on a focus grant.
    private suspend fun FlowCollector<Result>.stopTransport() {
        try {
            playbackController.stopPlayback()
            stopPending = false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: PlaybackController.StopRejected) {
            stopPending = true
            clearPlay()
            emit(PlaybackResult(true))
            throw error
        } catch (cleanup: Exception) {
            stopPending = false
            emit(ErrorResult(cleanup))
        }
    }

    // Caller holds transportMutex for both the transition and its published state.
    private suspend fun FlowCollector<Result>.updatePlayback(hasFocus: Boolean, requestFocus: Boolean) {
        val play: Boolean
        try {
            if (requestFocus) {
                playAttempt?.log("focus.request cached=$hasFocus")
                audioFocus.requestAudioFocus()
            }
            // A retry can retire an interrupted request before its loss reaches this collector.
            val target = currentPlay
            if (target != null && !target.cancelled && hasFocus && !audioFocus.isOutdated(true)) {
                updatePlaybackInfo()
                playbackController.startPlayback(target)
                play = !target.waiting && !target.cancelled
            } else {
                play = false
                if (!requestFocus) stopTransport()
            }
        } catch (rejected: PlaybackController.StopRejected) {
            throw rejected
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // Match the controller's rollback before the action boundary reports the error.
            playAttempt?.log("transport.failed ${error.javaClass.simpleName}")
            clearPlay(rejected = true)
            emit(PlaybackResult(false))
            throw error
        }
        emit(PlaybackResult(play, transportRequested))
    }

    private val settings: (Flow<SettingsAction>) -> Flow<Result> = { actions ->
        actions
            .flatMapLatest {
                flow { emitAll(settingsRepository.settings) }
                    .retry(1) { it is Exception && it !is CancellationException }
                    .onEach { settingsFailed.value = false }
                    .catch { error ->
                        if (error is CancellationException || error !is Exception) throw error
                        settingsFailed.value = true
                    }
            }
            .process { input ->
                input
                    .onEach {
                        touchMutex.withLock {
                            if (appliedFourNoteSynth != it.fourNoteSynth) {
                                pureData.synthPolyphony(it.fourNoteSynth)
                                fourNoteSynth = it.fourNoteSynth
                                appliedFourNoteSynth = fourNoteSynth
                            }
                            settingsFailed.value = false
                        }
                    }
                    .retry(1) { it is Exception && it !is CancellationException }
                    .catch { error ->
                        if (error is CancellationException || error !is Exception) throw error
                        settingsFailed.value = true
                        throw error
                    }
                    .computeResult { settings ->
                        SettingsResult(settings)
                    }
            }
    }

    private val changeSettings: (Flow<SettingsEdit>) -> Flow<ChangeSettingsResult> = { actions ->
        actions
            .onEach { action ->
                when (action) {
                    is ChangeSettingsAction -> settingsRepository.updateSetting(action.setting, action.enabled)
                    is ChangeThemeAction -> settingsRepository.updateTheme(action.theme)
                }
            }
            .computeResult {
                ChangeSettingsResult
            }
    }

    private val config: (Flow<ConfigAction>) -> Flow<ConfigResult> = { actions ->
        actions
            .computeResult {
                ConfigResult(random.nextInt())
            }
    }

    private val export: (Flow<ExportAction>) -> Flow<Result> = { actions ->
        actions.transform {
            transportMutex.withLock {
                playAttempt?.log("export.stop")
                clearPlay()
                stopTransport()
                audioFocus.abandonAudioFocus()
                emit(ExportResult)
            }
        }
    }

    private val exportFile: (Flow<ExportFileAction>) -> Flow<Result> = { actions ->
        actions
            .transform { action ->
                var rendered: RenderedWave? = null
                var unsupported = false
                val cancelled = try {
                    coroutineScope {
                        val worker = launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                            rendered = try {
                                waveExporter.saveWaveFile(
                                    title = action.title,
                                    tempo = action.tempo,
                                    steps = action.steps,
                                    quality = action.quality,
                                    repetitions = action.repetitions,
                                    tails = action.tails,
                                    expected = action.expected,
                                    beforeRender = playbackController::stopAudioForExport
                                )
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: UnsupportedExportRate) {
                                unsupported = true
                                null
                            } catch (_: Exception) {
                                null
                            }
                        }
                        renderJob = worker
                        emit(ExportStartedResult)
                        worker.join()
                        worker.isCancelled
                    }
                } catch (cancelled: CancellationException) {
                    rendered?.file?.deleteUnclaimedExport()
                    throw cancelled
                } finally {
                    renderJob = null
                }
                if (cancelled) {
                    rendered?.file?.deleteUnclaimedExport()
                    rendered = null
                }
                emit(
                    ExportFileResult(rendered, action.quality, action.repetitions, action.tails, cancelled, unsupported)
                )
                if (rendered == null) playbackController.resumeAudio()
            }
    }

    private val dismiss: (Flow<DismissAction>) -> Flow<DismissResult> = { actions ->
        actions
            .computeResult {
                playbackController.resumeAudio()
                val patch = patchRepository.unsavedPatch()
                playbackController.updateInfo(patch.title, patch.tempo)
                DismissResult
            }
    }

    private fun changeSequence(action: ChangeSequenceAction, revision: Long?): Flow<Result> = flow {
        lateinit var before: Patch
        val updated = patchRepository.updateDraft(revision) { patch ->
            before = patch
            // The display may still contain an older snapshot from this very draft.
            val sequence = when (action) {
                is ChangeSequenceAction.Paste -> {
                    val page = action.destinationPage
                    if (page * Patch.PAGE_STEPS >= patch.steps.value) return@updateDraft null
                    val merged = patch.sequence.builder()
                    repeat(Patch.GROUPS) { group ->
                        val start = group * Patch.STEPS + page * Patch.PAGE_STEPS
                        val from = group * Patch.STEPS + action.sourcePage * Patch.PAGE_STEPS
                        repeat(Patch.PAGE_STEPS) { i -> merged[start + i] = action.sequence[from + i] }
                    }
                    merged.build()
                }
                is ChangeSequenceAction.Paint -> {
                    val (index, mask) = action.cell
                    if (index % Patch.STEPS >= patch.steps.value) return@updateDraft null
                    val bits = (patch.sequence[index] and mask.inv()) or (action.sequence[index] and mask)
                    patch.sequence.set(index, bits)
                }
            }
            val source = if (action is ChangeSequenceAction.Paste) {
                patch.performance.expression.pastePage(action.expression, action.sourcePage, action.destinationPage)
            } else {
                patch.performance.expression
            }
            val changes = buildList {
                fun collectChanges(index: Int) {
                    val changed = patch.sequence[index] xor sequence[index]
                    if (changed == 0) return
                    val step = index % Patch.STEPS
                    val firstChannel = (index / Patch.STEPS) * Patch.MASKS.size
                    for (bit in Patch.MASKS.indices) {
                        val channel = firstChannel + bit
                        if (channel >= Patch.CHANNELS) break
                        val mask = Patch.MASKS[bit]
                        if (changed and mask == 0) continue
                        val removed = sequence[index] and mask == 0
                        if (removed || action is ChangeSequenceAction.Paint) {
                            add(StepParameterChange.Gain(channel, step, StepExpression.DEFAULT_VELOCITY))
                        }
                        if (removed) {
                            add(
                                if (channel >= 6) {
                                    StepParameterChange.Notes(channel, step, emptyList())
                                } else {
                                    StepParameterChange.DrumPitch(channel, step, 0, 0)
                                }
                            )
                        } else if (channel >= 6 &&
                            action is ChangeSequenceAction.Paint &&
                            source.note(channel, step) == -1
                        ) {
                            add(StepParameterChange.Notes(channel, step, listOf(defaultStepNote(patch, channel))))
                        }
                    }
                }
                when (action) {
                    is ChangeSequenceAction.Paint -> collectChanges(action.cell.first)
                    is ChangeSequenceAction.Paste -> repeat(Patch.GROUPS) { group ->
                        val start = group * Patch.STEPS + action.destinationPage * Patch.PAGE_STEPS
                        repeat(Patch.PAGE_STEPS) { collectChanges(start + it) }
                    }
                }
            }
            val expression = source.withChanges(changes)
            patch.copy(sequence = sequence, performance = patch.performance.copy(expression = expression))
        } ?: return@flow
        if (action is ChangeSequenceAction.Paint) {
            pureData.changeSingleStep(before, updated, action.channel, action.step)
        } else {
            pureData.editSequence {
                changeExpression(updated.performance.expression)
                changeSequence(updated.mutedSequence(), updated.sequence)
            }
        }
        emit(ChangeSequenceResult((action as? ChangeSequenceAction.Paint)?.sequenceId, updated.sequence))
        emit(PerformanceResult(updated.performance))
    }

    private val selectChannel: (Flow<SelectChannelAction>) -> Flow<SelectChannelResult> = { actions ->
        actions
            .modifyPatch { action, patch ->
                if (action.onlyIfUnselected && patch.selectedChannel != Channel.NONE_ID) {
                    patch
                } else {
                    patch.copy(selectedChannel = action.channel)
                }
            }
            .computeResult { pwa ->
                selectionResult(pwa.patch)
            }
    }

    private fun tapChannel(action: ChannelTapAction, revision: Long?): Flow<ChannelTapResult> =
        flow {
            var muteChanged = false
            val updated = patchRepository.updateDraft(revision) { patch ->
                val mute = channelTaps.shouldMute(
                    action.channel,
                    action.tappedAtMs,
                    action.channel in patch.mutedChannels
                )
                val mutedChannels = if (mute) {
                    patch.mutedChannels.add(action.channel)
                } else {
                    patch.mutedChannels.remove(action.channel)
                }
                muteChanged = mutedChannels != patch.mutedChannels
                patch.copy(selectedChannel = action.channel, mutedChannels = mutedChannels)
            } ?: return@flow
            if (muteChanged) {
                pureData.editSequence {
                    if (action.channel in 0..5) drumMuted(action.channel, action.channel in updated.mutedChannels)
                    changeMutedLane(updated, action.channel)
                    when (action.channel) {
                        6 -> bassMuted(6 in updated.mutedChannels)
                        7 -> synthMuted(7 in updated.mutedChannels)
                    }
                }
            }
            emit(ChannelTapResult(selectionResult(updated), updated.mutedChannels))
        }

    private val focus: (Flow<FocusAction>) -> Flow<FocusResult> = { actions ->
        actions
            .modifyPatch { action, patch ->
                if (action.channel != null) {
                    patch.copy(selectedChannel = action.channel)
                } else if (action.show && patch.selectedChannel == Channel.NONE_ID) {
                    patch.copy(selectedChannel = 0)
                } else {
                    patch
                }
            }
            .computeResult { pwa ->
                FocusResult(pwa.action.show, selectionResult(pwa.patch))
            }
    }

    private suspend fun editArmedBassStep(notes: List<Int>, revision: Long?): Patch? {
        val step = armedStep
        lateinit var before: StepExpression
        val updated = patchRepository.updateDraft(revision) { patch ->
            if (!hasArmedStep(patch, 6)) return@updateDraft null
            before = patch.performance.expression
            val expression = before.withBassNotes(step, notes)
            patch.copy(performance = patch.performance.copy(expression = expression))
        } ?: return null
        pureData.changeEditedStep(before, updated.performance.expression, 6, step)
        return updated
    }

    private fun Patch.editKeyboardStep(action: KeyboardStepAction): Patch? {
        val (channel, step) = action.target
        if (step !in 0 until steps.value ||
            action.notes.any { it !in Synth.LOWEST_MIDI_NOTE..Synth.HIGHEST_MIDI_NOTE }
        ) {
            return null
        }
        val occupied = hasHit(channel, step)
        val current = if (occupied) performance.expression.pitchedNotes(channel, step) else emptyList()
        val limit = if (channel == 6) {
            // Same allocation buckets as sendDirectBass and captureLiveNotes.
            val controls = performance.bass.values
            if ((controls[48] * 3).toInt() < 2) 1 else (controls[49] * 4).toInt().coerceAtMost(3) + 1
        } else if (fourNoteSynth) {
            4
        } else {
            8
        }
        val notes = when {
            action.notes.isEmpty() -> emptyList()
            !action.chord -> liveChord(action.notes).let { if (it.size <= limit) it else it.takeLast(limit) }
            else -> {
                // Add against the ordered draft, even when two taps arrive before recomposition.
                val chord = current.toMutableList()
                if (occupied && chord.isEmpty()) chord.add(defaultStepNote(this, channel))
                for (note in liveChord(action.notes)) {
                    if (!chord.remove(note) && chord.size < limit) chord.add(note)
                }
                chord
            }
        }
        if (notes == current && occupied == notes.isNotEmpty()) return null
        return withStepNotes(channel, step, notes)
    }

    private fun Patch.withStepNotes(
        channel: Int,
        step: Int,
        notes: List<Int>,
        recorded: Boolean = false
    ): Patch {
        val index = Patch.sequenceIndex(channel, step)
        val mask = Patch.sequenceMask(channel)
        val bits = if (notes.isEmpty()) sequence[index] and mask.inv() else sequence[index] or mask
        var expression = performance.expression.withPitchedNotes(channel, step, notes)
        if (notes.isEmpty() || sequence[index] and mask == 0 || (recorded && expression.velocity(channel, step) == 0)) {
            expression = expression.withVelocity(channel, step, StepExpression.DEFAULT_VELOCITY)
        }
        return copy(
            sequence = if (bits == sequence[index]) sequence else sequence.set(index, bits),
            performance = performance.copy(expression = expression)
        )
    }

    private fun selectionResult(patch: Patch): SelectChannelResult {
        val channel = patch.channel
        advanceEditorDraws(2)
        return SelectChannelResult(
            selectedChannel = patch.selectedChannel,
            selectedSetting = channel.selectedSetting,
            settingsSize = channel.settings.size,
            hText = channel.setting.hText,
            vText = channel.setting.vText,
            position = channel.setting.position,
            pan = channel.pan,
            bassGate = patch.bassGate()
        )
    }

    private val selectSetting: (Flow<SelectSettingAction>) -> Flow<SelectSettingResult> = { actions ->
        actions
            .modifyPatch { action, patch ->
                patch.withSelectedSetting(action.setting)
            }
            .computeResult { pwa ->
                val channel = pwa.patch.channel
                advanceEditorDraws(1)
                SelectSettingResult(
                    selectedSetting = channel.selectedSetting,
                    hText = channel.setting.hText,
                    vText = channel.setting.vText,
                    position = channel.setting.position,
                    bassGate = pwa.patch.bassGate()
                )
            }
    }

    private fun changeVoiceSound(action: VoiceSoundAction, revision: Long?): Flow<Result> = flow {
        val voice = action.channel
        val init = defaultPatch()
        lateinit var before: Patch
        val patch = patchRepository.updateDraft(revision) { current ->
            if (voice !in current.channels.indices || voice != current.selectedChannel) return@updateDraft null
            before = current
            val channel = current.channel
            val defaults = init.channels[voice].settings
            val settings = when {
                !action.randomize -> defaults
                voice == 6 -> channel.settings
                else -> channel.settings.map { random.nextSetting(channel.name, it, defaults) }
            }
            val performance = current.performance
            val next = when (voice) {
                6 -> performance.copy(
                    bass = if (action.randomize) {
                        random.nextBassSound(performance.bass, SoundMode.REGULAR)
                    } else {
                        init.performance.bass
                    }
                )
                7 -> performance.copy(
                    synth = if (action.randomize) {
                        random.nextPolySound(performance.synth)
                    } else {
                        performance.synth.copy(
                            values = init.performance.synth.values.mapIndexed { id, value ->
                                if (id == 48) performance.synth.values[id] else value
                            }
                        )
                    }
                )
                else -> performance
            }
            current.copy(channels = current.channels.set(voice, channel.copy(settings = settings)), performance = next)
        } ?: return@flow
        if (patch == before) return@flow
        pureData.editSequence {
            patch.channel.settings.forEachIndexed { index, setting ->
                val old = before.channel.settings.getOrNull(index)
                if (old != setting) changeSetting(patch.channel.name, setting, old?.position)
            }
            if (voice == 6) {
                if (patch.performance.bass.independentBands != before.performance.bass.independentBands) {
                    changeBassBands(patch.performance.bass)
                }
                patch.performance.bass.values.forEachIndexed { id, value ->
                    if (value != before.performance.bass.values[id] &&
                        (id in 1..36 || id in 40..44 || id == 48 || id == 49 || id == 53 || id == 64)
                    ) {
                        changeBassParameter(id, value)
                    }
                }
            } else if (voice == 7) {
                patch.performance.synth.values.forEachIndexed { id, value ->
                    if (value != before.performance.synth.values[id]) changeSynthParameter(id, value)
                }
            }
        }
        if (patch.performance != before.performance) emit(PerformanceResult(patch.performance))
        if (patch.channel.settings != before.channel.settings) {
            emit(VoiceSettingsResult(patch.channels))
            emit(selectionResult(patch))
        }
    }

    // Quick Controls can edit either axis without selecting its Focus pad. Resolve the partner
    // inside the draft lock so interleaved drags cannot restore an older value.
    private fun changeVoiceAxis(voice: Int, id: Int, value: Float, revision: Long?): Flow<Result> = flow {
        if (!value.isFinite()) return@flow
        val bounded = value.coerceIn(0f, 1f)
        lateinit var previous: Position
        var pad = -1
        val patch = patchRepository.updateDraft(revision) { current ->
            val channel = current.channels.getOrNull(voice) ?: return@updateDraft null
            pad = channel.settings.indexOfFirst { it.hIndex == id || it.vIndex == id }
            val old = channel.settings.getOrNull(pad) ?: return@updateDraft null
            previous = old.position
            val horizontal = old.hIndex == id
            if (bounded == (if (horizontal) old.x else old.y)) return@updateDraft null
            val next = if (horizontal) old.copy(x = bounded) else old.copy(y = bounded)
            val settings = channel.settings.toPersistentList().set(pad, next)
            current.copy(channels = current.channels.set(voice, channel.copy(settings = settings)))
        } ?: return@flow
        val channel = patch.channels[voice]
        pureData.changeSetting(channel.name, channel.settings[pad], previous)
        emit(VoiceSettingsResult(patch.channels))
    }

    // Both destinations may belong to one stored setting or to two different settings.
    // Publish one draft and send only the changed axes, preserving all other knob edits.
    private fun moveDrumPad(action: MoveDrumPadAction, revision: Long?): Flow<Result> = flow {
        val voice = action.channel
        val (x, y) = action.position
        if (voice !in 0..5 || x !in 0f..1f || y !in 0f..1f) return@flow
        val axes = action.axes
        lateinit var before: Channel
        val patch = patchRepository.updateDraft(revision) { current ->
            if (current.selectedChannel != voice) return@updateDraft null
            before = current.channels[voice]
            if (current.performance.tracks[voice].drumAxes(before.settings) != axes) return@updateDraft null
            val settings = before.settings.toPersistentList().builder()
            var changed = false
            for (i in settings.indices) {
                val old = settings[i]
                val horizontal = when (old.hIndex) {
                    axes.x -> x
                    axes.y -> y
                    else -> old.x
                }
                val vertical = when (old.vIndex) {
                    axes.x -> x
                    axes.y -> y
                    else -> old.y
                }
                if (horizontal != old.x || vertical != old.y) {
                    settings[i] = old.copy(x = horizontal, y = vertical)
                    changed = true
                }
            }
            if (!changed) return@updateDraft null
            current.copy(channels = current.channels.set(voice, before.copy(settings = settings.build())))
        } ?: return@flow
        patch.channels[voice].settings.forEachIndexed { index, setting ->
            val old = before.settings[index]
            if (setting !== old) pureData.changeSetting(before.name, setting, old.position)
        }
        emit(VoiceSettingsResult(patch.channels))
    }

    private fun changeEffects(action: ChangeEffectsAction, revision: Long?): Flow<EffectsResult> = flow {
        lateinit var before: Patch
        val updated = patchRepository.updateDraft(revision) { patch ->
            before = patch
            val value = action.value.coerceIn(0f, 1f)
            if (action.parameter == -1) {
                val channel = patch.channels.getOrNull(action.channel) ?: return@updateDraft null
                val changed = when (action.effect) {
                    FocusEffect.MODAL -> channel.copy(modalSend = value)
                    FocusEffect.SAT -> channel.copy(saturationSend = value)
                    FocusEffect.PLATEAU -> channel.withPlateauSend(value)
                    FocusEffect.DELAY -> channel.copy(delaySend = value)
                }
                patch.copy(channels = patch.channels.set(action.channel, changed))
            } else {
                patch.copy(effects = patch.effects.withParameter(action.effect.panel, action.parameter, value))
            }
        } ?: return@flow
        val send = if (action.parameter == -1) {
            pureData.changeSend(before, updated, action.channel, action.effect)
            updated.channels[action.channel].voiceSends()
        } else {
            pureData.changeEffects(updated)
            null
        }
        emit(EffectsResult(updated.effects, action.channel, send))
    }

    private fun changePan(edit: ChangePanAction, revision: Long?): Flow<ChangePanResult> {
        return flowOf(edit)
            .modifyPatch(revision) { action, patch ->
                patch.withPan(action.pan, action.channel ?: patch.selectedChannel)
            }
            .sendToPureData { pwa ->
                val channel = pwa.patch.channels.getOrNull(pwa.action.channel ?: pwa.patch.selectedChannel)
                    ?: return@sendToPureData
                pureData.changePan(channel.name, channel.pan)
            }
            .computeResult { (patch, action) ->
                ChangePanResult(action.channel ?: patch.selectedChannel, action.pan)
            }
    }

    private fun changeTempo(edit: ChangeTempoAction, revision: Long?, committed: Boolean): Flow<Result> = flowOf(edit)
        .modifyPatch(revision) { action, patch ->
            patch.copy(tempo = action.tempo)
        }
        .sendToPureData { pwa ->
            pureData.changeTempoAndEffects(pwa.patch)
            if (committed) updatePlaybackInfo()
        }
        .computeResult { pwa ->
            ChangeTempoResult(pwa.patch.tempo)
        }

    private fun changeSwing(edit: ChangeSwingAction, revision: Long?): Flow<Result> = flowOf(edit)
        .modifyPatch(revision) { action, patch ->
            patch.copy(swing = action.swing)
        }
        .sendToPureData { pwa ->
            pureData.changeSwing(pwa.patch.swing)
        }
        .computeResult { pwa ->
            ChangeSwingResult(pwa.action.swing)
        }

    private fun changeSteps(edit: ChangeStepsAction, revision: Long?): Flow<Result> = flowOf(edit)
        .modifyPatch(revision) { action, patch -> patch.copy(steps = action.steps) }
        .sendToPureData { pureData.changeSteps(it.patch.steps) }
        .map { ChangeStepsResult(steps = it.action.steps, sequenceId = random.nextInt()) }

    private fun changePatch(edit: ChangePatchAction, revision: Long?): Flow<Result> {
        return flowOf(edit)
            .modifyPatch(revision) { action, patch ->
                val s = action.settings
                val reset = action is ChangePatchAction.Reset
                val sequence = when {
                    s.sequenceEnabled && reset -> Patch.EMPTY_SEQUENCE
                    s.sequenceEnabled -> random.nextSequence(patch.steps.value, patch.sequence)
                    else -> patch.sequence
                }
                if (action.randomizesOnlySequence) {
                    return@modifyPatch patch.copy(sequence = sequence)
                }
                if (action.randomizesOnlyPan) {
                    return@modifyPatch patch.copy(
                        channels = patch.channels.map { it.copy(pan = Pan(random.nextPan())) }.toPersistentList()
                    )
                }
                val defaultPatch = defaultPatch()
                var bassSoundMode = SoundMode.REGULAR
                patch.copy(
                    effects = if (reset) defaultPatch.effects else patch.effects,
                    performance = (
                        if (s.soundEnabled && reset) {
                            defaultPatch.performance.copy(expression = patch.performance.expression)
                        } else {
                            patch.performance
                        }
                        ).let {
                        val performance = if (reset) it.copy(lfos = defaultPatch.performance.lfos) else it
                        if (s.sequenceEnabled && reset) {
                            performance.copy(expression = StepExpression.initial())
                        } else {
                            performance
                        }
                    },
                    sequence = sequence,
                    channels = patch.channels.mapIndexed { chIndex, channel ->
                        // Choose once per instrument so all of its controls share the same mode.
                        val soundMode = if (s.soundEnabled && !reset) {
                            val draw = random.nextFloat()
                            when {
                                draw < 0.33f -> SoundMode.EXPERIMENTAL
                                draw < 0.95f -> SoundMode.REGULAR
                                else -> SoundMode.AFX
                            }
                        } else {
                            SoundMode.REGULAR
                        }
                        if (chIndex == 6) bassSoundMode = soundMode
                        val resetChannel = if (reset) {
                            channel.withPlateauSend(defaultPatch.channels[chIndex].plateauSend)
                        } else {
                            channel
                        }
                        resetChannel.copy(
                            saturationSend = if (reset) 0f else channel.saturationSend,
                            modalSend = if (reset) 0f else channel.modalSend,
                            delaySend = if (reset) defaultPatch.channels[chIndex].delaySend else channel.delaySend,
                            pan = when {
                                s.panEnabled && reset -> defaultPatch.channels[chIndex].pan
                                s.panEnabled -> Pan(random.nextPan())
                                else -> channel.pan
                            },
                            settings = channel.settings.mapIndexed { sIndex, setting ->
                                when {
                                    s.soundEnabled && reset -> defaultPatch.channels[chIndex].settings[sIndex]
                                    s.soundEnabled && channel.name == "bas" -> {
                                        if (setting.hIndex == 0 || setting.vIndex == 0) {
                                            val changed = random.nextSetting(
                                                channel.name,
                                                setting,
                                                defaultPatch.channels[chIndex].settings,
                                                soundMode
                                            )
                                            setting.copy(
                                                x = if (setting.hIndex == 0) changed.x else setting.x,
                                                y = if (setting.vIndex == 0) changed.y else setting.y
                                            )
                                        } else {
                                            setting
                                        }
                                    }
                                    s.soundEnabled -> random.nextSetting(
                                        channel.name,
                                        setting,
                                        defaultPatch.channels[chIndex].settings,
                                        soundMode
                                    )
                                    else -> setting
                                }
                            }.toPersistentList()
                        )
                    }.toPersistentList()
                ).let { changed ->
                    if (s.soundEnabled && !reset) {
                        changed.copy(
                            performance = changed.performance.copy(
                                bass = random.nextBassSound(patch.performance.bass, bassSoundMode)
                            )
                        )
                    } else {
                        changed
                    }
                }
            }
            .sendToPureData { pwa ->
                if (pwa.action.randomizesOnlyPan) {
                    pwa.patch.channels.forEach { pureData.changePan(it.name, it.pan) }
                    return@sendToPureData
                }
                if (pwa.action is ChangePatchAction.Reset) pureData.clearRecallTails()
                pureData.editSequence {
                    changeExpression(pwa.patch.performance.expression)
                    changeSequence(pwa.patch.mutedSequence(), pwa.patch.sequence)
                }
                if (pwa.action.randomizesOnlySequence) {
                    return@sendToPureData
                }
                pwa.patch.channels.forEach { channel ->
                    pureData.changePan(channel.name, channel.pan)
                    channel.settings.forEach { setting ->
                        pureData.changeSetting(channel.name, setting)
                    }
                }
                if (pwa.action is ChangePatchAction.Reset) {
                    pureData.changeEffects(pwa.patch)
                    if (pwa.action.settings.soundEnabled) {
                        clearPendingTouches()
                        bassTouches = emptyList()
                        pureData.changePerformance(pwa.patch.performance)
                    } else {
                        pureData.recallLfos(pwa.patch.performance.lfos)
                    }
                    pureData.clearRecallTails()
                } else if (pwa.action.settings.soundEnabled) {
                    pureData.sendBassSound(pwa.patch.performance.bass)
                }
            }
            .computeResult { pwa ->
                if (pwa.action.randomizesOnlySequence) {
                    return@computeResult ChangeSequenceResult(random.nextInt(), pwa.patch.sequence)
                }
                if (pwa.action.randomizesOnlyPan) {
                    advanceEditorDraws(1)
                    return@computeResult RandomizePanResult(pwa.patch.channels.map { it.pan })
                }
                val channel = pwa.patch.channel
                ChangePatchResult(
                    voiceSettings = pwa.patch.channels.map { it.settings },
                    voicePans = pwa.patch.channels.map { it.pan },
                    effects = pwa.patch.effects,
                    voiceSends = pwa.patch.channels.map { it.voiceSends() },
                    performance = pwa.patch.performance,
                    sequenceId = random.nextInt().also { advanceEditorDraws(2) },
                    sequence = pwa.patch.sequence,
                    pan = channel.pan,
                    position = channel.setting.position,
                    bassGate = pwa.patch.bassGate()
                )
            }
    }

    private fun Patch.hasHit(channel: Int, step: Int): Boolean =
        sequence[Patch.sequenceIndex(channel, step)] and Patch.sequenceMask(channel) != 0

    private suspend fun changeStepParameters(
        revision: Long?,
        channel: Int,
        step: Int,
        changesFor: (Patch) -> List<StepParameterChange>
    ): Patch? {
        lateinit var before: StepExpression
        var changes = emptyList<StepParameterChange>()
        val patch = patchRepository.updateDraft(revision) { current ->
            if (revision != null && !current.hasHit(channel, step)) return@updateDraft null
            before = current.performance.expression
            changes = changesFor(current)
            val expression = before.withChanges(changes)
            if (expression === before) {
                current
            } else {
                current.copy(performance = current.performance.copy(expression = expression))
            }
        } ?: return null
        val last = changes.lastOrNull() ?: return patch
        val expression = patch.performance.expression
        pureData.changePaintedSteps(before, expression, changes)
        // A gesture at the pitch limit can still select a different step for paste.
        val source = copiedStep
        if (source == null ||
            source.first != last.channel ||
            source.second != last.step ||
            source.third !== expression
        ) {
            copiedStep = Triple(last.channel, last.step, expression)
        }
        return patch
    }

    private fun stepNoteChange(patch: Patch, action: StepNoteAction): StepParameterChange {
        val expression = patch.performance.expression
        if (action.channel in 0..5) {
            val pitch = expression.drumPitchOffset(action.channel, action.step) + action.delta
            return StepParameterChange.DrumPitch(action.channel, action.step, pitch)
        }
        val stored = expression.note(action.channel, action.step)
        val old = if (stored >= 0) stored else defaultStepNote(patch, action.channel)
        val low = if (action.channel == 6) BassPitch.LOWEST_MIDI_NOTE else Synth.LOWEST_MIDI_NOTE
        val high = if (action.channel == 6) low + BassPitch.SEMITONES else Synth.HIGHEST_MIDI_NOTE
        val chord = expression.pitchedNotes(action.channel, action.step)
        val notes = if (chord.size > 1) {
            val delta = action.delta.coerceIn(low - chord.min(), high - chord.max())
            if (delta == 0) chord else chord.map { it + delta }
        } else {
            // Match the former indexOf fallback to the first note for an out-of-range base.
            val index = if (old in low..high) old - low else 0
            listOf(low + (index + action.delta).coerceIn(0, high - low))
        }
        return StepParameterChange.Notes(action.channel, action.step, notes)
    }

    private fun hasArmedStep(patch: Patch, channel: Int): Boolean =
        !transportRequested &&
            armedStepChannel == channel &&
            armedStep in 0 until patch.steps.value &&
            patch.sequence[Patch.sequenceIndex(channel, armedStep)] and Patch.sequenceMask(channel) != 0

    private fun defaultStepNote(patch: Patch, channel: Int): Int = if (channel == 6) {
        val pitch = patch.channels[6].settings.first { it.hIndex == 0 }.x
        BassPitch.LOWEST_MIDI_NOTE + BassPitch.index(BassPitch.toPadPosition(pitch))
    } else {
        patch.performance.synth.lastNote
    }

    // Lifecycle suspension can release touches independently of system focus.
    private fun applyAudioFocus(granted: Boolean) {
        pureData.monitorFocus(granted)
        pureData.suspendSynth(!granted)
    }

    private fun enableTouchAudio() {
        if (!hasAudioFocus) {
            applyAudioFocus(true)
            hasAudioFocus = true
        }
    }

    // Called with touchMutex held. A late focus grant auditions only the current contacts.
    private suspend fun prepareLiveNotes(action: LiveNotesAction): Boolean {
        if (action.channel !in 6..7) return false
        val waiting = pendingLiveNotes.remove(action.channel)
        if (action.notes.isEmpty()) {
            if (waiting != null && action.soundingNotes.isNotEmpty()) {
                pendingLiveNotes[action.channel] = waiting.copy(notes = action.soundingNotes)
                return false
            }
        } else {
            val focus = audioFocus.requestTouchFocus()
            if (!focus.granted) {
                focus.delayed?.let { request ->
                    pendingLiveNotes.entries.removeAll { it.value.focus !== request }
                    pendingLiveNotes[action.channel] = PendingLiveNotes(request, action.soundingNotes)
                }
                return false
            }
            enableTouchAudio()
        }
        return true
    }

    // Both UI controls normally supply distinct, bounded snapshots. Retain the
    // existing order and normalization for other callers without copying the common case.
    private fun liveChord(notes: List<Int>): List<Int> {
        if (notes.size > 8 || notes.indices.any { notes.indexOf(notes[it]) != it }) {
            return notes.distinct().takeLast(8)
        }
        return notes
    }

    private fun sendLiveNotes(channel: Int, notes: List<Int>) {
        if (channel == 6) pureData.bassNotes(notes) else pureData.synthNotes(notes, false)
    }

    private suspend fun clearPendingTouches() = touchMutex.withLock {
        pendingBass = null
        pendingLiveNotes.clear()
    }

    private suspend fun previewBass(active: Boolean, attack: Boolean, send: () -> Unit) {
        touchMutex.withLock {
            val waiting = pendingBass
            pendingBass = null
            if (!active) {
                send()
            } else if (attack) {
                val focus = audioFocus.requestTouchFocus()
                if (focus.granted) {
                    enableTouchAudio()
                    send()
                } else if (focus.delayed != null) {
                    pendingBass = PendingBass(focus.delayed, send)
                }
            } else if (waiting != null) {
                // A chord can lose fingers before Android grants the original request.
                pendingBass = waiting.copy(send = send)
            } else if (hasAudioFocus) {
                send()
            }
        }
    }

    private fun <T : Action> Flow<T>.modifyPatch(
        revision: Long? = null,
        modifier: (T, Patch) -> Patch
    ): Flow<PatchWithAction<T>> = mapNotNull { action ->
        patchRepository.updateDraft(revision) { modifier(action, it) }?.let { PatchWithAction(it, action) }
    }

    private fun <T> Flow<T>.sendToPureData(sender: suspend (T) -> Unit): Flow<T> = onEach(sender)

    private fun <T, R : Result> Flow<T>.computeResult(mapper: suspend (T) -> R): Flow<R> = map(mapper)

    // Catch at the individual action boundary so a failure cannot cancel sibling
    // handlers or abandon later actions. Cancellation must still propagate.
    private fun <T> Flow<T>.observe(handler: (Flow<T>) -> Flow<Result>): Flow<Result> = flatMapMerge { value ->
        flow { emitAll(handler(flowOf(value))) }.catch { error ->
            if (error is CancellationException || error !is Exception) throw error
            emit(ErrorResult(error))
        }
    }

    // Serialize Pd delivery and publication across full loads, instrument recalls and
    // edits. Selection itself can still replace the draft during native capture.
    private fun <T> Flow<T>.processDraft(handler: (Flow<T>) -> Flow<Result>): Flow<Result> = process { input ->
        flow { draftMutex.withLock { emitAll(handler(input)) } }
    }

    private fun <T> Flow<T>.process(handler: (Flow<T>) -> Flow<Result>): Flow<Result> = flatMapConcat { value ->
        flow { emitAll(handler(flowOf(value))) }.catch { error ->
            if (error is CancellationException || error !is Exception) throw error
            emit(ErrorResult(error))
        }
    }

    private data class PatchWithAction<T : Action>(
        val patch: Patch,
        val action: T
    )
}

internal fun <A : Any, R> dispatchActions(actions: Flow<A>, branches: (Flow<A>) -> List<Flow<R>>): Flow<R> = flow {
    coroutineScope {
        val broadcast = MutableSharedFlow<A?>()
        // Null closes each branch's input after a finite upstream completes.
        val results = branches(broadcast.takeWhile { it != null }.filterNotNull())
        val producer = launch {
            // Each branch subscribes once. Retain startup and queued UI actions until all handlers can receive them.
            broadcast.subscriptionCount.first { it == results.size }
            actions.collect { broadcast.emit(it) }
            broadcast.emit(null)
        }
        try {
            emitAll(results.merge())
        } finally {
            producer.cancel()
        }
    }
}

package atrapos.dmach.machine.state

import android.content.ContentResolver
import android.net.Uri
import atrapos.dmach.data.BassSynth
import atrapos.dmach.data.DrumAxes
import atrapos.dmach.data.InstrumentPreset
import atrapos.dmach.data.LivePadAssignment
import atrapos.dmach.data.Pan
import atrapos.dmach.data.Patch
import atrapos.dmach.data.Position
import atrapos.dmach.data.PresetKey
import atrapos.dmach.data.Setting
import atrapos.dmach.data.StepParameterChange
import atrapos.dmach.data.Steps
import atrapos.dmach.data.Swing
import atrapos.dmach.data.Tempo
import atrapos.dmach.data.defaultPatch
import atrapos.dmach.data.drumAxes
import atrapos.dmach.data.mutedSequence
import atrapos.dmach.data.withChanges
import atrapos.dmach.data.withPan
import atrapos.dmach.data.withSelectedSetting
import atrapos.dmach.db.PatchBank
import atrapos.dmach.db.PatchRepository
import atrapos.dmach.db.PatchRepository.Companion.toEntity
import atrapos.dmach.db.PatchRepository.Companion.toPatch
import atrapos.dmach.db.TestPatchDao
import atrapos.dmach.db.acceptPatch
import atrapos.dmach.db.withPosition
import atrapos.dmach.machine.ExportSession
import atrapos.dmach.playback.AudioFocus
import atrapos.dmach.playback.ExportQuality
import atrapos.dmach.playback.PlaybackController
import atrapos.dmach.playback.PureData
import atrapos.dmach.playback.RenderedWave
import atrapos.dmach.playback.WaveExporter
import atrapos.dmach.settings.BooleanSetting
import atrapos.dmach.settings.Settings
import atrapos.dmach.settings.SettingsRepository
import atrapos.dmach.settings.ThemeChoice
import atrapos.dmach.util.StartupDiagnostics
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.Mockito.anyList
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever

class MachineProcessorTests {

    @Mock
    private lateinit var pureData: PureData

    @Mock
    private lateinit var playbackController: PlaybackController

    @Mock
    private lateinit var audioFocus: AudioFocus

    @Mock
    private lateinit var waveExporter: WaveExporter

    @Mock
    private lateinit var settingsRepository: SettingsRepository

    private lateinit var repository: PatchRepository
    private lateinit var testDao: TestPatchDao
    private lateinit var machineProcessor: MachineProcessor

    private suspend fun processAction(action: Action): Result = processActions(action).first()

    private val testUid = 1337

    private suspend fun processActions(
        vararg actions: Action,
        resultSize: Int? = null
    ): List<Result> = actions.asFlow()
        .let(machineProcessor)
        .take(resultSize ?: (actions.size + actions.count { it is ChangeSequenceAction }))
        .toList()

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        runBlocking { whenever(audioFocus.requestTouchFocus()).thenReturn(AudioFocus.TouchFocus(granted = true)) }
        testDao = TestPatchDao()
        repository = PatchRepository(testDao)
        machineProcessor = MachineProcessor(
            playbackController = playbackController,
            pureData = pureData,
            waveExporter = waveExporter,
            audioFocus = audioFocus,
            patchRepository = repository,
            settingsRepository = settingsRepository,
            random = object : Randomizer {
                override fun nextSequence() = (List(128) { 7 } + List(64) { 1 }).toPersistentList()
                override fun nextFloat() = 0.1337f
                override fun nextPan() = 0.1337f
                override fun nextBassSound(bass: BassSynth, mode: SoundMode): BassSynth = bass.withValue(1, .1337f)
                override fun nextSetting(
                    channel: String,
                    setting: Setting,
                    defaults: List<Setting>,
                    mode: SoundMode
                ): Setting = setting.copy(x = 0.1337f, y = 0.1337f)
                override fun nextInt() = testUid
            }
        )
    }

    @Test
    fun liveArmEditsPreserveOtherLanesAndSupportUndoAndRedo(): Unit = runBlocking {
        val initial = repository.activePatchWithSource().first().first
        val source = repository.draftRevision
        val results = processActions(
            DraftEdit(source, LiveArmAction(initial.presetKey, 0, LiveArm.RATCHET, true)),
            DraftEdit(source, LiveArmAction(initial.presetKey, 7, LiveArm.RANDOM, true)),
            RestoreEditAction(redo = false),
            RestoreEditAction(redo = true)
        )
        val armed = (results[1] as PerformanceResult).performance
        assertThat(armed.tracks[0]).isEqualTo(initial.performance.tracks[0].copy(ratchetArmed = true))
        assertThat(armed.tracks[7]).isEqualTo(initial.performance.tracks[7].copy(randomArmed = true))
        val ratchetOnly = (results[0] as PerformanceResult).performance
        assertThat((results[2] as ChangePatchResult).performance).isEqualTo(ratchetOnly)
        assertThat((results[3] as ChangePatchResult).performance).isEqualTo(armed)
        assertThat(repository.unsavedPatch().performance).isEqualTo(armed)
        assertThat(repository.selectIfClean(initial.title, initial.bank)).isEqualTo(initial.bank)
        verify(pureData).changeRandomArms(armed)
    }

    @Test
    fun undoGroupsControlDragsAndPreservesCurrentSelection(): Unit = runBlocking {
        val initial = repository.activePatchWithSource().first().first
        val source = repository.draftRevision
        fun drag(value: Float) = DraftEdit(source, BassParameterAction(35, value), gesture = 34L)
        val results = processActions(
            drag(.25f),
            drag(.75f),
            SelectChannelAction(6),
            RestoreEditAction(redo = false),
            RestoreEditAction(redo = true)
        )
        assertThat((results[3] as ChangePatchResult).performance.bass).isEqualTo(initial.performance.bass)
        assertThat((results[4] as ChangePatchResult).performance.bass.values[35]).isEqualTo(.75f)
        assertThat(repository.unsavedPatch().selectedChannel).isEqualTo(6)
        assertThat(machineProcessor.editStatus.value?.kind).isEqualTo(EditKind.CONTROL)
    }

    @Test
    fun mixedAxisUndoRestoresTheWholeStepAndRedoRestoresTheFinalValues(): Unit = runBlocking {
        val original = repository.activePatchWithSource().first().first
        val expression = original.performance.expression.withVelocity(7, 0, 80).withNote(7, 0, 60)
        val index = Patch.sequenceIndex(7, 0)
        repository.acceptPatch(
            original.copy(
                sequence = original.sequence.set(index, Patch.sequenceMask(7)),
                performance = original.performance.copy(expression = expression)
            )
        )
        fun drag(action: DraftAction) = DraftEdit(repository.draftRevision, action, gesture = 34L)
        val results = processActions(
            drag(StepGainDragAction(7, 0, -10f, first = true)),
            drag(StepNoteAction(7, 0, 1)),
            drag(StepGainDragAction(7, 0, 5f, first = true)),
            RestoreEditAction(redo = false),
            RestoreEditAction(redo = true)
        )
        assertThat((results[3] as ChangePatchResult).performance.expression).isEqualTo(expression)
        val redo = (results[4] as ChangePatchResult).performance.expression
        assertThat(redo.velocity(7, 0)).isEqualTo(75)
        assertThat(redo.note(7, 0)).isEqualTo(61)
    }

    @Test
    fun undoIncludesCreationAndPasteButKeepsEarlierGestures(): Unit = runBlocking {
        val mask = Patch.sequenceMask(7)
        val initial = repository.activePatchWithSource().first().first.copy(
            sequence = Patch.EMPTY_SEQUENCE.set(Patch.sequenceIndex(7, 0), mask)
        )
        repository.acceptPatch(initial)
        val source = repository.draftRevision
        val index = Patch.sequenceIndex(7, 1)
        val paint = ChangeSequenceAction.Paint(1, initial.sequence.set(index, mask), index to mask)
        val results = processActions(
            DraftEdit(source, StepVelocityAction(7, 0, 42), gesture = 1L),
            DraftEdit(source, paint, gesture = 2L),
            DraftEdit(source, PasteStepAction(7, 1), gesture = 2L),
            DraftEdit(source, StepNoteAction(7, 1, 1), gesture = 2L),
            RestoreEditAction(redo = false),
            RestoreEditAction(redo = true),
            resultSize = 7
        )
        val undo = results.filterIsInstance<ChangePatchResult>().first()
        assertThat(undo.sequence).isEqualTo(initial.sequence)
        assertThat(undo.performance.expression).isEqualTo(initial.performance.expression.withVelocity(7, 0, 42))
        val redo = results.last() as ChangePatchResult
        assertThat(redo.sequence).isEqualTo(paint.sequence)
        assertThat(redo.performance.expression.velocity(7, 1)).isEqualTo(42)
    }

    @Test
    fun paintCrossesCellsButStepEditsKeepSeparateTargetsAndTouches() {
        val history = EditHistory()
        val original = defaultPatch().copy(sequence = Patch.EMPTY_SEQUENCE)
        val first = original.copy(sequence = original.sequence.set(0, 1))
        val both = first.copy(sequence = first.sequence.set(1, 1))
        history.record(1, 3, ChangeSequenceAction.Paint(1, first.sequence, 0 to 1), original, first)
        history.record(1, 3, ChangeSequenceAction.Paint(1, both.sequence, 1 to 1), first, both)
        assertThat(history.restore(1, false, both)).isEqualTo(original)
        fun gain(patch: Patch, step: Int, value: Int, touch: Long): Patch {
            val expression = patch.performance.expression.withVelocity(0, step, value)
            val next = patch.copy(performance = patch.performance.copy(expression = expression))
            history.record(1, touch, StepVelocityAction(0, step, value), patch, next)
            return next
        }
        val adjusted = gain(both, 0, 60, 4)
        val neighbor = gain(adjusted, 1, 50, 4)
        assertThat(history.restore(1, false, neighbor)).isEqualTo(adjusted)
        val separate = gain(neighbor, 1, 40, 5)
        assertThat(history.restore(1, false, separate)).isEqualTo(neighbor)
        gain(separate, 1, 50, 5)
        assertThat(history.status.value).isNull()
    }

    @Test
    fun undoStepRestoresExpressionAndNewEditsDiscardRedo(): Unit = runBlocking {
        val original = repository.activePatchWithSource().first().first
        val step = ToggleLiveStepAction(original.presetKey, 0, 0)
        val results = processActions(step, RestoreEditAction(false), ChangeTempoAction(Tempo(137)), resultSize = 4)
        val undo = results[2] as ChangePatchResult
        assertThat(undo.sequence).isEqualTo(original.sequence)
        assertThat(undo.performance.expression).isEqualTo(original.performance.expression)
        assertThat(machineProcessor.editStatus.value?.redo).isFalse()
        assertThat(machineProcessor.editStatus.value?.kind).isEqualTo(EditKind.CONTROL)
    }

    @Test
    fun deletingMiddlePageMovesAllLanesAndExpressionTogether(): Unit = runBlocking {
        val original = repository.activePatchWithSource().first().first
        val expression = original.performance.expression
            .withVelocity(0, 32, 37)
            .withBassNotes(32, listOf(36, 43))
            .withSynthNotes(63, listOf(60, 64, 67))
            .copy(drumSemitones = mapOf(32 to 5))
        val sequence = Patch.EMPTY_SEQUENCE.set(0, 1).set(16, 7).set(32, 2).set(96, 4).set(160, 1).set(191, 2)
        repository.acceptPatch(
            original.copy(
                steps = Steps(64),
                sequence = sequence,
                performance = original.performance.copy(expression = expression)
            )
        )
        val result = processAction(DraftEdit(repository.draftRevision, DeletePageAction(1, Steps(64))))
        val after = repository.unsavedPatch()
        assertThat(after.steps).isEqualTo(Steps(48))
        val expected = Patch.EMPTY_SEQUENCE.set(0, 1).set(16, 2).set(80, 4).set(144, 1).set(175, 2)
        assertThat(after.sequence).isEqualTo(expected)
        assertThat(after.performance.expression.velocity(0, 16)).isEqualTo(37)
        assertThat(after.performance.expression.drumSemitone(0, 16)).isEqualTo(5)
        assertThat(after.performance.expression.bassNotes(16)).containsExactly(36, 43)
        assertThat(after.performance.expression.synthNotes(47)).containsExactly(60, 64, 67)
        assertThat(after.performance.expression.synthNotes(63)).isEmpty()
        val view = MachineStateReducer(ViewState(armedTarget = ArmedStep(6, 32)), result)
        assertThat(view.armedTarget).isNull()
        assertThat(view.sequence).isEqualTo(after.sequence)
        assertThat(view.steps).isEqualTo(after.steps)
        verify(pureData).changeSteps(after.steps)
        verify(pureData).changeSequence(after.mutedSequence(), after.sequence)
        verify(pureData).changeExpression(after.performance.expression)
    }

    @Test
    fun deletionGuardsFirstAndUnavailablePagesAndClearsTheOnlyPage(): Unit = runBlocking {
        val original = repository.activePatchWithSource().first().first.copy(
            steps = Steps(20),
            sequence = Patch.EMPTY_SEQUENCE.set(0, 2).set(18, 3).set(48, 4)
        )
        repository.acceptPatch(original)
        machineProcessor(
            flowOf(DeletePageAction(0, Steps(20)), DeletePageAction(2, Steps(20)), DeletePageAction(1, Steps(32)))
        ).toList()
        assertThat(repository.unsavedPatch()).isEqualTo(original)
        processAction(DeletePageAction(1, Steps(20)))
        assertThat(repository.unsavedPatch().sequence).isEqualTo(Patch.EMPTY_SEQUENCE.set(0, 2).set(48, 4))
        processAction(DeletePageAction(0, Steps(16)))
        val cleared = repository.unsavedPatch()
        assertThat(cleared.steps).isEqualTo(Steps(16))
        assertThat(cleared.sequence).isEqualTo(Patch.EMPTY_SEQUENCE.set(48, 4))
        assertThat(cleared.performance.tracks).isEqualTo(original.performance.tracks)
        assertThat(original.copy(steps = Steps(35)).deletePage(1).steps).isEqualTo(Steps(19))
        assertThat(original.copy(steps = Steps(8)).deletePage(0).steps).isEqualTo(Steps(8))
    }

    @Test
    fun pagePastesFromOneSnapshotRetainNewerHitsAndSourceGain(): Unit = runBlocking {
        val initial = repository.activePatchWithSource().first().first
        val copied = Patch.EMPTY_SEQUENCE.set(0, 1)
        val expression = initial.performance.expression.withVelocity(0, 0, 37)
        repository.acceptPatch(
            initial.copy(
                steps = Steps(48),
                sequence = copied.set(1, 2),
                performance = initial.performance.copy(expression = expression.withVelocity(0, 0, 89))
            )
        )
        val source = repository.draftRevision
        fun paste(page: Int) = DraftEdit(
            source,
            ChangeSequenceAction.Paste(copied, expression, sourcePage = 0, destinationPage = page)
        )
        val results = machineProcessor(flowOf(paste(1), paste(2))).toList()
        val states = results.runningFold(ViewState(sequenceId = 41), MachineStateReducer)
        assertThat(states.map { it.sequenceId }.distinct()).containsExactly(41, 42, 43).inOrder()
        assertThat(states.first { it.sequenceId == 42 }.sequence[32]).isEqualTo(0)
        assertThat(states.last().sequence[32]).isEqualTo(1)

        val after = repository.unsavedPatch()
        assertThat(after.sequence).isEqualTo(copied.set(1, 2).set(16, 1).set(32, 1))
        assertThat(after.performance.expression.velocity(0, 0)).isEqualTo(89)
        assertThat(after.performance.expression.velocity(0, 16)).isEqualTo(37)
        assertThat(after.performance.expression.velocity(0, 32)).isEqualTo(37)

        val grid = states.last()
        val tap = ChangeSequenceAction.Paint(grid.sequenceId, grid.sequence.set(32, 0), 32 to 1)
        val painted = machineProcessor(flowOf(DraftEdit(source, tap))).toList().fold(grid, MachineStateReducer)
        assertThat(painted.sequenceId).isEqualTo(grid.sequenceId)
        assertThat(painted.sequence[32]).isEqualTo(0)
        assertThat(repository.unsavedPatch().sequence).isEqualTo(painted.sequence)
    }

    @Test
    fun sameNameReloadRejectsQueuedEditsAndLateCommits(): Unit = runBlocking {
        val original = repository.activePatchWithSource().first().first
        val source = repository.draftRevision
        val changed = original.sequence.set(0, original.sequence[0] xor 1)
        val queued = DraftEdit(source, ChangeSequenceAction.Paint(42, changed, 0 to 1))
        assertThat(repository.selectPatch(original.title, original.bank)).isEqualTo(1)
        val reloaded = repository.unsavedPatch()

        val scope = Settings(sequenceEnabled = true)
        val stale = listOf(
            ChangeTempoAction(Tempo(137)),
            ChangeSwingAction(Swing(20)),
            ChangeStepsAction(Steps(48)),
            TrackLengthAction(3, 42),
            ChangePanAction(Pan(.25f), 1),
            TrackVolumeAction(2, .8f),
            RatchetRateAction(original.presetKey, 3, 4),
            ChannelTapAction(3, 1000),
            ChannelTapAction(3, 1100),
            AssignLivePadAction(original.presetKey, 0, 0, true, 4, LivePadAssignment(1, 2), null),
            LiveArmAction(original.presetKey, 3, LiveArm.RATCHET, true),
            LiveArmAction(original.presetKey, 7, LiveArm.RANDOM, true),
            BassParameterAction(25, .75f),
            BassGainAction(.3f),
            DrumParameterAction(0, 7, .33f),
            MoveDrumPadAction(1, DrumAxes(0, 9), Position(.1f, .8f)),
            VoiceSoundAction(0, randomize = true),
            SynthParameterAction(3, .25f),
            ChangePatchAction.Reset(scope),
            ChangePatchAction.Randomize(scope)
        ).map { DraftEdit(source, it) }
        assertThat(machineProcessor((stale + queued).asFlow()).toList()).isEmpty()
        assertThat(repository.updateDraft(source) { it.copy(sequence = changed) }).isNull()
        assertThat(repository.unsavedPatch()).isEqualTo(reloaded)
    }

    @Test
    fun retriesRejectedPresetOnceAndAllowsExplicitRetry(): Unit = runBlocking {
        val rejected = IllegalStateException("Rejected preset")
        doThrow(rejected).doThrow(rejected).doNothing().whenever(pureData).changePerformance(any())
        val failed = processAction(LoadAction)
        assertThat(failed).isEqualTo(LoadFailedResult(rejected))
        verify(pureData, times(2)).changePerformance(any())
        verify(playbackController, never()).markPresetReady()
        val blocked = org.mockito.Mockito.mockStatic(android.util.Log::class.java).use {
            MachineStateReducer(ViewState(), failed)
        }
        assertThat(blocked.loadFailed).isTrue()
        val retry = processAction(RetryLoadAction)
        assertThat(retry).isInstanceOf(LoadResult::class.java)
        assertThat(MachineStateReducer(blocked, retry).loadFailed).isFalse()
        verify(playbackController).markPresetReady()
    }

    @Test
    fun retriesPatchOpenOnceBeforeObservingPresets(): Unit = runBlocking {
        whenever(playbackController.openPatch()).thenThrow(IllegalStateException("Open failed")).thenReturn(Unit)
        assertThat(processAction(LoadAction)).isInstanceOf(LoadResult::class.java)
        verify(playbackController, times(2)).openPatch()
        verify(playbackController).markPresetReady()
    }

    @Test
    fun liveAuditionRoutesNotesAndDrumTuningWithoutEditingThePatch(): Unit = runBlocking {
        processAction(LoadAction)
        clearInvocations(pureData)
        val before = repository.unsavedPatch()
        val notes = listOf(60, 64)
        val actions = flowOf(
            LiveNotesAction(7, notes),
            LiveNotesAction(7, emptyList()),
            LiveNotesAction(6, notes),
            LiveNotesAction(6, emptyList()),
            LiveDrumAction(0, 0),
            LiveDrumAction(5, 11)
        )
        assertThat(machineProcessor(actions).toList()).isEmpty()
        val order = inOrder(pureData)
        order.verify(pureData).synthNotes(notes, false)
        order.verify(pureData).synthNotes(emptyList(), false)
        order.verify(pureData).bassNotes(notes)
        order.verify(pureData).bassNotes(emptyList())
        verify(pureData).liveDrumHit(0, 0)
        verify(pureData).liveDrumHit(5, 11)
        assertThat(repository.unsavedPatch()).isEqualTo(before)
    }

    @Test
    fun liveStepTapsTargetTheDisplayedPattern(): Unit = runBlocking {
        processAction(LoadAction)
        processAction(ChangeStepsAction(Steps(64)))
        val before = repository.unsavedPatch()
        val expected = before.sequence.toMutableList()
        for (step in listOf(16, 32, 48, 63)) {
            processAction(ToggleLiveStepAction(before.presetKey, 0, step))
            val index = Patch.sequenceIndex(0, step)
            expected[index] = expected[index] xor Patch.sequenceMask(0)
            assertThat(repository.unsavedPatch().sequence).isEqualTo(expected)
        }
    }

    @Test
    fun liveStepTapsKeepSelectionAndOtherBitsAndRespectLaneLength(): Unit = runBlocking {
        processAction(LoadAction)
        processAction(SelectChannelAction(6))
        processAction(TrackLengthAction(0, 4))
        val before = repository.unsavedPatch()
        val lastEnabled = ToggleLiveStepAction(before.presetKey, 0, 3)
        val sameStepOtherDrum = lastEnabled.copy(channel = 1)
        val results = machineProcessor(
            flowOf(lastEnabled, sameStepOtherDrum, lastEnabled, lastEnabled.copy(step = 4))
        ).toList()

        val index = Patch.sequenceIndex(0, 3)
        val firstMask = Patch.sequenceMask(0)
        val secondMask = Patch.sequenceMask(1)
        val original = before.sequence[index]
        assertThat(results.filterIsInstance<ChangeSequenceResult>().map { it.sequence[index] })
            .containsExactly(original xor firstMask, original xor firstMask xor secondMask, original xor secondMask)
            .inOrder()
        val after = repository.unsavedPatch()
        assertThat(after.sequence).isEqualTo(before.sequence.set(index, original xor secondMask))
        assertThat(after.selectedChannel).isEqualTo(6)
    }

    @Test
    fun liveAuditionKeepsFocusPitchForNewPolyStepsAndLegacyTriggers(): Unit = runBlocking {
        processAction(LoadAction)
        processAction(SynthNotesAction(listOf(48), held = false))
        verify(pureData).changeSynthFallback(48)
        machineProcessor(flowOf(SynthNotesAction(emptyList(), held = false))).toList()
        clearInvocations(pureData)

        machineProcessor(flowOf(LiveNotesAction(7, listOf(60)), LiveNotesAction(7, emptyList()))).toList()
        verify(pureData).synthNotes(listOf(60), false)
        verify(pureData, never()).changeSynthFallback(any())
        val patch = repository.unsavedPatch()
        val step = (0 until 16).first { patch.sequence[Patch.sequenceIndex(7, it)] and Patch.sequenceMask(7) == 0 }
        processAction(ToggleLiveStepAction(patch.presetKey, 7, step))
        val performance = repository.unsavedPatch().performance
        assertThat(performance.synth.lastNote).isEqualTo(48)
        assertThat(performance.expression.synthNotes(step)).containsExactly(48)
    }

    @Test
    fun livePitchedStepsInitializeAndClearNotesWithoutChangingSelection(): Unit = runBlocking {
        processAction(LoadAction)
        val before = repository.unsavedPatch()
        for (channel in 6..7) {
            val step = 0
            val toggle = ToggleLiveStepAction(before.presetKey, channel, step)
            val index = Patch.sequenceIndex(channel, step)
            val mask = Patch.sequenceMask(channel)
            if (repository.unsavedPatch().sequence[index] and mask != 0) processAction(toggle)
            processAction(toggle)
            val added = repository.unsavedPatch()
            assertThat(added.sequence[index] and mask).isEqualTo(mask)
            assertThat(added.performance.expression.pitchedNotes(channel, step)).isNotEmpty()
            processAction(toggle)
            val removed = repository.unsavedPatch()
            assertThat(removed.sequence[index] and mask).isEqualTo(0)
            assertThat(removed.performance.expression.pitchedNotes(channel, step)).isEmpty()
            assertThat(removed.selectedChannel).isEqualTo(before.selectedChannel)
        }
    }

    @Test
    fun livePadEditUsesVisibleAxesAndKeepsNewerQueuedChanges(): Unit = runBlocking {
        val original = testDao.patch
        for (stored in listOf(LivePadAssignment(5, 8), LivePadAssignment(5, 7), LivePadAssignment(5, null), null)) {
            val tracks = original.performance.tracks.toMutableList()
            tracks[0] = tracks[0].copy(livePads = if (stored == null) emptyMap() else mapOf(0 to stored))
            val patch = original.copy(performance = original.performance.copy(tracks = tracks))
            repository.acceptPatch(patch.toEntity(patch.title).toPatch())
            assertThat(repository.unsavedPatch().performance.tracks[0].livePads[0]).isEqualTo(stored)
            val visible = when {
                stored == null -> LivePadAssignment(0, 7)
                stored.y == 8 -> LivePadAssignment(5, 7)
                else -> stored
            }
            val gainOnX = AssignLivePadAction(patch.presetKey, 0, 0, true, 7, visible, stored)
            processAction(gainOnX)
            val edited = repository.unsavedPatch().toEntity(patch.title).toPatch()
            assertThat(edited.performance.tracks[0].livePads[0]).isEqualTo(LivePadAssignment(7, null))
            // A second menu action can arrive before the first edit is displayed.
            processAction(gainOnX.copy(horizontal = false, destination = 3))
            val updated = repository.unsavedPatch()
            assertThat(updated.performance.tracks[0].livePads[0]).isEqualTo(LivePadAssignment(7, 3))
        }
    }

    @Test
    fun queuedLiveEditsOnlyApplyToTheMatchingBankAndTitle(): Unit = runBlocking {
        val active = testDao.patch.copy(bank = PatchBank.USER, sequence = Patch.EMPTY_SEQUENCE)
        repository.acceptPatch(active)
        whenever(pureData.drumHit(0, DrumHitGesture.RELEASE.command)).thenReturn(2L)
        val previous = LivePadAssignment(1, 2)
        fun edits(key: PresetKey) = flowOf(
            ToggleLiveStepAction(key, 0, 0),
            RatchetRateAction(key, 0, 3),
            LiveArmAction(key, 0, LiveArm.RANDOM, true),
            AssignLivePadAction(key, 0, 0, true, 4, previous, null),
            DrumHitAction(0, key, DrumHitGesture.RELEASE)
        )

        val staleResults = machineProcessor(edits(PresetKey(PatchBank.FACTORY, active.title))).toList()
        assertThat(staleResults.filterIsInstance<ErrorResult>()).isEmpty()
        assertThat(repository.unsavedPatch()).isEqualTo(active)
        val results = machineProcessor(edits(active.presetKey)).toList()
        assertThat(results.filterIsInstance<ErrorResult>()).isEmpty()
        val updated = repository.unsavedPatch()
        for (step in 0..1) {
            assertThat(updated.sequence[Patch.sequenceIndex(0, step)]).isEqualTo(Patch.sequenceMask(0))
        }
        assertThat(updated.performance.tracks[0].ratchetRate).isEqualTo(3)
        assertThat(updated.performance.tracks[0].randomArmed).isTrue()
        assertThat(updated.performance.tracks[0].livePads[0]).isEqualTo(LivePadAssignment(4, 2))
    }

    @Test
    fun failedActionDoesNotStopLaterActions(): Unit = runBlocking {
        val failure = IllegalStateException("Audio unavailable")
        doThrow(failure).doAnswer { Unit }.whenever(playbackController).cutEffects()

        val results = machineProcessor(flowOf(CutEffectsAction, CutEffectsAction, DebugAction(false))).toList()

        assertThat(results).containsExactly(ErrorResult(failure), DebugResult(true))
        verify(playbackController, times(2)).cutEffects()
    }

    @Test
    fun failedSettingsUpdateDoesNotEndTheSubscription(): Unit = runBlocking {
        val failure = IllegalStateException("Audio unavailable")
        val first = Settings(fourNoteSynth = false)
        val second = Settings(fourNoteSynth = true)
        whenever(settingsRepository.settings).thenReturn(flowOf(first, second))
        doThrow(failure).whenever(pureData).synthPolyphony(false)

        val results = machineProcessor(flowOf(SettingsAction)).toList()

        assertThat(results).containsExactly(ErrorResult(failure), SettingsResult(second)).inOrder()
        verify(pureData).synthPolyphony(true)
    }

    @Test
    fun polyphonyRetriesWithoutAnotherSettingsEmission(): Unit = runBlocking {
        val four = Settings(fourNoteSynth = true)
        whenever(settingsRepository.settings).thenReturn(flowOf(four))
        doThrow(IllegalStateException("Pd")).doNothing().whenever(pureData).synthPolyphony(true)
        assertThat(machineProcessor(flowOf(SettingsAction)).toList()).containsExactly(SettingsResult(four))
        verify(pureData, times(2)).synthPolyphony(true)
        assertThat(machineProcessor.settingsFailed.value).isFalse()
    }

    @Test
    fun unrelatedSettingsLeavePolyphonyUnchanged(): Unit = runBlocking {
        val initial = Settings(fourNoteSynth = false)
        val browser = initial.copy(presetBankFilter = "Factory")
        val fourNotes = browser.copy(fourNoteSynth = true)
        val sound = fourNotes.copy(soundEnabled = !fourNotes.soundEnabled)
        whenever(settingsRepository.settings).thenReturn(flowOf(initial, browser, fourNotes, sound))

        val results = machineProcessor(flowOf(SettingsAction)).toList()

        assertThat(results).containsExactly(
            SettingsResult(initial),
            SettingsResult(browser),
            SettingsResult(fourNotes),
            SettingsResult(sound)
        ).inOrder()
        verify(pureData, times(1)).synthPolyphony(false)
        verify(pureData, times(1)).synthPolyphony(true)
    }

    @Test
    fun selectionAndPositionBurstsEditTheirIntendedChannels(): Unit = runBlocking {
        repository.activePatchWithSource().first()
        val snare = Position(.21f, .31f)
        val clap = Position(.41f, .51f)

        val results = machineProcessor(
            flowOf(
                SelectChannelAction(1),
                SelectSettingAction(1),
                DrumParameterAction(1, 7, snare.x),
                DrumParameterAction(1, 1, snare.y),
                SelectChannelAction(2),
                SelectSettingAction(1),
                DrumParameterAction(2, 4, clap.x),
                DrumParameterAction(2, 5, clap.y)
            )
        ).toList()

        val patch = repository.unsavedPatch()
        assertThat(patch.channels[1].settings[1].position).isEqualTo(snare)
        assertThat(patch.channels[2].settings[1].position).isEqualTo(clap)
        assertThat(patch.selectedChannel).isEqualTo(2)
        assertThat(results.map { it::class }).containsExactly(
            SelectChannelResult::class,
            SelectSettingResult::class,
            VoiceSettingsResult::class,
            VoiceSettingsResult::class,
            SelectChannelResult::class,
            SelectSettingResult::class,
            VoiceSettingsResult::class,
            VoiceSettingsResult::class
        ).inOrder()
    }

    @Test
    fun packedTriggerChangesResetRemovedStepsAndKeepSuppliedExpression(): Unit = runBlocking {
        val initial = repository.activePatchWithSource().first().first
        val before = initial.copy(
            steps = Steps(64),
            sequence = initial.sequence.set(0, 3).set(2 * Patch.STEPS + 63, 2),
            performance = initial.performance.copy(
                expression = initial.performance.expression.withVelocity(0, 0, 20)
                    .withChanges(listOf(StepParameterChange.DrumPitch(0, 0, 15))).withVelocity(1, 0, 30)
                    .withChanges(listOf(StepParameterChange.DrumPitch(1, 0, -8))).withSynthNotes(63, listOf(48, 52))
            )
        )
        repository.acceptPatch(before)
        val expression = before.performance.expression.withBassNotes(63, listOf(80, 84)).withVelocity(6, 63, 42)

        machineProcessor(
            flowOf(
                ChangeSequenceAction.Paint(123, before.sequence.set(0, 2), 0 to 1),
                ChangeSequenceAction.Paste(before.sequence.set(2 * Patch.STEPS + 63, 1), expression, 3, 3)
            )
        ).toList()

        val result = repository.unsavedPatch().performance.expression
        assertThat(result.velocity(0, 0)).isEqualTo(75)
        assertThat(result.drumPitchOffset(0, 0)).isEqualTo(0)
        assertThat(result.velocity(1, 0)).isEqualTo(30)
        assertThat(result.drumPitchOffset(1, 0)).isEqualTo(-8)
        assertThat(result.note(7, 63)).isEqualTo(-1)
        assertThat(result.synthNotes(63)).isEmpty()
        assertThat(result.bassNotes(63)).containsExactly(80, 84).inOrder()
        assertThat(result.velocity(6, 63)).isEqualTo(42)
    }

    @Test
    fun cancellationDoesNotBecomeAnErrorOrProcessLaterActions(): Unit = runBlocking {
        doThrow(CancellationException("Screen closed")).whenever(playbackController).cutEffects()

        val results = machineProcessor(flowOf(CutEffectsAction, CutEffectsAction)).toList()

        assertThat(results).isEmpty()
        verify(playbackController).cutEffects()
    }

    @Test
    fun load() = runBlocking {
        val actual = processAction(LoadAction)
        val expected = LoadResult(
            voiceSettings = repository.unsavedPatch().channels.map { it.settings },
            voicePans = testDao.patch.channels.map { it.pan },
            performance = testDao.patch.performance,
            title = testDao.patch.title,
            sequenceId = testUid,
            sequence = testDao.patch.sequence,
            mutedChannels = testDao.patch.mutedChannels,
            selectedChannel = testDao.patch.selectedChannel,
            selectedSetting = 0,
            settingsSize = 6,
            hText = "Pitch",
            vText = "Gain",
            position = Position(0.49f, .45f),
            pan = Pan(0.5f),
            tempo = testDao.patch.tempo,
            swing = testDao.patch.swing,
            steps = testDao.patch.steps
        )
        assertThat(actual).isEqualTo(expected)

        verify(pureData, times(1)).changeSequence(testDao.patch.sequence)
        verify(pureData, times(1)).changeSwing(testDao.patch.swing)
        verify(pureData, times(1)).changeSteps(testDao.patch.steps)
        testDao.patch.channels.forEach { channel ->
            verify(pureData, times(1)).changePan(channel.name, channel.pan)
            channel.settings.forEach { setting ->
                verify(pureData, times(1)).changeSetting(channel.name, setting)
            }
        }
        verify(playbackController, times(1)).updateInfo(testDao.patch.title, testDao.patch.tempo)
        val initialization = inOrder(pureData, playbackController)
        verify(pureData, never()).clearRecallTails()
        initialization.verify(pureData).changeTempoAndEffects(testDao.patch)
        initialization.verify(pureData).changeSteps(testDao.patch.steps)
        initialization.verify(pureData).rewindSequencer()
        initialization.verify(playbackController).markPresetReady()
        initialization.verify(playbackController).resumeAudio()
    }

    @Test
    fun rejectedInstrumentRetriesOnlyItsVoiceWithoutReimporting(): Unit = runBlocking {
        withTimeout(5000L) {
            val loaded = CompletableDeferred<Unit>()
            val results = async {
                machineProcessor(flowOf(LoadAction)).onEach {
                    if (it is LoadResult) loaded.complete(Unit)
                }.take(2).toList()
            }
            loaded.await()
            val source = repository.draftRevision
            clearInvocations(pureData)
            doThrow(IllegalStateException("Pd")).doNothing().whenever(pureData).sendSynthSound(any())
            val patch = repository.unsavedPatch()
            val synth = patch.performance.synth.withValue(0, .25f)
            val sound = patch.copy(performance = patch.performance.copy(synth = synth))
            repository.recallInstrument(InstrumentPreset.capture(sound, "Lead", InstrumentPreset.RETRO))
            assertThat(results.await().last()).isInstanceOf(ChangePatchResult::class.java)
            assertThat(repository.draftRevision).isEqualTo(source + 1)
            verify(pureData, times(2)).sendSynthSound(synth.values)
            verify(pureData, never()).changePerformance(any())
        }
    }

    @Test
    fun instrumentRecallUpdatesAudioWithoutResettingTheOtherSynthOrPattern(): Unit = runBlocking {
        withTimeout(5000L) {
            val loaded = CompletableDeferred<Unit>()
            val results = async {
                machineProcessor(flowOf(LoadAction)).onEach {
                    if (it is LoadResult) loaded.complete(Unit)
                }.take(2).toList()
            }
            loaded.await()
            clearInvocations(pureData, playbackController)
            val source = testDao.patch.let {
                it.copy(performance = it.performance.copy(synth = it.performance.synth.withValue(33, .2f)))
            }
            repository.recallInstrument(InstrumentPreset.capture(source, "New lead", InstrumentPreset.RETRO))
            assertThat(results.await().last()).isInstanceOf(ChangePatchResult::class.java)
            val recalled = repository.unsavedPatch()
            verify(pureData).sendSynthSound(recalled.performance.synth.values)
            verify(pureData).recallLfos(recalled.performance.lfos)
            verify(pureData, never()).changeBassParameter(any(), any())
            verify(pureData, never()).changePerformance(any())
            verify(pureData, never()).changeSequence(any(), any())
            verify(pureData, never()).changeTempoAndEffects(any())
            verify(pureData, never()).clearRecallTails()
            verify(pureData, never()).changeSwing(any())
            verify(pureData, never()).changeSteps(any())
            verify(pureData, never()).rewindSequencer()
            verify(playbackController, never()).updateInfo(any(), any())
            assertThat(recalled.title).isEqualTo(testDao.patch.title)
        }
    }

    @Test
    fun resume(): Unit = runBlocking {
        val loaded = MachineStateReducer(ViewState(), processAction(LoadAction))
        clearInvocations(playbackController)

        val actual = processAction(ResumeAction)
        val expected = ResumeResult(
            position = Position(0.49f, .45f),
            pan = Pan(0.5f)
        )
        assertThat(actual).isEqualTo(expected)
        assertThat(MachineStateReducer(loaded, actual)).isEqualTo(loaded)
        verify(playbackController).resumeAudio()
    }

    @Test
    fun focusObservationRetriesOnceThenRecoversThroughManualRetry(): Unit = runBlocking {
        var starts = 0
        whenever(audioFocus.audioFocus).thenReturn(
            flow {
                if (++starts <= 2) error("Focus unavailable")
                emit(true)
                emit(false)
            }
        )
        processAction(machineProcessor.toggleTransport())
        val failed = withTimeout(5000) { machineProcessor(flowOf(PlaybackAction)).toList() }
        assertThat(failed).containsExactly(PlaybackResult(false))
        assertThat(starts).isEqualTo(2)
        assertThat(machineProcessor.focusFailed.value).isTrue()
        verify(audioFocus).abandonAudioFocus()
        verify(playbackController).stopPlayback()
        whenever(settingsRepository.settings).thenReturn(flowOf(Settings()))
        val recovered = withTimeout(5000) { machineProcessor(flowOf(RetryFocusAction)).toList() }
        assertThat(recovered.filterIsInstance<PlaybackResult>()).hasSize(2)
        assertThat(starts).isEqualTo(3)
        assertThat(machineProcessor.focusFailed.value).isFalse()
    }

    @Test
    fun transientFocusExceptionDoesNotLosePlayOrTheSubsequentLoss(): Unit = runBlocking {
        var starts = 0
        whenever(audioFocus.audioFocus).thenReturn(
            flow {
                if (++starts == 1) error("Transient failure")
                emit(true)
                emit(false)
            }
        )
        processAction(machineProcessor.toggleTransport())
        assertThat(machineProcessor(flowOf(PlaybackAction)).toList()).containsExactly(
            PlaybackResult(true),
            PlaybackResult(false, transportRequested = true)
        ).inOrder()
        assertThat(starts).isEqualTo(2)
        assertThat(machineProcessor.focusFailed.value).isFalse()
    }

    @Test
    fun rejectedStopKeepsTheNextTapAStop(): Unit = runBlocking {
        whenever(audioFocus.audioFocus).thenReturn(flowOf(true))
        processAction(PlaybackAction)
        processAction(machineProcessor.toggleTransport())
        clearInvocations(playbackController)
        val rejected = PlaybackController.StopRejected(IllegalStateException("Pd"))
        doThrow(rejected).doAnswer { Unit }.whenever(playbackController).stopPlayback()
        assertThat(machineProcessor(flowOf(machineProcessor.toggleTransport())).toList())
            .containsExactly(PlaybackResult(true), ErrorResult(rejected)).inOrder()
        assertThat(processAction(machineProcessor.toggleTransport())).isEqualTo(PlaybackResult(false))
        verify(playbackController, times(2)).stopPlayback()
        verify(playbackController, never()).startPlayback(any())
    }

    @Test
    fun failedPlaybackTurnsOffPlayAndAnOldSignalCannotStopTheRetry(): Unit = runBlocking {
        whenever(audioFocus.audioFocus).thenReturn(flowOf(true))
        processAction(PlaybackAction)
        assertThat(processAction(machineProcessor.toggleTransport())).isEqualTo(PlaybackResult(true))
        val token = Any()
        whenever(playbackController.consumePlaybackFailure(token)).thenReturn(true, false)
        assertThat(processAction(FailedPlaybackAction(token))).isEqualTo(PlaybackResult(false))
        assertThat(processAction(machineProcessor.toggleTransport())).isEqualTo(PlaybackResult(true))
        assertThat(machineProcessor(flowOf(FailedPlaybackAction(token))).toList()).isEmpty()
        assertThat(processAction(machineProcessor.toggleTransport())).isEqualTo(PlaybackResult(false))
    }

    @Test
    fun playbackRequiresAnExplicitTransportRequest() = runBlocking {
        processAction(machineProcessor.toggleTransport())
        whenever(audioFocus.audioFocus)
            .doReturn(flowOf(false, true))

        val expected = listOf(PlaybackResult(false, transportRequested = true), PlaybackResult(true))
        val actual = processActions(PlaybackAction, resultSize = expected.size)
        assertThat(actual).isEqualTo(expected)

        verify(playbackController, times(1)).stopPlayback()
        verify(playbackController, times(1)).startPlayback(any())
    }

    @Test
    fun transientLossMutesAndResumesMonitoringButStopLeavesTailsAudible(): Unit = runBlocking {
        processAction(machineProcessor.toggleTransport())
        whenever(audioFocus.audioFocus).thenReturn(flowOf(true, false, true))
        assertThat(processActions(PlaybackAction, resultSize = 3))
            .containsExactly(
                PlaybackResult(true),
                PlaybackResult(false, transportRequested = true),
                PlaybackResult(true)
            )
            .inOrder()

        val order = inOrder(pureData, playbackController)
        order.verify(pureData).monitorFocus(true)
        order.verify(playbackController).startPlayback(any())
        order.verify(pureData).monitorFocus(false)
        order.verify(playbackController).stopPlayback()
        order.verify(pureData).monitorFocus(true)
        order.verify(playbackController).startPlayback(any())

        clearInvocations(pureData, playbackController)
        assertThat(processAction(machineProcessor.toggleTransport())).isEqualTo(PlaybackResult(false))
        verify(playbackController).stopPlayback()
        verify(pureData, never()).monitorFocus(false)
    }

    @Test
    fun playAfterPermanentLossRestoresMonitoringOnTheNewGrant(): Unit = runBlocking {
        processAction(machineProcessor.toggleTransport())
        whenever(audioFocus.transportRequestEnded()).thenReturn(true)
        whenever(audioFocus.audioFocus).thenReturn(flowOf(true, false))
        assertThat(processActions(PlaybackAction, resultSize = 2))
            .containsExactly(PlaybackResult(true), PlaybackResult(false)).inOrder()
        verify(pureData).monitorFocus(false)
        clearInvocations(pureData, playbackController)

        assertThat(processAction(machineProcessor.toggleTransport()))
            .isEqualTo(PlaybackResult(false, transportRequested = true))
        verify(playbackController, never()).startPlayback(any())
        whenever(audioFocus.audioFocus).thenReturn(flowOf(true))
        assertThat(processAction(PlaybackAction)).isEqualTo(PlaybackResult(true))
        val order = inOrder(pureData, playbackController)
        order.verify(pureData).monitorFocus(true)
        order.verify(playbackController).startPlayback(any())
    }

    @Test
    fun cancelledPlayTraceCannotFollowTheNextFocusGrant(): Unit = runBlocking {
        val first = StartupDiagnostics.PlayAttempt()
        val stop = StartupDiagnostics.PlayAttempt()
        val retry = StartupDiagnostics.PlayAttempt()
        val waiting = PlaybackResult(false, transportRequested = true)
        assertThat(processAction(machineProcessor.toggleTransport(first))).isEqualTo(waiting)
        assertThat(processAction(machineProcessor.toggleTransport(stop))).isEqualTo(PlaybackResult(false))
        assertThat(processAction(machineProcessor.toggleTransport(retry))).isEqualTo(waiting)
        whenever(audioFocus.audioFocus).thenReturn(flowOf(true))
        assertThat(processAction(PlaybackAction)).isEqualTo(PlaybackResult(true))
        verify(playbackController, never()).startPlayback(org.mockito.kotlin.argThat { attempt === first })
        verify(playbackController, never()).startPlayback(org.mockito.kotlin.argThat { attempt === stop })
        verify(playbackController).startPlayback(org.mockito.kotlin.argThat { attempt === retry })
    }

    @Test
    fun playWaitsForAReplacementGrantWhenCachedFocusIsExpired(): Unit = runBlocking {
        whenever(audioFocus.audioFocus).thenReturn(flowOf(true))
        processAction(PlaybackAction)
        whenever(audioFocus.isOutdated(true)).thenReturn(true)
        assertThat(processAction(machineProcessor.toggleTransport()))
            .isEqualTo(PlaybackResult(false, transportRequested = true))
        verify(playbackController, never()).startPlayback(any())

        whenever(audioFocus.isOutdated(true)).thenReturn(false)
        assertThat(processAction(PlaybackAction)).isEqualTo(PlaybackResult(true))
        verify(playbackController).startPlayback(any())
    }

    @Test
    fun failedPanicRestartPublishesStopAndLetsPlayRetry(): Unit = runBlocking {
        whenever(audioFocus.audioFocus).thenReturn(flowOf(true))
        processAction(PlaybackAction)
        assertThat(processAction(machineProcessor.toggleTransport())).isEqualTo(PlaybackResult(true))
        val error = PlaybackController.PanicRestartException(IllegalStateException("Stream unavailable"))
        doThrow(error).whenever(playbackController).panic()

        assertThat(processActions(PanicAction, resultSize = 2))
            .containsExactly(PlaybackResult(false), ErrorResult(error)).inOrder()
        assertThat(processAction(machineProcessor.toggleTransport())).isEqualTo(PlaybackResult(true))
        verify(playbackController, times(2)).startPlayback(any())
    }

    @Test
    fun stopWinsWhileFocusIsStartingPlayback(): Unit = runBlocking {
        processAction(machineProcessor.toggleTransport())
        whenever(audioFocus.audioFocus).thenReturn(flowOf(true))
        val starting = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var running = false
        whenever(playbackController.startPlayback(any())).doSuspendableAnswer {
            starting.complete(Unit)
            release.await()
            running = true
        }
        whenever(playbackController.stopPlayback()).thenAnswer { running = false }

        val actions = flow<Action> {
            emit(PlaybackAction)
            starting.await()
            emit(machineProcessor.toggleTransport())
            emit(DebugAction(false))
        }
        val results = withTimeout(5000) {
            machineProcessor(actions).onEach { if (it is DebugResult) release.complete(Unit) }.toList()
        }
        assertThat(running).isFalse()
        assertThat(results.filterIsInstance<PlaybackResult>())
            .containsExactly(PlaybackResult(false, transportRequested = true), PlaybackResult(false)).inOrder()
    }

    @Test
    fun repeatedTapsTogglePendingPlayBeforeAnotherRender() = runBlocking {
        val actions = List(3) { machineProcessor.toggleTransport() }
        val actual = processActions(*actions.toTypedArray())
        val pending = PlaybackResult(false, transportRequested = true)
        val expected = listOf(PlaybackResult(false), PlaybackResult(false), pending)
        assertThat(actual).isEqualTo(expected)

        verify(audioFocus).requestAudioFocus()
        verify(playbackController, times(1)).stopPlayback()
    }

    @Test
    fun focusDenialExplainsRejectionAndClearsOnRetry(): Unit = runBlocking {
        processAction(machineProcessor.toggleTransport())
        whenever(audioFocus.audioFocus).thenReturn(flowOf(false))
        whenever(audioFocus.transportRequestEnded()).thenReturn(true)
        whenever(audioFocus.denied()).thenReturn(true)
        assertThat(processAction(PlaybackAction)).isEqualTo(PlaybackResult(false))
        assertThat(machineProcessor.playRejection.value).isEqualTo(MachineProcessor.PlayRejection.FOCUS)
        assertThat(machineProcessor.requestedPlay.value).isNull()
        processAction(machineProcessor.toggleTransport())
        assertThat(machineProcessor.playRejection.value).isNull()
        verify(playbackController, never()).startPlayback(any())
    }

    @Test
    fun delayedStartOnlyConfirmsTheCurrentRequest(): Unit = runBlocking {
        whenever(audioFocus.audioFocus).thenReturn(flowOf(true))
        processAction(PlaybackAction)
        val click = machineProcessor.toggleTransport()
        val target = checkNotNull(click.target)
        assertThat(machineProcessor.requestedPlay.value).isSameInstanceAs(target)
        target.waiting = true
        assertThat(processAction(click)).isEqualTo(PlaybackResult(false, transportRequested = true))
        target.waiting = false
        assertThat(processAction(PlaybackStartedAction(target))).isEqualTo(PlaybackResult(true))
        processAction(machineProcessor.toggleTransport())
        assertThat(machineProcessor.requestedPlay.value).isNull()
        assertThat(machineProcessor(flowOf(PlaybackStartedAction(target))).toList()).isEmpty()
    }

    @Test
    fun failedFocusGrantAndImmediateRetryRestoreStoppedTarget(): Unit = runBlocking {
        var state = MachineStateReducer(ViewState(), processAction(LoadAction))
        state = MachineStateReducer(state, processAction(ArmStepAction(7, 5)))
        state = MachineStateReducer(state, processAction(machineProcessor.toggleTransport()))
        assertThat(state.keyboardTarget).isNull()
        whenever(audioFocus.audioFocus).thenReturn(flowOf(true))
        val failure = IllegalStateException("Stream failed")
        doThrow(failure).doThrow(failure).doAnswer { Unit }.whenever(playbackController).startPlayback(any())

        repeat(2) { index ->
            val action = if (index == 0) PlaybackAction else machineProcessor.toggleTransport()
            val results = processActions(action, resultSize = 2)
            assertThat(results).containsExactly(PlaybackResult(false), ErrorResult(failure)).inOrder()
            state = MachineStateReducer(state, results.first())
            assertThat(state.isPlaying).isFalse()
            assertThat(state.transportRequested).isFalse()
            assertThat(state.keyboardTarget).isEqualTo(ArmedStep(7, 5))
        }
        assertThat(List(2) { processAction(machineProcessor.toggleTransport()) })
            .containsExactly(PlaybackResult(true), PlaybackResult(false)).inOrder()
        verify(playbackController, times(3)).startPlayback(any())
    }

    @Test
    fun drumPressUsesTheImmediateFocusDecisionAndNeverReplaysAMissedBeat(): Unit = runBlocking {
        val request = AudioFocus.DelayedTouch()
        whenever(audioFocus.requestTouchFocus()).thenReturn(
            AudioFocus.TouchFocus(false, request),
            AudioFocus.TouchFocus(false),
            AudioFocus.TouchFocus(true)
        )
        val press = DrumHitAction(0, testDao.patch.presetKey, DrumHitGesture.PRESS)
        machineProcessor(flowOf(press, press)).toList()
        whenever(audioFocus.audioFocus).thenReturn(flowOf(true))
        machineProcessor(flowOf(PlaybackAction)).toList()
        verify(pureData, never()).drumHit(any(), any(), any())
        machineProcessor(flowOf(press, press.copy(gesture = DrumHitGesture.RELEASE))).toList()
        val order = inOrder(pureData)
        order.verify(pureData).suspendSynth(false)
        order.verify(pureData).drumHit(0, DrumHitGesture.PRESS.command)
        order.verify(pureData).drumHit(0, DrumHitGesture.RELEASE.command)
        verify(playbackController, never()).startPlayback(any())
    }

    @Test
    fun firstBassTouchResumesAudioBeforeSendingItsNotes(): Unit = runBlocking {
        repository.activePatchWithSource().first()
        val positions = listOf(Position(.3f, .5f))
        machineProcessor(flowOf(BassTouchesAction(positions))).toList()
        val order = inOrder(audioFocus, pureData)
        order.verify(audioFocus).requestTouchFocus()
        order.verify(pureData).monitorFocus(true)
        order.verify(pureData).suspendSynth(false)
        order.verify(pureData).bassTouches(positions)
        verify(playbackController, never()).startPlayback(any())
    }

    @Test
    fun delayedBassGrantUsesOnlyStillHeldInputFromTheSameRequest(): Unit = runBlocking {
        repository.activePatchWithSource().first()
        val request = AudioFocus.DelayedTouch()
        whenever(audioFocus.requestTouchFocus()).thenReturn(AudioFocus.TouchFocus(false, request))
        val positions = listOf(Position(.3f, .5f))
        val twoFingers = listOf(Position(.4f, .5f), Position(.6f, .5f))
        val stillHeld = listOf(null, twoFingers[1])
        machineProcessor(
            flowOf(
                BassTouchesAction(positions),
                BassTouchesAction(emptyList()),
                BassTouchesAction(twoFingers),
                BassTouchesAction(stillHeld)
            )
        ).toList()
        verify(pureData, never()).bassTouches(positions)
        verify(pureData, never()).bassTouches(twoFingers)
        verify(pureData, never()).bassTouches(stillHeld)
        whenever(audioFocus.audioFocus).thenReturn(flowOf(true))
        request.granted = true
        machineProcessor(flowOf(PlaybackAction)).toList()
        val order = inOrder(pureData)
        order.verify(pureData).suspendSynth(false)
        order.verify(pureData).bassTouches(stillHeld)

        machineProcessor(flowOf(BassTouchesAction(positions))).toList()
        request.granted = false
        whenever(audioFocus.audioFocus).thenReturn(flowOf(false, true))
        machineProcessor(flowOf(PlaybackAction)).toList()
        verify(pureData, never()).bassTouches(positions)
        verify(pureData, times(1)).bassTouches(stillHeld)
    }

    @Test
    fun liveRecordingSkipsPartialReleasesAndKeepsTheOtherControlSounding(): Unit = runBlocking {
        repository.activePatchWithSource().first()
        val chord = listOf(60, 64)
        val attack = listOf(60, 67)
        val heldPad = listOf(72)
        val sounding = attack + heldPad
        whenever(pureData.recordLiveNotes(7, attack, sounding, false)).doReturn(emptyList())
        machineProcessor(
            flowOf(
                LiveNotesAction(7, chord, attack = true),
                LiveNotesAction(7, listOf(60), recording = true),
                LiveNotesAction(7, attack, recording = true, attack = true, soundingNotes = sounding),
                LiveNotesAction(7, emptyList(), recording = true, soundingNotes = heldPad),
                LiveNotesAction(7, emptyList())
            )
        ).toList()

        val commands = inOrder(pureData)
        commands.verify(pureData).synthNotes(chord, false)
        commands.verify(pureData).synthNotes(listOf(60), false)
        commands.verify(pureData).recordLiveNotes(7, attack, sounding, false)
        commands.verify(pureData).synthNotes(heldPad, false)
        commands.verify(pureData).synthNotes(emptyList(), false)
        verify(pureData, times(1)).recordLiveNotes(eq(7), anyList(), anyList(), any())
    }

    @Test
    fun delayedLiveBassGrantUsesRemainingKeysAndDropsReleasedAttacks(): Unit = runBlocking {
        val request = AudioFocus.DelayedTouch()
        whenever(audioFocus.requestTouchFocus()).thenReturn(AudioFocus.TouchFocus(false, request))
        val chord = LiveNotesAction(6, listOf(48, 52), recording = true, attack = true)
        val releasePad = LiveNotesAction(6, emptyList(), soundingNotes = listOf(52))
        machineProcessor(flowOf(chord, releasePad)).toList()
        verify(pureData, never()).bassNotes(any())
        whenever(audioFocus.audioFocus).thenReturn(flowOf(true))
        request.granted = true
        machineProcessor(flowOf(PlaybackAction)).toList()
        verify(pureData).bassNotes(listOf(52))
        verify(pureData, never()).recordLiveNotes(eq(6), anyList(), anyList(), any())

        clearInvocations(pureData)
        request.granted = false
        machineProcessor(flowOf(chord, LiveNotesAction(6, emptyList()))).toList()
        request.granted = true
        machineProcessor(flowOf(PlaybackAction)).toList()
        verify(pureData, never()).bassNotes(chord.notes)
    }

    @Test
    fun delayedLivePolyGrantKeepsOnlyHeldNotesIndependentlyOfBass(): Unit = runBlocking {
        val request = AudioFocus.DelayedTouch()
        whenever(audioFocus.requestTouchFocus()).thenReturn(AudioFocus.TouchFocus(false, request))
        val poly = LiveNotesAction(7, listOf(60, 64), recording = true, attack = true)
        val bass = LiveNotesAction(6, listOf(48), recording = true, attack = true)
        machineProcessor(
            flowOf(
                poly,
                bass,
                poly.copy(notes = emptyList(), soundingNotes = listOf(64)),
                LiveNotesAction(6, emptyList())
            )
        ).toList()
        verify(pureData, never()).synthNotes(any(), any())
        whenever(audioFocus.audioFocus).thenReturn(flowOf(true))
        request.granted = true
        machineProcessor(flowOf(PlaybackAction)).toList()
        verify(pureData).synthNotes(listOf(64), false)
        verify(pureData, never()).synthNotes(poly.notes, false)
        verify(pureData, never()).bassNotes(bass.notes)
        verify(pureData, never()).recordLiveNotes(eq(7), anyList(), anyList(), any())

        clearInvocations(pureData)
        request.granted = false
        machineProcessor(flowOf(poly, bass, LiveNotesAction(7, emptyList()))).toList()
        request.granted = true
        machineProcessor(flowOf(PlaybackAction)).toList()
        verify(pureData, never()).synthNotes(poly.notes, false)
        verify(pureData).bassNotes(bass.notes)
    }

    @Test
    fun delayedLivePolyNeverReplaysASupersededOrCancelledRequest(): Unit = runBlocking {
        val first = AudioFocus.DelayedTouch()
        val second = AudioFocus.DelayedTouch()
        whenever(audioFocus.requestTouchFocus()).thenReturn(
            AudioFocus.TouchFocus(false, first),
            AudioFocus.TouchFocus(false, second)
        )
        val poly = LiveNotesAction(7, listOf(64))
        val bass = LiveNotesAction(6, listOf(48))
        machineProcessor(flowOf(poly, bass)).toList()
        whenever(audioFocus.audioFocus).thenReturn(flowOf(true))
        second.granted = true
        machineProcessor(flowOf(PlaybackAction)).toList()
        verify(pureData, never()).synthNotes(any(), any())
        verify(pureData).bassNotes(bass.notes)

        clearInvocations(pureData)
        second.granted = false
        machineProcessor(flowOf(poly, bass)).toList()
        machineProcessor(flowOf(PanicAction)).toList()
        second.granted = true
        machineProcessor(flowOf(PlaybackAction)).toList()
        verify(pureData, never()).synthNotes(any(), any())
        verify(pureData, never()).bassNotes(any())
    }

    @Test
    fun keyboardFocusDoesNotStartTransport() = runBlocking {
        whenever(audioFocus.audioFocus).doReturn(flowOf(true))
        assertThat(processAction(PlaybackAction)).isEqualTo(PlaybackResult(false))
        verify(playbackController, times(0)).startPlayback(any())
        verify(pureData).suspendSynth(false)
    }

    @Test
    fun heldChordAndOctaveShiftPreserveAbsoluteNotes() = runBlocking {
        processAction(LoadAction)
        processAction(SynthKeyboardAction(hold = true, octave = 0))
        processActions(SynthNotesAction(listOf(48, 52, 55), held = true), resultSize = 2)
        val result = processAction(SynthKeyboardAction(hold = true, octave = 2)) as PerformanceResult
        assertThat(result.performance.synth.notes).containsExactly(48, 52, 55).inOrder()
        assertThat(result.performance.synth.octave).isEqualTo(2)
        verify(pureData, times(1)).synthNotes(listOf(48, 52, 55), true)
    }

    @Test
    fun recordingIsOffByDefaultAndKeyboardDoesNotOverwriteSteps() = runBlocking {
        processAction(LoadAction)
        val before = repository.unsavedPatch()
        processAction(SynthNotesAction(listOf(60), held = false))
        val after = repository.unsavedPatch()
        assertThat(after.sequence).isEqualTo(before.sequence)
        assertThat(after.performance.expression).isEqualTo(before.performance.expression)
        verify(pureData, times(0)).recordLiveNotes(7, listOf(60), listOf(60), false)
        verify(pureData).synthNotes(listOf(60), false)
    }

    @Test
    fun keyboardEditsTheSelectedStepDuringPlaybackAndKeepsItAfterErase() = runBlocking<Unit> {
        processAction(LoadAction)
        processAction(machineProcessor.toggleTransport())
        val target = ArmedStep(7, 5)
        val state = MachineStateReducer(ViewState(), processAction(ArmStepAction(7, 5)))
        suspend fun enter(vararg notes: Int) =
            machineProcessor(flowOf(KeyboardStepAction(target, notes.toList()))).toList()

        val index = Patch.sequenceIndex(7, 5)
        val mask = Patch.sequenceMask(7)
        val siblings = repository.unsavedPatch().sequence[index] and mask.inv()
        enter(60, 64, 60)
        val chord = repository.unsavedPatch()
        assertThat(chord.sequence[index]).isEqualTo(siblings or mask)
        assertThat(chord.performance.expression.synthNotes(5)).containsExactly(60, 64).inOrder()
        assertThat(enter(60, 64)).isEmpty()
        processAction(StepVelocityAction(7, 5, 0))
        assertThat(enter(67).single()).isInstanceOf(PerformanceResult::class.java)
        assertThat(repository.unsavedPatch().performance.expression.velocity(7, 5)).isEqualTo(0)
        enter()
        val erased = repository.unsavedPatch()
        assertThat(erased.sequence[index]).isEqualTo(siblings)
        assertThat(erased.performance.expression.synthNotes(5)).isEmpty()
        assertThat(enter()).isEmpty()
        enter(72)
        assertThat(repository.unsavedPatch().performance.expression.synthNotes(5)).containsExactly(72)
        assertThat(MachineStateReducer(state, processAction(DisarmStepAction)).armedTarget).isNull()
        assertThat(enter(80)).isEmpty()
        verify(pureData, never()).recordLiveNotes(eq(7), anyList(), anyList(), any())
    }

    @Test
    fun chordTapsUseTheLatestDraftAndRespectPolyAndBassAllocation() = runBlocking<Unit> {
        processAction(LoadAction)
        whenever(settingsRepository.settings).thenReturn(flowOf(Settings(fourNoteSynth = true)))
        processAction(SettingsAction)
        val poly = ArmedStep(7, 3)
        val bass = ArmedStep(6, 3)
        fun tap(note: Int) = KeyboardStepAction(poly, listOf(note), chord = true)
        machineProcessor(
            flowOf(
                ArmStepAction(7, 3),
                KeyboardStepAction(poly, listOf(60, 64, 67, 69)),
                tap(72), tap(64), tap(72),
                ArmStepAction(6, 3),
                tap(60),
                BassParameterAction(48, 1f),
                BassParameterAction(49, .375f),
                KeyboardStepAction(bass, listOf(36, 40, 43))
            )
        ).toList()
        val expression = repository.unsavedPatch().performance.expression
        assertThat(expression.synthNotes(3)).containsExactly(60, 67, 69, 72).inOrder()
        assertThat(expression.bassNotes(3)).containsExactly(40, 43).inOrder()
        processAction(BassParameterAction(48, 0f))
        machineProcessor(flowOf(KeyboardStepAction(bass, listOf(40, 45)))).toList()
        assertThat(repository.unsavedPatch().performance.expression.bassNotes(3)).containsExactly(45)
        machineProcessor(flowOf(KeyboardStepAction(bass, listOf(45), chord = true))).toList()
        assertThat(repository.unsavedPatch().performance.expression.bassNotes(3)).isEmpty()
    }

    @Test
    fun keyboardTargetSurvivesPaintingAndReturnsAfterStopUntilReload() = runBlocking {
        var state = MachineStateReducer(ViewState(), processAction(LoadAction))
        for (channel in 6..7) {
            state = MachineStateReducer(state, processAction(ArmStepAction(channel, 5)))
            val index = Patch.sequenceIndex(channel, 6)
            val mask = Patch.sequenceMask(channel)
            val sequence = state.sequence.set(index, state.sequence[index] or mask)
            val paint = ChangeSequenceAction.Paint(state.sequenceId, sequence, index to mask)
            val results = machineProcessor(flowOf(paint)).toList()
            assertThat(results).hasSize(2)
            state = results.fold(state, MachineStateReducer)
            assertThat(state.sequence[index] and mask).isEqualTo(mask)
            assertThat(state.keyboardTarget).isEqualTo(ArmedStep(channel, 5))
            state = MachineStateReducer(state, processAction(ArmStepAction(0, 3)))
            assertThat(state.keyboardTarget).isEqualTo(ArmedStep(channel, 5))
            state = MachineStateReducer(state, processAction(machineProcessor.toggleTransport()))
            assertThat(state.keyboardTarget).isNull()
            state = MachineStateReducer(state, processAction(machineProcessor.toggleTransport()))
            assertThat(state.keyboardTarget).isEqualTo(ArmedStep(channel, 5))
        }
        state = MachineStateReducer(state, processAction(LoadAction))
        assertThat(state.keyboardTarget).isNull()
    }

    @Test
    fun playbackWithRecordOffDoesNotWriteArmedStepsFromKeysOrFretboard() = runBlocking<Unit> {
        processAction(LoadAction)
        for (channel in 6..7) {
            repository.updatePatch { patch ->
                val index = Patch.sequenceIndex(channel, 5)
                patch.copy(
                    sequence = patch.sequence.set(index, patch.sequence[index] or Patch.sequenceMask(channel)),
                    performance = patch.performance.copy(
                        expression = patch.performance.expression.withPitchedNotes(channel, 5, listOf(48, 52))
                    )
                )
            }
            processAction(ArmStepAction(channel, 5))
            processAction(machineProcessor.toggleTransport())
            val before = repository.unsavedPatch()
            if (channel == 6) {
                machineProcessor(flowOf(LiveNotesAction(6, listOf(60), attack = true))).toList()
                processAction(SelectChannelAction(6))
                processAction(SelectSettingAction(0))
                processAction(BassTouchesAction(listOf(Position(.6f, .7f))))
            } else {
                // Holding another step during playback must not enable keyboard writes either.
                processAction(ArmStepAction(7, 5))
                processAction(SynthNotesAction(listOf(60), held = false))
            }
            val after = repository.unsavedPatch()
            assertThat(after.performance.expression).isEqualTo(before.performance.expression)
            assertThat(after.sequence).isEqualTo(before.sequence)
            processAction(machineProcessor.toggleTransport())
        }
        verify(pureData, never()).recordLiveNotes(eq(6), anyList(), anyList(), any())
        verify(pureData, never()).recordLiveNotes(eq(7), anyList(), anyList(), any())
    }

    @Test
    fun playbackRecordingUsesNativeStepInsteadOfPreviouslyArmedStep() = runBlocking {
        processAction(LoadAction)
        for (channel in 6..7) {
            repository.updatePatch { patch ->
                val index = Patch.sequenceIndex(channel, 5)
                patch.copy(sequence = patch.sequence.set(index, patch.sequence[index] or Patch.sequenceMask(channel)))
            }
            processAction(ArmStepAction(channel, 5))
            processAction(machineProcessor.toggleTransport())
            val before = repository.unsavedPatch().performance.expression.pitchedNotes(channel, 5)
            if (channel == 6) {
                whenever(pureData.recordLiveNotes(6, listOf(60), listOf(60), false)).doReturn(listOf(9, 60))
                processActions(LiveNotesAction(6, listOf(60), recording = true, attack = true), resultSize = 2)
                verify(pureData).recordLiveNotes(6, listOf(60), listOf(60), false)
            } else {
                whenever(pureData.recordLiveNotes(7, listOf(60), listOf(60), false)).doReturn(listOf(9, 60))
                processActions(LiveNotesAction(7, listOf(60), recording = true, attack = true), resultSize = 2)
                verify(pureData).recordLiveNotes(7, listOf(60), listOf(60), false)
            }
            val expression = repository.unsavedPatch().performance.expression
            assertThat(expression.pitchedNotes(channel, 5)).isEqualTo(before)
            assertThat(expression.pitchedNotes(channel, 9)).containsExactly(60)
            processAction(machineProcessor.toggleTransport())
        }
    }

    @Test
    fun longHeldRetroStepReceivesChordsAfterPaintingElsewhere() = runBlocking<Unit> {
        processAction(LoadAction)
        repository.updatePatch {
            val index = Patch.sequenceIndex(7, 5)
            it.copy(sequence = it.sequence.set(index, it.sequence[index] or Patch.sequenceMask(7)))
        }
        processAction(ArmStepAction(7, 5))
        val index = Patch.sequenceIndex(7, 2)
        val mask = Patch.sequenceMask(7)
        val sequence = repository.unsavedPatch().sequence
        processActions(ChangeSequenceAction.Paint(0, sequence.set(index, sequence[index] or mask), index to mask))

        val before = repository.unsavedPatch()
        processAction(SynthNotesAction(listOf(48, 52, 55), held = false))
        val after = repository.unsavedPatch()
        assertThat(after.sequence).isEqualTo(before.sequence)
        assertThat(after.performance.expression.velocities).isEqualTo(before.performance.expression.velocities)
        assertThat(after.performance.expression.synthNotes(5)).containsExactly(48, 52, 55)
        assertThat(after.performance.expression.synthNotes(2)).isEqualTo(before.performance.expression.synthNotes(2))
        verify(pureData, times(0)).recordLiveNotes(eq(7), anyList(), anyList(), any())
    }

    @Test
    fun anotherLongHoldReplacesRetroTargetAndPresetLoadClearsIt() = runBlocking {
        processAction(LoadAction)
        repository.updatePatch {
            val index = Patch.sequenceIndex(7, 5)
            it.copy(sequence = it.sequence.set(index, it.sequence[index] or Patch.sequenceMask(7)))
        }
        processAction(ArmStepAction(7, 5))
        processAction(ArmStepAction(6, 3))
        val before = repository.unsavedPatch().performance.expression
        processAction(SynthNotesAction(listOf(60), held = false))
        assertThat(repository.unsavedPatch().performance.expression).isEqualTo(before)
        processAction(ArmStepAction(7, 5))
        processAction(LoadAction)
        val reloaded = repository.unsavedPatch().performance.expression
        processAction(SynthNotesAction(listOf(64), held = false))
        assertThat(repository.unsavedPatch().performance.expression).isEqualTo(reloaded)
    }

    @Test
    fun lifecycleBassPadReleaseSendsNoteOff() = runBlocking {
        assertThat(processAction(ReleaseBassPadAction)).isEqualTo(ChangePositionResult)
        verify(pureData).releaseBassPad()
    }

    @Test
    fun recordingEnablesEngineStepAndPersistsChordThenOverdubAddsNotes() = runBlocking<Unit> {
        processAction(LoadAction)
        repository.updatePatch { it.copy(sequence = Patch.EMPTY_SEQUENCE) }
        whenever(pureData.recordLiveNotes(7, listOf(48, 52), listOf(48, 52), false)).doReturn(listOf(5, 48, 52))
        processActions(LiveNotesAction(7, listOf(48, 52), recording = true, attack = true), resultSize = 2)
        val recorded = repository.unsavedPatch()
        assertThat(recorded.sequence[Patch.sequenceIndex(7, 5)] and Patch.sequenceMask(7)).isNotEqualTo(0)
        assertThat(recorded.sequence[Patch.sequenceIndex(7, 0)] and Patch.sequenceMask(7)).isEqualTo(0)
        assertThat(recorded.performance.expression.synthNotes(5)).containsExactly(48, 52)

        whenever(pureData.recordLiveNotes(7, listOf(55), listOf(55), true)).doReturn(listOf(5, 48, 52, 55))
        processActions(
            LiveNotesAction(7, emptyList()),
            LiveNotesAction(7, listOf(55), recording = true, overdub = true, attack = true),
            resultSize = 2
        )
        assertThat(repository.unsavedPatch().performance.expression.synthNotes(5)).containsExactly(48, 52, 55)
    }

    @Test
    fun polyRecordingUsesLastEightDistinctKeysAndKeepsNativeOverdubResult() = runBlocking<Unit> {
        processAction(LoadAction)
        repository.updatePatch { it.copy(sequence = Patch.EMPTY_SEQUENCE) }
        val keys = (48..56).toList()
        val sounding = (49..56).toList()
        whenever(pureData.recordLiveNotes(7, sounding, sounding, false)).doReturn(listOf(4) + sounding)
        processActions(
            LiveNotesAction(7, keys, recording = true, attack = true, soundingNotes = sounding),
            resultSize = 2
        )
        verify(pureData, never()).synthNotes(sounding, false)
        verify(pureData).recordLiveNotes(7, sounding, sounding, false)
        assertThat(repository.unsavedPatch().performance.expression.synthNotes(4)).isEqualTo(sounding)

        val merged = listOf(45) + sounding.take(7)
        whenever(pureData.recordLiveNotes(7, sounding, sounding, true)).doReturn(listOf(5) + merged)
        processActions(
            LiveNotesAction(7, emptyList()),
            LiveNotesAction(7, keys + 50, recording = true, overdub = true, attack = true, soundingNotes = sounding),
            resultSize = 2
        )
        verify(pureData).recordLiveNotes(7, sounding, sounding, true)
        assertThat(repository.unsavedPatch().performance.expression.synthNotes(5)).isEqualTo(merged)
    }

    @Test
    fun liveCaptureAuditionsBothControlsAndPersistsOnlyTheOwnedSurvivingNotes() = runBlocking<Unit> {
        processAction(LoadAction)
        repository.updatePatch { it.copy(sequence = Patch.EMPTY_SEQUENCE) }
        val keys = listOf(48, 52, 55)
        val sounding = listOf(60) + keys
        for (channel in 6..7) {
            whenever(pureData.recordLiveNotes(channel, keys, sounding, false)).doReturn(listOf(0, 52, 55))
            processActions(
                LiveNotesAction(channel, keys, recording = true, attack = true, soundingNotes = sounding),
                resultSize = 2
            )
            verify(pureData).recordLiveNotes(channel, keys, sounding, false)
            assertThat(
                repository.unsavedPatch().performance.expression.pitchedNotes(channel, 0)
            ).containsExactly(52, 55)
        }
        verify(pureData, never()).bassNotes(sounding)
        verify(pureData, never()).synthNotes(sounding, false)
    }

    @Test
    fun bassRecordingUsesNativeStepAndOverdubPreservesTheChord() = runBlocking<Unit> {
        processAction(LoadAction)
        repository.updatePatch { it.copy(sequence = Patch.EMPTY_SEQUENCE) }
        whenever(pureData.recordLiveNotes(6, listOf(48, 52), listOf(48, 52), false)).doReturn(listOf(5, 48, 52))
        processActions(LiveNotesAction(6, listOf(48, 52), recording = true, attack = true), resultSize = 2)
        val recorded = repository.unsavedPatch()
        assertThat(recorded.sequence[Patch.sequenceIndex(6, 5)] and Patch.sequenceMask(6)).isNotEqualTo(0)
        assertThat(recorded.performance.expression.bassNotes(5)).containsExactly(48, 52)

        whenever(pureData.recordLiveNotes(6, listOf(55), listOf(55), true)).doReturn(listOf(5, 48, 52, 55))
        processActions(
            LiveNotesAction(6, emptyList()),
            LiveNotesAction(6, listOf(55), recording = true, overdub = true, attack = true),
            resultSize = 2
        )
        assertThat(repository.unsavedPatch().performance.expression.bassNotes(5)).containsExactly(48, 52, 55)
    }

    @Test
    fun bassFretboardWritesArmedStepAndReleasesDoNotRewriteIt() = runBlocking<Unit> {
        processAction(LoadAction)
        repository.updatePatch {
            it.copy(sequence = Patch.EMPTY_SEQUENCE.set(Patch.sequenceIndex(6, 3), Patch.sequenceMask(6)))
        }
        processAction(ArmStepAction(6, 3))

        val positions = listOf(Position(24f / 48, .5f), Position(28f / 48, .5f))
        val results = machineProcessor(flowOf(BassTouchesAction(positions))).toList()
        assertThat(results.filterIsInstance<ChangeSequenceResult>()).isEmpty()
        assertThat(results.filterIsInstance<PerformanceResult>()).isNotEmpty()
        assertThat(repository.unsavedPatch().performance.expression.bassNotes(3)).containsExactly(48, 52)
        verify(pureData, times(0)).recordLiveNotes(eq(6), anyList(), anyList(), any())
        machineProcessor(flowOf(BassTouchesAction(listOf(positions[0])))).toList()
        assertThat(repository.unsavedPatch().performance.expression.bassNotes(3)).containsExactly(48, 52)
    }

    @Test
    fun bassRecordingWithStoppedEngineLeavesTheSequenceUntouched() = runBlocking {
        processAction(LoadAction)

        val before = repository.unsavedPatch()
        whenever(pureData.recordLiveNotes(6, listOf(60), listOf(60), false)).doReturn(emptyList())
        machineProcessor(flowOf(LiveNotesAction(6, listOf(60), recording = true, attack = true))).toList()
        assertThat(repository.unsavedPatch().sequence).isEqualTo(before.sequence)
        assertThat(repository.unsavedPatch().performance.expression).isEqualTo(before.performance.expression)
    }

    @Test
    fun recordingWithStoppedEngineDoesNotCreateSteps() = runBlocking {
        processAction(LoadAction)

        val before = repository.unsavedPatch()
        whenever(pureData.recordLiveNotes(7, listOf(60), listOf(60), false)).doReturn(emptyList())
        machineProcessor(flowOf(LiveNotesAction(7, listOf(60), recording = true, attack = true))).toList()
        val after = repository.unsavedPatch()
        assertThat(after.sequence).isEqualTo(before.sequence)
        assertThat(after.performance.expression).isEqualTo(before.performance.expression)
        verify(pureData).recordLiveNotes(7, listOf(60), listOf(60), false)
        verify(pureData, never()).synthNotes(listOf(60), false)
    }

    @Test
    fun themeChangesUseTheSettingsPathAndKeepTheDraft(): Unit = runBlocking {
        val before = repository.activePatchWithSource().first().first
        assertThat(ViewState().settings.theme).isEqualTo(ThemeChoice.AFTERGLOW)
        for (theme in listOf(ThemeChoice.HILLTOP, ThemeChoice.SHORE, ThemeChoice.STARLIGHT)) {
            processAction(ChangeThemeAction(theme))
            verify(settingsRepository).updateTheme(theme)
        }
        assertThat(repository.unsavedPatch()).isEqualTo(before)
    }

    @Test
    fun settings() = runBlocking {
        val setting = BooleanSetting.IGNORE_AUDIO_FOCUS
        val actual = processActions(ChangeSettingsAction(setting, true), ChangeSettingsAction(setting, false))
        val expected = listOf(ChangeSettingsResult, ChangeSettingsResult)
        assertThat(actual).isEqualTo(expected)

        verify(settingsRepository, times(1)).updateSetting(setting, true)
        verify(settingsRepository, times(1)).updateSetting(setting, false)
    }

    @Test
    fun configDismiss() = runBlocking {
        processAction(LoadAction)
        verify(playbackController, times(1)).updateInfo(testDao.patch.title, testDao.patch.tempo)

        val actual = processActions(ConfigAction, DismissAction, ConfigAction)
        val expected = listOf(ConfigResult(testUid), DismissResult, ConfigResult(testUid))
        assertThat(actual).isEqualTo(expected)
        verify(playbackController, times(2)).updateInfo(testDao.patch.title, testDao.patch.tempo)
    }

    @Test
    fun startExport() = runBlocking {
        processAction(LoadAction)

        val actual = processAction(ExportAction)
        val expected = ExportResult

        verify(audioFocus, times(1)).abandonAudioFocus()
        assertThat(actual).isEqualTo(expected)
    }

    @Test
    fun exportFile() = runBlocking {
        val mockFile = mock(File::class.java)
        val title = "untitled"
        val tempo = Tempo(120)
        val steps = Steps(16)

        // Mockito sees the unboxed integers for Kotlin value classes.
        whenever(
            waveExporter.saveWaveFile(
                eq(title),
                Tempo(eq(tempo.value)),
                Steps(eq(steps.value)),
                eq(ExportQuality.NORMAL),
                eq(0),
                eq(false),
                anyOrNull(),
                any()
            )
        )
            .doReturn(RenderedWave(mockFile))

        processAction(LoadAction)

        val actual = processActions(ExportFileAction(title, tempo, steps), resultSize = 2)
        val expected = listOf(ExportStartedResult, ExportFileResult(RenderedWave(mockFile)))

        verify(waveExporter, times(1))
            .saveWaveFile(
                eq(title),
                Tempo(eq(tempo.value)),
                Steps(eq(steps.value)),
                eq(ExportQuality.NORMAL),
                eq(0),
                eq(false),
                anyOrNull(),
                any()
            )
        assertThat(actual).isEqualTo(expected)
    }

    @Test
    fun maxExportRetainsQualityRepetitionsTailsAndCompletionForDelivery() = runBlocking {
        val file = mock(File::class.java)
        val quality = atrapos.dmach.playback.ExportQuality.MAX
        val tempo = Tempo(120)
        val steps = Steps(16)
        whenever(
            waveExporter.saveWaveFile(
                eq("max"),
                Tempo(eq(tempo.value)),
                Steps(eq(steps.value)),
                eq(quality),
                eq(8),
                eq(true),
                anyOrNull(),
                any()
            )
        )
            .doReturn(RenderedWave(file, tailLimitReached = true))
        processAction(LoadAction)
        val results = processActions(
            ExportFileAction("max", tempo, steps, quality, repetitions = 8, tails = true),
            resultSize = 2
        )
        val started = MachineStateReducer(ViewState(), results.first())
        assertThat(started.startExport).isTrue()
        val completed = MachineStateReducer(started, results.last())
        assertThat(completed.startExport).isFalse()
        assertThat(completed.waveQuality).isEqualTo(quality)
        assertThat(completed.waveRepetitions).isEqualTo(8)
        assertThat(completed.waveTails).isTrue()
        assertThat(completed.renderedWave).isEqualTo(RenderedWave(file, tailLimitReached = true))
        assertThat(completed.exportGeneration).isEqualTo(1)
        val failed = MachineStateReducer(completed, ExportFileResult(null, quality))
        assertThat(failed.exportGeneration).isEqualTo(2)
        assertThat(failed.exportFailed).isTrue()
        assertThat(failed.renderedWave).isNull()
    }

    @Test
    fun exportCanRetryAfterStreamPreparationFailure() = runBlocking {
        val file = mock(File::class.java)
        val action = ExportFileAction("retry", Tempo(120), Steps(16))
        whenever(playbackController.stopAudioForExport())
            .thenThrow(IllegalStateException("Stream stop failed"))
            .thenReturn(Unit)
        whenever(
            waveExporter.saveWaveFile(any(), any(), any(), any(), any(), any(), anyOrNull(), any())
        ).thenAnswer { invocation ->
            runBlocking { invocation.getArgument<suspend () -> Unit>(7).invoke() }
            RenderedWave(file)
        }

        val results = processActions(action, action, resultSize = 4)

        verify(waveExporter, times(2)).saveWaveFile(any(), any(), any(), any(), any(), any(), anyOrNull(), any())
        assertThat(results).containsExactly(
            ExportStartedResult,
            ExportFileResult(null),
            ExportStartedResult,
            ExportFileResult(RenderedWave(file))
        ).inOrder()
    }

    @Test
    fun saveSurvivesDialogReplacementWithOneWriterAndOneResult(): Unit = runBlocking {
        repository.activePatchWithSource().first()
        val resolver = mock(ContentResolver::class.java)
        val uri = mock(Uri::class.java)
        val bytes = java.io.ByteArrayOutputStream()
        whenever(resolver.openOutputStream(uri, "wt")).thenReturn(bytes)
        val file = File.createTempFile("session", ".zip")
        try {
            file.writeText("one complete archive")
            val session = kotlinx.coroutines.coroutineScope {
                val session = ExportSession(repository, machineProcessor, this)
                session.capture(ViewState())
                val expected = checkNotNull(session.request)
                whenever(waveExporter.isCurrent(expected)).thenReturn(true)
                val wave = RenderedWave(file, source = expected)
                session.saveTo(resolver, uri, wave, file)
                assertThat(session.save).isEqualTo(ExportSession.Save.COPYING)
                session.saveTo(resolver, uri, wave, file)
                session
            }
            assertThat(session.save).isEqualTo(ExportSession.Save.SAVED)
            assertThat(bytes.toString()).isEqualTo("one complete archive")
            verify(resolver).openOutputStream(uri, "wt")
            session.acknowledgeSave()
            assertThat(session.save).isEqualTo(ExportSession.Save.IDLE)
        } finally {
            file.delete()
        }
    }

    @Test
    fun manualRenderCancellationResumesAudioAndReportsCancellation() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        whenever(
            waveExporter.saveWaveFile(any(), any(), any(), any(), any(), any(), anyOrNull(), any())
        ).doSuspendableAnswer {
            entered.complete(Unit)
            kotlinx.coroutines.awaitCancellation()
        }
        withTimeout(5000) {
            val result = async {
                machineProcessor(flowOf(ExportFileAction("test", Tempo(120), Steps(16)))).toList()
            }
            entered.await()
            machineProcessor.cancelRender()
            assertThat(
                result.await()
            ).containsExactly(ExportStartedResult, ExportFileResult(null, cancelled = true)).inOrder()
            verify(playbackController).resumeAudio()
        }
    }

    @Test
    fun exportCanRetryAfterRendererException() = runBlocking {
        val file = mock(File::class.java)
        val quality = atrapos.dmach.playback.ExportQuality.MAX
        val action = ExportFileAction("retry", Tempo(120), Steps(16), quality)
        whenever(
            waveExporter.saveWaveFile(
                eq(action.title),
                Tempo(eq(action.tempo.value)),
                Steps(eq(action.steps.value)),
                eq(quality),
                eq(0),
                eq(false),
                anyOrNull(),
                any()
            )
        )
            .thenThrow(IllegalStateException("Render failed"))
            .thenReturn(RenderedWave(file))

        val results = processActions(action, action, resultSize = 4)

        assertThat(results).containsExactly(
            ExportStartedResult,
            ExportFileResult(null, quality),
            ExportStartedResult,
            ExportFileResult(RenderedWave(file), quality)
        ).inOrder()
    }

    @Test
    fun dragWhileRecordingPreservesSiblingHitsAndMute(): Unit = runBlocking {
        processAction(LoadAction)
        processAction(machineProcessor.toggleTransport())
        // The Android compile classpath omits host JVM management interfaces.
        val bean = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)
        val counter = Class.forName("com.sun.management.ThreadMXBean").getMethod("getCurrentThreadAllocatedBytes")
        fun callerBytes() = counter.invoke(bean) as Long
        for (reverse in listOf(false, true)) {
            repository.updatePatch { it.copy(sequence = Patch.EMPTY_SEQUENCE, mutedChannels = persistentSetOf()) }
            val hit = if (reverse) 3 else 12
            whenever(pureData.recordLiveNotes(7, listOf(60), listOf(60), false)).doReturn(listOf(hit, 60))
            clearInvocations(pureData)
            val bytes = callerBytes()
            val start = System.nanoTime()
            val paints = buildList<Action> {
                for (i in 0 until 16) {
                    if (i == 4) add(LiveNotesAction(7, listOf(60), recording = true, attack = true))
                    if (i == 8) {
                        val time = if (reverse) 3000L else 1000L
                        add(ChannelTapAction(6, time))
                        add(ChannelTapAction(6, time + 100))
                    }
                    val index = Patch.sequenceIndex(6, if (reverse) 15 - i else i)
                    add(ChangeSequenceAction.Paint(i, Patch.EMPTY_SEQUENCE.set(index, 1), index to 1))
                }
            }
            machineProcessor(paints.asFlow()).toList()
            val elapsed = System.nanoTime() - start
            val allocated = callerBytes() - bytes
            println("SEQ-48 reverse=$reverse elapsedNs=$elapsed callerBytes=$allocated")
            val patch = repository.unsavedPatch()
            val recorded = Patch.EMPTY_SEQUENCE.set(Patch.sequenceIndex(7, hit), 2)
            val expected = (0 until 16).fold(recorded) { sequence, step ->
                val index = Patch.sequenceIndex(6, step)
                sequence.set(index, sequence[index] or 1)
            }
            assertThat(patch.sequence).isEqualTo(expected)
            assertThat(patch.mutedSequence()).isEqualTo(recorded)
            val commands = inOrder(pureData)
            commands.verify(pureData).recordLiveNotes(7, listOf(60), listOf(60), false)
            commands.verify(pureData).changeSingleStep(any(), eq(patch), eq(6), eq(if (reverse) 0 else 15))
        }
    }

    @Test
    fun changeSequence() = runBlocking {
        processAction(LoadAction)
        val sequence = testDao.patch.sequence.set(0, testDao.patch.sequence[0] xor 1)

        val actual = processAction(ChangeSequenceAction.Paint(0, sequence, 0 to 1))
        val expected = ChangeSequenceResult(0, sequence)
        assertThat(actual).isEqualTo(expected)

        verify(pureData).changeSingleStep(any(), eq(repository.unsavedPatch()), eq(0), eq(0))
        assertThat(repository.unsavedPatch()).isEqualTo(testDao.patch.copy(sequence = sequence))
    }

    @Test
    fun doubleTapsMuteMultipleChannelsAndSingleTapsRestoreThem() = runBlocking {
        processAction(LoadAction)
        val expected = mutableSetOf<Int>()
        for ((index, channel) in listOf(0, 4, 3, 1, 2, 3, 4).withIndex()) {
            val time = 1000L * (index + 1)
            if (expected.add(channel)) {
                processAction(ChannelTapAction(channel, time))
            } else {
                expected.remove(channel)
            }
            val result = processAction(ChannelTapAction(channel, time + 100)) as ChannelTapResult
            assertThat(result.mutedChannels).isEqualTo(expected)
        }
    }

    @Test
    fun channelTapsKeepMultipleMutesAndRestoreOnlyTheTappedChannel() = runBlocking {
        processAction(LoadAction)
        val original = repository.unsavedPatch().copy(
            sequence = List(Patch.GROUPS * Patch.STEPS) { 7 }.toPersistentList(),
            mutedChannels = persistentSetOf(1, 4)
        )
        repository.acceptPatch(original)
        var state = ViewState(showFocus = true, isPlaying = true)

        state = MachineStateReducer(state, processAction(ChannelTapAction(6, 1000)))
        assertThat(state.selectedChannel).isEqualTo(6)
        assertThat(state.mutedChannels).containsExactly(1, 4)
        state = MachineStateReducer(state, processAction(ChannelTapAction(6, 1400)))
        assertThat(state.mutedChannels).containsExactly(1, 4, 6)
        val muted = repository.unsavedPatch()
        assertThat(muted.sequence).isEqualTo(original.sequence)
        assertThat(muted.channels).isEqualTo(original.channels)
        verify(pureData).changeMutedLane(muted, 6)
        for (channel in 0 until Patch.CHANNELS) {
            for (step in 0 until Patch.STEPS) {
                val slot = Patch.sequenceIndex(channel, step)
                val expected = if (channel == 6) 0 else original.mutedSequence()[slot] and Patch.sequenceMask(channel)
                assertThat(muted.mutedSequence()[slot] and Patch.sequenceMask(channel)).isEqualTo(expected)
            }
        }

        state = MachineStateReducer(state, processAction(ChannelTapAction(1, 1500)))
        assertThat(state.selectedChannel).isEqualTo(1)
        assertThat(state.mutedChannels).containsExactly(4, 6)
        state = MachineStateReducer(state, processAction(ChannelTapAction(6, 1600)))
        assertThat(state.mutedChannels).containsExactly(4)
        assertThat(state.showFocus).isTrue()
        assertThat(state.isPlaying).isTrue()
        assertThat(repository.unsavedPatch()).isEqualTo(
            original.copy(selectedChannel = 6, mutedChannels = persistentSetOf(4))
        )
        verify(playbackController, times(0)).startPlayback(any())
        verify(playbackController, times(0)).stopPlayback()
    }

    @Test
    fun selectChannel() = runBlocking {
        processAction(LoadAction)
        val selectedChannel = 2

        val actual = processAction(SelectChannelAction(selectedChannel))
        val expected = SelectChannelResult(
            selectedChannel = selectedChannel,
            selectedSetting = 0,
            settingsSize = 5,
            hText = "Pitch",
            vText = "Gain",
            pan = Pan(0.5f),
            position = Position(.55f, .3f)
        )
        assertThat(actual).isEqualTo(expected)

        val expectedPatch = testDao.patch.copy(selectedChannel = selectedChannel)
        assertThat(repository.unsavedPatch()).isEqualTo(expectedPatch)
    }

    @Test
    fun focusKeepsSelectionAndRestoresEditedControls() = runBlocking {
        processAction(LoadAction)
        val selected = processAction(SelectChannelAction(6))
        var state = MachineStateReducer(ViewState(), selected)
        assertThat(state.showFocus).isFalse()

        state = MachineStateReducer(state, processAction(FocusAction(true)))
        assertThat(state.showFocus).isTrue()
        assertThat(state.selectedChannel).isEqualTo(6)

        val position = testDao.patch.channels[6].setting.position.copy(y = .75f)
        val pan = Pan(.2f)
        processAction(BassGainAction(position.y))
        processAction(ChangePanAction(pan))
        val editedPatch = repository.unsavedPatch()

        state = MachineStateReducer(state, processAction(FocusAction(false)))
        assertThat(state.showFocus).isFalse()
        assertThat(state.selectedChannel).isEqualTo(6)
        state = MachineStateReducer(state, processAction(SelectChannelAction(6)))
        assertThat(state.selectedChannel).isEqualTo(6)
        assertThat(state.showFocus).isFalse()

        state = MachineStateReducer(state, processAction(FocusAction(true)))
        assertThat(state.showFocus).isTrue()
        assertThat(state.selectedSetting).isEqualTo(0)
        assertThat(state.position).isEqualTo(position)
        assertThat(state.pan).isEqualTo(pan)
        assertThat(repository.unsavedPatch()).isEqualTo(editedPatch)

        state = MachineStateReducer(state, processAction(SelectChannelAction(3)))
        assertThat(state.showFocus).isTrue()
        assertThat(state.selectedChannel).isEqualTo(3)
    }

    @Test
    fun focusWithoutSelectionStartsWithBassDrum() = runBlocking {
        processAction(LoadAction)
        repository.acceptPatch(repository.unsavedPatch().copy(selectedChannel = -1))
        val result = processAction(FocusAction(true)) as FocusResult
        val state = MachineStateReducer(ViewState(), result)
        assertThat(state.showFocus).isTrue()
        assertThat(state.selectedChannel).isEqualTo(0)
        assertThat(state.settingsSize).isGreaterThan(0)
        assertThat(repository.unsavedPatch().selectedChannel).isEqualTo(0)
    }

    @Test
    fun selectSetting() = runBlocking {
        processAction(LoadAction)
        val selectedSetting = 1

        val actual = processAction(SelectSettingAction(selectedSetting))
        val expected = SelectSettingResult(
            selectedSetting = selectedSetting,
            hText = "Low-pass",
            vText = "Texture",
            position = Position(.6f, .8f)
        )
        assertThat(actual).isEqualTo(expected)

        val expectedPatch = testDao.patch.withSelectedSetting(selectedSetting)
        assertThat(repository.unsavedPatch()).isEqualTo(expectedPatch)
    }

    @Test
    fun voiceMenuKeepsOtherSoundsAndPatternStateIntact() = runBlocking {
        processAction(LoadAction)
        for (voice in 0..7) {
            processAction(SelectChannelAction(voice))
            val old = repository.unsavedPatch()
            for (randomize in listOf(true, false)) {
                machineProcessor(flowOf(VoiceSoundAction(voice, randomize))).toList()
                val changed = repository.unsavedPatch()
                val restored = changed.copy(
                    channels = changed.channels.set(voice, changed.channel.copy(settings = old.channel.settings)),
                    performance = when (voice) {
                        6 -> changed.performance.copy(bass = old.performance.bass)
                        7 -> changed.performance.copy(synth = old.performance.synth)
                        else -> changed.performance
                    }
                )
                assertThat(restored).isEqualTo(old)
                if (randomize) assertThat(changed).isNotEqualTo(old)
                if (voice == 7) {
                    assertThat(changed.performance.synth.values[48]).isEqualTo(old.performance.synth.values[48])
                }
            }
        }
        val stale = machineProcessor(flowOf(VoiceSoundAction(3, randomize = true))).toList()
        assertThat(stale).isEmpty()
    }

    @Test
    fun drumPadSwapsWithoutChangingSoundAndEditsAcrossStoredPages() = runBlocking {
        processAction(LoadAction)
        processAction(SelectChannelAction(0))
        val before = repository.unsavedPatch()
        val settings = before.channel.settings
        assertThat(before.performance.tracks[0].drumAxes(settings)).isEqualTo(DrumAxes(0, 7))
        val swapped = DrumAxes(7, 0)
        processAction(AssignDrumPadAction(0, swapped))
        assertThat(repository.unsavedPatch().channels).isEqualTo(before.channels)
        val first = processAction(MoveDrumPadAction(0, swapped, Position(.31f, .52f))) as VoiceSettingsResult
        assertThat(first.settings[0][0]).isEqualTo(settings[0].copy(x = .52f, y = .31f))
        val pair = DrumAxes(6, 7)
        processAction(AssignDrumPadAction(0, pair))
        val moved = processAction(MoveDrumPadAction(0, pair, Position(.76f, .42f))) as VoiceSettingsResult
        val expected = settings.toMutableList()
        expected[0] = settings[0].copy(x = .52f, y = .42f)
        expected[3] = settings[3].copy(x = .76f)
        assertThat(moved.settings[0]).isEqualTo(expected)
        val stale = MoveDrumPadAction(0, swapped, Position(.8f, .8f))
        assertThat(machineProcessor(flowOf(stale)).toList()).isEmpty()
        val after = repository.unsavedPatch()
        assertThat(after.channel.settings).isEqualTo(expected)
        assertThat(after.sequence).isEqualTo(before.sequence)
        assertThat(after.channels.drop(1)).isEqualTo(before.channels.drop(1))
    }

    @Test
    fun quickEditsPreserveFocusAndUpdateOnlyTheRequestedAxis() = runBlocking {
        processAction(LoadAction)
        processAction(SelectChannelAction(0))
        val before = repository.unsavedPatch()
        val pad = before.channels[0].settings.indexOfFirst { it.hIndex == 6 }
        val original = before.channels[0].settings[pad]
        val edited = processAction(DrumParameterAction(0, 6, .22f)) as VoiceSettingsResult
        val decay = edited.settings[0][pad]
        assertThat(decay).isEqualTo(original.copy(x = .22f))
        verify(pureData).changeSetting("bd", decay, original.position)
        val noise = processAction(DrumParameterAction(0, 4, .44f)) as VoiceSettingsResult
        assertThat(noise.settings[0][pad]).isEqualTo(decay.copy(y = .44f))
        val draft = repository.unsavedPatch()
        assertThat(draft.selectedChannel).isEqualTo(before.selectedChannel)
        assertThat(draft.channel.selectedSetting).isEqualTo(before.channel.selectedSetting)
        assertThat(draft.channels.drop(1)).isEqualTo(before.channels.drop(1))
        assertThat(draft.performance).isEqualTo(before.performance)
        assertThat(draft.sequence).isEqualTo(before.sequence)
    }

    @Test
    fun bassOutputGainDoesNotTouchTheOscillatorsOrTheMixer() = runBlocking {
        processAction(LoadAction)
        processAction(SelectChannelAction(6))
        val before = repository.unsavedPatch()
        val result = processAction(BassGainAction(.234f)) as VoiceSettingsResult
        val gain = result.settings[6].first { it.vIndex == 9 }
        assertThat(gain.y).isEqualTo(.234f)
        assertThat(repository.unsavedPatch().performance).isEqualTo(before.performance)
    }

    @Test
    fun drumPadDragUpdatesBothAxesAndUndoesAsOneGesture() = runBlocking {
        processAction(LoadAction)
        val before = repository.unsavedPatch()
        val source = repository.draftRevision
        fun drag(position: Position) = DraftEdit(source, MoveDrumPadAction(1, DrumAxes(0, 9), position), gesture = 9L)
        val first = Position(.13f, .37f)
        val position = Position(.29f, .61f)
        val results = processActions(drag(first), drag(position))
        val expectedPatch = before.withPosition(position)
        assertThat(results.last()).isEqualTo(VoiceSettingsResult(expectedPatch.channels))
        verify(pureData, times(1)).changeSetting(
            expectedPatch.channel.name,
            expectedPatch.channel.setting,
            first
        )
        assertThat(repository.unsavedPatch()).isEqualTo(expectedPatch)
        processAction(RestoreEditAction(redo = false))
        assertThat(repository.unsavedPatch()).isEqualTo(before)
        processAction(RestoreEditAction(redo = true))
        assertThat(repository.unsavedPatch()).isEqualTo(expectedPatch)
    }

    @Test
    fun bassSelectionAndGainEditLeaveTheOtherInstrumentsUnchanged() = runBlocking {
        processAction(LoadAction)
        val selected = processAction(SelectChannelAction(6)) as SelectChannelResult
        assertThat(selected.hText).isEqualTo("Pitch")
        assertThat(selected.vText).isEqualTo("Gain")
        assertThat(selected.settingsSize).isEqualTo(6)

        processAction(BassGainAction(.7f))

        val draft = repository.unsavedPatch()
        assertThat(draft.channels.take(6)).isEqualTo(testDao.patch.channels.take(6))
        assertThat(draft.channels[6].setting).isEqualTo(testDao.patch.channels[6].setting.copy(y = .7f))
        verify(pureData).changeSetting("bas", draft.channels[6].setting, testDao.patch.channels[6].setting.position)
    }

    @Test
    fun waveformEditsDoNotChangeLegacyGateMetadata() = runBlocking {
        processAction(LoadAction)
        processAction(SelectChannelAction(6))
        processAction(BassParameterAction(4, .3f))
        processAction(BassParameterAction(8, .1f))
        verify(pureData).changeBassParameter(4, .3f)
        verify(pureData).changeBassParameter(8, .1f)

        val result = processAction(SelectSettingAction(1)) as SelectSettingResult
        val state = MachineStateReducer(ViewState(), result)

        assertThat(result.bassGate).isEqualTo(.4f)
        assertThat(state.bassGate).isEqualTo(.4f)
    }

    @Test
    fun bassMuteKeepsThePatternAndUnmuteRestoresItsEngineTriggers() = runBlocking {
        processAction(LoadAction)
        val before = testDao.patch.copy(
            selectedChannel = 6,
            sequence = (List(128) { 7 } + List(64) { 1 }).toPersistentList()
        )
        repository.acceptPatch(before)
        processAction(ChannelTapAction(6, 1000))
        processAction(ChannelTapAction(6, 1100))
        val muted = repository.unsavedPatch()
        assertThat(muted.sequence).isEqualTo(before.sequence)
        assertThat(muted.mutedSequence().drop(128).all { it == 0 }).isTrue()
        verify(pureData).changeMutedLane(muted, 6)

        processAction(ChannelTapAction(6, 1500))
        assertThat(repository.unsavedPatch()).isEqualTo(before)
    }

    @Test
    fun changePan() = runBlocking {
        processAction(LoadAction)
        val pan = Pan(.1337f)

        val actual = processAction(ChangePanAction(pan))
        val expected = ChangePanResult(testDao.patch.selectedChannel, pan)
        assertThat(actual).isEqualTo(expected)

        val expectedPatch = testDao.patch.withPan(pan)
        verify(pureData, times(1)).changePan(expectedPatch.channel.name, expectedPatch.channel.pan)
        assertThat(repository.unsavedPatch()).isEqualTo(expectedPatch)
    }

    @Test
    fun liveMixerEditsTargetLaneWhileAnotherVoiceIsSelected() = runBlocking {
        processAction(LoadAction)
        processAction(SelectChannelAction(6))
        val before = repository.unsavedPatch()
        val hiHat = 5
        val pan = Pan(.25f)
        val volume = .75f
        val source = repository.draftRevision
        val result = processAction(DraftEdit(source, ChangePanAction(pan, hiHat)))
        processAction(DraftEdit(source, TrackVolumeAction(hiHat, volume)))

        assertThat(result).isEqualTo(ChangePanResult(hiHat, pan))
        val after = repository.unsavedPatch()
        assertThat(after.selectedChannel).isEqualTo(6)
        assertThat(after.channel).isEqualTo(before.channel)
        assertThat(after.performance.tracks[6]).isEqualTo(before.performance.tracks[6])
        assertThat(after.channels[hiHat].pan).isEqualTo(pan)
        assertThat(after.performance.tracks[hiHat].volume).isEqualTo(volume)
        verify(pureData).changePan(before.channels[hiHat].name, pan)
        verify(pureData).changeMixerGain(hiHat, after.performance.tracks[hiHat].mixerGain())
    }

    @Test
    fun tempoNotificationsFollowGestureCompletionUndoAndRedo(): Unit = runBlocking {
        val (patch, source) = repository.activePatchWithSource().first()
        val tempo = Tempo(137)
        processActions(
            DraftEdit(source, ChangeTempoAction(Tempo(131)), 42L),
            DraftEdit(source, ChangeTempoAction(tempo), 42L),
            DraftEdit(source, FinishTempoAction),
            RestoreEditAction(redo = false),
            RestoreEditAction(redo = true),
            resultSize = 4
        )
        verify(playbackController, never()).updateInfo(patch.title, Tempo(131))
        val order = inOrder(playbackController)
        order.verify(playbackController).updateInfo(patch.title, tempo)
        order.verify(playbackController).updateInfo(patch.title, patch.tempo)
        order.verify(playbackController).updateInfo(patch.title, tempo)
    }

    @Test
    fun changeTempo() = runBlocking {
        processAction(LoadAction)
        val tempo = Tempo(1337)

        val actual = processAction(ChangeTempoAction(tempo))
        val expected = ChangeTempoResult(tempo)
        assertThat(actual).isEqualTo(expected)

        val expectedPatch = testDao.patch.copy(tempo = tempo)
        verify(pureData, times(1)).changeTempoAndEffects(expectedPatch)
        verify(playbackController).updateInfo(expectedPatch.title, tempo)
        assertThat(repository.unsavedPatch()).isEqualTo(expectedPatch)
    }

    @Test
    fun changeSwing() = runBlocking {
        processAction(LoadAction)
        val swing = Swing(1337)

        val actual = processAction(ChangeSwingAction(swing))
        val expected = ChangeSwingResult(swing)
        assertThat(actual).isEqualTo(expected)

        val expectedPatch = testDao.patch.copy(swing = swing)
        verify(pureData, times(1)).changeSwing(swing)
        assertThat(repository.unsavedPatch()).isEqualTo(expectedPatch)
    }

    @Test
    fun changeSteps() = runBlocking {
        processAction(LoadAction)
        val steps = Steps(13)

        val actual = processAction(ChangeStepsAction(steps))
        val expected = ChangeStepsResult(steps, testUid)
        assertThat(actual).isEqualTo(expected)

        val expectedPatch = testDao.patch.copy(steps = steps)
        verify(pureData, times(1)).changeSteps(steps)
        assertThat(repository.unsavedPatch()).isEqualTo(expectedPatch)
    }

    @Test
    fun shorteningAndExtendingKeepsEveryHiddenHit() = runBlocking {
        processAction(LoadAction)
        val original = testDao.patch.copy(
            sequence = (List(128) { 7 } + List(64) { 1 }).toPersistentList(),
            steps = Steps(64)
        )
        repository.acceptPatch(original)

        processAction(ChangeStepsAction(Steps(20)))
        assertThat(repository.unsavedPatch()).isEqualTo(original.copy(steps = Steps(20)))
        processAction(ChangeStepsAction(Steps(64)))
        assertThat(repository.unsavedPatch()).isEqualTo(original)
    }

    @Test
    fun resetSequence() = runBlocking {
        processAction(LoadAction)

        val sequence = (List(128) { 7 } + List(64) { 1 }).toPersistentList()
        processAction(ChangeStepsAction(Steps(64)))
        val paints = buildList {
            for (channel in 0 until Patch.CHANNELS) {
                for (step in 0 until Patch.STEPS) {
                    val index = Patch.sequenceIndex(channel, step)
                    val mask = Patch.sequenceMask(channel)
                    if ((sequence[index] xor testDao.patch.sequence[index]) and mask != 0) {
                        add(ChangeSequenceAction.Paint(0, sequence, index to mask))
                    }
                }
            }
        }
        machineProcessor(paints.asFlow()).toList()
        processAction(ChangeStepsAction(testDao.patch.steps))
        val programmed = repository.unsavedPatch()
        assertThat(programmed.sequence).isEqualTo(sequence)
        assertThat(programmed.channels).isEqualTo(testDao.patch.channels)
        for (channel in 6..7) {
            for (step in 0 until Patch.STEPS) {
                val wasEnabled = testDao.patch.sequence[Patch.sequenceIndex(channel, step)] and
                    Patch.sequenceMask(channel) != 0
                val isEnabled = sequence[Patch.sequenceIndex(channel, step)] and Patch.sequenceMask(channel) != 0
                val expectedNote = if (wasEnabled || !isEnabled) {
                    -1
                } else if (channel == 6) {
                    39
                } else {
                    65
                }
                assertThat(programmed.performance.expression.note(channel, step)).isEqualTo(expectedNote)
            }
        }

        clearInvocations(pureData)
        val actual = processAction(ChangePatchAction.Reset(Settings(sequenceEnabled = true)))
        val reset = inOrder(pureData)
        reset.verify(pureData).clearRecallTails()
        reset.verify(pureData).changeEffects(repository.unsavedPatch())
        reset.verify(pureData).clearRecallTails()
        val expected = ChangePatchResult(
            voiceSettings = repository.unsavedPatch().channels.map { it.settings },
            voicePans = testDao.patch.channels.map { it.pan },
            performance = testDao.patch.performance,
            sequenceId = testUid,
            sequence = Patch.EMPTY_SEQUENCE,
            pan = testDao.patch.channel.pan,
            position = testDao.patch.channel.setting.position
        )
        assertThat(actual).isEqualTo(expected)
        assertThat(repository.unsavedPatch()).isEqualTo(testDao.patch.copy(sequence = expected.sequence))
        verify(pureData, times(1)).changeSequence(expected.sequence)
    }

    @Test
    fun resetSound() = runBlocking {
        processAction(LoadAction)

        val position = Position(.13f, .37f)
        processAction(MoveDrumPadAction(1, DrumAxes(0, 9), position))
        assertThat(repository.unsavedPatch()).isEqualTo(testDao.patch.withPosition(position))

        val actual = processAction(ChangePatchAction.Reset(Settings(soundEnabled = true)))
        val expected = ChangePatchResult(
            voiceSettings = repository.unsavedPatch().channels.map { it.settings },
            voicePans = testDao.patch.channels.map { it.pan },
            performance = testDao.patch.performance,
            sequenceId = testUid,
            sequence = testDao.patch.sequence,
            pan = testDao.patch.channel.pan,
            position = testDao.patch.channel.setting.position
        )
        assertThat(actual).isEqualTo(expected)
        assertThat(repository.unsavedPatch()).isEqualTo(testDao.patch)
    }

    @Test
    fun resetHistoryRestoresFallbackUntilAnotherAudition(): Unit = runBlocking {
        processAction(LoadAction)
        processAction(SynthNotesAction(listOf(48), held = false))
        processAction(ChangePatchAction.Reset(Settings(soundEnabled = true)))
        processAction(RestoreEditAction(redo = false))
        assertThat(repository.unsavedPatch().performance.synth.lastNote).isEqualTo(48)
        processAction(RestoreEditAction(redo = true))
        assertThat(repository.unsavedPatch().performance.synth.lastNote).isEqualTo(65)
        processAction(SynthNotesAction(listOf(72), held = false))
        processAction(RestoreEditAction(redo = false))
        assertThat(repository.unsavedPatch().performance.synth.lastNote).isEqualTo(72)
    }

    @Test
    fun rejectedUndoRetainsTheOriginalDiffForRetry(): Unit = runBlocking {
        val initial = repository.activePatchWithSource().first().first
        processAction(BassParameterAction(35, .75f))
        val changed = repository.unsavedPatch()
        doThrow(IllegalStateException("Rejected")).doNothing().whenever(pureData).restoreEdit(changed, initial)
        assertThat(processAction(RestoreEditAction(false))).isInstanceOf(ErrorResult::class.java)
        assertThat(repository.unsavedPatch()).isEqualTo(changed)
        processAction(RestoreEditAction(false))
        verify(pureData, times(2)).restoreEdit(changed, initial)
        assertThat(repository.unsavedPatch()).isEqualTo(initial)
    }

    @Test
    fun newRetroStepUsesTheResetPatchNote() = runBlocking {
        processAction(LoadAction)
        processAction(SynthNotesAction(listOf(72), held = false))
        processAction(ChangePatchAction.Reset(Settings(sequenceEnabled = true, soundEnabled = true)))

        val patch = repository.unsavedPatch()
        val sequence = patch.sequence.set(Patch.sequenceIndex(7, 0), Patch.sequenceMask(7))
        processAction(ChangeSequenceAction.Paint(0, sequence, Patch.sequenceIndex(7, 0) to Patch.sequenceMask(7)))
        assertThat(repository.unsavedPatch().performance.expression.note(7, 0))
            .isEqualTo(defaultPatch().performance.synth.lastNote)
    }

    @Test
    fun resetPan() = runBlocking {
        processAction(LoadAction)

        val pan = Pan(.1337f)
        processAction(ChangePanAction(pan))
        assertThat(repository.unsavedPatch()).isEqualTo(testDao.patch.withPan(pan))

        val actual = processAction(ChangePatchAction.Reset(Settings(panEnabled = true)))
        val expected = ChangePatchResult(
            voiceSettings = repository.unsavedPatch().channels.map { it.settings },
            voicePans = testDao.patch.channels.map { it.pan },
            performance = testDao.patch.performance,
            sequenceId = testUid,
            sequence = testDao.patch.sequence,
            pan = testDao.patch.channel.pan,
            position = testDao.patch.channel.setting.position
        )
        assertThat(actual).isEqualTo(expected)
        assertThat(repository.unsavedPatch()).isEqualTo(testDao.patch)
    }

    @Test
    fun randomizeSequence() = runBlocking {
        processAction(LoadAction)
        clearInvocations(pureData)

        assertThat(repository.unsavedPatch()).isEqualTo(testDao.patch)

        val actual = processAction(ChangePatchAction.Randomize(Settings(sequenceEnabled = true)))
        val expected = ChangeSequenceResult(
            sequenceId = testUid,
            sequence = testDao.patch.sequence.mapIndexed { index, value ->
                if (index % 64 < testDao.patch.steps.value) {
                    if (index < 128) 7 else 1
                } else {
                    value
                }
            }.toPersistentList()
        )
        assertThat(actual).isEqualTo(expected)
        val previous = ViewState()
        val updated = MachineStateReducer(previous, actual)
        assertThat(updated.voiceSettings).isSameInstanceAs(previous.voiceSettings)
        assertThat(updated.voicePans).isSameInstanceAs(previous.voicePans)
        assertThat(updated.voiceSends).isSameInstanceAs(previous.voiceSends)
        assertThat(repository.unsavedPatch()).isEqualTo(testDao.patch.copy(sequence = expected.sequence))
        verify(pureData, times(1)).changeSequence(expected.sequence)
        verify(pureData, never()).changePan(any(), any())
        verify(pureData, never()).changeSetting(any(), any(), anyOrNull())
    }

    @Test
    fun randomizeSound() = runBlocking {
        processAction(LoadAction)

        assertThat(repository.unsavedPatch()).isEqualTo(testDao.patch)

        val actual = processAction(ChangePatchAction.Randomize(Settings(soundEnabled = true)))
        val expected = ChangePatchResult(
            voiceSettings = repository.unsavedPatch().channels.map { it.settings },
            voicePans = testDao.patch.channels.map { it.pan },
            performance = testDao.patch.performance.copy(bass = testDao.patch.performance.bass.withValue(1, .1337f)),
            sequenceId = testUid,
            sequence = testDao.patch.sequence,
            pan = testDao.patch.channel.pan,
            position = Position(0.1337f, 0.1337f),
            bassGate = .4f
        )
        assertThat(actual).isEqualTo(expected)
        val randomized = repository.unsavedPatch()
        assertThat(randomized.channels[6].settings.first().y).isEqualTo(testDao.patch.channels[6].settings.first().y)
        assertThat(randomized.sequence).isEqualTo(testDao.patch.sequence)
        assertThat(randomized.performance.bass.values[64]).isEqualTo(testDao.patch.performance.bass.values[64])
    }

    @Test
    fun randomizePan() = runBlocking {
        processAction(LoadAction)

        clearInvocations(pureData)
        val before = repository.unsavedPatch()
        val actual = processAction(ChangePatchAction.Randomize(Settings(panEnabled = true)))
        val expected = before.channels.map { it.copy(pan = Pan(.1337f)) }.toPersistentList()
        assertThat(repository.unsavedPatch()).isEqualTo(before.copy(channels = expected))
        assertThat(actual).isEqualTo(RandomizePanResult(expected.map { it.pan }))
        val previous = ViewState(sequenceId = 7)
        val updated = MachineStateReducer(previous, actual)
        assertThat(updated.sequenceId).isEqualTo(previous.sequenceId)
        assertThat(updated.voicePans).isEqualTo(expected.map { it.pan })
        expected.forEach { verify(pureData).changePan(it.name, it.pan) }
        verify(pureData, never()).changeSetting(any(), any(), anyOrNull())
        verify(pureData, never()).changeSequence(any(), any())
        verify(pureData, never()).changeExpression(any())
    }

    @Test
    fun malformedSequenceIsRejectedBeforeProcessing() {
        assertThrows(IllegalArgumentException::class.java) {
            ChangeSequenceAction.Paint(0, listOf(1337).toPersistentList(), 0 to 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ChangeSequenceAction.Paint(0, List(Patch.GROUPS * Patch.STEPS) { 8 }.toPersistentList(), 0 to 1)
        }
    }

    @Test
    fun erasedStepRestartsAt75AndClearsItsAssignedNote() = runBlocking {
        processAction(LoadAction)
        processAction(ChangeStepsAction(Steps(64)))
        val before = repository.unsavedPatch()
        val index = Patch.sequenceIndex(7, 63)
        val mask = Patch.sequenceMask(7)
        val sequence = before.sequence.set(index, before.sequence[index] or mask)
        processAction(ChangeSequenceAction.Paint(0, sequence, index to mask))
        processAction(StepVelocityAction(7, 63, 20))
        seedExpression(listOf(StepParameterChange.Notes(7, 63, listOf(61))))
        val erasedSequence = sequence.set(index, sequence[index] and mask.inv())
        processAction(ChangeSequenceAction.Paint(0, erasedSequence, index to mask))
        val erased = repository.unsavedPatch()
        assertThat(erased.performance.expression.velocity(7, 63)).isEqualTo(75)
        assertThat(erased.performance.expression.note(7, 63)).isEqualTo(-1)
        processAction(ChangeSequenceAction.Paint(0, sequence, index to mask))
        val restored = repository.unsavedPatch()
        assertThat(restored.performance.expression.velocity(7, 63)).isEqualTo(75)
        assertThat(restored.performance.expression.note(7, 63)).isEqualTo(before.performance.synth.lastNote)
        assertThat(restored.channels).isEqualTo(before.channels)
    }

    @Test
    fun holdPastePreservesChordAndCopiesOnlyVelocityToDrums() = runBlocking {
        processAction(LoadAction)
        repository.updatePatch { patch ->
            patch.copy(
                performance = patch.performance.copy(
                    expression = patch.performance.expression.withSynthNotes(0, listOf(48, 52, 55))
                        .withVelocity(7, 0, 42)
                )
            )
        }
        val selected = processAction(ArmStepAction(7, 0, copyStep = true))
        assertThat(selected).isEqualTo(ArmStepResult(ArmedStep(7, 0), clipboardReady = true))
        processAction(PasteStepAction(7, 17))
        val pasted = repository.unsavedPatch().performance.expression
        assertThat(pasted.synthNotes(17)).containsExactly(48, 52, 55).inOrder()
        assertThat(pasted.velocity(7, 17)).isEqualTo(42)
        processAction(PasteStepAction(0, 17))
        val drums = repository.unsavedPatch().performance.expression
        assertThat(drums.velocity(0, 17)).isEqualTo(42)
        assertThat(drums.notes).isEqualTo(pasted.notes)
        assertThat(drums.synthChords).isEqualTo(pasted.synthChords)
    }

    @Test
    fun gainDragUsesFreshPasteAndReversesImmediatelyAtLimit(): Unit = runBlocking {
        processAction(LoadAction)
        processAction(StepVelocityAction(7, 0, 32))
        processActions(
            PasteStepAction(6, 17),
            StepGainDragAction(6, 17, .3f, first = true),
            StepGainDragAction(6, 17, .3f, first = false),
            resultSize = 2
        )
        assertThat(repository.unsavedPatch().performance.expression.velocity(6, 17)).isEqualTo(33)
        processActions(
            StepGainDragAction(6, 17, -50f, first = false),
            StepGainDragAction(6, 17, 1f, first = false)
        )
        assertThat(repository.unsavedPatch().performance.expression.velocity(6, 17)).isEqualTo(1)
    }

    @Test
    fun pasteUsesLastEditedSnapshotAndClampsCrossVoicePitch() = runBlocking {
        processAction(LoadAction)
        processAction(StepVelocityAction(7, 0, 32))
        processAction(StepNoteAction(7, 0, 80 - repository.unsavedPatch().performance.synth.lastNote))
        processAction(PasteStepAction(6, 17))
        val expression = repository.unsavedPatch().performance.expression
        assertThat(expression.note(6, 17)).isEqualTo(80)
        assertThat(expression.velocity(6, 17)).isEqualTo(32)
    }

    @Test
    fun crossLanePasteKeepsRepresentativePitchAndClearsImplicitNotes() = runBlocking {
        processAction(LoadAction)
        for ((source, destination) in listOf(6 to 7, 7 to 6)) {
            for (pitches in listOf(listOf(24, 28), listOf(96), emptyList())) {
                repository.updatePatch { patch ->
                    val expression = patch.performance.expression.withPitchedNotes(source, 0, pitches)
                    patch.copy(performance = patch.performance.copy(expression = expression))
                }
                assertThat(machineProcessor(flowOf(CopyStepAction(source, 0))).toList()).isEmpty()
                processAction(PasteStepAction(destination, 17))
                val expression = repository.unsavedPatch().performance.expression
                assertThat(expression.pitchedNotes(destination, 17)).isEqualTo(pitches.take(1))
                assertThat(expression.note(destination, 17)).isEqualTo(pitches.firstOrNull() ?: -1)
            }
        }
    }

    @Test
    fun synthStepEditingClampsAtExpandedEndpointsAndPreservesChordIntervals() = runBlocking {
        processAction(LoadAction)
        seedExpression(listOf(StepParameterChange.Notes(7, 0, listOf(24))))
        processAction(StepNoteAction(7, 0, -1))
        assertThat(repository.unsavedPatch().performance.expression.note(7, 0)).isEqualTo(24)
        seedExpression(listOf(StepParameterChange.Notes(7, 0, listOf(96))))
        processAction(StepNoteAction(7, 0, 1))
        assertThat(repository.unsavedPatch().performance.expression.note(7, 0)).isEqualTo(96)
        seedExpression(listOf(StepParameterChange.Notes(7, 0, listOf(24, 28, 31))))
        processAction(StepNoteAction(7, 0, 100))
        assertThat(repository.unsavedPatch().performance.expression.synthNotes(0))
            .containsExactly(89, 93, 96).inOrder()
        processAction(StepNoteAction(7, 0, -100))
        assertThat(repository.unsavedPatch().performance.expression.synthNotes(0))
            .containsExactly(24, 28, 31).inOrder()
    }

    @Test
    fun blockedChordTransposeStillSelectsTheChordForPaste() = runBlocking {
        processAction(LoadAction)
        val notes = listOf(89, 93, 96)
        seedExpression(listOf(StepParameterChange.Notes(7, 0, notes)))
        assertThat(machineProcessor(flowOf(CopyStepAction(7, 1))).toList()).isEmpty()
        val before = repository.unsavedPatch().performance.expression
        processAction(StepNoteAction(7, 0, 1))
        assertThat(repository.unsavedPatch().performance.expression).isSameInstanceAs(before)
        processAction(PasteStepAction(7, 17))
        assertThat(repository.unsavedPatch().performance.expression.synthNotes(17))
            .containsExactlyElementsIn(notes).inOrder()
    }

    private suspend fun seedExpression(changes: List<StepParameterChange>) {
        repository.updatePatch { patch ->
            val expression = patch.performance.expression.withChanges(changes)
            patch.copy(performance = patch.performance.copy(expression = expression))
        }
    }

    @Test
    fun batchChangesPreserveChordsDuringTargetedRelativeGestures() = runBlocking {
        processAction(LoadAction)
        clearInvocations(pureData)
        val changes = listOf(
            StepParameterChange.Gain(7, 0, 20),
            StepParameterChange.Notes(7, 0, listOf(48, 52, 55)),
            StepParameterChange.Gain(7, 0, 60),
            StepParameterChange.Gain(0, 1, 40)
        )
        seedExpression(changes)
        val patch = repository.unsavedPatch()
        assertThat(patch.performance.expression.velocity(7, 0)).isEqualTo(60)
        assertThat(patch.performance.expression.velocity(0, 1)).isEqualTo(40)
        val result = processAction(StepNoteAction(7, 0, 2))
        val updated = repository.unsavedPatch().performance
        assertThat(result).isEqualTo(PerformanceResult(updated))
        val transposed = StepParameterChange.Notes(7, 0, listOf(50, 54, 57))
        verify(pureData).changePaintedSteps(patch.performance.expression, updated.expression, listOf(transposed))
        verify(pureData, never()).changeExpression(any())
        assertThat(repository.unsavedPatch().performance.expression.synthNotes(0))
            .containsExactly(50, 54, 57).inOrder()
    }

    @Test
    fun trackLengthCommitsUpdateOnlyTheChosenVoiceAndCanReturnToAuto() = runBlocking {
        processAction(LoadAction)
        val original = repository.unsavedPatch()
        for (channel in 0 until Patch.CHANNELS) {
            processAction(TrackLengthAction(channel, 7))
            val changed = repository.unsavedPatch()
            assertThat(changed.performance.tracks[channel].lengthOverride).isEqualTo(7)
            verify(pureData).changeTrackLength(channel, 7)
            processAction(TrackLengthAction(channel, null))
            assertThat(repository.unsavedPatch()).isEqualTo(original)
        }
    }

    @Test
    fun extendingBassAcrossAPageKeepsEveryOtherLaneAtItsPreviousEndpoint() = runBlocking {
        processAction(LoadAction)
        processAction(ChangeStepsAction(Steps(32)))
        processAction(TrackLengthAction(7, 12))
        processAction(TrackLengthAction(0, 25))
        processAction(ChangeStepsAction(Steps(16)))
        val before = repository.unsavedPatch()
        clearInvocations(pureData)

        val result = processAction(TrackLengthAction(6, 18)) as ChangeStepsResult
        val after = repository.unsavedPatch()
        assertThat(result.steps).isEqualTo(Steps(32))
        assertThat(after.steps).isEqualTo(result.steps)
        assertThat(result.performance).isEqualTo(after.performance)
        val playback = inOrder(pureData)
        before.performance.tracks.forEachIndexed { channel, track ->
            val endpoint = if (channel == 6) 18 else track.effectiveLength(before.steps)
            assertThat(after.performance.tracks[channel]).isEqualTo(track.copy(lengthOverride = endpoint))
            playback.verify(pureData).changeTrackLength(channel, endpoint)
        }
        playback.verify(pureData).changeSteps(after.steps)
    }

    @Test
    fun extendingGlobalStepsPreservesHiddenHitsChordsAndVelocity() = runBlocking {
        processAction(LoadAction)
        repository.updatePatch { patch ->
            patch.copy(
                steps = Steps(16),
                sequence = List(Patch.GROUPS * Patch.STEPS) { 7 }.toPersistentList(),
                performance = patch.performance.copy(
                    expression = patch.performance.expression.withSynthNotes(17, listOf(48, 52, 55))
                        .withVelocity(7, 17, 42)
                )
            )
        }
        val before = repository.unsavedPatch()
        processAction(ChangeStepsAction(Steps(32)))
        assertThat(repository.unsavedPatch()).isEqualTo(before.copy(steps = Steps(32)))
    }
}

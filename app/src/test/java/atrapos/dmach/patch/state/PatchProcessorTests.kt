package atrapos.dmach.patch.state

import atrapos.dmach.data.InstrumentPreset
import atrapos.dmach.data.defaultPatch
import atrapos.dmach.db.InstrumentRepository
import atrapos.dmach.db.PatchRepository
import atrapos.dmach.db.TestPatchDao
import atrapos.dmach.machine.state.MachineProcessor
import atrapos.dmach.playback.AudioFocus
import atrapos.dmach.playback.PlaybackController
import atrapos.dmach.playback.PureData
import atrapos.dmach.playback.WaveExporter
import atrapos.dmach.settings.SettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.channels.Channel.Factory.RENDEZVOUS
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@DelicateCoroutinesApi
class PatchProcessorTests {

    private lateinit var repository: PatchRepository
    private lateinit var testDao: TestPatchDao
    private lateinit var patchProcessor: PatchProcessor

    private suspend fun processAction(action: Action): Result = processActions(action).first()

    private suspend fun processActions(
        vararg actions: Action
    ): List<Result> = actions.asFlow()
        .onEach { delay(10L) }
        .buffer(RENDEZVOUS)
        .shareIn(GlobalScope, SharingStarted.Lazily)
        .let(patchProcessor)
        .take(actions.size)
        .toList()

    @Before
    fun setup() {
        testDao = TestPatchDao()
        repository = PatchRepository(testDao)
        patchProcessor = PatchProcessor(repository)
        setupRepository()
    }

    private fun setupRepository() = runBlocking {
        flowOf(atrapos.dmach.machine.state.LoadAction)
            .onEach { delay(10L) }
            .buffer(RENDEZVOUS)
            .shareIn(GlobalScope, SharingStarted.Lazily)
            .let(
                MachineProcessor(
                    playbackController = mock(PlaybackController::class.java),
                    pureData = mock(PureData::class.java),
                    waveExporter = mock(WaveExporter::class.java),
                    audioFocus = mock(AudioFocus::class.java),
                    patchRepository = repository,
                    settingsRepository = mock(SettingsRepository::class.java)
                )
            )
            .take(1)
            .toList()
    }

    @Test
    fun load() = runBlocking {
        val actual = processAction(LoadAction) as LoadResult
        assertThat(actual.title).isEqualTo(testDao.patch.title)
    }

    @Test
    fun dismiss() = runBlocking {
        val actual = processAction(DismissAction)
        val expected = DismissResult
        assertThat(actual).isEqualTo(expected)
    }

    @Test
    fun confirmationsWithoutATargetAreIgnored() = runBlocking {
        val results = patchProcessor(
            flowOf(ConfirmOverwriteAction("missing", "User"), ConfirmDeleteAction("missing", "User"))
        ).toList()
        assertThat(results).isEmpty()
    }

    @Test
    fun oldDialogCannotConfirmAnotherLoad(): Unit = runBlocking {
        val patches = mock(PatchRepository::class.java)
        val working = defaultPatch()
        whenever(patches.selectIfClean("A", "Factory")).thenReturn(working.bank)
        whenever(patches.selectIfClean("B", "User")).thenReturn(working.bank)
        val results = PatchProcessor(patches)(
            flowOf(
                SelectPatchAction("A", "Factory"),
                SelectPatchAction("B", "User"),
                SaveBeforeLoadAction("A", "Factory"),
                DiscardChangesAction("A", "Factory")
            )
        ).toList()

        assertThat(results).containsExactly(
            UnsavedChangesResult("A", "Factory", working.bank),
            UnsavedChangesResult("B", "User", working.bank)
        ).inOrder()
        verify(patches, never()).selectPatch("B", "User")
    }

    @Test
    fun instrumentImportReplacesTheSaveBeforeLoadDestination(): Unit = runBlocking {
        val working = defaultPatch()
        val imported = InstrumentPreset.capture(working, "Imported sound", InstrumentPreset.BASS)
        val newSound = imported.copy(title = "My sound")
        val patches = mock(PatchRepository::class.java)
        whenever(patches.selectIfClean("Previously selected", "Factory")).thenReturn(working.bank)
        whenever(patches.unsavedPatch()).thenReturn(working)
        val instruments = mock(InstrumentRepository::class.java)
        whenever(instruments.importPreset(imported)).thenReturn(imported)
        whenever(instruments.save(newSound)).thenReturn(true)

        val results = PatchProcessor(patches, instruments = instruments)(
            flowOf(
                SelectPatchAction("Previously selected", "Factory"),
                SaveBeforeLoadAction("Previously selected", "Factory"),
                ImportInstrumentAction(imported),
                SavePatchAction(newSound.title, newSound.bank)
            )
        ).toList()

        assertThat(results).containsExactly(
            UnsavedChangesResult("Previously selected", "Factory", working.bank),
            SaveBeforeLoadResult,
            ImportInstrumentResult(imported.title, imported.bank),
            SavePatchResult(false, newSound.title, newSound.bank)
        ).inOrder()
        verify(patches).recallInstrument(imported)
        verify(instruments).save(newSound)
        verify(patches, never()).selectPatch("Previously selected", "Factory")
    }

    @Test
    fun documentActionsWaitForTheRequestedBankEvenWithABlankTitle() {
        val initial = ViewState()
        assertThat(initial.bankReady).isFalse()
        val ready = PatchStateReducer(initial, LoadResult("", InstrumentPreset.BASS))
        assertThat(ready.bankReady).isTrue()
        assertThat(ready.bankFilter).isEqualTo(InstrumentPreset.BASS)
    }

    @Test
    fun reservedUserNamesAreProtectedAtSaveAndOverwrite(): Unit = runBlocking {
        for (title in listOf(" init ", "\tUntitled ", "   ")) {
            assertThat(processAction(SavePatchAction(title))).isInstanceOf(ErrorResult::class.java)
            assertThat(runCatching { repository.insertPatch(title) }.exceptionOrNull())
                .isInstanceOf(IllegalArgumentException::class.java)
            assertThat(runCatching { repository.replacePatch(title, "User") }.exceptionOrNull())
                .isInstanceOf(IllegalArgumentException::class.java)
        }
    }

    @Test
    fun overwriteConfirmationUsesTheDisplayedNormalizedUserKey(): Unit = runBlocking {
        val patches = mock(PatchRepository::class.java)
        whenever(patches.insertPatch("Beat", "User")).thenReturn(false)
        whenever(patches.replacePatch("Beat", "User")).thenReturn(1L)
        val results = PatchProcessor(patches)(
            flowOf(
                SavePatchAction(" Beat "),
                ConfirmOverwriteAction(" Beat ", "User"),
                ConfirmOverwriteAction("Beat", "User")
            )
        ).toList()
        assertThat(results).containsExactly(SavePatchResult(true, "Beat"), ConfirmOverwriteResult).inOrder()
        verify(patches, never()).replacePatch(" Beat ", "User")
        verify(patches).replacePatch("Beat", "User")
    }

    @Test
    fun savePatch() = runBlocking {
        val playback = mock(PlaybackController::class.java)
        patchProcessor = PatchProcessor(repository, playbackController = playback)
        val title = "1337"
        val actual = processAction(SavePatchAction(title))
        val expected = SavePatchResult(false, title)
        assertThat(actual).isEqualTo(expected)
        verify(playback).updateInfo(title, testDao.patch.tempo)
    }

    @Test
    fun deletePatch() = runBlocking {
        val title = testDao.patch.title
        val actual = processAction(DeletePatchAction(title))
        val expected = DeletePatchResult(title)
        processAction(ConfirmDeleteAction(title, "User"))
        assertThat(actual).isEqualTo(expected)
        assertThat(testDao.deleteTitle).isEqualTo(title)
    }

    @Test
    fun editedDraftRequiresAnExplicitDiscardEvenOnSameNameReload(): Unit = runBlocking {
        val saved = repository.unsavedPatch()
        val edited = saved.copy(tempo = atrapos.dmach.data.Tempo(if (saved.tempo.value == 137) 138 else 137))
        repository.updatePatch { edited }
        val selection = processAction(SelectPatchAction(saved.title, saved.bank))
        assertThat(selection).isEqualTo(UnsavedChangesResult(saved.title, saved.bank, saved.bank))
        assertThat(repository.unsavedPatch()).isEqualTo(edited)
        assertThat(processAction(DiscardChangesAction(saved.title, saved.bank))).isEqualTo(SelectPatchResult)
        assertThat(repository.unsavedPatch()).isEqualTo(saved)
    }

    @Test
    fun selectPatch() = runBlocking {
        val title = testDao.patch.title
        val actual = processAction(SelectPatchAction(title))
        val expected = SelectPatchResult
        assertThat(actual).isEqualTo(expected)
    }

    @Test
    fun selectingAMissingPresetReportsAnError() = runBlocking {
        val actual = processAction(SelectPatchAction("missing"))
        assertThat(actual).isInstanceOf(ErrorResult::class.java)
    }
}

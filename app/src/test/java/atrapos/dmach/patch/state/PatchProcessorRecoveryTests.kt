package atrapos.dmach.patch.state

import atrapos.dmach.data.InstrumentLfoCapacityException
import atrapos.dmach.data.InstrumentPreset
import atrapos.dmach.data.defaultPatch
import atrapos.dmach.db.InstrumentRepository
import atrapos.dmach.db.PatchDatabase
import atrapos.dmach.db.PatchDatabaseAccess
import atrapos.dmach.db.PatchRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class PatchProcessorRecoveryTests {

    @Test
    fun failedDatabaseInitializationCanBeRetriedWithoutReplacingSuccessfulConnection(): Unit = runBlocking {
        var attempts = 0
        val db = mock<PatchDatabase>()
        val connection = PatchDatabaseAccess {
            if (++attempts == 1) error("Unavailable")
            db
        }
        assertThat(runCatching { connection.await() }.isFailure).isTrue()
        repeat(2) { assertThat(connection.await()).isSameInstanceAs(db) }
        assertThat(attempts).isEqualTo(2)
    }

    @Test
    fun failedSnapshotKeepsKnownDestinationAndRetriesWithoutChangingBank(): Unit = runBlocking {
        val repository = mock<PatchRepository>()
        val working = defaultPatch()
        whenever(repository.workingPatch).thenReturn(working)
        whenever(repository.snapshotWorkingPatch()).thenThrow(IllegalStateException("Full")).thenReturn(Unit)
        val results = PatchProcessor(repository, initialBank = "Bass")(
            flowOf(LoadAction, ChangeBankFilterAction("User"), RetrySnapshotAction)
        ).toList()
        assertThat(results.first()).isEqualTo(LoadResult(working.title, "Bass", snapshotFailed = true))
        val state = results.fold(ViewState(), PatchStateReducer)
        assertThat(state.bankReady).isTrue()
        assertThat(state.bankFilter).isEqualTo("User")
        assertThat(state.snapshotFailed).isFalse()
    }

    @Test
    fun missingDraftCannotPublishAnActionableBank(): Unit = runBlocking {
        val results = PatchProcessor(mock(), initialBank = "Bass")(flowOf(LoadAction)).toList()
        val state = results.fold(ViewState(), PatchStateReducer)
        assertThat(state.loadFailed).isTrue()
        assertThat(state.bankReady).isFalse()
    }

    @Test
    fun savedInstrumentCanRetryRecallWithoutImportingAgain(): Unit = runBlocking {
        val repository = mock<PatchRepository>()
        val instruments = mock<InstrumentRepository>()
        val sound = InstrumentPreset.capture(defaultPatch(), "A", InstrumentPreset.BASS)
        val stored = sound.copy(title = "A (2)")
        val full = InstrumentLfoCapacityException(1, 0)
        whenever(instruments.importPreset(sound)).thenReturn(stored)
        whenever(instruments.find(stored.bank, stored.title)).thenReturn(stored)
        whenever(repository.recallInstrument(stored)).thenThrow(full).thenReturn(Unit)
        val results = PatchProcessor(repository, instruments = instruments)(
            flowOf(ImportInstrumentAction(sound), DismissAction, SelectPatchAction(stored.title, stored.bank))
        ).toList()
        assertThat(results.first()).isEqualTo(StoredImportIssue(stored.title, stored.bank, full))
        assertThat(results.last()).isEqualTo(SelectPatchResult)
        verify(instruments).importPreset(sound)
    }

    @Test
    fun deleteConfirmationFollowsItsPreparation(): Unit = runBlocking {
        val repository = mock<PatchRepository>()
        val working = defaultPatch()
        whenever(repository.deletePatch("Target", "Factory")).thenReturn(1)
        whenever(repository.unsavedPatch()).thenReturn(working)

        val results = PatchProcessor(repository)(
            flowOf(
                DeletePatchAction("Target", "Factory"),
                ConfirmDeleteAction("Target", "User"),
                ConfirmDeleteAction("Target", "Factory")
            )
        ).toList()

        assertThat(results).containsExactly(
            DeletePatchResult("Target", "Factory"),
            ConfirmDeleteResult(working.title)
        ).inOrder()
        verify(repository, never()).deletePatch("Target", "User")
        verify(repository).deletePatch("Target", "Factory")
    }

    @Test
    fun deletingPendingTargetCancelsOnlyTheMatchingBankAndTitle(): Unit = runBlocking {
        for ((title, bank) in listOf("B" to "Factory", "B" to "User", "D" to "Factory")) {
            val repository = mock<PatchRepository>()
            val matches = title == "B" && bank == "Factory"
            whenever(repository.selectIfClean("B", "Factory")).thenReturn("User", null)
            whenever(repository.deletePatch(title, bank)).thenReturn(1)
            whenever(repository.unsavedPatch()).thenReturn(defaultPatch().copy(title = "A", bank = "User"))
            whenever(repository.insertPatch("C", "User")).thenReturn(true)
            val processor = PatchProcessor(repository)
            val state = processor(
                flowOf(
                    SelectPatchAction("B", "Factory"),
                    SaveBeforeLoadAction("B", "Factory"),
                    DeletePatchAction(title, bank),
                    ConfirmDeleteAction(title, bank)
                )
            ).toList().fold(ViewState(), PatchStateReducer)
            assertThat(state.loadTarget).isEqualTo(if (matches) "" else "B")
            assertThat(state.pendingSaveBank).isEqualTo(if (matches) null else "User")
            val result = processor(flowOf(SavePatchAction("C", "User", beforeLoad = !matches))).toList().single()
            assertThat(result).isEqualTo(SavePatchResult(false, "C", "User"))
            verify(repository).insertPatch("C", "User")
            verify(repository, times(if (matches) 1 else 2)).selectIfClean("B", "Factory")
        }
    }

    @Test
    fun deletingActiveFactoryCancelsPendingSaveAndLoad(): Unit = runBlocking {
        val repository = mock<PatchRepository>()
        val draft = defaultPatch().copy(title = "Untitled")
        whenever(repository.selectIfClean("B", "User")).thenReturn("Factory")
        whenever(repository.draftRevision).thenReturn(7L, 8L)
        whenever(repository.deletePatch("A", "Factory")).thenReturn(1)
        whenever(repository.unsavedPatch()).thenReturn(draft)
        val processor = PatchProcessor(repository)
        val results = processor(
            flowOf(
                SelectPatchAction("B", "User"),
                SaveBeforeLoadAction("B", "User"),
                DeletePatchAction("A", "Factory"),
                ConfirmDeleteAction("A", "Factory")
            )
        ).toList()
        val state = results.fold(ViewState(), PatchStateReducer)
        assertThat(state.title).isEqualTo("Untitled")
        assertThat(state.pendingSaveBank).isNull()
        assertThat(state.loadTarget).isEmpty()
        assertThat(state.finish).isFalse()
        val lateSave = processor(flowOf(SavePatchAction("C", "Factory", beforeLoad = true))).toList()
        assertThat(lateSave.single()).isInstanceOf(ErrorResult::class.java)
        verify(repository, never()).insertPatch("C", "Factory")
        verify(repository, never()).insertPatch("C", "User")
        verify(repository, never()).selectPatch("B", "User")
    }

    @Test
    fun failedSaveDoesNotStopTheNextSave(): Unit = runBlocking {
        val repository = mock<PatchRepository>()
        val failure = IllegalStateException("Storage unavailable")
        whenever(repository.insertPatch("first")).thenThrow(failure)
        whenever(repository.insertPatch("retry")).thenReturn(true)

        val results = PatchProcessor(repository)(
            flowOf(SavePatchAction("first"), SavePatchAction("retry"))
        ).toList()

        assertThat(results).containsExactly(
            ErrorResult(failure),
            SavePatchResult(showOverwrite = false, title = "retry")
        ).inOrder()
        verify(repository).insertPatch("retry")
    }

    @Test
    fun cancellationDoesNotBecomeAnErrorOrContinueSaving(): Unit = runBlocking {
        val repository = mock<PatchRepository>()
        whenever(repository.insertPatch("cancel")).thenThrow(CancellationException("Screen closed"))

        val failure = runCatching {
            PatchProcessor(repository)(flowOf(SavePatchAction("cancel"), SavePatchAction("later"))).toList()
        }.exceptionOrNull()

        assertThat(failure).isInstanceOf(CancellationException::class.java)
        verify(repository).insertPatch("cancel")
        verify(repository, never()).insertPatch("later")
    }
}

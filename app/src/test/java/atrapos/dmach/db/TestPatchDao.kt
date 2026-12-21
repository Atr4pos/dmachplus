package atrapos.dmach.db

import atrapos.dmach.data.Patch
import atrapos.dmach.data.Position
import atrapos.dmach.data.Steps
import atrapos.dmach.data.Swing
import atrapos.dmach.data.Tempo
import atrapos.dmach.data.defaultPatch
import atrapos.dmach.db.PatchRepository.Companion.toEntity
import atrapos.dmach.machine.state.Randomizer
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow

internal suspend fun PatchRepository.acceptPatch(patch: Patch) {
    if (workingPatch == null) activePatchWithSource().first()
    updatePatch { patch }
}

internal fun Patch.withPosition(position: Position): Patch {
    val target = channels.getOrNull(selectedChannel) ?: return this
    val index = target.selectedSetting
    val original = target.settings.getOrNull(index) ?: return this
    if (original.x == position.x && original.y == position.y) return this
    val settings = target.settings.toPersistentList().set(index, original.copy(x = position.x, y = position.y))
    return copy(channels = channels.set(selectedChannel, target.copy(settings = settings)))
}

class TestPatchDao : PatchDao {
    var deleteTitle = ""

    val patch = defaultPatch().copy(
        title = "test",
        sequence = Randomizer.DEFAULT.nextSequence(),
        selectedChannel = 1,
        tempo = Tempo(123),
        swing = Swing(10),
        steps = Steps(16)
    )

    private val patches = listOf(patch, patch)

    override suspend fun findPatch(title: String, bank: String): PatchEntity? =
        if (title == "init" && bank == PatchBank.USER) {
            defaultPatch().toEntity(title, bank).copy(active = false)
        } else {
            patches.firstOrNull { it.title == title && it.bank == bank }?.toEntity(title, bank)
        }

    override suspend fun count(): Int = patches.size

    override suspend fun hasPatch(title: String, bank: String): Boolean = findPatch(title, bank) != null

    override suspend fun getFactorySavedOrders(): List<PatchSavedOrder> =
        patches.filter { it.bank == PatchBank.FACTORY }.map {
            PatchSavedOrder(it.title, it.toEntity(it.title).savedOrder)
        }

    override suspend fun nextSavedOrder(): Long = 1

    override suspend fun getActivePatch(): PatchEntity = patch.toEntity(patch.title)

    override suspend fun hasActivePatch(): Boolean = true

    override fun observeActivePatchExists(): Flow<Boolean> = flow { emit(true) }

    override fun getPresetEntries(): Flow<List<PatchMetadata>> = flow {
        emit(patches.map { PatchMetadata(it.title, it.bank, it.swing.value, it.tempo.value, it.steps.value) })
    }

    override suspend fun getPatchPerformances(): List<PatchPerformance> = patches.mapIndexed { index, patch ->
        PatchPerformance(index + 1, patch.toEntity(patch.title).performance)
    }

    override suspend fun updatePerformance(id: Int, performance: String) = Unit

    override suspend fun deletePatch(title: String, bank: String): Int {
        deleteTitle = title
        return 1
    }

    override suspend fun deleteFactoryPatches() = Unit

    override suspend fun insertFactoryPatches(patches: List<PatchEntity>) = Unit

    override suspend fun internalResetActive() = Unit

    override suspend fun internalSetActive(title: String, bank: String): Int = 1

    override suspend fun internalInsertPatch(patch: PatchEntity): Long = 1

    override suspend fun internalReplacePatch(patch: PatchEntity): Long = 1
}

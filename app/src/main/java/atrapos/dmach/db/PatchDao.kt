package atrapos.dmach.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface PatchDao {

    @Query("SELECT * FROM patch WHERE title = :title AND bank = :bank LIMIT 1")
    suspend fun findPatch(title: String, bank: String): PatchEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM patch WHERE title = :title AND bank = :bank)")
    suspend fun hasPatch(title: String, bank: String): Boolean

    @Query("SELECT COUNT(*) FROM patch")
    suspend fun count(): Int

    @Query("SELECT * FROM patch WHERE active = 1 LIMIT 1")
    suspend fun getActivePatch(): PatchEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM patch WHERE active = 1)")
    suspend fun hasActivePatch(): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM patch WHERE active = 1)")
    fun observeActivePatchExists(): Flow<Boolean>

    @Query("SELECT title, bank, swing, tempo, steps FROM patch ORDER BY savedOrder DESC, title")
    fun getPresetEntries(): Flow<List<PatchMetadata>>

    @Query("SELECT _id AS id, performance FROM patch")
    suspend fun getPatchPerformances(): List<PatchPerformance>

    @Query("UPDATE patch SET performance = :performance WHERE _id = :id")
    suspend fun updatePerformance(id: Int, performance: String)

    @Query("SELECT title, savedOrder FROM patch WHERE bank = 'Factory'")
    suspend fun getFactorySavedOrders(): List<PatchSavedOrder>

    @Query("SELECT COALESCE(MAX(savedOrder), 0) + 1 FROM patch")
    suspend fun nextSavedOrder(): Long

    @Query("DELETE FROM patch WHERE title = :title AND bank = :bank")
    suspend fun deletePatch(title: String, bank: String): Int

    @Transaction
    suspend fun deletePatchWithFallback(title: String, bank: String): Int {
        if (bank == PatchBank.USER && (title == "init" || title == "Untitled")) return 0
        val patch = findPatch(title, bank) ?: return 0
        if (patch.active) {
            check(findPatch("init", PatchBank.USER) != null) { "Missing init fallback" }
        }
        val deleted = deletePatch(title, bank)
        if (deleted > 0 && patch.active) {
            internalResetActive()
            check(internalSetActive("init", PatchBank.USER) > 0) { "Unable to select init fallback" }
        }
        return deleted
    }

    @Query("DELETE FROM patch WHERE bank = 'Factory'")
    suspend fun deleteFactoryPatches()

    @Query("UPDATE patch SET active = 0 WHERE active = 1")
    suspend fun internalResetActive()

    @Query("UPDATE patch SET active = 1 WHERE title = :title AND bank = :bank")
    suspend fun internalSetActive(title: String, bank: String): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun internalInsertPatch(patch: PatchEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun internalReplacePatch(patch: PatchEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFactoryPatches(patches: List<PatchEntity>)

    @Transaction
    suspend fun replaceFactoryPatches(patches: List<PatchEntity>) {
        val savedOrders = getFactorySavedOrders().associate { it.title to it.savedOrder }
        deleteFactoryPatches()
        insertFactoryPatches(patches.map { it.copy(savedOrder = maxOf(it.savedOrder, savedOrders[it.title] ?: 0L)) })
    }

    @Transaction
    suspend fun importPatch(patch: PatchEntity): String {
        var title = patch.title
        var suffix = 2
        while (hasPatch(title, patch.bank)) {
            title = suffixedPresetTitle(patch.title, suffix++)
        }
        check(internalInsertPatch(patch.copy(title = title)) > 0)
        return title
    }

    @Transaction
    suspend fun selectPatch(title: String, bank: String): Int {
        internalResetActive()
        return internalSetActive(title, bank)
    }

    @Transaction
    suspend fun insertPatch(patch: PatchEntity): PatchEntity {
        internalResetActive()
        val row = patch.copy(savedOrder = nextSavedOrder())
        return row.withRowId(internalInsertPatch(row))
    }

    @Transaction
    suspend fun replacePatch(patch: PatchEntity): PatchEntity {
        internalResetActive()
        val row = patch.copy(savedOrder = nextSavedOrder())
        return row.withRowId(internalReplacePatch(row))
    }
}

private fun PatchEntity.withRowId(rowId: Long): PatchEntity {
    check(rowId in 1L..Int.MAX_VALUE.toLong())
    return copy(id = rowId.toInt())
}

internal fun suffixedPresetTitle(title: String, suffix: Int): String {
    val ending = " ($suffix)"
    return truncatePresetTitle(title, 50 - ending.length) + ending
}

internal fun truncatePresetTitle(title: String, limit: Int = 50): String {
    val end = when {
        title.length <= limit -> title.length
        Character.isSurrogatePair(title[limit - 1], title[limit]) -> limit - 1
        else -> limit
    }
    return title.substring(0, end)
}

data class PatchSavedOrder(
    val title: String,
    val savedOrder: Long
)

data class PatchPerformance(
    val id: Int,
    val performance: String
)

data class PatchMetadata(
    val title: String,
    val bank: String,
    val swing: Int,
    val tempo: Int,
    val steps: Int
)

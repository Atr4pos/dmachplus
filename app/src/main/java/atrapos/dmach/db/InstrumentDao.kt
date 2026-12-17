package atrapos.dmach.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface InstrumentDao {
    @Query("SELECT * FROM instrument WHERE bank = :bank ORDER BY savedOrder DESC, title")
    fun observeBank(bank: String): Flow<List<InstrumentEntity>>

    @Query("SELECT * FROM instrument WHERE bank = :bank AND title = :title")
    suspend fun find(bank: String, title: String): InstrumentEntity?

    @Query("SELECT COALESCE(MAX(savedOrder), 0) + 1 FROM instrument")
    suspend fun nextSavedOrder(): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(entity: InstrumentEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun replace(entity: InstrumentEntity)

    @Transaction
    suspend fun save(entity: InstrumentEntity, overwrite: Boolean): Boolean {
        val ordered = entity.copy(savedOrder = nextSavedOrder())
        return if (overwrite) {
            replace(ordered)
            true
        } else {
            insert(ordered) != -1L
        }
    }

    @Transaction
    suspend fun importPreset(entity: InstrumentEntity): String {
        val ordered = entity.copy(savedOrder = nextSavedOrder())
        var candidate = ordered
        var suffix = 2
        while (insert(candidate) == -1L) {
            candidate = ordered.copy(title = suffixedPresetTitle(entity.title, suffix++))
        }
        return candidate.title
    }

    @Query("DELETE FROM instrument WHERE bank = :bank AND title = :title")
    suspend fun delete(bank: String, title: String): Int
}

package atrapos.dmach.db

import androidx.room.Entity
import kotlinx.serialization.Serializable

@Serializable
@Entity(tableName = "instrument", primaryKeys = ["bank", "title"])
data class InstrumentEntity(
    val bank: String,
    val title: String,
    val data: String,
    val savedOrder: Long
)

package atrapos.dmach.db

import atrapos.dmach.data.InstrumentPreset
import atrapos.dmach.patch.PresetEntry
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@Singleton
class InstrumentRepository private constructor(
    private val dao: suspend () -> InstrumentDao
) {
    @Inject
    constructor(database: PatchDatabaseAccess) : this({ database.await().instrumentDao() })

    internal constructor(database: PatchDatabase) : this({ database.instrumentDao() })

    fun entries(bank: String) = flow {
        var previous = emptyMap<InstrumentEntity, PresetEntry>()
        dao().observeBank(bank).distinctUntilChanged().collect { rows ->
            val current = rows.associateWith { row -> previous[row] ?: browserEntry(row) }
            previous = current
            emit(current.values.toList())
        }
    }.flowOn(Dispatchers.Default)

    private fun browserEntry(row: InstrumentEntity): PresetEntry = try {
        PresetEntry.fromInstrument(decode(row))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: RuntimeException) {
        PresetEntry(row.title, row.bank, unreadable = true)
    }

    suspend fun find(bank: String, title: String): InstrumentPreset =
        decode(checkNotNull(dao().find(bank, title)) { "Preset not found: $bank/$title" })

    suspend fun save(preset: InstrumentPreset, overwrite: Boolean = false): Boolean =
        dao().save(encode(preset), overwrite)

    private fun encode(preset: InstrumentPreset): InstrumentEntity = InstrumentEntity(
        preset.bank,
        preset.title,
        JsonObject(
            Json.encodeToJsonElement(InstrumentPreset.serializer(), preset).jsonObject.filterKeys {
                it != "bank" && it != "title"
            } + ("version" to JsonPrimitive(1))
        ).toString(),
        0
    )

    suspend fun importPreset(preset: InstrumentPreset): InstrumentPreset =
        preset.copy(title = dao().importPreset(encode(preset)))

    suspend fun delete(bank: String, title: String): Int = dao().delete(bank, title)

    private fun decode(row: InstrumentEntity): InstrumentPreset {
        val data = Json.parseToJsonElement(row.data).jsonObject
        require(data["version"]?.jsonPrimitive?.int == 1)
        return Json.decodeFromJsonElement(
            InstrumentPreset.serializer(),
            JsonObject(
                data.filterKeys { it != "version" } + mapOf(
                    "bank" to JsonPrimitive(row.bank),
                    "title" to JsonPrimitive(row.title)
                )
            )
        ).withMergedReverbSend()
    }
}

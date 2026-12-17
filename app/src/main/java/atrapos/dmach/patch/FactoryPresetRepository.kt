package atrapos.dmach.patch

import android.content.Context
import atrapos.dmach.BuildConfig
import atrapos.dmach.db.PatchBank
import atrapos.dmach.db.PatchEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Singleton
class FactoryPresetRepository @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    val sourceVersion: String = BuildConfig.FACTORY_PRESETS_SHA256

    fun factoryEntities(): List<PatchEntity> {
        val database = context.assets.open("main-presets.json").bufferedReader().use {
            Json.decodeFromString<FactoryPresetDatabase>(it.readText())
        }
        return database.presets.map { preset ->
            PatchEntity(
                null, preset.title, preset.sequence, preset.muted, preset.channels,
                preset.selected, preset.tempo, preset.swing, preset.steps, false, PatchBank.FACTORY, preset.effects,
                preset.savedOrder, preset.performance
            )
        }
    }

    @Serializable
    private data class FactoryPresetDatabase(
        val presets: List<FactoryPreset>
    )

    @Serializable
    private data class FactoryPreset(
        val title: String,
        val sequence: String,
        val muted: String,
        val channels: String,
        val selected: Int,
        val tempo: Int,
        val swing: Int,
        val steps: Int,
        val effects: String = "{}",
        val savedOrder: Long = 0,
        val performance: String = "{}"
    )
}

package atrapos.dmach.db

import android.annotation.SuppressLint
import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import atrapos.dmach.data.Channel
import atrapos.dmach.data.Performance
import atrapos.dmach.data.defaultPatch
import atrapos.dmach.db.PatchRepository.Companion.toEntity
import atrapos.dmach.patch.FactoryPresetRepository
import atrapos.dmach.util.StartupDiagnostics
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.serialization.json.Json

// Share each initialization attempt, but never keep a permanently failed Deferred.
class PatchDatabaseAccess(
    private val initialize: suspend () -> PatchDatabase
) {
    private val scope = CoroutineScope(SupervisorJob() + IO)
    private var current: Deferred<PatchDatabase>? = scope.async { initialize() }

    suspend fun await(): PatchDatabase {
        val attempt = synchronized(this) {
            current ?: scope.async { initialize() }.also { current = it }
        }
        try {
            return attempt.await()
        } catch (failure: Exception) {
            synchronized(this) {
                if (current === attempt && attempt.isCancelled) current = null
            }
            throw failure
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
object DbModule {
    // Known incremental Factory updates preserve existing rows and selection.
    private const val BEFORE_MIX = "d9c8f144b534a640b04e94b7f40f1ae7684bce533e91bae6de91d3046ca5a7b5"
    private const val CENTERED_MIX = "76bfb5d267971fdefd4fabaee306b7d71d683ebbf9fdb3e7f4e4975f53fbdffd"
    private const val WITH_CODEX_MAX = "266a965bf8e96d9f96003c4101a8544b933d88cc5760a34f52ab469be58acb4c"

    private const val CODEX_MAX_052 = "b47a42c1288443709a5ffe3fb68705ed12a9e544c5506e5c4db2994a5258c07a"

    private suspend fun centerFactoryMix(dao: PatchDao) {
        val titles = listOf(
            "Order Up by Yakumo",
            "Stairwell",
            "cookie cutter",
            "oldTek",
            "cheeky bongo",
            "dish washer tribe",
            "noisy break",
            "aphex"
        )
        for (title in titles) {
            val row = dao.findPatch(title, PatchBank.FACTORY) ?: continue
            val channels = Json.decodeFromString<List<Channel>>(row.channels)
            val updated = channels.map { channel ->
                if (channel.name != "cb") return@map channel
                channel.copy(
                    settings = channel.settings.map {
                        if (it.hIndex == 6) it.copy(x = .5f) else it
                    }
                )
            }
            if (updated != channels) dao.internalReplacePatch(row.copy(channels = Json.encodeToString(updated)))
        }
    }

    @Provides
    @Singleton
    fun providePatchDatabase(@ApplicationContext context: Context): PatchDatabaseAccess =
        PatchDatabaseAccess { createPatchDatabase(context, PatchDatabase.NAME) }

    internal suspend fun createPatchDatabase(context: Context, databaseName: String): PatchDatabase {
        StartupDiagnostics.event("database.initialize.begin")
        val newDatabase = !context.getDatabasePath(databaseName).exists()
        val db = Room
            .databaseBuilder(context, PatchDatabase::class.java, databaseName)
            .addMigrations(
                PatchDatabase.MIGRATION_2_3,
                PatchDatabase.MIGRATION_3_4,
                PatchDatabase.MIGRATION_4_5,
                PatchDatabase.MIGRATION_5_6,
                PatchDatabase.MIGRATION_6_7,
                PatchDatabase.MIGRATION_7_8,
                PatchDatabase.MIGRATION_8_9,
                PatchDatabase.MIGRATION_9_10
            )
            .build()

        try {
            val dao = db.patchDao()
            val factoryPresets = FactoryPresetRepository(context)
            val factoryDatabaseVersion = context.getSharedPreferences("factory_presets", Context.MODE_PRIVATE)
            val sourceKey = if (databaseName == PatchDatabase.NAME) "source_version" else "source_version_$databaseName"
            val instrumentsSeededKey = "instrument_presets_037_$databaseName"
            if (newDatabase || !factoryDatabaseVersion.getBoolean(instrumentsSeededKey, false)) {
                val rows = context.assets.open("instrument-presets-037.json").bufferedReader().use {
                    Json.decodeFromString<List<InstrumentEntity>>(it.readText())
                }
                db.withTransaction {
                    val instruments = db.instrumentDao()
                    rows.forEach { instruments.insert(it) }
                }
                @SuppressLint("UseKtx")
                check(factoryDatabaseVersion.edit().putBoolean(instrumentsSeededKey, true).commit())
            }
            val factoryRefreshed = db.withTransaction {
                val empty = dao.count() == 0
                val existing = dao.findPatch("init", PatchBank.USER)
                val initial = defaultPatch().toEntity("init", PatchBank.USER).copy(
                    id = existing?.id,
                    active = existing?.active ?: false
                )
                if (existing != initial) {
                    dao.internalReplacePatch(initial)
                    dao.selectPatch("init", PatchBank.USER)
                }
                val previous = factoryDatabaseVersion.getString(sourceKey, null)
                val refresh = empty || previous != factoryPresets.sourceVersion
                // 0.52 only changes the bundled Stress Codex Max performance.
                // Keep the installed version of that sound and all other local edits.
                val compatible = when (factoryPresets.sourceVersion) {
                    WITH_CODEX_MAX -> previous == BEFORE_MIX || previous == CENTERED_MIX
                    CODEX_MAX_052 -> previous == BEFORE_MIX || previous == CENTERED_MIX || previous == WITH_CODEX_MAX
                    else -> false
                }
                val incremental = !empty && refresh && compatible
                if (incremental) {
                    if (previous == BEFORE_MIX) centerFactoryMix(dao)
                    val title = "Stress Codex Max"
                    if (!dao.hasPatch(title, PatchBank.FACTORY)) {
                        dao.internalInsertPatch(factoryPresets.factoryEntities().single { it.title == title })
                    }
                } else if (refresh) {
                    dao.replaceFactoryPatches(factoryPresets.factoryEntities())
                    dao.selectPatch("init", PatchBank.USER)
                }
                // Keep the conversion receipt in the same database transaction as its rows.
                val sql = db.openHelper.writableDatabase
                val converted = sql.query(
                    "SELECT 1 FROM sqlite_master WHERE type='table' AND name='performance_normalized_v1'"
                ).use { it.moveToFirst() }
                if ((refresh && !incremental) || !converted) {
                    dao.getPatchPerformances().forEach { row ->
                        val expanded = Json.encodeToString(
                            Performance.serializer(),
                            Json.decodeFromString<Performance>(row.performance)
                        )
                        if (expanded != row.performance) dao.updatePerformance(row.id, expanded)
                    }
                    sql.execSQL("CREATE TABLE IF NOT EXISTS performance_normalized_v1 (version INTEGER)")
                }
                refresh
            }
            if (factoryRefreshed) {
                // KTX edit returns Unit; preserve the checked synchronous persistence result.
                @SuppressLint("UseKtx")
                val committed = factoryDatabaseVersion.edit()
                    .putString(sourceKey, factoryPresets.sourceVersion).commit()
                check(committed)
            }
        } catch (failure: Throwable) {
            db.close()
            throw failure
        }

        StartupDiagnostics.event("database.initialize.end")
        return db
    }

    @Provides
    @Singleton
    fun providePatchRepository(
        patchDatabase: PatchDatabaseAccess
    ): PatchRepository = PatchRepository { patchDatabase.await().patchDao() }
}

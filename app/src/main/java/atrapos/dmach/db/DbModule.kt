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
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json

// The machine and the restored preset browser can both be waiting for their first draft.
@Singleton
class PresetRecovery @Inject constructor() {
    internal class Request(
        val presets: List<PatchMetadata>
    ) {
        val selection = CompletableDeferred<PatchMetadata>()
    }

    private val pending = MutableStateFlow<Request?>(null)
    internal val request = pending.asStateFlow()

    internal suspend fun choose(presets: List<PatchMetadata>): PatchMetadata {
        check(presets.isNotEmpty())
        val prompt = Request(presets)
        pending.value = prompt
        return try {
            prompt.selection.await()
        } finally {
            pending.value = null
        }
    }
}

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

    private const val WITH_PLUCKS_1 = "d13b174ebef87a8f7ad017051880fa6cec1a9c6d3eab57c389b19474e0e93df3"

    private const val FACTORY_30140 = "d601d442eea65ba9fa94541f81c4121303aa5c224f8a76e39accd0ba3bccad5d"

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
    fun providePatchDatabase(
        @ApplicationContext context: Context,
        recovery: PresetRecovery
    ): PatchDatabaseAccess = PatchDatabaseAccess { createPatchDatabase(context, PatchDatabase.NAME, recovery) }

    internal suspend fun createPatchDatabase(
        context: Context,
        databaseName: String,
        recovery: PresetRecovery = PresetRecovery()
    ): PatchDatabase {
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
            var missingFallback: PatchEntity? = null
            val factoryRefreshed = db.withTransaction {
                val empty = dao.count() == 0
                val existing = dao.findPatch("init", PatchBank.USER)
                val noSelection = !empty && existing?.active != true && !dao.hasActivePatch()
                val defaults = defaultPatch()
                val initial = defaults.toEntity("init", PatchBank.USER).copy(
                    id = existing?.id,
                    active = existing?.active ?: false
                )
                if (noSelection) {
                    if (existing != null) {
                        check(dao.internalSetActive("init", PatchBank.USER) == 1)
                    } else {
                        missingFallback = initial
                    }
                } else if (existing != initial) {
                    // A storage-only BASS revision must not change the active sound.
                    val sameSound = existing != null &&
                        existing.copy(performance = initial.performance) == initial &&
                        runCatching {
                            val saved = Json.decodeFromString<Performance>(existing.performance)
                            // Upgrading bundled Init's band rule must not select it over a user's active sound.
                            val bands = defaults.performance.bass.independentBands
                            saved.copy(bass = saved.bass.copy(independentBands = bands))
                        }.getOrNull() == defaults.performance
                    dao.internalReplacePatch(initial)
                    if (!sameSound && existing != null) dao.selectPatch("init", PatchBank.USER)
                }
                val previous = factoryDatabaseVersion.getString(sourceKey, null)
                val refresh = empty || previous != factoryPresets.sourceVersion
                // 0.52 only changes the bundled Stress Codex Max performance.
                // Keep the installed version of that sound and all other local edits.
                val compatible = when (factoryPresets.sourceVersion) {
                    WITH_CODEX_MAX -> previous == BEFORE_MIX || previous == CENTERED_MIX
                    CODEX_MAX_052 -> previous == BEFORE_MIX || previous == CENTERED_MIX || previous == WITH_CODEX_MAX
                    WITH_PLUCKS_1 -> previous in setOf(BEFORE_MIX, CENTERED_MIX, WITH_CODEX_MAX, CODEX_MAX_052)
                    FACTORY_30140 -> previous in setOf(
                        BEFORE_MIX,
                        CENTERED_MIX,
                        WITH_CODEX_MAX,
                        CODEX_MAX_052,
                        WITH_PLUCKS_1
                    )
                    else -> false
                }
                val incremental = !empty && refresh && compatible
                if (incremental) {
                    if (previous == BEFORE_MIX) centerFactoryMix(dao)
                    val additions = buildList {
                        if (previous != WITH_PLUCKS_1) {
                            if (previous != CODEX_MAX_052) add("Stress Codex Max")
                            if (factoryPresets.sourceVersion in setOf(WITH_PLUCKS_1, FACTORY_30140)) add("Plucks 1")
                        }
                        if (factoryPresets.sourceVersion == FACTORY_30140) {
                            add("Plucks 2")
                            add("Plucks 5")
                            add("cow bella 3")
                            add("Jillas roat")
                            add("Jillas roat2")
                            add("Jillas roat3")
                            add("Jillas roat4")
                        }
                    }
                    val bundled by lazy { factoryPresets.factoryEntities() }
                    for (title in additions) {
                        if (!dao.hasPatch(title, PatchBank.FACTORY)) {
                            dao.internalInsertPatch(bundled.single { it.title == title })
                        }
                    }
                } else if (refresh) {
                    dao.replaceFactoryPatches(factoryPresets.factoryEntities())
                    if (!noSelection) dao.selectPatch("init", PatchBank.USER)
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
            missingFallback?.let { fallback ->
                // Never hold a transaction while waiting for the owner. If interrupted,
                // leave recovery pending on the next launch instead of choosing a new init.
                val choice = recovery.choose(dao.getPresetEntries().first())
                db.withTransaction {
                    if (!dao.hasActivePatch()) check(dao.internalSetActive(choice.title, choice.bank) == 1)
                    if (!dao.hasPatch("init", PatchBank.USER)) dao.internalInsertPatch(fallback)
                }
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

package atrapos.dmach.db

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import atrapos.dmach.BuildConfig
import atrapos.dmach.data.Channel
import atrapos.dmach.data.ModulationRoute
import atrapos.dmach.data.Performance
import atrapos.dmach.data.SharedLfo
import atrapos.dmach.data.Tempo
import atrapos.dmach.data.defaultPatch
import atrapos.dmach.db.PatchRepository.Companion.toEntity
import atrapos.dmach.db.PatchRepository.Companion.toPatch
import atrapos.dmach.patch.PatchFiles
import atrapos.dmach.patch.PresetDocument
import com.google.common.truth.Truth.assertThat
import java.security.MessageDigest
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [Build.VERSION_CODES.P])
class StartupInitializationTests {
    @Test
    fun missingSelectionReusesExistingInitAndReleasesFirstLoadAndDraft(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "missing-selection.db"
        var db = DbModule.createPatchDatabase(context, name)
        try {
            val dao = db.patchDao()
            val init = checkNotNull(dao.getActivePatch())
            val other = checkNotNull(dao.findPatch("Plucks 1", PatchBank.FACTORY))
            val count = dao.count()
            dao.internalResetActive()
            db.close()
            db = withTimeout(10000) { DbModule.createPatchDatabase(context, name) }
            val opened = db.patchDao()
            assertThat(opened.getActivePatch()).isEqualTo(init)
            assertThat(opened.findPatch(other.title, other.bank)).isEqualTo(other)
            assertThat(opened.count()).isEqualTo(count)
            val repository = PatchRepository(opened)
            withTimeout(5000) {
                val draft = async { repository.unsavedPatch() }
                assertThat(repository.activePatchWithSource().first().first).isEqualTo(init.toPatch())
                assertThat(draft.await()).isEqualTo(init.toPatch())
            }
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun missingSelectionAndInitWaitForAnExistingPresetAndKeepTheChoice(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "missing-init.db"
        var db = DbModule.createPatchDatabase(context, name)
        try {
            val dao = db.patchDao()
            val original = checkNotNull(dao.getActivePatch())
            val chosen = original.copy(id = null, title = "Plucks 1", tempo = 137, active = false)
            dao.internalInsertPatch(chosen)
            val stored = checkNotNull(dao.findPatch(chosen.title, chosen.bank))
            val count = dao.count()
            dao.deletePatch("init", PatchBank.USER)
            db.close()
            val recovery = PresetRecovery()
            db = withTimeout(10000) {
                val opening = async { DbModule.createPatchDatabase(context, name, recovery) }
                val prompt = recovery.request.filterNotNull().first()
                assertThat(prompt.presets.any { it.title == "init" && it.bank == PatchBank.USER }).isFalse()
                val selected = prompt.presets.single { it.title == chosen.title && it.bank == chosen.bank }
                assertThat(opening.isCompleted).isFalse()
                prompt.selection.complete(selected)
                opening.await()
            }
            assertThat(recovery.request.value).isNull()
            assertThat(db.patchDao().getActivePatch()).isEqualTo(stored.copy(active = true))
            assertThat(db.patchDao().count()).isEqualTo(count)
            assertThat(db.patchDao().findPatch("init", PatchBank.USER)?.active).isFalse()
            db.patchDao().deletePatch("init", PatchBank.USER)
            db.close()
            db = withTimeout(10000) { DbModule.createPatchDatabase(context, name) }
            assertThat(db.patchDao().getActivePatch()).isEqualTo(stored.copy(active = true))
            assertThat(db.patchDao().findPatch("init", PatchBank.USER)?.active).isFalse()
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun saveAndObserveDecodeCounts(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, PatchDatabase::class.java).allowMainThreadQueries().build()
        try {
            val dao = db.patchDao()
            dao.insertPatch(defaultPatch().toEntity("Original"))
            var decodes = 0
            val repository = PatchRepository(decode = {
                decodes++
                toPatch()
            }) { dao }
            repository.activePatchWithSource().first()
            decodes = 0
            assertThat(repository.insertPatch("Copy")).isTrue()
            repository.updatePatch { it.copy(tempo = Tempo(137)) }
            assertThat(repository.activePatchWithSource().first().first.tempo).isEqualTo(Tempo(137))
            val insert = decodes
            decodes = 0
            assertThat(repository.replacePatch("Copy", PatchBank.USER)).isGreaterThan(0L)
            repository.activePatchWithSource().first()
            val overwrite = decodes
            decodes = 0
            assertThat(repository.insertPatch("Copy")).isFalse()
            repository.activePatchWithSource().first()
            val failure = decodes
            decodes = 0
            val saved = checkNotNull(dao.getActivePatch())
            dao.internalReplacePatch(saved.copy(tempo = 139))
            assertThat(repository.activePatchWithSource().first().first.tempo).isEqualTo(Tempo(139))
            val changed = decodes
            assertThat(listOf(insert, overwrite, failure, changed)).containsExactly(1, 1, 0, 1).inOrder()
            decodes = 0
            val later = checkNotNull(dao.getActivePatch()).copy(savedOrder = saved.savedOrder + 1)
            dao.internalReplacePatch(later)
            repository.activePatchWithSource().first()
            dao.internalReplacePatch(later.copy(id = null))
            repository.activePatchWithSource().first()
            assertThat(decodes).isEqualTo(2)
        } finally {
            db.close()
        }
    }

    @Test
    fun factoryRefreshIsIsolatedByDatabase(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("factory_presets", Context.MODE_PRIVATE)
        val names = listOf("first-test.db", "second-test.db")
        val mainVersion = prefs.getString("source_version", null)
        try {
            for ((first, second) in listOf(names, names.reversed())) {
                context.deleteDatabase(first)
                context.deleteDatabase(second)
                DbModule.createPatchDatabase(context, first).close()
                val current = checkNotNull(prefs.getString("source_version_$first", null))
                prefs.edit().putString("source_version_$first", "outdated").apply()
                DbModule.createPatchDatabase(context, second).close()
                assertThat(prefs.getString("source_version_$first", null)).isEqualTo("outdated")
                assertThat(prefs.getString("source_version_$second", null)).isEqualTo(current)
                DbModule.createPatchDatabase(context, first).close()
                assertThat(prefs.getString("source_version_$first", null)).isEqualTo(current)
                assertThat(prefs.getString("source_version", null)).isEqualTo(mainVersion)
            }
        } finally {
            names.forEach { context.deleteDatabase(it) }
        }
    }

    @Test
    fun codexMaxUpgradePreservesEditsAndRoundTripsAsUserPreset(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "factory-codex-max.db"
        val title = "Stress Codex Max"
        var db = DbModule.createPatchDatabase(context, name)
        try {
            val dao = db.patchDao()
            val source = checkNotNull(dao.findPatch("Loud Stress Max", PatchBank.FACTORY))
            val edited = source.copy(tempo = 111)
            val lfos = listOf(
                SharedLfo(routes = listOf(ModulationRoute(6, 21, .34f, 0))),
                SharedLfo(routes = listOf(ModulationRoute(7, 37, .34f, 0))),
                SharedLfo(),
                SharedLfo()
            )
            val performance = Json.decodeFromString<Performance>(source.performance).copy(lfos = lfos)
            val seed = source.copy(id = null, title = title, performance = Json.encodeToString(performance))
            dao.internalReplacePatch(edited)
            dao.selectPatch(edited.title, PatchBank.FACTORY)
            dao.internalInsertPatch(seed.copy(id = null, bank = PatchBank.USER, tempo = 99))
            assertThat(dao.hasPatch(title, PatchBank.FACTORY)).isFalse()
            db.close()
            context.getSharedPreferences("factory_presets", Context.MODE_PRIVATE).edit()
                .putString("source_version_$name", "76bfb5d267971fdefd4fabaee306b7d71d683ebbf9fdb3e7f4e4975f53fbdffd")
                .commit()
            db = DbModule.createPatchDatabase(context, name)
            val updated = db.patchDao()
            assertThat(updated.getActivePatch()).isEqualTo(edited.copy(active = true))
            assertThat(updated.findPatch(title, PatchBank.USER)?.tempo).isEqualTo(99)
            assertThat(updated.hasPatch(title, PatchBank.FACTORY)).isFalse()
            val patch = checkNotNull(updated.findPatch(title, PatchBank.USER)).toPatch()
            assertThat(patch).isEqualTo(seed.copy(bank = PatchBank.USER, tempo = 99).toPatch())
            val files = PatchFiles(context)
            val snapshot = files.snapshot(patch)
            val imported = (files.readDocument(Uri.fromFile(snapshot)) as PresetDocument.Complete).patch
            assertThat(imported).isEqualTo(patch.copy(bank = PatchBank.USER))
            val routes = imported.performance.lfos.filter { it.enabled }.map { it.routes.single() }
            assertThat(routes.map { it.channel to it.parameter }).containsExactly(6 to 21, 7 to 37).inOrder()
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun plucksUpgradeKeepsLocalSoundAndSelectionAcrossBassFormatChange(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "factory-plucks.db"
        context.deleteDatabase(name)
        var db = DbModule.createPatchDatabase(context, name)
        try {
            val dao = db.patchDao()
            val init = checkNotNull(dao.findPatch("init", PatchBank.USER))
            val old = init.performance.replace("\"revision\":4", "\"revision\":3")
            assertThat(old).isNotEqualTo(init.performance)
            dao.internalReplacePatch(init.copy(performance = old))
            val edited = checkNotNull(dao.findPatch("Plucks 1", PatchBank.FACTORY)).copy(tempo = 111)
            dao.internalReplacePatch(edited)
            dao.selectPatch(edited.title, PatchBank.FACTORY)
            db.close()
            context.getSharedPreferences("factory_presets", Context.MODE_PRIVATE).edit()
                .putString("source_version_$name", "b47a42c1288443709a5ffe3fb68705ed12a9e544c5506e5c4db2994a5258c07a")
                .commit()
            db = DbModule.createPatchDatabase(context, name)
            assertThat(db.patchDao().getActivePatch()).isEqualTo(edited.copy(active = true))
            assertThat(db.patchDao().findPatch("init", PatchBank.USER)?.performance).isEqualTo(init.performance)
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun upgradeFrom30139AddsOnlyMissingSoundsAndKeepsSelection(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "factory-30139.db"
        context.deleteDatabase(name)
        var db = DbModule.createPatchDatabase(context, name)
        try {
            val dao = db.patchDao()
            val init = checkNotNull(dao.findPatch("init", PatchBank.USER))
            val old = init.performance.replace(",\"independentBands\":true", "")
            assertThat(old).isNotEqualTo(init.performance)
            dao.internalReplacePatch(init.copy(performance = old))
            val saved = checkNotNull(dao.findPatch("Plucks 5", PatchBank.FACTORY)).copy(tempo = 111)
            dao.internalReplacePatch(saved)
            dao.selectPatch(saved.title, PatchBank.FACTORY)
            dao.deletePatch("Plucks 2", PatchBank.FACTORY)
            db.close()
            context.getSharedPreferences("factory_presets", Context.MODE_PRIVATE).edit()
                .putString("source_version_$name", "d13b174ebef87a8f7ad017051880fa6cec1a9c6d3eab57c389b19474e0e93df3")
                .commit()
            db = DbModule.createPatchDatabase(context, name)
            assertThat(db.patchDao().getActivePatch()).isEqualTo(saved.copy(active = true))
            assertThat(db.patchDao().hasPatch("Plucks 2", PatchBank.FACTORY)).isTrue()
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun upgradeFrom30171KeepsEditedSelectionSaveOrderAndDeletions(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "factory-30171.db"
        context.deleteDatabase(name)
        var db = DbModule.createPatchDatabase(context, name)
        try {
            val dao = db.patchDao()
            val saved = checkNotNull(dao.findPatch("Plucks 5", PatchBank.FACTORY)).copy(tempo = 111, savedOrder = 99L)
            dao.internalReplacePatch(saved)
            dao.selectPatch(saved.title, saved.bank)
            dao.deletePatch("Plucks 2", PatchBank.FACTORY)
            val entries = dao.getPresetEntries().first()
            db.close()
            val prefs = context.getSharedPreferences("factory_presets", Context.MODE_PRIVATE)
            prefs.edit()
                .putString("source_version_$name", "d601d442eea65ba9fa94541f81c4121303aa5c224f8a76e39accd0ba3bccad5d")
                .commit()
            db = DbModule.createPatchDatabase(context, name)
            assertThat(db.patchDao().getActivePatch()).isEqualTo(saved.copy(active = true))
            assertThat(db.patchDao().getPresetEntries().first()).isEqualTo(entries)
            assertThat(prefs.getString("source_version_$name", null)).isEqualTo(BuildConfig.FACTORY_PRESETS_SHA256)
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun upgradeFrom30127RetainsEditedFactorySoundAndSelection(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "factory-30127.db"
        context.deleteDatabase(name)
        var db = DbModule.createPatchDatabase(context, name)
        try {
            val dao = db.patchDao()
            val title = "Stress Codex Max"
            val legacy = checkNotNull(dao.findPatch("Loud Stress Max", PatchBank.FACTORY))
            dao.internalInsertPatch(legacy.copy(id = null, title = title))
            val saved = checkNotNull(dao.findPatch(title, PatchBank.FACTORY)).copy(tempo = 111)
            dao.internalReplacePatch(saved)
            dao.selectPatch(title, PatchBank.FACTORY)
            db.close()
            val prefs = context.getSharedPreferences("factory_presets", Context.MODE_PRIVATE)
            prefs.edit()
                .putString("source_version_$name", "266a965bf8e96d9f96003c4101a8544b933d88cc5760a34f52ab469be58acb4c")
                .commit()
            db = DbModule.createPatchDatabase(context, name)
            assertThat(db.patchDao().getActivePatch()).isEqualTo(saved.copy(active = true))
            assertThat(prefs.getString("source_version_$name", null)).isEqualTo(BuildConfig.FACTORY_PRESETS_SHA256)
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun instrumentRecoveryKeepsExistingSoundsAndRunsOnce() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "instrument-recovery-test.db"
        val rows = context.assets.open("instrument-presets-037.json").bufferedReader().use {
            Json.decodeFromString<List<InstrumentEntity>>(it.readText())
        }
        val retained = rows.first().copy(data = rows.last { it.bank == rows.first().bank }.data, savedOrder = 77)
        val newer = retained.copy(title = "Vintage Lead 1", savedOrder = 78)
        var db = Room.databaseBuilder(context, PatchDatabase::class.java, name).build()
        try {
            db.instrumentDao().insert(retained)
            db.instrumentDao().insert(newer)
            db.close()
            db = DbModule.createPatchDatabase(context, name)
            val dao = db.instrumentDao()
            val expected = rows.drop(1) + retained + newer
            db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM instrument").use {
                check(it.moveToFirst())
                assertThat(it.getInt(0)).isEqualTo(expected.size)
            }
            for ((bank, sounds) in expected.groupBy { it.bank }) {
                assertThat(dao.observeBank(bank).first()).containsExactlyElementsIn(sounds)
            }
            dao.delete(retained.bank, retained.title)
            db.close()
            db = DbModule.createPatchDatabase(context, name)
            assertThat(db.instrumentDao().find(retained.bank, retained.title)).isNull()
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun factoryFingerprintMatchesTheBundledAsset() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val source = context.assets.open("main-presets.json").use { it.readBytes() }
        val actual = MessageDigest.getInstance("SHA-256").digest(source)
            .joinToString("") { "%02x".format(it) }
        assertThat(BuildConfig.FACTORY_PRESETS_SHA256).isEqualTo(actual)
    }

    @Test
    fun freshDatabaseSeedsFactoryWithCurrentFingerprint(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "startup-factory-seed-test.db"
        context.deleteDatabase(name)
        DbModule.createPatchDatabase(context, name).close()
        check(context.deleteDatabase(name))
        val database = DbModule.createPatchDatabase(context, name)
        try {
            val dao = database.patchDao()
            val users = dao.getPresetEntries().first().filter { it.bank == PatchBank.USER }
            assertThat(users.map { it.title }).containsExactly("init")
            assertThat(dao.findPatch("init", PatchBank.USER)?.active).isEqualTo(true)
            val instruments = InstrumentRepository(database)
            assertThat(instruments.entries("Bass").first()).hasSize(4)
            assertThat(instruments.entries("Retro").first()).hasSize(5)
            database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM patch WHERE bank = 'Factory'").use {
                check(it.moveToFirst())
                assertThat(it.getInt(0)).isGreaterThan(0)
            }
        } finally {
            database.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun cowbellUpgradeKeepsOtherEditsAndOnlyRunsOnce(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "factory-cowbell-test.db"
        context.deleteDatabase(name)
        var db = DbModule.createPatchDatabase(context, name)
        try {
            val title = "Order Up by Yakumo"
            val dao = db.patchDao()
            val seed = checkNotNull(dao.findPatch(title, PatchBank.FACTORY))
            val channels = Json.decodeFromString<List<Channel>>(seed.channels)
            val cowbell = channels[4]
            assertThat(cowbell.settings[3].x).isEqualTo(.5f)
            fun edited(mix: Float): String {
                val settings = cowbell.settings.toMutableList()
                settings[3] = settings[3].copy(x = mix, y = .123f)
                return Json.encodeToString(channels.map { if (it.name == "cb") it.copy(settings = settings) else it })
            }
            val saved = seed.copy(channels = edited(1f), tempo = 111, savedOrder = 99L)
            dao.internalReplacePatch(saved)
            dao.internalInsertPatch(saved.copy(id = null, bank = PatchBank.USER))
            dao.selectPatch(title, PatchBank.FACTORY)
            db.close()
            context.getSharedPreferences("factory_presets", Context.MODE_PRIVATE).edit()
                .putString("source_version_$name", "d9c8f144b534a640b04e94b7f40f1ae7684bce533e91bae6de91d3046ca5a7b5")
                .commit()
            db = DbModule.createPatchDatabase(context, name)
            val updated = checkNotNull(db.patchDao().findPatch(title, PatchBank.FACTORY))
            assertThat(updated).isEqualTo(saved.copy(active = true, channels = edited(.5f)))
            assertThat(db.patchDao().findPatch(title, PatchBank.USER)?.channels).isEqualTo(saved.channels)
            db.patchDao().internalReplacePatch(updated.copy(channels = edited(.2f)))
            db.close()
            db = DbModule.createPatchDatabase(context, name)
            assertThat(db.patchDao().findPatch(title, PatchBank.FACTORY)?.channels).isEqualTo(edited(.2f))
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun repeatedStartupSkipsUnchangedInitButRepairsChangedDefaults(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "startup-initialization-test.db"
        context.deleteDatabase(name)
        var database = DbModule.createPatchDatabase(context, name)
        try {
            database.openHelper.writableDatabase.apply {
                execSQL("CREATE TABLE init_writes (count INTEGER NOT NULL)")
                execSQL("INSERT INTO init_writes VALUES (0)")
                execSQL(
                    "CREATE TRIGGER record_init_write AFTER INSERT ON patch " +
                        "WHEN NEW.title = 'init' AND NEW.bank = 'User' " +
                        "BEGIN UPDATE init_writes SET count = count + 1; END"
                )
            }
            database.close()
            database = DbModule.createPatchDatabase(context, name)
            database.openHelper.writableDatabase.apply {
                query("SELECT count FROM init_writes").use {
                    check(it.moveToFirst())
                    assertThat(it.getInt(0)).isEqualTo(0)
                }
                query("SELECT channels FROM patch WHERE title = 'init' AND bank = 'User'").use {
                    check(it.moveToFirst())
                    val oldChannels = Json.decodeFromString<List<Channel>>(it.getString(0)).map { channel ->
                        if (channel.name == "bas") {
                            channel.copy(
                                settings = channel.settings.map { setting ->
                                    if (setting.vIndex == 9) setting.copy(y = .45f) else setting
                                }
                            )
                        } else {
                            channel
                        }
                    }
                    execSQL(
                        "UPDATE patch SET tempo = 999, channels = ? WHERE title = 'init' AND bank = 'User'",
                        arrayOf(Json.encodeToString(oldChannels))
                    )
                }
            }
            database.close()
            database = DbModule.createPatchDatabase(context, name)
            database.openHelper.writableDatabase.apply {
                query("SELECT count FROM init_writes").use {
                    check(it.moveToFirst())
                    assertThat(it.getInt(0)).isEqualTo(1)
                }
                query("SELECT tempo, active FROM patch WHERE title = 'init' AND bank = 'User'").use {
                    check(it.moveToFirst())
                    assertThat(it.getInt(0)).isEqualTo(120)
                    assertThat(it.getInt(1)).isEqualTo(1)
                }
                query("SELECT channels, performance FROM patch WHERE title = 'init' AND bank = 'User'").use {
                    check(it.moveToFirst())
                    val channels = Json.decodeFromString<List<Channel>>(it.getString(0))
                    val performance = Json.decodeFromString<Performance>(it.getString(1))
                    assertThat(channels.single { channel -> channel.name == "bas" }.settings.first().y)
                        .isEqualTo(.79670024f)
                    assertThat(performance.synth.values[47]).isEqualTo(.8f)
                    assertThat(it.moveToNext()).isFalse()
                }
            }
        } finally {
            database.close()
            context.deleteDatabase(name)
        }
    }
}

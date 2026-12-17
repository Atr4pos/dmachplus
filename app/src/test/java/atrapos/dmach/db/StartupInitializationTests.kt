package atrapos.dmach.db

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import atrapos.dmach.BuildConfig
import atrapos.dmach.data.Channel
import atrapos.dmach.data.Performance
import atrapos.dmach.db.PatchRepository.Companion.toPatch
import atrapos.dmach.patch.PatchFiles
import com.google.common.truth.Truth.assertThat
import java.security.MessageDigest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [Build.VERSION_CODES.P])
class StartupInitializationTests {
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
            val seed = checkNotNull(dao.findPatch(title, PatchBank.FACTORY))
            val edited = checkNotNull(dao.findPatch("Loud Stress Max", PatchBank.FACTORY)).copy(tempo = 111)
            dao.internalReplacePatch(edited)
            dao.selectPatch(edited.title, PatchBank.FACTORY)
            dao.internalInsertPatch(seed.copy(id = null, bank = PatchBank.USER, tempo = 99))
            dao.deletePatch(title, PatchBank.FACTORY)
            db.close()
            context.getSharedPreferences("factory_presets", Context.MODE_PRIVATE).edit()
                .putString("source_version_$name", "76bfb5d267971fdefd4fabaee306b7d71d683ebbf9fdb3e7f4e4975f53fbdffd")
                .commit()
            db = DbModule.createPatchDatabase(context, name)
            val updated = db.patchDao()
            assertThat(updated.getActivePatch()).isEqualTo(edited.copy(active = true))
            assertThat(updated.findPatch(title, PatchBank.USER)?.tempo).isEqualTo(99)
            val patch = checkNotNull(updated.findPatch(title, PatchBank.FACTORY)).toPatch()
            assertThat(patch).isEqualTo(seed.toPatch())
            val files = PatchFiles(context)
            val snapshot = files.snapshot(patch)
            val imported = files.read(Uri.fromFile(snapshot))
            assertThat(imported).isEqualTo(patch.copy(bank = PatchBank.USER))
            val routes = imported.performance.lfos.filter { it.enabled }.map { it.routes.single() }
            assertThat(routes.map { it.channel to it.parameter }).containsExactly(6 to 21, 7 to 37).inOrder()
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

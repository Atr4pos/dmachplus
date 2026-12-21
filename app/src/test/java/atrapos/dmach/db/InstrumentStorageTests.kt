package atrapos.dmach.db

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import atrapos.dmach.data.DrumAxes
import atrapos.dmach.data.InstrumentPreset
import atrapos.dmach.data.LivePadAssignment
import atrapos.dmach.data.Position
import atrapos.dmach.data.Setting
import atrapos.dmach.data.Steps
import atrapos.dmach.data.TrackSettings
import atrapos.dmach.data.defaultPatch
import atrapos.dmach.db.PatchRepository.Companion.toEntity
import atrapos.dmach.db.PatchRepository.Companion.toPatch
import atrapos.dmach.machine.ui.ratchetDivisions
import atrapos.dmach.patch.PatchFiles
import atrapos.dmach.patch.PresetDocument
import atrapos.dmach.patch.state.ImportInstrumentAction
import atrapos.dmach.patch.state.ImportInstrumentResult
import atrapos.dmach.patch.state.PatchProcessor
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [Build.VERSION_CODES.P])
class InstrumentStorageTests {
    private suspend fun PatchFiles.readComplete(uri: Uri) = (readDocument(uri) as PresetDocument.Complete).patch

    @Test
    fun liveArmsRoundTripPerVoiceAndUnarmedFilesKeepTheirOldFormat() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val files = PatchFiles(context)
        val file = File.createTempFile("live-arms", ".txt", context.cacheDir)
        val uri = Uri.fromFile(file)
        val initial = defaultPatch()
        try {
            for (voice in initial.performance.tracks.indices) {
                for (bits in 0..3) {
                    val tracks = initial.performance.tracks.toMutableList()
                    tracks[voice] = tracks[voice].copy(ratchetArmed = bits and 1 != 0, randomArmed = bits and 2 != 0)
                    val patch = initial.copy(performance = initial.performance.copy(tracks = tracks))
                    files.write(uri, patch)
                    val document = JSONObject(file.readText())
                    assertThat(document.getInt("version")).isEqualTo(if (bits == 0) 12 else 15)
                    val lane = document.getJSONObject("performance").getJSONArray("tracks").getJSONObject(voice)
                    assertThat(lane.has("ratchetArmed")).isEqualTo(bits and 1 != 0)
                    assertThat(lane.has("randomArmed")).isEqualTo(bits and 2 != 0)
                    assertThat(files.readComplete(uri)).isEqualTo(patch)
                    assertThat(patch.toEntity(patch.title).toPatch()).isEqualTo(patch)
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun liveArmsBelongToTheCompletePresetAcrossRecallAndReopening(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, PatchDatabase::class.java).allowMainThreadQueries().build()
        try {
            val initial = defaultPatch()
            val dao = db.patchDao()
            dao.insertPatch(initial.toEntity("Plain", PatchBank.USER))
            val repository = PatchRepository(dao)
            repository.activePatchWithSource().first()
            val tracks = initial.performance.tracks.toMutableList()
            tracks[1] = tracks[1].copy(ratchetArmed = true)
            tracks[7] = tracks[7].copy(randomArmed = true)
            repository.updatePatch { it.copy(performance = it.performance.copy(tracks = tracks)) }
            assertThat(repository.insertPatch("Armed")).isTrue()
            assertThat(repository.selectPatch("Plain", PatchBank.USER)).isEqualTo(1)
            assertThat(repository.unsavedPatch().performance.tracks).isEqualTo(initial.performance.tracks)
            assertThat(repository.selectPatch("Armed", PatchBank.USER)).isEqualTo(1)
            repository.recallInstrument(InstrumentPreset.capture(initial, "Voice", InstrumentPreset.RETRO))
            assertThat(repository.unsavedPatch().performance.tracks).isEqualTo(tracks)
            assertThat(PatchRepository(dao).activePatchWithSource().first().first.performance.tracks).isEqualTo(tracks)
        } finally {
            db.close()
        }
    }

    @Test
    fun trackOverridesSurviveCapsAndLegacyPresetsFollowGlobalSteps() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val files = PatchFiles(context)
        val file = File.createTempFile("track-settings", ".txt", context.cacheDir)
        val uri = Uri.fromFile(file)
        val initial = defaultPatch()
        val tracks = initial.performance.tracks.toMutableList().apply {
            this[1] = TrackSettings(16, volume = 1f, ratchetRate = 9)
            this[3] = TrackSettings(ratchetRate = 3)
            this[2] = TrackSettings(
                15,
                livePads = mapOf(0 to LivePadAssignment(3, 5), 1 to LivePadAssignment(2, null))
            )
        }
        val patch = initial.copy(
            steps = Steps(12),
            sequence = initial.sequence.set(14, 4),
            performance = initial.performance.copy(tracks = tracks)
        )
        try {
            files.write(uri, patch)
            val row = patch.toEntity(patch.title)
            for (loaded in listOf(files.readComplete(uri), row.toPatch())) {
                assertThat(loaded).isEqualTo(patch)
                val saved = loaded.performance.tracks
                assertThat(ratchetDivisions.toMap()[saved[0].ratchetRate]).isEqualTo("1/8")
                assertThat(ratchetDivisions.toMap()[saved[3].ratchetRate]).isEqualTo("1/32")
                assertThat(saved[2].effectiveLength(loaded.steps)).isEqualTo(12)
                assertThat(saved.take(3).map { it.effectiveLength(Steps(32)) }).containsExactly(32, 16, 15).inOrder()
            }
            val document = JSONObject(file.readText())
            assertThat(document.getInt("version")).isEqualTo(13)
            val savedTracks = document.getJSONObject("performance").getJSONArray("tracks")
            assertThat(savedTracks.getJSONObject(0).getInt("ratchetRate")).isEqualTo(0)
            assertThat(savedTracks.getJSONObject(3).getInt("ratchetRate")).isEqualTo(3)
            assertThat(savedTracks.getJSONObject(1).has("livePads")).isFalse()
            assertThat(savedTracks.getJSONObject(0).has("drumPad")).isFalse()
            val assigned = tracks.toMutableList()
            assigned[0] = assigned[0].copy(drumPad = DrumAxes(6, 7))
            val custom = patch.copy(performance = patch.performance.copy(tracks = assigned))
            files.write(uri, custom)
            assertThat(JSONObject(file.readText()).getInt("version")).isEqualTo(14)
            assertThat(files.readComplete(uri)).isEqualTo(custom)
            assertThat(custom.toEntity(custom.title).toPatch()).isEqualTo(custom)
            files.write(uri, initial)
            assertThat(JSONObject(file.readText()).getInt("version")).isEqualTo(12)
            for (invalidRate in listOf(-1, 10)) {
                savedTracks.getJSONObject(1).put("ratchetRate", invalidRate)
                file.writeText(document.toString())
                assertThat(runCatching { files.readDocument(uri) }.isFailure).isTrue()
            }
            document.put("version", 11)
            val rowPerformance = JSONObject(row.performance)
            for (lane in tracks.indices) {
                savedTracks.getJSONObject(lane).remove("livePads")
                rowPerformance.getJSONArray("tracks").getJSONObject(lane).remove("livePads")
                savedTracks.getJSONObject(lane).remove("ratchetRate")
                rowPerformance.getJSONArray("tracks").getJSONObject(lane).remove("ratchetRate")
            }
            file.writeText(document.toString())
            val olderRow = row.copy(performance = rowPerformance.toString()).toPatch()
            for (loaded in listOf(files.readComplete(uri), olderRow)) {
                val expected = tracks.map { it.copy(ratchetRate = 0, livePads = emptyMap()) }
                assertThat(loaded.performance.tracks).isEqualTo(expected)
                assertThat(ratchetDivisions.toMap()[loaded.performance.tracks[3].ratchetRate]).isEqualTo("1/8")
            }
            document.put("version", 10)
            document.getJSONObject("performance").getJSONArray("tracks").getJSONObject(1).remove("volume")
            file.writeText(document.toString())
            assertThat(files.readComplete(uri).performance.tracks[1]).isEqualTo(TrackSettings(16))
            document.put("version", 9)
            document.getJSONObject("performance").remove("tracks")
            file.writeText(document.toString())
            val legacyRow = JSONObject(row.performance).apply { remove("tracks") }
            for (loaded in listOf(files.readComplete(uri), row.copy(performance = legacyRow.toString()).toPatch())) {
                assertThat(loaded.performance.tracks).isEqualTo(initial.performance.tracks)
                assertThat(loaded.sequence).isEqualTo(patch.sequence)
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun bassPitchBoundariesSurviveCompleteAndInstrumentFilesAndRecall() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File(context.cacheDir, "bass-pitch-boundaries.txt")
        val uri = Uri.fromFile(file)
        val files = PatchFiles(context)
        try {
            for (note in listOf(24, 72, 73, 96)) {
                val pitch = (note - 24) / 48f
                val original = defaultPatch().copy(selectedChannel = 6).withPosition(Position(pitch, .8f))
                files.write(uri, original)
                assertThat(files.readComplete(uri)).isEqualTo(original)
                val preset = InstrumentPreset.capture(original, "Boundary $note", InstrumentPreset.BASS)
                files.writeInstrument(uri, preset)
                val decoded = (files.readDocument(uri) as PresetDocument.Instrument).preset
                assertThat(decoded).isEqualTo(preset)
                val recalled = decoded.applyTo(defaultPatch())
                assertThat(recalled.channels[6].settings.first { it.hIndex == 0 }.x).isEqualTo(pitch)
                assertThat(runCatching { preset.copy(pitch = 1.5001f) }.isFailure).isTrue()
                assertThat(runCatching { preset.copy(gain = 1.01f) }.isFailure).isTrue()
            }
            for ((channel, position) in listOf(
                6 to Position(1.5001f, .8f),
                6 to Position(1.5f, 1.01f),
                0 to Position(1.5f, .8f)
            )) {
                files.write(uri, defaultPatch().copy(selectedChannel = channel).withPosition(position))
                assertThat(runCatching { files.readDocument(uri) }.isFailure).isTrue()
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun versionNineMigrationLeavesEveryCompletePatchFieldUntouched() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "instrument-migration-test.db"
        context.deleteDatabase(name)
        val schema = JSONObject(File("schemas/atrapos.dmach.db.PatchDatabase/9.json").readText())
            .getJSONObject("database").getJSONArray("entities").getJSONObject(0)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(name)
                .callback(object : SupportSQLiteOpenHelper.Callback(9) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(schema.getString("createSql").replace("\${TABLE_NAME}", "patch"))
                        db.execSQL("CREATE UNIQUE INDEX index_patch_bank_title ON patch (bank, title)")
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                }).build()
        )
        val old = helper.writableDatabase
        val row = defaultPatch().toEntity("Keep every field")
        for (bank in listOf("Factory", "User")) {
            old.execSQL(
                "INSERT INTO patch (title, sequence, muted, channels, selected, tempo, swing, steps, active, " +
                    "bank, effects, savedOrder, performance) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any>(
                    row.title, row.sequence, row.muted, row.channels, 6, 137, 23, 48, 0,
                    bank, row.effects, 17L, row.performance
                )
            )
        }
        fun snapshot(db: SupportSQLiteDatabase) = db.query("SELECT * FROM patch ORDER BY _id").use { cursor ->
            buildList { while (cursor.moveToNext()) add((0 until cursor.columnCount).map { cursor.getString(it) }) }
        }
        val before = snapshot(old)
        helper.close()
        val migrated = Room.databaseBuilder(context, PatchDatabase::class.java, name)
            .addMigrations(PatchDatabase.MIGRATION_9_10).allowMainThreadQueries().build()
        try {
            assertThat(snapshot(migrated.openHelper.writableDatabase)).isEqualTo(before)
            migrated.openHelper.readableDatabase.query("SELECT 1 FROM instrument LIMIT 1").use { cursor ->
                assertThat(cursor.moveToFirst()).isFalse()
            }
            val library = InstrumentRepository(migrated)
            val preset = InstrumentPreset.capture(defaultPatch(), "First bass", InstrumentPreset.BASS)
            assertThat(library.save(preset)).isTrue()
            assertThat(library.find(preset.bank, preset.title)).isEqualTo(preset)
            assertThat(snapshot(migrated.openHelper.writableDatabase)).isEqualTo(before)
        } finally {
            migrated.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun instrumentImportAddsToItsBankWithoutApplyingAndHandlesDuplicateNames() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, PatchDatabase::class.java).allowMainThreadQueries().build()
        try {
            val library = InstrumentRepository(db)
            val working = defaultPatch()
            db.patchDao().insertPatch(working.toEntity(working.title))
            val repository = PatchRepository(db.patchDao())
            repository.activePatchWithSource().first()
            val preset = InstrumentPreset.capture(working, "My sound", InstrumentPreset.RETRO)
            val processor = PatchProcessor(repository, instruments = library)
            val result = processor(flowOf(ImportInstrumentAction(preset))).toList().single()
            assertThat(result).isEqualTo(ImportInstrumentResult("My sound", "Retro"))
            assertThat(repository.unsavedPatch()).isEqualTo(working)
            assertThat(library.importPreset(preset).title).isEqualTo("My sound (2)")
            assertThat(library.save(preset)).isFalse()
            assertThat(library.save(preset.copy(pan = .2f), overwrite = true)).isTrue()
            assertThat(library.find("Retro", "My sound").pan).isEqualTo(.2f)
            assertThat(library.delete("Bass", "My sound")).isEqualTo(0)
            assertThat(library.delete("Retro", "My sound")).isEqualTo(1)
        } finally {
            db.close()
        }
    }

    @Test
    fun unreadableInstrumentRemainsIdentifiableBesideValidRows() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, PatchDatabase::class.java).allowMainThreadQueries().build()
        try {
            val library = InstrumentRepository(db)
            val preset = InstrumentPreset.capture(defaultPatch(), "First", InstrumentPreset.BASS)
            library.save(preset)
            db.instrumentDao().insert(InstrumentEntity(preset.bank, "Broken", "{", 2))
            library.save(preset.copy(title = "Last"))
            val entries = library.entries(preset.bank).first()
            assertThat(entries.map { it.title }).isEqualTo(listOf("Last", "Broken", "First"))
            assertThat(entries.filter { it.unreadable }.map { it.title }).isEqualTo(listOf("Broken"))
        } finally {
            db.close()
        }
    }

    @Test
    fun presetNameLimitKeepsCompleteUnicodeCharacters() {
        val fits = "a".repeat(48) + "🥁"
        val prefix = "a".repeat(49)
        assertThat(truncatePresetTitle(fits + "x")).isEqualTo(fits)
        assertThat(truncatePresetTitle(prefix + "🥁")).isEqualTo(prefix)
    }

    @Test
    fun duplicateImportsPreserveUnicodeAndInstrumentSaveOrder() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, PatchDatabase::class.java).allowMainThreadQueries().build()
        try {
            val prefix = "a".repeat(45)
            val title = prefix + "🥁"
            val patch = defaultPatch().copy(title = title)
            val patches = PatchRepository(db.patchDao())
            val instruments = InstrumentRepository(db)
            val preset = InstrumentPreset.capture(patch, title, InstrumentPreset.RETRO)
            val expectedTitles = listOf(title, "$prefix (2)", "$prefix (3)")
            expectedTitles.forEachIndexed { index, expected ->
                assertThat(patches.importPatch(patch)).isEqualTo(expected)
                assertThat(db.patchDao().findPatch(expected, PatchBank.USER)?.title).isEqualTo(expected)
                assertThat(instruments.importPreset(preset).title).isEqualTo(expected)
                val saved = checkNotNull(db.instrumentDao().find(preset.bank, expected))
                assertThat(saved.title).isEqualTo(expected)
                assertThat(saved.savedOrder).isEqualTo(index + 1L)
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun concurrentCompleteImportsChooseDistinctSuffixesWithinTheTitleLimit() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, PatchDatabase::class.java).allowMainThreadQueries().build()
        try {
            val dao = db.patchDao()
            val patch = defaultPatch().copy(title = "a".repeat(50))
            dao.internalInsertPatch(patch.toEntity(patch.title, PatchBank.FACTORY))
            assertThat(PatchRepository(dao).importPatch(patch)).isEqualTo(patch.title)
            val first = async { PatchRepository(dao).importPatch(patch) }
            val second = async { PatchRepository(dao).importPatch(patch) }
            val titles = listOf(first.await(), second.await())
            assertThat(titles).containsExactly("a".repeat(46) + " (2)", "a".repeat(46) + " (3)")
            for (title in titles) {
                val row = checkNotNull(dao.findPatch(title, PatchBank.USER))
                assertThat(row.active).isFalse()
                assertThat(row.toPatch()).isEqualTo(patch.copy(title = title, bank = PatchBank.USER))
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun restoredExportPathsDeliverCapturedCompleteAndInstrumentDocuments() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val files = PatchFiles(context)
        val edited = defaultPatch().copy(title = "Edited", steps = Steps(23))
        val bass = InstrumentPreset.capture(edited, "Edited bass", InstrumentPreset.BASS)
        val completePath = files.snapshot(edited).absolutePath
        val bassPath = files.snapshot(bass).absolutePath
        val restored = PatchFiles(context)
        val destination = File.createTempFile("restored-export", ".txt", context.cacheDir)
        try {
            val uri = Uri.fromFile(destination)
            restored.copyExport(completePath, uri)
            assertThat(restored.readComplete(uri)).isEqualTo(edited)
            restored.copyExport(bassPath, uri)
            assertThat(restored.readDocument(uri)).isEqualTo(PresetDocument.Instrument(bass))
        } finally {
            destination.delete()
        }
    }

    @Test
    fun sharingPrunesExpiredDirectoriesAndKeepsRecentSharesReadable() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val files = PatchFiles(context)
        val patch = defaultPatch()
        val instrument = InstrumentPreset.capture(patch, "Shared bass", InstrumentPreset.BASS)
        val complete = files.newShareFile(patch.title)
        files.write(Uri.fromFile(complete), patch)
        val sound = Uri.fromFile(files.newShareFile(instrument.title))
        files.writeInstrument(sound, instrument)
        assertThat(files.readComplete(Uri.fromFile(complete))).isEqualTo(patch)
        val directory = checkNotNull(complete.parentFile)
        assertThat(directory.setLastModified(System.currentTimeMillis() - 8L * 24 * 60 * 60 * 1000)).isTrue()
        val fresh = Uri.fromFile(files.newShareFile(patch.title))
        files.write(fresh, patch)
        assertThat(directory.exists()).isFalse()
        assertThat(files.readDocument(sound)).isEqualTo(PresetDocument.Instrument(instrument))
        assertThat(files.readComplete(fresh)).isEqualTo(patch)
    }

    @Test
    fun historicalSevenVoiceFileUpgradesTheSameControlsAsRoom() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File.createTempFile("legacy-channel-layout", ".txt", context.cacheDir)
        val uri = Uri.fromFile(file)
        val files = PatchFiles(context)
        val initial = defaultPatch()
        val snare = initial.channels[1].let { it.copy(settings = it.settings.dropLast(1)) }
        // Historical six-page BASS layout from the Factory sound "Order Up by Yakumo".
        val bass = initial.channels[6].copy(
            selectedSetting = 5,
            settings = listOf(
                Setting("Pitch", "Gain", 0, 9, .33333334f, .4994585f),
                Setting("Decay", "Attack", 2, 1, .098651394f, .54701173f),
                Setting("Filter", "Filter Q", 4, 5, .46783537f, .46397102f),
                Setting("Release", "Gate Length", 6, 7, .18359995f, 0f),
                Setting("Square Morph", "Saw Morph", 3, 8, .6014985f, 1f),
                Setting("Glide", "Sustain", 10, 11, .740798f, .67937994f)
            )
        )
        val historical = initial.copy(
            channels = initial.channels.removeAt(7).set(1, snare).set(6, bass),
            selectedChannel = 6
        )
        try {
            files.write(uri, historical)
            val document = JSONObject(file.readText()).put("version", 2)
            file.writeText(document.toString())
            assertThat(files.readComplete(uri)).isEqualTo(historical.toEntity(historical.title).toPatch())

            val settings = document.getJSONArray("channels").getJSONObject(6).getJSONArray("settings")
            settings.getJSONObject(5).put("x", 1.1)
            file.writeText(document.toString())
            assertThat(runCatching { files.readDocument(uri) }.isFailure).isTrue()
            settings.getJSONObject(5).put("x", .74).put("hIndex", 99)
            file.writeText(document.toString())
            assertThat(runCatching { files.readDocument(uri) }.isFailure).isTrue()
        } finally {
            file.delete()
        }
    }

    @Test
    fun instrumentAndCompleteFilesRoundTripAndExistingPatchVersionsRemainReadable() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File(context.cacheDir, "instrument-file-test.txt")
        val uri = Uri.fromFile(file)
        val files = PatchFiles(context)
        try {
            for (bank in listOf(InstrumentPreset.RETRO, InstrumentPreset.BASS)) {
                val preset = InstrumentPreset.capture(defaultPatch(), "Portable sound", bank)
                files.writeInstrument(uri, preset)
                assertThat(JSONObject(file.readText()).getString("format")).isEqualTo("DMach+ Instrument")
                assertThat(files.readDocument(uri)).isEqualTo(PresetDocument.Instrument(preset))
            }
            val original = defaultPatch()
            files.write(uri, original)
            val current = file.readText()
            assertThat(files.readComplete(uri)).isEqualTo(original)
            for (version in 1..7) {
                val legacy = JSONObject(current).put("version", version)
                legacy.remove("performance")
                legacy.remove("effects")
                file.writeText(legacy.toString())
                val loaded = files.readComplete(uri)
                assertThat(loaded.sequence).isEqualTo(original.sequence)
                assertThat(loaded.channels).isEqualTo(original.channels)
                assertThat(loaded.performance.bass).isEqualTo(atrapos.dmach.data.BassSynth.legacy())
            }
        } finally {
            file.delete()
        }
    }
}

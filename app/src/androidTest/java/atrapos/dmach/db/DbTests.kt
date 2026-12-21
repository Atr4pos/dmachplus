package atrapos.dmach.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.core.content.contentValuesOf
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import atrapos.dmach.data.Effects
import atrapos.dmach.data.Patch
import atrapos.dmach.data.Performance
import atrapos.dmach.data.defaultPatch
import atrapos.dmach.db.PatchRepository.Companion.toPatch
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DbTests {

    private val testDatabaseName = "dmach-test.db"

    @Rule
    @JvmField
    val migrationTestHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        PatchDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory()
    )

    @Before
    fun setup() {
        deleteDatabase()
    }

    @After
    fun tearDown() {
        deleteDatabase()
    }

    private fun deleteDatabase() {
        val context = ApplicationProvider.getApplicationContext() as Context
        context.deleteDatabase(testDatabaseName)
        context.getSharedPreferences("factory_presets", Context.MODE_PRIVATE).edit()
            .remove("source_version_$testDatabaseName")
            .remove("instrument_presets_037_$testDatabaseName")
            .apply()
    }

    private fun createSqliteOpenHelper(): SupportSQLiteOpenHelper {
        val callback = object : SupportSQLiteOpenHelper.Callback(PatchTable.VERSION) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL(PatchTable.CREATE_TABLE)
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
            }

            override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
            }
        }
        val configuration = SupportSQLiteOpenHelper.Configuration
            .builder(ApplicationProvider.getApplicationContext())
            .name(testDatabaseName)
            .callback(callback)
            .build()
        return FrameworkSQLiteOpenHelperFactory().create(configuration)
    }

    @Test
    fun dbMigration(): Unit = runBlocking {
        val sqliteOpenHelper = createSqliteOpenHelper()

        val patch = defaultPatch()
        val masks = MutableList(2 * Patch.PAGE_STEPS) { 0 }
        masks[0] = 1
        masks[masks.lastIndex] = 4

        val values = contentValuesOf(
            PatchTable.TITLE to "untitled",
            PatchTable.SEQUENCE to Json.encodeToString(masks.toList()),
            PatchTable.CHANNELS to Json.encodeToString(patch.channels.take(6)),
            PatchTable.SELECTED to 5,
            PatchTable.TEMPO to 123,
            PatchTable.SWING to 9
        )

        val db = sqliteOpenHelper.writableDatabase
        db.insert(PatchTable.TABLE_NAME, SQLiteDatabase.CONFLICT_REPLACE, values)
        db.close()

        migrationTestHelper.runMigrationsAndValidate(
            testDatabaseName,
            10,
            true,
            PatchDatabase.MIGRATION_2_3,
            PatchDatabase.MIGRATION_3_4,
            PatchDatabase.MIGRATION_4_5,
            PatchDatabase.MIGRATION_5_6,
            PatchDatabase.MIGRATION_6_7,
            PatchDatabase.MIGRATION_7_8,
            PatchDatabase.MIGRATION_8_9,
            PatchDatabase.MIGRATION_9_10
        ).close()

        val patchDatabase = DbModule.createPatchDatabase(
            ApplicationProvider.getApplicationContext(),
            testDatabaseName
        )
        migrationTestHelper.closeWhenFinished(patchDatabase)

        val dao = patchDatabase.patchDao()
        assertActiveInit(dao)
        val row = checkNotNull(dao.findPatch("untitled", PatchBank.USER))
        assertThat(row.active).isFalse()
        assertThat(row.savedOrder).isEqualTo(0)
        val legacy = row.toPatch()
        assertThat(legacy.sequence).isEqualTo(Patch.EMPTY_SEQUENCE.set(0, 1).set(Patch.STEPS + 15, 4))
        assertThat(legacy.channels).hasSize(Patch.CHANNELS)
        assertThat(legacy.selectedChannel).isEqualTo(5)
        assertThat(legacy.tempo.value).isEqualTo(123)
        assertThat(legacy.swing.value).isEqualTo(9)
        assertThat(legacy.steps.value).isEqualTo(16)
        assertThat(legacy.mutedChannels).isEmpty()
        assertThat(legacy.effects).isEqualTo(Effects())
        assertThat(legacy.performance).isEqualTo(Performance())
    }

    @Test
    fun dbDefaultPatch(): Unit = runBlocking {
        val patchDatabase = DbModule.createPatchDatabase(
            ApplicationProvider.getApplicationContext(),
            testDatabaseName
        )
        migrationTestHelper.closeWhenFinished(patchDatabase)

        assertActiveInit(patchDatabase.patchDao())
    }

    private suspend fun assertActiveInit(dao: PatchDao) {
        val init = checkNotNull(dao.findPatch("init", PatchBank.USER))
        assertThat(init.active).isTrue()
        assertThat(dao.getActivePatch()).isEqualTo(init)
        assertThat(PatchRepository(dao).activePatchWithSource().first().first)
            .isEqualTo(defaultPatch().copy(title = "init"))
    }
}

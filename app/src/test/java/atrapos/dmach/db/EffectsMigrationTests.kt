package atrapos.dmach.db

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import atrapos.dmach.data.defaultPatch
import atrapos.dmach.db.PatchRepository.Companion.toEntity
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [Build.VERSION_CODES.P])
class EffectsMigrationTests {
    @Test
    fun versionSixMigrationPreservesEveryExistingColumnAndAddsOnlyDefaultEffects() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "effects-migration-test.db"
        context.deleteDatabase(name)
        val schema = JSONObject(File("schemas/atrapos.dmach.db.PatchDatabase/6.json").readText())
            .getJSONObject("database").getJSONArray("entities").getJSONObject(0)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(name)
                .callback(object : SupportSQLiteOpenHelper.Callback(6) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(schema.getString("createSql").replace("\${TABLE_NAME}", "patch"))
                        db.execSQL("CREATE UNIQUE INDEX index_patch_bank_title ON patch (bank, title)")
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                }).build()
        )
        val row = defaultPatch().toEntity("Preserve me")
        val columns = listOf(
            "_id", "title", "sequence", "muted", "channels", "selected", "tempo", "swing", "steps", "active", "bank"
        )
        val db = helper.writableDatabase
        for (bank in listOf("Factory", "User")) {
            db.execSQL(
                "INSERT INTO patch (title, sequence, muted, channels, selected, tempo, swing, steps, active, bank) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any>(row.title, row.sequence, row.muted, row.channels, 3, 137, 23, 48, 0, bank)
            )
        }
        fun snapshot(database: SupportSQLiteDatabase): List<List<String>> =
            database.query("SELECT ${columns.joinToString()} FROM patch ORDER BY _id").use { cursor ->
                buildList { while (cursor.moveToNext()) add(columns.indices.map { cursor.getString(it) }) }
            }
        val before = snapshot(db)
        helper.close()
        val migrated = Room.databaseBuilder(context, PatchDatabase::class.java, name)
            .addMigrations(
                PatchDatabase.MIGRATION_6_7,
                PatchDatabase.MIGRATION_7_8,
                PatchDatabase.MIGRATION_8_9,
                PatchDatabase.MIGRATION_9_10
            )
            .allowMainThreadQueries().build()
        try {
            val current = migrated.openHelper.writableDatabase
            assertThat(snapshot(current)).isEqualTo(before)
            current.query("SELECT savedOrder FROM patch").use { cursor ->
                while (cursor.moveToNext()) assertThat(cursor.getLong(0)).isEqualTo(0L)
            }
            current.query("SELECT effects FROM patch").use { cursor ->
                while (cursor.moveToNext()) assertThat(cursor.getString(0)).isEqualTo("{}")
            }
            current.query("SELECT performance FROM patch").use { cursor ->
                while (cursor.moveToNext()) assertThat(cursor.getString(0)).isEqualTo("{}")
            }
        } finally {
            migrated.close()
            context.deleteDatabase(name)
        }
    }
}

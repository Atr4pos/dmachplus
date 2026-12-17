package atrapos.dmach.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [PatchEntity::class, InstrumentEntity::class],
    version = 10,
    exportSchema = true
)
abstract class PatchDatabase : RoomDatabase() {

    abstract fun patchDao(): PatchDao
    abstract fun instrumentDao(): InstrumentDao

    companion object {
        const val NAME = "dmach.db"

        val MIGRATION_9_10: Migration = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS instrument (bank TEXT NOT NULL, title TEXT NOT NULL, " +
                        "data TEXT NOT NULL, savedOrder INTEGER NOT NULL, PRIMARY KEY(bank, title))"
                )
            }
        }

        val MIGRATION_8_9: Migration = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE patch ADD COLUMN performance TEXT NOT NULL DEFAULT '{}'")
            }
        }

        val MIGRATION_7_8: Migration = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE patch ADD COLUMN savedOrder INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_6_7: Migration = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE patch ADD COLUMN effects TEXT NOT NULL DEFAULT '{}'")
            }
        }

        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE patch ADD active INTEGER NOT NULL DEFAULT 1;")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_patch_title ON patch (title)")
            }
        }

        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE patch ADD steps INTEGER NOT NULL DEFAULT 16;")
            }
        }

        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE patch ADD muted TEXT NOT NULL DEFAULT '[]';")
            }
        }

        val MIGRATION_5_6: Migration = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE patch ADD COLUMN bank TEXT NOT NULL DEFAULT 'User'")
                db.execSQL("DROP INDEX IF EXISTS index_patch_title")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_patch_bank_title ON patch (bank, title)")
            }
        }
    }
}

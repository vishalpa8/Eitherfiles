package app.aetherfiles.core.database

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import app.aetherfiles.core.database.dao.FavoriteDao
import app.aetherfiles.core.database.dao.FileIndexDao
import app.aetherfiles.core.database.dao.OperationRecordDao
import app.aetherfiles.core.database.dao.RecentAccessDao
import app.aetherfiles.core.database.dao.SafGrantDao
import app.aetherfiles.core.database.dao.TrashDao
import app.aetherfiles.core.database.entity.FavoriteEntity
import app.aetherfiles.core.database.entity.FileIndexEntity
import app.aetherfiles.core.database.entity.OperationItemEntity
import app.aetherfiles.core.database.entity.OperationRecordEntity
import app.aetherfiles.core.database.entity.RecentAccessEntity
import app.aetherfiles.core.database.entity.SafGrantEntity
import app.aetherfiles.core.database.entity.TrashItemEntity

@Database(
    entities = [
        OperationRecordEntity::class,
        OperationItemEntity::class,
        TrashItemEntity::class,
        FavoriteEntity::class,
        RecentAccessEntity::class,
        SafGrantEntity::class,
        FileIndexEntity::class,
    ],
    version = AetherDatabase.VERSION,
    exportSchema = true,
)
abstract class AetherDatabase : RoomDatabase() {
    abstract fun operationRecordDao(): OperationRecordDao
    abstract fun trashDao(): TrashDao
    abstract fun favoriteDao(): FavoriteDao
    abstract fun recentAccessDao(): RecentAccessDao
    abstract fun safGrantDao(): SafGrantDao
    abstract fun fileIndexDao(): FileIndexDao

    suspend fun <T> runInTransaction(block: suspend () -> T): T = withTransaction(block)

    companion object {
        /**
         * Bump on every entity change and add a migration to [ALL_MIGRATIONS]: an updated app that
         * can't migrate the existing database crashes on launch. MigrationCoverageTest and CI check both.
         */
        const val VERSION = 4

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE operation_records ADD COLUMN priority TEXT NOT NULL DEFAULT 'NORMAL'")
                db.execSQL("ALTER TABLE operation_records ADD COLUMN checksumAlgorithm TEXT NOT NULL DEFAULT 'NONE'")
                db.execSQL("ALTER TABLE operation_records ADD COLUMN conflictPolicy TEXT NOT NULL DEFAULT 'ASK'")
                db.execSQL("ALTER TABLE operation_records ADD COLUMN destinationProviderId TEXT")
                db.execSQL("ALTER TABLE operation_records ADD COLUMN destinationId TEXT")
                db.execSQL("ALTER TABLE operation_records ADD COLUMN destinationDisplayPath TEXT")
                db.execSQL("ALTER TABLE operation_records ADD COLUMN recoveryMessage TEXT")

                db.execSQL("ALTER TABLE operation_items ADD COLUMN sourceDisplayPath TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE operation_items ADD COLUMN isDirectory INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE operation_items ADD COLUMN sourceFingerprint TEXT")
                db.execSQL("ALTER TABLE operation_items ADD COLUMN verifiedChecksum TEXT")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `trash_items` (
                        `id` TEXT NOT NULL,
                        `originalProviderId` TEXT NOT NULL,
                        `originalId` TEXT NOT NULL,
                        `originalDisplayPath` TEXT NOT NULL,
                        `originalParentProviderId` TEXT,
                        `originalParentId` TEXT,
                        `originalName` TEXT NOT NULL,
                        `trashedLocalPath` TEXT NOT NULL,
                        `isDirectory` INTEGER NOT NULL,
                        `sizeBytes` INTEGER NOT NULL,
                        `mimeType` TEXT,
                        `deletedAtEpochMs` INTEGER NOT NULL,
                        `expiresAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `file_index` (
                        `path` TEXT NOT NULL,
                        `parentPath` TEXT NOT NULL,
                        `rootPath` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `nameLower` TEXT NOT NULL,
                        `extension` TEXT NOT NULL,
                        `category` TEXT NOT NULL,
                        `isDirectory` INTEGER NOT NULL,
                        `isHidden` INTEGER NOT NULL,
                        `sizeBytes` INTEGER NOT NULL,
                        `itemCount` INTEGER NOT NULL,
                        `modifiedEpochMs` INTEGER NOT NULL,
                        `generation` INTEGER NOT NULL,
                        PRIMARY KEY(`path`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_file_index_parentPath` ON `file_index` (`parentPath`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_file_index_rootPath` ON `file_index` (`rootPath`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_file_index_sizeBytes` ON `file_index` (`sizeBytes`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_file_index_category` ON `file_index` (`category`)")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE file_index ADD COLUMN syncedMtimeMs INTEGER NOT NULL DEFAULT 0")
                db.execSQL("DROP INDEX IF EXISTS `index_file_index_parentPath`")
                db.execSQL("DROP INDEX IF EXISTS `index_file_index_rootPath`")
                db.execSQL("DROP INDEX IF EXISTS `index_file_index_sizeBytes`")
                db.execSQL("DROP INDEX IF EXISTS `index_file_index_category`")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_file_index_parentPath_sizeBytes_isHidden` " +
                        "ON `file_index` (`parentPath`, `sizeBytes`, `isHidden`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_file_index_rootPath_isDirectory_sizeBytes` " +
                        "ON `file_index` (`rootPath`, `isDirectory`, `sizeBytes`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_file_index_rootPath_isDirectory_category_sizeBytes` " +
                        "ON `file_index` (`rootPath`, `isDirectory`, `category`, `sizeBytes`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_file_index_isDirectory_sizeBytes_isHidden` " +
                        "ON `file_index` (`isDirectory`, `sizeBytes`, `isHidden`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_file_index_nameLower_category_isHidden_modifiedEpochMs` " +
                        "ON `file_index` (`nameLower`, `category`, `isHidden`, `modifiedEpochMs`)",
                )
            }
        }

        val ALL_MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
    }
}

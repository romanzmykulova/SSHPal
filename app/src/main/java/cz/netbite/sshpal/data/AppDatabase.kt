package cz.netbite.sshpal.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [WorkspaceEntity::class, SavedCommandEntity::class, CheckEntity::class],
    version = 4,
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun workspaceDao(): WorkspaceDao

    companion object {
        @Volatile private var instance: AppDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE workspaces ADD COLUMN claudeUrl TEXT")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE IF EXISTS `claude_sessions`")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `claude_sessions` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `workspaceId` INTEGER NOT NULL,
                        `url` TEXT NOT NULL,
                        `label` TEXT,
                        `cwd` TEXT NOT NULL,
                        `startedAt` INTEGER NOT NULL,
                        FOREIGN KEY(`workspaceId`) REFERENCES `workspaces`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_claude_sessions_workspaceId` " +
                        "ON `claude_sessions` (`workspaceId`)",
                )
                val now = System.currentTimeMillis()
                db.execSQL(
                    """
                    INSERT INTO `claude_sessions` (`workspaceId`, `url`, `label`, `cwd`, `startedAt`)
                    SELECT `id`, `claudeUrl`, NULL, `defaultCwd`, $now
                    FROM `workspaces`
                    WHERE `claudeUrl` IS NOT NULL AND `claudeUrl` <> ''
                    """.trimIndent(),
                )
            }
        }

        /**
         * Drops the web sessions and their column, adds the start command, watched services,
         * saved commands and checks. Row ids stay: the private keys are stored under them.
         */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE IF EXISTS `claude_sessions`")
                db.execSQL(
                    "CREATE TABLE `workspaces_new` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`name` TEXT NOT NULL, `host` TEXT NOT NULL, `port` INTEGER NOT NULL, " +
                        "`username` TEXT NOT NULL, `defaultCwd` TEXT NOT NULL, `knownHostKeyFingerprint` TEXT, " +
                        "`startCommand` TEXT NOT NULL DEFAULT 'claude', `services` TEXT NOT NULL DEFAULT '')",
                )
                db.execSQL(
                    "INSERT INTO `workspaces_new` (`id`, `name`, `host`, `port`, `username`, `defaultCwd`, `knownHostKeyFingerprint`) " +
                        "SELECT `id`, `name`, `host`, `port`, `username`, `defaultCwd`, `knownHostKeyFingerprint` FROM `workspaces`",
                )
                db.execSQL("DROP TABLE `workspaces`")
                db.execSQL("ALTER TABLE `workspaces_new` RENAME TO `workspaces`")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `saved_commands` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`workspaceId` INTEGER NOT NULL, `label` TEXT NOT NULL, `command` TEXT NOT NULL, " +
                        "FOREIGN KEY(`workspaceId`) REFERENCES `workspaces`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_saved_commands_workspaceId` ON `saved_commands` (`workspaceId`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `checks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`workspaceId` INTEGER NOT NULL, `name` TEXT NOT NULL, `command` TEXT NOT NULL, `reader` TEXT NOT NULL, " +
                        "`warnAt` REAL, `badAt` REAL, `unit` TEXT NOT NULL, `expect` TEXT NOT NULL, `everySeconds` INTEGER NOT NULL, " +
                        "FOREIGN KEY(`workspaceId`) REFERENCES `workspaces`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_checks_workspaceId` ON `checks` (`workspaceId`)")
            }
        }

        fun get(context: Context): AppDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                "sshpal.db",
            )
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                .build()
                .also { instance = it }
        }
    }
}

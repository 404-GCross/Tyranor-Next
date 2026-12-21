package com.tyranor.next.core.game.storage

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.tyranor.next.core.settings.AppStorageNames

/**
 * 游戏库 Room 数据库单例。主进程专用；引擎子进程不访问本库。
 * - v2 新增 `game_overrides` / `engine_detection_cache`（迁移方案阶段 4/5）。
 * - v3 新增 `games.runtime_module_package`（第三方 APK 运行时模块绑定）。
 * - v4 新增 `games.bangumi_id`（Bangumi 条目绑定）。
 * - v5 新增 `games.hikarinagi_id`（Hikarinagi 条目绑定）。
 * - v6 新增 `games.nextmoe_id`（未萌 NextMoe 条目绑定）。
 * - v7 新增 `game_dossiers`（与路径无关的游戏档案；现有游戏的档案由启动流程补建）。
 * 降级（用户回滚旧版本后再次升级）无迁移路径可走时破坏性重建是安全的：games/scan_roots/
 * quick_launch 由 prefs 镜像 + 启动修复导入恢复，game_overrides 由 syncFromPrefs 恢复；
 * engine_detection_cache 为可重建缓存，Artemis 记忆丢失后经一次特征识别 + 一次成功启动
 * 自动重学（已知取舍）。
 *
 * 升级路径（m7）：已启用 exportSchema 并导出到 `app/schemas`。破坏性升级**仅对从 v1 起的旧安装
 * 历史过渡开放**（`.fallbackToDestructiveMigrationFrom(1)`，老安装可重建后直升当前版本）；
 * v2→v3、v3→v4、v4→v5、v5→v6、v6→v7 均有显式 Migration；未来任何 version+n 变更必须注册显式
 * Migration，缺失时启动即抛异常（在开发/CI 阶段暴露），不再静默清空整库。
 */
@Database(
    entities = [
        GameEntity::class,
        ScanRootEntity::class,
        QuickLaunchEntity::class,
        GameOverrideEntity::class,
        EngineDetectionEntity::class,
        GameDossierEntity::class,
    ],
    version = 7,
    exportSchema = true,
)
internal abstract class GameLibraryDatabase : RoomDatabase() {

    abstract fun gameLibraryDao(): GameLibraryDao

    abstract fun gameDossierDao(): GameDossierDao

    companion object {
        private const val DB_NAME = AppStorageNames.GAME_LIBRARY_DATABASE

        /** v2→v3：新增第三方 APK 运行时模块绑定列及其索引（旧行为 null）。 */
        internal val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE games ADD COLUMN runtime_module_package TEXT")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_games_runtime_module_package " +
                        "ON games(runtime_module_package)",
                )
            }
        }

        /** v3→v4：新增 Bangumi 条目绑定列（旧行为 null）。 */
        internal val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE games ADD COLUMN bangumi_id TEXT")
            }
        }

        /** v4→v5：新增 Hikarinagi 条目绑定列（旧行为 null）。 */
        internal val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE games ADD COLUMN hikarinagi_id TEXT")
            }
        }

        /** v5→v6：新增未萌 NextMoe 条目绑定列（旧行为 null）。 */
        internal val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE games ADD COLUMN nextmoe_id TEXT")
            }
        }

        /** v6→v7：新增游戏档案表。这里只建表，补建统一走 GameLibraryRepository，回滚和恢复备份后也用同一入口。 */
        internal val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `game_dossiers` (`dossier_id` TEXT NOT NULL, `bound_uri` TEXT, " +
                        "`data_key` TEXT NOT NULL, `last_uri` TEXT NOT NULL, `title` TEXT NOT NULL, " +
                        "`engine` TEXT NOT NULL, `launch_target` TEXT NOT NULL, `launch_file` TEXT, " +
                        "`cover_uri` TEXT, `cover_source` TEXT, `vndb_id` TEXT, `bangumi_id` TEXT, " +
                        "`hikarinagi_id` TEXT, `nextmoe_id` TEXT, `metadata_title` TEXT, " +
                        "`external_module_alias` TEXT, `detected_renpy_version` TEXT, " +
                        "`runtime_module_package` TEXT, `last_opened_at` INTEGER NOT NULL, " +
                        "`created_at` INTEGER NOT NULL, `detached_at` INTEGER, `replaced_by` TEXT, " +
                        "`pending_moves` TEXT, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`dossier_id`))",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_game_dossiers_bound_uri` ON `game_dossiers` (`bound_uri`)",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_game_dossiers_data_key` ON `game_dossiers` (`data_key`)",
                )
            }
        }

        @Volatile
        private var instance: GameLibraryDatabase? = null

        fun get(context: Context): GameLibraryDatabase = instance ?: synchronized(this) {
            instance ?: buildWithProductionConfig(context, DB_NAME).also { instance = it }
        }

        internal fun buildWithProductionConfig(context: Context, dbName: String): GameLibraryDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                GameLibraryDatabase::class.java,
                dbName,
            )
                // 用户回滚到旧版本后再次升级（降级→升级）时，无迁移路径可走则重建（数据可从 prefs 恢复）。
                .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
                // 仅 v1→v2 历史过渡允许破坏性重建；未来版本缺 Migration 必须显式暴露（m7）。
                .fallbackToDestructiveMigrationFrom(dropAllTables = true, 1)
                .addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7)
                .build()

        @VisibleForTesting
        internal fun replaceInstanceForTest(testDb: GameLibraryDatabase?): GameLibraryDatabase? = synchronized(this) {
            val previous = instance
            instance = testDb
            previous
        }
    }
}

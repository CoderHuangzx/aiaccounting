package com.aiaccounting.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.aiaccounting.data.SeedData

@Database(
    entities = [
        AccountEntity::class,
        CategoryEntity::class,
        TransactionEntity::class,
        RawCaptureEntity::class,
        MerchantRuleEntity::class,
        SavedTransaction::class,
        SavedRule::class,
        RestorePoint::class,
    ],
    version = 7,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun transactionDao(): TransactionDao

    abstract fun categoryDao(): CategoryDao

    abstract fun accountDao(): AccountDao

    abstract fun rawCaptureDao(): RawCaptureDao

    abstract fun merchantRuleDao(): MerchantRuleDao

    abstract fun restoreDao(): RestoreDao

    companion object {
        private const val NAME = "aiaccounting.db"

        /** 仅新增恢复副本表，已有流水、分类与规则原样保留。 */
        internal val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE restore_point (id INTEGER NOT NULL PRIMARY KEY, recordCount INTEGER NOT NULL)")
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS restore_transactions (
                       id INTEGER NOT NULL PRIMARY KEY, type TEXT NOT NULL, amountCents INTEGER NOT NULL,
                       occurredAt INTEGER NOT NULL, categoryId INTEGER NOT NULL, accountId INTEGER NOT NULL,
                       merchant TEXT, note TEXT, source TEXT NOT NULL, dedupKey TEXT, status TEXT NOT NULL,
                       createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL)""",
                )
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS restore_rules (
                       id INTEGER NOT NULL PRIMARY KEY, pattern TEXT NOT NULL, categoryId INTEGER NOT NULL,
                       hitCount INTEGER NOT NULL, updatedAt INTEGER NOT NULL)""",
                )
            }
        }

        /** v1 → v2：新增通知原文留档表。老数据原样保留。 */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `raw_captures` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `packageName` TEXT NOT NULL,
                        `title` TEXT,
                        `text` TEXT,
                        `capturedAt` INTEGER NOT NULL,
                        `parsed` INTEGER NOT NULL,
                        `reason` TEXT
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_raw_captures_capturedAt` ON `raw_captures` (`capturedAt`)")
            }
        }

        /** v4 → v5：分类支持二级（子分类），parentId 为空表示一级分类。 */
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `categories` ADD COLUMN `parentId` INTEGER")
            }
        }

        /**
         * v5 → v6：把内置「娱乐」的子分类换成小米钱包的那一组
         * （棋牌桌游 / 演出 / 足浴按摩 / 运动健身 / 电影 / 约会 / 电子游戏）。
         *
         * 已有库的娱乐下原本是「电影 / 游戏 / 旅行」，seedSubCategories 看到有子分类就跳过，
         * 所以只在迁移里改一次：游戏直接改名为电子游戏（保留 id 和已有流水），
         * 没有任何流水引用的旧「旅行」移除，其余补进并按截图顺序排好。
         */
        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                fun idOf(sql: String, vararg args: Any?): Long? =
                    db.query(sql, args).use { cursor ->
                        if (cursor.moveToFirst()) cursor.getLong(0) else null
                    }

                val parentId = idOf(
                    "SELECT id FROM categories WHERE kind = 'EXPENSE' AND parentId IS NULL AND name = '娱乐' LIMIT 1",
                ) ?: return

                // 旧内置子分类「游戏」改名「电子游戏」，保留 id 与已引用它的流水
                val oldGame = idOf(
                    "SELECT id FROM categories WHERE parentId = ? AND name = '游戏' AND isBuiltIn = 1 LIMIT 1",
                    parentId,
                )
                val existingEGame = idOf(
                    "SELECT id FROM categories WHERE parentId = ? AND name = '电子游戏' LIMIT 1",
                    parentId,
                )
                if (oldGame != null && existingEGame == null) {
                    db.execSQL(
                        "UPDATE categories SET name = '电子游戏', emoji = '🎮' WHERE id = ?",
                        arrayOf<Any?>(oldGame),
                    )
                }

                // 旧「旅行」不再属于娱乐；仅在没有任何流水引用时移除，绝不丢用户已有的账
                db.execSQL(
                    "DELETE FROM categories WHERE parentId = ? AND name = '旅行' AND isBuiltIn = 1 " +
                        "AND NOT EXISTS (SELECT 1 FROM transactions t WHERE t.categoryId = categories.id)",
                    arrayOf<Any?>(parentId),
                )

                SeedData.entertainmentSubCategories.forEachIndexed { index, (name, emoji) ->
                    val existing = idOf(
                        "SELECT id FROM categories WHERE parentId = ? AND name = ? LIMIT 1",
                        parentId,
                        name,
                    )
                    if (existing == null) {
                        db.execSQL(
                            "INSERT INTO categories (name, emoji, kind, sortOrder, isBuiltIn, parentId) " +
                                "VALUES (?, ?, 'EXPENSE', ?, 1, ?)",
                            arrayOf<Any?>(name, emoji, index, parentId),
                        )
                    } else {
                        db.execSQL(
                            "UPDATE categories SET sortOrder = ?, emoji = ? WHERE id = ?",
                            arrayOf<Any?>(index, emoji, existing),
                        )
                    }
                }
            }
        }

        /** v3 → v4：分类增加「是否内置」标记，用户自建的分类才允许删除。 */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `categories` ADD COLUMN `isBuiltIn` INTEGER NOT NULL DEFAULT 1")
            }
        }

        /** v2 → v3：新增「商户 → 分类」学习表。 */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `merchant_rules` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `pattern` TEXT NOT NULL,
                        `categoryId` INTEGER NOT NULL,
                        `hitCount` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_merchant_rules_pattern` ON `merchant_rules` (`pattern`)")
            }
        }

        @Volatile
        private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    NAME,
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7)
                    .build()
                    .also { instance = it }
            }
    }
}

package com.aiaccounting.data

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aiaccounting.data.local.AppDatabase
import com.aiaccounting.data.local.MerchantRuleEntity
import com.aiaccounting.data.local.TransactionEntity
import com.aiaccounting.domain.TxType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 备份往返：导出 → 清空 → 导入，数据要能完整回来。 */
@RunWith(AndroidJUnit4::class)
class BackupRoundTripTest {

    private lateinit var db: AppDatabase
    private lateinit var repository: AccountingRepository

    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = AccountingRepository(db)
        runBlocking { repository.ensureSeeded() }
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun 导出再导入数据完整回来() = runBlocking {
        repository.addManualTransaction(
            type = TxType.EXPENSE,
            amountCents = 5250,
            categoryId = 1,
            accountId = 1,
            occurredAt = 1_700_000_000_000,
            note = "午饭",
        )
        repository.addManualTransaction(
            type = TxType.INCOME,
            amountCents = 800000,
            categoryId = 11,
            accountId = 2,
            occurredAt = 1_700_090_000_000,
        )

        val csv = repository.exportBackupCsv()
        val exported = csv.lineSequence().count { it.isNotBlank() } - 1
        assertEquals(2, exported)

        // 清空后恢复
        db.transactionDao().deleteAll()
        assertEquals(0, repository.transactionCount())

        val restored = repository.importBackupCsv(csv)
        assertEquals(2, restored)

        val txs = repository.observeTransactions().first()
        assertEquals(2, txs.size)
        val expense = txs.first { it.type == TxType.EXPENSE }
        assertEquals(5250L, expense.amountCents)
        assertEquals("餐饮", expense.categoryName)
        assertEquals("微信", expense.accountName)
        assertEquals("午饭", expense.note)
        assertTrue(txs.any { it.type == TxType.INCOME && it.amountCents == 800000L })
    }

    @Test
    fun 导入是覆盖而不是追加() = runBlocking {
        repository.addManualTransaction(
            type = TxType.EXPENSE,
            amountCents = 1000,
            categoryId = 1,
            accountId = 1,
        )
        val csv = repository.exportBackupCsv()

        repository.addManualTransaction(
            type = TxType.EXPENSE,
            amountCents = 2000,
            categoryId = 2,
            accountId = 1,
        )
        assertEquals(2, repository.transactionCount())

        val restored = repository.importBackupCsv(csv)
        assertEquals(1, restored)
        assertEquals(1, repository.transactionCount())
    }

    @Test
    fun 空备份或坏文件均不能清空原账本() = runBlocking {
        repository.addManualTransaction(
            type = TxType.EXPENSE,
            amountCents = 1000,
            categoryId = 1,
            accountId = 1,
        )
        val emptyCsv = "日期,类型,金额,分类,账户,商户,备注,来源,指纹\n"

        val before = db.transactionDao().all()
        listOf(emptyCsv, "", "bad", emptyCsv + "2026-11-20 09:31,支出,1,餐饮,无此账户,,,手动,").forEach {
            assertTrue(runCatching { repository.importBackupCsv(it) }.isFailure)
            assertEquals(before, db.transactionDao().all())
        }
    }

    private val old = "日期,类型,金额,分类,账户,商户,备注,来源,指纹\n" +
        "2026-11-20 09:30,支出,1.20,不存在的分类,微信,,,通知,key"

    private fun pending() = TransactionEntity(
        type = "EXPENSE", amountCents = 231, occurredAt = 1_700_123_456_789,
        categoryId = 1, accountId = 1, source = "NOTIFICATION", status = "PENDING",
        merchant = "咖啡", dedupKey = "trade-1",
    )

    @Test
    fun 预览不写入且待确认不会进入报表并可撤回到空账本() = runBlocking {
        val child = db.categoryDao().all().first { it.parentId == 1L }
        db.transactionDao().insert(pending().copy(categoryId = child.id))
        val backup = repository.exportBackupCsv()
        db.transactionDao().deleteAll()
        val preview = repository.previewRestore(backup)
        assertEquals(1, preview.pending)
        assertEquals(0, preview.fallbackCategories)
        assertEquals(0, repository.transactionCount())
        repository.applyRestore(preview)
        assertTrue(repository.observeTransactions().first().isEmpty())
        val restored = db.transactionDao().pending().single()
        assertEquals(child.id, restored.categoryId)
        assertEquals(1_700_123_456_789L, restored.occurredAt)
        assertEquals("trade-1", restored.dedupKey)
        assertEquals(0, repository.undoRestore(repository.previewUndo()))
        assertEquals(0, repository.transactionCount())
    }

    @Test
    fun 撤销完整还原流水和规则且副本不计入报表() = runBlocking {
        db.transactionDao().insert(pending())
        db.merchantRuleDao().upsert(MerchantRuleEntity(pattern = "咖啡", categoryId = 1, hitCount = 5))
        val before = db.transactionDao().all()
        val rules = db.merchantRuleDao().all()
        val preview = repository.previewRestore(old, "商户,分类,命中次数\n外卖,餐饮,3")
        assertEquals(1, preview.legacyNotifications)
        assertEquals(1, preview.fallbackCategories)
        assertEquals(before, db.transactionDao().all())
        assertEquals(rules, db.merchantRuleDao().all())
        repository.applyRestore(preview)
        assertEquals("外卖", db.merchantRuleDao().all().single().pattern)
        assertEquals(120L, db.transactionDao().pending().single().amountCents)
        assertEquals(1, repository.observeRollbackCount().first())
        assertEquals(1, repository.undoRestore(repository.previewUndo()))
        assertEquals(before, db.transactionDao().all())
        assertEquals(rules, db.merchantRuleDao().all())
        assertEquals(null, repository.observeRollbackCount().first())
        assertTrue(runCatching { repository.previewUndo() }.isFailure)
    }

    @Test
    fun 规则含同名分类需要完整路径且坏附件保留整份本机规则() = runBlocking {
        val other = db.categoryDao().all().first { it.kind == "EXPENSE" && it.name == "其他" }
        db.merchantRuleDao().upsert(MerchantRuleEntity(pattern = "商店", categoryId = other.id))
        assertEquals(1, repository.previewRestore(old, repository.exportRulesCsv()).ruleCount)
        val preview = repository.previewRestore(old, "商户,分类,命中次数\n外卖,餐饮,3\n商店,未知,1")
        assertEquals(null, preview.ruleCount)
        repository.applyRestore(preview)
        assertEquals("商店", db.merchantRuleDao().all().single().pattern)
    }

    @Test
    fun 预览期间有新消费时拒绝恢复和撤销() = runBlocking {
        val preview = repository.previewRestore(old)
        db.transactionDao().insert(pending())
        assertTrue(runCatching { repository.applyRestore(preview) }.isFailure)
        repository.importBackupCsv(old)
        val undo = repository.previewUndo()
        db.transactionDao().insert(pending())
        assertTrue(runCatching { repository.undoRestore(undo) }.isFailure)
        assertEquals(2, repository.transactionCount())
    }

    @Test
    fun 恢复中途写入失败不会丢失账本或旧副本() = runBlocking {
        db.transactionDao().insert(pending())
        repository.importBackupCsv(old)
        val before = db.transactionDao().all()
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_import BEFORE INSERT ON transactions BEGIN SELECT RAISE(ABORT,'test'); END",
        )
        assertTrue(runCatching { repository.importBackupCsv(old) }.isFailure)
        assertEquals(before, db.transactionDao().all())
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_import")
        repository.undoRestore(repository.previewUndo())
        assertEquals(231L, db.transactionDao().pending().single().amountCents)
    }

    @Test
    fun 数据库从六升级到七保留旧流水和状态() = runBlocking {
        val name = "test-migration-${java.util.UUID.randomUUID()}.db"
        try {
            val original = Room.databaseBuilder(context, AppDatabase::class.java, name).build()
            try {
                AccountingRepository(original).ensureSeeded()
                original.transactionDao().insert(pending())
            } finally {
                original.close()
            }
            // v7 仅新增以下三张表，去掉后作为真实的 v6 文件执行迁移和 Room 结构校验。
            context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use {
                it.execSQL("DROP TABLE restore_transactions")
                it.execSQL("DROP TABLE restore_rules")
                it.execSQL("DROP TABLE restore_point")
                it.version = 6
            }
            val migrated = Room.databaseBuilder(context, AppDatabase::class.java, name)
                .addMigrations(AppDatabase.MIGRATION_6_7).build()
            try {
                assertEquals(231L, migrated.transactionDao().pending().single().amountCents)
                assertEquals(null, migrated.restoreDao().savedCount())
                assertEquals(0, migrated.restoreDao().count())
            } finally {
                migrated.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}

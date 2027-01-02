package com.aiaccounting.data

import com.aiaccounting.data.local.AccountEntity
import com.aiaccounting.data.local.AppDatabase
import com.aiaccounting.data.local.CategoryEntity
import com.aiaccounting.data.local.MerchantRuleEntity
import com.aiaccounting.data.local.RawCaptureEntity
import com.aiaccounting.data.local.TransactionEntity
import com.aiaccounting.domain.SmartCategory
import com.aiaccounting.domain.BillRow
import com.aiaccounting.domain.BackupCsv
import com.aiaccounting.domain.DedupKey
import com.aiaccounting.domain.DiagnosticsCsv
import com.aiaccounting.domain.MerchantMatcher
import com.aiaccounting.domain.PaymentParser
import com.aiaccounting.domain.Tx
import com.aiaccounting.domain.TxSource
import com.aiaccounting.domain.TxType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.map
import androidx.room.withTransaction

class AccountingRepository(
    private val db: AppDatabase,
    private val now: () -> Long = System::currentTimeMillis,
) {

    private val transactionDao = db.transactionDao()
    private val categoryDao = db.categoryDao()
    private val accountDao = db.accountDao()
    private val rawCaptureDao = db.rawCaptureDao()
    private val merchantRuleDao = db.merchantRuleDao()

    /** 种子写入必须串行：Application、界面、后台服务会并发调用。 */
    private val seedMutex = kotlinx.coroutines.sync.Mutex()

    /**
     * 首次启动写入种子数据；已写过则什么都不做。
     *
     * 加锁是必要的：之前没锁，全新安装时分类被写了两遍（真机出现过 30 个分类）。
     */
    suspend fun ensureSeeded() = seedMutex.withLock {
        if (categoryDao.count() == 0) categoryDao.insertAll(SeedData.allCategories)
        if (accountDao.count() == 0) accountDao.insertAll(SeedData.accounts)
        seedSubCategories()
    }

    /** 给内置一级分类补上子分类；已经有过子分类的跳过。 */
    private suspend fun seedSubCategories() {
        val all = categoryDao.all()
        SeedData.subCategories.forEach { (parentName, children) ->
            val parent = all.firstOrNull { it.name == parentName && it.parentId == null } ?: return@forEach
            if (categoryDao.childCount(parent.id) > 0) return@forEach
            categoryDao.insertAll(
                children.mapIndexed { index, (name, emoji) ->
                    CategoryEntity(
                        name = name,
                        emoji = emoji,
                        kind = parent.kind,
                        sortOrder = index,
                        isBuiltIn = true,
                        parentId = parent.id,
                    )
                },
            )
        }
    }

    // ── 自动捕捉 ────────────────────────────────────────────────────────

    fun observePending(): Flow<List<Tx>> = combine(
        transactionDao.observePending(),
        categoryDao.observeAll(),
        accountDao.observeAll(),
    ) { transactions, categories, accounts ->
        val categoryMap = categories.associateBy { it.id }
        val accountMap = accounts.associateBy { it.id }
        transactions.map { entity ->
                        val category = categoryMap[entity.categoryId]
                        entity.toTx(
                            category = category,
                            account = accountMap[entity.accountId],
                            parentCategory = category?.parentId?.let { categoryMap[it] },
                        )
                    }
    }

    suspend fun confirmTransaction(id: Long) =
        transactionDao.updateStatus(id, "CONFIRMED", now())

    suspend fun ignoreTransaction(id: Long) = transactionDao.deleteById(id)

    suspend fun recordRawCapture(
        packageName: String,
        title: String?,
        text: String?,
        parsed: Boolean,
        reason: String? = null,
    ) {
        rawCaptureDao.insert(
            RawCaptureEntity(
                packageName = packageName,
                title = title,
                text = text,
                capturedAt = now(),
                parsed = parsed,
                reason = reason,
            ),
        )
    }

    suspend fun latestRawCaptures(limit: Int = 20): List<RawCaptureEntity> =
        rawCaptureDao.latest(limit)

    suspend fun accountIdByName(name: String): Long? =
        accountDao.all().firstOrNull { it.name == name }?.id

    suspend fun defaultCategoryId(type: TxType): Long? =
        categoryDao.byKind(type.name).firstOrNull { it.name == "其他" }?.id
            ?: categoryDao.byKind(type.name).firstOrNull()?.id

    // ── 商户 → 分类自学习 ───────────────────────────────────────────────

    /** 记住「这个商户属于哪个分类」。商户名为空或归一化后为空就跳过。 */
    suspend fun saveMerchantRule(merchant: String?, categoryId: Long) {
        val pattern = MerchantMatcher.normalize(merchant.orEmpty())
        if (pattern.isEmpty()) return
        val existing = merchantRuleDao.all().firstOrNull { it.pattern == pattern }
        merchantRuleDao.upsert(
            MerchantRuleEntity(
                id = existing?.id ?: 0,
                pattern = pattern,
                categoryId = categoryId,
                hitCount = (existing?.hitCount ?: 0) + 1,
                updatedAt = now(),
            ),
        )
    }

    /** 用户修正优先。子类不存在时回到对应一级，绝不跨收支方向或跨父类。 */
    suspend fun resolveCategoryId(
        merchant: String?,
        type: TxType,
        description: String? = null,
        categoryHint: String? = null,
    ): Long? {
        val categories = categoryDao.byKind(type.name)
        val ids = categories.mapTo(mutableSetOf()) { it.id }
        val rules = merchantRuleDao.all().filter { it.categoryId in ids }
            .map { MerchantMatcher.Rule(it.pattern, it.categoryId) }
        MerchantMatcher.bestMatch(rules, merchant)?.let { return it }
        val path = SmartCategory.suggest(type, merchant, description, categoryHint)
        val parent = categories.firstOrNull { it.parentId == null && it.name == path?.parent }
        if (parent != null) {
            return categories.firstOrNull { it.parentId == parent.id && it.name == path?.child }?.id ?: parent.id
        }
        return categories.firstOrNull { it.parentId == null && it.name == "其他" }?.id
            ?: categories.firstOrNull { it.parentId == null }?.id
    }

    suspend fun merchantRuleCount(): Int = merchantRuleDao.count()

    // ── 账单导入 ────────────────────────────────────────────────────────

    data class BillImportPreview(
        val total: Int,
        val importable: List<BillRow>,
        val duplicates: Int,
    )

    /** 先算一遍「能导几笔、重复几笔」，让用户确认后再落库。 */
    suspend fun previewBillImport(
        rows: List<BillRow>,
        windowMillis: Long = IMPORT_WINDOW_MS,
        accountName: String = "支付宝",
    ): BillImportPreview {
        val account = requireNotNull(accountIdByName(accountName)) { "未找到对应账户" }
        val seen = mutableSetOf<String>()
        val importable = rows.filter { row ->
            val key = DedupKey.stable(row.tradeNo, account, row.type)
            val identity = key ?: listOf(row.type, row.occurredAt, row.amountCents, row.counterparty, row.description).toString()
            seen.add(identity) && !alreadyImported(row, key, account, windowMillis)
        }
        return BillImportPreview(
            total = rows.size,
            importable = importable,
            duplicates = rows.size - importable.size,
        )
    }

    /** 落库：来源标记 IMPORT，直接确认（账单本身就是已完成的交易）。 */
    suspend fun applyBillImport(
        rows: List<BillRow>,
        accountName: String = "支付宝",
    ): Int {
        if (rows.isEmpty()) return 0
        ensureSeeded()
        val accountId = accountIdByName(accountName)
            ?: error("未找到对应账户")

        var inserted = 0
        db.withTransaction {
            rows.forEach { row ->
                val key = DedupKey.stable(row.tradeNo, accountId, row.type)
                // 预览期间可能已收到支付通知，写入前再次核对。
                if (alreadyImported(row, key, accountId, IMPORT_WINDOW_MS)) return@forEach
                val merchant = row.counterparty ?: row.description
                val categoryId = resolveCategoryId(merchant, row.type, row.description, row.categoryHint) ?: return@forEach
                transactionDao.insert(
                    TransactionEntity(
                        type = row.type.name,
                        amountCents = row.amountCents,
                        occurredAt = row.occurredAt,
                        categoryId = categoryId,
                        accountId = accountId,
                        merchant = merchant,
                        note = row.description?.takeIf { it != row.counterparty },
                        source = TxSource.IMPORT.name,
                        dedupKey = key,
                        status = "CONFIRMED",
                    ),
                )
                inserted++
            }
        }
        return inserted
    }

    private suspend fun alreadyImported(row: BillRow, key: String?, account: Long, window: Long): Boolean {
        if (key != null && transactionDao.findByDedupKey(key) != null) return true
        val near = transactionDao.candidates(
            row.amountCents, row.type.name, account, row.occurredAt - window, row.occurredAt + window,
        )
        return near.any { old ->
            if (old.source == TxSource.IMPORT.name && key == null) {
                old.occurredAt == row.occurredAt && old.merchant == (row.counterparty ?: row.description) &&
                    old.note == row.description?.takeIf { it != row.counterparty }
            } else {
                matches(old, key, row.tradeNo, row.counterparty, row.occurredAt, window)
            }
        }
    }

    fun observeTransactions(): Flow<List<Tx>> = combine(
        transactionDao.observeAll(),
        categoryDao.observeAll(),
        accountDao.observeAll(),
    ) { transactions, categories, accounts ->
        val categoryMap = categories.associateBy { it.id }
        val accountMap = accounts.associateBy { it.id }
        transactions.map { entity ->
                        val category = categoryMap[entity.categoryId]
                        entity.toTx(
                            category = category,
                            account = accountMap[entity.accountId],
                            parentCategory = category?.parentId?.let { categoryMap[it] },
                        )
                    }
    }

    fun observeCategories(kind: TxType): Flow<List<CategoryEntity>> =
        categoryDao.observeByKind(kind.name)

    /** 一级分类（记账页先展示这一层）。 */
    fun observeTopLevel(kind: TxType): Flow<List<CategoryEntity>> =
        categoryDao.observeTopLevel(kind.name)

    fun observeChildren(parentId: Long): Flow<List<CategoryEntity>> =
        categoryDao.observeChildren(parentId)

    suspend fun childrenOf(parentId: Long): List<CategoryEntity> = categoryDao.childrenOf(parentId)

    fun observeAccounts(): Flow<List<AccountEntity>> = accountDao.observeAll()

    suspend fun categoriesOf(kind: TxType): List<CategoryEntity> = categoryDao.byKind(kind.name)

    // ── 分类管理 ────────────────────────────────────────────────────────

    /** 新建分类。同一层里重名、或名字为空时返回 null。 */
    suspend fun addCategory(
        name: String,
        emoji: String,
        kind: TxType,
        parentId: Long? = null,
    ): CategoryEntity? {
        val trimmed = name.trim().take(8)
        if (trimmed.isEmpty()) return null
        val siblings = categoryDao.byKind(kind.name).filter { it.parentId == parentId }
        if (siblings.any { it.name == trimmed }) return null
        val id = categoryDao.insert(
            CategoryEntity(
                name = trimmed,
                emoji = emoji,
                kind = kind.name,
                sortOrder = siblings.size,
                isBuiltIn = false,
                parentId = parentId,
            ),
        )
        return categoryDao.findById(id)
    }

    /** 改名 / 换图标。 */
    suspend fun updateCategory(id: Long, name: String, emoji: String): Boolean {
        val existing = categoryDao.findById(id) ?: return false
        val trimmed = name.trim().take(8)
        if (trimmed.isEmpty()) return false
        categoryDao.update(existing.copy(name = trimmed, emoji = emoji))
        return true
    }

    /** 删除分类；有子分类或有记录时拒绝，避免把账目变成孤儿。 */
    suspend fun deleteCategory(id: Long): DeleteCategoryResult {
        val existing = categoryDao.findById(id) ?: return DeleteCategoryResult.NotFound
        if (existing.isBuiltIn) return DeleteCategoryResult.BuiltIn
        val children = categoryDao.childCount(id)
        if (children > 0) return DeleteCategoryResult.HasChildren(children)
        val used = categoryDao.usageCountWithChildren(id)
        if (used > 0) return DeleteCategoryResult.InUse(used)
        categoryDao.deleteById(id)
        return DeleteCategoryResult.Deleted
    }

    suspend fun categoryUsage(id: Long): Int = categoryDao.usageCount(id)

    /** 已学习的商户规则（设置里可查看、可删除）。 */
    suspend fun merchantRules(): List<MerchantRuleEntity> = merchantRuleDao.all()

    fun observeMerchantRules(): Flow<List<MerchantRuleEntity>> = merchantRuleDao.observeAll()

    // ── 诊断数据（商户规则 / 捕捉日志）─────────────────────────────────

    /** 导出「商户 → 分类」规则，供云备份使用。 */
    suspend fun exportRulesCsv(): String {
        val categories = categoryDao.all().associateBy { it.id }
        val rows = merchantRuleDao.all()
            .sortedByDescending { it.hitCount }
            .map { rule ->
                DiagnosticsCsv.RuleRow(
                    merchant = rule.pattern,
                    categoryName = categories[rule.categoryId]?.name ?: "其他",
                    hitCount = rule.hitCount,
                )
            }
        return DiagnosticsCsv.encodeRules(rows)
    }

    /**
     * 导入商户规则。按分类名匹配到本机分类，整表替换（规则本来就是学习结果，不需要合并）。
     * @return 实际写入的条数
     */
    suspend fun importRulesCsv(text: String): Int {
        val rows = runCatching { DiagnosticsCsv.decodeRules(text) }.getOrNull() ?: return 0
        if (rows.isEmpty()) return 0
        val categories = categoryDao.all()
        var imported = 0
        db.withTransaction {
            merchantRuleDao.clear()
            rows.forEach { row ->
                val category = categories.firstOrNull { it.name == row.categoryName } ?: return@forEach
                merchantRuleDao.upsert(
                    MerchantRuleEntity(
                        pattern = row.merchant,
                        categoryId = category.id,
                        hitCount = row.hitCount,
                        updatedAt = now(),
                    ),
                )
                imported++
            }
        }
        return imported
    }

    /** 导出最近的捕捉日志（诊断用，不进自动备份）。 */
    suspend fun exportCapturesCsv(limit: Int = 300): String {
        val rows = rawCaptureDao.latest(limit).map { capture ->
            DiagnosticsCsv.CaptureRow(
                capturedAt = capture.capturedAt,
                appLabel = PaymentParser.channelOf(capture.packageName).label,
                packageName = capture.packageName,
                title = capture.title,
                text = capture.text,
                parsed = capture.parsed,
                reason = capture.reason,
            )
        }
        return DiagnosticsCsv.encodeCaptures(rows.sortedBy { it.capturedAt })
    }

    suspend fun deleteMerchantRule(pattern: String) {
        merchantRuleDao.deleteByPattern(pattern)
    }

    sealed interface DeleteCategoryResult {
        data object Deleted : DeleteCategoryResult
        data object BuiltIn : DeleteCategoryResult
        data object NotFound : DeleteCategoryResult
        data class InUse(val count: Int) : DeleteCategoryResult
        data class HasChildren(val count: Int) : DeleteCategoryResult
    }

    suspend fun accounts(): List<AccountEntity> = accountDao.all()

    /** 手动记一笔。手动录入没有渠道单号，dedupKey 留空。 */
    suspend fun addManualTransaction(
        type: TxType,
        amountCents: Long,
        categoryId: Long,
        accountId: Long,
        occurredAt: Long = now(),
        merchant: String? = null,
        note: String? = null,
    ): Long = transactionDao.insert(
        TransactionEntity(
            type = type.name,
            amountCents = amountCents,
            occurredAt = occurredAt,
            categoryId = categoryId,
            accountId = accountId,
            merchant = merchant,
            note = note,
            source = TxSource.MANUAL.name,
            dedupKey = null,
            status = "CONFIRMED",
        ),
    )

    /**
     * 编辑已有记录：只改用户可改的字段，来源、去重指纹、**商户名**保持原样。
     * 分类被改过的话，顺手把这个商户 → 分类记下来（自学习）。
     */
    suspend fun updateTransaction(
        id: Long,
        type: TxType,
        amountCents: Long,
        categoryId: Long,
        accountId: Long,
        occurredAt: Long,
        note: String? = null,
    ) {
        val existing = transactionDao.findById(id) ?: return
        transactionDao.update(
            existing.copy(
                type = type.name,
                amountCents = amountCents,
                categoryId = categoryId,
                accountId = accountId,
                occurredAt = occurredAt,
                note = note,
                updatedAt = now(),
            ),
        )
        if (existing.categoryId != categoryId) {
            saveMerchantRule(existing.merchant, categoryId)
        }
    }

    suspend fun deleteTransaction(id: Long) = transactionDao.deleteById(id)

    /**
     * 自动捕捉（通知 / 导入）入库入口。
     * 命中已有指纹时直接返回已有记录的 id，不重复插入——这是三路来源收敛的关键。
     */
    suspend fun addCapturedTransaction(
        type: TxType,
        amountCents: Long,
        categoryId: Long,
        accountId: Long,
        occurredAt: Long,
        merchant: String?,
        note: String? = null,
        source: TxSource = TxSource.NOTIFICATION,
        tradeNo: String? = null,
        orderNo: String? = null,
    ): Long = db.withTransaction {
        val stable = DedupKey.stable(tradeNo, accountId, type)
            ?: DedupKey.stable(orderNo, accountId, type, order = true)
        if (stable != null) transactionDao.findByDedupKey(stable)?.let { return@withTransaction it.id }

        val candidates = transactionDao.candidates(
            amountCents, type.name, accountId, occurredAt - CROSS_SOURCE_WINDOW_MS, occurredAt + CROSS_SOURCE_WINDOW_MS,
        )
        val duplicate = candidates.asSequence().filter { it.source != TxSource.MANUAL.name }
            .filter { matches(it, stable, tradeNo, merchant, occurredAt, CAPTURE_WINDOW_MS, note) }
            .minByOrNull { kotlin.math.abs(it.occurredAt - occurredAt) }
        if (duplicate != null) {
            // 先到的通知可能只有平台名，后到的详情能补上商户和单号。已确认的内容不自动改写。
            val richer = duplicate.status == "PENDING" && isGeneric(duplicate.merchant) && !isGeneric(merchant)
            val upgradeKey = stable != null && duplicate.dedupKey?.startsWith("auto:") == true
            if (richer || upgradeKey) {
                transactionDao.update(duplicate.copy(
                    merchant = if (richer) merchant else duplicate.merchant,
                    categoryId = if (richer) categoryId else duplicate.categoryId,
                    dedupKey = if (upgradeKey) stable else duplicate.dedupKey,
                ))
            }
            return@withTransaction duplicate.id
        }

        val key = stable ?: DedupKey.fallback(amountCents, occurredAt, merchant)
        transactionDao.insert(
            TransactionEntity(
                type = type.name,
                amountCents = amountCents,
                occurredAt = occurredAt,
                categoryId = categoryId,
                accountId = accountId,
                merchant = merchant,
                note = note,
                source = source.name,
                dedupKey = key,
                status = "PENDING",
            ),
        )
    }

    suspend fun transactionCount(): Int = transactionDao.count()

    /** 待确认条数（收件箱角标与通知用）。 */
    suspend fun pendingCount(): Int = transactionDao.pending().size

    suspend fun pendingList(): List<TransactionEntity> = transactionDao.pending()

    /** 候选已限定金额、收支方向和账户。不同明确商户或同类单号有冲突时绝不合并。 */
    private fun matches(
        old: TransactionEntity,
        key: String?,
        tradeNo: String?,
        merchant: String?,
        occurredAt: Long,
        window: Long,
        note: String? = null,
    ): Boolean {
        val previous = old.dedupKey.orEmpty()
        if (key != null) {
            if (previous.startsWith(key.substringBefore(':') + ":")) return previous == key
            if (previous.startsWith("ch:") && tradeNo != null) return previous == DedupKey.fromChannel(tradeNo)
        }
        val oldName = MerchantMatcher.normalize(old.merchant.orEmpty())
        val newName = MerchantMatcher.normalize(merchant.orEmpty())
        if (kotlin.math.abs(occurredAt - old.occurredAt) > window) {
            // 兼容美团通知先到、稍后打开无店名的订单页。其他消费不能仅凭同额延长到两小时。
            return (oldName == "美团" && newName.isEmpty() && note?.startsWith("读屏：") == true) ||
                (newName == "美团" && oldName.isEmpty() && old.note?.startsWith("读屏：") == true)
        }
        if (isGeneric(oldName) || isGeneric(newName)) return true
        return oldName == newName || oldName.substringBefore('(') == newName.substringBefore('(')
    }

    private fun isGeneric(merchant: String?) = merchant.isNullOrBlank() || merchant in PLATFORM_NAMES

    private companion object {
        val PLATFORM_NAMES = PaymentParser.Channel.entries.map { it.label }.toSet() + "微信支付"
        const val CAPTURE_WINDOW_MS = 90_000L
        const val IMPORT_WINDOW_MS = 10 * 60_000L
        const val CROSS_SOURCE_WINDOW_MS = 2 * 60 * 60 * 1000L
    }

    /** 导出全部流水为 CSV 文本（用分类名/账户名，换设备也能恢复）。 */
    suspend fun exportBackupCsv(): String {
        val categories = categoryDao.all().associateBy { it.id }
        val accounts = accountDao.all().associateBy { it.id }
        val rows = transactionDao.all().map { entity ->
            BackupCsv.Row(
                occurredAt = entity.occurredAt,
                type = runCatching { TxType.valueOf(entity.type) }.getOrDefault(TxType.EXPENSE),
                amountCents = entity.amountCents,
                category = categories[entity.categoryId]?.name ?: "其他",
                account = accounts[entity.accountId]?.name ?: "现金",
                merchant = entity.merchant,
                note = entity.note,
                source = runCatching { TxSource.valueOf(entity.source) }.getOrDefault(TxSource.MANUAL),
                dedupKey = entity.dedupKey,
            )
        }
        return BackupCsv.encode(rows)
    }

    /**
     * 用备份文件覆盖当前流水（原子操作：先清空再写入）。
     * @return 写入的条数
     */
    suspend fun importBackupCsv(text: String): Int {
        val rows = BackupCsv.decode(text)
        val categories = categoryDao.all()
        val accounts = accountDao.all()

        fun resolveCategory(name: String, type: TxType): Long? =
            categories.firstOrNull { it.name == name && it.kind == type.name }?.id
                ?: categories.firstOrNull { it.name == "其他" && it.kind == type.name }?.id
                ?: categories.firstOrNull { it.kind == type.name }?.id

        fun resolveAccount(name: String): Long? =
            accounts.firstOrNull { it.name == name }?.id ?: accounts.firstOrNull()?.id

        db.withTransaction {
            transactionDao.deleteAll()
            rows.forEach { row ->
                val categoryId = resolveCategory(row.category, row.type) ?: return@forEach
                val accountId = resolveAccount(row.account) ?: return@forEach
                transactionDao.insert(
                    TransactionEntity(
                        type = row.type.name,
                        amountCents = row.amountCents,
                        occurredAt = row.occurredAt,
                        categoryId = categoryId,
                        accountId = accountId,
                        merchant = row.merchant,
                        note = row.note,
                        source = row.source.name,
                        dedupKey = row.dedupKey,
                        status = "CONFIRMED",
                    ),
                )
            }
        }
        return rows.size
    }

    private fun TransactionEntity.toTx(
        category: CategoryEntity?,
        account: AccountEntity?,
        parentCategory: CategoryEntity? = null,
    ): Tx = Tx(
        id = id,
        type = runCatching { TxType.valueOf(type) }.getOrDefault(TxType.EXPENSE),
        amountCents = amountCents,
        occurredAt = occurredAt,
        categoryId = categoryId,
        categoryName = category?.name ?: "未分类",
        categoryEmoji = category?.emoji ?: "❓",
        parentCategoryName = parentCategory?.name,
        parentCategoryEmoji = parentCategory?.emoji,
        accountId = accountId,
        accountName = account?.name ?: "未知账户",
        merchant = merchant,
        note = note,
        source = runCatching { TxSource.valueOf(source) }.getOrDefault(TxSource.MANUAL),
    )
}

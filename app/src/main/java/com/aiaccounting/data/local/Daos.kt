package com.aiaccounting.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

private const val TX_COLUMNS = "id,type,amountCents,occurredAt,categoryId,accountId,merchant,note,source,dedupKey,status,createdAt,updatedAt"
private const val RULE_COLUMNS = "id,pattern,categoryId,hitCount,updatedAt"

@Dao
interface RestoreDao {
    @Query("SELECT recordCount FROM restore_point WHERE id = 1")
    fun observeCount(): Flow<Int?>

    @Query("SELECT recordCount FROM restore_point WHERE id = 1")
    suspend fun savedCount(): Int?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun mark(point: RestorePoint)

    @Query("DELETE FROM restore_point")
    suspend fun forget()

    @Query("SELECT COUNT(*) FROM restore_transactions")
    suspend fun count(): Int

    @Query("DELETE FROM restore_transactions")
    suspend fun clearTransactions()

    @Query("DELETE FROM restore_rules")
    suspend fun clearRules()

    @Query("INSERT INTO restore_transactions ($TX_COLUMNS) SELECT $TX_COLUMNS FROM transactions")
    suspend fun saveTransactions()

    @Query("INSERT INTO restore_rules ($RULE_COLUMNS) SELECT $RULE_COLUMNS FROM merchant_rules")
    suspend fun saveRules()

    @Query("INSERT INTO transactions ($TX_COLUMNS) SELECT $TX_COLUMNS FROM restore_transactions")
    suspend fun restoreTransactions()

    @Query("INSERT INTO merchant_rules ($RULE_COLUMNS) SELECT $RULE_COLUMNS FROM restore_rules")
    suspend fun restoreRules()

    @Query("""SELECT COUNT(*) FROM (
        SELECT categoryId FROM restore_transactions UNION SELECT categoryId FROM restore_rules
    ) WHERE categoryId NOT IN (SELECT id FROM categories)""")
    suspend fun missingCategories(): Int
}

@Dao
interface TransactionDao {

    /** 正式账本只包含已确认的记录；待确认的走 [observePending]。 */
    @Query("SELECT * FROM transactions WHERE status = 'CONFIRMED' ORDER BY occurredAt DESC, id DESC")
    fun observeAll(): Flow<List<TransactionEntity>>

    @Query("SELECT * FROM transactions ORDER BY occurredAt DESC, id DESC")
    suspend fun all(): List<TransactionEntity>

    @Insert
    suspend fun insert(entity: TransactionEntity): Long

    @Update
    suspend fun update(entity: TransactionEntity)

    @Query("DELETE FROM transactions WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("SELECT * FROM transactions WHERE id = :id")
    suspend fun findById(id: Long): TransactionEntity?

    @Query("SELECT * FROM transactions WHERE dedupKey = :key LIMIT 1")
    suspend fun findByDedupKey(key: String): TransactionEntity?

    @Query(
        "SELECT * FROM transactions WHERE amountCents = :amount AND type = :type " +
            "AND accountId = :account AND occurredAt BETWEEN :from AND :to ORDER BY occurredAt DESC",
    )
    suspend fun candidates(amount: Long, type: String, account: Long, from: Long, to: Long): List<TransactionEntity>

    @Query("SELECT COUNT(*) FROM transactions")
    suspend fun count(): Int

    @Query("DELETE FROM transactions")
    suspend fun deleteAll()

    @Query("SELECT * FROM transactions WHERE status = 'PENDING' ORDER BY occurredAt DESC, id DESC")
    fun observePending(): Flow<List<TransactionEntity>>

    @Query("SELECT * FROM transactions WHERE status = 'PENDING' ORDER BY occurredAt DESC, id DESC")
    suspend fun pending(): List<TransactionEntity>

    @Query("UPDATE transactions SET status = :status, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateStatus(id: Long, status: String, updatedAt: Long)
}

@Dao
interface RawCaptureDao {
    @Insert
    suspend fun insert(entity: RawCaptureEntity): Long

    @Query("SELECT * FROM raw_captures ORDER BY capturedAt DESC LIMIT :limit")
    suspend fun latest(limit: Int): List<RawCaptureEntity>

    @Query("SELECT * FROM raw_captures ORDER BY capturedAt DESC LIMIT :limit")
    fun observeLatest(limit: Int): Flow<List<RawCaptureEntity>>

    @Query("DELETE FROM raw_captures")
    suspend fun clear()
}

@Dao
interface MerchantRuleDao {

    @Query("SELECT * FROM merchant_rules")
    suspend fun all(): List<MerchantRuleEntity>

    @Query("SELECT * FROM merchant_rules ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<MerchantRuleEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: MerchantRuleEntity)

    @Query("DELETE FROM merchant_rules WHERE pattern = :pattern")
    suspend fun deleteByPattern(pattern: String)

    @Query("DELETE FROM merchant_rules")
    suspend fun clear()

    @Query("SELECT COUNT(*) FROM merchant_rules")
    suspend fun count(): Int
}

@Dao
interface CategoryDao {

    @Query("SELECT * FROM categories ORDER BY sortOrder, id")
    fun observeAll(): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories WHERE kind = :kind ORDER BY sortOrder, id")
    fun observeByKind(kind: String): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories WHERE kind = :kind ORDER BY sortOrder, id")
    suspend fun byKind(kind: String): List<CategoryEntity>

    /** 只取一级分类（没有父级的）。 */
    @Query("SELECT * FROM categories WHERE kind = :kind AND parentId IS NULL ORDER BY sortOrder, id")
    fun observeTopLevel(kind: String): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories WHERE parentId = :parentId ORDER BY sortOrder, id")
    fun observeChildren(parentId: Long): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories WHERE parentId = :parentId ORDER BY sortOrder, id")
    suspend fun childrenOf(parentId: Long): List<CategoryEntity>

    @Query("SELECT COUNT(*) FROM categories WHERE parentId = :parentId")
    suspend fun childCount(parentId: Long): Int

    /** 一级分类自己的记录 + 所有子分类的记录。 */
    @Query(
        "SELECT COUNT(*) FROM transactions WHERE categoryId = :categoryId " +
            "OR categoryId IN (SELECT id FROM categories WHERE parentId = :categoryId)",
    )
    suspend fun usageCountWithChildren(categoryId: Long): Int

    @Query("SELECT * FROM categories ORDER BY sortOrder, id")
    suspend fun all(): List<CategoryEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(items: List<CategoryEntity>)

    @Insert
    suspend fun insert(item: CategoryEntity): Long

    @Update
    suspend fun update(item: CategoryEntity)

    @Query("DELETE FROM categories WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("SELECT * FROM categories WHERE id = :id")
    suspend fun findById(id: Long): CategoryEntity?

    /** 该分类下有多少笔记录，删除前用来保护。 */
    @Query("SELECT COUNT(*) FROM transactions WHERE categoryId = :categoryId")
    suspend fun usageCount(categoryId: Long): Int

    @Query("SELECT COALESCE(MAX(sortOrder), 0) FROM categories WHERE kind = :kind")
    suspend fun maxSortOrder(kind: String): Int

    @Query("SELECT COUNT(*) FROM categories")
    suspend fun count(): Int
}

@Dao
interface AccountDao {

    @Query("SELECT * FROM accounts ORDER BY sortOrder, id")
    fun observeAll(): Flow<List<AccountEntity>>

    @Query("SELECT * FROM accounts ORDER BY sortOrder, id")
    suspend fun all(): List<AccountEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(items: List<AccountEntity>)

    @Query("SELECT COUNT(*) FROM accounts")
    suspend fun count(): Int
}

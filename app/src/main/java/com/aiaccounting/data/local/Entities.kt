package com.aiaccounting.data.local

import androidx.room.Entity
import androidx.room.Embedded
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.RoomWarnings

@Entity(tableName = "accounts")
data class AccountEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val emoji: String,
    val sortOrder: Int = 0,
    val archived: Boolean = false,
)

@Entity(tableName = "categories", indices = [Index("kind")])
data class CategoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val emoji: String,
    val kind: String,
    val sortOrder: Int = 0,
    /** 内置分类：允许改名换图标，但不允许删除；用户自己加的为 false。 */
    val isBuiltIn: Boolean = true,
    /** 二级分类指向的一级分类 id；null 表示它本身就是一级分类。 */
    val parentId: Long? = null,
)

/**
 * 一条流水。
 *
 * 与 MVP 文档对齐的字段：
 * - [source] 手动 / 通知 / 导入，三路来源共用一张表；
 * - [dedupKey] 去重指纹，通知与导入必须写入，手动可空；
 * - [status] PENDING 表示还待在收件箱里确认，手动记账直接 CONFIRMED。
 */
@Entity(
    tableName = "transactions",
    indices = [Index("occurredAt"), Index("categoryId"), Index("dedupKey")],
)
data class TransactionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val type: String,
    val amountCents: Long,
    val occurredAt: Long,
    val categoryId: Long,
    val accountId: Long,
    val merchant: String? = null,
    val note: String? = null,
    val source: String = "MANUAL",
    val dedupKey: String? = null,
    val status: String = "CONFIRMED",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

/**
 * 通知原文留档。
 *
 * 支付 App 的通知文案会随版本变化，规则调歪了必须有原始文本才能回溯，
 * 否则「为什么这笔没记上」永远查不清。
 */
@Entity(tableName = "raw_captures", indices = [Index("capturedAt")])
data class RawCaptureEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val packageName: String,
    val title: String?,
    val text: String?,
    val capturedAt: Long,
    val parsed: Boolean,
    val reason: String? = null,
)

/**
 * 商户 → 分类的学习结果。
 *
 * 用户改过一次某商户的分类，就往这里记一条；下次该商户再进来直接落到对应分类，
 * 不用再手工挑。pattern 存归一化后的商户名，天然去重。
 */
@Entity(tableName = "merchant_rules", indices = [Index(value = ["pattern"], unique = true)])
data class MerchantRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val pattern: String,
    val categoryId: Long,
    val hitCount: Int = 1,
    val updatedAt: Long = System.currentTimeMillis(),
)

/** 单次恢复前的本机副本，独立于流水表，不参与查询、报表和导出。 */
// 只整表复制，不需要业务索引。原始 id 作为普通主键，恢复时不会自动重新分配。
@Suppress(RoomWarnings.INDEX_FROM_EMBEDDED_ENTITY_IS_DROPPED, RoomWarnings.PRIMARY_KEY_FROM_EMBEDDED_IS_DROPPED)
@Entity(tableName = "restore_transactions", primaryKeys = ["id"])
data class SavedTransaction(@Embedded val original: TransactionEntity)

@Suppress(RoomWarnings.INDEX_FROM_EMBEDDED_ENTITY_IS_DROPPED, RoomWarnings.PRIMARY_KEY_FROM_EMBEDDED_IS_DROPPED)
@Entity(tableName = "restore_rules", primaryKeys = ["id"])
data class SavedRule(@Embedded val original: MerchantRuleEntity)

/** 空账本也可以作为撤销目标。 */
@Entity(tableName = "restore_point")
data class RestorePoint(@PrimaryKey val id: Int = 1, val recordCount: Int)



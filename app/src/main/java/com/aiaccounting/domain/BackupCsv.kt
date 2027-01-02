package com.aiaccounting.domain

import com.aiaccounting.core.Money
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 备份文件（CSV）的编解码。
 *
 * 刻意用「分类名 / 账户名」而不是内部 id：导出的文件能直接用 Excel 打开看，
 * 换设备恢复时也不依赖某台机器上的自增 id。
 *
 * 纯 Kotlin，不碰 Android API，方便单元测试。
 */
object BackupCsv {

    const val HEADER = "日期,类型,金额,分类,账户,商户,备注,来源,指纹,状态,一级分类"

    private val DATE_FORMAT = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm[:ss[.SSS]]")
        .withResolverStyle(java.time.format.ResolverStyle.STRICT)

    /** 一行备份数据。 */
    data class Row(
        val occurredAt: Long,
        val type: TxType,
        val amountCents: Long,
        val category: String,
        val account: String,
        val merchant: String?,
        val note: String?,
        val source: TxSource,
        val dedupKey: String?,
        val pending: Boolean = false,
        val parent: String? = null,
        val legacyNotification: Boolean = false,
    )

    fun encode(rows: List<Row>, zone: ZoneId = ZoneId.systemDefault()): String = buildString {
        appendLine(HEADER)
        rows.forEach { row ->
            val date = Instant.ofEpochMilli(row.occurredAt).atZone(zone).format(DATE_FORMAT)
            val cells = listOf(
                date,
                when (row.type) {
                    TxType.EXPENSE -> "支出"
                    TxType.INCOME -> "收入"
                },
                Money.plain(row.amountCents),
                row.category,
                row.account,
                row.merchant.orEmpty(),
                row.note.orEmpty(),
                when (row.source) {
                    TxSource.MANUAL -> "手动"
                    TxSource.NOTIFICATION -> "通知"
                    TxSource.IMPORT -> "导入"
                },
                row.dedupKey.orEmpty(),
                if (row.pending) "待确认" else "已确认",
                row.parent.orEmpty(),
            )
            appendLine(CsvCodec.encodeRow(cells))
        }
    }

    /**
     * 解析备份文件。跳过空行；格式不对的行直接报错，避免「静默丢数据」。
     * @throws IllegalArgumentException 带行号说明
     */
    fun decode(text: String, zone: ZoneId = ZoneId.systemDefault()): List<Row> {
        val records = CsvCodec.parseNonBlank(text)
            .mapIndexed { index, cells -> index + 1 to cells }
        if (records.isEmpty()) return emptyList()

        val headerCells = records.first().second.map { it.trim().removePrefix("\uFEFF") }
        val expected = HEADER.split(',')
        require(headerCells.size in 5..expected.size && headerCells == expected.take(headerCells.size)) {
            "不是有效的备份文件，请检查表头"
        }

        return records.drop(1).map { (lineNo, cells) ->
            require(cells.size == headerCells.size) { "第 $lineNo 行列数与表头不符" }
            runCatching {
                val source = when (cells.getOrNull(7)?.trim()) {
                    "通知", "NOTIFICATION" -> TxSource.NOTIFICATION
                    "导入", "IMPORT" -> TxSource.IMPORT
                    null, "", "手动", "MANUAL" -> TxSource.MANUAL
                    else -> error("未知来源")
                }
                val pending = when (cells.getOrNull(9)?.trim()) {
                    "待确认", "PENDING" -> true
                    "已确认", "CONFIRMED" -> false
                    null -> source == TxSource.NOTIFICATION
                    else -> error("未知确认状态")
                }
                Row(
                    occurredAt = LocalDateTime.parse(cells[0].trim(), DATE_FORMAT)
                        .atZone(zone).toInstant().toEpochMilli(),
                    type = when (cells[1].trim()) {
                        "支出", "EXPENSE" -> TxType.EXPENSE
                        "收入", "INCOME" -> TxType.INCOME
                        else -> throw IllegalArgumentException("未知类型 ${cells[1]}")
                    },
                    amountCents = parseAmount(cells[2].trim()),
                    category = cells[3].trim().ifBlank { "其他" },
                    account = cells[4].trim().ifBlank { "现金" },
                    merchant = cells.getOrNull(5)?.trim()?.takeIf { it.isNotEmpty() },
                    note = cells.getOrNull(6)?.trim()?.takeIf { it.isNotEmpty() },
                    source = source,
                    dedupKey = cells.getOrNull(8)?.trim()?.takeIf { it.isNotEmpty() },
                    pending = pending,
                    parent = cells.getOrNull(10)?.trim()?.takeIf { it.isNotEmpty() },
                    legacyNotification = cells.size < 10 && source == TxSource.NOTIFICATION,
                )
            }.getOrElse { error ->
                throw IllegalArgumentException("第 $lineNo 行解析失败：${error.message}")
            }
        }
    }

    private fun parseAmount(raw: String): Long {
        require(Regex("""\d{1,17}(?:\.\d{1,2})?""").matches(raw)) { "金额格式不对" }
        return raw.toBigDecimal().movePointRight(2).longValueExact().also { require(it > 0) { "金额必须大于零" } }
    }
}

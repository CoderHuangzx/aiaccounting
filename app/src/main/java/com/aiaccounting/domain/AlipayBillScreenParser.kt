package com.aiaccounting.domain

import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 支付宝「账单详情」页面的读屏解析。
 *
 * 为什么要有它：支付宝的消费通知偶尔会漏（这次是系统把通知监听/无障碍判定为掉线后，
 * 「交易提醒」通知一直挂在通知栏，但没有人消费它）。用户点开账单详情时，
 * 我们把这页上的金额、商户、支付时间读出来，作为自动记账的第二条路。
 *
 * 真机页面文案（2026-12-28，乐刻运动自动续费）：
 * ```
 * 账单详情
 * 乐刻运动
 * -143.00
 * 交易成功
 * 支付时间    2026-12-28 10:28:32
 * 付款方式    花呗
 * 商品说明    周期代扣健身卡
 * 收款方全称  杭州乐刻网络技术有限公司
 * 账单分类    运动户外
 * ```
 */
object AlipayBillScreenParser {

    data class Result(
        val amountCents: Long,
        val type: TxType,
        val merchant: String?,
        val occurredAtMillis: Long,
        /** 支付宝自己的账单分类（如「运动户外」），只作提示，不直接当成本 App 的分类 id。 */
        val categoryHint: String?,
        val evidence: String,
    )

    private val STATUS_WORDS = listOf("交易成功", "支付成功")

    /** 只有带负号、且整行就是一个金额的行才算支出，避免把页面上的积分、额度当金额。 */
    private val SIGNED_AMOUNT = Regex("""^[-−–—]\s*[¥￥]?\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)$""")

    private val DATE_TIME = Regex("""(20\d{2})-(\d{1,2})-(\d{1,2})\s+(\d{1,2}):(\d{2})(?::(\d{2}))?""")

    private val REJECT_WORDS = listOf("交易关闭", "交易失败", "已关闭", "退款成功", "已退款")

    private fun normalize(text: String): String = text
        .replace('−', '-')
        .replace('–', '-')
        .replace('—', '-')
        .replace('－', '-')
        .replace('\u00A0', ' ')
        .trim()

    fun parse(texts: List<String>, zone: ZoneId = ZoneId.systemDefault()): Result? {
        val cleaned = texts.map(::normalize).filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) return null
        val joined = cleaned.joinToString(" ")

        // 必须真的在账单详情页，且状态是成功；不能把普通聊天、收款码页当支付
        if (!joined.contains("账单详情")) return null
        if (REJECT_WORDS.any { joined.contains(it) }) return null
        val status = STATUS_WORDS.firstOrNull { joined.contains(it) } ?: return null
        if (!joined.contains("支付时间") || !joined.contains("付款方式")) return null

        val amountLine = cleaned.firstOrNull { SIGNED_AMOUNT.matches(it) } ?: return null
        val raw = SIGNED_AMOUNT.find(amountLine)?.groupValues?.get(1) ?: return null
        val value = raw.replace(",", "").toDoubleOrNull() ?: return null
        val cents = Math.round(value * 100)
        if (cents <= 0 || cents > MAX_REASONABLE_CENTS) return null

        val occurredAt = parsePaidAt(cleaned, zone) ?: return null

        return Result(
            amountCents = cents,
            type = TxType.EXPENSE,
            merchant = extractMerchant(cleaned),
            occurredAtMillis = occurredAt,
            categoryHint = extractCategoryHint(cleaned),
            evidence = "支付宝账单 $status ¥" + formatCents(cents),
        )
    }

    /**
     * 支付宝的「支付时间」标签和值在无障碍树里不一定相邻（BFS 顺序），
     * 所以先在标签所在行/后面几行找，再退回整页的日期时间模式。
     */
    private fun parsePaidAt(texts: List<String>, zone: ZoneId): Long? {
        val labelIndex = texts.indexOfFirst { it == "支付时间" || it.startsWith("支付时间") }
        if (labelIndex >= 0) {
            val end = minOf(texts.lastIndex, labelIndex + 3)
            for (index in labelIndex..end) {
                val match = DATE_TIME.find(texts[index]) ?: continue
                return toMillis(match, zone)
            }
        }
        val match = DATE_TIME.find(texts.joinToString(" ")) ?: return null
        return toMillis(match, zone)
    }

    private fun toMillis(match: MatchResult, zone: ZoneId): Long? {
        val g = match.groupValues
        return runCatching {
            LocalDateTime.of(
                g[1].toInt(),
                g[2].toInt(),
                g[3].toInt(),
                g[4].toInt(),
                g[5].toInt(),
                g[6].ifEmpty { "0" }.toInt(),
            ).atZone(zone).toInstant().toEpochMilli()
        }.getOrNull()
    }

    /**
     * 商户名：优先「联系商家」旁边那行（真机 BFS：联系商家 → 乐刻运动），
     * 否则按标签取「收款方全称 / 商户全称」的下一行。
     */
    private fun extractMerchant(texts: List<String>): String? {
        texts.forEachIndexed { index, value ->
            if (value == "联系商家") {
                val candidate = texts.getOrNull(index + 1)?.trim().orEmpty()
                if (isPlausibleMerchant(candidate)) return candidate.take(20)
            }
        }
        for (label in listOf("收款方全称", "商户全称", "收款方")) {
            val index = texts.indexOfFirst { it == label || it.startsWith(label) }
            if (index >= 0) {
                val candidate = texts.getOrNull(index + 1)?.trim().orEmpty()
                if (candidate.isNotEmpty()) return candidate.take(20)
            }
        }
        return null
    }

    private fun isPlausibleMerchant(text: String): Boolean {
        if (text.length !in 2..20) return false
        if (text.any { it.isDigit() }) return false
        if (text.contains("¥") || text.contains("￥")) return false
        val noise = listOf(
            "支付", "账单", "交易", "收款", "付款", "查看", "更多", "商家", "订单",
            "记录", "分类", "返回", "添加", "选择", "备注",
        )
        return noise.none { text.contains(it) }
    }

    private fun extractCategoryHint(texts: List<String>): String? {
        val index = texts.indexOfFirst { it == "账单分类" || it.startsWith("账单分类") }
        if (index < 0) return null
        return texts.getOrNull(index + 1)?.trim()?.takeIf { it.isNotEmpty() && it != ">" }
    }

    private fun formatCents(cents: Long): String {
        val yuan = cents / 100
        val fen = cents % 100
        return "$yuan.${fen.toString().padStart(2, '0')}"
    }

    private const val MAX_REASONABLE_CENTS = 100_000_000L
}

package com.aiaccounting.domain

import java.time.ZoneId

/**
 * 支付宝「账单详情」与即时付款结果页的解析。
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
        /** 只有刚支付完的结果页可以没有时间，详情页必须有时间。 */
        val occurredAtMillis: Long?,
        /** 支付宝自己的账单分类（如「运动户外」），只作提示，不直接当成本 App 的分类 id。 */
        val categoryHint: String?,
        val evidence: String,
    )

    private val STATUS_WORDS = listOf("交易成功", "支付成功", "付款成功", "支付完成")
    private val TIME_LABELS = listOf("支付时间", "交易时间", "付款时间")
    private val OCR_SECOND = Regex("""(\d{2}:\d{2}:)[|Il](\d)\b""")

    /** 只在有账单管理字段的支付宝截图里纠正常见的标题和时间误读。 */
    fun parseOcr(texts: List<String>, zone: ZoneId = ZoneId.systemDefault()): Result? {
        val all = PaymentScreenText.compact(texts.joinToString(""))
        if (!all.contains("账单分类") || !all.contains("计入收支")) return parse(texts, zone)
        return parse(texts.map { line ->
            val corrected = line.replace("账单情", "账单详情").replace("支付时闻", "支付时间")
            OCR_SECOND.replace(corrected) { it.groupValues[1] + "1" + it.groupValues[2] }
        }, zone)
    }

    fun parse(texts: List<String>, zone: ZoneId = ZoneId.systemDefault()): Result? {
        val lines = PaymentScreenText.lines(texts)
        val all = PaymentScreenText.compact(lines.joinToString(""))
        if (PaymentScreenText.rejected(all) || all.contains("收款成功") ||
            all.contains("转账成功") || all.contains("收款到账")
        ) return null
        val status = STATUS_WORDS.firstOrNull(all::contains) ?: return null
        val detail = all.contains("账单详情") || all.contains("交易详情")
        val paidAt = PaymentScreenText.paidAt(lines, zone)
        val cents = if (detail) {
            if (paidAt == null || TIME_LABELS.none(all::contains) || !PaymentScreenText.hasMethod(all)) return null
            PaymentScreenText.amountCents(lines, requireSign = true)
        } else {
            // 旧账详情局部加载时也会显示成功状态，不能给它补一个当前时间。
            if (TIME_LABELS.any(all::contains) || all.contains("交易单号") || all.contains("账单分类")) return null
            if (!PaymentScreenText.isSuccessPage(lines)) return null
            PaymentScreenText.amountCents(lines, allowDecimal = PaymentScreenText.hasMethod(all))
        } ?: return null

        return Result(
            amountCents = cents,
            type = TxType.EXPENSE,
            merchant = extractMerchant(lines),
            occurredAtMillis = paidAt,
            categoryHint = extractCategoryHint(lines),
            evidence = (if (detail) "支付宝账单 " else "支付宝 ") + status + " ¥" + formatCents(cents),
        )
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
                val candidate = texts[index].removePrefix(label).trimStart(' ', ':')
                    .ifEmpty { texts.getOrNull(index + 1).orEmpty() }
                if (isPlausibleMerchant(candidate)) return candidate.take(20)
            }
        }
        val amountIndex = texts.indexOfFirst { it.startsWith("¥") || it.startsWith("-") || it.endsWith("元") }
        return texts.getOrNull(amountIndex - 1)?.takeIf(::isPlausibleMerchant)
    }

    private fun isPlausibleMerchant(text: String): Boolean {
        if (text.length !in 2..20) return false
        if (text.contains("***")) return true
        if (text.any { it.isDigit() }) return false
        if (text.contains("¥") || text.contains("￥")) return false
        val noise = listOf(
            "支付", "账单", "交易", "收款", "付款", "查看", "更多", "商家", "订单",
            "记录", "分类", "返回", "添加", "选择", "备注", "全部", "完成", "方式",
        )
        return noise.none { text.contains(it) }
    }

    private fun extractCategoryHint(texts: List<String>): String? {
        val index = texts.indexOfFirst { it == "账单分类" || it.startsWith("账单分类") }
        if (index < 0) return null
        return texts.getOrNull(index + 1)?.trim()?.takeIf {
            it.isNotEmpty() && it !in listOf(">", "标签", "备注", "请选择", "为您推荐", "计入收支")
        }
    }

    private fun formatCents(cents: Long): String {
        val yuan = cents / 100
        val fen = cents % 100
        return "$yuan.${fen.toString().padStart(2, '0')}"
    }
}

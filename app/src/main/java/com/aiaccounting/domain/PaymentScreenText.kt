package com.aiaccounting.domain

import java.time.LocalDateTime
import java.time.ZoneId

/** 两个钱包共用的金额、日期和成功页特征。保留行边界，避免把单号、时间或优惠拼成金额。 */
internal object PaymentScreenText {
    private const val NUMBER = """(?:\d{1,3}(?:,\d{3})+|\d+)(?:\.\d{1,2})?"""
    private val amount = Regex("""([+-]?)(¥?)($NUMBER)(元?)""")
    private val paidLabel = Regex("""^(?:实付金额|实际支付|实付款|实付|支付金额|付款金额):?""")
    private val decimalPart = Regex("""\.\d{1,2}元?""")
    private val dateTime = Regex(
        """(20\d{2})\s*[年./-]\s*(\d{1,2})\s*[月./-]\s*(\d{1,2})\s*日?\s*""" +
            """(\d{1,2})\s*:\s*(\d{2})(?:\s*:\s*(\d{2}))?(?!\d|\s*:)""",
    )
    private val failure = listOf(
        "支付失败", "付款失败", "交易失败", "交易关闭", "已关闭", "待支付", "待付款", "未支付",
        "已取消", "退款成功", "已退款", "退款中", "已退回", "支付中", "付款中",
        "成功吗", "成功了吗", "成功了没", "是否支付", "是否付款",
    )
    private val success = setOf("支付成功", "微信支付成功", "支付宝支付成功", "支付完成", "付款成功")
    private val done = setOf("完成", "完成按钮", "返回商家", "返回商户", "返回商家按钮")

    fun normalize(text: String): String = buildString(text.length) {
        for (ch in text) {
            when (ch) {
                in '０'..'９' -> append('0' + (ch - '０'))
                '−', '–', '—', '－', '﹣' -> append('-')
                '＋' -> append('+')
                '￥' -> append('¥')
                '．' -> append('.')
                '：' -> append(':')
                '\u00a0' -> append(' ')
                '\u200b', '\u200e', '\u200f', '\ufeff' -> Unit
                else -> append(ch)
            }
        }
    }

    fun lines(texts: List<String>): List<String> = texts.flatMap { normalize(it).lines() }
        .map { it.trim() }.filter { it.isNotEmpty() }

    fun compact(text: String) = text.filterNot { it.isWhitespace() }

    fun rejected(all: String) = failure.any(all::contains)

    /** 「支付成功了吗」和「已完成」都不是独立的标题或按钮。 */
    fun isSuccessPage(lines: List<String>) =
        lines.any { compact(it) in success } && lines.any { compact(it) in done }

    fun hasMethod(all: String) = all.contains("支付方式") || all.contains("付款方式") ||
        all.contains("使用零钱支付") || all.contains("使用花呗支付")

    /**
     * 实付标签优先。否则只取独立金额行，多个不同金额时放弃。
     * 详情页可要求金额必须带正负号。没有货币符号的 OCR 数字还需额外付款信息。
     */
    fun amountCents(
        lines: List<String>,
        type: TxType = TxType.EXPENSE,
        requireSign: Boolean = false,
        allowDecimal: Boolean = false,
    ): Long? {
        val labelled = mutableSetOf<Long>()
        val standalone = mutableSetOf<Long>()
        var prefix = ""
        val fields = lines.map(::compact)
        for ((index, line) in fields.withIndex()) {
            val value = prefix + line
            val raw = value.replaceFirst(paidLabel, "")
            val hasLabel = raw != value
            val next = fields.getOrNull(index + 1)
            if (raw in listOf("", "-", "+", "¥", "-¥", "+¥") ||
                (next != null && decimalPart.matches(next) && amount.matches(raw))
            ) {
                prefix = value
                continue
            }
            prefix = ""
            val match = amount.matchEntire(raw) ?: continue
            val (direction, currency, number, yuan) = match.destructured
            if (requireSign && direction.isEmpty()) continue
            if (direction == "+" && type == TxType.EXPENSE || direction == "-" && type == TxType.INCOME) return null
            if (!hasLabel && direction.isEmpty() && currency.isEmpty() && yuan.isEmpty() &&
                !(allowDecimal && number.substringAfter('.', "").length == 2)
            ) continue
            val cents = number.replace(",", "").toBigDecimal().movePointRight(2)
            if (cents.signum() <= 0 || cents > 100_000_000.toBigDecimal()) return null
            if (hasLabel) labelled.add(cents.toLong()) else standalone.add(cents.toLong())
        }
        return labelled.ifEmpty { standalone }.singleOrNull()
    }

    /** 标签和值可能分属两个 OCR 区块。优先用紧随标签的时间，否则只接受唯一日期。 */
    fun paidAt(lines: List<String>, zone: ZoneId): Long? {
        val text = lines.joinToString(" ")
        val matches = dateTime.findAll(text).toList()
        val match = matches.firstOrNull {
            val label = text.substring(0, it.range.first).trimEnd(' ', ':')
            label.endsWith("支付时间") || label.endsWith("付款时间") ||
                label.endsWith("交易时间") || label.endsWith("转账时间") || label.endsWith("收款时间")
        } ?: matches.distinctBy { it.value }.singleOrNull() ?: return null
        val g = match.groupValues
        return runCatching {
            LocalDateTime.of(
                g[1].toInt(), g[2].toInt(), g[3].toInt(),
                g[4].toInt(), g[5].toInt(), g[6].ifEmpty { "0" }.toInt(),
            ).atZone(zone).toInstant().toEpochMilli()
        }.getOrNull()
    }
}

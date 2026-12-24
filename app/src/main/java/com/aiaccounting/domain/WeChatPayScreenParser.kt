package com.aiaccounting.domain

import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 微信「支付成功」页面的读屏解析。
 *
 * 为什么需要它：扫个人收款码付款时，微信**不发系统通知**（通知只覆盖商户收款），
 * 所以通知捕捉这条路对这类支付是断的，只能靠读屏。
 *
 * 页面长这样（2026-11-26 真机）：
 * ```
 * 支付成功
 * 只是不想失去您（*萍）
 * ¥ 3.50
 * 使用零钱支付
 * 交易状态  支付成功，对方已收款
 * ```
 * 交易详情页则带「转账单号」「支付方式 零钱」。
 *
 * 2026-12-24 起：微信 8.0.81 把无障碍节点整棵清空（`MMAccessibilityDelegateWrap`），
 * 所以同一套规则也用于「无障碍截屏 + 端侧 OCR」拿到的一行行文字。
 * OCR 会把金额读成 `−3.50`（Unicode 减号）、把千分位读成 `1,202.33`，
 * 标签也可能和值挤在同一行 —— 都在这里做归一化。
 */
object WeChatPayScreenParser {

    data class Result(
        val amountCents: Long,
        val type: TxType,
        val merchant: String?,
        val evidence: String,
        /** 详情页上的「支付时间 / 转账时间 / 收款时间」；成功页没有时为空，由调用方用当前时间。 */
        val occurredAtMillis: Long? = null,
        /** 「交易单号」，用来做跨页面去重（成功页 -> 详情页是同一笔）。 */
        val tradeNo: String? = null,
    )

    /** 付出去的页面。 */
    private val EXPENSE_WORDS = listOf("支付成功", "支付完成", "付款成功")

    /**
     * 收到的页面：别人转给你 / 收款到账。
     * 真机文案：「你已收款，资金已存入零钱 ¥1800.00」。
     */
    private val INCOME_WORDS = listOf("你已收款", "收款到账", "收款成功", "已收款", "资金已存入零钱")

    /** 页面特征：防止在聊天列表里误触。 */
    private val PAGE_WORDS = listOf(
        "使用零钱支付", "对方已收款", "转账单号", "支付方式", "扫二维码付款", "转账时间",
        "收款时间", "零钱余额", "账单详情", "完成",
    )

    private val AMOUNT = Regex("""[¥￥]\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)""")
    private val SIGNED_AMOUNT = Regex("""(?<![0-9])[-+]\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)""")
    private val PAYEE = Regex("""(?:付款|转账)\s*-?\s*给\s*([^\s，。]{1,20})""")

    private val TRADE_NO = Regex("""(?:交易单号|转账单号):?([0-9]{10,40})""")

    /**
     * 账单详情是两列布局，ML Kit 会把左列标签和右列值分到不同 block，
     * 输出顺序里「交易单号」后面隔了好几句才是号码，所以退化为「页面上唯一的长数字」。
     */
    private val LONG_NUMBER = Regex("""[0-9]{20,40}""")

    private val PAY_TIME = Regex(
        """(?:支付时间|转账时间|收款时间):?(20\d{2})年(\d{1,2})月(\d{1,2})日(\d{1,2}):(\d{2})(?::(\d{2}))?""",
    )
    /** OCR 会把「间」读成「闻」之类的字；详情页上带年月日时分秒的就是这一笔的支付时间，兜底直接认它。 */
    private val ANY_DATE_TIME = Regex("""(20\d{2})年(\d{1,2})月(\d{1,2})日(\d{1,2}):(\d{2})(?::(\d{2}))?""")

    fun parse(texts: List<String>, zone: ZoneId = ZoneId.systemDefault()): Result? {
        val spaced = normalize(texts.joinToString(" "))
        // OCR 偶尔会在汉字之间插空格（「支 付 成 功」），关键词和数字匹配都按去空白文本走
        val all = spaced.filterNot { it.isWhitespace() }

        // 广告一律放过
        if (listOf("立减", "优惠券", "红包已过期", "推荐").any { all.contains(it) }) return null

        val expense = EXPENSE_WORDS.any { all.contains(it) }
        val income = INCOME_WORDS.any { all.contains(it) }
        // 「支付成功，对方已收款」同时命中两边，付款优先
        val type = when {
            expense -> TxType.EXPENSE
            income -> TxType.INCOME
            else -> return null
        }
        if (PAGE_WORDS.none { all.contains(it) }) return null

        // 金额用保留空白的文本匹配：否则上一行交易单号的末位数字会紧贴 '-3.50'，被负向后顾误伤
        val amountText = AMOUNT.find(spaced)?.groupValues?.get(1)
            ?: SIGNED_AMOUNT.find(spaced)?.groupValues?.get(1)
            ?: return null
        val cents = parseCents(amountText) ?: return null
        if (cents <= 0 || cents > 100_000_000L) return null

        val merchant = if (type == TxType.EXPENSE) extractPayee(texts, spaced) else null
        return Result(
            amountCents = cents,
            type = type,
            merchant = merchant,
            evidence = if (type == TxType.EXPENSE) {
                "微信支付成功 ¥" + formatCents(cents)
            } else {
                "微信收款 ¥" + formatCents(cents)
            },
            occurredAtMillis = parseTime(all, zone),
            tradeNo = TRADE_NO.find(all)?.groupValues?.get(1)
                ?: LONG_NUMBER.find(all)?.value,
        )
    }

    /**
     * 截屏 OCR 专用的入口：比读屏多一道「这真的是支付页」的闸。
     *
     * 无障碍文本只来自当前窗口的控件，误触概率低；OCR 会把聊天、朋友圈里的字也读出来，
     * 所以必须看到账单详情页的强特征（交易单号 / 当前状态 + 支付信息 + 状态词）才认。
     */
    fun parseOcr(texts: List<String>, zone: ZoneId = ZoneId.systemDefault()): Result? {
        val compact = normalize(texts.joinToString(" ")).filterNot { it.isWhitespace() }
        if (!looksLikePaymentPage(compact)) return null
        return parse(texts, zone)
    }

    private fun looksLikePaymentPage(compact: String): Boolean {
        // 账单 / 转账详情页独有：有交易单号，或「当前状态」配时间/方式字段
        if (compact.contains("交易单号") || compact.contains("转账单号")) return true
        val detailFields = listOf("当前状态", "支付时间", "转账时间", "收款时间", "支付方式")
        if (compact.contains("当前状态") && detailFields.count { compact.contains(it) } >= 2) return true

        // 支付成功 / 收款成功页：状态词之外，至少还要有两个页面特征词
        val statusWords = EXPENSE_WORDS + INCOME_WORDS
        return statusWords.any { compact.contains(it) } && PAGE_WORDS.count { compact.contains(it) } >= 2
    }

    /**
     * 收款方：优先「付款给XXX」，否则取金额上面那行文本（支付成功页的昵称行）。
     */
    private fun extractPayee(texts: List<String>, all: String): String? {
        PAYEE.find(all)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }

        val amountIndex = texts.indexOfFirst { line ->
            val compact = normalize(line).filterNot { it.isWhitespace() }
            AMOUNT.containsMatchIn(compact) || SIGNED_AMOUNT.containsMatchIn(compact)
        }
        if (amountIndex > 0) {
            val candidate = texts[amountIndex - 1].trim()
            if (isPlausibleName(candidate)) return candidate.take(20)
        }
        // OCR 的 block 顺序不一定按视觉顺序（状态栏、按钮、标题会插在中间）；
        // 上面那行不像商户名时，再整页找一遍「看着像名字」的行。
        texts.forEach { line ->
            val candidate = line.trim()
            val compact = normalize(candidate).filterNot { it.isWhitespace() }
            if (AMOUNT.containsMatchIn(compact) || SIGNED_AMOUNT.containsMatchIn(compact)) return@forEach
            if (isPlausibleName(candidate)) return candidate.take(20)
        }
        return null
    }

    private fun isPlausibleName(text: String): Boolean {
        if (text.length !in 1..20) return false
        if (text.any { it.isDigit() }) return false
        if (text.contains("¥") || text.contains("￥")) return false
        val noise = listOf(
            "支付", "交易", "订单", "查看", "留言", "完成", "零钱", "状态", "方式",
            "VPN", "5G", "4G", "WiFi", "WLAN", "VoLTE",
        )
        return noise.none { text.contains(it) }
    }

    private fun parseCents(raw: String): Long? {
        val cleaned = raw.replace(",", "").trim()
        val value = cleaned.toDoubleOrNull() ?: return null
        return Math.round(value * 100)
    }

    /** 把 OCR 常见的全角/Unicode 符号统一成规则里用的半角符号。 */
    private fun normalize(text: String): String = text
        .replace('−', '-')
        .replace('–', '-')
        .replace('—', '-')
        .replace('－', '-')
        .replace('﹣', '-')
        .replace('＋', '+')
        .replace('：', ':')
        .replace('\u00A0', ' ')

    private fun parseTime(compact: String, zone: ZoneId): Long? {
        val match = PAY_TIME.find(compact) ?: ANY_DATE_TIME.find(compact) ?: return null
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

    private fun formatCents(cents: Long): String {
        val yuan = cents / 100
        val fen = cents % 100
        return "$yuan.${fen.toString().padStart(2, '0')}"
    }
}

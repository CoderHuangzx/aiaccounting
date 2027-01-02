package com.aiaccounting.domain

/**
 * 从支付/购物 App 的通知里解析出一笔账。
 *
 * 关键约束：通知文案不是稳定接口，各版本会变；微信的普通聊天消息也可能带「支付」二字。
 * 所以这里宁可漏判（返回 null 让人工补），也不要误判——一条错账比十条漏账更伤信任。
 *
 * 分两类渠道：
 * - 支付渠道（微信/支付宝）：文案里有明确的「微信支付」「支付宝」来源标识才认；
 * - 电商/外卖渠道（淘宝/京东/美团/抖音）：认「支付成功 / 已付款」这类成功词，
 *   并且排除「待支付 / 支付失败 / 已取消 / 退款」，解析出来的一律进待确认收件箱。
 */
object PaymentParser {

    enum class Channel(val label: String, val accountName: String?) {
        WECHAT("微信", "微信"),
        ALIPAY("支付宝", "支付宝"),
        TAOBAO("淘宝", "支付宝"),
        JD("京东", "微信"),
        MEITUAN("美团", "微信"),
        DOUYIN("抖音", "微信"),
        PINDUODUO("拼多多", "微信"),
        UNKNOWN("未知", null),
    }

    data class Parsed(
        val amountCents: Long,
        val type: TxType,
        val merchant: String?,
        val channel: Channel,
        /** 付款账户名，按渠道默认值 + 文案里的支付方式推断。 */
        val accountName: String?,
    )

    /** 这些包名会进入监听范围；不在名单里的一概不看。 */
    val WATCHED_PACKAGES = setOf(
        "com.tencent.mm",                     // 微信
        "com.eg.android.AlipayGphone",        // 支付宝
        "com.taobao.taobao",                  // 淘宝
        "com.jingdong.app.mall",              // 京东
        "com.sankuai.meituan",                // 美团
        "com.sankuai.meituan.takeoutnew",     // 美团外卖
        "com.ss.android.ugc.aweme",           // 抖音
        "com.xunmeng.pinduoduo",              // 拼多多
    )

    /** 明确表示「钱已经付出去了」的成功词。 */
    private val PAID_MARKERS = listOf(
        "支付成功", "成功支付", "付款成功", "成功付款", "已支付", "支付完成", "交易成功",
        "扣款成功", "扣费成功", "已扣款", "已扣费",
    )

    /**
     * 微信渠道的入口条件。
     *
     * 之前只认「微信支付」「支付凭证」两个词，真机踩坑：扫个人收款码时，
     * 通知标题是对方昵称、正文只有「支付成功 ¥3.50」，两个字都没有 → 整笔漏记。
     */
    private val WECHAT_MARKERS = listOf("微信支付", "支付凭证", "扫二维码付款", "付款给", "已付款") +
        PAID_MARKERS

    /** 明确表示「钱进来了」的词。 */
    private val INCOME_WORDS = listOf("收款", "到账", "入账", "收到", "收入", "退款", "退回")

    /** 明确表示「钱出去了」的词。 */
    private val EXPENSE_WORDS = listOf("支付", "付款", "消费", "支出", "扣款", "扣费", "转出")

    /** 这些场景金额含义不明确，直接放过，交给人工。 */
    private val IGNORE_WORDS = listOf("红包", "转账", "提现", "零钱通", "理财", "还信用卡", "账单已出")

    /**
     * 营销/广告文案的特征词。支付宝、美团这类渠道会推送大量"上支付宝搜神券""低至8.9元起"，
     * 里面既带渠道名又带金额，不加这道拦截就会被当成一笔支出。
     */
    private val PROMO_WORDS = listOf(
        "神券", "优惠券", "领券", "抽奖", "低至", "元起", "起吃", "起购", "秒杀",
        "福利群", "直播间", "热销中", "立即抢", "去看看", "点击查看", "关注进度",
    )

    /** 电商渠道必须命中其中一个，才算「已经付过钱」。注意「成功支付」和「支付成功」词序不同。 */
    private val PAID_WORDS = listOf(
        "支付成功", "成功支付", "付款成功", "成功付款", "已付款", "已支付", "支付完成", "交易成功",
    )

    /** 电商渠道的反向词：没付钱或钱又退回来了，都不记。 */
    private val NOT_PAID_WORDS = listOf(
        "待支付", "未支付", "支付失败", "付款失败", "已取消", "取消订单", "退款", "退货", "已关闭",
    )

    /**
     * 支付宝的通知必须是「钱的事」才认：
     * 只靠「支付宝」三个字命中太松，广告文案里全都有这三个字。
     */
    private val ALIPAY_MARKERS = listOf(
        "支付凭证", "消费", "支出", "收款", "到账", "入账",
    ) + PAID_MARKERS

    private val RECEIPT_SUFFIX = Regex("""[，,。 ]*点击查看(?:账单|交易|支付)?详情[。！!>]*$""")
    private val UNCERTAIN = listOf("即将", "预计", "将于", "待扣款", "扣款失败", "扣费失败", "未付款",
        "是否", "成功吗", "成功了没", "成功了吗", "未成功", "支付中", "交易失败", "交易关闭",
        "消费满", "支付满", "付款满", "满减", "可获", "最高可", "未扣款", "未扣费")

    /** 金额：带 ¥/￥ 前缀，或带「元」后缀；支持千分位。 */
    private val AMOUNT_PATTERNS = listOf(
        Regex("""[¥￥]\s*([0-9]+(?:,[0-9]{3})*(?:\.[0-9]{1,2})?)"""),
        Regex("""([0-9]+(?:,[0-9]{3})*(?:\.[0-9]{1,2})?)\s*元"""),
    )

    private val MERCHANT_PATTERNS = listOf(
        Regex("""在[「『"]([^」』"]{1,20})[」』"]"""),
        Regex("""[「『]([^」』]{1,20})[」』]"""),
        Regex("""在\s*([^\s,，。]{2,20}?)\s*(?:消费|支付|付款)"""),
        // 扫个人收款码：「扫二维码付款-给XXX」或「付款给XXX」
        Regex("""付款[-－—]给\s*([^\s,，。]{1,20})"""),
        Regex("""付款给\s*([^\s,，。]{1,20})"""),
        Regex("""向\s*([^\s,，。]{2,20}?)\s*(?:付款|转账|支付)"""),
        Regex("""(?:商户|商家|店铺)[：:]\s*([^\s,，。]{1,20})"""),
    )

    fun channelOf(packageName: String?): Channel {
        val pkg = packageName ?: return Channel.UNKNOWN
        return when {
            pkg == "com.tencent.mm" -> Channel.WECHAT
            pkg == "com.eg.android.AlipayGphone" -> Channel.ALIPAY
            pkg.startsWith("com.taobao") -> Channel.TAOBAO
            pkg.startsWith("com.jingdong") -> Channel.JD
            pkg.startsWith("com.sankuai.meituan") -> Channel.MEITUAN
            pkg.startsWith("com.ss.android.ugc.aweme") -> Channel.DOUYIN
            pkg.startsWith("com.xunmeng.pinduoduo") -> Channel.PINDUODUO
            else -> Channel.UNKNOWN
        }
    }

    fun isWatched(packageName: String?): Boolean =
        packageName != null && channelOf(packageName) != Channel.UNKNOWN

    fun parse(packageName: String?, title: String?, text: String?): Parsed? {
        val channel = channelOf(packageName)
        if (channel == Channel.UNKNOWN) return null

        val raw = listOfNotNull(title, text).joinToString(" ").trim()
        val wallet = channel == Channel.WECHAT || channel == Channel.ALIPAY
        val haystack = if (wallet) PaymentScreenText.normalize(raw) else raw
        if (haystack.isEmpty()) return null
        if (wallet && UNCERTAIN.any(haystack::contains)) return null

        // 必须是「钱真的付了」的通知，否则普通消息、催付广告都会被误抓
        val looksLikePayment = when (channel) {
            // 微信扫个人码时通知里可能既没有「微信支付」也没有「支付凭证」，只有「支付成功」
            Channel.WECHAT -> WECHAT_MARKERS.any { haystack.contains(it) }
            // 支付宝只认「钱的事」，广告文案里「支付宝」三个字太常见
            Channel.ALIPAY -> ALIPAY_MARKERS.any { haystack.contains(it) }
            else -> PAID_WORDS.any { haystack.contains(it) } &&
                NOT_PAID_WORDS.none { haystack.contains(it) }
        }
        if (!looksLikePayment) return null

        // 营销/广告一律放过：它们常常既带渠道名又带金额
        val promoText = if (wallet) haystack.replace(RECEIPT_SUFFIX, "") else haystack
        if (PROMO_WORDS.any(promoText::contains)) return null

        // 有「支付成功」这类明确标记时，即使文案里出现「转账」也照记
        // （微信给个人收款码付款，回执里会写「转账单号」「转账时间」）；
        // 没有支付标记的「转账」仍然放过，那是人与人之间的转账。
        val hasPaidMarker = PAID_MARKERS.any { haystack.contains(it) }
        if (!hasPaidMarker) {
            if (IGNORE_WORDS.any { haystack.contains(it) }) return null
        }
        if (NOT_PAID_WORDS.any { haystack.contains(it) }) return null

        val type = when {
            // 「支付成功，对方已收款」——钱是我们付的，不能被「收款」带成收入
            hasPaidMarker -> TxType.EXPENSE
            INCOME_WORDS.any { haystack.contains(it) } -> TxType.INCOME
            EXPENSE_WORDS.any { haystack.contains(it) } -> TxType.EXPENSE
            channel != Channel.WECHAT && channel != Channel.ALIPAY -> TxType.EXPENSE
            else -> return null
        }

        val amountCents = extractAmount(haystack) ?: return null
        if (amountCents <= 0) return null

        return Parsed(
            amountCents = amountCents,
            type = type,
            merchant = extractMerchant(haystack) ?: channel.label,
            channel = channel,
            accountName = resolveAccount(haystack, channel),
        )
    }

    /** 文案里写了支付方式就以文案为准，否则用渠道默认值。 */
    private fun resolveAccount(text: String, channel: Channel): String? = when {
        text.contains("花呗") || text.contains("余额宝") || text.contains("支付宝") -> "支付宝"
        text.contains("零钱") || text.contains("微信支付") || text.contains("微信支付分") -> "微信"
        text.contains("银行卡") || text.contains("储蓄卡") || text.contains("信用卡") -> "银行卡"
        else -> channel.accountName
    }

    private fun extractAmount(text: String): Long? {
        for (pattern in AMOUNT_PATTERNS) {
            val match = pattern.find(text) ?: continue
            val raw = match.groupValues[1].replace(",", "")
            val value = raw.toDoubleOrNull() ?: continue
            if (value <= 0.0) continue
            return Math.round(value * 100)
        }
        return null
    }

    private fun extractMerchant(text: String): String? {
        for (pattern in MERCHANT_PATTERNS) {
            val match = pattern.find(text) ?: continue
            val name = match.groupValues[1].trim()
            if (name.isNotEmpty()) return name
        }
        return null
    }
}

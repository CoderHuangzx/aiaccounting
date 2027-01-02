package com.aiaccounting.domain

/**
 * 去重指纹。
 *
 * 同一笔消费可能同时来自通知、账单导入、手动补记，必须先有稳定的指纹才能收敛。
 * 优先使用渠道单号（支付宝订单号 / 微信交易单号）后若干位；拿不到单号时退化为
 * 「金额 + 10 分钟时间窗 + 商户前缀」。
 */
object DedupKey {

    private const val WINDOW_MILLIS = 10 * 60 * 1000L

    /** 兼容 v0.2.5 及以前的单号尾号，仅在同账户、同方向、同金额和邻近时间内核对。 */
    fun fromChannel(tradeNo: String): String? {
        val trimmed = tradeNo.trim()
        if (trimmed.length < 4) return null
        return "ch:" + trimmed.takeLast(8)
    }

    /** 新记录按完整单号判重，不在备份中暴露原单号。订单号与支付单号分别比较。 */
    fun stable(number: String?, account: Long, type: TxType, order: Boolean = false): String? {
        val value = number?.trim()?.takeIf { it.length >= 4 && it.any(Char::isLetterOrDigit) } ?: return null
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        val digest = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(hash)
        return (if (order) "ord:" else "pay:") + "$account:$type:$digest"
    }

    fun fallback(amountCents: Long, occurredAt: Long, merchant: String?): String {
        val window = occurredAt / WINDOW_MILLIS
        val prefix = merchant?.trim()?.take(6)?.lowercase().orEmpty()
        return "auto:$amountCents:$window:$prefix"
    }
}

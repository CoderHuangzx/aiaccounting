package com.aiaccounting.domain

/**
 * 去重指纹。
 *
 * 有完整单号时生成区分账户、收支和单号类型的稳定指纹。
 * 无单号的 auto 指纹仅用于标记弱匹配，入库时仍需核对候选记录的实际字段。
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

package com.aiaccounting.domain

/**
 * 微信读屏 / 截图 OCR 的时间闸：只把「刚发生的」支付记成新的待确认。
 *
 * 用户翻看历史账单时，无障碍或 OCR 同样会读到详情页。如果不看时间，
 * 每点开一条旧账就会再生成一笔待确认——手动补过的历史也会被重记。
 */
object WeChatCaptureGate {

    const val MAX_AGE_MS = 30 * 60 * 1000L
    const val MAX_FUTURE_MS = 5 * 60 * 1000L

    fun isRecent(occurredAtMillis: Long?, now: Long, tradeNo: String? = null): Boolean {
        // 「支付成功」页没有支付时间 → 以截到的当前时间为准
        if (occurredAtMillis == null) return true
        if (occurredAtMillis > now + MAX_FUTURE_MS) return false
        // 隔夜打开的详情页，只有能按交易单号去重时才允许像支付宝一样补记至 24 小时。
        val numberedBill = tradeNo != null && tradeNo.length in 20..40 && tradeNo.all(Char::isDigit)
        val window = if (numberedBill) 24 * 60 * 60 * 1000L else MAX_AGE_MS
        return now - occurredAtMillis <= window
    }
}

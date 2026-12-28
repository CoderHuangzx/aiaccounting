package com.aiaccounting.domain

/**
 * 支付宝账单详情读屏的时间闸。
 *
 * 支付宝账单常常是隔了一段时间才从通知栏或账单列表点进去；所以窗口比微信宽，认最近 24 小时。
 * 更早的账单不自动入账，免得翻历史账单时给每一笔都生成一条待确认。
 */
object AlipayBillCaptureGate {

    const val MAX_AGE_MS = 24 * 60 * 60 * 1000L
    const val MAX_FUTURE_MS = 5 * 60 * 1000L

    fun isRecent(occurredAtMillis: Long, now: Long): Boolean {
        if (occurredAtMillis > now + MAX_FUTURE_MS) return false
        return now - occurredAtMillis <= MAX_AGE_MS
    }
}

package com.aiaccounting.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WeChatCaptureGateTest {

    private val now = 1_800_000_000_000L
    private val minute = 60_000L

    @Test
    fun `没有支付时间的成功页以当前时间为准`() {
        assertTrue(WeChatCaptureGate.isRecent(null, now))
    }

    @Test
    fun `半小时内发生的支付才自动入账`() {
        assertTrue(WeChatCaptureGate.isRecent(now - 29 * minute, now))
        assertTrue(WeChatCaptureGate.isRecent(now - 30 * minute, now))
        assertFalse(WeChatCaptureGate.isRecent(now - 31 * minute, now))
        assertFalse(WeChatCaptureGate.isRecent(now - 3 * 60 * minute, now))
    }

    @Test
    fun `有单号的隔夜详情可补记但最多24小时`() {
        val no = "4500000000000000000000000000"
        assertTrue(WeChatCaptureGate.isRecent(now - 13 * 60 * minute, now, no))
        assertTrue(WeChatCaptureGate.isRecent(now - 24 * 60 * minute, now, no))
        assertFalse(WeChatCaptureGate.isRecent(now - 24 * 60 * minute - 1, now, no))
        assertFalse(WeChatCaptureGate.isRecent(now - 13 * 60 * minute, now, "12345"))
        assertFalse(WeChatCaptureGate.isRecent(now + 6 * minute, now, no))
    }

    @Test
    fun `时间离谱地指向未来时不记`() {
        assertTrue(WeChatCaptureGate.isRecent(now + 4 * minute, now))
        assertFalse(WeChatCaptureGate.isRecent(now + 6 * minute, now))
    }
}

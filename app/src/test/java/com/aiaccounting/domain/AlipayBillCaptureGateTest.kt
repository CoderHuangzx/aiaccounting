package com.aiaccounting.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlipayBillCaptureGateTest {

    private val now = 1_800_000_000_000L
    private val hour = 60 * 60 * 1000L

    @Test
    fun `24 小时内打开的账单详情可以兜底入账`() {
        assertTrue(AlipayBillCaptureGate.isRecent(now - 9 * hour, now))
        assertTrue(AlipayBillCaptureGate.isRecent(now - 24 * hour, now))
        assertFalse(AlipayBillCaptureGate.isRecent(now - 24 * hour - 1, now))
    }

    @Test
    fun `时间离谱地指向未来时不记`() {
        assertTrue(AlipayBillCaptureGate.isRecent(now + 4 * 60_000L, now))
        assertFalse(AlipayBillCaptureGate.isRecent(now + 6 * 60_000L, now))
    }
}

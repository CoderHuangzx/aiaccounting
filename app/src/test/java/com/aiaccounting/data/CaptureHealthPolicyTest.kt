package com.aiaccounting.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureHealthPolicyTest {
    private val healthy = CaptureHealthPolicy(
        checkListener = true, checkReader = true,
        listenerGranted = true, readerGranted = true,
        listenerConnected = true, readerConnected = true,
        listenerUsed = true, readerUsed = true,
    )

    @Test
    fun 掉线才请求重连且重连成功后不提醒() {
        val disconnected = healthy.copy(listenerConnected = false)
        assertTrue(disconnected.shouldReconnect)
        assertEquals("通知监听", disconnected.problem)
        assertFalse(healthy.shouldReconnect)
        assertFalse(healthy.shouldNotify(null, 0, 0))
        assertEquals("读屏记账", healthy.copy(readerConnected = false).problem)
    }

    @Test
    fun 新安装未授权和已关闭来源均不提醒() {
        val fresh = healthy.copy(
            listenerGranted = false, readerGranted = false, listenerConnected = false,
            readerConnected = false, listenerUsed = false, readerUsed = false,
        )
        assertFalse(fresh.shouldReconnect)
        assertEquals("", fresh.problem)
        val disabled = healthy.copy(
            listenerConnected = false, readerConnected = false, checkListener = false, checkReader = false,
        )
        assertEquals("", disabled.problem)
        assertFalse(disabled.shouldReconnect)
    }

    @Test
    fun 用过的服务失去授权只提醒不请求重连() {
        val revoked = healthy.copy(listenerGranted = false, readerGranted = false)
        assertFalse(revoked.shouldReconnect)
        assertEquals("通知监听、读屏记账", revoked.problem)
    }

    @Test
    fun 相同故障十二小时限频且新故障可及时提醒() {
        val state = healthy.copy(readerConnected = false)
        assertTrue(state.shouldNotify(null, 0, 1))
        assertFalse(state.shouldNotify(state.problem, 10, 10 + 11 * 3_600_000L))
        assertTrue(state.shouldNotify(state.problem, 10, 10 + 12 * 3_600_000L))
        assertTrue(state.shouldNotify("通知监听", 10, 12))
        assertTrue(state.shouldNotify(state.problem, 1000, 5))
    }
}

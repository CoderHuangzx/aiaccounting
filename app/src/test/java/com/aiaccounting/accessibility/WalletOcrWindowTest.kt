package com.aiaccounting.accessibility

import org.junit.Assert.*
import org.junit.Test

class WalletOcrWindowTest {
    private val gate = WalletOcrWindow()
    private val weChat = "com.tencent.mm"
    private val alipay = "com.eg.android.AlipayGphone"

    @Test
    fun 微信允许空树和导航占位但不持续截取聊天() {
        assertNull(gate.update(weChat, 3, false, emptyList(), false, 500))
        assertNotNull(gate.update(weChat, 3, true, listOf("微信", "返回"), false, 1000))
        assertNotNull(gate.update(weChat, 3, false, emptyList(), false, 2000))
        assertNull(gate.update(weChat, 3, false, listOf("朋友", "你好"), false, 3000))
        assertNull(gate.update(weChat, 3, false, emptyList(), false, 5501))
    }

    @Test
    fun 支付宝有账单线索才截图且成功读屏会取消排队的截图() {
        assertNull(gate.update(alipay, 5, true, emptyList(), false, 1000))
        assertNull(gate.update(alipay, 5, false, listOf("支付宝", "扫一扫"), false, 2000))
        val bill = listOf("账单详情")
        val request = requireNotNull(gate.update(alipay, 5, false, bill, false, 9000))
        assertTrue(gate.isCurrent(request, 9600))
        assertNull(gate.update(alipay, 5, false, bill, true, 9700))
        assertFalse(gate.isCurrent(request, 9800))
    }

    @Test
    fun 仅在亮屏解锁且前台应用和窗口都匹配时截图() {
        val request = requireNotNull(gate.update(weChat, 1, true, emptyList(), false, 1000))
        assertTrue(gate.canCapture(request, 1500, weChat, 1, interactive = true, locked = false))
        assertFalse(gate.canCapture(request, 1500, weChat, 1, interactive = false, locked = false))
        assertFalse(gate.canCapture(request, 1500, weChat, 1, interactive = true, locked = true))
        assertFalse(gate.canCapture(request, 1500, weChat, 2, interactive = true, locked = false))
        assertFalse(gate.canCapture(request, 1500, alipay, 1, interactive = true, locked = false))
        assertFalse(gate.canCapture(request, 1500, null, 1, interactive = true, locked = false))
    }

    @Test
    fun 切换窗口和超时使之前请求过期() {
        val first = requireNotNull(gate.update(weChat, 1, true, listOf("支付成功"), false, 1000))
        val second = requireNotNull(gate.update(alipay, 2, true, listOf("交易详情"), false, 1500))
        assertFalse(gate.isCurrent(first, 1600))
        assertTrue(gate.isCurrent(second, 2000))
        assertFalse(gate.isCurrent(second, 6001))
        assertNull(gate.update(alipay, 2, false, listOf("交易详情"), false, 7000))
        assertNull(gate.update("com.sankuai.meituan", 2, true, listOf("支付成功"), false, 9000))
    }
}

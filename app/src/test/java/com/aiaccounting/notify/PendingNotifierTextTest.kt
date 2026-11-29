package com.aiaccounting.notify

import org.junit.Assert.assertEquals
import org.junit.Test

/** 通知上的摘要文案。 */
class PendingNotifierTextTest {

    @Test
    fun `有商户时优先显示商户`() {
        assertEquals("美团 · ¥23.88", PendingNotifier.summarize(2388, "美团", "读屏：订单已完成"))
    }

    @Test
    fun `没有商户时退回备注`() {
        assertEquals(
            "读屏：订单已完成 · ¥21.90",
            PendingNotifier.summarize(2190, null, "读屏：订单已完成"),
        )
    }

    @Test
    fun `都没有时用兜底文案`() {
        assertEquals("一笔支出 · ¥1.00", PendingNotifier.summarize(100, null, null))
    }

    @Test
    fun `空字符串按没有处理`() {
        assertEquals("一笔支出 · ¥18.00", PendingNotifier.summarize(1800, "  ", ""))
    }

    @Test
    fun `分位补零`() {
        assertEquals("某商户 · ¥5.05", PendingNotifier.summarize(505, "某商户", null))
        assertEquals("某商户 · ¥1800.00", PendingNotifier.summarize(180000, "某商户", null))
    }
}

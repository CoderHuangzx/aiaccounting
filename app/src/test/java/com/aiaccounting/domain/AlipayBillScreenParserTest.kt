package com.aiaccounting.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** 支付宝「账单详情」读屏解析（2026-12-28 真机无障碍 BFS 文本）。 */
class AlipayBillScreenParserTest {

    private val shanghai = ZoneId.of("Asia/Shanghai")

    private fun millis(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int = 0): Long =
        LocalDateTime.of(year, month, day, hour, minute, second).atZone(shanghai).toInstant().toEpochMilli()

    /** 真机 uiautomator dump 按服务 collectTexts 的 BFS 顺序重放出来的 39 行。 */
    private val realBill = listOf(
        "返回", "\ue642", "账单详情", "-143.00", "交易成功",
        "管理自动扣款", "乐刻运动自动续费服务", "支付时间", "2026-12-28 10:28:32",
        "付款方式", "花呗", "商品说明", "支付奖励", "收款方全称", "杭州乐刻网络技术有限公司",
        "更多", "账单管理", "2026年度总结来了", "计入收支", "开关", "联系商家", "乐刻运动",
        "账单分类", "运动户外", "标签", "请选择", "为您推荐", "备注", "添加", "联系商家",
        "查看往来记录", "AA收款", "往来流水证明", "申请电子回单", "去分期", "对此订单有疑问",
        "周期代扣健身卡", "立即领取45积分", "健身",
    )

    @Test
    fun `真机支付宝账单详情能读出金额商户时间分类`() {
        val parsed = AlipayBillScreenParser.parse(realBill, shanghai)
        assertEquals(14300L, parsed?.amountCents)
        assertEquals(TxType.EXPENSE, parsed?.type)
        assertEquals("乐刻运动", parsed?.merchant)
        assertEquals(millis(2026, 12, 28, 10, 28, 32), parsed?.occurredAtMillis)
        assertEquals("运动户外", parsed?.categoryHint)
        assertTrue(parsed?.evidence.orEmpty().contains("143.00"))
    }

    @Test
    fun `Unicode 减号也能识别`() {
        val texts = realBill.map { if (it == "-143.00") "−143.00" else it }
        assertEquals(14300L, AlipayBillScreenParser.parse(texts, shanghai)?.amountCents)
    }

    @Test
    fun `交易关闭不记`() {
        val texts = realBill.map { if (it == "交易成功") "交易关闭" else it }
        assertNull(AlipayBillScreenParser.parse(texts, shanghai))
    }

    @Test
    fun `退款成功不记`() {
        val texts = realBill.map { if (it == "交易成功") "退款成功" else it }
        assertNull(AlipayBillScreenParser.parse(texts, shanghai))
    }

    @Test
    fun `没有支付时间不记`() {
        val texts = realBill.filterNot { it == "2026-12-28 10:28:32" }
        assertNull(AlipayBillScreenParser.parse(texts, shanghai))
    }

    @Test
    fun `普通支付宝聊天页不记`() {
        val texts = listOf("张三", "已付款吗？", "交易成功", "¥143.00", "支付时间", "2026-12-28 10:28:32")
        assertNull(AlipayBillScreenParser.parse(texts, shanghai))
    }

    @Test
    fun `正数金额（收款）不当作支出`() {
        val texts = realBill.map { if (it == "-143.00") "143.00" else it }
        assertNull(AlipayBillScreenParser.parse(texts, shanghai))
    }

    @Test
    fun `没有联系商家时用收款方全称兜底`() {
        val texts = realBill.filterNot { it == "联系商家" || it == "乐刻运动" }
        val parsed = AlipayBillScreenParser.parse(texts, shanghai)
        assertEquals("杭州乐刻网络技术有限公司", parsed?.merchant)
        assertEquals(14300L, parsed?.amountCents)
    }

    @Test
    fun `交易详情支持拆分的金额节点和不同时间标签`() {
        val lines = listOf("交易详情", "－", "￥", "1,234.50", "付款成功", "支付方式：花呗",
            "交易时间", "2026年12月28日", "10:28:32", "收款方：青禾面馆")
        val parsed = AlipayBillScreenParser.parse(lines, shanghai)
        assertEquals(123450L, parsed?.amountCents)
        assertEquals("青禾面馆", parsed?.merchant)
        assertEquals(millis(2026, 12, 28, 10, 28, 32), parsed?.occurredAtMillis)
    }

    @Test
    fun `付款结果页允许实付金额和独立完成按钮`() {
        val lines = listOf("支付成功", "青禾面馆", "￥12.80", "完成")
        val parsed = AlipayBillScreenParser.parse(lines, shanghai)
        assertEquals(1280L, parsed?.amountCents)
        assertEquals("青禾面馆", parsed?.merchant)
        assertEquals(TxType.EXPENSE, parsed?.type)
        assertNull(parsed?.occurredAtMillis)
        assertEquals(1280L, AlipayBillScreenParser.parse(
            listOf("付款成功", "订单金额￥15.00", "实付金额", "12.80元", "付款方式", "花呗", "完成"),
        )?.amountCents)
    }

    @Test
    fun `付款结果页拦截聊天营销退款及金额不明确的页面`() {
        val base = listOf("支付成功", "￥12.80", "完成")
        for (suffix in listOf("退款中", "收款成功", "支付失败", "待支付", "￥88.00", "账单详情", "支付时间")) {
            assertNull(suffix, AlipayBillScreenParser.parse(base + suffix))
        }
        assertNull(AlipayBillScreenParser.parse(listOf("支付成功了吗？", "￥12.80", "完成")))
        assertNull(AlipayBillScreenParser.parse(listOf("支付成功", "领取优惠券￥8.00", "完成")))
        assertNull(AlipayBillScreenParser.parse(listOf("支付成功", "￥12.80")))
    }
}

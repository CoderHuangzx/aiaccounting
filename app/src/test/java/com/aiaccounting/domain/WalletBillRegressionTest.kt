package com.aiaccounting.domain

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** 两张隔夜账单的端侧 OCR 输出，替换商户和单号，不保留截图。 */
class WalletBillRegressionTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val viewedAt = millis("2027-01-02T09:45:00")
    private fun millis(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun 微信按字段取交易单号且允许隔夜补记() {
        val trade = "4500000000000000000012345678"
        val merchantOrder = "6900000000000000000087654321"
        val page = listOf("5G", "X", "全部账单", "青禾面馆A1", "-100.57", "当前状态", "支付成功",
            "支付时闻", "2027年1月1日 20:29:17", "商品", "生活费用", "支付方式", "零线",
            "交易单号", trade, "商户單号", merchantOrder, "账单服务", "发起群收款")
        val bill = requireNotNull(WeChatPayScreenParser.parseOcr(page, zone))
        assertEquals(10057L, bill.amountCents)
        assertEquals("青禾面馆A1", bill.merchant)
        assertEquals(TxType.EXPENSE, bill.type)
        assertEquals(millis("2027-01-01T20:29:17"), bill.occurredAtMillis)
        assertEquals(trade, bill.tradeNo)
        assertTrue(WeChatCaptureGate.isRecent(bill.occurredAtMillis, viewedAt, bill.tradeNo))
        assertFalse(WeChatCaptureGate.isRecent(bill.occurredAtMillis, viewedAt))
        val ambiguous = page.filterNot { it == "交易单号" }
        assertNull(WeChatPayScreenParser.parseOcr(ambiguous, zone)?.tradeNo)
    }

    @Test
    fun 金额小数部分单独成行时不丢分() {
        val lines = listOf("支付成功", "青禾面馆", "¥", "12", ".80", "完成")
        assertEquals(1280L, WeChatPayScreenParser.parseOcr(lines)?.amountCents)
        assertEquals(1280L, AlipayBillScreenParser.parse(lines)?.amountCents)
    }

    @Test
    fun 正号金额及聊天提问都不能作为支出() {
        for (page in listOf(listOf("支付成功", "+10.00", "完成"), listOf("支付成功了吗？", "¥10.00", "完成"))) {
            assertNull(WeChatPayScreenParser.parse(page))
            assertNull(WeChatPayScreenParser.parseOcr(page))
            assertNull(AlipayBillScreenParser.parse(page))
        }
    }

    @Test
    fun 支付宝详情允许字形误读但不把导航或标签当成商户与分类() {
        val page = listOf("5G", "09:45 y", "く账单情", "全部耿羊", "-125.00", "交易成功",
            "支付时闻", "2027-01-02 00:33:|7", "付款方式", "花呗〉", "商品说明", "日用商品",
            "支付奖励", "立即领8积分", "更多し", "耿单管理", "账单分类", "标签", "请选择 >",
            "为您推荐", "日用品 +", "计入收支", "备注", "添加>", "AA收款")
        val bill = requireNotNull(AlipayBillScreenParser.parseOcr(page, zone))
        assertEquals(12500L, bill.amountCents)
        assertEquals(TxType.EXPENSE, bill.type)
        assertEquals(millis("2027-01-02T00:33:17"), bill.occurredAtMillis)
        assertTrue(AlipayBillCaptureGate.isRecent(requireNotNull(bill.occurredAtMillis), viewedAt))
        assertNull(bill.merchant)
        assertNull(bill.categoryHint)
        assertNull(AlipayBillScreenParser.parseOcr(page - "计入收支"))
        assertNull(AlipayBillScreenParser.parseOcr(page - "交易成功"))
        assertNull(AlipayBillScreenParser.parseOcr(page - "-125.00"))
    }
}

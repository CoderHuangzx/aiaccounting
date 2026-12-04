package com.aiaccounting.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 京东订单页的真实文案（2026-12-04 截图）。
 *
 * 之前这两笔漏记的原因：
 * 1. 京东已签收/已完成的订单页上没有「待发货 / 支付成功」这类词，状态词直接不命中；
 * 2. 「实付款 共减¥9.04 合计¥17.46」里的 9.04 是优惠金额，被当成了实付金额。
 */
class JdOrderScreenParserTest {

    /** 第一笔：百草味华夫饼 ¥17.46，支付方式京东白条。 */
    private val wafflePage = listOf(
        "完成",
        "取件码：2-1-8211",
        "复制",
        "自营",
        "百草味京东自营旗舰店",
        "进店",
        "到手¥17.46",
        "¥20.5",
        "数量X1，【镇店爆款】",
        "实付款",
        "共减¥9.04 合计¥17.46",
        "订单编号",
        "36914110147315201",
        "复制",
        "交易快照",
        "支付方式",
        "京东白条",
        "支付时间",
        "2026-11-23 22:35:23",
        "下单时间",
        "2026-11-23 22:35:21",
        "配送方式",
        "便民驿站-南京大发融悦3栋门面房店菜鸟驿站",
    )

    /** 第二笔：ATK 鼠标 ¥139.15。 */
    private val mousePage = listOf(
        "已签收",
        "您的订单已签收，可对快递员的服务进行评价",
        "自营",
        "ATK京东自营旗舰店",
        "进店",
        "到手¥139.15",
        "¥139.4",
        "数量X1，A9 Plus 黑色，中手型",
        "实付款",
        "共减¥0.25 合计¥139.15",
        "订单编号",
        "3701411009032246",
        "复制",
        "交易快照",
        "支付方式",
        "白条账单",
        "京东白条",
        "支付时间",
        "2026-12-03 23:27:31",
        "下单时间",
        "2026-12-03 23:27:29",
    )

    @Test
    fun `已完成的京东订单能认出实付金额`() {
        val parsed = OrderScreenParser.parse(wafflePage)
        assertNotNull("京东已完成订单页应该能认出来", parsed)
        assertEquals(1746L, parsed?.amountCents)
        assertEquals(TxType.EXPENSE, parsed?.type)
        assertEquals("36914110147315201", parsed?.orderNo)
    }

    @Test
    fun `已签收的京东订单也能认出`() {
        val parsed = OrderScreenParser.parse(mousePage)
        assertNotNull(parsed)
        assertEquals(13915L, parsed?.amountCents)
        assertEquals("3701411009032246", parsed?.orderNo)
    }

    @Test
    fun `优惠金额不能被当成实付款`() {
        val parsed = OrderScreenParser.parse(wafflePage)
        assertEquals("9.04 是共减金额，不能当实付", 1746L, parsed?.amountCents)
    }

    @Test
    fun `店铺名能作为商户`() {
        val parsed = OrderScreenParser.parse(wafflePage)
        assertEquals("百草味京东自营旗舰店", parsed?.merchant)
    }

    @Test
    fun `只有商品价没有实付款标签时不记`() {
        val productPage = listOf(
            "ATK蜻蜓A9无线鼠标",
            "¥139.15",
            "加入购物车",
            "立即购买",
        )
        assertNull(OrderScreenParser.parse(productPage))
    }
}

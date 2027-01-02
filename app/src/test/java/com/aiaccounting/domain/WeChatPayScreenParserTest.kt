package com.aiaccounting.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** 微信「支付成功」页面的读屏解析（2026-11-26 真机文案）。 */
class WeChatPayScreenParserTest {

    @Test
    fun `支付成功页能读出金额与收款方`() {
        val texts = listOf(
            "支付成功",
            "只是不想失去您（*萍）",
            "¥ 3.50",
            "使用零钱支付",
            "交易状态",
            "支付成功，对方已收款",
            "完成",
        )
        val parsed = WeChatPayScreenParser.parse(texts)
        assertEquals(350L, parsed?.amountCents)
        assertEquals("只是不想失去您（*萍）", parsed?.merchant)
    }

    @Test
    fun `交易详情页按带负号的金额识别`() {
        val texts = listOf(
            "主页",
            "交易详情",
            "-3.50",
            "扫二维码付款-给只是不想失去您",
            "当前状态",
            "支付成功",
            "收款方备注",
            "二维码收款",
            "支付方式",
            "零钱",
            "转账时间",
            "2026年11月25日 08:21:45",
            "转账单号",
            "10001073012026112500209018632084",
        )
        val parsed = WeChatPayScreenParser.parse(texts)
        assertEquals(350L, parsed?.amountCents)
        assertEquals("只是不想失去您", parsed?.merchant)
    }

    @Test
    fun `微信收款码页面算支出而不是收入`() {
        val texts = listOf("支付成功", "某商户", "¥ 12.80", "使用零钱支付")
        val parsed = WeChatPayScreenParser.parse(texts)
        assertEquals(1280L, parsed?.amountCents)
    }

    // ── 收款页面（2026-11-26 真机：你已收款 ¥1800.00）──────────────────

    @Test
    fun `收款页面记成收入`() {
        val texts = listOf(
            "你已收款，资金已存入零钱",
            "¥ 1800.00",
            "零钱余额",
            "转账时间",
            "2026年11月26日 17:28:11",
            "收款时间",
            "2026年11月26日 17:28:30",
            "账单详情",
        )
        val parsed = WeChatPayScreenParser.parse(texts)
        assertEquals(180000L, parsed?.amountCents)
        assertEquals(TxType.INCOME, parsed?.type)
    }

    @Test
    fun `收款到账也能认出是收入`() {
        val texts = listOf("收款到账", "¥ 20.00", "零钱余额", "账单详情")
        val parsed = WeChatPayScreenParser.parse(texts)
        assertEquals(2000L, parsed?.amountCents)
        assertEquals(TxType.INCOME, parsed?.type)
    }

    @Test
    fun `付款页仍然是支出`() {
        val texts = listOf("支付成功", "只是不想失去您（*萍）", "¥ 3.50", "使用零钱支付", "完成")
        assertEquals(TxType.EXPENSE, WeChatPayScreenParser.parse(texts)?.type)
    }

    @Test
    fun `普通聊天页面不会被当成支付`() {
        val texts = listOf("只是不想失去您", "晚上一起吃饭吗", "19:30", "3.50")
        assertNull(WeChatPayScreenParser.parse(texts))
    }

    @Test
    fun `聊天里提到支付成功但没有金额也不记`() {
        val texts = listOf("支付成功了吗？", "好的", "完成了")
        assertNull(WeChatPayScreenParser.parse(texts))
    }

    @Test
    fun `营销文案不记`() {
        val texts = listOf("支付成功", "立减5元", "¥ 3.50", "使用零钱支付")
        assertNull(WeChatPayScreenParser.parse(texts))
    }

    @Test
    fun `金额为0不记`() {
        val texts = listOf("支付成功", "¥ 0.00", "使用零钱支付")
        assertNull(WeChatPayScreenParser.parse(texts))
    }

    // ── 截屏 OCR 文案（2026-12-24 真机：微信 8.0.81 无障碍树被清空）──────────

    private val shanghai = ZoneId.of("Asia/Shanghai")

    private fun millis(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int = 0): Long =
        LocalDateTime.of(year, month, day, hour, minute, second).atZone(shanghai).toInstant().toEpochMilli()

    @Test
    fun `OCR 账单详情页能读出金额商户支付时间与交易单号`() {
        // 按 2026-12-24 真机截图逐行写的 OCR 结果（含状态栏噪声）
        val texts = listOf(
            "10:49", "5G", "VPN", "13",
            "扫二维码付款-给只是不想失去您",
            "−3.50",
            "当前状态", "支付成功",
            "收款方备注", "二维码收款",
            "支付方式", "零钱",
            "支付时间", "2026年12月23日 08:52:18",
            "交易单号", "10001073012026122300132220950073",
            "账单服务", "对订单有疑惑", "发起群收款", "申请电子凭证", "查看往来交易",
            "本服务由财付通提供",
        )
        val parsed = WeChatPayScreenParser.parseOcr(texts, shanghai)
        assertEquals(350L, parsed?.amountCents)
        assertEquals(TxType.EXPENSE, parsed?.type)
        assertEquals("只是不想失去您", parsed?.merchant)
        assertEquals(millis(2026, 12, 23, 8, 52, 18), parsed?.occurredAtMillis)
        assertEquals("10001073012026122300132220950073", parsed?.tradeNo)
    }

    @Test
    fun `OCR 的 Unicode 减号千分位和字间空格都能归一化`() {
        val texts = listOf(
            "10:20",
            "支 付 成 功",
            "交 易 单 号",
            "4500000239202612023279125925",
            "−1,202.33",
            "当 前 状 态",
            "支 付 时 间",
            "2026年12月2日 17:44:00",
            "支 付 方 式",
            "零 钱",
        )
        val parsed = WeChatPayScreenParser.parseOcr(texts, shanghai)
        assertEquals(120233L, parsed?.amountCents)
        assertEquals(millis(2026, 12, 2, 17, 44), parsed?.occurredAtMillis)
        assertEquals("4500000239202612023279125925", parsed?.tradeNo)
    }

    @Test
    fun `OCR 支付成功页仍能读出金额和商户`() {
        val texts = listOf(
            "10:49", "5G",
            "支付成功",
            "只是不想失去您（*萍）",
            "¥3.50",
            "使用零钱支付",
            "交易状态",
            "支付成功，对方已收款",
            "完成",
        )
        val parsed = WeChatPayScreenParser.parseOcr(texts, shanghai)
        assertEquals(350L, parsed?.amountCents)
        assertEquals(TxType.EXPENSE, parsed?.type)
        assertEquals("只是不想失去您（*萍）", parsed?.merchant)
        assertNull(parsed?.occurredAtMillis)
    }

    @Test
    fun `OCR 聊天截图里只出现支付成功和金额不记`() {
        val texts = listOf("张三", "支付成功了吗？", "¥ 3.50", "完成")
        assertNull(WeChatPayScreenParser.parseOcr(texts, shanghai))
    }

    @Test
    fun `OCR 简版成功页只有商家金额和完成按钮`() {
        val texts = listOf("10:49", "微信支付", "支 付 成 功", "青禾面馆", "￥", "１２．８０", "完成")
        val parsed = WeChatPayScreenParser.parseOcr(texts, shanghai)
        assertEquals(1280L, parsed?.amountCents)
        assertEquals("青禾面馆", parsed?.merchant)
        assertNull(parsed?.occurredAtMillis)
    }

    @Test
    fun `OCR 丢了货币符号要有额外付款信息才认定金额`() {
        val lines = listOf("付款成功", "青禾面馆", "12.80", "完成")
        assertNull(WeChatPayScreenParser.parseOcr(lines))
        assertEquals(1280L, WeChatPayScreenParser.parseOcr(lines + "付款方式 银行卡")?.amountCents)
        assertEquals(1280L, WeChatPayScreenParser.parseOcr(listOf("支付成功", "12.80元", "完成"))?.amountCents)
    }

    @Test
    fun `详情页识别短横线日期且时间残缺不能当成刚付款`() {
        val lines = listOf("账单详情", "青禾面馆", "−12.80", "当前状态", "支付成功", "支付方式", "支付时间")
        val parsed = WeChatPayScreenParser.parseOcr(lines + "2026-12-23 08:52:18", shanghai)
        assertEquals(1280L, parsed?.amountCents)
        assertEquals(millis(2026, 12, 23, 8, 52, 18), parsed?.occurredAtMillis)
        assertNull(WeChatPayScreenParser.parseOcr(lines + "2026-12-23"))
        assertNull(WeChatPayScreenParser.parse(lines + "2026年13月23日 08:52:18"))
    }

    @Test
    fun `不能用优惠金额或失败页入账`() {
        val base = listOf("支付成功", "青禾面馆", "¥12.80", "完成", "支付方式")
        assertNull(WeChatPayScreenParser.parseOcr(base + "已退款"))
        assertNull(WeChatPayScreenParser.parseOcr(base + "¥8.80"))
        assertNull(WeChatPayScreenParser.parseOcr(listOf("支付成功", "立减¥5.00", "完成")))
    }

    @Test
    fun `OCR 收款详情页记成收入并带交易单号`() {
        val texts = listOf(
            "当前状态", "已收款",
            "收款时间", "2026年12月24日 09:05:10",
            "转账单号", "10001073012026122400132220950099",
            "＋1,800.00",
            "零钱余额",
        )
        val parsed = WeChatPayScreenParser.parseOcr(texts, shanghai)
        assertEquals(TxType.INCOME, parsed?.type)
        assertEquals(180000L, parsed?.amountCents)
        assertEquals(millis(2026, 12, 24, 9, 5, 10), parsed?.occurredAtMillis)
    }

    @Test
    fun `ML Kit 真机输出：两列错位且支付时间被读成支付时闻仍能解析`() {
        // 2026-12-24 真机 dump 的 ML Kit 原始行（按 block 返回顺序，标签和值并不相邻）
        val texts = listOf(
            "X", "当前状态", "收款方备注",
            "扫二雅码付款-给只是不想失去您",
            "支付方式", "支付时闻", "交易单号", "耿单服务", "支付成功", "收款方服务",
            "二雅碼收款", "零线", "-3.50", "2026年12月23日08:52:18",
            "对打单有疑惑", "④申请电子凭证",
            "10001073012026122300132220950073",
            "国收教方名片", "5G", "VPNl会®", "发起群收款", "本服务由财付通提供", "与查看往来交易",
        )
        val parsed = WeChatPayScreenParser.parseOcr(texts, shanghai)
        assertEquals(350L, parsed?.amountCents)
        assertEquals(TxType.EXPENSE, parsed?.type)
        assertEquals("只是不想失去您", parsed?.merchant)
        assertEquals(millis(2026, 12, 23, 8, 52, 18), parsed?.occurredAtMillis)
        assertEquals("10001073012026122300132220950073", parsed?.tradeNo)
    }

    @Test
    fun `OCR 支付成功页的行顺序被打乱时仍能找到商户名`() {
        // ML Kit 的 block 顺序可能把商户名放到金额后面；不要把状态栏的 VPN 当商户
        val texts = listOf(
            "10:49", "5G", "VPN", "支付成功", "¥7.80", "完成", "使用零钱支付",
            "交易状态", "支付成功，对方已收款", "只是不想失去您（*萍）",
        )
        val parsed = WeChatPayScreenParser.parseOcr(texts, shanghai)
        assertEquals(780L, parsed?.amountCents)
        assertEquals("只是不想失去您（*萍）", parsed?.merchant)
    }
}

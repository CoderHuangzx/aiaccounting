package com.aiaccounting.notify

import android.app.Notification
import com.aiaccounting.domain.PaymentParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WalletNotificationTest {
    @Test
    fun 金额只在展开正文也能识别() {
        val notification = Notification().apply {
            extras.putCharSequence(Notification.EXTRA_TITLE, "交易提醒")
            extras.putCharSequence(Notification.EXTRA_TEXT, "你有一条新消息")
            extras.putCharSequence(Notification.EXTRA_BIG_TEXT, "你有一笔125.00元的支出，点击查看详情")
        }
        val (title, body) = PaymentNotificationService.notificationContent(notification, PaymentParser.Channel.ALIPAY)
        assertEquals(12500L, PaymentParser.parse("com.eg.android.AlipayGphone", title, body)?.amountCents)
    }

    @Test
    fun 多条消息只读最新一条并且不复用旧金额() {
        val notification = Notification().apply {
            extras.putCharSequence(Notification.EXTRA_TITLE, "微信支付")
            extras.putCharSequenceArray(Notification.EXTRA_TEXT_LINES, arrayOf("支付成功¥10.00", "支付成功¥100.57"))
        }
        fun parse(): Long? {
            val (title, body) = PaymentNotificationService.notificationContent(notification, PaymentParser.Channel.WECHAT)
            return PaymentParser.parse("com.tencent.mm", title, body)?.amountCents
        }
        assertEquals(10057L, parse())
        notification.extras.putCharSequenceArray(Notification.EXTRA_TEXT_LINES, arrayOf("支付成功¥10.00", "消息提醒"))
        assertNull(parse())
    }
}

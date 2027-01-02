package com.aiaccounting.accessibility

import com.aiaccounting.domain.PaymentScreenText

/** 只有刚切换的窗口或新出现的支付页能触发 OCR。内容刷新不能无限延长识别时间。 */
internal class WalletOcrWindow {
    data class Request(val pkg: String, val windowId: Int, val startedAt: Long)

    private var window: Request? = null
    @Volatile private var current: Request? = null
    private var sawPaymentPage = false

    fun update(
        pkg: String,
        windowId: Int,
        windowChanged: Boolean,
        texts: List<String>,
        parsed: Boolean,
        now: Long,
    ): Request? {
        val weChat = pkg == OrderAccessibilityService.WECHAT_PACKAGE
        if (!weChat && pkg != OrderAccessibilityService.ALIPAY_PACKAGE) {
            window = null
            current = null
            return null
        }
        val all = PaymentScreenText.compact(texts.joinToString(""))
        val payment = !PaymentScreenText.rejected(all) && PAYMENT_HINTS.any(all::contains)
        if (windowChanged || window?.pkg != pkg || window?.windowId != windowId) {
            window = if (windowChanged || payment) Request(pkg, windowId, now) else null
            sawPaymentPage = false
        }
        if (payment && !sawPaymentPage) window = Request(pkg, windowId, now)
        if (payment) sawPaymentPage = true
        // 微信会只留下空节点或少量导航文字。支付宝仅在读到支付/账单线索时才允许截图。
        val blankWeChat = weChat && texts.all { it.trim() in PLACEHOLDERS }
        if (parsed) window = null
        current = window?.takeIf { (payment || blankWeChat) && now - it.startedAt in 0..4_500L }
        return current
    }

    fun isCurrent(request: Request, now: Long): Boolean =
        request == current && now - request.startedAt in 0..4_500L

    fun canCapture(
        request: Request,
        now: Long,
        pkg: String?,
        windowId: Int,
        interactive: Boolean,
        locked: Boolean,
    ) = interactive && !locked && request.pkg == pkg && request.windowId == windowId && isCurrent(request, now)

    private companion object {
        val PAYMENT_HINTS = listOf(
            "账单详情", "交易详情", "支付成功", "付款成功", "支付完成", "交易单号",
            "转账单号", "收款成功", "支付时间", "账单分类", "当前状态", "付款方式", "支付方式",
        )
        val PLACEHOLDERS = setOf("微信", "返回", "关闭", "加载中", "加载中...", "正在加载", "更多", "WeChat")
    }
}

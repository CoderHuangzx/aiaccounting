package com.aiaccounting.accessibility

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.aiaccounting.AccountingApp
import com.aiaccounting.data.AutoSource
import com.aiaccounting.data.AutoSourceSettings
import com.aiaccounting.domain.AlipayBillCaptureGate
import com.aiaccounting.domain.AlipayBillScreenParser
import com.aiaccounting.domain.OrderScreenParser
import com.aiaccounting.domain.WeChatPayScreenParser
import com.aiaccounting.domain.WeChatCaptureGate
import com.aiaccounting.domain.TxSource
import com.aiaccounting.domain.TxType
import com.aiaccounting.notify.PendingNotifier
import com.aiaccounting.ocr.AccessibilityScreenshot
import com.aiaccounting.ocr.ScreenTextRecognizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 读屏记账：在淘宝 / 天猫 / 京东 / 抖音 / 美团 的订单页上认「下单成功」「退款成功」。
 *
 * 为什么需要它：这类 App 内下单，真正扣款（以及通知）可能延迟到确认收货或 7 天后，
 * 靠通知抓不到「下单」这个时间点。读屏能拿到页面上的「实付款 ¥xx」，下单即记。
 *
 * 安全约束：
 * - 只在白名单 App 里跑，且只读当前窗口文字，不模拟点击；
 * - 认出来的记录一律进「待确认」收件箱，人工过一眼；
 * - 同一笔（类型+金额+店铺）60 秒内只记一次，避免页面刷新重复入账。
 */
class OrderAccessibilityService : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val screenTextRecognizer = ScreenTextRecognizer()

    /** 微信空白树 → 截图 OCR 的请求。CONFLATED：只保留最新一次，不排队堆积。 */
    private val weChatOcrRequests = Channel<Unit>(Channel.CONFLATED)
    private var weChatOcrWorkerStarted = false
    private var lastWeChatOcrAt = 0L
    private var lastWeChatWindowChangeAt = 0L

    override fun onCreate() {
        super.onCreate()
        startWeChatOcrWorker()
    }

    override fun onDestroy() {
        scope.cancel()
        screenTextRecognizer.close()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 用户关掉「读屏记账」就完全不看屏幕
        if (!AutoSourceSettings(this).isEnabled(AutoSource.ACCESSIBILITY)) return

        val packageName = event?.packageName?.toString() ?: return
        if (packageName !in WATCHED_PACKAGES) return

        val type = event.eventType
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) {
            return
        }

        // 关键一道闸：event 里的包名可能是「上一个窗口」的残留，
        // 真正的前台必须以当前活动窗口的根节点为准。
        // 少了这一步会读到我们自己的记账界面，从「-5.11」「-4.11」里抠金额，形成自我记账的死循环。
        // 微信 8.0.81+ 连 root 都可能是 null（敏感窗口），这时只能退回用 active window 的包名核对。
        val root = rootInActiveWindow
        val foregroundPackage = root?.packageName?.toString() ?: activeWindowPackage() ?: return
        if (foregroundPackage !in WATCHED_PACKAGES) return

        val texts = collectTexts(root)

        // 微信走单独的解析：扫个人收款码付款时微信不发通知。
        // 8.0.81 起微信把无障碍节点整棵清空（texts 为空），改走「截屏 + 端侧 OCR」。
        if (foregroundPackage == WECHAT_PACKAGE) {
            if (texts.isEmpty()) {
                requestWeChatScreenshotOcr(type)
            } else {
                recordWeChatPayment(foregroundPackage, texts)
            }
            return
        }
        if (texts.isEmpty()) return

        // 支付宝「账单详情」兜底：交易提醒通知偶尔会被系统漏掉，用户在详情页停着就能补记
        if (foregroundPackage == ALIPAY_PACKAGE) {
            val bill = AlipayBillScreenParser.parse(texts)
            if (bill != null) {
                saveAlipayBill(bill, texts)
                return
            }
        }

        val parsed = OrderScreenParser.parse(texts)
        if (parsed == null) {
            // 看着像订单页却没认出来（京东已签收页就是这么漏的）→ 留一条日志，
            // 以后按真实文案补规则，不用再靠用户复现
            val joined = texts.joinToString(" ")
            val looksLikeOrder = (joined.contains("实付款") || joined.contains("订单编号")) &&
                joined.contains("¥")
            if (looksLikeOrder) {
                val repository = (application as AccountingApp).repository
                scope.launch {
                    runCatching {
                        repository.recordRawCapture(
                            packageName = foregroundPackage,
                            title = "订单页（未解析）",
                            text = joined.take(300),
                            parsed = false,
                            reason = "订单页文案没匹配到金额/状态",
                        )
                    }
                }
            }
            return
        }

        // 有订单编号就按编号判重（同一单反复打开不会重复记）；
        // 没有就退回「类型+金额+店铺」。
        val signature = parsed.orderNo?.let { "no:$it" }
            ?: "${parsed.kind}|${parsed.amountCents}|${parsed.merchant.orEmpty()}"
        val now = System.currentTimeMillis()
        val prefs = getSharedPreferences("order_screen", MODE_PRIVATE)
        val lastSignature = prefs.getString(KEY_SIGNATURE, null)
        val lastAt = prefs.getLong(KEY_TIME, 0L)
        if (signature == lastSignature && now - lastAt < DEDUPE_WINDOW_MS) return
        prefs.edit().putString(KEY_SIGNATURE, signature).putLong(KEY_TIME, now).apply()

        val repository = (application as AccountingApp).repository
        scope.launch {
            runCatching {
                repository.ensureSeeded()
                repository.recordRawCapture(
                    packageName = foregroundPackage,
                    title = parsed.kind.label + "：" + parsed.evidence,
                    text = texts.joinToString(" ").take(300),
                    parsed = true,
                    reason = null,
                )

                val accountName = if (foregroundPackage.startsWith("com.taobao") ||
                    foregroundPackage.startsWith("com.tmall")
                ) {
                    "支付宝"
                } else {
                    "微信"
                }
                val accountId = repository.accountIdByName(accountName)
                    ?: repository.accounts().firstOrNull()?.id
                val categoryId = repository.resolveCategoryId(parsed.merchant, parsed.type)
                if (accountId != null && categoryId != null) {
                    repository.addCapturedTransaction(
                        type = parsed.type,
                        amountCents = parsed.amountCents,
                        categoryId = categoryId,
                        accountId = accountId,
                        occurredAt = now,
                        merchant = parsed.merchant,
                        note = "读屏：" + parsed.evidence,
                        source = TxSource.NOTIFICATION,
                    )
                    // 读到就提醒一次：待确认收件箱有东西了
                    PendingNotifier.show(
                        context = this@OrderAccessibilityService,
                        count = repository.pendingCount(),
                        summary = PendingNotifier.summarize(
                            parsed.amountCents,
                            parsed.merchant,
                            "读屏记账",
                        ),
                    )
                }
            }
        }
    }

    override fun onInterrupt() = Unit

    /**
     * 微信「支付成功」页面 → 记一笔支出。
     *
     * 微信给个人收款码付款时**不推系统通知**（通知只覆盖商户收款），
     * 通知捕捉这条路对这类支付是断的：旧版微信靠读屏，8.0.81+ 靠截屏 OCR。
     */
    private fun recordWeChatPayment(packageName: String, texts: List<String>) {
        val parsed = WeChatPayScreenParser.parse(texts) ?: return
        saveWeChatParsed(packageName, texts, parsed, viaOcr = false)
    }

    /** 读屏与截图 OCR 共用：去重 → 留档 → 生成一条「待确认」。 */
    private fun saveWeChatParsed(
        packageName: String,
        texts: List<String>,
        parsed: WeChatPayScreenParser.Result,
        viaOcr: Boolean,
    ) {
        val now = System.currentTimeMillis()
        val paidAt = parsed.occurredAtMillis
        // 翻旧账单不是「新消费」：只认最近半小时内发生的支付，避免把历史记录再记一遍
        if (!WeChatCaptureGate.isRecent(paidAt, now)) return
        val occurredAt = paidAt ?: now

        // 有交易单号就按单号判重（成功页 → 详情页是同一笔）；没有就退回类型+金额+商户。
        val signature = parsed.tradeNo?.let { "wechat|no|$it" }
            ?: "wechat|${parsed.type}|${parsed.amountCents}|${parsed.merchant.orEmpty()}"
        val prefs = getSharedPreferences("order_screen", MODE_PRIVATE)
        val lastSignature = prefs.getString(KEY_SIGNATURE, null)
        val lastAt = prefs.getLong(KEY_TIME, 0L)
        if (signature == lastSignature && now - lastAt < DEDUPE_WINDOW_MS) return
        prefs.edit().putString(KEY_SIGNATURE, signature).putLong(KEY_TIME, now).apply()

        val repository = (application as AccountingApp).repository
        scope.launch {
            runCatching {
                repository.ensureSeeded()
                repository.recordRawCapture(
                    packageName = packageName,
                    title = if (viaOcr) "截图 OCR：" + parsed.evidence else parsed.evidence,
                    text = texts.joinToString(" ").take(400),
                    parsed = true,
                    reason = null,
                )
                val accountId = repository.accountIdByName("微信")
                    ?: repository.accounts().firstOrNull()?.id
                // 收款页是收入、支付页是支出，方向由解析结果决定
                val categoryId = repository.resolveCategoryId(parsed.merchant, parsed.type)
                if (accountId != null && categoryId != null) {
                    repository.addCapturedTransaction(
                        type = parsed.type,
                        amountCents = parsed.amountCents,
                        categoryId = categoryId,
                        accountId = accountId,
                        occurredAt = occurredAt,
                        merchant = parsed.merchant,
                        note = (if (viaOcr) "截图 OCR：" else "读屏：") + parsed.evidence,
                        source = TxSource.NOTIFICATION,
                        tradeNo = parsed.tradeNo,
                    )
                    PendingNotifier.show(
                        context = this@OrderAccessibilityService,
                        count = repository.pendingCount(),
                        summary = PendingNotifier.summarize(
                            parsed.amountCents,
                            parsed.merchant,
                            parsed.evidence,
                        ),
                    )
                }
            }
        }
    }

    // ── 微信 8.0.81+：无障碍节点被清空 → 无障碍截屏 + 端侧 OCR ─────────────

    /** 支付宝「账单详情」页 → 待确认。通知没抓到时，这条读屏路径能补上。 */
    private fun saveAlipayBill(bill: AlipayBillScreenParser.Result, texts: List<String>) {
        val now = System.currentTimeMillis()
        if (!AlipayBillCaptureGate.isRecent(bill.occurredAtMillis, now)) return

        // 同一张账单反复触发 content-changed 时只记一次；换了支付时间就是另一笔
        val signature = "alipay-bill|${bill.occurredAtMillis}|${bill.amountCents}|${bill.merchant.orEmpty()}"
        val prefs = getSharedPreferences("order_screen", MODE_PRIVATE)
        val lastSignature = prefs.getString(KEY_SIGNATURE, null)
        val lastAt = prefs.getLong(KEY_TIME, 0L)
        if (signature == lastSignature && now - lastAt < DEDUPE_WINDOW_MS) return
        prefs.edit().putString(KEY_SIGNATURE, signature).putLong(KEY_TIME, now).apply()

        val repository = (application as AccountingApp).repository
        scope.launch {
            runCatching {
                repository.ensureSeeded()
                val categoryNote = bill.categoryHint?.let { "（支付宝分类：$it）" }.orEmpty()
                repository.recordRawCapture(
                    packageName = ALIPAY_PACKAGE,
                    title = bill.evidence,
                    text = texts.joinToString(" ").take(400),
                    parsed = true,
                    reason = null,
                )
                val accountId = repository.accountIdByName("支付宝")
                    ?: repository.accounts().firstOrNull()?.id
                val categoryId = repository.resolveCategoryId(bill.merchant, bill.type)
                if (accountId != null && categoryId != null) {
                    repository.addCapturedTransaction(
                        type = bill.type,
                        amountCents = bill.amountCents,
                        categoryId = categoryId,
                        accountId = accountId,
                        occurredAt = bill.occurredAtMillis,
                        merchant = bill.merchant,
                        note = "读屏：" + bill.evidence + categoryNote,
                        source = TxSource.NOTIFICATION,
                    )
                    PendingNotifier.show(
                        context = this@OrderAccessibilityService,
                        count = repository.pendingCount(),
                        summary = PendingNotifier.summarize(
                            bill.amountCents,
                            bill.merchant,
                            "支付宝账单",
                        ),
                    )
                }
            }
        }
    }

    private fun requestWeChatScreenshotOcr(eventType: Int) {
        val now = SystemClock.elapsedRealtime()
        when (eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                lastWeChatWindowChangeAt = now
                weChatOcrRequests.trySend(Unit)
            }
            // 账单详情这类 WebView 页面切过来时刚进窗是「加载中」；
            // 只在刚换页的几秒内接受 CONTENT_CHANGED 重试。之后的（聊天消息、输入）一律不截。
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                if (now - lastWeChatWindowChangeAt <= WECHAT_PAGE_LOAD_WINDOW_MS) {
                    weChatOcrRequests.trySend(Unit)
                }
            }
        }
    }

    private fun startWeChatOcrWorker() {
        if (weChatOcrWorkerStarted) return
        weChatOcrWorkerStarted = true
        scope.launch {
            for (ignored in weChatOcrRequests) {
                // 页面跳转 / 支付成功弹层出现后，等它画完、文字稳定
                delay(OCR_SETTLE_MS)
                // 等待期间同一状态又抖了若干次，只按当前这一屏截一次
                while (weChatOcrRequests.tryReceive().isSuccess) Unit
                if (!canRunWeChatOcr()) continue

                val elapsed = SystemClock.elapsedRealtime() - lastWeChatOcrAt
                if (elapsed < MIN_WECHAT_OCR_INTERVAL_MS) delay(MIN_WECHAT_OCR_INTERVAL_MS - elapsed)
                if (!canRunWeChatOcr()) continue

                lastWeChatOcrAt = SystemClock.elapsedRealtime()
                runCatching { runWeChatScreenshotOcr() }
                    .onFailure { Log.w(TAG, "微信截图 OCR 失败：${it.javaClass.simpleName}") }

                // 冷却：识别期间新来的请求不能丢（可能已经翻到「账单详情」），留在 conflated
                // channel 里，冷却结束后只处理最新那一次
                delay(WECHAT_OCR_COOLDOWN_MS)
            }
        }
    }

    private fun canRunWeChatOcr(): Boolean {
        if (!AutoSourceSettings(this).isEnabled(AutoSource.ACCESSIBILITY)) return false
        val power = getSystemService(PowerManager::class.java) ?: return false
        if (!power.isInteractive) return false
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (keyguard?.isKeyguardLocked == true) return false
        return activePackageNow() == WECHAT_PACKAGE
    }

    private fun activePackageNow(): String? {
        val root = rootInActiveWindow
        root?.packageName?.toString()?.takeIf { it.isNotBlank() }?.let { return it }
        return activeWindowPackage()
    }

    private fun activeWindowPackage(): String? = runCatching {
        windows.firstOrNull { it.isActive }?.root?.packageName?.toString()
    }.getOrNull()

    private suspend fun runWeChatScreenshotOcr() {
        val bitmap = withTimeoutOrNull(SCREENSHOT_TIMEOUT_MS) {
            AccessibilityScreenshot.capture(this@OrderAccessibilityService)
        } ?: return
        val texts = try {
            withTimeoutOrNull(OCR_TIMEOUT_MS) { screenTextRecognizer.recognize(bitmap) }
        } finally {
            bitmap.recycle()
        }
        if (texts.isNullOrEmpty()) return

        val parsed = WeChatPayScreenParser.parseOcr(texts)
        if (parsed == null) {
            // 只有明显是微信支付/账单页却没认出来才留档（聊天页不留，避免噪音淹没日志）
            if (looksLikeWeChatBill(texts)) {
                val repository = (application as AccountingApp).repository
                runCatching {
                    repository.recordRawCapture(
                        packageName = WECHAT_PACKAGE,
                        title = "微信截图（未解析）",
                        text = texts.joinToString(" ").take(400),
                        parsed = false,
                        reason = "截图 OCR 文案没匹配到支付页规则",
                    )
                }
            }
            return
        }
        Log.d(TAG, "微信截图 OCR 识别到支付：${parsed.type} ${parsed.amountCents} 分")
        saveWeChatParsed(WECHAT_PACKAGE, texts, parsed, viaOcr = true)
    }

    private fun looksLikeWeChatBill(texts: List<String>): Boolean {
        val all = texts.joinToString("")
        return all.contains("交易单号") || all.contains("转账单号") ||
            (all.contains("当前状态") &&
                (all.contains("支付成功") || all.contains("已收款") || all.contains("已完成")))
    }

    private fun collectTexts(root: AccessibilityNodeInfo?): List<String> {
        val node = root ?: return emptyList()
        val result = mutableListOf<String>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(node)
        var visited = 0

        while (queue.isNotEmpty() && visited < MAX_NODES && result.size < MAX_TEXTS) {
            val current = queue.removeFirst()
            visited++
            current.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { result.add(it) }
            current.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                ?.let { result.add(it) }

            for (index in 0 until current.childCount) {
                current.getChild(index)?.let { queue.add(it) }
            }
        }
        return result
    }

    internal companion object {
        const val TAG = "OrderA11y"
        val WATCHED_PACKAGES = setOf(
            "com.taobao.taobao",
            "com.tmall.wireless",
            "com.jingdong.app.mall",
            "com.ss.android.ugc.aweme",
            "com.xunmeng.pinduoduo",
            "com.sankuai.meituan",
            "com.sankuai.meituan.takeoutnew",
            "com.tencent.mm",
            "com.eg.android.AlipayGphone",
        )
        const val WECHAT_PACKAGE = "com.tencent.mm"
        const val ALIPAY_PACKAGE = "com.eg.android.AlipayGphone"
        const val MAX_NODES = 400
        const val MAX_TEXTS = 200
        const val KEY_SIGNATURE = "last_signature"
        const val KEY_TIME = "last_time"
        const val DEDUPE_WINDOW_MS = 12 * 60 * 60 * 1000L
        const val OCR_SETTLE_MS = 500L
        const val MIN_WECHAT_OCR_INTERVAL_MS = 1_200L
        const val WECHAT_OCR_COOLDOWN_MS = 800L
        const val WECHAT_PAGE_LOAD_WINDOW_MS = 4_500L
        const val SCREENSHOT_TIMEOUT_MS = 2_000L
        const val OCR_TIMEOUT_MS = 5_000L
    }
}

package com.aiaccounting.accessibility

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.aiaccounting.AccountingApp
import com.aiaccounting.data.AutoSource
import com.aiaccounting.data.AutoSourceSettings
import com.aiaccounting.data.HealthChecks
import com.aiaccounting.domain.AlipayBillCaptureGate
import com.aiaccounting.domain.AlipayBillScreenParser
import com.aiaccounting.domain.OrderScreenParser
import com.aiaccounting.domain.SmartCategory
import com.aiaccounting.domain.WeChatPayScreenParser
import com.aiaccounting.domain.WeChatCaptureGate
import com.aiaccounting.domain.TxSource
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

    private val walletWindow = WalletOcrWindow()
    private val ocrRequests = Channel<WalletOcrWindow.Request>(Channel.CONFLATED)

    override fun onCreate() {
        super.onCreate()
        startWalletOcrWorker()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        HealthChecks.readerConnected.value = true
    }

    override fun onUnbind(intent: Intent?): Boolean {
        HealthChecks.readerConnected.value = false
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        HealthChecks.readerConnected.value = false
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
        val root = activeRoot()
        val wallet = packageName == WECHAT_PACKAGE || packageName == ALIPAY_PACKAGE
        // 刚换页时 root 可能还没准备好。只允许排队，截图前后都必须重新核对前台包名和窗口。
        if (root == null && !wallet || root != null && root.packageName?.toString() != packageName) return
        val texts = collectTexts(root)
        if (wallet) {
            val parsed = parseWallet(packageName, texts, viaOcr = false)
            val hints = if (packageName == ALIPAY_PACKAGE) texts + event.text.map { it.toString() } else texts
            val request = walletWindow.update(
                packageName, root?.windowId ?: event.windowId,
                type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
                hints, parsed, SystemClock.elapsedRealtime(),
            )
            if (request != null) ocrRequests.trySend(request)
            // 不让解析失败的旧账单落到通用订单规则，否则会用当前时间和微信账户记账。
            return
        }
        if (texts.isEmpty()) return
        val foregroundPackage = packageName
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
        val signature = parsed.orderNo?.let { "$foregroundPackage|${parsed.kind}|no:$it" }
            ?: "$foregroundPackage|${parsed.kind}|${parsed.amountCents}|${parsed.merchant.orEmpty()}"
        val now = System.currentTimeMillis()
        val prefs = getSharedPreferences("order_screen", MODE_PRIVATE)
        val lastSignature = prefs.getString(KEY_SIGNATURE, null)
        val lastAt = prefs.getLong(KEY_TIME, 0L)
        val debounce = if (parsed.orderNo != null) DEDUPE_WINDOW_MS else REFRESH_WINDOW_MS
        if (signature == lastSignature && now - lastAt < debounce) return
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
                val categoryId = repository.resolveCategoryId(
                    parsed.merchant, parsed.type, SmartCategory.product(texts),
                    if (foregroundPackage == "com.sankuai.meituan.takeoutnew") "美团外卖" else null,
                )
                if (accountId != null && categoryId != null) {
                    repository.addCapturedTransaction(
                        type = parsed.type,
                        amountCents = parsed.amountCents,
                        categoryId = categoryId,
                        accountId = accountId,
                        occurredAt = now,
                        merchant = parsed.merchant,
                        note = "读屏：" + parsed.evidence,
                        orderNo = parsed.orderNo?.let { "$foregroundPackage/$it" },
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

    private fun parseWallet(packageName: String, texts: List<String>, viaOcr: Boolean): Boolean {
        if (texts.isEmpty()) return false
        when (packageName) {
            WECHAT_PACKAGE -> {
                val parsed = if (viaOcr) WeChatPayScreenParser.parseOcr(texts)
                    else WeChatPayScreenParser.parse(texts)
                saveWeChatParsed(packageName, texts, parsed ?: return false, viaOcr)
            }
            ALIPAY_PACKAGE -> {
                val bill = if (viaOcr) AlipayBillScreenParser.parseOcr(texts)
                    else AlipayBillScreenParser.parse(texts)
                saveAlipayBill(bill ?: return false, texts, viaOcr)
            }
            else -> return false
        }
        return true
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
        if (!WeChatCaptureGate.isRecent(paidAt, now, parsed.tradeNo)) return
        val occurredAt = paidAt ?: now

        // 有交易单号就按单号判重（成功页 → 详情页是同一笔）；没有就退回类型+金额+商户。
        val signature = parsed.tradeNo?.let { "wechat|no|$it" }
            ?: "wechat|${parsed.type}|${parsed.amountCents}|${parsed.merchant.orEmpty()}"
        val prefs = getSharedPreferences("order_screen", MODE_PRIVATE)
        val lastSignature = prefs.getString(KEY_SIGNATURE, null)
        val lastAt = prefs.getLong(KEY_TIME, 0L)
        val debounce = if (parsed.tradeNo != null) DEDUPE_WINDOW_MS else REFRESH_WINDOW_MS
        if (signature == lastSignature && now - lastAt < debounce) return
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
                val categoryId = repository.resolveCategoryId(parsed.merchant, parsed.type, SmartCategory.product(texts))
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

    private fun saveAlipayBill(bill: AlipayBillScreenParser.Result, texts: List<String>, viaOcr: Boolean) {
        val now = System.currentTimeMillis()
        val occurredAt = bill.occurredAtMillis ?: now
        if (!AlipayBillCaptureGate.isRecent(occurredAt, now)) return

        // 同一张账单反复触发 content-changed 时只记一次；换了支付时间就是另一笔
        val signature = "alipay-bill|${bill.occurredAtMillis}|${bill.amountCents}|${bill.merchant.orEmpty()}"
        val prefs = getSharedPreferences("order_screen", MODE_PRIVATE)
        val lastSignature = prefs.getString(KEY_SIGNATURE, null)
        val lastAt = prefs.getLong(KEY_TIME, 0L)
        val debounce = if (bill.occurredAtMillis != null) DEDUPE_WINDOW_MS else REFRESH_WINDOW_MS
        if (signature == lastSignature && now - lastAt < debounce) return
        prefs.edit().putString(KEY_SIGNATURE, signature).putLong(KEY_TIME, now).apply()

        val repository = (application as AccountingApp).repository
        scope.launch {
            runCatching {
                repository.ensureSeeded()
                val categoryNote = bill.categoryHint?.let { "（支付宝分类：$it）" }.orEmpty()
                repository.recordRawCapture(
                    packageName = ALIPAY_PACKAGE,
                    title = if (viaOcr) "截图 OCR：" + bill.evidence else bill.evidence,
                    text = texts.joinToString(" ").take(400),
                    parsed = true,
                    reason = null,
                )
                val accountId = repository.accountIdByName("支付宝")
                    ?: repository.accounts().firstOrNull()?.id
                val categoryId = repository.resolveCategoryId(bill.merchant, bill.type, SmartCategory.product(texts), bill.categoryHint)
                if (accountId != null && categoryId != null) {
                    repository.addCapturedTransaction(
                        type = bill.type,
                        amountCents = bill.amountCents,
                        categoryId = categoryId,
                        accountId = accountId,
                        occurredAt = occurredAt,
                        merchant = bill.merchant,
                        note = (if (viaOcr) "截图 OCR：" else "读屏：") + bill.evidence + categoryNote,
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

    private fun startWalletOcrWorker() {
        scope.launch {
            var lastOcrAt = 0L
            for (pending in ocrRequests) {
                delay(OCR_SETTLE_MS)
                val wait = MIN_OCR_INTERVAL_MS - (SystemClock.elapsedRealtime() - lastOcrAt)
                if (wait > 0) delay(wait)
                // 同一页面抖动时合并请求，识别期间切换到的新页面仍保留在通道里。
                val request = ocrRequests.tryReceive().getOrNull() ?: pending
                runCatching {
                    if (!canRunOcr(request)) return@runCatching
                    lastOcrAt = SystemClock.elapsedRealtime()
                    runScreenshotOcr(request)
                }.onFailure { Log.w(TAG, "截图 OCR 失败：${it.javaClass.simpleName}") }
                delay(OCR_COOLDOWN_MS)
            }
        }
    }

    private fun canRunOcr(request: WalletOcrWindow.Request): Boolean {
        if (!AutoSourceSettings(this).isEnabled(AutoSource.ACCESSIBILITY)) return false
        val root = activeRoot() ?: return false
        return walletWindow.canCapture(
            request, SystemClock.elapsedRealtime(), root.packageName?.toString(), root.windowId,
            interactive = getSystemService(PowerManager::class.java)?.isInteractive == true,
            locked = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != false,
        )
    }

    private fun activeRoot(): AccessibilityNodeInfo? = runCatching {
        rootInActiveWindow?.takeUnless { it.packageName.isNullOrBlank() }
            ?: windows.firstOrNull { it.isActive }?.root
    }.getOrNull()

    private suspend fun runScreenshotOcr(request: WalletOcrWindow.Request) {
        val bitmap = withTimeoutOrNull(SCREENSHOT_TIMEOUT_MS) {
            AccessibilityScreenshot.capture(this@OrderAccessibilityService)
        } ?: return
        val texts = try {
            if (!canRunOcr(request)) return
            withTimeoutOrNull(OCR_TIMEOUT_MS) { screenTextRecognizer.recognize(bitmap) }
        } finally {
            bitmap.recycle()
        }
        if (texts.isNullOrEmpty()) return

        if (!AutoSourceSettings(this).isEnabled(AutoSource.ACCESSIBILITY)) return
        if (parseWallet(request.pkg, texts, viaOcr = true)) return
        // 仅对有强账单特征的页面保留有限文字，聊天、普通页面与截图都不留存。
        val all = texts.joinToString("").filterNot { it.isWhitespace() }
        if (all.contains("交易单号") || all.contains("转账单号") ||
            (all.contains("当前状态") && all.contains("支付方式")) ||
            (all.contains("账单分类") && all.contains("付款方式"))
        ) {
            val label = if (request.pkg == WECHAT_PACKAGE) "微信" else "支付宝"
            (application as AccountingApp).repository.recordRawCapture(
                packageName = request.pkg,
                title = label + "截图（未解析）",
                text = texts.joinToString(" ").take(400),
                parsed = false,
                reason = "截图 OCR 文案没匹配到支付页规则",
            )
        }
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
        const val REFRESH_WINDOW_MS = 60_000L
        const val OCR_SETTLE_MS = 500L
        const val MIN_OCR_INTERVAL_MS = 1_200L
        const val OCR_COOLDOWN_MS = 800L
        const val SCREENSHOT_TIMEOUT_MS = 2_000L
        const val OCR_TIMEOUT_MS = 5_000L
    }
}

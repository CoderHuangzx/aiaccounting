package com.aiaccounting.ui

import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aiaccounting.AccountingApp
import com.aiaccounting.data.AccountingRepository
import com.aiaccounting.data.AutoSource
import com.aiaccounting.data.AutoSourceSettings
import com.aiaccounting.data.HealthChecks
import com.aiaccounting.data.HealthSnapshot
import com.aiaccounting.data.webdav.WebDavClient
import com.aiaccounting.data.webdav.WebDavConfig
import com.aiaccounting.data.webdav.WebDavSettingsStore
import com.aiaccounting.domain.AlipayBillParser
import com.aiaccounting.domain.BackupCsv
import com.aiaccounting.ui.backup.RestoreDialog
import com.aiaccounting.domain.WeChatBillParser
import com.aiaccounting.domain.XlsxReader
import com.aiaccounting.notify.PendingNotifier
import com.aiaccounting.notify.CaptureHealthJob
import com.aiaccounting.notify.PaymentNotificationService
import com.aiaccounting.overlay.OverlayAnchorService
import com.aiaccounting.ui.backup.WebDavSheet
import com.aiaccounting.ui.settings.CaptureLogSheet
import com.aiaccounting.data.CrashStore
import com.aiaccounting.ui.settings.CategoryPageState
import com.aiaccounting.ui.settings.CrashLogState
import com.aiaccounting.ui.settings.CategoryViewModel
import com.aiaccounting.ui.settings.SettingsScreen
import com.aiaccounting.ui.components.HomeBottomBar
import com.aiaccounting.ui.entry.EntrySheet
import com.aiaccounting.ui.entry.EntryViewModel
import com.aiaccounting.ui.home.HomeScreen
import com.aiaccounting.ui.home.HomeViewModel
import com.aiaccounting.ui.inbox.InboxSheet
import com.aiaccounting.ui.report.ReportScreen
import com.aiaccounting.ui.report.ReportViewModel
import com.aiaccounting.ui.theme.AlertRed
import com.aiaccounting.ui.theme.PageBg
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

@Composable
fun AppRoot(
    openEntryOnLaunch: Boolean = false,
    onEntryRequestConsumed: () -> Unit = {},
    openInboxOnLaunch: Boolean = false,
    onInboxRequestConsumed: () -> Unit = {},
    openHealthOnLaunch: Boolean = false,
    onHealthRequestConsumed: () -> Unit = {},
) {
    val context = LocalContext.current
    val repository = (context.applicationContext as AccountingApp).repository

    val homeViewModel: HomeViewModel = viewModel(factory = HomeViewModel.factory(repository))
    val reportViewModel: ReportViewModel = viewModel(factory = ReportViewModel.factory(repository))
    val entryViewModel: EntryViewModel = viewModel(factory = EntryViewModel.factory(repository))
    val categoryViewModel: CategoryViewModel = viewModel(factory = CategoryViewModel.factory(repository))

    val homeState by homeViewModel.uiState.collectAsStateWithLifecycle()
    val pendingTxs by homeViewModel.pending.collectAsStateWithLifecycle()
    val reportState by reportViewModel.uiState.collectAsStateWithLifecycle()
    val entryState by entryViewModel.state.collectAsStateWithLifecycle()

    var tab by rememberSaveable { mutableIntStateOf(0) }
    var showEntry by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showInbox by remember { mutableStateOf(false) }
    var showCaptureLog by remember { mutableStateOf(false) }
    var captures by remember { mutableStateOf<List<com.aiaccounting.data.local.RawCaptureEntity>>(emptyList()) }
    var backupMessage by remember { mutableStateOf<String?>(null) }
    var restorePreview by remember { mutableStateOf<AccountingRepository.RestorePreview?>(null) }
    var undoPreview by remember { mutableStateOf<AccountingRepository.UndoPreview?>(null) }
    val rollbackCount by remember(repository) { repository.observeRollbackCount() }
        .collectAsStateWithLifecycle(initialValue = null)
    var billPreview by remember { mutableStateOf<AccountingRepository.BillImportPreview?>(null) }
    var billSourceName by remember { mutableStateOf("支付宝") }
    val scope = rememberCoroutineScope()

    val versionName = remember {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "0.2.0"
    }

    val openNotificationSettings: () -> Unit = {
        val opened = runCatching {
            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }.isSuccess
        if (!opened) {
            Toast.makeText(context, "打不开系统设置，请手动去「通知使用权」里开启", Toast.LENGTH_LONG).show()
        }
    }

    val settingsStore = remember { WebDavSettingsStore(context) }
    var webDavConfig by remember { mutableStateOf(settingsStore.load()) }
    var showWebDav by remember { mutableStateOf(false) }
    var webDavBusy by remember { mutableStateOf(false) }

    val openAccessibilitySettings: () -> Unit = {
        runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
    }
    val listenerConnected by HealthChecks.listenerConnected.collectAsStateWithLifecycle()
    val readerConnected by HealthChecks.readerConnected.collectAsStateWithLifecycle()
    var notificationAccessGranted by remember {
        mutableStateOf(HealthChecks.notificationListenerEnabled(context))
    }
    var accessibilityGranted by remember {
        mutableStateOf(HealthChecks.accessibilityEnabled(context))
    }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                PaymentNotificationService.reconnectIfNeeded(context)
                notificationAccessGranted = HealthChecks.notificationListenerEnabled(context)
                accessibilityGranted = HealthChecks.accessibilityEnabled(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 崩溃记录
    var crashLog by remember { mutableStateOf(CrashLogState()) }
    val expenseCategories by categoryViewModel.expenseCategories.collectAsStateWithLifecycle()
    val incomeCategories by categoryViewModel.incomeCategories.collectAsStateWithLifecycle()
    val merchantRules by categoryViewModel.merchantRules.collectAsStateWithLifecycle()
    LaunchedEffect(showSettings) {
        if (showSettings) crashLog = crashLog.copy(entries = CrashStore.list(context))
    }
    LaunchedEffect(Unit) {
        if (CrashStore.consumeUnseenFlag(context)) {
            Toast.makeText(context, "上次异常退出，可在 设置 → 崩溃记录 查看", Toast.LENGTH_LONG).show()
        }
    }

    // 自动记账的来源开关（每个渠道单独控制）
    val sourceStore = remember { AutoSourceSettings(context) }
    var sourceStates by remember { mutableStateOf(sourceStore.snapshot()) }
    LaunchedEffect(sourceStates) {
        withContext(Dispatchers.IO) {
            CaptureHealthJob.schedule(context)
            runCatching { CaptureHealthJob.refreshReminder(context) }
        }
    }
    LaunchedEffect(openHealthOnLaunch) {
        if (openHealthOnLaunch) showSettings = true
    }

    // 运行状态自检：进入设置时重新算一次（权限可能在后台被系统改掉）
    var health by remember {
        mutableStateOf(
            HealthSnapshot(
                notificationListenerEnabled = false,
                accessibilityEnabled = false,
                overlayGranted = false,
                batteryUnrestricted = false,
                notificationsAllowed = false,
                lastCaptureAt = null,
                lastBackupAt = null,
            ),
        )
    }
    val refreshHealth: () -> Unit = {
        PaymentNotificationService.reconnectIfNeeded(context)
        scope.launch {
            val lastCapture = runCatching {
                repository.latestRawCaptures(1).firstOrNull()?.capturedAt
            }.getOrNull()
            health = HealthChecks.snapshot(context, lastCapture, settingsStore.lastBackupAt())
        }
    }
    LaunchedEffect(showSettings, listenerConnected, readerConnected, notificationAccessGranted, accessibilityGranted) {
        if (showSettings) refreshHealth()
    }

    // 保持「正在其他应用的上层显示内容」这个状态：只挂一个 1×1 隐形窗口，不画任何东西。
    // 没授予悬浮窗权限时静默跳过，不影响其他功能。
    LaunchedEffect(Unit) {
        if (Settings.canDrawOverlays(context)) {
            runCatching {
                context.startForegroundService(Intent(context, OverlayAnchorService::class.java))
            }
        }
    }

    // 悬浮球点进来 → 直接弹记账面板
    LaunchedEffect(openEntryOnLaunch) {
        if (openEntryOnLaunch) {
            entryViewModel.reset()
            showEntry = true
            onEntryRequestConsumed()
        }
    }

    // 点「待确认」通知进来 → 直接弹收件箱
    LaunchedEffect(openInboxOnLaunch) {
        if (openInboxOnLaunch) {
            showInbox = true
            onInboxRequestConsumed()
        }
    }

    // 收件箱清空后撤掉通知；有新记录时补上（App 在前台时也保持一致）
    LaunchedEffect(pendingTxs.size) {
        if (pendingTxs.isEmpty()) {
            PendingNotifier.clear(context)
        } else {
            val latest = pendingTxs.first()
            PendingNotifier.show(
                context = context,
                count = pendingTxs.size,
                summary = PendingNotifier.summarize(latest.amountCents, latest.merchant, latest.note),
            )
        }
    }

    /** 把当前数据推到云端。automatic = true 时不覆盖界面上的提示，避免打扰。 */
    val uploadToCloud: (Boolean) -> Unit = { automatic ->
        val config = webDavConfig
        if (!config.isConfigured) {
            if (!automatic) backupMessage = "先填好 WebDAV 地址、账号和应用密码"
        } else {
            scope.launch {
                if (!automatic) webDavBusy = true
                runCatching {
                    withContext(Dispatchers.IO) {
                        val rows = repository.backupRows()
                        if (rows.isEmpty()) {
                            if (automatic) return@withContext -1
                            error("本机账本为空，已保留云端备份")
                        }
                        val client = WebDavClient(config)
                        client.upload(BackupCsv.encode(rows))
                        // 规则和捕捉日志是小文件，跟着账本一起传
                        runCatching { client.uploadRules(repository.exportRulesCsv()) }
                        if (config.backupCaptures) {
                            runCatching {
                                client.uploadCaptures(
                                    repository.exportCapturesCsv(WebDavConfig.CAPTURES_LIMIT),
                                )
                            }
                        }
                        rows.size
                    }
                }.onSuccess { count ->
                    if (count < 0) return@onSuccess   // 本地为空，已跳过
                    settingsStore.setLastBackupAt(System.currentTimeMillis())
                    if (!automatic) backupMessage = "已上传 $count 条记录到云端"
                }.onFailure { error ->
                    if (!automatic) backupMessage = error.message ?: "上传失败"
                }
                if (!automatic) webDavBusy = false
            }
        }
    }

    val downloadFromCloud: () -> Unit = {
        val config = webDavConfig
        if (!config.isConfigured) {
            backupMessage = "先填好 WebDAV 地址、账号和应用密码"
        } else {
            scope.launch {
                webDavBusy = true
                runCatching {
                    withContext(Dispatchers.IO) {
                        val client = WebDavClient(config)
                        val text = client.download() ?: error("云端还没有备份文件")
                        val rules = runCatching { client.downloadRules() }.getOrNull()
                        repository.previewRestore(text, rules)
                    }
                }.onSuccess { restorePreview = it }
                    .onFailure { error -> backupMessage = error.message ?: "恢复失败" }
                webDavBusy = false
            }
        }
    }

    val autoBackupIfNeeded: () -> Unit = {
        if (webDavConfig.autoBackup && webDavConfig.isConfigured) {
            uploadToCloud(true)
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv"),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    val csv = repository.exportBackupCsv()
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(csv.toByteArray(Charsets.UTF_8))
                        } ?: error("无法写入目标文件")
                    }
                    val count = csv.lineSequence().count { it.isNotBlank() } - 1
                    "已导出 $count 条记录"
                }.onSuccess { backupMessage = it }
                    .onFailure { backupMessage = "导出失败：${it.message}" }
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                            ?: error("无法读取文件")
                        repository.previewRestore(text)
                    }
                }.onSuccess { restorePreview = it }
                    .onFailure { backupMessage = "导入失败：${it.message}" }
            }
        }
    }

    /** 导出诊断数据（捕捉日志），排查解析问题时发给开发者。 */
    val diagnosticsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv"),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    val csv = withContext(Dispatchers.IO) { repository.exportCapturesCsv() }
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(csv.toByteArray(Charsets.UTF_8))
                        } ?: error("无法写入目标文件")
                    }
                    val rows = csv.lineSequence().count { it.isNotBlank() } - 1
                    "已导出 $rows 条捕捉日志"
                }.onSuccess { backupMessage = it }
                    .onFailure { backupMessage = "导出失败：${it.message}" }
            }
        }
    }

    /** 支付宝账单：选文件 → 解析 → 先给预览（能导几笔、重复几笔）→ 再落库。 */
    val billLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    val bytes = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.readBytes()
                            ?: error("无法读取文件")
                    }
                    val text = AlipayBillParser.decode(bytes)
                    val rows = AlipayBillParser.parse(text)
                    require(rows.isNotEmpty()) { "文件里没有解析出任何交易" }
                    repository.previewBillImport(rows)
                }.onSuccess {
                    billSourceName = "支付宝"
                    billPreview = it
                }
                    .onFailure { backupMessage = "解析失败：${it.message}" }
            }
        }
    }

    /** 微信账单：xlsx → 自己解 zip + XML → 同一套预览/落库流程。 */
    val weChatLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    val bytes = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.readBytes()
                            ?: error("无法读取文件")
                    }
                    val rows = WeChatBillParser.parse(XlsxReader.readFirstSheet(bytes))
                    require(rows.isNotEmpty()) { "文件里没有解析出任何交易" }
                    repository.previewBillImport(rows, accountName = "微信")
                }.onSuccess {
                    billSourceName = "微信"
                    billPreview = it
                }
                    .onFailure { backupMessage = "解析失败：${it.message}" }
            }
        }
    }

    LaunchedEffect(entryState.saved) {
        if (entryState.saved) {
            val wasEditing = entryState.isEditing
            showEntry = false
            entryViewModel.reset()
            Toast.makeText(context, if (wasEditing) "已保存" else "已记一笔", Toast.LENGTH_SHORT).show()
            autoBackupIfNeeded()
        }
    }

    LaunchedEffect(entryState.deleted) {
        if (entryState.deleted) {
            showEntry = false
            entryViewModel.reset()
            Toast.makeText(context, "已删除", Toast.LENGTH_SHORT).show()
            autoBackupIfNeeded()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
    Scaffold(
        containerColor = PageBg,
        bottomBar = {
            HomeBottomBar(
                selectedTab = tab,
                onSelect = { tab = it },
                onAdd = {
                    entryViewModel.reset()
                    showEntry = true
                },
            )
        },
    ) { innerPadding ->
        when (tab) {
            0 -> HomeScreen(
                state = homeState,
                modifier = Modifier.padding(innerPadding),
                onTxClick = { tx ->
                    entryViewModel.startEdit(tx)
                    showEntry = true
                },
                onSettingsClick = {
                    backupMessage = null
                    showSettings = true
                },
                onQueryChange = homeViewModel::onQueryChange,
                pendingCount = pendingTxs.size,
                onPendingClick = { showInbox = true },
                notificationPermissionMissing = sourceStates.any { it.key != AutoSource.ACCESSIBILITY && it.value } &&
                    (!notificationAccessGranted || !listenerConnected),
                notificationDisconnected = notificationAccessGranted && !listenerConnected,
                onOpenNotificationPermission = openNotificationSettings,
                accessibilityMissing = sourceStates[AutoSource.ACCESSIBILITY] == true &&
                    (!accessibilityGranted || !readerConnected),
                accessibilityDisconnected = accessibilityGranted && !readerConnected,
                onOpenAccessibility = openAccessibilitySettings,
            )

            else -> ReportScreen(
                state = reportState,
                modifier = Modifier.padding(innerPadding),
                onSelectUnit = reportViewModel::selectUnit,
                onShift = reportViewModel::shift,
            )
        }
    }

    if (showEntry) {
        EntrySheet(
            state = entryState,
            onKey = entryViewModel::onKey,
            onType = entryViewModel::onType,
            onCategory = entryViewModel::onCategory,
            onAccount = entryViewModel::onAccount,
            onNote = entryViewModel::onNote,
            onDateChange = entryViewModel::onDateTimeChange,
            onDelete = { confirmDelete = true },
            onSave = entryViewModel::save,
            onDismiss = {
                showEntry = false
                entryViewModel.reset()
            },
        )
    }

    if (showSettings) {
        SettingsScreen(
            recordCount = homeState.sections.sumOf { it.items.size },
            pendingCount = pendingTxs.size,
            webDavConfigured = webDavConfig.isConfigured,
            versionName = versionName,
            openHealth = openHealthOnLaunch,
            onHealthOpened = onHealthRequestConsumed,
            message = backupMessage,
            onBack = { showSettings = false },
            onExport = {
                backupMessage = null
                exportLauncher.launch("AI记账备份-${LocalDate.now()}.csv")
            },
            onImportBackup = {
                backupMessage = null
                importLauncher.launch(arrayOf("text/*", "application/octet-stream"))
            },
            onImportAlipay = {
                backupMessage = null
                billLauncher.launch(arrayOf("text/*", "text/csv", "application/octet-stream"))
            },
            onImportWeChat = {
                backupMessage = null
                weChatLauncher.launch(
                    arrayOf(
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                        "application/octet-stream",
                        "*/*",
                    ),
                )
            },
            // 在设置页之上弹出，关掉后回到「自动记账」页，而不是退回主界面
            onOpenWebDav = {
                backupMessage = null
                showWebDav = true
            },
            onUploadCloud = { uploadToCloud(false) },
            onDownloadCloud = downloadFromCloud,
            rollbackCount = rollbackCount,
            onUndoRestore = {
                scope.launch {
                    runCatching { repository.previewUndo() }
                        .onSuccess { undoPreview = it }
                        .onFailure { backupMessage = it.message ?: "无法读取本机副本" }
                }
            },
            onExportDiagnostics = {
                backupMessage = null
                diagnosticsLauncher.launch("AI记账诊断-${LocalDate.now()}.csv")
            },
            onInbox = { showInbox = true },
            onNotificationPermission = openNotificationSettings,
            onCaptureLog = { showCaptureLog = true },
            onOpenAccessibility = openAccessibilitySettings,
            health = health,
            onOpenOverlayPermission = {
                runCatching {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            android.net.Uri.parse("package:${context.packageName}"),
                        ),
                    )
                }
            },
            onRequestNotificationPermission = {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        },
                    )
                }
            },
            onRequestBatteryWhitelist = {
                runCatching {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            android.net.Uri.parse("package:${context.packageName}"),
                        ),
                    )
                }
            },
            onRefreshHealth = refreshHealth,
            sourceStates = sourceStates,
            onToggleSource = { source, enabled ->
                sourceStore.setEnabled(source, enabled)
                sourceStates = sourceStore.snapshot()
            },
            categoryState = CategoryPageState(
                expense = expenseCategories,
                income = incomeCategories,
                rules = merchantRules.map { rule ->
                    rule.pattern to ((expenseCategories + incomeCategories)
                        .firstOrNull { it.id == rule.categoryId }?.name ?: "其他")
                },
                message = categoryViewModel.message,
            ),
            onAddCategory = { name, emoji, kind, parentId ->
                categoryViewModel.addCategory(name, emoji, kind, parentId)
            },
            onUpdateCategory = { id, name, emoji -> categoryViewModel.updateCategory(id, name, emoji) },
            onDeleteCategory = categoryViewModel::deleteCategory,
            onDeleteMerchantRule = categoryViewModel::deleteMerchantRule,
            onToggleAllSources = { enabled ->
                sourceStore.setAll(enabled)
                sourceStates = sourceStore.snapshot()
            },
            crashLog = crashLog,
            onOpenCrash = { entry -> crashLog = crashLog.copy(detail = CrashStore.read(entry.file)) },
            onCloseCrashDetail = { crashLog = crashLog.copy(detail = null) },
            onCopyCrash = { text ->
                val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("崩溃日志", text))
                Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
            },
            onClearCrashes = {
                CrashStore.clear(context)
                crashLog = CrashLogState()
            },
            modifier = Modifier.fillMaxSize(),
        )
    }
    }

    if (showWebDav) {
        WebDavSheet(
            initial = webDavConfig,
            busy = webDavBusy,
            message = backupMessage,
            onSave = { config ->
                settingsStore.save(config)
                webDavConfig = config
            },
            onUpload = { uploadToCloud(false) },
            onDownload = downloadFromCloud,
            onTest = {
                scope.launch {
                    webDavBusy = true
                    val result = withContext(Dispatchers.IO) {
                        runCatching { WebDavClient(webDavConfig).probe() }
                    }
                    webDavBusy = false
                    backupMessage = result.getOrNull()?.message
                        ?: "测试失败：${result.exceptionOrNull()?.message}"
                }
            },
            onDismiss = { showWebDav = false },
        )
    }

    if (showInbox) {
        InboxSheet(
            pending = pendingTxs,
            categories = expenseCategories + incomeCategories,
            onConfirm = homeViewModel::confirmPending,
            onIgnore = homeViewModel::ignorePending,
            onOpenPermission = openNotificationSettings,
            onDismiss = { showInbox = false },
        )
    }

    restorePreview?.let { preview ->
        RestoreDialog(
            title = "恢复前核对",
            message = buildString {
                appendLine("将用 ${preview.total} 笔流水覆盖当前 ${preview.currentCount} 笔。")
                appendLine("已确认 ${preview.total - preview.pending} 笔，待确认 ${preview.pending} 笔。")
                if (preview.legacyNotifications > 0) {
                    appendLine("旧备份缺少确认状态，${preview.legacyNotifications} 笔通知记录会放入待确认。")
                }
                if (preview.fallbackCategories > 0) {
                    appendLine("${preview.fallbackCategories} 笔找不到原分类，会改用一级分类或「其他」。")
                }
                appendLine(preview.ruleCount?.let { "将替换为云端的 $it 条商户规则。" } ?: "保留本机商户规则。")
                append("仅保留本次恢复前的副本，可在「导入数据」撤销。")
            },
            confirmText = "确认恢复",
            onDismiss = { restorePreview = null },
            onConfirm = {
                restorePreview = null
                scope.launch {
                    runCatching { repository.applyRestore(preview) }
                        .onSuccess { backupMessage = "已恢复 $it 笔，含 ${preview.pending} 笔待确认" }
                        .onFailure { backupMessage = it.message ?: "恢复失败" }
                }
            },
        )
    }

    undoPreview?.let { preview ->
        RestoreDialog(
            title = "撤销上次恢复？",
            message = "将用副本中的 ${preview.count} 笔流水和商户规则覆盖当前 ${preview.currentCount} 笔。" +
                "恢复后新增或编辑的记录会丢失，建议先导出当前账本。撤销后副本会被删除。",
            confirmText = "确认撤销",
            onDismiss = { undoPreview = null },
            onConfirm = {
                undoPreview = null
                scope.launch {
                    runCatching { repository.undoRestore(preview) }
                        .onSuccess { backupMessage = "已撤销恢复，当前共 $it 笔" }
                        .onFailure { backupMessage = it.message ?: "撤销失败" }
                }
            },
        )
    }

    billPreview?.let { preview ->
        val source = billSourceName
        AlertDialog(
            onDismissRequest = { billPreview = null },
            title = { Text("导入${source}账单") },
            text = {
                Text(
                    "共解析 ${preview.total} 笔：\n" +
                        "可导入 ${preview.importable.size} 笔\n" +
                        "${preview.duplicates} 笔已存在，会自动跳过",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val rows = preview.importable
                        billPreview = null
                        scope.launch {
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    repository.applyBillImport(rows, accountName = source)
                                }
                            }.onSuccess { count ->
                                backupMessage = "已导入 $count 笔账单"
                                autoBackupIfNeeded()
                            }.onFailure { error ->
                                backupMessage = "导入失败：${error.message}"
                            }
                        }
                    },
                ) {
                    Text("确认导入")
                }
            },
            dismissButton = {
                TextButton(onClick = { billPreview = null }) { Text("取消") }
            },
        )
    }

    if (showCaptureLog) {
        LaunchedEffect(Unit) {
            captures = repository.latestRawCaptures(50)
        }
        CaptureLogSheet(captures = captures, onDismiss = { showCaptureLog = false })
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除这笔记录？") },
            text = { Text("删除后无法恢复。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        entryViewModel.delete()
                    },
                ) {
                    Text("删除", color = AlertRed)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text("取消")
                }
            },
        )
    }
}

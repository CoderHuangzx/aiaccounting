package com.aiaccounting

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import com.aiaccounting.notify.PendingNotifier
import com.aiaccounting.ui.AppRoot
import com.aiaccounting.ui.theme.AIAccountingTheme

class MainActivity : ComponentActivity() {

    /** 悬浮球点进来时置为 true，让首页一进来就弹记账面板。 */
    private val openEntryRequest = mutableStateOf(false)

    /** 点「待确认」通知进来时置为 true，直接弹收件箱。 */
    private val openInboxRequest = mutableStateOf(false)
    private val openHealthRequest = mutableStateOf(false)

    /** Android 13+ 发通知要运行时权限，第一次进来自动要一次。 */
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* 结果不影响启动 */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        openEntryRequest.value = intent?.getBooleanExtra(EXTRA_OPEN_ENTRY, false) == true
        openInboxRequest.value = intent?.getBooleanExtra(EXTRA_OPEN_INBOX, false) == true
        openHealthRequest.value = intent?.getBooleanExtra(EXTRA_OPEN_HEALTH, false) == true

        PendingNotifier.ensureChannel(this)
        askNotificationPermissionIfNeeded()

        setContent {
            AIAccountingTheme {
                AppRoot(
                    openEntryOnLaunch = openEntryRequest.value,
                    onEntryRequestConsumed = { openEntryRequest.value = false },
                    openInboxOnLaunch = openInboxRequest.value,
                    onInboxRequestConsumed = { openInboxRequest.value = false },
                    openHealthOnLaunch = openHealthRequest.value,
                    onHealthRequestConsumed = {
                        openHealthRequest.value = false
                        intent?.removeExtra(EXTRA_OPEN_HEALTH)
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_ENTRY, false)) {
            openEntryRequest.value = true
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_INBOX, false)) {
            openInboxRequest.value = true
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_HEALTH, false)) {
            openHealthRequest.value = true
        }
    }

    private fun askNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            runCatching { notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }
    }

    companion object {
        const val EXTRA_OPEN_ENTRY = "open_entry"
        const val EXTRA_OPEN_INBOX = "open_inbox"
        const val EXTRA_OPEN_HEALTH = "open_health"
    }
}

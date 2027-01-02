package com.aiaccounting.data

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import com.aiaccounting.notify.PaymentNotificationService
import com.aiaccounting.accessibility.OrderAccessibilityService
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * 运行状态自检。
 *
 * 自动记账依赖三样系统授权，任何一个掉了都不会报错——只会安静地不再记账。
 * 这个页面就是把「安静失败」变成看得见的红绿灯。
 */
data class HealthSnapshot(
    val notificationListenerEnabled: Boolean,
    val accessibilityEnabled: Boolean,
    val overlayGranted: Boolean,
    val batteryUnrestricted: Boolean,
    /** App 自己发通知的权限（Android 13+ 需要），关了就没有「待确认」提醒。 */
    val notificationsAllowed: Boolean = true,
    /** 最近一次捕捉到通知的时间，null 表示从未捕捉到。 */
    val lastCaptureAt: Long?,
    /** 最近一次云备份时间，null 表示还没备份过。 */
    val lastBackupAt: Long?,
    val listenerConnected: Boolean = notificationListenerEnabled,
    val readerConnected: Boolean = accessibilityEnabled,
) {
    /** 有问题的事项数量，0 表示全部就绪。 */
    val issueCount: Int
        get() = listOf(
            notificationListenerEnabled && listenerConnected,
            accessibilityEnabled && readerConnected,
            overlayGranted,
            batteryUnrestricted,
            notificationsAllowed,
        ).count { !it }
}

object HealthChecks {

    // 两个服务与界面在同一进程。进程重启后等待系统的连接回调，不能沿用上次状态。
    internal val listenerConnected = MutableStateFlow(false)
    internal val readerConnected = MutableStateFlow(false)
    private const val SECURE_ACCESSIBILITY = "enabled_accessibility_services"

    fun snapshot(context: Context, lastCaptureAt: Long?, lastBackupAt: Long?): HealthSnapshot =
        HealthSnapshot(
            notificationListenerEnabled = notificationListenerEnabled(context),
            accessibilityEnabled = accessibilityEnabled(context),
            overlayGranted = overlayGranted(context),
            batteryUnrestricted = batteryUnrestricted(context),
            notificationsAllowed = notificationsAllowed(context),
            lastCaptureAt = lastCaptureAt,
            lastBackupAt = lastBackupAt,
            listenerConnected = listenerConnected.value,
            readerConnected = readerConnected.value,
        )

    /** App 自己发通知的权限（Android 13+ 是运行时权限）。 */
    fun notificationsAllowed(context: Context): Boolean {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) return true
        return androidx.core.content.ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.POST_NOTIFICATIONS,
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    /** 「通知使用权」是否给了本 App。 */
    fun notificationListenerEnabled(context: Context): Boolean = runCatching {
        val component = ComponentName(context, PaymentNotificationService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            context.getSystemService(NotificationManager::class.java)
                ?.isNotificationListenerAccessGranted(component) == true
        } else {
            secureSetting(context, "enabled_notification_listeners")?.split(':')
                ?.any { ComponentName.unflattenFromString(it) == component } == true
        }
    }.getOrDefault(false)

    /** 无障碍服务是否启用（覆盖安装后系统会自动关掉它）。 */
    fun accessibilityEnabled(context: Context): Boolean {
        val component = ComponentName(context, OrderAccessibilityService::class.java)
        return secureSetting(context, SECURE_ACCESSIBILITY)?.split(':')
            ?.any { ComponentName.unflattenFromString(it) == component } == true
    }

    /** 「显示在其他应用上层」权限。 */
    fun overlayGranted(context: Context): Boolean = Settings.canDrawOverlays(context)

    /** 是否已加入电池优化白名单（否则后台容易被清理）。 */
    fun batteryUnrestricted(context: Context): Boolean {
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return power.isIgnoringBatteryOptimizations(context.packageName)
    }

    private fun secureSetting(context: Context, key: String): String? =
        runCatching { Settings.Secure.getString(context.contentResolver, key) }.getOrNull()
}

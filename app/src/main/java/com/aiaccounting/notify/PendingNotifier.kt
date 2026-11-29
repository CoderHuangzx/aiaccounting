package com.aiaccounting.notify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.aiaccounting.MainActivity
import com.aiaccounting.R

/**
 * 「有待确认记账」的系统通知。
 *
 * 自动记账抓到东西后不会直接进账本，而是先进待确认收件箱——如果没有任何提示，
 * 用户根本不知道有笔账等着确认，收件箱就成了黑洞。这里用一条常驻同一 id 的通知
 * 提醒，点开直达收件箱；收件箱清空后自动撤掉。
 */
object PendingNotifier {

    const val CHANNEL_ID = "pending_inbox"
    private const val NOTIFICATION_ID = 1001
    private const val REQUEST_CODE = 2001

    /** 建通知渠道（重复调用无副作用）。 */
    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "待确认记账",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "自动记账抓到新记录时提醒确认"
            enableVibration(true)
        }
        manager.createNotificationChannel(channel)
    }

    /** 通知权限被用户拒了就没法发，调用前先问一下。 */
    fun canNotify(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * 展示/更新待确认通知。
     *
     * @param count 待确认条数；<= 0 时直接撤掉通知
     * @param summary 最近一笔的摘要，例如「美团 · 23.88」
     */
    fun show(context: Context, count: Int, summary: String? = null) {
        if (count <= 0) {
            clear(context)
            return
        }
        if (!canNotify(context)) return
        ensureChannel(context)

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_pending)
            .setContentTitle("有 $count 笔待确认记账")
            .setContentText(summary ?: "点开看看是不是你刚花的钱")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(inboxIntent(context))
            .setStyle(NotificationCompat.BigTextStyle().bigText(summary ?: "点开看看是不是你刚花的钱"))
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        }
    }

    fun clear(context: Context) {
        runCatching { NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID) }
    }

    /** 点通知 → 打开 App 并直接弹收件箱。 */
    private fun inboxIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_OPEN_INBOX, true)
        }
        return PendingIntent.getActivity(
            context,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /** 摘要文案：金额与商户，纯函数方便测试。 */
    fun summarize(amountCents: Long, merchant: String?, note: String?): String {
        val yuan = amountCents / 100
        val fen = (amountCents % 100).toString().padStart(2, '0')
        val who = merchant?.takeIf { it.isNotBlank() }
            ?: note?.takeIf { it.isNotBlank() }
            ?: "一笔支出"
        return "$who · ¥$yuan.$fen"
    }

    @Suppress("unused")
    private fun unusedNotification(): Notification? = null
}

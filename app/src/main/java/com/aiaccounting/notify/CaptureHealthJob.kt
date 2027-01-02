package com.aiaccounting.notify

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.aiaccounting.MainActivity
import com.aiaccounting.R
import com.aiaccounting.data.AutoSource
import com.aiaccounting.data.AutoSourceSettings
import com.aiaccounting.data.CaptureHealthPolicy
import com.aiaccounting.data.HealthChecks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 交给系统合并唤醒，不常驻、不轮询支付界面。 */
class CaptureHealthJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        work = scope.launch {
            runCatching {
                val initial = policy(this@CaptureHealthJob)
                if (initial.shouldReconnect) PaymentNotificationService.reconnectIfNeeded(this@CaptureHealthJob)
                // 进程冷启动时系统服务的绑定回调可能晚于 JobService，留出重连时间再核验。
                if (initial.problem.isNotEmpty()) delay(10_000)
                refreshReminder(this@CaptureHealthJob, allowNew = true)
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                android.util.Log.w("CaptureHealth", "运行状态检查未能完成", it)
            }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return false
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    internal companion object {
        const val JOB_ID = 2601
        const val INTERVAL = 15 * 60_000L
        private const val CHANNEL = "capture_health"
        private const val NOTIFICATION_ID = 1003

        fun schedule(context: Context) {
            runCatching {
                val scheduler = requireNotNull(context.getSystemService(JobScheduler::class.java))
                val previous = scheduler.getPendingJob(JOB_ID)
                if (AutoSourceSettings(context).snapshot().values.none { it }) {
                    if (previous != null) scheduler.cancel(JOB_ID)
                    return
                }
                val service = ComponentName(context, CaptureHealthJob::class.java)
                if (previous?.service == service && previous.intervalMillis == INTERVAL && previous.isPersisted) return
                val job = JobInfo.Builder(JOB_ID, service)
                    .setPeriodic(INTERVAL)
                    .setPersisted(true)
                    .build()
                check(scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS)
            }.onFailure { android.util.Log.w("CaptureHealth", "系统未安排运行状态检查", it) }
        }

        private fun prefs(context: Context) = context.getSharedPreferences(CHANNEL, Context.MODE_PRIVATE)

        private fun policy(context: Context): CaptureHealthPolicy {
            val prefs = prefs(context)
            val sources = AutoSourceSettings(context).snapshot()
            val listener = HealthChecks.listenerConnected.value
            val reader = HealthChecks.readerConnected.value
            if (listener || reader) {
                prefs.edit().apply {
                    if (listener) putBoolean("listener_used", true)
                    if (reader) putBoolean("reader_used", true)
                }.apply()
            }
            return CaptureHealthPolicy(
                checkListener = sources.any { (source, enabled) -> source != AutoSource.ACCESSIBILITY && enabled },
                checkReader = sources[AutoSource.ACCESSIBILITY] == true,
                listenerGranted = HealthChecks.notificationListenerEnabled(context),
                readerGranted = HealthChecks.accessibilityEnabled(context),
                listenerConnected = listener,
                readerConnected = reader,
                listenerUsed = prefs.getBoolean("listener_used", false),
                readerUsed = prefs.getBoolean("reader_used", false),
            )
        }

        /** 连接恢复或关闭来源后撤掉旧提醒。仅周期任务经过二次核验后可主动发提醒。 */
        fun refreshReminder(context: Context, allowNew: Boolean = false) {
            val state = policy(context)
            val prefs = prefs(context)
            val previous = prefs.getString("problem", null)
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (state.problem.isEmpty() || state.problem != previous) {
                if (previous != null) manager.cancel(NOTIFICATION_ID)
            }
            val now = System.currentTimeMillis()
            if (!allowNew || !state.shouldNotify(previous, prefs.getLong("last_time", 0), now)) return
            if (!HealthChecks.notificationsAllowed(context) || !manager.areNotificationsEnabled()) return

            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(MainActivity.EXTRA_OPEN_HEALTH, true)
            }
            val action = PendingIntent.getActivity(context, NOTIFICATION_ID, intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "自动记账运行提醒", NotificationManager.IMPORTANCE_DEFAULT))
            if (manager.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return
            val reminder = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_pending)
                .setContentTitle("${state.problem}未连接")
                .setContentText("自动记账可能漏记，点此检查运行状态")
                .setContentIntent(action)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .build()
            manager.notify(NOTIFICATION_ID, reminder)
            prefs.edit().putString("problem", state.problem).putLong("last_time", now).apply()
        }
    }
}

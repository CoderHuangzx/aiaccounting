package com.aiaccounting.data

/** 仅检查用户正在使用的来源。新安装尚未授权时不发断线提醒。 */
internal data class CaptureHealthPolicy(
    val checkListener: Boolean,
    val checkReader: Boolean,
    val listenerGranted: Boolean,
    val readerGranted: Boolean,
    val listenerConnected: Boolean,
    val readerConnected: Boolean,
    val listenerUsed: Boolean,
    val readerUsed: Boolean,
) {
    val shouldReconnect = checkListener && listenerGranted && !listenerConnected

    val problem: String = listOfNotNull(
        "通知监听".takeIf {
            checkListener && (listenerGranted || listenerUsed) && !(listenerGranted && listenerConnected)
        },
        "读屏记账".takeIf {
            checkReader && (readerGranted || readerUsed) && !(readerGranted && readerConnected)
        },
    ).joinToString("、")

    fun shouldNotify(previous: String?, lastTime: Long, now: Long): Boolean =
        problem.isNotEmpty() && (problem != previous || now - lastTime !in 0 until 12 * 60 * 60_000L)
}

package com.aiaccounting.ocr

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Build
import android.view.Display
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * 用无障碍服务的 `takeScreenshot` 拿一张当前屏幕的位图。
 *
 * 为什么要它：微信 8.0.81 开始把无障碍节点整棵清空（文字、金额全读不到），
 * 但屏幕本身没开防截图 —— AccessibilityService 在 `canTakeScreenshot="true"` 时
 * 仍能截屏，再用端侧 OCR 把字「看」回来。不申请悬浮窗、不需要 MediaProjection 授权。
 */
object AccessibilityScreenshot {

    /** 截屏失败或系统限流时返回 null，让调用方安静跳过，不打断用户。 */
    suspend fun capture(service: AccessibilityService): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return suspendCancellableCoroutine { cont ->
            try {
                service.takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    service.mainExecutor,
                    object : AccessibilityService.TakeScreenshotCallback {
                        override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                            val bitmap = runCatching {
                                result.hardwareBuffer.use { buffer ->
                                    Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                                        ?.copy(Bitmap.Config.ARGB_8888, false)
                                }
                            }.getOrNull()
                            if (cont.isActive) cont.resume(bitmap)
                        }

                        override fun onFailure(errorCode: Int) {
                            if (cont.isActive) cont.resume(null)
                        }
                    },
                )
            } catch (t: Throwable) {
                if (cont.isActive) cont.resume(null)
            }
        }
    }
}

package com.aiaccounting.data

import org.junit.Assert.assertEquals
import org.junit.Test

class HealthSnapshotTest {
    @Test
    fun 授权后服务未连接仍然报告异常且每项只算一次() {
        val healthy = HealthSnapshot(
            notificationListenerEnabled = true, accessibilityEnabled = true,
            overlayGranted = true, batteryUnrestricted = true, lastCaptureAt = null, lastBackupAt = null,
        )
        assertEquals(0, healthy.issueCount)
        assertEquals(1, healthy.copy(readerConnected = false).issueCount)
        val disconnected = healthy.copy(listenerConnected = false, readerConnected = false)
        assertEquals(2, disconnected.issueCount)
        assertEquals(2, disconnected.copy(notificationListenerEnabled = false).issueCount)
    }
}

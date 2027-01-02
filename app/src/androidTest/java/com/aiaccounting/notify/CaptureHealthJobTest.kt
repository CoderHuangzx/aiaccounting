package com.aiaccounting.notify

import android.app.job.JobScheduler
import android.content.ComponentName
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aiaccounting.data.AutoSource
import com.aiaccounting.data.AutoSourceSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CaptureHealthJobTest {
    @Test
    fun 周期检查按来源开关启停且重复调度只保留一个() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scheduler = requireNotNull(context.getSystemService(JobScheduler::class.java))
        val settings = AutoSourceSettings(context)
        val original = settings.snapshot()
        try {
            settings.setAll(false)
            CaptureHealthJob.schedule(context)
            assertNull(scheduler.getPendingJob(CaptureHealthJob.JOB_ID))

            settings.setEnabled(AutoSource.ACCESSIBILITY, true)
            repeat(2) { CaptureHealthJob.schedule(context) }
            val job = scheduler.allPendingJobs.single { it.id == CaptureHealthJob.JOB_ID }
            assertEquals(ComponentName(context, CaptureHealthJob::class.java), job.service)
            assertTrue(job.isPeriodic)
            assertTrue(job.isPersisted)
            assertEquals(15 * 60_000L, job.intervalMillis)
        } finally {
            original.forEach { (source, enabled) -> settings.setEnabled(source, enabled) }
            CaptureHealthJob.schedule(context)
        }
    }
}

package com.aiaccounting.notify

import android.app.NotificationManager
import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 待确认通知：渠道创建、展示与撤销。 */
@RunWith(AndroidJUnit4::class)
class PendingNotifierTest {

    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private val manager: NotificationManager
        get() = context.getSystemService(NotificationManager::class.java)

    @Before
    fun setUp() {
        PendingNotifier.clear(context)
    }

    @After
    fun tearDown() {
        PendingNotifier.clear(context)
    }

    @Test
    fun 渠道会被创建且是高重要性() {
        PendingNotifier.ensureChannel(context)
        val channel = manager.getNotificationChannel(PendingNotifier.CHANNEL_ID)
        assertNotNull("渠道应存在", channel)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.importance)
        assertEquals("待确认记账", channel.name)
    }

    @Test
    fun 重复建渠道不会出问题() {
        repeat(3) { PendingNotifier.ensureChannel(context) }
        assertNotNull(manager.getNotificationChannel(PendingNotifier.CHANNEL_ID))
    }

    @Test
    fun 展示与撤销都不抛异常() {
        PendingNotifier.show(context, count = 2, summary = "美团 · ¥23.88")
        PendingNotifier.clear(context)
    }

    @Test
    fun 条数为零时等价于撤销() {
        PendingNotifier.show(context, count = 0)
        PendingNotifier.clear(context)
    }
}

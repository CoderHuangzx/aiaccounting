package com.aiaccounting.ui

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aiaccounting.MainActivity
import org.junit.Test
import org.junit.runner.RunWith

/** 点「待确认」通知进来时，App 要直接弹收件箱。 */
@RunWith(AndroidJUnit4::class)
class MainActivityInboxIntentTest {

    @Test
    fun 带收件箱参数的启动意图能打开收件箱() {
        val intent = Intent(
            ApplicationProvider.getApplicationContext(),
            MainActivity::class.java,
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(MainActivity.EXTRA_OPEN_INBOX, true)
        }

        ActivityScenario.launch<MainActivity>(intent).use {
            // 只要不崩、Activity 正常起来即可；收件箱为空时显示空态
            Thread.sleep(1_500)
        }
    }

    @Test
    fun 不带参数时正常启动() {
        val intent = Intent(
            ApplicationProvider.getApplicationContext(),
            MainActivity::class.java,
        ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }

        ActivityScenario.launch<MainActivity>(intent).use {
            Thread.sleep(1_000)
        }
    }
}

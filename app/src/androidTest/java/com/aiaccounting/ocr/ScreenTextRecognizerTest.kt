package com.aiaccounting.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 端侧 ML Kit 中文 OCR 的冒烟测试：合成一张支付详情页，确认识别链路在设备上可用。 */
@RunWith(AndroidJUnit4::class)
class ScreenTextRecognizerTest {

    @Test
    fun 端侧OCR能认出中文支付详情页文字() = runBlocking {
        val bitmap = Bitmap.createBitmap(1080, 780, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 64f
            typeface = Typeface.DEFAULT
        }
        listOf(
            "支付成功",
            "¥3.50",
            "使用零钱支付",
            "交易单号 10001073012026122300132220950073",
        ).forEachIndexed { index, line ->
            canvas.drawText(line, 60f, 120f + index * 150f, paint)
        }

        val recognizer = ScreenTextRecognizer()
        try {
            val lines = recognizer.recognize(bitmap)
            val all = lines.joinToString("").filterNot { it.isWhitespace() }
            assertTrue("OCR 应该认出「支付成功」，实际：$lines", all.contains("支付成功"))
            assertTrue("OCR 应该认出「使用零钱支付」，实际：$lines", all.contains("使用零钱支付"))
            assertTrue("OCR 应该认出「交易单号」，实际：$lines", all.contains("交易单号"))
        } finally {
            recognizer.close()
            bitmap.recycle()
        }
    }
}

package com.aiaccounting.ocr

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 端侧中文文字识别（ML Kit bundled 模型，完全离线，不联网、不上传图片）。
 *
 * 返回按下发顺序排列的整行文字，和过去无障碍收集到的 `texts` 同构，
 * 这样 [com.aiaccounting.domain.WeChatPayScreenParser] 的规则可以原样复用。
 */
class ScreenTextRecognizer : AutoCloseable {

    private var recognizer: TextRecognizer? = null

    private fun engine(): TextRecognizer =
        recognizer ?: TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
            .also { recognizer = it }

    suspend fun recognize(bitmap: Bitmap): List<String> {
        val image = InputImage.fromBitmap(bitmap, 0)
        val text = suspendCancellableCoroutine<Text> { cont ->
            engine().process(image)
                .addOnSuccessListener { result -> if (cont.isActive) cont.resume(result) }
                .addOnFailureListener { error -> if (cont.isActive) cont.resumeWithException(error) }
        }
        return text.textBlocks
            .flatMap { block -> block.lines }
            .map { it.text.trim() }
            .filter { it.isNotEmpty() }
    }

    override fun close() {
        recognizer?.close()
        recognizer = null
    }
}

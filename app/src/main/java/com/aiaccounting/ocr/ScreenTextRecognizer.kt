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
 * 返回按屏幕位置排列的整行文字，和无障碍收集到的 `texts` 同构，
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
        // ML Kit 按块返回，双栏账单常把交易单号和商户单号挤到一起。
        // 先按行中心高度分组，再从左到右输出，保留每个字段的边界。
        val lines = text.textBlocks.flatMap { it.lines }.sortedBy { it.boundingBox?.centerY() }
        val ordered = mutableListOf<String>()
        var index = 0
        while (index < lines.size) {
            val box = lines[index].boundingBox
            var end = index + 1
            if (box != null) {
                while (end < lines.size) {
                    val next = lines[end].boundingBox ?: break
                    if (next.centerY() - box.centerY() > minOf(box.height(), next.height()) / 2) break
                    end++
                }
            }
            lines.subList(index, end).sortedBy { it.boundingBox?.left }
                .mapTo(ordered) { it.text.trim() }
            index = end
        }
        return ordered.filter { it.isNotEmpty() }
    }

    override fun close() {
        recognizer?.close()
        recognizer = null
    }
}

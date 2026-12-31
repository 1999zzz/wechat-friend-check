package com.wefriendcheck.app.accessibility

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.wefriendcheck.app.core.OcrLineClusterer
import com.wefriendcheck.app.core.RawOcrToken
import com.wefriendcheck.app.model.ElementSource
import com.wefriendcheck.app.model.ScreenRect
import com.wefriendcheck.app.model.UiElement
import kotlinx.coroutines.tasks.await
import java.io.Closeable

/**
 * Offline bundled Google ML Kit Chinese OCR wrapper (no Google Play Services needed).
 * Emits both full line-level elements and horizontally split clusters via OcrLineClusterer
 * so merged rows like bottom tabs ("微信 通讯录 发现 我") and "+" panel tiles get individual bounds.
 */
class OcrEngine : Closeable {
    private val recognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    suspend fun recognize(bitmap: Bitmap): List<UiElement> {
        val inputImage = InputImage.fromBitmap(bitmap, 0)
        val result = recognizer.process(inputImage).await()
        val elements = mutableListOf<UiElement>()

        for (block in result.textBlocks) {
            for (line in block.lines) {
                val box = line.boundingBox ?: continue
                val lineText = line.text.trim()
                if (lineText.isEmpty()) continue
                val lineRect = ScreenRect(box.left, box.top, box.right, box.bottom)
                if (!lineRect.isValid) continue

                elements.add(
                    UiElement(
                        text = lineText,
                        bounds = lineRect,
                        source = ElementSource.OCR,
                    ),
                )

                if (line.elements.size > 1) {
                    val tokens = line.elements.mapNotNull { token ->
                        val tBox = token.boundingBox ?: return@mapNotNull null
                        val tText = token.text.trim()
                        if (tText.isEmpty()) return@mapNotNull null
                        RawOcrToken(
                            text = tText,
                            bounds = ScreenRect(tBox.left, tBox.top, tBox.right, tBox.bottom),
                        )
                    }
                    val clusters = OcrLineClusterer.clusterLineTokens(tokens, lineRect.height)
                    for (cluster in clusters) {
                        if (cluster.text != lineText || clusters.size > 1) {
                            elements.add(cluster)
                        }
                    }
                }
            }
        }
        return elements
    }

    override fun close() {
        runCatching { recognizer.close() }
    }
}

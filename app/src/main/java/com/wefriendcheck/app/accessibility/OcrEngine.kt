package com.wefriendcheck.app.accessibility

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.wefriendcheck.app.model.ElementSource
import com.wefriendcheck.app.model.ScreenRect
import com.wefriendcheck.app.model.UiElement
import kotlinx.coroutines.tasks.await
import java.io.Closeable

/**
 * Offline bundled Google ML Kit Chinese OCR wrapper (no Google Play Services needed).
 * Extracts both line-level text blocks and fine-grained single-digit/symbol elements
 * in the lower half of the screen so the transfer keypad keys ("0", ".", "1") get exact tap bounds.
 */
class OcrEngine : Closeable {
    private val recognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    private val singleKeyRegex = Regex("^[0-9.]$")

    suspend fun recognize(bitmap: Bitmap): List<UiElement> {
        val inputImage = InputImage.fromBitmap(bitmap, 0)
        val result = recognizer.process(inputImage).await()
        val halfHeight = bitmap.height * 0.50f
        val elements = mutableListOf<UiElement>()

        for (block in result.textBlocks) {
            for (line in block.lines) {
                val box = line.boundingBox ?: continue
                val lineText = line.text.trim()
                if (lineText.isEmpty()) continue
                elements.add(
                    UiElement(
                        text = lineText,
                        bounds = ScreenRect(box.left, box.top, box.right, box.bottom),
                        source = ElementSource.OCR,
                    ),
                )
                // Add element-level bounds in the keypad area so single digits/dot are individually clickable.
                if (box.centerY() > halfHeight && line.elements.size > 1) {
                    for (token in line.elements) {
                        val tBox = token.boundingBox ?: continue
                        val tokenText = token.text.trim()
                        if (singleKeyRegex.matches(tokenText) || tokenText == "转账") {
                            elements.add(
                                UiElement(
                                    text = tokenText,
                                    bounds = ScreenRect(tBox.left, tBox.top, tBox.right, tBox.bottom),
                                    source = ElementSource.OCR,
                                ),
                            )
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

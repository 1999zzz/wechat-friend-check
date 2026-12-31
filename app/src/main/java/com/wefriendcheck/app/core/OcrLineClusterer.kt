package com.wefriendcheck.app.core

import com.wefriendcheck.app.model.ElementSource
import com.wefriendcheck.app.model.ScreenRect
import com.wefriendcheck.app.model.UiElement
import kotlin.math.max
import kotlin.math.min

data class RawOcrToken(
    val text: String,
    val bounds: ScreenRect,
)

/**
 * Splits a merged horizontal OCR line (e.g., "微信   通讯录   发现   我") into distinct
 * UiElements whenever the horizontal gap between consecutive tokens exceeds a threshold
 * proportional to the line height. Keeps tightly spaced CJK words (e.g., "单删检测助手") together.
 */
object OcrLineClusterer {
    fun clusterLineTokens(
        tokens: List<RawOcrToken>,
        lineHeight: Int,
    ): List<UiElement> {
        val valid = tokens
            .mapNotNull { t ->
                val cleaned = t.text.trim()
                if (cleaned.isEmpty() || !t.bounds.isValid) null else RawOcrToken(cleaned, t.bounds)
            }
            .sortedBy { it.bounds.left }

        if (valid.isEmpty()) return emptyList()

        val gapThreshold = max((lineHeight * 0.75f).toInt(), 24)
        val clusters = mutableListOf<MutableList<RawOcrToken>>()
        var current = mutableListOf(valid.first())
        clusters.add(current)

        for (i in 1 until valid.size) {
            val prev = current.last()
            val next = valid[i]
            val gap = next.bounds.left - prev.bounds.right
            if (gap > gapThreshold) {
                current = mutableListOf(next)
                clusters.add(current)
            } else {
                current.add(next)
            }
        }

        return clusters.map { cluster ->
            val combinedBounds = ScreenRect(
                left = cluster.minOf { it.bounds.left },
                top = cluster.minOf { it.bounds.top },
                right = cluster.maxOf { it.bounds.right },
                bottom = cluster.maxOf { it.bounds.bottom },
            )
            UiElement(
                text = joinTokens(cluster.map { it.text }),
                bounds = combinedBounds,
                source = ElementSource.OCR,
            )
        }
    }

    private fun joinTokens(parts: List<String>): String {
        if (parts.size == 1) return parts.first()
        val sb = StringBuilder(parts.first())
        for (i in 1 until parts.size) {
            val prev = parts[i - 1]
            val next = parts[i]
            val needsSpace = prev.last().isAsciiLetterOrDigit() && next.first().isAsciiLetterOrDigit()
            if (needsSpace) sb.append(' ')
            sb.append(next)
        }
        return sb.toString()
    }

    private fun Char.isAsciiLetterOrDigit(): Boolean =
        this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'
}

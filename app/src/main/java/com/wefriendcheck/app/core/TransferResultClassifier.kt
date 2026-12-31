package com.wefriendcheck.app.core

import com.wefriendcheck.app.model.ElementSource
import com.wefriendcheck.app.model.FriendStatus
import com.wefriendcheck.app.model.ScreenRect
import com.wefriendcheck.app.model.ScreenSnapshot
import com.wefriendcheck.app.model.UiElement

data class ClassificationResult(
    val status: FriendStatus,
    val matchedHint: String,
    val source: ElementSource,
)

/**
 * Pure read-only classifier for WeChat transfer-header real-name bracket detection.
 *
 * On WeChat's transfer page (WITHOUT entering any amount):
 * - If a masked real name like (*明) or (**明) appears in the header -> NORMAL (not single-deleted).
 * - If the transfer page is confirmed loaded with NO masked real name -> SUSPECTED_DELETED
 *   (either single-deleted, unverified real-name, or abnormal account).
 * - Never relies on entering amounts or tapping the payment keypad.
 */
object TransferResultClassifier {
    private val rateLimitKeywords = listOf(
        "操作频繁",
        "操作过于频繁",
        "请稍后再试",
        "安全验证",
        "请先完善实名",
        "账号存在安全风险",
    )

    // Matches WeChat masked real-name suffix inside parens: e.g. (*明), (**明), （*伟）, OCR (•明).
    // Strictly requires at least one mask symbol so normal remark parens like (公司) or (VIP) never match.
    private val realNameMaskRegex = Regex(
        "[（(]\\s*[*＊∗×•·★]{1,4}\\s*[\\u4E00-\\u9FA5A-Za-z·]{1,4}\\s*[）)]",
    )

    fun filterOutOverlay(
        elements: List<UiElement>,
        overlayBounds: ScreenRect?,
    ): List<UiElement> {
        if (overlayBounds == null || !overlayBounds.isValid) return elements
        return elements.filterNot { it.bounds.overlaps(overlayBounds) }
    }

    fun normalizeForMatch(text: String): String = text
        .replace(Regex("\\s+"), "")
        .replace('（', '(')
        .replace('）', ')')
        .replace('：', ':')
        .replace('，', ',')
        .replace('。', '.')

    fun findRateLimitHint(
        snapshot: ScreenSnapshot,
        overlayBounds: ScreenRect? = null,
    ): Pair<String, ElementSource>? {
        val clean = filterOutOverlay(snapshot.elements, overlayBounds)
            .filter { it.displayText.isNotBlank() }
        val mergedNormalized = normalizeForMatch(clean.joinToString(" ") { it.displayText })

        for (keyword in rateLimitKeywords) {
            val hit = clean.firstOrNull { normalizeForMatch(it.displayText).contains(keyword) }
            if (hit != null) {
                return hit.displayText.take(120) to hit.source
            }
        }
        for (keyword in rateLimitKeywords) {
            if (mergedNormalized.contains(keyword)) {
                val src = if (clean.any { it.source == ElementSource.OCR }) {
                    ElementSource.OCR
                } else {
                    ElementSource.ACCESSIBILITY
                }
                return keyword to src
            }
        }
        return null
    }

    fun isTransferPageLoaded(
        snapshot: ScreenSnapshot,
        overlayBounds: ScreenRect? = null,
    ): Boolean {
        val clean = filterOutOverlay(snapshot.elements, overlayBounds)
            .filter { it.displayText.isNotBlank() }
        if (clean.isEmpty()) return false

        val h = snapshot.screenHeight.coerceAtLeast(2400)
        val merged = normalizeForMatch(clean.joinToString(" ") { it.displayText })

        if (merged.contains("转账给") ||
            merged.contains("转账金额") ||
            merged.contains("添加转账说明")
        ) {
            return true
        }

        val hasCurrencyUpper = clean.any { el ->
            el.bounds.centerY < h * 0.62f &&
                (el.displayText.contains('¥') || el.displayText.contains('￥'))
        }
        val hasTransferLower = clean.any { el ->
            el.bounds.centerY > h * 0.45f &&
                el.displayText.contains("转账")
        }
        return hasCurrencyUpper && hasTransferLower
    }

    fun extractRealNameMask(
        snapshot: ScreenSnapshot,
        displayName: String,
        overlayBounds: ScreenRect? = null,
    ): Pair<String, ElementSource>? {
        val h = snapshot.screenHeight.coerceAtLeast(2400)
        val upperLimitY = (h * 0.55f).toInt()
        val headerLimitY = (h * 0.45f).toInt()
        val cleanName = displayName.trim()

        val upperElements = filterOutOverlay(snapshot.elements, overlayBounds)
            .filter { it.displayText.isNotBlank() && it.bounds.centerY < upperLimitY }
            .sortedWith(compareBy({ it.bounds.centerY }, { it.bounds.left }))

        // 1. Check individual elements in the upper transfer region first.
        for (el in upperElements) {
            val sanitized = stripDisplayName(el.displayText, cleanName)
            val match = realNameMaskRegex.find(sanitized)
            if (match != null) {
                val mask = normalizeMaskText(match.value)
                return mask to el.source
            }
        }

        // 2. Check merged adjacent header lines (in case OCR splits "(" or "*明" across tokens).
        val headerElements = upperElements.filter { it.bounds.centerY < headerLimitY }
        if (headerElements.size >= 2) {
            val mergedHeader = headerElements.joinToString("") { el ->
                stripDisplayName(el.displayText, cleanName)
            }
            val match = realNameMaskRegex.find(mergedHeader)
            if (match != null) {
                val src = if (headerElements.any { it.source == ElementSource.OCR }) {
                    ElementSource.OCR
                } else {
                    ElementSource.ACCESSIBILITY
                }
                return normalizeMaskText(match.value) to src
            }
        }

        return null
    }

    fun classifyTransferHeader(
        snapshot: ScreenSnapshot,
        displayName: String,
        overlayBounds: ScreenRect? = null,
    ): ClassificationResult {
        // Priority 1: Rate-limit / risk warning always wins.
        findRateLimitHint(snapshot, overlayBounds)?.let { (hint, src) ->
            return ClassificationResult(FriendStatus.RATE_LIMITED, hint, src)
        }

        val clean = filterOutOverlay(snapshot.elements, overlayBounds)
            .filter { it.displayText.isNotBlank() }
        val primarySource = resolveSource(clean, snapshot.usedOcrFallback)

        // Priority 2: Must confirm we actually landed on the transfer page before declaring absence.
        if (!isTransferPageLoaded(snapshot, overlayBounds)) {
            val snippet = clean.map { it.displayText }.distinct().take(6).joinToString(" | ").take(100)
            return ClassificationResult(
                status = FriendStatus.UNKNOWN,
                matchedHint = if (snippet.isNotBlank()) "未检测到转账页：$snippet" else "未检测到转账页",
                source = primarySource,
            )
        }

        // Priority 3: Real-name masked suffix (*X) confirms friend has NOT single-deleted us.
        extractRealNameMask(snapshot, displayName, overlayBounds)?.let { (mask, src) ->
            return ClassificationResult(
                status = FriendStatus.NORMAL,
                matchedHint = "实名提示：$mask",
                source = src,
            )
        }

        // Priority 4: Transfer page confirmed loaded without real-name bracket.
        return ClassificationResult(
            status = FriendStatus.SUSPECTED_DELETED,
            matchedHint = "转账页未显示实名括号（疑似单删或未实名）",
            source = primarySource,
        )
    }

    private fun stripDisplayName(raw: String, displayName: String): String {
        if (displayName.isEmpty()) return raw
        val exactRemoved = raw.replace(displayName, "")
        val normalizedName = normalizeForMatch(displayName)
        return if (normalizedName.isNotEmpty() && exactRemoved == raw) {
            raw.replace(Regex(Regex.escape(normalizedName)), "")
        } else {
            exactRemoved
        }
    }

    private fun normalizeMaskText(raw: String): String = raw
        .replace('（', '(')
        .replace('）', ')')
        .replace(Regex("\\s+"), "")

    private fun resolveSource(elements: List<UiElement>, usedOcrFallback: Boolean): ElementSource {
        return when {
            elements.any { it.source == ElementSource.OCR } -> ElementSource.OCR
            usedOcrFallback -> ElementSource.OCR
            else -> ElementSource.ACCESSIBILITY
        }
    }
}

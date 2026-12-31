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
 * Priority-ordered classifier for WeChat fake-transfer probe responses.
 * Always filters out the app's own overlay bounds to prevent self-pollution.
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

    private val deletedKeywords = listOf(
        "你不是收款方好友",
        "对方添加你为好友后才能发起转账",
        "非收款方好友",
    )

    private val blockedKeywords = listOf(
        "请确认你和他",
        "请确认你和她",
        "好友关系是否正常",
    )

    private val accountAbnormalKeywords = listOf(
        "对方账号存在异常",
        "账号存在异常",
        "微信号已被限制",
        "限制登录",
        "对方账户异常",
        "已注销",
        "账号违规",
    )

    private val unverifiedKeywords = listOf(
        "对方未实名",
        "未完成实名认证",
        "未开通微信支付",
        "收款方未完善身份信息",
        "无法向该用户转账",
        "对方暂无法收款",
    )

    private val normalPaymentKeywords = listOf(
        "请输入支付密码",
        "使用指纹",
        "确认支付",
        "面容",
        "验证指纹",
        "选择付款方式",
        "支付密码",
        "零钱通",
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

    fun classify(
        snapshot: ScreenSnapshot,
        overlayBounds: ScreenRect? = null,
        expectPostSubmit: Boolean = true,
    ): ClassificationResult {
        val cleanElements = filterOutOverlay(snapshot.elements, overlayBounds)
            .filter { it.displayText.isNotBlank() }

        val mergedNormalized = normalizeForMatch(cleanElements.joinToString(separator = " ") { it.displayText })
        val primarySource = resolveSource(cleanElements, snapshot.usedOcrFallback)

        // Strict priority order:
        // 1. RATE_LIMITED
        findMatch(cleanElements, mergedNormalized, rateLimitKeywords)?.let { (hint, src) ->
            return ClassificationResult(FriendStatus.RATE_LIMITED, hint, src)
        }
        // 2. DELETED
        findMatch(cleanElements, mergedNormalized, deletedKeywords)?.let { (hint, src) ->
            return ClassificationResult(FriendStatus.DELETED, hint, src)
        }
        // 3. BLOCKED
        findMatch(cleanElements, mergedNormalized, blockedKeywords)?.let { (hint, src) ->
            return ClassificationResult(FriendStatus.BLOCKED, hint, src)
        }
        // 4. ACCOUNT_ABNORMAL
        findMatch(cleanElements, mergedNormalized, accountAbnormalKeywords)?.let { (hint, src) ->
            return ClassificationResult(FriendStatus.ACCOUNT_ABNORMAL, hint, src)
        }
        // 5. UNVERIFIED_OR_CANNOT_RECEIVE
        findMatch(cleanElements, mergedNormalized, unverifiedKeywords)?.let { (hint, src) ->
            return ClassificationResult(FriendStatus.UNVERIFIED_OR_CANNOT_RECEIVE, hint, src)
        }
        // 6. NORMAL (payment sheet keywords or FLAG_SECURE window right after submit)
        findMatch(cleanElements, mergedNormalized, normalPaymentKeywords)?.let { (hint, src) ->
            return ClassificationResult(FriendStatus.NORMAL, hint, src)
        }
        if (expectPostSubmit && snapshot.secureWindowDetected) {
            return ClassificationResult(
                status = FriendStatus.NORMAL,
                matchedHint = "检测到安全支付窗口(FLAG_SECURE)",
                source = primarySource,
            )
        }

        // 7. UNKNOWN with short visible text snippet for diagnostics
        val snippet = cleanElements
            .map { it.displayText }
            .distinct()
            .take(6)
            .joinToString(" | ")
            .take(120)
        return ClassificationResult(
            status = FriendStatus.UNKNOWN,
            matchedHint = snippet.ifBlank { "未识别到明确提示" },
            source = primarySource,
        )
    }

    private fun findMatch(
        elements: List<UiElement>,
        mergedNormalized: String,
        keywords: List<String>,
    ): Pair<String, ElementSource>? {
        for (keyword in keywords) {
            val elementMatch = elements.firstOrNull {
                normalizeForMatch(it.displayText).contains(keyword)
            }
            if (elementMatch != null) {
                return elementMatch.displayText.take(120) to elementMatch.source
            }
        }
        for (keyword in keywords) {
            if (mergedNormalized.contains(keyword)) {
                val src = if (elements.any { it.source == ElementSource.OCR }) {
                    ElementSource.OCR
                } else {
                    ElementSource.ACCESSIBILITY
                }
                return keyword to src
            }
        }
        return null
    }

    private fun resolveSource(elements: List<UiElement>, usedOcrFallback: Boolean): ElementSource {
        return when {
            elements.any { it.source == ElementSource.OCR } -> ElementSource.OCR
            usedOcrFallback -> ElementSource.OCR
            else -> ElementSource.ACCESSIBILITY
        }
    }
}

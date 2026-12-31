package com.wefriendcheck.app.core

import com.wefriendcheck.app.model.FriendStatus
import com.wefriendcheck.app.model.ScreenRect
import com.wefriendcheck.app.model.ScreenSnapshot
import com.wefriendcheck.app.model.UiElement

/**
 * Hard safety guardrails enforced in code before any transfer-screen interaction.
 */
object PaymentSafetyGuard {
    const val PROBE_AMOUNT = "0.01"
    const val MAX_CONSECUTIVE_UNKNOWNS = 3
    const val WECHAT_PACKAGE = "com.tencent.mm"
    const val SELF_PACKAGE = "com.wefriendcheck.app"

    private val amountPattern = Regex("^[¥￥]?\\s*([0-9]+(?:\\.[0-9]{1,4})?)\\s*$")
    private val embeddedMoneyPattern = Regex("[¥￥]\\s*([0-9]+(?:\\.[0-9]{1,4})?)")

    /**
     * Strictly verifies that the upper transfer amount field shows exactly "0.01"
     * and that no other numeric amount (e.g. "0.10", "1.00", "0.011") is present.
     */
    fun validateAmountBeforeSubmit(
        elements: List<UiElement>,
        screenHeight: Int,
        overlayBounds: ScreenRect? = null,
    ): Boolean {
        val clean = TransferResultClassifier.filterOutOverlay(elements, overlayBounds)
        val upperLimitY = (screenHeight * 0.58f).toInt()
        val amountCandidates = mutableListOf<String>()

        for (el in clean) {
            if (el.bounds.centerY >= upperLimitY) continue
            val text = el.displayText.trim()
            if (text.isEmpty()) continue
            // Ignore obvious non-amount label text like "转账给张三" or "转账金额"
            if (text.contains("转账给") || text.contains("微信号") || text.contains("转账金额") || text.contains("说明")) {
                continue
            }
            val cleanedText = text.replace(",", "").replace(" ", "")
            val exactMatch = amountPattern.matchEntire(cleanedText)
            if (exactMatch != null) {
                amountCandidates.add(exactMatch.groupValues[1])
                continue
            }
            embeddedMoneyPattern.findAll(cleanedText).forEach { match ->
                amountCandidates.add(match.groupValues[1])
            }
        }

        if (amountCandidates.isEmpty()) return false
        return amountCandidates.all { it == PROBE_AMOUNT }
    }

    fun isPasswordSheetActive(
        snapshot: ScreenSnapshot,
        overlayBounds: ScreenRect? = null,
    ): Boolean {
        if (snapshot.secureWindowDetected) return true
        val result = TransferResultClassifier.classify(
            snapshot = snapshot,
            overlayBounds = overlayBounds,
            expectPostSubmit = false,
        )
        return result.status == FriendStatus.NORMAL
    }

    /**
     * Hard lockout: never permit any screen tap when the password sheet or FLAG_SECURE is active.
     */
    fun canPerformTapOnTransferScreen(
        snapshot: ScreenSnapshot,
        overlayBounds: ScreenRect? = null,
    ): Boolean {
        return !isPasswordSheetActive(snapshot, overlayBounds)
    }

    /**
     * Returns a human-readable pause reason when a circuit breaker trips, or null if safe.
     */
    fun evaluateCircuitBreaker(
        snapshot: ScreenSnapshot,
        consecutiveUnknowns: Int,
        overlayBounds: ScreenRect? = null,
    ): String? {
        val pkg = snapshot.packageName.trim()
        if (pkg.isNotEmpty() && pkg != WECHAT_PACKAGE && pkg != SELF_PACKAGE) {
            return "已离开微信前台（当前：$pkg）"
        }

        val classification = TransferResultClassifier.classify(
            snapshot = snapshot,
            overlayBounds = overlayBounds,
            expectPostSubmit = false,
        )
        if (classification.status == FriendStatus.RATE_LIMITED) {
            return "触发微信风控提示：${classification.matchedHint}"
        }

        if (consecutiveUnknowns >= MAX_CONSECUTIVE_UNKNOWNS) {
            return "连续 $consecutiveUnknowns 次未识别到明确结果，已自动暂停以防误操作"
        }
        return null
    }
}

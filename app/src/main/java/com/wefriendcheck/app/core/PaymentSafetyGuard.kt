package com.wefriendcheck.app.core

import com.wefriendcheck.app.model.ScreenRect
import com.wefriendcheck.app.model.ScreenSnapshot

/**
 * Safety guardrails for v1.1.0 pure read-only real-name bracket inspection.
 * This version never enters transfer amounts, never taps the numeric keypad,
 * never submits transfers, and trips immediately if leaving WeChat or hitting risk warnings.
 */
object PaymentSafetyGuard {
    const val MAX_CONSECUTIVE_UNKNOWNS = 3
    const val WECHAT_PACKAGE = "com.tencent.mm"
    const val SELF_PACKAGE = "com.wefriendcheck.app"
    private const val SYSTEM_UI_PREFIX = "com.android.systemui"

    fun isNonWeChatForeground(packageName: String): Boolean {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return false
        return pkg != WECHAT_PACKAGE && pkg != SELF_PACKAGE && !pkg.startsWith(SYSTEM_UI_PREFIX)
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
        if (isNonWeChatForeground(pkg)) {
            return "已离开微信前台（当前：$pkg）"
        }

        TransferResultClassifier.findRateLimitHint(snapshot, overlayBounds)?.let { (hint, _) ->
            return "触发微信风控提示：$hint"
        }

        if (consecutiveUnknowns >= MAX_CONSECUTIVE_UNKNOWNS) {
            return "连续 $consecutiveUnknowns 次未识别到明确结果，已自动暂停以防误操作"
        }
        return null
    }
}

package com.wefriendcheck.app

import com.wefriendcheck.app.core.PaymentSafetyGuard
import com.wefriendcheck.app.model.ScreenRect
import com.wefriendcheck.app.model.ScreenSnapshot
import com.wefriendcheck.app.model.UiElement
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaymentSafetyGuardTest {

    private fun el(text: String, y: Int = 500) =
        UiElement(text = text, bounds = ScreenRect(100, y, 500, y + 80))

    @Test
    fun distinguishesWeChatAndSystemUiFromLauncher() {
        assertFalse(PaymentSafetyGuard.isNonWeChatForeground("com.tencent.mm"))
        assertFalse(PaymentSafetyGuard.isNonWeChatForeground("com.wefriendcheck.app"))
        assertFalse(PaymentSafetyGuard.isNonWeChatForeground("com.android.systemui"))
        assertFalse(PaymentSafetyGuard.isNonWeChatForeground(""))
        assertTrue(PaymentSafetyGuard.isNonWeChatForeground("com.android.launcher"))
    }

    @Test
    fun evaluatesCircuitBreakers() {
        val leftWeChat = ScreenSnapshot("com.android.launcher", 1080, 2344, emptyList())
        assertNotNull(PaymentSafetyGuard.evaluateCircuitBreaker(leftWeChat, 0))

        val rateLimited = ScreenSnapshot(
            "com.tencent.mm",
            1080,
            2344,
            listOf(el("操作频繁，请稍后再试", 1000)),
        )
        assertNotNull(PaymentSafetyGuard.evaluateCircuitBreaker(rateLimited, 0))

        val healthy = ScreenSnapshot("com.tencent.mm", 1080, 2344, listOf(el("转账给 张三")))
        assertNull(PaymentSafetyGuard.evaluateCircuitBreaker(healthy, 2))
        assertNotNull(PaymentSafetyGuard.evaluateCircuitBreaker(healthy, 3))
    }
}

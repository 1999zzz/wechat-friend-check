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

    private fun amountEl(text: String, y: Int = 500) =
        UiElement(text = text, bounds = ScreenRect(100, y, 500, y + 100))

    @Test
    fun validatesExactZeroPointZeroOneOnly() {
        assertTrue(PaymentSafetyGuard.validateAmountBeforeSubmit(listOf(amountEl("¥ 0.01")), 2400))
        assertTrue(PaymentSafetyGuard.validateAmountBeforeSubmit(listOf(amountEl("0.01")), 2400))

        assertFalse(PaymentSafetyGuard.validateAmountBeforeSubmit(emptyList(), 2400))
        assertFalse(PaymentSafetyGuard.validateAmountBeforeSubmit(listOf(amountEl("0.10")), 2400))
        assertFalse(PaymentSafetyGuard.validateAmountBeforeSubmit(listOf(amountEl("1.00")), 2400))
        assertFalse(PaymentSafetyGuard.validateAmountBeforeSubmit(listOf(amountEl("0.011")), 2400))
        assertFalse(PaymentSafetyGuard.validateAmountBeforeSubmit(listOf(amountEl("¥0.01"), amountEl("10", 600)), 2400))
    }

    @Test
    fun locksOutTapsWhenPasswordSheetOrSecureWindowActive() {
        val passwordSnap = ScreenSnapshot(
            packageName = "com.tencent.mm",
            screenWidth = 1080,
            screenHeight = 2400,
            elements = listOf(amountEl("请输入支付密码", 1100)),
        )
        assertTrue(PaymentSafetyGuard.isPasswordSheetActive(passwordSnap))
        assertFalse(PaymentSafetyGuard.canPerformTapOnTransferScreen(passwordSnap))

        val secureSnap = ScreenSnapshot(
            packageName = "com.tencent.mm",
            screenWidth = 1080,
            screenHeight = 2400,
            elements = emptyList(),
            secureWindowDetected = true,
        )
        assertFalse(PaymentSafetyGuard.canPerformTapOnTransferScreen(secureSnap))

        val safeSnap = ScreenSnapshot(
            packageName = "com.tencent.mm",
            screenWidth = 1080,
            screenHeight = 2400,
            elements = listOf(amountEl("0.01")),
        )
        assertTrue(PaymentSafetyGuard.canPerformTapOnTransferScreen(safeSnap))
    }

    @Test
    fun evaluatesCircuitBreakers() {
        val leftWeChat = ScreenSnapshot("com.android.launcher", 1080, 2400, emptyList())
        assertNotNull(PaymentSafetyGuard.evaluateCircuitBreaker(leftWeChat, 0))

        val rateLimited = ScreenSnapshot(
            "com.tencent.mm",
            1080,
            2400,
            listOf(amountEl("操作频繁，请稍后再试", 1000)),
        )
        assertNotNull(PaymentSafetyGuard.evaluateCircuitBreaker(rateLimited, 0))

        val healthy = ScreenSnapshot("com.tencent.mm", 1080, 2400, listOf(amountEl("0.01")))
        assertNull(PaymentSafetyGuard.evaluateCircuitBreaker(healthy, 2))
        assertNotNull(PaymentSafetyGuard.evaluateCircuitBreaker(healthy, 3))
    }
}

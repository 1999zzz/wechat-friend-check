package com.wefriendcheck.app

import com.wefriendcheck.app.core.TransferResultClassifier
import com.wefriendcheck.app.model.ElementSource
import com.wefriendcheck.app.model.FriendStatus
import com.wefriendcheck.app.model.ScreenRect
import com.wefriendcheck.app.model.ScreenSnapshot
import com.wefriendcheck.app.model.UiElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferResultClassifierTest {

    private fun el(
        text: String,
        rect: ScreenRect = ScreenRect(100, 900, 900, 1050),
        source: ElementSource = ElementSource.ACCESSIBILITY,
    ) = UiElement(text = text, bounds = rect, source = source)

    private fun snap(
        elements: List<UiElement>,
        secure: Boolean = false,
        usedOcr: Boolean = false,
    ) = ScreenSnapshot(
        packageName = "com.tencent.mm",
        screenWidth = 1080,
        screenHeight = 2400,
        elements = elements,
        usedOcrFallback = usedOcr,
        secureWindowDetected = secure,
    )

    @Test
    fun rateLimitTakesHighestPriority() {
        val result = TransferResultClassifier.classify(
            snap(
                listOf(
                    el("你不是收款方好友"),
                    el("操作 过于频繁，请稍后再试"),
                ),
            ),
        )
        assertEquals(FriendStatus.RATE_LIMITED, result.status)
    }

    @Test
    fun detectsDeletedAndOcrSpacing() {
        val result = TransferResultClassifier.classify(
            snap(
                listOf(el("你不是收款方 好友，对方添加你为好友后才能发起转账", source = ElementSource.OCR)),
                usedOcr = true,
            ),
        )
        assertEquals(FriendStatus.DELETED, result.status)
        assertEquals(ElementSource.OCR, result.source)
    }

    @Test
    fun detectsBlocked() {
        val result = TransferResultClassifier.classify(
            snap(listOf(el("请确认你和他（她）的好友关系是否正常"))),
        )
        assertEquals(FriendStatus.BLOCKED, result.status)
    }

    @Test
    fun detectsAccountAbnormal() {
        val result = TransferResultClassifier.classify(
            snap(listOf(el("对方账号存在异常，暂无法完成转账"))),
        )
        assertEquals(FriendStatus.ACCOUNT_ABNORMAL, result.status)
    }

    @Test
    fun detectsUnverified() {
        val result = TransferResultClassifier.classify(
            snap(listOf(el("对方未完成实名认证，无法向该用户转账"))),
        )
        assertEquals(FriendStatus.UNVERIFIED_OR_CANNOT_RECEIVE, result.status)
    }

    @Test
    fun detectsNormalByPasswordPromptAndSecureWindow() {
        val byKeyword = TransferResultClassifier.classify(
            snap(listOf(el("请输入支付密码"))),
        )
        assertEquals(FriendStatus.NORMAL, byKeyword.status)

        val bySecure = TransferResultClassifier.classify(
            snap(emptyList(), secure = true),
            expectPostSubmit = true,
        )
        assertEquals(FriendStatus.NORMAL, bySecure.status)
        assertTrue(bySecure.matchedHint.contains("FLAG_SECURE"))
    }

    @Test
    fun excludesOverlayBoundsFromClassification() {
        val overlayRect = ScreenRect(700, 120, 1060, 280)
        val overlayFakeLabel = el("已被单删: 0 你不是收款方好友", rect = ScreenRect(720, 140, 1040, 220))
        val realLabel = el("请输入支付密码", rect = ScreenRect(300, 1200, 780, 1300))

        val result = TransferResultClassifier.classify(
            snap(listOf(overlayFakeLabel, realLabel)),
            overlayBounds = overlayRect,
        )
        assertEquals(FriendStatus.NORMAL, result.status)
    }

    @Test
    fun returnsUnknownWhenNoKeywordsAndNoSecureFlag() {
        val result = TransferResultClassifier.classify(
            snap(listOf(el("网络加载中"))),
            expectPostSubmit = true,
        )
        assertEquals(FriendStatus.UNKNOWN, result.status)
    }
}

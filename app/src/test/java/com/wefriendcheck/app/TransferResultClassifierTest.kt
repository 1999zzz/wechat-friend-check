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
        y: Int = 360,
        source: ElementSource = ElementSource.OCR,
        left: Int = 120,
        right: Int = 920,
    ) = UiElement(text = text, bounds = ScreenRect(left, y, right, y + 60), source = source)

    private fun snap(
        elements: List<UiElement>,
        usedOcr: Boolean = true,
    ) = ScreenSnapshot(
        packageName = "com.tencent.mm",
        screenWidth = 1080,
        screenHeight = 2344,
        elements = elements,
        usedOcrFallback = usedOcr,
    )

    @Test
    fun detectsMaskedRealNameVariants() {
        val cases = listOf(
            "转账给 张三 (*明)" to "(*明)",
            "转账给 李四 (**伟)" to "(**伟)",
            "转账给 王五（*华）" to "(*华)",
            "转账给 赵六 (•涛)" to "(•涛)",
            "转账给 孙七 ( · 军 )" to "(·军)",
        )
        for ((header, expectedMask) in cases) {
            val result = TransferResultClassifier.classifyTransferHeader(
                snap(listOf(el(header, y = 280), el("转账金额", y = 620))),
                displayName = "备注名",
            )
            assertEquals("Failed for $header", FriendStatus.NORMAL, result.status)
            assertTrue("Expected $expectedMask in ${result.matchedHint}", result.matchedHint.contains(expectedMask))
        }
    }

    @Test
    fun ignoresOrdinaryRemarkParensAndDisplayNameContainingAsterisk() {
        // Remark "(公司)" must NOT match as real-name mask!
        val remarkResult = TransferResultClassifier.classifyTransferHeader(
            snap(listOf(el("转账给 张三(公司)", y = 280), el("转账金额", y = 620))),
            displayName = "张三(公司)",
        )
        assertEquals(FriendStatus.SUSPECTED_DELETED, remarkResult.status)

        // Nickname itself containing "(*VIP)" must be stripped before matching.
        val nickResult = TransferResultClassifier.classifyTransferHeader(
            snap(listOf(el("转账给 小王(*VIP)", y = 280), el("转账金额", y = 620))),
            displayName = "小王(*VIP)",
        )
        assertEquals(FriendStatus.SUSPECTED_DELETED, nickResult.status)
    }

    @Test
    fun detectsSuspectedDeletedOnlyWhenTransferPageLoaded() {
        val loadedNoMask = TransferResultClassifier.classifyTransferHeader(
            snap(listOf(el("转账给 无实名好友", y = 280), el("转账金额", y = 620))),
            displayName = "无实名好友",
        )
        assertEquals(FriendStatus.SUSPECTED_DELETED, loadedNoMask.status)

        val notLoaded = TransferResultClassifier.classifyTransferHeader(
            snap(listOf(el("聊天信息", y = 280))),
            displayName = "好友",
        )
        assertEquals(FriendStatus.UNKNOWN, notLoaded.status)
    }

    @Test
    fun mergesSplitOcrHeaderTokensForRealNameMask() {
        val result = TransferResultClassifier.classifyTransferHeader(
            snap(
                listOf(
                    el("转账给 张三", y = 280, left = 120, right = 420),
                    el("(*明)", y = 280, left = 440, right = 600),
                    el("转账金额", y = 620),
                ),
            ),
            displayName = "张三",
        )
        assertEquals(FriendStatus.NORMAL, result.status)
        assertTrue(result.matchedHint.contains("(*明)"))
    }

    @Test
    fun rateLimitTakesHighestPriorityAndOverlayIsExcluded() {
        val overlayRect = ScreenRect(700, 100, 1060, 260)
        val result = TransferResultClassifier.classifyTransferHeader(
            snap(
                listOf(
                    el("操作频繁，请稍后再试", y = 900),
                    el("转账给 张三 (*明)", y = 280),
                    el("转账金额", y = 620),
                ),
            ),
            displayName = "张三",
            overlayBounds = overlayRect,
        )
        assertEquals(FriendStatus.RATE_LIMITED, result.status)

        val overlayMasked = TransferResultClassifier.classifyTransferHeader(
            snap(
                listOf(
                    el("转账给 悬浮球 (*假)", y = 140, left = 720, right = 1040),
                    el("转账给 真实好友", y = 280, left = 100, right = 500),
                    el("转账金额", y = 620),
                ),
            ),
            displayName = "真实好友",
            overlayBounds = overlayRect,
        )
        assertEquals(FriendStatus.SUSPECTED_DELETED, overlayMasked.status)
    }
}

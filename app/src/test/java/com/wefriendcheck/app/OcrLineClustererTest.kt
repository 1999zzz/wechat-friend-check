package com.wefriendcheck.app

import com.wefriendcheck.app.core.OcrLineClusterer
import com.wefriendcheck.app.core.RawOcrToken
import com.wefriendcheck.app.model.ScreenRect
import org.junit.Assert.assertEquals
import org.junit.Test

class OcrLineClustererTest {

    @Test
    fun splitsMergedBottomTabsByHorizontalGap() {
        val tokens = listOf(
            RawOcrToken("微信", ScreenRect(80, 2180, 160, 2230)),
            RawOcrToken("通讯录", ScreenRect(330, 2180, 460, 2230)),
            RawOcrToken("发现", ScreenRect(630, 2180, 710, 2230)),
            RawOcrToken("我", ScreenRect(910, 2180, 955, 2230)),
        )
        val clusters = OcrLineClusterer.clusterLineTokens(tokens, lineHeight = 50)
        assertEquals(listOf("微信", "通讯录", "发现", "我"), clusters.map { it.text })
        assertEquals(330, clusters[1].bounds.left)
        assertEquals(460, clusters[1].bounds.right)
    }

    @Test
    fun splitsPlusPanelTilesAndKeepsTightCjkMerged() {
        val tokens = listOf(
            RawOcrToken("相册", ScreenRect(90, 1500, 180, 1545)),
            RawOcrToken("拍摄", ScreenRect(350, 1500, 440, 1545)),
            RawOcrToken("转账", ScreenRect(610, 1500, 700, 1545)),
        )
        val clusters = OcrLineClusterer.clusterLineTokens(tokens, lineHeight = 45)
        assertEquals(listOf("相册", "拍摄", "转账"), clusters.map { it.text })

        val tight = listOf(
            RawOcrToken("单删", ScreenRect(100, 100, 190, 145)),
            RawOcrToken("检测", ScreenRect(195, 100, 285, 145)),
            RawOcrToken("助手", ScreenRect(290, 100, 380, 145)),
        )
        val merged = OcrLineClusterer.clusterLineTokens(tight, lineHeight = 45)
        assertEquals(listOf("单删检测助手"), merged.map { it.text })
    }
}

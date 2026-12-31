package com.wefriendcheck.app

import com.wefriendcheck.app.data.ResultExporter
import com.wefriendcheck.app.model.ElementSource
import com.wefriendcheck.app.model.ExportPayload
import com.wefriendcheck.app.model.FriendCheckRecord
import com.wefriendcheck.app.model.FriendStatus
import com.wefriendcheck.app.model.ScanConfig
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResultExporterTest {

    private val sampleRecords = listOf(
        FriendCheckRecord(
            key = "wxid::del_1",
            displayName = "张三, \"VIP\"\n老同学",
            wechatId = "del_1",
            status = FriendStatus.DELETED,
            matchedHint = "你不是收款方好友",
            source = ElementSource.OCR,
            checkedAtMs = 1735689600000L,
        ),
        FriendCheckRecord(
            key = "wxid::blk_1",
            displayName = "李四",
            wechatId = "blk_1",
            status = FriendStatus.BLOCKED,
            matchedHint = "请确认你和他的好友关系是否正常",
            source = ElementSource.ACCESSIBILITY,
            checkedAtMs = 1735689605000L,
        ),
        FriendCheckRecord(
            key = "wxid::ok_1",
            displayName = "王五",
            wechatId = "ok_1",
            status = FriendStatus.NORMAL,
            matchedHint = "请输入支付密码",
            source = ElementSource.ACCESSIBILITY,
            checkedAtMs = 1735689610000L,
        ),
    )

    @Test
    fun csvIncludesUtf8BomAndEscapesSpecialChars() {
        val csv = ResultExporter.toCsvWithBom(sampleRecords)
        assertTrue(csv.startsWith("\uFEFF"))
        assertTrue(csv.contains("备注/昵称,微信号,状态,原始提示语,识别来源,检测时间"))
        assertTrue(csv.contains("\"张三, \"\"VIP\"\"\n老同学\",del_1,已被单删"))
    }

    @Test
    fun jsonRoundTripsAccurately() {
        val config = ScanConfig(dryRunEnabled = true, dryRunLimit = 3)
        val raw = ResultExporter.toPrettyJson(sampleRecords, config, nowMs = 1735689620000L)
        val decoded = Json.decodeFromString<ExportPayload>(raw)
        assertEquals(3, decoded.totalCount)
        assertEquals(1, decoded.summary[FriendStatus.DELETED.label])
        assertEquals(1, decoded.summary[FriendStatus.BLOCKED.label])
        assertEquals(1, decoded.summary[FriendStatus.NORMAL.label])
        assertEquals(sampleRecords.first().wechatId, decoded.records.first().wechatId)
    }

    @Test
    fun abnormalPlainTextGroupsWithoutNormalContacts() {
        val text = ResultExporter.toAbnormalPlainText(sampleRecords)
        assertTrue(text.contains("共 2 位异常"))
        assertTrue(text.contains("【已被单删】(1)"))
        assertTrue(text.contains("【已被拉黑】(1)"))
        assertTrue(!text.contains("王五"))
    }
}

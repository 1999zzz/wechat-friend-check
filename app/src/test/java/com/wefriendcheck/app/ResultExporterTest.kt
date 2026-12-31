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
            key = "wxid::sus_1",
            displayName = "张三, \"VIP\"\n老同学",
            wechatId = "sus_1",
            status = FriendStatus.SUSPECTED_DELETED,
            matchedHint = "转账页未显示实名括号（疑似单删或未实名）",
            source = ElementSource.OCR,
            checkedAtMs = 1735689600000L,
        ),
        FriendCheckRecord(
            key = "wxid::unk_1",
            displayName = "李四",
            wechatId = "unk_1",
            status = FriendStatus.UNKNOWN,
            matchedHint = "未检测到转账页",
            source = ElementSource.OCR,
            checkedAtMs = 1735689605000L,
        ),
        FriendCheckRecord(
            key = "wxid::ok_1",
            displayName = "王五",
            wechatId = "ok_1",
            status = FriendStatus.NORMAL,
            matchedHint = "实名提示：(*五)",
            source = ElementSource.OCR,
            checkedAtMs = 1735689610000L,
        ),
    )

    @Test
    fun csvIncludesUtf8BomAndEscapesSpecialChars() {
        val csv = ResultExporter.toCsvWithBom(sampleRecords)
        assertTrue(csv.startsWith("\uFEFF"))
        assertTrue(csv.contains("备注/昵称,微信号,状态,检测依据/实名掩码,识别来源,检测时间"))
        assertTrue(csv.contains("\"张三, \"\"VIP\"\"\n老同学\",sus_1,疑似单删/未实名"))
    }

    @Test
    fun jsonRoundTripsAccurately() {
        val config = ScanConfig(dryRunEnabled = true, dryRunLimit = 3)
        val raw = ResultExporter.toPrettyJson(sampleRecords, config, nowMs = 1735689620000L)
        val decoded = Json.decodeFromString<ExportPayload>(raw)
        assertEquals(3, decoded.totalCount)
        assertEquals(1, decoded.summary[FriendStatus.SUSPECTED_DELETED.label])
        assertEquals(1, decoded.summary[FriendStatus.UNKNOWN.label])
        assertEquals(1, decoded.summary[FriendStatus.NORMAL.label])
        assertEquals(sampleRecords.first().wechatId, decoded.records.first().wechatId)
    }

    @Test
    fun abnormalPlainTextGroupsWithoutNormalContacts() {
        val text = ResultExporter.toAbnormalPlainText(sampleRecords)
        assertTrue(text.contains("共 2 位待确认"))
        assertTrue(text.contains("【疑似单删/未实名】(1)"))
        assertTrue(text.contains("【未判定/超时】(1)"))
        assertTrue(!text.contains("王五"))
    }
}

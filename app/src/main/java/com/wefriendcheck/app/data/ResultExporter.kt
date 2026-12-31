package com.wefriendcheck.app.data

import com.wefriendcheck.app.model.ExportPayload
import com.wefriendcheck.app.model.FriendCheckRecord
import com.wefriendcheck.app.model.FriendStatus
import com.wefriendcheck.app.model.ScanConfig
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object ResultExporter {
    private const val UTF8_BOM = "\uFEFF"
    private val prettyJson = Json {
        prettyPrint = true
        encodeDefaults = true
    }

    fun toCsvWithBom(records: List<FriendCheckRecord>): String {
        val sb = StringBuilder()
        sb.append(UTF8_BOM)
        sb.append("备注/昵称,微信号,状态,检测依据/实名掩码,识别来源,检测时间\r\n")
        for (record in records) {
            sb.append(escapeCsv(record.displayName)).append(',')
            sb.append(escapeCsv(record.wechatId)).append(',')
            sb.append(escapeCsv(record.status.label)).append(',')
            sb.append(escapeCsv(record.matchedHint)).append(',')
            sb.append(escapeCsv(record.source.label)).append(',')
            sb.append(escapeCsv(formatTimestamp(record.checkedAtMs)))
            sb.append("\r\n")
        }
        return sb.toString()
    }

    fun toPrettyJson(records: List<FriendCheckRecord>, config: ScanConfig, nowMs: Long = System.currentTimeMillis()): String {
        val summary = LinkedHashMap<String, Int>()
        val exportedStatuses = listOf(
            FriendStatus.NORMAL,
            FriendStatus.SUSPECTED_DELETED,
            FriendStatus.UNKNOWN,
        )
        for (status in exportedStatuses) {
            summary[status.label] = records.count { it.status == status }
        }
        val payload = ExportPayload(
            exportedAt = formatTimestamp(nowMs),
            totalCount = records.size,
            summary = summary,
            config = config,
            records = records,
        )
        return prettyJson.encodeToString(payload)
    }

    fun toAbnormalPlainText(records: List<FriendCheckRecord>): String {
        val groups = listOf(
            FriendStatus.SUSPECTED_DELETED,
            FriendStatus.UNKNOWN,
        )
        val abnormalTotal = records.count { it.status in groups }
        if (abnormalTotal == 0) {
            return "暂未发现疑似单删/未实名或未判定好友（共记录 ${records.size} 位）。"
        }

        val sb = StringBuilder()
        sb.appendLine("微信好友实名检测异常汇总（共 $abnormalTotal 位待确认 / 总记录 ${records.size} 位）")
        sb.appendLine("说明：转账页未显示实名括号 (*X) 可能是已被单删、对方未实名或账号异常，请人工复核。")
        for (status in groups) {
            val matched = records.filter { it.status == status }
            if (matched.isEmpty()) continue
            sb.appendLine()
            sb.appendLine("【${status.label}】(${matched.size})")
            for (r in matched) {
                val idSuffix = if (r.wechatId.isNotBlank()) " (${r.wechatId})" else ""
                sb.appendLine("- ${r.displayName}$idSuffix")
            }
        }
        return sb.toString().trimEnd()
    }

    fun formatTimestamp(timeMs: Long): String {
        if (timeMs <= 0L) return ""
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
        return formatter.format(Date(timeMs))
    }

    private fun escapeCsv(raw: String): String {
        val needsQuote = raw.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        if (!needsQuote) return raw
        return "\"" + raw.replace("\"", "\"\"") + "\""
    }
}

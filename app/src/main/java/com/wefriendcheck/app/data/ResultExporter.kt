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
        sb.append("备注/昵称,微信号,状态,原始提示语,识别来源,检测时间\r\n")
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
        for (status in FriendStatus.entries) {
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
            FriendStatus.DELETED,
            FriendStatus.BLOCKED,
            FriendStatus.ACCOUNT_ABNORMAL,
            FriendStatus.UNVERIFIED_OR_CANNOT_RECEIVE,
            FriendStatus.UNKNOWN,
        )
        val abnormalTotal = records.count { it.status in groups }
        if (abnormalTotal == 0) {
            return "暂未发现单删、拉黑或异常好友（共记录 ${records.size} 位）。"
        }

        val sb = StringBuilder()
        sb.appendLine("微信好友单删检测异常汇总（共 $abnormalTotal 位异常 / 总记录 ${records.size} 位）")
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

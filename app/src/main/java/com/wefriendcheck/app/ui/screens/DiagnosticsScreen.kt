package com.wefriendcheck.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.wefriendcheck.app.accessibility.RuntimeLogEntry
import com.wefriendcheck.app.data.ResultExporter
import com.wefriendcheck.app.model.DiagnosticSnapshot

@Composable
fun DiagnosticsScreen(
    serviceConnected: Boolean,
    diagnostic: DiagnosticSnapshot?,
    logs: List<RuntimeLogEntry>,
    onShowDiagnosticOverlay: () -> Unit,
    onCopyDiagnostic: (String) -> Unit,
    onClearLogs: () -> Unit,
) {
    val reportText = buildDiagnosticReport(diagnostic)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(16.dp),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "页面诊断（排查微信 8.0.52+ 控件混淆）",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "开启诊断悬浮球后切到微信通讯录或转账页，点击「诊断」即可抓取当前屏的无障碍节点与离线中文 OCR 文本。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onShowDiagnosticOverlay,
                        enabled = serviceConnected,
                    ) {
                        Icon(Icons.Rounded.BugReport, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("开启诊断悬浮球")
                    }
                    if (diagnostic != null) {
                        OutlinedButton(onClick = { onCopyDiagnostic(reportText) }) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("复制报告")
                        }
                    }
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(16.dp),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "最近一次抓取快照",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                if (diagnostic == null) {
                    Text(
                        text = "尚未抓取诊断数据。请在微信界面点击悬浮球「诊断」。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        text = reportText,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    )
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(16.dp),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "实时运行日志（${logs.size}）",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    TextButton(onClick = onClearLogs, enabled = logs.isNotEmpty()) {
                        Icon(Icons.Rounded.DeleteSweep, contentDescription = null)
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("清空")
                    }
                }

                if (logs.isEmpty()) {
                    Text(
                        text = "暂无日志记录",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    logs.asReversed().forEach { entry ->
                        Text(
                            text = "[${entry.time}] ${entry.message}",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
    }
}

private fun buildDiagnosticReport(snapshot: DiagnosticSnapshot?): String {
    if (snapshot == null) return ""
    val sb = StringBuilder()
    sb.appendLine("时间: ${ResultExporter.formatTimestamp(snapshot.capturedAtMs)}")
    sb.appendLine("包名: ${snapshot.packageName}")
    sb.appendLine("屏幕: ${snapshot.screenWidth}x${snapshot.screenHeight}")
    sb.appendLine("安全窗口(FLAG_SECURE): ${snapshot.secureWindowDetected}")
    sb.appendLine("截图错误码: ${snapshot.screenshotErrorCode ?: "无"}")
    sb.appendLine()
    sb.appendLine("--- 无障碍节点 (${snapshot.a11yElements.size}) ---")
    snapshot.a11yElements.filter { it.displayText.isNotBlank() }.take(40).forEach { el ->
        val b = el.bounds
        sb.appendLine("[${b.left},${b.top}-${b.right},${b.bottom}] ${el.displayText}")
    }
    sb.appendLine()
    sb.appendLine("--- 离线 OCR 节点 (${snapshot.ocrElements.size}) ---")
    snapshot.ocrElements.take(40).forEach { el ->
        val b = el.bounds
        sb.appendLine("[${b.left},${b.top}-${b.right},${b.bottom}] ${el.displayText}")
    }
    return sb.toString().trimEnd()
}

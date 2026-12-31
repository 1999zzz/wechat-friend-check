package com.wefriendcheck.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.wefriendcheck.app.data.ResultExporter
import com.wefriendcheck.app.model.FriendCheckRecord
import com.wefriendcheck.app.model.FriendStatus
import com.wefriendcheck.app.ui.theme.CoralRed
import com.wefriendcheck.app.ui.theme.statusColor

private enum class ResultFilter(val label: String, val status: FriendStatus?) {
    ALL("全部", null),
    DELETED("已单删", FriendStatus.DELETED),
    BLOCKED("已拉黑", FriendStatus.BLOCKED),
    ABNORMAL("账号异常", FriendStatus.ACCOUNT_ABNORMAL),
    UNVERIFIED("未实名", FriendStatus.UNVERIFIED_OR_CANNOT_RECEIVE),
    UNKNOWN("未判定", FriendStatus.UNKNOWN),
    NORMAL("正常", FriendStatus.NORMAL),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ResultsScreen(
    records: List<FriendCheckRecord>,
    onCopyAbnormal: () -> Unit,
    onExportCsv: () -> Unit,
    onExportJson: () -> Unit,
    onClearRecords: () -> Unit,
) {
    var selectedFilter by remember { mutableStateOf(ResultFilter.ALL) }
    var searchQuery by remember { mutableStateOf("") }
    var showClearDialog by remember { mutableStateOf(false) }

    val filtered = remember(records, selectedFilter, searchQuery) {
        val q = searchQuery.trim().lowercase()
        records.filter { rec ->
            val matchStatus = selectedFilter.status == null || rec.status == selectedFilter.status
            val matchQuery = q.isEmpty() ||
                rec.displayName.lowercase().contains(q) ||
                rec.wechatId.lowercase().contains(q) ||
                rec.matchedHint.lowercase().contains(q)
            matchStatus && matchQuery
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Export & Clear Action Bar
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            AssistChip(
                onClick = onCopyAbnormal,
                label = { Text("复制异常名单") },
                leadingIcon = { Icon(Icons.Rounded.ContentCopy, contentDescription = null) },
                enabled = records.isNotEmpty(),
            )
            AssistChip(
                onClick = onExportCsv,
                label = { Text("导出 CSV") },
                leadingIcon = { Icon(Icons.Rounded.Download, contentDescription = null) },
                enabled = records.isNotEmpty(),
            )
            AssistChip(
                onClick = onExportJson,
                label = { Text("导出 JSON") },
                leadingIcon = { Icon(Icons.Rounded.Download, contentDescription = null) },
                enabled = records.isNotEmpty(),
            )
            AssistChip(
                onClick = { showClearDialog = true },
                label = { Text("清空记录") },
                leadingIcon = { Icon(Icons.Rounded.DeleteOutline, contentDescription = null) },
                enabled = records.isNotEmpty(),
            )
        }

        // Search input
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            placeholder = { Text("搜索备注、昵称、微信号或提示语") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        // Status filter chips
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            ResultFilter.entries.forEach { filter ->
                val count = if (filter.status == null) {
                    records.size
                } else {
                    records.count { it.status == filter.status }
                }
                FilterChip(
                    selected = selectedFilter == filter,
                    onClick = { selectedFilter = filter },
                    label = { Text("${filter.label} ($count)") },
                )
            }
        }

        if (filtered.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (records.isEmpty()) "暂无检测记录，请先在「检测台」启动演练检测" else "当前筛选条件下无匹配结果",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(filtered, key = { it.key }) { record ->
                    RecordCard(record)
                }
                item { Spacer(modifier = Modifier.height(12.dp)) }
            }
        }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("确认清空所有记录？") },
            text = { Text("清空后本地断点与 ${records.size} 条检测结果将被永久移除（建议先导出 CSV 或 JSON 备份）。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        onClearRecords()
                        showClearDialog = false
                    },
                ) { Text("确认清空", color = CoralRed) }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun RecordCard(record: FriendCheckRecord) {
    val badgeColor = statusColor(record.status)
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = record.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    color = badgeColor.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Text(
                        text = record.status.label,
                        color = badgeColor,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
            if (record.wechatId.isNotBlank()) {
                Text(
                    text = "微信号：${record.wechatId}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (record.matchedHint.isNotBlank()) {
                Text(
                    text = "依据：${record.matchedHint}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "识别方式：${record.source.label}",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.Gray,
                )
                Text(
                    text = ResultExporter.formatTimestamp(record.checkedAtMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.Gray,
                )
            }
        }
    }
}

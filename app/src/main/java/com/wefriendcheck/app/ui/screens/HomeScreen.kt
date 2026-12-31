package com.wefriendcheck.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SettingsAccessibility
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.wefriendcheck.app.model.FriendCheckRecord
import com.wefriendcheck.app.model.FriendStatus
import com.wefriendcheck.app.model.ScanConfig
import com.wefriendcheck.app.model.ScanLifecycleState
import com.wefriendcheck.app.model.ScanMode
import com.wefriendcheck.app.model.ScanProgress
import com.wefriendcheck.app.ui.theme.CoralRed
import com.wefriendcheck.app.ui.theme.DeepBlue
import com.wefriendcheck.app.ui.theme.NeutralSlate
import com.wefriendcheck.app.ui.theme.WarmAmber
import com.wefriendcheck.app.ui.theme.WeChatEmeraldDark

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    serviceConnected: Boolean,
    overlayVisible: Boolean,
    progress: ScanProgress,
    records: List<FriendCheckRecord>,
    config: ScanConfig,
    onOpenAccessibilitySettings: () -> Unit,
    onConfigChange: (ScanConfig) -> Unit,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onToggleDiagnosticOverlay: () -> Unit,
) {
    var showRestrictedGuide by remember { mutableStateOf(!serviceConnected) }
    var showAdvancedConfig by remember { mutableStateOf(false) }
    var showFreshConfirm by remember { mutableStateOf(false) }

    val isRunning = progress.lifecycle == ScanLifecycleState.RUNNING ||
        progress.lifecycle == ScanLifecycleState.PAUSED_REST ||
        progress.lifecycle == ScanLifecycleState.PAUSED_USER

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Header & Safety guarantee banner
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            shape = RoundedCornerShape(16.dp),
        ) {
            Row(
                modifier = Modifier.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Security,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Text(
                        text = "只读离线假转账检测（0.01 元）",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Text(
                        text = "不扣钱 · 不输密码 · 不删人 · 不改备注 · 全程本地离线运行",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                    )
                }
            }
        }

        // Accessibility Service Status Card + Android 13+ Guide
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(16.dp),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = if (serviceConnected) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
                            contentDescription = null,
                            tint = if (serviceConnected) WeChatEmeraldDark else WarmAmber,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text(
                                text = if (serviceConnected) "无障碍服务已开启" else "无障碍服务未开启",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "悬浮控台随无障碍自动生效，无需额外悬浮窗权限",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onOpenAccessibilitySettings) {
                        Icon(Icons.Rounded.SettingsAccessibility, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (serviceConnected) "查看设置" else "去开启无障碍")
                    }
                    OutlinedButton(onClick = { showRestrictedGuide = !showRestrictedGuide }) {
                        Text("Android 13+ 指引")
                        Icon(
                            if (showRestrictedGuide) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                        )
                    }
                }

                AnimatedVisibility(visible = showRestrictedGuide) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "侧载 APK 若开关灰置（「受限设置」），请按 3 步解锁：",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text("1. 先在「无障碍 → 已下载的应用」点一下「单删检测助手」，弹出受限提示后关闭。", style = MaterialTheme.typography.bodySmall)
                            Text("2. 前往「系统设置 → 应用 → 单删检测助手」，点右上角「⋮」→「允许受限设置」（部分国产 ROM 在应用信息页底部）。", style = MaterialTheme.typography.bodySmall)
                            Text("3. 返回「无障碍」重新开启「单删检测助手」即可。", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }

        // Live Progress Banner (when active or recently paused/tripped)
        if (progress.lifecycle != ScanLifecycleState.IDLE) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = when (progress.lifecycle) {
                        ScanLifecycleState.PAUSED_CIRCUIT_BREAKER -> Color(0xFFFFEBEE)
                        ScanLifecycleState.COMPLETED, ScanLifecycleState.PAUSED_BATCH_LIMIT -> Color(0xFFE8F5E9)
                        else -> MaterialTheme.colorScheme.secondaryContainer
                    },
                ),
                shape = RoundedCornerShape(16.dp),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "${progress.lifecycle.label} · 本次 ${progress.checkedInSession}/${progress.sessionTarget}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = progress.statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        // Summary Stats Grid
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(16.dp),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "累计检测概览（共 ${records.size} 条本地断点）",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatBox("正常好友", records.count { it.status == FriendStatus.NORMAL }, WeChatEmeraldDark, Modifier.weight(1f))
                    StatBox("已被单删", records.count { it.status == FriendStatus.DELETED }, CoralRed, Modifier.weight(1f))
                    StatBox("已被拉黑", records.count { it.status == FriendStatus.BLOCKED }, Color(0xFFB71C1C), Modifier.weight(1f))
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatBox("账号异常", records.count { it.status == FriendStatus.ACCOUNT_ABNORMAL }, WarmAmber, Modifier.weight(1f))
                    StatBox("未实名/禁收", records.count { it.status == FriendStatus.UNVERIFIED_OR_CANNOT_RECEIVE }, DeepBlue, Modifier.weight(1f))
                    StatBox("未判定/超时", records.count { it.status == FriendStatus.UNKNOWN }, NeutralSlate, Modifier.weight(1f))
                }
            }
        }

        // Mode & Config Card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(16.dp),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "演练模式（仅测 ${config.dryRunLimit} 人）",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "建议首次真机运行保持开启，验证流程正常后再关闭",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = config.dryRunEnabled,
                        onCheckedChange = { onConfigChange(config.copy(dryRunEnabled = it)) },
                    )
                }

                Text("扫描模式", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ScanMode.entries.forEach { mode ->
                        FilterChip(
                            selected = config.scanMode == mode,
                            onClick = {
                                if (mode == ScanMode.FRESH && records.isNotEmpty()) {
                                    showFreshConfirm = true
                                } else {
                                    onConfigChange(config.copy(scanMode = mode))
                                }
                            },
                            label = { Text(mode.label) },
                        )
                    }
                }
                Text(
                    text = config.scanMode.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                TextButton(onClick = { showAdvancedConfig = !showAdvancedConfig }) {
                    Text(if (showAdvancedConfig) "收起节奏与白名单参数" else "展开节奏与白名单参数")
                    Icon(
                        if (showAdvancedConfig) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                    )
                }

                AnimatedVisibility(visible = showAdvancedConfig) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            NumericField(
                                label = "最小间隔(ms)",
                                value = config.minDelayMs.toString(),
                                modifier = Modifier.weight(1f),
                            ) { v -> v.toLongOrNull()?.let { onConfigChange(config.copy(minDelayMs = it)) } }
                            NumericField(
                                label = "最大间隔(ms)",
                                value = config.maxDelayMs.toString(),
                                modifier = Modifier.weight(1f),
                            ) { v -> v.toLongOrNull()?.let { onConfigChange(config.copy(maxDelayMs = it)) } }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            NumericField(
                                label = "每N人休眠",
                                value = config.restEveryCount.toString(),
                                modifier = Modifier.weight(1f),
                            ) { v -> v.toIntOrNull()?.let { onConfigChange(config.copy(restEveryCount = it)) } }
                            NumericField(
                                label = "休眠秒数",
                                value = config.restDurationSec.toString(),
                                modifier = Modifier.weight(1f),
                            ) { v -> v.toIntOrNull()?.let { onConfigChange(config.copy(restDurationSec = it)) } }
                            NumericField(
                                label = "单批上限",
                                value = config.batchLimit.toString(),
                                modifier = Modifier.weight(1f),
                            ) { v -> v.toIntOrNull()?.let { onConfigChange(config.copy(batchLimit = it)) } }
                        }
                        OutlinedTextField(
                            value = config.whitelistRaw,
                            onValueChange = { onConfigChange(config.copy(whitelistRaw = it)) },
                            label = { Text("白名单关键词（跳过不测）") },
                            placeholder = { Text("例如：家人, 老板, 客服（换行或逗号分隔）") },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 2,
                            maxLines = 4,
                        )
                    }
                }
            }
        }

        // Primary Actions
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (isRunning) {
                Button(
                    onClick = onStopScan,
                    colors = ButtonDefaults.buttonColors(containerColor = CoralRed),
                    modifier = Modifier.weight(1f).height(50.dp),
                ) {
                    Icon(Icons.Rounded.Stop, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("立即停止")
                }
            } else {
                Button(
                    onClick = onStartScan,
                    enabled = serviceConnected,
                    modifier = Modifier.weight(1f).height(50.dp),
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (config.dryRunEnabled) "演练启动（${config.dryRunLimit}人）" else "启动检测（打开微信）")
                }
            }
        }

        OutlinedButton(
            onClick = onToggleDiagnosticOverlay,
            enabled = serviceConnected,
            modifier = Modifier.fillMaxWidth().height(46.dp),
        ) {
            Icon(Icons.Rounded.BugReport, contentDescription = null)
            Spacer(modifier = Modifier.width(6.dp))
            Text(if (overlayVisible) "关闭悬浮诊断球" else "仅开启悬浮诊断球（零风险抓屏测试）")
        }

        Text(
            text = "提示：检测期间随时点击悬浮条「停止」或按手机「音量下键」即可紧急中止。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 12.dp),
        )
    }

    if (showFreshConfirm) {
        AlertDialog(
            onDismissRequest = { showFreshConfirm = false },
            title = { Text("切换到「重新全扫」？") },
            text = { Text("启动「重新全扫」会清空当前已保存的 ${records.size} 条本地检测记录，确定要切换吗？") },
            confirmButton = {
                TextButton(
                    onClick = {
                        onConfigChange(config.copy(scanMode = ScanMode.FRESH))
                        showFreshConfirm = false
                    },
                ) { Text("确定切换", color = CoralRed) }
            },
            dismissButton = {
                TextButton(onClick = { showFreshConfirm = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun StatBox(label: String, count: Int, accent: Color, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(12.dp),
    ) {
        Column(
            modifier = Modifier.padding(vertical = 10.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = accent,
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun NumericField(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    onValueChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, maxLines = 1) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = modifier,
    )
}

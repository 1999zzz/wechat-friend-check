package com.wefriendcheck.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import com.wefriendcheck.app.accessibility.ScanRuntimeBus
import com.wefriendcheck.app.data.RepositoryProvider
import com.wefriendcheck.app.data.ResultExporter
import com.wefriendcheck.app.ui.screens.DiagnosticsScreen
import com.wefriendcheck.app.ui.screens.HomeScreen
import com.wefriendcheck.app.ui.screens.ResultsScreen
import com.wefriendcheck.app.ui.theme.WeFriendCheckTheme
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repository = RepositoryProvider.get(this)

        setContent {
            WeFriendCheckTheme {
                WeFriendCheckApp(
                    onOpenAccessibilitySettings = {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    },
                    onCopyText = { label, text ->
                        val cm = getSystemService(ClipboardManager::class.java)
                        cm.setPrimaryClip(ClipData.newPlainText(label, text))
                    },
                    onWriteUri = { uri, content ->
                        contentResolver.openOutputStream(uri)?.use { stream ->
                            stream.write(content.toByteArray(Charsets.UTF_8))
                        }
                    },
                    repository = repository,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WeFriendCheckApp(
    repository: com.wefriendcheck.app.data.CheckResultRepository,
    onOpenAccessibilitySettings: () -> Unit,
    onCopyText: (String, String) -> Unit,
    onWriteUri: (android.net.Uri, String) -> Unit,
) {
    val serviceConnected by ScanRuntimeBus.serviceConnected.collectAsState()
    val overlayVisible by ScanRuntimeBus.overlayVisible.collectAsState()
    val progress by ScanRuntimeBus.progress.collectAsState()
    val logs by ScanRuntimeBus.logs.collectAsState()
    val records by repository.records.collectAsState()
    val config by repository.config.collectAsState()
    val diagnostic by repository.lastDiagnostic.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val csvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/csv"),
    ) { uri ->
        if (uri != null) {
            runCatching {
                onWriteUri(uri, ResultExporter.toCsvWithBom(records))
            }.onSuccess {
                scope.launch { snackbarHostState.showSnackbar("CSV 导出成功") }
            }.onFailure {
                scope.launch { snackbarHostState.showSnackbar("CSV 导出失败：${it.message}") }
            }
        }
    }

    val jsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) {
            runCatching {
                onWriteUri(uri, ResultExporter.toPrettyJson(records, config))
            }.onSuccess {
                scope.launch { snackbarHostState.showSnackbar("JSON 导出成功") }
            }.onFailure {
                scope.launch { snackbarHostState.showSnackbar("JSON 导出失败：${it.message}") }
            }
        }
    }

    val titles = listOf("单删检测助手", "结果清单", "页面诊断")

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = titles[selectedTab],
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Rounded.Dashboard, contentDescription = null) },
                    label = { Text("检测台") },
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Rounded.Checklist, contentDescription = null) },
                    label = { Text("结果清单") },
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Rounded.BugReport, contentDescription = null) },
                    label = { Text("页面诊断") },
                )
            }
        },
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding)) {
            when (selectedTab) {
                0 -> HomeScreen(
                    serviceConnected = serviceConnected,
                    overlayVisible = overlayVisible,
                    progress = progress,
                    records = records,
                    config = config,
                    onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                    onConfigChange = { repository.updateConfig(it) },
                    onStartScan = {
                        val started = ScanRuntimeBus.requestStartScan(config)
                        if (!started) {
                            scope.launch { snackbarHostState.showSnackbar("请先开启无障碍服务") }
                        }
                    },
                    onStopScan = { ScanRuntimeBus.requestStopScan("用户点击停止检测") },
                    onToggleDiagnosticOverlay = {
                        if (overlayVisible) {
                            ScanRuntimeBus.requestHideOverlay()
                        } else if (!ScanRuntimeBus.requestDiagnosticOverlayOnly()) {
                            scope.launch { snackbarHostState.showSnackbar("请先开启无障碍服务") }
                        } else {
                            scope.launch { snackbarHostState.showSnackbar("已开启诊断悬浮球，请切到微信点击「诊断」") }
                        }
                    },
                )

                1 -> ResultsScreen(
                    records = records,
                    onCopyAbnormal = {
                        val text = ResultExporter.toAbnormalPlainText(records)
                        onCopyText("微信单删异常名单", text)
                        scope.launch { snackbarHostState.showSnackbar("已复制异常名单到剪贴板") }
                    },
                    onExportCsv = {
                        val ts = SimpleDateFormat("yyyyMMdd_HHmm", Locale.CHINA).format(Date())
                        csvLauncher.launch("wechat_friend_check_$ts.csv")
                    },
                    onExportJson = {
                        val ts = SimpleDateFormat("yyyyMMdd_HHmm", Locale.CHINA).format(Date())
                        jsonLauncher.launch("wechat_friend_check_$ts.json")
                    },
                    onClearRecords = {
                        repository.clearAllRecords()
                        scope.launch { snackbarHostState.showSnackbar("已清空本地记录") }
                    },
                )

                2 -> DiagnosticsScreen(
                    serviceConnected = serviceConnected,
                    diagnostic = diagnostic,
                    logs = logs,
                    onShowDiagnosticOverlay = {
                        if (ScanRuntimeBus.requestDiagnosticOverlayOnly()) {
                            scope.launch { snackbarHostState.showSnackbar("已开启诊断悬浮球，请切到微信点击「诊断」") }
                        }
                    },
                    onCopyDiagnostic = { report ->
                        onCopyText("微信页面诊断报告", report)
                        scope.launch { snackbarHostState.showSnackbar("已复制诊断报告") }
                    },
                    onClearLogs = { ScanRuntimeBus.clearLogs() },
                )
            }
        }
    }
}

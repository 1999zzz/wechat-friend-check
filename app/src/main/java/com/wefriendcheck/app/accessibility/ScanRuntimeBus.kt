package com.wefriendcheck.app.accessibility

import com.wefriendcheck.app.model.ScanConfig
import com.wefriendcheck.app.model.ScanProgress
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class RuntimeLogEntry(
    val time: String,
    val message: String,
)

/**
 * Process-local bridge connecting MainActivity Compose UI and WeChatCheckAccessibilityService.
 */
object ScanRuntimeBus {
    private const val MAX_LOGS = 200

    private val _serviceConnected = MutableStateFlow(false)
    val serviceConnected: StateFlow<Boolean> = _serviceConnected.asStateFlow()

    private val _progress = MutableStateFlow(ScanProgress())
    val progress: StateFlow<ScanProgress> = _progress.asStateFlow()

    private val _overlayVisible = MutableStateFlow(false)
    val overlayVisible: StateFlow<Boolean> = _overlayVisible.asStateFlow()

    private val _logs = MutableStateFlow<List<RuntimeLogEntry>>(emptyList())
    val logs: StateFlow<List<RuntimeLogEntry>> = _logs.asStateFlow()

    @Volatile
    private var serviceHandler: ServiceCommandHandler? = null

    interface ServiceCommandHandler {
        fun startScan(config: ScanConfig)
        fun togglePauseResume()
        fun stopScan(reason: String)
        fun showDiagnosticOverlayOnly()
        fun hideOverlay()
        fun captureDiagnosticNow()
    }

    fun attachService(handler: ServiceCommandHandler) {
        serviceHandler = handler
        _serviceConnected.value = true
        appendLog("无障碍服务已连接")
    }

    fun detachService() {
        serviceHandler = null
        _serviceConnected.value = false
        _overlayVisible.value = false
        appendLog("无障碍服务已断开")
    }

    fun updateProgress(progress: ScanProgress) {
        _progress.value = progress
    }

    fun updateOverlayVisible(visible: Boolean) {
        _overlayVisible.value = visible
    }

    fun appendLog(message: String) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(Date())
        val current = _logs.value
        val updated = (current + RuntimeLogEntry(ts, message)).takeLast(MAX_LOGS)
        _logs.value = updated
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    fun requestStartScan(config: ScanConfig): Boolean {
        val handler = serviceHandler ?: return false
        handler.startScan(config)
        return true
    }

    fun requestTogglePauseResume() {
        serviceHandler?.togglePauseResume()
    }

    fun requestStopScan(reason: String = "用户已停止检测") {
        serviceHandler?.stopScan(reason)
    }

    fun requestDiagnosticOverlayOnly(): Boolean {
        val handler = serviceHandler ?: return false
        handler.showDiagnosticOverlayOnly()
        return true
    }

    fun requestHideOverlay() {
        serviceHandler?.hideOverlay()
    }

    fun requestCaptureDiagnosticNow() {
        serviceHandler?.captureDiagnosticNow()
    }
}

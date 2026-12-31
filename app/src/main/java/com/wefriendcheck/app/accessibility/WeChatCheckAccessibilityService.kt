package com.wefriendcheck.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import com.wefriendcheck.app.core.PaymentSafetyGuard
import com.wefriendcheck.app.core.ScreenDriver
import com.wefriendcheck.app.core.WeChatProbeStateMachine
import com.wefriendcheck.app.data.CheckResultRepository
import com.wefriendcheck.app.data.RepositoryProvider
import com.wefriendcheck.app.model.ScanConfig
import com.wefriendcheck.app.model.ScanLifecycleState
import com.wefriendcheck.app.model.ScanProgress
import com.wefriendcheck.app.model.ScreenRect
import com.wefriendcheck.app.model.ScreenSnapshot
import com.wefriendcheck.app.model.UiElement
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.random.Random

/**
 * AccessibilityService hosting the read-only WeChat single-deletion probe,
 * offline ML Kit Chinese OCR fallback, TYPE_ACCESSIBILITY_OVERLAY pill, and
 * volume-down hardware emergency stop.
 */
class WeChatCheckAccessibilityService :
    AccessibilityService(),
    ScreenDriver,
    ScanRuntimeBus.ServiceCommandHandler {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var repository: CheckResultRepository
    private lateinit var ocrEngine: OcrEngine
    private lateinit var perceptionEngine: ScreenPerceptionEngine
    private lateinit var overlayController: OverlayController

    private var activeMachine: WeChatProbeStateMachine? = null
    private var scanJob: Job? = null
    private var diagnosticJob: Job? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        repository = RepositoryProvider.get(this)
        ocrEngine = OcrEngine()
        perceptionEngine = ScreenPerceptionEngine(this, ocrEngine)
        overlayController = OverlayController(
            service = this,
            onTogglePause = { togglePauseResume() },
            onDiagnostic = { captureDiagnosticNow() },
            onStop = {
                if (scanJob?.isActive == true) {
                    stopScan("已通过悬浮条停止检测")
                } else {
                    hideOverlay()
                }
            },
        )
        ScanRuntimeBus.attachService(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Perception is actively pulled by the state machine and diagnostic button.
    }

    override fun onInterrupt() {
        stopScan("无障碍服务被系统中断")
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event == null) return false
        val state = ScanRuntimeBus.progress.value.lifecycle
        val isScanActive = state == ScanLifecycleState.RUNNING ||
            state == ScanLifecycleState.PAUSED_REST ||
            state == ScanLifecycleState.PAUSED_USER
        if (isScanActive &&
            event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN &&
            event.action == KeyEvent.ACTION_DOWN
        ) {
            stopScan("已通过音量下键急停")
            return true
        }
        return false
    }

    override fun onUnbind(intent: Intent?): Boolean {
        cleanup()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    private fun cleanup() {
        activeMachine?.stop("服务已退出")
        scanJob?.cancel()
        diagnosticJob?.cancel()
        if (::overlayController.isInitialized) {
            overlayController.hide()
        }
        if (::ocrEngine.isInitialized) {
            ocrEngine.close()
        }
        ScanRuntimeBus.detachService()
        serviceScope.cancel()
    }

    // region ScanRuntimeBus.ServiceCommandHandler

    override fun startScan(config: ScanConfig) {
        if (scanJob?.isActive == true) {
            ScanRuntimeBus.appendLog("已有检测任务正在运行")
            return
        }
        repository = RepositoryProvider.get(this)
        overlayController.show(diagnosticOnly = false)

        val machine = WeChatProbeStateMachine(
            driver = this,
            repository = repository,
            onProgress = { progress ->
                ScanRuntimeBus.updateProgress(progress)
                overlayController.updateProgress(progress)
            },
            onLog = { msg ->
                ScanRuntimeBus.appendLog(msg)
            },
        )
        activeMachine = machine

        scanJob = serviceScope.launch(Dispatchers.Default) {
            val endState = machine.run(config)
            if (endState == ScanLifecycleState.COMPLETED ||
                endState == ScanLifecycleState.PAUSED_BATCH_LIMIT ||
                endState == ScanLifecycleState.PAUSED_CIRCUIT_BREAKER
            ) {
                // Keep overlay briefly visible with final status so user sees the result.
                ScanRuntimeBus.appendLog("任务结束状态：${endState.label}")
            }
        }
    }

    override fun togglePauseResume() {
        val machine = activeMachine ?: return
        if (scanJob?.isActive != true) return
        if (machine.isPaused) {
            machine.resume()
        } else {
            machine.pause()
        }
    }

    override fun stopScan(reason: String) {
        activeMachine?.stop(reason)
        scanJob?.cancel()
        scanJob = null
        val prev = ScanRuntimeBus.progress.value
        val stoppedProgress = ScanProgress(
            lifecycle = ScanLifecycleState.PAUSED_USER,
            checkedInSession = prev.checkedInSession,
            sessionTarget = prev.sessionTarget,
            currentContact = "",
            statusMessage = reason,
        )
        ScanRuntimeBus.updateProgress(stoppedProgress)
        overlayController.updateProgress(stoppedProgress)
    }

    override fun showDiagnosticOverlayOnly() {
        overlayController.show(diagnosticOnly = true)
        ScanRuntimeBus.appendLog("已开启仅诊断悬浮球，切到微信任意页面后点击「诊断」")
    }

    override fun hideOverlay() {
        overlayController.hide()
    }

    override fun captureDiagnosticNow() {
        if (diagnosticJob?.isActive == true) return
        diagnosticJob = serviceScope.launch(Dispatchers.Default) {
            overlayController.setDiagnosticStatus("正在抓取页面与 OCR…")
            val snap = perceptionEngine.captureDiagnosticSnapshot(getOverlayBounds())
            RepositoryProvider.get(this@WeChatCheckAccessibilityService).saveDiagnostic(snap)
            val msg = "诊断完成：无障碍 ${snap.a11yElements.size} 项 / OCR ${snap.ocrElements.size} 项"
            ScanRuntimeBus.appendLog(msg)
            overlayController.setDiagnosticStatus("已保存诊断结果（切回App查看）")
        }
    }

    // endregion

    // region ScreenDriver implementation

    override suspend fun captureScreen(forceOcr: Boolean): ScreenSnapshot {
        return perceptionEngine.captureScreen(
            forceOcr = forceOcr,
            overlayBounds = getOverlayBounds(),
        )
    }

    override fun getOverlayBounds(): ScreenRect? {
        return if (::overlayController.isInitialized) {
            overlayController.getOverlayBoundsOnScreen()
        } else {
            null
        }
    }

    override suspend fun tap(x: Int, y: Int): Boolean {
        val jitterX = (x + Random.nextInt(-6, 7)).coerceAtLeast(1).toFloat()
        val jitterY = (y + Random.nextInt(-6, 7)).coerceAtLeast(1).toFloat()
        val path = Path().apply { moveTo(jitterX, jitterY) }
        val duration = Random.nextLong(60L, 110L)
        return dispatchGestureAsync(
            GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, duration))
                .build(),
        )
    }

    override suspend fun tapElement(element: UiElement): Boolean {
        val b = element.bounds
        if (!b.isValid) return false
        val maxOffsetX = (b.width / 6).coerceAtMost(10)
        val maxOffsetY = (b.height / 6).coerceAtMost(10)
        val tx = b.centerX + if (maxOffsetX > 0) Random.nextInt(-maxOffsetX, maxOffsetX + 1) else 0
        val ty = b.centerY + if (maxOffsetY > 0) Random.nextInt(-maxOffsetY, maxOffsetY + 1) else 0
        return tap(tx, ty)
    }

    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean {
        val path = Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            lineTo(x2.toFloat(), y2.toFloat())
        }
        return dispatchGestureAsync(
            GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(150L, 1200L)))
                .build(),
        )
    }

    override suspend fun scrollPageDown(screenWidth: Int, screenHeight: Int): Boolean {
        val w = screenWidth.coerceAtLeast(1080)
        val h = screenHeight.coerceAtLeast(2344)
        return zeroFlingDrag(
            x = w * 0.50f,
            startY = h * 0.76f,
            endY = h * 0.32f,
        )
    }

    override suspend fun scrollPageUp(screenWidth: Int, screenHeight: Int): Boolean {
        val w = screenWidth.coerceAtLeast(1080)
        val h = screenHeight.coerceAtLeast(2344)
        return zeroFlingDrag(
            x = w * 0.50f,
            startY = h * 0.32f,
            endY = h * 0.76f,
        )
    }

    /**
     * Two-stage drag that holds at the destination for 180ms before lifting so Android's
     * VelocityTracker drops to ~0 px/s, preventing inertial fling from skipping friends.
     */
    private suspend fun zeroFlingDrag(x: Float, startY: Float, endY: Float): Boolean {
        val dragPath = Path().apply {
            moveTo(x, startY)
            lineTo(x, endY)
        }
        val stage1 = GestureDescription.StrokeDescription(dragPath, 0L, 750L, true)
        val ok1 = dispatchGestureAsync(GestureDescription.Builder().addStroke(stage1).build())
        if (!ok1) return false

        val holdPath = Path().apply {
            moveTo(x, endY)
            lineTo(x, endY + 1f)
        }
        val stage2 = stage1.continueStroke(holdPath, 0L, 180L, false)
        return dispatchGestureAsync(GestureDescription.Builder().addStroke(stage2).build())
    }

    override suspend fun pressBack(): Boolean {
        return performGlobalAction(GLOBAL_ACTION_BACK)
    }

    override suspend fun launchWeChat(): Boolean {
        return runCatching {
            val intent = packageManager.getLaunchIntentForPackage(PaymentSafetyGuard.WECHAT_PACKAGE)
                ?: return false
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            startActivity(intent)
            true
        }.getOrDefault(false)
    }

    override suspend fun jumpToWeChatMain(): Boolean {
        return runCatching {
            val intent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                setClassName(PaymentSafetyGuard.WECHAT_PACKAGE, "com.tencent.mm.ui.LauncherUI")
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP,
                )
            }
            startActivity(intent)
            true
        }.getOrElse {
            launchWeChat()
        }
    }

    override suspend fun delayMs(ms: Long) {
        delay(ms)
    }

    override fun randomLong(minInclusive: Long, maxInclusive: Long): Long {
        if (maxInclusive <= minInclusive) return minInclusive
        return Random.nextLong(minInclusive, maxInclusive + 1L)
    }

    override fun nowMs(): Long = System.currentTimeMillis()

    override suspend fun saveAutoDiagnostic(reason: String) {
        runCatching {
            val snap = perceptionEngine.captureDiagnosticSnapshot(getOverlayBounds())
            RepositoryProvider.get(this@WeChatCheckAccessibilityService).saveDiagnostic(snap)
            ScanRuntimeBus.appendLog("已自动留存诊断快照：$reason（无障碍 ${snap.a11yElements.size} / OCR ${snap.ocrElements.size}）")
        }
    }

    private suspend fun dispatchGestureAsync(gesture: GestureDescription): Boolean =
        suspendCancellableCoroutine { cont ->
            val dispatched = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null,
            )
            if (!dispatched && cont.isActive) {
                cont.resume(false)
            }
        }

    // endregion
}

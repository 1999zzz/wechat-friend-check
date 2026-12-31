package com.wefriendcheck.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import com.wefriendcheck.app.core.PaymentSafetyGuard
import com.wefriendcheck.app.core.TransferResultClassifier
import com.wefriendcheck.app.model.DiagnosticSnapshot
import com.wefriendcheck.app.model.ElementSource
import com.wefriendcheck.app.model.ScreenRect
import com.wefriendcheck.app.model.ScreenSnapshot
import com.wefriendcheck.app.model.UiElement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * Combines Android Accessibility tree extraction with throttled takeScreenshot()
 * and offline ML Kit Chinese OCR fallback to handle WeChat 8.0.52+ node obfuscation.
 */
class ScreenPerceptionEngine(
    private val service: AccessibilityService,
    private val ocrEngine: OcrEngine,
) {
    private val captureMutex = Mutex()
    private var lastCaptureTimeMs = 0L

    private data class RawCaptureResult(
        val bitmap: Bitmap?,
        val errorCode: Int?,
        val secureSuspected: Boolean,
    )

    suspend fun captureScreen(
        forceOcr: Boolean,
        overlayBounds: ScreenRect?,
    ): ScreenSnapshot {
        val (width, height) = getScreenSize()
        val (pkgName, a11yElements) = extractAccessibilityTree(overlayBounds)

        val readableA11yCount = a11yElements.count {
            it.displayText.any { ch -> ch.isLetterOrDigit() || ch.code in 0x4E00..0x9FFF }
        }
        val shouldRunOcr = forceOcr ||
            (pkgName == PaymentSafetyGuard.WECHAT_PACKAGE && readableA11yCount < 3)

        if (!shouldRunOcr) {
            return ScreenSnapshot(
                packageName = pkgName,
                screenWidth = width,
                screenHeight = height,
                elements = a11yElements,
                usedOcrFallback = false,
                secureWindowDetected = false,
                screenshotErrorCode = null,
                capturedAtMs = System.currentTimeMillis(),
            )
        }

        val capture = captureBitmapThrottled()
        var ocrElements = emptyList<UiElement>()
        var secureWindow = capture.secureSuspected

        if (capture.bitmap != null) {
            try {
                if (!secureWindow && isLowerHalfMostlyBlack(capture.bitmap)) {
                    secureWindow = true
                }
                ocrElements = withContext(Dispatchers.Default) {
                    ocrEngine.recognize(capture.bitmap)
                }
            } finally {
                if (!capture.bitmap.isRecycled) {
                    capture.bitmap.recycle()
                }
            }
        }

        val filteredOcr = TransferResultClassifier.filterOutOverlay(ocrElements, overlayBounds)
        val merged = a11yElements + filteredOcr

        return ScreenSnapshot(
            packageName = pkgName,
            screenWidth = width,
            screenHeight = height,
            elements = merged,
            usedOcrFallback = true,
            secureWindowDetected = secureWindow,
            screenshotErrorCode = capture.errorCode,
            capturedAtMs = System.currentTimeMillis(),
        )
    }

    suspend fun captureDiagnosticSnapshot(overlayBounds: ScreenRect?): DiagnosticSnapshot {
        val (width, height) = getScreenSize()
        val (pkgName, a11yElements) = extractAccessibilityTree(overlayBounds)
        val capture = captureBitmapThrottled()
        var ocrElements = emptyList<UiElement>()
        var secureWindow = capture.secureSuspected

        if (capture.bitmap != null) {
            try {
                if (!secureWindow && isLowerHalfMostlyBlack(capture.bitmap)) {
                    secureWindow = true
                }
                ocrElements = withContext(Dispatchers.Default) {
                    ocrEngine.recognize(capture.bitmap)
                }
            } finally {
                if (!capture.bitmap.isRecycled) {
                    capture.bitmap.recycle()
                }
            }
        }

        val filteredOcr = TransferResultClassifier.filterOutOverlay(ocrElements, overlayBounds)
        return DiagnosticSnapshot(
            capturedAtMs = System.currentTimeMillis(),
            packageName = pkgName,
            screenWidth = width,
            screenHeight = height,
            usedOcrFallback = filteredOcr.isNotEmpty(),
            secureWindowDetected = secureWindow,
            screenshotErrorCode = capture.errorCode,
            a11yElements = a11yElements,
            ocrElements = filteredOcr,
        )
    }

    private fun extractAccessibilityTree(overlayBounds: ScreenRect?): Pair<String, List<UiElement>> {
        val collected = mutableListOf<UiElement>()
        val roots = mutableListOf<AccessibilityNodeInfo>()

        val activeRoot = service.rootInActiveWindow
        var activePackage = activeRoot?.packageName?.toString().orEmpty()
        if (activeRoot != null && activePackage != PaymentSafetyGuard.SELF_PACKAGE) {
            roots.add(activeRoot)
        }

        val windows = runCatching { service.windows }.getOrNull().orEmpty()
        for (win in windows) {
            val winRoot = win.root ?: continue
            val pkg = winRoot.packageName?.toString().orEmpty()
            if (pkg == PaymentSafetyGuard.SELF_PACKAGE) continue
            if (activePackage.isEmpty() || activePackage == PaymentSafetyGuard.SELF_PACKAGE) {
                activePackage = pkg
            }
            if (roots.none { it == winRoot }) {
                roots.add(winRoot)
            }
        }

        for (root in roots) {
            traverseNode(root, collected, depth = 0, maxDepth = 40)
        }

        val filtered = TransferResultClassifier.filterOutOverlay(collected, overlayBounds)
        return activePackage to filtered
    }

    private fun traverseNode(
        node: AccessibilityNodeInfo,
        out: MutableList<UiElement>,
        depth: Int,
        maxDepth: Int,
    ) {
        if (depth > maxDepth) return
        val pkg = node.packageName?.toString().orEmpty()
        if (pkg == PaymentSafetyGuard.SELF_PACKAGE) return

        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val rect = Rect()
        node.getBoundsInScreen(rect)

        if (text.isNotEmpty() || desc.isNotEmpty() || node.isClickable || node.isScrollable) {
            val screenRect = ScreenRect(rect.left, rect.top, rect.right, rect.bottom)
            if (screenRect.isValid) {
                out.add(
                    UiElement(
                        text = text,
                        contentDescription = desc,
                        className = node.className?.toString().orEmpty(),
                        viewId = node.viewIdResourceName.orEmpty(),
                        bounds = screenRect,
                        clickable = node.isClickable,
                        scrollable = node.isScrollable,
                        source = ElementSource.ACCESSIBILITY,
                    ),
                )
            }
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            traverseNode(child, out, depth + 1, maxDepth)
        }
    }

    private suspend fun captureBitmapThrottled(): RawCaptureResult = captureMutex.withLock {
        val now = System.currentTimeMillis()
        val waitMs = MIN_SCREENSHOT_INTERVAL_MS - (now - lastCaptureTimeMs)
        if (waitMs > 0L) {
            delay(waitMs)
        }

        var result = takeScreenshotOnce()
        lastCaptureTimeMs = System.currentTimeMillis()

        if (result.errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
            delay(MIN_SCREENSHOT_INTERVAL_MS)
            result = takeScreenshotOnce()
            lastCaptureTimeMs = System.currentTimeMillis()
        }
        result
    }

    private suspend fun takeScreenshotOnce(): RawCaptureResult =
        suspendCancellableCoroutine { cont ->
            try {
                service.takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    service.mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshot: ScreenshotResult) {
                            val hardwareBuffer = screenshot.hardwareBuffer
                            val colorSpace = screenshot.colorSpace
                            val bitmap = try {
                                val hwBitmap = Bitmap.wrapHardwareBuffer(hardwareBuffer, colorSpace)
                                val soft = hwBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                                hwBitmap?.recycle()
                                soft
                            } catch (_: Throwable) {
                                null
                            } finally {
                                hardwareBuffer.close()
                            }
                            if (cont.isActive) {
                                cont.resume(
                                    RawCaptureResult(
                                        bitmap = bitmap,
                                        errorCode = null,
                                        secureSuspected = bitmap == null,
                                    ),
                                )
                            } else {
                                bitmap?.recycle()
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            // Error code 4 = ERROR_TAKE_SCREENSHOT_SECURE_WINDOW on API 30+ (hidden constant in older stubs).
                            val secureSuspected = errorCode == ERROR_SECURE_WINDOW_CODE
                            if (cont.isActive) {
                                cont.resume(
                                    RawCaptureResult(
                                        bitmap = null,
                                        errorCode = errorCode,
                                        secureSuspected = secureSuspected,
                                    ),
                                )
                            }
                        }
                    },
                )
            } catch (_: Throwable) {
                if (cont.isActive) {
                    cont.resume(RawCaptureResult(bitmap = null, errorCode = -1, secureSuspected = false))
                }
            }
        }

    /**
     * Some Android devices return an all-black frame instead of a failure callback when
     * FLAG_SECURE covers the payment password sheet in the lower half of the display.
     */
    private fun isLowerHalfMostlyBlack(bitmap: Bitmap): Boolean {
        if (bitmap.width < 10 || bitmap.height < 10) return false
        var sampled = 0
        var blackCount = 0
        val startY = bitmap.height / 2
        val stepX = (bitmap.width / 12).coerceAtLeast(1)
        val stepY = (bitmap.height / 20).coerceAtLeast(1)
        var y = startY
        while (y < bitmap.height) {
            var x = 0
            while (x < bitmap.width) {
                val pixel = bitmap.getPixel(x, y)
                val lum = (Color.red(pixel) + Color.green(pixel) + Color.blue(pixel)) / 3
                if (lum < 6) blackCount++
                sampled++
                x += stepX
            }
            y += stepY
        }
        return sampled > 0 && blackCount.toFloat() / sampled.toFloat() > 0.96f
    }

    private fun getScreenSize(): Pair<Int, Int> {
        val wm = service.getSystemService(WindowManager::class.java)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            @Suppress("DEPRECATION")
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
    }

    companion object {
        private const val MIN_SCREENSHOT_INTERVAL_MS = 1100L
        private const val ERROR_SECURE_WINDOW_CODE = 4
    }
}

package com.wefriendcheck.app.core

import com.wefriendcheck.app.model.ScreenRect
import com.wefriendcheck.app.model.ScreenSnapshot
import com.wefriendcheck.app.model.UiElement

/**
 * Abstraction over Android AccessibilityService + OCR so the probe state machine
 * is completely unit-testable on the JVM with a fake driver.
 */
interface ScreenDriver {
    suspend fun captureScreen(forceOcr: Boolean = false): ScreenSnapshot
    fun getOverlayBounds(): ScreenRect?
    suspend fun tap(x: Int, y: Int): Boolean
    suspend fun tapElement(element: UiElement): Boolean
    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean
    suspend fun pressBack(): Boolean
    suspend fun launchWeChat(): Boolean
    suspend fun delayMs(ms: Long)
    fun randomLong(minInclusive: Long, maxInclusive: Long): Long
    fun nowMs(): Long
    suspend fun saveAutoDiagnostic(reason: String) {}
}

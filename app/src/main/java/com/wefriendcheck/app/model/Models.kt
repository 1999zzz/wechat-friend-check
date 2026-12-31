package com.wefriendcheck.app.model

import kotlinx.serialization.Serializable
import kotlin.math.max
import kotlin.math.min

/**
 * Pure Kotlin rectangle representation so core logic stays testable on the JVM.
 */
@Serializable
data class ScreenRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Int get() = left + width / 2
    val centerY: Int get() = top + height / 2
    val isValid: Boolean get() = right > left && bottom > top

    fun area(): Long = width.toLong() * height.toLong()

    fun overlaps(other: ScreenRect, minOverlapRatio: Float = 0.35f): Boolean {
        if (!isValid || !other.isValid) return false
        val intersectLeft = max(left, other.left)
        val intersectTop = max(top, other.top)
        val intersectRight = min(right, other.right)
        val intersectBottom = min(bottom, other.bottom)
        if (intersectRight <= intersectLeft || intersectBottom <= intersectTop) return false

        val intersectArea =
            (intersectRight - intersectLeft).toLong() * (intersectBottom - intersectTop).toLong()
        val selfArea = area()
        if (selfArea <= 0L) return false
        return intersectArea.toFloat() / selfArea.toFloat() >= minOverlapRatio
    }

    fun contains(x: Int, y: Int): Boolean = x in left..right && y in top..bottom
}

@Serializable
enum class ElementSource(val label: String) {
    ACCESSIBILITY("无障碍"),
    OCR("OCR"),
}

@Serializable
data class UiElement(
    val text: String,
    val contentDescription: String = "",
    val className: String = "",
    val viewId: String = "",
    val bounds: ScreenRect,
    val clickable: Boolean = false,
    val scrollable: Boolean = false,
    val source: ElementSource = ElementSource.ACCESSIBILITY,
) {
    val displayText: String
        get() = text.ifBlank { contentDescription }.trim()
}

data class ScreenSnapshot(
    val packageName: String,
    val screenWidth: Int,
    val screenHeight: Int,
    val elements: List<UiElement>,
    val usedOcrFallback: Boolean = false,
    val secureWindowDetected: Boolean = false,
    val screenshotErrorCode: Int? = null,
    val capturedAtMs: Long = 0L,
)

@Serializable
enum class FriendStatus(val label: String, val isAbnormal: Boolean) {
    NORMAL("正常好友", false),
    DELETED("已被单删", true),
    BLOCKED("已被拉黑", true),
    ACCOUNT_ABNORMAL("对方账号异常", true),
    UNVERIFIED_OR_CANNOT_RECEIVE("对方未实名/无法收款", true),
    UNKNOWN("未判定/超时", true),
    RATE_LIMITED("触发风控熔断", false),
}

@Serializable
enum class ScanMode(val label: String, val description: String) {
    RESUME("续检未测", "自动跳过已完成检测的好友"),
    RETRY_UNKNOWN("仅重测未判定", "仅重新检测上次未判定或超时的好友"),
    FRESH("重新全扫", "清空记录后从头全量检测"),
}

@Serializable
enum class ScanLifecycleState(val label: String) {
    IDLE("待机中"),
    RUNNING("检测中"),
    PAUSED_USER("已暂停"),
    PAUSED_REST("批次休眠中"),
    PAUSED_BATCH_LIMIT("已达本次上限"),
    PAUSED_CIRCUIT_BREAKER("已安全熔断"),
    COMPLETED("检测完成"),
}

@Serializable
data class ScanConfig(
    val minDelayMs: Long = 3000L,
    val maxDelayMs: Long = 6000L,
    val restEveryCount: Int = 50,
    val restDurationSec: Int = 30,
    val batchLimit: Int = 200,
    val dryRunEnabled: Boolean = true,
    val dryRunLimit: Int = 3,
    val whitelistRaw: String = "",
    val scanMode: ScanMode = ScanMode.RESUME,
) {
    fun effectiveBatchLimit(): Int = if (dryRunEnabled) {
        dryRunLimit.coerceAtLeast(1)
    } else {
        batchLimit.coerceAtLeast(1)
    }

    fun sanitizedMinDelayMs(): Long = minDelayMs.coerceAtLeast(1000L)

    fun sanitizedMaxDelayMs(): Long = maxDelayMs.coerceAtLeast(sanitizedMinDelayMs())

    fun whitelistKeywords(): List<String> = whitelistRaw
        .split('\n', ',', '，', ';', '；')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
}

@Serializable
data class FriendCheckRecord(
    val key: String,
    val displayName: String,
    val wechatId: String = "",
    val status: FriendStatus,
    val matchedHint: String = "",
    val source: ElementSource = ElementSource.ACCESSIBILITY,
    val checkedAtMs: Long = 0L,
)

@Serializable
data class DiagnosticSnapshot(
    val capturedAtMs: Long,
    val packageName: String,
    val screenWidth: Int,
    val screenHeight: Int,
    val usedOcrFallback: Boolean,
    val secureWindowDetected: Boolean,
    val screenshotErrorCode: Int?,
    val a11yElements: List<UiElement>,
    val ocrElements: List<UiElement>,
)

@Serializable
data class PersistedState(
    val records: List<FriendCheckRecord> = emptyList(),
    val config: ScanConfig = ScanConfig(),
    val lastDiagnostic: DiagnosticSnapshot? = null,
)

data class ScanProgress(
    val lifecycle: ScanLifecycleState = ScanLifecycleState.IDLE,
    val checkedInSession: Int = 0,
    val sessionTarget: Int = 3,
    val currentContact: String = "",
    val statusMessage: String = "待机中",
    val restRemainingSec: Int = 0,
    val circuitBreakerReason: String = "",
)

@Serializable
data class ExportPayload(
    val exportedAt: String,
    val totalCount: Int,
    val summary: Map<String, Int>,
    val config: ScanConfig,
    val records: List<FriendCheckRecord>,
)

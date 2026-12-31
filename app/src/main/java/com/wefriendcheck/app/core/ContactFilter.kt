package com.wefriendcheck.app.core

import com.wefriendcheck.app.data.CheckResultRepository
import com.wefriendcheck.app.model.FriendCheckRecord
import com.wefriendcheck.app.model.FriendStatus
import com.wefriendcheck.app.model.ScanMode
import com.wefriendcheck.app.model.ScreenRect
import com.wefriendcheck.app.model.ScreenSnapshot
import com.wefriendcheck.app.model.UiElement
import kotlin.math.abs
import kotlin.math.min

data class ContactsPageParseResult(
    val contacts: List<UiElement>,
    val footerVisible: Boolean,
    val systemAreaBottomY: Int,
)

/**
 * Filters WeChat system rows, whitelisted contacts, enterprise profiles, and resume checkpoints.
 * v1.2.0 adds 3-layer Contacts-page extraction calibrated against real ColorOS OCR coordinates:
 * - fuzzy system keyword matching (handles OCR misreads like "o新的朋友" / "仅聊天的加")
 * - top system area Y cutoff + friend name column X band (excludes avatars, letters, index bar)
 * - fuzzy Levenshtein/prefix name comparison so minor OCR drift never double-probes the same friend
 */
object ContactFilter {
    private val systemExactNames = setOf(
        "新的朋友",
        "仅聊天的朋友",
        "群聊",
        "标签",
        "公众号",
        "服务号",
        "企业微信联系人",
        "微信团队",
        "文件传输助手",
        "搜索",
        "通讯录",
        "微信",
        "发现",
        "我",
        "星标朋友",
        "我的企业",
        "我的企业及企业联系人",
    )

    private val systemFuzzyKeywords = listOf(
        "新的朋友",
        "仅聊天",
        "群聊",
        "标签",
        "公众号",
        "服务号",
        "我的企业",
        "企业微信",
        "微信团队",
        "文件传输助手",
        "星标朋友",
    )

    private val topSystemCutoffKeywords = listOf(
        "新的朋友",
        "仅聊天",
        "群聊",
        "标签",
        "公众号",
        "服务号",
        "我的企业",
        "企业微信",
    )

    private val sectionHeaderRegex = Regex("^[A-Za-z#↑☆|个]{1,2}$")
    private val footerCountRegex = Regex("^\\d+\\s*[位个]\\s*(朋友|联系人)$")
    private val timestampRegex = Regex("^\\d{1,2}:\\d{2}$")
    private val wechatIdRegex = Regex("微信号[：:]\\s*([A-Za-z0-9_\\-]+)")

    fun isFooterCountText(text: String): Boolean {
        return footerCountRegex.matches(text.trim())
    }

    fun isSystemOrNonContact(displayName: String): Boolean {
        val trimmed = displayName.trim()
        if (trimmed.isEmpty()) return true
        if (trimmed in systemExactNames) return true
        if (sectionHeaderRegex.matches(trimmed)) return true
        if (footerCountRegex.matches(trimmed)) return true
        if (timestampRegex.matches(trimmed)) return true
        if (systemFuzzyKeywords.any { trimmed.contains(it) }) return true
        if (trimmed.startsWith("添加") && trimmed.length <= 6) return true
        return false
    }

    fun extractContactsFromSnapshot(
        snapshot: ScreenSnapshot,
        overlayBounds: ScreenRect? = null,
    ): ContactsPageParseResult {
        val w = snapshot.screenWidth.coerceAtLeast(1080)
        val h = snapshot.screenHeight.coerceAtLeast(2344)
        val clean = TransferResultClassifier.filterOutOverlay(snapshot.elements, overlayBounds)
            .filter { it.bounds.isValid && it.displayText.isNotBlank() }

        val footerVisible = clean.any { isFooterCountText(it.displayText) }

        val systemAreaLimitY = (h * 0.78f).toInt()
        val systemAreaBottomY = clean
            .filter { el ->
                el.bounds.centerY < systemAreaLimitY &&
                    topSystemCutoffKeywords.any { kw -> el.displayText.contains(kw) }
            }
            .maxOfOrNull { it.bounds.bottom }
            ?: 0

        val minLeft = (w * 0.135f).toInt()
        val maxLeft = (w * 0.32f).toInt()
        val maxRight = (w * 0.94f).toInt()
        val minTopY = maxOf((h * 0.12f).toInt(), systemAreaBottomY + 15)
        val maxBottomY = (h * 0.90f).toInt()

        val rawCandidates = clean
            .filter { el ->
                val text = el.displayText.trim()
                el.bounds.left in minLeft..maxLeft &&
                    el.bounds.right < maxRight &&
                    el.bounds.width >= 30 &&
                    el.bounds.centerY in minTopY..maxBottomY &&
                    !isSystemOrNonContact(text) &&
                    !text.startsWith("微信号")
            }
            .sortedBy { it.bounds.centerY }

        // Deduplicate elements on the same horizontal row, keeping the wider text element.
        val deduped = mutableListOf<UiElement>()
        for (el in rawCandidates) {
            val prev = deduped.lastOrNull()
            if (prev != null && abs(prev.bounds.centerY - el.bounds.centerY) < 55) {
                if (el.bounds.width > prev.bounds.width) {
                    deduped[deduped.lastIndex] = el
                }
            } else {
                deduped.add(el)
            }
        }

        return ContactsPageParseResult(
            contacts = deduped,
            footerVisible = footerVisible,
            systemAreaBottomY = systemAreaBottomY,
        )
    }

    fun normalizeNameForCompare(name: String): String = name
        .lowercase()
        .replace(Regex("[\\s·•・.,，。_\\-()（）]+"), "")

    fun isSameFriendName(a: String, b: String): Boolean {
        val na = normalizeNameForCompare(a)
        val nb = normalizeNameForCompare(b)
        if (na.isEmpty() || nb.isEmpty()) return false
        if (na == nb) return true

        val shorter = if (na.length <= nb.length) na else nb
        val longer = if (na.length <= nb.length) nb else na
        if (shorter.length >= 8 && longer.startsWith(shorter) && longer.length - shorter.length >= 3) {
            return true
        }

        // Never merge names whose digit sequences differ (e.g. "好友1" vs "好友2", or different phone numbers).
        val digitsA = na.filter { it.isDigit() }
        val digitsB = nb.filter { it.isDigit() }
        if (digitsA != digitsB && digitsA.isNotEmpty() && digitsB.isNotEmpty()) {
            return false
        }

        // Normalize common OCR visual confusions (e.g. "rn" <-> "m") on longer strings.
        val ocrA = na.replace("rn", "m")
        val ocrB = nb.replace("rn", "m")
        if (ocrA == ocrB && min(na.length, nb.length) >= 4) return true
        if (min(na.length, nb.length) >= 7 && levenshteinDistance(na, nb) <= 1) return true
        return false
    }

    fun isWhitelisted(
        displayName: String,
        wechatId: String,
        keywords: List<String>,
    ): Boolean {
        if (keywords.isEmpty()) return false
        val nameLower = displayName.lowercase()
        val idLower = wechatId.lowercase()
        return keywords.any { raw ->
            val kw = raw.trim().lowercase()
            kw.isNotEmpty() && (nameLower.contains(kw) || (idLower.isNotEmpty() && idLower.contains(kw)))
        }
    }

    fun isEnterpriseProfile(elements: List<UiElement>): Boolean {
        return elements.any { el ->
            val t = el.displayText
            t.contains("@企业微信") ||
                t == "企业信息" ||
                t == "添加到通讯录" ||
                t.contains("由企业微信提供")
        }
    }

    fun extractWeChatId(elements: List<UiElement>): String {
        for (el in elements) {
            val match = wechatIdRegex.find(el.displayText.replace(" ", ""))
            if (match != null) {
                return match.groupValues[1].trim()
            }
        }
        return ""
    }

    fun shouldSkipOnList(
        displayName: String,
        existingRecords: List<FriendCheckRecord>,
        mode: ScanMode,
        whitelist: List<String>,
        sessionVisitedNames: Set<String>,
    ): Boolean {
        val trimmed = displayName.trim()
        if (isSystemOrNonContact(trimmed)) return true
        if (sessionVisitedNames.any { isSameFriendName(it, trimmed) }) return true
        if (isWhitelisted(trimmed, "", whitelist)) return true

        val matches = existingRecords.filter { isSameFriendName(it.displayName, trimmed) }
        return when (mode) {
            ScanMode.FRESH -> false
            ScanMode.RESUME -> {
                matches.size == 1 &&
                    matches.first().status != FriendStatus.UNKNOWN &&
                    matches.first().status != FriendStatus.RATE_LIMITED
            }
            ScanMode.RETRY_UNKNOWN -> {
                matches.none { it.status == FriendStatus.UNKNOWN }
            }
        }
    }

    fun shouldSkipOnProfile(
        displayName: String,
        wechatId: String,
        existingRecords: List<FriendCheckRecord>,
        mode: ScanMode,
        whitelist: List<String>,
    ): Boolean {
        if (isWhitelisted(displayName, wechatId, whitelist)) return true
        val key = CheckResultRepository.computeRecordKey(displayName, wechatId)
        val existing = existingRecords.firstOrNull { it.key == key }
            ?: if (wechatId.isNotBlank()) {
                val nameMatches = existingRecords.filter {
                    isSameFriendName(it.displayName, displayName) && it.wechatId.isBlank()
                }
                if (nameMatches.size == 1) nameMatches.first() else null
            } else {
                null
            }

        return when (mode) {
            ScanMode.FRESH -> false
            ScanMode.RESUME -> {
                existing != null &&
                    existing.status != FriendStatus.UNKNOWN &&
                    existing.status != FriendStatus.RATE_LIMITED
            }
            ScanMode.RETRY_UNKNOWN -> {
                existing == null || existing.status != FriendStatus.UNKNOWN
            }
        }
    }

    private fun levenshteinDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        val prev = IntArray(b.length + 1) { it }
        val curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = min(
                    min(curr[j - 1] + 1, prev[j] + 1),
                    prev[j - 1] + cost,
                )
            }
            curr.copyInto(prev)
        }
        return prev[b.length]
    }
}

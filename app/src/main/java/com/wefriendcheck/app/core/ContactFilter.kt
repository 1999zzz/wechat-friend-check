package com.wefriendcheck.app.core

import com.wefriendcheck.app.data.CheckResultRepository
import com.wefriendcheck.app.model.FriendCheckRecord
import com.wefriendcheck.app.model.FriendStatus
import com.wefriendcheck.app.model.ScanMode
import com.wefriendcheck.app.model.UiElement

/**
 * Filters WeChat system rows, whitelisted contacts, enterprise profiles, and resume checkpoints.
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

    private val sectionHeaderRegex = Regex("^[A-Za-z#↑☆]$")
    private val footerCountRegex = Regex("^\\d+\\s*[位个]\\s*(朋友|联系人)$")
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
        if (trimmed.startsWith("添加") && trimmed.length <= 6) return true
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
        if (trimmed in sessionVisitedNames) return true
        if (isWhitelisted(trimmed, "", whitelist)) return true

        val matches = existingRecords.filter { it.displayName.trim() == trimmed }
        return when (mode) {
            ScanMode.FRESH -> false
            ScanMode.RESUME -> {
                // Only fast-skip when there is a single unique record with a finalized status.
                matches.size == 1 &&
                    matches.first().status != FriendStatus.UNKNOWN &&
                    matches.first().status != FriendStatus.RATE_LIMITED
            }
            ScanMode.RETRY_UNKNOWN -> {
                // Skip unless at least one record with this display name is UNKNOWN.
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
                    it.displayName.trim() == displayName.trim() && it.wechatId.isBlank()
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
}

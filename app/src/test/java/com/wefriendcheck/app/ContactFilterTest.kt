package com.wefriendcheck.app

import com.wefriendcheck.app.core.ContactFilter
import com.wefriendcheck.app.model.FriendCheckRecord
import com.wefriendcheck.app.model.FriendStatus
import com.wefriendcheck.app.model.ScanMode
import com.wefriendcheck.app.model.ScreenRect
import com.wefriendcheck.app.model.UiElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactFilterTest {

    private fun record(
        name: String,
        wxid: String,
        status: FriendStatus,
    ) = FriendCheckRecord(
        key = if (wxid.isNotBlank()) "wxid::$wxid" else "name::$name",
        displayName = name,
        wechatId = wxid,
        status = status,
    )

    @Test
    fun filtersSystemRowsHeadersAndFooterCounts() {
        assertTrue(ContactFilter.isSystemOrNonContact("新的朋友"))
        assertTrue(ContactFilter.isSystemOrNonContact("群聊"))
        assertTrue(ContactFilter.isSystemOrNonContact("企业微信联系人"))
        assertTrue(ContactFilter.isSystemOrNonContact("文件传输助手"))
        assertTrue(ContactFilter.isSystemOrNonContact("A"))
        assertTrue(ContactFilter.isSystemOrNonContact("#"))
        assertTrue(ContactFilter.isSystemOrNonContact("428位朋友"))
        assertTrue(ContactFilter.isFooterCountText("428 位朋友"))
        assertFalse(ContactFilter.isSystemOrNonContact("张三"))
    }

    @Test
    fun extractsWeChatIdAndDetectsEnterpriseProfile() {
        val els = listOf(
            UiElement(text = "张三", bounds = ScreenRect(0, 0, 100, 50)),
            UiElement(text = "微信号：zhang_san-01", bounds = ScreenRect(0, 60, 300, 100)),
        )
        assertEquals("zhang_san-01", ContactFilter.extractWeChatId(els))
        assertFalse(ContactFilter.isEnterpriseProfile(els))

        val ent = els + UiElement(text = "@企业微信", bounds = ScreenRect(0, 110, 200, 150))
        assertTrue(ContactFilter.isEnterpriseProfile(ent))
    }

    @Test
    fun handlesWhitelistMatching() {
        val whitelist = listOf("家人", "vip")
        assertTrue(ContactFilter.isWhitelisted("家人-妈妈", "", whitelist))
        assertTrue(ContactFilter.isWhitelisted("小王", "VIP_888", whitelist))
        assertFalse(ContactFilter.isWhitelisted("普通同学", "classmate123", whitelist))
    }

    @Test
    fun resumeModeSkipsUniqueDoneAndChecksDuplicatesOnProfile() {
        val existing = listOf(
            record("李四", "lisi_01", FriendStatus.NORMAL),
            record("王五", "wangwu_1", FriendStatus.NORMAL),
            record("王五", "wangwu_2", FriendStatus.UNKNOWN),
        )
        // Unique finalized record skipped on list
        assertTrue(
            ContactFilter.shouldSkipOnList("李四", existing, ScanMode.RESUME, emptyList(), emptySet()),
        )
        // Duplicate display name must NOT be skipped on list
        assertFalse(
            ContactFilter.shouldSkipOnList("王五", existing, ScanMode.RESUME, emptyList(), emptySet()),
        )
        // On profile, wangwu_1 is skipped, wangwu_2 is re-checked
        assertTrue(ContactFilter.shouldSkipOnProfile("王五", "wangwu_1", existing, ScanMode.RESUME, emptyList()))
        assertFalse(ContactFilter.shouldSkipOnProfile("王五", "wangwu_2", existing, ScanMode.RESUME, emptyList()))
    }

    @Test
    fun retryUnknownAndFreshModesBehaveCorrectly() {
        val existing = listOf(
            record("正常人", "ok_id", FriendStatus.NORMAL),
            record("超时人", "unk_id", FriendStatus.UNKNOWN),
        )
        assertTrue(ContactFilter.shouldSkipOnList("正常人", existing, ScanMode.RETRY_UNKNOWN, emptyList(), emptySet()))
        assertFalse(ContactFilter.shouldSkipOnList("超时人", existing, ScanMode.RETRY_UNKNOWN, emptyList(), emptySet()))
        assertTrue(ContactFilter.shouldSkipOnList("未测新好友", existing, ScanMode.RETRY_UNKNOWN, emptyList(), emptySet()))

        assertFalse(ContactFilter.shouldSkipOnList("正常人", existing, ScanMode.FRESH, emptyList(), emptySet()))
        assertFalse(ContactFilter.shouldSkipOnProfile("正常人", "ok_id", existing, ScanMode.FRESH, emptyList()))
    }
}

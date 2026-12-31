package com.wefriendcheck.app

import com.wefriendcheck.app.core.ContactFilter
import com.wefriendcheck.app.model.ElementSource
import com.wefriendcheck.app.model.ScreenRect
import com.wefriendcheck.app.model.ScreenSnapshot
import com.wefriendcheck.app.model.UiElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pixel-exact regression test built directly from the user's real ColorOS 1080x2344
 * WeChat Contacts offline OCR diagnostic snapshot (2027-01-01 00:01:48).
 */
class RealDeviceContactsSnapshotTest {

    private fun ocr(l: Int, t: Int, r: Int, b: Int, text: String) = UiElement(
        text = text,
        bounds = ScreenRect(l, t, r, b),
        source = ElementSource.OCR,
    )

    private val snapshot = ScreenSnapshot(
        packageName = "com.tencent.mm",
        screenWidth = 1080,
        screenHeight = 2344,
        usedOcrFallback = true,
        elements = listOf(
            ocr(70, 55, 153, 84, "00:01"),
            ocr(42, 1379, 60, 1400, "A"),
            ocr(65, 282, 356, 342, "o新的朋友"),
            ocr(58, 1654, 123, 1672, "(岭南"),
            ocr(88, 2240, 173, 2276, "微信"),
            ocr(189, 584, 272, 627, "群聊"),
            ocr(190, 439, 440, 482, "仅聊天的加"),
            ocr(189, 732, 270, 772, "标签"),
            ocr(44, 1146, 340, 1174, "我的企业及企业联系人"),
            ocr(192, 879, 313, 917, "公众号"),
            ocr(191, 1024, 314, 1064, "服务号"),
            ocr(457, 155, 606, 196, "通讯录"),
            ocr(191, 1254, 486, 1293, "企业微信联系人"),
            ocr(187, 1630, 442, 1669, "A忆岭南·马超"),
            ocr(188, 2013, 256, 2044, "Cee"),
            ocr(187, 1483, 886, 1523, "A0澳腾港澳劳务*王小姐18607569853"),
            ocr(186, 1860, 496, 1906, "Carsystem_Wing"),
            ocr(362, 2244, 448, 2271, "通讯录"),
            ocr(648, 2243, 704, 2271, "发现"),
            ocr(932, 2244, 958, 2271, "我"),
            ocr(1040, 625, 1059, 650, "|个"),
            ocr(1040, 675, 1060, 693, "☆"),
            ocr(1040, 721, 1059, 742, "A"),
            ocr(1043, 815, 1059, 836, "C"),
            ocr(1042, 861, 1057, 881, "D"),
            ocr(1043, 907, 1057, 928, "E"),
            ocr(1041, 1000, 1059, 1020, "G"),
            ocr(1044, 1139, 1055, 1159, "J"),
            ocr(1043, 1186, 1058, 1206, "K"),
            ocr(1044, 1232, 1057, 1253, "L"),
            ocr(1040, 1279, 1059, 1300, "M"),
            ocr(1042, 1325, 1059, 1344, "N"),
            ocr(1043, 1418, 1055, 1436, "P"),
            ocr(1043, 1511, 1058, 1532, "R"),
            ocr(1044, 1557, 1057, 1578, "S"),
            ocr(1042, 1603, 1058, 1624, "T"),
            ocr(1039, 1743, 1060, 1762, "W"),
            ocr(1043, 1789, 1059, 1809, "X"),
            ocr(1042, 1882, 1057, 1903, "Z"),
        ),
    )

    @Test
    fun extractsExactlyFourRealFriendsInTopToBottomOrder() {
        val result = ContactFilter.extractContactsFromSnapshot(snapshot)
        assertEquals(1293, result.systemAreaBottomY)
        assertFalse(result.footerVisible)
        assertEquals(
            listOf(
                "A0澳腾港澳劳务*王小姐18607569853",
                "A忆岭南·马超",
                "Carsystem_Wing",
                "Cee",
            ),
            result.contacts.map { it.displayText },
        )
    }

    @Test
    fun fuzzyMatchesMinorOcrDriftOnFriendNames() {
        assertTrue(ContactFilter.isSameFriendName("A忆岭南·马超", "A忆岭南•马超"))
        assertTrue(ContactFilter.isSameFriendName("Carsystem_Wing", "Carsystern_Wing"))
        assertTrue(ContactFilter.isSameFriendName("A0澳腾港澳劳务*王小姐18607569853", "A0澳腾港澳劳务*王小姐"))
        assertFalse(ContactFilter.isSameFriendName("Cee", "Lee"))
        assertFalse(ContactFilter.isSameFriendName("A忆岭南·马超", "Carsystem_Wing"))
        assertFalse(ContactFilter.isSameFriendName("真实好友1", "真实好友2"))
    }
}

package com.wefriendcheck.app

import com.wefriendcheck.app.core.ScreenDriver
import com.wefriendcheck.app.core.WeChatProbeStateMachine
import com.wefriendcheck.app.data.CheckResultRepository
import com.wefriendcheck.app.model.ElementSource
import com.wefriendcheck.app.model.FriendStatus
import com.wefriendcheck.app.model.ScanConfig
import com.wefriendcheck.app.model.ScanLifecycleState
import com.wefriendcheck.app.model.ScanMode
import com.wefriendcheck.app.model.ScreenRect
import com.wefriendcheck.app.model.ScreenSnapshot
import com.wefriendcheck.app.model.UiElement
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WeChatProbeStateMachineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeWeChatDriver(
        private val pages: List<List<FakeContact>>,
        private val obfuscateMainScreenA11y: Boolean = false,
    ) : ScreenDriver {
        data class FakeContact(
            val name: String,
            val wxid: String,
            val realNameMask: String? = null,
            val slowLoadMaskOnSecondCheck: String? = null,
            val rateLimited: Boolean = false,
        )

        enum class Screen { LAUNCHER, CHATS_MAIN, CONTACTS, PROFILE, CHAT, CHAT_PANEL, TRANSFER }

        var screen = Screen.CONTACTS
        var pageIndex = 0
        var activeContact: FakeContact? = null
        var transferCaptureCount = 0
        var currentTime = 1_700_000_000_000L
        var backPressedOnMain = false
        val autoDiagnostics = mutableListOf<String>()

        override suspend fun launchWeChat(): Boolean {
            screen = Screen.CONTACTS
            return true
        }

        override fun getOverlayBounds(): ScreenRect = ScreenRect(760, 100, 1060, 240)

        override suspend fun saveAutoDiagnostic(reason: String) {
            autoDiagnostics.add(reason)
        }

        override suspend fun captureScreen(forceOcr: Boolean): ScreenSnapshot {
            val w = 1080
            val h = 2344
            if (screen == Screen.LAUNCHER) {
                return ScreenSnapshot("com.android.launcher", w, h, emptyList(), usedOcrFallback = forceOcr)
            }
            if (obfuscateMainScreenA11y && !forceOcr && (screen == Screen.CHATS_MAIN || screen == Screen.CONTACTS)) {
                // Simulate WeChat 8.0.52+ hiding A11y nodes completely on main screens
                return ScreenSnapshot("com.tencent.mm", w, h, emptyList(), usedOcrFallback = false)
            }

            val src = if (forceOcr) ElementSource.OCR else ElementSource.ACCESSIBILITY
            val elements = when (screen) {
                Screen.CHATS_MAIN -> listOf(
                    UiElement(text = "微信", bounds = ScreenRect(40, 80, 200, 150), source = src),
                    UiElement(text = "微信", bounds = ScreenRect(60, 2180, 190, 2260), source = src),
                    UiElement(text = "通讯录", bounds = ScreenRect(330, 2180, 480, 2260), source = src),
                    UiElement(text = "发现", bounds = ScreenRect(630, 2180, 740, 2260), source = src),
                )

                Screen.CONTACTS -> {
                    val rows = pages.getOrElse(pageIndex) { emptyList() }.mapIndexed { idx, c ->
                        UiElement(
                            text = c.name,
                            bounds = ScreenRect(120, 420 + idx * 180, 680, 520 + idx * 180),
                            clickable = true,
                            source = src,
                        )
                    }
                    val list = mutableListOf(
                        UiElement(text = "通讯录", bounds = ScreenRect(40, 80, 300, 160), source = src),
                        UiElement(text = "微信", bounds = ScreenRect(60, 2180, 190, 2260), source = src),
                        UiElement(text = "通讯录", bounds = ScreenRect(330, 2180, 480, 2260), source = src),
                        UiElement(text = "发现", bounds = ScreenRect(630, 2180, 740, 2260), source = src),
                    )
                    list.addAll(rows)
                    if (pageIndex == pages.lastIndex) {
                        val total = pages.sumOf { it.size }
                        list.add(UiElement(text = "${total}位朋友", bounds = ScreenRect(300, 1920, 780, 2010), source = src))
                    }
                    list
                }

                Screen.PROFILE -> {
                    val c = activeContact!!
                    listOf(
                        UiElement(text = c.name, bounds = ScreenRect(200, 300, 600, 380), source = src),
                        UiElement(text = "微信号：${c.wxid}", bounds = ScreenRect(200, 400, 700, 460), source = src),
                        UiElement(text = "发消息", bounds = ScreenRect(300, 1200, 780, 1320), clickable = true, source = src),
                    )
                }

                Screen.CHAT -> listOf(
                    UiElement(
                        text = "",
                        contentDescription = "更多功能按钮，已折叠",
                        bounds = ScreenRect(940, 2180, 1060, 2320),
                        clickable = true,
                        source = src,
                    ),
                )

                Screen.CHAT_PANEL -> listOf(
                    UiElement(text = "转账", bounds = ScreenRect(540, 1800, 760, 1960), clickable = true, source = src),
                )

                Screen.TRANSFER -> {
                    val c = activeContact!!
                    transferCaptureCount++
                    if (c.rateLimited) {
                        listOf(UiElement(text = "操作频繁，请稍后再试", bounds = ScreenRect(120, 900, 960, 1060), source = src))
                    } else {
                        val mask = c.realNameMask
                            ?: if (transferCaptureCount >= 2) c.slowLoadMaskOnSecondCheck else null
                        val header = if (mask != null) "转账给 ${c.name} $mask" else "转账给 ${c.name}"
                        listOf(
                            UiElement(text = header, bounds = ScreenRect(100, 260, 880, 340), source = src),
                            UiElement(text = "转账金额", bounds = ScreenRect(100, 600, 380, 680), source = src),
                        )
                    }
                }

                Screen.LAUNCHER -> emptyList()
            }
            return ScreenSnapshot(
                packageName = "com.tencent.mm",
                screenWidth = w,
                screenHeight = h,
                elements = elements,
                usedOcrFallback = forceOcr,
            )
        }

        override suspend fun tap(x: Int, y: Int): Boolean {
            if (screen == Screen.CHAT && y > 2000 && x > 900) {
                screen = Screen.CHAT_PANEL
            } else if (screen == Screen.CHATS_MAIN && y > 2000 && x in 280..500) {
                screen = Screen.CONTACTS
            }
            return true
        }

        override suspend fun tapElement(element: UiElement): Boolean {
            when (screen) {
                Screen.CHATS_MAIN -> if (element.displayText == "通讯录") {
                    screen = Screen.CONTACTS
                }
                Screen.CONTACTS -> {
                    val found = pages.getOrElse(pageIndex) { emptyList() }
                        .firstOrNull { it.name == element.displayText }
                    if (found != null) {
                        activeContact = found
                        transferCaptureCount = 0
                        screen = Screen.PROFILE
                    }
                }
                Screen.PROFILE -> if (element.displayText == "发消息") {
                    screen = Screen.CHAT
                }
                Screen.CHAT -> if (element.contentDescription.contains("更多功能")) {
                    screen = Screen.CHAT_PANEL
                }
                Screen.CHAT_PANEL -> if (element.displayText == "转账") {
                    screen = Screen.TRANSFER
                }
                Screen.TRANSFER, Screen.LAUNCHER -> {}
            }
            return true
        }

        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean {
            if (screen == Screen.CONTACTS && pageIndex < pages.lastIndex) {
                pageIndex++
                return true
            }
            return false
        }

        override suspend fun pressBack(): Boolean {
            when (screen) {
                Screen.TRANSFER -> screen = Screen.CHAT
                Screen.CHAT_PANEL -> screen = Screen.CHAT
                Screen.CHAT -> screen = Screen.CHATS_MAIN // Simulates WeChat returning directly to Chats main tab
                Screen.PROFILE -> screen = Screen.CONTACTS
                Screen.CHATS_MAIN, Screen.CONTACTS -> {
                    backPressedOnMain = true
                    screen = Screen.LAUNCHER
                }
                Screen.LAUNCHER -> {}
            }
            return true
        }

        override suspend fun delayMs(ms: Long) {
            currentTime += ms
        }

        override fun randomLong(minInclusive: Long, maxInclusive: Long): Long = minInclusive

        override fun nowMs(): Long = currentTime
    }

    @Test
    fun pureRealNameCheckWithSlowLoadRetryAndOcrAssistedReturn() = runTest {
        val repo = CheckResultRepository(tempFolder.newFile("v11_state1.json"))
        val driver = FakeWeChatDriver(
            pages = listOf(
                listOf(
                    FakeWeChatDriver.FakeContact("甲_有实名", "id_ok", realNameMask = "(*明)"),
                    FakeWeChatDriver.FakeContact("乙_慢加载实名", "id_slow", slowLoadMaskOnSecondCheck = "(*华)"),
                ),
                listOf(
                    FakeWeChatDriver.FakeContact("丙_疑似单删", "id_del", realNameMask = null),
                ),
            ),
            obfuscateMainScreenA11y = true,
        )

        val machine = WeChatProbeStateMachine(driver, repo)
        val end = machine.run(
            ScanConfig(
                dryRunEnabled = false,
                batchLimit = 50,
                minDelayMs = 800L,
                maxDelayMs = 800L,
                scanMode = ScanMode.RESUME,
            ),
        )

        assertEquals(ScanLifecycleState.COMPLETED, end)
        assertFalse("Must never press Back on WeChat main screen", driver.backPressedOnMain)
        assertEquals(3, repo.getRecordsSnapshot().size)
        assertEquals(FriendStatus.NORMAL, repo.findByKey("wxid::id_ok")?.status)
        assertEquals(FriendStatus.NORMAL, repo.findByKey("wxid::id_slow")?.status)
        assertEquals(FriendStatus.SUSPECTED_DELETED, repo.findByKey("wxid::id_del")?.status)
    }

    @Test
    fun stopsAtDryRunLimitOfThree() = runTest {
        val repo = CheckResultRepository(tempFolder.newFile("v11_state2.json"))
        val driver = FakeWeChatDriver(
            pages = listOf(
                listOf(
                    FakeWeChatDriver.FakeContact("好友1", "f1", realNameMask = "(*一)"),
                    FakeWeChatDriver.FakeContact("好友2", "f2", realNameMask = null),
                    FakeWeChatDriver.FakeContact("好友3", "f3", realNameMask = "(*三)"),
                    FakeWeChatDriver.FakeContact("好友4", "f4", realNameMask = "(*四)"),
                ),
            ),
        )
        val machine = WeChatProbeStateMachine(driver, repo)
        val end = machine.run(
            ScanConfig(dryRunEnabled = true, dryRunLimit = 3, minDelayMs = 800L, maxDelayMs = 800L),
        )

        assertEquals(ScanLifecycleState.PAUSED_BATCH_LIMIT, end)
        assertEquals(3, repo.getRecordsSnapshot().size)
    }

    @Test
    fun tripsCircuitBreakerOnRateLimitAndSavesAutoDiagnostic() = runTest {
        val repo = CheckResultRepository(tempFolder.newFile("v11_state3.json"))
        val driver = FakeWeChatDriver(
            pages = listOf(
                listOf(
                    FakeWeChatDriver.FakeContact("好友A", "fa", rateLimited = true),
                    FakeWeChatDriver.FakeContact("好友B", "fb", realNameMask = "(*二)"),
                ),
            ),
        )
        val machine = WeChatProbeStateMachine(driver, repo)
        val end = machine.run(
            ScanConfig(dryRunEnabled = false, batchLimit = 20, minDelayMs = 800L, maxDelayMs = 800L),
        )

        assertEquals(ScanLifecycleState.PAUSED_CIRCUIT_BREAKER, end)
        assertTrue(repo.getRecordsSnapshot().isEmpty())
        assertTrue(driver.autoDiagnostics.isNotEmpty())
    }
}

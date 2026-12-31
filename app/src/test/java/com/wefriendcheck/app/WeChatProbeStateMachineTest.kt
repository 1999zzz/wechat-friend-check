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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WeChatProbeStateMachineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeWeChatDriver(
        private val pages: List<List<FakeContact>>,
    ) : ScreenDriver {
        data class FakeContact(
            val name: String,
            val wxid: String,
            val responseHint: String,
            val secureOnSubmit: Boolean = false,
            val useOcrOnly: Boolean = false,
        )

        enum class Screen { CONTACTS, PROFILE, CHAT, CHAT_PANEL, TRANSFER, RESULT }

        var screen = Screen.CONTACTS
        var pageIndex = 0
        var activeContact: FakeContact? = null
        var enteredAmount = ""
        var currentTime = 1_700_000_000_000L
        var tapCount = 0
        var onProbeContactHook: ((FakeContact) -> Unit)? = null

        override suspend fun launchWeChat(): Boolean {
            screen = Screen.CONTACTS
            return true
        }

        override fun getOverlayBounds(): ScreenRect = ScreenRect(760, 100, 1060, 240)

        override suspend fun captureScreen(forceOcr: Boolean): ScreenSnapshot {
            val w = 1080
            val h = 2400
            val elements = when (screen) {
                Screen.CONTACTS -> {
                    val rows = pages.getOrElse(pageIndex) { emptyList() }.mapIndexed { idx, c ->
                        UiElement(
                            text = c.name,
                            bounds = ScreenRect(120, 420 + idx * 180, 680, 520 + idx * 180),
                            clickable = true,
                        )
                    }
                    val list = mutableListOf(
                        UiElement(text = "通讯录", bounds = ScreenRect(40, 80, 300, 160)),
                        UiElement(text = "微信", bounds = ScreenRect(60, 2180, 240, 2320)),
                        UiElement(text = "通讯录", bounds = ScreenRect(320, 2180, 520, 2320)),
                    )
                    list.addAll(rows)
                    if (pageIndex == pages.lastIndex) {
                        val total = pages.sumOf { it.size }
                        list.add(UiElement(text = "${total}位朋友", bounds = ScreenRect(300, 1950, 780, 2050)))
                    }
                    list
                }

                Screen.PROFILE -> {
                    val c = activeContact!!
                    listOf(
                        UiElement(text = c.name, bounds = ScreenRect(200, 300, 600, 380)),
                        UiElement(text = "微信号：${c.wxid}", bounds = ScreenRect(200, 400, 700, 460)),
                        UiElement(text = "发消息", bounds = ScreenRect(300, 1200, 780, 1320), clickable = true),
                    )
                }

                Screen.CHAT -> listOf(
                    UiElement(
                        text = "",
                        contentDescription = "更多功能按钮，已折叠",
                        bounds = ScreenRect(940, 2180, 1060, 2320),
                        clickable = true,
                    ),
                )

                Screen.CHAT_PANEL -> listOf(
                    UiElement(text = "转账", bounds = ScreenRect(540, 1800, 760, 1960), clickable = true),
                )

                Screen.TRANSFER -> {
                    val src = if (activeContact?.useOcrOnly == true && !forceOcr) {
                        // Simulate WeChat 8.0.52+ obfuscation hiding A11y text until OCR runs
                        return ScreenSnapshot("com.tencent.mm", w, h, emptyList(), usedOcrFallback = false)
                    } else if (forceOcr) {
                        ElementSource.OCR
                    } else {
                        ElementSource.ACCESSIBILITY
                    }
                    listOf(
                        UiElement(text = "转账金额", bounds = ScreenRect(100, 320, 380, 400), source = src),
                        UiElement(text = "¥ $enteredAmount", bounds = ScreenRect(100, 440, 700, 580), source = src),
                        UiElement(text = "1", bounds = ScreenRect(40, 1500, 280, 1680), source = src),
                        UiElement(text = "0", bounds = ScreenRect(40, 2100, 520, 2280), source = src),
                        UiElement(text = ".", bounds = ScreenRect(540, 2100, 780, 2280), source = src),
                        UiElement(text = "转账", bounds = ScreenRect(800, 1850, 1040, 2280), source = src),
                    )
                }

                Screen.RESULT -> {
                    val c = activeContact!!
                    if (c.secureOnSubmit) {
                        return ScreenSnapshot(
                            packageName = "com.tencent.mm",
                            screenWidth = w,
                            screenHeight = h,
                            elements = emptyList(),
                            secureWindowDetected = true,
                        )
                    }
                    listOf(
                        UiElement(text = c.responseHint, bounds = ScreenRect(120, 960, 960, 1180)),
                        UiElement(text = "我知道了", bounds = ScreenRect(360, 1260, 720, 1380), clickable = true),
                    )
                }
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
            tapCount++
            if (screen == Screen.CHAT && y > 2000 && x > 900) {
                screen = Screen.CHAT_PANEL
                return true
            }
            return true
        }

        override suspend fun tapElement(element: UiElement): Boolean {
            tapCount++
            when (screen) {
                Screen.CONTACTS -> {
                    val found = pages.getOrElse(pageIndex) { emptyList() }
                        .firstOrNull { it.name == element.displayText }
                    if (found != null) {
                        activeContact = found
                        onProbeContactHook?.invoke(found)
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
                    enteredAmount = ""
                    screen = Screen.TRANSFER
                }
                Screen.TRANSFER -> {
                    when (element.displayText) {
                        "0", ".", "1" -> enteredAmount += element.displayText
                        "转账" -> screen = Screen.RESULT
                    }
                }
                Screen.RESULT -> {
                    if (element.displayText == "我知道了") {
                        screen = Screen.CHAT
                    }
                }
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
            screen = when (screen) {
                Screen.RESULT -> Screen.CHAT
                Screen.TRANSFER -> Screen.CHAT
                Screen.CHAT_PANEL -> Screen.CHAT
                Screen.CHAT -> Screen.PROFILE
                Screen.PROFILE -> Screen.CONTACTS
                Screen.CONTACTS -> Screen.CONTACTS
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
    fun completesMultiPageScanAndClassifiesAllStatuses() = runTest {
        val repo = CheckResultRepository(tempFolder.newFile("state1.json"))
        val driver = FakeWeChatDriver(
            pages = listOf(
                listOf(
                    FakeWeChatDriver.FakeContact("甲_单删", "id_del", "你不是收款方好友，对方添加你为好友后才能发起转账", useOcrOnly = true),
                    FakeWeChatDriver.FakeContact("乙_拉黑", "id_blk", "请确认你和他的好友关系是否正常"),
                ),
                listOf(
                    FakeWeChatDriver.FakeContact("丙_正常", "id_ok", "", secureOnSubmit = true),
                    FakeWeChatDriver.FakeContact("丁_未实名", "id_unv", "对方未完成实名认证"),
                ),
            ),
        )

        val machine = WeChatProbeStateMachine(driver, repo)
        val end = machine.run(
            ScanConfig(
                dryRunEnabled = false,
                batchLimit = 50,
                minDelayMs = 1000L,
                maxDelayMs = 1000L,
                scanMode = ScanMode.RESUME,
            ),
        )

        assertEquals(ScanLifecycleState.COMPLETED, end)
        val records = repo.getRecordsSnapshot()
        assertEquals(4, records.size)
        assertEquals(FriendStatus.DELETED, repo.findByKey("wxid::id_del")?.status)
        assertEquals(FriendStatus.BLOCKED, repo.findByKey("wxid::id_blk")?.status)
        assertEquals(FriendStatus.NORMAL, repo.findByKey("wxid::id_ok")?.status)
        assertEquals(FriendStatus.UNVERIFIED_OR_CANNOT_RECEIVE, repo.findByKey("wxid::id_unv")?.status)
    }

    @Test
    fun stopsAtDryRunLimitOfThree() = runTest {
        val repo = CheckResultRepository(tempFolder.newFile("state2.json"))
        val driver = FakeWeChatDriver(
            pages = listOf(
                listOf(
                    FakeWeChatDriver.FakeContact("好友1", "f1", "请输入支付密码"),
                    FakeWeChatDriver.FakeContact("好友2", "f2", "你不是收款方好友"),
                    FakeWeChatDriver.FakeContact("好友3", "f3", "请输入支付密码"),
                    FakeWeChatDriver.FakeContact("好友4", "f4", "请输入支付密码"),
                ),
            ),
        )
        val machine = WeChatProbeStateMachine(driver, repo)
        val end = machine.run(
            ScanConfig(dryRunEnabled = true, dryRunLimit = 3, minDelayMs = 1000L, maxDelayMs = 1000L),
        )

        assertEquals(ScanLifecycleState.PAUSED_BATCH_LIMIT, end)
        assertEquals(3, repo.getRecordsSnapshot().size)
    }

    @Test
    fun tripsCircuitBreakerOnRateLimit() = runTest {
        val repo = CheckResultRepository(tempFolder.newFile("state3.json"))
        val driver = FakeWeChatDriver(
            pages = listOf(
                listOf(
                    FakeWeChatDriver.FakeContact("好友A", "fa", "操作过于频繁，请稍后再试"),
                    FakeWeChatDriver.FakeContact("好友B", "fb", "请输入支付密码"),
                ),
            ),
        )
        val machine = WeChatProbeStateMachine(driver, repo)
        val end = machine.run(
            ScanConfig(dryRunEnabled = false, batchLimit = 20, minDelayMs = 1000L, maxDelayMs = 1000L),
        )

        assertEquals(ScanLifecycleState.PAUSED_CIRCUIT_BREAKER, end)
        assertTrue(repo.getRecordsSnapshot().isEmpty())
    }
}

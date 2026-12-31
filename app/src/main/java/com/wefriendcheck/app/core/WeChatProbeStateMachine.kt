package com.wefriendcheck.app.core

import com.wefriendcheck.app.data.CheckResultRepository
import com.wefriendcheck.app.model.ElementSource
import com.wefriendcheck.app.model.FriendCheckRecord
import com.wefriendcheck.app.model.FriendStatus
import com.wefriendcheck.app.model.ScanConfig
import com.wefriendcheck.app.model.ScanLifecycleState
import com.wefriendcheck.app.model.ScanMode
import com.wefriendcheck.app.model.ScanProgress
import com.wefriendcheck.app.model.ScreenSnapshot
import com.wefriendcheck.app.model.UiElement
import kotlinx.coroutines.CancellationException
import kotlin.math.abs

/**
 * Strictly read-only fake-transfer probe state machine.
 * NEVER contains any code path to delete contacts, edit remarks, send messages, or tap payment password keys.
 */
class WeChatProbeStateMachine(
    private val driver: ScreenDriver,
    private val repository: CheckResultRepository,
    private val onProgress: (ScanProgress) -> Unit = {},
    private val onLog: (String) -> Unit = {},
) {
    @Volatile
    var isPaused: Boolean = false
        private set

    @Volatile
    private var stopRequested: Boolean = false

    @Volatile
    private var stopReason: String = ""

    private val sessionVisitedNames = linkedSetOf<String>()
    private var checkedInSession = 0
    private var consecutiveUnknowns = 0
    private var sessionTarget = 3

    fun pause() {
        isPaused = true
        onLog("用户请求暂停检测")
    }

    fun resume() {
        isPaused = false
        onLog("恢复检测")
    }

    fun stop(reason: String = "用户已停止检测") {
        stopRequested = true
        stopReason = reason
        isPaused = false
        onLog("停止检测：$reason")
    }

    suspend fun run(config: ScanConfig): ScanLifecycleState {
        stopRequested = false
        stopReason = ""
        isPaused = false
        sessionVisitedNames.clear()
        checkedInSession = 0
        consecutiveUnknowns = 0
        sessionTarget = config.effectiveBatchLimit()

        val whitelist = config.whitelistKeywords()
        if (config.scanMode == ScanMode.FRESH) {
            repository.clearAllRecords()
            onLog("重新全扫模式：已清空本地历史记录")
        }

        emitProgress(
            lifecycle = ScanLifecycleState.RUNNING,
            currentContact = "",
            statusMessage = "正在打开微信并定位通讯录…",
        )

        try {
            if (!driver.launchWeChat()) {
                return tripCircuitBreaker("无法启动微信，请确认已安装大陆版微信")
            }
            driver.delayMs(1200L)

            if (!ensureContactsTab()) {
                return tripCircuitBreaker("未能定位微信「通讯录」页，请手动切到微信通讯录后重试")
            }

            var unchangedScrollCount = 0
            var previousPageSignature = ""

            while (!stopRequested) {
                awaitIfPaused()
                if (stopRequested) break

                val listSnapshot = captureWithOcrFallbackIfNeeded { snap ->
                    hasBottomTab(snap, "通讯录") || hasContactRows(snap)
                }

                val listBreaker = PaymentSafetyGuard.evaluateCircuitBreaker(
                    snapshot = listSnapshot,
                    consecutiveUnknowns = consecutiveUnknowns,
                    overlayBounds = driver.getOverlayBounds(),
                )
                if (listBreaker != null) {
                    return tripCircuitBreaker(listBreaker)
                }

                val cleanElements = TransferResultClassifier.filterOutOverlay(
                    listSnapshot.elements,
                    driver.getOverlayBounds(),
                )
                val footerVisible = cleanElements.any { ContactFilter.isFooterCountText(it.displayText) }
                val candidates = extractVisibleContacts(listSnapshot)
                val existingRecords = repository.getRecordsSnapshot()

                val nextContact = candidates.firstOrNull { el ->
                    !ContactFilter.shouldSkipOnList(
                        displayName = el.displayText,
                        existingRecords = existingRecords,
                        mode = config.scanMode,
                        whitelist = whitelist,
                        sessionVisitedNames = sessionVisitedNames,
                    )
                }

                if (nextContact == null) {
                    // Mark visible non-system rows as visited so we don't re-evaluate them.
                    candidates.forEach { sessionVisitedNames.add(it.displayText.trim()) }

                    if (footerVisible) {
                        onLog("已滚动至通讯录底部，全部可见联系人已处理")
                        emitProgress(
                            lifecycle = ScanLifecycleState.COMPLETED,
                            currentContact = "",
                            statusMessage = "检测完成（已到通讯录底部）",
                        )
                        return ScanLifecycleState.COMPLETED
                    }

                    val pageSignature = candidates.joinToString("|") { it.displayText.trim() }
                    if (pageSignature.isNotEmpty() && pageSignature == previousPageSignature) {
                        unchangedScrollCount++
                    } else if (candidates.isEmpty() && previousPageSignature.isEmpty()) {
                        unchangedScrollCount++
                    } else {
                        unchangedScrollCount = 0
                    }
                    previousPageSignature = pageSignature

                    if (unchangedScrollCount >= 2) {
                        onLog("连续两次滚动列表无变化，视为已到通讯录底部")
                        emitProgress(
                            lifecycle = ScanLifecycleState.COMPLETED,
                            currentContact = "",
                            statusMessage = "检测完成（已到通讯录底部）",
                        )
                        return ScanLifecycleState.COMPLETED
                    }

                    emitProgress(
                        lifecycle = ScanLifecycleState.RUNNING,
                        currentContact = "",
                        statusMessage = "正在下滑浏览通讯录…",
                    )
                    val w = listSnapshot.screenWidth.coerceAtLeast(1080)
                    val h = listSnapshot.screenHeight.coerceAtLeast(2400)
                    driver.swipe(
                        x1 = w / 2,
                        y1 = (h * 0.74f).toInt(),
                        x2 = w / 2,
                        y2 = (h * 0.28f).toInt(),
                        durationMs = driver.randomLong(420L, 560L),
                    )
                    driver.delayMs(driver.randomLong(700L, 1000L))
                    continue
                }

                unchangedScrollCount = 0
                val displayName = nextContact.displayText.trim()
                sessionVisitedNames.add(displayName)

                emitProgress(
                    lifecycle = ScanLifecycleState.RUNNING,
                    currentContact = displayName,
                    statusMessage = "正在检测：$displayName",
                )
                onLog("开始检测好友：$displayName")

                val outcome = probeSingleContact(nextContact, displayName, config, whitelist)
                if (outcome == ProbeOutcome.CIRCUIT_BREAK) {
                    return ScanLifecycleState.PAUSED_CIRCUIT_BREAKER
                }
                if (outcome == ProbeOutcome.STOPPED) {
                    break
                }
                if (outcome == ProbeOutcome.SKIPPED) {
                    returnToContactsTab()
                    continue
                }

                // Completed a real probe for this contact.
                checkedInSession++
                if (checkedInSession >= sessionTarget) {
                    val label = if (config.dryRunEnabled) {
                        "演练完成（已测 $checkedInSession 人）"
                    } else {
                        "已达本次上限（$checkedInSession / $sessionTarget 人）"
                    }
                    onLog(label)
                    emitProgress(
                        lifecycle = ScanLifecycleState.PAUSED_BATCH_LIMIT,
                        currentContact = "",
                        statusMessage = label,
                    )
                    return ScanLifecycleState.PAUSED_BATCH_LIMIT
                }

                if (config.restEveryCount > 0 && checkedInSession % config.restEveryCount == 0) {
                    val restOk = performBatchRest(config.restDurationSec.coerceAtLeast(5))
                    if (!restOk) break
                } else {
                    val delay = driver.randomLong(
                        config.sanitizedMinDelayMs(),
                        config.sanitizedMaxDelayMs(),
                    )
                    emitProgress(
                        lifecycle = ScanLifecycleState.RUNNING,
                        currentContact = "",
                        statusMessage = "拟人冷却 ${String.format("%.1f", delay / 1000.0)} 秒…",
                    )
                    interruptibleDelay(delay)
                }
            }

            val finalMsg = stopReason.ifBlank { "用户已停止检测" }
            emitProgress(
                lifecycle = ScanLifecycleState.PAUSED_USER,
                currentContact = "",
                statusMessage = finalMsg,
            )
            return ScanLifecycleState.PAUSED_USER
        } catch (ce: CancellationException) {
            emitProgress(
                lifecycle = ScanLifecycleState.PAUSED_USER,
                currentContact = "",
                statusMessage = "检测任务已取消",
            )
            throw ce
        } catch (t: Throwable) {
            val reason = "运行异常：${t.message ?: t::class.java.simpleName}"
            return tripCircuitBreaker(reason)
        }
    }

    private enum class ProbeOutcome {
        PROBED,
        SKIPPED,
        CIRCUIT_BREAK,
        STOPPED,
    }

    private suspend fun probeSingleContact(
        contactElement: UiElement,
        displayName: String,
        config: ScanConfig,
        whitelist: List<String>,
    ): ProbeOutcome {
        driver.tapElement(contactElement)
        driver.delayMs(700L)
        if (stopRequested) return ProbeOutcome.STOPPED

        val profileSnap = captureWithOcrFallbackIfNeeded { snap ->
            findElementByExactOrContains(snap, listOf("发消息"), exactFirst = true) != null
        }
        val profileBreaker = PaymentSafetyGuard.evaluateCircuitBreaker(
            snapshot = profileSnap,
            consecutiveUnknowns = consecutiveUnknowns,
            overlayBounds = driver.getOverlayBounds(),
        )
        if (profileBreaker != null) {
            tripCircuitBreaker(profileBreaker)
            return ProbeOutcome.CIRCUIT_BREAK
        }

        val profileClean = TransferResultClassifier.filterOutOverlay(
            profileSnap.elements,
            driver.getOverlayBounds(),
        )
        val wechatId = ContactFilter.extractWeChatId(profileClean)

        if (ContactFilter.isEnterpriseProfile(profileClean)) {
            onLog("跳过企业/非个人联系人：$displayName")
            return ProbeOutcome.SKIPPED
        }

        if (ContactFilter.shouldSkipOnProfile(
                displayName = displayName,
                wechatId = wechatId,
                existingRecords = repository.getRecordsSnapshot(),
                mode = config.scanMode,
                whitelist = whitelist,
            )
        ) {
            onLog("资料页命中白名单/断点跳过：$displayName")
            return ProbeOutcome.SKIPPED
        }

        val sendMsgBtn = findElementByExactOrContains(profileSnap, listOf("发消息"), exactFirst = true)
        if (sendMsgBtn == null) {
            onLog("未找到「发消息」入口，记录为未判定：$displayName")
            recordResult(
                displayName = displayName,
                wechatId = wechatId,
                status = FriendStatus.UNKNOWN,
                matchedHint = "资料页未找到发消息按钮",
                source = if (profileSnap.usedOcrFallback) ElementSource.OCR else ElementSource.ACCESSIBILITY,
            )
            consecutiveUnknowns++
            returnToContactsTab()
            if (consecutiveUnknowns >= PaymentSafetyGuard.MAX_CONSECUTIVE_UNKNOWNS) {
                tripCircuitBreaker("连续 $consecutiveUnknowns 次未识别到明确结果，已自动暂停")
                return ProbeOutcome.CIRCUIT_BREAK
            }
            return ProbeOutcome.PROBED
        }

        driver.tapElement(sendMsgBtn)
        driver.delayMs(700L)
        if (stopRequested) return ProbeOutcome.STOPPED

        // Open '+' panel on chat screen
        val chatSnap = driver.captureScreen(forceOcr = false)
        val chatBreaker = PaymentSafetyGuard.evaluateCircuitBreaker(
            snapshot = chatSnap,
            consecutiveUnknowns = consecutiveUnknowns,
            overlayBounds = driver.getOverlayBounds(),
        )
        if (chatBreaker != null) {
            tripCircuitBreaker(chatBreaker)
            return ProbeOutcome.CIRCUIT_BREAK
        }

        if (!tapChatPlusButton(chatSnap)) {
            onLog("未定位到聊天右下角「+」按钮，跳过：$displayName")
            recordResult(
                displayName = displayName,
                wechatId = wechatId,
                status = FriendStatus.UNKNOWN,
                matchedHint = "未找到聊天面板+按钮",
                source = if (chatSnap.usedOcrFallback) ElementSource.OCR else ElementSource.ACCESSIBILITY,
            )
            consecutiveUnknowns++
            returnToContactsTab()
            if (consecutiveUnknowns >= PaymentSafetyGuard.MAX_CONSECUTIVE_UNKNOWNS) {
                tripCircuitBreaker("连续 $consecutiveUnknowns 次未识别到明确结果，已自动暂停")
                return ProbeOutcome.CIRCUIT_BREAK
            }
            return ProbeOutcome.PROBED
        }
        driver.delayMs(700L)
        if (stopRequested) return ProbeOutcome.STOPPED

        // Tap '转账' tile inside expanded panel
        val panelSnap = captureWithOcrFallbackIfNeeded { snap ->
            findElementByExactOrContains(snap, listOf("转账"), exactFirst = true) != null
        }
        val transferTile = findElementByExactOrContains(panelSnap, listOf("转账"), exactFirst = true)
        if (transferTile == null) {
            onLog("未找到「转账」功能入口，记录为未判定：$displayName")
            recordResult(
                displayName = displayName,
                wechatId = wechatId,
                status = FriendStatus.UNKNOWN,
                matchedHint = "面板中未找到转账入口",
                source = if (panelSnap.usedOcrFallback) ElementSource.OCR else ElementSource.ACCESSIBILITY,
            )
            consecutiveUnknowns++
            returnToContactsTab()
            if (consecutiveUnknowns >= PaymentSafetyGuard.MAX_CONSECUTIVE_UNKNOWNS) {
                tripCircuitBreaker("连续 $consecutiveUnknowns 次未识别到明确结果，已自动暂停")
                return ProbeOutcome.CIRCUIT_BREAK
            }
            return ProbeOutcome.PROBED
        }

        driver.tapElement(transferTile)
        driver.delayMs(900L)
        if (stopRequested) return ProbeOutcome.STOPPED

        // Wait & verify transfer screen (force OCR if keypad keys aren't visible in A11y tree)
        var transferSnap = driver.captureScreen(forceOcr = false)
        if (!hasTransferKeypad(transferSnap)) {
            transferSnap = driver.captureScreen(forceOcr = true)
        }

        val transferBreaker = PaymentSafetyGuard.evaluateCircuitBreaker(
            snapshot = transferSnap,
            consecutiveUnknowns = consecutiveUnknowns,
            overlayBounds = driver.getOverlayBounds(),
        )
        if (transferBreaker != null) {
            driver.pressBack()
            tripCircuitBreaker(transferBreaker)
            return ProbeOutcome.CIRCUIT_BREAK
        }

        if (!PaymentSafetyGuard.canPerformTapOnTransferScreen(transferSnap, driver.getOverlayBounds())) {
            onLog("检测到安全支付窗口已弹出，禁止点击并立即返回")
            driver.pressBack()
            returnToContactsTab()
            recordResult(displayName, wechatId, FriendStatus.NORMAL, "支付安全窗口已激活", ElementSource.ACCESSIBILITY)
            consecutiveUnknowns = 0
            return ProbeOutcome.PROBED
        }

        // Enter fixed probe amount "0.01" via keypad
        val entered = enterProbeAmount(transferSnap)
        if (!entered) {
            onLog("无法在转账页定位数字键盘 0/./1，跳过：$displayName")
            recordResult(
                displayName = displayName,
                wechatId = wechatId,
                status = FriendStatus.UNKNOWN,
                matchedHint = "未定位到转账数字键盘",
                source = if (transferSnap.usedOcrFallback) ElementSource.OCR else ElementSource.ACCESSIBILITY,
            )
            consecutiveUnknowns++
            returnToContactsTab()
            if (consecutiveUnknowns >= PaymentSafetyGuard.MAX_CONSECUTIVE_UNKNOWNS) {
                tripCircuitBreaker("连续 $consecutiveUnknowns 次未识别到明确结果，已自动暂停")
                return ProbeOutcome.CIRCUIT_BREAK
            }
            return ProbeOutcome.PROBED
        }
        driver.delayMs(450L)

        // HARD SAFETY CHECK: confirm amount is strictly "0.01" before pressing submit.
        val verifySnap = captureWithOcrFallbackIfNeeded { snap ->
            PaymentSafetyGuard.validateAmountBeforeSubmit(
                elements = snap.elements,
                screenHeight = snap.screenHeight,
                overlayBounds = driver.getOverlayBounds(),
            )
        }
        if (!PaymentSafetyGuard.canPerformTapOnTransferScreen(verifySnap, driver.getOverlayBounds())) {
            driver.pressBack()
            returnToContactsTab()
            recordResult(displayName, wechatId, FriendStatus.NORMAL, "提交前已处于安全支付窗", ElementSource.ACCESSIBILITY)
            consecutiveUnknowns = 0
            return ProbeOutcome.PROBED
        }
        if (!PaymentSafetyGuard.validateAmountBeforeSubmit(
                elements = verifySnap.elements,
                screenHeight = verifySnap.screenHeight,
                overlayBounds = driver.getOverlayBounds(),
            )
        ) {
            onLog("安全护栏拦截：转账金额未严格等于 0.01，中止当前好友并退回 ($displayName)")
            recordResult(
                displayName = displayName,
                wechatId = wechatId,
                status = FriendStatus.UNKNOWN,
                matchedHint = "安全校验未确认金额为0.01，已中止",
                source = if (verifySnap.usedOcrFallback) ElementSource.OCR else ElementSource.ACCESSIBILITY,
            )
            consecutiveUnknowns++
            returnToContactsTab()
            if (consecutiveUnknowns >= PaymentSafetyGuard.MAX_CONSECUTIVE_UNKNOWNS) {
                tripCircuitBreaker("连续 $consecutiveUnknowns 次金额校验或识别异常，已自动暂停")
                return ProbeOutcome.CIRCUIT_BREAK
            }
            return ProbeOutcome.PROBED
        }

        // Tap the '转账' submit button in the lower keypad half ONLY.
        val submitBtn = findKeypadButton(verifySnap, listOf("转账", "Transfer"))
            ?: run {
                val retrySnap = driver.captureScreen(forceOcr = true)
                findKeypadButton(retrySnap, listOf("转账", "Transfer"))
            }

        if (submitBtn == null) {
            onLog("未定位到转账提交按钮，跳过：$displayName")
            recordResult(
                displayName = displayName,
                wechatId = wechatId,
                status = FriendStatus.UNKNOWN,
                matchedHint = "未找到键盘区转账按钮",
                source = ElementSource.OCR,
            )
            consecutiveUnknowns++
            returnToContactsTab()
            if (consecutiveUnknowns >= PaymentSafetyGuard.MAX_CONSECUTIVE_UNKNOWNS) {
                tripCircuitBreaker("连续 $consecutiveUnknowns 次未识别到明确结果，已自动暂停")
                return ProbeOutcome.CIRCUIT_BREAK
            }
            return ProbeOutcome.PROBED
        }

        driver.tapElement(submitBtn)

        // Poll up to 4 times (~1.2s apart) for the response dialog or payment password sheet.
        var finalResult = ClassificationResult(
            status = FriendStatus.UNKNOWN,
            matchedHint = "等待转账预检响应超时",
            source = ElementSource.ACCESSIBILITY,
        )
        var lastResultSnap: ScreenSnapshot? = null

        for (attempt in 1..4) {
            driver.delayMs(1150L)
            if (stopRequested) {
                driver.pressBack()
                return ProbeOutcome.STOPPED
            }
            val snap = captureWithOcrFallbackIfNeeded { s ->
                TransferResultClassifier.classify(s, driver.getOverlayBounds(), expectPostSubmit = true).status != FriendStatus.UNKNOWN
            }
            lastResultSnap = snap
            val classified = TransferResultClassifier.classify(
                snapshot = snap,
                overlayBounds = driver.getOverlayBounds(),
                expectPostSubmit = true,
            )
            finalResult = classified
            if (classified.status != FriendStatus.UNKNOWN) {
                break
            }
        }

        if (finalResult.status == FriendStatus.RATE_LIMITED) {
            driver.pressBack()
            returnToContactsTab()
            tripCircuitBreaker("触发微信风控提示：${finalResult.matchedHint}")
            return ProbeOutcome.CIRCUIT_BREAK
        }

        // Safely dismiss password sheet (Back only, NEVER tap!) or alert dialog.
        dismissProbeResult(finalResult.status, lastResultSnap)
        recordResult(
            displayName = displayName,
            wechatId = wechatId,
            status = finalResult.status,
            matchedHint = finalResult.matchedHint,
            source = finalResult.source,
        )
        onLog("判定结果：$displayName -> ${finalResult.status.label}（${finalResult.source.label}）")

        if (finalResult.status == FriendStatus.UNKNOWN) {
            consecutiveUnknowns++
        } else {
            consecutiveUnknowns = 0
        }

        returnToContactsTab()

        if (consecutiveUnknowns >= PaymentSafetyGuard.MAX_CONSECUTIVE_UNKNOWNS) {
            tripCircuitBreaker("连续 $consecutiveUnknowns 次未识别到明确结果，已自动暂停")
            return ProbeOutcome.CIRCUIT_BREAK
        }
        return ProbeOutcome.PROBED
    }

    private suspend fun enterProbeAmount(initialSnap: ScreenSnapshot): Boolean {
        val sequence = listOf("0", ".", "0", "1")
        var snap = initialSnap
        for (key in sequence) {
            if (stopRequested) return false
            var keyEl = findKeypadDigit(snap, key)
            if (keyEl == null) {
                snap = driver.captureScreen(forceOcr = true)
                keyEl = findKeypadDigit(snap, key)
            }
            if (keyEl == null) return false
            driver.tapElement(keyEl)
            driver.delayMs(driver.randomLong(160L, 280L))
        }
        return true
    }

    private suspend fun dismissProbeResult(status: FriendStatus, snapshot: ScreenSnapshot?) {
        if (status == FriendStatus.NORMAL || status == FriendStatus.RATE_LIMITED || snapshot == null) {
            driver.pressBack()
            driver.delayMs(550L)
            return
        }
        val okBtn = findElementByExactOrContains(
            snapshot,
            listOf("我知道了", "确定", "知道了"),
            exactFirst = true,
        )
        if (okBtn != null) {
            driver.tapElement(okBtn)
        } else {
            driver.pressBack()
        }
        driver.delayMs(550L)
    }

    private suspend fun ensureContactsTab(): Boolean {
        for (attempt in 1..4) {
            if (stopRequested) return false
            val snap = captureWithOcrFallbackIfNeeded { s ->
                hasBottomTab(s, "通讯录")
            }
            if (hasContactRows(snap) && isContactsHeaderVisible(snap)) {
                return true
            }
            val contactsTab = findBottomTab(snap, "通讯录")
            if (contactsTab != null) {
                driver.tapElement(contactsTab)
                driver.delayMs(750L)
                return true
            }
            driver.pressBack()
            driver.delayMs(650L)
        }
        return false
    }

    private suspend fun returnToContactsTab() {
        for (i in 1..6) {
            if (stopRequested) return
            val snap = driver.captureScreen(forceOcr = false)
            if (hasBottomTab(snap, "通讯录") && hasBottomTab(snap, "微信")) {
                if (!isContactsHeaderVisible(snap)) {
                    findBottomTab(snap, "通讯录")?.let {
                        driver.tapElement(it)
                        driver.delayMs(550L)
                    }
                }
                return
            }
            driver.pressBack()
            driver.delayMs(550L)
        }
    }

    private suspend fun tapChatPlusButton(chatSnap: ScreenSnapshot): Boolean {
        val clean = TransferResultClassifier.filterOutOverlay(chatSnap.elements, driver.getOverlayBounds())
        val h = chatSnap.screenHeight.coerceAtLeast(2400)
        val w = chatSnap.screenWidth.coerceAtLeast(1080)

        // 1. Semantic accessibility label
        val byDesc = clean.firstOrNull { el ->
            val d = el.contentDescription.trim()
            val t = el.text.trim()
            el.bounds.centerY > h * 0.80f &&
                (d.contains("更多功能") || d == "更多" || t == "+")
        }
        if (byDesc != null) {
            return driver.tapElement(byDesc)
        }

        // 2. Rightmost clickable node in bottom chat input bar
        val rightmost = clean
            .filter { it.clickable && it.bounds.isValid && it.bounds.centerY > h * 0.80f && it.bounds.centerX > w * 0.78f }
            .maxByOrNull { it.bounds.centerX }
        if (rightmost != null) {
            return driver.tapElement(rightmost)
        }

        // 3. Geometric fallback for standard WeChat chat bottom-right '+' icon
        val fallbackX = (w * 0.93f).toInt()
        val fallbackY = (h * 0.935f).toInt()
        return driver.tap(fallbackX, fallbackY)
    }

    private suspend fun captureWithOcrFallbackIfNeeded(
        predicate: (ScreenSnapshot) -> Boolean,
    ): ScreenSnapshot {
        val first = driver.captureScreen(forceOcr = false)
        if (predicate(first) || first.usedOcrFallback || first.secureWindowDetected) {
            return first
        }
        val ocrSnap = driver.captureScreen(forceOcr = true)
        return ocrSnap
    }

    private fun extractVisibleContacts(snapshot: ScreenSnapshot): List<UiElement> {
        val clean = TransferResultClassifier.filterOutOverlay(snapshot.elements, driver.getOverlayBounds())
        val h = snapshot.screenHeight.coerceAtLeast(2400)
        val w = snapshot.screenWidth.coerceAtLeast(1080)
        val minTop = (h * 0.12f).toInt()
        val maxBottom = (h * 0.88f).toInt()
        val maxRight = (w * 0.90f).toInt()

        return clean
            .filter { el ->
                val t = el.displayText
                el.bounds.isValid &&
                    el.bounds.centerY in minTop..maxBottom &&
                    el.bounds.left < maxRight &&
                    el.bounds.width >= 30 &&
                    !ContactFilter.isSystemOrNonContact(t) &&
                    !t.startsWith("微信号")
            }
            .distinctBy { "${it.displayText}_${it.bounds.centerY / 40}" }
            .sortedBy { it.bounds.centerY }
    }

    private fun hasContactRows(snapshot: ScreenSnapshot): Boolean {
        return extractVisibleContacts(snapshot).isNotEmpty()
    }

    private fun isContactsHeaderVisible(snapshot: ScreenSnapshot): Boolean {
        val h = snapshot.screenHeight.coerceAtLeast(2400)
        val clean = TransferResultClassifier.filterOutOverlay(snapshot.elements, driver.getOverlayBounds())
        return clean.any { it.displayText == "通讯录" && it.bounds.centerY < h * 0.14f }
    }

    private fun hasBottomTab(snapshot: ScreenSnapshot, label: String): Boolean {
        return findBottomTab(snapshot, label) != null
    }

    private fun findBottomTab(snapshot: ScreenSnapshot, label: String): UiElement? {
        val h = snapshot.screenHeight.coerceAtLeast(2400)
        val clean = TransferResultClassifier.filterOutOverlay(snapshot.elements, driver.getOverlayBounds())
        return clean.firstOrNull {
            it.displayText == label && it.bounds.centerY >= h * 0.86f
        }
    }

    private fun hasTransferKeypad(snapshot: ScreenSnapshot): Boolean {
        return findKeypadDigit(snapshot, "0") != null && findKeypadDigit(snapshot, "1") != null
    }

    private fun findKeypadDigit(snapshot: ScreenSnapshot, digit: String): UiElement? {
        val h = snapshot.screenHeight.coerceAtLeast(2400)
        val clean = TransferResultClassifier.filterOutOverlay(snapshot.elements, driver.getOverlayBounds())
        return clean
            .filter { it.bounds.isValid && it.bounds.centerY > h * 0.50f }
            .firstOrNull { it.displayText.trim() == digit }
    }

    private fun findKeypadButton(snapshot: ScreenSnapshot, labels: List<String>): UiElement? {
        val h = snapshot.screenHeight.coerceAtLeast(2400)
        val clean = TransferResultClassifier.filterOutOverlay(snapshot.elements, driver.getOverlayBounds())
        return clean
            .filter { it.bounds.isValid && it.bounds.centerY > h * 0.50f }
            .firstOrNull { el ->
                val text = el.displayText.trim()
                labels.any { label -> text == label || text.contains(label) }
            }
    }

    private fun findElementByExactOrContains(
        snapshot: ScreenSnapshot,
        labels: List<String>,
        exactFirst: Boolean,
    ): UiElement? {
        val clean = TransferResultClassifier.filterOutOverlay(snapshot.elements, driver.getOverlayBounds())
        if (exactFirst) {
            for (label in labels) {
                clean.firstOrNull { it.displayText.trim() == label }?.let { return it }
            }
        }
        for (label in labels) {
            clean.firstOrNull { it.displayText.trim().contains(label) }?.let { return it }
        }
        return null
    }

    private fun recordResult(
        displayName: String,
        wechatId: String,
        status: FriendStatus,
        matchedHint: String,
        source: ElementSource,
    ) {
        val record = FriendCheckRecord(
            key = CheckResultRepository.computeRecordKey(displayName, wechatId),
            displayName = displayName,
            wechatId = wechatId,
            status = status,
            matchedHint = matchedHint,
            source = source,
            checkedAtMs = driver.nowMs(),
        )
        repository.upsertRecord(record)
    }

    private suspend fun performBatchRest(seconds: Int): Boolean {
        for (remaining in seconds downTo 1) {
            if (stopRequested) return false
            awaitIfPaused()
            if (stopRequested) return false
            emitProgress(
                lifecycle = ScanLifecycleState.PAUSED_REST,
                currentContact = "",
                statusMessage = "防风控休眠中，剩余 ${remaining} 秒…",
                restRemainingSec = remaining,
            )
            driver.delayMs(1000L)
        }
        return !stopRequested
    }

    private suspend fun interruptibleDelay(totalMs: Long) {
        var remaining = totalMs
        while (remaining > 0 && !stopRequested) {
            awaitIfPaused()
            val step = minOf(remaining, 250L)
            driver.delayMs(step)
            remaining -= step
        }
    }

    private suspend fun awaitIfPaused() {
        while (isPaused && !stopRequested) {
            emitProgress(
                lifecycle = ScanLifecycleState.PAUSED_USER,
                currentContact = "",
                statusMessage = "已暂停（点击悬浮条继续）",
            )
            driver.delayMs(300L)
        }
    }

    private fun tripCircuitBreaker(reason: String): ScanLifecycleState {
        onLog("安全熔断：$reason")
        emitProgress(
            lifecycle = ScanLifecycleState.PAUSED_CIRCUIT_BREAKER,
            currentContact = "",
            statusMessage = "已安全熔断：$reason",
            circuitBreakerReason = reason,
        )
        return ScanLifecycleState.PAUSED_CIRCUIT_BREAKER
    }

    private fun emitProgress(
        lifecycle: ScanLifecycleState,
        currentContact: String,
        statusMessage: String,
        restRemainingSec: Int = 0,
        circuitBreakerReason: String = "",
    ) {
        onProgress(
            ScanProgress(
                lifecycle = lifecycle,
                checkedInSession = checkedInSession,
                sessionTarget = sessionTarget,
                currentContact = currentContact,
                statusMessage = statusMessage,
                restRemainingSec = restRemainingSec,
                circuitBreakerReason = circuitBreakerReason,
            ),
        )
    }

    @Suppress("unused")
    private fun sameRow(a: UiElement, b: UiElement): Boolean {
        return abs(a.bounds.centerY - b.bounds.centerY) < 40
    }
}

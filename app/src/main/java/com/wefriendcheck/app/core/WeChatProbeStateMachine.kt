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

/**
 * Strictly read-only real-name bracket probe state machine (v1.2.0).
 *
 * Key guarantees:
 * - Uses 3-layer ContactFilter.extractContactsFromSnapshot (fuzzy system words, top system Y cutoff,
 *   friend-name column X band) so it never taps system rows, avatar text, or right index letters.
 * - Never enters amounts, never taps the numeric keypad, never opens payment password sheets.
 * - Fast return: executes expected rapid Back presses (no intermediate OCR), verifies main screen
 *   once, and rescues via LauncherUI Intent if still nested.
 * - Zero-fling controlled half-page scrollDown pagination so every friend on the next screen is checked.
 * - Non-friend / unexpected pages return SKIPPED without recording UNKNOWN or wasting session quota.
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
            driver.delayMs(1100L)

            if (!ensureContactsTab()) {
                return tripCircuitBreaker("未能定位微信「通讯录」页，请手动切到微信通讯录后重试")
            }

            var unchangedScrollCount = 0
            var previousPageSignature = ""
            var lastLoggedSignature = ""

            while (!stopRequested) {
                awaitIfPaused()
                if (stopRequested) break

                val listSnapshot = captureWithOcrFallbackIfNeeded { snap ->
                    isOnWeChatMainScreen(snap) &&
                        ContactFilter.extractContactsFromSnapshot(snap, driver.getOverlayBounds()).contacts.isNotEmpty()
                }

                PaymentSafetyGuard.evaluateCircuitBreaker(
                    snapshot = listSnapshot,
                    consecutiveUnknowns = consecutiveUnknowns,
                    overlayBounds = driver.getOverlayBounds(),
                )?.let {
                    return tripCircuitBreaker(it)
                }

                val parsed = ContactFilter.extractContactsFromSnapshot(listSnapshot, driver.getOverlayBounds())
                val footerVisible = parsed.footerVisible
                val candidates = parsed.contacts
                val pageSignature = candidates.joinToString("|") { ContactFilter.normalizeNameForCompare(it.displayText) }

                if (pageSignature != lastLoggedSignature) {
                    lastLoggedSignature = pageSignature
                    val preview = candidates.take(6).joinToString("、") { it.displayText }
                    onLog("当前屏识别到 ${candidates.size} 位好友${if (preview.isNotEmpty()) "：$preview" else ""}")
                }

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
                    candidates.forEach { sessionVisitedNames.add(it.displayText.trim()) }

                    if (footerVisible) {
                        onLog("已滚动至通讯录底部，全部可见好友已处理")
                        emitProgress(
                            lifecycle = ScanLifecycleState.COMPLETED,
                            currentContact = "",
                            statusMessage = "检测完成（已到通讯录底部）",
                        )
                        return ScanLifecycleState.COMPLETED
                    }

                    if (pageSignature == previousPageSignature) {
                        unchangedScrollCount++
                    } else {
                        unchangedScrollCount = 0
                    }
                    previousPageSignature = pageSignature

                    if (unchangedScrollCount >= 2) {
                        onLog("连续两次翻页列表无变化，视为已到通讯录底部")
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
                        statusMessage = "翻至下一页通讯录…",
                    )
                    onLog("当前屏好友已处理完，执行零惯性下翻页")
                    val w = listSnapshot.screenWidth.coerceAtLeast(1080)
                    val h = listSnapshot.screenHeight.coerceAtLeast(2344)
                    driver.scrollPageDown(w, h)
                    driver.delayMs(650L)
                    continue
                }

                unchangedScrollCount = 0
                val displayName = nextContact.displayText.trim()
                sessionVisitedNames.add(displayName)

                emitProgress(
                    lifecycle = ScanLifecycleState.RUNNING,
                    currentContact = displayName,
                    statusMessage = "检测中：$displayName",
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
                    // Non-friend / enterprise / whitelist / checkpoint: do NOT increment checkedInSession!
                    continue
                }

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
                        statusMessage = "冷却 ${String.format("%.1f", delay / 1000.0)} 秒…",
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
        // Step 1: Open profile
        emitProgress(ScanLifecycleState.RUNNING, displayName, "打开资料页：$displayName")
        driver.tapElement(contactElement)
        driver.delayMs(650L)
        if (stopRequested) return ProbeOutcome.STOPPED

        val profileSnap = captureWithOcrFallbackIfNeeded { snap ->
            findElementByExactOrContains(snap, listOf("发消息"), exactFirst = true) != null
        }
        PaymentSafetyGuard.evaluateCircuitBreaker(
            snapshot = profileSnap,
            consecutiveUnknowns = consecutiveUnknowns,
            overlayBounds = driver.getOverlayBounds(),
        )?.let {
            tripCircuitBreaker(it)
            return ProbeOutcome.CIRCUIT_BREAK
        }

        val profileClean = TransferResultClassifier.filterOutOverlay(
            profileSnap.elements,
            driver.getOverlayBounds(),
        )
        val wechatId = ContactFilter.extractWeChatId(profileClean)

        if (ContactFilter.isEnterpriseProfile(profileClean)) {
            onLog("跳过企业/非个人联系人：$displayName")
            fastReturnToContactsTab(expectedBacks = 1)
            return ProbeOutcome.SKIPPED
        }

        val sendMsgBtn = findElementByExactOrContains(profileSnap, listOf("发消息"), exactFirst = true)
        if (wechatId.isBlank() && sendMsgBtn == null) {
            onLog("跳过非个人好友页面：$displayName")
            fastReturnToContactsTab(expectedBacks = 1)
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
            fastReturnToContactsTab(expectedBacks = 1)
            return ProbeOutcome.SKIPPED
        }

        if (sendMsgBtn == null) {
            return handleUnknownProbe(
                displayName = displayName,
                wechatId = wechatId,
                hint = "资料页未找到发消息按钮",
                source = if (profileSnap.usedOcrFallback) ElementSource.OCR else ElementSource.ACCESSIBILITY,
                expectedBacks = 1,
            )
        }

        // Step 2: Enter chat
        emitProgress(ScanLifecycleState.RUNNING, displayName, "进入聊天：$displayName")
        driver.tapElement(sendMsgBtn)
        driver.delayMs(650L)
        if (stopRequested) return ProbeOutcome.STOPPED

        val chatSnap = driver.captureScreen(forceOcr = false)
        PaymentSafetyGuard.evaluateCircuitBreaker(
            snapshot = chatSnap,
            consecutiveUnknowns = consecutiveUnknowns,
            overlayBounds = driver.getOverlayBounds(),
        )?.let {
            tripCircuitBreaker(it)
            return ProbeOutcome.CIRCUIT_BREAK
        }

        // Step 3: Expand '+' panel
        emitProgress(ScanLifecycleState.RUNNING, displayName, "展开面板：$displayName")
        if (!tapChatPlusButton(chatSnap)) {
            return handleUnknownProbe(
                displayName = displayName,
                wechatId = wechatId,
                hint = "未找到聊天面板+按钮",
                source = if (chatSnap.usedOcrFallback) ElementSource.OCR else ElementSource.ACCESSIBILITY,
                expectedBacks = 1,
            )
        }
        driver.delayMs(650L)
        if (stopRequested) return ProbeOutcome.STOPPED

        // Step 4: Tap '转账' tile
        val panelSnap = captureWithOcrFallbackIfNeeded { snap ->
            findElementByExactOrContains(snap, listOf("转账"), exactFirst = true) != null
        }
        val transferTile = findElementByExactOrContains(panelSnap, listOf("转账"), exactFirst = true)
        if (transferTile == null) {
            return handleUnknownProbe(
                displayName = displayName,
                wechatId = wechatId,
                hint = "面板中未找到转账入口",
                source = if (panelSnap.usedOcrFallback) ElementSource.OCR else ElementSource.ACCESSIBILITY,
                expectedBacks = 1,
            )
        }

        emitProgress(ScanLifecycleState.RUNNING, displayName, "打开转账页：$displayName")
        driver.tapElement(transferTile)
        driver.delayMs(850L)
        if (stopRequested) return ProbeOutcome.STOPPED

        // Step 5: Inspect transfer header real-name mask ONLY (zero amount entry!)
        emitProgress(ScanLifecycleState.RUNNING, displayName, "查实名括号：$displayName")
        val firstSnap = captureWithOcrFallbackIfNeeded { snap ->
            val cls = TransferResultClassifier.classifyTransferHeader(
                snap,
                displayName,
                driver.getOverlayBounds(),
            )
            cls.status == FriendStatus.NORMAL || cls.status == FriendStatus.RATE_LIMITED
        }

        PaymentSafetyGuard.evaluateCircuitBreaker(
            snapshot = firstSnap,
            consecutiveUnknowns = consecutiveUnknowns,
            overlayBounds = driver.getOverlayBounds(),
        )?.let {
            tripCircuitBreaker(it)
            return ProbeOutcome.CIRCUIT_BREAK
        }

        var result = TransferResultClassifier.classifyTransferHeader(
            snapshot = firstSnap,
            displayName = displayName,
            overlayBounds = driver.getOverlayBounds(),
        )

        if (result.status == FriendStatus.RATE_LIMITED) {
            tripCircuitBreaker("触发微信风控提示：${result.matchedHint}")
            return ProbeOutcome.CIRCUIT_BREAK
        }

        // Wait 900ms and run ONE forced-OCR confirmation capture if first check didn't find real-name mask.
        if (result.status != FriendStatus.NORMAL && !stopRequested) {
            driver.delayMs(900L)
            if (stopRequested) return ProbeOutcome.STOPPED

            val confirmSnap = driver.captureScreen(forceOcr = true)
            PaymentSafetyGuard.evaluateCircuitBreaker(
                snapshot = confirmSnap,
                consecutiveUnknowns = consecutiveUnknowns,
                overlayBounds = driver.getOverlayBounds(),
            )?.let {
                tripCircuitBreaker(it)
                return ProbeOutcome.CIRCUIT_BREAK
            }
            result = TransferResultClassifier.classifyTransferHeader(
                snapshot = confirmSnap,
                displayName = displayName,
                overlayBounds = driver.getOverlayBounds(),
            )
            if (result.status == FriendStatus.RATE_LIMITED) {
                tripCircuitBreaker("触发微信风控提示：${result.matchedHint}")
                return ProbeOutcome.CIRCUIT_BREAK
            }
        }

        recordResult(
            displayName = displayName,
            wechatId = wechatId,
            status = result.status,
            matchedHint = result.matchedHint,
            source = result.source,
        )
        onLog("判定结果：$displayName -> ${result.status.label}（${result.matchedHint} · ${result.source.label}）")

        if (result.status == FriendStatus.UNKNOWN) {
            consecutiveUnknowns++
            runCatching { driver.saveAutoDiagnostic("未判定：$displayName（${result.matchedHint}）") }
        } else {
            consecutiveUnknowns = 0
        }

        // Step 6: Fast return from Transfer page (2 rapid Backs -> single confirm -> optional LauncherUI rescue)
        emitProgress(ScanLifecycleState.RUNNING, displayName, "快速返回通讯录…")
        fastReturnToContactsTab(expectedBacks = 2)

        if (consecutiveUnknowns >= PaymentSafetyGuard.MAX_CONSECUTIVE_UNKNOWNS) {
            tripCircuitBreaker("连续 $consecutiveUnknowns 次未识别到明确结果，已自动暂停")
            return ProbeOutcome.CIRCUIT_BREAK
        }
        return ProbeOutcome.PROBED
    }

    private suspend fun handleUnknownProbe(
        displayName: String,
        wechatId: String,
        hint: String,
        source: ElementSource,
        expectedBacks: Int,
    ): ProbeOutcome {
        onLog("未判定：$displayName（$hint）")
        recordResult(
            displayName = displayName,
            wechatId = wechatId,
            status = FriendStatus.UNKNOWN,
            matchedHint = hint,
            source = source,
        )
        consecutiveUnknowns++
        runCatching { driver.saveAutoDiagnostic("未判定：$displayName（$hint）") }
        fastReturnToContactsTab(expectedBacks = expectedBacks)
        if (consecutiveUnknowns >= PaymentSafetyGuard.MAX_CONSECUTIVE_UNKNOWNS) {
            tripCircuitBreaker("连续 $consecutiveUnknowns 次未识别到明确结果，已自动暂停")
            return ProbeOutcome.CIRCUIT_BREAK
        }
        return ProbeOutcome.PROBED
    }

    private suspend fun ensureContactsTab(): Boolean {
        for (attempt in 1..3) {
            if (stopRequested) return false
            val snap = captureWithOcrFallbackIfNeeded { s ->
                isOnWeChatMainScreen(s)
            }
            if (PaymentSafetyGuard.isNonWeChatForeground(snap.packageName)) {
                return false
            }
            if (isOnWeChatMainScreen(snap)) {
                if (!isContactsHeaderVisible(snap)) {
                    tapContactsTab(snap)
                    driver.delayMs(550L)
                }
                return true
            }
            if (attempt == 1) {
                driver.jumpToWeChatMain()
                driver.delayMs(600L)
            } else {
                driver.pressBack()
                driver.delayMs(550L)
            }
        }
        return false
    }

    /**
     * Fast return: performs expectedBacks rapid Back presses (no intermediate OCR),
     * then checks ONCE whether we're on WeChat's main screen. If still nested, performs
     * a one-shot LauncherUI Intent jump as rescue. NEVER presses Back on the main screen.
     */
    private suspend fun fastReturnToContactsTab(expectedBacks: Int) {
        for (i in 0 until expectedBacks) {
            if (stopRequested) return
            driver.pressBack()
            if (i < expectedBacks - 1) {
                driver.delayMs(280L)
            }
        }
        driver.delayMs(450L)
        if (stopRequested) return

        var snap = captureWithOcrFallbackIfNeeded { s -> isOnWeChatMainScreen(s) }
        if (PaymentSafetyGuard.isNonWeChatForeground(snap.packageName)) {
            return
        }

        if (isOnWeChatMainScreen(snap)) {
            if (!isContactsHeaderVisible(snap)) {
                tapContactsTab(snap)
                driver.delayMs(450L)
            }
            return
        }

        // Rescue: one-shot jump directly to WeChat LauncherUI instead of blind repeated Backs.
        onLog("未直接回到主界面，尝试 LauncherUI 一步直达")
        driver.jumpToWeChatMain()
        driver.delayMs(550L)
        if (stopRequested) return

        snap = captureWithOcrFallbackIfNeeded { s -> isOnWeChatMainScreen(s) }
        if (PaymentSafetyGuard.isNonWeChatForeground(snap.packageName)) {
            return
        }
        if (isOnWeChatMainScreen(snap)) {
            if (!isContactsHeaderVisible(snap)) {
                tapContactsTab(snap)
                driver.delayMs(450L)
            }
            return
        }

        // Final gentle fallback: single Back (e.g. if embedded fragment remained), then re-check.
        driver.pressBack()
        driver.delayMs(450L)
        snap = captureWithOcrFallbackIfNeeded { s -> isOnWeChatMainScreen(s) }
        if (isOnWeChatMainScreen(snap) && !isContactsHeaderVisible(snap)) {
            tapContactsTab(snap)
            driver.delayMs(450L)
        }
    }

    private suspend fun tapContactsTab(snap: ScreenSnapshot) {
        val tab = findBottomTab(snap, "通讯录")
        if (tab != null) {
            driver.tapElement(tab)
            return
        }
        val w = snap.screenWidth.coerceAtLeast(1080)
        val h = snap.screenHeight.coerceAtLeast(2344)
        driver.tap((w * 0.375f).toInt(), (h * 0.945f).toInt())
    }

    private suspend fun tapChatPlusButton(chatSnap: ScreenSnapshot): Boolean {
        val clean = TransferResultClassifier.filterOutOverlay(chatSnap.elements, driver.getOverlayBounds())
        val h = chatSnap.screenHeight.coerceAtLeast(2344)
        val w = chatSnap.screenWidth.coerceAtLeast(1080)

        val byDesc = clean.firstOrNull { el ->
            val d = el.contentDescription.trim()
            val t = el.text.trim()
            el.bounds.centerY > h * 0.80f &&
                (d.contains("更多功能") || d == "更多" || t == "+")
        }
        if (byDesc != null) {
            return driver.tapElement(byDesc)
        }

        val rightmost = clean
            .filter { it.clickable && it.bounds.isValid && it.bounds.centerY > h * 0.80f && it.bounds.centerX > w * 0.78f }
            .maxByOrNull { it.bounds.centerX }
        if (rightmost != null) {
            return driver.tapElement(rightmost)
        }

        val fallbackX = (w * 0.93f).toInt()
        val fallbackY = (h * 0.935f).toInt()
        return driver.tap(fallbackX, fallbackY)
    }

    private suspend fun captureWithOcrFallbackIfNeeded(
        predicate: (ScreenSnapshot) -> Boolean,
    ): ScreenSnapshot {
        val first = driver.captureScreen(forceOcr = false)
        if (predicate(first) || first.usedOcrFallback) {
            return first
        }
        return driver.captureScreen(forceOcr = true)
    }

    private fun isOnWeChatMainScreen(snapshot: ScreenSnapshot): Boolean {
        val h = snapshot.screenHeight.coerceAtLeast(2344)
        val clean = TransferResultClassifier.filterOutOverlay(snapshot.elements, driver.getOverlayBounds())
            .filter { it.bounds.centerY >= h * 0.85f && it.displayText.isNotBlank() }

        val tabLabels = listOf("微信", "通讯录", "发现", "我")
        val matchedTabs = mutableSetOf<String>()
        for (el in clean) {
            val t = el.displayText.replace(" ", "")
            for (label in tabLabels) {
                if (t == label || (t.length <= 16 && t.contains(label))) {
                    matchedTabs.add(label)
                }
            }
        }
        return matchedTabs.size >= 2
    }

    private fun isContactsHeaderVisible(snapshot: ScreenSnapshot): Boolean {
        val h = snapshot.screenHeight.coerceAtLeast(2344)
        val clean = TransferResultClassifier.filterOutOverlay(snapshot.elements, driver.getOverlayBounds())
        val hasTopHeader = clean.any {
            it.displayText.trim() == "通讯录" && it.bounds.centerY < h * 0.18f
        }
        if (hasTopHeader) return true
        return clean.any {
            val t = it.displayText.trim()
            it.bounds.centerY < h * 0.50f &&
                (t.contains("新的朋友") || t.contains("仅聊天") || t.contains("群聊"))
        }
    }

    private fun findBottomTab(snapshot: ScreenSnapshot, label: String): UiElement? {
        val h = snapshot.screenHeight.coerceAtLeast(2344)
        val clean = TransferResultClassifier.filterOutOverlay(snapshot.elements, driver.getOverlayBounds())
        return clean.firstOrNull {
            it.displayText.trim() == label && it.bounds.centerY >= h * 0.85f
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

    private suspend fun tripCircuitBreaker(reason: String): ScanLifecycleState {
        onLog("安全熔断：$reason")
        runCatching { driver.saveAutoDiagnostic("安全熔断：$reason") }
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
}

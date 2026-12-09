package me.liviciana.launcher

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.telephony.TelephonyManager
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

class ShadeAccessibilityService : AccessibilityService() {

    enum class Tile {
        AIRPLANE,
        MOBILE_DATA
    }

    private enum class ToggleStage {
        SEARCHING,
        CLOSING
    }

    private class TileToggleSession(
        val kind: Tile,
        val onDone: (Boolean) -> Unit,
        val startedAtMs: Long,
        val carrierKeywords: List<String>
    ) {
        var stage: ToggleStage = ToggleStage.SEARCHING
        var succeeded: Boolean = false
        var sawQsPanel: Boolean = false
        var scrollAttempts: Int = 0
        var closeAttempts: Int = 0
        var qsDispatchedAtMs: Long = 0L
        var lastScanAtMs: Long = 0L
        var lastScrollAtMs: Long = 0L
        var qsPackageName: String? = null
    }

    private class CandidateResult(
        var bestNode: AccessibilityNodeInfo? = null,
        var bestScore: Int = 0,
        var tileCount: Int = 0
    )

    private var overlay: ShadeOverlay? = null
    private var activeToggle: TileToggleSession? = null

    private var dispatchQsRunnable: Runnable? = null
    private var scanRunnable: Runnable? = null
    private var closeRunnable: Runnable? = null
    private var timeoutRunnable: Runnable? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        overlay?.destroy()
        overlay = ShadeOverlay(this).also { it.attach() }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val session = activeToggle ?: return
        if (event == null || session.stage != ToggleStage.SEARCHING) return
        val type = event.eventType
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) {
            return
        }
        val pkg = event.packageName?.toString()
        if (pkg == packageName) return
        val now = SystemClock.uptimeMillis()
        if (now - session.lastScanAtMs < EVENT_SCAN_THROTTLE_MS) return
        attemptFindAndClickTile(session)
    }

    override fun onInterrupt() {
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        overlay?.onConfigurationChanged()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        teardown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        teardown()
        super.onDestroy()
    }

    private fun teardown() {
        val pending = activeToggle
        activeToggle = null
        cancelToggleCallbacks()
        overlay?.destroy()
        overlay = null
        if (instance === this) {
            instance = null
        }
        if (pending != null) {
            invokeDoneSafely(pending.onDone, false)
        }
    }

    private fun isToggleRunning(): Boolean = activeToggle != null

    private fun openControlCenterInternal() {
        overlay?.openControlCenter()
    }

    private fun openNotificationsInternal() {
        overlay?.openNotifications()
    }

    private fun startToggleSystemTile(kind: Tile, onDone: (Boolean) -> Unit) {
        if (activeToggle != null) {
            invokeDoneSafely(onDone, false)
            return
        }
        val now = SystemClock.uptimeMillis()
        val carriers = if (kind == Tile.MOBILE_DATA) readCarrierKeywords() else emptyList()
        val session = TileToggleSession(kind, onDone, now, carriers)
        activeToggle = session
        overlay?.setSystemPanelPassthrough(true)

        val timeout = Runnable {
            if (activeToggle !== session) return@Runnable
            if (session.closeAttempts < MAX_CLOSE_ATTEMPTS && isSystemPanelOpen(session.qsPackageName)) {
                session.closeAttempts++
                try {
                    performGlobalAction(GLOBAL_ACTION_BACK)
                } catch (_: Throwable) {
                }
            }
            finishToggle(session, session.succeeded)
        }
        timeoutRunnable = timeout
        mainHandler.postDelayed(timeout, TOTAL_TIMEOUT_MS)

        val dispatch = Runnable {
            dispatchQsRunnable = null
            if (activeToggle !== session) return@Runnable
            session.qsDispatchedAtMs = SystemClock.uptimeMillis()
            val opened = try {
                performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            } catch (_: Throwable) {
                false
            }
            if (!opened) {
                finishToggle(session, false)
                return@Runnable
            }
            scheduleScan(session, FIRST_SCAN_DELAY_MS)
        }
        dispatchQsRunnable = dispatch
        mainHandler.postDelayed(dispatch, PASSTHROUGH_SETTLE_MS)
    }

    private fun scheduleScan(session: TileToggleSession, delayMs: Long) {
        scanRunnable?.let { mainHandler.removeCallbacks(it) }
        val runnable = Runnable {
            scanRunnable = null
            attemptFindAndClickTile(session)
        }
        scanRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun attemptFindAndClickTile(session: TileToggleSession) {
        if (activeToggle !== session || session.stage != ToggleStage.SEARCHING) return
        val now = SystemClock.uptimeMillis()
        session.lastScanAtMs = now
        val screenW = screenWidth()
        val screenH = screenHeight()
        val roots = collectSystemUiRoots(screenW, screenH, null)
        try {
            val result = findBestTileNode(roots, session, screenW, screenH)
            if (result.tileCount >= 2 || result.bestNode != null) {
                session.sawQsPanel = true
                if (session.qsPackageName == null) {
                    session.qsPackageName = result.bestNode?.packageName?.toString()
                        ?: roots.firstOrNull()?.packageName?.toString()
                }
            }
            val target = result.bestNode
            if (target != null) {
                val clicked = try {
                    target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                } catch (_: Throwable) {
                    false
                }
                safeRecycle(target)
                if (clicked) {
                    session.succeeded = true
                    beginClosing(session, CLICK_TO_CLOSE_DELAY_MS)
                    return
                }
            }

            val sinceQs = if (session.qsDispatchedAtMs > 0L) now - session.qsDispatchedAtMs else 0L
            val remaining = TOTAL_TIMEOUT_MS - (now - session.startedAtMs)
            if (remaining <= CLOSE_RESERVE_MS) {
                if (session.sawQsPanel || roots.isNotEmpty()) {
                    beginClosing(session, 0L)
                } else {
                    finishToggle(session, false)
                }
                return
            }

            if (session.sawQsPanel) {
                val initialReady = session.scrollAttempts == 0 && sinceQs >= INITIAL_SCROLL_WAIT_MS
                val afterScrollReady = session.scrollAttempts > 0 &&
                    now - session.lastScrollAtMs >= SCROLL_SETTLE_MS
                if (initialReady || afterScrollReady) {
                    if (session.scrollAttempts >= MAX_SCROLL_ATTEMPTS) {
                        beginClosing(session, 0L)
                        return
                    }
                    val scrollable = findScrollableQsNode(roots, screenW, screenH)
                    if (scrollable == null) {
                        beginClosing(session, 0L)
                        return
                    }
                    val scrolled = try {
                        scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                    } catch (_: Throwable) {
                        false
                    }
                    safeRecycle(scrollable)
                    if (scrolled) {
                        session.scrollAttempts++
                        session.lastScrollAtMs = now
                    } else {
                        beginClosing(session, 0L)
                        return
                    }
                }
            } else if (sinceQs >= QS_OPEN_WAIT_LIMIT_MS) {
                finishToggle(session, false)
                return
            }
        } finally {
            recycleAll(roots)
        }
        if (activeToggle === session && session.stage == ToggleStage.SEARCHING) {
            scheduleScan(session, SCAN_POLL_INTERVAL_MS)
        }
    }

    private fun beginClosing(session: TileToggleSession, delayMs: Long) {
        if (activeToggle !== session) return
        session.stage = ToggleStage.CLOSING
        scanRunnable?.let { mainHandler.removeCallbacks(it) }
        scanRunnable = null
        scheduleCloseStep(session, delayMs)
    }

    private fun scheduleCloseStep(session: TileToggleSession, delayMs: Long) {
        closeRunnable?.let { mainHandler.removeCallbacks(it) }
        val runnable = Runnable {
            closeRunnable = null
            runCloseStep(session)
        }
        closeRunnable = runnable
        if (delayMs <= 0L) {
            mainHandler.post(runnable)
        } else {
            mainHandler.postDelayed(runnable, delayMs)
        }
    }

    private fun runCloseStep(session: TileToggleSession) {
        if (activeToggle !== session) return
        if (!isSystemPanelOpen(session.qsPackageName)) {
            finishToggle(session, session.succeeded)
            return
        }
        if (session.closeAttempts >= MAX_CLOSE_ATTEMPTS) {
            finishToggle(session, session.succeeded)
            return
        }
        session.closeAttempts++
        try {
            performGlobalAction(GLOBAL_ACTION_BACK)
        } catch (_: Throwable) {
        }
        scheduleCloseStep(session, CLOSE_RETRY_DELAY_MS)
    }

    private fun finishToggle(session: TileToggleSession, success: Boolean) {
        if (activeToggle !== session) return
        activeToggle = null
        cancelToggleCallbacks()
        overlay?.setSystemPanelPassthrough(false)
        invokeDoneSafely(session.onDone, success)
    }

    private fun cancelToggleCallbacks() {
        dispatchQsRunnable?.let { mainHandler.removeCallbacks(it) }
        dispatchQsRunnable = null
        scanRunnable?.let { mainHandler.removeCallbacks(it) }
        scanRunnable = null
        closeRunnable?.let { mainHandler.removeCallbacks(it) }
        closeRunnable = null
        timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        timeoutRunnable = null
    }

    private fun isSystemPanelOpen(expectedPackage: String?): Boolean {
        val screenW = screenWidth()
        val screenH = screenHeight()
        val roots = collectSystemUiRoots(screenW, screenH, expectedPackage ?: SYSTEM_UI_PACKAGE)
        try {
            return roots.isNotEmpty()
        } finally {
            recycleAll(roots)
        }
    }

    private fun collectSystemUiRoots(
        screenW: Int,
        screenH: Int,
        requiredPackage: String?
    ): List<AccessibilityNodeInfo> {
        val primary = ArrayList<AccessibilityNodeInfo>(2)
        val secondary = ArrayList<AccessibilityNodeInfo>(2)
        val seenWindowIds = HashSet<Int>(4)
        val minShadeHeight = minOf(dp(160), (screenH * 0.28f).toInt()).coerceAtLeast(dp(96))
        val rect = Rect()

        val allWindows = try {
            windows
        } catch (_: Throwable) {
            null
        }
        if (allWindows != null) {
            for (window in allWindows) {
                if (window.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
                val root = try {
                    window.root
                } catch (_: Throwable) {
                    null
                } ?: continue
                val pkg = root.packageName?.toString()
                if (pkg == packageName) {
                    safeRecycle(root)
                    continue
                }
                val isSystemUi = pkg == SYSTEM_UI_PACKAGE
                val isSystemType = window.type == AccessibilityWindowInfo.TYPE_SYSTEM
                val packageMatches = if (requiredPackage != null) {
                    pkg == requiredPackage || isSystemUi ||
                        (isSystemType && pkg?.contains("systemui", ignoreCase = true) == true)
                } else {
                    isSystemUi || isSystemType
                }
                if (!packageMatches) {
                    safeRecycle(root)
                    continue
                }
                rect.setEmpty()
                try {
                    window.getBoundsInScreen(rect)
                } catch (_: Throwable) {
                }
                if (rect.height() < minShadeHeight) {
                    rect.setEmpty()
                    root.getBoundsInScreen(rect)
                }
                if (rect.height() < minShadeHeight || !hasVisibleBodyContent(root, screenW, screenH)) {
                    safeRecycle(root)
                    continue
                }
                seenWindowIds.add(window.id)
                if (isSystemUi || pkg == requiredPackage) {
                    primary.add(root)
                } else {
                    secondary.add(root)
                }
            }
        }

        val result = ArrayList<AccessibilityNodeInfo>(primary.size + secondary.size + 1)
        result.addAll(primary)
        result.addAll(secondary)

        if (result.isEmpty()) {
            val active = try {
                rootInActiveWindow
            } catch (_: Throwable) {
                null
            }
            if (active != null) {
                val pkg = active.packageName?.toString()
                rect.setEmpty()
                active.getBoundsInScreen(rect)
                val targetPkg = requiredPackage ?: SYSTEM_UI_PACKAGE
                val valid = (pkg == SYSTEM_UI_PACKAGE || pkg == targetPkg) &&
                    pkg != packageName &&
                    !seenWindowIds.contains(active.windowId) &&
                    rect.height() >= minShadeHeight &&
                    hasVisibleBodyContent(active, screenW, screenH)
                if (valid) {
                    result.add(active)
                } else {
                    safeRecycle(active)
                }
            }
        }
        return result
    }

    private fun hasVisibleBodyContent(root: AccessibilityNodeInfo, screenW: Int, screenH: Int): Boolean {
        val topGuard = getStatusBarHeight() + dp(12)
        val bottomGuard = screenH - dp(60)
        val maxWidgetHeight = (screenH * 0.85f).toInt()
        val rect = Rect()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addLast(copyNode(root))
        var visited = 0
        var found = false
        try {
            while (queue.isNotEmpty() && visited < 160) {
                val node = queue.removeFirst()
                val isRootNode = visited == 0
                visited++
                try {
                    if (!node.isVisibleToUser) continue
                    rect.setEmpty()
                    node.getBoundsInScreen(rect)
                    if (rect.width() <= 0 || rect.height() <= 0) continue
                    if (rect.right <= 0 || rect.left >= screenW || rect.bottom <= 0 || rect.top >= screenH) {
                        continue
                    }
                    val cy = rect.centerY()
                    if (!isRootNode &&
                        rect.height() < maxWidgetHeight &&
                        cy > topGuard &&
                        cy < bottomGuard &&
                        (isClickableTarget(node) || !node.text.isNullOrBlank() || !node.contentDescription.isNullOrBlank())
                    ) {
                        found = true
                        break
                    }
                    val count = node.childCount
                    for (i in 0 until count) {
                        val child = node.getChild(i) ?: continue
                        queue.addLast(child)
                    }
                } finally {
                    safeRecycle(node)
                }
            }
        } finally {
            while (queue.isNotEmpty()) {
                safeRecycle(queue.removeFirst())
            }
        }
        return found
    }

    private fun findBestTileNode(
        roots: List<AccessibilityNodeInfo>,
        session: TileToggleSession,
        screenW: Int,
        screenH: Int
    ): CandidateResult {
        val result = CandidateResult()
        for (root in roots) {
            traverseForTile(root, session, screenW, screenH, 0, result)
        }
        return result
    }

    private fun traverseForTile(
        node: AccessibilityNodeInfo,
        session: TileToggleSession,
        screenW: Int,
        screenH: Int,
        depth: Int,
        result: CandidateResult
    ) {
        if (depth > MAX_TREE_DEPTH || !node.isVisibleToUser) return
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() > 0 && rect.height() > 0) {
            if (rect.right <= 0 || rect.left >= screenW || rect.bottom <= 0 || rect.top >= screenH) {
                return
            }
        }

        val clickable = isClickableTarget(node)
        val tileSized = isTileSized(rect, screenW, screenH)
        val inBody = isInQsBody(rect, screenH)
        val excludedId = isExcludedSystemUiId(node)

        if (clickable && tileSized && inBody && !excludedId) {
            result.tileCount++
            val ownText = collectOwnText(node)
            val subtreeText = collectSubtreeText(node, 3, 12)
            val score = scoreTileMatch(
                session.kind,
                ownText,
                subtreeText,
                session.carrierKeywords,
                node
            )
            if (score > result.bestScore) {
                safeRecycle(result.bestNode)
                result.bestNode = copyNode(node)
                result.bestScore = score
            }
        } else if (!clickable && inBody && !excludedId) {
            val ownText = collectOwnText(node)
            if (ownText.isNotEmpty() && scoreRawText(session.kind, ownText, session.carrierKeywords) > 0) {
                val resolved = resolveClickableForLabel(node, screenW, screenH)
                if (resolved != null) {
                    val targetOwn = collectOwnText(resolved)
                    val targetSubtree = buildString {
                        val sub = collectSubtreeText(resolved, 3, 12)
                        if (sub.isNotEmpty()) append(sub)
                        if (ownText.isNotEmpty()) {
                            if (isNotEmpty()) append(' ')
                            append(ownText)
                        }
                    }
                    val score = scoreTileMatch(
                        session.kind,
                        targetOwn,
                        targetSubtree,
                        session.carrierKeywords,
                        resolved
                    ) - 10
                    if (score > result.bestScore) {
                        safeRecycle(result.bestNode)
                        result.bestNode = resolved
                        result.bestScore = score
                    } else {
                        safeRecycle(resolved)
                    }
                }
            }
        }

        val childCount = node.childCount
        for (i in 0 until childCount) {
            val child = node.getChild(i) ?: continue
            try {
                traverseForTile(child, session, screenW, screenH, depth + 1, result)
            } finally {
                safeRecycle(child)
            }
        }
    }

    private fun resolveClickableForLabel(
        node: AccessibilityNodeInfo,
        screenW: Int,
        screenH: Int
    ): AccessibilityNodeInfo? {
        var current = node.parent
        var steps = 0
        var siblingCandidate: AccessibilityNodeInfo? = null
        val rect = Rect()
        while (current != null && steps < 4) {
            steps++
            rect.setEmpty()
            current.getBoundsInScreen(rect)
            val validSize = isTileSized(rect, screenW, screenH) && isInQsBody(rect, screenH)
            if (validSize && !isExcludedSystemUiId(current)) {
                if (isClickableTarget(current)) {
                    safeRecycle(siblingCandidate)
                    return current
                }
                if (siblingCandidate == null && steps <= 2) {
                    siblingCandidate = findClickableChildInTile(current, screenW, screenH)
                }
            }
            val next = current.parent
            safeRecycle(current)
            current = next
        }
        safeRecycle(current)
        return siblingCandidate
    }

    private fun findClickableChildInTile(
        container: AccessibilityNodeInfo,
        screenW: Int,
        screenH: Int
    ): AccessibilityNodeInfo? {
        val rect = Rect()
        val count = container.childCount
        for (i in 0 until count) {
            val child = container.getChild(i) ?: continue
            rect.setEmpty()
            child.getBoundsInScreen(rect)
            if (child.isVisibleToUser &&
                isClickableTarget(child) &&
                isTileSized(rect, screenW, screenH) &&
                isInQsBody(rect, screenH) &&
                !isExcludedSystemUiId(child)
            ) {
                return child
            }
            safeRecycle(child)
        }
        return null
    }

    private fun findScrollableQsNode(
        roots: List<AccessibilityNodeInfo>,
        screenW: Int,
        screenH: Int
    ): AccessibilityNodeInfo? {
        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = Int.MIN_VALUE
        for (root in roots) {
            val candidate = findBestScrollableInTree(root, screenW, screenH, 0)
            if (candidate != null) {
                if (candidate.second > bestScore) {
                    safeRecycle(bestNode)
                    bestNode = candidate.first
                    bestScore = candidate.second
                } else {
                    safeRecycle(candidate.first)
                }
            }
        }
        return bestNode
    }

    private fun findBestScrollableInTree(
        node: AccessibilityNodeInfo,
        screenW: Int,
        screenH: Int,
        depth: Int
    ): Pair<AccessibilityNodeInfo, Int>? {
        if (depth > MAX_TREE_DEPTH || !node.isVisibleToUser) return null
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() > 0 && rect.height() > 0) {
            if (rect.right <= 0 || rect.left >= screenW || rect.bottom <= 0 || rect.top >= screenH) {
                return null
            }
        }

        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = Int.MIN_VALUE

        if (canScrollForward(node)) {
            val id = normalizeText(node.viewIdResourceName)
            val cls = normalizeText(node.className)
            var score = 0
            if (id.contains("qs_pager") || id.contains("tile_pager") || id.contains("paged_tile")) {
                score += 500
            } else if (id.contains("qs") || id.contains("tile") || id.contains("quick_settings")) {
                score += 300
            }
            if (cls.contains("viewpager") || cls.contains("pagedtile")) {
                score += 200
            }
            if (id.contains("notification") || id.contains("media") || id.contains("brightness") || id.contains("volume")) {
                score -= 400
            }
            if (rect.top < (screenH * 0.65f).toInt()) {
                score += 50
            }
            if (score > -100) {
                bestNode = copyNode(node)
                bestScore = score
            }
        }

        val count = node.childCount
        for (i in 0 until count) {
            val child = node.getChild(i) ?: continue
            try {
                val childResult = findBestScrollableInTree(child, screenW, screenH, depth + 1)
                if (childResult != null) {
                    if (childResult.second > bestScore) {
                        safeRecycle(bestNode)
                        bestNode = childResult.first
                        bestScore = childResult.second
                    } else {
                        safeRecycle(childResult.first)
                    }
                }
            } finally {
                safeRecycle(child)
            }
        }

        val winner = bestNode ?: return null
        return winner to bestScore
    }

    private fun scoreTileMatch(
        kind: Tile,
        ownText: String,
        subtreeText: String,
        carrierKeywords: List<String>,
        node: AccessibilityNodeInfo
    ): Int {
        val combined = if (subtreeText.isNotEmpty()) subtreeText else ownText
        if (combined.isEmpty()) return 0
        if (kind == Tile.MOBILE_DATA && hasMobileDataExclusion(combined)) return 0

        val ownScore = scoreRawText(kind, ownText, carrierKeywords)
        val combinedScore = scoreRawText(kind, combined, carrierKeywords)
        val base = when {
            ownScore > 0 && ownScore >= combinedScore -> ownScore + 50
            combinedScore > 0 -> combinedScore
            else -> 0
        }
        if (base <= 0) return 0

        var bonus = 0
        val cls = normalizeText(node.className)
        if (cls.endsWith("switch") || node.isCheckable) {
            bonus += 40
        }
        val id = normalizeText(node.viewIdResourceName)
        if (id.contains("tile") || id.contains("qs")) {
            bonus += 20
        }
        if (id.contains("label_group") || id.contains("expand")) {
            bonus -= 25
        }
        return base + bonus
    }

    private fun scoreRawText(kind: Tile, text: String, carrierKeywords: List<String>): Int {
        if (text.isEmpty()) return 0
        return when (kind) {
            Tile.AIRPLANE -> {
                if (AIRPLANE_KEYWORDS.any { text.contains(it) }) 1000 else 0
            }
            Tile.MOBILE_DATA -> {
                if (hasMobileDataExclusion(text)) return 0
                if (MOBILE_DATA_PRIMARY_KEYWORDS.any { text.contains(it) }) return 1000
                if (MOBILE_DATA_SECONDARY_PHRASES.any { text.contains(it) } ||
                    containsWholeWord(text, "data") ||
                    containsWholeWord(text, "veri")
                ) {
                    return 700
                }
                if (carrierKeywords.any { it.length >= 2 && text.contains(it) }) return 500
                if (SIM_OPERATOR_PHRASES.any { text.contains(it) } ||
                    SIM_OPERATOR_WORDS.any { containsWholeWord(text, it) }
                ) {
                    return 400
                }
                0
            }
        }
    }

    private fun hasMobileDataExclusion(text: String): Boolean {
        return MOBILE_DATA_EXCLUSIONS.any { text.contains(it) }
    }

    private fun collectOwnText(node: AccessibilityNodeInfo): String {
        val sb = StringBuilder()
        appendNormalized(sb, node.contentDescription)
        appendNormalized(sb, node.text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            appendNormalized(sb, node.stateDescription)
        }
        return sb.toString()
    }

    private fun collectSubtreeText(
        root: AccessibilityNodeInfo,
        maxDepth: Int,
        maxNodes: Int
    ): String {
        val sb = StringBuilder()
        var visited = 0
        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            if (visited >= maxNodes) return
            visited++
            appendNormalized(sb, node.contentDescription)
            appendNormalized(sb, node.text)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                appendNormalized(sb, node.stateDescription)
            }
            if (depth >= maxDepth) return
            val count = node.childCount
            for (i in 0 until count) {
                if (visited >= maxNodes) break
                val child = node.getChild(i) ?: continue
                try {
                    walk(child, depth + 1)
                } finally {
                    safeRecycle(child)
                }
            }
        }
        walk(root, 0)
        return sb.toString()
    }

    private fun appendNormalized(sb: StringBuilder, raw: CharSequence?) {
        val norm = normalizeText(raw).trim()
        if (norm.isEmpty()) return
        if (sb.isNotEmpty()) sb.append(' ')
        sb.append(norm)
    }

    private fun isClickableTarget(node: AccessibilityNodeInfo): Boolean {
        if (!node.isEnabled) return false
        if (node.isClickable) return true
        return node.actionList?.any {
            it.id == AccessibilityNodeInfo.ACTION_CLICK
        } == true
    }

    private fun canScrollForward(node: AccessibilityNodeInfo): Boolean {
        if (!node.isEnabled) return false
        val hasAction = node.actionList?.any {
            it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } == true
        return hasAction || node.isScrollable
    }

    private fun isTileSized(rect: Rect, screenW: Int, screenH: Int): Boolean {
        val minDim = dp(24)
        val maxW = (screenW * 0.82f).toInt()
        val maxH = (screenH * 0.42f).toInt()
        return rect.width() >= minDim &&
            rect.height() >= minDim &&
            rect.width() <= maxW &&
            rect.height() <= maxH
    }

    private fun isInQsBody(rect: Rect, screenH: Int): Boolean {
        val topGuard = getStatusBarHeight() + dp(4)
        val bottomGuard = screenH - dp(48)
        return rect.bottom > topGuard && rect.top < bottomGuard
    }

    private fun isExcludedSystemUiId(node: AccessibilityNodeInfo): Boolean {
        val id = normalizeText(node.viewIdResourceName)
        if (id.isEmpty()) return false
        return EXCLUDED_VIEW_IDS.any { id.contains(it) }
    }

    private fun readCarrierKeywords(): List<String> {
        val result = LinkedHashSet<String>()
        try {
            val tm = getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            if (tm != null) {
                val net = normalizeText(tm.networkOperatorName).trim()
                if (net.length >= 2) result.add(net)
                val sim = normalizeText(tm.simOperatorName).trim()
                if (sim.length >= 2) result.add(sim)
            }
        } catch (_: Throwable) {
        }
        return result.toList()
    }

    private fun getStatusBarHeight(): Int {
        return try {
            val resId = resources.getIdentifier("status_bar_height", "dimen", "android")
            if (resId > 0) resources.getDimensionPixelSize(resId) else dp(24)
        } catch (_: Throwable) {
            dp(24)
        }
    }

    private fun screenWidth(): Int {
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        val measured = try {
            if (wm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                wm.currentWindowMetrics.bounds.width()
            } else if (wm != null) {
                val dm = DisplayMetrics()
                @Suppress("DEPRECATION")
                wm.defaultDisplay.getRealMetrics(dm)
                dm.widthPixels
            } else {
                0
            }
        } catch (_: Throwable) {
            0
        }
        return measured.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
    }

    private fun screenHeight(): Int {
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        val measured = try {
            if (wm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                wm.currentWindowMetrics.bounds.height()
            } else if (wm != null) {
                val dm = DisplayMetrics()
                @Suppress("DEPRECATION")
                wm.defaultDisplay.getRealMetrics(dm)
                dm.heightPixels
            } else {
                0
            }
        } catch (_: Throwable) {
            0
        }
        return measured.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    @Suppress("DEPRECATION")
    private fun copyNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo {
        return AccessibilityNodeInfo.obtain(node)
    }

    @Suppress("DEPRECATION")
    private fun safeRecycle(node: AccessibilityNodeInfo?) {
        if (node == null) return
        try {
            node.recycle()
        } catch (_: Throwable) {
        }
    }

    private fun recycleAll(nodes: List<AccessibilityNodeInfo>) {
        for (node in nodes) {
            safeRecycle(node)
        }
    }

    private fun invokeDoneSafely(onDone: (Boolean) -> Unit, result: Boolean) {
        try {
            onDone(result)
        } catch (_: Throwable) {
        }
    }

    companion object {
        @Volatile
        var instance: ShadeAccessibilityService? = null

        private val mainHandler = Handler(Looper.getMainLooper())

        private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
        private const val TOTAL_TIMEOUT_MS = 2500L
        private const val PASSTHROUGH_SETTLE_MS = 30L
        private const val FIRST_SCAN_DELAY_MS = 120L
        private const val SCAN_POLL_INTERVAL_MS = 120L
        private const val EVENT_SCAN_THROTTLE_MS = 60L
        private const val INITIAL_SCROLL_WAIT_MS = 240L
        private const val SCROLL_SETTLE_MS = 320L
        private const val QS_OPEN_WAIT_LIMIT_MS = 1400L
        private const val CLOSE_RESERVE_MS = 450L
        private const val CLICK_TO_CLOSE_DELAY_MS = 250L
        private const val CLOSE_RETRY_DELAY_MS = 300L
        private const val MAX_SCROLL_ATTEMPTS = 3
        private const val MAX_CLOSE_ATTEMPTS = 3
        private const val MAX_TREE_DEPTH = 24

        private val AIRPLANE_KEYWORDS = arrayOf(
            "airplane",
            "uçak",
            "ucak",
            "flight"
        )

        private val MOBILE_DATA_PRIMARY_KEYWORDS = arrayOf(
            "mobile data",
            "mobil veri",
            "cellular data",
            "hücresel veri",
            "hucresel veri",
            "cellular",
            "hücresel",
            "hucresel"
        )

        private val MOBILE_DATA_SECONDARY_PHRASES = arrayOf(
            "data connection",
            "veri bağlant",
            "veri baglant",
            "mobile network",
            "mobil ağ",
            "mobil ag"
        )

        private val SIM_OPERATOR_PHRASES = arrayOf(
            "sim 1",
            "sim 2",
            "sim1",
            "sim2",
            "sim kart",
            "sim card",
            "turkcell",
            "vodafone",
            "türk telekom",
            "turk telekom",
            "tt mobil",
            "bimcell",
            "pttcell",
            "teknosacell",
            "netgsm",
            "avea"
        )

        private val SIM_OPERATOR_WORDS = arrayOf(
            "sim",
            "4.5g",
            "4g",
            "5g",
            "lte"
        )

        private val MOBILE_DATA_EXCLUSIONS = arrayOf(
            "saver",
            "tasarruf",
            "hotspot",
            "erişim noktası",
            "erisim noktasi",
            "tether",
            "roaming",
            "dolaşım",
            "dolasim",
            "wifi",
            "wi-fi",
            "bluetooth",
            "airplane",
            "uçak",
            "ucak",
            "flight",
            "usage",
            "kullanım",
            "kullanim",
            "warning",
            "uyarı",
            "uyari",
            "battery",
            "pil",
            "vpn",
            "nfc",
            "cast",
            "location",
            "konum",
            "flashlight",
            "fener"
        )

        private val EXCLUDED_VIEW_IDS = arrayOf(
            "carrier",
            "status_bar",
            "header",
            "footer",
            "clock",
            "battery",
            "notification",
            "media",
            "brightness",
            "volume"
        )

        fun isTileToggleInProgress(): Boolean = instance?.isToggleRunning() == true

        fun toggleSystemTile(kind: Tile, onDone: (Boolean) -> Unit) {
            val run = {
                val service = instance
                if (service == null) {
                    onDone(false)
                } else {
                    service.startToggleSystemTile(kind, onDone)
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                run()
            } else {
                mainHandler.post(run)
            }
        }

        fun openControlCenter() {
            val service = instance ?: return
            if (Looper.myLooper() == Looper.getMainLooper()) {
                service.openControlCenterInternal()
            } else {
                mainHandler.post { instance?.openControlCenterInternal() }
            }
        }

        fun openNotifications() {
            val service = instance ?: return
            if (Looper.myLooper() == Looper.getMainLooper()) {
                service.openNotificationsInternal()
            } else {
                mainHandler.post { instance?.openNotificationsInternal() }
            }
        }

        private fun normalizeText(raw: CharSequence?): String {
            if (raw.isNullOrBlank()) return ""
            val sb = StringBuilder(raw.length)
            for (ch in raw) {
                when (ch) {
                    'İ', 'I', 'ı' -> sb.append('i')
                    'Ç' -> sb.append('ç')
                    'Ğ' -> sb.append('ğ')
                    'Ö' -> sb.append('ö')
                    'Ş' -> sb.append('ş')
                    'Ü' -> sb.append('ü')
                    else -> sb.append(ch.lowercaseChar())
                }
            }
            return sb.toString()
        }

        private fun containsWholeWord(text: String, word: String): Boolean {
            if (text.isEmpty() || word.isEmpty()) return false
            var index = text.indexOf(word)
            while (index >= 0) {
                val beforeOk = index == 0 || !text[index - 1].isLetterOrDigit()
                val afterIndex = index + word.length
                val afterOk = afterIndex >= text.length || !text[afterIndex].isLetterOrDigit()
                if (beforeOk && afterOk) return true
                index = text.indexOf(word, index + 1)
            }
            return false
        }
    }
}

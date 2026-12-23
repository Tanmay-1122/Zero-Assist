package com.zeroclaw.android.service.devicecontrol

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.zeroclaw.android.ZeroClawApplication
import com.zeroclaw.android.service.routine.AppOpenTriggerHub
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Endpoints for the fallback scroll swipe used when no node exposes a scroll action. */
internal data class ScrollSwipePath(
    val startX: Float,
    val startY: Float,
    val endX: Float,
    val endY: Float,
)

class DeviceControlAccessibilityService : AccessibilityService(), DeviceControlServiceBridge {

    companion object {
        private const val TAG = "DeviceControlA11y"
        private const val IME_SETTLE_MS = 120L
        private const val TYPE_TEXT_RETRY_DELAY_MS = 80L
        private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
        private const val SCROLL_GESTURE_DURATION_MS = 300L

        @Volatile private var current: DeviceControlAccessibilityService? = null
        private val _connected = MutableStateFlow(false)
        val connected = _connected.asStateFlow()
        fun instance(): DeviceControlAccessibilityService? = current
        fun isRunning(): Boolean = current != null

        /**
         * True when the user has enabled this accessibility service in
         * Android Settings (even if the service has not reconnected yet).
         */
        fun isEnabledInSettings(context: Context): Boolean = runCatching {
            val component = ComponentName(context, DeviceControlAccessibilityService::class.java)
            val expectedFull = component.flattenToString()
            val expectedShort =
                "${component.packageName}/.${component.className.removePrefix(component.packageName + ".")}"
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ).orEmpty()
            enabled.split(':').any { entry ->
                val trimmed = entry.trim()
                trimmed.equals(expectedFull, ignoreCase = true) ||
                    trimmed.equals(expectedShort, ignoreCase = true)
            }
        }.getOrDefault(false)

        /** True when the service is enabled in settings or currently connected. */
        fun isEnabledOrConnected(context: Context): Boolean =
            current != null || isEnabledInSettings(context)

        private val IME_PACKAGE_HINTS = listOf(
            "inputmethod",
            "keyboard",
            "swiftkey",
            "gboard",
            "honeyboard",
        )
        private val IME_ACTION_ID_PATTERN = Regex(
            """(?:^|[_:/-])(?:ime_?action|enter|send|search|go|done|submit)(?:$|[_:/-])""",
            RegexOption.IGNORE_CASE,
        )
        private val IME_ACTION_TEXT_PATTERN = Regex(
            """^(?:enter|send|search|go|done|ok|return|submit)$""",
            RegexOption.IGNORE_CASE,
        )

        /** True when [pkg] belongs to an IME rather than an app window. */
        internal fun isImePackage(pkg: String?): Boolean {
            if (pkg.isNullOrBlank()) return false
            val lower = pkg.lowercase()
            return IME_PACKAGE_HINTS.any { lower.contains(it) }
        }

        /**
         * Filters to application windows and orders them with the active and
         * focused window first. IME, system UI, split-screen, and overlay
         * windows are excluded from normal app snapshots.
         */
        internal fun sortApplicationWindows(
            windows: List<AccessibilityWindowInfo>,
        ): List<AccessibilityWindowInfo> = filterApplicationWindows(windows)
            .sortedWith(
                compareByDescending<AccessibilityWindowInfo> { it.isActive }
                    .thenByDescending { it.isFocused }
                    .thenByDescending { it.layer }
            )

        /**
         * Keeps only application windows. Kept separate from sorting so window
         * filtering has no Android-framework ordering dependencies in unit tests.
         */
        internal fun filterApplicationWindows(
            windows: List<AccessibilityWindowInfo>,
        ): List<AccessibilityWindowInfo> =
            windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }

        /** True when an event from [eventPackage] should be allowed to wake
         *  UI-change waiters or update the foreground package cache. */
        internal fun isRelevantEventPackage(eventPackage: String?): Boolean =
            !eventPackage.isNullOrBlank() && !isImePackage(eventPackage)

        /**
         * Returns [eventPackage] when it is non-blank and differs from
         * [lastPackage], or null when there is no foreground transition.
         */
        internal fun nextWindowPackage(
            lastPackage: String?,
            eventPackage: String?,
        ): String? = eventPackage?.takeIf { it.isNotBlank() && it != lastPackage }

        /**
         * True when a package can be used as application-content fallback when
         * the interactive window list has no usable application roots. IMEs
         * and System UI overlays are never treated as app content.
         */
        internal fun isUsableFallbackRootPackage(pkg: String?): Boolean {
            if (pkg.isNullOrBlank()) return false
            if (isImePackage(pkg)) return false
            return pkg != SYSTEM_UI_PACKAGE
        }

        /**
         * Validates the root of the currently active window before it is used
         * as a fallback for missing application-window roots. When application
         * windows are present, the active root must belong to one of them so a
         * system overlay cannot silently become the snapshot target.
         */
        internal fun isAllowedActiveRoot(
            packageName: String?,
            windowId: Int,
            appWindowIds: Set<Int>,
        ): Boolean {
            if (!isUsableFallbackRootPackage(packageName)) return false
            if (appWindowIds.isNotEmpty() && windowId != -1 && windowId !in appWindowIds) return false
            return true
        }

        /**
         * Scores a cached node for a click_text target. Exact labels always
         * win; prefix matches are preferred over loose substrings so a long
         * description cannot shadow the actual control.
         */
        internal fun scoreCachedTextMatch(
            target: String,
            text: String,
            contentDescription: String,
            clickable: Boolean,
        ): Int {
            val labels = listOf(text, contentDescription).filter { it.isNotBlank() }
            if (labels.isEmpty()) return 0
            var best = 0
            for (label in labels) {
                val score = when {
                    label.equals(target, true) -> 100
                    label.startsWith(target, true) -> 60
                    label.contains(target, true) -> 40
                    else -> 0
                }
                if (score > best) best = score
            }
            if (best == 0) return 0
            if (clickable) best += 20
            return best
        }

        /** Returns the best cached click target, or null when none is usable. */
        internal fun bestCachedTextMatch(
            target: String,
            nodes: List<UiNodeSnapshot>,
        ): UiNodeSnapshot? = nodes.asSequence()
            .filter { it.enabled && !it.bounds.isEmpty }
            .map { node ->
                node to scoreCachedTextMatch(
                    target = target,
                    text = node.text,
                    contentDescription = node.contentDescription,
                    clickable = node.clickable,
                )
            }
            .filter { it.second > 0 }
            .maxByOrNull { it.second }
            ?.first

        /**
         * Endpoints for the swipe used when no accessibility node exposes a
         * scroll action. DOWN scrolls content down (finger moves up); UP moves
         * the finger down so earlier content is revealed.
         */
        internal fun scrollSwipePath(
            direction: DeviceAction.Direction,
            width: Int,
            height: Int,
        ): ScrollSwipePath {
            val x = width / 2f
            val top = height * 0.30f
            val bottom = height * 0.72f
            return if (direction == DeviceAction.Direction.DOWN) {
                ScrollSwipePath(startX = x, startY = bottom, endX = x, endY = top)
            } else {
                ScrollSwipePath(startX = x, startY = top, endX = x, endY = bottom)
            }
        }
    }

    // ── Event-driven waiting infrastructure ──────────────────────────

    /** Monotonic counter incremented on meaningful accessibility events. */
    private val eventCounter = AtomicLong(0)

    /**
     * Pending waiters for UI changes. Keyed by a caller-defined tag.
     * Each waiter is completed when a relevant event fires.
     */
    private val waiters = ConcurrentHashMap<String, CompletableDeferred<Long>>()

    /** Last known foreground package from an application window. */
    @Volatile private var lastApplicationPackage: String? = null

    /** Last package reported by a TYPE_WINDOW_STATE_CHANGED event. */
    @Volatile private var lastWindowPackage: String? = null

    /** Register a one-shot waiter that completes on the next meaningful event. */
    override fun onNextUiChange(tag: String): CompletableDeferred<Long> {
        val deferred = CompletableDeferred<Long>()
        waiters[tag] = deferred
        return deferred
    }

    /** Cancel a pending waiter. */
    override fun cancelWait(tag: String) {
        waiters.remove(tag)
    }

    /** Cancel all pending waiters. */
    fun cancelAllWaits() {
        waiters.clear()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        current = this
        _connected.value = true
        refreshCachedPackage()
        (application as? ZeroClawApplication)?.ensureRoutineTriggersStarted()
    }

    override fun onDestroy() {
        cancelAllWaits()
        if (current === this) current = null
        _connected.value = false
        super.onDestroy()
    }

    override fun onInterrupt() = Unit

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val type = event.eventType
        val eventPkg = event.packageName?.toString()

        // TYPE_WINDOWS_CHANGED often has no package attached; handle it before
        // package filtering so app/IME window transitions still wake waiters.
        if (type == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            val now = eventCounter.incrementAndGet()
            refreshCachedPackage()
            fireWaiters(now, "windows_changed")
            return
        }

        if (!isRelevantEventPackage(eventPkg)) return

        val now = eventCounter.incrementAndGet()
        when (type) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                // Never trust event.packageName alone (it can be an IME or
                // system overlay); derive the package from application windows.
                refreshCachedPackage()
                notifyAppOpenTransition(eventPkg)
                fireWaiters(now, "window_changed")
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                fireWaiters(now, "content_changed")
            }
            AccessibilityEvent.TYPE_VIEW_FOCUSED -> {
                fireWaiters(now, "view_focused")
            }
        }
    }

    /**
     * Refreshes [lastApplicationPackage] from active/focused application
     * windows. Never records IME or non-application window packages.
     */
    private fun refreshCachedPackage() {
        val pkg = activeApplicationPackage()
        if (pkg != null) lastApplicationPackage = pkg
    }

    /**
     * Forwards a foreground package transition to [AppOpenTriggerHub] once per
     * changed package. Repeated window-state events for the same package are
     * ignored so dialogs and in-app window changes do not re-trigger routines.
     */
    private fun notifyAppOpenTransition(eventPkg: String?) {
        val next = nextWindowPackage(lastWindowPackage, eventPkg) ?: return
        lastWindowPackage = next
        AppOpenTriggerHub.onForegroundPackage(next)
    }

    private fun activeApplicationPackage(): String? {
        val roots = acquireAppRoots()
        try {
            return roots.firstNotNullOfOrNull { root ->
                root.packageName?.toString()?.takeIf { isUsableFallbackRootPackage(it) }
            }
        } finally {
            roots.forEach { it.recycle() }
        }
    }

    /**
     * Owned roots for the current app screen. Callers MUST recycle every
     * returned root. When no application window exposes a root (a common
     * window-transition/window-add state), fall back to rootInActiveWindow
     * only when it belongs to application content.
     */
    private fun acquireAppRoots(): List<AccessibilityNodeInfo> {
        val appWins = appWindows()
        val roots = mutableListOf<AccessibilityNodeInfo>()
        for (window in appWins) {
            val root = window.root ?: continue
            roots += root
        }
        if (roots.isEmpty()) {
            acquireActiveRootFallback(appWins)?.let(roots::add)
        }
        return roots
    }

    private fun acquireActiveRootFallback(
        appWins: List<AccessibilityWindowInfo>,
    ): AccessibilityNodeInfo? {
        val active = rootInActiveWindow ?: return null
        val appWindowIds = appWins.mapTo(mutableSetOf()) { it.id }
        if (!isAllowedActiveRoot(active.packageName?.toString(), active.windowId, appWindowIds)) {
            active.recycle()
            return null
        }
        Log.d(TAG, "rootInActiveWindow fallback pkg=${active.packageName} windowId=${active.windowId}")
        return active
    }

    private fun logEmptySnapshotDiagnostics() {
        val allWindows = windows.orEmpty()
        val app = allWindows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val windowStates = app.joinToString(",") { window ->
            "id=${window.id},active=${window.isActive},focused=${window.isFocused},root=${hasRoot(window)}"
        }
        val activeRoot = rootInActiveWindow
        val activePkg = activeRoot?.packageName?.toString()
        activeRoot?.recycle()
        Log.w(
            TAG,
            "empty snapshot: windows=${allWindows.size} appWindows=${app.size} " +
                "app=[$windowStates] rootInActiveWindow=$activePkg lastPkg=$lastApplicationPackage",
        )
    }

    private fun hasRoot(window: AccessibilityWindowInfo): Boolean {
        val root = window.root ?: return false
        return try {
            true
        } finally {
            root.recycle()
        }
    }

    override fun snapshot(): List<UiNodeSnapshot> {
        val output = mutableListOf<UiNodeSnapshot>()
        val roots = acquireAppRoots()
        try {
            roots.forEach { traverse(it, output, 0) }
        } finally {
            roots.forEach { it.recycle() }
        }
        if (output.isEmpty()) {
            val fallback = acquireActiveRootFallback(appWindows())
            if (fallback != null) {
                try {
                    traverse(fallback, output, 0)
                } finally {
                    fallback.recycle()
                }
            }
        }
        if (output.isEmpty()) logEmptySnapshotDiagnostics()
        return output
    }

    private fun fireWaiters(eventId: Long, trigger: String) {
        val iterator = waiters.entries.iterator()
        while (iterator.hasNext()) {
            val (tag, deferred) = iterator.next()
            if (deferred.complete(eventId)) {
                Log.d(TAG, "UI waiter '$tag' completed by $trigger (event=$eventId)")
            }
            iterator.remove()
        }
    }

    private fun appWindows(): List<AccessibilityWindowInfo> =
        sortApplicationWindows(windows.orEmpty())

    /**
     * Fast fingerprint-only snapshot: walks the accessibility tree just enough
     * to compute a [ScreenFingerprint] without allocating full node metadata.
     *
     * The walk replicates [ScreenFingerprint.compute] field-for-field — same
     * visibility filter, same per-node hash formula, same counters — so its
     * output is directly comparable with fingerprints derived from a full
     * [snapshot]. Roughly 3× faster and allocation-light.
     */
    override fun snapshotFingerprint(): ScreenFingerprint {
        val pkg = currentPackage()
        val acc = FingerprintAccum()
        val roots = acquireAppRoots()
        try {
            roots.forEach { root -> traverseForFingerprint(root, 0, acc) }
        } finally {
            roots.forEach { it.recycle() }
        }
        if (acc.actionable == 0 && acc.uniqueLabels == 0) {
            val fallback = acquireActiveRootFallback(appWindows())
            if (fallback != null) {
                acc.reset()
                try {
                    traverseForFingerprint(fallback, 0, acc)
                } finally {
                    fallback.recycle()
                }
            }
        }
        if (acc.actionable == 0 && acc.uniqueLabels == 0) logEmptySnapshotDiagnostics()
        return ScreenFingerprint(
            contentHash = acc.hashAccum,
            packageName = pkg,
            actionableNodeCount = acc.actionable,
            hasEditableField = acc.hasEditable,
            uniqueLabelCount = acc.uniqueLabels,
        )
    }

    /** Mutable accumulator for the fingerprint tree walk. Kept as an explicit param so the recursive traversal can update the caller's counters. */
    private class FingerprintAccum {
        var hashAccum: Int = 0
        var actionable: Int = 0
        var hasEditable: Boolean = false
        var uniqueLabels: Int = 0
        val seenLabels: HashSet<String> = HashSet()

        fun reset() {
            hashAccum = 0
            actionable = 0
            hasEditable = false
            uniqueLabels = 0
            seenLabels.clear()
        }
    }

    private fun traverseForFingerprint(node: AccessibilityNodeInfo, depth: Int, acc: FingerprintAccum) {
        val bounds = Rect().also(node::getBoundsInScreen)
        if (node.isVisibleToUser && !bounds.isEmpty) {
            val text = node.text?.toString().orEmpty()
            val desc = node.contentDescription?.toString().orEmpty()
            if (text.isNotBlank() || desc.isNotBlank() ||
                node.isClickable || node.isEditable || node.isScrollable
            ) {
                val label = text.ifBlank { desc }
                val className = node.className?.toString()?.substringAfterLast('.').orEmpty()
                val clickable = node.isClickable
                val editable = node.isEditable
                val scrollable = node.isScrollable

                var h = className.hashCode()
                h = 31 * h + label.hashCode()
                h = 31 * h + if (clickable) 1 else 0
                h = 31 * h + if (editable) 1 else 0
                h = 31 * h + if (scrollable) 1 else 0
                h = 31 * h + bounds.top * 31 + bounds.left
                acc.hashAccum += h

                if (clickable || editable || scrollable) acc.actionable++
                if (editable && !acc.hasEditable) acc.hasEditable = true
                if (label.isNotBlank() && acc.seenLabels.add(label)) acc.uniqueLabels++
            }
        }
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { child ->
                try { traverseForFingerprint(child, depth + 1, acc) } finally { child.recycle() }
            }
        }
    }

    private fun traverse(node: AccessibilityNodeInfo, out: MutableList<UiNodeSnapshot>, depth: Int) {
        val bounds = Rect().also(node::getBoundsInScreen)
        if (node.isVisibleToUser && !bounds.isEmpty) {
            val text = node.text?.toString().orEmpty()
            val desc = node.contentDescription?.toString().orEmpty()
            if (text.isNotBlank() || desc.isNotBlank() || node.isClickable || node.isEditable || node.isScrollable) {
                val actions = mutableSetOf<Int>()
                if (node.isClickable) actions.add(16)
                if (node.isLongClickable) actions.add(32)
                if (node.isFocusable) actions.add(64)
                if (node.isScrollable) {
                    actions.add(16384) // ACTION_SCROLL_FORWARD
                    actions.add(32768) // ACTION_SCROLL_BACKWARD
                }
                if (node.isEditable) actions.add(2097152) // ACTION_SET_TEXT

                out += UiNodeSnapshot(
                    index = out.size,
                    text = text,
                    contentDescription = desc,
                    className = node.className?.toString()?.substringAfterLast('.').orEmpty(),
                    viewId = node.viewIdResourceName.orEmpty(),
                    clickable = node.isClickable,
                    editable = node.isEditable,
                    scrollable = node.isScrollable,
                    checkable = node.isCheckable,
                    checked = node.isChecked,
                    focused = node.isFocused,
                    focusable = node.isFocusable,
                    enabled = node.isEnabled,
                    bounds = bounds,
                    depth = depth,
                    supportedActions = actions,
                )
            }
        }
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { child ->
                try { traverse(child, out, depth + 1) } finally { child.recycle() }
            }
        }
    }

    override fun clickText(target: String, nodes: List<UiNodeSnapshot>?): Boolean {
        var rootsReadable = false
        val liveClicked = withRoots { root ->
            rootsReadable = true
            findBestTextNode(root, target)?.let { node ->
                try {
                    val bounds = Rect().also(node::getBoundsInScreen)
                    val label = node.text?.toString().orEmpty()
                        .ifBlank { node.contentDescription?.toString().orEmpty() }
                    val clicked = clickNodeOrAncestor(node)
                    Log.d(TAG, "clickText('$target') live label='${label.take(60)}' bounds=$bounds dispatched=$clicked")
                    clicked
                } finally {
                    node.recycle()
                }
            } ?: false
        }
        if (liveClicked) return true
        if (rootsReadable) {
            // The live tree is authoritative. Falling back to coordinates from
            // an earlier snapshot can tap an unrelated control after the app
            // moved on, so only use the cache when no root was readable.
            Log.w(TAG, "clickText('$target') not found in live tree; refusing stale cached fallback")
            return false
        }
        val candidateList = nodes ?: snapshot()
        val matchingNode = bestCachedTextMatch(target, candidateList) ?: run {
            Log.w(TAG, "clickText('$target') not found in cached nodes (${candidateList.size} nodes)")
            return false
        }
        Log.d(
            TAG,
            "clickText('$target') cached fallback label='${matchingNode.label.take(60)}' " +
                "center=(${matchingNode.centerX},${matchingNode.centerY})",
        )
        return clickAt(matchingNode.centerX.toFloat(), matchingNode.centerY.toFloat())
    }

    override fun clickIndex(index: Int, nodes: List<UiNodeSnapshot>?): Boolean {
        val candidateList = nodes ?: snapshot()
        val item = candidateList.getOrNull(index) ?: run {
            Log.w(TAG, "clickIndex(#$index) out of range (nodes=${candidateList.size})")
            return false
        }
        if (!item.enabled) {
            Log.w(TAG, "clickIndex(#$index) target disabled label='${item.label.take(60)}'")
            return false
        }
        if (item.bounds.isEmpty) {
            Log.w(TAG, "clickIndex(#$index) target has empty bounds")
            return false
        }
        Log.d(
            TAG,
            "clickIndex(#$index) label='${item.label.take(60)}' bounds=${item.bounds} " +
                "center=(${item.centerX},${item.centerY})",
        )
        val clicked = clickAt(item.centerX.toFloat(), item.centerY.toFloat())
        Log.d(TAG, "clickIndex(#$index) dispatched=$clicked")
        return clicked
    }

    private fun findBestTextNode(root: AccessibilityNodeInfo, target: String): AccessibilityNodeInfo? {
        val candidates = mutableListOf<Pair<Int, AccessibilityNodeInfo>>()
        collectTextMatches(root, target, candidates)
        return candidates.maxByOrNull { it.first }?.second.also { winner ->
            candidates.forEach { (_, node) -> if (node !== winner) node.recycle() }
        }
    }

    private fun collectTextMatches(
        node: AccessibilityNodeInfo,
        target: String,
        out: MutableList<Pair<Int, AccessibilityNodeInfo>>
    ) {
        val text = node.text?.toString().orEmpty()
        val desc = node.contentDescription?.toString().orEmpty()
        val exact = text.equals(target, true) || desc.equals(target, true)
        val starts = text.startsWith(target, true) || desc.startsWith(target, true)
        val contains = text.contains(target, true) || desc.contains(target, true)
        if ((exact || starts || contains) && node.isVisibleToUser && node.isEnabled) {
            var score = when {
                exact -> 100
                starts -> 70
                else -> 50
            }
            if (node.isClickable) score += 30
            if (!node.isEditable) score += 10
            score += 5 // enabled
            // Long descriptions often contain the target word incidentally;
            // keep them behind actual controls with short labels.
            if (text.length > 80 || desc.length > 80) score -= 5
            out += score to AccessibilityNodeInfo.obtain(node)
        }
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { child ->
                try { collectTextMatches(child, target, out) } finally { child.recycle() }
            }
        }
    }

    private fun clickNodeOrAncestor(node: AccessibilityNodeInfo): Boolean {
        var cursor: AccessibilityNodeInfo? = AccessibilityNodeInfo.obtain(node)
        try {
            while (cursor != null) {
                if (cursor.isClickable && cursor.isEnabled &&
                    cursor.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                ) {
                    return true
                }
                val parent = cursor.parent
                cursor.recycle()
                cursor = parent
            }
        } finally {
            cursor?.recycle()
        }
        val r = Rect().also(node::getBoundsInScreen)
        return !r.isEmpty && clickAt(r.centerX().toFloat(), r.centerY().toFloat())
    }

    override fun typeText(text: String, hint: String?): Boolean {
        val initial = findEditableAcrossWindows(hint) ?: return false
        try {
            initial.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val bounds = Rect().also(initial::getBoundsInScreen)
            if (!bounds.isEmpty) {
                clickAt(bounds.centerX().toFloat(), bounds.centerY().toFloat())
            }
        } finally {
            initial.recycle()
        }

        // Give the IME/focus transition a moment to settle, then re-locate the
        // focused editable node so ACTION_SET_TEXT targets a live node.
        Thread.sleep(IME_SETTLE_MS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        var lastFailure: String? = null
        repeat(2) { attempt ->
            val field = findEditableAcrossWindows(hint)
            if (field == null) {
                lastFailure = "no editable field found"
                if (attempt == 0) Thread.sleep(TYPE_TEXT_RETRY_DELAY_MS)
                return@repeat
            }
            try {
                if (!field.isFocused) {
                    field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                }
                if (field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                    return true
                }
                lastFailure = "ACTION_SET_TEXT returned false"
            } finally {
                field.recycle()
            }
            if (attempt == 0) Thread.sleep(TYPE_TEXT_RETRY_DELAY_MS)
        }
        Log.w(TAG, "typeText failed: $lastFailure")
        return false
    }

    private fun findEditableAcrossWindows(hint: String?): AccessibilityNodeInfo? {
        val roots = acquireAppRoots()
        try {
            for (root in roots) {
                val found = findEditable(root, hint)
                if (found != null) return found
            }
        } finally {
            roots.forEach { it.recycle() }
        }
        return null
    }

    /**
     * Finds the best editable node in the tree. Prefers a hint match, then
     * the focused editable, then the first editable. A non-matching hint must
     * never hide the only editable field on screen.
     */
    private fun findEditable(root: AccessibilityNodeInfo, hint: String?): AccessibilityNodeInfo? {
        val candidates = mutableListOf<Pair<Int, AccessibilityNodeInfo>>()
        collectEditables(root, hint, candidates)
        return candidates.maxByOrNull { it.first }?.second.also { winner ->
            candidates.forEach { (_, node) -> if (node !== winner) node.recycle() }
        }
    }

    private fun collectEditables(
        node: AccessibilityNodeInfo,
        hint: String?,
        out: MutableList<Pair<Int, AccessibilityNodeInfo>>,
    ) {
        if (node.isEditable && node.isVisibleToUser && node.isEnabled) {
            val haystack = listOf(node.text, node.contentDescription, node.hintText)
                .joinToString(" ") { it?.toString().orEmpty() }
            var score = if (!hint.isNullOrBlank() && haystack.contains(hint, true)) 100 else 10
            if (node.isFocused) score += 40
            out += score to AccessibilityNodeInfo.obtain(node)
        }
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { child ->
                try { collectEditables(child, hint, out) } finally { child.recycle() }
            }
        }
    }

    override fun pressEnter(): Boolean {
        // 1. Ask the focused input to perform its IME action (API 30+).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val pressed = withRoots { root ->
                val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return@withRoots false
                try {
                    focused.isEnabled && focused.performAction(
                        AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
                    )
                } finally {
                    focused.recycle()
                }
            }
            if (pressed) return true
        }

        // 2. Locate the IME's own enter/send/search key and click it.
        val imePressed = withImeRoots { root ->
            findImeActionNode(root)?.let { node ->
                try { clickNodeOrAncestor(node) } finally { node.recycle() }
            } ?: false
        }
        if (imePressed) return true

        Log.w(TAG, "pressEnter: no focused IME action or enter key found")
        return false
    }

    private fun findImeActionNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val candidates = mutableListOf<Pair<Int, AccessibilityNodeInfo>>()
        collectImeActionNodes(root, candidates)
        return candidates.maxByOrNull { it.first }?.second.also { winner ->
            candidates.forEach { (_, node) -> if (node !== winner) node.recycle() }
        }
    }

    private fun collectImeActionNodes(
        node: AccessibilityNodeInfo,
        out: MutableList<Pair<Int, AccessibilityNodeInfo>>,
    ) {
        if (node.isVisibleToUser && node.isEnabled && node.isClickable) {
            val viewId = node.viewIdResourceName.orEmpty()
            val text = node.text?.toString().orEmpty()
            val desc = node.contentDescription?.toString().orEmpty()
            val idMatch = IME_ACTION_ID_PATTERN.containsMatchIn(viewId)
            val textMatch = IME_ACTION_TEXT_PATTERN.matches(text.trim()) ||
                IME_ACTION_TEXT_PATTERN.matches(desc.trim())
            if (idMatch || textMatch) {
                val score = (if (textMatch) 100 else 0) + (if (idMatch) 50 else 0)
                out += score to AccessibilityNodeInfo.obtain(node)
            }
        }
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { child ->
                try { collectImeActionNodes(child, out) } finally { child.recycle() }
            }
        }
    }

    override fun scroll(direction: DeviceAction.Direction): Boolean {
        val action = if (direction == DeviceAction.Direction.DOWN) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        // Try every visible scrollable node, not just the first one: nested
        // containers (bottom sheets, carousels) can expose scroll actions that
        // fail for the requested direction while another node succeeds.
        val scrolled = withRoots { root -> performScrollOnTree(root, action) }
        if (scrolled) {
            Log.d(TAG, "scroll($direction) via node action")
            return true
        }
        // Fallback gesture: no node exposed a usable scroll action, or roots
        // were temporarily unavailable. A mid-screen vertical swipe is the
        // standard accessibility fallback for scrolling.
        val metrics = resources.displayMetrics
        val path = scrollSwipePath(direction, metrics.widthPixels, metrics.heightPixels)
        val dispatched = gesture(path.startX, path.startY, path.endX, path.endY, SCROLL_GESTURE_DURATION_MS)
        Log.d(TAG, "scroll($direction) fallback swipe dispatched=$dispatched path=$path")
        return dispatched
    }

    private fun performScrollOnTree(node: AccessibilityNodeInfo, action: Int): Boolean {
        if (node.isScrollable && node.isVisibleToUser && node.isEnabled &&
            node.performAction(action)
        ) {
            return true
        }
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { child ->
                val scrolled = try { performScrollOnTree(child, action) } finally { child.recycle() }
                if (scrolled) return true
            }
        }
        return false
    }

    override fun clickAt(x: Float, y: Float): Boolean = gesture(x, y, x, y, 100)
    override fun swipe(sx: Float, sy: Float, ex: Float, ey: Float, duration: Long): Boolean =
        gesture(sx, sy, ex, ey, duration)

    private fun gesture(sx: Float, sy: Float, ex: Float, ey: Float, duration: Long): Boolean {
        val path = Path().apply { moveTo(sx, sy); if (sx != ex || sy != ey) lineTo(ex, ey) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, duration.coerceIn(50L, 8_000L)))
            .build()
        return dispatchGesture(g, null, null)
    }

    override fun back() = performGlobalAction(GLOBAL_ACTION_BACK)
    override fun home() = performGlobalAction(GLOBAL_ACTION_HOME)
    override fun recents() = performGlobalAction(GLOBAL_ACTION_RECENTS)
    override fun notifications() = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)

    override fun currentPackage(): String? {
        // Prefer live application-window state; fall back to the last package
        // observed from an application window (never IME/system overlays).
        return activeApplicationPackage() ?: lastApplicationPackage
    }

    /**
     * Wait for a meaningful UI change event, with a bounded timeout.
     *
     * Returns immediately if the fingerprint has already changed since
     * [preActionFingerprint] was captured, or when a relevant accessibility
     * event produces an actual fingerprint change. Falls back to the timeout
     * if no change arrives.
     *
     * @param tag Caller-defined tag for cancellation.
     * @param timeoutMs Maximum wait time in milliseconds.
     * @param preActionFingerprint The screen fingerprint captured before the action.
     * @return True if a UI change was detected (event or fingerprint change), false on timeout.
     */
    override suspend fun waitForUiChange(
        tag: String,
        timeoutMs: Long,
        preActionFingerprint: ScreenFingerprint,
    ): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs.coerceAtLeast(0L)
        while (true) {
            // Register waiter BEFORE reading state so an event cannot be missed
            // in the race window between fingerprint check and await.
            val waiter = onNextUiChange(tag)
            try {
                if (snapshotFingerprint().hasChanged(preActionFingerprint)) return true

                val remaining = deadline - SystemClock.uptimeMillis()
                if (remaining <= 0L) return false

                val event = withTimeoutOrNull(remaining) { waiter.await() } ?: return false
                Log.d(TAG, "waitForUiChange '$tag' saw event $event")
            } finally {
                cancelWait(tag)
            }
        }
    }

    private inline fun withRoots(block: (AccessibilityNodeInfo) -> Boolean): Boolean {
        val roots = acquireAppRoots()
        try {
            for (root in roots) {
                if (block(root)) return true
            }
        } finally {
            roots.forEach { it.recycle() }
        }
        return false
    }

    private inline fun withImeRoots(block: (AccessibilityNodeInfo) -> Boolean): Boolean {
        val imeWindows = windows.orEmpty()
            .filter { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            .sortedByDescending { it.layer }
        for (window in imeWindows) {
            val root = window.root ?: continue
            try { if (block(root)) return true } finally { root.recycle() }
        }
        return false
    }
}

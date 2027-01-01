package us.snakepit.agynt.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import us.snakepit.agynt.AgyntApp
import us.snakepit.agynt.mcp.PendingActionGuard
import us.snakepit.agynt.theme.AgyntThemePreset
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap

/**
 * Strictly opt-in Tier 3 AccessibilityService (disabled by default).
 * Never retains live [AccessibilityNodeInfo] objects across IPC calls.
 */
class AgyntAccessibilityService : AccessibilityService() {

    private data class CachedNodeLocator(
        val summary: UiNodeSummary,
        val windowPackageName: String,
        val bounds: Rect,
        val centerX: Float,
        val centerY: Float,
    )

    private data class LiveNodeMatch(
        val node: AccessibilityNodeInfo,
        val liveSummary: UiNodeSummary,
        val rootPackageName: String,
    )

    private val cachedNodes = ConcurrentHashMap<String, CachedNodeLocator>()

    @Volatile
    private var cachedSnapshotPackage: String? = null

    private val ambientSnapshotLock = Any()

    @Volatile
    private var retainedPriorScreen: PriorScreenSnapshot? = null

    @Volatile
    private var lastAmbientCaptureElapsedMs: Long = Long.MIN_VALUE

    @Volatile
    private var lastAmbientCapturePackage: String? = null

    internal var rootInActiveWindowProvider: () -> AccessibilityNodeInfo? = { rootInActiveWindow }

    internal var clockMs: () -> Long = { SystemClock.elapsedRealtime() }

    internal var ambientCaptureConfigProvider: () -> AmbientCaptureConfig = {
        val app = applicationContext as? AgyntApp
        if (app != null) {
            AmbientCaptureConfig(
                enabled = app.preferences.ambientScreenCaptureEnabled.value,
                excludedPackages = app.preferences.ambientExcludedPackages.value,
            )
        } else {
            AmbientCaptureConfig()
        }
    }

    internal var appLabelResolver: (String) -> String = { pkg -> resolveAppLabel(pkg) }

    internal var launcherPackagesProvider: () -> Set<String> = { resolveLauncherPackages() }

    private var overlayScope: CoroutineScope? = null
    private var overlayController: ActionGuardOverlayController? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isConnected.value = true
        startOverlayObserver()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val snapshotPkg = cachedSnapshotPackage
        val eventPkg = event.packageName?.toString().orEmpty()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            (snapshotPkg != null && eventPkg.isNotBlank() && eventPkg != snapshotPkg)
        ) {
            cachedNodes.clear()
            cachedSnapshotPackage = null
        }
        maybeCaptureAmbientSnapshot(event)
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        stopOverlayObserver()
        cachedNodes.clear()
        cachedSnapshotPackage = null
        clearPriorScreenSnapshot()
        if (instance === this) {
            instance = null
        }
        _isConnected.value = false
        super.onDestroy()
    }

    private fun startOverlayObserver() {
        stopOverlayObserver()
        val app = applicationContext as? AgyntApp ?: return
        val controller = ActionGuardOverlayController(
            context = this,
            onResolve = { requestId, decision ->
                _isOverlayShowing.value = false
                app.actionGuardBroker.resolve(requestId, decision)
            },
        )
        overlayController = controller
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        overlayScope = scope
        scope.launch {
            combine(
                app.actionGuardBroker.pendingGuard,
                app.foregroundTracker.isInForeground,
                app.preferences.themePreset,
            ) { guard, inForeground, preset ->
                Triple(guard, inForeground, preset)
            }.collect { (guard, inForeground, preset) ->
                syncOverlayState(controller, guard, inForeground, preset)
            }
        }
    }

    private fun syncOverlayState(
        controller: ActionGuardOverlayController,
        guard: PendingActionGuard?,
        inForeground: Boolean,
        preset: AgyntThemePreset,
    ) {
        if (guard != null && !inForeground) {
            val shown = controller.showOrUpdate(guard, preset)
            _isOverlayShowing.value = shown
        } else {
            controller.dismiss()
            _isOverlayShowing.value = false
        }
    }

    private fun stopOverlayObserver() {
        overlayScope?.cancel()
        overlayScope = null
        overlayController?.dismiss()
        overlayController = null
        _isOverlayShowing.value = false
    }

    fun readScreenTree(maxNodes: Int = 80): ScreenTreeSnapshot {
        val safeMax = maxNodes.coerceIn(1, 200)
        val root = rootInActiveWindowProvider()
            ?: throw IllegalStateException("No active screen window is accessible right now.")
        return captureTreeFromRoot(root, safeMax, updateInteractionCache = true)
    }

    private fun captureTreeFromRoot(
        root: AccessibilityNodeInfo,
        safeMax: Int,
        updateInteractionCache: Boolean,
    ): ScreenTreeSnapshot {
        val pkgName = root.packageName?.toString().orEmpty()
        val summaries = mutableListOf<UiNodeSummary>()
        val nextCache = if (updateInteractionCache) HashMap<String, CachedNodeLocator>() else null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0

        while (queue.isNotEmpty() && summaries.size < safeMax && visited < 400) {
            val node = queue.removeFirst()
            visited++
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val isPassword = node.isPassword
            val rawText = if (isPassword) "" else node.text?.toString().orEmpty()
            val rawDesc = node.contentDescription?.toString().orEmpty()
            val interesting = node.isClickable ||
                node.isEditable ||
                node.isScrollable ||
                isPassword ||
                rawText.isNotBlank() ||
                rawDesc.isNotBlank()

            if (interesting && !rect.isEmpty) {
                val id = "n${summaries.size + 1}"
                val boundsStr = "[${rect.left},${rect.top}][${rect.right},${rect.bottom}]"
                val summary = UiNodeSummary(
                    nodeId = id,
                    className = node.className?.toString().orEmpty(),
                    text = rawText,
                    contentDescription = rawDesc,
                    packageName = node.packageName?.toString().orEmpty().ifBlank { pkgName },
                    clickable = node.isClickable,
                    editable = node.isEditable,
                    scrollable = node.isScrollable,
                    password = isPassword,
                    bounds = boundsStr,
                )
                summaries.add(summary)
                nextCache?.set(
                    id,
                    CachedNodeLocator(
                        summary = summary,
                        windowPackageName = pkgName,
                        bounds = Rect(rect),
                        centerX = rect.exactCenterX(),
                        centerY = rect.exactCenterY(),
                    ),
                )
            }

            val count = node.childCount
            for (i in 0 until count) {
                node.getChild(i)?.let { child ->
                    if (queue.size < 400) {
                        queue.add(child)
                    } else {
                        safeRecycle(child)
                    }
                }
            }
            safeRecycle(node)
        }
        while (queue.isNotEmpty()) {
            safeRecycle(queue.removeFirst())
        }

        if (updateInteractionCache && nextCache != null) {
            cachedNodes.clear()
            cachedNodes.putAll(nextCache)
            cachedSnapshotPackage = pkgName.ifBlank { null }
        }
        val formatted = AccessibilityTreeFormatter.format(pkgName, summaries, maxNodes = safeMax)
        return ScreenTreeSnapshot(
            packageName = pkgName,
            nodes = summaries,
            formattedTree = formatted,
        )
    }

    private fun maybeCaptureAmbientSnapshot(event: AccessibilityEvent) {
        val eventType = event.eventType
        if (eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) {
            return
        }

        val config = ambientCaptureConfigProvider()
        if (!config.enabled) {
            clearPriorScreenSnapshot()
            return
        }

        val selfPkg = packageName.orEmpty()
        val launchers = launcherPackagesProvider()
        val eventPkg = event.packageName?.toString().orEmpty()
        if (eventPkg.isNotBlank()) {
            when (
                AmbientScreenSnapshotPolicy.evaluate(
                    packageName = eventPkg,
                    selfPackage = selfPkg,
                    launcherPackages = launchers,
                    userExcludedPackages = config.excludedPackages,
                )
            ) {
                AmbientCaptureDisposition.DENY_AND_CLEAR -> {
                    clearPriorScreenSnapshot()
                    return
                }
                AmbientCaptureDisposition.IGNORE_TRANSIENT -> return
                AmbientCaptureDisposition.CAPTURE -> Unit
            }
        }

        val now = clockMs()
        if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            eventPkg.isNotBlank() &&
            eventPkg == lastAmbientCapturePackage &&
            lastAmbientCaptureElapsedMs != Long.MIN_VALUE &&
            (now - lastAmbientCaptureElapsedMs) in 0L until AMBIENT_CONTENT_DEBOUNCE_MS
        ) {
            return
        }

        val root = runCatching { rootInActiveWindowProvider() }.getOrNull() ?: return
        val rootPkg = root.packageName?.toString().orEmpty()
        when (
            AmbientScreenSnapshotPolicy.evaluate(
                packageName = rootPkg,
                selfPackage = selfPkg,
                launcherPackages = launchers,
                userExcludedPackages = config.excludedPackages,
            )
        ) {
            AmbientCaptureDisposition.DENY_AND_CLEAR -> {
                safeRecycle(root)
                clearPriorScreenSnapshot()
                return
            }
            AmbientCaptureDisposition.IGNORE_TRANSIENT -> {
                safeRecycle(root)
                return
            }
            AmbientCaptureDisposition.CAPTURE -> Unit
        }

        val treeSnapshot = runCatching {
            captureTreeFromRoot(
                root = root,
                safeMax = PriorScreenSnapshot.MAX_AMBIENT_NODES,
                updateInteractionCache = false,
            )
        }.getOrNull() ?: return

        if (treeSnapshot.nodes.isEmpty()) return

        val label = appLabelResolver(rootPkg).ifBlank {
            AmbientScreenSnapshotPolicy.fallbackAppLabel(rootPkg)
        }
        val prior = PriorScreenSnapshot(
            packageName = rootPkg,
            appLabel = label,
            formattedTree = treeSnapshot.formattedTree,
            nodeCount = treeSnapshot.nodes.size,
            capturedAtElapsedMs = now,
        )
        synchronized(ambientSnapshotLock) {
            retainedPriorScreen = prior
            lastAmbientCaptureElapsedMs = now
            lastAmbientCapturePackage = rootPkg
        }
    }

    fun peekFreshPriorScreenSnapshot(nowElapsedMs: Long = clockMs()): PriorScreenSnapshot? {
        val config = ambientCaptureConfigProvider()
        if (!config.enabled) {
            clearPriorScreenSnapshot()
            return null
        }
        val selfPkg = packageName.orEmpty()
        val launchers = launcherPackagesProvider()
        synchronized(ambientSnapshotLock) {
            val current = retainedPriorScreen ?: return null
            val disposition = AmbientScreenSnapshotPolicy.evaluate(
                packageName = current.packageName,
                selfPackage = selfPkg,
                launcherPackages = launchers,
                userExcludedPackages = config.excludedPackages,
            )
            if (disposition != AmbientCaptureDisposition.CAPTURE || !current.isFresh(nowElapsedMs)) {
                retainedPriorScreen = null
                return null
            }
            return current
        }
    }

    fun consumeFreshPriorScreenSnapshot(nowElapsedMs: Long = clockMs()): PriorScreenSnapshot? {
        val config = ambientCaptureConfigProvider()
        if (!config.enabled) {
            clearPriorScreenSnapshot()
            return null
        }
        val selfPkg = packageName.orEmpty()
        val launchers = launcherPackagesProvider()
        synchronized(ambientSnapshotLock) {
            val current = retainedPriorScreen ?: return null
            retainedPriorScreen = null
            val disposition = AmbientScreenSnapshotPolicy.evaluate(
                packageName = current.packageName,
                selfPackage = selfPkg,
                launcherPackages = launchers,
                userExcludedPackages = config.excludedPackages,
            )
            return if (disposition == AmbientCaptureDisposition.CAPTURE && current.isFresh(nowElapsedMs)) {
                current
            } else {
                null
            }
        }
    }

    fun clearPriorScreenSnapshot() {
        synchronized(ambientSnapshotLock) {
            retainedPriorScreen = null
            lastAmbientCaptureElapsedMs = Long.MIN_VALUE
            lastAmbientCapturePackage = null
        }
    }

    fun clearPriorScreenSnapshotIfPackageMatches(targetPackage: String) {
        val clean = targetPackage.trim()
        if (clean.isEmpty()) return
        synchronized(ambientSnapshotLock) {
            if (retainedPriorScreen?.packageName.equals(clean, ignoreCase = true)) {
                retainedPriorScreen = null
                lastAmbientCapturePackage = null
                lastAmbientCaptureElapsedMs = Long.MIN_VALUE
            }
        }
    }

    private fun resolveAppLabel(pkg: String): String {
        if (pkg.isBlank()) return "Screen"
        return runCatching {
            val pm = packageManager
            val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(pkg, 0)
            }
            pm.getApplicationLabel(appInfo).toString().trim()
        }.getOrNull().orEmpty().ifBlank {
            AmbientScreenSnapshotPolicy.fallbackAppLabel(pkg)
        }
    }

    private fun resolveLauncherPackages(): Set<String> = runCatching {
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val pm = packageManager
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(homeIntent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(homeIntent, 0)
        }
        resolved.mapNotNull { it.activityInfo?.packageName }.toSet()
    }.getOrDefault(emptySet())

    fun describeNode(nodeId: String): UiNodeSummary? {
        val locator = cachedNodes[nodeId] ?: return null
        val match = findMatchingLiveNode(locator, requireEditable = false) ?: return null
        try {
            return match.liveSummary
        } finally {
            safeRecycle(match.node)
        }
    }

    fun tapNode(nodeId: String): String {
        val locator = cachedNodes[nodeId]
            ?: throw IllegalArgumentException("Unknown node_id '$nodeId'. Call screen_read_tree first.")
        val expectedPkg = locator.summary.packageName.ifBlank { cachedSnapshotPackage.orEmpty() }
        verifyActiveWindowPackage(expectedPkg)
        val match = findMatchingLiveNode(locator, requireEditable = false)
            ?: throw IllegalStateException("Node '${locator.summary.nodeId}' is no longer on screen. Call screen_read_tree again.")
        val matched = match.node
        try {
            ensureNotNewlySensitive(
                action = "screen_tap",
                cached = locator.summary,
                live = match.liveSummary,
                rootPackageName = match.rootPackageName,
            )
            var target: AccessibilityNodeInfo? = matched
            var clicked = false
            var depth = 0
            while (target != null && depth < 4) {
                if (target.isClickable) {
                    clicked = target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    break
                }
                val parent = target.parent
                if (target !== matched) safeRecycle(target)
                target = parent
                depth++
            }
            if (target != null && target !== matched) safeRecycle(target)
            if (clicked) {
                return "Tapped ${locator.summary.nodeId} (${locator.summary.className.substringAfterLast('.')})."
            }

            // Only fall back to a coordinate tap gesture when the live node was verified
            // on screen and ACTION_CLICK did not succeed (e.g. non-clickable visual target).
            val ok = dispatchTapGesture(locator.centerX, locator.centerY)
            return if (ok) {
                "Tapped ${locator.summary.nodeId} at (${locator.centerX.toInt()}, ${locator.centerY.toInt()})."
            } else {
                throw IllegalStateException("Failed to tap ${locator.summary.nodeId}.")
            }
        } finally {
            safeRecycle(matched)
        }
    }

    fun typeIntoNode(nodeId: String, text: String): String {
        val locator = cachedNodes[nodeId]
            ?: throw IllegalArgumentException("Unknown node_id '$nodeId'. Call screen_read_tree first.")
        val expectedPkg = locator.summary.packageName.ifBlank { cachedSnapshotPackage.orEmpty() }
        verifyActiveWindowPackage(expectedPkg)
        val match = findMatchingLiveNode(locator, requireEditable = true)
            ?: throw IllegalStateException("Editable node '${locator.summary.nodeId}' is no longer on screen. Call screen_read_tree again.")
        val matched = match.node
        try {
            ensureNotNewlySensitive(
                action = "screen_type",
                cached = locator.summary,
                live = match.liveSummary,
                rootPackageName = match.rootPackageName,
                typedText = text,
            )
            matched.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val ok = matched.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (!ok) {
                throw IllegalStateException("Failed to set text on ${locator.summary.nodeId}.")
            }
            val label = if (match.liveSummary.password) "[PASSWORD]" else "${text.length} character(s)"
            return "Entered $label into ${locator.summary.nodeId}."
        } finally {
            safeRecycle(matched)
        }
    }

    fun scroll(direction: ScrollDirection): String {
        verifyActiveWindowPackage(cachedSnapshotPackage)
        val root = rootInActiveWindowProvider()
        if (root != null && (direction == ScrollDirection.UP || direction == ScrollDirection.DOWN)) {
            val scrollable = findFirstScrollable(root)
            if (scrollable != null) {
                try {
                    val action = if (direction == ScrollDirection.DOWN) {
                        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    } else {
                        AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                    }
                    if (scrollable.performAction(action)) {
                        return "Scrolled ${direction.name.lowercase()}."
                    }
                } finally {
                    safeRecycle(scrollable)
                }
            }
        }
        val ok = dispatchSwipeGesture(direction)
        return if (ok) {
            "Scrolled ${direction.name.lowercase()}."
        } else {
            throw IllegalStateException("Scroll gesture failed.")
        }
    }

    private fun ensureNotNewlySensitive(
        action: String,
        cached: UiNodeSummary,
        live: UiNodeSummary,
        rootPackageName: String,
        typedText: String? = null,
    ) {
        val cachedCheck = SensitiveUiActionDetector.inspect(action, cached, typedText = typedText)
        val liveNodeCheck = SensitiveUiActionDetector.inspect(action, live, typedText = typedText)
        val liveWindowCheck = if (rootPackageName.isNotBlank()) {
            SensitiveUiActionDetector.inspect(action, live, typedText = typedText, targetPackage = rootPackageName)
        } else {
            liveNodeCheck
        }
        val effectiveLiveCheck = if (liveNodeCheck.isSensitive) liveNodeCheck else liveWindowCheck
        if (!cachedCheck.isSensitive && effectiveLiveCheck.isSensitive) {
            throw IllegalStateException(
                "Target node '${cached.nodeId}' is now sensitive (${effectiveLiveCheck.reason ?: "sensitive UI"}). Call screen_read_tree again.",
            )
        }
    }

    private fun findMatchingLiveNode(
        locator: CachedNodeLocator,
        requireEditable: Boolean,
    ): LiveNodeMatch? {
        val root = rootInActiveWindowProvider() ?: return null
        val rootPkg = root.packageName?.toString().orEmpty()
        val expectedWindowPkg = locator.windowPackageName.ifBlank { locator.summary.packageName }
        if (rootPkg != expectedWindowPkg) {
            safeRecycle(root)
            return null
        }

        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        val rect = Rect()
        var found: LiveNodeMatch? = null
        var visited = 0

        while (queue.isNotEmpty() && visited < 400) {
            val node = queue.removeFirst()
            visited++
            node.getBoundsInScreen(rect)
            val nodePkg = node.packageName?.toString().orEmpty().ifBlank { rootPkg }
            val packageMatches = nodePkg == locator.summary.packageName
            val classMatches = node.className?.toString().orEmpty() == locator.summary.className
            val boundsMatch = rect == locator.bounds
            val editableOk = !requireEditable || node.isEditable
            val passwordMatches = node.isPassword == locator.summary.password
            val liveDesc = node.contentDescription?.toString().orEmpty()
            val descMatches = liveDesc == locator.summary.contentDescription
            val liveText = if (node.isPassword) "" else node.text?.toString().orEmpty()
            val textMatches = liveText == locator.summary.text

            if (packageMatches && classMatches && boundsMatch && editableOk && passwordMatches && descMatches && textMatches) {
                val liveSummary = UiNodeSummary(
                    nodeId = locator.summary.nodeId,
                    className = node.className?.toString().orEmpty(),
                    text = liveText,
                    contentDescription = liveDesc,
                    packageName = nodePkg,
                    clickable = node.isClickable,
                    editable = node.isEditable,
                    scrollable = node.isScrollable,
                    password = node.isPassword,
                    bounds = "[${rect.left},${rect.top}][${rect.right},${rect.bottom}]",
                )
                found = LiveNodeMatch(
                    node = node,
                    liveSummary = liveSummary,
                    rootPackageName = rootPkg,
                )
                break
            }

            val count = node.childCount
            for (i in 0 until count) {
                node.getChild(i)?.let { child ->
                    if (queue.size < 400) queue.add(child) else safeRecycle(child)
                }
            }
            safeRecycle(node)
        }
        while (queue.isNotEmpty()) {
            safeRecycle(queue.removeFirst())
        }
        return found
    }

    private fun findFirstScrollable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var found: AccessibilityNodeInfo? = null
        var visited = 0
        while (queue.isNotEmpty() && visited < 200) {
            val node = queue.removeFirst()
            visited++
            if (node.isScrollable) {
                found = node
                break
            }
            val count = node.childCount
            for (i in 0 until count) {
                node.getChild(i)?.let { child ->
                    if (queue.size < 200) queue.add(child) else safeRecycle(child)
                }
            }
            safeRecycle(node)
        }
        while (queue.isNotEmpty()) {
            safeRecycle(queue.removeFirst())
        }
        return found
    }

    private fun dispatchTapGesture(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    private fun dispatchSwipeGesture(direction: ScrollDirection): Boolean {
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()
        val (x1, y1, x2, y2) = when (direction) {
            ScrollDirection.DOWN -> listOf(w * 0.5f, h * 0.72f, w * 0.5f, h * 0.28f)
            ScrollDirection.UP -> listOf(w * 0.5f, h * 0.28f, w * 0.5f, h * 0.72f)
            ScrollDirection.RIGHT -> listOf(w * 0.78f, h * 0.5f, w * 0.22f, h * 0.5f)
            ScrollDirection.LEFT -> listOf(w * 0.22f, h * 0.5f, w * 0.78f, h * 0.5f)
        }
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 280L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    private fun verifyActiveWindowPackage(expectedPackage: String?) {
        val root = rootInActiveWindowProvider()
        val activePackage = try {
            root?.packageName?.toString()
        } finally {
            if (root != null) safeRecycle(root)
        }
        val error = ActiveWindowPackageGuard.validateTargetPackage(
            activePackage = activePackage,
            expectedPackage = expectedPackage,
            selfPackage = packageName,
        )
        if (error != null) {
            throw IllegalStateException(error)
        }
    }

    private fun safeRecycle(node: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            @Suppress("DEPRECATION")
            node.recycle()
        }
    }

    companion object {
        internal const val AMBIENT_CONTENT_DEBOUNCE_MS = 400L

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val _isOverlayShowing = MutableStateFlow(false)
        val isOverlayShowing: StateFlow<Boolean> = _isOverlayShowing.asStateFlow()

        @Volatile
        var instance: AgyntAccessibilityService? = null
            private set

        fun peekFreshPriorScreenSnapshot(): PriorScreenSnapshot? =
            instance?.peekFreshPriorScreenSnapshot()

        fun consumeFreshPriorScreenSnapshot(): PriorScreenSnapshot? =
            instance?.consumeFreshPriorScreenSnapshot()

        fun clearPriorScreenSnapshot() {
            instance?.clearPriorScreenSnapshot()
        }

        fun clearPriorScreenSnapshotIfPackageMatches(packageName: String) {
            instance?.clearPriorScreenSnapshotIfPackageMatches(packageName)
        }

        fun isEnabledInSettings(context: Context): Boolean {
            if (_isConnected.value) return true
            val enabledRaw = runCatching {
                Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                )
            }.getOrNull().orEmpty()
            if (enabledRaw.isBlank()) return false
            val expected = ComponentName(context, AgyntAccessibilityService::class.java).flattenToString()
            val expectedShort = ComponentName(context, AgyntAccessibilityService::class.java).flattenToShortString()
            return enabledRaw.split(':').any {
                it.equals(expected, ignoreCase = true) || it.equals(expectedShort, ignoreCase = true)
            }
        }
    }
}

package us.snakepit.agynt.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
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
import us.snakepit.agynt.mcp.ActionGuardDecision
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
        val bounds: Rect,
        val centerX: Float,
        val centerY: Float,
    )

    private val cachedNodes = ConcurrentHashMap<String, CachedNodeLocator>()

    @Volatile
    private var lastReadWindowPackage: String? = null

    internal var rootInActiveWindowProvider: () -> AccessibilityNodeInfo? = { rootInActiveWindow }

    private var overlayScope: CoroutineScope? = null
    private var overlayController: ActionGuardOverlayController? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isConnected.value = true
        startOverlayObserver()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // On-demand only: screen trees are read strictly when the user-enabled MCP tool calls readScreenTree().
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        stopOverlayObserver()
        cachedNodes.clear()
        lastReadWindowPackage = null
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
        val pkgName = root.packageName?.toString().orEmpty()
        val summaries = mutableListOf<UiNodeSummary>()
        val nextCache = HashMap<String, CachedNodeLocator>()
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
                nextCache[id] = CachedNodeLocator(
                    summary = summary,
                    bounds = Rect(rect),
                    centerX = rect.exactCenterX(),
                    centerY = rect.exactCenterY(),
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

        cachedNodes.clear()
        cachedNodes.putAll(nextCache)
        lastReadWindowPackage = pkgName.ifBlank { null }
        val formatted = AccessibilityTreeFormatter.format(pkgName, summaries, maxNodes = safeMax)
        return ScreenTreeSnapshot(
            packageName = pkgName,
            nodes = summaries,
            formattedTree = formatted,
        )
    }

    fun describeNode(nodeId: String): UiNodeSummary? = cachedNodes[nodeId]?.summary

    fun tapNode(nodeId: String): String {
        val locator = cachedNodes[nodeId]
            ?: throw IllegalArgumentException("Unknown node_id '$nodeId'. Call screen_read_tree first.")
        val expectedPkg = locator.summary.packageName.ifBlank { lastReadWindowPackage.orEmpty() }
        verifyActiveWindowPackage(expectedPkg)
        val matched = findMatchingLiveNode(locator, requireEditable = false)
        if (matched != null) {
            try {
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
            } finally {
                safeRecycle(matched)
            }
        }

        val ok = dispatchTapGesture(locator.centerX, locator.centerY)
        return if (ok) {
            "Tapped ${locator.summary.nodeId} at (${locator.centerX.toInt()}, ${locator.centerY.toInt()})."
        } else {
            throw IllegalStateException("Failed to tap ${locator.summary.nodeId}.")
        }
    }

    fun typeIntoNode(nodeId: String, text: String): String {
        val locator = cachedNodes[nodeId]
            ?: throw IllegalArgumentException("Unknown node_id '$nodeId'. Call screen_read_tree first.")
        val expectedPkg = locator.summary.packageName.ifBlank { lastReadWindowPackage.orEmpty() }
        verifyActiveWindowPackage(expectedPkg)
        val matched = findMatchingLiveNode(locator, requireEditable = true)
            ?: throw IllegalStateException("Editable node '${locator.summary.nodeId}' is no longer on screen. Call screen_read_tree again.")
        try {
            matched.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val ok = matched.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (!ok) {
                throw IllegalStateException("Failed to set text on ${locator.summary.nodeId}.")
            }
            val label = if (locator.summary.password) "[PASSWORD]" else "${text.length} character(s)"
            return "Entered $label into ${locator.summary.nodeId}."
        } finally {
            safeRecycle(matched)
        }
    }

    fun scroll(direction: ScrollDirection): String {
        verifyActiveWindowPackage(lastReadWindowPackage)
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

    private fun findMatchingLiveNode(
        locator: CachedNodeLocator,
        requireEditable: Boolean,
    ): AccessibilityNodeInfo? {
        val root = rootInActiveWindowProvider() ?: return null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        val rect = Rect()
        var found: AccessibilityNodeInfo? = null
        var visited = 0

        while (queue.isNotEmpty() && visited < 400) {
            val node = queue.removeFirst()
            visited++
            node.getBoundsInScreen(rect)
            val classMatches = locator.summary.className.isBlank() ||
                node.className?.toString() == locator.summary.className
            val boundsMatch = rect == locator.bounds
            val editableOk = !requireEditable || node.isEditable
            val textOk = locator.summary.password ||
                locator.summary.text.isBlank() ||
                node.text?.toString() == locator.summary.text

            if (classMatches && boundsMatch && editableOk && textOk) {
                found = node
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
        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val _isOverlayShowing = MutableStateFlow(false)
        val isOverlayShowing: StateFlow<Boolean> = _isOverlayShowing.asStateFlow()

        @Volatile
        var instance: AgyntAccessibilityService? = null
            private set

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

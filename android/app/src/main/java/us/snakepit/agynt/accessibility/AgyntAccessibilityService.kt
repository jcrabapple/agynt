package us.snakepit.agynt.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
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
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import us.snakepit.agynt.AgyntApp
import us.snakepit.agynt.MainActivity
import us.snakepit.agynt.data.AttachmentStagingManager
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.mcp.PendingActionGuard
import us.snakepit.agynt.mcp.PhoneToolRegistry
import us.snakepit.agynt.theme.AgyntThemePreset
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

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

    @Volatile
    private var lastAmbientScreenshotElapsedMs: Long = Long.MIN_VALUE

    @Volatile
    private var lastAmbientScreenshotPackage: String? = null

    private val ambientCaptureGeneration = AtomicLong(0L)
    private val screenshotInFlight = AtomicBoolean(false)
    private val screenshotExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "agynt-a11y-screenshot").apply { isDaemon = true }
    }

    internal var rootInActiveWindowProvider: () -> AccessibilityNodeInfo? = { rootInActiveWindow }
    internal var serviceInfoApplier: (AccessibilityServiceInfo) -> Unit = { info -> setServiceInfo(info) }
    internal var sdkIntProvider: () -> Int = { Build.VERSION.SDK_INT }
    internal var screenshotCapturer: ((onResult: (AttachmentStagingManager.EncodedJpeg?) -> Unit) -> Unit)? = null

    internal var clockMs: () -> Long = { SystemClock.elapsedRealtime() }

    internal var ambientCaptureConfigProvider: () -> AmbientCaptureConfig = {
        val app = applicationContext as? AgyntApp
        if (app != null) {
            AmbientCaptureConfig(
                enabled = app.preferences.ambientScreenCaptureEnabled.value,
                visualCaptureEnabled = app.preferences.ambientVisualCaptureEnabled.value,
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
    private var recorderOverlayController: RecipeRecorderOverlayController? = null

    private val recordingLock = Any()
    private val recordedSteps = mutableListOf<UiRecipeStep>()
    private var recordedTargetPackage: String = ""
    private var recordedLastAppPackage: String = ""
    private var lastScrollRecordedAtMs: Long = 0L
    private var lastScrollDirection: ScrollDirection? = null
    private var baselineEventTypes: Int = DEFAULT_EVENT_TYPES

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isConnected.value = true
        baselineEventTypes = serviceInfo?.eventTypes?.takeIf { it != 0 } ?: DEFAULT_EVENT_TYPES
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
        if (_isRecording.value) {
            captureRecordingEvent(event)
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (_isRecording.value) {
            stopRecording(openEditorInApp = false)
        }
        stopOverlayObserver()
        cachedNodes.clear()
        cachedSnapshotPackage = null
        clearPriorScreenSnapshot()
        screenshotExecutor.shutdownNow()
        if (instance === this) {
            instance = null
        }
        _isConnected.value = false
        super.onDestroy()
    }

    fun startRecording(): Boolean {
        synchronized(recordingLock) {
            recordedSteps.clear()
            recordedTargetPackage = ""
            recordedLastAppPackage = ""
            lastScrollRecordedAtMs = 0L
            lastScrollDirection = null
            _recordedStepCount.value = 0
            _completedRecordingDraft.value = null
            _isRecording.value = true
        }
        applyEventTypes(baselineEventTypes or RECORDING_EXTRA_EVENT_TYPES)
        updateRecorderPill(stepCount = 0)
        return true
    }

    fun stopRecording(openEditorInApp: Boolean = true): UiRecipe? {
        val draft: UiRecipe?
        synchronized(recordingLock) {
            val wasRecording = _isRecording.value
            _isRecording.value = false
            val stepsCopy = recordedSteps.toList()
            val targetPkg = recordedTargetPackage.ifBlank {
                stepsCopy.firstOrNull { it.targetPackage.isNotBlank() }?.targetPackage.orEmpty()
            }
            val appLabel = if (targetPkg.isNotBlank()) {
                resolveAppLabel(targetPkg)
            } else {
                ""
            }
            draft = if (wasRecording) {
                val now = ConversationStore.nowIso()
                val rawRecipe = UiRecipe(
                    recipeId = "rcp_${UUID.randomUUID().toString().take(8)}",
                    name = if (appLabel.isNotBlank()) "$appLabel workflow" else "Recorded workflow",
                    targetPackage = targetPkg,
                    targetAppLabel = appLabel,
                    steps = stepsCopy,
                    parameters = emptyList(),
                    createdAt = now,
                    updatedAt = now,
                )
                UiRecipeSanitizer.sanitize(rawRecipe)
            } else {
                null
            }
            recordedSteps.clear()
            recordedTargetPackage = ""
            recordedLastAppPackage = ""
            _recordedStepCount.value = 0
        }
        applyEventTypes(baselineEventTypes)
        recorderOverlayController?.dismiss()
        if (draft != null) {
            _completedRecordingDraft.value = draft
            if (openEditorInApp) {
                runCatching {
                    val intent = Intent(this, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                    startActivity(intent)
                }
            }
        }
        return draft
    }

    private fun applyEventTypes(eventTypes: Int) {
        val info = serviceInfo?.let { existing ->
            AccessibilityServiceInfo().apply {
                this.eventTypes = eventTypes
                feedbackType = existing.feedbackType.takeIf { it != 0 }
                    ?: AccessibilityServiceInfo.FEEDBACK_GENERIC
                flags = existing.flags
                notificationTimeout = existing.notificationTimeout
                packageNames = existing.packageNames
            }
        } ?: AccessibilityServiceInfo().apply {
            this.eventTypes = eventTypes
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            flags = AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            notificationTimeout = 150L
        }
        runCatching { serviceInfoApplier(info) }
    }

    private fun updateRecorderPill(stepCount: Int) {
        val app = applicationContext as? AgyntApp
        val preset = app?.preferences?.themePreset?.value ?: AgyntThemePreset.OBSIDIAN
        val controller = recorderOverlayController ?: RecipeRecorderOverlayController(
            context = this,
            onStopClicked = { stopRecording(openEditorInApp = true) },
        ).also { recorderOverlayController = it }
        runCatching { controller.showOrUpdate(stepCount = stepCount, themePreset = preset) }
    }

    private fun captureRecordingEvent(event: AccessibilityEvent) {
        val eventPkg = event.packageName?.toString()?.trim().orEmpty()
        if (eventPkg.isEmpty() || eventPkg == packageName || eventPkg == "com.android.systemui") {
            return
        }

        val dm = resources.displayMetrics
        val screenW = dm.widthPixels
        val screenH = dm.heightPixels

        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                if (!AndroidPackageNameValidator.isValid(eventPkg)) return
                synchronized(recordingLock) {
                    if (recordedLastAppPackage == eventPkg) return
                    recordedLastAppPackage = eventPkg
                    if (recordedTargetPackage.isBlank()) {
                        recordedTargetPackage = eventPkg
                    }
                    val appLabel = resolveAppLabel(eventPkg)
                    val step = UiRecipeStep(
                        action = UiRecipeActionType.APP_LAUNCH,
                        label = "\"$appLabel\"",
                        targetPackage = eventPkg,
                        matchHint = "benign",
                    )
                    recordedSteps.add(UiRecipeSanitizer.sanitizeStep(step))
                    _recordedStepCount.value = recordedSteps.size
                }
                updateRecorderPill(_recordedStepCount.value)
            }

            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                val source = event.source
                val summary = if (source != null) {
                    try {
                        buildNodeSummary(source, "rec", eventPkg)
                    } finally {
                        safeRecycle(source)
                    }
                } else {
                    val fallbackText = event.text.joinToString(" ") { it?.toString().orEmpty() }.trim()
                    val fallbackDesc = event.contentDescription?.toString().orEmpty().trim()
                    UiNodeSummary(
                        nodeId = "rec",
                        className = event.className?.toString().orEmpty(),
                        text = if (event.isPassword) "" else fallbackText,
                        contentDescription = fallbackDesc,
                        packageName = eventPkg,
                        clickable = true,
                        editable = false,
                        scrollable = false,
                        password = event.isPassword,
                        bounds = "",
                    )
                }
                val locator = SemanticNodeLocator.fromNodeSummary(summary, screenW, screenH)
                val controlType = PhoneToolRegistry.formatControlType(summary.className)
                val shownLabel = when {
                    summary.password -> "password field"
                    summary.text.isNotBlank() -> "\"${UiRecipeSanitizer.redactLabel(summary.text).take(60)}\" $controlType"
                    summary.contentDescription.isNotBlank() -> "\"${UiRecipeSanitizer.redactLabel(summary.contentDescription).take(60)}\" $controlType"
                    else -> controlType
                }
                synchronized(recordingLock) {
                    if (recordedTargetPackage.isBlank()) recordedTargetPackage = eventPkg
                    val step = UiRecipeStep(
                        action = UiRecipeActionType.TAP,
                        label = shownLabel,
                        targetPackage = eventPkg,
                        locator = locator,
                        matchHint = locator.primaryMatchHint(),
                    )
                    recordedSteps.add(UiRecipeSanitizer.sanitizeStep(step))
                    _recordedStepCount.value = recordedSteps.size
                }
                updateRecorderPill(_recordedStepCount.value)
            }

            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                val source = event.source
                val summary = if (source != null) {
                    try {
                        buildNodeSummary(source, "rec", eventPkg)
                    } finally {
                        safeRecycle(source)
                    }
                } else {
                    UiNodeSummary(
                        nodeId = "rec",
                        className = event.className?.toString().orEmpty(),
                        text = "",
                        contentDescription = event.contentDescription?.toString().orEmpty(),
                        packageName = eventPkg,
                        clickable = true,
                        editable = true,
                        scrollable = false,
                        password = event.isPassword,
                        bounds = "",
                    )
                }
                val isPassword = summary.password || event.isPassword
                val rawTyped = if (isPassword) {
                    ""
                } else {
                    val eventText = event.text.joinToString("") { it?.toString().orEmpty() }
                    eventText.ifBlank { summary.text }
                }
                val locator = SemanticNodeLocator.fromNodeSummary(
                    summary.copy(text = "", editable = true, password = isPassword),
                    screenW,
                    screenH,
                )
                val fieldHint = summary.contentDescription.ifBlank {
                    summary.viewIdResourceName.substringAfterLast('/').replace('_', ' ')
                }.trim()
                val label = when {
                    isPassword && fieldHint.isNotBlank() -> "password field \"${UiRecipeSanitizer.redactLabel(fieldHint).take(50)}\""
                    isPassword -> "password field"
                    fieldHint.isNotBlank() -> "field \"${UiRecipeSanitizer.redactLabel(fieldHint).take(50)}\""
                    else -> "text field"
                }
                val isSecret = UiRecipeSanitizer.isSecretOrSensitiveText(rawTyped, isPasswordField = isPassword)
                val step = UiRecipeSanitizer.sanitizeStep(
                    UiRecipeStep(
                        action = UiRecipeActionType.TYPE,
                        label = label,
                        targetPackage = eventPkg,
                        locator = locator,
                        textValue = if (isSecret) "" else rawTyped,
                        parameterName = if (isSecret) "secret_input" else null,
                        matchHint = locator.primaryMatchHint(),
                        redactedSecret = isSecret,
                    ),
                )
                synchronized(recordingLock) {
                    if (recordedTargetPackage.isBlank()) recordedTargetPackage = eventPkg
                    val last = recordedSteps.lastOrNull()
                    if (last != null &&
                        last.action == UiRecipeActionType.TYPE &&
                        last.targetPackage == eventPkg &&
                        isSameTargetLocator(last.locator, step.locator)
                    ) {
                        recordedSteps[recordedSteps.lastIndex] = step.copy(
                            stepId = last.stepId,
                            parameterName = last.parameterName ?: step.parameterName,
                            redactedSecret = last.redactedSecret || step.redactedSecret,
                        )
                    } else {
                        recordedSteps.add(step)
                    }
                    _recordedStepCount.value = recordedSteps.size
                }
                updateRecorderPill(_recordedStepCount.value)
            }

            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                val direction = inferScrollDirection(event)
                val nowMs = System.currentTimeMillis()
                synchronized(recordingLock) {
                    if (recordedTargetPackage.isBlank()) recordedTargetPackage = eventPkg
                    if (lastScrollDirection == direction && (nowMs - lastScrollRecordedAtMs) < 900L &&
                        recordedSteps.lastOrNull()?.action == UiRecipeActionType.SCROLL
                    ) {
                        lastScrollRecordedAtMs = nowMs
                        return
                    }
                    lastScrollDirection = direction
                    lastScrollRecordedAtMs = nowMs
                    val step = UiRecipeStep(
                        action = UiRecipeActionType.SCROLL,
                        label = direction.name.lowercase(),
                        targetPackage = eventPkg,
                        scrollDirection = direction,
                        matchHint = "benign",
                    )
                    recordedSteps.add(step)
                    _recordedStepCount.value = recordedSteps.size
                }
                updateRecorderPill(_recordedStepCount.value)
            }
        }
    }

    private fun isSameTargetLocator(a: SemanticNodeLocator?, b: SemanticNodeLocator?): Boolean {
        if (a == null || b == null) return false
        if (a.packageName != b.packageName) return false
        if (a.viewIdResourceName.isNotBlank() && b.viewIdResourceName.isNotBlank()) {
            return a.viewIdResourceName == b.viewIdResourceName
        }
        if (a.contentDescription.isNotBlank() && b.contentDescription.isNotBlank()) {
            return a.contentDescription == b.contentDescription && a.className == b.className
        }
        return a.className == b.className && a.relativeBounds == b.relativeBounds
    }

    private fun inferScrollDirection(event: AccessibilityEvent): ScrollDirection {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val dx = event.scrollDeltaX
            val dy = event.scrollDeltaY
            if (dx != 0 || dy != 0) {
                return if (kotlin.math.abs(dy) >= kotlin.math.abs(dx)) {
                    if (dy >= 0) ScrollDirection.DOWN else ScrollDirection.UP
                } else {
                    if (dx >= 0) ScrollDirection.RIGHT else ScrollDirection.LEFT
                }
            }
        }
        return ScrollDirection.DOWN
    }

    private fun buildNodeSummary(
        node: AccessibilityNodeInfo,
        nodeId: String,
        fallbackPackage: String,
    ): UiNodeSummary {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val isPassword = node.isPassword
        val rawText = if (isPassword) "" else node.text?.toString().orEmpty()
        val rawDesc = node.contentDescription?.toString().orEmpty()
        val boundsStr = if (rect.isEmpty) "" else "[${rect.left},${rect.top}][${rect.right},${rect.bottom}]"
        return UiNodeSummary(
            nodeId = nodeId,
            className = node.className?.toString().orEmpty(),
            text = rawText,
            contentDescription = rawDesc,
            packageName = node.packageName?.toString().orEmpty().ifBlank { fallbackPackage },
            clickable = node.isClickable,
            editable = node.isEditable,
            scrollable = node.isScrollable,
            password = isPassword,
            bounds = boundsStr,
            viewIdResourceName = node.viewIdResourceName.orEmpty(),
        )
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
        recorderOverlayController?.dismiss()
        recorderOverlayController = null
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
                    viewIdResourceName = node.viewIdResourceName.orEmpty(),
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

        val isVisualOnlyCandidate = treeSnapshot.nodes.isEmpty()
        val canAttemptScreenshot = config.visualCaptureEnabled &&
            (screenshotCapturer != null || sdkIntProvider() >= Build.VERSION_CODES.R)
        if (isVisualOnlyCandidate && !canAttemptScreenshot) return

        val label = appLabelResolver(rootPkg).ifBlank {
            AmbientScreenSnapshotPolicy.fallbackAppLabel(rootPkg)
        }
        val captureGen = ambientCaptureGeneration.incrementAndGet()

        val shouldCaptureScreenshot = canAttemptScreenshot && shouldTriggerAmbientScreenshot(
            eventType = eventType,
            packageName = rootPkg,
            nowElapsedMs = now,
        )

        if (!isVisualOnlyCandidate) {
            // Preserve existing screenshot for the same package if this event is throttled
            // so rapid content updates don't strip a fresh screenshot.
            val existingSamePkg = synchronized(ambientSnapshotLock) {
                retainedPriorScreen?.takeIf {
                    !shouldCaptureScreenshot &&
                        it.packageName == rootPkg &&
                        it.hasScreenshot &&
                        it.isFresh(now)
                }
            }
            val prior = PriorScreenSnapshot(
                packageName = rootPkg,
                appLabel = label,
                formattedTree = treeSnapshot.formattedTree,
                nodeCount = treeSnapshot.nodes.size,
                capturedAtElapsedMs = now,
                screenshotJpeg = existingSamePkg?.screenshotJpeg,
                screenshotWidth = existingSamePkg?.screenshotWidth ?: 0,
                screenshotHeight = existingSamePkg?.screenshotHeight ?: 0,
                visualOnly = false,
            )
            synchronized(ambientSnapshotLock) {
                retainedPriorScreen = prior
                lastAmbientCaptureElapsedMs = now
                lastAmbientCapturePackage = rootPkg
            }
        }

        if (shouldCaptureScreenshot) {
            synchronized(ambientSnapshotLock) {
                lastAmbientScreenshotElapsedMs = now
                lastAmbientScreenshotPackage = rootPkg
            }
            requestEphemeralScreenshot { encoded ->
                if (encoded == null) return@requestEphemeralScreenshot
                val currentConfig = ambientCaptureConfigProvider()
                if (!currentConfig.enabled || !currentConfig.visualCaptureEnabled) return@requestEphemeralScreenshot
                val currentDisposition = AmbientScreenSnapshotPolicy.evaluate(
                    packageName = rootPkg,
                    selfPackage = selfPkg,
                    launcherPackages = launcherPackagesProvider(),
                    userExcludedPackages = currentConfig.excludedPackages,
                )
                if (currentDisposition != AmbientCaptureDisposition.CAPTURE) return@requestEphemeralScreenshot
                synchronized(ambientSnapshotLock) {
                    if (ambientCaptureGeneration.get() != captureGen) return@requestEphemeralScreenshot
                    val capturedAt = clockMs()
                    retainedPriorScreen = PriorScreenSnapshot(
                        packageName = rootPkg,
                        appLabel = label,
                        formattedTree = if (isVisualOnlyCandidate) "" else treeSnapshot.formattedTree,
                        nodeCount = treeSnapshot.nodes.size,
                        capturedAtElapsedMs = capturedAt,
                        screenshotJpeg = encoded.bytes,
                        screenshotWidth = encoded.width,
                        screenshotHeight = encoded.height,
                        visualOnly = isVisualOnlyCandidate,
                    )
                    lastAmbientCaptureElapsedMs = capturedAt
                    lastAmbientCapturePackage = rootPkg
                }
            }
        }
    }

    private fun shouldTriggerAmbientScreenshot(
        eventType: Int,
        packageName: String,
        nowElapsedMs: Long,
    ): Boolean {
        val lastPkg = lastAmbientScreenshotPackage
        val lastMs = lastAmbientScreenshotElapsedMs
        val isForegroundTransition = eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            packageName != lastPkg
        if (isForegroundTransition) return true
        if (lastMs == Long.MIN_VALUE) return true
        return (nowElapsedMs - lastMs) !in 0L until AMBIENT_SCREENSHOT_THROTTLE_MS
    }

    private fun requestEphemeralScreenshot(
        onResult: (AttachmentStagingManager.EncodedJpeg?) -> Unit,
    ) {
        if (sdkIntProvider() < Build.VERSION_CODES.R) {
            onResult(null)
            return
        }
        val customCapturer = screenshotCapturer
        if (customCapturer != null) {
            runCatching { customCapturer(onResult) }
            return
        }
        if (!screenshotInFlight.compareAndSet(false, true)) {
            onResult(null)
            return
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    screenshotExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshot: ScreenshotResult) {
                            val encoded = try {
                                val buffer = screenshot.hardwareBuffer
                                val colorSpace = screenshot.colorSpace
                                val hwBitmap = try {
                                    Bitmap.wrapHardwareBuffer(buffer, colorSpace)
                                } finally {
                                    runCatching { buffer.close() }
                                }
                                if (hwBitmap == null) {
                                    null
                                } else {
                                    val swBitmap = try {
                                        hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                                    } finally {
                                        hwBitmap.recycle()
                                    }
                                    if (swBitmap == null) {
                                        null
                                    } else {
                                        try {
                                            if (AttachmentStagingManager.isBlankScreenshot(swBitmap)) {
                                                null
                                            } else {
                                                AttachmentStagingManager.encodeBitmapToJpegBytes(
                                                    bitmap = swBitmap,
                                                    maxDimensionPx = PriorScreenSnapshot.MAX_SCREENSHOT_DIM_PX,
                                                    maxBytes = PriorScreenSnapshot.MAX_SCREENSHOT_BYTES,
                                                )
                                            }
                                        } finally {
                                            swBitmap.recycle()
                                        }
                                    }
                                }
                            } catch (_: Throwable) {
                                null
                            } finally {
                                screenshotInFlight.set(false)
                            }
                            onResult(encoded)
                        }

                        override fun onFailure(errorCode: Int) {
                            // Cleanly ignore FLAG_SECURE (ERROR_TAKE_SCREENSHOT_SECURE_WINDOW),
                            // rate-limit errors, or transient failures without crashing or toasting.
                            screenshotInFlight.set(false)
                            onResult(null)
                        }
                    },
                )
            } else {
                screenshotInFlight.set(false)
                onResult(null)
            }
        } catch (_: Throwable) {
            screenshotInFlight.set(false)
            onResult(null)
        }
    }

    /**
     * Captures an ephemeral downscaled JPEG screenshot of the currently active screen on demand
     * (e.g., for MCP `screen_read_tree` with `include_screenshot=true`), enforcing
     * [AmbientScreenSnapshotPolicy] before invoking `takeScreenshot()`.
     */
    suspend fun captureActiveScreenScreenshot(
        targetPackage: String? = null,
        timeoutMs: Long = 3_000L,
    ): AttachmentStagingManager.EncodedJpeg? {
        val pkg = targetPackage?.takeIf { it.isNotBlank() } ?: getActiveWindowPackage()
        val config = ambientCaptureConfigProvider()
        val disposition = AmbientScreenSnapshotPolicy.evaluate(
            packageName = pkg,
            selfPackage = packageName.orEmpty(),
            launcherPackages = launcherPackagesProvider(),
            userExcludedPackages = config.excludedPackages,
        )
        if (disposition == AmbientCaptureDisposition.DENY_AND_CLEAR) {
            clearPriorScreenSnapshot()
            return null
        }
        if (screenshotCapturer == null && sdkIntProvider() < Build.VERSION_CODES.R) {
            return null
        }
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                requestEphemeralScreenshot { encoded ->
                    if (cont.isActive) {
                        cont.resume(encoded)
                    }
                }
            }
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
        ambientCaptureGeneration.incrementAndGet()
        synchronized(ambientSnapshotLock) {
            retainedPriorScreen = null
            lastAmbientCaptureElapsedMs = Long.MIN_VALUE
            lastAmbientCapturePackage = null
            lastAmbientScreenshotElapsedMs = Long.MIN_VALUE
            lastAmbientScreenshotPackage = null
        }
    }

    fun clearPriorScreenSnapshotIfPackageMatches(targetPackage: String) {
        val clean = targetPackage.trim()
        if (clean.isEmpty()) return
        synchronized(ambientSnapshotLock) {
            if (retainedPriorScreen?.packageName.equals(clean, ignoreCase = true)) {
                ambientCaptureGeneration.incrementAndGet()
                retainedPriorScreen = null
                lastAmbientCapturePackage = null
                lastAmbientCaptureElapsedMs = Long.MIN_VALUE
                lastAmbientScreenshotElapsedMs = Long.MIN_VALUE
                lastAmbientScreenshotPackage = null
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

    fun getActiveWindowPackage(): String? {
        val root = rootInActiveWindowProvider() ?: return null
        return try {
            root.packageName?.toString()?.trim()?.ifBlank { null }
        } finally {
            safeRecycle(root)
        }
    }

    fun describeNodeByLocator(
        locator: SemanticNodeLocator,
        requireEditable: Boolean = false,
    ): UiNodeSummary? {
        val match = findMatchingLiveNodeBySemanticLocator(locator, requireEditable = requireEditable)
            ?: return null
        return try {
            match.liveSummary
        } finally {
            safeRecycle(match.node)
        }
    }

    fun tapNodeByLocator(locator: SemanticNodeLocator): String {
        verifyActiveWindowPackage(locator.packageName)
        val match = findMatchingLiveNodeBySemanticLocator(locator, requireEditable = false)
            ?: throw IllegalStateException("Could not find target control (${locator.primaryMatchHint()}) on screen.")
        val matched = match.node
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
                return "Tapped ${match.liveSummary.text.ifBlank { match.liveSummary.contentDescription.ifBlank { match.liveSummary.className.substringAfterLast('.') } }}."
            }
            val parsed = ScreenBounds.parse(match.liveSummary.bounds)
                ?: throw IllegalStateException("Failed to tap matched control (empty bounds).")
            val cx = (parsed.left + parsed.right) * 0.5f
            val cy = (parsed.top + parsed.bottom) * 0.5f
            val ok = dispatchTapGesture(cx, cy)
            return if (ok) {
                "Tapped control at (${cx.toInt()}, ${cy.toInt()})."
            } else {
                throw IllegalStateException("Failed to tap matched control.")
            }
        } finally {
            safeRecycle(matched)
        }
    }

    fun typeIntoNodeByLocator(locator: SemanticNodeLocator, text: String): String {
        verifyActiveWindowPackage(locator.packageName)
        val match = findMatchingLiveNodeBySemanticLocator(locator, requireEditable = true)
            ?: throw IllegalStateException("Could not find editable target field (${locator.primaryMatchHint()}) on screen.")
        val matched = match.node
        try {
            matched.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val ok = matched.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (!ok) {
                throw IllegalStateException("Failed to set text on matched field.")
            }
            val label = if (match.liveSummary.password) "[PASSWORD]" else "${text.length} character(s)"
            return "Entered $label into field."
        } finally {
            safeRecycle(matched)
        }
    }

    private fun findMatchingLiveNodeBySemanticLocator(
        locator: SemanticNodeLocator,
        requireEditable: Boolean,
    ): LiveNodeMatch? {
        val root = rootInActiveWindowProvider() ?: return null
        val rootPkg = root.packageName?.toString().orEmpty()
        if (locator.packageName.isNotBlank() && rootPkg != locator.packageName) {
            safeRecycle(root)
            return null
        }

        val collectedNodes = mutableListOf<AccessibilityNodeInfo>()
        val collectedSummaries = mutableListOf<UiNodeSummary>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0

        while (queue.isNotEmpty() && visited < 400) {
            val node = queue.removeFirst()
            visited++
            val summary = buildNodeSummary(node, "sem_${collectedSummaries.size + 1}", rootPkg)
            collectedNodes.add(node)
            collectedSummaries.add(summary)

            val count = node.childCount
            for (i in 0 until count) {
                node.getChild(i)?.let { child ->
                    if (queue.size < 400) queue.add(child) else safeRecycle(child)
                }
            }
        }
        while (queue.isNotEmpty()) {
            safeRecycle(queue.removeFirst())
        }

        val dm = resources.displayMetrics
        val best = SemanticNodeMatcher.findBestMatch(
            locator = locator,
            candidates = collectedSummaries,
            screenWidth = dm.widthPixels,
            screenHeight = dm.heightPixels,
            requireEditable = requireEditable,
        )

        val matchedIndex = best?.index ?: -1
        var matchedNode: AccessibilityNodeInfo? = null
        collectedNodes.forEachIndexed { idx, node ->
            if (idx == matchedIndex) {
                matchedNode = node
            } else {
                safeRecycle(node)
            }
        }

        return if (best != null && matchedNode != null) {
            LiveNodeMatch(
                node = matchedNode,
                liveSummary = best.summary,
                rootPackageName = rootPkg,
            )
        } else {
            null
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
            val liveViewId = node.viewIdResourceName.orEmpty()
            val viewIdMatches = locator.summary.viewIdResourceName.isNotBlank() &&
                liveViewId == locator.summary.viewIdResourceName
            val boundsMatch = rect == locator.bounds
            val editableOk = !requireEditable || node.isEditable
            val passwordMatches = node.isPassword == locator.summary.password
            val liveDesc = node.contentDescription?.toString().orEmpty()
            val descMatches = liveDesc == locator.summary.contentDescription
            val liveText = if (node.isPassword) "" else node.text?.toString().orEmpty()
            val textMatches = liveText == locator.summary.text

            if (packageMatches && classMatches && (boundsMatch || viewIdMatches) && editableOk && passwordMatches && descMatches && textMatches) {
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
                    viewIdResourceName = liveViewId,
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
        internal const val AMBIENT_SCREENSHOT_THROTTLE_MS = 2_000L

        const val DEFAULT_EVENT_TYPES =
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED

        const val RECORDING_EXTRA_EVENT_TYPES =
            AccessibilityEvent.TYPE_VIEW_CLICKED or
                AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED or
                AccessibilityEvent.TYPE_VIEW_SCROLLED

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val _isOverlayShowing = MutableStateFlow(false)
        val isOverlayShowing: StateFlow<Boolean> = _isOverlayShowing.asStateFlow()

        private val _isRecording = MutableStateFlow(false)
        val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

        private val _recordedStepCount = MutableStateFlow(0)
        val recordedStepCount: StateFlow<Int> = _recordedStepCount.asStateFlow()

        private val _completedRecordingDraft = MutableStateFlow<UiRecipe?>(null)
        val completedRecordingDraft: StateFlow<UiRecipe?> = _completedRecordingDraft.asStateFlow()

        fun consumeCompletedRecordingDraft(): UiRecipe? {
            val draft = _completedRecordingDraft.value
            _completedRecordingDraft.value = null
            return draft
        }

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

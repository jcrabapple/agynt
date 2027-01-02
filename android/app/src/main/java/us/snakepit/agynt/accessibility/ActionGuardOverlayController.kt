package us.snakepit.agynt.accessibility

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import us.snakepit.agynt.mcp.ActionGuardDecision
import us.snakepit.agynt.mcp.PendingActionGuard
import us.snakepit.agynt.theme.AgyntColors
import us.snakepit.agynt.theme.AgyntThemePreset
import kotlin.math.max
import kotlin.math.min

/**
 * Renders the floating Action Guard approval card and optional target-node highlight ring
 * inside [WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY] windows.
 *
 * The card window is focusable with [WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL] so hardware
 * keyboards, Switch Access, and TalkBack can operate the approval controls while outside touches
 * pass through; the highlight ring remains non-focusable and non-touchable.
 *
 * Requires no SYSTEM_ALERT_WINDOW permission because [AgyntAccessibilityService] holds the
 * accessibility overlay privilege once enabled by the user.
 */
internal class ActionGuardOverlayController(
    private val context: Context,
    private val onResolve: (requestId: String, decision: ActionGuardDecision) -> Unit,
    private val windowManager: WindowManager =
        context.getSystemService(Context.WINDOW_SERVICE) as WindowManager,
) {
    private var cardRootView: View? = null
    private var highlightView: ActionGuardHighlightView? = null
    private var activeRequestId: String? = null
    private var activeColors: AgyntColors? = null
    private var showRawDetails: Boolean = false

    val isShowing: Boolean
        get() = cardRootView != null

    /**
     * Attaches or updates the accessibility overlay windows for [guard].
     * Returns true if the card window is attached and visible, or false if attaching failed
     * so callers can fall back to inline notification actions.
     */
    fun showOrUpdate(
        guard: PendingActionGuard,
        themePreset: AgyntThemePreset,
    ): Boolean = showOrUpdate(guard = guard, colors = themePreset.colors())

    fun showOrUpdate(
        guard: PendingActionGuard,
        colors: AgyntColors,
    ): Boolean {
        val isNewRequest = activeRequestId != guard.requestId
        if (isNewRequest) {
            showRawDetails = false
        }
        val needsRebuild = cardRootView == null || isNewRequest || activeColors != colors
        if (!needsRebuild) {
            updateHighlightWindow(guard, colors)
            return true
        }

        // Detach any prior windows before attaching fresh views for the new guard/theme.
        dismiss()

        updateHighlightWindow(guard, colors)

        val cardView = buildCardRootView(guard, colors)
        val cardParams = createCardLayoutParams()
        val attached = runCatching {
            windowManager.addView(cardView, cardParams)
            true
        }.getOrElse {
            removeHighlightWindow()
            false
        }

        if (attached) {
            cardRootView = cardView
            activeRequestId = guard.requestId
            activeColors = colors
            requestInitialFocus(cardView)
        }
        return attached
    }

    fun dismiss() {
        removeCardWindow()
        removeHighlightWindow()
        activeRequestId = null
        activeColors = null
        showRawDetails = false
    }

    private fun updateHighlightWindow(
        guard: PendingActionGuard,
        colors: AgyntColors,
    ) {
        val bounds = guard.targetBounds?.takeUnless { it.isEmpty }
        if (bounds == null) {
            removeHighlightWindow()
            return
        }
        val accent = if (guard.isSensitive) colors.signalCrimson else colors.signalAmber
        val existing = highlightView
        if (existing != null) {
            existing.updateTarget(bounds, accent.toArgb())
            return
        }
        val overlay = ActionGuardHighlightView(context).apply {
            tag = TAG_HIGHLIGHT_VIEW
            updateTarget(bounds, accent.toArgb())
        }
        val params = createHighlightLayoutParams()
        val added = runCatching {
            windowManager.addView(overlay, params)
            true
        }.getOrDefault(false)
        if (added) {
            highlightView = overlay
        }
    }

    private fun removeCardWindow() {
        val view = cardRootView ?: return
        cardRootView = null
        runCatching { windowManager.removeViewImmediate(view) }
            .onFailure { runCatching { windowManager.removeView(view) } }
    }

    private fun removeHighlightWindow() {
        val view = highlightView ?: return
        highlightView = null
        runCatching { windowManager.removeViewImmediate(view) }
            .onFailure { runCatching { windowManager.removeView(view) } }
    }

    private fun buildCardRootView(
        guard: PendingActionGuard,
        colors: AgyntColors,
    ): View {
        val accent = if (guard.isSensitive) colors.signalCrimson else colors.signalAmber
        val accentArgb = accent.toArgb()
        val crimsonArgb = colors.signalCrimson.toArgb()
        var resolved = false

        fun dispatchDecision(decision: ActionGuardDecision) {
            if (resolved) return
            resolved = true
            dismiss()
            onResolve(guard.requestId, decision)
        }

        val focusStrokeArgb = colors.inkPrimary.toArgb()
        val labelText = when {
            guard.isSensitive -> "Sensitive action · one-time approval only"
            guard.isBatchApproval -> "Batch approval · one-time only"
            else -> "Phone action approval"
        }

        val outerContainer = object : FrameLayout(context) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                        return true
                    }
                    if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                        dispatchDecision(ActionGuardDecision.DENY)
                        return true
                    }
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            tag = TAG_OVERLAY_ROOT
            setPadding(dp(16), dp(8), dp(16), dp(24))
            clipToPadding = false
        }

        val card = LinearLayout(context).apply {
            tag = TAG_CARD_CONTAINER
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
            elevation = dpFloat(8)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpFloat(24)
                setColor(colors.stratumBase.toArgb())
                setStroke(dp(1.5f), accentArgb)
            }
            ViewCompat.setAccessibilityPaneTitle(this, "$labelText: ${guard.headline}")
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE
        }

        val labelView = TextView(context).apply {
            tag = TAG_LABEL
            text = labelText
            setTextColor(accentArgb)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        card.addView(labelView)

        val headlineView = TextView(context).apply {
            tag = TAG_HEADLINE
            text = guard.headline
            setTextColor(colors.inkPrimary.toArgb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(4)
            }
        }
        card.addView(headlineView)

        val bodyTextView = TextView(context).apply {
            tag = TAG_BODY
            text = if (showRawDetails) guard.rawArgsJson else guard.summary
            setTextColor(colors.inkSecondary.toArgb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (showRawDetails) 12f else 14f)
            typeface = if (showRawDetails) Typeface.MONOSPACE else Typeface.SANS_SERIF
            setLineSpacing(0f, 1.3f)
        }

        val batchListView: LinearLayout? = if (guard.isBatchApproval && guard.batchSteps.isNotEmpty()) {
            LinearLayout(context).apply {
                tag = TAG_BATCH_STEP_LIST
                orientation = LinearLayout.VERTICAL
                visibility = if (showRawDetails) View.GONE else View.VISIBLE
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = dp(8)
                }
                guard.batchSteps.forEach { step ->
                    val row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(8), dp(6), dp(8), dp(6))
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.RECTANGLE
                            cornerRadius = dpFloat(10)
                            setColor(
                                if (step.isSensitive) {
                                    colors.signalCrimsonDim.toArgb()
                                } else {
                                    colors.stratumBase.toArgb()
                                },
                            )
                            setStroke(
                                dp(1),
                                if (step.isSensitive) {
                                    colors.signalCrimson.toArgb()
                                } else {
                                    colors.hairline.toArgb()
                                },
                            )
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        ).apply {
                            topMargin = dp(4)
                        }
                    }
                    val numView = TextView(context).apply {
                        text = step.stepNumber.toString().padStart(2, '0')
                        typeface = Typeface.MONOSPACE
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        setTextColor(
                            if (step.isSensitive) colors.signalCrimson.toArgb() else colors.inkMuted.toArgb(),
                        )
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        ).apply {
                            marginEnd = dp(8)
                        }
                    }
                    val descCol = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    val descView = TextView(context).apply {
                        text = step.description
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                        setTextColor(colors.inkPrimary.toArgb())
                    }
                    descCol.addView(descView)
                    if (step.isSensitive) {
                        val pauseView = TextView(context).apply {
                            text = "Auto-pause: ${step.sensitivityReason ?: "sensitive control"}"
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                            setTextColor(colors.signalCrimson.toArgb())
                        }
                        descCol.addView(pauseView)
                    }
                    row.addView(numView)
                    row.addView(descCol)
                    addView(row)
                }
            }
        } else {
            null
        }

        val summaryInner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                bodyTextView,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
            if (batchListView != null) {
                addView(batchListView)
            }
        }

        val summaryScroll = MaxHeightScrollView(
            context,
            maxHeightPx = dp(if (guard.isBatchApproval) 240 else 160),
        ).apply {
            isVerticalScrollBarEnabled = true
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpFloat(14)
                setColor(colors.stratumWell.toArgb())
                setStroke(dp(1), colors.hairline.toArgb())
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(12)
            }
            addView(
                summaryInner,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        card.addView(summaryScroll)

        val detailsButton = TextView(context).apply {
            tag = TAG_DETAILS_BTN
            text = if (showRawDetails) "Hide details" else "Details"
            contentDescription = text
            setTextColor(colors.inkSecondary.toArgb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            minHeight = dp(48)
            setPadding(dp(4), dp(8), dp(12), dp(8))
            isClickable = true
            isFocusable = true
            isFocusableInTouchMode = false
            applyButtonAccessibilityRole(this)
            background = createPillRipple(
                fillColor = android.graphics.Color.TRANSPARENT,
                strokeColor = null,
                focusStrokeColor = focusStrokeArgb,
                rippleColor = colors.stratumRaised.toArgb(),
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(4)
            }
            setOnClickListener {
                showRawDetails = !showRawDetails
                bodyTextView.text = if (showRawDetails) guard.rawArgsJson else guard.summary
                bodyTextView.typeface = if (showRawDetails) Typeface.MONOSPACE else Typeface.SANS_SERIF
                bodyTextView.setTextSize(
                    TypedValue.COMPLEX_UNIT_SP,
                    if (showRawDetails) 12f else 14f,
                )
                batchListView?.visibility = if (showRawDetails) View.GONE else View.VISIBLE
                text = if (showRawDetails) "Hide details" else "Details"
                contentDescription = text
            }
        }
        card.addView(detailsButton)

        val buttonRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(8)
            }
        }

        val denyButton = createActionButton(
            tag = TAG_DENY_BTN,
            label = "Deny",
            textColor = crimsonArgb,
            fillColor = colors.stratumWell.toArgb(),
            strokeColor = crimsonArgb,
            focusStrokeColor = focusStrokeArgb,
            rippleColor = colors.signalCrimsonDim.toArgb(),
            horizontalPaddingDp = 20,
        ) {
            dispatchDecision(ActionGuardDecision.DENY)
        }
        buttonRow.addView(
            denyButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        val alwaysButton = createActionButton(
            tag = TAG_ALWAYS_BTN,
            label = "Always",
            textColor = colors.inkPrimary.toArgb(),
            fillColor = colors.stratumWell.toArgb(),
            strokeColor = colors.hairlineStrong.toArgb(),
            focusStrokeColor = focusStrokeArgb,
            rippleColor = colors.stratumRaised.toArgb(),
            horizontalPaddingDp = 16,
        ) {
            dispatchDecision(ActionGuardDecision.ALLOW_ALWAYS)
        }.apply {
            visibility = if (guard.allowAlways && !guard.isSensitive) View.VISIBLE else View.GONE
        }
        buttonRow.addView(
            alwaysButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = dp(8)
            },
        )

        val allowOnceButton = createActionButton(
            tag = TAG_ALLOW_ONCE_BTN,
            label = if (guard.isBatchApproval) "Approve batch" else "Allow once",
            textColor = colors.inkInverse.toArgb(),
            fillColor = accentArgb,
            strokeColor = null,
            focusStrokeColor = focusStrokeArgb,
            rippleColor = Color.White.copy(alpha = 0.22f).toArgb(),
            horizontalPaddingDp = 20,
        ) {
            dispatchDecision(ActionGuardDecision.ALLOW_ONCE)
        }
        buttonRow.addView(
            allowOnceButton,
            LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f,
            ).apply {
                marginStart = dp(8)
            },
        )

        card.addView(buttonRow)
        outerContainer.addView(
            card,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
            ),
        )
        return outerContainer
    }

    private fun createActionButton(
        tag: String,
        label: String,
        textColor: Int,
        fillColor: Int,
        strokeColor: Int?,
        focusStrokeColor: Int,
        rippleColor: Int,
        horizontalPaddingDp: Int,
        onClick: () -> Unit,
    ): TextView = TextView(context).apply {
        this.tag = tag
        text = label
        contentDescription = label
        setTextColor(textColor)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        gravity = Gravity.CENTER
        minHeight = dp(52)
        setPadding(dp(horizontalPaddingDp), dp(12), dp(horizontalPaddingDp), dp(12))
        isClickable = true
        isFocusable = true
        isFocusableInTouchMode = false
        applyButtonAccessibilityRole(this)
        background = createPillRipple(
            fillColor = fillColor,
            strokeColor = strokeColor,
            focusStrokeColor = focusStrokeColor,
            rippleColor = rippleColor,
        )
        setOnClickListener { onClick() }
    }

    private fun applyButtonAccessibilityRole(view: View) {
        ViewCompat.setAccessibilityDelegate(
            view,
            object : AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(
                    host: View,
                    info: AccessibilityNodeInfoCompat,
                ) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = Button::class.java.name
                }
            },
        )
    }

    private fun requestInitialFocus(cardRoot: View) {
        val target = listOf(TAG_DENY_BTN, TAG_ALWAYS_BTN, TAG_ALLOW_ONCE_BTN)
            .firstNotNullOfOrNull { tag ->
                cardRoot.findViewWithTag<View>(tag)?.takeIf {
                    it.visibility == View.VISIBLE && it.isFocusable
                }
            } ?: return
        if (!target.requestFocus()) {
            cardRoot.post { target.requestFocus() }
        }
    }

    private fun createPillRipple(
        fillColor: Int,
        strokeColor: Int?,
        focusStrokeColor: Int,
        rippleColor: Int,
    ): RippleDrawable {
        val focusedDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpFloat(999)
            setColor(fillColor)
            setStroke(dp(2.5f), focusStrokeColor)
        }
        val normalDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpFloat(999)
            setColor(fillColor)
            if (strokeColor != null) {
                setStroke(dp(1.5f), strokeColor)
            }
        }
        val content = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focusedDrawable)
            addState(intArrayOf(), normalDrawable)
        }
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpFloat(999)
            setColor(android.graphics.Color.WHITE)
        }
        return RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask)
    }

    internal fun createCardLayoutParams(): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

    internal fun createHighlightLayoutParams(): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

    private fun dp(value: Int): Int = dp(value.toFloat())

    private fun dp(value: Float): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            context.resources.displayMetrics,
        ).toInt().coerceAtLeast(1)

    private fun dpFloat(value: Float): Float =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            context.resources.displayMetrics,
        )

    private fun dpFloat(value: Int): Float = dpFloat(value.toFloat())

    companion object {
        const val TAG_OVERLAY_ROOT = "agynt_action_guard_overlay_root"
        const val TAG_CARD_CONTAINER = "agynt_action_guard_card"
        const val TAG_LABEL = "agynt_action_guard_label"
        const val TAG_HEADLINE = "agynt_action_guard_headline"
        const val TAG_BODY = "agynt_action_guard_body"
        const val TAG_DETAILS_BTN = "agynt_action_guard_details"
        const val TAG_DENY_BTN = "agynt_action_guard_deny"
        const val TAG_ALWAYS_BTN = "agynt_action_guard_always"
        const val TAG_ALLOW_ONCE_BTN = "agynt_action_guard_allow_once"
        const val TAG_HIGHLIGHT_VIEW = "agynt_action_guard_highlight"
        const val TAG_BATCH_STEP_LIST = "agynt_action_guard_batch_steps"
    }
}

private class MaxHeightScrollView(
    context: Context,
    private val maxHeightPx: Int,
) : ScrollView(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val cappedHeightSpec = MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)
        super.onMeasure(widthMeasureSpec, cappedHeightSpec)
    }
}

/**
 * Non-interactive full-screen overlay view that draws a subtle highlight ring
 * around the target node's screen bounds in the foreground app.
 */
internal class ActionGuardHighlightView(context: Context) : View(context) {
    private var targetBounds: ScreenBounds? = null
    private val ringRect = RectF()
    private val screenOrigin = IntArray(2)

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            6f,
            resources.displayMetrics,
        )
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            2.5f,
            resources.displayMetrics,
        )
    }

    private val outsetPx = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        3f,
        resources.displayMetrics,
    )

    private val defaultRadiusPx = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        14f,
        resources.displayMetrics,
    )

    private val circularThresholdPx = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        72f,
        resources.displayMetrics,
    )

    fun updateTarget(bounds: ScreenBounds, accentArgb: Int) {
        targetBounds = bounds
        strokePaint.color = accentArgb
        haloPaint.color = (accentArgb and 0x00FFFFFF) or 0x38000000
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bounds = targetBounds ?: return
        if (bounds.isEmpty) return

        getLocationOnScreen(screenOrigin)
        val offsetX = screenOrigin[0].toFloat()
        val offsetY = screenOrigin[1].toFloat()
        ringRect.set(
            bounds.left - offsetX - outsetPx,
            bounds.top - offsetY - outsetPx,
            bounds.right - offsetX + outsetPx,
            bounds.bottom - offsetY + outsetPx,
        )

        val w = ringRect.width()
        val h = ringRect.height()
        val aspect = if (h > 0f) w / h else 0f
        val radius = if (aspect in 0.75f..1.35f && max(w, h) <= circularThresholdPx) {
            min(w, h) / 2f
        } else {
            min(defaultRadiusPx, min(w, h) / 2f)
        }

        canvas.drawRoundRect(ringRect, radius, radius, haloPaint)
        canvas.drawRoundRect(ringRect, radius, radius, strokePaint)
    }
}

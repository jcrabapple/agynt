package us.snakepit.agynt.accessibility

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import us.snakepit.agynt.theme.AgyntColors
import us.snakepit.agynt.theme.AgyntThemePreset

/**
 * Compact floating recorder pill rendered inside [WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY]
 * while teach-by-demonstration recording is active. Requires no SYSTEM_ALERT_WINDOW permission.
 */
internal class RecipeRecorderOverlayController(
    private val context: Context,
    private val onStopClicked: () -> Unit,
    private val windowManager: WindowManager =
        context.getSystemService(Context.WINDOW_SERVICE) as WindowManager,
    private val onTogglePickValue: () -> Unit = {},
) {
    private var pillRootView: View? = null
    private var stepCountView: TextView? = null
    private var pickValueButton: TextView? = null
    private var activeThemePreset: AgyntThemePreset? = null

    val isShowing: Boolean
        get() = pillRootView != null

    fun showOrUpdate(
        stepCount: Int,
        themePreset: AgyntThemePreset,
        isPickValueMode: Boolean = false,
    ): Boolean {
        val existingRoot = pillRootView
        if (existingRoot != null && activeThemePreset == themePreset) {
            stepCountView?.text = formatStepLabel(stepCount)
            pickValueButton?.let { applyPickValueStyle(it, themePreset.colors(), isPickValueMode) }
            return true
        }

        dismiss()

        val colors = themePreset.colors()
        val view = buildPillView(stepCount, colors, isPickValueMode)
        val params = createPillLayoutParams()
        val attached = runCatching {
            windowManager.addView(view, params)
            true
        }.getOrDefault(false)

        if (attached) {
            pillRootView = view
            activeThemePreset = themePreset
        } else {
            stepCountView = null
            pickValueButton = null
        }
        return attached
    }

    fun dismiss() {
        val view = pillRootView ?: return
        pillRootView = null
        stepCountView = null
        pickValueButton = null
        activeThemePreset = null
        runCatching { windowManager.removeViewImmediate(view) }
            .onFailure { runCatching { windowManager.removeView(view) } }
    }

    private fun buildPillView(
        stepCount: Int,
        colors: AgyntColors,
        isPickValueMode: Boolean,
    ): View {
        val crimsonArgb = colors.signalCrimson.toArgb()

        val pill = LinearLayout(context).apply {
            tag = TAG_RECORDER_PILL_ROOT
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(6), dp(8), dp(6))
            elevation = dpFloat(8)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpFloat(999)
                setColor(colors.stratumBase.toArgb())
                setStroke(dp(1.5f), crimsonArgb)
            }
        }

        val dot = View(context).apply {
            tag = TAG_RECORDER_DOT
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(crimsonArgb)
            }
            layoutParams = LinearLayout.LayoutParams(dp(10), dp(10)).apply {
                marginEnd = dp(8)
            }
        }
        pill.addView(dot)

        val label = TextView(context).apply {
            tag = TAG_RECORDER_STEP_COUNT
            text = formatStepLabel(stepCount)
            setTextColor(colors.inkPrimary.toArgb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginEnd = dp(10)
            }
        }
        stepCountView = label
        pill.addView(label)

        val pickButton = TextView(context).apply {
            tag = TAG_RECORDER_PICK_VALUE_BTN
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            minHeight = dp(48)
            minWidth = dp(48)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            isClickable = true
            isFocusable = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginEnd = dp(6)
            }
            setOnClickListener {
                onTogglePickValue()
            }
        }
        applyPickValueStyle(pickButton, colors, isPickValueMode)
        pickValueButton = pickButton
        pill.addView(pickButton)

        val stopButton = TextView(context).apply {
            tag = TAG_RECORDER_STOP_BTN
            text = "Stop"
            contentDescription = "Stop recording recipe"
            setTextColor(colors.inkInverse.toArgb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            minHeight = dp(48)
            minWidth = dp(64)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            isClickable = true
            isFocusable = false
            val fill = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpFloat(999)
                setColor(crimsonArgb)
            }
            val mask = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpFloat(999)
                setColor(android.graphics.Color.WHITE)
            }
            background = RippleDrawable(
                ColorStateList.valueOf(Color.White.copy(alpha = 0.22f).toArgb()),
                fill,
                mask,
            )
            setOnClickListener {
                onStopClicked()
            }
        }
        pill.addView(stopButton)

        return pill
    }

    internal fun createPillLayoutParams(): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(48)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

    private fun applyPickValueStyle(
        button: TextView,
        colors: AgyntColors,
        isActive: Boolean,
    ) {
        val emeraldArgb = colors.signalEmerald.toArgb()
        val fillColor = if (isActive) emeraldArgb else colors.stratumRaised.toArgb()
        val textColor = if (isActive) colors.inkInverse.toArgb() else colors.signalEmerald.toArgb()
        val strokeColor = if (isActive) emeraldArgb else colors.signalEmerald.copy(alpha = 0.45f).toArgb()
        button.text = if (isActive) "Tap value…" else "Pick value"
        button.contentDescription = if (isActive) {
            "Pick value mode active. Tap a value on screen to extract text, or tap to cancel."
        } else {
            "Pick value on screen to extract text"
        }
        button.setTextColor(textColor)
        val fill = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpFloat(999)
            setColor(fillColor)
            setStroke(dp(1f), strokeColor)
        }
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpFloat(999)
            setColor(android.graphics.Color.WHITE)
        }
        button.background = RippleDrawable(
            ColorStateList.valueOf(Color.White.copy(alpha = 0.20f).toArgb()),
            fill,
            mask,
        )
    }

    private fun formatStepLabel(stepCount: Int): String =
        if (stepCount == 1) "REC · 1 step" else "REC · $stepCount steps"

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
        const val TAG_RECORDER_PILL_ROOT = "agynt_recipe_recorder_pill"
        const val TAG_RECORDER_DOT = "agynt_recipe_recorder_dot"
        const val TAG_RECORDER_STEP_COUNT = "agynt_recipe_recorder_step_count"
        const val TAG_RECORDER_PICK_VALUE_BTN = "agynt_recipe_recorder_pick_value"
        const val TAG_RECORDER_STOP_BTN = "agynt_recipe_recorder_stop"
    }
}

package cn.freeplayer.mini.feature.settings

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.AccessibilityDelegateCompat
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.source.HiddenModeTaps
import cn.freeplayer.mini.core.ui.FpIcons
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.FocusHelper
import cn.freeplayer.mini.core.ui.widget.FpIconView

/**
 * About page version row and anchor for hidden advanced mode.
 *
 * The version label keeps its position while an inline five-step trail grows
 * beneath it. Each tap gives immediate feedback; an idle window fades the trail
 * back to rest, and the fifth tap morphs the same row into a gold confirmation
 * state instead of jumping to another surface. Touch, D-pad and keyboard all
 * activate [performClick]; reduced motion swaps states without travel or scale.
 */
internal class HiddenUnlockView(
    context: Context,
    versionText: CharSequence,
    private val isTv: Boolean = Tokens.isTv(context),
    private val nowMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val motionEnabled: () -> Boolean = { Ui.motionEnabled(context) },
    private val onEvent: (HiddenModeTaps.Event) -> Unit = {},
) : LinearLayout(context) {

    private val palette = Tokens.palette(context)
    private val versionCopy = versionText.toString()
    private val taps = HiddenModeTaps()
    private val handler = Handler(Looper.getMainLooper())
    private val expiryTask = Runnable {
        if (advancedEnabled || !taps.active) return@Runnable
        if (!taps.expire(nowMs())) {
            scheduleExpiry(50L)
            return@Runnable
        }
        renderProgress(animate = true, pulseIndex = -1)
    }

    private val versionView: TextView = Ui.text(
        context,
        versionText,
        if (isTv) 15f else 13f,
        palette.textDim,
        maxLines = 2,
    )

    internal val statusRow: LinearLayout = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, Ui.dp(context, 4), 0, 0)
        visibility = GONE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    internal val checkIcon: FpIconView = FpIconView(context).apply {
        setIcon(FpIcons.check, if (isTv) 15 else 13, palette.accent)
        visibility = GONE
    }

    internal val pipsRow: LinearLayout = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    internal val pips: List<View> = List(HiddenModeTaps.TARGET_TAPS) { index ->
        View(context).apply {
            minimumWidth = Ui.dp(context, 10)
            minimumHeight = Ui.dp(context, 3)
            background = Ui.rounded(context, palette.line, 2f)
        }.also { pip ->
            pipsRow.addView(
                pip,
                LayoutParams(Ui.dp(context, 10), Ui.dp(context, 3)).apply {
                    if (index > 0) leftMargin = Ui.dp(context, 4)
                },
            )
        }
    }

    internal val statusLabel: TextView = Ui.text(
        context,
        "",
        if (isTv) 13f else 11.5f,
        palette.accent,
        maxLines = 2,
    )

    internal var advancedEnabled: Boolean = false
        private set

    init {
        orientation = VERTICAL
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        minimumHeight = Ui.dp(context, 48)
        isClickable = true
        isFocusable = true
        isFocusableInTouchMode = false
        FocusHelper.attach(this, 1.02f)
        ViewCompat.setAccessibilityDelegate(this, object : AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(
                host: View,
                info: AccessibilityNodeInfoCompat,
            ) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = "android.widget.Button"
            }
        })

        addView(versionView, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        statusRow.addView(
            checkIcon,
            LayoutParams(Ui.dp(context, if (isTv) 16 else 14), Ui.dp(context, if (isTv) 16 else 14)).apply {
                rightMargin = Ui.dp(context, 4)
            },
        )
        statusRow.addView(pipsRow, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        statusRow.addView(statusLabel, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = Ui.dp(context, 8)
        })
        addView(statusRow, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        updateDescription(null)
    }

    override fun performClick(): Boolean {
        val handled = super.performClick()
        handleTap()
        return handled
    }

    /** Reflect the persisted setting; enabling after the fifth tap is animated once. */
    fun bind(enabled: Boolean) {
        if (advancedEnabled == enabled) return
        advancedEnabled = enabled
        handler.removeCallbacks(expiryTask)
        if (enabled) {
            taps.reset()
            renderEnabled(animate = false)
        } else {
            taps.reset()
            statusRow.animate().cancel()
            statusRow.visibility = GONE
            statusRow.alpha = 1f
            statusRow.translationY = 0f
            updateDescription(null)
        }
    }

    private fun handleTap() {
        if (advancedEnabled) return
        val event = taps.tap(nowMs(), alreadyEnabled = false)
        if (event == HiddenModeTaps.Event.Enabled) {
            advancedEnabled = true
            taps.reset()
            handler.removeCallbacks(expiryTask)
            renderEnabled(animate = true)
            onEvent(event)
            return
        }
        val count = taps.taps
        renderProgress(animate = true, pulseIndex = count - 1)
        if (count > 0) scheduleExpiry() else handler.removeCallbacks(expiryTask)
        onEvent(event)
    }

    private fun renderProgress(animate: Boolean, pulseIndex: Int) {
        if (advancedEnabled) return
        val count = taps.taps
        if (count < 2) {
            hideStatus(animate)
            updateDescription(null)
            return
        }
        val label = context.getString(R.string.st_hidden_mode_progress, count)
        statusLabel.text = label
        statusLabel.setTextColor(palette.accent)
        checkIcon.visibility = GONE
        pipsRow.visibility = VISIBLE
        val motion = animate && motionEnabled()
        pips.forEachIndexed { index, pip ->
            val filled = index < count
            pip.background = Ui.rounded(context, if (filled) palette.accent else palette.line, 2f)
            pip.animate().cancel()
            if (motion && filled && index == pulseIndex) {
                pip.scaleX = 0.35f
                pip.alpha = 0.4f
                pip.animate().scaleX(1f).alpha(1f).setDuration(Tokens.motionMicroMs)
                    .setInterpolator(Ui.easeInterpolator()).start()
            } else {
                pip.scaleX = 1f
                pip.alpha = 1f
            }
        }
        val wasVisible = statusRow.visibility == VISIBLE
        statusRow.visibility = VISIBLE
        statusRow.animate().cancel()
        if (!wasVisible && motion) {
            statusRow.alpha = 0f
            statusRow.translationY = -Ui.dp(context, 4).toFloat()
            statusRow.animate().alpha(1f).translationY(0f).setDuration(Tokens.motionQuickMs)
                .setInterpolator(Ui.easeInterpolator()).start()
        } else {
            statusRow.alpha = 1f
            statusRow.translationY = 0f
        }
        updateDescription(label)
    }

    private fun renderEnabled(animate: Boolean) {
        val label = context.getString(R.string.st_hidden_mode_on)
        statusLabel.text = label
        statusLabel.setTextColor(palette.accent)
        pipsRow.visibility = GONE
        checkIcon.visibility = VISIBLE
        statusRow.visibility = VISIBLE
        statusRow.animate().cancel()
        statusRow.alpha = 1f
        statusRow.translationY = 0f
        checkIcon.animate().cancel()
        if (animate && motionEnabled()) {
            checkIcon.alpha = 0f
            checkIcon.scaleX = 0.7f
            checkIcon.scaleY = 0.7f
            checkIcon.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(Tokens.motionPressUpMs)
                .setInterpolator(Ui.easeInterpolator()).start()
        } else {
            checkIcon.alpha = 1f
            checkIcon.scaleX = 1f
            checkIcon.scaleY = 1f
        }
        updateDescription(label)
    }

    private fun hideStatus(animate: Boolean) {
        if (statusRow.visibility != VISIBLE) return
        statusRow.animate().cancel()
        if (animate && motionEnabled()) {
            statusRow.animate().alpha(0f).translationY(-Ui.dp(context, 4).toFloat())
                .setDuration(Tokens.motionMicroMs).setInterpolator(Ui.easeInterpolator())
                .withEndAction {
                    if (!advancedEnabled && taps.taps < 2) statusRow.visibility = GONE
                    statusRow.alpha = 1f
                    statusRow.translationY = 0f
                }.start()
        } else {
            statusRow.visibility = GONE
            statusRow.alpha = 1f
            statusRow.translationY = 0f
        }
    }

    private fun scheduleExpiry(delayMs: Long = taps.windowMs + 40L) {
        handler.removeCallbacks(expiryTask)
        handler.postDelayed(expiryTask, delayMs.coerceAtLeast(16L))
    }

    private fun updateDescription(status: String?) {
        contentDescription = if (status.isNullOrEmpty()) versionCopy else "$versionCopy，$status"
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(expiryTask)
        super.onDetachedFromWindow()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (taps.active && !advancedEnabled) scheduleExpiry(taps.windowMs)
    }
}

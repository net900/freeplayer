package cn.freeplayer.mini.core.ui.widget

import android.app.Dialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.WindowInsetsCompat
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.ui.FpIcons
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.TvFocus
import cn.freeplayer.mini.core.ui.Ui

/** A single translucent surface. No screen capture, background blur or outline stroke. */
internal fun modalSurface(context: Context): GradientDrawable {
    val colors = if (Tokens.palette(context).isLight) {
        intArrayOf(0xF5FBF7F0.toInt(), 0xF2F3F3F7.toInt(), 0xF1EBEEF6.toInt())
    } else {
        intArrayOf(0xEE212634.toInt(), 0xF0161C28.toInt(), 0xEC101622.toInt())
    }
    return GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply {
        cornerRadius = Ui.dp(context, if (Tokens.isTv(context)) 18 else 24).toFloat()
    }
}

/** Only the header owns the dismiss gesture. Lists and sliders keep their own touch events. */
class FpSheet(
    context: Context,
    sheetTitle: String? = null,
) : Dialog(context, R.style.Theme_FP_Dialog) {

    private val palette = Tokens.palette(context)
    private val tv = Tokens.isTv(context)
    private var side = false
    private val root = object : LinearLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val h = MeasureSpec.getSize(heightMeasureSpec)
            val limit = (resources.displayMetrics.heightPixels * (if (tv) .86f else .91f)).toInt()
            val available = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) limit else minOf(h, limit)
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST))
        }

        override fun onConfigurationChanged(newConfig: Configuration) {
            super.onConfigurationChanged(newConfig)
            configureWindow(newConfig)
        }
    }
    private val contentHost = FrameLayout(context)
    val content: FrameLayout get() = contentHost

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = modalSurface(context)
            clipToOutline = true
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(context, 20), Ui.dp(context, 10), Ui.dp(context, 10), Ui.dp(context, 8))
        }
        val title = Ui.display(context, sheetTitle.orEmpty(), if (tv) 23f else 21f, palette.text, maxLines = 1)
        androidx.core.view.ViewCompat.setAccessibilityHeading(title, true)
        header.addView(title, Ui.lp(0, dp(48), 1f))
        val close = FpIconButton(context, FpIcons.close, 40)
        close.contentDescription = context.getString(R.string.action_close)
        close.setOnClickListener { dismiss() }
        header.addView(close)
        if (!tv) enableDrag(header)
        if (!sheetTitle.isNullOrBlank()) {
            if (!tv) {
                val grip = View(context).apply {
                    background = Ui.rounded(context, palette.textFaint, 2f)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                enableDrag(grip)
                column.addView(grip, Ui.lp(dp(36), dp(4), gravity = Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(9) })
            }
            column.addView(header)
            column.addView(View(context).apply { setBackgroundColor(Ui.withAlpha(palette.line, 135)) },
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply { marginStart = dp(20); marginEnd = dp(20) })
        }
        column.addView(contentHost, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(column, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(root)
        setCanceledOnTouchOutside(true)
        window?.setBackgroundDrawableResource(android.R.color.transparent)
        window?.setDimAmount(if (tv) .46f else .32f)
        window?.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
    }

    private fun dp(value: Int) = Ui.dp(context, value)

    private fun configureWindow(config: Configuration) {
        val win = window ?: return
        val width = if (config.screenWidthDp > 0) dp(config.screenWidthDp) else context.resources.displayMetrics.widthPixels
        side = !tv && config.orientation == Configuration.ORIENTATION_LANDSCAPE && width >= dp(520)
        val gap = dp(if (tv) 48 else 12)
        val maxWidth = when {
            tv -> dp(680)
            side -> (width * .54f).toInt().coerceIn(dp(360), dp(460))
            else -> dp(540)
        }
        win.setLayout(minOf(maxWidth, (width - gap * 2).coerceAtLeast(1)), ViewGroup.LayoutParams.WRAP_CONTENT)
        win.attributes = win.attributes.apply {
            gravity = when {
                tv -> Gravity.CENTER
                side -> Gravity.END or Gravity.CENTER_VERTICAL
                else -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            }
            x = if (side) gap else 0
            y = if (!side && !tv) gap else 0
        }
        win.setWindowAnimations(when {
            !Ui.motionEnabled(context) -> 0
            tv -> R.style.FpDialogAnimation
            side -> R.style.FpSideSheetAnimation
            else -> R.style.FpSheetAnimation
        })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureWindow(context.resources.configuration)
        root.setOnApplyWindowInsetsListener { v, insets ->
            val compat = WindowInsetsCompat.toWindowInsetsCompat(insets)
            val bars = compat.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            val ime = compat.getInsets(WindowInsetsCompat.Type.ime()).bottom
            v.setPadding(bars.left, bars.top, bars.right, if (tv) 0 else maxOf(bars.bottom, ime))
            insets
        }
        window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }

    private fun enableDrag(header: View) {
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var start = 0f
        header.setOnTouchListener { v, event ->
            val direction = if (side && v.layoutDirection == View.LAYOUT_DIRECTION_RTL) -1f else 1f
            val coordinate = if (side) event.rawX * direction else event.rawY
            val distance = (coordinate - start).coerceAtLeast(0f)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    root.animate().cancel()
                    start = coordinate
                }
                MotionEvent.ACTION_MOVE -> if (distance > slop) {
                    if (side) root.translationX = distance * direction else root.translationY = distance
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (event.actionMasked == MotionEvent.ACTION_UP && distance >= dp(64)) {
                        cancel()
                    } else {
                        if (event.actionMasked == MotionEvent.ACTION_UP && kotlin.math.abs(coordinate - start) <= slop) v.performClick()
                        root.animate().translationX(0f).translationY(0f)
                            .setDuration(if (Ui.motionEnabled(context)) 160L else 0L).start()
                    }
                }
            }
            true
        }
    }

    override fun onStart() {
        super.onStart()
        root.animate().cancel()
        root.translationX = 0f
        root.translationY = 0f
        if (tv) root.post {
            if (isShowing && !content.hasFocus()) {
                if (TvFocus.findFirst(content)?.requestFocus() != true) TvFocus.prime(root)
            }
        }
    }

    fun setBody(view: View) {
        contentHost.removeAllViews()
        contentHost.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    fun setBodyScrollable(view: View) {
        val scroll = ScrollView(context).apply {
            isFocusable = false
            isVerticalScrollBarEnabled = false
        }
        scroll.addView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setBody(scroll)
    }
}

object FpDialog {
    fun confirm(
        context: Context,
        title: String,
        message: String,
        positive: String,
        negative: String = context.getString(R.string.action_cancel),
        danger: Boolean = false,
        onDismiss: (() -> Unit)? = null,
        onConfirm: () -> Unit,
    ) {
        val palette = Tokens.palette(context)
        val dialog = Dialog(context, R.style.Theme_FP_Dialog)
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 22), Ui.dp(context, 22), Ui.dp(context, 22), Ui.dp(context, 18))
            background = modalSurface(context)
            clipToOutline = true
        }
        card.addView(Ui.text(context, title, 19f, palette.text, bold = true))
        val body = Ui.text(context, message, 14f, palette.textDim)
        body.setLineSpacing(Ui.dp(context, 3).toFloat(), 1.15f)
        val scroll = ScrollView(context).apply {
            isFocusable = false
            addView(body, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        card.addView(scroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, weight = 1f).apply { topMargin = Ui.dp(context, 12) })
        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, Ui.dp(context, 20), 0, 0)
        }
        val cancel = FpButton(context, negative, ButtonStyle.GHOST)
        cancel.setOnClickListener { dialog.dismiss() }
        val ok = FpButton(context, positive, if (danger) ButtonStyle.DANGER else ButtonStyle.PRIMARY)
        ok.setOnClickListener {
            dialog.dismiss()
            onConfirm()
        }
        actions.addView(cancel, Ui.lp(0, weight = 1f))
        actions.addView(ok, Ui.lp(0, weight = 1f))
        card.addView(actions, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        dialog.setContentView(card)
        dialog.setOnDismissListener { onDismiss?.invoke() }
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setDimAmount(0.40f)
        dialog.window?.setWindowAnimations(if (Ui.motionEnabled(context)) R.style.FpDialogAnimation else 0)
        dialog.show()
        TvFocus.prime(dialog.window?.decorView ?: card)
        val width = if (Tokens.isTv(context)) Ui.dp(context, 520) else
            minOf(Ui.dp(context, 400), (context.resources.displayMetrics.widthPixels * .88f).toInt())
        dialog.window?.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.window?.setGravity(Gravity.CENTER)
    }
}
package cn.freeplayer.mini.core.ui.widget

import android.app.Activity
import android.content.Context
import android.view.Gravity
import android.widget.LinearLayout
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.ui.FpIcons
import cn.freeplayer.mini.core.ui.FpType
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui

/**
 * A single unpainted title row. Title yields space before source/actions get clipped.
 */
class PageTopBar @JvmOverloads constructor(
    context: Context,
    title: String = "",
    showBack: Boolean = true,
) : LinearLayout(context) {
    private val palette = Tokens.palette(context)
    private val kickerView = Ui.label(context, "", 12f, palette.accent)
    private val titleView = Ui.display(
        context,
        title,
        if (Tokens.isTv(context)) 24f else if (showBack) 21f else 26f,
        palette.text,
        maxLines = 1,
    )
    private val targetSize = Ui.dp(context, 48)
    private val sourceRow = LinearLayout(context)
    private val sourceLabel = Ui.text(context, "", if (Tokens.isTv(context)) 14f else 12f, palette.textDim, maxLines = 1)
    private val actions = LinearLayout(context)
    private var sourceClick: (() -> Unit)? = null

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        if (Tokens.isTv(context)) {
            // 5% overscan safe area: no interactive chrome within 48 dp of
            // the TV edges.
            setPadding(Ui.dp(context, 48), Ui.dp(context, 24), Ui.dp(context, 48), Ui.dp(context, 20))
        } else {
            setPadding(Ui.dp(context, 12), Ui.dp(context, 8), Ui.dp(context, 10), Ui.dp(context, 12))
        }
        if (showBack) {
            val back = FpIconButton(context, FpIcons.arrow_back, 40)
            back.contentDescription = context.getString(R.string.action_back)
            back.setOnClickListener { (context as? Activity)?.finish() }
            addView(back, Ui.lp(targetSize, targetSize).apply { rightMargin = Ui.dp(context, 6) })
        }
        val titleColumn = LinearLayout(context).apply { orientation = VERTICAL }

        androidx.core.view.ViewCompat.setAccessibilityHeading(titleView, true)
        kickerView.visibility = GONE
        titleColumn.addView(titleView, Ui.lp().apply { topMargin = Ui.dp(context, 1) })
        titleColumn.addView(kickerView)
        addView(titleColumn, Ui.lp(0, weight = 1f))

        sourceRow.orientation = HORIZONTAL
        sourceRow.gravity = Gravity.CENTER_VERTICAL
        sourceRow.setPadding(Ui.dp(context, 4), 0, 0, 0)
        sourceRow.isClickable = true
        sourceRow.isFocusable = true
        sourceLabel.maxWidth = Ui.dp(context, if (Tokens.isTv(context)) 180 else 82)
        sourceRow.minimumHeight = targetSize
        FocusHelper.attach(sourceRow, 1.03f)
        sourceRow.addView(sourceLabel)
        val chevron = FpIconView(context)
        chevron.setIcon(FpIcons.expand_more, 17, palette.accent)
        sourceRow.addView(chevron, Ui.lp(Ui.dp(context, 17), Ui.dp(context, 17)))
        sourceRow.setOnClickListener { sourceClick?.invoke() }
        sourceRow.visibility = GONE
        addView(sourceRow, Ui.lp().apply {
            leftMargin = Ui.dp(context, 4)
            rightMargin = Ui.dp(context, 6)
        })
        actions.orientation = HORIZONTAL
        actions.gravity = Gravity.CENTER_VERTICAL
        addView(actions)
        if (!Tokens.isTv(context)) setOnApplyWindowInsetsListener { v, insets ->
            val safe = androidx.core.view.WindowInsetsCompat.toWindowInsetsCompat(insets)
                .getInsets(
                    androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                        androidx.core.view.WindowInsetsCompat.Type.displayCutout(),
                )
            v.setPadding(
                Ui.dp(context, 12) + safe.left,
                Ui.dp(context, 8) + safe.top,
                Ui.dp(context, 10) + safe.right,
                v.paddingBottom,
            )
            insets
        }
        requestApplyInsets()
    }

    fun setTitle(text: String) {
        titleView.text = text
    }

    /** Optional supporting line below the title. */
    fun setKicker(text: String) {
        kickerView.text = text
        kickerView.visibility = if (text.isBlank()) GONE else VISIBLE
    }

    fun setSource(name: String, onClick: () -> Unit) {
        sourceLabel.text = name.ifBlank { context.getString(R.string.nav_sources) }
        sourceRow.contentDescription = sourceLabel.text
        sourceLabel.setTextColor(palette.accent)
        sourceLabel.typeface = FpType.body(context, medium = true)
        sourceClick = onClick
        sourceRow.visibility = if (name.isBlank() && Tokens.isTv(context)) GONE else VISIBLE
    }

    fun addAction(icon: String, description: String, onClick: () -> Unit): FpIconButton {
        val button = FpIconButton(context, icon, 40)
        button.contentDescription = description
        button.setOnClickListener { onClick() }
        actions.addView(button, Ui.lp(targetSize, targetSize).apply {
            leftMargin = Ui.dp(context, 2)
        })
        return button
    }

    fun setBottomPadding(extraDp: Int) {
        setPadding(paddingLeft, paddingTop, paddingRight, Ui.dp(context, 12 + extraDp))
    }
}
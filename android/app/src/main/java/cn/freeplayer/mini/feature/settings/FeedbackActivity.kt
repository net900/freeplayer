package cn.freeplayer.mini.feature.settings

import android.os.Build
import android.os.Bundle
import android.text.InputFilter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import cn.freeplayer.mini.BuildConfig
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.net.FEEDBACK_PLATFORM
import cn.freeplayer.mini.core.net.MAX_FEEDBACK_CHARS
import cn.freeplayer.mini.core.net.feedbackCharCount
import cn.freeplayer.mini.core.ui.BaseActivity
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.FpButton
import cn.freeplayer.mini.core.ui.widget.PageTopBar
import kotlinx.coroutines.launch

class FeedbackActivity : BaseActivity() {
    private val model by lazy { ViewModelProvider(this)[FeedbackViewModel::class.java] }
    private val device by lazy { Build.MODEL.orEmpty().trim().ifBlank { "unknown" } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        extendBrowseBackground()
        window.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN,
        )
        val palette = Tokens.palette(this)
        val root = FrameLayout(this).apply { background = Ui.atmosphere(context) }
        val column = Ui.column(this)
        column.addView(PageTopBar(this, getString(R.string.feedback_title)).apply {
            setOnApplyWindowInsetsListener(null)
        })
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val body = Ui.column(this)
        val minEdge = if (isTv) 48 else 20
        val edge = dp(maxOf(minEdge, (resources.configuration.screenWidthDp - 600) / 2))
        body.setPaddingRelative(edge, dp(8), edge, dp(if (isTv) 36 else 24))
        scroll.addView(body, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        column.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        root.addView(column, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime(),
            )
            column.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }

        val title = Ui.display(this, getString(R.string.feedback_message_label), if (isTv) 21f else 18f)
        title.labelFor = R.id.feedback_message
        body.addView(title, Ui.lp(MATCH_PARENT))
        val editor = SettingsWidgets.input(this, getString(R.string.feedback_message_hint), multiline = true).apply {
            id = R.id.feedback_message
            isSaveEnabled = false
            minLines = 4
            maxLines = 7
            filters = arrayOf(feedbackLengthFilter)
            setPaddingRelative(0, dp(12), 0, dp(12))
            if (Build.VERSION.SDK_INT >= 26) {
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            }
        }
        body.addView(editor, Ui.lp(MATCH_PARENT))
        val count = Ui.text(this, "", if (isTv) 15f else 13f, palette.textFaint).apply {
            id = R.id.feedback_count
            gravity = Gravity.END
        }
        body.addView(count, Ui.lp(MATCH_PARENT).apply { topMargin = dp(8) })
        val infoSize = if (isTv) 17f else 14f
        body.addView(
            Ui.text(this, getString(R.string.feedback_disclosure), infoSize, palette.textDim),
            Ui.lp(MATCH_PARENT).apply { topMargin = dp(18) },
        )
        body.addView(
            Ui.text(
                this,
                getString(R.string.feedback_metadata, FEEDBACK_PLATFORM, device, BuildConfig.VERSION_NAME),
                infoSize,
                palette.textDim,
            ),
            Ui.lp(MATCH_PARENT).apply { topMargin = dp(8) },
        )
        body.addView(
            Ui.text(this, getString(R.string.feedback_safety), infoSize, palette.textDim),
            Ui.lp(MATCH_PARENT).apply { topMargin = dp(8) },
        )
        val status = Ui.text(this, "", infoSize).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = View.GONE
        }
        body.addView(status, Ui.lp(MATCH_PARENT).apply { topMargin = dp(12) })
        val send = FpButton(this, getString(R.string.feedback_send)).apply {
            id = R.id.feedback_send
            isEnabled = false
            setOnClickListener {
                model.send(device, BuildConfig.VERSION_NAME)
                WindowInsetsControllerCompat(window, editor).hide(WindowInsetsCompat.Type.ime())
            }
        }
        body.addView(send, Ui.lp(gravity = Gravity.END, margins = dp(4)))
        setContentView(root)
        ViewCompat.requestApplyInsets(root)

        editor.setText(model.state.value.draft)
        editor.doAfterTextChanged { model.edit(it.toString()) }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                model.state.collect { state ->
                    if (editor.text.toString() != state.draft) editor.setText(state.draft)
                    count.text = getString(R.string.feedback_character_count, feedbackCharCount(state.draft), MAX_FEEDBACK_CHARS)
                    val sending = state.status == FeedbackStatus.SENDING
                    send.contentDescription = getString(if (sending) R.string.feedback_sending else R.string.feedback_send)
                    send.setLoading(sending)
                    if (send.isEnabled != state.canSend) send.isEnabled = state.canSend
                    val result = when (state.status) {
                        FeedbackStatus.EDITING -> null
                        FeedbackStatus.SENDING -> R.string.feedback_sending
                        FeedbackStatus.SENT -> R.string.feedback_sent
                        FeedbackStatus.ERROR -> R.string.feedback_error
                    }
                    status.visibility = if (result == null) View.GONE else View.VISIBLE
                    status.text = result?.let { getString(it) }.orEmpty()
                    status.setTextColor(when (state.status) {
                        FeedbackStatus.SENT -> palette.green
                        FeedbackStatus.ERROR -> palette.text
                        else -> palette.textDim
                    })
                }
            }
        }
    }
}

/** Share the same Unicode code point limit as the FreePlayer2 payload. */
internal val feedbackLengthFilter = InputFilter { source, start, end, dest, dstart, dend ->
    val retained = Character.codePointCount(dest, 0, dstart) + Character.codePointCount(dest, dend, dest.length)
    val remaining = MAX_FEEDBACK_CHARS - retained
    when {
        start == end -> null
        remaining <= 0 -> ""
        Character.codePointCount(source, start, end) <= remaining -> null
        else -> source.subSequence(start, Character.offsetByCodePoints(source, start, remaining))
    }
}

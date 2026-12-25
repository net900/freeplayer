package cn.freeplayer.mini.feature.together

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.player.TogetherSession
import cn.freeplayer.mini.core.ui.BaseActivity
import cn.freeplayer.mini.core.ui.widget.FocusHelper
import cn.freeplayer.mini.core.ui.Router
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.ButtonStyle
import cn.freeplayer.mini.core.ui.widget.FpButton
import cn.freeplayer.mini.core.ui.widget.PageTopBar
import cn.freeplayer.mini.feature.player.PlayerActivity
import cn.freeplayer.mini.feature.settings.styleBrowseInput
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Joins a room without opening an unrelated player. The player takes over the same session. */
class TogetherJoinActivity : BaseActivity() {
    private val session get() = container.together
    private lateinit var input: EditText
    private lateinit var join: FpButton
    private lateinit var status: TextView
    private var attempt: Attempt? = null
    private var timeout: Job? = null
    private var accepted: TogetherSession.RemoteState? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val palette = Tokens.palette(this)
        val inset = Ui.dp(this, if (isTv) 48 else 20)
        val root = Ui.column(this).apply { background = Ui.atmosphere(this@TogetherJoinActivity) }
        root.addView(PageTopBar(this, getString(R.string.together_title)), Ui.lp(MATCH_PARENT))
        val form = Ui.column(this).apply { setPadding(inset, Ui.dp(context, 12), inset, inset) }
        form.addView(Ui.text(this, getString(R.string.together_join_from_discover), if (isTv) 18f else 15f, palette.textDim))
        input = EditText(Ui.editorContext(this)).apply {
            hint = getString(R.string.together_code_hint)
            contentDescription = hint
            inputType = InputType.TYPE_CLASS_NUMBER
            imeOptions = EditorInfo.IME_ACTION_GO
            filters = arrayOf(InputFilter.LengthFilter(8))
            setSingleLine()
            setTextColor(palette.text)
            setHintTextColor(palette.textFaint)
            setPadding(Ui.dp(context, 12), 0, Ui.dp(context, 12), 0)
            styleBrowseInput()
            minimumHeight = Ui.dp(context, 54)
            setText(savedInstanceState?.getString(STATE_CODE).orEmpty())
            setOnEditorActionListener { _, action, _ ->
                if (action != EditorInfo.IME_ACTION_GO) return@setOnEditorActionListener false
                submit()
                true
            }
        }
        form.addView(input, Ui.lp(MATCH_PARENT).apply { topMargin = Ui.dp(this@TogetherJoinActivity, 16) })
        join = FpButton(this, getString(R.string.together_join), ButtonStyle.PRIMARY).apply {
            minimumHeight = Ui.dp(context, 48)
            setOnClickListener { submit() }
        }
        form.addView(join, Ui.lp(MATCH_PARENT).apply { topMargin = Ui.dp(this@TogetherJoinActivity, 10) })
        status = Ui.text(this, "", if (isTv) 17f else 14f, palette.textDim).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        form.addView(status, Ui.lp(MATCH_PARENT))
        form.addView(Ui.text(this, getString(R.string.together_relay_note), 13f, palette.textFaint), Ui.lp(MATCH_PARENT).apply {
            topMargin = Ui.dp(this@TogetherJoinActivity, 18)
        })
        input.doAfterTextChanged { if (attempt == null) status.text = "" }
        root.addView(ScrollView(this).apply { addView(form) }, Ui.lp(MATCH_PARENT, 0).apply { weight = 1f })
        setContentView(root)
        root.setOnApplyWindowInsetsListener { v, insets ->
            val compat = androidx.core.view.WindowInsetsCompat.toWindowInsetsCompat(insets)
            val nav = compat.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars())
            val ime = compat.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom
            v.setPadding(nav.left, 0, nav.right, maxOf(nav.bottom, ime))
            insets
        }
        root.requestApplyInsets()
    }

    private fun submit() {
        if (attempt != null) return
        val code = roomCode(input.text.toString()) ?: run {
            status.setText(R.string.together_code_hint)
            input.requestFocus()
            return
        }
        if (session.isActive) {
            status.setText(R.string.together_join_leave_first)
            return
        }
        val next = Attempt(code)
        attempt = next
        input.isEnabled = false
        join.isEnabled = false
        status.setText(R.string.together_join_waiting)
        (getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
            ?.hideSoftInputFromWindow(input.windowToken, 0)
        if (!session.join(code, next)) {
            fail(next, R.string.together_join_failed)
            return
        }
        timeout = lifecycleScope.launch {
            delay(18_000)
            fail(next, R.string.together_join_not_found)
        }
    }

    private fun fail(owner: Attempt, message: Int) {
        if (attempt !== owner) return
        attempt = null
        accepted = null
        timeout?.cancel()
        session.cancelJoin(owner)
        input.isEnabled = true
        join.isEnabled = true
        status.setText(message)
        if (isTv) join.requestFocus()
    }

    private inner class Attempt(val code: String) : TogetherSession.Listener {
        override fun onHosted(code: String) = Unit
        override fun onGuestCount(count: Int) = Unit
        override fun onJoined(viaRelay: Boolean) {
            if (attempt === this) status.setText(R.string.together_join_waiting_for_host)
        }
        override fun onWanConnecting() {
            if (attempt === this) status.setText(R.string.together_join_relay_waiting)
        }
        override fun onError(message: String) {
            if (attempt === this && !session.isActive) fail(this, R.string.together_join_not_found)
        }
        override fun onEnded() = fail(this, R.string.together_join_not_found)

        override fun onRemoteState(state: TogetherSession.RemoteState) {
            if (attempt !== this || session.roomCode != code || !session.isActive || session.isHost) return
            if (!validRoomContentId(state.itemId) || (state.episodeId.isNotEmpty() && !validRoomContentId(state.episodeId))) return
            val sources = container.sources
            val localSourceId = state.sourceId.ifBlank { sources.activeRecord.value?.id.orEmpty() }
            if (sources.sources.value.none { it.id == localSourceId }) {
                // Source initialization may still be loading when Discover is opened cold.
                if (sources.initialized.value) fail(this, R.string.together_join_missing_source)
                return
            }
            accepted = state.copy(sourceId = localSourceId)
            launchPlayerWhenVisible()
        }
    }

    private fun launchPlayerWhenVisible() {
        val owner = attempt ?: return
        val state = accepted ?: return
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || isFinishing || !session.isActive) return
        attempt = null // The player will take ownership of the same session.
        accepted = null
        timeout?.cancel()
        startActivity(Intent(this, PlayerActivity::class.java).apply {
            putExtra(Router.EXTRA_SOURCE_ID, state.sourceId)
            putExtra(Router.EXTRA_ITEM_ID, state.itemId)
            putExtra(Router.EXTRA_EPISODE_ID, state.episodeId)
            putExtra(Router.EXTRA_EPISODE_INDEX, state.episodeIndex.coerceAtLeast(0))
            putExtra(Router.EXTRA_POSITION_MS, state.positionMs.coerceAtLeast(0L))
            putExtra(Router.EXTRA_TITLE, state.title.take(180))
            putExtra(EXTRA_ROOM_CODE, owner.code)
            putExtra(EXTRA_ROOM_PAUSED, !state.playing)
            putExtra(EXTRA_ROOM_SPEED, state.speed.takeIf { it in 0.25f..4f } ?: 1f)
        })
        finish()
    }

    override fun onPostResume() {
        super.onPostResume()
        launchPlayerWhenVisible()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_CODE, input.text.toString())
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        attempt?.let(session::cancelJoin)
        attempt = null
        timeout?.cancel()
        super.onDestroy()
    }

    companion object {
        private const val STATE_CODE = "room_code_draft"
        const val EXTRA_ROOM_CODE = "together_room_code"
        const val EXTRA_ROOM_PAUSED = "together_room_paused"
        const val EXTRA_ROOM_SPEED = "together_room_speed"

        fun open(context: Context) {
            context.startActivity(Intent(context, TogetherJoinActivity::class.java))
        }
    }
}

internal fun roomCode(value: String): String? = value.trim().takeIf { code ->
    code.length == 8 && code.all { it in '0'..'9' }
}

internal fun validRoomContentId(value: String): Boolean = value.isNotBlank() && value.length <= 256 &&
    value.none { it.isISOControl() }

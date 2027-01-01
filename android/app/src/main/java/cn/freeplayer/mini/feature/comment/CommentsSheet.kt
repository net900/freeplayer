package cn.freeplayer.mini.feature.comment

import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import cn.freeplayer.mini.MiniApp
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.Comment
import cn.freeplayer.mini.core.model.Emoticon
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.source.SourceAdapter
import cn.freeplayer.mini.core.ui.FpIcons
import cn.freeplayer.mini.core.ui.HongguoEmoji
import cn.freeplayer.mini.core.ui.Router
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.feature.settings.styleBrowseInput
import cn.freeplayer.mini.core.ui.widget.FocusHelper
import cn.freeplayer.mini.core.ui.widget.FpButton
import cn.freeplayer.mini.core.ui.widget.FpDialog
import cn.freeplayer.mini.core.ui.widget.FpIconButton
import cn.freeplayer.mini.core.ui.widget.FpIconView
import cn.freeplayer.mini.core.ui.widget.FpSheet
import cn.freeplayer.mini.core.ui.widget.FpStateView
import cn.freeplayer.mini.core.ui.widget.FpToast
import cn.freeplayer.mini.core.ui.widget.ButtonStyle
import coil.load
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.combine

/** A blank or repeated cursor cannot make progress and must terminate paging. */
internal fun commentHasMore(hasMore: Boolean, next: String, requestCursor: String): Boolean =
    hasMore && next.isNotBlank() && next != requestCursor

/**
 * Comments sheet shared by feed, detail and player. Loads paginated comments,
 * supports send/reply/like/delete, and asks for login only when the source
 * actually requires it.
 */
class CommentsSheet : DialogFragment() {

    private val container get() = MiniApp.container(requireActivity().application)
    private var pendingDraft: String = ""
    private var pendingReply: Comment? = null
    private var loginPending: Boolean = false
    private var restoreComposeOnStart: Boolean = false
    private val loginLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        loginPending = false
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            restoreComposeOnStart = true
            applyPendingCompose()
            loadMore(reset = true)
        } else {
            pendingDraft = ""
            pendingReply = null
            restoreComposeOnStart = false
        }
    }

    private fun launchLogin() {
        if (!isAdded) return
        pendingDraft = input.text?.toString().orEmpty()
        pendingReply = replyToComment
        loginPending = true
        loginLauncher.launch(Router.loginIntent(requireContext()))
    }

    /** Restore the composer after the login screen returns without dismissing the sheet. */
    private fun applyPendingCompose() {
        if (!isAdded) return
        if (pendingDraft.isNotBlank()) input.setText(pendingDraft)
        val reply = pendingReply
        replyToComment = reply
        input.hint = if (reply != null) {
            getString(R.string.comment_reply_to, reply.userName.ifBlank { getString(R.string.discussion_anonymous) })
        } else {
            getString(R.string.comment_hint)
        }
    }
    private var source: SourceAdapter? = null
    private val adapter = CommentsAdapter(
        ::likeComment, ::replyTo, ::deleteComment, ::loadReplies, ::loadMoreReplies, ::reportComment,
    )
    private var allComments: List<Comment> = emptyList()
    private val repliesByParent = mutableMapOf<String, List<Comment>>()
    private val replyCursors = mutableMapOf<String, String>()
    private val loadingReplies = mutableSetOf<String>()
    private lateinit var stateView: FpStateView
    private lateinit var input: EditText
    private lateinit var send: FpButton
    private var cursor = ""
    private var loading = false
    private var loadToken = 0
    private var hasMore = true
    private var emoticonsLoading = false
    private val likePending = HashSet<String>()
    private var replyToComment: Comment? = null
    private var emoticonButton: FpIconButton? = null
    private var emoticons: List<Emoticon> = emptyList()
    private var emoticonsLoaded = false
    private var itemId = ""
    private var episodeId = ""
    private var kind = "comment"
    private var requestVersion = 0
    private var accountObserver: kotlinx.coroutines.Job? = null
    private var reviewScore = ""
    private var reviewScoreCount = 0L
    private lateinit var ratingView: TextView
    private var episodeTab: TextView? = null
    private var reviewTab: TextView? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): android.app.Dialog {
        val ctx = requireContext()
        val args = requireArguments()
        itemId = args.getString(ARG_ITEM_ID, "").orEmpty()
        episodeId = args.getString(ARG_EPISODE_ID, "").orEmpty()
        kind = if (args.getString(ARG_KIND) == "review") "review" else "comment"
        val palette = Tokens.palette(ctx)
        val sheet = FpSheet(ctx, getString(when {
            kind == "review" -> R.string.work_review_title
            episodeId.isNotBlank() -> R.string.episode_comment_title
            else -> R.string.comment_title
        }))
        val content = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        ratingView = Ui.text(ctx, "", 13f, palette.accent, bold = true).apply {
            setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 8), Ui.dp(ctx, 16), Ui.dp(ctx, 2))
            visibility = View.GONE
        }
        content.addView(ratingView)
        if (episodeId.isNotBlank()) {
            val tabs = Ui.row(ctx).apply {
                setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 6), Ui.dp(ctx, 12), Ui.dp(ctx, 2))
            }
            fun tab(label: Int, action: () -> Unit): TextView = Ui.text(ctx, getString(label), 13f, palette.textDim, bold = true).apply {
                setPadding(Ui.dp(ctx, 14), 0, Ui.dp(ctx, 14), 0)
                minimumHeight = Ui.dp(ctx, 48)
                minimumWidth = Ui.dp(ctx, 48)
                gravity = Gravity.CENTER
                isFocusable = true
                isClickable = true
                setOnClickListener { action() }
                FocusHelper.attach(this, 1.04f)
            }
            val ep = tab(R.string.comment_tab_episode) { switchKind("comment") }
            val rv = tab(R.string.comment_tab_review) { switchKind("review") }
            episodeTab = ep
            reviewTab = rv
            tabs.addView(ep, Ui.lp().apply { marginEnd = Ui.dp(ctx, 6) })
            tabs.addView(rv, Ui.lp())
            content.addView(tabs)
        }
        val screenHeight = resources.displayMetrics.heightPixels
        val sheetLimit = (screenHeight * 0.86f).toInt()
        // Leave room for header/tabs/composer even in landscape or at 135% font;
        // the old fixed 58% height could push the send row below the sheet cap.
        val height = minOf(
            Ui.dp(ctx, 460),
            (screenHeight * 0.58f).toInt(),
            (sheetLimit - Ui.dp(ctx, 220)).coerceAtLeast(Ui.dp(ctx, 96)),
        )
        val listFrame = FrameLayout(ctx)
        val recycler = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            adapter = this@CommentsSheet.adapter
            setPadding(Ui.dp(ctx, 16), 0, Ui.dp(ctx, 16), Ui.dp(ctx, 8))
            clipToPadding = false
        }
        recycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                val lm = rv.layoutManager as? LinearLayoutManager ?: return
                if (lm.findLastVisibleItemPosition() >= adapter.itemCount - 4) loadMore()
            }
        })
        listFrame.addView(recycler, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        stateView = FpStateView(ctx, compact = true)
        listFrame.addView(stateView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        content.addView(listFrame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height, 1f))
        val inputRow = LinearLayout(ctx).apply {
            visibility = View.GONE
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 8), Ui.dp(ctx, 12), Ui.dp(ctx, 16))
        }
        input = EditText(Ui.editorContext(ctx)).apply {
            hint = getString(R.string.comment_hint)
            setHintTextColor(palette.textFaint)
            setTextColor(palette.text)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
            minimumHeight = Ui.dp(ctx, 48)
            styleBrowseInput()
            setPadding(0, Ui.dp(ctx, 10), Ui.dp(ctx, 4), Ui.dp(ctx, 10))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 3
            isFocusable = true
        }
        inputRow.addView(input, Ui.lp(0, weight = 1f))
        val emoji = FpIconButton(ctx, FpIcons.tag_faces, 40)
        emoji.setTint(palette.textDim)
        emoji.contentDescription = getString(R.string.comment_emoticons)
        emoji.setOnClickListener { showEmoticons() }
        emoji.visibility = View.GONE
        emoticonButton = emoji
        inputRow.addView(emoji, Ui.lp(Ui.dp(ctx, 48), Ui.dp(ctx, 48)))
        send = FpButton(ctx, getString(R.string.action_send), ButtonStyle.PRIMARY)
        send.setOnClickListener { submit() }
        inputRow.addView(send, Ui.lp())
        content.addView(inputRow)
        sheet.setBody(content)
        return sheet
    }

    override fun onStart() {
        super.onStart()
        val active = container.sources.active.value
        val restoringLogin = restoreComposeOnStart || loginPending
        source = null
        requestVersion++
        loading = false
        if (!restoringLogin) {
            replyToComment = null
            input.hint = getString(R.string.comment_hint)
        }
        send.setLoading(false)
        (input.parent as View).visibility = View.GONE
        if (active == null || active.record.id != requireArguments().getString(ARG_SOURCE_ID)) {
            stateView.showError(getString(R.string.discussion_changed), getString(R.string.discussion_reopen), getString(R.string.action_close)) { dismiss() }
            return
        }
        source = active
        if (restoringLogin) {
            applyPendingCompose()
            restoreComposeOnStart = false
        }
        emoticonButton?.visibility =
            if (active.supports(Cap.EMOTICONS)) View.VISIBLE else View.GONE
        adapter.canReply = active.supports(Cap.COMMENTS_REPLY)
        adapter.canLike = active.supports(Cap.COMMENTS_LIKE)
        adapter.canDelete = active.supports(Cap.COMMENTS_DELETE)
        adapter.canReport = active.supports(Cap.REPORT)
        adapter.notifyDataSetChanged()
        if (!active.supports(Cap.COMMENTS)) {
            stateView.showEmpty(getString(R.string.discussion_unsupported))
            return
        }
        (input.parent as View).visibility = View.VISIBLE
        updateTabs()
        loadMore(reset = true)
        accountObserver?.cancel()
        accountObserver = lifecycleScope.launch {
            val registry = container.sources
            val originalSource = registry.active.value
            combine(registry.active, registry.loginEpoch, registry.account) { selected, _, _ -> selected }
                .collect { selected ->
                    // Login changes must not dismiss an open composer: keep the
                    // user's draft/reply, and only close when the source itself changed.
                    if (selected !== originalSource) dismissAllowingStateLoss()
                }
        }
    }

    override fun onStop() {
        accountObserver?.cancel()
        accountObserver = null
        requestVersion++
        loadToken++
        loading = false
        likePending.clear()
        super.onStop()
    }

    private fun liveSource(): SourceAdapter? = source?.takeIf { it === container.sources.active.value }

    private suspend fun <T> request(adapterSource: SourceAdapter, block: suspend () -> T): Result<T> {
        val account = adapterSource.account
        val epoch = container.sources.loginEpoch.value
        val version = requestVersion
        val result = try { Result.success(block()) } catch (e: CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
        val after = adapterSource.account
        if (version != requestVersion || adapterSource !== liveSource() || epoch != container.sources.loginEpoch.value ||
            after.loggedIn != account.loggedIn || after.userId != account.userId) throw CancellationException()
        return result
    }

    private fun loadMore(reset: Boolean = false) {
        val adapterSource = liveSource() ?: return
        if (!reset && (loading || !hasMore)) return
        val token = ++loadToken
        if (reset) requestVersion++
        val requestKind = kind
        val requestCursor = if (reset) "" else cursor
        loading = true
        if (reset) {
            allComments = emptyList()
            repliesByParent.clear()
            replyCursors.clear()
            loadingReplies.clear()
            adapter.submitList(emptyList())
            cursor = ""
            hasMore = true
            reviewScore = ""
            reviewScoreCount = 0L
            renderRating()
            stateView.showLoading()
        }
        lifecycleScope.launch {
            try {
                if (adapterSource.supports(Cap.EMOJIS) && HongguoEmoji.map.isEmpty()) {
                    val map = try {
                        adapterSource.emojis()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyMap()
                    }
                    if (map.isNotEmpty()) HongguoEmoji.setMap(map)
                }
                if (token != loadToken) return@launch
                val result = request(adapterSource) {
                    adapterSource.comments(itemId, episodeId, requestKind, requestCursor, 20)
                }
                if (token != loadToken) return@launch
                result.onSuccess { page ->
                    if (token != loadToken) return@onSuccess
                    cursor = page.next
                    hasMore = commentHasMore(page.hasMore, page.next, requestCursor)
                    parentFragmentManager.setFragmentResult(
                        RESULT_TOTAL,
                        Bundle().apply {
                            putString(RESULT_ITEM_ID, itemId)
                            putString(RESULT_KIND, requestKind)
                            putLong(RESULT_COUNT, maxOf(page.total.toLong(), page.items.size.toLong()))
                        },
                    )
                    if (requestKind == "review" && page.score.isNotBlank()) {
                        reviewScore = page.score
                        reviewScoreCount = page.scoreCount
                        renderRating()
                    }
                    val incoming = page.items.filter { it.id.isNotBlank() }.distinctBy { it.id }
                    val merged = if (reset) {
                        incoming
                    } else {
                        (allComments + incoming).distinctBy { it.id }
                    }
                    allComments = merged
                    publishRows()
                    if (merged.isEmpty()) {
                        stateView.showEmpty(getString(if (requestKind == "review") R.string.work_review_empty else R.string.comment_empty))
                    } else {
                        stateView.visibility = View.GONE
                    }
                }.onFailure { e ->
                    if (token != loadToken) return@onFailure
                    if (adapter.itemCount == 0) {
                        stateView.showError(messageText = e.message ?: getString(R.string.state_error), actionText = getString(R.string.action_retry)) { loadMore(reset = true) }
                    } else {
                        FpToast.show(requireContext(), e.message ?: getString(R.string.state_error))
                    }
                }
            } catch (e: CancellationException) {
                if (token == loadToken) loading = false
                return@launch
            } finally {
                if (token == loadToken) loading = false
            }
        }
    }

    private fun switchKind(next: String) {
        if (kind == next) return
        kind = next
        replyToComment = null
        input.hint = getString(R.string.comment_hint)
        updateTabs()
        loadMore(reset = true)
    }

    private fun updateTabs() {
        val ctx = requireContext()
        val palette = Tokens.palette(ctx)
        fun pill(fill: Int, stroke: Int? = null) = Ui.rounded(ctx, fill, 99f).apply {
            if (stroke != null) setStroke(Ui.dp(ctx, 2), stroke)
        }
        fun style(view: TextView?, selected: Boolean) {
            val tv = view ?: return
            tv.isSelected = selected
            tv.setTextColor(if (selected) palette.accent else palette.textDim)
            tv.setTypeface(null, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            tv.background = if (selected) {
                android.graphics.drawable.StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_pressed),
                        pill(Ui.withAlpha(palette.accent, 0x3A)))
                    addState(intArrayOf(android.R.attr.state_focused),
                        pill(Ui.withAlpha(palette.accent, 0x28), palette.accent))
                    addState(intArrayOf(), pill(Ui.withAlpha(palette.accent, 0x20)))
                }
            } else {
                Ui.controlSurface(ctx, android.graphics.Color.TRANSPARENT, 99f, palette)
            }
            ViewCompat.setStateDescription(
                tv,
                ctx.getString(if (selected) R.string.state_selected else R.string.state_not_selected),
            )
        }
        style(episodeTab, kind != "review")
        style(reviewTab, kind == "review")
    }

    private fun renderRating() {
        if (kind != "review" || reviewScore.isBlank()) {
            ratingView.visibility = View.GONE
            return
        }
        val parts = mutableListOf(getString(R.string.work_review_score, reviewScore))
        if (reviewScoreCount > 0) parts += getString(R.string.work_review_score_count, reviewScoreCount)
        ratingView.text = parts.joinToString(" · ")
        ratingView.visibility = View.VISIBLE
    }

    private fun showEmoticons() {
        val adapterSource = liveSource() ?: return
        if (!adapterSource.supports(Cap.EMOTICONS) || emoticonsLoading) return
        if (emoticonsLoaded) {
            if (emoticons.isEmpty()) FpToast.show(requireContext(), getString(R.string.comment_emoticons_empty))
            else renderEmoticons()
            return
        }
        emoticonsLoading = true
        lifecycleScope.launch {
            try {
                val result = request(adapterSource) { adapterSource.emoticons() }
                result.onSuccess { list ->
                    emoticons = list
                    emoticonsLoaded = true
                    if (list.isEmpty()) FpToast.show(requireContext(), getString(R.string.comment_emoticons_empty))
                    else renderEmoticons()
                }.onFailure { e ->
                    if (e is SourceException && (e.code == 401 || e.code == 403 || e.message.contains("登录"))) {
                        launchLogin()
                    } else {
                        FpToast.show(requireContext(), e.message ?: getString(R.string.state_error))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                emoticonsLoading = false
            }
        }
    }

    private fun renderEmoticons() {
        if (!isAdded) return
        val ctx = requireContext()
        val sheet = FpSheet(ctx, getString(R.string.comment_emoticons))
        val grid = RecyclerView(ctx).apply {
            layoutManager = GridLayoutManager(ctx, if (Tokens.isTv(ctx)) 8 else 5)
            setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 4), Ui.dp(ctx, 12), Ui.dp(ctx, 12))
            clipToPadding = false
        }
        grid.adapter = EmoticonAdapter(emoticons) { emoticon ->
            val token = "[${emoticon.name.ifBlank { emoticon.id }}]"
            val start = input.selectionStart.coerceAtLeast(0)
            input.text.insert(start, token)
            sheet.dismiss()
        }
        val wrapper = FrameLayout(ctx)
        wrapper.addView(
            grid,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dp(ctx, if (Tokens.isTv(ctx)) 380 else 286),
            ),
        )
        sheet.setBody(wrapper)
        sheet.show()
    }

    private fun submit() {
        val adapterSource = liveSource() ?: return
        val text = input.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return
        if (!adapterSource.account.loggedIn && adapterSource.manifest?.auth?.required == true) {
            pendingDraft = text
            launchLogin()
            return
        }
        val reply = replyToComment
        send.setLoading(true)
        lifecycleScope.launch {
            val result = request(adapterSource) {
                if (reply == null) {
                    adapterSource.addComment(itemId, episodeId, kind, text, 0)
                } else {
                    adapterSource.replyComment(itemId, reply.id, episodeId, kind, text)
                }
            }
            send.setLoading(false)
            if (result.isSuccess) {
                input.setText("")
                replyToComment = null
                input.hint = getString(R.string.comment_hint)
                loadMore(reset = true)
            } else {
                val e = result.exceptionOrNull()
                if (e is SourceException && (e.code == 401 || e.code == 403 || e.message.contains("登录"))) {
                    if (!adapterSource.account.loggedIn) pendingDraft = text
                    launchLogin()
                } else {
                    FpToast.show(requireContext(), e?.message ?: getString(R.string.comment_send_failed))
                }
            }
        }
    }

    private fun likeComment(comment: Comment) {
        val adapterSource = liveSource() ?: return
        if (!adapterSource.supports(Cap.COMMENTS_LIKE) || !likePending.add(comment.id)) return
        val target = !comment.liked
        val nextCount = (comment.likeCount + if (target) 1 else -1).coerceAtLeast(0)
        updateComment(comment.id) { it.copy(liked = target, likeCount = nextCount) }
        lifecycleScope.launch {
            try {
                val result = request(adapterSource) { adapterSource.likeComment(comment.id, target, kind, itemId, episodeId) }
                result.onFailure { e ->
                    updateComment(comment.id) { current ->
                        if (current.liked == target && current.likeCount == nextCount)
                            current.copy(liked = comment.liked, likeCount = comment.likeCount)
                        else current
                    }
                    if (e is SourceException && (e.code == 401 || e.code == 403 || e.message.contains("登录"))) {
                        launchLogin()
                    } else {
                        FpToast.show(requireContext(), e.message ?: getString(R.string.state_error))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                likePending.remove(comment.id)
            }
        }
    }

    private fun updateComment(id: String, update: (Comment) -> Comment) {
        allComments = allComments.map { if (it.id == id) update(it) else it }
        repliesByParent.replaceAll { _, replies ->
            replies.map { if (it.id == id) update(it) else it }
        }
        publishRows()
    }

    private fun publishRows() {
        val rows = mutableListOf<CommentRow>()
        val seen = HashSet<String>()
        fun append(comment: Comment, depth: Int, parentName: String) {
            if (!seen.add(comment.id)) return
            rows += CommentRow(comment, depth, parentName)
            val children = repliesByParent[comment.id].orEmpty()
            children.forEach { reply ->
                append(reply, depth + 1, reply.replyTo.ifBlank { comment.userName })
            }
            if (children.isNotEmpty() && !replyCursors[comment.id].isNullOrBlank()) {
                rows += CommentRow(
                    comment = Comment(
                        id = "more:${comment.id}", text = "", userName = "", avatar = "",
                        createdAt = 0, likeCount = 0, replyCount = 0, liked = false, isMine = false,
                    ),
                    depth = depth + 1,
                    replyParent = comment,
                )
            }
        }
        allComments.forEach { append(it, 0, "") }
        adapter.submitList(rows)
    }

    private fun loadReplies(comment: Comment) {
        val adapterSource = liveSource() ?: return
        if (repliesByParent.containsKey(comment.id) || !loadingReplies.add(comment.id)) return
        loadReplyPage(adapterSource, comment, "", false)
    }

    private fun loadMoreReplies(comment: Comment) {
        val adapterSource = liveSource() ?: return
        val cursor = replyCursors[comment.id].orEmpty()
        if (cursor.isEmpty() || !loadingReplies.add(comment.id)) return
        loadReplyPage(adapterSource, comment, cursor, true)
    }

    private fun loadReplyPage(
        adapterSource: SourceAdapter,
        comment: Comment,
        cursor: String,
        appendPage: Boolean,
    ) {
        val version = requestVersion
        lifecycleScope.launch {
            try {
                val result = request(adapterSource) {
                    adapterSource.replies(itemId, comment.id, episodeId, kind, cursor, 20)
                }
                if (version != requestVersion) return@launch
                result.onSuccess { page ->
                    if (version != requestVersion) return@onSuccess
                    val merged = if (appendPage) {
                        (repliesByParent[comment.id].orEmpty() + page.items).distinctBy { it.id }
                    } else {
                        page.items
                    }
                    repliesByParent[comment.id] = merged
                    val next = page.next.takeIf { it.isNotBlank() && it != cursor }
                    if (next != null) replyCursors[comment.id] = next else replyCursors.remove(comment.id)
                    publishRows()
                    if (!appendPage && page.items.isEmpty()) {
                        FpToast.show(requireContext(), getString(R.string.comment_no_replies))
                    }
                }.onFailure {
                    if (version == requestVersion) {
                        FpToast.show(requireContext(), it.message ?: getString(R.string.state_error))
                    }
                }
            } catch (e: CancellationException) {
                return@launch
            } finally {
                loadingReplies.remove(comment.id)
                if (version == requestVersion && isAdded) publishRows()
            }
        }
    }

    private fun reportComment(comment: Comment) {
        val adapterSource = liveSource() ?: return
        if (!adapterSource.supports(Cap.REPORT)) return
        FpDialog.confirm(
            requireContext(),
            getString(R.string.comment_report),
            getString(R.string.comment_report_confirm, comment.userName.ifBlank { getString(R.string.discussion_anonymous) }),
            getString(R.string.comment_report),
            danger = false,
        ) {
            lifecycleScope.launch {
                request(adapterSource) { adapterSource.reportComment(comment.id, kind, "1", "违规内容") }
                    .onSuccess { FpToast.show(requireContext(), getString(R.string.comment_reported)) }
                    .onFailure {
                        if (it is SourceException && (it.code == 401 || it.message.contains("登录"))) {
                            launchLogin()
                        } else {
                            FpToast.show(requireContext(), it.message ?: getString(R.string.state_error))
                        }
                    }
            }
        }
    }

    private fun replyTo(comment: Comment) {
        if (source?.supports(Cap.COMMENTS_REPLY) != true) return
        replyToComment = comment
        input.hint = getString(R.string.comment_reply_to, comment.userName.ifBlank { getString(R.string.discussion_anonymous) })
        input.requestFocus()
    }

    private fun deleteComment(comment: Comment) {
        val adapterSource = liveSource() ?: return
        if (!adapterSource.supports(Cap.COMMENTS_DELETE)) return
        FpDialog.confirm(requireContext(), getString(R.string.comment_delete), getString(R.string.comment_delete_confirm), getString(R.string.action_delete), danger = true) {
            lifecycleScope.launch {
                val deleteKind = if (comment.isReply) "reply" else kind
                request(adapterSource) { adapterSource.deleteComment(comment.id, deleteKind) }
                    .onSuccess { loadMore(reset = true) }
                    .onFailure { FpToast.show(requireContext(), it.message ?: getString(R.string.state_error)) }
            }
        }
    }

    companion object {
        internal const val RESULT_TOTAL = "comments_total"
        internal const val RESULT_ITEM_ID = "item_id"
        internal const val RESULT_KIND = "kind"
        internal const val RESULT_COUNT = "count"
        private const val ARG_SOURCE_ID = "source_id"
        private const val ARG_ITEM_ID = "item_id"
        private const val ARG_EPISODE_ID = "episode_id"
        private const val ARG_KIND = "kind"

        fun show(fm: FragmentManager, source: SourceAdapter, item: Item, episodeId: String, kind: String = "comment") {
            if (fm.isStateSaved || fm.findFragmentByTag(TAG) != null) return
            val sheet = CommentsSheet().apply {
                arguments = Bundle().apply {
                    putString(ARG_SOURCE_ID, source.record.id)
                    putString(ARG_ITEM_ID, item.id)
                    putString(ARG_EPISODE_ID, episodeId)
                    putString(ARG_KIND, kind)
                }
            }
            sheet.show(fm, TAG)
        }

        fun dismissCurrent(fm: FragmentManager) {
            (fm.findFragmentByTag(TAG) as? CommentsSheet)?.dismissAllowingStateLoss()
        }

        private const val TAG = "comments"
    }
}

private data class CommentRow(
    val comment: Comment,
    val depth: Int = 0,
    val replyToName: String = "",
    val replyParent: Comment? = null,
)

private class CommentsAdapter(
    private val onLike: (Comment) -> Unit,
    private val onReply: (Comment) -> Unit,
    private val onDelete: (Comment) -> Unit,
    private val onReplies: (Comment) -> Unit,
    private val onMoreReplies: (Comment) -> Unit,
    private val onReport: (Comment) -> Unit,
) : ListAdapter<CommentRow, CommentsAdapter.Holder>(DIFF) {

    var canReply: Boolean = false
    var canLike: Boolean = false
    var canDelete: Boolean = false
    var canReport: Boolean = false

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val context = parent.context
        val palette = Tokens.palette(context)
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(Ui.dp(context, 0), Ui.dp(context, 10), 0, Ui.dp(context, 10))
        }
        val column = Ui.column(context)
        val name = Ui.text(context, "", 13f, palette.textDim, bold = true, maxLines = 1)
        val text = Ui.text(context, "", if (Tokens.isTv(context)) 17f else 15f, palette.text)
        text.setLineSpacing(Ui.dp(context, 2).toFloat(), 1.12f)
        val metaRow = cn.freeplayer.mini.feature.sources.ChipFlowLayout(context)
        val detailSize = if (Tokens.isTv(context)) 15f else 13f
        val score = Ui.text(context, "", detailSize, palette.accent, bold = true, maxLines = 1)
        val time = Ui.text(context, "", detailSize, palette.textFaint)
        val byline = Ui.row(context)
        byline.addView(name, Ui.lp(0, weight = 1f))
        byline.addView(score, Ui.lp().apply { marginEnd = Ui.dp(context, 6) })
        byline.addView(time)
        val replies = Ui.text(context, "", detailSize, palette.accent)
        replies.setPadding(Ui.dp(context, 8), Ui.dp(context, 4), Ui.dp(context, 4), Ui.dp(context, 4))
        replies.isFocusable = true
        replies.isClickable = true
        metaRow.addView(replies)
        val reply = Ui.text(context, context.getString(R.string.comment_reply), detailSize, palette.textDim)
        reply.setPadding(Ui.dp(context, 8), Ui.dp(context, 4), Ui.dp(context, 8), Ui.dp(context, 4))
        reply.isFocusable = true
        metaRow.addView(reply)
        val report = Ui.text(context, context.getString(R.string.comment_report), detailSize, palette.textDim)
        report.setPadding(Ui.dp(context, 8), Ui.dp(context, 4), Ui.dp(context, 8), Ui.dp(context, 4))
        report.isFocusable = true
        metaRow.addView(report)
        val delete = Ui.text(context, context.getString(R.string.comment_delete), detailSize, palette.dangerText)
        delete.setPadding(Ui.dp(context, 8), Ui.dp(context, 4), Ui.dp(context, 8), Ui.dp(context, 4))
        delete.isFocusable = true
        delete.isClickable = true
        metaRow.addView(delete)
        val like = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            isClickable = true
            setPadding(Ui.dp(context, 6), Ui.dp(context, 4), 0, Ui.dp(context, 4))
        }
        val likeIcon = FpIconView(context)
        likeIcon.setIcon(cn.freeplayer.mini.core.ui.FpIcons.favorite_border, 14, palette.textDim)
        like.addView(likeIcon, Ui.lp(Ui.dp(context, 16), Ui.dp(context, 16)).apply { rightMargin = Ui.dp(context, 3) })
        val likeCount = Ui.text(context, "", detailSize, palette.textFaint)
        like.addView(likeCount)
        metaRow.addView(like)
        for (action in listOf(replies, reply, report, delete, like)) {
            action.minimumWidth = Ui.dp(context, 48)
            action.minimumHeight = Ui.dp(context, 48)
            FocusHelper.attach(action, 1.04f)
        }
        val imageRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val imageScroll = android.widget.HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(imageRow)
            visibility = View.GONE
        }
        column.addView(byline, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
        column.addView(text, Ui.lp().apply { topMargin = Ui.dp(context, 3) })
        column.addView(imageScroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Ui.dp(context, 6) })
        column.addView(metaRow, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        row.addView(column, Ui.lp(weight = 1f))
        row.isFocusable = true
        if (Tokens.isTv(context)) {
            row.foreground = cn.freeplayer.mini.core.ui.TvUi.ringForeground(context, radiusDp = 8f, strokeDp = 2f)
        }
        FocusHelper.attach(row, 1.01f)
        return Holder(row, name, score, text, time, likeIcon, likeCount, replies, reply, report, delete, like, imageScroll, imageRow)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val row = getItem(position)
        val context = holder.itemView.context
        val palette = Tokens.palette(context)
        holder.itemView.setPadding(
            Ui.dp(context, row.depth.coerceIn(0, 3) * 16),
            Ui.dp(context, 10),
            0,
            Ui.dp(context, 10),
        )
        val moreParent = row.replyParent
        if (moreParent != null) {
            holder.name.visibility = View.GONE
            holder.time.visibility = View.GONE
            holder.text.visibility = View.GONE
            holder.score.visibility = View.GONE
            holder.imageRow.removeAllViews()
            holder.imageScroll.visibility = View.GONE
            holder.reply.visibility = View.GONE
            holder.report.visibility = View.GONE
            holder.delete.visibility = View.GONE
            holder.like.visibility = View.GONE
            holder.replies.visibility = View.VISIBLE
            holder.replies.text = context.getString(R.string.comment_more_replies)
            holder.replies.contentDescription = holder.replies.text
            holder.replies.setOnClickListener { onMoreReplies(moreParent) }
            holder.itemView.isFocusable = true
            holder.itemView.setOnClickListener { onMoreReplies(moreParent) }
            holder.itemView.setOnLongClickListener(null)
            return
        }
        val comment = row.comment
        holder.name.visibility = View.VISIBLE
        holder.time.visibility = View.VISIBLE
        holder.itemView.setOnClickListener(null)
        // Flattened two-level threads: indent replies, cap the indent so deep
        // quote chains still fit on a phone.
        val name = comment.userName.ifBlank { context.getString(R.string.discussion_anonymous) }
        holder.name.text = if (row.replyToName.isNotBlank()) {
            "$name  ${context.getString(R.string.comment_reply_to, row.replyToName)}"
        } else {
            name
        }
        HongguoEmoji.apply(holder.text, comment.text)
        holder.text.contentDescription = comment.text
        holder.text.visibility = if (comment.text.isBlank()) View.GONE else View.VISIBLE
        holder.imageRow.removeAllViews()
        holder.imageScroll.visibility = if (comment.images.isEmpty()) View.GONE else View.VISIBLE
        if (comment.images.isNotEmpty()) {
            val edge = Ui.dp(context, if (Tokens.isTv(context)) 96 else 72)
            val gap = Ui.dp(context, 6)
            val shown = comment.images.take(9)
            for ((index, image) in shown.withIndex()) {
                val url = image.thumbUrl.ifBlank { image.url }
                val view = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = Ui.dp(context, 8).toFloat()
                        setColor(palette.surface2)
                    }
                    clipToOutline = true
                    contentDescription = context.getString(R.string.comment_image, index + 1)
                }
                if (url.isNotBlank()) {
                    view.load(url) {
                        if (Ui.motionEnabled(context)) crossfade(120)
                        placeholder(android.graphics.drawable.ColorDrawable(palette.surface2))
                        error(android.graphics.drawable.ColorDrawable(palette.surface2))
                    }
                }
                holder.imageRow.addView(view, LinearLayout.LayoutParams(edge, edge).apply {
                    if (index < shown.size - 1) marginEnd = gap
                })
            }
        }
        holder.score.text = if (comment.score.isNotBlank()) context.getString(R.string.work_review_score, comment.score) else ""
        holder.score.visibility = if (comment.score.isNotBlank()) View.VISIBLE else View.GONE
        holder.time.text = relative(context, comment.createdAt)
        holder.likeIcon.setIcon(
            if (comment.liked) cn.freeplayer.mini.core.ui.FpIcons.favorite else cn.freeplayer.mini.core.ui.FpIcons.favorite_border,
            14,
            if (comment.liked) palette.accent else palette.textDim,
        )
        holder.like.isSelected = comment.liked
        holder.like.contentDescription = context.getString(if (comment.liked) R.string.detail_liked else R.string.comment_like)
        holder.likeCount.text = if (comment.likeCount > 0) compact(context, comment.likeCount) else ""
        holder.replies.visibility = if (canReply && comment.replyCount > 0) View.VISIBLE else View.GONE
        holder.replies.text = if (comment.replyCount > 0) {
            context.getString(R.string.comment_replies, comment.replyCount)
        } else {
            ""
        }
        holder.like.visibility = if (canLike) View.VISIBLE else View.GONE
        holder.reply.visibility = if (canReply) View.VISIBLE else View.GONE
        holder.report.visibility = if (canReport) View.VISIBLE else View.GONE
        val canDeleteMine = canDelete && comment.isMine
        holder.delete.visibility = if (canDeleteMine) View.VISIBLE else View.GONE
        holder.replies.setOnClickListener { onReplies(comment) }
        holder.like.setOnClickListener { if (canLike) onLike(comment) }
        holder.reply.setOnClickListener { if (canReply) onReply(comment) }
        holder.report.setOnClickListener { if (canReport) onReport(comment) }
        holder.delete.setOnClickListener { if (canDeleteMine) onDelete(comment) }
        val hasAction = canLike || canReply || canReport || canDeleteMine ||
            (canReply && comment.replyCount > 0)
        val rowFocus = Tokens.isTv(holder.itemView.context) && !hasAction
        holder.itemView.isFocusable = rowFocus
        holder.itemView.isClickable = rowFocus
        if (rowFocus) {
            holder.itemView.setOnClickListener { }
        } else {
            holder.itemView.setOnClickListener(null)
        }
        holder.itemView.setOnLongClickListener {
            if (canDeleteMine) {
                onDelete(comment)
                true
            } else false
        }
    }

    class Holder(
        view: View,
        val name: TextView,
        val score: TextView,
        val text: TextView,
        val time: TextView,
        val likeIcon: FpIconView,
        val likeCount: TextView,
        val replies: TextView,
        val reply: TextView,
        val report: TextView,
        val delete: TextView,
        val like: LinearLayout,
        val imageScroll: android.widget.HorizontalScrollView,
        val imageRow: LinearLayout,
    ) : RecyclerView.ViewHolder(view)

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<CommentRow>() {
            override fun areItemsTheSame(oldItem: CommentRow, newItem: CommentRow): Boolean =
                oldItem.comment.id == newItem.comment.id
            override fun areContentsTheSame(oldItem: CommentRow, newItem: CommentRow): Boolean =
                oldItem.comment.text == newItem.comment.text &&
                    oldItem.comment.userName == newItem.comment.userName &&
                    oldItem.comment.createdAt == newItem.comment.createdAt &&
                    oldItem.comment.score == newItem.comment.score &&
                    oldItem.comment.replyTo == newItem.comment.replyTo &&
                    oldItem.comment.likeCount == newItem.comment.likeCount &&
                    oldItem.comment.liked == newItem.comment.liked &&
                    oldItem.comment.replyCount == newItem.comment.replyCount &&
                    oldItem.comment.images.size == newItem.comment.images.size &&
                    oldItem.comment.images.indices.all {
                        oldItem.comment.images[it] == newItem.comment.images[it]
                    } &&
                    oldItem.comment.isMine == newItem.comment.isMine &&
                    oldItem.comment.isReply == newItem.comment.isReply &&
                    oldItem.depth == newItem.depth &&
                    oldItem.replyToName == newItem.replyToName &&
                    oldItem.replyParent?.id == newItem.replyParent?.id
        }

        private fun compact(context: android.content.Context, value: Long): String = when {
            value >= 100_000_000 -> context.getString(R.string.gallery_count_large, value / 100_000_000.0)
            value >= 10_000 -> context.getString(R.string.gallery_count_medium, value / 10_000.0)
            else -> value.toString()
        }

        private fun relative(context: android.content.Context, epochSeconds: Long): String {
            if (epochSeconds <= 0) return ""
            val now = System.currentTimeMillis() / 1000
            val delta = (now - epochSeconds).coerceAtLeast(0)
            return when {
                delta < 60 -> context.getString(R.string.discussion_now)
                delta < 3600 -> context.getString(R.string.discussion_minutes, delta / 60)
                delta < 86400 -> context.getString(R.string.discussion_hours, delta / 3600)
                delta < 86400 * 7 -> context.getString(R.string.discussion_days, delta / 86400)
                else -> java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault())
                    .format(java.util.Date(epochSeconds * 1000))
            }
        }
    }
}
/** Small grid used by the comment input's emoticon picker. */
private class EmoticonAdapter(
    private val items: List<Emoticon>,
    private val onClick: (Emoticon) -> Unit,
) : RecyclerView.Adapter<EmoticonAdapter.Holder>() {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val context = parent.context
        val size = Ui.dp(context, if (Tokens.isTv(context)) 64 else 56)
        val cell = FrameLayout(context).apply {
            isClickable = true
            isFocusable = true
            layoutParams = RecyclerView.LayoutParams(size, size)
            FocusHelper.attach(this, 1.06f)
        }
        val image = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        cell.addView(image, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ).apply { setMargins(Ui.dp(context, 8), Ui.dp(context, 8), Ui.dp(context, 8), Ui.dp(context, 8)) })
        return Holder(cell, image)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val emoticon = items[position]
        holder.itemView.contentDescription = emoticon.name
        if (emoticon.url.isNotBlank()) {
            holder.image.load(emoticon.url) {
                if (Ui.motionEnabled(holder.itemView.context)) crossfade(120)
                placeholder(android.graphics.drawable.ColorDrawable(0x00000000))
                error(android.graphics.drawable.ColorDrawable(0x00000000))
            }
        } else {
            holder.image.setImageDrawable(null)
        }
        holder.itemView.setOnClickListener { onClick(emoticon) }
    }

    class Holder(view: View, val image: ImageView) : RecyclerView.ViewHolder(view)
}

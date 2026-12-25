@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package cn.freeplayer.mini.feature.download

import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.media3.exoplayer.offline.Download
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.download.OfflineItem
import cn.freeplayer.mini.core.download.OfflineState
import cn.freeplayer.mini.core.ui.BaseActivity
import cn.freeplayer.mini.core.ui.FpIcons
import cn.freeplayer.mini.core.ui.Router
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.TvFocus
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.FocusHelper
import cn.freeplayer.mini.core.ui.widget.FpCover
import cn.freeplayer.mini.core.ui.widget.FpDialog
import cn.freeplayer.mini.core.ui.widget.FpIconButton
import cn.freeplayer.mini.core.ui.widget.FpStateView
import cn.freeplayer.mini.core.ui.widget.FpToast
import cn.freeplayer.mini.core.ui.widget.PageTopBar
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Downloads shelf: progress, waiting/paused states, retry, delete and offline
 * playback. The list is driven by DownloadManager's index, so it survives
 * process restarts and reflects foreground-service progress without polling.
 */
class DownloadsActivity : BaseActivity() {

    private lateinit var recycler: RecyclerView
    private lateinit var stateView: FpStateView
    private lateinit var summary: TextView
    private lateinit var tools: LinearLayout
    private lateinit var pauseButton: FpIconButton
    private lateinit var clearButton: FpIconButton
    private lateinit var adapter: DownloadAdapter
    private var contentFocusedOnce = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val palette = Tokens.palette(this)
        val root = FrameLayout(this).apply { background = Ui.atmosphere(context) }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(PageTopBar(this, getString(R.string.download_title)))
        val edge = dp(if (isTv) 48 else 16)
        tools = Ui.row(this).apply { setPadding(edge, 0, edge, dp(4)) }
        summary = Ui.text(this, "", if (isTv) 17f else 14f, palette.textDim, maxLines = 2)
        tools.addView(summary, Ui.lp(0, weight = 1f))
        pauseButton = FpIconButton(this, FpIcons.pause)
        pauseButton.setOnClickListener {
            if (container.downloads.state.value.paused) {
                container.downloads.resumeAll()
            } else {
                container.downloads.pauseAll()
            }
        }
        tools.addView(pauseButton, Ui.lp(dp(48), dp(48)))
        clearButton = FpIconButton(this, FpIcons.delete)
        clearButton.contentDescription = getString(R.string.download_clear_all)
        clearButton.setOnClickListener {
            FpDialog.confirm(
                this,
                getString(R.string.download_clear_all),
                getString(R.string.download_clear_confirm),
                getString(R.string.action_delete),
                danger = true,
            ) { container.downloads.removeAll() }
        }
        tools.addView(clearButton, Ui.lp(dp(48), dp(48)))
        tools.visibility = View.GONE
        column.addView(tools)

        val content = FrameLayout(this)
        recycler = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@DownloadsActivity)
            clipToPadding = false
            setPadding(
                edge,
                0,
                edge,
                Ui.dp(this@DownloadsActivity, 20),
            )
            adapter = null
        }
        adapter = DownloadAdapter(
            onPlay = { item -> Router.openOfflinePlayer(this, item) },
            onPause = { item ->
                container.downloads.pause(item.id) { result ->
                    result.onFailure {
                        FpToast.show(this, it.message ?: getString(R.string.state_error))
                    }
                }
            },
            onRetry = { item ->
                container.downloads.retry(item.id) { result ->
                    result.onFailure {
                        FpToast.show(
                            this,
                            it.message ?: getString(R.string.download_failed_start, getString(R.string.state_error)),
                        )
                    }
                }
            },
            onDelete = { item -> confirmDelete(item) },
        )
        recycler.adapter = adapter
        content.addView(recycler, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        stateView = FpStateView(this)
        content.addView(stateView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        column.addView(content, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.setOnApplyWindowInsetsListener { v, insets ->
            val compat = WindowInsetsCompat.toWindowInsetsCompat(insets)
            val nav = compat.getInsets(WindowInsetsCompat.Type.navigationBars())
            val ime = compat.getInsets(WindowInsetsCompat.Type.ime()).bottom
            v.setPadding(nav.left, 0, nav.right, 0)
            recycler.setPadding(
                edge,
                0,
                edge,
                Ui.dp(this@DownloadsActivity, 20) + maxOf(nav.bottom, ime),
            )
            insets
        }
        root.requestApplyInsets()
        setContentView(root)
        stateView.showLoading()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                container.downloads.state.collect(::render)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        container.downloads.refreshRequirements()
    }

    private fun render(state: OfflineState) {
        if (state.hasDownloads) {
            tools.visibility = View.VISIBLE
            stateView.hideState()
            recycler.visibility = View.VISIBLE
            summary.text = getString(R.string.download_count_size, state.items.size, formatBytes(state.cacheBytes))
            pauseButton.setIcon(if (state.paused) FpIcons.play_arrow else FpIcons.pause)
            pauseButton.contentDescription = getString(if (state.paused) R.string.download_resume_all else R.string.download_pause_all)
            pauseButton.visibility = if (state.items.any { it.isActive || it.isStopped }) {
                View.VISIBLE
            } else {
                View.GONE
            }
            val firstContent = isTv && !contentFocusedOnce
            adapter.submitList(state.items) {
                if (!isTv) return@submitList
                val focus = currentFocus
                val lost = focus == null || !focus.isAttachedToWindow || !focus.isShown
                if (firstContent || lost) {
                    contentFocusedOnce = true
                    recycler.post { focusDownloadRow(force = firstContent) }
                }
            }
        } else {
            tools.visibility = View.GONE
            recycler.visibility = View.GONE
            adapter.submitList(emptyList())
            if (isTv && contentFocusedOnce) {
                stateView.post { if (currentFocus == null) TvFocus.findFirst(stateView)?.requestFocus() }
            }
            if (state.ready) {
                stateView.showEmpty(
                    getString(R.string.download_empty_title),
                    getString(R.string.download_empty_message),
                )
            } else {
                stateView.showLoading()
            }
        }
    }

    private fun focusDownloadRow(force: Boolean) {
        if (!isTv || isFinishing || isDestroyed) return
        if (!force) {
            val focus = currentFocus
            if (focus != null && focus.isAttachedToWindow && focus.isShown) return
        }
        for (i in 0 until recycler.childCount) {
            val child = recycler.getChildAt(i)
            if (child.isShown && child.isFocusable && child.requestFocus()) return
        }
        if (pauseButton.isShown && pauseButton.requestFocus()) return
        if (clearButton.isShown) clearButton.requestFocus()
    }

    private fun confirmDelete(item: OfflineItem) {
        FpDialog.confirm(
            this,
            getString(R.string.action_delete),
            getString(R.string.download_delete_confirm, item.meta.seriesTitle.ifBlank { item.meta.episodeLabel }),
            getString(R.string.action_delete),
            danger = true,
        ) {
            container.downloads.remove(item.id)
            FpToast.show(this, getString(R.string.download_removed))
        }
    }

    private class DownloadAdapter(
        private val onPlay: (OfflineItem) -> Unit,
        private val onRetry: (OfflineItem) -> Unit,
        private val onPause: (OfflineItem) -> Unit,
        private val onDelete: (OfflineItem) -> Unit,
    ) : ListAdapter<OfflineItem, DownloadAdapter.Holder>(DIFF) {

        init {
            setHasStableIds(true)
        }

        override fun getItemId(position: Int): Long = getItem(position).id.hashCode().toLong()

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val context = parent.context
            val palette = Tokens.palette(context)
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = true
                setPadding(
                    0, Ui.dp(context, 12),
                    0, Ui.dp(context, 12),
                )
            }
            val cover = FpCover(context, 3f)
            card.addView(cover, Ui.lp(Ui.dp(context, if (Tokens.isTv(context)) 78 else 54), Ui.dp(context, if (Tokens.isTv(context)) 112 else 76)).apply {
                rightMargin = Ui.dp(context, 12)
            })
            val column = Ui.column(context)
            val title = Ui.text(context, "", if (Tokens.isTv(context)) 19f else 15f, palette.text, bold = true, maxLines = 2)
            val episode = Ui.text(context, "", if (Tokens.isTv(context)) 14f else 12f, palette.textDim, maxLines = 1)
            val status = Ui.text(context, "", if (Tokens.isTv(context)) 14f else 12f, palette.accent, maxLines = 2)
            val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progressTintList = android.content.res.ColorStateList.valueOf(palette.accent)
                progressBackgroundTintList = android.content.res.ColorStateList.valueOf(palette.line)
            }
            column.addView(title)
            column.addView(episode, Ui.lp().apply { topMargin = Ui.dp(context, 3) })
            column.addView(status, Ui.lp().apply { topMargin = Ui.dp(context, 5) })
            column.addView(progress, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(context, 3)).apply {
                topMargin = Ui.dp(context, 7)
            })
            card.addView(column, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val play = FpIconButton(context, FpIcons.play_arrow, 48).apply {
                isFocusable = false // The row owns the same primary action on TV.
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val delete = FpIconButton(context, FpIcons.delete, 48)
            card.addView(play, Ui.lp(Ui.dp(context, 48), Ui.dp(context, 48)).apply { leftMargin = Ui.dp(context, 4) })
            card.addView(delete, Ui.lp(Ui.dp(context, 48), Ui.dp(context, 48)))
            FocusHelper.attach(card, 1.01f)
            return Holder(card, cover, title, episode, status, progress, play, delete)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = getItem(position)
            val context = holder.itemView.context
            val palette = Tokens.palette(context)
            holder.cover.loadCover(item.meta.cover)
            holder.title.text = item.meta.seriesTitle.ifBlank { item.meta.episodeLabel }
            holder.episode.text = listOfNotNull(
                item.meta.episodeLabel.takeIf { it.isNotBlank() && it != holder.title.text.toString() },
                item.meta.quality.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
            holder.episode.visibility = if (holder.episode.text.isBlank()) View.GONE else View.VISIBLE
            holder.status.text = statusText(context, item)
            holder.status.setTextColor(
                when {
                    item.isCompleted -> palette.textDim
                    item.isFailed -> palette.dangerText
                    item.isStopped -> palette.textDim
                    else -> palette.accent
                },
            )
            holder.progress.visibility = if (item.isActive || item.isStopped) View.VISIBLE else View.GONE
            holder.progress.progress = item.percent.coerceIn(0, 100)
            holder.play.setIcon(
                when {
                    item.isCompleted -> FpIcons.play_arrow
                    item.isActive -> FpIcons.pause
                    item.isFailed || item.isStopped -> FpIcons.replay
                    else -> FpIcons.download
                },
            )
            holder.play.visibility = if (item.isCompleted || item.isFailed || item.isStopped || item.isActive) {
                View.VISIBLE
            } else {
                View.GONE
            }
            holder.play.contentDescription = context.getString(
                when {
                    item.isCompleted -> R.string.action_play
                    item.isActive -> R.string.action_pause
                    else -> R.string.download_action_retry
                },
            )
            holder.play.setOnClickListener {
                val current = currentItem(holder.bindingAdapterPosition) ?: return@setOnClickListener
                when {
                    current.isCompleted -> onPlay(current)
                    current.isActive -> onPause(current)
                    else -> onRetry(current)
                }
            }
            holder.delete.contentDescription = context.getString(R.string.action_delete)
            holder.delete.setOnClickListener {
                currentItem(holder.bindingAdapterPosition)?.let(onDelete)
            }
            holder.itemView.setOnClickListener { holder.play.performClick() }
            holder.itemView.isClickable = holder.play.visibility == View.VISIBLE
            holder.itemView.isFocusable = holder.itemView.isClickable
            holder.itemView.contentDescription = listOf(holder.title.text, holder.episode.text, holder.status.text,
                holder.play.contentDescription).filterNotNull().filter { it.isNotBlank() }.joinToString(", ")
        }

        private fun currentItem(position: Int): OfflineItem? =
            if (position in 0 until itemCount) getItem(position) else null

        private fun statusText(context: android.content.Context, item: OfflineItem): String = when {
            item.isCompleted -> context.getString(R.string.download_status_completed)
            item.isFailed -> context.getString(R.string.download_status_failed)
            item.isStopped -> context.getString(R.string.download_status_stopped)
            item.isActive -> {
                if (item.download.state == Download.STATE_QUEUED && item.bytes == 0L) {
                    context.getString(R.string.download_status_queued)
                } else {
                    context.getString(R.string.download_status_downloading, item.percent)
                }
            }
            else -> context.getString(R.string.download_status_removing)
        }

        class Holder(
            itemView: View,
            val cover: FpCover,
            val title: TextView,
            val episode: TextView,
            val status: TextView,
            val progress: ProgressBar,
            val play: FpIconButton,
            val delete: FpIconButton,
        ) : RecyclerView.ViewHolder(itemView)

        companion object {
            private val DIFF = object : DiffUtil.ItemCallback<OfflineItem>() {
                override fun areItemsTheSame(oldItem: OfflineItem, newItem: OfflineItem): Boolean =
                    oldItem.id == newItem.id

                override fun areContentsTheSame(oldItem: OfflineItem, newItem: OfflineItem): Boolean =
                    oldItem.id == newItem.id &&
                        oldItem.download.state == newItem.download.state &&
                        oldItem.percent == newItem.percent &&
                        oldItem.bytes == newItem.bytes &&
                        oldItem.meta == newItem.meta
            }
        }
    }

    companion object {
        fun formatBytes(bytes: Long): String = when {
            bytes <= 0L -> "0 B"
            bytes >= 1024L * 1024L * 1024L ->
                String.format(Locale.getDefault(), "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
            bytes >= 1024L * 1024L ->
                String.format(Locale.getDefault(), "%.1f MB", bytes / (1024.0 * 1024.0))
            bytes >= 1024L ->
                String.format(Locale.getDefault(), "%.0f KB", bytes / 1024.0)
            else -> "$bytes B"
        }
    }
}
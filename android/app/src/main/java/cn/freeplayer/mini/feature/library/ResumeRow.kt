package cn.freeplayer.mini.feature.library

import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.LinearLayout
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.storage.LibraryEntry
import cn.freeplayer.mini.core.ui.FpIcons
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.FocusHelper
import cn.freeplayer.mini.core.ui.widget.FpCover
import cn.freeplayer.mini.core.ui.widget.FpIconView
import java.util.Locale

/** History is newest first. A remote entry without an episode can only open details. */
internal fun List<LibraryEntry>.resumeCandidate(): LibraryEntry? = firstOrNull { it.episodeId.isNotBlank() }

internal fun LibraryEntry.resumePosition(context: Context): String {
    val seconds = positionMs / 1000
    val time = String.format(Locale.getDefault(), "%02d:%02d", seconds / 60, seconds % 60)
    return when {
        episodeIndex > 0 && seconds > 0 -> context.getString(R.string.library_episode_progress, episodeIndex, time)
        episodeIndex > 0 -> context.getString(R.string.feed_episode, episodeIndex)
        seconds > 0 -> context.getString(R.string.library_continue_at, time)
        else -> ""
    }
}

/** A single target for touch, D-pad and TalkBack, not a nested play button. */
internal class ResumeRow(
    context: Context,
    private val resume: (LibraryEntry) -> Unit,
    private val remove: (LibraryEntry) -> Unit,
) : LinearLayout(context) {
    private val tv = Tokens.isTv(context)
    private val palette = Tokens.palette(context)
    private val cover = FpCover(context, 10f)
    private val title = Ui.display(context, "", if (tv) 23f else 20f, maxLines = 2)
    private val position = Ui.text(context, "", if (tv) 16f else 13f, palette.textDim, maxLines = 2)
    private val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal)
    private var current: LibraryEntry? = null

    init {
        visibility = GONE
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isFocusable = true
        FocusHelper.attach(this, 1.02f)
        background = Ui.controlSurface(context, palette.surface, 16f, palette)
        val inset = Ui.dp(context, 12)
        setPadding(inset, inset, inset, inset)
        val still = FrameLayout(context)
        still.addView(cover, Ui.frameLp(MATCH_PARENT, MATCH_PARENT))
        progress.max = 1000
        progress.progressTintList = ColorStateList.valueOf(Tokens.dark.accent)
        progress.progressBackgroundTintList = ColorStateList.valueOf(0x66000000)
        progress.setPadding(0, 0, 0, 0)
        still.addView(progress, Ui.frameLp(MATCH_PARENT, Ui.dp(context, 3), Gravity.BOTTOM))
        val width = Ui.dp(context, if (tv) 124 else 92)
        addView(still, Ui.lp(width, width * 3 / 2))
        val copy = Ui.column(context)
        copy.addView(title, Ui.lp(MATCH_PARENT))
        copy.addView(position, Ui.lp(MATCH_PARENT).apply { topMargin = Ui.dp(context, 5) })
        val play = Ui.row(context)
        val glyph = FpIconView(context).apply { setIcon(FpIcons.play_arrow, if (tv) 28 else 23, palette.accent) }
        val size = Ui.dp(context, if (tv) 28 else 23)
        play.addView(glyph, Ui.lp(size, size))
        play.addView(Ui.text(context, context.getString(R.string.action_continue_watch), if (tv) 19f else 16f, palette.accent, bold = true))
        copy.addView(play, Ui.lp().apply { topMargin = Ui.dp(context, 14) })
        addView(copy, Ui.lp(0, WRAP_CONTENT, 1f).apply { leftMargin = Ui.dp(context, 16) })
        setOnClickListener { current?.let(resume) }
        setOnLongClickListener { current?.let(remove); true }
    }

    fun bind(entry: LibraryEntry?) {
        if (current == entry) return
        current = entry
        visibility = if (entry == null) View.GONE else View.VISIBLE
        if (entry == null) return
        cover.loadCover(entry.cover)
        title.text = entry.title
        position.text = entry.resumePosition(context)
        position.visibility = if (position.text.isEmpty()) GONE else VISIBLE
        progress.visibility = if (entry.durationMs > 0) VISIBLE else GONE
        progress.progress = (entry.progress * progress.max).toInt()
        contentDescription = listOf(context.getString(R.string.action_continue_watch), entry.title, position.text)
            .filter { it.isNotEmpty() }.joinToString(", ")
    }
}

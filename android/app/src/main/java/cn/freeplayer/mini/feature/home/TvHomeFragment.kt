package cn.freeplayer.mini.feature.home

import android.content.Context
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.recyclerview.widget.RecyclerView
import cn.freeplayer.mini.core.ui.TvFocus

/** Restored TV fragments and the regular home tab share the same catalog. */
class TvHomeFragment : ShowcaseHomeFragment()

/** Cross the top of the scroll view in visual order. A retry or “View all”
 * between the stage and the first shelf must remain reachable in both directions. */
internal class TvCatalogScroll(context: Context) : ScrollView(context) {
    lateinit var hero: ShowcaseHeroView
    var channels: View? = null
    lateinit var notice: View
    lateinit var sections: LinearLayout

    /** When a failed banner or a successful retry removes the focused control,
     * continue in visual order without stealing focus already moved by the user. */
    fun recoverFocus() {
        post {
            val body = parent as? View ?: return@post
            if (!isAttachedToWindow || !body.isShown || rootView.findFocus() != null) return@post
            val next = TvFocus.findFirst(body) ?: rootView.findViewWithTag<View>("fp_tv_current_tab")
            next?.requestFocus()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> if (moveUp()) return true
                KeyEvent.KEYCODE_DPAD_DOWN -> if (moveDown()) return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun firstShelf(): LinearLayout? {
        for (index in 0 until sections.childCount) {
            val host = sections.getChildAt(index) as? LinearLayout ?: continue
            if (host.isShown && host.getChildAt(1) is RecyclerView && TvFocus.findFirst(host) != null) return host
        }
        return null
    }

    private fun moveDown(): Boolean {
        val lane = channels
        if (hero.hasFocus() && lane != null && TvFocus.findFirst(lane)?.requestFocus() == true) return true
        if ((hero.hasFocus() || lane?.hasFocus() == true) && TvFocus.findFirst(notice)?.requestFocus() == true) return true
        val first = firstShelf() ?: return false
        if (hero.hasFocus() || lane?.hasFocus() == true || notice.hasFocus()) return TvFocus.findFirst(first)?.requestFocus() == true
        if (first.getChildAt(0).hasFocus()) return TvFocus.findFirst(first.getChildAt(1))?.requestFocus() == true
        return false
    }

    private fun moveUp(): Boolean {
        if (!hero.hasFocus()) {
            val lane = channels
            if (lane?.hasFocus() != true) {
                if (!notice.hasFocus()) {
                    val first = firstShelf()
                    if (first != null && !first.hasFocus()) return false
                    if (first == null && scrollY > 0) return false
                    if (first != null && first.getChildAt(1).hasFocus() &&
                        TvFocus.findFirst(first.getChildAt(0))?.requestFocus() == true) return true
                    if (TvFocus.findFirst(notice)?.requestFocus() == true) return true
                }
                if (lane != null && TvFocus.findFirst(lane)?.requestFocus() == true) return true
            }
            if (TvFocus.findFirst(hero)?.requestFocus() == true) {
                scrollTo(0, 0)
                return true
            }
        }
        val tab = rootView.findViewWithTag<View>("fp_tv_current_tab") ?: return false
        if (!tab.requestFocus()) return false
        scrollTo(0, 0)
        return true
    }
}

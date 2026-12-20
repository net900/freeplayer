package cn.freeplayer.mini.feature.home

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import cn.freeplayer.mini.core.ui.BaseActivity
import cn.freeplayer.mini.core.ui.Tokens

/**
 * Full-screen 10-foot short-drama feed. It reuses the phone feed fragment so
 * the player pool/preload logic stays single-source; the fragment adds D-pad
 * page switching when it detects TV mode.
 */
class TvFeedActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setFullscreen(true)
        val root = FrameLayout(this).apply { setBackgroundColor(Tokens.palette(this@TvFeedActivity).bg) }
        val host = FrameLayout(this).apply { id = View.generateViewId() }
        root.addView(
            host,
            android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        setContentView(root)
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(host.id, HomeFeedFragment(), "tv_feed")
                .commit()
        }
    }
}
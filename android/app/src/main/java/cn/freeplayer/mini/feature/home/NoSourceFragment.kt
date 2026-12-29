package cn.freeplayer.mini.feature.home

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.showNeedSource
import cn.freeplayer.mini.core.ui.widget.FpStateView

/** Intentional empty home when first-run source picking was dismissed. */
class NoSourceFragment : Fragment() {
    override fun onCreateView(inflater: LayoutInflater, parent: ViewGroup?, state: Bundle?): View {
        val context = requireContext()
        val root = FrameLayout(context).apply {
            setBackgroundColor(Tokens.palette(context).bg)
            background = Ui.atmosphere(context)
        }
        val stateView = FpStateView(context)
        stateView.showNeedSource(context)
        root.addView(stateView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = WindowInsetsCompat.toWindowInsetsCompat(insets)
                .getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val bottom = Ui.dp(context, if (Tokens.isTv(context) || Tokens.isTablet(context)) 32 else 16)
            val extraBottom = if (Tokens.isTv(context) || Tokens.isTablet(context)) bars.bottom else 0
            root.setPadding(bars.left, bars.top, bars.right, bottom + extraBottom)
            insets
        }
        root.requestApplyInsets()
        return root
    }
}

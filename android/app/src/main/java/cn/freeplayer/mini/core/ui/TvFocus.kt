package cn.freeplayer.mini.core.ui

import android.view.View
import android.view.ViewGroup

/**
 * TV screens enter with no focused view on many boxes; D-pad events then go
 * nowhere until the user touches the screen, which TV users cannot do. Prime
 * the first focusable control after layout, but never steal an existing focus.
 */
object TvFocus {

    fun prime(root: View) {
        if (!Tokens.isTv(root.context)) return
        root.post {
            if (root.findFocus() != null) return@post
            findFirst(root)?.requestFocus()
        }
    }

    fun findFirst(root: View): View? {
        if (root.visibility != View.VISIBLE || !root.isShown) return null
        if (root.isFocusable && root.isEnabled) return root
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) {
                findFirst(root.getChildAt(index))?.let { return it }
            }
        }
        return null
    }
}
package cn.freeplayer.mini.feature.home

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import cn.freeplayer.mini.MiniApp
import cn.freeplayer.mini.core.source.SourceAdapter
import cn.freeplayer.mini.core.source.isHongguoV2Source
import cn.freeplayer.mini.core.ui.awaitingSourceChoice
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.MainActivity
import kotlinx.coroutines.launch

/**
 * The source decides which home a user sees. Short-drama sources keep the
 * immersive vertical feed; every other source (jiguang and most protocol
 * sources) gets the poster/directory showcase.
 *
 * A record that already identifies itself as hongguo is short-drama even while
 * its gateway adapter is still starting; that keeps the "red-core is
 * downloading" progress on the feed instead of flashing an empty showcase.
 */
internal fun SourceAdapter.isShortDramaHome(): Boolean {
    if (isHongguoV2Source) return manifest == null || supports(Cap.FEED) && supports(Cap.PLAY)
    // SourceManifest exposes the raw manifest; its `extra` object is the
    // machine-readable place for source-specific UI hints.
    val raw = manifest?.raw
    val extra = raw?.optJSONObject("extra")
    if (extra?.optBoolean("short_drama") == true) return true
    return raw?.optBoolean("short_drama") == true
}

/**
 * FrameLayout host that holds exactly one home child fragment and swaps it when
 * the active source changes or the source switches between short-drama and
 * series shape. Nothing is exposed to the rest of the app; MainActivity only
 * needs to place this fragment in the first tab.
 */
class HomeHostFragment : Fragment() {

    private val container get() = MiniApp.container(requireActivity().application)

    private var hostId: Int = View.NO_ID
    // The catalogue is an explicit excursion, never the default on a fresh launch.
    private var browsing: String? = null
    internal val inCatalog get() = isAdded && browsing != null && browsing == container.sources.active.value?.record?.id

    internal fun showCatalog(value: Boolean): Boolean {
        val active = container.sources.active.value ?: return false
        if (!active.isShortDramaHome() || value == inCatalog) return false
        browsing = if (value) active.record.id else null
        sync(active)
        return true
    }

    private var currentKey: String = ""
    private var pendingKey: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        browsing = savedInstanceState?.getString("browse_source")
        val saved = savedInstanceState?.getInt(KEY_HOST_ID, View.NO_ID) ?: View.NO_ID
        hostId = if (saved != View.NO_ID) saved else View.generateViewId()
    }

    override fun onCreateView(inflater: LayoutInflater, parent: ViewGroup?, state: Bundle?): View {
        return FrameLayout(inflater.context).apply {
            id = hostId
            setBackgroundColor(Tokens.palette(context).bg)
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        pendingKey = ""

        // After a configuration change the child is restored by the manager.
        // Keep it only when its tag still matches what the active source wants.
        val restored = childFragmentManager.findFragmentById(hostId)
        if (restored != null) {
            val expectedKey = keyFor(container.sources.active.value)
            if (restored.tag == childTag(expectedKey)) currentKey = expectedKey
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                launch { container.sources.active.collect { sync(it) } }
                // Source selection can change while the active adapter is still null.
                launch { container.sources.activeRecord.collect { sync(container.sources.active.value) } }
                // A protocol adapter gets its manifest/capabilities during
                // init(); re-evaluate once it reports ready so a default_page
                // of home.feed still switches the home shape.
                launch { container.sources.status.collect { sync(container.sources.active.value) } }
                launch { container.sources.initialized.collect { sync(container.sources.active.value) } }
            }
        }
        sync(container.sources.active.value)
        if (!isHidden) setChildHidden(false)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("browse_source", browsing)
        outState.putInt(KEY_HOST_ID, hostId)
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        // Child fragments do not get this callback when an ancestor tab is
        // hidden; forward it so the feed pauses its player instead of playing
        // audio on the Discover/Profile tabs.
        val child = if (hostId != View.NO_ID) childFragmentManager.findFragmentById(hostId) else null
        if (hidden) {
            child?.onHiddenChanged(true)
            setChildHidden(true)
        } else {
            val active = container.sources.active.value
            // If the source changed while hidden, the old child is about to be
            // replaced: let the new one start through its normal lifecycle.
            if (child != null && child.tag == childTag(keyFor(active))) {
                child.onHiddenChanged(false)
                setChildHidden(false)
            }
            sync(active)
        }
    }

    /**
     * The tab shell hides this host with a fragment transaction; child
     * fragments do not inherit that hidden flag. Marking the child hidden makes
     * its onResume guard prevent a paused feed from replaying audio after the
     * activity comes back while another tab is selected.
     */
    private fun setChildHidden(hidden: Boolean) {
        val anchor = view ?: return
        anchor.post {
            if (!isAdded || view == null || isHidden != hidden) return@post
            val child = childFragmentManager.findFragmentById(hostId) ?: return@post
            if (child.isHidden == hidden) return@post
            val transaction = childFragmentManager.beginTransaction()
            if (hidden) transaction.hide(child) else transaction.show(child)
            transaction.commitNowAllowingStateLoss()
        }
    }

    private fun sync(adapter: SourceAdapter?) {
        if (!isAdded || hostId == View.NO_ID) return
        if (adapter != null && (adapter.record.id != browsing || !adapter.isShortDramaHome())) browsing = null
        val key = keyFor(adapter)
        if (key == currentKey && childFragmentManager.findFragmentById(hostId)?.tag == childTag(key)) return
        if (key == pendingKey) return
        pendingKey = key
        val anchor = view
        if (anchor == null) {
            pendingKey = ""
            return
        }
        anchor.post {
            if (!isAdded || hostId == View.NO_ID || view == null) {
                if (pendingKey == key) pendingKey = ""
                return@post
            }
            // Never create a child that would start a player while the tab is
            // hidden; onHiddenChanged(false) re-syncs once the tab is visible.
            if (isHidden) {
                if (pendingKey == key) pendingKey = ""
                return@post
            }
            if (key != keyFor(container.sources.active.value)) {
                if (pendingKey == key) pendingKey = ""
                return@post
            }
            pendingKey = ""
            applyChild(key)
        }
    }

    private fun applyChild(key: String) {
        if (!isAdded || hostId == View.NO_ID || view == null) return
        val tag = childTag(key)
        val existing = childFragmentManager.findFragmentById(hostId)
        if (existing != null && existing.tag == tag) {
            currentKey = key
            return
        }
        val next: Fragment = when (key.substringAfterLast('|')) {
            "none" -> NoSourceFragment()
            "short" -> HomeFeedFragment()
            else -> ShowcaseHomeFragment()
        }
        val transaction = childFragmentManager.beginTransaction()
        if (existing == null) {
            transaction.add(hostId, next, tag)
        } else {
            transaction.replace(hostId, next, tag)
        }
        transaction.commitNowAllowingStateLoss()
        currentKey = key
        (activity as? MainActivity)?.onHomeModeChanged()
    }

    private fun keyFor(adapter: SourceAdapter?): String {
        if (adapter == null && container.sources.awaitingSourceChoice()) return "none|none"
        val id = adapter?.record?.id ?: container.sources.activeRecord.value?.id?.takeIf { it.isNotBlank() }
            ?: container.settings.settings.value.activeSourceId.ifBlank { "hongguo-v2" }
        val short = adapter?.isShortDramaHome() ?: (id == "hongguo" || id == "hongguo-v2" || id.startsWith("hongguo-v2_"))
        return id + if (short && browsing != id) "|short" else "|series"
    }

    private fun childTag(key: String): String = "fp_home_$key"

    private companion object {
        const val KEY_HOST_ID = "fp_home_host_id"
    }
}
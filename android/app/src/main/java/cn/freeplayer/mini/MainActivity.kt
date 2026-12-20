package cn.freeplayer.mini

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.ui.BaseActivity
import cn.freeplayer.mini.core.ui.FpIcons
import cn.freeplayer.mini.core.ui.widget.FpDialog
import cn.freeplayer.mini.core.ui.widget.FpToast
import cn.freeplayer.mini.core.update.UpdateState
import androidx.lifecycle.repeatOnLifecycle
import cn.freeplayer.mini.core.ui.FpType
import cn.freeplayer.mini.core.ui.Router
import cn.freeplayer.mini.core.ui.ShellLayout
import cn.freeplayer.mini.core.ui.ShellLayout.Navigation
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.TvFocus
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.CinemaTabs
import cn.freeplayer.mini.core.ui.widget.FocusHelper
import cn.freeplayer.mini.core.ui.widget.FpIconButton
import cn.freeplayer.mini.feature.discover.DiscoverFragment
import cn.freeplayer.mini.feature.home.HomeHostFragment
import cn.freeplayer.mini.feature.home.isShortDramaHome
import cn.freeplayer.mini.feature.library.LibraryFragment
import kotlinx.coroutines.launch

/** Preserve the three fragments when switching tabs or resizing a tablet window. */
class MainActivity : BaseActivity() {
    private lateinit var root: FrameLayout
    private lateinit var content: FrameLayout
    private lateinit var menu: LinearLayout
    private val destinations = mutableListOf<TextView>()
    private var navView: View? = null
    private var navigation = Navigation.BOTTOM
    private var feedClean = false
    private var catalogHeroVisible = false
    private var currentTab = 0
    private lateinit var pages: List<Fragment>
    private val labels = intArrayOf(R.string.nav_home, R.string.nav_discover, R.string.nav_library)
    private var sourcePickerShown = false
    private var sourceUpdatePromptedKey = ""
    private var appUpdatePromptedVersion = ""
    private var sourceUpdateBusy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sourcePickerShown = savedInstanceState?.getBoolean("source_picker_shown") == true
        extendBrowseBackground()
        root = FrameLayout(this).apply { setBackgroundColor(Tokens.palette(context).bg) }
        content = FrameLayout(this).apply { id = R.id.fp_main_content }
        root.addView(content, Ui.frameLp(MATCH_PARENT, MATCH_PARENT))
        currentTab = savedInstanceState?.getInt(STATE_TAB)?.takeIf { it in labels.indices } ?: 0
        installNavChrome()
        setContentView(root)
        installFragments()
        applyBars()
        lifecycleScope.launch {
            container.sources.active.collect {
                if (it?.isShortDramaHome() != true) setFeedClean(false)
                renderNav()
                applyBars()
            }
        }
        lifecycleScope.launch {
            container.sources.initialized.collect { ready ->
                if (ready && container.sources.needsStartupChoice && !sourcePickerShown) {
                    sourcePickerShown = true
                    Router.openSources(this@MainActivity, pick = true)
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                launch {
                    container.sources.pendingSourceUpdates.collect { updates ->
                        val key = updates.joinToString("|") { it.record.id + ":" + it.sha256 }
                        if (updates.isEmpty()) {
                            sourceUpdatePromptedKey = ""
                        } else if (key != sourceUpdatePromptedKey && !sourceUpdateBusy &&
                            !isFinishing && !isDestroyed
                        ) {
                            sourceUpdatePromptedKey = key
                            val names = updates.joinToString("、") { it.record.name }
                            FpDialog.confirm(
                                this@MainActivity,
                                getString(R.string.source_update_title),
                                getString(R.string.source_update_message, names),
                                getString(R.string.source_update_action),
                                negative = getString(R.string.settings_update_later),
                            ) {
                                if (sourceUpdateBusy) return@confirm
                                sourceUpdateBusy = true
                                lifecycleScope.launch {
                                    val result = container.sources.applyPendingSourceUpdates()
                                    sourceUpdateBusy = false
                                    result.onSuccess { count ->
                                        if (count > 0) {
                                            FpToast.show(
                                                this@MainActivity,
                                                getString(R.string.source_update_done, count),
                                            )
                                        }
                                    }.onFailure { error ->
                                        FpToast.show(
                                            this@MainActivity,
                                            getString(
                                                R.string.source_update_failed,
                                                error.message ?: getString(R.string.error_unknown),
                                            ),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                launch {
                    container.updater.state.collect { state ->
                        if (state is UpdateState.Available &&
                            state.info.version != appUpdatePromptedVersion &&
                            !isFinishing && !isDestroyed
                        ) {
                            appUpdatePromptedVersion = state.info.version
                            FpDialog.confirm(
                                this@MainActivity,
                                getString(R.string.settings_update_available, state.info.version),
                                getString(R.string.settings_update_message),
                                getString(R.string.settings_update_download),
                                negative = getString(R.string.settings_update_later),
                            ) {
                                Router.openUpdate(this@MainActivity, autoDownload = true)
                            }
                        }
                    }
                }
            }
        }
        if (isTv) root.post { destinations.getOrNull(currentTab)?.requestFocus() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (currentTab != 0) selectTab(0) else if (!leaveCatalog()) {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    private fun installFragments() {
        val fm = supportFragmentManager
        pages = listOf(
            fm.findFragmentByTag("tab0") ?: HomeHostFragment(),
            fm.findFragmentByTag("tab1") ?: DiscoverFragment(),
            fm.findFragmentByTag("tab2") ?: LibraryFragment(),
        )
        val tx = fm.beginTransaction()
        pages.forEachIndexed { index, page ->
            if (!page.isAdded) tx.add(content.id, page, "tab$index")
            if (index == currentTab) tx.show(page) else tx.hide(page)
            tx.setMaxLifecycle(page, if (index == currentTab) Lifecycle.State.RESUMED else Lifecycle.State.STARTED)
        }
        tx.commit()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(STATE_TAB, currentTab)
        outState.putBoolean("source_picker_shown", sourcePickerShown)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(Router.EXTRA_OPEN_HOME, false)) selectTab(0)
    }

    private fun navigationFor(config: Configuration) = ShellLayout.navigation(
        isTv, isTablet, config.screenWidthDp, config.screenHeightDp,
    )

    private fun installNavChrome() {
        navView?.let(root::removeView)
        destinations.clear()
        navigation = navigationFor(resources.configuration)
        content.setPadding(0, 0, 0, 0)
        when (navigation) {
            Navigation.BOTTOM -> {
                // Tablet lists normally reserve just the sidebar. In split mode keep
                // their last row above the text navigation without recreating pages.
                if (isTablet) content.setPadding(0, 0, 0, dp(68))
                val dock = CinemaTabs(this)
                labels.forEachIndexed { index, label -> dock.addTab(getString(label)) { selectTab(index) } }
                navView = dock
                root.addView(dock, Ui.frameLp(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
            }
            Navigation.TOP -> {
                val height = dp(72)
                val scroll = HorizontalScrollView(this).apply {
                    isFillViewport = true
                    isHorizontalScrollBarEnabled = false
                    isFocusable = false
                    clipToPadding = false
                    setPadding(dp(48), dp(20), dp(48), dp(2))
                }
                menu = Ui.row(this).apply { clipChildren = false }
                scroll.addView(menu, Ui.frameLp(WRAP_CONTENT, MATCH_PARENT))
                navView = scroll
                root.addView(scroll, Ui.frameLp(MATCH_PARENT, height, Gravity.TOP))
                applyTopNavInset()
            }
            Navigation.SIDE -> {
                val scroll = ScrollView(this).apply {
                    isFillViewport = true
                    isVerticalScrollBarEnabled = false
                    setOnApplyWindowInsetsListener { view, insets ->
                        val safe = WindowInsetsCompat.toWindowInsetsCompat(insets).getInsets(WindowInsetsCompat.Type.systemBars())
                        view.setPadding(dp(20), safe.top + dp(24), dp(12), safe.bottom + dp(20))
                        insets
                    }
                }
                menu = Ui.column(this)
                scroll.addView(menu, Ui.frameLp(MATCH_PARENT, WRAP_CONTENT))
                navView = scroll
                root.addView(scroll, Ui.frameLp(dp(166), MATCH_PARENT, Gravity.START))
                content.setPaddingRelative(dp(166), 0, 0, 0)
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::root.isInitialized && navigationFor(newConfig) != navigation) {
            setFeedClean(false)
            installNavChrome()
            renderNav()
        }
        applyBars()
    }

    private fun renderNav(focusMenu: Boolean = true) {
        val dock = navView as? CinemaTabs
        if (dock != null) {
            dock.select(currentTab, videoHome())
            return
        }
        val restore = menu.hasFocus()
        menu.removeAllViews()
        destinations.clear()
        val palette = navPalette()
        if (!isTv || (resources.configuration.screenWidthDp >= 840 && !overCatalogHero())) {
            menu.addView(Ui.display(this, getString(R.string.app_name).substringBefore(' '), if (isTv) 22f else 20f,
                palette.text, maxLines = 1), Ui.lp().apply {
                if (isTv) marginEnd = dp(28) else bottomMargin = dp(28)
            })
        }
        labels.forEachIndexed { index, label ->
            destinations += menuText(getString(label)) { selectTab(index) }
            updateDestination(index)
        }
        val active = container.sources.active.value
        if (isTv && active?.isShortDramaHome() == true) {
            if (currentTab == 0 && !homeCatalog()) {
                menuText(getString(R.string.catalog_browse)) { (pages[0] as? HomeHostFragment)?.showCatalog(true) }
            } else menuText(getString(R.string.nav_short_feed)) {
                if (currentTab != 0) selectTab(0)
                leaveCatalog()
            }
        }
        menu.addView(View(this), if (isTv) Ui.lp(0, 1, 1f) else Ui.lp(1, 0, 1f))
        fun action(label: Int, icon: String, click: () -> Unit) {
            if (isTv) {
                val button = FpIconButton(this, icon, 48).apply {
                    contentDescription = getString(label)
                    setTint(palette.text)
                    setOnClickListener { click() }
                }
                menu.addView(button, Ui.lp(dp(52), dp(48)))
            } else menuText(getString(label), click)
        }
        if (active?.supports(Cap.SEARCH) == true) action(R.string.nav_search, FpIcons.search) { Router.openSearch(this) }
        if (active?.supports(Cap.DOWNLOAD) == true) action(R.string.nav_downloads, FpIcons.download) { Router.openDownloads(this) }
        action(R.string.nav_settings, FpIcons.settings) { Router.openSettings(this) }
        if (isTv) {
            // A listener on actual menu targets avoids intercepting remote events in the player or lists.
            val enterContent = View.OnKeyListener { _, key, event ->
                key == KeyEvent.KEYCODE_DPAD_DOWN && event.action == KeyEvent.ACTION_DOWN &&
                    TvFocus.findFirst(content)?.requestFocus() == true
            }
            for (i in 0 until menu.childCount) {
                val child = menu.getChildAt(i)
                if (child.isFocusable) child.setOnKeyListener(enterContent)
            }
            if (focusMenu && (restore || currentFocus == null)) menu.post { destinations.getOrNull(currentTab)?.requestFocus() }
        }
    }

    private fun menuText(label: String, click: () -> Unit): TextView {
        val item = Ui.text(this, label, if (isTv) 17f else 16f, navPalette().textDim, maxLines = 1).apply {
            isFocusable = true
            if (isTv) {
                gravity = Gravity.CENTER
                setPadding(dp(14), 0, dp(14), 0)
            }
            setOnClickListener { click() }
            FocusHelper.attach(this, 1.09f)
        }
        menu.addView(item, Ui.lp(if (isTv) WRAP_CONTENT else MATCH_PARENT, dp(48)))
        return item
    }

    private fun updateDestination(index: Int) {
        val selected = currentTab == index
        val colors = navPalette()
        destinations[index].apply {
            isSelected = selected
            tag = if (selected && isTv) "fp_tv_current_tab" else null
            typeface = if (selected) FpType.display(context) else FpType.body(context)
            setTextColor(if (selected) colors.accent else colors.textDim)
            background = if (selected) Ui.selectionMark(context, colors.accent) else null
            if (overCatalogHero()) setShadowLayer(dp(3).toFloat(), 0f, dp(1).toFloat(), Color.BLACK)
        }
    }

    private fun selectTab(index: Int) {
        if (index !in pages.indices) return
        if (index == currentTab) {
            if (index == 0) leaveCatalog()
            (pages[index] as? DiscoverFragment)?.onDiscoverSelected()
            return
        }
        setFeedClean(false)
        val previous = currentTab
        currentTab = index
        val tx = supportFragmentManager.beginTransaction()
        if (Ui.motionEnabled(this)) tx.setCustomAnimations(R.anim.fp_fragment_in, R.anim.fp_fragment_out)
        tx.hide(pages[previous]).show(pages[index])
            .setMaxLifecycle(pages[previous], Lifecycle.State.STARTED)
            .setMaxLifecycle(pages[index], Lifecycle.State.RESUMED)
            .commitAllowingStateLoss()
        applyTopNavInset()
        if (navigation == Navigation.BOTTOM || navigation == Navigation.TOP) renderNav(focusMenu = false) else {
            updateDestination(previous)
            updateDestination(index)
            if (isTv) destinations[index].requestFocus()
        }
        applyBars()
    }

    /** Only a populated catalog hero occupies the area behind the TV shell. */
    internal fun setCatalogHeroVisible(visible: Boolean) {
        if (!isTv || catalogHeroVisible == visible) return
        catalogHeroVisible = visible
        if (navigation == Navigation.TOP && currentTab == 0) {
            applyTopNavInset()
            renderNav()
            applyBars()
        }
    }

    private fun overCatalogHero() = navigation == Navigation.TOP && currentTab == 0 && catalogHeroVisible

    private fun navPalette() = if (overCatalogHero()) Tokens.dark else Tokens.palette(this)

    private fun applyTopNavInset() {
        if (navigation != Navigation.TOP) return
        val inset = if (overCatalogHero()) 0 else dp(72)
        if (content.paddingTop != inset) content.setPadding(0, inset, 0, 0)
    }

    private fun homeCatalog() = (pages.firstOrNull() as? HomeHostFragment)?.inCatalog == true

    private fun leaveCatalog() = (pages.firstOrNull() as? HomeHostFragment)?.showCatalog(false) == true

    internal fun onHomeModeChanged() {
        if (!videoHome()) setFeedClean(false)
        renderNav()
        applyBars()
    }

    private fun videoHome() = currentTab == 0 && !isTv && !homeCatalog() &&
        container.sources.active.value?.isShortDramaHome() == true

    /** Only the currently visible phone feed may hide window chrome. */
    internal fun setFeedClean(clean: Boolean) {
        if (clean == feedClean || (clean && (!videoHome() || navigation != Navigation.BOTTOM))) return
        feedClean = clean
        (navView as? CinemaTabs)?.setClean(clean)
        val bars = WindowInsetsControllerCompat(window, window.decorView)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (clean) bars.hide(WindowInsetsCompat.Type.systemBars()) else bars.show(WindowInsetsCompat.Type.systemBars())
    }

    override fun applyBars() {
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        val light = Tokens.palette(this).isLight
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = light && !overCatalogHero() && (currentTab != 0 || navigation != Navigation.BOTTOM)
        controller.isAppearanceLightNavigationBars = light && currentTab != 0
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
    }

    private companion object {
        const val STATE_TAB = "selected_tab"
    }
}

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
import cn.freeplayer.mini.core.StartupTrace
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.NavItem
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
import cn.freeplayer.mini.core.ui.TvUi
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
    /** Tabs are created on first visit; a cold start never inflates hidden tabs. */
    private lateinit var pages: MutableList<Fragment?>
    private val labels = intArrayOf(R.string.nav_home, R.string.nav_discover, R.string.nav_library)
    private var sourcePickerShown = false
    private var openingSourcePicker = false
    private var appUpdatePromptedVersion = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        StartupTrace.markOnce("main_create_start")
        super.onCreate(savedInstanceState)
        sourcePickerShown = savedInstanceState?.getBoolean("source_picker_shown") == true
        openingSourcePicker = savedInstanceState?.getBoolean("opening_source_picker") == true
        extendBrowseBackground()
        root = FrameLayout(this).apply { setBackgroundColor(Tokens.palette(context).bg) }
        content = FrameLayout(this).apply { id = R.id.fp_main_content }
        root.addView(content, Ui.frameLp(MATCH_PARENT, MATCH_PARENT))
        currentTab = savedInstanceState?.getInt(STATE_TAB)?.takeIf { it in labels.indices } ?: 0
        installNavChrome()
        setContentView(root)
        installFragments()
        applyBars()
        StartupTrace.markOnce("main_create_end")
        root.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                StartupTrace.markOnce("main_first_draw")
                root.viewTreeObserver.removeOnPreDrawListener(this)
                return true
            }
        })
        lifecycleScope.launch {
            container.sources.active.collect {
                if (it?.isShortDramaHome() != true) setFeedClean(false)
                renderNav()
                applyBrowseDockInset()
                applyBars()
            }
        }
        lifecycleScope.launch {
            container.sources.initialized.collect { ready ->
                if (ready) maybeOpenSourcePicker()
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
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
        if (isTv) root.post {
            (destinations.getOrNull(currentTab) ?: destinations.firstOrNull())?.requestFocus()
        }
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
        pages = MutableList(labels.size) { null }
        val tx = fm.beginTransaction()
        for (index in labels.indices) {
            val existing = fm.findFragmentByTag("tab$index") ?: continue
            pages[index] = existing
            if (index == currentTab) {
                if (!existing.isAdded) tx.add(content.id, existing, "tab$index") else tx.show(existing)
                tx.setMaxLifecycle(existing, Lifecycle.State.RESUMED)
            } else {
                tx.hide(existing)
                tx.setMaxLifecycle(existing, Lifecycle.State.STARTED)
            }
        }
        if (pages[currentTab] == null) {
            val home = HomeHostFragment()
            pages[currentTab] = home
            tx.add(content.id, home, "tab$currentTab")
            tx.setMaxLifecycle(home, Lifecycle.State.RESUMED)
        }
        tx.commit()
    }

    private fun ensurePage(index: Int, tx: androidx.fragment.app.FragmentTransaction): Fragment {
        pages.getOrNull(index)?.let { return it }
        val fm = supportFragmentManager
        val page = fm.findFragmentByTag("tab$index") ?: when (index) {
            0 -> HomeHostFragment()
            1 -> DiscoverFragment()
            else -> LibraryFragment()
        }
        if (!page.isAdded) tx.add(content.id, page, "tab$index")
        pages[index] = page
        return page
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(STATE_TAB, currentTab)
        outState.putBoolean("source_picker_shown", sourcePickerShown)
        outState.putBoolean("opening_source_picker", openingSourcePicker)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(Router.EXTRA_OPEN_HOME, false)) selectTab(0)
    }

    override fun onResume() {
        super.onResume()
        maybeOpenSourcePicker()
        // Background update check also runs periodically in AppContainer; this
        // covers long-lived processes that return from background after 6h.
        lifecycleScope.launch { runCatching { container.updater.checkIfStale() } }
    }

    override fun onStop() {
        super.onStop()
        // After the picker is dismissed, keep the empty state in this foreground
        // session. Leaving the app re-opens the picker if still no source.
        if (openingSourcePicker) {
            openingSourcePicker = false
        } else if (container.sources.needsStartupChoice && container.sources.active.value == null) {
            sourcePickerShown = false
        }
    }

    private fun maybeOpenSourcePicker() {
        if (!container.sources.initialized.value) return
        if (!container.sources.needsStartupChoice || container.sources.active.value != null) return
        if (sourcePickerShown || isFinishing || isDestroyed) return
        sourcePickerShown = true
        openingSourcePicker = true
        Router.openOfficialSources(this)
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
                val dock = CinemaTabs(this)
                labels.forEachIndexed { index, label -> dock.addTab(getString(label)) { selectTab(index) } }
                navView = dock
                root.addView(dock, Ui.frameLp(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
                dock.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applyBrowseDockInset() }
                applyBrowseDockInset()
            }
            Navigation.TOP -> {
                val tvEdition = BuildConfig.TV_EDITION
                val height = dp(if (tvEdition) 96 else 72)
                val scroll = HorizontalScrollView(this).apply {
                    isFillViewport = true
                    isHorizontalScrollBarEnabled = false
                    isFocusable = false
                    clipToPadding = false
                    clipChildren = false
                    setPadding(dp(48), dp(if (tvEdition) 18 else 20), dp(48), dp(if (tvEdition) 10 else 2))
                }
                menu = Ui.row(this).apply {
                    clipChildren = false
                    clipToPadding = false
                    if (tvEdition) {
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(8), dp(8), dp(8), dp(8))
                        background = Ui.rounded(this@MainActivity, 0xE6161C26.toInt(), 30f).apply {
                            setStroke(dp(1), 0x2EFFFFFF)
                        }
                    }
                }
                scroll.addView(menu, Ui.frameLp(WRAP_CONTENT, if (tvEdition) dp(64) else MATCH_PARENT, Gravity.CENTER_VERTICAL))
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
            val brand = if (BuildConfig.TV_EDITION && isTv) getString(R.string.app_name)
                else getString(R.string.app_name).substringBefore(' ')
            menu.addView(Ui.display(this, brand, if (isTv) 22f else 20f,
                palette.text, maxLines = 1), Ui.lp().apply {
                if (isTv) marginEnd = dp(28) else bottomMargin = dp(28)
            })
        }
        val active = container.sources.active.value
        val manifestNav = active?.uiManifest?.navigation.orEmpty()
        if (manifestNav.isNotEmpty()) {
            for (group in manifestNav) {
                if (group.title.isNotBlank()) {
                    menu.addView(
                        Ui.text(this, group.title, if (isTv) 12f else 11f, palette.textFaint, maxLines = 1).apply {
                            setPadding(dp(12), dp(10), dp(8), dp(2))
                        },
                        Ui.lp(if (isTv) WRAP_CONTENT else MATCH_PARENT, WRAP_CONTENT),
                    )
                }
                for (item in group.items) {
                    if (!navItemSupported(active, item)) continue
                    val label = item.title.ifBlank { item.page }
                    if (label.isBlank()) continue
                    val entry = menuText(label) { openNavItem(item) }
                    destinations += entry
                    if (navItemActive(item)) {
                        entry.isSelected = true
                        entry.setTextColor(palette.accent)
                        entry.typeface = FpType.display(this)
                    }
                }
            }
        } else {
            labels.forEachIndexed { index, label ->
                destinations += menuText(getString(label)) { selectTab(index) }
                updateDestination(index)
            }
        }
        if (BuildConfig.TV_EDITION && isTv) {
            if (active?.uiManifest?.navigation?.isEmpty() != false) {
                // Keep the built-in primary destinations in the floating dock.
                updateDestination(currentTab)
            }
        }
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
        if (BuildConfig.TV_EDITION) action(R.string.nav_sources, FpIcons.tv) { Router.openSources(this, pick = true) }
        if (active?.supports(Cap.SEARCH) == true) action(R.string.nav_search, FpIcons.search) { Router.openSearch(this) }
        if (active?.supports(Cap.DOWNLOAD) == true) action(R.string.nav_downloads, FpIcons.download) { Router.openDownloads(this) }
        action(R.string.nav_settings, FpIcons.settings) { Router.openSettings(this) }
        if (isTv) {
            val targets = (0 until menu.childCount).map { menu.getChildAt(it) }.filter { it.isFocusable }
            targets.forEachIndexed { index, child ->
                child.setOnKeyListener { _, key, event ->
                    if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                    when (key) {
                        KeyEvent.KEYCODE_DPAD_DOWN -> TvFocus.findFirst(content)?.requestFocus() == true
                        KeyEvent.KEYCODE_DPAD_LEFT -> if (targets.size > 1) {
                            targets[(index - 1 + targets.size) % targets.size].requestFocus()
                            true
                        } else false
                        KeyEvent.KEYCODE_DPAD_RIGHT -> if (targets.size > 1) {
                            targets[(index + 1) % targets.size].requestFocus()
                            true
                        } else false
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                            child.performClick()
                            true
                        }
                        else -> false
                    }
                }
            }
            if (focusMenu && (restore || currentFocus == null)) menu.post {
                destinations.getOrNull(currentTab)?.requestFocus()
                    ?: targets.firstOrNull()?.requestFocus()
            }
        }
    }

    private fun menuText(label: String, click: () -> Unit): TextView {
        val tvEdition = BuildConfig.TV_EDITION && isTv
        val item = Ui.text(this, label, if (isTv) 16f else 16f, navPalette().textDim, maxLines = 1).apply {
            isFocusable = true
            if (isTv) {
                gravity = Gravity.CENTER
                setPadding(dp(if (tvEdition) 18 else 14), 0, dp(if (tvEdition) 18 else 14), 0)
                if (tvEdition) {
                    background = TvUi.pillBackground(this@MainActivity)
                    setTextColor(TvUi.pillTextColors(this@MainActivity))
                }
            }
            setOnClickListener { click() }
            if (tvEdition) FocusHelper.attach(this, 1.04f) else FocusHelper.attach(this, 1.09f)
        }
        menu.addView(item, Ui.lp(if (isTv) WRAP_CONTENT else MATCH_PARENT, dp(if (tvEdition) 44 else 48)))
        return item
    }

    private fun navItemSupported(source: cn.freeplayer.mini.core.source.SourceAdapter?, item: NavItem): Boolean {
        if (source == null) return false
        return when (item.page) {
            "library.follows", "library.follow", "library.reservations" ->
                source.supports(Cap.FOLLOW) || source.supports(Cap.RESERVE) ||
                    source.supports(Cap.RESERVATION_ALIAS)
            "library.downloads" -> source.supports(Cap.DOWNLOAD)
            "search" -> source.supports(Cap.SEARCH)
            "page" -> if (item.params["page"] == "search") source.supports(Cap.SEARCH) else true
            else -> true
        }
    }

    private fun navItemActive(item: NavItem): Boolean = when (item.page) {
        "home.feed", "home" -> currentTab == 0
        else -> false
    }

    private fun openNavItem(item: NavItem) {
        when (item.page) {
            "home.feed", "home" -> selectTab(0)
            "search" -> Router.openSearch(this)
            "library.history", "library.favorites", "library.follows" -> selectTab(2)
            "library.downloads" -> Router.openDownloads(this)
            else -> Router.openV2PageFromNav(this, item)
        }
    }

    private fun updateDestination(index: Int) {
        val selected = currentTab == index
        val colors = navPalette()
        destinations.getOrNull(index)?.apply {
            isSelected = selected
            tag = if (selected && isTv) "fp_tv_current_tab" else null
            typeface = if (selected) FpType.display(context) else FpType.body(context)
            if (BuildConfig.TV_EDITION && isTv) {
                if (overCatalogHero()) setShadowLayer(dp(3).toFloat(), 0f, dp(1).toFloat(), Color.BLACK)
                return@apply
            }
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
        val previousPage = pages[previous]
        currentTab = index
        val tx = supportFragmentManager.beginTransaction()
        if (Ui.motionEnabled(this)) tx.setCustomAnimations(R.anim.fp_fragment_in, R.anim.fp_fragment_out)
        val nextPage = ensurePage(index, tx)
        if (previousPage != null) {
            tx.hide(previousPage).setMaxLifecycle(previousPage, Lifecycle.State.STARTED)
        }
        tx.show(nextPage).setMaxLifecycle(nextPage, Lifecycle.State.RESUMED)
            .commitAllowingStateLoss()
        applyTopNavInset()
        applyBrowseDockInset()
        if (navigation == Navigation.BOTTOM || navigation == Navigation.TOP) {
            renderNav(focusMenu = false)
            if (isTv && navigation == Navigation.TOP && pages.getOrNull(currentTab) !is DiscoverFragment) {
                // Discover focuses its own category chip; other tabs don't, so
                // keep focus on the selected destination instead of losing it
                // when renderNav removes the old menu views.
                root.post {
                    val focus = currentFocus
                    if (focus == null || !focus.isAttachedToWindow || !focus.isShown) {
                        destinations.getOrNull(currentTab)?.requestFocus()
                    }
                }
            }
        } else {
            val manifestNav = container.sources.active.value?.uiManifest?.navigation.orEmpty()
            if (manifestNav.isNotEmpty()) {
                renderNav(focusMenu = false)
            } else {
                updateDestination(previous)
                updateDestination(index)
            }
            if (isTv) (destinations.getOrNull(index) ?: destinations.firstOrNull())?.requestFocus()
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
        val inset = if (overCatalogHero()) 0 else dp(if (BuildConfig.TV_EDITION) 96 else 72)
        if (content.paddingTop != inset) content.setPadding(0, inset, 0, 0)
    }

    /** Keep catalog, discover and library rows above the overlay dock, including titles. */
    private fun applyBrowseDockInset() {
        if (navigation != Navigation.BOTTOM || !::content.isInitialized) return
        val bottom = ShellLayout.browseDockInset(
            bottomNav = true,
            overlayVideo = videoHome(),
            dockHeight = navView?.height ?: 0,
            fallback = dp(72),
        )
        if (content.paddingBottom != bottom || content.paddingLeft != 0 || content.paddingRight != 0) {
            content.setPadding(0, 0, 0, bottom)
        }
    }

    private fun homeCatalog() =
        ::pages.isInitialized && (pages.firstOrNull() as? HomeHostFragment)?.inCatalog == true

    private fun leaveCatalog() =
        ::pages.isInitialized && (pages.firstOrNull() as? HomeHostFragment)?.showCatalog(false) == true

    internal fun onHomeModeChanged() {
        if (!videoHome()) setFeedClean(false)
        renderNav()
        applyBrowseDockInset()
        applyBars()
    }

    private var homeFeedStateVisible = false

    /** The phone feed normally sits on black video; its loading/empty state uses the browse surface. */
    internal fun setHomeFeedStateVisible(visible: Boolean) {
        if (homeFeedStateVisible == visible) return
        homeFeedStateVisible = visible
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
        applyBrowseDockInset()
    }

    override fun applyBars() {
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        val light = Tokens.palette(this).isLight
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        val homeBottom = currentTab == 0 && navigation == Navigation.BOTTOM
        val homeLight = homeBottom && homeFeedStateVisible
        controller.isAppearanceLightStatusBars = light && !overCatalogHero() && (!homeBottom || homeLight)
        controller.isAppearanceLightNavigationBars = light && (currentTab != 0 || homeLight)
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
    }

    private companion object {
        const val STATE_TAB = "selected_tab"
    }
}

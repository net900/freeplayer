package cn.freeplayer.mini.feature.page

import android.graphics.Color
import android.text.InputType
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.VideoView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import cn.freeplayer.mini.core.model.BadgeStyle
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.model.UiDisplay
import cn.freeplayer.mini.core.ui.BaseActivity
import cn.freeplayer.mini.core.ui.Router
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.TvQrInput
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.AspectRatioLayout
import cn.freeplayer.mini.core.ui.widget.FocusHelper
import cn.freeplayer.mini.core.ui.widget.FpCover
import cn.freeplayer.mini.core.ui.widget.FpToast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Generic page host whose title, tabs, layout, cards and links are all declared by the JS source. */
class V2PageActivity : BaseActivity() {
    private lateinit var titleView: TextView
    private lateinit var searchBar: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var tabsScroll: HorizontalScrollView
    private lateinit var tabsRow: LinearLayout
    private lateinit var sortScroll: HorizontalScrollView
    private lateinit var sortRow: LinearLayout
    private lateinit var filterScroll: HorizontalScrollView
    private lateinit var filterRow: LinearLayout
    private lateinit var filterToggleScroll: HorizontalScrollView
    private lateinit var filterToggleRow: LinearLayout
    private lateinit var filterPanel: LinearLayout
    private lateinit var pagerScroll: HorizontalScrollView
    private lateinit var pagerBar: LinearLayout
    private lateinit var loadingBar: ProgressBar
    private lateinit var statusView: TextView
    private lateinit var recycler: RecyclerView
    private lateinit var pageAdapter: PageAdapter

    private var args = JSONObject()
    private var tabs: List<Pair<String, String>> = emptyList()
    private var activeTab = ""
    private var layout = "grid"
    private var display = UiDisplay()
    private var nextCursor = ""
    private var loading = false
    private var loadEpoch = 0
    private var sorts: List<Pair<String, String>> = emptyList()
    private var filters: List<Pair<String, String>> = emptyList()
    private var activeSort = ""
    private var activeFilter = ""
    private var filterGroups: List<V2FilterGroup> = emptyList()
    private var groupFiltersExpanded = false
    private var page = 1
    private var totalPages = 1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val palette = Tokens.palette(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.bg)
            setPadding(Ui.dp(this@V2PageActivity, 16), Ui.dp(this@V2PageActivity, 18), Ui.dp(this@V2PageActivity, 16), 0)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val back = Ui.text(this, "← 返回", 14f, palette.textDim, maxLines = 1).apply {
            isFocusable = true
            setPadding(Ui.dp(this@V2PageActivity, 8), Ui.dp(this@V2PageActivity, 8), Ui.dp(this@V2PageActivity, 12), Ui.dp(this@V2PageActivity, 8))
            setOnClickListener { finish() }
            FocusHelper.attach(this, 1.06f)
        }
        header.addView(back, Ui.lp(WRAP_CONTENT, WRAP_CONTENT))
        titleView = Ui.display(this, "", 24f, palette.text, maxLines = 1).apply {
            setPadding(Ui.dp(this@V2PageActivity, 8), 0, 0, 0)
        }
        header.addView(titleView, Ui.lp(0, WRAP_CONTENT, 1f))
        val refresh = Ui.text(this, "刷新", 13f, palette.textDim, maxLines = 1).apply {
            isFocusable = true
            setPadding(Ui.dp(this@V2PageActivity, 12), Ui.dp(this@V2PageActivity, 8), Ui.dp(this@V2PageActivity, 8), Ui.dp(this@V2PageActivity, 8))
            setOnClickListener { load(reset = true) }
            FocusHelper.attach(this, 1.06f)
        }
        header.addView(refresh, Ui.lp(WRAP_CONTENT, WRAP_CONTENT))
        root.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        searchBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        searchInput = EditText(this).apply {
            hint = "输入关键词搜索"
            setSingleLine(true)
            setTextColor(palette.text)
            setHintTextColor(palette.textFaint)
            textSize = 14f
            minimumHeight = Ui.dp(this@V2PageActivity, 38)
            setPadding(Ui.dp(this@V2PageActivity, 8), 0, Ui.dp(this@V2PageActivity, 8), 0)
            setImeOptions(EditorInfo.IME_ACTION_SEARCH)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_NULL) {
                    submitSearch()
                    true
                } else false
            }
        }
        TvQrInput.adapt(this, searchInput, "搜索", maxLength = 128, onReceived = { submitSearch() })
        searchBar.addView(searchInput, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val searchButton = Ui.text(this, "搜索", 14f, palette.white, bold = true, maxLines = 1).apply {
            isFocusable = true
            gravity = Gravity.CENTER
            minimumHeight = Ui.dp(this@V2PageActivity, 38)
            setPadding(Ui.dp(this@V2PageActivity, 18), 0, Ui.dp(this@V2PageActivity, 18), 0)
            background = Ui.rounded(this@V2PageActivity, palette.accent, 16f)
            setOnClickListener { submitSearch() }
            FocusHelper.attach(this, 1.05f)
        }
        searchBar.addView(searchButton, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            marginStart = Ui.dp(this@V2PageActivity, 8)
        })
        root.addView(searchBar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@V2PageActivity, 8)
        })

        tabsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
        }
        tabsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        tabsScroll.addView(tabsRow, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        root.addView(tabsScroll, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@V2PageActivity, 8)
        })

        sortScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
        }
        sortRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        sortScroll.addView(sortRow, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        root.addView(sortScroll, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@V2PageActivity, 6)
        })
        filterScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
        }
        filterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        filterScroll.addView(filterRow, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        root.addView(filterScroll, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@V2PageActivity, 4)
        })
        filterToggleScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
        }
        filterToggleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        filterToggleScroll.addView(filterToggleRow, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        root.addView(filterToggleScroll, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@V2PageActivity, 4)
        })
        filterPanel = Ui.column(this).apply {
            visibility = View.GONE
            background = Ui.rounded(this@V2PageActivity, palette.surface, 14f)
            setPadding(Ui.dp(this@V2PageActivity, 12), Ui.dp(this@V2PageActivity, 8), Ui.dp(this@V2PageActivity, 12), Ui.dp(this@V2PageActivity, 8))
        }
        root.addView(filterPanel, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@V2PageActivity, 6)
        })

        loadingBar = ProgressBar(this).apply {
            isIndeterminate = true
            indeterminateTintList = android.content.res.ColorStateList.valueOf(palette.accent)
            visibility = View.GONE
        }
        root.addView(loadingBar, LinearLayout.LayoutParams(Ui.dp(this@V2PageActivity, 28), Ui.dp(this@V2PageActivity, 28)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = Ui.dp(this@V2PageActivity, 28)
        })
        statusView = Ui.text(this, "正在加载…", 13f, palette.textFaint, maxLines = 3).apply {
            gravity = Gravity.CENTER
            setPadding(0, Ui.dp(this@V2PageActivity, 10), 0, Ui.dp(this@V2PageActivity, 32))
        }
        root.addView(statusView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        recycler = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@V2PageActivity, 2)
            setHasFixedSize(false)
            clipToPadding = false
            setPadding(0, Ui.dp(this@V2PageActivity, 10), 0, Ui.dp(this@V2PageActivity, 24))
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    if (dy <= 0) return
                    if (!loading && (!usePages() || totalPages <= 1) && nextCursor.isNotEmpty() && !recyclerView.canScrollVertically(1)) {
                        load(reset = false, more = true)
                    }
                }
            })
        }
        pageAdapter = PageAdapter(display, onOpen = { item -> Router.openDetail(this, item) }, onTarget = ::openTarget)
        recycler.adapter = pageAdapter
        root.addView(recycler, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        pagerScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            visibility = View.GONE
        }
        pagerBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        pagerScroll.addView(pagerBar, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        root.addView(pagerScroll, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            setMargins(0, Ui.dp(this@V2PageActivity, 6), 0, Ui.dp(this@V2PageActivity, 10))
        })
        setContentView(root)

        val page = intent.getStringExtra(Router.EXTRA_PAGE).orEmpty()
        val rawArgs = intent.getStringExtra(Router.EXTRA_ARGS_JSON).orEmpty()
        args = runCatching { if (rawArgs.isBlank()) JSONObject() else JSONObject(rawArgs) }.getOrDefault(JSONObject())
        if (page.isNotBlank() && !args.has("page")) args.put("page", page)
        val titleHint = intent.getStringExtra(Router.EXTRA_TITLE).orEmpty()
        titleView.text = titleHint
        if (args.optString("page") == "search") {
            searchBar.visibility = View.VISIBLE
            searchInput.setText(args.optString("q"))
        }
        activeTab = args.optString("tab")
        display = container.sources.active.value?.uiManifest?.display ?: UiDisplay()
        pageAdapter.display = display
        load(reset = true)
    }

    override fun onPause() {
        super.onPause()
        pageAdapter.stopPreview()
    }

    override fun onResume() {
        super.onResume()
        if (::pagerBar.isInitialized) renderPager()
    }

    private fun usePages(): Boolean =
        when (container.settings.settings.value.v2Paging) {
            "pages" -> true
            "load_more" -> false
            else -> display.pagesByDefault()
        }

    private fun submitSearch() {
        if (loading) return
        val query = searchInput.text.toString().trim()
        if (query.isEmpty()) {
            FpToast.show(this, "请输入关键词搜索")
            return
        }
        args.put("page", "search")
        args.put("q", query)
        args.put("sort", "")
        args.put("filter", "")
        for (key in listOf("height", "cup", "age", "debut")) args.remove(key)
        sorts = emptyList()
        this.filters = emptyList()
        filterGroups = emptyList()
        groupFiltersExpanded = false
        activeSort = ""
        activeFilter = ""
        renderSortFilter()
        load(reset = true)
    }

    private fun cacheKey(sourceId: String, requestArgs: JSONObject): String = buildString {
        append(sourceId)
        val keys = ArrayList<String>()
        val iterator = requestArgs.keys()
        while (iterator.hasNext()) keys.add(iterator.next())
        keys.sort()
        for (key in keys) {
            append('\u001f')
            append(key)
            append('=')
            append(requestArgs.optString(key))
        }
    }

    private fun load(reset: Boolean, more: Boolean = false, pageCursor: String? = null) {
        if (loading) return
        if (!more && !reset) return
        if (more && nextCursor.isEmpty()) return
        val requestArgs = JSONObject(args.toString())
        requestArgs.put("cursor", pageCursor ?: if (more) nextCursor else "")
        val source = container.sources.active.value
        if (source == null) {
            statusView.text = "当前没有可用源"
            loading = false
            loadingBar.visibility = View.GONE
            return
        }
        val key = cacheKey(source.record?.id.orEmpty(), requestArgs)
        if (!more) {
            val cached = V2PageCache.get(key)
            if (cached != null) {
                loading = false
                loadEpoch += 1
                nextCursor = ""
                applyPage(cached, more = false)
                return
            }
        }
        loading = true
        if (reset) {
            loadEpoch += 1
            nextCursor = ""
            pageAdapter.submitList(emptyList())
            pageAdapter.dataItems = emptyList()
            statusView.visibility = View.VISIBLE
            statusView.text = "正在加载…"
            loadingBar.visibility = View.VISIBLE
        }
        val epoch = loadEpoch
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { source.uiPage(requestArgs) }
            }
            if (epoch != loadEpoch) {
                if (!more) loading = false
                return@launch
            }
            result.onSuccess { json ->
                if (!more) V2PageCache.put(key, json)
                applyPage(json, more)
            }
                .onFailure { error ->
                    loading = false
                    loadingBar.visibility = View.GONE
                    if (more) {
                        statusView.visibility = View.VISIBLE
                        statusView.text = "加载更多失败：${error.message ?: error}"
                    } else {
                        statusView.visibility = View.VISIBLE
                        statusView.text = error.message ?: "加载失败"
                    }
                }
        }
    }

    private fun applyPage(json: JSONObject, more: Boolean) {
        loading = false
        if (::loadingBar.isInitialized) loadingBar.visibility = View.GONE
        val optionList: (String) -> List<Pair<String, String>> = { key ->
            val list = ArrayList<Pair<String, String>>()
            json.optJSONArray(key)?.let { array ->
                for (index in 0 until array.length()) {
                    val option = array.optJSONObject(index) ?: continue
                    val id = option.optString("id")
                    val label = option.optString("title").trim()
                    if (label.isNotEmpty()) list.add(id to label)
                }
            }
            list
        }
        sorts = optionList("sorts")
        filters = optionList("filters")
        val parsedGroups = ArrayList<V2FilterGroup>()
        json.optJSONArray("filter_groups")?.let { array ->
            for (index in 0 until array.length()) {
                val group = array.optJSONObject(index) ?: continue
                val key = group.optString("key").trim()
                val title = group.optString("title").trim()
                if (key.isEmpty() || title.isEmpty()) continue
                val options = ArrayList<Pair<String, String>>()
                group.optJSONArray("options")?.let { optArray ->
                    for (oi in 0 until optArray.length()) {
                        val option = optArray.optJSONObject(oi) ?: continue
                        val id = option.optString("id")
                        val label = option.optString("title").trim()
                        if (label.isNotEmpty()) options.add(id to label)
                    }
                }
                if (options.isNotEmpty()) {
                    parsedGroups.add(V2FilterGroup(key, title, group.optString("active"), options))
                }
            }
        }
        filterGroups = parsedGroups
        if (parsedGroups.isEmpty()) groupFiltersExpanded = false
        activeSort = json.optString("active_sort")
        activeFilter = json.optString("active_filter")
        page = json.optInt("page", 1).coerceAtLeast(1)
        totalPages = json.optInt("total_pages", page).coerceAtLeast(page).coerceAtLeast(1)
        renderSortFilter()
        if (!more) {
            val title = json.optString("title")
            if (title.isNotBlank()) titleView.text = title
            val parsedTabs = ArrayList<Pair<String, String>>()
            val tabArray = json.optJSONArray("tabs")
            if (tabArray != null) {
                for (index in 0 until tabArray.length()) {
                    val tab = tabArray.optJSONObject(index) ?: continue
                    val id = tab.optString("id").trim()
                    if (id.isEmpty()) continue
                    parsedTabs.add(id to tab.optString("title").trim())
                }
            }
            if (parsedTabs.isNotEmpty()) tabs = parsedTabs
            activeTab = json.optString("active_tab").ifBlank { activeTab }
            layout = json.optString("layout").ifBlank { "grid" }
            renderTabs()
            val columns = if (layout == "data") {
                ((resources.displayMetrics.widthPixels / Ui.dp(this, 138)).coerceAtLeast(2))
            } else {
                ((resources.displayMetrics.widthPixels / Ui.dp(this, 230)).coerceAtLeast(2))
            }
            recycler.layoutManager = GridLayoutManager(this, columns)
            pageAdapter.layout = layout
        }
        val next = json.optString("next_cursor")
        nextCursor = if (json.optBoolean("has_more", false) && next.isNotBlank() && next != args.optString("cursor")) next else ""
        if (!more && !json.has("active_tab")) activeTab = args.optString("tab")
        if (layout == "data") {
            val list = ArrayList<V2DataItem>()
            json.optJSONArray("items")?.let { array ->
                for (index in 0 until array.length()) {
                    val entry = array.optJSONObject(index) ?: continue
                    list.add(
                        V2DataItem(
                            title = entry.optString("title"),
                            image = entry.optString("image"),
                            subtitle = entry.optString("subtitle"),
                            badge = entry.optString("badge"),
                            badgeColor = entry.optString("badge_color"),
                            target = entry.optJSONObject("target"),
                        ),
                    )
                }
            }
            pageAdapter.dataItems = if (more) pageAdapter.dataItems + list else list
            pageAdapter.submitList(emptyList())
        } else {
            val list = ArrayList<Item>()
            json.optJSONArray("items")?.let { array ->
                for (index in 0 until array.length()) {
                    val entry = array.optJSONObject(index) ?: continue
                    val item = Item.from(entry)
                    if (item.id.isNotBlank()) list.add(item)
                }
            }
            if (more) {
                val merged = LinkedHashMap<String, Item>()
                pageAdapter.currentItems.forEach { merged[it.id] = it }
                list.forEach { merged[it.id] = it }
                pageAdapter.submitList(merged.values.toList())
            } else {
                pageAdapter.submitList(list)
            }
        }
        val total = if (layout == "data") pageAdapter.dataItems.size else pageAdapter.itemCount
        if (total == 0) {
            statusView.visibility = View.VISIBLE
            statusView.text = json.optString("empty_text").ifBlank { if (layout == "data") "暂无数据" else "暂无内容" }
        } else {
            statusView.visibility = View.GONE
        }
        pageAdapter.notifyDataSetChanged()
        if (!more) recycler.scrollToPosition(0)
        renderPager()
    }

    private fun renderSortFilter() {
        val palette = Tokens.palette(this)
        fun fill(row: LinearLayout, scroll: HorizontalScrollView, label: String, options: List<Pair<String, String>>, active: String, apply: (String) -> Unit) {
            row.removeAllViews()
            if (options.size <= 1) {
                scroll.visibility = View.GONE
                return
            }
            scroll.visibility = View.VISIBLE
            row.addView(Ui.text(this, label, 11.5f, palette.textFaint, maxLines = 1).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = Ui.dp(this@V2PageActivity, 32)
                minWidth = Ui.dp(this@V2PageActivity, 38)
                setPadding(0, 0, Ui.dp(this@V2PageActivity, 4), 0)
            })
            options.forEach { (id, title) ->
                val selected = id == active
                val chip = Ui.text(this, title, 12.5f, if (selected) palette.white else palette.textDim, maxLines = 1).apply {
                    isFocusable = true
                    gravity = Gravity.CENTER
                    minimumHeight = Ui.dp(this@V2PageActivity, 32)
                    setPadding(Ui.dp(this@V2PageActivity, 12), 0, Ui.dp(this@V2PageActivity, 12), 0)
                    background = Ui.rounded(this@V2PageActivity, if (selected) palette.accent else palette.surface2, 16f)
                    setOnClickListener {
                        if (!selected && !loading) {
                            apply(id)
                            load(reset = true)
                        }
                    }
                    FocusHelper.attach(this, 1.05f)
                }
                row.addView(chip, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    marginEnd = Ui.dp(this@V2PageActivity, 6)
                })
            }
        }
        fill(sortRow, sortScroll, "排序", sorts, activeSort) { value ->
            args.put("sort", value)
            activeSort = value
            renderSortFilter()
        }
        fill(filterRow, filterScroll, "筛选", filters, activeFilter) { value ->
            args.put("filter", value)
            activeFilter = value
            renderSortFilter()
        }
        renderFilterGroups()
    }

    private fun renderFilterGroups() {
        filterToggleRow.removeAllViews()
        filterPanel.removeAllViews()
        if (filterGroups.isEmpty()) {
            filterToggleScroll.visibility = View.GONE
            filterPanel.visibility = View.GONE
            return
        }
        val palette = Tokens.palette(this)
        filterToggleScroll.visibility = View.VISIBLE
        fun chip(label: String, selected: Boolean, click: () -> Unit): TextView =
            Ui.text(this, label, 12.5f, if (selected) palette.white else palette.textDim, maxLines = 1).apply {
                isFocusable = true
                gravity = Gravity.CENTER
                minimumHeight = Ui.dp(this@V2PageActivity, 32)
                setPadding(Ui.dp(this@V2PageActivity, 12), 0, Ui.dp(this@V2PageActivity, 12), 0)
                background = Ui.rounded(this@V2PageActivity, if (selected) palette.accent else palette.surface2, 16f)
                setOnClickListener { if (!loading) click() }
                FocusHelper.attach(this, 1.05f)
            }
        filterToggleRow.addView(Ui.text(this, "属性", 11.5f, palette.textFaint, maxLines = 1).apply {
            gravity = Gravity.CENTER_VERTICAL
            minWidth = Ui.dp(this@V2PageActivity, 38)
            minimumHeight = Ui.dp(this@V2PageActivity, 32)
            setPadding(0, 0, Ui.dp(this@V2PageActivity, 4), 0)
        })
        val activeCount = filterGroups.count { it.active.isNotEmpty() }
        val toggleLabel = buildString {
            append(if (groupFiltersExpanded) "收起筛选" else "更多筛选")
            if (activeCount > 0) append(" · $activeCount")
        }
        filterToggleRow.addView(chip(toggleLabel, groupFiltersExpanded) {
            groupFiltersExpanded = !groupFiltersExpanded
            renderFilterGroups()
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            marginEnd = Ui.dp(this@V2PageActivity, 6)
        })
        if (activeCount > 0) {
            filterToggleRow.addView(chip("清除筛选", false) {
                for (group in filterGroups) args.remove(group.key)
                filterGroups = filterGroups.map { it.copy(active = "") }
                renderFilterGroups()
                load(reset = true)
            })
        }
        filterPanel.visibility = if (groupFiltersExpanded) View.VISIBLE else View.GONE
        if (!groupFiltersExpanded) return
        for (group in filterGroups) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(Ui.text(this, group.title, 11.5f, palette.textFaint, maxLines = 1).apply {
                gravity = Gravity.CENTER_VERTICAL
                minWidth = Ui.dp(this@V2PageActivity, 64)
                minimumHeight = Ui.dp(this@V2PageActivity, 32)
            })
            val scroll = HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                clipToPadding = false
            }
            val optionsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            for ((id, title) in group.options) {
                val selected = id == group.active
                val optionChip = chip(title, selected) {
                    if (selected) return@chip
                    if (id.isEmpty()) args.remove(group.key) else args.put(group.key, id)
                    filterGroups = filterGroups.map {
                        if (it.key == group.key) it.copy(active = id) else it
                    }
                    renderFilterGroups()
                    load(reset = true)
                }
                optionsRow.addView(optionChip, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    marginEnd = Ui.dp(this@V2PageActivity, 6)
                })
            }
            scroll.addView(optionsRow, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            row.addView(scroll, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            filterPanel.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = Ui.dp(this@V2PageActivity, 4)
                bottomMargin = Ui.dp(this@V2PageActivity, 4)
            })
        }
    }

    private fun renderPager() {
        pagerBar.removeAllViews()
        val palette = Tokens.palette(this)
        if (!usePages()) {
            if (totalPages > 1 || nextCursor.isNotEmpty()) {
                pagerScroll.visibility = View.VISIBLE
                val moreAvailable = nextCursor.isNotEmpty() || page < totalPages
                pagerBar.addView(Ui.text(this, if (moreAvailable) "继续下滑自动加载更多" else "已加载全部", 11.5f, palette.textFaint, maxLines = 1).apply {
                    gravity = Gravity.CENTER
                    setPadding(Ui.dp(this@V2PageActivity, 12), Ui.dp(this@V2PageActivity, 6), Ui.dp(this@V2PageActivity, 12), Ui.dp(this@V2PageActivity, 6))
                })
            } else {
                pagerScroll.visibility = View.GONE
            }
            return
        }
        if (totalPages <= 1) {
            pagerScroll.visibility = View.GONE
            return
        }
        pagerScroll.visibility = View.VISIBLE
        pagerBar.minimumWidth = (resources.displayMetrics.widthPixels - 2 * Ui.dp(this@V2PageActivity, 16)).coerceAtLeast(0)
        pagerBar.gravity = Gravity.CENTER
        fun pill(label: String, selected: Boolean, enabled: Boolean, click: () -> Unit): TextView =
            Ui.text(this, label, 12.5f, if (selected) palette.white else if (enabled) palette.textDim else palette.textFaint, maxLines = 1).apply {
                isFocusable = enabled
                gravity = Gravity.CENTER
                minimumHeight = Ui.dp(this@V2PageActivity, 32)
                setPadding(Ui.dp(this@V2PageActivity, 11), 0, Ui.dp(this@V2PageActivity, 11), 0)
                background = Ui.rounded(this@V2PageActivity, if (selected) palette.accent else palette.surface2, 16f)
                if (enabled) {
                    setOnClickListener { if (!loading) click() }
                    FocusHelper.attach(this, 1.05f)
                }
            }
        pagerBar.addView(pill("‹ 上一页", false, page > 1) {
            load(reset = true, pageCursor = (page - 1).toString())
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = Ui.dp(this@V2PageActivity, 6) })
        val numbers = ArrayList<Int>()
        numbers.add(1)
        val lo = maxOf(2, page - 2)
        val hi = minOf(totalPages - 1, page + 2)
        if (lo <= hi) for (value in lo..hi) numbers.add(value)
        numbers.add(totalPages)
        val unique = numbers.distinct().sorted()
        var last = 0
        for (value in unique) {
            if (last > 0 && value > last + 1) {
                pagerBar.addView(Ui.text(this, "…", 12f, palette.textFaint, maxLines = 1).apply {
                    setPadding(Ui.dp(this@V2PageActivity, 4), 0, Ui.dp(this@V2PageActivity, 4), 0)
                })
            }
            val selected = value == page
            val chip = pill(value.toString(), selected, !selected) {
                load(reset = true, pageCursor = value.toString())
            }
            pagerBar.addView(chip, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                marginEnd = Ui.dp(this@V2PageActivity, 5)
            })
            last = value
        }
        pagerBar.addView(pill("下一页 ›", false, page < totalPages) {
            load(reset = true, pageCursor = (page + 1).toString())
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        pagerBar.addView(Ui.text(this, "第 $page / $totalPages 页", 11.5f, palette.textFaint, maxLines = 1).apply {
            gravity = Gravity.CENTER
            minimumHeight = Ui.dp(this@V2PageActivity, 32)
            setPadding(Ui.dp(this@V2PageActivity, 10), 0, Ui.dp(this@V2PageActivity, 6), 0)
        })
        pagerBar.addView(Ui.text(this, "跳至", 11.5f, palette.textDim, maxLines = 1).apply {
            gravity = Gravity.CENTER
            minimumHeight = Ui.dp(this@V2PageActivity, 32)
            setPadding(Ui.dp(this@V2PageActivity, 2), 0, Ui.dp(this@V2PageActivity, 4), 0)
        })
        val jumpEdit = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine(true)
            textSize = 13f
            setTextColor(palette.text)
            setHintTextColor(palette.textFaint)
            gravity = Gravity.CENTER
            setPadding(Ui.dp(this@V2PageActivity, 6), 0, Ui.dp(this@V2PageActivity, 6), 0)
            background = Ui.rounded(this@V2PageActivity, palette.surface2, 16f)
            setImeOptions(EditorInfo.IME_ACTION_DONE)
        }
        fun doJump() {
            val number = jumpEdit.text.toString().trim().toIntOrNull()
            if (number == null || number < 1) {
                FpToast.show(this@V2PageActivity, "请输入 1-$totalPages 的页码")
                return
            }
            val target = number.coerceIn(1, totalPages)
            if (target != page) {
                page = target
                renderPager()
                load(reset = true, pageCursor = target.toString())
            }
        }
        jumpEdit.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_NULL) {
                doJump()
                true
            } else false
        }
        TvQrInput.adapt(this, jumpEdit, "跳转页码", maxLength = 6, onReceived = { doJump() })
        pagerBar.addView(jumpEdit, LinearLayout.LayoutParams(Ui.dp(this@V2PageActivity, 56), Ui.dp(this@V2PageActivity, 32)))
        pagerBar.addView(Ui.text(this, "页", 11.5f, palette.textDim, maxLines = 1).apply {
            gravity = Gravity.CENTER
            minimumHeight = Ui.dp(this@V2PageActivity, 32)
            setPadding(Ui.dp(this@V2PageActivity, 4), 0, Ui.dp(this@V2PageActivity, 6), 0)
        })
        pagerBar.addView(pill("跳转", false, true) { doJump() })
    }

    private fun renderTabs() {
        tabsRow.removeAllViews()
        if (tabs.size <= 1) {
            tabsScroll.visibility = View.GONE
            return
        }
        tabsScroll.visibility = View.VISIBLE
        val palette = Tokens.palette(this)
        tabs.forEach { (id, title) ->
            val active = id == activeTab
            val chip = Ui.text(this, title.ifBlank { id }, 12.5f, if (active) palette.white else palette.textDim, maxLines = 1).apply {
                isFocusable = true
                gravity = Gravity.CENTER
                minWidth = Ui.dp(this@V2PageActivity, 48)
                minimumHeight = Ui.dp(this@V2PageActivity, 32)
                setPadding(Ui.dp(this@V2PageActivity, 14), 0, Ui.dp(this@V2PageActivity, 14), 0)
                background = Ui.rounded(
                    this@V2PageActivity,
                    if (active) palette.accent else palette.surface2,
                    16f,
                )
                setOnClickListener {
                    if (!active && !loading) {
                        activeTab = id
                        args.put("tab", id)
                        args.put("sort", "")
                        args.put("filter", "")
                        for (key in listOf("height", "cup", "age", "debut")) args.remove(key)
                        sorts = emptyList()
                        this@V2PageActivity.filters = emptyList()
                        filterGroups = emptyList()
                        groupFiltersExpanded = false
                        activeSort = ""
                        activeFilter = ""
                        renderTabs()
                        renderSortFilter()
                        load(reset = true)
                    }
                }
                FocusHelper.attach(this, 1.05f)
            }
            tabsRow.addView(chip, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                marginEnd = Ui.dp(this@V2PageActivity, 8)
            })
        }
    }

    private fun openTarget(target: JSONObject?) {
        if (target == null) return
        when (target.optString("kind")) {
            "item" -> {
                val id = target.optString("id").trim()
                if (id.isNotEmpty()) Router.openDetail(this, id)
            }
            "page" -> {
                val page = target.optString("page").trim()
                if (page.isNotEmpty()) {
                    val pageArgs = target.optJSONObject("args") ?: JSONObject()
                    Router.openV2Page(this, page, pageArgs, target.optString("title"))
                }
            }
            "search" -> {
                val query = target.optString("q").trim()
                if (query.isNotEmpty()) Router.openSearch(this, query)
            }
        }
    }
}

private data class V2FilterGroup(
    val key: String,
    val title: String,
    val active: String,
    val options: List<Pair<String, String>>,
)

private data class V2DataItem(
    val title: String,
    val image: String,
    val subtitle: String,
    val badge: String,
    val badgeColor: String,
    val target: JSONObject?,
)

private class PageAdapter(
    var display: UiDisplay,
    private val onOpen: (Item) -> Unit,
    private val onTarget: (JSONObject?) -> Unit,
) : ListAdapter<Item, RecyclerView.ViewHolder>(ITEM_DIFF) {
    var layout: String = "grid"
    var dataItems: List<V2DataItem> = emptyList()
    private var playingId = ""
    private var playingVideo: VideoView? = null
    private var playingLoading: ProgressBar? = null
    private var playingHint: TextView? = null

    val currentItems: List<Item> get() = currentList

    fun stopPreview() {
        playingVideo?.stopPlayback()
        playingVideo?.visibility = View.GONE
        playingLoading?.visibility = View.GONE
        playingHint?.visibility = View.GONE
        playingVideo = null
        playingLoading = null
        playingHint = null
        playingId = ""
    }

    override fun getItemCount(): Int = if (layout == "data") dataItems.size else currentList.size

    override fun getItemViewType(position: Int): Int = if (layout == "data") 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val context = parent.context
        return if (viewType == 1) {
            val palette = Tokens.palette(context)
            val root = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                isFocusable = true
                isClickable = true
                setPadding(Ui.dp(context, 6), Ui.dp(context, 8), Ui.dp(context, 6), Ui.dp(context, 10))
                layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            }
            val avatar = FpCover(context, 34f).apply {
                layoutParams = LinearLayout.LayoutParams(Ui.dp(context, 64), Ui.dp(context, 64))
            }
            val title = Ui.text(context, "", 13.5f, palette.text, bold = true, maxLines = 1).apply {
                gravity = Gravity.CENTER
                setPadding(0, Ui.dp(context, 6), 0, 0)
            }
            val subtitle = Ui.text(context, "", 11f, palette.textFaint, maxLines = 2).apply {
                gravity = Gravity.CENTER
                setPadding(0, Ui.dp(context, 2), 0, 0)
            }
            val badge = Ui.text(context, "", 10.5f, Color.WHITE, maxLines = 1).apply {
                setPadding(Ui.dp(context, 8), Ui.dp(context, 2), Ui.dp(context, 8), Ui.dp(context, 2))
                visibility = View.GONE
            }
            root.addView(avatar)
            root.addView(title, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            root.addView(subtitle, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            root.addView(badge, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                topMargin = Ui.dp(context, 4)
            })
            FocusHelper.attach(root, 1.04f)
            DataHolder(root, avatar, title, subtitle, badge)
        } else {
            val palette = Tokens.palette(context)
            val root = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                isFocusable = true
                isClickable = true
                setPadding(Ui.dp(context, 5), Ui.dp(context, 5), Ui.dp(context, 5), Ui.dp(context, 8))
                layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            }
            val coverWrap = AspectRatioLayout(context, 9f / 16f).apply {
                background = Ui.rounded(context, palette.surface2, 10f)
                clipToOutline = true
            }
            val cover = FpCover(context, 0f).apply { clipToOutline = false }
            coverWrap.addView(cover, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            val badgeRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.BOTTOM
                setPadding(0, 0, 0, 0)
            }
            coverWrap.addView(badgeRow, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
                leftMargin = Ui.dp(context, 7)
                bottomMargin = Ui.dp(context, 7)
            })
            val duration = Ui.text(context, "", 11f, Color.WHITE, maxLines = 1).apply {
                background = Ui.rounded(context, 0xB8111318.toInt(), 4f)
                setPadding(Ui.dp(context, 6), Ui.dp(context, 2), Ui.dp(context, 6), Ui.dp(context, 2))
                visibility = View.GONE
            }
            coverWrap.addView(duration, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
                rightMargin = Ui.dp(context, 7)
                bottomMargin = Ui.dp(context, 7)
            })
            val video = VideoView(context).apply {
                visibility = View.GONE
                isClickable = false
                isFocusable = false
            }
            coverWrap.addView(video, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            val previewLoading = ProgressBar(context).apply {
                isIndeterminate = true
                indeterminateTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
                visibility = View.GONE
            }
            coverWrap.addView(previewLoading, FrameLayout.LayoutParams(Ui.dp(context, 30), Ui.dp(context, 30), Gravity.CENTER))
            val previewHint = Ui.text(context, "预览加载中…", 10.5f, Color.WHITE, maxLines = 1).apply {
                gravity = Gravity.CENTER
                background = Ui.rounded(context, 0xA60B0F17.toInt(), 5f)
                setPadding(Ui.dp(context, 8), Ui.dp(context, 3), Ui.dp(context, 8), Ui.dp(context, 3))
                visibility = View.GONE
            }
            coverWrap.addView(previewHint, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER).apply {
                topMargin = Ui.dp(context, 46)
            })
            val title = Ui.text(context, "", 13.5f, palette.text, bold = true, maxLines = 2).apply {
                setLineSpacing(Ui.dp(context, 1).toFloat(), 1.05f)
            }
            root.addView(coverWrap, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            root.addView(title, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = Ui.dp(context, 7)
            })
            FocusHelper.attach(root, 1.03f)
            VideoHolder(root, cover, coverWrap, badgeRow, duration, video, title, previewLoading, previewHint)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val context = holder.itemView.context
        when (holder) {
            is DataHolder -> {
                val entry = dataItems[position]
                holder.avatar.loadCover(entry.image)
                holder.title.text = entry.title
                val sub = entry.subtitle.ifBlank { entry.badge }
                holder.subtitle.text = sub
                holder.subtitle.visibility = if (sub.isBlank()) View.GONE else View.VISIBLE
                holder.badge.visibility = if (entry.badge.isBlank()) View.GONE else View.VISIBLE
                holder.badge.text = entry.badge
                if (entry.badge.isNotBlank()) {
                    val bg = parseColor(entry.badgeColor, Tokens.palette(context).accent)
                    holder.badge.background = Ui.rounded(context, bg, 5f)
                }
                holder.root.setOnClickListener { onTarget(entry.target) }
            }
            is VideoHolder -> {
                val item = getItem(position)
                holder.cover.loadCover(item.cover)
                holder.title.text = item.title
                holder.badgeRow.removeAllViews()
                if (display.showBadges) {
                    item.badges.take(3).forEach { label ->
                        val style: BadgeStyle? = display.badgeStyles[label]
                        val bg = parseColor(style?.bg, defaultBadgeColor(label))
                        val fg = parseColor(style?.fg, Color.WHITE)
                        val badge = Ui.text(context, label, 10f, fg, maxLines = 1).apply {
                            background = Ui.rounded(context, bg, 4f)
                            setPadding(Ui.dp(context, 6), Ui.dp(context, 2), Ui.dp(context, 6), Ui.dp(context, 2))
                        }
                        holder.badgeRow.addView(badge, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                            marginEnd = Ui.dp(context, 4)
                        })
                    }
                }
                holder.badgeRow.visibility = if (holder.badgeRow.childCount > 0) View.VISIBLE else View.GONE
                val seconds = item.durationSec()
                holder.duration.visibility = if (display.showDuration && seconds > 0) View.VISIBLE else View.GONE
                holder.duration.text = formatDuration(seconds)
                val previewPlaying = playingId == item.id
                holder.video.visibility = if (previewPlaying) View.VISIBLE else View.GONE
                holder.previewLoading.visibility = if (previewPlaying && playingLoading === holder.previewLoading) View.VISIBLE else View.GONE
                holder.previewHint.visibility = if (previewPlaying && playingLoading === holder.previewLoading) View.VISIBLE else View.GONE
                holder.root.setOnClickListener {
                    val preview = item.previewUrl()
                    if (preview.isNotBlank() && playingId == item.id) {
                        stopPreview()
                        onOpen(item)
                    } else if (preview.isNotBlank()) {
                        stopPreview()
                        playingId = item.id
                        playingVideo = holder.video
                        playingLoading = holder.previewLoading
                        playingHint = holder.previewHint
                        holder.video.visibility = View.VISIBLE
                        holder.previewLoading.visibility = View.VISIBLE
                        holder.previewHint.visibility = View.VISIBLE
                        holder.video.setOnPreparedListener { mp ->
                            mp.setVolume(0f, 0f)
                            mp.isLooping = true
                            mp.start()
                            holder.previewLoading.visibility = View.GONE
                            holder.previewHint.visibility = View.GONE
                        }
                        holder.video.setOnErrorListener { _, _, _ ->
                            stopPreview()
                            onOpen(item)
                            true
                        }
                        holder.video.setVideoURI(Uri.parse(preview), cn.freeplayer.mini.core.player.MediaRequestPolicy.headersFor(preview))
                    } else {
                        onOpen(item)
                    }
                }
            }
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is VideoHolder && playingVideo === holder.video) stopPreview()
        super.onViewRecycled(holder)
    }

    class VideoHolder(
        val root: LinearLayout,
        val cover: FpCover,
        val coverWrap: AspectRatioLayout,
        val badgeRow: LinearLayout,
        val duration: TextView,
        val video: VideoView,
        val title: TextView,
        val previewLoading: ProgressBar,
        val previewHint: TextView,
    ) : RecyclerView.ViewHolder(root)

    class DataHolder(
        val root: LinearLayout,
        val avatar: FpCover,
        val title: TextView,
        val subtitle: TextView,
        val badge: TextView,
    ) : RecyclerView.ViewHolder(root)

    companion object {
        private val ITEM_DIFF = object : DiffUtil.ItemCallback<Item>() {
            override fun areItemsTheSame(oldItem: Item, newItem: Item): Boolean = oldItem.id == newItem.id
            override fun areContentsTheSame(oldItem: Item, newItem: Item): Boolean =
                oldItem.id == newItem.id && oldItem.title == newItem.title &&
                    oldItem.cover == newItem.cover &&
                    oldItem.badges.size == newItem.badges.size &&
                    oldItem.badges.indices.all { oldItem.badges[it] == newItem.badges[it] }
        }

        private fun parseColor(value: String?, fallback: Int): Int =
            runCatching { Color.parseColor(value?.trim()) }.getOrDefault(fallback)

        private fun defaultBadgeColor(label: String): Int = when {
            label.contains("中文字幕") || label.contains("英文字幕") -> 0xFFB91C1C.toInt()
            label.contains("无码") -> 0xFF1D4ED8.toInt()
            else -> 0xFF334155.toInt()
        }

        private fun formatDuration(seconds: Int): String {
            val s = seconds.coerceAtLeast(0)
            val h = s / 3600
            val m = (s % 3600) / 60
            val sec = s % 60
            return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, sec)
            else String.format(Locale.ROOT, "%d:%02d", m, sec)
        }
    }
}


/** In-memory page result cache shared across page activities for the current process. */
private object V2PageCache {
    private val entries = LinkedHashMap<String, String>()

    @Synchronized
    fun get(key: String): JSONObject? =
        entries[key]?.let { raw -> runCatching { JSONObject(raw) }.getOrNull() }

    @Synchronized
    fun put(key: String, json: JSONObject) {
        entries[key] = json.toString()
        while (entries.size > 24) {
            val oldest = entries.keys.firstOrNull() ?: break
            entries.remove(oldest)
        }
    }
}

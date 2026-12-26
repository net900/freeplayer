package cn.freeplayer.mini.core.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import cn.freeplayer.mini.MainActivity
import cn.freeplayer.mini.MiniApp
import cn.freeplayer.mini.core.download.OfflineItem
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.feature.detail.DetailActivity
import cn.freeplayer.mini.feature.discover.CalendarActivity
import cn.freeplayer.mini.feature.download.DownloadsActivity
import cn.freeplayer.mini.feature.discover.ListActivity
import cn.freeplayer.mini.feature.home.TvFeedActivity
import cn.freeplayer.mini.feature.login.LoginActivity
import cn.freeplayer.mini.feature.page.V2PageActivity
import cn.freeplayer.mini.feature.person.PersonActivity
import cn.freeplayer.mini.feature.player.PlayerActivity
import cn.freeplayer.mini.feature.search.SearchActivity
import cn.freeplayer.mini.feature.settings.AboutActivity
import cn.freeplayer.mini.feature.settings.DanmakuSettingsActivity
import cn.freeplayer.mini.feature.settings.FeedbackActivity
import cn.freeplayer.mini.feature.settings.SettingsActivity
import cn.freeplayer.mini.feature.settings.UpdateActivity
import cn.freeplayer.mini.feature.sources.AddSourceActivity
import cn.freeplayer.mini.feature.sources.SourcesActivity

/** Typed navigation. Extras are small keys; lists are re-fetched by the target. */
object Router {

    const val EXTRA_SOURCE_ID = "source_id"
    const val EXTRA_ITEM_ID = "item_id"
    const val EXTRA_TITLE = "title"
    const val EXTRA_COVER = "cover"
    const val EXTRA_ITEM_JSON = "item_json"
    const val EXTRA_ALBUM_ID = "album_id"
    const val EXTRA_CONTENT_TYPE = "content_type"
    const val EXTRA_EPISODE_ID = "episode_id"
    const val EXTRA_EPISODE_INDEX = "episode_index"
    const val EXTRA_POSITION_MS = "position_ms"
    const val EXTRA_DOWNLOAD_ID = "download_id"
    const val EXTRA_MODE = "mode"
    const val EXTRA_TYPE = "type"
    const val EXTRA_TAG = "tag"
    const val EXTRA_QUERY = "query"
    const val EXTRA_METHOD = "login_method"
    const val EXTRA_PICK_SOURCE = "pick_source"
    const val EXTRA_OPEN_HOME = "open_home"
    const val EXTRA_PAGE = "v2_page"
    const val EXTRA_ARGS_JSON = "v2_page_args"

    const val MODE_RANK = "rank"
    const val MODE_NEW = "new"
    const val MODE_CATEGORY = "category"

    fun activeSourceId(context: Context): String =
        MiniApp.container(context.applicationContext as android.app.Application)
            .sources.activeRecord.value?.id.orEmpty()

    fun openDetail(context: Context, itemId: String, title: String = "", cover: String = "", sourceId: String = activeSourceId(context)) {
        if (itemId.isEmpty()) return
        val intent = Intent(context, DetailActivity::class.java).apply {
            putExtra(EXTRA_SOURCE_ID, sourceId)
            putExtra(EXTRA_ITEM_ID, itemId)
            putExtra(EXTRA_TITLE, title)
            putExtra(EXTRA_COVER, cover)
        }
        start(context, intent)
    }

    /**
     * Pass the feed/list item itself so DetailActivity still has title, cover,
     * description and the source-specific `extra.vid` if the detail endpoint
     * rejects a recommendation id (known with some Hongguo cores).
     */
    fun openDetail(context: Context, item: Item, sourceId: String = activeSourceId(context)) {
        if (item.id.isEmpty()) return
        if (item.type == "actor") {
            openPerson(context, item.id, item.title, item.cover)
            return
        }
        val intent = Intent(context, DetailActivity::class.java).apply {
            putExtra(EXTRA_SOURCE_ID, sourceId)
            putExtra(EXTRA_ITEM_ID, item.id)
            putExtra(EXTRA_TITLE, item.title)
            putExtra(EXTRA_COVER, item.cover)
            putExtra(EXTRA_ITEM_JSON, item.toJson().toString())
        }
        start(context, intent)
    }

    fun openPerson(context: Context, userId: String = "", name: String = "", avatar: String = "") {
        if (userId.isBlank() && name.isBlank()) return
        start(
            context,
            Intent(context, PersonActivity::class.java)
                .putExtra(EXTRA_ITEM_ID, userId)
                .putExtra(EXTRA_TITLE, name)
                .putExtra(EXTRA_COVER, avatar),
        )
    }

    @JvmOverloads
    fun openPlayer(
        context: Context,
        itemId: String,
        episodeId: String,
        episodeIndex: Int = 0,
        title: String = "",
        cover: String = "",
        sourceId: String = activeSourceId(context),
        positionMs: Long = 0,
        albumId: String = "",
        contentType: String = "",
    ) {
        val intent = Intent(context, PlayerActivity::class.java).apply {
            putExtra(EXTRA_SOURCE_ID, sourceId)
            putExtra(EXTRA_ITEM_ID, itemId)
            putExtra(EXTRA_EPISODE_ID, episodeId)
            putExtra(EXTRA_EPISODE_INDEX, episodeIndex)
            putExtra(EXTRA_TITLE, title)
            putExtra(EXTRA_COVER, cover)
            putExtra(EXTRA_POSITION_MS, positionMs)
            if (albumId.isNotBlank()) putExtra(EXTRA_ALBUM_ID, albumId)
            if (contentType.isNotBlank()) putExtra(EXTRA_CONTENT_TYPE, contentType)
        }
        start(context, intent)
    }

    /** Open a completed offline episode without resolving its source URL again. */
    fun openOfflinePlayer(context: Context, item: OfflineItem, positionMs: Long = 0) {
        val intent = Intent(context, PlayerActivity::class.java).apply {
            putExtra(EXTRA_DOWNLOAD_ID, item.id)
            putExtra(EXTRA_SOURCE_ID, item.meta.sourceId)
            putExtra(EXTRA_ITEM_ID, item.meta.itemId)
            putExtra(EXTRA_EPISODE_ID, item.meta.episodeId)
            putExtra(EXTRA_EPISODE_INDEX, item.meta.episodeIndex)
            putExtra(EXTRA_TITLE, item.meta.seriesTitle)
            putExtra(EXTRA_COVER, item.meta.cover)
            putExtra(EXTRA_POSITION_MS, positionMs)
        }
        start(context, intent)
    }

    fun openDownloads(context: Context) {
        start(context, Intent(context, DownloadsActivity::class.java))
    }

    fun openSearch(context: Context, query: String = "") {
        start(context, Intent(context, SearchActivity::class.java).putExtra(EXTRA_QUERY, query))
    }

    fun openV2Page(
        context: Context,
        page: String,
        args: org.json.JSONObject = org.json.JSONObject(),
        title: String = "",
    ) {
        if (page.isBlank()) return
        val copy = org.json.JSONObject(args.toString())
        if (!copy.has("page")) copy.put("page", page)
        val intent = Intent(context, V2PageActivity::class.java).apply {
            putExtra(EXTRA_PAGE, page)
            putExtra(EXTRA_TITLE, title.ifBlank { copy.optString("title") })
            putExtra(EXTRA_ARGS_JSON, copy.toString())
        }
        start(context, intent)
    }

    /** Native pages used by legacy V1 manifests (`ui_manifest`) stay native. */
    private fun openLegacyPage(context: Context, page: String, args: org.json.JSONObject, title: String): Boolean {
        return when (page) {
            "list.category" -> {
                val tag = args.optString("tags").ifBlank { args.optString("tag") }
                openCategory(context, title.ifBlank { "分类" }, tag)
                true
            }
            "list.rank" -> {
                val type = args.optString("type").ifBlank { args.optString("rank") }
                openRank(context, title.ifBlank { "排行榜" }, type)
                true
            }
            "list.new" -> {
                openNew(context, title.ifBlank { "新上架" })
                true
            }
            "list.search" -> {
                openSearch(context, args.optString("q").ifBlank { args.optString("query") })
                true
            }
            else -> false
        }
    }

    /** Opens a JS-defined page from a source navigation item. */
    fun openV2PageFromNav(context: Context, item: cn.freeplayer.mini.core.model.NavItem) {
        val navParams = org.json.JSONObject()
        item.params.forEach { (key, value) -> navParams.put(key, value) }
        if (openLegacyPage(context, item.page, navParams, item.title)) return
        val page = if (item.page == "page" || item.page == "list") {
            item.params["page"].orEmpty().ifBlank { item.page }
        } else {
            item.page
        }
        val args = org.json.JSONObject()
        args.put("page", page)
        item.params["tab"]?.let { args.put("tab", it) }
        item.params["href"]?.let { args.put("href", it) }
        args.put("title", item.params["title"] ?: item.title)
        args.put("params", org.json.JSONObject().apply {
            item.params.forEach { (key, value) -> put(key, value) }
        })
        openV2Page(context, page, args, item.title)
    }

    /** Follows a JS-declared target object (`item`, `page` or `search`). */
    fun openTarget(context: Context, target: org.json.JSONObject?) {
        if (target == null) return
        when (target.optString("kind")) {
            "item" -> {
                val id = target.optString("id").trim()
                if (id.isNotEmpty()) openDetail(context, id)
            }
            "page" -> {
                val page = target.optString("page").trim()
                if (page.isNotEmpty()) {
                    val args = target.optJSONObject("args") ?: org.json.JSONObject()
                    if (!openLegacyPage(context, page, args, target.optString("title"))) {
                        openV2Page(context, page, args, target.optString("title"))
                    }
                }
            }
            "search" -> {
                val query = target.optString("q").trim()
                if (query.isNotEmpty()) openSearch(context, query)
            }
        }
    }

    fun openRank(context: Context, title: String = "排行榜", type: String = "") {
        start(
            context,
            Intent(context, ListActivity::class.java)
                .putExtra(EXTRA_MODE, MODE_RANK)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_TYPE, type),
        )
    }

    fun openNew(context: Context, title: String = "新上架") {
        start(
            context,
            Intent(context, ListActivity::class.java)
                .putExtra(EXTRA_MODE, MODE_NEW)
                .putExtra(EXTRA_TITLE, title),
        )
    }

    fun openCategory(context: Context, title: String = "分类", tag: String = "") {
        start(
            context,
            Intent(context, ListActivity::class.java)
                .putExtra(EXTRA_MODE, MODE_CATEGORY)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_TAG, tag),
        )
    }

    fun openCalendar(context: Context) {
        start(context, Intent(context, CalendarActivity::class.java))
    }

    fun openTvFeed(context: Context) {
        start(context, Intent(context, TvFeedActivity::class.java))
    }

    fun openSettings(context: Context) {
        start(context, Intent(context, SettingsActivity::class.java))
    }

    fun openFeedback(context: Context) {
        start(context, Intent(context, FeedbackActivity::class.java))
    }

    fun openDanmakuSettings(context: Context) {
        start(context, Intent(context, DanmakuSettingsActivity::class.java))
    }

    fun openSources(context: Context, pick: Boolean = false) {
        start(context, Intent(context, SourcesActivity::class.java).putExtra(EXTRA_PICK_SOURCE, pick))
    }

    /** Return to the home tab after a source switch, clearing the source/settings stack. */
    fun openHome(context: Context) {
        val intent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(EXTRA_OPEN_HOME, true)
        }
        start(context, intent)
    }

    fun openAddSource(context: Context) {
        start(context, Intent(context, AddSourceActivity::class.java))
    }

    /** Open source switching directly on the official recommendation catalog. */
    fun openOfficialSources(context: Context) {
        start(context, Intent(context, AddSourceActivity::class.java)
            .putExtra(AddSourceActivity.EXTRA_OFFICIAL, true))
    }

    fun loginIntent(context: Context, preferredMethod: String = ""): Intent =
        Intent(context, LoginActivity::class.java).putExtra(EXTRA_METHOD, preferredMethod)

    fun openLogin(context: Context, preferredMethod: String = "") {
        start(context, loginIntent(context, preferredMethod))
    }

    fun openUpdate(context: Context, autoDownload: Boolean = false) {
        val intent = Intent(context, UpdateActivity::class.java)
        if (autoDownload) intent.putExtra(UpdateActivity.EXTRA_AUTO_DOWNLOAD, true)
        start(context, intent)
    }

    fun openAbout(context: Context) {
        start(context, Intent(context, AboutActivity::class.java))
    }

    fun openUrl(context: Context, url: String) {
        val trimmed = url.trim()
        if (!trimmed.startsWith("https://") && !trimmed.startsWith("http://")) return
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, trimmed.toUri())
            intent.addCategory(Intent.CATEGORY_BROWSABLE)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    private fun start(context: Context, intent: Intent) {
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}
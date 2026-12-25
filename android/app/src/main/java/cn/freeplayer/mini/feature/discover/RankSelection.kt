package cn.freeplayer.mini.feature.discover

import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.FilterGroup
import cn.freeplayer.mini.core.model.FilterOption
import cn.freeplayer.mini.core.model.ItemPage
import cn.freeplayer.mini.core.model.RankMeta
import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.source.SourceAdapter
import cn.freeplayer.mini.core.source.isHongguoSource
import cn.freeplayer.mini.core.source.isJiguangSource

internal val SourceAdapter.usesHongguoRank: Boolean
    get() = isHongguoSource

internal val SourceAdapter.hasRankMeta: Boolean
    get() = supports(Cap.RANK) && (supports(Cap.RANK_META) ||
        // This script implements rankMeta without declaring the optional token.
        (isJiguangSource && record.kind == SourceKind.LOCAL_JS))

internal data class RankQuery(
    val type: String = "",
    val sub: String = "",
    val panel: String = "",
    val time: String = "",
    val filter: String = "",
) {
    suspend fun page(source: SourceAdapter, cursor: String, limit: Int): ItemPage =
        source.rank(type, sub, panel, time, filter, cursor, limit)
}

/** Resolves the actual request independently of which controls happen to be displayed. */
internal class RankSelection(private val hongguo: Boolean, initialType: String = "") {
    var type: String = initialType
        private set
    var sub: String = ""
        private set
    var time: String = ""
        private set
    private var panelKey: String? = null
    private var panel: String = ""
    private var panelChosen = false
    private var meta: RankMeta? = null
    val filters = linkedMapOf<String, MutableSet<String>>()

    val outerGroup get() = meta?.groups?.firstOrNull { it.key.lowercase() in OUTER_KEYS }
    val subGroup get() = meta?.groups?.firstOrNull { it.key.lowercase() in SUB_KEYS }
        ?: if (hongguo) meta?.groups?.firstOrNull {
            !it.key.startsWith("panel_") && it.key.lowercase() !in TIME_KEYS && it.dependsOn.lowercase() in OUTER_KEYS
        } else null
    val timeGroup get() = meta?.groups?.firstOrNull { it.key.lowercase() in TIME_KEYS }
    val panelGroups get() = if (hongguo) meta?.groups.orEmpty().filter { it.key.startsWith("panel_") } else emptyList()
    val filterGroups: List<FilterGroup> get() {
        val controls = setOf(outerGroup, subGroup, timeGroup) + panelGroups
        return meta?.groups.orEmpty().filterNot { it in controls }
    }
    val subOptions get() = subGroup?.options.orEmpty().filter { it.parent.isEmpty() || it.parent == type }
    val timeOptions get() = timeGroup?.options.orEmpty().filter { it.parent.isEmpty() || it.parent == type }

    fun panelOptions(group: FilterGroup): List<FilterOption> = group.options.filter { option ->
        option.parent.isEmpty() || when (group.dependsOn.lowercase()) {
            in OUTER_KEYS -> option.parent == type
            in SUB_KEYS -> option.parent == sub
            else -> option.parent == type || option.parent == sub
        }
    }

    fun selectedPanel(group: FilterGroup): String? = panel.takeIf { group.key == panelKey }

    fun apply(metadata: RankMeta) {
        meta = metadata
        if (type.isEmpty()) type = metadata.defaults["outer"].orEmpty()
        sub = resolveSub(sub)
        time = if (timeGroup != null) {
            val candidate = time.ifEmpty { metadata.defaults["time"].orEmpty() }
            candidate.takeIf { id -> timeOptions.any { it.id == id } }.orEmpty()
        } else if (hongguo) metadata.defaults["time"].orEmpty() else ""
        if (panelGroups.none { group -> group.key == panelKey && panelOptions(group).any { it.id == panel } }) {
            panelKey = null
            panel = ""
        }
        if (hongguo && panelKey == null && !panelChosen) {
            panelGroups.firstNotNullOfOrNull { group ->
                val id = metadata.defaults[group.key].orEmpty()
                if (id.isNotEmpty() && panelOptions(group).any { it.id == id }) group.key to id else null
            }?.let { (key, id) -> panelKey = key; panel = id }
        }
        val normalized = DiscoverFilterValues.normalized(filterGroups, filters)
        filters.clear()
        filters.putAll(normalized)
    }

    fun chooseType(id: String): Boolean {
        if (type == id) return false
        type = id
        sub = resolveSub("", preferChild = hongguo)
        time = ""
        filters.clear()
        resetPanels()
        return true
    }

    fun chooseSub(id: String): Boolean {
        if (sub == id) return false
        sub = id
        resetPanels()
        return true
    }

    fun chooseTime(id: String): Boolean {
        if (time == id) return false
        time = id
        return true
    }

    fun choosePanel(group: FilterGroup, id: String) {
        panelChosen = true
        if (panelKey == group.key && panel == id) {
            panelKey = null
            panel = ""
        } else {
            panelKey = group.key
            panel = id
        }
    }

    fun query(): RankQuery = RankQuery(
        type, sub, panel,
        time = if (timeGroup != null || hongguo) time else sub,
        filter = filterGroups.flatMap { filters[it.key].orEmpty() }.distinct().joinToString(","),
    )

    private fun resetPanels() {
        panelChosen = false
        panelKey = null
        panel = ""
    }

    private fun resolveSub(current: String, preferChild: Boolean = false): String {
        val group = subGroup
        val preferred = meta?.defaults?.get("sub").orEmpty()
        if (group == null) return current.ifEmpty { preferred }
        val options = subOptions
        if (options.any { it.id == current }) return current
        if (!preferChild && options.any { it.id == preferred }) return preferred
        if (hongguo) options.firstOrNull { it.parent.isNotEmpty() && it.parent == type }?.let { return it.id }
        return options.firstOrNull()?.id.orEmpty()
    }

    private companion object {
        val OUTER_KEYS = setOf("outer", "type", "rank_type")
        val SUB_KEYS = setOf("sub", "rank_sub")
        val TIME_KEYS = setOf("time", "period", "rank_time")
    }
}

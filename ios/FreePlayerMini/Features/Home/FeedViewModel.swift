import Foundation
import Combine

@MainActor
final class FeedViewModel: ObservableObject {
    // Feed drag updates must not rebuild and compare the entire list of identifiers.
    private(set) var itemsRevision = 0
    @Published private(set) var items: [Item] = [] {
        didSet { itemsRevision &+= 1 }
    }
    @Published private(set) var tabs: [HomeTab] = []
    @Published private(set) var tabIndex = 0
    @Published private(set) var loading = true
    @Published private(set) var loadingMore = false
    @Published private(set) var error: String?
    @Published private(set) var empty = false
    @Published private(set) var next = ""
    @Published var current = 0
    @Published private(set) var favorited: Set<String> = []
    @Published private(set) var sourceName = ""
    private var history: [String: LibraryEntry] = [:]
    @Published private(set) var canLoadMore = true

    private var adapter: (any SourceAdapter)?
    private var registry: SourceRegistry?
    private var library: LibraryStore?
    private var settings: SettingsStore?
    private var network: NetworkMonitor?
    private var toast: ToastCenter?
    private var loadRevision = 0
    private var snapshotRefreshPending = false
    private var visitedCursors = Set<String>()
    private var stalePages = 0
    private var resetFailed = false
    private var favoriteRequests = Set<String>()
    private var prefetchTask: Task<Void, Never>?
    private var historyTask: Task<Void, Never>?
    private let pageSize = 12

    func configure(source: any SourceAdapter, registry: SourceRegistry,
                   library: LibraryStore, toast: ToastCenter,
                   settings: SettingsStore? = nil, network: NetworkMonitor? = nil) async {
        self.adapter = source
        self.registry = registry
        self.library = library
        self.settings = settings
        self.network = network
        self.toast = toast
        sourceName = source.record.name
        var tabs = source.uiManifest.homeTabs.filter {
            !$0.title.isEmpty && (!$0.requiresAuth || source.supports(Cap.auth)) &&
            (!$0.channel.isEmpty || $0.categoryTag.isEmpty || source.supports(Cap.category))
        }
        for route in source.uiManifest.usableNavigation(capabilities: source.capabilities) where route.page == PageType.homeFeed {
            guard let channel = route.params["channel"], !channel.isEmpty, !route.title.isEmpty,
                  !tabs.contains(where: { $0.channel == channel }) else { continue }
            let needsLogin = ["1", "true"].contains(route.params["requires_auth"] ?? "")
            if needsLogin && !source.supports(Cap.auth) { continue }
            tabs.append(HomeTab(key: channel, title: route.title, channel: channel,
                                requiresAuth: needsLogin, categoryTag: ""))
        }
        var routes = Set<String>()
        // Both home_tabs and navigation can supply a follow channel.
        let followKeys = ["follow", "follows", "subscribe"]
        tabs = tabs.filter { tab in
            guard tab.title.trimmingCharacters(in: .whitespacesAndNewlines) != "追更",
                  !followKeys.contains(tab.key.lowercased()), !followKeys.contains(tab.channel.lowercased()) else { return false }
            let categoryOnly = tab.channel.isEmpty && !tab.categoryTag.isEmpty
            return routes.insert(categoryOnly ? "category:" + tab.categoryTag : "feed:" + tab.channel).inserted
        }
        if tabs.isEmpty {
            tabs = [HomeTab(key: "all", title: "推荐", channel: "", requiresAuth: false, categoryTag: "")]
        }
        self.tabs = tabs
        tabIndex = min(tabIndex, tabs.count - 1)
        if tabIndex < 0 { tabIndex = 0 }
        let revision = loadRevision
        // File snapshot and local library reads run concurrently; the snapshot
        // is applied only after local history so resume positions are ready.
        // Hongguo loads the live first page directly so stale rows never flash
        // and then jump to new data.
        let snapshot: FeedSnapshot?
        if source.isHongguoFeedSource {
            await reloadLocalState()
            snapshot = nil
        } else {
            async let snapshotTask = FeedSnapshotStore.shared.load(sourceId: source.record.id)
            await reloadLocalState()
            snapshot = await snapshotTask
        }
        guard !Task.isCancelled, !loadingMore, revision == loadRevision else { return }
        let restored = applySnapshot(snapshot, source: source)
        if restored || snapshotRefreshPending {
            if restored {
                // Let the restored card render and the first playback plan claim the
                // JS runtime before the stale-while-revalidate refresh contends for it.
                do {
                    try await Task.sleep(nanoseconds: 350_000_000)
                } catch {
                    loading = false
                    snapshotRefreshPending = true
                    return
                }
            }
            guard !Task.isCancelled, revision == loadRevision else { return }
            snapshotRefreshPending = false
            guard !loadingMore else { return }
            await load(reset: true, keepItems: true)
            return
        }
        guard items.isEmpty else { return }
        await load(reset: true, keepItems: true)
    }

    func refresh() {
        Task { await load(reset: true, keepItems: true) }
    }

    func retry() {
        Task { await load(reset: items.isEmpty || resetFailed, keepItems: true) }
    }

    func selectTab(_ index: Int) {
        guard tabs.indices.contains(index), index != tabIndex else {
            if index == tabIndex { Task { await load(reset: true, keepItems: true) } }
            return
        }
        tabIndex = index
        current = 0
        Task { await load(reset: true) }
    }

    func loadMore() {
        guard !loading, !loadingMore, canLoadMore, !next.isEmpty else { return }
        Task { await load(reset: false) }
    }

    func onCurrentChanged(_ index: Int) {
        current = index
        if index >= items.count - 4 { loadMore() }
    }

    func resumePosition(for item: Item) -> Int64 {
        guard let entry = history[item.id], entry.positionMs >= 5_000,
              item.extraString("vid").isEmpty || entry.episodeId == item.extraString("vid"),
              entry.progress < 0.98 else { return 0 }
        return entry.positionMs
    }

    func recordHistory(item: Item, episodeId: String, positionMs: Int64, durationMs: Int64) {
        guard let library, let adapter else { return }
        // A looping preview unwinds to 0 (or is swiped away in the first
        // seconds); never persist that as the resume point.
        guard positionMs >= 5_000 else { return }
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        if let existing = history[item.id], existing.sourceId == adapter.record.id,
           existing.episodeId == episodeId, existing.durationMs > 0,
           existing.progress > 0, existing.progress < 0.98,
           existing.positionMs >= positionMs {
            // Do not replace deeper full-player progress with a shorter look.
            return
        }
        let index = item.extraInt("episode_index")
        let entry = LibraryEntry(
            sourceId: adapter.record.id, itemId: item.id, title: item.title,
            cover: item.cover, episodeId: episodeId, episodeIndex: index,
            positionMs: positionMs, durationMs: durationMs,
            updatedAt: now,
            episodeCount: item.episodeCount
        )
        history[item.id] = entry
        // Keep writes ordered and give the SQLite write a short grace period
        // when the scene is moving to the background.
        let previous = historyTask
        let backgroundTask = PlaybackEngine.beginBackgroundTaskIfNeeded(name: "feed-history")
        historyTask = Task { [library] in
            _ = await previous?.value
            try? await library.upsertHistory(entry)
            backgroundTask?.end()
        }
        if adapter.supports(Cap.progress), adapter.account.loggedIn, !episodeId.isEmpty {
            let source = adapter
            let itemId = item.id
            let positionSec = max(0, positionMs / 1000)
            let durationSec = max(0, durationMs / 1000)
            Task {
                await source.saveProgress(itemId: itemId, episodeId: episodeId,
                                          episodeIndex: max(0, index), positionSec: positionSec,
                                          durationSec: durationSec)
            }
        }
    }

    func toggleFavorite(_ item: Item) async {
        guard let adapter, !adapter.usesHongguoCloudCollections, let library,
              !favoriteRequests.contains(item.id) else { return }
        favoriteRequests.insert(item.id)
        defer { favoriteRequests.remove(item.id) }
        let wasFavorite = favorited.contains(item.id)
        let target = !wasFavorite
        var nextFavorites = favorited
        if target { nextFavorites.insert(item.id) } else { nextFavorites.remove(item.id) }
        favorited = nextFavorites
        do {
            try await library.setFavorite(sourceId: adapter.record.id, item: item, favorite: target)
            if adapter.supports(Cap.favorite), registry?.account.loggedIn == true {
                do {
                    try await adapter.setFavorite(itemId: item.id, favorite: target)
                    toast?.show(target ? "已收藏" : "已取消收藏")
                } catch {
                    try? await library.setFavorite(sourceId: adapter.record.id, item: item, favorite: wasFavorite)
                    var rollback = favorited
                    if target { rollback.remove(item.id) } else { rollback.insert(item.id) }
                    favorited = rollback
                    toast?.show((error as? SourceError)?.message ?? "收藏同步失败")
                }
            } else {
                toast?.show(target ? "已收藏（本地）" : "已取消收藏")
            }
        } catch {
            var rollback = favorited
            if target { rollback.remove(item.id) } else { rollback.insert(item.id) }
            favorited = rollback
            toast?.show("收藏失败")
        }
    }

    func isFavorite(_ item: Item) -> Bool { favorited.contains(item.id) }

    // MARK: - loading

    private func applySnapshot(_ snapshot: FeedSnapshot?, source: any SourceAdapter) -> Bool {
        guard items.isEmpty, let snapshot, snapshot.sourceId == source.record.id,
              snapshot.tabs.indices.contains(snapshot.tabIndex) else { return false }
        let saved = snapshot.tabs[snapshot.tabIndex]
        guard !saved.requiresAuth || registry?.account.loggedIn == true,
              let index = tabs.firstIndex(where: { $0.id == saved.id && $0.categoryTag == saved.categoryTag }) else {
            return false
        }
        tabIndex = index
        sourceName = source.record.name
        items = snapshot.items
        next = snapshot.next
        canLoadMore = snapshot.canLoadMore && !snapshot.next.isEmpty
        visitedCursors = []
        stalePages = 0
        loading = true
        loadingMore = false
        error = nil
        empty = false
        current = 0
        return true
    }

    private func reloadLocalState() async {
        guard let adapter, let library else { return }
        let favorites = adapter.usesHongguoCloudCollections ? [] : ((try? await library.favorites(sourceId: adapter.record.id)) ?? [])
        let entries = (try? await library.history(sourceId: adapter.record.id)) ?? []
        favorited = Set(favorites.map(\.itemId))
        history = Dictionary(uniqueKeysWithValues: entries.map { ($0.itemId, $0) })
    }

    private func load(reset: Bool, keepItems: Bool = false) async {
        guard let adapter else { return }
        if !reset, loadingMore { return }
        loadRevision += 1
        let revision = loadRevision
        if reset {
            loadingMore = false
            prefetchTask?.cancel()
            prefetchTask = nil
        }
        let tab = tabs.indices.contains(tabIndex) ? tabs[tabIndex] : nil
        if reset, tab?.requiresAuth == true, registry?.account.loggedIn != true,
           adapter.supports(Cap.auth) {
            loading = false
            loadingMore = false
            error = "该频道需要登录"
            items = []
            next = ""
            canLoadMore = false
            current = 0
            empty = true
            return
        }
        let preserve = reset && keepItems && !items.isEmpty
        let previousItemId = preserve && items.indices.contains(current) ? items[current].id : nil
        if reset {
            loading = true
            error = nil
            if !preserve {
                empty = false
                items = []
                next = ""
                canLoadMore = false
                current = 0
            }
        } else {
            loadingMore = true
            error = nil
        }
        do {
            let cursor = reset ? "" : next
            let channel = tab?.channel ?? ""
            let tag = tab?.categoryTag ?? ""
            let useCategory = channel.isEmpty && !tag.isEmpty && adapter.supports(Cap.category)
            let page: ItemPage
            if useCategory {
                page = try await adapter.category(params: ["tag": tag], cursor: cursor, limit: pageSize)
            } else {
                page = try await adapter.feed(channel: channel, cursor: cursor, limit: pageSize, refresh: reset)
            }
            guard revision == loadRevision, !Task.isCancelled else { return }
            let liveItemId: String?
            if preserve, items.indices.contains(current) {
                liveItemId = items[current].id
            } else {
                liveItemId = previousItemId
            }
            let base = reset ? [] : items
            var seen = Set(base.map(\.id))
            var merged = base
            var freshCount = 0
            for item in page.items where !item.id.isEmpty && !seen.contains(item.id) {
                merged.append(item)
                seen.insert(item.id)
                freshCount += 1
            }
            items = merged
            if reset {
                if preserve, let liveItemId, let index = merged.firstIndex(where: { $0.id == liveItemId }) {
                    // The user may have swiped while a refresh was in flight;
                    // keep the card they are looking at now, not the old one.
                    current = index
                } else {
                    current = 0
                }
                visitedCursors = []
                stalePages = 0
            }
            visitedCursors.insert(cursor)
            if page.next.isEmpty || page.next == cursor || visitedCursors.contains(page.next) {
                next = ""
            } else if freshCount == 0 {
                stalePages += 1
                next = reset || stalePages >= 3 ? "" : page.next
            } else {
                stalePages = 0
                next = page.next
            }
            canLoadMore = !next.isEmpty
            loading = false
            loadingMore = false
            empty = merged.isEmpty
            error = nil
            resetFailed = false
            sourceName = adapter.record.name
            if reset && !merged.isEmpty && !adapter.isHongguoFeedSource {
                FeedSnapshotStore.shared.save(sourceId: adapter.record.id, tabs: tabs, tabIndex: tabIndex,
                                              items: merged, next: next, canLoadMore: canLoadMore)
            }
            if reset && !useCategory {
                schedulePrefetch(adapter: adapter, channel: channel)
            }
        } catch {
            guard revision == loadRevision, !Task.isCancelled else { return }
            loading = false
            loadingMore = false
            resetFailed = reset
            self.error = (error as? SourceError)?.message ?? "加载失败"
            empty = items.isEmpty
        }
    }

    private func canPrefetchNow() -> Bool {
        guard let settings, let network else { return true }
        return settings.settings.preload && network.isConnected
            && !settings.dataSaverActive(isWiFi: network.isWiFi)
            && (!settings.settings.wifiOnlyPreload || network.isWiFi)
    }

    private func schedulePrefetch(adapter: any SourceAdapter, channel: String) {
        prefetchTask?.cancel()
        guard canPrefetchNow() else {
            prefetchTask = nil
            return
        }
        prefetchTask = Task { [weak self] in
            do { try await Task.sleep(nanoseconds: 450_000_000) } catch { return }
            guard let self, !Task.isCancelled else { return }
            await self.runPrefetch(adapter: adapter, channel: channel)
        }
    }

    private func runPrefetch(adapter: any SourceAdapter, channel: String) async {
        guard !Task.isCancelled, self.adapter === adapter, canPrefetchNow() else { return }
        await adapter.prefetchFeed(channel: channel)
    }
}


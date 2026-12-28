import SwiftUI
import Combine

@MainActor
final class DetailViewModel: ObservableObject {
    @Published private(set) var item: Item?
    @Published private(set) var episodes: [Episode] = []
    @Published private(set) var stats: ItemStats?
    @Published private(set) var loading = true
    @Published private(set) var error: String?
    @Published private(set) var episodesError: String?
    @Published private(set) var episodeCursor = ""
    @Published private(set) var loadingEpisodes = false
    private var visitedEpisodeCursors = Set<String>()
    @Published private(set) var isFavorite = false
    @Published private(set) var favoriteBusy = false
    private var likeRevision = 0
    @Published private(set) var isLiked = false
    @Published private(set) var isFollowed = false
    @Published private(set) var isReserved = false
    @Published private(set) var followBusy = false
    @Published private(set) var reservationBusy = false
    private var actingEpisodeId = ""
    private var followRevision = 0
    private var reservationRevision = 0
    private var episodesRevision = 0
    private var staleEpisodePages = 0
    @Published private(set) var historyEntry: LibraryEntry?
    @Published private(set) var episodeProgress: [String: EpisodeProgress] = [:]
    @Published private(set) var previewComments: [Comment] = []
    @Published private(set) var previewCommentTotal: Int?
    @Published private(set) var reviewError: String?
    @Published private(set) var series: [Item] = []
    @Published private(set) var relatedItems: [Item] = []
    @Published private(set) var relatedWorks: RelatedWorks?
    @Published private(set) var relatedWorksError: String?
    @Published private(set) var seriesError: String?
    @Published private(set) var relatedError: String?
    @Published private(set) var loadingSeries = false
    @Published private(set) var loadingRelated = false
    @Published private(set) var loadingRelatedWorks = false
    @Published private(set) var episodeLikes = EpisodeInteractions()
    @Published var descriptionExpanded = false
    @Published private(set) var acting = false

    let source: any SourceAdapter
    let itemId: String
    let initialTitle: String
    let initialCover: String
    let itemType: String
    private let library: LibraryStore
    private var toast: ToastCenter?
    private weak var registry: SourceRegistry?

    init(source: any SourceAdapter, library: LibraryStore, itemId: String,
         initialTitle: String, initialCover: String, itemType: String) {
        self.source = source
        self.library = library
        self.itemId = itemId
        self.initialTitle = initialTitle
        self.initialCover = initialCover
        self.itemType = itemType
    }

    var displayItem: Item {
        item ?? Item.minimal(id: itemId, title: initialTitle, cover: initialCover)
    }

    var currentEpisode: Episode? {
        if let history = historyEntry, !history.episodeId.isEmpty {
            if let match = episodes.first(where: {
                $0.id == history.episodeId || $0.extraString("nid") == history.episodeId
                    || $0.extraString("vid") == history.episodeId
            }) {
                return match
            }
            // The resume episode may live on a later page than the one loaded
            // so far; keep it selectable until the full list catches up.
            if source.supports(Cap.episodes) {
                return Episode(id: history.episodeId, index: history.episodeIndex,
                               title: "", durationSec: 0, extra: nil)
            }
        }
        if let vid = item?.extraString("vid"), !vid.isEmpty,
           let match = episodes.first(where: { $0.extraString("nid") == vid || $0.id == vid }) {
            return match
        }
        return episodes.first
    }

    var reviewEpisodeId: String {
        // Reviews are scoped to the first numbered episode, not the resume target or feed clip.
        if let numbered = episodes.first(where: { $0.index > 0 && !$0.id.isEmpty }) { return numbered.id }
        return episodes.first(where: { !$0.id.isEmpty })?.id
            ?? (source.supports(Cap.episodes) ? "" : displayItem.extraString("vid"))
    }

    var actionEpisodeId: String {
        if let currentEpisode { return currentEpisode.id }
        return source.supports(Cap.episodes) ? "" : displayItem.extraString("vid")
    }

    var allowsLike: Bool {
        let episodeReady = source.hasEpisodeScopedSocial()
            ? !reviewEpisodeId.isEmpty
            : (!reviewEpisodeId.isEmpty || !source.supports(Cap.episodes))
        let commentsReady = !source.detailCommentsRequireEpisode() || !reviewEpisodeId.isEmpty
        return item != nil && !displayItem.id.isEmpty
            && (source.supports(Cap.like) || source.usesLocalVideoLikes)
            && episodeReady && commentsReady
    }

    var counters: EpisodeInteractions {
        let fallback = EpisodeInteractions.from(displayItem.extra ?? [:])
        return stats?.interactions.fillingMissing(from: fallback) ?? fallback
    }

    var continueIndex: Int {
        currentEpisode?.index ?? 1
    }

    var canPlay: Bool {
        guard source.supports(Cap.play) else { return false }
        if !source.supports(Cap.episodes) || !episodes.isEmpty { return true }
        // A history row is enough to resume even when the episode list fails
        // or is still empty.
        return !(historyEntry?.episodeId.isEmpty ?? true)
    }

    func refreshHistory() async {
        historyEntry = try? await library.historyEntry(sourceId: source.record.id, itemId: itemId)
        if let rows = try? await library.episodeProgress(sourceId: source.record.id, itemId: itemId) {
            var map: [String: EpisodeProgress] = [:]
            for row in rows where !row.episodeId.isEmpty { map[row.episodeId] = row }
            episodeProgress = map
        }
    }

    /// A fresh install has no local resume row. Fetch the account's cloud
    /// history in the background so Detail still offers continue/episode
    /// resume, then seed the local cache for next time.
    func syncCloudHistory() async {
        guard let registry, registry.account.loggedIn == true,
              source.supports(Cap.history) else { return }
        let sourceId = source.record.id
        var cursor = ""
        var seen = Set<String>()
        var pages = 0
        var found: Item?
        while pages < 20, seen.insert(cursor).inserted {
            pages += 1
            guard let page = try? await source.history(cursor: cursor, limit: 50) else { break }
            guard !Task.isCancelled, registry.active === source else { return }
            if let match = page.items.first(where: { $0.id == itemId }) {
                found = match
                break
            }
            let next = page.next.trimmingCharacters(in: .whitespacesAndNewlines)
            if next.isEmpty || next == cursor { break }
            cursor = next
        }
        guard let found, !Task.isCancelled, registry.active === source else { return }
        let entry = LibraryEntry.fromCloudHistory(found, sourceId: sourceId)
        guard !entry.episodeId.isEmpty || entry.episodeIndex > 0 else { return }
        if let existing = historyEntry, existing.updatedAt > 0,
           (entry.updatedAt <= 0 || entry.updatedAt < existing.updatedAt) { return }
        historyEntry = entry
        try? await library.upsertHistory(entry)
        await seedCloudEpisodeProgress(entry)
    }

    private func seedCloudEpisodeProgress(_ entry: LibraryEntry) async {
        guard !entry.episodeId.isEmpty else { return }
        let sourceId = source.record.id
        let existing = episodeProgress[entry.episodeId]
        let incomingDone = entry.done
            || EpisodeProgress.isDone(positionMs: entry.positionMs, durationMs: entry.durationMs, ended: false)
        let done = incomingDone || (existing?.done ?? false)
        if let existing, existing.updatedAt > entry.updatedAt {
            guard done && !existing.done else { return }
            var updated = existing
            updated.done = true
            episodeProgress[entry.episodeId] = updated
            try? await library.upsertEpisodeProgress(updated)
            return
        }
        let progress = EpisodeProgress(
            sourceId: sourceId, itemId: itemId, episodeId: entry.episodeId,
            episodeIndex: max(entry.episodeIndex, existing?.episodeIndex ?? 0),
            positionMs: entry.positionMs,
            durationMs: entry.durationMs > 0 ? entry.durationMs : (existing?.durationMs ?? 0),
            done: done,
            updatedAt: entry.updatedAt > 0 ? entry.updatedAt : Int64(Date().timeIntervalSince1970 * 1000)
        )
        episodeProgress[entry.episodeId] = progress
        try? await library.upsertEpisodeProgress(progress)
    }

    func progress(for episode: Episode) -> EpisodeProgress? {
        if let row = episodeProgress[episode.id] { return row }
        for alias in [episode.extraString("nid"), episode.extraString("vid")] where !alias.isEmpty {
            if let row = episodeProgress[alias] { return row }
        }
        return nil
    }

    func progressFraction(for episode: Episode) -> Double {
        guard let state = progress(for: episode) else { return 0 }
        return state.progress > 0 && state.progress < 0.98 ? state.progress : 0
    }

    func currentPosition(for episode: Episode?) -> Int64 {
        if let episode, let saved = progress(for: episode) {
            return saved.resumePositionMs
        }
        guard let history = historyEntry,
              episode.map({ $0.id == history.episodeId }) ?? !source.supports(Cap.episodes),
              history.positionMs >= 5_000, history.progress < 0.98 else { return 0 }
        return history.positionMs
    }

    func isWatched(_ episode: Episode) -> Bool {
        progress(for: episode)?.done == true
    }

    func load(toast: ToastCenter, registry: SourceRegistry) async {
        self.toast = toast
        self.registry = registry
        loading = true
        error = nil
        episodesError = nil

        await refreshHistory()
        isFollowed = false
        isReserved = false

        do {
            var detail = try await source.detail(id: itemId)
            if detail.cover.isEmpty { detail.cover = initialCover }
            if detail.title.isEmpty { detail.title = initialTitle }
            try Task.checkCancellation()
            item = detail
        } catch {
            guard !Task.isCancelled else { return }
            self.error = (error as? SourceError)?.message ?? "详情加载失败"
            loading = false
            return
        }

        loading = false
        if !source.usesCloudCollections {
            let cached = (try? await library.isFavorite(sourceId: source.record.id, itemId: itemId)) ?? false
            isFavorite = cached || displayItem.extra?.optionalBool("favorited") == true
        }
        async let cloudHistory: Void = syncCloudHistory()
        await refreshAccountMetadata()
        if source.usesCloudCollections, registry.account.loggedIn == true {
            await registry.refreshCloudFavorite(source: source, itemId: itemId)
        }
        if source.supports(Cap.episodes) && source.supports(Cap.play) {
            await loadEpisodePage(reset: true)
        }
        if registry.account.loggedIn == true {
            await loadCloudSocial()
        }
        await cloudHistory
    }

    func loadCloudSocial() async {
        guard let registry, registry.account.loggedIn, registry.active === source else { return }
        let id = itemId
        let vid = reviewEpisodeId
        if source.hasEpisodeScopedSocial() && vid.isEmpty { return }
        let likeRev = likeRevision
        let followRev = followRevision
        let reserveRev = reservationRevision
        var cloudLiked: Bool?
        if source.supports(Cap.like) {
            cloudLiked = try? await source.likedAcrossPages(itemId: id, vid: vid)
        }
        guard !Task.isCancelled, registry.active === source, registry.account.loggedIn else { return }
        if let cloudLiked, !acting, likeRev == likeRevision { isLiked = cloudLiked }
        var cloudFollowed: Bool?
        if source.supports(Cap.follow) {
            cloudFollowed = try? await source.followedAcrossPages(itemId: id)
        }
        guard !Task.isCancelled, registry.active === source, registry.account.loggedIn else { return }
        if let cloudFollowed, !followBusy, followRev == followRevision { isFollowed = cloudFollowed }
        var cloudReserved: Bool?
        if source.supports(Cap.reserve) || source.supports(Cap.reservation) {
            cloudReserved = try? await source.reservedAcrossPages(itemId: id)
        }
        guard !Task.isCancelled, registry.active === source, registry.account.loggedIn else { return }
        if let cloudReserved, !reservationBusy, reserveRev == reservationRevision { isReserved = cloudReserved }
    }

    func refreshAccountMetadata() async {
        guard registry?.account.loggedIn == true else {
            isFollowed = false
            isReserved = false
            return
        }
        let followRev = followRevision
        let reserveRev = reservationRevision
        var followed = displayItem.extra?.optionalBool("followed")
        if followed == nil {
            followed = (try? await library.isFollowed(sourceId: source.record.id, itemId: itemId)) ?? false
        }
        var reserved = displayItem.extra?.optionalBool("reserved")
        if reserved == nil {
            reserved = (try? await library.isReserved(sourceId: source.record.id, itemId: itemId)) ?? false
        }
        guard !Task.isCancelled, registry?.account.loggedIn == true else { return }
        if !followBusy, followRev == followRevision { isFollowed = followed ?? false }
        if !reservationBusy, reserveRev == reservationRevision { isReserved = reserved ?? false }
    }

    func loadStats() async {
        guard source.supports(Cap.stats) else { return }
        let values = try? await source.stats(ids: [itemId], vid: "")
        guard !Task.isCancelled, registry?.active === source else { return }
        stats = values?[itemId]
    }

    func loadEpisodeInteractions(episodeId: String) async {
        guard allowsLike, episodeId == reviewEpisodeId,
              !(acting && actingEpisodeId == episodeId) else { return }
        let revision = likeRevision
        if source.usesLocalVideoLikes {
            let ref = EpisodeReference(itemId: displayItem.id, episodeId: episodeId)
            let saved = try? await library.localVideoLiked(sourceId: source.record.id, ref: ref)
            guard !Task.isCancelled, episodeId == reviewEpisodeId,
                  !(acting && actingEpisodeId == episodeId), revision == likeRevision else { return }
            isLiked = saved == true
            episodeLikes = EpisodeInteractions(liked: saved)
            return
        }
        let fallback = displayItem.extraString("vid") == episodeId ? EpisodeInteractions.from(displayItem.extra ?? [:]) : EpisodeInteractions()
        if !(acting && actingEpisodeId == episodeId) { episodeLikes = fallback; isLiked = fallback.liked == true }
        guard source.supports(Cap.stats), source.supports(Cap.like),
              let values = try? await source.stats(ids: [itemId], vid: episodeId),
              let match = values[itemId], !Task.isCancelled, episodeId == reviewEpisodeId,
              !(acting && actingEpisodeId == episodeId), revision == likeRevision else { return }
        episodeLikes = match.interactions.fillingMissing(from: fallback)
        isLiked = episodeLikes.liked == true
    }

    func loadShelf(album: Bool) async {
        guard let item, registry?.active === source, source.supports(album ? Cap.album : Cap.related),
              !(album ? loadingSeries : loadingRelated) else { return }
        if album, item.albumId.isEmpty { return }
        if album { loadingSeries = true; seriesError = nil }
        else { loadingRelated = true; relatedError = nil }
        defer { if album { loadingSeries = false } else { loadingRelated = false } }
        do {
            let page: ItemPage
            if album { page = try await source.album(itemId: itemId, albumId: item.albumId) }
            else { page = try await source.related(itemId: itemId) }
            try Task.checkCancellation()
            guard registry?.active === source else { return }
            let works = page.otherWorks(excluding: itemId)
            if album { series = works } else { relatedItems = works }
        } catch {
            guard !Task.isCancelled, registry?.active === source,
                  (error as? SourceError)?.isUnsupported != true else { return }
            let message = (error as? SourceError)?.message ?? "加载失败"
            if album { seriesError = message } else { relatedError = message }
        }
    }

    func loadRelatedWorks() async {
        guard let item, registry?.active === source, source.supports(Cap.relatedWorks),
              !loadingRelatedWorks else { return }
        loadingRelatedWorks = true
        relatedWorksError = nil
        defer { loadingRelatedWorks = false }
        do {
            let works = try await source.relatedWorks(item: item)
            try Task.checkCancellation()
            guard registry?.active === source else { return }
            relatedWorks = works
        } catch {
            guard !Task.isCancelled, registry?.active === source,
                  (error as? SourceError)?.isUnsupported != true else { return }
            relatedWorksError = (error as? SourceError)?.message ?? "相关作品加载失败"
        }
    }

    func shareLink() async -> String? {
        do {
            return try await source.shareLink(itemId: itemId, episodeId: actionEpisodeId)
        } catch {
            toast?.show((error as? SourceError)?.message ?? "分享失败")
            return nil
        }
    }

    func loadEpisodePage(reset: Bool = false) async {
        guard source.supports(Cap.episodes), source.supports(Cap.play),
              reset || (!loadingEpisodes && !episodeCursor.isEmpty) else { return }
        episodesRevision &+= 1
        let revision = episodesRevision
        loadingEpisodes = true
        episodesError = nil
        defer { if revision == episodesRevision { loadingEpisodes = false } }
        var cursor = reset ? "" : episodeCursor
        var firstPage = reset
        var pages = 0
        do {
            while true {
                let page = try await source.episodes(id: itemId, cursor: cursor)
                try Task.checkCancellation()
                guard revision == episodesRevision else { return }
                if firstPage {
                    visitedEpisodeCursors.removeAll()
                    staleEpisodePages = 0
                }
                visitedEpisodeCursors.insert(cursor)
                var ids = Set(firstPage ? [] : episodes.map(\.id))
                let incoming = page.episodes.filter { !$0.id.isEmpty && ids.insert($0.id).inserted }
                let next: String
                if page.next.isEmpty || visitedEpisodeCursors.contains(page.next) {
                    next = ""
                } else if incoming.isEmpty {
                    staleEpisodePages += 1
                    next = staleEpisodePages >= 3 ? "" : page.next
                } else {
                    staleEpisodePages = 0
                    next = page.next
                }
                episodeCursor = next
                episodes = Episode.ordered(firstPage ? incoming : episodes + incoming)
                firstPage = false
                pages += 1
                // An empty first page with a cursor must not leave a blank
                // episode section; follow a bounded number of pages.
                guard episodes.isEmpty, !episodeCursor.isEmpty, pages < 3 else { break }
                cursor = episodeCursor
            }
        } catch {
            guard !Task.isCancelled, revision == episodesRevision else { return }
            episodesError = (error as? SourceError)?.message ?? "选集加载失败"
        }
    }

    func toggleFavorite() async {
        guard !source.usesCloudCollections, !favoriteBusy else { return }
        favoriteBusy = true
        defer { favoriteBusy = false }
        let item = displayItem
        let target = !isFavorite
        isFavorite = target
        do {
            try await library.setFavorite(sourceId: source.record.id, item: item, favorite: target)
            if source.supports(Cap.favorite), registry?.account.loggedIn == true {
                do {
                    try await source.setFavorite(itemId: item.id, favorite: target)
                    toast?.show(target ? "已收藏" : "已取消收藏")
                } catch {
                    isFavorite = !target
                    try? await library.setFavorite(sourceId: source.record.id, item: item, favorite: !target)
                    toast?.show((error as? SourceError)?.message ?? "收藏同步失败")
                }
            } else {
                toast?.show(target ? "已收藏（本地）" : "已取消收藏")
            }
        } catch {
            isFavorite = !target
            toast?.show("收藏失败")
        }
    }

    func toggleLike(episodeId: String) async {
        guard allowsLike, episodeId == reviewEpisodeId, !acting else { return }
        likeRevision &+= 1
        acting = true
        actingEpisodeId = episodeId
        defer {
            acting = false
            actingEpisodeId = ""
        }
        let previous = episodeLikes
        let target = !isLiked
        isLiked = target
        episodeLikes.applyLike(target)
        do {
            let ref = EpisodeReference(itemId: displayItem.id, episodeId: episodeId)
            try await source.saveVideoLike(target, item: displayItem, ref: ref,
                                           index: currentEpisode?.index ?? 0, library: library)
        } catch {
            if episodeId == reviewEpisodeId { episodeLikes = previous; isLiked = previous.liked == true }
            toast?.show((error as? SourceError)?.message ?? "点赞失败")
        }
    }

    func toggleFollow() async {
        guard source.supports(Cap.follow), !followBusy else { return }
        followBusy = true
        followRevision &+= 1
        defer { followBusy = false }
        let target = !isFollowed
        isFollowed = target
        do {
            try await source.setFollow(itemId: displayItem.id, followed: target)
            try? await library.setFollow(sourceId: source.record.id, item: displayItem,
                                          followed: target, lastEpisode: continueIndex)
            toast?.show(target ? "已追更" : "已取消追更")
        } catch {
            isFollowed = !target
            toast?.show((error as? SourceError)?.message ?? "操作失败")
        }
    }

    func toggleReservation() async {
        guard source.supports(Cap.reservation), !reservationBusy else { return }
        reservationBusy = true
        reservationRevision &+= 1
        defer { reservationBusy = false }
        let target = !isReserved
        isReserved = target
        do {
            try await source.setReservation(itemId: displayItem.id, reserve: target)
            try? await library.setReservation(sourceId: source.record.id, item: displayItem,
                                               reserve: target, date: "")
            toast?.show(target ? "已预约" : "已取消预约")
        } catch {
            isReserved = !target
            toast?.show((error as? SourceError)?.message ?? "操作失败")
        }
    }

    func playRequest(for episode: Episode?) -> PlaybackRequest {
        let position = currentPosition(for: episode)
        return PlaybackRequest(
            sourceId: source.record.id,
            itemId: displayItem.id,
            title: displayItem.title,
            cover: displayItem.cover,
            episodeId: episode?.id ?? (position > 0 ? historyEntry?.episodeId : nil) ?? displayItem.extraString("vid"),
            startPositionMs: position,
            knownEpisodes: episodes,
            episodeCount: displayItem.episodeCount,
            knownEpisodeCursor: episodeCursor,
            albumId: displayItem.albumId,
            contentType: displayItem.extraString("content_type")
        )
    }

    func reloadCommentsPreview() async {
        let episodeId = reviewEpisodeId
        guard source.supports(Cap.comments),
              !source.detailCommentsRequireEpisode() || !episodeId.isEmpty else { return }
        reviewError = nil
        do {
            let page = try await source.comments(itemId: itemId, episodeId: episodeId, kind: source.detailCommentsKind(), cursor: "", limit: 4)
            guard !Task.isCancelled, episodeId == reviewEpisodeId else { return }
            previewComments = page.items
            previewCommentTotal = max(page.total, page.items.count)
        } catch {
            guard !Task.isCancelled, episodeId == reviewEpisodeId else { return }
            reviewError = (error as? SourceError)?.message ?? "剧评加载失败"
        }
    }

}

struct DetailView: View {
    let source: any SourceAdapter
    let library: LibraryStore
    let itemId: String
    let initialTitle: String
    let initialCover: String
    let itemType: String
    let onPlay: ((PlaybackRequest) -> Void)?

    @EnvironmentObject private var registry: SourceRegistry
    @EnvironmentObject private var toast: ToastCenter
    @EnvironmentObject private var player: PlayerCoordinator
    @EnvironmentObject private var navigation: NavigationCoordinator
    @Environment(\.dismiss) private var dismiss

    @StateObject private var vm: DetailViewModel
    @State private var pendingEpisode: Episode?
    @State private var showAllEpisodes = false
    @State private var showComments = false
    @State private var showDownloads = false
    @State private var showLogin = false
    @State private var loginAccepted = false
    @State private var afterLogin: (() -> Void)?
    @State private var rejectedBackdrop = ""
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var typeSize

    init(source: any SourceAdapter, library: LibraryStore, itemId: String,
         initialTitle: String, initialCover: String, itemType: String,
         onPlay: ((PlaybackRequest) -> Void)? = nil) {
        self.onPlay = onPlay
        self.source = source
        self.library = library
        self.itemId = itemId
        self.initialTitle = initialTitle
        self.initialCover = initialCover
        self.itemType = itemType
        _vm = StateObject(wrappedValue: DetailViewModel(
            source: source, library: library, itemId: itemId,
            initialTitle: initialTitle, initialCover: initialCover, itemType: itemType
        ))
    }

    var body: some View {
        VStack(spacing: 0) {
            FpTopBar(title: "", onBack: { dismiss() }) {
                if onPlay == nil && source.supports(Cap.search) {
                    FpIconButton(icon: FpIcons.search, label: "搜索") { navigation.open(.search) }
                }
            }
            if vm.loading && vm.item == nil {
                skeleton
            } else if let error = vm.error, vm.item == nil {
                FpStateView(
                    icon: FpIcons.warning,
                    title: "详情加载失败",
                    message: error,
                    actionTitle: "重试",
                    action: { Task { await load() } },
                    secondaryTitle: "返回",
                    secondaryAction: { dismiss() }
                )
            } else {
                content
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .background(FpCanvas())
        .toolbar(.hidden, for: .navigationBar)
        .task { await load() }
        .task(id: vm.item?.id) {
            guard vm.item != nil else { return }
            async let stats: Void = vm.loadStats()
            async let album: Void = vm.loadShelf(album: true)
            async let related: Void = vm.loadShelf(album: false)
            async let works: Void = vm.loadRelatedWorks()
            _ = await (stats, album, related, works)
        }
        .task(id: vm.reviewEpisodeId) { await vm.reloadCommentsPreview() }
        .task(id: vm.allowsLike ? EpisodeReference(itemId: itemId, episodeId: vm.reviewEpisodeId) : nil) {
            await vm.loadEpisodeInteractions(episodeId: vm.reviewEpisodeId)
        }
        .onChange(of: player.request?.id) { id in
            if id == nil {
                Task {
                    await vm.refreshHistory()
                    await vm.loadEpisodeInteractions(episodeId: vm.reviewEpisodeId)
                }
            }
        }
        .sheet(isPresented: $showAllEpisodes, onDismiss: {
            if let episode = pendingEpisode {
                pendingEpisode = nil
                play(episode)
            }
        }) {
            EpisodeListSheet(
                vm: vm,
                onSelect: { episode in
                    pendingEpisode = episode
                    showAllEpisodes = false
                }
            )
            .presentationDetents([.medium, .large])
        }
        .sheet(isPresented: $showDownloads) {
            DownloadEpisodeSheet(
                source: source,
                item: vm.displayItem,
                episodes: vm.episodes,
                fallbackEpisodeId: vm.actionEpisodeId,
                fallbackEpisodeIndex: vm.currentEpisode?.index ?? 0
            )
            .environmentObject(toast)
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
        }
        .onChange(of: registry.account.loggedIn) { loggedIn in
            guard loggedIn else { return }
            Task {
                await vm.refreshAccountMetadata()
                await vm.loadCloudSocial()
                if source.usesCloudCollections {
                    await registry.refreshCloudFavorite(source: source, itemId: vm.itemId)
                }
            }
        }
        .sheet(isPresented: $showLogin, onDismiss: {
            let action = afterLogin
            let accepted = loginAccepted
            afterLogin = nil
            loginAccepted = false
            if accepted { action?() }
        }) {
            LoginSheet(source: source, onSuccess: { loginAccepted = true; showLogin = false },
                       onCancel: { showLogin = false })
                .environmentObject(registry).environmentObject(toast)
                .presentationDetents([.large])
        }
        .sheet(isPresented: $showComments, onDismiss: {
            Task { await vm.reloadCommentsPreview() }
        }) {
            CommentsSheet(source: vm.source, item: vm.displayItem, kind: vm.source.detailCommentsKind(), episodeId: vm.reviewEpisodeId)
                .environmentObject(registry)
                .environmentObject(toast)
                .presentationDetents([.medium, .large])
        }
    }

    private var content: some View {
        ScrollView {
            VStack(spacing: 0) {
                detailHero
                VStack(alignment: .leading, spacing: FpSpacing.x5) {
                    // Keep every collection/reservation action directly under the
                    // hero, wrapped in an adaptive grid instead of a hidden
                    // horizontal scroller that buries later actions.
                    actionRow
                    if source.supports(Cap.episodes) && source.supports(Cap.play)
                        && (vm.episodes.count != 1 || !vm.episodeCursor.isEmpty) {
                        episodeSection
                    }
                    if !vm.displayItem.description.isEmpty { synopsis }
                    let counters = vm.counters
                    if counters.plays != nil || counters.follows != nil || counters.favorites != nil
                        || vm.stats?.categories.isEmpty == false {
                        ScrollView(.horizontal, showsIndicators: false) { statRow(counters) }
                    }
                    peopleSection
                    metaFieldsSection
                    workShelf("作品系列", items: vm.series, loading: vm.loadingSeries, error: vm.seriesError, album: true)
                    relatedWorksSection
                    directRelatedNovelSection
                    relatedGroupsSection
                    workShelf("相关推荐", items: vm.relatedItems, loading: vm.loadingRelated, error: vm.relatedError, album: false)
                    if commentsReady {
                        sectionRule
                        commentsSection
                    }
                }
                .frame(maxWidth: 760, alignment: .leading)
                .frame(maxWidth: .infinity)
                .padding(.bottom, FpSpacing.x8)
            }
        }
    }

    private var sectionRule: some View {
        Rectangle().fill(FpColor.divider).frame(height: 1)
            .padding(.horizontal, FpSpacing.x4).accessibilityHidden(true)
    }

    private var detailHero: some View {
        let item = vm.displayItem
        let path = item.extraString("backdrop").trimmingCharacters(in: .whitespacesAndNewlines)
        let wide = !path.isEmpty && path != item.cover && path != rejectedBackdrop
        let portrait = !wide && !item.cover.isEmpty && !typeSize.isAccessibilitySize
        return VStack(alignment: .leading, spacing: 18) {
            HStack(alignment: .bottom, spacing: FpSpacing.x4) {
                if portrait {
                    FpRemoteImage(url: item.cover, ratio: 2.0 / 3, fallbackTitle: item.title)
                        .frame(width: 88).clipped().accessibilityHidden(true)
                }
                VStack(alignment: .leading, spacing: 8) {
                    Text(item.title).fpFont(portrait ? .display : .marquee)
                        .foregroundStyle(FpColor.cinemaText).accessibilityAddTraits(.isHeader)
                        .fixedSize(horizontal: false, vertical: true)
                    if !metaLine.isEmpty {
                        Text(metaLine).fpFont(.body).foregroundStyle(FpColor.cinemaText2)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    if !item.tags.isEmpty {
                        Text(item.tags.prefix(3).joined(separator: "    ")).fpFont(.micro)
                            .foregroundStyle(FpColor.cinemaAccent).lineLimit(2)
                    }
                }.frame(maxWidth: .infinity, alignment: .leading)
            }
            if vm.canPlay { playbackAction }
        }
        .frame(maxWidth: 728, alignment: .leading)
        .padding(.horizontal, FpSpacing.x4).padding(.bottom, 18)
        .padding(.top, wide ? 114 : 18)
        .frame(maxWidth: .infinity, alignment: .bottom)
        .background {
            ZStack(alignment: .top) {
                FpColor.cinemaBg
                if wide {
                    FpFillImage(url: path, onInvalidBanner: { rejectedBackdrop = path }, maximumCropScale: 1.15)
                    VStack(spacing: 0) {
                        LinearGradient(colors: [.clear, FpColor.cinemaBg.opacity(0.84)],
                                       startPoint: .top, endPoint: .bottom).frame(height: 114)
                        LinearGradient(colors: [FpColor.cinemaBg.opacity(0.84), FpColor.cinemaBg],
                                       startPoint: .top, endPoint: .bottom)
                    }
                } else { FpInkAtmosphere() }
            }.clipped().accessibilityHidden(true)
        }
    }

    private var playbackAction: some View {
        let position = vm.currentPosition(for: vm.currentEpisode)
        let fraction = vm.currentEpisode.flatMap { vm.progress(for: $0)?.progress }
            ?? vm.historyEntry?.progress ?? 0
        let layout = typeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4))
            : AnyLayout(HStackLayout(spacing: 12))
        return Button { play(vm.currentEpisode) } label: {
            layout {
                Label(playTitle, systemImage: FpIcons.playFill).fpFont(.title)
                    .frame(maxWidth: .infinity, alignment: .leading)
                if position > 0 {
                    Text(fpDuration(position)).fpFont(.body).monospacedDigit()
                }
            }
            .foregroundStyle(FpColor.cinemaAccent)
            .padding(.vertical, 10).frame(minHeight: 50)
            .overlay(alignment: .bottom) {
                if position > 0, fraction > 0 {
                    FpProgressLine(progress: fraction, tint: FpColor.cinemaAccent, thickness: 3)
                }
            }
            .contentShape(Rectangle())
        }.buttonStyle(FpCardButtonStyle())
    }

    private var synopsis: some View {
        VStack(alignment: .leading, spacing: FpSpacing.x1) {
            Button {
                withAnimation(FpMotion.animation(FpMotion.quick, reduceMotion: reduceMotion)) {
                    vm.descriptionExpanded.toggle()
                }
            } label: {
                HStack {
                    Text("简介").fpFont(.title).foregroundStyle(FpColor.text)
                    Spacer()
                    Image(systemName: FpIcons.chevronDown).font(.subheadline.weight(.medium))
                        .rotationEffect(.degrees(vm.descriptionExpanded ? 180 : 0))
                        .foregroundStyle(FpColor.text2)
                        .accessibilityHidden(true)
                }.frame(minHeight: 44).contentShape(Rectangle())
            }
            .buttonStyle(FpCardButtonStyle()).accessibilityLabel(vm.descriptionExpanded ? "收起简介" : "展开简介")
            Text(vm.displayItem.description).fpFont(.body).foregroundStyle(FpColor.text2)
                .lineSpacing(4).lineLimit(vm.descriptionExpanded ? nil : 3)
                .fixedSize(horizontal: false, vertical: true)
        }.padding(.horizontal, FpSpacing.x4)
    }

    private var playTitle: String {
        guard vm.currentPosition(for: vm.currentEpisode) > 0 else { return "播放" }
        return vm.episodes.count > 1 && vm.continueIndex > 0 ? "续播第 \(vm.continueIndex) 集" : "继续播放"
    }

    private var actionRow: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 72, maximum: 180), spacing: 6)], spacing: 6) {
            if source.supportsCloudCollections {
                let item = vm.displayItem
                let saved = registry.isCloudFavorite(item)
                DetailActionButton(icon: saved ? "bookmark.fill" : FpIcons.bookmark,
                                   title: "收藏", active: saved) {
                    gated {
                        Task { await registry.toggleCloudFavorite(source: source, item: item, toast: toast) }
                    }
                }
                .disabled(registry.cloudFavoriteRequests[item.id] != nil)
            } else if !source.usesCloudCollections {
                DetailActionButton(icon: vm.isFavorite ? "bookmark.fill" : FpIcons.bookmark,
                                   title: "收藏", active: vm.isFavorite) {
                    Task { await vm.toggleFavorite() }
                }
                .disabled(vm.favoriteBusy)
            }
            if vm.allowsLike {
                let episodeId = vm.reviewEpisodeId
                DetailActionButton(icon: vm.isLiked ? FpIcons.heartFill : FpIcons.heart,
                                   title: source.usesLocalVideoLikes ? "本机点赞" : "点赞",
                                   active: vm.isLiked, color: FpColor.accent) {
                    let action: () -> Void = { Task { await vm.toggleLike(episodeId: episodeId) } }
                    if source.videoLikeNeedsLogin { gated(action) } else { action() }
                }
                .disabled(vm.acting)
            }
            if vm.source.supports(Cap.follow)
                && (statusCode != 3 || vm.isFollowed || !vm.source.supports(Cap.reservation)) {
                DetailActionButton(
                    icon: vm.isFollowed ? FpIcons.bellFill : FpIcons.bell,
                    title: "追更",
                    active: vm.isFollowed,
                    color: FpColor.accent
                ) {
                    gated { Task { await vm.toggleFollow() } }
                }
                .disabled(vm.followBusy)
            }
            if vm.source.supports(Cap.reservation)
                && (!vm.source.supports(Cap.follow) || statusCode == 3 || vm.isReserved) {
                DetailActionButton(
                    icon: vm.isReserved ? FpIcons.bellFill : FpIcons.bell,
                    title: "预约",
                    active: vm.isReserved,
                    color: FpColor.accent
                ) {
                    gated { Task { await vm.toggleReservation() } }
                }
                .disabled(vm.reservationBusy)
            }
            if vm.source.supports(Cap.share) {
                DetailActionButton(icon: "square.and.arrow.up", title: "分享", active: false) {
                    Task {
                        if let link = await vm.shareLink() {
                            UIPasteboard.general.string = link
                            toast.show("分享链接已复制")
                        }
                    }
                }
            }
            if vm.source.supports(Cap.download) && vm.source.supports(Cap.play) {
                DetailActionButton(icon: FpIcons.download, title: "下载", active: false) {
                    showDownloads = true
                }
            }
            if commentsReady {
                let total = (vm.previewCommentTotal ?? 0)
                DetailActionButton(icon: FpIcons.comment,
                                   title: total > 0 ? "\(commentsTitle) \(fpCompact(Int64(total)))" : commentsTitle,
                                   active: false) {
                    openComments()
                }
            }
        }
        .padding(6)
        .background(FpColor.surfaceRaised, in: RoundedRectangle(cornerRadius: FpRadius.xl, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: FpRadius.xl, style: .continuous)
                .stroke(FpColor.divider, lineWidth: 1)
        )
        .padding(.horizontal, FpSpacing.x4)
    }

    private func statRow(_ values: EpisodeInteractions) -> some View {
        HStack(spacing: FpSpacing.x6) {
            if let count = values.plays { stat("播放", fpCompact(count)) }
            if let count = values.follows { stat("追剧", fpCompact(count)) }
            if let count = values.favorites { stat("作品收藏", fpCompact(count)) }
            if let categories = vm.stats?.categories, !categories.isEmpty {
                stat("分类", categories.prefix(2).joined(separator: " / "))
            }
        }
        .padding(.horizontal, FpSpacing.x4)
    }

    @ViewBuilder private func workShelf(_ title: String, items: [Item], loading: Bool, error: String?, album: Bool) -> some View {
        if source.supports(Cap.detail), loading || error != nil || !items.isEmpty {
            sectionRule
            VStack(alignment: .leading, spacing: FpSpacing.x2) {
                FpSectionHeader(title: title)
                if loading {
                    FpLoadingView(text: "正在加载…")
                } else if let error {
                    FpInlineError(message: error) { Task { await vm.loadShelf(album: album) } }
                } else {
                    ScrollView(.horizontal, showsIndicators: false) {
                        LazyHStack(alignment: .top, spacing: FpSpacing.x3) {
                            ForEach(items) { item in
                                if onPlay == nil {
                                    FpPosterCard(item: item) { navigation.openDetail(item) }
                                } else {
                                    NavigationLink {
                                        DetailView(source: source, library: library, itemId: item.id, initialTitle: item.title,
                                                   initialCover: item.cover, itemType: item.type, onPlay: onPlay)
                                    } label: {
                                        VStack(alignment: .leading, spacing: 6) {
                                            FpRemoteImage(url: item.cover, fallbackTitle: item.title)
                                            Text(item.title).fpFont(.body).lineLimit(2)
                                        }
                                        .frame(width: 116)
                                    }
                                    .buttonStyle(FpCardButtonStyle())
                                }
                            }
                        }
                        .padding(.horizontal, FpSpacing.x4)
                    }
                }
            }
        }
    }

    private func stat(_ title: String, _ value: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(value).fpFont(.title).foregroundStyle(FpColor.text)
            Text(title).fpFont(.micro).fontWeight(.regular).foregroundStyle(FpColor.text3)
        }
    }

    private func peopleNames(_ key: String) -> [String] {
        let rows = vm.displayItem.extra?.arr(key) ?? []
        var seen = Set<String>()
        return rows.compactMap { raw -> String? in
            let value: String
            if let text = raw as? String { value = text }
            else if let obj = raw as? JSONObject {
                value = obj.str("name").isEmpty ? obj.str("text") : obj.str("name")
            } else { return nil }
            let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty, seen.insert(trimmed).inserted else { return nil }
            return trimmed
        }
    }

    @ViewBuilder
    private var peopleSection: some View {
        let metaNames = Set(vm.displayItem.metaFields.flatMap { $0.values.map(\.text) })
        let actors = peopleNames("actors").filter { !metaNames.contains($0) }
        let roles = peopleNames("roles")
        if !actors.isEmpty || !roles.isEmpty {
            VStack(alignment: .leading, spacing: 8) {
                peopleRow("演员", names: actors)
                peopleRow("角色", names: roles)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .fpSurfaceCard(padding: 14)
            .padding(.horizontal, FpSpacing.x4)
        }
    }

    @ViewBuilder
    private func peopleRow(_ title: String, names: [String]) -> some View {
        if !names.isEmpty {
            HStack(alignment: .top, spacing: 10) {
                Text(title).fpFont(.micro).foregroundStyle(FpColor.text3)
                    .frame(width: 44, alignment: .leading).padding(.top, 8)
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 6) {
                        ForEach(names, id: \.self) { name in
                            Button(name) {
                                navigation.open(.person(userId: "", name: name))
                            }
                            .buttonStyle(FpButtonRowStyle())
                            .fpFont(.body).foregroundStyle(FpColor.accent)
                            .frame(minHeight: 36)
                        }
                    }
                }
            }
        }
    }

    @ViewBuilder
    private var directRelatedNovelSection: some View {
        let works = vm.relatedWorks
        if let novel = works?.novel {
            novelCard(novel)
        } else if let novel = vm.displayItem.extra?.obj("related_novel") {
            novelCard(novel)
        }
    }

    @ViewBuilder
    private var metaFieldsSection: some View {
        let rows = vm.displayItem.metaFields
        if !rows.isEmpty {
            VStack(alignment: .leading, spacing: 8) {
                ForEach(rows) { row in
                    HStack(alignment: .top, spacing: 10) {
                        Text(row.label)
                            .fpFont(.micro)
                            .foregroundStyle(FpColor.text3)
                            .frame(width: 66, alignment: .leading)
                            .padding(.top, 3)
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 6) {
                                ForEach(row.values, id: \.id) { value in
                                    if let target = value.target {
                                        Button(value.text) {
                                            navigation.openTarget(target, fallbackTitle: value.text)
                                        }
                                        .buttonStyle(FpButtonRowStyle())
                                        .fpFont(.body)
                                        .foregroundStyle(FpColor.accent)
                                        .frame(minHeight: 32)
                                    } else {
                                        Text(value.text)
                                            .fpFont(.body)
                                            .foregroundStyle(FpColor.text)
                                            .lineLimit(3)
                                            .fixedSize(horizontal: false, vertical: true)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .fpSurfaceCard(padding: 14)
            .padding(.horizontal, FpSpacing.x4)
        }
    }

    @ViewBuilder
    private var relatedWorksSection: some View {
        if vm.source.supports(Cap.relatedWorks),
           vm.loadingRelatedWorks || vm.relatedWorks != nil || vm.relatedWorksError != nil {
            sectionRule
            if vm.loadingRelatedWorks && vm.relatedWorks == nil {
                VStack(alignment: .leading, spacing: 8) {
                    FpSectionHeader(title: "相关作品")
                    FpLoadingView(text: "正在加载相关作品…")
                }
            } else if let error = vm.relatedWorksError, vm.relatedWorks == nil {
                FpInlineError(message: error) { Task { await vm.loadRelatedWorks() } }
            } else if let works = vm.relatedWorks {
                let seasons = works.adaptations.filter {
                    $0.kind == "season" && !$0.current && !$0.item.id.isEmpty
                }.map(\.item)
                let adaptations = works.adaptations.filter {
                    $0.kind != "season" && !$0.current && !$0.item.id.isEmpty
                }.map(\.item)
                if !seasons.isEmpty { groupShelf("作品系列", items: seasons) }
                if !adaptations.isEmpty { groupShelf("相关作品", items: adaptations) }
                if !works.comics.isEmpty { groupShelf("漫剧推荐", items: works.comics) }
                if !works.recommends.isEmpty { groupShelf("相关推荐", items: works.recommends) }
            }
        }
    }

    @ViewBuilder
    private var relatedGroupsSection: some View {
        let groups = vm.displayItem.relatedGroups
        if !groups.isEmpty {
            ForEach(groups) { group in
                groupShelf(group.title, items: group.items)
            }
        }
    }

    private func groupShelf(_ title: String, items: [Item]) -> some View {
        let visible = items.filter { !$0.id.isEmpty && $0.id != vm.itemId }
        return Group {
            if !visible.isEmpty {
                sectionRule
                VStack(alignment: .leading, spacing: FpSpacing.x2) {
                    FpSectionHeader(title: title)
                    ScrollView(.horizontal, showsIndicators: false) {
                        LazyHStack(alignment: .top, spacing: FpSpacing.x3) {
                            ForEach(visible) { item in
                                FpPosterCard(item: item, width: 132) {
                                    navigation.openDetail(item)
                                }
                            }
                        }
                        .padding(.horizontal, FpSpacing.x4)
                    }
                }
            }
        }
    }

    private func novelCard(_ novel: JSONObject) -> some View {
        let title = novel.str("title").isEmpty ? novel.str("short_title") : novel.str("title")
        return Group {
            if !title.isEmpty {
                sectionRule
                VStack(alignment: .leading, spacing: 8) {
                    FpSectionHeader(title: "原著小说")
                    VStack(alignment: .leading, spacing: 6) {
                        Text(title).fpFont(.title).foregroundStyle(FpColor.text)
                        let reads = novel.long("reads")
                        let status: String = {
                            switch novel.int("status", -1) {
                            case 0: return "已完结"
                            case 1: return "连载中"
                            case 3: return "已更新"
                            default: return ""
                            }
                        }()
                        let meta = [reads > 0 ? "\(fpCompact(reads)) 阅读" : "", status]
                            .filter { !$0.isEmpty }.joined(separator: " · ")
                        if !meta.isEmpty {
                            Text(meta).fpFont(.micro).foregroundStyle(FpColor.text3)
                        }
                        let tags = novel.strList("tags")
                        if !tags.isEmpty {
                            Text(tags.prefix(6).joined(separator: " · "))
                                .fpFont(.body).foregroundStyle(FpColor.text2)
                                .lineLimit(2)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .fpSurfaceCard(padding: 14)
                    .padding(.horizontal, FpSpacing.x4)
                }
            }
        }
    }

    private var episodeSection: some View {
        VStack(alignment: .leading, spacing: FpSpacing.x2) {
            let canBrowse = !vm.episodes.isEmpty || !vm.episodeCursor.isEmpty
            FpSectionHeader(title: "选集", actionTitle: canBrowse ? "全部剧集" : "",
                            action: canBrowse ? { showAllEpisodes = true } : nil)
            if vm.episodes.isEmpty {
                if vm.loadingEpisodes {
                    FpLoadingView(text: "正在加载剧集…")
                } else if let error = vm.episodesError {
                    FpInlineError(message: error) { Task { await vm.loadEpisodePage(reset: vm.episodeCursor.isEmpty) } }
                } else if !canBrowse {
                    Text("暂无剧集").fpFont(.body).foregroundStyle(FpColor.text3)
                        .padding(.horizontal, FpSpacing.x4)
                } else {
                    Button("加载剧集") { Task { await vm.loadEpisodePage(reset: false) } }
                        .buttonStyle(FpSecondaryButtonStyle())
                        .padding(.horizontal, FpSpacing.x4)
                }
            } else {
                let ordered = Episode.ordered(vm.episodes)
                let start = ordered.firstIndex { $0.id == vm.currentEpisode?.id } ?? 0
                let first = min(start, max(0, ordered.count - 3))
                VStack(spacing: 0) {
                    ForEach(ordered.dropFirst(first).prefix(3)) { episode in
                        programLine(episode)
                    }
                }.padding(.horizontal, FpSpacing.x4)
            }
        }
    }

    private func programLine(_ episode: Episode) -> some View {
        let selected = episode.id == vm.currentEpisode?.id
        let watched = vm.isWatched(episode)
        let progress = vm.progressFraction(for: episode)
        return Button { play(episode) } label: {
            HStack(spacing: 12) {
                if episode.index > 0 && !episode.title.isEmpty {
                    Text(String(format: "%02d", episode.index)).fpFont(.body).monospacedDigit()
                        .foregroundStyle(selected ? FpColor.accent : FpColor.text3)
                }
                Text(episode.displayTitle).fpFont(.body).fontWeight(selected ? .bold : .regular)
                    .foregroundStyle(selected ? FpColor.accent : FpColor.text)
                    .multilineTextAlignment(.leading).frame(maxWidth: .infinity, alignment: .leading)
                if episode.durationSec > 0 {
                    Text(fpDuration(Int64(min(episode.durationSec, Int.max / 1000)) * 1000)).fpFont(.micro)
                        .monospacedDigit().foregroundStyle(FpColor.text3)
                }
                Image(systemName: selected ? FpIcons.playFill : watched ? FpIcons.check : FpIcons.play)
                    .foregroundStyle(selected ? FpColor.accent : watched ? FpColor.text3 : FpColor.text2)
                    .accessibilityHidden(true)
            }
            .frame(minHeight: 48).padding(.vertical, 2).contentShape(Rectangle())
            .overlay(alignment: .bottom) {
                if progress > 0 && progress < 0.98 {
                    FpProgressLine(progress: progress, tint: selected ? FpColor.accent : FpColor.text2, thickness: 2)
                } else { Divider().overlay(FpColor.divider) }
            }
        }.buttonStyle(FpCardButtonStyle())
        .accessibilityLabel(episode.displayTitle)
        .accessibilityValue(watched ? "已看" : (progress > 0 ? "已看 \(Int(progress * 100))%" : ""))
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    private var commentsSection: some View {
        VStack(alignment: .leading, spacing: FpSpacing.x2) {
            if vm.source.supports(Cap.comments) {
                HStack {
                    Text(commentsTitle).fpFont(.title).foregroundStyle(FpColor.text)
                        .accessibilityAddTraits(.isHeader)
                    Spacer()
                    Button {
                        openComments()
                    } label: {
                        HStack(spacing: 2) {
                            Text(vm.previewCommentTotal.map { "全部 \($0) 条" } ?? "打开\(commentsTitle)")
                                .fpFont(.body)
                            Image(systemName: FpIcons.chevronRight).font(.system(size: 11, weight: .semibold))
                                .accessibilityHidden(true)
                        }
                        .foregroundStyle(FpColor.text3)
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(FpCardButtonStyle())
                }
                .padding(.horizontal, FpSpacing.x4)
                if let error = vm.reviewError {
                    FpInlineError(message: error) { Task { await vm.reloadCommentsPreview() } }
                } else if vm.previewComments.isEmpty {
                    Text(vm.previewCommentTotal == nil ? "正在加载\(commentsTitle)…" : "还没有\(commentsTitle)")
                        .fpFont(.body).foregroundStyle(FpColor.text3)
                        .padding(.horizontal, FpSpacing.x4)
                } else {
                    ForEach(vm.previewComments.prefix(4)) { comment in
                        CommentRowView(comment: comment, onLike: nil, onDelete: nil, onReply: nil)
                            .padding(.horizontal, FpSpacing.x4)
                    }
                }
            }
        }
    }

    private var skeleton: some View {
        VStack(spacing: FpSpacing.x3) {
            FpSkeleton(height: 160)
                .padding(.horizontal, FpSpacing.x4)
            FpSkeleton(height: 24).frame(width: 200)
            FpSkeleton(height: 14).frame(width: 280)
            FpSkeleton(height: 44)
                .padding(.horizontal, FpSpacing.x4)
            Spacer()
        }
        .padding(.top, FpSpacing.x6)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("正在加载详情")
    }

    private var statusCode: Int { vm.stats.flatMap { $0.status > 0 ? $0.status : nil } ?? vm.displayItem.extraInt("status") }

    private var statusLine: String {
        switch statusCode {
        case 1: return "连载中"
        case 2: return "已完结"
        case 3: return "待上线"
        default: return vm.displayItem.badges.first ?? ""
        }
    }

    private var metaLine: String {
        var parts = vm.displayItem.detailMetadata
        if !statusLine.isEmpty { parts.append(statusLine) }
        let episodeCount = max(vm.displayItem.episodeCount, vm.stats?.episodeCount ?? 0)
        if episodeCount > 0 { parts.append("全 \(episodeCount) 集") }
        if !vm.displayItem.scoreText.isEmpty { parts.append("\(vm.displayItem.scoreText) 分") }
        if !vm.displayItem.updatedAt.isEmpty { parts.append("更新 \(vm.displayItem.updatedAt)") }
        return parts.joined(separator: " · ")
    }

    private func load() async {
        await vm.load(toast: toast, registry: registry)
    }

    private func play(_ episode: Episode?) {
        guard vm.canPlay else { return }
        let request = vm.playRequest(for: episode)
        if let onPlay { onPlay(request) } else { player.open(request) }
    }

    private var commentsReady: Bool {
        vm.source.supports(Cap.comments)
            && (!vm.source.detailCommentsRequireEpisode() || !vm.reviewEpisodeId.isEmpty)
    }

    private var commentsTitle: String {
        vm.source.detailCommentsKind() == "review" ? "剧评" : "评论"
    }

    private func openComments() {
        guard commentsReady else { return }
        showComments = true
    }

    private func gated(_ action: @escaping () -> Void) {
        if vm.source.supports(Cap.auth), registry.account.loggedIn != true {
            afterLogin = action
            showLogin = true
        } else {
            action()
        }
    }
}

struct DetailActionButton: View {
    let icon: String
    let title: String
    var active: Bool
    var color: Color = FpColor.accent
    var action: () -> Void

    private var selectedTitle: String {
        switch title {
        case "收藏", "收藏作品": return "已收藏"
        case "本机点赞": return "本机已赞"
        case "点赞": return "已点赞"
        default: return "已\(title)"
        }
    }

    var body: some View {
        Button(action: action) {
            VStack(spacing: 5) {
                Image(systemName: icon)
                    .font(.system(size: 18, weight: .semibold))
                    .foregroundStyle(active ? FpColor.onAccent : FpColor.text2)
                    .frame(height: 22)
                    .accessibilityHidden(true)
                Text(active ? selectedTitle : title)
                    .fpFont(.micro).fontWeight(active ? .semibold : .medium)
                    .foregroundStyle(active ? FpColor.onAccent : FpColor.text2)
                    .lineLimit(2)
                    .multilineTextAlignment(.center)
                    .minimumScaleFactor(0.85)
            }
            .frame(maxWidth: .infinity, minHeight: 62)
            .padding(.vertical, 5)
            .padding(.horizontal, 4)
            .background(active ? FpColor.accent : Color.clear,
                        in: RoundedRectangle(cornerRadius: FpRadius.md, style: .continuous))
            .contentShape(Rectangle())
        }
        .buttonStyle(FpCardButtonStyle())
        .accessibilityLabel(title)
        .accessibilityValue(active ? "已选中" : "未选中")
        .accessibilityAddTraits(active ? .isSelected : [])
    }
}

struct EpisodeCell: View {
    let episode: Episode
    let current: Bool
    let watched: Bool
    var resumeProgress: Double = 0
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Text(episode.index > 0 ? String(episode.index) : episode.displayTitle)
                .fpFont(.body).fontWeight(current ? .bold : .medium).monospacedDigit()
                .lineLimit(2).multilineTextAlignment(.center)
                .foregroundStyle(current ? FpColor.onAccent : watched ? FpColor.text3 : FpColor.text)
                .padding(.horizontal, 4).padding(.vertical, 6)
                .frame(maxWidth: .infinity, minHeight: 48)
                .background(current ? FpColor.accent : FpColor.surfaceRaised,
                            in: RoundedRectangle(cornerRadius: FpRadius.sm, style: .continuous))
                .overlay(alignment: .bottom) {
                    if resumeProgress > 0 && resumeProgress < 0.98 {
                        FpProgressLine(progress: resumeProgress,
                                       tint: current ? FpColor.onAccent : FpColor.accent, thickness: 2)
                            .padding(.horizontal, current ? 9 : 4).padding(.bottom, 5)
                    }
                }
                .overlay(alignment: .topTrailing) {
                    if watched && !current {
                        Image(systemName: FpIcons.check).font(.system(size: 8, weight: .semibold))
                            .foregroundStyle(FpColor.text3).padding(5).accessibilityHidden(true)
                    }
                }
                .contentShape(Rectangle())
        }
        .buttonStyle(FpCardButtonStyle())
        .accessibilityLabel(episode.displayTitle)
        .accessibilityAddTraits(current ? .isSelected : [])
        .accessibilityValue(current ? "当前集" : (watched ? "已看" : ""))
    }
}

struct EpisodeListSheet: View {
    @ObservedObject var vm: DetailViewModel
    let onSelect: (Episode) -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        EpisodeBrowser(title: "全部剧集", episodes: vm.episodes, current: vm.currentEpisode,
                       total: vm.displayItem.episodeCount, hasMore: !vm.episodeCursor.isEmpty,
                       loading: vm.loadingEpisodes, error: vm.episodesError,
                       watched: { vm.isWatched($0) }, progress: { vm.progressFraction(for: $0) },
                       onSelect: onSelect,
                       onLoad: { Task { await vm.loadEpisodePage(reset: vm.episodeCursor.isEmpty) } },
                       onClose: { dismiss() })
            .background(FpColor.bg.ignoresSafeArea())
    }
}

struct EpisodeBrowser: View {
    let title: String
    let episodes: [Episode]
    let current: Episode?
    let total: Int
    let hasMore: Bool
    let loading: Bool
    let error: String?
    let watched: (Episode) -> Bool
    var progress: (Episode) -> Double = { _ in 0 }
    let onSelect: (Episode) -> Void
    let onLoad: () -> Void
    let onClose: () -> Void
    var onSeries: (() -> Void)? = nil
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.fpFontScale) private var fontScale
    @State private var group = 0
    @State private var sortedDesc = false
    @State private var scrollToTopToken = 0
    @State private var centerCurrentToken = 0
    @ScaledMetric(relativeTo: .body) private var cellWidth: CGFloat = 52
    private let groupSize = 24
    private var scaledCellWidth: CGFloat { cellWidth * CGFloat(fontScale) }

    private var orderedEpisodes: [Episode] {
        let base = Episode.ordered(episodes)
        return sortedDesc ? Array(base.reversed()) : base
    }
    private var groupCount: Int { (episodes.count + groupSize - 1) / groupSize }
    private var currentGroup: Int? {
        guard let id = current?.id, let index = orderedEpisodes.firstIndex(where: { $0.id == id }) else { return nil }
        return index / groupSize
    }
    private var visibleEpisodes: ArraySlice<Episode> {
        let ordered = orderedEpisodes
        let start = min(ordered.count, group * groupSize)
        return ordered[start..<min(start + groupSize, ordered.count)]
    }

    private var subtitle: String {
        let count = max(total, episodes.count)
        let summary = count == 0 ? "" : hasMore && total <= episodes.count ? "已加载 \(count) 集" : "共 \(count) 集"
        return [current?.displayTitle ?? "", summary].filter { !$0.isEmpty }.joined(separator: "  /  ")
    }

    var body: some View {
        VStack(spacing: FpSpacing.x2) {
            FpSheetHeader(title: title, subtitle: subtitle, onClose: onClose)
            if let onSeries {
                Button(action: onSeries) {
                    Label("作品系列", systemImage: FpIcons.series)
                        .fpFont(.body)
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                        .contentShape(Rectangle())
                }
                .buttonStyle(FpCardButtonStyle())
                .padding(.horizontal, FpSpacing.x4)
            }
            HStack(spacing: 0) {
                if groupCount > 1 {
                    rangeSelector
                } else {
                    Spacer(minLength: 0)
                }
                if episodes.count > 1 {
                    Button {
                        sortedDesc.toggle()
                        jumpToCurrent()
                    } label: {
                        Text(sortedDesc ? "正序" : "倒序")
                            .fpFont(.body)
                            .foregroundStyle(FpColor.accent)
                            .padding(.horizontal, 12)
                            .frame(minHeight: 44)
                    }
                    .buttonStyle(FpCardButtonStyle())
                    .accessibilityLabel(sortedDesc ? "切换为正序" : "切换为倒序")
                }
                if let currentGroup, currentGroup != group {
                    FpIconButton(icon: FpIcons.scope, label: "定位当前集", tint: FpColor.accent) { jumpToCurrent() }
                        .padding(.trailing, FpSpacing.x2)
                }
            }
            ScrollViewReader { proxy in
                ScrollView {
                    Color.clear.frame(height: 0).id("episode-grid-top")
                    if !episodes.isEmpty {
                        LazyVGrid(columns: [GridItem(.adaptive(minimum: scaledCellWidth), spacing: FpSpacing.x2)],
                                  spacing: FpSpacing.x2) {
                            ForEach(visibleEpisodes) { episode in
                                EpisodeCell(episode: episode, current: current?.id == episode.id,
                                            watched: watched(episode),
                                            resumeProgress: progress(episode)) { onSelect(episode) }
                                    .id(episode.id)
                            }
                        }
                        .padding(.horizontal, FpSpacing.x4).padding(.top, FpSpacing.x2)
                    }
                    if loading {
                        FpLoadingView(text: "正在加载剧集…")
                    } else if let error {
                        FpInlineError(message: error, retry: onLoad)
                    } else if hasMore && group >= groupCount - 1 {
                        Button("加载更多剧集", action: onLoad)
                            .buttonStyle(FpSecondaryButtonStyle()).padding(FpSpacing.x4)
                    } else if episodes.isEmpty {
                        FpStateView(icon: FpIcons.empty, title: "暂无剧集")
                    }
                }
                .onAppear {
                    jumpToCurrent()
                }
                .onChange(of: current?.id) { _ in
                    jumpToCurrent()
                }
                .onChange(of: scrollToTopToken) { _ in
                    // Only an explicit range-chip tap scrolls to the range
                    // start. Locating the current episode must center its cell.
                    DispatchQueue.main.async {
                        proxy.scrollTo("episode-grid-top", anchor: .top)
                    }
                }
                .onChange(of: centerCurrentToken) { _ in
                    DispatchQueue.main.async {
                        DispatchQueue.main.async {
                            if let current, currentGroup == group {
                                proxy.scrollTo(current.id, anchor: .center)
                            }
                        }
                    }
                }
                .onChange(of: episodes.count) { _ in
                    // Appending pages must not snap the user away from the
                    // group they are browsing; only clamp the page range.
                    group = min(group, max(0, groupCount - 1))
                }
                .onChange(of: sortedDesc) { _ in group = 0 }
            }
        }
        .onChange(of: groupCount) { count in group = min(group, max(0, count - 1)) }
        .onChange(of: currentGroup) { target in
            if let target {
                group = target
                centerCurrentToken &+= 1
            }
        }
    }

    private var rangeSelector: some View {
        ScrollViewReader { proxy in
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: FpSpacing.x2) {
                    ForEach(0..<groupCount, id: \.self) { index in
                        let first = index * groupSize + 1
                        let last = min(episodes.count, first + groupSize - 1)
                        Button {
                            group = index
                            scrollToTopToken &+= 1
                        } label: {
                            Text("\(first)–\(last)").fpFont(.body).monospacedDigit()
                                .foregroundStyle(index == group ? FpColor.accent : FpColor.text2)
                                .padding(.horizontal, 12).frame(minHeight: 44)
                                .fpSelection(index == group)
                        }
                        .buttonStyle(FpCardButtonStyle()).id(index)
                        .accessibilityLabel("第 \(first) 至 \(last) 集")
                    }
                }
                .padding(.horizontal, FpSpacing.x4)
            }
            .onAppear { proxy.scrollTo(group, anchor: .center) }
            .onChange(of: group) { index in
                withAnimation(FpMotion.animation(FpMotion.quick, reduceMotion: reduceMotion)) {
                    proxy.scrollTo(index, anchor: .center)
                }
            }
        }
    }

    private func jumpToCurrent() {
        if let currentGroup {
            group = currentGroup
            centerCurrentToken &+= 1
        }
    }
}

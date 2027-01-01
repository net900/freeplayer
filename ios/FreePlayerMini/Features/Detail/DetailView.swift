import SwiftUI
import Combine

struct DetailSeasonTab: Identifiable, Equatable {
    let id: String
    let label: String
    var current: Bool
    let upcoming: Bool
    let statusText: String
    let episodeCount: Int
}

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
    @Published private(set) var detailSeasons: [DetailSeasonTab] = []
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
    private(set) var itemId: String
    private let initialItemId: String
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
        self.initialItemId = itemId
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
            if itemId == initialItemId {
                if detail.cover.isEmpty { detail.cover = initialCover }
                if detail.title.isEmpty { detail.title = initialTitle }
            }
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
            if source.supports(Cap.like), !source.usesLocalVideoLikes {
                isLiked = false
                episodeLikes = EpisodeInteractions(liked: false)
            }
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
            detailSeasons = works.map { makeDetailSeasons($0, currentId: itemId) } ?? []
        } catch {
            guard !Task.isCancelled, registry?.active === source,
                  (error as? SourceError)?.isUnsupported != true else { return }
            relatedWorksError = (error as? SourceError)?.message ?? "相关作品加载失败"
        }
    }

    private func makeDetailSeasons(_ works: RelatedWorks, currentId: String) -> [DetailSeasonTab] {
        var seen = Set<String>()
        let rows = works.adaptations.filter { row in
            row.kind == "season" && !row.item.id.isEmpty && seen.insert(row.item.id).inserted
        }
        let sorted = rows.sorted { left, right in
            let l = left.item.extraInt("season_index")
            let r = right.item.extraInt("season_index")
            let lo = l > 0 ? l : Int.max
            let ro = r > 0 ? r : Int.max
            return lo < ro
        }
        return sorted.enumerated().map { index, row in
            let item = row.item
            var label = row.label.trimmingCharacters(in: .whitespacesAndNewlines)
            if label.isEmpty {
                let seasonIndex = item.extraInt("season_index")
                label = seasonIndex > 0 ? "第\(seasonIndex)季" : (item.title.isEmpty ? "第\(index + 1)季" : item.title)
            }
            let status = item.extraString("status_text").trimmingCharacters(in: .whitespacesAndNewlines)
            let badgeStatus = item.badges.first {
                $0.contains("上线") || $0.contains("完结") || $0.contains("更新")
            } ?? ""
            let statusText = status.isEmpty ? badgeStatus : status
            let release = item.extraString("release_status").lowercased()
            let upcoming = item.extraBool("upcoming") || release == "upcoming"
                || statusText.contains("未上线") || statusText.contains("待上线")
            return DetailSeasonTab(
                id: item.id,
                label: label,
                current: row.current || item.id == currentId,
                upcoming: upcoming,
                statusText: statusText,
                episodeCount: item.episodeCount
            )
        }
    }

    func switchSeason(_ tab: DetailSeasonTab, toast: ToastCenter, registry: SourceRegistry) async {
        guard tab.id != itemId else { return }
        itemId = tab.id
        detailSeasons = detailSeasons.map { season in
            var copy = season
            copy.current = season.id == tab.id
            return copy
        }
        item = nil
        episodes = []
        episodeCursor = ""
        visitedEpisodeCursors.removeAll()
        episodesError = nil
        episodeProgress = [:]
        historyEntry = nil
        stats = nil
        series = []
        relatedItems = []
        relatedWorks = nil
        relatedWorksError = nil
        seriesError = nil
        relatedError = nil
        reviewError = nil
        previewComments = []
        previewCommentTotal = nil
        await load(toast: toast, registry: registry)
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
    @State private var rejectedHeroPaths: Set<String> = []
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.fpDisplay) private var display
    @Environment(\.colorScheme) private var scheme
    @State private var episodeGroup = 0
    @State private var episodeDescending = false
    @State private var episodeUserBrowsing = false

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
        GeometryReader { geo in
            ZStack(alignment: .top) {
                Group {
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
                        .padding(.top, 56)
                    } else {
                        content(width: geo.size.width, safeTop: geo.safeAreaInsets.top)
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)

                detailTopControls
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
        .task(id: vm.allowsLike ? EpisodeReference(itemId: vm.itemId, episodeId: vm.reviewEpisodeId) : nil) {
            await vm.loadEpisodeInteractions(episodeId: vm.reviewEpisodeId)
        }
        .onChange(of: vm.item?.id) { _ in
            episodeGroup = 0
            episodeDescending = false
            episodeUserBrowsing = false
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
            if loggedIn {
                Task {
                    await vm.refreshAccountMetadata()
                    await vm.loadCloudSocial()
                    if source.usesCloudCollections {
                        await registry.refreshCloudFavorite(source: source, itemId: vm.itemId)
                    }
                }
            } else {
                Task { await vm.refreshAccountMetadata() }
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

    private func content(width: CGFloat, safeTop: CGFloat) -> some View {
        ScrollView {
            VStack(spacing: 0) {
                detailHero(width: width, safeTop: safeTop)
                VStack(alignment: .leading, spacing: FpSpacing.x5) {
                    if vm.canPlay {
                        playbackAction
                            .padding(.top, FpSpacing.x2)
                    }
                    actionRow
                    if vm.detailSeasons.count > 1 {
                        seasonTabsSection
                    }
                    if source.supports(Cap.episodes) && source.supports(Cap.play)
                        && (vm.episodes.count != 1 || !vm.episodeCursor.isEmpty
                            || vm.displayItem.episodeCount > 1) {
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
        .ignoresSafeArea(edges: .top)
    }

    private var detailTopControls: some View {
        let overHero = vm.item != nil
        return HStack(spacing: FpSpacing.x2) {
            detailTopButton(icon: FpIcons.back, label: "返回", overHero: overHero) { dismiss() }
            Spacer(minLength: FpSpacing.x2)
            if onPlay == nil && source.supports(Cap.search) {
                detailTopButton(icon: FpIcons.search, label: "搜索", overHero: overHero) {
                    navigation.open(.search)
                }
            }
        }
        .padding(.horizontal, FpSpacing.x3)
        .padding(.top, FpSpacing.x1)
    }

    private func detailTopButton(icon: String, label: String, overHero: Bool,
                                 action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon)
                .font(.system(size: 17, weight: .semibold))
                .foregroundStyle(overHero ? Color.white : FpColor.text)
                .frame(width: 44, height: 44)
                .background {
                    if overHero {
                        Circle().fill(Color.black.opacity(0.36))
                    }
                }
                .overlay {
                    if overHero {
                        Circle().strokeBorder(Color.white.opacity(0.16), lineWidth: 0.8)
                    }
                }
                .contentShape(Rectangle())
        }
        .buttonStyle(FpCardButtonStyle())
        .accessibilityLabel(label)
    }

    private var sectionRule: some View {
        Rectangle().fill(FpColor.divider).frame(height: 1)
            .padding(.horizontal, FpSpacing.x4).accessibilityHidden(true)
    }

    private func heroArtworkPath(_ item: Item) -> String? {
        let backdrop = item.extraString("backdrop")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        if !backdrop.isEmpty, !rejectedHeroPaths.contains(backdrop),
           (display.landscape() || backdrop != item.cover),
           FpArtwork.validURL(backdrop) != nil {
            return backdrop
        }
        if display.landscape(), !item.cover.isEmpty, !rejectedHeroPaths.contains(item.cover),
           FpArtwork.validURL(item.cover) != nil {
            return item.cover
        }
        return nil
    }

    private func detailHero(width: CGFloat, safeTop: CGFloat) -> some View {
        let item = vm.displayItem
        let widePath = heroArtworkPath(item)
        let compact = width < 600
        let hasCover = !item.cover.isEmpty && !typeSize.isAccessibilitySize
        let posterWidth: CGFloat
        let stageHeight: CGFloat
        if widePath != nil {
            let height = min(max(width * (compact ? 9.0 / 16.0 : 0.5), compact ? 190 : 240),
                             compact ? 300 : 420)
            stageHeight = height + safeTop
            posterWidth = 0
        } else if hasCover {
            posterWidth = compact ? min(max(width * 0.30, 96), 124) : 144
            stageHeight = safeTop + 58 + posterWidth * 1.5 + 12
        } else {
            posterWidth = 0
            stageHeight = safeTop + 56
        }
        let tint = FpColor.bg
        let topShade = scheme == .dark ? Color.black.opacity(0.42) : Color.black.opacity(0.26)
        return VStack(alignment: .leading, spacing: 0) {
            ZStack(alignment: .center) {
                if hasCover {
                    FpFillImage(url: item.cover, maximumCropScale: 2.2)
                        .frame(width: width, height: stageHeight)
                        .clipped()
                        .blur(radius: 30)
                        .opacity(widePath == nil ? 0.42 : 0.26)
                } else {
                    tint
                        .frame(width: width, height: stageHeight)
                }
                if let widePath {
                    FpFillImage(url: widePath,
                                onInvalidBanner: { rejectedHeroPaths = rejectedHeroPaths.union([widePath]) },
                                maximumCropScale: 1.35)
                        .frame(width: width, height: stageHeight)
                        .clipped()
                } else if hasCover {
                    FpRemoteImage(url: item.cover, ratio: 2.0 / 3.0, fallbackTitle: item.title)
                        .frame(width: posterWidth)
                        .clipShape(RoundedRectangle(cornerRadius: FpRadius.lg, style: .continuous))
                        .overlay {
                            RoundedRectangle(cornerRadius: FpRadius.lg, style: .continuous)
                                .strokeBorder(Color.white.opacity(0.14), lineWidth: 1)
                                .allowsHitTesting(false)
                        }
                        .shadow(color: .black.opacity(0.42), radius: 18, y: 10)
                        .padding(.top, safeTop + 58)
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
                        .accessibilityHidden(true)
                }
                LinearGradient(
                    stops: [
                        .init(color: topShade, location: 0),
                        .init(color: Color.black.opacity(0.06), location: 0.42),
                        .init(color: tint.opacity(0.24), location: 0.74),
                        .init(color: tint, location: 1),
                    ],
                    startPoint: .top, endPoint: .bottom
                )
                .frame(width: width, height: stageHeight)
                .allowsHitTesting(false)
            }
            .frame(width: width, height: stageHeight)
            .clipped()

            VStack(alignment: .leading, spacing: FpSpacing.x2) {
                if !item.badges.isEmpty || !item.tags.isEmpty {
                    HStack(spacing: 6) {
                        ForEach(Array(item.badges.prefix(2)), id: \.self) { badge in
                            Text(badge)
                                .fpFont(.micro).fontWeight(.semibold)
                                .foregroundStyle(FpColor.text)
                                .padding(.horizontal, 9)
                                .frame(minHeight: 26)
                                .background(FpColor.surfaceStrong, in: Capsule())
                                .overlay(Capsule().strokeBorder(FpColor.divider, lineWidth: 0.8))
                        }
                        ForEach(Array(item.tags.prefix(3)), id: \.self) { tag in
                            Text(tag)
                                .fpFont(.micro)
                                .foregroundStyle(FpColor.accent)
                                .lineLimit(1)
                        }
                    }
                }
                Text(item.title)
                    .fpFont(width > 600 ? .marquee : .display)
                    .foregroundStyle(FpColor.text)
                    .lineLimit(3)
                    .minimumScaleFactor(0.82)
                    .multilineTextAlignment(.leading)
                    .accessibilityAddTraits(.isHeader)
                if !metaLine.isEmpty {
                    Text(metaLine)
                        .fpFont(.body)
                        .foregroundStyle(FpColor.text2)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .frame(maxWidth: 760, alignment: .leading)
            .padding(.horizontal, FpSpacing.x4)
            .padding(.top, FpSpacing.x1)
            .padding(.bottom, FpSpacing.x3)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .accessibilityElement(children: .contain)
    }

    private var playbackAction: some View {
        let position = vm.currentPosition(for: vm.currentEpisode)
        let fraction = vm.currentEpisode.flatMap { vm.progress(for: $0)?.progress }
            ?? vm.historyEntry?.progress ?? 0
        return Button { play(vm.currentEpisode) } label: {
            HStack(spacing: FpSpacing.x3) {
                ZStack {
                    Circle().fill(FpColor.onAccent.opacity(0.14))
                    Image(systemName: FpIcons.playFill)
                        .font(.system(size: 16, weight: .bold))
                        .foregroundStyle(FpColor.onAccent)
                        .offset(x: 1)
                }
                .frame(width: 38, height: 38)

                VStack(alignment: .leading, spacing: 2) {
                    Text(playTitle)
                        .fpFont(.title).fontWeight(.bold)
                        .foregroundStyle(FpColor.onAccent)
                        .lineLimit(1)
                    if position > 0 {
                        Text("上次看到 \(fpDuration(position))")
                            .fpFont(.micro).monospacedDigit()
                            .foregroundStyle(FpColor.onAccent.opacity(0.72))
                    } else if !source.record.name.isEmpty {
                        Text(source.record.name)
                            .fpFont(.micro).lineLimit(1)
                            .foregroundStyle(FpColor.onAccent.opacity(0.72))
                    }
                }
                Spacer(minLength: FpSpacing.x2)
                Image(systemName: FpIcons.chevronRight)
                    .font(.system(size: 14, weight: .bold))
                    .foregroundStyle(FpColor.onAccent.opacity(0.72))
                    .accessibilityHidden(true)
            }
            .padding(.horizontal, FpSpacing.x4)
            .padding(.vertical, 12)
            .frame(minHeight: 64)
            .background {
                LinearGradient(colors: [FpColor.accent, FpColor.accent.opacity(0.86)],
                               startPoint: .topLeading, endPoint: .bottomTrailing)
            }
            .clipShape(RoundedRectangle(cornerRadius: FpRadius.lg, style: .continuous))
            .overlay(alignment: .bottom) {
                if position > 0, fraction > 0 {
                    FpProgressLine(progress: min(1, max(0, fraction)),
                                   tint: FpColor.onAccent, thickness: 3)
                        .padding(.horizontal, FpRadius.lg)
                }
            }
            .contentShape(RoundedRectangle(cornerRadius: FpRadius.lg, style: .continuous))
        }
        .buttonStyle(FpCardButtonStyle())
        .padding(.horizontal, FpSpacing.x4)
        .accessibilityLabel(playTitle)
        .accessibilityValue(position > 0 ? "上次看到 \(fpDuration(position))" : "")
    }

    private var synopsis: some View {
        VStack(alignment: .leading, spacing: FpSpacing.x1) {
            Button {
                withAnimation(FpMotion.animation(FpMotion.quick, reduceMotion: reduceMotion)) {
                    vm.descriptionExpanded.toggle()
                }
            } label: {
                HStack {
                    Text("简介").fpFont(.section).foregroundStyle(FpColor.text)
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
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: FpSpacing.x2) {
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
            .padding(.horizontal, FpSpacing.x4)
            .padding(.vertical, 2)
        }
    }

    private func statRow(_ values: EpisodeInteractions) -> some View {
        HStack(spacing: FpSpacing.x6) {
            if let count = values.plays { stat("播放", fpCompact(count)) }
            if let count = values.follows { stat("追剧", fpCompact(count)) }
            if let count = values.favorites { stat("收藏", fpCompact(count)) }
            if let categories = vm.stats?.categories, !categories.isEmpty {
                stat("分类", categories.prefix(2).joined(separator: " / "))
            }
        }
        .padding(.horizontal, FpSpacing.x4)
    }

    private var shelfColumns: [GridItem] {
        let minimum: CGFloat = display.landscape() ? 156
            : (typeSize.isAccessibilitySize ? 128 : 104)
        let maximum: CGFloat = display.landscape() ? 300 : 176
        return [GridItem(.adaptive(minimum: minimum, maximum: maximum),
                         spacing: FpSpacing.x3, alignment: .top)]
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
                    LazyVGrid(columns: shelfColumns, spacing: FpSpacing.x4) {
                        ForEach(items) { item in
                            if onPlay == nil {
                                FpPosterCard(item: item, width: nil,
                                             previewEnabled: source.uiManifest.display.hoverPreview,
                                             previewMuted: source.uiManifest.display.previewMuted) {
                                    navigation.openDetail(item)
                                }
                            } else {
                                NavigationLink {
                                    DetailView(source: source, library: library, itemId: item.id, initialTitle: item.title,
                                               initialCover: item.cover, itemType: item.type, onPlay: onPlay)
                                } label: {
                                    VStack(alignment: .leading, spacing: 6) {
                                        FpRemoteImage(url: item.cover, ratio: display.coverAspectRatio,
                                                      fallbackTitle: item.title)
                                        Text(item.title).fpFont(.body).lineLimit(2)
                                            .frame(maxWidth: .infinity, alignment: .leading)
                                    }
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

    /// The album shelf above already owns "作品系列" when the source supports
    /// it; relatedWorks often repeats the same season list under the same
    /// title. Suppress that duplicate while still keeping it as a fallback if
    /// the album shelf is unsupported/empty.
    private var albumSeriesAvailable: Bool {
        source.supports(Cap.album) && (vm.loadingSeries || vm.seriesError != nil || !vm.series.isEmpty)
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
                if !seasons.isEmpty && !albumSeriesAvailable && vm.detailSeasons.count <= 1 {
                    groupShelf("作品系列", items: seasons)
                }
                if !adaptations.isEmpty { groupShelf("相关作品", items: adaptations) }
                if !works.comics.isEmpty { groupShelf("漫剧推荐", items: works.comics) }
                if !works.recommends.isEmpty { groupShelf("相关推荐", items: works.recommends) }
            }
        }
    }

    @ViewBuilder
    private var relatedGroupsSection: some View {
        let groups = vm.displayItem.relatedGroups.filter { group in
            !(group.title == "作品系列" && albumSeriesAvailable)
        }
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
                    LazyVGrid(columns: shelfColumns, spacing: FpSpacing.x4) {
                        ForEach(visible) { item in
                            if onPlay == nil {
                                FpPosterCard(item: item, width: nil,
                                             previewEnabled: source.uiManifest.display.hoverPreview,
                                             previewMuted: source.uiManifest.display.previewMuted) {
                                    navigation.openDetail(item)
                                }
                            } else {
                                NavigationLink {
                                    DetailView(source: source, library: library, itemId: item.id,
                                               initialTitle: item.title, initialCover: item.cover,
                                               itemType: item.type, onPlay: onPlay)
                                } label: {
                                    VStack(alignment: .leading, spacing: 6) {
                                        FpRemoteImage(url: item.cover, ratio: display.coverAspectRatio,
                                                      fallbackTitle: item.title)
                                        Text(item.title).fpFont(.body).lineLimit(2)
                                            .frame(maxWidth: .infinity, alignment: .leading)
                                    }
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

    private var episodePageSize: Int { 50 }

    private var detailOrderedEpisodes: [Episode] {
        let base = Episode.ordered(vm.episodes)
        return episodeDescending ? Array(base.reversed()) : base
    }

    private var detailEpisodeGroupCount: Int {
        max(1, (detailOrderedEpisodes.count + episodePageSize - 1) / episodePageSize)
    }

    private var currentDetailEpisodeGroup: Int? {
        let ordered = detailOrderedEpisodes
        guard !ordered.isEmpty, let current = vm.currentEpisode else { return nil }
        if let index = ordered.firstIndex(where: {
            $0.id == current.id
                || (!current.id.isEmpty
                    && ($0.extraString("nid") == current.id || $0.extraString("vid") == current.id))
        }) {
            return index / episodePageSize
        }
        guard current.index > 0 else { return nil }
        if let index = ordered.firstIndex(where: { $0.index == current.index }) {
            return index / episodePageSize
        }
        return nil
    }

    private func detailEpisodeRangeLabel(_ ordered: [Episode], group: Int) -> String {
        let start = min(ordered.count, group * episodePageSize)
        let end = min(start + episodePageSize, ordered.count)
        guard start < end else { return "" }
        let indices = ordered[start..<end].map(\.index).filter { $0 > 0 }
        let low = indices.min() ?? (start + 1)
        let high = indices.max() ?? end
        return low == high ? "\(low)" : "\(low)-\(high)"
    }

    private func syncEpisodeGroupToCurrent() {
        let count = max(0, detailEpisodeGroupCount - 1)
        if let current = currentDetailEpisodeGroup {
            episodeGroup = min(max(current, 0), count)
        } else {
            episodeGroup = min(max(episodeGroup, 0), count)
        }
    }

    private var seasonTabsSection: some View {
        VStack(alignment: .leading, spacing: FpSpacing.x2) {
            Text("系列季数")
                .fpFont(.section)
                .foregroundStyle(FpColor.text)
                .accessibilityAddTraits(.isHeader)
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: FpSpacing.x2) {
                    ForEach(vm.detailSeasons) { tab in
                        let active = tab.id == vm.itemId || (tab.current && tab.id == vm.itemId)
                        Button {
                            Task { await vm.switchSeason(tab, toast: toast, registry: registry) }
                        } label: {
                            Text(seasonTabLabel(tab))
                                .fpFont(.micro)
                                .fontWeight(active ? .semibold : .regular)
                                .foregroundStyle(active ? FpColor.accent : FpColor.text2)
                                .padding(.horizontal, 12)
                                .frame(minHeight: 36)
                                .background(FpColor.surfaceRaised, in: Capsule())
                                .overlay(
                                    Capsule().strokeBorder(
                                        active ? FpColor.accent.opacity(0.65) : FpColor.divider,
                                        lineWidth: 1
                                    )
                                )
                        }
                        .buttonStyle(FpCardButtonStyle())
                        .accessibilityLabel(seasonTabLabel(tab))
                        .accessibilityAddTraits(active ? .isSelected : [])
                    }
                }
            }
        }
        .padding(.horizontal, FpSpacing.x4)
    }

    private func seasonTabLabel(_ tab: DetailSeasonTab) -> String {
        var text = tab.label
        if tab.upcoming {
            let status = tab.statusText.trimmingCharacters(in: .whitespacesAndNewlines)
            text += " · " + (status.isEmpty ? "待上线" : status)
        } else if tab.episodeCount > 0 {
            text += " · \(tab.episodeCount)集"
        }
        return text
    }

    private var episodeSection: some View {
        let canBrowse = !vm.episodes.isEmpty || !vm.episodeCursor.isEmpty
        let ordered = detailOrderedEpisodes
        let groupCount = detailEpisodeGroupCount
        let activeGroup = min(max(episodeGroup, 0), max(0, groupCount - 1))
        let start = min(ordered.count, activeGroup * episodePageSize)
        let visible = start < ordered.count
            ? Array(ordered[start..<min(start + episodePageSize, ordered.count)])
            : []
        let total = max(vm.displayItem.episodeCount, vm.episodes.count)
        let summary: String = {
            if total <= 0 { return "" }
            if vm.episodes.count < total { return "已加载 \(vm.episodes.count) / 共 \(total) 集" }
            return "共 \(total) 集"
        }()
        return VStack(alignment: .leading, spacing: FpSpacing.x3) {
            HStack(alignment: .center) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("选集")
                        .fpFont(.section)
                        .foregroundStyle(FpColor.text)
                        .accessibilityAddTraits(.isHeader)
                    if !summary.isEmpty {
                        Text(summary).fpFont(.micro).foregroundStyle(FpColor.text3)
                    }
                }
                Spacer(minLength: FpSpacing.x2)
                if canBrowse {
                    Button {
                        showAllEpisodes = true
                    } label: {
                        HStack(spacing: 3) {
                            Text("全部剧集").fpFont(.micro)
                            Image(systemName: FpIcons.chevronRight)
                                .font(.system(size: 10, weight: .semibold))
                                .accessibilityHidden(true)
                        }
                        .foregroundStyle(FpColor.text2)
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(FpCardButtonStyle())
                    .accessibilityLabel("全部剧集")
                }
            }
            .padding(.horizontal, FpSpacing.x4)

            if vm.episodes.isEmpty {
                if vm.loadingEpisodes {
                    FpLoadingView(text: "正在加载剧集…")
                } else if let error = vm.episodesError {
                    FpInlineError(message: error) {
                        Task { await vm.loadEpisodePage(reset: vm.episodeCursor.isEmpty) }
                    }
                } else if !canBrowse {
                    Text("暂无剧集").fpFont(.body).foregroundStyle(FpColor.text3)
                        .padding(.horizontal, FpSpacing.x4)
                } else {
                    Button("加载剧集") { Task { await vm.loadEpisodePage(reset: false) } }
                        .buttonStyle(FpSecondaryButtonStyle(compact: true))
                        .padding(.horizontal, FpSpacing.x4)
                }
            } else if !visible.isEmpty {
                if groupCount > 1 || vm.episodes.count > 1 {
                    HStack(spacing: FpSpacing.x2) {
                        if groupCount > 1 {
                            ScrollView(.horizontal, showsIndicators: false) {
                                HStack(spacing: FpSpacing.x2) {
                                    ForEach(0..<groupCount, id: \.self) { index in
                                        let label = detailEpisodeRangeLabel(ordered, group: index)
                                        Button {
                                            episodeGroup = index
                                            episodeUserBrowsing = true
                                        } label: {
                                            VStack(spacing: 4) {
                                                Text(label)
                                                    .fpFont(.micro)
                                                    .fontWeight(index == activeGroup ? .semibold : .regular)
                                                    .monospacedDigit()
                                                    .foregroundStyle(index == activeGroup ? FpColor.accent : FpColor.text2)
                                                Capsule()
                                                    .fill(index == activeGroup ? FpColor.accent : Color.clear)
                                                    .frame(width: 16, height: 2)
                                            }
                                            .padding(.horizontal, 10)
                                            .frame(minHeight: 44)
                                            .contentShape(Rectangle())
                                        }
                                        .buttonStyle(FpCardButtonStyle())
                                        .accessibilityLabel("第 \(label) 集")
                                    }
                                }
                                .padding(.horizontal, FpSpacing.x4)
                            }
                        } else {
                            Spacer(minLength: 0)
                        }
                        if vm.episodes.count > 1 {
                            Button {
                                episodeUserBrowsing = false
                                episodeDescending.toggle()
                            } label: {
                                Text(episodeDescending ? "正序" : "倒序")
                                    .fpFont(.micro)
                                    .foregroundStyle(FpColor.text2)
                                    .padding(.horizontal, 10)
                                    .frame(minHeight: 36)
                                    .background(FpColor.surfaceRaised, in: Capsule())
                                    .overlay {
                                        Capsule().strokeBorder(FpColor.divider, lineWidth: 1)
                                            .allowsHitTesting(false)
                                    }
                                    .contentShape(Capsule())
                            }
                            .buttonStyle(FpCardButtonStyle())
                            .accessibilityLabel(episodeDescending ? "切换为正序" : "切换为倒序")
                        }
                        if let current = currentDetailEpisodeGroup, current != activeGroup {
                            Button {
                                episodeUserBrowsing = false
                                episodeGroup = current
                            } label: {
                                Image(systemName: FpIcons.scope)
                                    .font(.system(size: 15, weight: .semibold))
                                    .foregroundStyle(FpColor.accent)
                                    .frame(width: 36, height: 36)
                                    .background(FpColor.surfaceRaised, in: Circle())
                                    .overlay(Circle().strokeBorder(FpColor.divider, lineWidth: 1))
                                    .contentShape(Rectangle())
                            }
                            .buttonStyle(FpCardButtonStyle())
                            .accessibilityLabel("定位当前集")
                        }
                    }
                    .padding(.trailing, FpSpacing.x4)
                }
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 96, maximum: 132), spacing: FpSpacing.x2)],
                          spacing: FpSpacing.x2) {
                    ForEach(visible) { episode in
                        EpisodeCell(episode: episode,
                                    current: vm.currentEpisode?.id == episode.id,
                                    watched: vm.isWatched(episode),
                                    resumeProgress: vm.progressFraction(for: episode)) {
                            play(episode)
                        }
                    }
                }
                .padding(.horizontal, FpSpacing.x4)

                if vm.loadingEpisodes {
                    FpLoadingView(text: "正在加载更多剧集…")
                } else if let error = vm.episodesError {
                    FpInlineError(message: error) {
                        Task { await vm.loadEpisodePage(reset: false) }
                    }
                } else if !vm.episodeCursor.isEmpty {
                    Button("加载更多剧集") {
                        Task { await vm.loadEpisodePage(reset: false) }
                    }
                    .buttonStyle(FpSecondaryButtonStyle(compact: true))
                    .padding(.horizontal, FpSpacing.x4)
                }
            }
        }
        .onAppear { syncEpisodeGroupToCurrent() }
        .onChange(of: vm.currentEpisode?.id) { _ in
            episodeUserBrowsing = false
            syncEpisodeGroupToCurrent()
        }
        .onChange(of: episodeDescending) { _ in syncEpisodeGroupToCurrent() }
        .onChange(of: vm.episodes.count) { _ in
            if episodeUserBrowsing {
                episodeGroup = min(max(episodeGroup, 0), max(0, detailEpisodeGroupCount - 1))
            } else {
                syncEpisodeGroupToCurrent()
            }
        }
    }

    private var commentsSection: some View {
        VStack(alignment: .leading, spacing: FpSpacing.x2) {
            if vm.source.supports(Cap.comments) {
                HStack {
                    Text(commentsTitle).fpFont(.section).foregroundStyle(FpColor.text)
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
        .padding(.top, 56)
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
            HStack(spacing: 6) {
                Image(systemName: icon)
                    .font(.system(size: 14, weight: .semibold))
                    .accessibilityHidden(true)
                Text(active ? selectedTitle : title)
                    .fpFont(.micro).fontWeight(.semibold)
                    .lineLimit(1)
            }
            .foregroundStyle(active ? color : FpColor.text)
            .padding(.horizontal, 14)
            .frame(minHeight: 44)
            .background(FpColor.surfaceRaised, in: Capsule())
            .overlay {
                Capsule().strokeBorder(active ? color.opacity(0.55) : FpColor.divider,
                                       lineWidth: active ? 1.2 : 1)
                    .allowsHitTesting(false)
            }
            .contentShape(Capsule())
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
                .foregroundStyle(current ? FpColor.accent : watched ? FpColor.text3 : FpColor.text)
                .padding(.horizontal, 4).padding(.vertical, 6)
                .frame(maxWidth: .infinity, minHeight: 48)
                .background(FpColor.surfaceRaised,
                            in: RoundedRectangle(cornerRadius: FpRadius.sm, style: .continuous))
                .overlay {
                    RoundedRectangle(cornerRadius: FpRadius.sm, style: .continuous)
                        .strokeBorder(current ? FpColor.accent.opacity(0.65) : FpColor.divider,
                                      lineWidth: current ? 1.4 : 1)
                        .allowsHitTesting(false)
                }
                .overlay(alignment: .bottom) {
                    if resumeProgress > 0 && resumeProgress < 0.98 {
                        FpProgressLine(progress: resumeProgress,
                                       tint: FpColor.accent, thickness: 2)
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
    var seriesCount: Int? = nil
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.fpFontScale) private var fontScale
    @State private var group = 0
    @State private var sortedDesc = false
    @State private var scrollToTopToken = 0
    @State private var centerCurrentToken = 0
    @ScaledMetric(relativeTo: .body) private var cellWidth: CGFloat = 92
    private let groupSize = 50
    private var scaledCellWidth: CGFloat {
        min(160, max(92, cellWidth * CGFloat(fontScale)))
    }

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
                    HStack(spacing: FpSpacing.x3) {
                        Image(systemName: FpIcons.series)
                            .font(.system(size: 16, weight: .semibold))
                            .foregroundStyle(FpColor.accent)
                            .frame(width: 24, height: 24)
                            .accessibilityHidden(true)
                        VStack(alignment: .leading, spacing: 2) {
                            Text("作品系列")
                                .fpFont(.title).fontWeight(.medium)
                                .foregroundStyle(FpColor.text)
                            Text(seriesCount.map { "共 \($0) 部 · 点击查看" } ?? "点击查看全部系列作品")
                                .fpFont(.micro)
                                .foregroundStyle(FpColor.text3)
                        }
                        Spacer(minLength: 4)
                        Image(systemName: FpIcons.chevronRight)
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundStyle(FpColor.text3)
                            .accessibilityHidden(true)
                    }
                    .padding(.horizontal, FpSpacing.x3)
                    .frame(maxWidth: .infinity, minHeight: 56, alignment: .leading)
                    .background(FpColor.surfaceRaised,
                                in: RoundedRectangle(cornerRadius: FpRadius.lg, style: .continuous))
                    .overlay {
                        RoundedRectangle(cornerRadius: FpRadius.lg, style: .continuous)
                            .strokeBorder(FpColor.divider, lineWidth: 1)
                            .allowsHitTesting(false)
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(FpCardButtonStyle())
                .padding(.horizontal, FpSpacing.x4)
                .accessibilityLabel("作品系列" + (seriesCount.map { "，共 \($0) 部" } ?? ""))
                .accessibilityHint("查看全部系列作品")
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
                        DispatchQueue.main.async { jumpToCurrent() }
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
                        LazyVGrid(columns: [GridItem(.adaptive(minimum: scaledCellWidth, maximum: 160), spacing: FpSpacing.x2)],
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
                        let ordered = orderedEpisodes
                        let start = min(ordered.count, index * groupSize)
                        let end = min(ordered.count, start + groupSize)
                        let indices = ordered[start..<end].map(\.index).filter { $0 > 0 }
                        let first = indices.min() ?? (start + 1)
                        let last = indices.max() ?? end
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

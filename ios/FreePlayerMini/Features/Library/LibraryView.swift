import SwiftUI

enum LibraryTab: String, CaseIterable, Identifiable, Hashable {
    case history, favorites, likes, following, reservations
    var id: String { rawValue }
    var title: String {
        switch self {
        case .history: return "历史"
        case .favorites: return "作品收藏"
        case .likes: return "点赞"
        case .following: return "追更"
        case .reservations: return "预约"
        }
    }
}

struct LibraryView: View {
    @EnvironmentObject private var registry: SourceRegistry
    @EnvironmentObject private var library: LibraryStore
    @EnvironmentObject private var navigation: NavigationCoordinator
    @EnvironmentObject private var switcher: SourceSwitcher
    @EnvironmentObject private var auth: AuthGate
    @EnvironmentObject private var toast: ToastCenter
    @EnvironmentObject private var coordinator: PlayerCoordinator
    @Environment(\.dismiss) private var dismiss

    @State private var tab: LibraryTab = .history
    @State private var historyFilter = 0
    @State private var entries: [LibraryEntry] = []
    @State private var progressByItem: [String: [EpisodeProgress]] = [:]
    @State private var historyError: String?
    @State private var favorites: [LibraryEntry] = []
    @State private var favoritesError: String?
    @State private var cloudFavoritesAccount: String?
    @State private var cloudFavoritesLoadID = UUID()
    @State private var cloudFavoritesError: String?
    @State private var cloudFavoritesResetFailed = false
    @State private var cloudFavoritesStalePages = 0
    @State private var cloudFavoritesCursor = ""
    @State private var cloudFavoritesCursors = Set<String>()
    @State private var loadingCloudFavorites = false
    @State private var removingFavorites = false
    @State private var likes: [LibraryEntry] = []
    @State private var likesError: String?
    @State private var loadingLikes = false
    @State private var loadID = UUID()
    @State private var follows: [LibraryEntry] = []
    @State private var followsError: String?
    @State private var reservations: [LibraryEntry] = []
    @State private var reservationsError: String?
    @State private var loading = true
    @State private var deleteConfirm: String?
    @State private var deleteTask: Task<Void, Never>?
    @State private var selecting = false
    @State private var selected: Set<String> = []
    @State private var showAccount = false
    private let libraryColumns = [GridItem(.adaptive(minimum: 100, maximum: 170), spacing: FpSpacing.x2, alignment: .top)]

    private var source: (any SourceAdapter)? { registry.active }
    private var sourceId: String { source?.record.id ?? "" }
    private var cloudCollections: Bool { source?.usesHongguoCloudCollections == true }
    private var visibleFavorites: [LibraryEntry] {
        guard cloudCollections else { return favorites }
        return registry.account.loggedIn && cloudFavoritesAccount == registry.account.userId ? favorites : []
    }

    private var availableTabs: [LibraryTab] {
        var tabs: [LibraryTab] = [.history]
        if !cloudCollections || source?.supportsHongguoCloudCollections == true { tabs.append(.favorites) }
        if source?.usesLocalVideoLikes == true || source?.supports(Cap.likes) == true { tabs.append(.likes) }
        if source?.supports(Cap.auth) == true {
            if source?.supports(Cap.follow) == true { tabs.append(.following) }
            if source?.supports(Cap.reservation) == true { tabs.append(.reservations) }
        }
        return tabs
    }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: FpSpacing.x3) {
                header
                if source?.supports(Cap.auth) == true {
                    accountHeader
                }
                tabRow
                switch availableTabs.contains(tab) ? tab : .history {
                case .history: historyContent
                case .favorites, .likes: shelfContent
                case .following, .reservations: followingContent
                }
            }
            .padding(.bottom, FpSpacing.x8)
        }
        .background(FpCanvas())
        .toolbar(.hidden, for: .navigationBar)
        .task(id: "\(sourceId)|\(registry.account.loggedIn)|\(registry.account.userId)") { await load() }
        .onChange(of: tab) { _ in clearSelection() }
        .onChange(of: sourceId) { _ in resetState() }
        .onChange(of: registry.account.loggedIn) { _ in clearSelection() }
        .onChange(of: registry.account.userId) { _ in clearSelection() }
        .onChange(of: registry.hongguoFavoriteChanges) { _ in
            if cloudCollections && !removingFavorites { Task { await loadCloudFavorites(reset: true) } }
        }
        .onChange(of: coordinator.request?.id) { id in
            if id == nil { Task { await load() } }
        }
        .onChange(of: navigation.selectedTab) { selected in
            if selected == .library { Task { await load() } }
        }
        .onChange(of: navigation.library.count) { count in
            if count == 0 { Task { await load() } }
        }
        .sheet(isPresented: $showAccount) {
            if let source {
                AccountSheet(
                    source: source,
                    onLogout: {
                        showAccount = false
                        Task {
                            try? await source.logout()
                            registry.onLoggedOut()
                            await registry.refreshAccount()
                        }
                    }
                )
                .environmentObject(registry)
                .environmentObject(toast)
                .presentationDetents([.medium, .large])
            }
        }
    }

    private var header: some View {
        FpTopBar(title: "我的") {
            FpSourceButton(name: source?.record.name ?? "切换内容源", tint: FpColor.text) {
                switcher.present()
            }
            FpIconButton(icon: FpIcons.settings, label: "设置") { navigation.open(.settings) }
        }
        .padding(.top, FpSpacing.x2)
    }

    private var accountHeader: some View {
        let logged = registry.account.loggedIn
        return Button {
            if logged {
                showAccount = true
            } else if let source {
                auth.require(source)
            }
        } label: {
            HStack(spacing: FpSpacing.x3) {
                ZStack {
                    if logged, FpArtwork.validURL(registry.account.avatar) != nil {
                        FpFillImage(url: registry.account.avatar,
                                    fallbackTitle: registry.account.displayName, contentMode: .fill)
                            .frame(width: 48, height: 48)
                            .clipShape(Circle())
                    } else {
                        PersonGlyph()
                    }
                }
                .frame(width: 48, height: 48)
                VStack(alignment: .leading, spacing: 2) {
                    Text(logged ? registry.account.displayName : "登录账号")
                        .fpFont(.title).foregroundStyle(FpColor.text)
                }
                Spacer()
                Image(systemName: FpIcons.chevronRight)
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(FpColor.text3)
            }
            .frame(minHeight: 52).contentShape(Rectangle())
            .padding(.horizontal, FpSpacing.x4)
        }
        .buttonStyle(FpCardButtonStyle())
        .accessibilityLabel(logged ? "账号信息" : "登录账号")
    }

    private var tabRow: some View {
        FpTabRow(
            titles: availableTabs.map { $0 == .likes && source?.usesLocalVideoLikes == true ? "本机点赞" : $0.title },
            selected: Binding(
                get: { max(0, availableTabs.firstIndex(of: tab) ?? 0) },
                set: { index in
                    if availableTabs.indices.contains(index) { tab = availableTabs[index] }
                }
            )
        )
    }

    // MARK: - history

    private var historyContent: some View {
        LazyVStack(alignment: .leading, spacing: FpSpacing.x2) {
            if !entries.isEmpty {
                HStack(alignment: .top) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("观看记录 \(filteredHistory.count)").fpFont(.body).foregroundStyle(FpColor.text2)
                        if let summary = completionSummary {
                            Text(summary).fpFont(.micro).foregroundStyle(FpColor.text3)
                                .accessibilityLabel(summary)
                        }
                    }
                    .padding(.top, 12)
                    Spacer()
                    Menu {
                        Picker("筛选", selection: $historyFilter) {
                            Text("全部").tag(0)
                            Text("未看完").tag(1)
                            Text("已看完").tag(2)
                        }
                    } label: {
                        Label(["全部", "未看完", "已看完"][historyFilter], systemImage: FpIcons.filter)
                            .fpFont(.body).foregroundStyle(FpColor.text).frame(minHeight: 44)
                    }
                    .accessibilityLabel("筛选观看记录")
                    .accessibilityValue(["全部", "未看完", "已看完"][historyFilter])
                    .accessibilityHint("按观看进度筛选")
                }
                .padding(.horizontal, FpSpacing.x4)
            }

            if loading {
                skeletonList
            } else if let error = historyError, entries.isEmpty {
                FpInlineError(message: error) { Task { await load() } }
            } else if filteredHistory.isEmpty {
                FpStateView(
                    icon: FpIcons.empty,
                    title: entries.isEmpty ? "还没有观看记录" : "没有符合条件的记录",
                    message: entries.isEmpty ? "播放过的内容会出现在这里。" : "切换到全部试试。"
                )
            } else {
                if let error = historyError {
                    FpInlineError(message: error) { Task { await load() } }
                }
                ForEach(Array(historySections.enumerated()), id: \.offset) { _, group in
                    Text(group.0)
                        .fpFont(.title).foregroundStyle(FpColor.text)
                        .accessibilityAddTraits(.isHeader)
                        .padding(.horizontal, FpSpacing.x4)
                        .padding(.top, FpSpacing.x1)
                    ForEach(group.1) { entry in
                        historyRow(entry)
                    }
                }
            }
        }
    }

    private func historyRow(_ entry: LibraryEntry) -> some View {
        let rows = historyProgress(for: entry)
        let finished = HistoryCompletion.isFinished(entry: entry, progress: rows)
        let latest = HistoryCompletion.progressRow(for: entry, in: rows)
        let shownProgress: Double = finished ? 1 : (latest.map { $0.done ? 0 : $0.progress } ?? entry.progress)
        return HStack(alignment: .center, spacing: FpSpacing.x2) {
            Button {
                continuePlayback(entry)
            } label: {
                HStack(alignment: .center, spacing: FpSpacing.x3) {
                    FpRemoteImage(url: entry.cover, ratio: 3.0 / 4.0,
                                  fallbackTitle: entry.title)
                        .frame(width: 80, height: 104)
                        .overlay(alignment: .bottom) {
                            if shownProgress > 0 {
                                FpProgressLine(progress: min(1, shownProgress), tint: FpColor.cinemaAccent, thickness: 3)
                            }
                        }.clipShape(RoundedRectangle(cornerRadius: FpRadius.sm, style: .continuous))
                    VStack(alignment: .leading, spacing: 5) {
                        Text(entry.title).fpFont(.title).fontWeight(.medium)
                            .foregroundStyle(FpColor.text).lineLimit(2)
                        Text(entry.episodeIndex > 0 ? "第 \(entry.episodeIndex) 集" : "上次观看")
                            .fpFont(.micro).fontWeight(.regular)
                            .foregroundStyle(FpColor.text3)
                        HStack(spacing: 6) {
                            Image(systemName: finished ? "checkmark" : "play.fill")
                                .font(.caption).foregroundStyle(FpColor.accent).accessibilityHidden(true)
                            Text(finished ? "已看完" : "继续观看")
                                .fpFont(.body).foregroundStyle(FpColor.accent)
                            if !finished, shownProgress > 0, shownProgress < 0.98 {
                                Text("\(Int(shownProgress * 100))%")
                                    .fpFont(.micro).foregroundStyle(FpColor.text3)
                            }
                            if !finished, latest?.done == true {
                                Text("本集已看完").fpFont(.micro).foregroundStyle(FpColor.text3)
                            }
                        }
                    }
                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(FpCardButtonStyle())
            .disabled(source?.supportsAny([Cap.play, Cap.detail]) != true)
            if !cloudBackedHistory {
                Button {
                    confirmDelete(entry)
                } label: {
                    Text(deleteConfirm == entry.itemId ? "确认" : "删除")
                        .fpFont(.micro)
                        .foregroundStyle(deleteConfirm == entry.itemId ? FpColor.danger : FpColor.text)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(FpCardButtonStyle())
                .accessibilityLabel(deleteConfirm == entry.itemId ? "确认删除观看记录" : "删除观看记录")
            }
        }
        .padding(.horizontal, FpSpacing.x4)
        .padding(.vertical, FpSpacing.x1)
        .contextMenu {
            if !cloudBackedHistory {
                Button("删除观看记录", role: .destructive) {
                    Task { await remove(entry, table: "history") }
                }
            }
        }
    }

    /// Cloud history is re-merged on every load; local deletion alone would
    /// appear to undo itself. Keep delete actions hidden while it is synced.
    private var cloudBackedHistory: Bool {
        guard let source else { return false }
        return source.supports(Cap.history) && registry.account.loggedIn
    }

    private func confirmDelete(_ entry: LibraryEntry) {
        guard !cloudBackedHistory else { return }
        if deleteConfirm == entry.itemId {
            deleteTask?.cancel()
            deleteConfirm = nil
            Task { await remove(entry, table: "history") }
        } else {
            deleteConfirm = entry.itemId
            deleteTask?.cancel()
            deleteTask = Task {
                try? await Task.sleep(nanoseconds: 4_000_000_000)
                guard !Task.isCancelled else { return }
                await MainActor.run { deleteConfirm = nil }
            }
        }
    }

    // MARK: - shelf

    private var shelfContent: some View {
        let cloudShelf = tab == .favorites && cloudCollections
        let list = tab == .favorites ? visibleFavorites : likes
        return VStack(alignment: .leading, spacing: FpSpacing.x2) {
            HStack {
                if cloudShelf {
                    Text("云端收藏").fpFont(.micro).foregroundStyle(FpColor.text3)
                } else {
                    Text("\(list.count) 部").fpFont(.micro).foregroundStyle(FpColor.text3)
                }
                Spacer()
                if tab == .favorites, !list.isEmpty {
                    Button(selecting ? "完成" : "管理") {
                        selecting.toggle()
                        selected.removeAll()
                    }
                    .buttonStyle(FpGhostButtonStyle())
                    .disabled(removingFavorites)
                }
            }
            .padding(.horizontal, FpSpacing.x4)

            if cloudShelf && !registry.account.loggedIn {
                FpStateView(icon: FpIcons.bookmark, title: "登录后查看收藏", message: "收藏由红果账号管理。",
                            actionTitle: "登录", action: { if let source { auth.require(source) } })
            } else if tab == .likes && source?.videoLikeNeedsLogin == true && !registry.account.loggedIn {
                FpStateView(icon: FpIcons.heart, title: "登录后查看点赞", message: "点赞由当前内容源管理。",
                            actionTitle: "登录", action: { if let source { auth.require(source) } })
            } else if loading || (tab == .likes && loadingLikes) || (cloudShelf && list.isEmpty && loadingCloudFavorites) {
                skeletonGrid
            } else if tab == .favorites, !cloudShelf, list.isEmpty, let favoritesError {
                FpInlineError(message: favoritesError) { Task { await load() } }
            } else if tab == .likes, let likesError {
                FpInlineError(message: likesError) { Task { await load() } }
            } else if cloudShelf, list.isEmpty, let cloudFavoritesError {
                FpInlineError(message: cloudFavoritesError) { Task { await loadCloudFavorites(reset: true) } }
            } else if list.isEmpty {
                FpStateView(
                    icon: tab == .favorites ? FpIcons.bookmark : FpIcons.heart,
                    title: tab == .favorites ? "还没有收藏" : "还没有点赞",
                    message: tab == .favorites ? "收藏的内容会出现在这里。" : "点赞的内容会出现在这里。"
                )
            } else {
                LazyVGrid(columns: libraryColumns, spacing: FpSpacing.x4) {
                    ForEach(list, id: \.episodeReference) { entry in
                        LibraryPosterCell(
                            entry: entry,
                            selecting: selecting,
                            selected: selected.contains(entry.itemId),
                            episodeCaption: (cloudShelf || tab == .likes) && !entry.episodeId.isEmpty
                                ? (entry.episodeIndex > 0 ? "第 \(entry.episodeIndex) 集" : "播放该集") : nil
                        ) {
                            if selecting {
                                if selected.contains(entry.itemId) { selected.remove(entry.itemId) }
                                else { selected.insert(entry.itemId) }
                            } else if (tab == .likes || cloudShelf), !entry.episodeId.isEmpty, source?.supports(Cap.play) == true {
                                continuePlayback(entry)
                            } else {
                                openEntry(entry)
                            }
                        }
                        .disabled(!selecting && source?.supportsAny([Cap.play, Cap.detail]) != true)
                    }
                }
                .padding(.horizontal, FpSpacing.x4)
                if cloudShelf && !selecting {
                    if let cloudFavoritesError {
                        FpInlineError(message: cloudFavoritesError) {
                            Task {
                                await loadCloudFavorites(reset: cloudFavoritesCursor.isEmpty || cloudFavoritesResetFailed)
                            }
                        }
                    } else if !cloudFavoritesCursor.isEmpty {
                        Button(loadingCloudFavorites ? "加载中…" : "加载更多") {
                            Task { await loadCloudFavorites(reset: false) }
                        }
                        .buttonStyle(FpGhostButtonStyle())
                        .disabled(loadingCloudFavorites)
                        .padding(.horizontal, FpSpacing.x4)
                    }
                }
                if selecting && !selected.isEmpty {
                    Button(role: .destructive) {
                        Task { await removeSelectedFavorites() }
                    } label: {
                        Text("删除所选 \(selected.count) 部")
                    }
                    .buttonStyle(FpPrimaryButtonStyle())
                    .disabled(removingFavorites)
                    .padding(.horizontal, FpSpacing.x4)
                }
            }
        }
    }

    // MARK: - following

    private var followingContent: some View {
        LazyVStack(alignment: .leading, spacing: FpSpacing.x2) {
            let list = tab == .following ? follows : reservations
            let error = tab == .following ? followsError : reservationsError
            if loading {
                skeletonList
            } else if let error, list.isEmpty {
                FpInlineError(message: error) { Task { await load() } }
            } else if list.isEmpty {
                FpStateView(
                    icon: FpIcons.bell,
                    title: tab == .following ? "还没有追更" : "还没有预约",
                    message: tab == .following
                        ? "在详情页点击追更，更新会出现在这里。"
                        : "预约即将上线的剧集，会在这里提醒你。"
                )
            } else {
                if let error {
                    FpInlineError(message: error) { Task { await load() } }
                }
                ForEach(list) { entry in
                    HStack(spacing: FpSpacing.x3) {
                        FpRemoteImage(url: entry.cover, ratio: 3.0 / 4.0,
                                      fallbackTitle: entry.title)
                            .frame(width: 56)
                        VStack(alignment: .leading, spacing: 3) {
                            Text(entry.title).fpFont(.title).foregroundStyle(FpColor.text)
                                .lineLimit(2)
                            Text(tab == .following ? "有更新时提醒" : "等待上线")
                                .fpFont(.micro).fontWeight(.regular)
                                .foregroundStyle(FpColor.text3)
                        }
                        Spacer()
                        Button {
                            Task { await remove(entry, table: tab == .following ? "follows" : "reservations") }
                        } label: {
                            Text("移除").fpFont(.micro).foregroundStyle(FpColor.text)
                                .frame(width: 52, height: 44)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(FpCardButtonStyle())
                        .accessibilityLabel("移除\(entry.title)")
                    }
                    .padding(.horizontal, FpSpacing.x4)
                    .padding(.vertical, FpSpacing.x1)
                }
            }
        }
    }

    private var skeletonList: some View {
        VStack(spacing: FpSpacing.x3) {
            ForEach(0..<4, id: \.self) { _ in
                HStack(spacing: FpSpacing.x3) {
                    FpSkeleton(height: 100).frame(width: 80)
                    VStack(alignment: .leading, spacing: 6) {
                        FpSkeleton(height: 16).frame(width: 180)
                        FpSkeleton(height: 12).frame(width: 100)
                    }
                    Spacer()
                }
                .padding(.horizontal, FpSpacing.x4)
            }
        }
        .padding(.top, FpSpacing.x2)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("正在加载")
    }

    private var skeletonGrid: some View {
        LazyVGrid(columns: libraryColumns, spacing: FpSpacing.x4) {
            ForEach(0..<6, id: \.self) { _ in
                VStack(spacing: 6) {
                    FpSkeleton(height: 148)
                    FpSkeleton(height: 12)
                }
            }
        }
        .padding(.horizontal, FpSpacing.x4)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("正在加载")
    }

    // MARK: - data

    private func historyProgress(for entry: LibraryEntry) -> [EpisodeProgress] {
        progressByItem[entry.itemId] ?? []
    }

    private func isHistoryFinished(_ entry: LibraryEntry) -> Bool {
        HistoryCompletion.isFinished(entry: entry, progress: historyProgress(for: entry))
    }

    private var completionSummary: String? {
        let finished = entries.filter { isHistoryFinished($0) }
        guard !finished.isEmpty else { return nil }
        var episodes = 0
        var allKnown = true
        for entry in finished {
            let count = HistoryCompletion.effectiveEpisodeCount(entry: entry, progress: historyProgress(for: entry))
            if count > 0 { episodes += count } else { allKnown = false }
        }
        if allKnown, episodes > 0 { return "已看完 \(finished.count) 部 · 共 \(episodes) 集" }
        return "已看完 \(finished.count) 部"
    }

    private var filteredHistory: [LibraryEntry] {
        let list: [LibraryEntry]
        switch historyFilter {
        case 1: list = entries.filter { !isHistoryFinished($0) }
        case 2: list = entries.filter { isHistoryFinished($0) }
        default: list = entries
        }
        // Unfinished items stay pinned above finished ones while preserving
        // newest-first order inside each bucket.
        return list.sorted { lhs, rhs in
            let leftFinished = isHistoryFinished(lhs)
            let rightFinished = isHistoryFinished(rhs)
            if leftFinished != rightFinished { return !leftFinished }
            if lhs.updatedAt != rhs.updatedAt { return lhs.updatedAt > rhs.updatedAt }
            return lhs.itemId < rhs.itemId
        }
    }

    private var historySections: [(String, [LibraryEntry])] {
        let list = filteredHistory
        if historyFilter == 0 {
            let unfinished = list.filter { !isHistoryFinished($0) }
            let finished = list.filter { isHistoryFinished($0) }
            if !finished.isEmpty, !unfinished.isEmpty {
                return [("未看完", unfinished), ("已看完", finished)]
            }
        }
        var order: [String] = []
        var groups: [String: [LibraryEntry]] = [:]
        for entry in list {
            let key = fpRelativeDay(entry.updatedAt)
            if groups[key] == nil { order.append(key); groups[key] = [] }
            groups[key]?.append(entry)
        }
        return order.map { ($0, groups[$0] ?? []) }
    }

    private func resetState() {
        clearSelection()
        entries = []
        progressByItem = [:]
        historyError = nil
        favorites = []
        favoritesError = nil
        cloudFavoritesAccount = nil
        cloudFavoritesLoadID = UUID()
        cloudFavoritesCursor = ""
        cloudFavoritesCursors = []
        cloudFavoritesError = nil
        cloudFavoritesResetFailed = false
        cloudFavoritesStalePages = 0
        loadingCloudFavorites = false
        removingFavorites = false
        likes = []
        likesError = nil
        loadingLikes = false
        follows = []
        followsError = nil
        reservations = []
        reservationsError = nil
        historyFilter = 0
        loading = true
        tab = .history
    }

    private func clearSelection() {
        selecting = false
        selected.removeAll()
        deleteConfirm = nil
        deleteTask?.cancel()
        deleteTask = nil
    }

    private func load() async {
        let revision = UUID()
        loadID = revision
        guard let source else { loading = false; return }
        loading = true
        let id = source.record.id
        let account = registry.account
        let cloudCollections = source.usesHongguoCloudCollections
        let historyResult = try? await library.history(sourceId: id)
        let progressResult = try? await library.allEpisodeProgress(sourceId: id)
        var savedResult: [LibraryEntry]? = []
        if !cloudCollections {
            savedResult = try? await library.favorites(sourceId: id)
        }
        let followsResult = try? await library.follows(sourceId: id)
        let reservationsResult = try? await library.reservations(sourceId: id)
        guard !Task.isCancelled, let active = registry.active, active === source, revision == loadID,
              registry.account.loggedIn == account.loggedIn, registry.account.userId == account.userId else { return }
        entries = historyResult ?? []
        progressByItem = Dictionary(grouping: progressResult ?? [], by: \.itemId)
        historyError = historyResult == nil ? "观看记录读取失败" : nil
        favoritesError = (!cloudCollections && savedResult == nil) ? "收藏读取失败" : nil
        if !cloudCollections || !account.loggedIn || cloudFavoritesAccount != account.userId {
            favorites = savedResult ?? []
        }
        follows = followsResult ?? []
        followsError = followsResult == nil ? "追更读取失败" : nil
        reservations = reservationsResult ?? []
        reservationsError = reservationsResult == nil ? "预约读取失败" : nil
        if cloudCollections && !account.loggedIn {
            cloudFavoritesAccount = nil
            cloudFavoritesLoadID = UUID()
            cloudFavoritesError = nil
            cloudFavoritesResetFailed = false
            cloudFavoritesStalePages = 0
            cloudFavoritesCursor = ""
            cloudFavoritesCursors = []
            loadingCloudFavorites = false
        }
        likes = []
        likesError = nil
        loadingLikes = source.supports(Cap.likes) && (account.loggedIn || !source.videoLikeNeedsLogin)
        loading = false
        if source.usesLocalVideoLikes {
            loadingLikes = true
            do {
                let savedLikes = try await library.localVideoLikes(sourceId: id)
                guard !Task.isCancelled, revision == loadID, registry.active === source else { return }
                likes = savedLikes
            } catch {
                guard !Task.isCancelled, revision == loadID else { return }
                likesError = "本机点赞读取失败"
            }
            loadingLikes = false
        } else if !account.loggedIn && loadingLikes {
            await loadRemoteLikes(source, revision: revision, accountId: account.userId, loggedIn: false)
        }
        if account.loggedIn {
            async let remote: Void = mergeRemote(source, revision: revision, accountId: account.userId)
            if cloudCollections { await loadCloudFavorites(reset: true) }
            await remote
        }
    }

    private func loadCloudFavorites(reset: Bool) async {
        guard let source, source.supportsHongguoCloudCollections, registry.account.loggedIn,
              !removingFavorites, reset || (!loadingCloudFavorites && !cloudFavoritesCursor.isEmpty) else { return }
        let revision = UUID()
        let accountID = registry.account.userId
        let cursor = reset ? "" : cloudFavoritesCursor
        cloudFavoritesLoadID = revision
        if cloudFavoritesAccount != accountID { favorites = [] }
        cloudFavoritesAccount = accountID
        cloudFavoritesError = nil
        if reset { cloudFavoritesResetFailed = false }
        loadingCloudFavorites = true
        defer { if revision == cloudFavoritesLoadID { loadingCloudFavorites = false } }
        func isCurrent() -> Bool {
            guard !Task.isCancelled, let active = registry.active, active === source else { return false }
            return registry.account.loggedIn && registry.account.userId == accountID && cloudFavoritesLoadID == revision
        }
        do {
            let page = try await source.favorites(cursor: cursor, limit: 50)
            guard isCurrent() else { return }
            if reset {
                cloudFavoritesCursors = []
                cloudFavoritesStalePages = 0
            }
            cloudFavoritesCursors.insert(cursor)
            var list = reset ? [] : favorites
            var seen = Set(list.map(\.episodeReference))
            var added = 0
            for item in page.items where !item.id.isEmpty {
                let episodeId = item.collectionVideoId
                let entry = LibraryEntry(sourceId: source.record.id, itemId: item.id, title: item.title, cover: item.cover,
                                         episodeId: episodeId, episodeIndex: episodeId.isEmpty ? 0 : item.extraInt("episode_index"),
                                         episodeCount: item.episodeCount)
                if seen.insert(entry.episodeReference).inserted {
                    list.append(entry)
                    added += 1
                }
            }
            favorites = list
            let next: String
            if page.next.isEmpty || cloudFavoritesCursors.contains(page.next) {
                next = ""
            } else if added == 0 {
                cloudFavoritesStalePages += 1
                next = reset || cloudFavoritesStalePages >= 3 ? "" : page.next
            } else {
                cloudFavoritesStalePages = 0
                next = page.next
            }
            cloudFavoritesCursor = next
            cloudFavoritesResetFailed = false
        } catch {
            guard isCurrent() else { return }
            cloudFavoritesResetFailed = reset
            cloudFavoritesError = (error as? SourceError)?.message ?? "云端收藏加载失败"
        }
    }

    private func loadRemoteLikes(_ source: any SourceAdapter, revision: UUID, accountId: String, loggedIn: Bool) async {
        guard !source.usesLocalVideoLikes else { return }
        if source.supports(Cap.likes) {
            do {
                let page = try await source.likes(cursor: "", limit: 50)
                guard !Task.isCancelled, registry.active === source, revision == loadID,
                      registry.account.loggedIn == loggedIn, registry.account.userId == accountId else { return }
                var seen = Set<EpisodeReference>()
                likes = page.items.compactMap { item in
                    let episodeID = item.extraString("vid")
                    guard !item.id.isEmpty, seen.insert(EpisodeReference(itemId: item.id, episodeId: episodeID)).inserted else { return nil }
                    return LibraryEntry(sourceId: source.record.id, itemId: item.id, title: item.title, cover: item.cover,
                                        episodeId: episodeID, episodeIndex: item.extraInt("episode_index"), episodeCount: item.episodeCount)
                }
            } catch {
                guard !Task.isCancelled, registry.active === source, revision == loadID,
                      registry.account.loggedIn == loggedIn, registry.account.userId == accountId else { return }
                likesError = (error as? SourceError)?.message ?? "点赞记录加载失败"
            }
            loadingLikes = false
        }
    }

    private func mergeRemote(_ source: any SourceAdapter, revision: UUID, accountId: String) async {
        func current() -> Bool {
            !Task.isCancelled && sourceId == source.record.id && revision == loadID
                && registry.account.loggedIn && registry.account.userId == accountId
        }
        await loadRemoteLikes(source, revision: revision, accountId: accountId, loggedIn: true)
        guard current() else { return }
        if source.supports(Cap.history),
           let page = try? await source.history(cursor: "", limit: 50), current() {
            var list = entries
            HistoryMerge.merge(page.items, into: &list, sourceId: source.record.id)
            entries = list
        }
        if !source.usesHongguoCloudCollections, source.supports(Cap.favorites),
           let page = try? await source.favorites(cursor: "", limit: 50), current() {
            var list = favorites
            Self.merge(page.items, into: &list, sourceId: source.record.id)
            favorites = list
        }
        if source.supports(Cap.follow),
           let page = try? await source.follows(cursor: "", limit: 50), current() {
            var list = follows
            Self.merge(page.items, into: &list, sourceId: source.record.id)
            follows = list
        }
        if source.supports(Cap.reservation),
           let page = try? await source.reservations(cursor: "", limit: 50), current() {
            var list = reservations
            Self.merge(page.items, into: &list, sourceId: source.record.id)
            reservations = list
        }
    }

    private static func merge(_ items: [Item], into list: inout [LibraryEntry], sourceId: String) {
        var seen = Set(list.map(\.itemId))
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        for (offset, item) in items.enumerated() where !item.id.isEmpty && !seen.contains(item.id) {
            list.append(LibraryEntry(sourceId: sourceId, itemId: item.id,
                                     title: item.title, cover: item.cover,
                                     updatedAt: now - Int64(offset), episodeCount: item.episodeCount))
            seen.insert(item.id)
        }
        list.sort { $0.updatedAt > $1.updatedAt }
    }

    private func remove(_ entry: LibraryEntry, table: String) async {
        guard let source, source.record.id == entry.sourceId else { return }
        let loggedIn = registry.account.loggedIn
        do {
            if table == "follows", loggedIn, source.supports(Cap.follow) {
                try await source.setFollow(itemId: entry.itemId, followed: false)
            }
            if table == "reservations", loggedIn, source.supports(Cap.reservation) {
                try await source.setReservation(itemId: entry.itemId, reserve: false)
            }
            try await library.remove(sourceId: entry.sourceId, itemId: entry.itemId, table: table)
            guard sourceId == entry.sourceId else { return }
            switch table {
            case "history":
                entries.removeAll { $0.itemId == entry.itemId }
                progressByItem.removeValue(forKey: entry.itemId)
            case "favorites": favorites.removeAll { $0.itemId == entry.itemId }
            case "follows": follows.removeAll { $0.itemId == entry.itemId }
            case "reservations": reservations.removeAll { $0.itemId == entry.itemId }
            default: break
            }
        } catch { toast.show((error as? SourceError)?.message ?? "移除失败") }
    }

    private func removeSelectedFavorites() async {
        guard let source, !removingFavorites else { return }
        let ids = selected
        let requestSourceId = source.record.id
        if source.usesHongguoCloudCollections {
            guard source.supportsHongguoCloudCollections, registry.account.loggedIn else { return }
            let accountId = registry.account.userId
            func isCurrent() -> Bool {
                guard let active = registry.active, active === source else { return false }
                return registry.account.loggedIn && registry.account.userId == accountId
            }
            removingFavorites = true
            cloudFavoritesLoadID = UUID()
            loadingCloudFavorites = false
            var removed = Set<String>()
            var failed = false
            for id in ids {
                guard isCurrent(), !Task.isCancelled else { break }
                do {
                    if try await registry.setHongguoFavorite(source: source, itemId: id, favorite: false) {
                        removed.insert(id)
                    } else if isCurrent() {
                        failed = true
                    }
                } catch { failed = true }
            }
            if sourceId == requestSourceId { removingFavorites = false }
            guard isCurrent() else { return }
            favorites.removeAll { removed.contains($0.itemId) }
            selected.subtract(removed)
            if selected.isEmpty { selecting = false }
            if failed { toast.show("部分收藏移除失败，请重试") }
            if favorites.isEmpty, !cloudFavoritesCursor.isEmpty {
                await loadCloudFavorites(reset: true)
            }
        } else {
            removingFavorites = true
            let syncRemote = source.supports(Cap.favorite) && registry.account.loggedIn
            var removed = Set<String>()
            var failed = false
            for id in ids {
                guard !Task.isCancelled, sourceId == requestSourceId else { break }
                do {
                    if syncRemote {
                        try await source.setFavorite(itemId: id, favorite: false)
                    }
                    try await library.remove(sourceId: requestSourceId, itemId: id, table: "favorites")
                    removed.insert(id)
                } catch { failed = true }
            }
            if sourceId == requestSourceId { removingFavorites = false }
            guard sourceId == requestSourceId else { return }
            selected.subtract(removed)
            if selected.isEmpty { selecting = false }
            if failed { toast.show("部分收藏移除失败，请重试") }
            await load()
        }
    }

    private func openEntry(_ entry: LibraryEntry) {
        guard sourceId == entry.sourceId else { return }
        if source?.supports(Cap.detail) == true { navigation.openDetail(entry.toItem()) }
        else if source?.supports(Cap.play) == true { continuePlayback(entry) }
    }

    private func continuePlayback(_ entry: LibraryEntry) {
        guard let source, source.record.id == entry.sourceId else { return }
        guard source.supports(Cap.play) else {
            if source.supports(Cap.detail) { navigation.openDetail(entry.toItem()) }
            return
        }
        let rows = historyProgress(for: entry)
        let startPosition: Int64
        if let match = rows.first(where: { !$0.episodeId.isEmpty && $0.episodeId == entry.episodeId }) {
            startPosition = match.resumePositionMs
        } else if HistoryCompletion.isFinished(entry: entry, progress: rows) {
            startPosition = 0
        } else {
            startPosition = entry.progress < 0.98 ? entry.positionMs : 0
        }
        coordinator.open(PlaybackRequest(
            sourceId: source.record.id, itemId: entry.itemId, title: entry.title,
            cover: entry.cover, episodeId: entry.episodeId, startPositionMs: startPosition,
            episodeCount: entry.episodeCount
        ))
    }
}

struct PersonGlyph: View {
    var body: some View {
        Image(systemName: FpIcons.library)
            .font(.system(size: 24, weight: .regular))
            .foregroundStyle(FpColor.text3)
            .accessibilityHidden(true)
    }
}

struct LibraryPosterCell: View {
    let entry: LibraryEntry
    let selecting: Bool
    let selected: Bool
    var episodeCaption: String? = nil
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(alignment: .leading, spacing: 4) {
                FpRemoteImage(url: entry.cover, ratio: 3.0 / 4.0,
                              fallbackTitle: entry.title)
                    .overlay(alignment: .topTrailing) {
                        if selecting {
                            Image(systemName: selected ? FpIcons.checkSquare : FpIcons.square)
                                .font(.system(size: 20, weight: .medium))
                                .foregroundStyle(.white).fpMediaShadow()
                                .frame(width: 24, height: 24)
                                .padding(6)
                                .accessibilityHidden(true)
                        }
                    }
                    .opacity(selecting && !selected ? 0.6 : 1)
                Text(entry.title)
                    .fpFont(.body).fontWeight(.semibold)
                    .foregroundStyle(FpColor.text)
                    .lineLimit(2)
                if let episodeCaption {
                    Text(episodeCaption).fpFont(.micro).foregroundStyle(FpColor.text3)
                }
            }
        }
        .buttonStyle(FpCardButtonStyle())
        .accessibilityLabel([entry.title, episodeCaption].compactMap { $0 }.joined(separator: "，"))
        .accessibilityValue(selecting ? (selected ? "已选中" : "未选中") : "")
        .accessibilityHint(selecting ? (selected ? "轻点取消选择" : "轻点选择") : "")
        .accessibilityAddTraits(selecting && selected ? .isSelected : [])
    }
}

struct AccountSheet: View {
    let source: any SourceAdapter
    let onLogout: () -> Void
    @EnvironmentObject private var registry: SourceRegistry
    @Environment(\.dismiss) private var dismiss
    @State private var confirmLogout = false

    var body: some View {
        VStack(spacing: FpSpacing.x4) {
            FpSheetHeader(title: "账号", onClose: { dismiss() })
            VStack(spacing: FpSpacing.x2) {
                ZStack {
                    if FpArtwork.validURL(registry.account.avatar) != nil {
                        FpFillImage(url: registry.account.avatar,
                                    fallbackTitle: registry.account.displayName, contentMode: .fill)
                            .frame(width: 64, height: 64)
                            .clipShape(Circle())
                    } else {
                        PersonGlyph()
                    }
                }
                .frame(width: 64, height: 64)
                Text(registry.account.displayName)
                    .fpFont(.title).foregroundStyle(FpColor.text)
                if !registry.account.userId.isEmpty {
                    Text("ID \(registry.account.userId)")
                        .fpFont(.micro).foregroundStyle(FpColor.text3)
                }
                Text(source.record.name)
                    .fpFont(.micro).fontWeight(.regular).foregroundStyle(FpColor.text3)
            }
            Button("退出登录") {
                confirmLogout = true
            }
            .buttonStyle(FpPrimaryButtonStyle())
            .padding(.horizontal, FpSpacing.x4)
            Spacer()
        }
        .background(FpCanvas())
        .confirmationDialog("退出当前账号？", isPresented: $confirmLogout) {
            Button("退出登录", role: .destructive) { onLogout() }
            Button("取消", role: .cancel) {}
        } message: {
            Text("退出后将清除本机保存的账号凭据，本地历史与收藏保留。")
        }
    }
}

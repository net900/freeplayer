import SwiftUI
import Combine

private struct FavoriteChoice: Identifiable {
    let id: String
    let item: Item
    let group: CloudFavoriteGroup
}

private struct LikeChoice: Identifiable {
    let id: String
    let itemId: String
    let title: String
    let cover: String
    let rows: [Item]
}

enum LibraryTab: String, CaseIterable, Identifiable, Hashable {
    case history, favorites, likes, following, reservations, downloads
    var id: String { rawValue }
    var title: String {
        switch self {
        case .history: return "历史"
        case .favorites: return "收藏"
        case .likes: return "点赞"
        case .following: return "追更"
        case .reservations: return "预约"
        case .downloads: return "下载"
        }
    }
}

/// Non-publishing load token: starting a silent refresh must not invalidate
/// the whole Library ScrollView and cause an elastic bounce.
private final class LibraryLoadToken {
    var value = UUID()
}

struct LibraryView: View {
    @EnvironmentObject private var registry: SourceRegistry
    @EnvironmentObject private var library: LibraryStore
    @EnvironmentObject private var navigation: NavigationCoordinator
    @EnvironmentObject private var switcher: SourceSwitcher
    @EnvironmentObject private var auth: AuthGate
    @EnvironmentObject private var toast: ToastCenter
    @EnvironmentObject private var coordinator: PlayerCoordinator
    @EnvironmentObject private var settings: SettingsStore
    @EnvironmentObject private var network: NetworkMonitor
    @Environment(\.dismiss) private var dismiss
    @Environment(\.fpDisplay) private var display
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @StateObject private var downloadStore = DownloadStore.shared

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
    @State private var cloudFavoriteGroups: [String: CloudFavoriteGroup] = [:]
    @State private var cloudLikeGroups: [String: [Item]] = [:]
    @State private var cloudReservationIds: [String: String] = [:]
    @State private var favoriteChoice: FavoriteChoice?
    @State private var likeChoice: LikeChoice?
    @State private var loadingCloudFavorites = false
    @State private var removingFavorites = false
    @State private var likes: [LibraryEntry] = []
    @State private var likesError: String?
    @State private var loadingLikes = false
    @State private var loadToken = LibraryLoadToken()
    @State private var follows: [LibraryEntry] = []
    @State private var followsError: String?
    @State private var reservations: [LibraryEntry] = []
    @State private var reservationsError: String?
    @State private var loading = true
    @State private var hasLoadedOnce = false
    @State private var deleteConfirm: String?
    @State private var deleteTask: Task<Void, Never>?
    @State private var showClearHistory = false
    @State private var pendingDownloadAction: (() -> Void)?
    @State private var selecting = false
    @State private var selected: Set<String> = []
    @State private var batchBusy = false
    @State private var showBatchDeleteConfirm = false
    @State private var hiddenCloudHistoryIds: Set<String> = []
    @State private var showAccount = false
    private var libraryColumns: [GridItem] {
        fpPosterGridColumns(landscape: display.landscape())
    }

    private var source: (any SourceAdapter)? { registry.active }
    private var sourceId: String { source?.record.id ?? "" }
    private var sourceDownloads: [DownloadItem] {
        let current = sourceId
        guard !current.isEmpty else { return [] }
        return downloadStore.items.filter { $0.sourceId == current }
    }
    private var cloudCollections: Bool { source?.usesCloudCollections == true }
    private var visibleFavorites: [LibraryEntry] {
        guard cloudCollections else { return favorites }
        return registry.account.loggedIn && cloudFavoritesAccount == registry.account.userId ? favorites : []
    }

    private var activeTab: LibraryTab {
        availableTabs.contains(tab) ? tab : .history
    }

    private var selectableIds: [String] {
        switch activeTab {
        case .history: return filteredHistory.map(\.itemId)
        case .favorites: return visibleFavorites.map(\.itemId)
        case .likes: return likes.map(\.itemId)
        case .following: return follows.map(\.itemId)
        case .reservations: return reservations.map(\.itemId)
        case .downloads: return sourceDownloads.map(\.id)
        }
    }

    private var hiddenCloudHistoryKey: String { "fp_hidden_cloud_history_\(sourceId)" }

    private func loadHiddenCloudHistory() {
        hiddenCloudHistoryIds = Set(UserDefaults.standard.stringArray(forKey: hiddenCloudHistoryKey) ?? [])
    }

    private func hideCloudHistory(_ ids: [String]) {
        guard !ids.isEmpty else { return }
        hiddenCloudHistoryIds.formUnion(ids)
        UserDefaults.standard.set(Array(hiddenCloudHistoryIds), forKey: hiddenCloudHistoryKey)
    }

    private func toggleSelect(_ id: String) {
        guard !batchBusy else { return }
        if selected.contains(id) { selected.remove(id) } else { selected.insert(id) }
    }

    private func toggleSelectAll() {
        guard !batchBusy else { return }
        let ids = selectableIds
        if !ids.isEmpty && selected.count == ids.count {
            selected.removeAll()
        } else {
            selected = Set(ids)
        }
    }

    private func toggleManage() {
        guard !batchBusy, !removingFavorites else { return }
        if selecting {
            selecting = false
            selected.removeAll()
        } else {
            selecting = true
            selected.removeAll()
            deleteConfirm = nil
        }
    }

    @ViewBuilder
    private func manageButton(enabled: Bool = true) -> some View {
        Button(selecting ? "完成" : "管理") { toggleManage() }
            .buttonStyle(FpGhostButtonStyle())
            .disabled(!enabled || batchBusy || removingFavorites)
            .accessibilityLabel(selecting ? "完成管理" : "批量管理")
    }

    private var availableTabs: [LibraryTab] {
        var tabs: [LibraryTab] = [.history]
        if !cloudCollections || source?.supportsCloudCollections == true { tabs.append(.favorites) }
        if source?.usesLocalVideoLikes == true || source?.supports(Cap.likes) == true { tabs.append(.likes) }
        if source?.supports(Cap.auth) == true {
            if source?.supports(Cap.follow) == true { tabs.append(.following) }
            if source?.supports(Cap.reservation) == true { tabs.append(.reservations) }
        }
        if source?.supports(Cap.download) == true || !sourceDownloads.isEmpty {
            tabs.append(.downloads)
        }
        return tabs
    }

    var body: some View {
        VStack(spacing: 0) {
            header
            if source?.supports(Cap.auth) == true {
                accountHeader
                    .padding(.bottom, FpSpacing.x1)
            }
            tabRow
                .padding(.bottom, FpSpacing.x1)
            ScrollView {
                VStack(alignment: .leading, spacing: FpSpacing.x3) {
                    switch availableTabs.contains(tab) ? tab : .history {
                    case .history: historyContent
                    case .favorites, .likes: shelfContent
                    case .following, .reservations: followingContent
                    case .downloads: downloadsContent
                    }
                }
                .padding(.top, FpSpacing.x2)
                .padding(.bottom, FpSpacing.x8)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            if selecting {
                batchBar
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .animation(FpMotion.animation(FpMotion.quick, reduceMotion: reduceMotion), value: selecting)
        .background(FpCanvas())
        .toolbar(.hidden, for: .navigationBar)
        .task(id: "\(sourceId)|\(registry.account.loggedIn)|\(registry.account.userId)") {
            loadHiddenCloudHistory()
            await load(silent: hasLoadedOnce)
        }
        .onAppear {
            if let requested = navigation.libraryTabRequest {
                tab = requested
                navigation.libraryTabRequest = nil
            }
        }
        .onChange(of: navigation.libraryTabRequest) { requested in
            if let requested {
                tab = requested
                navigation.libraryTabRequest = nil
            }
        }
        .onChange(of: tab) { _ in
            clearSelection()
            Task { await load(silent: true) }
        }
        .onChange(of: historyFilter) { _ in clearSelection() }
        .onChange(of: sourceId) { _ in resetState(); loadHiddenCloudHistory() }
        .onChange(of: registry.account.loggedIn) { _ in clearSelection() }
        .onChange(of: registry.account.userId) { _ in clearSelection() }
        .onChange(of: registry.cloudFavoriteChanges) { _ in
            if cloudCollections && !removingFavorites { Task { await loadCloudFavorites(reset: true) } }
        }
        .onChange(of: coordinator.request?.id) { id in
            if id == nil { Task { await load(silent: true) } }
        }
        .onReceive(NotificationCenter.default.publisher(for: .fpTabDidChange)) { note in
            guard let raw = note.userInfo?["selected"] as? String,
                  raw == AppTab.library.rawValue else { return }
            Task {
                // Only re-read local history/progress after leaving the feed.
                // Avoid cloud refreshes here: publishing unchanged lists or
                // loading flags while the tab appears causes scroll bounce.
                try? await Task.sleep(nanoseconds: 120_000_000)
                guard !Task.isCancelled, navigation.selectedTab == .library else { return }
                let id = sourceId
                guard !id.isEmpty else { return }
                if let history = try? await library.history(sourceId: id) {
                    guard !Task.isCancelled, sourceId == id, navigation.selectedTab == .library else { return }
                    if history != entries { entries = history }
                }
                if let progress = try? await library.allEpisodeProgress(sourceId: id) {
                    guard !Task.isCancelled, sourceId == id, navigation.selectedTab == .library else { return }
                    let grouped = Dictionary(grouping: progress, by: \.itemId)
                    if grouped != progressByItem { progressByItem = grouped }
                }
            }
        }
        .onChange(of: navigation.library.count) { count in
            if count == 0 { Task { await load(silent: true) } }
        }
        .confirmationDialog("使用移动网络下载？", isPresented: Binding(
            get: { pendingDownloadAction != nil },
            set: { if !$0 { pendingDownloadAction = nil } }
        )) {
            Button("继续下载") {
                settings.update { $0.mobileDownloadNoticeSeen = true }
                let action = pendingDownloadAction
                pendingDownloadAction = nil
                action?()
            }
            Button("取消", role: .cancel) { pendingDownloadAction = nil }
        } message: {
            Text("当前未连接 Wi-Fi，继续下载会消耗移动数据流量。")
        }
        .confirmationDialog("清空观看记录？", isPresented: $showClearHistory) {
            Button("清空", role: .destructive) {
                Task {
                    guard let source else { return }
                    let id = source.record.id
                    let ids = entries.map(\.itemId)
                    if cloudBackedHistory { hideCloudHistory(ids) }
                    for entry in entries {
                        try? await library.removeHistory(sourceId: id, itemId: entry.itemId)
                    }
                    guard sourceId == id else { return }
                    entries = []
                    progressByItem = [:]
                    deleteConfirm = nil
                    toast.show("观看记录已清空")
                }
            }
            Button("取消", role: .cancel) {}
        }
        .confirmationDialog(batchConfirmTitle, isPresented: $showBatchDeleteConfirm) {
            Button(batchConfirmAction, role: .destructive) {
                Task { await performBatchDelete() }
            }
            Button("取消", role: .cancel) {}
        } message: {
            Text("所选内容将从列表中移除，此操作无法撤销。")
        }
        .sheet(item: $favoriteChoice) { choice in
            cloudFavoriteSheet(choice)
        }
        .sheet(item: $likeChoice) { choice in
            cloudLikeSheet(choice)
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
                .overlay {
                    Circle().strokeBorder(FpColor.accent.opacity(0.45), lineWidth: 1.5).allowsHitTesting(false)
                }
                VStack(alignment: .leading, spacing: 3) {
                    Text(logged ? "已登录" : "账号")
                        .fpFont(.micro).fontWeight(.semibold).tracking(0.6)
                        .foregroundStyle(FpColor.accent)
                    Text(logged ? registry.account.displayName : "登录账号")
                        .fpFont(.title).foregroundStyle(FpColor.text)
                        .lineLimit(1)
                }
                Spacer()
                Image(systemName: FpIcons.chevronRight)
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(FpColor.text3)
            }
            .frame(minHeight: 56)
            .contentShape(Rectangle())
            .fpSurfaceCard(padding: 14, radius: FpRadius.xl)
            .padding(.horizontal, FpSpacing.x4)
        }
        .buttonStyle(FpCardButtonStyle())
        .accessibilityLabel(logged ? "账号信息" : "登录账号")
        .accessibilityIdentifier("library-account-button")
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
                    Button("清空") { showClearHistory = true }
                        .buttonStyle(FpGhostButtonStyle())
                        .accessibilityLabel("清空观看记录")
                        .disabled(batchBusy || selecting)
                    manageButton()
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
        let landscape = display.landscape()
        return HStack(alignment: .center, spacing: FpSpacing.x2) {
            if selecting {
                Image(systemName: selected.contains(entry.itemId) ? FpIcons.checkSquare : FpIcons.square)
                    .font(.system(size: 20, weight: .medium))
                    .foregroundStyle(selected.contains(entry.itemId) ? FpColor.accent : FpColor.text3)
                    .frame(width: 24)
                    .accessibilityHidden(true)
            }
            Button {
                if selecting { toggleSelect(entry.itemId) } else { continuePlayback(entry) }
            } label: {
                HStack(alignment: .center, spacing: FpSpacing.x3) {
                    FpRemoteImage(url: entry.cover, ratio: display.coverAspectRatio,
                                  fallbackTitle: entry.title)
                        .frame(width: landscape ? 128 : 80, height: landscape ? 72 : 104)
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
            .disabled(!selecting && source?.supportsAny([Cap.play, Cap.detail]) != true)
            if !selecting {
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
            if !selecting {
                Button("删除观看记录", role: .destructive) {
                    confirmDelete(entry)
                }
            }
        }
    }

    private var cloudBackedHistory: Bool {
        guard let source else { return false }
        return source.supports(Cap.history) && registry.account.loggedIn
    }

    private func confirmDelete(_ entry: LibraryEntry) {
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
                if !list.isEmpty { manageButton() }
            }
            .padding(.horizontal, FpSpacing.x4)

            if cloudShelf && !registry.account.loggedIn {
                FpStateView(icon: FpIcons.bookmark, title: "登录后查看收藏",
                            message: "收藏由\(source?.record.name ?? "当前")账号管理。",
                            actionTitle: "登录", action: { if let source { auth.require(source) } })
            } else if tab == .likes && source?.videoLikeNeedsLogin == true && !registry.account.loggedIn {
                FpStateView(icon: FpIcons.heart, title: "登录后查看点赞", message: "点赞由当前内容源管理。",
                            actionTitle: "登录", action: { if let source { auth.require(source) } })
            } else if (loading && list.isEmpty)
                        || (tab == .likes && list.isEmpty && loadingLikes)
                        || (cloudShelf && list.isEmpty && loadingCloudFavorites) {
                skeletonGrid
            } else if tab == .favorites, !cloudShelf, list.isEmpty, let favoritesError {
                FpInlineError(message: favoritesError) { Task { await load() } }
            } else if tab == .likes, list.isEmpty, let likesError {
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
                            episodeCaption: shelfCaption(entry, cloudShelf: cloudShelf)
                        ) {
                            if selecting {
                                if selected.contains(entry.itemId) { selected.remove(entry.itemId) }
                                else { selected.insert(entry.itemId) }
                            } else if tab == .favorites && cloudShelf {
                                openCloudFavorite(entry)
                            } else if tab == .likes {
                                let rows = cloudLikeGroups[entry.itemId] ?? []
                                if rows.count > 1, source?.supports(Cap.play) == true {
                                    likeChoice = LikeChoice(id: entry.itemId, itemId: entry.itemId,
                                                            title: entry.title, cover: entry.cover, rows: rows)
                                } else if !entry.episodeId.isEmpty, source?.supports(Cap.play) == true {
                                    continuePlayback(entry)
                                } else {
                                    openEntry(entry)
                                }
                            } else if cloudShelf, !entry.episodeId.isEmpty, source?.supports(Cap.play) == true {
                                continuePlayback(entry)
                            } else {
                                openEntry(entry)
                            }
                        }
                        .disabled(!selecting && source?.supportsAny([Cap.play, Cap.detail]) != true)
                        .contextMenu {
                            if !selecting, tab == .likes {
                                Button("移除点赞", role: .destructive) {
                                    Task { await remove(entry, table: "likes") }
                                }
                            } else if !selecting, tab == .favorites, !cloudShelf {
                                Button("移除收藏", role: .destructive) {
                                    Task { await remove(entry, table: "favorites") }
                                }
                            }
                        }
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
            }
        }
    }

    // MARK: - following

    private var followingContent: some View {
        LazyVStack(alignment: .leading, spacing: FpSpacing.x2) {
            let list = tab == .following ? follows : reservations
            let error = tab == .following ? followsError : reservationsError
            if !list.isEmpty {
                HStack(spacing: FpSpacing.x2) {
                    Text(tab == .following ? "追更 \(list.count)" : "预约 \(list.count)")
                        .fpFont(.body).foregroundStyle(FpColor.text2)
                    Spacer()
                    manageButton()
                }
                .padding(.horizontal, FpSpacing.x4)
            }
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
                if tab == .reservations {
                    let online = list.filter(\.online)
                    let waiting = list.filter { !$0.online }
                    if !waiting.isEmpty {
                        sectionLabel("即将上线", count: waiting.count)
                        ForEach(waiting) { entry in reservationRow(entry) }
                    }
                    if !online.isEmpty {
                        sectionLabel("已上线", count: online.count)
                        ForEach(online) { entry in reservationRow(entry) }
                    }
                } else {
                    ForEach(list) { entry in followingRow(entry) }
                }
            }
        }
    }

    private func sectionLabel(_ title: String, count: Int) -> some View {
        HStack(spacing: 6) {
            Text(title).fpFont(.title).foregroundStyle(FpColor.text)
                .accessibilityAddTraits(.isHeader)
            Text("\(count)").fpFont(.micro).foregroundStyle(FpColor.text3)
            Spacer()
        }
        .padding(.horizontal, FpSpacing.x4)
        .padding(.top, FpSpacing.x2)
    }

    private func followingRow(_ entry: LibraryEntry) -> some View {
        HStack(spacing: FpSpacing.x3) {
            if selecting {
                Image(systemName: selected.contains(entry.itemId) ? FpIcons.checkSquare : FpIcons.square)
                    .font(.system(size: 20, weight: .medium))
                    .foregroundStyle(selected.contains(entry.itemId) ? FpColor.accent : FpColor.text3)
                    .frame(width: 24)
                    .accessibilityHidden(true)
            }
            Button {
                if selecting { toggleSelect(entry.itemId) } else { openEntry(entry) }
            } label: {
                HStack(spacing: FpSpacing.x3) {
                    FpRemoteImage(url: entry.cover, ratio: display.coverAspectRatio, fallbackTitle: entry.title)
                        .frame(width: display.landscape() ? 104 : 56)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(entry.title).fpFont(.title).foregroundStyle(FpColor.text).lineLimit(2)
                        Text(entry.reserveDate.isEmpty ? "有更新时提醒" : entry.reserveDate)
                            .fpFont(.micro).fontWeight(.regular).foregroundStyle(FpColor.text3).lineLimit(1)
                    }
                    Spacer(minLength: 4)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(FpCardButtonStyle())
            .disabled(!selecting && source?.supportsAny([Cap.detail, Cap.play]) != true)
            if !selecting {
                Button {
                    Task { await remove(entry, table: "follows") }
                } label: {
                    Text("移除").fpFont(.micro).foregroundStyle(FpColor.text)
                        .frame(width: 52, height: 44).contentShape(Rectangle())
                }
                .buttonStyle(FpCardButtonStyle())
                .accessibilityLabel("移除\(entry.title)")
            }
        }
        .padding(.horizontal, FpSpacing.x4)
        .padding(.vertical, FpSpacing.x1)
    }

    private func reservationRow(_ entry: LibraryEntry) -> some View {
        HStack(spacing: FpSpacing.x3) {
            if selecting {
                Image(systemName: selected.contains(entry.itemId) ? FpIcons.checkSquare : FpIcons.square)
                    .font(.system(size: 20, weight: .medium))
                    .foregroundStyle(selected.contains(entry.itemId) ? FpColor.accent : FpColor.text3)
                    .frame(width: 24)
                    .accessibilityHidden(true)
            }
            Button {
                if selecting { toggleSelect(entry.itemId) } else { openEntry(entry) }
            } label: {
                HStack(spacing: FpSpacing.x3) {
                    FpRemoteImage(url: entry.cover, ratio: display.coverAspectRatio, fallbackTitle: entry.title)
                        .frame(width: display.landscape() ? 104 : 56)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(entry.title).fpFont(.title).foregroundStyle(FpColor.text).lineLimit(2)
                        Text(entry.reserveDate.isEmpty ? (entry.online ? "已上线" : "等待上线") : entry.reserveDate)
                            .fpFont(.micro).fontWeight(.regular).foregroundStyle(FpColor.text3).lineLimit(1)
                    }
                    Spacer(minLength: 4)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(FpCardButtonStyle())
            .disabled(!selecting && source?.supportsAny([Cap.detail, Cap.play]) != true)
            if !selecting {
                Button {
                    Task { await remove(entry, table: "reservations") }
                } label: {
                    Text("移除").fpFont(.micro).foregroundStyle(FpColor.text)
                        .frame(width: 52, height: 44).contentShape(Rectangle())
                }
                .buttonStyle(FpCardButtonStyle())
                .accessibilityLabel("移除\(entry.title)")
            }
        }
        .padding(.horizontal, FpSpacing.x4)
        .padding(.vertical, FpSpacing.x1)
    }

    @ViewBuilder
    private var downloadsContent: some View {
        let list = sourceDownloads
        VStack(alignment: .leading, spacing: FpSpacing.x2) {
            HStack(spacing: FpSpacing.x2) {
                Text("离线下载").fpFont(.title).foregroundStyle(FpColor.text)
                    .accessibilityAddTraits(.isHeader)
                Text("\(list.count) 条").fpFont(.micro).foregroundStyle(FpColor.text3)
                Spacer()
                if list.contains(where: { $0.isDownloading }) {
                    Button("暂停全部") {
                        for item in list where item.isDownloading {
                            downloadStore.pause(id: item.id)
                        }
                    }
                    .buttonStyle(FpGhostButtonStyle())
                }
                if list.contains(where: { $0.isPaused }) {
                    Button("继续全部") {
                        guard let source else { return }
                        let paused = list.filter(\.isPaused)
                        guard !paused.isEmpty else { return }
                        guardedDownload {
                            for entry in paused {
                                downloadStore.resume(id: entry.id, source: source)
                            }
                        }
                    }
                    .buttonStyle(FpGhostButtonStyle())
                }
                if !list.isEmpty { manageButton() }
            }
            .padding(.horizontal, FpSpacing.x4)
            .padding(.top, FpSpacing.x2)
            if list.isEmpty {
                FpStateView(icon: FpIcons.download, title: "还没有离线内容",
                            message: "在作品详情或播放页选择剧集下载，完成后可离线播放。")
            } else {
                ForEach(list) { entry in
                    downloadRow(entry)
                }
            }
        }
    }

    private func downloadRow(_ entry: DownloadItem) -> some View {
        HStack(spacing: FpSpacing.x3) {
            if selecting {
                Button { toggleSelect(entry.id) } label: {
                    Image(systemName: selected.contains(entry.id) ? FpIcons.checkSquare : FpIcons.square)
                        .font(.system(size: 20, weight: .medium))
                        .foregroundStyle(selected.contains(entry.id) ? FpColor.accent : FpColor.text3)
                        .frame(width: 32, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(FpCardButtonStyle())
                .accessibilityLabel(selected.contains(entry.id) ? "取消选择\(entry.title)" : "选择\(entry.title)")
            }
            Button {
                if selecting { toggleSelect(entry.id); return }
                guard entry.isCompleted, let source else { return }
                openDownload(entry, source: source)
            } label: {
                let coverWidth: CGFloat = display.landscape() ? 112 : 64
                ZStack(alignment: .bottom) {
                    FpRemoteImage(url: entry.cover,
                                  ratio: display.coverAspectRatio,
                                  fallbackTitle: entry.title)
                        .frame(width: coverWidth)
                    if entry.isDownloading {
                        FpProgressLine(progress: entry.progress)
                    }
                }
                .frame(width: coverWidth)
                .contentShape(Rectangle())
            }
            .buttonStyle(FpCardButtonStyle())
            .disabled(!selecting && !entry.isCompleted)
            VStack(alignment: .leading, spacing: 4) {
                Text(entry.title).fpFont(.title).foregroundStyle(FpColor.text).lineLimit(2)
                Text(downloadSubtitle(entry)).fpFont(.micro).foregroundStyle(FpColor.text3).lineLimit(1)
                if entry.isDownloading {
                    ProgressView(value: min(1, max(0, entry.progress)))
                        .tint(FpColor.accent)
                    Text("\(Int(entry.progress * 100))%").fpFont(.micro).foregroundStyle(FpColor.text3)
                } else if let error = entry.error, !entry.isCompleted {
                    Text(error).fpFont(.micro).foregroundStyle(FpColor.danger).lineLimit(2)
                }
            }
            Spacer(minLength: 4)
            if selecting {
                EmptyView()
            } else if entry.isDownloading {
                Button {
                    downloadStore.pause(id: entry.id)
                } label: {
                    Text("暂停").fpFont(.micro).foregroundStyle(FpColor.text)
                        .frame(width: 44, height: 44).contentShape(Rectangle())
                }
                .buttonStyle(FpCardButtonStyle())
                .accessibilityLabel("暂停下载\(entry.title)")
                Button {
                    downloadStore.cancel(id: entry.id)
                } label: {
                    Text("取消").fpFont(.micro).foregroundStyle(FpColor.text)
                        .frame(width: 44, height: 44).contentShape(Rectangle())
                }
                .buttonStyle(FpCardButtonStyle())
                .accessibilityLabel("取消下载\(entry.title)")
            } else if entry.isPaused {
                Button {
                    guard let source else { return }
                    guardedDownload { downloadStore.resume(id: entry.id, source: source) }
                } label: {
                    Text("继续").fpFont(.micro).foregroundStyle(FpColor.accent)
                        .frame(width: 48, height: 44).contentShape(Rectangle())
                }
                .buttonStyle(FpCardButtonStyle())
                .disabled(source == nil)
                .accessibilityLabel("继续下载\(entry.title)")
                Button {
                    downloadStore.delete(id: entry.id)
                } label: {
                    Image(systemName: FpIcons.close).font(.system(size: 14, weight: .semibold))
                        .foregroundStyle(FpColor.text3).frame(width: 40, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(FpCardButtonStyle())
                .accessibilityLabel("删除下载\(entry.title)")
            } else if entry.isCompleted {
                Button {
                    guard let source else { return }
                    openDownload(entry, source: source)
                } label: {
                    Text("播放").fpFont(.micro).fontWeight(.semibold).foregroundStyle(FpColor.accent)
                        .frame(width: 48, height: 44).contentShape(Rectangle())
                }
                .buttonStyle(FpCardButtonStyle())
                .disabled(source == nil)
                .accessibilityLabel("离线播放\(entry.title)")
                Menu {
                    Button("删除下载", role: .destructive) { downloadStore.delete(id: entry.id) }
                } label: {
                    Image(systemName: FpIcons.more).font(.system(size: 16, weight: .medium))
                        .foregroundStyle(FpColor.text2).frame(width: 40, height: 44)
                        .contentShape(Rectangle())
                }
                .accessibilityLabel("更多下载操作")
            } else {
                Button {
                    guard let source else { return }
                    guardedDownload { downloadStore.retry(id: entry.id, source: source) }
                } label: {
                    Text("重试").fpFont(.micro).foregroundStyle(FpColor.accent)
                        .frame(width: 48, height: 44).contentShape(Rectangle())
                }
                .buttonStyle(FpCardButtonStyle())
                .disabled(source == nil)
                Button {
                    downloadStore.delete(id: entry.id)
                } label: {
                    Image(systemName: FpIcons.close).font(.system(size: 14, weight: .semibold))
                        .foregroundStyle(FpColor.text3).frame(width: 40, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(FpCardButtonStyle())
                .accessibilityLabel("删除下载\(entry.title)")
            }
        }
        .padding(.horizontal, FpSpacing.x4)
        .padding(.vertical, FpSpacing.x1)
    }

    private func downloadSubtitle(_ entry: DownloadItem) -> String {
        var parts: [String] = []
        if !entry.episodeTitle.isEmpty { parts.append(entry.episodeTitle) }
        else if entry.episodeIndex > 0 { parts.append("第 \(entry.episodeIndex) 集") }
        if entry.isCompleted {
            parts.append(entry.container == "hls" ? "HLS" : "MP4")
            if entry.bytes > 0 { parts.append(ByteCountFormatter.string(fromByteCount: entry.bytes, countStyle: .file)) }
        } else if entry.isDownloading {
            parts.append("正在下载")
        } else if entry.isPaused {
            parts.append("已暂停")
        } else {
            parts.append("下载失败")
        }
        return parts.joined(separator: " · ")
    }

    private func guardedDownload(_ action: @escaping () -> Void) {
        if settings.settings.downloadWifiOnly && !network.isWiFi {
            toast.show("仅 Wi-Fi 下载已开启")
            return
        }
        if !network.isWiFi && !settings.settings.mobileDownloadNoticeSeen {
            pendingDownloadAction = action
            return
        }
        action()
    }

    private func openDownload(_ entry: DownloadItem, source: any SourceAdapter) {
        coordinator.open(entry.playbackRequest())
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
                    FpSkeleton(height: display.landscape() ? 96 : 148)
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
        hiddenCloudHistoryIds = []
        entries = []
        progressByItem = [:]
        historyError = nil
        favorites = []
        favoritesError = nil
        cloudFavoritesAccount = nil
        cloudFavoritesLoadID = UUID()
        cloudFavoritesCursor = ""
        cloudFavoritesCursors = []
        cloudFavoriteGroups = [:]
        cloudLikeGroups = [:]
        cloudReservationIds = [:]
        favoriteChoice = nil
        likeChoice = nil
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
        hasLoadedOnce = false
        tab = .history
    }

    private func clearSelection() {
        selecting = false
        selected.removeAll()
        deleteConfirm = nil
        deleteTask?.cancel()
        deleteTask = nil
    }

    private func load(silent: Bool = false) async {
        let revision = UUID()
        loadToken.value = revision
        guard let source else { loading = false; return }
        let showLoading = !silent || !hasLoadedOnce
        if showLoading { loading = true }
        let id = source.record.id
        let account = registry.account
        let cloudCollections = source.usesCloudCollections
        let historyResult = try? await library.history(sourceId: id)
        let progressResult = try? await library.allEpisodeProgress(sourceId: id)
        var savedResult: [LibraryEntry]? = []
        if !cloudCollections {
            savedResult = try? await library.favorites(sourceId: id)
        }
        let followsResult = try? await library.follows(sourceId: id)
        let reservationsResult = try? await library.reservations(sourceId: id)
        guard !Task.isCancelled, let active = registry.active, active === source, revision == loadToken.value,
              registry.account.loggedIn == account.loggedIn, registry.account.userId == account.userId else { return }
        if let historyResult, historyResult != entries { entries = historyResult }
        if let progressResult {
            let grouped = Dictionary(grouping: progressResult, by: \.itemId)
            if grouped != progressByItem { progressByItem = grouped }
        }
        let nextHistoryError = historyResult == nil && entries.isEmpty ? "观看记录读取失败" : nil
        if historyError != nextHistoryError { historyError = nextHistoryError }
        let nextFavoritesError = (!cloudCollections && savedResult == nil && favorites.isEmpty) ? "收藏读取失败" : nil
        if favoritesError != nextFavoritesError { favoritesError = nextFavoritesError }
        if let savedResult, !cloudCollections || !account.loggedIn || cloudFavoritesAccount != account.userId,
           savedResult != favorites {
            favorites = savedResult
        }
        if let followsResult, followsResult != follows { follows = followsResult }
        let nextFollowsError = followsResult == nil && follows.isEmpty ? "追更读取失败" : nil
        if followsError != nextFollowsError { followsError = nextFollowsError }
        if let reservationsResult, reservationsResult != reservations { reservations = reservationsResult }
        let nextReservationsError = reservationsResult == nil && reservations.isEmpty ? "预约读取失败" : nil
        if reservationsError != nextReservationsError { reservationsError = nextReservationsError }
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
        let nextLoadingLikes = source.supports(Cap.likes) && (account.loggedIn || !source.videoLikeNeedsLogin)
        if loadingLikes != nextLoadingLikes { loadingLikes = nextLoadingLikes }
        if loading { loading = false }
        if !hasLoadedOnce { hasLoadedOnce = true }
        if source.usesLocalVideoLikes {
            let showLikesLoading = (availableTabs.contains(tab) ? tab : .history) == .likes && likes.isEmpty
            if showLikesLoading, !loadingLikes { loadingLikes = true }
            do {
                let savedLikes = try await library.localVideoLikes(sourceId: id)
                guard !Task.isCancelled, revision == loadToken.value, registry.active === source else { return }
                if likes != savedLikes { likes = savedLikes }
                if likesError != nil { likesError = nil }
            } catch {
                guard !Task.isCancelled, revision == loadToken.value else { return }
                if likes.isEmpty { likesError = "本机点赞读取失败" }
            }
            if showLikesLoading, loadingLikes { loadingLikes = false }
        } else if !account.loggedIn && loadingLikes {
            await loadRemoteLikes(source, revision: revision, accountId: account.userId, loggedIn: false)
        }
        if account.loggedIn {
            if tab == .favorites && cloudCollections {
                await loadCloudFavorites(reset: true)
            } else if let table = cloudShelfTable(for: tab) {
                await loadCloudShelf(source, table: table, revision: revision,
                                     accountId: account.userId, localHistory: entries)
            } else {
                await mergeRemote(source, revision: revision, accountId: account.userId)
            }
        }
    }

    private func cloudShelfTable(for tab: LibraryTab) -> String? {
        guard let source, registry.account.loggedIn else { return nil }
        switch tab {
        case .history:
            return source.supportsCloudShelf("history") ? "history" : nil
        case .likes:
            return !source.usesLocalVideoLikes && source.supportsCloudShelf("likes") ? "likes" : nil
        case .following:
            return source.supportsCloudShelf("follows") ? "follows" : nil
        case .reservations:
            return source.supportsCloudShelf("reservations") ? "reservations" : nil
        default:
            return nil
        }
    }

    private func fetchCloudShelfPage(_ source: any SourceAdapter, table: String,
                                     cursor: String) async throws -> ItemPage? {
        switch table {
        case "history": return try await source.history(cursor: cursor, limit: 100)
        case "likes": return try await source.likes(cursor: cursor, limit: 100)
        case "follows": return try await source.follows(cursor: cursor, limit: 100)
        case "reservations": return try await source.reservations(cursor: cursor, limit: 100)
        default: return nil
        }
    }

    /// `Item` stores `extra` as `[String: Any]`, so the like groups cannot use `!=`.
    /// Compare the fields the like sheet and captions actually read.
    private func sameLikeGroups(_ lhs: [String: [Item]], _ rhs: [String: [Item]]) -> Bool {
        guard lhs.count == rhs.count else { return false }
        for (id, rows) in lhs {
            guard let other = rhs[id], other.count == rows.count else { return false }
            for (left, right) in zip(rows, other) {
                if left.id != right.id || left.title != right.title || left.cover != right.cover
                    || left.collectionVideoId != right.collectionVideoId
                    || left.extraString("episode_id") != right.extraString("episode_id")
                    || left.extraInt("episode_index") != right.extraInt("episode_index")
                    || left.extraInt("vid_index") != right.extraInt("vid_index") {
                    return false
                }
            }
        }
        return true
    }

    private func cloudShelfEntry(_ item: Item, sourceId: String, table: String) -> LibraryEntry {
        if table == "history" { return LibraryEntry.fromCloudHistory(item, sourceId: sourceId) }
        let info = item.extraString("sub_info")
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        let index = item.extraInt("episode_index") > 0
            ? item.extraInt("episode_index") : item.extraInt("vid_index")
        var detail = info.isEmpty ? item.extraString("online_time") : info
        if table == "follows" {
            let followIndex = item.extraInt("vid_index")
            if item.extraBool("up_to_date") {
                detail = "已看完"
            } else if followIndex > 0 {
                detail = "看到第 \(followIndex) 集"
            }
        }
        let vid = item.collectionVideoId
        return LibraryEntry(sourceId: sourceId, itemId: item.id, title: item.title, cover: item.cover,
                            episodeId: vid.isEmpty ? item.extraString("episode_id") : vid,
                            episodeIndex: index, updatedAt: now, episodeCount: item.episodeCount,
                            reserveDate: detail, online: item.extraBool("is_online"))
    }

    private func loadCloudShelf(_ source: any SourceAdapter, table: String, revision: UUID,
                                accountId: String, localHistory: [LibraryEntry]) async {
        let sourceId = source.record.id
        func current() -> Bool {
            !Task.isCancelled && self.sourceId == sourceId && revision == loadToken.value
                && registry.account.loggedIn && registry.account.userId == accountId
        }
        switch table {
        case "likes": loadingLikes = true
        case "history": if entries.isEmpty { loading = true }
        case "follows": if follows.isEmpty { loading = true }
        case "reservations": if reservations.isEmpty { loading = true }
        default: break
        }
        var history = localHistory
        var collected: [Item] = []
        var cursor = ""
        var seenCursors = Set<String>()
        var pages = 0
        var anyError: Error?
        do {
            var page = try await fetchCloudShelfPage(source, table: table, cursor: cursor)
            while let currentPage = page {
                guard current() else { return }
                pages += 1
                collected.append(contentsOf: currentPage.items)
                if table == "history" {
                    let visible = currentPage.items.filter { !hiddenCloudHistoryIds.contains($0.id) }
                    HistoryMerge.merge(visible, into: &history, sourceId: sourceId)
                    if history != entries { entries = history }
                } else {
                    let valid = collected.filter { !$0.id.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
                    var unique: [Item]
                    if table == "likes" {
                        var order: [String] = []
                        var buckets: [String: [Item]] = [:]
                        for item in valid {
                            if buckets[item.id] == nil { order.append(item.id) }
                            buckets[item.id, default: []].append(item)
                        }
                        if !sameLikeGroups(cloudLikeGroups, buckets) { cloudLikeGroups = buckets }
                        unique = order.compactMap { id in
                            guard let rows = buckets[id] else { return nil }
                            return rows.first { !$0.collectionVideoId.isEmpty } ?? rows.first
                        }
                    } else {
                        var seen = Set<String>()
                        unique = valid.filter { seen.insert($0.id).inserted }
                    }
                    let mapped = unique.map { cloudShelfEntry($0, sourceId: sourceId, table: table) }
                    switch table {
                    case "likes":
                        if likes != mapped { likes = mapped }
                        if loadingLikes { loadingLikes = false }
                    case "follows":
                        if follows != mapped { follows = mapped }
                        if followsError != nil { followsError = nil }
                        if loading { loading = false }
                    case "reservations":
                        var reservationMap: [String: String] = [:]
                        for item in unique {
                            let reserveId = item.extraString("reserve_id")
                            if !reserveId.isEmpty, reservationMap[item.id] == nil {
                                reservationMap[item.id] = reserveId
                            }
                        }
                        if cloudReservationIds != reservationMap { cloudReservationIds = reservationMap }
                        if reservations != mapped { reservations = mapped }
                        if reservationsError != nil { reservationsError = nil }
                        if loading { loading = false }
                    default: break
                    }
                }
                let next = currentPage.next.trimmingCharacters(in: .whitespacesAndNewlines)
                if next.isEmpty || next == cursor || !seenCursors.insert(next).inserted || pages >= 400 { break }
                cursor = next
                do { page = try await fetchCloudShelfPage(source, table: table, cursor: cursor) }
                catch {
                    anyError = error
                    page = nil
                }
            }
        } catch {
            anyError = error
        }
        guard current() else { return }
        switch table {
        case "likes":
            if loadingLikes { loadingLikes = false }
            if collected.isEmpty, let anyError, likes.isEmpty {
                let next = (anyError as? SourceError)?.message ?? "点赞记录加载失败"
                if likesError != next { likesError = next }
            } else if !collected.isEmpty, likesError != nil { likesError = nil }
            if loading { loading = false }
        case "history":
            if loading { loading = false }
            if history.isEmpty, let anyError, entries.isEmpty {
                let next = (anyError as? SourceError)?.message ?? "云端观看记录加载失败"
                if historyError != next { historyError = next }
            } else if !collected.isEmpty || !history.isEmpty, historyError != nil { historyError = nil }
        case "follows":
            if loading { loading = false }
            if follows.isEmpty, let anyError {
                let next = (anyError as? SourceError)?.message ?? "追更读取失败"
                if followsError != next { followsError = next }
            } else if !collected.isEmpty, followsError != nil { followsError = nil }
        case "reservations":
            if loading { loading = false }
            if reservations.isEmpty, let anyError {
                let next = (anyError as? SourceError)?.message ?? "预约读取失败"
                if reservationsError != next { reservationsError = next }
            } else if !collected.isEmpty, reservationsError != nil { reservationsError = nil }
        default:
            if loading { loading = false }
        }
    }

    private func loadCloudFavorites(reset: Bool) async {
        guard let source, source.supportsCloudCollections, registry.account.loggedIn,
              !removingFavorites else { return }
        let revision = UUID()
        let accountID = registry.account.userId
        cloudFavoritesLoadID = revision
        if cloudFavoritesAccount != accountID {
            favorites = []
            cloudFavoriteGroups = [:]
        }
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
            let groups = try await source.favoriteGroups()
            guard isCurrent() else { return }
            cloudFavoriteGroups = Dictionary(uniqueKeysWithValues: groups.map { ($0.item.id, $0) })
            favorites = groups.map { group in
                let item = group.item
                let explicit = item.extraString("episode_id")
                let episodeId = explicit.isEmpty ? item.extraString("vid") : explicit
                return LibraryEntry(sourceId: source.record.id, itemId: item.id,
                                    title: item.title, cover: item.cover,
                                    episodeId: episodeId, episodeIndex: item.extraInt("episode_index"),
                                    episodeCount: item.episodeCount)
            }
            cloudFavoritesCursor = ""
            cloudFavoritesCursors = []
            cloudFavoritesStalePages = 0
            cloudFavoritesResetFailed = false
        } catch {
            guard isCurrent() else { return }
            cloudFavoritesResetFailed = true
            cloudFavoritesError = (error as? SourceError)?.message ?? "云端收藏加载失败"
        }
    }

    private func openCloudFavorite(_ entry: LibraryEntry) {
        guard let source else { return }
        guard let group = cloudFavoriteGroups[entry.itemId] else {
            openEntry(entry)
            return
        }
        let episodes = group.episodes
        let canPlay = source.supports(Cap.play)
        let canDetail = source.supports(Cap.detail)
        if episodes.isEmpty || !canPlay {
            if canDetail { navigation.openDetail(group.item) }
            return
        }
        if episodes.count == 1 && !group.hasShowFavorite {
            Task { await playCloudFavorite(group.item, episode: episodes[0]) }
            return
        }
        favoriteChoice = FavoriteChoice(id: group.item.id, item: group.item, group: group)
    }

    private func cloudFavoriteSheet(_ choice: FavoriteChoice) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            FpSheetHeader(title: choice.item.title, subtitle: "选择要打开的内容",
                          onClose: { favoriteChoice = nil })
            ScrollView {
                VStack(alignment: .leading, spacing: FpSpacing.x2) {
                    if choice.group.hasShowFavorite, source?.supports(Cap.detail) == true {
                        Button {
                            favoriteChoice = nil
                            navigation.openDetail(choice.group.item)
                        } label: {
                            Text("查看作品详情").frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                        }
                        .buttonStyle(FpCardButtonStyle())
                        .padding(.horizontal, FpSpacing.x4)
                    }
                    ForEach(Array(choice.group.episodes.enumerated()), id: \.offset) { _, episode in
                        Button {
                            favoriteChoice = nil
                            Task { await playCloudFavorite(choice.group.item, episode: episode) }
                        } label: {
                            Text(episode.index > 0 ? "第 \(episode.index) 集" : (episode.vid.isEmpty ? "播放" : episode.vid))
                                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                        }
                        .buttonStyle(FpCardButtonStyle())
                        .padding(.horizontal, FpSpacing.x4)
                    }
                }
                .padding(.vertical, FpSpacing.x2)
            }
        }
        .background(FpCanvas())
        .presentationDetents([.medium])
    }

    private func shelfCaption(_ entry: LibraryEntry, cloudShelf: Bool) -> String? {
        if tab == .likes {
            let rows = cloudLikeGroups[entry.itemId] ?? []
            if rows.count > 1 { return "已赞 \(rows.count) 集" }
            if entry.episodeIndex > 0 { return "第 \(entry.episodeIndex) 集" }
            return rows.isEmpty && entry.episodeId.isEmpty ? nil : "播放该集"
        }
        if cloudShelf || tab == .favorites {
            guard !entry.episodeId.isEmpty else { return nil }
            return entry.episodeIndex > 0 ? "第 \(entry.episodeIndex) 集" : "播放该集"
        }
        return nil
    }

    private func cloudLikeSheet(_ choice: LikeChoice) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            FpSheetHeader(title: choice.title, subtitle: "选择要播放的点赞剧集",
                          onClose: { likeChoice = nil })
            ScrollView {
                VStack(alignment: .leading, spacing: FpSpacing.x2) {
                    ForEach(Array(choice.rows.enumerated()), id: \.offset) { _, row in
                        Button {
                            likeChoice = nil
                            playCloudLike(choice, row: row)
                        } label: {
                            Text(likeEpisodeLabel(row))
                                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                        }
                        .buttonStyle(FpCardButtonStyle())
                        .padding(.horizontal, FpSpacing.x4)
                    }
                }
                .padding(.vertical, FpSpacing.x2)
            }
        }
        .background(FpCanvas())
        .presentationDetents([.medium, .large])
    }

    private func likeEpisodeLabel(_ item: Item) -> String {
        let title = item.extraString("video_title")
        if !title.isEmpty { return title }
        let index = item.extraInt("vid_index") > 0 ? item.extraInt("vid_index") : item.extraInt("episode_index")
        if index > 0 { return "第 \(index) 集" }
        let vid = item.collectionVideoId
        return vid.isEmpty ? "播放该集" : "剧集 \(vid)"
    }

    private func playCloudLike(_ choice: LikeChoice, row: Item) {
        guard let source, source.record.id == sourceId, source.supports(Cap.play) else { return }
        let episodeId = row.collectionVideoId
        guard !episodeId.isEmpty else {
            toast.show("无法打开该点赞剧集")
            return
        }
        coordinator.open(PlaybackRequest(
            sourceId: source.record.id, itemId: choice.itemId, title: choice.title,
            cover: choice.cover, episodeId: episodeId, episodeCount: row.episodeCount,
            contentType: row.extraString("content_type")
        ))
    }

    private func playCloudFavorite(_ item: Item, episode: FavoriteEpisode) async {
        guard let source, source.record.id == sourceId, source.supports(Cap.play) else { return }
        let vid: String?
        do { vid = try await source.favoriteEpisodeVid(itemId: item.id, episode: episode) }
        catch is CancellationError { return }
        catch { vid = nil }
        guard source.record.id == sourceId else { return }
        guard let vid, !vid.isEmpty else {
            toast.show("无法打开该收藏剧集，请更新或切换内容源")
            return
        }
        coordinator.open(PlaybackRequest(
            sourceId: source.record.id, itemId: item.id, title: item.title, cover: item.cover,
            episodeId: vid, episodeCount: item.episodeCount,
            contentType: item.extraString("content_type")
        ))
    }

    private func loadRemoteLikes(_ source: any SourceAdapter, revision: UUID, accountId: String, loggedIn: Bool) async {
        guard !source.usesLocalVideoLikes else { return }
        if source.supports(Cap.likes) {
            do {
                let page = try await source.likes(cursor: "", limit: 50)
                guard !Task.isCancelled, registry.active === source, revision == loadToken.value,
                      registry.account.loggedIn == loggedIn, registry.account.userId == accountId else { return }
                var seen = Set<EpisodeReference>()
                let nextLikes: [LibraryEntry] = page.items.compactMap { item in
                    let episodeID = item.extraString("vid")
                    guard !item.id.isEmpty, seen.insert(EpisodeReference(itemId: item.id, episodeId: episodeID)).inserted else { return nil }
                    return LibraryEntry(sourceId: source.record.id, itemId: item.id, title: item.title, cover: item.cover,
                                        episodeId: episodeID, episodeIndex: item.extraInt("episode_index"), episodeCount: item.episodeCount)
                }
                if likes != nextLikes { likes = nextLikes }
                if likesError != nil { likesError = nil }
            } catch {
                guard !Task.isCancelled, registry.active === source, revision == loadToken.value,
                      registry.account.loggedIn == loggedIn, registry.account.userId == accountId else { return }
                if likes.isEmpty {
                    likesError = (error as? SourceError)?.message ?? "点赞记录加载失败"
                }
            }
            if loadingLikes { loadingLikes = false }
        }
    }

    private func mergeRemote(_ source: any SourceAdapter, revision: UUID, accountId: String) async {
        func current() -> Bool {
            !Task.isCancelled && sourceId == source.record.id && revision == loadToken.value
                && registry.account.loggedIn && registry.account.userId == accountId
        }
        await loadRemoteLikes(source, revision: revision, accountId: accountId, loggedIn: true)
        guard current() else { return }
        if source.supports(Cap.history) {
            var cursor = "", seen = Set<String>()
            for _ in 0..<4 {
                guard current(), seen.insert(cursor).inserted,
                      let page = try? await source.history(cursor: cursor, limit: 50), current() else { break }
                var list = entries
                let visible = page.items.filter { !hiddenCloudHistoryIds.contains($0.id) }
                HistoryMerge.merge(visible, into: &list, sourceId: source.record.id)
                if list != entries { entries = list }
                let next = page.next.trimmingCharacters(in: .whitespacesAndNewlines)
                if next.isEmpty || next == cursor { break }
                cursor = next
            }
        }
        if !source.usesCloudCollections, source.supports(Cap.favorite) {
            var cursor = "", seen = Set<String>()
            for _ in 0..<4 {
                guard current(), seen.insert(cursor).inserted,
                      let page = try? await source.favorites(cursor: cursor, limit: 50), current() else { break }
                var list = favorites
                Self.merge(page.items, into: &list, sourceId: source.record.id)
                if list != favorites { favorites = list }
                let next = page.next.trimmingCharacters(in: .whitespacesAndNewlines)
                if next.isEmpty || next == cursor { break }
                cursor = next
            }
        }
        if source.supports(Cap.follow) {
            var cursor = "", seen = Set<String>()
            for _ in 0..<4 {
                guard current(), seen.insert(cursor).inserted,
                      let page = try? await source.follows(cursor: cursor, limit: 50), current() else { break }
                var list = follows
                Self.merge(page.items, into: &list, sourceId: source.record.id)
                if list != follows { follows = list }
                let next = page.next.trimmingCharacters(in: .whitespacesAndNewlines)
                if next.isEmpty || next == cursor { break }
                cursor = next
            }
        }
        if source.supports(Cap.reservation) {
            var cursor = "", seen = Set<String>()
            for _ in 0..<4 {
                guard current(), seen.insert(cursor).inserted,
                      let page = try? await source.reservations(cursor: cursor, limit: 50), current() else { break }
                var list = reservations
                Self.merge(page.items, into: &list, sourceId: source.record.id)
                if list != reservations { reservations = list }
                let next = page.next.trimmingCharacters(in: .whitespacesAndNewlines)
                if next.isEmpty || next == cursor { break }
                cursor = next
            }
        }
    }

    private static func merge(_ items: [Item], into list: inout [LibraryEntry], sourceId: String) {
        var seen = Set(list.map(\.itemId))
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        for (offset, item) in items.enumerated() where !item.id.isEmpty && !seen.contains(item.id) {
            let info = item.extraString("sub_info")
            list.append(LibraryEntry(sourceId: sourceId, itemId: item.id,
                                     title: item.title, cover: item.cover,
                                     updatedAt: now - Int64(offset), episodeCount: item.episodeCount,
                                     reserveDate: info.isEmpty ? item.extraString("online_time") : info,
                                     online: item.extraBool("is_online")))
            seen.insert(item.id)
        }
        list.sort { $0.updatedAt > $1.updatedAt }
    }

    private func remove(_ entry: LibraryEntry, table: String) async {
        guard let source, source.record.id == entry.sourceId else { return }
        let loggedIn = registry.account.loggedIn
        do {
            if table == "likes", loggedIn, source.supports(Cap.like) {
                let rows = cloudLikeGroups[entry.itemId] ?? []
                var vids = Set<String>()
                for item in rows {
                    let vid = item.extraString("vid").isEmpty ? item.extraString("episode_id") : item.extraString("vid")
                    if !vid.isEmpty { vids.insert(vid) }
                }
                if vids.isEmpty {
                    try await source.setLike(itemId: entry.itemId, liked: false, episodeId: entry.episodeId)
                } else {
                    for vid in vids {
                        try await source.setLike(itemId: entry.itemId, liked: false, episodeId: vid)
                    }
                }
            }
            if table == "favorites", loggedIn, source.supports(Cap.favorite) {
                try await source.setFavorite(itemId: entry.itemId, favorite: false)
            }
            if table == "follows", loggedIn, source.supports(Cap.follow) {
                try await source.setFollow(itemId: entry.itemId, followed: false)
            }
            if table == "reservations", loggedIn,
               source.supports(Cap.reservation) || source.supports(Cap.reserve) {
                let reserveId = cloudReservationIds[entry.itemId] ?? entry.itemId
                try await source.deleteReservations(itemIds: [reserveId], online: entry.online)
            }
            if table == "history", cloudBackedHistory {
                hideCloudHistory([entry.itemId])
            }
            try await library.remove(sourceId: entry.sourceId, itemId: entry.itemId, table: table)
            guard sourceId == entry.sourceId else { return }
            switch table {
            case "history":
                entries.removeAll { $0.itemId == entry.itemId }
                progressByItem.removeValue(forKey: entry.itemId)
            case "favorites": favorites.removeAll { $0.itemId == entry.itemId }
            case "likes": likes.removeAll { $0.itemId == entry.itemId }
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
        if source.usesCloudCollections {
            guard source.supportsCloudCollections, registry.account.loggedIn else { return }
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
                    if source.usesCloudCollections {
                        if try await registry.setCloudFavorite(source: source, itemId: id, favorite: false) {
                            removed.insert(id)
                        } else if isCurrent() {
                            failed = true
                        }
                    } else {
                        do {
                            try await source.setFavorite(itemId: id, favorite: false)
                            try? await library.remove(sourceId: source.record.id, itemId: id, table: "favorites")
                            removed.insert(id)
                        } catch {
                            failed = true
                        }
                    }
                } catch { failed = true }
            }
            if sourceId == requestSourceId { removingFavorites = false }
            guard isCurrent() else { return }
            favorites.removeAll { removed.contains($0.itemId) }
            for id in removed { cloudFavoriteGroups.removeValue(forKey: id) }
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

    private var batchConfirmTitle: String {
        let verb = activeTab == .history ? "删除" : (activeTab == .downloads ? "删除" : "移除")
        return "\(verb)所选 \(selected.count) 项？"
    }

    private var batchConfirmAction: String {
        let verb = activeTab == .history ? "删除" : (activeTab == .downloads ? "删除" : "移除")
        return "\(verb)所选"
    }

    private var batchBar: some View {
        let ids = selectableIds
        let allSelected = !ids.isEmpty && ids.allSatisfy { selected.contains($0) }
        let verb = activeTab == .history ? "删除所选" : (activeTab == .downloads ? "删除所选" : "移除所选")
        return HStack(spacing: FpSpacing.x3) {
            Button(allSelected ? "取消全选" : "全选") { toggleSelectAll() }
                .buttonStyle(FpGhostButtonStyle())
                .disabled(ids.isEmpty || batchBusy)
            Text("已选 \(selected.count) 项")
                .fpFont(.micro).foregroundStyle(FpColor.text2)
            Spacer(minLength: 0)
            Button(role: .destructive) {
                showBatchDeleteConfirm = true
            } label: {
                if batchBusy || removingFavorites {
                    ProgressView().tint(FpColor.onAccent)
                } else {
                    Text("\(verb) \(selected.count)")
                }
            }
            .buttonStyle(FpPrimaryButtonStyle())
            .disabled(selected.isEmpty || batchBusy || removingFavorites)
        }
        .padding(.horizontal, FpSpacing.x4)
        .padding(.vertical, FpSpacing.x2)
        .background(FpColor.surfaceRaised)
        .overlay(alignment: .top) {
            Rectangle().fill(FpColor.divider).frame(height: 1).allowsHitTesting(false)
        }
    }

    private func performBatchDelete() async {
        guard let source, !selected.isEmpty, !batchBusy, !removingFavorites else { return }
        let ids = selected
        let current = activeTab
        let requestSourceId = source.record.id
        if current == .downloads {
            for id in ids { downloadStore.delete(id: id) }
            selected.removeAll()
            selecting = false
            return
        }
        if current == .favorites {
            await removeSelectedFavorites()
            return
        }
        batchBusy = true
        defer { batchBusy = false }
        let table: String
        let entriesForTab: [LibraryEntry]
        switch current {
        case .history:
            table = "history"
            entriesForTab = entries
            if cloudBackedHistory { hideCloudHistory(Array(ids)) }
        case .likes:
            table = "likes"
            entriesForTab = likes
        case .following:
            table = "follows"
            entriesForTab = follows
        case .reservations:
            table = "reservations"
            entriesForTab = reservations
        default:
            return
        }
        for entry in entriesForTab where ids.contains(entry.itemId) {
            guard sourceId == requestSourceId else { return }
            await remove(entry, table: table)
        }
        guard sourceId == requestSourceId else { return }
        selected.subtract(ids)
        if selected.isEmpty { selecting = false }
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
    @Environment(\.fpDisplay) private var display

    var body: some View {
        Button(action: action) {
            VStack(alignment: .leading, spacing: 4) {
                FpRemoteImage(url: entry.cover, ratio: display.coverAspectRatio,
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
        .accessibilityIdentifier("library-entry-\(entry.itemId)")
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

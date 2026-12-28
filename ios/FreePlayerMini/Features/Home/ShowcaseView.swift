import SwiftUI

private extension Item {
    /// Same fallback as Android's Item.bannerUrl(): prefer extra.backdrop and
    /// fall back to cover when a catalog hero omits a separate wide image.
    var bannerPath: String { backdrop.trimmingCharacters(in: .whitespacesAndNewlines) }
}

struct ShowcaseRow: Identifiable {
    let tab: HomeTab
    var items: [Item]
    var isNew = false
    var id: String { isNew ? "new" : tab.id }
}

private struct ShowcaseShelfResult {
    let index: Int
    let shelf: ShowcaseRow?
    let error: String?
}

@MainActor
final class ShowcaseViewModel: ObservableObject {
    @Published private(set) var rows: [ShowcaseRow] = []
    @Published private(set) var hero: [Item] = []
    @Published private(set) var loading = true
    @Published private(set) var error: String?

    private var generation = 0
    private var restoredSnapshot = false

    func load(source: any SourceAdapter) async {
        generation += 1
        let token = generation
        loading = rows.isEmpty && hero.isEmpty
        error = nil
        if !restoredSnapshot, rows.isEmpty, hero.isEmpty {
            restoredSnapshot = true
            if !source.skipsFeedSnapshot,
               let snapshot = await ShowcaseSnapshotStore.shared.load(sourceId: source.record.id),
               !Task.isCancelled, token == generation {
                hero = snapshot.hero
                let savedRows = snapshot.rows.map {
                    ShowcaseRow(tab: $0.tab, items: $0.items, isNew: $0.isNew)
                }
                if !savedRows.isEmpty { rows = savedRows }
                if !hero.isEmpty || !rows.isEmpty { loading = false }
            }
        }
        // Slow or missing banners must not hold the shelves hostage.
        async let bannerError = loadBanners(source: source, token: token)
        let shelfError = await loadShelves(source: source, token: token)
        let heroError = await bannerError
        guard !Task.isCancelled, token == generation else { return }
        if rows.isEmpty { error = shelfError ?? (hero.isEmpty ? heroError : nil) }
        loading = false
        if !hero.isEmpty || !rows.isEmpty, !source.skipsFeedSnapshot {
            ShowcaseSnapshotStore.shared.save(
                sourceId: source.record.id, hero: hero,
                rows: rows.map { ShowcaseRowSnapshot(tab: $0.tab, items: $0.items, isNew: $0.isNew) }
            )
        }
    }

    func removeUnavailableBanner(_ path: String) {
        hero.removeAll { $0.bannerPath == path }
    }

    private func loadBanners(source: any SourceAdapter, token: Int) async -> String? {
        guard token == generation, !Task.isCancelled, source.supports(Cap.hero) else { return nil }
        do {
            let banners = try await source.hero()
            guard !Task.isCancelled, token == generation else { return nil }
            var seen = Set<String>()
            // Sources that only expose landscape covers (or reuse the cover
            // as backdrop) still get a hero; portrait images are rejected after
            // decoding by the banner view, matching Android.
            hero = banners.filter { item in
                let path = item.bannerPath
                guard !item.id.isEmpty, !path.isEmpty, FpArtwork.validURL(path) != nil else { return false }
                return seen.insert(path).inserted
            }
            if !hero.isEmpty { loading = false }
            return nil
        } catch {
            guard !Task.isCancelled, token == generation else { return nil }
            // Keep a previously loaded/snapshot banner on refresh failure.
            return (error as? SourceError)?.message ?? "轮播加载失败"
        }
    }

    private nonisolated static func fetchShelf(
        source: any SourceAdapter, shelf: ShowcaseRow, index: Int,
        supportsFeed: Bool, supportsCategory: Bool
    ) async -> ShowcaseShelfResult {
        let tab = shelf.tab
        do {
            let page: ItemPage
            if shelf.isNew {
                page = try await source.newItems(gender: "2", cursor: "", limit: 12)
            } else if supportsFeed {
                page = try await source.feed(channel: tab.channel, cursor: "", limit: 12, refresh: false)
            } else if supportsCategory {
                let tag = tab.categoryTag.isEmpty ? tab.channel : tab.categoryTag
                page = try await source.category(params: tag.isEmpty ? [:] : ["tag": tag], cursor: "", limit: 12)
            } else {
                return ShowcaseShelfResult(index: index, shelf: nil, error: nil)
            }
            guard !Task.isCancelled else { return ShowcaseShelfResult(index: index, shelf: nil, error: nil) }
            guard !page.items.isEmpty else { return ShowcaseShelfResult(index: index, shelf: nil, error: nil) }
            var loaded = shelf
            loaded.items = page.items
            return ShowcaseShelfResult(index: index, shelf: loaded, error: nil)
        } catch {
            guard !Task.isCancelled else { return ShowcaseShelfResult(index: index, shelf: nil, error: nil) }
            return ShowcaseShelfResult(index: index, shelf: nil,
                                       error: (error as? SourceError)?.message ?? "列表加载失败")
        }
    }

    private func loadShelves(source: any SourceAdapter, token: Int) async -> String? {
        var tabs = source.uiManifest.homeTabs.filter { !$0.requiresAuth || source.supports(Cap.auth) }
        if tabs.isEmpty {
            tabs = [HomeTab(key: "all", title: "推荐", channel: "", requiresAuth: false, categoryTag: "")]
        }

        var shelves = tabs.map { ShowcaseRow(tab: $0, items: []) }
        if source.supports(Cap.new), !tabs.contains(where: { $0.title == "新上" }) {
            let tab = HomeTab(key: "new", title: "新上", channel: "", requiresAuth: false, categoryTag: "")
            shelves.insert(ShowcaseRow(tab: tab, items: [], isNew: true), at: 1)
        }
        let initial = rows.isEmpty
        let supportsFeed = source.supports(Cap.feed)
        let supportsCategory = source.supportsGenericCategoryBrowse
        var results = [ShowcaseShelfResult?](repeating: nil, count: shelves.count)
        var firstError: String?
        let maxConcurrent = 3
        await withTaskGroup(of: ShowcaseShelfResult.self) { group in
            var next = 0
            while next < min(maxConcurrent, shelves.count) {
                let index = next
                next += 1
                let shelf = shelves[index]
                group.addTask {
                    await Self.fetchShelf(source: source, shelf: shelf, index: index,
                                          supportsFeed: supportsFeed, supportsCategory: supportsCategory)
                }
            }
            while let result = await group.next() {
                results[result.index] = result
                if let message = result.error, firstError == nil { firstError = message }
                if initial, !Task.isCancelled, token == generation {
                    let loaded = results.compactMap { $0?.shelf }
                    if !loaded.isEmpty {
                        rows = loaded
                        loading = false
                    }
                }
                if next < shelves.count, !Task.isCancelled, token == generation {
                    let index = next
                    next += 1
                    let shelf = shelves[index]
                    group.addTask {
                        await Self.fetchShelf(source: source, shelf: shelf, index: index,
                                              supportsFeed: supportsFeed, supportsCategory: supportsCategory)
                    }
                }
            }
        }
        guard !Task.isCancelled, token == generation else { return nil }
        let newRows = results.compactMap { $0?.shelf }
        if !newRows.isEmpty || firstError == nil { rows = newRows }
        return firstError
    }
}

struct ShowcaseView: View {
    let source: any SourceAdapter

    @EnvironmentObject private var navigation: NavigationCoordinator
    @EnvironmentObject private var settings: SettingsStore
    @EnvironmentObject private var network: NetworkMonitor
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.colorScheme) private var scheme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.accessibilityVoiceOverEnabled) private var voiceOver
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.fpFontScale) private var fontScale
    @GestureState private var touchingBanner = false
    @EnvironmentObject private var player: PlayerCoordinator
    @EnvironmentObject private var library: LibraryStore
    @EnvironmentObject private var registry: SourceRegistry
    @EnvironmentObject private var auth: AuthGate
    @EnvironmentObject private var toast: ToastCenter
    @State private var continuing: [LibraryEntry] = []
    @State private var favoriteIDs: Set<String> = []
    @State private var savingFavorite = false
    @State private var playbackLookup: Task<Void, Never>?

    @StateObject private var vm = ShowcaseViewModel()
    @State private var selectedBanner = ""
    @ScaledMetric(relativeTo: .title) private var captionHeight: CGFloat = 142

    var body: some View {
        GeometryReader { geo in
            let width = geo.size.width
            let preferredHeight = width < 640 ? width * 15 / 16 : width * 0.55
            let height = min(preferredHeight, geo.size.height * 0.625, 520)
            let safeTop = geo.safeAreaInsets.top
            ScrollView {
                LazyVStack(alignment: .leading, spacing: FpSpacing.x6) {
                    if vm.hero.isEmpty { topBar(tint: FpColor.text).padding(.top, safeTop) }
                    if vm.loading && vm.rows.isEmpty && vm.hero.isEmpty {
                        skeleton(height: source.supports(Cap.hero) ? height : nil)
                    } else if vm.rows.isEmpty && vm.hero.isEmpty {
                        FpStateView(
                            icon: vm.error == nil ? FpIcons.empty : FpIcons.warning,
                            title: vm.error == nil ? "这里还没有内容" : "内容加载失败",
                            message: vm.error ?? "请稍后刷新试试。",
                            actionTitle: vm.error == nil ? "刷新" : "重试",
                            action: { navigation.homeReloadToken = UUID() }
                        )
                        .padding(.top, 130)
                    } else {
                        if !vm.hero.isEmpty {
                            stage(width: width, height: height, safeTop: safeTop)
                        }
                        channelStrip
                        if !continuing.isEmpty && source.supports(Cap.play) { continueShelf(width: width) }
                        if let error = vm.error {
                            FpInlineError(message: error) { navigation.homeReloadToken = UUID() }
                        }
                        ForEach(vm.rows) { row in
                            shelf(row, items: row.items, width: width)
                        }
                    }
                }
                .padding(.bottom, FpSpacing.x6)
            }
            .ignoresSafeArea(.container, edges: .top)
            .refreshable { await vm.load(source: source) }
        }
        .toolbar(.hidden, for: .navigationBar)
        .task(id: navigation.homeReloadToken) { await vm.load(source: source) }
        .onAppear { Task { await refreshProgress() } }
        .onDisappear { playbackLookup?.cancel() }
        .task(id: player.request?.id) {
            guard player.request == nil else { return }
            await refreshProgress()
        }
        .onChange(of: navigation.home.count) { count in
            if count == 0 { Task { await refreshProgress() } }
        }
        .onChange(of: registry.cloudFavoriteChanges) { _ in
            Task { await refreshProgress() }
        }
        .onChange(of: registry.account.userId) { _ in
            Task { await refreshProgress() }
        }
        .onChange(of: bannerPaths) { paths in
            if !paths.contains(selectedBanner) { selectedBanner = paths.first ?? "" }
        }
    }

    private func refreshProgress() async {
        let id = source.record.id
        if source.usesCloudCollections && registry.account.loggedIn {
            await registry.refreshCloudFavorites(source: source)
        }
        let entries = (try? await library.history(sourceId: id, limit: 24)) ?? []
        let favorites = source.usesCloudCollections ? [] : ((try? await library.favorites(sourceId: id)) ?? [])
        guard !Task.isCancelled, source.record.id == id else { return }
        continuing = entries.filter { $0.positionMs >= 5_000 && $0.progress < 0.98 }
        favoriteIDs = Set(favorites.map(\.itemId))
    }

    private var bannerPaths: [String] { vm.hero.map { $0.bannerPath } }

    private func topBar(tint: Color) -> some View {
        HStack(spacing: FpSpacing.x2) {
            Spacer(minLength: 0)
            HStack(spacing: 0) {
                V2NavButton(source: source, tint: tint)
                if source.supports(Cap.search) {
                    FpIconButton(icon: FpIcons.search, label: "搜索", tint: tint) {
                        navigation.open(.search)
                    }
                }
                FpIconButton(icon: FpIcons.settings, label: "设置", tint: tint) {
                    navigation.open(.settings)
                }
            }
        }
        .padding(.horizontal, FpSpacing.x4).padding(.vertical, FpSpacing.x1)
    }

    private var categoryShortcuts: [HomeTab] {
        var seen = Set<String>()
        return source.uiManifest.homeTabs.filter { tab in
            !tab.categoryTag.isEmpty && seen.insert(tab.categoryTag).inserted
        }
    }

    @ViewBuilder
    private var channelStrip: some View {
        if source.supportsGenericCategoryBrowse || source.supports(Cap.calendar) {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: FpSpacing.x4) {
                    if source.supportsGenericCategoryBrowse {
                        ForEach(categoryShortcuts) { tab in
                            channelButton(tab.title.isEmpty ? tab.categoryTag : tab.title) {
                                navigation.open(.category(tag: tab.categoryTag))
                            }
                        }
                        channelButton("分类") { navigation.open(.category(tag: "")) }
                    }
                    if source.supports(Cap.calendar) {
                        channelButton("日历") { navigation.open(.calendar) }
                    }
                }
                .padding(.horizontal, FpSpacing.x4)
            }
        }
    }

    private func channelButton(_ title: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title)
                .fpFont(.body).fontWeight(.semibold)
                .foregroundStyle(FpColor.text)
                .lineLimit(1)
                .padding(.horizontal, 4)
                .frame(minHeight: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(FpCardButtonStyle())
    }

    private var rotationKey: String? {
        guard vm.hero.count > 1, !touchingBanner, !reduceMotion, !voiceOver,
              scenePhase == .active, navigation.selectedTab == .home, player.request == nil,
              !settings.dataSaverActive(isWiFi: network.isWiFi) else { return nil }
        return selectedBanner
    }

    private func stage(width: CGFloat, height: CGFloat, safeTop: CGFloat) -> some View {
        let paths = bannerPaths
        let index = paths.firstIndex(of: selectedBanner) ?? 0
        return TabView(selection: Binding(
            get: { paths.contains(selectedBanner) ? selectedBanner : paths.first ?? "" },
            set: { selectedBanner = $0 }
        )) {
            ForEach(vm.hero, id: \.bannerPath) { item in
                stageItem(item, width: width, height: height).tag(item.bannerPath)
            }
        }
        .tabViewStyle(.page(indexDisplayMode: .never))
        .frame(width: width, height: height + captionHeight * CGFloat(fontScale) + (typeSize.isAccessibilitySize ? 60 : 0))
        .overlay(alignment: .top) {
            topBar(tint: FpColor.cinemaText)
                .fpMediaShadow()
                .padding(.top, safeTop)
        }
        .overlay(alignment: .topTrailing) {
            if paths.count > 1 {
                HStack(spacing: 4) {
                    ForEach(paths.indices, id: \.self) { page in
                        Capsule().fill(page == index ? FpColor.cinemaAccent : Color.white.opacity(0.52))
                            .frame(width: page == index ? 18 : 6, height: 3)
                    }
                }
                .animation(FpMotion.animation(FpMotion.quick, reduceMotion: reduceMotion), value: index)
                .padding(.trailing, FpSpacing.x4).padding(.top, max(0, height - 17))
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("第 \(index + 1) 张，共 \(paths.count) 张")
                .allowsHitTesting(false)
            }
        }
        .simultaneousGesture(DragGesture(minimumDistance: 0).updating($touchingBanner) { _, held, _ in held = true })
        .task(id: rotationKey) {
            guard let key = rotationKey else { return }
            do { try await Task.sleep(nanoseconds: 6_000_000_000) } catch { return }
            let paths = bannerPaths
            guard !Task.isCancelled, rotationKey == key, let index = paths.firstIndex(of: key) else { return }
            withAnimation(FpMotion.animation(FpMotion.page, reduceMotion: reduceMotion)) {
                selectedBanner = paths[(index + 1) % paths.count]
            }
        }
        .environment(\.colorScheme, .dark)
    }

    private func stageItem(_ item: Item, width: CGFloat, height: CGFloat) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            ZStack {
                let path = item.bannerPath
                // The artwork loader rejects non-landscape images before the fill is shown.
                FpFillImage(url: path, onInvalidBanner: { vm.removeUnavailableBanner(path) }, contentMode: .fill)
                VStack(spacing: 0) {
                    LinearGradient(colors: [.black.opacity(0.64), .clear], startPoint: .top, endPoint: .bottom)
                        .frame(height: min(104, height * 0.4))
                    Spacer(minLength: 0)
                    LinearGradient(colors: [.clear, FpColor.cinemaBg], startPoint: .top, endPoint: .bottom)
                        .frame(height: min(126, height * 0.45))
                }
                .allowsHitTesting(false)
                if source.supports(Cap.detail) {
                    Button { navigation.openDetail(item) } label: { Color.clear.contentShape(Rectangle()) }
                        .buttonStyle(.plain).accessibilityLabel("查看\(item.title)详情")
                }
            }
            .frame(width: width, height: height)
            .clipped()
            .background(alignment: .top) {
                if scheme == .dark { FpInkAtmosphere() }
            }
            stageCaption(item)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                .padding(.horizontal, width > 640 ? 36 : FpSpacing.x4)
                .padding(.top, FpSpacing.x1)
        }
        .background(FpColor.cinemaBg)
        .clipped()
    }

    private func stageCaption(_ item: Item) -> some View {
        VStack(alignment: .leading, spacing: FpSpacing.x2) {
            let title = Text(item.title).fpFont(.display).foregroundStyle(FpColor.cinemaText)
                .lineLimit(2).multilineTextAlignment(.leading).accessibilityAddTraits(.isHeader)
            if source.supports(Cap.detail) {
                Button { navigation.openDetail(item) } label: {
                    title.frame(minHeight: 44, alignment: .leading).contentShape(Rectangle())
                }.buttonStyle(FpCardButtonStyle()).accessibilityHint("查看作品详情")
            } else { title }
            HStack(spacing: FpSpacing.x2) {
                if source.supports(Cap.play) {
                    stagePrimary("播放", icon: FpIcons.playFill) { openPlayer(item) }
                } else if source.supports(Cap.detail) {
                    stagePrimary("查看详情", icon: FpIcons.info) { navigation.openDetail(item) }
                }
                Spacer(minLength: 0)
                if source.supports(Cap.play) && source.supports(Cap.detail) {
                    FpIconButton(icon: FpIcons.info, label: "详情", tint: FpColor.cinemaText) {
                        navigation.openDetail(item)
                    }
                }
                if source.supportsCloudCollections || !source.usesCloudCollections {
                    let saved = source.usesCloudCollections ? registry.isCloudFavorite(item) : favoriteIDs.contains(item.id)
                    FpIconButton(icon: saved ? FpIcons.bookmarkFill : FpIcons.bookmark,
                                 label: saved ? "取消收藏" : "收藏", tint: saved ? FpColor.cinemaAccent : FpColor.cinemaText) {
                        Task { await favorite(item) }
                    }
                    .accessibilityAddTraits(saved ? .isSelected : [])
                    .disabled(savingFavorite || (source.usesCloudCollections && registry.cloudFavoriteRequests[item.id] != nil))
                }
            }
        }
    }

    private func stagePrimary(_ title: String, icon: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Label(title, systemImage: icon).fontWeight(.bold).lineLimit(1).minimumScaleFactor(0.75)
                .foregroundStyle(FpColor.cinemaBg).padding(.horizontal, FpSpacing.x4)
                .frame(minWidth: 90, minHeight: 46)
                .background(FpColor.cinemaText, in: RoundedRectangle(cornerRadius: FpRadius.lg, style: .continuous))
        }.buttonStyle(FpCardButtonStyle())
    }

    private func shelf(_ row: ShowcaseRow, items: [Item], width: CGFloat) -> some View {
        let allAction: (() -> Void)? = row.isNew || source.supportsGenericCategoryBrowse ? {
            if row.isNew { navigation.open(.new) }
            else {
                let tag: String
                if !row.tab.categoryTag.isEmpty { tag = row.tab.categoryTag }
                else if row.tab.channel.lowercased() == "home" { tag = "" }
                else { tag = row.tab.channel }
                navigation.open(.category(tag: tag))
            }
        } : nil
        return VStack(alignment: .leading, spacing: 8) {
            FpSectionHeader(title: row.tab.title, actionTitle: "查看全部", action: allAction)
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 12) {
                    ForEach(items) { item in
                        FpPosterCard(item: item, width: max(108, min(168, width * 0.31)), showBadge: false) {
                            openItem(item)
                        }
                    }
                }
                .padding(.horizontal, 16)
                .disabled(!source.supportsAny([Cap.detail, Cap.play]))
            }
        }
    }

    private func continueShelf(width: CGFloat) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            FpSectionHeader(title: "继续观看")
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 14) {
                    ForEach(continuing) { entry in
                        VStack(alignment: .leading, spacing: 0) {
                            let resume = {
                                player.open(PlaybackRequest(sourceId: entry.sourceId, itemId: entry.itemId,
                                    title: entry.title, cover: entry.cover, episodeId: entry.episodeId,
                                    startPositionMs: entry.positionMs))
                            }
                            Button(action: resume) {
                                FpRemoteImage(url: entry.cover, ratio: 16 / 9, fallbackTitle: entry.title)
                                    .overlay(alignment: .bottom) { FpProgressLine(progress: entry.progress) }
                            }
                            .buttonStyle(FpCardButtonStyle())
                            .accessibilityLabel("继续播放，\(entry.title)")
                            Button {
                                if source.supports(Cap.detail) { navigation.openDetail(entry.toItem()) }
                                else { resume() }
                            } label: {
                                Text(entry.title).fpFont(.body).fontWeight(.semibold)
                                    .foregroundStyle(FpColor.text).lineLimit(1)
                                    .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading).contentShape(Rectangle())
                            }
                            .buttonStyle(FpCardButtonStyle())
                            .accessibilityHint(source.supports(Cap.detail) ? "查看作品详情" : "继续播放")
                            let time = fpDuration(entry.positionMs)
                            Text(entry.episodeIndex > 0 ? "第 \(entry.episodeIndex) 集   \(time)" : time)
                                .fpFont(.micro).foregroundStyle(FpColor.text3)
                        }
                        .frame(width: min(280, max(160, width * 0.5)), alignment: .leading)
                    }
                }
                .padding(.horizontal, FpSpacing.x4)
            }
        }
    }

    @MainActor
    private func favorite(_ item: Item) async {
        if source.usesCloudCollections {
            guard source.supportsCloudCollections else { return }
            if !registry.account.loggedIn {
                auth.require(source) {
                    Task { await registry.toggleCloudFavorite(source: source, item: item, toast: toast) }
                }
            } else {
                await registry.toggleCloudFavorite(source: source, item: item, toast: toast)
            }
            return
        }
        guard !savingFavorite else { return }
        savingFavorite = true
        defer { savingFavorite = false }
        let saved = !favoriteIDs.contains(item.id)
        do {
            try await library.setFavorite(sourceId: source.record.id, item: item, favorite: saved)
            if source.supports(Cap.favorite), registry.account.loggedIn {
                do { try await source.setFavorite(itemId: item.id, favorite: saved) }
                catch {
                    try? await library.setFavorite(sourceId: source.record.id, item: item, favorite: !saved)
                    throw error
                }
            }
            if saved { favoriteIDs.insert(item.id) } else { favoriteIDs.remove(item.id) }
            toast.show(saved ? "已收藏" : "已取消收藏")
        } catch { toast.show("收藏更新失败，请重试") }
    }

    private func skeleton(height: CGFloat?) -> some View {
        VStack(alignment: .leading, spacing: 16) {
            if let height { FpSkeleton(height: height) }
            FpSkeleton(height: 20).frame(width: 112).padding(.leading, 16)
            HStack(spacing: 12) {
                FpSkeleton(height: 148)
                FpSkeleton(height: 148).frame(width: 84)
            }
            .padding(.horizontal, 16)
        }
        .accessibilityElement().accessibilityLabel("正在加载片单")
    }

    private func openItem(_ item: Item) {
        if source.supports(Cap.detail) { navigation.openDetail(item) }
        else if source.supports(Cap.play) { openPlayer(item) }
    }

    private func openPlayer(_ item: Item) {
        playbackLookup?.cancel()
        playbackLookup = Task { @MainActor in
            let id = source.record.id
            let entry = try? await library.historyEntry(sourceId: id, itemId: item.id)
            guard !Task.isCancelled, player.request == nil, registry.active?.record.id == id,
                  navigation.selectedTab == .home else { return }
            var request = PlaybackRequest(sourceId: id, itemId: item.id, title: item.title,
                                          cover: item.cover, episodeId: item.extraString("vid"),
                                          contentType: item.extraString("content_type"))
            if let entry, !entry.episodeId.isEmpty, entry.positionMs > 0,
               entry.durationMs <= 0 || entry.positionMs < entry.durationMs {
                request.episodeId = entry.episodeId
                request.startPositionMs = entry.positionMs
            }
            player.open(request)
        }
    }
}

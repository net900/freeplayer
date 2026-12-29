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

    var body: some View {
        GeometryReader { geo in
            let width = geo.size.width
            let margin: CGFloat = width > 700 ? 24 : FpSpacing.x4
            VStack(spacing: 0) {
                topBar
                    .padding(.top, FpSpacing.x1)
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 0) {
                    if vm.loading && vm.rows.isEmpty && vm.hero.isEmpty {
                        skeleton(width: width, margin: margin)
                    } else if vm.rows.isEmpty && vm.hero.isEmpty {
                        FpStateView(
                            icon: vm.error == nil ? FpIcons.empty : FpIcons.warning,
                            title: vm.error == nil ? "这里还没有内容" : "内容加载失败",
                            message: vm.error ?? "请稍后刷新试试。",
                            actionTitle: vm.error == nil ? "刷新" : "重试",
                            action: { navigation.homeReloadToken = UUID() }
                        )
                        .padding(.top, 120)
                    } else {
                        if !vm.hero.isEmpty {
                            heroCarousel(width: width, margin: margin)
                                .padding(.top, FpSpacing.x3)
                        }
                        quickLinks(margin: margin)
                            .padding(.top, vm.hero.isEmpty ? FpSpacing.x3 : FpSpacing.x4)
                        if !continuing.isEmpty && source.supports(Cap.play) {
                            continueShelf(width: width, margin: margin)
                                .padding(.top, FpSpacing.x6)
                        }
                        if let error = vm.error {
                            FpInlineError(message: error) { navigation.homeReloadToken = UUID() }
                                .padding(.top, FpSpacing.x3)
                        }
                        ForEach(vm.rows) { row in
                            shelf(row, items: row.items, width: width, margin: margin)
                                .padding(.top, FpSpacing.x6)
                        }
                    }
                }
                    .padding(.bottom, FpSpacing.x12)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .scrollBounceBehavior(.basedOnSize)
                }
            }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(FpCanvas())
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

    private var topBar: some View {
        HStack(spacing: FpSpacing.x2) {
            V2NavButton(source: source, tint: FpColor.text)
            VStack(alignment: .leading, spacing: 3) {
                Text("精选片单")
                    .fpFont(.micro)
                    .fontWeight(.semibold)
                    .tracking(1.2)
                    .foregroundStyle(FpColor.accent)
                    .lineLimit(1)
                Text(source.record.name.isEmpty ? "首页" : source.record.name)
                    .fpFont(.display)
                    .foregroundStyle(FpColor.text)
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
                    .accessibilityAddTraits(.isHeader)
            }
            Spacer(minLength: FpSpacing.x2)
            FpIconButton(icon: FpIcons.retry, label: "刷新") {
                navigation.homeReloadToken = UUID()
            }
            if source.supports(Cap.search) {
                FpIconButton(icon: FpIcons.search, label: "搜索") {
                    navigation.open(.search)
                }
            }
            FpIconButton(icon: FpIcons.settings, label: "设置") {
                navigation.open(.settings)
            }
        }
        .padding(.horizontal, 18)
        .padding(.top, 6)
        .frame(minHeight: 66)
    }

    private var categoryShortcuts: [HomeTab] {
        var seen = Set<String>()
        return source.uiManifest.homeTabs.filter { tab in
            !tab.categoryTag.isEmpty && seen.insert(tab.categoryTag).inserted
        }
    }

    @ViewBuilder
    private func quickLinks(margin: CGFloat) -> some View {
        if source.supportsGenericCategoryBrowse || source.supports(Cap.calendar) {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: FpSpacing.x2) {
                    if source.supportsGenericCategoryBrowse {
                        ForEach(categoryShortcuts) { tab in
                            quickLink(tab.title.isEmpty ? tab.categoryTag : tab.title, icon: FpIcons.category) {
                                navigation.open(.category(tag: tab.categoryTag))
                            }
                        }
                        quickLink("全部片库", icon: FpIcons.category) {
                            navigation.open(.category(tag: ""))
                        }
                    }
                    if source.supports(Cap.calendar) {
                        quickLink("追剧日历", icon: FpIcons.calendar) {
                            navigation.open(.calendar)
                        }
                    }
                }
                .padding(.horizontal, margin)
            }
        }
    }

    private func quickLink(_ title: String, icon: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 7) {
                Image(systemName: icon).font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(FpColor.accent)
                Text(title).fpFont(.body).fontWeight(.medium).lineLimit(1)
                    .foregroundStyle(FpColor.text)
            }
            .padding(.horizontal, 14)
            .frame(minHeight: 40)
            .background(FpColor.surfaceRaised, in: Capsule())
            .overlay {
                Capsule().strokeBorder(FpColor.divider, lineWidth: 1).allowsHitTesting(false)
            }
            .contentShape(Capsule())
        }
        .buttonStyle(FpCardButtonStyle())
        .accessibilityLabel(title)
    }

    private var rotationKey: String? {
        guard vm.hero.count > 1, !touchingBanner, !reduceMotion, !voiceOver,
              scenePhase == .active, navigation.selectedTab == .home, player.request == nil,
              !settings.dataSaverActive(isWiFi: network.isWiFi) else { return nil }
        return selectedBanner
    }

    private func heroCarousel(width: CGFloat, margin: CGFloat) -> some View {
        let cardWidth = max(200, width - margin * 2)
        let cardHeight = max(196, min(330, cardWidth * 0.68))
        let paths = bannerPaths
        let index = paths.firstIndex(of: selectedBanner) ?? 0
        return VStack(spacing: FpSpacing.x2) {
            TabView(selection: Binding(
                get: { paths.contains(selectedBanner) ? selectedBanner : paths.first ?? "" },
                set: { selectedBanner = $0 }
            )) {
                ForEach(vm.hero, id: \.bannerPath) { item in
                    heroCard(item, width: cardWidth, height: cardHeight)
                        .padding(.horizontal, margin)
                        .tag(item.bannerPath)
                }
            }
            .tabViewStyle(.page(indexDisplayMode: .never))
            .frame(height: cardHeight)
            .simultaneousGesture(DragGesture(minimumDistance: 0).updating($touchingBanner) { _, held, _ in held = true })
            .task(id: rotationKey) {
                guard rotationKey != nil else { return }
                while !Task.isCancelled {
                    do { try await Task.sleep(nanoseconds: 6_000_000_000) } catch { return }
                    guard !Task.isCancelled else { return }
                    // Re-evaluate at runtime: tab switches do not invalidate
                    // this view, so keep the loop alive while hidden and resume
                    // rotation when returning instead of dying permanently.
                    guard let key = rotationKey else { continue }
                    let paths = bannerPaths
                    guard let index = paths.firstIndex(of: key) else { continue }
                    withAnimation(FpMotion.animation(FpMotion.page, reduceMotion: reduceMotion)) {
                        selectedBanner = paths[(index + 1) % paths.count]
                    }
                }
            }
            if paths.count > 1 {
                HStack(spacing: 5) {
                    ForEach(paths.indices, id: \.self) { page in
                        Capsule()
                            .fill(page == index ? FpColor.accent : FpColor.text3.opacity(0.45))
                            .frame(width: page == index ? 18 : 6, height: 4)
                    }
                }
                .animation(FpMotion.animation(FpMotion.quick, reduceMotion: reduceMotion), value: index)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("第 \(index + 1) 张，共 \(paths.count) 张")
                .accessibilityHidden(true)
            }
        }
        .environment(\.colorScheme, .dark)
    }

    private func heroCard(_ item: Item, width: CGFloat, height: CGFloat) -> some View {
        let path = item.bannerPath
        return ZStack(alignment: .bottomLeading) {
            Button {
                openItem(item)
            } label: {
                ZStack {
                    FpFillImage(url: path, onInvalidBanner: { vm.removeUnavailableBanner(path) },
                                contentMode: .fill)
                    LinearGradient(
                        stops: [
                            .init(color: .black.opacity(0.10), location: 0),
                            .init(color: .black.opacity(0.08), location: 0.42),
                            .init(color: .black.opacity(0.88), location: 1),
                        ],
                        startPoint: .top, endPoint: .bottom
                    )
                }
                .frame(width: width, height: height)
                .clipped()
            }
            .buttonStyle(FpCardButtonStyle())
            .accessibilityLabel("查看\(item.title)详情")

            VStack(alignment: .leading, spacing: FpSpacing.x2) {
                HStack(spacing: 6) {
                    let badge = item.badges.first ?? ""
                    if !badge.isEmpty {
                        Text(badge)
                            .fpFont(.micro).fontWeight(.semibold)
                            .foregroundStyle(.white)
                            .padding(.horizontal, 8)
                            .frame(minHeight: 24)
                            .background(Color.white.opacity(0.18), in: Capsule())
                    }
                    ForEach(item.tags.prefix(2), id: \.self) { tag in
                        Text(tag)
                            .fpFont(.micro)
                            .foregroundStyle(.white.opacity(0.85))
                            .lineLimit(1)
                    }
                }
                Text(item.title)
                    .fpFont(.display)
                    .foregroundStyle(.white)
                    .lineLimit(2)
                    .multilineTextAlignment(.leading)
                    .shadow(color: .black.opacity(0.42), radius: 8, y: 2)
                    .accessibilityAddTraits(.isHeader)
                let heroMeta = [item.scoreText, item.displaySubtitle]
                    .filter { !$0.isEmpty }.joined(separator: "  ·  ")
                if !heroMeta.isEmpty {
                    Text(heroMeta)
                        .fpFont(.micro)
                        .foregroundStyle(.white.opacity(0.78))
                        .lineLimit(1)
                }
                HStack(spacing: FpSpacing.x2) {
                    if source.supports(Cap.play) {
                        Button {
                            openPlayer(item)
                        } label: {
                            Label("播放", systemImage: FpIcons.playFill)
                                .fpFont(.body).fontWeight(.semibold)
                                .foregroundStyle(FpColor.onAccent)
                                .padding(.horizontal, FpSpacing.x4)
                                .frame(minHeight: 44)
                                .background {
                                    Capsule().fill(LinearGradient(colors: [FpColor.accent, FpColor.accent.opacity(0.84)],
                                                                  startPoint: .topLeading, endPoint: .bottomTrailing))
                                        .shadow(color: Color.black.opacity(0.28), radius: 10, y: 4)
                                }
                        }
                        .buttonStyle(FpCardButtonStyle())
                    } else if source.supports(Cap.detail) {
                        Button {
                            navigation.openDetail(item)
                        } label: {
                            Label("查看详情", systemImage: FpIcons.info)
                                .fpFont(.body).fontWeight(.semibold)
                                .foregroundStyle(FpColor.onAccent)
                                .padding(.horizontal, FpSpacing.x4)
                                .frame(minHeight: 44)
                                .background {
                                    Capsule().fill(LinearGradient(colors: [FpColor.accent, FpColor.accent.opacity(0.84)],
                                                                  startPoint: .topLeading, endPoint: .bottomTrailing))
                                        .shadow(color: Color.black.opacity(0.28), radius: 10, y: 4)
                                }
                        }
                        .buttonStyle(FpCardButtonStyle())
                    }
                    Spacer(minLength: 0)
                    if source.supports(Cap.play) && source.supports(Cap.detail) {
                        heroIconButton(icon: FpIcons.info, label: "详情", tint: .white) {
                            navigation.openDetail(item)
                        }
                    }
                    if source.supportsCloudCollections || !source.usesCloudCollections {
                        let saved = source.usesCloudCollections
                            ? registry.isCloudFavorite(item) : favoriteIDs.contains(item.id)
                        heroIconButton(icon: saved ? FpIcons.bookmarkFill : FpIcons.bookmark,
                                       label: saved ? "取消收藏" : "收藏",
                                       tint: saved ? FpColor.accent : .white) {
                            Task { await favorite(item) }
                        }
                        .accessibilityAddTraits(saved ? .isSelected : [])
                        .disabled(savingFavorite || (source.usesCloudCollections
                            && registry.cloudFavoriteRequests[item.id] != nil))
                    }
                }
                .padding(.top, 2)
            }
            .padding(FpSpacing.x4)
            .frame(width: width, alignment: .leading)
        }
        .frame(width: width, height: height)
        .clipShape(RoundedRectangle(cornerRadius: 24, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: 24, style: .continuous)
                .strokeBorder(Color.white.opacity(0.14), lineWidth: 1)
                .allowsHitTesting(false)
        }
        .shadow(color: Color.black.opacity(0.30), radius: 20, x: 0, y: 12)
        .accessibilityElement(children: .contain)
    }

    private func heroIconButton(icon: String, label: String, tint: Color,
                                action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon)
                .font(.system(size: 17, weight: .semibold))
                .foregroundStyle(tint)
                .frame(width: 42, height: 42)
                .background(Color.black.opacity(0.30), in: Circle())
                .overlay {
                    Circle().strokeBorder(Color.white.opacity(0.16), lineWidth: 0.8).allowsHitTesting(false)
                }
                .contentShape(Rectangle())
        }
        .buttonStyle(FpCardButtonStyle())
        .accessibilityLabel(label)
    }

    private func shelf(_ row: ShowcaseRow, items: [Item], width: CGFloat, margin: CGFloat) -> some View {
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
        let landscape = source.uiManifest.display.landscape()
        let cardWidth = landscape
            ? max(208, min(300, width * 0.62))
            : max(110, min(154, width * 0.29))
        return VStack(alignment: .leading, spacing: FpSpacing.x2) {
            HStack(alignment: .center, spacing: FpSpacing.x2) {
                RoundedRectangle(cornerRadius: 2, style: .continuous)
                    .fill(LinearGradient(colors: [FpColor.accent, FpColor.accent.opacity(0.35)],
                                         startPoint: .top, endPoint: .bottom))
                    .frame(width: 3.5, height: 18)
                    .accessibilityHidden(true)
                Text(row.tab.title)
                    .fpFont(.section)
                    .foregroundStyle(FpColor.text)
                    .accessibilityAddTraits(.isHeader)
                Spacer(minLength: FpSpacing.x2)
                if let allAction {
                    Button(action: allAction) {
                        HStack(spacing: 3) {
                            Text("查看全部").fpFont(.micro).fontWeight(.medium).foregroundStyle(FpColor.text2)
                            Image(systemName: FpIcons.chevronRight)
                                .font(.system(size: 10, weight: .semibold))
                                .foregroundStyle(FpColor.text2)
                                .accessibilityHidden(true)
                        }
                        .padding(.horizontal, 10)
                        .frame(minHeight: 32)
                        .background(FpColor.surfaceMuted.opacity(0.85), in: Capsule())
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(FpCardButtonStyle())
                    .accessibilityLabel("查看全部\(row.tab.title)")
                }
            }
            .padding(.horizontal, margin)
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: FpSpacing.x3) {
                    ForEach(items) { item in
                        FpPosterCard(item: item, width: cardWidth, showBadge: false,
                                     previewEnabled: source.uiManifest.display.hoverPreview,
                                     previewMuted: source.uiManifest.display.previewMuted) {
                            openItem(item)
                        }
                    }
                }
                .padding(.horizontal, margin)
                .padding(.vertical, 1)
                .disabled(!source.supportsAny([Cap.detail, Cap.play]))
            }
        }
    }

    private func continueShelf(width: CGFloat, margin: CGFloat) -> some View {
        let cardWidth = max(184, min(268, width * 0.52))
        return VStack(alignment: .leading, spacing: FpSpacing.x2) {
            HStack(spacing: FpSpacing.x2) {
                RoundedRectangle(cornerRadius: 2, style: .continuous)
                    .fill(LinearGradient(colors: [FpColor.accent, FpColor.accent.opacity(0.35)],
                                         startPoint: .top, endPoint: .bottom))
                    .frame(width: 3.5, height: 18)
                    .accessibilityHidden(true)
                Text("继续观看")
                    .fpFont(.section)
                    .foregroundStyle(FpColor.text)
                    .accessibilityAddTraits(.isHeader)
            }
            .padding(.horizontal, margin)
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: FpSpacing.x3) {
                    ForEach(continuing) { entry in
                        VStack(alignment: .leading, spacing: 6) {
                            let resume = {
                                player.open(PlaybackRequest(sourceId: entry.sourceId, itemId: entry.itemId,
                                    title: entry.title, cover: entry.cover, episodeId: entry.episodeId,
                                    startPositionMs: entry.positionMs))
                            }
                            Button(action: resume) {
                                FpRemoteImage(url: entry.cover, ratio: 16 / 9, fallbackTitle: entry.title)
                                    .overlay(alignment: .bottom) { FpProgressLine(progress: entry.progress) }
                                    .overlay(alignment: .center) {
                                        Image(systemName: FpIcons.playFill)
                                            .font(.system(size: 15, weight: .bold))
                                            .foregroundStyle(.white)
                                            .frame(width: 40, height: 40)
                                            .background(Color.black.opacity(0.36), in: Circle())
                                            .overlay(Circle().strokeBorder(Color.white.opacity(0.2), lineWidth: 0.8))
                                    }
                                    .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                                    .overlay {
                                        RoundedRectangle(cornerRadius: 14, style: .continuous)
                                            .strokeBorder(Color.white.opacity(0.10), lineWidth: 1)
                                            .allowsHitTesting(false)
                                    }
                            }
                            .buttonStyle(FpCardButtonStyle())
                            .accessibilityLabel("继续播放，\(entry.title)")
                            Text(entry.title).fpFont(.body).fontWeight(.semibold)
                                .foregroundStyle(FpColor.text).lineLimit(1)
                                .frame(maxWidth: .infinity, alignment: .leading)
                            let time = fpDuration(entry.positionMs)
                            Text(entry.episodeIndex > 0 ? "第 \(entry.episodeIndex) 集 · \(time)" : time)
                                .fpFont(.micro).foregroundStyle(FpColor.text3)
                        }
                        .frame(width: cardWidth, alignment: .leading)
                    }
                }
                .padding(.horizontal, margin)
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

    private func skeleton(width: CGFloat, margin: CGFloat) -> some View {
        let cardWidth = max(200, width - margin * 2)
        let heroHeight = max(196, min(330, cardWidth * 0.68))
        let shelfCardHeight: CGFloat = source.uiManifest.display.landscape() ? 96 : 154
        return VStack(alignment: .leading, spacing: FpSpacing.x5) {
            RoundedRectangle(cornerRadius: FpRadius.xl, style: .continuous)
                .fill(FpColor.surfaceStrong)
                .frame(height: heroHeight)
                .padding(.horizontal, margin)
            HStack(spacing: FpSpacing.x2) {
                FpSkeleton(height: 38).frame(width: 92)
                FpSkeleton(height: 38).frame(width: 92)
                FpSkeleton(height: 38).frame(width: 92)
            }
            .padding(.horizontal, margin)
            ForEach(0..<2, id: \.self) { _ in
                VStack(alignment: .leading, spacing: FpSpacing.x2) {
                    FpSkeleton(height: 20).frame(width: 116)
                    HStack(spacing: FpSpacing.x3) {
                        FpSkeleton(height: shelfCardHeight)
                        FpSkeleton(height: shelfCardHeight)
                        FpSkeleton(height: shelfCardHeight)
                    }
                }
                .padding(.horizontal, margin)
            }
        }
        .padding(.top, FpSpacing.x4)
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

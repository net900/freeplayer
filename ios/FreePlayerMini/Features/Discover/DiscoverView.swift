import SwiftUI

struct DiscoverView: View {
    var selectionRevision: UInt64 = 0
    @EnvironmentObject private var registry: SourceRegistry
    var body: some View {
        Group {
            if let source = registry.active, registry.status == .ready {
                DiscoverCatalog(source: source, selectionRevision: selectionRevision)
                    .id(source.record.id)
            } else {
                FpStateView(icon: FpIcons.empty, title: "内容源未就绪",
                            message: "请先选择内容源。",
                            actionTitle: "选择内容源",
                            action: { registry.presentOfficialPicker() })
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(FpCanvas())
        .toolbar(.hidden, for: .navigationBar)
    }
}

private struct CatalogTabRoute: Identifiable, Equatable {
    let id: String
    let title: String
    let kind: String
    let param: String
}

private struct DiscoverCatalog: View {
    let source: any SourceAdapter
    let selectionRevision: UInt64
    @EnvironmentObject private var registry: SourceRegistry
    @EnvironmentObject private var navigation: NavigationCoordinator
    @EnvironmentObject private var together: TogetherSession
    @EnvironmentObject private var coordinator: PlayerCoordinator
    @State private var showTogether = false
    @State private var items: [Item] = []
    @State private var next = ""
    @State private var visited = Set<String>()
    @State private var loading = false
    @State private var loaded = false
    @State private var loadRevision = 0
    @State private var error: String?
    @State private var section = 0
    @State private var sectionRevision: UInt64 = 0
    @StateObject private var rankModel: RankViewModel

    init(source: any SourceAdapter, selectionRevision: UInt64) {
        self.source = source
        self.selectionRevision = selectionRevision
        _rankModel = StateObject(wrappedValue: RankViewModel(source: source))
    }

    private var topRequest: DiscoverTopRequest {
        DiscoverTopRequest(tab: selectionRevision, section: sectionRevision)
    }

    private var caps: Set<String> { source.capabilities }
    private var rankFirst: Bool { source.supports(Cap.rankMeta) && caps.has(Cap.rank) }
    private var hasPosters: Bool {
        caps.hasAny([Cap.new, Cap.category, Cap.feed]) && (source.supportsGenericCategoryBrowse || caps.hasAny([Cap.new, Cap.feed]))
    }
    private var categoryFirst: Bool {
        source.supportsGenericCategoryBrowse && (source.presentsShortDramaFeed || !caps.has(Cap.new))
    }

    private var catalogTabs: [CatalogTabRoute] {
        var tabs: [CatalogTabRoute] = []
        var channels: [CatalogTabRoute] = []
        var seen = Set<String>()
        let loggedIn = registry.account.loggedIn
        for tab in source.uiManifest.homeTabs where !tab.title.isEmpty {
            if tab.requiresAuth && !loggedIn { continue }
            let route: CatalogTabRoute?
            if tab.channel.isEmpty && !tab.categoryTag.isEmpty {
                route = caps.has(Cap.category)
                    ? CatalogTabRoute(id: "category|" + tab.categoryTag, title: tab.title,
                                      kind: "category", param: tab.categoryTag)
                    : nil
            } else if caps.has(Cap.feed) {
                route = CatalogTabRoute(id: "feed|" + tab.channel, title: tab.title,
                                        kind: "feed", param: tab.channel)
            } else {
                route = nil
            }
            if let route, seen.insert(route.id).inserted { channels.append(route) }
        }
        if caps.has(Cap.rank) {
            tabs.append(CatalogTabRoute(id: "rank", title: "排行榜", kind: "rank", param: ""))
        }
        let browse: CatalogTabRoute?
        if source.supportsGenericCategoryBrowse {
            browse = CatalogTabRoute(id: "category|", title: "片库", kind: "category", param: "")
        } else if source.hasCustomCategoryOverviewPage {
            browse = nil
        } else if let first = channels.first {
            browse = CatalogTabRoute(id: first.id, title: "片库", kind: first.kind, param: first.param)
        } else if caps.has(Cap.feed) {
            browse = CatalogTabRoute(id: "feed|", title: "片库", kind: "feed", param: "")
        } else {
            browse = nil
        }
        if let browse { tabs.append(browse) }
        if caps.has(Cap.new) {
            tabs.append(CatalogTabRoute(id: "new", title: "新上", kind: "new", param: ""))
        }
        for route in channels where route.id != browse?.id {
            tabs.append(route)
        }
        if tabs.isEmpty {
            if caps.has(Cap.new) {
                tabs.append(CatalogTabRoute(id: "new", title: "最近上新", kind: "new", param: ""))
            } else if caps.has(Cap.feed) {
                tabs.append(CatalogTabRoute(id: "feed|", title: "推荐", kind: "feed", param: ""))
            } else if source.supportsGenericCategoryBrowse {
                tabs.append(CatalogTabRoute(id: "category|", title: "全部作品", kind: "category", param: ""))
            }
        }
        return tabs
    }

    private var currentTab: CatalogTabRoute? {
        let tabs = catalogTabs
        guard !tabs.isEmpty else { return nil }
        return tabs[min(max(section, 0), tabs.count - 1)]
    }

    var body: some View {
        VStack(spacing: 0) {
            titleBar
            let tabs = catalogTabs
            if tabs.count > 1 {
                FpTabRow(titles: tabs.map(\.title), selected: Binding(
                    get: { min(max(section, 0), tabs.count - 1) },
                    set: { value in
                        section = value
                        sectionRevision &+= 1
                    }
                ))
            } else if let only = tabs.first, only.kind == "rank" {
                FpSectionHeader(title: only.title)
            }
            if let tab = currentTab, tab.kind == "rank" {
                RankContent(source: source, embedded: true, model: rankModel, topRequest: topRequest)
            } else {
                catalog
            }
        }
        .frame(maxHeight: .infinity, alignment: .top)
        .sheet(isPresented: $showTogether) {
            TogetherJoinSheet(together: together) { state in
                await TogetherJoinRouter.open(state, fallbackSourceId: source.record.id,
                                              registry: registry, coordinator: coordinator)
            }
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
        }
    }

    private var catalog: some View {
        DiscoverScroll(topRequest: topRequest) {
            LazyVStack(alignment: .leading, spacing: FpSpacing.x4) {
                if hasPosters {
                    FpSectionHeader(title: currentTab?.title ?? (categoryFirst ? "全部作品" : caps.has(Cap.new) ? "最近上新" : "推荐"))
                        .padding(.top, FpSpacing.x2)
                    if items.isEmpty && (loading || (!loaded && error == nil)) {
                        DiscoverSkeleton()
                    } else if items.isEmpty && next.isEmpty && error == nil {
                        FpStateView(icon: FpIcons.empty, title: "暂时没有内容", actionTitle: "刷新",
                                    action: { Task { await load(reset: true) } })
                    } else if !items.isEmpty {
                        DiscoverGrid(items: items) {
                            guard error == nil, !next.isEmpty, !loading else { return }
                            Task { await load(reset: false) }
                        }
                    }
                    footer
                } else if !caps.hasAny([Cap.search, Cap.rank, Cap.calendar]) {
                    FpStateView(icon: FpIcons.empty, title: "当前源没有发现内容")
                }
            }
            .padding(.bottom, FpSpacing.x8)
        }
        .task(id: "\(selectionRevision)|\(section)") {
            loaded = false
            items = []
            next = ""
            visited = []
            error = nil
            await load(reset: true)
        }
    }

    private var titleBar: some View {
        FpTopBar(title: source.presentsShortDramaFeed ? "短剧库" : "发现") {
            HStack(spacing: 4) {
                V2NavButton(source: source)
                if source.supportsGenericCategoryBrowse { tool("分类", FpIcons.category, .category(tag: "")) }
                if caps.has(Cap.calendar) { tool("日历", FpIcons.calendar, .calendar) }
                FpIconButton(icon: "person.2", label: "一起看") { showTogether = true }
                    .accessibilityIdentifier("together-entry")
                if caps.has(Cap.search) {
                    FpIconButton(icon: FpIcons.search, label: "搜索") { navigation.open(.search) }
                }
            }.fixedSize(horizontal: true, vertical: false)
        }
    }

    private func tool(_ title: String, _ symbol: String, _ route: AppRoute) -> some View {
        Button { navigation.open(route) } label: {
            HStack(spacing: 5) {
                Image(systemName: symbol).font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(FpColor.accent)
                Text(title).fpFont(.micro).fontWeight(.medium)
            }
            .foregroundStyle(FpColor.text)
            .padding(.horizontal, 10)
            .frame(minHeight: 36)
            .background(FpColor.surfaceRaised, in: Capsule())
            .overlay {
                Capsule().strokeBorder(FpColor.divider, lineWidth: 1).allowsHitTesting(false)
            }
            .contentShape(Capsule())
        }.buttonStyle(FpCardButtonStyle()).accessibilityLabel(title)
    }

    @ViewBuilder private func shortcuts(includeRank: Bool) -> some View {
        if (includeRank && caps.has(Cap.rank)) || caps.has(Cap.new) {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: FpSpacing.x2) {
                    if includeRank && caps.has(Cap.rank) { link("排行榜", FpIcons.rankFill, .rank) }
                    if caps.has(Cap.new) { link("新上", FpIcons.new, .new) }
                }
                .padding(.horizontal, FpSpacing.x4)
            }
            Divider().overlay(FpColor.divider).padding(.horizontal, FpSpacing.x4)
        }
    }

    @ViewBuilder private var footer: some View {
        if let error {
            FpInlineError(message: error) { Task { await load(reset: items.isEmpty && next.isEmpty) } }
        } else if loading && !items.isEmpty {
            FpLoadingView(text: "正在加载更多…")
        } else if !next.isEmpty {
            Button("加载更多") { Task { await load(reset: false) } }
                .buttonStyle(FpSecondaryButtonStyle())
                .frame(maxWidth: .infinity).padding(.horizontal, FpSpacing.x4)
        } else if !items.isEmpty {
            Text("已浏览全部作品").fpFont(.micro).foregroundStyle(FpColor.text3)
                .frame(maxWidth: .infinity).padding(.vertical, FpSpacing.x3)
        }
    }

    private func link(_ title: String, _ icon: String, _ route: AppRoute) -> some View {
        Button { navigation.open(route) } label: {
            HStack(spacing: 8) {
                Image(systemName: icon).font(.system(size: 15, weight: .semibold))
                    .foregroundStyle(FpColor.text).accessibilityHidden(true)
                Text(title).fpFont(.body).fontWeight(.medium).foregroundStyle(FpColor.text)
                Image(systemName: FpIcons.chevronRight).font(.system(size: 10, weight: .semibold))
                    .foregroundStyle(FpColor.text3).accessibilityHidden(true)
            }
            .padding(.horizontal, 14)
            .frame(minHeight: 44)
            .background(FpColor.surfaceRaised, in: RoundedRectangle(cornerRadius: FpRadius.md, style: .continuous))
            .overlay {
                RoundedRectangle(cornerRadius: FpRadius.md, style: .continuous)
                    .strokeBorder(FpColor.divider, lineWidth: 1).allowsHitTesting(false)
            }
            .contentShape(Rectangle())
        }.buttonStyle(FpCardButtonStyle())
    }

    @MainActor private func load(reset: Bool) async {
        guard hasPosters, reset || (!loading && !next.isEmpty) else { return }
        if reset { loadRevision &+= 1 }
        let revision = loadRevision
        loading = true
        error = nil
        defer { if revision == loadRevision { loading = false } }
        let cursor = reset ? "" : next
        do {
            let page: ItemPage
            let tab = currentTab
            switch tab?.kind ?? "" {
            case "category":
                let tag = tab?.param ?? ""
                page = try await source.category(params: tag.isEmpty ? [:] : ["tag": tag],
                                                 cursor: cursor, limit: 24)
            case "feed":
                page = try await source.feed(channel: tab?.param ?? "", cursor: cursor, limit: 24,
                                             refresh: reset && loaded)
            case "new":
                page = try await source.newItems(gender: "2", cursor: cursor, limit: 24)
            default:
                if categoryFirst {
                    page = try await source.category(params: [:], cursor: cursor, limit: 24)
                } else if caps.has(Cap.new) {
                    page = try await source.newItems(gender: "2", cursor: cursor, limit: 24)
                } else {
                    page = try await source.feed(channel: "", cursor: cursor, limit: 24, refresh: reset && loaded)
                }
            }
            try Task.checkCancellation()
            guard revision == loadRevision else { return }
            if reset { visited.removeAll() }
            visited.insert(cursor)
            var ids = Set(reset ? [] : items.map(\.id))
            let incoming = page.items.filter { !$0.id.isEmpty && ids.insert($0.id).inserted }
            next = visited.contains(page.next) ? "" : page.next
            if reset { items = incoming }
            else if !incoming.isEmpty { items.append(contentsOf: incoming) }
            loaded = true
        } catch {
            guard !Task.isCancelled, revision == loadRevision else { return }
            self.error = (error as? SourceError)?.message ?? "片单加载失败"
        }
    }
}

struct DiscoverTopRequest: Equatable {
    var tab: UInt64 = 0
    var section: UInt64 = 0
    var board: UInt64 = 0
}

struct DiscoverScroll<Content: View>: View {
    let topRequest: DiscoverTopRequest
    @ViewBuilder let content: () -> Content
    @State private var appliedRequest: DiscoverTopRequest?

    private enum Anchor { case top }

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView {
                VStack(spacing: 0) {
                    Color.clear.frame(height: 0).id(Anchor.top).accessibilityHidden(true)
                    content()
                }
                .frame(maxWidth: .infinity)
            }
            // A new list already starts at the top; do not issue a
            // programmatic scroll-to-top on first appearance. On iOS 18/26
            // that snap can trigger the refreshable indicator on a pull-to-
            // refresh ScrollView before the user ever drags it.
            .onAppear { appliedRequest = topRequest }
            .onChange(of: topRequest) { _ in scrollIfRequested(proxy) }
        }
    }

    private func scrollIfRequested(_ proxy: ScrollViewProxy) {
        guard appliedRequest != topRequest else { return }
        appliedRequest = topRequest
        proxy.scrollTo(Anchor.top, anchor: .top)
    }
}

struct DiscoverSkeleton: View {
    var ratio: CGFloat? = nil
    var count: Int = 8
    var minWidth: CGFloat? = nil
    var maxWidth: CGFloat? = nil
    @Environment(\.fpDisplay) private var display

    private var resolvedRatio: CGFloat {
        ratio ?? display.coverAspectRatio
    }

    private var columns: [GridItem] {
        if let minWidth, let maxWidth {
            return [GridItem(.adaptive(minimum: minWidth, maximum: maxWidth),
                             spacing: FpSpacing.x3, alignment: .top)]
        }
        return fpPosterGridColumns(landscape: display.landscape())
    }

    var body: some View {
        LazyVGrid(columns: columns, alignment: .leading, spacing: FpSpacing.x4) {
            ForEach(0..<count, id: \.self) { _ in
                FpPosterSkeleton(ratio: resolvedRatio)
            }
        }
        .padding(.horizontal, FpSpacing.x4)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("正在加载")
    }
}

struct DiscoverGrid: View {
    let items: [Item]
    var numbered = false
    var reservedIds: Set<String> = []
    var onReserve: ((Item) -> Void)? = nil
    var onLast: (() -> Void)? = nil
    @EnvironmentObject private var registry: SourceRegistry
    @EnvironmentObject private var navigation: NavigationCoordinator
    @EnvironmentObject private var player: PlayerCoordinator
    @Environment(\.fpDisplay) private var display

    var body: some View {
        LazyVGrid(columns: fpPosterGridColumns(landscape: display.landscape()),
                  spacing: FpSpacing.x4) {
            ForEach(Array(items.enumerated()), id: \.element.id) { index, item in
                Group {
                    let source = registry.active
                    let canOpen = source?.supportsAny([Cap.detail, Cap.play]) == true
                    if numbered {
                        RankPoster(item: item, rank: index + 1, action: canOpen ? { open(item) } : nil)
                    } else if canOpen {
                        FpPosterCard(item: item, subtitle: item.displaySubtitle, width: nil,
                                     previewEnabled: source?.uiManifest.display.hoverPreview == true,
                                     previewMuted: source?.uiManifest.display.previewMuted == true) { open(item) }
                    } else {
                        VStack(alignment: .leading) {
                            FpRemoteImage(url: item.cover, ratio: display.coverAspectRatio,
                                          fallbackTitle: item.title)
                            Text(item.title).fpFont(.body).foregroundStyle(FpColor.text).lineLimit(2)
                        }
                    }
                }
                .overlay(alignment: .topTrailing) {
                    if reservedIds.contains(item.id) {
                        Text("已预约")
                            .fpFont(.micro).foregroundStyle(FpColor.onAccent)
                            .padding(.horizontal, 6).padding(.vertical, 2)
                            .background(FpColor.accent, in: Capsule())
                            .padding(6)
                            .allowsHitTesting(false)
                    }
                }
                .contextMenu {
                    if let onReserve {
                        Button(reservedIds.contains(item.id) ? "取消预约" : "预约") { onReserve(item) }
                    }
                }
                .onAppear { if index == items.count - 1 { onLast?() } }
            }
        }
        .padding(.horizontal, FpSpacing.x4)
    }

    private func open(_ item: Item) {
        guard let source = registry.active else { return }
        if source.supports(Cap.detail) {
            navigation.openDetail(item)
        } else if source.supports(Cap.play) {
            player.open(PlaybackRequest(sourceId: source.record.id, itemId: item.id,
                                         title: item.title, cover: item.cover, episodeId: item.extraString("vid"),
                                         contentType: item.extraString("content_type")))
        }
    }
}

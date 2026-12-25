import SwiftUI

struct RootView: View {
    @EnvironmentObject private var registry: SourceRegistry
    @EnvironmentObject private var settings: SettingsStore
    @EnvironmentObject private var library: LibraryStore
    @EnvironmentObject private var toast: ToastCenter
    @EnvironmentObject private var network: NetworkMonitor
    @EnvironmentObject private var player: PlayerCoordinator
    @EnvironmentObject private var auth: AuthGate
    @EnvironmentObject private var switcher: SourceSwitcher
    @EnvironmentObject private var navigation: NavigationCoordinator
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var discoverSelectionRevision: UInt64 = 0
    // Keep visited tabs alive so switching back does not recreate the feed,
    // players, or refetch every list. Tabs are mounted lazily on first use.
    @State private var mountedTabs: Set<AppTab> = [.home]

    var body: some View {
        ZStack {
            // Own the status-bar area even while a stack destination is in transition.
            FpCanvas()
            tabContent
                .id(navigation.sourceNavigationEpoch)
                .padding(.bottom, immersiveFeed ? 0 : FpTouch.bottomNav)
                .overlay(alignment: .bottom) {
                    if !immersiveFeed {
                        bottomBar
                    } else if !navigation.feedChromeHidden {
                        bottomBar.fpMediaShadow().transition(.opacity)
                    }
                }
                .statusBar(hidden: immersiveFeed)
                .persistentSystemOverlays(immersiveFeed && navigation.feedChromeHidden ? .hidden : .automatic)
        }
        .overlay {
            FpToastOverlay(center: toast)
                .transformEnvironment(\.colorScheme) { if immersiveFeed { $0 = .dark } }
        }
        // Keep the offline strip above page chrome instead of covering top bars.
        .safeAreaInset(edge: .top, spacing: 0) {
            if !network.isConnected && !(immersiveFeed && navigation.feedChromeHidden) {
                FpOfflineBar()
                    .transformEnvironment(\.colorScheme) { if immersiveFeed { $0 = .dark } }
                    .transition(.opacity)
            }
        }
        .animation(FpMotion.animation(FpMotion.quick, reduceMotion: reduceMotion), value: network.isConnected)
        .onChange(of: navigation.sourceNavigationEpoch) { _ in
            mountedTabs = [navigation.selectedTab]
        }
        .sheet(isPresented: $switcher.isPresented) {
            SourceSwitcherSheet()
                .environmentObject(registry)
                .environmentObject(settings)
                .environmentObject(navigation)
                .environmentObject(switcher)
                .presentationDetents([.medium, .large])
                .presentationDragIndicator(.visible)
        }
        .sheet(isPresented: $auth.isPresented) {
            if let source = auth.source {
                LoginSheet(
                    source: source,
                    onSuccess: { auth.succeed() },
                    onCancel: { auth.cancel() }
                )
                .environmentObject(registry)
                .presentationDetents([.large])
                .interactiveDismissDisabled(false)
            }
        }
        .fullScreenCover(item: $player.request) { request in
            if let source = registry.active {
                PlayerScreen(source: source, library: library, settings: settings, request: request)
                    .environmentObject(registry)
                    .environmentObject(settings)
                    .environmentObject(library)
                    .environmentObject(toast)
                    .environmentObject(player)
                    .environmentObject(auth)
                    .environmentObject(navigation)
                    .environmentObject(switcher)
                    .environmentObject(network)
            } else {
                VStack(spacing: FpSpacing.x4) {
                    FpStateView(
                        icon: FpIcons.warning,
                        title: "内容源未就绪",
                        message: "请关闭播放器并重新选择内容源。",
                        actionTitle: "关闭",
                        action: { player.request = nil }
                    )
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(FpColor.cinemaBg)
                .environment(\.colorScheme, .dark)
            }
        }
    }

    @ViewBuilder
    private var tabContent: some View {
        ZStack {
            if mountedTabs.contains(.home) { tabStack(.home) }
            if mountedTabs.contains(.discover) { tabStack(.discover) }
            if mountedTabs.contains(.library) { tabStack(.library) }
        }
        .onAppear { mountedTabs.insert(navigation.selectedTab) }
        .onChange(of: navigation.selectedTab) { tab in mountedTabs.insert(tab) }
        .animation(FpMotion.animation(FpMotion.quick, reduceMotion: reduceMotion), value: navigation.selectedTab)
    }

    private func tabStack(_ tab: AppTab) -> some View {
        let selected = navigation.selectedTab == tab
        return Group {
            switch tab {
            case .home:
                NavigationStack(path: $navigation.home) {
                    HomeRootView()
                        .navigationDestination(for: AppRoute.self) { RouteDestination(route: $0) }
                }
            case .discover:
                NavigationStack(path: $navigation.discover) {
                    DiscoverView(selectionRevision: discoverSelectionRevision)
                        .navigationDestination(for: AppRoute.self) { RouteDestination(route: $0) }
                }
            case .library:
                NavigationStack(path: $navigation.library) {
                    LibraryView()
                        .navigationDestination(for: AppRoute.self) { RouteDestination(route: $0) }
                }
            }
        }
        .opacity(selected ? 1 : 0)
        .allowsHitTesting(selected)
        .accessibilityHidden(!selected)
        .zIndex(selected ? 1 : 0)
    }

    private var immersiveFeed: Bool {
        guard navigation.selectedTab == .home, navigation.home.isEmpty,
              registry.status == .ready, let source = registry.active else { return false }
        return source.presentsShortDramaFeed
    }

    private var bottomBar: some View {
        HStack(spacing: 2) {
            ForEach(AppTab.allCases) { tab in
                Button {
                    mountedTabs.insert(tab)
                    if tab == .discover {
                        // Explicit tab selection returns to the list top; popping a detail never does.
                        discoverSelectionRevision &+= 1
                        navigation.discover = NavigationPath()
                        navigation.selectedTab = .discover
                    } else if navigation.selectedTab != tab {
                        navigation.selectedTab = tab
                    } else if tab == .home {
                        navigation.home = NavigationPath()
                        navigation.homeReloadToken = UUID()
                    } else {
                        navigation.library = NavigationPath()
                    }
                } label: {
                    let selected = navigation.selectedTab == tab
                    VStack(spacing: 3) {
                        if !immersiveFeed {
                            let name = tab == .home ? FpIcons.home : tab == .discover ? FpIcons.discover : FpIcons.library
                            Image(systemName: selected ? name + ".fill" : name)
                                .font(.system(size: 20, weight: .medium))
                                .scaleEffect(selected && !reduceMotion ? 1.08 : 1)
                                .accessibilityHidden(true)
                        }
                        Text(tab.title).fpFont(immersiveFeed ? .body : .micro)
                            .fontWeight(selected ? .bold : .regular)
                    }
                    .animation(FpMotion.animation(FpMotion.quick, reduceMotion: reduceMotion), value: selected)
                    .foregroundStyle(selected ? FpColor.accent : immersiveFeed ? FpColor.cinemaText2 : FpColor.text3)
                    .frame(maxWidth: .infinity, minHeight: FpTouch.bottomNav)
                    .contentShape(Rectangle())
                }
                .buttonStyle(FpCardButtonStyle())
                .accessibilityLabel(tab.title)
                .accessibilityAddTraits(navigation.selectedTab == tab ? [.isSelected] : [])
            }
        }
        .frame(maxWidth: 520)
        .padding(.horizontal, FpSpacing.x4)
        .transformEnvironment(\.colorScheme) { if immersiveFeed { $0 = .dark } }
    }
}

struct RouteDestination: View {
    let route: AppRoute
    @EnvironmentObject private var registry: SourceRegistry
    @EnvironmentObject private var library: LibraryStore
    @EnvironmentObject private var toast: ToastCenter
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        switch route {
        case let .detail(id, title, cover, type):
            if let source = registry.active {
                DetailView(source: source, library: library, itemId: id,
                           initialTitle: title, initialCover: cover, itemType: type)
            } else {
                FpStateView(
                    icon: FpIcons.warning,
                    title: "内容源未就绪",
                    message: "请返回并重新选择内容源。",
                    actionTitle: "返回",
                    action: { dismiss() }
                )
            }
        case .search:
            if let source = registry.active, source.supports(Cap.search) {
                SearchView(source: source, library: library, toast: toast)
            } else {
                FpStateView(
                    icon: FpIcons.warning,
                    title: "内容源未就绪",
                    message: "请返回并重新选择内容源。",
                    actionTitle: "返回",
                    action: { dismiss() }
                )
            }
        case .rank:
            RankView()
        case .new:
            NewView()
        case .category(let tag):
            CategoryView(tag: tag)
        case .calendar:
            CalendarView()
        case .settings:
            SettingsView()
        case .sources:
            SourcesView()
        case .about:
            AboutView()
        }
    }
}

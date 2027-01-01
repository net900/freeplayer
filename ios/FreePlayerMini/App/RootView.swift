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
    @EnvironmentObject private var tabSelection: TabSelection
    @EnvironmentObject private var together: TogetherSession
    @EnvironmentObject private var sleepTimer: SleepTimerCenter
    @ObservedObject private var echChallenge = EchChallengeCenter.shared
    @ObservedObject private var appUpdates = AppUpdateCenter.shared
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var discoverSelectionRevision: UInt64 = 0
    @State private var showStartupChooser = false
    // Keep visited tabs alive so switching back does not recreate the feed,
    // players, or refetch every list. Tabs are mounted lazily on first use.
    @State private var mountedTabs: Set<AppTab> = [.home]

    var body: some View {
        // Anchor tab content to the top. With a bottom-aligned ZStack, a
        // shorter tab frame (reserved bottom navigation clearance) was pushed
        // down by that clearance, leaving a blank ~96pt strip above the top
        // bar and animating the page height/bounce whenever layout changed.
        ZStack(alignment: .top) {
            // Own the status-bar area even while a stack destination is in transition.
            FpCanvas()
            // Each tab reserves the navigation height inside its own stack,
            // while the capsule stays overlaid at the root. Switching tabs
            // therefore never resizes the whole tab container or the feed's
            // player layer; the immersive feed keeps its full-screen height.
            tabContent
                .id(navigation.sourceNavigationEpoch)
                // Keep the status bar visible while feed chrome is visible so
                // switching between feed and ScrollView tabs does not change
                // the window safe area (which makes mounted ScrollViews bounce).
                // Only enter true immersive mode once the chrome auto-hides.
                .statusBar(hidden: immersiveFeed && navigation.feedChromeHidden)
                .persistentSystemOverlays(immersiveFeed && navigation.feedChromeHidden ? .hidden : .automatic)
                .background(BounceLayoutProbe())
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
            bottomBar
                .padding(.top, 8)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottom)
            .opacity(immersiveFeed && navigation.feedChromeHidden ? 0 : 1)
            .allowsHitTesting(!(immersiveFeed && navigation.feedChromeHidden))
            .accessibilityHidden(immersiveFeed && navigation.feedChromeHidden)
            .animation(FpMotion.animation(FpMotion.quick, reduceMotion: reduceMotion),
                       value: navigation.feedChromeHidden)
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
                    .onAppear { BounceDiagnostics.shared.log("offlineBar appear") }
                    .onDisappear { BounceDiagnostics.shared.log("offlineBar disappear") }
            }
        }
        .animation(FpMotion.animation(FpMotion.quick, reduceMotion: reduceMotion), value: network.isConnected)
        .onChange(of: network.isConnected) { connected in
            BounceDiagnostics.shared.log("RootView isConnected=\(connected) wifi=\(network.isWiFi) tab=\(tabSelection.selected.rawValue) immersive=\(immersiveFeed) chromeHidden=\(navigation.feedChromeHidden)")
        }
        .onChange(of: navigation.feedChromeHidden) { hidden in
            BounceDiagnostics.shared.log("RootView feedChromeHidden=\(hidden) tab=\(tabSelection.selected.rawValue) immersive=\(immersiveFeed)")
        }
        .onAppear {
            BounceDiagnostics.shared.log("RootView appear tab=\(tabSelection.selected.rawValue) connected=\(network.isConnected) wifi=\(network.isWiFi) immersive=\(immersiveFeed)")
        }
        .onChange(of: tabSelection.selected) { tab in
            BounceDiagnostics.shared.log("RootView tab=\(tab.rawValue)")
        }
        .onChange(of: registry.activeRecord?.id) { id in
            BounceDiagnostics.shared.log("RootView source=\(id ?? "nil") name=\(registry.activeRecord?.name ?? "")")
        }
        .onChange(of: navigation.home.count) { count in
            BounceDiagnostics.shared.log("RootView homePath=\(count)")
        }
        .onChange(of: navigation.discover.count) { count in
            BounceDiagnostics.shared.log("RootView discoverPath=\(count)")
        }
        .onChange(of: navigation.library.count) { count in
            BounceDiagnostics.shared.log("RootView libraryPath=\(count)")
        }
        .onChange(of: navigation.sourceNavigationEpoch) { _ in
            mountedTabs = [tabSelection.selected]
        }
        // Mount the other tabs after the first screen settles so the first
        // switch to Discover/Library does not build their stacks mid-tap.
        .task(id: navigation.sourceNavigationEpoch) {
            do { try await Task.sleep(nanoseconds: 1_000_000_000) } catch { return }
            guard !Task.isCancelled else { return }
            let all = Set(AppTab.allCases)
            if mountedTabs != all { mountedTabs = all }
        }
        .task {
            await appUpdates.backgroundCheckIfNeeded()
        }
        .alert(item: Binding(
            get: { appUpdates.prompt },
            set: { appUpdates.prompt = $0 }
        )) { info in
            Alert(
                title: Text("发现新版本 \(info.version)"),
                message: Text(info.changelog.isEmpty
                    ? "当前版本 \(AppInfo.version)（\(AppInfo.build)）"
                    : info.changelog),
                primaryButton: .default(Text("查看更新")) {
                    AppFeedback.openURL(info.htmlURL)
                    appUpdates.dismissPrompt()
                },
                secondaryButton: .cancel(Text("稍后")) {
                    appUpdates.dismissPrompt()
                }
            )
        }
        .fullScreenCover(isPresented: Binding(
            get: { registry.officialPickerPresented },
            set: { registry.officialPickerPresented = $0 }
        ), onDismiss: {
            presentStartupChooserIfNeeded()
        }) {
            OfficialSourcesView(allowsDismiss: true)
                .environmentObject(registry)
                .environmentObject(navigation)
                .environmentObject(toast)
        }
        .sheet(item: Binding(
            get: { echChallenge.challenge },
            set: { next in
                // Closing the sheet writes nil. A previous sheet can deliver
                // that write after retry has already published a new challenge;
                // EchVerifyView.onDisappear dismisses only its own challenge id.
                if let next { echChallenge.challenge = next }
            }
        )) { challenge in
            EchVerifyView(center: echChallenge, challengeID: challenge.id)
                .environmentObject(toast)
                .presentationDetents([.large])
        }
        .sheet(isPresented: $showStartupChooser) {
            AddSourceView(initialMode: 2)
                .environmentObject(registry)
                .environmentObject(navigation)
                .environmentObject(toast)
                .presentationDetents([.large])
        }
        .onAppear {
            if registry.needsStartupChoice && !registry.officialPickerPresented {
                showStartupChooser = true
            }
        }
        .onChange(of: registry.needsStartupChoice) { needed in
            if needed {
                if !registry.officialPickerPresented { showStartupChooser = true }
            } else if showStartupChooser {
                showStartupChooser = false
            }
        }
        .onChange(of: registry.officialPickerPresented) { presented in
            if presented {
                if showStartupChooser { showStartupChooser = false }
            } else {
                presentStartupChooserIfNeeded()
            }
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
                    .id(request.id)
                    .environmentObject(registry)
                    .environmentObject(settings)
                    .environmentObject(library)
                    .environmentObject(toast)
                    .environmentObject(player)
                    .environmentObject(auth)
                    .environmentObject(navigation)
                    .environmentObject(switcher)
                    .environmentObject(network)
                    .environmentObject(together)
                    .environmentObject(sleepTimer)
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

    private func presentStartupChooserIfNeeded() {
        guard registry.needsStartupChoice else { return }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.25) {
            if registry.needsStartupChoice && !registry.officialPickerPresented && !showStartupChooser {
                showStartupChooser = true
            }
        }
    }

    @ViewBuilder
    private var tabContent: some View {
        ZStack(alignment: .top) {
            if mountedTabs.contains(.home) { tabStack(.home) }
            if mountedTabs.contains(.discover) { tabStack(.discover) }
            if mountedTabs.contains(.library) { tabStack(.library) }
        }
        .onAppear {
            if !mountedTabs.contains(tabSelection.selected) {
                mountedTabs.insert(tabSelection.selected)
            }
        }
        .onChange(of: tabSelection.selected) { tab in
            if !mountedTabs.contains(tab) { mountedTabs.insert(tab) }
        }
    }

    private func tabStack(_ tab: AppTab) -> some View {
        let selected = tabSelection.selected == tab
        return EquatableView(content: RootTabHost(
            tab: tab,
            discoverRevision: discoverSelectionRevision,
            path: path(for: tab),
            homeImmersive: homeUsesImmersiveFeed,
            pathBinding: pathBinding(for: tab)
        ))
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .padding(.bottom, tab == .home && homeUsesImmersiveFeed ? 0 : bottomNavigationClearance)
        .opacity(selected ? 1 : 0)
        .allowsHitTesting(selected)
        .accessibilityHidden(!selected)
        .zIndex(selected ? 1 : 0)
    }

    private func path(for tab: AppTab) -> NavigationPath {
        switch tab {
        case .home: return navigation.home
        case .discover: return navigation.discover
        case .library: return navigation.library
        }
    }

    private func pathBinding(for tab: AppTab) -> Binding<NavigationPath> {
        switch tab {
        case .home:
            return Binding(get: { navigation.home }, set: { navigation.home = $0 })
        case .discover:
            return Binding(get: { navigation.discover }, set: { navigation.discover = $0 })
        case .library:
            return Binding(get: { navigation.library }, set: { navigation.library = $0 })
        }
    }

    // Reserve room for the floating glass capsule, its top/bottom padding
    // and shadow so page content never sits underneath the navigation.
    private let bottomNavigationClearance: CGFloat = FpTouch.bottomNav + 40

    /// Depends on the home stack itself, not the selected tab, so hiding the
    /// home tab never resizes its video layer during a tab transition.
    private var homeUsesImmersiveFeed: Bool {
        guard navigation.home.isEmpty, registry.status == .ready,
              let source = registry.active else { return false }
        return source.presentsShortDramaFeed
    }

    private var immersiveFeed: Bool {
        tabSelection.selected == .home && homeUsesImmersiveFeed
    }

    private var bottomBar: some View {
        HStack(spacing: 4) {
            ForEach(AppTab.allCases) { tab in
                Button {
                    if !mountedTabs.contains(tab) { mountedTabs.insert(tab) }
                    if tabSelection.selected != tab {
                        // Plain tab switch keeps the other tab's loaded data and
                        // scroll position; only an explicit re-tap resets it.
                        tabSelection.selected = tab
                    } else if tab == .discover {
                        // Explicit tab selection returns to the list top; popping a detail never does.
                        discoverSelectionRevision &+= 1
                        navigation.discover = NavigationPath()
                    } else if tab == .home {
                        navigation.home = NavigationPath()
                        navigation.homeReloadToken = UUID()
                    } else {
                        navigation.library = NavigationPath()
                    }
                } label: {
                    let selected = tabSelection.selected == tab
                    HStack(spacing: 6) {
                        let name = tab == .home ? FpIcons.home : tab == .discover ? FpIcons.discover : FpIcons.library
                        Image(systemName: selected ? name + ".fill" : name)
                            .font(.system(size: 17, weight: .medium))
                            .accessibilityHidden(true)
                        Text(tab.title)
                            .fpFont(.body)
                            .fontWeight(selected ? .semibold : .regular)
                            .lineLimit(1)
                    }
                    .animation(FpMotion.animation(FpMotion.quick, reduceMotion: reduceMotion), value: selected)
                    .foregroundStyle(selected ? FpColor.accent : FpColor.text2)
                    .frame(maxWidth: .infinity, minHeight: 48)
                    .overlay(alignment: .bottom) {
                        Capsule()
                            .fill(selected ? FpColor.accent : Color.clear)
                            .frame(width: 18, height: 2.5)
                            .offset(y: -3)
                            .accessibilityHidden(true)
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(FpCardButtonStyle())
                .accessibilityLabel(tab.title)
                .accessibilityAddTraits(tabSelection.selected == tab ? [.isSelected] : [])
            }
        }
        .padding(6)
        .frame(maxWidth: 440)
        // Floating liquid-glass capsule over every page (clear on iOS 26+,
        // lighter translucent fallback below 26).
        .fpFrostedNavigation(in: Capsule())
        .padding(.horizontal, FpSpacing.x4)
        .padding(.bottom, 6)
        .transformEnvironment(\.colorScheme) { if immersiveFeed { $0 = .dark } }
    }
}

/// Stable host for one tab's NavigationStack. On tab changes only this value's
/// equality is checked; its body (and the whole tab subtree) is not rebuilt.
private struct RootTabHost: View, Equatable {
    let tab: AppTab
    let discoverRevision: UInt64
    let path: NavigationPath
    let homeImmersive: Bool
    let pathBinding: Binding<NavigationPath>

    static func == (lhs: RootTabHost, rhs: RootTabHost) -> Bool {
        guard lhs.tab == rhs.tab, lhs.path == rhs.path else { return false }
        if lhs.tab == .discover, lhs.discoverRevision != rhs.discoverRevision { return false }
        if lhs.tab == .home, lhs.homeImmersive != rhs.homeImmersive { return false }
        return true
    }

    var body: some View {
        Group {
            switch tab {
            case .home:
                NavigationStack(path: pathBinding) {
                    HomeRootView()
                        .background(FpSwipeBackEnabler().frame(width: 0, height: 0))
                        .navigationDestination(for: AppRoute.self) { RouteDestination(route: $0) }
                }
            case .discover:
                NavigationStack(path: pathBinding) {
                    DiscoverView(selectionRevision: discoverRevision)
                        .background(FpSwipeBackEnabler().frame(width: 0, height: 0))
                        .navigationDestination(for: AppRoute.self) { RouteDestination(route: $0) }
                }
            case .library:
                NavigationStack(path: pathBinding) {
                    LibraryView()
                        .background(FpSwipeBackEnabler().frame(width: 0, height: 0))
                        .navigationDestination(for: AppRoute.self) { RouteDestination(route: $0) }
                }
            }
        }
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
                if source.supports(Cap.uiPage) {
                    V2PageView(source: source, title: "搜索", args: ["page": "search", "title": "搜索"])
                } else {
                    SearchView(source: source, library: library, toast: toast)
                }
            } else {
                FpStateView(
                    icon: FpIcons.warning,
                    title: "内容源未就绪",
                    message: "请返回并重新选择内容源。",
                    actionTitle: "返回",
                    action: { dismiss() }
                )
            }
        case .searchQuery(let query):
            if let source = registry.active, source.supports(Cap.search) {
                if source.supports(Cap.uiPage) {
                    V2PageView(source: source, title: query,
                               args: ["page": "search", "q": query, "title": query])
                } else {
                    SearchView(source: source, library: library, toast: toast, initialQuery: query)
                }
            } else {
                FpStateView(
                    icon: FpIcons.warning,
                    title: "内容源未就绪",
                    message: "请返回并重新选择内容源。",
                    actionTitle: "返回",
                    action: { dismiss() }
                )
            }
        case let .person(userId, name):
            if let source = registry.active, source.supports(Cap.person) {
                PersonView(source: source, userId: userId, initialName: name)
            } else {
                FpStateView(
                    icon: FpIcons.warning,
                    title: "用户主页不可用",
                    message: "当前内容源不支持查看用户主页。",
                    actionTitle: "返回",
                    action: { dismiss() }
                )
            }
        case let .page(title, args):
            if let source = registry.active {
                V2PageView(source: source, title: title, args: args)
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

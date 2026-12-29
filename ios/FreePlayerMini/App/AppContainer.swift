import SwiftUI
import UIKit

enum AppTab: String, CaseIterable, Identifiable, Hashable {
    case home, discover, library
    var id: String { rawValue }

    var title: String {
        switch self {
        case .home: return "推荐"
        case .discover: return "发现"
        case .library: return "我的"
        }
    }
}

enum AppRoute: Hashable {
    case detail(id: String, title: String, cover: String, type: String)
    case search
    case searchQuery(String)
    case person(userId: String, name: String)
    case page(title: String, args: [String: String])
    case rank
    case new
    case category(tag: String)
    case calendar
    case settings
    case sources
    case about
}

extension Notification.Name {
    /// Posted after the selected tab changes, so data refreshes and feed
    /// pause/resume can run without making every tab body observe selection.
    static let fpTabDidChange = Notification.Name("cn.freeplayer.mini.tabDidChange")
}

@MainActor
final class TabSelection: ObservableObject {
    @Published var selected: AppTab = .home {
        didSet {
            guard oldValue != selected, !suppressNotification else { return }
            NotificationCenter.default.post(
                name: .fpTabDidChange,
                object: self,
                userInfo: [
                    "selected": selected.rawValue,
                    "previous": oldValue.rawValue,
                ]
            )
        }
    }
    private var suppressNotification = false

    func set(_ tab: AppTab, notify: Bool = true) {
        guard selected != tab else { return }
        if notify {
            selected = tab
        } else {
            suppressNotification = true
            selected = tab
            suppressNotification = false
        }
    }
}

@MainActor
final class NavigationCoordinator: ObservableObject {
    let tabSelection = TabSelection()
    @Published var home = NavigationPath()
    @Published var discover = NavigationPath()
    @Published var library = NavigationPath()
    var selectedTab: AppTab {
        get { tabSelection.selected }
        set { tabSelection.set(newValue) }
    }
    @Published var homeReloadToken = UUID()
    @Published private(set) var sourceNavigationEpoch = UUID()
    @Published var feedChromeHidden = false
    @Published var libraryTabRequest: LibraryTab?

    func resetAll() {
        feedChromeHidden = false
        libraryTabRequest = nil
        home = NavigationPath()
        discover = NavigationPath()
        library = NavigationPath()
        // The old home tree is replaced by the epoch; suppress the tab event
        // so it cannot resume playback on the outgoing source.
        sourceNavigationEpoch = UUID()
        tabSelection.set(.home, notify: false)
    }

    /// A successful source switch always returns to a clean home tab,
    /// closing settings/source picker stacks and any pending subtab request.
    func returnHomeAfterSourceSwitch() {
        resetAll()
    }

    func openDetail(_ item: Item) {
        open(.detail(id: item.id, title: item.title, cover: item.cover, type: item.type))
    }

    func open(_ route: AppRoute) {
        switch selectedTab {
        case .home: home.append(route)
        case .discover: discover.append(route)
        case .library: library.append(route)
        }
    }

    /// Routes a manifest navigation item to the matching native page or to a
    /// generic V2 `ui_page`.
    func open(_ item: NavItem) {
        let title = item.title.trimmingCharacters(in: .whitespacesAndNewlines)
        openPage(item.page, title: title, params: item.params)
    }

    func openPage(_ rawPage: String, title: String = "", params: [String: String] = [:]) {
        let page = rawPage.trimmingCharacters(in: .whitespacesAndNewlines)
        switch page {
        case "home.feed", "home":
            selectedTab = .home
            home = NavigationPath()
        case "search", "list.search":
            self.open(.search)
        case "list.rank":
            self.open(.rank)
        case "list.new":
            self.open(.new)
        case "list.calendar":
            self.open(.calendar)
        case "list.category":
            let tag = params["tags"] ?? params["tag"] ?? params["category_tag"] ?? params["type"] ?? ""
            self.open(.category(tag: tag))
        case "library.history":
            libraryTabRequest = .history
            selectedTab = .library
        case "library.favorites", "library.favorite":
            libraryTabRequest = .favorites
            selectedTab = .library
        case "library.likes", "library.like":
            libraryTabRequest = .likes
            selectedTab = .library
        case "library.follow", "library.follows", "library.following":
            libraryTabRequest = .following
            selectedTab = .library
        case "library.reservations", "library.reservation":
            libraryTabRequest = .reservations
            selectedTab = .library
        case "library.downloads", "library.download":
            libraryTabRequest = .downloads
            selectedTab = .library
        default:
            var args = params
            if args["page"] == nil, !page.isEmpty { args["page"] = page }
            if args["title"] == nil, !title.isEmpty { args["title"] = title }
            let fallback = title.isEmpty ? (args["title"] ?? page) : title
            self.open(.page(title: fallback, args: args))
        }
    }

    /// Shared handler for clickable V2 targets (`page`, `item`, `search`).
    func openTarget(_ target: JSONObject, fallbackTitle: String = "") {
        let kind = target.str("kind").lowercased()
        switch kind {
        case "item":
            let id = target.str("id").isEmpty ? target.str("item_id") : target.str("id")
            guard !id.isEmpty else { return }
            self.open(.detail(id: id, title: target.str("title"), cover: target.str("cover"),
                         type: target.str("type")))
        case "person", "user", "creator", "actor":
            let uid = [target.str("user_id"), target.str("uid"), target.str("id")].first { !$0.isEmpty } ?? ""
            guard !uid.isEmpty else { return }
            let name = target.str("name").isEmpty ? target.str("title") : target.str("name")
            self.open(.person(userId: uid, name: name.isEmpty ? fallbackTitle : name))
        case "search":
            let query = target.str("q")
            if query.isEmpty { self.open(.search) } else { self.open(.searchQuery(query)) }
        case "page":
            let page = target.str("page")
            guard !page.isEmpty else { return }
            let args = Self.flattenedArgs(target.obj("args") ?? target.obj("params"))
            openPage(page, title: target.str("title").isEmpty ? fallbackTitle : target.str("title"),
                     params: args)
        default:
            if !target.str("page").isEmpty {
                let args = Self.flattenedArgs(target.obj("args") ?? target.obj("params"))
                openPage(target.str("page"),
                         title: target.str("title").isEmpty ? fallbackTitle : target.str("title"),
                         params: args)
            } else if !target.str("id").isEmpty {
                self.open(.detail(id: target.str("id"), title: target.str("title"),
                             cover: target.str("cover"), type: target.str("type")))
            }
        }
    }

    private static func flattenedArgs(_ raw: JSONObject?) -> [String: String] {
        guard let raw else { return [:] }
        var out: [String: String] = [:]
        for (key, value) in raw {
            if let text = value as? String { out[key] = text }
            else if let number = value as? NSNumber { out[key] = number.stringValue }
            else if let boolean = value as? Bool { out[key] = boolean ? "1" : "0" }
        }
        return out
    }
}

@MainActor
final class PlayerCoordinator: ObservableObject {
    @Published var request: PlaybackRequest?
    @Published private(set) var isPlayerVisible = false

    func setPlayerVisible(_ visible: Bool) {
        if isPlayerVisible != visible { isPlayerVisible = visible }
    }

    func open(_ request: PlaybackRequest) {
        // A second presentation request while the full-screen player is already
        // coming up must not replace the one SwiftUI is presenting.
        guard self.request == nil else { return }
        self.request = request
    }

    /// Replace the active playback request (used when a Together host switches
    /// work/source and the player must rebuild for the new request).
    func replace(_ request: PlaybackRequest) {
        self.request = request
    }

    func close() {
        request = nil
    }
}

@MainActor
final class AuthGate: ObservableObject {
    @Published var isPresented = false
    @Published private(set) var source: (any SourceAdapter)?
    private var pending: (() -> Void)?

    func require(_ source: any SourceAdapter, action: @escaping () -> Void = {}) {
        pending = action
        self.source = source
        isPresented = true
    }

    func succeed() {
        isPresented = false
        let action = pending
        pending = nil
        source = nil
        action?()
    }

    func cancel() {
        isPresented = false
        pending = nil
        source = nil
    }
}

@MainActor
final class SourceSwitcher: ObservableObject {
    @Published var isPresented = false

    func present() {
        isPresented = true
    }
}

@MainActor
final class AppContainer: ObservableObject {
    let http: HTTPClient
    let database: Database
    let settings: SettingsStore
    let together: TogetherSession
    let sourceStore: SourceStore
    let library: LibraryStore
    let registry: SourceRegistry
    let toast = ToastCenter()
    let network = NetworkMonitor()
    let player = PlayerCoordinator()
    let auth = AuthGate()
    let switcher = SourceSwitcher()
    let navigation = NavigationCoordinator()
    private var started = false

    init() {
        URLCache.shared = URLCache(
            memoryCapacity: 64 * 1024 * 1024,
            diskCapacity: 512 * 1024 * 1024,
            diskPath: "fp_image_cache"
        )
        http = HTTPClient()
        do {
            database = try Database(path: AppPaths.database.path)
        } catch {
            // A corrupt Application Support directory is rare; use a private
            // in-memory store instead of leaving user data in a stray temp file.
            database = try! Database(path: ":memory:")
        }
        settings = SettingsStore()
        together = TogetherSession(selfId: settings.settings.clientId)
        sourceStore = SourceStore(db: database)
        library = LibraryStore(db: database)
        registry = SourceRegistry(store: sourceStore, settings: settings, library: library, http: http)
    }

    func start() {
        guard !started else { return }
        started = true
        Task {
            await registry.start()
            if registry.sources.isEmpty {
                _ = try? await registry.fetchRecommended()
            } else {
                try? await Task.sleep(nanoseconds: 8_000_000_000)
                _ = await registry.syncInstalledLocalSources()
            }
        }
    }
}

final class AppDelegate: NSObject, UIApplicationDelegate {
    func application(
        _ application: UIApplication,
        didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
    ) -> Bool {
        CrashLogger.install()
        BackgroundDownloadManager.shared.start()
        return true
    }

    func application(
        _ application: UIApplication,
        handleEventsForBackgroundURLSession identifier: String,
        completionHandler: @escaping () -> Void
    ) {
        BackgroundDownloadManager.shared.handleBackgroundEvents(
            identifier: identifier, completionHandler: completionHandler
        )
    }

    func application(
        _ application: UIApplication,
        supportedInterfaceOrientationsFor window: UIWindow?
    ) -> UIInterfaceOrientationMask {
        OrientationController.supported
    }

    func applicationDidReceiveMemoryWarning(_ application: UIApplication) {
        FpArtwork.clear()
        URLCache.shared.removeAllCachedResponses()
    }
}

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
    case rank
    case new
    case category(tag: String)
    case calendar
    case settings
    case sources
    case about
}

@MainActor
final class NavigationCoordinator: ObservableObject {
    @Published var home = NavigationPath()
    @Published var discover = NavigationPath()
    @Published var library = NavigationPath()
    @Published var selectedTab: AppTab = .home
    @Published var homeReloadToken = UUID()
    @Published private(set) var sourceNavigationEpoch = UUID()
    @Published var feedChromeHidden = false

    func resetAll() {
        feedChromeHidden = false
        home = NavigationPath()
        discover = NavigationPath()
        library = NavigationPath()
        selectedTab = .home
        sourceNavigationEpoch = UUID()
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
}

@MainActor
final class PlayerCoordinator: ObservableObject {
    @Published var request: PlaybackRequest?

    func open(_ request: PlaybackRequest) {
        // A second presentation request while the full-screen player is already
        // coming up must not replace the one SwiftUI is presenting.
        guard self.request == nil else { return }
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
        sourceStore = SourceStore(db: database)
        library = LibraryStore(db: database)
        registry = SourceRegistry(store: sourceStore, settings: settings, library: library, http: http)
    }

    func start() {
        guard !started else { return }
        started = true
        Task {
            await registry.start()
        }
    }
}

final class AppDelegate: NSObject, UIApplicationDelegate {
    func application(
        _ application: UIApplication,
        didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
    ) -> Bool {
        true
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

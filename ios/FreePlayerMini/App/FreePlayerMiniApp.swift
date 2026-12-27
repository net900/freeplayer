import SwiftUI

@main
struct FreePlayerMiniApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate
    @StateObject private var container = AppContainer()

    var body: some Scene {
        WindowGroup {
            AppRootView()
                .environmentObject(container.settings)
                .environmentObject(container.registry)
                .environmentObject(container.library)
                .environmentObject(container.toast)
                .environmentObject(container.network)
                .environmentObject(container.player)
                .environmentObject(container.auth)
                .environmentObject(container.switcher)
                .environmentObject(container.navigation)
                .environmentObject(container.together)
                .task {
                    container.start()
                }
        }
    }
}

struct AppRootView: View {
    @EnvironmentObject private var settings: SettingsStore
    @EnvironmentObject private var registry: SourceRegistry

    var body: some View {
        RootView()
            .tint(FpColor.accent)
            .preferredColorScheme(preferredScheme)
            .environment(\.fpFontScale, settings.settings.fontScaleValue)
            .environment(\.fpDisplay, registry.active?.uiManifest.display ?? UiDisplay())
    }

    private var preferredScheme: ColorScheme? {
        switch settings.settings.themeMode {
        case "light": return .light
        case "system": return nil
        default: return .dark
        }
    }
}
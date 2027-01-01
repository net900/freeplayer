import SwiftUI
import Darwin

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
                .environmentObject(container.navigation.tabSelection)
                .environmentObject(container.together)
                .environmentObject(container.sleepTimer)
                .task {
                    if AppSelfTest.isUiFixtureLaunch {
                        await UiTestFixture.configure(container: container)
                    } else if !AppSelfTest.isSelfTestLaunch && !AppSelfTest.isLifecycleLaunch {
                        container.start()
                    }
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
            .task {
                if let code = await AppSelfTest.runIfRequested() {
                    Darwin.exit(code)
                }
            }
    }

    private var preferredScheme: ColorScheme? {
        switch settings.settings.themeMode {
        case "light": return .light
        case "system": return nil
        default: return .dark
        }
    }
}
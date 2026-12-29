import Foundation
import Combine

struct AppSettings {
    var themeMode: String = "dark"
    var fontScale: Int = 100
    var defaultQuality: String = "highest"
    var defaultSpeed: Double = 1.0
    var autoNext: Bool = true
    var autoPip: Bool = false
    var backgroundPlay: Bool = true
    var feedAutoHide: Bool = false
    var feedKeepProgress: Bool = true
    var preload: Bool = true
    var wifiOnlyPreload: Bool = true
    var preloadCount: Int = 2
    var danmakuEnabled: Bool = true
    var danmakuFontSp: Int = 15
    var danmakuOpacity: Int = 90
    var danmakuSpeed: Int = 100
    var danmakuLines: Int = 6
    var danmakuDensity: Int = 100
    var danmakuDedupe: Bool = true
    var danmakuAvoidOverlay: Bool = true
    var danmakuColor: String = "#FFFFFF"
    var danmakuBlockWords: String = ""
    var clientId: String = ""
    var activeSourceId: String = ""
    var sourceChosen: Bool = false
    var diagnostics: Bool = false
    var v2Paging: String = "source"
    var skipIntroOutro: Bool = false
    var skipIntroSec: Int = 0
    var skipOutroSec: Int = 0
    var dataSaver: Bool = false
    var dataSaverUserSet: Bool = false
    var playerAspect: String = "fit"
    var seekStepSec: Int = 10
    var doubleTapAction: String = "seek"
    var danmakuArea: Int = 100
    var danmakuShowUser: Bool = false
    /// -1 auto (series +4 dB, short drama unchanged), 0 off, 1 +4 dB, 2 +8 dB.
    var audioBoost: Int = -1
    var downloadWifiOnly: Bool = false
    var mobileDownloadNoticeSeen: Bool = false
    var downloadQuotaGb: Int = 20
    var hiddenAdvancedMode: Bool = false

    var fontScaleValue: Double {
        min(1.6, max(0.85, Double(fontScale) / 100.0 * 1.0))
    }

    var colorScheme: String {
        switch themeMode {
        case "light": return "light"
        case "system": return "system"
        default: return "dark"
        }
    }

    static func qualityHeight(_ quality: String) -> Int? {
        let name = quality.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let digits = name.hasSuffix("p") ? String(name.dropLast()) : name
        guard let height = Int(digits), height > 0 else { return nil }
        return height
    }

    var defaultMaxHeight: Int { Self.qualityHeight(defaultQuality) ?? 0 }

    var defaultQualityLabel: String {
        if let height = Self.qualityHeight(defaultQuality) { return "\(height)P" }
        return defaultQuality == "highest" ? "最高可用" : "自动"
    }
}

/// UserDefaults backed settings, same keys/semantics as the Android client where
/// they overlap. Every mutation publishes immediately so SwiftUI updates.
@MainActor
final class SettingsStore: ObservableObject {
    @Published private(set) var settings: AppSettings

    private let defaults: UserDefaults

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        var clientId = defaults.string(forKey: "client_id") ?? ""
        if clientId.isEmpty {
            clientId = "fp-mini-" + UUID().uuidString.replacingOccurrences(of: "-", with: "").prefix(8).lowercased()
            defaults.set(clientId, forKey: "client_id")
        }
        let theme = defaults.string(forKey: "theme_mode") ?? "dark"
        let font = defaults.object(forKey: "font_scale") as? Int ?? 100
        let speed = defaults.object(forKey: "default_speed") as? Double ?? 1.0
        let preloadCount = defaults.object(forKey: "preload_count") as? Int ?? 2
        settings = AppSettings(
            themeMode: ["dark", "light", "system"].contains(theme) ? theme : "dark",
            fontScale: min(130, max(85, font)),
            defaultQuality: defaults.string(forKey: "default_quality") ?? "highest",
            defaultSpeed: min(5.0, max(0.25, speed)),
            autoNext: defaults.object(forKey: "auto_next") as? Bool ?? true,
            autoPip: defaults.object(forKey: "auto_pip") as? Bool ?? false,
            backgroundPlay: defaults.object(forKey: "background_play") as? Bool ?? true,
            feedAutoHide: defaults.object(forKey: "feed_auto_hide") as? Bool ?? false,
            feedKeepProgress: defaults.object(forKey: "feed_keep_progress") as? Bool ?? true,
            preload: defaults.object(forKey: "preload") as? Bool ?? true,
            wifiOnlyPreload: defaults.object(forKey: "wifi_only_preload") as? Bool ?? true,
            preloadCount: min(3, max(1, preloadCount)),
            danmakuEnabled: defaults.object(forKey: "danmaku_enabled") as? Bool ?? true,
            danmakuFontSp: min(28, max(12, defaults.object(forKey: "danmaku_font_sp") as? Int ?? 15)),
            danmakuOpacity: min(100, max(25, defaults.object(forKey: "danmaku_opacity") as? Int ?? 90)),
            danmakuSpeed: min(250, max(50, defaults.object(forKey: "danmaku_speed") as? Int ?? 100)),
            danmakuLines: min(12, max(2, defaults.object(forKey: "danmaku_lines") as? Int ?? 6)),
            danmakuDensity: min(100, max(30, defaults.object(forKey: "danmaku_density") as? Int ?? 100)),
            danmakuDedupe: defaults.object(forKey: "danmaku_dedupe") as? Bool ?? true,
            danmakuAvoidOverlay: defaults.object(forKey: "danmaku_avoid_overlay") as? Bool ?? true,
            danmakuColor: defaults.string(forKey: "danmaku_color") ?? "#FFFFFF",
            danmakuBlockWords: defaults.string(forKey: "danmaku_block_words") ?? "",
            clientId: clientId,
            activeSourceId: defaults.string(forKey: "active_source_id") ?? "",
            sourceChosen: defaults.bool(forKey: "source_chosen"),
            diagnostics: defaults.object(forKey: "diagnostics") as? Bool ?? false,
            v2Paging: ["source", "pages", "load_more"].contains(defaults.string(forKey: "v2_paging") ?? "source")
                ? (defaults.string(forKey: "v2_paging") ?? "source") : "source",
            skipIntroOutro: defaults.object(forKey: "skip_intro_outro") as? Bool ?? false,
            skipIntroSec: min(1800, max(0, defaults.object(forKey: "skip_intro_sec") as? Int ?? 0)),
            skipOutroSec: min(1800, max(0, defaults.object(forKey: "skip_outro_sec") as? Int ?? 0)),
            dataSaver: defaults.object(forKey: "data_saver") as? Bool ?? false,
            dataSaverUserSet: defaults.object(forKey: "data_saver_user_set") as? Bool ?? false,
            playerAspect: ["fit", "zoom", "fill"].contains(defaults.string(forKey: "player_aspect") ?? "fit")
                ? (defaults.string(forKey: "player_aspect") ?? "fit") : "fit",
            seekStepSec: [5, 10, 30].contains(defaults.object(forKey: "seek_step_sec") as? Int ?? 10)
                ? (defaults.object(forKey: "seek_step_sec") as? Int ?? 10) : 10,
            doubleTapAction: ["seek", "playPause"].contains(defaults.string(forKey: "double_tap_action") ?? "seek")
                ? (defaults.string(forKey: "double_tap_action") ?? "seek") : "seek",
            danmakuArea: min(100, max(25, defaults.object(forKey: "danmaku_area") as? Int ?? 100)),
            danmakuShowUser: defaults.object(forKey: "danmaku_show_user") as? Bool ?? false,
            audioBoost: min(2, max(-1, defaults.object(forKey: "audio_boost") as? Int ?? -1)),
            downloadWifiOnly: defaults.object(forKey: "download_wifi_only") as? Bool ?? false,
            mobileDownloadNoticeSeen: defaults.object(forKey: "mobile_download_notice_seen") as? Bool ?? false,
            downloadQuotaGb: min(200, max(5, defaults.object(forKey: "download_quota_gb") as? Int ?? 20)),
            hiddenAdvancedMode: defaults.object(forKey: "hidden_advanced_mode") as? Bool ?? false
        )
        if settings.clientId.isEmpty {
            settings.clientId = clientId
        }
    }

    func update(_ transform: (inout AppSettings) -> Void) {
        var next = settings
        transform(&next)
        next.fontScale = min(130, max(85, next.fontScale))
        next.defaultSpeed = min(5.0, max(0.25, next.defaultSpeed))
        next.preloadCount = min(3, max(1, next.preloadCount))
        next.danmakuFontSp = min(28, max(12, next.danmakuFontSp))
        next.danmakuOpacity = min(100, max(25, next.danmakuOpacity))
        next.danmakuSpeed = min(250, max(50, next.danmakuSpeed))
        next.danmakuLines = min(12, max(2, next.danmakuLines))
        next.danmakuDensity = min(100, max(30, next.danmakuDensity))
        next.skipIntroSec = min(1800, max(0, next.skipIntroSec))
        next.skipOutroSec = min(1800, max(0, next.skipOutroSec))
        next.danmakuArea = min(100, max(25, next.danmakuArea))
        if !["fit", "zoom", "fill"].contains(next.playerAspect) { next.playerAspect = "fit" }
        if ![5, 10, 30].contains(next.seekStepSec) { next.seekStepSec = 10 }
        if !["seek", "playPause"].contains(next.doubleTapAction) { next.doubleTapAction = "seek" }
        next.audioBoost = min(2, max(-1, next.audioBoost))
        next.downloadQuotaGb = min(200, max(5, next.downloadQuotaGb))
        settings = next
        persist(next)
    }

    func audioBoostGainDb(isShortDrama: Bool) -> Int {
        switch settings.audioBoost {
        case 0: return 0
        case 1: return 4
        case 2: return 8
        default: return isShortDrama ? 0 : 4
        }
    }

    func dataSaverActive(isWiFi: Bool) -> Bool {
        let value = settings
        return value.dataSaver || (!value.dataSaverUserSet && !isWiFi)
    }

    func setActiveSource(_ id: String) {
        update { $0.activeSourceId = id }
    }

    func setChosenSource(_ id: String) {
        update {
            $0.activeSourceId = id
            $0.sourceChosen = !id.isEmpty
        }
    }

    func clearChosenSource() {
        update {
            $0.activeSourceId = ""
            $0.sourceChosen = false
        }
    }

    /// Clear user history/settings while keeping the generated client id and
    /// installed sources, matching Android's "clear all data" behaviour.
    func resetAllPreservingSources() {
        let keepClientId = settings.clientId
        let keepSource = settings.activeSourceId
        let keepChosen = settings.sourceChosen && !keepSource.isEmpty
        var next = AppSettings()
        next.clientId = keepClientId
        next.activeSourceId = keepSource
        next.sourceChosen = keepChosen
        settings = next
        persist(next)
        PlaybackDiagnosticsStore.clear()
    }

    func resetDanmakuSettings() {
        update {
            $0.danmakuFontSp = 15
            $0.danmakuOpacity = 90
            $0.danmakuSpeed = 100
            $0.danmakuLines = 6
            $0.danmakuDensity = 100
            $0.danmakuDedupe = true
            $0.danmakuAvoidOverlay = true
            $0.danmakuColor = "#FFFFFF"
            $0.danmakuBlockWords = ""
            $0.danmakuArea = 100
            $0.danmakuShowUser = false
        }
    }

    private func persist(_ value: AppSettings) {
        defaults.set(value.themeMode, forKey: "theme_mode")
        defaults.set(value.fontScale, forKey: "font_scale")
        defaults.set(value.defaultQuality, forKey: "default_quality")
        defaults.set(value.defaultSpeed, forKey: "default_speed")
        defaults.set(value.autoNext, forKey: "auto_next")
        defaults.set(value.autoPip, forKey: "auto_pip")
        defaults.set(value.backgroundPlay, forKey: "background_play")
        defaults.set(value.feedAutoHide, forKey: "feed_auto_hide")
        defaults.set(value.feedKeepProgress, forKey: "feed_keep_progress")
        defaults.set(value.preload, forKey: "preload")
        defaults.set(value.wifiOnlyPreload, forKey: "wifi_only_preload")
        defaults.set(value.preloadCount, forKey: "preload_count")
        defaults.set(value.danmakuEnabled, forKey: "danmaku_enabled")
        defaults.set(value.danmakuFontSp, forKey: "danmaku_font_sp")
        defaults.set(value.danmakuOpacity, forKey: "danmaku_opacity")
        defaults.set(value.danmakuSpeed, forKey: "danmaku_speed")
        defaults.set(value.danmakuLines, forKey: "danmaku_lines")
        defaults.set(value.danmakuDensity, forKey: "danmaku_density")
        defaults.set(value.danmakuDedupe, forKey: "danmaku_dedupe")
        defaults.set(value.danmakuAvoidOverlay, forKey: "danmaku_avoid_overlay")
        defaults.set(value.danmakuColor, forKey: "danmaku_color")
        defaults.set(value.danmakuBlockWords, forKey: "danmaku_block_words")
        defaults.set(value.v2Paging, forKey: "v2_paging")
        defaults.set(value.skipIntroOutro, forKey: "skip_intro_outro")
        defaults.set(value.skipIntroSec, forKey: "skip_intro_sec")
        defaults.set(value.skipOutroSec, forKey: "skip_outro_sec")
        defaults.set(value.dataSaver, forKey: "data_saver")
        defaults.set(value.dataSaverUserSet, forKey: "data_saver_user_set")
        defaults.set(value.playerAspect, forKey: "player_aspect")
        defaults.set(value.seekStepSec, forKey: "seek_step_sec")
        defaults.set(value.doubleTapAction, forKey: "double_tap_action")
        defaults.set(value.danmakuArea, forKey: "danmaku_area")
        defaults.set(value.danmakuShowUser, forKey: "danmaku_show_user")
        defaults.set(value.audioBoost, forKey: "audio_boost")
        defaults.set(value.downloadWifiOnly, forKey: "download_wifi_only")
        defaults.set(value.mobileDownloadNoticeSeen, forKey: "mobile_download_notice_seen")
        defaults.set(value.downloadQuotaGb, forKey: "download_quota_gb")
        defaults.set(value.activeSourceId, forKey: "active_source_id")
        defaults.set(value.sourceChosen, forKey: "source_chosen")
        defaults.set(value.diagnostics, forKey: "diagnostics")
        defaults.set(value.hiddenAdvancedMode, forKey: "hidden_advanced_mode")
    }

    func setHiddenAdvancedMode(_ enabled: Bool) {
        update { $0.hiddenAdvancedMode = enabled }
        defaults.set(enabled, forKey: "hidden_advanced_mode")
    }
}

enum AppInfo {
    static var version: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.0.0"
    }

    static var build: String {
        Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "1"
    }

    static var bundleId: String {
        Bundle.main.bundleIdentifier ?? "cn.freeplayer.mini"
    }

    /// Never self-update: the App Store search page is the only update path.
    static var appStoreURL: URL {
        URL(string: "https://apps.apple.com/cn/search?term=FreePlayer%20Mini")!
    }

    static let protocolVersion = "1"
    static let userAgent = "FreePlayerMini/\(version) iOS"
}

enum AppPaths {
    static var applicationSupport: URL {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        let directory = base.appendingPathComponent("FreePlayerMini", isDirectory: true)
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        return directory
    }

    static var database: URL {
        applicationSupport.appendingPathComponent("freeplayer_mini.db")
    }

    static var sourcesDirectory: URL {
        let directory = applicationSupport.appendingPathComponent("sources", isDirectory: true)
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        return directory
    }

    static var jsSourceDirectory: URL {
        sourcesDirectory
    }

    static var downloadsDirectory: URL {
        let directory = applicationSupport.appendingPathComponent("downloads", isDirectory: true)
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        return directory
    }
}

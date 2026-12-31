import Foundation
import Combine

struct AppUpdateInfo: Identifiable, Equatable {
    let version: String
    let htmlURL: URL
    let downloadURL: URL
    let changelog: String
    var id: String { version }
}

/// Background GitHub release checker for iOS. iOS never self-updates; the app
/// only detects a newer release and points the user to the download page.
@MainActor
final class AppUpdateCenter: ObservableObject {
    static let shared = AppUpdateCenter()

    @Published private(set) var checking = false
    @Published private(set) var available: AppUpdateInfo?
    @Published private(set) var statusMessage = ""
    @Published var prompt: AppUpdateInfo?

    private let promptedVersionKey = "fp_app_update_prompted_version"
    private var autoCheckStarted = false

    private static let releasePage = URL(
        string: "https://v4.gh-proxy.org/https://github.com/net900/freeplayer/releases/latest"
    )!
    private static let ipaURL = URL(
        string: "https://v4.gh-proxy.org/https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-iOS-unsigned.ipa"
    )!
    private static let apiURLs = [
        "https://v4.gh-proxy.org/https://api.github.com/repos/net900/freeplayer/releases/latest",
        "https://api.github.com/repos/net900/freeplayer/releases/latest",
        "https://gh-proxy.org/https://api.github.com/repos/net900/freeplayer/releases/latest",
    ]
    private static let versionURLs = [
        "https://v4.gh-proxy.org/https://github.com/net900/freeplayer/releases/latest/download/version.txt",
        "https://github.com/net900/freeplayer/releases/latest/download/version.txt",
        "https://gh-proxy.org/https://github.com/net900/freeplayer/releases/latest/download/version.txt",
    ]

    private init() {}

    /// One silent check shortly after launch, matching Windows and Android.
    func backgroundCheckIfNeeded() async {
        guard !autoCheckStarted else { return }
        autoCheckStarted = true
        if AppSelfTest.isSelfTestLaunch || AppSelfTest.isLifecycleLaunch || AppSelfTest.isUiFixtureLaunch {
            return
        }
        try? await Task.sleep(nanoseconds: 8_000_000_000)
        guard !Task.isCancelled else { return }
        await check(manual: false)
    }

    @discardableResult
    func check(manual: Bool) async -> Bool {
        if checking { return available != nil }
        checking = true
        if manual {
            statusMessage = "正在检查更新…"
        }
        defer { checking = false }
        let latest = await Self.fetchLatest()
        guard !Task.isCancelled else { return false }
        guard let latest else {
            if manual {
                statusMessage = "检查更新失败，请稍后重试"
            }
            return false
        }
        if Self.compareVersions(latest.version, AppInfo.version) > 0 {
            available = latest
            statusMessage = "发现新版本 \(latest.version)"
            let alreadyPrompted = UserDefaults.standard.string(forKey: promptedVersionKey) == latest.version
            if manual || !alreadyPrompted {
                prompt = latest
                UserDefaults.standard.set(latest.version, forKey: promptedVersionKey)
            }
            return true
        }
        available = nil
        if manual {
            statusMessage = "已是最新版本（\(AppInfo.version)）"
        }
        return false
    }

    func dismissPrompt() {
        prompt = nil
    }

    private static func fetchLatest() async -> AppUpdateInfo? {
        for raw in apiURLs {
            guard let text = await fetchText(raw, accept: "application/vnd.github+json, application/json", limit: 512 * 1024),
                  let root = parseJSONObject(text) else { continue }
            let version = normalizeVersion(root.str("tag_name"))
            guard !version.isEmpty, version.first?.isNumber == true else { continue }
            let html = releasePage
            let changelog = String(root.str("body").trimmingCharacters(in: .whitespacesAndNewlines).prefix(1200))
            return AppUpdateInfo(version: version, htmlURL: html, downloadURL: ipaURL, changelog: changelog)
        }
        for raw in versionURLs {
            guard let text = await fetchText(raw, accept: "text/plain, */*", limit: 4096) else { continue }
            let first = text.trimmingCharacters(in: .whitespacesAndNewlines)
                .split(whereSeparator: { $0.isWhitespace }).first.map(String.init) ?? ""
            let version = normalizeVersion(first)
            guard !version.isEmpty, version.first?.isNumber == true else { continue }
            return AppUpdateInfo(version: version, htmlURL: releasePage, downloadURL: ipaURL, changelog: "")
        }
        return nil
    }

    private static func fetchText(_ raw: String, accept: String, limit: Int) async -> String? {
        guard let url = URL(string: raw) else { return nil }
        let headers = [
            "Accept": accept,
            "User-Agent": AppInfo.userAgent,
        ]
        guard let (data, http) = try? await BoundedHTTPFetcher.ephemeral.fetch(
            url, limit: limit, timeout: 12, headers: headers
        ), (200...299).contains(http.statusCode), !data.isEmpty else {
            return nil
        }
        return String(data: data, encoding: .utf8)
    }

    private static func normalizeVersion(_ raw: String) -> String {
        var value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        while value.hasPrefix("v") || value.hasPrefix("V") {
            value.removeFirst()
        }
        return value.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static func compareVersions(_ left: String, _ right: String) -> Int {
        let a = versionParts(left)
        let b = versionParts(right)
        for index in 0..<max(a.count, b.count) {
            let l = index < a.count ? a[index] : 0
            let r = index < b.count ? b[index] : 0
            if l != r { return l < r ? -1 : 1 }
        }
        return 0
    }

    private static func versionParts(_ value: String) -> [Int] {
        normalizeVersion(value)
            .split(whereSeparator: { $0 == "." || $0 == "-" || $0 == "_" })
            .map { part in Int(part.prefix(while: { $0.isNumber })) ?? 0 }
    }
}

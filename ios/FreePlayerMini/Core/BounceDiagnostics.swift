import Foundation
import SwiftUI
import UIKit

/// On-device diagnostic for the reported top-area pull-down/bounce.
/// Records network path callbacks, root/window safe-area changes and visible
/// vertical UIScrollView contentOffset/adjustedContentInset changes so the
/// device can be inspected without a debugger. Data stays on device and is
/// bounded to a small ring buffer.
final class BounceDiagnostics: @unchecked Sendable {
    static let shared = BounceDiagnostics()
    static let layoutMarker = "top-anchor/static-skeleton"

    private let lock = NSLock()
    private let writeQueue = DispatchQueue(label: "cn.freeplayer.mini.bounce.diag", qos: .utility)
    private var lines: [String] = []
    private var bytes = 0
    private var writeScheduled = false
    private let maxLines = 3500
    private let maxBytes = 384 * 1024
    private let startedAt = Date()

    private var monitorTimer: Timer?
    private var lastScroll: [String: String] = [:]
    private var lastRootEnv = ""
    private var lastWindowEnv = ""
    private var lastNetwork = ""

    private var fileURL: URL {
        AppPaths.applicationSupport.appendingPathComponent("top_bounce.log")
    }

    private init() {}

    func start() {
        guard monitorTimer == nil else { return }
        log("=== start app=\(AppInfo.version)(\(AppInfo.build)) layout=\(Self.layoutMarker) device=\(UIDevice.current.model) os=\(UIDevice.current.systemName) \(UIDevice.current.systemVersion) ===")
        logWindowState("launch")
        let timer = Timer(timeInterval: 0.1, repeats: true) { [weak self] _ in
            self?.sample()
        }
        RunLoop.main.add(timer, forMode: .common)
        monitorTimer = timer
    }

    func rootSnapshot() -> String {
        lock.lock()
        defer { lock.unlock() }
        return lastRootEnv.isEmpty ? "—" : lastRootEnv
    }

    func log(_ message: String) {
        let stamp = String(format: "%.3f", Date().timeIntervalSince(startedAt))
        let line = "[\(stamp)] \(message)"
        lock.lock()
        lines.append(line)
        bytes += line.utf8.count + 1
        while lines.count > maxLines || (bytes > maxBytes && lines.count > 1) {
            let removed = lines.removeFirst()
            bytes -= removed.utf8.count + 1
        }
        let shouldWrite = !writeScheduled
        if shouldWrite { writeScheduled = true }
        lock.unlock()
        guard shouldWrite else { return }
        writeQueue.async { [weak self] in
            guard let self else { return }
            self.lock.lock()
            let text = self.lines.joined(separator: "\n") + "\n"
            self.writeScheduled = false
            self.lock.unlock()
            try? FileManager.default.createDirectory(at: AppPaths.applicationSupport,
                                                     withIntermediateDirectories: true)
            try? text.data(using: .utf8)?.write(to: self.fileURL, options: .atomic)
        }
    }

    func read() -> String {
        lock.lock()
        let memory = lines.joined(separator: "\n")
        lock.unlock()
        if !memory.isEmpty { return memory + "\n" }
        return (try? String(contentsOf: fileURL, encoding: .utf8)) ?? ""
    }

    /// Only joins the requested tail so copying stays small and fast even
    /// when the ring buffer is full.
    func readTail(maxLines: Int = 140) -> (tail: String, shown: Int, total: Int) {
        lock.lock()
        let total = lines.count
        let tail = lines.suffix(max(1, maxLines)).joined(separator: "\n")
        lock.unlock()
        if !tail.isEmpty { return (tail + "\n", min(maxLines, total), total) }
        let disk = ((try? String(contentsOf: fileURL, encoding: .utf8)) ?? "")
            .split(separator: "\n", omittingEmptySubsequences: true)
        return (disk.suffix(max(1, maxLines)).joined(separator: "\n"), min(maxLines, disk.count), disk.count)
    }

    func clear() {
        lock.lock()
        lines.removeAll()
        bytes = 0
        lastScroll.removeAll()
        lastRootEnv = ""
        lastWindowEnv = ""
        lastNetwork = ""
        lock.unlock()
        writeQueue.async { [weak self] in
            guard let self else { return }
            try? FileManager.default.removeItem(at: self.fileURL)
        }
    }

    func logNetwork(pathStatus: String, wifi: Bool, cellular: Bool, other: Bool, interfaces: String) {
        let snapshot = "\(pathStatus)|wifi=\(wifi)|cell=\(cellular)|other=\(other)|\(interfaces)"
        lock.lock()
        let same = snapshot == lastNetwork && !lastNetwork.isEmpty
        lastNetwork = snapshot
        lock.unlock()
        log("NW status=\(pathStatus) wifi=\(wifi) cell=\(cellular) other=\(other) ifaces=[\(interfaces)]\(same ? " (same)" : "")")
    }

    func logRootEnvironment(top: CGFloat, originY: CGFloat, size: CGSize,
                            window: UIWindow?, statusHidden: Bool) {
        let snapshot = String(format: "top=%.1f originY=%.1f size=%.1fx%.1f windowTop=%.1f statusHidden=%@",
                              top, originY, size.width, size.height, window?.safeAreaInsets.top ?? -1,
                              statusHidden ? "1" : "0")
        lock.lock()
        let changed = snapshot != lastRootEnv
        if changed { lastRootEnv = snapshot }
        lock.unlock()
        guard changed else { return }
        log("root \(snapshot)")
    }

    private func logWindowState(_ tag: String) {
        let window = Self.keyWindow()
        guard let window else {
            log("window[\(tag)] none")
            return
        }
        let hidden = window.windowScene?.statusBarManager?.isStatusBarHidden ?? false
        let snapshot = String(format: "bounds=%.1fx%.1f safeTop=%.1f safeBottom=%.1f statusHidden=%@",
                              window.bounds.width, window.bounds.height,
                              window.safeAreaInsets.top, window.safeAreaInsets.bottom,
                              hidden ? "1" : "0")
        lock.lock()
        let changed = snapshot != lastWindowEnv
        if changed { lastWindowEnv = snapshot }
        lock.unlock()
        guard changed || tag == "launch" else { return }
        log("window[\(tag)] \(snapshot)")
    }

    private static func keyWindow() -> UIWindow? {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        let windows = scenes.flatMap { $0.windows }
        return windows.first(where: { $0.isKeyWindow }) ?? windows.first
    }

    private func sample() {
        guard UIApplication.shared.applicationState == .active else { return }
        logWindowState("sample")
        guard let window = Self.keyWindow() else { return }
        var current: [String: String] = [:]
        for scroll in Self.scrollViews(in: window) {
            guard scroll.window != nil, !scroll.isHidden, scroll.alpha > 0.01,
                  scroll.bounds.width > 1, scroll.bounds.height > 1 else { continue }
            // Skip horizontal carousels; the reported bounce is vertical.
            if scroll.contentSize.width > scroll.bounds.width + 4,
               scroll.contentSize.height <= scroll.bounds.height + 4 { continue }
            let pointer = String(describing: Unmanaged.passUnretained(scroll).toOpaque())
            let id = "\(type(of: scroll))@\(pointer)"
            let frame = scroll.convert(scroll.bounds, to: nil)
            let state = String(format: "y=%.1f h=%.1f off=%.2f adjTop=%.1f insetTop=%.1f contentH=%.1f drag=%d decel=%d track=%d",
                               frame.minY, frame.height, scroll.contentOffset.y,
                               scroll.adjustedContentInset.top, scroll.contentInset.top,
                               scroll.contentSize.height,
                               scroll.isDragging ? 1 : 0, scroll.isDecelerating ? 1 : 0, scroll.isTracking ? 1 : 0)
            current[id] = state
            if lastScroll[id] == nil {
                log("scroll init \(id) \(state)")
            } else if lastScroll[id] != state {
                log("scroll \(id) \(state)")
            }
        }
        lastScroll = current
    }

    private static func scrollViews(in view: UIView) -> [UIScrollView] {
        var out: [UIScrollView] = []
        if let scroll = view as? UIScrollView { out.append(scroll) }
        for sub in view.subviews {
            out.append(contentsOf: scrollViews(in: sub))
        }
        return out
    }
}

/// One-tap copyable diagnostic summary for bug reports (including a bounded
/// tail of the top-bounce log). Contains no credentials or tokens.
@MainActor
func fpDiagnosticReport(registry: SourceRegistry, settings: SettingsStore,
                        navigation: NavigationCoordinator, network: NetworkMonitor) -> String {
    let device = UIDevice.current
    let bounds = UIScreen.main.bounds
    let record = registry.activeRecord
    let source = registry.active
    let caps = source?.capabilities.sorted().joined(separator: ",") ?? "—"
    let connected = network.isConnected ? (network.isWiFi ? "wifi" : "cellular/other") : "offline"
    let log = BounceDiagnostics.shared.readTail(maxLines: 140)
    let tail = log.tail
    let version = "\(AppInfo.version) (\(AppInfo.build))"
    let deviceText = "\(device.model) · \(device.systemName) \(device.systemVersion)"
    let screenText = "\(Int(bounds.width))x\(Int(bounds.height)) @\(Int(UIScreen.main.scale))x"
    let sourceName = record?.name ?? "—"
    let sourceId = record?.id ?? "—"
    let sourceKind = record.map { String(describing: $0.kind) } ?? "—"
    let packageVersion = record?.packageVersion ?? "—"
    let enabled = record?.enabled ?? false
    let protocolText = source?.manifest?.protocolVersion ?? "—"
    let networkText = "\(connected) · connected=\(network.isConnected) · gen=\(network.generation)"
    let dataSaver = settings.dataSaverActive(isWiFi: network.isWiFi)
    let settingsText = "quality=\(settings.settings.defaultQuality) preload=\(settings.settings.preload) count=\(settings.settings.preloadCount) dataSaver=\(dataSaver) theme=\(settings.settings.themeMode)"
    let logHeader = "--- top bounce log (last \(log.shown) of \(log.total) lines) ---"
    return """
    FreePlayer Mini iOS diagnostics
    version: \(version)
    device: \(deviceText)
    screen: \(screenText)
    tab: \(navigation.tabSelection.selected.rawValue)
    source: \(sourceName) [\(sourceId)]
    sourceKind: \(sourceKind) · version \(packageVersion) · enabled \(enabled)
    protocol: \(protocolText) · caps: \(caps)
    layout: \(BounceDiagnostics.layoutMarker) · root: \(BounceDiagnostics.shared.rootSnapshot())
    network: \(networkText)
    settings: \(settingsText)
    \(logHeader)
    \(tail)
    """
}

/// Copies the diagnostic report to the general pasteboard and verifies the
/// write; retries through setValue and falls back to the raw text API.
@MainActor
func fpCopyDiagnosticReport(registry: SourceRegistry, settings: SettingsStore,
                            navigation: NavigationCoordinator, network: NetworkMonitor) -> Bool {
    let text = fpDiagnosticReport(registry: registry, settings: settings,
                                  navigation: navigation, network: network)
    guard !text.isEmpty else { return false }
    let pasteboard = UIPasteboard.general
    pasteboard.string = text
    if pasteboard.string == text { return true }
    pasteboard.setValue(text, forPasteboardType: "public.utf8-plain-text")
    if pasteboard.string == text || pasteboard.hasStrings { return true }
    return false
}

/// Invisible probe that reports RootView's top safe-area/layout changes.
struct BounceLayoutProbe: View {
    var body: some View {
        GeometryReader { geo in
            Color.clear
                .onAppear { report(top: geo.safeAreaInsets.top, size: geo.size, originY: geo.frame(in: .global).minY) }
                .onChange(of: geo.safeAreaInsets.top) { _ in
                    report(top: geo.safeAreaInsets.top, size: geo.size, originY: geo.frame(in: .global).minY)
                }
                .onChange(of: geo.size) { size in
                    report(top: geo.safeAreaInsets.top, size: size, originY: geo.frame(in: .global).minY)
                }
                .onChange(of: geo.frame(in: .global).minY) { y in
                    report(top: geo.safeAreaInsets.top, size: geo.size, originY: y)
                }
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }

    private func report(top: CGFloat, size: CGSize, originY: CGFloat) {
        let window = UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .flatMap { $0.windows }
            .first(where: { $0.isKeyWindow })
        let hidden = window?.windowScene?.statusBarManager?.isStatusBarHidden ?? false
        BounceDiagnostics.shared.logRootEnvironment(
            top: top, originY: originY, size: size, window: window, statusHidden: hidden
        )
    }
}

import Foundation
import AVFoundation
import AVKit
import SwiftUI
import UIKit

private extension PlayRequest {
    func withTranscode() -> PlayRequest {
        var copy = self
        copy.transcode = true
        return copy
    }
}

struct PlaybackRequest: Identifiable {
    let id = UUID()
    var sourceId: String
    var itemId: String
    var title: String
    var cover: String
    var episodeId: String = ""
    var startPositionMs: Int64 = 0
    var knownEpisodes: [Episode]? = nil
    var originIsFeed: Bool = false
    var episodeCount: Int = 0
    var knownEpisodeCursor: String = ""
    var albumId: String = ""
    var contentType: String = ""
    var offlineItem: DownloadItem? = nil
}

/// Resolves card -> episode -> plan with in-flight de-duplication and a five
/// minute cache, mirroring the Android PlaybackResolver.
actor PlaybackResolver {
    struct Resolved {
        var plan: MediaPlan
        var stream: Stream
        var at: TimeInterval
    }

    private static let cacheTTL: TimeInterval = 300

    private let source: any SourceAdapter
    private let sourceId: String
    private let quality: String
    private var cache: [String: Resolved] = [:]
    private var inflight: [String: Task<Resolved, Error>] = [:]
    private var tokens: [String: UUID] = [:]

    init(source: any SourceAdapter, sourceId: String, quality: String) {
        self.source = source
        self.sourceId = sourceId
        self.quality = quality
    }

    func resolve(itemId: String, episodeId: String, maxHeight: Int, preview: Bool,
                 refresh: Bool = false, contentType: String = "") async throws -> Resolved {
        let key = "\(sourceId)|\(itemId)|\(episodeId)|\(maxHeight)|\(contentType)|\(preview ? "preview" : "full")"
        if !refresh, let cached = cache[key],
           Date().timeIntervalSince1970 - cached.at < Self.cacheTTL {
            return cached
        }
        if refresh {
            // Never serve a previously resolved signed stream after an error.
            cache.removeValue(forKey: key)
            tokens.removeValue(forKey: key)
            inflight.removeValue(forKey: key)?.cancel()
        }
        if let task = inflight[key] {
            return try await task.value
        }
        let token = UUID()
        tokens[key] = token
        let task = Task { try await self.fetch(itemId: itemId, episodeId: episodeId,
                                                maxHeight: maxHeight, preview: preview,
                                                contentType: contentType) }
        inflight[key] = task
        do {
            let value = try await task.value
            if tokens[key] == token {
                inflight.removeValue(forKey: key)
                tokens.removeValue(forKey: key)
                store(value, for: key)
            }
            return value
        } catch {
            if tokens[key] == token {
                inflight.removeValue(forKey: key)
                tokens.removeValue(forKey: key)
            }
            throw error
        }
    }

    private func fetch(itemId: String, episodeId: String, maxHeight: Int, preview: Bool,
                       contentType: String = "") async throws -> Resolved {
        var targetEpisode = episodeId
        if targetEpisode.isEmpty, source.supports(Cap.episodes) {
            let page = try await source.episodes(id: itemId, cursor: "")
            guard let first = page.episodes.first else {
                throw SourceError("没有可播放的剧集", kind: .business)
            }
            targetEpisode = first.id
        }
        let request = PlayRequest(
            itemId: itemId, episodeId: targetEpisode, quality: quality,
            maxHeight: maxHeight, prewarm: false, transcode: false,
            skipWarm: false, preview: preview, contentType: contentType
        )
        var plan = try await source.play(request: request)
        var options = try Self.playableStreams(in: plan)
        if options.isEmpty, request.preview {
            // V2 previews may return only a codec AVPlayer cannot decode (for
            // example VVC) while the full play operation retries a decodable
            // rendition. Re-resolve once without preview before giving up.
            var full = request
            full.preview = false
            do {
                let fullPlan = try await source.play(request: full)
                let fullOptions = try Self.playableStreams(in: fullPlan)
                if !fullOptions.isEmpty {
                    plan = fullPlan
                    options = fullOptions
                }
            } catch let error as SourceError where error.isPlaybackAccessDenied {
                throw error
            } catch {
                try Task.checkCancellation()
            }
        }
        if options.isEmpty {
            // Use the existing compatibility path only for media AVPlayer cannot use,
            // never to get another URL after an authorization refusal.
            do {
                let remux = try await source.play(request: request.withTranscode())
                options = try Self.playableStreams(in: remux)
                plan = remux
            } catch let error as SourceError where error.isPlaybackAccessDenied {
                throw error
            } catch {
                try Task.checkCancellation()
            }
        }
        try Task.checkCancellation()
        let within = maxHeight > 0
            ? options.filter { $0.effectiveHeight == 0 || $0.effectiveHeight <= maxHeight }
            : options
        let pool = within.isEmpty ? options : within
        let preferred = quality.trimmingCharacters(in: .whitespacesAndNewlines)
        let requested = pool.first { stream in
            !preferred.isEmpty && preferred.lowercased() != "auto" && preferred.lowercased() != "highest"
                && stream.quality.trimmingCharacters(in: .whitespacesAndNewlines).caseInsensitiveCompare(preferred) == .orderedSame
                && (source.account.loggedIn || !stream.extraBool("need_login"))
        }
        // Some V1 catalogs (for example Jiguang) expose the free 480p rendition
        // while marking 720/1080 as need_login without offering an auth
        // capability. Auto/highest should pick the highest usable rendition
        // instead of failing on a level the guest cannot authenticate.
        let unlocked = pool.filter { !$0.extraBool("need_login") }
        let automaticPool = source.account.loggedIn || unlocked.isEmpty ? pool : unlocked
        guard let stream = requested ?? automaticPool.max(by: { $0.effectiveHeight < $1.effectiveHeight }) else {
            throw SourceError("当前线路没有 iOS 可播放的地址，请重试", kind: .business)
        }
        plan.streams = options
        if plan.episodeId.isEmpty { plan.episodeId = targetEpisode }
        return Resolved(plan: plan, stream: stream, at: Date().timeIntervalSince1970)
    }

    private static func playableStreams(in plan: MediaPlan) throws -> [Stream] {
        try plan.extra?.checkPlaybackAccess()
        var seen = Set<String>()
        let candidates: [Stream] = plan.streams.compactMap { stream in
            let path = stream.url.trimmingCharacters(in: .whitespacesAndNewlines)
            let codec = stream.codec.lowercased().replacingOccurrences(of: ".", with: "")
            let rebuild = stream.extraString("rebuild").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            let isVVC = codec.contains("vvc") || codec.contains("h266")
                || codec.contains("vvi1") || codec.contains("vvc1") || codec.contains("bytevc2")
            guard path.utf8.count <= 4096,
                  !isVVC || rebuild == "h264", let url = URL(string: path),
                  let host = url.host, !host.isEmpty, url.user == nil, url.password == nil,
                  ["http", "https"].contains(url.scheme?.lowercased() ?? ""),
                  seen.insert(path).inserted else { return nil }
            let container = stream.container.lowercased()
            let mime = stream.mimeType.lowercased()
            let isHLS = container == "hls" || mime.contains("mpegurl")
                || url.pathExtension.lowercased() == "m3u8"
            let decryption = stream.decryption ?? plan.decryption
            if decryption.required {
                let key = decryption.keyHex.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !isHLS,
                      decryption.location.lowercased() == "client",
                      decryption.algorithm.lowercased() == "cenc-aes-ctr",
                      key.range(of: #"\A[0-9a-fA-F]{32}\z"#, options: .regularExpression) != nil else {
                    return nil
                }
            }
            var candidate = stream
            candidate.url = path
            return candidate
        }
        return candidates
    }

    func clear() {
        cache.removeAll()
        tokens.removeAll()
        inflight.values.forEach { $0.cancel() }
        inflight.removeAll()
    }

    /// Plans carry stream lists and are only useful for five minutes; keep the
    /// cache bounded so swiping through a long feed does not grow memory forever.
    private func store(_ value: Resolved, for key: String) {
        cache[key] = value
        guard cache.count > 24 else { return }
        let now = Date().timeIntervalSince1970
        let expired = cache.filter { now - $0.value.at >= Self.cacheTTL }.map(\.key)
        for old in expired { cache.removeValue(forKey: old) }
        while cache.count > 24 {
            guard let oldest = cache.min(by: { $0.value.at < $1.value.at })?.key else { break }
            cache.removeValue(forKey: oldest)
        }
    }
}

private final class BackgroundTaskBox {
    private let lock = NSLock()
    private var raw: UIBackgroundTaskIdentifier = .invalid

    func set(_ identifier: UIBackgroundTaskIdentifier) {
        lock.lock()
        raw = identifier
        lock.unlock()
    }

    func take() -> UIBackgroundTaskIdentifier {
        lock.lock()
        defer { lock.unlock() }
        let identifier = raw
        raw = .invalid
        return identifier
    }
}

/// One short background assertion for a history/settings write that may still be
/// in flight when the scene moves to the background. Expiration ends cleanly.
final class BackgroundTaskToken {
    private let box: BackgroundTaskBox

    init(name: String) {
        let box = BackgroundTaskBox()
        self.box = box
        let app = UIApplication.shared
        let identifier = app.beginBackgroundTask(withName: name) {
            let active = box.take()
            if active != .invalid { app.endBackgroundTask(active) }
        }
        box.set(identifier)
    }

    func end() {
        let identifier = box.take()
        if identifier != .invalid { UIApplication.shared.endBackgroundTask(identifier) }
    }
}

@MainActor
enum PlaybackEngine {
    private static var audioOwners = Set<String>()
    private static var idleTimerOwners = Set<String>()
    private static let audioLock = NSLock()
    private static let audioQueue = DispatchQueue(label: "cn.freeplayer.mini.audio.session", qos: .userInitiated)
    private static var audioGeneration = 0

    static var isPictureInPictureSupported: Bool {
        AVPictureInPictureController.isPictureInPictureSupported()
    }

    /// Picture in Picture and lock-screen playback require the Audio background
    /// mode. Only expose the controls when the running build declares it.
    static var isPictureInPictureConfigured: Bool {
        guard isPictureInPictureSupported else { return false }
        let modes = Bundle.main.object(forInfoDictionaryKey: "UIBackgroundModes") as? [String] ?? []
        return modes.contains("audio")
    }

    static func activateAudioSession(owner: String) {
        audioOwners.insert(owner)
        audioLock.lock()
        audioGeneration &+= 1
        audioLock.unlock()
        let session = AVAudioSession.sharedInstance()
        try? session.setCategory(.playback, mode: .moviePlayback,
                                 options: [.allowAirPlay, .allowBluetoothA2DP])
        try? session.setActive(true)
    }

    static func deactivateAudioSession(owner: String) {
        audioOwners.remove(owner)
        guard audioOwners.isEmpty else { return }
        audioLock.lock()
        audioGeneration &+= 1
        let generation = audioGeneration
        audioLock.unlock()
        // setActive(false) can block the main thread for a noticeable time on
        // pause. Run it off-main and skip if another owner activated meanwhile,
        // so the feed pause icon appears on the very next frame.
        audioQueue.async {
            audioLock.lock()
            let current = audioGeneration
            audioLock.unlock()
            guard current == generation else { return }
            let session = AVAudioSession.sharedInstance()
            try? session.setActive(false, options: .notifyOthersOnDeactivation)
            // A quick pause -> play tap while setActive(false) was in flight
            // bumped the generation; restore the session for the new owner.
            audioLock.lock()
            let after = audioGeneration
            audioLock.unlock()
            if after != generation {
                try? session.setCategory(.playback, mode: .moviePlayback,
                                         options: [.allowAirPlay, .allowBluetoothA2DP])
                try? session.setActive(true)
            }
        }
    }

    static func holdIdleTimer(_ owner: String) {
        idleTimerOwners.insert(owner)
        UIApplication.shared.isIdleTimerDisabled = true
    }

    static func releaseIdleTimer(_ owner: String) {
        idleTimerOwners.remove(owner)
        UIApplication.shared.isIdleTimerDisabled = !idleTimerOwners.isEmpty
    }

    static func beginBackgroundTaskIfNeeded(name: String) -> BackgroundTaskToken? {
        guard UIApplication.shared.applicationState != .active else { return nil }
        return BackgroundTaskToken(name: name)
    }

    static func makeItem(url: URL, preview: Bool) -> AVPlayerItem {
        let asset = AVURLAsset(url: url)
        let item = AVPlayerItem(asset: asset)
        configure(item, preview: preview)
        return item
    }

    /// Builds a player item that honours V2 media headers, clear HLS and
    /// client-side CENC MP4 streams.
    static func makeItem(stream: Stream, plan: MediaPlan?, preview: Bool,
                         forceHLSResource: Bool = false) -> AVPlayerItem {
        if stream.extraString("offline") == "1" {
            return makeItem(offlinePath: stream.extraString("offline_path"),
                            container: stream.extraString("offline_container"))
        }
        let raw = stream.url.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let url = URL(string: raw), let scheme = url.scheme?.lowercased(),
              scheme == "http" || scheme == "https" else {
            return makeItem(url: URL(string: "about:blank")!, preview: preview)
        }
        var headers = MediaRequestPolicy.shared.headers(for: url)
        if let planHeaders = plan?.mediaHeaders {
            for (key, value) in planHeaders { headers[key] = value }
        }
        let decryption = stream.decryption ?? plan?.decryption ?? .none
        let container = stream.container.lowercased()
        let mime = stream.mimeType.lowercased()
        let isHLS = container == "hls" || mime.contains("mpegurl")
            || url.pathExtension.lowercased() == "m3u8"
        if decryption.required, !isHLS,
           decryption.location.lowercased() == "client",
           decryption.algorithm.lowercased() == "cenc-aes-ctr" {
            let resource = CencPlaybackResource(
                remoteURL: url, keyHex: decryption.keyHex, headers: headers,
                expires: plan?.expiresAt ?? ""
            )
            var components = URLComponents(url: url, resolvingAgainstBaseURL: false)
            components?.scheme = "fp-cenc"
            let customURL = components?.url ?? url
            let asset = AVURLAsset(url: customURL, options: [
                "AVURLAssetOutOfBandMIMETypeKey": "video/mp4",
                "AVURLAssetHTTPHeaderFieldsKey": headers,
            ])
            asset.resourceLoader.setDelegate(resource, queue: resource.queue)
            let item = AVPlayerItem(asset: asset)
            CencResourceRegistry.retain(resource, for: item)
            configure(item, preview: preview)
            return item
        }
        // Prefer AVPlayer's native HLS loader with asset header fields: it
        // streams variants/segments like the MyDouyin iOS client and avoids
        // buffering whole segments. If that ever fails on a headed stream, the
        // player retries the same stream through the custom resource loader.
        // Preview feed items cannot retry through PlayerScreen's fallback, so
        // headed HLS previews use the resource loader directly; full-screen
        // playback prefers native HLS and falls back on failure.
        if isHLS, (forceHLSResource || preview), !headers.isEmpty,
           let customURL = HLSHeaderResource.customURL(for: url) {
            let resource = HLSHeaderResource(headers: headers, expires: plan?.expiresAt ?? "")
            let asset = AVURLAsset(url: customURL, options: [
                "AVURLAssetOutOfBandMIMETypeKey": "application/vnd.apple.mpegurl",
                "AVURLAssetHTTPHeaderFieldsKey": headers,
            ])
            asset.resourceLoader.setDelegate(resource, queue: resource.queue)
            let item = AVPlayerItem(asset: asset)
            HLSHeaderResourceRegistry.retain(resource, for: item)
            configure(item, preview: preview)
            return item
        }
        var options: [String: Any] = [
            "AVURLAssetOutOfBandMIMETypeKey": isHLS ? "application/vnd.apple.mpegurl"
                : (mime.isEmpty ? "video/mp4" : mime),
        ]
        if !headers.isEmpty {
            options["AVURLAssetHTTPHeaderFieldsKey"] = headers
        }
        let asset = AVURLAsset(url: url, options: options)
        let item = AVPlayerItem(asset: asset)
        configure(item, preview: preview)
        return item
    }

    static func makeItem(offlinePath: String, container: String) -> AVPlayerItem {
        let url = URL(fileURLWithPath: offlinePath)
        if container.lowercased() == "hls" {
            let resource = OfflineHLSResource(directory: url.deletingLastPathComponent())
            var components = URLComponents()
            components.scheme = "fp-offline"
            components.host = "local"
            components.path = "/" + url.lastPathComponent
            let asset = AVURLAsset(url: components.url ?? url)
            asset.resourceLoader.setDelegate(resource, queue: resource.queue)
            let item = AVPlayerItem(asset: asset)
            OfflineHLSResourceRegistry.retain(resource, for: item)
            configure(item, preview: false)
            return item
        }
        let asset = AVURLAsset(url: url)
        let item = AVPlayerItem(asset: asset)
        configure(item, preview: false)
        return item
    }

    /// Prefer the highest rendition for auto/highest instead of leaving
    /// AVFoundation's adaptive HLS heuristic free to start at a low variant.
    static func applyPreferredResolution(to item: AVPlayerItem, quality: String) {
        let height = AppSettings.qualityHeight(quality) ?? 0
        if height > 0 {
            // A square bound accepts both landscape and portrait renditions
            // whose short side is at most |height| (1080x1920, 1920x1080).
            let bound = CGFloat(height) * 2
            item.preferredMaximumResolution = CGSize(width: bound, height: bound)
        } else {
            item.preferredMaximumResolution = CGSize(width: 4320, height: 4320)
        }
    }

    private static func configure(_ item: AVPlayerItem, preview: Bool) {
        item.preferredForwardBufferDuration = preview ? 6 : 15
        if #available(iOS 14.0, *) {
            // Wait for the preferred (highest) variant instead of visibly
            // starting low and switching up after playback begins.
            item.startsOnFirstEligibleVariant = false
        }
    }
}

/// Invisible, clear-background AVPlayerLayer used behind SwiftUI chrome. The
/// layer renders nothing until the first frame is available, so the backdrop
/// stays visible and there is never a black flash.
struct PlayerLayerView: UIViewRepresentable {
    let player: AVPlayer?
    var gravity: AVLayerVideoGravity = .resizeAspect
    var onLayer: ((AVPlayerLayer?) -> Void)? = nil
    var onDisplay: ((AVPlayerItem?) -> Void)? = nil

    func makeUIView(context: Context) -> PlayerHostView {
        let view = PlayerHostView()
        view.videoGravity = gravity
        view.onLayerChanged = onLayer
        return view
    }

    func updateUIView(_ uiView: PlayerHostView, context: Context) {
        uiView.videoGravity = gravity
        uiView.onLayerChanged = onLayer
        uiView.bind(player, onDisplay: onDisplay)
    }

    static func dismantleUIView(_ uiView: PlayerHostView, coordinator: ()) {
        uiView.onLayerChanged?(nil)
        uiView.bind(nil, onDisplay: nil)
        uiView.onLayerChanged = nil
    }

    /// Two-layer host: when the episode player is replaced, the old
    /// AVPlayerLayer stays underneath until the new player's first frame is
    /// actually ready. The old last frame therefore remains on screen during
    /// resolution/buffering instead of flashing black.
    final class PlayerHostView: UIView {
        override class var layerClass: AnyClass { CALayer.self }
        var videoGravity: AVLayerVideoGravity = .resizeAspect {
            didSet { applyGravity() }
        }
        var onLayerChanged: ((AVPlayerLayer?) -> Void)?
        private var activeLayer: AVPlayerLayer?
        private var previousLayer: AVPlayerLayer?
        private var readiness: NSKeyValueObservation?
        private weak var boundPlayer: AVPlayer?
        private weak var boundItem: AVPlayerItem?
        private var displayCallback: ((AVPlayerItem?) -> Void)?

        override init(frame: CGRect) {
            super.init(frame: frame)
            backgroundColor = .clear
            isOpaque = false
            layer.masksToBounds = true
        }

        required init?(coder: NSCoder) {
            fatalError("init(coder:) has not been implemented")
        }

        override func layoutSubviews() {
            super.layoutSubviews()
            CATransaction.begin()
            CATransaction.setDisableActions(true)
            previousLayer?.frame = bounds
            activeLayer?.frame = bounds
            CATransaction.commit()
        }

        override func didMoveToWindow() {
            super.didMoveToWindow()
            onLayerChanged?(window == nil ? nil : activeLayer)
        }

        private func applyGravity() {
            activeLayer?.videoGravity = videoGravity
            previousLayer?.videoGravity = videoGravity
        }

        func bind(_ player: AVPlayer?, onDisplay: ((AVPlayerItem?) -> Void)?) {
            displayCallback = onDisplay
            let item = player?.currentItem
            if boundPlayer === player, boundItem === item { return }
            let playerChanged = boundPlayer !== player
            readiness?.invalidate()
            readiness = nil
            boundPlayer = player
            boundItem = item

            guard let player else {
                clearLayers()
                onLayerChanged?(nil)
                return
            }

            if playerChanged {
                // Retain only a visible old frame; a failed/empty layer is discarded.
                if let old = activeLayer {
                    if old.opacity > 0.5, old.player?.currentItem != nil {
                        old.removeFromSuperlayer()
                        old.frame = bounds
                        old.zPosition = 0
                        old.videoGravity = videoGravity
                        layer.insertSublayer(old, at: 0)
                        previousLayer?.removeFromSuperlayer()
                        previousLayer = old
                    } else {
                        old.removeFromSuperlayer()
                    }
                }
                let next = AVPlayerLayer()
                next.player = player
                next.videoGravity = videoGravity
                next.backgroundColor = UIColor.clear.cgColor
                next.frame = bounds
                next.zPosition = 1
                next.opacity = 0
                layer.addSublayer(next)
                activeLayer = next
                onLayerChanged?(window == nil ? nil : next)
            } else if let active = activeLayer {
                active.player = player
            }

            guard let active = activeLayer, let item else { return }
            readiness = active.observe(\.isReadyForDisplay, options: [.initial, .new]) { [weak self, weak item, weak active] _, _ in
                Task { @MainActor in
                    guard let self, let item, let active, self.boundItem === item,
                          self.activeLayer === active,
                          active.player?.currentItem === item, active.isReadyForDisplay else { return }
                    active.opacity = 1
                    self.previousLayer?.removeFromSuperlayer()
                    self.previousLayer = nil
                    self.displayCallback?(item)
                }
            }
        }

        private func clearLayers() {
            readiness?.invalidate()
            readiness = nil
            activeLayer?.removeFromSuperlayer()
            previousLayer?.removeFromSuperlayer()
            activeLayer = nil
            previousLayer = nil
        }
    }
}

/// Keep brief handoffs silent; cancellation removes the pending indicator on fast swipes.
struct PlaybackWait: View {
    let text: String
    @State private var visible = false

    var body: some View {
        ZStack {
            if visible {
                HStack(spacing: FpSpacing.x2) {
                    ProgressView().tint(.white).accessibilityHidden(true)
                    Text(text).fpFont(.micro).foregroundStyle(.white)
                }
                .fpMediaShadow()
                .accessibilityElement(children: .combine)
                .accessibilityLabel(text)
            }
        }
        .frame(minHeight: 34).allowsHitTesting(false)
        .task {
            visible = false
            do { try await Task.sleep(nanoseconds: 350_000_000) } catch { return }
            if !Task.isCancelled { visible = true }
        }
    }
}

enum FeedSlotState: Equatable {
    case idle
    case resolving
    case buffering
    case ready
    case error(String)

    var isLoading: Bool { self == .resolving || self == .buffering }
}

/// Keeps at most three AVPlayers for the short-drama feed: current, next and
/// next+1. Plans resolve ahead on a background actor; a prepared slot is
/// promoted by unmuting and playing, never by recreating a decoder.
@MainActor
final class FeedProgressModel: ObservableObject {
    @Published private(set) var value: Double = 0

    func update(_ next: Double) {
        let clamped = min(1, max(0, next))
        if value != clamped { value = clamped }
    }

    func reset() {
        if value != 0 { value = 0 }
    }
}

@MainActor
final class FeedPlayerPool: ObservableObject {
    @Published private(set) var states: [Int: FeedSlotState] = [:]
    @Published private(set) var orientations: [Int: Bool] = [:]
    let progressModel = FeedProgressModel()
    @Published private(set) var durations: [Int: Double] = [:]

    private var allowPreload: Bool
    @Published private(set) var isPlaying = false
    private var wantsPlayback = false
    private var boosting = false
    private var speedLocked = false
    private var playbackRate: Float { (boosting || speedLocked) ? 2 : defaultSpeed }

    private var defaultSpeed: Float
    private var resolver: PlaybackResolver?
    private var sourceId = ""
    private var preferredQuality = ""
    private var items: [Item] = []
    private var current = -1
    private var muted = false
    private var audioBoostDb = 0
    private var windowSize = 3
    private var released = false
    private var suspendedForInactive = false

    private var players: [Int: AVPlayer] = [:]
    private var plans: [Int: PlaybackResolver.Resolved] = [:]
    private var observers: [Int: [NSKeyValueObservation]] = [:]
    private var notifications: [Int: [NSObjectProtocol]] = [:]
    private var timeObservers: [Int: Any] = [:]
    private var tasks: [Int: Task<Void, Never>] = [:]
    private var resolutionTokens: [Int: UUID] = [:]
    private var prerolling: Set<Int> = []
    private var pendingSeeks: [Int: Double] = [:]
    private var seeksInFlight = Set<Int>()
    private var recoveryAttempts: [Int: Int] = [:]

    init(allowPreload: Bool, preloadCount: Int, defaultSpeed: Double, muted: Bool) {
        self.allowPreload = allowPreload
        self.defaultSpeed = Float(defaultSpeed)
        self.muted = muted
        self.windowSize = min(3, max(1, preloadCount + 1))
    }

    func setup(allowPreload: Bool, preloadCount: Int, defaultSpeed: Double, muted: Bool) {
        self.allowPreload = allowPreload
        self.defaultSpeed = Float(defaultSpeed)
        self.windowSize = min(3, max(1, preloadCount + 1))
        setMuted(muted)
    }

    func configure(source: any SourceAdapter, sourceId: String, quality: String) {
        let changedSource = resolver != nil && self.sourceId != sourceId
        if let resolver { Task { await resolver.clear() } }
        resolver = PlaybackResolver(source: source, sourceId: sourceId, quality: quality)
        self.sourceId = sourceId
        preferredQuality = quality
        if changedSource { releaseAll() }
        released = false
    }

    func updatePreferences(source: any SourceAdapter, quality: String, speed: Double) {
        defaultSpeed = Float(speed)
        if isPlaying && !boosting && !speedLocked && players[current]?.rate != defaultSpeed {
            players[current]?.rate = defaultSpeed
        }
        guard preferredQuality != quality else { return }
        let activeIndex = current
        configure(source: source, sourceId: source.record.id, quality: quality)
        // Do not interrupt a running preview. A resolving current slot and all standbys may be restarted.
        let stale = Set(players.keys).union(tasks.keys).union(states.keys).union(plans.keys)
        for index in stale where index != activeIndex || players[index] == nil {
            let seek = pendingSeeks[index]
            recoveryAttempts.removeValue(forKey: index)
            release(index)
            pendingSeeks[index] = seek
        }
        if activeIndex >= 0 { onSelected(activeIndex) }
    }

    /// Network handover invalidates IP-bound media URLs: clear cached plans,
    /// keep the current card and progress, and resolve fresh URLs.
    func networkChanged() {
        guard !released, let resolver else { return }
        Task { [weak self] in
            await resolver.clear()
            guard let self, !Task.isCancelled, !self.released else { return }
            // The user may have swiped or refreshed while the resolver was clearing;
            // keep the live slot and its position instead of the pre-await capture.
            let active = self.current
            let position = active >= 0 ? self.positionMs(at: active) : 0
            let stale = Set(self.players.keys).union(self.tasks.keys)
                .union(self.states.keys).union(self.plans.keys)
            self.recoveryAttempts.removeAll()
            self.prerolling.removeAll()
            for index in stale { self.release(index) }
            if active >= 0, self.items.indices.contains(active) {
                if position > 0 { self.pendingSeeks[active] = Double(position) / 1000 }
                self.onSelected(active)
            }
        }
    }

    func update(items: [Item], current index: Int) {
        let appendOnly = !self.items.isEmpty && items.count >= self.items.count && zip(self.items, items).allSatisfy {
            $0.0.id == $0.1.id && $0.0.extraString("vid") == $0.1.extraString("vid")
        }
        let previousId = self.current >= 0 && self.items.indices.contains(self.current)
            ? self.items[self.current].id : ""
        let previousVid = self.current >= 0 && self.items.indices.contains(self.current)
            ? self.items[self.current].extraString("vid") : ""
        let previousPosition = previousId.isEmpty ? 0 : positionMs(at: self.current)
        self.items = items
        if !appendOnly {
            releaseAll(keep: [])
            // A refresh may reorder the first page; keep the live card's
            // position when the same item/video is still selected.
            if !previousId.isEmpty, items.indices.contains(index), items[index].id == previousId,
               items[index].extraString("vid") == previousVid, previousPosition > 0 {
                pendingSeeks[index] = Double(previousPosition) / 1000
            }
        }
        onSelected(index)
    }

    func onSelected(_ index: Int) {
        guard !released, resolver != nil, index >= 0, index < items.count else { return }
        let changed = current != index
        var refreshSelected = false
        if changed {
            players[current]?.pause()
            isPlaying = false
            boosting = false
            current = index
            progressModel.reset()
            recoveryAttempts[index] = 0
            if case .error = states[index] {
                // A failed preload is retried with a fresh plan when selected.
                // Keep its last position and drop the failed player first.
                let position = positionMs(at: index)
                release(index)
                if position > 0 { pendingSeeks[index] = Double(position) / 1000 }
                refreshSelected = true
            }
        }
        current = index
        var desired = Set(index..<min(items.count, index + (allowPreload ? windowSize : 1)))
        // Keep the previous decoder only when there is unused capacity near the end.
        if allowPreload, desired.count < windowSize, players[index - 1] != nil { desired.insert(index - 1) }
        let existing = Set(players.keys).union(tasks.keys).union(states.keys).union(plans.keys)
        for stale in existing.subtracting(desired) {
            recoveryAttempts.removeValue(forKey: stale)
            release(stale)
        }
        for position in desired.sorted() {
            if players[position] != nil {
                if position == index {
                    if changed {
                        cancelPreroll(position)
                        playActive(position)
                    }
                } else {
                    players[position]?.isMuted = true
                    players[position]?.volume = 0
                }
                continue
            }
            if tasks[position] != nil { continue }
            if position != index && !allowPreload { continue }
            resolve(position, refresh: position == index && refreshSelected)
        }
        if states[index] == nil { states[index] = .resolving }
    }

    func player(at index: Int) -> AVPlayer? {
        players[index]
    }

    func state(at index: Int) -> FeedSlotState {
        states[index] ?? .idle
    }

    func isLandscapeVideo(at index: Int) -> Bool? {
        orientations[index]
    }

    func positionMs(at index: Int) -> Int64 {
        let seconds = pendingSeeks[index] ?? player(at: index)?.currentTime().seconds ?? 0
        return fpMillis(seconds)
    }

    func episodeId(at index: Int) -> String {
        plans[index]?.plan.episodeId ?? ""
    }

    func setMuted(_ value: Bool) {
        muted = value
        if let player = players[current] {
            player.isMuted = value
            player.volume = value ? 0 : 1
        }
    }

    func setAudioBoost(db: Int) {
        audioBoostDb = max(0, db)
        for player in players.values {
            if let item = player.currentItem {
                AudioBoostProcessor.apply(to: item, gainDb: audioBoostDb)
            }
        }
    }

    var isMuted: Bool { muted }

    func pause() {
        suspendedForInactive = false
        wantsPlayback = false
        boosting = false
        if isPlaying { isPlaying = false }
        players[current]?.pause()
    }

    /// Pause while another tab covers the feed without publishing `isPlaying`.
    /// The hidden feed view then does not re-evaluate its whole card tree on
    /// the same frame as the tab switch.
    func suspendForInactive() {
        suspendedForInactive = true
        wantsPlayback = false
        boosting = false
        players[current]?.pause()
    }

    func resume() {
        suspendedForInactive = false
        wantsPlayback = true
        playActive(current)
    }

    func setBoosting(_ enabled: Bool) {
        guard enabled != boosting else { return }
        boosting = enabled && wantsPlayback && isPlaying
        // A stall during the hold makes isPlaying false; still restore the rate
        // so the player does not resume at 2× after buffering fills.
        guard wantsPlayback, let player = players[current],
              player.timeControlStatus == .playing
                || player.timeControlStatus == .waitingToPlayAtSpecifiedRate else { return }
        player.rate = playbackRate
    }

    /// Long-press + vertical drag in the feed locks 2× until toggled again,
    /// matching Android FeedSpeedLock across card changes and resumes.
    func setSpeedLocked(_ locked: Bool) {
        guard speedLocked != locked else { return }
        speedLocked = locked
        guard wantsPlayback, let player = players[current],
              player.timeControlStatus == .playing
                || player.timeControlStatus == .waitingToPlayAtSpecifiedRate else { return }
        player.rate = playbackRate
    }

    private func updatePlaybackState(_ player: AVPlayer) {
        if suspendedForInactive { return }
        let playing = wantsPlayback && player.timeControlStatus == .playing &&
            player.currentItem?.status == .readyToPlay && player.currentItem?.isPlaybackBufferEmpty == false
        if isPlaying != playing { isPlaying = playing }
        if case .error = states[current] { return }
        if playing {
            if states[current] != .ready { states[current] = .ready }
        } else if wantsPlayback && (player.timeControlStatus == .waitingToPlayAtSpecifiedRate ||
                                      player.currentItem?.isPlaybackBufferEmpty == true) {
            if states[current] != .buffering { states[current] = .buffering }
        }
    }

    func seek(index: Int, to seconds: Double) {
        guard seconds > 0 else { return }
        cancelPreroll(index)
        pendingSeeks[index] = seconds
        if let player = players[index], player.currentItem?.status == .readyToPlay {
            applyPendingSeek(index, player: player)
        }
    }

    private func applyPendingSeek(_ index: Int, player: AVPlayer) {
        guard let seconds = pendingSeeks[index], seeksInFlight.insert(index).inserted else { return }
        player.seek(to: CMTime(seconds: seconds, preferredTimescale: 600),
                    toleranceBefore: .zero, toleranceAfter: .zero) { [weak self, weak player] _ in
            Task { @MainActor in
                guard let self, let player, self.players[index] === player else { return }
                self.seeksInFlight.remove(index)
                if self.pendingSeeks[index] == seconds {
                    self.pendingSeeks[index] = nil
                    if index == self.current { self.playActive(index) }
                } else {
                    self.applyPendingSeek(index, player: player)
                }
            }
        }
    }

    func failStalledPreview(at index: Int) {
        guard index == current, state(at: index) == .buffering else { return }
        if attemptFreshRecovery(index) { return }
        states[index] = .error("视频缓冲超时")
        players[index]?.pause()
        isPlaying = false
    }

    func retry(_ index: Int) {
        recoveryAttempts[index] = 0
        let position = positionMs(at: index)
        release(index)
        if position > 0 { pendingSeeks[index] = Double(position) / 1000 }
        states[index] = .resolving
        resolve(index, refresh: true)
    }

    /// Playback errors always re-resolve a fresh signed stream once instead of
    /// retrying the URL that just failed.
    private func attemptFreshRecovery(_ index: Int) -> Bool {
        guard index == current, recoveryAttempts[index, default: 0] < 1 else { return false }
        recoveryAttempts[index] = recoveryAttempts[index, default: 0] + 1
        let position = positionMs(at: index)
        release(index)
        if position > 0 { pendingSeeks[index] = Double(position) / 1000 }
        states[index] = .resolving
        resolve(index, refresh: true)
        return true
    }

    func releaseAll(keep: Set<Int> = []) {
        let stale = Set(players.keys).union(tasks.keys).union(states.keys).union(plans.keys)
        for index in stale where !keep.contains(index) {
            release(index)
        }
        if keep.isEmpty {
            tasks.values.forEach { $0.cancel() }
            tasks.removeAll()
            resolutionTokens.removeAll()
            isPlaying = false
            current = -1
            pendingSeeks.removeAll()
            states.removeAll()
            progressModel.reset()
            durations.removeAll()
            plans.removeAll()
            orientations.removeAll()
            recoveryAttempts.removeAll()
            prerolling.removeAll()
        }
    }

    /// Drop standby decoders and plans when the system reports memory pressure.
    func trimMemory() {
        guard !released else { return }
        let active = current
        let stale = Set(players.keys).union(tasks.keys).union(states.keys).union(plans.keys)
        for index in stale where index != active {
            recoveryAttempts.removeValue(forKey: index)
            release(index)
        }
        prerolling.removeAll()
        recoveryAttempts = recoveryAttempts.filter { $0.key == active }
        if active < 0 {
            states.removeAll()
            durations.removeAll()
        }
    }

    func shutdown() {
        released = true
        releaseAll(keep: [])
        if let resolver { Task { await resolver.clear() } }
        resolver = nil
        items = []
    }

    // MARK: - resolution

    private func resolve(_ index: Int, refresh: Bool = false) {
        guard let resolver, index >= 0, index < items.count else { return }
        let item = items[index]
        states[index] = .resolving
        let itemId = item.id
        let videoId = item.extraString("vid")
        // Auto and highest both resolve the best available rendition and let
        // PlaybackResolver choose the maximum height; only an explicit height
        // budget (for example 720p) caps the feed preview.
        let maxHeight = AppSettings.qualityHeight(preferredQuality) ?? 0
        let token = UUID()
        resolutionTokens[index] = token
        tasks[index] = Task { [weak self] in
            do {
                let contentType = item.extraString("content_type")
                let resolved = try await resolver.resolve(
                    itemId: itemId, episodeId: videoId, maxHeight: maxHeight, preview: true,
                    refresh: refresh, contentType: contentType
                )
                guard !Task.isCancelled else { return }
                await MainActor.run {
                    guard let self, !self.released, !Task.isCancelled else { return }
                    guard self.resolutionTokens[index] == token,
                          self.items.indices.contains(index), self.items[index].id == itemId else { return }
                    self.resolutionTokens.removeValue(forKey: index)
                    self.tasks[index] = nil
                    self.createPlayer(index: index, resolved: resolved)
                }
            } catch {
                guard !Task.isCancelled else { return }
                await MainActor.run {
                    guard let self, !Task.isCancelled else { return }
                    guard self.resolutionTokens[index] == token,
                          self.items.indices.contains(index), self.items[index].id == itemId else { return }
                    self.resolutionTokens.removeValue(forKey: index)
                    self.tasks[index] = nil
                    if let sourceError = error as? SourceError, sourceError.kind == .cancelled { return }
                    self.states[index] = .error((error as? SourceError)?.message ?? "无法获取播放地址")
                }
            }
        }
    }

    private func createPlayer(index: Int, resolved: PlaybackResolver.Resolved) {
        let pending = pendingSeeks[index]
        release(index)
        pendingSeeks[index] = pending
        plans[index] = resolved
        let stream = resolved.stream
        if stream.width > 0, stream.height > 0 {
            orientations[index] = stream.width > stream.height
        } else {
            orientations[index] = nil
        }
        guard let url = URL(string: resolved.stream.url) else {
            states[index] = .error("播放地址无效")
            return
        }
        let item = PlaybackEngine.makeItem(stream: resolved.stream, plan: resolved.plan, preview: true)
        PlaybackEngine.applyPreferredResolution(to: item, quality: preferredQuality)
        AudioBoostProcessor.apply(to: item, gainDb: audioBoostDb)
        let player = AVPlayer(playerItem: item)
        // HLS needs AVPlayer's stall-wait enabled (same rule as MyDouyin's
        // iOS playback engine); disabling it only helps progressive MP4 previews.
        let streamIsHLS = resolved.stream.container.lowercased() == "hls"
            || resolved.stream.mimeType.lowercased().contains("mpegurl")
            || URL(string: resolved.stream.url)?.pathExtension.lowercased() == "m3u8"
        player.automaticallyWaitsToMinimizeStalling = streamIsHLS
        player.isMuted = true
        player.volume = 0
        players[index] = player

        var observations: [NSKeyValueObservation] = []
        observations.append(player.observe(\.status, options: [.initial, .new]) { [weak self, weak player] _, _ in
            Task { @MainActor in
                guard let self, let player, self.players[index] === player, index != self.current,
                      player.currentItem?.status == .readyToPlay else { return }
                self.preload(index, player: player)
            }
        })
        observations.append(player.observe(\.timeControlStatus, options: [.initial, .new]) { [weak self, weak player] _, _ in
            Task { @MainActor in
                guard let self, let player, index == self.current, self.players[index] === player else { return }
                self.updatePlaybackState(player)
            }
        })
        observations.append(item.observe(\.status, options: [.initial, .new]) { [weak self, weak player] item, _ in
            Task { @MainActor in
                guard let self, let player, self.players[index] === player else { return }
                switch item.status {
                case .readyToPlay:
                    AudioBoostProcessor.apply(to: item, gainDb: self.audioBoostDb)
                    if index == self.current {
                        if !self.wantsPlayback { self.states[index] = .ready }
                        if self.pendingSeeks[index] != nil {
                            self.applyPendingSeek(index, player: player)
                        } else {
                            self.playActive(index)
                        }
                    } else {
                        self.preload(index, player: player)
                    }
                case .failed:
                    if self.attemptFreshRecovery(index) { return }
                    self.states[index] = .error(item.error?.localizedDescription ?? "当前线路播放失败")
                default:
                    break
                }
            }
        })
        observations.append(item.observe(\.isPlaybackLikelyToKeepUp, options: [.new]) { [weak self, weak player] item, _ in
            Task { @MainActor in
                guard let self, let player, self.players[index] === player else { return }
                if item.isPlaybackLikelyToKeepUp, item.status != .failed {
                    if case .error = self.states[index] { return }
                    self.states[index] = .ready
                    self.durations[index] = item.duration.seconds.isFinite ? item.duration.seconds : 0
                }
            }
        })
        observations.append(item.observe(\.isPlaybackBufferEmpty, options: [.new]) { [weak self, weak player] _, _ in
            Task { @MainActor in
                guard let self, let player, index == self.current, self.players[index] === player else { return }
                self.updatePlaybackState(player)
            }
        })
        observers[index] = observations

        var tokens: [NSObjectProtocol] = []
        tokens.append(NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime, object: item, queue: .main
        ) { [weak self, weak player] _ in
            Task { @MainActor in
                guard let self, let player, self.players[index] === player else { return }
                player.seek(to: .zero)
                if index == self.current { self.playActive(index) }
            }
        })
        tokens.append(NotificationCenter.default.addObserver(
            forName: .AVPlayerItemFailedToPlayToEndTime, object: item, queue: .main
        ) { [weak self, weak player] _ in
            Task { @MainActor in
                guard let self, let player, self.players[index] === player else { return }
                if self.attemptFreshRecovery(index) { return }
                self.states[index] = .error("当前线路播放失败")
            }
        })
        notifications[index] = tokens

        let interval = CMTime(seconds: 0.5, preferredTimescale: 600)
        let token = player.addPeriodicTimeObserver(forInterval: interval, queue: .main) { [weak self, weak player] time in
            Task { @MainActor in
                guard let self, let player, self.players[index] === player else { return }
                guard index == self.current else { return }
                self.updatePlaybackState(player)
                let seconds = time.seconds.isFinite ? max(0, time.seconds) : 0
                let duration = player.currentItem?.duration.seconds ?? 0
                if duration.isFinite && duration > 0 {
                    self.progressModel.update(seconds / duration)
                    if self.durations[index] != duration { self.durations[index] = duration }
                }
            }
        }
        timeObservers[index] = token

        states[index] = .buffering
        if index == current { playActive(index) }
    }

    private func preload(_ index: Int, player: AVPlayer) {
        guard index != current, player.status == .readyToPlay, player.rate == 0,
              pendingSeeks[index] == nil, prerolling.insert(index).inserted else { return }
        player.preroll(atRate: 1) { [weak self, weak player] finished in
            Task { @MainActor in
                guard let self, let player, self.players[index] === player,
                      self.prerolling.remove(index) != nil, index != self.current, finished else { return }
                if case .error = self.states[index] { return }
                self.states[index] = .ready
            }
        }
    }

    private func cancelPreroll(_ index: Int) {
        if prerolling.remove(index) != nil { players[index]?.cancelPendingPrerolls() }
    }

    private func playActive(_ index: Int) {
        guard wantsPlayback, pendingSeeks[index] == nil, let player = players[index] else { return }
        if case .error = states[index] { return }
        cancelPreroll(index)
        player.isMuted = muted
        player.volume = muted ? 0 : 1
        if player.rate != playbackRate || player.timeControlStatus == .paused {
            player.playImmediately(atRate: playbackRate)
        }
        updatePlaybackState(player)
    }

    private func release(_ index: Int) {
        cancelPreroll(index)
        if current == index { isPlaying = false }
        if let player = players[index] {
            player.pause()
            player.replaceCurrentItem(with: nil)
            if let token = timeObservers[index] {
                player.removeTimeObserver(token)
            }
        }
        timeObservers.removeValue(forKey: index)
        observers[index]?.forEach { $0.invalidate() }
        observers.removeValue(forKey: index)
        notifications[index]?.forEach { NotificationCenter.default.removeObserver($0) }
        notifications.removeValue(forKey: index)
        tasks[index]?.cancel()
        tasks.removeValue(forKey: index)
        resolutionTokens.removeValue(forKey: index)
        players.removeValue(forKey: index)
        plans.removeValue(forKey: index)
        orientations[index] = nil
        seeksInFlight.remove(index)
        pendingSeeks.removeValue(forKey: index)
        if current == index { progressModel.reset() }
        states[index] = nil
        durations[index] = nil
    }
}

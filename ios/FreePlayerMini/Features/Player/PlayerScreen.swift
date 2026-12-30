import SwiftUI
import AVFoundation
import Combine
import MediaPlayer
import UIKit

enum PlayerState: Equatable {
    case opening
    case ready
    case playing
    case paused
    case buffering
    case ended
    case error
}

/// High-frequency playback clock kept apart from PlayerViewModel so 0.3 s
/// position/buffer updates only invalidate the timeline, not the whole screen.
@MainActor
final class PlayerClock: ObservableObject {
    @Published fileprivate(set) var position: Double = 0
    @Published fileprivate(set) var buffered: Double = 0
}

@MainActor
final class PlayerViewModel: ObservableObject {
    let clock = PlayerClock()
    let source: any SourceAdapter
    let library: LibraryStore
    let settings: SettingsStore
    @Published private(set) var request: PlaybackRequest

    @Published private(set) var player: AVPlayer?
    private var outgoingPlayer: AVPlayer?
    @Published private(set) var item: Item {
        didSet { updateNowPlaying() }
    }
    @Published private(set) var episodes: [Episode] = []
    @Published private(set) var episodeCursor = ""
    @Published private(set) var loadingEpisodes = false
    @Published private(set) var episodesError: String?
    @Published private(set) var currentEpisode: Episode? {
        didSet { updateNowPlaying() }
    }
    @Published private(set) var plan: MediaPlan?
    @Published private(set) var streams: [Stream] = []
    @Published private(set) var selectedStream: Stream?
    @Published private(set) var state: PlayerState = .opening {
        didSet { if oldValue != state { updateNowPlaying() } }
    }
    @Published private(set) var error: String?
    var position: Double {
        get { clock.position }
        set { if clock.position != newValue { clock.position = newValue } }
    }
    @Published private(set) var duration: Double = 0 {
        didSet { if oldValue != duration { updateNowPlaying() } }
    }
    var buffered: Double {
        get { clock.buffered }
        set { if clock.buffered != newValue { clock.buffered = newValue } }
    }
    @Published private(set) var rate: Double {
        didSet { if oldValue != rate { updateNowPlaying() } }
    }
    @Published private(set) var isPlaying = false {
        didSet { if oldValue != isPlaying { updateNowPlaying() } }
    }
    @Published private(set) var isBuffering = false
    @Published private(set) var renderedSize: CGSize?
    @Published private(set) var episodeInteractions = EpisodeInteractions()
    @Published private(set) var episodeProgress: [String: EpisodeProgress] = [:]
    @Published private(set) var liking = false
    @Published private(set) var series: [Item] = []
    @Published private(set) var seriesError: String?
    @Published private(set) var loadingSeries = false
    @Published private(set) var chromeVisible = true
    @Published private(set) var danmakuLines: [DanmakuLine] = []
    @Published private(set) var danmakuNotice = ""
    @Published private(set) var subtitleCues: [SubtitleCue] = []
    @Published private(set) var subtitleLabel = ""
    @Published private(set) var sidecarSubtitleEnabled = false
    @Published private(set) var audioTrackChoices: [PlayerTrackChoice] = []
    @Published private(set) var subtitleTrackChoices: [PlayerTrackChoice] = []
    @Published private(set) var selectedAudioTrackID = ""
    @Published private(set) var selectedSubtitleTrackID = ""
    @Published private(set) var skipOverride: SeriesSkipOverride?
    var isTogetherGuest = false
    var onUserSeek: (() -> Void)?
    private var allowingTogetherControl = false
    @Published var danmakuEnabled: Bool
    var danmakuSendNeedsLogin = false
    private var networkIsWiFi = true

    private var resolver: PlaybackResolver?
    private var toast: ToastCenter?
    private var timeObserver: Any?
    private var playerObservation: NSKeyValueObservation?
    private var itemObservations: [NSKeyValueObservation] = []
    private var notifications: [NSObjectProtocol] = []
    private var audioObservers: [NSObjectProtocol] = []
    private var remoteCommandHandlers: [(command: MPRemoteCommand, token: Any)] = []
    private var historyTask: Task<Void, Never>?
    private let audioOwner = "player-\(UUID().uuidString)"
    private var pendingSeek: Double?
    private var didSetup = false
    private var sceneActive = true
    @Published private(set) var wantsPlayback = true
    private var pipActive = false
    private var backgroundAudioActive = false
    private var interruptedResume = false
    private var playbackActive: Bool { sceneActive || pipActive || backgroundAudioActive }
    private var loadRevision = 0
    private var likeRevision = 0
    private var bufferTimeout: Task<Void, Never>?
    private var rateSaveTask: Task<Void, Never>?
    private var danmakuTask: Task<Void, Never>?
    private var subtitleTask: Task<Void, Never>?
    private var audioTrackMap: [String: (AVMediaSelectionGroup, AVMediaSelectionOption)] = [:]
    private var embeddedSubtitleMap: [String: (AVMediaSelectionGroup, AVMediaSelectionOption)] = [:]
    private var sidecarSubtitleTracks: [SubtitleTrack] = []
    private var sidecarSubtitleIndex: Int?
    private var episodeListTask: Task<Void, Never>?
    private var episodeListRevision = 0
    private var visitedEpisodeCursors = Set<String>()
    private var requestedEpisodeID = ""
    private var requestedPosition = 0.0
    private var engagementTask: Task<Void, Never>?
    private var qualityTask: Task<Void, Never>?
    private var pendingQuality: (item: AVPlayerItem, preference: String)?
    private var resolverQuality = ""
    private var resumeAfterBackground = false
    private var playbackRecoveryAttempts = 0
    private var recoveryTask: Task<Void, Never>?
    private var automaticTransition = false
    private var preloadedEpisodeWindow = ""
    private var preloadTask: Task<Void, Never>?
    private var skippedOutroRevision = -1
    private var skippedSegments = Set<String>()
    private var failedStreamURLs = Set<String>()
    private var preferredAudioTrackID = ""
    private var preferredSubtitleTrackID = ""
    private var effectiveSkipEnabled: Bool {
        guard !isTogetherGuest, !source.presentsShortDramaFeed else { return false }
        return skipOverride?.enabled ?? settings.settings.skipIntroOutro
    }
    private var effectiveIntroSec: Int { skipOverride?.introSec ?? settings.settings.skipIntroSec }
    private var effectiveOutroSec: Int { skipOverride?.outroSec ?? settings.settings.skipOutroSec }

    @Published private(set) var episodeTransitionActive = false

    var isAutomaticTransition: Bool { automaticTransition }

    /// Show a pause action while playback is intended, including buffering.
    var showsPauseControl: Bool {
        wantsPlayback && state != .error && state != .ended && state != .opening
    }

    /// Effective playback speed including the temporary 2× hold boost.
    var playbackSpeed: Double { Double(temporaryRate ?? Float(rate)) }

    /// True when the user intends playback to continue (playing, buffering or
    /// opening), even if the AVPlayer is momentarily paused.
    var hasPlaybackIntent: Bool {
        didSetup && wantsPlayback && state != .error && state != .ended
    }

    @discardableResult
    func takeAutomaticTransition() -> Bool {
        let value = automaticTransition
        automaticTransition = false
        return value
    }

    func cancelAutomaticTransition() {
        automaticTransition = false
    }

    func setPictureInPictureActive(_ active: Bool) {
        guard pipActive != active else { return }
        pipActive = active
        if active {
            PlaybackEngine.activateAudioSession(owner: audioOwner)
        }
        updateNowPlaying()
    }

    /// The user closed the PiP window without restoring the inline player.
    /// Do not route this through backgroundPlay: that path treats
    /// setSceneActive(false) as "keep audio running", which left playback
    /// continuing invisibly after PiP was dismissed.
    func pauseAfterPictureInPictureClosed() {
        backgroundAudioActive = false
        resumeAfterBackground = false
        wantsPlayback = false
        temporaryRate = nil
        isBuffering = false
        bufferTimeout?.cancel()
        bufferTimeout = nil
        PlaybackEngine.deactivateAudioSession(owner: audioOwner)
        player?.pause()
        if state != .error && state != .ended && state != .opening { state = .paused }
        isPlaying = false
        saveProgress()
        persistRate()
        updateNowPlaying()
    }

    func flushProgress() {
        guard didSetup else { return }
        persistRate()
        saveProgress()
        updateNowPlaying()
    }

    func setSceneActive(_ active: Bool) {
        guard sceneActive != active else { return }
        if !active && pipActive {
            // The system PiP window owns playback while the app is backgrounded;
            // keep sceneActive so stopping PiP while backgrounded can still pause.
            resumeAfterBackground = false
            temporaryRate = nil
            saveProgress()
            persistRate()
            updateNowPlaying()
            return
        }
        sceneActive = active
        guard didSetup else {
            // The view may appear while the scene is still inactive; keep the
            // initial play intent so becoming active resumes once ready.
            if !active { resumeAfterBackground = wantsPlayback }
            return
        }
        if active {
            let wasBackgroundAudio = backgroundAudioActive
            backgroundAudioActive = false
            PlaybackEngine.activateAudioSession(owner: audioOwner)
            if resumeAfterBackground || ((wasBackgroundAudio || pipActive) && wantsPlayback) {
                resumeAfterBackground = false
                wantsPlayback = true
                if let player, state != .error, state != .opening, state != .ended,
                   player.timeControlStatus != .playing {
                    player.playImmediately(atRate: temporaryRate ?? Float(rate))
                    if let item = player.currentItem,
                       state == .buffering || item.isPlaybackBufferEmpty {
                        watchBuffering(item)
                    }
                }
            }
            updateNowPlaying()
            return
        }
        let intendsAudio = wantsPlayback && (state == .playing || state == .ready
            || state == .opening || state == .buffering)
        if settings.settings.backgroundPlay && intendsAudio {
            // Audio-only continuation while the app is backgrounded or locked.
            backgroundAudioActive = true
            resumeAfterBackground = false
            temporaryRate = nil
            if let player, player.rate != Float(rate) { player.rate = Float(rate) }
            PlaybackEngine.activateAudioSession(owner: audioOwner)
            if let item = player?.currentItem,
               state == .opening || state == .buffering || item.isPlaybackBufferEmpty {
                watchBuffering(item)
            }
            saveProgress()
            persistRate()
            updateNowPlaying()
            return
        }
        // Going to background must not erase the user's play intent: keep
        // wantsPlayback and resume at the same position on return.
        backgroundAudioActive = false
        resumeAfterBackground = wantsPlayback && state != .error && state != .ended
        temporaryRate = nil
        isBuffering = false
        bufferTimeout?.cancel()
        bufferTimeout = nil
        PlaybackEngine.deactivateAudioSession(owner: audioOwner)
        player?.pause()
        if state != .error && state != .ended && state != .opening { state = .paused }
        if state == .ended { automaticTransition = false }
        isPlaying = false
        saveProgress()
        persistRate()
        updateNowPlaying()
    }

    /// Network handover invalidates IP-bound media URLs (Jiguang etc.).
    func networkChanged() {
        guard didSetup, state != .ended else { return }
        playbackRecoveryAttempts = 0
        if let resolver { Task { await resolver.clear() } }
        guard plan != nil || state == .error || state == .opening else { return }
        let episodeId = playbackEpisodeID
        guard !episodeId.isEmpty || !source.supports(Cap.episodes) else { return }
        preloadedEpisodeWindow = ""
        preloadTask?.cancel()
        preloadTask = nil
        let resume = pendingSeek ?? (position > 0 ? position : Double(max(0, request.startPositionMs)) / 1000)
        let keepPlayback = wantsPlayback
        let episode = currentEpisode ?? matchingEpisode(episodeId)
        Task {
            await openEpisode(episode, fallbackPosition: resume, fallbackEpisodeId: episodeId,
                              refresh: true, feedHandoff: true, resumePlayback: keepPlayback)
        }
    }
    @Published private var temporaryRate: Float? {
        didSet { if oldValue != temporaryRate { updateNowPlaying() } }
    }

    init(source: any SourceAdapter, library: LibraryStore, settings: SettingsStore,
         request: PlaybackRequest) {
        self.source = source
        self.library = library
        self.settings = settings
        self.request = request
        self.item = Item.minimal(id: request.itemId, title: request.title, cover: request.cover)
        self.rate = SeriesSpeedStore.load(
            sourceId: request.offlineItem?.sourceId ?? source.record.id,
            itemId: request.itemId
        ) ?? settings.settings.defaultSpeed
        self.danmakuEnabled = settings.settings.danmakuEnabled && source.supports(Cap.danmaku)
    }

    func setNetworkWiFi(_ wifi: Bool) {
        networkIsWiFi = wifi
    }

    private var dataSaverActive: Bool {
        settings.dataSaverActive(isWiFi: networkIsWiFi)
    }

    private func nextEpisodeTarget() -> Episode? {
        Episode.next(
            in: episodes,
            currentId: currentEpisode?.id ?? playbackEpisodeID,
            currentIndex: currentEpisode?.index ?? episodeIndex,
            planNextId: plan?.nextEpisodeId ?? ""
        )
    }

    private var effectiveSourceId: String {
        request.offlineItem?.sourceId ?? source.record.id
    }

    var title: String { item.title.isEmpty ? request.title : item.title }
    var episodeIndex: Int { currentEpisode?.index ?? 0 }
    var canGoNext: Bool {
        nextEpisodeTarget() != nil || !episodeCursor.isEmpty
    }
    var canGoPrevious: Bool {
        Episode.previous(in: episodes, currentId: currentEpisode?.id ?? playbackEpisodeID,
                         currentIndex: currentEpisode?.index ?? episodeIndex) != nil
    }
    var canChangeQuality: Bool { Set(streams.map(\.url)).count > 1 }
    var playbackEpisodeID: String {
        if let id = plan?.episodeId, !id.isEmpty { return id }
        return currentEpisode?.id ?? requestedEpisodeID
    }

    var episodeReference: EpisodeReference? {
        guard plan != nil, !item.id.isEmpty, request.offlineItem == nil else { return nil }
        let id = playbackEpisodeID
        guard !id.isEmpty || !source.supports(Cap.episodes) else { return nil }
        return EpisodeReference(itemId: item.id, episodeId: id)
    }

    /// Per-episode done/progress state, keyed by resolved episode id with the
    /// same nid/vid aliases used when matching episodes.
    func episodeState(for episode: Episode) -> EpisodeProgress? {
        if let row = episodeProgress[episode.id] { return row }
        for alias in [episode.extraString("nid"), episode.extraString("vid")] where !alias.isEmpty {
            if let row = episodeProgress[alias] { return row }
        }
        return nil
    }

    func isEpisodeWatched(_ episode: Episode) -> Bool {
        episodeState(for: episode)?.done == true
    }

    func episodeResumeFraction(_ episode: Episode) -> Double {
        guard let state = episodeState(for: episode) else { return 0 }
        return state.progress > 0 && state.progress < 0.98 ? state.progress : 0
    }

    private func savedProgress(for ids: [String]) -> EpisodeProgress? {
        for id in ids where !id.isEmpty {
            if let row = episodeProgress[id] { return row }
            if let alias = matchingEpisode(id)?.id, let row = episodeProgress[alias] { return row }
        }
        return nil
    }

    private func loadProgressCache() async {
        guard let rows = try? await library.episodeProgress(sourceId: effectiveSourceId, itemId: request.itemId) else { return }
        var map = episodeProgress
        for row in rows where !row.episodeId.isEmpty {
            if let existing = map[row.episodeId], existing.updatedAt > row.updatedAt { continue }
            map[row.episodeId] = row
        }
        episodeProgress = map
    }

    var renderedResolution: String {
        guard let renderedSize else { return "" }
        let width = Int(renderedSize.width.rounded())
        let height = Int(renderedSize.height.rounded())
        let canonical = Stream.canonicalHeight(width: width, height: height)
        guard canonical > 0 else { return "" }
        return "\(canonical)P"
    }

    /// Player chrome shows the selected stream's standard label (1080P/720P)
    /// instead of an adaptive HLS rendition's transient 360P/800P size.
    var qualityLabel: String {
        if let stream = selectedStream {
            let label = stream.displayQuality
            if !label.isEmpty { return label }
        }
        return renderedResolution
    }

    /// Up to `preloadCount` episodes AFTER the current one, following the
    /// episode list order and plan-provided next id.
    private func upcomingEpisodesForPreload() -> [Episode] {
        let count = max(1, settings.settings.preloadCount)
        var result: [Episode] = []
        var cursorId = currentEpisode?.id ?? playbackEpisodeID
        var cursorIndex = currentEpisode?.index ?? episodeIndex
        var planNext = plan?.nextEpisodeId ?? ""
        for _ in 0..<count {
            guard let next = Episode.next(in: episodes, currentId: cursorId,
                                          currentIndex: cursorIndex, planNextId: planNext),
                  !next.id.isEmpty, next.id != cursorId,
                  !result.contains(where: { $0.id == next.id }) else { break }
            result.append(next)
            cursorId = next.id
            cursorIndex = next.index
            planNext = ""
        }
        return result
    }

    /// Resolve the next N episodes' signed plans (and danmaku) ahead of time
    /// so switching/auto-next does not start with a network round trip.
    private func preloadNextEpisodeIfNeeded() {
        guard didSetup, !Task.isCancelled, settings.settings.preload,
              !isTogetherGuest, !dataSaverActive,
              !(settings.settings.wifiOnlyPreload && !networkIsWiFi),
              source.supports(Cap.episodes) else { return }
        let upcoming = upcomingEpisodesForPreload()
        guard !upcoming.isEmpty else {
            preloadedEpisodeWindow = ""
            preloadTask?.cancel()
            preloadTask = nil
            return
        }
        let key = upcoming.map(\.id).joined(separator: "|")
        guard key != preloadedEpisodeWindow else { return }
        preloadedEpisodeWindow = key
        preloadTask?.cancel()
        let resolver = playbackResolver(quality: settings.settings.defaultQuality)
        let itemId = request.itemId
        let contentType = request.contentType
        let maxHeight = settings.settings.defaultMaxHeight
        preloadTask = Task { [weak self] in
            guard let self else { return }
            var plans: [(Episode, MediaPlan)] = []
            for episode in upcoming {
                guard !Task.isCancelled else { return }
                if let resolved = try? await resolver.resolve(
                    itemId: itemId, episodeId: episode.id,
                    maxHeight: maxHeight, preview: false, contentType: contentType
                ) {
                    plans.append((episode, resolved.plan))
                }
            }
            for (episode, plan) in plans {
                guard !Task.isCancelled else { return }
                await self.prefetchNextDanmaku(episodeId: episode.id, plan: plan)
            }
        }
    }

    private func playbackResolver(quality: String) -> PlaybackResolver {
        if let resolver, quality == resolverQuality { return resolver }
        if let resolver { Task { await resolver.clear() } }
        let fresh = PlaybackResolver(source: source, sourceId: source.record.id, quality: quality)
        resolver = fresh
        resolverQuality = quality
        return fresh
    }

    func start(toast: ToastCenter) async {
        guard !didSetup else { return }
        didSetup = true
        playbackRecoveryAttempts = 0
        interruptedResume = false
        self.toast = toast
        PlaybackEngine.activateAudioSession(owner: audioOwner)
        PlaybackEngine.holdIdleTimer("player")
        observeAudioSession()
        configureRemoteCommands()
        updateNowPlaying()
        requestedEpisodeID = request.episodeId
        await loadProgressCache()
        guard didSetup, !Task.isCancelled else { return }
        if source.supports(Cap.episodes) {
            if let known = request.knownEpisodes, !known.isEmpty {
                episodes = Episode.ordered(known)
                episodeCursor = request.knownEpisodeCursor
                visitedEpisodeCursors = [""]
            } else if request.episodeId.isEmpty {
                await loadEpisodePage()
                if let episodesError {
                    error = episodesError
                    state = .error
                    wantsPlayback = false
                    episodeTransitionActive = false
                    PlaybackEngine.deactivateAudioSession(owner: audioOwner)
                    return
                }
            } else {
                // A known feed episode can resolve immediately, even when the list is slow.
                loadMoreEpisodes()
            }
        }
        guard didSetup, !Task.isCancelled else { return }
        let target = request.episodeId.isEmpty ? episodes.first : matchingEpisode(request.episodeId)
        await openEpisode(target, fallbackPosition: Double(max(0, request.startPositionMs)) / 1000,
                          fallbackEpisodeId: request.episodeId, feedHandoff: request.originIsFeed)
    }

    func matchingEpisode(_ id: String) -> Episode? {
        guard !id.isEmpty else { return nil }
        return episodes.first { $0.id == id } ?? episodes.first {
            $0.extraString("nid") == id || $0.extraString("vid") == id
        }
    }

    func loadMoreEpisodes() {
        guard didSetup, source.supports(Cap.episodes), !loadingEpisodes,
              episodes.isEmpty || !episodeCursor.isEmpty else { return }
        episodeListTask?.cancel()
        episodeListTask = Task { [weak self] in
            guard let self else { return }
            await self.loadEpisodePage()
        }
    }

    private func waitForEpisodeLoad() async {
        if let task = episodeListTask { await task.value }
        while loadingEpisodes && didSetup && !Task.isCancelled {
            try? await Task.sleep(nanoseconds: 30_000_000)
        }
    }

    private func loadEpisodePage() async {
        if loadingEpisodes {
            await waitForEpisodeLoad()
            return
        }
        guard didSetup else { return }
        episodeListRevision += 1
        let revision = episodeListRevision
        let cursor = episodeCursor
        loadingEpisodes = true
        episodesError = nil
        defer { if revision == episodeListRevision { loadingEpisodes = false } }
        do {
            let page = try await source.episodes(id: request.itemId, cursor: cursor)
            guard didSetup, revision == episodeListRevision, !Task.isCancelled else { return }
            var ids = Set(episodes.map(\.id))
            let incoming = page.episodes.filter { !$0.id.isEmpty && ids.insert($0.id).inserted }
            episodes = Episode.ordered(episodes + incoming)
            visitedEpisodeCursors.insert(cursor)
            episodeCursor = visitedEpisodeCursors.contains(page.next) ? "" : page.next
            if currentEpisode == nil { currentEpisode = matchingEpisode(playbackEpisodeID) }
            preloadNextEpisodeIfNeeded()
        } catch {
            guard didSetup, revision == episodeListRevision, !Task.isCancelled else { return }
            episodesError = (error as? SourceError)?.message ?? "选集加载失败"
        }
    }

    /// Called once the new item's first frame is actually on screen; only now
    /// is it safe to drop the retained previous-episode frame.
    func playerFrameDisplayed(_ item: AVPlayerItem) {
        guard player?.currentItem === item else { return }
        episodeTransitionActive = false
        if outgoingPlayer != nil {
            outgoingPlayer?.pause()
            outgoingPlayer = nil
        }
    }

    func stop() {
        guard didSetup else { return }
        didSetup = false
        automaticTransition = false
        wantsPlayback = false
        recoveryTask?.cancel()
        recoveryTask = nil
        loadRevision += 1
        saveProgress()
        persistRate()
        engagementTask?.cancel()
        qualityTask?.cancel()
        pendingQuality = nil
        renderedSize = nil
        danmakuTask?.cancel()
        subtitleTask?.cancel()
        episodeListTask?.cancel()
        episodeListTask = nil
        episodeListRevision += 1
        loadingEpisodes = false
        preloadTask?.cancel()
        preloadTask = nil
        preloadedEpisodeWindow = ""
        episodeTransitionActive = false
        player?.currentItem?.cancelPendingSeeks()
        player?.pause()
        removeItemObservers()
        if let timeObserver, let player { player.removeTimeObserver(timeObserver) }
        timeObserver = nil
        playerObservation?.invalidate()
        playerObservation = nil
        player?.replaceCurrentItem(with: nil)
        player = nil
        outgoingPlayer?.pause()
        outgoingPlayer = nil
        if let resolver { Task { await resolver.clear() } }
        resolver = nil
        removeAudioSessionObservers()
        clearRemoteCommands()
        clearNowPlaying()
        PlaybackEngine.deactivateAudioSession(owner: audioOwner)
        pipActive = false
        backgroundAudioActive = false
        interruptedResume = false
    }

    // MARK: - playback

    private func openEpisode(_ episode: Episode?, fallbackPosition: Double = 0,
                             fallbackEpisodeId: String = "", refresh: Bool = false,
                             feedHandoff: Bool = false, resumePlayback: Bool? = nil,
                             softTransition: Bool = false,
                             preserveFailedStreams: Bool = false) async {
        guard didSetup else { return }
        recoveryTask?.cancel()
        recoveryTask = nil
        loadRevision += 1
        let revision = loadRevision
        skippedOutroRevision = -1
        skippedSegments.removeAll()
        if !preserveFailedStreams {
            failedStreamURLs.removeAll()
        }
        qualityTask?.cancel()
        pendingQuality = nil
        renderedSize = nil
        engagementTask?.cancel()
        episodeInteractions = EpisodeInteractions()
        liking = false
        wantsPlayback = resumePlayback ?? playbackActive
        if wantsPlayback && playbackActive {
            PlaybackEngine.activateAudioSession(owner: audioOwner)
        }
        // While PiP is active keep the same AVPlayer/layer so the PiP entity
        // stays attached; creating a fresh player would make PlayerLayerView
        // detach and stop PiP on auto-next/episode switches.
        let keepFrame = softTransition && player?.currentItem != nil && !pipActive
        if softTransition {
            episodeTransitionActive = true
        } else {
            episodeTransitionActive = false
            // Detach before awaiting: old progress, pending seeks and completion
            // events must not be applied to the newly selected episode.
            player?.currentItem?.cancelPendingSeeks()
            player?.replaceCurrentItem(with: nil)
        }
        if keepFrame, let old = player {
            // Keep the old AVPlayer attached to its last frame (retained by the
            // previous AVPlayerLayer) and load the next episode into a fresh
            // player. The layer host swaps only after the new first frame is
            // ready, so there is no black frame during episode handoff.
            old.pause()
            outgoingPlayer = old
            if let timeObserver { old.removeTimeObserver(timeObserver) }
            timeObserver = nil
            playerObservation?.invalidate()
            playerObservation = nil
            player = nil
            ensurePlayer()
        }
        removeItemObservers()
        player?.pause()
        pendingSeek = nil
        temporaryRate = nil
        if !keepFrame {
            position = 0
            buffered = 0
            duration = 0
        }
        isPlaying = false
        isBuffering = false
        danmakuTask?.cancel()
        subtitleTask?.cancel()
        danmakuLines = []
        danmakuNotice = ""
        subtitleCues = []
        subtitleLabel = ""
        sidecarSubtitleEnabled = false
        audioTrackChoices = []
        subtitleTrackChoices = []
        selectedAudioTrackID = ""
        selectedSubtitleTrackID = ""
        audioTrackMap.removeAll()
        embeddedSubtitleMap.removeAll()
        sidecarSubtitleTracks = []
        sidecarSubtitleIndex = nil
        state = .opening
        error = nil
        streams = []
        selectedStream = nil
        plan = nil
        currentEpisode = episode
        let episodeId = episode?.id ?? fallbackEpisodeId
        requestedEpisodeID = episodeId
        requestedPosition = fallbackPosition
        skipOverride = SeriesSkipStore.load(sourceId: effectiveSourceId, itemId: item.id)
        if let offline = request.offlineItem,
           episodeId.isEmpty || offline.episodeId.isEmpty || episodeId == offline.episodeId
               || episodeId == "offline" {
            let stream = offline.offlineStream
            plan = MediaPlan(
                itemId: request.itemId, episodeId: episodeId.isEmpty ? offline.episodeId : episodeId,
                streams: [stream], decryption: .none, expiresAt: "", nextEpisodeId: "",
                downgraded: false, durationMs: offline.durationMs,
                extra: ["offline": true], thumbs: nil, mediaHeaders: [:]
            )
            streams = [stream]
            var offlineResume = fallbackPosition
            if offlineResume <= 0 {
                let ids = [offline.episodeId, episodeId]
                if episodeProgress.isEmpty { await loadProgressCache() }
                if let saved = savedProgress(for: ids), saved.resumePositionMs > 0 {
                    offlineResume = Double(saved.resumePositionMs) / 1000
                } else if let entry = try? await library.historyEntry(sourceId: effectiveSourceId, itemId: item.id),
                          ids.contains(entry.episodeId), entry.positionMs >= 5_000, entry.progress < 0.98 {
                    offlineResume = Double(entry.positionMs) / 1000
                }
            }
            pendingSeek = offlineResume > 0 ? offlineResume : nil
            do {
                try loadStream(stream)
                if offline.durationMs > 0 { duration = Double(offline.durationMs) / 1000 }
            } catch {
                guard revision == loadRevision else { return }
                self.error = (error as? SourceError)?.message ?? PlaybackErrorText.message(error) ?? "离线文件无法播放"
                state = .error
            }
            return
        }
        do {
            let resolver = playbackResolver(quality: settings.settings.defaultQuality)
            let resolved = try await resolver.resolve(
                itemId: request.itemId, episodeId: episodeId,
                maxHeight: settings.settings.defaultMaxHeight, preview: false, refresh: refresh,
                contentType: request.contentType
            )
            guard revision == loadRevision, !Task.isCancelled else { return }
            let resolvedID = resolved.plan.episodeId
            let priorMatch = matchingEpisode(episodeId)
            let resolvedMatch = matchingEpisode(resolvedID)
            if !resolvedID.isEmpty && resolvedID != episodeId {
                currentEpisode = resolvedMatch
            } else if let resolvedMatch {
                currentEpisode = resolvedMatch
            }
            // Use the live handoff position only for the requested episode, including aliases.
            let sameEpisode = episodeId.isEmpty || resolvedID.isEmpty || resolvedID == episodeId
                || (priorMatch != nil && priorMatch?.id == resolvedMatch?.id)
            var resume = sameEpisode ? fallbackPosition : 0
            if !feedHandoff {
                let ids = [resolvedID, currentEpisode?.id ?? episodeId]
                if episodeProgress.isEmpty { await loadProgressCache() }
                if let saved = savedProgress(for: ids), saved.resumePositionMs > 0 {
                    resume = max(resume, Double(saved.resumePositionMs) / 1000)
                }
                if let entry = try? await library.historyEntry(sourceId: effectiveSourceId, itemId: item.id),
                   ids.contains(entry.episodeId),
                   entry.positionMs >= 5_000, entry.progress < 0.98 {
                    resume = max(resume, Double(entry.positionMs) / 1000)
                }
            }
            guard revision == loadRevision, !Task.isCancelled else { return }
            plan = resolved.plan
            streams = resolved.plan.streams
            // A recovery refresh may return the same signed URL that just
            // failed. Keep the failed set across recovery and immediately move
            // to the next decodable quality instead of retrying it blindly.
            var chosen = resolved.stream
            if failedStreamURLs.contains(chosen.url) {
                let remaining = resolved.plan.streams
                    .filter { !$0.url.isEmpty && !failedStreamURLs.contains($0.url) }
                if let alternative = remaining.max(by: {
                    $0.qualityHeight < $1.qualityHeight
                }) {
                    chosen = alternative
                }
            }
            let introEnd = Double(SkipSegment.introEndMs(
                plan: resolved.plan, stream: chosen,
                enabled: effectiveSkipEnabled, introSec: effectiveIntroSec
            )) / 1000
            var skippedIntro = false
            if effectiveSkipEnabled {
                if introEnd > 0, resume < introEnd {
                    resume = introEnd
                    skippedIntro = true
                    toast?.show("已跳过片头")
                } else {
                    let resumeMs = fpMillis(resume)
                    let segments = SkipSegment.list(plan: resolved.plan, stream: chosen)
                    if let segment = segments.first(where: {
                        ($0.isOpening || $0.type == "middle") && !$0.isToEnd && $0.contains(resumeMs)
                    }) {
                        let target = Double(segment.endMs) / 1000
                        if target > resume {
                            resume = target
                            skippedIntro = true
                            toast?.show(segment.isOpening ? "已跳过片头" : "已跳过片段")
                        }
                    }
                }
            }
            pendingSeek = (feedHandoff ? resume > 0 : resume >= 5) ? resume : nil
            if !feedHandoff && resume >= 5 && !skippedIntro {
                toast?.show("已续播 \(fpDuration(fpMillis(resume)))")
            }
            try loadStream(chosen)
            preloadNextEpisodeIfNeeded()
            engagementTask = Task { [weak self] in await self?.loadEpisodeInteractions() }
            danmakuTask = Task { [weak self] in await self?.loadDanmaku() }
            subtitleTask = Task { [weak self] in
                await self?.prepareSubtitleTracks(plan: resolved.plan, stream: chosen)
            }
        } catch {
            guard revision == loadRevision else { return }
            automaticTransition = false
            wantsPlayback = false
            backgroundAudioActive = false
            episodeTransitionActive = false
            outgoingPlayer?.pause()
            outgoingPlayer = nil
            player?.replaceCurrentItem(with: nil)
            position = requestedPosition
            buffered = 0
            duration = 0
            self.error = (error as? SourceError)?.message ?? PlaybackErrorText.message(error) ?? "播放地址加载失败"
            state = .error
            PlaybackEngine.deactivateAudioSession(owner: audioOwner)
        }
    }

    private func applyPreferredResolution(to item: AVPlayerItem, preference: String?) {
        PlaybackEngine.applyPreferredResolution(to: item,
                                                quality: preference ?? settings.settings.defaultQuality)
    }

    private func loadStream(_ stream: Stream, preference: String? = nil) throws {
        let offline = stream.extraString("offline") == "1"
        if offline {
            let path = stream.extraString("offline_path")
            guard !path.isEmpty, FileManager.default.fileExists(atPath: path) else {
                throw SourceError("离线文件不存在", kind: .business)
            }
        } else {
            let raw = stream.url.trimmingCharacters(in: .whitespacesAndNewlines)
            guard raw.utf8.count <= 4096, let url = URL(string: raw), let host = url.host, !host.isEmpty,
                  let scheme = url.scheme?.lowercased(), scheme == "http" || scheme == "https",
                  url.user == nil, url.password == nil else {
                throw SourceError("播放地址无效", kind: .parse)
            }
        }
        guard didSetup else { return }
        ensurePlayer()
        guard let player else { return }
        removeItemObservers()
        let newItem = PlaybackEngine.makeItem(stream: stream, plan: plan, preview: false)
        applyPreferredResolution(to: newItem, preference: preference)
        AudioBoostProcessor.apply(to: newItem, gainDb: audioBoostGainDb)
        renderedSize = nil
        pendingQuality = preference.map { (item: newItem, preference: $0) }
        player.currentItem?.cancelPendingSeeks()
        state = .opening
        error = nil
        isPlaying = false
        isBuffering = wantsPlayback && playbackActive
        buffered = 0
        selectedStream = stream
        player.replaceCurrentItem(with: newItem)
        observe(newItem)
        watchBuffering(newItem)
        updateNowPlaying()
        // Start only from readyToPlay, after any resume seek. Replacing the item already starts loading.
    }

    private func ensurePlayer() {
        if player != nil { return }
        let player = AVPlayer()
        player.automaticallyWaitsToMinimizeStalling = true
        player.volume = volume
        self.player = player
        playerObservation = player.observe(\.timeControlStatus, options: [.new]) { [weak self] player, _ in
            Task { @MainActor in
                guard let self, self.player === player, let item = player.currentItem, self.state != .error else { return }
                self.isPlaying = player.timeControlStatus == .playing
                self.isBuffering = player.timeControlStatus == .waitingToPlayAtSpecifiedRate
                if self.pipActive, !self.isTogetherGuest {
                    // PiP/lock-screen play/pause acts on AVPlayer directly; keep the
                    // user's intent in sync so returning inline does not desync.
                    if player.timeControlStatus == .paused {
                        self.wantsPlayback = false
                    } else if player.timeControlStatus == .playing || player.timeControlStatus == .waitingToPlayAtSpecifiedRate {
                        self.wantsPlayback = true
                    }
                }
                if self.isBuffering { self.watchBuffering(item) }
                if player.timeControlStatus == .playing && !item.isPlaybackBufferEmpty {
                    self.bufferTimeout?.cancel()
                    self.bufferTimeout = nil
                    self.state = .playing
                    if self.playbackRecoveryAttempts > 0 { self.playbackRecoveryAttempts = 0 }
                } else if player.timeControlStatus == .paused, self.state != .opening, self.state != .ended {
                    self.state = .paused
                }
                self.updateNowPlaying()
            }
        }
        let interval = CMTime(seconds: 0.3, preferredTimescale: 600)
        timeObserver = player.addPeriodicTimeObserver(forInterval: interval, queue: .main) { [weak self, weak player] _ in
            Task { @MainActor in
                guard let self, let player, self.player === player, player.currentItem != nil,
                      self.state != .opening, self.state != .ended, self.state != .error else { return }
                let seconds = player.currentTime().seconds
                guard seconds.isFinite else { return }
                self.position = max(0, seconds)
                let itemDuration = player.currentItem?.duration.seconds ?? 0
                let planDuration = Double(self.plan?.durationMs ?? 0) / 1000
                let nextDuration = itemDuration.isFinite && itemDuration > 0 ? itemDuration
                    : (planDuration > 0 ? planDuration : self.duration)
                if self.duration != nextDuration { self.duration = nextDuration }
                if let current = player.currentItem {
                    let ranges = current.loadedTimeRanges
                    if let last = ranges.last?.timeRangeValue {
                        let end = last.start.seconds + last.duration.seconds
                        if end.isFinite, self.duration > 0 {
                            self.buffered = min(1, max(0, end / self.duration))
                        }
                    }
                }
                let positionMs = fpMillis(seconds)
                if self.effectiveSkipEnabled, self.wantsPlayback, self.state == .playing {
                    let segments = SkipSegment.list(plan: self.plan, stream: self.selectedStream)
                    let ending = segments.first { $0.isEnding && $0.contains(positionMs) }
                    if let ending, !ending.isToEnd, ending.endMs < fpMillis(self.duration) - 300 {
                        let key = "ending:\(ending.startMs):\(ending.endMs)"
                        if self.skippedSegments.insert(key).inserted {
                            let target = Double(ending.endMs) / 1000
                            if target > seconds {
                                self.seek(to: target)
                                self.toast?.show("已跳过片尾")
                            }
                        }
                    } else {
                        let outro = SkipSegment.outroStartMs(
                            plan: self.plan, stream: self.selectedStream,
                            durationMs: fpMillis(self.duration),
                            enabled: self.effectiveSkipEnabled, outroSec: self.effectiveOutroSec
                        )
                        if let outro, positionMs >= outro {
                            if self.skippedOutroRevision != self.loadRevision {
                                self.skippedOutroRevision = self.loadRevision
                                if self.canGoNext, self.settings.settings.autoNext, !self.dataSaverActive {
                                    Task { await self.nextEpisode(manual: false) }
                                } else {
                                    self.seek(to: self.duration)
                                }
                            }
                        } else if let segment = segments.first(where: {
                            ($0.isOpening || $0.type == "middle") && !$0.isToEnd && $0.contains(positionMs)
                        }) {
                            let key = "\(segment.type):\(segment.startMs):\(segment.endMs)"
                            if self.skippedSegments.insert(key).inserted {
                                let target = Double(segment.endMs) / 1000
                                if target > seconds {
                                    self.seek(to: target)
                                    self.toast?.show(segment.isOpening ? "已跳过片头" : "已跳过片段")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private func observe(_ playerItem: AVPlayerItem) {
        var observations: [NSKeyValueObservation] = []
        observations.append(playerItem.observe(\.status, options: [.initial, .new]) { [weak self] item, _ in
            guard item.status != .unknown else { return }
            Task { @MainActor in
                guard let self, self.player?.currentItem === item, self.state != .error else { return }
                switch item.status {
                case .readyToPlay:
                    self.updateRenderedSize(item)
                    self.recordDiagnostics()
                    AudioBoostProcessor.apply(to: item, gainDb: self.audioBoostGainDb)
                    self.refreshTrackChoices(for: item)
                    if let change = self.pendingQuality, change.item === item {
                        self.pendingQuality = nil
                        self.commitQuality(change.preference)
                    }
                    self.duration = item.duration.seconds.isFinite && item.duration.seconds > 0
                        ? item.duration.seconds : self.duration
                    if let seek = self.pendingSeek {
                        self.pendingSeek = nil
                        if let player = self.player {
                            _ = await player.seek(to: CMTime(seconds: seek, preferredTimescale: 600),
                                                  toleranceBefore: .zero, toleranceAfter: .zero)
                        }
                    }
                    guard let player = self.player, player.currentItem === item, self.state != .error else { return }
                    if self.wantsPlayback && self.playbackActive {
                        self.state = .ready
                        player.playImmediately(atRate: self.temporaryRate ?? Float(self.rate))
                        if player.timeControlStatus == .playing { self.state = .playing }
                    } else {
                        self.state = .paused
                        self.isBuffering = false
                    }
                case .failed:
                    self.failPlayback(PlaybackErrorText.message(item.error)
                                      ?? "当前线路播放失败，请重试或换清晰度")
                default:
                    break
                }
            }
        })
        observations.append(playerItem.observe(\.presentationSize, options: [.initial, .new]) { [weak self] item, _ in
            Task { @MainActor in self?.updateRenderedSize(item) }
        })
        observations.append(playerItem.observe(\.isPlaybackLikelyToKeepUp, options: [.new]) { [weak self] item, _ in
            Task { @MainActor in
                guard let self, self.player?.currentItem === item else { return }
                if item.isPlaybackLikelyToKeepUp { self.isBuffering = false }
            }
        })
        observations.append(playerItem.observe(\.isPlaybackBufferEmpty, options: [.new]) { [weak self] item, _ in
            Task { @MainActor in
                guard let self, self.player?.currentItem === item, self.wantsPlayback,
                      self.state != .ended, self.state != .error else { return }
                if item.isPlaybackBufferEmpty {
                    self.isBuffering = true
                    self.watchBuffering(item)
                } else if self.player?.timeControlStatus == .playing {
                    self.state = .playing
                    self.isBuffering = false
                    self.bufferTimeout?.cancel()
                    self.bufferTimeout = nil
                }
            }
        })
        itemObservations = observations
        notifications.append(NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime, object: playerItem, queue: .main
        ) { [weak self, weak playerItem] _ in
            Task { @MainActor in
                guard let self, let playerItem, self.player?.currentItem === playerItem,
                      self.state != .error, self.state != .ended else { return }
                self.handleEnded()
            }
        })
        notifications.append(NotificationCenter.default.addObserver(
            forName: .AVPlayerItemFailedToPlayToEndTime, object: playerItem, queue: .main
        ) { [weak self, weak playerItem] notification in
            Task { @MainActor in
                guard let self, let playerItem, self.player?.currentItem === playerItem else { return }
                let error = notification.userInfo?[AVPlayerItemFailedToPlayToEndTimeErrorKey] as? Error
                self.failPlayback(PlaybackErrorText.message(error) ?? "当前线路播放失败")
            }
        })
    }

    private func updateRenderedSize(_ item: AVPlayerItem) {
        guard player?.currentItem === item, item.status == .readyToPlay, state != .error else { return }
        let size = item.presentationSize
        guard size.width.isFinite, size.height.isFinite,
              size.width >= 1, size.height >= 1, size.width < 100_000, size.height < 100_000 else {
            if renderedSize != nil { renderedSize = nil }
            return
        }
        if renderedSize != size { renderedSize = size }
    }

    private func watchBuffering(_ item: AVPlayerItem) {
        guard wantsPlayback, bufferTimeout == nil else { return }
        bufferTimeout = Task { [weak self, weak item] in
            do { try await Task.sleep(nanoseconds: 25_000_000_000) } catch { return }
            guard let self, let item, self.player?.currentItem === item else { return }
            self.bufferTimeout = nil
            guard self.wantsPlayback, self.playbackActive, self.state != .ended,
                  self.state == .opening || self.state == .ready || item.isPlaybackBufferEmpty ||
                  self.player?.timeControlStatus == .waitingToPlayAtSpecifiedRate else { return }
            self.failPlayback("缓冲超时，请检查网络后重试")
        }
    }

    private func recordDiagnostics(errorMessage: String = "") {
        guard settings.settings.diagnostics else { return }
        let stateName: String
        switch state {
        case .opening: stateName = "opening"
        case .ready: stateName = "ready"
        case .playing: stateName = "playing"
        case .paused: stateName = "paused"
        case .buffering: stateName = "buffering"
        case .ended: stateName = "ended"
        case .error: stateName = "error"
        }
        let snapshot = PlaybackDiagnosticSnapshot(
            sourceId: source.record.id, sourceName: source.record.name,
            itemId: item.id, title: title,
            episode: currentEpisode?.displayTitle ?? playbackEpisodeID,
            quality: renderedResolution.isEmpty ? (selectedStream?.label ?? "") : renderedResolution,
            rate: playbackSpeed, state: stateName, buffered: buffered,
            nextEpisodeId: plan?.nextEpisodeId ?? "",
            error: errorMessage.isEmpty ? (error ?? "") : errorMessage,
            updatedAt: Int64(Date().timeIntervalSince1970 * 1000)
        )
        PlaybackDiagnosticsStore.save(snapshot)
    }

    private func failPlayback(_ message: String) {
        // One failure can deliver both item.status == .failed and
        // FailedToPlayToEndTime; ignore duplicates while a recovery runs.
        guard recoveryTask == nil else { return }
        pendingQuality = nil
        renderedSize = nil
        temporaryRate = nil
        bufferTimeout?.cancel()
        bufferTimeout = nil
        player?.pause()
        isPlaying = false
        isBuffering = false
        if let resolver { Task { await resolver.clear() } }
        let keepPlayback = wantsPlayback
        let episodeId = playbackEpisodeID
        let resume = pendingSeek ?? (position > 0 ? position : requestedPosition)
        let episode = currentEpisode ?? matchingEpisode(episodeId)
        if let currentURL = selectedStream?.url, !currentURL.isEmpty {
            failedStreamURLs.insert(currentURL)
        }
        if didSetup, (!episodeId.isEmpty || !source.supports(Cap.episodes)), playbackRecoveryAttempts < 2 {
            // Any playback error re-resolves a fresh plan at the same position
            // instead of retrying the signed stream that just failed. Allow two
            // short automatic attempts so transient CDN/502/expiry failures do
            // not immediately surface the error card (manual retry used to fix
            // these). Keep the failed URL so a refreshed plan that returns it
            // again skips to the next quality instead of looping forever.
            playbackRecoveryAttempts += 1
            let delay: UInt64 = playbackRecoveryAttempts == 1 ? 120_000_000 : 320_000_000
            let revision = loadRevision
            state = .opening
            error = nil
            isBuffering = keepPlayback
            recoveryTask?.cancel()
            recoveryTask = Task { [weak self] in
                if delay > 0 { try? await Task.sleep(nanoseconds: delay) }
                guard let self else { return }
                guard self.didSetup, !Task.isCancelled,
                      self.loadRevision == revision, self.state == .opening else {
                    self.recoveryTask = nil
                    return
                }
                self.recoveryTask = nil
                await self.openEpisode(episode, fallbackPosition: resume, fallbackEpisodeId: episodeId,
                                       refresh: true, feedHandoff: true, resumePlayback: keepPlayback,
                                       preserveFailedStreams: true)
            }
            return
        }
        let remaining = streams.filter { !failedStreamURLs.contains($0.url) && !$0.url.isEmpty }
        if let fallback = remaining
            .sorted(by: { $0.qualityHeight > $1.qualityHeight })
            .first {
            state = .opening
            error = nil
            pendingSeek = resume > 0 ? resume : nil
            do {
                // A failure fallback must not overwrite the user's saved
                // default quality; only an explicit quality-sheet choice does.
                try loadStream(fallback)
                return
            } catch {
                // Fall through to the user-visible error below.
            }
        }
        wantsPlayback = false
        backgroundAudioActive = false
        episodeTransitionActive = false
        outgoingPlayer?.pause()
        outgoingPlayer = nil
        state = .error
        error = message
        recordDiagnostics(errorMessage: message)
        PlaybackEngine.deactivateAudioSession(owner: audioOwner)
        showChrome()
    }

    private func removeItemObservers() {
        bufferTimeout?.cancel()
        bufferTimeout = nil
        itemObservations.forEach { $0.invalidate() }
        itemObservations.removeAll()
        notifications.forEach { NotificationCenter.default.removeObserver($0) }
        notifications.removeAll()
    }

    private func handleEnded() {
        if isTogetherGuest {
            automaticTransition = false
            state = .ended
            isPlaying = false
            isBuffering = false
            position = duration
            saveProgress(completed: true)
            return
        }
        let willAutoNext = playbackActive && settings.settings.autoNext
            && !dataSaverActive && canGoNext
        automaticTransition = willAutoNext
        state = .ended
        wantsPlayback = false
        isPlaying = false
        isBuffering = false
        position = duration
        saveProgress(completed: true)
        if willAutoNext {
            let revision = loadRevision
            Task {
                guard didSetup, playbackActive, state == .ended, revision == loadRevision else {
                    if didSetup, revision == loadRevision, state == .ended {
                        automaticTransition = false
                        showChrome()
                    }
                    return
                }
                await nextEpisode(manual: false)
            }
        } else if canGoNext {
            toast?.show("本集已播完")
        } else {
            toast?.show("已经是最后一集")
        }
    }

    private var audioBoostGainDb: Int {
        settings.audioBoostGainDb(isShortDrama: source.presentsShortDramaFeed)
    }

    func applyAudioBoost() {
        guard let item = player?.currentItem else { return }
        AudioBoostProcessor.apply(to: item, gainDb: audioBoostGainDb)
    }

    func updateSkipOverride(_ value: SeriesSkipOverride?) {
        skipOverride = value
        skippedOutroRevision = -1
        skippedSegments.removeAll()
    }

    /// Seek immediately when the viewer changes the per-series skip rule.
    func applySkipNow() {
        guard effectiveSkipEnabled, state == .playing || state == .paused || state == .ready else { return }
        let positionMs = fpMillis(position)
        let segments = SkipSegment.list(plan: plan, stream: selectedStream)
        if let segment = segments.first(where: {
            ($0.isOpening || $0.type == "middle") && !$0.isToEnd && $0.contains(positionMs)
        }) {
            let target = Double(segment.endMs) / 1000
            if target > position { seek(to: target) }
            return
        }
        let intro = Double(SkipSegment.introEndMs(plan: plan, stream: selectedStream,
                                                  enabled: true, introSec: effectiveIntroSec)) / 1000
        if intro > 0, position < intro {
            seek(to: intro)
        }
    }

    func pause() {
        wantsPlayback = false
        interruptedResume = false
        temporaryRate = nil
        isBuffering = false
        bufferTimeout?.cancel()
        bufferTimeout = nil
        guard let player else {
            updateNowPlaying()
            return
        }
        player.pause()
        if state != .error && state != .ended && state != .opening { state = .paused }
        isPlaying = false
        saveProgress()
        updateNowPlaying()
    }

    private func permitTogetherControl() -> Bool {
        if isTogetherGuest && !allowingTogetherControl {
            toast?.show("一起看由房主控制播放与进度")
            return false
        }
        return true
    }

    func togetherSetPlaying(_ playing: Bool) {
        allowingTogetherControl = true
        defer { allowingTogetherControl = false }
        if playing {
            if state == .opening || (state == .ready && !wantsPlayback) {
                wantsPlayback = true
                PlaybackEngine.activateAudioSession(owner: audioOwner)
                if state == .ready, let player, player.currentItem?.status == .readyToPlay {
                    player.playImmediately(atRate: temporaryRate ?? Float(rate))
                }
                updateNowPlaying()
            } else {
                resumePlayback()
            }
        } else {
            pause()
        }
    }

    func togetherSeek(to seconds: Double) {
        allowingTogetherControl = true
        defer { allowingTogetherControl = false }
        seek(to: seconds)
    }

    func togetherSetRate(_ value: Double) {
        let next = min(5, max(0.25, value))
        guard next != rate else { return }
        allowingTogetherControl = true
        defer { allowingTogetherControl = false }
        rate = next
        if temporaryRate == nil && wantsPlayback && state != .opening && state != .error
            && state != .ended && player?.timeControlStatus != .paused {
            player?.rate = Float(next)
        }
        updateNowPlaying()
    }

    func togetherSwitchEpisode(_ episode: Episode, positionMs: Int64, playing: Bool) async {
        allowingTogetherControl = true
        defer { allowingTogetherControl = false }
        await openEpisode(episode, fallbackPosition: Double(max(0, positionMs)) / 1000,
                          fallbackEpisodeId: episode.id, feedHandoff: true,
                          resumePlayback: playing)
    }

    func playPause() {
        guard permitTogetherControl() else { return }
        guard let player, playbackActive, state != .error, state != .opening else { return }
        // While buffering/waiting the user intent may be playing even though
        // timeControlStatus is not .playing; tapping must pause, not no-op.
        if wantsPlayback || player.timeControlStatus == .playing
            || player.timeControlStatus == .waitingToPlayAtSpecifiedRate {
            pause()
        } else {
            resumePlayback()
        }
    }

    /// The system PiP window can become active after the background handoff
    /// paused inline playback; resume only when the user still intended play.
    func resumeForPictureInPicture() {
        guard hasPlaybackIntent, playbackActive, let player,
              state != .error, state != .opening, state != .ended,
              player.timeControlStatus != .playing else { return }
        resumePlayback()
    }

    func resumePlayback() {
        guard permitTogetherControl() else { return }
        guard didSetup, playbackActive, let player,
              state != .error, state != .opening else { return }
        if state == .ended { seek(to: 0) }
        wantsPlayback = true
        PlaybackEngine.activateAudioSession(owner: audioOwner)
        player.playImmediately(atRate: temporaryRate ?? Float(rate))
        if let item = player.currentItem,
           state == .buffering || item.isPlaybackBufferEmpty {
            watchBuffering(item)
        }
        updateNowPlaying()
    }

    func seek(to seconds: Double) {
        guard permitTogetherControl() else { return }
        guard let player, state != .opening, state != .error, duration > 0 || seconds == 0 else { return }
        if state == .ended { state = .paused }
        let target = min(max(0, seconds), max(0, duration > 0 ? duration - 0.2 : seconds))
        player.seek(to: CMTime(seconds: target, preferredTimescale: 600),
                    toleranceBefore: .zero, toleranceAfter: .zero)
        position = target
        saveProgress()
        updateNowPlaying()
        if !allowingTogetherControl { onUserSeek?() }
    }

    func seekDelta(_ delta: Double) {
        seek(to: position + delta)
    }

    func setRate(_ value: Double) {
        guard !isTogetherGuest else { return }
        let next = min(5, max(0.25, value))
        guard next != rate else { return }
        rate = next
        if temporaryRate == nil && wantsPlayback && state != .opening && state != .error
            && state != .ended && player?.timeControlStatus != .paused {
            player?.rate = Float(next)
        }
        // Apply each crossed stop immediately; coalesce preferences writes, including VoiceOver adjustments.
        rateSaveTask?.cancel()
        rateSaveTask = Task { [weak self] in
            do { try await Task.sleep(nanoseconds: 300_000_000) } catch { return }
            self?.persistRate()
        }
        updateNowPlaying()
    }

    func persistRate() {
        rateSaveTask?.cancel()
        rateSaveTask = nil
        guard rate.isFinite, rate >= 0.25, rate <= 5 else { return }
        if request.itemId.isEmpty {
            settings.update { $0.defaultSpeed = rate }
        } else {
            SeriesSpeedStore.save(rate, sourceId: effectiveSourceId, itemId: request.itemId)
        }
    }

    func setTemporaryRate(_ value: Double?) {
        if let value {
            guard !isTogetherGuest else { return }
            temporaryRate = Float(value)
            if isPlaying { player?.rate = Float(value) }
        } else {
            temporaryRate = nil
            // A stall during the hold makes isPlaying false; still restore the
            // rate so buffering does not resume playback at 2×.
            if let player, isPlaying || player.timeControlStatus == .waitingToPlayAtSpecifiedRate {
                player.rate = Float(rate)
            }
        }
        updateNowPlaying()
    }

    func setVolume(_ value: Float) {
        volume = min(1, max(0, value))
        player?.volume = volume
    }

    @Published private(set) var volume: Float = 1

    func selectStream(_ stream: Stream) {
        guard didSetup, let current = streams.first(where: { $0.url == stream.url }) else { return }
        recoveryTask?.cancel()
        recoveryTask = nil
        playbackRecoveryAttempts = 0
        subtitleTask?.cancel()
        subtitleCues = []
        subtitleLabel = ""
        sidecarSubtitleEnabled = false
        sidecarSubtitleTracks = []
        sidecarSubtitleIndex = nil
        audioTrackMap.removeAll()
        embeddedSubtitleMap.removeAll()
        selectedAudioTrackID = ""
        selectedSubtitleTrackID = ""
        audioTrackChoices = []
        subtitleTrackChoices = []
        subtitleTask = Task { [weak self] in
            await self?.prepareSubtitleTracks(plan: self?.plan, stream: current)
        }
        qualityTask?.cancel()
        failedStreamURLs.remove(current.url)
        let preference = current.preferenceQuality
        if current.url == selectedStream?.url, let item = player?.currentItem, state != .error {
            if let preference {
                if item.status == .readyToPlay { commitQuality(preference) }
                else { pendingQuality = (item, preference) }
            }
            return
        }
        let resume = pendingSeek ?? (position > 0 ? position : requestedPosition)
        pendingSeek = resume > 0 ? resume : nil
        if state == .error { wantsPlayback = playbackActive }
        do { try loadStream(current, preference: preference) }
        catch { toast?.show((error as? SourceError)?.message ?? "切换清晰度失败") }
    }

    func selectAutomaticQuality() {
        guard didSetup, let reference = episodeReference, let activeItem = player?.currentItem else { return }
        recoveryTask?.cancel()
        recoveryTask = nil
        playbackRecoveryAttempts = 0
        qualityTask?.cancel()
        pendingQuality = nil
        let resolver = PlaybackResolver(source: source, sourceId: source.record.id, quality: "auto")
        qualityTask = Task { [weak self, weak activeItem] in
            guard let self else { return }
            do {
                let output = try await resolver.resolve(itemId: reference.itemId, episodeId: reference.episodeId,
                                                        maxHeight: 0, preview: false,
                                                        contentType: request.contentType)
                guard !Task.isCancelled, didSetup, let activeItem, player?.currentItem === activeItem,
                      episodeReference == reference else { return }
                guard output.plan.episodeId == reference.episodeId else {
                    throw SourceError("自动画质未返回当前剧集")
                }
                plan = output.plan
                streams = output.plan.streams
                if output.stream.url == selectedStream?.url, activeItem.status == .readyToPlay, state != .error {
                    commitQuality("auto")
                } else {
                    let resume = pendingSeek ?? (position > 0 ? position : requestedPosition)
                    pendingSeek = resume > 0 ? resume : nil
                    if state == .error { wantsPlayback = playbackActive }
                    try loadStream(output.stream, preference: "auto")
                }
            } catch {
                if !Task.isCancelled { toast?.show((error as? SourceError)?.message ?? "切换自动画质失败") }
            }
        }
    }

    private func commitQuality(_ preference: String) {
        if let item = player?.currentItem {
            applyPreferredResolution(to: item, preference: preference)
        }
        if settings.settings.defaultQuality != preference {
            settings.update { $0.defaultQuality = preference }
            _ = playbackResolver(quality: preference) // Invalidate plans made for the previous preference.
            preloadedEpisodeWindow = ""
            preloadTask?.cancel()
            preloadTask = nil
            if state == .playing || state == .paused || state == .ready {
                preloadNextEpisodeIfNeeded()
            }
        }
    }

    // A detail sheet opened by this player cannot present a second fullScreenCover.
    func playFromDetail(_ selection: PlaybackRequest) {
        guard didSetup, selection.sourceId == source.record.id else { return }
        if selection.itemId != item.id {
            let toast = self.toast
            stop()
            request = selection
            item = Item.minimal(id: selection.itemId, title: selection.title, cover: selection.cover)
            rate = min(5, max(0.25,
                SeriesSpeedStore.load(sourceId: source.record.id, itemId: selection.itemId)
                    ?? settings.settings.defaultSpeed))
            preferredAudioTrackID = ""
            preferredSubtitleTrackID = ""
            plan = nil
            streams = []
            selectedStream = nil
            currentEpisode = nil
            episodeCursor = ""
            episodesError = nil
            episodes = []
            visitedEpisodeCursors.removeAll()
            danmakuLines = []
            series = []
            seriesError = nil
            loadingSeries = false
            episodeInteractions = EpisodeInteractions()
            episodeProgress = [:]
            liking = false
            state = .opening
            error = nil
            if let toast { Task { await start(toast: toast) } }
            return
        }
        if let list = selection.knownEpisodes, !list.isEmpty {
            let hadEpisodes = !episodes.isEmpty
            episodes = Episode.ordered(episodes + list)
            if !hadEpisodes {
                episodeCursor = selection.knownEpisodeCursor
                visitedEpisodeCursors = [""]
            } else if episodeCursor.isEmpty, !selection.knownEpisodeCursor.isEmpty {
                episodeCursor = selection.knownEpisodeCursor
            }
        }
        if selection.episodeId == playbackEpisodeID {
            playbackRecoveryAttempts = 0
            if state == .error { retry() }
            else if state == .opening { wantsPlayback = playbackActive }
            else if !isPlaying { playPause() }
            return
        }
        if let target = matchingEpisode(selection.episodeId) ?? selection.knownEpisodes?.first(where: { $0.id == selection.episodeId }) {
            selectEpisode(target)
        } else if !selection.episodeId.isEmpty {
            saveProgress()
            Task { await openEpisode(nil, fallbackPosition: Double(selection.startPositionMs) / 1000,
                                     fallbackEpisodeId: selection.episodeId) }
        }
    }

    func selectEpisode(_ episode: Episode) {
        guard permitTogetherControl() else { return }
        guard episode.id != currentEpisode?.id else { return }
        automaticTransition = false
        playbackRecoveryAttempts = 0
        saveProgress()
        Task {
            await openEpisode(episode, softTransition: true)
        }
    }

    func nextEpisode(manual: Bool) async {
        guard permitTogetherControl() else { return }
        let revision = loadRevision
        playbackRecoveryAttempts = 0
        var target = nextEpisodeTarget()
        if target == nil && !episodeCursor.isEmpty {
            await waitForEpisodeLoad()
            if nextEpisodeTarget() == nil && !episodeCursor.isEmpty && !loadingEpisodes {
                await loadEpisodePage()
            }
            target = nextEpisodeTarget()
        }
        guard didSetup, revision == loadRevision, !Task.isCancelled else { return }
        guard let target else {
            if manual {
                toast?.show(episodesError ?? (episodeCursor.isEmpty ? "已经是最后一集" : "可在选集继续加载"))
            } else {
                automaticTransition = false
                showChrome()
            }
            return
        }
        saveProgress()
        // A plan-provided next id may not be listed yet; keep it selectable so
        // auto-next can chain episodes before the next page arrives.
        if matchingEpisode(target.id) == nil {
            episodes = Episode.ordered(episodes + [target])
        }
        await openEpisode(target, softTransition: true)
    }

    func previousEpisode() {
        guard permitTogetherControl() else { return }
        guard let target = Episode.previous(
            in: episodes,
            currentId: currentEpisode?.id ?? playbackEpisodeID,
            currentIndex: currentEpisode?.index ?? episodeIndex
        ) else { return }
        selectEpisode(target)
    }

    func retry() {
        automaticTransition = false
        recoveryTask?.cancel()
        recoveryTask = nil
        playbackRecoveryAttempts = 0
        let episode = currentEpisode
        let episodeID = playbackEpisodeID
        let resume = pendingSeek ?? (position > 0 || duration > 0 ? position : requestedPosition)
        Task {
            if episodesError != nil, episodeID.isEmpty { await loadEpisodePage() }
            await openEpisode(episode ?? (episodeID.isEmpty ? episodes.first : matchingEpisode(episodeID)),
                              fallbackPosition: resume, fallbackEpisodeId: episodeID, refresh: true,
                              feedHandoff: request.originIsFeed || resume > 0)
        }
    }

    func saveProgress(completed: Bool = false) {
        let episodeID = playbackEpisodeID
        guard plan != nil, state != .opening, state != .ended || completed else { return }
        guard !episodeID.isEmpty || !source.supports(Cap.episodes) else { return }
        let pos = position
        // Never overwrite stored progress with a zero/starting position on stop.
        guard pos >= 5 || completed else { return }
        let dur = duration > 0 ? duration : Double(plan?.durationMs ?? 0) / 1000
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        let positionMs = fpMillis(pos)
        let durationMs = fpMillis(dur)
        let index = currentEpisode?.index ?? matchingEpisode(episodeID)?.index ?? episodeIndex
        let entry = LibraryEntry(
            sourceId: effectiveSourceId, itemId: item.id, title: title, cover: item.cover,
            episodeId: episodeID, episodeIndex: index,
            // A finished episode keeps its end position so history marks it watched;
            // resume paths treat progress >= 98% as a restart from zero.
            positionMs: positionMs,
            durationMs: durationMs,
            updatedAt: now,
            episodeCount: max(request.episodeCount, item.episodeCount, episodes.count)
        )
        var progressEntry: EpisodeProgress?
        if !episodeID.isEmpty {
            let ended = completed || EpisodeProgress.isDone(positionMs: positionMs, durationMs: durationMs, ended: false)
            let stickyDone = ended || (episodeProgress[episodeID]?.done ?? false)
            let progress = EpisodeProgress(
                sourceId: effectiveSourceId, itemId: item.id, episodeId: episodeID,
                episodeIndex: index, positionMs: positionMs, durationMs: durationMs,
                done: stickyDone, updatedAt: now
            )
            episodeProgress[episodeID] = progress
            progressEntry = progress
        }
        // Serialize writes so a background/pause save cannot be overtaken by an
        // older periodic one, and keep a short assertion if the scene is leaving.
        let previous = historyTask
        let backgroundTask = PlaybackEngine.beginBackgroundTaskIfNeeded(name: "save-history")
        historyTask = Task { [library] in
            _ = await previous?.value
            try? await library.upsertHistory(entry)
            if let progressEntry { try? await library.upsertEpisodeProgress(progressEntry) }
            backgroundTask?.end()
        }
        if request.offlineItem == nil, source.supports(Cap.progress), source.account.loggedIn, !episodeID.isEmpty {
            let source = self.source
            let itemId = item.id
            let index = max(0, index)
            let positionSec = max(0, positionMs / 1000)
            let durationSec = max(0, durationMs / 1000)
            Task {
                await source.saveProgress(itemId: itemId, episodeId: episodeID,
                                          episodeIndex: index, positionSec: positionSec,
                                          durationSec: durationSec)
            }
        }
    }

    // MARK: - audio session / remote commands / now playing

    private func observeAudioSession() {
        guard audioObservers.isEmpty else { return }
        let center = NotificationCenter.default
        audioObservers.append(center.addObserver(
            forName: AVAudioSession.interruptionNotification, object: nil, queue: .main
        ) { [weak self] note in
            Task { @MainActor in self?.handleAudioInterruption(note) }
        })
        audioObservers.append(center.addObserver(
            forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main
        ) { [weak self] note in
            Task { @MainActor in self?.handleAudioRouteChange(note) }
        })
    }

    private func removeAudioSessionObservers() {
        audioObservers.forEach { NotificationCenter.default.removeObserver($0) }
        audioObservers.removeAll()
    }

    private func handleAudioInterruption(_ notification: Notification) {
        guard didSetup,
              let raw = notification.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt,
              let type = AVAudioSession.InterruptionType(rawValue: raw) else { return }
        switch type {
        case .began:
            let wasPlaying = wantsPlayback && playbackActive
                && state != .error && state != .ended
            interruptedResume = wasPlaying
            guard wasPlaying else { return }
            wantsPlayback = false
            temporaryRate = nil
            isBuffering = false
            bufferTimeout?.cancel()
            bufferTimeout = nil
            player?.pause()
            if state != .opening { state = .paused }
            isPlaying = false
            saveProgress()
            persistRate()
            updateNowPlaying()
        case .ended:
            let rawOptions = notification.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0
            let shouldResume = AVAudioSession.InterruptionOptions(rawValue: rawOptions).contains(.shouldResume)
            let resume = interruptedResume
            interruptedResume = false
            guard resume, shouldResume, didSetup, playbackActive,
                  state != .error, state != .ended else { return }
            wantsPlayback = true
            PlaybackEngine.activateAudioSession(owner: audioOwner)
            if let player, state != .opening, player.currentItem?.status == .readyToPlay {
                player.playImmediately(atRate: temporaryRate ?? Float(rate))
            }
            updateNowPlaying()
        @unknown default:
            break
        }
    }

    private func handleAudioRouteChange(_ notification: Notification) {
        guard didSetup,
              let raw = notification.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt,
              let reason = AVAudioSession.RouteChangeReason(rawValue: raw) else { return }
        guard reason == .oldDeviceUnavailable else { return }
        guard wantsPlayback || isPlaying || player?.timeControlStatus == .playing
                || player?.timeControlStatus == .waitingToPlayAtSpecifiedRate else { return }
        pause()
        toast?.show("音频输出已断开，已暂停播放")
    }

    private func configureRemoteCommands() {
        clearRemoteCommands()
        let center = MPRemoteCommandCenter.shared()
        center.skipForwardCommand.preferredIntervals = [NSNumber(value: settings.settings.seekStepSec)]
        center.skipBackwardCommand.preferredIntervals = [NSNumber(value: settings.settings.seekStepSec)]
        addRemoteTarget(center.playCommand) { [weak self] _ in
            guard let self, !self.isTogetherGuest else { return .commandFailed }
            Task { @MainActor in self.resumePlayback() }
            return .success
        }
        addRemoteTarget(center.pauseCommand) { [weak self] _ in
            guard let self, !self.isTogetherGuest else { return .commandFailed }
            Task { @MainActor in self.pause() }
            return .success
        }
        addRemoteTarget(center.togglePlayPauseCommand) { [weak self] _ in
            guard let self, !self.isTogetherGuest else { return .commandFailed }
            Task { @MainActor in self.playPause() }
            return .success
        }
        addRemoteTarget(center.changePlaybackPositionCommand) { [weak self] event in
            guard let self, !self.isTogetherGuest,
                  let event = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            let target = event.positionTime
            Task { @MainActor in self.seek(to: target) }
            return .success
        }
        addRemoteTarget(center.skipForwardCommand) { [weak self] event in
            guard let self, !self.isTogetherGuest else { return .commandFailed }
            let interval = (event as? MPSkipIntervalCommandEvent)?.interval ?? 10
            Task { @MainActor in self.seekDelta(interval) }
            return .success
        }
        addRemoteTarget(center.skipBackwardCommand) { [weak self] event in
            guard let self, !self.isTogetherGuest else { return .commandFailed }
            let interval = (event as? MPSkipIntervalCommandEvent)?.interval ?? 10
            Task { @MainActor in self.seekDelta(-interval) }
            return .success
        }
        addRemoteTarget(center.nextTrackCommand) { [weak self] _ in
            guard let self, !self.isTogetherGuest else { return .commandFailed }
            Task { @MainActor in
                guard self.canGoNext else { return }
                await self.nextEpisode(manual: true)
            }
            return .success
        }
        addRemoteTarget(center.previousTrackCommand) { [weak self] _ in
            guard let self, !self.isTogetherGuest else { return .commandFailed }
            Task { @MainActor in self.previousEpisode() }
            return .success
        }
    }

    private func addRemoteTarget(
        _ command: MPRemoteCommand,
        handler: @escaping (MPRemoteCommandEvent) -> MPRemoteCommandHandlerStatus
    ) {
        command.isEnabled = true
        let token = command.addTarget(handler: handler)
        remoteCommandHandlers.append((command, token))
    }

    private func clearRemoteCommands() {
        for entry in remoteCommandHandlers {
            entry.command.removeTarget(entry.token)
        }
        remoteCommandHandlers.removeAll()
        let center = MPRemoteCommandCenter.shared()
        center.playCommand.isEnabled = false
        center.pauseCommand.isEnabled = false
        center.togglePlayPauseCommand.isEnabled = false
        center.changePlaybackPositionCommand.isEnabled = false
        center.skipForwardCommand.isEnabled = false
        center.skipBackwardCommand.isEnabled = false
        center.nextTrackCommand.isEnabled = false
        center.previousTrackCommand.isEnabled = false
    }

    private func updateNowPlaying() {
        guard didSetup else { return }
        let center = MPNowPlayingInfoCenter.default()
        guard state != .error else {
            clearNowPlaying()
            return
        }
        let elapsed = currentTimeSeconds()
        let safeElapsed = elapsed.isFinite && elapsed > 0 ? elapsed : max(0, position)
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: title,
            MPMediaItemPropertyArtist: source.record.name,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: safeElapsed,
            MPNowPlayingInfoPropertyPlaybackRate: isPlaying ? playbackSpeed : 0.0,
            MPNowPlayingInfoPropertyDefaultPlaybackRate: rate,
            MPNowPlayingInfoPropertyMediaType: NSNumber(value: MPNowPlayingInfoMediaType.video.rawValue)
        ]
        if duration > 0 { info[MPMediaItemPropertyPlaybackDuration] = duration }
        if let episode = currentEpisode, !episode.displayTitle.isEmpty {
            info[MPMediaItemPropertyAlbumTitle] = episode.displayTitle
        }
        center.nowPlayingInfo = info
        if #available(iOS 13.0, *) {
            center.playbackState = isPlaying ? .playing : (state == .ended ? .stopped : .paused)
        }
    }

    private func clearNowPlaying() {
        let center = MPNowPlayingInfoCenter.default()
        center.nowPlayingInfo = nil
        if #available(iOS 13.0, *) { center.playbackState = .stopped }
    }

    func toggleChrome() {
        chromeVisible.toggle()
    }

    func showChrome() {
        if !chromeVisible {
            chromeVisible = true
        }
    }

    func hideChrome() {
        guard chromeVisible else { return }
        chromeVisible = false
    }

    func toggleDanmaku() {
        danmakuEnabled.toggle()
        settings.update { $0.danmakuEnabled = danmakuEnabled }
    }

    func loadEpisodeInteractions() async {
        guard let ref = episodeReference else { return }
        let revision = loadRevision
        let reaction = likeRevision
        var cloudLiked: Bool?
        if source.usesLocalVideoLikes {
            let saved = try? await library.localVideoLiked(sourceId: source.record.id, ref: ref)
            guard didSetup, revision == loadRevision, reaction == likeRevision, !Task.isCancelled, episodeReference == ref, !liking else { return }
            episodeInteractions.liked = saved
        } else if source.supports(Cap.like), source.account.loggedIn,
                  source.hasEpisodeScopedSocial() || !ref.episodeId.isEmpty {
            cloudLiked = try? await source.likedAcrossPages(itemId: ref.itemId, vid: ref.episodeId)
            guard didSetup, revision == loadRevision, reaction == likeRevision, !Task.isCancelled, episodeReference == ref, !liking else { return }
            if let cloudLiked { episodeInteractions.liked = cloudLiked }
        }
        guard !Task.isCancelled, !ref.episodeId.isEmpty, source.supports(Cap.stats) else { return }
        let results = try? await source.stats(ids: [ref.itemId], vid: ref.episodeId)
        guard didSetup, revision == loadRevision, !Task.isCancelled, episodeReference == ref,
              let stats = results?[ref.itemId], reaction == likeRevision, !liking else { return }
        var values = stats.interactions.fillingMissing(from: episodeInteractions)
        if source.usesLocalVideoLikes { values.liked = episodeInteractions.liked; values.likes = nil }
        else if source.supports(Cap.like), source.account.loggedIn {
            values.liked = cloudLiked ?? episodeInteractions.liked
        }
        episodeInteractions = values
    }

    func toggleLike(_ reference: EpisodeReference) async {
        guard source.supports(Cap.like) || source.usesLocalVideoLikes,
              episodeReference == reference, !liking else { return }
        let revision = loadRevision
        let original = episodeInteractions
        let target = original.liked != true
        likeRevision &+= 1
        liking = true
        defer { if revision == loadRevision { liking = false; likeRevision &+= 1 } }
        episodeInteractions.applyLike(target)
        do {
            try await source.saveVideoLike(target, item: item, ref: reference,
                                           index: currentEpisode?.index ?? 0, library: library)
        } catch {
            guard didSetup, revision == loadRevision, episodeReference == reference else { return }
            episodeInteractions = original
            toast?.show((error as? SourceError)?.message ?? "点赞失败")
        }
    }

    func isLoggedIn() async -> Bool { source.account.loggedIn }

    func loadSeries() async {
        guard source.supports(Cap.album), !loadingSeries, series.isEmpty else { return }
        let itemId = item.id
        loadingSeries = true
        seriesError = nil
        defer { if item.id == itemId { loadingSeries = false } }
        var albumId = request.albumId
        if albumId.isEmpty, source.supports(Cap.detail), let detail = try? await source.detail(id: itemId) {
            albumId = detail.albumId
        }
        guard !Task.isCancelled, didSetup, item.id == itemId else { return }
        do {
            let result = try await source.album(itemId: itemId, albumId: albumId)
            guard !Task.isCancelled, didSetup, item.id == itemId else { return }
            series = result.otherWorks(excluding: itemId)
        } catch {
            guard !Task.isCancelled, didSetup, item.id == itemId,
                  (error as? SourceError)?.isUnsupported != true else { return }
            seriesError = (error as? SourceError)?.message ?? "作品系列加载失败"
        }
    }

    // MARK: - tracks and subtitles

    func refreshTrackChoices(for item: AVPlayerItem) {
        let asset = item.asset
        audioTrackMap.removeAll()
        embeddedSubtitleMap.removeAll()
        var audio: [PlayerTrackChoice] = []
        if let group = asset.mediaSelectionGroup(forMediaCharacteristic: .audible) {
            let current = item.currentMediaSelection.selectedMediaOption(in: group)
            for (index, option) in group.options.enumerated() {
                let id = "audio-\(index)"
                let label = option.displayName.isEmpty ? "音轨 \(index + 1)" : option.displayName
                audioTrackMap[id] = (group, option)
                audio.append(PlayerTrackChoice(id: id, label: label))
                if let current, current === option { selectedAudioTrackID = id }
            }
        }
        audioTrackChoices = audio
        if !preferredAudioTrackID.isEmpty, let entry = audioTrackMap[preferredAudioTrackID] {
            item.select(entry.1, in: entry.0)
            selectedAudioTrackID = preferredAudioTrackID
        } else if !audio.contains(where: { $0.id == selectedAudioTrackID }) {
            selectedAudioTrackID = audio.first?.id ?? ""
        }
        var subtitleSelected = preferredSubtitleTrackID.isEmpty ? selectedSubtitleTrackID : preferredSubtitleTrackID
        if let group = asset.mediaSelectionGroup(forMediaCharacteristic: .legible) {
            let current = item.currentMediaSelection.selectedMediaOption(in: group)
            for (index, option) in group.options.enumerated() {
                let id = "embedded-\(index)"
                let label = option.displayName.isEmpty ? "内嵌字幕 \(index + 1)" : option.displayName
                embeddedSubtitleMap[id] = (group, option)
                if let current, current === option { subtitleSelected = id }
            }
        }
        rebuildSubtitleChoices(preferred: subtitleSelected)
        if !preferredSubtitleTrackID.isEmpty,
           subtitleTrackChoices.contains(where: { $0.id == preferredSubtitleTrackID }) {
            selectSubtitleTrack(preferredSubtitleTrackID)
        }
    }

    private func rebuildSubtitleChoices(preferred: String? = nil) {
        var choices: [PlayerTrackChoice] = [PlayerTrackChoice(id: "subtitle-off", label: "关闭字幕")]
        let embedded = embeddedSubtitleMap.keys.sorted { lhs, rhs in
            (Int(lhs.replacingOccurrences(of: "embedded-", with: "")) ?? 0)
                < (Int(rhs.replacingOccurrences(of: "embedded-", with: "")) ?? 0)
        }
        for id in embedded {
            guard let entry = embeddedSubtitleMap[id] else { continue }
            let label = entry.1.displayName.isEmpty ? "内嵌字幕" : entry.1.displayName
            choices.append(PlayerTrackChoice(id: id, label: label))
        }
        for (index, track) in sidecarSubtitleTracks.enumerated() {
            let label = track.label.isEmpty ? "外挂字幕 \(index + 1)" : track.label
            choices.append(PlayerTrackChoice(id: "sidecar-\(index)", label: label))
        }
        subtitleTrackChoices = choices
        let candidate = preferred ?? (preferredSubtitleTrackID.isEmpty ? selectedSubtitleTrackID : preferredSubtitleTrackID)
        if choices.contains(where: { $0.id == candidate }) {
            selectedSubtitleTrackID = candidate
        } else if let sidecar = sidecarSubtitleIndex, sidecarSubtitleTracks.indices.contains(sidecar) {
            selectedSubtitleTrackID = "sidecar-\(sidecar)"
            sidecarSubtitleEnabled = true
        } else {
            selectedSubtitleTrackID = "subtitle-off"
            sidecarSubtitleEnabled = false
        }
    }

    func selectAudioTrack(_ id: String) {
        guard let (group, option) = audioTrackMap[id], let item = player?.currentItem else { return }
        item.select(option, in: group)
        selectedAudioTrackID = id
        preferredAudioTrackID = id
        applyAudioBoost()
    }

    func selectSubtitleTrack(_ id: String) {
        guard let item = player?.currentItem else { return }
        preferredSubtitleTrackID = id
        if id == "subtitle-off" {
            sidecarSubtitleEnabled = false
            selectedSubtitleTrackID = id
            if let group = embeddedSubtitleMap.values.first?.0 {
                item.select(nil, in: group)
            }
            return
        }
        if id.hasPrefix("sidecar-"), let index = Int(id.replacingOccurrences(of: "sidecar-", with: "")),
           sidecarSubtitleTracks.indices.contains(index) {
            selectedSubtitleTrackID = id
            sidecarSubtitleEnabled = true
            sidecarSubtitleIndex = index
            if let group = embeddedSubtitleMap.values.first?.0 {
                item.select(nil, in: group)
            }
            subtitleTask?.cancel()
            subtitleCues = []
            subtitleLabel = ""
            let track = sidecarSubtitleTracks[index]
            subtitleTask = Task { [weak self] in
                await self?.loadSidecarSubtitle(track: track)
            }
            return
        }
        if let (group, option) = embeddedSubtitleMap[id] {
            item.select(option, in: group)
            selectedSubtitleTrackID = id
            sidecarSubtitleEnabled = false
            sidecarSubtitleIndex = nil
        }
    }

    func prepareSubtitleTracks(plan: MediaPlan?, stream: Stream?) async {
        let tracks = SubtitleSupport.tracks(plan: plan, stream: stream)
        sidecarSubtitleTracks = tracks
        guard !tracks.isEmpty else {
            if selectedSubtitleTrackID.isEmpty { selectedSubtitleTrackID = "subtitle-off" }
            rebuildSubtitleChoices()
            return
        }
        let defaultIndex = tracks.firstIndex(where: { $0.isDefault }) ?? 0
        sidecarSubtitleIndex = defaultIndex
        if !preferredSubtitleTrackID.isEmpty {
            rebuildSubtitleChoices(preferred: preferredSubtitleTrackID)
            if preferredSubtitleTrackID == "subtitle-off" {
                selectedSubtitleTrackID = "subtitle-off"
                sidecarSubtitleEnabled = false
                return
            }
            if preferredSubtitleTrackID.hasPrefix("sidecar-"),
               let index = Int(preferredSubtitleTrackID.replacingOccurrences(of: "sidecar-", with: "")),
               tracks.indices.contains(index) {
                sidecarSubtitleIndex = index
                selectedSubtitleTrackID = preferredSubtitleTrackID
                sidecarSubtitleEnabled = true
                await loadSidecarSubtitle(track: tracks[index])
                return
            }
            if embeddedSubtitleMap[preferredSubtitleTrackID] != nil {
                selectSubtitleTrack(preferredSubtitleTrackID)
                return
            }
        }
        if selectedSubtitleTrackID.isEmpty || selectedSubtitleTrackID == "subtitle-off" {
            selectedSubtitleTrackID = "sidecar-\(defaultIndex)"
            sidecarSubtitleEnabled = true
        }
        rebuildSubtitleChoices()
        await loadSidecarSubtitle(track: tracks[defaultIndex])
    }

    private func loadSidecarSubtitle(track: SubtitleTrack) async {
        guard let url = URL(string: track.url),
              let scheme = url.scheme?.lowercased(), scheme == "http" || scheme == "https" else { return }
        let revision = loadRevision
        var headers = MediaRequestPolicy.shared.headers(for: url)
        if let planHeaders = plan?.mediaHeaders {
            for (key, value) in planHeaders { headers[key] = value }
        }
        guard let result = try? await BoundedHTTPFetcher.shared.fetch(
            url, limit: 4 * 1024 * 1024, timeout: 15, headers: headers
        ), (200...299).contains(result.1.statusCode), !result.0.isEmpty else { return }
        let text = String(data: result.0, encoding: .utf8)
            ?? String(data: result.0, encoding: .isoLatin1)
        guard let text, !Task.isCancelled, revision == loadRevision else { return }
        let cues = SubtitleSupport.parse(text)
        guard !Task.isCancelled, revision == loadRevision else { return }
        subtitleCues = cues
        subtitleLabel = track.label
    }

    // MARK: - danmaku

    private func prefetchNextDanmaku(episodeId: String, plan: MediaPlan) async {
        guard !episodeId.isEmpty, source.supports(Cap.danmaku) else { return }
        let sourceId = source.record.id
        if let cached = try? await library.cachedDanmaku(sourceId: sourceId, episodeId: episodeId),
           !cached.isEmpty {
            return
        }
        let seconds = Int(max(0, plan.durationMs) / 1000)
        guard let page = try? await source.danmaku(
            itemId: request.itemId, episodeId: episodeId,
            durationSec: seconds, offsetSec: 0, cursor: ""
        ), !Task.isCancelled, !page.items.isEmpty else { return }
        let lines = page.items.sorted { $0.time < $1.time }
        let payload: JSONObject = [
            "items": lines.map { line -> JSONObject in
                ["id": line.id, "t": line.time, "text": line.text, "color": line.color,
                 "mode": line.mode, "like_count": line.likeCount, "liked": line.liked,
                 "user_name": line.userName]
            },
            "next": page.next, "has_more": page.hasMore,
            "source": page.source.isEmpty ? "v2" : page.source, "notice": page.notice,
        ]
        if let json = jsonStringify(payload) {
            try? await library.cacheDanmaku(sourceId: sourceId, episodeId: episodeId, payload: json)
        }
    }

    func loadDanmaku() async {
        let episodeId = plan?.episodeId ?? playbackEpisodeID
        let revision = loadRevision
        guard source.supports(Cap.danmaku), !episodeId.isEmpty else { return }
        await EmojiStore.shared.ensure(source: source)
        var lines: [DanmakuLine] = []
        var seen = Set<String>()
        var cursor = ""
        var notice = ""
        var hasMore = true
        if let cached = try? await library.cachedDanmaku(sourceId: source.record.id, episodeId: episodeId),
           let object = parseJSONObject(cached) {
            guard !Task.isCancelled, revision == loadRevision else { return }
            let page = DanmakuPage.from(object)
            for line in page.items.sorted(by: { $0.time < $1.time }) {
                let key = "\(line.id)|\(line.time)|\(line.text)"
                if seen.insert(key).inserted { lines.append(line) }
            }
            notice = page.notice
            danmakuLines = lines
            danmakuNotice = notice
            let next = page.next.trimmingCharacters(in: .whitespacesAndNewlines)
            hasMore = page.hasMore && !next.isEmpty
            cursor = hasMore ? next : ""
            if !hasMore { return }
        }
        guard !Task.isCancelled, revision == loadRevision else { return }
        let seconds = Int(fpMillis(duration > 0 ? duration : Double(plan?.durationMs ?? 0) / 1000) / 1000)
        var pages = 0
        var lastNext = ""
        repeat {
            let page: DanmakuPage
            do {
                page = try await source.danmaku(
                    itemId: item.id, episodeId: episodeId, durationSec: seconds,
                    offsetSec: 0, cursor: cursor
                )
            } catch {
                if lines.isEmpty, let error = error as? SourceError, !error.isUnsupported {
                    danmakuNotice = error.message
                }
                break
            }
            guard !Task.isCancelled, revision == loadRevision else { return }
            pages += 1
            for line in page.items.sorted(by: { $0.time < $1.time }) {
                let key = "\(line.id)|\(line.time)|\(line.text)"
                if seen.insert(key).inserted { lines.append(line) }
            }
            lines.sort { $0.time < $1.time }
            danmakuLines = lines
            if !page.notice.isEmpty { notice = page.notice; danmakuNotice = notice }
            let next = page.next.trimmingCharacters(in: .whitespacesAndNewlines)
            hasMore = page.hasMore && !next.isEmpty && next != cursor && next != lastNext
            lastNext = next
            cursor = hasMore ? next : ""
        } while hasMore && pages < 32 && lines.count < 8000
        let payload: JSONObject = [
            "items": lines.map { line -> JSONObject in
                ["id": line.id, "t": line.time, "text": line.text, "color": line.color,
                 "mode": line.mode, "like_count": line.likeCount, "liked": line.liked,
                 "user_name": line.userName]
            },
            "next": cursor, "has_more": hasMore && !cursor.isEmpty,
            "source": "v2", "notice": notice,
        ]
        if let json = jsonStringify(payload) {
            try? await library.cacheDanmaku(sourceId: source.record.id, episodeId: episodeId, payload: json)
        }
    }

    func sendDanmaku(_ text: String) async -> Bool {
        danmakuSendNeedsLogin = false
        guard source.supports(Cap.danmakuSend), let episodeID = plan?.episodeId, !episodeID.isEmpty else { return false }
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return false }
        let offset = max(0, currentTimeSeconds())
        do {
            _ = try await source.sendDanmaku(
                itemId: item.id, episodeId: episodeID, text: trimmed,
                offsetSec: Int(offset)
            )
            let line = DanmakuLine(
                id: "local-\(Int(Date().timeIntervalSince1970 * 1000))",
                time: offset, text: trimmed, color: settings.settings.danmakuColor,
                mode: "scroll", likeCount: 0, liked: false, userName: "我"
            )
            danmakuLines.append(line)
            danmakuLines.sort { $0.time < $1.time }
            if !danmakuEnabled {
                danmakuEnabled = true
                settings.update { $0.danmakuEnabled = true }
            }
            toast?.show("弹幕已发送")
            return true
        } catch {
            let sourceError = error as? SourceError
            if sourceError?.needsLogin == true || sourceError?.message.contains("登录") == true {
                danmakuSendNeedsLogin = true
                return false
            }
            toast?.show(sourceError?.message ?? "弹幕发送失败")
            return false
        }
    }

    func currentTimeSeconds() -> Double {
        player?.currentTime().seconds ?? position
    }
}
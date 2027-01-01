import SwiftUI
import UIKit
import AVKit
import Combine

enum PlayerSheet: String, Identifiable {
    case quality, speed, episodes, danmaku, more, settings, danmakuSettings, comments, series, tracks, skip, together, aspect, sleep
    var id: String { rawValue }
}

private enum PlayerDragMode {
    case brightness, volume, seek, episode
}

struct PlayerScreen: View {
    let source: any SourceAdapter
    let library: LibraryStore
    @ObservedObject var settings: SettingsStore
    let request: PlaybackRequest

    @EnvironmentObject private var registry: SourceRegistry
    @EnvironmentObject private var toast: ToastCenter
    @EnvironmentObject private var auth: AuthGate
    @EnvironmentObject private var coordinator: PlayerCoordinator
    @EnvironmentObject private var navigation: NavigationCoordinator
    @EnvironmentObject private var network: NetworkMonitor
    @EnvironmentObject private var together: TogetherSession
    @EnvironmentObject private var sleepTimer: SleepTimerCenter
    @Environment(\.dismiss) private var dismiss
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var scenePhase

    @StateObject private var vm: PlayerViewModel
    @StateObject private var pip = PlayerPictureInPictureController()
    @StateObject private var downloadStore = DownloadStore.shared
    @State private var sheet: PlayerSheet?
    @State private var showDetail = false
    @State private var skipDraft: SeriesSkipOverride?
    @State private var pendingMobileDownload: (episodeId: String, index: Int, title: String)?
    @State private var hostSeekAt: Int64 = 0
    @State private var lastRemoteSeekAt: Int64 = 0
    @State private var pendingTogetherSeekMs: Int64 = -1
    @State private var lastTogetherSeekAt = Date.distantPast
    @State private var togetherStateInitialized = false
    @State private var togetherContentSyncPending = false
    @State private var togetherMismatchAt = Date.distantPast
    @State private var showLogin = false
    @State private var pendingLike: EpisodeReference?
    @State private var pendingFavorite: Item?
    @State private var pendingDanmakuDraft = ""
    @State private var danmakuDraftToRestore = ""
    @State private var commentReference: EpisodeReference?
    @State private var selectedWork: Item?
    @State private var pendingPlayback: PlaybackRequest?
    @State private var brightnessBefore: CGFloat = UIScreen.main.brightness
    @State private var brightnessSetByPlayer: CGFloat?
    @State private var landscape = false
    @State private var locked = false
    @State private var dragMode: PlayerDragMode?
    @State private var dragStart = 0.0
    @State private var dragSeekTarget = 0.0
    @State private var hudText: String?
    @State private var hudIcon = FpIcons.speed
    @State private var hudProgress: Double?
    @State private var hudTask: Task<Void, Never>?
    @State private var hideTask: Task<Void, Never>?
    @State private var backgroundPauseTask: Task<Void, Never>?
    @State private var resumeAfterDetail = false
    @State private var resumeAfterLogin = false
    @State private var resumeAfterComments = false
    @State private var seekScrub: Double?
    @State private var seekPastStart = false
    @GestureState private var boosting = false
    @GestureState private var holdDragTranslation: CGSize = .zero
    @State private var holdSpeed: Double = 2.0
    @State private var holdSpeedAdjusted = false
    @State private var speedLocked = false
    @Environment(\.accessibilityVoiceOverEnabled) private var voiceOver

    private let saveTimer = Timer.publish(every: 5, on: .main, in: .common).autoconnect()

    init(source: any SourceAdapter, library: LibraryStore, settings: SettingsStore,
         request: PlaybackRequest) {
        self.source = source
        self.library = library
        _settings = ObservedObject(wrappedValue: settings)
        self.request = request
        _vm = StateObject(wrappedValue: PlayerViewModel(
            source: source, library: library, settings: settings, request: request
        ))
    }

    @State private var displayedItem: ObjectIdentifier?

    var body: some View {
        playerSheets
    }

    // The body is split into stages so the type checker can handle the long
    // modifier chain. Each stage only adds modifiers on top of the previous one.
    private var playerCanvas: some View {
        GeometryReader { geo in
            ZStack {
                Color.black.ignoresSafeArea()
                PlayerLayerView(player: vm.player, gravity: playerGravity, onLayer: { layer in
                    Task { @MainActor in
                        guard let layer, let player = vm.player else {
                            pip.detach()
                            return
                        }
                        pip.attach(layer: layer, player: player, autoStart: settings.settings.autoPip)
                    }
                }) { item in
                    displayedItem = item.map { ObjectIdentifier($0) }
                    if let item { vm.playerFrameDisplayed(item) }
                }
                    .ignoresSafeArea()
                if vm.danmakuEnabled && source.supports(Cap.danmaku) && !vm.danmakuLines.isEmpty {
                    VStack(spacing: 0) {
                        DanmakuLayer(
                            lines: vm.danmakuLines,
                            timeProvider: { vm.currentTimeSeconds() },
                            settings: settings.settings,
                            playing: vm.isPlaying && scenePhase == .active,
                            rate: vm.playbackSpeed,
                            emojiMap: EmojiStore.shared.map(for: source.record.id)
                        )
                        .frame(height: max(120, geo.size.height * (settings.settings.danmakuAvoidOverlay ? 0.5 : 0.85)))
                        Spacer(minLength: 0)
                    }
                    .padding(.top, 4)
                    .allowsHitTesting(false)
                }
                if vm.sidecarSubtitleEnabled, !vm.subtitleCues.isEmpty, sheet == nil {
                    VStack {
                        Spacer()
                        PlayerSubtitleOverlay(clock: vm.clock, cues: vm.subtitleCues)
                    }
                    .padding(.horizontal, 24)
                    .padding(.bottom, vm.chromeVisible ? 78 : 30)
                    .allowsHitTesting(false)
                }
                if locked {
                    HStack {
                        FpIconButton(icon: FpIcons.unlock, label: "解锁", tint: .white) {
                            locked = false
                            bumpChrome()
                        }
                        Spacer()
                    }
                    .padding(.horizontal, 12).fpMediaShadow()
                } else if sheet == nil {
                    gestureLayer(size: geo.size)
                    Group {
                        if vm.chromeVisible {
                            FpMediaScrim().ignoresSafeArea().transition(.opacity)
                            chrome(width: geo.size.width).transition(.opacity)
                        }
                    }
                    .animation(FpMotion.animation(FpMotion.quick, reduceMotion: reduceMotion), value: vm.chromeVisible)
                    overlays
                }
                if !locked, sheet == nil, let hudText {
                    VStack(spacing: 8) {
                        HStack(spacing: FpSpacing.x2) {
                            Image(systemName: hudIcon).font(.system(size: 15, weight: .semibold))
                            Text(hudText).fpFont(.body).fontWeight(.semibold)
                        }
                        .foregroundStyle(.white)
                        .shadow(color: .black.opacity(0.35), radius: 4, y: 1)
                        if let hudProgress {
                            FpProgressLine(progress: min(1, max(0, hudProgress)),
                                           tint: .white, thickness: 3)
                                .frame(width: 148)
                        }
                    }
                    .padding(.horizontal, FpSpacing.x4)
                    .padding(.vertical, 10)
                    .frame(minHeight: 44)
                    .fpLiquidGlass(in: Capsule(), tint: Color.black.opacity(0.28))
                    // Long-press / seek / brightness HUDs stay near the bottom
                    // so they never cover the centre of the video picture.
                    .padding(.bottom, 84)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottom)
                    .allowsHitTesting(false)
                    .transition(.opacity)
                }
            }
        }
        .background(Color.black)
        .accessibilityHidden(sheet != nil)
        .overlay {
            GeometryReader { bounds in
                let edge: Edge = PlayerPanelLayout.isSide(bounds.size) ? .trailing : .bottom
                ZStack {
                    if let sheet {
                        PlayerModal(compact: sheet == .speed, close: closeSheet) {
                            sheetContent(sheet).id(sheet).transition(reduceMotion ? .identity : .opacity)
                        }
                        .transition(reduceMotion ? .identity : .move(edge: edge).combined(with: .opacity))
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .animation(FpMotion.animation(FpMotion.sheet, reduceMotion: reduceMotion), value: sheet)
            }
            .allowsHitTesting(sheet != nil)
        }
        .overlay { if !locked { FpToastOverlay(center: toast).allowsHitTesting(false) } }
        .environment(\.colorScheme, .dark)
        .tint(FpColor.cinemaAccent)
        .statusBar(hidden: true)
        .persistentSystemOverlays(.hidden)
    }

    private var playerLifecycle: some View {
        playerCanvas
        .onAppear {
            coordinator.setPlayerVisible(true)
            vm.setNetworkWiFi(network.isWiFi)
            vm.isTogetherGuest = together.isActive && !together.isHost
            vm.onUserSeek = { self.hostSeekAt = Int64(Date().timeIntervalSince1970 * 1000) }
            if let state = together.remoteState { applyTogetherState(state) }
        }
        .onChange(of: together.isActive) { active in
            vm.isTogetherGuest = active && !together.isHost
            if active && !together.isHost {
                speedLocked = false
                vm.setTemporaryRate(nil)
            }
            if !active {
                togetherStateInitialized = false
                pendingTogetherSeekMs = -1
                lastRemoteSeekAt = 0
            }
        }
        .onChange(of: together.isHost) { _ in
            vm.isTogetherGuest = together.isActive && !together.isHost
        }
        .onChange(of: together.remoteState) { state in
            if let state { applyTogetherState(state) }
        }
        .onChange(of: together.errorMessage) { message in
            if !message.isEmpty { toast.show(message) }
        }
        .confirmationDialog("使用移动网络下载？", isPresented: Binding(
            get: { pendingMobileDownload != nil },
            set: { if !$0 { pendingMobileDownload = nil } }
        )) {
            Button("继续下载") {
                settings.update { $0.mobileDownloadNoticeSeen = true }
                if let pending = pendingMobileDownload {
                    pendingMobileDownload = nil
                    downloadStore.enqueue(source: source, item: vm.item,
                                          episodeId: pending.episodeId,
                                          episodeIndex: pending.index,
                                          episodeTitle: pending.title)
                    toast.show("已加入离线下载")
                    closeSheet()
                }
            }
            Button("取消", role: .cancel) { pendingMobileDownload = nil }
        } message: {
            Text("当前未连接 Wi-Fi，下载会消耗移动数据流量。")
        }
        .task(id: togetherTaskKey) {
            await runTogetherHostTicker()
        }
        .task {
            brightnessBefore = UIScreen.main.brightness
            PlaybackEngine.holdIdleTimer("player")
            pip.onRestore = { [weak model = vm] in
                Task { @MainActor in model?.showChrome() }
            }
            if UIDevice.current.userInterfaceIdiom == .phone {
                OrientationController.lockPortrait()
            }
            vm.setSceneActive(scenePhase == .active)
            await vm.start(toast: toast)
            bumpChrome()
        }
        .task(id: vm.request.itemId) {
            guard request.offlineItem == nil, registry.active === source, source.supports(Cap.album) else { return }
            // Let the episode resolve first; switching episodes should not cancel a series lookup.
            do { try await Task.sleep(nanoseconds: 350_000_000) } catch { return }
            await vm.loadSeries()
        }
        .task(id: "\(vm.item.id)|\(registry.account.loggedIn)|\(registry.account.userId)") {
            if request.offlineItem == nil, source.usesCloudCollections, registry.account.loggedIn {
                await registry.refreshCloudFavorite(source: source, itemId: vm.item.id)
            }
        }
        .onDisappear {
            backgroundPauseTask?.cancel()
            backgroundPauseTask = nil
            hideTask?.cancel()
            hudTask?.cancel()
            pip.onRestore = nil
            pip.detach()
            vm.isTogetherGuest = false
            vm.onUserSeek = nil
            if together.isActive { together.stop() }
            vm.stop()
            coordinator.setPlayerVisible(false)
            PlaybackEngine.releaseIdleTimer("player")
            if let playerSet = brightnessSetByPlayer,
               abs(UIScreen.main.brightness - playerSet) < 0.03 {
                UIScreen.main.brightness = brightnessBefore
            }
            brightnessSetByPlayer = nil
            OrientationController.restoreDefault()
        }
        .onChange(of: scenePhase) { phase in
            if phase == .active {
                backgroundPauseTask?.cancel()
                backgroundPauseTask = nil
                if pip.isActive, !pip.lastStopWasRestore { pip.stop() }
                vm.setSceneActive(true)
                reapplySpeedLockIfNeeded()
            } else if phase == .background {
                hideTask?.cancel()
                hudTask?.cancel()
                hudText = nil
                hudProgress = nil
                dragMode = nil
                seekScrub = nil
                vm.setTemporaryRate(nil)
                vm.flushProgress()
                if !pip.isActive {
                    if settings.settings.autoPip, !locked, !vm.isTogetherGuest, vm.hasPlaybackIntent, pip.isPossible {
                        pip.start()
                        backgroundPauseTask?.cancel()
                        backgroundPauseTask = Task { @MainActor in
                            // Wait for the PiP delegate instead of pausing on a
                            // fixed 450 ms guess that can race a slow handoff.
                            for _ in 0..<25 {
                                do { try await Task.sleep(nanoseconds: 120_000_000) } catch { return }
                                if Task.isCancelled || pip.isActive { return }
                                if !pip.isStarting { break }
                            }
                            if !pip.isActive { vm.setSceneActive(false) }
                        }
                    } else {
                        vm.setSceneActive(false)
                    }
                }
            } else {
                hideTask?.cancel()
                hudTask?.cancel()
                hudText = nil
                hudProgress = nil
                dragMode = nil
                seekScrub = nil
                vm.showChrome()
            }
            reapplySpeedLockIfNeeded()
        }
    }

    private var playerObservers: some View {
        playerLifecycle
        .onChange(of: pip.isActive) { active in
            vm.setPictureInPictureActive(active)
            if active {
                backgroundPauseTask?.cancel()
                backgroundPauseTask = nil
                hideTask?.cancel()
                if scenePhase != .active { vm.resumeForPictureInPicture() }
            } else if !pip.lastStopWasRestore {
                // PiP closed by the user (not restored): pause explicitly.
                // Routing through setSceneActive(false) kept audio playing when
                // backgroundPlay is enabled.
                backgroundPauseTask?.cancel()
                backgroundPauseTask = nil
                vm.pauseAfterPictureInPictureClosed()
            } else if scenePhase == .active {
                vm.setSceneActive(true)
            }
            reapplySpeedLockIfNeeded()
        }
        .onChange(of: pip.failureCount) { _ in
            toast.show("无法进入画中画")
        }
        .onChange(of: settings.settings.audioBoost) { _ in
            vm.applyAudioBoost()
        }
    }

    private var playerObservers2: some View {
        playerObservers
        .onChange(of: vm.player == nil) { isNil in
            if isNil { pip.detach() }
        }
        .onChange(of: settings.settings.autoPip) { enabled in
            pip.updateAutoStart(enabled)
        }
        .onChange(of: vm.isPlaying) { playing in
            if playing {
                reapplySpeedLockIfNeeded()
                if vm.takeAutomaticTransition() {
                    // Seamless auto-next keeps the chrome hidden.
                    hideTask?.cancel()
                } else if vm.chromeVisible {
                    bumpChrome()
                } else {
                    hideTask?.cancel()
                }
            } else {
                hideTask?.cancel()
                guard !vm.isAutomaticTransition else { return }
                if vm.state == .error || vm.state == .ended {
                    vm.showChrome()
                } else if vm.chromeVisible {
                    scheduleChromeHide()
                }
            }
        }
        .onChange(of: boosting) { held in
            if held && vm.isPlaying && !vm.isTogetherGuest {
                hideTask?.cancel()
                holdSpeed = 2.0
                holdSpeedAdjusted = false
                vm.setTemporaryRate(2)
                showHUD(speedLocked ? "2× 已锁定 · 下滑退出" : "2× 倍速 · 横滑调速 · 上滑锁定",
                        icon: FpIcons.speed, progress: (2.0 - 1.0) / 2.0)
            } else if speedLocked, !vm.isTogetherGuest {
                vm.setTemporaryRate(2)
                hideHUDSoon()
                if vm.chromeVisible { bumpChrome() }
            } else {
                vm.setTemporaryRate(nil)
                hideHUDSoon()
                if vm.chromeVisible { bumpChrome() }
            }
        }
        .onChange(of: holdDragTranslation) { translation in
            guard boosting, vm.isPlaying, !vm.isTogetherGuest else { return }
            if speedLocked, translation.height > 48 {
                showHUD("松开退出 2× 倍速", icon: FpIcons.speed)
                return
            }
            if !speedLocked, translation.height < -48 {
                showHUD("松开锁定 2× 倍速", icon: FpIcons.speed)
                return
            }
            let horizontal = Double(translation.width)
            if abs(horizontal) < 8 { return }
            let raw = horizontal / 120.0
            let stepped = ((2.0 + raw) * 4).rounded() / 4
            holdSpeed = min(3.0, max(1.0, stepped))
            holdSpeedAdjusted = true
            vm.setTemporaryRate(holdSpeed)
            let label = holdSpeed <= 1.001 ? "1× 默认倍速 · 上滑锁定"
                : String(format: "%.3g× 倍速 · 上滑锁定", holdSpeed)
            showHUD(label, icon: FpIcons.speed, progress: (holdSpeed - 1.0) / 2.0)
        }
        .onChange(of: vm.currentEpisode?.id) { _ in
            // Android keeps the 2× lock across episode changes; only the
            // temporary seek/past-end state belongs to the old episode.
            seekPastStart = false
            reapplySpeedLockIfNeeded()
        }
        .onChange(of: vm.state) { state in
            if state == .error || state == .ended || state == .opening {
                seekScrub = nil
                if state == .error || (!vm.isAutomaticTransition && !vm.episodeTransitionActive) {
                    hideTask?.cancel()
                    if state == .error {
                        vm.cancelAutomaticTransition()
                        if pip.isActive { pip.stop() }
                    }
                    vm.showChrome()
                    scheduleChromeHide()
                }
            }
            if state == .buffering || state == .ready || state == .playing {
                reapplySpeedLockIfNeeded()
            }
        }
        .onChange(of: sheet) { value in
            if value == nil { bumpChrome() } else { hideTask?.cancel() }
        }
        .onChange(of: vm.canChangeQuality) { available in
            if !available && sheet == .quality { closeSheet() }
        }
    }

    private var playerSheets: some View {
        playerObservers2
        .onChange(of: network.isWiFi) { wifi in
            vm.setNetworkWiFi(wifi)
        }
        .onChange(of: network.generation) { _ in
            vm.setNetworkWiFi(network.isWiFi)
            vm.networkChanged()
        }
        .onReceive(saveTimer) { _ in
            vm.saveProgress()
        }
        .onReceive(NotificationCenter.default.publisher(for: .fpSleepTimerFired)) { _ in
            closePlayer()
        }
        .sheet(isPresented: $showDetail, onDismiss: {
            selectedWork = nil
            Task { await vm.loadEpisodeInteractions() }
            if let selection = pendingPlayback {
                pendingPlayback = nil
                resumeAfterDetail = false
                vm.playFromDetail(selection)
                bumpChrome()
            } else if resumeAfterDetail {
                resumeAfterDetail = false
                vm.resumePlayback()
                bumpChrome()
            } else {
                resumeAfterDetail = false
            }
        }) {
            let work = selectedWork ?? vm.item
            NavigationStack {
                DetailView(
                    source: source, library: library, itemId: work.id,
                    initialTitle: work.title, initialCover: work.cover, itemType: work.type,
                    onPlay: { selection in
                        pendingPlayback = selection
                        showDetail = false
                    }
                )
                .background(FpSwipeBackEnabler().frame(width: 0, height: 0))
            }
            .environmentObject(registry)
            .environmentObject(library)
            .environmentObject(toast)
            .environmentObject(coordinator)
            .environmentObject(auth)
            .environmentObject(navigation)
        }
        .sheet(isPresented: $showLogin, onDismiss: {
            pendingLike = nil
            pendingFavorite = nil
            pendingDanmakuDraft = ""
            if resumeAfterLogin {
                resumeAfterLogin = false
                vm.resumePlayback()
                bumpChrome()
            }
        }) {
            LoginSheet(
                source: source,
                onSuccess: {
                    if let ref = pendingLike {
                        pendingLike = nil
                        Task { await vm.toggleLike(ref) }
                    }
                    if let item = pendingFavorite, vm.item.id == item.id {
                        pendingFavorite = nil
                        Task { await registry.toggleCloudFavorite(source: source, item: item, toast: toast) }
                    }
                    if !pendingDanmakuDraft.isEmpty {
                        danmakuDraftToRestore = pendingDanmakuDraft
                        pendingDanmakuDraft = ""
                        DispatchQueue.main.async { sheet = .danmaku }
                    }
                    showLogin = false
                },
                onCancel: {
                    pendingLike = nil
                    pendingFavorite = nil
                    pendingDanmakuDraft = ""
                    showLogin = false
                }
            )
            .environmentObject(registry)
            .environmentObject(toast)
            .presentationDetents([.large])
        }
    }

    // MARK: - chrome

    private var canSelectEpisodes: Bool {
        source.supports(Cap.episodes) && (vm.episodes.count > 1 || vm.request.episodeCount > 1
            || !vm.episodeCursor.isEmpty || vm.loadingEpisodes || vm.episodesError != nil)
    }

    private var hasWorkSeries: Bool {
        registry.active === source && source.supports(Cap.album) && !vm.series.isEmpty
    }

    private var seriesEntryAvailable: Bool {
        registry.active === source && source.supports(Cap.album)
            && (vm.loadingSeries || vm.seriesError != nil || !vm.series.isEmpty)
    }

    private var seriesGridColumns: [GridItem] {
        let landscape = source.uiManifest.display.landscape()
        return [GridItem(.adaptive(minimum: landscape ? 168 : 104,
                                   maximum: landscape ? 300 : 176),
                         spacing: FpSpacing.x3, alignment: .top)]
    }

    private var canOpenEpisodePicker: Bool { canSelectEpisodes || hasWorkSeries }

    private func chrome(width: CGFloat) -> some View {
        VStack(spacing: 0) {
            topChrome
            Spacer(minLength: 0)
            bottomChrome(width: width)
        }
        .overlay {
            if vm.state != .error {
                HStack {
                    FpIconButton(icon: FpIcons.lock, label: "锁定屏幕", tint: .white) {
                        hideTask?.cancel()
                        hudTask?.cancel()
                        hudText = nil
                        hudProgress = nil
                        seekScrub = nil
                        dragMode = nil
                        if !speedLocked { vm.setTemporaryRate(nil) }
                        locked = true
                    }
                    Spacer()
                    if canOpenEpisodePicker {
                        FpIconButton(icon: FpIcons.list, label: "选集", tint: .white) { sheet = .episodes }
                    }
                }
                .padding(.horizontal, 12)
            }
        }
        .fpMediaShadow()
    }

    private var topChrome: some View {
        VStack(spacing: 0) {
            HStack(spacing: FpSpacing.x1) {
                Button {
                    if landscape { toggleFullscreen() } else { closePlayer() }
                } label: {
                    Image(systemName: FpIcons.back)
                        .font(.system(size: 20, weight: .semibold))
                        .foregroundStyle(.white)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(FpCardButtonStyle())
                .accessibilityLabel(landscape ? "退出横屏" : "返回")
                if source.supports(Cap.detail) {
                    Button {
                        resumeAfterDetail = vm.hasPlaybackIntent
                        vm.pause()
                        showDetail = true
                    } label: {
                        playerTitleLabel
                    }
                    .buttonStyle(FpCardButtonStyle())
                    .accessibilityLabel(playerTitleAccessibilityLabel)
                    .accessibilityIdentifier("player-title")
                    .accessibilityHint("查看详情")
                } else {
                    playerTitleLabel
                        .accessibilityElement(children: .combine)
                        .accessibilityLabel(playerTitleAccessibilityLabel)
                        .accessibilityIdentifier("player-title")
                }
                Spacer(minLength: 4)
                FpAirPlayRouteButton()
                    .frame(width: 44, height: 44)
                    .accessibilityLabel("隔空播放")
                if (pip.isPossible || pip.isActive) && !vm.isTogetherGuest {
                    Button {
                        if pip.isActive { pip.stop() } else { pip.start() }
                        bumpChrome()
                    } label: {
                        Image(systemName: pip.isActive ? FpIcons.pipExit : FpIcons.pip)
                            .font(.system(size: 18, weight: .semibold))
                            .foregroundStyle(.white)
                            .frame(width: 44, height: 44)
                                .contentShape(Rectangle())
                    }
                    .buttonStyle(FpCardButtonStyle())
                    .accessibilityLabel(pip.isActive ? "退出画中画" : "画中画")
                }
                if source.supports(Cap.danmaku) {
                    Button {
                        vm.toggleDanmaku()
                        bumpChrome()
                    } label: {
                        Image(systemName: FpIcons.danmaku)
                            .font(.system(size: 18, weight: .semibold))
                            .foregroundStyle(vm.danmakuEnabled ? FpColor.cinemaAccent : .white.opacity(0.55))
                            .frame(width: 44, height: 44)
                                .contentShape(Rectangle())
                    }
                    .buttonStyle(FpCardButtonStyle())
                    .accessibilityLabel(vm.danmakuEnabled ? "关闭弹幕" : "打开弹幕")
                    .accessibilityAddTraits(vm.danmakuEnabled ? .isSelected : [])
                }
                Button {
                    sheet = .more
                    bumpChrome()
                } label: {
                    Image(systemName: FpIcons.more)
                        .font(.system(size: 19, weight: .semibold))
                        .foregroundStyle(.white)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(FpCardButtonStyle())
                .accessibilityLabel("更多")
                .accessibilityIdentifier("player-more")
            }
            .padding(.horizontal, 4).padding(.vertical, 6)
            .padding(.horizontal, 12).padding(.top, 4)
        }
    }

    private func bottomChrome(width: CGFloat) -> some View {
        HStack(spacing: 0) {
            if vm.state != .opening && vm.state != .error {
                if width >= 418 && vm.canGoPrevious { previousButton }
                transportButton(icon: vm.showsPauseControl ? FpIcons.pause : FpIcons.play,
                                label: vm.showsPauseControl ? "暂停" : "播放", enabled: true) {
                    vm.playPause(); bumpChrome()
                }
                if width >= 350 && vm.canGoNext { nextButton }
            }
            if vm.duration > 0 && vm.state != .opening && vm.state != .error {
                timeline
            } else { Spacer(minLength: 0) }
            if width >= 620 { options }
            if UIDevice.current.userInterfaceIdiom == .phone {
                FpIconButton(icon: landscape ? FpIcons.fullscreenExit : FpIcons.fullscreen,
                             label: landscape ? "退出横屏" : "横屏播放", tint: .white) {
                    toggleFullscreen()
                    bumpChrome()
                }
            }
        }
        .frame(maxWidth: 1000)
        .padding(.horizontal, 8).padding(.bottom, 4)
    }

    private var timeline: some View {
        PlayerTimeline(
            clock: vm.clock,
            duration: vm.duration,
            thumbs: vm.plan?.thumbs,
            durationMs: vm.plan?.durationMs ?? Int64((vm.duration * 1000).rounded()),
            seekScrub: $seekScrub,
            onScrub: { value in
                hideTask?.cancel()
                seekScrub = vm.duration > 0 ? value * vm.duration : 0
            },
            onCommit: { value in
                seekScrub = nil
                vm.seek(to: vm.duration > 0 ? value * vm.duration : 0)
                bumpChrome()
            },
            onCancel: {
                guard seekScrub != nil else { return }
                seekScrub = nil
                bumpChrome()
            }
        )
    }

    private var previousButton: some View {
        transportButton(icon: FpIcons.previous, label: "上一集", enabled: true) {
            sheet = nil
            vm.previousEpisode(); bumpChrome()
        }
    }

    private var nextButton: some View {
        transportButton(icon: FpIcons.next, label: "下一集", enabled: true) {
            sheet = nil
            Task { await vm.nextEpisode(manual: true) }
            bumpChrome()
        }
    }

    private var options: some View {
        HStack(spacing: 8) {
            Button {
                if speedLocked {
                    speedLocked = false
                    vm.setTemporaryRate(nil)
                    toast.show("已解除倍速锁定")
                } else {
                    sheet = .speed
                }
            } label: {
                Text(String(format: "%.3g×", vm.playbackSpeed))
                    .foregroundStyle(speedLocked ? FpColor.cinemaAccent : .white)
                    .frame(minWidth: 44, minHeight: 44).contentShape(Rectangle())
            }
            .accessibilityLabel(speedLocked ? "倍速已锁定，轻点解锁" : "倍速")
            .accessibilityValue(String(format: "%.3g 倍", vm.playbackSpeed))
            if vm.canChangeQuality {
                Button { sheet = .quality } label: {
                    Text(vm.qualityLabel.isEmpty ? "清晰度" : vm.qualityLabel)
                        .lineLimit(1).minimumScaleFactor(0.7)
                        .frame(minWidth: 60, minHeight: 44).contentShape(Rectangle())
                }
                .accessibilityLabel("清晰度")
                .accessibilityValue(vm.qualityLabel.isEmpty ? "当前分辨率尚未可用" : vm.qualityLabel)
            } else if !vm.qualityLabel.isEmpty {
                Text(vm.qualityLabel)
                    .lineLimit(1).minimumScaleFactor(0.7)
                    .frame(minWidth: 60, minHeight: 44)
                    .accessibilityLabel("当前清晰度 \(vm.qualityLabel)")
            }
        }
        .fpFont(.body).foregroundStyle(.white).buttonStyle(FpCardButtonStyle())
        .fixedSize(horizontal: true, vertical: false)
    }

    @ViewBuilder
    private var interactionRow: some View {
        if let reference = vm.episodeReference {
            HStack(spacing: 4) {
                if source.supportsCloudCollections {
                    let item = vm.item
                    FpActionRailButton(icon: FpIcons.bookmark, label: "收藏作品", active: registry.isCloudFavorite(item)) {
                        if !registry.account.loggedIn {
                            resumeAfterLogin = vm.hasPlaybackIntent
                            vm.pause()
                            pendingFavorite = item
                            sheet = nil
                            showLogin = true
                        } else {
                            Task { await registry.toggleCloudFavorite(source: source, item: item, toast: toast) }
                        }
                    }
                    .disabled(registry.cloudFavoriteRequests[item.id] != nil)
                }
                if source.supports(Cap.like) || source.usesLocalVideoLikes {
                    FpActionRailButton(icon: FpIcons.heart, label: source.usesLocalVideoLikes ? "本机点赞" : "点赞",
                                       count: source.usesLocalVideoLikes ? "本机" : vm.episodeInteractions.likes.map(fpCompact) ?? "",
                                       active: vm.episodeInteractions.liked == true) {
                        if source.videoLikeNeedsLogin && !registry.account.loggedIn {
                            resumeAfterLogin = vm.hasPlaybackIntent
                            vm.pause()
                            pendingLike = reference
                            sheet = nil
                            showLogin = true
                        } else { Task { await vm.toggleLike(reference) } }
                    }
                    .disabled(vm.liking)
                }
                if source.supports(Cap.comments)
                    && (!source.detailCommentsRequireEpisode() || !reference.episodeId.isEmpty) {
                    FpActionRailButton(icon: FpIcons.comment,
                                       label: source.detailCommentsKind() == "review" ? "剧评" : "本集评论",
                                       count: vm.episodeInteractions.comments.map(fpCompact) ?? "") {
                        resumeAfterComments = vm.hasPlaybackIntent
                        vm.pause()
                        commentReference = reference
                        sheet = .comments
                    }
                }
                Spacer(minLength: 0)
            }
            .padding(.top, 4)
        }
    }

    private func transportButton(icon: String, label: String, enabled: Bool,
                                 action: @escaping () -> Void) -> some View {
        let primary = icon == FpIcons.play || icon == FpIcons.pause
        return Button(action: action) {
            Image(systemName: primary ? icon + ".fill" : icon)
                .font(.system(size: primary ? 28 : 20, weight: .medium))
                .foregroundStyle(.white.opacity(enabled ? 1 : 0.4))
                .frame(width: 44, height: 48).contentShape(Rectangle())
        }
        .buttonStyle(FpCardButtonStyle())
        .disabled(!enabled)
        .accessibilityLabel(label)
    }

    // MARK: - gesture layer

    private func gestureLayer(size: CGSize) -> some View {
        Color.clear
            .contentShape(Rectangle())
            .gesture(
                ExclusiveGesture(SpatialTapGesture(count: 2), SpatialTapGesture(count: 1))
                    .onEnded { value in
                        switch value {
                        case .first(let tap):
                            handleDoubleTap(tap.location, size: size)
                        case .second(_):
                            toggleChrome()
                        }
                    }
            )
            .simultaneousGesture(
                DragGesture(minimumDistance: 22)
                    .onChanged { value in
                        handleDragChanged(value, size: size)
                    }
                    .onEnded { value in
                        handleDragEnded(value, size: size)
                    }
            )
            .simultaneousGesture(
                MagnificationGesture()
                    .onEnded { scale in
                        guard !locked, sheet == nil else { return }
                        let next: String
                        if scale > 1.15 {
                            next = settings.settings.playerAspect == "zoom" ? "fill" : "zoom"
                        } else if scale < 0.85 {
                            next = "fit"
                        } else {
                            return
                        }
                        settings.update { $0.playerAspect = next }
                        showHUD(aspectTitle(next), icon: FpIcons.fullscreen)
                        hideHUDSoon()
                    }
            )
            .simultaneousGesture(
                LongPressGesture(minimumDuration: 0.35, maximumDistance: 28)
                    .sequenced(before: DragGesture(minimumDistance: 0))
                    .updating($boosting) { value, state, _ in
                        if case .second(true, _) = value { state = true }
                    }
                    .updating($holdDragTranslation) { value, state, _ in
                        if case .second(true, let drag) = value {
                            state = drag?.translation ?? .zero
                        }
                    }
                    .onEnded { value in
                        guard !vm.isTogetherGuest, vm.isPlaying,
                              case .second(true, let drag) = value, let drag else { return }
                        if speedLocked, drag.translation.height > 48 {
                            speedLocked = false
                            holdSpeed = 2.0
                            holdSpeedAdjusted = false
                            vm.setTemporaryRate(nil)
                            showHUD("已退出 2× 倍速", icon: FpIcons.speed)
                            hideHUDSoon()
                        } else if !speedLocked, drag.translation.height < -48 {
                            speedLocked = true
                            holdSpeed = 2.0
                            holdSpeedAdjusted = false
                            vm.setTemporaryRate(2)
                            showHUD("2× 已锁定", icon: FpIcons.speed)
                            hideHUDSoon()
                        } else if speedLocked {
                            holdSpeedAdjusted = false
                            showHUD("2× 已锁定 · 下滑退出", icon: FpIcons.speed)
                            hideHUDSoon()
                        } else if holdSpeedAdjusted || abs(drag.translation.width) > 24 {
                            let chosen = holdSpeed
                            vm.setRate(chosen)
                            // Apply the committed speed and restore temporary
                            // hold state in either gesture-state ordering.
                            vm.setTemporaryRate(nil)
                            holdSpeedAdjusted = false
                            let label = chosen <= 1.001 ? "已切换为 1× 默认倍速"
                                : String(format: "已切换为 %.3g× 倍速", chosen)
                            showHUD(label, icon: FpIcons.speed)
                            hideHUDSoon()
                        } else {
                            hideHUDSoon()
                        }
                    }
            )
    }

    /// Status-bar / notch and home-indicator bands reserved for iOS system
    /// gestures. Keeping them out of player gestures stops system swipes from
    /// changing brightness, seeking or switching episodes.
    private var topGestureGuard: CGFloat {
        let inset = (UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
            .flatMap(\.windows).first { $0.isKeyWindow }?.safeAreaInsets.top) ?? 0
        return max(44, inset + 12)
    }

    private var bottomChromeInset: CGFloat {
        (UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
            .flatMap(\.windows).first { $0.isKeyWindow }?.safeAreaInsets.bottom) ?? 0
    }

    private var bottomGestureGuard: CGFloat {
        max(20, bottomChromeInset + 12)
    }

    private func handleDoubleTap(_ point: CGPoint, size: CGSize) {
        if point.y < topGestureGuard || point.y > size.height - bottomGestureGuard {
            toggleChrome()
            return
        }
        if settings.settings.doubleTapAction == "playPause" {
            vm.playPause()
            bumpChrome()
            return
        }
        let third = size.width / 3
        if point.x < third {
            vm.seekDelta(-seekStep)
            showHUD("快退 \(Int(seekStep)) 秒", icon: FpIcons.rewind)
            hideHUDSoon()
        } else if point.x > third * 2 {
            vm.seekDelta(seekStep)
            showHUD("快进 \(Int(seekStep)) 秒", icon: FpIcons.forward)
            hideHUDSoon()
        } else {
            vm.playPause()
            bumpChrome()
        }
    }

    private func handleDragChanged(_ value: DragGesture.Value, size: CGSize) {
        guard !boosting else { return }
        if dragMode == nil {
            if value.startLocation.y < topGestureGuard
                || value.startLocation.y > size.height - bottomGestureGuard { return }
            let dx = value.translation.width
            let dy = value.translation.height
            if abs(dx) > abs(dy) {
                dragMode = .seek
                dragStart = vm.position
                seekPastStart = false
            } else if source.presentsShortDramaFeed {
                dragMode = .episode
            } else if value.startLocation.x < size.width / 2 {
                dragMode = .brightness
                dragStart = Double(UIScreen.main.brightness)
            } else {
                dragMode = .volume
                dragStart = Double(vm.volume)
            }
            if vm.chromeVisible { vm.hideChrome() }
        }
        guard let mode = dragMode else { return }
        let dy = value.translation.height
        let dx = value.translation.width
        switch mode {
        case .brightness:
            let next = min(1, max(0, dragStart - Double(dy / size.height)))
            UIScreen.main.brightness = CGFloat(next)
            brightnessSetByPlayer = CGFloat(next)
            showHUD("亮度 \(Int(next * 100))%", icon: FpIcons.sun, progress: next)
        case .volume:
            let next = min(1, max(0, dragStart - Double(dy / size.height)))
            vm.setVolume(Float(next))
            showHUD("音量 \(Int(next * 100))%", icon: FpIcons.volume, progress: next)
        case .seek:
            let span = min(180, max(30, vm.duration * 0.5))
            let delta = Double(dx / size.width) * span
            let raw = dragStart + delta
            if raw < 0, vm.canGoPrevious {
                seekPastStart = true
                dragSeekTarget = 0
                showHUD("松开切换上一集", icon: FpIcons.previous)
            } else {
                seekPastStart = false
                dragSeekTarget = min(max(0, raw), max(0, vm.duration))
                showHUD(
                    "\(fpDuration(fpMillis(dragSeekTarget))) / \(fpDuration(fpMillis(vm.duration)))",
                    icon: FpIcons.forward,
                    progress: vm.duration > 0 ? dragSeekTarget / vm.duration : nil
                )
            }
        case .episode:
            if abs(dy) > 42 {
                showHUD(dy < 0 ? "松开切换下一集" : "松开切换上一集", icon: dy < 0 ? FpIcons.next : FpIcons.previous)
            }
        }
    }

    private func handleDragEnded(_ value: DragGesture.Value, size: CGSize) {
        let mode = dragMode
        let pastStart = seekPastStart
        dragMode = nil
        seekPastStart = false
        if !boosting { hideHUDSoon() }
        if !vm.isPlaying && vm.chromeVisible { scheduleChromeHide() }
        guard let mode else { return }
        switch mode {
        case .seek:
            if pastStart, vm.canGoPrevious {
                vm.previousEpisode()
            } else {
                vm.seek(to: dragSeekTarget)
            }
        case .episode:
            if value.translation.height < -60, vm.canGoNext {
                Task { await vm.nextEpisode(manual: true) }
            } else if value.translation.height > 60, vm.canGoPrevious {
                vm.previousEpisode()
            }
        default:
            break
        }
    }

    private func reapplySpeedLockIfNeeded() {
        guard speedLocked, !vm.isTogetherGuest else { return }
        if abs(vm.playbackSpeed - 2) > 0.01 {
            vm.setTemporaryRate(2)
        }
    }

    private func showHUD(_ text: String, icon: String, progress: Double? = nil) {
        hudTask?.cancel()
        hudIcon = icon
        hudText = text
        hudProgress = progress
    }

    private func hideHUDSoon() {
        hudTask?.cancel()
        hudTask = Task {
            try? await Task.sleep(nanoseconds: 700_000_000)
            guard !Task.isCancelled else { return }
            await MainActor.run {
                hudText = nil
                hudProgress = nil
            }
        }
    }

    // MARK: - overlays

    @ViewBuilder
    private var overlays: some View {
        if vm.state == .error, let error = vm.error {
            VStack(spacing: FpSpacing.x4) {
                Image(systemName: FpIcons.warning)
                    .font(.system(size: 36))
                    .foregroundStyle(FpColor.cinemaText)
                    .accessibilityHidden(true)
                Text("当前线路播放失败")
                    .fpFont(.title).foregroundStyle(FpColor.cinemaText)
                    .accessibilityAddTraits(.isHeader)
                Text(error)
                    .fpFont(.body).foregroundStyle(FpColor.cinemaText2)
                    .multilineTextAlignment(.center)
                    .lineLimit(4)
                    .fixedSize(horizontal: false, vertical: true)
                HStack(spacing: FpSpacing.x2) {
                    Button("重试") { vm.retry(); bumpChrome() }
                        .buttonStyle(FpPrimaryButtonStyle(compact: true))
                    if vm.canChangeQuality {
                        Button("换清晰度") { sheet = .quality }
                            .buttonStyle(FpSecondaryButtonStyle(compact: true))
                    }
                    Button("返回") { closePlayer() }
                        .buttonStyle(FpSecondaryButtonStyle(compact: true))
                }
            }
            .padding(FpSpacing.x5)
            .frame(maxWidth: 420)
            .fpLiquidGlass(in: RoundedRectangle(cornerRadius: FpRadius.xl, style: .continuous),
                           tint: Color.black.opacity(0.42))
            .padding(.horizontal, 16)
        } else if vm.state == .opening || vm.isBuffering {
            if !vm.isAutomaticTransition {
                PlaybackWait(text: vm.state == .opening ? "正在打开…" : "正在缓冲…")
                    .id(vm.currentEpisode?.id)
            }
        } else if vm.state == .ended && !vm.isPlaying && !vm.isAutomaticTransition {
            VStack {
                Spacer()
                VStack(spacing: FpSpacing.x2) {
                    Text("本集已播完").fpFont(.title).foregroundStyle(.white)
                        .accessibilityAddTraits(.isHeader)
                    HStack(spacing: FpSpacing.x2) {
                        Button("重播") { vm.seek(to: 0); vm.playPause(); bumpChrome() }
                            .buttonStyle(FpPrimaryButtonStyle(compact: true))
                        if vm.canGoNext {
                            Button("下一集") { Task { await vm.nextEpisode(manual: true) } }
                                .buttonStyle(FpPrimaryButtonStyle(compact: true))
                        }
                        if source.supports(Cap.detail) {
                            Button("查看详情") { showDetail = true }
                                .buttonStyle(FpSecondaryButtonStyle(compact: true))
                        }
                    }
                }
                .padding(FpSpacing.x4)
                .fpLiquidGlass(in: RoundedRectangle(cornerRadius: FpRadius.xl, style: .continuous),
                               tint: Color.black.opacity(0.42))

                Spacer()
            }
        }
    }

    // MARK: - sheets

    private func closeSheet() {
        if sheet == .comments {
            commentReference = nil
            Task { await vm.loadEpisodeInteractions() }
        }
        if sheet == .danmaku { danmakuDraftToRestore = "" }
        sheet = nil
        if resumeAfterComments {
            resumeAfterComments = false
            vm.resumePlayback()
        }
    }

    @ViewBuilder
    private var moreActions: some View {
        if vm.state != .error {
            interactionRow
            if seriesEntryAvailable {
                Button { sheet = .series } label: {
                    Label("作品系列", systemImage: FpIcons.series)
                        .fpFont(.body)
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                        .contentShape(Rectangle())
                }
                .buttonStyle(FpCardButtonStyle())
            }
            Button {
                sheet = .together
                bumpChrome()
            } label: {
                Label(together.isActive ? "一起看 · \(together.roomCode)" : "一起看",
                      systemImage: "person.2")
                    .fpFont(.body)
                    .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    .contentShape(Rectangle())
            }
            .buttonStyle(FpCardButtonStyle())
            Button {
                sheet = .sleep
                bumpChrome()
            } label: {
                Label(sleepTimer.isActive ? "定时关闭 · \(sleepTimer.statusText)" : "定时关闭",
                      systemImage: "timer")
                    .fpFont(.body)
                    .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    .contentShape(Rectangle())
            }
            .buttonStyle(FpCardButtonStyle())
            .accessibilityIdentifier("player-sleep-timer")
            if !source.presentsShortDramaFeed && request.offlineItem == nil {
                Button {
                    skipDraft = SeriesSkipStore.load(sourceId: source.record.id, itemId: vm.item.id)
                        ?? SeriesSkipOverride(enabled: settings.settings.skipIntroOutro,
                                              introSec: settings.settings.skipIntroSec,
                                              outroSec: settings.settings.skipOutroSec)
                    sheet = .skip
                    bumpChrome()
                } label: {
                    Label("跳过片头片尾", systemImage: "forward.end")
                        .fpFont(.body)
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                        .contentShape(Rectangle())
                }
                .buttonStyle(FpCardButtonStyle())
            }
            Menu {
                ForEach([-1, 0, 1, 2], id: \.self) { mode in
                    Button {
                        settings.update { $0.audioBoost = mode }
                        vm.applyAudioBoost()
                        toast.show("音量增强：\(audioBoostLabel(mode))")
                    } label: {
                        if settings.settings.audioBoost == mode {
                            Label(audioBoostLabel(mode), systemImage: FpIcons.check)
                        } else {
                            Text(audioBoostLabel(mode))
                        }
                    }
                }
            } label: {
                Label("音量增强：\(audioBoostLabel(settings.settings.audioBoost))",
                      systemImage: "speaker.wave.2")
                    .fpFont(.body)
                    .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    .contentShape(Rectangle())
            }
            .buttonStyle(FpCardButtonStyle())
            if vm.audioTrackChoices.count > 1 || vm.subtitleTrackChoices.count > 1 {
                Button {
                    sheet = .tracks
                    bumpChrome()
                } label: {
                    Label("音轨与字幕", systemImage: "captions.bubble")
                        .fpFont(.body)
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                        .contentShape(Rectangle())
                }
                .buttonStyle(FpCardButtonStyle())
            }
            if source.supports(Cap.download) && source.supports(Cap.play),
               request.offlineItem == nil {
                let episodeId = vm.currentEpisode?.id ?? vm.episodeReference?.episodeId ?? request.episodeId
                let episodeIndex = vm.currentEpisode?.index ?? 0
                let effectiveEpisodeId = episodeId.isEmpty
                    ? (vm.item.extraString("vid").isEmpty ? "default" : vm.item.extraString("vid"))
                    : episodeId
                let existing = downloadStore.item(sourceId: source.record.id, itemId: vm.item.id,
                                                   episodeId: effectiveEpisodeId)
                Button {
                    if let existing, existing.isCompleted {
                        toast.show("已下载，可在“我的-下载”离线播放")
                        sheet = nil
                        return
                    }
                    if let existing, existing.isDownloading {
                        toast.show("正在下载中")
                        sheet = nil
                        return
                    }
                    if let existing, existing.isPaused {
                        downloadStore.resume(id: existing.id, source: source)
                        toast.show("已继续下载")
                        sheet = nil
                        return
                    }
                    if settings.settings.downloadWifiOnly && !network.isWiFi {
                        toast.show("仅 Wi-Fi 下载已开启")
                        return
                    }
                    if !network.isWiFi && !settings.settings.mobileDownloadNoticeSeen {
                        pendingMobileDownload = (episodeId, episodeIndex, vm.currentEpisode?.displayTitle ?? "")
                        return
                    }
                    downloadStore.enqueue(source: source, item: vm.item, episodeId: episodeId,
                                          episodeIndex: episodeIndex,
                                          episodeTitle: vm.currentEpisode?.displayTitle ?? "")
                    toast.show("已加入离线下载")
                    sheet = nil
                } label: {
                    Label(existing?.isCompleted == true ? "已下载"
                          : (existing?.isDownloading == true ? "下载中…"
                             : (existing?.isPaused == true ? "继续下载" : "下载本集")),
                          systemImage: existing?.isCompleted == true ? "checkmark.circle.fill" : FpIcons.download)
                        .fpFont(.body)
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                        .contentShape(Rectangle())
                }
                .buttonStyle(FpCardButtonStyle())
                .disabled(existing?.isDownloading == true)
            }
            if vm.state != .opening {
                HStack(spacing: 12) {
                    if vm.canGoPrevious { previousButton }
                    if vm.duration > 0 {
                        transportButton(icon: FpIcons.rewind, label: "快退 \(Int(seekStep)) 秒", enabled: true) {
                            sheet = nil; vm.seekDelta(-seekStep)
                        }
                        transportButton(icon: FpIcons.forward, label: "快进 \(Int(seekStep)) 秒", enabled: true) {
                            sheet = nil; vm.seekDelta(seekStep)
                        }
                    }
                    if vm.canGoNext { nextButton }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
    }

    @ViewBuilder
    private func sheetContent(_ which: PlayerSheet) -> some View {
        switch which {
        case .sleep:
            SleepTimerSheet(sleepTimer: sleepTimer, onClose: closeSheet)
        case .quality:
            QualitySheet(
                streams: vm.streams,
                selected: vm.selectedStream,
                renderedResolution: vm.qualityLabel,
                automatic: ["auto", "highest"].contains(settings.settings.defaultQuality),
                onAutomatic: { closeSheet(); vm.selectAutomaticQuality() },
                onSelect: { stream in
                    sheet = nil
                    vm.selectStream(stream)
                }, onClose: closeSheet
            )
        case .speed:
            SpeedSheet(current: vm.rate, onSelect: vm.setRate, onCommit: vm.persistRate, onClose: closeSheet)
        case .episodes:
            EpisodeBrowser(
                title: "选集", episodes: vm.episodes, current: vm.currentEpisode,
                total: vm.request.episodeCount, hasMore: !vm.episodeCursor.isEmpty,
                loading: vm.loadingEpisodes, error: vm.episodesError,
                watched: { vm.isEpisodeWatched($0) },
                progress: { vm.episodeResumeFraction($0) },
                onSelect: { episode in
                    sheet = nil
                    vm.selectEpisode(episode)
                }, onLoad: vm.loadMoreEpisodes, onClose: closeSheet,
                onSeries: seriesEntryAvailable ? { sheet = .series } : nil,
                seriesCount: hasWorkSeries ? vm.series.count : nil
            )
        case .danmaku:
            DanmakuPanel(vm: vm, clock: vm.clock, settings: settings,
                         initialDraft: danmakuDraftToRestore,
                         onNeedLogin: { text in
                             resumeAfterLogin = vm.hasPlaybackIntent
                             vm.pause()
                             pendingDanmakuDraft = text
                             sheet = nil
                             showLogin = true
                         },
                         onClose: closeSheet)
        case .tracks:
            trackSheet
        case .skip:
            skipSheet
        case .together:
            VStack(spacing: 0) {
                FpSheetHeader(title: "一起看", subtitle: together.isActive ? "房间 \(together.roomCode)" : "跨网络同步观看",
                              onClose: closeSheet)
                TogetherRoomPanel(together: together, onLeave: closeSheet)
            }
        case .more:
            MoreSheet(
                canQuality: vm.canChangeQuality,
                canEpisodes: canOpenEpisodePicker,
                canDanmaku: source.supports(Cap.danmaku),
                rate: vm.playbackSpeed,
                qualityLabel: vm.qualityLabel.isEmpty ? "" : "当前 " + vm.qualityLabel,
                aspectLabel: aspectLabel(settings.settings.playerAspect),
                episodeLabel: vm.currentEpisode?.displayTitle ?? "",
                onQuality: { sheet = .quality },
                onAspect: { sheet = .aspect },
                onSpeed: {
                    if speedLocked {
                        speedLocked = false
                        vm.setTemporaryRate(nil)
                        toast.show("已解除倍速锁定")
                        closeSheet()
                    } else {
                        sheet = .speed
                    }
                },
                onEpisodes: { sheet = .episodes },
                onDanmaku: { sheet = .danmaku },
                onSettings: { sheet = .settings },
                onClose: closeSheet
            ) { moreActions }
        case .aspect:
            AspectSheet(current: settings.settings.playerAspect, onSelect: { value in
                settings.update { $0.playerAspect = value }
            }, onClose: closeSheet)
        case .settings:
            PlayerSettingsSheet(vm: vm, settings: settings, showAutoNext: canSelectEpisodes,
                                onDanmakuSettings: source.supports(Cap.danmaku) ? { sheet = .danmakuSettings } : nil,
                                onBack: { sheet = .more }, onClose: closeSheet)
        case .danmakuSettings:
            DanmakuPanel(vm: vm, clock: vm.clock, settings: settings, onClose: closeSheet, onBack: { sheet = .settings })
        case .comments:
            if let reference = commentReference, reference == vm.episodeReference {
                CommentsSheet(source: source, item: vm.item, kind: source.detailCommentsKind(),
                              episodeId: reference.episodeId, onClose: closeSheet)
                    .environmentObject(registry)
                    .environmentObject(toast)
            }
        case .series:
            VStack(spacing: FpSpacing.x2) {
                FpSheetHeader(
                    title: "作品系列",
                    subtitle: vm.series.isEmpty ? "" : "共 \(vm.series.count) 部，点击查看详情",
                    onClose: closeSheet
                )
                if let error = vm.seriesError {
                    FpInlineError(message: error) { Task { await vm.loadSeries() } }
                        .frame(maxHeight: .infinity)
                } else if vm.loadingSeries {
                    FpLoadingView(text: "正在加载作品系列…")
                        .frame(maxHeight: .infinity)
                } else if vm.series.isEmpty {
                    FpStateView(icon: FpIcons.empty, title: "没有其他系列作品", message: "")
                        .frame(maxHeight: .infinity)
                } else {
                    ScrollView {
                        LazyVGrid(columns: seriesGridColumns, spacing: FpSpacing.x4) {
                            ForEach(vm.series) { work in
                                FpPosterCard(item: work, width: nil,
                                             previewEnabled: source.uiManifest.display.hoverPreview,
                                             previewMuted: source.uiManifest.display.previewMuted) {
                                    resumeAfterDetail = vm.hasPlaybackIntent
                                    vm.pause()
                                    selectedWork = work
                                    sheet = nil
                                    showDetail = true
                                }
                            }
                        }
                        .padding(.horizontal, FpSpacing.x4)
                        .padding(.top, FpSpacing.x2)
                        .padding(.bottom, FpSpacing.x4)
                    }
                }
            }
            .padding(.bottom, FpSpacing.x3)
        }
    }

    private var skipSheet: some View {
        let draft = skipDraft ?? SeriesSkipOverride(enabled: settings.settings.skipIntroOutro,
                                                    introSec: settings.settings.skipIntroSec,
                                                    outroSec: settings.settings.skipOutroSec)
        return VStack(spacing: 0) {
            FpSheetHeader(title: "跳过片头片尾", subtitle: vm.item.title, onClose: closeSheet)
            ScrollView {
                VStack(alignment: .leading, spacing: FpSpacing.x3) {
                    FpSettingRow(title: "启用本剧跳过规则", subtitle: "仅对当前作品生效，优先于全局设置") {
                        FpToggle(title: "启用本剧跳过规则", isOn: Binding(
                            get: { draft.enabled },
                            set: { value in
                                var next = draft
                                next.enabled = value
                                skipDraft = next
                            }
                        ))
                    }
                    skipSecondsRow(title: "片头结束秒数", value: draft.introSec,
                                   currentTitle: "使用当前进度") { value in
                        var next = draft
                        next.introSec = value
                        skipDraft = next
                    } useCurrent: {
                        var next = draft
                        next.introSec = max(0, Int(vm.position.rounded()))
                        skipDraft = next
                    }
                    skipSecondsRow(title: "片尾开始剩余秒数", value: draft.outroSec,
                                   currentTitle: "使用当前剩余") { value in
                        var next = draft
                        next.outroSec = value
                        skipDraft = next
                    } useCurrent: {
                        var next = draft
                        next.outroSec = max(0, Int((vm.duration - vm.position).rounded()))
                        skipDraft = next
                    }
                    Text("0 表示跟随内容源 skips 标记；未提供标记时使用这里填写的秒数。")
                        .fpFont(.micro).foregroundStyle(FpColor.text3)
                    HStack(spacing: FpSpacing.x2) {
                        Button("清除本剧规则") {
                            SeriesSkipStore.clear(sourceId: source.record.id, itemId: vm.item.id)
                            vm.updateSkipOverride(nil)
                            closeSheet()
                        }
                        .buttonStyle(FpSecondaryButtonStyle())
                        Button("保存") {
                            SeriesSkipStore.save(draft, sourceId: source.record.id, itemId: vm.item.id)
                            vm.updateSkipOverride(draft)
                            vm.applySkipNow()
                            toast.show("已保存本剧跳过规则")
                            closeSheet()
                        }
                        .buttonStyle(FpPrimaryButtonStyle())
                    }
                }
                .padding(.horizontal, FpSpacing.x4)
                .padding(.bottom, FpSpacing.x6)
            }
        }
    }

    private func skipSecondsRow(title: String, value: Int, currentTitle: String,
                                onChange: @escaping (Int) -> Void,
                                useCurrent: @escaping () -> Void) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(title).fpFont(.body).foregroundStyle(FpColor.cinemaText)
                Spacer()
                TextField("秒", value: Binding(
                    get: { value },
                    set: { onChange(min(1800, max(0, $0))) }
                ), format: .number)
                .keyboardType(.numberPad)
                .multilineTextAlignment(.trailing)
                .frame(width: 64)
                .fpInputField(minHeight: 36)
                Text("秒").fpFont(.micro).foregroundStyle(FpColor.cinemaText2)
            }
            Button(currentTitle, action: useCurrent)
                .buttonStyle(FpGhostButtonStyle())
        }
    }

    @ViewBuilder
    private var trackSheet: some View {
        VStack(spacing: 0) {
            FpSheetHeader(title: "音轨与字幕", subtitle: vm.subtitleLabel, onClose: closeSheet)
            ScrollView {
                VStack(alignment: .leading, spacing: FpSpacing.x3) {
                    if vm.audioTrackChoices.count > 1 {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("音轨").fpFont(.micro).foregroundStyle(FpColor.text2)
                            ForEach(vm.audioTrackChoices) { choice in
                                trackRow(choice: choice, selected: vm.selectedAudioTrackID == choice.id) {
                                    vm.selectAudioTrack(choice.id)
                                }
                            }
                        }
                    }
                    if vm.subtitleTrackChoices.count > 1 {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("字幕").fpFont(.micro).foregroundStyle(FpColor.text2)
                            ForEach(vm.subtitleTrackChoices) { choice in
                                trackRow(choice: choice, selected: vm.selectedSubtitleTrackID == choice.id) {
                                    vm.selectSubtitleTrack(choice.id)
                                }
                            }
                        }
                    }
                }
                .padding(.horizontal, FpSpacing.x4)
                .padding(.bottom, FpSpacing.x6)
            }
        }
    }

    private func trackRow(choice: PlayerTrackChoice, selected: Bool,
                          action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: FpSpacing.x2) {
                Text(choice.label).fpFont(.body)
                    .foregroundStyle(selected ? FpColor.cinemaAccent : FpColor.cinemaText)
                    .lineLimit(2)
                Spacer(minLength: 4)
                if selected {
                    Image(systemName: FpIcons.check)
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundStyle(FpColor.cinemaAccent)
                }
            }
            .frame(minHeight: 46)
            .contentShape(Rectangle())
        }
        .buttonStyle(FpCardButtonStyle())
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    private var togetherTaskKey: String {
        "\(together.isActive)-\(together.isHost)-\(together.roomCode)"
    }

    private func runTogetherHostTicker() async {
        guard together.isActive, together.isHost else { return }
        while !Task.isCancelled && together.isActive && together.isHost {
            let episodeId = vm.plan?.episodeId
                ?? vm.currentEpisode?.id
                ?? request.episodeId
            let playing = vm.hasPlaybackIntent && vm.state != .error && vm.state != .ended
            together.broadcast(
                itemId: request.itemId, episodeId: episodeId, playing: playing,
                positionMs: fpMillis(vm.position), speed: vm.playbackSpeed,
                sourceId: source.record.id, title: vm.item.title, cover: vm.item.cover,
                episodeIndex: vm.currentEpisode?.index ?? 0, seekAt: hostSeekAt
            )
            try? await Task.sleep(nanoseconds: 1_000_000_000)
        }
    }

    private func showTogetherMismatch(_ message: String) {
        let now = Date()
        guard now.timeIntervalSince(togetherMismatchAt) >= 5 else { return }
        togetherMismatchAt = now
        toast.show(message)
    }

    private func followHostContentChange(_ state: TogetherRemoteState, targetSourceId: String) {
        guard !togetherContentSyncPending, !state.itemId.isEmpty else { return }
        if targetSourceId != source.record.id {
            guard registry.sources.contains(where: { $0.id == targetSourceId && $0.enabled }) else {
                showTogetherMismatch("房主使用的播放源未安装")
                return
            }
        }
        togetherContentSyncPending = true
        toast.show("房主切换了内容，正在同步…")
        vm.pause()
        Task { @MainActor in
            if targetSourceId != source.record.id {
                await registry.select(targetSourceId)
                guard registry.activeRecord?.id == targetSourceId, registry.status == .ready else {
                    togetherContentSyncPending = false
                    showTogetherMismatch("切换房主播放源失败")
                    return
                }
            }
            coordinator.replace(PlaybackRequest(
                sourceId: targetSourceId, itemId: state.itemId,
                title: state.title, cover: state.cover,
                episodeId: state.episodeId, startPositionMs: state.positionMs
            ))
            togetherContentSyncPending = false
        }
    }

    private func applyTogetherState(_ state: TogetherRemoteState) {
        guard together.isActive, !together.isHost else { return }
        vm.isTogetherGuest = true
        let targetSourceId = state.sourceId.isEmpty ? source.record.id : state.sourceId
        if targetSourceId != source.record.id || (!state.itemId.isEmpty && state.itemId != request.itemId) {
            followHostContentChange(state, targetSourceId: targetSourceId)
            return
        }
        let first = !togetherStateInitialized
        if first {
            togetherStateInitialized = true
            lastRemoteSeekAt = state.seekAt
        }
        let episodeId = vm.currentEpisode?.id ?? request.episodeId
        if !state.episodeId.isEmpty, state.episodeId != episodeId {
            // Older Android hosts broadcast the raw upstream nid instead of
            // the composite iOS/desktop episode id; match both forms.
            let target = vm.matchingEpisode(state.episodeId)
                ?? (state.episodeIndex > 0 ? vm.episodes.first(where: { $0.index == state.episodeIndex }) : nil)
            if let target {
                if target.id != vm.currentEpisode?.id {
                    showTogetherMismatch("房主切换了集数，正在同步…")
                    Task {
                        await vm.togetherSwitchEpisode(target, positionMs: state.positionMs,
                                                       playing: state.playing)
                    }
                    return
                }
            } else if vm.episodes.isEmpty && source.supports(Cap.episodes) {
                return
            }
        }
        let localPlaying = vm.hasPlaybackIntent && vm.state != .error && vm.state != .ended
        if state.playing != localPlaying {
            vm.togetherSetPlaying(state.playing)
        }
        let remoteSpeed = min(4.0, max(0.25, state.speed))
        if abs(vm.rate - remoteSpeed) > 0.01 {
            vm.togetherSetRate(remoteSpeed)
        }
        let now = Date()
        if !first, state.seekAt > 0, state.seekAt != lastRemoteSeekAt {
            lastRemoteSeekAt = state.seekAt
            pendingTogetherSeekMs = state.positionMs
            toast.show("房主已调整进度")
        }
        if pendingTogetherSeekMs >= 0 {
            pendingTogetherSeekMs = state.positionMs
            if (vm.state == .ready || vm.state == .playing),
               now.timeIntervalSince(lastTogetherSeekAt) >= 0.5 {
                lastTogetherSeekAt = now
                vm.togetherSeek(to: Double(state.positionMs) / 1000)
                pendingTogetherSeekMs = -1
            }
            return
        }
        let ready = vm.state == .ready || vm.state == .playing
        let drift = fpMillis(vm.position) - state.positionMs
        let tolerance: Int64 = state.viaRelay ? 6_000 : 4_000
        if ready, abs(drift) > tolerance,
           now.timeIntervalSince(lastTogetherSeekAt) >= 4 {
            lastTogetherSeekAt = now
            vm.togetherSeek(to: Double(state.positionMs) / 1000)
        }
    }

    private func closePlayer() {
        backgroundPauseTask?.cancel()
        backgroundPauseTask = nil
        hideTask?.cancel()
        hudTask?.cancel()
        pip.onRestore = nil
        pip.detach()
        vm.stop()
        PlaybackEngine.releaseIdleTimer("player")
        dismiss()
    }

    private func toggleFullscreen() {
        landscape.toggle()
        if landscape {
            OrientationController.lockLandscape()
        } else {
            OrientationController.lockPortrait()
        }
    }

    /// Clean screen is allowed while paused, opening, loading or buffering too;
    /// only a blocking sheet, lock, error or ended state keeps controls pinned.
    private var canAutoHideChrome: Bool {
        !locked && sheet == nil && !voiceOver && !boosting && scenePhase == .active
            && vm.state != .error && vm.state != .ended
    }

    private func scheduleChromeHide() {
        hideTask?.cancel()
        guard canAutoHideChrome else { return }
        hideTask = Task {
            try? await Task.sleep(nanoseconds: 4_000_000_000)
            guard !Task.isCancelled else { return }
            await MainActor.run {
                if canAutoHideChrome && seekScrub == nil { vm.hideChrome() }
            }
        }
    }

    private func bumpChrome() {
        vm.cancelAutomaticTransition()
        vm.showChrome()
        scheduleChromeHide()
    }

    private func toggleChrome() {
        if vm.chromeVisible {
            guard canAutoHideChrome else {
                bumpChrome()
                return
            }
            hideTask?.cancel()
            vm.hideChrome()
        } else {
            bumpChrome()
        }
    }

    private func aspectTitle(_ value: String) -> String {
        switch value {
        case "zoom": return "画面：铺满"
        case "fill": return "画面：拉伸"
        default: return "画面：适应"
        }
    }

    private func aspectLabel(_ value: String) -> String {
        switch value {
        case "zoom": return "铺满"
        case "fill": return "拉伸"
        default: return "适应"
        }
    }

    private var playerGravity: AVLayerVideoGravity {
        switch settings.settings.playerAspect {
        case "zoom": return .resizeAspectFill
        case "fill": return .resize
        default: return .resizeAspect
        }
    }

    private var seekStep: Double {
        Double(max(5, min(30, settings.settings.seekStepSec)))
    }

    private func audioBoostLabel(_ mode: Int) -> String {
        switch mode {
        case 0: return "关闭"
        case 1: return "标准 +4 dB"
        case 2: return "强 +8 dB"
        default: return "自动"
        }
    }

    private var episodeSubtitle: String {
        if vm.episodeIndex > 0, !vm.episodes.isEmpty {
            return "第 \(vm.episodeIndex) 集 / 共 \(vm.episodes.count) 集"
        }
        return vm.item.tags.first ?? "正在播放"
    }

    private var playerTitleLabel: some View {
        VStack(alignment: .leading, spacing: 1) {
            Text(vm.title)
                .fpFont(.title)
                .foregroundStyle(.white)
                .lineLimit(1)
            HStack(spacing: 4) {
                Text(episodeSubtitle)
                    .fpFont(.micro).fontWeight(.medium).tracking(0.12)
                    .foregroundStyle(FpColor.cinemaText).lineLimit(1)
                if let stream = vm.selectedStream {
                    let label = stream.displayQuality.isEmpty ? stream.label : stream.displayQuality
                    Text("· \(label)")
                        .fpFont(.micro).fontWeight(.regular)
                        .foregroundStyle(FpColor.cinemaText2).lineLimit(1)
                }
            }
        }
        .frame(minHeight: 44, alignment: .leading)
        .contentShape(Rectangle())
    }

    private var playerTitleAccessibilityLabel: String {
        [vm.title, episodeSubtitle,
         vm.selectedStream.map { $0.displayQuality.isEmpty ? $0.label : $0.displayQuality } ?? ""]
            .filter { !$0.isEmpty }.joined(separator: "，")
    }
}

/// Observes only PlayerClock so the playback clock ticks do not rebuild the
/// player body, sheets, overlays and danmaku layer.
private struct PlayerSubtitleOverlay: View {
    @ObservedObject var clock: PlayerClock
    let cues: [SubtitleCue]

    var body: some View {
        let time = clock.position
        if let cue = cues.first(where: { $0.start <= time && time < $0.end }) {
            Text(cue.text)
                .fpFont(.title)
                .fontWeight(.semibold)
                .multilineTextAlignment(.center)
                .lineLimit(3)
                .foregroundStyle(.white)
                .padding(.horizontal, 12)
                .padding(.vertical, 5)
                .background(Color.black.opacity(0.58),
                            in: RoundedRectangle(cornerRadius: 6, style: .continuous))
                .fpMediaShadow()
                .accessibilityLabel(cue.text)
        }
    }
}

private struct PlayerTimeline: View {
    @ObservedObject var clock: PlayerClock
    let duration: Double
    let thumbs: ThumbStrip?
    let durationMs: Int64
    @Binding var seekScrub: Double?
    let onScrub: (Double) -> Void
    let onCommit: (Double) -> Void
    let onCancel: () -> Void
    @StateObject private var thumbStore = ThumbPreviewStore.shared
    @State private var showRemaining = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        HStack(spacing: 6) {
            Text(fpDuration(fpMillis(clock.position)))
                .fpFont(.micro).monospacedDigit().foregroundStyle(FpColor.cinemaAccent)
                .lineLimit(1).minimumScaleFactor(0.6).frame(maxWidth: 60)
            FpSeekBar(
                progress: duration > 0 ? (seekScrub ?? clock.position) / duration : 0,
                buffered: clock.buffered,
                accent: FpColor.cinemaAccent,
                onScrub: onScrub,
                onCommit: onCommit,
                onCancel: onCancel
            )
            .frame(minWidth: 64)
            .overlay(alignment: .top) {
                if let seekScrub {
                    let preview = thumbs.flatMap {
                        thumbStore.preview(for: $0,
                                           targetMs: Int64((seekScrub * 1000).rounded()),
                                           durationMs: durationMs)
                    }
                    VStack(spacing: 4) {
                        if let preview {
                            Image(uiImage: preview.image)
                                .resizable()
                                .aspectRatio(contentMode: .fill)
                                .frame(width: 160, height: 90)
                                .background(FpColor.cinemaPanel)
                                .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                                .overlay {
                                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                                        .strokeBorder(.white.opacity(0.25), lineWidth: 1)
                                }
                                .clipped()
                        }
                        Text(fpDuration(fpMillis(seekScrub)))
                            .fpFont(.section).monospacedDigit().foregroundStyle(.white)
                            .fixedSize()
                    }
                    .fpMediaShadow()
                    .offset(y: preview == nil ? -32 : -132)
                    .allowsHitTesting(false).accessibilityHidden(true)
                    .transition(reduceMotion ? .identity : .opacity)
                }
            }
            Button {
                showRemaining.toggle()
            } label: {
                let remaining = max(0, duration - (seekScrub ?? clock.position))
                Text(showRemaining ? "−" + fpDuration(fpMillis(remaining)) : fpDuration(fpMillis(duration)))
                    .fpFont(.micro).monospacedDigit().foregroundStyle(FpColor.cinemaText2)
                    .lineLimit(1).minimumScaleFactor(0.6)
                    .frame(maxWidth: 60, minHeight: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(FpCardButtonStyle())
            .accessibilityLabel(showRemaining ? "切换为总时长" : "切换为剩余时长")
        }
        .onChange(of: thumbStore.revision) { _ in }
    }
}


/// Native AirPlay route picker used on iOS in place of Android's DLNA sheet.
struct FpAirPlayRouteButton: UIViewRepresentable {
    var tint: UIColor = .white

    func makeUIView(context: Context) -> AVRoutePickerView {
        let view = AVRoutePickerView()
        view.prioritizesVideoDevices = true
        view.tintColor = tint
        view.activeTintColor = tint
        view.backgroundColor = .clear
        view.setContentHuggingPriority(.required, for: .horizontal)
        view.setContentHuggingPriority(.required, for: .vertical)
        return view
    }

    func updateUIView(_ uiView: AVRoutePickerView, context: Context) {
        uiView.tintColor = tint
        uiView.activeTintColor = tint
    }
}

import SwiftUI
import UIKit
import AVFoundation
import Combine

private final class FeedTapFlag {
    var didTogglePaused = false
}

struct FeedView: View {
    let source: any SourceAdapter

    @EnvironmentObject private var registry: SourceRegistry
    @EnvironmentObject private var library: LibraryStore
    @EnvironmentObject private var settings: SettingsStore
    @EnvironmentObject private var toast: ToastCenter
    @EnvironmentObject private var auth: AuthGate
    @EnvironmentObject private var player: PlayerCoordinator
    @EnvironmentObject private var navigation: NavigationCoordinator
    @EnvironmentObject private var network: NetworkMonitor

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.accessibilityVoiceOverEnabled) private var voiceOver
    @Environment(\.scenePhase) private var scenePhase
    @State private var visible = false
    @GestureState private var touching = false
    @GestureState private var holding = false
    @State private var blockedSwipe = false
    @StateObject private var vm = FeedViewModel()
    @StateObject private var pool = FeedPlayerPool(
        allowPreload: true, preloadCount: 2, defaultSpeed: 1.0, muted: false
    )
    @State private var dragOffset: CGFloat = 0
    @State private var animating = false
    @State private var paused = false
    @State private var speedLocked = false
    @State private var speedHintText: String?
    @State private var speedHintRevision = 0
    @State private var configured = false
    @State private var dataSaverOptIn = false
    @State private var dataSaverHintShown = false
    @State private var configureToken: UUID?
    @State private var audioOwner = "feed-\(UUID().uuidString)"
    @State private var interruptedWhilePlaying = false
    @State private var tapFlag = FeedTapFlag()
    private struct CommentTarget: Identifiable {
        let item: Item
        let episodeId: String
        var id: EpisodeReference { EpisodeReference(itemId: item.id, episodeId: episodeId) }
    }

    @State private var commentsItem: CommentTarget?
    @State private var synopsisItem: Item?
    @State private var episodeInteractions: [EpisodeReference: EpisodeInteractions] = [:]
    @State private var reactionRevision = 0
    @State private var pendingLikes: Set<EpisodeReference> = []
    @State private var detailPreview: Item?
    @State private var heartVisible = false
    @State private var observedNetworkGeneration = 0
    @State private var pendingAutoAdvance = false
    @State private var pendingAdvanceHeight: CGFloat = 0

    private let timer = Timer.publish(every: 15, on: .main, in: .common).autoconnect()
    private var covered: Bool {
        commentsItem != nil || synopsisItem != nil || auth.isPresented
            || player.request != nil || player.isPlayerVisible
    }

    private var preloadAllowed: Bool {
        settings.settings.preload && network.isConnected
            && !settings.dataSaverActive(isWiFi: network.isWiFi)
            && (!settings.settings.wifiOnlyPreload || network.isWiFi)
    }

    private var preloadWindow: Int {
        guard preloadAllowed else { return 0 }
        // Keep the 3-decoder pool (current + 2 ahead).
        return min(2, settings.settings.preloadCount)
    }

    private var dataSaverBlocking: Bool {
        settings.dataSaverActive(isWiFi: network.isWiFi) && !dataSaverOptIn
    }

    private var active: Bool {
        visible && UIApplication.shared.applicationState == .active
            && navigation.selectedTab == .home && !covered
    }

    private var currentItem: Item? {
        vm.items.indices.contains(vm.current) ? vm.items[vm.current] : nil
    }

    /// Stable across transient buffering / loop-seek blips: requiring
    /// `isPlaying` and `.ready` made every brief buffering stall reveal the
    /// chrome (and toggle the status bar) and then hide it again 4 s later,
    /// so the top area kept dropping in and out while a preview looped.
    /// Only genuinely non-playing states (error, resolving, pause, tab cover,
    /// data saver) should bring the chrome back.
    private var canHide: Bool {
        guard active, !dataSaverBlocking, settings.settings.feedAutoHide, !voiceOver, !paused,
              !animating, !holding, vm.items.indices.contains(vm.current) else { return false }
        switch pool.state(at: vm.current) {
        case .ready:
            return true
        case .buffering:
            // Stay hidden through a buffering blip, but never auto-hide the
            // chrome before the first frame of a card has actually played.
            return navigation.feedChromeHidden
        case .idle, .resolving, .error:
            return false
        }
    }

    private var hidden: Bool { navigation.feedChromeHidden && canHide }

    private var bufferingIndex: Int? {
        active && !paused && !dataSaverBlocking && pool.state(at: vm.current) == .buffering ? vm.current : nil
    }

    private func reveal() {
        if navigation.feedChromeHidden {
            withAnimation(FpMotion.animation(FpMotion.quick, reduceMotion: reduceMotion)) {
                navigation.feedChromeHidden = false
            }
        }
    }

    private func updatePlayback() {
        let shouldPlay = active && !paused && !vm.items.isEmpty && !dataSaverBlocking
        if shouldPlay {
            PlaybackEngine.activateAudioSession(owner: audioOwner)
            PlaybackEngine.holdIdleTimer("feed-\(audioOwner)")
            pool.resume()
        } else {
            if navigation.selectedTab == .home {
                pool.pause()
            } else {
                // Hidden behind another tab: do not publish isPlaying, so
                // the whole feed body is not re-evaluated during the switch.
                pool.suspendForInactive()
            }
            PlaybackEngine.deactivateAudioSession(owner: audioOwner)
            PlaybackEngine.releaseIdleTimer("feed-\(audioOwner)")
        }
    }

    var body: some View {
        feedSheets
    }

    // The body is split into stages so the type checker can handle the long
    // modifier chain. Each stage only adds modifiers on top of the previous one.
    private var feedCanvas: some View {
        GeometryReader { geo in
            let insets = geo.safeAreaInsets
            let height = max(1, geo.size.height + insets.top + insets.bottom)
            ZStack {
                FpColor.cinemaBg.ignoresSafeArea()
                if vm.items.isEmpty {
                    emptyOrLoading
                } else {
                    // Only media extends beneath the bars. A fixed-height pager must not
                    // enlarge the layout proposal for source tabs and recovery actions.
                    Color.clear.overlay(alignment: .topLeading) {
                        pager(height: height, insets: insets)
                            .frame(width: geo.size.width, height: height)
                            .offset(y: -insets.top)
                    }
                }
                if !hidden { topChrome.fpMediaShadow().transition(.opacity) }
                let activeSpeedHint: String? = holding && pool.isPlaying
                    ? (speedLocked ? "2× 已锁定 · 上下滑动解锁" : "2× 快进中 · 上下滑动锁定")
                    : speedHintText
                if let activeSpeedHint {
                    Text(activeSpeedHint)
                        .fpFont(.title).foregroundStyle(.white)
                        .padding(.horizontal, FpSpacing.x3)
                        .padding(.vertical, FpSpacing.x2)
                        .fpLiquidGlass(in: Capsule(), tint: Color.black.opacity(0.22))
                        .padding(.top, FpTouch.tabHeight + 14)
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
                        .allowsHitTesting(false)
                }
                overlayStates
            }
            .environment(\.colorScheme, .dark)
            .background(FpColor.cinemaBg)
            .simultaneousGesture(pagerGesture(height: height, topGuard: max(44, insets.top + 12)))
            .simultaneousGesture(DragGesture(minimumDistance: 0).updating($touching) { _, down, _ in down = true })
        }
        .toolbar(.hidden, for: .navigationBar)
    }

    private var feedLifecycle: some View {
        feedCanvas
        .task {
            guard !configured else { return }
            let token = UUID()
            configureToken = token
            configured = true
            pool.setup(
                allowPreload: preloadWindow > 0,
                preloadCount: preloadWindow,
                defaultSpeed: settings.settings.defaultSpeed,
                muted: source.uiManifest.display.previewMuted
            )
            pool.configure(source: source, sourceId: source.record.id,
                           quality: settings.settings.defaultQuality)
            pool.setAudioBoost(db: settings.audioBoostGainDb(isShortDrama: source.presentsShortDramaFeed))
            await vm.configure(source: source, registry: registry, library: library, toast: toast,
                               settings: settings, network: network)
            guard !Task.isCancelled, configureToken == token else { return }
            if active {
                syncPool()
                updatePlayback()
            }
            if source.usesCloudCollections && registry.account.loggedIn {
                Task { await registry.refreshCloudFavorites(source: source) }
            }
        }
        .onAppear {
            visible = true
            let sceneReady = UIApplication.shared.applicationState == .active
                && navigation.selectedTab == .home && !covered
            if configured && sceneReady {
                let generationChanged = observedNetworkGeneration != network.generation
                observedNetworkGeneration = network.generation
                if generationChanged { pool.networkChanged() }
                syncPool()
            }
            updatePlayback()
        }
        .onChange(of: registry.account.loggedIn) { loggedIn in
            if loggedIn, source.usesCloudCollections {
                Task { await registry.refreshCloudFavorites(source: source) }
            }
        }
        .onDisappear {
            visible = false
            configured = false
            configureToken = nil
            interruptedWhilePlaying = false
            blockedSwipe = false
            if !animating { dragOffset = 0 }
            reveal()
            recordCurrent()
            pool.pause()
            pool.releaseAll()
            PlaybackEngine.deactivateAudioSession(owner: audioOwner)
            PlaybackEngine.releaseIdleTimer("feed-\(audioOwner)")
        }
    }

    private var feedObservers: some View {
        feedLifecycle
        .onChange(of: active) { running in
            if running {
                if configured {
                    let generationChanged = observedNetworkGeneration != network.generation
                    observedNetworkGeneration = network.generation
                    if generationChanged { pool.networkChanged() }
                    syncPool()
                }
            } else {
                recordCurrent()
                reveal()
                blockedSwipe = false
                if !animating { dragOffset = 0 }
            }
            updatePlayback()
        }
        .onChange(of: scenePhase) { phase in
            if phase != .active {
                blockedSwipe = false
                if !animating { dragOffset = 0 }
            }
        }
        .onReceive(
            NotificationCenter.default.publisher(for: AVAudioSession.interruptionNotification)
                .receive(on: RunLoop.main)
        ) { note in
            handleAudioInterruption(note)
        }
        .onReceive(
            NotificationCenter.default.publisher(for: AVAudioSession.routeChangeNotification)
                .receive(on: RunLoop.main)
        ) { note in
            handleAudioRouteChange(note)
        }
        .onReceive(
            NotificationCenter.default.publisher(for: UIApplication.didReceiveMemoryWarningNotification)
                .receive(on: RunLoop.main)
        ) { _ in
            handleMemoryWarning()
        }
        .onReceive(NotificationCenter.default.publisher(for: .fpTabDidChange)) { note in
            handleTabDidChange(note)
        }
        .onReceive(NotificationCenter.default.publisher(for: .fpSleepTimerFired)) { _ in
            pool.pause()
            PlaybackEngine.deactivateAudioSession(owner: audioOwner)
            PlaybackEngine.releaseIdleTimer("feed-\(audioOwner)")
        }
        .task(id: speedHintRevision) {
            guard speedHintText != nil else { return }
            do { try await Task.sleep(nanoseconds: 3_000_000_000) } catch { return }
            guard !Task.isCancelled else { return }
            speedHintText = nil
        }
        .onChange(of: canHide) { eligible in if !eligible { reveal() } }
        .onChange(of: holding) { held in
            pool.setBoosting(held && active && !paused)
            if held {
                if speedHintText != nil {
                    speedHintText = nil
                    speedHintRevision &+= 1
                }
                reveal()
            }
        }
        // Progress ticks never restart the countdown. A touch or a new slot cancels it.
        .task(id: canHide && !touching && !hidden ? vm.current : nil) {
            guard canHide, !touching, !hidden else { return }
            do { try await Task.sleep(nanoseconds: 4_000_000_000) } catch { return }
            guard !Task.isCancelled, canHide, !touching else { return }
            withAnimation(FpMotion.animation(FpMotion.quick, reduceMotion: reduceMotion)) {
                navigation.feedChromeHidden = true
            }
        }
        .task(id: bufferingIndex) {
            guard let index = bufferingIndex else { return }
            do { try await Task.sleep(nanoseconds: 15_000_000_000) } catch { return }
            guard !Task.isCancelled, bufferingIndex == index else { return }
            pool.failStalledPreview(at: index)
        }
        .onChange(of: vm.itemsRevision) { _ in
            if vm.items.isEmpty {
                paused = false
                reveal()
            }
            syncPool()
            // A refreshed first item can still be index zero, so onChange(current)
            // need not fire. Keep the pool's playback intent aligned with the UI.
            updatePlayback()
            consumePendingAutoAdvanceIfPossible()
        }
        .onChange(of: vm.loadingMore) { _ in
            consumePendingAutoAdvanceIfPossible()
        }
        .onChange(of: nextPlaybackState) { _ in
            switchToPendingNextIfReady()
        }
        .onChange(of: vm.current) { newValue in
            reveal()
            heartVisible = false
            paused = false
            dataSaverOptIn = false
            guard visible, active, vm.items.indices.contains(newValue) else { return }
            if dataSaverBlocking {
                pool.releaseAll()
            } else {
                pool.onSelected(newValue)
                applyResume(to: newValue)
            }
            updatePlayback()
            vm.onCurrentChanged(newValue)
        }
        .onChange(of: network.isWiFi) { _ in
            if active && configured {
                if dataSaverBlocking { dataSaverOptIn = false; paused = true }
                syncPool()
                updatePlayback()
            }
        }
        .onChange(of: settings.settings.dataSaver) { _ in
            if active && configured {
                if dataSaverBlocking { dataSaverOptIn = false; paused = true }
                syncPool()
                updatePlayback()
            }
        }
        .onChange(of: preloadWindow) { _ in
            if active && configured { syncPool() }
        }
        .onChange(of: settings.settings.defaultQuality) { _ in
            if active { refreshPlaybackPreferences() }
        }
        .onChange(of: settings.settings.defaultSpeed) { _ in
            if active { refreshPlaybackPreferences() }
        }
        .onChange(of: settings.settings.audioBoost) { _ in
            if active { refreshPlaybackPreferences() }
        }
        .onChange(of: network.generation) { _ in
            guard active else { return }
            observedNetworkGeneration = network.generation
            pool.networkChanged()
        }
        .onChange(of: navigation.homeReloadToken) { _ in
            vm.refresh()
        }
    }

    private var feedSheets: some View {
        feedObservers
        .onReceive(timer) { _ in
            if active && pool.isPlaying { recordCurrent() }
        }
        .task(id: active ? currentItem?.id : nil) {
            guard active, let item = currentItem, item.description.isEmpty, source.supports(Cap.detail),
                  detailPreview?.id != item.id else { return }
            // Never hold up first frame or fetch detail for preloaded/offscreen cards.
            // Wait until the current preview has claimed the V2 runtime and started.
            do {
                try await Task.sleep(nanoseconds: 1_100_000_000)
                guard !Task.isCancelled, active, currentItem?.id == item.id else { return }
                let detail = try await source.detail(id: item.id)
                guard !Task.isCancelled, active, currentItem?.id == item.id else { return }
                detailPreview = detail
            } catch { /* Optional summary; feed playback is independent. */ }
        }
        .sheet(item: $synopsisItem) { item in
            VStack(spacing: 0) {
                FpSheetHeader(title: item.title, onClose: { synopsisItem = nil })
                ScrollView {
                    Text(item.description).fpFont(.body).foregroundStyle(FpColor.text)
                        .frame(maxWidth: .infinity, alignment: .leading).padding(FpSpacing.x4)
                }
            }
            .background(FpColor.bg)
            .presentationDetents([.medium, .large])
        }
        .task(id: active ? currentItem.flatMap { reference(for: $0, slot: vm.current) } : nil) {
            guard active else { return }
            guard let item = currentItem, let ref = reference(for: item, slot: vm.current) else { return }
            // Optional counters must not compete with the preview's play plan.
            do { try await Task.sleep(nanoseconds: 500_000_000) } catch { return }
            guard !Task.isCancelled, active, currentItem?.id == item.id else { return }
            await loadInteractions(for: ref, item: item)
        }
        .sheet(item: $commentsItem, onDismiss: {
            if let item = currentItem, let ref = reference(for: item, slot: vm.current) {
                Task { await loadInteractions(for: ref, item: item) }
            }
        }) { target in
            CommentsSheet(source: source, item: target.item, kind: "comment", episodeId: target.episodeId)
                .environmentObject(registry)
                .environmentObject(toast)
                .presentationDetents([.medium, .large])
        }
    }

    // MARK: - pager

    @ViewBuilder
    private func pager(height: CGFloat, insets: EdgeInsets) -> some View {
        ZStack {
            ForEach(visibleIndices, id: \.self) { index in
                let item = vm.items[index]
                let preview = item.description.isEmpty && detailPreview?.id == item.id ? detailPreview : nil
                let ref = reference(for: item, slot: index)
                let engagement = ref.map { interactions(for: $0, item: item) } ?? EpisodeInteractions()
                FeedCardView(
                    item: item,
                    synopsis: preview?.description ?? item.description,
                    insets: insets,
                    player: pool.player(at: index),
                    progressModel: index == vm.current ? pool.progressModel : nil,
                    episodeAvailable: ref != nil,
                    landscapeVideo: pool.isLandscapeVideo(at: index),
                    canComment: ref?.episodeId.isEmpty == false,
                    engagement: engagement,
                    bookmarkLabel: item.id.isEmpty ? nil
                        : (source.supportsCloudCollections ? "收藏作品" : "收藏"),
                    bookmarked: source.supportsCloudCollections
                        ? registry.isCloudFavorite(item) : vm.isFavorite(item),
                    bookmarkBusy: source.supportsCloudCollections
                        && registry.cloudFavoriteRequests[item.id] != nil,
                    likeBusy: ref.map { pendingLikes.contains($0) } ?? false,
                    capabilities: source.capabilities,
                    paused: paused,
                    hidden: hidden,
                    keepProgress: settings.settings.feedKeepProgress,
                    onSingleTap: { togglePlayback() },
                    onDoubleTap: {
                        // The first tap toggles pause/play immediately, except
                        // when it only revealed hidden chrome; revert only a
                        // real toggle, then perform the like.
                        if tapFlag.didTogglePaused { togglePlayback() }
                        tapFlag.didTogglePaused = false
                        if let ref { doubleLike(item, ref: ref) }
                    },
                    onDetail: { navigation.openDetail(item) },
                    onSynopsis: { synopsisItem = preview ?? item },
                    onLike: { if let ref { like(item, ref: ref) } },
                    onBookmark: {
                        if source.supportsCloudCollections {
                            gated {
                                guard currentItem?.id == item.id else { return }
                                Task { await registry.toggleCloudFavorite(source: source, item: item, toast: toast) }
                            }
                        } else {
                            Task { await vm.toggleFavorite(item) }
                        }
                    },
                    onComment: { if let ref { comment(item, ref: ref) } },
                    onWatchFull: { watchFull(item) },
                    onNext: { advance(1, height: height) },
                    onPrevious: { advance(-1, height: height) }
                )
                .frame(height: height)
                .simultaneousGesture(
                    LongPressGesture(minimumDuration: 0.35, maximumDistance: 28)
                        .sequenced(before: DragGesture(minimumDistance: 0))
                        .updating($holding) { value, state, _ in
                            if case .second(true, _) = value { state = true }
                        }
                        .onEnded { value in
                            guard active, !paused, !dataSaverBlocking, pool.isPlaying,
                                  case .second(true, let drag) = value,
                                  let drag, abs(drag.translation.height) > 36 else { return }
                            speedLocked.toggle()
                            pool.setSpeedLocked(speedLocked)
                            speedHintText = speedLocked ? "2× 已锁定 · 上下滑动解锁" : "已恢复为正常倍速"
                            speedHintRevision &+= 1
                            reveal()
                        }
                )
                .accessibilityHidden(index != vm.current)
                .offset(y: offset(for: index, height: height))
                .zIndex(index == vm.current ? 2 : (index == vm.current + 1 ? 1 : 0))
                .allowsHitTesting(index == vm.current && !animating)
            }
            if paused, vm.items.indices.contains(vm.current) {
                Image(systemName: FpIcons.play)
                    .font(.system(size: 34, weight: .semibold))
                    .foregroundStyle(.white)
                    .frame(width: 64, height: 64)
                    .fpMediaShadow()
                    .zIndex(3)
                    .allowsHitTesting(false)
            }
            if heartVisible {
                Image(systemName: FpIcons.heart)
                    .font(.system(size: 84, weight: .semibold))
                    .foregroundStyle(.white).fpMediaShadow()
                    .zIndex(3)
                    .transition(reduceMotion ? .identity : .scale(scale: 0.5).combined(with: .opacity))
                    .allowsHitTesting(false)
            }
        }
    }

    private var visibleIndices: [Int] {
        [vm.current - 1, vm.current, vm.current + 1].filter { vm.items.indices.contains($0) }
    }

    private func offset(for index: Int, height: CGFloat) -> CGFloat {
        dragOffset + CGFloat(index - vm.current) * height
    }

    private func pagerGesture(height: CGFloat, topGuard: CGFloat) -> some Gesture {
        DragGesture(minimumDistance: 14)
            .onChanged { value in
                guard !animating else { return }
                // Pulling down from the status bar / notch is a system gesture,
                // never a reason to switch to the adjacent short drama.
                if value.startLocation.y < topGuard || holding { blockedSwipe = true; return }
                guard !blockedSwipe else { return }
                reveal()
                if abs(value.translation.width) > abs(value.translation.height) * 1.2 { return }
                if !reduceMotion { dragOffset = max(-height, min(height, value.translation.height)) }
            }
            .onEnded { value in
                defer { blockedSwipe = false }
                guard !animating, !holding, !blockedSwipe else {
                    withAnimation(FpMotion.animation(FpMotion.quick, reduceMotion: reduceMotion)) { dragOffset = 0 }
                    return
                }
                if abs(value.translation.width) > abs(value.translation.height) {
                    withAnimation(FpMotion.animation(FpMotion.quick, reduceMotion: reduceMotion)) { dragOffset = 0 }
                    return
                }
                let vertical = value.translation.height
                let predicted = value.predictedEndTranslation.height
                // Short-drama feeds should switch on a light flick, not a
                // quarter-screen drag. Keep a small guard against tap jitter.
                let threshold = min(64, max(40, height * 0.06))
                let flick = threshold * 1.4
                if vertical < -threshold || predicted < -flick {
                    advance(1, height: height)
                } else if vertical > threshold || predicted > flick {
                    advance(-1, height: height)
                } else {
                    withAnimation(FpMotion.animation(FpMotion.quick, reduceMotion: reduceMotion)) { dragOffset = 0 }
                }
            }
    }

    private var nextPlaybackState: FeedSlotState? {
        guard vm.items.indices.contains(vm.current + 1) else { return nil }
        return pool.state(at: vm.current + 1)
    }

    private func advance(_ direction: Int, height: CGFloat) {
        guard !animating else { return }
        pendingAutoAdvance = false
        let target = vm.current + direction
        guard vm.items.indices.contains(target) else {
            if direction > 0 { showEndOfFeedHint(height: height) }
            withAnimation(FpMotion.animation(FpMotion.quick, reduceMotion: reduceMotion)) { dragOffset = 0 }
            return
        }
        recordCurrent()
        if reduceMotion { vm.current = target; return }
        let targetId = vm.items[target].id
        let tab = vm.tabIndex
        animating = true
        withAnimation(FpMotion.animation(0.2, reduceMotion: reduceMotion)) {
            dragOffset = -CGFloat(direction) * height
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.21) {
            if visible, vm.tabIndex == tab, vm.items.indices.contains(target),
               vm.items[target].id == targetId {
                vm.current = target
            }
            dragOffset = 0
            animating = false
        }
    }

    /// Swiping past the last card used to snap back with no explanation.
    /// Say whether more is loading, failed, or the feed really ended, and
    /// switch automatically as soon as the next page arrives.
    private func showEndOfFeedHint(height: CGFloat) {
        if vm.loadingMore || vm.loading || vm.canLoadMore {
            pendingAutoAdvance = true
            pendingAdvanceHeight = height
            if !vm.loadingMore && !vm.loading { vm.loadMore() }
            toast.show("正在准备下一部…")
        } else if vm.error != nil {
            pendingAutoAdvance = false
            toast.show("加载失败，请稍后重试")
        } else {
            pendingAutoAdvance = false
            toast.show("没有更多了")
        }
    }

    private func consumePendingAutoAdvanceIfPossible() {
        guard pendingAutoAdvance else { return }
        if vm.items.indices.contains(vm.current + 1) {
            switchToPendingNextIfReady()
        } else if !vm.loading && !vm.loadingMore {
            pendingAutoAdvance = false
            if vm.error != nil {
                toast.show("加载失败，请稍后重试")
            } else if !vm.canLoadMore {
                toast.show("没有更多了")
            }
        }
    }

    private func switchToPendingNextIfReady() {
        guard pendingAutoAdvance, !animating,
              vm.items.indices.contains(vm.current + 1) else { return }
        let next = vm.current + 1
        let state = pool.state(at: next)
        if case .error = state {
            pendingAutoAdvance = false
            toast.show("下一部视频准备失败，请重试或继续滑动")
            return
        }
        // With preloading enabled, wait until the next decoder is actually
        // ready; with preloading disabled there is no standby slot, so switch
        // as soon as the item exists and let it resolve as the active card.
        guard state == .ready || preloadWindow == 0 else { return }
        pendingAutoAdvance = false
        let height = pendingAdvanceHeight
        DispatchQueue.main.async { [self] in
            guard !animating, vm.items.indices.contains(vm.current + 1),
                  visible, active, vm.tabIndex >= 0 else { return }
            let currentState = pool.state(at: vm.current + 1)
            if preloadWindow > 0, currentState != .ready { return }
            advance(1, height: height)
        }
    }

    private func refreshPlaybackPreferences() {
        pool.setAudioBoost(db: settings.audioBoostGainDb(isShortDrama: source.presentsShortDramaFeed))
        pool.updatePreferences(source: source, quality: settings.settings.defaultQuality,
                               speed: settings.settings.defaultSpeed)
    }

    private func applyResume(to index: Int) {
        guard vm.items.indices.contains(index) else { return }
        let resume = vm.resumePosition(for: vm.items[index])
        // A live or preserved position always wins over stored history.
        guard resume > 0, pool.positionMs(at: index) == 0 else { return }
        pool.seek(index: index, to: Double(resume) / 1000)
    }

    private func syncPool() {
        guard visible, active, !vm.items.isEmpty, !dataSaverBlocking else {
            pool.releaseAll()
            return
        }
        pool.setup(allowPreload: preloadWindow > 0, preloadCount: preloadWindow,
                   defaultSpeed: settings.settings.defaultSpeed,
                   muted: source.uiManifest.display.previewMuted)
        refreshPlaybackPreferences()
        let current = min(vm.current, vm.items.count - 1)
        pool.update(items: vm.items, current: current)
        applyResume(to: current)
    }

    // MARK: - chrome

    private var topChrome: some View {
        VStack(spacing: 0) {
            HStack(spacing: 4) {
                if !source.uiManifest.usableNavigationGroups(capabilities: source.capabilities).isEmpty {
                    V2NavButton(source: source, tint: .white)
                } else if source.supports(Cap.search) {
                    Color.clear.frame(width: FpTouch.icon, height: FpTouch.icon)
                        .allowsHitTesting(false).accessibilityHidden(true)
                }
                GeometryReader { geo in
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 6) {
                            ForEach(Array(vm.tabs.enumerated()), id: \.offset) { index, tab in
                                Button {
                                    recordCurrent()
                                    vm.selectTab(index)
                                } label: {
                                    VStack(spacing: 3) {
                                        Text(tab.title).fpFont(.body).lineLimit(1)
                                            .fontWeight(index == vm.tabIndex ? .semibold : .regular)
                                            .foregroundStyle(index == vm.tabIndex ? FpColor.cinemaText : FpColor.cinemaText2)
                                        Capsule()
                                            .fill(index == vm.tabIndex ? FpColor.cinemaAccent : Color.clear)
                                            .frame(width: 16, height: 2.5)
                                    }
                                    .padding(.horizontal, 10)
                                    .frame(minWidth: 44, minHeight: 36)
                                    .contentShape(Rectangle())
                                }
                                .buttonStyle(FpCardButtonStyle())
                            }
                        }
                        .frame(minWidth: geo.size.width, alignment: .center)
                    }
                }
                .frame(height: FpTouch.tabHeight)
                if source.supports(Cap.search) {
                    FpIconButton(icon: FpIcons.search, label: "搜索", tint: .white) { navigation.open(.search) }
                }
            }
            .padding(.horizontal, FpSpacing.x2).padding(.top, FpSpacing.x1)
            Spacer()
        }
    }

    @ViewBuilder
    private var overlayStates: some View {
        if vm.items.isEmpty {
            EmptyView()
        } else if vm.items.indices.contains(vm.current) {
            VStack(spacing: FpSpacing.x2) {
                Spacer()
                if let error = vm.error {
                    HStack(spacing: FpSpacing.x2) {
                        Text(error)
                            .fpFont(.body).foregroundStyle(.white)
                            .lineLimit(2)
                        Button("重试") { vm.retry() }
                            .buttonStyle(FpGhostButtonStyle())
                    }
                    .padding(FpSpacing.x3)
                    .fpMediaShadow()
                    .padding(.horizontal, 32)
                }
                if case .error(let message) = pool.state(at: vm.current) {
                    HStack(spacing: FpSpacing.x2) {
                        Text(message.isEmpty ? "当前视频播放失败" : message)
                            .fpFont(.body).foregroundStyle(.white)
                            .lineLimit(2)
                        Button("重试") {
                            paused = false
                            pool.retry(vm.current)
                            updatePlayback()
                        }
                        .buttonStyle(FpGhostButtonStyle())
                    }
                    .padding(FpSpacing.x3)
                    .fpMediaShadow()
                    .padding(.horizontal, 32)
                } else if dataSaverBlocking {
                    VStack(spacing: 6) {
                        Image(systemName: FpIcons.play).font(.system(size: 30, weight: .semibold))
                            .foregroundStyle(.white)
                        Text("省流量模式：点击播放当前内容")
                            .fpFont(.micro).foregroundStyle(.white.opacity(0.86))
                    }
                    .fpMediaShadow().allowsHitTesting(false)
                } else if active && !paused && pool.state(at: vm.current).isLoading {
                    PlaybackWait(text: pool.state(at: vm.current) == .resolving ? "正在准备…" : "正在缓冲…")
                        .id(vm.current)
                }
                Spacer()
            }
        }
    }

    private var emptyOrLoading: some View {
        Group {
            if vm.loading {
                VStack(spacing: FpSpacing.x3) {
                    ProgressView().tint(FpColor.cinemaAccent).scaleEffect(1.2)
                    Text("正在打开 \(source.record.name)…")
                        .fpFont(.body).foregroundStyle(FpColor.cinemaText2)
                }
            } else if let error = vm.error {
                FpStateView(
                    icon: FpIcons.warning,
                    title: error.contains("登录") ? "这个频道需要登录" : "加载失败",
                    message: error,
                    actionTitle: error.contains("登录") ? "登录" : "重试",
                    action: {
                        if error.contains("登录"), source.supports(Cap.auth) {
                            auth.require(source) { vm.refresh() }
                        } else {
                            vm.retry()
                        }
                    }
                )
                .environment(\.colorScheme, .dark)
            } else if vm.empty {
                FpStateView(
                    icon: FpIcons.empty,
                    title: "这里还没有内容",
                    message: "请稍后刷新试试。",
                    actionTitle: "刷新",
                    action: { vm.refresh() }
                )
                .environment(\.colorScheme, .dark)
            }
        }
    }

    // MARK: - actions

    private func togglePlayback() {
        tapFlag.didTogglePaused = false
        if hidden { reveal(); return }
        if dataSaverBlocking {
            dataSaverOptIn = true
            paused = false
            if !dataSaverHintShown {
                dataSaverHintShown = true
                toast.show("正在使用移动网络播放，已关闭后续预加载")
            }
            syncPool()
            updatePlayback()
            return
        }
        if case .error = pool.state(at: vm.current) { return }
        paused.toggle()
        tapFlag.didTogglePaused = true
        updatePlayback()
        if paused { recordCurrent() }
    }

    private func reference(for item: Item, slot: Int) -> EpisodeReference? {
        let resolved = pool.episodeId(at: slot)
        let episodeId = (resolved.isEmpty ? item.extraString("vid") : resolved)
            .trimmingCharacters(in: .whitespacesAndNewlines)
        guard !item.id.isEmpty, !episodeId.isEmpty || !source.supports(Cap.episodes) else { return nil }
        return EpisodeReference(itemId: item.id, episodeId: episodeId)
    }

    private func interactions(for ref: EpisodeReference, item: Item) -> EpisodeInteractions {
        let feedValues = EpisodeInteractions.from(item.extra ?? [:])
        // A feed card's episode-specific counters belong to the declared preview only.
        let fallback = item.extraString("vid") == ref.episodeId ? feedValues
            : EpisodeInteractions(favorites: feedValues.favorites)
        var values = episodeInteractions[ref]?.fillingMissing(from: fallback) ?? fallback
        if source.usesLocalVideoLikes {
            values.likes = nil
            values.liked = episodeInteractions[ref]?.liked
        }
        return values
    }

    private func loadInteractions(for ref: EpisodeReference, item: Item) async {
        let revision = reactionRevision
        if episodeInteractions.count >= 96, episodeInteractions[ref] == nil {
            episodeInteractions = episodeInteractions.filter { pendingLikes.contains($0.key) }
        }
        if source.usesLocalVideoLikes {
            let liked = try? await library.localVideoLiked(sourceId: source.record.id, ref: ref)
            guard !Task.isCancelled, revision == reactionRevision, !pendingLikes.contains(ref) else { return }
            episodeInteractions[ref, default: EpisodeInteractions()].liked = liked
        }
        guard !Task.isCancelled, !ref.episodeId.isEmpty, source.supports(Cap.stats),
              let stats = try? await source.stats(ids: [ref.itemId], vid: ref.episodeId),
              let entry = stats[ref.itemId], !Task.isCancelled, !pendingLikes.contains(ref) else { return }
        guard revision == reactionRevision else { return }
        var values = entry.interactions.fillingMissing(from: interactions(for: ref, item: item))
        if source.usesLocalVideoLikes { values.liked = episodeInteractions[ref]?.liked; values.likes = nil }
        episodeInteractions[ref] = values
    }

    private func doubleLike(_ item: Item, ref: EpisodeReference) {
        reveal()
        guard source.supports(Cap.like) || source.usesLocalVideoLikes else { return }
        withAnimation(FpMotion.animation(FpMotion.quick, reduceMotion: reduceMotion)) { heartVisible = true }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.45) { heartVisible = false }
        like(item, ref: ref, force: true)
    }

    private func like(_ item: Item, ref: EpisodeReference, force: Bool = false) {
        guard source.supports(Cap.like) || source.usesLocalVideoLikes, !pendingLikes.contains(ref) else { return }
        let action: () -> Void = {
            Task {
                guard registry.activeRecord?.id == source.record.id,
                      currentItem.flatMap({ reference(for: $0, slot: vm.current) }) == ref,
                      pendingLikes.insert(ref).inserted else { return }
                reactionRevision &+= 1
                defer { pendingLikes.remove(ref); reactionRevision &+= 1 }
                let original = interactions(for: ref, item: item)
                let target = force || original.liked != true
                guard original.liked != target else { return }
                var optimistic = original
                optimistic.applyLike(target)
                episodeInteractions[ref] = optimistic
                do {
                    try await source.saveVideoLike(target, item: item, ref: ref,
                                                   index: item.extraInt("episode_index"), library: library)
                } catch {
                    episodeInteractions[ref] = original
                    toast.show((error as? SourceError)?.message ?? "点赞失败")
                }
            }
        }
        if source.videoLikeNeedsLogin { gated(action) } else { action() }
    }

    private func comment(_ item: Item, ref: EpisodeReference) {
        guard source.supports(Cap.comments), currentItem?.id == item.id else { return }
        commentsItem = CommentTarget(item: item, episodeId: ref.episodeId)
    }

    private func watchFull(_ item: Item) {
        guard source.supports(Cap.play), currentItem?.id == item.id, active, !animating else { return }
        recordCurrent()
        // Stop the feed decoder before the full-screen player starts so their
        // audio/video can never overlap during the handoff.
        pool.pause()
        PlaybackEngine.deactivateAudioSession(owner: audioOwner)
        let resolved = pool.episodeId(at: vm.current)
        let episodeId = resolved.isEmpty ? item.extraString("vid") : resolved
        // Zero on a live player is intentional (e.g. after a rewind). Only use
        // stored progress while the preview has not produced a player yet.
        let position = pool.player(at: vm.current) == nil
            ? (episodeId.isEmpty ? 0 : vm.resumePosition(for: item)) : pool.positionMs(at: vm.current)
        player.open(PlaybackRequest(
            sourceId: source.record.id, itemId: item.id, title: item.title,
            cover: item.cover, episodeId: episodeId, startPositionMs: position,
            originIsFeed: true, episodeCount: item.episodeCount, albumId: item.albumId,
            contentType: item.extraString("content_type")
        ))
    }

    private func gated(_ action: @escaping () -> Void) {
        if source.supports(Cap.auth), registry.account.loggedIn != true {
            auth.require(source, action: action)
        } else {
            action()
        }
    }

    private func handleTabDidChange(_ notification: Notification) {
        guard let info = notification.userInfo,
              let raw = info["selected"] as? String,
              let selected = AppTab(rawValue: raw) else { return }
        if selected == .home {
            guard visible, !covered, UIApplication.shared.applicationState == .active else { return }
            if navigation.feedChromeHidden { navigation.feedChromeHidden = false }
            if configured {
                let generationChanged = observedNetworkGeneration != network.generation
                observedNetworkGeneration = network.generation
                if generationChanged { pool.networkChanged() }
                syncPool()
            }
            updatePlayback()
        } else {
            pendingAutoAdvance = false
            recordCurrent()
            updatePlayback()
        }
    }

    private func handleAudioInterruption(_ notification: Notification) {
        guard let raw = notification.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt,
              let type = AVAudioSession.InterruptionType(rawValue: raw) else { return }
        switch type {
        case .began:
            let wasPlaying = active && !paused && !vm.items.isEmpty && pool.isPlaying
            interruptedWhilePlaying = wasPlaying
            guard wasPlaying else { return }
            recordCurrent()
            pool.pause()
            PlaybackEngine.deactivateAudioSession(owner: audioOwner)
            PlaybackEngine.releaseIdleTimer("feed-\(audioOwner)")
        case .ended:
            let rawOptions = notification.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0
            let shouldResume = AVAudioSession.InterruptionOptions(rawValue: rawOptions).contains(.shouldResume)
            let resume = interruptedWhilePlaying
            interruptedWhilePlaying = false
            guard resume else { return }
            if shouldResume {
                if active && !paused { updatePlayback() }
            } else if !paused {
                paused = true
                reveal()
                updatePlayback()
            }
        @unknown default:
            break
        }
    }

    private func handleAudioRouteChange(_ notification: Notification) {
        guard let raw = notification.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt,
              let reason = AVAudioSession.RouteChangeReason(rawValue: raw),
              reason == .oldDeviceUnavailable else { return }
        guard active, !paused, !vm.items.isEmpty else { return }
        recordCurrent()
        paused = true
        reveal()
        updatePlayback()
        toast.show("音频输出已断开，已暂停播放")
    }

    private func handleMemoryWarning() {
        pool.trimMemory()
        guard episodeInteractions.count > 16 else { return }
        if let currentRef = currentItem.flatMap({ reference(for: $0, slot: vm.current) }) {
            episodeInteractions = episodeInteractions.filter {
                pendingLikes.contains($0.key) || $0.key == currentRef
            }
        } else {
            episodeInteractions = episodeInteractions.filter { pendingLikes.contains($0.key) }
        }
    }

    private func recordCurrent() {
        guard vm.items.indices.contains(vm.current),
              let player = pool.player(at: vm.current),
              let duration = player.currentItem?.duration.seconds, duration.isFinite, duration > 0 else { return }
        let position = player.currentTime().seconds
        guard position.isFinite, position > 0 else { return }
        vm.recordHistory(
            item: vm.items[vm.current],
            episodeId: pool.episodeId(at: vm.current),
            positionMs: fpMillis(position),
            durationMs: fpMillis(duration)
        )
    }
}

struct FeedCardView: View {
    let item: Item
    let synopsis: String
    let insets: EdgeInsets
    let player: AVPlayer?
    let progressModel: FeedProgressModel?
    let episodeAvailable: Bool
    let landscapeVideo: Bool?
    let canComment: Bool
    let engagement: EpisodeInteractions
    let bookmarkLabel: String?
    let bookmarked: Bool
    let bookmarkBusy: Bool
    let likeBusy: Bool
    let capabilities: Set<String>
    let paused: Bool
    let hidden: Bool
    let keepProgress: Bool
    let onSingleTap: () -> Void
    let onDoubleTap: () -> Void
    @State private var lastTapAt: TimeInterval = 0
    let onDetail: () -> Void
    let onSynopsis: () -> Void
    let onLike: () -> Void
    let onBookmark: () -> Void
    let onComment: () -> Void
    let onWatchFull: () -> Void
    let onNext: () -> Void
    let onPrevious: () -> Void
    @State private var tapSuppressed = false

    var body: some View {
        GeometryReader { geo in
            let usable = geo.size.height - insets.top - insets.bottom
            let compact = usable < 510 || geo.size.width < 350
            // Landscape clips in the vertical feed sit slightly above the
            // geometric center. Keep the title/meta overlay anchored as before
            // and only lift the video frame itself.
            let landscapeInPortrait = landscapeVideo == true && geo.size.height > geo.size.width
            let videoLift: CGFloat = landscapeInPortrait
                ? min(64, max(40, geo.size.height * 0.065))
                : 0
            let bottom = insets.bottom + FpTouch.bottomNav
            let progressBottom = hidden ? 0 : bottom + 14
            ZStack(alignment: .bottom) {
                Color.black
                PlayerLayerView(player: player, gravity: gravity(for: geo.size))
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .offset(y: -videoLift)
                if !hidden { FpMediaScrim().allowsHitTesting(false) }
                videoGestures
                if !hidden {
                    Group {
                        if compact && geo.size.width <= 490 && usable >= 380 {
                            VStack(alignment: .leading, spacing: 0) {
                                rail(compact: true)
                                info(compact: true)
                            }
                        } else {
                            HStack(alignment: .bottom, spacing: FpSpacing.x3) {
                                info(compact: compact)
                                // Raise only the right action rail; keep the
                                // left title/meta block anchored where it was.
                                rail(compact: compact && geo.size.width > 490)
                                    .offset(y: -min(72, max(48, geo.size.height * 0.075)))
                            }
                        }
                    }
                    .fpMediaShadow().transition(.opacity)
                    .padding(.horizontal, FpSpacing.x4)
                    .padding(.bottom, bottom + 18)
                }
                if !hidden || keepProgress {
                    if let progressModel {
                        FeedProgressLine(model: progressModel)
                            .padding(.bottom, progressBottom)
                    } else {
                        FpProgressLine(progress: 0)
                            .padding(.bottom, progressBottom)
                    }
                }
            }
            .frame(width: geo.size.width, height: geo.size.height)
            .clipped()
        }
        .simultaneousGesture(
            DragGesture(minimumDistance: 8)
                .onChanged { _ in tapSuppressed = true }
                .onEnded { _ in
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.18) { tapSuppressed = false }
                }
        )
    }

    private func gravity(for size: CGSize) -> AVLayerVideoGravity {
        // Use the resolved stream dimensions, not AVPlayerItem.presentationSize:
        // presentationSize starts at .zero and then changes mid-playback, which
        // made portrait and landscape cards visibly jump/scale when the first
        // frame arrived.
        guard let landscape = landscapeVideo else { return .resizeAspect }
        return landscape == (size.width > size.height) ? .resizeAspectFill : .resizeAspect
    }

    private var videoGestures: some View {
        Group {
            if episodeAvailable && (capabilities.has(Cap.like) || capabilities.has(Cap.play)) {
                Color.clear.contentShape(Rectangle())
                    .gesture(TapGesture().onEnded {
                        let now = ProcessInfo.processInfo.systemUptime
                        if now - lastTapAt < 0.28 {
                            lastTapAt = 0
                            onDoubleTap()
                        } else {
                            lastTapAt = now
                            onSingleTap()
                        }
                    })
            } else {
                Color.clear.contentShape(Rectangle()).onTapGesture(perform: onSingleTap)
            }
        }
        .accessibilityElement().accessibilityAddTraits(.isButton)
        .accessibilityLabel(hidden ? "显示操作" : paused ? "播放" : "暂停").accessibilityAction { onSingleTap() }
        .accessibilityAction(named: Text("下一条")) { onNext() }
        .accessibilityAction(named: Text("上一条")) { onPrevious() }
    }

    private func title(compact: Bool) -> some View {
        Text(item.title).fpFont(.title)
            .foregroundStyle(FpColor.cinemaText)
            .lineLimit(compact ? 1 : 2).minimumScaleFactor(0.8)
            .multilineTextAlignment(.leading)
    }

    private func info(compact: Bool) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 4) {
                title(compact: compact)
                if capabilities.has(Cap.detail) {
                    Button {
                        guard !tapSuppressed else { return }
                        onDetail()
                    } label: {
                        Image(systemName: FpIcons.chevronRight)
                            .font(.system(size: 15, weight: .bold))
                            .foregroundStyle(FpColor.cinemaText)
                            .frame(width: 40, height: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(FpCardButtonStyle())
                    .accessibilityLabel("查看作品详情")
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if !synopsis.isEmpty && synopsis != item.title {
                ViewThatFits(in: .horizontal) {
                    Text(synopsis).lineLimit(1).fixedSize(horizontal: true, vertical: false)
                    Button { if !tapSuppressed { onSynopsis() } } label: {
                        HStack(alignment: .lastTextBaseline, spacing: 6) {
                            Text(synopsis).lineLimit(compact ? 1 : 2).multilineTextAlignment(.leading)
                            Text("展开").fpFont(.micro).fixedSize()
                        }
                        .frame(minHeight: 44).contentShape(Rectangle())
                    }
                    .buttonStyle(FpCardButtonStyle()).accessibilityHint("展开完整简介")
                }
                .fpFont(.body).foregroundStyle(.white)
            } else if !item.tags.isEmpty && !compact {
                Text(item.tags.prefix(3).joined(separator: " / "))
                    .fpFont(.body).foregroundStyle(FpColor.cinemaText2).lineLimit(1)
            }
            if capabilities.has(Cap.play) {
                Button { if !tapSuppressed { onWatchFull() } } label: {
                    HStack(spacing: 8) {
                        let hasList = capabilities.has(Cap.episodes) && item.episodeCount != 1
                        Image(systemName: hasList ? FpIcons.list : FpIcons.play).font(.system(size: 14, weight: .medium))
                            .accessibilityHidden(true)
                        if hasList && item.episodeCount > 0 { Text("全 \(item.episodeCount) 集") }
                        Text(hasList ? "观看全集" : "完整播放").fontWeight(.semibold)
                        Image(systemName: FpIcons.chevronRight).font(.system(size: 10, weight: .semibold))
                            .accessibilityHidden(true)
                    }
                    .fpFont(.body).lineLimit(1).minimumScaleFactor(0.75)
                    .foregroundStyle(FpColor.cinemaAccent)
                    .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    .contentShape(Rectangle())
                }
                .buttonStyle(FpCardButtonStyle()).accessibilityHint("从当前集进入完整播放")
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func rail(compact: Bool) -> some View {
        let layout = compact ? AnyLayout(HStackLayout(spacing: 0)) : AnyLayout(VStackLayout(spacing: 18))
        return layout {
            if episodeAvailable && (capabilities.has(Cap.like) || capabilities.has(Cap.play)) {
                let local = !capabilities.has(Cap.like)
                FpActionRailButton(icon: FpIcons.heart, label: local ? "本机点赞" : "点赞",
                                   count: local ? "本机" : countText(engagement.likes), active: engagement.liked == true, action: onLike)
                    .disabled(likeBusy)
            }
            if let bookmarkLabel {
                FpActionRailButton(icon: FpIcons.bookmark, label: bookmarkLabel,
                                   active: bookmarked, action: onBookmark)
                    .disabled(bookmarkBusy)
            }
            if canComment && capabilities.has(Cap.comments) {
                FpActionRailButton(icon: FpIcons.comment, label: "本集评论",
                                   count: countText(engagement.comments), action: onComment)
            }
        }
    }

    private func countText(_ value: Int64?) -> String {
        value.map(fpCompact) ?? ""
    }
}

/// Isolates twice-per-second progress updates to the thin progress line so the
/// whole pager/top chrome does not rebuild on every playback tick.
private struct FeedProgressLine: View {
    @ObservedObject var model: FeedProgressModel

    var body: some View {
        FpProgressLine(progress: model.value)
    }
}

import AVFoundation
import Combine
import UIKit

/// One muted, looping preview player shared by poster cards. The first tap on
/// a preview-enabled card starts its preview; tapping the same card again
/// stops the preview and lets the card open detail/play. Starting another card
/// stops the previous preview automatically.
@MainActor
final class FpCardPreviewCenter: ObservableObject {
    static let shared = FpCardPreviewCenter()

    @Published private(set) var activeItemId: String?
    @Published private(set) var loading = false
    let player = AVPlayer()

    private var currentItem: AVPlayerItem?
    private var statusObservation: NSKeyValueObservation?
    private var endObserver: NSObjectProtocol?
    private var failure: (() -> Void)?

    private init() {
        player.actionAtItemEnd = .none
        player.automaticallyWaitsToMinimizeStalling = true
        player.isMuted = true
        // Cards in hidden tabs stay mounted with opacity 0; stop previews on
        // tab changes and whenever the app leaves the foreground so they do
        // not keep decoding/playing sound behind another screen.
        for name in [Notification.Name.fpTabDidChange, UIApplication.willResignActiveNotification] {
            NotificationCenter.default.addObserver(forName: name, object: nil, queue: .main) { [weak self] _ in
                Task { @MainActor in self?.stop() }
            }
        }
    }

    func start(itemId: String, urlString: String, muted: Bool, onFailure: @escaping () -> Void) {
        stop()
        guard let url = URL(string: urlString),
              let scheme = url.scheme?.lowercased(), scheme == "http" || scheme == "https" else {
            onFailure()
            return
        }
        // Build through PlaybackEngine so source-declared media headers
        // (Referer/User-Agent) are attached to preview CDN requests too.
        let stream = Stream(
            id: "card-preview", quality: "", height: 0, width: 0, bandwidth: 0,
            codec: "h264", container: "mp4", url: url.absoluteString,
            mimeType: "video/mp4", extra: nil
        )
        let item = PlaybackEngine.makeItem(stream: stream, plan: nil, preview: true)
        currentItem = item
        failure = onFailure
        activeItemId = itemId
        loading = true
        player.isMuted = muted
        statusObservation = item.observe(\.status, options: [.initial, .new]) { [weak self] observed, _ in
            Task { @MainActor in
                guard let self, self.currentItem === observed else { return }
                switch observed.status {
                case .readyToPlay:
                    if self.loading { self.loading = false }
                    self.player.play()
                case .failed:
                    self.fail()
                default:
                    break
                }
            }
        }
        endObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime, object: item, queue: .main
        ) { [weak self] _ in
            Task { @MainActor in
                guard let self, self.currentItem === item else { return }
                self.player.seek(to: .zero)
                self.player.play()
            }
        }
        player.replaceCurrentItem(with: item)
    }

    func stop() {
        statusObservation?.invalidate()
        statusObservation = nil
        if let endObserver {
            NotificationCenter.default.removeObserver(endObserver)
            self.endObserver = nil
        }
        player.pause()
        player.replaceCurrentItem(with: nil)
        currentItem = nil
        activeItemId = nil
        loading = false
        failure = nil
    }

    func stopIfActive(_ itemId: String) {
        if activeItemId == itemId { stop() }
    }

    private func fail() {
        let callback = failure
        stop()
        callback?()
    }
}

import AVFoundation
import AVKit
import Combine
import Foundation

/// Owns the AVPictureInPictureController for the full-screen player's
/// AVPlayerLayer. All public calls come from the main actor; AVKit delegate
/// callbacks update published state on the main queue so SwiftUI can mirror
/// enter/exit into PlayerViewModel and restore inline chrome.
final class PlayerPictureInPictureController: NSObject, ObservableObject, AVPictureInPictureControllerDelegate {
    @Published private(set) var isPossible = false
    @Published private(set) var isActive = false
    @Published private(set) var lastStopWasRestore = false
    @Published private(set) var failureCount = 0

    var onRestore: (() -> Void)?

    private var controller: AVPictureInPictureController?
    private weak var layer: AVPlayerLayer?
    private weak var player: AVPlayer?
    private var possibleObservation: NSKeyValueObservation?
    private var starting = false
    private var autoStart = false

    var isStarting: Bool { starting }

    func attach(layer: AVPlayerLayer, player: AVPlayer, autoStart: Bool) {
        if self.layer === layer, self.player === player, controller != nil {
            updateAutoStart(autoStart)
            return
        }
        guard AVPictureInPictureController.isPictureInPictureSupported() else {
            detach()
            return
        }
        detach()
        self.layer = layer
        self.player = player
        self.autoStart = autoStart
        let controller = AVPictureInPictureController(playerLayer: layer)
        controller.delegate = self
        controller.canStartPictureInPictureAutomaticallyFromInline = autoStart
        self.controller = controller
        possibleObservation = controller.observe(\.isPictureInPicturePossible, options: [.initial, .new]) { [weak self] controller, _ in
            let possible = controller.isPictureInPicturePossible
            DispatchQueue.main.async {
                guard let self, self.controller === controller else { return }
                if self.isPossible != possible { self.isPossible = possible }
            }
        }
    }

    func updateAutoStart(_ enabled: Bool) {
        autoStart = enabled
        controller?.canStartPictureInPictureAutomaticallyFromInline = enabled
    }

    func start() {
        guard let controller else { return }
        guard controller.isPictureInPicturePossible, !controller.isPictureInPictureActive, !starting else { return }
        starting = true
        lastStopWasRestore = false
        controller.startPictureInPicture()
        DispatchQueue.main.asyncAfter(deadline: .now() + 2.5) { [weak self] in
            guard let self, self.starting, !(self.controller?.isPictureInPictureActive ?? false) else { return }
            self.starting = false
        }
    }

    func stop() {
        starting = false
        guard let controller else { return }
        if controller.isPictureInPictureActive {
            controller.stopPictureInPicture()
        }
    }

    func detach() {
        starting = false
        possibleObservation?.invalidate()
        possibleObservation = nil
        if let controller {
            controller.delegate = nil
            if controller.isPictureInPictureActive {
                controller.stopPictureInPicture()
            }
        }
        controller = nil
        layer = nil
        player = nil
        if isPossible { isPossible = false }
        if isActive { isActive = false }
    }

    // MARK: - AVPictureInPictureControllerDelegate

    func pictureInPictureControllerWillStartPictureInPicture(_ pictureInPictureController: AVPictureInPictureController) {
        lastStopWasRestore = false
        if !isActive { isActive = true }
    }

    func pictureInPictureControllerDidStartPictureInPicture(_ pictureInPictureController: AVPictureInPictureController) {
        starting = false
        if !isActive { isActive = true }
    }

    func pictureInPictureController(
        _ pictureInPictureController: AVPictureInPictureController,
        failedToStartPictureInPictureWithError error: Error
    ) {
        starting = false
        if isActive { isActive = false }
        failureCount &+= 1
    }

    func pictureInPictureControllerWillStopPictureInPicture(_ pictureInPictureController: AVPictureInPictureController) {
    }

    func pictureInPictureControllerDidStopPictureInPicture(_ pictureInPictureController: AVPictureInPictureController) {
        starting = false
        if isActive { isActive = false }
    }

    func pictureInPictureController(
        _ pictureInPictureController: AVPictureInPictureController,
        restoreUserInterfaceForPictureInPictureStopWithCompletionHandler completionHandler: @escaping (Bool) -> Void
    ) {
        lastStopWasRestore = true
        onRestore?()
        completionHandler(true)
    }
}

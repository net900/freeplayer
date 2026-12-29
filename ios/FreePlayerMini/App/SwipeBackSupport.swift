import SwiftUI
import UIKit

/// Re-enables the system interactive pop gesture for the custom, hidden-bar
/// NavigationStacks used across the app. Without restoring the recognizer's
/// delegate, hiding the navigation bar disables edge-swipe back on iOS.
struct FpSwipeBackEnabler: UIViewControllerRepresentable {
    final class Coordinator: NSObject, UIGestureRecognizerDelegate {
        weak var navigation: UINavigationController?

        func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
            guard let navigation else { return false }
            return navigation.viewControllers.count > 1 && navigation.transitionCoordinator == nil
        }
    }

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIViewController(context: Context) -> Installer {
        let controller = Installer()
        controller.coordinator = context.coordinator
        return controller
    }

    func updateUIViewController(_ controller: Installer, context: Context) {
        controller.install()
    }

    final class Installer: UIViewController {
        weak var coordinator: Coordinator?

        override func viewDidLoad() {
            super.viewDidLoad()
            view.backgroundColor = .clear
            view.isUserInteractionEnabled = false
        }

        override func didMove(toParent parent: UIViewController?) {
            super.didMove(toParent: parent)
            install()
        }

        override func viewDidAppear(_ animated: Bool) {
            super.viewDidAppear(animated)
            install()
        }

        func install() {
            DispatchQueue.main.async { [weak self] in
                guard let self, let navigation = self.navigationController,
                      let gesture = navigation.interactivePopGestureRecognizer,
                      let coordinator = self.coordinator else { return }
                coordinator.navigation = navigation
                gesture.delegate = coordinator
                gesture.isEnabled = true
            }
        }
    }
}

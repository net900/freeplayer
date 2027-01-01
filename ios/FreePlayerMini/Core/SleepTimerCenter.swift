import Foundation
import Combine
import Darwin
import UIKit

extension Notification.Name {
    static let fpSleepTimerFired = Notification.Name("fpSleepTimerFired")
}

/// App-wide sleep timer. The deadline is persisted so a timer restored after a
/// short suspension still expires; once it fires, playback is stopped through
/// `fpSleepTimerFired` and the app exits cleanly.
@MainActor
final class SleepTimerCenter: ObservableObject {
    @Published private(set) var deadline: Date?
    @Published private(set) var minutes: Int?
    @Published private(set) var remainingSeconds: Int = 0

    private static let deadlineKey = "sleep_timer_deadline"
    private static let minutesKey = "sleep_timer_minutes"
    private var ticker: Task<Void, Never>?

    var isActive: Bool { deadline != nil }

    /// Shorter text for menu rows, e.g. "剩余 29 分钟".
    var statusText: String {
        guard isActive else { return "关闭" }
        let mins = max(1, Int(ceil(Double(remainingSeconds) / 60.0)))
        return "剩余 \(mins) 分钟"
    }

    /// Compact countdown shown in the player controls/more row.
    var countdownText: String {
        let total = max(0, remainingSeconds)
        return String(format: "%02d:%02d", total / 60, total % 60)
    }

    init() {
        let savedDeadline = UserDefaults.standard.double(forKey: Self.deadlineKey)
        let savedMinutes = UserDefaults.standard.integer(forKey: Self.minutesKey)
        if savedDeadline > Date().timeIntervalSince1970 {
            let date = Date(timeIntervalSince1970: savedDeadline)
            deadline = date
            minutes = savedMinutes > 0 ? savedMinutes : nil
            remainingSeconds = max(1, Int(ceil(date.timeIntervalSinceNow)))
            ticker = Task { @MainActor [weak self] in
                await self?.tickLoop()
            }
        } else {
            UserDefaults.standard.removeObject(forKey: Self.deadlineKey)
            UserDefaults.standard.removeObject(forKey: Self.minutesKey)
        }
    }

    func start(minutes: Int) {
        let clamped = min(max(minutes, 1), 24 * 60)
        let target = Date().addingTimeInterval(Double(clamped) * 60)
        deadline = target
        self.minutes = clamped
        remainingSeconds = clamped * 60
        UserDefaults.standard.set(target.timeIntervalSince1970, forKey: Self.deadlineKey)
        UserDefaults.standard.set(clamped, forKey: Self.minutesKey)
        startTicker()
    }

    func cancel() {
        ticker?.cancel()
        ticker = nil
        deadline = nil
        minutes = nil
        remainingSeconds = 0
        UserDefaults.standard.removeObject(forKey: Self.deadlineKey)
        UserDefaults.standard.removeObject(forKey: Self.minutesKey)
    }

    private func startTicker() {
        ticker?.cancel()
        ticker = Task { @MainActor [weak self] in
            await self?.tickLoop()
        }
    }

    private func tickLoop() async {
        while !Task.isCancelled {
            guard let target = deadline else { return }
            let rem = target.timeIntervalSinceNow
            if rem <= 0 {
                expire()
                return
            }
            remainingSeconds = max(1, Int(ceil(rem)))
            let nap = min(max(rem, 0.05), 1.0)
            try? await Task.sleep(nanoseconds: UInt64(nap * 1_000_000_000))
        }
    }

    private func expire() {
        ticker?.cancel()
        ticker = nil
        deadline = nil
        minutes = nil
        remainingSeconds = 0
        UserDefaults.standard.removeObject(forKey: Self.deadlineKey)
        UserDefaults.standard.removeObject(forKey: Self.minutesKey)
        NotificationCenter.default.post(name: .fpSleepTimerFired, object: nil)
        Task { @MainActor in
            // Give the player/feed observers a moment to stop playback and save
            // progress before terminating the process.
            try? await Task.sleep(nanoseconds: 600_000_000)
            Darwin.exit(0)
        }
    }
}

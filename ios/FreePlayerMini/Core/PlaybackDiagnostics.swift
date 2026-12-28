import Foundation

/// Lightweight last-playback diagnostic snapshot shown in Settings/About.
/// Mirrors Android's PlaybackDiagnostics without collecting analytics.
struct PlaybackDiagnosticSnapshot: Codable, Equatable {
    var sourceId: String
    var sourceName: String
    var itemId: String
    var title: String
    var episode: String
    var quality: String
    var rate: Double
    var state: String
    var buffered: Double
    var nextEpisodeId: String
    var error: String
    var updatedAt: Int64
}

enum PlaybackDiagnosticsStore {
    private static let key = "playback_diagnostic_last_v1"

    static func load() -> PlaybackDiagnosticSnapshot? {
        guard let data = UserDefaults.standard.data(forKey: key),
              let value = try? JSONDecoder().decode(PlaybackDiagnosticSnapshot.self, from: data) else {
            return nil
        }
        return value
    }

    static func save(_ value: PlaybackDiagnosticSnapshot) {
        guard let data = try? JSONEncoder().encode(value) else { return }
        UserDefaults.standard.set(data, forKey: key)
    }

    static func clear() {
        UserDefaults.standard.removeObject(forKey: key)
    }
}

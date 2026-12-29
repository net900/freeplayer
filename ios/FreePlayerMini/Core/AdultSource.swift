import Foundation

/// A source is 18+ only when it is marked `adult: true`. Missing, false, or any
/// other value is treated as not 18+. Name, tag, rating and similar text matches
/// are not used.
func jsonMarksAdult(_ json: JSONObject?) -> Bool {
    guard let json, let value = json["adult"], !(value is NSNull) else { return false }
    if let flag = value as? Bool { return flag }
    if let number = value as? NSNumber, CFGetTypeID(number) == CFBooleanGetTypeID() {
        return number.boolValue
    }
    return false
}

func catalogMarksAdult(_ row: JSONObject) -> Bool { jsonMarksAdult(row) }

func manifestJsonMarksAdult(_ manifestJson: String) -> Bool {
    guard !manifestJson.isEmpty, let root = parseJSONObject(manifestJson) else { return false }
    return jsonMarksAdult(root) || jsonMarksAdult(root.obj("meta")) || jsonMarksAdult(root.obj("manifest"))
}

func stampAdultManifest(_ manifestJson: String, adult: Bool) -> String {
    guard adult else { return manifestJson }
    if manifestJson.isEmpty {
        return jsonStringify(["adult": true]) ?? "{\"adult\":true}"
    }
    guard var root = parseJSONObject(manifestJson) else {
        return jsonStringify(["adult": true]) ?? "{\"adult\":true}"
    }
    if var meta = root.obj("meta") {
        meta["adult"] = true
        root["meta"] = meta
    } else if var manifest = root.obj("manifest") {
        manifest["adult"] = true
        root["manifest"] = manifest
    } else {
        root["adult"] = true
    }
    return jsonStringify(root) ?? manifestJson
}

extension SourceRecord {
    func isVisibleWhen(_ hiddenAdvancedMode: Bool) -> Bool {
        enabled && (hiddenAdvancedMode || !isAdultSource)
    }
}

extension Array where Element == RecommendedSource {
    func visibleRecommendations(hiddenAdvancedMode: Bool) -> [RecommendedSource] {
        hiddenAdvancedMode ? self : filter { !$0.adult }
    }
}

/// Restore the explicitly chosen installed source; never invent a default source.
func startupSource(
    id: String,
    chosen: Bool,
    records: [SourceRecord],
    hiddenAdvancedMode: Bool
) -> String? {
    guard chosen else { return nil }
    let installed = records.filter { $0.isVisibleWhen(hiddenAdvancedMode) }
    if let saved = installed.first(where: { $0.id == id }) { return saved.id }
    return installed.first?.id
}

/// Settings > About version taps that unlock hidden advanced mode.
final class HiddenModeTaps {
    static let targetTaps = 5
    let window: TimeInterval
    private(set) var taps = 0
    private var lastAt = Date.distantPast

    var remaining: Int { max(0, Self.targetTaps - taps) }
    var isActive: Bool { taps > 0 }

    enum Event {
        case none, hint, enabled
    }

    init(window: TimeInterval = 2.5) {
        self.window = window
    }

    func reset() {
        taps = 0
        lastAt = Date.distantPast
    }

    /// Clear an unfinished sequence once the window since the last tap has elapsed.
    @discardableResult
    func expire(now: Date = Date()) -> Bool {
        guard taps > 0, lastAt != Date.distantPast else { return false }
        guard now.timeIntervalSince(lastAt) > window else { return false }
        reset()
        return true
    }

    func tap(now: Date = Date(), alreadyEnabled: Bool) -> Event {
        if alreadyEnabled {
            reset()
            return .none
        }
        expire(now: now)
        lastAt = now
        taps += 1
        switch taps {
        case 2: return .hint
        case Self.targetTaps:
            reset()
            return .enabled
        default: return .none
        }
    }
}

import Foundation

struct PlayerTrackChoice: Identifiable, Hashable {
    let id: String
    let label: String
}

struct SubtitleCue: Identifiable, Hashable {
    let id = UUID()
    var start: Double
    var end: Double
    var text: String
}

struct SubtitleTrack: Hashable {
    var url: String
    var label: String
    var language: String
    var mime: String
    var isDefault: Bool
}

/// Optional sidecar SRT/VTT/ASS tracks published in `plan.extra` or
/// `stream.extra`, plus the single `subtitle_url` shorthand used by V2 scripts.
enum SubtitleSupport {
    static func tracks(plan: MediaPlan?, stream: Stream?) -> [SubtitleTrack] {
        var out: [SubtitleTrack] = []
        var seen = Set<String>()
        func add(_ json: JSONObject) {
            let url = json.str("url").isEmpty ? json.str("src") : json.str("url")
            let trimmed = url.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty, trimmed.utf8.count <= 4096,
                  let parsed = URL(string: trimmed),
                  let scheme = parsed.scheme?.lowercased(), scheme == "http" || scheme == "https",
                  let host = parsed.host, !host.isEmpty, !HostPolicy.isPrivate(host),
                  parsed.user == nil, parsed.password == nil,
                  seen.insert(trimmed).inserted, out.count < 16 else { return }
            let mime = json.str("mime_type").isEmpty ? json.str("mime") : json.str("mime_type")
            let rawLabel = json.str("label").isEmpty ? json.str("name") : json.str("label")
            let rawLanguage = json.str("language").isEmpty ? json.str("lang") : json.str("language")
            out.append(SubtitleTrack(
                url: trimmed,
                label: rawLabel.trimmingCharacters(in: .whitespacesAndNewlines),
                language: rawLanguage.trimmingCharacters(in: .whitespacesAndNewlines),
                mime: mime,
                isDefault: json.bool("default")
            ))
        }
        func append(_ extra: JSONObject?) {
            guard let extra else { return }
            let array = extra.arr("subtitles")
                ?? extra.obj("subtitles")?.arr("items")
            if let array {
                for row in array.compactMap({ $0 as? JSONObject }) { add(row) }
            }
            let single = extra.str("subtitle_url").isEmpty
                ? extra.str("subtitle") : extra.str("subtitle_url")
            if !single.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                add(["url": single])
            }
        }
        append(stream?.extra)
        append(plan?.extra)
        return out
    }

    static func parse(_ text: String) -> [SubtitleCue] {
        let normalized = text
            .replacingOccurrences(of: "\u{FEFF}", with: "")
            .replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")
        let lines = normalized.components(separatedBy: "\n")
        if normalized.contains("[Events]") || normalized.contains("Dialogue:") {
            return parseASS(lines)
        }
        var cues: [SubtitleCue] = []
        var index = 0
        while index < lines.count && cues.count < 20_000 {
            let line = lines[index].trimmingCharacters(in: .whitespacesAndNewlines)
            if line.contains("-->") {
                let parts = line.components(separatedBy: "-->")
                if parts.count >= 2,
                   let start = parseTime(parts[0]),
                   let end = parseTime(parts[1]),
                   end > start {
                    index += 1
                    var textLines: [String] = []
                    while index < lines.count {
                        let row = lines[index].trimmingCharacters(in: .whitespacesAndNewlines)
                        if row.isEmpty || row.contains("-->") { break }
                        textLines.append(clean(row))
                        index += 1
                    }
                    let text = textLines.filter { !$0.isEmpty }.joined(separator: "\n")
                    if !text.isEmpty {
                        cues.append(SubtitleCue(start: start, end: end, text: text))
                    }
                    continue
                }
            }
            index += 1
        }
        return cues.sorted { $0.start < $1.start }
    }

    private static func parseASS(_ lines: [String]) -> [SubtitleCue] {
        var cues: [SubtitleCue] = []
        for raw in lines where raw.contains("Dialogue:") {
            guard cues.count < 20_000 else { break }
            let line = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            guard let range = line.range(of: "Dialogue:") else { continue }
            let body = line[range.upperBound...].trimmingCharacters(in: .whitespaces)
            let parts = body.split(separator: ",", maxSplits: 9, omittingEmptySubsequences: false)
            guard parts.count >= 10,
                  let start = parseTime(String(parts[1])),
                  let end = parseTime(String(parts[2])),
                  end > start else { continue }
            var text = String(parts[9])
                .replacingOccurrences(of: "\\N", with: "\n")
                .replacingOccurrences(of: "\\n", with: "\n")
                .replacingOccurrences(of: "\\h", with: " ")
            text = text.replacingOccurrences(of: #"\{[^}]*\}"#, with: "", options: .regularExpression)
            let cleaned = text.components(separatedBy: "\n")
                .map { clean($0) }
                .filter { !$0.isEmpty }
                .joined(separator: "\n")
            guard !cleaned.isEmpty else { continue }
            cues.append(SubtitleCue(start: start, end: end, text: cleaned))
        }
        return cues.sorted { $0.start < $1.start }
    }

    private static func parseTime(_ raw: String) -> Double? {
        let first = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            .components(separatedBy: .whitespaces).first ?? ""
        let value = first.replacingOccurrences(of: ",", with: ".")
        let parts = value.split(separator: ":", omittingEmptySubsequences: false)
        guard parts.count >= 2 else { return nil }
        var seconds = 0.0
        for (offset, part) in parts.enumerated() {
            guard let number = Double(part) else { return nil }
            if offset == parts.count - 1 {
                seconds += number
            } else if offset == parts.count - 2 {
                seconds += number * 60
            } else if offset == parts.count - 3 {
                seconds += number * 3600
            } else {
                return nil
            }
        }
        return seconds >= 0 ? seconds : nil
    }

    private static func clean(_ raw: String) -> String {
        var value = raw.replacingOccurrences(of: #"<[^>]+>"#, with: "", options: .regularExpression)
        value = value.replacingOccurrences(of: "&nbsp;", with: " ")
        value = value.replacingOccurrences(of: "&amp;", with: "&")
        value = value.replacingOccurrences(of: "&lt;", with: "<")
        value = value.replacingOccurrences(of: "&gt;", with: ">")
        value = value.replacingOccurrences(of: "&quot;", with: "\"")
        value = value.replacingOccurrences(of: "&#39;", with: "'")
        return value.trimmingCharacters(in: .whitespacesAndNewlines)
    }
}


/// Source-declared intro/recap/outro ranges (`skips`/`skip_segments`) or the
/// simpler `intro`/`outro` objects, with global fallback seconds from settings.
struct SkipSegment: Hashable {
    var type: String
    var startMs: Int64
    var endMs: Int64

    var isOpening: Bool { type == "opening" }
    var isEnding: Bool { type == "ending" }
    var isToEnd: Bool { endMs < 0 }
    var isValid: Bool {
        guard startMs >= 0 else { return false }
        if type != "opening" && type != "middle" && type != "ending" { return false }
        return isToEnd ? (isEnding && startMs > 0) : endMs > startMs
    }
    func contains(_ positionMs: Int64) -> Bool {
        isValid && positionMs >= startMs && (isToEnd || positionMs < endMs)
    }

    private static func normalizedType(_ raw: String) -> String {
        switch raw.lowercased() {
        case "intro", "opening", "head": return "opening"
        case "outro", "ending", "credits", "tail": return "ending"
        case "middle", "recap", "ad", "advert": return "middle"
        default: return raw.lowercased()
        }
    }

    static func from(_ json: JSONObject, fallbackType: String = "") -> SkipSegment? {
        let rawType = json.str("type").isEmpty ? fallbackType : json.str("type")
        let type = normalizedType(rawType)
        let start: Int64
        if json["start_ms"] != nil { start = json.long("start_ms") }
        else if json["start"] != nil { start = json.long("start") }
        else { start = -1 }
        let end: Int64
        if json["end_ms"] != nil { end = json.long("end_ms") }
        else if json["end"] != nil { end = json.long("end") }
        else { end = -1 }
        let segment = SkipSegment(type: type, startMs: start, endMs: end)
        return segment.isValid ? segment : nil
    }

    static func list(plan: MediaPlan?, stream: Stream?) -> [SkipSegment] {
        var out: [SkipSegment] = []
        var seen = Set<String>()
        func append(_ extra: JSONObject?) {
            guard let extra else { return }
            for key in ["skips", "skip_segments", "skipSegments"] {
                for row in extra.arr(key)?.compactMap({ $0 as? JSONObject }) ?? [] {
                    if let segment = from(row) {
                        let key = "\(segment.type):\(segment.startMs):\(segment.endMs)"
                        if seen.insert(key).inserted { out.append(segment) }
                    }
                }
            }
            for (key, type) in [("intro", "opening"), ("opening", "opening"),
                                ("outro", "ending"), ("ending", "ending")] {
                if let row = extra.obj(key), let segment = from(row, fallbackType: type) {
                    let key = "\(segment.type):\(segment.startMs):\(segment.endMs)"
                    if seen.insert(key).inserted { out.append(segment) }
                }
            }
        }
        append(stream?.extra)
        append(plan?.extra)
        return out
    }

    static func introEndMs(plan: MediaPlan?, stream: Stream?, settings: AppSettings) -> Int64 {
        introEndMs(plan: plan, stream: stream, enabled: settings.skipIntroOutro,
                   introSec: settings.skipIntroSec)
    }

    static func introEndMs(plan: MediaPlan?, stream: Stream?,
                           enabled: Bool, introSec: Int) -> Int64 {
        guard enabled else { return 0 }
        let segments = list(plan: plan, stream: stream)
        if let opening = segments.first(where: { $0.isOpening && $0.startMs <= 1500 && !$0.isToEnd }) {
            return max(0, opening.endMs)
        }
        return Int64(max(0, introSec)) * 1000
    }

    static func outroStartMs(plan: MediaPlan?, stream: Stream?, durationMs: Int64,
                             settings: AppSettings) -> Int64? {
        outroStartMs(plan: plan, stream: stream, durationMs: durationMs,
                     enabled: settings.skipIntroOutro, outroSec: settings.skipOutroSec)
    }

    static func outroStartMs(plan: MediaPlan?, stream: Stream?, durationMs: Int64,
                             enabled: Bool, outroSec: Int) -> Int64? {
        guard enabled, durationMs > 0 else { return nil }
        let segments = list(plan: plan, stream: stream)
        if let ending = segments.first(where: { $0.isEnding }) {
            return ending.startMs
        }
        let seconds = Int64(max(0, outroSec)) * 1000
        return seconds > 0 && durationMs > seconds ? durationMs - seconds : nil
    }
}


/// Per-series skip override saved from the player's skip sheet.
struct SeriesSkipOverride: Codable, Equatable {
    var enabled: Bool
    var introSec: Int
    var outroSec: Int
}

/// Per-series playback speed override. Missing entries fall back to the
/// global default setting, mirroring the Android SeriesSpeedStore.
enum SeriesSpeedStore {
    private static func key(_ sourceId: String, _ itemId: String) -> String {
        "series_speed_\(sourceId)_\(itemId)"
    }

    static func load(sourceId: String, itemId: String) -> Double? {
        guard !itemId.isEmpty else { return nil }
        let key = key(sourceId, itemId)
        guard UserDefaults.standard.object(forKey: key) != nil else { return nil }
        let value = UserDefaults.standard.double(forKey: key)
        return value.isFinite && value >= 0.25 && value <= 5.0 ? value : nil
    }

    static func save(_ speed: Double, sourceId: String, itemId: String) {
        guard !itemId.isEmpty, speed.isFinite else { return }
        UserDefaults.standard.set(min(5.0, max(0.25, speed)), forKey: key(sourceId, itemId))
    }

    static func clear(sourceId: String, itemId: String) {
        guard !itemId.isEmpty else { return }
        UserDefaults.standard.removeObject(forKey: key(sourceId, itemId))
    }
}

enum SeriesSkipStore {
    private static func key(_ sourceId: String, _ itemId: String) -> String {
        "series_skip_\(sourceId)_\(itemId)"
    }

    static func load(sourceId: String, itemId: String) -> SeriesSkipOverride? {
        guard let data = UserDefaults.standard.data(forKey: key(sourceId, itemId)),
              let value = try? JSONDecoder().decode(SeriesSkipOverride.self, from: data) else { return nil }
        return SeriesSkipOverride(enabled: value.enabled,
                                  introSec: min(1800, max(0, value.introSec)),
                                  outroSec: min(1800, max(0, value.outroSec)))
    }

    static func save(_ value: SeriesSkipOverride, sourceId: String, itemId: String) {
        let normalized = SeriesSkipOverride(enabled: value.enabled,
                                            introSec: min(1800, max(0, value.introSec)),
                                            outroSec: min(1800, max(0, value.outroSec)))
        guard let data = try? JSONEncoder().encode(normalized) else { return }
        UserDefaults.standard.set(data, forKey: key(sourceId, itemId))
    }

    static func clear(sourceId: String, itemId: String) {
        UserDefaults.standard.removeObject(forKey: key(sourceId, itemId))
    }
}

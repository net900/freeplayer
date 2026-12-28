// Offline macOS CLI checks for pure iOS parity helpers.
// Compiled by .github/workflows/ios.yml on the macOS runner.
import Foundation

@main
struct IosParityPureChecks {
    struct CheckError: Error { let message: String }

    static func check(_ condition: @autoclosure () -> Bool, _ name: String) throws {
        if !condition() { throw CheckError(message: name) }
    }

    static func main() throws {
        // Together relay crypto: deterministic topics, AES-GCM round trip and
        // cross-room rejection.
        let crypto = TogetherRelayCrypto.shared
        let code = "12345678"
        let other = "87654321"
        let payload = "{\"type\":\"state\",\"title\":\"一起看\",\"position\":1234}"
        guard let sealed = crypto.seal(code: code, plaintext: payload) else {
            throw CheckError(message: "together seal failed")
        }
        try check(sealed.hasPrefix("v2:"), "together envelope prefix")
        try check(crypto.open(code: code, envelope: sealed) == payload, "together open roundtrip")
        try check(crypto.open(code: other, envelope: sealed) == nil, "together wrong room rejected")
        var chars = Array(sealed)
        if chars.count > 4 {
            chars[3] = chars[3] == "A" ? "B" : "A"
        }
        let tampered = String(chars)
        try check(crypto.open(code: code, envelope: tampered) == nil, "together tampered rejected")
        try check(crypto.stateTopic(code) != nil && crypto.presenceTopic(code) != nil, "together topics")
        try check(crypto.stateTopic(code) != crypto.stateTopic(other), "together topic isolation")
        try check(crypto.topicFingerprint(for: code)?.count == 32, "together topic id")

        // Sidecar VTT/SRT parsing.
        let vtt = """
        WEBVTT

        00:00:01.000 --> 00:00:03.500
        Hello <b>world</b>

        00:04.000 --> 00:05.000 align:start
        第二句 &amp; 结束
        """
        let cues = SubtitleSupport.parse(vtt)
        try check(cues.count == 2, "vtt cue count")
        try check(abs(cues[0].start - 1) < 0.001 && abs(cues[0].end - 3.5) < 0.001, "vtt cue timing")
        try check(cues[0].text == "Hello world", "vtt tag cleanup")
        try check(cues[1].text == "第二句 & 结束", "vtt entity cleanup")

        let srt = """
        1
        00:00:02,250 --> 00:00:04,000
        Line one
        Line two
        """
        let srtCues = SubtitleSupport.parse(srt)
        try check(srtCues.count == 1, "srt cue count")
        try check(abs(srtCues[0].start - 2.25) < 0.001, "srt comma timing")
        try check(srtCues[0].text == "Line one\nLine two", "srt multiline")

        // ASS/SSA dialogue lines.
        let ass = "[Events]" + "\n" + "Dialogue: 0,0:00:01.00,0:00:03.50,Default,,0,0,0,,Hello {\\pos(1,2)}world\\Nline2"
        let assCues = SubtitleSupport.parse(ass)
        try check(assCues.count == 1, "ass cue count")
        try check(abs(assCues[0].start - 1) < 0.001 && abs(assCues[0].end - 3.5) < 0.001, "ass cue timing")
        try check(assCues[0].text == "Hello world\nline2", "ass override and newline cleanup")

        // Skip segments from source metadata plus global fallback seconds.
        let plan = MediaPlan(
            itemId: "item", episodeId: "ep", streams: [], decryption: .none,
            expiresAt: "", nextEpisodeId: "", downgraded: false, durationMs: 60_000,
            extra: [
                "skips": [
                    ["type": "opening", "start_ms": 0, "end_ms": 9_000],
                    ["type": "ending", "start_ms": 50_000, "end_ms": 60_000],
                ],
            ]
        )
        try check(SkipSegment.introEndMs(plan: plan, stream: nil, enabled: true, introSec: 0) == 9_000,
                  "source intro skip")
        try check(SkipSegment.outroStartMs(plan: plan, stream: nil, durationMs: 60_000,
                                           enabled: true, outroSec: 0) == 50_000,
                  "source outro skip")
        try check(SkipSegment.introEndMs(plan: nil, stream: nil, enabled: true, introSec: 15) == 15_000,
                  "global intro skip")
        try check(SkipSegment.outroStartMs(plan: nil, stream: nil, durationMs: 60_000,
                                           enabled: true, outroSec: 20) == 40_000,
                  "global outro skip")
        try check(SkipSegment.introEndMs(plan: plan, stream: nil, enabled: false, introSec: 15) == 0,
                  "disabled skip")

        // Capability alias matching shared by the V2 adapter and manifest UI.
        let caps: Set<String> = ["likes", "favorites", "ui", "subtitles", "reservations"]
        try check(SourceManifest.matches(capability: Cap.like, in: caps), "like alias")
        try check(SourceManifest.matches(capability: Cap.favorites, in: caps), "favorites alias")
        try check(SourceManifest.matches(capability: Cap.uiManifest, in: caps), "ui alias")
        try check(SourceManifest.matches(capability: Cap.subtitle, in: caps), "subtitle alias")
        try check(SourceManifest.matches(capability: Cap.reservation, in: caps), "reservation alias")

        // Danmaku / subtitle model parsing sanity.
        let line = DanmakuLine.from(["id": "1", "t": 12.5, "text": "hi", "color": "#FF6B6B", "mode": "top"])
        try check(line.time == 12.5 && line.color == "#FF6B6B" && line.mode == "top", "danmaku parse")
        let strip = ThumbStrip.from([
            "url": "https://c.example/0.jpg", "urls": ["https://c.example/0.jpg", "https://c.example/1.jpg"],
            "cols": 6, "rows": 6, "count": 5259, "tile_width": 300, "tile_height": 168, "interval_sec": 2.0,
        ])
        try check(strip?.sheetUrls.count == 2 && strip?.perSheet == 36, "thumb strip")
        try check(strip?.indexAt(targetMs: 20_000, durationMs: 120_000) == 10, "thumb index by interval")

        // Episode ordering and plan-provided next episode fallback.
        let eps = [
            Episode(id: "e3", index: 3, title: "", durationSec: 0, extra: nil),
            Episode(id: "e1", index: 1, title: "", durationSec: 0, extra: nil),
            Episode(id: "e2", index: 2, title: "", durationSec: 0, extra: nil),
        ]
        try check(Episode.next(in: eps, currentId: "e1", currentIndex: 1, planNextId: "")?.id == "e2",
                  "next episode by number")
        try check(Episode.next(in: eps, currentId: "e3", currentIndex: 3, planNextId: "e4")?.id == "e4",
                  "plan next episode fallback")
        try check(Episode.next(in: eps, currentId: "e2", currentIndex: 2, planNextId: "e1")?.id == "e3",
                  "stale plan next ignored")
        try check(Episode.previous(in: eps, currentId: "e3", currentIndex: 3)?.id == "e2",
                  "previous episode by number")

        // Per-series speed override round trip.
        SeriesSpeedStore.save(1.75, sourceId: "pure", itemId: "series")
        try check(SeriesSpeedStore.load(sourceId: "pure", itemId: "series") == 1.75, "series speed load")
        SeriesSpeedStore.clear(sourceId: "pure", itemId: "series")
        try check(SeriesSpeedStore.load(sourceId: "pure", itemId: "series") == nil, "series speed clear")

        // Playback diagnostics snapshot round trip.
        let snapshot = PlaybackDiagnosticSnapshot(
            sourceId: "s", sourceName: "Source", itemId: "i", title: "Title",
            episode: "第 1 集", quality: "1280 × 720", rate: 1.25, state: "playing",
            buffered: 0.5, nextEpisodeId: "e2", error: "", updatedAt: 123
        )
        PlaybackDiagnosticsStore.save(snapshot)
        try check(PlaybackDiagnosticsStore.load() == snapshot, "playback diagnostics roundtrip")
        PlaybackDiagnosticsStore.clear()
        try check(PlaybackDiagnosticsStore.load() == nil, "playback diagnostics clear")

        print("iOS pure parity checks passed")
    }
}

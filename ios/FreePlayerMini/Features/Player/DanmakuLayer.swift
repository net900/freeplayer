import SwiftUI
import UIKit
import CoreText

/// One transparent drawing surface. Filter, shape and measure once per episode or
/// typography change, never in the playback clock's drawing loop.
struct DanmakuLayer: View {
    let lines: [DanmakuLine]
    let timeProvider: () -> Double
    let settings: AppSettings
    let playing: Bool
    let rate: Double
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var prepared: [DanmakuRun] = []

    var body: some View {
        let input = DanmakuInput(lines: lines, size: min(28, max(12, settings.danmakuFontSp)),
                                 blocked: settings.danmakuBlockWords,
                                 showUser: settings.danmakuShowUser,
                                 defaultColor: settings.danmakuColor)
        let interval = reduceMotion ? 0.25 : 1.0 / 60.0
        TimelineView(.animation(minimumInterval: interval, paused: !playing)) { _ in
            Canvas { context, size in
                let now = timeProvider()
                guard now.isFinite, now > 0, !prepared.isEmpty else { return }
                context.opacity = Double(settings.danmakuOpacity) / 100
                context.withCGContext { cg in
                    draw(cg, size: size, now: now, laneHeight: CGFloat(input.size + 8))
                }
            }
        }
        .task(id: input) {
            prepared = []
            let runs = await input.prepare()
            if !Task.isCancelled { prepared = runs }
        }
        .allowsHitTesting(false).accessibilityHidden(true)
    }

    private func draw(_ cg: CGContext, size: CGSize, now: Double, laneHeight: CGFloat) {
        // `now` is media time. Keep the wall-clock flight time constant when the
        // player runs at a non-1× rate (including the temporary 2× hold boost).
        let speed = min(2.5, max(0.5, Double(settings.danmakuSpeed) / 100))
        let playbackRate = min(3.0, max(0.5, rate))
        let travel = 8 / speed * playbackRate
        let start = now - travel
        let top: CGFloat = settings.danmakuAvoidOverlay ? 70 : 8
        let bottom: CGFloat = settings.danmakuAvoidOverlay ? 182 : 24
        let areaFactor = CGFloat(min(100, max(25, settings.danmakuArea))) / 100
        let lanes = min(settings.danmakuLines,
                        Int(((size.height - top - bottom) * areaFactor) / laneHeight))
        guard lanes > 0 else { return }
        let limit = reduceMotion ? lanes : max(20, settings.danmakuDensity * 2)
        var low = 0, high = prepared.count
        while low < high {
            let mid = low + (high - low) / 2
            if prepared[mid].time < start { low = mid + 1 } else { high = mid }
        }
        cg.textMatrix = CGAffineTransform(scaleX: 1, y: -1)
        var drawn = 0
        var scanned = 0
        // Deduplicated rows do not count toward `drawn`; bound total work per
        // frame so a dense burst cannot turn into a long scan at 60 fps.
        let maxScan = max(limit * 4, limit)
        for index in low..<prepared.count {
            let run = prepared[index]
            if run.time > now || drawn >= limit || scanned >= maxScan { break }
            scanned += 1
            if settings.danmakuDedupe && run.previous >= now - 20 { continue }
            let lane = CGFloat(reduceMotion ? drawn : index % lanes) * laneHeight
            let y = run.bottom ? size.height - bottom - laneHeight - lane : top + lane
            let x = run.fixed || reduceMotion
                ? (size.width - run.width) / 2
                : size.width - CGFloat((now - run.time) / travel) * (size.width + run.width)
            cg.textPosition = CGPoint(x: x, y: y + laneHeight - 6)
            CTLineDraw(run.glyphs, cg)
            drawn += 1
        }
    }
}

private struct DanmakuRun {
    let time: Double
    let previous: Double
    let fixed: Bool
    let bottom: Bool
    let glyphs: CTLine
    let width: CGFloat
}

private struct DanmakuInput: Equatable {
    let lines: [DanmakuLine]
    let size: Int
    let blocked: String
    let showUser: Bool
    let defaultColor: String

    func prepare() async -> [DanmakuRun] {
        let words = blocked.split(whereSeparator: { $0 == "," || $0 == " " || $0 == "，" })
            .map { $0.lowercased() }
        let font = UIFont.systemFont(ofSize: CGFloat(size), weight: .semibold)
        var last: [String: Double] = [:]
        var result: [DanmakuRun] = []
        for line in lines.sorted(by: { $0.time < $1.time }) {
            if Task.isCancelled { return [] }
            let rawText = line.text.trimmingCharacters(in: .whitespacesAndNewlines)
            let text = showUser && !line.userName.isEmpty ? "\(line.userName): \(rawText)" : rawText
            guard !text.isEmpty, line.time.isFinite else { continue }
            if !words.isEmpty {
                let folded = text.lowercased()
                if words.contains(where: { folded.contains($0) }) { continue }
            }
            let rawColor = line.color.trimmingCharacters(in: .whitespacesAndNewlines)
            let color = Self.color(rawColor.isEmpty || rawColor.uppercased() == "#FFFFFF" ? defaultColor : rawColor)
                ?? Self.color(defaultColor) ?? .white
            let string = NSAttributedString(string: text, attributes: [
                .font: font, .foregroundColor: color
            ])
            let glyphs = CTLineCreateWithAttributedString(string as CFAttributedString)
            let mode = line.mode.lowercased()
            result.append(DanmakuRun(time: line.time, previous: last[text] ?? -.infinity,
                                     fixed: mode == "top" || mode == "bottom", bottom: mode == "bottom",
                                     glyphs: glyphs, width: CGFloat(CTLineGetTypographicBounds(glyphs, nil, nil, nil))))
            last[text] = line.time
        }
        return result
    }

    private static func color(_ raw: String) -> UIColor? {
        var value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if value.hasPrefix("#") { value.removeFirst() }
        guard value.count == 6, let number = UInt32(value, radix: 16) else { return nil }
        return UIColor(red: CGFloat((number >> 16) & 0xFF) / 255,
                       green: CGFloat((number >> 8) & 0xFF) / 255,
                       blue: CGFloat(number & 0xFF) / 255, alpha: 1)
    }
}

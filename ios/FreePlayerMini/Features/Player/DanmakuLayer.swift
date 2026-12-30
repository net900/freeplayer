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
    var emojiMap: [String: String] = [:]
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var prepared: [DanmakuRun] = []

    var body: some View {
        let input = DanmakuInput(lines: lines, size: min(28, max(12, settings.danmakuFontSp)),
                                 blocked: settings.danmakuBlockWords,
                                 showUser: settings.danmakuShowUser,
                                 defaultColor: settings.danmakuColor,
                                 emojiMap: emojiMap)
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
        // `now` is media time. Keep each bullet's on-screen flight time in
        // wall-clock seconds instead of scaling it with playback speed, so 2×
        // fast-forward does not blur the danmaku and rate changes do not jitter.
        let speed = min(2.5, max(0.5, Double(settings.danmakuSpeed) / 100))
        let motionRate = min(5.0, max(0.25, rate))
        let travel = 8 / speed
        let fixedLifetime = 4.0
        let start = now - max(travel, fixedLifetime) * motionRate
        let top: CGFloat = 4
        let areaFactor = CGFloat(min(100, max(25, settings.danmakuArea))) / 100
        let lanes = min(settings.danmakuLines,
                        Int((size.height - top) * areaFactor / laneHeight))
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
            let wallAge = max(0, (now - run.time) / motionRate)
            if run.fixed {
                if wallAge > fixedLifetime { continue }
            } else if wallAge > travel {
                continue
            }
            if settings.danmakuDedupe && run.previous >= run.time - 20 { continue }
            let lane = CGFloat(reduceMotion ? drawn : index % lanes) * laneHeight
            let y = run.bottom ? size.height - laneHeight - lane : top + lane
            let x = run.fixed || reduceMotion
                ? (size.width - run.width) / 2
                : size.width - CGFloat(wallAge / travel) * (size.width + run.width)
            var cursorX = x
            for piece in run.pieces {
                if let line = piece.text {
                    cg.textPosition = CGPoint(x: cursorX, y: y + laneHeight - 6)
                    CTLineDraw(line, cg)
                } else if let image = piece.image {
                    let topY = y + (laneHeight - piece.height) / 2
                    cg.saveGState()
                    cg.translateBy(x: cursorX, y: topY + piece.height)
                    cg.scaleBy(x: 1, y: -1)
                    cg.draw(image, in: CGRect(x: 0, y: 0, width: piece.width, height: piece.height))
                    cg.restoreGState()
                }
                cursorX += piece.width
            }
            drawn += 1
        }
    }
}

private struct DanmakuRun {
    let time: Double
    let previous: Double
    let fixed: Bool
    let bottom: Bool
    let pieces: [DanmakuPiece]
    let width: CGFloat
}

private struct DanmakuPiece {
    let text: CTLine?
    let image: CGImage?
    let width: CGFloat
    let height: CGFloat
}

private struct DanmakuInput: Equatable {
    let lines: [DanmakuLine]
    let size: Int
    let blocked: String
    let showUser: Bool
    let defaultColor: String
    let emojiMap: [String: String]

    nonisolated
    func prepare() async -> [DanmakuRun] {
        let words = blocked.split(whereSeparator: { $0 == "," || $0 == " " || $0 == "，" })
            .map { $0.lowercased() }
        let fontSize = CGFloat(size)
        let emojiSize = (fontSize * 1.12).rounded()
        let font = UIFont.systemFont(ofSize: fontSize, weight: .semibold)
        var last: [String: Double] = [:]
        var seenRows = Set<String>()
        var result: [DanmakuRun] = []
        var imageCache: [String: CGImage] = [:]
        for line in lines.sorted(by: { $0.time < $1.time }) {
            if Task.isCancelled { return [] }
            let rawText = line.text.trimmingCharacters(in: .whitespacesAndNewlines)
            let text = showUser && !line.userName.isEmpty ? "\(line.userName): \(rawText)" : rawText
            guard !text.isEmpty, line.time.isFinite else { continue }
            if !line.id.hasPrefix("local-"),
               !seenRows.insert("\(Int((line.time * 1000).rounded()))|\(text)").inserted { continue }
            if !words.isEmpty {
                let folded = text.lowercased()
                if words.contains(where: { folded.contains($0) }) { continue }
            }
            let rawColor = line.color.trimmingCharacters(in: .whitespacesAndNewlines)
            let color = Self.color(rawColor.isEmpty || rawColor.uppercased() == "#FFFFFF" ? defaultColor : rawColor)
                ?? Self.color(defaultColor) ?? .white
            let attributes: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: color]
            func textPiece(_ value: String) -> DanmakuPiece? {
                guard !value.isEmpty else { return nil }
                let string = NSAttributedString(string: value, attributes: attributes)
                let glyphs = CTLineCreateWithAttributedString(string as CFAttributedString)
                let width = CGFloat(CTLineGetTypographicBounds(glyphs, nil, nil, nil))
                return DanmakuPiece(text: glyphs, image: nil, width: width, height: fontSize)
            }
            var pieces: [DanmakuPiece] = []
            if emojiMap.isEmpty {
                if let piece = textPiece(text) { pieces.append(piece) }
            } else {
                let segments = EmojiStore.segments(text, map: emojiMap)
                for segment in segments {
                    if Task.isCancelled { return [] }
                    if let url = segment.url, !url.isEmpty {
                        let image: CGImage?
                        if let cached = imageCache[url] {
                            image = cached
                        } else {
                            let loaded = await EmojiStore.shared.image(for: url)?.cgImage
                            if let loaded { imageCache[url] = loaded }
                            image = loaded
                        }
                        if let image {
                            pieces.append(DanmakuPiece(text: nil, image: image,
                                                       width: emojiSize, height: emojiSize))
                        } else if let piece = textPiece(segment.text) {
                            pieces.append(piece)
                        }
                    } else if let piece = textPiece(segment.text) {
                        pieces.append(piece)
                    }
                }
            }
            guard !pieces.isEmpty else { continue }
            let width = pieces.reduce(CGFloat(0)) { $0 + $1.width }
            let mode = line.mode.lowercased()
            let isLocal = line.id.hasPrefix("local-")
            result.append(DanmakuRun(time: line.time,
                                     previous: isLocal ? -.infinity : (last[text] ?? -.infinity),
                                     fixed: mode == "top" || mode == "bottom", bottom: mode == "bottom",
                                     pieces: pieces, width: width))
            if !isLocal { last[text] = line.time }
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

import SwiftUI
import UIKit

struct EmojiSegment {
    var text: String
    var url: String?
}

@MainActor
final class EmojiStore: ObservableObject {
    static let shared = EmojiStore()

    @Published private var maps: [String: [String: String]] = [:]
    private var loadedSources = Set<String>()
    private var loadingSources = Set<String>()
    private var images: [String: UIImage] = [:]
    private var tokenPattern: NSRegularExpression? = try? NSRegularExpression(pattern: "\\[[^\\[\\]]{1,12}\\]")

    private init() {}

    func map(for sourceId: String) -> [String: String] {
        maps[sourceId] ?? [:]
    }

    func ensure(source: any SourceAdapter) async {
        let id = source.record.id
        guard source.supports(Cap.emojis), !loadedSources.contains(id), !loadingSources.contains(id) else { return }
        loadingSources.insert(id)
        defer { loadingSources.remove(id) }
        guard let value = try? await source.emojis(), !value.isEmpty else { return }
        maps[id] = value
        loadedSources.insert(id)
    }

    func image(for url: String) async -> UIImage? {
        if let cached = images[url] { return cached }
        guard let image = await FpArtwork.load(url, pixels: 64) else { return nil }
        images[url] = image
        return image
    }

    func segments(_ text: String, sourceId: String) -> [EmojiSegment] {
        Self.segments(text, map: map(for: sourceId))
    }

    nonisolated static func segments(_ text: String, map: [String: String]) -> [EmojiSegment] {
        guard !text.isEmpty, !map.isEmpty, text.contains("["),
              let pattern = try? NSRegularExpression(pattern: "\\[[^\\[\\]]{1,12}\\]") else {
            return [EmojiSegment(text: text, url: nil)]
        }
        let fullRange = NSRange(text.startIndex..<text.endIndex, in: text)
        let matches = pattern.matches(in: text, range: fullRange)
        guard !matches.isEmpty else { return [EmojiSegment(text: text, url: nil)] }
        var out: [EmojiSegment] = []
        var cursor = text.startIndex
        var hasImage = false
        for match in matches {
            guard let range = Range(match.range, in: text) else { continue }
            let token = String(text[range])
            guard let url = map[token] else { continue }
            if cursor < range.lowerBound {
                out.append(EmojiSegment(text: String(text[cursor..<range.lowerBound]), url: nil))
            }
            out.append(EmojiSegment(text: token, url: url))
            hasImage = true
            cursor = range.upperBound
        }
        guard hasImage else { return [EmojiSegment(text: text, url: nil)] }
        if cursor < text.endIndex {
            out.append(EmojiSegment(text: String(text[cursor...]), url: nil))
        }
        return out
    }
}

struct EmojiText: View {
    let text: String
    let sourceId: String
    var style: FpTextStyle = .body
    var color: Color = FpColor.text
    @ObservedObject private var store = EmojiStore.shared
    @State private var images: [String: UIImage] = [:]

    var body: some View {
        let mapCount = store.map(for: sourceId).count
        let segments = EmojiStore.segments(text, map: store.map(for: sourceId))
        rendered(segments)
            .fpFont(style)
            .foregroundStyle(color)
            .fixedSize(horizontal: false, vertical: true)
            .task(id: "\(text)|\(sourceId)|\(mapCount)") {
                var next = images
                for segment in segments {
                    guard let url = segment.url, next[url] == nil else { continue }
                    if let image = await store.image(for: url) { next[url] = image }
                }
                if next.count != images.count {
                    images = next
                }
            }
    }

    private func rendered(_ segments: [EmojiSegment]) -> Text {
        var output = Text("")
        for segment in segments {
            if let url = segment.url, let image = images[url] {
                output = output + Text(Image(uiImage: image))
            } else {
                output = output + Text(segment.text)
            }
        }
        return output
    }
}

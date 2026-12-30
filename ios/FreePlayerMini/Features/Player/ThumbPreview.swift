import Foundation
import UIKit

/// Loads and crops sprite-sheet seek previews supplied by a V2 stream plan.
/// Sheets are fetched through the active source's media headers, bounded in
/// memory and shared between playback sessions.
@MainActor
final class ThumbPreviewStore: ObservableObject {
    static let shared = ThumbPreviewStore()

    struct Preview {
        let image: UIImage
        let index: Int
    }

    /// Bumped when a sheet finishes loading so the scrub overlay can redraw.
    @Published private(set) var revision = 0

    private var sheets: [String: UIImage] = [:]
    private var order: [String] = []
    private var inflight = Set<String>()
    private var failed = Set<String>()
    private let maxSheets = 8

    func reset() {
        sheets.removeAll()
        order.removeAll()
        inflight.removeAll()
        failed.removeAll()
        revision &+= 1
    }

    func preview(for strip: ThumbStrip, targetMs: Int64, durationMs: Int64) -> Preview? {
        let urls = strip.sheetUrls
        guard !urls.isEmpty else { return nil }
        let index = strip.indexAt(targetMs: targetMs, durationMs: max(1, durationMs))
        let sheetIndex = min(index / strip.perSheet, urls.count - 1)
        let url = urls[sheetIndex]
        if let image = sheets[url], let cg = image.cgImage {
            let cols = max(1, strip.cols)
            let rows = max(1, strip.rows)
            let tileW = max(1, cg.width / cols)
            let tileH = max(1, cg.height / rows)
            let offset = index % strip.perSheet
            let col = offset % cols
            let row = (offset / cols) % rows
            let rect = CGRect(x: col * tileW, y: row * tileH, width: tileW, height: tileH)
            if let cropped = cg.cropping(to: rect) {
                return Preview(image: UIImage(cgImage: cropped), index: index)
            }
        } else {
            prefetch(url)
        }
        return nil
    }

    private func prefetch(_ url: String) {
        guard sheets[url] == nil, !inflight.contains(url), !failed.contains(url) else { return }
        guard let resolved = FpArtwork.validURL(url) else {
            failed.insert(url)
            return
        }
        inflight.insert(url)
        Task { [weak self] in
            let image = await Self.fetchSheet(resolved)
            guard let self else { return }
            self.inflight.remove(url)
            guard let image else {
                self.failed.insert(url)
                return
            }
            self.sheets[url] = image
            self.order.append(url)
            while self.order.count > self.maxSheets {
                let oldest = self.order.removeFirst()
                self.sheets.removeValue(forKey: oldest)
            }
            self.revision &+= 1
        }
    }

    private nonisolated static func fetchSheet(_ url: URL) async -> UIImage? {
        let headers = MediaRequestPolicy.shared.headers(for: url)
        guard let result = try? await BoundedHTTPFetcher.shared.fetch(
            url, limit: 30 * 1024 * 1024, timeout: 20, headers: headers
        ) else { return nil }
        let (raw, response) = result
        guard (200...299).contains(response.statusCode), !raw.isEmpty else { return nil }
        let data = SourceImageDecryptPolicy.shared.decryptIfNeeded(raw, host: url.host ?? "")
        return UIImage(data: data)
    }
}

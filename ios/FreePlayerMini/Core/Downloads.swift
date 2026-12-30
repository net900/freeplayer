import Foundation
import AVFoundation
import CommonCrypto

/// One offline episode stored under Application Support/downloads.
struct DownloadItem: Codable, Identifiable, Hashable {
    var id: String
    var sourceId: String
    var itemId: String
    var title: String
    var cover: String
    var episodeId: String
    var episodeIndex: Int
    var episodeTitle: String
    var contentType: String
    var qualityLabel: String
    var container: String
    var relativePath: String
    var status: String
    var progress: Double
    var bytes: Int64
    var totalBytes: Int64
    var error: String?
    var durationMs: Int64
    var createdAt: Int64
    var updatedAt: Int64
    var preferredMaxHeight: Int?
    var partialFile: String?

    var isCompleted: Bool { status == "completed" }
    var isDownloading: Bool { status == "queued" || status == "downloading" }
    var isPaused: Bool { status == "paused" }
    var fileURL: URL { AppPaths.downloadsDirectory.appendingPathComponent(relativePath) }

    func playbackRequest(startPositionMs: Int64 = 0) -> PlaybackRequest {
        PlaybackRequest(
            sourceId: sourceId, itemId: itemId, title: title, cover: cover,
            episodeId: episodeId, startPositionMs: startPositionMs,
            knownEpisodes: [Episode(id: episodeId, index: episodeIndex, title: episodeTitle,
                                    durationSec: Int(durationMs / 1000), extra: nil)],
            episodeCount: 1, contentType: contentType, offlineItem: self
        )
    }

    var offlineStream: Stream {
        let path = fileURL.path
        var extra: JSONObject = [
            "offline": "1", "offline_path": path, "offline_container": container,
        ]
        extra["vid"] = episodeId
        return Stream(
            id: "offline", quality: "离线", height: 0, width: 0, bandwidth: 0,
            codec: "", container: container, url: fileURL.absoluteString,
            mimeType: container == "hls" ? "application/vnd.apple.mpegurl" : "video/mp4",
            extra: extra, decryption: .none
        )
    }
}

/// Offline media manager. Records are persisted as JSON and media lives in
/// `AppPaths.downloadsDirectory`. Playback of an offline entry never touches
/// the network or the source plan cache.
enum DownloadFileOps {
    static func prepareDirectory(_ url: URL) throws {
        let fm = FileManager.default
        var isDirectory: ObjCBool = false
        if fm.fileExists(atPath: url.path, isDirectory: &isDirectory) {
            if isDirectory.boolValue { return }
            try? fm.removeItem(at: url)
            if fm.fileExists(atPath: url.path) {
                throw SourceError("下载目录路径被同名文件占用：\(url.lastPathComponent)", kind: .business)
            }
        }
        do {
            try fm.createDirectory(at: url, withIntermediateDirectories: true)
        } catch {
            throw SourceError("无法创建下载目录：\(error.localizedDescription)", kind: .business)
        }
    }

    static func move(_ source: URL, to destination: URL) throws {
        let fm = FileManager.default
        try prepareDirectory(destination.deletingLastPathComponent())
        if fm.fileExists(atPath: destination.path) {
            var isDirectory: ObjCBool = false
            fm.fileExists(atPath: destination.path, isDirectory: &isDirectory)
            if isDirectory.boolValue { try? fm.removeItem(at: destination) }
            else { try fm.removeItem(at: destination) }
        }
        do {
            try fm.moveItem(at: source, to: destination)
        } catch {
            do {
                try fm.copyItem(at: source, to: destination)
                try? fm.removeItem(at: source)
            } catch {
                throw SourceError("无法写入下载文件：\(error.localizedDescription)", kind: .business)
            }
        }
    }

    static func write(_ data: Data, to target: URL) throws {
        try prepareDirectory(target.deletingLastPathComponent())
        do {
            try data.write(to: target, options: .atomic)
        } catch {
            if FileManager.default.fileExists(atPath: target.path) {
                try? FileManager.default.removeItem(at: target)
            }
            do { try data.write(to: target, options: []) }
            catch { throw SourceError("无法写入下载文件：\(error.localizedDescription)", kind: .business) }
        }
    }
}

/// HLS variant row parsed from a master playlist (kept outside the
/// @MainActor store so the nonisolated download chain can build it).
private struct HLSVariant {
    let url: URL
    let bandwidth: Int
    let width: Int
    let height: Int
    var effectiveHeight: Int { width > 0 && height > 0 ? min(width, height) : max(0, height) }
}

@MainActor
final class DownloadStore: ObservableObject {
    static let shared = DownloadStore()

    @Published private(set) var items: [DownloadItem] = []
    private var tasks: [String: Task<Void, Never>] = [:]
    private var taskTokens: [String: UUID] = [:]
    private var pending: [String] = []
    private var pendingInputs: [String: (source: any SourceAdapter, item: Item)] = [:]
    private let maxConcurrent = 2
    private var backgroundTask: BackgroundTaskToken?
    private var loadTask: Task<Void, Never>?
    private var didStartLoad = false

    private var indexURL: URL { AppPaths.downloadsDirectory.appendingPathComponent("downloads.json") }

    init() {
        startLoadingFromDisk()
    }

    private func startLoadingFromDisk() {
        guard !didStartLoad else { return }
        didStartLoad = true
        let url = indexURL
        loadTask = Task { [weak self] in
            let records = await Task.detached(priority: .utility) {
                DownloadStore.scanDownloadsIndex(url: url)
            }.value
            guard let self, !Task.isCancelled else { return }
            self.mergeLoadedItems(records)
        }
    }

    /// Waits for the asynchronous startup index scan (used by background
    /// recovery and lifecycle self-tests that need the persisted records).
    func waitUntilLoaded() async {
        if let loadTask { await loadTask.value }
    }

    private func mergeLoadedItems(_ records: [DownloadItem]) {
        if items.isEmpty {
            items = records
        } else {
            // Rows created while the index scan was in flight (for example a
            // self-test seed or a resume) win over the on-disk snapshot.
            let existing = Set(items.map(\.id))
            let missing = records.filter { !existing.contains($0.id) }
            if !missing.isEmpty { items.append(contentsOf: missing) }
        }
        persist()
    }

    private nonisolated static func scanDownloadsIndex(url: URL) -> [DownloadItem] {
        guard let data = try? Data(contentsOf: url),
              let decoded = try? JSONDecoder().decode([DownloadItem].self, from: data) else { return [] }
        let fm = FileManager.default
        return decoded.compactMap { record in
            var value = record
            // The playable file is written only after the transfer finishes.
            // A late progress write can leave a finished item marked downloading;
            // restore it instead of treating the saved file as an interrupted job.
            if value.status != "completed", !value.relativePath.isEmpty,
               fm.fileExists(atPath: value.fileURL.path) {
                let size = (try? fm.attributesOfItem(atPath: value.fileURL.path)[.size] as? NSNumber)?.int64Value ?? 0
                if size > 0 {
                    value.status = "completed"
                    value.progress = 1
                    value.error = nil
                    value.partialFile = nil
                    if value.bytes <= 0 { value.bytes = size }
                    value.totalBytes = max(value.totalBytes, value.bytes)
                }
            }
            if value.isDownloading {
                value.status = "paused"
                value.error = "下载已中断，可继续"
                if value.container == "hls" {
                    let base = value.partialFile ?? ""
                    var isDirectory: ObjCBool = false
                    let exists = !base.isEmpty && fm.fileExists(
                        atPath: AppPaths.downloadsDirectory.appendingPathComponent(base).path,
                        isDirectory: &isDirectory
                    ) && isDirectory.boolValue
                    value.relativePath = ""
                    if !exists {
                        value.partialFile = nil
                        value.progress = 0
                        value.bytes = 0
                        value.totalBytes = 0
                    }
                }
                if let part = value.partialFile {
                    let partURL = AppPaths.downloadsDirectory.appendingPathComponent(part)
                    if !fm.fileExists(atPath: partURL.path) {
                        value.partialFile = nil
                        value.progress = 0
                        value.bytes = 0
                        value.totalBytes = 0
                    }
                }
            }
            let path = value.isCompleted ? value.fileURL.path : nil
            if let path, !fm.fileExists(atPath: path) {
                value.status = "failed"
                value.error = "离线文件已丢失"
                value.progress = 0
                value.bytes = 0
                value.totalBytes = 0
            }
            return value
        }
    }

    private func persist() {
        guard let data = try? JSONEncoder().encode(items) else { return }
        try? data.write(to: indexURL, options: .atomic)
    }

    func item(id: String) -> DownloadItem? {
        items.first { $0.id == id }
    }

    /// Fixture hook for the simulator `-fp-selftest` background-recovery check.
    func seedDownloadForSelfTest(_ record: DownloadItem) {
        items.removeAll { $0.id == record.id }
        items.insert(record, at: 0)
        persist()
    }

    /// Test-only completion hook used by the real simulator lifecycle tests.
    func completeSelfTestDownload(id: String, finalFile: String, bytes: Int64) {
        update(id) { record in
            record.container = "mp4"
            record.relativePath = finalFile
            record.status = "completed"
            record.progress = 1
            record.bytes = bytes
            record.totalBytes = bytes
            record.error = nil
            record.partialFile = nil
        }
        persist()
        enforceQuota()
    }

    func item(sourceId: String, itemId: String, episodeId: String) -> DownloadItem? {
        let key = Self.key(sourceId: sourceId, itemId: itemId, episodeId: episodeId)
        return items.first { $0.id == key }
    }

    private static func key(sourceId: String, itemId: String, episodeId: String) -> String {
        "\(sourceId)|\(itemId)|\(episodeId)"
    }

    @discardableResult
    func enqueue(source: any SourceAdapter, item: Item,
                 episodeId: String, episodeIndex: Int, episodeTitle: String = "",
                 maxHeight: Int = 0) -> String {
        let episode = episodeId.isEmpty ? (item.extraString("vid").isEmpty ? "default" : item.extraString("vid")) : episodeId
        let id = Self.key(sourceId: source.record.id, itemId: item.id, episodeId: episode)
        if let existing = items.first(where: { $0.id == id }) {
            if existing.status == "completed" || existing.isDownloading { return id }
            tasks[id]?.cancel()
            tasks[id] = nil
            taskTokens[id] = nil
            pending.removeAll { $0 == id }
            pendingInputs[id] = nil
            removeFiles(existing)
            removePartial(existing)
            items.removeAll { $0.id == id }
        }
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        let record = DownloadItem(
            id: id, sourceId: source.record.id, itemId: item.id, title: item.title,
            cover: item.cover, episodeId: episode, episodeIndex: episodeIndex,
            episodeTitle: episodeTitle, contentType: item.extraString("content_type"),
            qualityLabel: "", container: "mp4", relativePath: "",
            status: "queued", progress: 0, bytes: 0, totalBytes: 0, error: nil,
            durationMs: Int64(item.durationSec) * 1000, createdAt: now, updatedAt: now,
            preferredMaxHeight: maxHeight > 0 ? maxHeight : nil,
            partialFile: nil
        )
        items.insert(record, at: 0)
        persist()
        startTask(id: id, source: source, item: item)
        return id
    }

    func retry(id: String, source: any SourceAdapter) {
        guard let old = item(id: id) else { return }
        let item = Item.minimal(id: old.itemId, title: old.title, cover: old.cover)
        var copy = item
        copy.extra = ["content_type": old.contentType]
        enqueue(source: source, item: copy, episodeId: old.episodeId,
                episodeIndex: old.episodeIndex, episodeTitle: old.episodeTitle,
                maxHeight: old.preferredMaxHeight ?? 0)
    }

    func pause(id: String) {
        guard let existing = items.first(where: { $0.id == id }), existing.isDownloading else { return }
        tasks[id]?.cancel()
        tasks[id] = nil
        taskTokens[id] = nil
        pending.removeAll { $0 == id }
        pendingInputs[id] = nil
        drainQueue()
        finishBackgroundTaskIfIdle()
        let keepPartial: Bool = {
            guard let partial = existing.partialFile, !partial.isEmpty else { return false }
            let target = AppPaths.downloadsDirectory.appendingPathComponent(partial)
            var isDirectory: ObjCBool = false
            guard FileManager.default.fileExists(atPath: target.path, isDirectory: &isDirectory) else {
                return false
            }
            return existing.container == "hls" ? isDirectory.boolValue : !isDirectory.boolValue
        }()
        if !keepPartial {
            removeFiles(existing)
            removePartial(existing)
        } else if existing.container == "mp4" {
            removeFiles(existing)
        }
        update(id) { record in
            record.status = "paused"
            record.relativePath = ""
            record.error = "已暂停，可继续下载"
            if !keepPartial {
                record.partialFile = nil
                record.progress = 0
                record.bytes = 0
                record.totalBytes = 0
            }
        }
        persist()
    }

    func resume(id: String, source: any SourceAdapter) {
        guard let old = item(id: id), old.status == "paused" else { return }
        let item = Item.minimal(id: old.itemId, title: old.title, cover: old.cover)
        var copy = item
        copy.extra = ["content_type": old.contentType]
        update(id) { record in
            record.status = "queued"
            record.error = nil
        }
        persist()
        startTask(id: id, source: source, item: copy)
    }

    func pauseAll() {
        for record in items where record.isDownloading {
            pause(id: record.id)
        }
    }

    func cancel(id: String) {
        tasks[id]?.cancel()
        tasks[id] = nil
        taskTokens[id] = nil
        pending.removeAll { $0 == id }
        pendingInputs[id] = nil
        if let existing = items.first(where: { $0.id == id }) {
            removeFiles(existing)
            removePartial(existing)
        }
        items.removeAll { $0.id == id }
        persist()
        drainQueue()
        finishBackgroundTaskIfIdle()
    }

    func delete(id: String) {
        cancel(id: id)
    }

    private func startTask(id: String, source: any SourceAdapter, item: Item) {
        ensureBackgroundTask()
        pendingInputs[id] = (source, item)
        if !pending.contains(id) { pending.append(id) }
        drainQueue()
    }

    private func drainQueue() {
        while tasks.count < maxConcurrent, !pending.isEmpty {
            let id = pending.removeFirst()
            guard let input = pendingInputs.removeValue(forKey: id),
                  let record = item(id: id), record.isDownloading else { continue }
            let token = UUID()
            taskTokens[id] = token
            tasks[id] = Task { [weak self] in
                guard let self else { return }
                await self.run(id: id, source: input.source, item: input.item, token: token)
            }
        }
    }

    private func finishTask(id: String, token: UUID) {
        guard taskTokens[id] == token else { return }
        tasks[id] = nil
        taskTokens[id] = nil
        drainQueue()
        finishBackgroundTaskIfIdle()
    }

    private func ensureBackgroundTask() {
        guard backgroundTask == nil else { return }
        backgroundTask = BackgroundTaskToken(name: "offline-download")
    }

    var hasActiveDownloads: Bool {
        !tasks.isEmpty || !pending.isEmpty
    }

    private func finishBackgroundTaskIfIdle() {
        guard tasks.isEmpty, pending.isEmpty else { return }
        backgroundTask?.end()
        backgroundTask = nil
        BackgroundDownloadManager.shared.downloadsStateChanged()
    }

    private func update(_ id: String, _ mutate: (inout DownloadItem) -> Void) {
        guard let index = items.firstIndex(where: { $0.id == id }) else { return }
        mutate(&items[index])
        items[index].updatedAt = Int64(Date().timeIntervalSince1970 * 1000)
    }

    private func updateProgress(id: String, progress: Double, bytes: Int64?, total: Int64?) {
        update(id) { record in
            // Progress callbacks hop to the main actor and can arrive after the
            // download has already been marked completed, paused, or failed.
            guard record.isDownloading else { return }
            record.status = "downloading"
            record.progress = min(0.99, max(record.progress, progress))
            if let bytes { record.bytes = bytes }
            if let total, total > 0 { record.totalBytes = total }
        }
    }

    private func run(id: String, source: any SourceAdapter, item: Item, token: UUID) async {
        guard let initial = self.item(id: id), !Task.isCancelled, initial.isDownloading else {
            finishTask(id: id, token: token)
            return
        }
        let fileBase = UUID().uuidString
        var cancellationCleanup: [URL] = []
        do {
            try DownloadFileOps.prepareDirectory(AppPaths.downloadsDirectory)
            update(id) { record in
                record.status = "downloading"
                record.error = nil
                record.progress = 0.01
            }
            let request = PlayRequest(
                itemId: item.id, episodeId: initial.episodeId, quality: "auto",
                maxHeight: initial.preferredMaxHeight ?? 0, contentType: initial.contentType
            )
            let plan = try await source.play(request: request)
            guard let picked = Self.pickDownloadStream(plan: plan,
                                                       maxHeight: initial.preferredMaxHeight ?? 0) else {
                throw SourceError("当前内容没有可离线保存的线路", kind: .business)
            }
            guard let mediaURL = URL(string: picked.url) else {
                throw SourceError("下载地址无效", kind: .parse)
            }
            let container = Self.isHLS(stream: picked, url: mediaURL) ? "hls" : "mp4"
            var headers = MediaRequestPolicy.shared.headers(for: mediaURL)
            for (key, value) in plan.mediaHeaders { headers[key] = value }
            let fm = FileManager.default
            let previousPartial = initial.partialFile ?? ""
            var previousIsDirectory = false
            if !previousPartial.isEmpty {
                var isDir: ObjCBool = false
                if fm.fileExists(atPath: AppPaths.downloadsDirectory
                    .appendingPathComponent(previousPartial).path, isDirectory: &isDir) {
                    previousIsDirectory = isDir.boolValue
                }
            }
            var hlsBase = fileBase
            var directPartial = "\(fileBase).part"
            if container == "hls" {
                if !previousPartial.isEmpty, previousIsDirectory {
                    hlsBase = previousPartial
                } else if !previousPartial.isEmpty {
                    try? fm.removeItem(at: AppPaths.downloadsDirectory
                        .appendingPathComponent(previousPartial))
                }
            } else if !previousPartial.isEmpty, !previousIsDirectory {
                if fm.fileExists(atPath: AppPaths.downloadsDirectory
                    .appendingPathComponent(previousPartial).path) {
                    directPartial = previousPartial
                }
            } else if !previousPartial.isEmpty, previousIsDirectory {
                try? fm.removeItem(at: AppPaths.downloadsDirectory
                    .appendingPathComponent(previousPartial))
            }
            let plannedRelative = container == "hls" ? "\(hlsBase)/index.m3u8" : "\(fileBase).mp4"
            let partialRelative: String? = container == "mp4" ? directPartial : hlsBase
            let partialURL: URL? = partialRelative.map {
                AppPaths.downloadsDirectory.appendingPathComponent($0)
            }
            let resumeOffset: Int64 = {
                guard let partialURL,
                      let attrs = try? FileManager.default.attributesOfItem(atPath: partialURL.path),
                      let size = (attrs[.size] as? NSNumber)?.int64Value else { return 0 }
                return max(0, size)
            }()
            update(id) { record in
                record.container = container
                record.relativePath = plannedRelative
                record.partialFile = partialRelative
                record.qualityLabel = picked.label
            }
            persist()
            let decryption = picked.decryption ?? plan.decryption
            let needsCenc = decryption.required
                && decryption.location.lowercased() == "client"
                && decryption.algorithm.lowercased() == "cenc-aes-ctr"
            let finalURL: URL
            var bytes: Int64 = 0
            if container == "hls" {
                let directory = AppPaths.downloadsDirectory.appendingPathComponent(hlsBase, isDirectory: true)
                try DownloadFileOps.prepareDirectory(directory)
                bytes = try await Self.downloadHLS(
                    playlistURL: mediaURL, headers: headers, directory: directory,
                    maxHeight: initial.preferredMaxHeight ?? 0
                ) { [weak self] fraction, written, total in
                    Task { @MainActor [weak self] in
                        self?.updateProgress(id: id, progress: 0.02 + fraction * 0.96,
                                             bytes: written, total: total)
                    }
                }
                finalURL = directory.appendingPathComponent("index.m3u8")
                cancellationCleanup = [directory]
                try Task.checkCancellation()
            } else {
                guard let partialURL else {
                    throw SourceError("无法创建离线下载文件", kind: .business)
                }
                let directMetadata: JSONObject = [
                    "kind": "direct",
                    "downloadId": id,
                    "finalFile": "\(fileBase).mp4",
                    "partialFile": partialRelative ?? "",
                    "resumeOffset": resumeOffset,
                    "needsCenc": needsCenc,
                    "keyHex": needsCenc ? decryption.keyHex : "",
                    "qualityLabel": picked.label,
                ]
                let temp = try await DownloadTaskRunner.run(
                    url: mediaURL, headers: headers,
                    resumeFile: partialURL, resumeOffset: resumeOffset,
                    maxBytes: 4 * 1024 * 1024 * 1024,
                    metadata: directMetadata
                ) { [weak self] written, expected in
                    let fraction = expected > 0 ? Double(written) / Double(expected) : 0
                    Task { @MainActor [weak self] in
                        self?.updateProgress(
                            id: id, progress: 0.02 + fraction * (needsCenc ? 0.78 : 0.96),
                            bytes: written, total: expected > 0 ? expected : nil
                        )
                    }
                }
                let final = AppPaths.downloadsDirectory.appendingPathComponent("\(fileBase).mp4")
                cancellationCleanup = needsCenc ? [temp, final] : [temp]
                try Task.checkCancellation()
                if needsCenc {
                    updateProgress(id: id, progress: 0.82, bytes: nil, total: nil)
                    let keyHex = decryption.keyHex
                    try await Task.detached(priority: .utility) {
                        try DownloadFileOps.prepareDirectory(final.deletingLastPathComponent())
                        try DownloadMediaDecoder.decodeCenc(input: temp, output: final, keyHex: keyHex)
                        try? FileManager.default.removeItem(at: temp)
                    }.value
                } else {
                    try await Task.detached(priority: .utility) {
                        try DownloadFileOps.move(temp, to: final)
                    }.value
                }
                bytes = (try? FileManager.default.attributesOfItem(atPath: final.path)[.size] as? NSNumber)?.int64Value ?? 0
                finalURL = final
            }
            guard !Task.isCancelled else { throw CancellationError() }
            let relative = finalURL.path.replacingOccurrences(of: AppPaths.downloadsDirectory.path + "/", with: "")
            update(id) { record in
                record.container = container
                record.relativePath = relative
                record.qualityLabel = picked.label
                record.status = "completed"
                record.progress = 1
                record.bytes = bytes
                record.totalBytes = bytes
                record.error = nil
                record.partialFile = nil
            }
            finishTask(id: id, token: token)
            persist()
            enforceQuota()
        } catch {
            if error is CancellationError || Task.isCancelled {
                // cancel() may have already removed the record and its files;
                // remove any temp/final artifact created in the race window.
                if self.item(id: id) == nil {
                    for url in cancellationCleanup { try? FileManager.default.removeItem(at: url) }
                }
                finishTask(id: id, token: token)
                return
            }
            if let existing = self.item(id: id) {
                removeFiles(existing)
                removePartial(existing)
            }
            update(id) { record in
                record.status = "failed"
                record.relativePath = ""
                record.partialFile = nil
                record.progress = 0
                record.bytes = 0
                record.totalBytes = 0
                record.error = (error as? SourceError)?.message ?? error.localizedDescription
            }
            finishTask(id: id, token: token)
            persist()
        }
    }

    /// Called by BackgroundDownloadManager when a background URLSession task
    /// finishes after the app was terminated and relaunched by iOS.
    func handleBackgroundRecovery(metadata: JSONObject, stagedURL: URL,
                                  response: HTTPURLResponse) async {
        let fm = FileManager.default
        defer { try? fm.removeItem(at: stagedURL) }
        let id = metadata.str("downloadId").trimmingCharacters(in: .whitespacesAndNewlines)
        guard metadata.str("kind") == "direct", !id.isEmpty else { return }
        await waitUntilLoaded()
        guard let existing = item(id: id), !existing.isCompleted else { return }
        let partialRelative = metadata.str("partialFile")
        let finalRelative = metadata.str("finalFile")
        guard !partialRelative.isEmpty, !finalRelative.isEmpty else { return }
        let resumeFile = AppPaths.downloadsDirectory.appendingPathComponent(partialRelative)
        let finalURL = AppPaths.downloadsDirectory.appendingPathComponent(finalRelative)
        do {
            guard (200...299).contains(response.statusCode) || response.statusCode == 416 else {
                throw SourceError("下载请求失败 HTTP \(response.statusCode)", kind: .http)
            }
            let resumeOffset = metadata.long("resumeOffset")
            let needsCenc = metadata.bool("needsCenc")
            let keyHex = metadata.str("keyHex")
            let bytes = try await Task.detached(priority: .utility) {
                let fm = FileManager.default
                let temp = try DownloadTaskRunner.processDownloaded(
                    staged: stagedURL, response: response, resumeFile: resumeFile,
                    resumeOffset: resumeOffset, maxBytes: 4 * 1024 * 1024 * 1024
                )
                if needsCenc {
                    if fm.fileExists(atPath: finalURL.path) {
                        try fm.removeItem(at: finalURL)
                    }
                    try DownloadMediaDecoder.decodeCenc(input: temp, output: finalURL, keyHex: keyHex)
                    try? fm.removeItem(at: temp)
                } else {
                    try DownloadFileOps.move(temp, to: finalURL)
                }
                return (try? fm.attributesOfItem(atPath: finalURL.path)[.size] as? NSNumber)?.int64Value ?? 0
            }.value
            update(id) { record in
                record.container = "mp4"
                record.relativePath = finalRelative
                record.qualityLabel = metadata.str("qualityLabel")
                record.status = "completed"
                record.progress = 1
                record.bytes = bytes
                record.totalBytes = bytes
                record.error = nil
                record.partialFile = nil
            }
            persist()
            enforceQuota()
        } catch {
            if let current = item(id: id) {
                removeFiles(current)
                removePartial(current)
            }
            update(id) { record in
                record.status = "failed"
                record.relativePath = ""
                record.partialFile = nil
                record.progress = 0
                record.bytes = 0
                record.totalBytes = 0
                record.error = (error as? SourceError)?.message ?? error.localizedDescription
            }
            persist()
        }
    }

    func enforceQuota() {
        let gb = UserDefaults.standard.object(forKey: "download_quota_gb") as? Int ?? 20
        let limit = Int64(min(200, max(5, gb))) * 1024 * 1024 * 1024
        var completed = items.filter(\.isCompleted)
        var total = completed.reduce(Int64(0)) { $0 + max(0, $1.bytes) }
        guard total > limit else { return }
        completed.sort { $0.createdAt < $1.createdAt }
        for record in completed where total > limit {
            removeFiles(record)
            removePartial(record)
            items.removeAll { $0.id == record.id }
            total -= max(0, record.bytes)
        }
        persist()
    }

    private func removeFiles(_ record: DownloadItem) {
        guard !record.relativePath.isEmpty else { return }
        let target = record.fileURL
        let fm = FileManager.default
        if record.container == "hls" {
            try? fm.removeItem(at: target.deletingLastPathComponent())
        } else {
            try? fm.removeItem(at: target)
        }
    }

    private func removePartial(_ record: DownloadItem) {
        guard let partial = record.partialFile, !partial.isEmpty else { return }
        let path = AppPaths.downloadsDirectory.appendingPathComponent(partial)
        try? FileManager.default.removeItem(at: path)
    }

    private static func isHLS(stream: Stream, url: URL) -> Bool {
        let container = stream.container.lowercased()
        let mime = stream.mimeType.lowercased()
        return container == "hls" || mime.contains("mpegurl") || url.pathExtension.lowercased() == "m3u8"
    }

    private static func pickDownloadStream(plan: MediaPlan, maxHeight: Int = 0) -> Stream? {
        let candidates: [Stream] = plan.streams.compactMap { stream in
            let path = stream.url.trimmingCharacters(in: .whitespacesAndNewlines)
            let codec = stream.codec.lowercased().replacingOccurrences(of: ".", with: "")
            let rebuild = stream.extraString("rebuild").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            let isVVC = codec.contains("vvc") || codec.contains("h266")
                || codec.contains("vvi1") || codec.contains("vvc1") || codec.contains("bytevc2")
            guard path.utf8.count <= 4096,
                  !isVVC || rebuild == "h264",
                  let url = URL(string: path), let scheme = url.scheme?.lowercased(),
                  scheme == "http" || scheme == "https",
                  let host = url.host, !host.isEmpty, !HostPolicy.isPrivate(host),
                  url.user == nil, url.password == nil else { return nil }
            let isHLS = DownloadStore.isHLS(stream: stream, url: url)
            let decryption = stream.decryption ?? plan.decryption
            if decryption.required {
                let key = decryption.keyHex.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !isHLS,
                      decryption.location.lowercased() == "client",
                      decryption.algorithm.lowercased() == "cenc-aes-ctr",
                      key.range(of: #"\A[0-9a-fA-F]{32}\z"#, options: .regularExpression) != nil else {
                    return nil
                }
            }
            let container = stream.container.lowercased()
            let mime = stream.mimeType.lowercased()
            let playable = isHLS || container == "mp4" || mime.contains("mp4")
                || url.pathExtension.lowercased() == "mp4"
            return playable ? stream : nil
        }
        guard !candidates.isEmpty else { return nil }
        // No explicit budget means the user's default/highest preference:
        // do not silently cap downloads at 1080p.
        let capped = maxHeight > 0
            ? candidates.filter { $0.qualityHeight == 0 || $0.qualityHeight <= maxHeight }
            : candidates
        let pool = capped.isEmpty ? candidates : capped
        return pool.sorted { lhs, rhs in
            if lhs.qualityHeight != rhs.qualityHeight { return lhs.qualityHeight > rhs.qualityHeight }
            let lhls = DownloadStore.isHLS(stream: lhs, url: URL(string: lhs.url)!)
            let rhls = DownloadStore.isHLS(stream: rhs, url: URL(string: rhs.url)!)
            return !lhls && rhls
        }.first
    }

    // MARK: - HLS

    private nonisolated static func cachedFileSize(_ url: URL) -> Int64 {
        ((try? FileManager.default.attributesOfItem(atPath: url.path)[.size] as? NSNumber)?
            .int64Value) ?? 0
    }

    private nonisolated static func downloadHLS(playlistURL: URL, headers: [String: String],
                                    directory: URL, maxHeight: Int = 0,
                                    progress: @escaping (Double, Int64, Int64) -> Void) async throws -> Int64 {
        var text = try await fetchPlaylist(playlistURL, headers: headers)
        var baseURL = playlistURL
        var depth = 0
        while text.contains("#EXT-X-STREAM-INF"), depth < 2 {
            depth += 1
            let variants = parseVariants(text, base: baseURL)
            let within = maxHeight > 0
                ? variants.filter { $0.effectiveHeight <= 0 || $0.effectiveHeight <= maxHeight }
                : variants
            let pool = within.isEmpty ? variants : within
            guard let best = pool.max(by: { lhs, rhs in
                if lhs.effectiveHeight != rhs.effectiveHeight { return lhs.effectiveHeight < rhs.effectiveHeight }
                return lhs.bandwidth < rhs.bandwidth
            }) else {
                throw SourceError("多码率播放列表无法解析", kind: .parse)
            }
            baseURL = best.url
            text = try await fetchPlaylist(baseURL, headers: headers)
        }
        guard text.contains("#EXTM3U"), text.contains("#EXT-X-ENDLIST") else {
            throw SourceError("当前直播或未结束的 HLS 暂不支持离线保存", kind: .business)
        }
        let lines = text.components(separatedBy: CharacterSet.newlines).map { raw -> String in
            var value = raw
            if value.hasSuffix("\r") { value.removeLast() }
            return value
        }
        let segmentCount = lines.filter { line in
            let trimmed = line.trimmingCharacters(in: .whitespacesAndNewlines)
            return !trimmed.isEmpty && !trimmed.hasPrefix("#")
        }.count
        guard segmentCount > 0, segmentCount <= 8000 else {
            throw SourceError("播放列表分片数量无效", kind: .parse)
        }
        var sequence = 0
        for line in lines where line.hasPrefix("#EXT-X-MEDIA-SEQUENCE:") {
            sequence = Int(line.dropFirst("#EXT-X-MEDIA-SEQUENCE:".count).trimmingCharacters(in: .whitespaces)) ?? 0
        }
        var currentKey: DownloadHLSKey?
        var pendingByteRange: (length: Int, offset: Int?)?
        var lastRangeEnd: [String: Int] = [:]
        var output: [String] = []
        var ordinal = 0
        var totalBytes: Int64 = 0
        var mapCount = 0

        for rawLine in lines {
            let line = rawLine.trimmingCharacters(in: .whitespacesAndNewlines)
            if line.isEmpty { output.append(""); continue }
            if line.hasPrefix("#EXT-X-KEY:") {
                let attrs = parseAttributes(String(line.dropFirst("#EXT-X-KEY:".count)))
                let method = (attrs["METHOD"] ?? "NONE").uppercased()
                if method == "NONE" {
                    currentKey = nil
                } else if method == "AES-128" {
                    if let format = attrs["KEYFORMAT"], format.lowercased() != "identity" {
                        throw SourceError("HLS 密钥格式不受支持", kind: .business)
                    }
                    guard let uri = attrs["URI"], !uri.isEmpty,
                          let keyURL = URL(string: uri, relativeTo: baseURL)?.absoluteURL,
                          let safe = validMediaURL(keyURL) else {
                        throw SourceError("HLS 密钥地址无效", kind: .parse)
                    }
                    let key = try await fetchData(safe, headers: headers, maxBytes: 1024)
                    guard key.count == 16 else {
                        throw SourceError("HLS 密钥长度无效", kind: .parse)
                    }
                    var iv: Data?
                    if let rawIV = attrs["IV"], !rawIV.isEmpty {
                        iv = parseHexIV(rawIV)
                    }
                    currentKey = DownloadHLSKey(data: key, explicitIV: iv)
                } else {
                    throw SourceError("该 HLS 加密方式暂不支持离线保存", kind: .business)
                }
                continue
            }
            if line.hasPrefix("#EXT-X-BYTERANGE:") {
                let spec = String(line.dropFirst("#EXT-X-BYTERANGE:".count))
                    .trimmingCharacters(in: .whitespacesAndNewlines)
                let parts = spec.split(separator: "@", maxSplits: 1, omittingEmptySubsequences: false)
                guard let length = Int(parts.first ?? ""), length > 0 else {
                    throw SourceError("HLS 分片范围无效", kind: .parse)
                }
                var offset: Int?
                if parts.count > 1 {
                    guard let value = Int(parts[1]), value >= 0 else {
                        throw SourceError("HLS 分片范围无效", kind: .parse)
                    }
                    offset = value
                }
                pendingByteRange = (length, offset)
                continue
            }
            if line.hasPrefix("#EXT-X-MAP:") {
                let attrs = parseAttributes(String(line.dropFirst("#EXT-X-MAP:".count)))
                guard let uri = attrs["URI"], !uri.isEmpty,
                      let mapURL = URL(string: uri, relativeTo: baseURL)?.absoluteURL,
                      let safe = validMediaURL(mapURL) else {
                    throw SourceError("HLS 初始化分片地址无效", kind: .parse)
                }
                let ext = safe.pathExtension.isEmpty ? "mp4" : safe.pathExtension
                let name = String(format: "map-%05d.%@", mapCount, ext)
                mapCount += 1
                let target = directory.appendingPathComponent(name)
                let existingMapSize = cachedFileSize(target)
                if existingMapSize > 0 {
                    totalBytes += existingMapSize
                    output.append("#EXT-X-MAP:URI=\"\(name)\"")
                    continue
                }
                let data = try await fetchData(safe, headers: headers, maxBytes: 128 * 1024 * 1024)
                try DownloadFileOps.write(data, to: target)
                totalBytes += Int64(data.count)
                let rewritten = "#EXT-X-MAP:URI=\"\(name)\""
                output.append(rewritten)
                continue
            }
            if line.hasPrefix("#") {
                output.append(line)
                continue
            }
            guard let segmentURL = URL(string: line, relativeTo: baseURL)?.absoluteURL,
                  let safe = validMediaURL(segmentURL) else {
                throw SourceError("HLS 分片地址无效", kind: .parse)
            }
            let keyURL = safe.absoluteString
            let range = pendingByteRange
            pendingByteRange = nil
            var rangeHeader: String?
            if let range {
                let start = range.offset ?? lastRangeEnd[keyURL] ?? 0
                let end = start + range.length - 1
                rangeHeader = "bytes=\(start)-\(end)"
                lastRangeEnd[keyURL] = start + range.length
            }
            let ext = safe.pathExtension.isEmpty ? "ts" : safe.pathExtension
            let name = String(format: "seg-%05d.%@", ordinal, ext)
            let target = directory.appendingPathComponent(name)
            let existingSegmentSize = cachedFileSize(target)
            if existingSegmentSize > 0 {
                totalBytes += existingSegmentSize
                output.append(name)
                ordinal += 1
                progress(Double(ordinal) / Double(max(1, segmentCount)), totalBytes, 0)
                continue
            }
            var data = try await fetchData(safe, headers: headers, maxBytes: 256 * 1024 * 1024,
                                           range: rangeHeader)
            if let range {
                let start = range.offset ?? lastRangeEnd[keyURL].map { $0 - range.length } ?? 0
                if data.count >= start + range.length {
                    data = data.subdata(in: start..<(start + range.length))
                } else if data.count > range.length {
                    data = data.subdata(in: 0..<range.length)
                }
            }
            if let key = currentKey {
                let iv = key.explicitIV ?? sequenceIV(sequence + ordinal)
                data = try DownloadMediaDecoder.decryptAES128(data, key: key.data, iv: iv)
            }
            try DownloadFileOps.write(data, to: target)
            totalBytes += Int64(data.count)
            output.append(name)
            ordinal += 1
            progress(Double(ordinal) / Double(max(1, segmentCount)), totalBytes, 0)
        }
        let playlist = output.joined(separator: "\n") + "\n"
        try DownloadFileOps.write(Data(playlist.utf8), to: directory.appendingPathComponent("index.m3u8"))
        totalBytes += Int64(playlist.utf8.count)
        return totalBytes
    }

    private nonisolated static func fetchPlaylist(_ url: URL, headers: [String: String]) async throws -> String {
        let data = try await fetchData(url, headers: headers, maxBytes: 4 * 1024 * 1024)
        guard let text = String(data: data, encoding: .utf8) ?? String(data: data, encoding: .isoLatin1) else {
            throw SourceError("播放列表编码无效", kind: .parse)
        }
        return text
    }

    private nonisolated static func fetchData(_ url: URL, headers: [String: String], maxBytes: Int,
                                               range: String? = nil) async throws -> Data {
        var merged = headers
        if let range { merged["Range"] = range }
        let (data, _) = try await BackgroundDownloadManager.shared.downloadData(
            url: url, headers: merged, maxBytes: maxBytes
        )
        return data
    }

    private nonisolated static func validMediaURL(_ url: URL) -> URL? {
        guard let scheme = url.scheme?.lowercased(), scheme == "http" || scheme == "https",
              let host = url.host, !host.isEmpty, !HostPolicy.isPrivate(host),
              url.user == nil, url.password == nil else { return nil }
        return url
    }

    private nonisolated static func parseVariants(_ text: String, base: URL) -> [HLSVariant] {
        var out: [HLSVariant] = []
        let lines = text.components(separatedBy: CharacterSet.newlines)
        var pendingBandwidth = 0
        var pendingWidth = 0
        var pendingHeight = 0
        for raw in lines {
            let line = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            if line.hasPrefix("#EXT-X-STREAM-INF:") {
                let attrs = parseAttributes(String(line.dropFirst("#EXT-X-STREAM-INF:".count)))
                pendingBandwidth = Int(attrs["BANDWIDTH"] ?? "") ?? 0
                let resolution = (attrs["RESOLUTION"] ?? "").lowercased()
                if let x = resolution.lastIndex(of: "x"),
                   let width = Int(resolution[..<x]),
                   let height = Int(resolution[resolution.index(after: x)...]) {
                    pendingWidth = width
                    pendingHeight = height
                } else {
                    pendingWidth = 0
                    pendingHeight = 0
                }
            } else if !line.isEmpty, !line.hasPrefix("#"), pendingBandwidth >= 0 {
                if let url = URL(string: line, relativeTo: base)?.absoluteURL,
                   validMediaURL(url) != nil {
                    out.append(HLSVariant(url: url, bandwidth: pendingBandwidth,
                                          width: pendingWidth, height: pendingHeight))
                }
                pendingBandwidth = 0
                pendingWidth = 0
                pendingHeight = 0
            }
        }
        return out
    }

    private nonisolated static func parseAttributes(_ raw: String) -> [String: String] {
        var out: [String: String] = [:]
        var current = ""
        var inQuotes = false
        var parts: [String] = []
        for ch in raw {
            if ch == "\"" { inQuotes.toggle(); current.append(ch) }
            else if ch == ",", !inQuotes { parts.append(current); current = "" }
            else { current.append(ch) }
        }
        if !current.isEmpty { parts.append(current) }
        for part in parts {
            guard let eq = part.firstIndex(of: "=") else { continue }
            let key = part[..<eq].trimmingCharacters(in: .whitespaces).uppercased()
            var value = part[part.index(after: eq)...].trimmingCharacters(in: .whitespaces)
            if value.hasPrefix("\""), value.hasSuffix("\""), value.count >= 2 {
                value = String(value.dropFirst().dropLast())
            }
            if !key.isEmpty { out[key] = value }
        }
        return out
    }

    private nonisolated static func parseHexIV(_ raw: String) -> Data? {
        var text = raw.lowercased()
        if text.hasPrefix("0x") { text = String(text.dropFirst(2)) }
        guard text.count <= 32, text.count % 2 == 0,
              text.allSatisfy({ $0.isHexDigit }) else { return nil }
        if text.count < 32 { text = String(repeating: "0", count: 32 - text.count) + text }
        var data = Data()
        var index = text.startIndex
        while index < text.endIndex {
            let next = text.index(index, offsetBy: 2)
            guard let byte = UInt8(text[index..<next], radix: 16) else { return nil }
            data.append(byte)
            index = next
        }
        return data.count == 16 ? data : nil
    }

    private nonisolated static func sequenceIV(_ sequence: Int) -> Data {
        var out = Data(repeating: 0, count: 8)
        var value = UInt64(max(0, sequence)).bigEndian
        withUnsafeBytes(of: &value) { out.append(contentsOf: $0) }
        return out
    }
}

private struct DownloadHLSKey {
    var data: Data
    var explicitIV: Data?
}

/// Networking helpers for downloads.

final class DownloadTaskRunner {
    static func run(url: URL, headers: [String: String],
                    resumeFile: URL, resumeOffset: Int64, maxBytes: Int64,
                    metadata: JSONObject? = nil,
                    onProgress: @escaping (Int64, Int64) -> Void) async throws -> URL {
        try Task.checkCancellation()
        let result = try await BackgroundDownloadManager.shared.download(
            url: url, headers: headers, resumeFile: resumeFile,
            resumeOffset: resumeOffset, maxBytes: maxBytes,
            metadata: metadata, onProgress: onProgress
        )
        do {
            return try processDownloaded(staged: result.stagedURL, response: result.response,
                                         resumeFile: resumeFile, resumeOffset: resumeOffset,
                                         maxBytes: maxBytes)
        } catch {
            try? FileManager.default.removeItem(at: result.stagedURL)
            throw error
        }
    }

    static func processDownloaded(staged: URL, response http: HTTPURLResponse,
                                  resumeFile: URL, resumeOffset: Int64,
                                  maxBytes: Int64) throws -> URL {
        let fm = FileManager.default
        if http.statusCode == 206 {
            guard let raw = http.value(forHTTPHeaderField: "Content-Range"),
                  let parsed = parseContentRange(raw) else {
                throw SourceError("下载续传范围无效", kind: .parse)
            }
            guard parsed.start == resumeOffset else {
                throw SourceError("下载续传范围无效", kind: .parse)
            }
            if let total = parsed.total, total > maxBytes {
                throw SourceError("离线文件过大", kind: .parse)
            }
            if resumeOffset > 0, fileSize(resumeFile) != resumeOffset {
                throw SourceError("下载续传范围无效", kind: .parse)
            }
            let stagedSize = fileSize(staged)
            guard stagedSize == parsed.end - parsed.start + 1 else {
                throw SourceError("下载续传内容不完整", kind: .parse)
            }
            if let total = parsed.total, parsed.end + 1 != total {
                throw SourceError("下载续传内容不完整", kind: .parse)
            }
            try append(staged, to: resumeFile, maxBytes: maxBytes)
            if fm.fileExists(atPath: staged.path) {
                try? fm.removeItem(at: staged)
            }
            return resumeFile
        } else if (200...299).contains(http.statusCode) {
            try DownloadFileOps.move(staged, to: resumeFile)
            return resumeFile
        } else if http.statusCode == 416, resumeOffset > 0,
                  let range = http.value(forHTTPHeaderField: "Content-Range"),
                  let total = totalFromContentRange(range), total == resumeOffset {
            if fm.fileExists(atPath: staged.path) {
                try? fm.removeItem(at: staged)
            }
            return resumeFile
        }
        throw SourceError("下载请求失败 HTTP \(http.statusCode)", kind: .http)
    }

    private static func fileSize(_ url: URL) -> Int64 {
        ((try? FileManager.default.attributesOfItem(atPath: url.path)[.size] as? NSNumber)?
            .int64Value) ?? 0
    }

    private static func append(_ source: URL, to destination: URL, maxBytes: Int64) throws {
        let fm = FileManager.default
        let existing = (try? fm.attributesOfItem(atPath: destination.path)[.size] as? NSNumber)?
            .int64Value ?? 0
        if existing == 0 {
            try DownloadFileOps.move(source, to: destination)
            return
        }
        let input = try FileHandle(forReadingFrom: source)
        let output = try FileHandle(forWritingTo: destination)
        defer {
            try? input.close()
            try? output.close()
        }
        var total = existing
        _ = try output.seekToEnd()
        while true {
            let chunk = try input.read(upToCount: 1024 * 1024) ?? Data()
            if chunk.isEmpty { break }
            total += Int64(chunk.count)
            if total > maxBytes {
                throw SourceError("离线文件过大", kind: .parse)
            }
            try output.write(contentsOf: chunk)
        }
    }

    private static func parseContentRange(_ raw: String) -> (start: Int64, end: Int64, total: Int64?)? {
        let value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard value.lowercased().hasPrefix("bytes ") else { return nil }
        let body = value.dropFirst(6)
        let pieces = body.split(separator: "/", maxSplits: 1, omittingEmptySubsequences: false)
        guard let rawRange = pieces.first.map({ String($0).trimmingCharacters(in: .whitespaces) }) else { return nil }
        let bounds = rawRange.split(separator: "-", maxSplits: 1, omittingEmptySubsequences: false)
        guard bounds.count == 2, let start = Int64(bounds[0]), let end = Int64(bounds[1]),
              start >= 0, end >= start else { return nil }
        var total: Int64?
        if pieces.count > 1 {
            let rawTotal = String(pieces[1]).trimmingCharacters(in: .whitespaces)
            total = rawTotal == "*" ? nil : Int64(rawTotal)
        }
        if let total, total <= end { return nil }
        return (start, end, total)
    }

    private static func totalFromContentRange(_ raw: String) -> Int64? {
        guard let slash = raw.lastIndex(of: "/") else { return nil }
        let value = String(raw[raw.index(after: slash)...])
            .trimmingCharacters(in: .whitespacesAndNewlines)
        return Int64(value)
    }
}

enum DownloadMediaDecoder {
    static func decodeCenc(input: URL, output: URL, keyHex: String) throws {
        let attrs = try FileManager.default.attributesOfItem(atPath: input.path)
        let total = (attrs[.size] as? NSNumber)?.int64Value ?? 0
        guard total > 0 else { throw SourceError("加密文件为空", kind: .parse) }
        func read(_ offset: Int64, _ length: Int64) throws -> Data {
            guard length > 0 else { return Data() }
            let handle = try FileHandle(forReadingFrom: input)
            defer { try? handle.close() }
            try handle.seek(toOffset: UInt64(max(0, offset)))
            var out = Data()
            let want = Int(min(length, 128 * 1024 * 1024))
            while out.count < want {
                let chunk = try handle.read(upToCount: want - out.count) ?? Data()
                if chunk.isEmpty { break }
                out.append(chunk)
            }
            return out
        }
        var index: CencIndex?
        let probeLen = min(total, 512 * 1024)
        let probe = try read(0, probeLen)
        if let parsed = try? CencIndex.parse(window: probe, base: 0, fileSize: total, keyHex: keyHex) {
            index = parsed
        }
        if index == nil {
            let headLen = min(total, 8 * 1024 * 1024)
            let head = headLen == probeLen ? probe : try read(0, headLen)
            if let parsed = try? CencIndex.parse(window: head, base: 0, fileSize: total, keyHex: keyHex) {
                index = parsed
            }
        }
        if index == nil {
            var tail = min(total, 4 * 1024 * 1024)
            let maxTail = min(total, 64 * 1024 * 1024)
            while tail > 0 {
                let base = total - tail
                let data = try read(base, tail)
                if let parsed = try? CencIndex.parse(window: data, base: base, fileSize: total, keyHex: keyHex) {
                    index = parsed
                    break
                }
                if tail >= maxTail { break }
                tail = min(maxTail, tail * 2)
            }
        }
        guard let idx = index else { throw SourceError("CENC 索引无效", kind: .parse) }
        let fm = FileManager.default
        try DownloadFileOps.prepareDirectory(output.deletingLastPathComponent())
        if fm.fileExists(atPath: output.path) { try fm.removeItem(at: output) }
        guard fm.createFile(atPath: output.path, contents: nil) else {
            let reason = String(cString: strerror(errno))
            throw SourceError("无法写入离线文件：\(reason)", kind: .business)
        }
        let inputHandle = try FileHandle(forReadingFrom: input)
        let outputHandle = try FileHandle(forWritingTo: output)
        defer {
            try? inputHandle.close()
            try? outputHandle.close()
        }
        let chunkSize: Int64 = 2 * 1024 * 1024
        var cursor: Int64 = 0
        while cursor < total {
            let chunkEnd = min(total - 1, cursor + chunkSize - 1)
            var span = idx.spanFor(start: cursor, end: chunkEnd)
            for rewrite in idx.rewrites {
                let rewriteEnd = rewrite.offset + Int64(rewrite.value.count) - 1
                if rewriteEnd < cursor || rewrite.offset > chunkEnd { continue }
                if rewrite.offset < span.lowerBound { span = rewrite.offset...span.upperBound }
                if rewriteEnd > span.upperBound { span = span.lowerBound...rewriteEnd }
            }
            let spanLen = Int(span.upperBound - span.lowerBound + 1)
            try inputHandle.seek(toOffset: UInt64(span.lowerBound))
            var data = Data()
            while data.count < spanLen {
                let piece = try inputHandle.read(upToCount: spanLen - data.count) ?? Data()
                if piece.isEmpty { break }
                data.append(piece)
            }
            guard data.count == spanLen else {
                throw SourceError("加密文件读取不完整", kind: .parse)
            }
            if !idx.samples.isEmpty {
                try idx.decryptWindow(&data, start: span.lowerBound)
            }
            idx.applyRewrites(&data, start: span.lowerBound)
            let from = Int(cursor - span.lowerBound)
            let to = Int(chunkEnd - span.lowerBound + 1)
            guard from >= 0, to <= data.count, to > from else {
                throw SourceError("CENC 分块范围无效", kind: .parse)
            }
            try outputHandle.write(contentsOf: data.subdata(in: from..<to))
            cursor = chunkEnd + 1
        }
    }

    static func decryptAES128(_ data: Data, key: Data, iv: Data) throws -> Data {
        guard key.count == 16, iv.count == 16, !data.isEmpty else {
            throw SourceError("HLS 加密分片参数无效", kind: .parse)
        }
        var output = Data(count: data.count + kCCBlockSizeAES128)
        let outputCapacity = output.count
        var moved = 0
        let status: CCCryptorStatus = output.withUnsafeMutableBytes { outPtr in
            data.withUnsafeBytes { inPtr in
                key.withUnsafeBytes { keyPtr in
                    iv.withUnsafeBytes { ivPtr in
                        CCCrypt(
                            CCOperation(kCCDecrypt), CCAlgorithm(kCCAlgorithmAES),
                            CCOptions(kCCOptionPKCS7Padding), keyPtr.baseAddress, key.count,
                            ivPtr.baseAddress, inPtr.baseAddress, data.count,
                            outPtr.baseAddress, outputCapacity, &moved
                        )
                    }
                }
            }
        }
        guard status == kCCSuccess else {
            throw SourceError("HLS 分片解密失败", kind: .parse)
        }
        return output.prefix(moved)
    }
}

/// AVAssetResourceLoader serving a downloaded HLS playlist and its local
/// segments without exposing a local file URL directly to AVPlayer.
final class OfflineHLSResource: NSObject, AVAssetResourceLoaderDelegate, @unchecked Sendable {
    let queue = DispatchQueue(label: "fp.offline.hls", qos: .userInitiated)
    private let directory: URL

    init(directory: URL) {
        self.directory = directory
    }

    func resourceLoader(_ resourceLoader: AVAssetResourceLoader,
                        shouldWaitForLoadingOfRequestedResource loadingRequest: AVAssetResourceLoadingRequest) -> Bool {
        queue.async { [weak self] in self?.handle(loadingRequest) }
        return true
    }

    private func handle(_ request: AVAssetResourceLoadingRequest) {
        let url = request.request.url
        let name = url?.lastPathComponent ?? ""
        guard !name.isEmpty, !name.contains("/"), !name.contains("..") else {
            request.finishLoading(with: SourceError("离线播放列表地址无效", kind: .parse))
            return
        }
        let fileURL = directory.appendingPathComponent(name)
        guard let data = try? Data(contentsOf: fileURL) else {
            request.finishLoading(with: SourceError("离线分片不存在", kind: .business))
            return
        }
        if let info = request.contentInformationRequest {
            info.contentType = Self.mimeType(for: fileURL.pathExtension)
            info.contentLength = Int64(data.count)
            info.isByteRangeAccessSupported = true
        }
        guard let dataRequest = request.dataRequest else {
            request.finishLoading()
            return
        }
        let offset = Int(dataRequest.requestedOffset)
        guard offset >= 0, offset <= data.count else {
            request.finishLoading(with: SourceError("离线请求范围无效", kind: .parse))
            return
        }
        let length: Int
        if dataRequest.requestsAllDataToEndOfResource {
            length = data.count - offset
        } else {
            length = min(Int(dataRequest.requestedLength), data.count - offset)
        }
        if length < 0 {
            request.finishLoading(with: SourceError("离线请求范围无效", kind: .parse))
            return
        }
        if length > 0 {
            dataRequest.respond(with: data.subdata(in: offset..<(offset + length)))
        }
        request.finishLoading()
    }

    private static func mimeType(for ext: String) -> String {
        switch ext.lowercased() {
        case "m3u8": return "application/vnd.apple.mpegurl"
        case "ts": return "video/mp2t"
        case "m4s", "mp4": return "video/mp4"
        case "aac": return "audio/aac"
        default: return "application/octet-stream"
        }
    }
}

enum OfflineHLSResourceRegistry {
    // Weak keys: the resource must stay alive while AVPlayer holds the item,
    // but must not pin every played AVPlayerItem forever.
    private static let table = NSMapTable<AVPlayerItem, OfflineHLSResource>.weakToStrongObjects()
    static func retain(_ resource: OfflineHLSResource, for item: AVPlayerItem) {
        table.setObject(resource, forKey: item)
    }
}

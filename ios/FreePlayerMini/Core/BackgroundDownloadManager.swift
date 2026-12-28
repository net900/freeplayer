import Foundation

struct BackgroundDownloadResult {
    let stagedURL: URL
    let response: HTTPURLResponse
}

/// Shared background URLSession used by both direct downloads and HLS segment
/// requests. System daemon continues transfer while the app is suspended, and
/// completion events wake the app so downloads can be finalized or resumed.
final class BackgroundDownloadManager: NSObject, URLSessionDownloadDelegate, @unchecked Sendable {
    static let shared = BackgroundDownloadManager()
    static let identifier = "cn.freeplayer.mini.downloads"

    private final class Context {
        let continuation: CheckedContinuation<BackgroundDownloadResult, Error>
        let resumeOffset: Int64
        let maxBytes: Int64
        let onProgress: ((Int64, Int64) -> Void)?
        let task: URLSessionDownloadTask
        var stagedURL: URL?
        var response: HTTPURLResponse?
        var failure: Error?

        init(continuation: CheckedContinuation<BackgroundDownloadResult, Error>,
             resumeOffset: Int64, maxBytes: Int64, task: URLSessionDownloadTask,
             onProgress: ((Int64, Int64) -> Void)?) {
            self.continuation = continuation
            self.resumeOffset = resumeOffset
            self.maxBytes = maxBytes
            self.task = task
            self.onProgress = onProgress
        }
    }

    private struct PendingRecovery {
        let stagedURL: URL
        let response: HTTPURLResponse
        let metadata: JSONObject
    }

    private let lock = NSLock()
    private var contexts: [Int: Context] = [:]
    private var pendingRecoveries: [Int: PendingRecovery] = [:]
    private var recoveryPending = 0
    private var externalWork: Set<UUID> = []
    private var backgroundCompletionHandler: (() -> Void)?
    private var eventsFinished = true
    private let stagingDirectory: URL
    private let delegateQueue: OperationQueue
    private var session: URLSession!

    private override init() {
        let directory = AppPaths.downloadsDirectory.appendingPathComponent(".staging", isDirectory: true)
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        stagingDirectory = directory
        let queue = OperationQueue()
        queue.name = "fp.background.download.delegate"
        queue.maxConcurrentOperationCount = 1
        delegateQueue = queue
        super.init()
        let configuration = URLSessionConfiguration.background(withIdentifier: Self.identifier)
        configuration.sessionSendsLaunchEvents = true
        configuration.isDiscretionary = false
        configuration.shouldUseExtendedBackgroundIdleMode = true
        configuration.httpShouldSetCookies = false
        configuration.httpCookieAcceptPolicy = .never
        configuration.httpCookieStorage = nil
        configuration.urlCredentialStorage = nil
        configuration.urlCache = nil
        configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
        configuration.timeoutIntervalForRequest = 60
        configuration.timeoutIntervalForResource = 7 * 24 * 60 * 60
        configuration.waitsForConnectivity = false
        configuration.httpMaximumConnectionsPerHost = 4
        session = URLSession(configuration: configuration, delegate: self, delegateQueue: delegateQueue)
    }

    /// Create/reconnect the background session at app launch so pending tasks
    /// can deliver their completion events after termination or suspension.
    func start() {
        _ = session
        cleanupOldStagingFiles()
    }

    var usesBackgroundSession: Bool {
        session.configuration.identifier == Self.identifier
    }

    func download(url: URL, headers: [String: String], resumeFile: URL?,
                  resumeOffset: Int64, maxBytes: Int64, metadata: JSONObject? = nil,
                  onProgress: ((Int64, Int64) -> Void)? = nil) async throws -> BackgroundDownloadResult {
        var request = URLRequest(url: url, timeoutInterval: 60)
        for (name, value) in headers
        where HeaderPolicy.isValidName(name) && HeaderPolicy.isValidValue(value, maxBytes: 16384) {
            request.setValue(value, forHTTPHeaderField: name)
        }
        if resumeOffset > 0 {
            request.setValue("bytes=\(resumeOffset)-", forHTTPHeaderField: "Range")
        }
        let task = session.downloadTask(with: request)
        if let metadata, let text = jsonStringify(metadata), text.utf8.count <= 16 * 1024 {
            task.taskDescription = text
        }
        let taskIdentifier = task.taskIdentifier
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<BackgroundDownloadResult, Error>) in
                if Task.isCancelled {
                    task.cancel()
                    continuation.resume(throwing: CancellationError())
                    return
                }
                let context = Context(continuation: continuation, resumeOffset: resumeOffset,
                                      maxBytes: maxBytes, task: task, onProgress: onProgress)
                lock.lock()
                contexts[taskIdentifier] = context
                let cancelled = Task.isCancelled
                lock.unlock()
                if cancelled {
                    self.cancelTask(id: taskIdentifier)
                    return
                }
                task.resume()
            }
        } onCancel: {
            self.cancelTask(id: taskIdentifier)
        }
    }

    func downloadData(url: URL, headers: [String: String], maxBytes: Int,
                      onProgress: ((Int64, Int64) -> Void)? = nil) async throws -> (Data, HTTPURLResponse) {
        let result = try await download(
            url: url, headers: headers, resumeFile: nil, resumeOffset: 0,
            maxBytes: Int64(maxBytes), metadata: nil, onProgress: onProgress
        )
        defer { try? FileManager.default.removeItem(at: result.stagedURL) }
        guard (200...299).contains(result.response.statusCode) else {
            throw SourceError("下载请求失败 HTTP \(result.response.statusCode)", kind: .http)
        }
        guard let data = try? Data(contentsOf: result.stagedURL), data.count <= maxBytes else {
            throw SourceError("离线分片过大", kind: .parse)
        }
        return (data, result.response)
    }

    private func cancelTask(id: Int) {
        lock.lock()
        let context = contexts.removeValue(forKey: id)
        context?.task.taskDescription = nil
        lock.unlock()
        guard let context else { return }
        context.task.cancel()
        if let staged = context.stagedURL {
            try? FileManager.default.removeItem(at: staged)
        }
        context.continuation.resume(throwing: CancellationError())
    }

    private func cleanupOldStagingFiles() {
        let fm = FileManager.default
        guard let files = try? fm.contentsOfDirectory(at: stagingDirectory,
                                                       includingPropertiesForKeys: [.creationDateKey],
                                                       options: []) else { return }
        let cutoff = Date().addingTimeInterval(-24 * 60 * 60)
        for file in files {
            let created = (try? file.resourceValues(forKeys: [.creationDateKey]))?.creationDate ?? Date()
            if created < cutoff { try? fm.removeItem(at: file) }
        }
    }

    private func stage(_ location: URL, taskIdentifier: Int, task: URLSessionDownloadTask) {
        let fm = FileManager.default
        if (try? DownloadFileOps.prepareDirectory(stagingDirectory)) == nil {
            lock.lock()
            if let context = contexts[taskIdentifier] {
                context.failure = SourceError("无法创建后台下载目录", kind: .business)
            }
            lock.unlock()
            return
        }
        let staged = stagingDirectory.appendingPathComponent("\(UUID().uuidString).tmp")
        do {
            try fm.moveItem(at: location, to: staged)
        } catch {
            do { try fm.copyItem(at: location, to: staged) } catch {
                lock.lock()
                if let context = contexts[taskIdentifier] {
                    context.failure = SourceError("无法保存后台下载文件：\(error.localizedDescription)", kind: .business)
                }
                lock.unlock()
                return
            }
        }
        lock.lock()
        if let context = contexts[taskIdentifier] {
            context.stagedURL = staged
            context.response = task.response as? HTTPURLResponse
            lock.unlock()
            return
        }
        let metadata = task.taskDescription.flatMap { parseJSONObject($0) }
        if let metadata, let response = task.response as? HTTPURLResponse {
            pendingRecoveries[taskIdentifier] = PendingRecovery(stagedURL: staged, response: response,
                                                                metadata: metadata)
        } else {
            lock.unlock()
            try? fm.removeItem(at: staged)
            return
        }
        lock.unlock()
    }

    // MARK: - URLSessionDownloadDelegate

    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask,
                    didWriteData bytesWritten: Int64, totalBytesWritten: Int64,
                    totalBytesExpectedToWrite: Int64) {
        let id = downloadTask.taskIdentifier
        lock.lock()
        let context = contexts[id]
        lock.unlock()
        guard let context, context.failure == nil else { return }
        let httpOffset: Int64 = {
            if let response = downloadTask.response as? HTTPURLResponse,
               response.statusCode == 206 {
                return context.resumeOffset
            }
            return 0
        }()
        let written = httpOffset + totalBytesWritten
        if written > context.maxBytes {
            lock.lock()
            context.failure = SourceError("离线文件过大（上限 4 GB）", kind: .parse)
            lock.unlock()
            downloadTask.cancel()
            return
        }
        let expected = totalBytesExpectedToWrite > 0 ? httpOffset + totalBytesExpectedToWrite : 0
        context.onProgress?(written, expected)
    }

    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask,
                    didFinishDownloadingTo location: URL) {
        stage(location, taskIdentifier: downloadTask.taskIdentifier, task: downloadTask)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        let id = task.taskIdentifier
        lock.lock()
        let context = contexts.removeValue(forKey: id)
        let pending = pendingRecoveries.removeValue(forKey: id)
        if let pending {
            recoveryPending += 1
        }
        lock.unlock()

        if let context {
            if let failure = context.failure ?? error {
                if let staged = context.stagedURL {
                    try? FileManager.default.removeItem(at: staged)
                }
                context.continuation.resume(throwing: failure)
            } else if let staged = context.stagedURL,
                      let response = context.response ?? (task.response as? HTTPURLResponse) {
                context.continuation.resume(returning: BackgroundDownloadResult(stagedURL: staged,
                                                                                response: response))
            } else {
                if let staged = context.stagedURL {
                    try? FileManager.default.removeItem(at: staged)
                }
                context.continuation.resume(throwing: SourceError("下载响应无效", kind: .http))
            }
            return
        }
        guard let pending else { return }
        Task { @MainActor in
            await DownloadStore.shared.handleBackgroundRecovery(
                metadata: pending.metadata, stagedURL: pending.stagedURL, response: pending.response
            )
            self.recoveryFinished()
        }
    }

    private func recoveryFinished() {
        lock.lock()
        recoveryPending = max(0, recoveryPending - 1)
        lock.unlock()
        maybeCompleteBackgroundEvents()
    }

    func urlSessionDidFinishEvents(forBackgroundURLSession session: URLSession) {
        lock.lock()
        eventsFinished = true
        lock.unlock()
        maybeCompleteBackgroundEvents()
    }

    // MARK: - background launch events

    func handleBackgroundEvents(identifier: String, completionHandler: @escaping () -> Void) {
        guard identifier == Self.identifier else {
            DispatchQueue.main.async { completionHandler() }
            return
        }
        lock.lock()
        backgroundCompletionHandler = completionHandler
        eventsFinished = false
        lock.unlock()
        _ = session
        maybeCompleteBackgroundEvents()
    }

    /// Called whenever DownloadStore's active run queue changes; keeps the
    /// system background assertion alive while HLS sequential tasks continue.
    func downloadsStateChanged() {
        maybeCompleteBackgroundEvents()
    }

    func beginExternalBackgroundWork() -> UUID {
        let token = UUID()
        lock.lock()
        externalWork.insert(token)
        lock.unlock()
        return token
    }

    func endExternalBackgroundWork(_ token: UUID) {
        lock.lock()
        externalWork.remove(token)
        lock.unlock()
        maybeCompleteBackgroundEvents()
    }

    private func maybeCompleteBackgroundEvents() {
        lock.lock()
        let hasHandler = backgroundCompletionHandler != nil
        let active = contexts.count + pendingRecoveries.count + recoveryPending + externalWork.count
        let eventsDone = eventsFinished
        lock.unlock()
        guard hasHandler, active == 0, eventsDone else { return }
        Task { @MainActor in
            guard !DownloadStore.shared.hasActiveDownloads else { return }
            self.finishBackgroundEvents()
        }
    }

    private func finishBackgroundEvents() {
        lock.lock()
        guard let handler = backgroundCompletionHandler,
              contexts.isEmpty, pendingRecoveries.isEmpty, recoveryPending == 0,
              externalWork.isEmpty, eventsFinished else {
            lock.unlock()
            return
        }
        backgroundCompletionHandler = nil
        lock.unlock()
        DispatchQueue.main.async { handler() }
    }
}

import Foundation

/// Real simulator lifecycle acceptance driver. `-fp-bg-phase start` seeds a
/// ranged partial download and starts a Background URLSession transfer; the CI
/// runner then backgrounds or terminates the app before launching `verify`.
@MainActor
enum BackgroundLifecycleTest {
    static let fullData = Data("ABCDEFGHIJKLMNOPQRSTUVWXYZ".utf8)
    static let initialOffset: Int64 = 10

    private static var environment: [String: String] {
        ProcessInfo.processInfo.environment
    }

    private static func resultFile(_ name: String) -> URL? {
        guard let directory = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first else {
            return nil
        }
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        return directory.appendingPathComponent(name)
    }

    private static func writeResult(_ name: String, _ text: String) {
        guard let url = resultFile(name) else { return }
        try? Data(text.utf8).write(to: url, options: .atomic)
    }

    static func start() async {
        await DownloadStore.shared.waitUntilLoaded()
        let env = environment
        let mode = env["FP_BG_MODE"] ?? "suspend"
        let id = env["FP_BG_ID"] ?? "selftest-\(mode)"
        guard let rawURL = env["FP_BG_URL"], let url = URL(string: rawURL) else {
            writeResult("bg_\(mode)_result.txt", "FAILED missing FP_BG_URL\n")
            return
        }
        let fm = FileManager.default
        let directory = AppPaths.downloadsDirectory
        try? fm.createDirectory(at: directory, withIntermediateDirectories: true)
        let partialRelative = "\(id).part"
        let finalRelative = "\(id).mp4"
        let partialURL = directory.appendingPathComponent(partialRelative)
        let finalURL = directory.appendingPathComponent(finalRelative)
        try? fm.removeItem(at: finalURL)
        let prefix = fullData.prefix(Int(initialOffset))
        guard fm.createFile(atPath: partialURL.path, contents: Data(prefix)) else {
            writeResult("bg_\(mode)_result.txt", "FAILED cannot seed partial\n")
            return
        }
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        DownloadStore.shared.seedDownloadForSelfTest(DownloadItem(
            id: id, sourceId: "selftest", itemId: id, title: "后台下载生命周期测试",
            cover: "", episodeId: "e1", episodeIndex: 1, episodeTitle: "E1",
            contentType: "movie", qualityLabel: "测试", container: "mp4",
            relativePath: finalRelative, status: "downloading", progress: 0.2,
            bytes: initialOffset, totalBytes: Int64(fullData.count), error: nil,
            durationMs: 0, createdAt: now, updatedAt: now, preferredMaxHeight: nil,
            partialFile: partialRelative
        ))
        let metadata: JSONObject = [
            "kind": "direct",
            "downloadId": id,
            "finalFile": finalRelative,
            "partialFile": partialRelative,
            "resumeOffset": initialOffset,
            "needsCenc": false,
            "keyHex": "",
            "qualityLabel": "测试",
        ]
        writeResult("bg_\(mode)_started.txt", "STARTED offset=\(initialOffset)\n")
        let token = BackgroundDownloadManager.shared.beginExternalBackgroundWork()
        Task { @MainActor in
            defer { BackgroundDownloadManager.shared.endExternalBackgroundWork(token) }
            do {
                let processed = try await DownloadTaskRunner.run(
                    url: url, headers: [:], resumeFile: partialURL,
                    resumeOffset: initialOffset, maxBytes: 1024 * 1024,
                    metadata: metadata
                ) { _, _ in }
                let data = try Data(contentsOf: processed)
                guard data == fullData else {
                    throw SourceError("后台下载内容不完整", kind: .parse)
                }
                if fm.fileExists(atPath: finalURL.path) {
                    try fm.removeItem(at: finalURL)
                }
                try fm.moveItem(at: processed, to: finalURL)
                DownloadStore.shared.completeSelfTestDownload(
                    id: id, finalFile: finalRelative, bytes: Int64(data.count)
                )
                writeResult("bg_\(mode)_result.txt", "COMPLETED bytes=\(data.count)\n")
            } catch {
                let message = (error as? SourceError)?.message ?? error.localizedDescription
                writeResult("bg_\(mode)_result.txt", "FAILED \(message)\n")
            }
        }
    }

    static func verify() async -> Int32 {
        let env = environment
        let mode = env["FP_BG_MODE"] ?? "terminate"
        let id = env["FP_BG_ID"] ?? "selftest-\(mode)"
        let fm = FileManager.default
        let directory = AppPaths.downloadsDirectory
        let finalRelative = "\(id).mp4"
        let finalURL = directory.appendingPathComponent(finalRelative)
        let store = DownloadStore.shared
        await store.waitUntilLoaded()
        if let record = store.item(id: id), record.isCompleted,
           let data = try? Data(contentsOf: finalURL), data == fullData {
            writeResult("bg_\(mode)_verify.txt",
                        "PASS recovered_background_completion bytes=\(data.count)\n")
            return 0
        }
        guard let record = store.item(id: id) else {
            writeResult("bg_\(mode)_verify.txt", "FAILED missing persisted record\n")
            return 1
        }
        guard let rawURL = env["FP_BG_URL"], let url = URL(string: rawURL) else {
            writeResult("bg_\(mode)_verify.txt", "FAILED missing FP_BG_URL\n")
            return 1
        }
        let partialRelative = record.partialFile ?? "\(id).part"
        let partialURL = directory.appendingPathComponent(partialRelative)
        let offset = (try? fm.attributesOfItem(atPath: partialURL.path)[.size] as? NSNumber)?.int64Value ?? 0
        do {
            let processed = try await DownloadTaskRunner.run(
                url: url, headers: [:], resumeFile: partialURL,
                resumeOffset: offset, maxBytes: 1024 * 1024
            ) { _, _ in }
            let data = try Data(contentsOf: processed)
            guard data == fullData else {
                throw SourceError("断点续传内容不完整", kind: .parse)
            }
            if fm.fileExists(atPath: finalURL.path) {
                try fm.removeItem(at: finalURL)
            }
            try fm.moveItem(at: processed, to: finalURL)
            store.completeSelfTestDownload(id: id, finalFile: finalRelative, bytes: Int64(data.count))
            writeResult("bg_\(mode)_verify.txt",
                        "PASS terminate_restart_resume offset=\(offset) bytes=\(data.count)\n")
            return 0
        } catch {
            let message = (error as? SourceError)?.message ?? error.localizedDescription
            writeResult("bg_\(mode)_verify.txt", "FAILED \(message)\n")
            return 1
        }
    }
}

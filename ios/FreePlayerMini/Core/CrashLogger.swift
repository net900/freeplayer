import Foundation

private func fpHandleUncaughtException(_ exception: NSException) {
    let reason = exception.reason ?? ""
    let stack = exception.callStackSymbols.joined(separator: "\n")
    CrashLogger.record("Uncaught \(exception.name.rawValue): \(reason)\n\(stack)")
}

/// On-device crash log viewer/clear support, mirroring Android's CrashLogger.
/// Only the most recent uncaught exception is retained locally.
enum CrashLogger {
    private static let fileName = "last_crash.txt"
    private static let maxBytes = 64 * 1024

    private static var fileURL: URL {
        AppPaths.applicationSupport.appendingPathComponent(fileName)
    }

    static func install() {
        NSSetUncaughtExceptionHandler(fpHandleUncaughtException)
    }

    static func record(_ message: String) {
        let trimmed = message.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        var data = Data(trimmed.utf8)
        if data.count > maxBytes { data = Data(data.prefix(maxBytes)) }
        try? FileManager.default.createDirectory(at: AppPaths.applicationSupport,
                                                 withIntermediateDirectories: true)
        try? data.write(to: fileURL, options: .atomic)
    }

    static func read() -> String {
        guard let data = try? Data(contentsOf: fileURL), !data.isEmpty,
              let text = String(data: data, encoding: .utf8) else { return "" }
        return text
    }

    static func clear() {
        try? FileManager.default.removeItem(at: fileURL)
    }
}

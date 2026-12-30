import Foundation
import AVFoundation

/// AVAssetResourceLoader proxy for clear HLS playback when a V2 plan requires
/// custom media headers (Referer/User-Agent/Cookie/etc). It fetches the
/// playlist and every rewritten variant/segment/key/map request itself so the
/// headers are applied to subrequests, not only the initial AVURLAsset load.
private final class HLSFetchBox: @unchecked Sendable {
    var result: Result<(Data, HTTPURLResponse), Error>?
}

final class HLSHeaderResource: NSObject, AVAssetResourceLoaderDelegate, @unchecked Sendable {
    let queue = DispatchQueue(label: "fp.hls.header.loader", qos: .userInitiated, attributes: .concurrent)
    private let headers: [String: String]
    private let expiresAt: Date?
    private let customScheme = "fp-hls"
    private let customInsecureScheme = "fp-hlsi"

    init(headers: [String: String], expires: String) {
        self.headers = headers
        if let seconds = TimeInterval(expires), seconds > 1_000_000_000 {
            self.expiresAt = Date(timeIntervalSince1970: seconds)
        } else {
            self.expiresAt = nil
        }
    }

    static func customURL(for remote: URL) -> URL? {
        guard let scheme = remote.scheme?.lowercased() else { return nil }
        var components = URLComponents(url: remote, resolvingAgainstBaseURL: false)
        components?.scheme = scheme == "http" ? "fp-hlsi" : "fp-hls"
        return components?.url
    }

    private func remoteURL(for url: URL) -> URL? {
        guard let scheme = url.scheme?.lowercased(),
              scheme == customScheme || scheme == customInsecureScheme else { return nil }
        var components = URLComponents(url: url, resolvingAgainstBaseURL: false)
        components?.scheme = scheme == customInsecureScheme ? "http" : "https"
        return components?.url
    }

    func resourceLoader(_ resourceLoader: AVAssetResourceLoader,
                        shouldWaitForLoadingOfRequestedResource loadingRequest: AVAssetResourceLoadingRequest) -> Bool {
        queue.async { [weak self] in self?.handle(loadingRequest) }
        return true
    }

    private func handle(_ request: AVAssetResourceLoadingRequest) {
        do {
            try checkExpiry()
            guard let originalURL = request.request.url,
                  let remote = remoteURL(for: originalURL) else {
                throw SourceError("HLS 代理地址无效", kind: .parse)
            }
            let (raw, response) = try awaitFetch(remote)
            guard (200...299).contains(response.statusCode) else {
                throw SourceError("HLS 请求失败 HTTP \(response.statusCode)", kind: .http)
            }
            let finalURL = response.url ?? remote
            let isPlaylist = Self.isPlaylist(url: finalURL, data: raw)
            let body: Data
            if isPlaylist {
                guard let text = String(data: raw, encoding: .utf8) else {
                    throw SourceError("HLS 播放列表编码无效", kind: .parse)
                }
                let rewritten = rewritePlaylist(text, base: finalURL)
                body = Data(rewritten.utf8)
            } else {
                body = raw
            }
            try checkExpiry()
            if let info = request.contentInformationRequest {
                info.contentType = isPlaylist
                    ? "application/vnd.apple.mpegurl"
                    : Self.mimeType(path: finalURL.pathExtension, data: body)
                info.contentLength = Int64(body.count)
                info.isByteRangeAccessSupported = true
            }
            guard let dataRequest = request.dataRequest else {
                request.finishLoading()
                return
            }
            let offset = Int(dataRequest.requestedOffset)
            let length: Int
            if dataRequest.requestsAllDataToEndOfResource {
                length = body.count - offset
            } else {
                length = min(Int(dataRequest.requestedLength), body.count - offset)
            }
            guard offset >= 0, length >= 0, offset + length <= body.count else {
                throw SourceError("HLS 代理请求范围无效", kind: .parse)
            }
            if request.isCancelled { return }
            if length > 0 {
                dataRequest.respond(with: body.subdata(in: offset..<(offset + length)))
            }
            request.finishLoading()
        } catch {
            if !request.isCancelled { request.finishLoading(with: PlaybackErrorText.bridge(error)) }
        }
    }

    private func awaitFetch(_ url: URL) throws -> (Data, HTTPURLResponse) {
        let retryableStatuses: Set<Int> = [408, 429, 500, 502, 503, 504]
        var lastError: Error = SourceError("HLS 请求已取消", kind: .cancelled)
        for attempt in 0..<2 {
            if attempt > 0 { Thread.sleep(forTimeInterval: 0.18) }
            let semaphore = DispatchSemaphore(value: 0)
            let box = HLSFetchBox()
            let requestHeaders = headers
            Task {
                do {
                    box.result = .success(try await BoundedHTTPFetcher.ephemeral.fetch(
                        url, limit: 256 * 1024 * 1024, timeout: 30, headers: requestHeaders
                    ))
                } catch {
                    box.result = .failure(error)
                }
                semaphore.signal()
            }
            semaphore.wait()
            switch box.result {
            case .success(let value):
                if retryableStatuses.contains(value.1.statusCode) {
                    lastError = SourceError("HLS 请求失败 HTTP \(value.1.statusCode)", kind: .http)
                    if attempt == 0 { continue }
                }
                return value
            case .failure(let error):
                lastError = error
                if error is CancellationError { throw error }
                if attempt == 0 { continue }
            case .none:
                lastError = SourceError("HLS 请求已取消", kind: .cancelled)
            }
        }
        throw lastError
    }

    private func checkExpiry() throws {
        if let expiresAt, Date() >= expiresAt {
            throw SourceError("V2 media plan has expired", kind: .business)
        }
    }

    private static func isPlaylist(url: URL, data: Data) -> Bool {
        if url.pathExtension.lowercased() == "m3u8" { return true }
        let prefix = String(data: data.prefix(16), encoding: .utf8) ?? ""
        return prefix.trimmingCharacters(in: .whitespacesAndNewlines).hasPrefix("#EXTM3U")
    }

    func rewritePlaylist(_ text: String, base: URL) -> String {
        let lines = text.components(separatedBy: CharacterSet.newlines)
        var output: [String] = []
        output.reserveCapacity(lines.count)
        for rawLine in lines {
            var line = rawLine
            if line.hasSuffix("\r") { line.removeLast() }
            if line.hasPrefix("#") {
                output.append(rewriteURIAttributes(in: line, base: base))
            } else {
                let trimmed = line.trimmingCharacters(in: .whitespacesAndNewlines)
                if trimmed.isEmpty {
                    output.append(line)
                } else if let custom = customURLString(trimmed, base: base) {
                    output.append(custom)
                } else {
                    output.append(line)
                }
            }
        }
        return output.joined(separator: "\n") + "\n"
    }

    private func rewriteURIAttributes(in line: String, base: URL) -> String {
        var result = ""
        var cursor = line.startIndex
        while let start = line.range(of: "URI=\"", range: cursor..<line.endIndex) {
            result += String(line[cursor..<start.upperBound])
            guard let end = line[start.upperBound...].firstIndex(of: "\"") else {
                result += String(line[start.upperBound...])
                return result
            }
            let rawURI = String(line[start.upperBound..<end])
            if let custom = customURLString(rawURI, base: base) {
                result += custom
            } else {
                result += rawURI
            }
            result += "\""
            cursor = line.index(after: end)
        }
        result += String(line[cursor...])
        return result
    }

    private func customURLString(_ raw: String, base: URL) -> String? {
        guard let resolved = URL(string: raw, relativeTo: base)?.absoluteURL,
              let scheme = resolved.scheme?.lowercased(), scheme == "http" || scheme == "https",
              let host = resolved.host, !host.isEmpty,
              resolved.user == nil, resolved.password == nil else { return nil }
        return Self.customURL(for: resolved)?.absoluteString
    }

    private static func mimeType(path: String, data: Data) -> String {
        let ext = path.lowercased()
        if ext == "m3u8" { return "application/vnd.apple.mpegurl" }
        if ext == "ts" { return "video/mp2t" }
        if ext == "m4s" || ext == "mp4" || ext == "m4a" { return "video/mp4" }
        if ext == "aac" { return "audio/aac" }
        if ext == "vtt" || ext == "webvtt" { return "text/vtt" }
        if ext == "key" { return "application/octet-stream" }
        let prefix = [UInt8](data.prefix(16))
        // Extensionless CDN segments are common on signed V2 media URLs.
        if prefix.count >= 4, prefix[0] == 0x00, prefix[1] == 0x00,
           prefix[2] == 0x01, (prefix[3] == 0xBA || prefix[3] == 0xB3) {
            return "video/mp2t"
        }
        if data.count > 188, prefix[0] == 0x47, data[data.startIndex + 188] == 0x47 {
            return "video/mp2t"
        }
        if prefix.count >= 8 {
            let box = String(bytes: prefix[4..<8], encoding: .isoLatin1) ?? ""
            if ["ftyp", "styp", "moof", "moov", "sidx", "mdat"].contains(box) {
                return "video/mp4"
            }
        }
        if prefix.count >= 2, prefix[0] == 0xFF, (prefix[1] & 0xF6) == 0xF0 {
            return "audio/aac"
        }
        if prefix.count >= 6, String(bytes: prefix[0..<6], encoding: .ascii) == "WEBVTT" {
            return "text/vtt"
        }
        return "application/octet-stream"
    }
}

enum HLSHeaderResourceRegistry {
    // Weak keys: avoid pinning every AVPlayerItem that used this resource.
    private static let table = NSMapTable<AVPlayerItem, HLSHeaderResource>.weakToStrongObjects()
    static func retain(_ resource: HLSHeaderResource, for item: AVPlayerItem) {
        table.setObject(resource, forKey: item)
    }
}

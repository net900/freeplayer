import Foundation
import AVFoundation
import CommonCrypto

struct CencIndexError: LocalizedError {
    let message: String
    var errorDescription: String? { message }
}

struct CencBox {
    let type: String
    let start: Int
    let payload: Int
    let end: Int
    let depth: Int
}

struct CencSample {
    var offset: Int64
    var size: Int
    var iv: [UInt8]
}

struct CencRewrite {
    let offset: Int64
    let value: [UInt8]
}

private extension Array where Element == UInt8 {
    func fourCC(_ at: Int) -> String {
        guard at >= 0, at + 4 <= count else { return "" }
        return String(bytes: self[at..<(at + 4)], encoding: .isoLatin1) ?? ""
    }
}

/// ISO CENC (`cenc-aes-ctr`) clear-MP4 index ported from the Android host.
/// It parses the `moov` box only, so encrypted media can be fetched and
/// decrypted range by range without downloading the entire file.
struct CencIndex {
    let size: Int64
    let samples: [CencSample]
    let rewrites: [CencRewrite]
    let key: [UInt8]

    private static let maxBoxDepth = 64
    private static let maxBoxes = 200_000
    private static let maxTableEntries: Int64 = 1_000_000
    private static let maxSampleBytes: Int64 = 64 * 1024 * 1024

    func spanFor(start: Int64, end: Int64) -> ClosedRange<Int64> {
        var lo = start
        var hi = end
        for sample in samples {
            let sampleEnd = sample.offset + Int64(sample.size)
            if sampleEnd <= start || sample.offset > end { continue }
            if sample.offset < lo { lo = sample.offset }
            if sampleEnd - 1 > hi { hi = sampleEnd - 1 }
        }
        if lo < 0 { lo = 0 }
        if size > 0, hi >= size { hi = size - 1 }
        return lo...max(lo, hi)
    }

    func decryptWindow(_ data: inout Data, start: Int64) throws {
        let end = start + Int64(data.count)
        for sample in samples {
            let sampleEnd = sample.offset + Int64(sample.size)
            if sample.size <= 0 || sample.offset < start || sampleEnd > end { continue }
            let offset = Int(sample.offset - start)
            let length = sample.size
            guard offset >= 0, offset + length <= data.count else { continue }
            var chunk = [UInt8](data[offset..<(offset + length)])
            try Self.decryptStream(iv: sample.iv, key: key, data: &chunk)
            data.replaceSubrange(offset..<(offset + length), with: chunk)
        }
    }

    func applyRewrites(_ data: inout Data, start: Int64) {
        let end = start + Int64(data.count)
        for rewrite in rewrites {
            let rewriteEnd = rewrite.offset + Int64(rewrite.value.count)
            if rewrite.offset < start || rewriteEnd > end { continue }
            let offset = Int(rewrite.offset - start)
            guard offset >= 0, offset + rewrite.value.count <= data.count else { continue }
            for (index, byte) in rewrite.value.enumerated() {
                data[offset + index] = byte
            }
        }
    }

    static func parse(window: Data, base: Int64, fileSize: Int64, keyHex: String) throws -> CencIndex {
        let key = try hexBytes(keyHex)
        guard key.count == 16 else { throw CencIndexError(message: "CENC key must be 16 bytes") }
        let bytes = [UInt8](window)
        guard let moovAt = findMoov(bytes) else { throw CencIndexError(message: "moov not found") }
        var boxes: [CencBox] = []
        try parseBoxes(bytes, start: moovAt, end: bytes.count, depth: 0, out: &boxes)
        guard let moov = boxes.first(where: { $0.type == "moov" && $0.depth == 0 }) else {
            throw CencIndexError(message: "moov header is incomplete")
        }
        let protection: Set<String> = ["encv", "enca", "sinf", "senc", "tenc"]
        var samples: [CencSample] = []
        var rewrites: [CencRewrite] = []
        for trak in boxes where trak.type == "trak" && trak.depth == 1 {
            let encrypted = boxes.contains {
                protection.contains($0.type) && $0.start > trak.start && $0.end <= trak.end
            }
            if !encrypted { continue }
            samples.append(contentsOf: try trackSamples(bytes, boxes, trak))
            for entry in boxes where (entry.type == "encv" || entry.type == "enca")
                && entry.start > trak.start && entry.end <= trak.end {
                if let format = originalFormat(bytes, entry), entry.start + 8 <= bytes.count {
                    rewrites.append(CencRewrite(offset: base + Int64(entry.start + 4),
                                                value: Array(format.utf8)))
                }
            }
            for name in ["sinf", "senc", "saiz", "saio"] {
                for box in boxes where box.type == name && box.start > trak.start && box.end <= trak.end {
                    if box.start + 8 <= bytes.count {
                        rewrites.append(CencRewrite(offset: base + Int64(box.start + 4),
                                                    value: Array("free".utf8)))
                    }
                }
            }
        }
        guard moov.end <= bytes.count else { throw CencIndexError(message: "moov is truncated") }
        if samples.count > 1 {
            var needsSort = false
            for index in 1..<samples.count where samples[index].offset < samples[index - 1].offset {
                needsSort = true
                break
            }
            if needsSort { samples.sort { $0.offset < $1.offset } }
        }
        return CencIndex(size: fileSize, samples: samples, rewrites: rewrites, key: key)
    }

    private static func findMoov(_ data: [UInt8]) -> Int? {
        var boxes: [CencBox] = []
        if (try? parseBoxes(data, start: 0, end: data.count, depth: 0, out: &boxes)) != nil,
           let moov = boxes.first(where: { $0.type == "moov" && $0.depth == 0 }) {
            return moov.start
        }
        var index = 0
        while index + 8 <= data.count {
            if data.fourCC(index + 4) == "moov" {
                var length = Int64(be32(data, index))
                if length == 1 {
                    guard index + 16 <= data.count else { index += 1; continue }
                    length = Int64(clamping: be64(data, index + 8))
                }
                if length >= 8, Int64(index) + length <= Int64(data.count) { return index }
            }
            index += 1
        }
        return nil
    }

    private static let containerTypes: Set<String> = [
        "moov", "trak", "mdia", "minf", "stbl", "stsd", "encv", "enca", "sinf", "schi",
    ]

    private static func parseBoxes(_ data: [UInt8], start: Int, end: Int, depth: Int,
                                   out: inout [CencBox]) throws {
        if depth > maxBoxDepth { throw CencIndexError(message: "box nesting too deep") }
        if out.count > maxBoxes { throw CencIndexError(message: "too many boxes") }
        var index = start
        while index + 8 <= end {
            var rawSize = Int64(be32U(data, index))
            let type = data.fourCC(index + 4)
            var header = 8
            if rawSize == 1 {
                guard index + 16 <= data.count else { return }
                rawSize = Int64(bitPattern: be64(data, index + 8))
                header = 16
            }
            if rawSize == 0 { rawSize = Int64(end - index) }
            guard rawSize >= Int64(header), rawSize <= Int64(end - index),
                  rawSize <= Int64(data.count - index) else { return }
            let boxEnd = index + Int(rawSize)
            out.append(CencBox(type: type, start: index, payload: index + header, end: boxEnd, depth: depth))
            if out.count > maxBoxes { throw CencIndexError(message: "too many boxes") }
            if containerTypes.contains(type) {
                let skip: Int
                switch type {
                case "stsd": skip = 8
                case "encv": skip = 78
                case "enca": skip = 28
                default: skip = 0
                }
                try parseBoxes(data, start: index + header + skip, end: boxEnd, depth: depth + 1, out: &out)
            }
            index = boxEnd
        }
    }

    private static func trackSamples(_ data: [UInt8], _ boxes: [CencBox], _ trak: CencBox) throws -> [CencSample] {
        guard let stsz = child(boxes, trak, "stsz"),
              let stsc = child(boxes, trak, "stsc") else { return [] }
        let stco = child(boxes, trak, "stco")
        let co64 = child(boxes, trak, "co64")
        guard stco != nil || co64 != nil else { return [] }
        try requireBytes(stsz, 12, "stsz", data)
        let uniform = be32U(data, stsz.payload + 4)
        let count = be32U(data, stsz.payload + 8)
        guard count <= UInt64(maxTableEntries) else { throw CencIndexError(message: "stsz table too large") }
        if uniform == 0 { try requireBytes(stsz, 12 + Int64(count * 4), "stsz", data) }
        var sizes: [Int64] = []
        sizes.reserveCapacity(Int(count))
        for index in 0..<Int(count) {
            sizes.append(uniform != 0 ? Int64(uniform)
                                      : Int64(be32U(data, stsz.payload + 12 + index * 4)))
        }
        let chunkBox = stco ?? co64!
        try requireBytes(chunkBox, 8, stco != nil ? "stco" : "co64", data)
        let chunkCount = be32U(data, chunkBox.payload + 4)
        guard chunkCount <= UInt64(maxTableEntries) else { throw CencIndexError(message: "chunk table too large") }
        let entrySize: Int64 = stco != nil ? 4 : 8
        try requireBytes(chunkBox, 8 + Int64(chunkCount) * entrySize, stco != nil ? "stco" : "co64", data)
        var chunks: [Int64] = []
        chunks.reserveCapacity(Int(chunkCount))
        for index in 0..<Int(chunkCount) {
            if stco != nil {
                chunks.append(Int64(be32U(data, chunkBox.payload + 8 + index * 4)))
            } else {
                chunks.append(Int64(bitPattern: be64(data, chunkBox.payload + 8 + index * 8)))
            }
        }
        try requireBytes(stsc, 8, "stsc", data)
        let nEntries = be32U(data, stsc.payload + 4)
        guard nEntries <= UInt64(maxTableEntries) else { throw CencIndexError(message: "stsc table too large") }
        try requireBytes(stsc, 8 + Int64(nEntries) * 12, "stsc", data)
        var entries: [(Int64, Int64)] = []
        for index in 0..<Int(nEntries) {
            let at = stsc.payload + 8 + index * 12
            entries.append((Int64(be32U(data, at)), Int64(be32U(data, at + 4))))
        }
        var out: [CencSample] = []
        out.reserveCapacity(Int(count))
        var sampleIndex = 0
        for (chunkIndex, chunkOffset) in chunks.enumerated() {
            var perChunk: Int64 = 0
            for (entryIndex, entry) in entries.enumerated() {
                if Int64(chunkIndex + 1) >= entry.0 {
                    let next = entryIndex + 1 < entries.count ? entries[entryIndex + 1].0 : Int64.max
                    if Int64(chunkIndex + 1) < next { perChunk = entry.1; break }
                }
            }
            guard perChunk <= maxTableEntries else { throw CencIndexError(message: "stsc entry too large") }
            var position = chunkOffset
            while perChunk > 0 && sampleIndex < sizes.count {
                let sampleSize = sizes[sampleIndex]
                guard sampleSize >= 0, sampleSize <= maxSampleBytes,
                      position >= 0, position <= Int64.max - sampleSize else {
                    throw CencIndexError(message: "sample geometry out of range")
                }
                out.append(CencSample(offset: position, size: Int(sampleSize), iv: []))
                position += sampleSize
                sampleIndex += 1
                perChunk -= 1
            }
            if sampleIndex >= sizes.count { break }
        }
        var sampleBase = 0
        let sencs = boxes.filter { $0.type == "senc" && $0.start > trak.start && $0.end <= trak.end }
        for senc in sencs {
            if senc.payload + 8 > senc.end { break }
            let scount = be32U(data, senc.payload + 4)
            if scount <= 0 { continue }
            guard scount <= UInt64(maxTableEntries) else { throw CencIndexError(message: "senc table too large") }
            let per = Int((Int64(senc.end) - Int64(senc.payload + 8)) / Int64(scount))
            guard per > 0 else { throw CencIndexError(message: "senc entry too small") }
            let limit = min(Int(scount), out.count - sampleBase)
            for index in 0..<limit {
                let start = senc.payload + 8 + index * per
                guard start >= 0, start + per <= senc.end else { break }
                out[sampleBase + index].iv = Array(data[start..<(start + per)])
            }
            sampleBase += Int(scount)
            if sampleBase >= out.count { break }
        }
        return out
    }

    private static func child(_ boxes: [CencBox], _ parent: CencBox, _ type: String) -> CencBox? {
        boxes.first { $0.type == type && $0.start > parent.start && $0.end <= parent.end }
    }

    private static func originalFormat(_ data: [UInt8], _ entry: CencBox) -> String? {
        let end = min(entry.end, data.count)
        var index = entry.start
        while index + 8 <= end {
            if data.fourCC(index) == "frma" { return data.fourCC(index + 4) }
            index += 1
        }
        return nil
    }

    private static func requireBytes(_ box: CencBox, _ needed: Int64, _ label: String, _ data: [UInt8]) throws {
        if needed < 0 || Int64(box.payload) + needed > Int64(box.end) || Int64(box.payload) + needed > Int64(data.count) {
            throw CencIndexError(message: "truncated \(label) box")
        }
    }

    private static func be32U(_ data: [UInt8], _ at: Int) -> UInt64 {
        UInt64(be32(data, at) & 0xFFFF_FFFF)
    }

    private static func be32(_ data: [UInt8], _ at: Int) -> UInt32 {
        guard at >= 0, at + 4 <= data.count else { return 0 }
        return (UInt32(data[at]) << 24) | (UInt32(data[at + 1]) << 16)
            | (UInt32(data[at + 2]) << 8) | UInt32(data[at + 3])
    }

    private static func be64(_ data: [UInt8], _ at: Int) -> UInt64 {
        guard at >= 0, at + 8 <= data.count else { return 0 }
        var value: UInt64 = 0
        for index in 0..<8 { value = (value << 8) | UInt64(data[at + index]) }
        return value
    }

    private static func hexBytes(_ text: String) throws -> [UInt8] {
        guard text.count % 2 == 0 else { throw CencIndexError(message: "invalid hex") }
        var out: [UInt8] = []
        out.reserveCapacity(text.count / 2)
        var index = text.startIndex
        while index < text.endIndex {
            let next = text.index(index, offsetBy: 2)
            guard let byte = UInt8(String(text[index..<next]), radix: 16) else {
                throw CencIndexError(message: "invalid hex")
            }
            out.append(byte)
            index = next
        }
        return out
    }

    private static func decryptStream(iv: [UInt8], key: [UInt8], data: inout [UInt8]) throws {
        guard !data.isEmpty else { return }
        var counter = [UInt8](repeating: 0, count: 16)
        for index in 0..<min(16, iv.count) { counter[index] = iv[index] }
        var cryptor: CCCryptorRef?
        let createStatus: CCCryptorStatus = counter.withUnsafeBytes { ivPtr in
            key.withUnsafeBytes { keyPtr in
                CCCryptorCreateWithMode(
                    CCOperation(kCCEncrypt), CCMode(kCCModeCTR), CCAlgorithm(kCCAlgorithmAES),
                    CCPadding(ccNoPadding), ivPtr.baseAddress, keyPtr.baseAddress,
                    kCCKeySizeAES128, nil, 0, 0, CCModeOptions(kCCModeOptionCTR_BE), &cryptor
                )
            }
        }
        guard createStatus == kCCSuccess, let cryptor else {
            throw CencIndexError(message: "AES-CTR init failed")
        }
        defer { CCCryptorRelease(cryptor) }
        var output = [UInt8](repeating: 0, count: data.count)
        let outputCount = output.count
        var moved = 0
        let updateStatus: CCCryptorStatus = data.withUnsafeBytes { input in
            output.withUnsafeMutableBytes { target in
                CCCryptorUpdate(cryptor, input.baseAddress, data.count,
                                target.baseAddress, outputCount, &moved)
            }
        }
        guard updateStatus == kCCSuccess, moved == data.count else {
            throw CencIndexError(message: "AES-CTR update failed")
        }
        data = output
    }
}

/// AVAssetResourceLoader delegate serving a clear logical MP4 view backed by
/// the signed encrypted CDN file. AVPlayer sees normal byte ranges and sample
/// decryption happens per fetched span.
final class CencPlaybackResource: NSObject, AVAssetResourceLoaderDelegate, @unchecked Sendable {
    private static let initialProbe: Int64 = 512 * 1024
    private static let headWindow: Int64 = 4 * 1024 * 1024
    private static let maxHeadFetch: Int64 = 8 * 1024 * 1024
    private static let tailWindow: Int64 = 4 * 1024 * 1024
    private static let maxTailFetch: Int64 = 8 * 1024 * 1024
    private static let maxChunk: Int64 = 2 * 1024 * 1024
    private static let maxFetch: Int64 = 16 * 1024 * 1024

    // AVPlayer may issue overlapping range requests while starting, seeking or
    // buffering. Serve them concurrently instead of serializing every network
    // fetch behind one queue; only index construction is serialized.
    let queue = DispatchQueue(label: "fp.cenc.loader", qos: .userInitiated, attributes: .concurrent)
    private let remoteURL: URL
    private let keyHex: String
    private let headers: [String: String]
    private let expiresAt: Date?
    private let indexLock = NSLock()
    private let sizeLock = NSLock()
    private let concurrency = DispatchSemaphore(value: 4)
    private var index: CencIndex?
    private var fileSize: Int64 = -1

    init(remoteURL: URL, keyHex: String, headers: [String: String], expires: String) {
        self.remoteURL = remoteURL
        self.keyHex = keyHex
        self.headers = headers
        if let seconds = TimeInterval(expires), seconds > 1_000_000_000 {
            self.expiresAt = Date(timeIntervalSince1970: seconds)
        } else {
            self.expiresAt = nil
        }
    }

    func resourceLoader(_ resourceLoader: AVAssetResourceLoader,
                        shouldWaitForLoadingOfRequestedResource loadingRequest: AVAssetResourceLoadingRequest) -> Bool {
        queue.async { [weak self] in
            guard let self else { return }
            // Bound how many GCD workers can block in fetchSync().
            self.concurrency.wait()
            defer { self.concurrency.signal() }
            self.handle(loadingRequest)
        }
        return true
    }

    private func checkExpiry() throws {
        if let expiresAt, Date() >= expiresAt {
            throw CencIndexError(message: "V2 media plan has expired")
        }
    }

    private func handle(_ request: AVAssetResourceLoadingRequest) {
        do {
            try checkExpiry()
            let idx = try ensureIndex()
            if let info = request.contentInformationRequest {
                info.contentType = "video/mp4"
                info.contentLength = idx.size
                info.isByteRangeAccessSupported = true
            }
            guard let dataRequest = request.dataRequest else {
                request.finishLoading()
                return
            }
            let offset = dataRequest.requestedOffset
            let requestedLength = dataRequest.requestedLength
            let end: Int64
            if dataRequest.requestsAllDataToEndOfResource {
                end = idx.size - 1
            } else {
                end = min(idx.size - 1, offset + Int64(max(0, requestedLength)) - 1)
            }
            guard offset >= 0, offset < idx.size, end >= offset else {
                request.finishLoading()
                return
            }
            var cursor = offset
            while cursor <= end {
                if request.isCancelled { return }
                try checkExpiry()
                let chunkEnd = min(end, cursor + Self.maxChunk - 1)
                let span = idx.spanFor(start: cursor, end: chunkEnd)
                var raw = try fetchRange(from: span.lowerBound, to: span.upperBound).0
                try idx.decryptWindow(&raw, start: span.lowerBound)
                idx.applyRewrites(&raw, start: span.lowerBound)
                let from = Int(cursor - span.lowerBound)
                let to = Int(chunkEnd - span.lowerBound + 1)
                guard from >= 0, to <= raw.count, to > from else {
                    throw CencIndexError(message: "CENC served range is invalid")
                }
                let chunk = raw.subdata(in: from..<to)
                if request.isCancelled { return }
                dataRequest.respond(with: chunk)
                cursor = chunkEnd + 1
            }
            request.finishLoading()
        } catch {
            if !request.isCancelled { request.finishLoading(with: PlaybackErrorText.bridge(error)) }
        }
    }

    private func ensureIndex() throws -> CencIndex {
        indexLock.lock()
        defer { indexLock.unlock() }
        if let index { return index }
        let probe = try fetchRange(from: 0, to: Self.initialProbe - 1)
        let total = probe.1
        guard total > 0 else { throw CencIndexError(message: "V2 media has no length") }
        rememberSize(total)
        if let parsed = try? CencIndex.parse(window: probe.0, base: 0, fileSize: total, keyHex: keyHex) {
            index = parsed
            return parsed
        }
        let moovEnd = declaredMoovEnd(probe.0, total: total)
        let headEnd = (moovEnd ?? min(total, Self.headWindow))
            .coerceAtMost(min(total, Self.maxHeadFetch))
        if headEnd > Int64(probe.0.count), headEnd > 0 {
            // Fetch only the missing tail of the initial probe instead of
            // downloading offset 0..probe.count a second time.
            let extra = try fetchRange(from: Int64(probe.0.count), to: headEnd - 1).0
            var head = probe.0
            head.append(extra)
            if let parsed = try? CencIndex.parse(window: head, base: 0, fileSize: total, keyHex: keyHex) {
                index = parsed
                return parsed
            }
        }
        var tail = min(total, Self.tailWindow)
        while true {
            let base = total - tail
            let data: Data
            if base == 0, tail == Int64(probe.0.count) {
                data = probe.0
            } else {
                data = try fetchRange(from: base, to: total - 1).0
            }
            if let parsed = try? CencIndex.parse(window: data, base: base, fileSize: total, keyHex: keyHex) {
                index = parsed
                return parsed
            }
            if tail >= min(total, Self.maxTailFetch) { break }
            tail = min(total, tail * 2)
        }
        throw CencIndexError(message: "V2 CENC index is invalid")
    }

    private func declaredMoovEnd(_ data: Data, total: Int64) -> Int64? {
        let bytes = [UInt8](data)
        var index = 0
        while index + 8 <= bytes.count {
            var size = Int64(CencIndexBridge.be32U(bytes, index))
            let type = bytes.fourCC(index + 4)
            var header = 8
            if size == 1 {
                guard index + 16 <= bytes.count else { return nil }
                size = Int64(bitPattern: CencIndexBridge.be64(bytes, index + 8))
                header = 16
            }
            if size == 0 {
                if type == "moov" { return min(total, Self.maxHeadFetch) }
                return nil
            }
            guard size >= Int64(header), size <= total - Int64(index) else { return nil }
            if type == "moov" { return min(Int64(index) + size, Self.maxHeadFetch) }
            if index + Int(size) > bytes.count { return nil }
            index += Int(size)
        }
        return nil
    }

    private final class FetchBox {
        private let lock = NSLock()
        private var value: Result<(Data, HTTPURLResponse), Error>?
        func set(_ result: Result<(Data, HTTPURLResponse), Error>) {
            lock.lock(); value = result; lock.unlock()
        }
        func get() -> Result<(Data, HTTPURLResponse), Error>? {
            lock.lock(); defer { lock.unlock() }; return value
        }
    }

    private func fetchSync(url: URL, headers: [String: String], limit: Int) throws -> (Data, HTTPURLResponse) {
        let box = FetchBox()
        let semaphore = DispatchSemaphore(value: 0)
        Task {
            do {
                let result = try await BoundedHTTPFetcher.ephemeral.fetch(
                    url, limit: limit, timeout: 30, headers: headers
                )
                box.set(.success(result))
            } catch {
                box.set(.failure(error))
            }
            semaphore.signal()
        }
        semaphore.wait()
        guard let result = box.get() else { throw CencIndexError(message: "V2 media request failed") }
        switch result {
        case .success(let value): return value
        case .failure(let error): throw error
        }
    }

    private func cachedSize() -> Int64 {
        sizeLock.lock()
        defer { sizeLock.unlock() }
        return fileSize
    }

    private func rememberSize(_ value: Int64) {
        guard value > 0 else { return }
        sizeLock.lock()
        if value > fileSize { fileSize = value }
        sizeLock.unlock()
    }

    private func fetchRange(from: Int64, to: Int64) throws -> (Data, Int64) {
        try checkExpiry()
        guard from >= 0, to >= from, to - from + 1 <= 64 * 1024 * 1024 else {
            throw CencIndexError(message: "V2 media range is invalid")
        }
        var cursor = from
        let known = cachedSize()
        var total: Int64 = known > 0 ? known : 0
        var output = Data()
        var rounds = 0
        while true {
            try checkExpiry()
            let upper = total > 0 ? min(to, total - 1) : to
            if cursor > upper { break }
            // A sample-expanded span can be larger than one bounded fetch;
            // fetch it in maxFetch slices instead of rejecting the range.
            let limitEnd = min(upper, cursor + Self.maxFetch - 1)
            rounds += 1
            if rounds > 512 { throw CencIndexError(message: "V2 media range is too large") }
            var requestHeaders = headers
            requestHeaders["Range"] = "bytes=\(cursor)-\(limitEnd)"
            requestHeaders["Accept-Encoding"] = "identity"
            let (data, response) = try fetchSync(
                url: remoteURL, headers: requestHeaders, limit: Int(Self.maxFetch)
            )
            let status = response.statusCode
            if status == 416 {
                if let cr = parseContentRange(header("Content-Range", in: response)),
                   let size = cr.total, size > 0, cursor < size {
                    total = size
                    rememberSize(size)
                    continue
                }
                throw CencIndexError(message: "V2 media range is outside the file")
            }
            guard status == 200 || status == 206 else {
                throw CencIndexError(message: "V2 media HTTP \(status)")
            }
            let parsed = parseContentRange(header("Content-Range", in: response))
            if let parsedTotal = parsed?.total, parsedTotal > 0 {
                total = parsedTotal
                rememberSize(parsedTotal)
            } else if status == 200, total <= 0 {
                let length = response.expectedContentLength > 0 ? response.expectedContentLength : Int64(data.count)
                total = length
                rememberSize(length)
            }
            if total <= 0 {
                throw CencIndexError(message: "V2 media has no length")
            }
            let wantEnd = min(limitEnd, total - 1)
            if cursor >= total {
                throw CencIndexError(message: "V2 media range is outside the file")
            }
            let bodyStart: Int64
            let availableEnd: Int64
            if status == 206 {
                bodyStart = parsed?.start ?? cursor
                let rangeEnd = parsed?.end ?? (bodyStart + Int64(data.count) - 1)
                if bodyStart > cursor || rangeEnd < cursor {
                    throw CencIndexError(message: "V2 media range mismatch")
                }
                availableEnd = min(rangeEnd, wantEnd)
            } else {
                bodyStart = 0
                availableEnd = min(wantEnd, Int64(data.count) - 1)
            }
            guard availableEnd >= cursor, availableEnd >= bodyStart else {
                throw CencIndexError(message: "V2 media range mismatch")
            }
            let startIndex = Int(cursor - bodyStart)
            let endIndex = Int(availableEnd - bodyStart + 1)
            guard startIndex >= 0, endIndex <= data.count, endIndex > startIndex else {
                throw CencIndexError(message: "V2 media range response is truncated")
            }
            output.append(data.subdata(in: startIndex..<endIndex))
            cursor = availableEnd + 1
            if cursor >= total { break }
            if availableEnd >= wantEnd { break }
        }
        guard total > 0 else { throw CencIndexError(message: "V2 media has no length") }
        let expectedEnd = min(to, total - 1)
        let expected = Int(expectedEnd - from + 1)
        guard output.count >= expected else {
            throw CencIndexError(message: "V2 media range response is truncated")
        }
        if output.count > expected { output = Data(output.prefix(expected)) }
        return (output, total)
    }

    private func header(_ name: String, in response: HTTPURLResponse) -> String? {
        for (key, value) in response.allHeaderFields {
            if let key = key as? String, key.caseInsensitiveCompare(name) == .orderedSame {
                return "\(value)"
            }
        }
        return nil
    }

    private func parseContentRange(_ raw: String?) -> (start: Int64, end: Int64, total: Int64?)? {
        guard let raw = raw?.trimmingCharacters(in: .whitespacesAndNewlines),
              raw.lowercased().hasPrefix("bytes ") else { return nil }
        let spec = raw.dropFirst(6).trimmingCharacters(in: .whitespacesAndNewlines)
        if spec.hasPrefix("*/") {
            guard let total = Int64(String(spec.dropFirst(2))) else { return nil }
            return (0, -1, total)
        }
        let parts = spec.split(separator: "/", maxSplits: 1, omittingEmptySubsequences: false)
        guard parts.count == 2 else { return nil }
        let rangeParts = parts[0].split(separator: "-", maxSplits: 1, omittingEmptySubsequences: false)
        guard rangeParts.count == 2, let start = Int64(String(rangeParts[0])),
              let end = Int64(String(rangeParts[1])), start >= 0, end >= start else { return nil }
        let rawTotal = Int64(String(parts[1]))
        let total = rawTotal.flatMap { $0 > 0 ? $0 : nil }
        return (start, end, total)
    }
}

private enum CencIndexBridge {
    static func be32U(_ data: [UInt8], _ at: Int) -> UInt32 {
        guard at >= 0, at + 4 <= data.count else { return 0 }
        return (UInt32(data[at]) << 24) | (UInt32(data[at + 1]) << 16)
            | (UInt32(data[at + 2]) << 8) | UInt32(data[at + 3])
    }

    static func be64(_ data: [UInt8], _ at: Int) -> UInt64 {
        guard at >= 0, at + 8 <= data.count else { return 0 }
        var value: UInt64 = 0
        for index in 0..<8 { value = (value << 8) | UInt64(data[at + index]) }
        return value
    }
}

@MainActor
enum CencResourceRegistry {
    private static let table = NSMapTable<AVPlayerItem, CencPlaybackResource>.weakToStrongObjects()

    static func retain(_ resource: CencPlaybackResource, for item: AVPlayerItem) {
        table.setObject(resource, forKey: item)
    }
}

private extension Int64 {
    func coerceAtMost(_ upper: Int64) -> Int64 { Swift.min(self, upper) }
}

import Foundation

struct RecommendedSource: Identifiable, Hashable {
    var id: String
    var kind: String
    var name: String
    var url: String
    var packageUrl: String
    var packageSha256: String
    var packageVersion: String
    var summary: String
    var description: String

    init(id: String, kind: String, name: String, url: String, packageUrl: String,
         packageSha256: String, packageVersion: String, summary: String, description: String) {
        self.id = id
        self.kind = kind
        self.name = name
        self.url = url
        self.packageUrl = packageUrl
        self.packageSha256 = packageSha256
        self.packageVersion = packageVersion
        self.summary = summary
        self.description = description
    }

    init?(_ json: JSONObject) {
        let kind = json.str("kind").trimmingCharacters(in: .whitespacesAndNewlines)
        if kind == "gateway" { return nil }
        let id = json.str("id").trimmingCharacters(in: .whitespacesAndNewlines)
        let name = json.str("name").trimmingCharacters(in: .whitespacesAndNewlines)
        let url = json.str("url").trimmingCharacters(in: .whitespacesAndNewlines)
        let packageUrl = json.str("package_url").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !id.isEmpty || !packageUrl.isEmpty || !url.isEmpty else { return nil }
        self.id = id
        self.kind = kind
        self.name = name.isEmpty ? (id.isEmpty ? packageUrl : id) : name
        self.url = url
        self.packageUrl = packageUrl
        self.packageSha256 = json.str("package_sha256").trimmingCharacters(in: .whitespacesAndNewlines)
        self.packageVersion = json.str("package_version").trimmingCharacters(in: .whitespacesAndNewlines)
        self.summary = json.str("summary").trimmingCharacters(in: .whitespacesAndNewlines)
        self.description = json.str("description").trimmingCharacters(in: .whitespacesAndNewlines)
    }

    var rawJSON: JSONObject {
        [
            "id": id, "kind": kind, "name": name, "url": url, "package_url": packageUrl,
            "package_sha256": packageSha256, "package_version": packageVersion,
            "summary": summary, "description": description,
        ]
    }

    var displaySummary: String { summary.isEmpty ? description : summary }

    var stableIdentity: String { id.isEmpty ? (packageUrl.isEmpty ? name : packageUrl) : id }
}

enum SourceHashes {
    private static let sidecarPattern = try! NSRegularExpression(pattern: "(?<![0-9a-fA-F])[0-9a-fA-F]{64}(?![0-9a-fA-F])")
    private static let fullPattern = try! NSRegularExpression(pattern: "^[0-9a-fA-F]{64}$")

    /// Accepts a bare 64-char hex digest or sha256sum output (`<hex>  <file>`).
    static func parseSidecar(_ text: String) -> String? {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, trimmed.utf8.count <= 8192 else { return nil }
        let range = NSRange(trimmed.startIndex..<trimmed.endIndex, in: trimmed)
        guard let match = sidecarPattern.firstMatch(in: trimmed, range: range),
              let swiftRange = Range(match.range, in: trimmed) else { return nil }
        return String(trimmed[swiftRange]).lowercased()
    }

    static func normalizedHex(_ value: String) -> String? {
        let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        let range = NSRange(trimmed.startIndex..<trimmed.endIndex, in: trimmed)
        guard fullPattern.firstMatch(in: trimmed, range: range) != nil else { return nil }
        return trimmed.lowercased()
    }

    static func matches(_ data: Data, expected: String) -> Bool {
        guard let wanted = normalizedHex(expected) else { return false }
        if fpSHA256(data) == wanted { return true }
        if fpSHA256(lfNormalized(data)) == wanted { return true }
        if fpSHA256(crlfNormalized(data)) == wanted { return true }
        return false
    }

    static func equivalent(_ left: Data, _ right: Data) -> Bool {
        left == right || lfNormalized(left) == lfNormalized(right)
    }

    static func lfNormalized(_ data: Data) -> Data {
        var out = Data()
        out.reserveCapacity(data.count)
        var previous: UInt8 = 0
        for byte in data {
            if byte == 0x0A && previous == 0x0D, !out.isEmpty {
                out.removeLast()
            }
            out.append(byte)
            previous = byte
        }
        return out
    }

    static func crlfNormalized(_ data: Data) -> Data {
        var out = Data()
        out.reserveCapacity(data.count)
        var previous: UInt8 = 0
        for byte in data {
            if byte == 0x0A && previous != 0x0D {
                out.append(0x0D)
            }
            out.append(byte)
            previous = byte
        }
        return out
    }

    static func sidecarURL(for raw: String) -> URL? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, let url = URL(string: trimmed) else { return nil }
        let cut = trimmed.firstIndex(where: { $0 == "?" || $0 == "#" }) ?? trimmed.endIndex
        let base = String(trimmed[..<cut])
        let suffix = String(trimmed[cut...])
        guard !base.isEmpty, let next = URL(string: base + ".sha256" + suffix) else { return nil }
        guard next.scheme?.lowercased() == "https", let host = next.host,
              !host.isEmpty, !HostPolicy.isPrivate(host) else { return nil }
        return next
    }
}

func normalizedSourceURL(_ raw: String) -> String {
    let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
    let noQuery = trimmed.split(separator: "?", maxSplits: 1, omittingEmptySubsequences: false)
        .first.map(String.init) ?? ""
    let noFragment = noQuery.split(separator: "#", maxSplits: 1, omittingEmptySubsequences: false)
        .first.map(String.init) ?? ""
    return noFragment.trimmingCharacters(in: CharacterSet(charactersIn: "/")).lowercased()
}

extension RecommendedSource {
    var isHongguoV2: Bool {
        let package = normalizedSourceURL(packageUrl)
        let wantedId = id.lowercased()
        return wantedId == "hongguo-v2" || wantedId == "src_hongguo_v2" || wantedId == "src_hongguo"
            || package.hasSuffix("/hongguo-v2.js") || normalizedSourceURL(url).hasSuffix("/hongguo-v2.js")
    }

    func matchesInstalled(_ record: SourceRecord) -> Bool {
        guard record.enabled, record.kind != .gateway else { return false }
        let srcPackage = normalizedSourceURL(packageUrl)
        let installedPackage = normalizedSourceURL(record.packageUrl)
        if !srcPackage.isEmpty, !installedPackage.isEmpty, srcPackage == installedPackage { return true }
        let srcBase = normalizedSourceURL(url)
        let installedBase = normalizedSourceURL(record.baseUrl)
        if !srcBase.isEmpty, !installedBase.isEmpty, srcBase == installedBase { return true }
        if !id.isEmpty, record.id == id || record.id.hasPrefix(id + "_") { return true }
        if isHongguoV2, record.isLocalJs,
           record.id == "hongguo-v2" || record.id.hasPrefix("hongguo-v2_")
               || normalizedSourceURL(record.packageUrl).hasSuffix("/hongguo-v2.js") { return true }
        if kind == "local-js", record.isLocalJs, record.packageUrl.isEmpty, !id.isEmpty,
           record.manifestJson.contains("\"id\":\"\(id)\"") { return true }
        return false
    }

    func installedRecord(in records: [SourceRecord], activeId: String) -> SourceRecord? {
        let matches = records.filter { matchesInstalled($0) }
        return matches.first(where: { $0.id == activeId }) ?? matches.first
    }

    func hasNewerBuildThan(_ record: SourceRecord) -> Bool {
        guard kind == "local-js" else { return false }
        let wantedSha = SourceHashes.normalizedHex(packageSha256)
        let installedSha = SourceHashes.normalizedHex(record.packageSha256)
        if let wantedSha, let installedSha { return wantedSha != installedSha }
        let wantedVersion = packageVersion.trimmingCharacters(in: .whitespacesAndNewlines)
        let installedVersion = record.packageVersion.trimmingCharacters(in: .whitespacesAndNewlines)
        return !wantedVersion.isEmpty && !installedVersion.isEmpty && wantedVersion != installedVersion
    }
}

/// Old V1 local-gateway / DLL / loopback rows from earlier builds must not stay
/// in the source list. Remote SourceProtocol gateways and installed JS sources
/// remain supported.
func isLegacyLocalGatewayRecord(_ record: SourceRecord) -> Bool {
    if record.kind == .gateway { return true }
    let fields = [record.id, record.name, record.baseUrl, record.jsAsset, record.jsPath, record.packageUrl]
    let text = fields.joined(separator: " ").lowercased()
    if text.contains(".dll") || text.contains(".exe") || text.contains(".so")
        || text.contains("freeplayer_core") || text.contains("freeplayer-gateway")
        || text.contains("freeplayer_gateway")
        || record.name.contains("本地核心") || record.name.contains("云端核心")
        || record.name.contains("红果完整版") || record.name.contains("本地网关")
        || record.name.contains("红果网关") || record.name.contains("本地核心网关") {
        return true
    }
    let url = record.baseUrl.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    let loopback = url.hasPrefix("http://127.0.0.1") || url.hasPrefix("https://127.0.0.1")
        || url.hasPrefix("http://localhost") || url.hasPrefix("https://localhost")
        || url.hasPrefix("http://[::1]") || url.hasPrefix("https://[::1]")
    return loopback && (record.kind == .protocolSource || record.name.contains("红果")
        || record.name.lowercased().contains("hongguo") || record.id.lowercased().contains("hongguo"))
}

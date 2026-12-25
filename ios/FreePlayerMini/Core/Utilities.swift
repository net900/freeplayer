import Foundation
import Network
import SwiftUI
import UIKit
import CoreImage
import CoreImage.CIFilterBuiltins
import ImageIO
import UniformTypeIdentifiers

@MainActor
final class NetworkMonitor: ObservableObject {
    @Published private(set) var isConnected = true
    @Published private(set) var isWiFi = true
    /// Increments when the active network path changes (Wi-Fi <-> cellular etc).
    /// IP-bound signed media URLs must be re-resolved on each transition.
    @Published private(set) var generation = 0

    private let monitor = NWPathMonitor()
    private let queue = DispatchQueue(label: "cn.freeplayer.mini.network")
    private var signature = ""
    private var lastSignatureChange = Date.distantPast

    init() {
        monitor.pathUpdateHandler = { [weak self] path in
            let wifi = path.usesInterfaceType(.wifi) || path.usesInterfaceType(.wiredEthernet)
            let cellular = path.usesInterfaceType(.cellular)
            let other = path.usesInterfaceType(.other)
            let interfaces = path.availableInterfaces
                .map { "\($0.type)-\($0.name)" }
                .sorted()
                .joined(separator: ",")
            let signature = "\(path.status)-\(wifi)-\(cellular)-\(other)-\(interfaces)"
            Task { @MainActor in
                guard let self else { return }
                self.isConnected = path.status == .satisfied
                self.isWiFi = wifi
                let now = Date()
                if !self.signature.isEmpty {
                    let signatureChanged = self.signature != signature
                    // NWPathMonitor can stay on the same interface name (en0)
                    // across a Wi-Fi roam/DHCP renewal. Treat a later satisfied
                    // path callback as a network transition too, debounced so
                    // burst updates do not reload playback twice.
                    let sameInterfaceRefresh = path.status == .satisfied
                        && now.timeIntervalSince(self.lastSignatureChange) >= 2.0
                    if signatureChanged || sameInterfaceRefresh {
                        self.generation &+= 1
                        self.lastSignatureChange = now
                    }
                }
                self.signature = signature
            }
        }
        monitor.start(queue: queue)
    }

    deinit {
        monitor.cancel()
    }
}

enum QRCode {
    private static let maxImageBytes = 2 * 1024 * 1024
    private static let maxBase64Characters = 3 * 1024 * 1024
    private static let maxImageSide = 2048
    private static let maxPayloadCharacters = 4096

    static func image(for text: String, scale: CGFloat = 10) -> UIImage? {
        guard !text.isEmpty, text.utf8.count <= maxPayloadCharacters else { return nil }
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(text.utf8)
        filter.correctionLevel = "M"
        guard let output = filter.outputImage else { return nil }
        let transformed = output.transformed(by: CGAffineTransform(scaleX: scale, y: scale))
        let context = CIContext()
        guard let cgImage = context.createCGImage(transformed, from: transformed.extent) else { return nil }
        return UIImage(cgImage: cgImage)
    }

    /// Bounded decode: remote gateways control the base64 payload, so cap the
    /// encoded/decoded size and reject extreme pixel dimensions before decoding.
    static func image(fromData data: Data) -> UIImage? {
        guard !data.isEmpty, data.count <= maxImageBytes,
              let source = CGImageSourceCreateWithData(data as CFData, nil),
              let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let width = properties[kCGImagePropertyPixelWidth] as? NSNumber,
              let height = properties[kCGImagePropertyPixelHeight] as? NSNumber,
              width.intValue > 0, height.intValue > 0,
              max(width.intValue, height.intValue) <= maxImageSide,
              let cgImage = CGImageSourceCreateImageAtIndex(source, 0, nil) else { return nil }
        return UIImage(cgImage: cgImage)
    }

    static func image(from payload: String, scale: CGFloat = 10) -> UIImage? {
        let trimmed = payload.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        if let comma = trimmed.firstIndex(of: ","), trimmed.hasPrefix("data:") {
            let base64 = String(trimmed[trimmed.index(after: comma)...])
            guard base64.utf8.count <= maxBase64Characters,
                  let data = Data(base64Encoded: base64), let image = image(fromData: data) else { return nil }
            return image
        }
        if let url = URL(string: trimmed), let scheme = url.scheme?.lowercased(),
           scheme == "http" || scheme == "https" {
            return nil // caller loads it through the bounded fetcher
        }
        guard trimmed.utf8.count <= maxBase64Characters else { return nil }
        if let data = Data(base64Encoded: trimmed), let image = image(fromData: data) {
            return image
        }
        return image(for: trimmed, scale: scale)
    }

    static func remoteImageURL(from payload: String) -> URL? {
        let trimmed = payload.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, trimmed.utf8.count <= maxPayloadCharacters,
              trimmed.utf8.allSatisfy({ (33...126).contains($0) && $0 != 92 }),
              let url = URL(string: trimmed), let scheme = url.scheme?.lowercased(),
              scheme == "http" || scheme == "https", let host = url.host, !host.isEmpty,
              url.user == nil, url.password == nil, !HostPolicy.isPrivate(host) else { return nil }
        return url
    }
}

enum OrientationController {
    /// iPads follow the orientations declared in Info.plist in every screen; phones stay
    /// portrait outside the player so the short-drama feed cannot rotate under the user.
    static var defaultMask: UIInterfaceOrientationMask {
        UIDevice.current.userInterfaceIdiom == .pad ? .all : .portrait
    }

    private static var overridden: UIInterfaceOrientationMask?

    static var supported: UIInterfaceOrientationMask {
        get { overridden ?? defaultMask }
        set { overridden = newValue }
    }

    static func lock(_ mask: UIInterfaceOrientationMask) {
        overridden = mask
        apply(mask)
    }

    /// Returns to the device default after the player closes instead of leaving an
    /// iPad locked to the last fullscreen orientation.
    static func restoreDefault() {
        overridden = nil
        apply(defaultMask)
    }

    private static func apply(_ mask: UIInterfaceOrientationMask) {
        if #available(iOS 16.0, *) {
            guard let scene = UIApplication.shared.connectedScenes
                .compactMap({ $0 as? UIWindowScene })
                .first(where: { $0.activationState == .foregroundActive }) ?? UIApplication.shared.connectedScenes
                .compactMap({ $0 as? UIWindowScene }).first else { return }
            let preferences = UIWindowScene.GeometryPreferences.iOS(interfaceOrientations: mask)
            scene.requestGeometryUpdate(preferences)
            scene.keyWindow?.rootViewController?.setNeedsUpdateOfSupportedInterfaceOrientations()
        }
        UIViewController.attemptRotationToDeviceOrientation()
    }

    static func lockLandscape() {
        if UIDevice.current.userInterfaceIdiom == .pad {
            lock(.allButUpsideDown)
        } else {
            lock(.landscapeRight)
        }
    }

    static func lockPortrait() {
        lock(.portrait)
    }
}

struct DocumentPicker: UIViewControllerRepresentable {
    var onPick: ([URL]) -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(onPick: onPick)
    }

    func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
        let types: [UTType] = [.plainText, .text, .data, .sourceCode]
        let picker = UIDocumentPickerViewController(forOpeningContentTypes: types, asCopy: true)
        picker.allowsMultipleSelection = false
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ uiViewController: UIDocumentPickerViewController, context: Context) {}

    final class Coordinator: NSObject, UIDocumentPickerDelegate {
        let onPick: ([URL]) -> Void

        init(onPick: @escaping ([URL]) -> Void) {
            self.onPick = onPick
        }

        func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
            onPick(urls)
        }

        func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) {
            onPick([])
        }
    }
}

enum AppFeedback {
    private struct Submission: Encodable {
        let message: String
        let platform = "ios"
        let device: String
        let version: String
    }

    private struct Receipt: Decodable { let ok: Bool }
    private static let endpoint = URL(string: "https://freeplayer.8a5.cn/feedback.php")!
    private static let transport = HTTPClient()

    static func submit(message: String, device: String, version: String) async throws {
        let text = message.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, text.count <= 2_000 else { throw SourceError("请输入 1–2000 字的反馈") }
        var request = URLRequest(url: endpoint)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONEncoder().encode(Submission(message: text, device: device, version: version))
        let (data, response) = try await transport.send(request, timeout: 20, cookieStore: nil, blockRedirects: true)
        guard (200...299).contains(response.statusCode) else {
            throw SourceError("提交失败（HTTP \(response.statusCode)），请稍后再试")
        }
        guard (try? JSONDecoder().decode(Receipt.self, from: data))?.ok == true else {
            throw SourceError("服务器未确认收到反馈，请稍后重试")
        }
    }

    @MainActor static func openURL(_ url: URL) {
        UIApplication.shared.open(url)
    }
}

enum FpFormat {
    private static let byteFormatter: ByteCountFormatter = {
        let formatter = ByteCountFormatter()
        formatter.allowedUnits = [.useMB, .useGB]
        formatter.countStyle = .file
        return formatter
    }()

    static func bytes(_ value: Int64) -> String {
        byteFormatter.string(fromByteCount: value)
    }
}
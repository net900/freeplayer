import SwiftUI
import WebKit

struct EchChallengeRequest: Identifiable {
    let id = UUID()
    let host: String
    let url: URL
}

/// Presents a real WKWebView for Cloudflare's interactive challenge (JS
/// challenge / Turnstile) and imports the resulting clearance cookies into the
/// fail-closed BoringSSL ECH client. Same-origin traffic goes through a
/// temporary loopback proxy backed by the ECH client, so verification also
/// works when the target domain is unreachable through system DNS/SNI.
@MainActor
final class EchChallengeCenter: ObservableObject {
    static let shared = EchChallengeCenter()
    @Published var challenge: EchChallengeRequest?

    private var waiters: [UUID: CheckedContinuation<Bool, Never>] = [:]
    private var waitTimeouts: [UUID: Task<Void, Never>] = [:]

    private init() {}

    private func validated(host: String, urlString: String) -> (String, URL)? {
        let normalizedHost = host.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard !normalizedHost.isEmpty else { return nil }
        let candidate = URL(string: urlString) ?? URL(string: "https://\(normalizedHost)/")
        guard let url = candidate,
              ["http", "https"].contains(url.scheme?.lowercased() ?? ""),
              url.host?.lowercased() == normalizedHost else { return nil }
        return (normalizedHost, url)
    }

    @discardableResult
    func present(host: String, urlString: String) -> Bool {
        guard let (normalizedHost, url) = validated(host: host, urlString: urlString) else { return false }
        if let current = challenge, current.host == normalizedHost { return true }
        challenge = EchChallengeRequest(host: normalizedHost, url: url)
        return true
    }

    /// Presents the verification sheet and suspends the originating V2 request
    /// until the user completes or closes verification.
    func presentAndWait(host: String, urlString: String) async -> Bool {
        guard let (normalizedHost, url) = validated(host: host, urlString: urlString) else { return false }
        let id = UUID()
        return await withCheckedContinuation { (continuation: CheckedContinuation<Bool, Never>) in
            if let current = challenge, current.host != normalizedHost {
                // Do not replace an in-flight verification for another host.
                continuation.resume(returning: false)
                return
            }
            waiters[id] = continuation
            let timeout = Task { @MainActor [weak self] in
                try? await Task.sleep(nanoseconds: 185_000_000_000)
                guard !Task.isCancelled, let self else { return }
                guard let pending = self.waiters.removeValue(forKey: id) else { return }
                self.waitTimeouts.removeValue(forKey: id)?.cancel()
                if self.challenge?.host == normalizedHost { self.challenge = nil }
                pending.resume(returning: false)
            }
            waitTimeouts[id] = timeout
            if let current = challenge, current.host == normalizedHost { return }
            challenge = EchChallengeRequest(host: normalizedHost, url: url)
        }
    }

    @discardableResult
    func complete(host: String, cookies: [String: String]) -> Bool {
        let normalized = host.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if !cookies.isEmpty {
            V2EchClient.shared.importCookies(host: normalized, values: cookies)
        }
        // Only a real Cloudflare clearance cookie can satisfy the pending
        // request; unrelated cookies would just re-trigger the challenge.
        guard V2EchClient.shared.hasClearance(host: normalized) else {
            return false
        }
        challenge = nil
        resumeWaiters(true)
        return true
    }

    func dismiss() {
        challenge = nil
        resumeWaiters(false)
    }

    private func resumeWaiters(_ ok: Bool) {
        let pending = waiters
        let timers = waitTimeouts
        waiters.removeAll()
        waitTimeouts.removeAll()
        for timer in timers.values { timer.cancel() }
        for continuation in pending.values {
            continuation.resume(returning: ok)
        }
    }
}

struct EchVerifyView: View {
    @ObservedObject var center: EchChallengeCenter
    @Environment(\.dismiss) private var dismiss
    @State private var loading = true
    @State private var message = ""
    @State private var webError = ""
    @State private var reloadToken = UUID()
    @State private var saving = false
    @State private var proxy: EchChallengeProxyServer?
    @State private var localURL: URL?
    @State private var dataStore = WKWebsiteDataStore.nonPersistent()

    var body: some View {
        VStack(spacing: 0) {
            FpSheetHeader(title: "安全验证",
                          subtitle: center.challenge?.host ?? "",
                          onClose: { close() })
            if let challenge = center.challenge {
                ZStack {
                    if let localURL {
                        EchWebView(url: localURL, reloadToken: reloadToken,
                                   loading: $loading, failure: $webError,
                                   dataStore: dataStore,
                                   targetHost: challenge.host,
                                   proxyBase: proxy?.baseURLString)
                            .frame(maxWidth: .infinity, maxHeight: .infinity)
                    }
                    if loading || localURL == nil {
                        ProgressView("正在加载验证页面…")
                            .tint(FpColor.accent)
                            .padding(FpSpacing.x4)
                            .background(FpColor.surfaceRaised,
                                        in: RoundedRectangle(cornerRadius: FpRadius.md, style: .continuous))
                    } else if !webError.isEmpty {
                        VStack(spacing: FpSpacing.x3) {
                            Text("验证页面加载失败")
                                .fpFont(.body).fontWeight(.semibold)
                                .foregroundStyle(FpColor.text)
                            Text(webError)
                                .fpFont(.micro).foregroundStyle(FpColor.text3)
                                .multilineTextAlignment(.center)
                            Button("重新加载") {
                                webError = ""
                                message = ""
                                loading = true
                                if proxy == nil {
                                    startProxy(challenge)
                                } else {
                                    reloadToken = UUID()
                                }
                            }
                            .buttonStyle(FpPrimaryButtonStyle(compact: true))
                        }
                        .padding(FpSpacing.x4)
                        .background(FpColor.surfaceRaised,
                                    in: RoundedRectangle(cornerRadius: FpRadius.md, style: .continuous))
                        .padding(FpSpacing.x4)
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .layoutPriority(1)
                if !message.isEmpty {
                    Text(message)
                        .fpFont(.micro).foregroundStyle(FpColor.danger)
                        .padding(.horizontal, FpSpacing.x4)
                        .padding(.vertical, FpSpacing.x2)
                }
                HStack(spacing: FpSpacing.x2) {
                    Text("如出现 Cloudflare 人机验证，请在页面中手动完成")
                        .fpFont(.micro).foregroundStyle(FpColor.text3)
                    Spacer(minLength: 4)
                    Button(saving ? "正在保存…" : "完成验证") { finish(challenge) }
                        .buttonStyle(FpPrimaryButtonStyle(compact: true))
                        .disabled(saving)
                }
                .padding(.horizontal, FpSpacing.x4)
                .padding(.vertical, FpSpacing.x3)
            } else {
                FpStateView(icon: FpIcons.warning, title: "验证页面已关闭")
            }
        }
        .background(FpCanvas())
        .onAppear {
            if let challenge = center.challenge { startProxy(challenge) }
        }
        .onDisappear {
            proxy?.stop()
            proxy = nil
            // Interactive sheet dismissal writes the item binding to nil without
            // calling close(); always release any suspended source operation.
            center.dismiss()
        }
    }

    private func close() {
        proxy?.stop()
        proxy = nil
        center.dismiss()
        dismiss()
    }

    private func startProxy(_ challenge: EchChallengeRequest) {
        guard proxy == nil else { return }
        let server = EchChallengeProxyServer(host: challenge.host, url: challenge.url)
        let challengeCenter = center
        server.onVerified = {
            Task { @MainActor in
                if challengeCenter.complete(host: challenge.host, cookies: [:]) {
                    dismiss()
                }
            }
        }
        do {
            localURL = try server.start()
            proxy = server
            loading = true
        } catch {
            // Keep the direct fallback free of a dead loopback proxy base.
            server.stop()
            proxy = nil
            localURL = challenge.url
            loading = false
            webError = ""
            reloadToken = UUID()
            message = (error as? SourceError)?.message ?? "验证代理启动失败，请重试"
        }
    }

    private func finish(_ challenge: EchChallengeRequest) {
        guard !saving else { return }
        saving = true
        message = ""
        let host = challenge.host.lowercased()
        if V2EchClient.shared.hasClearance(host: host) {
            saving = false
            if center.complete(host: challenge.host, cookies: [:]) {
                dismiss()
            } else {
                message = "尚未获取到验证 Cookie，请等待页面验证完成后再试"
            }
            return
        }
        dataStore.httpCookieStore.getAllCookies { cookies in
            var values: [String: String] = [:]
            for cookie in cookies {
                let domain = cookie.domain
                    .trimmingCharacters(in: CharacterSet(charactersIn: "."))
                    .lowercased()
                let local = domain == "127.0.0.1" || domain == "localhost"
                guard local || domain == host || host.hasSuffix("." + domain) || domain.hasSuffix("." + host) else {
                    continue
                }
                let name = cookie.name.trimmingCharacters(in: .whitespacesAndNewlines)
                let value = cookie.value.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !name.isEmpty, !value.isEmpty else { continue }
                values[name] = value
            }
            Task { @MainActor in
                saving = false
                if center.complete(host: challenge.host, cookies: values) {
                    dismiss()
                } else {
                    message = "尚未获取到验证 Cookie，请等待页面验证完成后再试"
                }
            }
        }
    }
}

private struct EchWebView: UIViewRepresentable {
    let url: URL
    let reloadToken: UUID
    @Binding var loading: Bool
    @Binding var failure: String
    let dataStore: WKWebsiteDataStore
    let targetHost: String
    let proxyBase: String?

    func makeCoordinator() -> Coordinator {
        Coordinator(loading: $loading, failure: $failure,
                    targetHost: targetHost, proxyBase: proxyBase)
    }

    func makeUIView(context: Context) -> WKWebView {
        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = dataStore
        configuration.preferences.javaScriptCanOpenWindowsAutomatically = true
        configuration.defaultWebpagePreferences.allowsContentJavaScript = true
        configuration.allowsInlineMediaPlayback = true
        let view = WKWebView(frame: .zero, configuration: configuration)
        view.customUserAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        view.navigationDelegate = context.coordinator
        view.uiDelegate = context.coordinator
        view.isOpaque = false
        view.backgroundColor = .clear
        context.coordinator.loadedURL = url
        context.coordinator.loadedToken = reloadToken
        view.load(URLRequest(url: url))
        return view
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {
        context.coordinator.targetHost = targetHost.lowercased()
        context.coordinator.proxyBase = proxyBase
        guard context.coordinator.loadedURL != url || context.coordinator.loadedToken != reloadToken else { return }
        context.coordinator.loadedURL = url
        context.coordinator.loadedToken = reloadToken
        uiView.load(URLRequest(url: url))
    }

    final class Coordinator: NSObject, WKNavigationDelegate, WKUIDelegate {
        var loading: Binding<Bool>
        var failure: Binding<String>
        var targetHost: String
        var proxyBase: String?
        var loadedURL: URL?
        var loadedToken: UUID?

        init(loading: Binding<Bool>, failure: Binding<String>, targetHost: String, proxyBase: String?) {
            self.loading = loading
            self.failure = failure
            self.targetHost = targetHost.lowercased()
            self.proxyBase = proxyBase
        }

        private func localURL(for original: URL) -> URL? {
            guard let base = proxyBase, !targetHost.isEmpty,
                  let scheme = original.scheme?.lowercased(),
                  scheme == "http" || scheme == "https",
                  original.host?.lowercased() == targetHost else { return nil }
            var path = URLComponents(url: original, resolvingAgainstBaseURL: false)?.percentEncodedPath ?? ""
            if path.isEmpty { path = "/" }
            if let query = URLComponents(url: original, resolvingAgainstBaseURL: false)?.percentEncodedQuery, !query.isEmpty { path += "?" + query }
            return URL(string: base + path)
        }

        func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction,
                     decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
            if let url = navigationAction.request.url,
               navigationAction.targetFrame?.isMainFrame != false,
               let local = localURL(for: url), local != url {
                webView.load(URLRequest(url: local))
                decisionHandler(.cancel)
                return
            }
            decisionHandler(.allow)
        }

        func webView(_ webView: WKWebView, didStartProvisionalNavigation navigation: WKNavigation!) {
            loading.wrappedValue = true
        }

        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
            loading.wrappedValue = false
            failure.wrappedValue = ""
        }

        func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
            loading.wrappedValue = false
            failure.wrappedValue = error.localizedDescription
        }

        func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!,
                     withError error: Error) {
            loading.wrappedValue = false
            failure.wrappedValue = error.localizedDescription
        }

        // Cloudflare Turnstile may open a helper popup. Keep navigation inside
        // this sheet instead of silently dropping target=_blank clicks.
        func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration,
                     for navigationAction: WKNavigationAction,
                     windowFeatures: WKWindowFeatures) -> WKWebView? {
            guard let url = navigationAction.request.url,
                  let scheme = url.scheme?.lowercased(), scheme == "http" || scheme == "https" else {
                return nil
            }
            if let local = localURL(for: url), local != url {
                webView.load(URLRequest(url: local))
            } else if url.host?.lowercased() == targetHost {
                webView.load(URLRequest(url: url))
            }
            return nil
        }
    }
}

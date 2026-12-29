import Foundation
import SwiftUI
import WebKit
import Security

struct EchChallengeRequest: Identifiable {
    let id = UUID()
    let host: String
    let url: URL
    let userAgent: String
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
    func present(host: String, urlString: String, userAgent: String = "") -> Bool {
        guard let (normalizedHost, url) = validated(host: host, urlString: urlString) else { return false }
        if let current = challenge, current.host == normalizedHost { return true }
        challenge = EchChallengeRequest(host: normalizedHost, url: url, userAgent: userAgent)
        return true
    }

    /// Presents the verification sheet and suspends the originating V2 request
    /// until the user completes or closes verification.
    func presentAndWait(host: String, urlString: String, userAgent: String = "") async -> Bool {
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
            challenge = EchChallengeRequest(host: normalizedHost, url: url, userAgent: userAgent)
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
        dismiss(id: nil)
    }

    /// Ignore a late sheet teardown from a previous verification. Retry can
    /// present a new challenge before the old sheet's onDisappear runs.
    func dismiss(id: UUID?) {
        if let id, challenge?.id != id { return }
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

/// Ensures a one-shot barrier callback runs exactly once even when the
/// WebKit cache removal completion and the 1.5 s safety timeout race.
private final class EchBarrierOnce {
    private let lock = NSLock()
    private var done = false

    func run(_ block: @escaping () -> Void) {
        lock.lock()
        if done {
            lock.unlock()
            return
        }
        done = true
        lock.unlock()
        block()
    }
}

struct EchVerifyView: View {
    @ObservedObject var center: EchChallengeCenter
    var challengeID: UUID? = nil
    @Environment(\.dismiss) private var dismiss
    @State private var loading = true
    @State private var message = ""
    @State private var webError = ""
    @State private var reloadToken = UUID()
    @State private var saving = false
    @State private var proxy: EchConnectProxyServer?
    @State private var localURL: URL?
    @State private var presentedID: UUID?
    @State private var pollTask: Task<Void, Never>?
    @State private var webHandle = EchWebViewHandle()
    private let dataStore = WKWebsiteDataStore.default()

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
                                   userAgent: challenge.userAgent,
                                   pinnedCertificate: proxy?.certificateDER,
                                   handle: webHandle)
                            .frame(maxWidth: .infinity, maxHeight: .infinity)
                        if loading {
                            VStack {
                                HStack(spacing: FpSpacing.x2) {
                                    ProgressView().controlSize(.small).tint(FpColor.accent)
                                    Text("正在加载验证页面…")
                                        .fpFont(.micro)
                                        .foregroundStyle(FpColor.text2)
                                }
                                .padding(.horizontal, FpSpacing.x3)
                                .padding(.vertical, FpSpacing.x2)
                                .background(FpColor.surfaceRaised, in: Capsule())
                                .padding(.top, FpSpacing.x2)
                                Spacer()
                            }
                            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
                            .allowsHitTesting(false)
                        }
                        if !loading && !webError.isEmpty {
                            verifyErrorCard(title: "验证页面加载失败",
                                            detail: webError) { reloadProxy(challenge) }
                        }
                    } else if message.isEmpty {
                        ProgressView("正在加载验证页面…")
                            .tint(FpColor.accent)
                            .padding(FpSpacing.x4)
                            .background(FpColor.surfaceRaised,
                                        in: RoundedRectangle(cornerRadius: FpRadius.md, style: .continuous))
                    } else {
                        verifyErrorCard(title: "验证页面加载失败",
                                        detail: message) { reloadProxy(challenge) }
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .layoutPriority(1)
                if !message.isEmpty && localURL != nil {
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
            presentedID = challengeID ?? center.challenge?.id
            if let challenge = center.challenge, challenge.id == presentedID {
                Task { @MainActor in
                    // Drop the rejected clearance before the WebView navigates,
                    // otherwise the challenge request replays it and the poll
                    // treats the stale cookie as a completed verification.
                    await clearStaleClearance(challenge.host)
                    guard center.challenge?.id == challenge.id else { return }
                    startProxy(challenge)
                    startClearancePoll(challenge)
                }
            }
        }
        .onDisappear {
            pollTask?.cancel()
            pollTask = nil
            proxy?.stop()
            proxy = nil
            fp_wk_clear_ech_proxy(Unmanaged.passUnretained(dataStore).toOpaque())
            // Interactive sheet dismissal writes the item binding to nil without
            // calling close(); release the waiter only if this sheet still owns it.
            center.dismiss(id: presentedID ?? challengeID)
        }
    }

    @ViewBuilder
    private func verifyErrorCard(title: String, detail: String,
                                 retry: @escaping () -> Void) -> some View {
        VStack(spacing: FpSpacing.x3) {
            Text(title)
                .fpFont(.body).fontWeight(.semibold)
                .foregroundStyle(FpColor.text)
            Text(detail)
                .fpFont(.micro).foregroundStyle(FpColor.text3)
                .multilineTextAlignment(.center)
            Button("重新加载", action: retry)
                .buttonStyle(FpPrimaryButtonStyle(compact: true))
        }
        .padding(FpSpacing.x4)
        .background(FpColor.surfaceRaised,
                    in: RoundedRectangle(cornerRadius: FpRadius.md, style: .continuous))
        .padding(FpSpacing.x4)
    }

    private func reloadProxy(_ challenge: EchChallengeRequest) {
        webError = ""
        message = ""
        loading = true
        proxy?.stop()
        proxy = nil
        fp_wk_clear_ech_proxy(Unmanaged.passUnretained(dataStore).toOpaque())
        localURL = nil
        startProxy(challenge, replacing: true)
    }

    private func close() {
        proxy?.stop()
        proxy = nil
        fp_wk_clear_ech_proxy(Unmanaged.passUnretained(dataStore).toOpaque())
        center.dismiss(id: presentedID ?? challengeID)
        dismiss()
    }

    /// Cloudflare's managed challenge finishes in the page by itself. Poll the
    /// WebView cookie store and close the sheet as soon as cf_clearance exists,
    /// matching the Android verification poll. The manual button stays for the
    /// interactive Turnstile fallback.
    private func startClearancePoll(_ challenge: EchChallengeRequest) {
        pollTask?.cancel()
        pollTask = Task { @MainActor in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 500_000_000)
                guard !Task.isCancelled else { return }
                guard center.challenge?.id == challenge.id else { return }
                let cookies = await hostCookies(challenge.host)
                let cleared = cookies.contains { $0.key.lowercased() == "cf_clearance" && !$0.value.isEmpty }
                guard cleared else { continue }
                // A challenge script can mint cf_clearance before the page is
                // actually through. Close only after the document itself has
                // left the Cloudflare interstitial, matching automatic JS pass.
                guard await webHandle.pageLeftChallenge() else { continue }
                if center.complete(host: challenge.host, cookies: cookies) {
                    dismiss()
                    return
                }
            }
        }
    }

    private func clearStaleClearance(_ host: String) async {
        let cookies: [HTTPCookie] = await withCheckedContinuation { continuation in
            dataStore.httpCookieStore.getAllCookies { continuation.resume(returning: $0) }
        }
        let normalized = host.lowercased()
        for cookie in cookies where cookie.name.lowercased() == "cf_clearance" {
            let domain = cookie.domain
                .trimmingCharacters(in: CharacterSet(charactersIn: "."))
                .lowercased()
            guard domain == normalized || normalized.hasSuffix("." + domain) || domain.hasSuffix("." + normalized) else {
                continue
            }
            await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
                dataStore.httpCookieStore.delete(cookie) { continuation.resume() }
            }
        }
    }

    private func hostCookies(_ host: String) async -> [String: String] {
        await withCheckedContinuation { continuation in
            dataStore.httpCookieStore.getAllCookies { cookies in
                var values: [String: String] = [:]
                let normalized = host.lowercased()
                for cookie in cookies {
                    let domain = cookie.domain
                        .trimmingCharacters(in: CharacterSet(charactersIn: "."))
                        .lowercased()
                    guard domain == normalized || normalized.hasSuffix("." + domain) || domain.hasSuffix("." + normalized) else {
                        continue
                    }
                    let name = cookie.name.trimmingCharacters(in: .whitespacesAndNewlines)
                    let value = cookie.value.trimmingCharacters(in: .whitespacesAndNewlines)
                    guard !name.isEmpty, !value.isEmpty else { continue }
                    values[name] = value
                }
                continuation.resume(returning: values)
            }
        }
    }

    private func startProxy(_ challenge: EchChallengeRequest, replacing: Bool = false) {
        guard replacing || proxy == nil else { return }
        proxy?.stop()
        proxy = nil
        do {
            let server = try EchConnectProxyServer(host: challenge.host, url: challenge.url)
            let challengeCenter = center
            server.onVerified = {
                Task { @MainActor in
                    if challengeCenter.complete(host: challenge.host, cookies: [:]) {
                        dismiss()
                    }
                }
            }
            let target = try server.start()
            proxy = server
            loading = true
            challenge.host.withCString { hostPointer in
                fp_wk_set_ech_proxy(Unmanaged.passUnretained(dataStore).toOpaque(),
                                    server.port, hostPointer)
            }
            // Give WebKit a network-process barrier to apply
            // proxyConfigurations and drop cached challenge state before
            // navigating to the real HTTPS origin. Wait at least 50 ms after
            // cache removal, and fall through after 1.5 s so a stuck callback
            // cannot leave the sheet loading forever (same barrier policy as
            // LinDo's local gateway verification).
            let cacheTypes: Set<String> = [
                WKWebsiteDataTypeFetchCache, WKWebsiteDataTypeDiskCache,
                WKWebsiteDataTypeMemoryCache,
            ]
            let barrierStart = CFAbsoluteTimeGetCurrent()
            let barrierOnce = EchBarrierOnce()
            let applyTarget: () -> Void = {
                barrierOnce.run {
                    Task { @MainActor in
                        guard proxy === server, center.challenge?.host == challenge.host else { return }
                        if let scheme = target.scheme?.lowercased(), scheme == "https" {
                            localURL = target
                        } else {
                            localURL = URL(string: "https://\(challenge.host)/")
                        }
                        reloadToken = UUID()
                        loading = true
                        webError = ""
                    }
                }
            }
            DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) { applyTarget() }
            dataStore.removeData(ofTypes: cacheTypes, modifiedSince: .distantPast) {
                let elapsed = CFAbsoluteTimeGetCurrent() - barrierStart
                let delay = max(0, 0.05 - elapsed)
                DispatchQueue.main.asyncAfter(deadline: .now() + delay) { applyTarget() }
            }
        } catch {
            proxy?.stop()
            proxy = nil
            fp_wk_clear_ech_proxy(Unmanaged.passUnretained(dataStore).toOpaque())
            localURL = nil
            loading = false
            webError = ""
            message = (error as? SourceError)?.message ?? "验证代理启动失败，请重试"
        }
    }

    private func finish(_ challenge: EchChallengeRequest) {
        guard !saving else { return }
        saving = true
        message = ""
        Task { @MainActor in
            let leftChallenge = await webHandle.pageLeftChallenge()
            let values = await hostCookies(challenge.host)
            saving = false
            guard leftChallenge else {
                message = "页面仍在验证中，请等待自动通过，或完成页面中的人机验证"
                return
            }
            if center.complete(host: challenge.host, cookies: values) {
                dismiss()
            } else {
                message = "尚未获取到验证 Cookie，请等待页面验证完成后再试"
            }
        }
    }
}

/// Lets the verification sheet ask the live page whether Cloudflare's
/// interstitial is still showing. Automatic JS success navigates away from it.
final class EchWebViewHandle {
    weak var webView: WKWebView?

    func pageLeftChallenge() async -> Bool {
        guard let webView else { return false }
        let state = try? await webView.evaluateJavaScript(Self.challengeProbe)
        return (state as? String) == "ok"
    }

    private static let challengeProbe = """
        (function () {
          var title = (document.title || '').toLowerCase();
          var body = document.body ? (document.body.innerText || '').toLowerCase() : '';
          var widget = document.querySelector(
            '#challenge-running, #challenge-stage, #challenge-form, iframe[src*="challenges.cloudflare.com"]'
          ) !== null;
          var interstitial = title.indexOf('just a moment') >= 0 || title.indexOf('attention required') >= 0 ||
              body.indexOf('just a moment') >= 0 || body.indexOf('verify you are human') >= 0 ||
              body.indexOf('performing security verification') >= 0 ||
              body.indexOf('checking if the site connection is secure') >= 0 ||
              body.indexOf('needs to review the security of your connection') >= 0 ||
              body.indexOf('attention required! | cloudflare') >= 0;
          if (widget || interstitial) {
            return 'challenge';
          }
          if (!document.body || body.length < 8) { return 'challenge'; }
          return 'ok';
        })();
        """
}

private struct EchWebView: UIViewRepresentable {
    let url: URL
    let reloadToken: UUID
    @Binding var loading: Bool
    @Binding var failure: String
    let dataStore: WKWebsiteDataStore
    let targetHost: String
    let userAgent: String
    let pinnedCertificate: Data?
    let handle: EchWebViewHandle

    func makeCoordinator() -> Coordinator {
        Coordinator(loading: $loading, failure: $failure,
                    targetHost: targetHost, pinnedCertificate: pinnedCertificate,
                    handle: handle)
    }

    func makeUIView(context: Context) -> WKWebView {
        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = dataStore
        configuration.preferences.javaScriptCanOpenWindowsAutomatically = true
        configuration.defaultWebpagePreferences.allowsContentJavaScript = true
        configuration.allowsInlineMediaPlayback = true
        let view = WKWebView(frame: .zero, configuration: configuration)
        if !userAgent.isEmpty {
            view.customUserAgent = userAgent
        }
        handle.webView = view
        view.navigationDelegate = context.coordinator
        view.uiDelegate = context.coordinator
        view.isOpaque = false
        view.backgroundColor = .clear
        context.coordinator.loadedURL = url
        context.coordinator.loadedToken = reloadToken
        context.coordinator.sslRetried = false
        view.load(URLRequest(url: url))
        return view
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {
        handle.webView = uiView
        context.coordinator.targetHost = targetHost.lowercased()
        context.coordinator.pinnedCertificate = pinnedCertificate
        guard context.coordinator.loadedURL != url || context.coordinator.loadedToken != reloadToken else { return }
        context.coordinator.loadedURL = url
        context.coordinator.loadedToken = reloadToken
        context.coordinator.sslRetried = false
        uiView.load(URLRequest(url: url))
    }

    final class Coordinator: NSObject, WKNavigationDelegate, WKUIDelegate {
        var loading: Binding<Bool>
        var failure: Binding<String>
        var targetHost: String
        var pinnedCertificate: Data?
        var loadedURL: URL?
        var loadedToken: UUID?
        var sslRetried = false
        let handle: EchWebViewHandle

        init(loading: Binding<Bool>, failure: Binding<String>, targetHost: String,
             pinnedCertificate: Data?, handle: EchWebViewHandle) {
            self.loading = loading
            self.failure = failure
            self.targetHost = targetHost.lowercased()
            self.pinnedCertificate = pinnedCertificate
            self.handle = handle
        }

        func webView(_ webView: WKWebView, didReceive challenge: URLAuthenticationChallenge,
                     completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
            let space = challenge.protectionSpace
            if space.authenticationMethod == NSURLAuthenticationMethodServerTrust,
               !space.isProxy(),
               space.port == 443,
               space.host.lowercased() == targetHost,
               let trust = space.serverTrust,
               let pinned = pinnedCertificate,
               Self.leafCertificateDER(from: trust) == pinned {
                // Only trust the exact short-lived certificate minted by the
                // loopback proxy for this host; it stays pinned for the sheet.
                completionHandler(.useCredential, URLCredential(trust: trust))
                return
            }
            completionHandler(.performDefaultHandling, nil)
        }

        private static func leafCertificateDER(from trust: SecTrust) -> Data? {
            guard let chain = SecTrustCopyCertificateChain(trust) as? [SecCertificate],
                  let leaf = chain.first else { return nil }
            return SecCertificateCopyData(leaf) as Data
        }

        func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction,
                     decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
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
            handleFailure(error, webView: webView)
        }

        func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!,
                     withError error: Error) {
            handleFailure(error, webView: webView)
        }

        private func handleFailure(_ error: Error, webView: WKWebView) {
            let nsError = error as NSError
            let sslCodes: Set<Int> = [-1200, -1201, -1202, -1203, -1204, -1205, -1206]
            let sslFailure = nsError.domain == NSURLErrorDomain
                && (sslCodes.contains(nsError.code)
                    || nsError.localizedDescription.lowercased().contains("ssl"))
            if sslFailure, !sslRetried {
                // WebKit can race the proxy configuration barrier on the very
                // first navigation. Retry once automatically before surfacing
                // an error to the user.
                sslRetried = true
                loading.wrappedValue = true
                failure.wrappedValue = ""
                // A provisional failure leaves no committed document, so
                // reload() is a no-op and the spinner never clears. Load the
                // original verification URL again.
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) { [weak self, weak webView] in
                    guard let webView else { return }
                    if let url = self?.loadedURL {
                        webView.load(URLRequest(url: url))
                    } else {
                        webView.reload()
                    }
                }
                return
            }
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
            if url.host?.lowercased() == targetHost
                || url.host?.lowercased() == "challenges.cloudflare.com" {
                webView.load(URLRequest(url: url))
            }
            return nil
        }
    }
}

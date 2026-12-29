import Foundation
import UIKit
import WebKit

/// Detects a Cloudflare challenge on a source response, matching the Android
/// ECH transport so plain URLSession sources can request manual verification.
enum CloudflareChallenge {
    static let fallbackUserAgent =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1"

    static func matches(_ response: HTTPURLResponse, data: Data) -> Bool {
        if response.value(forHTTPHeaderField: "cf-mitigated")?.lowercased() == "challenge" {
            return true
        }
        guard [403, 429, 503].contains(response.statusCode) else { return false }
        let text = String(decoding: data.prefix(64 * 1024), as: UTF8.self).lowercased()
        return text.contains("just a moment") ||
            text.contains("attention required! | cloudflare") ||
            text.contains("challenges.cloudflare.com") ||
            text.contains("cdn-cgi/challenge-platform") ||
            text.contains("__cf_chl") ||
            text.contains("cf-challenge")
    }
}

/// Presents one WKWebView so the user can complete a Cloudflare challenge for
/// a source's own host. A non-persistent data store keeps cookies isolated
/// between sources; only cookies matching the challenged host are returned.
@MainActor
final class CloudflareVerify {
    static let shared = CloudflareVerify()

    private var active: CloudflareVerifyController?

    func verify(url: URL, userAgent: String?, timeout: TimeInterval = 180) async -> [HTTPCookie]? {
        guard active == nil, let host = url.host?.lowercased(), !host.isEmpty,
              let presenter = Self.topViewController() else { return nil }
        let controller = CloudflareVerifyController(
            url: url, host: host, userAgent: userAgent ?? CloudflareChallenge.fallbackUserAgent
        )
        active = controller
        let navigation = UINavigationController(rootViewController: controller)
        navigation.modalPresentationStyle = .pageSheet
        presenter.present(navigation, animated: true)
        let cookies = await controller.run(timeout: timeout)
        if active === controller { active = nil }
        return cookies
    }

    private static func topViewController() -> UIViewController? {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        let scene = scenes.first(where: { $0.activationState == .foregroundActive }) ?? scenes.first
        var top = scene?.windows.first(where: { $0.isKeyWindow })?.rootViewController
            ?? scene?.windows.first?.rootViewController
        while let presented = top?.presentedViewController { top = presented }
        return top
    }
}

@MainActor
final class CloudflareVerifyController: UIViewController {
    private let url: URL
    private let host: String
    private let userAgent: String
    private var webView: WKWebView!
    private var pollTask: Task<Void, Never>?
    private var continuation: CheckedContinuation<[HTTPCookie]?, Never>?
    private var finished = false

    init(url: URL, host: String, userAgent: String) {
        self.url = url
        self.host = host
        self.userAgent = userAgent
        super.init(nibName: nil, bundle: nil)
        title = "安全验证"
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .systemBackground
        navigationItem.leftBarButtonItem = UIBarButtonItem(
            title: "关闭", style: .plain, target: self, action: #selector(close)
        )

        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = WKWebsiteDataStore.nonPersistent()
        let web = WKWebView(frame: .zero, configuration: configuration)
        web.customUserAgent = userAgent
        web.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(web)

        let hint = UILabel()
        hint.text = "如出现 Cloudflare 人机验证，请在此页面手动完成"
        hint.font = .systemFont(ofSize: 12)
        hint.textColor = .secondaryLabel
        hint.textAlignment = .center
        hint.numberOfLines = 0
        hint.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(hint)

        NSLayoutConstraint.activate([
            web.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            web.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            web.topAnchor.constraint(equalTo: view.topAnchor),
            web.bottomAnchor.constraint(equalTo: view.bottomAnchor),
            hint.leadingAnchor.constraint(equalTo: view.leadingAnchor, constant: 12),
            hint.trailingAnchor.constraint(equalTo: view.trailingAnchor, constant: -12),
            hint.bottomAnchor.constraint(equalTo: view.safeAreaLayoutGuide.bottomAnchor, constant: -8),
        ])

        webView = web
        let request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 30)
        web.load(request)
    }

    override func viewDidDisappear(_ animated: Bool) {
        super.viewDidDisappear(animated)
        if isBeingDismissed || isMovingFromParent || navigationController?.isBeingDismissed == true {
            finish(nil)
        }
    }

    func run(timeout: TimeInterval) async -> [HTTPCookie]? {
        loadViewIfNeeded()
        return await withCheckedContinuation { continuation in
            self.continuation = continuation
            self.pollTask = Task { [weak self] in
                let deadline = Date().addingTimeInterval(timeout)
                while !Task.isCancelled, let self, !self.finished {
                    if Date() >= deadline {
                        self.finish(nil)
                        return
                    }
                    await self.probe()
                    try? await Task.sleep(nanoseconds: 800_000_000)
                }
            }
        }
    }

    private func probe() async {
        guard !finished, webView != nil else { return }
        let state = (try? await webView.evaluateJavaScript(Self.challengeProbe)) as? String
        guard state == "ok" else { return }
        let cookies = await allCookies()
        guard cookies.contains(where: { $0.name == "cf_clearance" && Self.matchesHost($0, host) }) else { return }
        finish(Self.hostCookies(cookies, host: host))
    }

    private func allCookies() async -> [HTTPCookie] {
        await withCheckedContinuation { continuation in
            webView.configuration.websiteDataStore.httpCookieStore.getAllCookies { cookies in
                continuation.resume(returning: cookies)
            }
        }
    }

    @objc private func close() {
        finish(nil)
    }

    private func finish(_ cookies: [HTTPCookie]?) {
        guard !finished else { return }
        finished = true
        pollTask?.cancel()
        pollTask = nil
        let pending = continuation
        continuation = nil
        let presenter = navigationController?.presentingViewController ?? presentingViewController
        if presenter != nil {
            dismiss(animated: true) {
                pending?.resume(returning: cookies)
            }
        } else {
            pending?.resume(returning: cookies)
        }
    }

    private static func matchesHost(_ cookie: HTTPCookie, _ host: String) -> Bool {
        let domain = cookie.domain.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "."))
        return !domain.isEmpty && (host == domain || host.hasSuffix("." + domain))
    }

    private static func hostCookies(_ cookies: [HTTPCookie], host: String) -> [HTTPCookie] {
        cookies.filter { matchesHost($0, host) }
    }

    private static let challengeProbe = """
        (function () {
          var title = (document.title || '').toLowerCase();
          var body = document.body ? (document.body.innerText || '').toLowerCase() : '';
          var widget = document.querySelector(
            '#challenge-running, #challenge-stage, iframe[src*="challenges.cloudflare.com"]'
          ) !== null;
          if (widget || title.indexOf('just a moment') >= 0 || title.indexOf('attention required') >= 0 ||
              body.indexOf('just a moment') >= 0 || body.indexOf('attention required! | cloudflare') >= 0) {
            return 'challenge';
          }
          return 'ok';
        })();
        """
}

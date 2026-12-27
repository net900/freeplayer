import SwiftUI
import WebKit

struct EchChallengeRequest: Identifiable {
    let id = UUID()
    let host: String
    let url: URL
}

/// Presents a real WKWebView for Cloudflare's interactive challenge (JS
/// challenge / Turnstile) and imports the resulting clearance cookies into the
/// fail-closed BoringSSL ECH client. This is the iOS counterpart to Android's
/// WebView verification proxy and desktop's browser challenge flow.
final class EchChallengeCenter: ObservableObject {
    static let shared = EchChallengeCenter()
    @Published var challenge: EchChallengeRequest?

    private init() {}

    func present(host: String, urlString: String) {
        let normalizedHost = host.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard !normalizedHost.isEmpty else { return }
        if let current = challenge, current.host == normalizedHost { return }
        let candidate = URL(string: urlString)
            ?? URL(string: "https://\(normalizedHost)/")
        guard let url = candidate,
              ["http", "https"].contains(url.scheme?.lowercased() ?? "") else { return }
        challenge = EchChallengeRequest(host: normalizedHost, url: url)
    }

    func complete(host: String, cookies: [String: String]) {
        guard !cookies.isEmpty else { return }
        V2EchClient.shared.importCookies(host: host, values: cookies)
        challenge = nil
    }

    func dismiss() {
        challenge = nil
    }
}

struct EchVerifyView: View {
    @ObservedObject var center: EchChallengeCenter
    @Environment(\.dismiss) private var dismiss
    @State private var loading = true
    @State private var message = ""
    @State private var saving = false

    var body: some View {
        VStack(spacing: 0) {
            FpSheetHeader(title: "安全验证",
                          subtitle: center.challenge?.host ?? "",
                          onClose: { center.dismiss(); dismiss() })
            if let challenge = center.challenge {
                ZStack {
                    EchWebView(url: challenge.url, loading: $loading)
                    if loading {
                        ProgressView("正在加载验证页面…")
                            .tint(FpColor.accent)
                            .padding(FpSpacing.x4)
                            .background(FpColor.surfaceRaised,
                                        in: RoundedRectangle(cornerRadius: FpRadius.md, style: .continuous))
                    }
                }
                if !message.isEmpty {
                    Text(message)
                        .fpFont(.micro).foregroundStyle(FpColor.danger)
                        .padding(.horizontal, FpSpacing.x4)
                        .padding(.vertical, FpSpacing.x2)
                }
                HStack(spacing: FpSpacing.x2) {
                    Text("请在页面完成验证后点右侧按钮保存验证状态")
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
    }

    private func finish(_ challenge: EchChallengeRequest) {
        guard !saving else { return }
        saving = true
        message = ""
        WKWebsiteDataStore.default().httpCookieStore.getAllCookies { cookies in
            let host = challenge.host.lowercased()
            var values: [String: String] = [:]
            for cookie in cookies {
                let domain = cookie.domain
                    .trimmingCharacters(in: CharacterSet(charactersIn: "."))
                    .lowercased()
                guard domain == host || host.hasSuffix("." + domain) || domain.hasSuffix("." + host) else {
                    continue
                }
                let name = cookie.name.trimmingCharacters(in: .whitespacesAndNewlines)
                let value = cookie.value.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !name.isEmpty, !value.isEmpty else { continue }
                values[name] = value
            }
            Task { @MainActor in
                saving = false
                if values.isEmpty {
                    message = "尚未获取到验证 Cookie，请等待页面验证完成后再试"
                    return
                }
                center.complete(host: challenge.host, cookies: values)
                dismiss()
            }
        }
    }
}

private struct EchWebView: UIViewRepresentable {
    let url: URL
    @Binding var loading: Bool

    func makeCoordinator() -> Coordinator {
        Coordinator(loading: $loading)
    }

    func makeUIView(context: Context) -> WKWebView {
        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = .default()
        let view = WKWebView(frame: .zero, configuration: configuration)
        view.navigationDelegate = context.coordinator
        view.load(URLRequest(url: url))
        return view
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {}

    final class Coordinator: NSObject, WKNavigationDelegate {
        var loading: Binding<Bool>

        init(loading: Binding<Bool>) {
            self.loading = loading
        }

        func webView(_ webView: WKWebView, didStartProvisionalNavigation navigation: WKNavigation!) {
            loading.wrappedValue = true
        }

        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
            loading.wrappedValue = false
        }

        func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
            loading.wrappedValue = false
        }

        func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!,
                     withError error: Error) {
            loading.wrappedValue = false
        }
    }
}

import SwiftUI
import UIKit
import Photos

struct LoginSheet: View {
    let source: any SourceAdapter
    let onSuccess: () -> Void
    let onCancel: () -> Void

    @EnvironmentObject private var registry: SourceRegistry
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL
    @Environment(\.scenePhase) private var scenePhase

    @State private var method = ""
    @State private var qr: LoginQr?
    @State private var qrImage: UIImage?
    @State private var qrStatus = ""
    @State private var qrLoading = false
    @State private var qrError: String?
    @State private var qrExpired = false
    @State private var qrFailure: String?
    @State private var qrUnsupported = false
    @State private var updatingSource = false
    @State private var qrLoadTask: Task<Void, Never>?
    @State private var pollTask: Task<Void, Never>?
    @State private var pollActive = false
    @State private var pollRunID = UUID()
    @State private var pollKick = 0
    @State private var qrAutoRefreshAt = Date.distantPast
    @State private var savingQr = false
    @State private var photoMessage: String?

    @State private var smsSession: BrowserSmsSession?
    @State private var smsCreating = false
    @State private var smsCreationTask: Task<Void, Never>?
    @State private var smsConfirmedAt: Date?
    @State private var smsConfirmedUser: AccountUser?
    @State private var smsStatus = ""
    @State private var smsError: String?
    @State private var loginFinished = false
    @State private var backgroundTaskID: UIBackgroundTaskIdentifier = .invalid

    @State private var fieldValues: [String: String] = [:]
    @State private var customBusy = false
    @State private var fieldError: String?

    /// The adapter currently backing this source id. Updating the source script
    /// replaces `registry.active` with a fresh adapter instance; using the stale
    /// `source` reference after that fails with "source closed" and cancels the
    /// pending login action.
    private var loginSource: (any SourceAdapter) {
        if let active = registry.active, active.record.id == source.record.id { return active }
        return source
    }

    private var auth: AuthInfo? { loginSource.manifest?.auth }
    private var methods: [String] {
        let values = auth?.methodsOrDefault
            ?? (loginSource.supports(Cap.auth) ? ["qrcode", "browser"] : ["qrcode"])
        var out: [String] = []
        var kinds = Set<MethodKind>()
        for value in values {
            let kind = methodKind(for: value)
            if kind == .sms && !loginSource.supportsBrowserSms { continue }
            guard kind != .unsupported else { continue }
            guard kinds.insert(kind).inserted else { continue }
            out.append(value)
        }
        if loginSource.supportsBrowserSms, !kinds.contains(.sms) { out.append("browser_sms") }
        return out.isEmpty ? values : out
    }
    private var flow: LoginFlow? { auth?.login }
    private var isCurrentSource: Bool {
        guard registry.isReady, let active = registry.active else { return false }
        return active.record.id == source.record.id
    }
    private var smsPollKey: String? {
        // Keep polling while the system browser is in front; the login sheet
        // holds a limited background assertion during the handoff.
        guard methodKind == .sms, isCurrentSource, !loginFinished else { return nil }
        return smsSession?.id
    }

    var body: some View {
        VStack(spacing: 0) {
            FpSheetHeader(title: "登录", subtitle: loginSource.record.name, onClose: closeLogin)
            if methods.count > 1 {
                FpTabRow(
                    titles: methods.map(methodTitle),
                    selected: Binding(
                        get: { max(0, methods.firstIndex(of: method) ?? 0) },
                        set: { index in
                            if methods.indices.contains(index) { select(methods[index]) }
                        }
                    )
                )
            }
            ScrollView {
                VStack(spacing: FpSpacing.x5) {
                    if let description = flow?.description, !description.isEmpty {
                        Text(description).fpFont(.body).foregroundStyle(FpColor.text2)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(.horizontal, FpSpacing.x4)
                    }
                    switch methodKind {
                    case .qr:
                        qrSection
                    case .sms:
                        smsSection
                    case .custom:
                        customSection
                    case .unsupported:
                        if method.isEmpty && !methods.isEmpty {
                            FpLoadingView(text: "正在准备登录…")
                        } else {
                            FpStateView(icon: FpIcons.lock, title: "该源没有可用的登录方式",
                                        message: "请切换内容源，或稍后再试。", actionTitle: "关闭", action: closeLogin)
                        }
                    }
                }
                .padding(.vertical, FpSpacing.x5)
                .frame(maxWidth: 520)
                .frame(maxWidth: .infinity)
            }
            .id(method)
            .scrollDismissesKeyboard(.interactively)
        }
        .background(FpCanvas())
        .task {
            if method.isEmpty, let first = methods.first { select(first) }
        }
        // A browser return only foregrounds the app. Never read the returned URL or build a session from it.
        .task(id: smsPollKey) {
            if let key = smsPollKey { await pollBrowserSms(sessionId: key) }
        }
        .onChange(of: isCurrentSource) { current in
            // A script update briefly puts the registry into .loading while it
            // swaps adapters for the same source id; keep the sheet alive.
            if !current && !updatingSource { closeLogin() }
        }
        .onChange(of: scenePhase) { phase in
            if phase == .active {
                endLoginBackgroundTask()
                if methodKind == .qr, !qrLoading, !loginFinished {
                    if qrExpired, qr != nil {
                        // Returning to an expired code should show a fresh QR
                        // instead of a dead-end screen.
                        qrAutoRefreshAt = Date.distantPast
                        requestQr()
                    } else if let token = qr?.token {
                        if pollActive {
                            // Wake the existing loop without cancelling an in-flight
                            // status check that may already carry a confirmed login.
                            pollKick += 1
                        } else {
                            startPolling(token: token, immediate: true)
                        }
                    }
                }
            } else if !loginFinished {
                // Start the assertion as soon as the app leaves active so a
                // scan-and-confirm while another app is open is still polled.
                beginLoginBackgroundTask()
            }
        }
        .onDisappear {
            endLoginBackgroundTask()
            // Swiping the native sheet away must also clear the pending gated action.
            guard !loginFinished else { return }
            cancelLoginWork()
            onCancel()
        }
    }

    // MARK: - qr

    private var qrSection: some View {
        VStack(spacing: FpSpacing.x3) {
            if let error = qrError {
                FpStateView(
                    icon: FpIcons.warning,
                    title: qrUnsupported ? "登录脚本需要更新" : "二维码加载失败",
                    message: error,
                    actionTitle: qrUnsupported && !loginSource.record.packageUrl.isEmpty
                        ? (updatingSource ? "正在更新…" : "更新源") : "重试",
                    action: {
                        if qrUnsupported, !loginSource.record.packageUrl.isEmpty {
                            updateSourceAndRetry()
                        } else {
                            requestQr()
                        }
                    }
                )
            } else if let qr {
                if qrExpired {
                    FpStateView(icon: FpIcons.qr, title: "二维码已过期", actionTitle: "刷新二维码", action: requestQr)
                } else if let failure = qrFailure {
                    FpStateView(icon: FpIcons.warning, title: "登录未完成", message: failure,
                                actionTitle: "刷新二维码", action: requestQr)
                } else if let qrImage {
                    Color.white.aspectRatio(1, contentMode: .fit)
                        .overlay {
                            Image(uiImage: qrImage).interpolation(.none)
                                .resizable().scaledToFit().padding(FpSpacing.x4)
                        }
                        .frame(maxWidth: 240)
                        .accessibilityLabel("登录二维码")
                    Text(qr.copywriting.isEmpty ? "使用手机 App 扫码登录" : qr.copywriting)
                        .fpFont(.body).foregroundStyle(FpColor.text2).multilineTextAlignment(.center)
                    if !qrStatus.isEmpty {
                        Text(qrStatus).fpFont(.body).foregroundStyle(FpColor.accent)
                            .multilineTextAlignment(.center)
                    }
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: FpSpacing.x3) { qrActions(qr, image: qrImage) }
                        VStack(spacing: FpSpacing.x1) { qrActions(qr, image: qrImage) }
                    }
                    if let photoMessage {
                        Text(photoMessage).fpFont(.body).foregroundStyle(FpColor.text2)
                            .multilineTextAlignment(.center)
                    }
                }
            } else {
                FpLoadingView(text: "正在加载二维码…")
                    .frame(minHeight: 160)
            }
        }
        .padding(.horizontal, FpSpacing.x4)
    }

    @ViewBuilder private func qrActions(_ qr: LoginQr, image: UIImage) -> some View {
        Button {
            Task { await saveQr(image, token: qr.token) }
        } label: {
            Label(savingQr ? "正在保存…" : "保存到相册", systemImage: FpIcons.save)
                .frame(minHeight: 32)
        }
        .loginPrimary()
        .disabled(savingQr)
        .accessibilityLabel("保存到相册")
        .accessibilityValue(savingQr ? "正在保存" : "")
        Button("刷新二维码", action: requestQr)
            .buttonStyle(FpGhostButtonStyle()).disabled(savingQr)
    }

    private func requestQr() {
        guard isCurrentSource, !loginFinished, !qrLoading else { return }
        pollTask?.cancel()
        pollTask = nil
        pollRunID = UUID()
        pollActive = false
        qrLoading = true
        qrError = nil
        qrUnsupported = false
        qrExpired = false
        qrFailure = nil
        qr = nil
        qrImage = nil
        qrStatus = ""
        photoMessage = nil
        qrLoadTask = Task { @MainActor in
            do {
                let value = try await loginSource.loginQr()
                try Task.checkCancellation()
                let image = try await Self.loadQrImage(value)
                guard !Task.isCancelled, methodKind == .qr, isCurrentSource else { return }
                qr = value
                qrImage = image
                qrLoading = false
                startPolling(token: value.token)
            } catch {
                guard !Task.isCancelled, methodKind == .qr, isCurrentSource else { return }
                qrLoading = false
                let sourceError = error as? SourceError
                let rawMessage = sourceError?.message ?? "二维码加载失败，请刷新。"
                let unsupported = sourceError?.isUnsupported == true
                    || rawMessage.lowercased().contains("not supported")
                    || rawMessage.contains("不支持")
                qrUnsupported = unsupported
                qrError = unsupported
                    ? "当前登录脚本版本过旧，不支持此登录操作。请更新源后重试。"
                    : rawMessage
            }
        }
    }

    private static func loadQrImage(_ qr: LoginQr) async throws -> UIImage {
        if let remote = QRCode.remoteImageURL(from: qr.image) {
            if let result = try? await BoundedHTTPFetcher.ephemeral.fetch(
                remote, limit: 2 * 1024 * 1024, timeout: 15
            ) {
                let (data, http) = result
                if (200...299).contains(http.statusCode), let image = QRCode.image(fromData: data) {
                    return image
                }
            }
        } else if let image = QRCode.image(from: qr.image) ?? QRCode.image(for: qr.token) {
            return image
        }
        throw SourceError("源没有提供可显示的二维码", kind: .parse)
    }

    private func saveQr(_ image: UIImage, token: String) async {
        guard !savingQr, maySaveQr(token) else { return }
        guard let purpose = Bundle.main.object(forInfoDictionaryKey: "NSPhotoLibraryAddUsageDescription") as? String,
              !purpose.isEmpty else { photoMessage = "此版本未配置相册写入权限。"; return }
        savingQr = true
        photoMessage = nil
        defer { savingQr = false }
        let existing = PHPhotoLibrary.authorizationStatus(for: .addOnly)
        let authorization = existing == .notDetermined ? await PHPhotoLibrary.requestAuthorization(for: .addOnly) : existing
        guard maySaveQr(token) else { return }
        guard authorization == .authorized || authorization == .limited else {
            photoMessage = "未允许添加照片。可在系统设置中开启后重试。"
            return
        }
        // Preserve a white quiet zone around the same image shown on screen; never capture the UI or read the library.
        let size = CGSize(width: 768, height: 768)
        let format = UIGraphicsImageRendererFormat()
        format.opaque = true
        format.scale = 1
        let code = UIGraphicsImageRenderer(size: size, format: format).image { context in
            UIColor.white.setFill()
            context.fill(CGRect(origin: .zero, size: size))
            context.cgContext.interpolationQuality = .none
            let scale = 672 / max(image.size.width, image.size.height)
            let width = image.size.width * scale, height = image.size.height * scale
            image.draw(in: CGRect(x: (size.width - width) / 2, y: (size.height - height) / 2,
                                  width: width, height: height))
        }
        let saved: Bool = await withCheckedContinuation { continuation in
            PHPhotoLibrary.shared().performChanges {
                _ = PHAssetChangeRequest.creationRequestForAsset(from: code)
            } completionHandler: { success, _ in
                continuation.resume(returning: success)
            }
        }
        photoMessage = saved ? "二维码已保存到相册。请在有效期内扫码。" : "未能保存二维码，请重试。"
    }

    private func maySaveQr(_ token: String) -> Bool {
        guard let qr, qr.token == token, !qrExpired, !qrLoading, !loginFinished, methodKind == .qr,
              isCurrentSource else { return false }
        return qr.expireAt <= 0 || Date() < BrowserSmsSession.expiryDate(qr.expireAt)
    }

    private func startPolling(token: String, immediate: Bool = false) {
        pollTask?.cancel()
        guard !token.isEmpty else {
            pollTask = nil
            pollActive = false
            pollRunID = UUID()
            return
        }
        let runID = UUID()
        pollRunID = runID
        pollActive = true
        let initialKick = pollKick
        pollTask = Task { @MainActor in
            var observedKick = initialKick
            defer {
                if pollRunID == runID {
                    pollActive = false
                    pollTask = nil
                }
            }
            let deadline = Date().addingTimeInterval(600)
            var failures = 0
            var firstPass = true
            while !Task.isCancelled {
                if firstPass && immediate {
                    firstPass = false
                } else {
                    // Sleep in short slices so a foreground nudge polls
                    // promptly without cancelling an in-flight request.
                    var slices = 0
                    while slices < 16, !Task.isCancelled, pollKick == observedKick {
                        do { try await Task.sleep(nanoseconds: 100_000_000) } catch { return }
                        slices += 1
                    }
                    observedKick = pollKick
                }
                guard !Task.isCancelled, methodKind == .qr, isCurrentSource, qr?.token == token else { return }
                if Date() >= deadline {
                    qrExpired = true
                    qrStatus = "二维码已过期"
                    return
                }
                do {
                    let status = try await loginSource.loginQrStatus(token: token)
                    guard !Task.isCancelled, methodKind == .qr, isCurrentSource, qr?.token == token else { return }
                    failures = 0
                    if status.expired {
                        // The upstream rotated or expired the code. Fetch a
                        // fresh one automatically instead of leaving the sheet
                        // stuck on an expired QR after returning from the scanner.
                        let now = Date()
                        if now.timeIntervalSince(qrAutoRefreshAt) > 8, !qrLoading, !loginFinished {
                            qrAutoRefreshAt = now
                            requestQr()
                        } else {
                            qrExpired = true
                            qrStatus = status.description.isEmpty ? "二维码已过期" : status.description
                        }
                        return
                    }
                    if !status.description.isEmpty { qrStatus = status.description }
                    if status.status == "failed" || status.status == "cancelled" {
                        qrFailure = status.description.isEmpty
                            ? (status.status == "cancelled" ? "已取消登录" : "登录失败，请刷新二维码重试")
                            : status.description
                        return
                    }
                    if status.confirmed || status.loggedIn {
                        await registry.refreshAccount()
                        guard !Task.isCancelled, isCurrentSource else { return }
                        if registry.account.loggedIn {
                            qrStatus = "登录成功"
                            finishLogin()
                            return
                        }
                        qrStatus = "已确认，正在同步账号…"
                    }
                    if status.status == "scanned" { qrStatus = "已扫码，请在手机上确认" }
                } catch {
                    guard !Task.isCancelled else { return }
                    failures += 1
                    qrStatus = failures >= 3 ? "状态查询失败，正在重试…" : "等待扫码…"
                }
            }
        }
    }

    // MARK: - sms

    private var smsSection: some View {
        VStack(alignment: .leading, spacing: FpSpacing.x3) {
            Text("通过浏览器登录").fpFont(.section).foregroundStyle(FpColor.text)
                .accessibilityAddTraits(.isHeader)
            Text("请在系统浏览器中完成登录验证，然后返回此页面。应用不会收集你的账号信息。")
                .fpFont(.body).foregroundStyle(FpColor.text2)
            if let smsError {
                VStack(alignment: .leading, spacing: FpSpacing.x2) {
                    Label(smsError, systemImage: FpIcons.warning).fpFont(.body).foregroundStyle(FpColor.danger)
                        .fixedSize(horizontal: false, vertical: true)
                    if smsError.contains("更新源"), !loginSource.record.packageUrl.isEmpty {
                        Button(updatingSource ? "正在更新…" : "更新源") { updateSourceAndRetry() }
                            .buttonStyle(FpGhostButtonStyle())
                            .disabled(updatingSource)
                    }
                }
            } else if !smsStatus.isEmpty {
                Text(smsStatus).fpFont(.body).foregroundStyle(FpColor.text2)
            }
            if smsCreating {
                FpLoadingView(text: "正在创建登录会话…")
            } else if let session = smsSession {
                if smsConfirmedAt == nil {
                    browserButton("重新打开验证页面") { openBrowser(session) }
                }
                Button("重新创建登录会话", action: createBrowserSms).buttonStyle(FpGhostButtonStyle())
            } else {
                browserButton(smsError == nil ? "打开浏览器验证" : "重试浏览器验证", action: createBrowserSms)
            }
        }
        .padding(.horizontal, FpSpacing.x4)
    }

    private func browserButton(_ title: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Label(title, systemImage: FpIcons.external).frame(minHeight: 32)
        }
        .loginPrimary()
    }

    private func createBrowserSms() {
        guard loginSource.supportsBrowserSms, isCurrentSource, !smsCreating, !loginFinished else { return }
        smsCreationTask?.cancel()
        smsSession = nil
        smsConfirmedAt = nil
        smsConfirmedUser = nil
        smsError = nil
        smsStatus = ""
        smsCreating = true
        smsCreationTask = Task { @MainActor in
            do {
                let session = try await loginSource.createBrowserSmsSession()
                guard !Task.isCancelled, methodKind == .sms, isCurrentSource else { return }
                smsCreating = false
                guard Date() < session.deadline else { failBrowserSms("登录会话已过期，请重新创建。"); return }
                smsSession = session
                openBrowser(session)
            } catch {
                guard !Task.isCancelled, methodKind == .sms, isCurrentSource else { return }
                smsCreating = false
                let sourceError = error as? SourceError
                if let sourceError, sourceError.isUnsupported || [400, 404, 405, 501, 40001, 50100].contains(sourceError.code)
                    || sourceError.message.contains("手机号") {
                    failBrowserSms("当前源的登录脚本不支持浏览器登录，请更新源后重试。")
                } else {
                    failBrowserSms(sourceError?.message ?? "无法创建登录会话，请重试。")
                }
            }
        }
    }

    private func openBrowser(_ session: BrowserSmsSession) {
        guard isCurrentSource, smsSession?.id == session.id, methodKind == .sms else { return }
        guard Date() < session.deadline else { failBrowserSms("登录会话已过期，请重新创建。"); return }
        smsError = nil
        smsStatus = "请在浏览器中完成验证，再返回应用。"
        openURL(session.loginURL) { accepted in
            Task { @MainActor in
                guard smsSession?.id == session.id, isCurrentSource, methodKind == .sms else { return }
                if !accepted { smsError = "无法打开系统浏览器，请重试。" }
            }
        }
    }

    private func pollBrowserSms(sessionId: String) async {
        guard let session = smsSession, session.id == sessionId else { return }
        while !Task.isCancelled, smsPollKey == sessionId {
            do {
                var latestStatus: BrowserSmsStatus?
                if smsConfirmedAt == nil {
                    let result = try await loginSource.browserSmsStatus(sessionId: sessionId)
                    latestStatus = result
                    guard !Task.isCancelled, smsPollKey == sessionId else { return }
                    switch result.status {
                    case "confirmed":
                        smsConfirmedAt = Date()
                        smsConfirmedUser = result.user
                    case "expired":
                        failBrowserSms("登录会话已过期，请重新创建。")
                        return
                    case "failed":
                        failBrowserSms(result.description.isEmpty ? "浏览器验证失败，请重试。" : result.description)
                        return
                    default:
                        if !result.description.isEmpty { smsStatus = result.description }
                    }
                }
                if let latest = latestStatus, latest.loggedIn, smsConfirmedAt == nil {
                    smsConfirmedAt = Date()
                    smsConfirmedUser = latest.user
                }
                if smsConfirmedAt != nil, let user = smsConfirmedUser, user.loggedIn {
                    registry.acceptLoggedInUser(user)
                    if !Task.isCancelled, smsPollKey == sessionId {
                        finishLogin()
                        return
                    }
                }
                if smsConfirmedAt != nil {
                    smsStatus = "手机号已验证，正在向网关确认账号…"
                    if try await registry.reconcileBrowserSmsAccount(for: source), !Task.isCancelled, smsPollKey == sessionId {
                        finishLogin()
                        return
                    }
                }
            } catch {
                guard !Task.isCancelled, smsPollKey == sessionId else { return }
                let sourceError = error as? SourceError
                if smsConfirmedAt == nil, let code = sourceError?.code, [404, 405, 501, 50100].contains(code) {
                    failBrowserSms("网关无法查询该登录会话，请更新网关或改用扫码。")
                    return
                }
                smsStatus = "暂时无法查询登录状态，正在重试…"
            }
            // Allow a short /auth/me propagation delay; on foreground entry give it one immediate attempt first.
            if let confirmed = smsConfirmedAt, Date().timeIntervalSince(confirmed) > 45 {
                failBrowserSms("已验证手机号，但网关尚未确认账号，请重试。")
                return
            }
            if smsConfirmedAt == nil, Date() >= session.deadline {
                failBrowserSms("登录会话已过期，请重新创建。")
                return
            }
            do { try await Task.sleep(nanoseconds: 1_500_000_000) } catch { return }
        }
    }

    private func failBrowserSms(_ message: String) {
        smsSession = nil
        smsConfirmedAt = nil
        smsConfirmedUser = nil
        smsConfirmedUser = nil
        smsStatus = ""
        smsError = message
    }

    // MARK: - custom

    private var customSection: some View {
        VStack(alignment: .leading, spacing: FpSpacing.x4) {
            Text(flow?.title.isEmpty == false ? flow!.title : "账号登录")
                .fpFont(.section).foregroundStyle(FpColor.text).accessibilityAddTraits(.isHeader)
            ForEach(fields) { field in
                let label = field.label.isEmpty ? field.key : field.label
                VStack(alignment: .leading, spacing: FpSpacing.x1) {
                    HStack(spacing: 3) {
                        Text(label).fpFont(.body).foregroundStyle(FpColor.text2)
                        if field.required { Text("*").foregroundStyle(FpColor.accent) }
                    }
                    .accessibilityHidden(true)
                    fieldInput(field)
                        .accessibilityLabel(field.required ? "\(label)，必填" : label)
                        .accessibilityIdentifier("login-field-\(field.key)")
                        .overlay(alignment: .bottom) { Rectangle().fill(FpColor.divider).frame(height: 1) }
                }
            }
            if let fieldError {
                Label(fieldError, systemImage: FpIcons.warning).fpFont(.body).foregroundStyle(FpColor.danger)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Button {
                Task { await doCustomLogin() }
            } label: {
                Group {
                    if customBusy {
                        ProgressView().tint(FpColor.onAccent).accessibilityLabel("正在登录")
                    } else {
                        Text(flow?.submitLabel.isEmpty == false ? flow!.submitLabel : "登录")
                    }
                }
                .frame(minHeight: 32)
            }
            .loginPrimary()
            .disabled(customBusy)
            .accessibilityIdentifier("login-submit")
        }
        .padding(.horizontal, FpSpacing.x4)
    }

    private var fields: [LoginField] {
        let configured = flow?.fields ?? []
        if !configured.isEmpty { return configured }
        return [LoginField(key: "account", label: "账号", type: "text", required: true, placeholder: ""),
                LoginField(key: "password", label: "密码", type: "password", required: true, placeholder: "")]
    }

    @ViewBuilder
    private func fieldInput(_ field: LoginField) -> some View {
        let binding = Binding(
            get: { fieldValues[field.key] ?? "" },
            set: { fieldValues[field.key] = $0 }
        )
        let label = field.label.isEmpty ? field.key : field.label
        let placeholder = field.placeholder.isEmpty ? "请输入\(label)" : field.placeholder
        Group {
            switch field.type.lowercased() {
            case "password":
                SecureField(placeholder, text: binding)
                    .textContentType(.password)
                    .padding(.vertical, FpSpacing.x2)
                    .frame(minHeight: 48)
            case "textarea":
                TextEditor(text: binding).scrollContentBackground(.hidden).frame(minHeight: 96)
            default:
                TextField(placeholder, text: binding)
                    .keyboardType(field.type.lowercased() == "tel" ? .phonePad
                                  : (field.type.lowercased() == "email" ? .emailAddress : .default))
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .padding(.vertical, FpSpacing.x2)
                    .frame(minHeight: 48)
            }
        }
        .fpFont(.body).foregroundStyle(FpColor.text).tint(FpColor.accent)
    }

    private func doCustomLogin() async {
        fieldError = nil
        for field in fields where field.required {
            if (fieldValues[field.key] ?? "").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                fieldError = "请填写\(field.label.isEmpty ? field.key : field.label)"
                return
            }
        }
        customBusy = true
        do {
            _ = try await loginSource.login(method: flow?.method.isEmpty == false ? flow!.method : "custom",
                                       fields: fieldValues)
            await registry.refreshAccount()
            if !registry.account.loggedIn {
                fieldError = "登录已提交，但账号确认失败，请重试"
            } else if methodKind == .custom && isCurrentSource {
                finishLogin()
            }
        } catch {
            fieldError = (error as? SourceError)?.message ?? "登录失败"
        }
        customBusy = false
    }

    // MARK: - helpers

    private enum MethodKind: Hashable { case qr, sms, custom, unsupported }

    private var methodKind: MethodKind { methodKind(for: method) }

    private static func isBrowserSmsValue(_ value: String) -> Bool {
        let lower = value.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        return lower == "browser" || lower == "browser_sms" || lower == "sms_browser"
            || BrowserSmsSession.isSmsMethod(lower)
    }

    private func methodKind(for raw: String) -> MethodKind {
        let value = raw.lowercased()
        if value.contains("qr") || value.contains("scan") || value == "qrcode" { return .qr }
        if Self.isBrowserSmsValue(value) { return loginSource.supportsBrowserSms ? .sms : .unsupported }
        if value.contains("custom") || value.contains("password") || value.contains("login") { return .custom }
        return .unsupported
    }

    private func methodTitle(_ value: String) -> String {
        let lower = value.lowercased()
        if lower.contains("qr") || lower.contains("scan") { return "扫码" }
        if lower == "browser" || lower == "browser_login" { return "浏览器登录" }
        if Self.isBrowserSmsValue(lower) { return "浏览器验证" }
        return "账号"
    }

    private func closeLogin() {
        guard !loginFinished else { return }
        cancelLoginWork()
        onCancel()
        dismiss()
    }

    private func updateSourceAndRetry() {
        guard !updatingSource else { return }
        updatingSource = true
        let record = loginSource.record
        qrLoadTask?.cancel()
        pollTask?.cancel()
        pollTask = nil
        pollActive = false
        pollRunID = UUID()
        smsCreationTask?.cancel()
        smsCreating = false
        qrLoadTask = Task { @MainActor in
            defer {
                updatingSource = false
                if !isCurrentSource { closeLogin() }
            }
            do {
                let changed = try await registry.updateLocalJsSource(record)
                if changed {
                    if registry.activeRecord?.id == record.id {
                        await registry.reloadActive()
                    }
                    qrError = nil
                    qrUnsupported = false
                    smsError = nil
                    guard isCurrentSource, !loginFinished else { return }
                    // Continue with the freshly loaded login script instead of
                    // leaving the sheet on the old error/loading state.
                    switch methodKind {
                    case .qr:
                        requestQr()
                    case .sms:
                        createBrowserSms()
                    case .custom:
                        break
                    case .unsupported:
                        if let first = methods.first, first != method { select(first) }
                    }
                } else {
                    qrUnsupported = false
                    qrError = "当前源脚本已是最新，但登录脚本仍不包含此登录方式，请更换内容源。"
                    smsError = qrError
                }
            } catch {
                qrUnsupported = false
                qrError = (error as? SourceError)?.message ?? "更新源失败，请稍后重试。"
                smsError = qrError
            }
        }
    }

    private func finishLogin() {
        guard !loginFinished, isCurrentSource else { return }
        cancelLoginWork()
        onSuccess()
    }

    private func cancelLoginWork() {
        loginFinished = true
        pollTask?.cancel()
        pollTask = nil
        pollRunID = UUID()
        pollActive = false
        qrLoadTask?.cancel()
        smsCreationTask?.cancel()
        smsSession = nil
        endLoginBackgroundTask()
    }

    private func beginLoginBackgroundTask() {
        guard backgroundTaskID == .invalid else { return }
        var identifier = UIBackgroundTaskIdentifier.invalid
        identifier = UIApplication.shared.beginBackgroundTask(withName: "fp.login.poll") {
            Task { @MainActor in
                guard backgroundTaskID == identifier else { return }
                backgroundTaskID = .invalid
                UIApplication.shared.endBackgroundTask(identifier)
            }
        }
        if identifier != .invalid { backgroundTaskID = identifier }
    }

    private func endLoginBackgroundTask() {
        let identifier = backgroundTaskID
        guard identifier != .invalid else { return }
        backgroundTaskID = .invalid
        UIApplication.shared.endBackgroundTask(identifier)
    }

    private func select(_ value: String) {
        guard method != value, !loginFinished else { return }
        pollTask?.cancel()
        pollTask = nil
        pollRunID = UUID()
        pollActive = false
        qrLoadTask?.cancel()
        qrLoading = false
        smsCreationTask?.cancel()
        smsCreating = false
        method = value
        if methodKind == .qr {
            if let qr, qrImage != nil, maySaveQr(qr.token) {
                startPolling(token: qr.token)
            } else {
                requestQr()
            }
        }
    }
}

private extension View {
    func loginPrimary() -> some View {
        self.fpFont(.body).fontWeight(.semibold)
            .foregroundStyle(FpColor.onAccent)
            .buttonStyle(.borderedProminent)
            .buttonBorderShape(.capsule)
            .controlSize(.large)
            .tint(FpColor.accent)
    }
}

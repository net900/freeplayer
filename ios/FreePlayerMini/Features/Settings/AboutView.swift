import SwiftUI
import UIKit

struct AboutView: View {
    @EnvironmentObject private var registry: SourceRegistry
    @EnvironmentObject private var settings: SettingsStore
    @EnvironmentObject private var toast: ToastCenter
    @Environment(\.dismiss) private var dismiss
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var showUpdate = false
    @ObservedObject private var appUpdates = AppUpdateCenter.shared
    @State private var versionTaps = HiddenModeTaps()
    @State private var progressTaps = 0
    @State private var showLicenses = false
    @State private var showCrashLog = false
    @State private var crashText = ""

    var body: some View {
        VStack(spacing: 0) {
            FpTopBar(title: "关于", onBack: { dismiss() })
            ScrollView {
                VStack(spacing: FpSpacing.x4) {
                    VStack(spacing: FpSpacing.x2) {
                        Image(systemName: FpIcons.app)
                            .font(.system(size: 52, weight: .medium))
                            .foregroundStyle(FpColor.accent).frame(height: 72).accessibilityHidden(true)
                        Text("FreePlayer Mini").fpFont(.display).foregroundStyle(FpColor.text)
                        versionUnlockRow
                    }
                    .padding(.top, FpSpacing.x4)

                    infoCard {
                        infoRow("当前内容源", registry.activeRecord?.name ?? "未选择")
                        infoRow("源协议", "SourceProtocol V1 / V2")
                        infoRow("脚本运行时", "JavaScriptCore · __FP_SOURCE_V2")
                        infoRow("客户端 ID", settings.settings.clientId)
                        infoRow("内容源", "无默认源。首次启动从官方推荐中选择安装。")
                    }

                    infoCard {
                        VStack(alignment: .leading, spacing: FpSpacing.x2) {
                            Text("隐私与数据").fpFont(.title).foregroundStyle(FpColor.text)
                                .accessibilityAddTraits(.isHeader)
                            Text("历史、本机收藏和搜索记录保存在本机 SQLite；账号凭据保存在系统 Keychain。支持点赞的内容源会收到点赞操作，否则仅在本机保存。追更和预约由内容源处理。应用不包含统计 SDK；只有你主动发送时，意见反馈才会提交至应用反馈服务。")
                                .fpFont(.body).foregroundStyle(FpColor.text2)
                            Text("本地 JS 源在无文件、无网络、无宿主对象的沙箱中执行；所有 HTTP 请求由 Swift 发出。")
                                .fpFont(.body).foregroundStyle(FpColor.text2)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }

                    infoCard {
                        VStack(alignment: .leading, spacing: FpSpacing.x2) {
                            Text("技术栈").fpFont(.title).foregroundStyle(FpColor.text)
                                .accessibilityAddTraits(.isHeader)
                            Text("SwiftUI · AVPlayer/AVKit · JavaScriptCore · URLSession · SQLite3 · CoreImage（二维码）· OpenUI Intelligent UI。")
                                .fpFont(.body).foregroundStyle(FpColor.text2)
                            Text("TV 端为 Android 独占；iOS 不构建 tvOS。")
                                .fpFont(.body).foregroundStyle(FpColor.text2)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }

                    infoCard {
                        VStack(alignment: .leading, spacing: FpSpacing.x2) {
                            Text("链接与许可").fpFont(.title).foregroundStyle(FpColor.text)
                                .accessibilityAddTraits(.isHeader)
                            Button {
                                AppFeedback.openURL(URL(string: "https://github.com/net900/freeplayer")!)
                            } label: {
                                HStack {
                                    Text("项目主页").fpFont(.body).foregroundStyle(FpColor.text)
                                    Spacer()
                                    Image(systemName: FpIcons.external)
                                        .font(.system(size: 13, weight: .semibold))
                                        .foregroundStyle(FpColor.text3)
                                        .accessibilityHidden(true)
                                }
                                .frame(minHeight: 44).contentShape(Rectangle())
                            }
                            .buttonStyle(FpCardButtonStyle())
                            Button {
                                showLicenses = true
                            } label: {
                                HStack {
                                    Text("开源许可").fpFont(.body).foregroundStyle(FpColor.text)
                                    Spacer()
                                    Image(systemName: FpIcons.chevronRight)
                                        .font(.system(size: 12, weight: .semibold))
                                        .foregroundStyle(FpColor.text3)
                                        .accessibilityHidden(true)
                                }
                                .frame(minHeight: 44).contentShape(Rectangle())
                            }
                            .buttonStyle(FpCardButtonStyle())
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }

                    infoCard {
                        VStack(alignment: .leading, spacing: FpSpacing.x2) {
                            Text("诊断与日志").fpFont(.title).foregroundStyle(FpColor.text)
                                .accessibilityAddTraits(.isHeader)
                            Button {
                                let text = CrashLogger.read()
                                if text.isEmpty {
                                    toast.show("暂无崩溃日志")
                                } else {
                                    crashText = text
                                    showCrashLog = true
                                }
                            } label: {
                                HStack {
                                    Text("查看崩溃日志").fpFont(.body).foregroundStyle(FpColor.text)
                                    Spacer()
                                    Image(systemName: FpIcons.chevronRight)
                                        .font(.system(size: 12, weight: .semibold))
                                        .foregroundStyle(FpColor.text3)
                                        .accessibilityHidden(true)
                                }
                                .frame(minHeight: 44).contentShape(Rectangle())
                            }
                            .buttonStyle(FpCardButtonStyle())
                            Button {
                                CrashLogger.clear()
                                toast.show("崩溃日志已清除")
                            } label: {
                                HStack {
                                    Text("清除崩溃日志").fpFont(.body).foregroundStyle(FpColor.text)
                                    Spacer()
                                }
                                .frame(minHeight: 44).contentShape(Rectangle())
                            }
                            .buttonStyle(FpCardButtonStyle())
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }

                    Button {
                        Task {
                            await appUpdates.check(manual: true)
                            showUpdate = true
                        }
                    } label: {
                        HStack(spacing: 5) {
                            Image(systemName: FpIcons.external).font(.system(size: 13, weight: .semibold))
                            Text(appUpdates.checking
                                 ? "正在检查更新…"
                                 : (appUpdates.available.map { "发现新版本 \($0.version)" } ?? "检查更新"))
                        }
                    }
                    .buttonStyle(FpSecondaryButtonStyle())

                    Button {
                        UIPasteboard.general.string = "FreePlayer Mini \(AppInfo.version) · client \(settings.settings.clientId)"
                        toast.show("版本信息已复制")
                    } label: {
                        Text("复制版本信息")
                    }
                    .buttonStyle(FpGhostButtonStyle())
                    Text("应用不提供自更新；发现新版本后可前往 GitHub Release 或 App Store 更新。")
                        .fpFont(.micro).fontWeight(.regular)
                        .foregroundStyle(FpColor.text3)
                        .multilineTextAlignment(.center)
                }
                .padding(.horizontal, FpSpacing.x4)
                .padding(.bottom, FpSpacing.x8)
                .frame(maxWidth: 720)
                .frame(maxWidth: .infinity)
            }
        }
        .background(FpCanvas())
        .toolbar(.hidden, for: .navigationBar)
        .sheet(isPresented: $showCrashLog) {
            VStack(spacing: 0) {
                FpSheetHeader(title: "最近崩溃日志", onClose: { showCrashLog = false })
                ScrollView {
                    Text(crashText)
                        .font(.system(size: 12, design: .monospaced))
                        .foregroundStyle(FpColor.text)
                        .textSelection(.enabled)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(FpSpacing.x4)
                }
            }
            .background(FpCanvas())
            .presentationDetents([.large])
        }
        .sheet(isPresented: $showLicenses) {
            VStack(spacing: 0) {
                FpSheetHeader(title: "开源许可", onClose: { showLicenses = false })
                ScrollView {
                    VStack(alignment: .leading, spacing: FpSpacing.x3) {
                        Text("FreePlayer Mini 使用以下开源组件，并按各自许可证分发：")
                            .fpFont(.body).foregroundStyle(FpColor.text2)
                        licenseRow("OpenUI Intelligent UI", "MIT License")
                        licenseRow("SwiftNIO SSL / BoringSSL", "Apache License 2.0 / OpenSSL License")
                        licenseRow("SQLite3", "Public Domain")
                        licenseRow("CoreImage / AVFoundation / JavaScriptCore", "Apple 系统框架")
                        Text("完整许可证文本可在项目主页查看随仓库分发的许可文件。")
                            .fpFont(.micro).foregroundStyle(FpColor.text3)
                    }
                    .padding(FpSpacing.x4)
                }
            }
            .background(FpCanvas())
            .presentationDetents([.medium, .large])
        }
        .alert("应用更新", isPresented: $showUpdate) {
            if let info = appUpdates.available {
                Button("查看更新") { AppFeedback.openURL(info.htmlURL) }
            }
            Button("打开 App Store") { AppFeedback.openURL(AppInfo.appStoreURL) }
            Button("取消", role: .cancel) {}
        } message: {
            if let info = appUpdates.available {
                Text("发现新版本 \(info.version)（当前 \(AppInfo.version)（\(AppInfo.build)））。\(info.changelog.isEmpty ? "" : "\n" + info.changelog)")
            } else {
                Text(appUpdates.statusMessage.isEmpty
                     ? "当前版本 \(AppInfo.version)（\(AppInfo.build)）。"
                     : "\(appUpdates.statusMessage)\n当前版本 \(AppInfo.version)（\(AppInfo.build)）。")
            }
        }
    }

    private var versionText: String {
        "版本 \(AppInfo.version)（\(AppInfo.build)）"
    }

    private var versionValue: String {
        if settings.settings.hiddenAdvancedMode { return "已开启高级模式" }
        if progressTaps >= 2 { return "高级模式 \(progressTaps)/\(HiddenModeTaps.targetTaps)" }
        return ""
    }

    @ViewBuilder
    private var versionUnlockRow: some View {
        Button(action: tapVersion) {
            VStack(alignment: .leading, spacing: 4) {
                Text(versionText)
                    .fpFont(.micro).fontWeight(.regular).foregroundStyle(FpColor.text3)
                if settings.settings.hiddenAdvancedMode {
                    HStack(spacing: 5) {
                        Image(systemName: FpIcons.check)
                            .font(.system(size: 11, weight: .bold))
                            .foregroundStyle(FpColor.accent)
                            .accessibilityHidden(true)
                        Text("已开启高级模式")
                            .fpFont(.micro).fontWeight(.regular).foregroundStyle(FpColor.accent)
                    }
                    .transition(reduceMotion ? .opacity : .opacity.combined(with: .move(edge: .top)))
                } else if progressTaps >= 2 {
                    HStack(spacing: 8) {
                        HStack(spacing: 4) {
                            ForEach(0..<HiddenModeTaps.targetTaps, id: \.self) { index in
                                Capsule()
                                    .fill(index < progressTaps ? FpColor.accent : FpColor.divider)
                                    .frame(width: 10, height: 3)
                            }
                        }
                        .accessibilityHidden(true)
                        Text("高级模式 \(progressTaps)/\(HiddenModeTaps.targetTaps)")
                            .fpFont(.micro).fontWeight(.regular).foregroundStyle(FpColor.accent)
                    }
                    .transition(reduceMotion ? .opacity : .opacity.combined(with: .move(edge: .top)))
                }
            }
            .frame(minHeight: 44, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(FpHiddenVersionButtonStyle())
        .accessibilityLabel(versionText)
        .accessibilityValue(versionValue)
        .accessibilityHint(settings.settings.hiddenAdvancedMode ? "高级模式已开启" : "连续点按 5 次进入高级模式")
        .animation(FpMotion.animation(FpMotion.quick, reduceMotion: reduceMotion),
                   value: settings.settings.hiddenAdvancedMode)
        .animation(FpMotion.animation(FpMotion.micro, reduceMotion: reduceMotion), value: progressTaps)
        .task(id: progressTaps) {
            guard progressTaps > 0, !settings.settings.hiddenAdvancedMode else { return }
            try? await Task.sleep(nanoseconds: UInt64(versionTaps.window * 1_000_000_000))
            guard !Task.isCancelled else { return }
            if versionTaps.expire() {
                withAnimation(FpMotion.animation(FpMotion.micro, reduceMotion: reduceMotion)) {
                    progressTaps = 0
                }
            }
        }
    }

    private func tapVersion() {
        guard !settings.settings.hiddenAdvancedMode else { return }
        switch versionTaps.tap(alreadyEnabled: false) {
        case .hint:
            progressTaps = versionTaps.taps
            toast.show("再点 3 次进入高级模式")
        case .enabled:
            progressTaps = 0
            settings.setHiddenAdvancedMode(true)
            Task { await registry.syncAdultVisibility() }
            toast.show("已开启高级模式")
        case .none:
            let count = versionTaps.taps
            withAnimation(FpMotion.animation(FpMotion.micro, reduceMotion: reduceMotion)) {
                progressTaps = count
            }
            if count >= 3 && count < HiddenModeTaps.targetTaps {
                UIAccessibility.post(notification: .announcement,
                                     argument: "高级模式 \(count)/\(HiddenModeTaps.targetTaps)")
            }
        }
    }

    private func infoCard<Content: View>(@ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: FpSpacing.x3) {
            content()
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .fpSurfaceCard(padding: FpSpacing.x4)
    }

    private func licenseRow(_ name: String, _ license: String) -> some View {
        HStack {
            Text(name).fpFont(.body).foregroundStyle(FpColor.text)
            Spacer(minLength: FpSpacing.x2)
            Text(license).fpFont(.micro).foregroundStyle(FpColor.text3)
                .multilineTextAlignment(.trailing)
        }
    }

    private func infoRow(_ title: String, _ value: String) -> some View {
        HStack(alignment: .top) {
            Text(title).fpFont(.body).foregroundStyle(FpColor.text2)
            Spacer(minLength: FpSpacing.x3)
            Text(value).fpFont(.body).foregroundStyle(FpColor.text)
                .multilineTextAlignment(.trailing)
        }
    }
}

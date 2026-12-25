import SwiftUI
import UIKit

struct SettingsView: View {
    @EnvironmentObject private var settings: SettingsStore
    @EnvironmentObject private var registry: SourceRegistry
    @EnvironmentObject private var library: LibraryStore
    @EnvironmentObject private var navigation: NavigationCoordinator
    @EnvironmentObject private var toast: ToastCenter
    @Environment(\.dismiss) private var dismiss

    @State private var showDanmakuSettings = false
    @State private var showClearLibrary = false
    @State private var showUpdate = false
    @State private var showFeedback = false
    @State private var cacheBytes: Int64 = 0

    private var themes: [(value: String, label: String)] {
        [(value: "system", label: "跟随系统"), (value: "light", label: "浅色"), (value: "dark", label: "深色")]
    }

    private var fontOptions: [(value: Int, label: String)] {
        [(value: 90, label: "标准"), (value: 100, label: "推荐"), (value: 115, label: "特大"), (value: 130, label: "超大")]
    }

    private var qualities: [(value: String, label: String)] {
        var options = [(value: "auto", label: "自动"), (value: "highest", label: "最高可用"),
                       (value: "1080p", label: "1080P"), (value: "720p", label: "720P"), (value: "480p", label: "480P")]
        let current = settings.settings.defaultQuality
        if let height = AppSettings.qualityHeight(current), !options.contains(where: { $0.label == "\(height)P" }) {
            options.append((value: "\(height)p", label: "\(height)P"))
        }
        return options
    }

    private let speeds: [Double] = [0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0, 2.5, 3.0]

    var body: some View {
        VStack(spacing: 0) {
            FpTopBar(title: "设置", onBack: { dismiss() })
            ScrollView {
                LazyVStack(alignment: .leading, spacing: FpSpacing.x6) {
                    if registry.capabilities.has(Cap.play) {
                        playback
                        if registry.active?.presentsShortDramaFeed == true { feedControls }
                        if registry.capabilities.has(Cap.danmaku) { danmaku }
                    }
                    appearance
                    source
                    DisclosureGroup {
                        storage
                        diagnostics
                    } label: {
                        Text("缓存与诊断").fpFont(.title).foregroundStyle(FpColor.text)
                            .frame(minHeight: 44)
                    }
                    .tint(FpColor.text)
                }
                .padding(.horizontal, FpSpacing.x4)
                .padding(.vertical, FpSpacing.x4)
                .frame(maxWidth: 720)
            }
        }
        .background(FpCanvas())
        .toolbar(.hidden, for: .navigationBar)
        .onAppear {
            cacheBytes = Int64(URLCache.shared.currentDiskUsage)
        }
        .sheet(isPresented: $showDanmakuSettings) {
            DanmakuSettingsSheet()
                .environmentObject(settings)
                .presentationDetents([.medium, .large])
        }
        .sheet(isPresented: $showFeedback) { FeedbackSheet().presentationDetents([.large]) }
        .confirmationDialog("清理本地图片缓存？", isPresented: $showClearLibrary) {
            Button("清理", role: .destructive) {
                FpArtwork.clear()
                URLCache.shared.removeAllCachedResponses()
                cacheBytes = Int64(URLCache.shared.currentDiskUsage)
                toast.show("图片缓存已清理")
            }
            Button("取消", role: .cancel) {}
        }
        .alert("应用更新", isPresented: $showUpdate) {
            Button("打开 App Store") { AppFeedback.openURL(AppInfo.appStoreURL) }
            Button("取消", role: .cancel) {}
        } message: {
            Text("FreePlayer Mini 不提供自更新。iOS 版本请前往 App Store 更新，已安装版本为 \(AppInfo.version)（\(AppInfo.build)）。")
        }
    }

    private var appearance: some View {
        section("外观") {
            settingMenu(title: "主题", value: themes.first { $0.value == settings.settings.themeMode }?.label ?? "跟随系统",
                        options: themes.map { ($0.value, $0.label) }) { value in
                settings.update { $0.themeMode = value }
            }
            settingMenu(title: "字号", value: fontOptions.first { $0.value == settings.settings.fontScale }?.label ?? "推荐",
                        options: fontOptions.map { (String($0.value), $0.label) }) { value in
                if let scale = Int(value) { settings.update { $0.fontScale = scale } }
            }
        }
    }

    private var playback: some View {
        section("播放") {
            settingMenu(title: "默认画质", value: settings.settings.defaultQualityLabel,
                        options: qualities.map { ($0.value, $0.label) }) { value in
                settings.update { $0.defaultQuality = value }
            }
            settingMenu(title: "默认倍速",
                        value: String(format: "%.3g×", settings.settings.defaultSpeed),
                        options: speeds.map { (String($0), String(format: "%.3g×", $0)) }) { value in
                if let speed = Double(value) { settings.update { $0.defaultSpeed = speed } }
            }
            if registry.capabilities.has(Cap.episodes) {
                toggleRow("自动下一集", value: settings.settings.autoNext) { value in
                    settings.update { $0.autoNext = value }
                }
            }
            if PlaybackEngine.isPictureInPictureConfigured {
                toggleRow("离开时自动小窗", subtitle: "播放时切到后台或锁屏自动进入画中画",
                          value: settings.settings.autoPip) { value in
                    settings.update { $0.autoPip = value }
                }
            }
            toggleRow("后台播放", subtitle: "切到后台或锁屏后继续播放声音",
                      value: settings.settings.backgroundPlay) { value in
                settings.update { $0.backgroundPlay = value }
            }
        }
    }

    private var feedControls: some View {
        section("短剧首页") {
            toggleRow("自动净屏", subtitle: "播放时 4 秒无操作隐藏界面，轻点恢复",
                      value: settings.settings.feedAutoHide) { value in
                settings.update { $0.feedAutoHide = value }
            }
            if settings.settings.feedAutoHide {
                toggleRow("净屏时保留进度线",
                          value: settings.settings.feedKeepProgress) { value in
                    settings.update { $0.feedKeepProgress = value }
                }
            }
            toggleRow("预加载后续短剧", value: settings.settings.preload) { value in
                settings.update { $0.preload = value }
            }
            if settings.settings.preload {
                toggleRow("仅 Wi-Fi 预加载", value: settings.settings.wifiOnlyPreload) { value in
                    settings.update { $0.wifiOnlyPreload = value }
                }
                settingMenu(title: "预加载数量", value: "\(min(2, settings.settings.preloadCount)) 部",
                            options: [("1", "1 部"), ("2", "2 部")]) { value in
                    if let count = Int(value) { settings.update { $0.preloadCount = count } }
                }
            }
        }
    }

    private var danmaku: some View {
        section("弹幕") {
            toggleRow("显示弹幕",
                      value: settings.settings.danmakuEnabled) { value in
                settings.update { $0.danmakuEnabled = value }
            }
            Button {
                showDanmakuSettings = true
            } label: {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("弹幕显示设置").fpFont(.title).foregroundStyle(FpColor.text)
                        Text("字号 \(settings.settings.danmakuFontSp) · 不透明度 \(settings.settings.danmakuOpacity)% · 速度 \(settings.settings.danmakuSpeed)%")
                            .fpFont(.micro).fontWeight(.regular).foregroundStyle(FpColor.text3)
                    }
                    Spacer()
                    Image(systemName: FpIcons.chevronRight)
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundStyle(FpColor.text3)
                        .accessibilityHidden(true)
                }
                .frame(minHeight: 56)
                .contentShape(Rectangle())
            }
            .buttonStyle(FpCardButtonStyle())
        }
    }

    private var storage: some View {
        section("存储") {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("图片缓存").fpFont(.title).foregroundStyle(FpColor.text)
                    Text(FpFormat.bytes(cacheBytes)).fpFont(.micro).fontWeight(.regular)
                        .foregroundStyle(FpColor.text3)
                }
                Spacer()
                Button("清理") { showClearLibrary = true }
                    .buttonStyle(FpGhostButtonStyle())
            }
            .frame(minHeight: 56)
            if registry.capabilities.has(Cap.danmaku) {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("弹幕缓存").fpFont(.title).foregroundStyle(FpColor.text)
                        Text("按剧集缓存 6 小时，离线也能显示").fpFont(.micro).fontWeight(.regular)
                            .foregroundStyle(FpColor.text3)
                    }
                    Spacer()
                    Button("清理") {
                        Task {
                            try? await library.clearDanmakuCache()
                            toast.show("弹幕缓存已清理")
                        }
                    }
                    .buttonStyle(FpGhostButtonStyle())
                }
                .frame(minHeight: 56)
            }
        }
    }

    private var source: some View {
        section("内容源与应用") {
            Button {
                navigation.open(.sources)
            } label: {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("管理内容源").fpFont(.title).foregroundStyle(FpColor.text)
                        Text(registry.activeRecord?.name ?? "未选择")
                            .fpFont(.micro).fontWeight(.regular).foregroundStyle(FpColor.text3)
                    }
                    Spacer()
                    Image(systemName: FpIcons.chevronRight)
                        .font(.system(size: 12, weight: .semibold)).foregroundStyle(FpColor.text3)
                        .accessibilityHidden(true)
                }
                .frame(minHeight: 56)
                .contentShape(Rectangle())
            }
            .buttonStyle(FpCardButtonStyle())
            Button {
                navigation.open(.about)
            } label: {
                HStack {
                    Text("关于 FreePlayer Mini").fpFont(.title).foregroundStyle(FpColor.text)
                    Spacer()
                    Text(AppInfo.version).fpFont(.micro).fontWeight(.regular).foregroundStyle(FpColor.text3)
                    Image(systemName: FpIcons.chevronRight)
                        .font(.system(size: 12, weight: .semibold)).foregroundStyle(FpColor.text3)
                        .accessibilityHidden(true)
                }
                .frame(minHeight: 56)
                .contentShape(Rectangle())
            }
            .buttonStyle(FpCardButtonStyle())
            Button { showFeedback = true } label: {
                HStack {
                    Text("意见反馈").fpFont(.title).foregroundStyle(FpColor.text)
                    Spacer()
                    Image(systemName: FpIcons.chevronRight)
                        .font(.system(size: 12, weight: .semibold)).foregroundStyle(FpColor.text3)
                        .accessibilityHidden(true)
                }
                .frame(minHeight: 56).contentShape(Rectangle())
            }
            .buttonStyle(FpCardButtonStyle())
            Button {
                showUpdate = true
            } label: {
                HStack {
                    Text("检查更新").fpFont(.title).foregroundStyle(FpColor.text)
                    Spacer()
                    Image(systemName: FpIcons.external)
                        .font(.system(size: 14, weight: .semibold)).foregroundStyle(FpColor.text3)
                        .accessibilityHidden(true)
                }
                .frame(minHeight: 56)
                .contentShape(Rectangle())
            }
            .buttonStyle(FpCardButtonStyle())
        }
    }

    private var diagnostics: some View {
        section("诊断") {
            infoRow("当前源", registry.activeRecord?.name ?? "—")
            infoRow("协议", "SourceProtocol v1 / 本地 JS api 1")
            Button {
                UIPasteboard.general.string = settings.settings.clientId
                toast.show("客户端 ID 已复制")
            } label: {
                HStack {
                    Text("客户端 ID").fpFont(.title).foregroundStyle(FpColor.text)
                    Spacer()
                    Text(settings.settings.clientId)
                        .fpFont(.micro).fontWeight(.regular).foregroundStyle(FpColor.text3)
                        .lineLimit(1)
                    Image(systemName: FpIcons.copy)
                        .font(.system(size: 12, weight: .semibold)).foregroundStyle(FpColor.text3)
                        .accessibilityHidden(true)
                }
                .frame(minHeight: 52)
                .contentShape(Rectangle())
            }
            .buttonStyle(FpCardButtonStyle())
            .accessibilityLabel("复制客户端 ID")
            .accessibilityHint(settings.settings.clientId)
        }
    }

    private func section<Content: View>(_ title: String, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: FpSpacing.x2) {
            Text(title)
                .fpFont(.title).foregroundStyle(FpColor.accent)
                .accessibilityAddTraits(.isHeader)
            VStack(alignment: .leading, spacing: 0) {
                content()
            }
        }
    }

    private func toggleRow(_ title: String, subtitle: String = "", value: Bool,
                           onChange: @escaping (Bool) -> Void) -> some View {
        Toggle(isOn: Binding(get: { value }, set: onChange)) {
            VStack(alignment: .leading, spacing: 3) {
                Text(title).fpFont(.title).fontWeight(.medium).foregroundStyle(FpColor.text)
                if !subtitle.isEmpty { Text(subtitle).fpFont(.micro).foregroundStyle(FpColor.text3) }
            }.padding(.vertical, 6)
        }.tint(FpColor.accent).frame(minHeight: 54)
    }

    private func settingMenu(title: String, value: String, options: [(String, String)],
                             onChange: @escaping (String) -> Void) -> some View {
        Menu {
            ForEach(Array(options.enumerated()), id: \.offset) { _, option in
                Button {
                    onChange(option.0)
                } label: {
                    if option.0 == value || option.1 == value {
                        Label(option.1, systemImage: FpIcons.check)
                    } else {
                        Text(option.1)
                    }
                }
            }
        } label: {
            HStack {
                Text(title).fpFont(.title).fontWeight(.medium).foregroundStyle(FpColor.text)
                Spacer()
                Text(value).fpFont(.body).foregroundStyle(FpColor.text3)
                Image(systemName: FpIcons.chevronRight)
                    .font(.system(size: 11, weight: .semibold)).foregroundStyle(FpColor.text3)
                    .accessibilityHidden(true)
            }
            .frame(minHeight: 56)
            .contentShape(Rectangle())
        }
        .accessibilityLabel("\(title)，\(value)")
        .accessibilityHint("更改\(title)")
    }

    private func infoRow(_ title: String, _ value: String) -> some View {
        HStack {
            Text(title).fpFont(.body).foregroundStyle(FpColor.text2)
            Spacer()
            Text(value).fpFont(.body).foregroundStyle(FpColor.text)
                .lineLimit(1)
        }
        .frame(minHeight: 44)
    }

}

private struct FeedbackSheet: View {
    @Environment(\.dismiss) private var dismiss
    @State private var draft = ""
    @State private var sending = false
    @State private var sent = false
    @State private var error: String?
    @FocusState private var editing: Bool

    var body: some View {
        VStack(spacing: 0) {
            FpSheetHeader(title: "意见反馈", onClose: { if !sending { dismiss() } })
            ScrollView {
                VStack(alignment: .leading, spacing: FpSpacing.x3) {
                    if sent {
                        Label("反馈已收到，谢谢。", systemImage: FpIcons.check)
                            .fpFont(.title).foregroundStyle(FpColor.text)
                        Button("关闭") { dismiss() }.buttonStyle(FpPrimaryButtonStyle())
                    } else {
                        Text("反馈仅在点击发送后提交。内容包括你填写的文字、iOS 平台、设备类别和应用版本；不附账号、凭据、日志或内容源信息。")
                            .fpFont(.body).foregroundStyle(FpColor.text2)
                        TextField("请描述问题或建议", text: $draft, axis: .vertical)
                            .fpFont(.body).lineLimit(5...10).focused($editing).disabled(sending)
                            .padding(.vertical, FpSpacing.x2)
                            .fpInputField()
                            .onChange(of: draft) { value in
                                if value.count > 2_000 { draft = String(value.prefix(2_000)) }
                            }
                        Text("\(draft.count)/2000").fpFont(.micro).foregroundStyle(FpColor.text3)
                        if let error { Text(error).fpFont(.body).foregroundStyle(FpColor.danger) }
                        Button(sending ? "正在发送…" : "发送反馈") { submit() }
                            .buttonStyle(FpPrimaryButtonStyle())
                            .disabled(sending || draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }
                }
                .padding(FpSpacing.x4)
            }
            .scrollDismissesKeyboard(.interactively)
        }
        .background(FpCanvas())
        .interactiveDismissDisabled(sending)
    }

    private func submit() {
        let text = draft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !sending, !text.isEmpty else { return }
        sending = true
        editing = false
        error = nil
        let device = UIDevice.current.model
        Task { @MainActor in
            defer { sending = false }
            do {
                try await AppFeedback.submit(message: text, device: device, version: AppInfo.version)
                draft = ""
                sent = true
            } catch {
                self.error = (error as? SourceError)?.message ?? "发送失败，请重试"
            }
        }
    }
}

/// Static sample shares typography and opacity with the player without running a second clock.
struct DanmakuPreview: View {
    let settings: AppSettings

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("弹幕预览").fpFont(.micro).foregroundStyle(FpColor.cinemaAccent)
            Text("这一幕真好看")
                .font(.system(size: CGFloat(settings.danmakuFontSp), weight: .semibold))
                .foregroundStyle(.white).opacity(Double(settings.danmakuOpacity) / 100)
                .frame(maxWidth: .infinity, minHeight: 48)
        }
        .padding(16)
        .background(FpColor.cinemaBg).padding(.vertical, 8)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("弹幕预览")
    }
}

struct DanmakuSettingsSheet: View {
    @EnvironmentObject private var settings: SettingsStore
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(spacing: 0) {
            FpSheetHeader(title: "弹幕设置", subtitle: "立即生效", onClose: { dismiss() })
            ScrollView {
                VStack(spacing: 0) {
                    DanmakuPreview(settings: settings.settings)
                    slider("字号", value: Double(settings.settings.danmakuFontSp), range: 12...28,
                           suffix: "pt") { value in settings.update { $0.danmakuFontSp = value } }
                    slider("不透明度", value: Double(settings.settings.danmakuOpacity), range: 25...100,
                           suffix: "%") { value in settings.update { $0.danmakuOpacity = value } }
                    slider("速度", value: Double(settings.settings.danmakuSpeed), range: 50...250,
                           suffix: "%") { value in settings.update { $0.danmakuSpeed = value } }
                    slider("显示行数", value: Double(settings.settings.danmakuLines), range: 2...12,
                           suffix: "行") { value in settings.update { $0.danmakuLines = value } }
                    slider("密度", value: Double(settings.settings.danmakuDensity), range: 30...100,
                           suffix: "%") { value in settings.update { $0.danmakuDensity = value } }
                    toggle("隐藏重复", subtitle: "20 秒内相同内容只显示一次",
                           value: settings.settings.danmakuDedupe) { value in
                        settings.update { $0.danmakuDedupe = value }
                    }
                    toggle("智能防遮挡", subtitle: "避开顶部标题与底部控制条",
                           value: settings.settings.danmakuAvoidOverlay) { value in
                        settings.update { $0.danmakuAvoidOverlay = value }
                    }
                    VStack(alignment: .leading, spacing: FpSpacing.x1) {
                        Text("屏蔽词").fpFont(.body).foregroundStyle(FpColor.text2)
                        TextField("用逗号分隔，例如：剧透，广告", text: Binding(
                            get: { settings.settings.danmakuBlockWords },
                            set: { value in settings.update { $0.danmakuBlockWords = value } }
                        ))
                        .fpFont(.body)
                        .fpInputField()
                    }
                    .padding(.horizontal, FpSpacing.x4)
                    .padding(.vertical, FpSpacing.x2)
                    Button("恢复默认") {
                        settings.resetDanmakuSettings()
                    }
                    .buttonStyle(FpGhostButtonStyle())
                    .padding(.vertical, FpSpacing.x2)
                }
            }
            .scrollDismissesKeyboard(.interactively)
        }
        .background(FpCanvas())
    }

    private func slider(_ title: String, value: Double, range: ClosedRange<Double>, suffix: String,
                        onChange: @escaping (Int) -> Void) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            HStack {
                Text(title).fpFont(.body).foregroundStyle(FpColor.text2)
                Spacer()
                Text("\(Int(value))\(suffix)").fpFont(.micro).foregroundStyle(FpColor.text3)
            }
            Slider(value: Binding(
                get: { value },
                set: { onChange(Int($0)) }
            ), in: range, step: 1)
            .tint(FpColor.accent)
            .accessibilityLabel(title)
            .accessibilityValue("\(Int(value))\(suffix)")
        }
        .padding(.horizontal, FpSpacing.x4)
        .padding(.vertical, FpSpacing.x2)
    }

    private func toggle(_ title: String, subtitle: String, value: Bool,
                        onChange: @escaping (Bool) -> Void) -> some View {
        FpSettingRow(title: title, subtitle: subtitle) {
            FpToggle(title: title, isOn: Binding(get: { value }, set: onChange))
        }
        .padding(.horizontal, FpSpacing.x4)
    }
}

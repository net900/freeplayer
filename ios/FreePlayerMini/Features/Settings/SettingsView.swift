import SwiftUI
import UIKit

struct SettingsView: View {
    @EnvironmentObject private var settings: SettingsStore
    @EnvironmentObject private var registry: SourceRegistry
    @EnvironmentObject private var library: LibraryStore
    @EnvironmentObject private var navigation: NavigationCoordinator
    @EnvironmentObject private var toast: ToastCenter
    @EnvironmentObject private var network: NetworkMonitor
    @EnvironmentObject private var sleepTimer: SleepTimerCenter
    @Environment(\.dismiss) private var dismiss
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var showDanmakuSettings = false
    @State private var showClearLibrary = false
    @State private var showClearDownloads = false
    @State private var showClearAll = false
    @State private var clearingAll = false
    @StateObject private var downloadStore = DownloadStore.shared
    @ObservedObject private var appUpdates = AppUpdateCenter.shared
    @State private var showUpdate = false
    @State private var showFeedback = false
    @State private var cacheBytes: Int64 = 0

    private var audioBoostLabel: String {
        switch settings.settings.audioBoost {
        case 0: return "关闭"
        case 1: return "标准 +4 dB"
        case 2: return "强 +8 dB"
        default: return "自动"
        }
    }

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

    private let speeds: [Double] = [0.25, 0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0, 2.5, 3.0, 4.0, 5.0]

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
                    sleepTimerSection
                    appearance
                    source
                    storage
                    diagnostics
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
        .confirmationDialog("清理全部离线下载？", isPresented: $showClearDownloads) {
            Button("全部删除", role: .destructive) {
                for item in downloadStore.items {
                    downloadStore.delete(id: item.id)
                }
                toast.show("离线下载已清理")
            }
            Button("取消", role: .cancel) {}
        }
        .confirmationDialog("清除全部数据？", isPresented: $showClearAll) {
            Button("确认清除", role: .destructive) {
                guard !clearingAll else { return }
                clearingAll = true
                Task {
                    for item in downloadStore.items { downloadStore.delete(id: item.id) }
                    await registry.clearAllLocalData()
                    cacheBytes = Int64(URLCache.shared.currentDiskUsage)
                    clearingAll = false
                    toast.show("全部数据已清除")
                }
            }
            Button("取消", role: .cancel) {}
        } message: {
            Text("将删除历史、收藏、设置、缓存、下载与账号登录状态，已安装内容源会保留。")
        }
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

    private var appearance: some View {
        section("外观") {
            settingMenu(title: "内容源翻页方式",
                        value: [("source", "跟随内容源"), ("pages", "页码翻页"), ("load_more", "滚动加载")]
                            .first { $0.0 == settings.settings.v2Paging }?.1 ?? "跟随内容源",
                        options: [("source", "跟随内容源"), ("pages", "页码翻页"), ("load_more", "滚动加载")]) { value in
                settings.update { $0.v2Paging = value }
            }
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

    private var sleepTimerSection: some View {
        section("定时关闭程序") {
            settingMenu(
                title: "定时关闭程序",
                value: sleepTimer.isActive ? sleepTimer.statusText : "关闭",
                options: [
                    ("0", "关闭定时"),
                    ("15", "15 分钟后关闭"),
                    ("30", "30 分钟后关闭"),
                    ("45", "45 分钟后关闭"),
                    ("60", "1 小时后关闭"),
                    ("90", "1.5 小时后关闭"),
                    ("120", "2 小时后关闭"),
                ]
            ) { value in
                if value == "0" {
                    sleepTimer.cancel()
                } else if let minutes = Int(value) {
                    sleepTimer.start(minutes: minutes)
                }
            }
            Text("到点后保存播放进度并关闭程序；重启应用后未到期的定时会继续。")
                .fpFont(.micro)
                .foregroundStyle(FpColor.text3)
                .padding(.vertical, 8)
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
            settingMenu(title: "画面比例",
                        value: [("fit", "适应屏幕"), ("zoom", "裁剪填充"), ("fill", "拉伸填充")]
                            .first { $0.0 == settings.settings.playerAspect }?.1 ?? "适应屏幕",
                        options: [("fit", "适应屏幕"), ("zoom", "裁剪填充"), ("fill", "拉伸填充")]) { value in
                settings.update { $0.playerAspect = value }
            }
            settingMenu(title: "快进快退步长",
                        value: "\(settings.settings.seekStepSec) 秒",
                        options: [("5", "5 秒"), ("10", "10 秒"), ("30", "30 秒")]) { value in
                if let step = Int(value) { settings.update { $0.seekStepSec = step } }
            }
            settingMenu(title: "双击播放区",
                        value: settings.settings.doubleTapAction == "playPause" ? "播放/暂停" : "左右快进快退",
                        options: [("seek", "左右快进快退"), ("playPause", "播放/暂停")]) { value in
                settings.update { $0.doubleTapAction = value }
            }
            settingMenu(title: "音量增强",
                        value: audioBoostLabel,
                        options: [("-1", "自动"), ("0", "关闭"), ("1", "标准 +4 dB"), ("2", "强 +8 dB")]) { value in
                if let mode = Int(value) { settings.update { $0.audioBoost = mode } }
            }
            if registry.capabilities.has(Cap.episodes) {
                toggleRow("自动跳过片头片尾", subtitle: "优先使用内容源 skips 标记，未提供时使用全局秒数",
                          value: settings.settings.skipIntroOutro) { value in
                    settings.update { $0.skipIntroOutro = value }
                }
                if settings.settings.skipIntroOutro {
                    let seconds = [0, 5, 10, 15, 30, 60, 90, 120, 180]
                    settingMenu(title: "片头跳过秒数",
                                value: settings.settings.skipIntroSec == 0 ? "跟随内容源" : "\(settings.settings.skipIntroSec) 秒",
                                options: seconds.map { (String($0), $0 == 0 ? "跟随内容源" : "\($0) 秒") }) { value in
                        if let sec = Int(value) { settings.update { $0.skipIntroSec = sec } }
                    }
                    settingMenu(title: "片尾跳过秒数",
                                value: settings.settings.skipOutroSec == 0 ? "跟随内容源" : "\(settings.settings.skipOutroSec) 秒",
                                options: seconds.map { (String($0), $0 == 0 ? "跟随内容源" : "\($0) 秒") }) { value in
                        if let sec = Int(value) { settings.update { $0.skipOutroSec = sec } }
                    }
                }
            }
            toggleRow("预加载后续内容", subtitle: "提前准备当前之后的视频/剧集，不包含当前正在播放的内容",
                      value: settings.settings.preload) { value in
                settings.update { $0.preload = value }
            }
            if settings.settings.preload {
                toggleRow("仅 Wi-Fi 预加载", value: settings.settings.wifiOnlyPreload) { value in
                    settings.update { $0.wifiOnlyPreload = value }
                }
                let preloadCount = min(3, max(1, settings.settings.preloadCount))
                settingMenu(title: "预加载后续数量", value: "后续 \(preloadCount) 部/集",
                            options: [("1", "后续 1 部/集"), ("2", "后续 2 部/集"), ("3", "后续 3 部/集")]) { value in
                    if let count = Int(value) { settings.update { $0.preloadCount = count } }
                }
            }
            toggleRow("省流量模式", subtitle: "暂停预加载与预取；首次使用移动网络时默认开启",
                      value: settings.dataSaverActive(isWiFi: network.isWiFi)) { value in
                settings.update {
                    $0.dataSaver = value
                    $0.dataSaverUserSet = true
                }
            }
            toggleRow("仅 Wi-Fi 下载", subtitle: "移动网络下不开始新的离线下载",
                      value: settings.settings.downloadWifiOnly) { value in
                settings.update { $0.downloadWifiOnly = value }
            }
            settingMenu(title: "离线库配额", value: "\(settings.settings.downloadQuotaGb) GB",
                        options: [("5", "5 GB"), ("10", "10 GB"), ("20", "20 GB"),
                                  ("50", "50 GB"), ("100", "100 GB"), ("200", "200 GB")]) { value in
                if let quota = Int(value) {
                    settings.update { $0.downloadQuotaGb = quota }
                    downloadStore.enforceQuota()
                }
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
            if registry.capabilities.has(Cap.download) || !downloadStore.items.isEmpty {
                let totalBytes = downloadStore.items.reduce(Int64(0)) { $0 + $1.bytes }
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("离线下载").fpFont(.title).foregroundStyle(FpColor.text)
                        Text("\(downloadStore.items.count) 个任务 · \(FpFormat.bytes(totalBytes))")
                            .fpFont(.micro).fontWeight(.regular).foregroundStyle(FpColor.text3)
                    }
                    Spacer()
                    Button("清理") { showClearDownloads = true }
                        .buttonStyle(FpGhostButtonStyle())
                        .disabled(downloadStore.items.isEmpty)
                }
                .frame(minHeight: 56)
            }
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
            VStack(alignment: .leading, spacing: 8) {
                Text("将删除历史、收藏、设置、缓存与账号登录状态，已安装内容源会保留。")
                    .fpFont(.micro).foregroundStyle(FpColor.text3)
                Button(clearingAll ? "正在清除…" : "清除全部数据") { showClearAll = true }
                    .buttonStyle(FpGhostButtonStyle())
                    .disabled(clearingAll)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .frame(minHeight: 64)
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
            if settings.settings.hiddenAdvancedMode {
                Toggle(isOn: Binding(
                    get: { settings.settings.hiddenAdvancedMode },
                    set: { enabled in
                        settings.setHiddenAdvancedMode(enabled)
                        Task { await registry.syncAdultVisibility() }
                    }
                )) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("高级模式").fpFont(.title).foregroundStyle(FpColor.text)
                        Text("显示并使用标记为 18+ 的内容源")
                            .fpFont(.micro).fontWeight(.regular).foregroundStyle(FpColor.text3)
                    }
                }
                .tint(FpColor.accent)
                .frame(minHeight: 56)
                .transition(reduceMotion ? .opacity
                            : .opacity.combined(with: .scale(scale: 0.98, anchor: .top)))
            }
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
                Task {
                    await appUpdates.check(manual: true)
                    showUpdate = true
                }
            } label: {
                HStack {
                    Text(appUpdates.checking
                         ? "正在检查更新…"
                         : (appUpdates.available.map { "发现新版本 \($0.version)" } ?? "检查更新"))
                        .fpFont(.title).foregroundStyle(FpColor.text)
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
        .animation(FpMotion.animation(FpMotion.quick, reduceMotion: reduceMotion),
                   value: settings.settings.hiddenAdvancedMode)
    }

    private var diagnostics: some View {
        section("诊断") {
            Button {
                let copied = fpCopyDiagnosticReport(
                    registry: registry, settings: settings,
                    navigation: navigation, network: network
                )
                toast.show(copied ? "诊断信息已复制" : "复制失败，请重试")
            } label: {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("复制诊断信息").fpFont(.title).foregroundStyle(FpColor.text)
                        Text("版本、设备、当前源、网络与顶部回弹记录")
                            .fpFont(.micro).fontWeight(.regular).foregroundStyle(FpColor.text3)
                    }
                    Spacer()
                    Image(systemName: FpIcons.copy)
                        .font(.system(size: 13, weight: .semibold)).foregroundStyle(FpColor.text3)
                        .accessibilityHidden(true)
                }
                .frame(minHeight: 56)
                .contentShape(Rectangle())
            }
            .buttonStyle(FpCardButtonStyle())
            .accessibilityLabel("复制诊断信息")
            toggleRow("记录播放诊断", subtitle: "仅在本机保存最近一次播放状态与错误，不收集遥测",
                      value: settings.settings.diagnostics) { value in
                settings.update { $0.diagnostics = value }
                if !value { PlaybackDiagnosticsStore.clear() }
            }
            if settings.settings.diagnostics, let snapshot = PlaybackDiagnosticsStore.load() {
                infoRow("最近播放", snapshot.title)
                if !snapshot.episode.isEmpty { infoRow("剧集", snapshot.episode) }
                infoRow("清晰度", snapshot.quality.isEmpty ? snapshot.state : snapshot.quality)
                infoRow("倍速", String(format: "%.3g×", snapshot.rate))
                infoRow("缓冲", String(format: "%.0f%%", snapshot.buffered * 100))
                if !snapshot.error.isEmpty {
                    infoRow("错误", snapshot.error)
                }
                Button("清除诊断记录") {
                    PlaybackDiagnosticsStore.clear()
                    toast.show("播放诊断记录已清除")
                }
                .buttonStyle(FpGhostButtonStyle())
                .frame(minHeight: 48)
            }
            infoRow("当前源", registry.activeRecord?.name ?? "—")
            infoRow("协议", "SourceProtocol V1 / V2 · JavaScriptCore")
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
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 8) {
                RoundedRectangle(cornerRadius: 2, style: .continuous)
                    .fill(FpColor.accent)
                    .frame(width: 3, height: 13)
                    .accessibilityHidden(true)
                Text(title)
                    .fpFont(.micro)
                    .fontWeight(.semibold)
                    .tracking(0.8)
                    .foregroundStyle(FpColor.text2)
            }
            .padding(.leading, 4)
            .accessibilityAddTraits(.isHeader)
            VStack(alignment: .leading, spacing: 0) {
                content()
            }
            .padding(.horizontal, FpSpacing.x4)
            .padding(.vertical, 6)
            .fpSurfaceCard(padding: 0, radius: FpRadius.xl)
        }
    }

    private func toggleRow(_ title: String, subtitle: String = "", value: Bool,
                           onChange: @escaping (Bool) -> Void) -> some View {
        Toggle(isOn: Binding(get: { value }, set: onChange)) {
            VStack(alignment: .leading, spacing: 3) {
                Text(title).fpFont(.title).fontWeight(.medium).foregroundStyle(FpColor.text)
                if !subtitle.isEmpty { Text(subtitle).fpFont(.micro).foregroundStyle(FpColor.text3) }
            }.padding(.vertical, 6)
        }
        .tint(FpColor.accent)
        .frame(minHeight: 56)
        .overlay(alignment: .bottom) {
            Rectangle().fill(FpColor.divider.opacity(0.65)).frame(height: 1)
                .allowsHitTesting(false)
        }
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
            .overlay(alignment: .bottom) {
                Rectangle().fill(FpColor.divider.opacity(0.65)).frame(height: 1)
                    .allowsHitTesting(false)
            }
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
        .overlay(alignment: .bottom) {
            Rectangle().fill(FpColor.divider.opacity(0.55)).frame(height: 1)
                .allowsHitTesting(false)
        }
    }

}

private struct FeedbackSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var draft = ""
    @State private var sending = false
    @State private var sent = false
    @State private var error: String?
    @FocusState private var editing: Bool

    var body: some View {
        VStack(spacing: 0) {
            FpSheetHeader(title: "意见反馈", onClose: { dismiss() })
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
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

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
                    slider("显示区域", value: Double(settings.settings.danmakuArea), range: 25...100,
                           suffix: "%") { value in settings.update { $0.danmakuArea = value } }
                    VStack(alignment: .leading, spacing: 6) {
                        Text("默认颜色").fpFont(.body).foregroundStyle(FpColor.text2)
                        HStack(spacing: 8) {
                            ForEach(Array(Self.danmakuColors.enumerated()), id: \.offset) { _, option in
                                let hex = option.0
                                let name = option.1
                                Button {
                                    settings.update { $0.danmakuColor = hex }
                                } label: {
                                    Circle()
                                        .fill(Color(hexString: hex) ?? .white)
                                        .frame(width: 28, height: 28)
                                        .overlay {
                                            Circle().strokeBorder(
                                                settings.settings.danmakuColor.caseInsensitiveCompare(hex) == .orderedSame
                                                    ? FpColor.accent : FpColor.divider,
                                                lineWidth: settings.settings.danmakuColor.caseInsensitiveCompare(hex) == .orderedSame ? 3 : 1
                                            )
                                        }
                                        .frame(width: 40, height: 40)
                                        .contentShape(Rectangle())
                                }
                                .buttonStyle(FpCardButtonStyle())
                                .accessibilityLabel(name)
                                .accessibilityAddTraits(
                                    settings.settings.danmakuColor.caseInsensitiveCompare(hex) == .orderedSame ? .isSelected : []
                                )
                            }
                        }
                    }
                    .padding(.horizontal, FpSpacing.x4)
                    .padding(.vertical, FpSpacing.x2)
                    toggle("显示发送者", subtitle: "在弹幕前显示用户名",
                           value: settings.settings.danmakuShowUser) { value in
                        settings.update { $0.danmakuShowUser = value }
                    }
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

    private static let danmakuColors: [(String, String)] = [
        ("#FFFFFF", "白色"), ("#FF6B6B", "红色"), ("#F2B84B", "金色"),
        ("#6BB6FF", "蓝色"), ("#6BE39B", "绿色"), ("#C79BFF", "紫色"),
    ]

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

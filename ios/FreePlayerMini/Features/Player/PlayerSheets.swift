import SwiftUI

enum PlayerPanelLayout {
    static func isSide(_ size: CGSize) -> Bool {
        size.width > 560 && size.width > size.height * 1.2
    }
}

/// A local overlay works on iOS 16.0 without a UIKit presentation background or live blur.
struct PlayerModal<Content: View>: View {
    let compact: Bool
    let close: () -> Void
    @ViewBuilder var content: Content
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.accessibilityReduceTransparency) private var opaque
    @GestureState private var pull: CGFloat = 0

    var body: some View {
        GeometryReader { geo in
            let sidePanel = PlayerPanelLayout.isSide(geo.size)
            let panelWidth = min(geo.size.width - 16, sidePanel ? 440 : 600)
            let panelHeight = min(geo.size.height - 12,
                                  sidePanel ? geo.size.height : compact ? 342 : max(390, geo.size.height * 0.70))
            ZStack(alignment: sidePanel ? .trailing : .bottom) {
                Color.black.opacity(0.46).ignoresSafeArea()
                    .contentShape(Rectangle()).onTapGesture(perform: close).accessibilityHidden(true)
                VStack(spacing: 0) {
                    if !sidePanel {
                        dragHandle(side: false)
                    }
                    content
                        .overlay(alignment: .leading) {
                            if sidePanel { dragHandle(side: true) }
                        }
                }
                .frame(width: max(0, panelWidth), height: max(0, panelHeight), alignment: .top)
                .background(FpColor.cinemaPanel.opacity(opaque ? 1 : 0.96),
                            in: RoundedRectangle(cornerRadius: FpRadius.sheet, style: .continuous))
                .clipShape(RoundedRectangle(cornerRadius: FpRadius.sheet, style: .continuous))
                .padding(sidePanel ? .trailing : .bottom, 8)
                .offset(x: !reduceMotion && sidePanel ? pull : 0, y: !reduceMotion && !sidePanel ? pull : 0)
                .accessibilityElement(children: .contain)
                .accessibilityAddTraits(.isModal)
                .accessibilityAction(.escape) { close() }
            }
        }
    }

    private func dragHandle(side: Bool) -> some View {
        Capsule().fill(FpColor.cinemaText2.opacity(0.55))
            .frame(width: side ? 3 : 32, height: side ? 32 : 3)
            .frame(width: side ? 16 : nil, height: side ? 68 : 22)
            .frame(maxWidth: side ? nil : .infinity)
            .contentShape(Rectangle())
            .gesture(DragGesture(minimumDistance: 6)
                .updating($pull) { value, offset, _ in
                    offset = max(0, side ? value.translation.width : value.translation.height)
                }
                .onEnded { value in
                    let distance = side ? value.translation.width : value.translation.height
                    let projected = side ? value.predictedEndTranslation.width : value.predictedEndTranslation.height
                    if distance > 60 || projected > 140 { close() }
                })
            .accessibilityHidden(true)
    }
}

struct QualitySheet: View {
    let streams: [Stream]
    let selected: Stream?
    let renderedResolution: String
    let automatic: Bool
    let onAutomatic: () -> Void
    let onSelect: (Stream) -> Void
    let onClose: () -> Void

    var body: some View {
        VStack(spacing: FpSpacing.x2) {
            FpSheetHeader(title: "清晰度", subtitle: renderedResolution.isEmpty ? "当前分辨率尚未可用" : "当前播放 \(renderedResolution)", onClose: onClose)
            ScrollView {
                LazyVStack(spacing: 0) {
                    Button(action: onAutomatic) {
                        HStack {
                            Text("自动").fpFont(.title)
                            Spacer()
                            if automatic { Image(systemName: FpIcons.checkCircleFill) }
                        }
                        .foregroundStyle(automatic ? FpColor.accent : FpColor.text)
                        .padding(.horizontal, FpSpacing.x2).frame(minHeight: 56).contentShape(Rectangle())
                    }
                    .buttonStyle(FpCardButtonStyle())
                    .accessibilityAddTraits(automatic ? .isSelected : [])
                    Rectangle().fill(FpColor.divider).frame(height: 1).accessibilityHidden(true)
                    ForEach(Array(streams.enumerated()), id: \.offset) { index, stream in
                        qualityRow(stream, index: index)
                        if stream.url != streams.last?.url {
                            Rectangle().fill(FpColor.divider).frame(height: 1).accessibilityHidden(true)
                        }
                    }
                }
                .padding(.horizontal, FpSpacing.x4)
            }
        }
    }

    private func qualityRow(_ stream: Stream, index: Int) -> some View {
        let active = stream.url == selected?.url && !automatic
        return Button { onSelect(stream) } label: { qualityLabel(stream, index: index, active: active) }
            .buttonStyle(FpCardButtonStyle())
            .accessibilityAddTraits(active ? .isSelected : [])
    }

    private func qualityLabel(_ stream: Stream, index: Int, active: Bool) -> some View {
        let resolution = stream.displayQuality
        let label = stream.quality.isEmpty && stream.height == 0 && streams.count > 1
            ? "线路 \(index + 1)" : (resolution.isEmpty ? stream.label : resolution)
        let rawName = stream.quality.trimmingCharacters(in: .whitespacesAndNewlines)
        let showRawName = !rawName.isEmpty
            && Stream.resolutionLabel(rawName) == nil
            && rawName.caseInsensitiveCompare(label) != .orderedSame
        let notes = [showRawName ? rawName : "",
                     stream.codec.uppercased(), stream.container.uppercased()].filter { !$0.isEmpty }
        return HStack(spacing: FpSpacing.x3) {
            VStack(alignment: .leading, spacing: 3) {
                Text(label).fpFont(.title).foregroundStyle(active ? FpColor.accent : FpColor.text)
                if !notes.isEmpty {
                    Text(notes.joined(separator: " / ")).fpFont(.micro).foregroundStyle(FpColor.text3)
                }
            }
            Spacer(minLength: 4)
            Image(systemName: active ? FpIcons.checkCircleFill : FpIcons.circle)
                .font(.system(size: 19, weight: .medium))
                .foregroundStyle(active ? FpColor.accent : FpColor.text3)
                .accessibilityHidden(true)
        }
        .padding(.horizontal, FpSpacing.x2).padding(.vertical, FpSpacing.x2)
        .frame(minHeight: 60).contentShape(Rectangle())
    }
}

struct SpeedSheet: View {
    let current: Double
    let onSelect: (Double) -> Void
    let onCommit: () -> Void
    let onClose: () -> Void

    private let options: [Double] = [0.25, 0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0, 2.5, 3.0, 4.0, 5.0]
    private var stop: Binding<Double> {
        Binding(get: {
            let nearest = options.indices.min { abs(options[$0] - current) < abs(options[$1] - current) }
            return Double(nearest ?? 2)
        }, set: { value in
            onSelect(options[min(options.count - 1, max(0, Int(value.rounded())))])
        })
    }

    var body: some View {
        VStack(spacing: FpSpacing.x2) {
            FpSheetHeader(title: "播放倍速", onClose: onClose)
            ScrollView {
                VStack(spacing: FpSpacing.x3) {
                    Text(String(format: "%.3g×", current))
                        .fpFont(.display).monospacedDigit().foregroundStyle(FpColor.cinemaAccent)
                        .accessibilityHidden(true)
                    Slider(value: stop, in: 0...Double(options.count - 1), step: 1,
                           onEditingChanged: { if !$0 { onCommit() } })
                        .tint(FpColor.cinemaAccent)
                        .frame(minHeight: 44)
                        .accessibilityLabel("播放倍速")
                        .accessibilityValue(String(format: "%.3g 倍", current))
                    HStack {
                        Text("0.25×")
                        Spacer()
                        Text("5×")
                    }
                    .fpFont(.micro).foregroundStyle(FpColor.text3).accessibilityHidden(true)
                    if current != 1 {
                        Button("恢复原速") { onSelect(1); onCommit() }
                            .buttonStyle(FpGhostButtonStyle())
                    }
                }
                .padding(FpSpacing.x4)
            }
        }
        .onDisappear(perform: onCommit)
    }
}

private struct SleepTimerOption: Identifiable {
    let minutes: Int
    let label: String
    var id: Int { minutes }
}

struct SleepTimerSheet: View {
    @ObservedObject var sleepTimer: SleepTimerCenter
    let onClose: () -> Void

    private let options: [SleepTimerOption] = [
        SleepTimerOption(minutes: 0, label: "关闭定时"),
        SleepTimerOption(minutes: 15, label: "15 分钟后关闭"),
        SleepTimerOption(minutes: 30, label: "30 分钟后关闭"),
        SleepTimerOption(minutes: 45, label: "45 分钟后关闭"),
        SleepTimerOption(minutes: 60, label: "1 小时后关闭"),
        SleepTimerOption(minutes: 90, label: "1.5 小时后关闭"),
        SleepTimerOption(minutes: 120, label: "2 小时后关闭"),
    ]

    var body: some View {
        VStack(spacing: 0) {
            FpSheetHeader(
                title: "定时关闭程序",
                subtitle: sleepTimer.isActive ? "\(sleepTimer.statusText) · 到点保存进度并退出" : "到点后保存进度并关闭程序",
                onClose: onClose
            )
            ScrollView {
                VStack(spacing: 0) {
                    ForEach(options) { option in
                        let active = option.minutes == 0
                            ? !sleepTimer.isActive
                            : sleepTimer.minutes == option.minutes
                        Button {
                            if option.minutes == 0 {
                                sleepTimer.cancel()
                            } else {
                                sleepTimer.start(minutes: option.minutes)
                            }
                            onClose()
                        } label: {
                            HStack(spacing: FpSpacing.x3) {
                                Text(option.label)
                                    .fpFont(.title)
                                    .fontWeight(active ? .semibold : .regular)
                                    .foregroundStyle(active ? FpColor.accent : FpColor.text)
                                Spacer(minLength: FpSpacing.x1)
                                if active {
                                    Image(systemName: FpIcons.check)
                                        .font(.system(size: 13, weight: .semibold))
                                        .foregroundStyle(FpColor.accent)
                                        .accessibilityHidden(true)
                                }
                            }
                            .padding(.horizontal, FpSpacing.x3)
                            .frame(minHeight: 52)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(FpCardButtonStyle())
                        .accessibilityIdentifier("sleep-option-\(option.minutes)")
                    }
                }
                .padding(FpSpacing.x3)
            }
        }
    }
}

struct MoreSheet<Actions: View>: View {
    let canQuality: Bool
    let canEpisodes: Bool
    let canDanmaku: Bool
    let rate: Double
    let qualityLabel: String
    let aspectLabel: String
    let episodeLabel: String
    let onQuality: () -> Void
    let onAspect: () -> Void
    let onSpeed: () -> Void
    let onEpisodes: () -> Void
    let onDanmaku: () -> Void
    let onSettings: () -> Void
    let onClose: () -> Void

    @ViewBuilder var actions: Actions

    var body: some View {
        VStack(spacing: 0) {
            FpSheetHeader(title: "更多", onClose: onClose)
            ScrollView {
                VStack(spacing: 0) {
                    if canQuality {
                        row(icon: FpIcons.quality, title: "清晰度", subtitle: qualityLabel,
                            identifier: "player-option-quality", action: onQuality)
                    }
                    row(icon: FpIcons.speed, title: "倍速", subtitle: String(format: "%.3g×", rate),
                        identifier: "player-option-speed", action: onSpeed)
                    row(icon: "aspectratio", title: "画面比例", subtitle: aspectLabel,
                        identifier: "player-option-aspect", action: onAspect)
                    if canEpisodes {
                        row(icon: FpIcons.list, title: "选集", subtitle: episodeLabel,
                            identifier: "player-option-episodes", action: onEpisodes)
                    }
                    if canDanmaku {
                        row(icon: FpIcons.danmaku, title: "弹幕列表", subtitle: "",
                            identifier: "player-option-danmaku", action: onDanmaku)
                    }
                    actions.padding(.horizontal, FpSpacing.x2)
                }
                .padding(.horizontal, FpSpacing.x3)
            }
            Divider().overlay(FpColor.divider).padding(.horizontal, FpSpacing.x4)
            row(icon: FpIcons.settings, title: "播放设置", subtitle: "",
                identifier: "player-option-settings", action: onSettings)
                .padding(.horizontal, FpSpacing.x3).padding(.bottom, FpSpacing.x2)
        }
    }

    private func row(icon: String, title: String, subtitle: String, identifier: String,
                     action: @escaping () -> Void) -> some View {
        PlayerOptionRow(icon: icon, title: title, value: subtitle, identifier: identifier, action: action)
    }
}

struct AspectSheet: View {
    let current: String
    let onSelect: (String) -> Void
    let onClose: () -> Void

    private let options: [(value: String, label: String, note: String)] = [
        ("fit", "适应", "完整显示画面，保留原始比例"),
        ("zoom", "铺满", "裁切边缘填满屏幕"),
        ("fill", "拉伸", "拉伸画面填满屏幕"),
    ]

    var body: some View {
        VStack(spacing: 0) {
            FpSheetHeader(title: "画面比例", onClose: onClose)
            ScrollView {
                LazyVStack(spacing: 0) {
                    ForEach(Array(options.enumerated()), id: \.offset) { index, option in
                        Button {
                            onSelect(option.value)
                            onClose()
                        } label: {
                            HStack(spacing: FpSpacing.x3) {
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(option.label).fpFont(.title).foregroundStyle(FpColor.text)
                                    Text(option.note).fpFont(.micro).foregroundStyle(FpColor.text3)
                                }
                                Spacer(minLength: 4)
                                Image(systemName: option.value == current ? FpIcons.checkCircleFill : FpIcons.circle)
                                    .font(.system(size: 19, weight: .medium))
                                    .foregroundStyle(option.value == current ? FpColor.accent : FpColor.text3)
                                    .accessibilityHidden(true)
                            }
                            .padding(.horizontal, FpSpacing.x2).padding(.vertical, FpSpacing.x2)
                            .frame(minHeight: 58).contentShape(Rectangle())
                        }
                        .buttonStyle(FpCardButtonStyle())
                        .accessibilityAddTraits(option.value == current ? .isSelected : [])
                        .accessibilityIdentifier("player-aspect-\(option.value)")
                        if index + 1 < options.count {
                            Rectangle().fill(FpColor.divider).frame(height: 1).accessibilityHidden(true)
                        }
                    }
                }
                .padding(.horizontal, FpSpacing.x4)
            }
        }
    }
}

struct PlayerSettingsSheet: View {
    @ObservedObject var vm: PlayerViewModel
    @ObservedObject var settings: SettingsStore
    let showAutoNext: Bool
    let onDanmakuSettings: (() -> Void)?
    let onBack: () -> Void
    let onClose: () -> Void

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 0) {
                FpIconButton(icon: FpIcons.back, label: "返回更多", action: onBack)
                FpSheetHeader(title: "播放设置", onClose: onClose)
            }
            .padding(.leading, FpSpacing.x2)
            ScrollView {
                VStack(alignment: .leading, spacing: FpSpacing.x3) {
                    if showAutoNext {
                        FpSettingRow(title: "自动播放下一集") {
                            FpToggle(title: "自动播放下一集", isOn: Binding(
                                get: { settings.settings.autoNext },
                                set: { value in settings.update { $0.autoNext = value } }
                            ))
                        }
                    }
                    VStack(alignment: .leading, spacing: 6) {
                        Text("画面比例").fpFont(.body).foregroundStyle(FpColor.text)
                        HStack(spacing: FpSpacing.x2) {
                            ForEach(["fit", "zoom", "fill"], id: \.self) { value in
                                let label = value == "fit" ? "适应" : (value == "zoom" ? "铺满" : "拉伸")
                                Button(label) {
                                    settings.update { $0.playerAspect = value }
                                }
                                .fpFont(.body)
                                .foregroundStyle(settings.settings.playerAspect == value ? FpColor.accent : FpColor.text2)
                                .fontWeight(settings.settings.playerAspect == value ? .semibold : .regular)
                                .frame(maxWidth: .infinity, minHeight: 44)
                                .background(Color.clear)
                                .overlay(alignment: .bottom) {
                                    Capsule()
                                        .fill(settings.settings.playerAspect == value ? FpColor.accent : Color.clear)
                                        .frame(width: 20, height: 2)
                                        .offset(y: 2)
                                        .accessibilityHidden(true)
                                }
                                .buttonStyle(FpCardButtonStyle())
                                .accessibilityAddTraits(settings.settings.playerAspect == value ? .isSelected : [])
                            }
                        }
                    }
                    .padding(.horizontal, FpSpacing.x4)
                    VStack(alignment: .leading, spacing: 0) {
                        Text("播放器音量").fpFont(.body).foregroundStyle(FpColor.text)
                        Slider(value: Binding(get: { vm.volume }, set: vm.setVolume), in: 0...1)
                            .tint(FpColor.cinemaAccent).frame(minHeight: 44)
                            .accessibilityLabel("播放器音量")
                    }
                    if let onDanmakuSettings {
                        PlayerOptionRow(icon: FpIcons.danmaku, title: "弹幕显示设置", value: "",
                                        identifier: "player-option-danmaku-settings", action: onDanmakuSettings)
                    }
                }
                .padding(FpSpacing.x4)
            }
        }
    }
}

private struct PlayerOptionRow: View {
    let icon: String
    let title: String
    let value: String
    let identifier: String
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: FpSpacing.x3) {
                Image(systemName: icon)
                    .font(.system(size: 17, weight: .semibold))
                    .foregroundStyle(FpColor.text2)
                    .frame(width: 28)
                    .accessibilityHidden(true)
                Text(title).fpFont(.title).foregroundStyle(FpColor.text)
                Spacer(minLength: FpSpacing.x1)
                if !value.isEmpty {
                    Text(value).fpFont(.body).foregroundStyle(FpColor.text3).lineLimit(1)
                }
                Image(systemName: FpIcons.chevronRight)
                    .font(.system(size: 11, weight: .semibold))
                    .foregroundStyle(FpColor.text3)
                    .accessibilityHidden(true)
            }
            .padding(.horizontal, FpSpacing.x2)
            .frame(minHeight: 52)
            .contentShape(Rectangle())
        }
        .buttonStyle(FpCardButtonStyle())
        .accessibilityIdentifier(identifier)
    }
}

struct DanmakuPanel: View {
    @ObservedObject var vm: PlayerViewModel
    @ObservedObject var clock: PlayerClock
    @ObservedObject var settings: SettingsStore
    var initialDraft: String = ""
    var onNeedLogin: ((String) -> Void)? = nil
    let onClose: () -> Void
    var onBack: (() -> Void)? = nil
    @EnvironmentObject private var registry: SourceRegistry
    @State private var draft = ""
    @State private var sending = false

    var body: some View {
        VStack(spacing: 0) {
            if let onBack {
                HStack(spacing: 0) {
                    FpIconButton(icon: FpIcons.back, label: "返回播放设置", action: onBack)
                    FpSheetHeader(title: "弹幕显示设置", onClose: onClose)
                }
                .padding(.leading, FpSpacing.x2)
                settingsTab
            } else {
                FpSheetHeader(title: "弹幕列表", subtitle: vm.danmakuNotice, onClose: onClose)
                listTab
                if vm.source.supports(Cap.danmakuSend) { inputBar }
            }
        }
        .onAppear {
            if draft.isEmpty, !initialDraft.isEmpty { draft = initialDraft }
        }
    }

    private var listTab: some View {
        Group {
            if vm.danmakuLines.isEmpty {
                FpStateView(icon: FpIcons.danmaku, title: "还没有弹幕")
                    .frame(maxHeight: .infinity)
            } else {
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 0) {
                        ForEach(vm.danmakuLines) { line in
                            Button {
                                vm.seek(to: line.time)
                            } label: {
                                HStack(alignment: .top, spacing: FpSpacing.x2) {
                                    Text(fpDuration(fpMillis(line.time)))
                                        .fpFont(.micro).foregroundStyle(FpColor.text3)
                                        .frame(width: 44, alignment: .leading)
                                    Text(line.text)
                                        .fpFont(.body).foregroundStyle(FpColor.text)
                                    Spacer(minLength: 0)
                                }
                                .padding(.horizontal, FpSpacing.x4)
                                .padding(.vertical, 6)
                                .fontWeight(abs(line.time - clock.position) < 15 ? .bold : .regular)
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(FpCardButtonStyle())
                            .accessibilityLabel("跳转到弹幕 \(fpDuration(fpMillis(line.time)))")
                        }
                    }
                    .padding(.vertical, FpSpacing.x2)
                }
            }
        }
    }

    private var settingsTab: some View {
        ScrollView {
            VStack(spacing: 0) {
                DanmakuPreview(settings: settings.settings)
                sliderRow("字号", value: Double(settings.settings.danmakuFontSp), range: 12...28, step: 1,
                          suffix: "pt") { value in
                    settings.update { $0.danmakuFontSp = Int(value) }
                }
                sliderRow("不透明度", value: Double(settings.settings.danmakuOpacity), range: 25...100, step: 5,
                          suffix: "%") { value in
                    settings.update { $0.danmakuOpacity = Int(value) }
                }
                sliderRow("速度", value: Double(settings.settings.danmakuSpeed), range: 50...250, step: 10,
                          suffix: "%") { value in
                    settings.update { $0.danmakuSpeed = Int(value) }
                }
                sliderRow("显示行数", value: Double(settings.settings.danmakuLines), range: 2...12, step: 1,
                          suffix: "行") { value in
                    settings.update { $0.danmakuLines = Int(value) }
                }
                sliderRow("密度", value: Double(settings.settings.danmakuDensity), range: 30...100, step: 10,
                          suffix: "%") { value in
                    settings.update { $0.danmakuDensity = Int(value) }
                }
                sliderRow("显示区域", value: Double(settings.settings.danmakuArea), range: 25...100, step: 5,
                          suffix: "%") { value in
                    settings.update { $0.danmakuArea = Int(value) }
                }
                VStack(alignment: .leading, spacing: 8) {
                    Text("弹幕颜色").fpFont(.body).foregroundStyle(FpColor.text2)
                    HStack(spacing: FpSpacing.x2) {
                        ForEach(danmakuColors, id: \.self) { value in
                            let selected = settings.settings.danmakuColor.caseInsensitiveCompare(value) == .orderedSame
                            Button {
                                settings.update { $0.danmakuColor = value }
                            } label: {
                                Circle()
                                    .fill(swatchColor(value))
                                    .frame(width: 28, height: 28)
                                    .overlay {
                                        Circle().strokeBorder(selected ? FpColor.accent : FpColor.divider,
                                                              lineWidth: selected ? 2 : 1)
                                    }
                                    .frame(width: 44, height: 44)
                                    .contentShape(Rectangle())
                            }
                            .buttonStyle(FpCardButtonStyle())
                            .accessibilityLabel("弹幕颜色 \(value)")
                            .accessibilityAddTraits(selected ? .isSelected : [])
                        }
                    }
                }
                .padding(.horizontal, FpSpacing.x4)
                FpSettingRow(title: "显示发送者", subtitle: "弹幕前显示用户名") {
                    FpToggle(title: "显示发送者", isOn: Binding(
                        get: { settings.settings.danmakuShowUser },
                        set: { value in settings.update { $0.danmakuShowUser = value } }
                    ))
                }
                .padding(.horizontal, FpSpacing.x4)
                FpSettingRow(title: "隐藏重复", subtitle: "20 秒内相同内容只显示一次") {
                    FpToggle(title: "隐藏重复", isOn: Binding(
                        get: { settings.settings.danmakuDedupe },
                        set: { value in settings.update { $0.danmakuDedupe = value } }
                    ))
                }
                .padding(.horizontal, FpSpacing.x4)
                FpSettingRow(title: "智能防遮挡", subtitle: "避开顶部标题与底部控制条") {
                    FpToggle(title: "智能防遮挡", isOn: Binding(
                        get: { settings.settings.danmakuAvoidOverlay },
                        set: { value in settings.update { $0.danmakuAvoidOverlay = value } }
                    ))
                }
                .padding(.horizontal, FpSpacing.x4)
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
                .padding(.top, FpSpacing.x2)
                Button("恢复默认") {
                    settings.resetDanmakuSettings()
                    vm.danmakuEnabled = true
                    settings.update { $0.danmakuEnabled = true }
                }
                .buttonStyle(FpGhostButtonStyle())
                .padding(.vertical, FpSpacing.x3)
            }
            .padding(.bottom, FpSpacing.x4)
        }
        .scrollDismissesKeyboard(.interactively)
    }

    private var danmakuColors: [String] {
        ["#FFFFFF", "#FF6B6B", "#FFD166", "#6BCB77", "#4D96FF", "#E066FF"]
    }

    private func swatchColor(_ raw: String) -> Color {
        var value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if value.hasPrefix("#") { value.removeFirst() }
        guard value.count == 6, let number = UInt32(value, radix: 16) else { return .white }
        return Color(red: Double((number >> 16) & 0xFF) / 255,
                     green: Double((number >> 8) & 0xFF) / 255,
                     blue: Double(number & 0xFF) / 255)
    }

    private func sliderRow(_ title: String, value: Double, range: ClosedRange<Double>, step: Double,
                           suffix: String, onChange: @escaping (Double) -> Void) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            HStack {
                Text(title).fpFont(.body).foregroundStyle(FpColor.text2)
                Spacer()
                Text("\(Int(value))\(suffix)")
                    .fpFont(.micro).foregroundStyle(FpColor.text3)
                    
            }
            Slider(value: Binding(get: { value }, set: onChange), in: range, step: step)
                .tint(FpColor.accent)
                .accessibilityLabel(title)
                .accessibilityValue("\(Int(value))\(suffix)")
        }
        .padding(.horizontal, FpSpacing.x4)
        .padding(.vertical, FpSpacing.x2)
    }

    private var inputBar: some View {
        HStack(spacing: FpSpacing.x2) {
            TextField("发送弹幕…", text: $draft)
                .fpFont(.body)
                .onChange(of: draft) { value in
                    if value.count > 60 { draft = String(value.prefix(60)) }
                }
                .fpInputField()
            Button {
                let text = draft.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !text.isEmpty, !sending else { return }
                if vm.source.supports(Cap.auth), !registry.account.loggedIn {
                    onNeedLogin?(text)
                    return
                }
                sending = true
                Task {
                    let ok = await vm.sendDanmaku(text)
                    if ok {
                        draft = ""
                    } else if vm.danmakuSendNeedsLogin {
                        onNeedLogin?(text)
                    }
                    sending = false
                }
            } label: {
                if sending {
                    ProgressView().tint(FpColor.text).frame(width: 52, height: 44)
                } else {
                    Text("发送").fpFont(.body).fontWeight(.semibold)
                        .frame(width: 60, height: 44)
                }
            }
            .buttonStyle(FpPrimaryButtonStyle(compact: true))
            .disabled(draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || sending)
            .accessibilityLabel("发送")
            .accessibilityValue(sending ? "正在发送" : "")
        }
        .padding(.horizontal, FpSpacing.x4)
        .padding(.vertical, FpSpacing.x2)
        .background(FpColor.bg)
    }
}

import SwiftUI
import UIKit

struct SourcesView: View {
    @EnvironmentObject private var registry: SourceRegistry
    @EnvironmentObject private var navigation: NavigationCoordinator
    @EnvironmentObject private var toast: ToastCenter
    @Environment(\.dismiss) private var dismiss

    @State private var showAdd = false
    @State private var showGateway = false
    @State private var deleteTarget: SourceRecord?
    @State private var showDeleteConfirm = false
    @State private var busyId = ""

    var body: some View {
        VStack(spacing: 0) {
            FpTopBar(title: "内容源", onBack: { dismiss() }) {
                Button {
                    showAdd = true
                } label: {
                    Image(systemName: FpIcons.plus)
                        .font(.system(size: 17, weight: .semibold))
                        .foregroundStyle(FpColor.accent)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(FpCardButtonStyle())
                .accessibilityLabel("添加内容源")
            }
            ScrollView {
                VStack(alignment: .leading, spacing: FpSpacing.x2) {
                    if registry.sources.isEmpty {
                        FpStateView(
                            icon: FpIcons.localSource,
                            title: "还没有内容源",
                            message: "从推荐源安装脚本，或手动添加远程地址 / 本地 JS。",
                            actionTitle: "添加内容源",
                            action: { showAdd = true }
                        )
                    }
                    ForEach(registry.enabledSources) { record in
                        sourceRow(record)
                    }
                    if registry.sources.contains(where: { !$0.enabled && (registry.settingsAllowAdult || !$0.isAdultSource) }) {
                        DisclosureGroup {
                            ForEach(registry.sources.filter { !$0.enabled && (registry.settingsAllowAdult || !$0.isAdultSource) }) { record in
                                sourceRow(record)
                            }
                        } label: {
                            Text("已停用").fpFont(.body).foregroundStyle(FpColor.text2).frame(minHeight: 44)
                        }
                        .padding(.horizontal, FpSpacing.x4).tint(FpColor.text)
                    }
                    Button {
                        registry.presentOfficialPicker()
                    } label: {
                        Label("官方推荐", systemImage: FpIcons.plus).fpFont(.body)
                            .foregroundStyle(FpColor.text2).frame(minHeight: 44).contentShape(Rectangle())
                    }
                    .buttonStyle(FpCardButtonStyle()).padding(.horizontal, FpSpacing.x4)
                    Button {
                        Task {
                            let repaired = await registry.repairLocalJsPaths()
                            let updated = await registry.syncInstalledLocalSources()
                            if updated.isEmpty {
                                toast.show(repaired > 0 ? "已修复 \(repaired) 个本地脚本路径" : "本地脚本已是最新")
                            } else {
                                toast.show("已更新 \(updated.count) 个本地脚本")
                            }
                        }
                    } label: {
                        Label("一键修复/更新本地脚本", systemImage: "arrow.triangle.2.circlepath")
                            .fpFont(.body)
                            .foregroundStyle(FpColor.text2)
                            .frame(minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(FpSecondaryButtonStyle(compact: true))
                    .padding(.horizontal, FpSpacing.x4)
                    Button { Task { await registry.refreshList() } } label: {
                        Label("刷新列表", systemImage: FpIcons.retry).fpFont(.body)
                            .foregroundStyle(FpColor.text2).frame(minHeight: 40).contentShape(Rectangle())
                    }
                    .buttonStyle(FpSecondaryButtonStyle(compact: true))
                    .padding(.horizontal, FpSpacing.x4)
                    .padding(.top, 4)
                }
                .padding(.vertical, FpSpacing.x3)
                .padding(.bottom, FpSpacing.x8)
                .frame(maxWidth: 720)
                .frame(maxWidth: .infinity)
            }
        }
        .background(FpCanvas())
        .toolbar(.hidden, for: .navigationBar)
        .sheet(isPresented: $showAdd) {
            AddSourceView()
                .environmentObject(registry)
                .environmentObject(navigation)
                .environmentObject(toast)
                .presentationDetents([.large])
        }
        .sheet(isPresented: $showGateway) {
            RemoteGatewaySheet()
                .environmentObject(registry)
                .environmentObject(navigation)
                .environmentObject(toast)
                .presentationDetents([.large])
        }
        .confirmationDialog("删除这个内容源？", isPresented: $showDeleteConfirm) {
            Button("删除", role: .destructive) {
                if let record = deleteTarget {
                    Task { await delete(record) }
                }
            }
            Button("取消", role: .cancel) {}
        } message: {
            Text("将删除源文件、凭据与本地关联记录，无法恢复。")
        }
    }

    private func sourceRow(_ record: SourceRecord) -> some View {
        let active = registry.activeRecord?.id == record.id
        let status = registry.recordState(record)
        return HStack(alignment: .top, spacing: FpSpacing.x3) {
            Button {
                switchSource(record)
            } label: {
                HStack(alignment: .top, spacing: FpSpacing.x3) {
                    Image(systemName: record.isGateway ? FpIcons.network : FpIcons.localSource)
                        .font(.system(size: 18, weight: .semibold))
                        .foregroundStyle(active ? FpColor.accent : FpColor.text2)
                        .frame(width: 38, height: 38)
                        .background(active ? FpColor.accentSoft : FpColor.surfaceStrong,
                                    in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                        .accessibilityHidden(true)
                    VStack(alignment: .leading, spacing: 4) {
                        Text(record.name).fpFont(.title).foregroundStyle(FpColor.text)
                        if !record.enabled {
                            Text("轻点启用").fpFont(.body).foregroundStyle(FpColor.text3)
                        } else if record.needsRemoteGateway {
                            Text("配置 HTTPS 远程网关").fpFont(.body).foregroundStyle(FpColor.text2)
                        } else if case .error(let message) = status {
                            Text(message).fpFont(.body).foregroundStyle(FpColor.text2)
                                .lineLimit(3).fixedSize(horizontal: false, vertical: true)
                            Text("轻点重试").fpFont(.micro).foregroundStyle(FpColor.text)
                        } else if !record.packageVersion.isEmpty {
                            Text("v\(record.packageVersion)").fpFont(.micro).foregroundStyle(FpColor.text3)
                        }
                    }
                    Spacer(minLength: 0)
                    if busyId == record.id || status == .loading {
                        ProgressView().tint(FpColor.text)
                    } else if active && status == .ready {
                        Image(systemName: FpIcons.checkCircleFill).font(.title3).foregroundStyle(FpColor.accent)
                            .accessibilityHidden(true)
                    }
                }
                .multilineTextAlignment(.leading).frame(minHeight: 48)
                .contentShape(Rectangle())
            }
            .buttonStyle(FpCardButtonStyle())
            .disabled(!busyId.isEmpty)
            .accessibilityValue(active && status == .ready ? "当前内容源" : "")
            .accessibilityAddTraits(active && status == .ready ? .isSelected : [])

            Menu {
                if record.isGateway && record.enabled {
                    Button("配置远程网关") { showGateway = true }
                }
                if active && record.enabled {
                    Button("重新加载") { Task { await reloadActive(record) } }
                }
                if active && record.kind == .protocolSource && record.enabled {
                    Button("刷新源清单") { Task { await refreshManifest(record) } }
                }
                if record.isLocalJs && !record.packageUrl.isEmpty {
                    Button("检查并更新脚本") { Task { await updateScript(record) } }
                }
                Button(record.enabled ? "禁用" : "启用") {
                    Task {
                        do { try await registry.setEnabled(record.id, enabled: !record.enabled) }
                        catch { toast.show((error as? SourceError)?.message ?? "操作失败") }
                    }
                }
                Button("删除", role: .destructive) {
                    deleteTarget = record
                    showDeleteConfirm = true
                }
                Button("查看能力") {
                    toast.show(manifest(for: record)?.capabilities.sorted().joined(separator: " · ") ?? "尚未加载")
                }
            } label: {
                Image(systemName: FpIcons.more)
                    .font(.system(size: 17, weight: .semibold))
                    .foregroundStyle(FpColor.text3)
                    .frame(width: 44, height: 44)
            }
            .accessibilityLabel("管理内容源").disabled(!busyId.isEmpty)
        }
        .padding(14)
        .padding(.leading, active ? 8 : 0)
        .background {
            ZStack {
                RoundedRectangle(cornerRadius: FpRadius.xl, style: .continuous)
                    .fill(LinearGradient(colors: [FpColor.surfaceRaised, FpColor.surfaceMuted],
                                         startPoint: .topLeading, endPoint: .bottomTrailing))
                if active {
                    RoundedRectangle(cornerRadius: 2, style: .continuous)
                        .fill(FpColor.accent)
                        .frame(width: 3)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.leading, 4)
                        .padding(.vertical, 14)
                }
            }
        }
        .overlay {
            RoundedRectangle(cornerRadius: FpRadius.xl, style: .continuous)
                .strokeBorder(active ? FpColor.accent.opacity(0.55) : FpColor.divider, lineWidth: 1)
                .allowsHitTesting(false)
        }
        .shadow(color: Color.black.opacity(active ? 0.22 : 0.12), radius: 14, y: 8)
        .padding(.horizontal, FpSpacing.x4)
        .padding(.vertical, 4)
    }

    private func switchSource(_ record: SourceRecord) {
        guard busyId.isEmpty else { return }
        if !record.enabled {
            busyId = record.id
            Task {
                defer { busyId = "" }
                do { try await registry.setEnabled(record.id, enabled: true) }
                catch { toast.show((error as? SourceError)?.message ?? "启用失败") }
            }
            return
        }
        if record.needsRemoteGateway { showGateway = true; return }
        if registry.activeRecord?.id == record.id && registry.status == .ready {
            navigation.returnHomeAfterSourceSwitch()
            dismiss()
            return
        }
        busyId = record.id
        Task {
            await registry.select(record.id)
            busyId = ""
            if registry.status == .ready {
                navigation.returnHomeAfterSourceSwitch()
                dismiss()
            } else {
                toast.show(registry.status.message.isEmpty ? "切换失败" : registry.status.message)
            }
        }
    }

    private func delete(_ record: SourceRecord) async {
        do {
            try await registry.deleteSource(record.id)
            toast.show("已删除 \(record.name)")
        } catch {
            toast.show((error as? SourceError)?.message ?? "删除失败")
        }
    }

    private func reloadActive(_ record: SourceRecord) async {
        guard busyId.isEmpty else { return }
        busyId = record.id
        defer { busyId = "" }
        await registry.reloadActive()
        if registry.status == .ready {
            toast.show("已重新加载 \(record.name)")
        } else {
            toast.show(registry.status.message.isEmpty ? "重新加载失败" : registry.status.message)
        }
    }

    private func refreshManifest(_ record: SourceRecord) async {
        guard busyId.isEmpty else { return }
        busyId = record.id
        defer { busyId = "" }
        do {
            try await registry.refreshActiveManifest()
            toast.show("已刷新 \(record.name) 源清单")
        } catch {
            toast.show((error as? SourceError)?.message ?? "刷新失败")
        }
    }

    private func updateScript(_ record: SourceRecord) async {
        guard busyId.isEmpty else { return }
        busyId = record.id
        defer { busyId = "" }
        do {
            let changed = try await registry.updateLocalJsSource(record)
            if changed {
                toast.show("已更新 \(record.name)")
                if registry.activeRecord?.id == record.id {
                    await registry.reloadActive()
                }
            } else {
                toast.show("\(record.name) 已是最新版本")
            }
        } catch {
            toast.show((error as? SourceError)?.message ?? "更新失败")
        }
    }

    private func manifest(for record: SourceRecord) -> SourceManifest? {
        if registry.activeRecord?.id == record.id, let manifest = registry.activeManifest {
            return manifest
        }
        return record.manifestJson.isEmpty ? nil : parseJSONObject(record.manifestJson).map(SourceManifest.from)
    }

}

struct SourceSwitcherSheet: View {
    @EnvironmentObject private var registry: SourceRegistry
    @EnvironmentObject private var switcher: SourceSwitcher
    @EnvironmentObject private var navigation: NavigationCoordinator
    @EnvironmentObject private var toast: ToastCenter
    @Environment(\.dismiss) private var dismiss
    @State private var showGateway = false
    @State private var busyId = ""

    var body: some View {
        VStack(spacing: 0) {
            FpSheetHeader(title: "切换内容源", onClose: { switcher.isPresented = false })
            ScrollView {
                VStack(spacing: FpSpacing.x2) {
                    ForEach(registry.enabledSources) { record in
                        Button {
                            if record.needsRemoteGateway {
                                showGateway = true
                            } else {
                                switchTo(record)
                            }
                        } label: {
                            HStack(spacing: FpSpacing.x3) {
                                ZStack {
                                    Image(systemName: FpIcons.network)
                                        .font(.system(size: 20, weight: .semibold))
                                        .foregroundStyle(registry.activeRecord?.id == record.id ? FpColor.accent : FpColor.text2)
                                        .accessibilityHidden(true)
                                }
                                .frame(width: 44, height: 44)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(record.name).fpFont(.title).foregroundStyle(FpColor.text)
                                    if case .error(let message) = registry.recordState(record) {
                                        Text(message).fpFont(.micro).foregroundStyle(FpColor.text2)
                                            .lineLimit(3).fixedSize(horizontal: false, vertical: true)
                                        Text("轻点重试").fpFont(.micro).foregroundStyle(FpColor.text)
                                    } else if record.needsRemoteGateway {
                                        Text("配置 HTTPS 远程网关").fpFont(.micro).foregroundStyle(FpColor.text2)
                                    }
                                }
                                Spacer()
                                if busyId == record.id {
                                    ProgressView().tint(FpColor.accent)
                                } else if registry.activeRecord?.id == record.id && registry.status == .ready {
                                    Image(systemName: FpIcons.check)
                                        .font(.system(size: 15, weight: .bold))
                                        .foregroundStyle(FpColor.accent)
                                        .accessibilityHidden(true)
                                }
                            }
                            .padding(FpSpacing.x2)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(FpCardButtonStyle())
                        .disabled(!busyId.isEmpty)
                        .accessibilityAddTraits(registry.activeRecord?.id == record.id && registry.status == .ready ? .isSelected : [])
                    }
                }
                .padding(FpSpacing.x4)
            }
            Button {
                switcher.isPresented = false
                navigation.open(.sources)
            } label: {
                Text("添加或管理内容源").fpFont(.title)
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(FpSecondaryButtonStyle())
            .padding(.horizontal, FpSpacing.x4)
            .padding(.bottom, FpSpacing.x4)
        }
        .background(FpCanvas())
        .sheet(isPresented: $showGateway) {
            RemoteGatewaySheet(onConnected: { switcher.isPresented = false })
                .environmentObject(registry)
                .environmentObject(navigation)
                .environmentObject(toast)
                .presentationDetents([.large])
        }
    }

    private func switchTo(_ record: SourceRecord) {
        guard busyId.isEmpty else { return }
        if registry.activeRecord?.id == record.id && registry.status == .ready {
            navigation.returnHomeAfterSourceSwitch()
            switcher.isPresented = false
            return
        }
        guard record.enabled else {
            toast.show("该内容源已禁用")
            return
        }
        busyId = record.id
        Task {
            await registry.select(record.id)
            busyId = ""
            if registry.status == .ready {
                navigation.returnHomeAfterSourceSwitch()
                switcher.isPresented = false
            } else {
                toast.show(registry.status.message.isEmpty ? "切换失败" : registry.status.message)
            }
        }
    }
}

struct RemoteGatewaySheet: View {
    var onConnected: (() -> Void)? = nil
    @EnvironmentObject private var registry: SourceRegistry
    @EnvironmentObject private var navigation: NavigationCoordinator
    @EnvironmentObject private var toast: ToastCenter
    @Environment(\.dismiss) private var dismiss
    @State private var url = ""
    @State private var manifest: SourceManifest?
    @State private var validating = false
    @State private var saving = false
    @State private var error: String?

    private var headerCloseAction: (() -> Void)? { { dismiss() } }

    var body: some View {
        VStack(spacing: 0) {
            FpSheetHeader(title: "红果远程网关", subtitle: "HTTPS SourceProtocol v1",
                          onClose: headerCloseAction)
            ScrollView {
                VStack(alignment: .leading, spacing: FpSpacing.x3) {
                    Text("输入已运行的红果网关地址，验证通过后即可连接。")
                        .fpFont(.body).foregroundStyle(FpColor.text2)
                    TextField("https://gateway.example.com", text: $url)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .keyboardType(.URL)
                        .fpFont(.body)
                        .fpInputField()
                        .disabled(validating || saving)
                        .onChange(of: url) { _ in manifest = nil; error = nil }
                    if let error {
                        Text(error).fpFont(.body).foregroundStyle(FpColor.danger)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    if let manifest {
                        ManifestPreview(manifest: manifest)
                    }
                    Button {
                        Task { await validate() }
                    } label: {
                        if validating {
                            ProgressView().tint(FpColor.text)
                        } else {
                            Text(manifest == nil ? "验证网关" : "重新验证")
                        }
                    }
                    .buttonStyle(FpSecondaryButtonStyle())
                    .disabled(validating || saving || url.trimmingCharacters(in: .whitespaces).isEmpty)
                    .accessibilityLabel(manifest == nil ? "验证网关" : "重新验证")
                    .accessibilityValue(validating ? "正在验证" : "")
                    Button {
                        Task { await save() }
                    } label: {
                        if saving {
                            ProgressView().tint(FpColor.text)
                        } else {
                            Text("保存并连接")
                        }
                    }
                    .buttonStyle(FpPrimaryButtonStyle())
                    .disabled(manifest == nil || saving)
                    .accessibilityLabel("保存并连接")
                    .accessibilityValue(saving ? "正在保存" : "")
                }
                .padding(FpSpacing.x4)
            }
            .scrollDismissesKeyboard(.interactively)
        }
        .background(FpCanvas())

    }

    private func validate() async {
        guard !validating, !saving else { return }
        validating = true
        error = nil
        manifest = nil
        do {
            let manifests = try await registry.gatewayManifests(url: url)
            manifest = manifests.first
            if manifest == nil { error = "该地址没有返回 SourceProtocol 源" }
        } catch {
            self.error = (error as? SourceError)?.message ?? "验证失败"
        }
        validating = false
    }

    private func save() async {
        saving = true
        error = nil
        do {
            let record = try await registry.addProtocol(url: url)
            await registry.select(record.id)
            if registry.status == .ready {
                navigation.returnHomeAfterSourceSwitch()
                toast.show("远程网关已连接")
                dismiss()
                onConnected?()
            } else {
                error = registry.status.message
            }
        } catch {
            self.error = (error as? SourceError)?.message ?? "保存失败"
        }
        saving = false
    }
}

struct AddSourceView: View {
    @EnvironmentObject private var registry: SourceRegistry
    @EnvironmentObject private var navigation: NavigationCoordinator
    @EnvironmentObject private var toast: ToastCenter
    @Environment(\.dismiss) private var dismiss
    @State private var mode: Int
    @State private var url = ""
    @State private var script = ""
    @State private var manifest: SourceManifest?
    @State private var validating = false
    @State private var installing = false
    @State private var error: String?
    @State private var acknowledged = false
    @State private var showPicker = false
    @State private var showReplace = false
    @State private var recommended: [RecommendedSource] = []
    @State private var recommendedLoading = false
    @State private var recommendedError: String?
    @State private var installingId = ""

    init(initialMode: Int = 0) {
        _mode = State(initialValue: initialMode == 2 ? 2 : 0)
    }

    private var isJsURL: Bool {
        let value = url.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let parsed = URL(string: value), parsed.scheme?.lowercased() == "https" else { return false }
        return parsed.pathExtension.lowercased() == "js"
    }

    private var headerCloseAction: (() -> Void)? { { dismiss() } }

    var body: some View {
        VStack(spacing: 0) {
            FpSheetHeader(title: "添加内容源", subtitle: "SourceProtocol、本地 JS 或推荐源",
                          onClose: headerCloseAction)
            FpSegmented(
                items: [(value: 0, label: "远程地址"), (value: 1, label: "本地 JS"), (value: 2, label: "推荐源")],
                selection: Binding(get: { mode }, set: { value in
                    mode = value
                    manifest = nil
                    error = nil
                    acknowledged = false
                })
            )
            .padding(.horizontal, FpSpacing.x4)
            ScrollView {
                VStack(alignment: .leading, spacing: FpSpacing.x3) {
                    if mode == 2 {
                        recommendedContent
                    } else if mode == 0 {
                        Text("填写 HTTPS SourceProtocol 网关地址，或直接填写以 .js 结尾的 V2/本地 JS 脚本地址；下载脚本时会校验同目录 .sha256 文件。")
                            .fpFont(.body).foregroundStyle(FpColor.text2)
                        TextField("https://example.com 或 https://…/source.js", text: $url)
                            .keyboardType(.URL)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .fpFont(.body)
                            .fpInputField()
                        Button {
                            pasteFromClipboard()
                        } label: {
                            Label("从剪贴板粘贴", systemImage: "doc.on.clipboard")
                        }
                        .buttonStyle(FpSecondaryButtonStyle(compact: true))
                    } else if mode == 1 {
                        Text("粘贴一个 `__FP_SOURCE`（V1）或 `__FP_SOURCE_V2`（V2）ES5 脚本，或从文件导入。脚本会在 JavaScriptCore 沙箱中执行，网络请求由 Swift 发起。")
                            .fpFont(.body).foregroundStyle(FpColor.text2)
                        TextEditor(text: $script)
                            .fpFont(.body)
                            .scrollContentBackground(.hidden)
                            .frame(minHeight: 180)
                            .padding(FpSpacing.x2)
                            .background(FpColor.surfaceRaised, in: RoundedRectangle(cornerRadius: FpRadius.md, style: .continuous))
                            .overlay {
                                RoundedRectangle(cornerRadius: FpRadius.md, style: .continuous)
                                    .strokeBorder(FpColor.divider, lineWidth: 1)
                                    .allowsHitTesting(false)
                            }
                        HStack(spacing: FpSpacing.x2) {
                            Button {
                                pasteFromClipboard()
                            } label: {
                                Label("从剪贴板粘贴", systemImage: "doc.on.clipboard")
                            }
                            .buttonStyle(FpSecondaryButtonStyle(compact: true))
                            Button {
                                showPicker = true
                            } label: {
                                Label("从文件导入", systemImage: FpIcons.importFile)
                            }
                            .buttonStyle(FpSecondaryButtonStyle(compact: true))
                            if !script.isEmpty {
                                Text("\(script.utf8.count) 字节")
                                    .fpFont(.micro).foregroundStyle(FpColor.text3)
                            }
                        }
                    }
                    if let error {
                        Text(error).fpFont(.body).foregroundStyle(FpColor.danger)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    if let manifest {
                        ManifestPreview(manifest: manifest)
                        if mode == 1 {
                            let sha = script.isEmpty ? "" : fpSHA256(Data(script.utf8))
                            if !sha.isEmpty {
                                Text("SHA-256 \(sha.prefix(16))…")
                                    .fpFont(.micro).fontWeight(.regular).foregroundStyle(FpColor.text3)
                            }
                            Button {
                                acknowledged.toggle()
                            } label: {
                                HStack(alignment: .top, spacing: FpSpacing.x2) {
                                    Image(systemName: acknowledged ? FpIcons.checkSquare : FpIcons.square)
                                        .font(.system(size: 18, weight: .semibold))
                                        .foregroundStyle(acknowledged ? FpColor.accent : FpColor.text3)
                                        .accessibilityHidden(true)
                                    Text("我了解脚本会在本机执行，并向 \(manifest.hostSummary) 发起请求")
                                        .fpFont(.body).foregroundStyle(FpColor.text2)
                                        .multilineTextAlignment(.leading)
                                        .fixedSize(horizontal: false, vertical: true)
                                    Spacer(minLength: 0)
                                }
                                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(FpCardButtonStyle())
                            .accessibilityLabel("我了解脚本会在本机执行，并向 \(manifest.hostSummary) 发起请求")
                            .accessibilityValue(acknowledged ? "已勾选" : "未勾选")
                            .accessibilityAddTraits(acknowledged ? .isSelected : [])
                        }
                    }
                    if mode != 2 {
                        Button {
                            Task { await validate() }
                        } label: {
                            if validating {
                                ProgressView().tint(FpColor.text)
                            } else {
                                Text(manifest == nil ? "验证源" : "重新验证")
                            }
                        }
                        .buttonStyle(FpSecondaryButtonStyle())
                        .disabled(validating || installing || (mode == 0 ? url.trimmingCharacters(in: .whitespaces).isEmpty
                                                 : script.utf8.count < 16))
                        .accessibilityLabel(manifest == nil ? "验证源" : "重新验证")
                        .accessibilityValue(validating ? "正在验证" : "")
                        Button {
                            Task { await install(replace: false) }
                        } label: {
                            if installing {
                                ProgressView().tint(FpColor.text)
                            } else {
                                Text("安装")
                            }
                        }
                        .buttonStyle(FpPrimaryButtonStyle())
                        .disabled(manifest == nil || installing || validating || (mode == 1 && !acknowledged))
                        .accessibilityLabel("安装")
                        .accessibilityValue(installing ? "正在安装" : "")
                    }
                }
                .padding(FpSpacing.x4)
            }
            .scrollDismissesKeyboard(.interactively)
        }
        .background(FpCanvas())
        .task(id: mode) {
            if mode == 2 { await loadRecommended() }
        }
        .onChange(of: url) { _ in
            guard mode == 0 else { return }
            manifest = nil
            error = nil
            acknowledged = false
        }
        .onChange(of: script) { _ in
            guard mode == 1 else { return }
            manifest = nil
            error = nil
            acknowledged = false
        }
        .sheet(isPresented: $showPicker) {
            DocumentPicker { urls in
                showPicker = false
                guard let picked = urls.first else { return }
                let accessing = picked.startAccessingSecurityScopedResource()
                defer { if accessing { picked.stopAccessingSecurityScopedResource() } }
                do {
                    let handle = try FileHandle(forReadingFrom: picked)
                    defer { try? handle.close() }
                    let data = try handle.read(upToCount: 2 * 1024 * 1024 + 1) ?? Data()
                    guard data.count <= 2 * 1024 * 1024 else {
                        self.error = "JS 源过大（上限 2 MB）"
                        return
                    }
                    guard let text = String(data: data, encoding: .utf8) else {
                        self.error = "读取文件失败：不是 UTF-8 文本"
                        return
                    }
                    script = text
                    manifest = nil
                    error = nil
                    acknowledged = false
                } catch {
                    self.error = "读取文件失败：\(error.localizedDescription)"
                }
            }
        }
        .alert("同 id 的本地源已存在", isPresented: $showReplace) {
            Button("替换", role: .destructive) {
                Task { await install(replace: true) }
            }
            Button("取消", role: .cancel) {}
        } message: {
            Text("替换会更新脚本文件，但保留源 id 与本地设置。")
        }
    }

    /// MarcoMovie-style one-tap import: a copied source URL fills the URL
    /// field, while copied JS (__FP_SOURCE / __FP_SOURCE_V2) switches to the
    /// local script tab and fills the editor.
    private func pasteFromClipboard() {
        let text = (UIPasteboard.general.string ?? "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        manifest = nil
        error = nil
        guard !text.isEmpty, text.utf8.count <= 2 * 1024 * 1024 else {
            error = "剪贴板里没有可导入的内容"
            return
        }
        if text.contains("__FP_SOURCE") {
            mode = 1
            script = text
        } else if let parsed = URL(string: text),
                  let scheme = parsed.scheme?.lowercased(),
                  scheme == "http" || scheme == "https" {
            mode = 0
            url = text
        } else {
            error = "剪贴板内容不是有效的网址或 JS 源脚本"
        }
    }

    private func validate() async {
        guard !validating, !installing else { return }
        validating = true
        error = nil
        manifest = nil
        do {
            if mode == 0 {
                if isJsURL {
                    manifest = try await registry.probeRemoteJs(url: url)
                } else {
                    manifest = try await registry.gatewayManifests(url: url).first
                    if manifest == nil { error = "该地址没有返回 SourceProtocol 源" }
                }
            } else {
                manifest = try await registry.probeLocalJs(script: script)
            }
        } catch {
            self.error = (error as? SourceError)?.message ?? "验证失败"
        }
        validating = false
    }

    private func install(replace: Bool) async {
        guard !validating, !installing, manifest != nil else { return }
        if mode == 1 && !acknowledged { return }
        installing = true
        error = nil
        do {
            let record: SourceRecord
            if mode == 0 {
                record = isJsURL ? try await registry.addJsUrl(url) : try await registry.addProtocol(url: url)
            } else {
                record = try await registry.addLocalJs(script: script, replace: replace)
            }
            await registry.select(record.id, persist: true, chosen: true)
            if registry.status == .ready {
                toast.show("已安装并切换 \(record.name)")
                navigation.returnHomeAfterSourceSwitch()
            } else {
                toast.show("已添加 \(record.name)")
            }
            dismiss()
        } catch {
            let message = (error as? SourceError)?.message ?? "安装失败"
            if message.contains("已安装") {
                showReplace = true
            } else {
                self.error = message
            }
        }
        installing = false
    }

    @ViewBuilder
    private var recommendedContent: some View {
        if recommendedLoading && recommended.isEmpty {
            FpLoadingView(text: "正在加载推荐源…")
                .frame(maxWidth: .infinity, minHeight: 120)
        } else if let recommendedError, recommended.isEmpty {
            FpStateView(
                icon: FpIcons.warning,
                title: "推荐源加载失败",
                message: recommendedError,
                actionTitle: "重试",
                action: { Task { await loadRecommended(force: true) } }
            )
        } else if recommended.isEmpty {
            FpStateView(icon: FpIcons.empty, title: "暂时没有推荐源",
                        message: "请稍后刷新，或改用远程地址/本地 JS 安装。",
                        actionTitle: "刷新",
                        action: { Task { await loadRecommended(force: true) } })
        } else {
            if let recommendedError {
                FpInlineError(message: "刷新失败，显示缓存列表：\(recommendedError)") {
                    Task { await loadRecommended(force: true) }
                }
            }
            ForEach(recommended) { source in
                recommendedCard(source)
            }
            if recommendedLoading {
                FpLoadingView(text: "正在刷新推荐源…")
            }
        }
    }

    private func recommendedCard(_ source: RecommendedSource) -> some View {
        let installed = source.installedRecord(in: registry.sources,
                                               activeId: registry.activeRecord?.id ?? "")
        let active = installed != nil && installed?.id == registry.activeRecord?.id
        let newer = installed.map { source.hasNewerBuildThan($0) } ?? false
        let busyHere = installingId == source.stableIdentity
        let anyBusy = !installingId.isEmpty
        return VStack(alignment: .leading, spacing: 9) {
            HStack(spacing: 8) {
                Text(source.name)
                    .fpFont(.title)
                    .foregroundStyle(FpColor.text)
                    .lineLimit(2)
                Spacer(minLength: 4)
                if !source.packageVersion.isEmpty {
                    FpBadge(text: "v\(source.packageVersion)")
                }
            }
            if !source.displaySummary.isEmpty {
                Text(source.displaySummary)
                    .fpFont(.body)
                    .foregroundStyle(FpColor.text2)
                    .fixedSize(horizontal: false, vertical: true)
            }
            HStack(spacing: 8) {
                if installed != nil {
                    Text(active ? "当前使用中" : "已安装")
                        .fpFont(.micro)
                        .foregroundStyle(active ? FpColor.success : FpColor.text3)
                }
                if newer {
                    Text("有可用更新").fpFont(.micro).foregroundStyle(FpColor.warning)
                }
                if busyHere {
                    ProgressView().tint(FpColor.text).scaleEffect(0.8)
                }
            }
            HStack(spacing: 8) {
                if installed == nil {
                    Button("安装并使用") {
                        Task { await installRecommended(source, updateOnly: nil) }
                    }
                    .buttonStyle(FpPrimaryButtonStyle(compact: true))
                    .disabled(anyBusy)
                } else if newer {
                    Button(active ? "更新" : "更新并使用") {
                        Task { await installRecommended(source, updateOnly: installed) }
                    }
                    .buttonStyle(FpPrimaryButtonStyle(compact: true))
                    .disabled(anyBusy)
                } else if let installed, !active {
                    Button("使用") {
                        Task { await useRecommended(installed) }
                    }
                    .buttonStyle(FpPrimaryButtonStyle(compact: true))
                    .disabled(anyBusy)
                }
                if let installed {
                    Button("卸载") {
                        Task { await uninstallRecommended(installed) }
                    }
                    .buttonStyle(FpGhostButtonStyle(destructive: true))
                    .disabled(anyBusy)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .fpSurfaceCard(padding: 14)
    }

    private func loadRecommended(force: Bool = false) async {
        if !force, recommended.isEmpty {
            let cached = registry.cachedRecommended()
            if !cached.isEmpty { recommended = cached }
        }
        guard !recommendedLoading else { return }
        recommendedLoading = true
        recommendedError = nil
        defer { recommendedLoading = false }
        do {
            recommended = try await registry.fetchRecommended(force: force)
        } catch {
            if recommended.isEmpty {
                recommendedError = (error as? SourceError)?.message ?? "推荐源加载失败"
            }
        }
    }

    private func installRecommended(_ source: RecommendedSource, updateOnly: SourceRecord?) async {
        guard installingId.isEmpty else { return }
        installingId = source.stableIdentity
        defer { installingId = "" }
        do {
            let record = try await registry.installRecommended(source, updateOnly: updateOnly)
            if let updateOnly, registry.activeRecord?.id == record.id {
                await registry.reloadActive()
                toast.show("已更新 \(record.name)")
            } else {
                await registry.select(record.id, persist: true)
                if registry.status == .ready {
                    toast.show("已安装并切换 \(record.name)")
                    navigation.returnHomeAfterSourceSwitch()
                } else {
                    toast.show("已安装 \(record.name)")
                }
                dismiss()
            }
        } catch {
            toast.show((error as? SourceError)?.message ?? "安装失败")
        }
    }

    private func useRecommended(_ record: SourceRecord) async {
        guard installingId.isEmpty else { return }
        installingId = "use-\(record.id)"
        defer { installingId = "" }
        await registry.select(record.id, persist: true)
        if registry.status == .ready {
            toast.show("已切换到 \(record.name)")
            navigation.returnHomeAfterSourceSwitch()
            dismiss()
        } else {
            toast.show(registry.status.message.isEmpty ? "切换失败" : registry.status.message)
        }
    }

    private func uninstallRecommended(_ record: SourceRecord) async {
        guard installingId.isEmpty else { return }
        installingId = "delete-\(record.id)"
        defer { installingId = "" }
        do {
            try await registry.deleteSource(record.id)
            toast.show("已卸载 \(record.name)")
        } catch {
            toast.show((error as? SourceError)?.message ?? "卸载失败")
        }
    }
}

struct ManifestPreview: View {
    let manifest: SourceManifest

    var body: some View {
        VStack(alignment: .leading, spacing: FpSpacing.x2) {
            HStack(spacing: 6) {
                Text(manifest.name.isEmpty ? manifest.id : manifest.name)
                    .fpFont(.title).foregroundStyle(FpColor.text)
                if !manifest.version.isEmpty { FpBadge(text: "v\(manifest.version)") }
            }
            Text(manifest.id)
                .fpFont(.micro).fontWeight(.regular).foregroundStyle(FpColor.text3)
            if let upstream = manifest.raw?.str("upstream"), !upstream.isEmpty {
                Text(upstream)
                    .fpFont(.micro).fontWeight(.regular).foregroundStyle(FpColor.text3)
                    .lineLimit(1)
            }
            let capabilities = manifest.capabilities.sorted()
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 70), spacing: 4)],
                      alignment: .leading, spacing: 4) {
                ForEach(capabilities, id: \.self) { cap in
                    FpBadge(text: cap, color: FpColor.accent)
                }
            }
        }
        .padding(FpSpacing.x3)
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

private extension SourceManifest {
    /// Consent must cover every host the script is allowlisted to contact, not
    /// only the upstream base host.
    var hostSummary: String {
        var hosts: [String] = []
        if let upstream = raw?.str("upstream"), let host = URL(string: upstream)?.host?.lowercased(),
           !host.isEmpty {
            hosts.append(host)
        }
        for host in (raw?.strList("hosts") ?? []).map({ $0.lowercased() })
            where !host.isEmpty && !hosts.contains(host) && hosts.count < 32 {
            hosts.append(host)
        }
        if let policy = raw?.obj("policy") {
            for origin in (policy.strList("origins") + policy.strList("media_origins"))
                where hosts.count < 32 {
                guard let host = URL(string: origin)?.host?.lowercased(), !host.isEmpty,
                      !hosts.contains(host) else { continue }
                hosts.append(host)
            }
            for suffix in (policy.strList("media_domains") + policy.strList("request_domains")
                           + policy.strList("metadata_domains")) where hosts.count < 32 {
                let host = suffix.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                guard !host.isEmpty, !hosts.contains(host) else { continue }
                hosts.append(host)
            }
        }
        return hosts.isEmpty ? "脚本声明的上游主机" : hosts.joined(separator: "、")
    }
}

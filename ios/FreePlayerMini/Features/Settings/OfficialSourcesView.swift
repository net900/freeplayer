import SwiftUI

struct OfficialSourcesView: View {
    var allowsDismiss: Bool = true
    @EnvironmentObject private var registry: SourceRegistry
    @EnvironmentObject private var navigation: NavigationCoordinator
    @EnvironmentObject private var toast: ToastCenter
    @Environment(\.dismiss) private var dismiss

    @State private var loading = false
    @State private var error = ""
    @State private var installingId = ""

    var body: some View {
        VStack(spacing: 0) {
            FpTopBar(title: "官方推荐", onBack: allowsDismiss ? { dismiss() } : nil)
            ScrollView {
                VStack(alignment: .leading, spacing: FpSpacing.x3) {
                    Text("从官方推荐中选择要安装的内容源。应用不会自动安装任何源。")
                        .fpFont(.body).foregroundStyle(FpColor.text2)
                    if loading && registry.cachedRecommended().isEmpty {
                        FpLoadingView(text: "正在获取官方推荐…")
                    } else if !error.isEmpty && registry.visibleRecommended().isEmpty {
                        FpStateView(
                            icon: FpIcons.warning,
                            title: "无法获取官方推荐",
                            message: error,
                            actionTitle: "重试",
                            action: { Task { await load(force: true) } }
                        )
                    } else if registry.visibleRecommended().isEmpty {
                        Text("当前没有可显示的官方推荐。")
                            .fpFont(.body).foregroundStyle(FpColor.text3)
                    } else {
                        ForEach(registry.visibleRecommended()) { source in
                            recommendedRow(source)
                        }
                    }
                    Button {
                        navigation.open(.sources)
                        if allowsDismiss { dismiss() }
                    } label: {
                        Text("自行添加内容源").fpFont(.title).frame(maxWidth: .infinity)
                    }
                    .buttonStyle(FpSecondaryButtonStyle())
                }
                .padding(FpSpacing.x4)
                .padding(.bottom, FpSpacing.x8)
                .frame(maxWidth: 720)
                .frame(maxWidth: .infinity)
            }
            .scrollBounceBehavior(.basedOnSize)
        }
        .background(FpCanvas())
        .toolbar(.hidden, for: .navigationBar)
        .task { await load(force: registry.cachedRecommended().isEmpty) }
    }

    private func recommendedRow(_ source: RecommendedSource) -> some View {
        let installed = registry.sources.first { record in
            record.packageUrl == source.packageUrl || record.id == source.id
        }
        return VStack(alignment: .leading, spacing: FpSpacing.x2) {
            HStack {
                VStack(alignment: .leading, spacing: 4) {
                    Text(source.name.isEmpty ? source.id : source.name)
                        .fpFont(.title).foregroundStyle(FpColor.text)
                    if !source.summary.isEmpty {
                        Text(source.summary).fpFont(.body).foregroundStyle(FpColor.text2)
                            .lineLimit(2)
                    }
                    if source.adult {
                        Text("18+").fpFont(.micro).foregroundStyle(FpColor.danger)
                    }
                }
                Spacer()
                if installingId == source.id {
                    ProgressView().tint(FpColor.accent)
                } else {
                    Button(installed == nil ? "安装" : "使用") {
                        Task { await install(source, installed: installed) }
                    }
                    .buttonStyle(FpSecondaryButtonStyle(compact: true))
                    .disabled(!installingId.isEmpty)
                }
            }
        }
        .padding(FpSpacing.x3)
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func load(force: Bool) async {
        loading = true
        error = ""
        do {
            _ = try await registry.fetchRecommended(force: force)
        } catch {
            self.error = (error as? SourceError)?.message ?? "获取官方推荐失败"
        }
        loading = false
    }

    private func install(_ source: RecommendedSource, installed: SourceRecord?) async {
        installingId = source.id
        defer { installingId = "" }
        do {
            if let installed {
                await registry.select(installed.id, persist: true, chosen: true)
            } else {
                let record = try await registry.installRecommended(source)
                await registry.select(record.id, persist: true, chosen: true)
            }
            if registry.status == .ready {
                navigation.returnHomeAfterSourceSwitch()
                toast.show("已选择 \(source.name)")
                if allowsDismiss { dismiss() }
            } else if !registry.status.message.isEmpty {
                toast.show(registry.status.message)
            }
        } catch {
            toast.show((error as? SourceError)?.message ?? "安装失败")
        }
    }
}

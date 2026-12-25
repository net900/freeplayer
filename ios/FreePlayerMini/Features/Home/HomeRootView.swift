import SwiftUI

extension SourceAdapter {
    /// Match Android's isShortDramaHome. Ordinary JS / protocol catalogs may
    /// default to home.feed even when they do not represent short dramas.
    var presentsShortDramaFeed: Bool {
        guard supports(Cap.feed), supports(Cap.play) else { return false }
        if record.id == "hongguo" || record.id == "hongguo-v2" { return true }
        if let raw = manifest?.raw,
           raw.bool("short_drama") || raw.obj("extra")?.bool("short_drama") == true { return true }
        return record.isGateway && uiManifest.defaultPage.hasPrefix(PageType.homeFeed)
    }
}

struct HomeRootView: View {
    @EnvironmentObject private var registry: SourceRegistry
    @EnvironmentObject private var navigation: NavigationCoordinator

    var body: some View {
        Group {
            if let source = registry.active, registry.status == .ready {
                if source.presentsShortDramaFeed {
                    FeedView(source: source)
                        .id(source.record.id)
                } else if source.supportsAny([Cap.feed, Cap.category, Cap.hero, Cap.new]) {
                    ShowcaseView(source: source)
                        .id(source.record.id)
                } else {
                    FpStateView(
                        icon: FpIcons.empty,
                        title: "当前源没有首页内容",
                        message: "可以前往「我的」管理内容源。"
                    )
                }
            } else {
                statusView
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(FpCanvas())
        .toolbar(.hidden, for: .navigationBar)
    }

    @ViewBuilder
    private var statusView: some View {
        switch registry.status {
        case .needsRemoteGateway:
            FpStateView(
                icon: FpIcons.server,
                title: "红果需要远程网关",
                message: "在设置中填写 HTTPS 远程网关地址后即可观看。",
                actionTitle: "去设置", action: { navigation.open(.settings) }
            )
        case .loading:
            FpLoadingView(text: registry.activeRecord.map { "正在连接 \($0.name)…" } ?? "正在连接内容源…")
        case .error(let message):
            FpStateView(
                icon: FpIcons.warning,
                title: "内容源不可用",
                message: message,
                actionTitle: "重试",
                action: { Task { await registry.reloadActive() } }
            )
        default:
            FpStateView(
                icon: FpIcons.empty,
                title: "还没有可用的内容源",
                message: "添加一个 SourceProtocol 地址或本地 JS 源，然后开始看剧。",
                actionTitle: "去设置",
                action: { navigation.open(.settings) },
                secondaryTitle: "刷新",
                secondaryAction: { Task { await registry.start() } }
            )
        }
    }
}
import SwiftUI

@MainActor
final class RankViewModel: ObservableObject {
    let source: any SourceAdapter

    @Published private(set) var meta = RankMeta.empty
    @Published private(set) var items: [Item] = []
    @Published private(set) var loading = true
    @Published private(set) var loadingMore = false
    @Published private(set) var error: String?
    @Published private(set) var metaError: String?
    @Published private(set) var outer = ""
    @Published private(set) var sub = ""
    @Published private(set) var selection: [String: Set<String>] = [:]
    @Published private(set) var boardRevision: UInt64 = 0

    private var next = ""
    private var loadedMeta = false
    private var loadedPage = false
    private var panelOverridden = false
    private var revision = 0
    private var visited = Set<String>()
    private var selectionTask: Task<Void, Never>?
    private var usesRankGroups: Bool { source.supports(Cap.rankMeta) }

    init(source: any SourceAdapter) {
        self.source = source
    }

    var outerGroup: FilterGroup? { meta.groups.first(where: { $0.key == "outer" }) }
    var subGroup: FilterGroup? { meta.groups.first(where: { $0.key == "sub" }) }
    var filterGroups: [FilterGroup] {
        meta.groups.filter { $0.key != "outer" && $0.key != "sub" }
    }
    var canLoadMore: Bool { !next.isEmpty }
    var subOptions: [FilterOption] {
        (subGroup?.options ?? []).filter { !usesRankGroups || $0.parent.isEmpty || $0.parent == outer }
    }
    var hasFilters: Bool { filterGroups.contains { !options(in: $0).isEmpty } }

    func options(in group: FilterGroup) -> [FilterOption] {
        if group.dependsOn.isEmpty {
            if isPanel(group) {
                return group.options.filter { $0.parent.isEmpty || $0.parent == outer || $0.parent == sub }
            }
            return group.options
        }
        let parents: Set<String>
        switch group.dependsOn {
        case "outer" where usesRankGroups: parents = [outer]
        case "sub" where usesRankGroups: parents = [sub]
        default: parents = selection[group.dependsOn] ?? []
        }
        return group.options.filter { $0.parent.isEmpty || parents.contains($0.parent) }
    }

    func load(force: Bool = false) async {
        guard force || (!loadedPage && selectionTask == nil) else { return }
        selectionTask?.cancel()
        selectionTask = nil
        await loadPage(reset: true, refreshMeta: !loadedMeta)
    }

    func selectOuter(_ id: String) {
        guard outer != id else { boardRevision &+= 1; return }
        outer = id
        if usesRankGroups {
            let preferred = meta.defaults["sub"] ?? ""
            sub = subOptions.first(where: { $0.parent == id && !$0.id.isEmpty })?.id ?? validSub(preferred: preferred)
            resetBoardFilters()
            loadedMeta = false
        }
        reloadSelection()
    }

    func selectSub(_ id: String) {
        guard subOptions.contains(where: { $0.id == id }) else { return }
        guard sub != id else { boardRevision &+= 1; return }
        sub = id
        if usesRankGroups {
            resetBoardFilters()
            loadedMeta = false
        }
        reloadSelection()
    }

    func toggle(group: FilterGroup, option: FilterOption) {
        let current = selection[group.key] ?? []
        if option.id.isEmpty, !isPanel(group) {
            selection.removeValue(forKey: group.key)
            clearDependents(of: group.key)
            reloadSelection()
            return
        }
        if isPanel(group) {
            panelOverridden = true
            for panel in filterGroups where isPanel(panel) {
                selection.removeValue(forKey: panel.key)
                clearDependents(of: panel.key)
            }
            if !current.contains(option.id), !option.id.isEmpty { selection[group.key] = [option.id] }
        } else if group.multi {
            let updated = current.contains(option.id) ? current.subtracting([option.id]) : current.union([option.id])
            if updated.isEmpty { selection.removeValue(forKey: group.key) } else { selection[group.key] = updated }
        } else {
            selection[group.key] = current.contains(option.id) ? [] : [option.id]
        }
        clearDependents(of: group.key)
        reloadSelection()
    }

    func clearFilters() {
        panelOverridden = true
        selection = [:]
        reloadSelection()
    }

    func removeFilter(_ group: FilterGroup, option: FilterOption) {
        if isPanel(group) { panelOverridden = true }
        selection[group.key]?.remove(option.id)
        clearDependents(of: group.key)
        reloadSelection()
    }

    private func clearDependents(of key: String) {
        for dependent in filterGroups where dependent.dependsOn == key { selection[dependent.key] = [] }
    }

    private func isPanel(_ group: FilterGroup) -> Bool { usesRankGroups && group.key.hasPrefix("panel_") }

    private func resetBoardFilters() {
        panelOverridden = false
        for group in filterGroups where isPanel(group) || group.dependsOn == "outer" || group.dependsOn == "sub" {
            selection.removeValue(forKey: group.key)
            clearDependents(of: group.key)
        }
    }

    private func validSub(preferred: String) -> String {
        if subGroup == nil { return preferred }
        if !preferred.isEmpty, subOptions.contains(where: { $0.id == preferred }) { return preferred }
        return subOptions.first(where: { !$0.parent.isEmpty && !$0.id.isEmpty })?.id
            ?? subOptions.first(where: { !$0.id.isEmpty })?.id ?? ""
    }

    private func reloadSelection() {
        boardRevision &+= 1
        selectionTask?.cancel()
        selectionTask = Task { [weak self] in
            guard let self, !Task.isCancelled else { return }
            await self.loadPage(reset: true, refreshMeta: !self.loadedMeta)
            if !Task.isCancelled { self.selectionTask = nil }
        }
    }

    private func applyMeta(_ result: RankMeta) {
        meta = result
        loadedMeta = true
        metaError = nil
        if !usesRankGroups {
            if outer.isEmpty { outer = meta.defaults["outer"] ?? outerGroup?.options.first?.id ?? "" }
            if sub.isEmpty { sub = meta.defaults["sub"] ?? subGroup?.options.first?.id ?? "" }
            return
        }
        let previousOuter = outer
        let previousSub = sub
        if let options = outerGroup?.options, !options.isEmpty {
            let preferred = meta.defaults["outer"] ?? ""
            if outer.isEmpty || !options.contains(where: { $0.id == outer }) {
                outer = options.contains(where: { $0.id == preferred }) ? preferred : options.first?.id ?? ""
            }
        } else if outer.isEmpty {
            outer = meta.defaults["outer"] ?? ""
        }
        let preferred = previousOuter == outer && !previousSub.isEmpty ? previousSub : meta.defaults["sub"] ?? ""
        sub = validSub(preferred: preferred)
        if previousOuter != outer || previousSub != sub { resetBoardFilters() }

        var foundPanel = false
        for group in filterGroups where isPanel(group) {
            let options = options(in: group)
            if !foundPanel, let selected = options.first(where: { !$0.id.isEmpty && selection[group.key]?.contains($0.id) == true }) {
                selection[group.key] = [selected.id]
                foundPanel = true
            } else if selection[group.key] != nil {
                selection[group.key] = []
            }
        }
        if !foundPanel && !panelOverridden {
            for group in filterGroups where isPanel(group) {
                if let value = meta.defaults[group.key], !value.isEmpty, options(in: group).contains(where: { $0.id == value }) {
                    selection[group.key] = [value]
                    break
                }
            }
        }
    }

    func loadMore() async {
        guard !loading, !loadingMore, !next.isEmpty else { return }
        await loadPage(reset: false)
    }

    private func filterQuery() -> String {
        var parts: [String] = []
        for group in filterGroups where !isPanel(group) {
            let options = usesRankGroups ? options(in: group) : group.options
            for option in options where !option.id.isEmpty && selection[group.key]?.contains(option.id) == true {
                parts.append("\(group.key):\(option.id)")
            }
        }
        return parts.joined(separator: ",")
    }

    private var panelQuery: String {
        for group in filterGroups where isPanel(group) {
            if let option = options(in: group).first(where: { selection[group.key]?.contains($0.id) == true }) {
                return option.id
            }
        }
        return ""
    }

    private func loadPage(reset: Bool, refreshMeta: Bool = false) async {
        revision += 1
        let token = revision
        let cursor = reset ? "" : next
        if reset {
            loading = true
            loadingMore = false
            loadedPage = false
            error = nil
            next = ""
            visited.removeAll()
            // Keep the current board visible as a fallback: a cancelled
            // pull-to-refresh or a transient error must never wipe it and
            // drop into the "这个榜单还没有内容" empty state.
        } else {
            loadingMore = true
        }
        defer {
            if token == revision { loading = false; loadingMore = false }
        }
        if refreshMeta && source.supports(Cap.rankMeta) {
            metaError = nil
            do {
                let result = try await source.rankMeta(type: outer, sub: sub)
                guard token == revision, !Task.isCancelled else { return }
                applyMeta(result)
            } catch {
                guard token == revision, !Task.isCancelled else { return }
                metaError = (error as? SourceError)?.message ?? "榜单筛选项加载失败"
            }
        }
        guard token == revision, !Task.isCancelled else { return }
        do {
            // Hongguo's sub identifies a board, not a time period. Other sources retain the legacy time alias.
            let page = try await source.rank(
                type: outer, sub: sub, panel: panelQuery, time: usesRankGroups ? "" : sub,
                filter: filterQuery(), cursor: cursor, limit: 30
            )
            guard token == revision, !Task.isCancelled else { return }
            if reset {
                var seen = Set<String>()
                items = page.items.filter { !$0.id.isEmpty && seen.insert($0.id).inserted }
            } else {
                var seen = Set(items.map(\.id))
                items.append(contentsOf: page.items.filter { !$0.id.isEmpty && seen.insert($0.id).inserted })
            }
            visited.insert(cursor)
            next = visited.contains(page.next) ? "" : page.next
            error = nil
            loadedPage = true
        } catch {
            guard token == revision, !Task.isCancelled else { return }
            let failure = error as? SourceError
            self.error = failure?.message ?? "榜单加载失败"
        }
    }
}

struct RankView: View {
    @EnvironmentObject private var registry: SourceRegistry
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        if let source = registry.active, source.supports(Cap.rank) {
            RankContent(source: source)
        } else {
            FpStateView(
                icon: FpIcons.rank,
                title: "当前源没有榜单",
                message: "这个内容源没有声明 rank 能力。",
                actionTitle: "返回",
                action: { dismiss() }
            )
            .background(FpCanvas())
        }
    }
}

struct RankContent: View {
    let source: any SourceAdapter
    let embedded: Bool
    let topRequest: DiscoverTopRequest

    @Environment(\.dismiss) private var dismiss
    @StateObject private var vm: RankViewModel
    @State private var showFilters = false

    init(source: any SourceAdapter, embedded: Bool = false, model: RankViewModel? = nil,
         topRequest: DiscoverTopRequest = DiscoverTopRequest()) {
        self.source = source
        self.embedded = embedded
        self.topRequest = topRequest
        _vm = StateObject(wrappedValue: model ?? RankViewModel(source: source))
    }

    var body: some View {
        let inlineFilter = embedded && vm.hasFilters
        let hasOuter = !(vm.outerGroup?.options.isEmpty ?? true)
        let hasSub = !vm.subOptions.isEmpty
        VStack(spacing: 0) {
            if !embedded {
                FpTopBar(title: "排行榜", subtitle: source.record.name, onBack: { dismiss() }) {
                    HStack(spacing: 2) {
                        refreshButton
                        filterButton
                    }
                }
            }
            if let group = vm.outerGroup, !group.options.isEmpty {
                ZStack(alignment: .trailing) {
                    FpTabRow(
                        titles: group.options.map(\.label),
                        selected: Binding(
                            get: {
                                max(0, group.options.firstIndex(where: { $0.id == vm.outer }) ?? 0)
                            },
                            set: { index in
                                if group.options.indices.contains(index) {
                                    vm.selectOuter(group.options[index].id)
                                }
                            }
                        )
                    )
                    .padding(.trailing, inlineFilter && !hasSub ? 82 : 0)
                    if inlineFilter && !hasSub {
                        filterButton.padding(.trailing, FpSpacing.x2)
                    }
                }
            }
            if !vm.subOptions.isEmpty {
                HStack(spacing: 0) {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: FpSpacing.x2) {
                            ForEach(vm.subOptions) { option in
                                FpChip(text: option.label, selected: option.id == vm.sub) {
                                    vm.selectSub(option.id)
                                }
                            }
                        }
                        .padding(.horizontal, FpSpacing.x4)
                    }
                    if inlineFilter {
                        filterButton.padding(.trailing, FpSpacing.x2)
                    }
                }
                .padding(.bottom, FpSpacing.x1)
            }
            activeFilters(vm)
            if let metaError = vm.metaError {
                FpInlineError(message: metaError) {
                    Task { await vm.load(force: true) }
                }
            }
            DiscoverScroll(topRequest: DiscoverTopRequest(tab: topRequest.tab, section: topRequest.section,
                                                          board: vm.boardRevision)) {
                LazyVStack(alignment: .leading, spacing: FpSpacing.x4) {
                    results
                }
                .padding(.top, FpSpacing.x2)
                .padding(.bottom, FpSpacing.x8)
            }
            .overlay(alignment: .topTrailing) {
                if inlineFilter && !hasOuter && !hasSub {
                    filterButton.padding(FpSpacing.x2)
                }
            }
            // No SwiftUI `.refreshable` here. On iOS 26 a refreshable
            // ScrollView that swaps its content between skeleton and grid
            // (or sits inside a ScrollViewReader) re-arms the refresh
            // control and keeps the top pulled down/bouncing continuously.
            // Refresh stays available through the top-bar button, the
            // current-tab re-tap, and re-tapping the Discover tab.
        }
        .background { if !embedded { FpCanvas() } }
        .toolbar(.hidden, for: .navigationBar)
        .task { await vm.load() }
        .onChange(of: topRequest.tab) { _ in
            Task { await vm.load(force: true) }
        }
        .onChange(of: topRequest.section) { _ in
            Task { await vm.load(force: true) }
        }
        .sheet(isPresented: $showFilters) {
            RankFilterSheet(vm: vm)
                .presentationDetents([.medium, .large])
        }
    }

    private var refreshButton: some View {
        FpIconButton(icon: FpIcons.retry, label: "刷新") {
            Task { await vm.load(force: true) }
        }
    }

    @ViewBuilder private var filterButton: some View {
        if vm.hasFilters {
            Button { showFilters = true } label: {
                HStack(spacing: 5) {
                    Image(systemName: FpIcons.filter).font(.system(size: 13, weight: .semibold))
                        .accessibilityHidden(true)
                    Text("筛选").fpFont(.body)
                }
                .foregroundStyle(FpColor.text2)
                .padding(.horizontal, 4)
                .frame(minHeight: 36)
                .contentShape(Rectangle())
            }
            .buttonStyle(FpCardButtonStyle())
            .accessibilityLabel("筛选")
        }
    }

    @ViewBuilder private var results: some View {
        if vm.loading && vm.items.isEmpty {
            DiscoverSkeleton()
        } else if let error = vm.error, vm.items.isEmpty {
            FpStateView(icon: FpIcons.rank, title: "榜单暂不可用", message: error, actionTitle: "重试",
                        action: { Task { await vm.load(force: true) } })
        } else if vm.items.isEmpty && !vm.canLoadMore {
            FpStateView(icon: FpIcons.empty, title: "这个榜单还没有内容", actionTitle: "刷新",
                        action: { Task { await vm.load(force: true) } })
        } else {
            DiscoverGrid(items: vm.items, numbered: true) {
                if vm.canLoadMore && vm.error == nil { Task { await vm.loadMore() } }
            }
            if vm.loadingMore {
                FpLoadingView(text: "加载更多…")
            } else if let error = vm.error {
                FpInlineError(message: error) { Task { await vm.load(force: true) } }
            } else if vm.canLoadMore {
                Button("加载更多") { Task { await vm.loadMore() } }
                    .buttonStyle(FpSecondaryButtonStyle())
                    .frame(maxWidth: .infinity).padding(.horizontal, FpSpacing.x4)
            }
        }
    }

    private func activeFilters(_ vm: RankViewModel) -> some View {
        Group {
            let selected = vm.filterGroups.flatMap { group in
                vm.options(in: group).filter { vm.selection[group.key]?.contains($0.id) == true }
                    .map { (group, $0) }
            }
            if !selected.isEmpty {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: FpSpacing.x2) {
                        ForEach(Array(selected.enumerated()), id: \.offset) { _, pair in
                            Button {
                                vm.removeFilter(pair.0, option: pair.1)
                            } label: {
                                HStack(spacing: 3) {
                                    Text("\(pair.0.title) · \(pair.1.label)").fpFont(.micro)
                                    Image(systemName: FpIcons.close).font(.system(size: 9, weight: .bold))
                                        .accessibilityHidden(true)
                                }
                                .foregroundStyle(FpColor.accent)
                                .padding(.horizontal, FpSpacing.x2)
                                .frame(minHeight: 44).contentShape(Rectangle())
                            }
                            .buttonStyle(FpCardButtonStyle())
                            .accessibilityLabel("移除筛选：\(pair.0.title) \(pair.1.label)")
                        }
                        Button("清空") { vm.clearFilters() }
                            .buttonStyle(FpGhostButtonStyle())
                    }
                    .padding(.horizontal, FpSpacing.x4)
                }
                .padding(.bottom, FpSpacing.x1)
            }
        }
    }
}

struct RankPoster: View {
    let item: Item
    let rank: Int
    let action: (() -> Void)?
    @Environment(\.fpDisplay) private var display

    var body: some View {
        Group {
            if let action {
                Button(action: action) { poster }.buttonStyle(FpCardButtonStyle())
            } else {
                poster.accessibilityElement(children: .ignore)
            }
        }
        .accessibilityLabel("第 \(rank) 名 \(item.title)")
    }

    private var poster: some View {
        VStack(alignment: .leading, spacing: FpSpacing.x1) {
            FpRemoteImage(url: item.cover, ratio: display.coverAspectRatio,
                          fallbackTitle: item.title)
                .overlay(alignment: .bottomLeading) {
                    LinearGradient(colors: [.clear, .black.opacity(0.82)], startPoint: .top, endPoint: .bottom)
                        .frame(height: display.landscape() ? 54 : 60).allowsHitTesting(false)
                    Text(String(rank)).font(.system(size: rank <= 3 ? 36 : 26, weight: .heavy, design: .rounded))
                        .monospacedDigit().foregroundStyle(rank <= 3 ? FpColor.cinemaAccent : Color.white)
                        .padding(.horizontal, FpSpacing.x2).padding(.bottom, 4)
                        .accessibilityHidden(true)
                }
                .clipShape(RoundedRectangle(cornerRadius: FpRadius.lg, style: .continuous))
                .shadow(color: .black.opacity(0.14), radius: 10, x: 0, y: 4)
            Text(item.title).fpFont(.body).fontWeight(.semibold).foregroundStyle(FpColor.text)
                .lineLimit(2).multilineTextAlignment(.leading)
            if !item.displaySubtitle.isEmpty {
                Text(item.displaySubtitle).fpFont(.micro).foregroundStyle(FpColor.text3).lineLimit(1)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

struct RankFilterSheet: View {
    @ObservedObject var vm: RankViewModel
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(spacing: 0) {
            FpSheetHeader(title: "榜单筛选", onClose: { dismiss() })
            ScrollView {
                VStack(alignment: .leading, spacing: FpSpacing.x4) {
                    ForEach(vm.filterGroups) { group in
                        let options = vm.options(in: group)
                        if !options.isEmpty {
                            VStack(alignment: .leading, spacing: FpSpacing.x2) {
                                Text(group.title).fpFont(.title).foregroundStyle(FpColor.text)
                                LazyVGrid(columns: [GridItem(.adaptive(minimum: 80), spacing: FpSpacing.x2)],
                                          alignment: .leading, spacing: FpSpacing.x2) {
                                    ForEach(options) { option in
                                        FpChip(text: option.label, selected: vm.selection[group.key]?.contains(option.id) == true) {
                                            vm.toggle(group: group, option: option)
                                        }
                                    }
                                }
                            }
                            .padding(.horizontal, FpSpacing.x4)
                        }
                    }
                    if vm.filterGroups.isEmpty {
                        Text("这个榜单没有更多筛选项。")
                            .fpFont(.body).foregroundStyle(FpColor.text3)
                            .padding(.horizontal, FpSpacing.x4)
                    }
                }
                .padding(.vertical, FpSpacing.x3)
            }
            HStack(spacing: FpSpacing.x2) {
                Button("清空") { vm.clearFilters() }
                    .buttonStyle(FpSecondaryButtonStyle(compact: true))
                Spacer()
                Button("完成") { dismiss() }
                    .buttonStyle(FpPrimaryButtonStyle(compact: true))
            }
            .padding(FpSpacing.x4)
        }
        .background(FpCanvas())
    }
}

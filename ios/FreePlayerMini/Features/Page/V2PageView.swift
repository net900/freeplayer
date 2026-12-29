import SwiftUI

struct V2PageOption: Identifiable, Hashable {
    var id: String
    var title: String

    var label: String { title.isEmpty ? id : title }
}

struct V2PageFilterGroup: Identifiable, Hashable {
    var key: String
    var title: String
    var active: String
    var options: [V2PageOption]

    var id: String { key }
}

struct V2PageDataRow: Identifiable {
    var id: String
    var title: String
    var image: String
    var subtitle: String
    var badge: String
    var badgeColor: String
    var target: JSONObject?
}

struct V2PageRequest: Hashable {
    var page: String
    var title: String
    var tab: String
    var href: String
    var sort: String
    var filter: String
    var query: String
    var params: [String: String]

    func args(cursor: String) -> JSONObject {
        var parameters: JSONObject = [:]
        for (key, value) in params { parameters[key] = value }
        return [
            "page": page, "tab": tab, "cursor": cursor, "href": href, "title": title,
            "sort": sort, "filter": filter, "q": query, "params": parameters,
        ]
    }
}

@MainActor
final class V2PageViewModel: ObservableObject {
    let source: any SourceAdapter
    @Published private(set) var request: V2PageRequest
    @Published var queryInput: String
    @Published private(set) var items: [Item] = []
    @Published private(set) var dataRows: [V2PageDataRow] = []
    @Published private(set) var tabs: [V2PageOption] = []
    @Published private(set) var activeTab = ""
    @Published private(set) var layout = "grid"
    @Published private(set) var sorts: [V2PageOption] = []
    @Published private(set) var filters: [V2PageOption] = []
    @Published private(set) var activeSort = ""
    @Published private(set) var activeFilter = ""
    @Published private(set) var filterGroups: [V2PageFilterGroup] = []
    @Published private(set) var page = 1
    @Published private(set) var totalPages = 1
    @Published private(set) var nextCursor = ""
    @Published private(set) var hasMore = false
    @Published private(set) var emptyText = ""
    @Published private(set) var loading = true
    @Published private(set) var loadingMore = false
    @Published private(set) var error: String?
    @Published private(set) var scrollEpoch = 0
    @Published private(set) var pagingMode = "source"
    @Published private(set) var hotSearch = HotSearchResult.empty
    @Published private(set) var loadingHotSearch = false

    private var token = UUID()
    private var currentCursor = ""

    init(source: any SourceAdapter, request: V2PageRequest) {
        self.source = source
        self.request = request
        self.queryInput = request.query
    }

    var canLoadMore: Bool {
        hasMore && !loading && !loadingMore && displaysLoadMore
    }

    var displaysPager: Bool {
        totalPages > 1 && itemsOrDataNonEmpty && !displaysLoadMore
    }

    private var displaysLoadMore: Bool {
        let paging: String
        switch pagingMode {
        case "pages": paging = "pages"
        case "load_more": paging = "load_more"
        default: paging = source.uiManifest.display.paging
        }
        return paging == "load_more" || paging == "lazy" || totalPages <= 1
    }

    func applyPaging(_ mode: String) {
        let value = ["source", "pages", "load_more"].contains(mode) ? mode : "source"
        if pagingMode != value { pagingMode = value }
    }

    private var itemsOrDataNonEmpty: Bool { !items.isEmpty || !dataRows.isEmpty }

    func load(reset: Bool, cursorOverride: String? = nil) async {
        if reset {
            token = UUID()
            loading = true
            loadingMore = false
            error = nil
            items = []
            dataRows = []
            nextCursor = ""
            hasMore = false
            currentCursor = cursorOverride ?? ""
            scrollEpoch &+= 1
        } else {
            guard hasMore, !loading, !loadingMore else { return }
            loadingMore = true
            error = nil
        }
        let myToken = token
        let cursor = reset ? currentCursor : nextCursor
        let args = request.args(cursor: cursor)
        do {
            let data = try await source.uiPage(args: args)
            guard myToken == token, !Task.isCancelled else { return }
            apply(data, more: !reset, cursor: cursor)
        } catch {
            guard myToken == token, !Task.isCancelled else { return }
            self.error = (error as? SourceError)?.message ?? "页面加载失败"
            hasMore = false
        }
        if myToken == token {
            loading = false
            loadingMore = false
        }
    }

    private func apply(_ data: JSONObject, more: Bool, cursor: String) {
        if let title = data["title"] as? String, !title.isEmpty { request.title = title }
        if let value = data["layout"] as? String, !value.isEmpty { layout = value }
        if let active = data["active_tab"] as? String { activeTab = active }
        if let rows = data["tabs"] as? [Any] {
            tabs = parseOptions(rows)
            if activeTab.isEmpty { activeTab = tabs.first?.id ?? "" }
        }
        if let rows = data["sorts"] as? [Any] { sorts = parseOptions(rows) }
        if let rows = data["filters"] as? [Any] { filters = parseOptions(rows) }
        if let value = data["active_sort"] as? String { activeSort = value }
        if let value = data["active_filter"] as? String { activeFilter = value }
        if let rows = data["filter_groups"] as? [Any] { filterGroups = parseFilterGroups(rows) }
        emptyText = data.str("empty_text")
        page = max(1, data.int("page", page))
        totalPages = max(page, data.int("total_pages", page))

        if layout == "data" {
            let rows = objects(from: data.arr("items"))
            let incoming = rows.enumerated().map { index, row -> V2PageDataRow in
                let id = row.str("id").isEmpty ? "row-\(page)-\(index)" : row.str("id")
                return V2PageDataRow(
                    id: id, title: row.str("title"), image: row.str("image"),
                    subtitle: row.str("subtitle"), badge: row.str("badge"),
                    badgeColor: row.str("badge_color"), target: row.obj("target")
                )
            }
            if more {
                var seen = Set(dataRows.map(\.id))
                dataRows.append(contentsOf: incoming.filter { seen.insert($0.id).inserted })
            } else {
                dataRows = incoming
                items = []
            }
        } else {
            let rows = objects(from: data.arr("items")).map(Item.from).filter { !$0.id.isEmpty }
            if more {
                var seen = Set(items.map(\.id))
                items.append(contentsOf: rows.filter { seen.insert($0.id).inserted })
            } else {
                items = rows
                dataRows = []
            }
        }

        let next = data.str("next_cursor").trimmingCharacters(in: .whitespacesAndNewlines)
        let moreFlag = data.bool("has_more")
        hasMore = moreFlag && !next.isEmpty && next != cursor
        nextCursor = hasMore ? next : ""
        currentCursor = cursor
    }

    private func parseOptions(_ rows: [Any]) -> [V2PageOption] {
        objects(from: rows).compactMap { row in
            let id = row.str("id")
            guard !id.isEmpty else { return nil }
            return V2PageOption(id: id, title: row.str("title").trimmingCharacters(in: .whitespacesAndNewlines))
        }
    }

    private func parseFilterGroups(_ rows: [Any]) -> [V2PageFilterGroup] {
        objects(from: rows).compactMap { row in
            let key = row.str("key").trimmingCharacters(in: .whitespacesAndNewlines)
            let title = row.str("title").trimmingCharacters(in: .whitespacesAndNewlines)
            guard !key.isEmpty, !title.isEmpty else { return nil }
            let options = objects(from: row.arr("options")).compactMap { option -> V2PageOption? in
                let label = option.str("title").trimmingCharacters(in: .whitespacesAndNewlines)
                guard !label.isEmpty else { return nil }
                return V2PageOption(id: option.str("id"), title: label)
            }
            guard !options.isEmpty else { return nil }
            return V2PageFilterGroup(key: key, title: title, active: row.str("active"), options: options)
        }
    }

    func selectTab(_ id: String) async {
        guard request.tab != id else { return }
        request.tab = id
        activeTab = id
        await load(reset: true)
    }

    func selectSort(_ id: String) async {
        guard request.sort != id else { return }
        request.sort = id
        activeSort = id
        await load(reset: true)
    }

    func selectFilter(_ id: String) async {
        guard request.filter != id else { return }
        request.filter = id
        activeFilter = id
        await load(reset: true)
    }

    func selectGroupOption(_ group: V2PageFilterGroup, option: V2PageOption) async {
        if option.id.isEmpty { request.params.removeValue(forKey: group.key) }
        else { request.params[group.key] = option.id }
        filterGroups = filterGroups.map { current in
            guard current.key == group.key else { return current }
            return V2PageFilterGroup(key: current.key, title: current.title,
                                     active: option.id, options: current.options)
        }
        await load(reset: true)
    }

    func loadHotSearch() async {
        guard request.page == "search", source.supports(Cap.hotSearch), !loadingHotSearch else { return }
        loadingHotSearch = true
        defer { loadingHotSearch = false }
        if let result = try? await source.hotSearch() {
            guard !Task.isCancelled else { return }
            hotSearch = result
        }
    }

    func clearSearch() async {
        queryInput = ""
        request.query = ""
        await load(reset: true)
        await loadHotSearch()
    }

    func submitSearch() async {
        let query = queryInput.trimmingCharacters(in: .whitespacesAndNewlines)
        if query.isEmpty {
            await clearSearch()
            return
        }
        request.query = query
        await load(reset: true)
    }

    func gotoPage(_ target: Int) async {
        let bounded = min(max(1, target), max(1, totalPages))
        await load(reset: true, cursorOverride: String(bounded))
    }
}

struct V2PageView: View {
    let source: any SourceAdapter
    @EnvironmentObject private var settings: SettingsStore
    @EnvironmentObject private var registry: SourceRegistry
    @EnvironmentObject private var navigation: NavigationCoordinator
    @EnvironmentObject private var player: PlayerCoordinator
    @Environment(\.dismiss) private var dismiss
    @StateObject private var vm: V2PageViewModel
    @State private var jumpText = ""
    @State private var filtersExpanded = false

    init(source: any SourceAdapter, title: String, args: [String: String]) {
        self.source = source
        let reserved: Set<String> = ["page", "tab", "href", "title", "sort", "filter", "filters", "q", "query"]
        var params: [String: String] = [:]
        for (key, value) in args where !reserved.contains(key) { params[key] = value }
        let request = V2PageRequest(
            page: args["page"]?.isEmpty == false ? args["page"]! : "page",
            title: args["title"]?.isEmpty == false ? args["title"]! : title,
            tab: args["tab"] ?? "",
            href: args["href"] ?? "",
            sort: args["sort"] ?? "",
            filter: args["filter"] ?? args["filters"] ?? "",
            query: args["q"] ?? args["query"] ?? "",
            params: params
        )
        _vm = StateObject(wrappedValue: V2PageViewModel(source: source, request: request))
    }

    private var landscapeDisplay: Bool {
        source.uiManifest.display.landscape()
    }

    private var columns: [GridItem] {
        if landscapeDisplay {
            return fpPosterGridColumns(landscape: true)
        }
        return [GridItem(.adaptive(minimum: vm.layout == "data" ? 132 : 100,
                                   maximum: vm.layout == "data" ? 220 : 176),
                         spacing: FpSpacing.x3, alignment: .top)]
    }

    var body: some View {
        VStack(spacing: 0) {
            FpTopBar(title: vm.request.title.isEmpty ? "浏览" : vm.request.title,
                     subtitle: source.record.name, onBack: { dismiss() }) {
                FpIconButton(icon: FpIcons.retry, label: "刷新") {
                    Task { await vm.load(reset: true) }
                }
            }
            if vm.request.page == "search" { searchBar }
            if !vm.tabs.isEmpty { tabBar }
            if !vm.sorts.isEmpty || !vm.filters.isEmpty || !vm.filterGroups.isEmpty {
                pageOptionsBar
            }
            if !vm.filterGroups.isEmpty && filtersExpanded {
                filterGroupsPanel
            }
            ScrollViewReader { proxy in
                ScrollView {
                    Color.clear.frame(height: 0).id("top")
                    LazyVStack(alignment: .leading, spacing: FpSpacing.x3) {
                        content
                    }
                    .padding(.top, FpSpacing.x2)
                    .padding(.bottom, FpSpacing.x8)
                }
                .onChange(of: vm.scrollEpoch) { _ in
                    proxy.scrollTo("top", anchor: .top)
                }
            }
            .refreshable { await vm.load(reset: true) }
            if vm.displaysPager { pagerBar }
            if vm.canLoadMore {
                Button(vm.loadingMore ? "正在加载…" : "加载更多") {
                    Task { await vm.load(reset: false) }
                }
                .buttonStyle(FpSecondaryButtonStyle())
                .disabled(vm.loadingMore)
                .padding(.vertical, FpSpacing.x2)
            }
        }
        .background(FpCanvas())
        .toolbar(.hidden, for: .navigationBar)
        .onAppear { vm.applyPaging(settings.settings.v2Paging) }
        .onChange(of: settings.settings.v2Paging) { mode in vm.applyPaging(mode) }
        .task {
            vm.applyPaging(settings.settings.v2Paging)
            if vm.request.page == "search", vm.request.query.isEmpty {
                await vm.loadHotSearch()
            }
            await vm.load(reset: true)
        }
    }

    private var searchBar: some View {
        HStack(spacing: FpSpacing.x2) {
            HStack(spacing: FpSpacing.x2) {
                TextField("输入关键词搜索", text: $vm.queryInput)
                    .fpFont(.body)
                    .submitLabel(.search)
                    .onSubmit { Task { await vm.submitSearch() } }
                if !vm.queryInput.isEmpty {
                    FpIconButton(icon: FpIcons.close, label: "清空输入", tint: FpColor.text3) {
                        Task { await vm.clearSearch() }
                    }
                    .frame(width: 32, height: 32)
                }
            }
            .fpInputField()
            Button("搜索") { Task { await vm.submitSearch() } }
                .buttonStyle(FpPrimaryButtonStyle(compact: true))
                .disabled(vm.queryInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
        }
        .padding(.horizontal, FpSpacing.x4)
        .padding(.bottom, FpSpacing.x2)
    }

    private var tabBar: some View {
        FpTabRow(
            titles: vm.tabs.map(\.label),
            selected: Binding(
                get: { max(0, vm.tabs.firstIndex(where: { $0.id == vm.activeTab }) ?? 0) },
                set: { index in
                    guard vm.tabs.indices.contains(index) else { return }
                    Task { await vm.selectTab(vm.tabs[index].id) }
                }
            )
        )
    }

    private var pageOptionsBar: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 6) {
                if !vm.sorts.isEmpty {
                    Text("排序").fpFont(.micro).foregroundStyle(FpColor.text2)
                    ForEach(vm.sorts) { option in
                        FpChip(text: option.label, selected: option.id == vm.activeSort) {
                            Task { await vm.selectSort(option.id) }
                        }
                    }
                }
                if !vm.filters.isEmpty {
                    if !vm.sorts.isEmpty {
                        Rectangle().fill(FpColor.divider).frame(width: 1, height: 18)
                            .accessibilityHidden(true)
                    }
                    Text("筛选").fpFont(.micro).foregroundStyle(FpColor.text2)
                    ForEach(vm.filters) { option in
                        FpChip(text: option.label, selected: option.id == vm.activeFilter) {
                            Task { await vm.selectFilter(option.id) }
                        }
                    }
                }
                if !vm.filterGroups.isEmpty {
                    if !vm.sorts.isEmpty || !vm.filters.isEmpty {
                        Rectangle().fill(FpColor.divider).frame(width: 1, height: 18)
                            .accessibilityHidden(true)
                    }
                    let count = vm.filterGroups.filter { !$0.active.isEmpty }.count
                    Button {
                        filtersExpanded.toggle()
                    } label: {
                        HStack(spacing: 5) {
                            Text("更多筛选").fpFont(.body).fontWeight(filtersExpanded ? .semibold : .regular)
                            if count > 0 { FpBadge(text: "\(count)", color: FpColor.onAccent) }
                            Image(systemName: filtersExpanded ? FpIcons.chevronDown : FpIcons.chevronRight)
                                .font(.system(size: 10, weight: .semibold))
                        }
                        .foregroundStyle(filtersExpanded ? FpColor.accent : FpColor.text2)
                        .padding(.horizontal, 12)
                        .frame(minHeight: 40)
                        .background(Color.clear)
                        .overlay {
                            Capsule().strokeBorder(filtersExpanded ? FpColor.accent.opacity(0.55) : FpColor.divider,
                                                   lineWidth: filtersExpanded ? 1.2 : 1)
                                .allowsHitTesting(false)
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(FpCardButtonStyle())
                    .accessibilityLabel("更多筛选")
                    .accessibilityValue(count > 0 ? "已选 \(count) 项" : "未选择")
                }
            }
            .padding(.horizontal, FpSpacing.x4)
            .padding(.vertical, 3)
        }
    }

    private var filterGroupsPanel: some View {
        VStack(alignment: .leading, spacing: 10) {
            ForEach(vm.filterGroups) { group in
                VStack(alignment: .leading, spacing: 4) {
                    Text(group.title).fpFont(.micro).foregroundStyle(FpColor.text2)
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 6) {
                            ForEach(group.options) { option in
                                FpChip(text: option.label, selected: group.active == option.id) {
                                    Task { await vm.selectGroupOption(group, option: option) }
                                }
                            }
                        }
                    }
                }
            }
        }
        .padding(.horizontal, FpSpacing.x4)
        .padding(.top, 6)
        .padding(.bottom, 6)
        .transition(.opacity)
    }

    @ViewBuilder
    private var content: some View {
        if vm.request.page == "search",
           vm.request.query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
           !vm.hotSearch.guesses.isEmpty || !vm.hotSearch.boards.isEmpty {
            hotSearchContent
        } else if vm.loading && vm.items.isEmpty && vm.dataRows.isEmpty {
            DiscoverSkeleton(ratio: vm.layout == "data"
                             ? (landscapeDisplay ? 16.0 / 9.0 : 1.0)
                             : nil,
                             minWidth: landscapeDisplay ? 156 : (vm.layout == "data" ? 132 : 100),
                             maxWidth: landscapeDisplay ? 300 : (vm.layout == "data" ? 220 : 176))
        } else if let error = vm.error, vm.items.isEmpty && vm.dataRows.isEmpty {
            FpStateView(
                icon: FpIcons.warning, title: "页面加载失败", message: error,
                actionTitle: "重试", action: { Task { await vm.load(reset: true) } }
            )
        } else if vm.layout == "data" {
            if vm.dataRows.isEmpty {
                FpStateView(icon: FpIcons.empty,
                            title: vm.emptyText.isEmpty ? "暂无数据" : vm.emptyText)
            } else {
                dataGrid
            }
        } else if vm.items.isEmpty {
            FpStateView(icon: FpIcons.empty,
                        title: vm.emptyText.isEmpty ? "暂无内容" : vm.emptyText)
        } else {
            itemGrid
        }
        if let error = vm.error, !vm.items.isEmpty || !vm.dataRows.isEmpty {
            FpInlineError(message: error) { Task { await vm.load(reset: false) } }
        }
    }

    @ViewBuilder
    private var hotSearchContent: some View {
        VStack(alignment: .leading, spacing: FpSpacing.x4) {
            if !vm.hotSearch.guesses.isEmpty {
                VStack(alignment: .leading, spacing: FpSpacing.x2) {
                    Text("热门搜索").fpFont(.section).foregroundStyle(FpColor.text)
                        .accessibilityAddTraits(.isHeader)
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 150), spacing: FpSpacing.x2)],
                              alignment: .leading, spacing: FpSpacing.x2) {
                        ForEach(Array(vm.hotSearch.guesses.enumerated()), id: \.offset) { index, entry in
                            Button {
                                vm.queryInput = entry.word
                                Task { await vm.submitSearch() }
                            } label: {
                                HStack(spacing: 8) {
                                    Text("\(index + 1)")
                                        .fpFont(.micro).monospacedDigit()
                                        .foregroundStyle(index < 3 ? FpColor.accent : FpColor.text3)
                                        .frame(minWidth: 18)
                                    Text(entry.word).fpFont(.body).foregroundStyle(FpColor.text)
                                        .lineLimit(1)
                                    Spacer(minLength: 0)
                                    if !entry.hot.isEmpty {
                                        Text(entry.hot).fpFont(.micro).foregroundStyle(FpColor.text3)
                                            .lineLimit(1)
                                    }
                                }
                                .padding(.horizontal, 12)
                                .frame(minHeight: 42)
                                .background(FpColor.surfaceRaised,
                                            in: RoundedRectangle(cornerRadius: FpRadius.md, style: .continuous))
                                .overlay {
                                    RoundedRectangle(cornerRadius: FpRadius.md, style: .continuous)
                                        .strokeBorder(FpColor.divider, lineWidth: 1)
                                        .allowsHitTesting(false)
                                }
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(FpCardButtonStyle())
                        }
                    }
                }
            }
            ForEach(vm.hotSearch.boards) { board in
                VStack(alignment: .leading, spacing: FpSpacing.x2) {
                    if !board.name.isEmpty {
                        Text(board.name).fpFont(.micro).foregroundStyle(FpColor.text2)
                    }
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 6) {
                            ForEach(Array(board.items.enumerated()), id: \.offset) { _, entry in
                                FpChip(text: entry.word) {
                                    vm.queryInput = entry.word
                                    Task { await vm.submitSearch() }
                                }
                            }
                        }
                    }
                }
            }
        }
        .padding(.horizontal, FpSpacing.x4)
        .padding(.top, FpSpacing.x2)
    }

    private var itemGrid: some View {
        LazyVGrid(columns: columns, spacing: FpSpacing.x4) {
            ForEach(vm.items) { item in
                FpPosterCard(item: item, width: nil,
                             previewEnabled: source.uiManifest.display.hoverPreview,
                             previewMuted: source.uiManifest.display.previewMuted) { open(item) }
            }
        }
        .padding(.horizontal, FpSpacing.x4)
    }

    private var dataGrid: some View {
        LazyVGrid(columns: columns, spacing: FpSpacing.x3) {
            ForEach(vm.dataRows) { row in
                dataCard(row)
            }
        }
        .padding(.horizontal, FpSpacing.x4)
    }

    private func dataCard(_ row: V2PageDataRow) -> some View {
        Button {
            if let target = row.target { navigation.openTarget(target, fallbackTitle: row.title) }
        } label: {
            VStack(alignment: .leading, spacing: 7) {
                FpRemoteImage(url: row.image,
                              ratio: source.uiManifest.display.landscape() ? 16.0 / 9.0 : 1.0,
                              fallbackTitle: row.title)
                    .overlay(alignment: .topLeading) {
                        if !row.badge.isEmpty {
                            Text(row.badge)
                                .fpFont(.micro)
                                .foregroundStyle(.white)
                                .padding(.horizontal, 8)
                                .frame(minHeight: 22)
                                .background(Color(hexString: row.badgeColor) ?? Color.black.opacity(0.68),
                                            in: Capsule())
                                .padding(7)
                        }
                    }
                    .clipShape(RoundedRectangle(cornerRadius: FpRadius.lg, style: .continuous))
                    .overlay {
                        RoundedRectangle(cornerRadius: FpRadius.lg, style: .continuous)
                            .strokeBorder(FpColor.divider, lineWidth: 1)
                            .allowsHitTesting(false)
                    }
                Text(row.title)
                    .fpFont(.body).fontWeight(.semibold)
                    .foregroundStyle(FpColor.text)
                    .lineLimit(2)
                    .multilineTextAlignment(.leading)
                    .frame(maxWidth: .infinity, alignment: .leading)
                if !row.subtitle.isEmpty {
                    Text(row.subtitle).fpFont(.micro).foregroundStyle(FpColor.text3).lineLimit(1)
                }
            }
        }
        .buttonStyle(FpCardButtonStyle())
        .disabled(row.target == nil)
        .accessibilityLabel([row.title, row.subtitle, row.badge].filter { !$0.isEmpty }.joined(separator: "，"))
    }

    private var pagerBar: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                Button("上一页") {
                    Task { await vm.gotoPage(vm.page - 1) }
                }
                .buttonStyle(FpSecondaryButtonStyle(compact: true))
                .disabled(vm.loading || vm.page <= 1)
                Text("第 \(vm.page) / \(vm.totalPages) 页")
                    .fpFont(.body).foregroundStyle(FpColor.text2).monospacedDigit()
                Button("下一页") {
                    Task { await vm.gotoPage(vm.page + 1) }
                }
                .buttonStyle(FpSecondaryButtonStyle(compact: true))
                .disabled(vm.loading || vm.page >= vm.totalPages)
                TextField("页码", text: $jumpText)
                    .keyboardType(.numberPad)
                    .frame(width: 54)
                    .multilineTextAlignment(.center)
                    .fpInputField(minHeight: 36)
                Button("跳转") {
                    guard let target = Int(jumpText) else { return }
                    jumpText = ""
                    Task { await vm.gotoPage(target) }
                }
                .buttonStyle(FpSecondaryButtonStyle(compact: true))
                .disabled(vm.loading || Int(jumpText) == nil)
            }
            .padding(.horizontal, FpSpacing.x4)
            .padding(.vertical, 6)
        }
    }

    private func open(_ item: Item) {
        if source.supports(Cap.detail) {
            navigation.openDetail(item)
        } else if source.supports(Cap.play) {
            player.open(PlaybackRequest(sourceId: source.record.id, itemId: item.id,
                                         title: item.title, cover: item.cover,
                                         episodeId: item.extraString("vid"),
                                         contentType: item.extraString("content_type")))
        }
    }
}

struct V2NavButton: View {
    let source: any SourceAdapter
    var tint: Color = FpColor.text
    @EnvironmentObject private var navigation: NavigationCoordinator
    @State private var showSheet = false

    var body: some View {
        let groups = source.uiManifest.usableNavigationGroups(capabilities: source.capabilities)
        if !groups.isEmpty {
            FpIconButton(icon: FpIcons.list, label: "内容源导航", tint: tint) {
                showSheet = true
            }
            .sheet(isPresented: $showSheet) {
                V2NavigationSheet(source: source)
                    .environmentObject(navigation)
                    .presentationDetents([.medium, .large])
                    .presentationDragIndicator(.visible)
            }
        }
    }
}

struct V2NavigationSheet: View {
    let source: any SourceAdapter
    @EnvironmentObject private var navigation: NavigationCoordinator
    @Environment(\.dismiss) private var dismiss

    private var groups: [NavGroup] {
        source.uiManifest.usableNavigationGroups(capabilities: source.capabilities)
    }

    var body: some View {
        VStack(spacing: 0) {
            FpSheetHeader(title: "浏览", subtitle: source.record.name, onClose: { dismiss() })
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    ForEach(Array(groups.enumerated()), id: \.offset) { _, group in
                        VStack(alignment: .leading, spacing: 8) {
                            if !group.title.isEmpty {
                                Text(group.title).fpFont(.micro).foregroundStyle(FpColor.text2)
                                    .padding(.leading, 4)
                            }
                            ForEach(group.items, id: \.self) { item in
                                Button {
                                    dismiss()
                                    navigation.open(item)
                                } label: {
                                    HStack(spacing: 12) {
                                        Image(systemName: iconName(for: item))
                                            .font(.system(size: 17, weight: .medium))
                                            .foregroundStyle(FpColor.text)
                                            .frame(width: 28)
                                            .accessibilityHidden(true)
                                        Text(item.title)
                                            .fpFont(.title)
                                            .foregroundStyle(FpColor.text)
                                            .lineLimit(1)
                                        Spacer()
                                        Image(systemName: FpIcons.chevronRight)
                                            .font(.system(size: 11, weight: .semibold))
                                            .foregroundStyle(FpColor.text3)
                                            .accessibilityHidden(true)
                                    }
                                    .frame(minHeight: 48)
                                    .contentShape(Rectangle())
                                    .fpSurfaceCard(padding: 12)
                                }
                                .buttonStyle(FpCardButtonStyle())
                            }
                        }
                    }
                }
                .padding(FpSpacing.x4)
            }
        }
        .background(FpCanvas())
    }

    private func iconName(for item: NavItem) -> String {
        if !item.icon.isEmpty {
            switch item.icon.lowercased() {
            case "home": return FpIcons.home
            case "search": return FpIcons.search
            case "leaderboard", "rank": return FpIcons.rank
            case "new": return FpIcons.new
            case "category": return FpIcons.category
            case "subtitle", "subtitles": return "captions.bubble"
            case "library", "person": return FpIcons.library
            case "download", "downloads": return FpIcons.download
            case "settings": return FpIcons.settings
            default: return item.icon
            }
        }
        switch item.page {
        case "home.feed", "home": return FpIcons.home
        case "search", "list.search": return FpIcons.search
        case "list.rank": return FpIcons.rank
        case "list.new": return FpIcons.new
        case "list.category": return FpIcons.category
        case "library.history", "library.favorites", "library.likes", "library.follows", "library.reservations":
            return FpIcons.library
        case "library.downloads", "library.download":
            return FpIcons.download
        default: return FpIcons.category
        }
    }
}

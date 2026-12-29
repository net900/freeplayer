import SwiftUI

@MainActor
final class SearchViewModel: ObservableObject {
    let source: any SourceAdapter
    let library: LibraryStore
    let toast: ToastCenter

    @Published private(set) var query = ""
    @Published private(set) var suggestions: [String] = []
    @Published private(set) var suggestionItems: [Item] = []
    @Published private(set) var history: [String] = []
    @Published private(set) var results: [Item] = []
    @Published private(set) var submitted = false
    @Published private(set) var searching = false
    @Published private(set) var loadingMore = false
    @Published private(set) var error: String?
    @Published private(set) var tab = 0
    @Published private(set) var total = 0
    @Published private(set) var hotSearchResult = HotSearchResult.empty
    @Published private(set) var loadingHotSearch = false
    @Published private(set) var selectedFilter = ""
    @Published private(set) var loadMoreToken = 0

    private var next = ""
    private var visitedCursors = Set<String>()
    private var stalePages = 0
    private var historyRevision = 0
    private var suggestTask: Task<Void, Never>?
    private var searchTask: Task<Void, Never>?
    private var epoch = 0

    init(source: any SourceAdapter, library: LibraryStore, toast: ToastCenter) {
        self.source = source
        self.library = library
        self.toast = toast
    }

    var canLoadMore: Bool { !next.isEmpty }

    func loadHotSearch() async {
        guard source.supports(Cap.hotSearch), !loadingHotSearch else { return }
        loadingHotSearch = true
        defer { loadingHotSearch = false }
        if let result = try? await source.hotSearch() {
            guard !Task.isCancelled else { return }
            hotSearchResult = result
        }
    }

    func selectFilter(_ value: String) {
        guard source.supports(Cap.searchFilter), selectedFilter != value else { return }
        selectedFilter = value
        if submitted { runSearch(reset: true) }
    }

    func loadHistory() async {
        historyRevision &+= 1
        let revision = historyRevision
        guard let words = try? await library.searchHistory(sourceId: source.record.id) else { return }
        guard !Task.isCancelled, revision == historyRevision else { return }
        history = words
    }

    func cancel() {
        suggestTask?.cancel()
        searchTask?.cancel()
        epoch += 1
        searching = false
        loadingMore = false
    }

    func queryChanged(_ value: String) {
        cancel()
        query = value
        submitted = false
        error = nil
        suggestions = []
        suggestionItems = []
        results = []
        total = 0
        next = ""
        visitedCursors = []
        stalePages = 0
        let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, source.supports(Cap.suggest) else { return }
        let currentEpoch = epoch
        suggestTask = Task {
            try? await Task.sleep(nanoseconds: 140_000_000)
            guard !Task.isCancelled else { return }
            do {
                let result = try await source.suggest(q: trimmed)
                guard !Task.isCancelled, currentEpoch == self.epoch else { return }
                var seenWords = Set<String>()
                let words = result.words.compactMap { raw -> String? in
                    let word = raw.trimmingCharacters(in: .whitespacesAndNewlines)
                    guard !word.isEmpty, seenWords.insert(word).inserted else { return nil }
                    return word
                }
                var seenIDs = Set<String>()
                suggestions = Array(words.prefix(10))
                suggestionItems = Array(result.items.filter {
                    !$0.id.isEmpty && seenIDs.insert($0.id).inserted
                }.prefix(10))
            } catch {
                guard !Task.isCancelled, currentEpoch == self.epoch else { return }
                suggestions = []
                suggestionItems = []
            }
        }
    }

    func submit(_ value: String? = nil) {
        let text = (value ?? query).trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, source.supports(Cap.search) else { return }
        query = text
        submitted = true
        suggestions = []
        suggestionItems = []
        runSearch(reset: true, saveHistory: true)
    }

    func selectTab(_ index: Int) {
        guard index != tab, (0...2).contains(index) else { return }
        tab = index
        if submitted { runSearch(reset: true) }
    }

    func loadMore() {
        guard submitted, !searching, !loadingMore, !next.isEmpty else { return }
        runSearch(reset: false)
    }

    func deleteHistory(_ item: String) async {
        try? await library.deleteSearchQuery(sourceId: source.record.id, query: item)
        await loadHistory()
    }

    func clearHistory() async {
        try? await library.clearSearchHistory(sourceId: source.record.id)
        await loadHistory()
    }

    private func tabType() -> Int {
        switch tab {
        case 1: return 29
        case 2: return 30
        default: return 11
        }
    }

    private func runSearch(reset: Bool, saveHistory: Bool = false) {
        cancel()
        let currentEpoch = epoch
        let text = query
        let cursor = reset ? "" : next
        error = nil
        if reset {
            searching = true
            total = 0
            results = []
            next = ""
            visitedCursors = []
            stalePages = 0
        } else {
            loadingMore = true
        }
        searchTask = Task {
            guard !Task.isCancelled else { return }
            if saveHistory {
                try? await library.addSearchQuery(sourceId: source.record.id, query: text)
                guard !Task.isCancelled else { return }
                await loadHistory()
            }
            guard !Task.isCancelled, currentEpoch == epoch else { return }
            do {
                var requestCursor = cursor
                var pages = 0
                let activeFilter = selectedFilter
                while true {
                    let page: ItemPage
                    if source.supports(Cap.searchFilter) {
                        page = try await source.searchFiltered(
                            q: text, cursor: requestCursor, limit: 20, filter: activeFilter
                        )
                    } else {
                        page = try await source.search(
                            q: text, cursor: requestCursor, limit: 20, tabType: tabType()
                        )
                    }
                    guard !Task.isCancelled, currentEpoch == epoch else { return }
                    var seen = Set(results.map(\.id))
                    let fresh = page.items.filter { !$0.id.isEmpty && seen.insert($0.id).inserted }
                    results.append(contentsOf: fresh)
                    visitedCursors.insert(requestCursor)
                    let nextCursor: String
                    if page.next.isEmpty || page.next == requestCursor || visitedCursors.contains(page.next) {
                        nextCursor = ""
                    } else if fresh.isEmpty {
                        stalePages += 1
                        nextCursor = stalePages >= 3 ? "" : page.next
                    } else {
                        stalePages = 0
                        nextCursor = page.next
                    }
                    next = nextCursor
                    total = page.total > 0 ? page.total : results.count
                    loadMoreToken &+= 1
                    pages += 1
                    // An empty first page with a cursor should not strand a
                    // reset search in the empty state; retry a bounded number.
                    guard reset, results.isEmpty, !nextCursor.isEmpty, pages < 3 else { break }
                    requestCursor = nextCursor
                }
            } catch {
                guard !Task.isCancelled, currentEpoch == epoch else { return }
                self.error = (error as? SourceError)?.message ?? "搜索失败"
            }
            searching = false
            loadingMore = false
        }
    }
}

struct SearchView: View {
    let source: any SourceAdapter
    let library: LibraryStore
    let toast: ToastCenter
    var initialQuery: String = ""

    @EnvironmentObject private var navigation: NavigationCoordinator
    @EnvironmentObject private var player: PlayerCoordinator
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dismiss) private var dismiss
    @FocusState private var focused: Bool
    @State private var firstVisit = true
    @StateObject private var vm: SearchViewModel

    init(source: any SourceAdapter, library: LibraryStore, toast: ToastCenter, initialQuery: String = "") {
        self.source = source
        self.library = library
        self.toast = toast
        self.initialQuery = initialQuery
        _vm = StateObject(wrappedValue: SearchViewModel(
            source: source, library: library, toast: toast
        ))
    }

    var body: some View {
        VStack(spacing: 0) {
            searchBar(vm)
            if !vm.submitted {
                initialContent(vm)
            } else {
                resultsContent(vm)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .foregroundStyle(FpColor.text)
        .background(FpCanvas())
        .toolbar(.hidden, for: .navigationBar)
        .tint(FpColor.accent)
        .scrollDismissesKeyboard(.interactively)
        .task {
            if firstVisit {
                firstVisit = false
                if !initialQuery.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    vm.queryChanged(initialQuery)
                    vm.submit(initialQuery)
                } else {
                    focused = true
                }
            }
            await vm.loadHistory()
            await vm.loadHotSearch()
        }
        .onDisappear { vm.cancel() }
    }

    private func submit(_ text: String? = nil) {
        focused = false
        vm.submit(text)
    }

    private func result(_ item: Item) -> some View {
        SearchRow(item: item) {
            focused = false
            if source.supports(Cap.detail) {
                navigation.openDetail(item)
            } else if source.supports(Cap.play) {
                player.open(PlaybackRequest(sourceId: source.record.id, itemId: item.id,
                                            title: item.title, cover: item.cover, episodeId: item.extraString("vid"),
                                         contentType: item.extraString("content_type")))
            }
        }
        .disabled(!source.supportsAny([Cap.detail, Cap.play]))
        .padding(.horizontal, FpSpacing.x4)
    }

    private func searchBar(_ vm: SearchViewModel) -> some View {
        let empty = vm.query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        return HStack(spacing: FpSpacing.x2) {
            FpIconButton(icon: FpIcons.back, label: "返回") { dismiss() }
            HStack(spacing: FpSpacing.x2) {
                Image(systemName: FpIcons.search).font(.system(size: 16, weight: .medium))
                    .foregroundStyle(focused ? FpColor.accent : FpColor.text3).accessibilityHidden(true)
                ZStack(alignment: .leading) {
                    if vm.query.isEmpty {
                        Text("片名、演员或关键词").fpFont(.body).lineLimit(1)
                            .foregroundStyle(FpColor.text2).allowsHitTesting(false).accessibilityHidden(true)
                    }
                    TextField("片名、演员或关键词", text: Binding(
                        get: { vm.query }, set: { vm.queryChanged($0) }
                    ), prompt: Text(""))
                    .textFieldStyle(.plain)
                    .fpFont(.body).foregroundColor(FpColor.text).tint(FpColor.accent)
                    .focused($focused).submitLabel(.search)
                    .onSubmit { submit() }
                    .autocorrectionDisabled().textInputAutocapitalization(.never)
                }
                if !vm.query.isEmpty {
                    FpIconButton(icon: FpIcons.close, label: "清空输入", tint: FpColor.text3) {
                        vm.queryChanged("")
                        focused = true
                    }
                }
            }
            .padding(.leading, FpSpacing.x3).padding(.trailing, vm.query.isEmpty ? FpSpacing.x3 : 0)
            .frame(minHeight: 48)
            .background(FpColor.surfaceStrong.opacity(0.85),
                        in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .overlay {
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .strokeBorder(focused ? FpColor.accent.opacity(0.9) : FpColor.divider,
                                  lineWidth: focused ? 1.5 : 1)
                    .allowsHitTesting(false)
                    .animation(FpMotion.animation(FpMotion.quick, reduceMotion: reduceMotion), value: focused)
            }
            Button("搜索") { submit() }
                .fpFont(.body).fontWeight(.semibold)
                .foregroundStyle(empty ? FpColor.text3 : FpColor.onAccent)
                .padding(.horizontal, 12)
                .frame(minHeight: 42).fixedSize()
                .background(empty ? FpColor.surfaceMuted : FpColor.accent, in: Capsule())
                .buttonStyle(FpCardButtonStyle()).disabled(empty)
        }
        .padding(.horizontal, FpSpacing.x4).padding(.top, FpSpacing.x1).padding(.bottom, FpSpacing.x3)
    }

    @ViewBuilder
    private func initialContent(_ vm: SearchViewModel) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: FpSpacing.x4) {
                if !vm.query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    suggestions(vm)
                } else {
                    historySection(vm)
                    hotSearchSection(vm)
                }
            }
            .padding(.top, FpSpacing.x2)
            .padding(.bottom, FpSpacing.x8)
        }
        .scrollBounceBehavior(.basedOnSize)
    }

    private func historySection(_ vm: SearchViewModel) -> some View {
        VStack(alignment: .leading, spacing: FpSpacing.x2) {
            if vm.history.isEmpty {
                Text("搜索\(source.record.name)").fpFont(.section).foregroundStyle(FpColor.text)
                    .accessibilityAddTraits(.isHeader)
                    .frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, FpSpacing.x4)
            } else {
                HStack {
                    Text("最近搜索").fpFont(.section).foregroundStyle(FpColor.text)
                        .accessibilityAddTraits(.isHeader)
                    Spacer()
                    Button("清空") { Task { await vm.clearHistory() } }
                        .buttonStyle(FpGhostButtonStyle())
                }
                .padding(.horizontal, FpSpacing.x4)
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 155), spacing: FpSpacing.x2)], spacing: FpSpacing.x2) {
                    ForEach(vm.history, id: \.self) { word in
                        HStack(spacing: 0) {
                            Button { submit(word) } label: {
                                Text(word).fpFont(.body).foregroundStyle(FpColor.text2).lineLimit(1)
                                    .frame(maxWidth: .infinity, minHeight: 42, alignment: .leading)
                                    .contentShape(Rectangle())
                            }
                            Button { Task { await vm.deleteHistory(word) } } label: {
                                Image(systemName: FpIcons.close).font(.system(size: 11, weight: .semibold))
                                    .foregroundStyle(FpColor.text3).frame(width: 38, height: 42)
                                    .contentShape(Rectangle())
                            }
                            .accessibilityLabel("删除搜索记录：\(word)")
                        }
                        .padding(.leading, 12)
                        .background(FpColor.surfaceRaised,
                                    in: RoundedRectangle(cornerRadius: FpRadius.md, style: .continuous))
                        .overlay {
                            RoundedRectangle(cornerRadius: FpRadius.md, style: .continuous)
                                .strokeBorder(FpColor.divider, lineWidth: 1).allowsHitTesting(false)
                        }
                        .buttonStyle(FpCardButtonStyle())
                    }
                }
                .padding(.horizontal, FpSpacing.x4)
            }
        }
    }

    @ViewBuilder
    private func hotSearchSection(_ vm: SearchViewModel) -> some View {
        let hot = vm.hotSearchResult
        if !hot.guesses.isEmpty || !hot.boards.isEmpty {
            VStack(alignment: .leading, spacing: FpSpacing.x3) {
                Text("热门搜索").fpFont(.section).foregroundStyle(FpColor.text)
                    .accessibilityAddTraits(.isHeader)
                    .padding(.horizontal, FpSpacing.x4)
                if !hot.guesses.isEmpty {
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 150), spacing: FpSpacing.x2)],
                              alignment: .leading, spacing: FpSpacing.x2) {
                        ForEach(Array(hot.guesses.enumerated()), id: \.offset) { index, entry in
                            Button { submit(entry.word) } label: {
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
                    .padding(.horizontal, FpSpacing.x4)
                }
                ForEach(hot.boards) { board in
                    VStack(alignment: .leading, spacing: 6) {
                        if !board.name.isEmpty {
                            Text(board.name).fpFont(.micro).foregroundStyle(FpColor.text2)
                                .padding(.horizontal, FpSpacing.x4)
                        }
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 6) {
                                ForEach(Array(board.items.enumerated()), id: \.offset) { _, entry in
                                    FpChip(text: entry.word) { submit(entry.word) }
                                }
                            }
                            .padding(.horizontal, FpSpacing.x4)
                        }
                    }
                }
            }
        }
    }

    private func suggestions(_ vm: SearchViewModel) -> some View {
        VStack(alignment: .leading, spacing: FpSpacing.x2) {
            Button { submit() } label: {
                HStack(spacing: 12) {
                    Image(systemName: FpIcons.search)
                    Text("搜索“\(vm.query)”").fpFont(.title).lineLimit(1)
                    Spacer(minLength: 0)
                }
                .foregroundStyle(FpColor.accent).frame(minHeight: 44).contentShape(Rectangle())
            }
            .buttonStyle(FpCardButtonStyle()).padding(.horizontal, FpSpacing.x4)
            ForEach(vm.suggestionItems) { item in result(item) }
            ForEach(Array(vm.suggestions.enumerated()), id: \.offset) { _, word in
                Button { submit(word) } label: {
                    HStack {
                        Text(word).fpFont(.body).lineLimit(1)
                        Spacer()
                        Image(systemName: FpIcons.searchShortcut).font(.caption).accessibilityHidden(true)
                    }
                    .foregroundStyle(FpColor.text2).frame(minHeight: 44).contentShape(Rectangle())
                }
                .buttonStyle(FpCardButtonStyle()).padding(.horizontal, FpSpacing.x4)
            }
        }
    }

    private func resultsContent(_ vm: SearchViewModel) -> some View {
        VStack(spacing: 0) {
            if source.supports(Cap.searchFilter) {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 6) {
                        ForEach(Array(Self.filterOptions.enumerated()), id: \.offset) { _, option in
                            FpChip(text: option.1, selected: vm.selectedFilter == option.0) {
                                vm.selectFilter(option.0)
                            }
                        }
                    }
                    .padding(.horizontal, FpSpacing.x4)
                }
                .padding(.bottom, FpSpacing.x2)
            } else if !vm.results.isEmpty {
                HStack(alignment: .firstTextBaseline) {
                    Text("搜索结果").fpFont(.section).foregroundStyle(FpColor.text)
                        .accessibilityAddTraits(.isHeader)
                    Spacer()
                    Text("\(vm.total) 条").fpFont(.body).foregroundStyle(FpColor.text3)
                }
                .padding(.horizontal, FpSpacing.x4).padding(.bottom, FpSpacing.x2)
            }
            if vm.searching {
                skeleton
            } else if let error = vm.error, vm.results.isEmpty {
                FpStateView(
                    icon: FpIcons.warning,
                    title: "搜索失败",
                    message: error,
                    actionTitle: "重试",
                    action: { submit() }
                )
            } else if vm.results.isEmpty {
                FpStateView(
                    icon: FpIcons.empty,
                    title: "没有找到相关内容",
                    message: "换一个关键词试试。"
                )
            } else {
                ScrollView {
                    LazyVStack(spacing: 0) {
                        ForEach(vm.results) { item in result(item) }
                        if let error = vm.error {
                            FpInlineError(message: error) { vm.loadMore() }
                        } else if vm.loadingMore {
                            FpLoadingView(text: "加载更多…")
                        } else if vm.canLoadMore {
                            Color.clear.frame(height: 1)
                                .id(vm.loadMoreToken)
                                .onAppear { vm.loadMore() }
                        }
                    }
                    .padding(.bottom, FpSpacing.x8)
                }
                .scrollBounceBehavior(.basedOnSize)
            }
        }
    }

    private static let filterOptions: [(String, String)] = [
        ("", "全部"), ("short_play", "真人剧"), ("comic", "漫剧"),
        ("ai_comic", "AI剧"), ("film", "影视剧"),
    ]

    private var skeleton: some View {
        VStack(spacing: FpSpacing.x3) {
            ForEach(0..<5, id: \.self) { _ in
                HStack(spacing: FpSpacing.x3) {
                    FpSkeleton(height: 96).frame(width: 72)
                    VStack(alignment: .leading, spacing: 6) {
                        FpSkeleton(height: 16).frame(width: 180)
                        FpSkeleton(height: 12).frame(width: 120)
                    }
                    Spacer()
                }
                .padding(.horizontal, FpSpacing.x4)
            }
            Spacer()
        }
        .padding(.top, FpSpacing.x3)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("正在搜索")
    }
}

struct SearchRow: View {
    let item: Item
    let action: () -> Void
    @Environment(\.fpDisplay) private var display

    var body: some View {
        Button(action: action) {
            HStack(alignment: .top, spacing: FpSpacing.x3) {
                FpRemoteImage(url: item.cover, ratio: display.coverAspectRatio,
                              fallbackTitle: item.title)
                    .frame(width: display.landscape() ? 128 : 76)
                    .clipShape(RoundedRectangle(cornerRadius: FpRadius.sm, style: .continuous))
                VStack(alignment: .leading, spacing: 6) {
                    Text(item.title)
                        .fpFont(.title).fontWeight(.medium)
                        .foregroundStyle(FpColor.text)
                        .lineLimit(2)
                    HStack(spacing: 6) {
                        if !item.type.isEmpty { Text(item.type) }
                        if let tag = item.tags.first { Text(tag) }
                        if !item.updatedAt.isEmpty { Text(item.updatedAt) }
                        if item.episodeCount > 0 { Text("全 \(item.episodeCount) 集") }
                    }
                    .fpFont(.micro).fontWeight(.regular)
                    .foregroundStyle(FpColor.text3)
                    .lineLimit(1)
                    if !item.description.isEmpty {
                        Text(item.description).fpFont(.body).foregroundStyle(FpColor.text2)
                            .multilineTextAlignment(.leading).lineLimit(2)
                    }
                }
                Spacer(minLength: 4)
                if !item.scoreText.isEmpty {
                    Text(item.scoreText)
                        .fpFont(.body).fontWeight(.semibold)
                        .foregroundStyle(FpColor.accent)
                }
            }
            .padding(.vertical, FpSpacing.x2)
            .contentShape(Rectangle())
        }
        .buttonStyle(FpButtonRowStyle())
        .accessibilityLabel([item.title, item.type, item.episodeCount > 0 ? "全 \(item.episodeCount) 集" : ""]
            .filter { !$0.isEmpty }.joined(separator: "，"))
    }
}

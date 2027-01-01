import SwiftUI

struct NewView: View {
    @EnvironmentObject private var registry: SourceRegistry
    @Environment(\.dismiss) private var dismiss
    @State private var tab = 0
    @State private var gender = "2"
    @State private var items: [Item] = []
    @State private var loading = true
    @State private var loadingMore = false
    @State private var error: String?
    @State private var next = ""
    @State private var sectionRevision: UInt64 = 0
    @State private var loadRevision: UInt64 = 0

    private var source: (any SourceAdapter)? { registry.active }
    private var showNew: Bool { source?.supports(Cap.new) == true }
    private var showCalendar: Bool { source?.supports(Cap.calendar) == true }
    private var showGenderTabs: Bool {
        guard let source, source.uiManifest.newGenderTabs else { return false }
        let url = source.record.packageUrl.lowercased()
        return source.record.id == "hongguo-v2"
            || source.record.id.hasPrefix("hongguo-v2_")
            || url.contains("/hongguo-v2.js")
    }

    var body: some View {
        Group {
            if let source, showNew || showCalendar {
                VStack(spacing: 0) {
                    FpTopBar(title: "新上", subtitle: source.record.name, onBack: { dismiss() })
                    if showNew && showCalendar {
                        FpSegmented(items: [(value: 0, label: "最新"), (value: 1, label: "日历")],
                                    selection: Binding(get: { tab }, set: {
                                        tab = $0
                                        sectionRevision &+= 1
                                    }))
                            .padding(.horizontal, FpSpacing.x4)
                            .padding(.bottom, FpSpacing.x1)
                    }
                    if showCalendar && (tab == 1 || !showNew) {
                        CalendarContent(source: source, sectionRevision: sectionRevision)
                    } else {
                        if showGenderTabs {
                            ScrollView(.horizontal, showsIndicators: false) {
                                HStack(spacing: FpSpacing.x2) {
                                    ForEach(Array([("2", "全部"), ("1", "男频"), ("0", "女频")].enumerated()), id: \.offset) { _, item in
                                        FpChip(text: item.1, selected: gender == item.0) {
                                            sectionRevision &+= 1
                                            guard gender != item.0 else { return }
                                            gender = item.0
                                            Task { await load(reset: true) }
                                        }
                                    }
                                }
                                .padding(.horizontal, FpSpacing.x4)
                            }
                        }
                        listBody
                    }
                }
                .task {
                    if showNew && tab == 0 && items.isEmpty { await load(reset: true) }
                }
                .onChange(of: tab) { value in
                    if value == 0 && items.isEmpty { Task { await load(reset: true) } }
                }
            } else {
                FpStateView(icon: FpIcons.new, title: "当前源没有新上",
                            actionTitle: "返回", action: { dismiss() })
            }
        }
        .background(FpCanvas())
        .toolbar(.hidden, for: .navigationBar)
    }

    private var listBody: some View {
        DiscoverScroll(topRequest: DiscoverTopRequest(section: sectionRevision)) {
            LazyVStack(spacing: FpSpacing.x4) {
                if loading {
                    DiscoverSkeleton()
                } else if let error, items.isEmpty {
                    FpStateView(icon: FpIcons.warning, title: "加载失败", message: error,
                                actionTitle: "重试", action: { Task { await load(reset: true) } })
                } else if items.isEmpty {
                    FpStateView(icon: FpIcons.new, title: "这里还没有新内容", actionTitle: "刷新",
                                action: { Task { await load(reset: true) } })
                } else {
                    DiscoverGrid(items: items) {
                        if !next.isEmpty && !loadingMore && error == nil { Task { await load(reset: false) } }
                    }
                    if loadingMore { FpLoadingView(text: "加载更多…") }
                    if let error { FpInlineError(message: error) { Task { await load(reset: false) } } }
                }
            }
            .padding(.top, FpSpacing.x2).padding(.bottom, FpSpacing.x8)
        }
    }

    private func load(reset: Bool) async {
        guard let source, source.supports(Cap.new) else {
            loading = false
            return
        }
        guard reset || (!loading && !loadingMore && !next.isEmpty) else { return }
        loadRevision &+= 1
        let revision = loadRevision
        let cursor = reset ? "" : next
        if reset { loading = true; error = nil; items = []; next = "" } else { loadingMore = true }
        defer {
            if revision == loadRevision { loading = false; loadingMore = false }
        }
        do {
            let page = try await source.newItems(gender: gender, cursor: cursor, limit: 20)
            guard revision == loadRevision, !Task.isCancelled else { return }
            var seen = Set(items.map(\.id))
            items.append(contentsOf: page.items.filter { !$0.id.isEmpty && seen.insert($0.id).inserted })
            next = page.next == cursor ? "" : page.next
            error = nil
        } catch {
            guard revision == loadRevision, !Task.isCancelled else { return }
            self.error = (error as? SourceError)?.message ?? "加载失败"
        }
    }
}

struct CalendarView: View {
    @EnvironmentObject private var registry: SourceRegistry
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        if let source = registry.active, source.supports(Cap.calendar) {
            VStack(spacing: 0) {
                FpTopBar(title: "追剧日历", subtitle: source.record.name, onBack: { dismiss() })
                CalendarContent(source: source)
            }
            .background(FpCanvas())
            .toolbar(.hidden, for: .navigationBar)
        } else {
            FpStateView(icon: FpIcons.calendar, title: "当前源没有日历",
                        actionTitle: "返回", action: { dismiss() })
        }
    }
}

struct CalendarContent: View {
    let source: any SourceAdapter
    var sectionRevision: UInt64 = 0
    @EnvironmentObject private var registry: SourceRegistry
    @EnvironmentObject private var library: LibraryStore
    @EnvironmentObject private var toast: ToastCenter
    @EnvironmentObject private var auth: AuthGate
    @State private var dates: [String] = []
    @State private var selected = ""
    @State private var items: [Item] = []
    @State private var loading = true
    @State private var loadingMore = false
    @State private var error: String?
    @State private var next = ""
    @State private var visitedCursors = Set<String>()
    @State private var dateRevision: UInt64 = 0
    @State private var loadRevision: UInt64 = 0
    @State private var reservedIds: Set<String> = []
    @State private var reservationInFlight: Set<String> = []
    @State private var pendingReservation: Item?

    private var canReserve: Bool {
        source.supports(Cap.reserve) || source.supports(Cap.reservation)
    }

    var body: some View {
        VStack(spacing: 0) {
            if loading && dates.isEmpty {
                FpLoadingView(text: "正在加载日历…").frame(maxHeight: .infinity)
            } else if dates.isEmpty {
                FpStateView(icon: FpIcons.calendar, title: "日历暂不可用",
                            message: error ?? "", actionTitle: "重试",
                            action: { Task { await load(date: selected.isEmpty ? "" : selected) } })
            } else {
                HStack(spacing: 0) {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: FpSpacing.x2) {
                            ForEach(dates, id: \.self) { date in
                                Button {
                                    dateRevision &+= 1
                                    guard selected != date else { return }
                                    selected = date
                                    Task { await load(date: date) }
                                } label: {
                                    VStack(spacing: 2) {
                                        Text(dayLabel(date)).fpFont(.micro)
                                        Text(dateLabel(date)).fpFont(.body).fontWeight(.semibold)
                                        Rectangle().fill(FpColor.text).opacity(date == selected ? 1 : 0)
                                            .frame(width: 24, height: 3)
                                    }
                                    .foregroundStyle(date == selected ? FpColor.accent : FpColor.text2)
                                    .monospacedDigit()
                                    .accessibilityAddTraits(date == selected ? .isSelected : [])
                                    .padding(.horizontal, FpSpacing.x2)
                                    .frame(minWidth: 58, minHeight: 56)
                                    .contentShape(Rectangle())
                                }
                                .buttonStyle(FpCardButtonStyle())
                            }
                        }
                        .padding(.horizontal, FpSpacing.x4)
                    }
                    if canReserve, let first = items.first {
                        Button(reservedIds.contains(first.id) ? "取消预约" : "预约") {
                            Task { await toggleReservation(first) }
                        }
                        .buttonStyle(FpSecondaryButtonStyle())
                        .padding(.trailing, FpSpacing.x4)
                        .accessibilityLabel(reservedIds.contains(first.id) ? "取消预约 \(first.title)" : "预约 \(first.title)")
                    }
                }
                DiscoverScroll(topRequest: DiscoverTopRequest(section: sectionRevision, board: dateRevision)) {
                    Group {
                        if loading {
                            DiscoverSkeleton()
                        } else if let error {
                            FpStateView(icon: FpIcons.warning, title: "加载失败", message: error,
                                        actionTitle: "重试", action: { Task { await load(date: selected) } })
                        } else if items.isEmpty {
                            FpStateView(icon: FpIcons.calendar, title: "这一天还没有内容")
                        } else {
                            DiscoverGrid(items: items, reservedIds: reservedIds,
                                         onReserve: canReserve ? { item in Task { await toggleReservation(item) } } : nil,
                                         onLast: {
                                             guard !next.isEmpty, !loadingMore else { return }
                                             Task { await loadMore(date: selected) }
                                         })
                            if loadingMore {
                                FpLoadingView(text: "正在加载更多…")
                            } else if !next.isEmpty {
                                Button("加载更多") { Task { await loadMore(date: selected) } }
                                    .buttonStyle(FpSecondaryButtonStyle())
                                    .padding(.top, FpSpacing.x2)
                            }
                        }
                    }
                    .padding(.top, FpSpacing.x2).padding(.bottom, FpSpacing.x8)
                }
            }
        }
        .task { if dates.isEmpty { await load(date: "") } }
        .task(id: "\(source.record.id)|\(registry.account.loggedIn)|\(registry.account.userId)|\(selected)|\(dateRevision)") {
            await loadReservedIds()
        }
    }

    private func loadReservedIds() async {
        guard canReserve else { reservedIds = []; return }
        let id = source.record.id
        let cloud = source.supports(Cap.auth) && registry.account.loggedIn
        let ids: Set<String>
        if cloud {
            ids = await cloudReservedIds()
        } else {
            ids = Set(((try? await library.reservations(sourceId: id)) ?? []).map(\.itemId))
        }
        guard !Task.isCancelled, source.record.id == id, registry.active?.record.id == id else { return }
        reservedIds = ids
    }

    /// Sweep all reservation pages (bounded) so items past the first 100 are
    /// not shown/treated as unreserved.
    private func cloudReservedIds() async -> Set<String> {
        var ids = Set<String>()
        var cursor = ""
        var visited = Set<String>()
        var pages = 0
        repeat {
            guard let page = try? await source.reservations(cursor: cursor, limit: 100) else { break }
            ids.formUnion(page.items.map(\.id))
            let next = page.next.trimmingCharacters(in: .whitespacesAndNewlines)
            if next.isEmpty || next == cursor || !visited.insert(next).inserted { break }
            cursor = next
            pages += 1
        } while pages < 50
        return ids
    }

    private func toggleReservation(_ item: Item) async {
        guard canReserve, !reservationInFlight.contains(item.id) else { return }
        let cloud = source.supports(Cap.auth) && registry.account.loggedIn
        if cloud == false, source.supports(Cap.auth), !registry.account.loggedIn {
            pendingReservation = item
            toast.show("请先登录后预约")
            auth.require(source) {
                guard let pending = pendingReservation else { return }
                pendingReservation = nil
                Task { await toggleReservation(pending) }
            }
            return
        }
        reservationInFlight.insert(item.id)
        defer { reservationInFlight.remove(item.id) }
        do {
            let sourceId = source.record.id
            let reserved: Bool
            if cloud {
                reserved = await cloudReservedIds().contains(item.id)
            } else {
                reserved = (try? await library.isReserved(sourceId: sourceId, itemId: item.id)) ?? false
            }
            let target = !reserved
            try await source.setReservation(itemId: item.id, reserve: target)
            try? await library.setReservation(sourceId: sourceId, item: item, reserve: target, date: selected)
            reservedIds = target ? reservedIds.union([item.id]) : reservedIds.subtracting([item.id])
            toast.show(target ? "已预约" : "已取消预约")
            await loadReservedIds()
        } catch {
            let sourceError = error as? SourceError
            if sourceError?.needsLogin == true, source.supports(Cap.auth) {
                pendingReservation = item
                auth.require(source) {
                    guard let pending = pendingReservation else { return }
                    pendingReservation = nil
                    Task { await toggleReservation(pending) }
                }
            } else {
                toast.show(sourceError?.message ?? "预约操作失败，请重试")
            }
        }
    }

    private func load(date: String) async {
        loadRevision &+= 1
        let revision = loadRevision
        loading = true
        loadingMore = false
        error = nil
        next = ""
        visitedCursors.removeAll()
        defer { if revision == loadRevision { loading = false } }
        do {
            let result = try await source.calendar(date: date, cursor: "")
            guard revision == loadRevision, !Task.isCancelled else { return }
            if !result.dates.isEmpty { dates = result.dates }
            if selected.isEmpty {
                selected = result.defaultDate.isEmpty
                    ? (result.targetDate.isEmpty ? (dates.first ?? "") : result.targetDate)
                    : result.defaultDate
            }
            let page: CalendarResult
            if date.isEmpty, !selected.isEmpty, result.targetDate != selected {
                let second = try await source.calendar(date: selected, cursor: "")
                guard revision == loadRevision, !Task.isCancelled else { return }
                page = second
                if dates.isEmpty { dates = second.dates }
            } else {
                page = result
            }
            var seen = Set<String>()
            items = page.items.filter { !$0.id.isEmpty && seen.insert($0.id).inserted }
            let cursor = page.next.trimmingCharacters(in: .whitespacesAndNewlines)
            next = cursor.isEmpty ? "" : cursor
        } catch {
            guard revision == loadRevision, !Task.isCancelled else { return }
            self.error = (error as? SourceError)?.message ?? "日历加载失败"
        }
    }

    private func loadMore(date: String) async {
        guard !loading, !loadingMore, !next.isEmpty else { return }
        let revision = loadRevision
        let cursor = next
        loadingMore = true
        defer { if revision == loadRevision { loadingMore = false } }
        do {
            let result = try await source.calendar(date: date, cursor: cursor)
            guard revision == loadRevision, !Task.isCancelled else { return }
            visitedCursors.insert(cursor)
            var seen = Set(items.map(\.id))
            items.append(contentsOf: result.items.filter {
                !$0.id.isEmpty && seen.insert($0.id).inserted
            })
            let nextCursor = result.next.trimmingCharacters(in: .whitespacesAndNewlines)
            next = nextCursor.isEmpty || nextCursor == cursor || visitedCursors.contains(nextCursor)
                ? "" : nextCursor
            error = nil
        } catch {
            guard revision == loadRevision, !Task.isCancelled else { return }
            toast.show((error as? SourceError)?.message ?? "日历加载更多失败")
        }
    }

    private func parseDate(_ value: String) -> Date? {
        FpDateFormats.day.date(from: value) ?? FpDateFormats.compactDay.date(from: value)
    }

    private func dayLabel(_ value: String) -> String {
        guard let date = parseDate(value) else { return "" }
        let calendar = Calendar.current
        if calendar.isDateInToday(date) { return "今天" }
        if calendar.isDateInTomorrow(date) { return "明天" }
        return FpDateFormats.weekday.string(from: date)
    }

    private func dateLabel(_ value: String) -> String {
        guard let date = parseDate(value) else { return value }
        return FpDateFormats.dotDay.string(from: date)
    }
}

struct CategoryView: View {
    let initialTag: String
    @EnvironmentObject private var registry: SourceRegistry
    @Environment(\.dismiss) private var dismiss
    @State private var groups: [FilterGroup] = []
    @State private var selection: [String: Set<String>] = [:]
    @State private var items: [Item] = []
    @State private var loading = true
    @State private var loadingMore = false
    @State private var error: String?
    @State private var metaError: String?
    @State private var metaLoading = false
    @State private var metaRevision: UInt64 = 0
    @State private var loadedMetaKey = ""
    @State private var metaTask: Task<Void, Never>?
    @State private var metaTaskKey = ""
    @State private var next = ""
    @State private var showFilters = false
    @State private var loadRevision: UInt64 = 0
    @State private var visitedCursors = Set<String>()

    init(tag: String) {
        initialTag = tag
    }

    private var source: (any SourceAdapter)? { registry.active }

    var body: some View {
        if source?.supportsGenericCategoryBrowse != true {
            FpStateView(icon: FpIcons.category, title: "当前源没有分类",
                        actionTitle: "返回", action: { dismiss() })
        } else {
        VStack(spacing: 0) {
            FpTopBar(title: "分类", subtitle: source?.record.name ?? "", onBack: { dismiss() }) {
                if !groups.isEmpty {
                    Button {
                        showFilters = true
                    } label: {
                        HStack(spacing: 4) {
                            Image(systemName: FpIcons.filter).accessibilityHidden(true)
                            Text("筛选").fpFont(.body)
                        }
                        .foregroundStyle(FpColor.text2)
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(FpCardButtonStyle())
                    .accessibilityLabel("筛选")
                }
            }
            activeChips
            if let metaError {
                FpInlineError(message: metaError) {
                    Task {
                        await ensureMeta(force: true)
                        await load(reset: true)
                    }
                }
            }
            if metaLoading && !groups.isEmpty {
                HStack(spacing: FpSpacing.x2) {
                    ProgressView().controlSize(.mini)
                    Text("正在更新筛选项…").fpFont(.micro).foregroundStyle(FpColor.text3)
                    Spacer()
                }
                .padding(.horizontal, FpSpacing.x4)
            }
            content
        }
        .background(FpCanvas())
        .toolbar(.hidden, for: .navigationBar)
        .task {
            await applySelection()
        }
        .onChange(of: initialTag) { _ in
            selection = [:]
            loadedMetaKey = ""
            metaTask?.cancel()
            metaTask = nil
            Task {
                await ensureMeta(force: true)
                await load(reset: true)
            }
        }
        .sheet(isPresented: $showFilters) {
            CategoryFilterSheet(groups: groups, selection: $selection,
                                metaLoading: metaLoading,
                                onSelectionChanged: { draft in
                                    guard metaKey(for: draft) != loadedMetaKey else { return }
                                    Task { await ensureMeta(selectionOverride: draft) }
                                }, onApply: {
                                    Task { await applySelection() }
                                })
            .presentationDetents([.medium, .large])
        }
        }
    }

    private var activeChips: some View {
        Group {
            let active = groups.flatMap { group in
                let selected = selection[group.key] ?? []
                return group.options.filter { !$0.id.isEmpty && selected.contains($0.id) }
                    .map { (group, $0) }
            }
            if !active.isEmpty {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: FpSpacing.x2) {
                        ForEach(Array(active.enumerated()), id: \.offset) { _, pair in
                            Button {
                                var current = selection[pair.0.key] ?? []
                                current.remove(pair.1.id)
                                if current.isEmpty { selection.removeValue(forKey: pair.0.key) }
                                else { selection[pair.0.key] = current }
                                selection = CategoryFilterQuery.reconcile(groups: groups, selection: selection)
                                Task { await applySelection() }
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
                        Button("清空") {
                            clearFilters()
                        }
                        .buttonStyle(FpGhostButtonStyle())
                    }
                    .padding(.horizontal, FpSpacing.x4)
                }
                .padding(.vertical, FpSpacing.x1)
            }
        }
    }

    @ViewBuilder
    private var content: some View {
        if loading {
            ScrollView {
                DiscoverSkeleton(count: 9)
                    .padding(.top, FpSpacing.x2)
                    .padding(.bottom, FpSpacing.x8)
            }
            .accessibilityLabel("正在加载分类")
        } else if let error, items.isEmpty {
            FpStateView(icon: FpIcons.warning, title: "分类暂不可用", message: error,
                        actionTitle: "重试", action: { Task { await load(reset: true) } })
        } else if items.isEmpty {
            FpStateView(
                icon: FpIcons.category,
                title: "这个分类还没有内容",
                message: "当前筛选组合可能过窄，减少一个条件再试试。",
                actionTitle: "清空筛选",
                action: { clearFilters() }
            )
        } else {
            ScrollView {
                DiscoverGrid(items: items) {
                    if !next.isEmpty && !loadingMore { Task { await load(reset: false) } }
                }
                if let error { FpInlineError(message: error) { Task { await load(reset: false) } } }
                if loadingMore { FpLoadingView(text: "加载更多…") }
            }
            .padding(.bottom, FpSpacing.x8)
        }
    }

    private var metaRequestKey: String { metaKey(for: selection) }

    private func metaKey(for selection: [String: Set<String>]) -> String {
        let genre = CategoryFilterQuery.joinedValue(of: "genre", groups: groups, selection: selection)
        let contentType = CategoryFilterQuery.joinedValue(of: "content_type", groups: groups, selection: selection)
        return "\(initialTag)|\(genre)|\(contentType)"
    }

    private func categoryParams() -> [String: String] {
        CategoryFilterQuery.params(groups: groups, selection: selection, tag: initialTag)
    }

    private func metaParams() -> [String: String] {
        CategoryFilterQuery.metaParams(groups: groups, selection: selection, tag: initialTag)
    }

    private func clearFilters() {
        selection = [:]
        Task { await applySelection() }
    }

    private func applySelection() async {
        await ensureMeta()
        guard !Task.isCancelled else { return }
        await load(reset: true)
    }

    private func ensureMeta(force: Bool = false,
                            selectionOverride: [String: Set<String>]? = nil) async {
        guard let source, source.supportsGenericCategoryBrowse else { return }
        let draft = selectionOverride ?? selection
        let key = metaKey(for: draft)
        if !force && key == loadedMetaKey { return }
        if !force, let pending = metaTask, metaTaskKey == key {
            await pending.value
            return
        }
        metaTask?.cancel()
        let tag = initialTag
        let params = CategoryFilterQuery.metaParams(groups: groups, selection: draft, tag: tag)
        metaTaskKey = key
        let reconcileCurrent = selectionOverride == nil
        let task = Task { @MainActor in
            await loadMeta(source: source, tag: tag, params: params, key: key,
                           reconcileCurrent: reconcileCurrent)
        }
        metaTask = task
        await task.value
        if metaTaskKey == key { metaTask = nil }
    }

    private func loadMeta(source: any SourceAdapter, tag: String, params: [String: String], key: String,
                          reconcileCurrent: Bool = true) async {
        metaRevision &+= 1
        let revision = metaRevision
        metaLoading = true
        defer { if revision == metaRevision { metaLoading = false } }
        do {
            let result = try await source.categoryMeta(tag: tag, params: params)
            guard !Task.isCancelled, revision == metaRevision else { return }
            groups = result
            loadedMetaKey = key
            if reconcileCurrent {
                let reconciled = CategoryFilterQuery.reconcile(groups: result, selection: selection)
                if reconciled != selection { selection = reconciled }
            }
            metaError = nil
        } catch let error as SourceError where error.kind == .unsupported {
            guard !Task.isCancelled, revision == metaRevision else { return }
            groups = []
            loadedMetaKey = key
            metaError = nil
        } catch {
            guard !Task.isCancelled, revision == metaRevision else { return }
            metaError = (error as? SourceError)?.message ?? "筛选加载失败"
        }
    }

    private func load(reset: Bool) async {
        guard let source, source.supportsGenericCategoryBrowse else {
            loading = false
            return
        }
        guard reset || (!loading && !loadingMore && !next.isEmpty) else { return }
        loadRevision &+= 1
        let revision = loadRevision
        let cursor = reset ? "" : next
        if reset {
            loading = true
            loadingMore = false
            error = nil
            items = []
            next = ""
            visitedCursors.removeAll()
        } else {
            loadingMore = true
        }
        defer { if revision == loadRevision { loading = false; loadingMore = false } }
        do {
            let page = try await source.category(params: categoryParams(), cursor: cursor, limit: 30)
            guard revision == loadRevision, !Task.isCancelled else { return }
            if reset {
                var seen = Set<String>()
                items = page.items.filter { !$0.id.isEmpty && seen.insert($0.id).inserted }
            } else {
                var seen = Set(items.map(\.id))
                for item in page.items where !item.id.isEmpty && !seen.contains(item.id) {
                    items.append(item); seen.insert(item.id)
                }
            }
            visitedCursors.insert(cursor)
            let nextCursor = page.next.trimmingCharacters(in: .whitespacesAndNewlines)
            next = nextCursor.isEmpty || nextCursor == cursor || visitedCursors.contains(nextCursor) ? "" : nextCursor
            error = nil
        } catch {
            guard revision == loadRevision, !Task.isCancelled else { return }
            self.error = (error as? SourceError)?.message ?? "加载失败"
        }
    }
}

struct CategoryFilterSheet: View {
    let groups: [FilterGroup]
    @Binding var selection: [String: Set<String>]
    var metaLoading: Bool = false
    var onSelectionChanged: (([String: Set<String>]) -> Void)? = nil
    let onApply: () -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var draft: [String: Set<String>]

    init(groups: [FilterGroup], selection: Binding<[String: Set<String>]>,
         metaLoading: Bool = false, onSelectionChanged: (([String: Set<String>]) -> Void)? = nil,
         onApply: @escaping () -> Void) {
        self.groups = groups
        self._selection = selection
        self.metaLoading = metaLoading
        self.onSelectionChanged = onSelectionChanged
        self.onApply = onApply
        self._draft = State(initialValue: selection.wrappedValue)
    }

    var body: some View {
        VStack(spacing: 0) {
            FpSheetHeader(title: "筛选", onClose: { dismiss() })
            if metaLoading {
                HStack(spacing: FpSpacing.x2) {
                    ProgressView().controlSize(.mini)
                    Text("正在更新筛选项…").fpFont(.micro).foregroundStyle(FpColor.text3)
                    Spacer()
                }
                .padding(.horizontal, FpSpacing.x4)
                .padding(.top, FpSpacing.x2)
            }
            ScrollView {
                VStack(alignment: .leading, spacing: FpSpacing.x4) {
                    ForEach(groups) { group in
                        VStack(alignment: .leading, spacing: FpSpacing.x2) {
                            Text(group.title).fpFont(.title).foregroundStyle(FpColor.text)
                            let options = group.visibleOptions(in: draft)
                            LazyVGrid(columns: [GridItem(.adaptive(minimum: 80), spacing: FpSpacing.x2)],
                                      alignment: .leading, spacing: FpSpacing.x2) {
                                ForEach(options) { option in
                                    FpChip(text: option.label,
                                           selected: !option.id.isEmpty && draft[group.key]?.contains(option.id) == true) {
                                        var current = draft[group.key] ?? []
                                        if option.id.isEmpty {
                                            draft.removeValue(forKey: group.key)
                                        } else if group.multi {
                                            if current.contains(option.id) { current.remove(option.id) }
                                            else { current.insert(option.id) }
                                            if current.isEmpty { draft.removeValue(forKey: group.key) }
                                            else { draft[group.key] = current }
                                        } else {
                                            if current.contains(option.id) { draft.removeValue(forKey: group.key) }
                                            else { draft[group.key] = [option.id] }
                                        }
                                        draft = CategoryFilterQuery.reconcile(groups: groups, selection: draft)
                                        onSelectionChanged?(draft)
                                    }
                                }
                            }
                        }
                        .padding(.horizontal, FpSpacing.x4)
                    }
                    if groups.isEmpty {
                        Text(metaLoading ? "正在加载筛选项…" : "这个分类没有筛选项。")
                            .fpFont(.body)
                            .foregroundStyle(FpColor.text3)
                            .padding(.horizontal, FpSpacing.x4)
                    }
                }
                .padding(.vertical, FpSpacing.x3)
            }
            HStack {
                Button("清空") {
                    draft = [:]
                }
                .buttonStyle(FpSecondaryButtonStyle(compact: true))
                Spacer()
                Button("完成") {
                    selection = CategoryFilterQuery.reconcile(groups: groups, selection: draft)
                    dismiss()
                    onApply()
                }
                .buttonStyle(FpPrimaryButtonStyle(compact: true))
            }
            .padding(FpSpacing.x4)
        }
        .background(FpCanvas())
    }
}

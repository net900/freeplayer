import SwiftUI

@MainActor
final class PersonViewModel: ObservableObject {
    let source: any SourceAdapter
    let userId: String
    let displayName: String

    @Published private(set) var profile: PersonProfile?
    @Published private(set) var works: [Item] = []
    @Published private(set) var loadingProfile = true
    @Published private(set) var loadingWorks = true
    @Published private(set) var loadingMore = false
    @Published private(set) var profileError: String?
    @Published private(set) var worksError: String?

    private var nextCursor = ""
    private var visited = Set<String>()
    private var profileToken = UUID()
    private var worksToken = UUID()

    init(source: any SourceAdapter, userId: String, displayName: String = "") {
        self.source = source
        self.userId = userId
        self.displayName = displayName.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    var usesSearchFallback: Bool {
        !displayName.isEmpty && source.supports(Cap.search)
            && (!source.supports(Cap.personWorks) || userId.isEmpty)
    }

    var canLoadMore: Bool {
        (source.supports(Cap.personWorks) || usesSearchFallback)
            && !nextCursor.isEmpty && !loadingWorks && !loadingMore
    }

    func load(force: Bool = true) async {
        profileToken = UUID()
        let pToken = profileToken
        loadingProfile = true
        profileError = nil
        if force { profile = nil }
        if source.supports(Cap.person), !userId.isEmpty {
            do {
                let value = try await source.person(userId: userId)
                guard pToken == profileToken, !Task.isCancelled else { return }
                profile = value
            } catch {
                guard pToken == profileToken, !Task.isCancelled else { return }
                if !Task.isCancelled {
                    profileError = (error as? SourceError)?.message ?? "用户资料加载失败"
                }
            }
        }
        if pToken == profileToken { loadingProfile = false }
        await loadWorks(reset: true)
    }

    func loadWorks(reset: Bool) async {
        guard source.supports(Cap.personWorks) || usesSearchFallback else {
            loadingWorks = false
            return
        }
        if reset {
            worksToken = UUID()
            loadingWorks = true
            loadingMore = false
            worksError = nil
            works = []
            nextCursor = ""
            visited = []
        } else {
            guard !nextCursor.isEmpty, !loadingMore else { return }
            loadingMore = true
            worksError = nil
        }
        let token = worksToken
        let cursor = reset ? "" : nextCursor
        do {
            let page: ItemPage
            if source.supports(Cap.personWorks), !userId.isEmpty {
                page = try await source.personWorks(userId: userId, cursor: cursor, limit: 20)
            } else if source.supports(Cap.searchFilter) {
                page = try await source.searchFiltered(q: displayName, cursor: cursor, limit: 20, filter: "")
            } else {
                page = try await source.search(q: displayName, cursor: cursor, limit: 20, tabType: 0)
            }
            guard token == worksToken, !Task.isCancelled else { return }
            let incoming = page.items.filter { !$0.id.isEmpty }
            if reset {
                var seen = Set<String>()
                works = incoming.filter { seen.insert($0.id).inserted }
            } else {
                var seen = Set(works.map(\.id))
                works.append(contentsOf: incoming.filter { seen.insert($0.id).inserted })
            }
            visited.insert(cursor)
            let next = page.next.trimmingCharacters(in: .whitespacesAndNewlines)
            nextCursor = next.isEmpty || next == cursor || visited.contains(next) ? "" : next
        } catch {
            guard token == worksToken, !Task.isCancelled else { return }
            worksError = (error as? SourceError)?.message ?? "作品加载失败"
        }
        if token == worksToken {
            loadingWorks = false
            loadingMore = false
        }
    }
}

struct PersonView: View {
    let source: any SourceAdapter
    let userId: String
    let initialName: String

    @EnvironmentObject private var navigation: NavigationCoordinator
    @EnvironmentObject private var player: PlayerCoordinator
    @Environment(\.dismiss) private var dismiss
    @StateObject private var vm: PersonViewModel

    init(source: any SourceAdapter, userId: String, initialName: String) {
        self.source = source
        self.userId = userId
        self.initialName = initialName
        _vm = StateObject(wrappedValue: PersonViewModel(source: source, userId: userId, displayName: initialName))
    }

    private var title: String {
        let name = vm.profile?.name ?? ""
        return name.isEmpty ? (initialName.isEmpty ? "用户主页" : initialName) : name
    }

    @Environment(\.fpDisplay) private var display

    private var columns: [GridItem] {
        fpPosterGridColumns(landscape: display.landscape())
    }

    var body: some View {
        VStack(spacing: 0) {
            FpTopBar(title: title, subtitle: source.record.name, onBack: { dismiss() }) {
                FpIconButton(icon: FpIcons.retry, label: "刷新") {
                    Task { await vm.load() }
                }
            }
            ScrollView {
                LazyVStack(alignment: .leading, spacing: FpSpacing.x4) {
                    profileCard
                    worksSection
                }
                .padding(.top, FpSpacing.x2)
                .padding(.bottom, FpSpacing.x8)
            }
            .scrollBounceBehavior(.basedOnSize)
        }
        .background(FpCanvas())
        .toolbar(.hidden, for: .navigationBar)
        .task(id: userId) { await vm.load() }
    }

    @ViewBuilder
    private var profileCard: some View {
        if vm.loadingProfile && vm.profile == nil {
            HStack(spacing: FpSpacing.x3) {
                FpSkeleton(height: 72).frame(width: 72).clipShape(Circle())
                VStack(alignment: .leading, spacing: 8) {
                    FpSkeleton(height: 18).frame(width: 140)
                    FpSkeleton(height: 12).frame(width: 220)
                }
            }
            .padding(.horizontal, FpSpacing.x4)
        } else if let error = vm.profileError, vm.profile == nil {
            FpInlineError(message: error) { Task { await vm.load() } }
                .padding(.horizontal, FpSpacing.x4)
        } else if let profile = vm.profile {
            VStack(alignment: .leading, spacing: FpSpacing.x3) {
                HStack(alignment: .center, spacing: FpSpacing.x3) {
                    FpFillImage(url: profile.avatar, fallbackTitle: profile.name)
                        .frame(width: 72, height: 72)
                        .clipShape(Circle())
                        .overlay { Circle().strokeBorder(FpColor.divider, lineWidth: 1) }
                    VStack(alignment: .leading, spacing: 5) {
                        Text(profile.name.isEmpty ? title : profile.name)
                            .fpFont(.title).fontWeight(.semibold)
                            .foregroundStyle(FpColor.text).lineLimit(2)
                        if profile.followers > 0 || profile.likes > 0 {
                            HStack(spacing: FpSpacing.x3) {
                                if profile.followers > 0 {
                                    Text("粉丝 \(Self.compact(profile.followers))")
                                }
                                if profile.likes > 0 {
                                    Text("获赞 \(Self.compact(profile.likes))")
                                }
                            }
                            .fpFont(.micro).foregroundStyle(FpColor.text3)
                        }
                    }
                    Spacer(minLength: 0)
                }
                if !profile.description.isEmpty {
                    Text(profile.description)
                        .fpFont(.body).foregroundStyle(FpColor.text2)
                        .fixedSize(horizontal: false, vertical: true)
                }
                if !profile.tags.isEmpty { chipRow(profile.tags) }
                if !profile.labels.isEmpty { chipRow(profile.labels) }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .fpSurfaceCard(padding: 16)
            .padding(.horizontal, FpSpacing.x4)
        }
    }

    private func chipRow(_ words: [String]) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 6) {
                ForEach(Array(words.enumerated()), id: \.offset) { _, word in
                    Text(word)
                        .fpFont(.micro)
                        .foregroundStyle(FpColor.text2)
                        .padding(.horizontal, 10)
                        .frame(minHeight: 26)
                        .background(FpColor.surfaceRaised, in: Capsule())
                }
            }
        }
    }

    @ViewBuilder
    private var worksSection: some View {
        if source.supports(Cap.personWorks) || vm.usesSearchFallback {
            VStack(alignment: .leading, spacing: FpSpacing.x3) {
                FpSectionHeader(title: "作品")
                if vm.loadingWorks && vm.works.isEmpty {
                    FpLoadingView(text: "正在加载作品…")
                } else if let error = vm.worksError, vm.works.isEmpty {
                    FpInlineError(message: error) { Task { await vm.loadWorks(reset: true) } }
                        .padding(.horizontal, FpSpacing.x4)
                } else if vm.works.isEmpty {
                    FpStateView(icon: FpIcons.empty, title: "暂无作品")
                } else {
                    LazyVGrid(columns: columns, spacing: FpSpacing.x4) {
                        ForEach(vm.works) { item in
                            FpPosterCard(item: item, width: nil,
                                         previewEnabled: source.uiManifest.display.hoverPreview,
                                         previewMuted: source.uiManifest.display.previewMuted) { open(item) }
                        }
                    }
                    .padding(.horizontal, FpSpacing.x4)
                    if let error = vm.worksError {
                        FpInlineError(message: error) { Task { await vm.loadWorks(reset: false) } }
                            .padding(.horizontal, FpSpacing.x4)
                    } else if vm.loadingMore {
                        FpLoadingView(text: "加载更多…")
                    } else if vm.canLoadMore {
                        Color.clear.frame(height: 1)
                            .onAppear { Task { await vm.loadWorks(reset: false) } }
                    }
                }
            }
        }
    }

    private func open(_ item: Item) {
        if source.supports(Cap.detail) {
            navigation.openDetail(item)
        } else if source.supports(Cap.play) {
            player.open(PlaybackRequest(
                sourceId: source.record.id, itemId: item.id, title: item.title,
                cover: item.cover, episodeId: item.extraString("vid"),
                contentType: item.extraString("content_type")
            ))
        }
    }

    private static func compact(_ value: Int64) -> String {
        if value >= 100_000_000 { return String(format: "%.1f亿", Double(value) / 100_000_000) }
        if value >= 10_000 { return String(format: "%.1f万", Double(value) / 10_000) }
        return "\(value)"
    }
}

import SwiftUI
import UIKit

@MainActor
final class CommentsViewModel: ObservableObject {
    @Published private(set) var comments: [Comment] = []
    @Published private(set) var loading = true
    @Published private(set) var loadingMore = false
    @Published private(set) var error: String?
    @Published private(set) var total = 0
    @Published private(set) var reviewScore = ""
    @Published private(set) var reviewScoreCount: Int64 = 0
    @Published private(set) var sending = false
    @Published var draft = ""
    @Published var replyTo: Comment?
    @Published private(set) var requiresLogin = false
    @Published var actionNeedsLogin = false
    private var visitedCursors = Set<String>()
    private var actingComments = Set<String>()
    private var loadRevision = 0

    let source: any SourceAdapter
    let item: Item
    @Published private(set) var kind: String
    let episodeId: String
    private var next = ""
    private var toast: ToastCenter?

    init(source: any SourceAdapter, item: Item, kind: String = "comment", episodeId: String = "") {
        self.source = source
        self.item = item
        self.kind = kind == "review" ? "review" : "comment"
        self.episodeId = episodeId.isEmpty ? item.extraString("vid") : episodeId
    }

    var canLoadMore: Bool { !next.isEmpty }

    func switchKind(_ nextKind: String) async {
        let normalized = nextKind == "review" ? "review" : "comment"
        guard normalized != kind else { return }
        kind = normalized
        replyTo = nil
        next = ""
        comments = []
        total = 0
        reviewScore = ""
        reviewScoreCount = 0
        error = nil
        requiresLogin = false
        loading = true
        await load(reset: true)
    }

    func configure(toast: ToastCenter) {
        self.toast = toast
    }

    var loadMoreKey: String { next }

    func load(reset: Bool = true) async {
        if !reset { guard !loading, !loadingMore, !next.isEmpty else { return } }
        loadRevision &+= 1
        let revision = loadRevision
        if reset {
            loading = comments.isEmpty
            loadingMore = false
        } else {
            loadingMore = true
            loading = false
        }
        defer {
            if revision == loadRevision { loading = false; loadingMore = false }
        }
        let cursor = reset ? "" : next
        do {
            let page = try await source.comments(
                itemId: item.id, episodeId: episodeId, kind: kind,
                cursor: cursor, limit: 20
            )
            try Task.checkCancellation()
            guard revision == loadRevision else { return }
            if reset { visitedCursors.removeAll() }
            visitedCursors.insert(cursor)
            let incoming = page.items.filter { !$0.id.isEmpty }
            if reset {
                var seen = Set<String>()
                comments = incoming.filter { seen.insert($0.id).inserted }
            } else {
                var seen = Set(comments.map(\.id))
                for comment in incoming where seen.insert(comment.id).inserted {
                    comments.append(comment)
                }
            }
            next = page.next.isEmpty || page.next == cursor || visitedCursors.contains(page.next) ? "" : page.next
            total = max(page.total, comments.count)
            if kind == "review", !page.score.isEmpty {
                reviewScore = page.score
                reviewScoreCount = page.scoreCount
            }
            error = nil
            requiresLogin = false
        } catch {
            guard !Task.isCancelled, revision == loadRevision else { return }
            let failure = error as? SourceError
            self.error = failure?.message ?? "评论加载失败"
            requiresLogin = failure?.code == 401 || failure?.code == 40100
                || failure?.code == 403 || failure?.needsLogin == true
        }
    }

    func loadMore() async {
        guard !loading, !loadingMore, !next.isEmpty else { return }
        await load(reset: false)
    }

    func send() async -> Bool {
        let text = draft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, !sending else { return false }
        sending = true
        defer { sending = false }
        do {
            if let reply = replyTo {
                _ = try await source.replyComment(
                    itemId: item.id, commentId: reply.id, episodeId: episodeId,
                    kind: kind, text: text
                )
                if let index = comments.firstIndex(where: { $0.id == reply.id }) {
                    let current = comments[index]
                    comments[index] = Comment(
                        id: current.id, text: current.text, userName: current.userName,
                        avatar: current.avatar, createdAt: current.createdAt,
                        likeCount: current.likeCount, replyCount: current.replyCount + 1,
                        liked: current.liked, isMine: current.isMine, images: current.images
                    )
                }
                toast?.show("已回复")
            } else {
                _ = try await source.addComment(
                    itemId: item.id, episodeId: episodeId, kind: kind,
                    text: text, offsetSec: 0
                )
                await load()
                toast?.show("已发表")
            }
            draft = ""
            replyTo = nil
            return true
        } catch {
            let failure = error as? SourceError
            if failure?.needsLogin == true { actionNeedsLogin = true }
            toast?.show(failure?.message ?? "发送失败")
            return false
        }
    }

    func toggleLike(_ comment: Comment) async {
        guard source.supports(Cap.commentsLike) else { return }
        guard let index = comments.firstIndex(where: { $0.id == comment.id }),
              actingComments.insert(comment.id).inserted else { return }
        defer { actingComments.remove(comment.id) }
        let target = !comment.liked
        comments[index] = comment.copy(liked: target,
                                       likeCount: max(0, comment.likeCount + (target ? 1 : -1)))
        do {
            try await source.likeComment(
                commentId: comment.id, liked: target, kind: kind,
                itemId: item.id, episodeId: episodeId
            )
        } catch {
            if let index = comments.firstIndex(where: { $0.id == comment.id }) { comments[index] = comment }
            let failure = error as? SourceError
            if failure?.needsLogin == true { actionNeedsLogin = true }
            toast?.show(failure?.message ?? "操作失败")
        }
    }

    func delete(_ comment: Comment) async {
        guard source.supports(Cap.commentsDelete) else { return }
        do {
            try await source.deleteComment(commentId: comment.id, kind: kind)
            comments.removeAll { $0.id == comment.id }
            total = max(0, total - 1)
            toast?.show("已删除")
        } catch {
            toast?.show((error as? SourceError)?.message ?? "删除失败")
        }
    }

    func report(_ comment: Comment) async {
        guard source.supports(Cap.report), !comment.id.isEmpty else { return }
        do {
            try await source.reportComment(commentId: comment.id, kind: kind,
                                           reasonId: "1", reason: "违规内容")
            toast?.show("已提交举报")
        } catch {
            let failure = error as? SourceError
            if failure?.needsLogin == true { actionNeedsLogin = true }
            toast?.show(failure?.message ?? "举报失败")
        }
    }
}

struct CommentsSheet: View {
    let source: any SourceAdapter
    let item: Item
    var kind: String = "comment"
    var episodeId: String = ""
    let onClose: (() -> Void)?

    @EnvironmentObject private var toast: ToastCenter
    @EnvironmentObject private var registry: SourceRegistry
    @Environment(\.dismiss) private var dismiss
    @StateObject private var vm: CommentsViewModel
    @State private var deleteTarget: Comment?
    @State private var showDeleteConfirm = false
    @State private var reportTarget: Comment?
    @State private var showEmoticons = false
    @State private var threadTarget: Comment?
    @State private var showLogin = false
    @State private var acceptedLogin = false
    @State private var afterLogin: (() -> Void)?
    @FocusState private var inputFocused: Bool

    init(source: any SourceAdapter, item: Item, kind: String = "comment", episodeId: String = "",
         onClose: (() -> Void)? = nil) {
        self.onClose = onClose
        self.source = source
        self.item = item
        self.kind = kind
        self.episodeId = episodeId
        _vm = StateObject(wrappedValue: CommentsViewModel(
            source: source, item: item, kind: kind, episodeId: episodeId
        ))
    }

    var body: some View {
        VStack(spacing: 0) {
            FpSheetHeader(
                title: vm.kind == "review" ? "剧评" : (vm.episodeId.isEmpty ? "评论" : "本集评论"),
                subtitle: vm.total > 0 ? "共 \(vm.total) 条" : "",
                onClose: onClose ?? { dismiss() }
            )
            if !vm.episodeId.isEmpty {
                commentKindTabs
            }
            if vm.kind == "review", !vm.reviewScore.isEmpty {
                let scoreText = vm.reviewScoreCount > 0
                    ? "评分 \(vm.reviewScore) · \(vm.reviewScoreCount) 人评分"
                    : "评分 \(vm.reviewScore)"
                Text(scoreText)
                    .fpFont(.body).fontWeight(.semibold).foregroundStyle(FpColor.accent)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, FpSpacing.x4)
                    .padding(.top, FpSpacing.x1)
            }
            content
            if source.supports(Cap.comments) { inputBar }
        }
        .background(onClose == nil ? FpColor.bg : Color.clear)
        .task {
            vm.configure(toast: toast)
            await EmojiStore.shared.ensure(source: source)
            await vm.load()
        }
        .sheet(isPresented: $showLogin, onDismiss: {
            let pending = afterLogin
            let accepted = acceptedLogin
            afterLogin = nil
            acceptedLogin = false
            if accepted { pending?() }
        }) {
            LoginSheet(source: source, onSuccess: { acceptedLogin = true; showLogin = false },
                       onCancel: { showLogin = false })
                .environmentObject(registry).environmentObject(toast)
                .presentationDetents([.large])
        }
        .sheet(item: $threadTarget) { comment in
            ReplyThreadSheet(source: source, item: item, comment: comment, kind: vm.kind, episodeId: vm.episodeId)
                .environmentObject(toast)
                .environmentObject(registry)
                .presentationDetents([.medium, .large])
        }
        .onChange(of: vm.actionNeedsLogin) { needs in
            guard needs else { return }
            vm.actionNeedsLogin = false
            inputFocused = false
            showLogin = true
        }
        .sheet(isPresented: $showEmoticons) {
            EmoticonPickerSheet(source: source) { token in
                vm.draft += token
                if vm.draft.count > 300 { vm.draft = String(vm.draft.prefix(300)) }
            }
            .environmentObject(toast)
            .presentationDetents([.medium, .large])
        }
        .confirmationDialog("举报这条评论？", isPresented: Binding(
            get: { reportTarget != nil },
            set: { if !$0 { reportTarget = nil } }
        )) {
            Button("举报违规内容", role: .destructive) {
                let target = reportTarget
                reportTarget = nil
                if let target { gated { Task { await vm.report(target) } } }
            }
            Button("取消", role: .cancel) { reportTarget = nil }
        } message: {
            Text("举报会提交给内容源审核，恶意举报可能被上游拒绝。")
        }
        .confirmationDialog("删除这条评论？", isPresented: $showDeleteConfirm) {
            Button("删除", role: .destructive) {
                if let target = deleteTarget {
                    Task { await vm.delete(target) }
                }
            }
            Button("取消", role: .cancel) {}
        } message: {
            Text("删除后无法恢复。")
        }
    }

    private var commentNoun: String { vm.kind == "review" ? "剧评" : "评论" }

    private var commentKindTabs: some View {
        HStack(spacing: FpSpacing.x2) {
            commentKindTab(title: "本集评论", selected: vm.kind != "review") {
                Task { await vm.switchKind("comment") }
            }
            commentKindTab(title: "剧评", selected: vm.kind == "review") {
                Task { await vm.switchKind("review") }
            }
            Spacer()
        }
        .padding(.horizontal, FpSpacing.x4)
        .padding(.top, FpSpacing.x1)
    }

    private func commentKindTab(title: String, selected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack(spacing: 4) {
                Text(title)
                    .fpFont(.body).fontWeight(selected ? .semibold : .regular)
                    .foregroundStyle(selected ? FpColor.accent : FpColor.text2)
                Capsule()
                    .fill(selected ? FpColor.accent : Color.clear)
                    .frame(width: 18, height: 2.5)
            }
            .padding(.horizontal, FpSpacing.x3)
            .frame(minHeight: 44)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    @ViewBuilder
    private var content: some View {
        if vm.loading {
            FpLoadingView(text: "正在加载…")
                .frame(maxHeight: .infinity)
        } else if let error = vm.error, vm.comments.isEmpty {
            FpStateView(
                icon: FpIcons.warning,
                title: "评论加载失败",
                message: error,
                actionTitle: vm.requiresLogin && source.supports(Cap.auth) && !registry.account.loggedIn ? "登录" : "重试",
                action: {
                    if vm.requiresLogin && source.supports(Cap.auth) && !registry.account.loggedIn {
                        requireLogin { Task { await vm.load() } }
                    } else { Task { await vm.load() } }
                }
            )
            .frame(maxHeight: .infinity)
        } else if vm.comments.isEmpty {
            FpStateView(
                icon: FpIcons.comment,
                title: "还没有\(commentNoun)",
                message: "来写第一条\(commentNoun)吧。"
            )
            .frame(maxHeight: .infinity)
        } else {
            ScrollView {
                LazyVStack(spacing: 0) {
                    ForEach(vm.comments) { comment in
                        CommentRowView(
                            comment: comment,
                            sourceId: source.record.id,
                            onLike: source.supports(Cap.commentsLike) && !comment.id.isEmpty ? {
                                gated { Task { await vm.toggleLike(comment) } }
                            } : nil,
                            onDelete: comment.isMine && source.supports(Cap.commentsDelete) && !comment.id.isEmpty ? {
                                deleteTarget = comment
                                showDeleteConfirm = true
                            } : nil,
                            onReply: source.supports(Cap.commentsReply) && !comment.id.isEmpty ? {
                                vm.replyTo = comment
                                inputFocused = true
                            } : nil,
                            onOpenThread: comment.replyCount > 0 && source.supports(Cap.commentsReply) ? {
                                threadTarget = comment
                            } : nil,
                            onReport: !comment.isMine && source.supports(Cap.report) && !comment.id.isEmpty ? {
                                reportTarget = comment
                            } : nil
                        )
                        .padding(.horizontal, FpSpacing.x4)
                    }
                    if let error = vm.error {
                        FpInlineError(message: error) { Task { await vm.load(reset: !vm.canLoadMore) } }
                    } else if vm.canLoadMore {
                        if vm.loadingMore {
                            FpLoadingView(text: "加载更多…")
                        } else {
                            Color.clear.frame(height: 1).id(vm.loadMoreKey)
                                .onAppear { Task { await vm.loadMore() } }
                        }
                    }
                }
                .padding(.bottom, FpSpacing.x4)
                .scrollBounceBehavior(.basedOnSize)
            }
            .scrollDismissesKeyboard(.interactively)
        }
    }

    private func gated(_ action: @escaping () -> Void) {
        if source.supports(Cap.auth), source.manifest?.auth?.required == true,
           !registry.account.loggedIn {
            requireLogin(action)
        } else {
            action()
        }
    }

    private func requireLogin(_ action: @escaping () -> Void) {
        guard source.supports(Cap.auth), !registry.account.loggedIn else { action(); return }
        afterLogin = action
        inputFocused = false
        showLogin = true
    }

    private var inputBar: some View {
        VStack(spacing: FpSpacing.x1) {
            if let reply = vm.replyTo {
                HStack(spacing: 4) {
                    Text("回复 \(reply.userName.isEmpty ? "此评论" : reply.userName)")
                        .fpFont(.micro).foregroundStyle(FpColor.text2)
                    Spacer()
                    Button {
                        vm.replyTo = nil
                    } label: {
                        Image(systemName: FpIcons.close)
                            .font(.system(size: 14, weight: .semibold))
                            .foregroundStyle(FpColor.text3).frame(width: 44, height: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(FpCardButtonStyle())
                    .accessibilityLabel("取消回复")
                }
                .padding(.horizontal, FpSpacing.x4)
            }
            HStack(spacing: FpSpacing.x2) {
                if source.supports(Cap.emoticons) {
                    Button {
                        inputFocused = false
                        showEmoticons = true
                    } label: {
                        Image(systemName: "face.smiling")
                            .font(.system(size: 19, weight: .medium))
                            .foregroundStyle(FpColor.text2)
                            .frame(width: 40, height: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(FpCardButtonStyle())
                    .accessibilityLabel("选择表情")
                }
                TextField("说点什么…", text: $vm.draft, axis: .vertical)
                    .fpFont(.body)
                    .lineLimit(1...3)
                    .focused($inputFocused)
                    .padding(.horizontal, FpSpacing.x3)
                    .padding(.vertical, 9)
                    .frame(minHeight: 44)
                    .onChange(of: vm.draft) { value in
                        if value.count > 300 { vm.draft = String(value.prefix(300)) }
                    }
                Button {
                    gated {
                        Task {
                            let ok = await vm.send()
                            if ok { inputFocused = false }
                        }
                    }
                } label: {
                    if vm.sending {
                        ProgressView().tint(FpColor.text)
                            .frame(width: 44, height: 44)
                    } else {
                        Text("发送").fpFont(.body).fontWeight(.semibold)
                            .frame(width: 56, height: 44)
                    }
                }
                .buttonStyle(FpPrimaryButtonStyle(compact: true))
                .disabled(vm.draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || vm.sending)
                .accessibilityLabel("发送")
                .accessibilityValue(vm.sending ? "正在发送" : "")
            }
            .padding(.horizontal, FpSpacing.x4)
            .padding(.vertical, FpSpacing.x2)
        }
        .background(FpColor.bg)
    }
}

struct CommentRowView: View {
    let comment: Comment
    var sourceId: String = ""
    var onLike: (() -> Void)?
    var onDelete: (() -> Void)?
    var onReply: (() -> Void)?
    var onOpenThread: (() -> Void)?
    var onReport: (() -> Void)?
    @State private var imageSelection: CommentImageSelection?
    @State private var copied = false

    var body: some View {
        HStack(alignment: .top, spacing: FpSpacing.x2) {
            avatar
            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: FpSpacing.x1) {
                    Text(comment.userName.isEmpty ? "匿名" : comment.userName)
                        .fpFont(.body).fontWeight(.semibold)
                        .foregroundStyle(FpColor.text2)
                    if !comment.replyTo.isEmpty {
                        Text("回复 \(comment.replyTo)")
                            .fpFont(.micro).foregroundStyle(FpColor.text3).lineLimit(1)
                    }
                    if comment.isMine { FpBadge(text: "我") }
                    if !comment.score.isEmpty {
                        Text("评分 \(comment.score)")
                            .fpFont(.micro).fontWeight(.semibold).foregroundStyle(FpColor.accent)
                    }
                    Spacer()
                    Text(fpTimeAgo(comment.createdAt))
                        .fpFont(.micro).fontWeight(.regular)
                        .foregroundStyle(FpColor.text3)
                }
                if !comment.text.isEmpty {
                    EmojiText(text: comment.text, sourceId: sourceId)
                }
                if !comment.images.isEmpty {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 6) {
                            ForEach(Array(comment.images.enumerated()), id: \.offset) { offset, image in
                                Button {
                                    imageSelection = CommentImageSelection(index: offset)
                                } label: {
                                    FpFillImage(url: image.thumbURL, contentMode: .fill)
                                        .frame(width: 84, height: 84)
                                        .clipShape(RoundedRectangle(cornerRadius: FpRadius.sm, style: .continuous))
                                }
                                .buttonStyle(FpCardButtonStyle())
                                .accessibilityLabel("查看评论图片 \(offset + 1)")
                            }
                        }
                    }
                    .padding(.top, 2)
                }
                HStack(spacing: FpSpacing.x2) {
                    if let onLike {
                        Button(action: onLike) {
                            HStack(spacing: 3) {
                                Image(systemName: comment.liked ? FpIcons.heartFill : FpIcons.heart)
                                    .font(.system(size: 16, weight: .semibold))
                                    .accessibilityHidden(true)
                                if comment.likeCount > 0 {
                                    Text(fpCompact(comment.likeCount)).fpFont(.micro)
                                }
                            }
                            .foregroundStyle(comment.liked ? FpColor.accent : FpColor.text3)
                            .frame(minWidth: 44, minHeight: 44).contentShape(Rectangle())
                        }
                        .buttonStyle(FpCardButtonStyle())
                        .accessibilityLabel(comment.liked ? "取消点赞" : "点赞评论")
                        .accessibilityValue(comment.likeCount > 0 ? "\(fpCompact(comment.likeCount)) 个赞" : "")
                        .accessibilityAddTraits(comment.liked ? .isSelected : [])
                    } else if comment.likeCount > 0 {
                        Label(fpCompact(comment.likeCount), systemImage: FpIcons.heart)
                            .fpFont(.micro).foregroundStyle(FpColor.text3)
                            .accessibilityLabel("\(fpCompact(comment.likeCount)) 个赞")
                    }
                    if let onReply {
                        Button(action: onReply) { Text("回复").frame(minWidth: 44, minHeight: 44) }
                            .buttonStyle(FpCardButtonStyle())
                            .fpFont(.micro)
                            .foregroundStyle(FpColor.text3)
                            .accessibilityLabel("回复\(comment.userName.isEmpty ? "匿名" : comment.userName)")
                    }
                    if !comment.text.isEmpty {
                        Button { copyComment() } label: {
                            Text(copied ? "已复制" : "复制").frame(minWidth: 44, minHeight: 44)
                        }
                        .buttonStyle(FpCardButtonStyle())
                        .fpFont(.micro)
                        .foregroundStyle(copied ? FpColor.accent : FpColor.text3)
                        .accessibilityLabel(copied ? "已复制评论" : "复制评论")
                    }
                    if comment.replyCount > 0 {
                        if let onOpenThread {
                            Button {
                                onOpenThread()
                            } label: {
                                Text("\(comment.replyCount) 条回复").fpFont(.micro)
                                    .foregroundStyle(FpColor.accent)
                                    .frame(minWidth: 44, minHeight: 44).contentShape(Rectangle())
                            }
                            .buttonStyle(FpCardButtonStyle())
                        } else {
                            Text("\(comment.replyCount) 条回复").fpFont(.micro)
                                .foregroundStyle(FpColor.text3)
                        }
                    }
                    if let onReport {
                        Button(action: onReport) { Text("举报").frame(minWidth: 44, minHeight: 44) }
                            .buttonStyle(FpCardButtonStyle())
                            .fpFont(.micro)
                            .foregroundStyle(FpColor.text3)
                            .accessibilityLabel("举报这条评论")
                    }
                    if let onDelete {
                        Button(action: onDelete) { Text("删除").frame(minWidth: 44, minHeight: 44) }
                            .buttonStyle(FpCardButtonStyle())
                            .fpFont(.micro)
                            .foregroundStyle(FpColor.danger)
                            .accessibilityLabel("删除我的评论")
                    }
                }
                .padding(.top, 1)
            }
        }
        .padding(.vertical, FpSpacing.x3)
        .contextMenu {
            if !comment.text.isEmpty {
                Button {
                    copyComment()
                } label: {
                    Label("复制评论", systemImage: "doc.on.doc")
                }
            }
            if let onReport {
                Button(role: .destructive, action: onReport) {
                    Label("举报", systemImage: "flag")
                }
            }
        }
        .fullScreenCover(item: $imageSelection) { selection in
            CommentImageViewer(images: comment.images, initialIndex: selection.index)
        }
    }

    private func copyComment() {
        UIPasteboard.general.string = comment.text
        copied = true
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            guard !Task.isCancelled else { return }
            copied = false
        }
    }

    private var avatar: some View {
        ZStack {
            if FpArtwork.validURL(comment.avatar) != nil {
                FpFillImage(url: comment.avatar, fallbackTitle: comment.userName, contentMode: .fill)
                    .frame(width: 32, height: 32)
                    .clipShape(Circle())
            } else {
                initial
            }
        }
        .frame(width: 32, height: 32)
        .accessibilityHidden(true)
    }

    private var initial: some View {
        Text(String(comment.userName.first ?? "?"))
            .fpFont(.micro).fontWeight(.bold)
            .foregroundStyle(FpColor.text2)
    }
}

@MainActor
final class RepliesViewModel: ObservableObject {
    @Published private(set) var replies: [Comment] = []
    @Published private(set) var loading = true
    @Published private(set) var loadingMore = false
    @Published private(set) var error: String?
    @Published var draft = ""
    @Published var replyTarget: Comment?
    @Published var actionError: String?
    @Published var actionNeedsLogin = false
    @Published private(set) var sending = false
    let source: any SourceAdapter
    let item: Item
    let comment: Comment
    let kind: String
    let episodeId: String
    private var next = ""
    private var visitedCursors = Set<String>()
    private var loadRevision = 0

    init(source: any SourceAdapter, item: Item, comment: Comment, kind: String, episodeId: String) {
        self.source = source
        self.item = item
        self.comment = comment
        self.kind = kind
        self.episodeId = episodeId
    }

    var canLoadMore: Bool { !next.isEmpty }

    func load(reset: Bool = true) async {
        if !reset { guard !loading, !loadingMore, !next.isEmpty else { return } }
        loadRevision &+= 1
        let revision = loadRevision
        if reset {
            loading = replies.isEmpty
            loadingMore = false
        } else {
            loadingMore = true
            loading = false
        }
        defer {
            if revision == loadRevision { loading = false; loadingMore = false }
        }
        let cursor = reset ? "" : next
        do {
            let page = try await source.replies(
                itemId: item.id, commentId: comment.id, episodeId: episodeId,
                kind: kind, cursor: cursor, limit: 20
            )
            guard !Task.isCancelled, revision == loadRevision else { return }
            let incoming = page.items.filter { !$0.id.isEmpty }
            if reset {
                visitedCursors.removeAll()
                var seen = Set<String>()
                replies = incoming.filter { seen.insert($0.id).inserted }
            } else {
                var seen = Set(replies.map(\.id))
                for reply in incoming where seen.insert(reply.id).inserted {
                    replies.append(reply)
                }
            }
            visitedCursors.insert(cursor)
            next = page.next.isEmpty || visitedCursors.contains(page.next) || page.next == cursor ? "" : page.next
            error = nil
        } catch {
            guard !Task.isCancelled, revision == loadRevision else { return }
            let failure = error as? SourceError
            self.error = failure?.message ?? "回复加载失败"
        }
    }

    func loadMore() async {
        guard !loading, !loadingMore, !next.isEmpty else { return }
        await load(reset: false)
    }

    func clearActionFeedback() {
        actionError = nil
        actionNeedsLogin = false
    }

    func toggleLike(_ reply: Comment) async {
        actionError = nil
        actionNeedsLogin = false
        guard source.supports(Cap.commentsLike), let index = replies.firstIndex(where: { $0.id == reply.id }) else { return }
        let target = !reply.liked
        replies[index] = reply.copy(liked: target, likeCount: max(0, reply.likeCount + (target ? 1 : -1)))
        do {
            try await source.likeComment(commentId: reply.id, liked: target, kind: kind,
                                         itemId: item.id, episodeId: episodeId)
        } catch {
            if let current = replies.firstIndex(where: { $0.id == reply.id }) { replies[current] = reply }
            let failure = error as? SourceError
            actionError = failure?.message ?? "点赞失败"
            actionNeedsLogin = failure?.needsLogin == true
        }
    }

    func delete(_ reply: Comment) async {
        actionError = nil
        actionNeedsLogin = false
        guard source.supports(Cap.commentsDelete) else { return }
        do {
            try await source.deleteComment(commentId: reply.id, kind: reply.isReply ? "reply" : kind)
            replies.removeAll { $0.id == reply.id }
        } catch {
            let failure = error as? SourceError
            actionError = failure?.message ?? "删除失败"
            actionNeedsLogin = failure?.needsLogin == true
        }
    }

    func send() async -> Bool {
        let text = draft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, !sending, source.supports(Cap.commentsReply) else { return false }
        sending = true
        defer { sending = false }
        actionError = nil
        actionNeedsLogin = false
        let target = replyTarget?.id ?? comment.id
        do {
            _ = try await source.replyComment(
                itemId: item.id, commentId: target, episodeId: episodeId,
                kind: kind, text: text
            )
            draft = ""
            replyTarget = nil
            await load(reset: true)
            return true
        } catch {
            let failure = error as? SourceError
            self.actionError = failure?.message ?? "回复失败"
            actionNeedsLogin = failure?.needsLogin == true
            return false
        }
    }

    func report(_ reply: Comment) async {
        actionError = nil
        actionNeedsLogin = false
        guard source.supports(Cap.report), !reply.id.isEmpty else { return }
        do {
            _ = try await source.reportComment(commentId: reply.id, kind: kind,
                                               reasonId: "1", reason: "违规内容")
        } catch {
            let failure = error as? SourceError
            actionError = failure?.message ?? "举报失败"
            actionNeedsLogin = failure?.needsLogin == true
        }
    }
}

struct ReplyThreadSheet: View {
    let source: any SourceAdapter
    let item: Item
    let comment: Comment
    let kind: String
    let episodeId: String
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        ReplyThreadContent(source: source, item: item, comment: comment, kind: kind, episodeId: episodeId,
                           dismiss: { dismiss() })
    }
}

private struct ReplyThreadContent: View {
    @StateObject private var vm: RepliesViewModel
    @EnvironmentObject private var toast: ToastCenter
    @EnvironmentObject private var registry: SourceRegistry
    @EnvironmentObject private var auth: AuthGate
    @FocusState private var inputFocused: Bool
    @State private var showEmoticons = false
    let dismiss: () -> Void

    init(source: any SourceAdapter, item: Item, comment: Comment, kind: String, episodeId: String,
         dismiss: @escaping () -> Void) {
        _vm = StateObject(wrappedValue: RepliesViewModel(
            source: source, item: item, comment: comment, kind: kind, episodeId: episodeId
        ))
        self.dismiss = dismiss
    }

    var body: some View {
        VStack(spacing: 0) {
            FpSheetHeader(title: "回复", subtitle: "对 \(vm.comment.userName.isEmpty ? "匿名" : vm.comment.userName) 的回复",
                          onClose: { dismiss() })
            if vm.loading {
                FpLoadingView().frame(maxHeight: .infinity)
            } else if vm.replies.isEmpty, let error = vm.error {
                FpStateView(icon: FpIcons.warning, title: "加载失败", message: error,
                            actionTitle: "重试", action: { Task { await vm.load() } },
                            secondaryTitle: "返回", secondaryAction: { dismiss() })
                    .frame(maxHeight: .infinity)
            } else if vm.replies.isEmpty {
                FpStateView(icon: FpIcons.comment, title: "还没有回复").frame(maxHeight: .infinity)
            } else {
                ScrollView {
                    LazyVStack(spacing: 0) {
                        ForEach(vm.replies) { reply in
                            CommentRowView(
                                comment: reply,
                                sourceId: vm.source.record.id,
                                onLike: vm.source.supports(Cap.commentsLike) && !reply.id.isEmpty ? perform({
                                    Task { @MainActor in
                                        vm.clearActionFeedback()
                                        await vm.toggleLike(reply)
                                        handleActionFeedback()
                                    }
                                }) : nil,
                                onDelete: reply.isMine && vm.source.supports(Cap.commentsDelete) && !reply.id.isEmpty ? perform({
                                    Task { @MainActor in
                                        vm.clearActionFeedback()
                                        await vm.delete(reply)
                                        if vm.actionError == nil { toast.show("已删除") }
                                        handleActionFeedback()
                                    }
                                }) : nil,
                                onReply: vm.source.supports(Cap.commentsReply) && !reply.id.isEmpty ? perform({
                                    vm.replyTarget = reply
                                    inputFocused = true
                                }) : nil,
                                onReport: !reply.isMine && vm.source.supports(Cap.report) && !reply.id.isEmpty ? perform({
                                    Task { @MainActor in
                                        vm.clearActionFeedback()
                                        await vm.report(reply)
                                        if vm.actionError == nil { toast.show("已提交举报") }
                                        handleActionFeedback()
                                    }
                                }) : nil
                            )
                            .padding(.horizontal, FpSpacing.x4)
                        }
                        if let error = vm.error {
                            FpInlineError(message: error) { Task { await vm.load(reset: !vm.canLoadMore) } }
                                .padding(FpSpacing.x4)
                        } else if vm.canLoadMore {
                            if vm.loadingMore {
                                FpLoadingView(text: "加载更多回复…")
                            } else {
                                Button("加载更多回复") { Task { await vm.loadMore() } }
                                    .buttonStyle(FpSecondaryButtonStyle())
                                    .padding(FpSpacing.x4)
                            }
                        } else if !vm.replies.isEmpty {
                            Text("没有更多回复")
                                .fpFont(.micro).foregroundStyle(FpColor.text3)
                                .padding(FpSpacing.x4)
                        }
                    }
                    .padding(.bottom, FpSpacing.x4)
                }
                .scrollBounceBehavior(.basedOnSize)
            }
            if vm.source.supports(Cap.commentsReply) {
                VStack(alignment: .leading, spacing: 0) {
                    if let target = vm.replyTarget {
                        HStack(spacing: 4) {
                            Text("回复 \(target.userName.isEmpty ? "此评论" : target.userName)")
                                .fpFont(.micro).foregroundStyle(FpColor.text2)
                            Spacer()
                            Button { vm.replyTarget = nil } label: {
                                Image(systemName: FpIcons.close)
                                    .font(.system(size: 14, weight: .semibold))
                                    .foregroundStyle(FpColor.text3).frame(width: 44, height: 44)
                                    .contentShape(Rectangle())
                            }
                            .buttonStyle(FpCardButtonStyle())
                            .accessibilityLabel("取消回复")
                        }
                        .padding(.horizontal, FpSpacing.x4)
                    }
                    HStack(spacing: FpSpacing.x2) {
                        if vm.source.supports(Cap.emoticons) {
                            Button {
                                inputFocused = false
                                showEmoticons = true
                            } label: {
                                Image(systemName: "face.smiling")
                                    .font(.system(size: 19, weight: .medium))
                                    .foregroundStyle(FpColor.text2)
                                    .frame(width: 40, height: 44)
                                    .contentShape(Rectangle())
                            }
                            .buttonStyle(FpCardButtonStyle())
                            .accessibilityLabel("选择表情")
                        }
                        TextField(replyPlaceholder, text: $vm.draft, axis: .vertical)
                            .fpFont(.body).lineLimit(1...3).focused($inputFocused)
                            .padding(.horizontal, FpSpacing.x3).padding(.vertical, 9)
                            .frame(minHeight: 44)
                            .onChange(of: vm.draft) { value in
                                if value.count > 300 { vm.draft = String(value.prefix(300)) }
                            }
                        Button("发送") {
                            let action = perform({
                                Task { @MainActor in
                                    vm.clearActionFeedback()
                                    let ok = await vm.send()
                                    if ok {
                                        inputFocused = false
                                        toast.show("已回复")
                                    } else if vm.actionNeedsLogin {
                                        auth.require(vm.source)
                                    } else if let failure = vm.error {
                                        toast.show(failure)
                                    }
                                }
                            })
                            if vm.source.supports(Cap.auth), !registry.account.loggedIn {
                                auth.require(vm.source, action: action)
                            } else {
                                action()
                            }
                        }
                        .buttonStyle(FpPrimaryButtonStyle(compact: true))
                        .disabled(vm.draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || vm.sending)
                    }
                    .padding(.horizontal, FpSpacing.x4)
                    .padding(.vertical, FpSpacing.x2)
                }
                .background(FpColor.bg)
            }
        }
        .background(FpColor.bg)
        .sheet(isPresented: $showEmoticons) {
            EmoticonPickerSheet(source: vm.source) { token in
                vm.draft += token
                showEmoticons = false
            }
            .presentationDetents([.medium, .large])
        }
        .task {
            await EmojiStore.shared.ensure(source: vm.source)
            await vm.load()
        }
    }

    private var replyPlaceholder: String {
        let name = vm.replyTarget?.userName ?? vm.comment.userName
        return "回复 \(name.isEmpty ? "此评论" : name)…"
    }

    private func handleActionFeedback() {
        if vm.actionNeedsLogin {
            vm.clearActionFeedback()
            auth.require(vm.source)
        } else if let message = vm.actionError {
            toast.show(message)
            vm.clearActionFeedback()
        }
    }

    private func perform(_ body: @escaping () -> Void) -> () -> Void {
        body
    }
}

struct EmoticonPickerSheet: View {
    let source: any SourceAdapter
    let onPick: (String) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var items: [Emoticon] = []
    @State private var loading = true
    @State private var error: String?
    private let columns = [GridItem(.adaptive(minimum: 68, maximum: 96), spacing: 10)]

    var body: some View {
        VStack(spacing: 0) {
            FpSheetHeader(title: "表情", subtitle: source.record.name, onClose: { dismiss() })
            if loading {
                FpLoadingView(text: "正在加载表情…").frame(maxHeight: .infinity)
            } else if let error, items.isEmpty {
                FpStateView(icon: FpIcons.warning, title: "表情加载失败", message: error,
                            actionTitle: "重试", action: { Task { await load() } })
                    .frame(maxHeight: .infinity)
            } else if items.isEmpty {
                FpStateView(icon: FpIcons.empty, title: "没有可用表情").frame(maxHeight: .infinity)
            } else {
                ScrollView {
                    LazyVGrid(columns: columns, spacing: 12) {
                        ForEach(items) { item in
                            Button {
                                onPick(Self.token(for: item))
                            } label: {
                                VStack(spacing: 4) {
                                    FpFillImage(url: item.url, fallbackTitle: item.name)
                                        .frame(width: 48, height: 48)
                                    Text(item.name)
                                        .fpFont(.micro)
                                        .foregroundStyle(FpColor.text2)
                                        .lineLimit(1)
                                }
                                .frame(maxWidth: .infinity, minHeight: 72)
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(FpCardButtonStyle())
                            .accessibilityLabel(item.name)
                        }
                    }
                    .padding(FpSpacing.x4)
                }
            }
        }
        .background(FpCanvas())
        .task { await load() }
    }

    private func load() async {
        loading = true
        error = nil
        defer { loading = false }
        do {
            items = try await source.emoticons()
        } catch {
            self.error = (error as? SourceError)?.message ?? "表情加载失败"
        }
    }

    private static func token(for item: Emoticon) -> String {
        let name = item.name.trimmingCharacters(in: .whitespacesAndNewlines)
        if name.hasPrefix("[") && name.hasSuffix("]") { return name }
        return "[\(name)]"
    }
}

private struct CommentImageSelection: Identifiable {
    let id = UUID()
    let index: Int
}

struct CommentImageViewer: View {
    let images: [CommentImage]
    @State private var index: Int
    @Environment(\.dismiss) private var dismiss

    init(images: [CommentImage], initialIndex: Int) {
        self.images = images
        _index = State(initialValue: min(max(0, initialIndex), max(0, images.count - 1)))
    }

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            TabView(selection: $index) {
                ForEach(Array(images.enumerated()), id: \.offset) { offset, image in
                    FpFillImage(url: image.url, contentMode: .fit)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .tag(offset)
                }
            }
            .tabViewStyle(.page(indexDisplayMode: images.count > 1 ? .always : .never))
            VStack {
                HStack {
                    Spacer()
                    Button { dismiss() } label: {
                        Image(systemName: FpIcons.close)
                            .font(.system(size: 18, weight: .semibold))
                            .foregroundStyle(.white)
                            .frame(width: 44, height: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(FpCardButtonStyle())
                    .accessibilityLabel("关闭图片")
                    .padding(FpSpacing.x4)
                }
                Spacer()
                if images.count > 1 {
                    Text("\(index + 1) / \(images.count)")
                        .fpFont(.micro).monospacedDigit().foregroundStyle(.white)
                        .padding(.horizontal, 10).padding(.vertical, 5)
                        .background(Color.black.opacity(0.45), in: Capsule())
                        .padding(.bottom, FpSpacing.x5)
                }
            }
        }
        .statusBarHidden(true)
    }
}

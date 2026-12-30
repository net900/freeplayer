import SwiftUI

struct DownloadEpisodeSheet: View {
    let source: any SourceAdapter
    let item: Item
    let episodes: [Episode]
    let fallbackEpisodeId: String
    let fallbackEpisodeIndex: Int

    @EnvironmentObject private var toast: ToastCenter
    @EnvironmentObject private var settings: SettingsStore
    @EnvironmentObject private var network: NetworkMonitor
    @Environment(\.dismiss) private var dismiss
    @StateObject private var store = DownloadStore.shared
    @State private var pendingMobileEpisode: Episode?
    @State private var pendingMobileSeries = false
    @State private var pendingMobileBatch: [Episode] = []
    @State private var pendingBatchHeight = 0
    @State private var pendingMobileRetry: String?
    @State private var showPicker = false
    @State private var pickedIds: Set<String> = []
    @State private var pickedMaxHeight = 0
    @State private var qualityInitialized = false

    private var rows: [Episode] {
        if !episodes.isEmpty { return Episode.ordered(episodes) }
        let id = fallbackEpisodeId.isEmpty ? item.extraString("vid") : fallbackEpisodeId
        return [Episode(id: id, index: fallbackEpisodeIndex,
                        title: fallbackEpisodeIndex > 0 ? "第 \(fallbackEpisodeIndex) 集" : "正片",
                        durationSec: item.durationSec, extra: nil)]
    }

    private func effectiveId(_ episode: Episode) -> String {
        if !episode.id.isEmpty { return episode.id }
        let vid = item.extraString("vid")
        return vid.isEmpty ? "default" : vid
    }

    private let qualityOptions: [(height: Int, label: String)] = [
        (0, "最高可用"), (1080, "1080P"), (720, "720P"), (480, "480P"),
    ]

    var body: some View {
        VStack(spacing: 0) {
            FpSheetHeader(title: "离线下载", subtitle: item.title, onClose: { dismiss() })
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 6) {
                    HStack(spacing: FpSpacing.x2) {
                        Text("下载后可在“我的-下载”中离线播放。")
                            .fpFont(.micro).foregroundStyle(FpColor.text3)
                        Spacer()
                        Button("选择下载") { openPicker() }
                            .buttonStyle(FpGhostButtonStyle())
                    }
                    .padding(.horizontal, FpSpacing.x4)
                    .padding(.bottom, 4)
                    ForEach(Array(rows.enumerated()), id: \.offset) { _, episode in
                        let record = store.item(sourceId: source.record.id, itemId: item.id,
                                                episodeId: effectiveId(episode))
                        HStack(spacing: FpSpacing.x3) {
                            VStack(alignment: .leading, spacing: 3) {
                                Text(episode.displayTitle).fpFont(.title)
                                    .foregroundStyle(FpColor.text).lineLimit(1)
                                if let record {
                                    if record.isCompleted {
                                        Text("已下载 · \(record.container == "hls" ? "HLS" : "MP4")"
                                             + (record.qualityLabel.isEmpty ? "" : " · \(record.qualityLabel)")
                                             + (record.bytes > 0 ? " · \(ByteCountFormatter.string(fromByteCount: record.bytes, countStyle: .file))" : ""))
                                            .fpFont(.micro).foregroundStyle(FpColor.text3)
                                    } else if record.isDownloading {
                                        Text(record.status == "queued" ? "排队中"
                                             : "正在下载 \(Int(record.progress * 100))%")
                                            .fpFont(.micro).foregroundStyle(FpColor.accent)
                                    } else if record.isPaused {
                                        Text(record.error ?? "已暂停").fpFont(.micro).foregroundStyle(FpColor.text3).lineLimit(1)
                                    } else if let error = record.error {
                                        Text(error).fpFont(.micro).foregroundStyle(FpColor.danger).lineLimit(1)
                                    }
                                } else if episode.durationSec > 0 {
                                    Text(fpDuration(fpMillis(Double(episode.durationSec))))
                                        .fpFont(.micro).foregroundStyle(FpColor.text3)
                                }
                            }
                            Spacer(minLength: 4)
                            if let record, record.isDownloading {
                                ProgressView(value: min(1, max(0, record.progress)))
                                    .frame(width: 64).tint(FpColor.accent)
                                Button("暂停") { store.pause(id: record.id) }
                                    .buttonStyle(FpGhostButtonStyle())
                                Button("取消") { store.cancel(id: record.id) }
                                    .buttonStyle(FpGhostButtonStyle())
                            } else if let record, record.isPaused {
                                Button("继续") { store.resume(id: record.id, source: source) }
                                    .buttonStyle(FpPrimaryButtonStyle(compact: true))
                            } else if let record, record.isCompleted {
                                FpBadge(text: "已下载", color: FpColor.accent)
                            } else if let record {
                                Button("重试") {
                                    if settings.settings.downloadWifiOnly && !network.isWiFi {
                                        toast.show("仅 Wi-Fi 下载已开启")
                                        return
                                    }
                                    if !network.isWiFi && !settings.settings.mobileDownloadNoticeSeen {
                                        pendingMobileRetry = record.id
                                        return
                                    }
                                    store.retry(id: record.id, source: source)
                                }
                                .buttonStyle(FpPrimaryButtonStyle(compact: true))
                            } else {
                                Button("下载") {
                                    if settings.settings.downloadWifiOnly && !network.isWiFi {
                                        toast.show("仅 Wi-Fi 下载已开启")
                                        return
                                    }
                                    if !network.isWiFi && !settings.settings.mobileDownloadNoticeSeen {
                                        pendingMobileEpisode = episode
                                        return
                                    }
                                    enqueue(episode)
                                }
                                .buttonStyle(FpPrimaryButtonStyle(compact: true))
                            }
                        }
                        .padding(.horizontal, FpSpacing.x4)
                        .padding(.vertical, 10)
                        .frame(minHeight: 56)
                    }
                }
                .padding(.bottom, FpSpacing.x6)
            }
        }
        .confirmationDialog("使用移动网络下载？", isPresented: Binding(
            get: {
                pendingMobileEpisode != nil || pendingMobileSeries || !pendingMobileBatch.isEmpty
                    || pendingMobileRetry != nil
            },
            set: {
                if !$0 {
                    pendingMobileEpisode = nil
                    pendingMobileSeries = false
                    pendingMobileBatch = []
                    pendingMobileRetry = nil
                }
            }
        )) {
            Button("继续下载") {
                settings.update { $0.mobileDownloadNoticeSeen = true }
                if let retryId = pendingMobileRetry {
                    pendingMobileRetry = nil
                    store.retry(id: retryId, source: source)
                } else if let episode = pendingMobileEpisode {
                    pendingMobileEpisode = nil
                    enqueue(episode)
                } else if !pendingMobileBatch.isEmpty {
                    let batch = pendingMobileBatch
                    let height = pendingBatchHeight
                    pendingMobileBatch = []
                    enqueueBatch(batch, maxHeight: height)
                } else if pendingMobileSeries {
                    pendingMobileSeries = false
                    enqueueAll()
                }
            }
            Button("取消", role: .cancel) {
                pendingMobileEpisode = nil
                pendingMobileSeries = false
                pendingMobileBatch = []
                pendingMobileRetry = nil
            }
        } message: {
            Text("当前未连接 Wi-Fi，下载会消耗移动数据流量。")
        }
        .onAppear {
            guard !qualityInitialized else { return }
            qualityInitialized = true
            pickedMaxHeight = settings.settings.defaultMaxHeight
        }
        .sheet(isPresented: $showPicker) {
            pickerSheet
                .environmentObject(toast)
                .environmentObject(settings)
                .environmentObject(network)
                .presentationDetents([.large])
                .presentationDragIndicator(.visible)
        }
    }

    private var pickerSheet: some View {
        VStack(spacing: 0) {
            FpSheetHeader(title: "选择下载剧集",
                          subtitle: "已选 \(pickedIds.count) / \(rows.count) 集",
                          onClose: { showPicker = false })
            ScrollView {
                VStack(alignment: .leading, spacing: FpSpacing.x3) {
                    HStack {
                        Button(pickedIds.count == rows.count ? "清空" : "全选") {
                            if pickedIds.count == rows.count {
                                pickedIds.removeAll()
                            } else {
                                pickedIds = Set(rows.map(\.id))
                            }
                        }
                        .buttonStyle(FpGhostButtonStyle())
                        Spacer()
                        Text("下载清晰度").fpFont(.micro).foregroundStyle(FpColor.text3)
                    }
                    .padding(.horizontal, FpSpacing.x4)

                    HStack(spacing: FpSpacing.x2) {
                        ForEach(qualityOptions, id: \.height) { option in
                            Button(option.label) {
                                pickedMaxHeight = option.height
                            }
                            .fpFont(.body)
                            .foregroundStyle(pickedMaxHeight == option.height ? FpColor.accent : FpColor.text2)
                            .fontWeight(pickedMaxHeight == option.height ? .semibold : .regular)
                            .frame(maxWidth: .infinity, minHeight: 44)
                            .background(FpColor.surfaceRaised,
                                        in: RoundedRectangle(cornerRadius: FpRadius.md, style: .continuous))
                            .overlay {
                                RoundedRectangle(cornerRadius: FpRadius.md, style: .continuous)
                                    .strokeBorder(pickedMaxHeight == option.height
                                                  ? FpColor.accent.opacity(0.65) : FpColor.divider,
                                                  lineWidth: pickedMaxHeight == option.height ? 1.4 : 1)
                                    .allowsHitTesting(false)
                            }
                            .buttonStyle(FpCardButtonStyle())
                            .accessibilityAddTraits(pickedMaxHeight == option.height ? .isSelected : [])
                        }
                    }
                    .padding(.horizontal, FpSpacing.x4)

                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 108), spacing: 8)], spacing: 8) {
                        ForEach(rows) { episode in
                            let selected = pickedIds.contains(episode.id)
                            let record = store.item(sourceId: source.record.id, itemId: item.id,
                                                    episodeId: effectiveId(episode))
                            Button {
                                if selected { pickedIds.remove(episode.id) } else { pickedIds.insert(episode.id) }
                            } label: {
                                HStack(spacing: 6) {
                                    Image(systemName: selected ? FpIcons.checkCircleFill : FpIcons.circle)
                                        .font(.system(size: 14, weight: .semibold))
                                        .foregroundStyle(selected ? FpColor.accent : FpColor.text3)
                                        .accessibilityHidden(true)
                                    Text(episode.displayTitle)
                                        .fpFont(.body)
                                        .foregroundStyle(FpColor.text)
                                        .lineLimit(1)
                                    Spacer(minLength: 0)
                                    if record?.isCompleted == true {
                                        Image(systemName: FpIcons.download)
                                            .font(.system(size: 11))
                                            .foregroundStyle(FpColor.text3)
                                            .accessibilityHidden(true)
                                    }
                                }
                                .padding(.horizontal, 10)
                                .frame(minHeight: 44)
                                .background(FpColor.surfaceRaised,
                                            in: RoundedRectangle(cornerRadius: FpRadius.md, style: .continuous))
                                .overlay {
                                    RoundedRectangle(cornerRadius: FpRadius.md, style: .continuous)
                                        .strokeBorder(selected ? FpColor.accent.opacity(0.55) : FpColor.divider,
                                                      lineWidth: selected ? 1.2 : 1)
                                        .allowsHitTesting(false)
                                }
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(FpCardButtonStyle())
                            .accessibilityLabel(episode.displayTitle)
                            .accessibilityAddTraits(selected ? .isSelected : [])
                        }
                    }
                    .padding(.horizontal, FpSpacing.x4)
                }
                .padding(.vertical, FpSpacing.x3)
            }
            Divider().overlay(FpColor.divider)
            Button("开始下载") {
                let selected = rows.filter { pickedIds.contains($0.id) }
                guard !selected.isEmpty else {
                    toast.show("请先选择要下载的剧集")
                    return
                }
                showPicker = false
                startBatch(selected, maxHeight: pickedMaxHeight)
            }
            .buttonStyle(FpPrimaryButtonStyle())
            .disabled(pickedIds.isEmpty)
            .padding(FpSpacing.x4)
        }
    }

    private func openPicker() {
        pickedIds = Set(rows.map(\.id))
        pickedMaxHeight = settings.settings.defaultMaxHeight
        showPicker = true
    }

    private func startBatch(_ selected: [Episode], maxHeight: Int) {
        if settings.settings.downloadWifiOnly && !network.isWiFi {
            toast.show("仅 Wi-Fi 下载已开启")
            return
        }
        if !network.isWiFi && !settings.settings.mobileDownloadNoticeSeen {
            pendingMobileBatch = selected
            pendingBatchHeight = maxHeight
            return
        }
        enqueueBatch(selected, maxHeight: maxHeight)
    }

    private func enqueueAll() {
        let selected = rows.filter { episode in
            let record = store.item(sourceId: source.record.id, itemId: item.id,
                                    episodeId: effectiveId(episode))
            return record?.isCompleted != true && record?.isDownloading != true
        }
        enqueueBatch(selected, maxHeight: pickedMaxHeight)
    }

    private func enqueueBatch(_ selected: [Episode], maxHeight: Int) {
        var added = 0
        for episode in rows where selected.contains(where: { $0.id == episode.id }) {
            let record = store.item(sourceId: source.record.id, itemId: item.id,
                                    episodeId: effectiveId(episode))
            guard record?.isCompleted != true, record?.isDownloading != true else { continue }
            store.enqueue(
                source: source, item: item, episodeId: episode.id,
                episodeIndex: episode.index, episodeTitle: episode.displayTitle,
                maxHeight: maxHeight
            )
            added += 1
        }
        toast.show(added > 0 ? "已加入 \(added) 集下载" : "所选剧集都已下载")
    }

    private func enqueue(_ episode: Episode) {
        store.enqueue(
            source: source, item: item, episodeId: episode.id,
            episodeIndex: episode.index, episodeTitle: episode.displayTitle,
            maxHeight: settings.settings.defaultMaxHeight
        )
        toast.show("已加入离线下载")
    }
}

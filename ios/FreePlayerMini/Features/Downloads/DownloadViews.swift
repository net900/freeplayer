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

    var body: some View {
        VStack(spacing: 0) {
            FpSheetHeader(title: "离线下载", subtitle: item.title, onClose: { dismiss() })
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 6) {
                    Text("下载后可在“我的-下载”中离线播放。")
                        .fpFont(.micro).foregroundStyle(FpColor.text3)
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
                                             + (record.bytes > 0 ? " · \(ByteCountFormatter.string(fromByteCount: record.bytes, countStyle: .file))" : ""))
                                            .fpFont(.micro).foregroundStyle(FpColor.text3)
                                    } else if record.isDownloading {
                                        Text("正在下载 \(Int(record.progress * 100))%")
                                            .fpFont(.micro).foregroundStyle(FpColor.accent)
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
                                Button("取消") { store.cancel(id: record.id) }
                                    .buttonStyle(FpGhostButtonStyle())
                            } else if let record, record.isCompleted {
                                FpBadge(text: "已下载", color: FpColor.accent)
                            } else if let record {
                                Button("重试") { store.retry(id: record.id, source: source) }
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
            get: { pendingMobileEpisode != nil },
            set: { if !$0 { pendingMobileEpisode = nil } }
        )) {
            Button("继续下载") {
                settings.update { $0.mobileDownloadNoticeSeen = true }
                if let episode = pendingMobileEpisode {
                    pendingMobileEpisode = nil
                    enqueue(episode)
                }
            }
            Button("取消", role: .cancel) { pendingMobileEpisode = nil }
        } message: {
            Text("当前未连接 Wi-Fi，下载会消耗移动数据流量。")
        }
    }

    private func enqueue(_ episode: Episode) {
        store.enqueue(
            source: source, item: item, episodeId: episode.id,
            episodeIndex: episode.index, episodeTitle: episode.displayTitle
        )
        toast.show("已加入离线下载")
    }
}

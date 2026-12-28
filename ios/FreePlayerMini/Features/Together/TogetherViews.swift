import SwiftUI
import UIKit

/// Shared room controls for the player sheet and Discover join sheet.
struct TogetherRoomPanel: View {
    @ObservedObject var together: TogetherSession
    var onLeave: (() -> Void)? = nil
    @Environment(\.dismiss) private var dismiss
    @State private var codeInput = ""

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: FpSpacing.x3) {
                if together.isActive {
                    activeRoom
                } else {
                    entryForm
                }
                Text("跨网络使用公共 MQTT 中继（EMQX），只同步片名/集数/进度/倍速/播放状态，不传输视频；房号仅本次有效。")
                    .fpFont(.micro).foregroundStyle(FpColor.text3)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.top, FpSpacing.x2)
            }
            .padding(.horizontal, FpSpacing.x4)
            .padding(.vertical, FpSpacing.x3)
        }
    }

    private var activeRoom: some View {
        VStack(alignment: .leading, spacing: FpSpacing.x3) {
            HStack {
                Spacer()
                Button {
                    UIPasteboard.general.string = together.roomCode
                } label: {
                    Text(together.roomCode)
                        .fpFont(.display)
                        .monospacedDigit()
                        .foregroundStyle(FpColor.text)
                        .padding(.horizontal, FpSpacing.x3)
                        .frame(minHeight: 54)
                        .background(FpColor.surfaceRaised,
                                    in: RoundedRectangle(cornerRadius: FpRadius.lg, style: .continuous))
                }
                .buttonStyle(FpCardButtonStyle())
                .accessibilityLabel("复制房号 \(together.roomCode)")
                Spacer()
            }
            Text(together.isHost ? together.statusMessage : roomStatus)
                .fpFont(.body).foregroundStyle(FpColor.text2)
                .fixedSize(horizontal: false, vertical: true)
            if !together.errorMessage.isEmpty {
                Text(together.errorMessage).fpFont(.body).foregroundStyle(FpColor.danger)
                    .fixedSize(horizontal: false, vertical: true)
            }
            if together.members.count > 1 || together.isHost {
                VStack(alignment: .leading, spacing: 2) {
                    Text("房间成员").fpFont(.micro).foregroundStyle(FpColor.text2)
                    ForEach(together.members) { member in
                        HStack(spacing: 6) {
                            Text(member.name)
                                .fpFont(.body).foregroundStyle(FpColor.text)
                            if member.host {
                                FpBadge(text: "房主", color: FpColor.accent)
                            }
                            if member.id == together.localId {
                                Text("我").fpFont(.micro).foregroundStyle(FpColor.text3)
                            }
                            Spacer()
                        }
                        .frame(minHeight: 32)
                    }
                }
                .padding(.top, 2)
            }
            Button("离开房间") {
                together.stop()
                if let onLeave { onLeave() } else { dismiss() }
            }
            .buttonStyle(FpSecondaryButtonStyle())
            .padding(.top, FpSpacing.x2)
        }
    }

    private var roomStatus: String {
        if together.viaRelay { return "已通过跨网络中继加入，跟随房主播放" }
        if together.joined { return "已通过同一 Wi-Fi 加入，跟随房主播放" }
        return together.statusMessage.isEmpty ? "正在连接房间…" : together.statusMessage
    }

    private var entryForm: some View {
        VStack(alignment: .leading, spacing: FpSpacing.x3) {
            Text("同一 Wi-Fi 自动直连；不同网络经公共中继同步。房主控制剧集和进度，加入者跟随。")
                .fpFont(.body).foregroundStyle(FpColor.text2)
                .fixedSize(horizontal: false, vertical: true)
            if !together.errorMessage.isEmpty {
                Text(together.errorMessage).fpFont(.body).foregroundStyle(FpColor.danger)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Button("创建房间") {
                _ = together.host()
            }
            .buttonStyle(FpPrimaryButtonStyle())
            HStack(spacing: FpSpacing.x2) {
                TextField("输入 8 位房号", text: $codeInput)
                    .keyboardType(.numberPad)
                    .fpFont(.body)
                    .fpInputField()
                    .onChange(of: codeInput) { value in
                        let digits = value.filter(\.isNumber)
                        if digits != value { codeInput = String(digits.prefix(8)) }
                        else if digits.count > 8 { codeInput = String(digits.prefix(8)) }
                    }
                Button("加入房间") {
                    _ = together.join(codeInput)
                }
                .buttonStyle(FpSecondaryButtonStyle())
                .disabled(codeInput.count != 8)
            }
        }
    }
}

/// Discover entry: join a room, wait for the host's first state, then open the
/// player with the host's current content.
struct TogetherJoinSheet: View {
    @ObservedObject var together: TogetherSession
    let onAccepted: (TogetherRemoteState) async -> Bool

    @Environment(\.dismiss) private var dismiss
    @State private var accepted = false
    @State private var accepting = false
    @State private var localError = ""

    var body: some View {
        VStack(spacing: 0) {
            FpSheetHeader(title: "一起看", subtitle: together.isActive ? "房间 \(together.roomCode)" : "跨网络同步观看",
                          onClose: {
                              if !accepted && together.isActive && !together.isHost { together.stop() }
                              dismiss()
                          })
            if !localError.isEmpty {
                Text(localError).fpFont(.micro).foregroundStyle(FpColor.danger)
                    .padding(.horizontal, FpSpacing.x4)
                    .padding(.bottom, FpSpacing.x2)
            }
            TogetherRoomPanel(together: together)
        }
        .background(FpCanvas())
        .onAppear { tryAccept(together.remoteState) }
        .onChange(of: together.remoteState) { state in tryAccept(state) }
    }

    private func tryAccept(_ state: TogetherRemoteState?) {
        guard !accepted, !accepting, together.isActive, !together.isHost,
              let state, !state.itemId.isEmpty else { return }
        accepting = true
        Task { @MainActor in
            let ok = await onAccepted(state)
            accepting = false
            if ok {
                accepted = true
                dismiss()
            } else {
                localError = "房主使用的播放源未安装，或切换源失败"
            }
        }
    }
}

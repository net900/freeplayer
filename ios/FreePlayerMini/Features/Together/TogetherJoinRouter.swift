import Foundation

/// Resolves a Together host state into a local playback request, switching the
/// active source first when the host uses another installed source.
@MainActor
enum TogetherJoinRouter {
    static func open(_ state: TogetherRemoteState, fallbackSourceId: String,
                     registry: SourceRegistry, coordinator: PlayerCoordinator) async -> Bool {
        guard !state.itemId.isEmpty, state.itemId.count <= 256,
              state.episodeId.count <= 256 else { return false }
        let target = state.sourceId.isEmpty ? fallbackSourceId : state.sourceId
        guard !target.isEmpty else { return false }
        if registry.activeRecord?.id != target {
            guard registry.sources.contains(where: { $0.id == target && $0.enabled }) else {
                return false
            }
            await registry.select(target)
            guard registry.activeRecord?.id == target, registry.status == .ready else {
                return false
            }
        }
        coordinator.open(PlaybackRequest(
            sourceId: target, itemId: state.itemId, title: state.title, cover: state.cover,
            episodeId: state.episodeId, startPositionMs: state.positionMs
        ))
        return true
    }
}

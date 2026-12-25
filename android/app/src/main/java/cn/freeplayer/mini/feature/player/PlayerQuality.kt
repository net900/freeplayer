package cn.freeplayer.mini.feature.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import cn.freeplayer.mini.core.model.Stream

/** Menu candidates come from the resolved plan only; source row flags never hide a stream. */
internal fun selectablePlayerStreams(
    streams: List<Stream>,
    current: Stream?,
    supportsCodec: (String) -> Boolean,
): List<Stream> = streams.filter { candidate ->
    candidate.url.isNotBlank() &&
        (candidate.url == current?.url || supportsCodec(candidate.codec))
}.distinctBy { it.url } // Two different URLs can be independently playable at the same resolution.

/**
 * Quality sheet lists every returned rendition in the source-provided plan;
 * codec support is a playback fallback concern, not a reason to hide a
 * quality the source actually offers.
 */
@Suppress("UNUSED_PARAMETER")
internal fun qualityPlayerStreams(
    streams: List<Stream>,
    current: Stream?,
    supportsCodec: (String) -> Boolean,
): List<Stream> = streams.filter { it.url.isNotBlank() }.distinctBy { it.url }.sortedByDescending { it.height }

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
internal data class PlayerVideoTrack(val group: TrackGroup, val index: Int) {
    val format: Format get() = group.getFormat(index)
}

@UnstableApi
internal fun selectablePlayerVideoTracks(tracks: Tracks): List<PlayerVideoTrack> = buildList {
    for (group in tracks.groups) {
        if (group.type != C.TRACK_TYPE_VIDEO) continue
        for (index in 0 until group.length) {
            val format = group.getTrackFormat(index)
            if (group.isTrackSupported(index) && format.roleFlags and C.ROLE_FLAG_TRICK_PLAY == 0) {
                add(PlayerVideoTrack(group.mediaTrackGroup, index))
            }
        }
    }
}.distinctBy {
    // IDs distinguish separate renditions with otherwise identical descriptions.
    with(it.format) { listOf(id, width, height, bitrate, frameRate, codecs, sampleMimeType, colorInfo) }
}

internal fun TrackSelectionParameters.withPlayerVideoTrack(track: PlayerVideoTrack?): TrackSelectionParameters =
    buildUpon().apply {
        clearOverridesOfType(C.TRACK_TYPE_VIDEO)
        if (track != null) setOverrideForType(TrackSelectionOverride(track.group, track.index))
    }.build()

internal data class PlayerTopOptions(val quality: Boolean, val speed: Boolean)

internal fun fitPlayerTopOptions(space: Int, titleWidth: Int, qualityWidth: Int, speedWidth: Int): PlayerTopOptions {
    val quality = qualityWidth > 0 && space >= titleWidth + qualityWidth
    val speed = speedWidth > 0 && space >= titleWidth + speedWidth + (if (quality) qualityWidth else 0)
    return PlayerTopOptions(quality, speed)
}

/** Use measured video dimensions, not a requested rendition or source-supplied line name. */
internal fun actualVideoResolution(width: Int, height: Int): Int? =
    if (width > 0 && height > 0) minOf(width, height) else null

@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package cn.freeplayer.mini.feature.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import cn.freeplayer.mini.core.model.Stream
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlayerQualityTest {
    private fun line(url: String, codec: String = "avc1", locked: Boolean? = null): Stream = Stream(
        id = url, quality = "720p", height = 720, width = 1280, bandwidth = 0,
        codec = codec, container = "", url = url, mimeType = "",
        extra = locked?.let { JSONObject().put("need_login", it) },
    )

    @Test fun sourceChoicesKeepIndependentLinesAndIgnoreSourceFlags() {
        val current = line("https://example.invalid/a", locked = false)
        val independent = line("https://example.invalid/b") // Missing flag is eligible for ordinary playback.
        val flagged = line("https://example.invalid/flagged", locked = true)
        val candidates = listOf(current, independent, line(current.url), flagged,
            line(flagged.url, locked = false), line(""), line("https://example.invalid/unsupported", "vvc"))
        val supports: (String) -> Boolean = { it != "vvc" }
        assertEquals(listOf(current, independent, flagged), selectablePlayerStreams(candidates, current, supports))
        assertEquals(listOf(current, flagged), selectablePlayerStreams(candidates - independent, current, supports))
        assertEquals(listOf(flagged), selectablePlayerStreams(listOf(flagged, line(flagged.url)), flagged, supports))
    }

    @Test fun qualitySheetKeepsEveryOfferedQualityEvenWhenCodecIsUnsupported() {
        val lowH264 = Stream("low", "480P", 480, 854, 0, "h264", "", "https://example.invalid/low", "", null)
        val hevc1080 = Stream("fhd", "1080P", 1080, 1920, 0, "hevc", "", "https://example.invalid/hevc", "", null)
        val vvc720 = Stream("hd", "720P", 720, 1280, 0, "bytevc2", "", "https://example.invalid/vvc", "", null)
        val listed = qualityPlayerStreams(listOf(lowH264, vvc720, hevc1080), lowH264) { it == "h264" }
        assertEquals(listOf(1080, 720, 480), listed.map { it.height })
        assertEquals(3, listed.size)
    }

    @Test fun duplicateUrlKeepsTheFirstSourceEntry() {
        val first = Stream("a", "720p", 720, 1280, 0, "avc1", "", "https://example.invalid/a", "",
            JSONObject().put("need_login", "false"))
        val second = line(first.url, locked = false)
        assertEquals(listOf(first), selectablePlayerStreams(listOf(first, second), first) { true })
    }

    private fun rendition(id: String, bitrate: Int, role: Int = 0) = Format.Builder()
        .setId(id).setSampleMimeType(MimeTypes.VIDEO_H264).setWidth(1280).setHeight(720)
        .setRoleFlags(role).setAverageBitrate(bitrate).build()

    @Test fun adaptiveVideoOffersSupportedBitratesAndAutoClearsOnlyTheVideoOverride() {
        val video = TrackGroup("video", rendition("low", 500_000), rendition("high", 1_500_000),
            rendition("independent", 1_500_000), rendition("unsupported", 2_500_000))
        val audio = TrackGroup("audio", Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build())
        val audioTrack = Tracks.Group(audio, false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(true))
        val trickPlay = TrackGroup("preview", rendition("trick", 200_000, C.ROLE_FLAG_TRICK_PLAY))
        fun handled(track: TrackGroup) = Tracks.Group(track, false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(false))
        val copy = TrackGroup("copy", rendition("low", 500_000))
        fun videoTrack(vararg support: Int) = Tracks.Group(video, true, support, BooleanArray(4))
        val onlyOne = selectablePlayerVideoTracks(Tracks(listOf(audioTrack, handled(trickPlay),
            videoTrack(C.FORMAT_HANDLED, C.FORMAT_UNSUPPORTED_SUBTYPE, C.FORMAT_EXCEEDS_CAPABILITIES, C.FORMAT_UNSUPPORTED_DRM))))
        assertEquals(listOf(0), onlyOne.map { it.index })
        val options = selectablePlayerVideoTracks(Tracks(listOf(audioTrack, handled(trickPlay),
            videoTrack(C.FORMAT_HANDLED, C.FORMAT_HANDLED, C.FORMAT_HANDLED, C.FORMAT_UNSUPPORTED_SUBTYPE), handled(copy))))
        assertEquals(listOf(0, 1, 2), options.map { it.index })
        val audioOverride = TrackSelectionOverride(audio, 0)
        val initial = TrackSelectionParameters.DEFAULT.buildUpon().setOverrideForType(audioOverride).build()
        val manual = initial.withPlayerVideoTrack(options[1])
        assertEquals(listOf(1), manual.overrides.getValue(video).trackIndices)
        assertEquals(audioOverride, manual.overrides[audio])
        val auto = manual.withPlayerVideoTrack(null)
        assertFalse(auto.overrides.containsKey(video))
        assertEquals(initial, auto)
    }

    @Test fun displayedResolutionUsesMeasuredShortEdgeAndRejectsUnsetDimensions() {
        assertEquals(720, actualVideoResolution(1280, 720))
        assertEquals(720, actualVideoResolution(720, 1280))
        assertEquals(null, actualVideoResolution(-1, 720))
        assertEquals(null, actualVideoResolution(1920, 0))
    }

    @Test fun narrowTitleBarKeepsQualityBeforeSpeedAndLeavesTinyWindowsToMore() {
        assertEquals(PlayerTopOptions(true, true), fitPlayerTopOptions(240, 96, 68, 56))
        assertEquals(PlayerTopOptions(true, false), fitPlayerTopOptions(176, 96, 68, 56))
        assertEquals(PlayerTopOptions(false, false), fitPlayerTopOptions(140, 96, 68, 56))
        assertEquals(PlayerTopOptions(false, true), fitPlayerTopOptions(176, 96, 0, 56))
    }
}

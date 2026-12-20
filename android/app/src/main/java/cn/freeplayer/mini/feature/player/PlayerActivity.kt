@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package cn.freeplayer.mini.feature.player

import android.Manifest
import android.app.PictureInPictureParams
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.Rational
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import cn.freeplayer.mini.MiniApp
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.model.Cap
import cn.freeplayer.mini.core.model.DanmakuLine
import cn.freeplayer.mini.core.model.Episode
import cn.freeplayer.mini.core.model.EpisodeOrder
import cn.freeplayer.mini.core.model.Item
import cn.freeplayer.mini.core.model.MediaPlan
import cn.freeplayer.mini.core.model.PlayRequest
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.model.Stream
import cn.freeplayer.mini.core.storage.SeriesSkip
import cn.freeplayer.mini.core.storage.LibraryEntry
import cn.freeplayer.mini.core.player.BackgroundPlaybackService
import cn.freeplayer.mini.core.player.DanmakuView
import cn.freeplayer.mini.core.player.PlaybackBridge
import cn.freeplayer.mini.core.player.PlaybackDiagnostics
import cn.freeplayer.mini.core.player.PlaybackHealth
import cn.freeplayer.mini.core.player.PlaybackSurface
import cn.freeplayer.mini.core.player.PlaybackRefreshBudget
import cn.freeplayer.mini.core.player.isRetryablePlaybackFailure
import cn.freeplayer.mini.core.player.playAccessStatus
import cn.freeplayer.mini.core.player.TogetherSession
import cn.freeplayer.mini.core.player.TogetherSyncPolicy
import cn.freeplayer.mini.core.player.friendlyMessage
import cn.freeplayer.mini.core.source.SourceAdapter
import cn.freeplayer.mini.core.source.likedAcrossPages
import cn.freeplayer.mini.core.source.otherWorks
import cn.freeplayer.mini.core.ui.BaseActivity
import cn.freeplayer.mini.core.ui.FpIcons
import cn.freeplayer.mini.core.ui.HongguoEmoji
import cn.freeplayer.mini.core.model.ThumbStrip
import android.graphics.drawable.BitmapDrawable
import coil.imageLoader
import coil.request.ImageRequest
import cn.freeplayer.mini.core.ui.Router
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.Ui
import cn.freeplayer.mini.core.ui.widget.ButtonStyle
import cn.freeplayer.mini.core.ui.widget.EpisodeAdapter
import cn.freeplayer.mini.core.ui.widget.FpButton
import cn.freeplayer.mini.core.ui.widget.FpDialog
import cn.freeplayer.mini.core.ui.widget.FpIconView
import cn.freeplayer.mini.core.ui.widget.FpSeekBar
import cn.freeplayer.mini.core.ui.widget.FpSheet
import cn.freeplayer.mini.core.ui.widget.FpToast
import cn.freeplayer.mini.core.ui.widget.FocusHelper
import com.yinnho.upnpcast.CastOptions
import com.yinnho.upnpcast.DLNACast
import cn.freeplayer.mini.feature.comment.CommentsSheet
import cn.freeplayer.mini.feature.download.MobileDownloadNotice
import cn.freeplayer.mini.feature.home.isShortDramaHome
import cn.freeplayer.mini.feature.home.hasEpisodeContext
import cn.freeplayer.mini.core.source.hongguoShowFavorite
import cn.freeplayer.mini.core.source.isFavoriteAuthError
import cn.freeplayer.mini.core.source.usesHongguoCloudFavorites
import cn.freeplayer.mini.feature.settings.SettingSwitchRow
import cn.freeplayer.mini.feature.together.TogetherJoinActivity
import cn.freeplayer.mini.feature.together.validRoomContentId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Full-screen player for both portrait short drama and landscape series.
 * Two ExoPlayers are kept: the standby one preloads the next episode or the
 * next stream. Once READY, the standby takes ownership in a single main-thread turn.
 * Every visible control is capability-gated; playback itself is never gated.
 */
class PlayerActivity : BaseActivity() {

    private val sourceId: String get() = intent.getStringExtra(Router.EXTRA_SOURCE_ID).orEmpty()
    private val itemId: String get() = intent.getStringExtra(Router.EXTRA_ITEM_ID).orEmpty()
    private val itemContentType: String by lazy {
        val direct = intent.getStringExtra(Router.EXTRA_CONTENT_TYPE).orEmpty()
        if (direct.isNotBlank()) direct else runCatching {
            val raw = intent.getStringExtra(Router.EXTRA_ITEM_JSON).orEmpty()
            if (raw.isBlank()) "" else org.json.JSONObject(raw).optJSONObject("extra")?.optString("content_type").orEmpty()
        }.getOrDefault("")
    }
    private val initialEpisodeId: String get() = intent.getStringExtra(Router.EXTRA_EPISODE_ID).orEmpty()
    private val initialIndex: Int get() = intent.getIntExtra(Router.EXTRA_EPISODE_INDEX, 0)
    private val initialPosition: Long get() = intent.getLongExtra(Router.EXTRA_POSITION_MS, 0)
    private val title: String get() = intent.getStringExtra(Router.EXTRA_TITLE).orEmpty()
    private val cover: String get() = intent.getStringExtra(Router.EXTRA_COVER).orEmpty()
    private val offlineDownloadId: String get() = intent.getStringExtra(Router.EXTRA_DOWNLOAD_ID).orEmpty()

    private var source: SourceAdapter? = null
    private data class EpisodeContext(val source: SourceAdapter, val item: String, val episode: String,
        val epoch: Int, val signedIn: Boolean, val user: String)
    private var contextOwner: EpisodeContext? = null
    private var contextRead: Job? = null
    private var episodeLiked: Boolean? = null
    private var cloudFavoriteJob: Job? = null
    private var cloudFavoriteOwner: FavoriteOwner? = null
    private data class FavoriteOwner(val source: SourceAdapter, val itemId: String, val epoch: Int, val userId: String)
    private var cloudFavorited = false
    private var cloudFavoriteRead: Job? = null
    private var pendingFavoriteLogin: (() -> Unit)? = null
    private val episodeWrites = mutableSetOf<EpisodeContext>()
    private var seriesOwner: Pair<SourceAdapter, String>? = null
    private var seriesJob: Job? = null
    private var seriesItems: List<Item> = emptyList()
    private var updateEpisodeSheetSeries: ((Boolean) -> Unit)? = null
    private var offlineMode = false
    private var offlineStorageTitle = ""
    private var historySourceId = ""
    private var pendingDanmakuDraft = ""
    private val loginLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val favorite = pendingFavoriteLogin
        pendingFavoriteLogin = null
        val draft = pendingDanmakuDraft
        pendingDanmakuDraft = ""
        if (result.resultCode == RESULT_OK) {
            favorite?.invoke()
            if (draft.isNotBlank()) showDanmakuInput(draft)
        }
    }
    private lateinit var viewA: PlayerView
    private lateinit var viewB: PlayerView
    private lateinit var dimOverlay: View
    private lateinit var danmaku: DanmakuView
    private lateinit var gestureLayer: View
    private lateinit var hud: PlayerHud
    private lateinit var controls: FrameLayout
    private lateinit var speedButton: TextView
    private lateinit var episodesButton: FpIconView
    private lateinit var qualityButton: TextView
    private lateinit var fullscreenButton: FpIconView
    private lateinit var moreButton: FpIconView
    private lateinit var titleView: TextView
    private lateinit var episodeView: TextView
    private lateinit var seekBar: FpSeekBar
    private lateinit var timeView: TextView
    private var compactTime = false
    private var fullTimeWidth = 0
    private var shortTimeWidth = 0
    private var qualityAvailable = false
    private lateinit var lockButton: FpIconView
    private lateinit var statusHost: FrameLayout
    private lateinit var prevButton: FpIconView
    private lateinit var playPauseButton: FpIconView
    private lateinit var nextButton: FpIconView
    private lateinit var transport: LinearLayout
    private var danmakuButton: FpIconView? = null
    private lateinit var loadingOverlay: LinearLayout
    private lateinit var loadingText: TextView
    private lateinit var errorOverlay: LinearLayout
    private lateinit var errorText: TextView
    private lateinit var lockOverlay: FpIconView
    private lateinit var controlsTop: LinearLayout
    private lateinit var controlsBottom: LinearLayout
    private var roomMembers: List<TogetherSession.Member> = emptyList()

    private var playerA: ExoPlayer? = null
    private var playerB: ExoPlayer? = null
    private var active: ExoPlayer? = null
    private var standby: ExoPlayer? = null
    private var activeView: PlayerView? = null
    private var standbyView: PlayerView? = null
    private var plan: MediaPlan? = null
    private var stream: Stream? = null
    private var seekThumb: SeekThumbView? = null
    private var thumbStrip: ThumbStrip? = null
    private var thumbJob: Job? = null
    private var episodeId = ""
    private var episodeIndex = 0
    private lateinit var episodeAdapter: EpisodeAdapter
    private val episodes = ArrayList<Episode>()
    private var episodeCursor = ""
    private var episodesLoaded = false
    private var loadingMoreEpisodes = false
    private var pendingNextSwipe = false
    private val episodesMutex = Mutex()
    private var episodeSheet: FpSheet? = null
    private var qualitySheet: FpSheet? = null
    private val handoff = EpisodeHandoff()
    private val switching get() = handoff.pending != null
    private var standbyExpiryMs = 0L
    private var retryTarget: EpisodeHandoff.Target? = null
    private var refreshBudget = PlaybackRefreshBudget()
    private var standbyPrepared = false
    private var standbyEpisodeId = ""
    private var standbyIsPreload = false
    private var standbyPlan: MediaPlan? = null
    private var standbyStream: Stream? = null
    private var standbySkipNotice = ""
    /** Stream URLs that already failed with a decoder error for this episode. */
    private val failedStreamUrls = HashSet<String>()
    private var lastActiveError: PlaybackException? = null
    /** Recover from a loader that never resolves even though no error is emitted. */
    private var stallSinceMs = 0L
    private var lastStallPosition = -1L
    /** Detects READY-but-no-new-frame (video frozen while audio keeps going). */
    private var lastRenderedCount = -1
    private var lastRenderedAt = 0L
    private var lastSamplePosition = -1L
    private var lastSampleFrames = -1
    private var lastRenderedPosition = -1L
    private var diagnosticChoices = 0
    private val playbackDiagnostics = PlaybackDiagnostics.track(PlaybackSurface.PLAYER)
    private val decoderNames = java.util.WeakHashMap<ExoPlayer, String>()
    private var frozenRecoveries = 0
    private var firstFrameRendered = false
    private var standbyRendered = false
    private var playbackSuspended = false
    private var softwareFallback = false
    private var decoderPromptShown = false
    private var speedLocked = false
    /** Per-episode guard so the outro/next transition fires once. */
    private var endingHandled = false
    private var lastSkippedSegment = ""
    private var together: TogetherSession? = null
    private var togetherMismatchAt = 0L
    private var togetherDeniedAt = 0L
    private var lastTogetherSeekAt = 0L
    private var guestPreloadReleased = false
    /** Host-side wall-clock stamp of the last explicit user seek. */
    private var hostSeekAt = 0L
    private var lastRemoteSeekAt = 0L
    private var togetherStateInitialized = false
    private var pendingTogetherSeekMs = -1L
    private var togetherHostEpisodeId = ""
    private var pendingTogetherSpeed: Float? = null
    private var hydrateJob: Job? = null
    private var pendingTogetherPaused = false
    private val togetherTicker = object : Runnable {
        override fun run() {
            val session = together
            if (session?.isActive == true && session.isHost) {
                // Don't announce the next item as "0:00, paused" while its
                // player is still being created after a room content switch.
                val player = active
                if (player != null && player.playbackState != Player.STATE_IDLE) {
                    session.broadcast(
                        itemId,
                        episodeId,
                        player.playWhenReady && !userPaused,
                        player.currentPosition,
                        playbackSpeed(),
                        sourceId,
                        title,
                        cover,
                        episodeIndex,
                        seekAt = hostSeekAt,
                    )
                }
            }
            if (session?.isActive == true) handler.postDelayed(this, 1_000)
        }
    }

    private fun broadcastTogetherNow(positionOverride: Long? = null) {
        val session = together ?: return
        if (!session.isActive || !session.isHost) return
        val player = active ?: return
        if (player.playbackState == Player.STATE_IDLE) return
        session.broadcast(
            itemId,
            episodeId,
            player.playWhenReady && !userPaused,
            positionOverride ?: player.currentPosition,
            playbackSpeed(),
            sourceId,
            title,
            cover,
            episodeIndex,
            seekAt = hostSeekAt,
        )
    }

    /** Host draggable/gesture seek: stamp and push the exact target. */
    private fun markHostSeek(positionMs: Long) {
        val session = together ?: return
        if (!session.isActive || !session.isHost) return
        hostSeekAt = System.currentTimeMillis()
        broadcastTogetherNow(positionMs)
    }
    /** Applies remote state while the together sheet is closed. */
    private val backgroundTogetherListener = object : TogetherSession.Listener {
        override fun onHosted(code: String) {
            resetTogetherFollowState()
            updateUi()
        }
        override fun onGuestCount(count: Int) = Unit
        override fun onJoined(viaRelay: Boolean) {
            resetTogetherFollowState()
            speedLocked = false
            updateUi()
        }
        override fun onRemoteState(state: TogetherSession.RemoteState) {
            applyTogetherState(state)
        }

        override fun onMembersChanged(members: List<TogetherSession.Member>) {
            updateRoomMembers(members)
        }

        override fun onError(message: String) {
            FpToast.show(this@PlayerActivity, message)
        }

        override fun onEnded() {
            handler.removeCallbacks(togetherTicker)
            guestPreloadReleased = false
            resetTogetherFollowState()
            updateUi()
            updateRoomMembers(emptyList())
        }
    }
    /** Loudness boost for quiet movie sources; short dramas keep their gain. */
    private val audioEnhancers = HashMap<ExoPlayer, LoudnessEnhancer>()
    private val enhancerSessions = HashMap<ExoPlayer, Int>()
    private var preloadToken = 0
    private var preloading = false
    private var lastPreloadAttempt = 0L
    private var playJob: Job? = null
    private var preloadJob: Job? = null
    private var danmakuJob: Job? = null
    private var ticker: Job? = null
    private var speed = 1.0f
    private var qualityMaxHeight = 0
    private var standbyUserQuality: Int? = null
    private var resumePending = 0L
    private var playbackVolume = 1f
    private var offlineFirstReady = false
    private var initialResumeGuard = false
    private var locked = false
    private var controlsVisible = true
    private var userPaused = false
    private var ended = false
    private var lastHistorySave = 0L
    private var lastCloudHistorySave = 0L
    private var lastCloudEpisodeId = ""
    private var errorShown = false
    private var nextFromPlan = ""
    private var danmakuLines: List<DanmakuLine> = emptyList()
    private var aspectMode = "fit"
    private var seekStepMs = 10_000L
    private var showRemaining = false
    private var displayedSecond = -1L
    private var displayedDuration = -1L
    private var pipMode = false
    private var enteringPip = false
    private lateinit var seekPulseLeft: FpIconView
    private lateinit var seekPulseRight: FpIconView
    private val handler = Handler(Looper.getMainLooper())
    private val hideControls = Runnable { hideControls() }
    private val hideHud = Runnable { hud.dismiss() }
    private val hideLock = Runnable { lockOverlay.visibility = View.GONE }
    private var loadingShowRunnable: Runnable? = null
    private lateinit var gesture: PlayerGesture

    /**
     * Players are always cinema-dark. Some OEMs draw a white contrast scrim for
     * a transparent navigation bar, which showed up as top/bottom white strips
     * in fullscreen. Force black bars, dark icons and disable contrast scrims.
     */
    override fun applyBars() {
        // Do not paint a black strip: keep bars transparent and let the video /
        // black root draw behind them. Disabling contrast scrims is what stops
        // OEMs from adding a white navigation bar.
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
        if (Build.VERSION.SDK_INT >= 29) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        if (Build.VERSION.SDK_INT >= 28) {
            window.navigationBarDividerColor = Color.TRANSPARENT
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        window.decorView.setBackgroundColor(Color.BLACK)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // TV stays landscape. Phones/tablets follow the user's device rotation;
        // entering a landscape video must never force the phone sideways.
        requestedOrientation = if (isTv) {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        setFullscreen(true)
        offlineMode = offlineDownloadId.isNotEmpty()
        // Keep the background notification pointing at the same local file;
        // a stale online id here caused the notification to re-resolve an
        // expired source URL after the Activity was destroyed.
        PlaybackBridge.downloadId = if (offlineMode) offlineDownloadId else ""
        applyBars()
        aspectMode = normalizeAspect(container.settings.settings.value.playerAspect)
        seekStepMs = container.settings.settings.value.seekStepSec * 1000L
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        episodeAdapter = EpisodeAdapter(true) { episode ->
            episodeSheet?.dismiss()
            if (isTogetherGuest()) {
                denyGuestControl(R.string.together_host_controls_episode)
            } else {
                startEpisode(episode.id, episode.index, 0)
            }
        }
        buildRoot()
        runCatching { DLNACast.init(applicationContext) }
        if (Build.VERSION.SDK_INT >= 33 &&
            container.settings.settings.value.backgroundPlay &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 901)
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (locked) {
                    setLocked(false)
                } else if (isTv && controlsVisible && !switching && !errorShown && !seekBar.dragging) {
                    hideControls()
                } else {
                    finish()
                }
            }
        })
        hydrateExtras(explicitRoomPosition = consumeDiscoverRoom())
        bindTogether()
        lifecycleScope.launch {
            val registry = container.sources
            combine(registry.account, registry.loginEpoch, registry.active) { _, _, _ -> Unit }
                .collect { refreshEpisodeContext() }
        }
    }

    private fun bindTogether() {
        if (offlineMode) return
        val session = container.together
        together = session
        if (!session.isActive) return
        session.setListener(backgroundTogetherListener)
        updateRoomMembers(session.memberSnapshot())
        updateUi()
        if (session.isHost) startTogetherTicker()
    }

    private fun consumeDiscoverRoom(): Boolean {
        val room = intent.getStringExtra(TogetherJoinActivity.EXTRA_ROOM_CODE).orEmpty()
        val speed = intent.getFloatExtra(TogetherJoinActivity.EXTRA_ROOM_SPEED, 1f)
        val paused = intent.getBooleanExtra(TogetherJoinActivity.EXTRA_ROOM_PAUSED, false)
        intent.removeExtra(TogetherJoinActivity.EXTRA_ROOM_CODE)
        intent.removeExtra(TogetherJoinActivity.EXTRA_ROOM_SPEED)
        intent.removeExtra(TogetherJoinActivity.EXTRA_ROOM_PAUSED)
        val session = container.together
        if (offlineMode || !session.isActive || session.isHost || room.isBlank() || session.roomCode != room) return false
        pendingTogetherSpeed = speed.takeIf { it in 0.25f..4f } ?: 1f
        pendingTogetherPaused = paused
        return true
    }

    private fun hydrateExtras(explicitRoomPosition: Boolean = false) {
        source = null
        hydrateJob?.cancel()
        // If the caller passed a saved position use it; otherwise fall back to
        // the local history for this exact episode.
        resumePending = initialPosition
        episodeId = initialEpisodeId
        episodeIndex = initialIndex
        hydrateJob = lifecycleScope.launch {
            if (offlineDownloadId.isNotEmpty()) {
                val downloaded = container.downloads.find(offlineDownloadId)
                if (downloaded == null) {
                    showError("下载内容不可用或已被删除")
                    return@launch
                }
                offlineMode = true
                offlineStorageTitle = downloaded.meta.episodeLabel
                historySourceId = downloaded.meta.sourceId
                // Keep whichever source is active purely for local chrome
                // (danmaku settings, speed, aspect); no network is touched.
                source = container.sources.active.value
                speed = container.seriesSpeed.get(downloaded.meta.sourceId, downloaded.meta.itemId)
                    ?: container.settings.settings.value.defaultSpeed
                if (resumePending <= 0) {
                    runCatching {
                        val h = container.library.historyFor(downloaded.meta.sourceId, downloaded.meta.itemId)
                        if (h != null && h.episodeId == downloaded.meta.episodeId) {
                            resumePending = resumePosition(h)
                        }
                    }
                }
                playerA = container.playback.newPlayer()
                playerB = container.playback.newPlayer()
                active = playerA
                standby = playerB
                activeView = viewA
                standbyView = viewB
                attach(playerA!!)
                attach(playerB!!)
                viewA.player = playerA
                viewB.player = playerB
                playerB?.volume = 0f
                if (episodeIndex <= 0 && downloaded.meta.episodeIndex > 0) {
                    episodeIndex = downloaded.meta.episodeIndex
                }
                val player = active ?: return@launch
                offlineFirstReady = true
                player.setMediaSource(container.downloads.offlineMediaSource(downloaded.download.request))
                player.volume = playbackVolume
                player.playWhenReady = !userPaused && !playbackSuspended && !PlaybackBridge.pausedByUser
                player.setPlaybackSpeed(playbackSpeed())
                player.prepare()
                player.seekTo(resumePending.coerceAtLeast(0))
                resumePending = 0
                updateUi()
                updateEpisodeUi()
                startTicker()
                return@launch
            }
            val adapter = ensureSource()
            if (adapter == null) {
                showError("内容源不可用，无法播放")
                return@launch
            }
            source = adapter
            historySourceId = adapter.record.id
            qualityMaxHeight = container.settings.settings.value.defaultQuality.toIntOrNull()?.takeIf { it > 0 } ?: 0
            speed = pendingTogetherSpeed ?: (
                container.seriesSpeed.get(adapter.record.id, itemId)
                    ?: container.settings.settings.value.defaultSpeed
                )
            pendingTogetherSpeed = null
            if (resumePending <= 0 && !explicitRoomPosition) {
                val h = container.library.historyFor(adapter.record.id, itemId)
                if (h != null && h.episodeId == episodeId) resumePending = resumePosition(h)
            }
            if (episodes.isEmpty()) loadEpisodesPage(reset = true)
            if (episodeId.isEmpty()) {
                // Try the first episode when the caller only knows the item.
                val first = episodes.minByOrNull { it.index } ?: episodes.firstOrNull()
                if (first != null) {
                    episodeId = first.id
                    episodeIndex = first.index
                }
            } else {
                // Callers often pass index 0 when they only know the vid; use
                // the episode list so "第 N 集" and next/previous stay correct.
                episodes.firstOrNull { it.id == episodeId }?.let { episodeIndex = it.index }
            }
            playerA = container.playback.newPlayer()
            playerB = container.playback.newPlayer()
            active = playerA
            standby = playerB
            activeView = viewA
            standbyView = viewB
            attach(playerA!!)
            attach(playerB!!)
            viewA.player = playerA
            viewB.player = playerB
            playerB?.volume = 0f
            val followPaused = pendingTogetherPaused
            pendingTogetherPaused = false
            initialResumeGuard = resumePending > 0
            startEpisode(episodeId, episodeIndex, resumePending, initial = true, startPaused = followPaused)
            startTicker()
            // Series often paginate episodes. Pull the rest after playback has
            // started so the second next-swipe is never the end of the page.
            if (episodeCursor.isNotEmpty() && !episodesLoaded) {
                lifecycleScope.launch { loadRemainingEpisodes() }
            }
        }
    }

    private suspend fun ensureSource(): SourceAdapter? {
        val current = source ?: container.sources.active.value
        if (current != null && (sourceId.isEmpty() || current.record.id == sourceId)) {
            return current
        }
        if (sourceId.isNotEmpty()) container.sources.select(sourceId, persist = false)
        val selected = container.sources.active.value
        return selected?.takeIf { sourceId.isEmpty() || it.record.id == sourceId }
    }

    // ---------------------------------------------------------------- UI

    private fun buildRoot() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val videoHost = FrameLayout(this)
        viewA = inflatePlayerView()
        viewB = inflatePlayerView()
        viewB.alpha = 0f
        videoHost.addView(viewA, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        videoHost.addView(viewB, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(videoHost, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        dimOverlay = View(this).apply {
            setBackgroundColor(Color.BLACK)
            alpha = 0f
        }
        root.addView(dimOverlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        danmaku = DanmakuView(this).apply {
            fontSp = container.settings.settings.value.danmakuFontSp
            opacityPercent = container.settings.settings.value.danmakuOpacity
            speedPercent = container.settings.settings.value.danmakuSpeed
            areaPercent = container.settings.settings.value.danmakuArea
            showUser = container.settings.settings.value.danmakuShowUser
            blockWords = container.settings.settings.value.danmakuBlockWords
                .split(',', '，').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            showDanmaku = container.settings.settings.value.danmakuEnabled
        }
        root.addView(danmaku, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        gestureLayer = View(this).apply { setBackgroundColor(Color.TRANSPARENT) }
        root.addView(gestureLayer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        seekPulseLeft = buildSeekPulse(FpIcons.replay_10)
        seekPulseRight = buildSeekPulse(FpIcons.forward_10)
        root.addView(seekPulseLeft, FrameLayout.LayoutParams(Ui.dp(this, 84), Ui.dp(this, 84)).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            leftMargin = Ui.dp(this@PlayerActivity, 34)
        })
        root.addView(seekPulseRight, FrameLayout.LayoutParams(Ui.dp(this, 84), Ui.dp(this, 84)).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            rightMargin = Ui.dp(this@PlayerActivity, 34)
        })
        hud = PlayerHud(this)
        seekThumb = SeekThumbView(this).also { view ->
            root.addView(view, FrameLayout.LayoutParams(
                Ui.dp(this, if (isTv) 224 else 156),
                Ui.dp(this, if (isTv) 148 else 104),
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(if (isTv) 112 else 84)
            })
        }
        controls = object : FrameLayout(this) {
            // During fade-out a tap must wake the player, never hit a fading button.
            override fun dispatchTouchEvent(ev: MotionEvent) = controlsVisible && super.dispatchTouchEvent(ev)

            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                fitChrome(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }
        controlsTop = buildTopBar()
        controlsBottom = buildBottomBar()
        controls.addView(controlsTop, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.TOP
        })
        controls.addView(controlsBottom, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.BOTTOM
        })
        val hit = dp(if (isTv) 60 else 48)
        lockButton = chromeButton(FpIcons.lock_open, R.string.player_lock) { setLocked(true) }
        episodesButton = chromeButton(FpIcons.list, R.string.player_episodes) { showEpisodesSheet() }
        episodesButton.visibility = View.GONE
        controls.addView(lockButton, Ui.frameLp(hit, hit, Gravity.LEFT or Gravity.CENTER_VERTICAL))
        controls.addView(episodesButton, Ui.frameLp(hit, hit, Gravity.RIGHT or Gravity.CENTER_VERTICAL))
        root.addView(controls, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        statusHost = FrameLayout(this)
        root.addView(statusHost)
        buildLoading()
        statusHost.addView(loadingOverlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER
        })
        buildError()
        statusHost.addView(errorOverlay, FrameLayout.LayoutParams(Ui.dp(this, if (isTv) 408 else 300), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER
        })
        statusHost.addView(hud, Ui.frameLp(gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            setMargins(sidePad(), Ui.dp(this@PlayerActivity, 96), sidePad(), 0)
        })
        lockOverlay = chromeButton(FpIcons.lock, R.string.player_unlock) { setLocked(false) }
        lockOverlay.visibility = View.GONE
        root.addView(lockOverlay, Ui.frameLp(hit, hit, Gravity.LEFT or Gravity.CENTER_VERTICAL))
        if (isTv) {
            // Left/right on the focused timeline seek. Up is the exit to the side actions.
            for (view in listOf(lockButton, episodesButton, playPauseButton, seekBar)) view.id = View.generateViewId()
            playPauseButton.nextFocusUpId = lockButton.id
            lockButton.nextFocusDownId = playPauseButton.id
            seekBar.nextFocusUpId = episodesButton.id
            episodesButton.nextFocusDownId = seekBar.id
        }
        setContentView(root)
        if (isTv) root.post { if (controlsVisible) focusPlayerControl() }
        gesture = PlayerGesture()
        gestureLayer.setOnTouchListener(gesture)
        if (!isTv) gestureLayer.isClickable = true
        applyInsets(root)
    }

    private fun buildSeekPulse(icon: String): FpIconView =
        FpIconView(this).apply {
            setIcon(icon, 36, Color.WHITE)
            gravity = Gravity.CENTER
            videoShadow()
            alpha = 0f
            visibility = View.GONE
            isClickable = false
            isFocusable = false
        }

    private fun inflatePlayerView(): PlayerView {
        val view = layoutInflater.inflate(R.layout.view_fp_player, null, false) as PlayerView
        view.setShutterBackgroundColor(Color.TRANSPARENT)
        view.setKeepContentOnPlayerReset(true)
        view.setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
        view.background = null
        view.resizeMode = aspectResizeMode(aspectMode)
        return view
    }

    private fun normalizeAspect(value: String): String =
        when (value) { "zoom", "fill" -> value; else -> "fit" }

    private fun aspectResizeMode(value: String): Int = when (normalizeAspect(value)) {
        "zoom" -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        "fill" -> AspectRatioFrameLayout.RESIZE_MODE_FILL
        else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
    }

    private fun setAspectMode(value: String, persist: Boolean = true) {
        val next = normalizeAspect(value)
        if (next == aspectMode) return
        aspectMode = next
        viewA.resizeMode = aspectResizeMode(aspectMode)
        viewB.resizeMode = aspectResizeMode(aspectMode)
        if (persist) {
            container.settings.update { it.copy(playerAspect = aspectMode) }
        }
        val label = when (aspectMode) {
            "zoom" -> getString(R.string.player_aspect_zoom)
            "fill" -> getString(R.string.player_aspect_fill)
            else -> getString(R.string.player_aspect_fit)
        }
        hud.notice(label)
        handler.removeCallbacks(hideHud)
        handler.postDelayed(hideHud, 900)
    }

    private fun seekBy(deltaMs: Long) {
        if (isTogetherGuest()) {
            denyGuestControl()
            return
        }
        val player = active ?: return
        val target = (player.currentPosition + deltaMs).coerceIn(0, duration())
        player.seekTo(target)
        seekBar.positionMs = target
        updateTimeLabel()
        markHostSeek(target)
        val seconds = (abs(deltaMs) / 1000).toInt()
        hud.notice(getString(
            if (deltaMs >= 0) R.string.player_seek_forward_n else R.string.player_seek_back_n,
            seconds,
        ))
        handler.removeCallbacks(hideHud)
        handler.postDelayed(hideHud, 650)
        flashSeekPulse(deltaMs >= 0)
    }

    private fun flashSeekPulse(forward: Boolean) {
        if (controlsVisible || !Ui.motionEnabled(this) || seekStepMs != 10_000L) return
        val pulse = if (forward) seekPulseRight else seekPulseLeft
        pulse.animate().cancel()
        pulse.visibility = View.VISIBLE
        pulse.alpha = 0f
        pulse.animate().alpha(1f).setDuration(110).withEndAction {
            pulse.animate().alpha(0f).setDuration(220).withEndAction {
                pulse.visibility = View.GONE
            }.start()
        }.start()
    }

    private fun chromeButton(icon: String, description: Int, size: Int = if (isTv) 30 else 25, action: () -> Unit) =
        FpIconView(this).apply {
            setIcon(icon, size, Color.WHITE)
            videoShadow()
            contentDescription = getString(description)
            isFocusable = true
            setOnClickListener { action() }
            FocusHelper.attach(this, 1.16f)
        }

    private fun buildTopBar(): LinearLayout {
        val bar = Ui.row(this).apply {
            clipChildren = false
            clipToPadding = false
            background = Ui.scrim(intArrayOf(0xD3070D18.toInt(), 0x77070D18, Color.TRANSPARENT))
        }
        val hit = dp(if (isTv) 60 else 48)
        bar.addView(chromeButton(FpIcons.arrow_back, R.string.action_back) { finish() }, Ui.lp(hit, hit))
        val titles = Ui.column(this)
        titleView = Ui.text(this, title.ifBlank { getString(R.string.action_play) }, if (isTv) 20f else 16f, Color.WHITE, bold = true, maxLines = 1)
        titleView.videoShadow()
        episodeView = Ui.text(this, "", if (isTv) 16f else 13f, Tokens.dark.gold, maxLines = 1).apply {
            videoShadow()
            visibility = View.GONE
        }
        titles.addView(titleView, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
        titles.addView(episodeView, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
        bar.addView(titles, Ui.lp(0, weight = 1f).apply {
            marginStart = dp(if (isTv) 14 else 2)
            marginEnd = dp(6)
        })
        speedButton = option(R.string.player_speed) { if (speedLocked) setSpeedLocked(false) else showSpeedSheet() }
        qualityButton = option(R.string.player_quality) { showQualitySheet() }
        val inset = dp(if (isTv) 12 else 4)
        for (button in listOf(speedButton, qualityButton)) {
            button.visibility = View.GONE
            button.setPadding(inset, 0, inset, 0)
            val width = if (isTv) 112 else if (button === speedButton) 56 else 68
            bar.addView(button, Ui.lp(dp(width), hit))
        }
        moreButton = chromeButton(FpIcons.more_vert, R.string.action_more) { showMoreSheet() }
        bar.addView(moreButton, Ui.lp(hit, hit))
        return bar
    }

    private fun buildTransport(): LinearLayout {
        val row = Ui.row(this, Gravity.CENTER).apply {
            clipChildren = false
            visibility = View.GONE
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        val hit = dp(if (isTv) 60 else 48)
        prevButton = chromeButton(FpIcons.skip_previous, R.string.player_previous) { playPrevious() }
        playPauseButton = chromeButton(FpIcons.play_arrow, R.string.action_play, if (isTv) 42 else 34) { togglePlay() }
        nextButton = chromeButton(FpIcons.skip_next, R.string.player_next) { playNext() }
        row.addView(prevButton, Ui.lp(hit, hit))
        row.addView(playPauseButton, Ui.lp(hit, hit))
        row.addView(nextButton, Ui.lp(hit, hit))
        return row
    }

    private fun option(label: Int, action: () -> Unit): TextView =
        Ui.text(this, getString(label), if (isTv) 19f else 15f, Color.WHITE, bold = true, maxLines = 1).apply {
            videoShadow()
            gravity = Gravity.CENTER
            minimumWidth = dp(if (isTv) 96 else 54)
            val inset = dp(if (isTv) 18 else 10)
            setPadding(inset, 0, inset, 0)
            isFocusable = true
            setOnClickListener { action() }
            FocusHelper.attach(this, 1.12f)
        }

    private fun buildBottomBar(): LinearLayout {
        val bar = Ui.row(this).apply {
            clipChildren = false
            clipToPadding = false
            isBaselineAligned = false
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            background = Ui.scrim(intArrayOf(Color.TRANSPARENT, 0x88070D18.toInt(), 0xEF070D18.toInt()))
        }
        val hit = dp(if (isTv) 60 else 48)
        transport = buildTransport()
        bar.addView(transport, Ui.lp(height = hit))
        timeView = Ui.text(this, "", if (isTv) 18f else 12f, Color.WHITE, maxLines = 1).apply {
            videoShadow()
            typeface = cn.freeplayer.mini.core.ui.FpType.numeric(context)
            fontFeatureSettings = "tnum"
            fullTimeWidth = max(dp(96), paint.measureText("000:00 / 000:00").toInt() + dp(8))
            shortTimeWidth = paint.measureText("−000:00").toInt() + dp(4)
            gravity = Gravity.CENTER
            setOnClickListener {
                showRemaining = !showRemaining
                updateTimeLabel()
                showControls()
            }
            isFocusable = false
            isClickable = false
            FocusHelper.attach(this, 1.06f)
        }
        seekBar = FpSeekBar(this).apply {
            contentDescription = getString(R.string.prism_seek)
            onFocusInvalidated = {
                if (controlsVisible && !locked) focusPlayerControl()
            }
            onSeekStart = {
                cancelHide()
                this@PlayerActivity.handler.removeCallbacks(hideHud)
                seekThumb?.hide()
            }
            onSeekPreview = { ms -> previewSeek(ms, seekBar.positionMs) }
            onSeekCancel = {
                hud.dismiss()
                seekThumb?.hide()
                if (controlsVisible && active?.isPlaying == true) scheduleHide()
            }
            onSeekEnd = { ms ->
                active?.seekTo(ms)
                updateTimeLabel()
                hud.dismiss()
                seekThumb?.hide()
                showControls()
                markHostSeek(ms)
            }
        }
        bar.addView(seekBar, Ui.lp(0, hit, 1f))
        bar.addView(timeView, Ui.lp(height = hit))
        updateTimeLabel()
        fullscreenButton = chromeButton(FpIcons.fullscreen, R.string.player_fullscreen, 30) {
            // Never rotate on entry. Only an explicit tap overrides the current device orientation.
            requestedOrientation = if (controls.width > controls.height) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            } else {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
            showControls()
        }
        bar.addView(fullscreenButton, Ui.lp(hit, hit))
        return bar
    }

    private fun fitChrome(width: Int, height: Int) {
        // Fit independently: a narrow title bar should drop speed before quality, not both at once.
        val danmakuWidth = danmakuButton?.takeIf { it.visibility == View.VISIBLE }?.layoutParams?.width ?: 0
        val titleSpace = width - controlsTop.paddingLeft - controlsTop.paddingRight -
            moreButton.layoutParams.width * 2 - danmakuWidth
        val qualityWidth = max(qualityButton.minimumWidth, kotlin.math.ceil(qualityButton.paint.measureText(
            qualityButton.text.toString(),
        )).toInt() + qualityButton.paddingLeft + qualityButton.paddingRight + dp(4))
        qualityButton.layoutParams.width = max(dp(if (isTv) 112 else 68), qualityWidth)
        val options = fitPlayerTopOptions(titleSpace, dp(80),
            if (qualityAvailable) qualityButton.layoutParams.width else 0,
            if (active != null && !isTogetherGuest()) speedButton.layoutParams.width else 0)
        val optionLostFocus = qualityButton.isFocused && !options.quality || speedButton.isFocused && !options.speed
        qualityButton.visibility = if (options.quality) View.VISIBLE else View.GONE
        speedButton.visibility = if (options.speed) View.VISIBLE else View.GONE
        if (isTv && optionLostFocus && controlsVisible && !locked) moreButton.requestFocus()

        // Android 16 no longer honors orientation requests on large displays.
        val fixedBySystem = Build.VERSION.SDK_INT >= 36 && resources.configuration.smallestScreenWidthDp >= 600
        fullscreenButton.visibility = if (isTv || isInMultiWindowMode || fixedBySystem) View.GONE else View.VISIBLE
        val available = width - controlsBottom.paddingLeft - controlsBottom.paddingRight
        var buttons = if (fullscreenButton.visibility == View.VISIBLE) 1 else 0
        if (transport.visibility == View.VISIBLE) {
            buttons++
            if (prevButton.visibility == View.VISIBLE) buttons++
            if (nextButton.visibility == View.VISIBLE) buttons++
        }
        // Retain 48 dp on a 320 dp phone. In a smaller split window, reserve enough
        // room to scrub even when all three transport buttons are present.
        val hit = if (isTv) dp(60) else ((available - dp(108)) / max(buttons, 1)).coerceIn(dp(40), dp(48))
        prevButton.layoutParams.width = hit
        playPauseButton.layoutParams.width = hit
        nextButton.layoutParams.width = hit
        fullscreenButton.layoutParams.width = hit
        val space = available - buttons * hit
        // Stable slots: a change of second or a tap to show remaining time must not move the thumb.
        val compact = space < fullTimeWidth + dp(104)
        if (compact != compactTime) {
            compactTime = compact
            displayedSecond = -1L
            updateTimeLabel()
        }
        val timeWidth = if (compact) {
            max(dp(48), shortTimeWidth).coerceAtMost(max(dp(40), space - dp(60)))
        } else fullTimeWidth
        timeView.layoutParams.width = timeWidth
        val scale = min(1f, timeWidth.toFloat() / shortTimeWidth)
        if (timeView.textScaleX != scale) timeView.textScaleX = scale
        val landscape = width > height
        val icon = if (landscape) FpIcons.fullscreen_exit else FpIcons.fullscreen
        if (icon.contentEquals(fullscreenButton.text)) return
        fullscreenButton.setIcon(icon, 30, Color.WHITE)
        fullscreenButton.contentDescription = getString(if (landscape) R.string.player_exit_fullscreen else R.string.player_fullscreen)
    }

    private fun buildLoading() {
        loadingOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(Ui.dp(this@PlayerActivity, 14), Ui.dp(this@PlayerActivity, 9), Ui.dp(this@PlayerActivity, 16), Ui.dp(this@PlayerActivity, 9))
            visibility = View.GONE
        }
        val spinner = ProgressBar(this)
        spinner.indeterminateTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
        loadingOverlay.addView(spinner, Ui.lp(Ui.dp(this, 18), Ui.dp(this, 18)).apply { rightMargin = Ui.dp(this@PlayerActivity, 8) })
        loadingText = Ui.text(this, getString(R.string.state_loading), if (isTv) 17f else 14f, Color.WHITE).apply { videoShadow() }
        loadingOverlay.addView(loadingText)
    }

    private fun buildError() {
        errorOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(Ui.dp(this@PlayerActivity, 22), Ui.dp(this@PlayerActivity, 18), Ui.dp(this@PlayerActivity, 22), Ui.dp(this@PlayerActivity, 18))
            visibility = View.GONE
        }
        errorText = Ui.text(this, "", if (isTv) 18f else 14f, Color.WHITE).apply { videoShadow() }
        errorText.gravity = Gravity.CENTER
        errorOverlay.addView(errorText)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, Ui.dp(this@PlayerActivity, 14), 0, 0)
        }
        val retry = option(R.string.action_retry) {
            // A deliberate retry restarts the automatic recovery budget.
            frozenRecoveries = 0
            retryCurrent()
        }
        row.addView(retry, Ui.lp(height = dp(if (isTv) 56 else 48)))
        errorOverlay.addView(row)
    }

    private fun applyInsets(root: View) {
        root.setOnApplyWindowInsetsListener { _, insets ->
            val compat = androidx.core.view.WindowInsetsCompat.toWindowInsetsCompat(insets)
            val cutout = compat.getInsets(androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            val nav = compat.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars())
            val left = max(cutout.left, nav.left)
            val right = max(cutout.right, nav.right)
            val top = cutout.top + dp(if (isTv) 27 else 10)
            val edge = sidePad()
            val bottomEdge = if (isTv || isTablet) edge else dp(6)
            controlsTop.setPadding(left + edge, top, right + edge, dp(10))
            controlsBottom.setPadding(left + bottomEdge, dp(12), right + bottomEdge,
                max(nav.bottom, cutout.bottom) + dp(if (isTv) 27 else 14))
            val gestures = compat.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemGestures())
            fun View.sideMargins() {
                val params = layoutParams as FrameLayout.LayoutParams
                val start = max(left + edge, gestures.left)
                val end = max(right + edge, gestures.right)
                if (params.leftMargin == start && params.rightMargin == end) return
                params.setMargins(start, 0, end, 0)
                layoutParams = params
            }
            lockButton.sideMargins()
            lockOverlay.sideMargins()
            episodesButton.sideMargins()
            val hudParams = hud.layoutParams as FrameLayout.LayoutParams
            val hudTop = top + dp(if (isTv) 86 else 64)
            if (hudParams.topMargin != hudTop) {
                hudParams.topMargin = hudTop
                hud.layoutParams = hudParams
            }
            insets
        }
        root.requestApplyInsets()
    }

    // ---------------------------------------------------------------- playback

    private fun attach(player: ExoPlayer) {
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                val safeName = PlaybackDiagnostics.sanitizeCodecIdentifier(decoderName)
                if (safeName == null) decoderNames.remove(player) else decoderNames[player] = safeName
                if (player === active) playbackDiagnostics.onDecoderInitialized(safeName)
            }

            override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
                if (player === active) playbackDiagnostics.onDroppedFrames(droppedFrames)
            }
        })
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (isFinishing || isDestroyed) return
                if (player === active) {
                    playbackDiagnostics.onBuffering(playbackState == Player.STATE_BUFFERING && player.playWhenReady && !playbackSuspended)
                    if (playbackState == Player.STATE_READY) playbackDiagnostics.onPrepared()
                    if (switching || retryTarget != null) return
                    when (playbackState) {
                        Player.STATE_BUFFERING -> showLoading(loadingText.text?.toString() ?: getString(R.string.player_buffering))
                        Player.STATE_READY -> {
                            hideLoading()
                            errorOverlay.visibility = View.GONE
                            errorShown = false
                            ended = false
                            lastActiveError = null
                            stallSinceMs = 0L
                            lastStallPosition = -1L
                            lastRenderedCount = -1
                            lastRenderedAt = android.os.SystemClock.elapsedRealtime()
                            val readyDuration = duration()
                            if (offlineMode && offlineFirstReady) {
                                offlineFirstReady = false
                                if (readyDuration > 0 && player.currentPosition >= readyDuration - 3_000L) {
                                    player.seekTo(0)
                                    ended = false
                                }
                            }
                            if (initialResumeGuard) {
                                initialResumeGuard = false
                                if (readyDuration > 0 && player.currentPosition >= readyDuration - 3_000L) {
                                    player.seekTo(0)
                                    ended = false
                                }
                            }
                            if (!userPaused && !playbackSuspended && !PlaybackBridge.pausedByUser) {
                                player.playWhenReady = true
                            }
                            updateUi()
                            saveHistory()
                        }
                        Player.STATE_ENDED -> onEnded()
                    }
                } else if (player === standby && playbackState == Player.STATE_READY) {
                    if (standbyPlan == null || player.currentMediaItem?.mediaId != mediaTag(standbyEpisodeId)) return
                    standbyPrepared = true
                    preloading = false
                    if (switching) promoteStandby()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (player !== active) return
                danmaku.setPlaying(isPlaying)
                updatePlayPause(isPlaying)
                if (isPlaying) {
                    scheduleHide()
                } else {
                    cancelHide()
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                if (player === active) updateQualityControl()
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (player === active) updateQualityControl()
            }

            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                if (player !== active) return
                playbackDiagnostics.end()
                if (mediaItem != null) beginPlaybackDiagnostics(player)
                updateQualityControl()
            }

            override fun onRenderedFirstFrame() {
                if (player === standby && standbyPlan != null) standbyRendered = true
                if (player !== active) return
                firstFrameRendered = true
                playbackDiagnostics.onFirstFrame()
                updateQualityControl()
                lastRenderedCount = player.videoDecoderCounters?.renderedOutputBufferCount ?: -1
                lastRenderedAt = android.os.SystemClock.elapsedRealtime()
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                if (player === active || player === standby) {
                    applyAudioBoost(player, audioSessionId)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (isFinishing || isDestroyed) return
                if (player === active) {
                    playbackDiagnostics.onError(PlaybackHealth.classify(error.errorCode))
                    lastActiveError = error
                    if (switching || retryTarget != null) return
                    if (offlineMode) {
                        showPlaybackError(error)
                        return
                    }
                    if (!errorShown && refreshActivePlan(player, error)) return
                    if (isDecoderError(error) && !errorShown) {
                        if (!softwareFallback && restartWithSoftwareDecoder()) return
                        if (retryWithAnotherStream()) return
                    }
                    showPlaybackError(error)
                } else if (player === standby && standbyPlan != null) {
                    val target = handoff.consume(player.currentMediaItem?.mediaId)
                    val failedStream = standbyStream
                    val publicOnly = standbyPlan?.directPlayback == null && source?.record?.kind == SourceKind.LOCAL_JS
                    clearStandbyState()
                    if (target == null) return // A speculative preload failed; the active picture is unaffected.
                    handler.removeCallbacks(switchTimeout)
                    if (target.quality && canKeepActive()) {
                        hideLoading()
                        FpToast.show(this@PlayerActivity, getString(R.string.player_switch_quality_failed))
                    } else if (refreshBudget.tryAcquireForMedia(failedStream, publicOnly, error)) {
                        startEpisode(target.id, target.index, target.position, startPaused = target.paused,
                            refresh = true, publicOnly = publicOnly)
                    } else {
                        failRequest(target, error.friendlyMessage())
                    }
                }
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                if (player === active) {
                    lastSamplePosition = -1L
                    lastRenderedPosition = -1L
                    danmaku.setTime(newPosition.positionMs)
                    updateProgress()
                }
            }
        })
    }

    private fun playbackSpeed(): Float = if (speedLocked) 2f else speed

    private data class SkipRule(val enabled: Boolean, val introMs: Long, val outroMs: Long)

    private fun skipRule(): SkipRule? {
        // A room guest follows the host's position, including whether the host
        // chose to skip; local skip settings must not fight that sync.
        if (together?.isActive == true && together?.isHost == false) return null
        // Skip intro/outro is a series/movie feature; short-drama feed keeps
        // its own swipe flow and never gets this behaviour.
        if (source?.isShortDramaHome() != false) return null
        val sourceKey = source?.record?.id ?: sourceId
        val series = container.skip.get(sourceKey, itemId)
        if (series != null) return SkipRule(series.enabled, series.introMs, series.outroMs)
        val s = container.settings.settings.value
        return SkipRule(s.skipIntroOutro, s.skipIntroSec * 1000L, s.skipOutroSec * 1000L)
    }

    private fun adjustStartForSkip(positionMs: Long, targetPlan: MediaPlan?): Long {
        val rule = skipRule() ?: return positionMs
        if (!rule.enabled) return positionMs
        val total = targetPlan?.durationMs ?: 0L
        if (rule.introMs > 0 && (total <= 0 || rule.introMs < total) && positionMs < rule.introMs) {
            return rule.introMs
        }
        val segments = targetPlan?.skipSegments.orEmpty()
        val segment = segments.firstOrNull {
            (it.isOpening || it.isMiddle) && !it.isToEnd && it.contains(positionMs)
        } ?: return positionMs
        return maxOf(positionMs, segment.endMs)
    }

    private fun maybeAutoSkip(player: Player) {
        if (endingHandled || switching) return
        if (!player.isPlaying) return
        val rule = skipRule() ?: return
        if (!rule.enabled) return
        val total = duration()
        if (total <= 0) return
        val position = player.currentPosition
        if (rule.outroMs > 0 && rule.outroMs < total && position >= total - rule.outroMs) {
            skipOutro()
            return
        }
        val segments = plan?.skipSegments.orEmpty()
        val ending = segments.firstOrNull { it.isEnding && it.contains(position) }
        if (ending != null) {
            if (ending.isToEnd) {
                skipOutro()
            } else {
                player.seekTo(ending.endMs)
                showSkipNotice(getString(R.string.skip_outro_notice))
            }
            return
        }
        val segment = segments.firstOrNull {
            (it.isMiddle || it.isOpening) && !it.isToEnd && it.contains(position)
        } ?: return
        val key = "${segment.type}:${segment.startMs}:${segment.endMs}"
        if (key == lastSkippedSegment) return
        lastSkippedSegment = key
        player.seekTo(segment.endMs)
        showSkipNotice(
            getString(
                if (segment.isOpening) R.string.skip_intro_notice else R.string.skip_middle_notice,
            ),
        )
    }

    private fun skipOutro() {
        if (endingHandled) return
        endingHandled = true
        showSkipNotice(getString(R.string.skip_outro_notice))
        val next = nextEpisode()
        if (next != null) {
            playNext()
        } else {
            active?.seekTo(duration())
        }
    }

    private fun showSkipNotice(message: String) {
        hud.notice(message)
        handler.removeCallbacks(hideHud)
        handler.postDelayed(hideHud, 1_300)
    }

    private fun dataSaverActive(): Boolean = container.settings.dataSaverActive()

    private fun setSpeedLocked(locked: Boolean, announce: Boolean = true) {
        if (isTogetherGuest()) {
            if (locked) denyGuestControl()
            return
        }
        speedLocked = locked
        val target = playbackSpeed()
        active?.setPlaybackSpeed(target)
        standby?.setPlaybackSpeed(target)
        updateSpeedLockBadge()
        if (announce) {
            hud.notice(getString(if (locked) R.string.speed_locked_toast else R.string.speed_unlocked_toast))
            handler.removeCallbacks(hideHud)
            handler.postDelayed(hideHud, 1_600)
        }
    }

    private fun updateSpeedLockBadge() {
        if (!::speedButton.isInitialized) return
        val value = formatSpeed(playbackSpeed())
        speedButton.text = value
        speedButton.contentDescription = if (speedLocked) getString(R.string.speed_lock_badge) + ", " + getString(R.string.player_unlock)
            else getString(R.string.player_speed) + ", " + value
    }

    private fun startEpisode(
        targetEpisodeId: String,
        index: Int,
        startMs: Long,
        initial: Boolean = false,
        startPaused: Boolean = false,
        refresh: Boolean = false,
        publicOnly: Boolean = false,
    ) {
        if (source == null || isFinishing || isDestroyed) return
        if (!initial && !refresh && handoff.pending?.id == targetEpisodeId && handoff.pending?.quality == false) return
        pendingNextSwipe = false
        qualitySheet?.dismiss()
        val target = EpisodeHandoff.Target(targetEpisodeId, index, startMs.coerceAtLeast(0), startPaused)
        playJob?.cancel()
        cancelPreload()
        cancelHandoff()
        if (!refresh) refreshBudget = PlaybackRefreshBudget()
        retryTarget = null
        errorShown = false
        errorOverlay.visibility = View.GONE
        standbySkipNotice = ""
        if (!initial) {
            beginHandoff(target)
            if (!refresh && standbyIsPreload && standbyPrepared && standbyEpisodeId == target.id &&
                standby?.playbackState == Player.STATE_READY && standby?.currentMediaItem?.mediaId == mediaTag(target.id) &&
                standbyPlan != null && standbyStream != null &&
                EpisodeHandoff.usableUntil(standbyExpiryMs, System.currentTimeMillis())) {
                val adjusted = adjustStartForSkip(target.position, standbyPlan)
                if (adjusted != target.position) standbySkipNotice = getString(R.string.skip_intro_notice)
                handoff.arm(target, mediaTag(target.id))
                promoteStandby(adjusted)
                return
            }
        }
        clearStandbyState()
        standby?.stop()
        standby?.clearMediaItems()
        if (initial) showLoading(getString(R.string.state_loading))
        else showLoadingDelayed(getString(R.string.state_loading))
        playJob = lifecycleScope.launch {
            val resolved = try {
                resolvePlan(target.id, refresh, publicOnly)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                if (isFinishing || isDestroyed || (!initial && target !== handoff.pending)) return@launch
                val transient = e.isRetryablePlaybackFailure()
                if (transient && refreshBudget.tryAcquire()) {
                    delay(250)
                    startEpisode(target.id, index, target.position, initial, startPaused,
                        refresh = true, publicOnly = publicOnly)
                    return@launch
                }
                val sourceError = e as? SourceException
                val accessStatus = sourceError?.playAccessStatus()
                val message = when {
                    accessStatus == 401 && sourceError?.kind == SourceException.Kind.BUSINESS ->
                        getString(R.string.login_required)
                    accessStatus != null -> "视频访问受限"
                    transient -> getString(R.string.player_error_network)
                    else -> getString(R.string.error_no_player)
                }
                failRequest(target, message)
                return@launch
            }
            ensureActive()
            if (isFinishing || isDestroyed || (!initial && target !== handoff.pending)) return@launch
            if (resolved == null) {
                failRequest(target, getString(R.string.error_no_player))
                return@launch
            }
            val (newPlan, newStream) = resolved
            val start = adjustStartForSkip(target.position, newPlan)
            val mediaId = mediaTag(target.id)
            if (initial) {
                val player = active ?: return@launch
                userPaused = startPaused
                ended = false
                endingHandled = false
                lastSkippedSegment = ""
                if (!refresh) failedStreamUrls.clear()
                plan = newPlan
                stream = newStream
                setThumbPlan(newPlan)
                episodeId = target.id
                episodeIndex = index
                nextFromPlan = newPlan.nextEpisodeId
                resetFrozenWatch()
                player.volume = playbackVolume
                player.playWhenReady = !userPaused && !playbackSuspended && !PlaybackBridge.pausedByUser
                player.setPlaybackSpeed(playbackSpeed())
                player.applyVideoQualityPreference(streamHeight = newStream.height)
                container.playback.setOnlineMedia(player, newPlan, newStream, mediaId, start)
                player.prepare()
                if (start != target.position) showSkipNotice(getString(R.string.skip_intro_notice))
                resumePending = 0
                updateEpisodeUi()
                updateQualityControl()
                loadDanmaku()
                applyAudioBoostAll()
            } else {
                val player = standby ?: return@launch failRequest(target, getString(R.string.player_error))
                standbyEpisodeId = target.id
                standbyPlan = newPlan
                standbyStream = newStream
                if (start != target.position) standbySkipNotice = getString(R.string.skip_intro_notice)
                player.volume = 0f
                player.playWhenReady = false
                player.setPlaybackSpeed(playbackSpeed())
                player.applyVideoQualityPreference(streamHeight = newStream.height)
                container.playback.setOnlineMedia(player, newPlan, newStream, mediaId, start)
                handoff.arm(target, mediaId)
                player.prepare()
            }
        }
    }

    private suspend fun resolvePlan(
        targetEpisodeId: String,
        refresh: Boolean = false,
        publicOnly: Boolean = false,
    ): Pair<MediaPlan, Stream>? {
        val adapter = source ?: return null
        val request = PlayRequest(
            itemId = itemId,
            episodeId = targetEpisodeId,
            quality = "auto",
            maxHeight = qualityMaxHeight,
            skipWarm = refresh,
            preview = false,
            contentType = itemContentType,
        )
        var plan = adapter.play(request)
        kotlin.coroutines.coroutineContext.ensureActive()
        var chosen = container.playback.chooseStream(plan, qualityMaxHeight, publicOnly) ?: return null
        // Local JS has no transcode operation; sending the same play request again is not a codec fallback.
        if (adapter.record.kind != SourceKind.LOCAL_JS && !container.playback.isCodecSupported(chosen.codec)) {
            val remux = try {
                adapter.play(request.copy(transcode = true))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: SourceException) {
                if (e.playAccessStatus() != null) throw e
                null
            } catch (e: Exception) {
                null
            }
            val remuxStream = remux?.let { container.playback.chooseStream(it, qualityMaxHeight, publicOnly) }
            if (remuxStream != null) {
                kotlin.coroutines.coroutineContext.ensureActive()
                plan = remux
                chosen = remuxStream
            }
        }
        return plan to chosen
    }

    private fun cancelPreload() {
        preloadToken++
        preloadJob?.cancel()
        preloadJob = null
        preloading = false
    }

    private fun discardBackgroundPreload() {
        cancelPreload()
        // An armed handoff owns the standby decoder and must keep its READY callback.
        if (!standbyIsPreload || switching) return
        clearStandbyState()
        standby?.stop()
        standby?.clearMediaItems()
    }

    private fun clearStandbyState() {
        standbyPlan = null
        standbyStream = null
        standbyEpisodeId = ""
        standbyPrepared = false
        standbyIsPreload = false
        standbyExpiryMs = 0L
        standbyRendered = false
        standbySkipNotice = ""
        standbyUserQuality = null
    }

    /** Consume ownership before touching either player: seek/prepare may emit READY again. */
    private fun promoteStandby(preloadedStart: Long = 0L) {
        val incoming = standby ?: return
        val outgoing = active ?: return
        val from = activeView ?: return
        val to = standbyView ?: return
        val newPlan = standbyPlan ?: return
        val newStream = standbyStream ?: return
        val target = handoff.consume(incoming.currentMediaItem?.mediaId) ?: return
        handler.removeCallbacks(switchTimeout)
        if (newPlan.directPlayback != null && newPlan.isExpired(skewMs = 0L)) {
            incoming.stop()
            incoming.clearMediaItems()
            clearStandbyState()
            if (target.quality && canKeepActive()) {
                hideLoading()
                FpToast.show(this, getString(R.string.player_switch_quality_failed))
            } else if (!target.quality && refreshBudget.tryAcquire()) {
                startEpisode(target.id, target.index, target.position, startPaused = target.paused, refresh = true)
            } else {
                failRequest(target, getString(R.string.error_no_player))
            }
            return
        }
        val notice = standbySkipNotice
        val alreadyRendered = standbyRendered
        val prewarmed = standbyIsPreload && standbyPrepared
        val committedHeight = standbyUserQuality
        clearStandbyState()
        active = incoming
        standby = outgoing
        activeView = to
        standbyView = from
        episodeId = target.id
        episodeIndex = target.index
        plan = newPlan
        stream = newStream
        setThumbPlan(newPlan)
        if (committedHeight != null) commitQuality(committedHeight, invalidatePreload = false)
        nextFromPlan = newPlan.nextEpisodeId
        if (!target.quality) userPaused = target.paused
        PlaybackBridge.pausedByUser = userPaused
        ended = false
        errorShown = false
        lastActiveError = null
        if (!target.quality) {
            frozenRecoveries = 0
            failedStreamUrls.clear()
            endingHandled = false
            lastSkippedSegment = ""
        }
        resetFrozenWatch()
        // A paused preloaded decoder may already have delivered its only first-frame callback.
        firstFrameRendered = alreadyRendered || (incoming.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
        playbackDiagnostics.end()
        beginPlaybackDiagnostics(incoming, prepared = prewarmed)
        playbackDiagnostics.onPrepared()
        if (firstFrameRendered && to.player === incoming) playbackDiagnostics.onFirstFrame()
        if (to.player !== incoming) to.player = incoming
        outgoing.volume = 0f
        outgoing.playWhenReady = false
        if (target.quality) {
            // The outgoing stream may have advanced or been scrubbed during prepare.
            val latest = outgoing.currentPosition.coerceAtLeast(0)
            if (kotlin.math.abs(latest - incoming.currentPosition) >= 250L) incoming.seekTo(latest)
        } else if (preloadedStart > 0L) incoming.seekTo(preloadedStart)
        from.alpha = 0f
        to.alpha = 1f
        incoming.volume = playbackVolume
        incoming.setPlaybackSpeed(playbackSpeed())
        incoming.playWhenReady = !userPaused && !playbackSuspended && !PlaybackBridge.pausedByUser
        outgoing.stop()
        outgoing.clearMediaItems()
        hideLoading()
        updateUi()
        if (notice.isNotEmpty()) showSkipNotice(notice)
        saveHistory(forceCloud = true)
        loadDanmaku()
        applyAudioBoostAll()
        schedulePreload()
        if (isTv && controlsVisible) focusPlayerControl()
    }

    private fun failRequest(target: EpisodeHandoff.Target, message: String) {
        cancelHandoff()
        clearStandbyState()
        retryTarget = target
        errorShown = true
        active?.pause()
        showError(message)
    }

    private fun sidePad(): Int = Ui.dp(this, when { isTv -> 48; isTablet -> 36; else -> 14 })

    private fun mediaTag(id: String) = "${source?.record?.id.orEmpty()}|$itemId|$id"

    private fun beginPlaybackDiagnostics(player: ExoPlayer, prepared: Boolean = false) {
        lastSamplePosition = -1L
        lastSampleFrames = -1
        playbackDiagnostics.begin(prepared)
        playbackDiagnostics.onDecoderInitialized(decoderNames[player])
    }

    private fun samplePlaybackDiagnostics(player: ExoPlayer) {
        val expected = player.playWhenReady && !playbackSuspended && !seekBar.dragging && !switching &&
            !errorShown && player.playbackState in Player.STATE_BUFFERING..Player.STATE_READY
        val position = player.currentPosition
        val previous = lastSamplePosition
        val frames = player.videoDecoderCounters?.renderedOutputBufferCount ?: -1
        val previousFrames = lastSampleFrames
        lastSampleFrames = if (expected) frames else -1
        lastSamplePosition = if (expected) position else -1L
        playbackDiagnostics.onBuffering(expected && player.playbackState == Player.STATE_BUFFERING)
        val size = player.videoSize
        playbackDiagnostics.onSample(
            width = size.width,
            height = size.height,
            bufferedAheadMs = (player.bufferedPosition - position).coerceAtLeast(0L),
            supportedChoices = diagnosticChoices,
            playbackExpected = expected,
            positionAdvanced = if (expected && previous >= 0L) position > previous else null,
            framesAdvanced = if (expected && previousFrames >= 0 && frames >= previousFrames) frames > previousFrames else null,
        )
    }

    private fun startTicker() {
        ticker?.cancel()
        ticker = lifecycleScope.launch {
            while (true) {
                val player = active
                if (player != null) {
                    val pos = player.currentPosition.coerceAtLeast(0)
                    danmaku.setTime(pos)
                    updateProgress()
                    maybeAutoSkip(player)
                    if (System.currentTimeMillis() - lastHistorySave > 5000) saveHistory()
                    maybePreloadNext(player)
                    samplePlaybackDiagnostics(player)
                    watchStalledBuffer(player)
                    watchFrozenVideo(player)
                }
                delay(400)
            }
        }
    }

    private fun refreshActivePlan(player: ExoPlayer, error: PlaybackException? = null): Boolean {
        val publicOnly = plan?.directPlayback == null && source?.record?.kind == SourceKind.LOCAL_JS
        if (!refreshBudget.tryAcquireForMedia(stream, publicOnly, error)) return false
        playbackDiagnostics.onRetry()
        startEpisode(episodeId, episodeIndex, player.currentPosition.coerceAtLeast(0),
            initial = true, startPaused = userPaused, refresh = true, publicOnly = publicOnly)
        return true
    }

    /** After 20 s stalled, share the same one-shot refresh as explicit playback errors. */
    private fun watchStalledBuffer(player: ExoPlayer) {
        if (offlineMode || userPaused || switching || errorShown || playJob?.isActive == true) {
            stallSinceMs = 0L
            lastStallPosition = -1L
            return
        }
        if (player.playbackState != Player.STATE_BUFFERING) {
            stallSinceMs = 0L
            lastStallPosition = -1L
            return
        }
        val now = android.os.SystemClock.elapsedRealtime()
        val pos = player.currentPosition.coerceAtLeast(0)
        if (pos != lastStallPosition) {
            lastStallPosition = pos
            stallSinceMs = now
            return
        }
        if (stallSinceMs == 0L) {
            stallSinceMs = now
            return
        }
        if (now - stallSinceMs >= 20_000L) {
            stallSinceMs = now
            // A healthy buffer with stuck renderers is not a reason to fetch the same URL again.
            val bufferedAhead = (player.bufferedPosition - pos).coerceAtLeast(0L)
            if (bufferedAhead >= PlaybackHealth.RENDERER_BUFFER_MS && player.videoFormat?.sampleMimeType?.startsWith("video/") == true) {
                recoverFrozenFrame(player, "buffered video did not start")
            } else if (refreshActivePlan(player)) {
                Log.w("FPPlayer", "stalled in buffer for 20s at $pos ms; refreshing plan")
            } else {
                showError(getString(R.string.player_stalled))
                errorShown = true
            }
        }
    }

    /**
     * STATE_BUFFERING is not the only failure mode. Some TV decoders/Texture
     * surfaces enter READY, keep advancing the audio clock, but stop producing
     * video frames; the UI then shows one frozen frame forever. Poll the
     * renderer's rendered-buffer counter and recover by rebinding the surface,
     * then by resolving a fresh stream, then by surfacing an error.
     */
    private fun watchFrozenVideo(player: ExoPlayer) {
        if (offlineMode || userPaused || switching || errorShown || playJob?.isActive == true ||
            !player.playWhenReady || player.playbackState != Player.STATE_READY
        ) {
            lastRenderedAt = android.os.SystemClock.elapsedRealtime()
            lastRenderedPosition = -1L
            return
        }
        val format = player.videoFormat
        if (format == null || format.sampleMimeType?.startsWith("video/") != true) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (!firstFrameRendered) {
            if (now - lastRenderedAt >= 8_000L) recoverFrozenFrame(player, "first frame timeout")
            return
        }
        val count = player.videoDecoderCounters?.renderedOutputBufferCount ?: return
        val position = player.currentPosition
        lastRenderedPosition = position
        if (lastRenderedCount < 0 || count != lastRenderedCount) {
            if (lastRenderedCount >= 0 && count > lastRenderedCount) frozenRecoveries = 0
            lastRenderedCount = count
            lastRenderedAt = now
            return
        }
        if (now - lastRenderedAt < 6_000L) return
        recoverFrozenFrame(player, "rendered frame counter stuck at $count")
    }

    private fun resetFrozenWatch() {
        firstFrameRendered = false
        lastRenderedCount = -1
        lastRenderedPosition = -1L
        lastRenderedAt = android.os.SystemClock.elapsedRealtime()
    }

    private fun recoverFrozenFrame(player: ExoPlayer, reason: String) {
        if (player !== active || switching || errorShown) return
        lastRenderedAt = android.os.SystemClock.elapsedRealtime()
        Log.w("FPPlayer", "frozen video: $reason")
        when {
            frozenRecoveries == 0 -> {
                frozenRecoveries++
                playbackDiagnostics.onFallback()
                rebindVideoSurface()
            }
            frozenRecoveries == 1 && refreshActivePlan(player) -> frozenRecoveries++
            else -> {
                errorShown = true
                showError(getString(R.string.player_frozen))
            }
        }
    }

    private fun rebindVideoSurface() {
        val view = activeView ?: return
        val player = active ?: return
        val wasPlaying = player.playWhenReady
        view.player = null
        handler.postDelayed({
            if (active === player && !isFinishing && !isDestroyed) {
                view.player = player
                if (wasPlaying && !userPaused && !playbackSuspended) player.playWhenReady = true
            }
        }, 150)
    }

    // Switching may continue during background playback when the progress ticker is paused.
    private val switchTimeout = Runnable {
        if (!isFinishing && !isDestroyed && handoff.timedOut(android.os.SystemClock.elapsedRealtime())) {
            abortStuckSwitch()
        }
    }

    private fun beginHandoff(target: EpisodeHandoff.Target) {
        handler.removeCallbacks(switchTimeout)
        handoff.begin(target, android.os.SystemClock.elapsedRealtime())
        handler.postDelayed(switchTimeout, EpisodeHandoff.TIMEOUT_MS)
    }

    private fun cancelHandoff() {
        handler.removeCallbacks(switchTimeout)
        handoff.cancel()
    }

    private fun canKeepActive(): Boolean {
        val player = active ?: return false
        return lastActiveError == null && player.playerError == null &&
            (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)
    }

    private fun abortStuckSwitch() {
        val target = handoff.cancel() ?: return
        playJob?.cancel()
        clearStandbyState()
        standby?.stop()
        standby?.clearMediaItems()
        if (target.quality && canKeepActive()) {
            hideLoading()
            showControls()
            FpToast.show(this, getString(R.string.player_switch_quality_failed))
        } else failRequest(target, getString(R.string.player_error_network))
    }

    private fun focusPlayerControl() {
        if (!isTv) return
        if (errorOverlay.isShown) {
            errorOverlay.requestFocus()
        } else if (playPauseButton.isShown) {
            playPauseButton.requestFocus()
        } else {
            moreButton.requestFocus()
        }
    }

    private fun updateProgress() {
        val player = active ?: return
        val duration = duration()
        seekBar.durationMs = duration
        seekBar.positionMs = player.currentPosition.coerceAtLeast(0)
        seekBar.bufferedMs = player.bufferedPosition.coerceAtLeast(0)
        updateTimeLabel()
    }

    private fun updateTimeLabel() {
        val duration = seekBar.durationMs
        if (timeView.isClickable != (duration > 0)) {
            val restoreFocus = timeView.isFocused && duration <= 0
            timeView.isClickable = duration > 0
            timeView.isFocusable = duration > 0
            if (restoreFocus && controlsVisible && !locked) focusPlayerControl()
        }
        val position = if (showRemaining) (duration - seekBar.positionMs).coerceAtLeast(0) else seekBar.positionMs
        val end = if (showRemaining) -1L else duration / 1000
        if (displayedSecond == position / 1000 && displayedDuration == end) return
        displayedSecond = position / 1000
        displayedDuration = end
        val stamp = format(position)
        val label = if (showRemaining) getString(R.string.player_remaining, stamp) else "$stamp / ${format(duration)}"
        timeView.contentDescription = label
        timeView.text = when {
            !compactTime -> label
            showRemaining -> "−$stamp"
            else -> stamp
        }
    }

    private fun previewSeek(target: Long, startPosition: Long = seekBar.positionMs) {
        val total = duration()
        hud.preview(target, startPosition, total)
        seekThumb?.show(target, total)
    }

    private fun setThumbPlan(newPlan: MediaPlan?) {
        val strip = newPlan?.thumbs
        if (strip?.url == thumbStrip?.url) return
        thumbStrip = strip
        thumbJob?.cancel()
        thumbJob = null
        seekThumb?.setStrip(strip, null)
        if (strip == null) return
        thumbJob = lifecycleScope.launch {
            val bitmap = runCatching {
                val request = ImageRequest.Builder(this@PlayerActivity)
                    .data(strip.url)
                    .allowHardware(false)
                    .build()
                (this@PlayerActivity.imageLoader.execute(request).drawable as? BitmapDrawable)?.bitmap
            }.getOrNull()
            if (thumbStrip?.url != strip.url) return@launch
            seekThumb?.setStrip(strip, bitmap)
        }
    }

    private fun duration(): Long {
        val player = active ?: return plan?.durationMs ?: 0
        val d = player.duration
        return if (d == C.TIME_UNSET || d <= 0) plan?.durationMs ?: 0 else d
    }

    /** A completed episode must restart from 0 instead of opening at the end. */
    private fun resumePosition(entry: cn.freeplayer.mini.core.storage.LibraryEntry?): Long {
        val item = entry ?: return 0L
        val pos = item.positionMs.coerceAtLeast(0L)
        if (item.durationMs > 0 && pos >= item.durationMs - 3_000L) return 0L
        return pos
    }

    private fun updateUi() {
        val guest = isTogetherGuest()
        updateSpeedLockBadge()
        updateDanmakuButton(container.settings.settings.value.danmakuEnabled)
        // A room guest watches only: episode, play/pause and progress belong to
        // the host. Quality/brightness/volume/danmaku remain local controls.
        updateTransport()
        episodesButton.visibility = if (canChooseEpisode()) View.VISIBLE else View.GONE
        updateQualityControl()
        controls.requestLayout()
        seekBar.interactive = !guest
        updatePlayPause(active?.isPlaying == true)
        updateEpisodeUi()
        updateProgress()
    }

    private fun updateEpisodeUi() {
        val ep = episodes.firstOrNull { it.id == episodeId }
        val label = ep?.displayTitle
            ?: offlineStorageTitle.takeIf { it.isNotBlank() }
            ?: if (episodeIndex > 0) getString(R.string.player_episode_title, episodeIndex) else ""
        titleView.text = title.ifBlank { label.ifBlank { getString(R.string.action_play) } }
        episodeView.text = label
        episodeView.visibility = if (label.isNotBlank() && label != titleView.text.toString()) View.VISIBLE else View.GONE
        episodeAdapter.setCurrent(episodeId)
        PlaybackBridge.player = active
        PlaybackBridge.title = title
        PlaybackBridge.subtitle = label
        PlaybackBridge.cover = cover
        PlaybackBridge.sourceId = source?.record?.id.orEmpty()
        PlaybackBridge.itemId = itemId
        PlaybackBridge.episodeId = episodeId
        PlaybackBridge.episodeIndex = episodeIndex
        refreshEpisodeContext()
    }

    private fun updatePlayPause(isPlaying: Boolean) {
        val icon = if (isPlaying) FpIcons.pause else FpIcons.play_arrow
        if (!icon.contentEquals(playPauseButton.text)) playPauseButton.setIcon(icon, if (isTv) 42 else 34, Color.WHITE)
        playPauseButton.contentDescription = getString(if (isPlaying) R.string.action_pause else R.string.action_play)
    }

    private fun togglePlay() {
        if (isTogetherGuest()) {
            denyGuestControl()
            return
        }
        val player = active ?: return
        if (player.playbackState == Player.STATE_ENDED) {
            player.seekTo(0)
            player.playWhenReady = true
            userPaused = false
        } else if (player.isPlaying) {
            player.playWhenReady = false
            userPaused = true
            showControls()
        } else {
            player.playWhenReady = true
            userPaused = false
            scheduleHide()
        }
        PlaybackBridge.pausedByUser = userPaused
        updatePlayPause(player.isPlaying)
    }

    private fun onEnded() {
        if (switching || errorShown) return
        ended = true
        updatePlayPause(false)
        saveHistory(forceCloud = true)
        if (isTogetherGuest()) {
            // The host owns episode changes; the next broadcast will start the
            // next episode on every guest without a local decoder race.
            showControls()
            return
        }
        if (!dataSaverActive() &&
            container.settings.settings.value.autoNext && hasNext()
        ) {
            // Do not wake a hidden chrome just because the next episode starts.
            playNext()
        } else {
            showControls()
        }
    }

    private fun maybePreloadNext(player: Player) {
        if (switching || standbyPrepared || playJob?.isActive == true || errorShown) return
        val d = duration()
        if (d <= 0) return
        val remaining = d - player.currentPosition
        if (remaining in 1..90_000) schedulePreload()
    }

    private fun schedulePreload() {
        if (switching || active == null || preloading || offlineMode || errorShown || isFinishing || playbackSuspended) return
        // Guests already use one decoder for the synced episode and receive a
        // host state every second; preloading the next episode on a tablet
        // steals decoder/network headroom and shows up as dropped frames.
        if (isTogetherGuest()) return
        if (dataSaverActive()) return
        if (!container.settings.settings.value.preload) return
        if (container.settings.settings.value.wifiOnlyPreload &&
            !cn.freeplayer.mini.core.net.NetworkState.isUnmetered(this)
        ) return
        if (standbyPrepared) return
        val next = nextEpisode() ?: return
        if (standbyEpisodeId == next.first.id && standbyIsPreload) return
        val now = System.currentTimeMillis()
        if (now - lastPreloadAttempt < 10_000) return
        lastPreloadAttempt = now
        preloading = true
        val token = ++preloadToken
        preloadJob?.cancel()
        preloadJob = lifecycleScope.launch {
            try {
            val resolved = try {
                resolvePlan(next.first.id)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                null // Defer speculative failures to a fresh foreground request.
            } ?: return@launch
            ensureActive()
            if (token != preloadToken || switching) return@launch
            val player = standby ?: return@launch
            standbyEpisodeId = next.first.id
            standbyIsPreload = true
            standbyPlan = resolved.first
            standbyStream = resolved.second
            standbyExpiryMs = resolved.first.expiryEpochMs()
            standbyRendered = false
            standbyPrepared = false
            player.stop()
            player.clearMediaItems()
            player.applyVideoQualityPreference(streamHeight = resolved.second.height)
            container.playback.setOnlineMedia(player, resolved.first, resolved.second, mediaTag(next.first.id))
            player.volume = 0f
            player.playWhenReady = false
            player.setPlaybackSpeed(playbackSpeed())
            player.prepare()
            } finally {
                if (preloadToken == token) preloading = false
            }
        }
    }

    private fun nextEpisode(): Pair<Episode, Int>? {
        // Episode lists are not guaranteed to be in broadcast order (some
        // gateways return newest first); EpisodeOrder makes next/previous
        // follow the episode number instead of the wire position.
        val next = EpisodeOrder.next(episodes, episodeId, episodeIndex, nextFromPlan) ?: return null
        return next to next.index
    }

    private fun hasNext(): Boolean = nextEpisode() != null

    private fun previousEpisode(): Episode? =
        EpisodeOrder.previous(episodes, episodeId, episodeIndex)

    private fun hasPrevious(): Boolean = previousEpisode() != null

    private fun isTogetherGuest(): Boolean =
        together?.isActive == true && together?.isHost == false

    private fun denyGuestControl(messageRes: Int = R.string.together_host_controls_play) {
        val now = System.currentTimeMillis()
        if (now - togetherDeniedAt < 1_500L) return
        togetherDeniedAt = now
        FpToast.show(this, getString(messageRes))
    }

    private fun resetTogetherFollowState() {
        togetherStateInitialized = false
        lastRemoteSeekAt = 0L
        lastTogetherSeekAt = 0L
        pendingTogetherSeekMs = -1L
        togetherHostEpisodeId = ""
        pendingTogetherSpeed = null
        hostSeekAt = 0L
    }

    /** Free the standby decoder when a preloading viewer joins a room. */
    private fun releaseGuestPreload() {
        if (!isTogetherGuest() || guestPreloadReleased || switching) return
        guestPreloadReleased = true
        cancelPreload()
        standbyPrepared = false
        standbyIsPreload = false
        standbyEpisodeId = ""
        standbyPlan = null
        standbyStream = null
        standby?.stop()
        standby?.clearMediaItems()
    }

    private fun playNext() {
        if (isTogetherGuest()) {
            denyGuestControl(R.string.together_host_controls_episode)
            return
        }
        val next = nextEpisode()
        if (next != null) {
            playResolvedNext(next)
            return
        }
        if (episodesLoaded || episodeCursor.isEmpty()) return
        pendingNextSwipe = true
        if (loadingMoreEpisodes) {
            // The background loader is already running; continue as soon as
            // the remaining pages arrive instead of dropping this swipe.
            return
        }
        lifecycleScope.launch { loadRemainingEpisodes() }
    }

    private fun playResolvedNext(next: Pair<Episode, Int>) {
        startEpisode(next.first.id, next.second, 0)
    }

    private fun playPrevious() {
        if (isTogetherGuest()) {
            denyGuestControl(R.string.together_host_controls_episode)
            return
        }
        val previous = previousEpisode() ?: return
        startEpisode(previous.id, previous.index, 0)
    }

    /**
     * Movie/series streams are often mastered far quieter than the vertical
     * short-drama feed. Auto mode adds a mild +4 dB boost for series only;
     * short drama stays untouched so its loudness is not doubled.
     */
    private fun audioBoostGainMb(): Int {
        return when (container.settings.settings.value.audioBoost) {
            0 -> 0
            1 -> 400
            2 -> 800
            else -> if (source?.isShortDramaHome() == true) 0 else 400
        }
    }

    private fun applyAudioBoost(player: ExoPlayer, sessionId: Int = player.audioSessionId) {
        if (sessionId <= 0 || sessionId == C.AUDIO_SESSION_ID_UNSET) return
        val gain = audioBoostGainMb()
        if (gain <= 0) {
            audioEnhancers.remove(player)?.let { enhancer ->
                runCatching {
                    enhancer.enabled = false
                    enhancer.release()
                }
            }
            enhancerSessions.remove(player)
            return
        }
        if (enhancerSessions[player] != sessionId) {
            audioEnhancers.remove(player)?.let { runCatching { it.release() } }
            val enhancer = runCatching { LoudnessEnhancer(sessionId) }.getOrNull() ?: return
            audioEnhancers[player] = enhancer
            enhancerSessions[player] = sessionId
        }
        audioEnhancers[player]?.let { enhancer ->
            runCatching {
                enhancer.setTargetGain(gain)
                enhancer.enabled = true
            }
        }
    }

    private fun applyAudioBoostAll() {
        active?.let { applyAudioBoost(it) }
        standby?.let { applyAudioBoost(it) }
    }

    /**
     * Rebuild both players with the bundled Apache-2.0 FFmpeg software video
     * renderer. Used only after MediaCodec rejects the stream, so normal
     * playback keeps hardware decoding and battery life.
     */
    private fun restartWithSoftwareDecoder(): Boolean {
        if (softwareFallback) return false
        if (!container.decoder.isReady() && !container.decoder.loadInstalled()) {
            promptDecoderDownload()
            return false
        }
        val currentPlan = plan ?: return false
        val currentStream = stream ?: return false
        val oldActive = active ?: return false
        val oldStandby = standby ?: return false
        cancelHandoff()
        softwareFallback = true
        playJob?.cancel()
        cancelPreload()
        standbyPrepared = false
        standbyEpisodeId = ""
        standbyIsPreload = false
        standbyPlan = null
        standbyStream = null
        val position = oldActive.currentPosition.coerceAtLeast(0)
        val wasPlaying = oldActive.playWhenReady && !userPaused
        val newActive = container.playback.newPlayer(softwareDecoder = true)
        val newStandby = container.playback.newPlayer(softwareDecoder = true)
        playerA = newActive
        playerB = newStandby
        active = newActive
        resetFrozenWatch()
        standby = newStandby
        activeView?.player = newActive
        standbyView?.player = newStandby
        attach(newActive)
        attach(newStandby)
        newStandby.volume = 0f
        newActive.volume = playbackVolume
        newActive.applyVideoQualityPreference(streamHeight = currentStream.height)
        container.playback.setOnlineMedia(newActive, currentPlan, currentStream, mediaTag(episodeId))
        newActive.setPlaybackSpeed(playbackSpeed())
        newActive.prepare()
        newActive.seekTo(position)
        newActive.playWhenReady = wasPlaying
        oldActive.volume = 0f
        oldActive.playWhenReady = false
        oldStandby.volume = 0f
        oldStandby.playWhenReady = false
        audioEnhancers.remove(oldActive)?.let { runCatching { it.release() } }
        audioEnhancers.remove(oldStandby)?.let { runCatching { it.release() } }
        enhancerSessions.remove(oldActive)
        enhancerSessions.remove(oldStandby)
        handler.post {
            runCatching { oldActive.release() }
            runCatching { oldStandby.release() }
        }
        lastActiveError = null
        errorShown = false
        errorOverlay.visibility = View.GONE
        hideLoading()
        showLoading(getString(R.string.player_buffering))
        FpToast.show(this, getString(R.string.player_software_decode))
        applyAudioBoostAll()
        updateUi()
        return true
    }

    private fun promptDecoderDownload() {
        if (decoderPromptShown) return
        decoderPromptShown = true
        FpDialog.confirm(
            this,
            getString(R.string.decoder_download_title),
            getString(R.string.decoder_download_message),
            getString(R.string.decoder_download_action),
            onConfirm = { downloadDecoder() },
            onDismiss = { decoderPromptShown = false },
        )
    }

    private fun downloadDecoder() {
        lifecycleScope.launch {
            showLoading(getString(R.string.decoder_downloading))
            val result = container.decoder.download()
            val loaded = result.isSuccess && container.decoder.loadInstalled()
            hideLoading()
            if (loaded) {
                FpToast.show(this@PlayerActivity, getString(R.string.decoder_download_ok))
                if (!restartWithSoftwareDecoder()) {
                    lastActiveError?.let { showPlaybackError(it) }
                }
            } else {
                FpToast.show(
                    this@PlayerActivity,
                    result.exceptionOrNull()?.message ?: getString(R.string.decoder_download_failed),
                )
                lastActiveError?.let { showPlaybackError(it) }
            }
            decoderPromptShown = false
        }
    }

    private fun isDecoderError(error: PlaybackException): Boolean =
        error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED

    /**
     * Some sources expose 1080P as HEVC/VVC while the same title's 720P/480P
     * is H.264. If the device rejects the top stream, walk down the quality
     * list instead of dead-ending on "cannot decode".
     */
    private fun retryWithAnotherStream(): Boolean {
        val currentPlan = plan ?: return false
        val currentStream = stream ?: return false
        failedStreamUrls.add(currentStream.url)
        val currentHeight = currentStream.height
        val candidates = currentPlan.streams
            .filter { it.url.isNotEmpty() && it.url != currentStream.url && it.url !in failedStreamUrls && !it.requiresLogin() }
            .sortedWith(
                compareByDescending<Stream> {
                    if (currentHeight > 0 && it.height in 1 until currentHeight) it.height else 0
                }.thenByDescending { it.height },
            )
        val next = candidates.firstOrNull { container.playback.isCodecSupported(it.codec) }
            ?: candidates.firstOrNull()
            ?: return false
        FpToast.show(this, "当前清晰度解码失败，正在切换…")
        switchStream(next)
        return true
    }

    private fun switchStream(target: Stream, userHeight: Int? = null) {
        if (target.url == stream?.url) {
            if (userHeight != null) commitQuality(userHeight)
            return
        }
        val position = active?.currentPosition?.coerceAtLeast(0) ?: 0
        val currentPlan = plan ?: return
        val player = standby ?: return
        playJob?.cancel()
        cancelPreload()
        val request = EpisodeHandoff.Target(episodeId, episodeIndex, position, userPaused, quality = true)
        beginHandoff(request)
        clearStandbyState()
        showLoading(getString(R.string.player_buffering))
        player.stop()
        player.clearMediaItems()
        standbyEpisodeId = episodeId
        standbyPlan = currentPlan
        standbyStream = target
        standbyUserQuality = userHeight
        val mediaId = mediaTag(episodeId)
        player.volume = 0f
        player.playWhenReady = false
        player.setPlaybackSpeed(playbackSpeed())
        player.applyVideoQualityPreference(userHeight ?: qualityMaxHeight, streamHeight = target.height)
        container.playback.setOnlineMedia(player, currentPlan, target, mediaId, position)
        handoff.arm(request, mediaId)
        player.prepare()
    }

    private fun retryCurrent() {
        if (offlineMode) {
            errorOverlay.visibility = View.GONE
            errorShown = false
            showLoading(getString(R.string.state_loading))
            lifecycleScope.launch {
                val downloaded = container.downloads.find(offlineDownloadId) ?: run {
                    showError("下载内容不可用或已被删除")
                    return@launch
                }
                val player = active ?: return@launch
                val keep = player.currentPosition.coerceAtLeast(0)
                player.setMediaSource(container.downloads.offlineMediaSource(downloaded.download.request))
                player.prepare()
                player.seekTo(keep)
                player.playWhenReady = true
                userPaused = false
            }
            return
        }
        if (source == null || active == null) {
            showLoading(getString(R.string.state_loading))
            hydrateExtras()
            return
        }
        errorOverlay.visibility = View.GONE
        errorShown = false
        val target = retryTarget
        val id = target?.id ?: episodeId
        val index = target?.index ?: episodeIndex
        val keep = target?.position ?: active?.currentPosition ?: 0L
        val initial = target == null || id == episodeId
        val currentSource = source
        if (currentSource?.record?.kind == cn.freeplayer.mini.core.model.SourceKind.GATEWAY) {
            showLoading(getString(R.string.state_loading))
            playJob?.cancel()
            playJob = lifecycleScope.launch {
                runCatching { container.sources.reloadActive() }
                ensureActive()
                source = container.sources.active.value?.takeIf { it.record.id == currentSource.record.id } ?: currentSource
                startEpisode(id, index, keep, initial = initial)
            }
        } else {
            startEpisode(id, index, keep, initial = initial)
        }
    }

    // ---------------------------------------------------------------- danmaku

    private fun applyDanmakuSettings() {
        val s = container.settings.settings.value
        danmaku.fontSp = s.danmakuFontSp
        danmaku.opacityPercent = s.danmakuOpacity
        danmaku.speedPercent = s.danmakuSpeed
        danmaku.areaPercent = s.danmakuArea
        danmaku.showUser = s.danmakuShowUser
        danmaku.blockWords = s.danmakuBlockWords
            .split(',', '，').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        danmaku.showDanmaku = s.danmakuEnabled
        danmaku.setEmojiMap(HongguoEmoji.map)
        if (danmakuLines.isNotEmpty()) danmaku.setLines(danmakuLines, duration())
    }

    private var danmakuLoadToken = 0

    private fun loadDanmaku() {
        val adapter = source ?: return
        danmakuJob?.cancel()
        val token = ++danmakuLoadToken
        if (offlineMode || !adapter.supports(Cap.DANMAKU) || !container.settings.settings.value.danmakuEnabled) {
            danmaku.setLines(emptyList(), 0)
            danmaku.showDanmaku = false
            updateUi()
            return
        }
        danmaku.showDanmaku = true
        val targetEpisode = episodeId
        val targetItem = itemId
        val dur = (episodes.firstOrNull { it.id == targetEpisode }?.durationSec ?: (duration() / 1000).toInt()).coerceAtLeast(0)
        danmakuLines = emptyList()
        danmaku.setLines(emptyList(), duration())
        danmakuJob = lifecycleScope.launch {
            try {
                if (adapter.supports(Cap.EMOJIS) && HongguoEmoji.map.isEmpty()) {
                    val map = try {
                        withContext(Dispatchers.IO) { adapter.emojis() }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyMap()
                    }
                    if (map.isNotEmpty()) HongguoEmoji.setMap(map)
                }
                if (token != danmakuLoadToken || episodeId != targetEpisode || itemId != targetItem || source !== adapter) return@launch
                danmaku.setEmojiMap(HongguoEmoji.map)
                var hadCached = false
                val cached = withContext(Dispatchers.IO) {
                    runCatching { container.library.cachedDanmaku(adapter.record.id, targetEpisode) }.getOrNull()
                }
                if (!cached.isNullOrBlank()) {
                    val lines = withContext(Dispatchers.Default) { parseDanmakuPayload(cached) }
                    if (token != danmakuLoadToken || episodeId != targetEpisode || itemId != targetItem || source !== adapter) return@launch
                    if (lines.isNotEmpty()) {
                        hadCached = true
                        danmakuLines = lines
                        danmaku.setLines(lines, duration())
                    }
                }
                val page = try {
                    adapter.danmaku(targetItem, targetEpisode, dur, 0)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (token == danmakuLoadToken && episodeId == targetEpisode && itemId == targetItem && source === adapter && !hadCached) {
                        danmakuLines = emptyList()
                        danmaku.setLines(emptyList(), 0)
                    }
                    return@launch
                }
                if (token != danmakuLoadToken || episodeId != targetEpisode || itemId != targetItem || source !== adapter) return@launch
                danmakuLines = page.items
                danmaku.setLines(page.items, duration())
                val payload = withContext(Dispatchers.Default) { runCatching { danmakuPayload(page.items) }.getOrNull() }
                if (payload != null) {
                    withContext(Dispatchers.IO) {
                        runCatching { container.library.cacheDanmaku(adapter.record.id, targetEpisode, payload) }
                    }
                }
            } finally {
                if (token == danmakuLoadToken) danmakuJob = null
            }
        }
    }

    private fun danmakuPayload(lines: List<DanmakuLine>): String =
        JSONArray().apply {
            lines.forEach { line ->
                put(
                    JSONObject()
                        .put("id", line.id)
                        .put("t", line.time)
                        .put("text", line.text)
                        .put("color", line.color)
                        .put("mode", line.mode)
                        .put("like_count", line.likeCount)
                        .put("liked", line.liked)
                        .put("user_name", line.userName),
                )
            }
        }.toString()

    private fun parseDanmakuPayload(raw: String): List<DanmakuLine> =
        runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    array.optJSONObject(i)?.let { add(DanmakuLine.from(it)) }
                }
            }
        }.getOrDefault(emptyList())

    private fun updateDanmakuButton(enabled: Boolean) {
        if (offlineMode || source?.supports(Cap.DANMAKU) != true) {
            danmakuButton?.let { controlsTop.removeView(it) }
            danmakuButton = null
            return
        }
        val icon = if (enabled) FpIcons.subtitles else FpIcons.subtitles_off
        val button = danmakuButton ?: chromeButton(icon, R.string.player_danmaku) {
            toggleDanmaku()
            showControls()
        }.also {
            danmakuButton = it
            val hit = moreButton.layoutParams.width
            controlsTop.addView(it, controlsTop.indexOfChild(moreButton), Ui.lp(hit, hit))
        }
        button.isSelected = enabled
        if (!icon.contentEquals(button.text)) button.setIcon(icon, if (isTv) 30 else 25, Color.WHITE)
        button.contentDescription = getString(if (enabled) R.string.feed_danmaku_on else R.string.feed_danmaku_off)
    }

    private fun toggleDanmaku() {
        val enabled = !container.settings.settings.value.danmakuEnabled
        container.settings.update { it.copy(danmakuEnabled = enabled) }
        danmaku.showDanmaku = enabled
        updateDanmakuButton(enabled)
        if (enabled) loadDanmaku()
        FpToast.show(this, getString(if (enabled) R.string.feed_danmaku_on else R.string.feed_danmaku_off))
    }

    private fun canSendDanmaku() = !offlineMode && source?.supports(Cap.DANMAKU) == true &&
        source?.supports(Cap.DANMAKU_SEND) == true

    private fun showDanmakuInput(prefill: String = "") {
        val adapter = source ?: return
        if (!canSendDanmaku()) return
        val sheet = FpSheet(this, getString(R.string.player_danmaku_send))
        val column = Ui.column(this)
        column.setPadding(Ui.dp(this, 18), 0, Ui.dp(this, 18), Ui.dp(this, 18))
        val input = EditText(this).apply {
            hint = getString(R.string.player_danmaku_send)
            setHintTextColor(Tokens.palette(this@PlayerActivity).textFaint)
            setTextColor(Tokens.palette(this@PlayerActivity).text)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f)
            background = null
            setPadding(Ui.dp(this@PlayerActivity, 16), Ui.dp(this@PlayerActivity, 10), Ui.dp(this@PlayerActivity, 16), Ui.dp(this@PlayerActivity, 10))
            maxLines = 2
            if (prefill.isNotBlank()) setText(prefill)
        }
        column.addView(input, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val send = FpButton(this, getString(R.string.action_send), ButtonStyle.PRIMARY, FpIcons.send)
        var sending = false
        send.setOnClickListener {
            if (sending) return@setOnClickListener
            val text = input.text?.toString()?.trim().orEmpty()
            if (text.isEmpty()) return@setOnClickListener
            if (!adapter.account.loggedIn && adapter.manifest?.auth?.required == true) {
                pendingDanmakuDraft = text
                sheet.dismiss()
                loginLauncher.launch(Router.loginIntent(this))
                return@setOnClickListener
            }
            val sentItem = itemId
            val sentEpisode = episodeId
            val offset = ((active?.currentPosition ?: 0) / 1000).toInt()
            sending = true
            send.setLoading(true)
            lifecycleScope.launch {
                try {
                    val result = try {
                        Result.success(adapter.sendDanmaku(sentItem, sentEpisode, text, offset))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                    if (isFinishing || isDestroyed) return@launch
                    if (result.isSuccess) {
                        if (itemId == sentItem && episodeId == sentEpisode && source === adapter) {
                            val line = DanmakuLine(
                                id = "local-${System.currentTimeMillis()}",
                                time = offset.toDouble(),
                                text = text,
                                color = container.settings.settings.value.danmakuColor,
                                mode = "scroll",
                                likeCount = 0,
                                liked = false,
                                userName = "我",
                            )
                            danmaku.addLocal(line)
                        }
                        sheet.dismiss()
                    } else {
                        val e = result.exceptionOrNull()
                        if (e is SourceException && (e.code == 401 || e.message.contains("登录"))) {
                            pendingDanmakuDraft = text
                            sheet.dismiss()
                            loginLauncher.launch(Router.loginIntent(this@PlayerActivity))
                        } else {
                            FpToast.show(this@PlayerActivity, e?.message ?: getString(R.string.state_error))
                        }
                    }
                } finally {
                    sending = false
                    if (!isDestroyed) send.setLoading(false)
                }
            }
        }
        column.addView(send, Ui.lp(gravity = Gravity.END).apply { topMargin = Ui.dp(this@PlayerActivity, 10) })
        sheet.setBody(column)
        sheet.show()
        input.requestFocus()
    }

    // ---------------------------------------------------------------- history

    private fun saveHistory(forceCloud: Boolean = false) {
        val sourceKey = historySourceId.ifEmpty { source?.record?.id.orEmpty() }
        if (sourceKey.isEmpty() || itemId.isEmpty() || episodeId.isEmpty()) return
        val pos = active?.currentPosition ?: return
        val dur = duration()
        if (pos <= 0 && dur <= 0) return
        val ep = episodes.firstOrNull { it.id == episodeId }
        val now = System.currentTimeMillis()
        val shownIndex = (ep?.index ?: episodeIndex).takeIf { it > 0 } ?: 1
        val entry = cn.freeplayer.mini.core.storage.LibraryEntry(
            sourceId = sourceKey,
            itemId = itemId,
            title = title.ifBlank { ep?.title.orEmpty() },
            cover = cover,
            episodeId = episodeId,
            episodeIndex = shownIndex,
            positionMs = pos,
            durationMs = dur,
            updatedAt = now,
        )
        lastHistorySave = now
        lifecycleScope.launch {
            runCatching { container.library.upsertHistory(entry) }
        }
        val cloud = source?.takeIf { !offlineMode && it.record.id == sourceKey }
        if (cloud != null && cloud.record.id == "hongguo-v2" && cloud.account.loggedIn &&
            cloud.supports(cn.freeplayer.mini.core.model.Cap.PROGRESS) &&
            (forceCloud || episodeId != lastCloudEpisodeId || now - lastCloudHistorySave >= 5_000L)) {
            lastCloudHistorySave = now
            lastCloudEpisodeId = episodeId
            val cloudIndex = (shownIndex - 1).coerceAtLeast(0)
            lifecycleScope.launch {
                runCatching {
                    cloud.saveProgress(itemId, episodeId, cloudIndex, pos / 1000, dur / 1000)
                }
            }
        }
    }

    // ---------------------------------------------------------------- episodes

    private fun loadEpisodes(reset: Boolean) {
        lifecycleScope.launch { loadEpisodesPage(reset) }
    }

    private suspend fun loadEpisodesPage(reset: Boolean) {
        episodesMutex.withLock {
            val adapter = source ?: return
            if (reset) {
                episodes.clear()
                episodeCursor = ""
                episodesLoaded = false
            }
            val cursor = if (reset) "" else episodeCursor
            val page = runCatching {
                adapter.episodes(itemId, cursor)
            }.getOrNull() ?: return
            episodes.addAll(page.episodes.filter { new -> episodes.none { it.id == new.id } })
            EpisodeOrder.sortInPlace(episodes)
            // A cursor that does not advance would loop forever.
            episodeCursor = if (page.next == cursor) "" else page.next
            episodesLoaded = episodeCursor.isEmpty()
            episodes.firstOrNull { it.id == episodeId }?.let { episodeIndex = it.index }
            episodeAdapter.submitList(episodes.toList())
            episodeAdapter.setCurrent(episodeId)
            updateEpisodeUi()
            updateUi()
        }
    }

    /**
     * Pull every remaining episode page in the background. Series can have
     * dozens of pages, and the next/previous gesture must keep working after
     * the first page; loading this eagerly (but off the playback path) also
     * makes the episode sheet complete when it opens.
     */
    private suspend fun loadRemainingEpisodes() {
        if (loadingMoreEpisodes) return
        loadingMoreEpisodes = true
        try {
            var guard = 0
            while (!episodesLoaded && episodeCursor.isNotEmpty() && guard++ < 20) {
                val before = episodes.size
                val cursor = episodeCursor
                loadEpisodesPage(reset = false)
                if (episodes.size == before && episodeCursor == cursor) break
            }
        } finally {
            loadingMoreEpisodes = false
            if (pendingNextSwipe) {
                pendingNextSwipe = false
                nextEpisode()?.let { playResolvedNext(it) }
            }
        }
    }

    private fun canChooseEpisode() = !offlineMode && !isTogetherGuest() &&
        ((source?.supports(Cap.EPISODES) == true && episodes.size > 1) || hasWorkSeries())

    private fun currentSeriesOwner(): Pair<SourceAdapter, String>? = source?.takeIf {
        !offlineMode && itemId.isNotBlank() && it === container.sources.active.value && it.canLoadWorkShelf(Cap.ALBUM)
    }?.let { it to itemId }

    private fun hasWorkSeries() = seriesItems.isNotEmpty() && seriesOwner != null && seriesOwner == currentSeriesOwner()

    private fun showEpisodesSheet() {
        if (!canChooseEpisode() || episodeSheet?.isShowing == true) return
        val sheet = FpSheet(this, getString(R.string.player_episodes))
        episodeSheet = sheet
        episodeAdapter.setCurrent(episodeId)
        updateEpisodeSheetSeries = PlayerOptionSheet(this, isTv).episodes(
            sheet = sheet,
            episodesAdapter = episodeAdapter,
            currentId = { episodeId },
            currentTitle = { if (episodeIndex > 0) getString(R.string.player_episode_title, episodeIndex) else "" },
            onNearEnd = { lastVisible ->
                if (lastVisible >= episodes.size - 10 && episodeCursor.isNotEmpty()) loadEpisodes(reset = false)
            },
            showSeries = hasWorkSeries(),
            onSeries = {
                val owner = currentSeriesOwner()
                if (owner != null && hasWorkSeries()) {
                    sheet.dismiss()
                    showWorkSeries(owner.first, owner.second)
                }
            },
            onDismiss = {
                if (episodeSheet === sheet) {
                    episodeSheet = null
                    updateEpisodeSheetSeries = null
                }
            },
        )
    }

    // ---------------------------------------------------------------- sheets

    private fun showSpeedSheet() {
        if (isTogetherGuest()) return
        val current = if (speedLocked) speed else playbackSpeed()
        val presets = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 2.5f, 3f, 4f, 5f)
        val values = if (presets.any { abs(it - current) < 0.01f }) presets else (presets + current).sorted()
        PlayerOptionSheet(this, isTv).speed(
            getString(R.string.player_speed),
            values.map { formatSpeed(it) },
            values.indexOfFirst { abs(it - current) < 0.01f },
            onCommit = { index ->
                if (!isTogetherGuest() && abs(speed - values[index]) < 0.01f) {
                    val sourceKey = historySourceId.ifEmpty { source?.record?.id ?: sourceId }
                    container.seriesSpeed.set(sourceKey, itemId, speed)
                }
            },
        ) { index ->
            if (isTogetherGuest()) return@speed
            speed = values[index]
            setSpeedLocked(false, announce = false)
        }
    }

    private fun showAudioBoostSheet() {
        val values = listOf(-1, 0, 1, 2)
        val labels = listOf(
            getString(R.string.player_audio_boost_auto),
            getString(R.string.player_audio_boost_off),
            getString(R.string.player_audio_boost_standard),
            getString(R.string.player_audio_boost_strong),
        )
        val current = container.settings.settings.value.audioBoost
        choiceSheet(
            getString(R.string.player_audio_boost),
            labels,
            values.indexOfFirst { it == current }.coerceAtLeast(0),
        ) { index ->
            val mode = values[index]
            container.settings.update { it.copy(audioBoost = mode) }
            applyAudioBoostAll()
            FpToast.show(this, getString(R.string.player_audio_boost_value, labels[index]))
        }
    }

    // QUALITY is a source capability, not a prerequisite for selecting among media we already have.
    private fun canChooseQuality() = !offlineMode && (qualityStreams().size > 1 || currentVideoTracks().size > 1)

    private fun updateQualityControl() {
        diagnosticChoices = if (offlineMode) 0 else maxOf(qualityStreams().size, currentVideoTracks().size)
        val canChoose = diagnosticChoices > 1
        val resolution = actualActiveResolution()
        val visible = canChoose || resolution != null
        val text = if (resolution != null) getString(R.string.player_sheet_resolution, resolution)
            else getString(R.string.player_quality)
        if (qualityAvailable == visible && qualityButton.isClickable == visible && qualityButton.text.contentEquals(text)) return
        qualityAvailable = visible
        qualityButton.isClickable = visible
        qualityButton.isFocusable = visible
        qualityButton.text = text
        qualityButton.contentDescription = if (resolution != null) getString(R.string.player_quality) + ", " + text else text
        controls.requestLayout()
    }

    private fun isCurrentOnlineVideo(player: ExoPlayer, selected: Stream): Boolean {
        val media = player.currentMediaItem ?: return false
        return player === active && media.mediaId == mediaTag(episodeId) &&
            media.localConfiguration?.uri?.toString() == selected.url
    }

    private fun actualActiveResolution(): Int? {
        val player = active ?: return null
        if (!firstFrameRendered || player.currentMediaItem == null) return null
        if (!offlineMode && stream?.let { isCurrentOnlineVideo(player, it) } != true) return null
        val video = player.videoFormat
        val size = player.videoSize
        return video?.let { actualVideoResolution(it.width, it.height) }
            ?: actualVideoResolution(size.width, size.height)
    }

    private fun canCast() = !offlineMode && plan?.directPlayback == null &&
        (!stream?.url.isNullOrBlank() || plan?.streams?.any { it.url.isNotBlank() } == true)

    private fun supportedStreams(): List<Stream> {
        val currentCodec = stream?.codec?.lowercase().orEmpty()
        return selectablePlayerStreams(plan?.streams.orEmpty(), stream) { candidate ->
            candidate.lowercase() == currentCodec || container.playback.isCodecSupported(candidate)
        }
    }

    private fun qualityStreams(): List<Stream> {
        val current = stream
        val currentCodec = current?.codec?.lowercase().orEmpty()
        return qualityPlayerStreams(plan?.streams.orEmpty(), current) { candidate ->
            candidate.lowercase() == currentCodec || container.playback.isCodecSupported(candidate)
        }
    }

    private fun currentVideoTracks(): List<PlayerVideoTrack> {
        val player = active ?: return emptyList()
        val current = stream ?: return emptyList()
        if (offlineMode || !isCurrentOnlineVideo(player, current)) return emptyList()
        // Media3's mapped tracks describe the actual selectable video, independent of manifest timing or type.
        return selectablePlayerVideoTracks(player.currentTracks)
    }

    private fun ExoPlayer.applyVideoQualityPreference(
        height: Int = qualityMaxHeight,
        track: PlayerVideoTrack? = null,
        streamHeight: Int = stream?.height ?: 0,
    ) {
        // Never cap below the selected stream: V2 Hongguo returns only HEVC
        // 1080p for full playback even when the user chose a 720p budget.
        val floor = maxOf(streamHeight, track?.format?.height ?: 0)
        val cap = when {
            height <= 0 -> Int.MAX_VALUE
            floor > height -> floor
            else -> height
        }
        val params = trackSelectionParameters.withPlayerVideoTrack(track).buildUpon()
            .setMaxVideoSize(Int.MAX_VALUE, cap).build()
        if (params != trackSelectionParameters) trackSelectionParameters = params
    }

    private fun commitQuality(height: Int, invalidatePreload: Boolean = true) {
        if (height < 0) return
        val value = if (height > 0) height.toString() else "auto"
        if (container.settings.settings.value.defaultQuality != value) container.settings.update { it.copy(defaultQuality = value) }
        if (height == qualityMaxHeight) return
        qualityMaxHeight = height
        if (invalidatePreload && !switching) {
            cancelPreload()
            clearStandbyState()
            standby?.stop()
            standby?.clearMediaItems()
            schedulePreload()
        }
    }

    private fun selectedVideoTrack(player: ExoPlayer, tracks: List<PlayerVideoTrack>): PlayerVideoTrack? =
        tracks.firstOrNull { player.trackSelectionParameters.overrides[it.group]?.trackIndices?.contains(it.index) == true }

    private fun qualityValue(): String {
        val tracks = currentVideoTracks()
        val player = active
        if (tracks.size > 1 && player != null) {
            val selected = selectedVideoTrack(player, tracks) ?: return getString(R.string.player_sheet_auto_quality)
            if (selected.format.height > 0) return getString(R.string.player_sheet_resolution, selected.format.height)
        }
        return stream?.label.orEmpty()
    }

    private fun showQualitySheet() {
        if (switching || retryTarget != null || offlineMode || qualitySheet?.isShowing == true) return
        val owner = plan ?: return
        val current = stream ?: return
        val player = active ?: return
        val id = episodeId
        val streams = qualityStreams()
        val tracks = currentVideoTracks().takeIf { it.size > 1 }.orEmpty()
        if (streams.size < 2 && tracks.isEmpty()) {
            FpToast.show(this, "当前仅有一个清晰度")
            return
        }
        val options = PlayerOptionSheet(this, isTv)
        val lines = if (tracks.isEmpty()) streams else streams.filter { it.url != current.url }
        val choices = buildList {
            val auto = getString(R.string.player_sheet_auto_quality)
            add(PlayerOptionSheet.Choice(auto,
                actualActiveResolution()?.let { getString(R.string.player_sheet_resolution, it) }.orEmpty()))
            addAll(options.videoChoices(tracks))
            addAll(options.streamChoices(lines))
        }
        val selected = if (tracks.isEmpty()) {
            if (qualityMaxHeight == 0) 0 else lines.indexOfFirst { it.url == current.url } + 1
        } else selectedVideoTrack(player, tracks)?.let { tracks.indexOf(it) + 1 }
            ?: if (qualityMaxHeight == 0) 0 else -1 // A remembered cap is neither a manual track nor unrestricted Auto.
        qualitySheet = options.rows(getString(R.string.player_quality), choices, selected) { index ->
            if (plan !== owner || episodeId != id || stream !== current || active !== player || switching || retryTarget != null) return@rows
            if (index == 0) {
                val defaultLine = if (tracks.isEmpty()) container.playback.chooseStream(owner, 0)
                    ?.takeIf { option -> qualityStreams().any { it.url == option.url } } else null
                if (defaultLine != null && defaultLine.url != current.url) switchStream(defaultLine, 0)
                else {
                    player.applyVideoQualityPreference(0)
                    commitQuality(0)
                }
            } else if (index <= tracks.size) {
                val track = tracks[index - 1]
                if (track !in currentVideoTracks()) return@rows
                val height = track.format.height.takeIf { it > 0 }
                if (height != null) {
                    player.applyVideoQualityPreference(height, track)
                    commitQuality(height)
                } else player.applyVideoQualityPreference(track = track)
            } else {
                val target = lines.getOrNull(index - tracks.size - 1) ?: return@rows
                if (target.requiresLogin()) {
                    FpToast.show(this@PlayerActivity, getString(R.string.player_sheet_need_login))
                    if (source?.supports(Cap.AUTH) == true && source?.account?.loggedIn != true) {
                        Router.openLogin(this@PlayerActivity)
                    }
                    return@rows
                }
                if (supportedStreams().any { it.url == target.url }) switchStream(target, target.height.takeIf { it > 0 })
            }
        }.also { sheet -> sheet.setOnDismissListener { if (qualitySheet === sheet) qualitySheet = null } }
    }

    private fun choiceSheet(title: String, labels: List<String>, selected: Int, onPick: (Int) -> Unit): FpSheet =
        PlayerOptionSheet(this, isTv).choices(title, labels, selected, onPick)

    private fun showCastSheet() {
        if (!canCast()) return
        val url = stream?.url.orEmpty().ifEmpty {
            plan?.streams?.firstOrNull { it.url.isNotEmpty() }?.url.orEmpty()
        }
        if (url.isEmpty()) {
            FpToast.show(this, getString(R.string.cast_no_url))
            return
        }
        val sheet = FpSheet(this, getString(R.string.cast_action))
        val column = Ui.column(this)
        column.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 14), Ui.dp(this, 16))
        val status = Ui.text(this, getString(R.string.cast_searching), 14f, Tokens.palette(this).textDim)
        column.addView(status, Ui.lp().apply { topMargin = Ui.dp(this@PlayerActivity, 6) })
        sheet.setBodyScrollable(column)
        sheet.show()
        lifecycleScope.launch {
            val devices = runCatching { DLNACast.search(5_000) }.getOrDefault(emptyList())
            if (isFinishing || !sheet.isShowing) return@launch
            column.removeView(status)
            if (devices.isEmpty()) {
                column.addView(
                    Ui.text(this@PlayerActivity, getString(R.string.cast_empty), 14f, Tokens.palette(this@PlayerActivity).textDim),
                    Ui.lp().apply { topMargin = Ui.dp(this@PlayerActivity, 12) },
                )
                return@launch
            }
            column.addView(
                Ui.text(this@PlayerActivity, getString(R.string.cast_pick), 12f, Tokens.palette(this@PlayerActivity).textFaint),
                Ui.lp().apply { topMargin = Ui.dp(this@PlayerActivity, 4) },
            )
            devices.forEach { device ->
                val row = LinearLayout(this@PlayerActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = Ui.dp(this@PlayerActivity, 52)
                    setPadding(Ui.dp(this@PlayerActivity, 12), 0, Ui.dp(this@PlayerActivity, 12), 0)
                    FocusHelper.attach(this, 1.04f)
                    isClickable = true
                    isFocusable = true
                }
                val icon = FpIconView(this@PlayerActivity)
                icon.setIcon(FpIcons.tv, 22, Tokens.palette(this@PlayerActivity).text)
                row.addView(icon, Ui.lp(Ui.dp(this@PlayerActivity, 26), Ui.dp(this@PlayerActivity, 26)).apply {
                    rightMargin = Ui.dp(this@PlayerActivity, 12)
                })
                row.addView(
                    Ui.text(
                        this@PlayerActivity,
                        device.name + if (device.isTV) " · TV" else "",
                        15f,
                        Tokens.palette(this@PlayerActivity).text,
                        maxLines = 1,
                    ),
                    Ui.lp(weight = 1f),
                )
                row.setOnClickListener {
                    sheet.dismiss()
                    lifecycleScope.launch {
                        val mime = when {
                            url.contains(".m3u8", true) -> "application/vnd.apple.mpegurl"
                            url.contains(".mp4", true) -> "video/mp4"
                            else -> ""
                        }
                        val options = if (mime.isEmpty()) CastOptions() else CastOptions(mimeType = mime)
                        val ok = runCatching {
                            DLNACast.castToDevice(device, url, title, options)
                        }.getOrDefault(false)
                        if (ok) {
                            PlaybackBridge.pausedByUser = true
                            active?.pause()
                            userPaused = true
                            updatePlayPause(false)
                            BackgroundPlaybackService.stop(this@PlayerActivity)
                            FpToast.show(this@PlayerActivity, getString(R.string.cast_done, device.name))
                        } else {
                            FpToast.show(this@PlayerActivity, getString(R.string.cast_failed))
                        }
                    }
                }
                column.addView(row, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@PlayerActivity, 52)).apply {
                    topMargin = Ui.dp(this@PlayerActivity, 4)
                })
            }
        }
    }

    private fun updateRoomMembers(members: List<TogetherSession.Member>) {
        roomMembers = members
    }

    private fun memberSummary(session: TogetherSession, members: List<TogetherSession.Member>): String {
        val localId = session.localId
        val others = members.filter { it.id != localId }
        val names = (if (others.isEmpty()) members else others)
            .map { it.name }
            .filter { it.isNotBlank() }
        val first = names.firstOrNull() ?: getString(R.string.together_member_guest)
        return if (members.size <= 1) {
            getString(R.string.together_member_self, first)
        } else {
            val shown = names.take(2).joinToString("、") + if (names.size > 2) "…" else ""
            getString(R.string.together_member_count, members.size, shown.ifBlank { first })
        }
    }

    private fun showMembersSheet() {
        val session = together ?: return
        if (!session.isActive) return
        val members = roomMembers.ifEmpty { session.memberSnapshot() }
        if (members.isEmpty()) return
        val palette = Tokens.palette(this)
        val sheet = FpSheet(this, getString(R.string.together_members_title))
        val column = Ui.column(this)
        column.setPadding(Ui.dp(this, 18), 0, Ui.dp(this, 18), Ui.dp(this, 18))
        column.addView(
            Ui.text(
                this,
                getString(R.string.together_members_desc, members.size),
                13.5f,
                palette.textDim,
            ),
        )
        members.forEach { member ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = true
                setPadding(0, Ui.dp(this@PlayerActivity, 10), 0, Ui.dp(this@PlayerActivity, 10))
            }
            val avatar = Ui.text(
                this,
                member.name.take(1).uppercase(),
                16f,
                palette.text,
                bold = true,
            ).apply {
                gravity = Gravity.CENTER
            }
            row.addView(avatar, Ui.lp(Ui.dp(this, 40), Ui.dp(this, 40)))
            val texts = Ui.column(this)
            val isMe = member.id == session.localId
            val name = member.name.ifBlank { getString(R.string.together_member_guest) } +
                if (isMe) " · " + getString(R.string.together_member_me) else ""
            texts.addView(Ui.text(this, name, 14.5f, palette.text, bold = isMe))
            val role = when {
                member.host -> getString(R.string.together_member_host)
                isMe -> getString(R.string.together_member_me)
                else -> getString(R.string.together_member_guest)
            }
            texts.addView(
                Ui.label(this, role, 11.5f, if (member.host) palette.text else palette.textFaint),
                Ui.lp().apply { topMargin = Ui.dp(this@PlayerActivity, 2) },
            )
            row.addView(texts, Ui.lp(weight = 1f).apply {
                leftMargin = Ui.dp(this@PlayerActivity, 12)
            })
            column.addView(row, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(this@PlayerActivity, 4)
            })
        }
        sheet.setBodyScrollable(column)
        sheet.show()
    }

    private fun showSkipSheet() {
        val adapter = source ?: return
        if (adapter.isShortDramaHome()) return
        val sourceKey = adapter.record.id
        val saved = container.skip.get(sourceKey, itemId)
        val global = container.settings.settings.value
        var enabled = saved?.enabled ?: global.skipIntroOutro
        var introMs = saved?.introMs ?: global.skipIntroSec * 1000L
        var outroMs = saved?.outroMs ?: global.skipOutroSec * 1000L

        val sheet = FpSheet(this, getString(R.string.skip_intro_outro))
        val column = Ui.column(this)
        column.setPadding(Ui.dp(this, 18), 0, Ui.dp(this, 18), Ui.dp(this, 18))
        val summary = Ui.text(
            this,
            getString(R.string.skip_zero_hint),
            12.5f,
            Tokens.palette(this).textDim,
        ).apply {
            setLineSpacing(Ui.dp(this@PlayerActivity, 2).toFloat(), 1.1f)
        }
        column.addView(summary)

        val switchRow = SettingSwitchRow(
            this,
            getString(R.string.skip_series_enable),
            getString(R.string.skip_series_enable_desc),
            enabled,
        ) { checked -> enabled = checked }
        switchRow.isFocusable = true
        column.addView(switchRow)

        fun input(seconds: Long): EditText = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(android.text.InputFilter.LengthFilter(4))
            setText((seconds / 1000L).coerceAtLeast(0L).toString())
            setTextColor(Tokens.palette(this@PlayerActivity).text)
            setHintTextColor(Tokens.palette(this@PlayerActivity).textFaint)
            setPadding(
                Ui.dp(this@PlayerActivity, 14),
                Ui.dp(this@PlayerActivity, 10),
                Ui.dp(this@PlayerActivity, 14),
                Ui.dp(this@PlayerActivity, 10),
            )
            background = null
        }

        column.addView(
            Ui.label(this, getString(R.string.skip_intro_end), 11.5f, Tokens.palette(this).textFaint),
            Ui.lp().apply { topMargin = Ui.dp(this@PlayerActivity, 10) },
        )
        val introInput = input(introMs)
        column.addView(
            introInput,
            Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 46)).apply {
                topMargin = Ui.dp(this@PlayerActivity, 4)
            },
        )
        val useIntro = FpButton(
            this,
            getString(R.string.skip_use_current_intro),
            ButtonStyle.GHOST,
        ).apply {
            setOnClickListener {
                val seconds = ((active?.currentPosition ?: 0L) / 1000L).coerceAtLeast(0L)
                introInput.setText(seconds.toString())
            }
        }
        column.addView(useIntro)

        column.addView(
            Ui.label(this, getString(R.string.skip_outro_len), 11.5f, Tokens.palette(this).textFaint),
            Ui.lp().apply { topMargin = Ui.dp(this@PlayerActivity, 8) },
        )
        val outroInput = input(outroMs)
        column.addView(
            outroInput,
            Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 46)).apply {
                topMargin = Ui.dp(this@PlayerActivity, 4)
            },
        )
        val useOutro = FpButton(
            this,
            getString(R.string.skip_use_current_outro),
            ButtonStyle.GHOST,
        ).apply {
            setOnClickListener {
                val remaining = (duration() - (active?.currentPosition ?: 0L)).coerceAtLeast(0L)
                outroInput.setText((remaining / 1000L).toString())
            }
        }
        column.addView(useOutro)

        val segments = plan?.skipSegments.orEmpty()
        if (segments.isNotEmpty()) {
            val label = segments.joinToString(" · ") { segment ->
                val kind = when {
                    segment.isOpening -> getString(R.string.skip_label_intro)
                    segment.isEnding -> getString(R.string.skip_label_outro)
                    else -> getString(R.string.skip_label_middle)
                }
                val end = if (segment.isToEnd) "…" else format(segment.endMs)
                "$kind ${format(segment.startMs)}–$end"
            }
            column.addView(
                Ui.text(
                    this,
                    getString(R.string.skip_source_segments, label),
                    11.5f,
                    Tokens.palette(this).textFaint,
                ),
                Ui.lp().apply { topMargin = Ui.dp(this@PlayerActivity, 8) },
            )
        }

        val save = FpButton(this, getString(R.string.skip_save), ButtonStyle.PRIMARY).apply {
            minimumHeight = Ui.dp(this@PlayerActivity, 44)
            setOnClickListener {
                val intro = introInput.text?.toString()?.toIntOrNull()?.coerceIn(0, 7200) ?: 0
                val outro = outroInput.text?.toString()?.toIntOrNull()?.coerceIn(0, 7200) ?: 0
                introMs = intro * 1000L
                outroMs = outro * 1000L
                container.skip.set(
                    sourceKey,
                    itemId,
                    SeriesSkip(enabled = enabled, introMs = introMs, outroMs = outroMs),
                )
                endingHandled = false
                lastSkippedSegment = ""
                if (enabled && introMs > 0 && (active?.currentPosition ?: 0L) < introMs) {
                    active?.seekTo(introMs)
                    showSkipNotice(getString(R.string.skip_intro_notice))
                }
                FpToast.show(this@PlayerActivity, getString(R.string.skip_saved))
                sheet.dismiss()
            }
        }
        column.addView(save, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(this@PlayerActivity, 14)
        })
        if (saved != null) {
            val restore = FpButton(
                this,
                getString(R.string.skip_restore_global),
                ButtonStyle.SECONDARY,
            ).apply {
                minimumHeight = Ui.dp(this@PlayerActivity, 44)
                setOnClickListener {
                    container.skip.clear(sourceKey, itemId)
                    endingHandled = false
                    lastSkippedSegment = ""
                    FpToast.show(this@PlayerActivity, getString(R.string.skip_restored))
                    sheet.dismiss()
                }
            }
            column.addView(restore, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(this@PlayerActivity, 10)
            })
        }
        sheet.setBodyScrollable(column)
        sheet.show()
    }

    private fun showTogetherSheet() {
        val session = container.together.also { together = it }
        val sheet = FpSheet(this, getString(R.string.together_title))
        val column = Ui.column(this)
        column.setPadding(Ui.dp(this, 18), 0, Ui.dp(this, 18), Ui.dp(this, 18))
        val status = Ui.text(this, getString(R.string.together_desc), 13.5f, Tokens.palette(this).textDim).apply {
            setLineSpacing(Ui.dp(this@PlayerActivity, 2).toFloat(), 1.12f)
        }
        column.addView(status)
        val listener = object : TogetherSession.Listener {
            override fun onHosted(code: String) {
                resetTogetherFollowState()
                FpToast.show(this@PlayerActivity, getString(R.string.together_discover_hosted, code))
                updateUi()
                startTogetherTicker()
                // The body was built for the "not in a room" state; rebuild it
                // so the room code and the leave button replace the form.
                if (sheet.isShowing) {
                    sheet.dismiss()
                    handler.post { showTogetherSheet() }
                }
            }

            override fun onGuestCount(count: Int) {
                if (!session.isHost) status.text = getString(R.string.together_guests, count + 1)
            }

            override fun onJoined(viaRelay: Boolean) {
                resetTogetherFollowState()
                speedLocked = false
                updateUi()
                startTogetherTicker()
                if (sheet.isShowing) {
                    sheet.dismiss()
                    handler.post { showTogetherSheet() }
                }
            }

            override fun onWanConnecting() {
                status.text = getString(R.string.together_wan_connecting)
            }

            override fun onRemoteState(state: TogetherSession.RemoteState) {
                applyTogetherState(state)
            }

            override fun onMembersChanged(members: List<TogetherSession.Member>) {
                updateRoomMembers(members)
            }

            override fun onError(message: String) {
                status.text = message
                FpToast.show(this@PlayerActivity, message)
            }

            override fun onEnded() {
                handler.removeCallbacks(togetherTicker)
                guestPreloadReleased = false
                resetTogetherFollowState()
                updateUi()
                updateRoomMembers(emptyList())
            }
        }
        session.setListener(listener)
        sheet.setOnDismissListener { session.setListener(backgroundTogetherListener) }
        if (session.isActive) {
            if (session.isHost) startTogetherTicker()
            val code = Ui.display(this, session.roomCode, 34f, Tokens.palette(this).text)
            code.gravity = Gravity.CENTER
            code.isFocusable = true
            code.setOnClickListener {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("room", session.roomCode))
                FpToast.show(this@PlayerActivity, getString(R.string.together_code_copied))
            }
            column.addView(code, Ui.lp().apply {
                topMargin = Ui.dp(this@PlayerActivity, 24)
                bottomMargin = Ui.dp(this@PlayerActivity, 4)
            })
            if (session.isHost) {
                column.addView(
                    Ui.text(this, getString(R.string.together_code_tap_copy), 11.5f, Tokens.palette(this).textFaint),
                    Ui.lp().apply { bottomMargin = Ui.dp(this@PlayerActivity, 10) },
                )
                status.text = getString(R.string.together_discover_invite)
            } else {
                status.text = getString(
                    if (session.viaRelay) R.string.together_joined_relay else R.string.together_joined,
                )
            }
            val leave = FpButton(this, getString(R.string.together_leave), ButtonStyle.SECONDARY).apply {
                minimumHeight = Ui.dp(this@PlayerActivity, 44)
                setOnClickListener {
                    session.stop()
                    together = null
                    guestPreloadReleased = false
                    resetTogetherFollowState()
                    handler.removeCallbacks(togetherTicker)
                    updateUi()
                    sheet.dismiss()
                }
            }
            column.addView(leave, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(this@PlayerActivity, 18)
            })
        } else {
            val create = FpButton(this, getString(R.string.together_create), ButtonStyle.PRIMARY).apply {
                minimumHeight = Ui.dp(this@PlayerActivity, 44)
                setOnClickListener {
                    if (session.host(listener)) {
                        status.text = getString(R.string.together_discover_invite)
                    }
                }
            }
            column.addView(create, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(this@PlayerActivity, 18)
            })
            val codeInput = EditText(this).apply {
                hint = getString(R.string.together_code_hint)
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
                filters = arrayOf(android.text.InputFilter.LengthFilter(8))
                setTextColor(Tokens.palette(this@PlayerActivity).text)
                setHintTextColor(Tokens.palette(this@PlayerActivity).textFaint)
                setPadding(Ui.dp(this@PlayerActivity, 14), Ui.dp(this@PlayerActivity, 10), Ui.dp(this@PlayerActivity, 14), Ui.dp(this@PlayerActivity, 10))
                background = null
            }
            column.addView(codeInput, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@PlayerActivity, 46)).apply {
                topMargin = Ui.dp(this@PlayerActivity, 12)
            })
            val join = FpButton(this, getString(R.string.together_join), ButtonStyle.SECONDARY).apply {
                minimumHeight = Ui.dp(this@PlayerActivity, 44)
                setOnClickListener {
                    val code = codeInput.text?.toString()?.trim().orEmpty()
                    if (code.length != 8) {
                        FpToast.show(this@PlayerActivity, getString(R.string.together_code_hint))
                    } else {
                        session.join(code, listener)
                    }
                }
            }
            column.addView(join, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(this@PlayerActivity, 10)
            })
        }
        val note = Ui.text(this, getString(R.string.together_relay_note), 11.5f, Tokens.palette(this).textFaint).apply {
            setLineSpacing(Ui.dp(this@PlayerActivity, 2).toFloat(), 1.1f)
        }
        column.addView(note, Ui.lp().apply { topMargin = Ui.dp(this@PlayerActivity, 14) })
        sheet.setBodyScrollable(column)
        sheet.show()
    }

    private fun startTogetherTicker() {
        handler.removeCallbacks(togetherTicker)
        handler.post(togetherTicker)
    }

    private fun applyTogetherState(state: TogetherSession.RemoteState) {
        releaseGuestPreload()
        val firstState = !togetherStateInitialized
        if (firstState) {
            togetherStateInitialized = true
            // A late joiner must not show a stale "host seeked" notice for a
            // seek that happened before they entered the room.
            lastRemoteSeekAt = state.seekAt
        }
        val contentChanged = state.itemId.isNotEmpty() && state.itemId != itemId
        val sourceChanged = state.sourceId.isNotEmpty() && state.sourceId != sourceId.ifBlank { source?.record?.id.orEmpty() }
        if (contentChanged || sourceChanged) {
            followTogetherContent(state)
            return
        }
        // Episode ids are not guaranteed to be stable across clients (some
        // gateways mint a different id for the same index). Compare the host's
        // last announced id, then resolve by id first and by episode number
        // second, so a guest cannot be stuck on a locally-played episode 1.
        if (state.episodeId.isNotEmpty() && state.episodeId != togetherHostEpisodeId) {
            val byId = episodes.firstOrNull { it.id == state.episodeId }
            val byIndex = if (state.episodeIndex > 0) {
                episodes.firstOrNull { it.index == state.episodeIndex }
                    ?: episodes.minByOrNull { abs(it.index - state.episodeIndex) }
            } else {
                null
            }
            val target = byId ?: byIndex
            if (target == null) {
                if (episodes.isNotEmpty()) showTogetherMismatch(R.string.together_other_episode)
                return
            }
            togetherHostEpisodeId = state.episodeId
            if (target.id != episodeId) {
                FpToast.show(this, getString(R.string.together_other_episode))
                speed = state.speed.takeIf { it in 0.25f..4f } ?: 1f
                startEpisode(target.id, target.index, state.positionMs, startPaused = !state.playing)
                return
            }
            // Same local episode (different id): fall through to speed/seek
            // sync instead of restarting the decoder every second.
        }
        val player = active ?: return
        // Don't fight a failed/preparing player: repeated seeks would stop
        // its own retry/refresh from making progress.
        if (player.playerError != null || player.playbackState == Player.STATE_IDLE) return
        // Compare intent (playWhenReady), not isPlaying: a buffering player
        // reports isPlaying=false even though the host may still be playing.
        if (state.playing != player.playWhenReady) {
            player.playWhenReady = state.playing
            userPaused = !state.playing
            PlaybackBridge.pausedByUser = userPaused
            updatePlayPause(state.playing)
        }
        val remoteSpeed = state.speed.takeIf { it in 0.25f..4f } ?: 1f
        if (!speedLocked && abs(player.playbackParameters.speed - remoteSpeed) > 0.01f) {
            player.setPlaybackSpeed(remoteSpeed)
        }
        val now = System.currentTimeMillis()
        val ready = player.playbackState == Player.STATE_READY
        val explicitSeek = !firstState && state.seekAt > 0 && state.seekAt != lastRemoteSeekAt
        if (explicitSeek) {
            lastRemoteSeekAt = state.seekAt
            pendingTogetherSeekMs = state.positionMs
            FpToast.show(this, getString(R.string.together_host_seek))
        }
        if (pendingTogetherSeekMs >= 0) {
            // Host may keep playing while a guest buffers. Always use the
            // newest position, then apply one seek as soon as READY.
            pendingTogetherSeekMs = state.positionMs
            if (ready && !switching && now - lastTogetherSeekAt >= 500L) {
                lastTogetherSeekAt = now
                player.seekTo(state.positionMs)
                seekBar.positionMs = state.positionMs
                pendingTogetherSeekMs = -1L
            }
            return
        }
        // A guest receives one state per second. Seeking while the player is
        // still BUFFERING aborts the buffer, then the next state seeks again:
        // the decoder is torn down every second and the picture drops frames.
        // Only correct large drift after READY, and rate-limit the correction.
        if (!TogetherSyncPolicy.shouldSeek(
                ready = ready,
                switching = switching,
                driftMs = player.currentPosition - state.positionMs,
                viaRelay = state.viaRelay,
                nowMs = now,
                lastSeekAtMs = lastTogetherSeekAt,
            )
        ) return
        lastTogetherSeekAt = now
        player.seekTo(state.positionMs)
        seekBar.positionMs = state.positionMs
    }

    private fun showTogetherMismatch(message: Int) {
        val now = System.currentTimeMillis()
        if (now - togetherMismatchAt < 5_000) return
        togetherMismatchAt = now
        FpToast.show(this, getString(message))
    }

    /**
     * A "watch together" room follows the host's content, not just the current
     * episode. Reload this Activity in place (keeping the relay connection)
     * with the host's source/item/episode and position.
     */
    private fun followTogetherContent(state: TogetherSession.RemoteState) {
        val nextSource = state.sourceId.ifBlank { sourceId.ifBlank { source?.record?.id.orEmpty() } }
        if (!validRoomContentId(state.itemId) ||
            (state.episodeId.isNotEmpty() && !validRoomContentId(state.episodeId))) return
        if (!validRoomContentId(nextSource) || container.sources.sources.value.none { it.id == nextSource }) {
            showTogetherMismatch(R.string.together_other_source)
            return
        }
        val nextTitle = state.title.take(160).filterNot(Char::isISOControl)
        setIntent(
            Intent(this, PlayerActivity::class.java).apply {
                putExtra(Router.EXTRA_SOURCE_ID, nextSource)
                putExtra(Router.EXTRA_ITEM_ID, state.itemId)
                putExtra(Router.EXTRA_EPISODE_ID, state.episodeId)
                putExtra(Router.EXTRA_EPISODE_INDEX, state.episodeIndex)
                putExtra(Router.EXTRA_POSITION_MS, state.positionMs)
                putExtra(Router.EXTRA_TITLE, nextTitle)
            },
        )
        pendingTogetherPaused = !state.playing
        pendingTogetherSpeed = state.speed.takeIf { it in 0.25f..4f } ?: 1f
        // Do NOT pre-seed togetherHostEpisodeId here: hydrate starts with the
        // host's id, and the next state must be allowed to map it to this
        // client's episode index when ids differ.
        togetherHostEpisodeId = ""
        FpToast.show(
            this,
            getString(
                R.string.together_follow_switch,
                nextTitle.ifBlank { getString(R.string.together_new_content) },
            ),
        )
        reloadForTogether()
    }

    private fun reloadForTogether() {
        hydrateJob?.cancel()
        hydrateJob = null
        ticker?.cancel()
        ticker = null
        danmakuJob?.cancel()
        playJob?.cancel()
        preloadJob?.cancel()
        preloadJob = null
        preloading = false
        episodeSheet?.dismiss()
        episodeSheet = null
        BackgroundPlaybackService.stop(this)
        PlaybackBridge.player = null
        cancelHandoff()

        audioEnhancers.values.forEach { runCatching { it.release() } }
        audioEnhancers.clear()
        enhancerSessions.clear()
        runCatching { playerA?.release() }
        runCatching { playerB?.release() }
        playerA = null
        playerB = null
        active = null
        standby = null
        activeView = null
        standbyView = null
        runCatching { viewA.player = null }
        runCatching { viewB.player = null }
        viewA.alpha = 1f
        viewB.alpha = 0f
        danmaku.clear()

        source = null
        plan = null
        stream = null
        standbyPlan = null
        standbyStream = null
        standbyPrepared = false
        standbyEpisodeId = ""
        standbyIsPreload = false
        standbySkipNotice = ""
        endingHandled = false
        lastSkippedSegment = ""
        nextFromPlan = ""
        failedStreamUrls.clear()
        lastActiveError = null
        softwareFallback = false
        decoderPromptShown = false
        refreshBudget = PlaybackRefreshBudget()
        retryTarget = null
        errorShown = false
        ended = false
        episodes.clear()
        episodeCursor = ""
        episodesLoaded = false
        loadingMoreEpisodes = false
        pendingNextSwipe = false
        episodeAdapter.submitList(emptyList())

        titleView.text = title.ifBlank { getString(R.string.action_play) }
        errorOverlay.visibility = View.GONE
        hideLoading()
        showLoading(getString(R.string.state_loading))
        refreshEpisodeContext()
        hydrateExtras(explicitRoomPosition = true)
    }

    private enum class MorePage { COMMON, SETTINGS, CONNECTIONS }

    private fun currentWork() = Item(itemId, title, cover, "", "", "", 0, emptyList(), emptyList(), null)

    private fun currentEpisodeContext(): EpisodeContext? {
        val adapter = source ?: return null
        val player = active ?: return null
        val selected = stream ?: return null
        if (offlineMode || adapter !== container.sources.active.value || itemId.isBlank() || episodeId.isBlank() ||
            !isCurrentOnlineVideo(player, selected)) return null
        return EpisodeContext(adapter, itemId, episodeId, container.sources.loginEpoch.value,
            adapter.account.loggedIn, adapter.account.userId)
    }

    private suspend fun <T> optionalContextCall(block: suspend () -> T): T? = withTimeoutOrNull(3_000L) {
        try { block() } catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
    }

    private suspend fun likedFor(owner: EpisodeContext): Boolean? {
        val source = owner.source
        if (!owner.signedIn) return null
        val vid = owner.episode.takeIf { source.hasEpisodeContext() }.orEmpty()
        if (source.record.id == "hongguo-v2" && source.supports(Cap.LIKE)) {
            return optionalContextCall { source.likedAcrossPages(owner.item, vid) }
        }
        if (!source.supports(Cap.STATS)) return null
        return optionalContextCall { source.stats(listOf(owner.item), vid)[owner.item]?.likedOrNull }
    }

    private fun refreshEpisodeContext() {
        val owner = currentEpisodeContext()
        if (contextOwner != owner) {
            contextRead?.cancel()
            if (contextOwner != null) CommentsSheet.dismissCurrent(supportFragmentManager)
            contextOwner = owner
            episodeLiked = null
            if (owner != null) contextRead = lifecycleScope.launch {
                val liked = likedFor(owner)
                if (owner == currentEpisodeContext() && episodeLiked == null && owner !in episodeWrites) episodeLiked = liked
            }
        }
        refreshCloudFavorite()
        refreshWorkSeries()
    }

    private fun refreshWorkSeries() {
        val series = currentSeriesOwner()
        if (series == seriesOwner) return
        seriesJob?.cancel()
        seriesOwner = series
        seriesItems = emptyList()
        renderSeriesAvailability()
        val (adapter, id) = series ?: return
        val knownAlbumId = intent.getStringExtra(Router.EXTRA_ALBUM_ID).orEmpty()
        seriesJob = lifecycleScope.launch {
            // Optional work context must never gate playback.
            delay(600)
            val albumId = knownAlbumId.ifBlank { optionalContextCall { adapter.seriesAlbumHint(id) }.orEmpty() }
            if (seriesOwner != series || currentSeriesOwner() != series) return@launch
            val rows = optionalContextCall { adapter.album(id, albumId).otherWorks(id) }
            if (seriesOwner == series && currentSeriesOwner() == series) {
                seriesItems = rows.orEmpty()
                renderSeriesAvailability()
            }
        }
    }

    private fun renderSeriesAvailability() {
        updateEpisodeSheetSeries?.invoke(hasWorkSeries())
        episodesButton.visibility = if (canChooseEpisode()) View.VISIBLE else View.GONE
    }

    private fun toggleEpisodeLike(owner: EpisodeContext) {
        if (owner != currentEpisodeContext() || !owner.source.supports(Cap.LIKE)) return
        val source = owner.source
        if (!owner.signedIn && source.supports(Cap.AUTH) && source.manifest?.auth?.required == true) {
            Router.openLogin(this)
            return
        }
        if (!episodeWrites.add(owner)) return
        lifecycleScope.launch {
            try {
                val target = !(episodeLiked ?: likedFor(owner) ?: false)
                if (owner != currentEpisodeContext()) return@launch
                val vid = owner.episode.takeIf { source.hasEpisodeContext() }.orEmpty()
                source.setLike(owner.item, target, episodeId = vid)
                if (owner == currentEpisodeContext()) {
                    episodeLiked = target
                    FpToast.show(this@PlayerActivity, getString(if (target) R.string.detail_liked else R.string.detail_like))
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (owner == currentEpisodeContext()) {
                    if (e is SourceException && e.code in listOf(401, 403) && source.supports(Cap.AUTH)) Router.openLogin(this@PlayerActivity)
                    else FpToast.show(this@PlayerActivity, e.message ?: getString(R.string.state_error))
                }
            } finally { episodeWrites.remove(owner) }
        }
    }

    private fun cloudFavoriteContext(): FavoriteOwner? {
        val context = currentEpisodeContext() ?: return null
        if (!context.source.usesHongguoCloudFavorites() || !context.source.supports(Cap.FAVORITE)) return null
        return FavoriteOwner(context.source, context.item, context.epoch, context.user)
    }

    private fun refreshCloudFavorite() {
        val owner = cloudFavoriteContext()
        if (owner == cloudFavoriteOwner) return
        cloudFavoriteRead?.cancel()
        cloudFavoriteOwner = owner
        cloudFavorited = false
        if (owner == null || !owner.source.account.loggedIn) return
        cloudFavoriteRead = lifecycleScope.launch {
            val saved = optionalContextCall { owner.source.hongguoShowFavorite(owner.itemId) }
            if (owner == cloudFavoriteContext() && cloudFavoriteJob?.isActive != true) cloudFavorited = saved == true
        }
    }

    private fun toggleCloudFavorite(adapter: SourceAdapter, id: String) {
        val owner = cloudFavoriteContext()?.takeIf { it.source === adapter && it.itemId == id } ?: return
        if (cloudFavoriteJob?.isActive == true) return
        if (!adapter.account.loggedIn) {
            if (adapter.supports(Cap.AUTH)) {
                pendingFavoriteLogin = { toggleCloudFavorite(adapter, id) }
                loginLauncher.launch(Router.loginIntent(this))
            }
            return
        }
        cloudFavoriteRead?.cancel()
        cloudFavoriteJob = lifecycleScope.launch {
            try {
                val target = !adapter.hongguoShowFavorite(id)
                if (owner != cloudFavoriteContext() || !adapter.account.loggedIn) return@launch
                adapter.setFavorite(id, target)
                if (owner == cloudFavoriteContext() && adapter.account.loggedIn) {
                    cloudFavorited = target
                    FpToast.show(this@PlayerActivity, getString(if (target) R.string.detail_favorited else R.string.gallery_unfavorited))
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (owner == cloudFavoriteContext()) {
                    if (e.isFavoriteAuthError() && adapter.supports(Cap.AUTH)) loginLauncher.launch(Router.loginIntent(this@PlayerActivity))
                    else FpToast.show(this@PlayerActivity, e.message ?: getString(R.string.state_error))
                }
            }
        }
    }

    private fun showWorkSeries(adapter: SourceAdapter, id: String) {
        if (!hasWorkSeries() || seriesOwner != (adapter to id)) return
        val rows = seriesItems
        PlayerOptionSheet(this, isTv).choices(getString(R.string.detail_seasons), rows.map { it.title }, -1) { index ->
            if (hasWorkSeries() && seriesOwner == (adapter to id)) {
                rows.getOrNull(index)?.let { Router.openDetail(this, it, adapter.record.id) }
            }
        }
    }

    private fun showMoreSheet(page: MorePage = MorePage.COMMON, returnFocus: MorePage? = null) {
        if (isFinishing || isDestroyed) return
        cancelHide()
        val adapter = source
        val guest = isTogetherGuest()
        val canDownload = !guest && !offlineMode && adapter?.supports(Cap.DOWNLOAD) == true && plan != null && stream != null
        val connections = if (canCast() && canDownload) R.string.player_menu_connections else R.string.prism_connect
        val titleId = when (page) {
            MorePage.COMMON -> R.string.action_more
            MorePage.SETTINGS -> R.string.player_menu_settings
            MorePage.CONNECTIONS -> R.string.prism_connect
        }
        val sheet = FpSheet(this, getString(titleId))
        val options = PlayerOptionSheet(this, isTv)
        val column = Ui.column(this).apply { setPadding(dp(14), 0, dp(14), dp(12)) }
        var focus: View? = null
        fun open(icon: String, label: Int, value: String = "", action: () -> Unit) =
            row(column, icon, getString(label), value = value) { sheet.dismiss(); action() }
        fun group(icon: String, label: Int, target: MorePage) {
            val entry = row(column, icon, getString(label), submenu = true) {
                sheet.dismiss()
                showMoreSheet(target)
            }
            if (returnFocus == target) focus = entry
        }
        if (page != MorePage.COMMON) {
            fun back() = showMoreSheet(returnFocus = page)
            open(FpIcons.arrow_back, R.string.player_menu_back, action = ::back)
            sheet.setOnCancelListener { back() }
        }
        when (page) {
            MorePage.COMMON -> {
                if (canChooseQuality()) open(FpIcons.high_quality, R.string.player_quality, qualityValue()) { showQualitySheet() }
                if (!guest) open(FpIcons.speed, R.string.player_speed, formatSpeed(playbackSpeed())) { showSpeedSheet() }
                if (canChooseEpisode()) open(FpIcons.list, R.string.player_episodes) { showEpisodesSheet() }
                val context = currentEpisodeContext()
                if (context != null) {
                    if (context.source.hasEpisodeContext() && context.source.supports(Cap.LIKE)) {
                        val liked = contextOwner == context && episodeLiked == true
                        open(if (liked) FpIcons.favorite else FpIcons.favorite_border,
                            if (liked) R.string.episode_like_remove else R.string.episode_like_add) { toggleEpisodeLike(context) }
                    }
                    if (context.source.supports(Cap.COMMENTS)) open(FpIcons.comment, R.string.episode_comment_title) {
                        if (context == currentEpisodeContext()) {
                            CommentsSheet.show(supportFragmentManager, context.source, currentWork(), context.episode)
                        }
                    }
                    if (context.source.usesHongguoCloudFavorites()) {
                        val owner = cloudFavoriteContext()
                        if (owner != null && (context.signedIn || context.source.supports(Cap.AUTH))) {
                            val saved = context.signedIn && owner == cloudFavoriteOwner && cloudFavorited
                            open(if (saved) FpIcons.star else FpIcons.star_border,
                                if (saved) R.string.detail_favorited else R.string.detail_favorite) {
                                toggleCloudFavorite(context.source, context.item)
                            }
                        }
                    }
                }
                if (adapter != null && hasWorkSeries()) {
                    val seriesItemId = itemId
                    open(FpIcons.list, R.string.detail_seasons) { showWorkSeries(adapter, seriesItemId) }
                }
                val tracksLabel = trackChoicesLabel()
                if (tracksLabel != null) open(FpIcons.subtitles, tracksLabel) { showTrackSheet() }
                group(FpIcons.settings, R.string.player_menu_settings, MorePage.SETTINGS)
                if (!offlineMode) group(FpIcons.cast, connections, MorePage.CONNECTIONS)
            }
            MorePage.SETTINGS -> {
                if (!guest && !offlineMode && (episodes.size > 1 || hasNext())) {
                    row(column, FpIcons.play_circle, getString(R.string.player_auto_next),
                        on = container.settings.settings.value.autoNext) {
                        container.settings.update { it.copy(autoNext = !it.autoNext) }
                    }
                }
                if (!guest && !offlineMode && adapter != null && !adapter.isShortDramaHome()) {
                    open(FpIcons.skip_next, R.string.skip_intro_outro) { showSkipSheet() }
                }
                val aspect = when (aspectMode) {
                    "zoom" -> R.string.player_aspect_zoom
                    "fill" -> R.string.player_aspect_fill
                    else -> R.string.player_aspect_fit
                }
                open(FpIcons.fullscreen, R.string.player_aspect, getString(aspect)) { showAspectSheet() }
                val boost = when (container.settings.settings.value.audioBoost) {
                    0 -> R.string.player_audio_boost_off
                    1 -> R.string.player_audio_boost_standard
                    2 -> R.string.player_audio_boost_strong
                    else -> R.string.player_audio_boost_auto
                }
                row(column, FpIcons.volume_up, getString(R.string.player_audio_boost_value, getString(boost))) {
                    sheet.dismiss()
                    showAudioBoostSheet()
                }
                if (pipSupported() && canEnterPlaybackPip()) open(FpIcons.picture_in_picture_alt, R.string.player_pip) { enterPip() }
                if (!offlineMode && adapter?.supports(Cap.DANMAKU) == true) {
                    open(FpIcons.subtitles, R.string.danmaku_settings) { Router.openDanmakuSettings(this) }
                }
            }
            MorePage.CONNECTIONS -> {
                if (canCast()) open(FpIcons.cast, R.string.cast_action) { showCastSheet() }
                if (canDownload) open(FpIcons.download, R.string.download_this_episode) { downloadCurrentEpisode() }
                open(FpIcons.group, R.string.together_title) { showTogetherSheet() }
                val session = together
                if (session?.isActive == true) {
                    val members = roomMembers.ifEmpty { session.memberSnapshot() }
                    if (members.isNotEmpty()) row(column, FpIcons.group, memberSummary(session, members)) {
                        sheet.dismiss()
                        showMembersSheet()
                    }
                }
                if (canSendDanmaku()) open(FpIcons.send, R.string.player_danmaku_send) { showDanmakuInput() }
            }
        }
        options.menu(sheet, column, focus)
    }

    private fun downloadCurrentEpisode() {
        val adapter = source ?: return
        val currentPlan = plan ?: return
        val currentStream = stream ?: return
        val streams = supportedStreams()
        if (streams.size > 1) {
            val options = PlayerOptionSheet(this, isTv)
            options.rows(
                getString(R.string.download_quality_title),
                options.streamChoices(streams),
                streams.indexOfFirst { it.url == currentStream.url },
            ) { index ->
                if (plan === currentPlan) enqueueDownload(adapter, currentPlan, streams[index])
            }
            return
        }
        streams.singleOrNull()?.let { enqueueDownload(adapter, currentPlan, it) }
    }

    private fun enqueueDownload(adapter: SourceAdapter, currentPlan: MediaPlan, selected: Stream) {
        val episode = episodes.firstOrNull { it.id == episodeId }
            ?: Episode(episodeId, episodeIndex, "", 0, null)
        val meta = container.downloads.meta(
            sourceId = adapter.record.id,
            itemId = itemId,
            episode = episode,
            seriesTitle = title,
            cover = cover,
            stream = selected,
            contentType = itemContentType,
        )
        MobileDownloadNotice.run(this, container.settings) {
            FpToast.show(this, getString(R.string.download_preparing))
            container.downloads.startForegroundHost()
            container.downloads.enqueueAsync(meta, currentPlan, selected) { result ->
                if (isFinishing || isDestroyed) return@enqueueAsync
                result.fold(
                    onSuccess = { added ->
                        FpToast.show(
                            this,
                            if (added) {
                                getString(R.string.download_episode_added, meta.episodeLabel)
                            } else {
                                getString(R.string.download_already)
                            },
                        )
                    },
                    onFailure = { error ->
                        FpToast.show(
                            this,
                            getString(
                                R.string.download_failed_start,
                                error.message ?: getString(R.string.state_error),
                            ),
                        )
                    },
                )
            }
        }
    }

    private fun showAspectSheet() {
        val values = listOf("fit", "zoom", "fill")
        val labels = listOf(
            getString(R.string.player_aspect_fit),
            getString(R.string.player_aspect_zoom),
            getString(R.string.player_aspect_fill),
        )
        choiceSheet(getString(R.string.player_aspect), labels, values.indexOf(aspectMode)) { index ->
            setAspectMode(values[index])
        }
    }

    private fun pipSupported(): Boolean =
        Build.VERSION.SDK_INT >= 26 && !isTv &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private fun canEnterPlaybackPip(): Boolean = active?.let { player ->
        !errorShown && player.playerError == null && player.currentMediaItem != null &&
            (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)
    } == true

    private fun enterPip() {
        if (!pipSupported()) {
            FpToast.show(this, getString(R.string.player_pip_unsupported))
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || pipMode || enteringPip || !canEnterPlaybackPip()) return
        val size = active?.videoSize
        var width = 16
        var height = 9
        if (size != null && size.width > 0 && size.height > 0) {
            width = size.width
            height = size.height
        }
        val ratio = width.toFloat() / height.toFloat()
        when {
            ratio > 2.39f -> { width = 239; height = 100 }
            ratio < 0.418f -> { width = 100; height = 239 }
        }
        val params = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(width, height))
            .build()
        enteringPip = true
        val accepted = try { enterPictureInPictureMode(params) } catch (_: IllegalStateException) { false }
        if (!accepted) enteringPip = false
    }

    private fun supportedTrackCount(tracks: Tracks, type: Int): Int = tracks.groups
        .filter { it.type == type }.sumOf { group -> (0 until group.length).count { group.isTrackSupported(it) } }

    private fun trackChoicesLabel(): Int? {
        val tracks = active?.currentTracks ?: return null
        val audio = supportedTrackCount(tracks, C.TRACK_TYPE_AUDIO) > 1
        val subtitles = supportedTrackCount(tracks, C.TRACK_TYPE_TEXT) > 0
        return when {
            audio && subtitles -> R.string.player_tracks
            subtitles -> R.string.player_subtitle
            audio -> R.string.transport_audio
            else -> null
        }
    }

    private fun showTrackSheet() {
        val player = active ?: return
        val tracks = player.currentTracks
        val labelId = trackChoicesLabel() ?: return
        val sheet = FpSheet(this, getString(labelId))
        val column = Ui.column(this)
        column.setPadding(dp(14), 0, dp(14), dp(16))
        var focus: View? = null

        fun addType(type: Int) {
            val header = Ui.label(
                this,
                getString(if (type == C.TRACK_TYPE_AUDIO) R.string.transport_audio else R.string.player_subtitle),
                if (isTv) 16f else 13f,
                Tokens.palette(this).textDim,
            )
            if (labelId == R.string.player_tracks) {
                androidx.core.view.ViewCompat.setAccessibilityHeading(header, true)
                column.addView(header, Ui.lp().apply {
                    marginStart = dp(14)
                    topMargin = dp(7)
                    bottomMargin = dp(3)
                })
            }
            for (group in tracks.groups) {
                if (group.type != type) continue
                for (index in 0 until group.length) {
                    if (!group.isTrackSupported(index)) continue
                    val format = group.getTrackFormat(index)
                    val label = format.label?.takeIf { it.isNotBlank() }
                        ?: languageName(format.language)
                        ?: getString(R.string.player_track_default)
                    val selected = group.isTrackSelected(index)
                    val row = trackRow(label, selected) {
                        sheet.dismiss()
                        if (player !== active || player.currentTracks != tracks) return@trackRow
                        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
                            .setTrackTypeDisabled(type, false)
                            .build()
                    }
                    if (selected && focus == null) focus = row
                    column.addView(row, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
                }
            }
            if (type == C.TRACK_TYPE_TEXT) {
                val disabled = !tracks.isTypeSelected(C.TRACK_TYPE_TEXT)
                val off = trackRow(getString(R.string.player_subtitle_off), disabled) {
                    sheet.dismiss()
                    if (player !== active || player.currentTracks != tracks) return@trackRow
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                        .build()
                }
                if (disabled && focus == null) focus = off
                column.addView(off, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
            }
        }

        if (labelId != R.string.player_subtitle) addType(C.TRACK_TYPE_AUDIO)
        if (labelId != R.string.transport_audio) addType(C.TRACK_TYPE_TEXT)
        PlayerOptionSheet(this, isTv).menu(sheet, column, focus)
    }

    private fun trackRow(label: String, selected: Boolean, action: () -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(this@PlayerActivity, 14), 0, Ui.dp(this@PlayerActivity, 14), 0)
            minimumHeight = dp(if (isTv) 56 else 48)
            isSelected = selected
            isClickable = true
            isFocusable = true
            FocusHelper.attach(this, 1.02f)
            setOnClickListener { action() }
        }
        row.addView(
            Ui.text(this, label, if (isTv) 18f else 15f, if (selected) Tokens.palette(this).text else Tokens.palette(this).textDim, bold = selected),
            Ui.lp(0, weight = 1f),
        )
        if (selected) {
            val check = FpIconView(this)
            check.setIcon(FpIcons.check, 18, Tokens.palette(this).text)
            row.addView(check, Ui.lp(Ui.dp(this, 20), Ui.dp(this, 20)))
        }
        return row
    }

    private fun languageName(code: String?): String? {
        if (code.isNullOrBlank()) return null
        return when (code.lowercase(Locale.ROOT)) {
            "zh", "zh-cn", "zh-hans", "chi", "zho" -> "中文"
            "zh-tw", "zh-hk", "zh-hant" -> "繁體中文"
            "en", "eng" -> "English"
            "ja", "jpn" -> "日本語"
            "ko", "kor" -> "한국어"
            else -> code
        }
    }

    private fun row(
        parent: LinearLayout,
        icon: String,
        label: String,
        value: String = "",
        on: Boolean? = null,
        submenu: Boolean = false,
        action: () -> Unit,
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(this@PlayerActivity, 14), 0, Ui.dp(this@PlayerActivity, 14), 0)
            minimumHeight = Ui.dp(this@PlayerActivity, if (isTv) 56 else 48)
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
            FocusHelper.attach(this, 1.02f)
        }
        val iconView = FpIconView(this)
        iconView.setIcon(icon, 20, Tokens.palette(this).textDim)
        row.addView(iconView, Ui.lp(dp(28), dp(28)).apply { rightMargin = dp(10) })
        val palette = Tokens.palette(this)
        row.addView(Ui.text(this, label, if (isTv) 18f else 15f, palette.text, maxLines = 2), Ui.lp(0, weight = 1f))
        if (value.isNotBlank()) {
            row.addView(Ui.text(this, value, if (isTv) 16f else 14f, palette.textDim, maxLines = 2).apply {
                maxWidth = dp(if (isTv) 188 else 104)
                gravity = Gravity.END
            }, Ui.lp().apply { marginStart = dp(8) })
        }
        if (submenu) row.addView(FpIconView(this).apply {
            setIcon(FpIcons.chevron_right, 19, palette.textDim)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, Ui.lp(dp(22), dp(24)).apply { marginStart = dp(8) })
        if (on != null) {
            val state = Ui.text(this, "", if (isTv) 17f else 14f)
            row.addView(state, Ui.lp().apply { marginStart = dp(8) })
            fun render(enabled: Boolean) {
                row.isSelected = enabled
                state.setText(if (enabled) R.string.transport_on else R.string.transport_off)
                state.setTextColor(if (enabled) Tokens.palette(this).text else Tokens.palette(this).textDim)
            }
            render(on)
            row.setOnClickListener {
                action()
                render(!row.isSelected)
            }
        }
        parent.addView(row, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT))
        return row
    }

    // ---------------------------------------------------------------- controls

    private fun showControls() {
        cancelHide()
        if (pipMode) return
        if (locked) {
            revealLock()
            return
        }
        if (!controlsVisible) {
            setChromeVisible(true)
            if (isTv) focusPlayerControl()
        }
        if (active?.isPlaying == true) scheduleHide()
    }

    private fun hideControls() {
        if (locked || !controlsVisible || seekBar.dragging) return
        cancelHide()
        setChromeVisible(false)
    }

    // Fade both scrims and both edge controls together. Remove hit testing, focus and
    // accessibility immediately, including when a tap reverses an in-flight fade.
    private fun setChromeVisible(show: Boolean, animate: Boolean = true) {
        controlsVisible = show
        controls.animate().cancel()
        controls.descendantFocusability = if (show) ViewGroup.FOCUS_AFTER_DESCENDANTS else ViewGroup.FOCUS_BLOCK_DESCENDANTS
        controls.importantForAccessibility = if (show) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        if (!show) controls.findFocus()?.clearFocus()
        val moving = animate && Ui.motionEnabled(this)
        val shift = if (show || !moving) 0f else dp(8).toFloat()
        controlsTop.animate().cancel()
        controlsBottom.animate().cancel()
        if (moving) {
            controlsTop.animate().translationY(-shift).setDuration(170L).start()
            controlsBottom.animate().translationY(shift).setDuration(170L).start()
        } else {
            controlsTop.translationY = 0f
            controlsBottom.translationY = 0f
            controls.alpha = if (show) 1f else 0f
            controls.visibility = if (show) View.VISIBLE else View.INVISIBLE
            return
        }
        if (show) controls.visibility = View.VISIBLE
        controls.animate().alpha(if (show) 1f else 0f).setDuration(180L)
            .withEndAction { if (!controlsVisible) controls.visibility = View.INVISIBLE }
            .start()
    }

    private fun scheduleHide() {
        cancelHide()
        if (!hasWindowFocus() || !controlsVisible || locked || seekBar.dragging || active?.isPlaying != true || errorOverlay.isShown) return
        handler.postDelayed(hideControls, if (isTv) 6000L else 3500L)
    }

    private fun cancelHide() {
        handler.removeCallbacks(hideControls)
    }

    private fun revealLock() {
        handler.removeCallbacks(hideLock)
        lockOverlay.visibility = View.VISIBLE
        if (isTv) lockOverlay.requestFocus() else handler.postDelayed(hideLock, 3500L)
    }

    private fun setLocked(value: Boolean) {
        locked = value
        statusHost.visibility = if (value) View.INVISIBLE else View.VISIBLE
        if (value) {
            cancelHide()
            setChromeVisible(false, animate = false)
            hud.dismiss()
            for (pulse in listOf(seekPulseLeft, seekPulseRight)) {
                pulse.animate().cancel()
                pulse.visibility = View.GONE
            }
            revealLock()
        } else {
            handler.removeCallbacks(hideLock)
            lockOverlay.visibility = View.GONE
            showControls()
        }
    }

    private fun updateTransport() {
        val visible = active != null && !isTogetherGuest() &&
            loadingOverlay.visibility != View.VISIBLE && errorOverlay.visibility != View.VISIBLE
        val wasVisible = transport.visibility == View.VISIBLE
        val focusedButton = transport.findFocus()
        prevButton.visibility = if (visible && !offlineMode && hasPrevious()) View.VISIBLE else View.GONE
        nextButton.visibility = if (visible && !offlineMode && hasNext()) View.VISIBLE else View.GONE
        transport.visibility = if (visible) View.VISIBLE else View.GONE
        if (isTv && controlsVisible && !locked) {
            val lostFocus = focusedButton != null && !focusedButton.isShown
            if (lostFocus || visible && !wasVisible && (currentFocus == null || moreButton.isFocused)) {
                focusPlayerControl()
            }
        }
    }

    private fun showLoading(text: String) {
        loadingShowRunnable?.let(handler::removeCallbacks)
        loadingShowRunnable = null
        loadingText.text = text
        loadingOverlay.visibility = View.VISIBLE
        updateTransport()
    }

    private fun showLoadingDelayed(text: String) {
        loadingShowRunnable?.let(handler::removeCallbacks)
        loadingText.text = text
        val runnable = Runnable {
            loadingShowRunnable = null
            loadingOverlay.visibility = View.VISIBLE
            updateTransport()
        }
        loadingShowRunnable = runnable
        handler.postDelayed(runnable, 350)
    }

    private fun hideLoading() {
        loadingShowRunnable?.let(handler::removeCallbacks)
        loadingShowRunnable = null
        loadingOverlay.visibility = View.GONE
        updateTransport()
    }

    private fun showError(message: String) {
        hideLoading()
        errorText.text = message
        errorOverlay.visibility = View.VISIBLE
        updateTransport()
        showControls()
        if (isTv) errorOverlay.requestFocus()
        cancelHide()
    }

    private fun showPlaybackError(error: PlaybackException) {
        errorShown = true
        showError(error.friendlyMessage())
        if (isDecoderError(error)) {
            errorText.text = getString(R.string.player_error_decode) + "\n" + getString(R.string.player_error_decode_hint)
        }
    }

    private fun format(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        return String.format(Locale.getDefault(), "%02d:%02d", total / 60, total % 60)
    }

    private fun formatSpeed(value: Float): String {
        val text = if (abs(value - value.toInt()) < 0.01f) value.toInt().toString()
        else value.toString().trimEnd('0').trimEnd('.')
        return "$text×"
    }

    // ---------------------------------------------------------------- gestures

    private inner class PlayerGesture : View.OnTouchListener {
        private val detector = android.view.GestureDetector(this@PlayerActivity, object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (locked) {
                    revealLock()
                    return true
                }
                if (controlsVisible) hideControls() else showControls()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (locked) return true
                val third = gestureLayer.width / 3f
                when {
                    e.x < third -> seekBy(-seekStepMs)
                    e.x > third * 2f -> seekBy(seekStepMs)
                    else -> togglePlay()
                }
                return true
            }
        })
        private val scaleDetector = ScaleGestureDetector(this@PlayerActivity, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                handler.removeCallbacks(longPress)
                pinchScale = 1f
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                pinchScale *= detector.scaleFactor
                when {
                    pinchScale > 1.22f -> setAspectMode("zoom")
                    pinchScale < 0.82f -> setAspectMode("fit")
                }
                return true
            }
        })
        private var pinchScale = 1f
        private var pinching = false
        private var episodeHint = 0
        private var startX = 0f
        private var startY = 0f
        private var mode = 0 // 0 none, 1 seek, 2 volume, 3 brightness, 4 episode
        private var startValue = 0f
        private var startPosition = 0L
        private var targetPosition = 0L
        private var longPressed = false
        private var speedGestureHandled = false
        private var speedBeforeHold = 1f
        private var maxDistance = 0f
        private val slop = ViewConfiguration.get(this@PlayerActivity).scaledTouchSlop
        private val longPress = Runnable {
            // A short vertical drag before the timeout is still a hold: users
            // press, then slide up/down expecting 2x, not an episode switch.
            // A deliberate swipe (>28dp) keeps its normal seek/volume/episode
            // behaviour instead.
            if (!isTogetherGuest() && !longPressed && mode != 1 && active?.isPlaying == true &&
                maxDistance <= Ui.dp(this@PlayerActivity, 28)
            ) {
                longPressed = true
                speedGestureHandled = false
                speedBeforeHold = active?.playbackParameters?.speed ?: 1f
                active?.setPlaybackSpeed(2f)
                handler.removeCallbacks(hideHud)
                hud.notice(getString(if (speedLocked) R.string.speed_locked_hint else R.string.speed_hold_hint))
            }
        }

        override fun onTouch(v: View, event: MotionEvent): Boolean {
            if (locked) {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) revealLock()
                return true
            }
            scaleDetector.onTouchEvent(event)
            if (event.pointerCount > 1) {
                handler.removeCallbacks(longPress)
                if (!pinching && (mode != 0 || longPressed)) hud.dismiss()
                if (longPressed) active?.setPlaybackSpeed(if (speedLocked) 2f else speedBeforeHold)
                pinching = true
                longPressed = false
                mode = 0
                return true
            }
            if (event.actionMasked == MotionEvent.ACTION_DOWN) pinching = false
            if (pinching) return true
            detector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    seekThumb?.hide()
                    episodeHint = 0
                    startX = event.x
                    startY = event.y
                    mode = 0
                    longPressed = false
                    speedGestureHandled = false
                    maxDistance = 0f
                    startPosition = active?.currentPosition ?: 0
                    targetPosition = startPosition
                    startValue = active?.volume ?: playbackVolume
                    handler.postDelayed(longPress, 300)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - startX
                    val dy = event.y - startY
                    maxDistance = max(maxDistance, hypot(dx, dy))
                    if (mode == 0 && !longPressed && (abs(dx) > slop || abs(dy) > slop)) {
                        val guest = isTogetherGuest()
                        mode = when {
                            // Guests may adjust local volume/brightness, but not
                            // seek or change episodes; the host owns both.
                            abs(dx) > abs(dy) -> if (guest) 0 else 1
                            source?.isShortDramaHome() == true -> if (guest) 0 else 4
                            startX > gestureLayer.width / 2f -> 2
                            else -> 3
                        }
                        if (mode != 0) handler.removeCallbacks(hideHud)
                        if (mode == 2) startValue = active?.volume ?: playbackVolume
                        if (mode == 3) startValue = 1f - (dimOverlay.alpha / 0.75f).coerceIn(0f, 1f)
                    }
                    if (longPressed) {
                        val dy = event.y - startY
                        if (!speedGestureHandled && abs(dy) > Ui.dp(this@PlayerActivity, 36)) {
                            speedGestureHandled = true
                            hud.notice(getString(if (speedLocked) R.string.speed_release_unlock else R.string.speed_release_lock))
                        }
                        return true
                    }
                    when (mode) {
                        1 -> {
                            val delta = dx / gestureLayer.width * 0.9f * duration()
                            targetPosition = (startPosition + delta).toLong().coerceIn(0, duration())
                            previewSeek(targetPosition, startPosition)
                        }
                        2 -> {
                            val value = (startValue - dy / gestureLayer.height).coerceIn(0f, 1f)
                            playbackVolume = value
                            active?.volume = value
                            hud.level(true, value)
                        }
                        3 -> {
                            val value = (startValue - dy / gestureLayer.height).coerceIn(0f, 1f)
                            dimOverlay.alpha = (1f - value) * 0.75f
                            hud.level(false, value)
                        }
                        4 -> {
                            val threshold = Ui.dp(this@PlayerActivity, 48)
                            val hint = when {
                                dy < -threshold -> R.string.prism_swipe_next
                                dy > threshold -> R.string.prism_swipe_previous
                                else -> 0
                            }
                            if (hint != episodeHint) {
                                episodeHint = hint
                                if ((hint == R.string.prism_swipe_next && hasNext()) ||
                                    (hint == R.string.prism_swipe_previous && hasPrevious())
                                ) hud.notice(getString(hint)) else hud.dismiss()
                            }
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPress)
                    val released = event.actionMasked == MotionEvent.ACTION_UP
                    if (longPressed) {
                        if (released && speedGestureHandled) {
                            setSpeedLocked(!speedLocked)
                        } else {
                            active?.setPlaybackSpeed(if (speedLocked) 2f else speedBeforeHold)
                            hud.dismiss()
                        }
                        longPressed = false
                        speedGestureHandled = false
                        mode = 0
                        return true
                    }
                    if (released && mode == 1) {
                        active?.seekTo(targetPosition)
                        seekBar.positionMs = targetPosition
                        showControls()
                        markHostSeek(targetPosition)
                    } else if (released && mode == 4) {
                        val dy = event.y - startY
                        when {
                            dy < -Ui.dp(this@PlayerActivity, 48) && hasNext() -> playNext()
                            dy > Ui.dp(this@PlayerActivity, 48) && hasPrevious() -> playPrevious()
                        }
                    }
                    if (mode != 0) {
                        hud.dismiss()
                        seekThumb?.hide()
                    }
                    mode = 0
                }
            }
            return true
        }
    }

    // ---------------------------------------------------------------- lifecycle

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Keep the originating TV action reachable while a modal owns input.
        if (!::controls.isInitialized) return
        if (hasFocus) scheduleHide() else cancelHide()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (!locked && !controlsVisible) {
                    showControls()
                    return true
                }
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (!locked && (!controlsVisible || currentFocus == null)) {
                    if (isTogetherGuest()) denyGuestControl(R.string.together_host_controls_episode)
                    else playNext()
                    return true
                }
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (!locked && (!controlsVisible || currentFocus == null)) {
                    if (isTogetherGuest()) denyGuestControl(R.string.together_host_controls_episode)
                    else playPrevious()
                    return true
                }
            }
            KeyEvent.KEYCODE_MENU -> {
                if (!locked) {
                    showMoreSheet()
                    return true
                }
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (!locked && (!controlsVisible || currentFocus == null)) {
                    if (isTogetherGuest()) {
                        denyGuestControl()
                        return true
                    }
                    val step = if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -10_000L else 10_000L
                    val target = ((active?.currentPosition ?: 0) + step).coerceIn(0, duration())
                    active?.seekTo(target)
                    seekBar.positionMs = target
                    showControls()
                    markHostSeek(target)
                    return true
                }
            }
            // Only navigation keys may wake the controls. Other keys, including
            // system Back, continue to their registered handlers unchanged.
            else -> return super.onKeyDown(keyCode, event)
        }
        showControls()
        return super.onKeyDown(keyCode, event)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (container.settings.settings.value.autoPip && pipSupported() && !pipMode && !locked) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        val entered = isInPictureInPictureMode && !pipMode
        pipMode = isInPictureInPictureMode
        enteringPip = false
        if (isInPictureInPictureMode) {
            playbackSuspended = false
            BackgroundPlaybackService.stop(this)
            if (entered && canEnterPlaybackPip() && !isTogetherGuest()) {
                userPaused = false
                PlaybackBridge.pausedByUser = false
                active?.playWhenReady = true
            }
            if (ticker == null && active != null) startTicker()
            cancelHide()
            setChromeVisible(false, animate = false)
            lockOverlay.visibility = View.GONE
            statusHost.visibility = View.INVISIBLE
            danmaku.visibility = View.GONE
        } else {
            danmaku.visibility = View.VISIBLE
            statusHost.visibility = if (locked) View.INVISIBLE else View.VISIBLE
            showControls()
        }
    }

    override fun onPause() {
        super.onPause()
        cancelHide()
        if (!pipMode && !enteringPip) {
            val keepPlaying = container.settings.settings.value.backgroundPlay &&
                active?.isPlaying == true && !isFinishing
            playbackSuspended = !keepPlaying
            if (keepPlaying) {
                PlaybackBridge.pausedByUser = false
                BackgroundPlaybackService.start(this)
            } else {
                active?.playWhenReady = false
                ticker?.cancel()
                ticker = null
                lastSamplePosition = -1L
                playbackDiagnostics.onBuffering(false)
                if (together?.isActive == true) cancelPreload() else discardBackgroundPreload()
            }
        }
        saveHistory(forceCloud = true)
    }

    override fun onResume() {
        super.onResume()
        playbackSuspended = false
        setFullscreen(true)
        applyBars()
        BackgroundPlaybackService.stop(this)
        if (PlaybackBridge.pausedByUser) userPaused = true
        if (ticker == null && active != null) startTicker()
        if (!userPaused && !PlaybackBridge.pausedByUser && active != null && !errorShown) {
            active?.playWhenReady = true
        }
        applyDanmakuSettings()
        updateDanmakuButton(danmaku.showDanmaku)
        if (danmaku.showDanmaku && active != null && danmakuLines.isEmpty()) loadDanmaku()
        scheduleHide()
    }

    override fun onDestroy() {
        playbackDiagnostics.end()
        decoderNames.clear()
        cancelHandoff()
        cancelHide()
        loadingShowRunnable?.let(handler::removeCallbacks)
        loadingShowRunnable = null
        handler.removeCallbacks(hideHud)
        handler.removeCallbacks(hideLock)
        ticker?.cancel()
        thumbJob?.cancel()
        danmakuJob?.cancel()
        playJob?.cancel()
        preloadJob?.cancel()
        preloadJob = null
        saveHistory(forceCloud = true)
        PlaybackBridge.player = null
        PlaybackBridge.pausedByUser = false
        BackgroundPlaybackService.stop(this)
        runCatching { DLNACast.cleanup() }
        val session = together
        if (session != null && session.isActive) {
            if (session.isHost) {
                // The host may be leaving to pick another show. Tell guests to
                // pause on the current frame, but keep the room/relay alive;
                // the next PlayerActivity rebinds and broadcasts the new item.
                val player = active
                if (player != null && player.playbackState != Player.STATE_IDLE) {
                    session.broadcast(
                        itemId,
                        episodeId,
                        false,
                        player.currentPosition,
                        playbackSpeed(),
                        sourceId,
                        title,
                        cover,
                        episodeIndex,
                    )
                }
                session.clearListener()
            } else {
                session.stop()
            }
        }
        together = null
        handler.removeCallbacks(togetherTicker)
        audioEnhancers.values.forEach { runCatching { it.release() } }
        audioEnhancers.clear()
        enhancerSessions.clear()
        runCatching { playerA?.release() }
        runCatching { playerB?.release() }
        playerA = null
        playerB = null
        active = null
        standby = null
        super.onDestroy()
    }
}

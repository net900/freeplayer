import 'dart:async';

import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../app/app_controller.dart';
import '../../app/app_scope.dart';
import '../../l10n/strings.dart';
import '../agent_bridge/agent_probe.dart';
import '../decryptor/decrypt_proxy.dart';
import '../gateway/gateway_errors.dart';
import '../gateway/source_api.dart';
import '../logging/app_log.dart';
import '../platform/platform.dart';
import '../player/bvc2_playback_engine.dart';
import '../player/playback_engine.dart';
import '../player/playback_pool.dart';
import '../player/stream_probe.dart';
import '../renderer/page_registry.dart';
import '../sp/models.dart';
import '../sp/page_types.dart';
import '../sp/quality.dart';
import '../theme/app_theme.dart';
import '../theme/tokens.dart';
import 'common.dart';
import '../widgets/cover_image.dart';
import '../widgets/short_video_gestures.dart';
import 'home_feed_widgets.dart';
import 'loading.dart';
import 'navigation.dart';
import 'login_sheet.dart';
import 'page_title.dart';
import 'player_page.dart';
import 'route.dart';
import 'search_page.dart';

/// Home is a full-screen vertical feed. The glass bar on top switches the
/// source-provided tab; one wheel notch moves one video.
class HomeFeedPage extends StatefulWidget {
  const HomeFeedPage({
    super.key,
    required this.ctx,
    this.bottomInset = 0,
    this.visible = true,
  });

  final PageContext ctx;

  /// False while another phone tab covers the feed. The page stays mounted
  /// (list, card, position), only the decoder is paused.
  final bool visible;

  /// Lifts the overlay (caption, watch-all strip, action rail) above the
  /// mobile text navigation that floats over the video. The video itself
  /// still paints edge to edge behind the labels.
  final double bottomInset;

  @override
  State<HomeFeedPage> createState() => _HomeFeedPageState();
}

class _FeedCacheEntry {
  _FeedCacheEntry(this.items, this.next, this.at);

  final List<Item> items;
  final String next;
  final DateTime at;
}

/// The feed as the viewer left it. This lives in memory across sidebar pages,
/// so coming back from 搜索/排行榜 does not reload the list or warm anything;
/// only tapping the active 推荐 tab starts a fresh load.
class _FeedSession {
  _FeedSession(this.channel, this.items, this.next, this.index, this.at);

  final String channel;
  final List<Item> items;
  final String next;
  final int index;
  final DateTime at;
}

class _HomeFeedPageState extends State<HomeFeedPage> {
  static const _pageSize = 20;
  // Reopening a source used to start from a blank spinner until the gateway
  // answered. The last first page is metadata only and is shown immediately
  // while the fresh one loads.
  static final Map<String, _FeedCacheEntry> _feedCache = {};
  static final Map<String, _FeedSession> _sessions = {};

  // The active card plus N neighbours, opened paused. N comes from
  // 设置 → 预加载数量.
  late final PlaybackPool _pool;
  late final int _preloadAhead;

  PlaybackEngine get _engine => _pool.active;

  PageController _pageController = PageController();
  final FocusNode _focusNode = FocusNode();
  final ShortVideoGestureController _gestures = ShortVideoGestureController();

  // Tabs are source data, never shell defaults: the UI manifest carries them.
  List<HomeTab> _tabs = const [];
  HomeTab? _tab;
  late final _FeedAgentProbe _agentProbe = _FeedAgentProbe(this);

  List<Item> _items = const [];
  String _itemsKey = '';
  final Map<String, ItemStats> _stats = {};
  final Map<String, MediaPlan> _plans = {};
  final Set<String> _warming = {};

  int _index = 0;
  // The page the wheel burst is heading for. _index only updates when the
  // animation lands, so rapid notches used to all target the same page and a
  // five-notch flick advanced two videos.
  int? _jumpTarget;
  String _playingEpisodeId = '';
  bool _loading = true;
  bool _loadingMore = false;
  bool _opening = false;
  // True once the shared engine has painted a feed frame. Swipes after that
  // keep the old picture and switch underneath it instead of showing a cover
  // and spinner for every card.
  bool _hadFrame = false;
  // A card adopted from a warmed spare already has a decoded picture; do not
  // keep the previous card's frame on top until mpv's position starts moving
  // (that lag showed as a frozen picture for 1–2 s after a swipe).
  bool _revealedOnAdopt = false;
  bool _startupFrameReported = false;

  /// Timestamp of the last card open, used to log the wait for its first
  /// decoded frame (the moment the loading curtain actually disappears).
  DateTime? _openWaitingSince;
  Timer? _framePulse;
  // Feed stall state for the buffering hint: position not moving even though a
  // card should be playing.
  bool _feedStalled = false;
  Duration _pulsePos = Duration.zero;
  DateTime _pulseAt = DateTime.now();
  bool _started = false;
  bool _deferredForCore = false;
  String? _error;
  String _next = '';
  // Playback position per feed card: swiping away and back must resume where
  // the viewer left, not restart the drama.
  String? _playingId;
  final Map<String, Duration> _resume = {};
  bool _needsLogin = false;
  // Cards whose stream cannot be decoded. A dead CDN address or a non-video
  // item must not pin the feed on an error panel; the viewer is moved to the
  // next card instead.
  final Set<String> _badCards = {};
  int _brokenSkips = 0;
  // The feed starts with sound, but the top-right control must be able to
  // silence it without entering the full player. The choice follows card
  // changes because preloaded engines open at 100%.
  bool _muted = false;
  // The launch mute exists so the welcome card never leaks audio. It must be
  // lifted as soon as the first frame is on screen, otherwise the whole
  // session plays silently.
  bool _mutedAtStartup = false;
  SourceApi? _api;
  Timer? _openTimer;
  int _openToken = 0;
  int _epoch = 0;
  int _lastWheelMs = 0;
  int _retryIndex = -1;
  Timer? _openWatchdog;
  // Some tabs only carry a card-sized upstream cell; after it runs out the
  // feed continues from the category the source attached to that tab, so
  // swiping never hits a wall.
  bool _categoryFallback = false;
  String _categoryTag = '';
  AppController? _controller;

  @override
  void initState() {
    super.initState();
    AgentProbes.push(_agentProbe);
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    final controller = AppScope.controllerOf(context);
    if (!identical(controller, _controller)) {
      _controller?.removeListener(_onController);
      _controller = controller;
      controller.addListener(_onController);
    }
    if (_started) return;
    _started = true;
    _preloadAhead = controller.settings.preloadAhead.clamp(1, 4);
    _pool = PlaybackPool(size: _preloadAhead + 1, fit: BoxFit.cover);
    // The welcome card covers the feed until the first frame paints. Opening
    // the card for that frame must not leak audio out of the loading screen.
    _muted = !controller.firstFrameReady;
    _mutedAtStartup = _muted;
    _startFramePulse();
    _api = controller.sourceApi;
    // The stored core gateway still carries the previous session's port until
    // attachLocalCore replaces it. Starting the feed now would spend the
    // request timeout on a port nothing is listening on.
    if (controller.coreStarting && controller.activeSourceIsCore) {
      _deferredForCore = true;
      return;
    }
    _beginFeedLoad(controller);
  }

  void _beginFeedLoad(AppController controller) {
    _api = controller.sourceApi;
    final configured = controller.uiManifest?.homeTabs ?? const <HomeTab>[];
    if (configured.isNotEmpty) {
      setState(() {
        _tabs = configured;
        _tab = configured.first;
      });
      unawaited(_load());
    } else {
      unawaited(_bootstrapTabs());
    }
  }

  /// The source can arrive after the first paint: the bundled core starts in
  /// the background, so the page is built while [sourceApi] is still null.
  /// Once it appears, load the feed instead of leaving the empty state.
  void _onController() {
    final controller = _controller;
    if (controller == null || !mounted) return;
    // The shell replaces this page when the source changes; do not start a
    // second feed request from the page that is already on its way out.
    if (widget.ctx.sourceId.isNotEmpty &&
        controller.activeSourceId != widget.ctx.sourceId) {
      return;
    }
    if (controller.coreStarting) return;
    if (_deferredForCore) {
      _deferredForCore = false;
      _beginFeedLoad(controller);
      return;
    }
    final api = controller.sourceApi;
    if (api == null || identical(api, _api)) return;
    _beginFeedLoad(controller);
  }

  @override
  void didUpdateWidget(HomeFeedPage oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.visible == widget.visible) return;
    if (!widget.visible) {
      // 发现/我的 is on top: keep the card and its position, stop decoding.
      unawaited(_engine.pause());
    } else if (_engine.snapshot.value.ready) {
      unawaited(_engine.play());
    }
  }

  @override
  void dispose() {
    AgentProbes.remove(_agentProbe);
    _controller?.removeListener(_onController);
    // Remember the list for the return trip. Switching to 搜索/排行榜 must not
    // reload or prefetch the feed; tapping the active 推荐 tab is the only
    // thing that refreshes it.
    final tab = _tab;
    final api = _api;
    if (tab != null && api != null && _items.isNotEmpty) {
      _sessions[api.sourceId] = _FeedSession(
        tab.channel,
        List<Item>.unmodifiable(_items),
        _next,
        _index,
        DateTime.now(),
      );
    }
    _openTimer?.cancel();
    _framePulse?.cancel();
    _openWatchdog?.cancel();
    _moreTimer?.cancel();
    _pageController.dispose();
    _focusNode.dispose();
    unawaited(_pool.dispose());
    super.dispose();
  }

  /// Older gateways do not ship `home_tabs` in the UI manifest; ask the
  /// dedicated endpoint instead of inventing a default tab.
  Future<void> _bootstrapTabs() async {
    final api = AppScope.controllerOf(context).sourceApi;
    if (api == null) {
      if (mounted) setState(() => _loading = false);
      return;
    }
    try {
      final tabs = await api.tabs();
      if (!mounted) return;
      if (tabs.isEmpty) {
        setState(() => _loading = false);
        return;
      }
      // Returning from another sidebar page: reopen the tab the viewer left,
      // not always 推荐.
      final session = _sessions[api.sourceId];
      var selected = tabs.first;
      if (session != null) {
        for (final tab in tabs) {
          if (tab.channel == session.channel) {
            selected = tab;
            break;
          }
        }
      }
      setState(() {
        _tabs = tabs;
        _tab = selected;
      });
      await _load();
    } on Object {
      if (mounted) setState(() => _loading = false);
    }
  }

  Future<void> _load({bool force = false}) async {
    final api = AppScope.controllerOf(context).sourceApi;
    final tab = _tab;
    if (api == null || tab == null) {
      if (mounted) setState(() => _loading = false);
      return;
    }
    if (!mounted) return;
    // A return from another sidebar page restores the list in memory; only a
    // tap on the active 推荐 tab (force) asks the gateway for fresh cards.
    final session = force ? null : _sessions[api.sourceId];
    final restored = session != null &&
            session.channel == tab.channel &&
            DateTime.now().difference(session.at) <
                const Duration(minutes: 30) &&
            session.items.isNotEmpty
        ? session
        : null;
    final loadStarted = DateTime.now();
    final epoch = ++_epoch;
    final cacheKey = '${api.sourceId}|${tab.channel}';
    final cached = _feedCache[cacheKey];
    final reuseCached = restored == null &&
        cached != null &&
        _itemsKey != cacheKey &&
        DateTime.now().difference(cached.at) < const Duration(minutes: 5);
    final target = restored == null
        ? 0
        : restored.index.clamp(0, restored.items.length - 1);
    if (restored != null) {
      if (!_pageController.hasClients) {
        _pageController.dispose();
        _pageController = PageController(initialPage: target);
      } else {
        WidgetsBinding.instance.addPostFrameCallback((_) {
          if (mounted && _pageController.hasClients) {
            _pageController.jumpToPage(target);
          }
        });
      }
    }
    // A card that was opening belongs to the previous tab; its completion
    // must not start playing over the new one. Likewise, cancel any plan
    // warm-up chain still running for the old list.
    _openToken++;
    _planPrefetchToken++;
    _preloadToken++;
    _warmCursor = 0;
    _moreTimer?.cancel();
    _moreAttempt = 0;
    _warming.clear();
    unawaited(_pool.pauseAll());
    _pool.forgetPreloads();
    setState(() {
      _loading = true;
      _loadingMore = false;
      _error = null;
      // The previous tab's cards stay on screen until the new page arrives:
      // blanking to black and showing a spinner made every switch feel like
      // a fresh launch, even when the answer took 200 ms.
      _stats.clear();
      _plans.clear();
      _index = target;
      _jumpTarget = restored == null ? null : target;
      _needsLogin = false;
      if (restored != null) {
        _items = restored.items;
        _next = restored.next;
        _itemsKey = cacheKey;
        _loading = false;
      } else if (reuseCached) {
        _items = cached.items;
        _next = cached.next;
        _itemsKey = cacheKey;
      } else {
        _next = '';
      }
    });
    _hydrateStats();
    if (restored != null) {
      AppLog.write('feed ${tab.channel} restore n=${_items.length} at=$target');
      unawaited(() async {
        await _pool.pauseAll();
        if (!mounted || epoch != _epoch) return;
        _openAt(target);
        _scheduleWarm();
      }());
      return;
    }
    AppLog.write('feed ${tab.channel} start cache=$reuseCached');
    if (reuseCached && _items.isNotEmpty) {
      // Start the cached first card while the fresh page is in flight; the
      // network response usually confirms the same card and does not reopen
      // it again. Wait for the outgoing stream to pause first, otherwise its
      // late pause can land on the new one.
      unawaited(() async {
        await _pool.pauseAll();
        if (!mounted || epoch != _epoch) return;
        _openAt(0);
      }());
    }
    try {
      final page = await api.feed(
        channel: tab.channel,
        limit: _pageSize,
        refresh: force,
      );
      if (!mounted || epoch != _epoch) return;
      var items = page.items;
      var next = page.next;
      final tag = _categoryTagFor(tab);
      if (next.isEmpty && tag.isNotEmpty) {
        // The tab's cell is a short list: top it up from its category.
        try {
          final more = await api.category(tag: tag, limit: 20);
          if (!mounted || epoch != _epoch) return;
          final seen = items.map((item) => item.id).toSet();
          items = [...items, ...more.items.where((i) => !seen.contains(i.id))];
          next = more.next;
          _categoryFallback = true;
          _categoryTag = tag;
        } on Object {
          // Keep the tab's own page when the category fails.
        }
      }
      setState(() {
        _items = items;
        _next = next;
        _itemsKey = cacheKey;
        _loading = false;
      });
      _hydrateStats();
      AppLog.write('feed ${tab.channel} page n=${items.length} '
          '${DateTime.now().difference(loadStarted).inMilliseconds}ms');
      if (items.isNotEmpty) {
        _feedCache[cacheKey] = _FeedCacheEntry(
          items,
          next,
          DateTime.now(),
        );
        while (_feedCache.length > 12) {
          _feedCache.remove(_feedCache.keys.first);
        }
      }
      if (_items.isEmpty) return;
      if (_pageController.hasClients) _pageController.jumpToPage(0);
      _jumpTarget = 0;
      // Start the first card's /play while the page settles: the open then
      // awaits an in-flight plan instead of issuing it in front of the viewer
      // (measured 700+ ms on a cold card).
      unawaited(_planFor(api, _items.first, transcode: false, preview: true)
          .then<void>((_) {}, onError: (_) {}));
      if (!_opening) {
        if (_playingId != _items.first.id) {
          _openAt(0);
        } else if (force) {
          // The fresh page still starts with the card on screen; restart it
          // so tapping 推荐 has a visible effect.
          unawaited(_engine.seek(Duration.zero));
          unawaited(_engine.play());
        }
      }
      // Pull pages right away so the session starts with ~20 cards and their
      // play plans decrypted, instead of waiting for a swipe.
      _fillStartup();
    } on Object catch (error) {
      if (!mounted || epoch != _epoch) return;
      if (error is SpException && error.code == SpErrorCode.unauthorized) {
        setState(() {
          _needsLogin = true;
          _loading = false;
        });
        return;
      }
      setState(() {
        // A cached page stays usable when the refresh fails; do not put an
        // error panel over a feed the viewer can still browse.
        _error = _items.isEmpty ? describeGatewayError(error) : null;
        _loading = false;
      });
    }
  }

  Future<void> _fillStartup() async {
    final epoch = _epoch;
    // The first upstream page is only a handful of cards and each following
    // page is slow. Fill a real buffer in the background while the viewer is
    // still on the first card, instead of waiting for the swipe to reach the
    // end of the list (which is what showed 加载中 after a few swipes).
    // Let the first card finish opening before pulling more pages; those
    // requests compete with the plan and media of the video the viewer is
    // opening right now.
    final startDeadline = DateTime.now().add(const Duration(seconds: 4));
    while (mounted && !_hadFrame && DateTime.now().isBefore(startDeadline)) {
      await Future<void>.delayed(const Duration(milliseconds: 100));
    }
    // A rapid browse can pass twenty cards before stopping. Keep enough of a
    // buffer that reaching the next upstream page is never in the user's way:
    // pages are 8-24 s, and the list used to end after a dozen swipes.
    for (var page = 0;
        page < 5 &&
            mounted &&
            epoch == _epoch &&
            _items.length < 36 &&
            _next.isNotEmpty;
        page++) {
      // _loadMore may already be filling the tail (the page-change path).
      var waited = 0;
      while (mounted && _loadingMore && waited < 15000) {
        await Future<void>.delayed(const Duration(milliseconds: 100));
        waited += 100;
      }
      if (!mounted || epoch != _epoch || _items.length >= 36 || _next.isEmpty) {
        break;
      }
      final started = DateTime.now();
      await _loadMore();
      AppLog.write('feed fill page $page n=${_items.length} '
          '${DateTime.now().difference(started).inMilliseconds}ms');
    }
  }

  /// Category tag that can extend a short home tab, supplied by the source.
  String _categoryTagFor(HomeTab tab) => tab.categoryTag;

  // A page request can take 24 s and still time out; without these the list
  // just stopped at the last card and the viewer could not scroll any further.
  Timer? _moreTimer;
  int _moreAttempt = 0;
  bool _moreWaiting = false;

  void _scheduleMoreRetry() {
    _moreTimer?.cancel();
    const delays = [2, 4, 8, 15];
    final seconds = delays[_moreAttempt < delays.length ? _moreAttempt : 3];
    _moreAttempt++;
    AppLog.write('feed more retry in ${seconds}s (attempt $_moreAttempt)');
    _moreTimer = Timer(Duration(seconds: seconds), () {
      if (!mounted || !_moreWaiting) return;
      setState(() => _moreWaiting = false);
      _loadMore();
    });
  }

  Future<void> _loadMore() async {
    final api = AppScope.controllerOf(context).sourceApi;
    final tab = _tab;
    if (api == null || tab == null || _loadingMore) return;
    final tag = _categoryTagFor(tab);
    // A short home tab ends after a few cards; once its cursor is empty the
    // feed continues from the category the source attached to it, so the
    // viewer never reaches a dead end.
    final extend = _next.isEmpty && tag.isNotEmpty && !_categoryFallback;
    if (_next.isEmpty && !extend) return;
    if (extend) {
      _categoryFallback = true;
      _categoryTag = tag;
    }
    final epoch = _epoch;
    setState(() => _loadingMore = true);
    try {
      final page = _categoryFallback
          ? await api.category(
              tag: _categoryTag,
              cursor: extend ? '' : _next,
              limit: _pageSize,
            )
          : await api.feed(
              channel: tab.channel,
              cursor: _next,
              limit: _pageSize,
            );
      if (!mounted) return;
      if (epoch != _epoch) {
        // A newer listing owns the screen: this response must not leave the
        // pagination flag stuck for it.
        setState(() => _loadingMore = false);
        return;
      }
      final seen = _items.map((item) => item.id).toSet();
      final extra =
          page.items.where((item) => !seen.contains(item.id)).toList();
      final next = page.next;
      _moreTimer?.cancel();
      _moreAttempt = 0;
      _moreWaiting = false;
      setState(() {
        _items = [..._items, ...extra];
        _next = next;
        _loadingMore = false;
      });
      _hydrateStats();
      // Warm the plans of the newly appended tail so the next swipes are
      // instant instead of waiting on multi_video_model.
      _scheduleWarm();
      // Still close to the tail after this page: pull the next one now so the
      // buffer never thins out mid-scroll.
      if (_items.length - _index <= 15 && _next.isNotEmpty) {
        unawaited(_loadMore());
      }
    } on Object catch (error) {
      if (!mounted) return;
      final retry = _next.isNotEmpty && _items.length - _index <= 16;
      setState(() {
        _loadingMore = false;
        _moreWaiting = retry;
      });
      AppLog.write('feed more failed: ${describeGatewayError(error)}');
      if (retry) _scheduleMoreRetry();
    }
  }

  /// Resolves the episode id for one card. Feed rows carry the featured vid;
  /// sources without it fall back to the first episode.
  Future<String> _episodeIdOf(SourceApi api, Item item) async {
    final rawVid = item.extra['vid'];
    if (rawVid is String && rawVid.isNotEmpty) return rawVid;
    try {
      final episodes = await api.episodes(item.id);
      if (episodes.episodes.isNotEmpty) return episodes.episodes.first.id;
    } on Object {
      // Sources without episode support play the item directly.
    }
    return '';
  }

  /// 设置 → 默认播放画质; 'auto' lets the gateway pick.
  String get _qualityPref {
    final quality = AppScope.controllerOf(context).playbackQuality;
    return quality == Quality.auto || quality.isEmpty ? 'auto' : quality;
  }

  // Plans that are still being fetched. The prefetcher warms the next card
  // while the viewer may swipe onto it; both must await one request instead of
  // asking upstream for the same episode twice (the duplicate ran 9-13 s and
  // made the card the viewer was opening wait for its own prefetch).
  final Map<String, Future<MediaPlan>> _planPending = {};

  Future<MediaPlan> _planFor(
    SourceApi api,
    Item item, {
    bool transcode = true,
    bool skipWarm = false,
    bool preview = false,
  }) {
    // Feed previews and the full player need different copies of a bytevc2
    // episode (lossless VVC vs H.264), so they cannot share one cache slot.
    final key = '${item.id}|${transcode ? 'h264' : 'vvc'}';
    final cached = _plans[key];
    if (cached != null) return Future.value(cached);
    final pending = _planPending[key];
    if (pending != null) return pending;
    final future = _fetchPlan(
      api,
      item,
      key,
      transcode: transcode,
      skipWarm: skipWarm,
      preview: preview,
    );
    _planPending[key] = future;
    future.then<void>(
      (_) => _settlePlan(key, future),
      onError: (Object _, StackTrace __) => _settlePlan(key, future),
    );
    return future;
  }

  void _settlePlan(String key, Future<MediaPlan> future) {
    if (identical(_planPending[key], future)) _planPending.remove(key);
  }

  Future<MediaPlan> _fetchPlan(
    SourceApi api,
    Item item,
    String key, {
    required bool transcode,
    required bool skipWarm,
    required bool preview,
  }) async {
    final episodeId = await _episodeIdOf(api, item);
    final plan = await api.play(PlayRequest(
      itemId: item.id,
      episodeId: episodeId,
      quality: _qualityPref,
      transcode: transcode,
      skipWarm: skipWarm,
      preview: preview,
    ));
    _plans[key] = plan;
    return plan;
  }

  /// One clock for the whole feed: a stalled stream emits no position
  /// updates, so the hint cannot be driven by the engine listeners. Repaints
  /// only when the stall state changes, not on every tick.
  void _startFramePulse() {
    if (_framePulse != null) return;
    _framePulse = Timer.periodic(const Duration(milliseconds: 400), (_) {
      if (!mounted) return;
      final now = DateTime.now();
      final pos = _engine.position.value;
      if (pos != _pulsePos) {
        _pulsePos = pos;
        _pulseAt = now;
      }
      final waiting = _openWaitingSince;
      final snapshot = _engine.snapshot.value;
      final bool stalled;
      if (waiting != null) {
        // Still waiting for the first frame of the card just opened.
        stalled = pos <= Duration.zero &&
            now.difference(waiting) > const Duration(milliseconds: 2000);
      } else {
        // Playing card stopped advancing while mpv says it is buffering.
        stalled = pos > Duration.zero &&
            now.difference(_pulseAt) > const Duration(milliseconds: 3000) &&
            snapshot.buffering;
      }
      if (stalled != _feedStalled) {
        setState(() => _feedStalled = stalled);
      }
    });
  }

  /// The feed only owns the screen while its content route is on top. A
  /// detail page can be pushed while a plan is still loading; starting the
  /// stream then would play audio underneath the new page.
  bool get _feedVisible {
    if (!mounted) return false;
    final route = ModalRoute.of(context);
    return route == null || route.isCurrent;
  }

  Future<void> _openAt(int index) async {
    final api = AppScope.controllerOf(context).sourceApi;
    if (api == null || index < 0 || index >= _items.length) return;
    final item = _items[index];
    // _openAt can be reached from a wheel burst before the page animation
    // lands. The preload window below must know which card is current, or it
    // clears the spare it is about to adopt.
    _index = index;
    _revealedOnAdopt = false;
    final openStarted = DateTime.now();
    final token = ++_openToken;
    _openWatchdog?.cancel();

    final leaving = _playingId;
    if (leaving != null && leaving != item.id) {
      final pos = _engine.position.value;
      if (pos > const Duration(seconds: 3)) _resume[leaving] = pos;
    }
    if (_openWaitingSince != null) {
      // The previous switch never painted. Its held frame is now two cards
      // old; release it so the spare can serve this card instead of showing
      // a stale picture.
      _pool.releaseOutgoing();
    }

    setState(() {
      _opening = true;
      _error = null;
    });
    try {
      // The feed is a preview strip: it swipes through many works, so play
      // the lossless VVC copy here and leave the H.264 rebuild to the full
      // player. Transcoding every card was the main CPU cost of browsing.
      final planStarted = DateTime.now();
      // Kick the next card off before waiting for this one: the spare then
      // has the whole plan+open window to get ready.
      final planFuture = _planFor(api, item, transcode: false, preview: true);
      if (_hadFrame) {
        unawaited(_preloadWindow());
      } else {
        _deferredPreload = true;
      }
      final plan = await planFuture;
      final planMs = DateTime.now().difference(planStarted).inMilliseconds;
      if (planMs >= 300) {
        AppLog.write('feed plan ${item.id} ${planMs}ms');
      }
      if (!mounted || token != _openToken) return;
      // Ask the address for its first bytes while the engine opens. A dead
      // address is rejected by status instead of by a stopwatch.
      unawaited(_probeStream(index, item, plan, token));
      if (!_feedVisible) {
        // A page was opened over the feed while the plan was loading.
        setState(() => _opening = false);
        return;
      }
      // The next card was already kicked off above; now warm the remaining
      // plans and try this card's spare.
      _scheduleWarm();
      final surfaceStarted = DateTime.now();
      final adopted = await _pool.adopt(item.id);
      if (adopted) _revealedOnAdopt = true;
      if (!mounted || token != _openToken) return;
      if (!adopted) {
        // A prefetcher may have put the next card in libmpv's playlist. If
        // this is that card, jump within the existing pipeline instead of
        // reopening.
        var advanced = plan.episodeId.isNotEmpty &&
            await _engine.playQueuedNext(plan.episodeId);
        if (!mounted || token != _openToken) return;
        if (!advanced && _hadFrame && plan.episodeId.isNotEmpty) {
          // A fast swipe can beat the prefetcher. Append the card and jump in
          // the playlist instead of reopening the player and blanking the
          // surface.
          await _engine.queueNext(plan);
          advanced = await _engine.playQueuedNext(plan.episodeId);
          if (!mounted || token != _openToken) return;
        }
        if (!advanced) {
          await _pool.openActive(item.id, plan);
          if (!mounted || token != _openToken) return;
          await _engine.play();
          if (!mounted || token != _openToken) return;
        }
      }
      AppLog.write(
        'feed open ${item.id} adopt=${adopted ? surfaceStarted.difference(openStarted).inMilliseconds : -1}ms '
        'surface=${DateTime.now().difference(surfaceStarted).inMilliseconds}ms '
        'plan=$planMs',
      );
      _openWaitingSince = openStarted;
      _startFramePulse();
      _playingEpisodeId = plan.episodeId;
      _playingId = item.id;
      _pool.markActive(item.id);
      // A preloaded engine opens at 100%; reapply the feed's mute choice.
      unawaited(_applyFeedVolume());
      _retryIndex = -1;
      // A broken upstream file can sit at position 0 forever; the watchdog
      // retries once and then reports instead of buffering indefinitely.
      _openWatchdog?.cancel();
      // A stream that shows no picture at all is retried after 6 s, not 10:
      // the cover sitting still is the worst state to stare at, and the retry
      // gets a fresh asset URL.
      _openWatchdog = Timer(const Duration(seconds: 6), () {
        if (!mounted || token != _openToken) return;
        final snapshot = _engine.snapshot.value;
        if (snapshot.error != null) {
          _handlePlaybackFailure(item.id, snapshot.error!);
          return;
        }
        if (_engine.position.value > Duration.zero) {
          return;
        }
        if (_retryIndex != index) {
          _retryIndex = index;
          _openAt(index);
        } else {
          _handlePlaybackFailure(item.id, '视频加载超时，可能是源文件无法播放');
        }
      });
      final resume = _resume[item.id];
      if (resume != null) unawaited(_seekResume(resume));
      setState(() => _opening = false);
      // Stats are fetched by the first-frame hook below, not here: until the
      // picture is on screen the upstream belongs to the video.
    } on Object catch (error) {
      if (!mounted || token != _openToken) return;
      // One quiet retry: several streams opening at once can starve the
      // request that matters, and a transient failure should not end up as
      // an error card in the middle of the feed.
      if (_retryIndex != index) {
        _retryIndex = index;
        await Future<void>.delayed(const Duration(milliseconds: 700));
        if (mounted && token == _openToken) {
          await _openAt(index);
        }
        return;
      }
      _handlePlaybackFailure(item.id, describeGatewayError(error));
    }
  }

  int _planPrefetchToken = 0;
  // Each swipe restarts the media look-ahead window; an older window's loop
  // must stop after the card it is already opening.
  int _preloadToken = 0;
  // One worker walks the list; the next index it still has to plan.
  int _warmCursor = 0;
  bool _warmRunning = false;
  bool _warmAgain = false;
  // Neighbour preloading waits for the first picture: a second engine plus a
  // second CDN stream during the cold open roughly doubled time-to-frame.
  bool _deferredPreload = false;

  /// Asks the plan worker to run. A swipe must not restart the worker: with a
  /// 2.5-4 s plan and a 1.2 s gap between cards, restarting on every swipe
  /// meant the chain never got past the next card, so every second swipe
  /// waited for a fresh /play.
  void _scheduleWarm() {
    if (_warmRunning) {
      _warmAgain = true;
      return;
    }
    _warmRunning = true;
    unawaited(_warmLoop());
  }

  Future<void> _warmLoop() async {
    final token = _planPrefetchToken;
    final controller = AppScope.controllerOf(context);
    final api = controller.sourceApi;
    if (api == null) {
      _warmRunning = false;
      return;
    }
    // A short-video swipe burst covers five cards before the viewer stops to
    // watch one; the whole window has to be ready by then. Only the immediate
    // next card carries media warm-up: warming two 2 MiB heads in parallel
    // split the upstream bandwidth and slowed the video being opened now.
    // Data saver on cellular: the plan chain stays (a few small gateway calls
    // keep the next card quick to open), but no media is pulled for cards the
    // viewer has not reached.
    final throttled = controller.throttled;
    final local = controller.activeSourceRunsLocally;
    final ahead = local ? 5 : _preloadAhead;
    try {
      while (mounted && token == _planPrefetchToken) {
        if (_warmCursor < _index + 1) _warmCursor = _index + 1;
        if (_warmCursor > _index + ahead || _warmCursor >= _items.length) {
          return;
        }
        final i = _warmCursor;
        final item = _items[i];
        if (!_warming.add(item.id)) {
          _warmCursor++;
          continue;
        }
        try {
          final planStarted = DateTime.now();
          final plan = await _planFor(
            api,
            item,
            transcode: false,
            skipWarm: i > _index + 3,
            preview: true,
          );
          final planMs = DateTime.now().difference(planStarted).inMilliseconds;
          if (planMs >= 300) {
            AppLog.write('feed prefetch plan ${item.id} $planMs ms');
          }
          // Reject a dead address before the viewer ever swipes to it: the
          // card is removed from the list instead of showing its cover.
          final probeUrl = plan.bestStream?.url ??
              (plan.streams.isEmpty ? '' : plan.streams.first.url);
          if (probeUrl.isNotEmpty && !throttled) {
            final ok = await probeStreamUrl(probeUrl);
            if (!mounted || token != _planPrefetchToken) return;
            if (!ok) {
              _dropCard(item.id, 'warm probe');
              // The list shifted left; the next card now sits at this cursor.
              await Future<void>.delayed(const Duration(milliseconds: 30));
              continue;
            }
          }
          // Swiping to this card must not wait for the CDN round trips the
          // proxy does while locating moov.
          final stream = plan.bestStream;
          final decryption = stream?.decryption ?? plan.decryption;
          if (!throttled) {
            if (stream != null && Bvc2PlaybackEngine.handlesPlan(plan)) {
              Bvc2PlaybackEngine.warm(plan);
            } else if (stream != null &&
                decryption.required &&
                decryption.location == 'client' &&
                decryption.keyHex.isNotEmpty) {
              DecryptProxy.warm(stream.url, decryption.keyHex);
            }
          }
          // Media warm-up for the immediate next card is owned by
          // _preloadNext: this plan chain may already be past that index by
          // the time the viewer swipes.
        } on Object {
          // Skip it here; opening the card retries on demand.
        } finally {
          _warming.remove(item.id);
        }
        _warmCursor++;
        await Future<void>.delayed(const Duration(milliseconds: 150));
      }
    } finally {
      _warmRunning = false;
      if (_warmAgain) {
        _warmAgain = false;
        if (mounted) _scheduleWarm();
      }
    }
  }

  /// Opens the next few cards paused in spare engines, nearest first. Kept
  /// separate from the plan chain: that chain walks forward from a cursor,
  /// while this restarts at index+1 after every swipe and is idempotent in
  /// the pool.
  Future<void> _preloadWindow() async {
    if (!mounted) return;
    final api = AppScope.controllerOf(context).sourceApi;
    if (api == null) return;
    // Spare engines stream the next cards: on a metered connection the card
    // the viewer actually opens pays for its own media only.
    if (AppScope.controllerOf(context).throttled) return;
    final token = ++_preloadToken;
    var start = _index + 1;
    if (start < 0) start = 0;
    var end = start + _preloadAhead.clamp(1, 3).toInt();
    if (end > _items.length) end = _items.length;
    if (start >= end) {
      _pool.retain(const <String>{});
      return;
    }
    final keys = <String>{
      for (var i = start; i < end; i++) _items[i].id,
    };
    // Decode the covers for the same window now: the switch curtain then shows
    // real artwork instead of its placeholder while the first frame loads.
    for (var i = start; i < end; i++) {
      final cover = _items[i].cover;
      if (cover.isEmpty) continue;
      unawaited(
        precacheImage(
          ResizeImage(NetworkImage(cover), width: 480),
          context,
        ),
      );
    }
    // Cards the viewer swiped past must stop downloading before the next ones
    // start. Keep the current card too: the spare for the card being opened
    // must survive until adopt() has claimed it.
    _pool.retain({
      ...keys,
      if (_index >= 0 && _index < _items.length) _items[_index].id,
    });
    // Ask for the whole window's plans at once. Each /play is an upstream
    // round trip; a sequential chain made the nearest card's plan wait for the
    // two cards behind it. Only the nearest card gets an engine.
    final planFutures = <Future<MediaPlan>>[
      for (var i = start; i < end; i++)
        _planFor(api, _items[i], transcode: false, preview: true),
    ];
    try {
      final nearest = await planFutures.first;
      if (!mounted || token != _preloadToken || start != _index + 1) return;
      // Two ways to make the swipe instant: one decoded spare, and the same
      // media queued in the active player's playlist (no second decoder).
      // The queue is what phones fall back to when the spare is still opening.
      // Phones keep the single-decoder playlist path: the active engine's
      // playlist prefetch plus the proactive queueNext is faster and lighter
      // than a second media_kit decoder. The desktop spare is still used.
      unawaited(_engine.queueNext(nearest));
      // Open the next two cards together. Waiting for the nearest to finish
      // before starting the second one left the third card cold for exactly
      // as long as the second took to warm.
      final preloads = <Future<void>>[
        _pool.preload(
          _items[start].id,
          nearest,
          allowMobile: true,
        ),
      ];
      if (start + 1 < end) {
        preloads.add(planFutures[1].then<void>((second) async {
          if (!mounted || token != _preloadToken || start != _index + 1) {
            return;
          }
          await _pool.preload(
            _items[start + 1].id,
            second,
            allowMobile: true,
          );
        }));
      }
      await Future.wait(preloads);
    } on Object {
      // Opening the card retries on demand.
    } finally {
      // Drain the rest so their errors are reported through _planFor rather
      // than becoming unhandled futures.
      for (final future in planFutures.skip(1)) {
        try {
          await future;
        } on Object {
          // The card is retried when it is opened.
        }
      }
    }
  }

  /// media_kit ignores a seek issued before the container knows its duration,
  /// so wait briefly and keep the target off the very end.
  Future<void> _seekResume(Duration target) async {
    final deadline = DateTime.now().add(const Duration(seconds: 4));
    var duration = _engine.snapshot.value.duration;
    while (duration <= Duration.zero && DateTime.now().isBefore(deadline)) {
      await Future<void>.delayed(const Duration(milliseconds: 120));
      duration = _engine.snapshot.value.duration;
    }
    var position = target;
    if (duration > const Duration(seconds: 3) &&
        position > duration - const Duration(seconds: 3)) {
      position = duration - const Duration(seconds: 3);
    }
    if (position > Duration.zero) await _engine.seek(position);
  }

  /// Feed rows already carry play/like/comment counts in `extra`. Building
  /// ItemStats from that is free; the old /stats call downloaded a ~1 MB
  /// video_detail per card and was the second upstream request on every
  /// swipe. Playback needs exactly one: /play for the stream.
  void _hydrateStats() {
    var changed = false;
    for (final item in _items) {
      if (_stats.containsKey(item.id)) continue;
      final stats = ItemStats.fromJson(item.extra);
      if (stats != null) {
        _stats[item.id] = stats;
        changed = true;
      }
    }
    if (changed && mounted) setState(() {});
  }

  /// Removes a card whose address was already known to be dead. Only cards
  /// ahead of the viewer are dropped: the current one is handled by the open
  /// retry so the picture never jumps under the finger.
  void _dropCard(String id, String reason) {
    if (!mounted) return;
    final index = _items.indexWhere((entry) => entry.id == id);
    if (index < 0 || index <= _index) return;
    AppLog.write('feed drop $id ($reason)');
    setState(() {
      _items.removeAt(index);
      if (_warmCursor > index) _warmCursor--;
      if (_index >= _items.length) _index = _items.length - 1;
    });
    _badCards.add(id);
  }

  /// Rejects an address that answers with a bad status. Runs beside the
  /// engine open, so a healthy stream pays nothing and a dead one is replaced
  /// at once.
  Future<void> _probeStream(
    int index,
    Item item,
    MediaPlan plan,
    int token,
  ) async {
    final url = plan.bestStream?.url ??
        (plan.streams.isEmpty ? '' : plan.streams.first.url);
    if (url.isEmpty) return;
    final ok = await probeStreamUrl(url);
    if (!mounted || token != _openToken) return;
    if (ok) return;
    final snapshot = _engine.snapshot.value;
    if (snapshot.error != null) return;
    if (_hadFrame && _engine.position.value > Duration.zero) return;
    AppLog.write('feed probe rejected ${item.id}');
    if (_retryIndex != index) {
      // A fresh /play hands out a new address; try that before skipping.
      _retryIndex = index;
      unawaited(_openAt(index));
      return;
    }
    _handlePlaybackFailure(item.id, '视频地址无法连接');
  }

  /// An unplayable card (dead CDN address, disabled item, undecodable codec)
  /// is skipped automatically while the session still has alternatives. Only
  /// after several failures does the error panel own the screen.
  void _handlePlaybackFailure(String id, String message) {
    if (!mounted) return;
    if (_brokenSkips < 8) {
      _badCards.add(id);
      _brokenSkips++;
      AppLog.write('feed skip unplayable card $id: $message');
      setState(() {
        _opening = false;
        _error = null;
      });
      if (_items.isNotEmpty && _items[_index].id == id) {
        if (_index < _items.length - 1) {
          _jump(1);
        } else {
          _loadMore();
        }
      }
      return;
    }
    setState(() {
      _error = message;
      _opening = false;
    });
  }

  void _onPageChanged(int index) {
    // The next card loads with its own default speed; a locked 2x belongs to
    // the picture it was started on.
    _gestures.reset(restore: false);
    setState(() => _index = index);
    _jumpTarget = index;
    // Fast swiping should not load every card it passes: wait until the user
    // settles on one, then open that stream only.
    _openTimer?.cancel();
    _openTimer = Timer(const Duration(milliseconds: 140), () {
      if (mounted) _openAt(index);
    });
    // Keep at least fifteen cards ahead. The upstream pages hold ~10 items and
    // can take 20 s, so waiting until the halfway mark made the next page
    // arrive just as the viewer reached the end.
    if (_items.isNotEmpty && index >= _items.length - 15) {
      _loadMore();
    }
  }

  void _switchTab(HomeTab tab) {
    final previous = _tab;
    if (previous == null) return;
    if (tab.channel == previous.channel) {
      // Tapping the active 推荐 tab asks for a fresh list. Other tabs keep
      // what they have: switching pages must not trigger a reload either.
      final api = AppScope.controllerOf(context).sourceApi;
      if (api == null || _tabs.isEmpty || tab.channel != _tabs.first.channel) {
        return;
      }
      AppLog.write('feed refresh ${tab.channel}');
      _sessions.remove(api.sourceId);
      _load(force: true);
      return;
    }
    AppLog.write('feed switch ${previous.channel} -> ${tab.channel}');
    _categoryFallback = false;
    _categoryTag = '';
    setState(() => _tab = tab);
    _load();
  }

  Future<void> _togglePlay() async {
    final snapshot = _engine.snapshot.value;
    if (snapshot.playing) {
      await _engine.pause();
    } else {
      await _engine.play();
    }
  }

  Future<void> _applyFeedVolume() async {
    try {
      await _engine.setVolume(_muted ? 0 : 1);
    } on Object {
      // Volume is best-effort; the mute button still reflects the intent.
    }
  }

  void _toggleMute() {
    _mutedAtStartup = false;
    setState(() => _muted = !_muted);
    unawaited(_applyFeedVolume());
  }

  void _jump(int delta) {
    if (_items.isEmpty) return;
    final last = _items.length - 1;
    final base = _jumpTarget ?? _index;
    if (delta > 0 && base >= last) {
      // At the tail the next page has not arrived yet. Ask for it instead of
      // silently refusing to move, which looked like the feed had ended.
      if (_next.isNotEmpty) {
        if (_moreWaiting) {
          _moreTimer?.cancel();
          _moreWaiting = false;
        }
        _loadMore();
      }
      return;
    }
    final next = (base + delta).clamp(0, last);
    if (next == base) return;
    _jumpTarget = next;
    _pageController.animateToPage(
      next,
      duration: const Duration(milliseconds: 180),
      curve: Curves.easeOut,
    );
  }

  /// One mouse-wheel notch = one video. PageView's own scroll physics needs a
  /// large delta, which is why the wheel used to require several ticks.
  void _onPointerSignal(PointerSignalEvent event) {
    if (event is! PointerScrollEvent) return;
    final dy = event.scrollDelta.dy;
    if (dy.abs() < 1) return;
    final now = DateTime.now().millisecondsSinceEpoch;
    if (now - _lastWheelMs < 220) return;
    _lastWheelMs = now;
    GestureBinding.instance.pointerSignalResolver.register(event, (_) {
      _jump(dy > 0 ? 1 : -1);
    });
  }

  KeyEventResult _onKey(FocusNode node, KeyEvent event) {
    if (event is! KeyDownEvent) return KeyEventResult.ignored;
    if (event.logicalKey == LogicalKeyboardKey.arrowUp) {
      _jump(-1);
      return KeyEventResult.handled;
    }
    if (event.logicalKey == LogicalKeyboardKey.arrowDown) {
      _jump(1);
      return KeyEventResult.handled;
    }
    if (event.logicalKey == LogicalKeyboardKey.space) {
      _togglePlay();
      return KeyEventResult.handled;
    }
    if (event.logicalKey == LogicalKeyboardKey.keyM) {
      _toggleMute();
      return KeyEventResult.handled;
    }
    return KeyEventResult.ignored;
  }

  /// The caption is a link to the work. Pause the feed under the detail page
  /// and pick the episode/position back up when it closes.
  Future<void> _openDetailFromFeed(Item item) async {
    final api = AppScope.controllerOf(context).sourceApi;
    if (api == null) return;
    // The feed is about to be covered and paused. Drop the frame-wait mark so
    // the card is measured (and resumed) from scratch on return instead of
    // counting the whole time the detail page was open as a load.
    _openWaitingSince = null;
    final episodeId = _playingEpisodeId;
    final position = _engine.position.value;
    await _engine.pause();
    if (!mounted) return;
    await openDetail(context, api, item);
    if (!mounted) return;
    await _resumeFeedAfterPlayer(api, item, episodeId, position);
  }

  Future<void> _openFull(Item item, {bool landscape = false}) async {
    final api = AppScope.controllerOf(context).sourceApi;
    if (api == null) return;
    _openWaitingSince = null;
    // Stop warming feed cards: the full player prepares the next episode of
    // this work and must not queue behind four unrelated previews.
    _planPrefetchToken++;
    _warming.clear();
    // The feed is already playing; pause it so the full player never becomes a
    // second audio source, and hand its exact position over.
    final feedEpisodeId = _playingEpisodeId;
    final feedPosition = _engine.position.value;
    try {
      // The episode list is nice to have, not a gate: a source whose read
      // route is rejected upstream used to abort the whole 观看 tap even
      // though the feed already held a playable plan.
      var episodes = const <Episode>[];
      try {
        episodes = (await api.episodes(item.id)).episodes;
      } on Object {
        episodes = const <Episode>[];
      }
      if (!mounted) return;
      final rawVid = item.extra['vid'];
      var first = episodes.isEmpty
          ? null
          : episodes.firstWhere(
              (episode) => episode.id == rawVid,
              orElse: () => episodes.first,
            );
      // Continue where the user stopped: the history record wins over the
      // featured episode when it belongs to this series.
      final seriesKey = '${api.sourceId}:${item.id}';
      final history = await AppScope.of(context).library.history();
      for (final record in history) {
        if (record.seriesKey != seriesKey || record.episodeId.isEmpty) continue;
        for (final episode in episodes) {
          if (episode.id == record.episodeId) {
            first = episode;
            break;
          }
        }
        break;
      }
      final MediaPlan plan;
      if (episodes.isEmpty || (first != null && first.id == rawVid)) {
        // Reuse the preview plan already warmed for this card; it needs no
        // extra read request.
        plan = await _planFor(api, item);
      } else {
        plan = await api.play(
          PlayRequest(
            itemId: item.id,
            episodeId: first?.id ?? '',
            quality: _qualityPref,
          ),
        );
      }
      if (!mounted) return;
      final startEpisode = first?.id ??
          (plan.episodeId.isNotEmpty
              ? plan.episodeId
              : (rawVid is String ? rawVid : ''));
      await _engine.pause();
      final exit = await openFullPlayer(
        context,
        plan: plan,
        title: item.title,
        api: api,
        itemId: item.id,
        episodes: episodes,
        episodeId: startEpisode,
        cover: item.cover,
        initialPosition:
            startEpisode == feedEpisodeId ? feedPosition : Duration.zero,
        startLandscape: landscape,
      );
      if (!mounted) return;
      if (exit?.wantsDetail == true) {
        // The player is already gone; show the detail page inside the shell
        // (not above it) and leave the feed paused behind it.
        try {
          final shown = await api.detail(exit!.itemId);
          if (mounted) {
            await openDetail(context, api, shown, poster: exit.cover);
          }
        } on Object {
          // Fall back to the card the feed opened.
          if (mounted) await openDetail(context, api, item);
        }
        if (!mounted) return;
        await _resumeFeedAfterPlayer(api, item, feedEpisodeId, feedPosition);
        return;
      }
      _focusNode.requestFocus();
      await _resumeFeedAfterPlayer(api, item, feedEpisodeId, feedPosition);
    } on Object catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text(describeGatewayError(error))),
      );
    }
  }

  /// After the full player closes, continue the feed where the player left
  /// off (including a different episode) so the hand-off is seamless.
  Future<void> _resumeFeedAfterPlayer(
    SourceApi api,
    Item item,
    String fallbackEpisodeId,
    Duration fallbackPosition,
  ) async {
    _openWaitingSince = null;
    var episodeId = fallbackEpisodeId;
    var position = fallbackPosition;
    try {
      final key = '${api.sourceId}:${item.id}';
      final history = await AppScope.of(context).library.history();
      for (final record in history) {
        if (record.seriesKey != key || record.episodeId.isEmpty) continue;
        episodeId = record.episodeId;
        position = Duration(seconds: record.positionSec);
        break;
      }
    } on Object {
      // Fall back to the state captured before the player opened.
    }
    if (episodeId.isEmpty || !mounted) {
      // The card had not started yet (the detail was opened straight from the
      // feed) and history has no record: there is nothing to resume, and a
      // play request without an episode id would only surface an error.
      return;
    }
    try {
      // The player and the feed share one engine now, and the player may have
      // opened another work entirely. Reopen this card instead of assuming
      // the engine still holds its stream.
      final plan = await api.play(
        PlayRequest(
          itemId: item.id,
          episodeId: episodeId,
          quality: _qualityPref,
        ),
      );
      if (!mounted || !_feedVisible) return;
      await _engine.open(plan);
      _playingEpisodeId =
          plan.episodeId.isNotEmpty ? plan.episodeId : episodeId;
      if (position > Duration.zero) await _seekWhenReady(position);
      await _engine.play();
      // The full player may have replaced the playlist; queue the next feed
      // card again so the first swipe after returning stays seamless.
      _scheduleWarm();
    } on Object catch (error) {
      if (!mounted) return;
      setState(() => _error = describeGatewayError(error));
    }
  }

  Future<void> _seekWhenReady(Duration target) async {
    final deadline = DateTime.now().add(const Duration(seconds: 6));
    while (mounted && DateTime.now().isBefore(deadline)) {
      if (_engine.snapshot.value.duration > Duration.zero) break;
      await Future<void>.delayed(const Duration(milliseconds: 120));
    }
    if (!mounted) return;
    await _engine.seek(target);
  }

  @override
  Widget build(BuildContext context) {
    final controller = AppScope.controllerOf(context);
    final api = controller.sourceApi;
    final title = api?.manifest.name ?? AppStrings.appName;
    final labels = controller.uiManifest?.labels ?? const <String, String>{};
    final tab = _tab;
    final tokens = AppTokens.of(context);
    // On wide windows the shell floats its navigation over the video; keep
    // the caption out from under it. Narrow windows use a drawer instead.
    final sidebarInset =
        MediaQuery.sizeOf(context).width >= AppSizes.drawerWidth
            ? AppSizes.sidebar
            : 0.0;
    // The window drag bar floats transparently over the feed; keep the tab
    // pill and the utility buttons below it. OS fullscreen has no bar, and
    // Android puts the shell's own top bar above the feed instead.
    final titleBarInset = controller.immersive
        ? 0.0
        : isMobilePlatform
            ? 0.0
            : AppSizes.titleBar;

    if (_loading && _items.isEmpty) {
      return PageTitleBinding(
        title: title,
        child: ColoredBox(
          color: Colors.black,
          child: Padding(
            padding: EdgeInsets.only(left: sidebarInset),
            child: Center(
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  const LoadingMark(),
                  const SizedBox(height: AppSpacing.x3),
                  Text(
                    '正在打开 $title',
                    style: const TextStyle(
                      color: Colors.white70,
                      fontSize: AppFontSize.xs,
                    ),
                  ),
                ],
              ),
            ),
          ),
        ),
      );
    }
    if (tab == null) {
      return PageTitleBinding(
        title: title,
        child: const StatePanel(
          icon: Icons.live_tv_outlined,
          title: AppStrings.emptyTitle,
          body: AppStrings.emptyBody,
        ),
      );
    }
    if (_items.isEmpty) {
      final needsLogin = _needsLogin || tab.requiresAuth;
      return PageTitleBinding(
        title: tab.title,
        child: Stack(
          fit: StackFit.expand,
          children: [
            const ColoredBox(color: Colors.black),
            Padding(
              padding: EdgeInsets.only(left: sidebarInset),
              child: StatePanel(
                icon: needsLogin ? Icons.person_outline : Icons.movie_outlined,
                title: needsLogin
                    ? (labels['home.login_required_title'] ?? '需要登录')
                    : AppStrings.emptyTitle,
                body: needsLogin
                    ? (labels['home.login_required_body'] ?? '登录后查看这里的内容。')
                    : AppStrings.emptyBody,
                action: needsLogin
                    ? FilledButton(
                        onPressed: () async {
                          final api = AppScope.controllerOf(context).sourceApi;
                          if (api == null) return;
                          final ok = await showLoginSheet(context, api: api);
                          if (ok && mounted) _load();
                        },
                        child: Text(
                            labels['home.login_action'] ?? AppStrings.login),
                      )
                    : null,
              ),
            ),
            FeedGlassTabs(
              tabs: _tabs,
              current: tab,
              onSelect: _switchTab,
              topInset: titleBarInset,
              leftInset: sidebarInset,
              refreshing: _loading && _items.isNotEmpty,
            ),
          ],
        ),
      );
    }

    return PageTitleBinding(
      title: tab.title,
      child: Focus(
        focusNode: _focusNode,
        autofocus: true,
        onKeyEvent: _onKey,
        child: ScrollConfiguration(
          behavior: const FeedScrollBehavior(),
          child: Listener(
            onPointerSignal: _onPointerSignal,
            child: Stack(
              fit: StackFit.expand,
              children: [
                ColoredBox(
                  color: Colors.black,
                  child: RepaintBoundary(
                    child: Stack(
                      fit: StackFit.expand,
                      children: [
                        _engine.buildSurface(context, fit: BoxFit.cover),
                        // The previous card's paused last frame stays on top
                        // until the new engine paints. This is the handover
                        // that replaces the old poster curtain.
                        if (_pool.outgoing != null)
                          IgnorePointer(
                            child: _pool.outgoing!.buildSurface(context, fit: BoxFit.cover),
                          ),
                      ],
                    ),
                  ),
                ),
                if (_feedStalled) const Positioned.fill(child: _FeedWaitHint()),
                // A refresh keeps the current cards; a hairline says work is
                // running without taking the picture away.
                if (_loading)
                  const Positioned(
                    top: 0,
                    left: 0,
                    right: 0,
                    child: LinearProgressIndicator(minHeight: 2),
                  ),
                // A slow switch would otherwise keep the previous card's
                // picture (or a black frame) under the new title.
                if (_items.isNotEmpty)
                  Positioned.fill(
                    child: ListenableBuilder(
                      listenable: Listenable.merge(
                        [_engine.snapshot, _engine.position],
                      ),
                      builder: (context, _) {
                        // A stalled stream shows a black surface; keep the
                        // artwork over it while mpv is buffering again.
                        final snapshot = _engine.snapshot.value;
                        // Position means a picture exists; a stream that keeps
                        // reporting buffering while decoding must still hand
                        // over, or the old card stays on top for seconds.
                        final ready = snapshot.error == null &&
                            (_revealedOnAdopt ||
                                _engine.position.value > Duration.zero);
                        if (ready) {
                          final waiting = _openWaitingSince;
                          if (waiting != null) {
                            _openWaitingSince = null;
                            // Cache the rest of this card while the viewer
                            // watches it instead of waiting for a stall.
                            unawaited(_engine.deepenCache());
                            final frameMs = DateTime.now()
                                .difference(waiting)
                                .inMilliseconds;
                            AppLog.write(
                              'feed frame ${_items[_index].id} '
                              '${frameMs}ms',
                            );
                            if (_deferredPreload) {
                              _deferredPreload = false;
                              unawaited(_preloadWindow());
                            }
                          }
                          _hadFrame = true;
                          if (!_startupFrameReported) {
                            _startupFrameReported = true;
                            // Notifying the controller during build made the
                            // shell's ListenableBuilder mark itself dirty in
                            // the same frame (debug assertion). The splash
                            // only needs the signal after this frame.
                            final controller = AppScope.controllerOf(context);
                            WidgetsBinding.instance.addPostFrameCallback((_) {
                              controller.markFirstFrameReady();
                              // The picture is up: lift the launch mute
                              // unless the viewer muted it explicitly.
                              if (mounted && _mutedAtStartup) {
                                _mutedAtStartup = false;
                                setState(() => _muted = false);
                                unawaited(_applyFeedVolume());
                              }
                            });
                          }
                          if (_pool.outgoing != null) {
                            // Remove the previous frame and release its engine
                            // after this frame; the active surface underneath
                            // already has the new picture.
                            WidgetsBinding.instance.addPostFrameCallback((_) {
                              if (!mounted) return;
                              setState(() {
                                _pool.releaseOutgoing();
                              });
                              _scheduleWarm();
                              // The adopted spare was the only preload slot,
                              // so the window kicked off in _openAt could not
                              // start the next card. Retry now that the slot
                              // is free, while the viewer watches this one.
                              unawaited(_preloadWindow());
                            });
                          } else if (waiting != null) {
                            WidgetsBinding.instance.addPostFrameCallback((_) {
                              if (!mounted) return;
                              _scheduleWarm();
                              unawaited(_preloadWindow());
                            });
                          }
                          return const SizedBox.shrink();
                        }
                        // The previous card's last frame is still on top; do
                        // not cover it with the new card's poster.
                        if (_pool.outgoing != null) {
                          return const SizedBox.shrink();
                        }
                        // First card / no previous frame: its cover is the
                        // only transition state.
                        return _FeedSwitchCurtain(
                          cover: _items[_index].cover,
                          title: _items[_index].title,
                        );
                      },
                    ),
                  ),
                ShortVideoGestures(
                  engine: _engine,
                  controller: _gestures,
                  onTap: _togglePlay,
                  enableVerticalSwipe: true,
                  // No horizontal scrubbing on the feed: there is no progress
                  // bar there, so a sideways drag was an accidental seek that
                  // jumped the preview with no visible reason. Scrubbing
                  // belongs to the full player.
                  enableScrub: false,
                  onVerticalSwipe: _jump,
                  child: PageView.builder(
                    key: ValueKey('feed-$_epoch'),
                    controller: _pageController,
                    physics: const NeverScrollableScrollPhysics(),
                    scrollDirection: Axis.vertical,
                    itemCount: _items.length,
                    onPageChanged: _onPageChanged,
                    itemBuilder: (context, index) {
                      final item = _items[index];
                      final rawVid = item.extra['vid'];
                      return Padding(
                        padding: EdgeInsets.only(bottom: widget.bottomInset),
                        child: ValueListenableBuilder<Size>(
                          valueListenable: _engine.videoSize,
                          builder: (context, videoSize, _) {
                            // A landscape episode is shown whole in the
                            // portrait feed; the fullscreen action is what
                            // rotates the phone.
                            final wide = isMobilePlatform &&
                                index == _index &&
                                videoSize.width > videoSize.height * 1.2;
                            return FeedOverlay(
                              item: item,
                              stats: _stats[item.id],
                              api: api,
                              // 剧评 and 弹幕 are keyed by the episode vid;
                              // fall back to the row's featured vid.
                              episodeId: index == _index &&
                                      _playingEpisodeId.isNotEmpty
                                  ? _playingEpisodeId
                                  : (rawVid is String ? rawVid : ''),
                              onOpenFull: () => _openFull(item),
                              onFullscreen: wide
                                  ? () => _openFull(item, landscape: true)
                                  : null,
                              onOpenDetail: () => _openDetailFromFeed(item),
                              onScrollSignal: _onPointerSignal,
                              leftInset: sidebarInset,
                            );
                          },
                        ),
                      );
                    },
                  ),
                ),
                FeedGlassTabs(
                  tabs: _tabs,
                  current: tab,
                  onSelect: _switchTab,
                  topInset: titleBarInset,
                  leftInset: sidebarInset,
                  refreshing: _loading && _items.isNotEmpty,
                ),
                // Search lives on the picture itself on phones: the home tab
                // has no top bar, and the tab row stays centred.
                if (isMobilePlatform)
                  Positioned(
                    top: 0,
                    right: 0,
                    child: SafeArea(
                      bottom: false,
                      child: Padding(
                        padding: EdgeInsets.only(
                          top: titleBarInset + AppSpacing.x1,
                          right: AppSpacing.x2,
                        ),
                        child: SizedBox(
                          width: 40,
                          height: 32,
                          child: IconButton(
                            padding: EdgeInsets.zero,
                            visualDensity: VisualDensity.compact,
                            tooltip: AppStrings.search,
                            onPressed: () {
                              Navigator.of(context).push(
                                instantRoute(
                                  (_) => AgentPageScope(
                                    type: PageTypes.search,
                                    sourceId: widget.ctx.sourceId,
                                    child: const OpaquePage(
                                      transparent: true,
                                      child: SearchPage(),
                                    ),
                                  ),
                                  name: PageTypes.search,
                                ),
                              );
                            },
                            icon: const Icon(
                              Icons.search,
                              size: 22,
                              color: Colors.white,
                              shadows: [
                                Shadow(color: Color(0x99000000), blurRadius: 8),
                              ],
                            ),
                          ),
                        ),
                      ),
                    ),
                  ),
                Positioned.fill(
                  child: IgnorePointer(
                    child: Padding(
                      padding: EdgeInsets.only(left: sidebarInset),
                      child: Center(
                        child: ValueListenableBuilder<PlaybackSnapshot>(
                          valueListenable: _engine.snapshot,
                          builder: (context, snapshot, _) {
                            // The handover (previous frame or cover) owns the
                            // switch: a pause badge there would read as
                            // "loading stopped".
                            if (_openWaitingSince != null ||
                                _pool.outgoing != null) {
                              return const SizedBox.shrink();
                            }
                            if (snapshot.ready &&
                                !snapshot.playing &&
                                snapshot.error == null) {
                              return const FeedPauseBadge();
                            }
                            return const SizedBox.shrink();
                          },
                        ),
                      ),
                    ),
                  ),
                ),
                // No spinner over the feed: the next card's cover is the only
                // transition state the viewer ever sees. A genuinely broken
                // stream reaches the error panel through the watchdog.
                if (_error != null)
                  FeedError(
                    message: _error!,
                    onRetry: () => _openAt(_index),
                    leftInset: sidebarInset,
                  )
                // Engine failures (missing decryptor, undecodable stream) land
                // on the snapshot, not in a catch: without this the feed just
                // sits on the cover and looks broken.
                else
                  ValueListenableBuilder<PlaybackSnapshot>(
                    valueListenable: _engine.snapshot,
                    builder: (context, snapshot, _) {
                      final error = snapshot.error;
                      if (error == null || error.isEmpty) {
                        return const SizedBox.shrink();
                      }
                      if (_items.isNotEmpty) {
                        final id = _items[_index].id;
                        if (!_badCards.contains(id) && _brokenSkips < 8) {
                          WidgetsBinding.instance.addPostFrameCallback((_) {
                            _handlePlaybackFailure(id, error);
                          });
                          // The poster stays up for the few milliseconds
                          // before the next card opens; no error flash.
                          return const SizedBox.shrink();
                        }
                      }
                      return FeedError(
                        message: error,
                        onRetry: () => _openAt(_index),
                        leftInset: sidebarInset,
                      );
                    },
                  ),
                Positioned(
                  left: 0,
                  right: 0,
                  bottom: 0,
                  child: FeedProgress(engine: _engine, colors: tokens.colors),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}

/// Frosted top navigation. Sits above the PageView so a tap on a tab never
/// falls through to the video.

/// Small "still working" hint while a swiped card's first frame is late.
/// Invisible for normal swipes (they paint in ~100–300 ms); only a stream that
/// genuinely stalls shows it over the frozen previous frame.
class _FeedWaitHint extends StatelessWidget {
  const _FeedWaitHint();

  @override
  Widget build(BuildContext context) {
    return Center(
      child: IgnorePointer(
        child: Container(
          padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 9),
          decoration: BoxDecoration(
            color: const Color(0x99000000),
            borderRadius: BorderRadius.circular(10),
            border: Border.all(color: const Color(0x33FFFFFF)),
          ),
          child: const Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              SizedBox(
                width: 16,
                height: 16,
                child: CircularProgressIndicator(
                  strokeWidth: 2,
                  color: Colors.white70,
                ),
              ),
              SizedBox(width: 9),
              Text(
                '正在缓冲…',
                style: TextStyle(
                  color: Colors.white,
                  fontSize: AppFontSize.xxs,
                  fontWeight: FontWeight.w500,
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

/// Opaque cover used while a stream is opening, so the engine's previous
/// frame never shows under the new card.
class _FeedSwitchCurtain extends StatelessWidget {
  const _FeedSwitchCurtain({
    required this.cover,
    required this.title,
  });

  final String cover;
  final String title;

  @override
  Widget build(BuildContext context) {
    // The poster itself is the transition state: no dark wash and no spinner.
    // A viewer swiping fast sees the next drama's artwork, never a loading
    // screen, even if the first frame is still a few hundred ms away.
    return Stack(
      fit: StackFit.expand,
      children: [
        CoverImage(
          url: cover,
          seed: title,
          fit: BoxFit.cover,
          decodeWidth: 480,
        ),
      ],
    );
  }
}

/// Feed commands. The feed has no routes between cards, so an agent needs
/// "next/previous" as a business action; synthesised swipes also work but
/// depend on the custom gesture layer's edge zones.
class _FeedAgentProbe implements AgentProbe {
  _FeedAgentProbe(this.state);

  final _HomeFeedPageState state;

  @override
  String get pageType => 'home.feed';

  @override
  List<String> get actions => const [
        'next',
        'prev',
        'play',
        'pause',
        'toggle',
        'detail',
        'full',
        'tab',
        'refresh',
      ];

  @override
  Map<String, Object?> describe() {
    final snapshot = state._engine.snapshot.value;
    final item = state._items.isEmpty
        ? null
        : state._items[state._index.clamp(0, state._items.length - 1)];
    return {
      'index': state._index,
      'count': state._items.length,
      'itemId': item?.id ?? '',
      'title': item?.title ?? '',
      'tab': state._tab?.title ?? '',
      'tabKey': state._tab?.key ?? '',
      'tabs': [for (final tab in state._tabs) tab.title],
      'ready': snapshot.ready,
      'playing': snapshot.playing,
      'positionMs': snapshot.position.inMilliseconds,
      'error': snapshot.error,
    };
  }

  @override
  Future<Object?> invoke(String action, Map<String, Object?> args) async {
    switch (action) {
      case 'next':
        state._jump(1);
        return {'index': state._index + 1};
      case 'prev':
        state._jump(-1);
        return {'index': state._index - 1};
      case 'play':
        if (!state._engine.snapshot.value.playing) {
          await state._togglePlay();
        }
        return {'playing': true};
      case 'pause':
        if (state._engine.snapshot.value.playing) {
          await state._togglePlay();
        }
        return {'playing': false};
      case 'toggle':
        await state._togglePlay();
        return {'playing': state._engine.snapshot.value.playing};
      case 'detail':
        if (state._items.isEmpty) {
          throw const AgentProbeError('推荐流还没有内容');
        }
        unawaited(state._openDetailFromFeed(
          state._items[state._index.clamp(0, state._items.length - 1)],
        ));
        return {'dispatched': 'detail'};
      case 'full':
        if (state._items.isEmpty) {
          throw const AgentProbeError('推荐流还没有内容');
        }
        unawaited(state._openFull(
          state._items[state._index.clamp(0, state._items.length - 1)],
        ));
        return {'dispatched': 'full'};
      case 'tab':
        final raw = args['index'] ?? args['tab'] ?? 0;
        final index = raw is num ? raw.toInt() : int.tryParse('$raw') ?? 0;
        if (index < 0 || index >= state._tabs.length) {
          throw AgentProbeError(
            '没有第 $index 个 tab；可用 ${state._tabs.map((t) => t.title).join(', ')}',
          );
        }
        state._switchTab(state._tabs[index]);
        return {'tab': state._tabs[index].title};
      case 'refresh':
        unawaited(state._load(force: true));
        return {'refreshing': true};
      default:
        throw AgentProbeError('推荐流不支持 $action');
    }
  }
}

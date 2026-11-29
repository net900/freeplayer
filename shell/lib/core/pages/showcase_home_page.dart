import 'dart:async';

import 'package:flutter/material.dart';

import '../../app/app_controller.dart';
import '../../app/app_scope.dart';
import '../gateway/gateway_errors.dart';
import '../gateway/source_api.dart';
import '../logging/app_log.dart';
import '../platform/platform.dart';
import '../player/playback_coordinator.dart';
import '../renderer/page_registry.dart';
import '../sp/models.dart';
import '../theme/tokens.dart';
import '../widgets/cinematic.dart';
import '../widgets/cover_image.dart';
import '../widgets/film.dart';
import '../widgets/hero_carousel.dart';
import 'navigation.dart';
import 'player_page.dart';
import 'route.dart';
import 'search_page.dart';

/// Home for sources that are not the vertical short-drama feed.
///
/// One full-bleed blurred key art at a time, a smoked-glass stage for the
/// title and actions, and a filmstrip of the current page. The artwork is a
/// static filtered layer (RepaintBoundary); only the 900 ms cross-fade between
/// slides does any work, and the timer stops advancing when the route is not
/// visible.
class ShowcaseHomePage extends StatefulWidget {
  const ShowcaseHomePage({super.key, required this.ctx});

  final PageContext ctx;

  @override
  State<ShowcaseHomePage> createState() => _ShowcaseHomePageState();
}

/// One source's catalogue home as it was left, kept in memory for the
/// session. Desktop pages are recreated on every sidebar visit; restoring this
/// avoids a spinner and a full reload.
class _ShowcaseSession {
  _ShowcaseSession(this.hero, this.items, this.index, this.at);

  final List<Item> hero;
  final List<Item> items;
  final int index;
  final DateTime at;
}

class _ShowcaseHomePageState extends State<ShowcaseHomePage>
    with WidgetsBindingObserver {
  static final Map<String, _ShowcaseSession> _sessions = {};
  SourceApi? _api;
  AppController? _controller;
  HomeTab? _tab;
  List<Item> _items = const [];
  // Wide promo artwork from the source's hero endpoint (banner images). The
  // feed list stays for the strip below; the banner must not be posters.
  List<Item> _heroItems = const [];
  final GlobalKey<HeroCarouselState> _heroKey = GlobalKey<HeroCarouselState>();
  int _index = 0;
  bool _loading = true;
  bool _playing = false;
  String? _error;
  int _token = 0;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    final controller = AppScope.controllerOf(context);
    if (!identical(_controller, controller)) {
      _controller?.removeListener(_onController);
      _controller = controller;
      controller.addListener(_onController);
      _syncSource();
    }
  }

  @override
  void dispose() {
    _heroTimer?.cancel();
    final api = _api;
    if (api != null && _items.isNotEmpty) {
      _sessions[api.sourceId] = _ShowcaseSession(
        _heroItems,
        List<Item>.unmodifiable(_items),
        _index,
        DateTime.now(),
      );
    }
    WidgetsBinding.instance.removeObserver(this);
    _controller?.removeListener(_onController);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {}

  void _onController() {
    if (!mounted) return;
    _syncSource();
  }

  void _syncSource() {
    final api = _controller?.sourceApi;
    if (api == null) {
      if (_api != null) {
        setState(() {
          _api = null;
          _items = const [];
          _error = null;
          _loading = true;
        });
      }
      return;
    }
    if (identical(api, _api)) return;
    _api = api;
    final configured = _controller?.uiManifest?.homeTabs ?? const <HomeTab>[];
    _tab = configured.isEmpty ? null : configured.first;
    _items = const [];
    _index = 0;
    _error = null;
    _loading = true;
    // Coming back to 首页 must not reload the page: restore the last visit,
    // then refresh quietly in the background.
    final session = _sessions[api.sourceId];
    if (session != null && session.items.isNotEmpty) {
      _heroItems = session.hero;
      _items = session.items;
      _index = session.index.clamp(0, session.items.length - 1);
      _loading = false;
      // One load per app run: the session snapshot is reused until the app
      // exits. The refresh button is the explicit way to re-query.
      return;
    }
    // The welcome already fetched this screen's banner and rows: paint them
    // immediately instead of showing "正在取片", then refresh quietly.
    final prefetched = _controller?.catalogPrefetch;
    final channel = _tab?.channel ?? '';
    final usablePrefetch = prefetched != null &&
        prefetched.sourceId == _controller?.activeSourceId &&
        prefetched.channel == channel &&
        prefetched.items.isNotEmpty &&
        DateTime.now().difference(prefetched.at) < const Duration(minutes: 10);
    if (usablePrefetch) {
      AppLog.write(
        'home prefetch used channel="$channel" items=${prefetched.items.length}'
        ' hero=${prefetched.hero.length}',
      );
      _heroItems =
          prefetched.hero.isNotEmpty ? prefetched.hero : const <Item>[];
      _items = prefetched.items;
      _index = _firstCovered(_items);
      _loading = false;
      unawaited(_load(refresh: true, quiet: true));
      return;
    }
    unawaited(_load());
  }

  Future<void> _load({bool refresh = false, bool quiet = false}) async {
    final api = _api;
    if (api == null) return;
    final token = ++_token;
    if (!quiet) {
      setState(() {
        _loading = true;
        _error = null;
      });
    }
    try {
      // The banner endpoint carries the wide promo images; the feed carries
      // the catalogue rows. Fetch both at once.
      final heroFuture = api.hero().catchError((_) => const <Item>[]);
      final page = await api.feed(
        channel: _tab?.channel ?? '',
        refresh: refresh,
      );
      if (!mounted || token != _token) return;
      final items = page.items;
      final hero = await heroFuture;
      if (!mounted || token != _token) return;
      setState(() {
        if (items.isNotEmpty || !quiet) _items = items;
        if (hero.isNotEmpty) _heroItems = hero;
        _index = _firstCovered(_items);
        _loading = false;
        _error = null;
      });
    } on Object catch (error) {
      if (!mounted || token != _token) return;
      setState(() {
        // A quiet refresh keeps the prefetched screen on screen.
        _error =
            quiet && _items.isNotEmpty ? null : describeGatewayError(error);
        _loading = false;
      });
    }
  }

  static int _firstCovered(List<Item> items) {
    for (var i = 0; i < items.length; i++) {
      if (items[i].cover.isNotEmpty) return i;
    }
    return 0;
  }

  void _select(int index) {
    if (_items.isEmpty) return;
    final next = index.clamp(0, _items.length - 1);
    if (next != _index) {
      setState(() => _index = next);
      _warmDetail(_items[next]);
    }
  }

  /// Fetches the detail page for a slide the user is looking at, so pressing
  /// 观看 only has to resolve the stream. The local sources cache this payload
  /// (`_detailCache`), which is the first network step of `play()`.
  int _warmToken = 0;
  void _warmDetail(Item item) {
    final api = _api;
    if (api == null || item.id.isEmpty) return;
    final token = ++_warmToken;
    Future<void>.delayed(const Duration(milliseconds: 700), () async {
      if (!mounted || token != _warmToken) return;
      try {
        await api.detail(item.id);
      } on Object {
        // Warming is best effort; the play path retries anyway.
      }
    });
  }

  Future<void> _play(Item item) async {
    final api = _api;
    if (api == null || _playing) return;
    setState(() => _playing = true);
    final started = DateTime.now();
    final quality = AppScope.controllerOf(context).settings.defaultQuality;
    // `play()` resolves the first episode itself and the player loads the
    // episode list in the background. Asking for `episodes()` here fetched
    // the detail page a second time and sat on the critical path of the
    // 观看 button.
    Future<MediaPlan> resolve() async {
      try {
        final plan = await api.play(
          PlayRequest(
            itemId: item.id,
            episodeId: '',
            quality: quality.isEmpty ? 'auto' : quality,
          ),
        );
        AppLog.write(
          'home play resolve '
          '${DateTime.now().difference(started).inMilliseconds}ms '
          'ep=${plan.episodeId}',
        );
        return plan;
      } on Object {
        // A source whose play endpoint insists on an explicit episode id.
        final episodes = (await api.episodes(item.id)).episodes;
        return api.play(
          PlayRequest(
            itemId: item.id,
            episodeId: episodes.isEmpty ? '' : episodes.first.id,
            quality: quality.isEmpty ? 'auto' : quality,
          ),
        );
      }
    }

    try {
      unawaited(PlaybackCoordinator.instance.pauseAll());
      // The player route opens now and shows its own "connecting" frame; a
      // slow upstream no longer leaves the home page looking frozen.
      await openFullPlayer(
        context,
        resolve: resolve,
        title: item.title,
        api: api,
        itemId: item.id,
        cover: item.cover,
      );
    } on Object catch (error) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(content: Text(describeGatewayError(error))),
        );
      }
    } finally {
      if (mounted) setState(() => _playing = false);
    }
  }

  void _openSearch() {
    Navigator.of(context).push(
      instantRoute(
          (_) => const OpaquePage(transparent: true, child: SearchPage())),
    );
  }

  @override
  Widget build(BuildContext context) {
    if (isMobilePlatform) return _mobileHome(context);
    final items = _items;
    final media = MediaQuery.sizeOf(context);
    final wide = media.width >= 900;
    final sidebarInset =
        !isMobilePlatform && media.width >= AppSizes.drawerWidth
            ? AppSizes.sidebar
            : 0.0;
    final padLeft = sidebarInset + (wide ? 40 : 18);
    // The window chrome floats transparently over the banner and the shell
    // leaves the whole window to the page: drop the header below the drag bar
    // so its buttons never sit under the window controls.
    final titleInset = !isMobilePlatform && !(_controller?.immersive ?? false)
        ? AppSizes.titleBar
        : 0.0;
    return Stack(
      fit: StackFit.expand,
      children: [
        // No slide yet: the room is the fallback, otherwise the banner itself
        // is the page background (full-bleed swiper).
        if (items.isEmpty) ColoredBox(color: Film.ink),
        if (items.isNotEmpty)
          HeroCarousel(
            key: _heroKey,
            items: _heroItems.isNotEmpty ? _heroItems : items,
            leftInset: sidebarInset,
            busy: _playing,
            onIndexChanged: (index) {
              final hero = _heroItems;
              if (hero.isNotEmpty && index < hero.length) {
                _warmDetail(hero[index]);
              }
            },
            onOpenDetail: (item) {
              final api = _api;
              if (api != null) unawaited(openDetail(context, api, item));
            },
            onPlay: _play,
          ),
        SafeArea(
          bottom: false,
          child: Padding(
            padding: EdgeInsets.fromLTRB(
              padLeft,
              titleInset + 12,
              wide ? 36 : 16,
              0,
            ),
            // The stack stretches its non-positioned children, so the action
            // row must be pinned to the top edge explicitly. The window
            // controls' right inset comes from the window chrome itself.
            child: Align(
              alignment: Alignment.topRight,
              child: Row(
                mainAxisSize: MainAxisSize.min,
                children: [
                  _topAction(
                    Icons.search_rounded,
                    '搜索',
                    _openSearch,
                    overMedia: items.isNotEmpty,
                  ),
                  _topAction(
                    Icons.refresh_rounded,
                    '刷新',
                    _loading ? null : () => unawaited(_load(refresh: true)),
                    overMedia: items.isNotEmpty,
                  ),
                ],
              ),
            ),
          ),
        ),
        if (items.isEmpty)
          Center(
            child: _loading
                ? _statusStage(
                    title: '正在取片…',
                    body: '正在向源请求首页推荐。',
                    busy: true,
                  )
                : _error != null
                    ? _statusStage(
                        title: '首页暂时没有回应',
                        body: _error!,
                        action: _retryButton(),
                      )
                    : _statusStage(
                        title: '这里还没有片单',
                        body: '源返回了空首页，稍后再试。',
                        action: _retryButton(),
                      ),
          ),
        if (items.isNotEmpty)
          Positioned(
            left: padLeft,
            right: wide ? 36 : 16,
            bottom: 12,
            child: _filmstrip(items, wide),
          ),
      ],
    );
  }

  // ------------------------------------------------------------ phone home

  /// The phone does not get the desktop's edge-to-edge swiper: a landscape
  /// banner in a portrait window was cropped on every side. The phone home is
  /// a fixed 16:9 stage plus a readable block underneath, then the catalogue.
  int _heroIndex = 0;
  Timer? _heroTimer;

  List<Item> get _slides => _heroItems.isNotEmpty ? _heroItems : _items;

  Item? get _heroItem {
    final slides = _slides;
    if (slides.isEmpty) return null;
    return slides[_heroIndex.clamp(0, slides.length - 1)];
  }

  void _startHeroTimer() {
    _heroTimer?.cancel();
    final slides = _slides;
    if (slides.length < 2) return;
    _heroTimer = Timer.periodic(const Duration(seconds: 7), (_) {
      if (!mounted) return;
      setState(() => _heroIndex = (_heroIndex + 1) % _slides.length);
    });
  }

  Widget _mobileHome(BuildContext context) {
    final items = _items;
    final hero = _heroItem;
    if (items.isEmpty) {
      return ColoredBox(
        color: Film.ink,
        child: Center(
          child: _loading
              ? _statusStage(
                  title: '正在取片…',
                  body: '正在向源请求首页推荐。',
                  busy: true,
                )
              : _error != null
                  ? _statusStage(
                      title: '首页暂时没有回应',
                      body: _error!,
                      action: _retryButton(),
                    )
                  : _statusStage(
                      title: '这里还没有片单',
                      body: '源返回了空首页，稍后再试。',
                      action: _retryButton(),
                    ),
        ),
      );
    }
    if (_slides.length > 1 && _heroTimer == null) _startHeroTimer();
    return ColoredBox(
      color: Film.ink,
      child: CustomScrollView(
        slivers: [
          SliverToBoxAdapter(child: _mobileStage(context)),
          SliverToBoxAdapter(child: _mobileHeroCopy(context, hero)),
          SliverToBoxAdapter(child: _mobileStrip(context, items)),
          SliverToBoxAdapter(
            child: Padding(
              padding: const EdgeInsets.fromLTRB(18, 22, 18, 10),
              child: Row(
                children: [
                  Text(
                    '更多精选',
                    style: Film.display(
                      17,
                      color: Film.silver,
                      height: 1.1,
                      letterSpacing: -0.2,
                    ),
                  ),
                  const SizedBox(width: 8),
                  Expanded(
                    child: Container(height: 1, color: Film.hairline),
                  ),
                ],
              ),
            ),
          ),
          SliverPadding(
            padding: const EdgeInsets.fromLTRB(14, 0, 14, 28),
            sliver: SliverGrid(
              gridDelegate: const SliverGridDelegateWithFixedCrossAxisCount(
                crossAxisCount: 3,
                mainAxisSpacing: 14,
                crossAxisSpacing: 10,
                childAspectRatio: 0.56,
              ),
              delegate: SliverChildBuilderDelegate(
                (context, index) => _mobileCard(context, items[index]),
                childCount: items.length,
              ),
            ),
          ),
        ],
      ),
    );
  }

  Widget _mobileStage(BuildContext context) {
    final slides = _slides;
    final height = MediaQuery.sizeOf(context).width * 9 / 16;
    return SizedBox(
      height: height,
      child: Stack(
        fit: StackFit.expand,
        children: [
          PageView.builder(
            itemCount: slides.length,
            onPageChanged: (index) => setState(() => _heroIndex = index),
            itemBuilder: (context, index) {
              final art = artOf(slides[index]);
              return art.isEmpty
                  ? const ColoredBox(color: Color(0xFF17191D))
                  : CoverImage(
                      url: art,
                      seed: slides[index].title,
                      fit: BoxFit.cover,
                      decodeWidth: 1200,
                    );
            },
          ),
          const IgnorePointer(
            child: DecoratedBox(
              decoration: BoxDecoration(
                gradient: LinearGradient(
                  begin: Alignment.center,
                  end: Alignment.bottomCenter,
                  colors: [Color(0x00000000), Color(0x99000000)],
                ),
              ),
            ),
          ),
          Positioned(
            left: 16,
            bottom: 12,
            child: Row(
              children: [
                for (var i = 0; i < slides.length && i < 8; i++)
                  AnimatedContainer(
                    duration: AppDuration.micro,
                    width: i == _heroIndex ? 16 : 5,
                    height: 3,
                    margin: const EdgeInsets.only(right: 4),
                    decoration: BoxDecoration(
                      color: i == _heroIndex
                          ? Colors.white
                          : Colors.white.withValues(alpha: 0.45),
                      borderRadius: BorderRadius.circular(2),
                    ),
                  ),
              ],
            ),
          ),
        ],
      ),
    );
  }

  Widget _mobileHeroCopy(BuildContext context, Item? hero) {
    final categories = hero == null
        ? const <String>[]
        : (hero.extra['categories'] is List
            ? (hero.extra['categories'] as List)
                .map((e) => e.toString())
                .where((e) => e.isNotEmpty)
                .take(3)
                .toList()
            : const <String>[]);
    return Padding(
      padding: const EdgeInsets.fromLTRB(18, 16, 18, 0),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          if (categories.isNotEmpty)
            Text(
              categories.join('  /  '),
              style: Film.mono(9, color: Film.silverFaint, letterSpacing: 1.1),
            ),
          if (categories.isNotEmpty) const SizedBox(height: 7),
          Text(
            hero?.title ?? '',
            maxLines: 2,
            overflow: TextOverflow.ellipsis,
            style: Film.display(
              24,
              color: Film.silver,
              height: 1.12,
              letterSpacing: -0.6,
            ),
          ),
          if ((hero?.description ?? '').isNotEmpty) ...[
            const SizedBox(height: 8),
            Text(
              hero!.description,
              maxLines: 2,
              overflow: TextOverflow.ellipsis,
              style: Film.body(12.5, color: Film.silverDim, height: 1.55),
            ),
          ],
          const SizedBox(height: 14),
          Row(
            children: [
              GestureDetector(
                behavior: HitTestBehavior.opaque,
                onTap: hero == null ? null : () => unawaited(_play(hero)),
                child: Container(
                  height: 40,
                  padding: const EdgeInsets.symmetric(horizontal: 22),
                  decoration: BoxDecoration(
                    color: Film.amber,
                    borderRadius: BorderRadius.circular(999),
                  ),
                  alignment: Alignment.center,
                  child: const Row(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Icon(
                        Icons.play_arrow_rounded,
                        size: 18,
                        color: Color(0xFF1A0B08),
                      ),
                      SizedBox(width: 5),
                      Text(
                        '观看',
                        style: TextStyle(
                          color: Color(0xFF1A0B08),
                          fontSize: 13,
                          fontWeight: FontWeight.w700,
                        ),
                      ),
                    ],
                  ),
                ),
              ),
              const SizedBox(width: 10),
              GestureDetector(
                behavior: HitTestBehavior.opaque,
                onTap: hero == null
                    ? null
                    : () {
                        final api = _api;
                        if (api != null) {
                          unawaited(openDetail(context, api, hero));
                        }
                      },
                child: Container(
                  height: 40,
                  padding: const EdgeInsets.symmetric(horizontal: 18),
                  decoration: BoxDecoration(
                    borderRadius: BorderRadius.circular(999),
                    border: Border.all(color: Film.hairlineStrong),
                  ),
                  alignment: Alignment.center,
                  child: Text(
                    '剧集详情',
                    style: Film.body(
                      13,
                      color: Film.silver,
                      weight: FontWeight.w600,
                    ),
                  ),
                ),
              ),
            ],
          ),
        ],
      ),
    );
  }

  Widget _mobileStrip(BuildContext context, List<Item> items) {
    return SizedBox(
      height: 168,
      child: ListView.separated(
        scrollDirection: Axis.horizontal,
        padding: const EdgeInsets.fromLTRB(18, 20, 18, 0),
        itemCount: items.length,
        separatorBuilder: (_, __) => const SizedBox(width: 10),
        itemBuilder: (context, index) {
          final item = items[index];
          return GestureDetector(
            behavior: HitTestBehavior.opaque,
            onTap: () {
              final api = _api;
              if (api != null) unawaited(openDetail(context, api, item));
            },
            child: SizedBox(
              width: 96,
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  ClipRRect(
                    borderRadius: BorderRadius.circular(8),
                    child: SizedBox(
                      height: 132,
                      child: CoverImage(
                        url: item.cover,
                        seed: item.title,
                        decodeWidth: 240,
                        fit: BoxFit.cover,
                      ),
                    ),
                  ),
                  const SizedBox(height: 6),
                  Text(
                    item.title,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: Film.body(10.5, color: Film.silverDim, height: 1.2),
                  ),
                ],
              ),
            ),
          );
        },
      ),
    );
  }

  Widget _mobileCard(BuildContext context, Item item) {
    return GestureDetector(
      behavior: HitTestBehavior.opaque,
      onTap: () {
        final api = _api;
        if (api != null) unawaited(openDetail(context, api, item));
      },
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Expanded(
            child: ClipRRect(
              borderRadius: BorderRadius.circular(8),
              child: CoverImage(
                url: item.cover,
                seed: item.title,
                decodeWidth: 300,
                fit: BoxFit.cover,
              ),
            ),
          ),
          const SizedBox(height: 6),
          Text(
            item.title,
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
            style: Film.body(11, color: Film.silver, weight: FontWeight.w600),
          ),
          if (item.episodeCount > 0)
            Text(
              '全 ${item.episodeCount} 集',
              style: Film.mono(9, color: Film.silverFaint),
            ),
        ],
      ),
    );
  }

  Widget _topAction(
    IconData icon,
    String tooltip,
    VoidCallback? onTap, {
    required bool overMedia,
  }) {
    final idle = overMedia
        ? const Color(0xB3FFFFFF)
        : Film.silverDim.withValues(alpha: 0.7);
    final active = overMedia ? Colors.white : Film.silver;
    return SizedBox(
      width: 38,
      height: 38,
      child: IconButton(
        padding: EdgeInsets.zero,
        tooltip: tooltip,
        onPressed: onTap,
        icon: Icon(icon, size: 20, color: onTap == null ? idle : active),
      ),
    );
  }

  Widget _filmstrip(List<Item> items, bool wide) {
    return SizedBox(
      height: 112,
      child: ListView.separated(
        scrollDirection: Axis.horizontal,
        itemCount: items.length,
        separatorBuilder: (_, __) => const SizedBox(width: AppSpacing.x2),
        itemBuilder: (context, index) {
          final item = items[index];
          final selected = index == _index;
          return GestureDetector(
            behavior: HitTestBehavior.opaque,
            onTap: () {
              if (selected) {
                final api = _api;
                if (api != null) unawaited(openDetail(context, api, item));
              } else {
                _select(index);
              }
            },
            child: SizedBox(
              width: wide ? 74 : 64,
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  AnimatedContainer(
                    duration: AppDuration.overlay,
                    curve: AppDuration.ease,
                    height: 88,
                    decoration: BoxDecoration(
                      borderRadius: BorderRadius.circular(AppRadius.md),
                      border: Border.all(
                        color: selected
                            ? Colors.white
                            : Colors.white.withValues(alpha: 0.24),
                        width: selected ? 1.6 : 1,
                      ),
                    ),
                    child: ClipRRect(
                      borderRadius: BorderRadius.circular(AppRadius.md - 1),
                      child: Stack(
                        fit: StackFit.expand,
                        children: [
                          CoverImage(
                            url: item.cover,
                            seed: item.title,
                            decodeWidth: 200,
                          ),
                          if (selected)
                            Align(
                              alignment: Alignment.bottomLeft,
                              child: Container(
                                margin: const EdgeInsets.all(4),
                                width: 18,
                                height: 18,
                                decoration: const BoxDecoration(
                                  color: Colors.white,
                                  shape: BoxShape.circle,
                                ),
                                child: const Icon(
                                  Icons.play_arrow_rounded,
                                  size: 13,
                                  color: Color(0xFF0B0B0B),
                                ),
                              ),
                            ),
                        ],
                      ),
                    ),
                  ),
                  const SizedBox(height: 4),
                  Text(
                    item.title,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      color: selected
                          ? Colors.white
                          : Colors.white.withValues(alpha: 0.62),
                      fontSize: 10,
                      fontWeight: selected ? FontWeight.w600 : FontWeight.w400,
                    ),
                  ),
                ],
              ),
            ),
          );
        },
      ),
    );
  }

  Widget _statusStage({
    required String title,
    required String body,
    bool busy = false,
    Widget? action,
  }) {
    return Container(
      width: double.infinity,
      constraints: const BoxConstraints(maxWidth: 560),
      padding: const EdgeInsets.all(AppSpacing.x6),
      decoration: BoxDecoration(
        color: Film.inkSoft,
        borderRadius: BorderRadius.circular(CinemaLayout.stageRadius),
        border: Border.all(color: Film.hairline),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        mainAxisSize: MainAxisSize.min,
        children: [
          Row(
            children: [
              if (busy) ...[
                SizedBox(
                  width: 14,
                  height: 14,
                  child: CircularProgressIndicator(
                    strokeWidth: 1.6,
                    color: Film.amber,
                  ),
                ),
                const SizedBox(width: AppSpacing.x2),
              ],
              Text(
                title,
                style: TextStyle(
                  color: Film.silver,
                  fontSize: AppFontSize.h3,
                  fontWeight: FontWeight.w700,
                  letterSpacing: -0.3,
                ),
              ),
            ],
          ),
          const SizedBox(height: AppSpacing.x2),
          Text(
            body,
            style: TextStyle(
              color: Film.silverDim,
              fontSize: AppFontSize.body,
              height: 1.6,
            ),
          ),
          if (action != null) ...[
            const SizedBox(height: AppSpacing.x4),
            action,
          ],
        ],
      ),
    );
  }

  Widget _retryButton() {
    return Align(
      alignment: Alignment.centerLeft,
      child: CinemaButton(
        label: '重新加载',
        icon: Icons.refresh_rounded,
        tone: CinemaButtonTone.primary,
        onPressed: () => unawaited(_load(refresh: true)),
      ),
    );
  }
}

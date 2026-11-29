import 'dart:async';
import 'dart:math' as math;

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../app/app_scope.dart';
import '../../l10n/strings.dart';
import '../agent_bridge/agent_probe.dart';
import '../gateway/gateway_errors.dart';
import '../logging/app_log.dart';
import '../gateway/source_api.dart';
import '../library/local_library.dart';
import '../platform/platform.dart';
import '../renderer/page_registry.dart';
import '../sp/emoji.dart';
import '../sp/models.dart';
import '../sp/quality.dart';
import '../theme/tokens.dart';
import '../widgets/cover_image.dart';
import '../widgets/film.dart';
import 'comment_sheet.dart';
import 'common.dart';
import 'login_sheet.dart';
import 'loading.dart';
import '../downloads/download_sheet.dart';
import 'navigation.dart';
import 'page_title.dart';
import 'player_page.dart';
import 'player_sheets.dart';
import 'route.dart';

class DetailPage extends StatelessWidget {
  const DetailPage({super.key, required this.ctx});

  final PageContext ctx;

  @override
  Widget build(BuildContext context) {
    final api = AppScope.controllerOf(context).sourceApi;
    if (api == null) {
      return const StatePanel(
        icon: Icons.movie_outlined,
        title: AppStrings.emptyTitle,
        body: AppStrings.emptyBody,
      );
    }
    return AppAsyncView<Item>(
      load: () => api.detail(ctx.itemId),
      skeleton: const SkeletonList(),
      builder: (context, item) => DetailContent(item: item, api: api),
    );
  }
}

class DetailContent extends StatefulWidget {
  const DetailContent({
    super.key,
    required this.item,
    required this.api,
    this.poster = '',
  });

  final Item item;
  final SourceApi api;

  /// Vertical poster from the list/player. `video_detail.cover` is a landscape
  /// banner (640×360), so it must not be used in the 3:4 poster frame.
  final String poster;

  @override
  State<DetailContent> createState() => _DetailContentState();
}

class _DetailContentState extends State<DetailContent> {
  EpisodePage? _episodes;
  Object? _error;
  bool _loading = true;
  bool _started = false;
  bool _favorite = false;
  bool _favoriteLoaded = false;
  bool _playing = false;
  bool _liked = false;
  bool _reserved = false;
  int _likeCount = 0;
  int _commentCount = 0;
  int _remoteIndex = -1;
  String _remoteVid = '';
  int _remoteWatchedMs = 0;
  Item? _fresh;
  String _score = '';
  int _pendingInitial = 0;
  Map<String, int> _localPositions = const {};
  List<Item> _albumItems = const [];
  bool _albumLoading = false;
  bool _albumFailed = false;
  Set<String> _reservedAlbum = const {};
  List<Item> _related = const [];
  List<Comment> _comments = const [];
  bool _commentsLoading = false;
  bool _commentsLoaded = false;
  bool _commentsLoadingMore = false;
  bool _commentsAuthRequired = false;
  bool _commentsReloadPending = false;
  String _commentsEpisodeId = '';
  String _commentNext = '';
  String? _commentsError;
  int? _episodeWindowStart;
  final ScrollController _pageScroll = ScrollController();
  late final _DetailAgentProbe _agentProbe = _DetailAgentProbe(this);

  String get _seriesKey => '${widget.api.sourceId}:${widget.item.id}';

  @override
  void initState() {
    super.initState();
    final extra = widget.item.extra;
    _liked = extra['liked'] == true;
    _reserved = extra['followed'] == true;
    _likeCount =
        extra['like_count'] is num ? (extra['like_count'] as num).toInt() : 0;
    _commentCount = extra['comment_count'] is num
        ? (extra['comment_count'] as num).toInt()
        : 0;
    _score = (extra['score'] ?? '').toString().trim();
    AgentProbes.push(_agentProbe);
  }

  void _initialDone() {
    if (!mounted) return;
    setState(() {
      if (_pendingInitial > 0) _pendingInitial--;
    });
  }

  /// One quiet retry for every first-screen request: a single timeout from
  /// the upstream should not turn the section into a failure panel.
  Future<T> _retryOnce<T>(String what, Future<T> Function() run) async {
    try {
      return await run();
    } on Object catch (first) {
      AppLog.write('detail $what failed, retrying: $first');
      await Future<void>.delayed(const Duration(milliseconds: 420));
      try {
        return await run();
      } on Object catch (second) {
        AppLog.write('detail $what failed after retry: $second');
        rethrow;
      }
    }
  }

  /// The detail payload has no rating for every title; a suggestion lookup is
  /// cheap and runs after the page is already usable.
  Future<void> _loadScoreFallback(String title) async {
    if (title.isEmpty) return;
    // The rating can arrive while the viewer is reading. Firing the search
    // lookup in the same burst as the episode list and the first stream made
    // all of them slower on a slow upstream.
    await Future<void>.delayed(const Duration(seconds: 2));
    if (!mounted) return;
    try {
      final result = await widget.api.suggest(title, limit: 5);
      var next = '';
      for (final item in result.items) {
        final value = (item.extra['score'] ?? '').toString().trim();
        if (value.isEmpty) continue;
        if (item.id == widget.item.id || item.title == title) {
          next = value;
          break;
        }
        if (next.isEmpty) next = value;
      }
      if (!mounted || next.isEmpty) return;
      setState(() => _score = next);
    } on Object {
      // A missing rating is better than delaying the page.
    }
  }

  Future<void> _loadAlbum() async {
    if (_albumLoading) return;
    final albumId = (widget.item.extra['album_id'] ?? '').toString();
    final attempts =
        albumId.isNotEmpty || widget.item.extra['multi_season'] == true ? 3 : 2;
    setState(() {
      _albumLoading = true;
      _albumFailed = false;
    });
    // The season lookup is the slowest request on the page and the upstream
    // occasionally times out; retrying keeps 作品系列 from disappearing for
    // the whole visit because of one transient failure.
    var errored = false;
    for (var attempt = 0; attempt < attempts; attempt++) {
      try {
        final page = await widget.api.album(
          widget.item.id,
          albumId: albumId,
        );
        if (!mounted) return;
        if (page.items.isNotEmpty) {
          setState(() {
            _albumItems = page.items;
            _albumLoading = false;
          });
          unawaited(_loadAlbumReservations());
          return;
        }
      } on Object {
        errored = true;
      }
      if (attempt + 1 < attempts) {
        await Future<void>.delayed(
          Duration(milliseconds: 400 * (attempt + 1)),
        );
        if (!mounted) return;
      }
    }
    if (!mounted) return;
    setState(() {
      _albumLoading = false;
      // An empty answer is a valid "this work has no collection"; only a
      // request failure earns the retry panel.
      _albumFailed = errored;
    });
  }

  Future<void> _loadAlbumReservations() async {
    final ids = <String>{};
    try {
      for (final online in const [false, true]) {
        final page = await widget.api.reservations(limit: 50, online: online);
        for (final item in page.items) {
          if (item.id.isNotEmpty) ids.add(item.id);
        }
      }
    } on Object {
      // Logged out: nothing is marked 已预约.
    }
    if (mounted) setState(() => _reservedAlbum = ids);
  }

  Future<void> _loadRelated() async {
    try {
      final page = await _retryOnce(
        'related',
        () => widget.api.related(widget.item.id),
      );
      if (!mounted) return;
      setState(() => _related = page.items);
    } on Object {
      // Related works are optional.
    }
  }

  /// video_detail's followed/has_digg flags lag behind the account, so the
  /// gateway rebuilds them. Refresh them when the page opens.
  Future<void> _loadStats() async {
    try {
      final fresh = await _retryOnce(
        'stats',
        () => widget.api.detail(widget.item.id),
      );
      if (!mounted) return;
      final extra = fresh.extra;
      final freshScore = (extra['score'] ?? '').toString().trim();
      setState(() {
        _fresh = fresh;
        if (freshScore.isNotEmpty) _score = freshScore;
        if (extra.containsKey('liked')) _liked = extra['liked'] == true;
        if (extra.containsKey('followed')) {
          _reserved = extra['followed'] == true;
        }
        final likeCount = extra['like_count'];
        if (likeCount is num && likeCount > 0) {
          _likeCount = likeCount.toInt();
        }
        final commentCount = extra['comment_count'];
        if (commentCount is num && commentCount > 0) {
          _commentCount = commentCount.toInt();
        }
      });
      if (_score.isEmpty) {
        unawaited(_loadScoreFallback(fresh.title));
      }
    } on Object {
      // The list payload already carries a reasonable guess.
    }
  }

  @override
  void dispose() {
    AgentProbes.remove(_agentProbe);
    _pageScroll.dispose();
    super.dispose();
  }

  /// Comment groups are keyed by the episode vid. A series id reads back
  /// empty, so the first episode id is the only reliable key. Reading it at
  /// call time (instead of caching the empty pre-episode answer) is what makes
  /// 剧评 appear on the first visit.
  String get _commentEpisodeId {
    final episodes = _episodes?.episodes ?? const <Episode>[];
    return episodes.isEmpty ? '' : episodes.first.id;
  }

  Future<void> _loadComments({bool more = false}) async {
    final target = _commentEpisodeId;
    if (more) {
      if (_commentsLoadingMore ||
          _commentNext.isEmpty ||
          _commentsEpisodeId != target) {
        return;
      }
      setState(() => _commentsLoadingMore = true);
    } else {
      if (_commentsLoading) {
        _commentsReloadPending = true;
        return;
      }
      if (_commentsLoaded && _commentsEpisodeId == target) return;
      setState(() {
        _commentsLoading = true;
        _commentsError = null;
        _commentsAuthRequired = false;
      });
    }
    try {
      final page = await _retryOnce(
        'comments',
        () => widget.api.comments(
          itemId: widget.item.id,
          episodeId: target,
          kind: 'review',
          cursor: more ? _commentNext : '',
          limit: 30,
        ),
      );
      if (!mounted) return;
      // Episodes can land while this request is in flight. The empty answer
      // for the series id must not win over the episode-keyed one.
      if (target != _commentEpisodeId) {
        _commentsReloadPending = true;
        setState(() {
          _commentsLoading = false;
          _commentsLoadingMore = false;
        });
        return;
      }
      setState(() {
        final seen = _comments.map((comment) => comment.id).toSet();
        _comments = more
            ? [
                ..._comments,
                ...page.items.where((comment) => !seen.contains(comment.id)),
              ]
            : page.items;
        _commentNext = page.next;
        _commentsLoaded = true;
        _commentsEpisodeId = target;
        _commentsLoading = false;
        _commentsLoadingMore = false;
        _commentsAuthRequired = false;
        if (page.total > 0) _commentCount = page.total;
      });
    } on Object catch (error) {
      if (!mounted) return;
      setState(() {
        _commentsError = describeGatewayError(error);
        _commentsAuthRequired =
            error is SpException && error.code == SpErrorCode.unauthorized;
        _commentsLoading = false;
        _commentsLoadingMore = false;
      });
    } finally {
      if (mounted && _commentsReloadPending) {
        _commentsReloadPending = false;
        _commentsLoaded = false;
        unawaited(_loadComments());
      }
    }
  }

  Future<bool> _requireLogin(Object error) async {
    if (error is SpException && error.code == SpErrorCode.unauthorized) {
      if (!mounted) return false;
      final api = widget.api;
      final ok = await showLoginSheet(context, api: api);
      return ok;
    }
    return false;
  }

  Future<bool> _runAuthAware(Future<void> Function() action) async {
    try {
      await action();
      return true;
    } on Object catch (error) {
      if (!mounted) return false;
      final loggedIn = await _requireLogin(error);
      if (!loggedIn || !mounted) {
        if (mounted) {
          ScaffoldMessenger.of(context).showSnackBar(
            SnackBar(content: Text(describeGatewayError(error))),
          );
        }
        return false;
      }
      try {
        await action();
        return true;
      } on Object catch (retryError) {
        if (!mounted) return false;
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(content: Text(retryError.toString())),
        );
        return false;
      }
    }
  }

  /// The drama's like is the first episode's like: that is the number the
  /// detail page shows, and it stays independent from the episode you are
  /// watching (that one is liked from the player).
  String _likeEpisodeId() {
    final first = (_fresh ?? widget.item).extra['first_vid'];
    if (first is String && first.isNotEmpty) return first;
    final episodes = _episodes?.episodes ?? const <Episode>[];
    return episodes.isEmpty ? '' : episodes.first.id;
  }

  Future<void> _toggleLike() async {
    final next = !_liked;
    final previousCount = _likeCount;
    setState(() {
      _liked = next;
      _likeCount += next ? 1 : -1;
    });
    final ok = await _runAuthAware(() async {
      await widget.api.setLike(
        widget.item.id,
        next,
        episodeId: _likeEpisodeId(),
      );
    });
    if (!ok && mounted) {
      setState(() {
        _liked = !next;
        _likeCount = previousCount;
      });
    }
  }

  /// Whether the series has started airing. A failed episode request must not
  /// turn a released drama into an unreleased one.
  bool get _released {
    final extra = (_fresh ?? widget.item).extra;
    if (extra['is_online'] is bool) return extra['is_online'] == true;
    final status = extra['status'];
    if (status is num && status > 0) return true;
    return (_episodes?.episodes ?? const <Episode>[]).isNotEmpty;
  }

  Future<void> _toggleReservation() async {
    final released = _released;
    final next = !_reserved;
    setState(() => _reserved = next);
    final ok = await _runAuthAware(() async {
      // Released series are followed (追更); only unreleased ones can be
      // reserved. The upstream rejects reserving a live series.
      if (released) {
        await widget.api.setFollow(widget.item.id, next);
      } else {
        await widget.api.setReservation(widget.item.id, next);
      }
    });
    if (!ok && mounted) setState(() => _reserved = !next);
  }

  Future<void> _share() async {
    await _runAuthAware(() async {
      final url = await widget.api.shareLink(itemId: widget.item.id);
      await Clipboard.setData(ClipboardData(text: url));
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('已复制分享链接：$url')),
      );
    });
  }

  Future<void> _openComments() async {
    final api = widget.api;
    final episodeId = _commentEpisodeId;
    if (episodeId.isEmpty) {
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(content: Text('正在载入剧集，请稍候')),
      );
      return;
    }
    // The comment groups are keyed by the episode vid: a series id accepts
    // writes but reads back empty, so 剧评 also uses the first episode.
    final changed = await showCommentSheet(
      context,
      api: api,
      itemId: widget.item.id,
      episodeId: episodeId,
      kind: 'review',
      title: '剧评',
      emptyText: '这部剧还没有剧评',
    );
    if (changed && mounted) {
      setState(() {
        _commentsLoaded = false;
        _commentsError = null;
        _commentsAuthRequired = false;
      });
      unawaited(_loadComments());
    }
  }

  /// The first screen's requests start here, not in [initState]: they read
  /// AppScope (library, controller) before their first await, and Flutter
  /// forbids reading an inherited widget until initState has finished. The
  /// page used to fail with "dependOnInheritedWidgetOfExactType was called
  /// before initState completed", which only a manual 重试 could clear.
  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    if (!_favoriteLoaded) {
      _favoriteLoaded = true;
      _loadFavorite();
    }
    if (_started) return;
    _started = true;
    // Every initial request runs concurrently; the bar disappears when the
    // slowest one settles. Only the data visible on the first screen counts
    // toward the hint; the series and related sections keep loading in the
    // background.
    _pendingInitial = 3;
    _loadEpisodes().whenComplete(_initialDone);
    unawaited(_loadAccountProgress().whenComplete(_initialDone));
    unawaited(_loadStats().whenComplete(_initialDone));
    unawaited(_loadRelated());
    unawaited(_loadAlbum());
  }

  Future<void> _loadEpisodes() async {
    setState(() {
      _loading = true;
      _error = null;
    });
    try {
      // Read the scope before awaiting: the element can be gone by the time
      // the request returns.
      final library = AppScope.of(context).library;
      final page = await _retryOnce(
        'episodes',
        () => widget.api.episodes(widget.item.id),
      );
      final positions = await library.episodePositions(_seriesKey);
      if (!mounted) return;
      setState(() {
        _episodes = page;
        _localPositions = positions;
        _loading = false;
      });
      // 剧评 can only be read with an episode id. Wait for the list instead
      // of caching the empty answer fetched with the series id.
      if (_commentEpisodeId.isNotEmpty &&
          _commentsEpisodeId != _commentEpisodeId) {
        _commentsReloadPending = false;
        unawaited(_loadComments());
      }
      unawaited(_loadAccountProgress());
    } on Object catch (error) {
      if (!mounted) return;
      setState(() {
        _error = error;
        _loading = false;
      });
    }
  }

  /// Reads the account's last position so another device's progress shows up
  /// here too. Best-effort: logged-out or offline keeps the local record.
  DateTime? _progressFetchedAt;

  Future<void> _loadAccountProgress() async {
    // Called at start and again once the episode list arrives; both hit the
    // same endpoint. One answer is enough for several seconds.
    final at = _progressFetchedAt;
    if (at != null &&
        DateTime.now().difference(at) < const Duration(seconds: 5)) {
      return;
    }
    try {
      final payload = await widget.api.progress(widget.item.id);
      _progressFetchedAt = DateTime.now();
      if (!mounted || payload['logged_in'] == false) return;
      for (final row in _progressRows(payload)) {
        final id =
            '${row['book_id'] ?? row['book_id_str'] ?? row['series_id'] ?? ''}';
        if (id != widget.item.id) continue;
        final index = row['vid_index'];
        if (!mounted) return;
        setState(() {
          _remoteIndex = index is num ? index.toInt() : -1;
          _remoteVid = '${row['vid'] ?? ''}';
          final at = row['last_watch_time'];
          _remoteWatchedMs = at is num ? at.toInt() : 0;
        });
        return;
      }
      await _loadHistoryFallback();
    } on Object {
      // The local library still drives resume when the account is unavailable.
    }
  }

  /// read_progress/get only contains real playback rows; our own uploads may
  /// land in read_history/list instead (§3.4.5).
  Future<void> _loadHistoryFallback() async {
    try {
      final page = await widget.api.history(limit: 50);
      for (final item in page.items) {
        if (item.id != widget.item.id) continue;
        if (!mounted) return;
        final index = item.extra['vid_index'];
        setState(() {
          if (index is num) _remoteIndex = index.toInt();
          final vid = item.extra['vid'];
          if (vid is String) _remoteVid = vid;
        });
        return;
      }
    } on Object {
      // Local positions still drive resume.
    }
  }

  List<Map<String, dynamic>> _progressRows(Map<String, dynamic> payload) {
    final out = <Map<String, dynamic>>[];
    void take(Object? value) {
      if (value is! List) return;
      for (final row in value) {
        if (row is Map) out.add(Map<String, dynamic>.from(row));
      }
    }

    final data = payload['data'];
    if (data is Map) {
      take(data['video_data']);
      take(data['data']);
    }
    take(payload['video_data']);
    return out;
  }

  Episode? _remoteEpisode(List<Episode> episodes) {
    for (final episode in episodes) {
      if (_remoteVid.isNotEmpty && episode.id == _remoteVid) return episode;
    }
    for (final episode in episodes) {
      if (_remoteIndex >= 0 && episode.index == _remoteIndex) return episode;
    }
    return null;
  }

  Future<void> _loadFavorite() async {
    final library = AppScope.of(context).library;
    final favorite = await library.isFavorite(_seriesKey);
    if (!mounted) return;
    setState(() => _favorite = favorite);
  }

  Future<void> _toggleFavorite() async {
    final library = AppScope.of(context).library;
    final item = widget.item;
    final next = !_favorite;
    try {
      await widget.api.setFavorite(item.id, next);
    } on Object catch (error) {
      // Local favorites still work offline; the upstream shelf is best-effort.
      if (error is SpException && error.code == SpErrorCode.unauthorized) {
        if (mounted) {
          ScaffoldMessenger.of(context).showSnackBar(
            const SnackBar(content: Text('已保存到本地收藏；登录后可同步到账号')),
          );
        }
      }
    }
    await library.toggleFavorite(
      LibraryRecord(
        seriesKey: _seriesKey,
        title: item.title,
        cover: item.cover,
        sourceId: widget.api.sourceId,
        itemId: item.id,
        updatedAt: DateTime.now().toIso8601String(),
      ),
    );
    if (!mounted) return;
    setState(() => _favorite = !_favorite);
  }

  Future<void> _playResume() async {
    final episodes = _episodes?.episodes ?? const <Episode>[];
    if (episodes.isEmpty) return;
    var target = episodes.first;
    Episode? local;
    DateTime? localAt;
    final history = await AppScope.of(context).library.history();
    for (final record in history) {
      if (record.seriesKey != _seriesKey || record.episodeId.isEmpty) continue;
      for (final episode in episodes) {
        if (episode.id == record.episodeId) {
          local = episode;
          break;
        }
      }
      localAt = DateTime.tryParse(record.updatedAt);
      break;
    }
    final remote = _remoteEpisode(episodes);
    // Whichever side watched more recently wins: local catches this device,
    // the account covers every other device.
    final remoteWins = remote != null &&
        (local == null ||
            _remoteWatchedMs > (localAt?.millisecondsSinceEpoch ?? 0));
    if (remoteWins) {
      target = remote;
    } else if (local != null) {
      target = local;
    }
    await _play(target);
  }

  bool _watched(Episode episode) {
    if ((_localPositions[episode.id] ?? 0) > 5) return true;
    if (_remoteIndex >= 0) return episode.index <= _remoteIndex;
    // Some progress payloads only carry the last episode vid. Treat the
    // episodes up to it as watched so the header and the "current" cell agree.
    final episodes = _episodes?.episodes;
    if (episodes == null) return false;
    final remote = _remoteEpisode(episodes);
    return remote != null && episode.index <= remote.index;
  }

  String _playLabel() {
    final episodes = _episodes?.episodes ?? const <Episode>[];
    final remote = _remoteEpisode(episodes);
    return remote == null ? AppStrings.play : '继续观看 第${remote.index}集';
  }

  String get _qualityPref {
    final quality = AppScope.controllerOf(context).settings.defaultQuality;
    return quality == Quality.auto || quality.isEmpty ? 'auto' : quality;
  }

  Future<void> _play(Episode episode) async {
    if (_playing) return;
    setState(() => _playing = true);
    try {
      final plan = await widget.api.play(
        PlayRequest(
          itemId: widget.item.id,
          episodeId: episode.id,
          quality: _qualityPref,
        ),
      );
      if (!mounted) return;
      final episodes = _episodes?.episodes ?? const <Episode>[];
      final exit = await openFullPlayer(
        context,
        plan: plan,
        title: widget.item.title,
        api: widget.api,
        itemId: widget.item.id,
        episodes: episodes,
        episodeId: episode.id,
        cover: widget.item.cover,
      );
      // The player may have switched to another 作品系列: open that work's
      // detail, not the one this page was built for.
      if (!mounted || exit == null || !exit.wantsDetail) return;
      try {
        final current = await widget.api.detail(exit.itemId);
        if (mounted) {
          await openDetail(
            context,
            widget.api,
            current,
            poster: exit.cover,
          );
        }
      } on Object {
        // The player is already closed; keep the current detail page.
      }
    } on Object catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text(describeGatewayError(error))),
      );
    } finally {
      if (mounted) setState(() => _playing = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final item = _fresh ?? widget.item;
    final episodes = _episodes?.episodes ?? const <Episode>[];
    final poster = widget.poster.isNotEmpty
        ? widget.poster
        : (widget.item.cover.isNotEmpty ? widget.item.cover : item.cover);
    final title = item.title.trim().isNotEmpty ? item.title : widget.item.title;
    final ownBackdrop = item.extra['backdrop']?.toString() ?? '';
    final art = ownBackdrop.isNotEmpty
        ? ownBackdrop
        : (widget.item.extra['backdrop']?.toString() ?? poster);
    return PageTitleBinding(
      title: title,
      hideInChrome: true,
      child: Stack(
        fit: StackFit.expand,
        children: [
        Positioned.fill(
          child: RepaintBoundary(child: _detailBackdrop(art, title)),
        ),
        CustomScrollView(
          controller: _pageScroll,
          slivers: [
            SliverToBoxAdapter(
              child: _hero(context, item, title, poster, episodes),
            ),
            SliverToBoxAdapter(
              child: _padded(
                context,
                child: _episodesSection(context, episodes),
              ),
            ),
            SliverToBoxAdapter(
              child: _padded(
                context,
                child: _seriesBlock(context),
              ),
            ),
            SliverToBoxAdapter(
              child: _padded(
                context,
                child: _commentsBlock(context),
              ),
            ),
            if (_related.isNotEmpty)
              SliverToBoxAdapter(
                child: _padded(
                  context,
                  child: _relatedBlock(context),
                ),
              ),
            const SliverToBoxAdapter(child: SizedBox(height: 80)),
          ],
        ),
        if (isMobilePlatform)
          Positioned(
            left: 14,
            top: MediaQuery.paddingOf(context).top + 10,
            child: Material(
              color: Colors.black.withValues(alpha: 0.34),
              shape: CircleBorder(
                side: BorderSide(color: Film.hairlineStrong),
              ),
              clipBehavior: Clip.antiAlias,
              child: InkWell(
                onTap: () => Navigator.of(context).maybePop(),
                child: SizedBox(
                  width: 42,
                  height: 42,
                  child: Icon(
                    Icons.arrow_back_ios_new_rounded,
                    size: 18,
                    color: Film.silver,
                  ),
                ),
              ),
            ),
          ),
      ],
      ),
    );
  }

  Widget _detailBackdrop(String art, String title) {
    final dark = Theme.of(context).brightness == Brightness.dark;
    return Stack(
      fit: StackFit.expand,
      children: [
        if (art.isNotEmpty)
          Opacity(
            opacity: dark ? 0.72 : 0.26,
            child: CoverImage(
              url: art,
              seed: title,
              fit: BoxFit.cover,
              decodeWidth: 360,
              blurSigma: 26,
            ),
          )
        else
          ColoredBox(
            color: dark ? const Color(0xFF0A0B0B) : const Color(0xFFF2F3F5),
          ),
        DecoratedBox(
          decoration: BoxDecoration(
            gradient: LinearGradient(
              begin: Alignment.topCenter,
              end: Alignment.bottomCenter,
              colors: dark
                  ? const [
                      Color(0xB3070809),
                      Color(0x66070809),
                      Color(0xE6070809),
                    ]
                  : const [
                      Color(0xD9FFFFFF),
                      Color(0x99F7F8FA),
                      Color(0xFAF6F7F9),
                    ],
              stops: const [0, 0.45, 1],
            ),
          ),
        ),
        DecoratedBox(
          decoration: BoxDecoration(
            gradient: LinearGradient(
              begin: Alignment.centerLeft,
              end: Alignment.centerRight,
              colors: dark
                  ? const [
                      Color(0x80070809),
                      Color(0x14070809),
                      Color(0x40070809),
                    ]
                  : const [
                      Color(0x66FFFFFF),
                      Color(0x14FFFFFF),
                      Color(0x33FFFFFF),
                    ],
            ),
          ),
        ),
      ],
    );
  }

  /// A dossier, not a banner: the work's name belongs with its poster and
  /// facts, so it never becomes a second page header floating over the blur.
  Widget _hero(
    BuildContext context,
    Item item,
    String title,
    String poster,
    List<Episode> episodes,
  ) {
    final media = MediaQuery.sizeOf(context);
    final wide = media.width >= 900;
    final categories = stringList(item.extra['categories']);
    final status =
        _released ? (item.extra['finished'] == true ? '已完结' : '连载中') : '待上线';
    final count = episodes.isNotEmpty ? episodes.length : item.episodeCount;
    final description = item.description.isNotEmpty
        ? item.description
        : widget.item.description;
    final facts = <String>[
      if (count > 0) '全 $count 集',
      if (_score.isNotEmpty) '$_score 分',
      if (item.updatedAt.isNotEmpty) '更新 ${item.updatedAt}',
    ];
    final eyebrow = Row(
      children: [
        Text(
          status,
          style: Film.body(
            12.5,
            weight: FontWeight.w800,
            color: Film.amber,
            height: 1.2,
          ),
        ),
        if (categories.isNotEmpty) ...[
          const SizedBox(width: 10),
          Expanded(
            child: Text(
              categories.take(3).join(' / '),
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: Film.body(
                12.5,
                weight: FontWeight.w500,
                color: Film.silverDim,
                height: 1.2,
              ),
            ),
          ),
        ],
      ],
    );
    final factsText = facts.isEmpty
        ? const SizedBox.shrink()
        : Text(
            facts.join('   ·   '),
            maxLines: 2,
            overflow: TextOverflow.ellipsis,
            style: Film.body(
              wide ? 12.5 : 11.5,
              weight: FontWeight.w500,
              color: Film.silverFaint,
              height: 1.5,
            ),
          );
    final titleText = Text(
      title,
      maxLines: 2,
      overflow: TextOverflow.ellipsis,
      style: Film.display(
        wide ? 30 : 22,
        height: 1.18,
        letterSpacing: wide ? -0.8 : -0.4,
      ),
    );
    final descriptionText = description.isEmpty
        ? const SizedBox.shrink()
        : Text(
            description,
            maxLines: 3,
            overflow: TextOverflow.ellipsis,
            style: Film.body(
              wide ? 13.5 : 13,
              color: Film.silverDim,
              height: 1.7,
            ),
          );
    final primary = AgentTarget(
      id: 'detail.play',
      label: _playLabel(),
      child: FilmPrimaryButton(
        label: _playLabel(),
        busy: _playing,
        onPressed: episodes.isEmpty || _playing ? null : _playResume,
        height: wide ? 48 : 46,
      ),
    );
    if (!wide) {
      return Padding(
        padding: const EdgeInsets.fromLTRB(20, 58, 20, 4),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Semantics(
                  label: title,
                  image: true,
                  child: _heroPoster(
                    poster,
                    title,
                    width: 96,
                    height: 134,
                    compact: true,
                  ),
                ),
                const SizedBox(width: 14),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      eyebrow,
                      if (facts.isNotEmpty) ...[
                        const SizedBox(height: 8),
                        factsText,
                      ],
                    ],
                  ),
                ),
              ],
            ),
            const SizedBox(height: 14),
            titleText,
            if (description.isNotEmpty) ...[
              const SizedBox(height: 12),
              descriptionText,
            ],
            const SizedBox(height: 16),
            SizedBox(width: double.infinity, child: primary),
            const SizedBox(height: 13),
            SingleChildScrollView(
              scrollDirection: Axis.horizontal,
              child: _actions(item, episodes, compact: true),
            ),
            const SizedBox(height: 14),
            _metricsLine(item),
          ],
        ),
      );
    }
    return Padding(
      padding: const EdgeInsets.fromLTRB(
        48,
        AppSizes.titleBar + AppSpacing.x4,
        48,
        8,
      ),
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Semantics(
            label: title,
            image: true,
            child: _heroPoster(poster, title, width: 216, height: 300),
          ),
          const SizedBox(width: 38),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                eyebrow,
                const SizedBox(height: 10),
                ConstrainedBox(
                  constraints: const BoxConstraints(maxWidth: 900),
                  child: titleText,
                ),
                if (facts.isNotEmpty) ...[
                  const SizedBox(height: 11),
                  factsText,
                ],
                if (description.isNotEmpty) ...[
                  const SizedBox(height: 18),
                  ConstrainedBox(
                    constraints: const BoxConstraints(maxWidth: 820),
                    child: descriptionText,
                  ),
                ],
                const SizedBox(height: 28),
                Row(
                  children: [
                    SizedBox(width: 236, child: primary),
                    const SizedBox(width: 30),
                    Expanded(
                      child: SingleChildScrollView(
                        scrollDirection: Axis.horizontal,
                        child: _actions(item, episodes),
                      ),
                    ),
                  ],
                ),
                const SizedBox(height: 18),
                _metricsLine(item),
              ],
            ),
          ),
        ],
      ),
    );
  }

  Widget _heroPoster(
    String poster,
    String title, {
    required double width,
    required double height,
    bool compact = false,
  }) {
    final count = _episodes?.episodes.length ?? 0;
    return SizedBox(
      width: width,
      height: height,
      child: Stack(
        fit: StackFit.expand,
        children: [
          Container(
            decoration: BoxDecoration(
              border: Border.all(color: Film.hairlineStrong),
            ),
            clipBehavior: Clip.hardEdge,
            child: CoverImage(
              url: poster,
              seed: title,
              fit: BoxFit.cover,
              decodeWidth: compact ? 220 : 420,
            ),
          ),
          if (!compact) ...[
            const DecoratedBox(
              decoration: BoxDecoration(
                gradient: LinearGradient(
                  begin: Alignment.topCenter,
                  end: Alignment.bottomCenter,
                  colors: [Colors.transparent, Color(0xB3070809)],
                  stops: [0.55, 1],
                ),
              ),
            ),
            if (count > 0)
              Positioned(
                top: 10,
                right: 10,
                child: Container(
                  padding: const EdgeInsets.symmetric(
                    horizontal: 7,
                    vertical: 4,
                  ),
                  color: const Color(0x99070809),
                  child: Text(
                    '全 $count 集',
                    style: Film.body(
                      11,
                      weight: FontWeight.w600,
                      color: Film.silver,
                      height: 1.2,
                    ),
                  ),
                ),
              ),
            if (_score.isNotEmpty)
              Positioned(
                left: 16,
                bottom: 15,
                child: Row(
                  crossAxisAlignment: CrossAxisAlignment.end,
                  children: [
                    Text(
                      _score,
                      style: Film.display(
                        26,
                        color: Film.amber,
                        height: 1,
                        letterSpacing: -0.8,
                      ),
                    ),
                    Padding(
                      padding: const EdgeInsets.only(left: 5, bottom: 5),
                      child: Text(
                        '分',
                        style: TextStyle(
                          fontSize: 10,
                          color: Film.silverDim,
                        ),
                      ),
                    ),
                  ],
                ),
              ),
          ],
        ],
      ),
    );
  }

  Widget _metricsLine(Item item) {
    final rows = <(String, String)>[
      if (_extraInt(item, 'hot_score') > 0)
        ('热度', formatCountPrecise(_extraInt(item, 'hot_score'))),
      if (_extraInt(item, 'follow_count') > 0)
        ('追剧', formatCountPrecise(_extraInt(item, 'follow_count'))),
      if (_extraInt(item, 'play_count') > 0)
        ('播放', formatCountPrecise(_extraInt(item, 'play_count'))),
    ];
    if (rows.isEmpty) return const SizedBox.shrink();
    return Wrap(
      spacing: 22,
      runSpacing: 7,
      children: [
        for (final row in rows)
          Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              Text(
                row.$2,
                style: Film.body(
                  13,
                  weight: FontWeight.w700,
                  color: Film.silver,
                  height: 1.2,
                ),
              ),
              const SizedBox(width: 5),
              Text(
                row.$1,
                style: Film.body(
                  10.5,
                  weight: FontWeight.w500,
                  color: Film.silverFaint,
                  height: 1.2,
                ),
              ),
            ],
          ),
      ],
    );
  }

  Widget _padded(BuildContext context, {required Widget child}) {
    final wide = MediaQuery.sizeOf(context).width >= 900;
    final pad = wide ? 48.0 : 20.0;
    return Padding(
      padding: EdgeInsets.fromLTRB(pad, 0, pad, 0),
      child: Center(
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 1360),
          child: child,
        ),
      ),
    );
  }

  Widget _actions(
    Item item,
    List<Episode> episodes, {
    bool compact = false,
  }) {
    final gap = SizedBox(width: compact ? 14 : 20);
    return Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        AgentTarget(
          id: 'detail.favorite',
          label: _favorite ? '已收藏' : '收藏',
          child: FilmAction(
            compact: compact,
            icon: _favorite
                ? Icons.bookmark_added_rounded
                : Icons.bookmark_border_rounded,
            label: _favorite ? '已收藏' : '收藏',
            active: _favorite,
            onTap: _toggleFavorite,
          ),
        ),
        gap,
        AgentTarget(
          id: 'detail.like',
          label: _liked ? '已赞' : '点赞',
          child: FilmAction(
            compact: compact,
            icon: _liked ? Icons.favorite_rounded : Icons.favorite_border_rounded,
            label: _liked ? '已赞' : '点赞',
            active: _liked,
            onTap: _toggleLike,
          ),
        ),
        gap,
        AgentTarget(
          id: 'detail.follow',
          label: _reserved ? '已追更' : '追更',
          child: FilmAction(
            compact: compact,
            icon: _reserved
                ? Icons.notifications_active_rounded
                : Icons.notifications_none_rounded,
            label: _released
                ? (_reserved ? '已追更' : '追更')
                : (_reserved ? '已预约' : '预约'),
            active: _reserved,
            onTap: _toggleReservation,
          ),
        ),
        gap,
        AgentTarget(
          id: 'detail.share',
          label: '分享',
          child: FilmAction(
            compact: compact,
            icon: Icons.ios_share_rounded,
            label: '分享',
            onTap: _share,
          ),
        ),
        gap,
        AgentTarget(
          id: 'detail.download',
          label: '下载',
          child: FilmAction(
            compact: compact,
            icon: Icons.download_rounded,
            label: '下载',
            onTap: episodes.isEmpty
                ? null
                : () => showDownloadSheet(
                      context,
                      api: widget.api,
                      item: item,
                      episodes: episodes,
                      cover: widget.poster,
                    ),
          ),
        ),
      ],
    );
  }

  void _showAllEpisodes(
    BuildContext context,
    List<Episode> episodes, {
    String currentId = '',
  }) {
    showEpisodesDrawer(
      context,
      episodes: episodes,
      currentId: currentId.isNotEmpty ? currentId : episodes.first.id,
      watched: {
        for (final episode in episodes)
          if (_watched(episode)) episode.id,
      },
      onSelect: _play,
    );
  }

  Widget _episodesSection(BuildContext context, List<Episode> episodes) {
    final width = MediaQuery.sizeOf(context).width;
    final wide = width >= 900;
    final contentWidth = math.min(width - (wide ? 96 : 40), 1360);
    final columns = contentWidth >= 1400
        ? 20
        : contentWidth >= 1050
            ? 15
            : contentWidth >= 700
                ? 10
                : 5;
    if (_error != null && episodes.isEmpty) {
      return Padding(
        padding: const EdgeInsets.only(top: 28, bottom: 24),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            const FilmSectionTitle(title: '选集'),
            const SizedBox(height: 14),
            Text(
              '选集暂时不可用',
              style: Film.body(13.5, weight: FontWeight.w700, color: Film.amber),
            ),
            const SizedBox(height: 6),
            Text(
              _error.toString(),
              maxLines: 2,
              overflow: TextOverflow.ellipsis,
              style: Film.body(12, color: Film.silverFaint),
            ),
            const SizedBox(height: 8),
            TextButton(
              onPressed: _loadEpisodes,
              style: TextButton.styleFrom(
                foregroundColor: Film.amber,
                padding: EdgeInsets.zero,
                minimumSize: const Size(0, 32),
              ),
              child: const Text('重新载入'),
            ),
          ],
        ),
      );
    }
    if (_loading) {
      return Padding(
        padding: const EdgeInsets.only(top: 28, bottom: 24),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            const FilmSectionTitle(title: '选集'),
            const SizedBox(height: 14),
            Text(
              '正在载入选集…',
              style: Film.body(12.5, color: Film.silverFaint),
            ),
          ],
        ),
      );
    }
    if (episodes.isEmpty) {
      return Padding(
        padding: const EdgeInsets.only(top: 28, bottom: 24),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            const FilmSectionTitle(title: '选集'),
            const SizedBox(height: 14),
            Text(
              '暂无可播放剧集',
              style: Film.body(13, color: Film.silverDim),
            ),
          ],
        ),
      );
    }

    final remote = _remoteEpisode(episodes);
    var currentIndex = remote == null ? -1 : episodes.indexOf(remote);
    if (currentIndex < 0) {
      for (var i = 0; i < episodes.length; i++) {
        if ((_localPositions[episodes[i].id] ?? 0) > 5) currentIndex = i;
      }
    }
    final currentId = currentIndex >= 0 ? episodes[currentIndex].id : '';
    final pageSize = wide ? columns * 2 : columns * 4;
    final autoStart =
        currentIndex < 0 ? 0 : (currentIndex ~/ pageSize) * pageSize;
    final start = (_episodeWindowStart ?? autoStart)
        .clamp(0, math.max(0, episodes.length - 1))
        .toInt();
    final end = math.min(start + pageSize, episodes.length);
    final shown = episodes.sublist(start, end);
    final watchedCount = episodes.where(_watched).length;
    final currentOutside = currentIndex >= 0 &&
        (currentIndex < start || currentIndex >= end);

    return Padding(
      padding: const EdgeInsets.only(top: 30, bottom: 30),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          FilmSectionTitle(
            title: '选集',
            trailing: TextButton(
              onPressed: () => _showAllEpisodes(
                context,
                episodes,
                currentId: currentId,
              ),
              style: TextButton.styleFrom(
                foregroundColor: Film.amber,
                padding: const EdgeInsets.symmetric(horizontal: 6),
                minimumSize: const Size(0, 32),
                textStyle: const TextStyle(
                  fontSize: 12.5,
                  fontWeight: FontWeight.w600,
                  letterSpacing: 0.2,
                ),
              ),
              child: Text('全部 ${episodes.length} 集'),
            ),
          ),
          const SizedBox(height: 10),
          Row(
            children: [
              Text(
                '已看 $watchedCount / ${episodes.length} 集',
                style: Film.body(
                  11.5,
                  weight: FontWeight.w500,
                  color: Film.silverFaint,
                  height: 1.3,
                ),
              ),
              const Spacer(),
              _EpisodePageKey(
                icon: Icons.chevron_left_rounded,
                enabled: start > 0,
                onTap: () => setState(
                  () => _episodeWindowStart = math.max(0, start - pageSize),
                ),
              ),
              Padding(
                padding: const EdgeInsets.symmetric(horizontal: 10),
                child: Text(
                  '${start + 1}–$end',
                  style: Film.body(
                    11.5,
                    weight: FontWeight.w700,
                    color: Film.silverDim,
                    height: 1.3,
                  ),
                ),
              ),
              _EpisodePageKey(
                icon: Icons.chevron_right_rounded,
                enabled: end < episodes.length,
                onTap: () => setState(
                  () => _episodeWindowStart =
                      math.min(episodes.length - 1, end),
                ),
              ),
            ],
          ),
          if (currentOutside) ...[
            const SizedBox(height: 6),
            GestureDetector(
              onTap: () => setState(() => _episodeWindowStart = null),
              child: Text(
                '正在看第 ${episodes[currentIndex].index} 集 · 回到当前',
                style: Film.body(
                  11.5,
                  weight: FontWeight.w600,
                  color: Film.amber,
                  height: 1.3,
                ),
              ),
            ),
          ],
          const SizedBox(height: 11),
          GridView.builder(
            shrinkWrap: true,
            physics: const NeverScrollableScrollPhysics(),
            padding: EdgeInsets.zero,
            gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(
              crossAxisCount: columns,
              mainAxisSpacing: 6,
              crossAxisSpacing: 6,
              childAspectRatio: 1.55,
            ),
            itemCount: shown.length,
            itemBuilder: (context, index) {
              final episode = shown[index];
              final number =
                  episode.index > 0 ? episode.index : start + index + 1;
              return AgentTarget(
                id: 'detail.ep.${episode.id}',
                label: '第$number集',
                child: _EpisodeTile(
                  number: number,
                  current: episode.id == currentId,
                  watched: _watched(episode),
                  onTap: () => _play(episode),
                ),
              );
            },
          ),
        ],
      ),
    );
  }

  Widget _seriesBlock(BuildContext context) {
    // An empty answer means "this work has no collection", not an error. The
    // section disappears instead of leaving another placeholder on the page.
    if (_albumItems.isEmpty && !_albumLoading && !_albumFailed) {
      return const SizedBox.shrink();
    }
    final wide = MediaQuery.sizeOf(context).width >= 900;
    // Poster size, not a stretched grid cell: filling the row made two
    // seasons on a phone look like banners.
    final maxCardWidth = wide ? 132.0 : 96.0;
    return Padding(
      padding: const EdgeInsets.only(top: 4, bottom: 32),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          FilmSectionTitle(
            title: '系列',
            trailing: Text(
              _albumItems.isEmpty ? '' : '共 ${_albumItems.length} 季',
              style: Film.body(11.5, color: Film.silverFaint, height: 1.3),
            ),
          ),
          const SizedBox(height: 14),
          if (_albumLoading && _albumItems.isEmpty)
            SizedBox(
              height: 56,
              child: Row(
                children: [
                  for (var i = 0; i < 3; i++)
                    Padding(
                      padding: const EdgeInsets.only(right: 10),
                      child: Container(
                        width: 42,
                        height: 56,
                        color: Film.hairline,
                      ),
                    ),
                  Text(
                    '正在载入系列…',
                    style: Film.body(12.5, color: Film.silverFaint),
                  ),
                ],
              ),
            )
          else if (_albumFailed && _albumItems.isEmpty)
            Row(
              children: [
                Text(
                  '系列暂时不可用',
                  style: Film.body(12.5, color: Film.silverFaint),
                ),
                const SizedBox(width: 10),
                TextButton(
                  onPressed: _loadAlbum,
                  style: TextButton.styleFrom(
                    foregroundColor: Film.amber,
                    padding: EdgeInsets.zero,
                    minimumSize: const Size(0, 30),
                  ),
                  child: const Text('重试'),
                ),
              ],
            )
          else
            // Every season stays on the page instead of hiding behind a
            // horizontal scroll: a long collection in a rail looked truncated
            // and the later seasons were never discovered. The grid wraps and
            // the page itself scrolls.
            LayoutBuilder(
              builder: (context, constraints) {
                const gap = 14.0;
                final available = constraints.maxWidth;
                if (available <= 0) return const SizedBox.shrink();
                var columns = ((available + gap) / (maxCardWidth + gap))
                    .floor()
                    .clamp(2, 8);
                if (columns > _albumItems.length) {
                  columns = _albumItems.length;
                }
                if (columns < 2) columns = 2;
                final stretched =
                    (available - gap * (columns - 1)) / columns;
                final cardWidth =
                    stretched > maxCardWidth ? maxCardWidth : stretched;
                return Wrap(
                  spacing: gap,
                  runSpacing: 18,
                  children: [
                    for (final item in _albumItems)
                      SizedBox(
                        width: cardWidth,
                        child: FilmPosterFrame(
                          cover: item.cover,
                          title: item.title,
                          titleLines: 2,
                          selected: item.id == widget.item.id,
                          meta: _seriesMeta(
                            item,
                            item.id == widget.item.id,
                          ),
                          onTap: item.id == widget.item.id
                              ? null
                              : () => Navigator.of(context).push(
                                    instantRoute(
                                      (_) => OpaquePage(
                                        transparent: true,
                                        child: DetailContent(
                                          item: item,
                                          api: widget.api,
                                        ),
                                      ),
                                      name: detailRouteName,
                                    ),
                                  ),
                        ),
                      ),
                  ],
                );
              },
            ),
        ],
      ),
    );
  }

  String _seriesMeta(Item item, bool current) {
    if (current) return '正在看';
    if (_reservedAlbum.contains(item.id)) return '已预约';
    final season = item.extra['season'];
    if (season is num && season > 0) return '第 $season 季';
    if (item.episodeCount > 0) return '全 ${item.episodeCount} 集';
    return '系列';
  }

  Widget _commentsBlock(BuildContext context) {
    final labels = AppScope.controllerOf(context).uiManifest?.labels ??
        const <String, String>{};
    final wide = MediaQuery.sizeOf(context).width >= 900;
    final shown = _comments.take(wide ? 6 : 4).toList(growable: false);
    final hasMore = _comments.length < _commentCount ||
        _commentNext.isNotEmpty ||
        _commentsLoadingMore;
    return Padding(
      padding: const EdgeInsets.only(top: 2, bottom: 8),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          FilmSectionTitle(
            title: labels['detail.tab.reviews'] ?? '剧评',
            trailing: TextButton(
              onPressed: _openComments,
              style: TextButton.styleFrom(
                foregroundColor: Film.amber,
                padding: const EdgeInsets.symmetric(horizontal: 6),
                minimumSize: const Size(0, 32),
                textStyle: const TextStyle(
                  fontSize: 12.5,
                  fontWeight: FontWeight.w600,
                  letterSpacing: 0.2,
                ),
              ),
              child: Text(
                _commentCount > 0 ? '全部 $_commentCount 条' : '写剧评',
              ),
            ),
          ),
          const SizedBox(height: 12),
          if ((_commentsLoading || _loading) && shown.isEmpty)
            Column(
              children: [
                for (var i = 0; i < 3; i++)
                  Padding(
                    padding: const EdgeInsets.only(bottom: 12),
                    child: Container(
                      height: 52,
                      decoration: BoxDecoration(
                        color: Colors.white.withValues(alpha: 0.025),
                        border: Border.all(color: Film.hairline),
                      ),
                    ),
                  ),
              ],
            )
          else if (_error != null && _episodes == null)
            _commentsState(
              text: '选集载入失败，剧评暂时无法读取',
              action: '重试选集',
              onTap: _loadEpisodes,
            )
          else if (_commentsAuthRequired && shown.isEmpty)
            _commentsState(
              text: '登录后可以查看这部剧的剧评',
              action: '登录',
              onTap: () async {
                final ok = await showLoginSheet(context, api: widget.api);
                if (ok && mounted) {
                  setState(() {
                    _commentsLoaded = false;
                    _commentsError = null;
                    _commentsAuthRequired = false;
                  });
                  unawaited(_loadComments());
                }
              },
            )
          else if (_commentsError != null && shown.isEmpty)
            _commentsState(
              text: '剧评暂时不可用：${_commentsError!}',
              action: '重新载入',
              onTap: () {
                setState(() {
                  _commentsLoaded = false;
                  _commentsError = null;
                });
                unawaited(_loadComments());
              },
            )
          else if (shown.isEmpty)
            Row(
              children: [
                Text(
                  '还没有剧评。',
                  style: Film.body(13, color: Film.silverFaint),
                ),
                const SizedBox(width: 10),
                TextButton(
                  onPressed: _openComments,
                  style: TextButton.styleFrom(
                    foregroundColor: Film.amber,
                    padding: EdgeInsets.zero,
                    minimumSize: const Size(0, 30),
                  ),
                  child: const Text('写第一条'),
                ),
              ],
            )
          else ...[
            for (final comment in shown) _commentRow(comment),
            if (hasMore)
              Align(
                alignment: Alignment.centerLeft,
                child: TextButton(
                  onPressed: _openComments,
                  style: TextButton.styleFrom(
                    foregroundColor: Film.amber,
                    padding: const EdgeInsets.symmetric(vertical: 6),
                    minimumSize: const Size(0, 34),
                  ),
                  child: Text(
                    '查看全部 $_commentCount 条剧评',
                    style: Film.body(
                      12.5,
                      weight: FontWeight.w600,
                      color: Film.amber,
                      height: 1.3,
                    ),
                  ),
                ),
              ),
          ],
        ],
      ),
    );
  }

  Widget _commentsState({
    required String text,
    required String action,
    required VoidCallback onTap,
  }) {
    return Row(
      children: [
        Expanded(
          child: Text(
            text,
            maxLines: 2,
            overflow: TextOverflow.ellipsis,
            style: Film.body(12.5, color: Film.silverFaint),
          ),
        ),
        const SizedBox(width: 10),
        TextButton(
          onPressed: onTap,
          style: TextButton.styleFrom(
            foregroundColor: Film.amber,
            padding: const EdgeInsets.symmetric(horizontal: 8),
            minimumSize: const Size(0, 32),
          ),
          child: Text(action),
        ),
      ],
    );
  }

  Widget _commentRow(Comment comment) {
    final name = comment.userName.isEmpty ? '匿名观众' : comment.userName;
    final initial = name.isEmpty ? '匿' : name.substring(0, 1);
    final time = _commentTime(comment.createdAt);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Row(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Container(
              width: 38,
              height: 38,
              alignment: Alignment.center,
              decoration: BoxDecoration(
                border: Border.all(color: Film.hairlineStrong),
                color: Colors.white.withValues(alpha: 0.03),
              ),
              child: Text(
                initial,
                style: Film.body(
                  15,
                  weight: FontWeight.w800,
                  color: Film.amber,
                  height: 1.2,
                ),
              ),
            ),
            const SizedBox(width: 13),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Row(
                    children: [
                      Flexible(
                        child: Text(
                          name,
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: Film.body(
                            12.5,
                            weight: FontWeight.w700,
                            color: Film.silver,
                            height: 1.3,
                          ),
                        ),
                      ),
                      if (time.isNotEmpty) ...[
                        const SizedBox(width: 9),
                        Text(
                          time,
                          style: Film.body(
                            10.5,
                            color: Film.silverFaint,
                            height: 1.3,
                          ),
                        ),
                      ],
                    ],
                  ),
                  const SizedBox(height: 5),
                  Text(
                    renderEmoji(comment.text),
                    maxLines: 5,
                    overflow: TextOverflow.ellipsis,
                    style: Film.body(
                      13.5,
                      weight: FontWeight.w400,
                      color: Film.silver,
                      height: 1.72,
                    ),
                  ),
                ],
              ),
            ),
            if (comment.likeCount > 0) ...[
              const SizedBox(width: 14),
              Padding(
                padding: const EdgeInsets.only(top: 2),
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Icon(
                      Icons.favorite_border_rounded,
                      size: 13,
                      color: Film.silverFaint,
                    ),
                    const SizedBox(width: 3),
                    Text(
                      formatCount(comment.likeCount),
                      style: Film.body(
                        10.5,
                        color: Film.silverFaint,
                        height: 1.2,
                      ),
                    ),
                  ],
                ),
              ),
            ],
          ],
        ),
        const SizedBox(height: 15),
        const CueLine(endSquare: false),
        const SizedBox(height: 15),
      ],
    );
  }

  String _commentTime(int ts) {
    if (ts <= 0) return '';
    final date = DateTime.fromMillisecondsSinceEpoch(ts * 1000);
    return '${date.month}月${date.day}日';
  }

  Widget _relatedBlock(BuildContext context) {
    final wide = MediaQuery.sizeOf(context).width >= 900;
    return Padding(
      padding: const EdgeInsets.only(top: 8, bottom: 24),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          FilmSectionTitle(
            title: '相关推荐',
            trailing: Text(
              '${_related.length} 部',
              style: Film.body(11.5, color: Film.silverFaint, height: 1.3),
            ),
          ),
          const SizedBox(height: 16),
          LayoutBuilder(
            builder: (context, constraints) {
              final columns = wide ? 6 : 3;
              final width =
                  (constraints.maxWidth - 12 * (columns - 1)) / columns;
              return Wrap(
                spacing: 12,
                runSpacing: 20,
                children: [
                  for (final item in _related.take(12))
                    SizedBox(
                      width: width,
                      child: FilmPosterFrame(
                        cover: item.cover,
                        title: item.title,
                        meta: item.episodeCount > 0
                            ? '全 ${item.episodeCount} 集'
                            : '相关',
                        onTap: () => Navigator.of(context).push(
                          instantRoute(
                            (_) => OpaquePage(
                              transparent: true,
                              child: DetailContent(
                                item: item,
                                api: widget.api,
                              ),
                            ),
                            name: detailRouteName,
                          ),
                        ),
                      ),
                    ),
                ],
              );
            },
          ),
        ],
      ),
    );
  }

  int _extraInt(Item item, String key) =>
      item.extra[key] is num ? (item.extra[key] as num).toInt() : 0;
}

class _EpisodeTile extends StatefulWidget {
  const _EpisodeTile({
    required this.number,
    required this.current,
    required this.watched,
    required this.onTap,
  });

  final int number;
  final bool current;
  final bool watched;
  final VoidCallback onTap;

  @override
  State<_EpisodeTile> createState() => _EpisodeTileState();
}

class _EpisodeTileState extends State<_EpisodeTile> {
  bool _hover = false;

  @override
  Widget build(BuildContext context) {
    final active = widget.current;
    final seen = widget.watched;
    final fg =
        active ? Film.ink : (seen || _hover ? Film.amber : Film.silverDim);
    return MouseRegion(
      cursor: SystemMouseCursors.click,
      onEnter: (_) => setState(() => _hover = true),
      onExit: (_) => setState(() => _hover = false),
      child: GestureDetector(
        onTap: widget.onTap,
        child: AnimatedContainer(
          duration: const Duration(milliseconds: 120),
          alignment: Alignment.center,
          decoration: BoxDecoration(
            color: active
                ? Film.silver
                : (_hover ? Colors.white.withValues(alpha: 0.05) : null),
            border: Border.all(
              color: active
                  ? Film.silver
                  : (seen ? Film.amber.withValues(alpha: 0.55) : Film.hairline),
            ),
          ),
          child: Text(
            '${widget.number}',
            style: Film.body(
              13.5,
              weight: active || seen ? FontWeight.w700 : FontWeight.w500,
              color: fg,
            ),
          ),
        ),
      ),
    );
  }
}

class _EpisodePageKey extends StatefulWidget {
  const _EpisodePageKey({
    required this.icon,
    required this.enabled,
    required this.onTap,
  });

  final IconData icon;
  final bool enabled;
  final VoidCallback onTap;

  @override
  State<_EpisodePageKey> createState() => _EpisodePageKeyState();
}

class _EpisodePageKeyState extends State<_EpisodePageKey> {
  bool _hover = false;

  @override
  Widget build(BuildContext context) {
    final enabled = widget.enabled;
    return MouseRegion(
      cursor: enabled ? SystemMouseCursors.click : SystemMouseCursors.basic,
      onEnter: (_) => setState(() => _hover = enabled),
      onExit: (_) => setState(() => _hover = false),
      child: GestureDetector(
        onTap: enabled ? widget.onTap : null,
        child: AnimatedContainer(
          duration: const Duration(milliseconds: 120),
          width: 30,
          height: 30,
          alignment: Alignment.center,
          decoration: BoxDecoration(
            color: _hover ? Colors.white.withValues(alpha: 0.06) : null,
            border: Border.all(
              color: enabled ? Film.hairlineStrong : Film.hairline,
            ),
          ),
          child: Icon(
            widget.icon,
            size: 18,
            color: enabled ? Film.silverDim : Film.silverFaint,
          ),
        ),
      ),
    );
  }
}

/// Detail commands: play a specific episode and toggle the account actions.
/// The state methods are the same ones the buttons call, so a probe action and
/// a tap produce identical side effects; the probe only skips hit testing.
class _DetailAgentProbe implements AgentProbe {
  _DetailAgentProbe(this.state);

  final _DetailContentState state;

  @override
  String get pageType => 'detail';

  @override
  List<String> get actions => const [
        'play',
        'favorite',
        'like',
        'follow',
        'comments',
        'back',
      ];

  @override
  Map<String, Object?> describe() => {
        'itemId': state.widget.item.id,
        'title': state.widget.item.title,
        'episodes': state._episodes?.episodes.length ?? 0,
        'episodeId': state._remoteVid,
        'episodeIndex': state._remoteIndex,
        'playing': state._playing,
        'favorite': state._favorite,
        'liked': state._liked,
        'reserved': state._reserved,
        'likes': state._likeCount,
        'comments': state._commentCount,
        'loaded': !state._loading,
      };

  @override
  Future<Object?> invoke(String action, Map<String, Object?> args) async {
    final episodes = state._episodes?.episodes ?? const <Episode>[];
    switch (action) {
      case 'play':
        final episode = _episode(episodes, args);
        if (episode == null) {
          throw const AgentProbeError('没有可播放的选集（详情可能还在加载）');
        }
        // Opening the player awaits its route until the viewer closes it.
        // The probe returns as soon as the route is pushed; the step report
        // still captures the push and first frame.
        unawaited(state._play(episode));
        return {'episodeId': episode.id, 'index': episode.index};
      case 'favorite':
        unawaited(state._toggleFavorite());
        return {'dispatched': 'favorite', 'was': state._favorite};
      case 'like':
        unawaited(state._toggleLike());
        return {'dispatched': 'like', 'was': state._liked};
      case 'follow':
        unawaited(state._toggleReservation());
        return {'dispatched': 'follow', 'was': state._reserved};
      case 'comments':
        unawaited(state._openComments());
        return {'dispatched': 'comments'};
      case 'back':
        final popped = await Navigator.of(state.context).maybePop();
        return {'popped': popped};
      default:
        throw AgentProbeError('详情页不支持 $action');
    }
  }

  Episode? _episode(List<Episode> episodes, Map<String, Object?> args) {
    final id = args['episodeId']?.toString() ?? args['id']?.toString() ?? '';
    if (id.isNotEmpty) {
      for (final episode in episodes) {
        if (episode.id == id) return episode;
      }
      return null;
    }
    final rawIndex = args['index'] ?? args['episode'];
    if (rawIndex != null) {
      final index = rawIndex is num
          ? rawIndex.toInt()
          : int.tryParse(rawIndex.toString()) ?? 0;
      for (final episode in episodes) {
        if (episode.index == index) return episode;
      }
      if (index > 0 && index <= episodes.length) return episodes[index - 1];
    }
    return state._remoteEpisode(episodes) ??
        (episodes.isEmpty ? null : episodes.first);
  }
}

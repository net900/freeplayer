import 'dart:async';
import 'dart:io';

import 'package:flutter/material.dart';

import '../../app/app_scope.dart';
import '../../l10n/strings.dart';
import '../agent_bridge/agent_probe.dart';
import '../downloads/download_manager.dart';
import '../gateway/gateway_errors.dart';
import '../gateway/source_api.dart';
import '../library/local_library.dart';
import '../logging/app_log.dart';
import '../local/local_media.dart';
import '../platform/platform.dart';
import '../sp/models.dart';
import '../storage/paths.dart';
import '../sp/quality.dart';
import '../sp/page_types.dart';
import '../theme/app_theme.dart';
import '../theme/tokens.dart';
import '../widgets/cover_image.dart';
import '../widgets/fade_in.dart';
import '../widgets/film.dart';
import 'common.dart';
import 'likes_view.dart';
import 'loading.dart';
import 'login_sheet.dart';
import 'navigation.dart';
import 'page_title.dart';
import 'poster_card.dart';
import 'player_page.dart';
import 'resume.dart';
import 'route.dart';

class LibraryPage extends StatefulWidget {
  const LibraryPage({
    super.key,
    required this.type,
    this.showHeader = true,
  });

  final String type;

  /// The mobile 我的 page supplies its own tab headers.
  final bool showHeader;

  @override
  State<LibraryPage> createState() => _LibraryPageState();
}

class _LibraryPageState extends State<LibraryPage> {
  // Local records paint immediately; the account shelf merges in the
  // background. The old single future waited for up to ten cloud pages before
  // showing anything, which is what made 历史记录 feel slow.
  List<LibraryRecord>? _recordItems;
  Object? _recordsError;
  bool _recordsLoading = false;
  int _recordToken = 0;
  Future<ItemPage>? _remote;
  bool _didInit = false;
  int _historyFilter = 0; // 0 全部, 1 未看完, 2 已看完
  int _savedTab = 0; // 收藏页: 0 收藏, 1 点赞
  bool _likesSelecting = false;
  final GlobalKey<LikesViewState> _likesKey = GlobalKey<LikesViewState>();
  int _likesReload = 0;
  bool _selectingRecords = false;
  final Set<String> _selectedRecords = {};
  bool _selectingRemote = false;
  final Set<String> _selectedRemote = {};
  List<Item> _lastRemoteItems = const [];
  List<LibraryRecord> _lastRecords = const [];
  int _followTab = 0; // 0 追更, 1 预约待上线, 2 预约已上线
  final Map<int, Future<ItemPage>?> _reservationPages = {};
  String? _openingRecordKey;
  late final _LibraryAgentProbe _agentProbe = _LibraryAgentProbe(this);

  @override
  void initState() {
    super.initState();
    AgentProbes.push(_agentProbe);
  }

  @override
  void dispose() {
    AgentProbes.remove(_agentProbe);
    super.dispose();
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    if (_didInit) return;
    _didInit = true;
    _startLoad();
  }

  void _reload() {
    setState(() {
      _likesReload++;
      _startLoad();
    });
  }

  /// Probe entry point: the tab fields differ per library type.
  void _agentSetTab(int index) {
    if (!mounted) return;
    switch (widget.type) {
      case PageTypes.libraryHistory:
        if (index < 0 || index > 2) return;
        setState(() => _historyFilter = index);
      case PageTypes.libraryFavorites:
        if (index < 0 || index > 1) return;
        setState(() {
          _savedTab = index;
          _selectingRecords = false;
          _selectedRecords.clear();
        });
        _reload();
      case PageTypes.libraryFollow:
      case PageTypes.libraryReservations:
        if (index < 0 || index > 2) return;
        setState(() {
          _followTab = index;
          _selectingRemote = false;
          _selectedRemote.clear();
        });
        if (index > 0) _loadReservationState(index == 2);
    }
  }

  /// 点赞 has its own selection inside LikesView.
  bool get _supportsRecordSelection =>
      (widget.type == PageTypes.libraryHistory ||
          (widget.type == PageTypes.libraryFavorites && _savedTab == 0));

  Future<void> _deleteSelectedRecords() async {
    final keys = {..._selectedRecords};
    if (keys.isEmpty) return;
    final library = AppScope.of(context).library;
    final api = AppScope.of(context).controller.sourceApi;
    if (widget.type == PageTypes.libraryHistory) {
      await library.removeHistory(keys);
    } else {
      await library.removeFavorites(keys);
      if (api != null) {
        for (final record in _lastRecords) {
          if (!keys.contains(record.seriesKey) || record.itemId.isEmpty) {
            continue;
          }
          try {
            await api.setFavorite(record.itemId, false);
          } on Object {
            // Local removal already succeeded; the shelf syncs next time.
          }
        }
      }
    }
    if (!mounted) return;
    setState(() {
      _selectingRecords = false;
      _selectedRecords.clear();
    });
    _reload();
  }

  void _startLoad() {
    // 下载 is driven by DownloadManager; nothing to prefetch here.
    if (widget.type == PageTypes.libraryDownloads) return;
    if ((widget.type == PageTypes.libraryFavorites && _savedTab == 1) ||
        widget.type == PageTypes.libraryLikes) {
      // LikesView owns its paging; nothing to prefetch here.
      _recordToken++;
      _recordItems = null;
      _recordsError = null;
      _recordsLoading = false;
      _remote = null;
    } else if (_isRemoteList) {
      _recordToken++;
      _recordItems = null;
      _recordsError = null;
      _recordsLoading = false;
      final api = AppScope.of(context).controller.sourceApi;
      _remote = _remotePage(api);
    } else {
      _startRecordsLoad();
    }
  }

  bool get _isRemoteList =>
      widget.type == PageTypes.libraryFollow ||
      widget.type == PageTypes.libraryReservations;

  Future<ItemPage>? _remotePage(SourceApi? api) {
    if (api == null) return null;
    switch (widget.type) {
      case PageTypes.libraryFollow:
        return _fetchAll((cursor) => api.follows(cursor: cursor, limit: 50));
      case PageTypes.libraryReservations:
        return api.reservations(limit: 50);
      case PageTypes.libraryLikes:
        return _fetchAll((cursor) => api.likes(cursor: cursor, limit: 50));
    }
    return null;
  }

  Future<void> _openRecord(LibraryRecord record) async {
    final api = AppScope.of(context).controller.sourceApi;
    if (api == null || record.itemId.isEmpty) return;
    await openDetail(
      context,
      api,
      Item(
        id: record.itemId,
        title: record.title,
        cover: record.cover,
        type: 'series',
        extra: {'vid': record.episodeId},
      ),
    );
  }

  Future<void> _deleteReservation(SourceApi api, Item item) async {
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('取消预约'),
        content: Text('不再等待《${item.title}》上线？'),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(dialogContext).pop(false),
            child: const Text(AppStrings.cancel),
          ),
          FilledButton(
            onPressed: () => Navigator.of(dialogContext).pop(true),
            child: const Text('取消预约'),
          ),
        ],
      ),
    );
    if (confirmed != true || !mounted) return;
    final reserveID = str(item.extra['reserve_id']);
    final online = item.extra['is_online'] == true;
    try {
      await api.deleteReservations(
        [reserveID.isEmpty ? item.id : reserveID],
        online: online,
      );
      if (!mounted) return;
      _reload();
    } on Object catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text(describeGatewayError(error))),
      );
    }
  }

  /// Pulls pages so client-side tabs see the whole list. [maxItems] stops a
  /// shelf that already returned a huge first page (the account history can
  /// answer with ~500 rows at once) instead of walking every cursor.
  Future<ItemPage> _fetchAll(
    Future<ItemPage> Function(String cursor) fetch, {
    int maxPages = 10,
    int maxItems = 0,
  }) async {
    final items = <Item>[];
    var cursor = '';
    for (var page = 0; page < maxPages; page++) {
      final result = await fetch(cursor);
      items.addAll(result.items);
      if (maxItems > 0 && items.length >= maxItems) break;
      if (result.next.isEmpty) break;
      cursor = result.next;
    }
    return ItemPage(items: items);
  }

  /// Shows the device shelf first, then merges the account shelf in the
  /// background. Waiting for the cloud before the first paint was the main
  /// reason 历史记录/收藏 took seconds to appear.
  void _startRecordsLoad() {
    final library = AppScope.of(context).library;
    final controller = AppScope.of(context).controller;
    final api = controller.sourceApi;
    final favorites = widget.type == PageTypes.libraryFavorites;
    final scope = controller.localMode || api == null ? 'local' : api.sourceId;
    final token = ++_recordToken;
    final started = DateTime.now();
    setState(() {
      _recordsLoading = true;
      _recordsError = null;
      _recordItems = null;
    });
    unawaited(() async {
      try {
        final hidden = favorites
            ? await library.hiddenFavorites()
            : await library.hiddenHistory();
        final local =
            (favorites ? await library.favorites() : await library.history())
                .where((record) => record.sourceId == scope)
                .where((record) => !hidden.contains(record.seriesKey))
                .toList(growable: false);
        if (!mounted || token != _recordToken) return;
        setState(() => _recordItems = local);
        AppLog.write(
          'library local ${widget.type} '
          '${DateTime.now().difference(started).inMilliseconds}ms '
          'n=${local.length}',
        );
        if (api == null) {
          if (mounted && token == _recordToken) {
            setState(() => _recordsLoading = false);
          }
          return;
        }
        await _mergeCloudRecords(
          local: local,
          hidden: hidden,
          favorites: favorites,
          api: api,
          token: token,
        );
      } on Object catch (error) {
        if (!mounted || token != _recordToken) return;
        setState(() {
          _recordsError = error;
          _recordsLoading = false;
        });
      }
    }());
  }

  Future<void> _mergeCloudRecords({
    required List<LibraryRecord> local,
    required Set<String> hidden,
    required bool favorites,
    required SourceApi api,
    required int token,
  }) async {
    final controller = AppScope.of(context).controller;
    final library = AppScope.of(context).library;
    // Favourites belong to the account when signed in. History still merges
    // device-only rows: the cloud list can lag or omit a title, and hiding the
    // local row made a watched record look deleted.
    final cloudOnly = favorites && !controller.localMode && controller.loggedIn;
    final cloudStarted = DateTime.now();
    try {
      // Always fresh: 历史/收藏/预约/点赞 must show what the user just
      // watched or saved, so the account shelf is never served from a cache.
      final page = favorites
          ? await api.favorites(cursor: '', limit: 50)
          // The account history can answer with ~500 rows in one page.
          // Walking ten cursors up front was pure startup latency.
          : await _fetchAll(
              (cursor) => api.history(cursor: cursor, limit: 50),
              maxPages: 10,
              maxItems: 500,
            );
      if (!mounted || token != _recordToken) return;
      final merged = <String, LibraryRecord>{};
      for (final item in page.items) {
        final key = '${api.sourceId}:${item.id}';
        if (hidden.contains(key)) continue;
        // Pages arrive newest-first; an overlapping row on a later page must
        // not replace the fresher copy.
        if (merged.containsKey(key)) continue;
        merged[key] = _remoteRecord(api.sourceId, item, null);
      }
      List<LibraryRecord> result;
      // The local shelf is always merged, even for signed-in favourites: a
      // record just favourited on this device must appear before the account
      // list catches up. `hidden*` already filters local removals.
      for (final record in local) {
        merged.putIfAbsent(record.seriesKey, () => record);
      }
      if (favorites) {
        result = merged.values.toList(growable: false);
      } else {
        // Only this device knows how far an episode really was played; the
        // upstream history duration is not a per-episode length.
        final positions = await library.episodeProgress();
        result = merged.values.map((record) {
          final local = positions['${record.seriesKey}|${record.episodeId}'];
          if (local != null) {
            return record.copyWith(
              positionSec: local.position,
              durationSec: local.duration,
              finished: local.position >= local.duration - 3,
            );
          }
          return record.copyWith(positionSec: 0, durationSec: 0);
        }).toList(growable: false);
      }
      if (!mounted || token != _recordToken) return;
      setState(() {
        _recordItems = result;
        _recordsLoading = false;
        _recordsError = null;
      });
      AppLog.write(
        'library cloud ${widget.type} '
        '${DateTime.now().difference(cloudStarted).inMilliseconds}ms '
        'n=${result.length}',
      );
    } on Object catch (error) {
      AppLog.write('library cloud merge: $error');
      if (!mounted || token != _recordToken) return;
      final empty = (_recordItems ?? const <LibraryRecord>[]).isEmpty;
      setState(() {
        _recordsLoading = false;
        // A failed cloud call must not erase a usable device shelf; only an
        // empty signed-in favourites page surfaces the error.
        if (cloudOnly && empty) _recordsError = error;
      });
    }
  }

  LibraryRecord _remoteRecord(String sourceId, Item item, LibraryRecord? base) {
    final extra = item.extra;
    final episodeId = str(extra['vid']);
    return LibraryRecord(
      seriesKey: '$sourceId:${item.id}',
      title: item.title,
      cover: item.cover,
      sourceId: sourceId,
      itemId: item.id,
      episodeId: episodeId,
      episodeIndex: intOr(extra['vid_index']),
      positionSec: intOr(extra['position_sec']),
      durationSec: intOr(extra['duration_sec']),
      updatedAt: base?.updatedAt ?? str(extra['updated_at']),
      episodeCount: intOr(extra['episode_count']) > 0
          ? intOr(extra['episode_count'])
          : item.episodeCount,
      finished: extra['finished'] == true,
      category: str(extra['category']),
    );
  }

  @override
  Widget build(BuildContext context) {
    final wide = MediaQuery.sizeOf(context).width >= 900;
    final pad = wide ? 48.0 : 20.0;
    final bottom = MediaQuery.paddingOf(context).bottom;
    return PageAmbienceBinding(
      cover: _ambience,
      seed: _title,
      child: Padding(
        padding: EdgeInsets.fromLTRB(pad, wide ? 26 : 16, pad, 0),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            if (widget.showHeader)
              Align(
                alignment: Alignment.centerRight,
                child: _pageActions,
              )
            else
              const SizedBox(height: 4),
            if (widget.type == PageTypes.libraryHistory) _historyTabs(),
            if (widget.type == PageTypes.libraryFavorites) _savedTabs(),
            if (widget.type == PageTypes.libraryFollow) _followTabs(),
            if (!widget.showHeader && widget.type == PageTypes.libraryDownloads)
              Align(
                alignment: Alignment.centerRight,
                child: _pageActions,
              ),
            if (_selectingRemote) _remoteBatchBar(),
            if (_selectingRecords)
              Padding(
                padding: const EdgeInsets.only(top: 4, bottom: 10),
                child: Row(
                  children: [
                    TextButton(
                      onPressed: () => setState(() {
                        final all =
                            _lastRecords.map((r) => r.seriesKey).toSet();
                        if (_selectedRecords.length == all.length) {
                          _selectedRecords.clear();
                        } else {
                          _selectedRecords
                            ..clear()
                            ..addAll(all);
                        }
                      }),
                      style: TextButton.styleFrom(
                        foregroundColor: Film.silverDim,
                        minimumSize: const Size(0, 30),
                      ),
                      child: Text(
                        _selectedRecords.length == _lastRecords.length
                            ? '取消全选'
                            : '全选',
                        style: const TextStyle(fontSize: 11),
                      ),
                    ),
                    const Spacer(),
                    TextButton.icon(
                      onPressed: _selectedRecords.isEmpty
                          ? null
                          : _deleteSelectedRecords,
                      style: TextButton.styleFrom(
                        foregroundColor: Film.oxide,
                        minimumSize: const Size(0, 30),
                      ),
                      icon: const Icon(Icons.delete_outline, size: 15),
                      label: Text(
                        '删除 ${_selectedRecords.length}',
                        style: const TextStyle(fontSize: 11),
                      ),
                    ),
                  ],
                ),
              ),
            Expanded(
              child: Padding(
                padding: EdgeInsets.only(bottom: bottom + 10),
                child: FadeIn(
                  key: ValueKey(_bodyPhase),
                  child: _body(context),
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }

  String get _bodyPhase =>
      '${widget.type}|$_historyFilter|$_savedTab|$_followTab|'
      '$_recordsLoading|${_recordsError != null}|${_remote == null}';

  Widget _historyTabs() {
    return Padding(
      padding: const EdgeInsets.only(bottom: 14),
      child: FilmTabs(
        labels: const ['全部', '未看完', '已看完'],
        selected: _historyFilter,
        onPick: (value) => setState(() => _historyFilter = value),
        dense: isMobilePlatform,
        agentPrefix: 'library.history.tab',
      ),
    );
  }

  Widget _savedTabs() {
    return Padding(
      padding: const EdgeInsets.only(bottom: 14),
      child: FilmTabs(
        labels: const ['收藏', '点赞'],
        selected: _savedTab,
        onPick: (value) {
          setState(() {
            _savedTab = value;
            _selectingRecords = false;
            _selectedRecords.clear();
          });
          _reload();
        },
        dense: isMobilePlatform,
        agentPrefix: 'library.favorites.tab',
      ),
    );
  }

  Widget _followTabs() {
    return Padding(
      padding: const EdgeInsets.only(bottom: 14),
      child: FilmTabs(
        labels: const ['追更', '待上线', '已上线'],
        selected: _followTab,
        onPick: (value) {
          setState(() {
            _followTab = value;
            _selectingRemote = false;
            _selectedRemote.clear();
          });
          if (value > 0) _loadReservationState(value == 2);
        },
        dense: isMobilePlatform,
        agentPrefix: 'library.follow.tab',
      ),
    );
  }

  Widget _remoteBatchBar() {
    final tokens = AppTokens.of(context);
    final items = _lastRemoteItems;
    final allSelected =
        items.isNotEmpty && _selectedRemote.length == items.length;
    return Padding(
      padding: const EdgeInsets.only(
        top: AppSpacing.x2,
        bottom: AppSpacing.x3,
      ),
      child: Row(
        children: [
          TextButton(
            onPressed: () => setState(() {
              if (allSelected) {
                _selectedRemote.clear();
              } else {
                _selectedRemote
                  ..clear()
                  ..addAll(items.map((item) => item.id));
              }
            }),
            child: Text(allSelected ? '取消全选' : '全选'),
          ),
          const Spacer(),
          FilledButton.icon(
            onPressed: _selectedRemote.isEmpty ? null : _deleteSelectedRemote,
            icon: const Icon(Icons.delete_outline, size: 16),
            label: Text('删除 ${_selectedRemote.length}'),
            style: FilledButton.styleFrom(
              backgroundColor: tokens.colors.danger,
            ),
          ),
        ],
      ),
    );
  }

  Future<void> _deleteSelectedRemote() async {
    final api = AppScope.of(context).controller.sourceApi;
    final ids = _selectedRemote.toList(growable: false);
    if (api == null || ids.isEmpty) return;
    try {
      if (widget.type == PageTypes.libraryFollow && _followTab == 0) {
        for (final id in ids) {
          await api.setFollow(id, false);
        }
      } else {
        final online =
            widget.type == PageTypes.libraryReservations || _followTab == 2;
        // The reservation delete takes the reservation id when the source
        // exposes one, otherwise the series id.
        final targets = <String>[
          for (final item in _lastRemoteItems)
            if (ids.contains(item.id))
              str(item.extra['reserve_id']).isEmpty
                  ? item.id
                  : str(item.extra['reserve_id']),
        ];
        await api.deleteReservations(
          targets.isEmpty ? ids : targets,
          online: online,
        );
      }
      if (!mounted) return;
      setState(() {
        _selectedRemote.clear();
        _selectingRemote = false;
        if (_reservationPages.isNotEmpty) _reservationPages.clear();
      });
      _remote = _remotePage(api);
    } on Object catch (error) {
      if (!mounted) return;
      _snack(describeGatewayError(error));
    }
  }

  Future<void> _unfollow(SourceApi api, Item item) async {
    try {
      await api.setFollow(item.id, false);
      if (!mounted) return;
      setState(() => _remote = _remotePage(api));
    } on Object catch (error) {
      if (mounted) _snack(describeGatewayError(error));
    }
  }

  Widget get _pageActions => Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          if (_supportsRecordSelection)
            IconButton(
              tooltip: _selectingRecords ? '取消' : '批量管理',
              onPressed: () => setState(() {
                _selectingRecords = !_selectingRecords;
                _selectedRecords.clear();
              }),
              padding: EdgeInsets.zero,
              color: Film.silverDim,
              visualDensity: VisualDensity.compact,
              constraints: const BoxConstraints.tightFor(width: 32, height: 32),
              icon: Icon(
                _selectingRecords ? Icons.close : Icons.checklist,
                size: 18,
              ),
            ),
          if (widget.type == PageTypes.libraryFavorites && _savedTab == 1)
            TextButton(
              onPressed: () => _likesKey.currentState?.toggleSelecting(),
              style: TextButton.styleFrom(
                foregroundColor: Film.amber,
                minimumSize: const Size(0, 30),
              ),
              child: Text(
                _likesSelecting ? '取消' : '批量',
                style: const TextStyle(fontSize: 10, letterSpacing: 0.6),
              ),
            ),
          if (widget.type == PageTypes.libraryFollow ||
              widget.type == PageTypes.libraryReservations)
            TextButton(
              onPressed: () => setState(() {
                _selectingRemote = !_selectingRemote;
                _selectedRemote.clear();
              }),
              style: TextButton.styleFrom(
                foregroundColor: Film.amber,
                minimumSize: const Size(0, 30),
              ),
              child: Text(
                _selectingRemote ? '取消' : '批量',
                style: const TextStyle(fontSize: 10, letterSpacing: 0.6),
              ),
            ),
          if (widget.type == PageTypes.libraryDownloads)
            IconButton(
              tooltip: '打开下载目录',
              onPressed: _openDownloadsFolder,
              padding: EdgeInsets.zero,
              color: Film.silverDim,
              visualDensity: VisualDensity.compact,
              constraints: const BoxConstraints.tightFor(width: 32, height: 32),
              icon: const Icon(Icons.folder_open, size: 18),
            ),
          if (widget.type == PageTypes.libraryDownloads)
            TextButton(
              onPressed: _clearDownloads,
              style: TextButton.styleFrom(
                foregroundColor: Film.oxide,
                minimumSize: const Size(0, 30),
              ),
              child: const Text(
                '清空',
                style: TextStyle(fontSize: 10, letterSpacing: 0.6),
              ),
            ),
          IconButton(
            tooltip: AppStrings.reload,
            onPressed: _reload,
            padding: EdgeInsets.zero,
            color: Film.silverDim,
            visualDensity: VisualDensity.compact,
            constraints: const BoxConstraints.tightFor(width: 32, height: 36),
            icon: const Icon(Icons.refresh, size: 18),
          ),
        ],
      );

  String get _title {
    switch (widget.type) {
      case PageTypes.libraryHistory:
        return AppStrings.navHistory;
      case PageTypes.libraryFavorites:
        return AppStrings.navFavorites;
      case PageTypes.libraryFollow:
        return AppStrings.navFollow;
      case PageTypes.libraryReservations:
        return AppStrings.navReservations;
      case PageTypes.libraryLikes:
        return AppStrings.navLikes;
      case PageTypes.libraryDownloads:
        return AppStrings.navDownloads;
      default:
        return AppStrings.navLibrary;
    }
  }

  /// The newest poster lights the page. Only the first non-empty cover is
  /// decoded and blurred by the shell; the list itself stays untouched.
  String get _ambience {
    for (final record in _recordItems ?? const <LibraryRecord>[]) {
      if (record.cover.isNotEmpty) return record.cover;
    }
    for (final record in _lastRecords) {
      if (record.cover.isNotEmpty) return record.cover;
    }
    for (final item in _lastRemoteItems) {
      if (item.cover.isNotEmpty) return item.cover;
    }
    return '';
  }

  Widget _body(BuildContext context) {
    if (widget.type == PageTypes.libraryFollow && _followTab > 0) {
      return _reservationBody(context, online: _followTab == 2);
    }
    if (widget.type == PageTypes.libraryLikes ||
        (widget.type == PageTypes.libraryFavorites && _savedTab == 1)) {
      return _likesBody(context);
    }
    if (_isRemoteList) {
      return _remoteBody(context);
    }
    if (widget.type == PageTypes.libraryDownloads) {
      return _downloadsBody(context);
    }
    return _recordsBody(context);
  }

  Widget _likesBody(BuildContext context) {
    final api = AppScope.of(context).controller.sourceApi;
    if (api == null) {
      return const StatePanel(
        icon: Icons.thumb_up_outlined,
        title: '点赞需要连接内容源',
      );
    }
    return KeyedSubtree(
      key: ValueKey('likes-$_likesReload-${widget.type}-$_savedTab'),
      child: LikesView(
        key: _likesKey,
        api: api,
        onOpenDetail: (item) => openDetail(context, api, item),
        onPlayEpisode: (item) => _playEpisode(context, api, item),
        onSelectingChanged: (value) => setState(() => _likesSelecting = value),
      ),
    );
  }

  Widget _remoteBody(BuildContext context) {
    final future = _remote;
    final icon = _remoteIcon;
    if (future == null) {
      return StatePanel(icon: icon, title: '${_remoteLabel}需要登录');
    }
    final api = AppScope.of(context).controller.sourceApi;
    return FutureBuilder<ItemPage>(
      future: future,
      builder: (context, snapshot) {
        if (snapshot.connectionState != ConnectionState.done) {
          return const LoadingView(skeleton: SkeletonList());
        }
        final error = snapshot.error;
        if (error is SpException && error.code == SpErrorCode.unauthorized) {
          return StatePanel(
            icon: icon,
            title: '${_remoteLabel}需要登录',
            body: '登录账号后，这里显示你的${_remoteLabel}记录。',
            action: FilledButton(
              onPressed: () async {
                if (api == null) return;
                final ok = await showLoginSheet(context, api: api);
                if (ok && mounted) _reload();
              },
              child: const Text('登录'),
            ),
          );
        }
        if (snapshot.hasError) {
          return StatePanel(
            icon: Icons.error_outline,
            title: AppStrings.errorTitle,
            body: describeGatewayError(snapshot.error!),
            action: OutlinedButton(
              onPressed: _reload,
              child: const Text(AppStrings.retry),
            ),
          );
        }
        final page = snapshot.data;
        if (page == null || page.items.isEmpty) {
          return StatePanel(icon: icon, title: '还没有$_remoteLabel记录');
        }
        final items = page.items;
        if (items.isEmpty) {
          return StatePanel(icon: icon, title: '还没有$_remoteLabel记录');
        }
        if (widget.type == PageTypes.libraryReservations) {
          _lastRemoteItems = page.items;
          return ItemGrid(
            children: [
              for (final item in page.items)
                Stack(
                  children: [
                    PosterCard(
                      item: item,
                      onTap: api == null
                          ? null
                          : _selectingRemote
                              ? () => setState(() {
                                    if (!_selectedRemote.remove(item.id)) {
                                      _selectedRemote.add(item.id);
                                    }
                                  })
                              : () => openDetail(context, api, item),
                    ),
                    Positioned(
                      top: 4,
                      right: 4,
                      child: _selectingRemote
                          ? _SelectDot(
                              selected: _selectedRemote.contains(item.id),
                              onTap: () => setState(() {
                                if (!_selectedRemote.remove(item.id)) {
                                  _selectedRemote.add(item.id);
                                }
                              }),
                            )
                          : Material(
                              color: Colors.black54,
                              shape: const CircleBorder(),
                              child: IconButton(
                                tooltip: '取消预约',
                                iconSize: 16,
                                visualDensity: VisualDensity.compact,
                                color: Colors.white,
                                onPressed: api == null
                                    ? null
                                    : () => _deleteReservation(api, item),
                                icon: const Icon(Icons.close),
                              ),
                            ),
                    ),
                  ],
                ),
            ],
          );
        }
        _lastRemoteItems = items;
        return ListView.separated(
          padding: EdgeInsets.zero,
          itemCount: items.length,
          separatorBuilder: (_, __) => const SizedBox(height: AppSpacing.x2),
          itemBuilder: (context, index) {
            final item = items[index];
            final latest = intOr(item.extra['vid_index']);
            final count = intOr(item.extra['episode_count']);
            final upToDate = item.extra['up_to_date'] == true;
            return _ScheduleRow(
              item: item,
              leading: latest > 0 ? '$latest' : '—',
              leadingCaption: '最新',
              meta: count > 0 ? '共 $count 集' : '追更中',
              status: upToDate ? null : '有更新',
              statusColor: Film.amber,
              selecting: _selectingRemote,
              selected: _selectedRemote.contains(item.id),
              onTap: _selectingRemote
                  ? () => setState(() {
                        if (!_selectedRemote.remove(item.id)) {
                          _selectedRemote.add(item.id);
                        }
                      })
                  : api == null
                      ? null
                      : () => openDetail(context, api, item),
              onAction: api == null || _selectingRemote
                  ? null
                  : () => _unfollow(api, item),
              actionIcon: Icons.bookmark_remove_outlined,
              actionTooltip: '取消追更',
            );
          },
        );
      },
    );
  }

  /// A like row is one episode: start exactly that vid, with the series rail.
  Future<void> _playEpisode(
      BuildContext context, SourceApi api, Item item) async {
    final vid = str(item.extra['vid']);
    if (vid.isEmpty) {
      openDetail(context, api, item);
      return;
    }
    try {
      final quality = AppScope.controllerOf(context).playbackQuality;
      final plan = await api.play(PlayRequest(
        itemId: item.id,
        episodeId: vid,
        quality: quality == Quality.auto ? 'auto' : quality,
      ));
      if (!mounted) return;
      var episodes = const <Episode>[];
      try {
        final page = await api.episodes(item.id);
        episodes = page.episodes;
      } on Object {
        // The single episode still plays without the rail.
      }
      if (!mounted) return;
      // History carries a featured video id, which is not necessarily an
      // episode id. Anchor on the episode list so "next" has a position.
      var episodeId = vid;
      if (episodes.isNotEmpty &&
          !episodes.any((episode) => episode.id == vid)) {
        episodeId = episodes.first.id;
      }
      final exit = await openFullPlayer(
        context,
        plan: plan,
        title: item.title,
        api: api,
        itemId: item.id,
        episodes: episodes,
        episodeId: episodeId,
        cover: item.cover,
      );
      if (!mounted) return;
      if (exit?.wantsDetail == true) {
        try {
          final shown = await api.detail(exit!.itemId);
          if (mounted) {
            await openDetail(context, api, shown, poster: exit.cover);
          }
        } on Object {
          // The player is already closed; keep the list as it is.
        }
      }
      if (mounted) _reload();
    } on Object catch (error) {
      if (!mounted) return;
      _snack(describeGatewayError(error));
    }
  }

  void _loadReservationState(bool online) {
    final key = online ? 2 : 1;
    if (_reservationPages.containsKey(key)) return;
    final api = AppScope.of(context).controller.sourceApi;
    _reservationPages[key] = api?.reservations(limit: 50, online: online);
  }

  Future<void> _cancelReservation(
    SourceApi api,
    Item item,
    int key,
    bool online,
  ) async {
    await _deleteReservation(api, item);
    if (!mounted) return;
    setState(() => _reservationPages.remove(key));
    _loadReservationState(online);
    setState(() {});
  }

  Widget _reservationBody(BuildContext context, {required bool online}) {
    final key = online ? 2 : 1;
    _loadReservationState(online);
    final future = _reservationPages[key];
    final api = AppScope.of(context).controller.sourceApi;
    final label = online ? '已上线' : '待上线';
    return FutureBuilder<ItemPage>(
      future: future,
      builder: (context, snapshot) {
        if (snapshot.connectionState != ConnectionState.done) {
          return const LoadingView(skeleton: SkeletonList());
        }
        final error = snapshot.error;
        if (error is SpException && error.code == SpErrorCode.unauthorized) {
          return StatePanel(
            icon: Icons.event_available_outlined,
            title: '预约需要登录',
            action: FilledButton(
              onPressed: () async {
                if (api == null) return;
                final ok = await showLoginSheet(context, api: api);
                if (ok && mounted) {
                  setState(() => _reservationPages.remove(key));
                  _loadReservationState(online);
                  setState(() {});
                }
              },
              child: const Text('登录'),
            ),
          );
        }
        if (snapshot.hasError) {
          return StatePanel(
            icon: Icons.error_outline,
            title: AppStrings.errorTitle,
            body: describeGatewayError(snapshot.error!),
            action: OutlinedButton(
              onPressed: () {
                setState(() => _reservationPages.remove(key));
                _loadReservationState(online);
                setState(() {});
              },
              child: const Text(AppStrings.retry),
            ),
          );
        }
        final items = snapshot.data?.items ?? const <Item>[];
        if (items.isEmpty) {
          return StatePanel(
            icon: Icons.event_available_outlined,
            title: '没有$label的预约',
          );
        }
        _lastRemoteItems = items;
        return ListView.builder(
          padding: EdgeInsets.zero,
          itemCount: items.length,
          itemBuilder: (context, index) {
            final item = items[index];
            final publish = item.extra['publish_at'];
            var date = '待定';
            if (publish is num && publish > 0) {
              final at =
                  DateTime.fromMillisecondsSinceEpoch(publish.toInt() * 1000);
              String two(int value) => value.toString().padLeft(2, '0');
              date = '${two(at.month)}-${two(at.day)}';
            }
            final category = str(item.extra['category']);
            final count = intOr(item.extra['episode_count']);
            final meta = [
              if (category.isNotEmpty) category,
              if (count > 0) '共 $count 集',
            ].join(' · ');
            return _ScheduleRow(
              item: item,
              leading: date,
              leadingCaption: online ? '已上线' : '待上线',
              meta: meta.isEmpty ? (online ? '已上线' : '预约中') : meta,
              selecting: _selectingRemote,
              selected: _selectedRemote.contains(item.id),
              onTap: api == null
                  ? null
                  : _selectingRemote
                      ? () => setState(() {
                            if (!_selectedRemote.remove(item.id)) {
                              _selectedRemote.add(item.id);
                            }
                          })
                      : () => openDetail(context, api, item),
              onAction: api == null || _selectingRemote
                  ? null
                  : () => _cancelReservation(api, item, key, online),
              actionIcon: Icons.close_rounded,
              actionTooltip: online ? '移除' : '取消预约',
            );
          },
        );
      },
    );
  }

  String get _remoteLabel {
    switch (widget.type) {
      case PageTypes.libraryReservations:
        return '预约';
      case PageTypes.libraryLikes:
        return '点赞';
    }
    return '追更';
  }

  IconData get _remoteIcon {
    switch (widget.type) {
      case PageTypes.libraryReservations:
        return Icons.event_available_outlined;
      case PageTypes.libraryLikes:
        return Icons.thumb_up_outlined;
    }
    return Icons.person_outline;
  }

  Widget _recordsBody(BuildContext context) {
    final all = _recordItems;
    if (all == null) {
      if (_recordsError != null) return _recordsErrorPanel(_recordsError!);
      return const LoadingView(skeleton: SkeletonList());
    }
    // An empty device shelf waits for the account shelf instead of flashing
    // "no records" and then filling in.
    if (all.isEmpty && _recordsLoading) {
      return const LoadingView(skeleton: SkeletonList());
    }
    if (all.isEmpty && _recordsError != null) {
      return _recordsErrorPanel(_recordsError!);
    }
    var records = widget.type == PageTypes.libraryHistory
        ? all.where((record) {
            if (_historyFilter == 1) return !_recordFinished(record);
            if (_historyFilter == 2) return _recordFinished(record);
            return true;
          }).toList(growable: false)
        : all;
    _lastRecords = records;
    if (records.isEmpty) {
      return StatePanel(
        icon: widget.type == PageTypes.libraryFavorites
            ? Icons.favorite_border
            : Icons.history,
        title: AppStrings.emptyTitle,
        body: widget.type == PageTypes.libraryFavorites
            ? AppStrings.favoritesEmptyBody
            : AppStrings.historyEmptyBody,
      );
    }
    if (widget.type == PageTypes.libraryFavorites) {
      return _favoriteGrid(context, records);
    }
    return _historyBody(context, records);
  }

  Widget _recordsErrorPanel(Object error) {
    return StatePanel(
      icon: Icons.error_outline,
      title: AppStrings.errorTitle,
      body: describeGatewayError(error),
      action: OutlinedButton(
        onPressed: _reload,
        child: const Text(AppStrings.retry),
      ),
    );
  }

  void _toggleRecordSelection(LibraryRecord record) {
    setState(() {
      if (!_selectedRecords.remove(record.seriesKey)) {
        _selectedRecords.add(record.seriesKey);
      }
    });
  }

  Widget _favoriteGrid(
    BuildContext context,
    List<LibraryRecord> records,
  ) {
    final wide = MediaQuery.sizeOf(context).width >= 1000;
    return GridView.builder(
      padding: const EdgeInsets.only(bottom: 20),
      gridDelegate: SliverGridDelegateWithMaxCrossAxisExtent(
        maxCrossAxisExtent: wide ? 240 : 180,
        childAspectRatio: 0.72,
        mainAxisSpacing: wide ? 18 : 12,
        crossAxisSpacing: wide ? 16 : 9,
      ),
      itemCount: records.length,
      itemBuilder: (context, index) {
        final record = records[index];
        return _FavoriteTile(
          record: record,
          selecting: _selectingRecords,
          selected: _selectedRecords.contains(record.seriesKey),
          onTap: _selectingRecords
              ? () => _toggleRecordSelection(record)
              : () => _openRecord(record),
        );
      },
    );
  }

  Widget _historyBody(
    BuildContext context,
    List<LibraryRecord> records,
  ) {
    final sorted = [...records]
      ..sort((a, b) => b.updatedAt.compareTo(a.updatedAt));
    final groups = <String, List<LibraryRecord>>{};
    for (final record in sorted) {
      groups.putIfAbsent(_dateLabel(record.updatedAt), () => []).add(record);
    }
    final children = <Widget>[];
    final latest = sorted.isEmpty ? null : sorted.first;
    for (final group in groups.entries) {
      children.add(_HistoryDateHeader(label: group.key));
      for (final record in group.value) {
        children.add(
          _HistoryTimelineRow(
            record: record,
            resume: !_selectingRecords && identical(record, latest),
            busy: _openingRecordKey == record.seriesKey,
            selecting: _selectingRecords,
            selected: _selectedRecords.contains(record.seriesKey),
            onTap: _selectingRecords
                ? () => _toggleRecordSelection(record)
                : () => _resume(record),
            onDelete: () => _deleteHistoryRecord(record),
          ),
        );
      }
    }
    return ListView(
      padding: EdgeInsets.zero,
      children: children,
    );
  }

  String _dateLabel(String raw) {
    final at = DateTime.tryParse(raw)?.toLocal();
    if (at == null) return '更早';
    final now = DateTime.now();
    final today = DateTime(now.year, now.month, now.day);
    final day = DateTime(at.year, at.month, at.day);
    final diff = today.difference(day).inDays;
    if (diff == 0) return '今天';
    if (diff == 1) return '昨天';
    String two(int value) => value.toString().padLeft(2, '0');
    return '${two(at.month)}-${two(at.day)}';
  }

  Future<void> _playLocal(LibraryRecord record) async {
    final path = record.episodeId;
    if (!File(path).existsSync()) {
      _snack(AppStrings.fileMissing);
      return;
    }
    // Downloads live in one folder per series; pass its siblings so the
    // player can switch episodes with the wheel.
    final siblings = LocalMedia.collectVideos([File(path).parent.path]);
    // Keep the folder's natural order; the clicked file is the start point.
    final paths = siblings.length > 1 ? siblings : [path];
    AppScope.of(context).localPlaylist.setPlaylist(
          paths,
          title: record.title,
          current: path,
        );
    // Root navigator: a page pushed inside the content navigator keeps the
    // shell's status-bar inset, which is the white strip over local videos.
    await Navigator.of(context, rootNavigator: true).push(
      fullWindowRoute(
        (_) => OpaquePage(
          child: PlayerScreen(
            plan: LocalMedia.buildPlan(path),
            title: record.title,
            itemId: paths.length == 1
                ? 'local:$path'
                : 'local:${File(path).parent.path}',
            localFiles: paths,
            episodeId: path,
            windowToggle: true,
          ),
        ),
        name: PageTypes.player,
      ),
    );
  }

  Widget _downloadsBody(BuildContext context) {
    final manager = AppScope.of(context).downloads;
    final sourceId = AppScope.controllerOf(context).sourceApi?.sourceId ?? '';
    return ListenableBuilder(
      listenable: manager,
      builder: (context, _) {
        final groups = _downloadGroups(
          manager.records
              .where((record) =>
                  sourceId.isEmpty || record.seriesKey.startsWith('$sourceId:'))
              .toList(),
        );
        if (groups.isEmpty) {
          return const StatePanel(
            icon: Icons.download_outlined,
            title: AppStrings.emptyTitle,
            body: AppStrings.downloadsEmptyBody,
          );
        }
        final failed = manager.records
            .where((record) =>
                record.state == 'error' &&
                (sourceId.isEmpty || record.seriesKey.startsWith('$sourceId:')))
            .toList();
        final list = ListView.separated(
          padding: EdgeInsets.zero,
          itemCount: groups.length,
          separatorBuilder: (_, __) => const SizedBox(height: AppSpacing.x2),
          itemBuilder: (context, index) {
            final group = groups[index];
            return _DownloadSeriesCard(
              group: group,
              subtitle: _downloadSubtitle(group, manager),
              progress: _downloadProgress(group, manager),
              onTap: () => _showDownloadGroup(group),
            );
          },
        );
        if (failed.isEmpty) return list;
        // One bar instead of hunting every series for its failed episode.
        return Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            _ResumeDownloadsBar(
              count: failed.length,
              onTap: () => _resumeFailedDownloads(failed),
            ),
            const SizedBox(height: AppSpacing.x2),
            Expanded(child: list),
          ],
        );
      },
    );
  }

  double? _downloadProgress(_DownloadGroup group, DownloadManager manager) {
    var sum = 0.0;
    var active = 0;
    for (final episode in group.episodes) {
      if (episode.state == 'done' || episode.state == 'error') continue;
      active++;
      sum += manager.progressOf(episode.assetId) ?? 0;
    }
    if (active == 0) return null;
    return (sum / active).clamp(0.0, 1.0);
  }

  String _downloadSubtitle(_DownloadGroup group, DownloadManager manager) {
    var done = 0;
    var active = 0;
    var failed = 0;
    for (final episode in group.episodes) {
      if (episode.state == 'done') {
        done++;
      } else if (episode.state == 'error') {
        failed++;
      } else {
        active++;
      }
    }
    final progress = _downloadProgress(group, manager);
    final percent = progress == null ? '' : ' ${(progress * 100).round()}%';
    final parts = <String>[
      if (active > 0) '下载中 $active 集$percent',
      if (done > 0) '已下载 $done 集',
      if (failed > 0) '失败 $failed 集',
    ];
    final size = done > 0 ? ' · ${group.sizeLabel}' : '';
    return parts.isEmpty ? '暂无进度' : '${parts.join(' · ')}$size';
  }

  List<_DownloadGroup> _downloadGroups(List<DownloadRecord> records) {
    final map = <String, _DownloadGroup>{};
    for (final record in records) {
      // In-progress and failed episodes stay visible: the download page is
      // where the user checks on them.
      final group = map.putIfAbsent(
        record.seriesKey,
        () => _DownloadGroup(
          seriesKey: record.seriesKey,
          title: record.title,
          cover: record.cover,
        ),
      );
      group.episodes.add(record);
      if (record.createdAt.compareTo(group.latest) > 0) {
        group.latest = record.createdAt;
      }
    }
    final groups = map.values.toList();
    for (final group in groups) {
      group.episodes.sort((a, b) => a.episodeIndex.compareTo(b.episodeIndex));
    }
    groups.sort((a, b) => b.latest.compareTo(a.latest));
    return groups;
  }

  void _showDownloadGroup(_DownloadGroup group) {
    final tokens = AppTokens.of(context);
    final manager = AppScope.of(context).downloads;
    showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      backgroundColor: tokens.colors.surface,
      builder: (sheetContext) => SafeArea(
        child: SizedBox(
          height: MediaQuery.of(context).size.height * 0.62,
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Padding(
                padding: const EdgeInsets.fromLTRB(
                  AppSpacing.x4,
                  AppSpacing.x3,
                  AppSpacing.x2,
                  AppSpacing.x2,
                ),
                child: Row(
                  children: [
                    SizedBox(
                      width: 40,
                      height: 54,
                      child: CoverImage(
                        url: group.cover,
                        seed: group.title,
                        radius: AppRadius.sm,
                      ),
                    ),
                    const SizedBox(width: AppSpacing.x3),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            group.title.isEmpty ? '未命名剧集' : group.title,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: const TextStyle(
                              fontSize: AppFontSize.bodyLg,
                              fontWeight: FontWeight.w700,
                            ),
                          ),
                          const SizedBox(height: 2),
                          Text(
                            _downloadSubtitle(
                              group,
                              AppScope.of(context).downloads,
                            ),
                            style: TextStyle(
                              fontSize: AppFontSize.xxs,
                              color: tokens.colors.text3,
                            ),
                          ),
                        ],
                      ),
                    ),
                    IconButton(
                      onPressed: () => Navigator.of(sheetContext).pop(),
                      icon: Icon(Icons.close, color: tokens.colors.text2),
                    ),
                  ],
                ),
              ),
              Divider(height: 1, color: tokens.colors.border),
              Expanded(
                child: ListenableBuilder(
                  listenable: manager,
                  builder: (context, _) => ListView.builder(
                    padding: const EdgeInsets.symmetric(
                      horizontal: AppSpacing.x4,
                      vertical: AppSpacing.x1,
                    ),
                    itemCount: group.episodes.length,
                    itemBuilder: (context, index) {
                      final record = group.episodes[index];
                      final done = record.state == 'done';
                      final failed = record.state == 'error';
                      final paused = record.state == 'paused';
                      final retryable = failed || paused;
                      final percent = (manager.progressOf(record.assetId) ?? 0);
                      return InkWell(
                        onTap: done
                            ? () {
                                Navigator.of(sheetContext).pop();
                                _playDownloaded(record);
                              }
                            : retryable
                                ? () => _retryDownload(record)
                                : null,
                        child: Padding(
                          padding: const EdgeInsets.symmetric(vertical: 10),
                          child: Row(
                            children: [
                              Icon(
                                done
                                    ? Icons.play_circle_outline
                                    : failed
                                        ? Icons.error_outline
                                        : Icons.downloading,
                                size: 18,
                                color: done
                                    ? tokens.colors.accent
                                    : failed
                                        ? tokens.colors.danger
                                        : tokens.colors.text3,
                              ),
                              const SizedBox(width: AppSpacing.x3),
                              Expanded(
                                child: Text(
                                  record.episodeLabel.isEmpty
                                      ? '第${record.episodeIndex}集'
                                      : record.episodeLabel,
                                  style: const TextStyle(
                                      fontSize: AppFontSize.body),
                                ),
                              ),
                              Text(
                                done
                                    ? _sizeLabel(record.bytes)
                                    : failed
                                        ? '失败 · 重试'
                                        : paused
                                            ? '已暂停 · 继续'
                                            : record.state == 'queued'
                                                ? '排队中'
                                                : '下载中 ${(percent * 100).round()}%',
                                style: TextStyle(
                                  fontSize: AppFontSize.xxs,
                                  color: failed
                                      ? tokens.colors.danger
                                      : paused
                                          ? tokens.colors.accent
                                          : tokens.colors.text3,
                                ),
                              ),
                            ],
                          ),
                        ),
                      );
                    },
                  ),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }

  Future<void> _openDownloadsFolder() async {
    final settings = AppScope.controllerOf(context).settings;
    final path = settings.downloadDirectory.trim().isEmpty
        ? defaultDownloadDirectory()
        : settings.downloadDirectory;
    if (isMobilePlatform) {
      // Android has no file-manager intent for app-specific storage.
      _snack('下载目录：$path');
      return;
    }
    await AppScope.of(context).fileAssociation.openFolder(path);
  }

  Future<void> _clearDownloads() async {
    final manager = AppScope.of(context).downloads;
    final count = manager.records.length;
    if (count == 0) {
      _snack('没有可清空的下载');
      return;
    }
    var deleteFiles = false;
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => StatefulBuilder(
        builder: (context, setDialogState) => AlertDialog(
          title: const Text('清空下载'),
          content: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text('将清空 $count 条下载记录。'),
              const SizedBox(height: AppSpacing.x2),
              CheckboxListTile(
                value: deleteFiles,
                onChanged: (value) =>
                    setDialogState(() => deleteFiles = value ?? false),
                contentPadding: EdgeInsets.zero,
                controlAffinity: ListTileControlAffinity.leading,
                title: const Text('同时删除本地文件'),
                subtitle: const Text('不勾选时只清空记录，视频文件保留在下载目录'),
              ),
            ],
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.of(dialogContext).pop(false),
              child: const Text('取消'),
            ),
            FilledButton(
              onPressed: () => Navigator.of(dialogContext).pop(true),
              child: const Text('清空'),
            ),
          ],
        ),
      ),
    );
    if (confirmed != true) return;
    await manager.clearAll(deleteFiles: deleteFiles);
    if (!mounted) return;
    _snack(deleteFiles ? '已清空记录并删除本地文件' : '已清空记录，本地文件保留');
  }

  Future<void> _resume(LibraryRecord record) async {
    if (_openingRecordKey != null) return;
    final api = AppScope.controllerOf(context).sourceApi;
    if (record.sourceId == 'local' ||
        (record.episodeId.isNotEmpty &&
            File(record.episodeId).existsSync() &&
            api == null)) {
      await _playLocal(record);
      return;
    }
    if (api == null || record.sourceId != api.sourceId) {
      _snack(AppStrings.switchSourceFirst);
      return;
    }
    setState(() => _openingRecordKey = record.seriesKey);
    try {
      final exit = await resumeLibraryRecord(context, api, record);
      if (exit != null && mounted) {
        await openDetail(
          context,
          api,
          exit.item,
          poster: exit.poster,
        );
      }
    } on Object catch (error) {
      _snack(describeGatewayError(error));
    } finally {
      if (mounted) {
        setState(() => _openingRecordKey = null);
        _reload();
      }
    }
  }

  Future<void> _deleteHistoryRecord(LibraryRecord record) async {
    await AppScope.of(context).library.removeHistory({record.seriesKey});
    if (!mounted) return;
    _reload();
  }

  void _resumeFailedDownloads(List<DownloadRecord> failed) {
    final api = AppScope.controllerOf(context).sourceApi;
    if (api == null) {
      _snack(AppStrings.switchSourceFirst);
      return;
    }
    var queued = 0;
    for (final record in failed) {
      final sourceId = record.seriesKey.split(':').first;
      if (api.sourceId != sourceId) continue;
      AppScope.of(context).downloads.retry(api, record);
      queued++;
    }
    if (queued == 0) {
      _snack(AppStrings.switchSourceFirst);
    } else {
      _snack('已恢复 $queued 集下载');
    }
  }

  void _retryDownload(DownloadRecord record) {
    final api = AppScope.controllerOf(context).sourceApi;
    final sourceId = record.seriesKey.split(':').first;
    if (api == null || api.sourceId != sourceId) {
      _snack(AppStrings.switchSourceFirst);
      return;
    }
    AppScope.of(context).downloads.retry(api, record);
  }

  Future<void> _playDownloaded(DownloadRecord download) async {
    final manager = AppScope.of(context).downloads;
    final path = manager.localPathFor(download.seriesKey, download.episodeId);
    if (path == null) {
      _snack(AppStrings.fileMissing);
      return;
    }
    final parts = download.seriesKey.split(':');
    final sourceId = parts.isNotEmpty ? parts.first : '';
    final itemId = parts.length > 1 ? parts.sublist(1).join(':') : '';
    final api = AppScope.controllerOf(context).sourceApi;
    var episodes = const <Episode>[];
    var withApi = false;
    // Downloaded episodes need no episode list from the network. Build it from
    // the records: the viewer is watching local files, and fetching the list
    // (plus the plan warm-ups that follow) was the traffic they asked about.
    final locals = manager.records
        .where((record) =>
            record.seriesKey == download.seriesKey &&
            record.state == 'done' &&
            record.path.isNotEmpty &&
            File(record.path).existsSync())
        .toList()
      ..sort((a, b) => a.episodeIndex.compareTo(b.episodeIndex));
    if (locals.isNotEmpty) {
      episodes = [
        for (final record in locals)
          Episode(
            id: record.episodeId,
            index: record.episodeIndex,
            title: record.episodeLabel,
          ),
      ];
      withApi = api != null && api.sourceId == sourceId;
    } else if (api != null && api.sourceId == sourceId && itemId.isNotEmpty) {
      try {
        episodes = (await api.episodes(itemId)).episodes;
        withApi = episodes.isNotEmpty;
      } on Object {
        // Offline: fall back to the downloaded files only.
      }
    }
    if (!mounted) return;
    if (locals.isNotEmpty) {
      AppScope.of(context).localPlaylist.setPlaylist(
            locals.map((r) => r.path).toList(),
            title: download.title,
            current: path,
          );
    }
    await Navigator.of(context, rootNavigator: true).push(
      fullWindowRoute(
        (_) => OpaquePage(
          child: PlayerScreen(
            plan: LocalMedia.buildPlan(path),
            title: download.title,
            api: withApi ? api : null,
            itemId: withApi ? itemId : '',
            episodes: withApi ? episodes : const [],
            episodeId: withApi ? download.episodeId : path,
            cover: download.cover,
            localFiles: withApi ? const [] : locals.map((r) => r.path).toList(),
            windowToggle: true,
          ),
        ),
        name: PageTypes.player,
      ),
    );
    if (mounted) setState(() {});
  }

  void _snack(String message) {
    if (!mounted) return;
    ScaffoldMessenger.of(context)
        .showSnackBar(SnackBar(content: Text(message)));
  }
}

class _SelectDot extends StatelessWidget {
  const _SelectDot({required this.selected, required this.onTap});

  final bool selected;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    return GestureDetector(
      onTap: onTap,
      child: Container(
        width: 18,
        height: 18,
        decoration: BoxDecoration(
          color: selected ? Film.amber : Colors.black.withValues(alpha: 0.3),
          border: Border.all(color: Film.amber),
        ),
        child: selected
            ? const Icon(Icons.check, size: 12, color: Colors.black)
            : null,
      ),
    );
  }
}

class _DownloadGroup {
  _DownloadGroup({
    required this.seriesKey,
    required this.title,
    required this.cover,
  });

  final String seriesKey;
  final String title;
  final String cover;
  final List<DownloadRecord> episodes = [];
  String latest = '';

  int get bytes => episodes.fold(0, (sum, record) => sum + record.bytes);

  String get sizeLabel {
    final mb = bytes / (1024 * 1024);
    return mb >= 1024
        ? '${(mb / 1024).toStringAsFixed(1)} GB'
        : '${mb.toStringAsFixed(1)} MB';
  }
}

/// One-tap recovery for every failed episode of the current source.
class _ResumeDownloadsBar extends StatelessWidget {
  const _ResumeDownloadsBar({required this.count, required this.onTap});

  final int count;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    return Material(
      color: Colors.transparent,
      child: InkWell(
        onTap: onTap,
        borderRadius: BorderRadius.circular(4),
        child: Container(
          padding: const EdgeInsets.fromLTRB(12, 10, 10, 10),
          decoration: BoxDecoration(
            border: Border.all(color: Film.hairline),
            borderRadius: BorderRadius.circular(4),
          ),
          child: Row(
            children: [
              Icon(Icons.refresh_rounded, size: 15, color: Film.amber),
              const SizedBox(width: 9),
              Expanded(
                child: Text(
                  '有 $count 集下载失败',
                  style: Film.mono(9, color: Film.silver),
                ),
              ),
              Text(
                '全部恢复',
                style: Film.mono(9, color: Film.amber)
                    .copyWith(letterSpacing: 0.6),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

class _DownloadSeriesCard extends StatelessWidget {
  const _DownloadSeriesCard({
    required this.group,
    required this.subtitle,
    required this.progress,
    required this.onTap,
  });

  final _DownloadGroup group;
  final String subtitle;
  final double? progress;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    return InkWell(
      onTap: onTap,
      child: Container(
        height: 92,
        decoration: BoxDecoration(
          border: Border(bottom: BorderSide(color: Film.hairline)),
        ),
        child: Row(
          children: [
            SizedBox(
              width: 46,
              height: 62,
              child: ClipRect(
                child: CoverImage(
                  url: group.cover,
                  seed: group.title,
                  decodeWidth: 180,
                ),
              ),
            ),
            const SizedBox(width: 14),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                mainAxisAlignment: MainAxisAlignment.center,
                children: [
                  Text(
                    group.title.isEmpty ? '未命名剧集' : group.title,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: Film.display(
                      19,
                      color: Film.silver,
                      height: 1.05,
                      letterSpacing: -0.4,
                    ),
                  ),
                  const SizedBox(height: 5),
                  Text(
                    subtitle,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: Film.mono(8.5, color: Film.silverFaint),
                  ),
                  if (progress != null) ...[
                    const SizedBox(height: 8),
                    Container(
                      height: 2,
                      color: Colors.white.withValues(alpha: 0.12),
                      alignment: Alignment.centerLeft,
                      child: FractionallySizedBox(
                        widthFactor: progress!.clamp(0.0, 1.0),
                        child: Container(color: Film.amber),
                      ),
                    ),
                  ],
                ],
              ),
            ),
            Icon(
              Icons.arrow_forward_rounded,
              size: 15,
              color: Film.silverFaint,
            ),
          ],
        ),
      ),
    );
  }
}

String _sizeLabel(int bytes) {
  if (bytes <= 0) return '';
  final mb = bytes / (1024 * 1024);
  return mb >= 1024
      ? '${(mb / 1024).toStringAsFixed(1)} GB'
      : '${mb.toStringAsFixed(1)} MB';
}

/// A series counts as finished when its last episode is the one reached, or
/// when a single-file video sat at the end. Older records never wrote the
/// flag, so the position is a second source of truth.
bool _recordFinished(LibraryRecord record) {
  if (record.finished) return true;
  final count = record.episodeCount;
  final index = record.episodeIndex;
  if (count <= 1) {
    return record.durationSec > 0 &&
        record.positionSec >= record.durationSec - 2;
  }
  return index > 0 && index >= count;
}

class _HistoryDateHeader extends StatelessWidget {
  const _HistoryDateHeader({required this.label});

  final String label;

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.only(top: 14, bottom: 4),
      child: Row(
        children: [
          Text(
            label,
            style: Film.body(
              13.5,
              weight: FontWeight.w600,
              color: Film.silverDim,
            ),
          ),
          const SizedBox(width: 12),
          Expanded(child: Divider(height: 1, color: Film.hairline)),
        ],
      ),
    );
  }
}

class _HistoryTimelineRow extends StatefulWidget {
  const _HistoryTimelineRow({
    required this.record,
    this.resume = false,
    this.busy = false,
    required this.selecting,
    required this.selected,
    required this.onTap,
    required this.onDelete,
  });

  final LibraryRecord record;
  final bool resume;
  final bool busy;
  final bool selecting;
  final bool selected;
  final VoidCallback onTap;
  final VoidCallback onDelete;

  @override
  State<_HistoryTimelineRow> createState() => _HistoryTimelineRowState();
}

class _HistoryTimelineRowState extends State<_HistoryTimelineRow> {
  bool _hover = false;

  @override
  Widget build(BuildContext context) {
    final record = widget.record;
    final total = record.episodeCount;
    final ep = record.episodeIndex + 1;
    final progress = record.finished ? 1.0 : record.progress;
    return MouseRegion(
      cursor: SystemMouseCursors.click,
      onEnter: (_) => setState(() => _hover = true),
      onExit: (_) => setState(() => _hover = false),
      child: InkWell(
        onTap: widget.onTap,
        hoverColor: Colors.transparent,
        splashColor: Film.amber.withValues(alpha: 0.05),
        child: Container(
          height: 86,
          decoration: BoxDecoration(
            color: _hover
                ? Colors.white.withValues(alpha: 0.025)
                : Colors.transparent,
            border: Border(
              bottom: BorderSide(color: Film.hairline),
            ),
          ),
          child: Row(
            children: [
              if (widget.selecting) ...[
                _SelectDot(selected: widget.selected, onTap: widget.onTap),
                const SizedBox(width: 10),
              ],
              Container(
                width: 50,
                height: 68,
                decoration: BoxDecoration(
                  border: Border.all(color: Film.hairline),
                ),
                clipBehavior: Clip.hardEdge,
                child: CoverImage(
                  url: record.cover,
                  seed: record.title,
                  decodeWidth: 180,
                ),
              ),
              const SizedBox(width: 13),
              Expanded(
                child: Column(
                  mainAxisAlignment: MainAxisAlignment.center,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Row(
                      children: [
                        Expanded(
                          child: Text(
                            record.title,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: Film.body(
                              18.5,
                              weight: FontWeight.w600,
                              color: _hover ? Film.silver : Film.silverDim,
                            ),
                          ),
                        ),
                        if (widget.resume) ...[
                          const SizedBox(width: 8),
                          Text(
                            '继续观看',
                            style: Film.body(
                              10.5,
                              weight: FontWeight.w600,
                              color: Film.amber,
                            ),
                          ),
                        ],
                      ],
                    ),
                    const SizedBox(height: 4),
                    Row(
                      children: [
                        Expanded(
                          child: Text(
                            [
                              if (ep > 0) '第 $ep 集',
                              if (total > 0) '共 $total 集',
                              if (record.finished) '已看完',
                            ].join(' · '),
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: Film.body(
                              11.5,
                              weight: FontWeight.w400,
                              color: Film.silverFaint,
                            ),
                          ),
                        ),
                        if (!record.finished)
                          Text(
                            '${(progress * 100).round()}%',
                            style: Film.body(
                              11,
                              weight: FontWeight.w600,
                              color: Film.amber,
                            ),
                          ),
                      ],
                    ),
                    const SizedBox(height: 7),
                    ClipRect(
                      child: Stack(
                        children: [
                          Container(height: 2, color: Film.hairline),
                          FractionallySizedBox(
                            widthFactor: progress,
                            child: Container(height: 2, color: Film.amber),
                          ),
                        ],
                      ),
                    ),
                  ],
                ),
              ),
              const SizedBox(width: 6),
              if (widget.busy)
                Padding(
                  padding: const EdgeInsets.symmetric(horizontal: 10),
                  child: SizedBox(
                    width: 16,
                    height: 16,
                    child: CircularProgressIndicator(
                      strokeWidth: 1.6,
                      color: Film.amber,
                    ),
                  ),
                )
              else ...[
                IconButton(
                  tooltip: '删除记录',
                  onPressed: widget.onDelete,
                  color: Film.silverFaint,
                  iconSize: 15,
                  padding: EdgeInsets.zero,
                  constraints: const BoxConstraints.tightFor(
                    width: 30,
                    height: 30,
                  ),
                  icon: const Icon(Icons.close_rounded),
                ),
                const SizedBox(width: 2),
                Icon(
                  Icons.arrow_forward_rounded,
                  size: 15,
                  color: _hover ? Film.amber : Film.silverFaint,
                ),
              ],
              const SizedBox(width: 4),
            ],
          ),
        ),
      ),
    );
  }
}

class _FavoriteTile extends StatefulWidget {
  const _FavoriteTile({
    required this.record,
    required this.selecting,
    required this.selected,
    required this.onTap,
  });

  final LibraryRecord record;
  final bool selecting;
  final bool selected;
  final VoidCallback onTap;

  @override
  State<_FavoriteTile> createState() => _FavoriteTileState();
}

class _FavoriteTileState extends State<_FavoriteTile> {
  bool _hover = false;

  @override
  Widget build(BuildContext context) {
    final record = widget.record;
    final ep = record.episodeIndex + 1;
    return MouseRegion(
      cursor: SystemMouseCursors.click,
      onEnter: (_) => setState(() => _hover = true),
      onExit: (_) => setState(() => _hover = false),
      child: GestureDetector(
        onTap: widget.onTap,
        child: Container(
          decoration: BoxDecoration(
            border: Border.all(
              color: widget.selected
                  ? Film.amber
                  : (_hover
                      ? Film.amber.withValues(alpha: 0.55)
                      : Film.hairline),
              width: widget.selected ? 2 : 1,
            ),
          ),
          clipBehavior: Clip.hardEdge,
          child: Stack(
            fit: StackFit.expand,
            children: [
              CoverImage(
                url: record.cover,
                seed: record.title,
                fit: BoxFit.cover,
                decodeWidth: 520,
              ),
              const DecoratedBox(
                decoration: BoxDecoration(
                  gradient: LinearGradient(
                    begin: Alignment.topCenter,
                    end: Alignment.bottomCenter,
                    colors: [Colors.transparent, Color(0xC7070809)],
                    stops: [0.42, 1],
                  ),
                ),
              ),
              Positioned(
                left: 10,
                right: 10,
                bottom: 9,
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Text(
                      record.title,
                      maxLines: 2,
                      overflow: TextOverflow.ellipsis,
                      style: Film.body(
                        15.5,
                        weight: FontWeight.w600,
                        color: _hover ? Colors.white : Film.silver,
                        height: 1.16,
                      ),
                    ),
                    const SizedBox(height: 3),
                    Text(
                      ep > 1 ? '看到第 $ep 集' : '已收藏',
                      style: Film.body(
                        10.5,
                        weight: FontWeight.w500,
                        color: Film.amber,
                      ),
                    ),
                  ],
                ),
              ),
              if (widget.selecting)
                Positioned(
                  left: 8,
                  top: 8,
                  child: Container(
                    width: 20,
                    height: 20,
                    color:
                        widget.selected ? Film.amber : const Color(0x99070809),
                    alignment: Alignment.center,
                    child: widget.selected
                        ? const Icon(
                            Icons.check_rounded,
                            size: 13,
                            color: Colors.black,
                          )
                        : null,
                  ),
                ),
            ],
          ),
        ),
      ),
    );
  }
}

class _ScheduleRow extends StatefulWidget {
  const _ScheduleRow({
    required this.item,
    required this.leading,
    required this.leadingCaption,
    required this.meta,
    this.status,
    this.statusColor,
    this.selecting = false,
    this.selected = false,
    this.onTap,
    this.onAction,
    this.actionIcon = Icons.close_rounded,
    this.actionTooltip = '移除',
  });

  final Item item;
  final String leading;
  final String leadingCaption;
  final String meta;
  final String? status;
  final Color? statusColor;
  final bool selecting;
  final bool selected;
  final VoidCallback? onTap;
  final VoidCallback? onAction;
  final IconData actionIcon;
  final String actionTooltip;

  @override
  State<_ScheduleRow> createState() => _ScheduleRowState();
}

class _ScheduleRowState extends State<_ScheduleRow> {
  bool _hover = false;

  @override
  Widget build(BuildContext context) {
    return MouseRegion(
      cursor: SystemMouseCursors.click,
      onEnter: (_) => setState(() => _hover = true),
      onExit: (_) => setState(() => _hover = false),
      child: InkWell(
        onTap: widget.onTap,
        hoverColor: Colors.transparent,
        splashColor: Film.amber.withValues(alpha: 0.05),
        child: Container(
          height: 84,
          decoration: BoxDecoration(
            border: Border(bottom: BorderSide(color: Film.hairline)),
          ),
          child: Row(
            children: [
              if (widget.selecting) ...[
                _SelectDot(
                  selected: widget.selected,
                  onTap: widget.onTap ?? () {},
                ),
                const SizedBox(width: 10),
              ],
              SizedBox(
                width: 58,
                child: Column(
                  mainAxisAlignment: MainAxisAlignment.center,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      widget.leading,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: Film.body(
                        18,
                        weight: FontWeight.w700,
                        color: widget.status != null
                            ? widget.statusColor
                            : Film.silverDim,
                      ),
                    ),
                    const SizedBox(height: 2),
                    Text(
                      widget.leadingCaption,
                      style: Film.body(
                        9.5,
                        weight: FontWeight.w500,
                        color: Film.silverFaint,
                      ),
                    ),
                  ],
                ),
              ),
              Container(
                width: 46,
                height: 62,
                decoration: BoxDecoration(
                  border: Border.all(color: Film.hairline),
                ),
                clipBehavior: Clip.hardEdge,
                child: CoverImage(
                  url: widget.item.cover,
                  seed: widget.item.title,
                  decodeWidth: 180,
                ),
              ),
              const SizedBox(width: 12),
              Expanded(
                child: Column(
                  mainAxisAlignment: MainAxisAlignment.center,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      widget.item.title,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: Film.body(
                        18,
                        weight: FontWeight.w600,
                        color: _hover ? Film.silver : Film.silverDim,
                      ),
                    ),
                    const SizedBox(height: 3),
                    Text(
                      widget.meta,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: Film.body(
                        11.5,
                        weight: FontWeight.w400,
                        color: Film.silverFaint,
                      ),
                    ),
                    if (widget.status != null) ...[
                      const SizedBox(height: 3),
                      Row(
                        children: [
                          Container(
                            width: 4,
                            height: 4,
                            color: widget.statusColor,
                          ),
                          const SizedBox(width: 5),
                          Text(
                            widget.status!,
                            style: Film.body(
                              10.5,
                              weight: FontWeight.w500,
                              color: widget.statusColor,
                            ),
                          ),
                        ],
                      ),
                    ],
                  ],
                ),
              ),
              if (!widget.selecting && widget.onAction != null)
                IconButton(
                  tooltip: widget.actionTooltip,
                  onPressed: widget.onAction,
                  padding: EdgeInsets.zero,
                  visualDensity: VisualDensity.compact,
                  constraints: const BoxConstraints.tightFor(
                    width: 32,
                    height: 32,
                  ),
                  icon: Icon(
                    widget.actionIcon,
                    size: 17,
                    color: Film.silverFaint,
                  ),
                ),
              Icon(
                Icons.arrow_forward_rounded,
                size: 15,
                color: Film.silverFaint,
              ),
              const SizedBox(width: 4),
            ],
          ),
        ),
      ),
    );
  }
}

/// Library commands: filter tabs and refresh. Row opening is a tap on the
/// row; the list already exposes readable titles, so no per-row id is needed
/// for the first version.
class _LibraryAgentProbe implements AgentProbe {
  _LibraryAgentProbe(this.state);

  final _LibraryPageState state;

  @override
  String get pageType => state.widget.type;

  @override
  List<String> get actions => const ['tab', 'refresh', 'back'];

  @override
  Map<String, Object?> describe() => {
        'type': state.widget.type,
        'historyFilter': state._historyFilter,
        'savedTab': state._savedTab,
        'followTab': state._followTab,
        'records': state._lastRecords.length,
        'remote': state._lastRemoteItems.length,
        'loading': state._recordsLoading,
        'error': state._recordsError?.toString(),
      };

  @override
  Future<Object?> invoke(String action, Map<String, Object?> args) async {
    switch (action) {
      case 'tab':
        final raw = args['index'] ?? args['tab'] ?? 0;
        final index = raw is num ? raw.toInt() : int.tryParse('$raw') ?? 0;
        state._agentSetTab(index);
        return {'tab': index, 'type': state.widget.type};
      case 'refresh':
        state._reload();
        return {'refreshing': true};
      case 'back':
        final popped = await Navigator.of(state.context).maybePop();
        return {'popped': popped};
      default:
        throw AgentProbeError('${state.widget.type} 不支持 $action');
    }
  }
}

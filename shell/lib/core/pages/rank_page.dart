import 'package:flutter/material.dart';

import '../../app/app_scope.dart';
import '../../l10n/strings.dart';
import '../agent_bridge/agent_probe.dart';
import '../gateway/source_api.dart';
import '../renderer/page_registry.dart';
import '../sp/models.dart';
import '../theme/app_theme.dart';
import '../theme/tokens.dart';
import '../widgets/cover_image.dart';
import '../widgets/editorial.dart';
import '../widgets/fade_in.dart';
import '../widgets/film.dart';
import 'common.dart';
import 'list_page_cache.dart';
import 'navigation.dart';
import 'page_title.dart';
import 'route.dart';
import 'search_page.dart';

/// Ranking page: three selector levels supplied by the source.
class RankPage extends StatefulWidget {
  const RankPage({super.key, required this.ctx, this.api});

  final PageContext ctx;

  /// Test seam: bypasses AppScope when provided.
  final SourceApi? api;

  @override
  State<RankPage> createState() => _RankPageState();
}

class _RankPageState extends State<RankPage> {
  final Map<String, Set<String>> _selected = {};
  final List<Item> _items = [];
  final ScrollController _scroll = ScrollController();
  RankMeta? _meta;
  String _next = '';
  bool _loading = true;
  bool _loadingMore = false;
  bool _metaLoading = true;
  bool _metaFailed = false;
  bool _filtersOpen = false;
  bool _started = false;
  String? _error;
  int _epoch = 0;
  int _metaEpoch = 0;

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    if (_started) return;
    _started = true;
    // A revisit paints the board as it was left. Only an old snapshot pays for
    // a silent refresh; a fresh one makes no request at all.
    final cached = ListPageCache.read(_cacheKey);
    if (cached != null && cached.items.isNotEmpty) {
      _items.addAll(cached.items);
      _next = cached.next;
      final selected = cached.extra['selected'];
      if (selected is Map<String, Set<String>>) {
        _selected
          ..clear()
          ..addAll(selected);
      }
      final meta = cached.extra['meta'];
      if (meta is RankMeta) {
        _meta = meta;
        _metaLoading = false;
      }
      _loading = false;
      // Session cache: once a board is loaded it is reused until the app
      // exits. The user refreshes explicitly by re-picking a filter.
      if (meta is! RankMeta) _loadMeta();
      // No automatic top-up after a cache restore; scrolling pages it in.
      return;
    }
    // Load the ranking immediately; the filter panel arrives separately so a
    // slow /rank/meta never blocks the list.
    _load(reset: true);
    _loadMeta();
  }

  String get _cacheKey {
    final api = _api;
    return 'rank:${api?.sourceId ?? widget.ctx.sourceId}:initial';
  }

  void _saveCache() {
    if (_items.isEmpty) return;
    ListPageCache.write(
      _cacheKey,
      ListPageSnapshot(
        items: List<Item>.unmodifiable(_items),
        next: _next,
        at: DateTime.now(),
        extra: {
          'selected': {
            for (final entry in _selected.entries)
              entry.key: Set<String>.from(entry.value),
          },
          if (_meta != null) 'meta': _meta!,
        },
      ),
    );
  }

  void _fillIfNeeded() {
    if (!mounted || _next.isEmpty || _loading || _loadingMore) return;
    if (_items.length < 20) {
      _load();
      return;
    }
    if (!_scroll.hasClients) return;
    final position = _scroll.position;
    if (position.maxScrollExtent <= position.viewportDimension) _load();
  }

  void _prefetch(int index) {
    if (_next.isEmpty || _loadingMore || _loading) return;
    if (index < _items.length - 6) return;
    WidgetsBinding.instance.addPostFrameCallback((_) => _load());
  }

  @override
  void dispose() {
    _saveCache();
    _scroll.dispose();
    super.dispose();
  }

  SourceApi? get _api => widget.api ?? AppScope.controllerOf(context).sourceApi;

  String _join(String key) => (_selected[key] ?? const <String>{}).join(',');

  String _first(String key) {
    final set = _selected[key];
    return set == null || set.isEmpty ? '' : set.first;
  }

  /// The gender/theme panel is per board; resend it whenever outer/sub moves.
  Future<void> _loadMeta({String? type, String? sub}) async {
    final api = _api;
    if (api == null) return;
    final epoch = ++_metaEpoch;
    try {
      final meta = await api.rankMeta(
        type: type ?? _join('outer'),
        sub: sub ?? _join('sub'),
      );
      if (!mounted || epoch != _metaEpoch) return;
      setState(() {
        _meta = meta;
        _metaLoading = false;
        final keys = meta.groups.map((group) => group.key).toSet();
        _selected.removeWhere((key, _) => !keys.contains(key));
        for (final group in meta.groups) {
          final kept = _selected[group.key] ?? const <String>{};
          final valid = kept.isNotEmpty &&
              kept.every((id) => group.options.any((o) => o.id == id));
          if (!valid) {
            final def = meta.defaults[group.key] ?? '';
            _selected[group.key] = def.isEmpty ? <String>{} : {def};
          }
        }
        // A board belongs to exactly one outer type. If the previous board
        // does not belong to the newly selected type, pick its first board.
        final outer = _selected['outer'] ?? const <String>{};
        final activeOuter =
            outer.isNotEmpty ? outer.first : (meta.defaults['outer'] ?? '');
        FilterGroup? subGroup;
        for (final group in meta.groups) {
          if (group.key == 'sub') subGroup = group;
        }
        if (subGroup != null && activeOuter.isNotEmpty) {
          final kept = _selected['sub'] ?? const <String>{};
          final valid = kept.any(
            (id) => subGroup!.options.any(
              (option) =>
                  option.id == id &&
                  (option.parent.isEmpty || option.parent == activeOuter),
            ),
          );
          if (!valid) {
            var next = '';
            for (final option in subGroup.options) {
              if (option.parent == activeOuter) {
                next = option.id;
                break;
              }
            }
            if (next.isEmpty) {
              for (final option in subGroup.options) {
                if (option.parent.isEmpty) {
                  next = option.id;
                  break;
                }
              }
            }
            _selected['sub'] = next.isEmpty ? <String>{} : {next};
          }
        }
      });
    } on Object {
      if (!mounted || epoch != _metaEpoch) return;
      setState(() {
        _metaLoading = false;
        _metaFailed = true;
      });
    }
  }

  void _openRankItem(BuildContext context, SourceApi api, Item item) {
    // 演员榜 rows are people: show their works through search instead of
    // opening a series detail.
    if (item.type == 'actor') {
      Navigator.of(context).push(
        instantRoute(
          (_) => OpaquePage(
              transparent: true, child: SearchPage(initialQuery: item.title)),
        ),
      );
      return;
    }
    openDetail(context, api, item);
  }

  String get _panelParam {
    final meta = _meta;
    if (meta == null) return '';
    for (final group in meta.groups) {
      if (!group.key.startsWith('panel_')) continue;
      for (final id in _selected[group.key] ?? const <String>{}) {
        if (id.isNotEmpty) return id;
      }
    }
    return '';
  }

  Future<void> _load({bool reset = false}) async {
    final api = _api;
    if (api == null) return;
    // The guard must run before the epoch bump: otherwise a scroll notification
    // during an in-flight page silently invalidates its response and the list
    // stalls on page one.
    if (!reset && (_loadingMore || _next.isEmpty)) return;
    final epoch = ++_epoch;
    if (reset) {
      setState(() {
        _items.clear();
        _next = '';
        _loading = true;
        _loadingMore = false;
        _error = null;
      });
    } else {
      setState(() => _loadingMore = true);
    }
    try {
      final page = await api.rank(
        type: _first('outer'),
        sub: _first('sub'),
        panel: _panelParam,
        cursor: reset ? '' : _next,
        limit: 20,
      );
      if (!mounted) return;
      if (epoch != _epoch) {
        // A newer listing owns the screen: this response must not leave the
        // pagination flag stuck for it.
        setState(() => _loadingMore = false);
        return;
      }
      final seen = _items.map((item) => item.id).toSet();
      setState(() {
        _items.addAll(page.items.where((item) => !seen.contains(item.id)));
        _next = page.next;
        _loading = false;
        _loadingMore = false;
      });
      WidgetsBinding.instance.addPostFrameCallback((_) => _fillIfNeeded());
    } on Object catch (error) {
      if (!mounted || epoch != _epoch) return;
      setState(() {
        _error = error.toString();
        _loading = false;
        _loadingMore = false;
      });
    }
  }

  void _pick(FilterGroup group, String value) {
    final key = group.key;
    final current = _selected[key] ?? <String>{};
    if (!group.multi && current.length == 1 && current.first == value) return;
    setState(() {
      if (key.startsWith('panel_')) {
        // One panel filter at a time: the upstream accepts a single id.
        _clearPanels();
        _selected[key] = value.isEmpty ? <String>{} : {value};
      } else if (group.multi) {
        final next = Set<String>.from(current);
        if (!next.remove(value)) next.add(value);
        _selected[key] = next;
      } else {
        _selected[key] = value.isEmpty ? <String>{} : {value};
      }
      if (key == 'outer') {
        // The board list and its panel both depend on the outer row.
        final next = _firstChild(value);
        _selected['sub'] = next == null ? <String>{} : {next};
        _clearPanels();
        _loadMeta(type: value, sub: next ?? '');
      } else if (key == 'sub') {
        _clearPanels();
        _loadMeta(type: _first('outer'), sub: value);
      }
    });
    _load(reset: true);
  }

  void _clearPanels() {
    for (final group in _meta?.groups ?? const <FilterGroup>[]) {
      if (group.key.startsWith('panel_')) _selected[group.key] = <String>{};
    }
  }

  String? _firstChild(String parent) {
    final meta = _meta;
    if (meta == null) return null;
    // The sub group reports every board for every outer with a `parent`
    // marker; dependsOn is empty. Match by parent.
    for (final group in meta.groups) {
      if (group.key != 'sub' && group.dependsOn != 'outer') continue;
      for (final option in group.options) {
        if (option.parent == parent) return option.id;
      }
    }
    return null;
  }

  @override
  Widget build(BuildContext context) {
    final api = _api;
    if (api == null) {
      return const StatePanel(
        icon: Icons.leaderboard_outlined,
        title: AppStrings.emptyTitle,
        body: AppStrings.emptyBody,
      );
    }
    final wide = MediaQuery.sizeOf(context).width >= 900;
    final panelGroups = (_meta?.groups ?? const <FilterGroup>[])
        .where((group) => group.key != 'outer' && group.key != 'sub')
        .toList(growable: false);
    return PageAmbienceBinding(
      cover: _items.isNotEmpty ? _items.first.cover : '',
      seed: _items.isNotEmpty ? _items.first.title : 'RANKING',
      child: Padding(
        padding: EdgeInsets.fromLTRB(
          wide ? 48 : 20,
          wide ? 26 : 64,
          wide ? 48 : 20,
          0,
        ),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            if (_metaLoading)
              const Padding(
                padding: EdgeInsets.only(bottom: 10),
                child: CueLine(endSquare: false),
              ),
            if (_meta != null && !_metaLoading) _boardBar(context, panelGroups),
            if (_metaFailed && _meta == null && !_metaLoading)
              Padding(
                padding: const EdgeInsets.only(bottom: 8),
                child: Row(
                  children: [
                    Text(
                      '榜单筛选项加载失败',
                      style: Film.body(11, color: Film.silverFaint),
                    ),
                    TextButton(
                      onPressed: () {
                        setState(() {
                          _metaLoading = true;
                          _metaFailed = false;
                        });
                        _loadMeta();
                      },
                      style: TextButton.styleFrom(
                        foregroundColor: Film.amber,
                        minimumSize: const Size(0, 30),
                      ),
                      child: const Text('重试'),
                    ),
                  ],
                ),
              ),
            if (_filtersOpen && panelGroups.isNotEmpty)
              Padding(
                padding: const EdgeInsets.only(bottom: 10),
                child: _FilterPanel(
                  groups: panelGroups,
                  selected: _selected,
                  onPick: _pick,
                  onClear: _clearFilters,
                ),
              ),
            Expanded(
              child: FadeIn(
                key: ValueKey(_listPhase),
                child: _list(context, api),
              ),
            ),
          ],
        ),
      ),
    );
  }

  String get _listPhase => '$_loading|${_error != null}|${_items.isEmpty}';

  Widget _list(BuildContext context, SourceApi api) {
    if (_error != null && _items.isEmpty) {
      return Center(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Text(
              '榜单暂时不可用',
              style: Film.display(26, color: Film.silver, height: 1),
            ),
            const SizedBox(height: 8),
            Text(_error!, style: Film.body(12, color: Film.silverFaint)),
            TextButton(
              onPressed: () => _load(reset: true),
              style: TextButton.styleFrom(foregroundColor: Film.amber),
              child: const Text(AppStrings.retry),
            ),
          ],
        ),
      );
    }
    final wide = MediaQuery.sizeOf(context).width >= 900;
    final delegate = SliverGridDelegateWithMaxCrossAxisExtent(
      maxCrossAxisExtent: wide ? 220 : 200,
      childAspectRatio: 0.56,
      mainAxisSpacing: wide ? 20 : 14,
      crossAxisSpacing: wide ? 15 : 10,
    );
    if (_loading) {
      return GridView.builder(
        padding: EdgeInsets.only(top: wide ? 6 : 8, bottom: 24),
        gridDelegate: delegate,
        itemCount: 10,
        itemBuilder: (context, index) => const _RankCardSkeleton(),
      );
    }
    if (_items.isEmpty) {
      return Center(
        child: Text(
          '这个榜单还没有内容。',
          style: Film.body(13, color: Film.silverFaint),
        ),
      );
    }
    return GridView.builder(
      controller: _scroll,
      padding: EdgeInsets.only(top: wide ? 6 : 8, bottom: 24),
      gridDelegate: delegate,
      itemCount: _items.length + (_loadingMore ? 1 : 0),
      itemBuilder: (context, index) {
        _prefetch(index);
        if (index >= _items.length) {
          return Center(
            child: SizedBox(
              width: 18,
              height: 18,
              child: CircularProgressIndicator(
                strokeWidth: 1.5,
                color: Film.amber,
              ),
            ),
          );
        }
        final item = _items[index];
        return AgentTarget(
          id: 'rank.card.${item.id}',
          label: item.title,
          child: _RankCard(
            rank: index + 1,
            item: item,
            onTap: () => _openRankItem(context, api, item),
          ),
        );
      },
    );
  }

  Widget _boardBar(BuildContext context, List<FilterGroup> panelGroups) {
    final meta = _meta!;
    FilterGroup? outer;
    FilterGroup? sub;
    for (final group in meta.groups) {
      if (group.key == 'outer') outer = group;
      if (group.key == 'sub') sub = group;
    }
    final outerSelected = _selected['outer'] ?? const <String>{};
    final subSelected = _selected['sub'] ?? const <String>{};
    final activeOuter = outerSelected.isNotEmpty
        ? outerSelected.first
        : (meta.defaults['outer']?.isNotEmpty == true
            ? meta.defaults['outer']!
            : (outer != null && outer.options.isNotEmpty
                ? outer.options.first.id
                : ''));
    var outerLabel = '';
    for (final option in outer?.options ?? const <FilterOption>[]) {
      if (option.id == activeOuter) {
        outerLabel = option.label;
        break;
      }
    }
    final outerOptions = outer?.options ?? const <FilterOption>[];
    final outerIndex =
        outerOptions.indexWhere((option) => option.id == activeOuter);
    final subOptions = (sub?.options ?? const <FilterOption>[])
        .where(
            (option) => option.parent.isEmpty || option.parent == activeOuter)
        .toList(growable: false);
    return Padding(
      padding: const EdgeInsets.only(bottom: 10),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Expanded(
                child: FilmTabs(
                  labels: [for (final option in outerOptions) option.label],
                  selected: outerIndex < 0 ? 0 : outerIndex,
                  onPick: (index) => _pick(outer!, outerOptions[index].id),
                  dense: true,
                  agentPrefix: 'rank.tab',
                ),
              ),
              if (panelGroups.isNotEmpty)
                TextButton.icon(
                  onPressed: () => setState(() => _filtersOpen = !_filtersOpen),
                  style: TextButton.styleFrom(
                    foregroundColor: _filtersOpen ? Film.amber : Film.silverDim,
                    minimumSize: const Size(0, 34),
                    padding: const EdgeInsets.symmetric(horizontal: 8),
                  ),
                  icon: Icon(
                    _filtersOpen ? Icons.close_rounded : Icons.tune_rounded,
                    size: 16,
                  ),
                  label: Text(
                    _filtersOpen ? '收起' : '筛选',
                    style: const TextStyle(fontSize: 13, letterSpacing: 0.4),
                  ),
                ),
            ],
          ),
          if (subOptions.isNotEmpty)
            Padding(
              padding: const EdgeInsets.only(top: 8),
              child: Row(
                children: [
                  Text(
                    outerLabel.isEmpty ? '节目单' : '$outerLabel 节目单',
                    style: Film.body(
                      13,
                      color: Film.silverDim,
                      weight: FontWeight.w500,
                    ),
                  ),
                  const SizedBox(width: 16),
                  Expanded(
                    child: SingleChildScrollView(
                      scrollDirection: Axis.horizontal,
                      child: Row(
                        children: [
                          for (final option in subOptions)
                            Padding(
                              padding: const EdgeInsets.only(right: 18),
                              child: InkWell(
                                onTap: () => _pick(sub!, option.id),
                                child: Container(
                                  padding: const EdgeInsets.only(bottom: 6),
                                  decoration: BoxDecoration(
                                    border: Border(
                                      bottom: BorderSide(
                                        color: subSelected.contains(option.id)
                                            ? Film.amber
                                            : Colors.transparent,
                                      ),
                                    ),
                                  ),
                                  child: Text(
                                    option.label,
                                    style: TextStyle(
                                      fontSize: 14.5,
                                      color: subSelected.contains(option.id)
                                          ? Film.silver
                                          : Film.silverFaint,
                                      fontWeight:
                                          subSelected.contains(option.id)
                                              ? FontWeight.w700
                                              : FontWeight.w400,
                                    ),
                                  ),
                                ),
                              ),
                            ),
                        ],
                      ),
                    ),
                  ),
                ],
              ),
            ),
        ],
      ),
    );
  }

  void _clearFilters() {
    setState(() {
      _selected.removeWhere(
        (key, _) => key != 'outer' && key != 'sub',
      );
    });
    _load(reset: true);
  }
}

class _FilterPanel extends StatelessWidget {
  const _FilterPanel({
    required this.groups,
    required this.selected,
    required this.onPick,
    required this.onClear,
  });

  final List<FilterGroup> groups;
  final Map<String, Set<String>> selected;
  final void Function(FilterGroup group, String value) onPick;
  final VoidCallback onClear;

  @override
  Widget build(BuildContext context) {
    final tokens = AppTokens.of(context);
    return Container(
      padding: const EdgeInsets.fromLTRB(
        AppSpacing.x3,
        AppSpacing.x2,
        AppSpacing.x3,
        AppSpacing.x1,
      ),
      decoration: BoxDecoration(
        color: tokens.colors.surface2.withValues(alpha: 0.55),
        borderRadius: BorderRadius.circular(AppRadius.md),
        border: Border.all(color: tokens.colors.border),
      ),
      child: ConstrainedBox(
        constraints: const BoxConstraints(maxHeight: 230),
        child: ListView(
          shrinkWrap: true,
          padding: EdgeInsets.zero,
          children: [
            for (final group in groups)
              Padding(
                padding: const EdgeInsets.only(bottom: AppSpacing.x2),
                child: Row(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    SizedBox(
                      width: 68,
                      child: Text(
                        group.title,
                        style: TextStyle(
                          fontSize: AppFontSize.xxs,
                          color: tokens.colors.text3,
                        ),
                      ),
                    ),
                    Expanded(
                      child: Wrap(
                        spacing: AppSpacing.x3,
                        runSpacing: AppSpacing.x1,
                        children: [
                          for (final option in group.options)
                            FilterText(
                              label: option.label,
                              selected:
                                  (selected[group.key] ?? const <String>{})
                                      .contains(option.id),
                              onTap: () => onPick(group, option.id),
                            ),
                        ],
                      ),
                    ),
                  ],
                ),
              ),
            Align(
              alignment: Alignment.centerRight,
              child: TextButton(
                onPressed: onClear,
                child: const Text('清空筛选'),
              ),
            ),
          ],
        ),
      ),
    );
  }
}

/// The #1 work as a cinematic cover card: blurred cover, sharp poster, a large
/// ghosted rank numeral and a dark scrim for readable white type.
class _RankCard extends StatefulWidget {
  const _RankCard({
    required this.rank,
    required this.item,
    required this.onTap,
  });

  final int rank;
  final Item item;
  final VoidCallback onTap;

  @override
  State<_RankCard> createState() => _RankCardState();
}

class _RankCardState extends State<_RankCard> {
  bool _hover = false;

  List<Color>? get _metal {
    switch (widget.rank) {
      case 1:
        return const [Color(0xFFF7E3A1), Color(0xFFD4AF37), Color(0xFF8C6420)];
      case 2:
        return const [Color(0xFFF0F3F7), Color(0xFFB9C2CC), Color(0xFF707A85)];
      case 3:
        return const [Color(0xFFEAB48B), Color(0xFFB87445), Color(0xFF6F3D22)];
      default:
        return null;
    }
  }

  @override
  Widget build(BuildContext context) {
    final item = widget.item;
    final score = item.extra['score']?.toString() ?? '';
    final tags =
        item.tags.where((tag) => !RegExp(r'共\s*\d+\s*集').hasMatch(tag)).take(2);
    final meta = [
      if (tags.isNotEmpty) tags.join(' · '),
      if (item.episodeCount > 0) '共 ${item.episodeCount} 集',
    ].join(' · ');
    final metal = _metal;
    final top = metal != null;
    final label = Container(
      height: 28,
      padding: const EdgeInsets.symmetric(horizontal: 8),
      decoration: BoxDecoration(
        color: const Color(0xB3070809),
        border:
            top ? Border(top: BorderSide(color: metal[1], width: 1.2)) : null,
      ),
      child: Row(
        children: [
          Text(
            widget.rank.toString().padLeft(2, '0'),
            style: Film.body(
              12,
              weight: FontWeight.w700,
              color: top ? metal[1] : Film.silver,
            ),
          ),
          if (top) ...[
            const SizedBox(width: 8),
            for (var i = 0; i < 3; i++)
              Container(
                width: 3,
                height: 3,
                margin: const EdgeInsets.only(right: 2),
                color: metal[1].withValues(alpha: 0.62),
              ),
          ],
          const Spacer(),
          if (score.isNotEmpty)
            Text(
              '$score 分',
              style: Film.body(
                10.5,
                weight: FontWeight.w600,
                color: Film.silver.withValues(alpha: 0.82),
              ),
            ),
        ],
      ),
    );

    final cover = CoverImage(
      url: item.cover,
      seed: item.title,
      fit: BoxFit.cover,
      decodeWidth: 520,
    );
    final poster = top
        ? Container(
            decoration: BoxDecoration(
              gradient: LinearGradient(
                begin: Alignment.topLeft,
                end: Alignment.bottomRight,
                colors: _hover
                    ? metal
                    : [for (final c in metal) c.withValues(alpha: 0.9)],
              ),
              boxShadow: [
                BoxShadow(
                  color: metal[1].withValues(alpha: _hover ? 0.28 : 0.14),
                  blurRadius: _hover ? 22 : 14,
                  spreadRadius: -2,
                ),
              ],
            ),
            padding: const EdgeInsets.all(3),
            child: Container(
              color: const Color(0xFF0A0B0B),
              padding: const EdgeInsets.all(2),
              child: Stack(
                fit: StackFit.expand,
                children: [
                  cover,
                  IgnorePointer(
                    child: CustomPaint(
                      painter: _AwardFramePainter(color: metal[1]),
                    ),
                  ),
                  Positioned(
                    left: 0,
                    right: 0,
                    bottom: 0,
                    child: label,
                  ),
                ],
              ),
            ),
          )
        : Container(
            decoration: BoxDecoration(
              border: Border.all(
                color:
                    _hover ? Film.amber.withValues(alpha: 0.55) : Film.hairline,
              ),
            ),
            clipBehavior: Clip.hardEdge,
            child: Stack(
              fit: StackFit.expand,
              children: [
                cover,
                Positioned(left: 0, right: 0, bottom: 0, child: label),
              ],
            ),
          );

    return MouseRegion(
      cursor: SystemMouseCursors.click,
      onEnter: (_) => setState(() => _hover = true),
      onExit: (_) => setState(() => _hover = false),
      child: GestureDetector(
        onTap: widget.onTap,
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Expanded(child: poster),
            const SizedBox(height: 7),
            Text(
              item.title,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: Film.body(
                15.5,
                weight: FontWeight.w600,
                color: _hover ? Film.silver : Film.silverDim,
              ),
            ),
            if (meta.isNotEmpty)
              Padding(
                padding: const EdgeInsets.only(top: 2),
                child: Text(
                  meta,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: Film.body(
                    11,
                    weight: FontWeight.w400,
                    color: Film.silverFaint,
                  ),
                ),
              ),
          ],
        ),
      ),
    );
  }
}

/// Art-deco award frame: stepped corner brackets, a top diamond medallion and
/// a thin rule. Drawn around the poster, never over its centre.
class _AwardFramePainter extends CustomPainter {
  const _AwardFramePainter({required this.color});

  final Color color;

  @override
  void paint(Canvas canvas, Size size) {
    final line = Paint()
      ..color = color.withValues(alpha: 0.9)
      ..strokeWidth = 1.2
      ..style = PaintingStyle.stroke;

    void corner(double x, double y, double sx, double sy) {
      final path = Path()
        ..moveTo(x, y + 16 * sy)
        ..lineTo(x, y)
        ..lineTo(x + 16 * sx, y)
        ..moveTo(x, y + 8 * sy)
        ..lineTo(x + 8 * sx, y);
      canvas.drawPath(path, line);
    }

    corner(5, 5, 1, 1);
    corner(size.width - 5, 5, -1, 1);
    corner(5, size.height - 5, 1, -1);
    corner(size.width - 5, size.height - 5, -1, -1);

    final cx = size.width / 2;
    final diamond = Path()
      ..moveTo(cx, 3)
      ..lineTo(cx + 4, 7)
      ..lineTo(cx, 11)
      ..lineTo(cx - 4, 7)
      ..close();
    canvas.drawPath(diamond, Paint()..color = color);
    canvas.drawLine(Offset(cx - 34, 7), Offset(cx - 9, 7), line);
    canvas.drawLine(Offset(cx + 9, 7), Offset(cx + 34, 7), line);
    canvas.drawLine(
      Offset(cx - 14, size.height - 5),
      Offset(cx + 14, size.height - 5),
      line,
    );
  }

  @override
  bool shouldRepaint(covariant _AwardFramePainter oldDelegate) =>
      oldDelegate.color != color;
}

class _RankCardSkeleton extends StatelessWidget {
  const _RankCardSkeleton();

  @override
  Widget build(BuildContext context) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Expanded(
          child: Container(
            decoration: BoxDecoration(
              color: Colors.white.withValues(alpha: 0.025),
              border: Border.all(color: Film.hairline),
            ),
            clipBehavior: Clip.hardEdge,
            child: Stack(
              fit: StackFit.expand,
              children: [
                Positioned(
                  left: 0,
                  right: 0,
                  bottom: 0,
                  child: Container(
                    height: 28,
                    padding: const EdgeInsets.symmetric(horizontal: 8),
                    color: const Color(0x4D070809),
                    child: Row(
                      children: [
                        Container(
                          width: 18,
                          height: 8,
                          color: Film.hairline,
                        ),
                        const Spacer(),
                        Container(
                          width: 32,
                          height: 8,
                          color: Film.hairline,
                        ),
                      ],
                    ),
                  ),
                ),
              ],
            ),
          ),
        ),
        const SizedBox(height: 8),
        Container(height: 11, color: Film.hairline),
        const SizedBox(height: 6),
        SizedBox(width: 84, child: Container(height: 8, color: Film.hairline)),
      ],
    );
  }
}

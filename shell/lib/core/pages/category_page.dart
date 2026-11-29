import 'package:flutter/material.dart';

import '../../app/app_scope.dart';
import '../../l10n/strings.dart';
import '../agent_bridge/agent_probe.dart';
import '../gateway/gateway_errors.dart';
import '../gateway/source_api.dart';
import '../renderer/page_registry.dart';
import '../sp/models.dart';
import 'common.dart';
import 'list_page_cache.dart';
import 'loading.dart';
import 'navigation.dart';
import '../widgets/fade_in.dart';
import '../widgets/film.dart';

/// 分类: the landpage selector rows (体裁 / 主题 / 设定 / 背景 / 排序 / 受众 / 上新时间).
class CategoryPage extends StatefulWidget {
  const CategoryPage({super.key, required this.ctx});

  final PageContext ctx;

  @override
  State<CategoryPage> createState() => _CategoryPageState();
}

class _CategoryPageState extends State<CategoryPage> {
  final Map<String, Set<String>> _selected = {};
  final List<Item> _items = [];
  final ScrollController _scroll = ScrollController();
  List<FilterGroup> _groups = const [];
  String _next = '';
  bool _metaLoading = true;
  bool _metaFailed = false;
  bool _filtersOpen = false;
  bool _initialTagsApplied = false;
  bool _started = false;
  bool _loading = true;
  bool _loadingMore = false;
  String? _error;
  int _epoch = 0;

  /// Channel/category id carried by the navigation item (`params.tags`).
  /// Passed to the source as `tag`, so 电影/剧集/综艺… load different lists.
  String _tag = '';

  @override
  void didUpdateWidget(covariant CategoryPage oldWidget) {
    super.didUpdateWidget(oldWidget);
    final next = (widget.ctx.params['tags'] ?? '').trim();
    if (next == _tag) return;
    _tag = next;
    _selected.clear();
    _load(reset: true);
    _loadMeta();
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    if (_started) return;
    _started = true;
    _tag = (widget.ctx.params['tags'] ?? '').trim();
    // Paint the grid as it was left. A fresh snapshot skips the request
    // entirely; an old one refreshes quietly underneath the painted cards.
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
      final groups = cached.extra['groups'];
      if (groups is List<FilterGroup> && groups.isNotEmpty) {
        _groups = groups;
        _metaLoading = false;
      }
      _loading = false;
      // Session cache: loaded once per app run; filters re-query on demand.
      if (groups is! List<FilterGroup> || groups.isEmpty) _loadMeta();
      // No automatic top-up after a cache restore; scrolling pages it in.
      return;
    }
    // Content first: the filter panel can arrive (or fail) independently.
    _load(reset: true);
    _loadMeta();
    WidgetsBinding.instance.addPostFrameCallback((_) => _fillIfNeeded());
  }

  String get _cacheKey {
    final api = _api;
    return 'category:${api?.sourceId ?? widget.ctx.sourceId}:$_tag:initial';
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
          if (_groups.isNotEmpty) 'groups': _groups,
        },
      ),
    );
  }

  /// A short first page can leave the grid unscrollable, which would stop the
  /// waterfall before page 2. Pull one more page while there is nothing to
  /// scroll.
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
    if (index < _items.length ~/ 2) return;
    WidgetsBinding.instance.addPostFrameCallback((_) => _load());
  }

  @override
  void dispose() {
    _saveCache();
    _scroll.dispose();
    super.dispose();
  }

  SourceApi? get _api => AppScope.controllerOf(context).sourceApi;

  Future<void> _loadMeta() async {
    final api = _api;
    if (api == null) return;
    setState(() {
      _metaLoading = true;
      _metaFailed = false;
    });
    // The selector endpoint is the flakiest upstream request; retry once
    // before showing a retry affordance.
    for (var attempt = 0; attempt < 2; attempt++) {
      try {
        final groups = await api.categoryMeta(tag: _tag);
        if (!mounted) return;
        setState(() {
          _groups = groups;
          _metaLoading = false;
          _metaFailed = groups.isEmpty;
        });
        _applyInitialTags();
        return;
      } on Object {
        if (attempt == 0) {
          await Future<void>.delayed(const Duration(milliseconds: 250));
        }
      }
    }
    if (!mounted) return;
    setState(() {
      _metaLoading = false;
      _metaFailed = true;
    });
  }

  /// Detail-page category chips pass human labels ("爱情"), not selector ids.
  /// Resolve them against the cloud panel so the filter is a real id.
  void _applyInitialTags() {
    if (_initialTagsApplied) return;
    _initialTagsApplied = true;
    final raw = widget.ctx.params['tags'] ?? '';
    final labels = raw
        .split(',')
        .map((value) => value.trim())
        .where((value) => value.isNotEmpty)
        .toList(growable: false);
    if (labels.isEmpty) return;
    var matched = false;
    for (final label in labels) {
      for (final group in _groups) {
        for (final option in group.options) {
          if (option.label != label) continue;
          final active = _selected.putIfAbsent(group.key, () => <String>{});
          if (!group.multi) active.clear();
          active.add(option.id);
          matched = true;
          break;
        }
      }
    }
    if (matched) {
      // The label resolved into a selector id; do not also send it as a
      // channel tag.
      _tag = '';
      _load(reset: true);
    }
  }

  String _join(String key) => (_selected[key] ?? const <String>{}).join(',');

  Future<void> _load({bool reset = false}) async {
    final api = _api;
    if (api == null) return;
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
      final page = await api.category(
        tag: _tag,
        genre: _join('genre'),
        theme: _join('category_dim_theme'),
        role: _join('category_dim_role'),
        epoch: _join('category_dim_epoch'),
        sort: _join('sort'),
        gender: _join('gender'),
        onlineTime: _join('online_time'),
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
        _error = describeGatewayError(error);
        _loading = false;
        _loadingMore = false;
      });
    }
  }

  void _toggle(FilterGroup group, FilterOption option) {
    final active = _selected[group.key] ?? <String>{};
    setState(() {
      if (group.multi) {
        if (active.contains(option.id)) {
          active.remove(option.id);
        } else {
          active.add(option.id);
        }
      } else {
        active
          ..clear()
          ..add(option.id);
      }
      _selected[group.key] = active;
    });
    _load(reset: true);
  }

  @override
  Widget build(BuildContext context) {
    final api = _api;
    if (api == null) {
      return const StatePanel(
        icon: Icons.category_outlined,
        title: AppStrings.emptyTitle,
        body: AppStrings.emptyBody,
      );
    }
    final content = _content(api);
    final active = _activeFilters;
    final showFilters = _metaLoading || _groups.isNotEmpty;
    return _catalogShell(
      Column(
        children: [
          if (showFilters)
            _FilterBar(
              open: _filtersOpen,
              loading: _metaLoading,
              failed: _metaFailed,
              active: active,
              total: _items.length,
              hasNext: _next.isNotEmpty,
              onToggle: () => setState(() => _filtersOpen = !_filtersOpen),
              onClear: _clearFilters,
              onRemove: _toggle,
              onRetry: _loadMeta,
            ),
          if (showFilters && _filtersOpen && _groups.isNotEmpty)
            _CategoryFilterPanel(
              groups: _groups,
              selected: _selected,
              onToggle: _toggle,
            ),
          const SizedBox(height: 12),
          Expanded(
            child: FadeIn(
              key: ValueKey(_contentPhase),
              child: content,
            ),
          ),
        ],
      ),
    );
  }

  Widget _catalogShell(Widget child) {
    final wide = MediaQuery.sizeOf(context).width >= 900;
    return Padding(
      padding: EdgeInsets.fromLTRB(
        wide ? 48 : 20,
        wide ? 16 : 58,
        wide ? 48 : 20,
        0,
      ),
      child: child,
    );
  }

  List<({FilterGroup group, FilterOption option})> get _activeFilters {
    final out = <({FilterGroup group, FilterOption option})>[];
    for (final group in _groups) {
      final ids = _selected[group.key];
      if (ids == null || ids.isEmpty) continue;
      for (final option in group.options) {
        if (ids.contains(option.id)) out.add((group: group, option: option));
      }
    }
    return out;
  }

  void _clearFilters() {
    setState(() => _selected.clear());
    _load(reset: true);
  }

  String get _contentPhase => '$_loading|${_error != null}|${_items.isEmpty}';

  Widget _content(SourceApi api) {
    if (_loading) return const LoadingView(skeleton: SkeletonGrid());
    if (_error != null && _items.isEmpty) {
      return StatePanel(
        icon: Icons.error_outline,
        title: AppStrings.errorTitle,
        body: _error!,
        action: FilledButton(
          onPressed: () => _load(reset: true),
          child: const Text(AppStrings.retry),
        ),
      );
    }
    if (_items.isEmpty) {
      return StatePanel(
        icon: Icons.category_outlined,
        title: AppStrings.emptyTitle,
        body: _selected.isEmpty ? null : '当前筛选组合可能过窄，减少一个条件再试试。',
        action: _selected.isEmpty
            ? null
            : OutlinedButton.icon(
                onPressed: _clearFilters,
                icon: const Icon(Icons.filter_alt_off_outlined, size: 16),
                label: const Text('清空筛选'),
              ),
      );
    }
    final wide = MediaQuery.sizeOf(context).width >= 900;
    return NotificationListener<ScrollNotification>(
      onNotification: (notification) {
        if (notification.metrics.extentAfter < 600) _load();
        return false;
      },
      child: GridView.builder(
        controller: _scroll,
        padding: const EdgeInsets.only(bottom: 24),
        gridDelegate: SliverGridDelegateWithMaxCrossAxisExtent(
          maxCrossAxisExtent: wide ? 220 : 170,
          childAspectRatio: 0.62,
          mainAxisSpacing: wide ? 20 : 14,
          crossAxisSpacing: wide ? 16 : 10,
        ),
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
            id: 'category.card.${item.id}',
            label: item.title,
            child: FilmPosterFrame(
              cover: item.cover,
              title: item.title,
              meta: item.episodeCount > 0 ? '全 ${item.episodeCount} 集' : '作品',
              onTap: () => openDetail(context, api, item),
            ),
          );
        },
      ),
    );
  }
}

/// Left catalogue rail: every cloud filter dimension as text options. No
/// rounded chip wall and no fixed-height panel with empty space.
class _FilterBar extends StatelessWidget {
  const _FilterBar({
    required this.open,
    required this.loading,
    required this.failed,
    required this.active,
    required this.total,
    required this.hasNext,
    required this.onToggle,
    required this.onClear,
    required this.onRemove,
    required this.onRetry,
  });

  final bool open;
  final bool loading;
  final bool failed;
  final List<({FilterGroup group, FilterOption option})> active;
  final int total;
  final bool hasNext;
  final VoidCallback onToggle;
  final VoidCallback onClear;
  final void Function(FilterGroup group, FilterOption option) onRemove;
  final VoidCallback onRetry;

  @override
  Widget build(BuildContext context) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Row(
          children: [
            _FilterButton(
              open: open,
              loading: loading,
              count: active.length,
              onTap: loading ? null : onToggle,
            ),
            if (failed) ...[
              const SizedBox(width: 12),
              Text(
                '筛选项加载失败',
                style: Film.body(12.5, color: Film.silverDim),
              ),
              _TextAction(label: '重试', onTap: onRetry),
            ],
            const Spacer(),
            Text(
              '$total${hasNext ? '+' : ''} 部',
              style: Film.body(
                12.5,
                weight: FontWeight.w500,
                color: Film.silverFaint,
              ),
            ),
          ],
        ),
        if (active.isNotEmpty) ...[
          const SizedBox(height: 10),
          Row(
            children: [
              Expanded(
                child: SingleChildScrollView(
                  scrollDirection: Axis.horizontal,
                  child: Row(
                    children: [
                      for (var i = 0; i < active.length; i++) ...[
                        if (i > 0) const SizedBox(width: 7),
                        _ActiveFilterTag(
                          label:
                              '${active[i].group.title} · ${active[i].option.label}',
                          onRemove: () =>
                              onRemove(active[i].group, active[i].option),
                        ),
                      ],
                    ],
                  ),
                ),
              ),
              const SizedBox(width: 10),
              _TextAction(label: '清空', onTap: onClear),
            ],
          ),
        ],
      ],
    );
  }
}

class _FilterButton extends StatelessWidget {
  const _FilterButton({
    required this.open,
    required this.loading,
    required this.count,
    required this.onTap,
  });

  final bool open;
  final bool loading;
  final int count;
  final VoidCallback? onTap;

  @override
  Widget build(BuildContext context) {
    return InkWell(
      onTap: onTap,
      hoverColor: Colors.transparent,
      splashColor: Colors.transparent,
      child: AnimatedContainer(
        duration: const Duration(milliseconds: 140),
        height: 42,
        padding: const EdgeInsets.symmetric(horizontal: 14),
        decoration: BoxDecoration(
          color: open ? Film.silver : const Color(0x33070809),
          border: Border.all(
            color: open ? Film.silver : Film.hairlineStrong,
          ),
        ),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            Icon(
              open ? Icons.close_rounded : Icons.tune_rounded,
              size: 17,
              color: open ? Film.ink : Film.silver,
            ),
            const SizedBox(width: 8),
            Text(
              '筛选',
              style: Film.body(
                14,
                weight: FontWeight.w600,
                color: open ? Film.ink : Film.silver,
              ),
            ),
            if (loading) ...[
              const SizedBox(width: 8),
              SizedBox(
                width: 12,
                height: 12,
                child: CircularProgressIndicator(
                  strokeWidth: 1.5,
                  color: open ? Film.ink : Film.amber,
                ),
              ),
            ] else if (count > 0) ...[
              const SizedBox(width: 8),
              Container(
                constraints: const BoxConstraints(minWidth: 19),
                height: 19,
                alignment: Alignment.center,
                color: open ? Film.ink : Film.amber,
                child: Text(
                  '$count',
                  style: Film.body(
                    10.5,
                    weight: FontWeight.w700,
                    color: open ? Film.silver : Film.ink,
                  ),
                ),
              ),
            ],
          ],
        ),
      ),
    );
  }
}

class _ActiveFilterTag extends StatelessWidget {
  const _ActiveFilterTag({required this.label, required this.onRemove});

  final String label;
  final VoidCallback onRemove;

  @override
  Widget build(BuildContext context) {
    return InkWell(
      onTap: onRemove,
      hoverColor: Colors.transparent,
      splashColor: Colors.transparent,
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 9, vertical: 6),
        decoration: BoxDecoration(
          color: const Color(0x1AF0B45A),
          border: Border.all(color: Film.amber.withValues(alpha: 0.42)),
        ),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            Text(
              label,
              style: Film.body(
                12.5,
                weight: FontWeight.w500,
                color: Film.silver,
              ),
            ),
            const SizedBox(width: 6),
            Icon(
              Icons.close_rounded,
              size: 12,
              color: Film.silverFaint,
            ),
          ],
        ),
      ),
    );
  }
}

class _TextAction extends StatelessWidget {
  const _TextAction({required this.label, required this.onTap});

  final String label;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    return InkWell(
      onTap: onTap,
      hoverColor: Colors.transparent,
      splashColor: Colors.transparent,
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 6),
        child: Text(
          label,
          style: Film.body(
            12.5,
            weight: FontWeight.w500,
            color: Film.silverDim,
          ),
        ),
      ),
    );
  }
}

class _CategoryFilterPanel extends StatelessWidget {
  const _CategoryFilterPanel({
    required this.groups,
    required this.selected,
    required this.onToggle,
  });

  final List<FilterGroup> groups;
  final Map<String, Set<String>> selected;
  final void Function(FilterGroup group, FilterOption option) onToggle;

  @override
  Widget build(BuildContext context) {
    final wide = MediaQuery.sizeOf(context).width >= 900;
    final maxHeight = MediaQuery.sizeOf(context).height * 0.42;
    return Container(
      margin: const EdgeInsets.only(top: 10),
      padding: const EdgeInsets.fromLTRB(14, 8, 14, 10),
      decoration: BoxDecoration(
        color: const Color(0x3D070809),
        border: Border.all(color: Film.hairline),
      ),
      child: ConstrainedBox(
        constraints: BoxConstraints(maxHeight: maxHeight.clamp(180.0, 320.0)),
        child: SingleChildScrollView(
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              for (final group in groups)
                Padding(
                  padding: const EdgeInsets.symmetric(vertical: 3),
                  child: Row(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      SizedBox(
                        width: wide ? 88 : 68,
                        child: Padding(
                          padding: const EdgeInsets.only(top: 6),
                          child: Text(
                            group.title,
                            maxLines: 2,
                            overflow: TextOverflow.ellipsis,
                            style: Film.body(
                              13.5,
                              weight: FontWeight.w600,
                              color: Film.silverDim,
                            ),
                          ),
                        ),
                      ),
                      Expanded(
                        child: SingleChildScrollView(
                          scrollDirection: Axis.horizontal,
                          child: Row(
                            children: [
                              for (final option in group.options)
                                _FilterOptionKey(
                                  label: option.label,
                                  selected:
                                      (selected[group.key] ?? const <String>{})
                                          .contains(option.id),
                                  onTap: () => onToggle(group, option),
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
        ),
      ),
    );
  }
}

class _FilterOptionKey extends StatelessWidget {
  const _FilterOptionKey({
    required this.label,
    required this.selected,
    required this.onTap,
  });

  final String label;
  final bool selected;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    return InkWell(
      onTap: onTap,
      hoverColor: Colors.transparent,
      splashColor: Colors.transparent,
      child: AnimatedContainer(
        duration: const Duration(milliseconds: 120),
        margin: const EdgeInsets.only(right: 6),
        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
        decoration: BoxDecoration(
          color: selected ? Film.silver : Colors.transparent,
          border: selected
              ? null
              : Border(bottom: BorderSide(color: Film.hairline)),
        ),
        child: Text(
          label,
          style: Film.body(
            14,
            weight: selected ? FontWeight.w600 : FontWeight.w400,
            color: selected ? Film.ink : Film.silverDim,
          ),
        ),
      ),
    );
  }
}

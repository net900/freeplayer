import 'dart:async';

import 'package:flutter/material.dart';

import '../../app/app_scope.dart';
import '../../l10n/strings.dart';
import '../agent_bridge/agent_probe.dart';
import '../gateway/source_api.dart';
import '../library/search_history.dart';
import '../renderer/page_registry.dart';
import '../storage/local_store.dart';
import '../storage/paths.dart';
import '../sp/models.dart';
import '../widgets/console.dart';
import '../widgets/cover_image.dart';
import '../widgets/fade_in.dart';
import 'common.dart';
import 'navigation.dart';
import 'page_title.dart';

class SearchPage extends StatefulWidget {
  const SearchPage({super.key, this.initialQuery = '', this.ctx});

  final String initialQuery;
  final PageContext? ctx;

  @override
  State<SearchPage> createState() => _SearchPageState();
}

class _SearchPageState extends State<SearchPage> {
  late final TextEditingController _controller;
  final FocusNode _focusNode = FocusNode(debugLabel: 'search');
  Timer? _suggestDebounce;
  String _query = '';
  int _searchEpoch = 0;
  int _suggestEpoch = 0;
  int _tab = 11;
  bool _didInit = false;
  bool _suggestLoading = false;
  SuggestResult _suggestions = const SuggestResult();
  bool _showSuggestions = false;
  SearchHistory? _history;
  List<String> _recent = const [];
  final Map<String, SuggestResult> _suggestCache = {};

  @override
  void initState() {
    super.initState();
    _controller = TextEditingController(text: widget.initialQuery);
    AgentProbes.push(_agentProbe);
  }

  late final _SearchAgentProbe _agentProbe = _SearchAgentProbe(this);

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    if (_didInit) return;
    _didInit = true;
    // History belongs to one source: the same box under another source shows
    // what was searched there, not a mix of everything.
    _history = SearchHistory(
      LocalStore(appDataFile('search_history.json')),
      scope: AppScope.controllerOf(context).activeSourceId,
    );
    unawaited(_loadRecent());
    final initial = widget.initialQuery.trim();
    if (initial.isNotEmpty) {
      _query = initial;
    }
  }

  @override
  void dispose() {
    AgentProbes.remove(_agentProbe);
    _suggestDebounce?.cancel();
    _focusNode.dispose();
    _controller.dispose();
    super.dispose();
  }

  Future<void> _loadRecent() async {
    final history = _history;
    if (history == null) return;
    try {
      final list = await history.load();
      if (mounted) setState(() => _recent = list);
    } on Object {
      // History is a convenience; the field still works without it.
    }
  }

  Future<void> _remember(String query) async {
    if (query.isEmpty) return;
    final history = _history;
    if (history == null) return;
    try {
      final list = await history.add(query);
      if (mounted) setState(() => _recent = list);
    } on Object {
      // Ignore storage errors.
    }
  }

  Future<void> _removeRecent(String query) async {
    final list = await _history?.remove(query);
    if (mounted && list != null) setState(() => _recent = list);
  }

  Future<void> _clearRecent() async {
    final list = await _history?.clear();
    if (mounted && list != null) setState(() => _recent = list);
  }

  void _onChanged(String value) {
    final query = value.trim();
    _suggestDebounce?.cancel();
    if (query.isEmpty) {
      _suggestEpoch++;
      setState(() {
        _suggestions = const SuggestResult();
        _showSuggestions = false;
        _suggestLoading = false;
        _query = '';
      });
      return;
    }
    setState(() => _showSuggestions = true);
    _suggestDebounce = Timer(const Duration(milliseconds: 140), () {
      _loadSuggestions(query);
    });
  }

  Future<void> _loadSuggestions(String query) async {
    final api = _api;
    if (api == null || query.isEmpty) return;
    final epoch = ++_suggestEpoch;
    final cached = _suggestCache[query];
    if (cached != null) {
      if (mounted && _controller.text.trim() == query) {
        setState(() {
          _suggestions = cached;
          _suggestLoading = false;
        });
      }
      return;
    }
    if (mounted) setState(() => _suggestLoading = true);
    try {
      final result = await api.suggest(query, limit: 10);
      // Latest request wins: a slow response for "AAAA" must never replace
      // the results for "AAAAB", even if the text happens to match again.
      if (!mounted ||
          epoch != _suggestEpoch ||
          _controller.text.trim() != query) {
        return;
      }
      _suggestCache[query] = result;
      if (_suggestCache.length > 40) {
        _suggestCache.remove(_suggestCache.keys.first);
      }
      setState(() {
        _suggestions = result;
        _suggestLoading = false;
      });
    } on Object {
      if (!mounted || epoch != _suggestEpoch) return;
      setState(() => _suggestLoading = false);
    }
  }

  void _search(String query, {bool force = false}) {
    if (!mounted) return;
    if (query == _query && !force) return;
    if (force) unawaited(_remember(query));
    setState(() {
      _query = query;
      // Auto-search keeps the suggestion strip visible; only an explicit
      // submit / suggestion tap hides it.
      if (force) {
        _showSuggestions = false;
        _searchEpoch++;
      }
    });
  }

  void _pickSuggestion(String word) {
    _controller.text = word;
    _controller.selection =
        TextSelection.collapsed(offset: _controller.text.length);
    _search(word.trim(), force: true);
    _focusNode.unfocus();
  }

  void _runSearch() {
    final text = _controller.text.trim();
    if (text.isEmpty) {
      _focusNode.requestFocus();
      return;
    }
    _search(text, force: true);
    _focusNode.unfocus();
  }

  /// Probe entry point: [setState] is protected.
  void _agentSetTab(int value) {
    if (!mounted || _tab == value) return;
    setState(() => _tab = value);
  }

  SourceApi? get _api => AppScope.controllerOf(context).sourceApi;

  @override
  Widget build(BuildContext context) {
    final api = _api;
    final wide = MediaQuery.sizeOf(context).width >= 900;
    final tabIndex = _tab == 29 ? 1 : (_tab == 30 ? 2 : 0);
    final body = api == null
        ? const _Unavailable()
        : _showSuggestions
            ? _suggestionView(wide)
            : _query.isEmpty
                ? _historyView(wide)
                : _results(api);
    return PageTitleBinding(
      title: _query.isEmpty ? AppStrings.search : _query,
      child: Padding(
        padding: EdgeInsets.fromLTRB(
          wide ? 48 : 18,
          wide ? 18 : 58,
          wide ? 48 : 18,
          0,
        ),
        child: GestureDetector(
          behavior: HitTestBehavior.translucent,
          onTap: () {
            if (_focusNode.hasFocus) _focusNode.unfocus();
          },
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              _queryLine(wide),
              if (!_showSuggestions && _query.isNotEmpty) ...[
                SizedBox(height: wide ? 14 : 10),
                _tabs(tabIndex),
              ],
              SizedBox(height: wide ? 14 : 12),
              Expanded(
                child: FadeIn(
                  key: ValueKey(
                    '${api == null}|$_showSuggestions|$_query|$_tab',
                  ),
                  child: body,
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _queryLine(bool wide) {
    return ListenableBuilder(
      listenable: _focusNode,
      builder: (context, _) {
        final focused = _focusNode.hasFocus;
        final canSearch = _controller.text.trim().isNotEmpty;
        return Container(
          padding: const EdgeInsets.only(bottom: 10),
          decoration: BoxDecoration(
            border: Border(
              bottom: BorderSide(
                color: focused ? Console.signal : Console.line,
                width: focused ? 2 : 1,
              ),
            ),
          ),
          child: Row(
            crossAxisAlignment: CrossAxisAlignment.end,
            children: [
              Padding(
                padding: EdgeInsets.only(bottom: wide ? 6 : 4),
                child: Text(
                  '检索',
                  style: Console.sans(
                    9,
                    color: focused ? Console.signal : Console.fog,
                    weight: FontWeight.w500,
                    letterSpacing: 0.8,
                  ),
                ),
              ),
              SizedBox(width: wide ? 18 : 12),
              Expanded(
                child: AgentTarget(
                  id: 'search.input',
                  label: AppStrings.searchHint,
                  child: TextField(
                    controller: _controller,
                    focusNode: _focusNode,
                    onChanged: _onChanged,
                    onSubmitted: (_) => _runSearch(),
                    textInputAction: TextInputAction.search,
                    cursorColor: Console.signal,
                    cursorWidth: 2,
                    style: Console.sans(
                      wide ? 24 : 18,
                      weight: FontWeight.w400,
                      letterSpacing: wide ? -0.2 : -0.1,
                      height: 1.2,
                    ),
                    decoration: InputDecoration(
                      isDense: true,
                      filled: false,
                      border: InputBorder.none,
                      enabledBorder: InputBorder.none,
                      focusedBorder: InputBorder.none,
                      contentPadding: EdgeInsets.zero,
                      hintText: AppStrings.searchHint,
                      hintStyle: Console.sans(
                        wide ? 24 : 18,
                        weight: FontWeight.w400,
                        color: Console.faint,
                        letterSpacing: wide ? -0.2 : -0.1,
                        height: 1.2,
                      ),
                    ),
                  ),
                ),
              ),
              if (_controller.text.isNotEmpty)
                AgentTarget(
                  id: 'search.clear',
                  label: '清空',
                  child: IconButton(
                    tooltip: '清空',
                    onPressed: () {
                      _controller.clear();
                      _suggestDebounce?.cancel();
                      _suggestEpoch++;
                      setState(() {
                        _query = '';
                        _suggestions = const SuggestResult();
                        _showSuggestions = false;
                        _suggestLoading = false;
                      });
                    },
                    color: Console.faint,
                    iconSize: 16,
                    padding: EdgeInsets.zero,
                    constraints: const BoxConstraints.tightFor(
                      width: 30,
                      height: 30,
                    ),
                    icon: const Icon(Icons.close_rounded),
                  ),
                ),
              const SizedBox(width: 6),
              AgentTarget(
                id: 'search.submit',
                label: '搜索',
                child: ConsoleKey(
                  label: '搜索',
                  icon: Icons.arrow_forward_rounded,
                  filled: canSearch,
                  height: wide ? 38 : 36,
                  enabled: canSearch,
                  onTap: canSearch ? _runSearch : null,
                ),
              ),
            ],
          ),
        );
      },
    );
  }

  Widget _tabs(int selected) {
    const labels = ['综合', '剧集', '视频'];
    const values = [11, 29, 30];
    return Row(
      children: [
        for (var i = 0; i < labels.length; i++)
          AgentTarget(
            id: 'search.tab.$i',
            label: labels[i],
            child: _IndexTab(
              index: i + 1,
              label: labels[i],
              selected: selected == i,
              onTap: () => setState(() => _tab = values[i]),
            ),
          ),
      ],
    );
  }

  Widget _historyView(bool wide) {
    if (_recent.isEmpty) return const _IndexEmpty();
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        _SectionHeader(
          label: '最近搜索',
          count: _recent.length,
          trailing: _PlainKey(label: '清空', onTap: _clearRecent),
        ),
        SizedBox(height: wide ? 8 : 6),
        Expanded(
          child: ListView.builder(
            padding: EdgeInsets.zero,
            itemCount: _recent.length,
            itemBuilder: (context, index) => _HistoryRow(
              index: index,
              label: _recent[index],
              wide: wide,
              onTap: () => _pickSuggestion(_recent[index]),
              onDelete: () => _removeRecent(_recent[index]),
            ),
          ),
        ),
      ],
    );
  }

  Widget _suggestionView(bool wide) {
    final words = _suggestions.words.take(10).toList(growable: false);
    final items = _suggestions.items.take(10).toList(growable: false);
    if (words.isEmpty && items.isEmpty) {
      return _SuggestEmpty(
          query: _controller.text.trim(), onSearch: _runSearch);
    }
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        _SectionHeader(
          label: '联想',
          count: words.length + items.length,
          trailing: _suggestLoading ? const _Scanning() : null,
        ),
        if (_suggestLoading)
          const Padding(
            padding: EdgeInsets.only(top: 6),
            child: LinearProgressIndicator(
              minHeight: 1.5,
              color: Console.signal,
              backgroundColor: Colors.transparent,
            ),
          ),
        if (words.isNotEmpty) ...[
          const SizedBox(height: 10),
          Wrap(
            spacing: 14,
            runSpacing: 7,
            children: [
              for (final word in words)
                _WordKey(label: word, onTap: () => _pickSuggestion(word)),
            ],
          ),
        ],
        SizedBox(height: wide ? 12 : 8),
        Expanded(
          child: items.isEmpty
              ? const SizedBox.shrink()
              : ListView.builder(
                  padding: EdgeInsets.zero,
                  itemCount: items.length,
                  itemBuilder: (context, index) => _SuggestionRow(
                    index: index,
                    item: items[index],
                    wide: wide,
                    onTap: () => _pickSuggestion(items[index].title),
                  ),
                ),
        ),
      ],
    );
  }

  Widget _results(SourceApi api) {
    return _SearchResults(
      key: ValueKey('$_query-$_searchEpoch-$_tab'),
      api: api,
      query: _query,
      tabType: _tab,
    );
  }
}

/// One query's ledger with its own cursor, so searching again never reuses
/// the previous list or scroll position.
class _SearchResults extends StatefulWidget {
  const _SearchResults({
    super.key,
    required this.api,
    required this.query,
    required this.tabType,
  });

  final SourceApi api;
  final String query;
  final int tabType;

  @override
  State<_SearchResults> createState() => _SearchResultsState();
}

class _SearchResultsState extends State<_SearchResults> {
  final List<Item> _items = [];
  final ScrollController _scroll = ScrollController();
  String _next = '';
  bool _loading = true;
  bool _loadingMore = false;
  String? _error;
  int _epoch = 0;

  @override
  void initState() {
    super.initState();
    _load(reset: true);
  }

  @override
  void dispose() {
    _scroll.dispose();
    super.dispose();
  }

  Future<void> _load({bool reset = false}) async {
    if (!reset && (_loadingMore || _next.isEmpty)) return;
    final epoch = ++_epoch;
    setState(() {
      if (reset) {
        _items.clear();
        _next = '';
        _error = null;
        _loading = true;
      } else {
        _loadingMore = true;
      }
    });
    try {
      final page = await widget.api.search(
        widget.query,
        cursor: reset ? '' : _next,
        limit: 20,
        tabType: widget.tabType,
      );
      if (!mounted || epoch != _epoch) return;
      final seen = _items.map((item) => item.id).toSet();
      setState(() {
        _items.addAll(page.items.where((item) => !seen.contains(item.id)));
        _next = page.next;
        _loading = false;
        _loadingMore = false;
      });
    } on Object catch (error) {
      if (!mounted || epoch != _epoch) return;
      setState(() {
        _error = error.toString();
        _loading = false;
        _loadingMore = false;
      });
    }
  }

  bool _onScroll(ScrollNotification notification) {
    if (notification.metrics.extentAfter < 500) _load();
    return false;
  }

  @override
  Widget build(BuildContext context) {
    final wide = MediaQuery.sizeOf(context).width >= 900;
    if (_loading) {
      return Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          const _SectionHeader(label: '检索结果', count: null),
          const SizedBox(height: 8),
          Expanded(
            child: ListView.builder(
              padding: EdgeInsets.zero,
              itemCount: 5,
              itemBuilder: (context, index) => _SkeletonRow(wide: wide),
            ),
          ),
        ],
      );
    }
    if (_error != null && _items.isEmpty) {
      return _IndexError(message: _error!, onRetry: () => _load(reset: true));
    }
    if (_items.isEmpty) return _NoResults(query: widget.query);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        _SectionHeader(
          label: '检索结果',
          count: _items.length,
          suffix: _next.isEmpty ? null : '+',
        ),
        const SizedBox(height: 8),
        Expanded(
          child: NotificationListener<ScrollNotification>(
            onNotification: _onScroll,
            child: ListView.builder(
              controller: _scroll,
              padding: EdgeInsets.zero,
              itemCount: _items.length + (_loadingMore ? 1 : 0),
              itemBuilder: (context, index) {
                if (index >= _items.length) return const _LoadMoreRow();
                final item = _items[index];
                return AgentTarget(
                  id: 'search.result.${item.id}',
                  label: item.title,
                  child: _ResultRow(
                    index: index,
                    item: item,
                    wide: wide,
                    onTap: () => openDetail(context, widget.api, item),
                  ),
                );
              },
            ),
          ),
        ),
      ],
    );
  }
}

class _HistoryRow extends StatefulWidget {
  const _HistoryRow({
    required this.index,
    required this.label,
    required this.wide,
    required this.onTap,
    required this.onDelete,
  });

  final int index;
  final String label;
  final bool wide;
  final VoidCallback onTap;
  final VoidCallback onDelete;

  @override
  State<_HistoryRow> createState() => _HistoryRowState();
}

class _HistoryRowState extends State<_HistoryRow> {
  bool _hover = false;

  @override
  Widget build(BuildContext context) {
    return InkWell(
      onTap: widget.onTap,
      onHover: (value) => setState(() => _hover = value),
      onFocusChange: (value) => setState(() => _hover = value),
      hoverColor: Colors.transparent,
      focusColor: Colors.transparent,
      splashColor: Console.signal.withValues(alpha: 0.06),
      highlightColor: Colors.transparent,
      child: Container(
        height: widget.wide ? 60 : 54,
        decoration: BoxDecoration(
          color: _hover ? Console.raised.withValues(alpha: 0.55) : null,
          border: const Border(bottom: BorderSide(color: Console.line)),
        ),
        child: Row(
          children: [
            SizedBox(
              width: widget.wide ? 52 : 42,
              child: Text(
                (widget.index + 1).toString().padLeft(2, '0'),
                style: Console.mono(
                  9,
                  color: _hover ? Console.signal : Console.faint,
                  letterSpacing: 1.1,
                ),
              ),
            ),
            Expanded(
              child: Text(
                widget.label,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: Console.sans(
                  widget.wide ? 23 : 19,
                  weight: FontWeight.w800,
                  color: _hover ? Console.bone : Console.fog,
                  letterSpacing: -0.6,
                  height: 1,
                ),
              ),
            ),
            AnimatedSlide(
              duration: const Duration(milliseconds: 120),
              offset: _hover ? const Offset(0.1, 0) : Offset.zero,
              child: Icon(
                Icons.arrow_forward_rounded,
                size: 15,
                color: _hover ? Console.signal : Console.faint,
              ),
            ),
            const SizedBox(width: 2),
            IconButton(
              tooltip: '删除',
              onPressed: widget.onDelete,
              color: Console.faint,
              iconSize: 15,
              icon: const Icon(Icons.close_rounded),
            ),
          ],
        ),
      ),
    );
  }
}

class _SuggestionRow extends StatefulWidget {
  const _SuggestionRow({
    required this.index,
    required this.item,
    required this.wide,
    required this.onTap,
  });

  final int index;
  final Item item;
  final bool wide;
  final VoidCallback onTap;

  @override
  State<_SuggestionRow> createState() => _SuggestionRowState();
}

class _SuggestionRowState extends State<_SuggestionRow> {
  bool _hover = false;

  @override
  Widget build(BuildContext context) {
    final fallback = AppScope.controllerOf(context)
            .uiManifest
            ?.labels['search.type_fallback'] ??
        '内容';
    return InkWell(
      onTap: widget.onTap,
      onHover: (value) => setState(() => _hover = value),
      onFocusChange: (value) => setState(() => _hover = value),
      hoverColor: Colors.transparent,
      focusColor: Colors.transparent,
      splashColor: Console.signal.withValues(alpha: 0.06),
      highlightColor: Colors.transparent,
      child: Container(
        height: widget.wide ? 62 : 56,
        decoration: BoxDecoration(
          color: _hover ? Console.raised.withValues(alpha: 0.55) : null,
          border: const Border(bottom: BorderSide(color: Console.line)),
        ),
        child: Row(
          children: [
            SizedBox(
              width: widget.wide ? 46 : 36,
              child: Text(
                (widget.index + 1).toString().padLeft(2, '0'),
                style: Console.mono(
                  8.5,
                  color: _hover ? Console.signal : Console.faint,
                  letterSpacing: 1.0,
                ),
              ),
            ),
            _Thumb(
              url: widget.item.cover,
              seed: widget.item.title,
              wide: false,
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
                    style: Console.sans(
                      widget.wide ? 16 : 15,
                      weight: FontWeight.w800,
                      color: _hover ? Console.bone : Console.fog,
                      letterSpacing: -0.2,
                    ),
                  ),
                  const SizedBox(height: 3),
                  Text(
                    _itemMeta(widget.item, fallback),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: Console.mono(
                      8.5,
                      color: Console.faint,
                      letterSpacing: 0.3,
                    ),
                  ),
                ],
              ),
            ),
            Icon(
              Icons.north_west_rounded,
              size: 14,
              color: _hover ? Console.signal : Console.faint,
            ),
          ],
        ),
      ),
    );
  }
}

class _ResultRow extends StatefulWidget {
  const _ResultRow({
    required this.index,
    required this.item,
    required this.wide,
    required this.onTap,
  });

  final int index;
  final Item item;
  final bool wide;
  final VoidCallback onTap;

  @override
  State<_ResultRow> createState() => _ResultRowState();
}

class _ResultRowState extends State<_ResultRow> {
  bool _hover = false;

  @override
  Widget build(BuildContext context) {
    final fallback = AppScope.controllerOf(context)
            .uiManifest
            ?.labels['search.type_fallback'] ??
        '内容';
    return InkWell(
      onTap: widget.onTap,
      onHover: (value) => setState(() => _hover = value),
      onFocusChange: (value) => setState(() => _hover = value),
      hoverColor: Colors.transparent,
      focusColor: Colors.transparent,
      splashColor: Console.signal.withValues(alpha: 0.06),
      highlightColor: Colors.transparent,
      child: Container(
        height: widget.wide ? 74 : 66,
        decoration: BoxDecoration(
          color: _hover ? Console.raised.withValues(alpha: 0.55) : null,
          border: const Border(bottom: BorderSide(color: Console.line)),
        ),
        child: Row(
          children: [
            SizedBox(
              width: widget.wide ? 44 : 34,
              child: Text(
                (widget.index + 1).toString().padLeft(2, '0'),
                style: Console.mono(
                  widget.wide ? 9.5 : 8.5,
                  color: _hover ? Console.signal : Console.faint,
                  letterSpacing: 1.0,
                ),
              ),
            ),
            _Thumb(
              url: widget.item.cover,
              seed: widget.item.title,
              wide: widget.wide,
            ),
            const SizedBox(width: 13),
            Expanded(
              child: Column(
                mainAxisAlignment: MainAxisAlignment.center,
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    widget.item.title,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: Console.sans(
                      widget.wide ? 21 : 17,
                      weight: FontWeight.w800,
                      color: Console.bone,
                      letterSpacing: -0.5,
                      height: 1.05,
                    ),
                  ),
                  const SizedBox(height: 4),
                  Text(
                    _itemMeta(widget.item, fallback),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: Console.mono(
                      widget.wide ? 9 : 8.5,
                      color: Console.fog,
                      letterSpacing: 0.3,
                    ),
                  ),
                ],
              ),
            ),
            const SizedBox(width: 10),
            Icon(
              Icons.arrow_forward_rounded,
              size: 16,
              color: _hover ? Console.signal : Console.faint,
            ),
            const SizedBox(width: 4),
          ],
        ),
      ),
    );
  }
}

class _Thumb extends StatelessWidget {
  const _Thumb({required this.url, required this.seed, required this.wide});

  final String url;
  final String seed;
  final bool wide;

  @override
  Widget build(BuildContext context) {
    return Container(
      width: wide ? 42 : 34,
      height: wide ? 58 : 46,
      decoration: BoxDecoration(
        border: Border.all(color: Console.line),
      ),
      clipBehavior: Clip.hardEdge,
      child: CoverImage(url: url, seed: seed, radius: 0),
    );
  }
}

class _SectionHeader extends StatelessWidget {
  const _SectionHeader({
    required this.label,
    required this.count,
    this.suffix,
    this.trailing,
  });

  final String label;
  final int? count;
  final String? suffix;
  final Widget? trailing;

  @override
  Widget build(BuildContext context) {
    return Row(
      children: [
        Container(width: 14, height: 1, color: Console.signal),
        const SizedBox(width: 8),
        Text(
          label,
          style: Console.sans(
            9,
            weight: FontWeight.w500,
            color: Console.fog,
            letterSpacing: 0.8,
          ),
        ),
        if (count != null) ...[
          const SizedBox(width: 8),
          Text(
            '$count${suffix ?? ''}',
            style: Console.mono(
              8.5,
              color: Console.bone,
              weight: FontWeight.w700,
              letterSpacing: 0.8,
            ),
          ),
        ],
        const Spacer(),
        if (trailing != null) trailing!,
      ],
    );
  }
}

class _IndexTab extends StatelessWidget {
  const _IndexTab({
    required this.index,
    required this.label,
    required this.selected,
    required this.onTap,
  });

  final int index;
  final String label;
  final bool selected;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    return InkWell(
      onTap: onTap,
      hoverColor: Colors.transparent,
      splashColor: Colors.transparent,
      child: Container(
        padding: const EdgeInsets.only(right: 20, bottom: 7),
        decoration: BoxDecoration(
          border: Border(
            bottom: BorderSide(
              color: selected ? Console.signal : Colors.transparent,
              width: 2,
            ),
          ),
        ),
        child: Row(
          children: [
            Text(
              index.toString().padLeft(2, '0'),
              style: Console.mono(
                7.5,
                color: selected ? Console.signal : Console.faint,
                letterSpacing: 1.0,
              ),
            ),
            const SizedBox(width: 6),
            Text(
              label,
              style: Console.sans(
                13,
                weight: FontWeight.w800,
                color: selected ? Console.bone : Console.faint,
                letterSpacing: -0.2,
              ),
            ),
          ],
        ),
      ),
    );
  }
}

class _PlainKey extends StatelessWidget {
  const _PlainKey({required this.label, required this.onTap});

  final String label;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    return InkWell(
      onTap: onTap,
      hoverColor: Colors.transparent,
      splashColor: Colors.transparent,
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 2, vertical: 4),
        child: Text(
          label,
          style: Console.mono(8.5, color: Console.fog, letterSpacing: 1.0),
        ),
      ),
    );
  }
}

class _WordKey extends StatefulWidget {
  const _WordKey({required this.label, required this.onTap});

  final String label;
  final VoidCallback onTap;

  @override
  State<_WordKey> createState() => _WordKeyState();
}

class _WordKeyState extends State<_WordKey> {
  bool _hover = false;

  @override
  Widget build(BuildContext context) {
    return InkWell(
      onTap: widget.onTap,
      onHover: (value) => setState(() => _hover = value),
      onFocusChange: (value) => setState(() => _hover = value),
      hoverColor: Colors.transparent,
      splashColor: Colors.transparent,
      child: Container(
        padding: const EdgeInsets.only(bottom: 3),
        decoration: BoxDecoration(
          border: Border(
            bottom: BorderSide(
              color: _hover ? Console.signal : Colors.transparent,
            ),
          ),
        ),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            const Text(
              '+',
              style: TextStyle(
                color: Console.signal,
                fontSize: 11,
                height: 1,
              ),
            ),
            const SizedBox(width: 4),
            Text(
              widget.label,
              style: Console.sans(
                13,
                weight: FontWeight.w600,
                color: _hover ? Console.bone : Console.fog,
                letterSpacing: -0.1,
              ),
            ),
          ],
        ),
      ),
    );
  }
}

class _Scanning extends StatelessWidget {
  const _Scanning();

  @override
  Widget build(BuildContext context) {
    return Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        const SizedBox(
          width: 11,
          height: 11,
          child: CircularProgressIndicator(
            strokeWidth: 1.4,
            color: Console.signal,
          ),
        ),
        const SizedBox(width: 7),
        Text(
          '正在联想',
          style: Console.sans(
            8.5,
            weight: FontWeight.w500,
            color: Console.faint,
            letterSpacing: 0.6,
          ),
        ),
      ],
    );
  }
}

class _IndexEmpty extends StatelessWidget {
  const _IndexEmpty();

  @override
  Widget build(BuildContext context) {
    return Center(
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          Text(
            '00',
            style: Console.sans(
              122,
              weight: FontWeight.w900,
              color: Console.bone.withValues(alpha: 0.05),
              letterSpacing: -9,
              height: 0.8,
            ),
          ),
          const SizedBox(height: 12),
          Text(
            '等待检索',
            style: Console.sans(
              9,
              weight: FontWeight.w500,
              color: Console.fog,
              letterSpacing: 1.0,
            ),
          ),
          const SizedBox(height: 8),
          Text(
            '输入片名、演员或标签',
            style: Console.sans(
              19,
              weight: FontWeight.w800,
              color: Console.bone,
              letterSpacing: -0.4,
            ),
          ),
        ],
      ),
    );
  }
}

class _Unavailable extends StatelessWidget {
  const _Unavailable();

  @override
  Widget build(BuildContext context) {
    return Center(
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          Text(
            '当前源不支持搜索',
            style: Console.sans(
              9.5,
              weight: FontWeight.w500,
              color: Console.fog,
              letterSpacing: 0.8,
            ),
          ),
          const SizedBox(height: 8),
          Text(
            '换一个内容源再试。',
            style: Console.sans(
              17,
              weight: FontWeight.w700,
              color: Console.faint,
            ),
          ),
        ],
      ),
    );
  }
}

class _IndexError extends StatelessWidget {
  const _IndexError({required this.message, required this.onRetry});

  final String message;
  final VoidCallback onRetry;

  @override
  Widget build(BuildContext context) {
    return Center(
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          Text(
            '搜索暂时不可用',
            style: Console.sans(
              9.5,
              weight: FontWeight.w500,
              color: Console.signal,
              letterSpacing: 0.8,
            ),
          ),
          const SizedBox(height: 9),
          ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 460),
            child: Text(
              message,
              textAlign: TextAlign.center,
              maxLines: 3,
              overflow: TextOverflow.ellipsis,
              style: Console.mono(9, color: Console.fog, height: 1.5),
            ),
          ),
          const SizedBox(height: 14),
          ConsoleKey(label: '重试', icon: Icons.refresh_rounded, onTap: onRetry),
        ],
      ),
    );
  }
}

class _NoResults extends StatelessWidget {
  const _NoResults({required this.query});

  final String query;

  @override
  Widget build(BuildContext context) {
    return Center(
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          Text(
            '00',
            style: Console.sans(
              112,
              weight: FontWeight.w900,
              color: Console.bone.withValues(alpha: 0.05),
              letterSpacing: -8,
              height: 0.8,
            ),
          ),
          const SizedBox(height: 10),
          Text(
            '“$query” 没有结果',
            maxLines: 2,
            overflow: TextOverflow.ellipsis,
            textAlign: TextAlign.center,
            style: Console.sans(
              20,
              weight: FontWeight.w800,
              color: Console.fog,
              letterSpacing: -0.4,
            ),
          ),
          const SizedBox(height: 6),
          Text(
            '换个关键词再试。',
            style: Console.mono(9, color: Console.faint),
          ),
        ],
      ),
    );
  }
}

class _SuggestEmpty extends StatelessWidget {
  const _SuggestEmpty({required this.query, required this.onSearch});

  final String query;
  final VoidCallback onSearch;

  @override
  Widget build(BuildContext context) {
    return Center(
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          Text(
            '没有联想结果',
            style: Console.sans(
              9,
              weight: FontWeight.w500,
              color: Console.faint,
              letterSpacing: 0.8,
            ),
          ),
          const SizedBox(height: 8),
          Text(
            '回车搜索 “$query”',
            maxLines: 2,
            overflow: TextOverflow.ellipsis,
            textAlign: TextAlign.center,
            style: Console.sans(
              19,
              weight: FontWeight.w800,
              color: Console.bone,
              letterSpacing: -0.3,
            ),
          ),
          const SizedBox(height: 14),
          ConsoleKey(
            label: '搜索',
            icon: Icons.arrow_forward_rounded,
            filled: true,
            onTap: onSearch,
          ),
        ],
      ),
    );
  }
}

class _SkeletonRow extends StatelessWidget {
  const _SkeletonRow({required this.wide});

  final bool wide;

  @override
  Widget build(BuildContext context) {
    return Container(
      height: wide ? 74 : 66,
      decoration: const BoxDecoration(
        border: Border(bottom: BorderSide(color: Console.line)),
      ),
      child: Row(
        children: [
          SizedBox(
            width: wide ? 44 : 34,
            child: Align(
              alignment: Alignment.centerLeft,
              child: Container(width: 18, height: 8, color: Console.line),
            ),
          ),
          Container(
            width: wide ? 42 : 34,
            height: wide ? 58 : 46,
            color: Console.raised,
          ),
          const SizedBox(width: 13),
          Expanded(
            child: Column(
              mainAxisAlignment: MainAxisAlignment.center,
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                SizedBox(
                  width: wide ? 220 : 140,
                  child: Container(height: 8, color: Console.line),
                ),
                const SizedBox(height: 8),
                SizedBox(
                  width: wide ? 150 : 100,
                  child: Container(height: 8, color: Console.line),
                ),
              ],
            ),
          ),
        ],
      ),
    );
  }
}

class _LoadMoreRow extends StatelessWidget {
  const _LoadMoreRow();

  @override
  Widget build(BuildContext context) {
    return SizedBox(
      height: 54,
      child: Row(
        children: [
          const SizedBox(
            width: 12,
            height: 12,
            child: CircularProgressIndicator(
              strokeWidth: 1.4,
              color: Console.signal,
            ),
          ),
          const SizedBox(width: 9),
          Text(
            '正在载入',
            style: Console.sans(
              8.5,
              weight: FontWeight.w500,
              color: Console.faint,
              letterSpacing: 0.6,
            ),
          ),
        ],
      ),
    );
  }
}

String _itemMeta(Item item, String fallback) {
  final parts = <String>[];
  final categories = item.extra['categories'];
  if (categories is List) {
    parts.addAll(categories.take(2).map((e) => e.toString()));
  }
  if (item.episodeCount > 0) parts.add('全${item.episodeCount}集');
  final play = item.extra['play_count'];
  if (play is num && play > 0) parts.add('${formatCount(play.toInt())}次播放');
  return parts.isEmpty ? fallback : parts.join(' · ');
}

/// Search commands: a single call can type a query and run it, which is the
/// common "search for X and measure how long results take" step.
class _SearchAgentProbe implements AgentProbe {
  _SearchAgentProbe(this.state);

  final _SearchPageState state;

  @override
  String get pageType => 'search';

  @override
  List<String> get actions => const ['search', 'clear', 'tab', 'back'];

  @override
  Map<String, Object?> describe() => {
        'query': state._query,
        'input': state._controller.text,
        'tab': state._tab,
        'suggestions': state._suggestions.items.length,
        'suggestLoading': state._suggestLoading,
        'showSuggestions': state._showSuggestions,
      };

  @override
  Future<Object?> invoke(String action, Map<String, Object?> args) async {
    switch (action) {
      case 'search':
        final text = (args['keyword'] ?? args['text'] ?? args['query'] ?? '')
            .toString()
            .trim();
        if (text.isEmpty) {
          throw const AgentProbeError('search 需要 keyword');
        }
        state._controller.text = text;
        state._controller.selection =
            TextSelection.collapsed(offset: text.length);
        state._search(text, force: true);
        return {'query': text};
      case 'clear':
        state._controller.clear();
        state._search('', force: true);
        return {'cleared': true};
      case 'tab':
        final raw = args['index'] ?? args['tab'] ?? 0;
        final index = raw is num ? raw.toInt() : int.tryParse('$raw') ?? 0;
        const values = [11, 29, 30];
        state._agentSetTab(values[index.clamp(0, 2)]);
        return {'tab': state._tab};
      case 'back':
        final popped = await Navigator.of(state.context).maybePop();
        return {'popped': popped};
      default:
        throw AgentProbeError('搜索页不支持 $action');
    }
  }
}

import 'dart:async';

import 'package:flutter/material.dart';

import '../../app/app_controller.dart';
import '../../core/gateway/recommended_sources.dart';
import '../../core/local_source/local_sources_service.dart';
import '../../core/theme/app_theme.dart';
import '../../core/theme/tokens.dart';
import 'recommended_source_actions.dart';
import 'recommended_source_tile.dart';
import '../../core/widgets/console.dart';

/// The website's curated list, shown inside the source page instead of a
/// separate dialog. The close button hides it and saves the preference.
class RecommendedSourcesPanel extends StatefulWidget {
  const RecommendedSourcesPanel({
    super.key,
    required this.controller,
    required this.localSources,
    required this.onClose,
    this.rail = false,
  });

  final AppController controller;
  final LocalSourcesService localSources;
  final Future<void> Function() onClose;

  /// The source page shows recommendations as a horizontal patch rail; the
  /// first-run page keeps the taller two-column list.
  final bool rail;

  @override
  State<RecommendedSourcesPanel> createState() =>
      _RecommendedSourcesPanelState();
}

class _RecommendedSourcesPanelState extends State<RecommendedSourcesPanel> {
  List<RecommendedSource> _items = const [];
  bool _loading = true;
  String? _error;
  String? _addingId;

  @override
  void initState() {
    super.initState();
    unawaited(_load());
  }

  Future<void> _load() async {
    if (_addingId != null) return;
    setState(() {
      _loading = true;
      _error = null;
    });
    try {
      final items = await RecommendedSourcesApi.fetch();
      if (!mounted) return;
      setState(() {
        _items = items;
        _loading = false;
      });
    } on Object catch (error) {
      if (!mounted) return;
      setState(() {
        _loading = false;
        _error = _messageOf(error);
      });
    }
  }

  Future<void> _add(RecommendedSource item) async {
    if (_addingId != null) return;
    setState(() {
      _addingId = item.id;
      _error = null;
    });
    final messenger = ScaffoldMessenger.of(context);
    try {
      final result = await addRecommendedSource(
        item: item,
        controller: widget.controller,
        localSources: widget.localSources,
      );
      if (!mounted) return;
      setState(() => _addingId = null);
      messenger.showSnackBar(
        SnackBar(
          content: Text(
            result.local ? '已安装本地源「${result.name}」' : '已添加「${result.name}」',
          ),
        ),
      );
    } on Object catch (error) {
      if (!mounted) return;
      setState(() {
        _addingId = null;
        _error = _messageOf(error);
      });
    }
  }

  String _localKey(RecommendedSource item) =>
      item.sourceId.isNotEmpty ? item.sourceId : item.id;

  bool _added(RecommendedSource item) {
    if (item.isLocal) {
      return widget.localSources.isInstalled(_localKey(item));
    }
    // The embedded core serves Hongguo under its own gateway, not the
    // recommended URL, so the source id is the reliable match.
    if (item.sourceId.isNotEmpty &&
        widget.controller.enabledSources
            .any((source) => source.sourceId == item.sourceId)) {
      return true;
    }
    final target = normalizeSourceUrl(item.url);
    for (final gateway in widget.controller.gateways) {
      if (normalizeSourceUrl(gateway.baseUrl) == target) return true;
    }
    return false;
  }

  String _messageOf(Object error) {
    if (error is RecommendedSourcesException) return error.message;
    final text = error.toString();
    return text.isEmpty ? '拉取推荐源失败。' : text;
  }

  @override
  Widget build(BuildContext context) {
    final tokens = AppTokens.of(context);
    return ListenableBuilder(
      listenable: widget.controller,
      builder: (context, _) => _body(tokens),
    );
  }

  Widget _body(AppTokens tokens) {
    if (widget.rail) return _rail(tokens);
    if (_loading) {
      return Padding(
        padding: const EdgeInsets.symmetric(vertical: AppSpacing.x4),
        child: Row(
          children: [
            SizedBox(
              width: 16,
              height: 16,
              child: CircularProgressIndicator(
                strokeWidth: 2,
                color: tokens.colors.accent,
              ),
            ),
            const SizedBox(width: AppSpacing.x2),
            Text(
              '正在拉取推荐源…',
              style: TextStyle(
                fontSize: AppFontSize.xs,
                color: tokens.colors.text3,
              ),
            ),
          ],
        ),
      );
    }
    if (_items.isEmpty) {
      return Padding(
        padding: const EdgeInsets.symmetric(vertical: AppSpacing.x3),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(
              _error ?? '暂无推荐源',
              style: TextStyle(
                fontSize: AppFontSize.xs,
                height: 1.55,
                color:
                    _error == null ? tokens.colors.text3 : tokens.colors.danger,
              ),
            ),
            const SizedBox(height: AppSpacing.x2),
            TextButton(
              onPressed: _load,
              child: const Text('重新拉取'),
            ),
          ],
        ),
      );
    }

    final hasError = _error != null;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        LayoutBuilder(
          builder: (context, constraints) {
            final columns = constraints.maxWidth >= 720 ? 2 : 1;
            final width =
                (constraints.maxWidth - AppSpacing.x4 * (columns - 1)) /
                    columns;
            return Wrap(
              spacing: AppSpacing.x4,
              runSpacing: AppSpacing.x2,
              children: [
                for (final item in _items)
                  SizedBox(
                    width: width,
                    child: RecommendedSourceTile(
                      source: item,
                      added: _added(item),
                      updateAvailable: _updateAvailable(item),
                      busy: _addingId == item.id,
                      disabled: _addingId != null,
                      onAdd: () => _add(item),
                    ),
                  ),
              ],
            );
          },
        ),
        if (hasError) ...[
          const SizedBox(height: AppSpacing.x2),
          Text(
            _error!,
            style: TextStyle(
              fontSize: AppFontSize.xs,
              height: 1.5,
              color: tokens.colors.danger,
            ),
          ),
        ],
      ],
    );
  }

  Widget _rail(AppTokens tokens) {
    if (_loading) {
      return SizedBox(
        height: 78,
        child: Row(
          children: [
            const SizedBox(
              width: 14,
              height: 14,
              child: CircularProgressIndicator(
                strokeWidth: 1.6,
                color: Console.signal,
              ),
            ),
            const SizedBox(width: 10),
            Text(
              '正在扫描推荐频段…',
              style: Console.mono(
                9,
                color: Console.faint,
                letterSpacing: 0.8,
              ),
            ),
          ],
        ),
      );
    }
    final error = _error;
    if (_items.isEmpty) {
      return SizedBox(
        height: 78,
        child: Row(
          children: [
            Expanded(
              child: Text(
                error ?? '暂无推荐源',
                maxLines: 2,
                overflow: TextOverflow.ellipsis,
                style: Console.mono(
                  9.5,
                  color: error == null ? Console.faint : Console.signal,
                  letterSpacing: 0.4,
                  height: 1.4,
                ),
              ),
            ),
            _RailRetry(onTap: _load),
          ],
        ),
      );
    }
    final tileWidth = MediaQuery.sizeOf(context).width < 700 ? 262.0 : 292.0;
    final list = SizedBox(
      height: 78,
      child: ListView.separated(
        scrollDirection: Axis.horizontal,
        padding: EdgeInsets.zero,
        itemCount: _items.length,
        separatorBuilder: (_, __) => const SizedBox(width: 10),
        itemBuilder: (context, index) {
          final item = _items[index];
          return SizedBox(
            width: tileWidth,
            child: _IncomingTile(
              source: item,
              added: _added(item),
              updateAvailable: _updateAvailable(item),
              busy: _addingId == item.id,
              disabled: _addingId != null,
              onAdd: () => _add(item),
            ),
          );
        },
      ),
    );
    if (error == null) return list;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Text(
          error,
          maxLines: 1,
          overflow: TextOverflow.ellipsis,
          style: Console.mono(9, color: Console.signal, letterSpacing: 0.3),
        ),
        const SizedBox(height: 7),
        list,
      ],
    );
  }

  bool _updateAvailable(RecommendedSource item) {
    if (!item.isLocal) return false;
    final key = _localKey(item);
    final installedVersion = widget.localSources.installedVersion(key);
    final installedSha = widget.localSources.installedSha(key);
    final versionChanged = item.packageVersion.isNotEmpty &&
        installedVersion.isNotEmpty &&
        installedVersion != item.packageVersion;
    final contentChanged = item.packageSha256.isNotEmpty &&
        installedSha.isNotEmpty &&
        installedSha != item.packageSha256;
    return versionChanged || contentChanged;
  }
}

class _RailRetry extends StatelessWidget {
  const _RailRetry({required this.onTap});

  final Future<void> Function() onTap;

  @override
  Widget build(BuildContext context) {
    return InkWell(
      onTap: () => unawaited(onTap()),
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 4, vertical: 6),
        child: Text(
          '重新拉取',
          style: Console.mono(
            8.5,
            color: Console.signal,
            letterSpacing: 0.8,
          ),
        ),
      ),
    );
  }
}

/// One incoming feed in the bottom rail. It reads as a patch point, not a
/// marketplace card: square, one line, and a single action.
class _IncomingTile extends StatefulWidget {
  const _IncomingTile({
    required this.source,
    required this.added,
    required this.updateAvailable,
    required this.busy,
    required this.disabled,
    required this.onAdd,
  });

  final RecommendedSource source;
  final bool added;
  final bool updateAvailable;
  final bool busy;
  final bool disabled;
  final Future<void> Function() onAdd;

  @override
  State<_IncomingTile> createState() => _IncomingTileState();
}

class _IncomingTileState extends State<_IncomingTile> {
  bool _hover = false;

  @override
  Widget build(BuildContext context) {
    final source = widget.source;
    final actionable = !widget.added || widget.updateAvailable;
    final canTap = actionable && !widget.disabled && !widget.busy;
    final label = widget.added && !widget.updateAvailable
        ? (source.isLocal ? '已安装' : '已添加')
        : widget.updateAvailable
            ? '更新'
            : (source.isLocal ? '下载' : '添加');
    final initial =
        source.name.characters.isEmpty ? '源' : source.name.characters.first;
    return MouseRegion(
      cursor: canTap ? SystemMouseCursors.click : SystemMouseCursors.basic,
      onEnter: (_) => setState(() => _hover = true),
      onExit: (_) => setState(() => _hover = false),
      child: Semantics(
        button: canTap,
        label: '${source.name}，$label',
        child: GestureDetector(
          behavior: HitTestBehavior.opaque,
          onTap: canTap ? () => unawaited(widget.onAdd()) : null,
          child: AnimatedContainer(
            duration: const Duration(milliseconds: 130),
            padding: const EdgeInsets.fromLTRB(9, 8, 9, 8),
            decoration: BoxDecoration(
              color: _hover && canTap ? Console.raised : Colors.transparent,
              border: Border.all(
                color: _hover && canTap
                    ? Console.signal.withValues(alpha: 0.55)
                    : Console.line,
              ),
            ),
            child: Row(
              children: [
                Container(
                  width: 36,
                  height: 36,
                  alignment: Alignment.center,
                  decoration: BoxDecoration(
                    color: actionable
                        ? Console.signal.withValues(alpha: 0.10)
                        : Console.ink,
                    border: Border.all(
                      color: actionable
                          ? Console.signal.withValues(alpha: 0.5)
                          : Console.line,
                    ),
                  ),
                  child: widget.busy
                      ? const SizedBox(
                          width: 13,
                          height: 13,
                          child: CircularProgressIndicator(
                            strokeWidth: 1.6,
                            color: Console.signal,
                          ),
                        )
                      : widget.added && !widget.updateAvailable
                          ? const Icon(
                              Icons.check_rounded,
                              size: 15,
                              color: Console.faint,
                            )
                          : Text(
                              initial,
                              style: Console.sans(
                                16,
                                weight: FontWeight.w800,
                                color:
                                    actionable ? Console.signal : Console.fog,
                              ),
                            ),
                ),
                const SizedBox(width: 9),
                Expanded(
                  child: Column(
                    mainAxisAlignment: MainAxisAlignment.center,
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        source.name,
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: Console.sans(
                          13.5,
                          weight: FontWeight.w800,
                          color: Console.bone,
                          letterSpacing: -0.2,
                        ),
                      ),
                      if (source.summary.isNotEmpty) ...[
                        const SizedBox(height: 2),
                        Text(
                          source.summary,
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: Console.sans(
                            10,
                            weight: FontWeight.w400,
                            color: Console.fog,
                            height: 1.3,
                          ),
                        ),
                      ],
                    ],
                  ),
                ),
                const SizedBox(width: 7),
                if (widget.busy)
                  const SizedBox(
                    width: 12,
                    height: 12,
                    child: CircularProgressIndicator(
                      strokeWidth: 1.5,
                      color: Console.signal,
                    ),
                  )
                else if (actionable)
                  Row(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Text(
                        label,
                        style: Console.mono(
                          8.5,
                          color: Console.signal,
                          letterSpacing: 0.7,
                        ),
                      ),
                      const SizedBox(width: 2),
                      const Icon(
                        Icons.add_rounded,
                        size: 13,
                        color: Console.signal,
                      ),
                    ],
                  )
                else
                  Text(
                    label,
                    style: Console.mono(
                      8.5,
                      color: Console.faint,
                      letterSpacing: 0.7,
                    ),
                  ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}

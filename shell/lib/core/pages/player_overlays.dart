import 'package:flutter/material.dart';

import '../gateway/gateway_errors.dart';
import '../gateway/source_api.dart';
import '../platform/platform.dart';
import '../player/playback_engine.dart';
import '../sp/emoji.dart';
import '../sp/models.dart';
import '../theme/app_theme.dart';
import '../theme/tokens.dart';
import '../widgets/film.dart';

class DanmakuLayer extends StatefulWidget {
  const DanmakuLayer({
    super.key,
    required this.engine,
    required this.lines,
    required this.api,
    required this.itemId,
    required this.episodeId,
    this.onChanged,
    this.fontSize = 16,
    this.opacity = 1.0,
    this.speed = 1.0,
    this.rows = 0,
    this.density = 1.0,
    this.hideDuplicate = false,
    this.antiOcclusion = false,
  });

  final PlaybackEngine engine;
  final List<DanmakuLine> lines;
  final SourceApi api;
  final String itemId;
  final String episodeId;
  final Future<void> Function()? onChanged;

  /// Display preferences from 弹幕设置.
  final double fontSize;
  final double opacity;
  final double speed;

  /// 0 = fit the safe band; otherwise the requested scrolling lane count.
  final int rows;
  final double density;
  final bool hideDuplicate;
  final bool antiOcclusion;

  @override
  State<DanmakuLayer> createState() => _DanmakuLayerState();
}

class _DanmakuLayerState extends State<DanmakuLayer> {
  static const double _travelSeconds = 20;
  static const double _topHold = 8;

  DanmakuLine? _selected;
  double _frozenAge = 0;

  // Lane assignment and emoji rendering depend only on the line list, the
  // viewport and the display settings. Recomputing them on every playhead
  // tick meant sorting all lines and scanning the emoji table twice per line
  // ~16 times a second; the cache makes a tick O(visible lines).
  List<DanmakuLine>? _layoutLines;
  double _layoutWidth = -1;
  double _layoutHeight = -1;
  double _layoutFontSize = -1;
  double _layoutSpeed = -1;
  Map<DanmakuLine, int> _laneOf = const {};
  Map<DanmakuLine, int> _topOf = const {};
  Map<DanmakuLine, String> _textOf = const {};
  int _laneCount = 0;
  double _laneStep = 0;
  double _laneTop = 40;
  double _travel = _travelSeconds;
  int _layoutRows = -1;
  double _layoutDensity = -1;
  bool _layoutHideDuplicate = false;
  bool _layoutAntiOcclusion = false;

  void _select(DanmakuLine line, double age) {
    setState(() {
      _selected = line;
      _frozenAge = age;
    });
  }

  void _clear() {
    if (_selected == null) return;
    setState(() => _selected = null);
  }

  Future<void> _reply(DanmakuLine line) async {
    final controller = TextEditingController();
    final text = await showDialog<String>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('回复弹幕'),
        content: TextField(
          controller: controller,
          autofocus: true,
          maxLength: 60,
          decoration: InputDecoration(
            hintText: '回复 ${line.userName.isEmpty ? '这条弹幕' : line.userName}',
          ),
          onSubmitted: (value) => Navigator.of(dialogContext).pop(value),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(dialogContext).pop(),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: () => Navigator.of(dialogContext).pop(controller.text),
            child: const Text('发送'),
          ),
        ],
      ),
    );
    if (text == null || text.trim().isEmpty) return;
    try {
      await widget.api.replyComment(
        itemId: widget.itemId,
        commentId: line.id,
        episodeId: widget.episodeId,
        kind: 'danmaku',
        text: text.trim(),
        offsetSec: line.time.round(),
      );
      await widget.onChanged?.call();
      if (mounted) _clear();
    } on Object catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text(describeGatewayError(error))),
      );
    }
  }

  void _ensureLayout(
    double width,
    double height,
    double fontSize,
    double speed,
  ) {
    if (identical(widget.lines, _layoutLines) &&
        width == _layoutWidth &&
        height == _layoutHeight &&
        fontSize == _layoutFontSize &&
        speed == _layoutSpeed &&
        widget.rows == _layoutRows &&
        widget.density == _layoutDensity &&
        widget.hideDuplicate == _layoutHideDuplicate &&
        widget.antiOcclusion == _layoutAntiOcclusion) {
      return;
    }
    _layoutLines = widget.lines;
    _layoutWidth = width;
    _layoutHeight = height;
    _layoutFontSize = fontSize;
    _layoutSpeed = speed;
    _layoutRows = widget.rows;
    _layoutDensity = widget.density;
    _layoutHideDuplicate = widget.hideDuplicate;
    _layoutAntiOcclusion = widget.antiOcclusion;
    _travel = _travelSeconds / speed.clamp(0.5, 2.5);
    _laneStep = fontSize + 14;
    // Anti-occlusion keeps lines in the upper band: the bottom is where the
    // title, description, subtitles and controls live. It is a safe-area
    // mask, not face detection.
    // Phones paint the status bar/notch over the top of the surface: the
    // first lane at 40 px sat under it and read poorly, so start lower.
    _laneTop = (widget.antiOcclusion ? 64 : 40) + (isMobilePlatform ? 18 : 0);
    final safeHeight = height * (widget.antiOcclusion ? 0.30 : 0.35);
    final maxLanes = (safeHeight / _laneStep).floor().clamp(2, 12).toInt();
    _laneCount = widget.rows > 0
        ? widget.rows.clamp(2, maxLanes).toInt()
        : maxLanes;
    final laneReady = List<double>.filled(_laneCount, -1e9);
    final laneWidth = List<double>.filled(_laneCount, 0);
    final laneOf = <DanmakuLine, int>{};
    final topOf = <DanmakuLine, int>{};
    final textOf = <DanmakuLine, String>{};
    final topReady = List<double>.filled(2, -1e9);
    final sorted = [...widget.lines]..sort((a, b) => a.time.compareTo(b.time));
    final lastText = <String, double>{};
    final keepPercent = (widget.density.clamp(0.3, 1.0) * 100).round();
    for (final line in sorted) {
      if (widget.hideDuplicate) {
        final last = lastText[line.text];
        if (last != null && line.time - last < 20) continue;
        lastText[line.text] = line.time;
      }
      if (keepPercent < 100) {
        final seed = (line.id.isEmpty ? line.text : line.id).hashCode;
        if ((seed & 0x7fffffff) % 100 >= keepPercent) continue;
      }
      final rendered = renderEmoji(line.text);
      textOf[line] = rendered;
      if (line.mode == 'top') {
        var slot = -1;
        for (var i = 0; i < topReady.length; i++) {
          if (line.time - topReady[i] >= _topHold) {
            slot = i;
            break;
          }
        }
        if (slot < 0) continue;
        topReady[slot] = line.time;
        topOf[line] = slot;
        continue;
      }
      final textWidth =
          (rendered.runes.length * fontSize).clamp(40.0, width * 0.7);
      final lineSpeed = (width + textWidth) / _travel;
      var lane = -1;
      for (var i = 0; i < _laneCount; i++) {
        // The previous line's own width decides how long it still covers the
        // entrance, not the new line's width.
        final cleared = (line.time - laneReady[i]) * lineSpeed;
        if (cleared >= laneWidth[i] + 56) {
          lane = i;
          break;
        }
      }
      if (lane < 0) continue;
      laneReady[lane] = line.time;
      laneWidth[lane] = textWidth;
      laneOf[line] = lane;
    }
    _laneOf = laneOf;
    _topOf = topOf;
    _textOf = textOf;
  }

  @override
  Widget build(BuildContext context) {
    // Only the playhead drives this layer; play/pause, volume and errors stay
    // on the coarse snapshot.
    return ValueListenableBuilder<Duration>(
      valueListenable: widget.engine.position,
      builder: (context, position, _) {
        final seconds = position.inMilliseconds / 1000.0;
        return LayoutBuilder(
          builder: (context, constraints) {
            final width = constraints.maxWidth;
            final height = constraints.maxHeight;
            final fontSize = widget.fontSize;
            _ensureLayout(width, height, fontSize, widget.speed);
            final widgets = <Widget>[];
            for (final line in widget.lines) {
              final selected = identical(line, _selected);
              final age = selected ? _frozenAge : seconds - line.time;
              if (age < 0) continue;
              final color = _colorOf(line.color)
                  .withValues(alpha: widget.opacity.clamp(0.25, 1.0));
              if (line.mode == 'top') {
                final slot = _topOf[line];
                if (slot == null || age > _topHold) continue;
                widgets.add(
                  Positioned(
                    top: _laneTop + 16 + slot * (fontSize + 18),
                    left: 0,
                    right: 0,
                    child: Center(
                      child: Text(
                        _textOf[line] ?? line.text,
                        style: TextStyle(
                          color: color,
                          fontSize: fontSize + 2,
                          fontWeight: FontWeight.w600,
                          shadows: const [
                            Shadow(color: Colors.black, blurRadius: 6),
                          ],
                        ),
                      ),
                    ),
                  ),
                );
                continue;
              }
              final lane = _laneOf[line];
              if (lane == null || (!selected && age > _travel)) continue;
              final progress = age / _travel;
              final text = Text(
                _textOf[line] ?? line.text,
                style: TextStyle(
                  color: selected ? Colors.white : color,
                  fontSize: fontSize,
                  fontWeight: FontWeight.w500,
                  shadows: const [
                    Shadow(color: Colors.black, blurRadius: 6),
                  ],
                ),
              );
              widgets.add(
                Positioned(
                  top: _laneTop + lane * _laneStep,
                  left: width * (1 - progress) - 40,
                  child: selected
                      ? MouseRegion(
                          onExit: (_) => _clear(),
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Container(
                                padding: const EdgeInsets.symmetric(
                                  horizontal: 4,
                                  vertical: 1,
                                ),
                                decoration: BoxDecoration(
                                  color: const Color(0xCC000000),
                                  borderRadius:
                                      BorderRadius.circular(AppRadius.sm),
                                ),
                                child: text,
                              ),
                              const SizedBox(height: 2),
                              _actions(line),
                            ],
                          ),
                        )
                      : MouseRegion(
                          cursor: SystemMouseCursors.click,
                          onEnter: (_) => _select(line, seconds - line.time),
                          child: text,
                        ),
                ),
              );
            }
            return Stack(children: widgets);
          },
        );
      },
    );
  }

  Widget _actions(DanmakuLine line) {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 3),
      decoration: BoxDecoration(
        color: const Color(0xE615181D),
        borderRadius: BorderRadius.circular(AppRadius.sm),
        border: Border.all(color: Colors.white24),
      ),
      child: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          InkWell(
            onTap: () => _reply(line),
            child: const Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                Icon(
                  Icons.chat_bubble_outline,
                  size: 13,
                  color: Colors.white70,
                ),
                SizedBox(width: 3),
                Text(
                  '评论',
                  style: TextStyle(color: Colors.white70, fontSize: 11),
                ),
              ],
            ),
          ),
        ],
      ),
    );
  }

  static Color _colorOf(String raw) {
    final hex = raw.replaceFirst('#', '');
    final value = int.tryParse(hex, radix: 16);
    if (value == null || hex.length != 6) return Colors.white;
    return Color(0xFF000000 | value);
  }
}

class LoadingOverlay extends StatelessWidget {
  const LoadingOverlay({super.key, this.label});

  /// Replaces the generic hint, e.g. while a bytevc2 episode is converted.
  final String? label;

  @override
  Widget build(BuildContext context) {
    return ColoredBox(
      color: const Color(0x59000000),
      child: Center(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            const SizedBox(
              width: 34,
              height: 34,
              child: CircularProgressIndicator(strokeWidth: 3),
            ),
            const SizedBox(height: AppSpacing.x3),
            Text(
              label ?? '加载中…',
              textAlign: TextAlign.center,
              style: const TextStyle(
                color: Colors.white70,
                fontSize: AppFontSize.xs,
              ),
            ),
          ],
        ),
      ),
    );
  }
}

/// Small, non-blocking notice shown when a playing picture stops receiving
/// data but mpv still has cached frames. The user should never be left staring
/// at a frozen frame with no explanation.
class BufferingNotice extends StatelessWidget {
  const BufferingNotice({super.key, this.ahead = Duration.zero});

  /// How much playback is buffered ahead of the playhead, when known.
  final Duration ahead;

  @override
  Widget build(BuildContext context) {
    final seconds = ahead.inSeconds;
    return Center(
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 11),
        decoration: BoxDecoration(
          color: const Color(0xB3000000),
          borderRadius: BorderRadius.circular(10),
          border: Border.all(color: const Color(0x33FFFFFF)),
        ),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            const SizedBox(
              width: 18,
              height: 18,
              child: CircularProgressIndicator(
                strokeWidth: 2,
                color: Colors.white70,
              ),
            ),
            const SizedBox(width: 10),
            Text(
              seconds > 0
                  ? '网络较慢，正在缓冲…（已缓存 $seconds 秒）'
                  : '网络较慢，正在缓冲…',
              style: const TextStyle(
                color: Colors.white,
                fontSize: 12.5,
                fontWeight: FontWeight.w500,
              ),
            ),
          ],
        ),
      ),
    );
  }
}

class PlayerInfoCard extends StatefulWidget {
  const PlayerInfoCard({
    required this.item,
    required this.episodeLabel,
    required this.onOpenDetail,
    this.local = false,
  });

  final Item item;
  final String episodeLabel;
  final VoidCallback onOpenDetail;
  final bool local;

  @override
  State<PlayerInfoCard> createState() => _PlayerInfoCardState();
}

class _PlayerInfoCardState extends State<PlayerInfoCard> {
  bool _hover = false;

  @override
  Widget build(BuildContext context) {
    final item = widget.item;
    final tokens = AppTokens.of(context);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      mainAxisSize: MainAxisSize.min,
      children: [
        MouseRegion(
          cursor: SystemMouseCursors.click,
          onEnter: (_) => setState(() => _hover = true),
          onExit: (_) => setState(() => _hover = false),
          child: GestureDetector(
            onTap: widget.onOpenDetail,
            child: Text(
              item.title,
              maxLines: 2,
              overflow: TextOverflow.ellipsis,
              style: Film.display(
                25,
                color: Colors.white,
                height: 1.05,
                letterSpacing: -0.7,
              ).copyWith(
                decoration: _hover ? TextDecoration.underline : null,
                decorationColor: Colors.white70,
                shadows: const [
                  Shadow(color: Color(0x99000000), blurRadius: 8)
                ],
              ),
            ),
          ),
        ),
        if (widget.episodeLabel.isNotEmpty) ...[
          const SizedBox(height: 2),
          Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              Text(
                widget.episodeLabel,
                style: Film.mono(
                  9.5,
                  color: Colors.white70,
                  letterSpacing: 0.8,
                ).copyWith(
                  shadows: const [
                    Shadow(color: Color(0x99000000), blurRadius: 6)
                  ],
                ),
              ),
              if (widget.local) ...[
                const SizedBox(width: AppSpacing.x2),
                Container(
                  padding: const EdgeInsets.symmetric(
                    horizontal: 5,
                    vertical: 1,
                  ),
                  decoration: BoxDecoration(
                    color: tokens.colors.local.withValues(alpha: 0.18),
                    borderRadius: BorderRadius.circular(AppRadius.sm),
                    border: Border.all(
                      color: tokens.colors.local.withValues(alpha: 0.55),
                    ),
                  ),
                  child: Text(
                    '本地',
                    style: TextStyle(
                      color: tokens.colors.local,
                      fontSize: 10,
                      fontWeight: FontWeight.w600,
                    ),
                  ),
                ),
              ],
            ],
          ),
        ],
        if (item.description.isNotEmpty) ...[
          const SizedBox(height: AppSpacing.x1),
          Text(
            item.description,
            maxLines: 2,
            overflow: TextOverflow.ellipsis,
            style: Film.body(
              12,
              color: Colors.white70,
              height: 1.5,
            ).copyWith(
              shadows: const [Shadow(color: Color(0x99000000), blurRadius: 6)],
            ),
          ),
        ],
      ],
    );
  }
}

class EpisodeDrawer extends StatefulWidget {
  const EpisodeDrawer({
    required this.episodes,
    required this.currentId,
    required this.watched,
    required this.onSelect,
  });

  final List<Episode> episodes;
  final String currentId;
  final Set<String> watched;
  final ValueChanged<Episode> onSelect;

  @override
  State<EpisodeDrawer> createState() => _EpisodeDrawerState();
}

class _EpisodeDrawerState extends State<EpisodeDrawer> {
  static const int _groupSize = 30;
  static const double _groupExtent = 360;

  final GlobalKey _currentKey = GlobalKey();
  late final ScrollController _controller;
  String? _hoveredId;

  @override
  void initState() {
    super.initState();
    final index =
        widget.episodes.indexWhere((episode) => episode.id == widget.currentId);
    final group = index < 0 ? 0 : index ~/ _groupSize;
    _controller = ScrollController(initialScrollOffset: group * _groupExtent);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      final target = _currentKey.currentContext;
      if (target != null) {
        Scrollable.ensureVisible(
          target,
          duration: const Duration(milliseconds: 250),
          alignment: 0.35,
        );
      }
    });
  }

  @override
  void dispose() {
    _controller.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final episodes = widget.episodes;
    final groups = <List<Episode>>[];
    for (var i = 0; i < episodes.length; i += _groupSize) {
      groups.add(
        episodes.sublist(i, (i + _groupSize).clamp(0, episodes.length)),
      );
    }
    final watched = widget.watched.length;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        if (isMobilePlatform)
          Padding(
            padding: const EdgeInsets.only(top: AppSpacing.x2),
            child: Center(
              child: Container(
                width: 38,
                height: 4,
                decoration: BoxDecoration(
                  color: Colors.white.withValues(alpha: 0.22),
                  borderRadius: BorderRadius.circular(AppRadius.pill),
                ),
              ),
            ),
          ),
        Padding(
          padding: const EdgeInsets.fromLTRB(
            AppSpacing.x6,
            AppSpacing.x4,
            AppSpacing.x4,
            AppSpacing.x3,
          ),
          child: Row(
            crossAxisAlignment: CrossAxisAlignment.center,
            children: [
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Text(
                      '选集',
                      style: Film.display(24, height: 1.1, letterSpacing: -0.4),
                    ),
                    const SizedBox(height: 2),
                    Text(
                      watched > 0
                          ? '共 ${episodes.length} 集 · 已看 $watched 集'
                          : '共 ${episodes.length} 集',
                      style: Film.mono(9, color: Film.silverFaint),
                    ),
                  ],
                ),
              ),
              Container(
                width: 34,
                height: 34,
                decoration: BoxDecoration(
                  color: Colors.white.withValues(alpha: 0.07),
                  shape: BoxShape.circle,
                  border: Border.all(color: CinemaColors.dark.line),
                ),
                child: IconButton(
                  tooltip: '关闭',
                  padding: EdgeInsets.zero,
                  color: CinemaColors.dark.text2,
                  onPressed: () => Navigator.of(context).maybePop(),
                  icon: const Icon(Icons.close_rounded, size: 18),
                ),
              ),
            ],
          ),
        ),
        Container(
          height: 1,
          margin: const EdgeInsets.symmetric(horizontal: AppSpacing.x6),
          color: CinemaColors.dark.line,
        ),
        Expanded(
          child: ListView.builder(
            controller: _controller,
            padding: const EdgeInsets.fromLTRB(
              AppSpacing.x6,
              AppSpacing.x3,
              AppSpacing.x6,
              AppSpacing.x8,
            ),
            itemCount: groups.length,
            itemBuilder: (context, groupIndex) {
              final group = groups[groupIndex];
              final start = groupIndex * _groupSize + 1;
              final end = start + group.length - 1;
              return Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Padding(
                    padding: const EdgeInsets.only(
                      top: AppSpacing.x2,
                      bottom: AppSpacing.x3,
                    ),
                    child: Row(
                      children: [
                        Text(
                          '$start–$end',
                          style: TextStyle(
                            fontSize: AppFontSize.xxs,
                            color: CinemaColors.dark.gold,
                            fontWeight: FontWeight.w700,
                            letterSpacing: 0.8,
                          ),
                        ),
                        const SizedBox(width: AppSpacing.x2),
                        Text(
                          '集',
                          style: TextStyle(
                            fontSize: AppFontSize.xxs,
                            color: CinemaColors.dark.text3,
                          ),
                        ),
                        const SizedBox(width: AppSpacing.x3),
                        Expanded(
                          child: Container(
                            height: 1,
                            color: CinemaColors.dark.line,
                          ),
                        ),
                      ],
                    ),
                  ),
                  Wrap(
                    spacing: AppSpacing.x2,
                    runSpacing: AppSpacing.x2,
                    children: [
                      for (final episode in group) _chip(context, episode),
                    ],
                  ),
                  const SizedBox(height: AppSpacing.x3),
                ],
              );
            },
          ),
        ),
      ],
    );
  }

  Widget _chip(BuildContext context, Episode episode) {
    final selected = episode.id == widget.currentId;
    final watched = widget.watched.contains(episode.id);
    final hovered = _hoveredId == episode.id;
    final fg = selected
        ? Film.ink
        : (watched ? CinemaColors.dark.text : CinemaColors.dark.text2);
    final Color fill;
    final Color border;
    if (selected) {
      fill = Film.amber;
      border = Colors.transparent;
    } else if (hovered) {
      fill = Colors.white.withValues(alpha: 0.10);
      border = Colors.white.withValues(alpha: 0.22);
    } else if (watched) {
      fill = CinemaColors.dark.ember.withValues(alpha: 0.12);
      border = CinemaColors.dark.ember.withValues(alpha: 0.30);
    } else {
      fill = Colors.white.withValues(alpha: 0.04);
      border = CinemaColors.dark.line;
    }
    return MouseRegion(
      key: selected ? _currentKey : null,
      cursor: SystemMouseCursors.click,
      onEnter: (_) => setState(() => _hoveredId = episode.id),
      onExit: (_) {
        if (_hoveredId == episode.id) setState(() => _hoveredId = null);
      },
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTap: () => widget.onSelect(episode),
        child: AnimatedContainer(
          duration: AppDuration.micro,
          curve: AppDuration.ease,
          width: 72,
          height: 36,
          alignment: Alignment.center,
          decoration: BoxDecoration(
            color: fill,
            borderRadius: BorderRadius.circular(AppRadius.md),
            border: Border.all(color: border),
            boxShadow: selected
                ? [
                    BoxShadow(
                      color: Film.amber.withValues(alpha: 0.25),
                      blurRadius: 14,
                      offset: const Offset(0, 4),
                    ),
                  ]
                : null,
          ),
          child: Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              if (watched && !selected) ...[
                Icon(
                  Icons.check_rounded,
                  size: 12,
                  color: CinemaColors.dark.ember,
                ),
                const SizedBox(width: 2),
              ],
              Flexible(
                child: Text(
                  episode.title.isEmpty ? '${episode.index}' : episode.title,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  textAlign: TextAlign.center,
                  style: TextStyle(
                    fontSize: AppFontSize.xs,
                    color: fg,
                    fontWeight: selected ? FontWeight.w700 : FontWeight.w500,
                  ),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

class PlayerNotReady extends StatelessWidget {
  const PlayerNotReady({
    required this.error,
    required this.onBack,
    this.onRetry,
  });

  final String error;
  final VoidCallback onBack;
  final VoidCallback? onRetry;

  @override
  Widget build(BuildContext context) {
    return ColoredBox(
      color: const Color(0xCC000000),
      child: Center(
        child: Padding(
          padding: const EdgeInsets.all(AppSpacing.x6),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              const Icon(Icons.movie_outlined, color: Colors.white38, size: 44),
              const SizedBox(height: AppSpacing.x3),
              Text(
                error,
                textAlign: TextAlign.center,
                style: const TextStyle(color: Colors.white70),
              ),
              const SizedBox(height: AppSpacing.x4),
              Row(
                mainAxisSize: MainAxisSize.min,
                children: [
                  if (onRetry != null) ...[
                    FilledButton(
                      onPressed: onRetry,
                      child: const Text('重试'),
                    ),
                    const SizedBox(width: AppSpacing.x2),
                  ],
                  // The overlay is always dark, so the outline button cannot
                  // take the theme's light-mode foreground (it vanished).
                  OutlinedButton(
                    onPressed: onBack,
                    style: OutlinedButton.styleFrom(
                      foregroundColor: Colors.white,
                      side: const BorderSide(color: Colors.white54),
                    ),
                    child: const Text('返回'),
                  ),
                ],
              ),
            ],
          ),
        ),
      ),
    );
  }
}

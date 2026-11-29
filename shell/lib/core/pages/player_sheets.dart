import 'package:flutter/material.dart';

import '../platform/platform.dart';
import '../sp/models.dart';
import '../theme/tokens.dart';
import 'player_overlays.dart';

/// Smoked glass used by every player sheet: the picture stays faintly visible,
/// but text keeps its contrast. Flat fill, no backdrop blur — a blur rebuilt on
/// every video frame is exactly the cost the player cannot pay.
Color get _sheetTint => CinemaColors.dark.glassStrong;

/// 清晰度选择：底部弹层，选中后交给调用方切换。
void showQualitySheet(
  BuildContext context, {
  required List<Stream> streams,
  required String current,
  required ValueChanged<Stream> onSelected,
}) {
  showModalBottomSheet<void>(
    context: context,
    // Sources can expose a dozen lines; the list must scroll instead of
    // overflowing the sheet.
    isScrollControlled: true,
    backgroundColor: Colors.transparent,
    barrierColor: Colors.black54,
    constraints: BoxConstraints(
      maxHeight: MediaQuery.sizeOf(context).height * 0.62,
    ),
    builder: (sheetContext) {
      return _SheetSurface(
        child: SafeArea(
          top: false,
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              const _SheetHandle(),
              Padding(
                padding: const EdgeInsets.fromLTRB(
                  AppSpacing.x6,
                  AppSpacing.x2,
                  AppSpacing.x4,
                  AppSpacing.x3,
                ),
                child: Row(
                  crossAxisAlignment: CrossAxisAlignment.end,
                  children: [
                    Text(
                      '清晰度',
                      style: TextStyle(
                        color: CinemaColors.dark.text,
                        fontSize: AppFontSize.h2,
                        fontWeight: FontWeight.w700,
                        letterSpacing: 0.4,
                      ),
                    ),
                    const SizedBox(width: AppSpacing.x3),
                    Padding(
                      padding: const EdgeInsets.only(bottom: 3),
                      child: Text(
                        '${streams.length} 条线路',
                        style: TextStyle(
                          color: CinemaColors.dark.text3,
                          fontSize: AppFontSize.xs,
                        ),
                      ),
                    ),
                  ],
                ),
              ),
              Flexible(
                child: ListView(
                  shrinkWrap: true,
                  padding: const EdgeInsets.fromLTRB(
                    AppSpacing.x3,
                    0,
                    AppSpacing.x3,
                    AppSpacing.x4,
                  ),
                  children: [
                    for (final stream in streams)
                      _QualityRow(
                        stream: stream,
                        selected: stream.quality == current,
                        onTap: () {
                          Navigator.of(sheetContext).pop();
                          onSelected(stream);
                        },
                      ),
                  ],
                ),
              ),
            ],
          ),
        ),
      );
    },
  );
}

class _QualityRow extends StatefulWidget {
  const _QualityRow({
    required this.stream,
    required this.selected,
    required this.onTap,
  });

  final Stream stream;
  final bool selected;
  final VoidCallback onTap;

  @override
  State<_QualityRow> createState() => _QualityRowState();
}

class _QualityRowState extends State<_QualityRow> {
  bool _hover = false;

  @override
  Widget build(BuildContext context) {
    final stream = widget.stream;
    final meta = [
      if (stream.codec.isNotEmpty) stream.codec.toUpperCase(),
      if (stream.height > 0) '${stream.height}p',
      if (stream.bandwidth > 0)
        '${(stream.bandwidth / 1000000).toStringAsFixed(1)} Mbps',
    ].join(' · ');
    return MouseRegion(
      cursor: SystemMouseCursors.click,
      onEnter: (_) => setState(() => _hover = true),
      onExit: (_) => setState(() => _hover = false),
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTap: widget.onTap,
        child: AnimatedContainer(
          duration: AppDuration.micro,
          margin: const EdgeInsets.symmetric(vertical: 2),
          padding: const EdgeInsets.symmetric(
            horizontal: AppSpacing.x4,
            vertical: AppSpacing.x3,
          ),
          decoration: BoxDecoration(
            color: widget.selected
                ? CinemaColors.dark.ember.withValues(alpha: 0.16)
                : _hover
                    ? Colors.white.withValues(alpha: 0.06)
                    : Colors.transparent,
            borderRadius: BorderRadius.circular(AppRadius.lg),
            border: Border.all(
              color: widget.selected
                  ? CinemaColors.dark.ember.withValues(alpha: 0.55)
                  : Colors.transparent,
            ),
          ),
          child: Row(
            children: [
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      stream.quality.isEmpty ? stream.id : stream.quality,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        color: widget.selected
                            ? CinemaColors.dark.text
                            : CinemaColors.dark.text2,
                        fontSize: AppFontSize.bodyLg,
                        fontWeight:
                            widget.selected ? FontWeight.w700 : FontWeight.w500,
                      ),
                    ),
                    if (meta.isNotEmpty) ...[
                      const SizedBox(height: 2),
                      Text(
                        meta,
                        style: TextStyle(
                          color: CinemaColors.dark.text3,
                          fontSize: AppFontSize.xxs,
                          letterSpacing: 0.3,
                        ),
                      ),
                    ],
                  ],
                ),
              ),
              if (widget.selected)
                Icon(
                  Icons.check_circle_rounded,
                  size: 18,
                  color: CinemaColors.dark.ember,
                ),
            ],
          ),
        ),
      ),
    );
  }
}

/// 选集：桌面从右侧滑出，手机从底部升起。两者都是半透明烟熏玻璃，视频在
/// 下面继续播放，选集不再是一块实心面板。
void showEpisodesDrawer(
  BuildContext context, {
  required List<Episode> episodes,
  required String currentId,
  required Set<String> watched,
  required ValueChanged<Episode> onSelect,
}) {
  final mobile = isMobilePlatform;
  final height = MediaQuery.sizeOf(context).height;
  showGeneralDialog<void>(
    context: context,
    barrierDismissible: true,
    barrierLabel: '选集',
    barrierColor: Colors.black54,
    transitionDuration: const Duration(milliseconds: 220),
    pageBuilder: (dialogContext, _, __) {
      final content = SafeArea(
        top: !mobile,
        bottom: mobile,
        child: EpisodeDrawer(
          episodes: episodes,
          currentId: currentId,
          watched: watched,
          onSelect: (episode) {
            Navigator.of(dialogContext).pop();
            onSelect(episode);
          },
        ),
      );
      if (mobile) {
        return Align(
          alignment: Alignment.bottomCenter,
          child: Material(
            color: Colors.transparent,
            child: Container(
              height: height * 0.68,
              width: double.infinity,
              decoration: BoxDecoration(
                color: _sheetTint,
                borderRadius: const BorderRadius.vertical(
                  top: Radius.circular(CinemaLayout.stageRadius),
                ),
                border: Border(
                  top: BorderSide(color: CinemaColors.dark.line),
                ),
              ),
              child: content,
            ),
          ),
        );
      }
      return Align(
        alignment: Alignment.centerRight,
        child: Material(
          color: Colors.transparent,
          child: Container(
            width: 380,
            height: double.infinity,
            decoration: BoxDecoration(
              color: _sheetTint,
              border: Border(
                left: BorderSide(color: CinemaColors.dark.line),
              ),
            ),
            child: content,
          ),
        ),
      );
    },
    transitionBuilder: (dialogContext, animation, _, child) {
      final curve = CurvedAnimation(
        parent: animation,
        curve: Curves.easeOutCubic,
        reverseCurve: Curves.easeInCubic,
      );
      final offset = mobile ? const Offset(0, 1) : const Offset(1, 0);
      return FadeTransition(
        opacity: animation,
        child: SlideTransition(
          position:
              Tween<Offset>(begin: offset, end: Offset.zero).animate(curve),
          child: child,
        ),
      );
    },
  );
}

class _SheetSurface extends StatelessWidget {
  const _SheetSurface({required this.child});

  final Widget child;

  @override
  Widget build(BuildContext context) {
    return DecoratedBox(
      decoration: BoxDecoration(
        color: _sheetTint,
        borderRadius: const BorderRadius.vertical(
          top: Radius.circular(CinemaLayout.stageRadius),
        ),
        border: Border(
          top: BorderSide(color: CinemaColors.dark.line),
        ),
      ),
      child: child,
    );
  }
}

class _SheetHandle extends StatelessWidget {
  const _SheetHandle();

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.only(top: AppSpacing.x2, bottom: AppSpacing.x1),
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
    );
  }
}

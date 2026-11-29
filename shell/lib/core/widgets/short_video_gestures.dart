import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../player/playback_engine.dart';
import '../theme/tokens.dart';

/// Lets a page reset the temporary 2x state owned by [ShortVideoGestures].
///
/// Episode switches and the speed dialog change the real playback rate behind
/// the gesture layer's back; resetting keeps its badge and its "restore to"
/// value in sync. Resetting without restoring is the right choice before the
/// next load applies its own saved speed.
class ShortVideoGestureController {
  _ShortVideoGesturesState? _state;

  bool get boosting => _state?._boosting ?? false;

  /// True while a horizontal drag is changing the playhead. The player uses
  /// this to avoid reporting the seek itself as a playback stall.
  bool get scrubbing => _state?._scrubbing ?? false;

  /// Drops the boost state. With [restore] the rate captured at boost start is
  /// put back; pass false when the caller is about to set its own rate.
  void reset({bool restore = true, bool announce = false}) {
    _state?._resetBoost(restore: restore, announce: announce);
  }

  /// Like [reset], but waits until the previous rate is actually applied.
  /// The speed dialog uses this before reading the engine's current rate.
  Future<void> resetAsync({bool restore = true, bool announce = false}) async {
    await _state?._resetBoostAsync(restore: restore, announce: announce);
  }

  void _attach(_ShortVideoGesturesState state) => _state = state;

  void _detach(_ShortVideoGesturesState state) {
    if (identical(_state, state)) _state = null;
  }
}

/// Short-video gestures shared by the home feed and the full player.
///
/// * Long-press the left or right third for 2x. Keep holding and slide up to
///   lock it; a downward swipe that starts at the edge unlocks it.
/// * Drag horizontally anywhere on the picture to scrub, with a small preview
///   pill. The seek is committed on release so a drag does not spam the
///   decoder.
/// * Vertical swipes are forwarded to [onVerticalSwipe] unless they started at
///   the edge while 2x was locked (those exist to unlock).
///
/// The pills listen to their own [ValueNotifier]s: a scrub update rebuilds two
/// small Text widgets, never the video stack underneath.
class ShortVideoGestures extends StatefulWidget {
  const ShortVideoGestures({
    super.key,
    required this.engine,
    required this.child,
    this.controller,
    this.onTap,
    this.onDoubleTap,
    this.onSecondaryTapUp,
    this.onVerticalSwipe,
    this.enableVerticalSwipe = false,
    this.enableScrub = true,
    this.enableBoost = true,
    this.edgeFraction = 0.34,
    this.verticalSwipeVelocity = 120,
    this.safeInset = EdgeInsets.zero,
  });

  final PlaybackEngine engine;
  final Widget child;
  final ShortVideoGestureController? controller;
  final VoidCallback? onTap;
  final VoidCallback? onDoubleTap;
  final ValueChanged<TapUpDetails>? onSecondaryTapUp;

  /// -1 for the previous item, +1 for the next.
  final ValueChanged<int>? onVerticalSwipe;
  final bool enableVerticalSwipe;
  final bool enableScrub;
  final bool enableBoost;

  /// The left/right share of the width that starts a 2x boost.
  final double edgeFraction;

  /// A vertical fling faster than this switches items.
  final double verticalSwipeVelocity;

  /// Window-edge margin where a drag must not start a scrub. Desktop windows
  /// are moved/resized by grabbing their border; without this, that drag also
  /// seeked the video (the player covers the whole window, title bar included).
  final EdgeInsets safeInset;

  @override
  State<ShortVideoGestures> createState() => _ShortVideoGesturesState();
}

class _ShortVideoGesturesState extends State<ShortVideoGestures> {
  static const double _lockTravel = 36;
  static const double _pullDownRelease = 40;
  static const Duration _minSeek = Duration(milliseconds: 400);

  bool _boostActive = false;
  bool _boostLocked = false;
  bool _unlockOnSwipe = false;
  bool _dragConsumed = false;
  double _edgeTravel = 0;
  double _rateBefore = 1;

  bool _scrubbing = false;
  double _scrubStartX = 0;
  Duration _scrubOrigin = Duration.zero;
  Duration _scrubDuration = Duration.zero;

  final ValueNotifier<String?> _boostHint = ValueNotifier<String?>(null);
  final ValueNotifier<_ScrubState?> _scrub = ValueNotifier<_ScrubState?>(null);
  Timer? _hintTimer;

  bool get _boosting => _boostActive || _boostLocked;

  @override
  void initState() {
    super.initState();
    widget.controller?._attach(this);
  }

  @override
  void didUpdateWidget(ShortVideoGestures oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (!identical(oldWidget.controller, widget.controller)) {
      oldWidget.controller?._detach(this);
      widget.controller?._attach(this);
    }
    if (!identical(oldWidget.engine, widget.engine) && _boosting) {
      _resetBoost(restore: false);
    }
  }

  @override
  void dispose() {
    widget.controller?._detach(this);
    _hintTimer?.cancel();
    _boostHint.dispose();
    _scrub.dispose();
    super.dispose();
  }

  double _width() {
    final size = context.size;
    if (size != null && size.width > 0) return size.width;
    return MediaQuery.sizeOf(context).width;
  }

  bool _atEdge(double x, double width) {
    return x <= width * widget.edgeFraction ||
        x >= width * (1 - widget.edgeFraction);
  }

  void _setHint(String? text, {Duration? clearAfter}) {
    _hintTimer?.cancel();
    _boostHint.value = text;
    if (text != null && clearAfter != null) {
      _hintTimer = Timer(clearAfter, () {
        if (mounted) _boostHint.value = null;
      });
    }
  }

  void _startBoost(LongPressStartDetails details) {
    if (!widget.enableBoost || _scrubbing) return;
    final width = _width();
    if (!_atEdge(details.localPosition.dx, width)) return;
    final snapshot = widget.engine.snapshot.value;
    // No picture yet means nothing to accelerate into.
    if (!snapshot.ready) return;
    _boostActive = true;
    _boostLocked = false;
    _rateBefore = snapshot.rate;
    unawaited(widget.engine.setRate(2.0));
    unawaited(HapticFeedback.selectionClick());
    _setHint('2× 倍速 · 上滑锁定');
  }

  void _moveBoost(LongPressMoveUpdateDetails details) {
    if (!_boostActive) return;
    final dy = details.offsetFromOrigin.dy;
    if (!_boostLocked && dy < -_lockTravel) {
      _boostLocked = true;
      unawaited(HapticFeedback.mediumImpact());
      // The lock stays on; only the badge goes away, or it would sit over the
      // picture for the rest of the episode.
      _setHint(
        '2× 已锁定 · 边缘下滑退出',
        clearAfter: const Duration(milliseconds: 1800),
      );
    } else if (_boostLocked && dy > _pullDownRelease) {
      _resetBoost(restore: true, announce: true);
    }
  }

  void _endBoost(LongPressEndDetails details) {
    if (!_boostActive) return;
    if (_boostLocked) {
      // Finger up keeps 2x; the badge is only an acknowledgement and fades.
      _setHint(
        '2× 已锁定 · 边缘下滑退出',
        clearAfter: const Duration(milliseconds: 1800),
      );
      return;
    }
    _resetBoost(restore: true);
  }

  void _resetBoost({bool restore = true, bool announce = false}) {
    unawaited(_resetBoostAsync(restore: restore, announce: announce));
  }

  Future<void> _resetBoostAsync({
    bool restore = true,
    bool announce = false,
  }) async {
    final was = _boosting;
    final rate = _rateBefore;
    _boostActive = false;
    _boostLocked = false;
    _unlockOnSwipe = false;
    if (announce) {
      _setHint(
        '已退出 2×',
        clearAfter: const Duration(milliseconds: 700),
      );
    } else {
      _setHint(null);
    }
    if (was && restore) {
      try {
        await widget.engine.setRate(rate);
      } on Object {
        // The engine may already be loading the next episode.
      }
    }
  }

  void _verticalStart(DragStartDetails details) {
    _dragConsumed = false;
    _edgeTravel = 0;
    _unlockOnSwipe =
        _boostLocked && _atEdge(details.localPosition.dx, _width());
  }

  void _verticalUpdate(DragUpdateDetails details) {
    if (!_unlockOnSwipe || _dragConsumed) return;
    _edgeTravel += details.delta.dy;
    if (_edgeTravel > _lockTravel) {
      _dragConsumed = true;
      _resetBoost(restore: true, announce: true);
    }
  }

  void _verticalEnd(DragEndDetails details) {
    if (_dragConsumed) {
      _dragConsumed = false;
      _unlockOnSwipe = false;
      return;
    }
    if (_unlockOnSwipe) {
      // An upward edge swipe while locked should not also change episode.
      _unlockOnSwipe = false;
      return;
    }
    final callback = widget.onVerticalSwipe;
    if (!widget.enableVerticalSwipe || callback == null) return;
    final velocity = details.primaryVelocity ?? 0;
    if (velocity < -widget.verticalSwipeVelocity) {
      callback(1);
    } else if (velocity > widget.verticalSwipeVelocity) {
      callback(-1);
    }
  }

  bool _insideSafeInset(Offset point) {
    final inset = widget.safeInset;
    if (inset == EdgeInsets.zero) return false;
    final size = context.size;
    if (size == null || size.isEmpty) return false;
    return point.dx < inset.left ||
        point.dx > size.width - inset.right ||
        point.dy < inset.top ||
        point.dy > size.height - inset.bottom;
  }

  void _scrubStart(DragStartDetails details) {
    if (!widget.enableScrub || _boosting) return;
    // A drag that starts on the window border belongs to the OS.
    if (_insideSafeInset(details.localPosition)) return;
    final snapshot = widget.engine.snapshot.value;
    if (snapshot.duration <= Duration.zero) return;
    _scrubbing = true;
    _scrubStartX = details.localPosition.dx;
    _scrubOrigin = widget.engine.position.value;
    _scrubDuration = snapshot.duration;
    _scrub.value = _ScrubState(position: _scrubOrigin, delta: Duration.zero);
  }

  void _scrubUpdate(DragUpdateDetails details) {
    if (!_scrubbing) return;
    final width = _width();
    if (width <= 0) return;
    final dx = details.localPosition.dx - _scrubStartX;
    // Full width covers three quarters of the episode: short enough to feel
    // responsive on a two-minute episode, long enough to skip ahead in a film.
    final spanMs = _scrubDuration.inMilliseconds * 0.75;
    final targetMs = (_scrubOrigin.inMilliseconds + dx / width * spanMs)
        .clamp(0, _scrubDuration.inMilliseconds)
        .round();
    final target = Duration(milliseconds: targetMs);
    _scrub.value = _ScrubState(
      position: target,
      delta: target - _scrubOrigin,
    );
  }

  void _scrubEnd(DragEndDetails details) {
    if (!_scrubbing) return;
    _scrubbing = false;
    final preview = _scrub.value;
    _scrub.value = null;
    if (preview == null || preview.delta.abs() < _minSeek) return;
    unawaited(widget.engine.seek(preview.position));
    unawaited(HapticFeedback.selectionClick());
  }

  void _scrubCancel() {
    if (!_scrubbing) return;
    _scrubbing = false;
    _scrub.value = null;
  }

  @override
  Widget build(BuildContext context) {
    return GestureDetector(
      behavior: HitTestBehavior.opaque,
      onTap: widget.onTap,
      onDoubleTap: widget.onDoubleTap,
      onSecondaryTapUp: widget.onSecondaryTapUp,
      onLongPressStart: widget.enableBoost ? _startBoost : null,
      onLongPressMoveUpdate: widget.enableBoost ? _moveBoost : null,
      onLongPressEnd: widget.enableBoost ? _endBoost : null,
      onHorizontalDragStart: widget.enableScrub ? _scrubStart : null,
      onHorizontalDragUpdate: widget.enableScrub ? _scrubUpdate : null,
      onHorizontalDragEnd: widget.enableScrub ? _scrubEnd : null,
      onHorizontalDragCancel: widget.enableScrub ? _scrubCancel : null,
      onVerticalDragStart: _verticalStart,
      onVerticalDragUpdate: _verticalUpdate,
      onVerticalDragEnd: _verticalEnd,
      child: Stack(
        fit: StackFit.expand,
        children: [
          widget.child,
          Positioned(
            top: MediaQuery.paddingOf(context).top + 84,
            left: 0,
            right: 0,
            child: IgnorePointer(
              child: Center(
                child: ValueListenableBuilder<String?>(
                  valueListenable: _boostHint,
                  builder: (context, hint, _) {
                    return AnimatedSwitcher(
                      duration: AppDuration.micro,
                      child: hint == null
                          ? const SizedBox.shrink(key: ValueKey('no-boost'))
                          : _GesturePill(
                              key: ValueKey(hint),
                              icon: Icons.fast_forward_rounded,
                              label: hint,
                              accent: CinemaColors.dark.gold,
                            ),
                    );
                  },
                ),
              ),
            ),
          ),
          Positioned.fill(
            child: IgnorePointer(
              child: Center(
                child: ValueListenableBuilder<_ScrubState?>(
                  valueListenable: _scrub,
                  builder: (context, preview, _) {
                    return AnimatedOpacity(
                      opacity: preview == null ? 0 : 1,
                      duration: AppDuration.micro,
                      child: preview == null
                          ? const SizedBox.shrink()
                          : _ScrubPill(preview: preview),
                    );
                  },
                ),
              ),
            ),
          ),
        ],
      ),
    );
  }
}

class _GesturePill extends StatelessWidget {
  const _GesturePill({
    super.key,
    required this.icon,
    required this.label,
    this.accent,
  });

  final IconData icon;
  final String label;
  final Color? accent;

  @override
  Widget build(BuildContext context) {
    return DecoratedBox(
      decoration: BoxDecoration(
        color: AppColors.darkGlassStrong,
        borderRadius: BorderRadius.circular(AppRadius.pill),
        border: Border.all(color: AppColors.darkGlassStrongBorder),
      ),
      child: Padding(
        padding: const EdgeInsets.symmetric(
          horizontal: AppSpacing.x4,
          vertical: AppSpacing.x2,
        ),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            Icon(icon, size: 16, color: accent ?? CinemaColors.dark.text),
            const SizedBox(width: AppSpacing.x2),
            Text(
              label,
              style: TextStyle(
                color: CinemaColors.dark.text,
                fontSize: AppFontSize.xs,
                fontWeight: FontWeight.w600,
                letterSpacing: 0.2,
              ),
            ),
          ],
        ),
      ),
    );
  }
}

class _ScrubPill extends StatelessWidget {
  const _ScrubPill({required this.preview});

  final _ScrubState preview;

  @override
  Widget build(BuildContext context) {
    final forward = preview.delta >= Duration.zero;
    final seconds = preview.delta.inSeconds;
    final sign = seconds >= 0 ? '+' : '-';
    final abs = seconds.abs();
    final deltaLabel = abs >= 60
        ? '$sign${abs ~/ 60}:${(abs % 60).toString().padLeft(2, '0')}'
        : '$sign${abs}s';
    return DecoratedBox(
      decoration: BoxDecoration(
        color: AppColors.darkGlassStrong,
        borderRadius: BorderRadius.circular(AppRadius.lg),
        border: Border.all(color: AppColors.darkGlassStrongBorder),
      ),
      child: Padding(
        padding: const EdgeInsets.symmetric(
          horizontal: AppSpacing.x4,
          vertical: AppSpacing.x3,
        ),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            Icon(
              forward ? Icons.fast_forward_rounded : Icons.fast_rewind_rounded,
              size: 20,
              color: CinemaColors.dark.text,
            ),
            const SizedBox(width: AppSpacing.x3),
            Text(
              _format(preview.position),
              style: TextStyle(
                color: CinemaColors.dark.text,
                fontSize: AppFontSize.h1,
                fontWeight: FontWeight.w700,
                fontFeatures: const [FontFeature.tabularFigures()],
              ),
            ),
            const SizedBox(width: AppSpacing.x3),
            Text(
              deltaLabel,
              style: TextStyle(
                color: CinemaColors.dark.text2,
                fontSize: AppFontSize.xs,
                fontFeatures: const [FontFeature.tabularFigures()],
              ),
            ),
          ],
        ),
      ),
    );
  }

  static String _format(Duration value) {
    final total = value.inSeconds;
    final minutes = (total ~/ 60).toString().padLeft(2, '0');
    final seconds = (total % 60).toString().padLeft(2, '0');
    return '$minutes:$seconds';
  }
}

class _ScrubState {
  const _ScrubState({required this.position, required this.delta});

  final Duration position;
  final Duration delta;
}

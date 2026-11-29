import 'dart:math' as math;
import 'dart:ui' show PointMode;

import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/scheduler.dart';

import '../../core/widgets/film.dart';

/// The first frame of the process: a light title card, not a spinner page.
///
/// The logo is enlarged into a circle whose top third shows along the bottom
/// edge — only the crown of the disc is visible, spanning the full window
/// width. Its red/orange sweep turns slowly so the rotation reads without a
/// highlight. The red pass filling the wordmark is the real startup progress:
/// core update check, library data, account, first feed, first playable
/// stream, first video frame. Fully red means the first screen is ready.
class WelcomePage extends StatefulWidget {
  const WelcomePage({
    super.key,
    required this.status,
    this.progress,
    this.failed = false,
  });

  final String status;

  /// 0..1 readiness of the launch; null means "not reported yet".
  final double? progress;
  final bool failed;

  @override
  State<WelcomePage> createState() => _WelcomePageState();
}

class _WelcomePageState extends State<WelcomePage>
    with TickerProviderStateMixin {
  // Neutral paper: a light grey-white with no yellow/cream cast.
  static const Color paper = Color(0xFFF5F6F8);
  static const Color paperDeep = Color(0xFFE8EBEF);
  static const Color paperLight = Color(0xFFFAFBFD);
  static const Color ink = Color(0xFF111216);
  static const Color inkSoft = Color(0xFF6F7379);
  static const Color red = Color(0xFFD92D20);
  static const Color dot = Color(0x14111216);

  /// The displayed fill chases the reported progress continuously instead of
  /// snapping to it: exponential smoothing never produces a staircase, which
  /// read as stutter even when the underlying stages were fine.
  late final ValueNotifier<double> _shown = ValueNotifier<double>(
    (widget.progress ?? 0).clamp(0.0, 1.0),
  );
  late final Ticker _ticker = createTicker(_onTick);
  Duration _lastTick = Duration.zero;
  bool _reduceMotion = false;

  late final AnimationController _rise = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 1250),
  )..forward();

  late final AnimationController _line = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 2450),
  )..forward();
  late final Animation<double> _lineFade = CurvedAnimation(
    parent: _line,
    curve: const Interval(0.633, 1, curve: Curves.easeOut),
  );

  @override
  void initState() {
    super.initState();
    _ticker.start();
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    _reduceMotion = MediaQuery.maybeOf(context)?.disableAnimations ?? false;
    if (_reduceMotion) {
      _shown.value = (widget.progress ?? 0).clamp(0.0, 1.0);
      _line.value = 1;
      _rise.value = 1;
    }
  }

  void _onTick(Duration elapsed) {
    final dt = (elapsed - _lastTick).inMicroseconds / 1e6;
    _lastTick = elapsed;
    if (dt <= 0 || dt > 0.25) return;
    final target = (widget.progress ?? 0).clamp(0.0, 1.0);
    if (_reduceMotion) {
      _shown.value = target;
      return;
    }
    // While a stage is still working, let the colour creep a little so the
    // card never looks frozen — but never reach the next stage's value.
    // Never creep near the end: a bar sitting at "Playe|r" read as a hang.
    final ceiling = target < 1 ? math.min(target + 0.012, 0.84) : 1.0;
    final shown = _shown.value;
    if (shown >= ceiling) return;
    final k = 1 - math.exp(-dt * 1.9);
    var next = shown + (ceiling - shown) * k;
    if (ceiling - next < 0.0015) next = ceiling;
    _shown.value = next.clamp(0.0, 1.0);
  }

  @override
  void dispose() {
    _ticker.dispose();
    _shown.dispose();
    _rise.dispose();
    _line.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final size = MediaQuery.sizeOf(context);
    final visible = size.height / 3;
    // Radius of a circle whose arc passes through both bottom corners and
    // rises exactly [visible] at the centre.
    final radius =
        (size.width * size.width / 4 + visible * visible) / (2 * visible);
    final painterHeight = visible + 14;
    final painterTop = size.height - painterHeight;
    final textSize = (size.width * 0.135).clamp(44.0, 92.0);
    return ColoredBox(
      color: paper,
      child: Stack(
        fit: StackFit.expand,
        children: [
          // Base sheet: a light diagonal wash instead of a flat white.
          const DecoratedBox(
            decoration: BoxDecoration(
              gradient: LinearGradient(
                begin: Alignment(-0.9, -1),
                end: Alignment(0.8, 1),
                colors: [paperLight, paper, Color(0xFFEDF0F3)],
                stops: [0, 0.52, 1],
              ),
            ),
          ),
          // Light pool upper left and a softer corner lower right.
          const DecoratedBox(
            decoration: BoxDecoration(
              gradient: RadialGradient(
                center: Alignment(-0.55, -0.72),
                radius: 1.05,
                colors: [Color(0xFFFFFFFF), Color(0x00FFFFFF)],
                stops: [0, 1],
              ),
            ),
          ),
          const DecoratedBox(
            decoration: BoxDecoration(
              gradient: RadialGradient(
                center: Alignment(0.75, 1.15),
                radius: 1.0,
                colors: [paperDeep, Color(0x00E8EBEF)],
                stops: [0, 1],
              ),
            ),
          ),
          // A printed dot grid, like a contact sheet: texture, not an object.
          const Positioned.fill(
            child: RepaintBoundary(
              child: IgnorePointer(
                child: CustomPaint(painter: _DotGridPainter()),
              ),
            ),
          ),
          // One broad light sweep across the sheet.
          const Positioned.fill(
            child: IgnorePointer(
              child: DecoratedBox(
                decoration: BoxDecoration(
                  gradient: LinearGradient(
                    begin: Alignment(-0.75, -1),
                    end: Alignment(0.75, 1),
                    colors: [
                      Color(0x00FFFFFF),
                      Color(0x7AFFFFFF),
                      Color(0x00FFFFFF),
                    ],
                    stops: [0.38, 0.5, 0.62],
                  ),
                ),
              ),
            ),
          ),
          Positioned(
            left: 0,
            right: 0,
            top: painterTop,
            height: painterHeight,
            child: AnimatedBuilder(
              animation: _rise,
              builder: (context, child) {
                final t = Curves.easeOutCubic.transform(_rise.value);
                return Opacity(
                  opacity: t,
                  child: Transform.translate(
                    offset: Offset(0, 14 * (1 - t)),
                    child: child,
                  ),
                );
              },
              child: RepaintBoundary(
                child: CustomPaint(
                  size: Size(size.width, painterHeight),
                  painter: _DomePainter(
                    radius: radius,
                    center: Offset(
                      size.width / 2,
                      painterHeight - visible + radius,
                    ),
                  ),
                ),
              ),
            ),
          ),
          Align(
            alignment: const Alignment(0, -0.18),
            child: RepaintBoundary(
              child: Padding(
                padding: const EdgeInsets.symmetric(horizontal: 32),
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    _Wordmark(fill: _shown, size: textSize),
                    const SizedBox(height: 24),
                    FadeTransition(
                      opacity: _lineFade,
                      child: SlideTransition(
                        position: Tween<Offset>(
                          begin: const Offset(0, 0.35),
                          end: Offset.zero,
                        ).animate(_lineFade),
                        child: Text(
                          '好戏，即将开始',
                          textAlign: TextAlign.center,
                          style: Film.body(
                            (size.width * 0.042).clamp(16.0, 21.0),
                            color: inkSoft,
                            weight: FontWeight.w500,
                            height: 1.4,
                          ).copyWith(
                            fontFamily: Film.displayFamily,
                            fontFamilyFallback: Film.displayFallback,
                            letterSpacing: 3.4,
                            // The ambient style can carry a decoration; an
                            // inherited underline drew a yellow bar here.
                            decoration: TextDecoration.none,
                            decorationColor: Colors.transparent,
                          ),
                        ),
                      ),
                    ),
                    if (widget.failed) ...[
                      const SizedBox(height: 34),
                      Container(width: 28, height: 1, color: red),
                      const SizedBox(height: 14),
                      Text(
                        widget.status,
                        textAlign: TextAlign.center,
                        style:
                            Film.body(12.5, color: red, height: 1.5).copyWith(
                          decoration: TextDecoration.none,
                          decorationColor: Colors.transparent,
                        ),
                      ),
                    ],
                  ],
                ),
              ),
            ),
          ),
        ],
      ),
    );
  }
}

/// The enlarged logo: a very large circle cropped to its top third, filled by
/// a red/orange sweep that turns slowly.
class _DomePainter extends CustomPainter {
  const _DomePainter({
    required this.radius,
    required this.center,
  });

  final double radius;
  final Offset center;

  /// A linear ramp, not a sweep: the user asked for a straight gradient
  /// across the disc. A rotating sweep read as a smeared pinwheel.
  static const List<Color> _colors = [
    Color(0xFFF07A33),
    Color(0xFFE2543C),
    Color(0xFFD92D20),
    Color(0xFFB3140F),
  ];

  static const List<double> _stops = [0, 0.38, 0.68, 1];

  @override
  void paint(Canvas canvas, Size size) {
    final rect = Rect.fromCircle(center: center, radius: radius);
    final shader = LinearGradient(
      begin: Alignment.topLeft,
      end: Alignment.bottomRight,
      colors: _colors,
      stops: _stops,
    ).createShader(rect);
    canvas.drawCircle(center, radius, Paint()..shader = shader);
    // Hairline inside the rim, the way a printed disc has an edge.
    canvas.drawCircle(
      center,
      radius - 0.75,
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = 1
        ..color = const Color(0x1AFFFFFF),
    );
  }

  @override
  bool shouldRepaint(_DomePainter oldDelegate) =>
      oldDelegate.radius != radius || oldDelegate.center != center;
}

/// The wordmark as one text layer painted by a two-tone gradient: the red half
/// slides in from the left with [fill]. One layer means no second copy can
/// drift a pixel and leave an ink fringe under the red.
class _Wordmark extends StatelessWidget {
  const _Wordmark({required this.fill, required this.size});

  final ValueListenable<double> fill;
  final double size;

  @override
  Widget build(BuildContext context) {
    final style = Film.display(
      size,
      color: Colors.white,
      // Taller than the glyphs: the descender of "y" must stay inside the
      // Stack, or the default clip cuts its tail.
      height: 1.16,
      letterSpacing: -size * 0.028,
    ).copyWith(
      decoration: TextDecoration.none,
      decorationColor: Colors.transparent,
    );
    return MediaQuery(
      // The wordmark is a mark, not body copy: do not let the system text
      // scale break the single line.
      data: MediaQuery.of(context).copyWith(textScaler: TextScaler.noScaling),
      child: FittedBox(
        fit: BoxFit.scaleDown,
        child: RepaintBoundary(
          child: Stack(
            clipBehavior: Clip.none,
            children: [
              Text(
                'Free Player',
                maxLines: 1,
                style: style.copyWith(color: _WelcomePageState.ink),
              ),
              AnimatedBuilder(
                animation: fill,
                builder: (context, child) {
                  return ClipRect(
                    clipper: _RevealClipper(fill.value.clamp(0.0, 1.0)),
                    child: child,
                  );
                },
                child: Text(
                  'Free Player',
                  maxLines: 1,
                  style: style.copyWith(color: _WelcomePageState.red),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

/// Clips the red wordmark to the filled fraction. A clip keeps the text
/// layout constant; rebuilding a shader every frame cost more than it looked.
class _RevealClipper extends CustomClipper<Rect> {
  const _RevealClipper(this.fraction);

  final double fraction;

  @override
  Rect getClip(Size size) =>
      Rect.fromLTWH(0, 0, size.width * fraction.clamp(0.0, 1.0), size.height);

  @override
  bool shouldReclip(_RevealClipper oldClipper) =>
      oldClipper.fraction != fraction;
}

class _DotGridPainter extends CustomPainter {
  const _DotGridPainter();

  @override
  void paint(Canvas canvas, Size size) {
    final paint = Paint()
      ..color = _WelcomePageState.dot
      ..strokeWidth = 1.4
      ..strokeCap = StrokeCap.round;
    final points = <Offset>[];
    const step = 24.0;
    for (var y = step / 2; y < size.height; y += step) {
      for (var x = step / 2; x < size.width; x += step) {
        points.add(Offset(x, y));
      }
    }
    canvas.drawPoints(PointMode.points, points, paint);
  }

  @override
  bool shouldRepaint(covariant CustomPainter oldDelegate) => false;
}

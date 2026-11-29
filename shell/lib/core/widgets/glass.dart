import 'dart:ui' show ImageFilter;

import 'package:flutter/material.dart';

import '../theme/app_theme.dart';
import '../theme/tokens.dart';

/// Frosted panel: blur what is behind it, then tint it with the theme's glass
/// colour (dark glass in dark mode, white glass in light mode).
class GlassPanel extends StatelessWidget {
  const GlassPanel({
    super.key,
    required this.child,
    this.padding,
    this.radius = AppRadius.lg,
    this.blur = 18,
    this.tint,
    this.border = true,
    this.constraints,
  });

  final Widget child;
  final EdgeInsetsGeometry? padding;
  final double radius;
  final double blur;
  final Color? tint;
  final bool border;
  final BoxConstraints? constraints;

  @override
  Widget build(BuildContext context) {
    final colors = AppTokens.of(context).colors;
    return ConstrainedBox(
      constraints: constraints ?? const BoxConstraints(),
      child: ClipRRect(
        borderRadius: BorderRadius.circular(radius),
        child: BackdropFilter(
          filter: ImageFilter.blur(sigmaX: blur, sigmaY: blur),
          child: Container(
            padding: padding,
            decoration: BoxDecoration(
              color: tint ?? colors.glass,
              borderRadius: BorderRadius.circular(radius),
              border: border ? Border.all(color: colors.glassBorder) : null,
            ),
            child: child,
          ),
        ),
      ),
    );
  }
}

/// Cheap glass: the same tint and border as [GlassPanel] without a second
/// backdrop blur. Use it for large content areas already sitting on the
/// blurred atmosphere layer.
class GlassSurface extends StatelessWidget {
  const GlassSurface({
    super.key,
    required this.child,
    this.padding,
    this.radius = AppRadius.lg,
    this.tint,
    this.border = true,
  });

  final Widget child;
  final EdgeInsetsGeometry? padding;
  final double radius;
  final Color? tint;
  final bool border;

  @override
  Widget build(BuildContext context) {
    final colors = AppTokens.of(context).colors;
    return Container(
      padding: padding,
      decoration: BoxDecoration(
        color: tint ?? colors.glass,
        borderRadius: BorderRadius.circular(radius),
        border: border ? Border.all(color: colors.glassBorder) : null,
      ),
      child: child,
    );
  }
}

/// The room every page sits in: no cover, no blur, no decode. Two red lamps
/// light the corners; the room follows the window theme, so the pages are ink
/// in dark and paper white in light.
class AtmosphereBackground extends StatelessWidget {
  const AtmosphereBackground({super.key, required this.child});

  final Widget child;

  @override
  Widget build(BuildContext context) {
    final dark = Theme.of(context).brightness == Brightness.dark;
    return Stack(
      fit: StackFit.expand,
      children: [
        Positioned.fill(
          child: RepaintBoundary(
            child: Stack(
              fit: StackFit.expand,
              children: [
                // A neutral room, lit from above: graphite at night, paper in
                // daylight. The brand red is an accent for action and
                // selection only — a red band across the top made every page
                // read as a warning banner.
                DecoratedBox(
                  decoration: BoxDecoration(
                    gradient: LinearGradient(
                      begin: Alignment.topCenter,
                      end: Alignment.bottomCenter,
                      colors: dark
                          ? const [
                              Color(0xFF111318),
                              Color(0xFF0E1013),
                              Color(0xFF0B0C0E),
                            ]
                          : const [
                              Color(0xFFFBFBF9),
                              Color(0xFFF7F7F5),
                              Color(0xFFEFEFEC),
                            ],
                      stops: const [0, 0.45, 1],
                    ),
                  ),
                ),
                // The projector spill: a wide, soft highlight at the top, no
                // colour of its own.
                DecoratedBox(
                  decoration: BoxDecoration(
                    gradient: RadialGradient(
                      center: const Alignment(0, -1.15),
                      radius: 1.35,
                      colors: dark
                          ? const [
                              Color(0x14FFFFFF),
                              Color(0x00131519),
                            ]
                          : const [
                              Color(0xCCFFFFFF),
                              Color(0x00FFFFFF),
                            ],
                      stops: const [0, 1],
                    ),
                  ),
                ),
                CustomPaint(
                  isComplex: true,
                  willChange: false,
                  painter: _ScreeningRoomPainter(dark: dark),
                ),
              ],
            ),
          ),
        ),
        child,
      ],
    );
  }
}

class _ScreeningRoomPainter extends CustomPainter {
  const _ScreeningRoomPainter({required this.dark});

  final bool dark;

  @override
  void paint(Canvas canvas, Size size) {
    final rect = Offset.zero & size;

    // Keep the picture reading as a room: darker top and bottom, lit centre.
    canvas.drawRect(
      rect,
      Paint()
        ..shader = LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          colors: dark
              ? const [
                  Color(0x400B0C0E),
                  Color(0x140B0C0E),
                  Color(0xA80B0C0E),
                ]
              : const [
                  Color(0x0A111216),
                  Color(0x00111216),
                  Color(0x12111216),
                ],
          stops: const [0, 0.44, 1],
        ).createShader(rect),
    );
    canvas.drawRect(
      rect,
      Paint()
        ..shader = RadialGradient(
          center: Alignment.center,
          radius: 1.15,
          colors: dark
              ? const [Colors.transparent, Color(0x590B0C0E)]
              : const [Colors.transparent, Color(0x14111216)],
          stops: const [0.55, 1],
        ).createShader(rect),
    );

    final mark = Paint()
      ..color = dark ? const Color(0x1AF3F1EC) : const Color(0x1F15161A)
      ..strokeWidth = 1;
    void corner(Offset origin, double dx, double dy) {
      canvas.drawLine(origin, origin + Offset(12 * dx, 0), mark);
      canvas.drawLine(origin, origin + Offset(0, 12 * dy), mark);
    }

    corner(const Offset(18, 18), 1, 1);
    corner(Offset(size.width - 18, 18), -1, 1);
    corner(Offset(size.width - 18, size.height - 18), -1, -1);
    corner(Offset(18, size.height - 18), 1, -1);
  }

  @override
  bool shouldRepaint(_ScreeningRoomPainter oldDelegate) =>
      oldDelegate.dark != dark;
}

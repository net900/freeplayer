import 'dart:math' show cos, sin;
import 'package:flutter/material.dart';

import '../agent_bridge/agent_probe.dart';
import '../theme/app_theme.dart';
import '../theme/tokens.dart';
import 'cover_image.dart';

/// Film Light: the visual language for every page except the short-drama feed.
///
/// The page is a lightbox, not a dashboard. Artwork stays visible edge to edge;
/// type sits directly on it behind a single soft projector wash. There are no
/// large opaque panels and no card-per-section template. Cue lines, timecodes
/// and a serif display face carry the identity.
abstract final class Film {
  // The palette follows the window brightness: ink in dark, paper in light,
  // with the brand red in both. AppShell sets it before the MaterialApp is
  // built, so a theme switch rebuilds the pages with the other set.
  static Brightness _brightness = Brightness.dark;

  static void useBrightness(Brightness value) => _brightness = value;

  static bool get _dark => _brightness == Brightness.dark;

  // Silver Screen palette: graphite / paper neutrals with a single vermilion.
  // The light set is a neutral paper (never cream) and the accent sits a step
  // deeper so red body text passes on white.
  static Color get ink =>
      _dark ? const Color(0xFF0C0D0F) : const Color(0xFFF4F4F2);
  static Color get inkSoft =>
      _dark ? const Color(0xFF131519) : const Color(0xFFFFFFFF);
  static Color get silver =>
      _dark ? const Color(0xFFF3F1EC) : const Color(0xFF15161A);
  static Color get silverDim =>
      _dark ? const Color(0xFFA6A29A) : const Color(0xFF54565C);
  static Color get silverFaint =>
      _dark ? const Color(0xFF787671) : const Color(0xFF7A7C82);
  static Color get amber =>
      _dark ? const Color(0xFFE2543C) : const Color(0xFFC33A26);
  static Color get oxide =>
      _dark ? const Color(0xFFD0442E) : const Color(0xFFB02E1C);
  static Color get cyan =>
      _dark ? const Color(0xFF8FB6BE) : const Color(0xFF2E6B76);
  static Color get hairline =>
      _dark ? const Color(0x24FFFFFF) : const Color(0x1F15161A);
  static Color get hairlineStrong =>
      _dark ? const Color(0x4DFFFFFF) : const Color(0x3815161A);

  /// One display face for the whole app: a heavy geometric sans. The old
  /// SimSun headline read as thin at large sizes on Windows and made every
  /// page feel like a different product.
  static const String displayFamily = 'Microsoft YaHei UI';
  static const List<String> displayFallback = [
    'Microsoft YaHei',
    'PingFang SC',
    'Noto Sans CJK SC',
    'Noto Sans SC',
    'sans-serif',
  ];

  static const String monoFamily = 'Consolas';
  static const List<String> monoFallback = [
    'SF Mono',
    'Menlo',
    'Roboto Mono',
    'monospace',
  ];

  static TextStyle display(
    double size, {
    Color? color,
    FontWeight weight = FontWeight.w800,
    double height = 1.12,
    double letterSpacing = -0.45,
  }) {
    return TextStyle(
      fontFamily: displayFamily,
      fontFamilyFallback: displayFallback,
      fontSize: size,
      height: height,
      fontWeight: weight,
      letterSpacing: letterSpacing,
      color: color ?? silver,
    );
  }

  static TextStyle mono(
    double size, {
    Color? color,
    FontWeight weight = FontWeight.w400,
    double letterSpacing = 1.1,
  }) {
    return TextStyle(
      fontFamily: monoFamily,
      fontFamilyFallback: monoFallback,
      fontSize: size,
      height: 1.2,
      fontWeight: weight,
      letterSpacing: letterSpacing,
      color: color ?? silverDim,
      fontFeatures: const [FontFeature.tabularFigures()],
    );
  }

  static TextStyle body(
    double size, {
    Color? color,
    double height = 1.62,
    FontWeight weight = FontWeight.w500,
  }) {
    return TextStyle(
      fontSize: size,
      height: height,
      fontWeight: weight,
      color: color ?? silverDim,
    );
  }
}

/// A soft wash from the projector. It is a plain gradient (no blur): it keeps
/// white type readable while leaving the artwork visible rather than covering
/// it with a panel.
class ProjectorBeam extends StatelessWidget {
  const ProjectorBeam({
    super.key,
    this.alignment = Alignment.topRight,
    this.strength = 0.34,
    this.color = const Color(0xFFFFFFFF),
  });

  final Alignment alignment;
  final double strength;
  final Color color;

  @override
  Widget build(BuildContext context) {
    return IgnorePointer(
      child: DecoratedBox(
        decoration: BoxDecoration(
          gradient: RadialGradient(
            center: alignment,
            radius: 1.25,
            colors: [
              color.withValues(alpha: strength),
              color.withValues(alpha: strength * 0.35),
              Colors.transparent,
            ],
            stops: const [0, 0.42, 1],
          ),
        ),
      ),
    );
  }
}

/// 1px cue line with a small square: the structural motif of the language.
class CueLine extends StatelessWidget {
  const CueLine({
    super.key,
    this.color,
    this.startSquare = false,
    this.endSquare = true,
    this.indent = 0,
  });

  final Color? color;
  final bool startSquare;
  final bool endSquare;
  final double indent;

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: EdgeInsets.only(left: indent),
      child: Row(
        children: [
          if (startSquare) ...[
            Container(width: 4, height: 4, color: Film.amber),
            const SizedBox(width: 8),
          ],
          Expanded(
            child: Container(height: 1, color: color ?? Film.hairline),
          ),
          if (endSquare) ...[
            const SizedBox(width: 8),
            Container(width: 4, height: 4, color: Film.amber),
          ],
        ],
      ),
    );
  }
}

class FilmHeader extends StatelessWidget {
  const FilmHeader({
    super.key,
    required this.title,
    this.eyebrow = '',
    this.subtitle = '',
    this.trailing,
    this.titleSize = 52,
    this.padding = EdgeInsets.zero,
  });

  final String title;
  final String eyebrow;
  final String subtitle;
  final Widget? trailing;
  final double titleSize;
  final EdgeInsetsGeometry padding;

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: padding,
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              if (eyebrow.isNotEmpty) ...[
                Text(
                  eyebrow.toUpperCase(),
                  style: Film.mono(
                    10,
                    color: Film.amber,
                    weight: FontWeight.w700,
                    letterSpacing: 2.6,
                  ),
                ),
                const SizedBox(width: 14),
              ],
              const Expanded(child: CueLine(endSquare: false)),
              if (trailing != null) ...[
                const SizedBox(width: 16),
                trailing!,
              ],
            ],
          ),
          const SizedBox(height: 14),
          Text(
            title,
            maxLines: 2,
            overflow: TextOverflow.ellipsis,
            style: Film.display(titleSize),
          ),
          if (subtitle.isNotEmpty) ...[
            const SizedBox(height: 10),
            ConstrainedBox(
              constraints: const BoxConstraints(maxWidth: 620),
              child: Text(
                subtitle,
                maxLines: 2,
                overflow: TextOverflow.ellipsis,
                style: Film.body(13.5, color: Film.silverDim),
              ),
            ),
          ],
        ],
      ),
    );
  }
}

class FilmSectionTitle extends StatelessWidget {
  const FilmSectionTitle({
    super.key,
    required this.title,
    this.index = '',
    this.trailing,
    this.padding = EdgeInsets.zero,
  });

  final String title;
  final String index;
  final Widget? trailing;
  final EdgeInsetsGeometry padding;

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: padding,
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.baseline,
        textBaseline: TextBaseline.alphabetic,
        children: [
          if (index.isNotEmpty) ...[
            Text(
              index,
              style: Film.mono(10, color: Film.amber, letterSpacing: 1.4),
            ),
            const SizedBox(width: 10),
          ],
          Text(
            title,
            style: Film.display(
              20,
              weight: FontWeight.w700,
              height: 1.1,
              letterSpacing: -0.2,
            ),
          ),
          const SizedBox(width: 16),
          const Expanded(child: CueLine(endSquare: false)),
          if (trailing != null) ...[
            const SizedBox(width: 12),
            trailing!,
          ],
        ],
      ),
    );
  }
}

/// Text tabs with a single amber hairline; no pill background.
class FilmTabs extends StatelessWidget {
  const FilmTabs({
    super.key,
    required this.labels,
    required this.selected,
    required this.onPick,
    this.dense = false,
    this.agentPrefix = '',
  });

  final List<String> labels;
  final int selected;
  final ValueChanged<int> onPick;
  final bool dense;

  /// When set, each tab gets `AgentTarget(id: '<prefix>.<index>')` so the
  /// agent can pick a filter by name instead of by visible text.
  final String agentPrefix;

  @override
  Widget build(BuildContext context) {
    return SingleChildScrollView(
      scrollDirection: Axis.horizontal,
      child: Row(
        children: [
          for (var i = 0; i < labels.length; i++) ...[
            if (i > 0) SizedBox(width: dense ? 18 : 28),
            _tab(i),
          ],
        ],
      ),
    );
  }

  Widget _tab(int i) {
    final tab = InkWell(
      onTap: () => onPick(i),
      child: AnimatedContainer(
        duration: const Duration(milliseconds: 140),
        constraints: BoxConstraints(minHeight: dense ? 42 : 46),
        padding: EdgeInsets.only(bottom: dense ? 9 : 11),
        alignment: Alignment.bottomCenter,
        decoration: BoxDecoration(
          border: Border(
            bottom: BorderSide(
              color: selected == i ? Film.amber : Colors.transparent,
              width: 1.5,
            ),
          ),
        ),
        child: Text(
          labels[i],
          style: TextStyle(
            fontSize: dense ? 13.5 : 15,
            fontWeight: selected == i ? FontWeight.w700 : FontWeight.w400,
            color: selected == i ? Film.silver : Film.silverDim,
            letterSpacing: 0.4,
          ),
        ),
      ),
    );
    if (agentPrefix.isEmpty) return tab;
    return AgentTarget(id: '$agentPrefix.$i', label: labels[i], child: tab);
  }
}

/// Primary action: the only filled element on a page.
class FilmPrimaryButton extends StatefulWidget {
  const FilmPrimaryButton({
    super.key,
    required this.label,
    this.icon = Icons.play_arrow_rounded,
    this.onPressed,
    this.busy = false,
    this.height = 48,
  });

  final String label;
  final IconData icon;
  final VoidCallback? onPressed;
  final bool busy;
  final double height;

  @override
  State<FilmPrimaryButton> createState() => _FilmPrimaryButtonState();
}

class _FilmPrimaryButtonState extends State<FilmPrimaryButton> {
  bool _pressed = false;

  @override
  Widget build(BuildContext context) {
    final enabled = widget.onPressed != null;
    return GestureDetector(
      behavior: HitTestBehavior.opaque,
      onTapDown: enabled ? (_) => setState(() => _pressed = true) : null,
      onTapCancel: () => setState(() => _pressed = false),
      onTapUp: (_) => setState(() => _pressed = false),
      onTap: widget.onPressed,
      child: AnimatedScale(
        scale: _pressed ? 0.975 : 1,
        duration: const Duration(milliseconds: 110),
        child: Container(
          height: widget.height,
          padding: const EdgeInsets.symmetric(horizontal: 22),
          decoration: BoxDecoration(
            color: enabled ? Film.oxide : Film.hairline,
            borderRadius: BorderRadius.circular(AppRadius.pill),
          ),
          child: Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              if (widget.busy)
                const SizedBox(
                  width: 16,
                  height: 16,
                  child: CircularProgressIndicator(
                    strokeWidth: 1.6,
                    color: Colors.white,
                  ),
                )
              else
                Icon(widget.icon, size: 20, color: Colors.white),
              const SizedBox(width: 8),
              Text(
                widget.label,
                style: const TextStyle(
                  color: Colors.white,
                  fontSize: 14,
                  fontWeight: FontWeight.w700,
                  letterSpacing: 0.2,
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

/// Quiet secondary action: icon over a mono label, no circle background.
class FilmAction extends StatefulWidget {
  const FilmAction({
    super.key,
    required this.icon,
    required this.label,
    this.onTap,
    this.active = false,
    this.compact = false,
  });

  final IconData icon;
  final String label;
  final VoidCallback? onTap;
  final bool active;
  final bool compact;

  @override
  State<FilmAction> createState() => _FilmActionState();
}

class _FilmActionState extends State<FilmAction> {
  bool _hover = false;

  @override
  Widget build(BuildContext context) {
    final enabled = widget.onTap != null;
    final color = !enabled
        ? Film.silverFaint
        : widget.active
            ? Film.amber
            : Film.silver;
    return MouseRegion(
      cursor: enabled ? SystemMouseCursors.click : MouseCursor.defer,
      onEnter: (_) => setState(() => _hover = true),
      onExit: (_) => setState(() => _hover = false),
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTap: widget.onTap,
        child: AnimatedContainer(
          duration: const Duration(milliseconds: 120),
          padding: EdgeInsets.symmetric(
            horizontal: widget.compact ? 6 : 2,
            vertical: 5,
          ),
          decoration: BoxDecoration(
            border: Border(
              bottom: BorderSide(
                color: _hover && enabled ? Film.amber : Colors.transparent,
              ),
            ),
          ),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Icon(widget.icon, size: widget.compact ? 18 : 21, color: color),
              const SizedBox(height: 4),
              Text(
                widget.label,
                style: TextStyle(
                  fontSize: 11,
                  color: color,
                  letterSpacing: 0.3,
                  fontWeight: widget.active ? FontWeight.w700 : FontWeight.w500,
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

class FilmTag extends StatelessWidget {
  const FilmTag({
    super.key,
    required this.label,
    this.color,
  });

  final String label;
  final Color? color;

  @override
  Widget build(BuildContext context) {
    return Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        Container(width: 3, height: 3, color: color ?? Film.silverDim),
        const SizedBox(width: 7),
        Text(
          label,
          style: Film.mono(9.5, color: color, letterSpacing: 1.0),
        ),
      ],
    );
  }
}

/// Giant outlined numeral used by rank and editorial indexes.
class FilmNumeral extends StatelessWidget {
  const FilmNumeral({
    super.key,
    required this.value,
    this.size = 120,
    this.color,
  });

  final String value;
  final double size;
  final Color? color;

  @override
  Widget build(BuildContext context) {
    return Text(
      value,
      style: Film.display(
        size,
        color: color ?? Film.hairlineStrong,
        weight: FontWeight.w700,
        height: 0.8,
        letterSpacing: -4,
      ),
    );
  }
}

/// A poster as a film frame: square corners, one hairline, and crop marks on
/// hover. No card fill, so the artwork reads edge to edge.
class FilmPosterFrame extends StatefulWidget {
  const FilmPosterFrame({
    super.key,
    required this.cover,
    required this.title,
    this.meta = '',
    this.onTap,
    this.aspect = 3 / 4,
    this.selected = false,
    this.titleLines = 1,
  });

  final String cover;
  final String title;
  final String meta;
  final VoidCallback? onTap;
  final double aspect;
  final bool selected;
  final int titleLines;

  @override
  State<FilmPosterFrame> createState() => _FilmPosterFrameState();
}

class _FilmPosterFrameState extends State<FilmPosterFrame> {
  bool _hover = false;

  @override
  Widget build(BuildContext context) {
    final active = _hover || widget.selected;
    return MouseRegion(
      cursor: SystemMouseCursors.click,
      onEnter: (_) => setState(() => _hover = true),
      onExit: (_) => setState(() => _hover = false),
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTap: widget.onTap,
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          mainAxisSize: MainAxisSize.min,
          children: [
            AspectRatio(
              aspectRatio: widget.aspect,
              child: Stack(
                fit: StackFit.expand,
                children: [
                  if (widget.cover.isNotEmpty)
                    ClipRect(
                      child: CoverImage(
                        url: widget.cover,
                        seed: widget.title,
                        decodeWidth: 420,
                      ),
                    )
                  else ...[
                    const DecoratedBox(
                      decoration: BoxDecoration(
                        gradient: LinearGradient(
                          begin: Alignment.topLeft,
                          end: Alignment.bottomRight,
                          colors: [Color(0xFF1A2028), Color(0xFF070809)],
                        ),
                      ),
                    ),
                    const Center(
                      child: FilmLeader(size: 96, number: '·', opacity: 0.2),
                    ),
                  ],
                  AnimatedOpacity(
                    opacity: active ? 1 : 0,
                    duration: const Duration(milliseconds: 140),
                    child: const DecoratedBox(
                      decoration: BoxDecoration(
                        gradient: LinearGradient(
                          begin: Alignment.topCenter,
                          end: Alignment.bottomCenter,
                          colors: [
                            Color(0x00000000),
                            Color(0xCC070809),
                          ],
                          stops: [0.45, 1],
                        ),
                      ),
                    ),
                  ),
                  AnimatedOpacity(
                    opacity: active ? 1 : 0,
                    duration: const Duration(milliseconds: 140),
                    child: CustomPaint(
                      painter: _CropMarkPainter(
                        color: widget.selected ? Film.amber : Colors.white,
                      ),
                    ),
                  ),
                  Positioned(
                    left: 8,
                    right: 8,
                    bottom: 7,
                    child: AnimatedOpacity(
                      opacity: active ? 1 : 0,
                      duration: const Duration(milliseconds: 140),
                      child: Text(
                        widget.meta,
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: Film.body(
                          11.5,
                          color: Film.amber,
                          weight: FontWeight.w600,
                        ),
                      ),
                    ),
                  ),
                ],
              ),
            ),
            const SizedBox(height: 8),
            Text(
              widget.title,
              maxLines: widget.titleLines,
              overflow: TextOverflow.ellipsis,
              style: Film.body(
                15,
                color: active ? Film.silver : Film.silverDim,
                weight: FontWeight.w600,
                height: 1.3,
              ),
            ),
          ],
        ),
      ),
    );
  }
}

class _CropMarkPainter extends CustomPainter {
  const _CropMarkPainter({required this.color});

  final Color color;

  @override
  void paint(Canvas canvas, Size size) {
    final paint = Paint()
      ..color = color
      ..strokeWidth = 1.2;
    const arm = 12.0;
    const inset = 6.0;
    // top-left
    canvas.drawLine(
      const Offset(inset, inset),
      const Offset(inset + arm, inset),
      paint,
    );
    canvas.drawLine(
      const Offset(inset, inset),
      const Offset(inset, inset + arm),
      paint,
    );
    // top-right
    canvas.drawLine(
      Offset(size.width - inset, inset),
      Offset(size.width - inset - arm, inset),
      paint,
    );
    canvas.drawLine(
      Offset(size.width - inset, inset),
      Offset(size.width - inset, inset + arm),
      paint,
    );
    // bottom-left
    canvas.drawLine(
      Offset(inset, size.height - inset),
      Offset(inset + arm, size.height - inset),
      paint,
    );
    canvas.drawLine(
      Offset(inset, size.height - inset),
      Offset(inset, size.height - inset - arm),
      paint,
    );
    // bottom-right
    canvas.drawLine(
      Offset(size.width - inset, size.height - inset),
      Offset(size.width - inset - arm, size.height - inset),
      paint,
    );
    canvas.drawLine(
      Offset(size.width - inset, size.height - inset),
      Offset(size.width - inset, size.height - inset - arm),
      paint,
    );
  }

  @override
  bool shouldRepaint(_CropMarkPainter oldDelegate) =>
      oldDelegate.color != color;
}

/// An episode as a film cell. No filled chip: the number is the artwork.
class FilmEpisodeCell extends StatefulWidget {
  const FilmEpisodeCell({
    super.key,
    required this.index,
    required this.title,
    required this.watched,
    required this.current,
    required this.onTap,
    this.width = 150,
  });

  final int index;
  final String title;
  final bool watched;
  final bool current;
  final VoidCallback onTap;
  final double width;

  @override
  State<FilmEpisodeCell> createState() => _FilmEpisodeCellState();
}

class _FilmEpisodeCellState extends State<FilmEpisodeCell> {
  bool _hover = false;

  @override
  Widget build(BuildContext context) {
    final active = _hover || widget.current;
    final number = widget.title.isEmpty
        ? widget.index.toString().padLeft(2, '0')
        : widget.title;
    return MouseRegion(
      cursor: SystemMouseCursors.click,
      onEnter: (_) => setState(() => _hover = true),
      onExit: (_) => setState(() => _hover = false),
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTap: widget.onTap,
        child: AnimatedContainer(
          duration: const Duration(milliseconds: 130),
          width: widget.width,
          height: 94,
          padding: const EdgeInsets.fromLTRB(12, 9, 12, 8),
          decoration: BoxDecoration(
            color: active
                ? Film.amber.withValues(alpha: 0.07)
                : Colors.black.withValues(alpha: 0.18),
            border: Border.all(
              color: widget.current
                  ? Film.amber
                  : _hover
                      ? Film.hairlineStrong
                      : Film.hairline,
            ),
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  Text(
                    'EP',
                    style: Film.mono(
                      8.5,
                      color: widget.current ? Film.amber : Film.silverFaint,
                      letterSpacing: 1.4,
                    ),
                  ),
                  const Spacer(),
                  if (widget.watched)
                    Container(
                      width: 5,
                      height: 5,
                      color: Film.amber,
                    ),
                ],
              ),
              const Spacer(),
              Text(
                number,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: Film.display(
                  25,
                  color: widget.current
                      ? Film.amber
                      : (active ? Film.silver : Film.silverDim),
                  letterSpacing: -0.5,
                  height: 1,
                ),
              ),
              const SizedBox(height: 6),
              Container(
                height: 1,
                color: widget.watched
                    ? Film.amber.withValues(alpha: 0.6)
                    : Film.hairline,
              ),
            ],
          ),
        ),
      ),
    );
  }
}

/// A film-leader circle: the countdown frame at the head of a reel. It sits
/// behind the hero copy at low opacity, giving even a cover-less source a
/// recognisable projection surface.
class FilmLeader extends StatelessWidget {
  const FilmLeader({
    super.key,
    this.size = 360,
    this.number = '01',
    this.opacity = 0.13,
  });

  final double size;
  final String number;
  final double opacity;

  @override
  Widget build(BuildContext context) {
    return IgnorePointer(
      child: Opacity(
        opacity: opacity,
        child: SizedBox(
          width: size,
          height: size,
          child: Stack(
            alignment: Alignment.center,
            children: [
              CustomPaint(
                size: Size.square(size),
                painter: const _LeaderPainter(),
              ),
              Text(
                number,
                style: Film.display(
                  size * 0.3,
                  color: Film.silver,
                  height: 0.85,
                  letterSpacing: -2,
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

class _LeaderPainter extends CustomPainter {
  const _LeaderPainter();

  @override
  void paint(Canvas canvas, Size size) {
    final center = Offset(size.width / 2, size.height / 2);
    final radius = size.shortestSide / 2;
    final paint = Paint()
      ..color = Film.silver
      ..style = PaintingStyle.stroke
      ..strokeWidth = 1;
    for (final factor in const [1.0, 0.78, 0.56]) {
      canvas.drawCircle(center, radius * factor, paint);
    }
    final cross = Paint()
      ..color = Film.silver
      ..strokeWidth = 1;
    canvas.drawLine(
      Offset(center.dx - radius, center.dy),
      Offset(center.dx + radius, center.dy),
      cross,
    );
    canvas.drawLine(
      Offset(center.dx, center.dy - radius),
      Offset(center.dx, center.dy + radius),
      cross,
    );
    for (var i = 0; i < 48; i++) {
      final angle = i * 3.141592653589793 * 2 / 48;
      final inner = radius * (i % 4 == 0 ? 0.9 : 0.94);
      final outer = radius;
      canvas.drawLine(
        center + Offset(cos(angle) * inner, sin(angle) * inner),
        center + Offset(cos(angle) * outer, sin(angle) * outer),
        cross..strokeWidth = i % 4 == 0 ? 1.4 : 0.8,
      );
    }
  }

  @override
  bool shouldRepaint(_LeaderPainter oldDelegate) => false;
}

/// Material controls inside a Film page must agree with the palette, so the
/// theme follows the window brightness.
class FilmTheme extends StatelessWidget {
  const FilmTheme({super.key, required this.child});

  final Widget child;

  static final ThemeData _dark = buildAppTheme(brightness: Brightness.dark);
  static final ThemeData _light = buildAppTheme(brightness: Brightness.light);

  @override
  Widget build(BuildContext context) {
    final brightness = Theme.of(context).brightness;
    return Theme(
      data: brightness == Brightness.dark ? _dark : _light,
      child: child,
    );
  }
}

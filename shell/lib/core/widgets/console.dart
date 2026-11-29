import 'package:flutter/material.dart';

/// The source page is the machine room, not the screening room: a smoked
/// steel console with one lit channel. Its palette and voice stay local so the
/// rest of the app keeps the film-poster language.
abstract final class Console {
  static const ink = Color(0xFF0A0B0B);
  static const raised = Color(0xFF131515);
  static const bone = Color(0xFFE9E4D7);
  static const fog = Color(0xFF8E938C);
  static const faint = Color(0xFF575C57);
  static const line = Color(0x24E9E4D7);
  static const signal = Color(0xFFFF4B2C);

  static TextStyle sans(
    double size, {
    Color color = bone,
    FontWeight weight = FontWeight.w700,
    double height = 1.08,
    double letterSpacing = 0,
  }) {
    return TextStyle(
      fontFamily: 'Microsoft YaHei UI',
      fontFamilyFallback: const [
        'Noto Sans CJK SC',
        'Noto Sans SC',
        'sans-serif',
      ],
      fontSize: size,
      fontWeight: weight,
      height: height,
      letterSpacing: letterSpacing,
      color: color,
    );
  }

  static TextStyle mono(
    double size, {
    Color color = fog,
    FontWeight weight = FontWeight.w600,
    double letterSpacing = 1.0,
    double height = 1.2,
  }) {
    return TextStyle(
      fontFamily: 'Consolas',
      fontFamilyFallback: const ['Roboto Mono', 'monospace'],
      fontSize: size,
      fontWeight: weight,
      letterSpacing: letterSpacing,
      height: height,
      color: color,
    );
  }
}

/// A square capability label. No pills: the console is made of keys and
/// printed plates, not chat bubbles.
class ConsoleTag extends StatelessWidget {
  const ConsoleTag({
    super.key,
    required this.label,
    this.color = Console.faint,
    this.border,
  });

  final String label;
  final Color color;
  final Color? border;

  @override
  Widget build(BuildContext context) {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 5, vertical: 2),
      decoration: BoxDecoration(
        border: Border.all(
          color: border ?? color.withValues(alpha: 0.38),
        ),
      ),
      child: Text(
        label,
        style: Console.mono(8.5, color: color, letterSpacing: 0.5),
      ),
    );
  }
}

/// A sharp hardware key used for back / add / monitor actions.
class ConsoleKey extends StatefulWidget {
  const ConsoleKey({
    super.key,
    required this.label,
    required this.onTap,
    this.icon,
    this.filled = false,
    this.width,
    this.height = 42,
    this.enabled = true,
  });

  final String label;
  final IconData? icon;
  final VoidCallback? onTap;
  final bool filled;
  final double? width;
  final double height;
  final bool enabled;

  @override
  State<ConsoleKey> createState() => _ConsoleKeyState();
}

class _ConsoleKeyState extends State<ConsoleKey> {
  bool _hover = false;

  @override
  Widget build(BuildContext context) {
    final active = widget.enabled && widget.onTap != null;
    final fill = widget.filled
        ? Console.signal
        : (_hover && active ? Console.bone : Colors.transparent);
    final fg =
        widget.filled ? Console.ink : (active ? Console.bone : Console.faint);
    return MouseRegion(
      cursor: active ? SystemMouseCursors.click : SystemMouseCursors.basic,
      onEnter: (_) => setState(() => _hover = true),
      onExit: (_) => setState(() => _hover = false),
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTap: active ? widget.onTap : null,
        child: AnimatedContainer(
          duration: const Duration(milliseconds: 130),
          width: widget.width,
          height: widget.height,
          padding: const EdgeInsets.symmetric(horizontal: 13),
          decoration: BoxDecoration(
            color: fill,
            border: Border.all(
              color: widget.filled
                  ? Console.signal
                  : (active
                      ? Console.line
                      : Console.line.withValues(alpha: 0.5)),
            ),
          ),
          child: Row(
            mainAxisSize: MainAxisSize.min,
            mainAxisAlignment: MainAxisAlignment.center,
            children: [
              if (widget.icon != null) ...[
                Icon(
                  widget.icon,
                  size: 15,
                  color: _hover && active && !widget.filled ? Console.ink : fg,
                ),
                const SizedBox(width: 7),
              ],
              Text(
                widget.label,
                style: Console.mono(
                  9,
                  color: _hover && active && !widget.filled ? Console.ink : fg,
                  letterSpacing: 1.0,
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

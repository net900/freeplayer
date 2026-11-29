import 'package:flutter/material.dart';

import '../theme/tokens.dart';

/// A smoked-glass stage. Flat tint + hairline + a single top highlight; no
/// BackdropFilter, so it stays cheap even when the page scrolls or a video is
/// decoding behind another surface.
class CinemaStage extends StatelessWidget {
  const CinemaStage({
    super.key,
    required this.child,
    this.padding,
    this.radius = CinemaLayout.stageRadius,
    this.tint,
    this.border = true,
    this.constraints,
  });

  final Widget child;
  final EdgeInsetsGeometry? padding;
  final double radius;
  final Color? tint;
  final bool border;
  final BoxConstraints? constraints;

  @override
  Widget build(BuildContext context) {
    final cinema = CinemaColors.of(context);
    return ConstrainedBox(
      constraints: constraints ?? const BoxConstraints(),
      child: DecoratedBox(
        decoration: BoxDecoration(
          color: tint ?? cinema.stage,
          borderRadius: BorderRadius.circular(radius),
          border: border ? Border.all(color: cinema.line) : null,
          gradient: LinearGradient(
            begin: Alignment.topCenter,
            end: Alignment.bottomCenter,
            colors: [
              Colors.white.withValues(
                alpha: CinemaColors.isDark(context) ? 0.035 : 0.18,
              ),
              Colors.transparent,
            ],
            stops: const [0, 0.32],
          ),
        ),
        child: ClipRRect(
          borderRadius: BorderRadius.circular(radius),
          child: Padding(
            padding: padding ?? EdgeInsets.zero,
            child: child,
          ),
        ),
      ),
    );
  }
}

/// The one large title of a page. Small uppercase eyebrow, oversized title,
/// quiet description, optional actions.
class CinemaHeader extends StatelessWidget {
  const CinemaHeader({
    super.key,
    required this.title,
    this.eyebrow = '',
    this.subtitle = '',
    this.trailing,
    this.titleSize,
    this.padding = EdgeInsets.zero,
  });

  final String title;
  final String eyebrow;
  final String subtitle;
  final Widget? trailing;
  final double? titleSize;
  final EdgeInsetsGeometry padding;

  @override
  Widget build(BuildContext context) {
    final cinema = CinemaColors.of(context);
    final narrow = MediaQuery.sizeOf(context).width < 720;
    final size = titleSize ?? (narrow ? 28.0 : 36.0);
    return Padding(
      padding: padding,
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.end,
        children: [
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                if (eyebrow.isNotEmpty) ...[
                  Text(
                    eyebrow.toUpperCase(),
                    style: TextStyle(
                      color: cinema.ember,
                      fontSize: AppFontSize.xxs,
                      fontWeight: FontWeight.w700,
                      letterSpacing: 2.4,
                    ),
                  ),
                  const SizedBox(height: AppSpacing.x2),
                ],
                Text(
                  title,
                  maxLines: 2,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(
                    color: cinema.text,
                    fontSize: size,
                    height: 1.08,
                    letterSpacing: -0.6,
                    fontWeight: FontWeight.w700,
                  ),
                ),
                if (subtitle.isNotEmpty) ...[
                  const SizedBox(height: AppSpacing.x2),
                  Text(
                    subtitle,
                    maxLines: narrow ? 2 : 3,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      color: cinema.text2,
                      fontSize: narrow ? AppFontSize.body : AppFontSize.bodyLg,
                      height: 1.55,
                    ),
                  ),
                ],
              ],
            ),
          ),
          if (trailing != null) ...[
            const SizedBox(width: AppSpacing.x4),
            trailing!,
          ],
        ],
      ),
    );
  }
}

enum CinemaButtonTone { primary, ghost, outline }

/// Pill button with a cheap press scale. Primary is the only element allowed
/// to use the full ember fill on a page.
class CinemaButton extends StatefulWidget {
  const CinemaButton({
    super.key,
    required this.label,
    this.icon,
    this.onPressed,
    this.tone = CinemaButtonTone.primary,
    this.dense = false,
    this.expand = false,
  });

  final String label;
  final IconData? icon;
  final VoidCallback? onPressed;
  final CinemaButtonTone tone;
  final bool dense;
  final bool expand;

  @override
  State<CinemaButton> createState() => _CinemaButtonState();
}

class _CinemaButtonState extends State<CinemaButton> {
  bool _pressed = false;

  @override
  Widget build(BuildContext context) {
    final cinema = CinemaColors.of(context);
    final enabled = widget.onPressed != null;
    final Color fill;
    final Color border;
    final Color fg;
    switch (widget.tone) {
      case CinemaButtonTone.primary:
        fill = enabled ? cinema.ember : cinema.ember.withValues(alpha: 0.35);
        border = Colors.transparent;
        fg = Colors.white;
      case CinemaButtonTone.ghost:
        fill = Colors.white.withValues(
          alpha: CinemaColors.isDark(context) ? 0.10 : 0.55,
        );
        border = cinema.line;
        fg = cinema.text;
      case CinemaButtonTone.outline:
        fill = Colors.transparent;
        border = cinema.line;
        fg = cinema.text2;
    }
    return AnimatedScale(
      scale: _pressed ? 0.98 : 1,
      duration: AppDuration.micro,
      curve: AppDuration.ease,
      child: SizedBox(
        width: widget.expand ? double.infinity : null,
        child: InkWell(
          onTap: widget.onPressed,
          onTapDown: enabled ? (_) => setState(() => _pressed = true) : null,
          onTapUp: enabled ? (_) => setState(() => _pressed = false) : null,
          onTapCancel: enabled ? () => setState(() => _pressed = false) : null,
          borderRadius: BorderRadius.circular(AppRadius.pill),
          child: AnimatedContainer(
            duration: AppDuration.micro,
            curve: AppDuration.ease,
            padding: EdgeInsets.symmetric(
              horizontal: widget.dense ? AppSpacing.x4 : AppSpacing.x6,
              vertical: widget.dense ? AppSpacing.x2 : AppSpacing.x3,
            ),
            decoration: BoxDecoration(
              color: fill,
              borderRadius: BorderRadius.circular(AppRadius.pill),
              border: Border.all(color: border),
            ),
            child: Row(
              mainAxisSize: widget.expand ? MainAxisSize.max : MainAxisSize.min,
              mainAxisAlignment: MainAxisAlignment.center,
              children: [
                if (widget.icon != null) ...[
                  Icon(widget.icon, size: 16, color: fg),
                  const SizedBox(width: AppSpacing.x2),
                ],
                Flexible(
                  child: Text(
                    widget.label,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      color: fg,
                      fontSize:
                          widget.dense ? AppFontSize.xs : AppFontSize.body,
                      fontWeight: FontWeight.w600,
                      letterSpacing: 0.2,
                    ),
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

class CinemaSegment<T> {
  const CinemaSegment(this.value, this.label, {this.count = 0});

  final T value;
  final String label;
  final int count;
}

/// Segmented pills for page-level filters. One selected state, no blur, no
/// per-item shadow.
class CinemaSegmented<T> extends StatelessWidget {
  const CinemaSegmented({
    super.key,
    required this.segments,
    required this.selected,
    required this.onChanged,
    this.dense = false,
  });

  final List<CinemaSegment<T>> segments;
  final T selected;
  final ValueChanged<T> onChanged;
  final bool dense;

  @override
  Widget build(BuildContext context) {
    final cinema = CinemaColors.of(context);
    return Align(
      alignment: Alignment.centerLeft,
      child: Container(
        padding: const EdgeInsets.all(3),
        decoration: BoxDecoration(
          color: Colors.white.withValues(
            alpha: CinemaColors.isDark(context) ? 0.06 : 0.5,
          ),
          borderRadius: BorderRadius.circular(AppRadius.pill),
          border: Border.all(color: cinema.line),
        ),
        child: SingleChildScrollView(
          scrollDirection: Axis.horizontal,
          child: Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              for (final segment in segments)
                _Segment(
                  label: segment.label,
                  count: segment.count,
                  selected: segment.value == selected,
                  dense: dense,
                  onTap: () => onChanged(segment.value),
                ),
            ],
          ),
        ),
      ),
    );
  }
}

class _Segment extends StatelessWidget {
  const _Segment({
    required this.label,
    required this.count,
    required this.selected,
    required this.dense,
    required this.onTap,
  });

  final String label;
  final int count;
  final bool selected;
  final bool dense;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final cinema = CinemaColors.of(context);
    return InkWell(
      onTap: onTap,
      borderRadius: BorderRadius.circular(AppRadius.pill),
      child: AnimatedContainer(
        duration: AppDuration.micro,
        curve: AppDuration.ease,
        padding: EdgeInsets.symmetric(
          horizontal: dense ? AppSpacing.x3 : AppSpacing.x4,
          vertical: dense ? 5 : AppSpacing.x2,
        ),
        decoration: BoxDecoration(
          color: selected
              ? cinema.ember.withValues(alpha: 0.16)
              : Colors.transparent,
          borderRadius: BorderRadius.circular(AppRadius.pill),
        ),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            Text(
              label,
              style: TextStyle(
                color: selected ? cinema.text : cinema.text2,
                fontSize: dense ? AppFontSize.xxs : AppFontSize.xs,
                fontWeight: selected ? FontWeight.w700 : FontWeight.w500,
                letterSpacing: 0.2,
              ),
            ),
            if (count > 0) ...[
              const SizedBox(width: AppSpacing.x1),
              Text(
                '$count',
                style: TextStyle(
                  color: selected ? cinema.ember : cinema.text3,
                  fontSize: AppFontSize.xxs,
                  fontWeight: FontWeight.w600,
                ),
              ),
            ],
          ],
        ),
      ),
    );
  }
}

/// Small genre/status pill. Use [selected] only for real selection, not as
/// decoration.
class CinemaChip extends StatelessWidget {
  const CinemaChip({
    super.key,
    required this.label,
    this.selected = false,
    this.onTap,
    this.icon,
  });

  final String label;
  final bool selected;
  final VoidCallback? onTap;
  final IconData? icon;

  @override
  Widget build(BuildContext context) {
    final cinema = CinemaColors.of(context);
    return InkWell(
      onTap: onTap,
      borderRadius: BorderRadius.circular(AppRadius.pill),
      child: Container(
        padding: const EdgeInsets.symmetric(
          horizontal: AppSpacing.x3,
          vertical: AppSpacing.x1,
        ),
        decoration: BoxDecoration(
          color: selected
              ? cinema.ember.withValues(alpha: 0.14)
              : Colors.white.withValues(
                  alpha: CinemaColors.isDark(context) ? 0.055 : 0.4,
                ),
          borderRadius: BorderRadius.circular(AppRadius.pill),
          border: Border.all(
            color: selected ? cinema.ember.withValues(alpha: 0.5) : cinema.line,
          ),
        ),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            if (icon != null) ...[
              Icon(
                icon,
                size: 12,
                color: selected ? cinema.ember : cinema.text3,
              ),
              const SizedBox(width: AppSpacing.x1),
            ],
            Text(
              label,
              style: TextStyle(
                color: selected ? cinema.text : cinema.text2,
                fontSize: AppFontSize.xxs,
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

/// Section heading: tiny eyebrow, strong title, hairline to the right.
class CinemaSection extends StatelessWidget {
  const CinemaSection({
    super.key,
    required this.title,
    this.eyebrow = '',
    this.trailing,
    this.child,
  });

  final String title;
  final String eyebrow;
  final Widget? trailing;
  final Widget? child;

  @override
  Widget build(BuildContext context) {
    final cinema = CinemaColors.of(context);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Row(
          crossAxisAlignment: CrossAxisAlignment.end,
          children: [
            Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              mainAxisSize: MainAxisSize.min,
              children: [
                if (eyebrow.isNotEmpty)
                  Padding(
                    padding: const EdgeInsets.only(bottom: 3),
                    child: Text(
                      eyebrow.toUpperCase(),
                      style: TextStyle(
                        color: cinema.text3,
                        fontSize: AppFontSize.xxs,
                        fontWeight: FontWeight.w700,
                        letterSpacing: 2,
                      ),
                    ),
                  ),
                Text(
                  title,
                  style: TextStyle(
                    color: cinema.text,
                    fontSize: AppFontSize.title,
                    fontWeight: FontWeight.w700,
                    letterSpacing: -0.2,
                  ),
                ),
              ],
            ),
            const SizedBox(width: AppSpacing.x3),
            Expanded(child: Container(height: 1, color: cinema.line)),
            if (trailing != null) ...[
              const SizedBox(width: AppSpacing.x3),
              trailing!,
            ],
          ],
        ),
        if (child != null) ...[
          const SizedBox(height: AppSpacing.x3),
          child!,
        ],
      ],
    );
  }
}

/// Glass icon button for page actions and chrome.
class CinemaIconButton extends StatelessWidget {
  const CinemaIconButton({
    super.key,
    required this.icon,
    required this.onPressed,
    this.tooltip = '',
    this.size = 38,
  });

  final IconData icon;
  final VoidCallback? onPressed;
  final String tooltip;
  final double size;

  @override
  Widget build(BuildContext context) {
    final cinema = CinemaColors.of(context);
    final button = ClipOval(
      child: Material(
        color: Colors.white.withValues(
          alpha: CinemaColors.isDark(context) ? 0.07 : 0.55,
        ),
        child: InkWell(
          onTap: onPressed,
          child: SizedBox(
            width: size,
            height: size,
            child: Icon(
              icon,
              size: size * 0.46,
              color: onPressed == null ? cinema.text3 : cinema.text,
            ),
          ),
        ),
      ),
    );
    return DecoratedBox(
      decoration: BoxDecoration(
        shape: BoxShape.circle,
        border: Border.all(color: cinema.line),
      ),
      child:
          tooltip.isEmpty ? button : Tooltip(message: tooltip, child: button),
    );
  }
}

/// A hairline that fades at both ends, used between editorial rows.
class CinemaHairline extends StatelessWidget {
  const CinemaHairline({super.key, this.indent = 0});

  final double indent;

  @override
  Widget build(BuildContext context) {
    final cinema = CinemaColors.of(context);
    return Container(
      height: 1,
      margin: EdgeInsets.only(left: indent),
      decoration: BoxDecoration(
        gradient: LinearGradient(
          colors: [
            cinema.line,
            cinema.line.withValues(alpha: 0.02),
          ],
        ),
      ),
    );
  }
}

/// A small uppercase label with an ember rule, used above metrics.
class CinemaKicker extends StatelessWidget {
  const CinemaKicker({super.key, required this.text, this.color});

  final String text;
  final Color? color;

  @override
  Widget build(BuildContext context) {
    final cinema = CinemaColors.of(context);
    final ink = color ?? cinema.ember;
    return Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        Container(width: 18, height: 1.5, color: ink),
        const SizedBox(width: AppSpacing.x2),
        Text(
          text.toUpperCase(),
          style: TextStyle(
            color: ink,
            fontSize: AppFontSize.xxs,
            fontWeight: FontWeight.w700,
            letterSpacing: 2.2,
          ),
        ),
      ],
    );
  }
}

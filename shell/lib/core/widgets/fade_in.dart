import 'package:flutter/widgets.dart';

/// Fade the new content in without keeping the previous subtree alive.
///
/// `AnimatedSwitcher` cross-fades both children; for full poster grids that
/// means laying out and painting two trees at once, which reads as a stutter.
/// This restarts a short opacity tween when its key changes and builds only
/// the new content.
class FadeIn extends StatelessWidget {
  const FadeIn({
    super.key,
    required this.child,
    this.duration = const Duration(milliseconds: 180),
    this.curve = Curves.easeOutCubic,
  });

  final Widget child;
  final Duration duration;
  final Curve curve;

  @override
  Widget build(BuildContext context) {
    return TweenAnimationBuilder<double>(
      tween: Tween(begin: 0, end: 1),
      duration: duration,
      curve: curve,
      builder: (context, value, child) => Opacity(opacity: value, child: child),
      child: child,
    );
  }
}

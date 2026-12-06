import 'package:flutter/material.dart';

import '../theme/app_theme.dart';
import '../widgets/film.dart';
import '../theme/tokens.dart';

/// Name for detail pages. The mobile shell drops its top bar when one is on
/// top so the hero can run under the status bar; any route pushed above the
/// detail is unnamed and brings the bar back for its back button.
const String detailRouteName = 'detail';

/// Search is a content route, but it wants the home page's floating nav: a
/// transparent rail over the atmosphere, with no reserved column or divider.
const String searchRouteName = 'search';

/// Short fade-through route. The outgoing page stays painted underneath while
/// the opaque page fades in, which reads as a scene transition instead of a
/// hard cut. The player uses its own zero-duration route.
Route<T> instantRoute<T>(WidgetBuilder builder, {String? name}) {
  return PageRouteBuilder<T>(
    settings: RouteSettings(name: name),
    transitionDuration: AppDuration.page,
    reverseTransitionDuration: AppDuration.page,
    pageBuilder: (context, animation, secondaryAnimation) => builder(context),
    transitionsBuilder: (context, animation, secondaryAnimation, child) {
      final curved = CurvedAnimation(
        parent: animation,
        curve: Curves.easeOutCubic,
        reverseCurve: Curves.easeInCubic,
      );
      return FadeTransition(
        opacity: curved,
        child: SlideTransition(
          position: Tween<Offset>(
            begin: const Offset(0, 0.012),
            end: Offset.zero,
          ).animate(curved),
          child: child,
        ),
      );
    },
  );
}

/// Paints the app background behind a pushed page so nothing below can show
/// through in the first frame.
class OpaquePage extends StatelessWidget {
  const OpaquePage({
    super.key,
    required this.child,
    this.transparent = false,
  });

  final Widget child;

  /// Content pages sit on the shell's one blurred atmosphere. Root routes
  /// (source manager, player) still need their own opaque surface.
  final bool transparent;

  @override
  Widget build(BuildContext context) {
    // Material (not just a colour box): pages pushed on the root navigator
    // have no Scaffold above them, and InkWell/Text need a Material ancestor.
    final surface = Material(
      color: transparent ? Colors.transparent : AppTokens.of(context).colors.bg,
      child: child,
    );
    // A transparent content route is a screening-room page: force its
    // Material controls (text buttons, popup menus, dialogs) dark as well.
    return transparent ? FilmTheme(child: surface) : surface;
  }
}

/// A full-window player route on the root navigator: opaque, no shell insets,
/// so the picture reaches the status bar and the orientation toggle works.
Route<T> fullWindowRoute<T>(WidgetBuilder builder, {String? name}) {
  return PageRouteBuilder<T>(
    settings: RouteSettings(name: name),
    opaque: true,
    transitionDuration: const Duration(milliseconds: 220),
    reverseTransitionDuration: const Duration(milliseconds: 180),
    pageBuilder: (context, animation, secondaryAnimation) => builder(context),
    transitionsBuilder: (context, animation, secondaryAnimation, child) {
      final curved = CurvedAnimation(
        parent: animation,
        curve: Curves.easeOutCubic,
        reverseCurve: Curves.easeInCubic,
      );
      return FadeTransition(opacity: curved, child: child);
    },
  );
}

import 'package:flutter/material.dart';

import '../../app/app_config.dart';
import '../renderer/page_registry.dart';
import 'home_feed_page.dart';
import 'showcase_home_page.dart';

/// Picks the home presentation for the active source.
///
/// The embedded core is the vertical short-drama feed and keeps that screen.
/// Every other source gets the showcase: a full-bleed blurred key-art
/// slideshow with a smoked-glass stage, because their home is a catalogue of
/// works rather than an endless stack of vertical episodes.
class HomeEntryPage extends StatelessWidget {
  const HomeEntryPage({
    super.key,
    required this.ctx,
    this.bottomInset = 0,
    this.active = true,
  });

  final PageContext ctx;
  final double bottomInset;

  /// False while another phone tab is on screen: the feed keeps its state but
  /// stops decoding, so switching back resumes instead of reloading.
  final bool active;

  @override
  Widget build(BuildContext context) {
    if (ctx.sourceId == coreSourceId) {
      return HomeFeedPage(
        ctx: ctx,
        bottomInset: bottomInset,
        visible: active,
      );
    }
    return ShowcaseHomePage(ctx: ctx);
  }
}

import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../agent_bridge/agent_probe.dart';
import '../gateway/source_api.dart';
import '../player/playback_coordinator.dart';
import '../renderer/page_registry.dart';
import '../sp/models.dart';
import '../sp/page_types.dart';
import 'category_page.dart';
import 'detail_page.dart';
import 'route.dart';

/// A route push must drop text focus. Search keeps its field focused while it
/// is covered by a detail/player route, and the OS IME candidate window then
/// floats at the old caret position over the new page - including on top of
/// the top-bar back button, where it swallows the click.
void dismissSoftInput() {
  FocusManager.instance.primaryFocus?.unfocus();
  unawaited(SystemChannels.textInput.invokeMethod<void>('TextInput.hide'));
}

/// Opens a detail route inside the current (nested) navigator so the sidebar
/// stays in place. Completes when the detail page is popped.
Future<void> openDetail(
  BuildContext context,
  SourceApi api,
  Item item, {
  String poster = '',
}) {
  dismissSoftInput();
  // A detail page never shares the screen with a playing preview: pause the
  // feed (or any mini playback) before the route covers it.
  unawaited(PlaybackCoordinator.instance.pauseAll());
  return Navigator.of(context).push(
    instantRoute(
      (_) => AgentPageScope(
        type: PageTypes.detail,
        sourceId: api.sourceId,
        itemId: item.id,
        child: OpaquePage(
          transparent: true,
          child: DetailContent(item: item, api: api, poster: poster),
        ),
      ),
      name: detailRouteName,
    ),
  );
}

/// Opens 分类 with labels preselected (a detail-page category chip). The page
/// resolves labels to the cloud's real selector ids once its panel loads.
Future<void> openCategory(
  BuildContext context,
  SourceApi api, {
  List<String> tags = const [],
}) {
  dismissSoftInput();
  return Navigator.of(context).push(
    instantRoute(
      (_) => AgentPageScope(
        type: PageTypes.listCategory,
        sourceId: api.sourceId,
        params: {if (tags.isNotEmpty) 'tags': tags.join(',')},
        child: OpaquePage(
          transparent: true,
          child: CategoryPage(
            ctx: PageContext(
              sourceId: api.sourceId,
              params: {if (tags.isNotEmpty) 'tags': tags.join(',')},
            ),
          ),
        ),
      ),
      name: PageTypes.listCategory,
    ),
  );
}

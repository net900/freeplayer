import 'package:flutter/material.dart';

import '../../app/app_scope.dart';
import '../../core/agent_bridge/agent_probe.dart';
import '../../core/pages/category_page.dart';
import '../../core/pages/common.dart';
import '../../core/pages/new_page.dart';
import '../../core/pages/rank_page.dart';
import '../../core/pages/route.dart';
import '../../core/pages/search_page.dart';
import '../../core/renderer/page_registry.dart';
import '../../core/sp/page_types.dart';
import '../../core/widgets/film.dart';
import '../../l10n/strings.dart';

/// 发现: one search entry, three doors into the catalogue and the source's
/// newest titles. No page title — the search field is the heading.
class MobileDiscoverPage extends StatelessWidget {
  const MobileDiscoverPage({super.key, required this.ctx});

  final PageContext ctx;

  @override
  Widget build(BuildContext context) {
    final api = AppScope.controllerOf(context).sourceApi;
    final sourceId = api?.sourceId ?? ctx.sourceId;
    return FilmTheme(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          SafeArea(
            bottom: false,
            child: Padding(
              padding: const EdgeInsets.fromLTRB(18, 10, 18, 0),
              child: _SearchPill(
                onTap: () => _push(
                  context,
                  AgentPageScope(
                    type: PageTypes.search,
                    sourceId: sourceId,
                    child: const SearchPage(),
                  ),
                  PageTypes.search,
                ),
              ),
            ),
          ),
          Padding(
            padding: const EdgeInsets.fromLTRB(18, 16, 18, 0),
            child: Row(
              children: [
                Expanded(
                  child: _Door(
                    icon: Icons.leaderboard_rounded,
                    label: '排行榜',
                    hint: '按热度与口碑',
                    accent: true,
                    onTap: api == null
                        ? null
                        : () => _push(
                              context,
                              AgentPageScope(
                                type: PageTypes.listRank,
                                sourceId: sourceId,
                                child: RankPage(
                                  ctx: PageContext(
                                    sourceId: sourceId,
                                    params: const <String, String>{},
                                  ),
                                ),
                              ),
                              PageTypes.listRank,
                            ),
                  ),
                ),
                const SizedBox(width: 10),
                Expanded(
                  child: _Door(
                    icon: Icons.grid_view_rounded,
                    label: '分类',
                    hint: '按题材筛选',
                    onTap: api == null
                        ? null
                        : () => _push(
                              context,
                              AgentPageScope(
                                type: PageTypes.listCategory,
                                sourceId: sourceId,
                                child: CategoryPage(
                                  ctx: PageContext(
                                    sourceId: sourceId,
                                    params: const <String, String>{},
                                  ),
                                ),
                              ),
                              PageTypes.listCategory,
                            ),
                  ),
                ),
                const SizedBox(width: 10),
                Expanded(
                  child: _Door(
                    icon: Icons.bolt_rounded,
                    label: '新上',
                    hint: '刚刚更新',
                    onTap: api == null
                        ? null
                        : () => _push(
                              context,
                              AgentPageScope(
                                type: PageTypes.listNew,
                                sourceId: sourceId,
                                child: NewPage(
                                  ctx: PageContext(
                                    sourceId: sourceId,
                                    params: const <String, String>{},
                                  ),
                                ),
                              ),
                              PageTypes.listNew,
                            ),
                  ),
                ),
              ],
            ),
          ),
          Padding(
            padding: const EdgeInsets.fromLTRB(18, 24, 18, 8),
            child: Row(
              children: [
                Text(
                  '最近上新',
                  style: Film.display(
                    17,
                    color: Film.silver,
                    height: 1.1,
                    letterSpacing: -0.2,
                  ),
                ),
                const SizedBox(width: 10),
                Expanded(child: Container(height: 1, color: Film.hairline)),
              ],
            ),
          ),
          Expanded(
            child: api == null
                ? const StatePanel(
                    icon: Icons.explore_outlined,
                    title: AppStrings.emptyTitle,
                    body: AppStrings.emptyBody,
                  )
                // The embedded list has no padding of its own: share the page
                // gutter so it lines up with the cards above instead of
                // hugging the screen edges.
                : Padding(
                    padding: const EdgeInsets.fromLTRB(18, 0, 18, 4),
                    child: NewPage(ctx: ctx, embedded: true),
                  ),
          ),
        ],
      ),
    );
  }

  void _push(BuildContext context, Widget page, String name) {
    Navigator.of(context).push(
      instantRoute(
        (_) => OpaquePage(transparent: true, child: page),
        name: name,
      ),
    );
  }
}

/// Looks like the search field it opens: a pill, not a heading.
class _SearchPill extends StatelessWidget {
  const _SearchPill({required this.onTap});

  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    return GestureDetector(
      behavior: HitTestBehavior.opaque,
      onTap: onTap,
      child: Container(
        height: 44,
        padding: const EdgeInsets.symmetric(horizontal: 14),
        decoration: BoxDecoration(
          color: Film.inkSoft,
          borderRadius: BorderRadius.circular(999),
          border: Border.all(color: Film.hairline),
        ),
        child: Row(
          children: [
            Icon(Icons.search_rounded, size: 19, color: Film.silverDim),
            const SizedBox(width: 9),
            Expanded(
              child: Text(
                '搜索片名、演员或关键词',
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: Film.body(12.5, color: Film.silverFaint, height: 1.2),
              ),
            ),
            Icon(
              Icons.arrow_forward_rounded,
              size: 15,
              color: Film.silverFaint,
            ),
          ],
        ),
      ),
    );
  }
}

/// One door into the catalogue. Icon on top, label and a one-line hint below;
/// the first door carries the accent so attention has a first stop.
class _Door extends StatelessWidget {
  const _Door({
    required this.icon,
    required this.label,
    required this.hint,
    required this.onTap,
    this.accent = false,
  });

  final IconData icon;
  final String label;
  final String hint;
  final VoidCallback? onTap;
  final bool accent;

  @override
  Widget build(BuildContext context) {
    final enabled = onTap != null;
    final tint = !enabled
        ? Film.silverFaint
        : (accent ? Film.amber : Film.silverDim);
    return GestureDetector(
      behavior: HitTestBehavior.opaque,
      onTap: onTap,
      child: Container(
        height: 96,
        padding: const EdgeInsets.fromLTRB(12, 12, 12, 11),
        decoration: BoxDecoration(
          color: Film.inkSoft,
          borderRadius: BorderRadius.circular(12),
          border: Border.all(color: Film.hairline),
        ),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Container(
              width: 30,
              height: 30,
              decoration: BoxDecoration(
                shape: BoxShape.circle,
                color: (accent ? Film.amber : Film.silverDim)
                    .withValues(alpha: 0.12),
              ),
              child: Icon(icon, size: 17, color: tint),
            ),
            const Spacer(),
            Text(
              label,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: Film.body(
                13.5,
                color: enabled ? Film.silver : Film.silverFaint,
                weight: FontWeight.w700,
              ),
            ),
            const SizedBox(height: 2),
            Text(
              hint,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: Film.mono(8.5, color: Film.silverFaint, letterSpacing: 0.6),
            ),
          ],
        ),
      ),
    );
  }
}

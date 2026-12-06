import 'package:flutter/material.dart';

import '../../app/app_scope.dart';
import '../../core/pages/account_sheet.dart';
import '../../core/pages/library_page.dart';
import '../../core/sp/models.dart';
import '../../core/sp/page_types.dart';
import '../../core/theme/app_theme.dart';
import '../../core/theme/tokens.dart';
import '../../core/widgets/film.dart';
import '../../l10n/strings.dart';
import '../source/source_switcher_button.dart';

/// 我的: account header, then 历史 / 收藏·点赞 / 追更·预约 / 下载.
class MobileProfilePage extends StatefulWidget {
  const MobileProfilePage({
    super.key,
    required this.onSettings,
    required this.onOpenSource,
    required this.onFeedback,
  });

  final VoidCallback onSettings;
  final VoidCallback onOpenSource;
  final VoidCallback onFeedback;

  @override
  State<MobileProfilePage> createState() => _MobileProfilePageState();
}

class _MobileProfilePageState extends State<MobileProfilePage> {
  static const List<String> _types = [
    PageTypes.libraryHistory,
    PageTypes.libraryFavorites,
    PageTypes.libraryFollow,
    PageTypes.libraryDownloads,
  ];
  static const List<String> _labels = ['历史', '收藏/点赞', '追更/预约', '下载'];

  int _tab = 0;
  // A tab is built the first time it is picked; the rest stay cheap.
  final Set<int> _visited = {0};

  @override
  Widget build(BuildContext context) {
    final controller = AppScope.controllerOf(context);
    final tokens = AppTokens.of(context);
    final capabilities = controller.sourceApi?.manifest.capabilities ??
        controller.activeSource?.capabilities ??
        const <String>[];
    final showAccount = capabilities.contains('auth');
    final dark = Theme.of(context).brightness == Brightness.dark;
    return FilmTheme(
      child: Stack(
        fit: StackFit.expand,
        children: [
          // 我的 gets its own room: a blue wash across the top sixth that
          // falls off into the page colour, instead of a flat black/white
          // sheet. The rest of the app keeps the neutral screening room.
          Positioned.fill(
            child: IgnorePointer(
              child: DecoratedBox(
                decoration: BoxDecoration(
                  gradient: LinearGradient(
                    begin: Alignment.topCenter,
                    end: Alignment.bottomCenter,
                    colors: dark
                        ? const [
                            Color(0xFF2A66B8),
                            Color(0xFF163E6E),
                            Color(0xFF0C0D0F),
                            Color(0xFF0C0D0F),
                          ]
                        : const [
                            Color(0xFF8FB6E8),
                            Color(0xFFCFE0F7),
                            Color(0xFFF4F4F2),
                            Color(0xFFF4F4F2),
                          ],
                    stops: const [0, 0.16, 0.44, 1],
                  ),
                ),
              ),
            ),
          ),
          ListenableBuilder(
        listenable: controller,
        builder: (context, _) => Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            SafeArea(
              bottom: false,
              child: Padding(
                padding: const EdgeInsets.fromLTRB(
                  AppSpacing.x4,
                  AppSpacing.x2,
                  AppSpacing.x2,
                  0,
                ),
                child: Row(
                  mainAxisAlignment: MainAxisAlignment.end,
                  children: [
                    SourceSwitcherButton(
                      colors: tokens.colors,
                      onOpen: widget.onOpenSource,
                    ),
                    IconButton(
                      tooltip: AppStrings.settings,
                      onPressed: widget.onSettings,
                      icon: const Icon(Icons.settings_outlined, size: 20),
                    ),
                  ],
                ),
              ),
            ),
            Padding(
              padding: const EdgeInsets.fromLTRB(
                AppSpacing.x4,
                AppSpacing.x1,
                AppSpacing.x4,
                0,
              ),
              child: InkWell(
                onTap: widget.onFeedback,
                borderRadius: BorderRadius.circular(AppRadius.md),
                child: Semantics(
                  button: true,
                  label: '问题反馈',
                  child: Padding(
                    padding: const EdgeInsets.symmetric(
                      vertical: AppSpacing.x2,
                      horizontal: AppSpacing.x1,
                    ),
                    child: Row(
                      children: [
                        Icon(
                          Icons.feedback_outlined,
                          size: 15,
                          color: Film.silverDim,
                        ),
                        const SizedBox(width: AppSpacing.x2),
                        Text(
                          '问题反馈',
                          style: Film.mono(9.5, color: Film.silverDim),
                        ),
                        const Spacer(),
                        Icon(
                          Icons.arrow_forward_rounded,
                          size: 14,
                          color: Film.silverFaint,
                        ),
                      ],
                    ),
                  ),
                ),
              ),
            ),
            if (showAccount)
              _AccountHeader(
                user: controller.account,
                loggedIn: controller.loggedIn,
                onTap: () => showAccountDialog(context, controller),
              ),
            Padding(
              padding: const EdgeInsets.fromLTRB(
                AppSpacing.x4,
                AppSpacing.x2,
                AppSpacing.x4,
                AppSpacing.x3,
              ),
              child: FilmTabs(
                labels: _labels,
                selected: _tab,
                onPick: (value) {
                  setState(() {
                    _tab = value;
                    _visited.add(value);
                  });
                },
                dense: true,
                agentPrefix: 'profile.tab',
              ),
            ),
            Expanded(
              child: IndexedStack(
                index: _tab,
                children: [
                  for (var i = 0; i < _types.length; i++)
                    _visited.contains(i)
                        ? LibraryPage(type: _types[i], showHeader: false)
                        : const SizedBox.shrink(),
                ],
              ),
            ),
          ],
        ),
      ),
        ],
      ),
    );
  }
}

class _AccountHeader extends StatelessWidget {
  const _AccountHeader({
    required this.user,
    required this.loggedIn,
    required this.onTap,
  });

  final AccountUser? user;
  final bool loggedIn;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final account = user;
    final avatar = account?.avatar ?? '';
    final name = (account == null || account.userName.isEmpty)
        ? '已登录'
        : account.userName;
    return InkWell(
      onTap: onTap,
      child: Padding(
        padding: const EdgeInsets.fromLTRB(
          AppSpacing.x4,
          AppSpacing.x4,
          AppSpacing.x4,
          AppSpacing.x2,
        ),
        child: Row(
          children: [
            CircleAvatar(
              radius: 26,
              backgroundColor: const Color(0x33000000),
              backgroundImage: avatar.isEmpty ? null : NetworkImage(avatar),
              child: avatar.isEmpty
                  ? Icon(Icons.person, size: 28, color: Film.silverFaint)
                  : null,
            ),
            const SizedBox(width: AppSpacing.x3),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    loggedIn ? name : '未登录',
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: Film.display(22, height: 1.05, letterSpacing: -0.4),
                  ),
                  const SizedBox(height: 2),
                  Text(
                    loggedIn ? '点击查看账号' : '登录后可同步收藏与追更',
                    style: Film.mono(9, color: Film.silverDim),
                  ),
                ],
              ),
            ),
            Icon(
              Icons.arrow_forward_rounded,
              size: 16,
              color: Film.silverFaint,
            ),
          ],
        ),
      ),
    );
  }
}

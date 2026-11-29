import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../l10n/strings.dart';
import '../agent_bridge/agent_bridge.dart';
import '../agent_bridge/agent_events.dart';
import '../platform/platform.dart';
import '../sp/models.dart';
import '../theme/app_theme.dart';
import '../theme/tokens.dart';
import 'loading.dart';
import 'page_title.dart';

/// 12345 → 1.2万, 9876 → 9876. Used by the feed overlay and detail page.
String formatCount(int value) {
  if (value <= 0) return '0';
  if (value < 10000) return '$value';
  final wan = value / 10000;
  if (wan < 10) return '${wan.toStringAsFixed(1)}万';
  if (wan < 10000) return '${wan.round()}万';
  return '${(wan / 10000).toStringAsFixed(1)}亿';
}

/// Like [formatCount], but keeps one decimal below 100万 (76.8万 rather than
/// 77万). Used by the detail metric strip.
String formatCountPrecise(int value) {
  if (value <= 0) return '0';
  if (value < 10000) return '$value';
  final wan = value / 10000;
  if (wan < 100) return '${wan.toStringAsFixed(1)}万';
  if (wan < 10000) return '${wan.round()}万';
  return '${(wan / 10000).toStringAsFixed(1)}亿';
}

class ContentFrame extends StatelessWidget {
  const ContentFrame({
    super.key,
    required this.child,
    this.scrollable = false,
    this.maxWidth = AppSizes.maxContentWidth,
    this.cover = '',
    this.seed = '',
  });

  final Widget child;
  final bool scrollable;

  /// Content wider than this is centred instead of stretched. Pass null for
  /// layouts that must fill the window.
  final double? maxWidth;

  /// Ambient artwork the shell blurs behind this page. Empty means the
  /// default accent wash (settings, source manager, local library).
  final String cover;
  final String seed;

  @override
  Widget build(BuildContext context) {
    // Edge-to-edge Android draws under the gesture bar; keep the last row
    // reachable.
    final bottomInset =
        isMobilePlatform ? MediaQuery.paddingOf(context).bottom : 0.0;
    final framed = Padding(
      padding: EdgeInsets.only(
        left: AppSizes.contentPadX,
        right: AppSizes.contentPadX,
        top: AppSizes.contentPadY,
        bottom: AppSizes.contentPadY + bottomInset,
      ),
      child: Align(
        alignment: Alignment.topCenter,
        child: ConstrainedBox(
          constraints: maxWidth == null
              ? const BoxConstraints()
              : BoxConstraints(maxWidth: maxWidth!),
          child: scrollable ? SingleChildScrollView(child: child) : child,
        ),
      ),
    );
    if (cover.isEmpty && seed.isEmpty) return framed;
    return PageAmbienceBinding(cover: cover, seed: seed, child: framed);
  }
}

/// Reports the page title to the window chrome instead of drawing it in the
/// content area. Only [trailing] actions still render here.
class PageHeader extends StatelessWidget {
  const PageHeader({
    super.key,
    required this.title,
    this.trailing,
  });

  final String title;
  final Widget? trailing;

  @override
  Widget build(BuildContext context) {
    final action = trailing;
    return PageTitleBinding(
      title: title,
      child: action == null
          ? const SizedBox.shrink()
          : Padding(
              padding: const EdgeInsets.only(bottom: AppSpacing.x2),
              child: Align(alignment: Alignment.centerRight, child: action),
            ),
    );
  }
}

/// Wraps an async load with skeleton, empty and error states (PRD §5.7.6).
class AppAsyncView<T> extends StatefulWidget {
  const AppAsyncView({
    super.key,
    required this.load,
    required this.builder,
    this.isEmpty,
    this.empty,
    this.skeleton,
    this.unsupportedMessage,
  });

  final Future<T> Function() load;
  final Widget Function(BuildContext context, T value) builder;
  final bool Function(T value)? isEmpty;
  final Widget? empty;
  final Widget? skeleton;
  final String? unsupportedMessage;

  @override
  State<AppAsyncView<T>> createState() => _AppAsyncViewState<T>();
}

class _AppAsyncViewState<T> extends State<AppAsyncView<T>> {
  late Future<T> _future;
  String _agentPhase = '';
  int _agentLoadingAt = 0;

  @override
  void initState() {
    super.initState();
    _future = widget.load();
  }

  void _reload() {
    setState(() {
      _future = widget.load();
    });
  }

  /// Publishes loading → ready/error transitions for the agent bridge. This is
  /// the one place every async page goes through, so the report can separate
  /// "route painted" from "content arrived".
  void _trackAgent(String phase, {String? error}) {
    if (!AgentBridge.enabled || phase == _agentPhase) return;
    _agentPhase = phase;
    final now = DateTime.now().millisecondsSinceEpoch;
    if (phase == 'loading') {
      _agentLoadingAt = now;
    }
    AgentEvents.instance.content(
      phase,
      page: AgentBridge.instance.pageTypeOf(context),
      loader: 'AppAsyncView',
      ms: phase == 'loading' || _agentLoadingAt == 0 ? null : now - _agentLoadingAt,
      error: error,
    );
  }

  @override
  Widget build(BuildContext context) {
    return FutureBuilder<T>(
      future: _future,
      builder: (context, snapshot) {
        if (snapshot.connectionState != ConnectionState.done) {
          _trackAgent('loading');
          return LoadingView(
            skeleton: widget.skeleton ?? const SkeletonGrid(),
          );
        }
        if (snapshot.hasError) {
          _trackAgent('error', error: snapshot.error.toString());
          return _ErrorPanel(error: snapshot.error!, onRetry: _reload);
        }
        final value = snapshot.data;
        if (value == null) {
          _trackAgent('ready');
          return widget.empty ??
              const StatePanel(
                icon: Icons.inbox_outlined,
                title: AppStrings.emptyTitle,
                body: AppStrings.emptyBody,
              );
        }
        if (widget.isEmpty?.call(value) ?? false) {
          _trackAgent('ready');
          return widget.empty ??
              const StatePanel(
                icon: Icons.inbox_outlined,
                title: AppStrings.emptyTitle,
                body: AppStrings.emptyBody,
              );
        }
        _trackAgent('ready');
        return widget.builder(context, value);
      },
    );
  }
}

class _ErrorPanel extends StatelessWidget {
  const _ErrorPanel({required this.error, required this.onRetry});

  final Object error;
  final VoidCallback onRetry;

  @override
  Widget build(BuildContext context) {
    final traceId = error is SpException ? (error as SpException).traceId : '';
    final message = error is SpException
        ? (error as SpException).message
        : AppStrings.errorBody;
    return StatePanel(
      icon: Icons.error_outline,
      title: AppStrings.errorTitle,
      body: message,
      traceId: traceId,
      action: FilledButton.icon(
        onPressed: onRetry,
        icon: const Icon(Icons.refresh, size: 18),
        label: const Text(AppStrings.retry),
      ),
    );
  }
}

class StatePanel extends StatelessWidget {
  const StatePanel({
    super.key,
    required this.icon,
    required this.title,
    this.body,
    this.action,
    this.traceId,
  });

  final IconData icon;
  final String title;
  final String? body;
  final Widget? action;
  final String? traceId;

  @override
  Widget build(BuildContext context) {
    final tokens = AppTokens.of(context);
    final hasTrace = traceId != null && traceId!.isNotEmpty;
    return Center(
      child: Padding(
        padding: const EdgeInsets.all(AppSpacing.x6),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Icon(icon, size: 40, color: tokens.colors.text3),
            const SizedBox(height: AppSpacing.x3),
            Text(
              title,
              style: Theme.of(context).textTheme.titleMedium,
              textAlign: TextAlign.center,
            ),
            if (body != null) ...[
              const SizedBox(height: AppSpacing.x2),
              ConstrainedBox(
                constraints: const BoxConstraints(maxWidth: 420),
                child: Text(
                  body!,
                  textAlign: TextAlign.center,
                  style: TextStyle(
                    fontSize: AppFontSize.body,
                    height: AppLineHeight.body,
                    color: tokens.colors.text2,
                  ),
                ),
              ),
            ],
            if (hasTrace) ...[
              const SizedBox(height: AppSpacing.x2),
              InkWell(
                onTap: () async {
                  await Clipboard.setData(ClipboardData(text: traceId!));
                  if (context.mounted) {
                    ScaffoldMessenger.of(context).showSnackBar(
                      const SnackBar(content: Text(AppStrings.copied)),
                    );
                  }
                },
                child: Text(
                  'trace_id: $traceId',
                  style: TextStyle(
                    fontSize: AppFontSize.xxs,
                    color: tokens.colors.text3,
                    decoration: TextDecoration.underline,
                  ),
                ),
              ),
            ],
            if (action != null) ...[
              const SizedBox(height: AppSpacing.x4),
              action!,
            ],
          ],
        ),
      ),
    );
  }
}

/// Grid used by every poster page.
class ItemGrid extends StatelessWidget {
  const ItemGrid({
    super.key,
    required this.children,
    this.maxCrossAxisExtent = 200,
    this.padding = const EdgeInsets.all(AppSpacing.x1),
  });

  final List<Widget> children;
  final double maxCrossAxisExtent;
  final EdgeInsets padding;

  @override
  Widget build(BuildContext context) {
    return GridView.builder(
      padding: padding,
      gridDelegate: SliverGridDelegateWithMaxCrossAxisExtent(
        maxCrossAxisExtent: maxCrossAxisExtent,
        mainAxisSpacing: AppSpacing.x4,
        crossAxisSpacing: AppSpacing.x4,
        childAspectRatio: AppSizes.posterAspect,
      ),
      itemCount: children.length,
      itemBuilder: (context, index) => children[index],
    );
  }
}

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../app/app_controller.dart';
import '../../app/app_scope.dart';
import '../../core/gateway/gateway_errors.dart';
import '../../core/gateway/models.dart';
import '../../core/agent_bridge/agent_probe.dart';
import '../../core/local_source/local_sources_service.dart';
import '../../core/platform/platform.dart';
import '../../core/theme/tokens.dart';
import '../../core/widgets/film.dart';
import 'recommended_sources_panel.dart';
import 'source_add_sheet.dart';
import '../../core/widgets/console.dart';
import 'source_dialog.dart';

/// The source shelf is the machine room: a channel rack with one lit key and
/// a program monitor that previews the channel under the pointer.
class SourcePage extends StatefulWidget {
  const SourcePage({super.key});

  @override
  State<SourcePage> createState() => _SourcePageState();
}

class _SourcePageState extends State<SourcePage> {
  bool _busy = false;
  String? _error;
  int? _previewIndex;
  bool _previewLocal = false;

  @override
  Widget build(BuildContext context) {
    final controller = AppScope.controllerOf(context);
    final localSources = AppScope.of(context).localSources;
    return ListenableBuilder(
      listenable: controller,
      builder: (context, _) {
        final sources = controller.enabledSources
            .where((source) => source.manifest != null)
            .toList(growable: false);
        final localActive = controller.localMode;
        final activeId = localActive ? '' : controller.activeSourceId;
        final activeSource = _findActive(
          sources,
          activeId,
          controller.activeSource?.gatewayId,
        );
        return FilmTheme(
          child: Scaffold(
            backgroundColor: Console.ink,
            body: Stack(
              fit: StackFit.expand,
              children: [
                const CustomPaint(painter: _RoomPainter()),
                Padding(
                  padding: EdgeInsets.only(
                    top: isMobilePlatform ? 0 : AppSizes.titleBar,
                  ),
                  child: SafeArea(
                    child: LayoutBuilder(
                      builder: (context, constraints) {
                        final wide = constraints.maxWidth >= 900;
                        return Center(
                          child: ConstrainedBox(
                            constraints: const BoxConstraints(maxWidth: 1360),
                            child: SingleChildScrollView(
                              padding: EdgeInsets.fromLTRB(
                                wide ? 48 : 18,
                                12,
                                wide ? 48 : 18,
                                34,
                              ),
                              child: Column(
                                crossAxisAlignment: CrossAxisAlignment.stretch,
                                children: [
                                  _header(
                                    context,
                                    controller,
                                    localSources,
                                    activeSource,
                                    localActive,
                                    wide,
                                  ),
                                  if (_error != null) ...[
                                    const SizedBox(height: 14),
                                    _fault(_error!),
                                  ],
                                  SizedBox(height: wide ? 22 : 16),
                                  if (wide)
                                    Row(
                                      crossAxisAlignment:
                                          CrossAxisAlignment.start,
                                      children: [
                                        Expanded(
                                          flex: 7,
                                          child: _rack(
                                            controller,
                                            sources,
                                            activeSource,
                                            localActive,
                                            wide,
                                          ),
                                        ),
                                        const SizedBox(width: 24),
                                        Expanded(
                                          flex: 5,
                                          child: _monitor(
                                            context,
                                            controller,
                                            sources,
                                            activeSource,
                                            localActive,
                                            wide,
                                          ),
                                        ),
                                      ],
                                    )
                                  else ...[
                                    _monitor(
                                      context,
                                      controller,
                                      sources,
                                      activeSource,
                                      localActive,
                                      false,
                                    ),
                                    const SizedBox(height: 16),
                                    _rack(
                                      controller,
                                      sources,
                                      activeSource,
                                      localActive,
                                      false,
                                    ),
                                  ],
                                  SizedBox(height: wide ? 26 : 20),
                                  _incoming(controller, localSources),
                                ],
                              ),
                            ),
                          ),
                        );
                      },
                    ),
                  ),
                ),
                if (_busy)
                  const Positioned(
                    top: 0,
                    left: 0,
                    right: 0,
                    child: LinearProgressIndicator(
                      minHeight: 2,
                      color: Console.signal,
                      backgroundColor: Colors.transparent,
                    ),
                  ),
              ],
            ),
          ),
        );
      },
    );
  }

  DiscoveredSource? _findActive(
    List<DiscoveredSource> sources,
    String activeId,
    String? gatewayId,
  ) {
    for (final source in sources) {
      if (source.sourceId == activeId && source.gatewayId == gatewayId) {
        return source;
      }
    }
    return null;
  }

  Widget _header(
    BuildContext context,
    AppController controller,
    LocalSourcesService localSources,
    DiscoveredSource? activeSource,
    bool localActive,
    bool wide,
  ) {
    return Row(
      crossAxisAlignment: CrossAxisAlignment.center,
      children: [
        if (Navigator.of(context).canPop()) ...[
          _BackKey(onTap: () => Navigator.of(context).maybePop()),
          const SizedBox(width: 12),
        ],
        const Spacer(),
        if (wide) ...[
          _online(activeSource, localActive),
          const SizedBox(width: 12),
        ],
        ConsoleKey(
          label: '添加源',
          icon: Icons.add_rounded,
          width: wide ? 108 : 96,
          height: 40,
          enabled: !_busy,
          onTap: () => _add(controller, localSources),
        ),
      ],
    );
  }

  Widget _online(DiscoveredSource? activeSource, bool localActive) {
    final label = localActive
        ? '本机放映'
        : activeSource == null
            ? '无信号'
            : '正在放映';
    final live = localActive || activeSource != null;
    return Container(
      height: 40,
      padding: const EdgeInsets.symmetric(horizontal: 10),
      decoration: BoxDecoration(
        border: Border.all(color: Console.line),
      ),
      child: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          Container(
            width: 5,
            height: 5,
            decoration: BoxDecoration(
              color: live ? Console.signal : Console.faint,
              shape: BoxShape.circle,
            ),
          ),
          const SizedBox(width: 7),
          Text(
            label,
            style: Console.sans(
              9,
              weight: FontWeight.w500,
              color: live ? Console.bone : Console.fog,
              letterSpacing: 0.6,
            ),
          ),
        ],
      ),
    );
  }

  Widget _fault(String message) {
    return Container(
      padding: const EdgeInsets.fromLTRB(12, 9, 12, 9),
      decoration: const BoxDecoration(
        color: Console.raised,
        border: Border(
          left: BorderSide(color: Console.signal, width: 3),
          bottom: BorderSide(color: Console.line),
        ),
      ),
      child: Row(
        children: [
          Text(
            '错误',
            style: Console.sans(
              9,
              color: Console.signal,
              weight: FontWeight.w500,
              letterSpacing: 0.8,
            ),
          ),
          const SizedBox(width: 12),
          Expanded(
            child: Text(
              message,
              style: Console.mono(
                9.5,
                color: Console.fog,
                letterSpacing: 0.2,
                height: 1.35,
              ),
            ),
          ),
        ],
      ),
    );
  }

  Widget _rack(
    AppController controller,
    List<DiscoveredSource> sources,
    DiscoveredSource? activeSource,
    bool localActive,
    bool wide,
  ) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Row(
          children: [
            Text(
              '信号通道',
              style: Console.sans(
                9,
                weight: FontWeight.w500,
                color: Console.fog,
                letterSpacing: 1.0,
              ),
            ),
            const Spacer(),
            Text(
              '${sources.length.toString().padLeft(2, '0')} + 本机',
              style: Console.mono(
                8.5,
                color: Console.faint,
                letterSpacing: 1.0,
              ),
            ),
          ],
        ),
        const SizedBox(height: 9),
        Container(height: 1, color: Console.line),
        for (var i = 0; i < sources.length; i++)
          AgentTarget(
            id: 'source.${sources[i].sourceId}',
            label: sources[i].name,
            child: _ChannelKey(
              index: i,
              channel: (i + 1).toString().padLeft(2, '0'),
              name: sources[i].name.isEmpty ? '未命名源' : sources[i].name,
              description: sources[i].description.isEmpty
                  ? '来源提供的片库'
                  : sources[i].description,
              tags: _tagsFor(sources[i]),
              active: !localActive && identical(sources[i], activeSource),
              busy: _busy,
              wide: wide,
              onTap: () => _select(controller, sources[i]),
              onHover: (inside) {
                if (inside) {
                  setState(() {
                    _previewIndex = i;
                    _previewLocal = false;
                  });
                } else if (_previewIndex == i) {
                  setState(() => _previewIndex = null);
                }
              },
              onEdit: () => _edit(controller, sources[i]),
              onDelete: () => _delete(controller, sources[i]),
            ),
          ),
        AgentTarget(
          id: 'source.local',
          label: '本机视频',
          child: _ChannelKey(
            index: null,
            channel: '本机',
            name: '本机视频',
            description: '播放电脑上的文件，不经过内容源',
            tags: const ['本地文件'],
            active: localActive,
            busy: _busy,
            wide: wide,
            onTap: () => _local(controller),
            onHover: (inside) {
              if (inside) {
                setState(() {
                  _previewLocal = true;
                  _previewIndex = null;
                });
              } else if (_previewLocal) {
                setState(() => _previewLocal = false);
              }
            },
          ),
        ),
        if (sources.isEmpty) ...[
          const SizedBox(height: 18),
          _NoSignalRack(
            onAdd: _busy
                ? null
                : () => _add(
                      controller,
                      AppScope.of(context).localSources,
                    ),
          ),
        ],
      ],
    );
  }

  Widget _monitor(
    BuildContext context,
    AppController controller,
    List<DiscoveredSource> sources,
    DiscoveredSource? activeSource,
    bool localActive,
    bool wide,
  ) {
    final previewSource = _previewIndex != null &&
            _previewIndex! >= 0 &&
            _previewIndex! < sources.length
        ? sources[_previewIndex!]
        : null;
    final showLocal = _previewLocal || (previewSource == null && localActive);
    final current = showLocal
        ? null
        : previewSource ??
            activeSource ??
            (sources.isEmpty ? null : sources.first);
    final currentIndex = current == null ? -1 : sources.indexOf(current);
    final active = showLocal
        ? localActive
        : current != null && identical(current, activeSource);
    final previewing =
        !active && (previewSource != null || (_previewLocal && !localActive));
    final channel = showLocal
        ? '本机'
        : currentIndex >= 0
            ? (currentIndex + 1).toString().padLeft(2, '0')
            : '00';
    final String name;
    if (showLocal) {
      name = '本机视频';
    } else if (current == null) {
      name = '无信号';
    } else {
      name = current.name.isEmpty ? '未命名源' : current.name;
    }
    final description = showLocal
        ? '直接打开电脑上的文件，不经过任何内容源。'
        : current == null
            ? '还没有接入内容源。'
            : current.description.isEmpty
                ? '来源提供的片库。'
                : current.description;
    final tags = showLocal
        ? const ['本地文件']
        : current == null
            ? const <String>[]
            : _tagsFor(current);
    final canPop = Navigator.of(context).canPop();
    final onEnter = showLocal
        ? () => _local(controller)
        : current == null
            ? () => _add(controller, AppScope.of(context).localSources)
            : active && !previewing
                ? (canPop ? () => _popPage() : null)
                : () => _select(controller, current);

    return _ProgramMonitor(
      channel: channel,
      name: name,
      description: description,
      tags: tags,
      active: active,
      previewing: previewing,
      local: showLocal,
      requiresAuth: current?.requiresAuth ?? false,
      localSource: showLocal || (current?.isLocal ?? false),
      wide: wide,
      actionLabel: showLocal
          ? '打开本机视频'
          : current == null
              ? '添加源'
              : active && !previewing
                  ? '返回放映'
                  : '接入此源',
      onEnter: onEnter,
    );
  }

  Widget _incoming(
    AppController controller,
    LocalSourcesService localSources,
  ) {
    if (!controller.showRecommendedSources) {
      return Row(
        children: [
          Container(width: 18, height: 1, color: Console.signal),
          const SizedBox(width: 9),
          Text(
            '推荐源已收起',
            style: Console.mono(8.5, color: Console.faint, letterSpacing: 1.4),
          ),
          const Spacer(),
          _TextKey(
            label: '展开',
            onTap: () => controller.setShowRecommendedSources(true),
          ),
        ],
      );
    }
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Row(
          children: [
            Container(width: 18, height: 1, color: Console.signal),
            const SizedBox(width: 9),
            Text(
              '推荐源',
              style: Console.mono(
                8.5,
                color: Console.fog,
                letterSpacing: 1.6,
              ),
            ),
            const Spacer(),
            _TextKey(
              label: '收起',
              onTap: () => controller.setShowRecommendedSources(false),
            ),
          ],
        ),
        const SizedBox(height: 9),
        RecommendedSourcesPanel(
          key: const ValueKey('recommended-sources'),
          controller: controller,
          localSources: localSources,
          rail: true,
          onClose: () => controller.setShowRecommendedSources(false),
        ),
      ],
    );
  }

  Future<void> _select(
    AppController controller,
    DiscoveredSource source,
  ) async {
    if (_busy) return;
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      await controller.selectSource(source);
      await _popPage();
    } on Object catch (error) {
      if (mounted) setState(() => _error = describeGatewayError(error));
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  /// A closing popup menu can still be the top route. Popping this page with
  /// a bool while that route is on top makes the menu route receive the bool
  /// and throw. Wait until this page is current again, then pop it.
  Future<void> _popPage() async {
    final navigator = Navigator.of(context);
    if (!navigator.canPop()) return;
    final route = ModalRoute.of(context);
    if (route == null) {
      if (mounted) Navigator.of(context).pop(true);
      return;
    }
    for (var attempt = 0;
        attempt < 12 && mounted && !route.isCurrent;
        attempt++) {
      await Future<void>.delayed(const Duration(milliseconds: 30));
    }
    if (mounted && route.isCurrent) {
      Navigator.of(context).pop(true);
    }
  }

  Future<void> _local(AppController controller) async {
    await controller.enableLocalMode();
    await _popPage();
  }

  Future<void> _add(
    AppController controller,
    LocalSourcesService localSources,
  ) async {
    final added = await showAddSourceFlow(
      context,
      controller: controller,
      localSources: localSources,
      onAddNetwork: (url) => _addNetwork(controller, url),
    );
    if (added && mounted) await _popPage();
  }

  Future<bool> _addNetwork(AppController controller, String url) async {
    if (!mounted) return false;
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      final manifests = await controller.addGateway(url);
      if (manifests.isEmpty) {
        if (mounted) setState(() => _error = '这个地址没有提供可用的源。');
        return false;
      }
      await controller.selectSourceById(manifests.first.id);
      return true;
    } on Object catch (error) {
      if (mounted) setState(() => _error = describeGatewayError(error));
      return false;
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _edit(
    AppController controller,
    DiscoveredSource source,
  ) async {
    final gateway = _gatewayFor(controller, source);
    if (gateway == null) return;
    final url = await showSourceUrlDialog(
      context,
      title: '编辑地址',
      initialUrl: gateway.baseUrl,
      confirmLabel: '保存',
    );
    if (url == null || url.isEmpty || !mounted) return;
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      await controller.updateGateway(gateway.id, rawUrl: url);
    } on Object catch (error) {
      if (mounted) setState(() => _error = describeGatewayError(error));
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _delete(
    AppController controller,
    DiscoveredSource source,
  ) async {
    final gateway = _gatewayFor(controller, source);
    if (gateway == null) return;
    final name = source.name.isEmpty ? '该内容源' : source.name;
    final local = gateway.kind == 'local-js';
    final core = gateway.kind == 'core';
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: Text(core
            ? '删除内置源'
            : local
                ? '删除本地源'
                : '删除内容源'),
        content: Text(
          core
              ? '删除「$name」？下载到本机的核心文件也会被删除。'
              : local
                  ? '删除「$name」？下载到本机的源脚本会被移除。'
                  : '删除「$name」？这个地址下的所有内容源都会被移除。',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(dialogContext).pop(false),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: () => Navigator.of(dialogContext).pop(true),
            child: const Text('删除'),
          ),
        ],
      ),
    );
    if (confirmed != true || !mounted) return;
    if (local) {
      await AppScope.of(context)
          .localSources
          .remove(gateway.localId, controller);
    } else {
      await controller.removeGateway(gateway.id);
    }
  }

  GatewayConfig? _gatewayFor(
    AppController controller,
    DiscoveredSource source,
  ) {
    for (final gateway in controller.gateways) {
      if (gateway.id == source.gatewayId) return gateway;
    }
    return null;
  }
}

/// The one lit object on the page: the active input. The rest of the rack is
/// printed steel; hovering a key previews it on the monitor without tuning in.
class _ChannelKey extends StatefulWidget {
  const _ChannelKey({
    required this.index,
    required this.channel,
    required this.name,
    required this.description,
    required this.tags,
    required this.active,
    required this.busy,
    required this.wide,
    required this.onTap,
    required this.onHover,
    this.onEdit,
    this.onDelete,
  });

  final int? index;
  final String channel;
  final String name;
  final String description;
  final List<String> tags;
  final bool active;
  final bool busy;
  final bool wide;
  final VoidCallback onTap;
  final ValueChanged<bool> onHover;
  final VoidCallback? onEdit;
  final VoidCallback? onDelete;

  @override
  State<_ChannelKey> createState() => _ChannelKeyState();
}

class _ChannelKeyState extends State<_ChannelKey> {
  bool _hover = false;
  bool _pressed = false;
  bool _focused = false;

  @override
  Widget build(BuildContext context) {
    final light = widget.active;
    final fg = light ? Console.ink : Console.bone;
    final sub = light ? Console.ink.withValues(alpha: 0.62) : Console.fog;
    final faint = light ? Console.ink.withValues(alpha: 0.4) : Console.faint;
    final height = widget.wide ? 104.0 : 94.0;
    return Semantics(
      button: true,
      selected: light,
      label: '${widget.name}，${light ? '正在使用' : '切换到此源'}',
      child: MouseRegion(
        cursor: SystemMouseCursors.click,
        onEnter: (_) {
          setState(() => _hover = true);
          widget.onHover(true);
        },
        onExit: (_) {
          setState(() => _hover = false);
          widget.onHover(false);
        },
        child: Focus(
          onFocusChange: (value) => setState(() => _focused = value),
          onKeyEvent: (node, event) {
            if (event is KeyDownEvent &&
                (event.logicalKey == LogicalKeyboardKey.enter ||
                    event.logicalKey == LogicalKeyboardKey.space)) {
              if (!widget.busy) widget.onTap();
              return KeyEventResult.handled;
            }
            return KeyEventResult.ignored;
          },
          child: GestureDetector(
            behavior: HitTestBehavior.opaque,
            onTapDown: (_) => setState(() => _pressed = true),
            onTapCancel: () => setState(() => _pressed = false),
            onTap: widget.busy ? null : widget.onTap,
            child: AnimatedContainer(
              duration: const Duration(milliseconds: 140),
              height: height,
              decoration: BoxDecoration(
                color: light
                    ? Console.bone
                    : (_hover || _focused || _pressed
                        ? Console.raised
                        : Colors.transparent),
                border: Border(
                  bottom: BorderSide(
                    color: light ? Colors.transparent : Console.line,
                  ),
                ),
              ),
              child: Row(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  AnimatedContainer(
                    duration: const Duration(milliseconds: 140),
                    width: 3,
                    color: light ? Console.signal : Colors.transparent,
                  ),
                  SizedBox(
                    width: widget.wide ? 58 : 48,
                    child: Column(
                      mainAxisAlignment: MainAxisAlignment.center,
                      children: [
                        Text(
                          widget.channel,
                          style: Console.mono(
                            widget.wide ? 17 : 15,
                            color: light ? Console.ink : Console.bone,
                            weight: FontWeight.w700,
                            letterSpacing: 0.4,
                          ),
                        ),
                        const SizedBox(height: 2),
                        Text(
                          widget.index == null ? '本机' : '频道',
                          style: Console.mono(
                            7,
                            color: faint,
                            letterSpacing: 1.4,
                          ),
                        ),
                      ],
                    ),
                  ),
                  Expanded(
                    child: Padding(
                      padding: EdgeInsets.symmetric(
                        vertical: widget.wide ? 13 : 10,
                      ),
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        mainAxisAlignment: MainAxisAlignment.center,
                        children: [
                          Row(
                            children: [
                              Flexible(
                                child: Text(
                                  widget.name,
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                  style: Console.sans(
                                    widget.wide ? 24 : 20,
                                    weight: FontWeight.w800,
                                    color: fg,
                                    letterSpacing: -0.7,
                                    height: 1,
                                  ),
                                ),
                              ),
                              if (light) ...[
                                const SizedBox(width: 10),
                                Container(
                                  width: 5,
                                  height: 5,
                                  decoration: const BoxDecoration(
                                    color: Console.signal,
                                    shape: BoxShape.circle,
                                  ),
                                ),
                                const SizedBox(width: 5),
                                Text(
                                  '放映中',
                                  style: Console.mono(
                                    8,
                                    color: Console.signal,
                                    weight: FontWeight.w700,
                                    letterSpacing: 1.1,
                                  ),
                                ),
                              ],
                            ],
                          ),
                          const SizedBox(height: 4),
                          Text(
                            widget.description,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: Console.sans(
                              widget.wide ? 11.5 : 10.5,
                              weight: FontWeight.w400,
                              color: sub,
                              height: 1.35,
                              letterSpacing: 0,
                            ),
                          ),
                          if (widget.tags.isNotEmpty) ...[
                            const SizedBox(height: 6),
                            Wrap(
                              spacing: 5,
                              runSpacing: 4,
                              children: [
                                for (final tag in widget.tags.take(4))
                                  ConsoleTag(
                                    label: tag,
                                    color: light ? Console.ink : faint,
                                    border: light
                                        ? Console.ink.withValues(alpha: 0.28)
                                        : null,
                                  ),
                              ],
                            ),
                          ],
                        ],
                      ),
                    ),
                  ),
                  Padding(
                    padding: EdgeInsets.only(
                      left: 8,
                      right: widget.wide ? 8 : 4,
                    ),
                    child: Row(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        if (widget.wide)
                          Text(
                            light ? '放映中' : '进入',
                            style: Console.mono(
                              8,
                              color: light ? Console.ink : faint,
                              letterSpacing: 1.1,
                            ),
                          ),
                        const SizedBox(width: 5),
                        AnimatedSlide(
                          duration: const Duration(milliseconds: 140),
                          offset: _hover && !light
                              ? const Offset(0.12, 0)
                              : Offset.zero,
                          child: Icon(
                            Icons.arrow_forward_rounded,
                            size: 15,
                            color: light
                                ? Console.ink
                                : (_hover ? Console.signal : faint),
                          ),
                        ),
                      ],
                    ),
                  ),
                  if (widget.onEdit != null || widget.onDelete != null)
                    PopupMenuButton<String>(
                      tooltip: '管理',
                      iconSize: 17,
                      padding: EdgeInsets.zero,
                      color: Film.inkSoft,
                      icon: Icon(
                        Icons.more_horiz_rounded,
                        size: 17,
                        color: faint,
                      ),
                      onSelected: (value) {
                        if (value == 'edit') widget.onEdit?.call();
                        if (value == 'delete') widget.onDelete?.call();
                      },
                      itemBuilder: (context) => const [
                        PopupMenuItem(value: 'edit', child: Text('编辑地址')),
                        PopupMenuItem(value: 'delete', child: Text('删除源')),
                      ],
                    )
                  else
                    SizedBox(width: widget.wide ? 40 : 30),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }
}

/// The program monitor: a spec plate for the channel under the pointer. It
/// never fetches artwork, so switching previews costs no network.
class _ProgramMonitor extends StatelessWidget {
  const _ProgramMonitor({
    required this.channel,
    required this.name,
    required this.description,
    required this.tags,
    required this.active,
    required this.previewing,
    required this.local,
    required this.requiresAuth,
    required this.localSource,
    required this.wide,
    required this.actionLabel,
    this.onEnter,
  });

  final String channel;
  final String name;
  final String description;
  final List<String> tags;
  final bool active;
  final bool previewing;
  final bool local;
  final bool requiresAuth;
  final bool localSource;
  final bool wide;
  final String actionLabel;
  final VoidCallback? onEnter;

  @override
  Widget build(BuildContext context) {
    final status = active ? '正在放映' : (previewing ? '预听' : '待机');
    final statusColor =
        active ? Console.signal : (previewing ? Console.bone : Console.faint);
    return Container(
      height: wide ? 344 : 236,
      decoration: BoxDecoration(
        color: Console.raised,
        border: Border(
          left: BorderSide(
            color: active ? Console.signal : Console.line,
            width: active ? 3 : 1,
          ),
          top: const BorderSide(color: Console.line),
          right: const BorderSide(color: Console.line),
          bottom: const BorderSide(color: Console.line),
        ),
      ),
      clipBehavior: Clip.hardEdge,
      child: Stack(
        children: [
          Positioned(
            right: 6,
            top: wide ? 28 : 12,
            child: Text(
              channel,
              style: Console.sans(
                wide ? 172 : 104,
                weight: FontWeight.w900,
                color: Console.bone.withValues(alpha: 0.035),
                letterSpacing: wide ? -12 : -6,
                height: 0.8,
              ),
            ),
          ),
          Padding(
            padding: EdgeInsets.fromLTRB(
              wide ? 22 : 17,
              0,
              wide ? 22 : 17,
              wide ? 18 : 14,
            ),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                SizedBox(
                  height: wide ? 38 : 32,
                  child: Row(
                    children: [
                      Container(
                        width: 5,
                        height: 5,
                        decoration: BoxDecoration(
                          color: statusColor,
                          shape: BoxShape.circle,
                        ),
                      ),
                      const SizedBox(width: 7),
                      Text(
                        status,
                        style: Console.sans(
                          wide ? 9 : 8.5,
                          color: statusColor,
                          weight: FontWeight.w500,
                          letterSpacing: 0.7,
                        ),
                      ),
                      const Spacer(),
                      Text(
                        '频道 $channel',
                        style: Console.sans(
                          wide ? 8.5 : 8,
                          weight: FontWeight.w500,
                          color: Console.faint,
                          letterSpacing: 0.6,
                        ),
                      ),
                    ],
                  ),
                ),
                Container(height: 1, color: Console.line),
                SizedBox(height: wide ? 22 : 14),
                AnimatedSwitcher(
                  duration: const Duration(milliseconds: 120),
                  child: Column(
                    key: ValueKey(name),
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        name,
                        maxLines: 2,
                        overflow: TextOverflow.ellipsis,
                        style: Console.sans(
                          wide ? 38 : 27,
                          weight: FontWeight.w900,
                          letterSpacing: wide ? -1.5 : -1,
                          height: 1.02,
                        ),
                      ),
                      SizedBox(height: wide ? 10 : 7),
                      Text(
                        description,
                        maxLines: wide ? 3 : 2,
                        overflow: TextOverflow.ellipsis,
                        style: Console.sans(
                          wide ? 11.5 : 10.5,
                          weight: FontWeight.w400,
                          color: Console.fog,
                          height: 1.5,
                        ),
                      ),
                      SizedBox(height: wide ? 14 : 9),
                      Wrap(
                        spacing: 6,
                        runSpacing: 5,
                        children: [
                          for (final tag in tags.take(4))
                            ConsoleTag(label: tag, color: Console.faint),
                        ],
                      ),
                    ],
                  ),
                ),
                const Spacer(),
                if (wide) ...[
                  Container(height: 1, color: Console.line),
                  const SizedBox(height: 10),
                  Row(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Expanded(
                        flex: 2,
                        child: _MonitorSpec(
                          label: '账号',
                          value: requiresAuth ? '需要登录' : '公开',
                        ),
                      ),
                      const SizedBox(width: 14),
                      Expanded(
                        flex: 2,
                        child: _MonitorSpec(
                          label: '路径',
                          value: localSource ? '本地' : '远程',
                        ),
                      ),
                      const SizedBox(width: 14),
                      Expanded(
                        flex: 2,
                        child: _MonitorSpec(label: '输入', value: channel),
                      ),
                    ],
                  ),
                  const SizedBox(height: 10),
                ],
                Row(
                  children: [
                    Expanded(
                      child: Text(
                        '输入 $channel',
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: Console.sans(
                          wide ? 8.5 : 8,
                          weight: FontWeight.w500,
                          color: Console.faint,
                          letterSpacing: 0.5,
                        ),
                      ),
                    ),
                    const SizedBox(width: 10),
                    if (onEnter != null)
                      ConsoleKey(
                        label: actionLabel,
                        icon: local
                            ? Icons.folder_open_rounded
                            : Icons.arrow_forward_rounded,
                        filled: previewing,
                        height: wide ? 38 : 34,
                        onTap: onEnter,
                      ),
                  ],
                ),
              ],
            ),
          ),
        ],
      ),
    );
  }
}

class _MonitorSpec extends StatelessWidget {
  const _MonitorSpec({required this.label, required this.value});

  final String label;
  final String value;

  @override
  Widget build(BuildContext context) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text(
          label,
          style: Console.sans(
            8.5,
            weight: FontWeight.w500,
            color: Console.faint,
            letterSpacing: 0.8,
          ),
        ),
        const SizedBox(height: 3),
        Text(
          value,
          maxLines: 1,
          overflow: TextOverflow.ellipsis,
          style: Console.sans(
            9,
            weight: FontWeight.w500,
            color: Console.bone,
            letterSpacing: 0.4,
          ),
        ),
      ],
    );
  }
}

class _NoSignalRack extends StatelessWidget {
  const _NoSignalRack({this.onAdd});

  final VoidCallback? onAdd;

  @override
  Widget build(BuildContext context) {
    return Container(
      padding: const EdgeInsets.fromLTRB(18, 16, 18, 16),
      decoration: BoxDecoration(
        border: Border.all(color: Console.line),
      ),
      child: Row(
        children: [
          const Icon(Icons.sensors_off_rounded, size: 22, color: Console.faint),
          const SizedBox(width: 12),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  '没有内容源',
                  style: Console.mono(
                    9,
                    color: Console.bone,
                    letterSpacing: 1.1,
                  ),
                ),
                const SizedBox(height: 4),
                Text(
                  '接入一个源开始放映。',
                  style: Console.sans(
                    11,
                    weight: FontWeight.w400,
                    color: Console.fog,
                    height: 1.4,
                  ),
                ),
              ],
            ),
          ),
          if (onAdd != null)
            ConsoleKey(
              label: '接入',
              icon: Icons.add_rounded,
              onTap: onAdd,
              height: 36,
            ),
        ],
      ),
    );
  }
}

class _BackKey extends StatelessWidget {
  const _BackKey({required this.onTap});

  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    return Semantics(
      button: true,
      label: '返回',
      child: Material(
        color: Colors.transparent,
        child: InkWell(
          onTap: onTap,
          child: Container(
            width: 40,
            height: 40,
            decoration: BoxDecoration(
              border: Border.all(color: Console.line),
            ),
            child: const Icon(
              Icons.arrow_back_rounded,
              size: 17,
              color: Console.bone,
            ),
          ),
        ),
      ),
    );
  }
}

class _TextKey extends StatelessWidget {
  const _TextKey({required this.label, required this.onTap});

  final String label;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    return InkWell(
      onTap: onTap,
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 2, vertical: 4),
        child: Text(
          label,
          style: Console.mono(8.5, color: Console.fog, letterSpacing: 1.0),
        ),
      ),
    );
  }
}

/// A static test-card grid and one warm lamp in the corner. No blur, no
/// continuous animation; it repaints only when the window size changes.
class _RoomPainter extends CustomPainter {
  const _RoomPainter();

  @override
  void paint(Canvas canvas, Size size) {
    final step = size.width < 700 ? 64.0 : 80.0;
    final grid = Paint()
      ..color = const Color(0x0AFFFFFF)
      ..strokeWidth = 1;
    for (double x = step; x < size.width; x += step) {
      canvas.drawLine(Offset(x, 0), Offset(x, size.height), grid);
    }
    for (double y = step; y < size.height; y += step) {
      canvas.drawLine(Offset(0, y), Offset(size.width, y), grid);
    }
    final center = Offset(size.width * 0.84, -size.height * 0.08);
    final radius = size.width * 0.58;
    final glow = Paint()
      ..shader = const RadialGradient(
        colors: [Color(0x18FF4B2C), Color(0x00FF4B2C)],
        stops: [0, 1],
      ).createShader(Rect.fromCircle(center: center, radius: radius));
    canvas.drawRect(Offset.zero & size, glow);

    final mark = Paint()
      ..color = const Color(0x22E9E4D7)
      ..strokeWidth = 1;
    void corner(Offset origin, double dx, double dy) {
      canvas.drawLine(origin, origin + Offset(12 * dx, 0), mark);
      canvas.drawLine(origin, origin + Offset(0, 12 * dy), mark);
    }

    corner(const Offset(18, 18), 1, 1);
    corner(Offset(size.width - 18, 18), -1, 1);
    corner(Offset(18, size.height - 18), 1, -1);
    corner(Offset(size.width - 18, size.height - 18), -1, -1);
  }

  @override
  bool shouldRepaint(covariant _RoomPainter oldDelegate) => false;
}

List<String> _tagsFor(DiscoveredSource source) {
  final tags = <String>[];
  if (source.isLocal) tags.add('本地源');
  if (source.requiresAuth) tags.add('需登录');
  for (final capability in source.capabilities) {
    final label = _capabilityLabel(capability);
    if (label != null && !tags.contains(label)) tags.add(label);
    if (tags.length >= 4) break;
  }
  if (tags.isEmpty) tags.add('片库');
  return tags;
}

String? _capabilityLabel(String capability) {
  switch (capability) {
    case 'feed':
      return '信息流';
    case 'search':
      return '搜索';
    case 'rank':
      return '榜单';
    case 'category':
      return '分类';
    case 'comments':
      return '评论';
    case 'danmaku':
      return '弹幕';
    case 'auth':
      return '账号';
    case 'favorites':
      return '收藏';
    case 'history':
      return '历史';
    case 'progress':
      return '进度';
    default:
      return null;
  }
}

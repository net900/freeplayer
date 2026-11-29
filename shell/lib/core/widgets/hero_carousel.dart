import 'dart:async';

import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter/rendering.dart' show ScrollDirection;

import '../sp/models.dart';
import '../theme/tokens.dart';
import 'cover_image.dart';
import 'film.dart';

/// Full-bleed programme banner for catalogue home pages, modelled on a portal
/// swiper: the artwork fills the frame, a dark mask carries the copy at the
/// bottom left, and numbered paging sits over the picture.
class HeroCarousel extends StatefulWidget {
  const HeroCarousel({
    super.key,
    required this.items,
    required this.onOpenDetail,
    required this.onPlay,
    this.onIndexChanged,
    this.leftInset = 0,
    this.busy = false,
  });

  final List<Item> items;
  /// Space the floating navigation rail covers, so the copy and the arrows do
  /// not slide underneath it when the artwork is full-window.
  final double leftInset;

  /// A play request is in flight: the action shows a spinner instead of
  /// letting the user tap again.
  final bool busy;
  final void Function(Item item) onOpenDetail;
  final void Function(Item item) onPlay;

  /// Lets the page light its full-screen atmosphere with the current slide.
  final ValueChanged<int>? onIndexChanged;

  @override
  State<HeroCarousel> createState() => HeroCarouselState();
}

class HeroCarouselState extends State<HeroCarousel> {
  final PageController _controller = PageController();
  Timer? _timer;
  int _index = 0;
  bool _held = false;
  final Set<String> _warmed = <String>{};

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addPostFrameCallback((_) {
      _start();
      _warmAround(_index);
    });
  }

  @override
  void didUpdateWidget(HeroCarousel oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (!identical(oldWidget.items, widget.items)) {
      _warmed.clear();
      // The controller keeps its page; the index follows the list it now
      // points at instead of snapping back to the first slide.
      final index =
          widget.items.isEmpty ? 0 : _index.clamp(0, widget.items.length - 1);
      _index = index;
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted) _warmAround(_index);
      });
    }
  }

  /// Decodes the next slides before they are shown: a portal swiper that only
  /// fetches the picture when it flips leaves a black frame every 7 seconds.
  /// The window size matches `CoverImage`'s cache key so the decoded bitmap is
  /// reused instead of downloaded twice.
  void _warmAround(int index) {
    final items = widget.items;
    if (items.isEmpty) return;
    final compact = MediaQuery.sizeOf(context).width < 700;
    final width = compact ? 1000 : 1600;
    for (var offset = 1; offset <= 2; offset++) {
      final item = items[(index + offset) % items.length];
      final url = artOf(item);
      if (url.isEmpty || !_warmed.add('$url@$width')) continue;
      precacheImage(
        ResizeImage(NetworkImage(url), width: width),
        context,
        onError: (Object _, StackTrace? __) {},
      );
    }
  }

  @override
  void dispose() {
    _timer?.cancel();
    _controller.dispose();
    super.dispose();
  }

  void _start() {
    _timer?.cancel();
    if (!mounted || widget.items.length < 2) return;
    _timer = Timer.periodic(const Duration(seconds: 7), (_) {
      if (_held || !mounted || !_controller.hasClients) return;
      final next = (_index + 1) % widget.items.length;
      _controller.animateToPage(
        next,
        duration: const Duration(milliseconds: 560),
        curve: AppDuration.ease,
      );
    });
  }

  void _pause() {
    _held = true;
    _timer?.cancel();
  }

  void _resume() {
    if (!_held) return;
    _held = false;
    _start();
  }

  void _step(int delta) {
    if (!_controller.hasClients || widget.items.length < 2) return;
    _pause();
    final next = (_index + delta + widget.items.length) % widget.items.length;
    _controller
        .animateToPage(
          next,
          duration: const Duration(milliseconds: 340),
          curve: AppDuration.ease,
        )
        .whenComplete(_resume);
  }

  /// Lets the page jump from its own strip or pager.
  void showIndex(int index) => _jump(index);

  void _jump(int index) {
    if (!_controller.hasClients) return;
    _pause();
    _controller
        .animateToPage(
          index,
          duration: const Duration(milliseconds: 380),
          curve: AppDuration.ease,
        )
        .whenComplete(_resume);
  }

  @override
  Widget build(BuildContext context) {
    final items = widget.items;
    if (items.isEmpty) return const SizedBox.shrink();
    return LayoutBuilder(
      builder: (context, constraints) {
        final compact = constraints.maxWidth < 700;
        return MouseRegion(
          onEnter: (_) => _pause(),
          onExit: (_) => _resume(),
          child: Stack(
            fit: StackFit.expand,
            children: [
              NotificationListener<UserScrollNotification>(
                onNotification: (notification) {
                  if (notification.direction == ScrollDirection.idle) {
                    _resume();
                  } else {
                    _pause();
                  }
                  return false;
                },
                child: ScrollConfiguration(
                  behavior: ScrollConfiguration.of(context).copyWith(
                    dragDevices: const {
                      PointerDeviceKind.touch,
                      PointerDeviceKind.mouse,
                      PointerDeviceKind.trackpad,
                      PointerDeviceKind.stylus,
                    },
                  ),
                  child: PageView.builder(
                    controller: _controller,
                    itemCount: items.length,
                    onPageChanged: (index) {
                      setState(() => _index = index);
                      widget.onIndexChanged?.call(index);
                      WidgetsBinding.instance.addPostFrameCallback((_) {
                        if (mounted) _warmAround(index);
                      });
                    },
                    itemBuilder: (context, index) => _Slide(
                      item: items[index],
                      index: index,
                      total: items.length,
                      compact: compact,
                      leftInset: widget.leftInset,
                      busy: widget.busy,
                      onDetail: () => widget.onOpenDetail(items[index]),
                      onPlay: () => widget.onPlay(items[index]),
                    ),
                  ),
                ),
              ),
              if (!compact && items.length > 1) ...[
                Positioned(
                  left: widget.leftInset + 10,
                  top: 90,
                  bottom: 140,
                  child: Center(
                    child: _Arrow(
                      icon: Icons.arrow_back_ios_new_rounded,
                      onTap: () => _step(-1),
                    ),
                  ),
                ),
                Positioned(
                  right: 10,
                  top: 90,
                  bottom: 140,
                  child: Center(
                    child: _Arrow(
                      icon: Icons.arrow_forward_ios_rounded,
                      onTap: () => _step(1),
                    ),
                  ),
                ),
              ],
              if (items.length > 1)
                Positioned(
                  right: compact ? 18 : 28,
                  bottom: compact ? 96 : 118,
                  child: _Pager(
                    count: items.length,
                    index: _index,
                    onTap: _jump,
                  ),
                ),
            ],
          ),
        );
      },
    );
  }
}

class _Slide extends StatelessWidget {
  const _Slide({
    required this.item,
    required this.index,
    required this.total,
    required this.compact,
    required this.leftInset,
    required this.busy,
    required this.onDetail,
    required this.onPlay,
  });

  final Item item;
  final int index;
  final int total;
  final bool compact;
  final double leftInset;
  final bool busy;
  final VoidCallback onDetail;
  final VoidCallback onPlay;

  @override
  Widget build(BuildContext context) {
    final number = '${index + 1}'.padLeft(2, '0');
    final all = '$total'.padLeft(2, '0');
    final art = artOf(item);
    final categories = (item.extra['categories'] is List)
        ? (item.extra['categories'] as List)
            .map((e) => e.toString())
            .where((e) => e.isNotEmpty)
            .take(3)
            .join('  /  ')
        : '';
    final score = _text(item.extra['score']);
    final meta = <String>[
      if (_text(item.extra['area']).isNotEmpty) _text(item.extra['area']),
      ...item.badges.take(2),
      if (item.episodeCount > 0) '全 ${item.episodeCount} 集',
      if (score.isNotEmpty && score != '0') '$score 分',
    ].join('   ·   ');
    return Stack(
      fit: StackFit.expand,
      children: [
        if (art.isNotEmpty)
          CoverImage(
            url: art,
            seed: item.title,
            fit: BoxFit.cover,
            decodeWidth: compact ? 1000 : 1600,
          )
        else
          const ColoredBox(color: Color(0xFF0A0B0D)),
        // The portal mask: dark at the top for the header, clean in the middle,
        // heavy at the bottom where the copy sits.
        const DecoratedBox(
          decoration: BoxDecoration(
            gradient: LinearGradient(
              begin: Alignment.topCenter,
              end: Alignment.bottomCenter,
              colors: [
                Color(0x8C000000),
                Color(0x14000000),
                Color(0x66000000),
                Color(0xF2000000),
              ],
              stops: [0, 0.22, 0.55, 1],
            ),
          ),
        ),
        Positioned(
          left: leftInset + (compact ? 20 : 44),
          right: compact ? 20 : 44,
          bottom: compact ? 116 : 146,
          child: ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 820),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              mainAxisSize: MainAxisSize.min,
              children: [
                if (categories.isNotEmpty) ...[
                  Text(
                    categories,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: Film.mono(
                      9.5,
                      color: const Color(0xCCFFFFFF),
                      letterSpacing: 1.2,
                    ),
                  ),
                  const SizedBox(height: 8),
                ],
                Text(
                  item.title,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: Film.display(
                    compact ? 24 : 40,
                    color: Colors.white,
                    height: 1.05,
                    letterSpacing: compact ? -0.5 : -1.2,
                  ).copyWith(decoration: TextDecoration.none),
                ),
                if (meta.isNotEmpty) ...[
                  const SizedBox(height: 8),
                  Text(
                    meta,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: Film.mono(10, color: const Color(0xCCFFFFFF)),
                  ),
                ],
                if (!compact && item.description.isNotEmpty) ...[
                  const SizedBox(height: 8),
                  Text(
                    item.description,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: Film.body(
                      12.5,
                      color: const Color(0xBFFFFFFF),
                      height: 1.4,
                    ),
                  ),
                ],
                SizedBox(height: compact ? 12 : 16),
                Row(
                  children: [
                    _FillAction(
                      label: busy ? '正在打开' : '观看',
                      busy: busy,
                      onTap: onPlay,
                    ),
                    const SizedBox(width: 10),
                    _GhostAction(label: '剧集详情', onTap: onDetail),
                  ],
                ),
              ],
            ),
          ),
        ),
        Positioned(
          right: compact ? 18 : 30,
          top: compact ? 84 : 96,
          child: Text(
            '$number / $all',
            style: Film.mono(
              compact ? 9 : 10,
              color: const Color(0xB3FFFFFF),
              weight: FontWeight.w600,
              letterSpacing: 1.4,
            ),
          ),
        ),
      ],
    );
  }

  static String _text(Object? value) => value?.toString().trim() ?? '';
}

/// The wide promo artwork of a slide: the source's banner, then its wide
/// backdrop, and only then the poster.
String artOf(Item item) {
  final banner = item.extra['banner']?.toString().trim() ?? '';
  if (banner.isNotEmpty) return banner;
  final backdrop = item.extra['backdrop']?.toString().trim() ?? '';
  if (backdrop.isNotEmpty) return backdrop;
  return item.cover;
}

class _FillAction extends StatefulWidget {
  const _FillAction({
    required this.label,
    required this.onTap,
    this.busy = false,
  });

  final String label;
  final bool busy;
  final VoidCallback onTap;

  @override
  State<_FillAction> createState() => _FillActionState();
}

class _FillActionState extends State<_FillAction> {
  bool _hover = false;

  @override
  Widget build(BuildContext context) {
    return Semantics(
      button: true,
      label: widget.label,
      child: MouseRegion(
      cursor: SystemMouseCursors.click,
      onEnter: (_) => setState(() => _hover = true),
      onExit: (_) => setState(() => _hover = false),
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTap: widget.onTap,
        child: AnimatedContainer(
          duration: AppDuration.micro,
          padding: const EdgeInsets.symmetric(horizontal: 22, vertical: 11),
          color: _hover ? const Color(0xE6FFFFFF) : Colors.white,
          child: Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              if (widget.busy)
                const SizedBox(
                  width: 16,
                  height: 16,
                  child: CircularProgressIndicator(
                    strokeWidth: 1.8,
                    color: Color(0xFF0B0B0B),
                  ),
                )
              else
                const Icon(
                  Icons.play_arrow_rounded,
                  size: 18,
                  color: Color(0xFF0B0B0B),
                ),
              const SizedBox(width: 6),
              Text(
                widget.label,
                style: Film.body(
                  13,
                  color: const Color(0xFF0B0B0B),
                  weight: FontWeight.w700,
                  height: 1.1,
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

class _GhostAction extends StatefulWidget {
  const _GhostAction({required this.label, required this.onTap});

  final String label;
  final VoidCallback onTap;

  @override
  State<_GhostAction> createState() => _GhostActionState();
}

class _GhostActionState extends State<_GhostAction> {
  bool _hover = false;

  @override
  Widget build(BuildContext context) {
    return MouseRegion(
      cursor: SystemMouseCursors.click,
      onEnter: (_) => setState(() => _hover = true),
      onExit: (_) => setState(() => _hover = false),
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTap: widget.onTap,
        child: AnimatedContainer(
          duration: AppDuration.micro,
          padding: const EdgeInsets.symmetric(horizontal: 18, vertical: 11),
          decoration: BoxDecoration(
            border: Border.all(color: const Color(0x66FFFFFF)),
            color: const Color(0x33000000),
          ),
          child: Text(
            widget.label,
            style: Film.body(
              13,
              color: _hover ? Colors.white : const Color(0xD9FFFFFF),
              weight: FontWeight.w600,
              height: 1.1,
            ),
          ),
        ),
      ),
    );
  }
}

class _Arrow extends StatefulWidget {
  const _Arrow({required this.icon, required this.onTap});

  final IconData icon;
  final VoidCallback onTap;

  @override
  State<_Arrow> createState() => _ArrowState();
}

class _ArrowState extends State<_Arrow> {
  bool _hover = false;

  @override
  Widget build(BuildContext context) {
    return MouseRegion(
      cursor: SystemMouseCursors.click,
      onEnter: (_) => setState(() => _hover = true),
      onExit: (_) => setState(() => _hover = false),
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTap: widget.onTap,
        child: AnimatedContainer(
          duration: AppDuration.micro,
          width: 40,
          height: 40,
          decoration: BoxDecoration(
            color: _hover ? const Color(0xCC000000) : const Color(0x66000000),
            shape: BoxShape.circle,
            border: Border.all(color: const Color(0x4DFFFFFF)),
          ),
          child: Icon(widget.icon, size: 15, color: Colors.white),
        ),
      ),
    );
  }
}

/// Numbered pager drawn over the artwork.
class _Pager extends StatelessWidget {
  const _Pager({required this.count, required this.index, required this.onTap});

  final int count;
  final int index;
  final ValueChanged<int> onTap;

  @override
  Widget build(BuildContext context) {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 7),
      color: const Color(0x73000000),
      child: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          Text(
            '${index + 1}'.padLeft(2, '0'),
            style: Film.mono(
              11,
              color: Colors.white,
              weight: FontWeight.w700,
              letterSpacing: 1.2,
            ),
          ),
          const SizedBox(width: 6),
          Text(
            '/ ${count.toString().padLeft(2, '0')}',
            style: Film.mono(9, color: const Color(0x99FFFFFF)),
          ),
          const SizedBox(width: 12),
          for (var i = 0; i < count; i++) ...[
            if (i > 0) const SizedBox(width: 5),
            GestureDetector(
              behavior: HitTestBehavior.opaque,
              onTap: () => onTap(i),
              child: MouseRegion(
                cursor: SystemMouseCursors.click,
                child: AnimatedContainer(
                  duration: AppDuration.micro,
                  width: i == index ? 20 : 8,
                  height: 2,
                  color: i == index ? Colors.white : const Color(0x66FFFFFF),
                ),
              ),
            ),
          ],
        ],
      ),
    );
  }
}

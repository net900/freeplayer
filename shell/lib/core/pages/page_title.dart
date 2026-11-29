import 'package:flutter/foundation.dart';
import 'package:flutter/widgets.dart';

/// The cover/seed a page wants the shell to use as its ambient light.
@immutable
class PageAmbience {
  const PageAmbience({this.cover = '', this.seed = ''});

  final String cover;
  final String seed;

  bool get isEmpty => cover.isEmpty && seed.isEmpty;

  @override
  bool operator ==(Object other) =>
      other is PageAmbience && other.cover == cover && other.seed == seed;

  @override
  int get hashCode => Object.hash(cover, seed);
}

/// Publishes the current page title to the window chrome. Pages report their
/// title through [PageTitleBinding]; the top bar shows the newest one.
class PageTitleController {
  final ValueNotifier<String> _title = ValueNotifier<String>('');
  final ValueNotifier<bool> _hideTitle = ValueNotifier<bool>(false);
  final List<_TitleNode> _nodes = <_TitleNode>[];

  /// The current page's ambient cover. The shell paints one blurred layer
  /// behind every non-feed page; pages publish it through
  /// [PageAmbienceBinding].
  final ValueNotifier<PageAmbience> ambience =
      ValueNotifier<PageAmbience>(const PageAmbience());
  final List<_AmbienceNode> _ambienceNodes = <_AmbienceNode>[];

  /// The last page that had real artwork. Pages without a cover (search,
  /// settings) inherit it instead of falling back to a flat black wash, so
  /// the blurred picture keeps running behind the floating navigation.
  PageAmbience _lastAmbience = const PageAmbience();

  /// True while the page behind the title bar is the immersive home feed:
  /// the window chrome turns transparent and the content runs underneath it.
  final ValueNotifier<bool> overMedia = ValueNotifier<bool>(false);

  /// True while the full-window player is on screen. The player is pushed on
  /// the root navigator, so the home feed underneath cannot speak for what the
  /// chrome is floating over.
  final ValueNotifier<bool> overVideo = ValueNotifier<bool>(false);

  /// Whether the window chrome should be visible over the full-window player.
  /// The player drops its controls on mouse exit / idle; the title bar follows
  /// so the top edge disappears together with the title and controls.
  final ValueNotifier<bool> videoChrome = ValueNotifier<bool>(true);

  /// Bumped when the pointer enters the window title bar while a player is
  /// open. The player answers by showing its overlays, so the bar does not
  /// vanish under the pointer that is trying to use it.
  final ValueNotifier<int> videoChromeWake = ValueNotifier<int>(0);

  void wakeVideoChrome() => videoChromeWake.value++;

  ValueListenable<String> get listenable => _title;
  ValueListenable<bool> get hideTitle => _hideTitle;
  String get value => _title.value;

  _TitleNode push(String title, {bool hide = false}) {
    final node = _TitleNode(title, hide);
    _nodes.add(node);
    _title.value = title;
    _hideTitle.value = hide;
    return node;
  }

  void update(_TitleNode node, String title) {
    node.title = title;
    if (_nodes.isNotEmpty && identical(_nodes.last, node)) {
      _title.value = title;
    }
  }

  void release(_TitleNode node) {
    if (!_nodes.remove(node)) return;
    _title.value = _nodes.isEmpty ? '' : _nodes.last.title;
    _hideTitle.value = _nodes.isEmpty ? false : _nodes.last.hide;
  }

  _AmbienceNode pushAmbience(PageAmbience value) {
    final node = _AmbienceNode(value);
    _ambienceNodes.add(node);
    if (!value.isEmpty) _lastAmbience = value;
    ambience.value = value;
    return node;
  }

  void updateAmbience(_AmbienceNode node, PageAmbience value) {
    node.value = value;
    if (!value.isEmpty) _lastAmbience = value;
    if (_ambienceNodes.isNotEmpty && identical(_ambienceNodes.last, node)) {
      ambience.value = value;
    }
  }

  void releaseAmbience(_AmbienceNode node) {
    if (!_ambienceNodes.remove(node)) return;
    ambience.value =
        _ambienceNodes.isEmpty ? _lastAmbience : _ambienceNodes.last.value;
  }
}

class _AmbienceNode {
  _AmbienceNode(this.value);

  PageAmbience value;
}

class _TitleNode {
  _TitleNode(this.title, this.hide);

  String title;
  final bool hide;
}

class PageTitleScope extends InheritedWidget {
  const PageTitleScope({
    super.key,
    required this.controller,
    required super.child,
  });

  final PageTitleController controller;

  static PageTitleController? maybeOf(BuildContext context) =>
      context.dependOnInheritedWidgetOfExactType<PageTitleScope>()?.controller;

  static PageTitleController of(BuildContext context) {
    final controller = maybeOf(context);
    assert(controller != null, 'PageTitleScope is missing above this widget');
    return controller!;
  }

  @override
  bool updateShouldNotify(PageTitleScope oldWidget) =>
      controller != oldWidget.controller;
}

/// Reports [title] while mounted and restores the previous title on dispose.
class PageTitleBinding extends StatefulWidget {
  const PageTitleBinding({
    super.key,
    required this.title,
    required this.child,
    this.hideInChrome = false,
    this.overVideo = false,
    this.chromeVisible = true,
  });

  final String title;
  final Widget child;

  /// Detail pages show the title in the page body; the chrome repeats nothing.
  final bool hideInChrome;

  /// Full-window video: the chrome keeps its dark set whatever the page below.
  final bool overVideo;

  /// Full-window video only: mirror the player's overlay visibility. When the
  /// player hides its controls, the window title bar hides with them.
  final bool chromeVisible;

  @override
  State<PageTitleBinding> createState() => _PageTitleBindingState();
}

class _PageTitleBindingState extends State<PageTitleBinding> {
  PageTitleController? _controller;
  _TitleNode? _node;
  bool _attachScheduled = false;
  bool _overVideoApplied = false;

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    final controller = PageTitleScope.maybeOf(context);
    if (identical(controller, _controller)) return;
    _detach();
    _controller = controller;
    _scheduleAttach();
  }

  @override
  void didUpdateWidget(PageTitleBinding oldWidget) {
    super.didUpdateWidget(oldWidget);
    final controller = _controller;
    if (widget.overVideo &&
        controller != null &&
        oldWidget.chromeVisible != widget.chromeVisible) {
      // The player rebuilds inside the app builder that listens to this
      // notifier; update after the frame so we never mark an ancestor dirty
      // during its own build.
      final visible = widget.chromeVisible;
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted) controller.videoChrome.value = visible;
      });
    }
    if (oldWidget.title == widget.title) return;
    final node = _node;
    if (controller == null || node == null) return;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted && identical(node, _node)) {
        controller.update(node, widget.title);
      }
    });
  }

  void _scheduleAttach() {
    final controller = _controller;
    if (controller == null || _attachScheduled || _node != null) return;
    _attachScheduled = true;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      _attachScheduled = false;
      if (!mounted || !identical(controller, _controller) || _node != null) {
        return;
      }
      _node = controller.push(widget.title, hide: widget.hideInChrome);
      if (widget.overVideo) {
        _overVideoApplied = true;
        controller.overVideo.value = true;
        controller.videoChrome.value = widget.chromeVisible;
      }
    });
  }

  void _detach() {
    final controller = _controller;
    final node = _node;
    final overVideo = _overVideoApplied;
    _node = null;
    _overVideoApplied = false;
    if (controller == null || node == null) return;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      controller.release(node);
      if (overVideo) {
        controller.overVideo.value = false;
        controller.videoChrome.value = true;
      }
    });
  }

  @override
  void dispose() {
    _detach();
    _controller = null;
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => widget.child;
}

/// Publishes a page's ambient cover to the shell. A page with no cover (a
/// settings page, the local library) simply leaves the default accent wash.
class PageAmbienceBinding extends StatefulWidget {
  const PageAmbienceBinding({
    super.key,
    required this.cover,
    this.seed = '',
    required this.child,
  });

  final String cover;
  final String seed;
  final Widget child;

  @override
  State<PageAmbienceBinding> createState() => _PageAmbienceBindingState();
}

class _PageAmbienceBindingState extends State<PageAmbienceBinding> {
  PageTitleController? _controller;
  _AmbienceNode? _node;
  bool _attachScheduled = false;

  PageAmbience get _value =>
      PageAmbience(cover: widget.cover, seed: widget.seed);

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    final controller = PageTitleScope.maybeOf(context);
    if (identical(controller, _controller)) return;
    _detach();
    _controller = controller;
    _scheduleAttach();
  }

  @override
  void didUpdateWidget(PageAmbienceBinding oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.cover == widget.cover && oldWidget.seed == widget.seed) {
      return;
    }
    final controller = _controller;
    final node = _node;
    if (controller == null) return;
    if (_value.isEmpty) {
      _detach();
      _scheduleAttach();
      return;
    }
    if (node == null) {
      _scheduleAttach();
      return;
    }
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted && identical(node, _node)) {
        controller.updateAmbience(node, _value);
      }
    });
  }

  void _scheduleAttach() {
    final controller = _controller;
    if (controller == null || _attachScheduled || _node != null) return;
    if (_value.isEmpty) return;
    _attachScheduled = true;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      _attachScheduled = false;
      if (!mounted || !identical(controller, _controller) || _node != null) {
        return;
      }
      _node = controller.pushAmbience(_value);
    });
  }

  void _detach() {
    final controller = _controller;
    final node = _node;
    _node = null;
    if (controller == null || node == null) return;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      controller.releaseAmbience(node);
    });
  }

  @override
  void dispose() {
    _detach();
    _controller = null;
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => widget.child;
}

import 'package:flutter/material.dart';
import 'package:flutter/rendering.dart';

import 'agent_probe.dart';

/// One addressable thing on screen. `id` is the stable [AgentKey] when the
/// widget was wrapped in [AgentTarget]; `key`/`semanticId` are fallbacks the
/// selector understands when a page has not been annotated yet.
class AgentElement {
  AgentElement({
    required this.id,
    required this.role,
    required this.label,
    required this.text,
    required this.key,
    required this.semanticId,
    required this.rect,
    required this.enabled,
    required this.wrapped,
    required this.pageType,
    this.scrollAxis = '',
    this.scrollOffset,
    this.scrollExtent,
  });

  final String id;
  final String role;
  final String label;
  final String text;
  final String key;
  final String semanticId;
  final Rect rect;
  final bool enabled;

  /// True when the element came from an explicit [AgentTarget].
  final bool wrapped;

  final String pageType;
  final String scrollAxis;
  final double? scrollOffset;
  final double? scrollExtent;

  String get display => label.isNotEmpty ? label : text;

  bool get unnamed =>
      !wrapped &&
      semanticId.isEmpty &&
      key.isEmpty &&
      label.isEmpty &&
      text.isEmpty &&
      role != 'scroll';

  Map<String, Object?> toJson({bool full = false}) => {
        if (id.isNotEmpty) 'id': id,
        if (key.isNotEmpty) 'key': key,
        if (semanticId.isNotEmpty) 'sem': semanticId,
        'role': role,
        if (label.isNotEmpty) 'label': _clip(label),
        if (text.isNotEmpty && text != label) 'text': _clip(text),
        'rect': [
          _round(rect.left),
          _round(rect.top),
          _round(rect.width),
          _round(rect.height),
        ],
        'enabled': enabled,
        if (wrapped) 'agent': true,
        if (pageType.isNotEmpty) 'page': pageType,
        if (scrollAxis.isNotEmpty) 'scroll': scrollAxis,
        if (scrollOffset != null) 'offset': _round(scrollOffset!),
        if (scrollExtent != null) 'extent': _round(scrollExtent!),
        if (full && unnamed) 'unnamed': true,
      };

  static String _clip(String value) {
    final flat = value.replaceAll(RegExp(r'\s+'), ' ').trim();
    return flat.length <= 120 ? flat : '${flat.substring(0, 117)}...';
  }

  static double _round(double value) => double.parse(value.toStringAsFixed(1));
}

/// Result of one tree walk.
class AgentTreeSnapshot {
  const AgentTreeSnapshot({
    required this.elements,
    required this.unlabeled,
    required this.pageType,
    required this.title,
    required this.visited,
    required this.viewSize,
  });

  final List<AgentElement> elements;
  final List<AgentElement> unlabeled;
  final String pageType;
  final String title;
  final int visited;
  final Size viewSize;

  Map<String, Object?> toJson({bool full = false, int max = 400}) {
    final limited = elements.length > max ? elements.sublist(0, max) : elements;
    return {
      'page': pageType,
      'title': title,
      'view': [_round(viewSize.width), _round(viewSize.height)],
      'visited': visited,
      'count': elements.length,
      'truncated': elements.length > max,
      'elements': [for (final element in limited) element.toJson(full: full)],
      'unlabeled': [for (final element in unlabeled.take(40)) element.toJson()],
    };
  }

  static double _round(double value) => double.parse(value.toStringAsFixed(1));
}

/// Walks the live element tree on demand. It deliberately does not enable the
/// semantics owner: reading `Semantics` widget properties directly costs no
/// per-frame work, unlike publishing the semantics tree.
class AgentTree {
  AgentTree._();

  static AgentTreeSnapshot capture({String title = ''}) {
    final views = WidgetsBinding.instance.platformDispatcher.views;
    final view = views.isEmpty ? null : views.first;
    final viewSize = view == null
        ? const Size(1280, 800)
        : view.physicalSize / view.devicePixelRatio;
    final root = WidgetsBinding.instance.rootElement;
    if (root == null) {
      return AgentTreeSnapshot(
        elements: const [],
        unlabeled: const [],
        pageType: '',
        title: title,
        visited: 0,
        viewSize: viewSize,
      );
    }
    final walk = _Walk(viewSize);
    walk.visit(root, _Context(), '');
    return AgentTreeSnapshot(
      elements: walk.elements,
      unlabeled: walk.unlabeled,
      pageType: walk.pageType,
      title: title,
      visited: walk.visited,
      viewSize: viewSize,
    );
  }

  /// Finds the agent target under [point] without walking the whole tree for
  /// labels and rects. The flight recorder calls this after every real tap; a
  /// full capture there cost up to a second on a busy page.
  static AgentElement? at(Offset point, {List<AgentElement>? elements}) {
    if (elements != null) {
      AgentElement? best;
      var bestArea = double.infinity;
      for (final element in elements) {
        if (!element.rect.contains(point)) continue;
        final area = element.rect.width * element.rect.height;
        if (area < bestArea) {
          bestArea = area;
          best = element;
        }
      }
      return best;
    }
    final root = WidgetsBinding.instance.rootElement;
    final view = WidgetsBinding.instance.platformDispatcher.implicitView;
    if (root == null || view == null) return null;

    // Cheap map first: no text collection, no union rects.
    final byRender = <RenderObject, Element>{};
    void index(Element element) {
      final object = element.renderObject;
      if (object != null) byRender[object] = element;
      element.visitChildren(index);
    }

    index(root);
    final hit = HitTestResult();
    WidgetsBinding.instance.hitTestInView(hit, point, view.viewId);
    for (final entry in hit.path) {
      final target = entry.target;
      if (target is! RenderObject) continue;
      var element = byRender[target];
      if (element == null) continue;
      // Climb to the nearest AgentTarget; a tap on the label inside a card
      // still belongs to the card.
      final chain = <Element>[];
      element.visitAncestorElements((ancestor) {
        chain.add(ancestor);
        return true;
      });
      chain.insert(0, element);
      for (final candidate in chain) {
        final id = AgentKey.idOf(candidate.widget.key);
        if (id == null) continue;
        final box = candidate.renderObject;
        final rect = box is RenderBox && box.attached && box.hasSize
            ? box.localToGlobal(Offset.zero) & box.size
            : Rect.zero;
        return AgentElement(
          id: id,
          role: 'target',
          label: '',
          text: '',
          key: candidate.widget.key?.toString() ?? '',
          semanticId: '',
          rect: rect,
          enabled: true,
          wrapped: true,
          pageType: AgentPageScope.current?.type ?? '',
        );
      }
    }
    return null;
  }

  /// First element in the current tree matching [test]. Input helpers use it
  /// to find an EditableText or a Scrollable without relying on keys.
  static Element? findElement(bool Function(Element element) test) {
    final root = WidgetsBinding.instance.rootElement;
    if (root == null) return null;
    Element? found;
    void visit(Element element) {
      if (found != null) return;
      if (test(element)) {
        found = element;
        return;
      }
      element.visitChildren(visit);
    }

    visit(root);
    return found;
  }

  static List<Element> findElements(bool Function(Element element) test) {
    final root = WidgetsBinding.instance.rootElement;
    if (root == null) return const [];
    final found = <Element>[];
    void visit(Element element) {
      if (test(element)) found.add(element);
      element.visitChildren(visit);
    }

    visit(root);
    return found;
  }
}

class _Context {
  String pageType = '';
  String sourceId = '';
  String itemId = '';
  final List<SemanticsProperties> semantics = <SemanticsProperties>[];
  final List<_Target> targets = <_Target>[];

  SemanticsProperties? get nearestSemantics =>
      semantics.isEmpty ? null : semantics.last;
}

class _Target {
  _Target(this.id, this.label, this.rect, this.pageType);

  final String id;
  String label;
  Rect rect;
  final String pageType;
  String text = '';
  String role = 'target';
  bool enabled = true;
  bool handler = false;
  String semanticId = '';
  String key = '';
  String scrollAxis = '';
  double? scrollOffset;
  double? scrollExtent;

  AgentElement finalize() {
    return AgentElement(
      id: id,
      role: role,
      label: label.isNotEmpty ? label : text,
      text: text,
      key: key,
      semanticId: semanticId,
      rect: rect,
      enabled: enabled,
      wrapped: true,
      pageType: pageType,
      scrollAxis: scrollAxis,
      scrollOffset: scrollOffset,
      scrollExtent: scrollExtent,
    );
  }
}

class _Interactive {
  const _Interactive(this.role, {this.enabled = true, this.handler = true});

  final String role;
  final bool enabled;
  final bool handler;
}

class _Walk {
  _Walk(this.viewSize);

  final Size viewSize;
  final List<AgentElement> elements = <AgentElement>[];
  final List<AgentElement> unlabeled = <AgentElement>[];
  String pageType = '';
  int visited = 0;

  void visit(Element element, _Context context, String path) {
    visited++;
    final widget = element.widget;

    // Pages announce themselves with AgentPageScope. It wraps the whole page
    // subtree, so one assignment is enough for everything below it.
    if (widget is AgentPageScope) {
      context.pageType = widget.type;
      context.sourceId = widget.sourceId;
      context.itemId = widget.itemId;
      pageType = widget.type;
    }

    if (widget is Offstage && widget.offstage) return;
    if (widget is IndexedStack) {
      // Only the selected child is painted and hit-testable. Visiting the
      // hidden ones produced duplicate rows from every tab in the library.
      final children = <Element>[];
      element.visitChildren(children.add);
      final index = widget.index ?? 0;
      if (index >= 0 && index < children.length) {
        visit(children[index], context, '$path/ix$index');
      }
      return;
    }

    final semantics = widget is Semantics ? widget.properties : null;
    if (semantics != null) context.semantics.add(semantics);
    final targetId = AgentKey.idOf(widget.key);
    _Target? createdTarget;
    if (widget is AgentTarget) {
      final rect = _unionRect(element);
      if (rect != null && _visible(rect)) {
        createdTarget = _Target(
          widget.id,
          widget.label,
          rect,
          context.pageType,
        );
        createdTarget.key = widget.key?.toString() ?? '';
        context.targets.add(createdTarget);
      }
    } else if (targetId != null &&
        (context.targets.isEmpty || context.targets.last.id != targetId)) {
      // Bare AgentKey on an existing widget: treat it as an implicit target.
      final rect = _unionRect(element);
      if (rect != null && _visible(rect)) {
        createdTarget = _Target(targetId, '', rect, context.pageType);
        createdTarget.key = widget.key?.toString() ?? '';
        context.targets.add(createdTarget);
      }
    }

    final interactive = _interactiveOf(widget);
    if (interactive != null) {
      final target = context.targets.isEmpty ? null : context.targets.last;
      if (target != null) {
        target.handler = target.handler || interactive.handler;
        target.enabled = target.enabled && interactive.enabled;
        if (target.role == 'target') target.role = interactive.role;
        if (widget is Scrollable) _applyScroll(element, target);
        final text = _collectText(element);
        if (text.isNotEmpty) target.text = text;
        final nearest = context.nearestSemantics;
        if (nearest != null) {
          final semanticLabel = nearest.label ?? '';
          if (target.label.isEmpty && semanticLabel.isNotEmpty) {
            target.label = semanticLabel;
          }
          if (target.semanticId.isEmpty) {
            target.semanticId = nearest.identifier ?? '';
          }
        }
      } else {
        final rect = _unionRect(element);
        if (rect != null && _visible(rect)) {
          // InkWell wraps its own GestureDetector, so both appear with the
          // same rectangle. Keep the outer control; the inner gesture adds no
          // addressable behaviour.
          final coversViewport = rect.width >= viewSize.width * 0.95 &&
              rect.height >= viewSize.height * 0.95;
          final noisySurface = coversViewport &&
              (interactive.role == 'gesture' || interactive.role == 'switch');
          final duplicate = elements.any((existing) =>
              (existing.rect.center - rect.center).distance < 2 &&
              (existing.role == interactive.role ||
                  interactive.role == 'gesture'));
          if (!duplicate && !noisySurface) {
            final semanticsNow = context.nearestSemantics;
            final text = _collectText(element);
            final label = _labelFor(widget, semanticsNow, text);
            final scroll = _scrollOf(element);
            final entry = AgentElement(
              id: _autoId(interactive.role, path),
              role: interactive.role,
              label: label,
              text: text,
              key: _keyString(widget.key),
              semanticId: semanticsNow?.identifier ?? '',
              rect: rect,
              enabled: interactive.enabled,
              wrapped: false,
              pageType: context.pageType,
              scrollAxis: scroll?.axis ?? '',
              scrollOffset: scroll?.offset,
              scrollExtent: scroll?.extent,
            );
            elements.add(entry);
            if (entry.unnamed && interactive.handler) unlabeled.add(entry);
          }
        }
      }
    } else if (widget is Text || widget is RichText || widget is EditableText) {
      final target = context.targets.isEmpty ? null : context.targets.last;
      if (target != null) {
        final text = _collectText(element);
        if (text.isNotEmpty) target.text = text;
      }
    }

    var childIndex = 0;
    element.visitChildren((child) {
      visit(child, context, '$path/$childIndex');
      childIndex++;
    });
    if (createdTarget != null) {
      context.targets.removeLast();
      final elementJson = createdTarget.finalize();
      elements.add(elementJson);
      if (createdTarget.handler &&
          createdTarget.semanticId.isEmpty &&
          createdTarget.key.isEmpty) {
        // An explicit target is never "unlabeled" for the agent, even when it
        // has no text: its id is the contract.
      }
    }
    if (semantics != null) context.semantics.removeLast();
  }

  void _applyScroll(Element element, _Target target) {
    final scroll = _scrollOf(element);
    if (scroll == null) return;
    target.scrollAxis = scroll.axis;
    target.scrollOffset = scroll.offset;
    target.scrollExtent = scroll.extent;
  }

  _ScrollInfo? _scrollOf(Element element) {
    if (element is! StatefulElement) return null;
    final state = element.state;
    if (state is! ScrollableState) return null;
    try {
      final position = state.position;
      final axis = state.widget.axisDirection == AxisDirection.left ||
              state.widget.axisDirection == AxisDirection.right
          ? 'horizontal'
          : 'vertical';
      return _ScrollInfo(
        axis,
        position.pixels,
        position.maxScrollExtent,
      );
    } on Object {
      return null;
    }
  }

  String _labelFor(Widget widget, SemanticsProperties? semantics, String text) {
    final tooltip = widget is Tooltip ? widget.message : null;
    final semanticLabel = semantics?.label ?? '';
    if (semanticLabel.isNotEmpty) return semanticLabel;
    if (tooltip != null && tooltip.isNotEmpty) return tooltip;
    return text;
  }

  /// Structural id for a control nobody annotated. It is derived from the
  /// widget's position in the tree, so it stays selectable for the life of a
  /// layout without any registration. A real AgentTarget still wins.
  String _autoId(String role, String path) {
    if (path.isEmpty) return 'auto:$role@root';
    var hash = 2166136261;
    for (final unit in path.codeUnits) {
      hash ^= unit;
      hash = (hash * 16777619) & 0xFFFFFFFF;
    }
    return 'auto:$role@${hash.toRadixString(36)}';
  }

  String _keyString(Key? key) {    if (key is AgentKey) return 'agent:${key.value.substring(6)}';
    if (key is ValueKey<String>) return key.value;
    if (key == null) return '';
    final raw = key.toString();
    if (raw.startsWith('[') && raw.endsWith(']')) {
      return raw.substring(1, raw.length - 1);
    }
    return raw;
  }

  Rect? _unionRect(Element element) {
    final object = element.renderObject;
    if (object is RenderBox && object.attached && object.hasSize) {
      final topLeft = object.localToGlobal(Offset.zero);
      final rect = topLeft & object.size;
      if (rect.width > 0.5 && rect.height > 0.5) return rect;
    }
    Rect? union;
    element.visitChildren((child) {
      final rect = _unionRect(child);
      if (rect == null) return;
      union = union == null ? rect : union!.expandToInclude(rect);
    });
    return union;
  }

  bool _visible(Rect rect) {
    final screen = Offset.zero & viewSize;
    if (!rect.overlaps(screen)) return false;
    // A control scrolled under the status bar still counts; fully offscreen
    // rows do not.
    return rect.intersect(screen).width > 1 && rect.intersect(screen).height > 1;
  }

  String _collectText(Element element, [int depth = 0]) {
    if (depth > 8) return '';
    final widget = element.widget;
    if (widget is Text) return widget.data ?? '';
    if (widget is RichText) return widget.text.toPlainText();
    if (widget is EditableText) return widget.controller.text;
    if (widget is AgentTarget) return '';
    final parts = <String>[];
    element.visitChildren((child) {
      final text = _collectText(child, depth + 1);
      if (text.isNotEmpty) parts.add(text);
    });
    final joined = parts.join(' ').trim();
    return joined.length > 160 ? joined.substring(0, 160) : joined;
  }

  _Interactive? _interactiveOf(Widget widget) {
    // Semantic flags cover custom controls that do not expose a standard
    // Flutter button type. This is the main "new feature, no changes needed"
    // path: if the widget tells accessibility it is a button/text field/
    // slider, the agent can drive it.
    if (widget is Semantics) {
      final properties = widget.properties;
      if (properties.textField == true) {
        return _Interactive('textField', enabled: properties.enabled ?? true);
      }
      if (properties.slider == true) {
        return _Interactive('slider', enabled: properties.enabled ?? true);
      }
      if (properties.button == true) {
        return _Interactive('button', enabled: properties.enabled ?? true);
      }
      if (properties.toggled != null || properties.checked != null) {
        return _Interactive('toggle', enabled: properties.enabled ?? true);
      }
      if (properties.onTap != null || properties.onLongPress != null) {
        return const _Interactive('button');
      }
    }
    if (widget is IconButton) {
      return _Interactive('button', enabled: widget.onPressed != null);
    }
    if (widget is FloatingActionButton) {
      return _Interactive('button', enabled: widget.onPressed != null);
    }
    if (widget is ButtonStyleButton) {
      return _Interactive('button', enabled: widget.onPressed != null);
    }
    if (widget is MaterialButton) {
      return _Interactive('button', enabled: widget.onPressed != null);
    }
    if (widget is TextField) {
      return _Interactive('textField', enabled: widget.enabled ?? true);
    }
    if (widget is EditableText) {
      return _Interactive('textField', enabled: widget.readOnly == false);
    }
    if (widget is Slider) {
      return _Interactive('slider', enabled: widget.onChanged != null);
    }
    if (widget is Switch) {
      return _Interactive('switch', enabled: widget.onChanged != null);
    }
    if (widget is Checkbox) {
      return _Interactive('checkbox', enabled: widget.onChanged != null);
    }
    if (widget is Radio<Object?>) {
      return _Interactive('radio', enabled: widget.onChanged != null);
    }
    if (widget is PopupMenuButton<Object?>) {
      return const _Interactive('button');
    }
    if (widget is ListTile) {
      return _Interactive(
        'tile',
        enabled: widget.enabled && widget.onTap != null,
      );
    }
    if (widget is InkResponse) {
      return _Interactive('button', enabled: widget.onTap != null);
    }
    if (widget is GestureDetector) {
      final handler = widget.onTap != null ||
          widget.onDoubleTap != null ||
          widget.onLongPress != null ||
          widget.onPanStart != null ||
          widget.onScaleStart != null;
      if (!handler) return null;
      return const _Interactive('gesture');
    }
    if (widget is RawGestureDetector) {
      // Custom gesture layers (the short-drama feed uses one) are still
      // addressable; the agent can swipe or tap their rectangle.
      return const _Interactive('gesture');
    }
    if (widget is Scrollable) {
      return const _Interactive('scroll', handler: false);
    }
    // Last resort: class-name hints. Project-specific widgets (ConsoleKey,
    // _NavTile, FilmPrimaryButton, _FilterButton, …) are still discoverable
    // when they do not use one of the standard gesture widgets directly.
    final name = widget.runtimeType.toString().toLowerCase();
    if (name.endsWith('slider')) {
      return const _Interactive('slider');
    }
    if (name.contains('textfield') || name.contains('inputfield')) {
      return const _Interactive('textField');
    }
    if (name.endsWith('button') ||
        name.endsWith('key') ||
        name.endsWith('tile') ||
        name.endsWith('tab') ||
        name.endsWith('clickable')) {
      return const _Interactive('button');
    }
    return null;
  }
}

class _ScrollInfo {
  const _ScrollInfo(this.axis, this.offset, this.extent);

  final String axis;
  final double offset;
  final double extent;
}

import 'dart:ui';

import 'agent_tree.dart';

enum AgentSelectorKind { auto, id, key, text, semantic, role, point }

/// How an agent names a control. The order is deliberate: an explicit
/// [AgentKey] beats a widget key, which beats semantics and visible text.
/// Coordinates are the last resort and are recorded as such in the report.
class AgentSelector {
  const AgentSelector(
    this.kind,
    this.value, {
    this.index = 0,
    this.point,
  });

  final AgentSelectorKind kind;
  final String value;
  final int index;
  final Offset? point;

  /// Accepts a plain string (`detail.play`, `text:登录`, `#player.pause`,
  /// `@120,340`) or the structured form used by MCP callers:
  /// `{"id": "..."}` / `{"text": "..."}` / `{"x": 10, "y": 20}`.
  static AgentSelector parse(Object? raw) {
    if (raw == null) {
      return const AgentSelector(AgentSelectorKind.auto, '');
    }
    if (raw is Map) {
      if (raw['id'] != null) {
        return AgentSelector(AgentSelectorKind.id, raw['id'].toString());
      }
      if (raw['key'] != null) {
        return AgentSelector(AgentSelectorKind.key, raw['key'].toString());
      }
      if (raw['text'] != null) {
        return AgentSelector(AgentSelectorKind.text, raw['text'].toString());
      }
      if (raw['sem'] != null || raw['semantic'] != null) {
        return AgentSelector(
          AgentSelectorKind.semantic,
          (raw['sem'] ?? raw['semantic']).toString(),
        );
      }
      if (raw['role'] != null) {
        return AgentSelector(
          AgentSelectorKind.role,
          raw['role'].toString(),
          index: _int(raw['index']),
        );
      }
      final x = raw['x'];
      final y = raw['y'];
      if (x is num && y is num) {
        return AgentSelector(
          AgentSelectorKind.point,
          '',
          point: Offset(x.toDouble(), y.toDouble()),
        );
      }
      return const AgentSelector(AgentSelectorKind.auto, '');
    }
    final text = raw.toString().trim();
    if (text.startsWith('#')) {
      return AgentSelector(AgentSelectorKind.id, text.substring(1));
    }
    if (text.startsWith('id:')) {
      return AgentSelector(AgentSelectorKind.id, text.substring(3));
    }
    if (text.startsWith('key:')) {
      return AgentSelector(AgentSelectorKind.key, text.substring(4));
    }
    if (text.startsWith('text:')) {
      return AgentSelector(AgentSelectorKind.text, _unquote(text.substring(5)));
    }
    if (text.startsWith('t:')) {
      return AgentSelector(AgentSelectorKind.text, _unquote(text.substring(2)));
    }
    if (text.startsWith('sem:')) {
      return AgentSelector(AgentSelectorKind.semantic, _unquote(text.substring(4)));
    }
    if (text.startsWith('role:')) {
      var body = text.substring(5);
      var index = 0;
      final hash = body.lastIndexOf('#');
      final bracket = body.lastIndexOf('[');
      final cut = hash > bracket ? hash : bracket;
      if (cut > 0) {
        index = _int(body.substring(cut + 1).replaceAll(']', ''));
        body = body.substring(0, cut);
      }
      return AgentSelector(AgentSelectorKind.role, body, index: index);
    }
    if (text.startsWith('@')) {
      final point = _point(text.substring(1));
      if (point != null) {
        return AgentSelector(AgentSelectorKind.point, '', point: point);
      }
    }
    final point = _point(text);
    if (point != null) {
      return AgentSelector(AgentSelectorKind.point, '', point: point);
    }
    return AgentSelector(AgentSelectorKind.auto, text);
  }

  Map<String, Object?> toJson() => {
        'kind': kind.name,
        if (value.isNotEmpty) 'value': value,
        if (index != 0) 'index': index,
        if (point != null) 'point': [point!.dx, point!.dy],
      };

  static int _int(Object? raw) {
    if (raw is num) return raw.toInt();
    return int.tryParse(raw?.toString() ?? '') ?? 0;
  }

  static String _unquote(String value) {
    final trimmed = value.trim();
    if (trimmed.length >= 2) {
      final first = trimmed[0];
      final last = trimmed[trimmed.length - 1];
      if ((first == '"' && last == '"') || (first == "'" && last == "'")) {
        return trimmed.substring(1, trimmed.length - 1);
      }
    }
    return trimmed;
  }

  static Offset? _point(String value) {
    final parts = value.split(',');
    if (parts.length != 2) return null;
    final x = double.tryParse(parts[0].trim());
    final y = double.tryParse(parts[1].trim());
    if (x == null || y == null) return null;
    return Offset(x, y);
  }
}

/// What a selector resolved to. [element] is null for raw coordinates.
class AgentResolved {
  const AgentResolved(this.selector, this.element, this.point);

  final AgentSelector selector;
  final AgentElement? element;
  final Offset point;

  Map<String, Object?> toJson() => {
        'selector': selector.toJson(),
        if (element != null) 'target': element!.toJson(),
        'point': [point.dx, point.dy],
      };
}

/// Resolves selectors against the current tree. Resolution happens at call
/// time, never cached: the feed recycles cards and the player replaces its
/// whole subtree, so a stored [AgentElement] would address stale geometry.
class AgentSelectorResolver {
  const AgentSelectorResolver();

  AgentResolved? resolve(AgentSelector selector, List<AgentElement> elements) {
    switch (selector.kind) {
      case AgentSelectorKind.point:
        return AgentResolved(selector, null, selector.point ?? Offset.zero);
      case AgentSelectorKind.id:
        final match = _first(elements, (e) => e.id == selector.value);
        return match == null ? null : _of(selector, match);
      case AgentSelectorKind.key:
        final match = _first(
          elements,
          (e) =>
              e.key == selector.value ||
              e.key.endsWith(selector.value) ||
              'agent:${selector.value}' == e.key,
        );
        return match == null ? null : _of(selector, match);
      case AgentSelectorKind.text:
        final exact = _first(
          elements,
          (e) => _norm(e.label) == _norm(selector.value) ||
              _norm(e.text) == _norm(selector.value),
        );
        if (exact != null) return _of(selector, exact);
        final contains = _first(
          elements,
          (e) => _norm(e.label).contains(_norm(selector.value)) ||
              _norm(e.text).contains(_norm(selector.value)),
        );
        return contains == null ? null : _of(selector, contains);
      case AgentSelectorKind.semantic:
        final exact = _first(
          elements,
          (e) =>
              e.semanticId == selector.value ||
              _norm(e.label) == _norm(selector.value),
        );
        if (exact != null) return _of(selector, exact);
        final contains = _first(
          elements,
          (e) => _norm(e.label).contains(_norm(selector.value)),
        );
        return contains == null ? null : _of(selector, contains);
      case AgentSelectorKind.role:
        final matches = [
          for (final element in elements)
            if (element.role == selector.value) element,
        ];
        if (matches.isEmpty) return null;
        final index = selector.index.clamp(0, matches.length - 1);
        return _of(selector, matches[index]);
      case AgentSelectorKind.auto:
        final byId = _first(elements, (e) => e.id == selector.value);
        if (byId != null) return _of(selector, byId);
        final byKey = _first(
          elements,
          (e) => e.key == selector.value || e.key.endsWith(selector.value),
        );
        if (byKey != null) return _of(selector, byKey);
        final byText = _first(
          elements,
          (e) => _norm(e.label) == _norm(selector.value),
        );
        if (byText != null) return _of(selector, byText);
        final contains = _first(
          elements,
          (e) =>
              _norm(e.label).contains(_norm(selector.value)) ||
              _norm(e.text).contains(_norm(selector.value)),
        );
        return contains == null ? null : _of(selector, contains);
    }
  }

  AgentResolved _of(AgentSelector selector, AgentElement element) =>
      AgentResolved(selector, element, element.rect.center);

  AgentElement? _first(
    List<AgentElement> elements,
    bool Function(AgentElement element) test,
  ) {
    for (final element in elements) {
      if (test(element)) return element;
    }
    return null;
  }

  static String _norm(String value) =>
      value.replaceAll(RegExp(r'\s+'), ' ').trim().toLowerCase();
}

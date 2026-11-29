import 'package:flutter/widgets.dart';

/// Compile-time-ish identity for an interactive control.
///
/// A key rather than a Semantics node: keys cost nothing when the semantics
/// tree is disabled, while `Semantics(identifier:)` only exists for the OS
/// accessibility service. The bridge reads this key straight off the element.
class AgentKey extends ValueKey<String> {
  const AgentKey(String id) : super('agent:$id');

  /// The bare id (`detail.play`), or null when [key] is not an [AgentKey].
  static String? idOf(Key? key) {
    if (key is AgentKey) return key.value.substring(6);
    return null;
  }
}

/// Wraps a control so the agent bridge can address it by a stable name.
///
/// Convention: `<page>.<area>.<name>`, e.g. `detail.play`, `player.seek`,
/// `library.tab.favorites`. The wrapper is a KeyedSubtree, so it adds no
/// layout, paint or gesture behaviour.
class AgentTarget extends StatelessWidget {
  const AgentTarget({
    super.key,
    required this.id,
    required this.child,
    this.label = '',
  });

  final String id;

  /// Optional human label when the control has no text of its own.
  final String label;

  final Widget child;

  @override
  Widget build(BuildContext context) {
    return KeyedSubtree(key: AgentKey(id), child: child);
  }
}

/// Identifies the page currently being built. Pages carry their protocol type
/// and [PageContext] so the bridge can report "detail:itemId" without relying
/// on route names (most routes used to be anonymous).
///
/// The widget is stateful only so the bridge has a reliable "current page"
/// pointer. The page content still finds it through a plain InheritedWidget.
class AgentPageScope extends StatefulWidget {
  const AgentPageScope({
    super.key,
    required this.type,
    this.sourceId = '',
    this.itemId = '',
    this.params = const {},
    this.label = '',
    required this.child,
  });

  final String type;
  final String sourceId;
  final String itemId;
  final Map<String, String> params;
  final String label;
  final Widget child;

  static final List<AgentPageScope> _stack = <AgentPageScope>[];

  static AgentPageScope? get current =>
      _stack.isEmpty ? null : _stack.last;

  static AgentPageScope? maybeOf(BuildContext context) =>
      context.dependOnInheritedWidgetOfExactType<_AgentPageScopeData>()?.scope;

  static AgentPageScope? readOf(BuildContext context) =>
      context.getInheritedWidgetOfExactType<_AgentPageScopeData>()?.scope;

  @override
  State<AgentPageScope> createState() => _AgentPageScopeState();
}

class _AgentPageScopeData extends InheritedWidget {
  const _AgentPageScopeData({required this.scope, required super.child});

  final AgentPageScope scope;

  @override
  bool updateShouldNotify(_AgentPageScopeData oldWidget) =>
      scope.type != oldWidget.scope.type ||
      scope.sourceId != oldWidget.scope.sourceId ||
      scope.itemId != oldWidget.scope.itemId ||
      scope.params != oldWidget.scope.params;
}

class _AgentPageScopeState extends State<AgentPageScope> {
  @override
  void initState() {
    super.initState();
    AgentPageScope._stack.add(widget);
  }

  @override
  void didUpdateWidget(AgentPageScope oldWidget) {
    super.didUpdateWidget(oldWidget);
    final index = AgentPageScope._stack.indexOf(oldWidget);
    if (index >= 0) {
      AgentPageScope._stack[index] = widget;
    } else {
      AgentPageScope._stack.add(widget);
    }
  }

  @override
  void dispose() {
    AgentPageScope._stack.remove(widget);
    super.dispose();
  }

  @override
  Widget build(BuildContext context) =>
      _AgentPageScopeData(scope: widget, child: widget.child);
}

/// A page-level command surface. The generic element tree can tap anything
/// with a rectangle, but business steps ("open this item", "play episode 3")
/// are both faster and immune to layout changes. Pages register a probe when
/// they want to expose those; pages without one still work through the tree.
abstract class AgentProbe {
  /// Protocol page type (`detail`, `player`, `search`…) or a UI area name.
  String get pageType;

  /// Read-only snapshot merged into `fp_state`.
  Map<String, Object?> describe();

  /// Named commands this probe accepts. `fp_audit` lists them so the agent can
  /// discover capabilities without documentation.
  List<String> get actions => const [];

  /// Runs one command. Throw [AgentProbeError] for a clean, actionable
  /// failure; any other exception is reported with its stack.
  Future<Object?> invoke(String action, Map<String, Object?> args);
}

class AgentProbeError implements Exception {
  const AgentProbeError(this.message, {this.code = 'probe_failed'});

  final String message;
  final String code;

  @override
  String toString() => '$code: $message';
}

/// Stack of mounted probes. The top one is the page the viewer sees.
class AgentProbes {
  AgentProbes._();

  static final List<AgentProbe> _stack = <AgentProbe>[];

  static void push(AgentProbe probe) {
    _stack.remove(probe);
    _stack.add(probe);
  }

  static void remove(AgentProbe probe) {
    _stack.remove(probe);
  }

  static AgentProbe? get current => _stack.isEmpty ? null : _stack.last;

  /// Finds a probe that accepts [action], preferring the visible page. This
  /// is what lets `command settings` work while a library page is on top.
  static AgentProbe? findFor(String action) {
    final top = current;
    if (top != null && top.actions.contains(action)) return top;
    for (final probe in _stack.reversed) {
      if (probe.actions.contains(action)) return probe;
    }
    return null;
  }

  static List<AgentProbe> get all => List<AgentProbe>.unmodifiable(_stack);

  static List<Map<String, Object?>> describeAll() => [
        for (final probe in _stack)
          {
            'page': probe.pageType,
            'actions': probe.actions,
            ...probe.describe(),
          },
      ];

  static Future<Object?> invoke(String action, Map<String, Object?> args) async {
    final probe = findFor(action);
    if (probe == null) {
      throw AgentProbeError(
        '当前页面没有 Probe 支持 "$action"',
        code: 'unknown_action',
      );
    }
    return probe.invoke(action, args);
  }
}

/// Holds a probe for exactly as long as a page state is alive.
mixin AgentProbeHost<T extends StatefulWidget> on State<T> {
  AgentProbe get agentProbe;

  bool _agentProbePushed = false;

  @override
  void initState() {
    super.initState();
    _pushProbe();
  }

  void _pushProbe() {
    if (_agentProbePushed) return;
    _agentProbePushed = true;
    AgentProbes.push(agentProbe);
  }

  @override
  void dispose() {
    AgentProbes.remove(agentProbe);
    super.dispose();
  }
}

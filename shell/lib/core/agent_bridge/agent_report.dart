import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter/foundation.dart';

import '../storage/paths.dart';
import 'agent_events.dart';
import 'agent_metrics.dart';
import 'agent_selector.dart';

/// One action and everything that happened around it. Phases are stamped as
/// the action moves through resolve → pointer → route → first frame → content
/// → quiet, which is what lets a report distinguish "the click was slow" from
/// "the next page painted late".
class AgentStep {
  AgentStep({
    required this.id,
    required this.action,
    this.selector,
    this.auto = false,
    this.options = const {},
    int? startedAt,
  }) : startedAtMs = startedAt ?? DateTime.now().millisecondsSinceEpoch;

  final String id;
  final String action;
  final AgentSelector? selector;

  /// True for steps captured from a real pointer by the flight recorder.
  final bool auto;

  final Map<String, Object?> options;
  final int startedAtMs;

  int? resolvedAtMs;
  int? pointerDoneAtMs;
  int? routeAtMs;
  int? routeSettledAtMs;
  int? firstFrameAtMs;
  int? contentAtMs;
  int? settledAtMs;
  int? endedAtMs;

  AgentResolved? resolved;
  Map<String, Object?>? route;
  Map<String, Object?>? content;
  Map<String, Object?> result = const {};
  Map<String, Object?>? screenshotPaths;
  List<AgentEvent> errors = const [];
  List<AgentEvent> logs = const [];
  List<AgentEvent> routes = const [];
  bool ok = true;
  String? error;
  String? errorCode;
  String verdict = 'unknown';

  void stampResolved() => resolvedAtMs ??= _now();
  void stampPointer() => pointerDoneAtMs ??= _now();
  void stampSettled() => settledAtMs ??= _now();
  void stampEnded() => endedAtMs ??= _now();

  int? _phase(int? from, int? to) {
    if (from == null || to == null) return null;
    return to - from;
  }

  Map<String, Object?> timings() {
    final end = endedAtMs ?? _now();
    return {
      'startedAtMs': startedAtMs,
      'totalMs': end - startedAtMs,
      if (resolvedAtMs != null) 'resolveMs': resolvedAtMs! - startedAtMs,
      if (pointerDoneAtMs != null) 'pointerMs': pointerDoneAtMs! - startedAtMs,
      if (routeAtMs != null) 'routeMs': routeAtMs! - startedAtMs,
      if (firstFrameAtMs != null) 'firstFrameMs': firstFrameAtMs! - startedAtMs,
      if (routeSettledAtMs != null) 'routeSettledMs': routeSettledAtMs! - startedAtMs,
      if (contentAtMs != null) 'contentMs': contentAtMs! - startedAtMs,
      if (settledAtMs != null) 'settleMs': settledAtMs! - startedAtMs,
      'clickToRouteMs': _phase(resolvedAtMs, routeAtMs),
      'clickToFirstFrameMs': _phase(resolvedAtMs, firstFrameAtMs),
      'clickToSettledMs': _phase(resolvedAtMs, settledAtMs),
    };
  }

  AgentFrameStats frames() {
    final end = endedAtMs ?? _now();
    return AgentMetrics.instance.statsBetween(startedAtMs, end);
  }

  Map<String, Object?> toJson() {
    final stats = frames();
    return {
      'id': id,
      'action': action,
      if (auto) 'auto': true,
      if (selector != null) 'selector': selector!.toJson(),
      if (resolved != null) 'target': resolved!.element?.toJson(),
      if (resolved != null && resolved!.element == null)
        'point': [resolved!.point.dx, resolved!.point.dy],
      'timings': timings(),
      'frames': stats.toJson(),
      if (route != null) 'route': route,
      if (content != null) 'content': content,
      'ok': ok,
      if (error != null) 'error': {'message': error, if (errorCode != null) 'code': errorCode},
      if (result.isNotEmpty) 'result': result,
      if (errors.isNotEmpty) 'errors': [for (final e in errors) e.toJson()],
      if (logs.isNotEmpty) 'logs': [for (final e in logs.take(20)) e.toJson()],
      if (screenshotPaths != null) 'screenshots': screenshotPaths,
      'verdict': verdict,
    };
  }

  static int _now() => DateTime.now().millisecondsSinceEpoch;
}

/// Frame recorder facade keeps the step file free of Flutter scheduler
/// imports and lets a future non-UI bridge reuse the same report shape.
class AgentMetrics {
  AgentMetrics._();

  static final AgentMetrics instance = AgentMetrics._();

  final AgentFrameRecorder recorder = AgentFrameRecorder();

  void install() => recorder.install();

  AgentFrameStats statsBetween(int fromMs, int toMs) =>
      recorder.statsBetween(fromMs, toMs);

  List<AgentFrame> framesBetween(int fromMs, int toMs) =>
      recorder.framesBetween(fromMs, toMs);

  double get budgetMs => recorder.budgetMs;
}

/// Persists every step as JSONL plus a small markdown digest under
/// `.agent/runs/<session>/` (or the app data directory when no session dir is
/// configured). Writes are async and never block a frame.
class AgentRunLog {
  AgentRunLog._(this.sessionId, this.dir);

  static AgentRunLog? _current;

  static AgentRunLog? get current => _current;

  final String sessionId;
  final Directory dir;
  final List<Map<String, Object?>> _steps = <Map<String, Object?>>[];

  static Future<AgentRunLog> open() async {
    if (_current != null) return _current!;
    final session = _stamp();
    const configured = String.fromEnvironment('FP_AGENT_SESSION_DIR');
    final root = configured.isNotEmpty
        ? joinPath(configured, 'runs')
        : joinPath(joinPath(appDataDirectory().path, 'agent'), 'runs');
    final dir = Directory(joinPath(root, session));
    try {
      dir.createSync(recursive: true);
    } on Object {
      // A read-only install still gets in-memory reports.
    }
    _current = AgentRunLog._(session, dir);
    return _current!;
  }

  String get stepsPath => joinPath(dir.path, 'steps.jsonl');

  String get reportPath => joinPath(dir.path, 'report.md');

  Directory get screenshotsDir => Directory(joinPath(dir.path, 'screenshots'));

  Future<void> append(Map<String, Object?> step) async {
    _steps.add(step);
    if (_steps.length > 800) _steps.removeAt(0);
    try {
      await File(stepsPath).writeAsString(
        '${jsonEncode(step)}\n',
        mode: FileMode.append,
        flush: false,
      );
    } on Object {
      // Reporting must never break the app.
    }
    unawaited(_writeMarkdown());
  }

  Future<String?> saveScreenshot(
    String stepId,
    Uint8List png, {
    String suffix = 'after',
  }) async {
    try {
      final screenshots = screenshotsDir;
      if (!screenshots.existsSync()) screenshots.createSync(recursive: true);
      final file = File(joinPath(screenshots.path, '$stepId.$suffix.png'));
      await file.writeAsBytes(png, flush: false);
      return file.path;
    } on Object {
      return null;
    }
  }

  Future<void> _writeMarkdown() async {
    final buffer = StringBuffer()
      ..writeln('# FreePlayer agent run $sessionId')
      ..writeln()
      ..writeln('| # | action | target | total | route | first frame | frames | jank | verdict |')
      ..writeln('|---|---|---|---|---|---|---|---|---|');
    for (final step in _steps) {
      final timings = step['timings'] as Map<String, Object?>? ?? const {};
      final frames = step['frames'] as Map<String, Object?>? ?? const {};
      final target = step['target'] as Map<String, Object?>? ?? const {};
      buffer.writeln(
        '| ${step['id']} | ${step['action']} | '
        '${target['id'] ?? target['label'] ?? ''} | '
        '${timings['totalMs']}ms | ${timings['routeMs'] ?? '-'}ms | '
        '${timings['firstFrameMs'] ?? '-'}ms | ${frames['count'] ?? 0} | '
        '${frames['janky'] ?? 0} | ${step['verdict']} |',
      );
    }
    try {
      await File(reportPath).writeAsString(buffer.toString(), flush: false);
    } on Object {
      // Best effort.
    }
  }

  List<Map<String, Object?>> get steps => List.unmodifiable(_steps);

  Map<String, Object?> summary() {
    final totals = <int>[];
    var janky = 0;
    var errors = 0;
    for (final step in _steps) {
      final timings = step['timings'] as Map<String, Object?>? ?? const {};
      final frames = step['frames'] as Map<String, Object?>? ?? const {};
      final total = timings['totalMs'];
      if (total is int) totals.add(total);
      final jank = frames['janky'];
      if (jank is int) janky += jank;
      if (step['ok'] == false) errors++;
    }
    totals.sort();
    return {
      'session': sessionId,
      'dir': dir.path,
      'steps': _steps.length,
      'errors': errors,
      'jankyFrames': janky,
      'totalMs': totals.isEmpty ? 0 : totals.reduce((a, b) => a + b),
      'p95StepMs': totals.isEmpty ? 0 : totals[((totals.length - 1) * 0.95).round()],
      'report': reportPath,
      'stepsFile': stepsPath,
    };
  }

  static String _stamp() {
    final now = DateTime.now();
    String two(int value) => value.toString().padLeft(2, '0');
    return '${now.year}${two(now.month)}${two(now.day)}-'
        '${two(now.hour)}${two(now.minute)}${two(now.second)}';
  }
}

/// Debug print tap. `debugPrint` is throttled by Flutter; the wrapper calls
/// the previous callback so the app keeps its behaviour.
VoidCallback? _restoreDebugPrint;
DebugPrintCallback? _previousDebugPrint;

void installDebugPrintTap(void Function(String message) sink) {
  if (_previousDebugPrint != null) return;
  _previousDebugPrint = debugPrint;
  debugPrint = (String? message, {int? wrapWidth}) {
    if (message != null && message.isNotEmpty) sink(message);
    _previousDebugPrint?.call(message, wrapWidth: wrapWidth);
  };
  _restoreDebugPrint = () {
    final previous = _previousDebugPrint;
    if (previous != null) {
      debugPrint = previous;
      _previousDebugPrint = null;
    }
  };
}

void uninstallDebugPrintTap() {
  _restoreDebugPrint?.call();
  _restoreDebugPrint = null;
}

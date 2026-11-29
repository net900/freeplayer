import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:ui' show ImageByteFormat;

import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/rendering.dart';
import 'package:flutter/scheduler.dart';

import '../../app/app_config.dart';
import '../../app/app_controller.dart';
import '../../app/bootstrap.dart';
import '../logging/app_log.dart';
import '../pages/page_title.dart';
import '../platform/platform.dart';
import '../storage/paths.dart';
import 'agent_events.dart';
import 'agent_metrics.dart';
import 'agent_probe.dart';
import 'agent_report.dart';
import 'agent_selector.dart';
import 'agent_server.dart';
import 'agent_tree.dart';

/// In-app half of the agent bridge. It owns the local HTTP server, the frame
/// recorder and the observable page state. The MCP server in
/// `tool/agent_bridge/mcp_server.dart` is only a thin stdio adapter over this.
class AgentBridge {
  AgentBridge._();

  static final AgentBridge instance = AgentBridge._();

  /// Debug builds open the bridge by default; a release build must opt in with
  /// `--dart-define=FP_AGENT_BRIDGE=true`. Without the define a normal release
  /// has no server, no listeners and no extra frame callback.
  static const bool enabled = bool.fromEnvironment(
    'FP_AGENT_BRIDGE',
    defaultValue: kDebugMode,
  );

  static const int preferredPort = int.fromEnvironment(
    'FP_AGENT_PORT',
    defaultValue: 8765,
  );

  final GlobalKey boundaryKey = GlobalKey(debugLabel: 'agent-bridge-boundary');
  final AgentRouteObserver rootRoutes = AgentRouteObserver('root');
  final AgentRouteObserver contentRoutes = AgentRouteObserver('content');

  final DateTime startedAt = DateTime.now();

  AppServices? _services;
  GlobalKey<NavigatorState>? _navigatorKey;
  PageTitleController? _pageTitle;
  AgentServer? _server;
  AgentRunLog? _run;
  bool _started = false;
  int _synthetic = 0;
  int _autoSeq = 0;
  int? _pointerDownAt;
  Offset? _pointerDownAtPosition;
  bool _recordingAutoStep = false;
  int _lastSyntheticAt = 0;
  Map<String, Object?>? _lastStep;

  AppServices get services {
    final value = _services;
    if (value == null) {
      throw StateError('AgentBridge.start() has not run');
    }
    return value;
  }

  AppController get controller => services.controller;

  BuildContext? get context => _navigatorKey?.currentContext;

  AgentRunLog? get run => _run;

  AgentServer? get server => _server;

  Map<String, Object?>? get lastStep => _lastStep;

  bool get started => _started;

  int get port => _server?.port ?? 0;

  String get token => _server?.token ?? '';

  Future<void> start(AppServices services) async {
    if (!enabled || _started) return;
    _started = true;
    _services = services;
    AgentMetrics.instance.install();
    _installEventTaps();
    AppLog.setDiagnostic(true);
    try {
      _run = await AgentRunLog.open();
    } on Object {
      // The bridge still answers without a report directory.
    }
    _server = AgentServer(this);
    try {
      await _server!.start();
    } on Object catch (error) {
      AgentEvents.instance.error('bridge server failed: $error', error: error);
    }
  }

  /// Called from the app state once a navigator exists. The bridge cannot use
  /// a context from `main()` because MaterialApp builds it.
  void attach({
    required GlobalKey<NavigatorState> navigatorKey,
    required PageTitleController pageTitle,
  }) {
    if (!enabled) return;
    _navigatorKey = navigatorKey;
    _pageTitle = pageTitle;
  }

  /// Root wrapper: one repaint boundary for screenshots and one listener for
  /// the flight recorder. Both are no-ops when the bridge is disabled.
  Widget wrap(Widget child) {
    if (!enabled) return child;
    return RepaintBoundary(
      key: boundaryKey,
      child: Listener(
        behavior: HitTestBehavior.translucent,
        onPointerDown: _onPointerDown,
        onPointerUp: _onPointerUp,
        child: child,
      ),
    );
  }

  /// Marks programmatic input so the flight recorder does not report the
  /// agent's own taps as a second, overlapping step.
  void beginSynthetic() {
    _synthetic++;
    _lastSyntheticAt = DateTime.now().millisecondsSinceEpoch;
  }

  void endSynthetic() {
    if (_synthetic > 0) _synthetic--;
  }

  String get pageTitle => _pageTitle?.value ?? '';

  String pageTypeOf(BuildContext? context) {
    final scope = AgentPageScope.current ??
        (context == null ? null : AgentPageScope.readOf(context));
    if (scope != null && scope.type.isNotEmpty) return scope.type;
    final probe = AgentProbes.current;
    if (probe != null) return probe.pageType;
    return contentRoutes.topName ?? rootRoutes.topName ?? '';
  }

  AgentPageScope? scopeOf(BuildContext? context) =>
      AgentPageScope.current ??
      (context == null ? null : AgentPageScope.readOf(context));

  Map<String, Object?> state() {
    final controller = this.controller;
    final ctx = context;
    final scope = scopeOf(ctx);
    final probe = AgentProbes.current;
    final view = WidgetsBinding.instance.platformDispatcher.views;
    final flutterView = view.isEmpty ? null : view.first;
    final logical = flutterView == null
        ? const Size(0, 0)
        : flutterView.physicalSize / flutterView.devicePixelRatio;
    return {
      'app': {
        'version': appVersion,
        'platform': Platform.operatingSystem,
        'mobileLayout': isMobilePlatform,
        'debug': kDebugMode,
        'profile': kProfileMode,
        'release': kReleaseMode,
        'startedAtMs': startedAt.millisecondsSinceEpoch,
        'uptimeMs': DateTime.now().difference(startedAt).inMilliseconds,
        'bridge': {
          'enabled': enabled,
          'port': port,
          'session': _run?.sessionId ?? '',
          'runDir': _run?.dir.path ?? '',
          'frameBudgetMs': _round(AgentMetrics.instance.budgetMs),
        },
      },
      'page': {
        'type': scope?.type ?? probe?.pageType ?? '',
        'title': pageTitle,
        'sourceId': scope?.sourceId ?? controller.activeSourceId,
        'itemId': scope?.itemId ?? '',
        'params': scope?.params ?? const {},
        'routes': rootRoutes.names,
        'contentRoutes': contentRoutes.names,
        'overVideo': _pageTitle?.overVideo.value ?? false,
        'overMedia': _pageTitle?.overMedia.value ?? false,
      },
      'controller': {
        'initialized': controller.initialized,
        'startupReady': controller.startupReady,
        'startupStatus': controller.startupStatus,
        'firstFrameReady': controller.firstFrameReady,
        'busy': controller.busy,
        'error': controller.error,
        'localMode': controller.localMode,
        'loggedIn': controller.loggedIn,
        'user': controller.account?.userName ?? '',
        'sourceId': controller.activeSourceId,
        'sourceName': controller.activeSourceName,
        'sourceRevision': controller.sourceRevision,
        'preview': controller.isPreview,
        'corePending': controller.corePending,
        'coreStarting': controller.coreStarting,
        'themeMode': controller.settings.themeMode.name,
        'quality': controller.settings.defaultQuality,
        'autoPlayNext': controller.settings.autoPlayNext,
        'preloadAhead': controller.settings.preloadAhead,
        'diagnosticLogging': controller.settings.diagnosticLogging,
      },
      'probes': AgentProbes.describeAll(),
      'window': {
        'width': _round(logical.width),
        'height': _round(logical.height),
        'dpr': flutterView?.devicePixelRatio ?? 1,
      },
      'run': _run?.summary() ?? const {},
    };
  }

  /// Current tree, with the page title included for reports.
  AgentTreeSnapshot tree({String? title}) =>
      AgentTree.capture(title: title ?? pageTitle);

  Future<Uint8List?> screenshot({double scale = 1}) async {
    final renderObject = boundaryKey.currentContext?.findRenderObject();
    if (renderObject is! RenderRepaintBoundary) return null;
    try {
      final image = await renderObject.toImage(pixelRatio: scale);
      final data = await image.toByteData(format: ImageByteFormat.png);
      image.dispose();
      return data?.buffer.asUint8List();
    } on Object catch (error) {
      AgentEvents.instance.error('screenshot failed: $error', error: error);
      return null;
    }
  }

  /// Writes the port file so the MCP server can find a dynamic port.
  Future<void> publishEndpoint(int port, String token) async {
    final payload = <String, Object?>{
      'port': port,
      'token': token,
      'pid': pid,
      'platform': Platform.operatingSystem,
      'version': appVersion,
      'startedAt': startedAt.toIso8601String(),
      'url': 'http://127.0.0.1:$port',
    };
    final text = const JsonEncoder.withIndent('  ').convert(payload);
    Future<void> write(String path) async {
      try {
        final file = File(path);
        final parent = file.parent;
        if (!parent.existsSync()) parent.createSync(recursive: true);
        await file.writeAsString(text, flush: true);
      } on Object {
        // Best effort: the MCP server falls back to the default port.
      }
    }

    await write(joinPath(
      joinPath(appDataDirectory().path, 'agent'),
      'bridge.json',
    ));
    const sessionDir = String.fromEnvironment('FP_AGENT_SESSION_DIR');
    if (sessionDir.isNotEmpty) {
      await write(joinPath(sessionDir, 'bridge.json'));
    }
  }

  /// Finishes a step after its action ran: waits for frames to settle, slices
  /// the event stream and frame buffer by time, then appends the report.
  Future<Map<String, Object?>> finishStep(
    AgentStep step, {
    int settleMs = 2500,
    int waitContentMs = 0,
    int slowMs = 800,
    bool expectRoute = false,
    Future<void> Function()? afterSettle,
  }) async {
    step.stampPointer();
    await SchedulerBinding.instance.endOfFrame;
    step.firstFrameAtMs ??= DateTime.now().millisecondsSinceEpoch;

    if (waitContentMs > 0) {
      final page = pageTypeOf(context);
      // A page that was already loaded (back navigation, cached tab) emits
      // ready before the click. Do not make every revisit wait for an event
      // that already happened.
      final alreadyReady = AgentEvents.instance
          .window(
            step.startedAtMs - 3000,
            step.startedAtMs,
            kinds: {'content'},
          )
          .any((event) =>
              event.data['phase'] == 'ready' &&
              (page.isEmpty || event.pageType == page));
      if (!alreadyReady) {
        // Only pages that actually mount an async loader get the content wait.
        // A search page or player has no `AppAsyncView`, and making every
        // navigation pay the full content timeout hid the route timings.
        final sawLoading = await agentWaitFor(() {
          final events = AgentEvents.instance.window(
            step.startedAtMs,
            DateTime.now().millisecondsSinceEpoch,
            kinds: {'content'},
          );
          return events.any((event) => event.data['phase'] == 'loading');
        }, timeoutMs: 180);
        if (sawLoading) {
          await agentWaitFor(() {
            final events = AgentEvents.instance.window(
              step.startedAtMs,
              DateTime.now().millisecondsSinceEpoch,
              kinds: {'content'},
            );
            return events.any((event) {
              final phase = event.data['phase'];
              if (phase != 'ready' && phase != 'error') return false;
              if (page.isEmpty || event.pageType.isEmpty) return true;
              return event.pageType == page;
            });
          }, timeoutMs: waitContentMs);
        }
      }
    }

    if (expectRoute) {
      // A route transition schedules frames for its whole 180 ms, and the
      // video underneath may keep scheduling after that. Waiting for "two
      // quiet frames" therefore either returns immediately or waits for the
      // whole cap. Wait for the transition's own completion plus two frames.
      await agentWaitFor(() {
        final routes = AgentEvents.instance.window(
          step.startedAtMs,
          DateTime.now().millisecondsSinceEpoch,
          kinds: {'route'},
        );
        return routes.any((event) => event.data['op'] == 'settled');
      }, timeoutMs: 900);
      await SchedulerBinding.instance.endOfFrame;
      await SchedulerBinding.instance.endOfFrame;
    } else {
      await agentWaitSettled(maxMs: settleMs);
    }
    step.stampSettled();
    final end = DateTime.now().millisecondsSinceEpoch;
    final events = AgentEvents.instance.window(step.startedAtMs, end);
    step.errors = [
      for (final event in events)
        if (event.kind == 'error' || event.level == 'error') event,
    ];
    step.logs = [
      for (final event in events)
        if (event.kind == 'log' || event.kind == 'playback') event,
    ];

    final routes = [
      for (final event in events)
        if (event.kind == 'route') event,
    ];
    final firstRoute = routes.where((event) {
      final op = event.data['op'];
      return op == 'push' || op == 'pop';
    }).firstOrNull;
    if (firstRoute != null) {
      step.routeAtMs = firstRoute.atMs;
      final name = firstRoute.data['name']?.toString() ?? '';
      final previous = firstRoute.data['previous']?.toString() ?? '';
      final settled = routes.where((event) {
        final op = event.data['op'];
        final eventName = event.data['name']?.toString() ?? '';
        return op == 'settled' && eventName == name;
      }).firstOrNull;
      if (settled != null) step.routeSettledAtMs = settled.atMs;
      step.route = {
        'op': firstRoute.data['op'],
        'name': name,
        'from': previous,
        'page': pageTypeOf(context),
      };
      // "First frame" means the first frame of the destination, not the first
      // frame after the click: opening a detail can spend a second on the
      // network before the route even exists.
      final afterRoute =
          AgentMetrics.instance.framesBetween(step.routeAtMs!, end);
      if (afterRoute.isNotEmpty) {
        step.firstFrameAtMs = afterRoute.first.atMs;
      }
    }

    final content = events.where((event) {
      final phase = event.data['phase'];
      return event.kind == 'content' && (phase == 'ready' || phase == 'error');
    }).firstOrNull;
    if (content != null) {
      step.contentAtMs = content.atMs;
      step.content = {
        'phase': content.data['phase'],
        'loader': content.data['loader'],
        'waitedMs': content.atMs - step.startedAtMs,
        if (content.data['error'] != null) 'error': content.data['error'],
      };
    } else if (expectRoute) {
      step.content = {'phase': 'unknown'};
    }

    step.stampEnded();
    // Frame timings arrive one frame after submission. A short pause lets the
    // last frames of the window land in the ring buffer; the window end is
    // already fixed, so the pause itself is never measured.
    await Future<void>.delayed(const Duration(milliseconds: 24));
    if (afterSettle != null) await afterSettle();
    final stats = step.frames();
    final total = (step.endedAtMs ?? end) - step.startedAtMs;
    if (!step.ok || step.errors.isNotEmpty) {
      step.verdict = 'error';
    } else if (stats.count > 0 &&
        (stats.janky / stats.count > 0.05 || stats.severe > 0)) {
      step.verdict = 'janky';
    } else if (slowMs > 0 && total > slowMs) {
      step.verdict = 'slow';
    } else {
      step.verdict = 'smooth';
    }

    final json = step.toJson();
    _lastStep = json;
    await _run?.append(json);
    return json;
  }

  /// Used by the flight recorder: a real pointer tap becomes a step with no
  /// tool call behind it, so "I clicked it by hand" still yields timings.
  Future<void> recordAutoTap(Offset point, int startedAtMs) async {
    if (_recordingAutoStep || _synthetic > 0) return;
    // Pointer events raised by a tool call can reach the listener after the
    // synthetic guard has been released. A short window still attributes them
    // to the tool step, not to a second "auto" step.
    if (DateTime.now().millisecondsSinceEpoch - _lastSyntheticAt < 800) {
      return;
    }
    _recordingAutoStep = true;
    try {
      final id = 'auto${++_autoSeq}';
      final step = AgentStep(
        id: id,
        action: 'tap',
        auto: true,
        startedAt: startedAtMs,
      );
      final snapshot = tree();
      final element = AgentTree.at(point, elements: snapshot.elements);
      step.resolved = AgentResolved(
        AgentSelector(AgentSelectorKind.point, '', point: point),
        element,
        point,
      );
      step.stampResolved();
      // A click on empty space is not a program error; mark it as an
      // observation so the run summary does not report false failures.
      step.ok = true;
      step.result = element == null
          ? {'hit': 'empty'}
          : {'hit': 'target', 'id': element.id.isEmpty ? element.role : element.id};
      await finishStep(step, settleMs: 1500, slowMs: 800);
    } finally {
      _recordingAutoStep = false;
    }
  }

  void _onPointerDown(PointerDownEvent event) {
    if (_synthetic > 0) return;
    _pointerDownAt = DateTime.now().millisecondsSinceEpoch;
    _pointerDownAtPosition = event.position;
  }

  void _onPointerUp(PointerUpEvent event) {
    final at = _pointerDownAt;
    final from = _pointerDownAtPosition;
    _pointerDownAt = null;
    _pointerDownAtPosition = null;
    if (_synthetic > 0 || at == null || from == null) return;
    final duration = DateTime.now().millisecondsSinceEpoch - at;
    if (duration > 1200) return; // long press, not a tap
    if ((event.position - from).distance > 12) return; // drag, not a tap
    unawaited(recordAutoTap(event.position, at));
  }

  void _installEventTaps() {
    AppLog.captureSink = (message, {required bool error}) {
      if (error) {
        AgentEvents.instance.error(message);
      } else {
        AgentEvents.instance.log(message, level: 'debug');
      }
    };
    final previousFlutterError = FlutterError.onError;
    FlutterError.onError = (details) {
      AgentEvents.instance.error(
        details.exceptionAsString(),
        error: details.exception,
      );
      previousFlutterError?.call(details);
    };
    final previousPlatformError = PlatformDispatcher.instance.onError;
    PlatformDispatcher.instance.onError = (error, stack) {
      AgentEvents.instance.error('$error\n$stack', error: error);
      return previousPlatformError?.call(error, stack) ?? false;
    };
    installDebugPrintTap((message) {
      AgentEvents.instance.log(message, level: 'debug');
    });
  }

  static double _round(double value) => double.parse(value.toStringAsFixed(1));
}

/// Records every route push/pop and, for animated routes, when the transition
/// actually finished. The route name is the app's page name (added to the
/// previously anonymous routes), and the timestamp is what a step report uses
/// for `routeMs` / `routeSettledMs`.
class AgentRouteObserver extends NavigatorObserver {
  AgentRouteObserver(this.name);

  final String name;
  final List<String> _stack = <String>[];

  List<String> get names => List.unmodifiable(_stack);

  String? get topName => _stack.isEmpty ? null : _stack.last;

  /// The shell recreates its content navigator on every page/tab change; the
  /// observer is reused, so the previous navigator's routes must be dropped
  /// without a pop event.
  void reset() => _stack.clear();

  @override
  void didPush(Route<dynamic> route, Route<dynamic>? previousRoute) {
    final routeName = _nameOf(route);
    _stack.add(routeName);
    AgentEvents.instance.route('push', routeName, _nameOf(previousRoute), name);
    _track(routeName, route);
  }

  @override
  void didPop(Route<dynamic> route, Route<dynamic>? previousRoute) {
    if (_stack.isNotEmpty) _stack.removeLast();
    AgentEvents.instance.route('pop', _nameOf(route), _nameOf(previousRoute), name);
    _track(_nameOf(route), route, reverse: true);
  }

  @override
  void didRemove(Route<dynamic> route, Route<dynamic>? previousRoute) {
    _stack.remove(_nameOf(route));
    AgentEvents.instance.route('remove', _nameOf(route), _nameOf(previousRoute), name);
  }

  @override
  void didReplace({Route<dynamic>? newRoute, Route<dynamic>? oldRoute}) {
    if (_stack.isNotEmpty) _stack.removeLast();
    final routeName = _nameOf(newRoute);
    if (routeName.isNotEmpty) _stack.add(routeName);
    AgentEvents.instance.route('replace', routeName, _nameOf(oldRoute), name);
  }

  void _track(String routeName, Route? route, {bool reverse = false}) {
    if (route is! ModalRoute) {
      AgentEvents.instance.routeSettled(routeName, name);
      return;
    }
    final animation = route.animation;
    if (animation == null) {
      AgentEvents.instance.routeSettled(routeName, name);
      return;
    }
    // A push starts at 0 and a pop ends at 0. Checking `status` alone was
    // wrong: the controller is already `dismissed` at push time, which made
    // every transition report 0 ms.
    bool settled() =>
        reverse ? animation.value <= 0.001 : animation.value >= 0.999;
    if (settled()) {
      AgentEvents.instance.routeSettled(routeName, name);
      return;
    }
    late AnimationStatusListener listener;
    listener = (status) {
      if (settled()) {
        animation.removeStatusListener(listener);
        AgentEvents.instance.routeSettled(routeName, name);
      }
    };
    animation.addStatusListener(listener);
  }

  String _nameOf(Route<dynamic>? route) {
    if (route == null) return '';
    final configured = route.settings.name;
    if (configured != null && configured.isNotEmpty) return configured;
    return route.runtimeType.toString();
  }
}

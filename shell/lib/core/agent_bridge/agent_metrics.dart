import 'dart:collection';
import 'dart:ui' show FramePhase;

import 'package:flutter/scheduler.dart';
import 'package:flutter/widgets.dart';

/// One rendered frame. [atMs] is wall-clock (the engine's own timestamps use a
/// monotonic epoch, so they cannot be compared with action timestamps).
class AgentFrame {
  const AgentFrame({
    required this.atMs,
    required this.buildUs,
    required this.rasterUs,
    required this.totalUs,
  });

  final int atMs;
  final int buildUs;
  final int rasterUs;
  final int totalUs;

  double get totalMs => totalUs / 1000.0;
}

/// Frame statistics for one action window. `budgetMs` comes from the actual
/// display refresh rate, so a 120 Hz window is judged against 8.3 ms, not a
/// hard-coded 16.7.
class AgentFrameStats {
  const AgentFrameStats({
    required this.count,
    required this.budgetMs,
    required this.avgBuildMs,
    required this.p95BuildMs,
    required this.maxBuildMs,
    required this.avgRasterMs,
    required this.p95RasterMs,
    required this.maxRasterMs,
    required this.janky,
    required this.severe,
    required this.worstFrameMs,
    required this.averageFrameMs,
  });

  static const AgentFrameStats empty = AgentFrameStats(
    count: 0,
    budgetMs: 16.7,
    avgBuildMs: 0,
    p95BuildMs: 0,
    maxBuildMs: 0,
    avgRasterMs: 0,
    p95RasterMs: 0,
    maxRasterMs: 0,
    janky: 0,
    severe: 0,
    worstFrameMs: 0,
    averageFrameMs: 0,
  );

  final int count;
  final double budgetMs;
  final double avgBuildMs;
  final double p95BuildMs;
  final double maxBuildMs;
  final double avgRasterMs;
  final double p95RasterMs;
  final double maxRasterMs;

  /// Frames over the display budget / over twice the budget.
  final int janky;
  final int severe;

  final double worstFrameMs;
  final double averageFrameMs;

  double get smoothness =>
      count == 0 ? 1.0 : (count - janky).clamp(0, count) / count;

  Map<String, Object?> toJson() => {
        'count': count,
        'budgetMs': _r(budgetMs),
        'avgBuildMs': _r(avgBuildMs),
        'p95BuildMs': _r(p95BuildMs),
        'maxBuildMs': _r(maxBuildMs),
        'avgRasterMs': _r(avgRasterMs),
        'p95RasterMs': _r(p95RasterMs),
        'maxRasterMs': _r(maxRasterMs),
        'janky': janky,
        'severe': severe,
        'worstFrameMs': _r(worstFrameMs),
        'avgFrameMs': _r(averageFrameMs),
        'smoothness': double.parse(smoothness.toStringAsFixed(3)),
      };

  static double _r(double value) => double.parse(value.toStringAsFixed(2));

  factory AgentFrameStats.from(List<AgentFrame> frames, double budgetMs) {
    if (frames.isEmpty) {
      return AgentFrameStats(
        count: 0,
        budgetMs: budgetMs,
        avgBuildMs: 0,
        p95BuildMs: 0,
        maxBuildMs: 0,
        avgRasterMs: 0,
        p95RasterMs: 0,
        maxRasterMs: 0,
        janky: 0,
        severe: 0,
        worstFrameMs: 0,
        averageFrameMs: 0,
      );
    }
    final build = <double>[];
    final raster = <double>[];
    final totals = <double>[];
    var janky = 0;
    var severe = 0;
    for (final frame in frames) {
      final buildMs = frame.buildUs / 1000.0;
      final rasterMs = frame.rasterUs / 1000.0;
      final totalMs = frame.totalMs;
      build.add(buildMs);
      raster.add(rasterMs);
      totals.add(totalMs);
      if (totalMs > budgetMs) janky++;
      if (totalMs > budgetMs * 2) severe++;
    }
    build.sort();
    raster.sort();
    totals.sort();
    double avg(List<double> values) =>
        values.reduce((a, b) => a + b) / values.length;
    double p95(List<double> values) =>
        values[((values.length - 1) * 0.95).round()];
    return AgentFrameStats(
      count: frames.length,
      budgetMs: budgetMs,
      avgBuildMs: avg(build),
      p95BuildMs: p95(build),
      maxBuildMs: build.last,
      avgRasterMs: avg(raster),
      p95RasterMs: p95(raster),
      maxRasterMs: raster.last,
      janky: janky,
      severe: severe,
      worstFrameMs: totals.last,
      averageFrameMs: avg(totals),
    );
  }
}

/// Accumulates frame timings for action windows. A second timings callback is
/// cheap; the existing FP_FRAME_LOG callback keeps its own aggregation.
class AgentFrameRecorder {
  static const int _maxSamples = 900;

  final ListQueue<AgentFrame> _frames = ListQueue<AgentFrame>();
  bool _installed = false;
  double _budgetMs = 16.7;

  double get budgetMs => _budgetMs;

  void install() {
    if (_installed) return;
    _installed = true;
    _budgetMs = _resolveBudget();
    SchedulerBinding.instance.addTimingsCallback(_onTimings);
  }

  void _onTimings(List<FrameTiming> timings) {
    if (timings.isEmpty) return;
    // `FrameTiming` stamps use a monotonic clock. Map them onto wall clock by
    // anchoring on the newest frame in this batch, then every frame keeps its
    // real order and can be sliced by an action's DateTime window.
    final nowUs = DateTime.now().microsecondsSinceEpoch;
    final newest = timings.last.timestampInMicroseconds(FramePhase.vsyncStart);
    final offset = nowUs - newest;
    for (final timing in timings) {
      final atMs =
          (timing.timestampInMicroseconds(FramePhase.vsyncStart) + offset) ~/
              1000;
      _frames.addLast(AgentFrame(
        atMs: atMs,
        buildUs: timing.buildDuration.inMicroseconds,
        rasterUs: timing.rasterDuration.inMicroseconds,
        totalUs: timing.totalSpan.inMicroseconds,
      ));
    }
    while (_frames.length > _maxSamples) {
      _frames.removeFirst();
    }
  }

  List<AgentFrame> between(int fromMs, int toMs) {
    return [
      for (final frame in _frames)
        if (frame.atMs >= fromMs && frame.atMs <= toMs) frame,
    ];
  }

  AgentFrameStats statsBetween(int fromMs, int toMs) =>
      AgentFrameStats.from(between(fromMs, toMs), _budgetMs);

  List<AgentFrame> framesBetween(int fromMs, int toMs) => between(fromMs, toMs);

  double _resolveBudget() {
    try {
      final view = WidgetsBinding.instance.platformDispatcher.views.first;
      final rate = view.display.refreshRate;
      if (rate.isFinite && rate > 1) return 1000.0 / rate;
    } on Object {
      // A platform without display metrics keeps the 60 Hz default.
    }
    return 16.7;
  }
}

/// Waits until the UI stops asking for frames. Route transitions, fades and
/// list layout all schedule frames; two consecutive quiet vsyncs mean the
/// visible step is over. A video playing underneath may schedule sporadic
/// frames, so callers pass a cap and treat `settled:false` as a data point,
/// not an error.
Future<int> agentWaitSettled({
  int maxMs = 2500,
  int quietFrames = 2,
}) async {
  final start = DateTime.now().millisecondsSinceEpoch;
  var quiet = 0;
  var framesWaited = 0;
  while (true) {
    final now = DateTime.now().millisecondsSinceEpoch;
    if (now - start >= maxMs) break;
    await SchedulerBinding.instance.endOfFrame;
    framesWaited++;
    if (!SchedulerBinding.instance.hasScheduledFrame) {
      quiet++;
      if (quiet >= quietFrames) break;
    } else {
      quiet = 0;
    }
    if (framesWaited > 240) break;
  }
  return DateTime.now().millisecondsSinceEpoch - start;
}

/// Blocks until [condition] is true or the timeout passes. Polls once per
/// frame, never on a busy timer.
Future<bool> agentWaitFor(
  bool Function() condition, {
  int timeoutMs = 5000,
}) async {
  final start = DateTime.now().millisecondsSinceEpoch;
  if (condition()) return true;
  while (DateTime.now().millisecondsSinceEpoch - start < timeoutMs) {
    await SchedulerBinding.instance.endOfFrame;
    if (condition()) return true;
  }
  return condition();
}

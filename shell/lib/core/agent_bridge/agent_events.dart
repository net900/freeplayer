import 'dart:collection';

/// One timestamped line seen by the bridge: a log, an error, a route change,
/// a content-ready transition or a playback event. Steps slice this stream by
/// time so a report can say what happened *during* one action.
class AgentEvent {
  const AgentEvent({
    required this.seq,
    required this.atMs,
    required this.kind,
    required this.level,
    required this.message,
    this.pageType = '',
    this.data = const {},
  });

  final int seq;
  final int atMs;

  /// log | error | route | content | playback | action
  final String kind;

  /// debug | info | warn | error
  final String level;

  final String message;
  final String pageType;
  final Map<String, Object?> data;

  Map<String, Object?> toJson() => {
        'seq': seq,
        'atMs': atMs,
        'kind': kind,
        'level': level,
        'message': message,
        if (pageType.isNotEmpty) 'page': pageType,
        if (data.isNotEmpty) 'data': data,
      };
}

/// A bounded in-process event log owned by the agent bridge. Nothing here
/// allocates unless the bridge installed its sinks, so a normal release build
/// never pays for it.
class AgentEvents {
  AgentEvents._();

  static final AgentEvents instance = AgentEvents._();

  static const int _maxEntries = 1500;

  final Queue<AgentEvent> _entries = Queue<AgentEvent>();
  int _seq = 0;

  int get lastSeq => _seq;

  int get length => _entries.length;

  void add({
    required String kind,
    required String level,
    required String message,
    String pageType = '',
    Map<String, Object?> data = const {},
  }) {
    final entry = AgentEvent(
      seq: ++_seq,
      atMs: DateTime.now().millisecondsSinceEpoch,
      kind: kind,
      level: level,
      message: message,
      pageType: pageType,
      data: data,
    );
    _entries.addLast(entry);
    while (_entries.length > _maxEntries) {
      _entries.removeFirst();
    }
  }

  void log(String message, {String level = 'info', String page = ''}) {
    add(kind: 'log', level: level, message: message, pageType: page);
  }

  void error(String message, {String page = '', Object? error}) {
    add(
      kind: 'error',
      level: 'error',
      message: message,
      pageType: page,
      data: {if (error != null) 'error': error.toString()},
    );
  }

  void route(String operation, String name, String previous, String navigator) {
    add(
      kind: 'route',
      level: 'info',
      message: '$operation $name',
      data: {
        'op': operation,
        'name': name,
        'previous': previous,
        'navigator': navigator,
      },
    );
  }

  void routeSettled(String name, String navigator) {
    add(
      kind: 'route',
      level: 'info',
      message: 'settled $name',
      data: {'op': 'settled', 'name': name, 'navigator': navigator},
    );
  }

  void content(
    String phase, {
    required String page,
    required String loader,
    int? ms,
    String? error,
  }) {
    add(
      kind: 'content',
      level: phase == 'error' ? 'error' : 'info',
      message: '$phase $loader',
      pageType: page,
      data: {
        'phase': phase,
        'loader': loader,
        if (ms != null) 'ms': ms,
        if (error != null) 'error': error,
      },
    );
  }

  void playback(String message, {Map<String, Object?> data = const {}}) {
    add(kind: 'playback', level: 'info', message: message, data: data);
  }

  List<AgentEvent> since(
    int seq, {
    int limit = 300,
    Set<String>? kinds,
    int? fromMs,
    int? toMs,
  }) {
    final result = <AgentEvent>[];
    // The queue is ordered; walk backwards until the oldest retained entry.
    for (final entry in _entries) {
      if (entry.seq <= seq) continue;
      if (kinds != null && !kinds.contains(entry.kind)) continue;
      if (fromMs != null && entry.atMs < fromMs) continue;
      if (toMs != null && entry.atMs > toMs) continue;
      result.add(entry);
    }
    if (result.length <= limit) return result;
    return result.sublist(result.length - limit);
  }

  List<AgentEvent> window(
    int fromMs,
    int toMs, {
    Set<String>? kinds,
    int limit = 200,
  }) {
    return since(
      0,
      limit: limit,
      kinds: kinds,
      fromMs: fromMs,
      toMs: toMs,
    );
  }

  void clear() {
    _entries.clear();
    _seq = 0;
  }
}

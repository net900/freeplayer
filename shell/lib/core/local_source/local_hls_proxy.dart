import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:isolate';
import 'dart:math';
import 'dart:typed_data';

import '../logging/app_log.dart';

/// A loopback HLS proxy for local JS sources.
///
/// The JS source only returns upstream playlist URLs. Dart fetches the
/// playlist with the source's headers, rewrites every URI (variant playlists,
/// keys and segments) to this server, and forwards the bytes. The player never
/// sees the upstream host or its Referer requirements.
///
/// All of that runs in a dedicated isolate: serving and prefetching segments
/// on the UI isolate put megabytes of copying into the frame loop and showed
/// up as stutter while a video played. The UI only asks where the stream is.
class LocalHlsProxy {
  LocalHlsProxy._();

  static final LocalHlsProxy instance = LocalHlsProxy._();

  Isolate? _isolate;
  ReceivePort? _inbox;
  SendPort? _commands;
  final Completer<void> _ready = Completer<void>();
  final Map<int, Completer<String>> _pending = {};
  int _nextId = 0;
  Future<void>? _starting;

  Future<String> register(
    String playlistUrl,
    Map<String, String> headers,
  ) async {
    final uri = Uri.tryParse(playlistUrl);
    if (uri == null || (uri.scheme != 'http' && uri.scheme != 'https')) {
      throw StateError('播放地址无效');
    }
    await _ensureStarted();
    final id = ++_nextId;
    final completer = Completer<String>();
    _pending[id] = completer;
    _commands!.send({
      'op': 'register',
      'id': id,
      'url': playlistUrl,
      'headers': headers,
    });
    return completer.future.timeout(
      const Duration(seconds: 10),
      onTimeout: () {
        _pending.remove(id);
        throw StateError('播放代理启动超时');
      },
    );
  }

  Future<void> _ensureStarted() {
    if (_commands != null) return _ready.future;
    final starting = _starting;
    if (starting != null) return starting;
    final future = () async {
      final inbox = ReceivePort();
      _inbox = inbox;
      inbox.listen(_onMessage);
      _isolate = await Isolate.spawn(
        proxyIsolateMain,
        inbox.sendPort,
        debugName: 'hls-proxy',
      );
      await _ready.future;
    }();
    _starting = future;
    return future;
  }

  void _onMessage(Object? message) {
    if (message is! Map) return;
    final send = message['send'];
    if (send is SendPort) {
      _commands = send;
      if (!_ready.isCompleted) _ready.complete();
      return;
    }
    final log = message['log'];
    if (log is String) {
      AppLog.write(log);
      return;
    }
    final id = message['id'];
    if (id is int) {
      final completer = _pending.remove(id);
      if (completer == null) return;
      final url = message['url'];
      if (url is String) {
        completer.complete(url);
      } else {
        completer.completeError(
          StateError(message['error']?.toString() ?? '播放代理注册失败'),
        );
      }
    }
  }

  Future<void> shutdown() async {
    _isolate?.kill(priority: Isolate.immediate);
    _isolate = null;
    _inbox?.close();
    _inbox = null;
    _commands = null;
    _starting = null;
  }
}

/// Entry point of the proxy isolate.
Future<void> proxyIsolateMain(SendPort parent) async {
  final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
  final inbox = ReceivePort();
  parent.send({'port': server.port, 'send': inbox.sendPort});
  final state = _ProxyState(server.port)
    ..log = ((message) => parent.send({'log': message}));
  server.listen(state.handle, onError: (Object _) {});
  await for (final message in inbox) {
    if (message is! Map || message['op'] != 'register') continue;
    final id = message['id'];
    final uri = Uri.tryParse(message['url']?.toString() ?? '');
    final headers = <String, String>{};
    final raw = message['headers'];
    if (raw is Map) {
      for (final entry in raw.entries) {
        headers[entry.key.toString()] = entry.value.toString();
      }
    }
    if (uri == null) {
      parent.send({'id': id, 'error': '播放地址无效'});
      continue;
    }
    try {
      parent.send({'id': id, 'url': state.register(uri, headers)});
    } on Object catch (error) {
      parent.send({'id': id, 'error': error.toString()});
    }
  }
}

class _ProxyState {
  _ProxyState(this.port);

  final int port;
  static const int _maxTokens = 6000;
  static const int _maxStreams = 24;

  final HttpClient _client = HttpClient()
    ..connectionTimeout = const Duration(seconds: 15)
    ..idleTimeout = const Duration(seconds: 20);
  final Map<String, _HlsStream> _streams = {};
  int _sequence = 0;
  final Random _random = Random.secure();
  void Function(String message)? log;

  String register(Uri uri, Map<String, String> headers) {
    final id = 'h${++_sequence}';
    _streams[id] = _HlsStream(uri, Map<String, String>.from(headers));
    while (_streams.length > _maxStreams) {
      _streams.remove(_streams.keys.first);
    }
    return 'http://127.0.0.1:$port/p/$id.m3u8';
  }

  Future<void> handle(HttpRequest request) async {
    final response = request.response;
    try {
      if (request.method != 'GET' && request.method != 'HEAD') {
        response.statusCode = HttpStatus.methodNotAllowed;
        await response.close();
        return;
      }
      final segments = request.uri.pathSegments;
      if (segments.length == 2 && segments[0] == 'p') {
        var id = segments[1];
        if (id.endsWith('.m3u8')) {
          id = id.substring(0, id.length - 5);
        }
        await _servePlaylist(id, request, response);
        return;
      }
      if (segments.length == 3 && segments[0] == 'r') {
        await _serveResource(segments[1], segments[2], request, response);
        return;
      }
      response.statusCode = HttpStatus.notFound;
      await response.close();
    } on Object {
      try {
        response.statusCode = HttpStatus.badGateway;
        await response.close();
      } on Object {
        // The player disconnected.
      }
    }
  }

  Future<void> _servePlaylist(
    String id,
    HttpRequest request,
    HttpResponse response,
  ) async {
    final stream = _streams[id];
    if (stream == null) {
      response.statusCode = HttpStatus.notFound;
      await response.close();
      return;
    }
    final fetched = await _fetch(stream.url, stream.headers);
    if (fetched.status >= 400) {
      response.statusCode = HttpStatus.badGateway;
      await response.close();
      return;
    }
    final text = utf8.decode(fetched.body, allowMalformed: true);
    if (!text.trimLeft().startsWith('#EXTM3U')) {
      response.statusCode = HttpStatus.badGateway;
      await response.close();
      return;
    }
    final body = _rewrite(id, stream, text, stream.url);
    final bytes = utf8.encode(body);
    response.statusCode = HttpStatus.ok;
    response.headers
      ..set(HttpHeaders.contentTypeHeader, 'application/vnd.apple.mpegurl')
      ..set(HttpHeaders.contentLengthHeader, '${bytes.length}')
      ..set(HttpHeaders.cacheControlHeader, 'no-store');
    if (request.method != 'HEAD') response.add(bytes);
    await response.close();
  }

  Future<void> _serveResource(
    String id,
    String token,
    HttpRequest request,
    HttpResponse response,
  ) async {
    final stream = _streams[id];
    final url = stream?.tokens[token];
    if (stream == null || url == null) {
      response.statusCode = HttpStatus.notFound;
      await response.close();
      return;
    }
    final range = request.headers.value(HttpHeaders.rangeHeader);
    final wholeObject = range == null || range.isEmpty || range == 'bytes=0-';
    if (wholeObject) {
      final pending = stream.fetching[url.toString()];
      if (pending != null) {
        try {
          await pending;
        } on Object {
          // Fall through to a direct fetch.
        }
      }
      final hit = stream.cache[url.toString()];
      if (hit != null) {
        log?.call('hls cache hit ${stream.cache.length} segments');
        await _sendFetched(response, request, hit);
        _prefetchNext(stream, url);
        return;
      }
    }
    final fetched = await _fetch(url, stream.headers, range: range);
    if (fetched.status >= 400) {
      response.statusCode = HttpStatus.badGateway;
      await response.close();
      return;
    }
    final text = (_looksLikePlaylist(fetched) || _startsWithPlaylist(fetched.body))
        ? utf8.decode(fetched.body, allowMalformed: true)
        : '';
    if (text.trimLeft().startsWith('#EXTM3U')) {
      final body = utf8.encode(_rewrite(id, stream, text, url));
      response.statusCode = HttpStatus.ok;
      response.headers
        ..set(HttpHeaders.contentTypeHeader, 'application/vnd.apple.mpegurl')
        ..set(HttpHeaders.contentLengthHeader, '${body.length}')
        ..set(HttpHeaders.cacheControlHeader, 'no-store');
      if (request.method != 'HEAD') response.add(body);
      await response.close();
      return;
    }
    if (wholeObject && fetched.status == HttpStatus.ok) {
      _cachePut(stream, url.toString(), fetched);
      _prefetchNext(stream, url);
    }
    await _sendFetched(response, request, fetched);
  }

  Future<void> _sendFetched(
    HttpResponse response,
    HttpRequest request,
    _Fetched fetched,
  ) async {
    response.statusCode = fetched.status == HttpStatus.partialContent
        ? HttpStatus.partialContent
        : HttpStatus.ok;
    response.headers
      ..set(
        HttpHeaders.contentTypeHeader,
        fetched.contentType ?? 'application/octet-stream',
      )
      ..set(HttpHeaders.contentLengthHeader, '${fetched.body.length}')
      ..set(HttpHeaders.acceptRangesHeader, 'bytes')
      ..set(HttpHeaders.cacheControlHeader, 'private, max-age=3600');
    final contentRange = fetched.headers['content-range'];
    if (contentRange != null) {
      response.headers.set(HttpHeaders.contentRangeHeader, contentRange);
    }
    if (request.method != 'HEAD') response.add(fetched.body);
    await response.close();
  }

  /// Downloads the following segments while the player is busy with this one.
  void _prefetchNext(_HlsStream stream, Uri url) {
    final index = stream.order.indexOf(url);
    if (index < 0) return;
    for (var step = 1; step <= 8 && index + step < stream.order.length; step++) {
      final next = stream.order[index + step];
      final key = next.toString();
      if (stream.cache.containsKey(key) || stream.fetching.containsKey(key)) {
        continue;
      }
      if (stream.fetching.length >= 3) break;
      log?.call('hls prefetch segment ${index + step + 1}/${stream.order.length}');
      late final Future<void> task;
      task = () async {
        try {
          final fetched = await _fetch(next, stream.headers);
          if (fetched.status == HttpStatus.ok &&
              fetched.body.length <= 32 << 20) {
            _cachePut(stream, key, fetched);
          }
        } on Object {
          // A failed prefetch is retried when the player asks for it.
        } finally {
          stream.fetching.remove(key);
        }
      }();
      stream.fetching[key] = task;
    }
  }

  void _cachePut(_HlsStream stream, String key, _Fetched fetched) {
    if (stream.cache.containsKey(key)) return;
    stream.cache[key] = fetched;
    stream.cacheBytes += fetched.body.length;
    while (stream.cacheBytes > (64 << 20) && stream.cache.isNotEmpty) {
      final oldest = stream.cache.keys.first;
      final removed = stream.cache.remove(oldest);
      if (removed != null) stream.cacheBytes -= removed.body.length;
    }
  }

  bool _looksLikePlaylist(_Fetched fetched) {
    final type = (fetched.contentType ?? '').toLowerCase();
    return type.contains('mpegurl') || type.contains('m3u8');
  }

  bool _startsWithPlaylist(Uint8List body) {
    if (body.length < 7) return false;
    final end = body.length < 16 ? body.length : 16;
    return utf8
        .decode(body.sublist(0, end), allowMalformed: true)
        .trimLeft()
        .startsWith('#EXTM3U');
  }

  String _rewrite(
    String id,
    _HlsStream stream,
    String source,
    Uri base,
  ) {
    final lines = source.replaceAll('\r\n', '\n').split('\n');
    final out = <String>[];
    final uriPattern = RegExp(r'URI="([^"]+)"');
    final variants = source.contains('#EXT-X-STREAM-INF');
    final order = <Uri>[];
    for (final line in lines) {
      final trimmed = line.trim();
      if (trimmed.isEmpty) {
        out.add(line);
        continue;
      }
      if (trimmed.startsWith('#')) {
        out.add(trimmed.replaceAllMapped(uriPattern, (match) {
          final resolved = base.resolve(match.group(1)!);
          return 'URI="/r/$id/${_tokenFor(stream, resolved)}"';
        }));
        continue;
      }
      final resolved = base.resolve(trimmed);
      if (!variants) order.add(resolved);
      out.add('/r/$id/${_tokenFor(stream, resolved)}');
    }
    if (!variants && order.isNotEmpty) stream.order = order;
    return out.join('\n');
  }

  String _tokenFor(_HlsStream stream, Uri url) {
    final key = url.toString();
    final existing = stream.byUrl[key];
    if (existing != null) return existing;
    final token = _newToken();
    stream.byUrl[key] = token;
    stream.tokens[token] = url;
    while (stream.tokens.length > _maxTokens) {
      final oldest = stream.tokens.keys.first;
      stream.tokens.remove(oldest);
      stream.byUrl.removeWhere((_, value) => value == oldest);
    }
    return token;
  }

  String _newToken() {
    final bytes = List<int>.generate(12, (_) => _random.nextInt(256));
    return bytes.map((value) => value.toRadixString(16).padLeft(2, '0')).join();
  }

  Future<_Fetched> _fetch(
    Uri url,
    Map<String, String> headers, {
    String? range,
  }) async {
    final request = await _client.openUrl('GET', url);
    headers.forEach(request.headers.set);
    request.headers.set(HttpHeaders.acceptEncodingHeader, 'identity');
    if (range != null && range.isNotEmpty) {
      request.headers.set(HttpHeaders.rangeHeader, range);
    }
    final response = await request.close().timeout(const Duration(seconds: 20));
    final builder = BytesBuilder(copy: false);
    await for (final chunk in response.timeout(const Duration(seconds: 30))) {
      builder.add(chunk);
    }
    final map = <String, String>{};
    response.headers.forEach((name, values) {
      if (values.isNotEmpty) map[name.toLowerCase()] = values.join(', ');
    });
    return _Fetched(
      status: response.statusCode,
      body: builder.takeBytes(),
      headers: map,
      contentType: response.headers.contentType?.toString(),
    );
  }
}

class _HlsStream {
  _HlsStream(this.url, this.headers);

  final Uri url;
  final Map<String, String> headers;
  final Map<String, String> byUrl = {};
  final Map<String, Uri> tokens = {};
  List<Uri> order = const [];
  final Map<String, _Fetched> cache = {};
  final Map<String, Future<void>> fetching = {};
  int cacheBytes = 0;
}

class _Fetched {
  const _Fetched({
    required this.status,
    required this.body,
    required this.headers,
    this.contentType,
  });

  final int status;
  final Uint8List body;
  final Map<String, String> headers;
  final String? contentType;
}

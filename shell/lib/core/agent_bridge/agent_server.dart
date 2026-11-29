import 'dart:convert';
import 'dart:io';

import 'package:flutter/foundation.dart' show debugPrint;
import 'dart:math' as math;
import 'dart:typed_data';

import 'agent_bridge.dart';
import 'agent_events.dart';
import 'agent_tools.dart';

/// Loopback HTTP front end for the bridge. The MCP server is a thin client of
/// this API; curl works too, which is useful when the MCP client has not been
/// restarted yet.
class AgentServer {
  AgentServer(this.bridge);

  final AgentBridge bridge;
  HttpServer? _server;
  String _token = '';
  late final AgentTools _tools = AgentTools(bridge);

  int get port => _server?.port ?? 0;

  String get token => _token;

  Future<void> start() async {
    _token = _newToken();
    _server = await _bind();
    final server = _server!;
    server.autoCompress = false;
    server.idleTimeout = const Duration(seconds: 45);
    server.listen(
      _handle,
      onError: (Object error) {
        AgentEvents.instance.error('bridge http error: $error', error: error);
      },
      cancelOnError: false,
    );
    await bridge.publishEndpoint(port, _token);
    AgentEvents.instance.log('agent bridge listening on 127.0.0.1:$port');
    // Loopback only, and only in builds where the bridge was compiled in: the
    // line lets `adb logcat` (an already-trusted channel) reach the token on a
    // release phone build, which has no readable data directory.
    debugPrint('agent bridge 127.0.0.1:$port token=$_token');
  }

  Future<HttpServer> _bind() async {
    try {
      return await HttpServer.bind(
        InternetAddress.loopbackIPv4,
        AgentBridge.preferredPort,
        shared: false,
      );
    } on SocketException {
      // Port taken by a previous instance or another tool: any free loopback
      // port works, the MCP server reads the port file.
      return HttpServer.bind(InternetAddress.loopbackIPv4, 0);
    }
  }

  Future<void> _handle(HttpRequest request) async {
    final response = request.response;
    response.headers.set('Cache-Control', 'no-store');
    try {
      final path = request.uri.path;
      if (path == '/v1/health') {
        final app = bridge.state()['app'];
        await _json(response, {
          'ok': true,
          'app': 'freeplayer',
          'version': app is Map ? app['version'] : null,
          'port': port,
        });
        return;
      }
      if (!_authorized(request)) {
        response.statusCode = HttpStatus.unauthorized;
        await _json(response, {
          'ok': false,
          'error': {'message': 'missing or invalid bridge token', 'code': 'unauthorized'},
        });
        return;
      }
      final method = request.method;
      if (method == 'GET') {
        await _get(request, response, path);
        return;
      }
      if (method == 'POST') {
        final body = await _body(request);
        final tools = _tools;
        if (path == '/v1/invoke') {
          final tool = (body['tool'] ?? '').toString();
          final args = _map(body['args']);
          final options = _map(body['options']);
          await _json(response, await tools.invoke(tool, args, options: options));
          return;
        }
        if (path == '/v1/batch') {
          await _json(response, await tools.batch(_list(body['steps'])));
          return;
        }
        if (path == '/v1/wait') {
          await _json(response, await tools.wait(body));
          return;
        }
        response.statusCode = HttpStatus.notFound;
        await _json(response, {
          'ok': false,
          'error': {'message': 'unknown endpoint $path', 'code': 'not_found'},
        });
        return;
      }
      response.statusCode = HttpStatus.methodNotAllowed;
      await _json(response, {
        'ok': false,
        'error': {'message': 'unsupported method $method', 'code': 'method_not_allowed'},
      });
    } on Object catch (error, stack) {
      AgentEvents.instance.error('bridge request failed: $error', error: error);
      try {
        response.statusCode = HttpStatus.internalServerError;
        await _json(response, {
          'ok': false,
          'error': {
            'message': error.toString(),
            'code': 'internal',
            'stack': stack.toString().split('\n').take(8).join('\n'),
          },
        });
      } on Object {
        // The socket may already be closed.
      }
    }
  }

  Future<void> _get(
    HttpRequest request,
    HttpResponse response,
    String path,
  ) async {
    final query = request.uri.queryParameters;
    if (path == '/v1/state') {
      await _json(response, {'ok': true, 'state': bridge.state()});
      return;
    }
    if (path == '/v1/tree') {
      final snapshot = bridge.tree();
      await _json(response, {
        'ok': true,
        'tree': snapshot.toJson(
          full: query['full'] == '1' || query['full'] == 'true',
          max: int.tryParse(query['max'] ?? '') ?? 400,
        ),
      });
      return;
    }
    if (path == '/v1/logs' || path == '/v1/errors') {
      final since = int.tryParse(query['since'] ?? '') ?? 0;
      final limit = int.tryParse(query['limit'] ?? '') ?? 200;
      final kinds = path == '/v1/errors' ? {'error'} : null;
      final events = AgentEvents.instance.since(
        since,
        limit: limit,
        kinds: kinds,
      );
      await _json(response, {
        'ok': true,
        'nextSeq': AgentEvents.instance.lastSeq,
        'events': [for (final event in events) event.toJson()],
      });
      return;
    }
    if (path == '/v1/report') {
      final run = bridge.run;
      await _json(response, {
        'ok': true,
        if (run != null) ...run.summary(),
        if (run != null) 'steps': run.steps,
      });
      return;
    }
    if (path.startsWith('/v1/report/')) {
      final id = path.substring('/v1/report/'.length);
      final steps = bridge.run?.steps ?? const [];
      Map<String, Object?>? found;
      for (final step in steps) {
        if (step['id'] == id) found = step;
      }
      await _json(response, {
        'ok': found != null,
        if (found != null) 'step': found,
        if (found == null) 'error': {'message': 'step $id not found'},
      });
      return;
    }
    if (path == '/v1/screenshot') {
      final scale = double.tryParse(query['scale'] ?? '') ?? 1.0;
      final png = await bridge.screenshot(scale: scale.clamp(0.1, 4.0));
      if (png == null) {
        response.statusCode = HttpStatus.serviceUnavailable;
        await _json(response, {
          'ok': false,
          'error': {'message': 'screenshot unavailable', 'code': 'no_repaint_boundary'},
        });
        return;
      }
      response.headers.contentType = ContentType('image', 'png');
      response.headers.contentLength = png.length;
      response.add(png);
      await response.close();
      return;
    }
    response.statusCode = HttpStatus.notFound;
    await _json(response, {
      'ok': false,
      'error': {'message': 'unknown endpoint $path', 'code': 'not_found'},
    });
  }

  bool _authorized(HttpRequest request) {
    final header = request.headers.value(HttpHeaders.authorizationHeader);
    if (header != null && header == 'Bearer $_token') return true;
    final direct = request.headers.value('x-agent-token');
    return direct != null && direct == _token;
  }

  Future<Map<String, Object?>> _body(HttpRequest request) async {
    const limit = 2 << 20;
    final builder = BytesBuilder(copy: false);
    await for (final chunk in request) {
      builder.add(chunk);
      if (builder.length > limit) {
        throw const FormatException('request body too large');
      }
    }
    if (builder.isEmpty) return const {};
    // JSON from MCP is always UTF-8; a hand-written curl on a Chinese Windows
    // console may send GBK. Decoding leniently keeps that request useful
    // instead of failing the whole call.
    final decoded = jsonDecode(utf8.decode(builder.takeBytes(), allowMalformed: true));
    if (decoded is Map) return Map<String, Object?>.from(decoded);
    throw const FormatException('request body must be a JSON object');
  }

  Future<void> _json(HttpResponse response, Map<String, Object?> body) async {
    response.headers.contentType = ContentType.json;
    response.write(jsonEncode(body));
    await response.close();
  }

  static Map<String, Object?> _map(Object? value) {
    if (value is Map) return Map<String, Object?>.from(value);
    return const {};
  }

  static List<Object?> _list(Object? value) =>
      value is List ? List<Object?>.from(value) : const [];

  static String _newToken() {
    final random = math.Random.secure();
    return List<String>.generate(
      16,
      (_) => random.nextInt(256).toRadixString(16).padLeft(2, '0'),
    ).join();
  }
}

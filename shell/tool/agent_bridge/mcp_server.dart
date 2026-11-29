// FreePlayer agent bridge — MCP stdio adapter.
//
// The Flutter app exposes a loopback JSON API (see
// shell/lib/core/agent_bridge/). This script implements the Model Context
// Protocol over stdio and forwards tool calls to that API. It has no
// dependencies beyond dart:io so it can run with the Flutter SDK already on
// the machine:
//
//   dart run tool/agent_bridge/mcp_server.dart
//
// ZCode starts it from <repo>/.zcode/config.json. For a shell check without an
// MCP client, one-shot commands are available:
//
//   dart run tool/agent_bridge/mcp_server.dart state
//   dart run tool/agent_bridge/mcp_server.dart tree
//   dart run tool/agent_bridge/mcp_server.dart call gesture '{"kind":"tap","target":"nav.list.rank"}'
//   dart run tool/agent_bridge/mcp_server.dart screenshot out.png

import 'dart:async';
import 'dart:convert';
import 'dart:io';

Future<void> main(List<String> args) async {
  if (args.isEmpty) {
    await _serveMcp();
    return;
  }
  await _runCli(args);
}

// --------------------------------------------------------------------------
// MCP transport
// --------------------------------------------------------------------------

Future<void> _serveMcp() async {
  final server = _McpServer();
  final lines = stdin
      .transform(utf8.decoder)
      .transform(const LineSplitter());
  await for (final line in lines) {
    final text = line.trim();
    if (text.isEmpty) continue;
    Object? message;
    try {
      message = jsonDecode(text);
    } on FormatException {
      _write({'jsonrpc': '2.0', 'error': {'code': -32700, 'message': 'parse error'}});
      continue;
    }
    if (message is! Map) continue;
    await server.handle(message.cast<String, Object?>());
  }
}

class _McpServer {
  static const String protocolVersion = '2024-11-05';

  final _bridge = _BridgeClient();

  Future<void> handle(Map<String, Object?> message) async {
    final id = message['id'];
    final method = message['method']?.toString() ?? '';
    final params = _map(message['params']);
    // Notifications have no id and never get a response.
    if (id == null) return;
    try {
      switch (method) {
        case 'initialize':
          _write({
            'jsonrpc': '2.0',
            'id': id,
            'result': {
              'protocolVersion': protocolVersion,
              'capabilities': {
                'tools': {'listChanged': false},
              },
              'serverInfo': {
                'name': 'freeplayer-agent-bridge',
                'version': '0.1.0',
              },
              'instructions':
                  'FreePlayer 的界面与性能调试桥。先 fp_state 看当前页面，'
                  'fp_tree 看可交互元素；动作工具会返回 timings/frames/errors。'
                  '新页面/新按钮无需登记：桥每次遍历 Element 树自动发现，未命名控件也有 '
                  'auto:<role>@<hash> 结构 id，可用 text/role/坐标操作。'
                  '若启动卡在欢迎页（无解码器），用 fp_command {action:"welcome"} 进入。'
                  '应用必须带 FP_AGENT_BRIDGE=true 启动。',
            },
          });
        case 'ping':
          _write({'jsonrpc': '2.0', 'id': id, 'result': {}});
        case 'tools/list':
          _write({
            'jsonrpc': '2.0',
            'id': id,
            'result': {'tools': _tools},
          });
        case 'tools/call':
          final name = params['name']?.toString() ?? '';
          final arguments = _map(params['arguments']);
          final result = await _callTool(name, arguments);
          _write({'jsonrpc': '2.0', 'id': id, 'result': result});
        default:
          _write({
            'jsonrpc': '2.0',
            'id': id,
            'error': {'code': -32601, 'message': 'unknown method $method'},
          });
      }
    } on _BridgeError catch (error) {
      _write({
        'jsonrpc': '2.0',
        'id': id,
        'result': {
          'content': [
            {'type': 'text', 'text': error.message},
          ],
          'isError': true,
        },
      });
    } on Object catch (error, stack) {
      stderr.writeln('mcp error: $error\n$stack');
      _write({
        'jsonrpc': '2.0',
        'id': id,
        'error': {'code': -32603, 'message': error.toString()},
      });
    }
  }

  Future<Map<String, Object?>> _callTool(
    String name,
    Map<String, Object?> arguments,
  ) async {
    final tool = _toolMap[name];
    if (tool == null) {
      throw _BridgeError('未知工具 $name');
    }
    final response = await _bridge.invoke(
      tool,
      _map(arguments['args']),
      options: _map(arguments['options']),
    );
    if (name == 'fp_screenshot') {
      final path = response['path']?.toString() ?? '';
      final file = File(path);
      if (path.isNotEmpty && file.existsSync()) {
        final bytes = await file.readAsBytes();
        return {
          'content': [
            {'type': 'text', 'text': '截图：$path（${bytes.length} bytes）'},
            {
              'type': 'image',
              'data': base64Encode(bytes),
              'mimeType': 'image/png',
            },
          ],
        };
      }
    }
    return {
      'content': [
        {
          'type': 'text',
          'text': const JsonEncoder.withIndent('  ').convert(response),
        },
      ],
      'isError': response['ok'] == false,
    };
  }
}

// --------------------------------------------------------------------------
// CLI
// --------------------------------------------------------------------------

Future<void> _runCli(List<String> args) async {
  try {
    final client = _BridgeClient();
    final command = args.first;
    Map<String, Object?> result;
    switch (command) {
    case 'state':
      result = await client.invoke('state', const {});
    case 'tree':
      result = await client.invoke('tree', const {});
    case 'logs':
      result = await client.invoke(
        'logs',
        {'since': int.tryParse(args.length > 1 ? args[1] : '') ?? 0},
      );
    case 'audit':
      result = await client.invoke('audit', const {});
    case 'screenshot':
      result = await client.invoke(
        'screenshot',
        {'inline': true},
      );
      final out = args.length > 1 ? args[1] : 'screenshot.png';
      final data = result['pngBase64']?.toString() ?? '';
      if (data.isNotEmpty) {
        await File(out).writeAsBytes(base64Decode(data));
        result = {'ok': true, 'path': out, 'bytes': base64Decode(data).length};
      }
    case 'call':
      final tool = args.length > 1 ? args[1] : '';
      final raw = args.length > 2 ? args[2] : '{}';
      result = await client.invoke(tool, _map(jsonDecode(raw)));
    default:
      throw _BridgeError(
        '未知命令 $command；可用 state/tree/logs/audit/screenshot/call',
      );
  }
    stdout.writeln(const JsonEncoder.withIndent('  ').convert(result));
  } on SocketException {
    stderr.writeln(
      '无法连接 FreePlayer 桥：应用没有运行，或 bridge.json 指向了已退出的实例。\n'
      '先运行 scripts\\agent\\run-debug.ps1（或直接启动带 '
      'FP_AGENT_BRIDGE=true 的 free_player.exe），再重试。',
    );
    exitCode = 1;
  } on _BridgeError catch (error) {
    stderr.writeln(error.message);
    exitCode = 1;
  }
}

// --------------------------------------------------------------------------
// HTTP client + endpoint discovery
// --------------------------------------------------------------------------

class _BridgeClient {
  final HttpClient _client = HttpClient()
    ..connectionTimeout = const Duration(seconds: 3);
  _Endpoint? _endpoint;

  Future<Map<String, Object?>> invoke(
    String tool,
    Map<String, Object?> args, {
    Map<String, Object?> options = const {},
  }) async {
    final body = {'tool': tool, 'args': args, 'options': options};
    Object? lastError;
    // The app relaunches itself after a source update. A call that lands in
    // that window gets a refused connection; re-reading bridge.json after a
    // short pause finds the new instance.
    for (var attempt = 0; attempt < 3; attempt++) {
      try {
        return await _post(body);
      } on _Unauthorized {
        _endpoint = null;
      } on SocketException catch (error) {
        lastError = error;
        _endpoint = null;
        await Future<void>.delayed(Duration(milliseconds: 350 * (attempt + 1)));
      }
    }
    throw lastError ?? const _BridgeError('无法连接 FreePlayer 桥');
  }

  Future<Map<String, Object?>> _post(Map<String, Object?> body) async {
    final endpoint = _endpoint ??= await _resolveEndpoint();
    final request = await _client.postUrl(endpoint.invokeUri);
    request.headers.set('authorization', 'Bearer ${endpoint.token}');
    request.headers.contentType = ContentType.json;
    request.write(jsonEncode(body));
    final response = await request.close().timeout(const Duration(seconds: 40));
    final text = await response.transform(utf8.decoder).join();
    if (response.statusCode == HttpStatus.unauthorized) {
      throw const _Unauthorized();
    }
    if (response.statusCode >= 500) {
      throw _BridgeError('桥返回 ${response.statusCode}: $text');
    }
    final decoded = jsonDecode(text);
    if (decoded is! Map) {
      throw _BridgeError('桥返回了非 JSON 响应: $text');
    }
    return decoded.cast<String, Object?>();
  }

  Future<_Endpoint> _resolveEndpoint() async {
    final fromEnv = Platform.environment['FP_BRIDGE_FILE'];
    if (fromEnv != null && fromEnv.isNotEmpty) {
      final endpoint = await _readEndpoint(File(fromEnv));
      if (endpoint != null) return endpoint;
    }
    final envPort = int.tryParse(Platform.environment['FP_BRIDGE_PORT'] ?? '');
    if (envPort != null) {
      final token = Platform.environment['FP_BRIDGE_TOKEN'] ?? '';
      return _Endpoint(envPort, token);
    }

    // Walk up from the working directory: the app writes .agent/bridge.json
    // when started with FP_AGENT_SESSION_DIR pointing at the repo.
    var directory = Directory.current;
    for (var i = 0; i < 6; i++) {
      final endpoint = await _readEndpoint(
        File('${directory.path}${Platform.pathSeparator}.agent'
            '${Platform.pathSeparator}bridge.json'),
      );
      if (endpoint != null) return endpoint;
      final parent = directory.parent;
      if (parent.path == directory.path) break;
      directory = parent;
    }

    final appData =
        Platform.environment['APPDATA'] ?? Platform.environment['LOCALAPPDATA'];
    if (appData != null) {
      final endpoint = await _readEndpoint(
        File('$appData${Platform.pathSeparator}FreePlayer'
            '${Platform.pathSeparator}agent${Platform.pathSeparator}bridge.json'),
      );
      if (endpoint != null) return endpoint;
    }
    return const _Endpoint(8765, '');
  }

  Future<_Endpoint?> _readEndpoint(File file) async {
    try {
      if (!await file.exists()) return null;
      final decoded = jsonDecode(await file.readAsString());
      if (decoded is! Map) return null;
      final port = decoded['port'];
      if (port is! num) return null;
      return _Endpoint(port.toInt(), decoded['token']?.toString() ?? '');
    } on Object {
      return null;
    }
  }
}

class _Endpoint {
  const _Endpoint(this.port, this.token);

  final int port;
  final String token;

  Uri get invokeUri => Uri.parse('http://127.0.0.1:$port/v1/invoke');
}

class _BridgeError implements Exception {
  const _BridgeError(this.message);

  final String message;

  @override
  String toString() => message;
}

class _Unauthorized implements Exception {
  const _Unauthorized();
}

// --------------------------------------------------------------------------
// Tool catalogue
// --------------------------------------------------------------------------

const Map<String, String> _toolMap = {
  'fp_state': 'state',
  'fp_tree': 'tree',
  'fp_screenshot': 'screenshot',
  'fp_logs': 'logs',
  'fp_audit': 'audit',
  'fp_report': 'report',
  'fp_gesture': 'gesture',
  'fp_type': 'type',
  'fp_back': 'back',
  'fp_goto': 'goto',
  'fp_open': 'open',
  'fp_player': 'player',
  'fp_command': 'command',
  'fp_set': 'set',
  'fp_wait': 'wait',
  'fp_batch': 'batch',
};

const _targetSchema = {
  'description':
      '目标：字符串（detail.play / #detail.play / text:登录 / role:button#0 / 120,340）'
          '或对象 {id|key|text|sem|role|index|x,y}',
  'type': ['string', 'object'],
};

const _optionsSchema = {
  'type': 'object',
  'description': '可选项：settleMs 等待稳定的上限，slowMs 慢判定阈值，'
      'screenshot 结束后截图，waitContentMs 等内容加载',
  'properties': {
    'settleMs': {'type': 'integer'},
    'slowMs': {'type': 'integer'},
    'screenshot': {'type': 'boolean'},
    'waitContentMs': {'type': 'integer'},
  },
};

final List<Map<String, Object?>> _tools = [
  {
    'name': 'fp_state',
    'description': '当前应用状态：页面栈、pageType/PageContext、标题、tab、源、登录、'
        '播放器、窗口尺寸、启动阶段、桥会话目录。',
    'inputSchema': {'type': 'object', 'properties': {}},
  },
  {
    'name': 'fp_tree',
    'description': '列出当前可见可交互元素（id/key/role/label/text/rect/enabled/scroll）。'
        '控件靠 Element 树实时发现，新功能无需为桥写代码；未命名控件带 auto:<role>@<hash> id，'
        '也可以按 text/role/坐标操作。',
    'inputSchema': {
      'type': 'object',
      'properties': {
        'full': {'type': 'boolean', 'description': '包含未命名元素标记'},
        'max': {'type': 'integer', 'description': '最多返回多少个元素，默认 400'},
      },
    },
  },
  {
    'name': 'fp_screenshot',
    'description': '截取当前窗口（PNG），直接作为图片返回。',
    'inputSchema': {
      'type': 'object',
      'properties': {
        'scale': {'type': 'number', 'description': '像素倍率，默认 1'},
        'inline': {'type': 'boolean', 'description': '同时返回 base64'},
      },
    },
  },
  {
    'name': 'fp_logs',
    'description': '增量读取桥捕获的日志与错误（含 FlutterError、debugPrint、AppLog、'
        '内容加载错误）。',
    'inputSchema': {
      'type': 'object',
      'properties': {
        'since': {'type': 'integer', 'description': '上次返回的 nextSeq'},
        'limit': {'type': 'integer'},
        'errorsOnly': {'type': 'boolean'},
      },
    },
  },
  {
    'name': 'fp_gesture',
    'description': '合成真实指针手势：tap / long_press / double_tap / scroll / drag。'
        '返回目标解析、分段耗时、窗口内帧统计、路由变化和错误。',
    'inputSchema': {
      'type': 'object',
      'properties': {
        'kind': {
          'type': 'string',
          'enum': ['tap', 'long_press', 'double_tap', 'scroll', 'drag'],
        },
        'target': _targetSchema,
        'dx': {'type': 'number', 'description': 'scroll/drag 水平位移'},
        'dy': {'type': 'number', 'description': 'scroll/drag 垂直位移，正数向下滚'},
        'animate': {'type': 'boolean', 'description': 'scroll 用动画而不是拖动'},
        'options': _optionsSchema,
      },
    },
  },
  {
    'name': 'fp_type',
    'description': '向目标输入框写入文本（先点击聚焦，再 updateEditingValue），'
        '可提交。返回实际文本与是否一致。',
    'inputSchema': {
      'type': 'object',
      'properties': {
        'target': _targetSchema,
        'text': {'type': 'string'},
        'submit': {'type': 'boolean'},
        'tap': {'type': 'boolean', 'description': '是否先点击目标，默认 true'},
        'options': _optionsSchema,
      },
      'required': ['text'],
    },
  },
  {
    'name': 'fp_back',
    'description': '返回：先弹内容导航栈，再弹根路由，和 Android 返回键一致。',
    'inputSchema': {
      'type': 'object',
      'properties': {'options': _optionsSchema},
    },
  },
  {
    'name': 'fp_goto',
    'description': '切换页面或手机底部 tab。page 用协议页类型（list.rank、'
        'library.history…），tab 为 0/1/2。',
    'inputSchema': {
      'type': 'object',
      'properties': {
        'page': {'type': 'string'},
        'tab': {'type': 'integer'},
        'options': _optionsSchema,
      },
    },
  },
  {
    'name': 'fp_open',
    'description': '打开详情（itemId）或搜索（keyword）。详情会等待内容加载并记录耗时。',
    'inputSchema': {
      'type': 'object',
      'properties': {
        'itemId': {'type': 'string'},
        'keyword': {'type': 'string'},
        'options': _optionsSchema,
      },
    },
  },
  {
    'name': 'fp_player',
    'description': '播放器控制：play/pause/toggle/seek/episode/speed/volume/'
        'quality/danmaku/fullscreen/controls/back。不带 action 时返回播放状态。',
    'inputSchema': {
      'type': 'object',
      'properties': {
        'action': {'type': 'string'},
        'episodeId': {'type': 'string'},
        'index': {'type': 'integer'},
        'positionMs': {'type': 'integer'},
        'seconds': {'type': 'number'},
        'quality': {'type': 'string'},
        'value': {'type': 'number'},
        'enabled': {'type': 'boolean'},
        'options': _optionsSchema,
      },
    },
  },
  {
    'name': 'fp_command',
    'description': '调用当前页 Probe 的业务动作（详情页 play/favorite/like/follow/'
        'comments/back 等）。用 fp_audit 查看可用动作。',
    'inputSchema': {
      'type': 'object',
      'properties': {
        'action': {'type': 'string'},
        'episodeId': {'type': 'string'},
        'index': {'type': 'integer'},
        'options': _optionsSchema,
      },
      'required': ['action'],
    },
  },
  {
    'name': 'fp_set',
    'description': '修改设置项（setting/value）或窗口尺寸（window:{width,height}）。',
    'inputSchema': {
      'type': 'object',
      'properties': {
        'setting': {'type': 'string'},
        'value': {},
        'window': {
          'type': 'object',
          'properties': {
            'width': {'type': 'number'},
            'height': {'type': 'number'},
          },
        },
        'options': _optionsSchema,
      },
    },
  },
  {
    'name': 'fp_wait',
    'description': '等待条件：page / route / text / playerReady / player / error / '
        'probe / quiet。超时返回实际状态。',
    'inputSchema': {
      'type': 'object',
      'properties': {
        'for': {'type': 'string'},
        'value': {'type': 'string'},
        'key': {'type': 'string'},
        'timeoutMs': {'type': 'integer'},
      },
    },
  },
  {
    'name': 'fp_batch',
    'description': '串行执行一组步骤并汇总：steps:[{tool,args,options}]。'
        '适合“首页→榜单→详情→播放”这类流程。',
    'inputSchema': {
      'type': 'object',
      'properties': {
        'steps': {
          'type': 'array',
          'items': {
            'type': 'object',
            'properties': {
              'tool': {'type': 'string'},
              'args': {'type': 'object'},
              'options': {'type': 'object'},
            },
          },
        },
      },
      'required': ['steps'],
    },
  },
  {
    'name': 'fp_audit',
    'description': '审计当前页：没有稳定 id/语义标签的控件（这些仍可用 auto id 或坐标操作），'
        '以及当前页 Probe 支持的业务动作。',
    'inputSchema': {'type': 'object', 'properties': {}},
  },
  {
    'name': 'fp_report',
    'description': '本次运行汇总（步数/错误/掉帧/耗时）或单步详情；可带 steps=true 返回全部步骤。',
    'inputSchema': {
      'type': 'object',
      'properties': {
        'id': {'type': 'string'},
        'steps': {'type': 'boolean'},
      },
    },
  },
];

// --------------------------------------------------------------------------

void _write(Map<String, Object?> message) {
  stdout.writeln(jsonEncode(message));
}

Map<String, Object?> _map(Object? value) {
  if (value is Map) return value.cast<String, Object?>();
  return const {};
}

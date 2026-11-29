import 'dart:async';
import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/scheduler.dart';

import '../pages/navigation.dart';
import '../settings/settings.dart';
import '../sp/page_types.dart';
import '../window/window_controls.dart';
import 'agent_bridge.dart';
import 'agent_events.dart';
import 'agent_input.dart';
import 'agent_metrics.dart';
import 'agent_probe.dart';
import 'agent_report.dart';
import 'agent_selector.dart';
import 'agent_tree.dart';

/// All tool implementations. They are deliberately thin: resolving selectors,
/// synthesising input, waiting for frames and slicing telemetry all live in
/// the modules below, so a new tool only describes one action.
class AgentTools {
  AgentTools(this.bridge);

  final AgentBridge bridge;
  int _stepSeq = 0;
  bool _busy = false;

  static const Set<String> tools = {
    'state',
    'tree',
    'screenshot',
    'logs',
    'audit',
    'report',
    'gesture',
    'type',
    'back',
    'goto',
    'open',
    'player',
    'command',
    'set',
    'wait',
    'batch',
  };

  Future<Map<String, Object?>> invoke(
    String tool,
    Map<String, Object?> args, {
    Map<String, Object?> options = const {},
  }) async {
    switch (tool) {
      case 'state':
        return {'ok': true, 'state': bridge.state()};
      case 'tree':
        return {
          'ok': true,
          'tree': bridge.tree().toJson(
                full: _bool(args, 'full', false),
                max: _int(args, 'max', 400),
              ),
        };
      case 'logs':
        return _logs(args);
      case 'screenshot':
        return _screenshot(args);
      case 'audit':
        return _audit();
      case 'report':
        return _report(args);
      case 'gesture':
        return _guard(() => _gesture(args, options));
      case 'type':
        return _guard(() => _type(args, options));
      case 'back':
        return _guard(() => _back(options));
      case 'goto':
        return _guard(() => _goto(args, options));
      case 'open':
        return _guard(() => _open(args, options));
      case 'player':
        return _guard(() => _player(args, options));
      case 'command':
        return _guard(() => _command(args, options));
      case 'set':
        return _guard(() => _set(args, options));
      case 'wait':
        return wait(args);
      case 'batch':
        return batch(_list(args['steps']));
      default:
        return {
          'ok': false,
          'error': {
            'message': 'unknown tool "$tool"',
            'code': 'unknown_tool',
            'tools': tools.toList()..sort(),
          },
        };
    }
  }

  Future<Map<String, Object?>> _guard(
    Future<Map<String, Object?>> Function() body,
  ) async {
    if (_busy) {
      return {
        'ok': false,
        'error': {
          'message': '另一个动作还在执行；批量操作请用 batch 串行发送',
          'code': 'busy',
        },
      };
    }
    _busy = true;
    try {
      return await body();
    } on AgentProbeError catch (error) {
      return {
        'ok': false,
        'error': {'message': error.message, 'code': error.code},
      };
    } on Object catch (error, stack) {
      AgentEvents.instance.error('tool failed: $error', error: error);
      return await _fail(
        'tool',
        null,
        error.toString(),
        code: 'tool_failed',
        stack: stack,
      );
    } finally {
      _busy = false;
    }
  }

  // ---------------------------------------------------------------- observe

  Map<String, Object?> _logs(Map<String, Object?> args) {
    final since = _int(args, 'since', 0);
    final limit = _int(args, 'limit', 300);
    final kinds = _bool(args, 'errorsOnly', false) ? {'error'} : null;
    final events = AgentEvents.instance.since(
      since,
      limit: limit,
      kinds: kinds,
    );
    return {
      'ok': true,
      'nextSeq': AgentEvents.instance.lastSeq,
      'events': [for (final event in events) event.toJson()],
    };
  }

  Future<Map<String, Object?>> _screenshot(Map<String, Object?> args) async {
    final scale = (args['scale'] is num) ? (args['scale'] as num).toDouble() : 1.0;
    final png = await bridge.screenshot(scale: scale.clamp(0.1, 3.0));
    if (png == null) {
      return {
        'ok': false,
        'error': {'message': '截图不可用（尚未绘制首帧）', 'code': 'no_frame'},
      };
    }
    final path = await bridge.run?.saveScreenshot(
      'shot-${DateTime.now().millisecondsSinceEpoch}',
      png,
    );
    return {
      'ok': true,
      'bytes': png.length,
      'path': path,
      if (_bool(args, 'inline', false))
        'pngBase64': _base64(png),
    };
  }

  Map<String, Object?> _audit() {
    final snapshot = bridge.tree();
    final probe = AgentProbes.current;
    return {
      'ok': true,
      'page': snapshot.pageType,
      'title': snapshot.title,
      'elements': snapshot.elements.length,
      'unlabeled': [for (final element in snapshot.unlabeled) element.toJson()],
      'probe': probe == null
          ? null
          : {'page': probe.pageType, 'actions': probe.actions},
      'hint': snapshot.unlabeled.isEmpty
          ? '当前页所有可交互控件都有 AgentTarget 或可识别 key/semantics'
          : '给下列控件包 AgentTarget 才能获得稳定 id',
    };
  }

  Map<String, Object?> _report(Map<String, Object?> args) {
    final run = bridge.run;
    if (run == null) {
      return {
        'ok': false,
        'error': {'message': '本次运行没有报告目录', 'code': 'no_run'},
      };
    }
    final id = _str(args, 'id');
    if (id.isNotEmpty) {
      for (final step in run.steps) {
        if (step['id'] == id) return {'ok': true, 'step': step};
      }
      return {
        'ok': false,
        'error': {'message': '没有步骤 $id', 'code': 'not_found'},
      };
    }
    return {
      'ok': true,
      ...run.summary(),
      'last': bridge.lastStep,
      if (_bool(args, 'steps', false)) 'steps': run.steps,
    };
  }

  // ------------------------------------------------------------------ input

  Future<Map<String, Object?>> _gesture(
    Map<String, Object?> args,
    Map<String, Object?> options,
  ) async {
    final kind = _str(args, 'kind', 'tap');
    final selector = AgentSelector.parse(
      args['target'] ?? args['selector'] ?? args['id'],
    );
    final snapshot = bridge.tree();
    final resolved = const AgentSelectorResolver().resolve(
      selector,
      snapshot.elements,
    );
    if (resolved == null && selector.kind != AgentSelectorKind.point) {
      return _fail(
        'gesture',
        selector,
        '找不到目标 $selector；可用元素：${_labels(snapshot)}',
        code: 'target_not_found',
      );
    }
    final step = _newStep('gesture', selector: selector, options: options);
    step.resolved = resolved;
    step.stampResolved();
    final point = resolved?.point ??
        Offset(snapshot.viewSize.width / 2, snapshot.viewSize.height / 2);
    final dx = _double(args, 'dx', 0);
    final dy = _double(args, 'dy', 240);
    bridge.beginSynthetic();
    try {
      switch (kind) {
        case 'long_press':
        case 'longPress':
          await AgentInput.longPress(point);
        case 'double_tap':
        case 'doubleTap':
          await AgentInput.doubleTap(point);
        case 'scroll':
          await AgentInput.scroll(
            point,
            Offset(dx, dy),
            animate: _bool(args, 'animate', false),
          );
        case 'drag':
        case 'swipe':
          await AgentInput.drag(point, Offset(dx, dy));
        case 'tap':
        default:
          await AgentInput.tap(point);
      }
    } finally {
      bridge.endSynthetic();
    }
    return _finish(
      step,
      settleMs: _int(options, 'settleMs', kind == 'tap' ? 2500 : 1200),
      slowMs: _int(options, 'slowMs', 800),
      screenshot: _bool(options, 'screenshot', false),
    );
  }

  Future<Map<String, Object?>> _type(
    Map<String, Object?> args,
    Map<String, Object?> options,
  ) async {
    final text = _str(args, 'text');
    final selector = AgentSelector.parse(
      args['target'] ?? args['selector'] ?? args['id'],
    );
    final snapshot = bridge.tree();
    final resolved = selector.value.isEmpty
        ? null
        : const AgentSelectorResolver().resolve(selector, snapshot.elements);
    if (selector.value.isNotEmpty && resolved == null) {
      return _fail(
        'type',
        selector,
        '找不到输入框 $selector；可用元素：${_labels(snapshot)}',
        code: 'target_not_found',
      );
    }
    final step = _newStep('type', selector: selector, options: options);
    step.resolved = resolved;
    step.stampResolved();
    bridge.beginSynthetic();
    String? actual;
    try {
      final target = resolved?.element;
      if (target != null && _bool(args, 'tap', true)) {
        // Real focus: tapping puts the caret and the IME in the same state a
        // user would, before updateEditingValue replaces the text.
        await AgentInput.tap(target.rect.center);
      }
      actual = await AgentInput.typeText(
        target: target,
        text: text,
        submit: _bool(args, 'submit', false),
      );
    } finally {
      bridge.endSynthetic();
    }
    step.ok = actual != null;
    if (actual == null) {
      step.error = '当前界面没有可编辑的输入框';
      step.errorCode = 'no_text_field';
    }
    step.result = {
      'requested': text,
      'actual': actual,
      'matched': actual == text,
    };
    return _finish(
      step,
      settleMs: _int(options, 'settleMs', 1800),
      slowMs: _int(options, 'slowMs', 500),
      screenshot: _bool(options, 'screenshot', false),
    );
  }

  Future<Map<String, Object?>> _back(Map<String, Object?> options) async {
    final step = _newStep('back', options: options);
    step.stampResolved();
    bridge.beginSynthetic();
    bool handled;
    try {
      handled = await AgentInput.back(() async {
        // A player/source page (or a dialog) lives on the root navigator above
        // the shell's content stack. Pop the topmost route, not the content
        // stack underneath it.
        if (bridge.rootRoutes.names.length > 1) {
          return await bridge.rootRoutes.navigator?.maybePop() ?? false;
        }
        final content = bridge.contentRoutes.navigator?.maybePop();
        if (content != null) return content;
        return await bridge.rootRoutes.navigator?.maybePop() ?? false;
      });
    } finally {
      bridge.endSynthetic();
    }
    step.ok = true;
    step.result = {'popped': handled};
    return _finish(
      step,
      settleMs: _int(options, 'settleMs', 2000),
      slowMs: _int(options, 'slowMs', 700),
      screenshot: _bool(options, 'screenshot', false),
    );
  }

  // ----------------------------------------------------------------- domain

  Future<Map<String, Object?>> _goto(
    Map<String, Object?> args,
    Map<String, Object?> options,
  ) async {
    final page = _str(args, 'page', _str(args, 'route'));
    final tab = args['tab'] ?? args['mobileTab'];
    final probe = AgentProbes.findFor('goto');
    final step = _newStep('goto', options: options);
    step.stampResolved();
    if (probe != null) {
      step.result = {
        'via': 'probe',
        'value': await probe.invoke('goto', {'page': page, 'tab': tab}),
      };
    } else if (tab != null) {
      return _fail(
        'goto',
        null,
        '切换底部 tab 需要当前页注册 AgentProbe(goto)',
        code: 'probe_required',
      );
    } else if (page.isNotEmpty) {
      // The shell listens to this queue and swaps the content page. Desktop
      // sidebar entries and protocol page types both go through it.
      bridge.services.navigator.request(page);
      step.result = {'via': 'navigator', 'value': page};
    } else {
      return _fail('goto', null, '需要 page 或 tab 参数', code: 'bad_args');
    }
    return _finish(
      step,
      settleMs: _int(options, 'settleMs', 3000),
      waitContentMs: _int(options, 'waitContentMs', 0),
      slowMs: _int(options, 'slowMs', 1200),
      expectRoute: true,
      screenshot: _bool(options, 'screenshot', false),
    );
  }

  Future<Map<String, Object?>> _open(
    Map<String, Object?> args,
    Map<String, Object?> options,
  ) async {
    final itemId = _str(args, 'itemId', _str(args, 'detail'));
    final keyword = _str(args, 'keyword', _str(args, 'search'));
    final step = _newStep('open', options: options);
    step.stampResolved();
    if (itemId.isNotEmpty) {
      final api = bridge.controller.sourceApi;
      if (api == null) {
        return _fail('open', null, '当前没有激活的源', code: 'no_source');
      }
      final shell = AgentProbes.findFor('openDetail');
      if (shell != null) {
        // The shell knows its content navigator; opening through it keeps the
        // sidebar and the shell's back stack instead of covering everything.
        step.result = {
          'via': 'shell',
          'value': await shell.invoke('openDetail', {'itemId': itemId}),
        };
      } else {
        final context = bridge.context;
        if (context == null) {
          return _fail('open', null, '界面还没挂载', code: 'no_context');
        }
        final item = await api.detail(itemId);
        unawaited(openDetail(context, api, item));
        step.result = {
          'via': 'openDetail',
          'itemId': itemId,
          'title': item.title,
        };
      }
    } else if (keyword.isNotEmpty) {
      final probe = AgentProbes.findFor('search');
      if (probe == null) {
        return _fail(
          'open',
          null,
          '搜索需要当前页注册 AgentProbe(search)；也可以先 tap 搜索框再 type',
          code: 'probe_required',
        );
      }
      step.result = {
        'via': 'probe',
        'value': await probe.invoke('search', {'keyword': keyword}),
      };
    } else {
      return _fail('open', null, '需要 itemId 或 keyword', code: 'bad_args');
    }
    return _finish(
      step,
      settleMs: _int(options, 'settleMs', 4000),
      waitContentMs: _int(options, 'waitContentMs', 8000),
      slowMs: _int(options, 'slowMs', 2000),
      expectRoute: true,
      screenshot: _bool(options, 'screenshot', false),
    );
  }

  Future<Map<String, Object?>> _player(
    Map<String, Object?> args,
    Map<String, Object?> options,
  ) async {
    AgentProbe? player;
    for (final probe in AgentProbes.all) {
      if (probe.pageType == PageTypes.player) player = probe;
    }
    if (player == null) {
      return _fail('player', null, '播放器还没打开', code: 'no_player');
    }
    final action = _str(args, 'action', _str(args, 'command'));
    if (action.isEmpty) {
      return {
        'ok': true,
        'result': player.describe(),
        'actions': player.actions,
      };
    }
    final step = _newStep('player.$action', options: options);
    step.stampResolved();
    step.result = {
      'via': 'probe',
      'value': await player.invoke(action, args),
    };
    return _finish(
      step,
      settleMs: _int(options, 'settleMs', 1200),
      slowMs: _int(options, 'slowMs', 600),
      screenshot: _bool(options, 'screenshot', false),
    );
  }

  Future<Map<String, Object?>> _command(
    Map<String, Object?> args,
    Map<String, Object?> options,
  ) async {
    final action = _str(args, 'action', _str(args, 'command'));
    if (action.isEmpty) {
      throw const AgentProbeError(
        '需要 action；用 fp_audit 查看当前页支持的动作',
        code: 'bad_args',
      );
    }
    final step = _newStep('command.$action', options: options);
    step.stampResolved();
    step.result = {
      'via': 'probe',
      'page': AgentProbes.current?.pageType ?? '',
      'value': await AgentProbes.invoke(action, args),
    };
    return _finish(
      step,
      settleMs: _int(options, 'settleMs', 1500),
      waitContentMs: _int(options, 'waitContentMs', 0),
      slowMs: _int(options, 'slowMs', 1000),
      screenshot: _bool(options, 'screenshot', false),
    );
  }

  Future<Map<String, Object?>> _set(
    Map<String, Object?> args,
    Map<String, Object?> options,
  ) async {
    final step = _newStep('set', options: options);
    step.stampResolved();
    final window = args['window'];
    if (window is Map) {
      final width = (window['width'] is num)
          ? (window['width'] as num).toDouble()
          : 0.0;
      final height = (window['height'] is num)
          ? (window['height'] as num).toDouble()
          : 0.0;
      if (width <= 0 || height <= 0) {
        if (window['activate'] == true) {
          await WindowControls.activate();
          step.result = {'activated': true, 'actual': bridge.state()['window']};
        } else {
          return _fail('set', null, 'window 需要 width/height', code: 'bad_args');
        }
      } else {
        await WindowControls.setSize(width, height);
        if (window['activate'] == true) {
          await WindowControls.activate();
        }
        step.result = {
          'window': {'width': width, 'height': height},
          'actual': bridge.state()['window'],
        };
      }
    } else {
      final key = _str(args, 'setting', _str(args, 'key'));
      final value = args['value'];
      final settings = bridge.controller.settings;
      AppSettings next;
      switch (key) {
        case 'themeMode':
          next = settings.copyWith(themeMode: _themeMode(value));
        case 'defaultQuality':
          next = settings.copyWith(defaultQuality: value?.toString());
        case 'autoPlayNext':
          next = settings.copyWith(autoPlayNext: _boolValue(value));
        case 'rememberProgress':
          next = settings.copyWith(rememberProgress: _boolValue(value));
        case 'preloadAhead':
          next = settings.copyWith(preloadAhead: _intValue(value));
        case 'danmakuRows':
          next = settings.copyWith(danmakuRows: _intValue(value));
        case 'danmakuOpacity':
          next = settings.copyWith(danmakuOpacity: _doubleValue(value));
        case 'danmakuFontSize':
          next = settings.copyWith(danmakuFontSize: _doubleValue(value));
        case 'danmakuSpeed':
          next = settings.copyWith(danmakuSpeed: _doubleValue(value));
        case 'danmakuHideDuplicate':
          next = settings.copyWith(danmakuHideDuplicate: _boolValue(value));
        case 'danmakuAntiOcclusion':
          next = settings.copyWith(danmakuAntiOcclusion: _boolValue(value));
        case 'diagnosticLogging':
          next = settings.copyWith(diagnosticLogging: _boolValue(value));
        case 'playerKernel':
          next = settings.copyWith(playerKernel: _kernel(value));
        case 'startPage':
          next = settings.copyWith(startPage: _startPage(value));
        default:
          step.ok = false;
          step.error = '未知设置项 "$key"';
          step.errorCode = 'unknown_setting';
          step.result = {
            'supported': [
              'themeMode',
              'defaultQuality',
              'autoPlayNext',
              'rememberProgress',
              'preloadAhead',
              'danmakuRows',
              'danmakuOpacity',
              'danmakuFontSize',
              'danmakuSpeed',
              'danmakuHideDuplicate',
              'danmakuAntiOcclusion',
              'diagnosticLogging',
              'playerKernel',
              'startPage',
            ],
          };
          return _finish(step, settleMs: 400, slowMs: 0);
      }
      await bridge.controller.updateSettings(next);
      step.result = {'setting': key, 'value': value};
    }
    return _finish(
      step,
      settleMs: _int(options, 'settleMs', 800),
      slowMs: _int(options, 'slowMs', 400),
      screenshot: _bool(options, 'screenshot', false),
    );
  }

  // ------------------------------------------------------------------- wait

  Future<Map<String, Object?>> wait(Map<String, Object?> args) async {
    final condition = _str(args, 'for', _str(args, 'condition', 'quiet'));
    final value = _str(args, 'value', _str(args, 'page'));
    final timeout = _int(args, 'timeoutMs', 8000);
    final start = DateTime.now().millisecondsSinceEpoch;
    final errorsBefore = AgentEvents.instance
        .since(0, limit: 500, kinds: {'error'})
        .length;
    var satisfied = false;
    switch (condition) {
      case 'page':
        satisfied = await agentWaitFor(
          () => bridge.pageTypeOf(bridge.context) == value,
          timeoutMs: timeout,
        );
      case 'route':
        satisfied = await agentWaitFor(
          () =>
              bridge.rootRoutes.names.contains(value) ||
              bridge.contentRoutes.names.contains(value),
          timeoutMs: timeout,
        );
      case 'text':
        satisfied = await _waitText(value, timeout);
      case 'playerReady':
        satisfied = await agentWaitFor(
          () => _probeValue('ready') == true,
          timeoutMs: timeout,
        );
      case 'player':
        satisfied = await agentWaitFor(
          () => _probeValue(value) == true || _probeValue('state') == value,
          timeoutMs: timeout,
        );
      case 'error':
        satisfied = await agentWaitFor(
          () => AgentEvents.instance
                  .since(0, limit: 500, kinds: {'error'})
                  .length >
              errorsBefore,
          timeoutMs: timeout,
        );
      case 'probe':
        final key = _str(args, 'key');
        satisfied = await agentWaitFor(
          () => '${_probeValue(key)}' == value,
          timeoutMs: timeout,
        );
      case 'quiet':
      default:
        final waited = await agentWaitSettled(maxMs: timeout);
        satisfied = !SchedulerBinding.instance.hasScheduledFrame ||
            waited < timeout;
    }
    final waitedMs = DateTime.now().millisecondsSinceEpoch - start;
    final step = AgentStep(
      id: _nextStepId(),
      action: 'wait.$condition',
      options: args,
    )..stampResolved();
    step.ok = satisfied;
    step.stampPointer();
    step.stampSettled();
    step.stampEnded();
    step.result = {
      'condition': condition,
      'value': value,
      'waitedMs': waitedMs,
      'satisfied': satisfied,
      'page': bridge.pageTypeOf(bridge.context),
    };
    step.verdict = satisfied ? (waitedMs > timeout ? 'slow' : 'smooth') : 'timeout';
    if (!satisfied) {
      step.error = '等待 $condition ${value.isEmpty ? '' : '"$value"'} 超时';
      step.errorCode = 'timeout';
    }
    final json = step.toJson();
    await bridge.run?.append(json);
    return {'ok': satisfied, 'step': json, 'result': step.result};
  }

  Future<bool> _waitText(String value, int timeoutMs) async {
    final start = DateTime.now().millisecondsSinceEpoch;
    while (DateTime.now().millisecondsSinceEpoch - start < timeoutMs) {
      final snapshot = bridge.tree();
      for (final element in snapshot.elements) {
        if (element.label.contains(value) || element.text.contains(value)) {
          return true;
        }
      }
      await Future<void>.delayed(const Duration(milliseconds: 100));
    }
    return false;
  }

  Object? _probeValue(String key) {
    final probe = AgentProbes.current;
    if (probe == null || key.isEmpty) return null;
    try {
      return probe.describe()[key];
    } on Object {
      return null;
    }
  }

  // ------------------------------------------------------------------ batch

  Future<Map<String, Object?>> batch(List<Object?> steps) async {
    if (steps.isEmpty) {
      return {
        'ok': false,
        'error': {'message': 'batch 需要 steps 数组', 'code': 'bad_args'},
      };
    }
    final reports = <Map<String, Object?>>[];
    var ok = true;
    var totalMs = 0;
    for (final raw in steps) {
      if (raw is! Map) continue;
      final tool = (raw['tool'] ?? '').toString();
      final args = _map(raw['args']);
      final options = _map(raw['options']);
      final result = await invoke(tool, args, options: options);
      reports.add(result);
      if (result['ok'] != true) ok = false;
      final step = result['step'];
      if (step is Map) {
        final timings = step['timings'];
        if (timings is Map && timings['totalMs'] is int) {
          totalMs += timings['totalMs'] as int;
        }
      }
    }
    return {
      'ok': ok,
      'steps': reports,
      'summary': {
        'count': reports.length,
        'totalMs': totalMs,
        'failed': reports.where((r) => r['ok'] != true).length,
      },
    };
  }

  // --------------------------------------------------------------- internals

  AgentStep _newStep(
    String action, {
    AgentSelector? selector,
    Map<String, Object?> options = const {},
  }) {
    return AgentStep(
      id: _nextStepId(),
      action: action,
      selector: selector,
      options: options,
    );
  }

  String _nextStepId() => 's${(++_stepSeq).toString().padLeft(4, '0')}';

  Future<Map<String, Object?>> _finish(
    AgentStep step, {
    required int settleMs,
    int waitContentMs = 0,
    int slowMs = 800,
    bool expectRoute = false,
    bool screenshot = false,
  }) async {
    Map<String, Object?> json;
    if (!step.ok) {
      step.stampEnded();
      step.verdict = 'error';
      json = step.toJson();
      await bridge.run?.append(json);
    } else {
      json = await bridge.finishStep(
        step,
        settleMs: settleMs,
        waitContentMs: waitContentMs,
        slowMs: slowMs,
        expectRoute: expectRoute,
        afterSettle: screenshot
            ? () async {
                final png = await bridge.screenshot();
                if (png == null) return;
                final path = await bridge.run?.saveScreenshot(step.id, png);
                if (path != null) step.screenshotPaths = {'after': path};
              }
            : null,
      );
    }
    return {
      'ok': step.ok,
      'step': json,
      'result': step.result,
      if (!step.ok)
        'error': {
          'message': step.error ?? 'action failed',
          if (step.errorCode != null) 'code': step.errorCode,
        },
    };
  }

  Future<Map<String, Object?>> _fail(
    String action,
    AgentSelector? selector,
    String message, {
    String code = 'failed',
    StackTrace? stack,
  }) async {
    final step = _newStep(action, selector: selector)
      ..ok = false
      ..error = message
      ..errorCode = code
      ..verdict = 'error';
    step.stampEnded();
    final json = step.toJson();
    if (stack != null) json['stack'] = stack.toString().split('\n').take(8).join('\n');
    await bridge.run?.append(json);
    return {
      'ok': false,
      'step': json,
      'error': {'message': message, 'code': code},
    };
  }

  String _labels(AgentTreeSnapshot snapshot) {
    final labels = <String>[];
    for (final element in snapshot.elements) {
      final text = element.id.isNotEmpty
          ? '#${element.id}'
          : (element.display.isEmpty ? element.role : element.display);
      if (text.isNotEmpty) labels.add(text);
      if (labels.length >= 12) break;
    }
    return labels.join(', ');
  }

  static Map<String, Object?> _map(Object? value) =>
      value is Map ? Map<String, Object?>.from(value) : const {};

  static List<Object?> _list(Object? value) =>
      value is List ? List<Object?>.from(value) : const [];

  static String _str(Map<String, Object?> args, String key, [String fallback = '']) {
    final value = args[key];
    if (value == null) return fallback;
    return value.toString();
  }

  static int _int(Map<String, Object?> args, String key, int fallback) {
    final value = args[key];
    if (value is int) return value;
    if (value is num) return value.toInt();
    return int.tryParse(value?.toString() ?? '') ?? fallback;
  }

  static double _double(Map<String, Object?> args, String key, double fallback) {
    final value = args[key];
    if (value is num) return value.toDouble();
    return double.tryParse(value?.toString() ?? '') ?? fallback;
  }

  static bool _bool(Map<String, Object?> args, String key, bool fallback) {
    final value = args[key];
    if (value is bool) return value;
    if (value == null) return fallback;
    return value.toString() == 'true' || value.toString() == '1';
  }

  static bool _boolValue(Object? value) =>
      value is bool ? value : value?.toString() == 'true';

  static int _intValue(Object? value) {
    if (value is int) return value;
    if (value is num) return value.toInt();
    return int.tryParse(value?.toString() ?? '') ?? 0;
  }

  static double _doubleValue(Object? value) {
    if (value is num) return value.toDouble();
    return double.tryParse(value?.toString() ?? '') ?? 0;
  }

  static ThemeMode _themeMode(Object? value) {
    final name = value?.toString() ?? '';
    return ThemeMode.values.firstWhere(
      (mode) => mode.name == name,
      orElse: () => ThemeMode.system,
    );
  }

  static PlayerKernel _kernel(Object? value) {
    final name = value?.toString() ?? '';
    return PlayerKernel.values.firstWhere(
      (kernel) => kernel.name == name,
      orElse: () => PlayerKernel.auto,
    );
  }

  static StartPage _startPage(Object? value) {
    final name = value?.toString() ?? '';
    return StartPage.values.firstWhere(
      (page) => page.name == name,
      orElse: () => StartPage.lastLocation,
    );
  }

  static String _base64(List<int> bytes) =>
      base64Encode(bytes);
}

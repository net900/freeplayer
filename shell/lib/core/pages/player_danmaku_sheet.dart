import 'dart:math' as math;

import 'package:flutter/material.dart';

import '../../app/app_scope.dart';
import '../gateway/gateway_errors.dart';
import '../gateway/source_api.dart';
import '../settings/settings.dart';
import '../sp/emoji.dart';
import '../sp/models.dart';
import '../theme/tokens.dart';
import '../widgets/film.dart';
import 'login_sheet.dart';

/// 弹幕列表 + 发送 + 点赞. Danmaku needs the logged-in account; the sheet
/// offers a login action instead of failing silently.
Future<void> showDanmakuSheet(
  BuildContext context, {
  required SourceApi api,
  required String itemId,
  required String episodeId,
  required int positionSec,
  required int durationSec,
  required List<DanmakuLine> lines,
  required VoidCallback onChanged,
  required void Function(DanmakuLine line) onSent,
  required bool enabled,
  required ValueChanged<bool> onToggleEnabled,
}) {
  return showModalBottomSheet<void>(
    context: context,
    isScrollControlled: true,
    backgroundColor: Colors.transparent,
    barrierColor: const Color(0x99000000),
    builder: (sheetContext) => DanmakuSheet(
      api: api,
      itemId: itemId,
      episodeId: episodeId,
      positionSec: positionSec,
      durationSec: durationSec,
      initial: lines,
      onChanged: onChanged,
      onSent: onSent,
      enabled: enabled,
      onToggleEnabled: onToggleEnabled,
    ),
  );
}


/// The sheet always sits over the picture, so it is always the dark register:
/// a smoked panel with porcelain text and one accent. A light sheet over a
/// dark player read as a system dialog pasted on top.
abstract final class _Ink {
  static const Color bg = Color(0xFF15171B);
  static const Color panel = Color(0xFF1E2126);
  static const Color line = Color(0x14FFFFFF);
  static const Color text = Color(0xFFF3F1EC);
  static const Color dim = Color(0xFFA6A29A);
  static const Color faint = Color(0xFF7B7872);
  static const Color accent = Color(0xFFE2543C);
  static const Color onAccent = Color(0xFF1A0B08);
}

class DanmakuSheet extends StatefulWidget {
  const DanmakuSheet({
    super.key,
    required this.api,
    required this.itemId,
    required this.episodeId,
    required this.positionSec,
    required this.durationSec,
    required this.initial,
    required this.onChanged,
    required this.onSent,
    required this.enabled,
    required this.onToggleEnabled,
  });

  final SourceApi api;
  final String itemId;
  final String episodeId;
  final int positionSec;
  final int durationSec;
  final List<DanmakuLine> initial;
  final VoidCallback onChanged;
  final void Function(DanmakuLine line) onSent;

  /// Whether the overlay is drawn over the picture. Kept in the player, so
  /// this sheet is the single place that owns 弹幕设置.
  final bool enabled;
  final ValueChanged<bool> onToggleEnabled;

  @override
  State<DanmakuSheet> createState() => _DanmakuSheetState();
}

class _DanmakuSheetState extends State<DanmakuSheet> {
  final TextEditingController _input = TextEditingController();
  late List<DanmakuLine> _lines;
  bool _loading = true;
  bool _sending = false;
  String? _notice;
  String? _error;
  bool _needsLogin = false;
  int _tab = 0;
  // Sent danmaku are queued for review upstream: add() returns an id but the
  // list does not contain it yet. Keep our own copy so the send is visible.
  final List<DanmakuLine> _pending = [];

  @override
  void initState() {
    super.initState();
    _lines = [...widget.initial];
    _load();
  }

  @override
  void dispose() {
    _input.dispose();
    super.dispose();
  }

  Future<void> _load() async {
    setState(() {
      _loading = true;
      _error = null;
    });
    try {
      final page = await widget.api.danmaku(
        itemId: widget.itemId,
        episodeId: widget.episodeId,
        offsetSec: widget.positionSec,
        // The upstream returns an empty packet when the duration is 0; a
        // default window length still yields the current 30s slice.
        durationSec: widget.durationSec > 0 ? widget.durationSec : 180,
      );
      if (!mounted) return;
      setState(() {
        final ids = page.items.map((line) => line.id).toSet();
        _lines = [
          ...page.items,
          ..._pending.where((line) => !ids.contains(line.id)),
        ];
        _loading = false;
        _needsLogin = false;
      });
    } on Object catch (error) {
      if (!mounted) return;
      setState(() {
        _loading = false;
        _error = describeGatewayError(error);
        _needsLogin =
            error is SpException && error.code == SpErrorCode.unauthorized;
      });
    }
  }

  Future<void> _send() async {
    final text = _input.text.trim();
    if (text.isEmpty || _sending) return;
    setState(() {
      _sending = true;
      _error = null;
    });
    try {
      final id = await widget.api.sendDanmaku(
        itemId: widget.itemId,
        episodeId: widget.episodeId,
        text: text,
        offsetSec: widget.positionSec,
      );
      if (!mounted) return;
      final local = DanmakuLine(
        id: id,
        time: widget.positionSec.toDouble(),
        text: text,
        userName: '我',
      );
      _input.clear();
      setState(() {
        _sending = false;
        _notice = '已发送，审核通过后所有人可见';
        _pending.insert(0, local);
        _lines = [local, ..._lines];
      });
      widget.onSent(local);
      widget.onChanged();
      await _load();
    } on Object catch (error) {
      if (!mounted) return;
      setState(() {
        _sending = false;
        _error = describeGatewayError(error);
        _needsLogin =
            error is SpException && error.code == SpErrorCode.unauthorized;
      });
    }
  }

  Future<void> _login() async {
    final ok = await showLoginSheet(context, api: widget.api);
    if (!mounted || !ok) return;
    await _load();
  }

  @override
  Widget build(BuildContext context) {
    final viewInsets = MediaQuery.viewInsetsOf(context).bottom;
    final height = math.min(
      MediaQuery.sizeOf(context).height * 0.74,
      680.0,
    );
    return Padding(
      padding: EdgeInsets.only(bottom: viewInsets),
      child: Container(
        height: height,
        decoration: const BoxDecoration(
          color: _Ink.bg,
          borderRadius: BorderRadius.vertical(top: Radius.circular(22)),
          border: Border(top: BorderSide(color: Color(0x1FFFFFFF))),
        ),
        child: SafeArea(
          top: false,
          child: Column(
            children: [
              // Grabber: the sheet reads as pulled up, not as a page.
              Container(
                width: 38,
                height: 4,
                margin: const EdgeInsets.only(top: 10, bottom: 14),
                decoration: BoxDecoration(
                  color: const Color(0x33FFFFFF),
                  borderRadius: BorderRadius.circular(2),
                ),
              ),
              Padding(
                padding: const EdgeInsets.fromLTRB(20, 0, 10, 0),
                child: Row(
                  children: [
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          Text(
                            '弹幕设置',
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: Film.display(
                              21,
                              color: _Ink.text,
                              height: 1.1,
                              letterSpacing: -0.3,
                            ),
                          ),
                          const SizedBox(height: 3),
                          Text(
                            widget.enabled
                                ? '${_lines.length} 条 · 正在显示'
                                : '${_lines.length} 条 · 已关闭',
                            style: const TextStyle(
                              color: _Ink.faint,
                              fontSize: 11.5,
                            ),
                          ),
                        ],
                      ),
                    ),
                    _EnabledSwitch(
                      value: widget.enabled,
                      onChanged: widget.onToggleEnabled,
                    ),
                    IconButton(
                      onPressed: () => Navigator.of(context).pop(),
                      icon: const Icon(Icons.close_rounded, size: 20),
                      color: _Ink.dim,
                    ),
                  ],
                ),
              ),
              const SizedBox(height: 10),
              _tabs(),
              if (_tab == 0 && _needsLogin) _loginRow(),
              if (_tab == 0 && _error != null && !_needsLogin)
                Padding(
                  padding: const EdgeInsets.fromLTRB(20, 10, 20, 0),
                  child: Text(
                    _error!,
                    style: const TextStyle(color: _Ink.accent, fontSize: 12),
                  ),
                ),
              Expanded(
                child: _tab == 0
                    ? _body()
                    // The sliders write settings; without a listener the
                    // readouts and thumb positions never refresh.
                    : ListenableBuilder(
                        listenable: AppScope.controllerOf(context),
                        builder: (context, _) => _settings(context),
                      ),
              ),
              if (_tab == 0) _composer(),
            ],
          ),
        ),
      ),
    );
  }

  Widget _tabs() {
    Widget item(int index, String label) {
      final active = _tab == index;
      return Expanded(
        child: GestureDetector(
          behavior: HitTestBehavior.opaque,
          onTap: () => setState(() => _tab = index),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Padding(
                padding: const EdgeInsets.symmetric(vertical: 9),
                child: Text(
                  label,
                  style: TextStyle(
                    color: active ? _Ink.text : _Ink.faint,
                    fontSize: 13,
                    fontWeight: active ? FontWeight.w700 : FontWeight.w500,
                    letterSpacing: 0.2,
                  ),
                ),
              ),
              AnimatedContainer(
                duration: AppDuration.micro,
                height: 2,
                width: active ? 34 : 0,
                color: _Ink.accent,
              ),
            ],
          ),
        ),
      );
    }

    return Container(
      decoration: const BoxDecoration(
        border: Border(bottom: BorderSide(color: _Ink.line)),
      ),
      padding: const EdgeInsets.symmetric(horizontal: 20),
      child: Row(
        children: [
          item(0, '弹幕列表'),
          item(1, '显示设置'),
        ],
      ),
    );
  }

  Widget _loginRow() {
    return Container(
      margin: const EdgeInsets.fromLTRB(20, 12, 20, 0),
      padding: const EdgeInsets.fromLTRB(14, 10, 8, 10),
      decoration: BoxDecoration(
        color: _Ink.panel,
        borderRadius: BorderRadius.circular(10),
        border: Border.all(color: _Ink.line),
      ),
      child: Row(
        children: [
          const Expanded(
            child: Text(
              '登录后可查看和发送弹幕',
              style: TextStyle(color: _Ink.dim, fontSize: 12),
            ),
          ),
          TextButton(
            onPressed: _login,
            style: TextButton.styleFrom(foregroundColor: _Ink.accent),
            child: const Text('登录'),
          ),
        ],
      ),
    );
  }

  Widget _body() {
    if (_loading && _lines.isEmpty) {
      return const Center(
        child: SizedBox(
          width: 22,
          height: 22,
          child: CircularProgressIndicator(strokeWidth: 2, color: _Ink.dim),
        ),
      );
    }
    if (_lines.isEmpty) {
      return Center(
        child: Text(
          _needsLogin ? '登录后显示弹幕' : '这一集还没有弹幕',
          style: const TextStyle(color: _Ink.faint, fontSize: 12.5),
        ),
      );
    }
    final sorted = [..._lines]..sort((a, b) => a.time.compareTo(b.time));
    return ListView.builder(
      padding: const EdgeInsets.fromLTRB(20, 4, 20, 8),
      itemCount: sorted.length,
      itemBuilder: (context, index) {
        final line = sorted[index];
        return Container(
          padding: const EdgeInsets.symmetric(vertical: 10),
          decoration: const BoxDecoration(
            border: Border(bottom: BorderSide(color: _Ink.line)),
          ),
          child: Row(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              SizedBox(
                width: 44,
                child: Padding(
                  padding: const EdgeInsets.only(top: 1),
                  child: Text(
                    _format(line.time),
                    style: const TextStyle(
                      color: _Ink.faint,
                      fontSize: 10.5,
                      fontFamily: 'Consolas',
                      fontFeatures: [FontFeature.tabularFigures()],
                    ),
                  ),
                ),
              ),
              Expanded(
                child: Text(
                  renderEmoji(line.text),
                  style: const TextStyle(
                    color: _Ink.text,
                    fontSize: 13.5,
                    height: 1.45,
                  ),
                ),
              ),
            ],
          ),
        );
      },
    );
  }

  Widget _settings(BuildContext context) {
    final controller = AppScope.controllerOf(context);
    final settings = controller.settings;
    void save(AppSettings next) {
      controller.updateSettings(next);
    }

    Widget slider({
      required String label,
      required String value,
      required double min,
      required double max,
      required double current,
      required ValueChanged<double> onChanged,
    }) {
      return Padding(
        padding: const EdgeInsets.fromLTRB(20, 12, 20, 4),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Text(
                  label,
                  style: const TextStyle(color: _Ink.text, fontSize: 13),
                ),
                const Spacer(),
                Text(
                  value,
                  style: const TextStyle(
                    color: _Ink.faint,
                    fontSize: 11.5,
                    fontFeatures: [FontFeature.tabularFigures()],
                  ),
                ),
              ],
            ),
            SliderTheme(
              data: SliderThemeData(
                trackHeight: 2,
                activeTrackColor: _Ink.accent,
                inactiveTrackColor: Color(0x33FFFFFF),
                thumbColor: _Ink.text,
                overlayShape: SliderComponentShape.noOverlay,
                thumbShape: RoundSliderThumbShape(enabledThumbRadius: 5),
              ),
              child: Slider(
                value: current.clamp(min, max),
                min: min,
                max: max,
                onChanged: onChanged,
              ),
            ),
          ],
        ),
      );
    }

    Widget switchRow({
      required String label,
      required String hint,
      required bool value,
      required ValueChanged<bool> onChanged,
    }) {
      return Padding(
        padding: const EdgeInsets.fromLTRB(20, 10, 14, 10),
        child: Row(
          children: [
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    label,
                    style: const TextStyle(color: _Ink.text, fontSize: 13),
                  ),
                  const SizedBox(height: 2),
                  Text(
                    hint,
                    style: const TextStyle(color: _Ink.faint, fontSize: 10.5),
                  ),
                ],
              ),
            ),
            _EnabledSwitch(value: value, onChanged: onChanged),
          ],
        ),
      );
    }

    return ListView(
      padding: const EdgeInsets.only(top: 6, bottom: 20),
      children: [
        slider(
          label: '字体大小',
          value: '${settings.danmakuFontSize.round()}',
          min: 12,
          max: 28,
          current: settings.danmakuFontSize,
          onChanged: (value) => save(
            settings.copyWith(danmakuFontSize: value.roundToDouble()),
          ),
        ),
        slider(
          label: '不透明度',
          value: '${(settings.danmakuOpacity * 100).round()}%',
          min: 0.25,
          max: 1,
          current: settings.danmakuOpacity,
          onChanged: (value) => save(settings.copyWith(danmakuOpacity: value)),
        ),
        slider(
          label: '弹幕速度',
          value: '${settings.danmakuSpeed.toStringAsFixed(1)}x',
          min: 0.5,
          max: 2.5,
          current: settings.danmakuSpeed,
          onChanged: (value) => save(settings.copyWith(danmakuSpeed: value)),
        ),
        slider(
          label: '显示行数',
          value:
              settings.danmakuRows == 0 ? '自动' : '${settings.danmakuRows} 行',
          min: 0,
          max: 12,
          current: settings.danmakuRows.toDouble(),
          onChanged: (value) {
            final rows = value.round();
            save(settings.copyWith(danmakuRows: rows == 1 ? 2 : rows));
          },
        ),
        slider(
          label: '弹幕密度',
          value: '${(settings.danmakuDensity * 100).round()}%',
          min: 0.3,
          max: 1,
          current: settings.danmakuDensity,
          onChanged: (value) => save(settings.copyWith(danmakuDensity: value)),
        ),
        const SizedBox(height: 4),
        switchRow(
          label: '隐藏重复弹幕',
          hint: '20 秒内相同内容只显示一次',
          value: settings.danmakuHideDuplicate,
          onChanged: (value) =>
              save(settings.copyWith(danmakuHideDuplicate: value)),
        ),
        switchRow(
          label: '智能防遮挡',
          hint: '避开顶部标题和底部字幕/控制条',
          value: settings.danmakuAntiOcclusion,
          onChanged: (value) =>
              save(settings.copyWith(danmakuAntiOcclusion: value)),
        ),
        Padding(
          padding: const EdgeInsets.fromLTRB(12, 6, 20, 0),
          child: Align(
            alignment: Alignment.centerLeft,
            child: TextButton.icon(
              onPressed: () {
                const defaults =
                    AppSettings(clientId: '', downloadDirectory: '');
                save(settings.copyWith(
                  danmakuFontSize: defaults.danmakuFontSize,
                  danmakuOpacity: defaults.danmakuOpacity,
                  danmakuSpeed: defaults.danmakuSpeed,
                  danmakuRows: defaults.danmakuRows,
                  danmakuDensity: defaults.danmakuDensity,
                  danmakuHideDuplicate: defaults.danmakuHideDuplicate,
                  danmakuAntiOcclusion: defaults.danmakuAntiOcclusion,
                ));
              },
              style: TextButton.styleFrom(foregroundColor: _Ink.dim),
              icon: const Icon(Icons.restart_alt_rounded, size: 17),
              label: const Text('恢复默认'),
            ),
          ),
        ),
      ],
    );
  }

  Widget _composer() {
    final body = Container(
      padding: const EdgeInsets.fromLTRB(20, 10, 20, 10),
      decoration: const BoxDecoration(
        border: Border(top: BorderSide(color: _Ink.line)),
      ),
      child: Row(
        children: [
          Expanded(
            child: TextField(
              controller: _input,
              style: const TextStyle(color: _Ink.text, fontSize: 13),
              maxLength: 60,
              cursorColor: _Ink.accent,
              decoration: InputDecoration(
                counterText: '',
                hintText: '在 ${_format(widget.positionSec.toDouble())} 发一条弹幕…',
                hintStyle: const TextStyle(color: _Ink.faint, fontSize: 12.5),
                filled: true,
                fillColor: _Ink.panel,
                isDense: true,
                contentPadding: const EdgeInsets.symmetric(
                  horizontal: 14,
                  vertical: 11,
                ),
                border: OutlineInputBorder(
                  borderRadius: BorderRadius.circular(10),
                  borderSide: BorderSide.none,
                ),
              ),
              onSubmitted: (_) => _send(),
            ),
          ),
          const SizedBox(width: 8),
          FilledButton(
            onPressed: _sending ? null : _send,
            style: FilledButton.styleFrom(
              backgroundColor: _Ink.accent,
              foregroundColor: _Ink.onAccent,
              padding: const EdgeInsets.symmetric(horizontal: 18, vertical: 12),
              minimumSize: const Size(0, 40),
              shape: RoundedRectangleBorder(
                borderRadius: BorderRadius.circular(10),
              ),
              textStyle: const TextStyle(
                fontSize: 13,
                fontWeight: FontWeight.w700,
              ),
            ),
            child: _sending
                ? const SizedBox(
                    width: 14,
                    height: 14,
                    child: CircularProgressIndicator(
                      strokeWidth: 2,
                      color: _Ink.onAccent,
                    ),
                  )
                : const Text('发送'),
          ),
        ],
      ),
    );
    if (_notice == null) return body;
    return Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        Padding(
          padding: const EdgeInsets.only(top: 4),
          child: Text(
            _notice!,
            style: const TextStyle(fontSize: 10.5, color: _Ink.faint),
          ),
        ),
        body,
      ],
    );
  }

  static String _format(double seconds) {
    final total = seconds.round();
    final m = total ~/ 60;
    final s = total % 60;
    return '$m:${s.toString().padLeft(2, '0')}';
  }
}


/// The one switch shape in the sheet: a 46 x 28 smoked track that turns the
/// accent when on. Material's Switch is 60 px wide and crowds a header row.
class _EnabledSwitch extends StatelessWidget {
  const _EnabledSwitch({required this.value, required this.onChanged});

  final bool value;
  final ValueChanged<bool> onChanged;

  @override
  Widget build(BuildContext context) {
    return GestureDetector(
      behavior: HitTestBehavior.opaque,
      onTap: () => onChanged(!value),
      child: AnimatedContainer(
        duration: AppDuration.micro,
        curve: AppDuration.ease,
        width: 46,
        height: 28,
        padding: const EdgeInsets.all(3),
        decoration: BoxDecoration(
          color: value ? _Ink.accent : const Color(0x1FFFFFFF),
          borderRadius: BorderRadius.circular(999),
          border: Border.all(
            color: value ? _Ink.accent : const Color(0x2EFFFFFF),
          ),
        ),
        child: AnimatedAlign(
          duration: AppDuration.micro,
          curve: AppDuration.ease,
          alignment: value ? Alignment.centerRight : Alignment.centerLeft,
          child: const DecoratedBox(
            decoration: BoxDecoration(
              color: Color(0xFFF3F1EC),
              shape: BoxShape.circle,
            ),
            child: SizedBox(width: 22, height: 22),
          ),
        ),
      ),
    );
  }
}

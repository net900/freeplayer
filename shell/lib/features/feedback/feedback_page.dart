import 'dart:convert';
import 'dart:io';

import 'package:flutter/material.dart';

import '../../app/app_config.dart';
import '../../core/agent_bridge/agent_probe.dart';
import '../../core/platform/android_host.dart';
import '../../core/platform/platform.dart';
import '../../core/theme/app_theme.dart';
import '../../core/theme/tokens.dart';
import '../../core/widgets/film.dart';
import '../../l10n/strings.dart';

/// 问题反馈: one text box plus the three facts we are allowed to attach —
/// device model, platform and app version. Nothing else is collected, and the
/// page says so.
class FeedbackPage extends StatefulWidget {
  const FeedbackPage({super.key});

  @override
  State<FeedbackPage> createState() => _FeedbackPageState();
}

class _FeedbackPageState extends State<FeedbackPage> {
  final TextEditingController _text = TextEditingController();
  String _device = '';
  bool _sending = false;
  bool _sent = false;
  String _error = '';
  bool _canResend = true;

  @override
  void initState() {
    super.initState();
    _text.addListener(_onText);
    _loadDevice();
  }

  void _onText() {
    final can = _text.text.trim().isNotEmpty && !_sending;
    if (can != _canResend) setState(() => _canResend = can);
  }

  Future<void> _loadDevice() async {
    var device = '';
    if (isAndroidPlatform) {
      device = await AndroidHost.deviceModel();
    }
    if (!mounted) return;
    setState(() => _device = device);
  }

  String get _platform {
    if (isAndroidPlatform) return 'android';
    if (Platform.isWindows) return 'windows';
    if (Platform.isMacOS) return 'macos';
    if (Platform.isLinux) return 'linux';
    return Platform.operatingSystem;
  }

  Future<void> _submit() async {
    if (_sending) return;
    final text = _text.text.trim();
    if (text.isEmpty) return;
    FocusScope.of(context).unfocus();
    setState(() {
      _sending = true;
      _error = '';
      _sent = false;
    });
    try {
      final client = HttpClient()..connectionTimeout = const Duration(seconds: 10);
      try {
        final request = await client.postUrl(Uri.parse(feedbackEndpoint));
        request.headers.contentType = ContentType.json;
        request.write(jsonEncode({
          'message': text.length > 2000 ? text.substring(0, 2000) : text,
          'platform': _platform,
          'device': _device,
          'version': appVersion,
        }));
        final response = await request.close().timeout(const Duration(seconds: 15));
        final body = await response.transform(utf8.decoder).join();
        if (response.statusCode != 200) {
          throw HttpException('HTTP ${response.statusCode}');
        }
        final decoded = body.isEmpty ? null : jsonDecode(body);
        if (decoded is Map && decoded['ok'] == true) {
          if (!mounted) return;
          setState(() {
            _sent = true;
            _sending = false;
            _text.clear();
          });
        } else {
          throw const HttpException('服务器没有确认收到');
        }
      } finally {
        client.close(force: true);
      }
    } on Object catch (error) {
      if (!mounted) return;
      setState(() {
        _sending = false;
        _error = '发送失败：$error';
      });
    }
  }

  @override
  void dispose() {
    _text.removeListener(_onText);
    _text.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final tokens = AppTokens.of(context);
    final deviceLabel = _device.isEmpty ? '未知设备' : _device;
    return FilmTheme(
      child: SafeArea(
        child: Padding(
          padding: const EdgeInsets.fromLTRB(
            AppSpacing.x4,
            AppSpacing.x3,
            AppSpacing.x4,
            AppSpacing.x3,
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  Text(
                    '问题反馈',
                    style: Film.mono(
                      10,
                      color: tokens.colors.text2,
                      weight: FontWeight.w700,
                    ).copyWith(letterSpacing: 1.2),
                  ),
                  const Spacer(),
                  if (Navigator.of(context).canPop())
                    IconButton(
                      tooltip: AppStrings.back,
                      onPressed: () => Navigator.of(context).maybePop(),
                      icon: Icon(
                        Icons.close_rounded,
                        size: 18,
                        color: tokens.colors.text3,
                      ),
                    ),
                ],
              ),
              const SizedBox(height: AppSpacing.x2),
              Text(
                '只上传你填写的问题、设备型号和软件版本，不收集其他信息。',
                style: Film.mono(9, color: tokens.colors.text3),
              ),
              const SizedBox(height: AppSpacing.x3),
              Expanded(
                child: Container(
                  decoration: BoxDecoration(
                    border: Border.all(color: tokens.colors.border),
                    borderRadius: BorderRadius.circular(AppRadius.md),
                    color: tokens.colors.surface.withValues(alpha: 0.6),
                  ),
                  padding: const EdgeInsets.symmetric(
                    horizontal: AppSpacing.x3,
                    vertical: AppSpacing.x2,
                  ),
                  child: TextField(
                    controller: _text,
                    maxLines: null,
                    expands: true,
                    maxLength: 2000,
                    textAlignVertical: TextAlignVertical.top,
                    style: TextStyle(
                      color: tokens.colors.text,
                      fontSize: AppFontSize.body,
                      height: 1.5,
                    ),
                    cursorColor: tokens.colors.accent,
                    decoration: InputDecoration(
                      border: InputBorder.none,
                      counterStyle: Film.mono(8, color: tokens.colors.text3),
                      hintText: '描述你遇到的问题：哪一步、什么现象、能否复现。',
                      hintStyle: TextStyle(
                        color: tokens.colors.text3,
                        fontSize: AppFontSize.body,
                        height: 1.5,
                      ),
                    ),
                  ),
                ),
              ),
              const SizedBox(height: AppSpacing.x2),
              Text(
                '设备：$deviceLabel · 平台：$_platform · 版本：$appVersion',
                style: Film.mono(8.5, color: tokens.colors.text3),
              ),
              if (_error.isNotEmpty) ...[
                const SizedBox(height: AppSpacing.x2),
                Text(
                  _error,
                  style: Film.mono(9, color: tokens.colors.danger),
                ),
              ],
              if (_sent) ...[
                const SizedBox(height: AppSpacing.x2),
                Text(
                  '已收到，感谢反馈。',
                  style: Film.mono(9, color: tokens.colors.accent),
                ),
              ],
              const SizedBox(height: AppSpacing.x3),
              Align(
                alignment: Alignment.centerRight,
                child: AgentTarget(
                  id: 'feedback.submit',
                  label: '发送反馈',
                  child: Semantics(
                    button: true,
                    label: '发送反馈',
                    child: FilledButton(
                      onPressed: _canResend && !_sending ? _submit : null,
                      style: FilledButton.styleFrom(
                        backgroundColor: tokens.colors.accent,
                        foregroundColor: Colors.white,
                        padding: const EdgeInsets.symmetric(
                          horizontal: AppSpacing.x6,
                          vertical: AppSpacing.x3,
                        ),
                        shape: RoundedRectangleBorder(
                          borderRadius: BorderRadius.circular(AppRadius.pill),
                        ),
                      ),
                      child: Text(
                        _sending ? '发送中…' : '发送',
                        style: Film.mono(10, weight: FontWeight.w700),
                      ),
                    ),
                  ),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

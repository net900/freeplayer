import 'package:flutter/material.dart';

import '../../app/app_config.dart';
import '../../app/app_controller.dart';
import '../../app/app_scope.dart';
import '../../core/agent_bridge/agent_probe.dart';
import '../../core/decryptor/decryptor_registry.dart';
import '../../core/local/external_links.dart';
import '../../core/pages/loading.dart';
import '../../core/pages/page_title.dart';
import '../../core/platform/platform.dart';
import '../../core/settings/settings.dart';
import '../../core/sp/quality.dart';
import '../../core/update/update_service.dart';
import '../../core/theme/app_theme.dart';
import '../../core/theme/tokens.dart';
import '../../core/widgets/film.dart';
import '../../l10n/strings.dart';
import '../update/update_dialog.dart';

/// Player preferences only. The source (and its account) belongs to the
/// source page: it changes with the active source, so it cannot live in
/// app-wide settings.
class SettingsPage extends StatefulWidget {
  const SettingsPage({super.key});

  @override
  State<SettingsPage> createState() => _SettingsPageState();
}

class _SettingsPageState extends State<SettingsPage> {
  bool _association = false;
  bool _didInit = false;
  Future<List<DecryptorEntry>>? _decryptors;
  bool _checkingUpdate = false;
  String? _updateStatus;

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    if (_didInit) return;
    _didInit = true;
    _loadAssociation();
    _decryptors = AppScope.of(context).decryptorRegistry.scan();
  }

  Future<void> _loadAssociation() async {
    // Android declares its handlers in the manifest; there is nothing to
    // query and the section is hidden.
    if (!isDesktopPlatform) return;
    try {
      final value = await AppScope.of(context).fileAssociation.isRegistered();
      if (mounted) setState(() => _association = value);
    } on Object {
      // A failed query simply leaves the switch off.
    }
  }

  Future<void> _checkUpdate(AppController controller) async {
    setState(() {
      _checkingUpdate = true;
      _updateStatus = null;
    });
    final result = await UpdateService.check(
      declinedKey: controller.settings.updateDeclinedKey,
    );
    if (!mounted) return;
    final info = result.info;
    setState(() {
      _checkingUpdate = false;
      _updateStatus = result.failed
          ? '检查失败，请稍后再试'
          : info == null
              ? '已是最新版本（当前 $appVersion）'
              : '发现新版本 ${info.version}';
    });
    if (info != null) {
      await showUpdateDialog(context, info, onDecline: () {
        controller.updateSettings(
          controller.settings.copyWith(updateDeclinedKey: info.declineKey),
        );
      });
    }
  }

  void _scanDecryptors() {
    setState(() {
      _decryptors = AppScope.of(context).decryptorRegistry.scan();
    });
  }

  @override
  Widget build(BuildContext context) {
    final scope = AppScope.of(context);
    final controller = scope.controller;
    return ListenableBuilder(
      listenable: controller,
      builder: (context, _) => _buildSettings(context, scope, controller),
    );
  }

  String _activeSection = 'appearance';

  Widget _buildSettings(
    BuildContext context,
    AppScope scope,
    AppController controller,
  ) {
    final settings = controller.settings;
    final tokens = AppTokens.of(context);
    final wide = MediaQuery.sizeOf(context).width >= 900;

    final sections = <_SettingsSection>[
      _SettingsSection(
        'appearance',
        '外观',
        '主题与界面',
        _appearanceRows(controller, settings),
      ),
      _SettingsSection(
        'play',
        '播放',
        '清晰度、连播与预加载',
        _playRows(controller, settings),
      ),
      _SettingsSection(
        'download',
        '下载',
        '质量、并发与保存位置',
        _downloadRows(controller, settings),
      ),
      _SettingsSection(
        'storage',
        '存储',
        '缓存与已下载文件',
        _storageRows(context, tokens),
      ),
      if (isDesktopPlatform)
        _SettingsSection(
          'files',
          '文件关联',
          '双击视频直接用本应用打开',
          _fileRows(scope),
        ),
      _SettingsSection(
        'diagnostics',
        '诊断',
        '日志与故障排查',
        _diagnosticRows(controller, settings),
      ),
      _SettingsSection(
        'about',
        '关于',
        '版本、官网与开源仓库',
        _aboutRows(context, controller),
      ),
      if (isDesktopPlatform)
        _SettingsSection(
          'decryptors',
          '解密器',
          '自定义解密插件',
          _decryptorRows(context, scope, tokens),
        ),
    ];
    final active = sections.firstWhere(
      (section) => section.id == _activeSection,
      orElse: () => sections.first,
    );

    return PageTitleBinding(
      title: AppStrings.settings,
      child: FilmTheme(
        child: SafeArea(
          child: Padding(
            // The shell floats a compact back arrow in the desktop gutter
            // (8..38 px); the index starts past it. On phones the arrow is
            // full size and sits above the first row instead.
            padding: EdgeInsets.fromLTRB(
              wide ? 52 : 18,
              wide ? 22 : 56,
              wide ? 36 : 14,
              0,
            ),
            child: wide
                ? Row(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      SizedBox(
                        width: 232,
                        child: _sideIndex(context, sections, active),
                      ),
                      const SizedBox(width: 44),
                      Expanded(child: _panel(context, active)),
                    ],
                  )
                : Column(
                    children: [
                      _topRail(sections, active),
                      const SizedBox(height: 14),
                      Expanded(child: _panel(context, active)),
                    ],
                  ),
          ),
        ),
      ),
    );
  }

  // ------------------------------------------------------------ index

  Widget _sideIndex(
    BuildContext context,
    List<_SettingsSection> sections,
    _SettingsSection active,
  ) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text(
          '设置',
          style: Film.display(
            30,
            color: Film.silver,
            height: 1.05,
            letterSpacing: -1.0,
          ).copyWith(decoration: TextDecoration.none),
        ),
        const SizedBox(height: 6),
        Text(
          'PREFERENCES',
          style: Film.mono(9, color: Film.silverFaint, letterSpacing: 3.2),
        ),
        const SizedBox(height: 26),
        for (var i = 0; i < sections.length; i++) ...[
          _IndexItem(
            number: '${i + 1}'.padLeft(2, '0'),
            label: sections[i].label,
            active: sections[i].id == active.id,
            onTap: () => setState(() => _activeSection = sections[i].id),
          ),
          const SizedBox(height: 2),
        ],
        const SizedBox(height: 26),
        Divider(height: 1, color: Film.hairline),
        const SizedBox(height: 12),
        Text(
          '版本 $appVersion · $updateChannelLabel',
          style: Film.body(10.5, color: Film.silverFaint, height: 1.5),
        ),
      ],
    );
  }

  Widget _topRail(
    List<_SettingsSection> sections,
    _SettingsSection active,
  ) {
    return SizedBox(
      height: 40,
      child: ListView.separated(
        scrollDirection: Axis.horizontal,
        itemCount: sections.length,
        separatorBuilder: (_, __) => const SizedBox(width: 18),
        itemBuilder: (context, i) {
          final selected = sections[i].id == active.id;
          return GestureDetector(
            behavior: HitTestBehavior.opaque,
            onTap: () => setState(() => _activeSection = sections[i].id),
            child: Column(
              mainAxisAlignment: MainAxisAlignment.end,
              children: [
                Text(
                  sections[i].label,
                  style: Film.body(
                    13,
                    color: selected ? Film.silver : Film.silverFaint,
                    weight: selected ? FontWeight.w700 : FontWeight.w500,
                    height: 1.2,
                  ),
                ),
                const SizedBox(height: 8),
                AnimatedContainer(
                  duration: AppDuration.micro,
                  height: 2,
                  width: selected ? 22 : 0,
                  color: Film.oxide,
                ),
              ],
            ),
          );
        },
      ),
    );
  }

  Widget _panel(BuildContext context, _SettingsSection section) {
    return SingleChildScrollView(
      padding: const EdgeInsets.only(bottom: 42),
      child: Align(
        alignment: Alignment.topLeft,
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 720),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  Container(width: 26, height: 2, color: Film.oxide),
                  const SizedBox(width: 10),
                  Text(
                    section.label,
                    style: Film.body(
                      11,
                      color: Film.silverFaint,
                      weight: FontWeight.w600,
                      height: 1.2,
                    ).copyWith(letterSpacing: 2.2),
                  ),
                ],
              ),
              const SizedBox(height: 12),
              Text(
                section.hint,
                style: Film.display(
                  23,
                  color: Film.silver,
                  height: 1.15,
                  letterSpacing: -0.6,
                ).copyWith(decoration: TextDecoration.none),
              ),
              const SizedBox(height: 20),
              for (var i = 0; i < section.rows.length; i++) ...[
                if (i > 0) Divider(height: 1, color: Film.hairline),
                section.rows[i],
              ],
            ],
          ),
        ),
      ),
    );
  }

  // ---------------------------------------------------------- sections

  List<Widget> _appearanceRows(AppController controller, AppSettings settings) {
    return [
      Padding(
        padding: const EdgeInsets.symmetric(vertical: 14),
        child: Wrap(
          spacing: 14,
          runSpacing: 12,
          children: [
            for (final entry in const [
              (ThemeMode.system, '跟随系统'),
              (ThemeMode.light, '浅色'),
              (ThemeMode.dark, '深色'),
            ])
              _ThemeTile(
                mode: entry.$1,
                label: entry.$2,
                selected: settings.themeMode == entry.$1,
                onTap: () => _update(
                  controller,
                  settings.copyWith(themeMode: entry.$1),
                ),
              ),
          ],
        ),
      ),
    ];
  }

  List<Widget> _playRows(AppController controller, AppSettings settings) {
    return [
      _SettingRow(
        label: AppStrings.settingsQuality,
        subtitle: '每次播放优先使用的清晰度',
        trailing: _ChoicePill<String>(
          value: Quality.options.contains(settings.defaultQuality)
              ? settings.defaultQuality
              : Quality.auto,
          options: [
            for (final option in Quality.options)
              (
                option,
                option == Quality.auto ? AppStrings.qualityAuto : option
              ),
          ],
          onChanged: (value) => _update(
            controller,
            settings.copyWith(defaultQuality: value),
          ),
        ),
      ),
      _SwitchRow(
        agentId: 'settings.throttleMobile',
        label: '移动网络节流',
        subtitle: '使用流量时自动降到 720p 并停止预加载，避免跑流量',
        value: settings.throttleOnMobile,
        onChanged: (value) {
          _update(controller, settings.copyWith(throttleOnMobile: value));
          if (value) controller.announceThrottleIfNeeded();
        },
      ),
      _SwitchRow(
        agentId: 'settings.autoNext',
        label: AppStrings.settingsAutoNext,
        subtitle: '一集结束后自动播放下一集',
        value: settings.autoPlayNext,
        onChanged: (value) =>
            _update(controller, settings.copyWith(autoPlayNext: value)),
      ),
      _SwitchRow(
        agentId: 'settings.rememberProgress',
        label: AppStrings.settingsProgress,
        subtitle: '记住每部作品的观看位置',
        value: settings.rememberProgress,
        onChanged: (value) =>
            _update(controller, settings.copyWith(rememberProgress: value)),
      ),
      _SettingRow(
        label: '预加载数量',
        subtitle: '当前内容之后预先请求播放计划与索引；不会额外启动播放器',
        trailing: _ChoicePill<int>(
          value: settings.preloadAhead,
          options: [
            for (var value = 1; value <= 4; value++) (value, '$value 部/集'),
          ],
          onChanged: (value) =>
              _update(controller, settings.copyWith(preloadAhead: value)),
        ),
      ),
      _SettingRow(
        label: AppStrings.settingsPlayerKernel,
        subtitle: AppStrings.kernelAuto,
        trailing: _ChoicePill<PlayerKernel>(
          value: settings.playerKernel,
          options: const [
            (PlayerKernel.auto, AppStrings.kernelAuto),
            (PlayerKernel.system, AppStrings.kernelSystem),
            (PlayerKernel.builtin, AppStrings.kernelBuiltin),
          ],
          onChanged: (value) =>
              _update(controller, settings.copyWith(playerKernel: value)),
        ),
      ),
    ];
  }

  List<Widget> _downloadRows(AppController controller, AppSettings settings) {
    return [
      _SettingRow(
        label: AppStrings.settingsDownloadQuality,
        subtitle: AppStrings.qualityAuto,
        trailing: _ChoicePill<String>(
          value: Quality.options.contains(settings.downloadQuality)
              ? settings.downloadQuality
              : Quality.auto,
          options: [
            for (final option in Quality.options)
              (
                option,
                option == Quality.auto ? AppStrings.qualityAuto : option
              ),
          ],
          onChanged: (value) => _update(
            controller,
            settings.copyWith(downloadQuality: value),
          ),
        ),
      ),
      _SettingRow(
        label: AppStrings.settingsConcurrency,
        subtitle: '同时下载的集数',
        trailing: _ChoicePill<int>(
          value: settings.maxConcurrentDownloads,
          options: [
            for (var value = 1; value <= 5; value++) (value, '$value'),
          ],
          onChanged: (value) => _update(
            controller,
            settings.copyWith(maxConcurrentDownloads: value),
          ),
        ),
      ),
      _SettingRow(
        label: AppStrings.settingsSegments,
        subtitle: '单个文件的分片连接数',
        trailing: _ChoicePill<int>(
          value: settings.downloadSegments,
          options: [
            for (final value in const [1, 2, 4, 6, 8, 10, 12])
              (value, '$value'),
          ],
          onChanged: (value) => _update(
            controller,
            settings.copyWith(downloadSegments: value),
          ),
        ),
      ),
      _SettingRow(
        label: AppStrings.settingsQuota,
        subtitle: '离线视频占用的上限',
        trailing: _ChoicePill<int>(
          value: settings.offlineQuotaGB,
          options: [
            for (final value in const [5, 10, 20, 50, 100, 200])
              (value, '$value GB'),
          ],
          onChanged: (value) => _update(
            controller,
            settings.copyWith(offlineQuotaGB: value),
          ),
        ),
      ),
      _SettingRow(
        label: AppStrings.settingsDownloadDir,
        subtitle: settings.downloadDirectory,
        trailing: isMobilePlatform
            ? null
            : _GhostAction(
                label: AppStrings.settingsEdit,
                onTap: () => _editDownloadDirectory(
                  controller,
                  settings.downloadDirectory,
                ),
              ),
      ),
    ];
  }

  List<Widget> _storageRows(BuildContext context, AppTokens tokens) {
    return [
      _SettingRow(
        label: '清理缓存',
        subtitle:
            '图片缓存 ${_mb(PaintingBinding.instance.imageCache.currentSizeBytes)}',
        trailing: _GhostAction(label: '清理', onTap: _clearCache),
      ),
      _SettingRow(
        label: '清空下载目录',
        subtitle: () {
          final manager = AppScope.of(context).downloads;
          final count = manager.records.length;
          return count == 0
              ? '还没有已下载的视频'
              : '$count 个文件 · ${_mb(manager.totalBytes)}';
        }(),
        trailing: _GhostAction(
          label: '清空',
          danger: true,
          onTap: () => _clearDownloads(context),
        ),
      ),
    ];
  }

  List<Widget> _fileRows(AppScope scope) {
    return [
      _SwitchRow(
        agentId: 'settings.fileAssociation',
        label: AppStrings.settingsFileAssoc,
        subtitle: AppStrings.fileAssocNote,
        value: _association,
        onChanged: (value) => _toggleAssociation(scope, value),
      ),
      _SettingRow(
        label: '系统默认应用',
        subtitle: '在 Windows 设置里更改 .mp4 / .mkv 的打开方式',
        trailing: _GhostAction(
          label: AppStrings.openSystemSettings,
          onTap: () => scope.fileAssociation.openSystemDefaultApps(),
        ),
      ),
    ];
  }

  List<Widget> _diagnosticRows(
    AppController controller,
    AppSettings settings,
  ) {
    return [
      _SwitchRow(
        agentId: 'settings.diagnosticLogging',
        label: '播放诊断日志',
        subtitle: '记录取流、解密和播放器错误到 logs/app.log；默认关闭',
        value: settings.diagnosticLogging,
        onChanged: (value) => _update(
          controller,
          settings.copyWith(diagnosticLogging: value),
        ),
      ),
    ];
  }

  List<Widget> _aboutRows(BuildContext context, AppController controller) {
    return [
      _SettingRow(
        label: '当前版本',
        subtitle: '$appVersion · $updateChannelLabel',
        // Android can check too: the update dialog downloads the APK and
        // hands it to the system installer.
        trailing: _GhostAction(
          label: _checkingUpdate ? '检查中…' : '检查更新',
          onTap: _checkingUpdate ? null : () => _checkUpdate(controller),
        ),
      ),
      if (isMobilePlatform)
        const _SettingRow(
          label: 'Android 版',
          subtitle: '发现新版本会下载 APK 并调起系统安装器',
        ),
      if (_updateStatus != null)
        _SettingRow(label: '', subtitle: _updateStatus),
      _SettingRow(
        label: '官方网站',
        subtitle: projectWebsite,
        trailing: _GhostAction(
          label: '打开',
          onTap: () => openExternalUrl(projectWebsite),
        ),
      ),
      _SettingRow(
        label: '开源仓库',
        subtitle: 'github.com/net900/freeplayer',
        trailing: _GhostAction(
          label: '打开',
          onTap: () => openExternalUrl(projectRepository),
        ),
      ),
    ];
  }

  List<Widget> _decryptorRows(
    BuildContext context,
    AppScope scope,
    AppTokens tokens,
  ) {
    return [
      _SettingRow(
        label: AppStrings.settingsDecryptorDir,
        subtitle: scope.decryptorRegistry.directory.path,
        trailing: _GhostAction(
          label: AppStrings.settingsRefresh,
          onTap: _scanDecryptors,
        ),
      ),
      _decryptorList(context, tokens),
    ];
  }

  Widget _decryptorList(BuildContext context, AppTokens tokens) {
    final future = _decryptors;
    if (future == null) return const SizedBox.shrink();
    return FutureBuilder<List<DecryptorEntry>>(
      future: future,
      builder: (context, snapshot) {
        if (snapshot.connectionState != ConnectionState.done) {
          return const Padding(
            padding: EdgeInsets.all(AppSpacing.x3),
            child: Column(
              children: [
                LoadingLine(compact: true),
                SizedBox(height: AppSpacing.x2),
                SkeletonBox(height: 32),
              ],
            ),
          );
        }
        final entries = snapshot.data ?? const <DecryptorEntry>[];
        if (entries.isEmpty) {
          return _SettingRow(
            label: AppStrings.settingsNoDecryptors,
            subtitle: null,
          );
        }
        return Column(
          children: [
            for (final entry in entries)
              _SettingRow(
                label: entry.id,
                subtitle: entry.path,
                trailing: Container(
                  padding: const EdgeInsets.symmetric(
                    horizontal: AppSpacing.x2,
                    vertical: 2,
                  ),
                  decoration: BoxDecoration(
                    color: tokens.colors.surface3,
                    borderRadius: BorderRadius.circular(AppRadius.sm),
                  ),
                  child: Text(
                    entry.kind.name,
                    style: TextStyle(
                      fontSize: AppFontSize.xxs,
                      color: tokens.colors.text2,
                    ),
                  ),
                ),
              ),
          ],
        );
      },
    );
  }

  Future<void> _toggleAssociation(AppScope scope, bool value) async {
    try {
      if (value) {
        await scope.fileAssociation.register();
      } else {
        await scope.fileAssociation.unregister();
      }
      if (!mounted) return;
      setState(() => _association = value);
      _snack(value
          ? AppStrings.fileAssocRegistered
          : AppStrings.fileAssocUnregistered);
    } on Object catch (error) {
      if (!mounted) return;
      _snack('${AppStrings.fileAssocFailed}: $error');
    }
  }

  Future<void> _editDownloadDirectory(
    AppController controller,
    String current,
  ) async {
    final textController = TextEditingController(text: current);
    final value = await showDialog<String>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text(AppStrings.settingsDownloadDir),
        content: TextField(
          controller: textController,
          autofocus: true,
          decoration: const InputDecoration(hintText: 'D:\\Videos'),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(dialogContext).pop(),
            child: const Text(AppStrings.cancel),
          ),
          FilledButton(
            onPressed: () =>
                Navigator.of(dialogContext).pop(textController.text),
            child: const Text(AppStrings.confirm),
          ),
        ],
      ),
    );
    textController.dispose();
    if (value == null || value.trim().isEmpty) return;
    await controller.updateSettings(
      controller.settings.copyWith(downloadDirectory: value.trim()),
    );
  }

  void _update(AppController controller, AppSettings next) {
    controller.updateSettings(next);
  }

  String _mb(int bytes) {
    if (bytes <= 0) return '0 MB';
    final mb = bytes / (1024 * 1024);
    return mb >= 1024
        ? '${(mb / 1024).toStringAsFixed(1)} GB'
        : '${mb.toStringAsFixed(1)} MB';
  }

  void _clearCache() {
    final cache = PaintingBinding.instance.imageCache;
    cache.clear();
    cache.clearLiveImages();
    _snack('已清理图片缓存');
  }

  Future<void> _clearDownloads(BuildContext context) async {
    final manager = AppScope.of(context).downloads;
    final count = manager.records.length;
    if (count == 0) {
      _snack('没有可清理的下载');
      return;
    }
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('清空下载目录'),
        content: Text('删除 $count 个已下载视频及其记录？文件会被永久删除。'),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(dialogContext).pop(false),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: () => Navigator.of(dialogContext).pop(true),
            child: const Text('清空'),
          ),
        ],
      ),
    );
    if (confirmed != true) return;
    await manager.clearAll(deleteFiles: true);
    if (mounted) _snack('已清空下载目录');
  }

  void _snack(String message) {
    if (!mounted) return;
    ScaffoldMessenger.of(context)
        .showSnackBar(SnackBar(content: Text(message)));
  }
}

class _SettingsSection {
  const _SettingsSection(this.id, this.label, this.hint, this.rows);

  final String id;
  final String label;
  final String hint;
  final List<Widget> rows;
}

class _IndexItem extends StatefulWidget {
  const _IndexItem({
    required this.number,
    required this.label,
    required this.active,
    required this.onTap,
  });

  final String number;
  final String label;
  final bool active;
  final VoidCallback onTap;

  @override
  State<_IndexItem> createState() => _IndexItemState();
}

class _IndexItemState extends State<_IndexItem> {
  bool _hover = false;

  @override
  Widget build(BuildContext context) {
    final active = widget.active;
    final color =
        active ? Film.silver : (_hover ? Film.silverDim : Film.silverFaint);
    return MouseRegion(
      cursor: SystemMouseCursors.click,
      onEnter: (_) => setState(() => _hover = true),
      onExit: (_) => setState(() => _hover = false),
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTap: widget.onTap,
        child: Padding(
          padding: const EdgeInsets.symmetric(vertical: 9),
          child: Row(
            children: [
              AnimatedContainer(
                duration: AppDuration.micro,
                width: active ? 20 : 8,
                height: 1.5,
                color: active ? Film.oxide : Film.hairline,
              ),
              const SizedBox(width: 10),
              Text(
                widget.number,
                style: Film.mono(
                  9,
                  color: active ? Film.oxide : Film.silverFaint,
                  letterSpacing: 1.2,
                ),
              ),
              const SizedBox(width: 10),
              Text(
                widget.label,
                style: Film.body(
                  13.5,
                  color: color,
                  weight: active ? FontWeight.w700 : FontWeight.w500,
                  height: 1.2,
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

class _ThemeTile extends StatefulWidget {
  const _ThemeTile({
    required this.mode,
    required this.label,
    required this.selected,
    required this.onTap,
  });

  final ThemeMode mode;
  final String label;
  final bool selected;
  final VoidCallback onTap;

  @override
  State<_ThemeTile> createState() => _ThemeTileState();
}

class _ThemeTileState extends State<_ThemeTile> {
  bool _hover = false;

  @override
  Widget build(BuildContext context) {
    final selected = widget.selected;
    final dark = widget.mode == ThemeMode.dark;
    final light = widget.mode == ThemeMode.light;
    return Semantics(
      button: true,
      selected: selected,
      label: '主题：${widget.label}',
      child: MouseRegion(
        cursor: SystemMouseCursors.click,
        onEnter: (_) => setState(() => _hover = true),
        onExit: (_) => setState(() => _hover = false),
        child: GestureDetector(
          behavior: HitTestBehavior.opaque,
          onTap: widget.onTap,
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              AnimatedContainer(
                duration: AppDuration.micro,
                width: 56,
                height: 72,
                padding: const EdgeInsets.all(7),
                decoration: BoxDecoration(
                  color: dark
                      ? const Color(0xFF101114)
                      : light
                          ? const Color(0xFFF7F8FA)
                          : null,
                  gradient: widget.mode == ThemeMode.system
                      ? const LinearGradient(
                          begin: Alignment.topLeft,
                          end: Alignment.bottomRight,
                          colors: [Color(0xFFF7F8FA), Color(0xFF101114)],
                          stops: [0.48, 0.52],
                        )
                      : null,
                  borderRadius: BorderRadius.circular(6),
                  border: Border.all(
                    color: selected
                        ? Film.oxide
                        : (_hover ? Film.hairlineStrong : Film.hairline),
                    width: selected ? 1.5 : 1,
                  ),
                ),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Container(
                        height: 3, width: 20, color: const Color(0x66FFFFFF)),
                    const Spacer(),
                    Container(
                      height: 2,
                      width: 26,
                      color: const Color(0x33FFFFFF),
                    ),
                    const SizedBox(height: 4),
                    Container(
                      height: 2,
                      width: 18,
                      color: const Color(0x22FFFFFF),
                    ),
                  ],
                ),
              ),
              const SizedBox(height: 8),
              Text(
                widget.label,
                style: Film.body(
                  11.5,
                  color: selected ? Film.silver : Film.silverFaint,
                  weight: selected ? FontWeight.w600 : FontWeight.w500,
                  height: 1.2,
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

/// A value pill: reads as a single quiet line until it is opened.
class _ChoicePill<T> extends StatelessWidget {
  const _ChoicePill({
    required this.value,
    required this.options,
    required this.onChanged,
  });

  final T value;
  final List<(T, String)> options;
  final ValueChanged<T> onChanged;

  @override
  Widget build(BuildContext context) {
    var label = '';
    for (final option in options) {
      if (option.$1 == value) {
        label = option.$2;
        break;
      }
    }
    if (label.isEmpty && options.isNotEmpty) label = options.first.$2;
    return PopupMenuButton<T>(
      tooltip: '',
      initialValue: value,
      color: Film.inkSoft,
      position: PopupMenuPosition.under,
      onSelected: onChanged,
      itemBuilder: (context) => [
        for (final option in options)
          PopupMenuItem<T>(
            value: option.$1,
            height: 38,
            child: Text(
              option.$2,
              style: Film.body(
                12.5,
                color: option.$1 == value ? Film.oxide : Film.silverDim,
                weight: option.$1 == value ? FontWeight.w600 : FontWeight.w500,
                height: 1.2,
              ),
            ),
          ),
      ],
      child: Container(
        padding: const EdgeInsets.fromLTRB(11, 6, 8, 6),
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(999),
          border: Border.all(color: Film.hairline),
        ),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            Text(
              label,
              style: Film.body(
                12,
                color: Film.silver,
                weight: FontWeight.w500,
                height: 1.2,
              ),
            ),
            const SizedBox(width: 5),
            Icon(Icons.expand_more, size: 15, color: Film.silverFaint),
          ],
        ),
      ),
    );
  }
}

class _GhostAction extends StatelessWidget {
  const _GhostAction({
    required this.label,
    required this.onTap,
    this.danger = false,
  });

  final String label;
  final VoidCallback? onTap;
  final bool danger;

  @override
  Widget build(BuildContext context) {
    final enabled = onTap != null;
    final color = !enabled
        ? Film.silverFaint
        : danger
            ? const Color(0xFFE0574A)
            : Film.silver;
    return TextButton(
      onPressed: onTap,
      style: TextButton.styleFrom(
        foregroundColor: color,
        padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
        minimumSize: const Size(0, 30),
        tapTargetSize: MaterialTapTargetSize.shrinkWrap,
        textStyle: const TextStyle(fontSize: 12, fontWeight: FontWeight.w600),
      ),
      child: Text(label),
    );
  }
}

class _SettingRow extends StatelessWidget {
  const _SettingRow({
    required this.label,
    this.subtitle,
    this.trailing,
  });

  final String label;
  final String? subtitle;
  final Widget? trailing;

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 13),
      child: Row(
        children: [
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                if (label.isNotEmpty)
                  Text(
                    label,
                    style: Film.body(
                      13,
                      color: Film.silver,
                      weight: FontWeight.w600,
                      height: 1.3,
                    ),
                  ),
                if (subtitle != null && subtitle!.isNotEmpty)
                  Padding(
                    padding: const EdgeInsets.only(top: 3),
                    child: Text(
                      subtitle!,
                      style: Film.body(
                        11.5,
                        color: Film.silverFaint,
                        height: 1.5,
                      ),
                    ),
                  ),
              ],
            ),
          ),
          if (trailing != null) ...[
            const SizedBox(width: 16),
            trailing!,
          ],
        ],
      ),
    );
  }
}

class _SwitchRow extends StatelessWidget {
  const _SwitchRow({
    required this.label,
    required this.value,
    required this.onChanged,
    this.subtitle,
    this.agentId = '',
  });

  final String label;
  final String? subtitle;
  final bool value;
  final ValueChanged<bool> onChanged;
  final String agentId;

  @override
  Widget build(BuildContext context) {
    final row = _SettingRow(
      label: label,
      subtitle: subtitle,
      trailing: _Toggle(
        value: value,
        onChanged: onChanged,
        label: label,
      ),
    );
    if (agentId.isEmpty) return row;
    return AgentTarget(id: agentId, label: label, child: row);
  }
}

class _Toggle extends StatelessWidget {
  const _Toggle({
    required this.value,
    required this.onChanged,
    this.label = '',
  });

  final bool value;
  final ValueChanged<bool> onChanged;
  final String label;

  @override
  Widget build(BuildContext context) {
    return Semantics(
      toggled: value,
      label: label,
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTap: () => onChanged(!value),
        child: AnimatedContainer(
          duration: AppDuration.micro,
          curve: AppDuration.ease,
          width: 40,
          height: 22,
          padding: const EdgeInsets.all(2),
          decoration: BoxDecoration(
            color: value ? Film.oxide : const Color(0x14FFFFFF),
            borderRadius: BorderRadius.circular(11),
            border: Border.all(
              color: value ? Film.oxide : Film.hairlineStrong,
            ),
          ),
          child: AnimatedAlign(
            duration: AppDuration.micro,
            curve: AppDuration.ease,
            alignment: value ? Alignment.centerRight : Alignment.centerLeft,
            child: Container(
              width: 16,
              height: 16,
              decoration: const BoxDecoration(
                color: Colors.white,
                shape: BoxShape.circle,
              ),
            ),
          ),
        ),
      ),
    );
  }
}

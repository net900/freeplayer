import 'dart:async';
import 'dart:convert';

import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';

import '../core/decryptor/decryptor_registry.dart';
import '../core/gateway/core_download.dart';
import '../core/gateway/gateway_client.dart';
import '../core/gateway/gateway_errors.dart';
import '../core/gateway/gateway_store.dart';
import '../core/gateway/models.dart';
import '../core/gateway/preview_source_api.dart';
import '../core/gateway/source_api.dart';
import '../core/logging/app_log.dart';
import '../core/platform/android_host.dart';
import '../core/platform/platform.dart';
import '../core/settings/settings.dart';
import '../core/settings/settings_store.dart';
import '../core/sp/models.dart';
import '../core/sp/page_types.dart';
import '../core/theme/app_theme.dart';
import '../l10n/strings.dart';
import 'app_config.dart';

/// Owns cross-feature state: settings, gateways, the active source and its
/// cached ui_manifest. Pages never talk to a gateway directly.
/// Catalogue home data warmed while the welcome card is up, so the first
/// catalogue screen opens with its banner and rows already in hand.
class CatalogPrefetch {
  const CatalogPrefetch({
    required this.sourceId,
    required this.hero,
    required this.items,
    required this.channel,
    required this.at,
  });

  final String sourceId;
  final List<Item> hero;
  final List<Item> items;
  final String channel;
  final DateTime at;
}

class AppController extends ChangeNotifier {
  AppController({
    required SettingsStore settingsStore,
    required GatewayStore gatewayStore,
    DecryptorRegistry? decryptors,
  })  : _settingsStore = settingsStore,
        _gatewayStore = gatewayStore,
        _decryptors = decryptors;

  final SettingsStore _settingsStore;
  final GatewayStore _gatewayStore;
  final DecryptorRegistry? _decryptors;
  Future<bool> Function()? _coreInstaller;
  Future<void> Function()? _coreRemover;

  /// Installs the source core. Set by bootstrap so adding a Hongguo source
  /// downloads it, while ordinary launches only check for updates.
  void setCoreInstaller(Future<bool> Function() installer) {
    _coreInstaller = installer;
  }

  /// Removes the core DLL when its source is deleted.
  void setCoreRemover(Future<void> Function() remover) {
    _coreRemover = remover;
  }

  AppSettings _settings = AppSettings(clientId: '');
  GatewayState _gatewayState = const GatewayState();
  UIManifest? _uiManifest;
  SourceApi? _sourceApi;
  GatewayClient? _client;
  final Map<String, SourceApi> _localApis = {};
  final Map<String, UIManifest> _localUi = {};
  bool _initialized = false;
  int _sourceRevision = 0;
  // A source switch starts a background manifest refresh. A response for the
  // previous source must never replace the manifest of the new one.
  int _refreshToken = 0;
  bool _busy = false;
  String? _error;
  bool _preview = false;
  bool _immersive = false;
  bool _corePending = false;
  bool _coreStarting = false;
  CoreDownloadState? _coreDownload;
  bool _loggedIn = false;
  AccountUser? _account;
  String? _pendingLocalPath;
  bool _startupWarmStarted = false;
  bool _startupReady = false;

  /// Global messenger so background state changes (mobile data detected) can
  /// tell the viewer without a page-local context.
  static final GlobalKey<ScaffoldMessengerState> messengerKey =
      GlobalKey<ScaffoldMessengerState>();

  /// 'wifi' | 'mobile' | 'ethernet' | 'other' | 'none' | 'unknown'.
  String _networkType = 'unknown';
  Timer? _networkTimer;
  bool _throttleAnnounced = false;
  bool _firstFrameReady = false;
  String _startupStatus = '';
  CatalogPrefetch? _catalogPrefetch;

  /// True once the launch warm-up has finished (or was skipped). The welcome
  /// page waits for this so the first screen already has an account, a feed
  /// page and a prepared first stream.
  bool get startupReady => _startupReady;

  String get startupStatus => _startupStatus;

  /// Current transport; the data saver only reacts to 'mobile'.
  String get networkType => _networkType;

  bool get onMobileData => _networkType == 'mobile';

  /// Data saver active: cellular + the setting is on.
  bool get throttled => onMobileData && _settings.throttleOnMobile;

  /// Quality every play request should ask for right now. The saver caps at
  /// 720p instead of letting a 1080p stream burn a mobile allowance.
  String get playbackQuality => throttled ? '720p' : _settings.defaultQuality;

  /// Starts the cellular watch (Android only; a no-op elsewhere). Polling is
  /// enough: transport changes are rare and the call is a couple of binder
  /// reads.
  void watchNetwork() {
    if (!isMobilePlatform) return;
    _networkTimer ??= Timer.periodic(
      const Duration(seconds: 20),
      (_) => unawaited(refreshNetwork()),
    );
    unawaited(refreshNetwork());
  }

  Future<void> refreshNetwork() async {
    final type = await AndroidHost.networkType();
    if (type.isEmpty || type == _networkType) return;
    _networkType = type;
    notifyListeners();
    announceThrottleIfNeeded();
  }

  /// Called when the setting is switched on, or when the transport changed.
  void announceThrottleIfNeeded() {
    if (!throttled || _throttleAnnounced) return;
    final messenger = messengerKey.currentState;
    // Before the first frame there is nothing to show a snackbar on; the
    // 20 s poll retries and announces then.
    if (messenger == null) return;
    _throttleAnnounced = true;
    messenger.showSnackBar(const SnackBar(
      content: Text('检测到移动网络，已开启节流模式（画质降到 720p）'),
      duration: Duration(seconds: 5),
    ));
  }

  /// Home data fetched during the welcome (catalogue sources only).
  CatalogPrefetch? get catalogPrefetch => _catalogPrefetch;

  /// True once the home feed has painted its first video frame. The welcome
  /// card stays over the shell until this happens.
  bool get firstFrameReady => _firstFrameReady;

  /// 0..1 for the welcome title card. The red pass on the wordmark is the real
  /// launch work, not a timer: core update/download, library data, account,
  /// first feed, first playable stream, then the first video frame. It never
  /// goes backwards, and 1.0 means the first screen is ready.
  double get startupProgress {
    if (_firstFrameReady) return 1;
    final transfer = _coreDownload ?? _updateProgress;
    if (transfer != null) {
      return 0.04 + 0.26 * (transfer.fraction ?? 0);
    }
    if (_corePending || _coreStarting) return 0.30;
    if (!_initialized) return _busy ? 0.44 : 0.34;
    switch (_startupStatus) {
      case '正在同步账号…':
        return 0.56;
      case '正在准备推荐…':
        return 0.60;
      case '正在准备首屏播放…':
        return 0.70;
    }
    if (_startupReady) return 0.80;
    return 0.48;
  }

  void markFirstFrameReady() {
    if (_firstFrameReady) return;
    _firstFrameReady = true;
    notifyListeners();
  }

  AppSettings get settings => _settings;

  GatewayState get gatewayState => _gatewayState;

  List<GatewayConfig> get gateways => _gatewayState.gateways;

  List<DiscoveredSource> get enabledSources => _gatewayState.sources
      .where((source) => source.enabled)
      .toList(growable: false);

  DiscoveredSource? get activeSource => _gatewayState.activeSource;

  UIManifest? get uiManifest => _uiManifest;

  SourceApi? get sourceApi => _sourceApi;

  bool get initialized => _initialized;

  /// Bumped by [reloadActiveSource]; pages use it to rebuild after a source
  /// package was replaced in place.
  int get sourceRevision => _sourceRevision;

  bool get busy => _busy;

  String? get error => _error;

  bool get isPreview => _preview;

  /// True while the in-process core is starting: the source screen shows a
  /// hint instead of looking empty.
  bool get corePending => _corePending;

  void setCorePending(bool value) {
    if (_corePending == value) return;
    _corePending = value;
    notifyListeners();
  }

  /// True while the installed core is starting and its loopback port is not
  /// known yet. Pages wait for this instead of calling the previous session's
  /// port and showing a timeout.
  bool get coreStarting => _coreStarting;

  void setCoreStarting(bool value) {
    if (_coreStarting == value) return;
    _coreStarting = value;
    notifyListeners();
  }

  bool get activeSourceIsCore {
    final source = activeSource;
    if (source == null) return false;
    return _gatewayFor(source.gatewayId)?.kind == 'core';
  }

  /// Download progress for the source core, or null when nothing is being
  /// fetched. The shell shows it above the content.
  CoreDownloadState? get coreDownload => _coreDownload;

  void setCoreDownload(CoreDownloadState? value) {
    _coreDownload = value;
    notifyListeners();
  }

  // ------------------------------------------------------------ source updates
  //
  // Launch-time updates of the core DLL and of installed local sources are
  // visible: the app shows what is being fetched and restarts itself when the
  // pass ends, instead of swapping files underneath a running UI.

  int _updatePasses = 0;
  final Set<String> _updating = <String>{};
  final Set<String> _updated = <String>{};
  CoreDownloadState? _updateProgress;
  bool _restarting = false;

  /// Names being downloaded or installed right now.
  List<String> get updatingSources => List.unmodifiable(_updating);

  /// Byte progress of the item being fetched, when the server reports a size.
  CoreDownloadState? get updateProgress => _updateProgress;

  /// Every pass is done and files changed: the shell restarts the app.
  bool get restartingSoon => _restarting;

  /// Marks a check pass (core check, local-source sweep) so an item finishing
  /// early cannot trigger the restart while another pass is still running.
  void beginUpdatePass() {
    _updatePasses++;
    notifyListeners();
  }

  void endUpdatePass() {
    if (_updatePasses > 0) _updatePasses--;
    _finishUpdatesIfDone();
  }

  void beginSourceUpdate(String name) {
    _updating.add(name);
    _updateProgress = null;
    notifyListeners();
  }

  void reportUpdateProgress(int received, int total) {
    _updateProgress = CoreDownloadState(received: received, total: total);
    notifyListeners();
  }

  void endSourceUpdate(String name, {required bool updated}) {
    _updating.remove(name);
    if (updated) _updated.add(name);
    if (_updating.isEmpty) _updateProgress = null;
    _finishUpdatesIfDone();
  }

  void _finishUpdatesIfDone() {
    if (_updatePasses > 0 || _updating.isNotEmpty) {
      notifyListeners();
      return;
    }
    if (_updated.isEmpty) {
      notifyListeners();
      return;
    }
    _restarting = true;
    notifyListeners();
  }

  /// A mobile build applies a source update in place instead of restarting;
  /// this releases the overlay once the fresh packages are loaded.
  void clearRestarting() {
    _restarting = false;
    _updated.clear();
    notifyListeners();
  }

  /// True while the player's fullscreen button is on: the custom title bar is
  /// hidden so the video covers the whole window.
  bool get immersive => _immersive;

  void setImmersive(bool value) {
    if (_immersive == value) return;
    _immersive = value;
    notifyListeners();
  }

  bool get localMode => _gatewayState.localMode && !_preview;

  bool get needsOnboarding =>
      _initialized &&
      !_preview &&
      !_gatewayState.localMode &&
      _sourceApi == null;

  String get activeSourceName {
    if (_preview) return AppStrings.previewMode;
    return activeSource?.name ?? AppStrings.localMode;
  }

  String get activeSourceId => activeSource?.sourceId ?? '';

  /// True when the source's gateway runs on this machine (the in-process core
  /// or a local JS runtime). Background plan warming then competes with the
  /// player for CPU and memory, so prefetching stays conservative.
  bool get activeSourceRunsLocally {
    final source = activeSource;
    if (source == null) return false;
    final gateway = _gatewayFor(source.gatewayId);
    return gateway != null && gateway.kind != 'remote';
  }

  Color? get themeSeed {
    final raw = activeSource?.manifest?.brand?.theme?.seed ??
        _uiManifest?.theme?.seed ??
        '';
    return colorFromHex(raw);
  }

  String? get pendingLocalPath => _pendingLocalPath;

  bool get loggedIn => _loggedIn;

  /// Whether the source page shows the website's recommended list.
  bool get showRecommendedSources => _settings.showRecommendedSources;

  /// The logged-in profile (avatar, name, id); null when signed out.
  AccountUser? get account => _account;

  void setLoggedIn(bool value) {
    if (_loggedIn == value && (value || _account == null)) return;
    _loggedIn = value;
    if (!value) _account = null;
    notifyListeners();
  }

  /// Reads the account state so the sidebar and settings can show the user.
  /// Returns whether the gateway answered; a failure keeps the previous state.
  Future<bool> refreshLogin() async {
    final api = _sourceApi;
    if (api == null) {
      if (_loggedIn || _account != null) {
        _loggedIn = false;
        _account = null;
        notifyListeners();
      }
      return false;
    }
    try {
      final user = await api.account();
      final nextAccount = user.loggedIn ? user : null;
      final changed = _loggedIn != user.loggedIn ||
          _account?.userId != nextAccount?.userId ||
          _account?.userName != nextAccount?.userName ||
          _account?.avatar != nextAccount?.avatar;
      _loggedIn = user.loggedIn;
      _account = nextAccount;
      if (changed) notifyListeners();
      return true;
    } on Object {
      // Keep the previous state on a transient gateway error.
      return false;
    }
  }

  /// Warms the first screen before the shell is shown: account state, the
  /// first recommendation page and the first playable stream. Every step has
  /// its own cap so a flaky upstream cannot hold the welcome page forever.
  Future<void> warmShell() async {
    if (_startupWarmStarted) return;
    _startupWarmStarted = true;
    // Catalogue sources have no vertical feed: there is no account to sync
    // and no first stream to warm. Only the page data matters, so do not make
    // the welcome wait for video work it will never use.
    if (activeSourceId != coreSourceId) {
      _startupStatus = '正在准备首页…';
      notifyListeners();
      final api = _sourceApi;
      final tabs = _uiManifest?.homeTabs ?? const <HomeTab>[];
      final channel = tabs.isEmpty ? '' : tabs.first.channel;
      if (api != null) {
        try {
          // Banner artwork and the first page of rows, together: this is the
          // whole first screen for a catalogue source. A slow upstream must
          // not hold the welcome screen: after the cap the page loads itself.
          final results = await Future.wait<Object>([
            api
                .hero()
                .timeout(const Duration(seconds: 8),
                    onTimeout: () => const <Item>[])
                .catchError((_) => const <Item>[]),
            api
                .feed(channel: channel, limit: 20)
                .timeout(const Duration(seconds: 12)),
          ]);
          _catalogPrefetch = CatalogPrefetch(
            sourceId: activeSourceId,
            hero: results[0] as List<Item>,
            items: (results[1] as ItemPage).items,
            channel: channel,
            at: DateTime.now(),
          );
        } on Object {
          // The home page falls back to its own load.
        }
      }
      _startupStatus = '';
      _startupReady = true;
      notifyListeners();
      return;
    }
    final api = _sourceApi;
    if (api != null) {
      // The account is not on the critical path: the feed renders without it
      // and the avatar appears when the (retried) sync lands. Blocking the
      // welcome on four 4 s attempts is what made a cold 红果 start look stuck.
      unawaited(_refreshLoginOnStart());
      _startupStatus = '正在准备推荐…';
      notifyListeners();
      ItemPage? page;
      try {
        page = await api
            .feed(channel: '16', limit: 20)
            .timeout(const Duration(seconds: 10));
      } on Object {
        page = null;
      }
      final first =
          page != null && page.items.isNotEmpty ? page.items.first : null;
      if (first != null) {
        var vid =
            first.extra['vid'] is String ? first.extra['vid'] as String : '';
        if (vid.isEmpty) {
          try {
            final episodes = await api
                .episodes(first.id)
                .timeout(const Duration(seconds: 4));
            if (episodes.episodes.isNotEmpty) {
              vid = episodes.episodes.first.id;
            }
          } on Object {
            vid = '';
          }
        }
        if (vid.isNotEmpty) {
          // Warm the first stream in the background: the feed opens the card
          // itself, so the welcome must not sit on a decoder either.
          unawaited(() async {
            try {
              await api
                  .play(PlayRequest(
                    itemId: first.id,
                    episodeId: vid,
                    // Same definition the feed will ask for: preparing a
                    // second one for the same episode raced the first and
                    // could leave the card without a playable stream.
                    quality: playbackQuality,
                    preview: true,
                  ))
                  .timeout(const Duration(seconds: 15));
            } on Object {
              // A single unplayable card must not block launch.
            }
          }());
        }
      }
    }
    _startupStatus = '';
    _startupReady = true;
    notifyListeners();
  }

  /// The gateway keeps the session on disk, but it may still be booting when
  /// the shell starts. Retry until it answers once, so a signed-in account
  /// appears without the user opening the login sheet.
  Future<void> _refreshLoginOnStart() async {
    for (var attempt = 0; attempt < 5; attempt++) {
      if (!_initialized) return;
      if (await refreshLogin()) return;
      await Future<void>.delayed(Duration(seconds: 2 + attempt * 2));
    }
  }

  Future<void> init() async {
    _settings = await _settingsStore.load();
    _gatewayState = await _gatewayStore.load();
    await _cleanupLegacySources();
    final source = _gatewayState.activeSource;
    if (!_gatewayState.localMode && source != null) {
      _activate(source);
    }
    _initialized = true;
    notifyListeners();
    if (!_gatewayState.localMode && source != null) {
      // A cached manifest already drives the first frame. Refresh it after the
      // first feed request has started: on a cold launch the upstream calls
      // otherwise compete for the same gateway slots and make the first feed
      // (and the first play plan) wait.
      if (_uiManifest != null) {
        unawaited(() async {
          await Future<void>.delayed(const Duration(seconds: 8));
          if (_initialized) await refreshUi();
        }());
      } else {
        unawaited(refreshUi());
      }
      unawaited(_refreshLoginOnStart());
    }
  }

  /// Removes the pre-added 555 gateway and the bundled core's Hongguo source
  /// once. Later user-added sources with the same names are left alone.
  Future<void> _cleanupLegacySources() async {
    if (_settings.legacySourcesRemoved) return;
    bool legacy(DiscoveredSource source) =>
        source.sourceId == 'dy555' ||
        source.sourceId == 'hongguo' ||
        source.name.contains('555') ||
        source.name.contains('红果');
    final removed = _gatewayState.sources.where(legacy).toList(growable: false);
    if (removed.isNotEmpty) {
      final removedGateways = removed.map((s) => s.gatewayId).toSet();
      final keptSources = _gatewayState.sources
          .where((s) => !legacy(s))
          .toList(growable: false);
      final keptGateways = _gatewayState.gateways.where((gateway) {
        // Keep the core process so it can serve future sources; it simply
        // stops exposing Hongguo.
        if (gateway.kind == 'core') return true;
        if (!removedGateways.contains(gateway.id)) return true;
        return keptSources.any((s) => s.gatewayId == gateway.id);
      }).toList(growable: false);
      final activeRemoved = removed.any(
        (source) => source.sourceId == _gatewayState.activeSourceId,
      );
      _gatewayState = _gatewayState.copyWith(
        gateways: keptGateways,
        sources: keptSources,
        activeSourceId: activeRemoved ? '' : _gatewayState.activeSourceId,
      );
      await _gatewayStore.save(_gatewayState);
    }
    _settings = _settings.copyWith(legacySourcesRemoved: true);
    await _settingsStore.save(_settings);
  }

  /// Stable key for the gateway that ships inside the app. The port is chosen
  /// per launch (a busy 8787 must never block startup), so the address lives
  /// in [GatewayConfig.baseUrl] and never in the id.
  static const String localCoreGatewayId = 'core:local';

  /// Registers (or refreshes) the gateway that ships inside the app. Unlike
  /// addGateway this never changes local mode: local playback stays selected
  /// when the core becomes ready in the background.
  Future<void> attachLocalCore(String baseUrl) async {
    final base = _trimTrailingSlash(baseUrl);
    final client = GatewayClient(baseUrl: base, clientId: _settings.clientId);
    List<SourceManifest> manifests;
    try {
      await client.meta();
      // The core is the Hongguo source's local build, so its manifest is
      // exposed like any other source. Duplicates from the remote gateway
      // are replaced below.
      manifests = await client.sources();
    } on Object {
      return;
    } finally {
      client.close();
    }
    final coreIds = manifests.map((manifest) => manifest.id).toSet();
    // Earlier builds keyed this gateway by its address; those entries (and
    // every port they remembered) are replaced by the stable id.
    final stale = _gatewayState.gateways
        .where((g) => g.name == '本地核心' && g.id != localCoreGatewayId)
        .map((g) => g.id)
        .toSet();
    bool keep(String gatewayId) =>
        gatewayId != localCoreGatewayId && !stale.contains(gatewayId);
    final gateway = GatewayConfig(
      id: localCoreGatewayId,
      baseUrl: base,
      name: '本地核心',
      lastOkAt: DateTime.now().toIso8601String(),
      kind: 'core',
    );
    final replaced = _gatewayState.sources
        .where(
          (s) =>
              s.gatewayId != localCoreGatewayId && coreIds.contains(s.sourceId),
        )
        .toList(growable: false);
    final nextSources = [
      ..._gatewayState.sources.where(
        (s) => keep(s.gatewayId) && !coreIds.contains(s.sourceId),
      ),
      ...manifests.map(
        (manifest) => _discoveredFrom(
          localCoreGatewayId,
          manifest,
          isLocal: true,
        ),
      ),
    ];
    // Drop a gateway whose only source was replaced by the core copy, so the
    // recommendation list no longer counts it as installed.
    final usedGateways = nextSources.map((s) => s.gatewayId).toSet()
      ..add(localCoreGatewayId);
    _gatewayState = _gatewayState.copyWith(
      gateways: [
        ..._gatewayState.gateways.where(
          (g) => keep(g.id) && usedGateways.contains(g.id),
        ),
        gateway,
      ],
      sources: nextSources,
    );
    await _gatewayStore.save(_gatewayState);
    await _removeUnusedDecryptors(replaced, nextSources);
    final active = activeSource;
    if (!_gatewayState.localMode &&
        active != null &&
        active.gatewayId == localCoreGatewayId) {
      // The client was created while the core was still starting; reopen it
      // now that the API answers.
      await selectSource(active);
      return;
    }
    notifyListeners();
  }

  /// Installs the Hongguo source from the embedded core, without contacting
  /// the remote gateway first. Returns null when the core is unavailable so
  /// the caller can fall back to the recommended URL.
  Future<DiscoveredSource?> installCoreSource() async {
    final installer = _coreInstaller;
    if (installer == null) return null;
    if (!await installer()) return null;
    for (final source in _gatewayState.sources) {
      if (source.sourceId == coreSourceId) {
        await selectSource(source);
        return source;
      }
    }
    return null;
  }

  Future<List<SourceManifest>> addGateway(String rawUrl,
      {String name = ''}) async {
    final uri = _normalizeGateway(rawUrl);
    final base = _trimTrailingSlash(uri.toString());
    _setBusy(true);
    _error = null;
    final client = GatewayClient(
      baseUrl: base,
      clientId: _settings.clientId,
    );
    try {
      try {
        // Optional: a source-list endpoint entered directly may not serve it.
        await client.meta();
      } on Object {
        // The source list below is the real contract.
      }
      final manifests = await client.sources();
      final gateway = GatewayConfig(
        id: base,
        baseUrl: base,
        name: name.trim().isEmpty ? uri.host : name.trim(),
        lastOkAt: DateTime.now().toIso8601String(),
      );
      final gateways = [
        ..._gatewayState.gateways.where((g) => g.id != gateway.id),
        gateway,
      ];
      final sources = [
        ..._gatewayState.sources.where((s) => s.gatewayId != gateway.id),
        ...manifests.map((manifest) => _discoveredFrom(gateway.id, manifest)),
      ];
      _gatewayState = _gatewayState.copyWith(
        gateways: gateways,
        sources: sources,
        localMode: false,
      );
      await _gatewayStore.save(_gatewayState);
      // The embedded core is the Hongguo source's local build. Download it
      // as part of installing that source, not on every launch.
      if (manifests.any((manifest) => manifest.id == coreSourceId) &&
          _coreInstaller != null) {
        try {
          await _coreInstaller!();
        } on Object {
          // The remote source stays usable if the core cannot be installed.
        }
      }
      return manifests;
    } catch (error) {
      if (!_isStaleClient(error)) _error = _messageOf(error);
      rethrow;
    } finally {
      client.close();
      _setBusy(false);
    }
  }

  /// Adds a source from the website's curated list and enters it. The
  /// recommendation is only a gateway address; the source's own manifest
  /// still supplies its name and capabilities.
  Future<DiscoveredSource?> addRecommendedGateway({
    required String url,
    required String name,
    String sourceId = '',
  }) async {
    final manifests = await addGateway(url, name: name);
    if (manifests.isEmpty) return null;
    final base = _trimTrailingSlash(_normalizeGateway(url).toString());
    DiscoveredSource? match;
    if (sourceId.isNotEmpty) {
      for (final source in _gatewayState.sources) {
        if (source.gatewayId == base && source.sourceId == sourceId) {
          match = source;
          break;
        }
      }
    }
    if (match == null) {
      for (final source in _gatewayState.sources) {
        if (source.gatewayId == base) {
          match = source;
          break;
        }
      }
    }
    // The core may have replaced the remote copy of this source.
    if (match == null && sourceId.isNotEmpty) {
      for (final source in _gatewayState.sources) {
        if (source.sourceId == sourceId) {
          match = source;
          break;
        }
      }
    }
    if (match == null && manifests.isNotEmpty) {
      final firstId = manifests.first.id;
      for (final source in _gatewayState.sources) {
        if (source.sourceId == firstId) {
          match = source;
          break;
        }
      }
    }
    if (match != null) {
      await selectSource(match);
    }
    return match;
  }

  /// Registers a downloaded local JS source. It owns its QuickJS runtime and
  /// never starts a process or talks to a gateway.
  Future<DiscoveredSource> registerLocalSource({
    required String packageId,
    required String name,
    required SourceApi api,
    required UIManifest ui,
    required SourceManifest manifest,
    bool select = false,
  }) async {
    final gatewayId = 'local:$packageId';
    final previous = _localApis[gatewayId];
    if (previous != null &&
        !identical(previous, api) &&
        previous is ClosableSourceApi) {
      (previous as ClosableSourceApi).close();
    }
    _localApis[gatewayId] = api;
    _localUi[gatewayId] = ui;

    final gateway = GatewayConfig(
      id: gatewayId,
      baseUrl: '',
      name: name,
      kind: 'local-js',
      localId: packageId,
    );
    final source = DiscoveredSource(
      gatewayId: gatewayId,
      sourceId: manifest.id,
      name: manifest.name,
      icon: manifest.icon,
      description: manifest.description,
      capabilities: manifest.capabilities,
      requiresAuth: manifest.auth?.required ?? false,
      manifest: manifest,
      isLocal: true,
    );
    final wasActive = _gatewayState.activeSourceId == manifest.id;
    _gatewayState = _gatewayState.copyWith(
      gateways: [
        ..._gatewayState.gateways.where((item) => item.id != gatewayId),
        gateway,
      ],
      sources: [
        ..._gatewayState.sources.where((item) => item.gatewayId != gatewayId),
        source,
      ],
    );
    await _gatewayStore.save(_gatewayState);
    if (select || wasActive) {
      await selectSource(source);
    } else {
      notifyListeners();
    }
    return source;
  }

  /// Edits a gateway's display name or address. The gateway keeps its id so
  /// cached manifests and the active source stay valid.
  Future<void> updateGateway(
    String gatewayId, {
    String? name,
    String? rawUrl,
  }) async {
    final old = _gatewayFor(gatewayId);
    if (old == null) return;
    var base = old.baseUrl;
    if (rawUrl != null && rawUrl.trim().isNotEmpty) {
      base = _trimTrailingSlash(_normalizeGateway(rawUrl).toString());
    }
    _setBusy(true);
    _error = null;
    final client = GatewayClient(baseUrl: base, clientId: _settings.clientId);
    try {
      try {
        // Optional: a source-list endpoint entered directly may not serve it.
        await client.meta();
      } on Object {
        // The source list below is the real contract.
      }
      final manifests = await client.sources();
      final trimmed = (name ?? old.name).trim();
      final gateway = GatewayConfig(
        id: old.id,
        baseUrl: base,
        name: trimmed.isEmpty ? Uri.parse(base).host : trimmed,
        apiKey: old.apiKey,
        lastOkAt: DateTime.now().toIso8601String(),
        kind: old.kind,
        localId: old.localId,
      );
      final active = activeSource;
      final activeHere = active?.gatewayId == old.id;
      final sources = [
        ..._gatewayState.sources.where((s) => s.gatewayId != old.id),
        ...manifests.map((manifest) => _discoveredFrom(old.id, manifest)),
      ];
      _gatewayState = _gatewayState.copyWith(
        gateways: [
          ..._gatewayState.gateways.where((g) => g.id != old.id),
          gateway,
        ],
        sources: sources,
      );
      if (activeHere) {
        final next = sources.where(
          (s) => s.sourceId == active!.sourceId && s.enabled,
        );
        if (next.isNotEmpty) {
          _gatewayState = _gatewayState.copyWith(
            activeSourceId: next.first.sourceId,
          );
          _activate(next.first);
        } else {
          _gatewayState = _gatewayState.copyWith(activeSourceId: '');
        }
      }
      await _gatewayStore.save(_gatewayState);
      notifyListeners();
      if (activeHere && _sourceApi != null) unawaited(refreshUi());
    } catch (error) {
      if (!_isStaleClient(error)) _error = _messageOf(error);
      rethrow;
    } finally {
      client.close();
      _setBusy(false);
    }
  }

  /// Removes one gateway (and its sources). If it owned the active source,
  /// another source or local mode takes over.
  Future<void> removeGateway(String gatewayId) async {
    final old = _gatewayFor(gatewayId);
    if (old == null) return;
    final removed = _gatewayState.sources
        .where((s) => s.gatewayId == gatewayId)
        .toList(growable: false);
    final remaining = _gatewayState.sources
        .where((s) => s.gatewayId != gatewayId)
        .toList(growable: false);
    final activeHere = activeSource?.gatewayId == gatewayId;
    final localApi = _localApis.remove(gatewayId);
    _localUi.remove(gatewayId);
    _gatewayState = _gatewayState.copyWith(
      gateways: _gatewayState.gateways.where((g) => g.id != gatewayId).toList(),
      sources: remaining,
      activeSourceId: activeHere ? '' : _gatewayState.activeSourceId,
    );
    if (activeHere) {
      if (localApi != null && localApi is ClosableSourceApi) {
        (localApi as ClosableSourceApi).close();
      }
      _client?.close();
      _client = null;
      _sourceApi = null;
      _uiManifest = null;
    } else if (localApi != null && localApi is ClosableSourceApi) {
      (localApi as ClosableSourceApi).close();
    }
    await _gatewayStore.save(_gatewayState);
    await _removeUnusedDecryptors(removed, remaining);
    if (old.kind == 'core' || old.id == localCoreGatewayId) {
      try {
        await _coreRemover?.call();
      } on Object {
        // The DLL may be loaded; its marker is cleaned on the next launch.
      }
    }
    notifyListeners();
    if (activeHere) {
      final next = remaining.where((s) => s.enabled);
      if (next.isNotEmpty) {
        await selectSource(next.first);
      } else {
        await enableLocalMode();
      }
    }
  }

  /// Deletes the decryptor DLLs a removed source installed, unless another
  /// installed source still declares the same module.
  Future<void> _removeUnusedDecryptors(
    List<DiscoveredSource> removed,
    List<DiscoveredSource> remaining,
  ) async {
    final registry = _decryptors;
    if (registry == null) return;
    String key(DecryptorSpec spec) => '${spec.id}\u0000${spec.version}';
    final inUse = <String>{};
    for (final source in remaining) {
      final manifest = source.manifest;
      // Without a manifest we cannot prove a module is unused; keep it.
      if (manifest == null) return;
      for (final spec in manifest.decryptors) {
        if (spec.id.isNotEmpty) inUse.add(key(spec));
      }
    }
    final unused = <DecryptorSpec>[];
    final seen = <String>{};
    for (final source in removed) {
      for (final spec
          in source.manifest?.decryptors ?? const <DecryptorSpec>[]) {
        if (!spec.downloadable) continue;
        final id = key(spec);
        if (inUse.contains(id) || !seen.add(id)) continue;
        unused.add(spec);
      }
    }
    if (unused.isEmpty) return;
    try {
      await registry.removeAll(unused);
    } on Object {
      // Deletion is best effort; a locked DLL is cleaned next launch.
    }
  }

  Future<void> selectSource(DiscoveredSource source) async {
    _preview = false;
    _gatewayState = _gatewayState.copyWith(
      activeSourceId: source.sourceId,
      localMode: false,
    );
    _activate(source);
    notifyListeners();
    await _gatewayStore.save(_gatewayState);
    // The cached UI manifest is enough to open the source. The refreshes used
    // to be awaited here, so choosing a source kept the chooser spinning for
    // two gateway round trips (and up to the full retry budget when the core
    // was still starting). Run them behind the page instead, after the first
    // feed request has had a moment to start.
    unawaited(() async {
      await Future<void>.delayed(const Duration(seconds: 2));
      if (activeSourceId == source.sourceId) await refreshUi();
    }());
  }

  /// Re-opens the active source so pages fetch from the current build. Used
  /// after a local source package was updated silently.
  Future<void> reloadActiveSource() async {
    final source = activeSource;
    if (source == null) return;
    _sourceRevision++;
    await selectSource(source);
  }

  Future<void> selectSourceById(String sourceId) async {
    for (final source in _gatewayState.sources) {
      if (source.sourceId == sourceId && source.enabled) {
        await selectSource(source);
        return;
      }
    }
  }

  Future<void> _refreshSources(String gatewayId) async {
    final client = _client;
    if (client == null) return;
    try {
      final manifests = await client.sources();
      final old = <String, DiscoveredSource>{
        for (final source in _gatewayState.sources)
          if (source.gatewayId == gatewayId) source.sourceId: source,
      };
      var changed = false;
      final next = <DiscoveredSource>[];
      for (final manifest in manifests) {
        final previous = old[manifest.id];
        if (previous == null ||
            previous.name != manifest.name ||
            previous.description != manifest.description ||
            !listEquals(previous.capabilities, manifest.capabilities)) {
          changed = true;
        }
        next.add(DiscoveredSource(
          gatewayId: gatewayId,
          sourceId: manifest.id,
          name: manifest.name,
          icon: manifest.icon,
          description: manifest.description,
          capabilities: manifest.capabilities,
          requiresAuth: manifest.auth?.required ?? false,
          enabled: previous?.enabled ?? true,
          isLocal: previous?.isLocal ?? _isLocalGateway(gatewayId),
          manifest: manifest,
        ));
      }
      if (!changed) return;
      _gatewayState = _gatewayState.copyWith(sources: [
        ..._gatewayState.sources.where((s) => s.gatewayId != gatewayId),
        ...next,
      ]);
      await _gatewayStore.save(_gatewayState);
      final active = activeSource;
      if (active != null && active.gatewayId == gatewayId) _activate(active);
      notifyListeners();
    } on Object {
      // Keep the cached discovery when the gateway is unreachable.
    }
  }

  /// The client is closed whenever the active source changes; a request that
  /// was in flight then fails with "Bad state: Client is closed". That is not
  /// a source failure, and it must not put a banner over the app — the page
  /// simply belongs to the gateway that was just replaced.
  static bool _isStaleClient(Object error) =>
      error is StateError &&
      '$error'.toLowerCase().contains('client is closed');

  Future<void> refreshUi() async {
    final source = activeSource;
    if (source == null || _client == null) return;
    // Installing the core tears the gateway down and brings it back; asking
    // for data in between only produces failures the user cannot act on.
    if (_corePending) return;
    final token = ++_refreshToken;
    // Capabilities and names are part of the source manifest and can change
    // server-side (e.g. a source gains auth). Refresh them every launch so a
    // cached discovery from an older build does not hide features.
    await _refreshSources(source.gatewayId);
    if (token != _refreshToken || activeSource?.sourceId != source.sourceId) {
      return;
    }
    final manifest = activeSource?.manifest;
    if (manifest != null) {
      unawaited(_ensureDecryptors(manifest.decryptors));
    }
    final client = _client;
    if (client == null) return;
    try {
      final raw = await client.uiJson(
        source.sourceId,
        clientPages: PageTypes.all,
      );
      // A source switch (or a second refresh) owns the screen now; an older
      // response must not replace its manifest.
      if (token != _refreshToken || activeSource?.sourceId != source.sourceId) {
        return;
      }
      // The manifest is fetched on every launch but only replaced when it
      // actually changed; a failed fetch keeps the cached one (set by
      // _activate), so the app still starts with the last good config.
      final encoded = jsonEncode(raw);
      final cached = _gatewayState.uiCache[source.cacheKey];
      if (cached != null && jsonEncode(cached) == encoded) {
        _error = null;
        return;
      }
      _uiManifest = UIManifest.fromJson(raw);
      _gatewayState = _gatewayState.copyWith(
        uiCache: {..._gatewayState.uiCache, source.cacheKey: raw},
      );
      await _gatewayStore.save(_gatewayState);
      _error = null;
    } catch (error) {
      // A cached menu stays usable when the gateway is unreachable.
      if (token == _refreshToken && !_isStaleClient(error)) {
        _error = _messageOf(error);
      }
    } finally {
      if (token == _refreshToken) {
        notifyListeners();
        // A source switch or a gateway restart can change which account is
        // signed in; reload it whenever the UI manifest settles.
        unawaited(refreshLogin());
      }
    }
  }

  Future<void> enableLocalMode() async {
    _preview = false;
    _client?.close();
    _client = null;
    _sourceApi = null;
    _uiManifest = null;
    _gatewayState = _gatewayState.copyWith(
      localMode: true,
      activeSourceId: '',
    );
    await _gatewayStore.save(_gatewayState);
    notifyListeners();
  }

  Future<void> leaveLocalMode() async {
    _gatewayState = _gatewayState.copyWith(localMode: false);
    await _gatewayStore.save(_gatewayState);
    notifyListeners();
  }

  /// Debug-only demo data. Not persisted; not a user-visible source.
  Future<void> startPreview() async {
    try {
      final api = await PreviewSourceApi.load();
      _preview = true;
      _sourceApi = api;
      _uiManifest = api.ui;
      _error = null;
    } catch (error) {
      _error = _messageOf(error);
    }
    notifyListeners();
  }

  Future<void> exitPreview() async {
    _preview = false;
    _sourceApi = null;
    _uiManifest = null;
    final source = activeSource;
    if (source != null) {
      _activate(source);
    }
    notifyListeners();
  }

  Future<void> updateSettings(AppSettings next) async {
    _settings = next;
    AppLog.setDiagnostic(next.diagnosticLogging);
    await _settingsStore.save(_settings);
    notifyListeners();
  }

  Future<void> setShowRecommendedSources(bool value) async {
    if (_settings.showRecommendedSources == value) return;
    await updateSettings(
      _settings.copyWith(showRecommendedSources: value),
    );
  }

  void setPendingLocalFile(String path) {
    _pendingLocalPath = path;
    notifyListeners();
  }

  String? consumePendingLocalFile() {
    final path = _pendingLocalPath;
    _pendingLocalPath = null;
    return path;
  }

  /// A source link handed over by the website (`freeplayer://source?url=…`).
  String? _pendingSourceUrl;

  String? get pendingSourceUrl => _pendingSourceUrl;

  void setPendingSourceUrl(String url) {
    _pendingSourceUrl = url;
    notifyListeners();
  }

  String? consumePendingSourceUrl() {
    final url = _pendingSourceUrl;
    _pendingSourceUrl = null;
    return url;
  }

  GatewayConfig? _gatewayFor(String gatewayId) {
    for (final gateway in _gatewayState.gateways) {
      if (gateway.id == gatewayId) return gateway;
    }
    return null;
  }

  bool _isLocalGateway(String gatewayId) {
    final gateway = _gatewayFor(gatewayId);
    return gateway != null && gateway.kind != 'remote';
  }

  void _activate(DiscoveredSource source) {
    final gateway = _gatewayFor(source.gatewayId);
    if (gateway == null) {
      _sourceApi = null;
      _uiManifest = null;
      return;
    }
    if (gateway.kind == 'local-js') {
      _client?.close();
      _client = null;
      _sourceApi = _localApis[gateway.id];
      _uiManifest = _localUi[gateway.id];
      _error = _sourceApi == null ? '本地源尚未加载' : null;
      return;
    }
    // A login belongs to the source, not to one client instance: carry it
    // over or switching away and back silently logs the user out.
    final saved = _client?.credentials ?? <String, Map<String, String>>{};
    _client?.close();
    final client = GatewayClient(
      baseUrl: gateway.baseUrl,
      clientId: _settings.clientId,
    )..restoreCredentials(saved);
    _client = client;
    final manifest = source.manifest ??
        SourceManifest(
          id: source.sourceId,
          name: source.name,
          protocol: '1',
          description: source.description,
          icon: source.icon,
          capabilities: source.capabilities,
        );
    _sourceApi = GatewaySourceApi(client, manifest);
    _uiManifest = _gatewayState.uiFor(source);
  }

  /// Installs hash-pinned decryption modules declared by the active source.
  /// A failed download never blocks browsing; the source can still serve
  /// plaintext or fail the play request with a decryptor error.
  Future<void> _ensureDecryptors(List<DecryptorSpec> specs) async {
    final registry = _decryptors;
    if (registry == null || specs.isEmpty) return;
    try {
      await registry.ensureAll(specs);
    } on Object {
      // Keep the source usable; playback reports the missing module.
    }
  }

  DiscoveredSource _discoveredFrom(
    String gatewayId,
    SourceManifest manifest, {
    bool isLocal = false,
  }) {
    return DiscoveredSource(
      gatewayId: gatewayId,
      sourceId: manifest.id,
      name: manifest.name,
      icon: manifest.icon,
      description: manifest.description,
      capabilities: manifest.capabilities,
      requiresAuth: manifest.auth?.required ?? false,
      isLocal: isLocal,
      manifest: manifest,
    );
  }

  Uri _normalizeGateway(String rawUrl) {
    final trimmed = rawUrl.trim();
    final uri = Uri.tryParse(trimmed);
    if (uri == null ||
        (uri.scheme != 'http' && uri.scheme != 'https') ||
        uri.host.isEmpty) {
      throw const SpException(
        SpErrorCode.badRequest,
        '地址需要以 http:// 或 https:// 开头',
      );
    }
    return uri;
  }

  String _trimTrailingSlash(String value) {
    var result = value;
    while (result.endsWith('/')) {
      result = result.substring(0, result.length - 1);
    }
    return result;
  }

  String _messageOf(Object error) => describeGatewayError(error);

  void _setBusy(bool value) {
    _busy = value;
    notifyListeners();
  }

  @override
  void dispose() {
    for (final api in _localApis.values) {
      if (api is ClosableSourceApi) (api as ClosableSourceApi).close();
    }
    _localApis.clear();
    _client?.close();
    super.dispose();
  }
}

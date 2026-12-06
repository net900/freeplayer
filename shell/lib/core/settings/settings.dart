import 'dart:math';

import 'package:flutter/material.dart' show ThemeMode;

import '../sp/models.dart';
import '../sp/quality.dart';

enum StartPage { lastLocation, fixedPage, home }

enum PlayerKernel { auto, system, builtin }

/// Client settings from PRD §18.2. Defaults live here, never inline in pages.
class AppSettings {
  const AppSettings({
    required this.clientId,
    this.themeMode = ThemeMode.system,
    // Short dramas top out at 1080p upstream; pin it instead of settling for
    // whatever a source happens to list first.
    this.defaultQuality = '1080p',
    this.downloadQuality = Quality.auto,
    this.maxConcurrentDownloads = 3,
    this.downloadSegments = 6,
    this.downloadDirectory = '',
    this.offlineQuotaGB = 20,
    this.autoPlayNext = true,
    this.rememberProgress = true,
    this.aggregateSearch = true,
    this.startPage = StartPage.lastLocation,
    this.allowWebview = false,
    this.playerKernel = PlayerKernel.auto,
    this.decryptorDirectory = './decryptors',
    this.danmakuFontSize = 16,
    this.danmakuOpacity = 1.0,
    this.danmakuSpeed = 1.0,
    this.danmakuRows = 0,
    this.danmakuDensity = 1.0,
    this.danmakuHideDuplicate = false,
    this.danmakuAntiOcclusion = false,
    this.volume = 1.0,
    this.preloadAhead = 4,
    this.throttleOnMobile = true,
    this.updateDeclinedKey = '',
    this.showRecommendedSources = true,
    this.legacySourcesRemoved = false,
    this.diagnosticLogging = false,
  });

  final String clientId;
  final ThemeMode themeMode;
  final String defaultQuality;
  final String downloadQuality;
  final int maxConcurrentDownloads;

  /// Parallel HLS segment connections used by one download.
  final int downloadSegments;
  final String downloadDirectory;
  final int offlineQuotaGB;
  final bool autoPlayNext;
  final bool rememberProgress;
  final bool aggregateSearch;
  final StartPage startPage;
  final bool allowWebview;
  final PlayerKernel playerKernel;
  final String decryptorDirectory;

  /// Danmaku overlay: text size, ink opacity and travel speed (1.0 = normal).
  final double danmakuFontSize;
  final double danmakuOpacity;
  final double danmakuSpeed;

  /// Lane count; 0 means fit as many as the safe band allows.
  final int danmakuRows;

  /// Share of incoming lines kept, 0.3..1.0. Lower values thin out the
  /// overlay without changing lane spacing.
  final double danmakuDensity;

  /// Drop the same text repeated inside a short window.
  final bool danmakuHideDuplicate;

  /// Confine scrolling lines to the upper safe band so the bottom captions,
  /// player controls and the top title do not sit under danmaku.
  final bool danmakuAntiOcclusion;

  /// Player volume, so a new page and a preloaded engine start at the level
  /// the user set instead of 100%.
  final double volume;

  /// How many upcoming works/episodes are opened paused in spare engines.
  final int preloadAhead;

  /// Data saver: on a cellular connection the player drops to a capped
  /// quality and skips neighbour preloading. WiFi is untouched.
  final bool throttleOnMobile;

  /// The build the user dismissed ("稍后再说"); the same build is not
  /// prompted again. A repack changes the key and may prompt again.
  final String updateDeclinedKey;

  /// Whether the source page shows the website's recommended list.
  final bool showRecommendedSources;

  /// One-time cleanup flag for the old pre-added 555 / Hongguo entries.
  final bool legacySourcesRemoved;

  /// Writes playback/gateway diagnostics to logs/app.log. Off by default;
  /// crashes are still recorded. Useful when a single episode will not play.
  final bool diagnosticLogging;

  AppSettings copyWith({
    ThemeMode? themeMode,
    String? defaultQuality,
    String? downloadQuality,
    int? maxConcurrentDownloads,
    int? downloadSegments,
    String? downloadDirectory,
    int? offlineQuotaGB,
    bool? autoPlayNext,
    bool? rememberProgress,
    bool? aggregateSearch,
    StartPage? startPage,
    bool? allowWebview,
    PlayerKernel? playerKernel,
    String? decryptorDirectory,
    double? danmakuFontSize,
    double? danmakuOpacity,
    double? danmakuSpeed,
    int? danmakuRows,
    double? danmakuDensity,
    bool? danmakuHideDuplicate,
    bool? danmakuAntiOcclusion,
    double? volume,
    int? preloadAhead,
    bool? throttleOnMobile,
    String? updateDeclinedKey,
    bool? showRecommendedSources,
    bool? legacySourcesRemoved,
    bool? diagnosticLogging,
  }) {
    return AppSettings(
      clientId: clientId,
      themeMode: themeMode ?? this.themeMode,
      defaultQuality: defaultQuality ?? this.defaultQuality,
      downloadQuality: downloadQuality ?? this.downloadQuality,
      maxConcurrentDownloads:
          maxConcurrentDownloads ?? this.maxConcurrentDownloads,
      downloadSegments: downloadSegments ?? this.downloadSegments,
      downloadDirectory: downloadDirectory ?? this.downloadDirectory,
      offlineQuotaGB: offlineQuotaGB ?? this.offlineQuotaGB,
      autoPlayNext: autoPlayNext ?? this.autoPlayNext,
      rememberProgress: rememberProgress ?? this.rememberProgress,
      aggregateSearch: aggregateSearch ?? this.aggregateSearch,
      startPage: startPage ?? this.startPage,
      allowWebview: allowWebview ?? this.allowWebview,
      playerKernel: playerKernel ?? this.playerKernel,
      decryptorDirectory: decryptorDirectory ?? this.decryptorDirectory,
      danmakuFontSize: danmakuFontSize ?? this.danmakuFontSize,
      danmakuOpacity: danmakuOpacity ?? this.danmakuOpacity,
      danmakuSpeed: danmakuSpeed ?? this.danmakuSpeed,
      danmakuRows: danmakuRows ?? this.danmakuRows,
      danmakuDensity: danmakuDensity ?? this.danmakuDensity,
      danmakuHideDuplicate:
          danmakuHideDuplicate ?? this.danmakuHideDuplicate,
      danmakuAntiOcclusion:
          danmakuAntiOcclusion ?? this.danmakuAntiOcclusion,
      volume: volume ?? this.volume,
      preloadAhead: preloadAhead ?? this.preloadAhead,
      throttleOnMobile: throttleOnMobile ?? this.throttleOnMobile,
      updateDeclinedKey: updateDeclinedKey ?? this.updateDeclinedKey,
      showRecommendedSources:
          showRecommendedSources ?? this.showRecommendedSources,
      legacySourcesRemoved: legacySourcesRemoved ?? this.legacySourcesRemoved,
      diagnosticLogging: diagnosticLogging ?? this.diagnosticLogging,
    );
  }

  Map<String, dynamic> toJson() => {
        'client_id': clientId,
        'theme_mode': _themeModeName(themeMode),
        'default_quality': defaultQuality,
        'download_quality': downloadQuality,
        'max_concurrent_downloads': maxConcurrentDownloads,
        'download_segments': downloadSegments,
        'download_directory': downloadDirectory,
        'offline_quota_gb': offlineQuotaGB,
        'auto_play_next': autoPlayNext,
        'remember_progress': rememberProgress,
        'aggregate_search': aggregateSearch,
        'start_page': startPage.name,
        'allow_webview': allowWebview,
        'player_kernel': playerKernel.name,
        'decryptor_directory': decryptorDirectory,
        'danmaku_font_size': danmakuFontSize,
        'danmaku_opacity': danmakuOpacity,
        'danmaku_speed': danmakuSpeed,
        'danmaku_rows': danmakuRows,
        'danmaku_density': danmakuDensity,
        'danmaku_hide_duplicate': danmakuHideDuplicate,
        'danmaku_anti_occlusion': danmakuAntiOcclusion,
        'volume': volume,
        'preload_ahead': preloadAhead,
        'throttle_on_mobile': throttleOnMobile,
        'update_declined_key': updateDeclinedKey,
        'show_recommended_sources': showRecommendedSources,
        'legacy_sources_removed': legacySourcesRemoved,
        'diagnostic_logging': diagnosticLogging,
      };

  factory AppSettings.fromJson(
    Map<String, dynamic> json, {
    required String clientId,
    required String fallbackDownloadDirectory,
  }) {
    final defaults = AppSettings(
      clientId: clientId,
      downloadDirectory: fallbackDownloadDirectory,
    );
    final concurrency = intOr(
        json['max_concurrent_downloads'], defaults.maxConcurrentDownloads);
    final quota = intOr(json['offline_quota_gb'], defaults.offlineQuotaGB);
    final segments = intOr(json['download_segments'], defaults.downloadSegments);
    return AppSettings(
      clientId: clientId,
      themeMode: _themeMode(str(json['theme_mode'])),
      defaultQuality:
          _quality(str(json['default_quality']), defaults.defaultQuality),
      downloadQuality:
          _quality(str(json['download_quality']), defaults.downloadQuality),
      maxConcurrentDownloads: concurrency.clamp(1, 5),
      downloadSegments: segments.clamp(1, 12),
      downloadDirectory: str(json['download_directory']).isEmpty
          ? fallbackDownloadDirectory
          : str(json['download_directory']),
      offlineQuotaGB: quota.clamp(5, 200),
      autoPlayNext: boolOr(json['auto_play_next'], defaults.autoPlayNext),
      rememberProgress:
          boolOr(json['remember_progress'], defaults.rememberProgress),
      aggregateSearch:
          boolOr(json['aggregate_search'], defaults.aggregateSearch),
      startPage: _startPage(str(json['start_page'])),
      allowWebview: boolOr(json['allow_webview'], defaults.allowWebview),
      playerKernel: _playerKernel(str(json['player_kernel'])),
      decryptorDirectory: str(json['decryptor_directory']).isEmpty
          ? defaults.decryptorDirectory
          : str(json['decryptor_directory']),
      danmakuFontSize: (json['danmaku_font_size'] is num
              ? (json['danmaku_font_size'] as num).toDouble()
              : defaults.danmakuFontSize)
          .clamp(12.0, 28.0),
      danmakuOpacity: (json['danmaku_opacity'] is num
              ? (json['danmaku_opacity'] as num).toDouble()
              : defaults.danmakuOpacity)
          .clamp(0.25, 1.0),
      danmakuSpeed: (json['danmaku_speed'] is num
              ? (json['danmaku_speed'] as num).toDouble()
              : defaults.danmakuSpeed)
          .clamp(0.5, 2.5),
      danmakuRows:
          intOr(json['danmaku_rows'], defaults.danmakuRows).clamp(0, 12),
      danmakuDensity: (json['danmaku_density'] is num
              ? (json['danmaku_density'] as num).toDouble()
              : defaults.danmakuDensity)
          .clamp(0.3, 1.0),
      danmakuHideDuplicate: json['danmaku_hide_duplicate'] is bool
          ? json['danmaku_hide_duplicate'] as bool
          : defaults.danmakuHideDuplicate,
      danmakuAntiOcclusion: json['danmaku_anti_occlusion'] is bool
          ? json['danmaku_anti_occlusion'] as bool
          : defaults.danmakuAntiOcclusion,
      volume: (json['volume'] is num
              ? (json['volume'] as num).toDouble()
              : defaults.volume)
          .clamp(0.0, 1.0),
      preloadAhead:
          intOr(json['preload_ahead'], defaults.preloadAhead).clamp(1, 4),
      throttleOnMobile:
          boolOr(json['throttle_on_mobile'], defaults.throttleOnMobile),
      updateDeclinedKey: str(json['update_declined_key']),
      showRecommendedSources: boolOr(
        json['show_recommended_sources'],
        defaults.showRecommendedSources,
      ),
      legacySourcesRemoved: boolOr(
        json['legacy_sources_removed'],
        defaults.legacySourcesRemoved,
      ),
      diagnosticLogging: boolOr(
        json['diagnostic_logging'],
        defaults.diagnosticLogging,
      ),
    );
  }

  static String newClientId() {
    final random = Random.secure();
    final buffer = StringBuffer();
    for (var i = 0; i < 16; i++) {
      buffer.write(random.nextInt(256).toRadixString(16).padLeft(2, '0'));
    }
    return buffer.toString();
  }
}

String _themeModeName(ThemeMode mode) {
  switch (mode) {
    case ThemeMode.light:
      return 'light';
    case ThemeMode.dark:
      return 'dark';
    case ThemeMode.system:
      return 'system';
  }
}

ThemeMode _themeMode(String value) {
  switch (value) {
    case 'light':
      return ThemeMode.light;
    case 'dark':
      return ThemeMode.dark;
    default:
      return ThemeMode.system;
  }
}

String _quality(String value, String fallback) =>
    Quality.options.contains(value) ? value : fallback;

StartPage _startPage(String value) {
  for (final page in StartPage.values) {
    if (page.name == value) return page;
  }
  return StartPage.lastLocation;
}

PlayerKernel _playerKernel(String value) {
  for (final kernel in PlayerKernel.values) {
    if (kernel.name == value) return kernel;
  }
  return PlayerKernel.auto;
}

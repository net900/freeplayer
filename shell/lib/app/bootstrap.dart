import 'dart:async';
import 'dart:io';

import 'package:flutter/foundation.dart';

import '../core/decryptor/cenc_native.dart';
import '../core/decryptor/decryptor_registry.dart';
import '../core/downloads/download_manager.dart';
import '../core/gateway/core_download.dart';
import '../core/gateway/downloaded_gateway.dart';
import '../core/gateway/local_core.dart';
import '../core/library/local_library.dart';
import '../core/local_source/local_sources_service.dart';
import '../core/local/file_association.dart';
import '../core/logging/app_log.dart';
import '../core/local/url_scheme.dart';
import '../core/pages/page_builders.dart';
import '../core/platform/platform.dart';
import '../core/renderer/page_registry.dart';
import '../core/settings/settings_store.dart';
import '../core/storage/library_db.dart';
import '../core/storage/local_store.dart';
import '../core/storage/paths.dart';
import '../core/gateway/gateway_store.dart';
import 'app_config.dart';
import 'app_controller.dart';
import 'app_navigator.dart';
import 'local_playlist_state.dart';
import 'local_window_mode.dart';

class AppServices {
  const AppServices({
    required this.controller,
    required this.library,
    required this.pageRegistry,
    required this.fileAssociation,
    required this.decryptorRegistry,
    required this.downloads,
    required this.navigator,
    required this.localPlaylist,
    required this.windowMode,
    required this.localCore,
    required this.downloadedGateway,
    required this.localSources,
  });

  final AppController controller;
  final LocalLibrary library;
  final PageRegistry pageRegistry;
  final FileAssociationService fileAssociation;
  final DecryptorRegistry decryptorRegistry;
  final DownloadManager downloads;
  final AppNavigator navigator;
  final LocalPlaylistState localPlaylist;
  final LocalWindowMode windowMode;
  final LocalCore localCore;
  final DownloadedGateway downloadedGateway;
  final LocalSourcesService localSources;
}

Future<AppServices> bootstrap() async {
  await initPlatformDirectories();
  if (isAndroidPlatform) {
    // Probe the packaged decryptor once so a packaging regression shows in
    // logcat instead of only when an encrypted episode is opened.
    final cenc = CencNative.ensureLoaded();
    debugPrint('freeplayer android cenc: ${cenc == null ? 'unavailable' : 'loaded'}');
  }
  // Before anything loads a DLL, finish deletions left by a source removed
  // while its module was still mapped in the previous session.
  final decryptorRegistry = DecryptorRegistry();
  await decryptorRegistry.cleanupPendingRemoval();
  if (isDesktopPlatform) {
    // The core is a Windows DLL installed beside the executable; mobile has
    // no such file to clean up.
    await CoreDownload().cleanupPendingRemoval();
  }
  final controller = AppController(
    settingsStore: SettingsStore.createDefault(),
    gatewayStore: GatewayStore(LocalStore(appDataFile('gateways.json'))),
    decryptors: decryptorRegistry,
  );
  await controller.init();
  // Android only: watch Wi-Fi vs cellular for the data saver.
  controller.watchNetwork();
  // AppLog is installed before settings load; apply the saved switch now.
  AppLog.setDiagnostic(controller.settings.diagnosticLogging);
  // SQLite (Windows built-in) replaces the single JSON file that was
  // re-encoded on every progress tick; the JSON store stays as a fallback
  // and its contents are imported once.
  final library = LocalLibrary(
    LocalStore(appDataFile('library.json')),
    db: LibraryDb.open(appDataFile('library.db').path),
  );
  final downloads = DownloadManager(
    library: library,
    settings: () => controller.settings,
  );
  unawaited(downloads.load());
  final localPlaylist = LocalPlaylistState(
    store: LocalStore(appDataFile('playlist.json')),
  );
  await localPlaylist.load();
  final localCore = LocalCore();
  final downloadedGateway = DownloadedGateway();
  final localSources = LocalSourcesService(
    LocalStore(appDataFile('local_sources.json')),
  );
  await localSources.load();
  final services = AppServices(
    controller: controller,
    library: library,
    pageRegistry: buildPageRegistry(),
    fileAssociation: FileAssociationService(),
    decryptorRegistry: decryptorRegistry,
    downloads: downloads,
    navigator: AppNavigator(),
    localPlaylist: localPlaylist,
    windowMode: LocalWindowMode(),
    localCore: localCore,
    downloadedGateway: downloadedGateway,
    localSources: localSources,
  );
  await localSources.restore(controller);
  controller.setCoreInstaller(() => installSourceCore(services));
  controller.setCoreRemover(() => removeSourceCore(services));
  // Lets the website hand a source to the app with one click.
  unawaited(registerSourceUrlScheme());
  return services;
}

/// Name shown while the core DLL is being replaced at launch.
const String coreUpdateName = '资源核心';

/// Downloads the source core when the Hongguo source is installed. Called
/// from `addGateway`, so the download belongs to the install action instead
/// of every launch.
Future<bool> installSourceCore(AppServices services) async {
  // Android runs a downloaded gateway binary; Windows downloads the DLL.
  if (Platform.isAndroid) {
    return _startDownloadedGateway(services, showProgress: true);
  }
  if (!Platform.isWindows) return false;
  final controller = services.controller;
  final installed = LocalCore.findLibrary();
  if (installed != null) {
    // Re-adding the source cancels a pending deletion from the previous
    // removal while the DLL was still loaded.
    try {
      final marker = File('$installed.remove');
      if (marker.existsSync()) marker.deleteSync();
    } on Object {
      // Best effort.
    }
  }
  final showProgress = installed == null;
  if (showProgress) controller.setCorePending(true);
  // One progress update per 200 ms: each notification rebuilds the shell.
  var lastReportMs = 0;
  try {
    await CoreDownload().ensure(
      onProgress: showProgress
          ? (received, total) {
              final now = DateTime.now().millisecondsSinceEpoch;
              if (now - lastReportMs < 200) return;
              lastReportMs = now;
              controller.setCoreDownload(
                CoreDownloadState(received: received, total: total),
              );
            }
          : null,
    );
  } finally {
    if (showProgress) {
      controller.setCorePending(false);
      controller.setCoreDownload(null);
    }
  }
  if (LocalCore.findLibrary() == null) return false;
  final url = await services.localCore.start();
  if (url == null) return false;
  await controller.attachLocalCore(url);
  return true;
}

/// Removes the core with its source: the DLL on Windows, the downloaded
/// gateway binary on Android.
Future<void> removeSourceCore(AppServices services) async {
  if (Platform.isAndroid) {
    await services.downloadedGateway.removeInstalled();
    return;
  }
  if (!isDesktopPlatform) return;
  services.localCore.stop();
  await CoreDownload().removeInstalled();
}

/// Starts the Android gateway: version check, download when needed, launch
/// through the system linker, then register it like the desktop core.
Future<bool> _startDownloadedGateway(
  AppServices services, {
  bool showProgress = true,
}) async {
  final controller = services.controller;
  if (showProgress) controller.setCorePending(true);
  var lastReportMs = 0;
  try {
    final url = await services.downloadedGateway.start(
      onProgress: showProgress
          ? (received, total) {
              final now = DateTime.now().millisecondsSinceEpoch;
              if (now - lastReportMs < 200) return;
              lastReportMs = now;
              controller.setCoreDownload(
                CoreDownloadState(received: received, total: total),
              );
            }
          : null,
    );
    if (url == null) return false;
    await controller.attachLocalCore(url);
    return true;
  } on Object {
    return false;
  } finally {
    if (showProgress) {
      controller.setCorePending(false);
      controller.setCoreDownload(null);
    }
  }
}

/// Startup path for the core, when its Hongguo source is present.
///
/// The DLL lives next to the executable, so it does not survive a move to a
/// new install folder while the source does — the source would then point at
/// a loopback address nothing is listening on. That case downloads the core
/// again; an installed DLL is only compared by SHA-256 and replaced when the
/// announced build differs, so a normal launch never downloads it.
///
/// A replacement is visible: the shell shows the download with its progress
/// and restarts the app once the update pass is over.
Future<void> startCore(AppServices services) async {
  if (!Platform.isWindows && !Platform.isAndroid) return;
  final controller = services.controller;
  final hasHongguo =
      controller.enabledSources.any((s) => s.sourceId == coreSourceId);
  if (!hasHongguo) return;
  if (!Platform.isWindows) {
    // Android: check the announced build, download it when it differs and
    // run it. The download is visible while it happens.
    controller.setCoreStarting(true);
    try {
      await _startDownloadedGateway(services);
    } on Object {
      // A failed gateway must never keep the app from opening.
    } finally {
      controller.setCoreStarting(false);
    }
    return;
  }
  if (LocalCore.findLibrary() == null) {
    // Recovery, not a routine download: the source is installed but its core
    // is gone. Progress is shown because this is ~10 MB.
    controller.setCoreStarting(true);
    try {
      await installSourceCore(services);
    } finally {
      controller.setCoreStarting(false);
    }
    return;
  }
  // The update check must run before the DLL is loaded: Windows cannot replace
  // a mapped DLL, so updating a running core would fail. While the check and
  // the start run, pages wait instead of calling the previous session's port.
  controller.setCoreStarting(true);
  controller.beginUpdatePass();
  var updating = false;
  var replaced = false;
  try {
    await CoreDownload().ensure(
      onUpdateStart: () {
        updating = true;
        controller.beginSourceUpdate(coreUpdateName);
      },
      onProgress: controller.reportUpdateProgress,
      onReplaced: () => replaced = true,
    );
    if (LocalCore.findLibrary() == null) return;
    final url = await services.localCore.start();
    if (url != null) await controller.attachLocalCore(url);
  } on Object {
    // A failed check must never keep the app from opening.
  } finally {
    if (updating) controller.endSourceUpdate(coreUpdateName, updated: replaced);
    controller.endUpdatePass();
    controller.setCoreStarting(false);
  }
}

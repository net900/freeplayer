import 'dart:async';
import 'dart:io';

import 'package:flutter/foundation.dart';
import 'package:flutter/scheduler.dart';
import 'package:flutter/semantics.dart';
import 'package:flutter/services.dart';
import 'package:flutter/widgets.dart';

import 'app/app.dart';
import 'app/bootstrap.dart';
import 'core/agent_bridge/agent_bridge.dart';
import 'core/local/local_media.dart';
import 'core/platform/mobile_launch.dart';
import 'core/platform/platform.dart';
import 'core/storage/paths.dart';
import 'core/window/window_controls.dart';
import 'core/logging/app_log.dart';
import 'core/local/single_instance.dart';

const bool _previewFromEnv = bool.fromEnvironment('PREVIEW');
// UI automation needs the semantics tree published even without a screen
// reader. Building it costs frame time, so it is opt-in for release builds.
const bool _uiAutomation = bool.fromEnvironment('FP_UI_AUTOMATION');
// Opt-in frame timing log. Debug builds are already slower; writing a line to
// disk from the frame callback makes the stutter it is trying to measure
// worse.
const bool _frameLog = bool.fromEnvironment('FP_FRAME_LOG');

/// The website can hand a source to the app with `freeplayer://source?url=…`.
String? _sourceLink(List<String> args) {
  for (final arg in args) {
    if (arg.startsWith('freeplayer://')) return arg;
  }
  return null;
}

Future<void> main(List<String> args) async {
  WidgetsFlutterBinding.ensureInitialized();
  // Android has no APPDATA and its executable lives on a read-only
  // partition; the sandbox paths must exist before any store or the log.
  await initPlatformDirectories();
  AppLog.install();
  if (isMobilePlatform) {
    await SystemChrome.setEnabledSystemUIMode(SystemUiMode.edgeToEdge);
  }
  // Detailed timing log while testing. Aggregate every two seconds so a slow
  // machine can be compared across renderers without flooding app.log.
  if (_frameLog) {
    AppLog.setDiagnostic(true);
    var frames = 0;
    var buildMs = 0;
    var rasterMs = 0;
    var over33 = 0;
    var worst = 0;
    var lastFlush = DateTime.now().millisecondsSinceEpoch;
    SchedulerBinding.instance.addTimingsCallback((timings) {
      for (final timing in timings) {
        frames++;
        buildMs += timing.buildDuration.inMilliseconds;
        rasterMs += timing.rasterDuration.inMilliseconds;
        final total = timing.totalSpan.inMilliseconds;
        if (total >= 33) over33++;
        if (total > worst) worst = total;
      }
      final now = DateTime.now().millisecondsSinceEpoch;
      if (frames == 0 || now - lastFlush < 2000) return;
      AppLog.write(
        'perf frames=$frames avgBuild=${buildMs ~/ frames}ms '
        'avgRaster=${rasterMs ~/ frames}ms over33=$over33 worst=$worst ms',
      );
      frames = 0;
      buildMs = 0;
      rasterMs = 0;
      over33 = 0;
      worst = 0;
      lastFlush = now;
    });
  }
  // Screen readers turn semantics on by themselves. Publishing the whole tree
  // for every debug run cost tens of milliseconds per frame and made the app
  // feel broken; only explicit UI automation opts in now.
  if (_uiAutomation) {
    SemanticsBinding.instance.ensureSemantics();
  }
  // Covers decode at their display size now; cap the cache anyway so a long
  // browsing session cannot grow it without bound.
  final imageCache = PaintingBinding.instance.imageCache;
  imageCache.maximumSize = 300;
  imageCache.maximumSizeBytes = 64 << 20;

  // Android hands its launch intent (share sheet, "open with", a source
  // link) to MainActivity; the desktop keeps command-line arguments and the
  // single-instance handoff.
  final launchPath =
      isDesktopPlatform ? LocalMedia.firstLaunchPath(args) : null;
  final launchSource = isDesktopPlatform ? _sourceLink(args) : null;
  final services = await bootstrap();

  // Debug (or an explicit FP_AGENT_BRIDGE define) exposes the app to the
  // agent bridge: structured tree, input, screenshots and per-step timings.
  // It is a no-op in a normal release build.
  await AgentBridge.instance.start(services);

  if (isDesktopPlatform) {
    final isPrimary = await SingleInstance.claim(
      (value) async {
        if (value.startsWith('freeplayer://')) {
          services.controller.setPendingSourceUrl(value);
        } else {
          services.controller.setPendingLocalFile(value);
        }
      },
      onActivate: WindowControls.activate,
    );
    if (!isPrimary) {
      // Never a second window: hand the link to the running instance, ask it
      // to come to the front, then leave.
      await SingleInstance.forward(launchSource ?? launchPath ?? '');
      if (await SingleInstance.isPrimaryAlive()) {
        await SingleInstance.release();
        exit(0);
      }
      // Port taken by an unrelated process: keep going as a normal window.
    }
  }

  // Only the instance that actually runs the app checks and starts the core.
  // It is installed with the Hongguo source; startup only checks for updates.
  unawaited(startCore(services));

  if (launchSource != null) {
    services.controller.setPendingSourceUrl(launchSource);
  } else if (launchPath != null) {
    services.controller.setPendingLocalFile(launchPath);
  }

  // Debug-only UI preview: `--preview`, or `--dart-define=PREVIEW=true`
  // when running through `flutter run`.
  if (kDebugMode && (args.contains('--preview') || _previewFromEnv)) {
    await services.controller.startPreview();
  }

  runApp(AgentBridge.instance.wrap(FreePlayerApp(services: services)));
  if (isMobilePlatform) {
    // Installed after the first frame so the shell is already listening for
    // the pending source/file notification.
    MobileLaunch.install(services.controller);
  }
}

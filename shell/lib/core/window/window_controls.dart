import 'dart:io';

import 'package:flutter/services.dart';

import '../platform/platform.dart';

/// Bridge to the native runner. The window is frameless, so dragging,
/// minimizing, maximizing and closing are driven by the Flutter title bar.
///
/// Android has no frameless window: the chrome is hidden there and the
/// player's fullscreen button maps to the system UI instead.
class WindowControls {
  static const MethodChannel _channel = MethodChannel('free_player/window');

  /// Hands the drag to the OS. This is the only way to keep the window under
  /// the cursor without feedback: the pointer's local coordinates shift as the
  /// window moves, so a Flutter-driven delta loop jitters.
  static Future<void> drag() async {
    if (!isDesktopPlatform) return;
    await _invoke('drag');
  }

  /// Starts a native resize from the given edge/corner.
  static Future<void> startResize(String edge) async {
    if (!isDesktopPlatform) return;
    await _invoke('startResize', {'edge': edge});
  }

  static Future<void> minimize() async {
    if (!isDesktopPlatform) return;
    await _invoke('minimize');
  }

  /// Brings the running window to the front (restoring it when minimised).
  /// A second launch hands its link over and asks for this instead of opening
  /// another window.
  static Future<void> activate() async {
    if (!isDesktopPlatform) return;
    await _invoke('activate');
  }

  static Future<bool> toggleMaximize() async {
    if (!isDesktopPlatform) return false;
    try {
      return await _channel.invokeMethod<bool>('toggleMaximize') ?? false;
    } on MissingPluginException {
      return false;
    } on PlatformException {
      return false;
    }
  }

  /// Resizes the window to a logical size. Used by the agent bridge to test
  /// the narrow/mobile layout without rebuilding with FP_MOBILE_UI.
  static Future<void> setSize(double width, double height) async {
    if (!isDesktopPlatform) return;
    if (width <= 0 || height <= 0) return;
    await _invoke('setSize', {'width': width, 'height': height});
  }

  static Future<bool> isMaximized() async {
    if (!isDesktopPlatform) return false;
    try {
      return await _channel.invokeMethod<bool>('isMaximized') ?? false;
    } on MissingPluginException {
      return false;
    } on PlatformException {
      return false;
    }
  }

  static Future<void> close() async {
    if (isMobilePlatform) {
      await SystemNavigator.pop();
      return;
    }
    await _invoke('close');
  }

  /// Borderless monitor-sized window for the player. The Flutter title bar is
  /// hidden by AppController.immersive at the same time.
  static Future<void> setFullscreen(bool on) async {
    if (isMobilePlatform) {
      try {
        await SystemChrome.setEnabledSystemUIMode(
          on ? SystemUiMode.immersiveSticky : SystemUiMode.edgeToEdge,
        );
      } on Object {
        // A platform without system UI modes ignores this.
      }
      return;
    }
    try {
      await _channel.invokeMethod<bool>('setFullscreen', {'on': on});
    } on MissingPluginException {
      // Not running on Windows.
    } on PlatformException {
      // A rejected native call must not crash the shell.
    }
  }

  static Future<void> _invoke(String method, [Object? arguments]) async {
    if (Platform.isAndroid || Platform.isIOS) return;
    try {
      await _channel.invokeMethod<void>(method, arguments);
    } on MissingPluginException {
      // Not running on Windows (e.g. a widget test): no-op.
    } on PlatformException {
      // A rejected native call must not crash the shell.
    }
  }
}

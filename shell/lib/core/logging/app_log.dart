import 'dart:async';
import 'dart:io';

import 'package:flutter/foundation.dart';

import '../storage/paths.dart';

/// Small rolling log next to the app data, so a user can attach a file when
/// something breaks instead of describing a black screen.
class AppLog {
  AppLog._();

  static const int _maxBytes = 2 << 20;
  static File? _file;
  static bool _installed = false;
  static bool _diagnostic = false;
  static final StringBuffer _pending = StringBuffer();
  static Timer? _flushTimer;

  /// In-process tap for the agent bridge. It is null in every normal run, so
  /// the hot path only pays one null check. The sink must be cheap: it is
  /// called before the diagnostic filter and from the crash path.
  static void Function(String message, {required bool error})? captureSink;

  /// Diagnostic mode records playback and gateway detail. It is off by
  /// default and toggled from Settings; crashes are always recorded.
  static void setDiagnostic(bool enabled) {
    if (_diagnostic == enabled) return;
    _diagnostic = enabled;
    if (enabled) _enqueue('diagnostic logging enabled');
  }

  static bool get diagnostic => _diagnostic;

  static void install() {
    if (_installed) return;
    _installed = true;
    try {
      final dir = Directory(joinPath(appDataDirectory().path, 'logs'));
      if (!dir.existsSync()) dir.createSync(recursive: true);
      final file = File(joinPath(dir.path, 'app.log'));
      if (file.existsSync() && file.lengthSync() > _maxBytes) {
        // One generation is enough to debug the current session.
        final previous = File(joinPath(dir.path, 'app.1.log'));
        if (previous.existsSync()) previous.deleteSync();
        file.renameSync(previous.path);
      }
      _file = file;
    } on Object {
      _file = null;
    }
    final previousHandler = FlutterError.onError;
    FlutterError.onError = (details) {
      previousHandler?.call(details);
      recordError(
          'ERROR ${details.exceptionAsString()}\n${details.stack ?? ''}');
    };
    PlatformDispatcher.instance.onError = (error, stack) {
      recordError('UNCAUGHT $error\n$stack');
      return false;
    };
  }

  /// Verbose line; dropped unless diagnostic mode is on. Diagnostic lines are
  /// buffered and written off the UI thread: a synchronous write for every
  /// gateway event used to show up as a dropped frame.
  static void write(String message) {
    captureSink?.call(message, error: false);
    if (!_diagnostic) return;
    _enqueue(message);
  }

  /// Crash detail; recorded regardless of the diagnostic switch.
  static void recordError(String message) {
    captureSink?.call(message, error: true);
    _flush();
    final file = _file;
    if (file == null) return;
    try {
      final stamp = DateTime.now().toIso8601String();
      file.writeAsStringSync('$stamp $message\n', mode: FileMode.append);
    } on Object {
      // Logging must never take the app down.
    }
  }

  static void _enqueue(String message) {
    final stamp = DateTime.now().toIso8601String();
    _pending.write('$stamp $message\n');
    if (_pending.length > 32 * 1024) {
      _flush();
      return;
    }
    _flushTimer ??= Timer(const Duration(milliseconds: 450), _flush);
  }

  static void _flush() {
    _flushTimer?.cancel();
    _flushTimer = null;
    final file = _file;
    if (file == null) return;
    final text = _pending.toString();
    _pending.clear();
    if (text.isEmpty) return;
    // Diagnostic output is not allowed to block a frame. Error writes above
    // stay synchronous so a crash still leaves its last line on disk.
    unawaited(
      file
          .writeAsString(text, mode: FileMode.append)
          .catchError((Object _) => file),
    );
  }
}

import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:crypto/crypto.dart';

import '../../app/app_config.dart';
import '../logging/app_log.dart';
import '../storage/paths.dart';

/// The gateway distributed from the website like an app update: the client
/// downloads one binary, verifies it and runs it on loopback.
///
/// Android forbids executing files in app-writable storage directly (W^X),
/// but the system linker may load them: `/system/bin/linker64 <binary>` is how
/// Termux and other sideloaded tools run downloaded programs. The binary is a
/// Bionic dynamic PIE built from `server/` with the NDK.
class DownloadedGateway {
  DownloadedGateway({this.endpoint = gatewayManifestEndpoint});

  final String endpoint;

  static const String _platform = 'android-arm64';
  static const Duration _manifestTimeout = Duration(seconds: 8);
  static const Duration _readyTimeout = Duration(seconds: 60);
  static const int _maxManifest = 64 * 1024;

  Process? _process;
  String _baseUrl = '';
  String _error = '';

  bool get running => _baseUrl.isNotEmpty;
  String get lastError => _error;

  Directory get _dir => Directory(joinPath(appDataDirectory().path, 'gateway'));
  File get _portFile => File(joinPath(_dir.path, 'gateway.addr'));
  File get _pidFile => File(joinPath(_dir.path, 'gateway.pid'));
  File get _logFile => File(joinPath(_dir.path, 'gateway.log'));
  File get _descriptor => File(joinPath(_dir.path, 'current.json'));

  /// Downloads or reuses the announced build, starts it and waits until the
  /// HTTP API answers. Returns the base URL, or null when it could not start.
  Future<String?> start({
    void Function(int received, int total)? onProgress,
    void Function()? onDownloadStart,
  }) async {
    if (!Platform.isAndroid) return null;
    if (_baseUrl.isNotEmpty) return _baseUrl;
    try {
      await _dir.create(recursive: true);
      await _killStale();
      final binary = await _ensureBinary(
        onProgress: onProgress,
        onDownloadStart: onDownloadStart,
      );
      if (binary == null) return null;
      return await _launch(binary);
    } on Object catch (error) {
      _error = '$error';
      AppLog.write('gateway start failed: $error');
      return null;
    }
  }

  /// Stops the child and removes the downloaded files (source removed).
  Future<void> removeInstalled() async {
    stop();
    try {
      if (_dir.existsSync()) _dir.deleteSync(recursive: true);
    } on Object {
      // Best effort: a file still mapped is retried next launch.
    }
  }

  void stop() {
    _baseUrl = '';
    final process = _process;
    _process = null;
    if (process != null) {
      process.kill(ProcessSignal.sigterm);
      Future<void>.delayed(const Duration(seconds: 2), process.kill);
    }
    try {
      if (_portFile.existsSync()) _portFile.deleteSync();
      if (_pidFile.existsSync()) _pidFile.deleteSync();
    } on Object {
      // Nothing to clean.
    }
  }

  /// A gateway child outlives its Dart isolate when the app process is killed
  /// by the system; the pid file lets the next launch replace it instead of
  /// leaving an orphan on another loopback port.
  Future<void> _killStale() async {
    try {
      if (!_pidFile.existsSync()) return;
      final value = jsonDecode(_pidFile.readAsStringSync());
      final pid = value is Map ? value['pid'] : null;
      if (pid is int && pid > 0) {
        Process.killPid(pid, ProcessSignal.sigterm);
        await Future<void>.delayed(const Duration(milliseconds: 300));
        Process.killPid(pid, ProcessSignal.sigkill);
      }
      _pidFile.deleteSync();
    } on Object {
      // A missing or unreadable pid file only means nothing to replace.
    }
  }

  Future<String?> _ensureBinary({
    void Function(int received, int total)? onProgress,
    void Function()? onDownloadStart,
  }) async {
    final manifest = await _check();
    final installed = _installed();
    if (manifest == null) return installed?.path;
    if (installed != null && installed.sha256 == manifest.sha256) {
      return installed.path;
    }
    onDownloadStart?.call();
    final result = await _download(manifest, onProgress);
    return result ?? installed?.path;
  }

  ({String path, String sha256})? _installed() {
    try {
      if (!_descriptor.existsSync()) return null;
      final value = jsonDecode(_descriptor.readAsStringSync());
      if (value is! Map) return null;
      final file = File(joinPath(_dir.path, '${value['file']}'));
      final sha = '${value['sha256']}';
      final size = value['size'];
      if (sha.isEmpty || !file.existsSync()) return null;
      if (size is int && file.lengthSync() != size) return null;
      return (path: file.path, sha256: sha);
    } on Object {
      return null;
    }
  }

  Future<GatewayManifest?> _check() async {
    final uri = Uri.tryParse(endpoint);
    if (uri == null || !uri.hasScheme) return null;
    final target = uri.replace(queryParameters: {
      ...uri.queryParameters,
      'platform': _platform,
    });
    final client = HttpClient()..connectionTimeout = _manifestTimeout;
    try {
      final request = await client.getUrl(target).timeout(_manifestTimeout);
      request.headers.set(HttpHeaders.acceptHeader, 'application/json');
      final response = await request.close().timeout(_manifestTimeout);
      if (response.statusCode != HttpStatus.ok) return null;
      final bytes = <int>[];
      await for (final chunk in response.timeout(const Duration(seconds: 10))) {
        bytes.addAll(chunk);
        if (bytes.length > _maxManifest) return null;
      }
      var value = jsonDecode(utf8.decode(bytes, allowMalformed: true));
      if (value is! Map) return null;
      var map = Map<String, dynamic>.from(value);
      // The source gateway wraps payloads in {code,message,data}; a static
      // manifest answers bare JSON. Accept both.
      if (map['data'] is Map) {
        final code = map['code'];
        if (code is int && code != 0) return null;
        map = Map<String, dynamic>.from(map['data'] as Map);
      }
      return GatewayManifest.fromJson(map);
    } on Object {
      return null;
    } finally {
      client.close(force: true);
    }
  }

  Future<String?> _download(
    GatewayManifest manifest,
    void Function(int, int)? onProgress,
  ) async {
    final name = 'gateway-${manifest.sha256.substring(0, 12)}';
    final target = File(joinPath(_dir.path, name));
    final temp = File('${target.path}.part');
    final uri = Uri.tryParse(manifest.url);
    if (uri == null || !uri.hasScheme) return null;
    final client = HttpClient()..connectionTimeout = _manifestTimeout;
    IOSink? sink;
    try {
      final request = await client.getUrl(uri).timeout(_manifestTimeout);
      request.headers.set(HttpHeaders.acceptHeader, 'application/octet-stream');
      final response = await request.close().timeout(_manifestTimeout);
      if (response.statusCode != HttpStatus.ok) return null;
      final total = response.contentLength > 0
          ? response.contentLength
          : manifest.size;
      if (temp.existsSync()) temp.deleteSync();
      sink = temp.openWrite();
      final digest = _DigestCollector();
      final hasher = sha256.startChunkedConversion(digest);
      var received = 0;
      var lastReport = 0;
      await for (final chunk in response) {
        hasher.add(chunk);
        sink.add(chunk);
        received += chunk.length;
        final now = DateTime.now().millisecondsSinceEpoch;
        if (onProgress != null && now - lastReport >= 200) {
          lastReport = now;
          onProgress(received, total);
        }
      }
      hasher.close();
      await sink.close();
      sink = null;
      if (received != manifest.size ||
          digest.value?.toString() != manifest.sha256.toLowerCase()) {
        AppLog.write(
          'gateway download rejected: size=$received/${manifest.size} '
          'sha=${digest.value}',
        );
        if (temp.existsSync()) temp.deleteSync();
        return null;
      }
      if (target.existsSync()) target.deleteSync();
      temp.renameSync(target.path);
      // The linker only needs read access to map the PIE, but every other
      // tool that runs a downloaded program sets the bit; keep it consistent.
      try {
        await Process.run('/system/bin/chmod', ['700', target.path]);
      } on Object {
        // Not fatal: mmap does not require the executable bit.
      }
      _descriptor.writeAsStringSync(jsonEncode({
        'version': manifest.version,
        'sha256': manifest.sha256.toLowerCase(),
        'size': manifest.size,
        'file': name,
      }));
      _deleteOldBinaries(keep: name);
      return target.path;
    } on Object catch (error) {
      AppLog.write('gateway download failed: $error');
      try {
        if (temp.existsSync()) temp.deleteSync();
      } on Object {
        // Nothing to remove.
      }
      return null;
    } finally {
      if (sink != null) await sink.close();
      client.close(force: true);
    }
  }

  void _deleteOldBinaries({required String keep}) {
    try {
      for (final entry in _dir.listSync()) {
        if (entry is! File) continue;
        final name = entry.uri.pathSegments.last;
        if (!name.startsWith('gateway-')) continue;
        if (name == keep || name == 'gateway.addr' || name == 'gateway.log') {
          continue;
        }
        entry.deleteSync();
      }
    } on Object {
      // Old versions are harmless; they are removed on the next update.
    }
  }

  Future<String?> _launch(String binary) async {
    try {
      if (_portFile.existsSync()) _portFile.deleteSync();
      final log = _openLog();
      final process = await Process.start(
        '/system/bin/linker64',
        [
          binary,
          '-data-dir',
          _dir.path,
          '-addr',
          '127.0.0.1:0',
          // Decrypt inside the local gateway. The Android binary has the same
          // pure-Go CENC path as the desktop DLL; handing the key to the
          // Flutter isolate added a second HTTP/FFI hop before the first
          // frame (measured ~6 s on the MI 8 SE).
          '-port-file',
          _portFile.path,
        ],
        workingDirectory: _dir.path,
      );
      _process = process;
      process.stdout.listen(log.add);
      process.stderr.listen(log.add);
      unawaited(process.exitCode.then((code) {
        if (identical(_process, process)) {
          _process = null;
          _baseUrl = '';
        }
        AppLog.write('gateway exited with code $code');
        log.close();
      }));
      final addr = await _waitForAddr(process);
      if (addr == null) {
        _error = '网关启动超时';
        process.kill(ProcessSignal.sigkill);
        return null;
      }
      _pidFile.writeAsStringSync(jsonEncode({
        'pid': process.pid,
        'addr': addr,
      }));
      final base = 'http://$addr';
      if (!await _waitForReady(base)) {
        _error = '网关未在 ${_readyTimeout.inSeconds} 秒内就绪';
        process.kill(ProcessSignal.sigkill);
        return null;
      }
      _baseUrl = base;
      return base;
    } on Object catch (error) {
      _error = '$error';
      return null;
    }
  }

  Future<String?> _waitForAddr(Process process) async {
    final deadline = DateTime.now().add(_readyTimeout);
    var exited = false;
    unawaited(process.exitCode.then((_) => exited = true));
    while (DateTime.now().isBefore(deadline)) {
      if (_portFile.existsSync()) {
        try {
          final value = jsonDecode(_portFile.readAsStringSync());
          final addr = value is Map ? value['addr'] : null;
          if (addr is String && addr.isNotEmpty) return addr;
        } on Object {
          // Half-written or still empty: retry shortly.
        }
      }
      if (exited) return null;
      await Future<void>.delayed(const Duration(milliseconds: 100));
    }
    return null;
  }

  Future<bool> _waitForReady(String base) async {
    final deadline = DateTime.now().add(_readyTimeout);
    final client = HttpClient()..connectionTimeout = const Duration(seconds: 2);
    try {
      while (DateTime.now().isBefore(deadline)) {
        try {
          final request = await client
              .getUrl(Uri.parse('$base/v1/meta'))
              .timeout(const Duration(seconds: 2));
          request.headers.set('X-Client-Id', 'bootstrap');
          final response = await request.close().timeout(const Duration(seconds: 2));
          await response.drain<void>();
          if (response.statusCode == HttpStatus.ok) return true;
        } on Object {
          // Not accepting yet.
        }
        await Future<void>.delayed(const Duration(milliseconds: 200));
      }
      return false;
    } finally {
      client.close(force: true);
    }
  }

  IOSink _openLog() {
    try {
      if (_logFile.existsSync() && _logFile.lengthSync() > 2 << 20) {
        try {
          _logFile.renameSync('${_logFile.path}.1');
        } on Object {
          // A busy log keeps growing; the cap is a courtesy, not a contract.
        }
      }
      return _logFile.openWrite(mode: FileMode.append);
    } on Object {
      return File('/dev/null').openWrite();
    }
  }
}

class GatewayManifest {
  const GatewayManifest({
    required this.version,
    required this.url,
    required this.sha256,
    required this.size,
    this.mirror = '',
  });

  final String version;
  final String url;
  final String mirror;
  final String sha256;
  final int size;

  factory GatewayManifest.fromJson(Map<String, dynamic> json) {
    return GatewayManifest(
      version: '${json['version'] ?? ''}',
      url: '${json['url'] ?? ''}',
      mirror: '${json['mirror'] ?? ''}',
      sha256: '${json['sha256'] ?? ''}'.toLowerCase(),
      size: json['size'] is int ? json['size'] as int : 0,
    );
  }
}

class _DigestCollector implements Sink<Digest> {
  Digest? value;

  @override
  void add(Digest data) => value = data;

  @override
  void close() {}
}

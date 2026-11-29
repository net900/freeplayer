/// One release offered by the GitHub release feed (or, when overridden, the
/// legacy `/api/update/check` endpoint).
class UpdateInfo {
  const UpdateInfo({
    required this.version,
    required this.channelLabel,
    required this.title,
    required this.date,
    required this.notes,
    required this.downloadUrl,
    required this.mirrorUrl,
    required this.manualUrl,
    required this.sha256,
    required this.size,
    required this.filename,
    required this.mode,
    required this.declineKey,
    required this.force,
  });

  final String version;
  final String channelLabel;
  final String title;
  final String date;
  final List<String> notes;
  final String downloadUrl;
  final String mirrorUrl;
  final String manualUrl;
  final String sha256;
  final int size;
  final String filename;
  final String mode;
  final String declineKey;
  final bool force;

  bool get hasArchive => downloadUrl.isNotEmpty && sha256.isNotEmpty;

  /// CR/LF split for release notes (written this way so a literal
  /// backslash-n never ends up in a Dart raw string by accident).
  static final RegExp _newline = RegExp('\r?\n');

  /// Builds an offer from a GitHub `releases/latest` payload. Returns null
  /// when the tag is not newer than [currentVersion].
  static UpdateInfo? fromGithub(
    Map<String, dynamic> json, {
    required String currentVersion,
    required String downloadUrl,
    required String mirrorUrl,
    required String manualUrl,
    bool android = false,
  }) {
    final tag = '${json['tag_name'] ?? ''}'.trim();
    if (tag.isEmpty) return null;
    final version = tag.startsWith('v') ? tag.substring(1) : tag;
    if (!isNewer(version, currentVersion)) return null;

    final notes = <String>[];
    for (final line in '${json['body'] ?? ''}'.split(_newline)) {
      final text = line.replaceFirst(RegExp(r'^\s*[-*]\s*'), '').trim();
      if (text.isEmpty) continue;
      notes.add(text);
      if (notes.length >= 8) break;
    }

    final wanted = android ? '.apk' : '.exe';
    var filename = android ? 'FreePlayer-Android.apk' : 'FreePlayer-Setup.exe';
    var size = 0;
    var sha256 = '';
    final assets = json['assets'];
    if (assets is List) {
      for (final raw in assets) {
        if (raw is! Map) continue;
        final name = '${raw['name'] ?? ''}';
        if (!name.toLowerCase().endsWith(wanted)) continue;
        filename = name;
        final rawSize = raw['size'];
        if (rawSize is num) size = rawSize.toInt();
        // GitHub reports "sha256:<hex>" for assets uploaded since 2024.
        sha256 = '${raw['digest'] ?? ''}'
            .replaceFirst('sha256:', '')
            .trim();
        break;
      }
    }

    final published = '${json['published_at'] ?? ''}'.trim();
    return UpdateInfo(
      version: version,
      channelLabel: '正式版',
      title: '${json['name'] ?? ''}'.trim().isEmpty
          ? 'Free Player $version'
          : '${json['name']}',
      date: published.length >= 10 ? published.substring(0, 10) : published,
      notes: notes,
      downloadUrl: downloadUrl,
      mirrorUrl: mirrorUrl,
      manualUrl: manualUrl,
      sha256: sha256,
      size: size,
      filename: filename,
      // `prepare` recognises the installer/APK by platform; the dialog uses
      // this only to decide whether it can install in place.
      mode: 'replace',
      declineKey: tag,
      force: false,
    );
  }

  /// Numeric dotted-version comparison ("0.1.10" > "0.1.9").
  static bool isNewer(String candidate, String current) {
    List<int> parts(String value) => value
        .replaceFirst(RegExp(r'^[vV]'), '')
        .split('.')
        .map((part) {
          final match = RegExp(r'^\d+').firstMatch(part.trim());
          return match == null ? 0 : int.parse(match.group(0)!);
        })
        .toList(growable: false);
    final a = parts(candidate);
    final b = parts(current);
    final length = a.length > b.length ? a.length : b.length;
    for (var i = 0; i < length; i++) {
      final left = i < a.length ? a[i] : 0;
      final right = i < b.length ? b[i] : 0;
      if (left != right) return left > right;
    }
    return false;
  }

  /// Returns null unless the server says the update should be shown now.
  static UpdateInfo? parse(Map<String, dynamic> json) {
    if (json['update_available'] != true || json['notify'] != true) {
      return null;
    }
    final latest = json['latest'];
    final download = json['download'];
    if (latest is! Map || download is! Map) return null;
    final notes = <String>[];
    final rawNotes = latest['notes'];
    if (rawNotes is List) {
      for (final note in rawNotes) {
        final text = note is Map ? '${note['text'] ?? ''}'.trim() : '$note'.trim();
        if (text.isNotEmpty) notes.add(text);
      }
    }
    return UpdateInfo(
      version: '${latest['version'] ?? ''}',
      channelLabel: '${latest['channel_label'] ?? ''}',
      title: '${latest['title'] ?? ''}',
      date: '${latest['date'] ?? ''}',
      notes: notes,
      downloadUrl: '${download['url'] ?? ''}',
      mirrorUrl: '${download['mirror_url'] ?? ''}',
      manualUrl: '${json['manual_url'] ?? download['manual_url'] ?? ''}',
      sha256: '${download['sha256'] ?? ''}',
      size: download['size'] is num ? (download['size'] as num).toInt() : 0,
      filename: '${download['filename'] ?? ''}',
      mode: '${download['mode'] ?? 'manual'}',
      declineKey: '${json['decline_key'] ?? ''}',
      force: json['force'] == true,
    );
  }
}

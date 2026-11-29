import 'dart:io';

/// Verifies a stream URL by asking for its first two bytes.
///
/// Waiting a fixed number of seconds for a picture is a guess; an HTTP status
/// is an answer. A dead CDN address, an expired asset token or an upstream 5xx
/// is rejected here in a few hundred milliseconds, so the caller can move to a
/// fresh `/play` address (or the next card) instead of leaving the cover up.
Future<bool> probeStreamUrl(
  String url, {
  Map<String, String>? headers,
  Duration timeout = const Duration(seconds: 3),
}) async {
  if (url.isEmpty) return false;
  final uri = Uri.tryParse(url);
  if (uri == null || !uri.hasScheme) return false;
  final client = HttpClient()..connectionTimeout = timeout;
  try {
    final request = await client.getUrl(uri).timeout(timeout);
    request.headers.set(HttpHeaders.rangeHeader, 'bytes=0-1');
    headers?.forEach((key, value) {
      if (key.toLowerCase() == 'range') return;
      request.headers.set(key, value);
    });
    final response = await request.close().timeout(timeout);
    final code = response.statusCode;
    // Two bytes are enough; do not hold the body.
    try {
      await response.drain<void>().timeout(timeout);
    } on Object {
      // A body that cannot be drained does not change the status verdict.
    }
    return code == HttpStatus.ok || code == HttpStatus.partialContent;
  } on Object {
    return false;
  } finally {
    client.close(force: true);
  }
}

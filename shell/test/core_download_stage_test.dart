import 'dart:convert';
import 'dart:io';

import 'package:crypto/crypto.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:free_player/core/gateway/core_download.dart';

String sha(List<int> bytes) => sha256.convert(bytes).toString();

void main() {
  test('a new core is staged in the background and promoted next launch',
      () async {
    final dir = await Directory.systemTemp.createTemp('core_stage');
    addTearDown(() => dir.delete(recursive: true));
    final target = File('${dir.path}/freeplayer_core.dll');
    final oldBytes = utf8.encode('old-core-bytes');
    final newBytes = utf8.encode('new-core-bytes');
    await target.writeAsBytes(oldBytes);
    await File('${dir.path}/freeplayer_core.json').writeAsString(jsonEncode({
      'version': '0.9',
      'sha256': sha(oldBytes),
      'size': oldBytes.length,
    }));

    final server = await HttpServer.bind(InternetAddress.loopbackIPv4, 0);
    addTearDown(() => server.close(force: true));
    server.listen((request) async {
      if (request.uri.path == '/check') {
        request.response.headers.contentType = ContentType.json;
        request.response.write(jsonEncode({
          'version': '1.0',
          'url': 'http://127.0.0.1:${server.port}/file',
          'sha256': sha(newBytes),
          'size': newBytes.length,
        }));
      } else {
        request.response.add(newBytes);
      }
      await request.response.close();
    });

    final first = CoreDownload(
      endpoint: 'http://127.0.0.1:${server.port}/check',
      targetPath: target.path,
    );
    expect(await first.ensure(), target.path);
    // The first launch keeps the installed build and stages the new one.
    expect(await target.readAsBytes(), oldBytes);
    final staged = File('${target.path}.next');
    for (var i = 0; i < 100 && !await staged.exists(); i++) {
      await Future<void>.delayed(const Duration(milliseconds: 50));
    }
    expect(await staged.exists(), isTrue);

    // The next launch promotes it before the core is loaded.
    final second = CoreDownload(
      endpoint: 'http://127.0.0.1:${server.port}/check',
      targetPath: target.path,
    );
    expect(await second.ensure(), target.path);
    expect(await target.readAsBytes(), newBytes);

    final descriptor = jsonDecode(
      await File('${dir.path}/freeplayer_core.json').readAsString(),
    ) as Map<String, dynamic>;
    expect(descriptor['sha256'], sha(newBytes));
    expect(descriptor.containsKey('staged_sha256'), isFalse);
  });
}

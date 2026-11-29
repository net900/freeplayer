import 'package:flutter_test/flutter_test.dart';
import 'package:free_player/core/agent_bridge/agent_metrics.dart';

AgentFrame frame(int atMs, double buildMs, double rasterMs) => AgentFrame(
      atMs: atMs,
      buildUs: (buildMs * 1000).round(),
      rasterUs: (rasterMs * 1000).round(),
      totalUs: ((buildMs + rasterMs) * 1000).round(),
    );

void main() {
  group('AgentFrameStats', () {
    test('empty window is a perfect, zero-frame result', () {
      final stats = AgentFrameStats.from(const [], 16.7);
      expect(stats.count, 0);
      expect(stats.smoothness, 1.0);
      expect(stats.janky, 0);
      expect(stats.budgetMs, 16.7);
    });

    test('counts frames over budget and over twice the budget', () {
      final stats = AgentFrameStats.from(
        [
          frame(0, 4, 4), // 8ms, fine
          frame(16, 6, 6), // 12ms, fine
          frame(32, 10, 9), // 19ms, jank
          frame(48, 20, 20), // 40ms, severe
        ],
        16.7,
      );
      expect(stats.count, 4);
      expect(stats.janky, 2);
      expect(stats.severe, 1);
      expect(stats.smoothness, closeTo(0.5, 0.001));
      expect(stats.maxBuildMs, 20);
      expect(stats.maxRasterMs, 20);
      expect(stats.worstFrameMs, 40);
    });

    test('p95 uses the nearest index without throwing on one sample', () {
      final stats = AgentFrameStats.from([frame(0, 30, 10)], 8.3);
      expect(stats.count, 1);
      expect(stats.p95BuildMs, 30);
      expect(stats.janky, 1);
      expect(stats.severe, 1);
    });

    test('json keeps stable keys used by reports', () {
      final json = AgentFrameStats.from([frame(0, 4, 4)], 16.7).toJson();
      expect(json.keys, containsAll(<String>[
        'count',
        'budgetMs',
        'avgBuildMs',
        'p95BuildMs',
        'maxBuildMs',
        'avgRasterMs',
        'p95RasterMs',
        'maxRasterMs',
        'janky',
        'severe',
        'worstFrameMs',
        'avgFrameMs',
        'smoothness',
      ]));
    });
  });
}

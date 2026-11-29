import 'package:flutter_test/flutter_test.dart';
import 'package:free_player/core/agent_bridge/agent_selector.dart';

void main() {
  group('AgentSelector.parse', () {
    test('plain token is auto: id first, text second', () {
      final selector = AgentSelector.parse('detail.play');
      expect(selector.kind, AgentSelectorKind.auto);
      expect(selector.value, 'detail.play');
    });

    test('hash and id: are ids', () {
      expect(AgentSelector.parse('#player.play').kind, AgentSelectorKind.id);
      expect(AgentSelector.parse('#player.play').value, 'player.play');
      expect(AgentSelector.parse('id:nav.list.rank').value, 'nav.list.rank');
    });

    test('text and semantic selectors unquote', () {
      expect(AgentSelector.parse('text:"登录"').value, '登录');
      expect(AgentSelector.parse("text:'收藏'").value, '收藏');
      expect(AgentSelector.parse('sem:search.input').kind,
          AgentSelectorKind.semantic);
    });

    test('role accepts an index suffix', () {
      final selector = AgentSelector.parse('role:button#2');
      expect(selector.kind, AgentSelectorKind.role);
      expect(selector.value, 'button');
      expect(selector.index, 2);
    });

    test('coordinates parse as a point', () {
      final selector = AgentSelector.parse('@120,340');
      expect(selector.kind, AgentSelectorKind.point);
      expect(selector.point!.dx, 120);
      expect(selector.point!.dy, 340);
    });

    test('structured map form matches MCP arguments', () {
      expect(AgentSelector.parse({'text': '榜单'}).kind, AgentSelectorKind.text);
      expect(AgentSelector.parse({'role': 'button', 'index': 1}).index, 1);
      expect(AgentSelector.parse({'x': 10, 'y': 20}).point!.dy, 20);
    });
  });
}

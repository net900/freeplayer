import 'dart:async';

import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'agent_tree.dart';

/// Synthesised input for the bridge. Everything goes through
/// `GestureBinding.handlePointerEvent`, so the real hit test, gesture arena
/// and the app's custom recognisers run exactly as they do for a tap on glass.
class AgentInput {
  AgentInput._();

  static int _pointer = 2000;
  static const Duration _tapHold = Duration(milliseconds: 40);

  static Future<void> tap(Offset point) async {
    final pointer = _pointer++;
    GestureBinding.instance.handlePointerEvent(
      PointerDownEvent(pointer: pointer, position: point),
    );
    await Future<void>.delayed(_tapHold);
    GestureBinding.instance.handlePointerEvent(
      PointerUpEvent(pointer: pointer, position: point),
    );
  }

  static Future<void> longPress(Offset point) async {
    final pointer = _pointer++;
    GestureBinding.instance.handlePointerEvent(
      PointerDownEvent(pointer: pointer, position: point),
    );
    await Future<void>.delayed(const Duration(milliseconds: 620));
    GestureBinding.instance.handlePointerEvent(
      PointerUpEvent(pointer: pointer, position: point),
    );
  }

  static Future<void> doubleTap(Offset point) async {
    await tap(point);
    await Future<void>.delayed(const Duration(milliseconds: 90));
    await tap(point);
  }

  /// Drags from [from] by [delta]. Used both for explicit swipes and for
  /// scrolling (where the drag is the inverse of the content movement).
  static Future<void> drag(
    Offset from,
    Offset delta, {
    int steps = 10,
    int stepMs = 16,
  }) async {
    final pointer = _pointer++;
    GestureBinding.instance.handlePointerEvent(
      PointerDownEvent(pointer: pointer, position: from),
    );
    var previous = from;
    for (var i = 1; i <= steps; i++) {
      await Future<void>.delayed(Duration(milliseconds: stepMs));
      final next = from + delta * (i / steps);
      GestureBinding.instance.handlePointerEvent(
        PointerMoveEvent(
          pointer: pointer,
          position: next,
          delta: next - previous,
        ),
      );
      previous = next;
    }
    await Future<void>.delayed(const Duration(milliseconds: 24));
    GestureBinding.instance.handlePointerEvent(
      PointerUpEvent(pointer: pointer, position: previous),
    );
  }

  /// Scrolls the scrollable under [point] by [delta] (positive dy = content
  /// moves down, i.e. towards earlier rows).
  static Future<void> scroll(Offset point, Offset delta, {bool animate = false}) async {
    final state = _scrollableAt(point);
    if (state != null && animate) {
      final position = state.position;
      final target = (position.pixels + delta.dy)
          .clamp(position.minScrollExtent, position.maxScrollExtent);
      await position.animateTo(
        target,
        duration: const Duration(milliseconds: 260),
        curve: Curves.easeOutCubic,
      );
      return;
    }
    // A drag is the honest path: it exercises the same recognisers, physics
    // and rebuilds as a finger, which is what the frame stats should cover.
    await drag(point, -delta);
  }

  static ScrollableState? _scrollableAt(Offset point) {
    ScrollableState? best;
    var bestArea = double.infinity;
    for (final element in AgentTree.findElements((e) => e.widget is Scrollable)) {
      if (element is! StatefulElement) continue;
      final state = element.state;
      if (state is! ScrollableState) continue;
      final box = element.renderObject;
      if (box is! RenderBox || !box.attached || !box.hasSize) continue;
      final rect = box.localToGlobal(Offset.zero) & box.size;
      if (!rect.contains(point)) continue;
      final area = rect.width * rect.height;
      if (area < bestArea) {
        bestArea = area;
        best = state;
      }
    }
    return best;
  }

  /// Dispatches the platform back gesture. The caller supplies the pop
  /// function because the bridge owns the navigator observers; this keeps the
  /// input layer free of app wiring.
  static Future<bool> back(Future<bool> Function() pop) => pop();

  /// Types into the EditableText closest to [target] (or the focused field).
  /// Returns the field's resulting text so the caller can verify the input
  /// actually reached the app's controller.
  static Future<String?> typeText({
    AgentElement? target,
    required String text,
    bool submit = false,
  }) async {
    final state = _editableState(target);
    if (state == null) return null;
    state.widget.focusNode.requestFocus();
    state.requestKeyboard();
    state.updateEditingValue(
      TextEditingValue(
        text: text,
        selection: TextSelection.collapsed(offset: text.length),
      ),
    );
    if (submit) {
      // Some fields listen for the action; others only rebuild on the value.
      state.performAction(TextInputAction.done);
    }
    await Future<void>.delayed(const Duration(milliseconds: 16));
    if (!state.mounted) return text;
    return state.widget.controller.text;
  }

  static EditableTextState? _editableState(AgentElement? target) {
    if (target != null) {
      EditableTextState? best;
      var bestDistance = double.infinity;
      for (final element in AgentTree.findElements((e) => e.widget is EditableText)) {
        if (element is! StatefulElement) continue;
        final state = element.state;
        if (state is! EditableTextState) continue;
        final box = element.renderObject;
        if (box is! RenderBox || !box.attached || !box.hasSize) continue;
        final rect = box.localToGlobal(Offset.zero) & box.size;
        final distance = (rect.center - target.rect.center).distance;
        if (rect.overlaps(target.rect) && distance < bestDistance) {
          bestDistance = distance;
          best = state;
        }
      }
      if (best != null) return best;
    }
    final focused = FocusManager.instance.primaryFocus?.context;
    final fromFocus = focused?.findAncestorStateOfType<EditableTextState>();
    if (fromFocus != null) return fromFocus;
    for (final element in AgentTree.findElements((e) => e.widget is EditableText)) {
      if (element is StatefulElement && element.state is EditableTextState) {
        return element.state as EditableTextState;
      }
    }
    return null;
  }

  /// Sends a hardware key press to the focused widget. Kept to the keys the
  /// agent actually needs: enter and escape.
  static Future<void> key(LogicalKeyboardKey key) async {
    final data = _keyData(key);
    if (data == null) return;
    // ignore: deprecated_member_use
    await ServicesBinding.instance.defaultBinaryMessenger.handlePlatformMessage(
      SystemChannels.keyEvent.name,
      SystemChannels.keyEvent.codec.encodeMessage(data),
      (_) {},
    );
  }

  static Map<String, Object?>? _keyData(LogicalKeyboardKey key) {
    if (key == LogicalKeyboardKey.enter || key == LogicalKeyboardKey.numpadEnter) {
      return {
        'type': 'keydown',
        'keyCode': 13,
        'physicalKeyCode': 13,
        'character': '\n',
        'timeStamp': 0,
      };
    }
    if (key == LogicalKeyboardKey.escape) {
      return {
        'type': 'keydown',
        'keyCode': 27,
        'physicalKeyCode': 27,
        'timeStamp': 0,
      };
    }
    if (key == LogicalKeyboardKey.tab) {
      return {
        'type': 'keydown',
        'keyCode': 9,
        'physicalKeyCode': 9,
        'timeStamp': 0,
      };
    }
    return null;
  }
}

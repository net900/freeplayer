import 'dart:async';

import 'package:flutter/material.dart';

import '../logging/app_log.dart';
import '../platform/platform.dart';
import '../sp/models.dart';
import 'hybrid_playback_engine.dart';
import 'playback_coordinator.dart';
import 'playback_engine.dart';

/// A preloaded card: an engine with the stream opened paused, so the viewer's
/// swipe is a claim/play instead of a network open.
class _PreloadSlot {
  _PreloadSlot(this.engine);

  final PlaybackEngine engine;
  String key = '';
  Future<void>? loading;
  DateTime? at;
  int gen = 0;
}

/// The app owns one active engine plus one preloaded spare.
///
/// Short-drama browsing is a rapid scan: the viewer may skip several cards in
/// a row. The spare opens the immediate next card paused, so that swipe is a
/// claim/play on a decoded picture; the cards after it are preloaded as
/// decrypted heads at the gateway (a few hundred KB each), which makes their
/// open fast without another decoder, texture and demuxer cache in this
/// process. The spare is released as soon as it stops matching the next card.
class PlaybackPool {
  PlaybackPool({int size = 2, BoxFit fit = BoxFit.contain}) : _fit = fit;

  final BoxFit _fit;

  static PlaybackEngine? _activeEngine;
  static String _activeKey = '';
  static final List<_PreloadSlot> _slots = [];
  // The engine that was playing before the current one. It stays paused with
  // its last frame on screen while the new card decodes, so a swipe never
  // replaces the video with a poster or a black rectangle. It is released as
  // soon as the new frame is up (or the viewer swipes again).
  static PlaybackEngine? _outgoingEngine;
  static Completer<void>? _outgoingGate;
  // Two spares: the card the viewer is on plus the next two. One spare only
  // covers the immediate next card, because that spare is consumed by the
  // swipe and the one after it can only start opening once the new card's
  // first frame lands. At a normal swipe pace that made every third card cold
  // ("到了第3个 百分百就提示正在缓冲"). Paused players still own a decoder,
  // texture and buffers, so this stays a small fixed number, not a ring.
  static const int _maxSpare = 2;

  /// A preload older than this is not adopted: its signed stream URL may have
  /// expired, and reopening the same card is cheaper than a failed decoder
  /// setup in front of the viewer. The gateway signs asset URLs for six
  /// hours, so ten minutes is safe; at 120 s a three-minute episode outlived
  /// its own next-episode spare and every 下一集 reopened the decoder.
  static const Duration _preloadTtl = Duration(minutes: 10);

  PlaybackEngine get active =>
      _activeEngine ??= HybridPlaybackEngine(fit: _fit);

  /// The paused engine still showing the previous card's last frame.
  PlaybackEngine? get outgoing => _outgoingEngine;

  /// Records a switch that happened through the playlist/engine path, so the
  /// pool does not preload the card that is already playing.
  void markActive(String key) => _activeKey = key;

  /// Opens [plan] on the active engine (a switch the spare ring did not cover).
  Future<void> openActive(String key, MediaPlan plan) async {
    final same = _slotFor(key);
    if (same != null) _clearSlot(same);
    await active.open(plan);
    _activeKey = key;
  }

  /// Loads [plan] paused into a spare so [adopt] can start instantly. Callers
  /// walk the look-ahead window nearest-first; awaiting each open keeps the
  /// upstream queue ordered and avoids several heavy loads at once.
  ///
  /// [allowMobile] is for the short-drama feed: one decoded spare is what makes
  /// a swipe show the next picture immediately. Other mobile pages keep the
  /// cheaper playlist-jump path because a second decoder is real memory.
  Future<void> preload(
    String key,
    MediaPlan plan, {
    bool allowMobile = false,
  }) async {
    if (isMobilePlatform && !allowMobile) return;
    if (key.isEmpty || key == _activeKey) return;
    if (plan.bestStream == null) return;
    // While the previous frame is held, do not open another engine: the held
    // engine becomes the spare as soon as the new frame paints. The preload
    // resumes immediately after that handover (usually <300 ms).
    final gate = _outgoingGate;
    if (gate != null) {
      await gate.future;
      if (key == _activeKey) return;
    }
    var slot = _slotFor(key);
    if (slot != null) {
      final running = slot.loading;
      if (running != null) {
        try {
          await running;
        } on Object {
          // Reported by _openSlot; a stale slot is reopened below.
        }
      }
      final at = slot.at;
      if (slot.key == key &&
          at != null &&
          DateTime.now().difference(at) < _preloadTtl) {
        return;
      }
    } else {
      slot = _freeSlot();
      if (slot == null) {
        if (_slots.length >= _maxSpare) return;
        slot = _PreloadSlot(HybridPlaybackEngine(fit: _fit));
        _slots.add(slot);
      }
    }
    final gen = ++slot.gen;
    slot.key = key;
    slot.at = null;
    AppLog.write('player preload start: $key');
    final loading = _openSlot(slot, key, plan, gen);
    slot.loading = loading;
    try {
      await loading;
    } finally {
      if (identical(slot.loading, loading)) slot.loading = null;
    }
  }

  Future<void> _openSlot(
    _PreloadSlot slot,
    String key,
    MediaPlan plan,
    int gen,
  ) async {
    try {
      await slot.engine.open(plan, autoPlay: false);
      // Decode the first picture now, muted, so adopt() starts a live stream
      // instead of a black texture that takes another second to paint.
      await slot.engine.warmPreview();
      final error = slot.engine.snapshot.value.error;
      if (error != null && error.isNotEmpty) {
        // A dead CDN address or a non-video item must not become the "ready"
        // spare; the feed then opens it normally and skips it on failure.
        throw StateError(error);
      }
      if (slot.gen == gen && slot.key == key) {
        slot.at = DateTime.now();
        AppLog.write('player preload ready: $key');
      }
    } on Object catch (error) {
      if (slot.gen == gen && slot.key == key) {
        slot.key = '';
        slot.at = null;
      }
      AppLog.write('player preload failed: $key $error');
    }
  }

  /// Drops every preloaded card outside [keys]. The feed calls this with its
  /// new look-ahead window after each swipe, which also stops the downloads
  /// of cards the viewer has already passed.
  void retain(Set<String> keys) {
    for (final slot in List<_PreloadSlot>.of(_slots)) {
      if (slot.key.isEmpty || keys.contains(slot.key)) continue;
      _clearSlot(slot);
    }
  }

  /// Makes [key] active and starts it. Returns false when it was not
  /// preloaded, so the caller opens it normally.
  Future<bool> adopt(String key) async {
    final started = DateTime.now();
    if (key.isEmpty || key == _activeKey) return false;
    final slot = _slotFor(key);
    if (slot == null) return false;
    final next = slot.engine;
    final previous = _activeEngine;
    // Freeze the visible video immediately. The held frame stays on screen
    // while the spare finishes opening; without this the old audio/video kept
    // playing under the new card's title until the spare was ready, which is
    // what made the handover feel slower.
    await PlaybackCoordinator.instance.claim(next);
    // A pending open is awaited briefly: the caller is about to show this
    // card, but a cold second decoder on a phone can take several seconds.
    // Waiting for it made every swipe slower than simply using the queue/open
    // path. A ready spare usually takes 0.4-1.3 s; waiting holds the previous
    // frame on screen, which is better than falling back to a poster.
    final loading = slot.loading;
    if (loading != null) {
      try {
        await loading.timeout(const Duration(milliseconds: 1500));
      } on TimeoutException {
        return false;
      }
    }
    if (slot.key != key) return false;
    final at = slot.at;
    if (at == null || DateTime.now().difference(at) > _preloadTtl) {
      _clearSlot(slot);
      return false;
    }
    // A spare whose decoder already reported an error would hand the viewer a
    // dead picture (ExoPlayer's "Source error"); let the caller open fresh.
    if (next.snapshot.value.error != null) {
      _clearSlot(slot);
      return false;
    }
    _slots.remove(slot);
    await next.play();
    _activeEngine = next;
    _activeKey = key;
    AppLog.write(
      'player adopt $key ${DateTime.now().difference(started).inMilliseconds}ms',
    );
    // The outgoing engine keeps its last frame on screen until the new card
    // paints. It becomes the spare only after the handover, so the feed never
    // has to show a poster for a swipe that already has a warm engine.
    if (previous != null && !identical(previous, next)) {
      _holdOutgoing(previous);
    }
    return true;
  }

  void _holdOutgoing(PlaybackEngine engine) {
    if (identical(_outgoingEngine, engine)) return;
    if (_outgoingEngine != null) releaseOutgoing();
    _outgoingEngine = engine;
    _outgoingGate = Completer<void>();
  }

  /// The new card has its first frame (or the viewer moved on): release the
  /// held frame and make its engine the spare again.
  void releaseOutgoing() {
    final engine = _outgoingEngine;
    _outgoingEngine = null;
    final gate = _outgoingGate;
    _outgoingGate = null;
    if (engine != null) {
      if (_slots.length < _maxSpare) {
        final slot = _PreloadSlot(engine);
        _slots.add(slot);
        final gen = slot.gen;
        unawaited(() async {
          await Future<void>.delayed(const Duration(seconds: 2));
          if (slot.gen != gen || slot.key.isNotEmpty) return;
          await engine.release();
        }());
      } else {
        unawaited(engine.dispose());
      }
    }
    gate?.complete();
  }

  _PreloadSlot? _slotFor(String key) {
    for (final slot in _slots) {
      if (slot.key == key) return slot;
    }
    return null;
  }

  _PreloadSlot? _freeSlot() {
    for (final slot in _slots) {
      if (slot.key.isEmpty && slot.loading == null) return slot;
    }
    return null;
  }

  void _clearSlot(_PreloadSlot slot) {
    slot.gen++;
    slot.key = '';
    slot.at = null;
    final loading = slot.loading;
    if (loading != null) {
      // The open in flight finishes first; release only if no newer preload
      // has taken the slot over by then.
      final gen = slot.gen;
      unawaited(loading.whenComplete(() {
        if (slot.gen == gen && slot.key.isEmpty) {
          unawaited(slot.engine.release());
        }
      }));
      return;
    }
    unawaited(slot.engine.release());
  }

  /// Drops every preloaded neighbour (tab switch, work switch).
  void forgetPreloads() {
    releaseOutgoing();
    retain(const <String>{});
  }

  Future<void> pauseActive() => active.pause();

  Future<void> pauseAll() async {
    final engine = _activeEngine;
    if (engine == null) return;
    try {
      await engine.pause();
    } on Object {
      // Best effort.
    }
  }

  /// A page closed: stop background downloads and pause, but keep the engines
  /// alive. The next page reuses them instead of paying the libmpv startup
  /// cost again.
  Future<void> dispose() async {
    forgetPreloads();
    await pauseAll();
  }
}

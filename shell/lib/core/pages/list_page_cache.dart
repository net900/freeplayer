import '../sp/models.dart';

/// A list page as it was left, kept in memory for the session so 排行榜 / 新剧 /
/// 分类 open instantly instead of re-requesting page one on every visit.
///
/// Pages restore [items] and [next] synchronously and, when the snapshot is
/// older than a minute, refresh quietly in the background — the list never
/// blanks to a spinner on a revisit.
class ListPageSnapshot {
  const ListPageSnapshot({
    required this.items,
    required this.next,
    required this.at,
    this.extra = const {},
  });

  final List<Item> items;
  final String next;
  final DateTime at;

  /// Page-specific state (selected filters, filter metadata, …).
  final Map<String, Object?> extra;
}

abstract final class ListPageCache {
  static final Map<String, ListPageSnapshot> _entries = {};

  static ListPageSnapshot? read(String key) => _entries[key];

  static void write(String key, ListPageSnapshot snapshot) {
    _entries[key] = snapshot;
    if (_entries.length > 24) _entries.remove(_entries.keys.first);
  }
}

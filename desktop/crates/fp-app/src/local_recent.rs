//! Local playback history. Comparison never opens the path or changes its stored spelling.

use super::LocalHistory;
use std::{cmp::Reverse, collections::HashSet};

const LIMIT: usize = 60;

// Resolve ordinary Windows path aliases lexically, including paths on offline shares.
fn path_key(path: &str) -> Option<String> {
    let path = path.trim();
    if path.is_empty() || path.contains('\0') {
        return None;
    }
    let normalized = path.replace('\\', "/").to_lowercase();
    let (prefix, rest) = if let Some(rest) = normalized.strip_prefix("//?/unc/") {
        ("//", rest)
    } else {
        let path = normalized.strip_prefix("//?/").unwrap_or(&normalized);
        if let Some(rest) = path.strip_prefix("//") {
            ("//", rest)
        } else if let Some(rest) = path.strip_prefix('/') {
            ("/", rest)
        } else if path.as_bytes().get(1) == Some(&b':') && path.as_bytes()[0].is_ascii_alphabetic()
        {
            path.split_at(if path[2..].starts_with('/') { 3 } else { 2 })
        } else {
            ("", path)
        }
    };
    // A parent component cannot escape a drive root or a UNC server/share pair.
    let root_depth = if prefix == "//" { 2 } else { 0 };
    let mut parts = Vec::new();
    for part in rest.split('/') {
        match part {
            "" | "." => continue,
            ".." if parts.len() > root_depth && parts.last() != Some(&"..") => {
                parts.pop();
            }
            ".." if prefix.ends_with('/') => continue,
            _ => parts.push(part),
        }
    }
    (parts.len() > root_depth).then(|| format!("{prefix}{}", parts.join("/")))
}

pub(crate) fn same_path(a: &str, b: &str) -> bool {
    path_key(a).is_some_and(|key| path_key(b).as_ref() == Some(&key))
}

// Immediately closing a loading player may emit (0, unknown). It must not
// erase a previous checkpoint. Zero with a known duration is a real restart.
fn usable(row: &LocalHistory) -> bool {
    row.position.is_finite()
        && (row.position > 0.0 || (row.position == 0.0 && known_duration(row.duration)))
}

// Zero denotes an unknown duration; a finite position can still be useful.
fn known_duration(duration: f64) -> bool {
    duration.is_finite() && duration > 0.0
}

fn sanitize(row: &mut LocalHistory) {
    if !known_duration(row.duration) {
        row.duration = 0.0;
    } else {
        row.position = row.position.min(row.duration);
    }
}

/// Most recent first. A new snapshot wins ties because `at` has second precision.
pub(crate) fn remember(rows: &mut Vec<LocalHistory>, row: LocalHistory) {
    if !usable(&row) || path_key(&row.path).is_none() {
        return;
    }
    rows.insert(0, row);
    rows.sort_by_key(|item| Reverse(item.at));
    let mut seen = HashSet::with_capacity(rows.len().min(LIMIT));
    rows.retain_mut(|item| {
        if seen.len() == LIMIT || !usable(item) {
            return false;
        }
        sanitize(item);
        path_key(&item.path).is_some_and(|key| seen.insert(key))
    });
}

/// Seconds to seek, or zero to play from the beginning. Ignore list order on
/// older saves, but prefer the first row in a tie, just as `remember` does.
pub(crate) fn resume(rows: &[LocalHistory], path: &str) -> f64 {
    let Some(key) = path_key(path) else {
        return 0.0;
    };
    let Some(row) = rows
        .iter()
        .filter(|row| usable(row) && path_key(&row.path).as_ref() == Some(&key))
        .min_by_key(|row| Reverse(row.at))
    else {
        return 0.0;
    };

    // Scale both margins down for clips; cap them for long movies.
    let start = if known_duration(row.duration) {
        let end_margin = (row.duration * 0.05).min(30.0);
        if row.position >= row.duration - end_margin {
            return 0.0;
        }
        (row.duration * 0.05).min(3.0)
    } else {
        3.0
    };
    if row.position > start {
        row.position
    } else {
        0.0
    }
}

/// Remove all spellings, including duplicates in uncleaned legacy history.
/// The caller only needs to persist the list when this returns true.
pub(crate) fn remove(rows: &mut Vec<LocalHistory>, path: &str) -> bool {
    let Some(key) = path_key(path) else {
        return false;
    };
    let before = rows.len();
    rows.retain(|row| path_key(&row.path).as_ref() != Some(&key));
    rows.len() != before
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn drive_aliases_and_unicode() {
        let file = r"D:\视频\Été.mp4";
        for alias in [
            r"d:/视频//./été.MP4",
            r"\\?\D:\视频\tmp\..\ÉTÉ.mp4",
            r" D:\视频\été.mp4 ",
        ] {
            assert!(same_path(file, alias));
            assert!(same_path(alias, file));
        }
    }

    #[test]
    fn shares_have_distinct_roots() {
        let file = r"\\nas\share\a.mkv";
        assert!(same_path(file, r"\\?\UNC\NAS\share\..\A.mkv"));
        assert!(!same_path(file, r"\nas\share\a.mkv"));
        assert!(!same_path(file, "//nas/other/a.mkv"));
    }

    #[test]
    fn relative_and_invalid_paths_do_not_collide() {
        assert!(!same_path("C:a", "C:/a"));
        assert!(!same_path("../a", "a"));
        assert!(!same_path("C:/a", "D:/a"));
        for invalid in ["", "  ", "a\0b", ".", "C:/", "//server/share"] {
            assert!(!same_path(invalid, invalid));
        }
    }

    fn entry(path: &str, at: u64, position: f64, duration: f64) -> LocalHistory {
        LocalHistory {
            path: path.into(),
            title: format!("snapshot {at}"),
            position,
            duration,
            at,
        }
    }

    #[test]
    fn stable_ties_and_late_snapshots() {
        let mut rows = vec![
            entry("a", 2, 10., 100.),
            entry("b", 5, 15., 100.),
            entry("A", 5, 20., 100.),
        ];
        remember(&mut rows, entry("a", 3, 30., 100.));
        assert_eq!(rows.len(), 2);
        assert_eq!(rows[0].path, "b");
        assert_eq!(rows[1].title, "snapshot 5");
        assert_eq!(rows[1].position, 20.);
        remember(&mut rows, entry("a", 5, 12., 100.));
        assert_eq!(rows[0].position, 12.);
        assert_eq!(rows[0].duration, 100.);
        assert_eq!(rows[1].path, "b");
    }

    #[test]
    fn dedup_before_limiting_unsorted_history() {
        let mut rows = (0..75)
            .map(|i| entry(&format!("d:/v/{i}"), i, 10., 100.))
            .collect::<Vec<_>>();
        rows.extend((80..150).map(|i| entry("D:/V/70", i, 12., 100.)));
        rows.push(entry(" ", 200, 10., 100.));
        remember(&mut rows, entry("x", 1, 10., 100.));
        assert_eq!(rows.len(), 60);
        assert_eq!(rows[0].at, 149);
        assert_eq!(rows[59].at, 15);
        assert!(rows.windows(2).all(|w| w[0].at > w[1].at));
    }

    #[test]
    fn invalid_writes_never_displace_good_progress() {
        let mut rows = vec![entry("a", 1, 42., 90.)];
        for pos in [f64::NAN, f64::INFINITY, f64::NEG_INFINITY, -1.] {
            remember(&mut rows, entry("A", 2, pos, 90.));
        }
        remember(&mut rows, entry("  ", 3, 10., 90.));
        assert_eq!(rows.len(), 1);
        assert_eq!((rows[0].at, rows[0].position), (1, 42.));
    }

    #[test]
    fn sanitize_old_and_new_snapshots() {
        let mut rows = vec![
            entry("a", 9, f64::NAN, 12.),
            entry("a", 4, 35., 20.),
            entry("b", 2, 9., -1.),
        ];
        remember(&mut rows, entry("c", 5, 25., f64::INFINITY));
        assert_eq!(rows.len(), 3);
        assert_eq!((rows[0].duration, rows[0].position), (0., 25.));
        assert_eq!((rows[1].at, rows[1].position), (4, 20.));
        assert_eq!(rows[2].duration, 0.);
    }

    #[test]
    fn completed_item_stays_visible_and_replays_from_start() {
        let mut rows = vec![entry("x", 1, 20., 100.)];
        remember(&mut rows, entry("X", 2, 105., 100.));
        assert_eq!(rows[0].position, 100.);
        assert_eq!(resume(&rows, "x"), 0.);
        for (position, expected) in [(3., 0.), (3.01, 3.01), (94.99, 94.99), (95., 0.)] {
            assert_eq!(resume(&[entry("x", 1, position, 100.)], "x"), expected);
        }
        assert_eq!(resume(&[entry("x", 1, 7100., 7200.)], "x"), 7100.);
        assert_eq!(resume(&[entry("x", 1, 7170., 7200.)], "x"), 0.);
    }

    #[test]
    fn short_clips_can_resume_inside_fixed_player_margins() {
        for (position, expected) in [(0.1, 0.), (0.5, 0.5), (1.8, 1.8), (1.9, 0.)] {
            assert_eq!(resume(&[entry("x", 1, position, 2.)], "x"), expected);
        }
    }

    #[test]
    fn latest_valid_record_decides_even_when_finished() {
        let mut rows = vec![
            entry("D:/v", 1, 12., 60.),
            entry("d:/V", 5, 60., 60.),
            entry("D:/V", 6, f64::NAN, 60.),
        ];
        assert_eq!(resume(&rows, "d:/v"), 0.);
        rows.push(entry("D:/V", 7, 19., f64::NAN));
        rows.push(entry("d:/v", 7, 25., 60.));
        assert_eq!(resume(&rows, "d:/v"), 19.);
        assert_eq!(resume(&rows, "missing"), 0.);
        assert_eq!(resume(&rows, ""), 0.);
    }

    #[test]
    fn closing_while_loading_does_not_erase_a_checkpoint() {
        let mut rows = vec![entry("a", 1, 36., 100.)];
        remember(&mut rows, entry("A", 2, 0., 0.));
        assert_eq!(rows[0].at, 1);
        rows.push(entry("a", 3, 0., f64::NAN));
        assert_eq!(resume(&rows, "A"), 36.);
        remember(&mut rows, entry("A", 4, 0., 100.));
        assert_eq!(rows.len(), 1);
        assert_eq!(resume(&rows, "a"), 0.);
        remember(&mut rows, entry("a", 5, 15., 100.));
        assert_eq!(resume(&rows, "A"), 15.);
    }

    #[test]
    fn remove_clears_aliases_only_and_reports_actual_changes() {
        let mut rows = vec![
            entry("D:/f/a", 1, 10., 40.),
            entry("C:/f/a", 2, 20., 40.),
            entry("d:/F/./A", 3, f64::NAN, 0.),
            entry("d:/f/ab", 4, 13., 40.),
        ];
        assert!(!remove(&mut rows, " "));
        assert!(remove(&mut rows, "d:/f/A"));
        assert!(!remove(&mut rows, "D:/f/a"));
        assert_eq!(resume(&rows, "d:/f/a"), 0.);
        assert_eq!(
            rows.iter().map(|r| r.path.as_str()).collect::<Vec<_>>(),
            ["C:/f/a", "d:/f/ab"]
        );
        remember(&mut rows, entry("D:/f/a", 5, 8., 40.));
        assert_eq!(resume(&rows, "d:/f/a"), 8.);
    }
}

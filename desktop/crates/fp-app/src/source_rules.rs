//! Source install and 18+ visibility rules shared with the Android/iOS clients.
//!
//! A source is 18+ only when it is marked `adult: true`. Missing, false, or any
//! other value is treated as not 18+. Name, tag, rating and similar text matches
//! are not used.

use fp_protocol::{json_marks_adult, SourceManifest};
use serde_json::Value;

/// Settings > About version clicks that unlock hidden advanced mode.
pub struct HiddenModeTaps {
    window_ms: u128,
    taps: u32,
    last_at_ms: u128,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum HiddenModeTap {
    None,
    Hint,
    Enabled,
}

impl HiddenModeTaps {
    pub fn new() -> Self {
        Self {
            window_ms: 2_500,
            taps: 0,
            last_at_ms: 0,
        }
    }

    pub fn count(&self) -> u32 {
        self.taps
    }

    pub fn tap(&mut self, now_ms: u128, already_enabled: bool) -> HiddenModeTap {
        if already_enabled {
            self.taps = 0;
            return HiddenModeTap::None;
        }
        if self.last_at_ms != 0 && now_ms.saturating_sub(self.last_at_ms) > self.window_ms {
            self.taps = 0;
        }
        self.last_at_ms = now_ms;
        self.taps += 1;
        match self.taps {
            2 => HiddenModeTap::Hint,
            5 => {
                self.taps = 0;
                HiddenModeTap::Enabled
            }
            _ => HiddenModeTap::None,
        }
    }
}

pub fn catalog_marks_adult(row: &Value) -> bool {
    json_marks_adult(row.get("adult"))
}

pub fn manifest_marks_adult(manifest: &SourceManifest) -> bool {
    manifest.adult
}

/// Detect `adult: true` in a local JS/V2 script without executing it.
/// Only a boolean true counts; names and comments that merely mention adult do not.
pub fn script_marks_adult(script: &str) -> bool {
    let bytes = script.as_bytes();
    let mut index = 0;
    while index < bytes.len() {
        if let Some(found) = find_adult_key(bytes, index) {
            let mut cursor = found;
            while cursor < bytes.len() && bytes[cursor].is_ascii_whitespace() {
                cursor += 1;
            }
            if cursor < bytes.len() && bytes[cursor] == b':' {
                cursor += 1;
                while cursor < bytes.len() && bytes[cursor].is_ascii_whitespace() {
                    cursor += 1;
                }
                if bytes[cursor..].starts_with(b"true")
                    && bytes
                        .get(cursor + 4)
                        .is_none_or(|next| !next.is_ascii_alphanumeric() && *next != b'_')
                {
                    return true;
                }
            }
            index = found + 5;
        } else {
            break;
        }
    }
    false
}

fn find_adult_key(bytes: &[u8], from: usize) -> Option<usize> {
    let mut index = from;
    while index + 5 <= bytes.len() {
        if bytes[index..].starts_with(b"adult") {
            let before_ok = index == 0
                || matches!(
                    bytes[index - 1],
                    b'{' | b',' | b'"' | b'\'' | b' ' | b'\n' | b'\r' | b'\t'
                );
            let after = bytes.get(index + 5).copied();
            let after_ok = matches!(after, None | Some(b'"' | b'\'' | b':' | b' ' | b'\n' | b'\r' | b'\t'));
            if before_ok && after_ok {
                let mut cursor = index + 5;
                if matches!(after, Some(b'"' | b'\'')) {
                    cursor += 1;
                }
                return Some(cursor);
            }
        }
        index += 1;
    }
    None
}

pub fn source_is_adult(catalog_adult: bool, manifest_adult: bool, script: Option<&str>) -> bool {
    catalog_adult || manifest_adult || script.is_some_and(script_marks_adult)
}

pub fn visible_when(adult: bool, hidden_advanced_mode: bool) -> bool {
    hidden_advanced_mode || !adult
}

pub fn parse_recommended_sources(value: &Value) -> Vec<RecommendedCatalogEntry> {
    let list = value
        .get("sources")
        .and_then(Value::as_array)
        .or_else(|| {
            value
                .get("data")
                .and_then(|data| data.get("sources"))
                .and_then(Value::as_array)
        });
    let Some(list) = list else {
        return Vec::new();
    };
    let mut items = Vec::new();
    for entry in list {
        if entry.get("kind").and_then(Value::as_str) == Some("gateway") {
            continue;
        }
        let url = entry
            .get("url")
            .and_then(Value::as_str)
            .filter(|value| !value.is_empty())
            .or_else(|| {
                entry
                    .get("package_url")
                    .and_then(Value::as_str)
                    .filter(|value| !value.is_empty())
            })
            .unwrap_or("")
            .to_string();
        if url.is_empty() {
            continue;
        }
        items.push(RecommendedCatalogEntry {
            name: entry
                .get("name")
                .and_then(Value::as_str)
                .unwrap_or(&url)
                .to_string(),
            url,
            kind: entry
                .get("kind")
                .and_then(Value::as_str)
                .unwrap_or("online")
                .to_string(),
            summary: entry
                .get("description")
                .or_else(|| entry.get("summary"))
                .and_then(Value::as_str)
                .unwrap_or("")
                .to_string(),
            source_id: entry
                .get("source_id")
                .or_else(|| entry.get("id"))
                .and_then(Value::as_str)
                .unwrap_or("")
                .to_string(),
            package_sha256: entry
                .get("package_sha256")
                .and_then(Value::as_str)
                .unwrap_or("")
                .to_ascii_lowercase(),
            package_size: entry
                .get("package_size")
                .and_then(Value::as_i64)
                .unwrap_or(0),
            version: entry
                .get("package_version")
                .or_else(|| entry.get("version"))
                .and_then(Value::as_str)
                .unwrap_or("")
                .to_string(),
            adult: catalog_marks_adult(entry),
        });
    }
    items
}

#[derive(Clone, Debug, PartialEq)]
pub struct RecommendedCatalogEntry {
    pub name: String,
    pub url: String,
    pub kind: String,
    pub summary: String,
    pub source_id: String,
    pub package_sha256: String,
    pub package_size: i64,
    pub version: String,
    pub adult: bool,
}

pub fn visible_recommendations(
    items: &[RecommendedCatalogEntry],
    hidden_advanced_mode: bool,
) -> Vec<RecommendedCatalogEntry> {
    items
        .iter()
        .filter(|item| visible_when(item.adult, hidden_advanced_mode))
        .cloned()
        .collect()
}

/// Restore the explicitly chosen installed source; never invent a default source.
pub fn startup_source_url<'a>(
    chosen_url: Option<&'a str>,
    chosen: bool,
    visible_urls: &'a [String],
) -> Option<&'a str> {
    if !chosen {
        return None;
    }
    if let Some(url) = chosen_url {
        if visible_urls.iter().any(|item| item == url) {
            return Some(url);
        }
    }
    visible_urls.first().map(String::as_str)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn name_and_tag_matches_are_not_adult() {
        assert!(!catalog_marks_adult(&json!({"name": "ThisAv", "kind": "local-js"})));
        assert!(!catalog_marks_adult(&json!({"id": "onlyav", "name": "OnlyAV"})));
        assert!(!catalog_marks_adult(&json!({"name": "Catalog", "rating": "nsfw"})));
        assert!(!catalog_marks_adult(&json!({"name": "Catalog", "tags": "adult"})));
        assert!(!script_marks_adult("var __FP_SOURCE = { id: 'thisav', name: 'ThisAV' };"));
    }

    #[test]
    fn only_boolean_true_marks_adult() {
        assert!(catalog_marks_adult(&json!({"name": "Catalog", "adult": true})));
        assert!(!catalog_marks_adult(&json!({"name": "Catalog"})));
        assert!(!catalog_marks_adult(&json!({"name": "Catalog", "adult": false})));
        assert!(!catalog_marks_adult(&json!({"name": "Catalog", "adult": "true"})));
        assert!(script_marks_adult("manifest: { id: 'x', adult: true }"));
        assert!(script_marks_adult(r#"{ "adult": true }"#));
        assert!(!script_marks_adult("manifest: { id: 'x', adult: false }"));
        assert!(!script_marks_adult("manifest: { id: 'x' }"));
    }

    #[test]
    fn hidden_mode_filters_adult_recommendations() {
        let adult = RecommendedCatalogEntry {
            name: "Marked".into(),
            url: "https://example.com/a.js".into(),
            kind: "local-js".into(),
            summary: String::new(),
            source_id: "a".into(),
            package_sha256: String::new(),
            package_size: 0,
            version: String::new(),
            adult: true,
        };
        let plain = RecommendedCatalogEntry {
            name: "ThisAv".into(),
            url: "https://example.com/thisav.js".into(),
            kind: "local-js".into(),
            summary: String::new(),
            source_id: "thisav".into(),
            package_sha256: String::new(),
            package_size: 0,
            version: String::new(),
            adult: false,
        };
        let items = vec![adult.clone(), plain.clone()];
        assert_eq!(visible_recommendations(&items, false), vec![plain.clone()]);
        assert_eq!(visible_recommendations(&items, true), items);
        assert!(!visible_when(true, false));
        assert!(visible_when(true, true));
        assert!(visible_when(false, false));
    }

    #[test]
    fn parse_recommended_keeps_unmarked_thisav_and_reads_adult_flag() {
        let value = json!({
            "sources": [
                {"id": "thisav", "name": "ThisAv", "kind": "local-js", "package_url": "https://example.com/thisav.js"},
                {"id": "marked", "name": "Marked", "kind": "local-js", "url": "https://example.com/a.js", "adult": true},
                {"id": "gw", "name": "Old", "kind": "gateway", "url": "https://example.com/gw"}
            ]
        });
        let items = parse_recommended_sources(&value);
        assert_eq!(items.len(), 2);
        assert!(!items[0].adult);
        assert_eq!(items[0].name, "ThisAv");
        assert!(items[1].adult);
    }

    #[test]
    fn version_taps_hint_then_enable() {
        let mut taps = HiddenModeTaps::new();
        assert_eq!(taps.tap(1_000, false), HiddenModeTap::None);
        assert_eq!(taps.tap(1_100, false), HiddenModeTap::Hint);
        assert_eq!(taps.tap(1_200, false), HiddenModeTap::None);
        assert_eq!(taps.tap(1_300, false), HiddenModeTap::None);
        assert_eq!(taps.tap(1_400, false), HiddenModeTap::Enabled);
        assert_eq!(taps.tap(1_500, true), HiddenModeTap::None);
    }

    #[test]
    fn startup_never_invents_a_default_source() {
        let visible = vec!["plain".to_string()];
        assert_eq!(startup_source_url(Some("adult"), true, &visible), Some("plain"));
        assert_eq!(startup_source_url(None, false, &visible), None);
        assert_eq!(startup_source_url(Some("plain"), true, &visible), Some("plain"));
    }
}

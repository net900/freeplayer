//! SourceProtocol v1 DTOs.
//!
//! Field names mirror `source-protocol-v1.md` and `sp/models.dart`. Parsing is
//! hand-written because the original is intentionally forgiving about types:
//! the helpers below reproduce `str`, `intOr`, `doubleOr`, `boolOr`, `mapOr`,
//! `listOr` and `stringList` one for one.

use std::collections::BTreeMap;
use std::time::Duration;

use serde_json::{Map, Value};

pub type JsonMap = Map<String, Value>;

/// `str(Object?)`: only a real string survives; everything else is `""`.
pub fn str_or(v: Option<&Value>) -> String {
    match v {
        Some(Value::String(s)) => s.clone(),
        _ => String::new(),
    }
}

fn value_to_string(v: &Value) -> String {
    match v {
        Value::String(s) => s.clone(),
        Value::Null => String::new(),
        Value::Bool(b) => b.to_string(),
        Value::Number(n) => n.to_string(),
        other => other.to_string(),
    }
}

/// `intOr(Object?, [fallback])`.
pub fn int_or(v: Option<&Value>, fallback: i64) -> i64 {
    match v {
        Some(Value::Number(n)) => {
            if let Some(i) = n.as_i64() {
                i
            } else if let Some(u) = n.as_u64() {
                i64::try_from(u).unwrap_or(fallback)
            } else if let Some(f) = n.as_f64() {
                f.trunc() as i64
            } else {
                fallback
            }
        }
        Some(Value::String(s)) => s.parse::<i64>().unwrap_or(fallback),
        _ => fallback,
    }
}

/// `doubleOr(Object?, [fallback])`.
pub fn double_or(v: Option<&Value>, fallback: f64) -> f64 {
    match v {
        Some(Value::Number(n)) => n.as_f64().unwrap_or(fallback),
        Some(Value::String(s)) => s.parse::<f64>().unwrap_or(fallback),
        _ => fallback,
    }
}

/// A source is 18+ only when `adult` is the JSON boolean `true`.
pub fn json_marks_adult(v: Option<&Value>) -> bool {
    matches!(v, Some(Value::Bool(true)))
}

/// `boolOr(Object?, [fallback])`.
pub fn bool_or(v: Option<&Value>, fallback: bool) -> bool {
    match v {
        Some(Value::Bool(b)) => *b,
        Some(Value::Number(n)) => n.as_f64().map(|f| f != 0.0).unwrap_or(fallback),
        Some(Value::String(s)) => s == "true" || s == "1",
        _ => fallback,
    }
}

/// `mapOr(Object?)`: a non-object becomes an empty map.
pub fn map_or(v: Option<&Value>) -> JsonMap {
    match v {
        Some(Value::Object(m)) => m.clone(),
        _ => JsonMap::new(),
    }
}

/// `listOr(Object?)`: a non-list becomes an empty list.
pub fn list_or(v: Option<&Value>) -> Vec<Value> {
    match v {
        Some(Value::Array(items)) => items.clone(),
        _ => Vec::new(),
    }
}

/// `stringList(Object?)`: drops null and empty entries, stringifies the rest.
pub fn string_list(v: Option<&Value>) -> Vec<String> {
    // Iterate the array in place: cloning it first doubled the parse cost.
    match v {
        Some(Value::Array(items)) => items
            .iter()
            .map(value_to_string)
            .filter(|s| !s.is_empty())
            .collect(),
        _ => Vec::new(),
    }
}

/// Map with string values, mirroring `{for (e in mapOr(...)) e.key: value?.toString() ?? ''}`.
fn string_map(v: Option<&Value>) -> BTreeMap<String, String> {
    match v {
        Some(Value::Object(map)) => map
            .iter()
            .map(|(key, value)| (key.clone(), value_to_string(value)))
            .collect(),
        _ => BTreeMap::new(),
    }
}

fn opt_object<T>(v: Option<&Value>, parse: fn(&Value) -> T) -> Option<T> {
    match v {
        Some(value @ Value::Object(_)) => Some(parse(value)),
        _ => None,
    }
}

fn objects<T>(v: Option<&Value>, parse: fn(&Value) -> T) -> Vec<T> {
    match v {
        Some(Value::Array(items)) => items.iter().map(parse).collect(),
        _ => Vec::new(),
    }
}

/// One-pass deserialization with the same coercion rules as the `*_or`
/// helpers above.
///
/// `from_json` has to build a `serde_json::Value` tree before it can walk it.
/// These visitors let `serde_json` stream straight into the DTOs instead: the
/// lenient semantics are identical, but no intermediate tree is allocated.
/// Both paths are pinned together by
/// `tests::direct_parse_matches_value_parse`.
mod lenient {
    use super::{Item, ItemPage, ItemWire, JsonMap};
    use serde::de::value::MapAccessDeserializer;
    use serde::de::{self, Deserialize, Deserializer, IgnoredAny, MapAccess, SeqAccess, Visitor};
    use serde_json::{Map, Number, Value};
    use std::fmt;

    struct StrVisitor;

    impl<'de> Visitor<'de> for StrVisitor {
        type Value = String;

        fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
            f.write_str("a string")
        }

        fn visit_str<E: de::Error>(self, value: &str) -> Result<String, E> {
            Ok(value.to_owned())
        }

        fn visit_string<E: de::Error>(self, value: String) -> Result<String, E> {
            Ok(value)
        }

        fn visit_unit<E: de::Error>(self) -> Result<String, E> {
            Ok(String::new())
        }

        fn visit_bool<E: de::Error>(self, _: bool) -> Result<String, E> {
            Ok(String::new())
        }

        fn visit_i64<E: de::Error>(self, _: i64) -> Result<String, E> {
            Ok(String::new())
        }

        fn visit_u64<E: de::Error>(self, _: u64) -> Result<String, E> {
            Ok(String::new())
        }

        fn visit_f64<E: de::Error>(self, _: f64) -> Result<String, E> {
            Ok(String::new())
        }

        fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<String, A::Error> {
            while seq.next_element::<IgnoredAny>()?.is_some() {}
            Ok(String::new())
        }

        fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<String, A::Error> {
            while map.next_entry::<IgnoredAny, IgnoredAny>()?.is_some() {}
            Ok(String::new())
        }
    }

    pub(super) fn string<'de, D: Deserializer<'de>>(d: D) -> Result<String, D::Error> {
        d.deserialize_any(StrVisitor)
    }

    struct IntVisitor;

    impl<'de> Visitor<'de> for IntVisitor {
        type Value = i64;

        fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
            f.write_str("an integer or a string holding one")
        }

        fn visit_i64<E: de::Error>(self, value: i64) -> Result<i64, E> {
            Ok(value)
        }

        fn visit_u64<E: de::Error>(self, value: u64) -> Result<i64, E> {
            Ok(i64::try_from(value).unwrap_or(0))
        }

        fn visit_f64<E: de::Error>(self, value: f64) -> Result<i64, E> {
            Ok(value.trunc() as i64)
        }

        fn visit_str<E: de::Error>(self, value: &str) -> Result<i64, E> {
            Ok(value.parse().unwrap_or(0))
        }

        fn visit_string<E: de::Error>(self, value: String) -> Result<i64, E> {
            Ok(value.parse().unwrap_or(0))
        }

        fn visit_bool<E: de::Error>(self, _: bool) -> Result<i64, E> {
            Ok(0)
        }

        fn visit_unit<E: de::Error>(self) -> Result<i64, E> {
            Ok(0)
        }

        fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<i64, A::Error> {
            while seq.next_element::<IgnoredAny>()?.is_some() {}
            Ok(0)
        }

        fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<i64, A::Error> {
            while map.next_entry::<IgnoredAny, IgnoredAny>()?.is_some() {}
            Ok(0)
        }
    }

    pub(super) fn int<'de, D: Deserializer<'de>>(d: D) -> Result<i64, D::Error> {
        d.deserialize_any(IntVisitor)
    }

    /// One array element of `stringList`: `value?.toString() ?? ''`.
    struct ListItem(String);

    impl<'de> Deserialize<'de> for ListItem {
        fn deserialize<D: Deserializer<'de>>(d: D) -> Result<Self, D::Error> {
            d.deserialize_any(ListItemVisitor)
        }
    }

    struct ListItemVisitor;

    impl<'de> Visitor<'de> for ListItemVisitor {
        type Value = ListItem;

        fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
            f.write_str("any value")
        }

        fn visit_str<E: de::Error>(self, value: &str) -> Result<ListItem, E> {
            Ok(ListItem(value.to_owned()))
        }

        fn visit_string<E: de::Error>(self, value: String) -> Result<ListItem, E> {
            Ok(ListItem(value))
        }

        fn visit_bool<E: de::Error>(self, value: bool) -> Result<ListItem, E> {
            Ok(ListItem(value.to_string()))
        }

        fn visit_i64<E: de::Error>(self, value: i64) -> Result<ListItem, E> {
            Ok(ListItem(value.to_string()))
        }

        fn visit_u64<E: de::Error>(self, value: u64) -> Result<ListItem, E> {
            Ok(ListItem(value.to_string()))
        }

        fn visit_f64<E: de::Error>(self, value: f64) -> Result<ListItem, E> {
            Ok(ListItem(
                Number::from_f64(value)
                    .map(|number| number.to_string())
                    .unwrap_or_default(),
            ))
        }

        fn visit_unit<E: de::Error>(self) -> Result<ListItem, E> {
            Ok(ListItem(String::new()))
        }

        fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<ListItem, A::Error> {
            let mut items = Vec::new();
            while let Some(value) = seq.next_element::<Value>()? {
                items.push(value);
            }
            Ok(ListItem(Value::Array(items).to_string()))
        }

        fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<ListItem, A::Error> {
            let mut out = Map::new();
            while let Some((key, value)) = map.next_entry::<String, Value>()? {
                out.insert(key, value);
            }
            Ok(ListItem(Value::Object(out).to_string()))
        }
    }

    struct ListVisitor;

    impl<'de> Visitor<'de> for ListVisitor {
        type Value = Vec<String>;

        fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
            f.write_str("a list")
        }

        fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<Vec<String>, A::Error> {
            let mut out = Vec::new();
            while let Some(value) = seq.next_element::<ListItem>()? {
                if !value.0.is_empty() {
                    out.push(value.0);
                }
            }
            Ok(out)
        }

        fn visit_bool<E: de::Error>(self, _: bool) -> Result<Vec<String>, E> {
            Ok(Vec::new())
        }

        fn visit_i64<E: de::Error>(self, _: i64) -> Result<Vec<String>, E> {
            Ok(Vec::new())
        }

        fn visit_u64<E: de::Error>(self, _: u64) -> Result<Vec<String>, E> {
            Ok(Vec::new())
        }

        fn visit_f64<E: de::Error>(self, _: f64) -> Result<Vec<String>, E> {
            Ok(Vec::new())
        }

        fn visit_str<E: de::Error>(self, _: &str) -> Result<Vec<String>, E> {
            Ok(Vec::new())
        }

        fn visit_unit<E: de::Error>(self) -> Result<Vec<String>, E> {
            Ok(Vec::new())
        }

        fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<Vec<String>, A::Error> {
            while map.next_entry::<IgnoredAny, IgnoredAny>()?.is_some() {}
            Ok(Vec::new())
        }
    }

    pub(super) fn string_list<'de, D: Deserializer<'de>>(d: D) -> Result<Vec<String>, D::Error> {
        d.deserialize_any(ListVisitor)
    }

    struct ObjVisitor;

    impl<'de> Visitor<'de> for ObjVisitor {
        type Value = JsonMap;

        fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
            f.write_str("an object")
        }

        fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<JsonMap, A::Error> {
            let mut out = Map::new();
            while let Some((key, value)) = map.next_entry::<String, Value>()? {
                out.insert(key, value);
            }
            Ok(out)
        }

        fn visit_bool<E: de::Error>(self, _: bool) -> Result<JsonMap, E> {
            Ok(JsonMap::new())
        }

        fn visit_i64<E: de::Error>(self, _: i64) -> Result<JsonMap, E> {
            Ok(JsonMap::new())
        }

        fn visit_u64<E: de::Error>(self, _: u64) -> Result<JsonMap, E> {
            Ok(JsonMap::new())
        }

        fn visit_f64<E: de::Error>(self, _: f64) -> Result<JsonMap, E> {
            Ok(JsonMap::new())
        }

        fn visit_str<E: de::Error>(self, _: &str) -> Result<JsonMap, E> {
            Ok(JsonMap::new())
        }

        fn visit_unit<E: de::Error>(self) -> Result<JsonMap, E> {
            Ok(JsonMap::new())
        }

        fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<JsonMap, A::Error> {
            while seq.next_element::<IgnoredAny>()?.is_some() {}
            Ok(JsonMap::new())
        }
    }

    pub(super) fn object_map<'de, D: Deserializer<'de>>(d: D) -> Result<JsonMap, D::Error> {
        d.deserialize_any(ObjVisitor)
    }

    struct ItemsVisitor;

    impl<'de> Visitor<'de> for ItemsVisitor {
        type Value = Vec<Item>;

        fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
            f.write_str("a list of items")
        }

        fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<Vec<Item>, A::Error> {
            let mut out = Vec::new();
            while let Some(item) = seq.next_element::<Item>()? {
                out.push(item);
            }
            Ok(out)
        }

        fn visit_bool<E: de::Error>(self, _: bool) -> Result<Vec<Item>, E> {
            Ok(Vec::new())
        }

        fn visit_i64<E: de::Error>(self, _: i64) -> Result<Vec<Item>, E> {
            Ok(Vec::new())
        }

        fn visit_u64<E: de::Error>(self, _: u64) -> Result<Vec<Item>, E> {
            Ok(Vec::new())
        }

        fn visit_f64<E: de::Error>(self, _: f64) -> Result<Vec<Item>, E> {
            Ok(Vec::new())
        }

        fn visit_str<E: de::Error>(self, _: &str) -> Result<Vec<Item>, E> {
            Ok(Vec::new())
        }

        fn visit_unit<E: de::Error>(self) -> Result<Vec<Item>, E> {
            Ok(Vec::new())
        }

        fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<Vec<Item>, A::Error> {
            while map.next_entry::<IgnoredAny, IgnoredAny>()?.is_some() {}
            Ok(Vec::new())
        }
    }

    pub(super) fn items<'de, D: Deserializer<'de>>(d: D) -> Result<Vec<Item>, D::Error> {
        d.deserialize_any(ItemsVisitor)
    }

    pub(super) struct ItemVisitor;

    impl<'de> Visitor<'de> for ItemVisitor {
        type Value = Item;

        fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
            f.write_str("an item object")
        }

        fn visit_map<A: MapAccess<'de>>(self, map: A) -> Result<Item, A::Error> {
            let wire = ItemWire::deserialize(MapAccessDeserializer::new(map))?;
            Ok(Item::from_wire(wire))
        }

        fn visit_bool<E: de::Error>(self, _: bool) -> Result<Item, E> {
            Ok(Item::default())
        }

        fn visit_i64<E: de::Error>(self, _: i64) -> Result<Item, E> {
            Ok(Item::default())
        }

        fn visit_u64<E: de::Error>(self, _: u64) -> Result<Item, E> {
            Ok(Item::default())
        }

        fn visit_f64<E: de::Error>(self, _: f64) -> Result<Item, E> {
            Ok(Item::default())
        }

        fn visit_str<E: de::Error>(self, _: &str) -> Result<Item, E> {
            Ok(Item::default())
        }

        fn visit_unit<E: de::Error>(self) -> Result<Item, E> {
            Ok(Item::default())
        }

        fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<Item, A::Error> {
            while seq.next_element::<IgnoredAny>()?.is_some() {}
            Ok(Item::default())
        }
    }

    pub(super) struct ItemPageVisitor;

    impl<'de> Visitor<'de> for ItemPageVisitor {
        type Value = ItemPage;

        fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
            f.write_str("an item page object")
        }

        fn visit_map<A: MapAccess<'de>>(self, map: A) -> Result<ItemPage, A::Error> {
            let wire = super::ItemPageWire::deserialize(MapAccessDeserializer::new(map))?;
            Ok(ItemPage {
                items: wire.items,
                next: wire.next,
                total: wire.total,
            })
        }

        fn visit_bool<E: de::Error>(self, _: bool) -> Result<ItemPage, E> {
            Ok(ItemPage::default())
        }

        fn visit_i64<E: de::Error>(self, _: i64) -> Result<ItemPage, E> {
            Ok(ItemPage::default())
        }

        fn visit_u64<E: de::Error>(self, _: u64) -> Result<ItemPage, E> {
            Ok(ItemPage::default())
        }

        fn visit_f64<E: de::Error>(self, _: f64) -> Result<ItemPage, E> {
            Ok(ItemPage::default())
        }

        fn visit_str<E: de::Error>(self, _: &str) -> Result<ItemPage, E> {
            Ok(ItemPage::default())
        }

        fn visit_unit<E: de::Error>(self) -> Result<ItemPage, E> {
            Ok(ItemPage::default())
        }

        fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<ItemPage, A::Error> {
            while seq.next_element::<IgnoredAny>()?.is_some() {}
            Ok(ItemPage::default())
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct SourceManifest {
    pub id: String,
    pub name: String,
    pub version: String,
    pub protocol: String,
    pub description: String,
    pub icon: String,
    pub brand: Option<SourceBrand>,
    pub capabilities: Vec<String>,
    pub auth: Option<SourceAuthInfo>,
    /// Decryption modules: built-in ids and/or downloadable, hash-pinned DLLs.
    pub decryptors: Vec<DecryptorSpec>,
    /// Logical action -> path template. Placeholders: {source_id}, {item_id},
    /// {comment_id}, {album_id}; a template may also be an absolute URL.
    pub endpoints: BTreeMap<String, String>,
    pub extra: JsonMap,
    /// True only when the source JSON marks `adult: true`.
    pub adult: bool,
}

impl SourceManifest {
    pub fn supports(&self, capability: &str) -> bool {
        self.capabilities.iter().any(|c| c == capability)
    }

    pub fn from_json(v: &Value) -> Self {
        let mut endpoints = string_map(v.get("endpoints"));
        endpoints.retain(|_, value| !value.is_empty());
        Self {
            id: str_or(v.get("id")),
            name: str_or(v.get("name")),
            version: str_or(v.get("version")),
            protocol: str_or(v.get("protocol")),
            description: str_or(v.get("description")),
            icon: str_or(v.get("icon")),
            brand: opt_object(v.get("brand"), SourceBrand::from_json),
            capabilities: string_list(v.get("capabilities")),
            auth: opt_object(v.get("auth"), SourceAuthInfo::from_json),
            decryptors: objects(v.get("decryptors"), DecryptorSpec::from_json),
            endpoints,
            extra: map_or(v.get("extra")),
            adult: json_marks_adult(v.get("adult")),
        }
    }
}

/// A decryption module declared by a source. Built-in modules have an id but
/// no URL; downloadable modules pin a URL and SHA-256.
#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct DecryptorSpec {
    pub id: String,
    pub version: String,
    pub os: String,
    pub arch: String,
    pub url: String,
    pub sha256: String,
    pub size: i64,
    /// Installed file name (e.g. `cenc_decrypt.dll`); derived from the URL when
    /// empty.
    pub file: String,
    pub algorithms: Vec<String>,
    pub abi: i64,
}

impl DecryptorSpec {
    pub fn downloadable(&self) -> bool {
        !self.url.is_empty() && !self.sha256.is_empty()
    }

    pub fn from_json(v: &Value) -> Self {
        Self {
            id: str_or(v.get("id")),
            version: str_or(v.get("version")),
            os: str_or(v.get("os")),
            arch: str_or(v.get("arch")),
            url: str_or(v.get("url")),
            sha256: str_or(v.get("sha256")).to_lowercase(),
            size: int_or(v.get("size"), 0),
            file: str_or(v.get("file")),
            algorithms: string_list(v.get("algorithms")),
            abi: int_or(v.get("abi"), 0),
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct SourceBrand {
    pub theme: Option<SourceTheme>,
}

impl SourceBrand {
    pub fn from_json(v: &Value) -> Self {
        Self {
            theme: opt_object(v.get("theme"), SourceTheme::from_json),
        }
    }
}

#[derive(Debug, Clone, PartialEq, serde::Serialize)]
pub struct SourceTheme {
    pub seed: String,
    pub mode: String,
}

impl Default for SourceTheme {
    fn default() -> Self {
        Self {
            seed: String::new(),
            mode: "auto".to_string(),
        }
    }
}

impl SourceTheme {
    pub fn from_json(v: &Value) -> Self {
        let mode = str_or(v.get("mode"));
        Self {
            seed: str_or(v.get("seed")),
            mode: if mode.is_empty() {
                "auto".to_string()
            } else {
                mode
            },
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct SourceAuthInfo {
    pub required: bool,
    pub methods: Vec<String>,
    /// Source-defined login UI. When present the shell renders these fields
    /// instead of assuming a QR/SMS flow.
    pub login: Option<SourceLoginFlow>,
    /// How the shell attaches a returned token. Defaults to
    /// `Authorization: Bearer <token>` when omitted.
    pub credential_header: String,
    pub credential_prefix: String,
}

impl SourceAuthInfo {
    pub fn from_json(v: &Value) -> Self {
        Self {
            required: bool_or(v.get("required"), false),
            methods: string_list(v.get("methods")),
            login: opt_object(v.get("login"), SourceLoginFlow::from_json),
            credential_header: str_or(v.get("credential_header")),
            credential_prefix: str_or(v.get("credential_prefix")),
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct SourceLoginFlow {
    pub title: String,
    pub description: String,
    pub method: String,
    pub submit_label: String,
    pub fields: Vec<SourceLoginField>,
    pub success_fields: Vec<String>,
}

impl SourceLoginFlow {
    pub fn is_custom(&self) -> bool {
        !self.fields.is_empty()
    }

    pub fn from_json(v: &Value) -> Self {
        Self {
            title: str_or(v.get("title")),
            description: str_or(v.get("description")),
            method: str_or(v.get("method")),
            submit_label: str_or(v.get("submit_label")),
            fields: objects(v.get("fields"), SourceLoginField::from_json),
            success_fields: string_list(v.get("success_fields")),
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct SourceLoginField {
    pub key: String,
    pub label: String,
    #[serde(rename = "type")]
    pub field_type: String,
    pub required: bool,
    pub placeholder: String,
}

impl SourceLoginField {
    pub fn from_json(v: &Value) -> Self {
        let field_type = str_or(v.get("type"));
        Self {
            key: str_or(v.get("key")),
            label: str_or(v.get("label")),
            field_type: if field_type.is_empty() {
                "text".to_string()
            } else {
                field_type
            },
            required: bool_or(v.get("required"), false),
            placeholder: str_or(v.get("placeholder")),
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct Item {
    pub id: String,
    pub title: String,
    pub cover: String,
    pub description: String,
    #[serde(rename = "type")]
    pub item_type: String,
    pub updated_at: String,
    pub episode_count: i64,
    pub badges: Vec<String>,
    /// Genre labels supplied by the source; shown in rank rows and detail.
    pub tags: Vec<String>,
    pub extra: JsonMap,
}

/// Field-by-field form of `Item` used by the one-pass deserializer. Every
/// field is lenient, so a malformed value degrades exactly like `*_or`.
#[derive(Default, serde::Deserialize)]
struct ItemWire {
    #[serde(default, deserialize_with = "lenient::string")]
    id: String,
    #[serde(default, deserialize_with = "lenient::string")]
    item_id: String,
    #[serde(default, deserialize_with = "lenient::string")]
    title: String,
    #[serde(default, deserialize_with = "lenient::string")]
    cover: String,
    #[serde(default, deserialize_with = "lenient::string")]
    description: String,
    #[serde(rename = "type", default, deserialize_with = "lenient::string")]
    item_type: String,
    #[serde(default, deserialize_with = "lenient::string")]
    updated_at: String,
    #[serde(default, deserialize_with = "lenient::int")]
    episode_count: i64,
    #[serde(default, deserialize_with = "lenient::string_list")]
    badges: Vec<String>,
    #[serde(default, deserialize_with = "lenient::string_list")]
    tags: Vec<String>,
    #[serde(default, deserialize_with = "lenient::object_map")]
    extra: JsonMap,
}

impl<'de> serde::Deserialize<'de> for Item {
    fn deserialize<D: serde::Deserializer<'de>>(d: D) -> Result<Self, D::Error> {
        d.deserialize_any(lenient::ItemVisitor)
    }
}

impl Item {
    /// Parse an item straight from JSON text, without a `Value` tree.
    pub fn parse(text: &str) -> serde_json::Result<Self> {
        serde_json::from_str(text)
    }

    fn from_wire(wire: ItemWire) -> Self {
        let mut id = wire.id;
        if id.is_empty() {
            id = wire.item_id;
        }
        let mut episode_count = wire.episode_count;
        if episode_count <= 0 {
            episode_count = int_or(wire.extra.get("episode_cnt"), 0);
        }
        Self {
            id,
            title: wire.title,
            cover: wire.cover,
            description: wire.description,
            item_type: wire.item_type,
            updated_at: wire.updated_at,
            episode_count,
            badges: wire.badges,
            tags: wire.tags,
            extra: wire.extra,
        }
    }

    pub fn from_json(v: &Value) -> Self {
        let mut id = str_or(v.get("id"));
        if id.is_empty() {
            id = str_or(v.get("item_id"));
        }
        let extra = v.get("extra").and_then(Value::as_object);
        let mut episode_count = int_or(v.get("episode_count"), 0);
        if episode_count <= 0 {
            episode_count = int_or(extra.and_then(|map| map.get("episode_cnt")), 0);
        }
        Self {
            id,
            title: str_or(v.get("title")),
            cover: str_or(v.get("cover")),
            description: str_or(v.get("description")),
            item_type: str_or(v.get("type")),
            updated_at: str_or(v.get("updated_at")),
            episode_count,
            badges: string_list(v.get("badges")),
            tags: string_list(v.get("tags")),
            extra: extra.cloned().unwrap_or_default(),
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct ItemPage {
    pub items: Vec<Item>,
    pub next: String,
    pub total: i64,
}

#[derive(Default, serde::Deserialize)]
struct ItemPageWire {
    #[serde(default, deserialize_with = "lenient::items")]
    items: Vec<Item>,
    #[serde(default, deserialize_with = "lenient::string")]
    next: String,
    #[serde(default, deserialize_with = "lenient::int")]
    total: i64,
}

impl<'de> serde::Deserialize<'de> for ItemPage {
    fn deserialize<D: serde::Deserializer<'de>>(d: D) -> Result<Self, D::Error> {
        d.deserialize_any(lenient::ItemPageVisitor)
    }
}

impl ItemPage {
    pub fn has_more(&self) -> bool {
        !self.next.is_empty()
    }

    /// Parse a page straight from JSON text, without a `Value` tree. This is
    /// the fastest path for the gateway's feed/search/rank responses.
    pub fn parse(text: &str) -> serde_json::Result<Self> {
        serde_json::from_str(text)
    }

    pub fn from_json(v: &Value) -> Self {
        Self {
            items: objects(v.get("items"), Item::from_json),
            next: str_or(v.get("next")),
            total: int_or(v.get("total"), 0),
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct Episode {
    pub id: String,
    pub index: i64,
    pub title: String,
    pub duration_sec: i64,
    pub extra: JsonMap,
}

impl Episode {
    pub fn from_json(v: &Value) -> Self {
        Self {
            id: str_or(v.get("id")),
            index: int_or(v.get("index"), 0),
            title: str_or(v.get("title")),
            duration_sec: int_or(v.get("duration_sec"), 0),
            extra: map_or(v.get("extra")),
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct EpisodePage {
    pub episodes: Vec<Episode>,
    pub next: String,
}

impl EpisodePage {
    pub fn has_more(&self) -> bool {
        !self.next.is_empty()
    }

    pub fn from_json(v: &Value) -> Self {
        Self {
            episodes: objects(v.get("episodes"), Episode::from_json),
            next: str_or(v.get("next")),
        }
    }
}

#[derive(Debug, Clone, PartialEq, serde::Serialize)]
pub struct PlayRequest {
    pub item_id: String,
    pub episode_id: String,
    pub quality: String,
    pub max_height: i64,
    pub prewarm: bool,
    /// Ask the source for a machine-friendly copy (bytevc2 -> H.264) when the
    /// player has no decoder for the original codec.
    pub transcode: bool,
    /// Plan prefetches only need the URL and key. Warming downloads the video
    /// and starts an index/transcode job, so a card the viewer never opens
    /// would still cost CPU and memory.
    pub skip_warm: bool,
    /// Feed previews never open the episode list or use next/previous; skipping
    /// it saves the gateway a video_detail call per card.
    pub preview: bool,
    /// Optional content type hint from a list/detail item so V2 play can skip
    /// a duplicate video_detail request.
    pub content_type: String,
}

impl PlayRequest {
    pub fn new(item_id: impl Into<String>, episode_id: impl Into<String>) -> Self {
        Self {
            item_id: item_id.into(),
            episode_id: episode_id.into(),
            quality: "auto".to_string(),
            max_height: 0,
            prewarm: false,
            transcode: false,
            skip_warm: false,
            preview: false,
            content_type: String::new(),
        }
    }

    pub fn to_json(&self) -> Value {
        let mut map = JsonMap::new();
        map.insert("item_id".into(), Value::String(self.item_id.clone()));
        map.insert("episode_id".into(), Value::String(self.episode_id.clone()));
        map.insert("quality".into(), Value::String(self.quality.clone()));
        if self.max_height > 0 {
            map.insert(
                "prefer".into(),
                serde_json::json!({ "max_height": self.max_height }),
            );
        }
        if !self.content_type.is_empty() {
            map.insert(
                "content_type".into(),
                Value::String(self.content_type.clone()),
            );
        }
        for (on, key) in [
            (self.prewarm, "prewarm"),
            (self.transcode, "transcode"),
            (self.skip_warm, "skip_warm"),
            (self.preview, "preview"),
        ] {
            if on {
                map.insert(key.into(), Value::Bool(true));
            }
        }
        Value::Object(map)
    }
}

impl Default for PlayRequest {
    fn default() -> Self {
        Self::new(String::new(), String::new())
    }
}

/// Validated V2 media URL. Only host-configured exact origins can mint one.
#[derive(Clone)]
pub struct DirectMediaUrl {
    url: url::Url,
    expires_at: u64,
}

impl DirectMediaUrl {
    pub fn authorize(
        url: url::Url,
        allowed: &std::collections::HashSet<url::Origin>,
        expires_at: u64,
    ) -> Option<Self> {
        Self::authorize_with(url, expires_at, |candidate| {
            allowed.contains(&candidate.origin())
        })
    }

    /// Builds a direct URL after the caller's origin/suffix policy accepted it.
    /// The remaining HTTPS/public/freshness checks stay host-owned and cannot be
    /// skipped by a caller.
    pub fn authorize_with(
        url: url::Url,
        expires_at: u64,
        allowed: impl FnOnce(&url::Url) -> bool,
    ) -> Option<Self> {
        let url::Host::Domain(host) = url.host()? else {
            return None;
        };
        if url.scheme() != "https"
            || !url.username().is_empty()
            || url.password().is_some()
            || url.fragment().is_some()
            || !host.contains('.')
            || host.ends_with('.')
            || host == "localhost"
            || host.ends_with(".localhost")
            || !allowed(&url)
            || expires_at > 253_402_300_799
            || !Self::fresh_at(expires_at, 0)
        {
            return None;
        }
        Some(Self { url, expires_at })
    }

    pub fn url(&self) -> &url::Url {
        &self.url
    }

    pub fn expires_at(&self) -> u64 {
        self.expires_at
    }

    pub fn is_fresh(&self, margin_secs: u64) -> bool {
        Self::fresh_at(self.expires_at, margin_secs)
    }

    fn fresh_at(expires_at: u64, margin_secs: u64) -> bool {
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .is_ok_and(|now| expires_at > now.as_secs().saturating_add(margin_secs))
    }
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct MediaPlan {
    pub item_id: String,
    pub episode_id: String,
    pub streams: Vec<Stream>,
    pub decryption: DecryptionSpec,
    pub expires_at: String,
    pub next_episode_id: String,
    pub downgraded: bool,
    /// The source's own duration for this episode. A growing remux stream can
    /// report no duration through the player even though it plays.
    pub duration_ms: i64,
    pub extra: JsonMap,
}

impl MediaPlan {
    pub fn duration(&self) -> Duration {
        Duration::from_millis(self.duration_ms.max(0) as u64)
    }

    pub fn best_stream(&self) -> Option<&Stream> {
        self.streams.first()
    }

    pub fn thumbs(&self) -> Option<ThumbStrip> {
        // `if (raw is! Map) return null;` — non-objects never become a strip.
        match self.extra.get("thumbs") {
            Some(value @ Value::Object(_)) => {
                let strip = ThumbStrip::from_json(value);
                strip.valid().then_some(strip)
            }
            _ => None,
        }
    }

    /// The preview sprite address on its own. Sources only send this; the
    /// client downloads, decodes and slices the sheet itself.
    pub fn sprite_url(&self) -> Option<String> {
        let url = str_or(map_or(self.extra.get("thumbs")).get("url"));
        (!url.is_empty()).then_some(url)
    }

    pub fn from_json(v: &Value) -> Self {
        Self {
            item_id: str_or(v.get("item_id")),
            episode_id: str_or(v.get("episode_id")),
            streams: objects(v.get("streams"), Stream::from_json),
            decryption: opt_object(v.get("decryption"), DecryptionSpec::from_json)
                .unwrap_or_default(),
            expires_at: str_or(v.get("expires_at")),
            next_episode_id: str_or(v.get("next_episode_id")),
            downgraded: bool_or(v.get("downgraded"), false),
            duration_ms: int_or(v.get("duration_ms"), 0),
            extra: map_or(v.get("extra")),
        }
    }
}

/// Progress-bar preview sprite. A source may publish one sheet (`url`) or
/// multiple sheets (`urls`, each cut into cols x rows tiles); `count` is the
/// total number of thumbnails across all sheets.
#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct ThumbStrip {
    pub url: String,
    #[serde(default)]
    pub urls: Vec<String>,
    pub cols: i64,
    pub rows: i64,
    pub count: i64,
    pub tile_width: i64,
    pub tile_height: i64,
    pub interval_sec: f64,
}

impl ThumbStrip {
    pub fn valid(&self) -> bool {
        (!self.url.is_empty() || !self.urls.is_empty())
            && self.cols > 0
            && self.cols <= 64
            && self.rows > 0
            && self.rows <= 64
            && self.count > 0
            && self.tile_width > 0
            && self.tile_width <= 4096
            && self.tile_height > 0
            && self.tile_height <= 4096
    }

    pub fn sheet_urls(&self) -> Vec<String> {
        if !self.urls.is_empty() {
            return self.urls.clone();
        }
        if self.url.is_empty() {
            Vec::new()
        } else {
            vec![self.url.clone()]
        }
    }

    pub fn from_json(v: &Value) -> Self {
        let mut urls: Vec<String> = string_list(v.get("urls"))
            .into_iter()
            .map(|url| url.trim().to_string())
            .filter(|url| !url.is_empty())
            .collect();
        let mut url = str_or(v.get("url"));
        if url.trim().is_empty() {
            url = urls.first().cloned().unwrap_or_default();
        } else {
            url = url.trim().to_string();
        }
        if urls.is_empty() && !url.is_empty() {
            urls.push(url.clone());
        }
        if url.is_empty() {
            url = urls.first().cloned().unwrap_or_default();
        }
        let cols = int_or(v.get("cols"), 0);
        let rows = int_or(v.get("rows"), 0);
        let per_sheet = cols.max(0).saturating_mul(rows.max(0));
        let sheet_total = per_sheet.saturating_mul(urls.len().max(1) as i64);
        let raw_count = int_or(v.get("count"), 0);
        let count = if raw_count > 0 && sheet_total > 0 {
            raw_count.min(sheet_total)
        } else if sheet_total > 0 {
            sheet_total
        } else {
            raw_count.max(0)
        };
        Self {
            url,
            urls,
            cols,
            rows,
            count,
            tile_width: int_or(v.get("tile_width"), 0),
            tile_height: int_or(v.get("tile_height"), 0),
            interval_sec: double_or(v.get("interval_sec"), double_or(v.get("interval"), 1.0)),
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct Stream {
    pub id: String,
    pub quality: String,
    pub height: i64,
    pub width: i64,
    pub bandwidth: i64,
    pub codec: String,
    pub container: String,
    pub url: String,
    pub mime_type: String,
    /// Per-stream protection. Falls back to the plan-level spec when absent.
    pub decryption: Option<DecryptionSpec>,
    pub extra: JsonMap,
}

impl Stream {
    pub fn from_json(v: &Value) -> Self {
        Self {
            id: str_or(v.get("id")),
            quality: str_or(v.get("quality")),
            height: int_or(v.get("height"), 0),
            width: int_or(v.get("width"), 0),
            bandwidth: int_or(v.get("bandwidth"), 0),
            codec: str_or(v.get("codec")),
            container: str_or(v.get("container")),
            url: str_or(v.get("url")),
            mime_type: str_or(v.get("mime_type")),
            decryption: opt_object(v.get("decryption"), DecryptionSpec::from_json),
            extra: map_or(v.get("extra")),
        }
    }
}

#[derive(Debug, Clone, PartialEq, serde::Serialize)]
pub struct DecryptionSpec {
    pub required: bool,
    pub algorithm: String,
    pub location: String,
    pub handler: String,
    /// Content key for client-side decryption, hex encoded.
    pub key_hex: String,
    pub iv_size: i64,
    pub params: BTreeMap<String, String>,
}

impl Default for DecryptionSpec {
    fn default() -> Self {
        Self {
            required: false,
            algorithm: "none".to_string(),
            location: "server".to_string(),
            handler: String::new(),
            key_hex: String::new(),
            iv_size: 0,
            params: BTreeMap::new(),
        }
    }
}

impl DecryptionSpec {
    pub fn from_json(v: &Value) -> Self {
        let algorithm = str_or(v.get("algorithm"));
        let location = str_or(v.get("location"));
        Self {
            required: bool_or(v.get("required"), false),
            algorithm: if algorithm.is_empty() {
                "none".to_string()
            } else {
                algorithm
            },
            location: if location.is_empty() {
                "server".to_string()
            } else {
                location
            },
            handler: str_or(v.get("handler")),
            key_hex: str_or(v.get("key_hex")),
            iv_size: int_or(v.get("iv_size"), 0),
            params: string_map(v.get("params")),
        }
    }
}

#[derive(Debug, Clone, PartialEq, serde::Serialize)]
pub struct UIManifest {
    pub navigation: Vec<NavGroup>,
    /// Home in-page tabs shipped with the config, so the shell never needs a
    /// built-in default or a second request before drawing the first screen.
    pub home_tabs: Vec<HomeTab>,
    pub default_page: String,
    pub theme: Option<SourceTheme>,
    /// Copy supplied by the source (e.g. the feed's full-play button).
    pub labels: BTreeMap<String, String>,
    /// Whether the new-items page shows its audience row (全部/男频/女频).
    pub new_gender_tabs: bool,
    /// Declarative display hints (cover aspect, preview, badge colors...).
    pub display: UiDisplay,
}

impl Default for UIManifest {
    fn default() -> Self {
        Self {
            navigation: Vec::new(),
            home_tabs: Vec::new(),
            default_page: String::new(),
            theme: None,
            labels: BTreeMap::new(),
            new_gender_tabs: true,
            display: UiDisplay::default(),
        }
    }
}

impl UIManifest {
    pub fn from_json(v: &Value) -> Self {
        Self {
            navigation: objects(v.get("navigation"), NavGroup::from_json),
            home_tabs: objects(v.get("home_tabs"), HomeTab::from_json),
            default_page: str_or(v.get("default_page")),
            theme: opt_object(v.get("theme"), SourceTheme::from_json),
            labels: string_map(v.get("labels")),
            new_gender_tabs: match v.get("new_gender_tabs") {
                Some(value) => bool_or(Some(value), true),
                None => true,
            },
            display: opt_object(v.get("display"), UiDisplay::from_json).unwrap_or_default(),
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct UiDisplay {
    pub cover_aspect: String,
    pub paging: String,
    pub hover_preview: bool,
    pub preview_muted: bool,
    pub show_badges: bool,
    pub show_duration: bool,
    pub badge_styles: BTreeMap<String, BadgeStyle>,
}

impl UiDisplay {
    pub fn from_json(v: &Value) -> Self {
        let mut badge_styles = BTreeMap::new();
        if let Some(map) = v.get("badge_styles").and_then(Value::as_object) {
            for (name, style) in map {
                let bg = style
                    .get("bg")
                    .and_then(Value::as_str)
                    .unwrap_or("")
                    .trim()
                    .to_string();
                let fg = style
                    .get("fg")
                    .and_then(Value::as_str)
                    .unwrap_or("#ffffff")
                    .trim()
                    .to_string();
                if !bg.is_empty() {
                    badge_styles.insert(name.clone(), BadgeStyle { bg, fg });
                }
            }
        }
        Self {
            cover_aspect: str_or(v.get("cover_aspect")).to_ascii_lowercase(),
            paging: {
                let value = str_or(v.get("paging"));
                if value.trim().is_empty() {
                    str_or(v.get("pagination"))
                } else {
                    value
                }
            }
            .trim()
            .to_ascii_lowercase(),
            hover_preview: bool_or(v.get("hover_preview"), false),
            preview_muted: bool_or(v.get("preview_muted"), false),
            show_badges: bool_or(v.get("show_badges"), true),
            show_duration: bool_or(v.get("show_duration"), false),
            badge_styles,
        }
    }

    pub fn landscape(&self) -> bool {
        self.cover_aspect == "landscape" || self.cover_aspect == "horizontal" || self.cover_aspect == "16:9"
    }

    pub fn pages_by_default(&self) -> bool {
        self.paging != "load_more" && self.paging != "lazy"
    }
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct BadgeStyle {
    pub bg: String,
    pub fg: String,
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct NavGroup {
    pub title: String,
    pub icon: String,
    pub items: Vec<NavItem>,
}

impl NavGroup {
    pub fn from_json(v: &Value) -> Self {
        Self {
            title: str_or(v.get("title")),
            icon: str_or(v.get("icon")),
            items: objects(v.get("items"), NavItem::from_json),
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct NavItem {
    pub title: String,
    pub icon: String,
    pub page: String,
    pub params: BTreeMap<String, String>,
    pub actions: Vec<NavAction>,
}

impl NavItem {
    pub fn from_json(v: &Value) -> Self {
        Self {
            title: str_or(v.get("title")),
            icon: str_or(v.get("icon")),
            page: str_or(v.get("page")),
            params: string_map(v.get("params")),
            actions: objects(v.get("actions"), NavAction::from_json),
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct NavAction {
    pub id: String,
    pub title: String,
    pub icon: String,
    #[serde(rename = "type")]
    pub action_type: String,
    pub method: String,
}

impl NavAction {
    pub fn from_json(v: &Value) -> Self {
        Self {
            id: str_or(v.get("id")),
            title: str_or(v.get("title")),
            icon: str_or(v.get("icon")),
            action_type: str_or(v.get("type")),
            method: str_or(v.get("method")),
        }
    }
}

/// One entry of the home page's in-page navigation, supplied by the source.
#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct HomeTab {
    pub key: String,
    pub title: String,
    pub channel: String,
    /// The account must be signed in for this tab; supplied by the source.
    pub requires_auth: bool,
    /// Category tag used to extend a short tab when its feed runs out.
    pub category_tag: String,
}

impl HomeTab {
    pub fn from_json(v: &Value) -> Self {
        Self {
            key: str_or(v.get("key")),
            title: str_or(v.get("title")),
            channel: str_or(v.get("channel")),
            requires_auth: bool_or(v.get("requires_auth"), false),
            category_tag: str_or(v.get("category_tag")),
        }
    }
}

/// Counts and season metadata that a feed row does not carry.
#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct ItemStats {
    pub episode_count: i64,
    pub episode_index: i64,
    pub play_count: i64,
    pub like_count: i64,
    pub comment_count: i64,
    pub follow_count: i64,
    pub favorite_count: i64,
    pub season_index: i64,
    pub multi_season: bool,
    pub status: i64,
    pub duration_sec: i64,
    pub categories: Vec<String>,
    pub liked: bool,
}

impl ItemStats {
    /// Returns `None` for a non-object or an object carrying `error`.
    pub fn from_json(raw: Option<&Value>) -> Option<Self> {
        let Some(value @ Value::Object(map)) = raw else {
            return None;
        };
        if map.contains_key("error") {
            return None;
        }
        Some(Self {
            episode_count: int_or(value.get("episode_cnt"), 0),
            episode_index: int_or(value.get("episode_index"), 0),
            play_count: int_or(value.get("play_count"), 0),
            like_count: int_or(value.get("like_count"), 0),
            comment_count: int_or(value.get("comment_count"), 0),
            follow_count: int_or(value.get("follow_count"), 0),
            favorite_count: int_or(value.get("favorite_count"), 0),
            season_index: int_or(value.get("season_index"), 0),
            multi_season: bool_or(value.get("multi_season"), false),
            status: int_or(value.get("status"), 0),
            duration_sec: int_or(value.get("duration_sec"), 0),
            categories: string_list(value.get("categories")),
            liked: bool_or(value.get("liked"), false),
        })
    }
}

/// 上新日历: selectable dates plus the dramas scheduled for one day.
#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct CalendarResult {
    pub dates: Vec<String>,
    pub current_date: String,
    pub default_date: String,
    pub target_date: String,
    pub items: Vec<Item>,
    pub next: String,
}

impl CalendarResult {
    pub fn from_json(v: &Value) -> Self {
        Self {
            dates: string_list(v.get("dates")),
            current_date: str_or(v.get("current_date")),
            default_date: str_or(v.get("default_date")),
            target_date: str_or(v.get("target_date")),
            items: objects(v.get("items"), Item::from_json),
            next: str_or(v.get("next")),
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct SuggestResult {
    pub words: Vec<String>,
    pub items: Vec<Item>,
}

impl SuggestResult {
    pub fn from_json(v: &Value) -> Self {
        Self {
            words: string_list(v.get("words")),
            items: objects(v.get("items"), Item::from_json),
        }
    }
}

#[derive(Debug, Clone, PartialEq, serde::Serialize)]
pub struct DanmakuLine {
    pub id: String,
    pub time: f64,
    pub text: String,
    pub color: String,
    pub mode: String,
    pub like_count: i64,
    pub liked: bool,
    pub user_name: String,
}

impl Default for DanmakuLine {
    fn default() -> Self {
        Self {
            id: String::new(),
            time: 0.0,
            text: String::new(),
            color: "#FFFFFF".to_string(),
            mode: "scroll".to_string(),
            like_count: 0,
            liked: false,
            user_name: String::new(),
        }
    }
}

impl DanmakuLine {
    pub fn copy_with(&self, liked: Option<bool>, like_count: Option<i64>) -> Self {
        let mut next = self.clone();
        if let Some(value) = liked {
            next.liked = value;
        }
        if let Some(value) = like_count {
            next.like_count = value;
        }
        next
    }

    pub fn from_json(v: &Value) -> Self {
        let color = str_or(v.get("color"));
        let mode = str_or(v.get("mode"));
        Self {
            id: str_or(v.get("id")),
            time: double_or(v.get("t"), 0.0),
            text: str_or(v.get("text")),
            color: if color.is_empty() {
                "#FFFFFF".to_string()
            } else {
                color
            },
            mode: if mode.is_empty() {
                "scroll".to_string()
            } else {
                mode
            },
            like_count: int_or(v.get("like_count"), 0),
            liked: bool_or(v.get("liked"), false),
            user_name: str_or(v.get("user_name")),
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct FilterOption {
    pub id: String,
    pub label: String,
    /// For a dependent row, the id of the option it belongs to (e.g. the rank
    /// outer category).
    pub parent: String,
}

impl FilterOption {
    pub fn from_json(v: &Value) -> Self {
        Self {
            id: str_or(v.get("id")),
            label: str_or(v.get("label")),
            parent: str_or(v.get("parent")),
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct FilterGroup {
    pub key: String,
    pub title: String,
    pub multi: bool,
    /// Key of the group this row narrows; options are filtered by the selected
    /// parent option id.
    pub depends_on: String,
    pub options: Vec<FilterOption>,
}

impl FilterGroup {
    pub fn from_json(v: &Value) -> Self {
        Self {
            key: str_or(v.get("key")),
            title: str_or(v.get("title")),
            multi: bool_or(v.get("multi"), false),
            depends_on: str_or(v.get("depends_on")),
            options: objects(v.get("options"), FilterOption::from_json),
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct RankMeta {
    pub groups: Vec<FilterGroup>,
    pub defaults: BTreeMap<String, String>,
}

impl RankMeta {
    pub fn from_json(v: &Value) -> Self {
        Self {
            groups: objects(v.get("groups"), FilterGroup::from_json),
            defaults: string_map(v.get("defaults")),
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct CommentImage {
    pub url: String,
    pub thumb_url: String,
    pub width: i64,
    pub height: i64,
}

impl CommentImage {
    pub fn from_json(v: &Value) -> Self {
        Self {
            url: str_or(v.get("url")),
            thumb_url: str_or(v.get("thumb_url")),
            width: int_or(v.get("width"), 0),
            height: int_or(v.get("height"), 0),
        }
    }

    pub fn display_url(&self) -> &str {
        if self.thumb_url.is_empty() {
            &self.url
        } else {
            &self.thumb_url
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct Comment {
    pub id: String,
    pub text: String,
    pub user_name: String,
    pub avatar: String,
    pub created_at: i64,
    pub like_count: i64,
    pub reply_count: i64,
    pub liked: bool,
    pub is_mine: bool,
    pub score: String,
    pub reply_to: String,
    pub is_reply: bool,
    pub images: Vec<CommentImage>,
}

impl Comment {
    pub fn copy_with(&self, liked: Option<bool>, like_count: Option<i64>) -> Self {
        let mut next = self.clone();
        if let Some(value) = liked {
            next.liked = value;
        }
        if let Some(value) = like_count {
            next.like_count = value;
        }
        next
    }

    pub fn from_json(v: &Value) -> Self {
        Self {
            id: str_or(v.get("id")),
            text: str_or(v.get("text")),
            user_name: str_or(v.get("user_name")),
            avatar: str_or(v.get("avatar")),
            created_at: int_or(v.get("created_at"), 0),
            like_count: int_or(v.get("like_count"), 0),
            reply_count: int_or(v.get("reply_count"), 0),
            liked: bool_or(v.get("liked"), false),
            is_mine: bool_or(v.get("is_mine"), false),
            score: str_or(v.get("score")),
            reply_to: str_or(v.get("reply_to")),
            is_reply: bool_or(v.get("is_reply"), false),
            images: v
                .get("images")
                .and_then(Value::as_array)
                .map(|rows| rows.iter().map(CommentImage::from_json).collect())
                .unwrap_or_default(),
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct CommentPage {
    pub items: Vec<Comment>,
    pub total: i64,
    pub next: String,
    pub has_more: bool,
    pub source: String,
    pub score: String,
    pub score_count: i64,
}

impl CommentPage {
    pub fn from_json(v: &Value) -> Self {
        Self {
            items: objects(v.get("items"), Comment::from_json),
            total: int_or(v.get("total"), 0),
            next: str_or(v.get("next")),
            has_more: bool_or(v.get("has_more"), false),
            source: str_or(v.get("source")),
            score: str_or(v.get("score")),
            score_count: int_or(v.get("score_count"), 0),
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct DanmakuPage {
    pub items: Vec<DanmakuLine>,
    pub next: String,
    pub has_more: bool,
    pub source: String,
    pub notice: String,
}

impl DanmakuPage {
    pub fn from_json(v: &Value) -> Self {
        Self {
            items: objects(v.get("items"), DanmakuLine::from_json),
            next: str_or(v.get("next")),
            has_more: bool_or(v.get("has_more"), false),
            source: str_or(v.get("source")),
            notice: str_or(v.get("notice")),
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct LoginQr {
    pub token: String,
    pub image: String,
    pub expire_at: i64,
    pub copywriting: String,
}

impl LoginQr {
    pub fn from_json(v: &Value) -> Self {
        Self {
            token: str_or(v.get("token")),
            image: str_or(v.get("image")),
            expire_at: int_or(v.get("expire_at"), 0),
            copywriting: str_or(v.get("copywriting")),
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct AccountUser {
    pub logged_in: bool,
    pub user_id: String,
    pub user_name: String,
    pub avatar: String,
}

impl AccountUser {
    pub fn from_json(v: &Value) -> Self {
        Self {
            logged_in: bool_or(v.get("logged_in"), false),
            user_id: str_or(v.get("user_id")),
            user_name: str_or(v.get("user_name")),
            avatar: str_or(v.get("avatar")),
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct LoginStatus {
    pub status: String,
    pub description: String,
    pub logged_in: bool,
    pub user: Option<AccountUser>,
}

/// A browser-hosted SMS login session. The gateway keeps the upstream cookie;
/// the client only opens `login_url` and polls `session_id`.
#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct SmsLoginSession {
    pub session_id: String,
    pub login_url: String,
    pub status: String,
    pub expire_at: i64,
    pub return_url: String,
    pub retry_time: i64,
    pub browser_required: bool,
}

impl SmsLoginSession {
    pub fn from_json(v: &Value) -> Self {
        Self {
            session_id: str_or(v.get("session_id")),
            login_url: str_or(v.get("login_url")),
            status: str_or(v.get("status")),
            expire_at: int_or(v.get("expire_at"), 0),
            return_url: str_or(v.get("return_url")),
            retry_time: int_or(v.get("retry_time"), 0),
            browser_required: bool_or(v.get("browser_required"), false),
        }
    }
}

impl LoginStatus {
    pub fn confirmed(&self) -> bool {
        self.status == "confirmed"
    }

    pub fn from_json(v: &Value) -> Self {
        Self {
            status: str_or(v.get("status")),
            description: str_or(v.get("description")),
            logged_in: bool_or(v.get("logged_in"), false),
            user: opt_object(v.get("user"), AccountUser::from_json),
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct ApiEnvelope {
    pub code: i64,
    pub message: String,
    pub data: Option<Value>,
    pub trace_id: String,
}

impl ApiEnvelope {
    pub fn ok(&self) -> bool {
        self.code == 0
    }

    pub fn from_json(v: &Value) -> Self {
        Self {
            data: v.get("data").cloned(),
            ..Self::from_json_meta(v)
        }
    }

    /// Header fields only. Hot response paths move `data` out of the body
    /// themselves, so cloning it here would copy the whole payload.
    pub fn from_json_meta(v: &Value) -> Self {
        Self {
            code: int_or(v.get("code"), 0),
            message: str_or(v.get("message")),
            data: None,
            trace_id: str_or(v.get("trace_id")),
        }
    }
}

/// Protocol error codes from PRD §9.4.
pub mod error_code {
    pub const OK: i64 = 0;
    pub const BAD_REQUEST: i64 = 40001;
    pub const UNAUTHORIZED: i64 = 40100;
    pub const FORBIDDEN: i64 = 40300;
    pub const NOT_FOUND: i64 = 40400;
    pub const DECRYPTOR_MISSING: i64 = 40410;
    pub const RATE_LIMITED: i64 = 42900;
    pub const UPSTREAM_FAILED: i64 = 50010;
    pub const TRANSCODE_FAILED: i64 = 50020;
    pub const UNSUPPORTED: i64 = 50100;
}

/// A `SpException` from the original client.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SpError {
    pub code: i64,
    pub message: String,
    pub trace_id: String,
}

impl SpError {
    pub fn new(code: i64, message: impl Into<String>, trace_id: impl Into<String>) -> Self {
        Self {
            code,
            message: message.into(),
            trace_id: trace_id.into(),
        }
    }
}

impl std::fmt::Display for SpError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        if self.trace_id.is_empty() {
            write!(f, "SpException({}): {}", self.code, self.message)
        } else {
            write!(
                f,
                "SpException({}): {} [{}]",
                self.code, self.message, self.trace_id
            )
        }
    }
}

impl std::error::Error for SpError {}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn helpers_mirror_the_dart_ones() {
        assert_eq!(str_or(Some(&json!(12))), "");
        assert_eq!(str_or(Some(&json!("x"))), "x");
        assert_eq!(int_or(Some(&json!("12")), 0), 12);
        assert_eq!(int_or(Some(&json!(3.9)), 0), 3);
        assert_eq!(int_or(Some(&json!("nope")), 7), 7);
        assert_eq!(double_or(Some(&json!("2.5")), 0.0), 2.5);
        assert!(bool_or(Some(&json!("1")), false));
        assert!(bool_or(Some(&json!(2)), false));
        assert!(!bool_or(Some(&json!("yes")), false));
        assert!(map_or(Some(&json!([]))).is_empty());
        assert_eq!(
            string_list(Some(&json!(["a", 1, "", null, true]))),
            ["a", "1", "true"]
        );
    }

    #[test]
    fn item_falls_back_to_item_id_and_extra_count() {
        let item = Item::from_json(&json!({
            "item_id": "42",
            "title": "t",
            "extra": {"episode_cnt": "9"}
        }));
        assert_eq!(item.id, "42");
        assert_eq!(item.episode_count, 9);
        assert_eq!(item.item_type, "");
    }

    #[test]
    fn item_prefers_explicit_id_and_count() {
        let item = Item::from_json(&json!({
            "id": "7",
            "item_id": "42",
            "episode_count": 3,
            "extra": {"episode_cnt": 9}
        }));
        assert_eq!(item.id, "7");
        assert_eq!(item.episode_count, 3);
    }

    #[test]
    fn comment_parses_images_and_thumb_fallback() {
        let page = CommentPage::from_json(&json!({
            "items": [{
                "id": "c1", "text": "", "user_name": "u",
                "images": [
                    {"url": "https://x/a.heic", "thumb_url": "https://x/a-t.heic", "width": 410, "height": 410},
                    {"url": "https://x/b.heic", "width": 1}
                ]
            }]
        }));
        let comment = &page.items[0];
        assert_eq!(comment.images.len(), 2);
        assert_eq!(comment.images[0].display_url(), "https://x/a-t.heic");
        assert_eq!(comment.images[1].display_url(), "https://x/b.heic");
        assert_eq!(comment.images[0].width, 410);
        let serialized = serde_json::to_value(comment).unwrap();
        assert_eq!(serialized["images"][0]["thumb_url"], "https://x/a-t.heic");
    }

    #[test]
    fn manifest_drops_empty_endpoints() {
        let manifest = SourceManifest::from_json(&json!({
            "id": "hg",
            "name": "红果",
            "capabilities": ["feed", "search"],
            "endpoints": {"feed": "/v1/hg/feed", "empty": "", "n": 3},
            "brand": {"theme": {"seed": "#ff0000"}},
            "auth": {"required": true, "credential_header": "X-Token"}
        }));
        assert!(manifest.supports("feed"));
        assert!(!manifest.supports("rank"));
        assert_eq!(
            manifest.endpoints.get("feed").map(String::as_str),
            Some("/v1/hg/feed")
        );
        assert!(!manifest.endpoints.contains_key("empty"));
        assert_eq!(manifest.endpoints.get("n").map(String::as_str), Some("3"));
        assert_eq!(manifest.brand.unwrap().theme.unwrap().mode, "auto");
        assert_eq!(manifest.auth.unwrap().credential_header, "X-Token");
        assert!(!manifest.adult);
    }

    #[test]
    fn manifest_adult_requires_boolean_true() {
        assert!(SourceManifest::from_json(&json!({"id": "x", "adult": true})).adult);
        assert!(!SourceManifest::from_json(&json!({"id": "x"})).adult);
        assert!(!SourceManifest::from_json(&json!({"id": "x", "adult": false})).adult);
        assert!(!SourceManifest::from_json(&json!({"id": "x", "adult": "true"})).adult);
        assert!(!SourceManifest::from_json(&json!({"id": "x", "name": "ThisAv"})).adult);
    }

    #[test]
    fn plan_thumbs_and_sprite() {
        let plan = MediaPlan::from_json(&json!({
            "streams": [{"quality": "1080p", "height": 1080, "url": "https://x"}],
            "decryption": {"algorithm": "cenc-aes-ctr", "key_hex": "00", "location": ""},
            "duration_ms": 61000,
            "extra": {"thumbs": {"url": "/v1/hg/thumbs.jpg", "cols": 10, "rows": 10,
                                  "tile_width": 160, "tile_height": 90, "interval": 2}}
        }));
        assert_eq!(plan.best_stream().unwrap().height, 1080);
        assert_eq!(plan.decryption.location, "server");
        assert_eq!(plan.duration(), Duration::from_secs(61));
        let strip = plan.thumbs().unwrap();
        assert_eq!(strip.interval_sec, 2.0);
        assert_eq!(plan.sprite_url().as_deref(), Some("/v1/hg/thumbs.jpg"));
    }

    #[test]
    fn invalid_thumbs_are_dropped() {
        let plan = MediaPlan::from_json(&json!({"extra": {"thumbs": {"url": "/x"}}}));
        assert!(plan.thumbs().is_none());
        assert_eq!(plan.sprite_url().as_deref(), Some("/x"));
    }

    #[test]
    fn stats_error_means_none() {
        assert!(ItemStats::from_json(Some(&json!({"error": "nope"}))).is_none());
        assert!(ItemStats::from_json(Some(&json!("nope"))).is_none());
        let stats = ItemStats::from_json(Some(&json!({"episode_cnt": "5", "liked": 1}))).unwrap();
        assert_eq!(stats.episode_count, 5);
        assert!(stats.liked);
    }

    #[test]
    fn play_request_omits_false_flags() {
        let request = PlayRequest {
            max_height: 720,
            prewarm: true,
            ..PlayRequest::new("i", "e")
        };
        assert_eq!(
            request.to_json(),
            json!({
                "item_id": "i",
                "episode_id": "e",
                "quality": "auto",
                "prefer": {"max_height": 720},
                "prewarm": true
            })
        );
    }

    #[test]
    fn ui_manifest_keeps_new_gender_tabs_true_by_default() {
        assert!(UIManifest::from_json(&json!({})).new_gender_tabs);
        assert!(!UIManifest::from_json(&json!({"new_gender_tabs": false})).new_gender_tabs);
        assert!(!UIManifest::from_json(&json!({"new_gender_tabs": "0"})).new_gender_tabs);
    }

    #[test]
    fn direct_parse_matches_value_parse() {
        let payload = json!({
            "items": [
                {"id": "7", "item_id": "42", "title": "t", "episode_count": "3",
                 "badges": ["a", 1, "", null, true], "tags": [{"a": 1.0}, [2]],
                 "extra": {"episode_cnt": 9, "rating": "8.9"}},
                {"item_id": "42", "extra": {"episode_cnt": "9"}},
                "not-an-object",
                null,
                3
            ],
            "next": 5,
            "total": "12"
        });
        let direct = ItemPage::parse(&payload.to_string()).unwrap();
        assert_eq!(direct, ItemPage::from_json(&payload));
        assert_eq!(direct.items.len(), 5);
        assert_eq!(direct.items[0].episode_count, 3);
        assert_eq!(direct.items[0].tags, ["{\"a\":1.0}", "[2]"]);
        assert_eq!(direct.items[1].id, "42");
        assert_eq!(direct.items[1].episode_count, 9);
        assert_eq!(direct.items[2], Item::default());
        assert_eq!(direct.next, "");
        assert_eq!(direct.total, 12);
    }

    #[test]
    fn direct_parse_keeps_the_lenient_root() {
        assert_eq!(ItemPage::parse("[1,2]").unwrap(), ItemPage::default());
        assert_eq!(Item::parse("\"nope\"").unwrap(), Item::default());
        assert_eq!(
            Item::parse(r#"{"id": 5, "item_id": "42"}"#).unwrap().id,
            "42"
        );
    }

    #[test]
    fn login_status_only_confirmed_when_exact() {
        assert!(LoginStatus::from_json(&json!({"status": "confirmed"})).confirmed());
        assert!(!LoginStatus::from_json(&json!({"status": "Confirmed"})).confirmed());
    }

    #[test]
    fn parses_browser_sms_login_session() {
        let session = SmsLoginSession::from_json(&json!({
            "session_id": "32hex",
            "login_url": "https://hglogin.8a5.cn/login?session=32hex",
            "status": "new",
            "expire_at": 1797362247,
            "return_url": "freeplayer://login?session=32hex&status=confirmed",
            "retry_time": 60,
            "browser_required": true
        }));
        assert_eq!(session.session_id, "32hex");
        assert_eq!(
            session.login_url,
            "https://hglogin.8a5.cn/login?session=32hex"
        );
        assert_eq!(session.status, "new");
        assert_eq!(session.expire_at, 1797362247);
        assert_eq!(session.retry_time, 60);
        assert!(session.browser_required);

        let confirmed = LoginStatus::from_json(&json!({
            "status": "confirmed",
            "logged_in": true,
            "user": {"user_id": "u", "user_name": "n"},
            "user_error": "temporarily unavailable"
        }));
        assert!(confirmed.confirmed());
        assert_eq!(confirmed.user.unwrap().user_name, "n");
    }
}

use std::collections::HashSet;

use fp_protocol::{DecryptionSpec, DirectMediaUrl, MediaPlan, PlayRequest, Stream};
use serde::Deserialize;
use serde_json::{Map, Value};

use super::{https_url, V2Error, V2HttpPolicy};

/// The legacy metadata deliberately does not carry the authorized media URL.
/// HLS plans carry loopback proxy URLs only inside the host-owned legacy plan;
/// metadata streams stay URL-free, exactly like direct MP4 plans.
#[derive(Clone)]
pub struct V2DirectPlan {
    metadata: MediaPlan,
    media: Option<DirectMediaUrl>,
    hls: Option<MediaPlan>,
}

impl V2DirectPlan {
    pub fn metadata(&self) -> &MediaPlan {
        &self.metadata
    }
    pub fn media(&self) -> &DirectMediaUrl {
        self.media
            .as_ref()
            .expect("HLS plans use the local HLS proxy, not DirectMediaUrl")
    }
    pub fn is_hls(&self) -> bool {
        self.hls.is_some()
    }
    /// The host-owned HLS plan whose stream URLs are loopback proxy URLs.
    pub fn hls_plan(self) -> Option<MediaPlan> {
        self.hls
    }
    pub(super) fn with_hls_plan(mut self, plan: MediaPlan) -> Self {
        self.hls = Some(plan);
        self
    }

    /// Converts an encrypted direct plan into the legacy media plan shape so
    /// the app can hand it to the existing CENC decryption proxy. The URL is
    /// only exposed inside the host process.
    pub fn legacy_plan(self) -> MediaPlan {
        if let Some(plan) = self.hls {
            return plan;
        }
        let mut plan = self.metadata;
        if let (Some(stream), Some(media)) = (plan.streams.first_mut(), self.media.as_ref()) {
            stream.url = media.url().to_string();
        }
        plan
    }
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct PlayWire {
    source: String,
    item_id: String,
    episode_id: String,
    expires_at: u64,
    streams: Vec<PlayStreamWire>,
    decryption: PlayDecryptionWire,
    #[serde(default)]
    next_episode_id: String,
    #[serde(default)]
    duration_ms: i64,
    #[serde(default)]
    extra: Map<String, Value>,
    #[serde(default, rename = "headers")]
    _headers: Map<String, Value>,
    #[serde(default)]
    rebuild: String,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct PlayStreamWire {
    id: String,
    protocol: String,
    container: String,
    codec: String,
    mime_type: String,
    url: String,
    quality: String,
    width: i64,
    height: i64,
    #[serde(default, rename = "headers")]
    _headers: Map<String, Value>,
    #[serde(default)]
    decryption: Option<PlayDecryptionWire>,
    #[serde(default)]
    extra: Map<String, Value>,
    #[serde(default)]
    rebuild: String,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct PlayDecryptionWire {
    location: String,
    scheme: String,
    required: bool,
    #[serde(default)]
    algorithm: String,
    #[serde(default)]
    key_hex: String,
    #[serde(default)]
    iv_size: i64,
    #[serde(default)]
    kid_hex: String,
}

pub(super) fn direct_plan(
    data: Value,
    request: &PlayRequest,
    policy: &V2HttpPolicy,
) -> Result<V2DirectPlan, V2Error> {
    let has_headers = |v: &Value| {
        v.get("headers")
            .is_some_and(|v| !v.as_object().is_some_and(Map::is_empty))
    };
    if has_headers(&data)
        || data
            .get("streams")
            .and_then(Value::as_array)
            .is_some_and(|streams| streams.iter().any(has_headers))
    {
        return Err(V2Error::host(
            "V2 direct playback does not support custom media headers",
        ));
    }
    let wire: PlayWire = serde_json::from_value(data)
        .map_err(|_| V2Error::host("invalid V2 direct playback plan"))?;
    if wire.source != policy.plugin_id
        || wire.item_id != request.item_id
        || wire.episode_id != request.episode_id
        || wire.item_id.is_empty()
        || wire.episode_id.is_empty()
    {
        return Err(V2Error::host(
            "V2 direct playback plan identity does not match the request",
        ));
    }
    if wire.duration_ms < 0 {
        return Err(V2Error::host("invalid V2 media duration"));
    }
    let decryption = parse_play_decryption(&wire.decryption)?;
    let is_hls = wire.streams.iter().any(|stream| {
        stream.protocol == "hls" || stream.container == "hls" || stream.mime_type == "application/vnd.apple.mpegurl"
    });
    if is_hls {
        return hls_plan(wire, request, policy, decryption);
    }
    let requested = request.quality.trim();
    let requested_quality = !requested.is_empty() && !requested.eq_ignore_ascii_case("auto");
    let rebuild = wire.rebuild.trim().to_string();
    let mut all_streams: Vec<Stream> = Vec::new();
    let mut selected: Option<(usize, DirectMediaUrl)> = None;
    let mut selected_rank: Option<(u8, bool, i64)> = None;
    let mut seen = HashSet::new();
    for stream in wire.streams {
        if stream.protocol != "http"
            || stream.container != "mp4"
            || !matches!(stream.codec.as_str(), "h264" | "hevc" | "bytevc2")
            || stream.mime_type != "video/mp4"
            || stream.id.trim().is_empty()
            || !seen.insert(stream.id.clone())
            || stream.quality.trim().is_empty()
            || stream.width <= 0
            || stream.height <= 0
        {
            return Err(V2Error::host("V2 playback requires a supported MP4 stream"));
        }
        let stream_decryption = match &stream.decryption {
            Some(spec) => Some(parse_play_decryption(spec)?),
            None => None,
        };
        let url = https_url(&stream.url)?;
        let media = DirectMediaUrl::authorize_with(url, wire.expires_at, |candidate| {
            policy.media_allowed(candidate)
        })
        .ok_or_else(|| V2Error::host("V2 media origin is not allowlisted, is not a remote HTTPS host, or the plan expired"))?;
        let index = all_streams.len();
        let mut extra = stream.extra;
        if !stream.rebuild.trim().is_empty() && !extra.contains_key("rebuild") {
            extra.insert(
                "rebuild".into(),
                Value::String(stream.rebuild.trim().to_string()),
            );
        }
        if !rebuild.is_empty() && !extra.contains_key("rebuild") {
            extra.insert("rebuild".into(), Value::String(rebuild.clone()));
        }
        all_streams.push(Stream {
            id: stream.id,
            quality: stream.quality.clone(),
            width: stream.width,
            height: stream.height,
            codec: stream.codec.clone(),
            container: stream.container,
            mime_type: stream.mime_type,
            decryption: stream_decryption,
            extra,
            ..Stream::default()
        });
        if request.max_height > 0 && stream.height > request.max_height {
            continue;
        }
        // Prefer a codec the desktop player can decode (HEVC/H.264) over VVC
        // when both are offered, but keep every rendition in metadata so the
        // quality sheet reflects the full source plan.
        let ranked_quality =
            requested_quality && stream.quality.trim().eq_ignore_ascii_case(requested);
        let rank = (
            u8::from(stream.codec != "bytevc2"),
            ranked_quality,
            stream.height,
        );
        if selected_rank.is_none_or(|old| rank > old) {
            selected_rank = Some(rank);
            selected = Some((index, media));
        }
    }
    let (selected_index, media) = selected.ok_or_else(|| {
        V2Error::host("V2 direct playback has no stream matching the height limit")
    })?;
    let selected_stream = all_streams[selected_index].clone();
    let mut streams = Vec::with_capacity(all_streams.len());
    streams.push(selected_stream.clone());
    for (index, stream) in all_streams.into_iter().enumerate() {
        if index != selected_index {
            streams.push(stream);
        }
    }
    let stream_decryption = selected_stream.decryption.clone().unwrap_or(decryption);
    Ok(V2DirectPlan {
        hls: None,
        media: Some(media),
        metadata: MediaPlan {
            item_id: wire.item_id,
            episode_id: wire.episode_id,
            expires_at: wire.expires_at.to_string(),
            downgraded: requested_quality
                && !selected_stream
                    .quality
                    .trim()
                    .eq_ignore_ascii_case(requested),
            next_episode_id: wire.next_episode_id,
            duration_ms: wire.duration_ms,
            streams,
            decryption: stream_decryption,
            extra: wire.extra,
        },
    })
}

fn hls_plan(
    wire: PlayWire,
    request: &PlayRequest,
    policy: &V2HttpPolicy,
    decryption: DecryptionSpec,
) -> Result<V2DirectPlan, V2Error> {
    if decryption.required {
        return Err(V2Error::host("V2 HLS playback requires clear media"));
    }
    let requested = request.quality.trim();
    let requested_quality = !requested.is_empty() && !requested.eq_ignore_ascii_case("auto");
    let mut entries: Vec<(u8, bool, i64, Stream)> = Vec::new();
    let mut seen = HashSet::new();
    for stream in wire.streams {
        if stream.protocol != "hls"
            || stream.container != "hls"
            || stream.mime_type != "application/vnd.apple.mpegurl"
            || !matches!(stream.codec.as_str(), "h264" | "hevc")
            || stream.id.trim().is_empty()
            || !seen.insert(stream.id.clone())
            || stream.quality.trim().is_empty()
            || stream.width <= 0
            || stream.height <= 0
        {
            return Err(V2Error::host(
                "V2 playback requires a supported MP4 or HLS stream",
            ));
        }
        if let Some(spec) = &stream.decryption {
            let dec = parse_play_decryption(spec)?;
            if dec.required {
                return Err(V2Error::host("V2 HLS playback requires clear media"));
            }
        }
        let url = https_url(&stream.url)?;
        if !policy.media_allowed(&url) {
            return Err(V2Error::host(
                "V2 HLS media origin is not allowlisted",
            ));
        }
        if DirectMediaUrl::authorize_with(url.clone(), wire.expires_at, |candidate| {
            policy.media_allowed(candidate)
        })
        .is_none()
        {
            return Err(V2Error::host("V2 HLS media plan expired or invalid"));
        }
        let ranked_quality = requested_quality && stream.quality.trim().eq_ignore_ascii_case(requested);
        // Prefer H.264 when the same source also offers HEVC: it decodes on
        // every Windows install without an extra codec extension.
        let codec_rank = u8::from(stream.codec == "h264");
        let rank = (codec_rank, ranked_quality, stream.height);
        let mut extra = stream.extra;
        if !wire.rebuild.trim().is_empty() && !extra.contains_key("rebuild") {
            extra.insert(
                "rebuild".into(),
                Value::String(wire.rebuild.trim().to_string()),
            );
        }
        entries.push((
            rank.0,
            rank.1,
            rank.2,
            Stream {
                id: stream.id,
                quality: stream.quality,
                width: stream.width,
                height: stream.height,
                bandwidth: 0,
                codec: stream.codec,
                container: "hls".into(),
                mime_type: "application/vnd.apple.mpegurl".into(),
                decryption: Some(decryption.clone()),
                extra,
                url: url.to_string(),
            },
        ));
    }
    if entries.is_empty() {
        return Err(V2Error::host("V2 HLS playback has no stream"));
    }
    let max_height = request.max_height;
    let mut eligible: Vec<usize> = (0..entries.len())
        .filter(|index| max_height <= 0 || entries[*index].2 <= max_height)
        .collect();
    if eligible.is_empty() {
        return Err(V2Error::host(
            "V2 HLS playback has no stream matching the height limit",
        ));
    }
    eligible.sort_by(|left, right| {
        let l = &entries[*left];
        let r = &entries[*right];
        (r.0, r.1, r.2).cmp(&(l.0, l.1, l.2))
    });
    let selected = eligible[0];
    let downgraded = requested_quality
        && !entries[selected]
            .3
            .quality
            .trim()
            .eq_ignore_ascii_case(requested);
    let mut ordered: Vec<Stream> = Vec::with_capacity(entries.len());
    ordered.push(entries[selected].3.clone());
    for (index, entry) in entries.into_iter().enumerate() {
        if index != selected {
            ordered.push(entry.3);
        }
    }
    let hls = MediaPlan {
        item_id: wire.item_id.clone(),
        episode_id: wire.episode_id.clone(),
        expires_at: wire.expires_at.to_string(),
        downgraded,
        next_episode_id: wire.next_episode_id.clone(),
        duration_ms: wire.duration_ms,
        streams: ordered.iter().map(|stream| {
            let mut metadata_stream = stream.clone();
            metadata_stream.url.clear();
            metadata_stream
        }).collect(),
        decryption: decryption.clone(),
        extra: wire.extra,
    };
    let metadata = MediaPlan {
        streams: hls.streams.clone(),
        ..hls.clone()
    };
    Ok(V2DirectPlan {
        metadata,
        media: None,
        hls: Some(MediaPlan {
            streams: ordered,
            ..hls
        }),
    })
}

fn parse_play_decryption(wire: &PlayDecryptionWire) -> Result<DecryptionSpec, V2Error> {
    let key = wire.key_hex.trim().to_ascii_lowercase();
    let kid = wire.kid_hex.trim().to_ascii_lowercase();
    if !wire.required
        && wire.location == "none"
        && wire.scheme == "none"
        && wire.algorithm.is_empty()
        && key.is_empty()
        && wire.iv_size == 0
        && kid.is_empty()
    {
        return Ok(DecryptionSpec {
            required: false,
            algorithm: "none".into(),
            location: "none".into(),
            ..DecryptionSpec::default()
        });
    }
    if wire.required
        && wire.location == "client"
        && wire.scheme == "cenc-ctr"
        && wire.algorithm == "cenc-aes-ctr"
        && wire.iv_size == 8
        && is_hex32(&key)
        && (kid.is_empty() || is_hex32(&kid))
    {
        let mut params = std::collections::BTreeMap::new();
        if !kid.is_empty() {
            params.insert("kid_hex".to_string(), kid);
        }
        return Ok(DecryptionSpec {
            required: true,
            algorithm: "cenc-aes-ctr".into(),
            location: "client".into(),
            key_hex: key,
            iv_size: 8,
            params,
            ..DecryptionSpec::default()
        });
    }
    Err(V2Error::host(
        "V2 playback requires clear media or a client CENC key",
    ))
}

fn is_hex32(value: &str) -> bool {
    value.len() == 32 && value.bytes().all(|c| c.is_ascii_hexdigit())
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn media_domain_suffixes_allow_cdn_subdomains_only() {
        let request = PlayRequest::new("item", "ep");
        let policy = policy().with_media_domains(&["qznovelvod.com"]).unwrap();
        for (url, allowed) in [
            ("https://qznovelvod.com/clip.mp4", true),
            ("https://v5-reading-video-a.qznovelvod.com/clip.mp4", true),
            ("https://qznovelvod.com.evil.com/clip.mp4", false),
            ("https://other.example.com/clip.mp4", false),
        ] {
            let mut data = valid();
            data["streams"][0]["url"] = json!(url);
            assert_eq!(
                direct_plan(data, &request, &policy).is_ok(),
                allowed,
                "{url}"
            );
        }
        let mut data = valid();
        data["streams"][0]["url"] = json!("https://v5-reading-video-a.qznovelvod.com/clip.mp4");
        data["decryption"] = json!({
            "location":"client","scheme":"cenc-ctr","algorithm":"cenc-aes-ctr",
            "required":true,"key_hex":"00112233445566778899aabbccddeeff","iv_size":8
        });
        let legacy = direct_plan(data, &request, &policy).unwrap().legacy_plan();
        assert_eq!(
            legacy.streams[0].url,
            "https://v5-reading-video-a.qznovelvod.com/clip.mp4"
        );
        assert!(legacy.decryption.required);
    }

    #[test]
    fn accepts_hevc_and_explicit_client_cenc() {
        let request = PlayRequest::new("item", "ep");
        let mut data = valid();
        data["streams"][0]["codec"] = json!("hevc");
        data["decryption"] = json!({
            "location":"client","scheme":"cenc-ctr","algorithm":"cenc-aes-ctr",
            "required":true,"key_hex":"00112233445566778899aabbccddeeff",
            "iv_size":8,"kid_hex":"6a3d2507f8818bfefe42e2950002ebeb"
        });
        let plan = direct_plan(data, &request, &policy()).unwrap();
        assert_eq!(plan.metadata().best_stream().unwrap().codec, "hevc");
        assert!(plan.metadata().decryption.required);
        assert_eq!(plan.metadata().decryption.location, "client");
        assert_eq!(plan.metadata().decryption.algorithm, "cenc-aes-ctr");
        assert_eq!(
            plan.metadata().decryption.key_hex,
            "00112233445566778899aabbccddeeff"
        );
        assert_eq!(plan.metadata().decryption.iv_size, 8);
        assert_eq!(
            plan.metadata().decryption.params.get("kid_hex").unwrap(),
            "6a3d2507f8818bfefe42e2950002ebeb"
        );
    }

    #[test]
    fn selects_per_stream_decryption_for_the_chosen_stream() {
        let key_a = "00112233445566778899aabbccddeeff";
        let key_b = "ffeeddccbbaa99887766554433221100";
        let dec = |key: &str| {
            json!({
                "location":"client","scheme":"cenc-ctr","algorithm":"cenc-aes-ctr",
                "required":true,"key_hex":key,"iv_size":8
            })
        };
        let mut data = valid();
        data["streams"][0]["decryption"] = dec(key_a);
        let mut sd = data["streams"][0].clone();
        sd["height"] = 480.into();
        sd["id"] = "sd".into();
        sd["quality"] = "480p".into();
        sd["decryption"] = dec(key_b);
        data["streams"].as_array_mut().unwrap().push(sd);
        let auto = direct_plan(data.clone(), &PlayRequest::new("item", "ep"), &policy()).unwrap();
        assert_eq!(auto.metadata().best_stream().unwrap().quality, "720p");
        assert_eq!(auto.metadata().decryption.key_hex, key_a);
        assert_eq!(
            auto.metadata()
                .best_stream()
                .unwrap()
                .decryption
                .as_ref()
                .unwrap()
                .key_hex,
            key_a
        );
        let mut low_request = PlayRequest::new("item", "ep");
        low_request.quality = "480p".into();
        let low = direct_plan(data, &low_request, &policy()).unwrap();
        assert_eq!(low.metadata().best_stream().unwrap().quality, "480p");
        assert_eq!(low.metadata().decryption.key_hex, key_b);
        assert_eq!(
            low.metadata()
                .best_stream()
                .unwrap()
                .decryption
                .as_ref()
                .unwrap()
                .key_hex,
            key_b
        );
    }

    #[test]
    fn keeps_every_source_quality_in_metadata_while_selecting_playback_stream() {
        let mut data = valid();
        let mut sd = data["streams"][0].clone();
        sd["height"] = 1080.into();
        sd["id"] = "fhd".into();
        sd["quality"] = "1080P".into();
        data["streams"].as_array_mut().unwrap().push(sd);
        let mut low = data["streams"][0].clone();
        low["height"] = 480.into();
        low["id"] = "sd".into();
        low["quality"] = "480P".into();
        data["streams"].as_array_mut().unwrap().push(low);
        let request = PlayRequest::new("item", "ep");
        let plan = direct_plan(data, &request, &policy()).unwrap();
        let qualities: Vec<_> = plan
            .metadata()
            .streams
            .iter()
            .map(|stream| stream.quality.as_str())
            .collect();
        assert_eq!(plan.metadata().streams.len(), 3);
        assert_eq!(qualities, vec!["1080P", "720p", "480P"]);
        assert_eq!(plan.metadata().best_stream().unwrap().quality, "1080P");
        assert!(plan
            .metadata()
            .streams
            .iter()
            .all(|stream| stream.url.is_empty()));
    }

    #[test]
    fn fixed_quality_is_case_insensitive_and_keeps_legacy_url_selection_consistent() {
        let mut data = valid();
        let mut low = data["streams"][0].clone();
        low["height"] = 480.into();
        low["id"] = "sd".into();
        low["quality"] = "480P".into();
        low["url"] = json!("https://media.example.com/sd.mp4");
        data["streams"].as_array_mut().unwrap().push(low);
        data["streams"][0]["rebuild"] = json!("h264");

        let mut request = PlayRequest::new("item", "ep");
        request.quality = "720p".into();
        let fixed = direct_plan(data.clone(), &request, &policy()).unwrap();
        assert_eq!(fixed.metadata().best_stream().unwrap().quality, "720p");
        assert!(!fixed.metadata().downgraded);
        assert_eq!(
            fixed.metadata().best_stream().unwrap().extra.get("rebuild"),
            Some(&json!("h264"))
        );
        let legacy = fixed.legacy_plan();
        assert_eq!(
            legacy.streams[0].url,
            "https://media.example.com/clip.mp4?sig=x%2Fy"
        );

        request.quality = "480p".into();
        let low = direct_plan(data, &request, &policy()).unwrap();
        assert_eq!(low.metadata().best_stream().unwrap().quality, "480P");
        assert!(!low.metadata().downgraded);
        let legacy = low.legacy_plan();
        assert_eq!(legacy.streams[0].url, "https://media.example.com/sd.mp4");
    }

    fn policy() -> V2HttpPolicy {
        V2HttpPolicy::new("test-source", &["https://api.example.com"])
            .unwrap()
            .with_media_origins(&["https://media.example.com"])
            .unwrap()
    }

    fn valid() -> Value {
        json!({
            "source": "test-source", "item_id": "item", "episode_id": "ep",
            "expires_at": 4_102_444_800u64,
            "next_episode_id": "next", "duration_ms": 1980,
            "streams": [{"id":"hd", "protocol":"http", "container":"mp4", "codec":"h264",
                "mime_type":"video/mp4", "url":"https://media.example.com/clip.mp4?sig=x%2Fy",
                "quality":"720p", "width":1280, "height":720}],
            "decryption":{"location":"none", "scheme":"none", "required":false}
        })
    }

    #[test]
    fn authorizes_one_clear_stream_without_copying_its_url_into_legacy_metadata() {
        let mut data = valid();
        let mut sd = data["streams"][0].clone();
        sd["height"] = 480.into();
        sd["id"] = "sd".into();
        sd["quality"] = "480p".into();
        data["streams"].as_array_mut().unwrap().push(sd);
        let mut request = PlayRequest::new("item", "ep");
        let auto = direct_plan(data.clone(), &request, &policy()).unwrap();
        assert_eq!(auto.metadata().best_stream().unwrap().quality, "720p");
        assert_eq!(auto.metadata().next_episode_id, "next");
        assert_eq!(auto.metadata().duration_ms, 1980);
        assert!(auto.metadata().best_stream().unwrap().url.is_empty());
        assert_eq!(auto.media().url().query(), Some("sig=x%2Fy"));
        request.quality = "480p".into();
        assert_eq!(
            direct_plan(data.clone(), &request, &policy())
                .unwrap()
                .metadata()
                .best_stream()
                .unwrap()
                .quality,
            "480p"
        );
        request.quality = "720p".into();
        request.max_height = 480;
        let capped = direct_plan(data.clone(), &request, &policy()).unwrap();
        assert_eq!(capped.metadata().best_stream().unwrap().height, 480);
        assert!(capped.metadata().downgraded);
        request.max_height = 360;
        assert!(direct_plan(data, &request, &policy()).is_err());
    }

    #[test]
    fn rejects_wrong_identity_url_transport_protection_headers_and_expiry() {
        let request = PlayRequest::new("item", "ep");
        for (path, value) in [
            ("/source", json!("different-plugin")),
            ("/item_id", json!("different-item")),
            ("/episode_id", json!("different-episode")),
            ("/expires_at", json!(1)),
            ("/expires_at", json!(4_102_444_800_000u64)),
            ("/duration_ms", json!(-1)),
            ("/streams/0/protocol", json!("hls")),
            ("/streams/0/container", json!("mkv")),
            ("/streams/0/mime_type", json!("application/dash+xml")),
            ("/decryption/required", json!(true)),
            ("/decryption/scheme", json!("some-encryption")),
            ("/decryption/location", json!("server")),
        ] {
            let mut data = valid();
            *data.pointer_mut(path).unwrap() = value;
            assert!(
                direct_plan(data, &request, &policy()).is_err(),
                "accepted {path}"
            );
        }
        for url in [
            "/clip.mp4",
            "http://media.example.com/clip.mp4",
            "https://api.example.com/clip.mp4",
            "https://media.example.com:444/clip.mp4",
            "https://sub.media.example.com/clip.mp4",
            "https://media.example.com.evil.com/clip.mp4",
            "https://@media.example.com/clip.mp4",
            "https://media.example.com/clip.mp4#x",
            "https://127.0.0.1/clip.mp4",
            "https://[::1]/clip.mp4",
        ] {
            let mut data = valid();
            data["streams"][0]["url"] = url.into();
            assert!(
                direct_plan(data, &request, &policy()).is_err(),
                "accepted {url}"
            );
        }
        for headers in [
            json!({"Referer": "https://example.com"}),
            json!({"Cookie": 42}),
            Value::Null,
        ] {
            let mut data = valid();
            data["streams"][0]["headers"] = headers;
            assert!(
                matches!(direct_plan(data, &request, &policy()), Err(e) if e.to_string().contains("custom media headers"))
            );
        }
        assert!(direct_plan(
            valid(),
            &request,
            &V2HttpPolicy::new("test-source", &["https://media.example.com"]).unwrap()
        )
        .is_err());
    }
}

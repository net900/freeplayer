//! ISO CENC (`cenc-aes-ctr`) MP4 decryption.
//!
//! Ported from the Go gateway (`server/internal/media/cenc/cenc.go`) and the
//! Windows/Android DLL that mirrors it (`native/cenc`). The index is built
//! from `moov` alone, so the media pipeline can decrypt a byte range without
//! downloading the whole file (PRD §7.2, "Range 友好").
//!
//! The fixture under `tests/fixtures` is the exact one the Go and C++
//! implementations are tested against, so this port is checked byte for byte.

use cipher::{KeyIvInit, StreamCipher};
use thiserror::Error;

#[derive(Debug, Error, PartialEq, Eq)]
pub enum CencError {
    #[error("{0}")]
    Message(String),
    #[error("content key must be 16 bytes, got {0}")]
    KeyLength(usize),
}

fn msg(message: impl Into<String>) -> CencError {
    CencError::Message(message.into())
}

#[derive(Debug, Clone, Copy)]
struct BoxSpan {
    typ: [u8; 4],
    start: usize,
    payload: usize,
    end: usize,
    depth: usize,
}

impl BoxSpan {
    fn is(&self, typ: &[u8; 4]) -> bool {
        &self.typ == typ
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Sample {
    pub offset: i64,
    pub size: i64,
    pub iv: Vec<u8>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Rewrite {
    pub offset: i64,
    pub value: Vec<u8>,
}

/// Everything needed to turn ciphertext ranges into plaintext ranges.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Index {
    pub size: i64,
    pub moov_end: i64,
    pub samples: Vec<Sample>,
    pub rewrites: Vec<Rewrite>,
}

fn be32(data: &[u8], at: usize) -> Option<u32> {
    let bytes = data.get(at..at.checked_add(4)?)?;
    Some(u32::from_be_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]))
}

fn be64(data: &[u8], at: usize) -> Option<u64> {
    let bytes = data.get(at..at.checked_add(8)?)?;
    let mut value = [0u8; 8];
    value.copy_from_slice(bytes);
    Some(u64::from_be_bytes(value))
}

fn is_container(typ: &[u8; 4]) -> bool {
    matches!(
        &typ[..],
        b"moov"
            | b"trak"
            | b"mdia"
            | b"minf"
            | b"stbl"
            | b"stsd"
            | b"encv"
            | b"enca"
            | b"sinf"
            | b"schi"
    )
}

fn parse_boxes(data: &[u8], start: usize, end: usize, depth: usize, out: &mut Vec<BoxSpan>) {
    let mut i = start;
    while i + 8 <= end {
        let Some(size32) = be32(data, i) else {
            return;
        };
        let typ = [data[i + 4], data[i + 5], data[i + 6], data[i + 7]];
        let mut size = size32 as usize;
        let mut header = 8;
        if size == 1 {
            if i + 16 > data.len() {
                return;
            }
            let Some(big) = be64(data, i + 8).and_then(|value| usize::try_from(value).ok()) else {
                return;
            };
            size = big;
            header = 16;
        }
        if size == 0 {
            size = end - i;
        }
        if size < header {
            return;
        }
        let Some(next) = i.checked_add(size) else {
            return;
        };
        if next > data.len() {
            return;
        }
        out.push(BoxSpan {
            typ,
            start: i,
            payload: i + header,
            end: next,
            depth,
        });
        if is_container(&typ) {
            // stsd starts with version/flags + entry_count before the sample
            // entries; parsing them as boxes swallows the whole stsd and hid
            // the encv/enca entries on real Hongguo files.
            let skip = if &typ == b"stsd" { 8 } else { 0 };
            parse_boxes(data, i + header + skip, next, depth + 1, out);
        }
        i = next;
    }
}

fn child(boxes: &[BoxSpan], parent: &BoxSpan, typ: &[u8; 4]) -> Option<BoxSpan> {
    boxes
        .iter()
        .find(|b| b.is(typ) && b.start > parent.start && b.end <= parent.end)
        .copied()
}

fn children(boxes: &[BoxSpan], parent: &BoxSpan, typ: &[u8; 4]) -> Vec<BoxSpan> {
    boxes
        .iter()
        .filter(|b| b.is(typ) && b.start > parent.start && b.end <= parent.end)
        .copied()
        .collect()
}

/// Reads `moov` from a buffer that starts at file offset 0.
pub fn parse_index(data: &[u8], file_size: i64) -> Result<Index, CencError> {
    parse_index_window(data, 0, file_size)
}

/// Accepts a window of the file (head, tail, or any range) and locates `moov`
/// inside it. Upstream files are not always faststart, so the media pipeline
/// probes the tail as well.
pub fn parse_index_window(data: &[u8], base: i64, file_size: i64) -> Result<Index, CencError> {
    let start = find_moov(data).ok_or_else(|| {
        msg(format!(
            "moov not found in {} bytes at offset {}",
            data.len(),
            base
        ))
    })?;
    let mut boxes = Vec::new();
    parse_boxes(data, start, data.len(), 0, &mut boxes);
    let moov = boxes
        .iter()
        .find(|b| b.is(b"moov") && b.depth == 0)
        .copied()
        .ok_or_else(|| msg("moov header is incomplete"))?;

    let mut index = Index {
        size: file_size,
        moov_end: base + moov.end as i64,
        samples: Vec::new(),
        rewrites: Vec::new(),
    };

    for trak in boxes.iter().filter(|b| b.is(b"trak") && b.depth == 1) {
        let samples = track_samples(data, &boxes, trak)?;
        index.samples.extend(samples);
        let rewrite = |b: &BoxSpan, value: &[u8; 4]| Rewrite {
            offset: base + (b.start + 4) as i64,
            value: value.to_vec(),
        };
        // The clear sample-entry name comes from the `frma` box (the original
        // codec). The shared fixture has no `frma`, so its `encv` entry stays
        // as-is; real Hongguo files carry it, so they become `hvc1` / `mp4a`
        // just like the native decryptor's output.
        for e in children(&boxes, trak, b"encv")
            .into_iter()
            .chain(children(&boxes, trak, b"enca"))
        {
            if let Some(format) = original_format(data, &e) {
                index.rewrites.push(rewrite(&e, &format));
            }
        }
        for name in [b"sinf", b"senc", b"saiz", b"saio"] {
            for e in children(&boxes, trak, name) {
                index.rewrites.push(rewrite(&e, b"free"));
            }
        }
    }

    if index.samples.is_empty() {
        return Err(msg("no encrypted samples in moov"));
    }
    Ok(index)
}

/// Returns the buffer offset of a top-level `moov` box, either by walking
/// boxes from the start or, for tail windows, by scanning headers.
fn find_moov(data: &[u8]) -> Option<usize> {
    let mut boxes = Vec::new();
    parse_boxes(data, 0, data.len(), 0, &mut boxes);
    if let Some(moov) = boxes.iter().find(|b| b.is(b"moov") && b.depth == 0) {
        return Some(moov.start);
    }
    let mut i = 0;
    while i + 8 <= data.len() {
        if &data[i + 4..i + 8] != b"moov".as_slice() {
            i += 1;
            continue;
        }
        let mut size = u64::from(be32(data, i)?);
        if size == 1 {
            if i + 16 > data.len() {
                i += 1;
                continue;
            }
            size = be64(data, i + 8)?;
        }
        if size >= 8 && (i as u64) + size <= data.len() as u64 {
            return Some(i);
        }
        i += 1;
    }
    None
}

fn track_samples(data: &[u8], boxes: &[BoxSpan], trak: &BoxSpan) -> Result<Vec<Sample>, CencError> {
    let stsz = child(boxes, trak, b"stsz");
    let stco = child(boxes, trak, b"stco");
    let co64 = child(boxes, trak, b"co64");
    let stsc = child(boxes, trak, b"stsc");
    let (Some(stsz), Some(stsc)) = (stsz, stsc) else {
        return Err(msg("track has no sample table"));
    };
    if stco.is_none() && co64.is_none() {
        return Err(msg("track has no sample table"));
    }

    let sample_size =
        be32(data, stsz.payload + 4).ok_or_else(|| msg("stsz table truncated"))? as usize;
    let count = be32(data, stsz.payload + 8).ok_or_else(|| msg("stsz table truncated"))? as usize;
    let sizes: Vec<i64> = if sample_size != 0 {
        vec![sample_size as i64; count]
    } else {
        let mut sizes = Vec::with_capacity(count);
        let base = stsz.payload + 12;
        for i in 0..count {
            let value = be32(data, base + i * 4).ok_or_else(|| msg("stsz table truncated"))?;
            sizes.push(i64::from(value));
        }
        sizes
    };

    let chunks: Vec<i64> = if let Some(stco) = stco {
        let n = be32(data, stco.payload + 4).ok_or_else(|| msg("stco table truncated"))? as usize;
        let mut chunks = Vec::with_capacity(n);
        for i in 0..n {
            let value =
                be32(data, stco.payload + 8 + i * 4).ok_or_else(|| msg("stco table truncated"))?;
            chunks.push(i64::from(value));
        }
        chunks
    } else {
        let co64 = co64.expect("checked above");
        let n = be32(data, co64.payload + 4).ok_or_else(|| msg("co64 table truncated"))? as usize;
        let mut chunks = Vec::with_capacity(n);
        for i in 0..n {
            let value =
                be64(data, co64.payload + 8 + i * 8).ok_or_else(|| msg("co64 table truncated"))?;
            chunks.push(value as i64);
        }
        chunks
    };

    let n_entries =
        be32(data, stsc.payload + 4).ok_or_else(|| msg("stsc table truncated"))? as usize;
    let mut entries = Vec::with_capacity(n_entries);
    for i in 0..n_entries {
        let base = stsc.payload + 8 + i * 12;
        let first_chunk = be32(data, base).ok_or_else(|| msg("stsc table truncated"))? as usize;
        let samples_per_chunk =
            be32(data, base + 4).ok_or_else(|| msg("stsc table truncated"))? as usize;
        entries.push((first_chunk, samples_per_chunk));
    }

    let mut samples = Vec::with_capacity(count);
    let mut si = 0usize;
    for (ci, chunk_offset) in chunks.iter().enumerate() {
        let mut spc = 0usize;
        for (j, (first_chunk, samples_per_chunk)) in entries.iter().enumerate() {
            if ci + 1 >= *first_chunk {
                let next = entries
                    .get(j + 1)
                    .map(|(first_chunk, _)| *first_chunk)
                    .unwrap_or(1 << 30);
                if ci + 1 < next {
                    spc = *samples_per_chunk;
                    break;
                }
            }
        }
        let mut pos = *chunk_offset;
        for _ in 0..spc {
            if si >= count {
                break;
            }
            let size = sizes[si];
            samples.push(Sample {
                offset: pos,
                size,
                iv: Vec::new(),
            });
            pos += size;
            si += 1;
        }
        if si >= count {
            break;
        }
    }

    if let Some(senc) = child(boxes, trak, b"senc") {
        if senc.payload + 8 > senc.end {
            return Err(msg("senc truncated"));
        }
        let scount = be32(data, senc.payload + 4).ok_or_else(|| msg("senc truncated"))? as usize;
        let per = (senc.end - (senc.payload + 8))
            .checked_div(scount)
            .unwrap_or(0);
        for i in 0..scount.min(samples.len()) {
            let start = senc.payload + 8 + i * per;
            let end = start + per;
            if end > senc.end {
                break;
            }
            samples[i].iv = data[start..end].to_vec();
        }
    }

    Ok(samples)
}

/// Original sample-entry format from the `frma` box inside the sample entry.
///
/// The box walk cannot be relied on here: Hongguo's `encv` sample entry starts
/// with 78 bytes of fixed video-entry fields, and its `sinf` box only covers
/// the `frma` child (the `schm`/`schi` boxes follow as siblings), so a strict
/// child search misses both. Scan the entry payload for the `frma` type, which
/// is four bytes followed by the original format.
fn original_format(data: &[u8], entry: &BoxSpan) -> Option<[u8; 4]> {
    let end = entry.end.min(data.len());
    let payload = data.get(entry.start..end)?;
    let at = payload.windows(4).position(|window| window == b"frma")?;
    let format = payload.get(at + 4..at + 8)?;
    Some([format[0], format[1], format[2], format[3]])
}

impl Index {
    /// Widens `[start, end]` so every overlapping sample is fully fetched:
    /// AES-CTR encrypts each sample from its own counter, so a partial sample
    /// cannot be decrypted on its own.
    pub fn span_for(&self, start: i64, end: i64) -> (i64, i64) {
        let mut lo = start;
        let mut hi = end;
        for sample in &self.samples {
            if sample.offset + sample.size <= start || sample.offset > end {
                continue;
            }
            if sample.offset < lo {
                lo = sample.offset;
            }
            if sample.offset + sample.size - 1 > hi {
                hi = sample.offset + sample.size - 1;
            }
        }
        if lo < 0 {
            lo = 0;
        }
        if self.size > 0 && hi >= self.size {
            hi = self.size - 1;
        }
        (lo, hi)
    }

    /// Decrypts samples fully covered by `buf`, which holds bytes starting at
    /// absolute offset `start`. Callers use [`Index::span_for`] first so
    /// partial samples are never handed in.
    pub fn decrypt_window(&self, buf: &mut [u8], start: i64, key: &[u8]) -> Result<(), CencError> {
        let window_end = start + buf.len() as i64;
        for sample in &self.samples {
            if sample.offset < start || sample.offset + sample.size > window_end {
                continue;
            }
            let off = (sample.offset - start) as usize;
            let len = sample.size as usize;
            let chunk = &mut buf[off..off + len];
            decrypt_stream(key, &sample.iv, chunk)?;
        }
        Ok(())
    }

    /// Turns protection box names into clear ones when the window covers them
    /// (they all live in `moov`).
    pub fn apply_rewrites(&self, buf: &mut [u8], start: i64) {
        let end = start + buf.len() as i64;
        for rewrite in &self.rewrites {
            let rewrite_end = rewrite.offset + rewrite.value.len() as i64;
            if rewrite.offset < start || rewrite_end > end {
                continue;
            }
            let off = (rewrite.offset - start) as usize;
            buf[off..off + rewrite.value.len()].copy_from_slice(&rewrite.value);
        }
    }
}

/// AES-CTR over one sample. The counter is the sample IV (usually 8 bytes)
/// left-aligned in a 16-byte block, exactly like Go's `cipher.NewCTR`.
fn decrypt_stream(key: &[u8], iv: &[u8], data: &mut [u8]) -> Result<(), CencError> {
    let mut counter = [0u8; 16];
    let n = iv.len().min(16);
    counter[..n].copy_from_slice(&iv[..n]);
    match key.len() {
        16 => {
            let mut cipher = ctr::Ctr128BE::<aes::Aes128>::new_from_slices(key, &counter)
                .map_err(|_| msg("invalid AES key"))?;
            cipher.apply_keystream(data);
        }
        24 => {
            let mut cipher = ctr::Ctr128BE::<aes::Aes192>::new_from_slices(key, &counter)
                .map_err(|_| msg("invalid AES key"))?;
            cipher.apply_keystream(data);
        }
        32 => {
            let mut cipher = ctr::Ctr128BE::<aes::Aes256>::new_from_slices(key, &counter)
                .map_err(|_| msg("invalid AES key"))?;
            cipher.apply_keystream(data);
        }
        other => return Err(CencError::KeyLength(other)),
    }
    Ok(())
}

/// The whole-file path, used as a fallback when the origin refuses range
/// requests.
pub fn decrypt(data: &[u8], key: &[u8]) -> Result<Vec<u8>, CencError> {
    if key.len() != 16 {
        return Err(CencError::KeyLength(key.len()));
    }
    let index = parse_index_window(data, 0, data.len() as i64)?;
    let mut out = data.to_vec();
    index.decrypt_window(&mut out, 0, key)?;
    index.apply_rewrites(&mut out, 0);
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::PathBuf;

    fn fixture(name: &str) -> Vec<u8> {
        let path = PathBuf::from(env!("CARGO_MANIFEST_DIR"))
            .join("tests/fixtures")
            .join(name);
        std::fs::read(&path).unwrap_or_else(|error| panic!("read {}: {error}", path.display()))
    }

    fn key() -> Vec<u8> {
        let text = String::from_utf8(fixture("key.hex")).unwrap();
        let text = text.trim();
        (0..text.len())
            .step_by(2)
            .map(|i| u8::from_str_radix(&text[i..i + 2], 16).unwrap())
            .collect()
    }

    #[test]
    fn decrypts_the_shared_fixture_byte_for_byte() {
        let encrypted = fixture("enc.mp4");
        let plain = fixture("plain.mp4");
        let out = fixture("out.mp4");
        assert_eq!(plain, out, "reference files disagree");

        let decrypted = decrypt(&encrypted, &key()).unwrap();
        assert_eq!(decrypted, plain);
        assert_eq!(decrypted.len(), encrypted.len());
    }

    #[test]
    fn index_matches_the_fixture_shape() {
        let encrypted = fixture("enc.mp4");
        let index = parse_index(&encrypted, encrypted.len() as i64).unwrap();
        assert_eq!(index.size, encrypted.len() as i64);
        assert!(index.moov_end > 0);
        assert!(!index.samples.is_empty());
        assert!(!index.rewrites.is_empty());
        assert!(index.samples.iter().all(|sample| !sample.iv.is_empty()));
        assert!(index
            .rewrites
            .iter()
            .all(|rewrite| rewrite.value.len() == 4));
        // The synthetic fixture has no `sinf/frma`, so its `encv` entry stays
        // as-is (matching the reference plaintext); protection boxes still go.
        assert!(index
            .rewrites
            .iter()
            .any(|rewrite| rewrite.value == b"free"));
    }

    #[test]
    fn span_for_widens_to_whole_samples() {
        let encrypted = fixture("enc.mp4");
        let index = parse_index(&encrypted, encrypted.len() as i64).unwrap();
        let first = &index.samples[0];
        let (lo, hi) = index.span_for(first.offset + 1, first.offset + 1);
        assert_eq!(lo, first.offset);
        assert_eq!(hi, first.offset + first.size - 1);

        let (lo, hi) = index.span_for(0, i64::MAX);
        assert_eq!(lo, 0);
        assert_eq!(hi, encrypted.len() as i64 - 1);
    }

    #[test]
    fn a_wrong_key_length_is_rejected() {
        assert_eq!(
            decrypt(&fixture("enc.mp4"), &[0u8; 15]).unwrap_err(),
            CencError::KeyLength(15)
        );
    }

    #[test]
    fn a_wrong_key_changes_the_text() {
        let encrypted = fixture("enc.mp4");
        let mut wrong = key();
        wrong[0] ^= 0xff;
        let decrypted = decrypt(&encrypted, &wrong).unwrap();
        assert_ne!(decrypted, fixture("plain.mp4"));
        assert_eq!(decrypted.len(), encrypted.len());
    }

    #[test]
    fn missing_moov_is_an_error() {
        let error = parse_index(b"0123456789abcdef", 16).unwrap_err();
        assert!(error.to_string().starts_with("moov not found"));
    }
}

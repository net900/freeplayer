//! ISO CENC (`cenc-aes-ctr`) MP4 decryption.
//!
//! Ported from the Go gateway (`server/internal/media/cenc/cenc.go`) and the
//! Windows/Android DLL that mirrors it (`native/cenc`). The index is built
//! from `moov` alone, so the media pipeline can decrypt a byte range without
//! downloading the whole file (PRD §7.2, "Range 友好").
//!
//! The fixture under `tests/fixtures` is the exact one the Go and C++
//! implementations are tested against, so this port is checked byte for byte.

use cipher::{generic_array::GenericArray, InnerIvInit, KeyInit, StreamCipher};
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
    /// Ordered by `offset` (see [`parse_index_window`]) so range lookups can
    /// binary-search instead of scanning every sample of the episode.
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

const MAX_BOX_DEPTH: usize = 64;
/// Untrusted `moov` tables cannot ask for an unbounded allocation. One million
/// samples/chunks is far above any real episode and keeps malformed files cheap.
const MAX_TABLE_ENTRIES: usize = 1_000_000;

fn parse_boxes(data: &[u8], start: usize, end: usize, depth: usize, out: &mut Vec<BoxSpan>) {
    if depth > MAX_BOX_DEPTH {
        return;
    }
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
    if base < 0 || file_size < 0 {
        return Err(msg("invalid index window"));
    }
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
    let moov_end = base
        .checked_add(moov.end as i64)
        .ok_or_else(|| msg("moov offset overflow"))?;

    let mut index = Index {
        size: file_size,
        moov_end,
        samples: Vec::new(),
        rewrites: Vec::new(),
    };

    for trak in boxes.iter().filter(|b| b.is(b"trak") && b.depth == 1) {
        let samples = track_samples(data, &boxes, trak)?;
        index.samples.extend(samples);
        // The clear sample-entry name comes from the `frma` box (the original
        // codec). The shared fixture has no `frma`, so its `encv` entry stays
        // as-is; real Hongguo files carry it, so they become `hvc1` / `mp4a`
        // just like the native decryptor's output.
        for e in children(&boxes, trak, b"encv")
            .into_iter()
            .chain(children(&boxes, trak, b"enca"))
        {
            if let Some(format) = original_format(data, &e) {
                index.rewrites.push(rewrite_at(data, base, &e, &format)?);
            }
        }
        for name in [b"sinf", b"senc", b"saiz", b"saio"] {
            for e in children(&boxes, trak, name) {
                index.rewrites.push(rewrite_at(data, base, &e, b"free")?);
            }
        }
    }

    if index.samples.is_empty() {
        return Err(msg("no encrypted samples in moov"));
    }
    // Tracks are appended one after another, so a file whose video and audio
    // samples are interleaved arrives out of offset order. Single-track files
    // are already sorted and skip the sort.
    if index
        .samples
        .windows(2)
        .any(|pair| pair[0].offset > pair[1].offset)
    {
        index.samples.sort_by_key(|sample| sample.offset);
    }
    Ok(index)
}

fn rewrite_at(
    data: &[u8],
    base: i64,
    span: &BoxSpan,
    value: &[u8; 4],
) -> Result<Rewrite, CencError> {
    let offset = base
        .checked_add(span.start as i64)
        .and_then(|offset| offset.checked_add(4))
        .ok_or_else(|| msg("rewrite offset overflow"))?;
    if span.start + 4 + value.len() > data.len() {
        return Err(msg("rewrite outside moov"));
    }
    Ok(Rewrite {
        offset,
        value: value.to_vec(),
    })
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
        if size >= 8
            && (i as u64)
                .checked_add(size)
                .is_some_and(|end| end <= data.len() as u64)
        {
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
    if count > MAX_TABLE_ENTRIES {
        return Err(msg("stsz sample count is too large"));
    }
    let sizes: Vec<i64> = if sample_size != 0 {
        vec![sample_size as i64; count]
    } else {
        let base = stsz
            .payload
            .checked_add(12)
            .ok_or_else(|| msg("stsz table truncated"))?;
        let needed = count
            .checked_mul(4)
            .and_then(|bytes| base.checked_add(bytes))
            .ok_or_else(|| msg("stsz table truncated"))?;
        if needed > stsz.end {
            return Err(msg("stsz table truncated"));
        }
        let mut sizes = Vec::with_capacity(count);
        for i in 0..count {
            let value = be32(data, base + i * 4).ok_or_else(|| msg("stsz table truncated"))?;
            sizes.push(i64::from(value));
        }
        sizes
    };

    let chunks: Vec<i64> = if let Some(stco) = stco {
        let n = be32(data, stco.payload + 4).ok_or_else(|| msg("stco table truncated"))? as usize;
        if n > MAX_TABLE_ENTRIES {
            return Err(msg("stco chunk count is too large"));
        }
        let base = stco
            .payload
            .checked_add(8)
            .ok_or_else(|| msg("stco table truncated"))?;
        let needed = n
            .checked_mul(4)
            .and_then(|bytes| base.checked_add(bytes))
            .ok_or_else(|| msg("stco table truncated"))?;
        if needed > stco.end {
            return Err(msg("stco table truncated"));
        }
        let mut chunks = Vec::with_capacity(n);
        for i in 0..n {
            let value = be32(data, base + i * 4).ok_or_else(|| msg("stco table truncated"))?;
            chunks.push(i64::from(value));
        }
        chunks
    } else {
        let co64 = co64.expect("checked above");
        let n = be32(data, co64.payload + 4).ok_or_else(|| msg("co64 table truncated"))? as usize;
        if n > MAX_TABLE_ENTRIES {
            return Err(msg("co64 chunk count is too large"));
        }
        let base = co64
            .payload
            .checked_add(8)
            .ok_or_else(|| msg("co64 table truncated"))?;
        let needed = n
            .checked_mul(8)
            .and_then(|bytes| base.checked_add(bytes))
            .ok_or_else(|| msg("co64 table truncated"))?;
        if needed > co64.end {
            return Err(msg("co64 table truncated"));
        }
        let mut chunks = Vec::with_capacity(n);
        for i in 0..n {
            let value = be64(data, base + i * 8).ok_or_else(|| msg("co64 table truncated"))?;
            chunks.push(i64::try_from(value).map_err(|_| msg("co64 offset out of range"))?);
        }
        chunks
    };

    let n_entries =
        be32(data, stsc.payload + 4).ok_or_else(|| msg("stsc table truncated"))? as usize;
    if n_entries > MAX_TABLE_ENTRIES {
        return Err(msg("stsc entry count is too large"));
    }
    let base = stsc
        .payload
        .checked_add(8)
        .ok_or_else(|| msg("stsc table truncated"))?;
    let needed = n_entries
        .checked_mul(12)
        .and_then(|bytes| base.checked_add(bytes))
        .ok_or_else(|| msg("stsc table truncated"))?;
    if needed > stsc.end {
        return Err(msg("stsc table truncated"));
    }
    let mut entries = Vec::with_capacity(n_entries);
    for i in 0..n_entries {
        let base = base + i * 12;
        let first_chunk = be32(data, base).ok_or_else(|| msg("stsc table truncated"))? as usize;
        let samples_per_chunk =
            be32(data, base + 4).ok_or_else(|| msg("stsc table truncated"))? as usize;
        entries.push((first_chunk, samples_per_chunk));
    }

    let mut samples = Vec::with_capacity(count);
    let mut si = 0usize;
    for (ci, chunk_offset) in chunks.iter().enumerate() {
        let spc = samples_per_chunk(&entries, ci + 1);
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
            pos = pos
                .checked_add(size)
                .ok_or_else(|| msg("sample offset overflow"))?;
            si += 1;
        }
        if si >= count {
            break;
        }
    }

    if let Some(senc) = child(boxes, trak, b"senc") {
        let base = senc
            .payload
            .checked_add(8)
            .ok_or_else(|| msg("senc truncated"))?;
        if base > senc.end {
            return Err(msg("senc truncated"));
        }
        let scount = be32(data, senc.payload + 4).ok_or_else(|| msg("senc truncated"))? as usize;
        let per = (senc.end - base).checked_div(scount).unwrap_or(0);
        if per == 0 {
            return Ok(samples);
        }
        for i in 0..scount.min(samples.len()) {
            let Some(start) = i
                .checked_mul(per)
                .and_then(|offset| base.checked_add(offset))
            else {
                break;
            };
            let Some(end) = start.checked_add(per) else {
                break;
            };
            if end > senc.end {
                break;
            }
            samples[i].iv = data[start..end].to_vec();
        }
    }

    Ok(samples)
}

/// Samples per chunk for the 1-based `chunk` number. Real `stsc` tables are
/// sorted by `first_chunk`; a cursor lookup keeps building the index linear in
/// chunk count instead of scanning every entry per chunk.
fn samples_per_chunk(entries: &[(usize, usize)], chunk: usize) -> usize {
    if entries.windows(2).all(|pair| pair[0].0 <= pair[1].0) {
        let index = entries.partition_point(|(first, _)| *first <= chunk);
        return if index > 0 { entries[index - 1].1 } else { 0 };
    }
    for (index, (first_chunk, samples)) in entries.iter().enumerate() {
        if chunk >= *first_chunk {
            let next = entries
                .get(index + 1)
                .map(|(first_chunk, _)| *first_chunk)
                .unwrap_or(1 << 30);
            if chunk < next {
                return *samples;
            }
        }
    }
    0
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
        let first = self.samples.partition_point(|sample| sample.offset < start);
        // MP4 samples in an offset-sorted index are disjoint, so their ends are
        // non-decreasing too: stop as soon as an earlier sample ends before
        // the requested range.
        let mut before = first;
        while before > 0 {
            before -= 1;
            let sample = &self.samples[before];
            if sample.offset < 0 || sample.size <= 0 {
                continue;
            }
            let Some(sample_end) = sample.offset.checked_add(sample.size) else {
                continue;
            };
            if sample_end <= start {
                break;
            }
            if sample.offset < lo {
                lo = sample.offset;
            }
            if sample_end - 1 > hi {
                hi = sample_end - 1;
            }
        }
        for sample in &self.samples[first..] {
            if sample.offset > end {
                break;
            }
            if sample.offset < 0 || sample.size <= 0 {
                continue;
            }
            let Some(sample_end) = sample.offset.checked_add(sample.size) else {
                continue;
            };
            if sample_end <= start {
                continue;
            }
            if sample.offset < lo {
                lo = sample.offset;
            }
            if sample_end - 1 > hi {
                hi = sample_end - 1;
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

    /// Largest exclusive end <= `end_exclusive` that does not cut a sample in
    /// half when a truncated upstream response starts at `start`.
    pub fn safe_end(&self, start: i64, end_exclusive: i64) -> i64 {
        if end_exclusive <= start {
            return start;
        }
        let mut safe = end_exclusive;
        for sample in &self.samples {
            if sample.offset >= end_exclusive {
                break;
            }
            if sample.size <= 0 || sample.offset < 0 {
                continue;
            }
            let Some(sample_end) = sample.offset.checked_add(sample.size) else {
                continue;
            };
            if sample_end <= start {
                continue;
            }
            if sample.offset < start || sample_end > end_exclusive {
                safe = safe.min(sample.offset.max(start));
                if safe <= start {
                    return start;
                }
            }
        }
        safe.max(start)
    }

    /// Decrypts samples fully covered by `buf`, which holds bytes starting at
    /// absolute offset `start`. Callers use [`Index::span_for`] first so
    /// partial samples are never handed in.
    pub fn decrypt_window(&self, buf: &mut [u8], start: i64, key: &[u8]) -> Result<(), CencError> {
        let window_end = start.saturating_add(buf.len() as i64);
        let mut schedule: Option<KeySchedule> = None;
        let first = self.samples.partition_point(|sample| sample.offset < start);
        for sample in &self.samples[first..] {
            if sample.offset >= window_end {
                break;
            }
            if sample.size <= 0 {
                continue;
            }
            let Some(sample_end) = sample.offset.checked_add(sample.size) else {
                continue;
            };
            if sample_end > window_end {
                continue;
            }
            let Some(relative) = sample.offset.checked_sub(start) else {
                continue;
            };
            let Ok(off) = usize::try_from(relative) else {
                continue;
            };
            let Ok(len) = usize::try_from(sample.size) else {
                continue;
            };
            let Some(end) = off.checked_add(len) else {
                continue;
            };
            let Some(chunk) = buf.get_mut(off..end) else {
                continue;
            };
            if schedule.is_none() {
                schedule = Some(KeySchedule::new(key)?);
            }
            let schedule = schedule.as_ref().expect("key schedule initialized");
            decrypt_stream(schedule, &sample.iv, chunk)?;
        }
        Ok(())
    }

    /// Turns protection box names into clear ones when the window covers them
    /// (they all live in `moov`).
    pub fn apply_rewrites(&self, buf: &mut [u8], start: i64) {
        let end = start.saturating_add(buf.len() as i64);
        for rewrite in &self.rewrites {
            let Some(rewrite_end) = rewrite.offset.checked_add(rewrite.value.len() as i64) else {
                continue;
            };
            if rewrite.offset < start || rewrite_end > end {
                continue;
            }
            let Some(relative) = rewrite.offset.checked_sub(start) else {
                continue;
            };
            let Ok(off) = usize::try_from(relative) else {
                continue;
            };
            let Some(stop) = off.checked_add(rewrite.value.len()) else {
                continue;
            };
            let Some(slot) = buf.get_mut(off..stop) else {
                continue;
            };
            slot.copy_from_slice(&rewrite.value);
        }
    }
}

/// Expanded AES key shared by every sample in a window. A window can hold
/// hundreds of small audio/video samples, and re-running the key schedule per
/// sample used to be a measurable share of decrypt time.
enum KeySchedule {
    Aes128(aes::Aes128),
    Aes192(aes::Aes192),
    Aes256(aes::Aes256),
}

impl KeySchedule {
    fn new(key: &[u8]) -> Result<Self, CencError> {
        match key.len() {
            16 => Ok(Self::Aes128(
                aes::Aes128::new_from_slice(key).map_err(|_| msg("invalid AES key"))?,
            )),
            24 => Ok(Self::Aes192(
                aes::Aes192::new_from_slice(key).map_err(|_| msg("invalid AES key"))?,
            )),
            32 => Ok(Self::Aes256(
                aes::Aes256::new_from_slice(key).map_err(|_| msg("invalid AES key"))?,
            )),
            other => Err(CencError::KeyLength(other)),
        }
    }
}

/// AES-CTR over one sample. The counter is the sample IV (usually 8 bytes)
/// left-aligned in a 16-byte block, exactly like Go's `cipher.NewCTR`.
fn decrypt_stream(schedule: &KeySchedule, iv: &[u8], data: &mut [u8]) -> Result<(), CencError> {
    let mut counter = [0u8; 16];
    let n = iv.len().min(16);
    counter[..n].copy_from_slice(&iv[..n]);
    let iv = GenericArray::from_slice(&counter);
    match schedule {
        KeySchedule::Aes128(key) => {
            let core =
                ctr::CtrCore::<aes::Aes128, ctr::flavors::Ctr128BE>::inner_iv_init(key.clone(), iv);
            ctr::Ctr128BE::<aes::Aes128>::from_core(core).apply_keystream(data);
        }
        KeySchedule::Aes192(key) => {
            let core =
                ctr::CtrCore::<aes::Aes192, ctr::flavors::Ctr128BE>::inner_iv_init(key.clone(), iv);
            ctr::Ctr128BE::<aes::Aes192>::from_core(core).apply_keystream(data);
        }
        KeySchedule::Aes256(key) => {
            let core =
                ctr::CtrCore::<aes::Aes256, ctr::flavors::Ctr128BE>::inner_iv_init(key.clone(), iv);
            ctr::Ctr128BE::<aes::Aes256>::from_core(core).apply_keystream(data);
        }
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
    fn samples_per_chunk_matches_the_linear_definition() {
        for entries in [
            vec![],
            vec![(1usize, 2usize)],
            vec![(1, 2), (3, 5), (9, 1)],
            vec![(2, 4), (1, 2), (5, 3)],
        ] {
            for chunk in 0usize..12 {
                let mut expected = 0;
                for (index, (first_chunk, samples)) in entries.iter().enumerate() {
                    if chunk >= *first_chunk {
                        let next = entries
                            .get(index + 1)
                            .map(|(first_chunk, _)| *first_chunk)
                            .unwrap_or(1 << 30);
                        if chunk < next {
                            expected = *samples;
                            break;
                        }
                    }
                }
                assert_eq!(
                    samples_per_chunk(&entries, chunk),
                    expected,
                    "entries={entries:?} chunk={chunk}"
                );
            }
        }
    }

    #[test]
    fn sorted_index_ranges_use_sample_boundaries() {
        let index = Index {
            size: 1000,
            moov_end: 0,
            samples: vec![
                Sample {
                    offset: 100,
                    size: 50,
                    iv: vec![0; 8],
                },
                Sample {
                    offset: 150,
                    size: 50,
                    iv: vec![0; 8],
                },
                Sample {
                    offset: 400,
                    size: 100,
                    iv: vec![0; 8],
                },
            ],
            rewrites: Vec::new(),
        };
        assert_eq!(index.span_for(0, 99), (0, 99));
        assert_eq!(index.span_for(120, 130), (100, 149));
        assert_eq!(index.span_for(150, 150), (150, 199));
        assert_eq!(index.span_for(160, 170), (150, 199));
        assert_eq!(index.span_for(199, 400), (150, 499));
        assert_eq!(index.span_for(250, 399), (250, 399));
        assert_eq!(index.span_for(600, 999), (600, 999));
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

    fn boxed(typ: &[u8; 4], payload: &[u8]) -> Vec<u8> {
        let mut out = Vec::with_capacity(8 + payload.len());
        out.extend_from_slice(&((8 + payload.len()) as u32).to_be_bytes());
        out.extend_from_slice(typ);
        out.extend_from_slice(payload);
        out
    }

    fn full_box(typ: &[u8; 4], body: &[u8]) -> Vec<u8> {
        let mut payload = vec![0, 0, 0, 0];
        payload.extend_from_slice(body);
        boxed(typ, &payload)
    }

    #[test]
    fn hostile_sample_tables_are_rejected_without_huge_allocations() {
        let stsz = full_box(b"stsz", &[0, 0, 0, 4, 0xff, 0xff, 0xff, 0xff]);
        let stsc = full_box(b"stsc", &[0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0, 1]);
        let stco = full_box(b"stco", &[0, 0, 0, 1, 0, 0, 0, 16]);
        let mut trak_payload = Vec::new();
        trak_payload.extend_from_slice(&stsz);
        trak_payload.extend_from_slice(&stsc);
        trak_payload.extend_from_slice(&stco);
        let moov = boxed(b"moov", &boxed(b"trak", &trak_payload));
        assert!(parse_index(&moov, moov.len() as i64).is_err());

        // Variable-size tables claiming more entries than the box can hold.
        let stsz = full_box(b"stsz", &[0, 0, 0, 0, 0, 0, 0, 8]);
        let mut trak_payload = Vec::new();
        trak_payload.extend_from_slice(&stsz);
        trak_payload.extend_from_slice(&stsc);
        trak_payload.extend_from_slice(&stco);
        let moov = boxed(b"moov", &boxed(b"trak", &trak_payload));
        assert!(parse_index(&moov, moov.len() as i64).is_err());
    }

    #[test]
    fn deeply_nested_boxes_stop_at_the_depth_limit() {
        let mut payload = Vec::new();
        for _ in 0..200 {
            payload = boxed(b"trak", &payload);
        }
        let moov = boxed(b"moov", &payload);
        assert!(parse_index(&moov, moov.len() as i64).is_err());
    }

    #[test]
    fn hostile_extended_box_size_does_not_overflow() {
        let mut data = vec![0u8; 8];
        data.extend_from_slice(&1u32.to_be_bytes());
        data.extend_from_slice(b"moov");
        data.extend_from_slice(&u64::MAX.to_be_bytes());
        assert!(parse_index(&data, data.len() as i64).is_err());
    }

    #[test]
    fn hostile_index_entries_never_panic() {
        let index = Index {
            size: 100,
            moov_end: 0,
            samples: vec![
                Sample {
                    offset: i64::MAX - 4,
                    size: 16,
                    iv: Vec::new(),
                },
                Sample {
                    offset: -8,
                    size: 16,
                    iv: Vec::new(),
                },
                Sample {
                    offset: 50,
                    size: i64::MAX,
                    iv: Vec::new(),
                },
            ],
            rewrites: vec![
                Rewrite {
                    offset: i64::MAX - 2,
                    value: b"free".to_vec(),
                },
                Rewrite {
                    offset: -4,
                    value: b"free".to_vec(),
                },
            ],
        };
        let (lo, hi) = index.span_for(0, 99);
        assert_eq!((lo, hi), (0, 99));
        let mut buf = vec![0u8; 16];
        assert!(index.decrypt_window(&mut buf, 0, &[0u8; 16]).is_ok());
        index.apply_rewrites(&mut buf, 0);
    }

    #[test]
    fn missing_moov_is_an_error() {
        let error = parse_index(b"0123456789abcdef", 16).unwrap_err();
        assert!(error.to_string().starts_with("moov not found"));
    }

    #[test]
    fn hostile_window_offsets_and_starts_never_panic() {
        let mut file = Vec::new();
        let stsz = full_box(b"stsz", &[0, 0, 0, 4, 0, 0, 0, 1]);
        let stsc = full_box(b"stsc", &[0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0, 1]);
        let stco = full_box(b"stco", &[0, 0, 0, 1, 0, 0, 0, 16]);
        let mut trak = Vec::new();
        trak.extend_from_slice(&stsz);
        trak.extend_from_slice(&stsc);
        trak.extend_from_slice(&stco);
        file.extend_from_slice(&boxed(b"moov", &boxed(b"trak", &trak)));
        assert!(parse_index_window(&file, i64::MAX, i64::MAX).is_err());
        assert!(parse_index_window(&file, -1, 1).is_err());
        let index = Index {
            size: 16,
            moov_end: 0,
            samples: vec![Sample {
                offset: i64::MAX - 1,
                size: 8,
                iv: Vec::new(),
            }],
            rewrites: vec![Rewrite {
                offset: i64::MAX - 1,
                value: b"free".to_vec(),
            }],
        };
        let mut buf = vec![0u8; 8];
        assert!(index.decrypt_window(&mut buf, i64::MIN, &[0u8; 16]).is_ok());
        index.apply_rewrites(&mut buf, i64::MIN);
    }
}

//! `MfBackend`: claims what Media Foundation can decode on this machine.

use std::collections::HashMap;
use std::sync::{Mutex, OnceLock};

use crate::hw::select::{self, Catalogue, HwCodec};
use super::{codecs, device, mft, runtime};
use crate::backend::Backend;
use crate::decode::{AudioDecoder, VideoDecoder};
use crate::demux::{ContainerFormat, Demuxer, StreamInfo};
use crate::source::MediaSource;
use crate::{Error, Result};

/// Installed decoders, asked once per codec for the process.
struct Installed;

/// Answers from `Installed`, cleared after the client installs a codec extension.
static FOUND: OnceLock<Mutex<HashMap<HwCodec, bool>>> = OnceLock::new();

impl Catalogue for Installed {
    fn has_decoder(&self, codec: HwCodec, hardware_only: bool) -> bool {
        if matches!(codec, HwCodec::Vp8 | HwCodec::ProRes) {
            return false; // VP8: our decoder is used on Windows; ProRes: no Windows decoder
        }
        let found = *FOUND.get_or_init(Default::default).lock().unwrap().entry(codec).or_insert_with(|| {
            runtime::com_init();
            if runtime::ensure_started().is_err() {
                return false;
            }
            let (category, major, subtype) = codecs::ids(codec);
            mft::find_decoder(category, major, subtype, codecs::outputs(codec)).is_some()
        });
        found && (!hardware_only || device::gpu().is_some_and(|g| g.decodes(codec)))
    }
}

/// Forgets the per-process decoder answers so a backend built earlier in this
/// process sees a codec extension that was just installed.
pub fn refresh_decoder_cache() {
    if let Some(found) = FOUND.get() {
        found.lock().unwrap().clear();
    }
}

/// Whether Media Foundation has a HEVC decoder installed (cached per process).
/// Mirrors `MfBackend::supports_video`, so a "missing" answer is exactly what
/// would make HEVC playback fail.
pub fn hevc_decoder_available() -> bool {
    Catalogue::has_decoder(&Installed, HwCodec::Hevc, false)
}

/// Uncached HEVC probe: used right after the client installs Microsoft's
/// extension so the same process can continue playing.
pub fn probe_hevc_decoder() -> bool {
    runtime::com_init();
    if runtime::ensure_started().is_err() {
        return false;
    }
    let (category, major, subtype) = codecs::ids(HwCodec::Hevc);
    mft::find_decoder(category, major, subtype, codecs::outputs(HwCodec::Hevc)).is_some()
}

/// Windows' own decoders (Media Foundation), GPU-accelerated where possible.
pub struct MfBackend {
    prefer_hardware: bool,
}

impl MfBackend {
    pub fn new(prefer_hardware: bool) -> Self {
        Self { prefer_hardware }
    }
}

impl Backend for MfBackend {
    fn name(&self) -> &'static str {
        "media-foundation"
    }
    fn priority(&self) -> i32 {
        select::priority(self.prefer_hardware)
    }
    fn supports_container(&self, _: ContainerFormat) -> bool {
        false
    }
    fn open_demuxer(&self, _: ContainerFormat, _: Box<dyn MediaSource>) -> Result<Box<dyn Demuxer>> {
        Err(Error::Unsupported("Media Foundation demuxing"))
    }
    fn supports_video(&self, stream: &StreamInfo) -> bool {
        select::claims(stream, &Installed, self.prefer_hardware)
    }
    fn open_video_decoder(&self, stream: &StreamInfo, _threads: usize, prefs: crate::output::OutputPrefs) -> Result<Box<dyn VideoDecoder>> {
        let codec = HwCodec::of(stream).ok_or(Error::Unsupported("codec"))?;
        Ok(Box::new(super::MfVideoDecoder::new(codec, stream, true)?.with_ten_bit(prefs.ten_bit).with_gpu_bgra(prefs.gpu_bgra)))
    }
    fn supports_audio(&self, stream: &StreamInfo) -> bool {
        select::claims(stream, &Installed, self.prefer_hardware)
    }
    fn open_audio_decoder(&self, stream: &StreamInfo) -> Result<Box<dyn AudioDecoder>> {
        let codec = HwCodec::of(stream).ok_or(Error::Unsupported("codec"))?;
        Ok(Box::new(super::MfAudioDecoder::new(codec, stream)?))
    }
}

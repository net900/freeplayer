//! Playback backend: alhazen-core through Windows Media Foundation.
//!
//! `NativePlayer` demuxes with alhazen-core's pure-Rust demuxers, decodes
//! H.264/HEVC with Media Foundation (DXVA/D3D11 video processor), and uploads
//! the returned BGRA frames into an OpenGL texture for egui. No libmpv or
//! external ffmpeg is linked or spawned.

pub mod native;

pub use native::{DirectPlayback, NativeError, NativePlayer, PlaybackState};

/// Whether the machine can decode HEVC through Media Foundation, i.e. whether
/// Microsoft's HEVC video extension is available. False means the sources that
/// only publish HEVC (Hongguo) cannot play until it is installed.
#[cfg(windows)]
pub fn hevc_decoder_available() -> bool {
    alhazen_core::mf::hevc_decoder_available()
}

/// Uncached variant, for immediately after installing the extension.
#[cfg(windows)]
pub fn probe_hevc_decoder() -> bool {
    alhazen_core::mf::probe_hevc_decoder()
}

/// Clears the per-process decoder answers after a codec extension is installed.
#[cfg(windows)]
pub fn refresh_decoder_cache() {
    alhazen_core::mf::refresh_decoder_cache()
}

#[cfg(not(windows))]
pub fn refresh_decoder_cache() {}

#[cfg(not(windows))]
pub fn hevc_decoder_available() -> bool {
    true
}

#[cfg(not(windows))]
pub fn probe_hevc_decoder() -> bool {
    true
}

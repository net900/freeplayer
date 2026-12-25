//! Windows-only parts of the Media Foundation backend.

mod audio;
mod backend;
mod codecs;
mod device;
mod mft;
mod processor;
mod runtime;
mod video;

pub use audio::MfAudioDecoder;
pub use backend::{hevc_decoder_available, probe_hevc_decoder, refresh_decoder_cache, MfBackend};
pub use video::MfVideoDecoder;

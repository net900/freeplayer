//! Native playback backend: alhazen-core (Media Foundation / DXVA on Windows)
//! with frames uploaded into an OpenGL texture.
//!
//! This replaces libmpv for the app. The engine demuxes and decodes on its own
//! threads (Media Foundation keeps the decoded picture on the GPU and converts
//! it with the D3D11 video processor), so `render` only has to upload the
//! returned BGRA frame and scale it into the stable UI texture.

use std::io::{self, Read, Seek, SeekFrom};
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use alhazen_core::audio::AudioOutputConfig;
use alhazen_core::color::Transfer;
use alhazen_core::convert::frame_to_bgra;
use alhazen_core::decode::{ColorMatrix, YuvFrame};
use alhazen_core::demux::{Demuxer, Mp4Demuxer, StreamInfo, StreamKind};
use alhazen_core::source::{FileSource, HttpSource, MediaSource as EngineSource, MemorySource};
use alhazen_core::{FrameFormat, Player, PlayerConfig, PlayerState, Source, VideoFrame};
use fp_protocol::DirectMediaUrl;
use glow::{HasContext, NativeProgram, NativeVertexArray};
use thiserror::Error;

#[derive(Debug, Error)]
pub enum NativeError {
    #[error("{0}")]
    Message(String),
    #[error("gl: {0}")]
    Gl(String),
}

/// A native direct MP4 input; cannot fall back to raw URL playback, HLS or
/// encrypted-entry rewriting. The exact synthetic fixture is embedded locally.
#[derive(Clone)]
pub struct DirectPlayback {
    media: DirectMediaUrl,
    offline: bool,
    /// Optional complete episode file previously downloaded by the host's
    /// next-episode preloader. It is only a local cache for this already
    /// authorized DirectMediaUrl; if opening it fails we fall back to HTTPS.
    cache_file: Option<PathBuf>,
}

impl DirectPlayback {
    pub fn https(media: DirectMediaUrl) -> Self {
        Self {
            media,
            offline: false,
            cache_file: None,
        }
    }

    pub fn offline_fixture(media: DirectMediaUrl) -> Result<Self, NativeError> {
        if media.url().as_str() != "https://direct-fixture.invalid/media/fixture.mp4" {
            return Err(NativeError::Message(
                "V2 offline media URL has no local fixture".into(),
            ));
        }
        Ok(Self {
            media,
            offline: true,
            cache_file: None,
        })
    }

    pub fn with_cache_file(mut self, path: PathBuf) -> Self {
        self.cache_file = Some(path);
        self
    }

    /// The authorized HTTPS media address, used by the host preloader.
    pub fn media_url(&self) -> String {
        self.media.url().to_string()
    }

    fn open(self, config: PlayerConfig) -> Result<Player, String> {
        if !self.media.is_fresh(0) {
            return Err("V2 direct playback plan expired".into());
        }
        if self.offline {
            let source = MemorySource::new(
                include_bytes!("../tests/fixtures/test.mp4").to_vec(),
                "V2 offline MP4 fixture",
            );
            let seekable = source.is_seekable();
            let demuxer = Mp4Demuxer::open_clear(Box::new(source)).map_err(|e| e.to_string())?;
            return Player::open_with_demuxer(Box::new(demuxer), seekable, config)
                .map_err(|e| e.to_string());
        }
        if let Some(path) = self.cache_file.as_deref() {
            if let Ok(source) = FileSource::open(path) {
                let seekable = source.is_seekable();
                if let Ok(demuxer) = Mp4Demuxer::open_clear(Box::new(source)) {
                    if let Ok(player) =
                        Player::open_with_demuxer(Box::new(demuxer), seekable, config.clone())
                    {
                        return Ok(player);
                    }
                }
            }
        }
        let source = Box::new(
            HttpSource::open_direct_https(self.media.url().clone(), self.media.expires_at())
                .map_err(|_| "V2 direct HTTPS media request failed".to_string())?,
        );
        let seekable = source.is_seekable();
        let demuxer = Mp4Demuxer::open_clear(source).map_err(|e| e.to_string())?;
        Player::open_with_demuxer(Box::new(demuxer), seekable, config).map_err(|e| e.to_string())
    }

    #[cfg(feature = "headless-test")]
    fn offline_probe_player(self) -> Result<Player, NativeError> {
        if !self.offline {
            return Err(NativeError::Message(
                "headless fixture test is offline only".into(),
            ));
        }
        let player = self
            .open(PlayerConfig {
                audio_output: AudioOutputConfig::Disabled,
                ..player_config(false)
            })
            .map_err(NativeError::Message)?;
        player.play();
        Ok(player)
    }

    #[cfg(feature = "headless-test")]
    pub fn offline_first_frame(self, timeout: Duration) -> Result<(u32, u32), NativeError> {
        let player = self.offline_probe_player()?;
        wait_for_offline_frame(&player, Duration::ZERO, timeout)
            .map(|frame| frame.size())
            .ok_or_else(|| NativeError::Message("native first frame timed out".into()))
    }

    /// Decode the local fixture and verify a forward seek using a fresh decoded
    /// frame, not the player clock (which jumps before decoding has caught up).
    #[cfg(feature = "headless-test")]
    pub fn offline_first_frame_then_seek(
        self,
        seek_to: Duration,
        timeout: Duration,
    ) -> Result<((u32, u32), Duration), NativeError> {
        let player = self.offline_probe_player()?;
        let first = wait_for_offline_frame(&player, Duration::ZERO, timeout)
            .ok_or_else(|| NativeError::Message("native first frame timed out".into()))?;
        if !player.is_seekable()
            || seek_to <= first.pts()
            || player.duration().is_some_and(|d| seek_to >= d)
        {
            return Err(NativeError::Message(
                "invalid forward seek for the native fixture".into(),
            ));
        }
        let first_size = first.size();
        drop(first);
        player.seek(seek_to);
        let after_seek = wait_for_offline_frame(&player, seek_to, timeout)
            .ok_or_else(|| NativeError::Message("native post-seek frame timed out".into()))?;
        Ok((first_size, after_seek.pts()))
    }
}

#[cfg(feature = "headless-test")]
fn wait_for_offline_frame(
    player: &Player,
    min_pts: Duration,
    timeout: Duration,
) -> Option<VideoFrame> {
    let deadline = std::time::Instant::now() + timeout;
    while std::time::Instant::now() < deadline {
        if let Some(frame) = player
            .current_frame()
            .filter(|frame| frame.pts() >= min_pts)
        {
            return Some(frame);
        }
        std::thread::sleep(Duration::from_millis(10));
    }
    None
}

#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct PlaybackState {
    pub position: f64,
    pub duration: f64,
    pub paused: bool,
    pub eof: bool,
    pub loading: bool,
    pub buffering: bool,
}

#[derive(Clone, Copy)]
struct Desired {
    volume: f32,
    muted: bool,
    speed: f64,
    paused: bool,
}

impl Default for Desired {
    fn default() -> Self {
        Self {
            volume: 1.0,
            muted: false,
            speed: 1.0,
            paused: false,
        }
    }
}

struct Shared {
    player: Mutex<Option<Arc<Player>>>,
    desired: Mutex<Desired>,
    error: Mutex<Option<String>>,
    /// Serializes in-place demuxer switches so an older generation can never
    /// be applied after a newer switch has already started.
    switch_lock: Mutex<()>,
    generation: AtomicU64,
    /// Generation whose switch/reopen has actually been handed to the active
    /// player. Before this catches up with `generation`, the old player still
    /// reports its previous stream state (often Ended) and must not be treated
    /// as ready for the new episode.
    applied_generation: AtomicU64,
}

/// One player with its own GL upload target. The drawable texture keeps the
/// same GL name for the whole player (egui registers it once); frames are
/// scaled/cropped into it with `glBlitFramebuffer`.
pub struct NativePlayer {
    gl: Arc<glow::Context>,
    texture: glow::Texture,
    framebuffer: glow::Framebuffer,
    source_texture: glow::Texture,
    source_framebuffer: glow::Framebuffer,
    source_size: Mutex<(i32, i32)>,
    yuv_program: glow::Program,
    yuv_vao: glow::VertexArray,
    _yuv_vbo: glow::Buffer,
    y_texture: glow::Texture,
    uv_texture: glow::Texture,
    yuv_size: Mutex<(u32, u32)>,
    output_size: Mutex<(i32, i32)>,
    gl_released: AtomicU64,
    last_pts: Mutex<Option<Duration>>,
    preview: bool,
    shared: Arc<Shared>,
}

// The GL handles are only touched through `render` on egui's paint thread;
// the engine handle is Send + Sync. The app wraps this in a Mutex anyway.
unsafe impl Send for NativePlayer {}
unsafe impl Sync for NativePlayer {}

impl NativePlayer {
    pub fn new(
        gl: Arc<glow::Context>,
        width: i32,
        height: i32,
        preview: bool,
    ) -> Result<Self, NativeError> {
        let width = width.max(16);
        let height = height.max(16);
        let (texture, framebuffer) = unsafe { create_target(&gl, width, height)? };
        let (source_texture, source_framebuffer) = unsafe { create_target(&gl, 2, 2)? };
        let (yuv_program, yuv_vao, yuv_vbo) = unsafe { create_yuv_pipeline(&gl)? };
        let y_texture = unsafe { create_plane_texture(&gl, 2, 2, glow::R8, glow::RED)? };
        let uv_texture = unsafe { create_plane_texture(&gl, 1, 1, glow::RG8, glow::RG)? };
        Ok(Self {
            gl,
            texture,
            framebuffer,
            source_texture,
            source_framebuffer,
            source_size: Mutex::new((2, 2)),
            yuv_program,
            yuv_vao,
            _yuv_vbo: yuv_vbo,
            y_texture,
            uv_texture,
            yuv_size: Mutex::new((2, 2)),
            output_size: Mutex::new((width, height)),
            gl_released: AtomicU64::new(0),
            last_pts: Mutex::new(None),
            preview,
            shared: Arc::new(Shared {
                player: Mutex::new(None),
                desired: Mutex::new(Desired::default()),
                error: Mutex::new(None),
                switch_lock: Mutex::new(()),
                generation: AtomicU64::new(0),
                applied_generation: AtomicU64::new(0),
            }),
        })
    }

    pub fn texture(&self) -> glow::Texture {
        self.texture
    }

    /// Opens `url` on a worker thread; the previous stream is dropped on
    /// another thread so the UI never waits for a stalled demuxer.
    pub fn load(&self, url: &str) -> Result<(), NativeError> {
        self.load_with_headers(url, Vec::new())
    }

    /// Opens `url` with source media headers (Referer/Origin/User-Agent) sent
    /// directly on playlist, key and segment requests.
    pub fn load_with_headers(
        &self,
        url: &str,
        headers: Vec<(String, String)>,
    ) -> Result<(), NativeError> {
        let url = url.to_owned();
        self.load_with(move |mut config| {
            config.http_headers = headers;
            open_player(&url, config)
        })
    }

    pub fn load_direct(&self, input: DirectPlayback) -> Result<(), NativeError> {
        if !input.media.is_fresh(0) {
            return Err(NativeError::Message(
                "V2 direct playback plan expired".into(),
            ));
        }
        self.load_with(move |config| input.open(config))
    }

    fn load_with(
        &self,
        open: impl FnOnce(PlayerConfig) -> Result<Player, String> + Send + 'static,
    ) -> Result<(), NativeError> {
        let generation = self.shared.generation.fetch_add(1, Ordering::SeqCst) + 1;
        self.shared.applied_generation.store(0, Ordering::SeqCst);
        let old = self.shared.player.lock().unwrap().take();
        *self.last_pts.lock().unwrap() = None;
        *self.shared.error.lock().unwrap() = None;

        let shared = self.shared.clone();
        let preview = self.preview;
        std::thread::spawn(move || {
            if let Some(old) = old {
                let release_delay = if old
                    .streams()
                    .iter()
                    .any(|stream| stream.codec == alhazen_core::demux::Codec::Hevc)
                {
                    110
                } else {
                    40
                };
                drop(old);
                // Let Media Foundation release the decoder/audio device before
                // the replacement opens; overlapping HEVC decoders stall on
                // some drivers, while H.264 reopens almost immediately.
                std::thread::sleep(Duration::from_millis(release_delay));
            }
            if shared.generation.load(Ordering::SeqCst) != generation {
                return;
            }
            open_and_install_with(&shared, generation, || open(player_config(preview)));
        });
        Ok(())
    }

    /// Switches to `url` on the existing pipeline when possible: the demuxer is
    /// replaced, but the Media Foundation decoder and audio device are reused
    /// (flushed) when the stream layout/codec/setup data match. Falls back to a
    /// full reopen if the switch cannot be prepared.
    pub fn switch_source(&self, url: &str) -> Result<(), NativeError> {
        self.switch_source_with_headers(url, Vec::new())
    }

    pub fn switch_source_with_headers(
        &self,
        url: &str,
        headers: Vec<(String, String)>,
    ) -> Result<(), NativeError> {
        let generation = self.shared.generation.fetch_add(1, Ordering::SeqCst) + 1;
        self.shared.applied_generation.store(0, Ordering::SeqCst);
        *self.shared.error.lock().unwrap() = None;
        *self.last_pts.lock().unwrap() = None;
        let shared = self.shared.clone();
        let url = url.to_string();
        let preview = self.preview;
        std::thread::spawn(move || {
            let current = shared.player.lock().unwrap().clone();
            if let Some(player) = current {
                if shared.generation.load(Ordering::SeqCst) != generation {
                    return;
                }
                // The loopback decrypt proxy already decrypts samples and
                // rewrites the moov entry names, so try the plain demuxer first;
                // this avoids reading an 8 MiB head on every episode switch.
                // If an origin/proxy still exposes `encv`/`enca`, retry with
                // the rewriting reader.
                for rewrite in [false, true] {
                    if shared.generation.load(Ordering::SeqCst) != generation {
                        return;
                    }
                    let Ok((demuxer, seekable)) = switch_demuxer(&url, rewrite) else {
                        continue;
                    };
                    if shared.generation.load(Ordering::SeqCst) != generation {
                        return;
                    }
                    // Reconfiguring a Media Foundation decoder in place is the
                    // step that can stall on driver/GPU switches, especially
                    // when the codec or SPS changes. Only reuse the pipeline
                    // for an identical layout; otherwise drop it and reopen.
                    if !same_stream_layout(&player.streams(), demuxer.streams()) {
                        break;
                    }
                    let switched = {
                        let _serial = shared.switch_lock.lock().unwrap();
                        if shared.generation.load(Ordering::SeqCst) != generation {
                            return;
                        }
                        let autoplay = !shared.desired.lock().unwrap().paused;
                        player
                            .switch_demuxer_with_autoplay(demuxer, seekable, autoplay)
                            .is_ok()
                    };
                    if switched {
                        if shared.generation.load(Ordering::SeqCst) == generation {
                            shared
                                .applied_generation
                                .store(generation, Ordering::SeqCst);
                            // Re-apply a pause/play change made while switching.
                            if shared.desired.lock().unwrap().paused {
                                player.pause();
                            } else if matches!(player.state(), PlayerState::Paused) {
                                player.play();
                            }
                        }
                        eprintln!("[player] switched stream in place");
                        return;
                    }
                }
            }
            if shared.generation.load(Ordering::SeqCst) != generation {
                return;
            }
            eprintln!("[player] stream switch fell back to reopen");
            // Reopen after the old pipeline is gone. Media Foundation releases
            // its hardware decoder asynchronously; opening the next one first
            // (especially for HEVC) can make the driver stall.
            let old = {
                let mut slot = shared.player.lock().unwrap();
                // A newer switch may have installed a player while this thread
                // was preparing the fallback; never take that newer player.
                if shared.generation.load(Ordering::SeqCst) != generation {
                    return;
                }
                slot.take()
            };
            if let Some(old) = old {
                old.pause();
                let release_delay = if old
                    .streams()
                    .iter()
                    .any(|stream| stream.codec == alhazen_core::demux::Codec::Hevc)
                {
                    150
                } else {
                    45
                };
                let shared = shared.clone();
                let url = url.clone();
                let headers = headers.clone();
                std::thread::spawn(move || {
                    drop(old);
                    // Media Foundation releases hardware decoders async; HEVC
                    // needs the longer gap on some drivers, H.264 can reopen
                    // much sooner so auto-next has almost no visible pause.
                    std::thread::sleep(Duration::from_millis(release_delay));
                    if shared.generation.load(Ordering::SeqCst) != generation {
                        return;
                    }
                    open_and_install(&shared, &url, generation, preview, headers);
                });
                return;
            }
            open_and_install(&shared, &url, generation, preview, headers);
        });
        Ok(())
    }

    /// Resize the drawable video target (e.g. window resize/fullscreen). The
    /// texture name stays stable, so egui keeps using the same registered id.
    pub fn set_output_size(&self, width: i32, height: i32) -> bool {
        let width = width.clamp(320, 1920);
        let height = height.clamp(180, 1080);
        {
            let mut current = self.output_size.lock().unwrap();
            if *current == (width, height) {
                return false;
            }
            *current = (width, height);
        }
        unsafe {
            let gl = &self.gl;
            let previous = gl.get_parameter_i32(glow::FRAMEBUFFER_BINDING);
            gl.bind_texture(glow::TEXTURE_2D, Some(self.texture));
            gl.tex_image_2d(
                glow::TEXTURE_2D,
                0,
                glow::RGBA8 as i32,
                width,
                height,
                0,
                glow::BGRA,
                glow::UNSIGNED_BYTE,
                glow::PixelUnpackData::Slice(None),
            );
            gl.bind_framebuffer(glow::FRAMEBUFFER, Some(self.framebuffer));
            gl.framebuffer_texture_2d(
                glow::FRAMEBUFFER,
                glow::COLOR_ATTACHMENT0,
                glow::TEXTURE_2D,
                Some(self.texture),
                0,
            );
            gl.draw_buffers(&[glow::COLOR_ATTACHMENT0]);
            gl.read_buffer(glow::COLOR_ATTACHMENT0);
            gl.bind_framebuffer(
                glow::FRAMEBUFFER,
                if previous == 0 {
                    None
                } else {
                    Some(glow::NativeFramebuffer(
                        std::num::NonZeroU32::new_unchecked(previous as u32),
                    ))
                },
            );
        }
        // The resized texture no longer contains the last uploaded picture.
        *self.last_pts.lock().unwrap() = None;
        true
    }

    /// Call on the GL thread after stopping playback. Preserve the registered
    /// texture ID; the next frame restores the full output and source sizes.
    pub fn trim_idle_storage(&self) {
        if self.gl_released.load(Ordering::SeqCst) != 0 {
            return;
        }
        if *self.output_size.lock().unwrap() == (1, 1) {
            return;
        }
        let gl = &self.gl;
        unsafe {
            let previous = gl.get_parameter_i32(glow::TEXTURE_BINDING_2D);
            for (tex, internal, format) in [
                (self.texture, glow::RGBA8, glow::BGRA),
                (self.source_texture, glow::RGBA8, glow::BGRA),
                (self.y_texture, glow::R8, glow::RED),
                (self.uv_texture, glow::RG8, glow::RG),
            ] {
                gl.bind_texture(glow::TEXTURE_2D, Some(tex));
                gl.tex_image_2d(
                    glow::TEXTURE_2D,
                    0,
                    internal as i32,
                    1,
                    1,
                    0,
                    format,
                    glow::UNSIGNED_BYTE,
                    glow::PixelUnpackData::Slice(None),
                );
            }
            gl.bind_texture(
                glow::TEXTURE_2D,
                std::num::NonZeroU32::new(previous as u32).map(glow::NativeTexture),
            );
        }
        *self.output_size.lock().unwrap() = (1, 1);
        *self.source_size.lock().unwrap() = (0, 0);
        *self.yuv_size.lock().unwrap() = (0, 0);
        *self.last_pts.lock().unwrap() = None;
    }

    /// Deletes this player's GL objects. Call from the UI thread while eframe's
    /// GL context is current, after the player is detached from the screen;
    /// `Drop` cannot assume a current context.
    pub fn release_gl(&self) {
        if self.gl_released.swap(1, Ordering::SeqCst) != 0 {
            return;
        }
        unsafe {
            let gl = &self.gl;
            // The output texture is owned by egui's texture manager; freeing
            // its GL name here would leave a dangling registered id.
            gl.delete_framebuffer(self.framebuffer);
            gl.delete_texture(self.source_texture);
            gl.delete_framebuffer(self.source_framebuffer);
            gl.delete_texture(self.y_texture);
            gl.delete_texture(self.uv_texture);
            gl.delete_program(self.yuv_program);
            gl.delete_vertex_array(self.yuv_vao);
            gl.delete_buffer(self._yuv_vbo);
        }
    }

    pub fn stop(&self) -> Result<(), NativeError> {
        self.shared.generation.fetch_add(1, Ordering::SeqCst);
        self.shared.applied_generation.store(0, Ordering::SeqCst);
        *self.last_pts.lock().unwrap() = None;
        if let Some(player) = self.shared.player.lock().unwrap().take() {
            std::thread::spawn(move || drop(player));
        }
        Ok(())
    }

    /// Sets the play/pause intent for the next load/switch without restarting
    /// an already ended stream (calling `play()` on an ended player seeks the
    /// old episode back to zero, which makes automatic episode switches slow
    /// and noisy).
    pub fn set_desired_paused(&self, paused: bool) -> Result<(), NativeError> {
        self.shared.desired.lock().unwrap().paused = paused;
        Ok(())
    }

    pub fn pause(&self, paused: bool) -> Result<(), NativeError> {
        self.shared.desired.lock().unwrap().paused = paused;
        if let Some(player) = self.player() {
            if paused {
                player.pause();
            } else {
                player.play();
            }
        }
        Ok(())
    }

    pub fn seek(&self, seconds: f64) -> Result<(), NativeError> {
        if let Some(player) = self.player() {
            let seconds = if seconds.is_finite() {
                seconds.max(0.0)
            } else {
                0.0
            };
            // Seeking back to the same pts must still repaint that frame.
            *self.last_pts.lock().unwrap() = None;
            player.seek(Duration::from_secs_f64(seconds));
        }
        Ok(())
    }

    /// The app passes 0..=100.
    pub fn set_volume(&self, volume: f64) -> Result<(), NativeError> {
        let volume = (volume / 100.0).clamp(0.0, 1.0) as f32;
        self.shared.desired.lock().unwrap().volume = volume;
        if let Some(player) = self.player() {
            player.set_volume(volume);
        }
        Ok(())
    }

    pub fn set_mute(&self, muted: bool) -> Result<(), NativeError> {
        self.shared.desired.lock().unwrap().muted = muted;
        if let Some(player) = self.player() {
            player.set_muted(muted);
        }
        Ok(())
    }

    pub fn set_speed(&self, speed: f64) -> Result<(), NativeError> {
        let speed = if speed.is_finite() {
            speed.clamp(0.25, 5.0)
        } else {
            1.0
        };
        self.shared.desired.lock().unwrap().speed = speed;
        if let Some(player) = self.player() {
            player.set_speed(speed);
        }
        Ok(())
    }

    /// alhazen-core does not expose subtitle tracks yet; keep the switch so the
    /// player UI and settings stay source-compatible.
    pub fn set_subtitles(&self, _visible: bool) -> Result<(), NativeError> {
        Ok(())
    }

    /// Decoded picture size for the current stream (updated on switch).
    pub fn video_size(&self) -> Option<(u32, u32)> {
        self.player().and_then(|player| player.video_size())
    }

    /// Whether the currently switched stream has produced its first sample.
    pub fn stream_ready(&self) -> bool {
        let applied = self.shared.applied_generation.load(Ordering::SeqCst);
        let requested = self.shared.generation.load(Ordering::SeqCst);
        self.player().is_some_and(|player| {
            stream_generation_ready(
                applied,
                requested,
                player.generation(),
                player.ready_generation(),
            )
        })
    }

    pub fn state(&self) -> PlaybackState {
        let Some(player) = self.player() else {
            return PlaybackState {
                position: 0.0,
                duration: 0.0,
                paused: self.shared.desired.lock().unwrap().paused,
                eof: false,
                loading: true,
                buffering: false,
            };
        };
        let state = player.state();
        PlaybackState {
            position: player.position().as_secs_f64(),
            duration: player
                .duration()
                .map(|duration| duration.as_secs_f64())
                .unwrap_or(0.0),
            paused: matches!(state, PlayerState::Paused | PlayerState::Ended),
            eof: matches!(state, PlayerState::Ended),
            loading: matches!(state, PlayerState::Loading),
            buffering: matches!(state, PlayerState::Buffering),
        }
    }

    pub fn error(&self) -> Option<String> {
        self.shared.error.lock().unwrap().clone()
    }

    /// Terminal engine failure after a source was installed successfully.
    pub fn has_failed(&self) -> bool {
        self.player()
            .is_some_and(|player| player.state().is_error())
    }

    /// Returns the last open error once.
    pub fn take_error(&self) -> Option<String> {
        self.shared.error.lock().unwrap().take()
    }

    /// Upload the frame due now and scale it into the output texture. Must run
    /// with egui's GL context current. Returns whether a new frame landed.
    pub fn render(&self) -> bool {
        let Some(player) = self.player() else {
            return false;
        };
        if self.preview && matches!(player.state(), PlayerState::Ended) {
            // The feed loops: `play` on an ended, seekable player restarts at
            // zero. Drop the cached pts so the first new frame is uploaded.
            *self.last_pts.lock().unwrap() = None;
            player.play();
        }
        let Some(frame) = player.current_frame() else {
            return false;
        };
        let pts = frame.pts();
        {
            let mut last = self.last_pts.lock().unwrap();
            if *last == Some(pts) {
                return false;
            }
            *last = Some(pts);
        }
        match frame {
            VideoFrame::Bgra {
                width,
                height,
                bgra,
                ..
            } => {
                let (width, height) = (width as i32, height as i32);
                if width <= 0 || height <= 0 {
                    return false;
                }
                self.upload_bgra(width, height, &bgra);
                true
            }
            VideoFrame::Yuv(frame) => {
                let (width, height) = (frame.width as i32, frame.height as i32);
                if width <= 0 || height <= 0 {
                    return false;
                }
                let nv12 = frame.color.transfer == Transfer::Sdr
                    && frame.u8_planes().is_some_and(|planes| {
                        planes[2].is_empty()
                            && !planes[1].is_empty()
                            && planes[1].len()
                                >= (frame.width.div_ceil(2) * frame.height.div_ceil(2) * 2) as usize
                    });
                if nv12 {
                    self.render_nv12(&frame);
                    true
                } else if frame
                    .u8_planes()
                    .is_some_and(|planes| !planes[2].is_empty())
                {
                    // I420 or another planar layout: let alhazen tone map on
                    // the CPU. This is the rare fallback, not the hot path.
                    let mut bgra = Vec::new();
                    if frame_to_bgra(&frame, &mut bgra).is_err() {
                        return false;
                    }
                    self.upload_bgra(width, height, &bgra);
                    true
                } else {
                    false
                }
            }
        }
    }

    fn player(&self) -> Option<Arc<Player>> {
        self.shared.player.lock().unwrap().clone()
    }

    fn upload_bgra(&self, width: i32, height: i32, bgra: &[u8]) {
        let gl = &self.gl;
        unsafe {
            {
                let mut size = self.source_size.lock().unwrap();
                if *size != (width, height) {
                    gl.bind_texture(glow::TEXTURE_2D, Some(self.source_texture));
                    gl.tex_image_2d(
                        glow::TEXTURE_2D,
                        0,
                        glow::RGBA8 as i32,
                        width,
                        height,
                        0,
                        glow::BGRA,
                        glow::UNSIGNED_BYTE,
                        glow::PixelUnpackData::Slice(None),
                    );
                    *size = (width, height);
                }
            }
            gl.bind_texture(glow::TEXTURE_2D, Some(self.source_texture));
            gl.pixel_store_i32(glow::UNPACK_ALIGNMENT, 1);
            gl.tex_sub_image_2d(
                glow::TEXTURE_2D,
                0,
                0,
                0,
                width,
                height,
                glow::BGRA,
                glow::UNSIGNED_BYTE,
                glow::PixelUnpackData::Slice(Some(bgra)),
            );
        }
        self.blit_source(width, height);
    }

    fn render_nv12(&self, frame: &YuvFrame) {
        let Some(planes) = frame.u8_planes() else {
            return;
        };
        let width = frame.width as i32;
        let height = frame.height as i32;
        let (chroma_w, chroma_h) = frame.chroma_size();
        let (chroma_w, chroma_h) = (chroma_w.max(1) as i32, chroma_h.max(1) as i32);
        let (planes_w, planes_h) = (frame.width, frame.height);
        if planes[0].len() < (planes_w * planes_h) as usize
            || planes[1].len() < (chroma_w as u32 * chroma_h as u32 * 2) as usize
        {
            return;
        }
        let gl = &self.gl;
        unsafe {
            {
                let mut size = self.yuv_size.lock().unwrap();
                if *size != (planes_w, planes_h) {
                    self.alloc_plane(self.y_texture, width, height, glow::R8);
                    self.alloc_plane(self.uv_texture, chroma_w, chroma_h, glow::RG8);
                    *size = (planes_w, planes_h);
                }
            }
            self.upload_plane(
                self.y_texture,
                &planes[0],
                width,
                height,
                frame.strides[0],
                glow::RED,
            );
            self.upload_plane(
                self.uv_texture,
                &planes[1],
                chroma_w,
                chroma_h,
                frame.strides[1] / 2,
                glow::RG,
            );

            let (out_w, out_h) = *self.output_size.lock().unwrap();
            let source = (width as f64, height as f64);
            let (sx, sy, sw, sh, dx, dy, dw, dh) = frame_rect(source, (out_w, out_h), self.preview);
            let uv_offset = (sx as f32 / width as f32, sy as f32 / height as f32);
            let uv_scale = (sw as f32 / width as f32, sh as f32 / height as f32);

            let previous_fbo = gl.get_parameter_i32(glow::FRAMEBUFFER_BINDING);
            let mut previous_viewport = [0i32; 4];
            gl.get_parameter_i32_slice(glow::VIEWPORT, &mut previous_viewport);
            let previous_program = gl.get_parameter_i32(glow::CURRENT_PROGRAM);
            let previous_vao = gl.get_parameter_i32(glow::VERTEX_ARRAY_BINDING);
            let blend = gl.is_enabled(glow::BLEND);
            let scissor = gl.is_enabled(glow::SCISSOR_TEST);
            let depth = gl.is_enabled(glow::DEPTH_TEST);
            let cull = gl.is_enabled(glow::CULL_FACE);

            gl.bind_framebuffer(glow::FRAMEBUFFER, Some(self.framebuffer));
            gl.viewport(0, 0, out_w, out_h);
            // Keep the letterbox area transparent (as the BGRA path already
            // does) so the UI's ambient backdrop shows instead of a wide,
            // heavily cover-cropped blur of a portrait frame.
            gl.clear_color(0.0, 0.0, 0.0, if self.preview { 1.0 } else { 0.0 });
            gl.clear(glow::COLOR_BUFFER_BIT);
            gl.disable(glow::BLEND);
            gl.disable(glow::SCISSOR_TEST);
            gl.disable(glow::DEPTH_TEST);
            gl.disable(glow::CULL_FACE);
            gl.use_program(Some(self.yuv_program));
            gl.bind_vertex_array(Some(self.yuv_vao));
            gl.active_texture(glow::TEXTURE0);
            gl.bind_texture(glow::TEXTURE_2D, Some(self.y_texture));
            gl.active_texture(glow::TEXTURE1);
            gl.bind_texture(glow::TEXTURE_2D, Some(self.uv_texture));

            if let Some(location) = gl.get_uniform_location(self.yuv_program, "mode") {
                gl.uniform_1_i32(Some(&location), 0);
            }
            gl.viewport(dx, dy, dw, dh);
            self.set_nv12_uniforms(frame, uv_offset, uv_scale);
            gl.draw_arrays(glow::TRIANGLE_STRIP, 0, 4);
            gl.active_texture(glow::TEXTURE0);
            gl.bind_texture(glow::TEXTURE_2D, None);

            if previous_program != 0 {
                gl.use_program(Some(NativeProgram(std::num::NonZeroU32::new_unchecked(
                    previous_program as u32,
                ))));
            } else {
                gl.use_program(None);
            }
            if previous_vao != 0 {
                gl.bind_vertex_array(Some(NativeVertexArray(
                    std::num::NonZeroU32::new_unchecked(previous_vao as u32),
                )));
            } else {
                gl.bind_vertex_array(None);
            }
            gl.bind_framebuffer(
                glow::FRAMEBUFFER,
                if previous_fbo == 0 {
                    None
                } else {
                    Some(glow::NativeFramebuffer(
                        std::num::NonZeroU32::new_unchecked(previous_fbo as u32),
                    ))
                },
            );
            gl.viewport(
                previous_viewport[0],
                previous_viewport[1],
                previous_viewport[2],
                previous_viewport[3],
            );
            restore_capability(gl, glow::BLEND, blend);
            restore_capability(gl, glow::SCISSOR_TEST, scissor);
            restore_capability(gl, glow::DEPTH_TEST, depth);
            restore_capability(gl, glow::CULL_FACE, cull);
        }
    }

    unsafe fn alloc_plane(&self, texture: glow::Texture, width: i32, height: i32, internal: u32) {
        let gl = &self.gl;
        gl.bind_texture(glow::TEXTURE_2D, Some(texture));
        gl.tex_image_2d(
            glow::TEXTURE_2D,
            0,
            internal as i32,
            width,
            height,
            0,
            if internal == glow::RG8 {
                glow::RG
            } else {
                glow::RED
            },
            glow::UNSIGNED_BYTE,
            glow::PixelUnpackData::Slice(None),
        );
    }

    unsafe fn upload_plane(
        &self,
        texture: glow::Texture,
        data: &[u8],
        width: i32,
        height: i32,
        stride: usize,
        format: u32,
    ) {
        let gl = &self.gl;
        let needed = stride.saturating_mul(height as usize);
        let stride = if stride >= width as usize && data.len() >= needed {
            stride
        } else {
            width as usize
        };
        if data.len() < stride.saturating_mul(height as usize) {
            return;
        }
        gl.bind_texture(glow::TEXTURE_2D, Some(texture));
        gl.pixel_store_i32(glow::UNPACK_ALIGNMENT, 1);
        gl.pixel_store_i32(glow::UNPACK_ROW_LENGTH, stride as i32);
        gl.tex_sub_image_2d(
            glow::TEXTURE_2D,
            0,
            0,
            0,
            width,
            height,
            format,
            glow::UNSIGNED_BYTE,
            glow::PixelUnpackData::Slice(Some(data)),
        );
        gl.pixel_store_i32(glow::UNPACK_ROW_LENGTH, 0);
    }

    unsafe fn set_nv12_uniforms(
        &self,
        frame: &YuvFrame,
        uv_offset: (f32, f32),
        uv_scale: (f32, f32),
    ) {
        let gl = &self.gl;
        let (matrix, offset) = nv12_matrix(frame);
        if let Some(location) = gl.get_uniform_location(self.yuv_program, "y_tex") {
            gl.uniform_1_i32(Some(&location), 0);
        }
        if let Some(location) = gl.get_uniform_location(self.yuv_program, "uv_tex") {
            gl.uniform_1_i32(Some(&location), 1);
        }
        if let Some(location) = gl.get_uniform_location(self.yuv_program, "offset") {
            gl.uniform_3_f32(Some(&location), offset[0], offset[1], offset[2]);
        }
        if let Some(location) = gl.get_uniform_location(self.yuv_program, "yuv_matrix") {
            gl.uniform_matrix_3_f32_slice(Some(&location), false, &matrix);
        }
        if let Some(location) = gl.get_uniform_location(self.yuv_program, "uv_offset") {
            gl.uniform_2_f32(Some(&location), uv_offset.0, uv_offset.1);
        }
        if let Some(location) = gl.get_uniform_location(self.yuv_program, "uv_scale") {
            gl.uniform_2_f32(Some(&location), uv_scale.0, uv_scale.1);
        }
    }

    fn blit_source(&self, width: i32, height: i32) {
        let gl = &self.gl;
        unsafe {
            let previous_fbo = gl.get_parameter_i32(glow::FRAMEBUFFER_BINDING);
            let mut previous_viewport = [0i32; 4];
            gl.get_parameter_i32_slice(glow::VIEWPORT, &mut previous_viewport);
            let scissor = gl.is_enabled(glow::SCISSOR_TEST);
            gl.disable(glow::SCISSOR_TEST);
            let (out_w, out_h) = *self.output_size.lock().unwrap();
            let source = (width as f64, height as f64);
            let (sx, sy, sw, sh, dx, dy, dw, dh) = frame_rect(source, (out_w, out_h), self.preview);

            gl.bind_framebuffer(glow::READ_FRAMEBUFFER, Some(self.source_framebuffer));
            gl.bind_framebuffer(glow::DRAW_FRAMEBUFFER, Some(self.framebuffer));
            gl.read_buffer(glow::COLOR_ATTACHMENT0);
            gl.draw_buffers(&[glow::COLOR_ATTACHMENT0]);
            gl.viewport(0, 0, out_w, out_h);
            gl.clear_color(0.0, 0.0, 0.0, if self.preview { 1.0 } else { 0.0 });
            gl.clear(glow::COLOR_BUFFER_BIT);
            gl.blit_framebuffer(
                sx,
                sy,
                sx + sw,
                sy + sh,
                dx,
                dy,
                dx + dw,
                dy + dh,
                glow::COLOR_BUFFER_BIT,
                glow::LINEAR,
            );
            gl.bind_framebuffer(
                glow::FRAMEBUFFER,
                if previous_fbo == 0 {
                    None
                } else {
                    Some(glow::NativeFramebuffer(
                        std::num::NonZeroU32::new_unchecked(previous_fbo as u32),
                    ))
                },
            );
            gl.viewport(
                previous_viewport[0],
                previous_viewport[1],
                previous_viewport[2],
                previous_viewport[3],
            );
            restore_capability(gl, glow::SCISSOR_TEST, scissor);
        }
    }
}
impl Drop for NativePlayer {
    fn drop(&mut self) {
        let _ = self.stop();
    }
}

/// How a frame maps into the output. The app always shows the whole picture
/// (portrait short dramas were losing their top/bottom and corner captions to
/// cover crop), so non-preview output is contained; `preview` keeps the old
/// fill behaviour for callers that want it.
fn frame_rect(
    source: (f64, f64),
    output: (i32, i32),
    preview: bool,
) -> (i32, i32, i32, i32, i32, i32, i32, i32) {
    if preview {
        cover_rect(source, output)
    } else {
        fit_rect(source, output)
    }
}

/// Whole frame, centred, with the leftover space left transparent so the UI
/// can show its blurred atmosphere instead of black bars.
fn fit_rect(source: (f64, f64), output: (i32, i32)) -> (i32, i32, i32, i32, i32, i32, i32, i32) {
    let (sw, sh) = source;
    let (ow, oh) = (output.0.max(1), output.1.max(1));
    let scale = (ow as f64 / sw).min(oh as f64 / sh);
    let dw = (sw * scale).round().clamp(1.0, ow as f64) as i32;
    let dh = (sh * scale).round().clamp(1.0, oh as f64) as i32;
    let dx = (ow - dw) / 2;
    let dy = (oh - dh) / 2;
    (0, 0, sw as i32, sh as i32, dx, dy, dw, dh)
}

/// Source crop and destination rect for a cover (fill) blit.
fn cover_rect(source: (f64, f64), output: (i32, i32)) -> (i32, i32, i32, i32, i32, i32, i32, i32) {
    let (sw, sh) = source;
    let (ow, oh) = (output.0.max(1) as f64, output.1.max(1) as f64);
    let scale = (ow / sw).max(oh / sh);
    let crop_w = (ow / scale).ceil().clamp(1.0, sw);
    let crop_h = (oh / scale).ceil().clamp(1.0, sh);
    let sx = ((sw - crop_w) / 2.0).max(0.0) as i32;
    let sy = ((sh - crop_h) / 2.0).max(0.0) as i32;
    (
        sx,
        sy,
        crop_w as i32,
        crop_h as i32,
        0,
        0,
        output.0.max(1),
        output.1.max(1),
    )
}

/// YUV→RGB coefficients (column-major mat3) and sample offsets.
fn nv12_matrix(frame: &YuvFrame) -> ([f32; 9], [f32; 3]) {
    let limited = !frame.color.full_range;
    let (c0, c1, c2) = match (frame.color.matrix, limited) {
        (ColorMatrix::Bt601, true) => (
            [1.164, 1.164, 1.164],
            [0.0, -0.391, 2.018],
            [1.596, -0.813, 0.0],
        ),
        (ColorMatrix::Bt601, false) => (
            [1.0, 1.0, 1.0],
            [0.0, -0.344_136, 1.772],
            [1.402, -0.714_136, 0.0],
        ),
        (ColorMatrix::Bt2020, true) => (
            [1.164, 1.164, 1.164],
            [0.0, -0.187, 2.148],
            [1.678, -0.650, 0.0],
        ),
        (ColorMatrix::Bt2020, false) => (
            [1.0, 1.0, 1.0],
            [0.0, -0.164_553, 1.881_4],
            [1.474_6, -0.571_353, 0.0],
        ),
        (ColorMatrix::Bt709, true) => (
            [1.164, 1.164, 1.164],
            [0.0, -0.213, 2.112],
            [1.793, -0.533, 0.0],
        ),
        (ColorMatrix::Bt709, false) => (
            [1.0, 1.0, 1.0],
            [0.0, -0.187_32, 1.855_6],
            [1.574_8, -0.468_12, 0.0],
        ),
    };
    let offset = if limited {
        [16.0 / 255.0, 128.0 / 255.0, 128.0 / 255.0]
    } else {
        [0.0, 0.5, 0.5]
    };
    (
        [
            c0[0], c0[1], c0[2], c1[0], c1[1], c1[2], c2[0], c2[1], c2[2],
        ],
        offset,
    )
}

unsafe fn compile_shader(
    gl: &glow::Context,
    kind: u32,
    source: &str,
) -> Result<glow::Shader, NativeError> {
    let shader = gl
        .create_shader(kind)
        .map_err(|error| NativeError::Gl(error.to_string()))?;
    gl.shader_source(shader, source);
    gl.compile_shader(shader);
    if !gl.get_shader_compile_status(shader) {
        let log = gl.get_shader_info_log(shader);
        gl.delete_shader(shader);
        eprintln!("NV12 shader compile failed: {log}");
        return Err(NativeError::Gl(format!("shader compile: {log}")));
    }
    Ok(shader)
}

unsafe fn create_yuv_pipeline(
    gl: &glow::Context,
) -> Result<(glow::Program, glow::VertexArray, glow::Buffer), NativeError> {
    let vertex = compile_shader(
        gl,
        glow::VERTEX_SHADER,
        r#"#version 330 core
layout(location = 0) in vec2 a_pos;
layout(location = 1) in vec2 a_uv;
out vec2 v_uv;
void main() {
    v_uv = a_uv;
    gl_Position = vec4(a_pos, 0.0, 1.0);
}
"#,
    )?;
    let fragment = compile_shader(
        gl,
        glow::FRAGMENT_SHADER,
        r#"#version 330 core
uniform sampler2D y_tex;
uniform sampler2D uv_tex;
uniform vec3 offset;
uniform mat3 yuv_matrix;
uniform vec2 uv_offset;
uniform vec2 uv_scale;
uniform int mode;
uniform vec2 bg_uv_offset;
uniform vec2 bg_uv_scale;
uniform vec2 blur_step;
in vec2 v_uv;
out vec4 color;
void main() {
    if (mode == 1) {
        // Background: the same frame cover-cropped, slightly blurred and
        // dimmed, so letterbox areas follow the picture instead of being black.
        vec2 uv = bg_uv_offset + v_uv * bg_uv_scale;
        float y = 0.0;
        vec2 c = vec2(0.0);
        for (int i = -2; i <= 2; i++) {
            for (int j = -2; j <= 2; j++) {
                vec2 tap = uv + vec2(float(i), float(j)) * blur_step;
                y += texture(y_tex, tap).r;
                c += texture(uv_tex, tap).rg;
            }
        }
        y /= 25.0;
        c /= 25.0;
        vec3 yuv = vec3(y, c.r, c.g) - offset;
        vec3 rgb = (yuv_matrix * yuv) * 0.55;
        color = vec4(clamp(rgb, 0.0, 1.0), 1.0);
        return;
    }
    vec2 uv = uv_offset + v_uv * uv_scale;
    float y = texture(y_tex, uv).r;
    vec2 c = texture(uv_tex, uv).rg;
    vec3 yuv = vec3(y, c.r, c.g) - offset;
    vec3 rgb = yuv_matrix * yuv;
    color = vec4(clamp(rgb, 0.0, 1.0), 1.0);
}
"#,
    )?;
    let program = gl
        .create_program()
        .map_err(|error| NativeError::Gl(error.to_string()))?;
    gl.attach_shader(program, vertex);
    gl.attach_shader(program, fragment);
    gl.link_program(program);
    gl.detach_shader(program, vertex);
    gl.detach_shader(program, fragment);
    gl.delete_shader(vertex);
    gl.delete_shader(fragment);
    if !gl.get_program_link_status(program) {
        let log = gl.get_program_info_log(program);
        gl.delete_program(program);
        eprintln!("NV12 program link failed: {log}");
        return Err(NativeError::Gl(format!("program link: {log}")));
    }

    let vao = gl
        .create_vertex_array()
        .map_err(|error| NativeError::Gl(error.to_string()))?;
    let vbo = gl
        .create_buffer()
        .map_err(|error| NativeError::Gl(error.to_string()))?;
    gl.bind_vertex_array(Some(vao));
    gl.bind_buffer(glow::ARRAY_BUFFER, Some(vbo));
    let vertices: [f32; 16] = [
        -1.0, -1.0, 0.0, 0.0, 1.0, -1.0, 1.0, 0.0, -1.0, 1.0, 0.0, 1.0, 1.0, 1.0, 1.0, 1.0,
    ];
    gl.buffer_data_u8_slice(
        glow::ARRAY_BUFFER,
        std::slice::from_raw_parts(
            vertices.as_ptr() as *const u8,
            std::mem::size_of_val(&vertices),
        ),
        glow::STATIC_DRAW,
    );
    gl.enable_vertex_attrib_array(0);
    gl.vertex_attrib_pointer_f32(0, 2, glow::FLOAT, false, 16, 0);
    gl.enable_vertex_attrib_array(1);
    gl.vertex_attrib_pointer_f32(1, 2, glow::FLOAT, false, 16, 8);
    gl.bind_vertex_array(None);
    gl.bind_buffer(glow::ARRAY_BUFFER, None);
    Ok((program, vao, vbo))
}

unsafe fn create_plane_texture(
    gl: &glow::Context,
    width: i32,
    height: i32,
    internal: u32,
    format: u32,
) -> Result<glow::Texture, NativeError> {
    let texture = gl
        .create_texture()
        .map_err(|error| NativeError::Gl(error.to_string()))?;
    gl.bind_texture(glow::TEXTURE_2D, Some(texture));
    gl.tex_parameter_i32(
        glow::TEXTURE_2D,
        glow::TEXTURE_MIN_FILTER,
        glow::LINEAR as i32,
    );
    gl.tex_parameter_i32(
        glow::TEXTURE_2D,
        glow::TEXTURE_MAG_FILTER,
        glow::LINEAR as i32,
    );
    gl.tex_parameter_i32(
        glow::TEXTURE_2D,
        glow::TEXTURE_WRAP_S,
        glow::CLAMP_TO_EDGE as i32,
    );
    gl.tex_parameter_i32(
        glow::TEXTURE_2D,
        glow::TEXTURE_WRAP_T,
        glow::CLAMP_TO_EDGE as i32,
    );
    gl.tex_image_2d(
        glow::TEXTURE_2D,
        0,
        internal as i32,
        width,
        height,
        0,
        format,
        glow::UNSIGNED_BYTE,
        glow::PixelUnpackData::Slice(None),
    );
    Ok(texture)
}

unsafe fn restore_capability(gl: &glow::Context, cap: u32, enabled: bool) {
    if enabled {
        gl.enable(cap);
    } else {
        gl.disable(cap);
    }
}

unsafe fn create_target(
    gl: &glow::Context,
    width: i32,
    height: i32,
) -> Result<(glow::Texture, glow::Framebuffer), NativeError> {
    let texture = gl
        .create_texture()
        .map_err(|error| NativeError::Gl(error.to_string()))?;
    gl.bind_texture(glow::TEXTURE_2D, Some(texture));
    gl.tex_parameter_i32(
        glow::TEXTURE_2D,
        glow::TEXTURE_MIN_FILTER,
        glow::LINEAR as i32,
    );
    gl.tex_parameter_i32(
        glow::TEXTURE_2D,
        glow::TEXTURE_MAG_FILTER,
        glow::LINEAR as i32,
    );
    gl.tex_parameter_i32(
        glow::TEXTURE_2D,
        glow::TEXTURE_WRAP_S,
        glow::CLAMP_TO_EDGE as i32,
    );
    gl.tex_parameter_i32(
        glow::TEXTURE_2D,
        glow::TEXTURE_WRAP_T,
        glow::CLAMP_TO_EDGE as i32,
    );
    gl.tex_image_2d(
        glow::TEXTURE_2D,
        0,
        glow::RGBA8 as i32,
        width,
        height,
        0,
        glow::BGRA,
        glow::UNSIGNED_BYTE,
        glow::PixelUnpackData::Slice(None),
    );
    let framebuffer = gl
        .create_framebuffer()
        .map_err(|error| NativeError::Gl(error.to_string()))?;
    gl.bind_framebuffer(glow::FRAMEBUFFER, Some(framebuffer));
    gl.framebuffer_texture_2d(
        glow::FRAMEBUFFER,
        glow::COLOR_ATTACHMENT0,
        glow::TEXTURE_2D,
        Some(texture),
        0,
    );
    gl.draw_buffers(&[glow::COLOR_ATTACHMENT0]);
    gl.read_buffer(glow::COLOR_ATTACHMENT0);
    let status = gl.check_framebuffer_status(glow::FRAMEBUFFER);
    gl.bind_framebuffer(glow::FRAMEBUFFER, None);
    if status != glow::FRAMEBUFFER_COMPLETE {
        return Err(NativeError::Gl(format!(
            "framebuffer incomplete: 0x{status:x}"
        )));
    }
    Ok((texture, framebuffer))
}

/// Open a URL. Hongguo's server-side decryption leaves the sample entries named
/// `encv`/`enca` while the samples themselves are clear; alhazen's demuxer (via
/// re_mp4) only knows clear entries, so retry with a reader that renames those
/// entries in the `moov` window. A genuinely encrypted stream fails both paths
/// and is handled by the app's DecryptServer before it reaches this backend.
fn player_config(preview: bool) -> PlayerConfig {
    PlayerConfig {
        frame_formats: vec![FrameFormat::Yuv, FrameFormat::Bgra],
        autoplay: false,
        prefer_hardware: true,
        auto_fallback: false,
        frame_queue_len: if preview { 2 } else { 3 },
        packet_queue_len: if preview { 32 } else { 48 },
        audio_output: AudioOutputConfig::Default,
        max_output_size: None,
        ..PlayerConfig::default()
    }
}

fn stream_generation_ready(
    applied_generation: u64,
    requested_generation: u64,
    player_generation: u64,
    ready_generation: u64,
) -> bool {
    applied_generation == requested_generation && ready_generation == player_generation
}

/// Opens `url` on the current generation and installs it as the active player.
fn open_and_install(
    shared: &Arc<Shared>,
    url: &str,
    generation: u64,
    preview: bool,
    headers: Vec<(String, String)>,
) {
    open_and_install_with(shared, generation, || {
        let mut config = player_config(preview);
        config.http_headers = headers;
        open_player(url, config)
    });
}

fn open_and_install_with(
    shared: &Arc<Shared>,
    generation: u64,
    open: impl FnOnce() -> Result<Player, String>,
) {
    let player = match open() {
        Ok(player) => player,
        Err(error) => {
            if shared.generation.load(Ordering::SeqCst) == generation {
                *shared.error.lock().unwrap() = Some(error);
            }
            return;
        }
    };
    let player = Arc::new(player);
    {
        let mut slot = shared.player.lock().unwrap();
        if shared.generation.load(Ordering::SeqCst) != generation {
            return;
        }
        *slot = Some(player.clone());
        shared
            .applied_generation
            .store(generation, Ordering::SeqCst);
    }
    // Read the latest desired state after installing the player so a pause,
    // volume or speed change made while the stream was opening is not lost.
    let desired = *shared.desired.lock().unwrap();
    player.set_volume(desired.volume);
    player.set_muted(desired.muted);
    player.set_speed(desired.speed);
    if desired.paused {
        player.pause();
    } else {
        player.play();
    }
}

/// Builds a demuxer for a stream switch. With `rewrite`, the MP4 head is run
/// through the same `encv`/`enca` rewriter used by the initial open.
fn same_stream_layout(old: &[StreamInfo], new: &[StreamInfo]) -> bool {
    if old.len() != new.len() {
        return false;
    }
    for kind in [StreamKind::Video, StreamKind::Audio] {
        let old = old.iter().find(|stream| stream.kind == kind);
        let new = new.iter().find(|stream| stream.kind == kind);
        match (old, new) {
            (None, None) => {}
            (Some(old), Some(new))
                if old.codec == new.codec
                    && old.width == new.width
                    && old.height == new.height
                    && old.extradata == new.extradata
                    && old.sample_rate == new.sample_rate
                    && old.channels == new.channels => {}
            _ => return false,
        }
    }
    true
}

fn switch_demuxer(url: &str, rewrite: bool) -> Result<(Box<dyn Demuxer>, bool), String> {
    let source: Box<dyn EngineSource> = match Source::parse(url)
        .map_err(|error| error.to_string())?
    {
        Source::Http(url) => Box::new(HttpSource::open(url).map_err(|error| error.to_string())?),
        Source::File(path) => Box::new(FileSource::open(path).map_err(|error| error.to_string())?),
        Source::Adaptive(_) => return Err("adaptive streams cannot switch in place".to_string()),
    };
    let seekable = source.is_seekable();
    if rewrite {
        let Some(source) = RewritingSource::new(source) else {
            return Err("stream needs no entry rewrite".to_string());
        };
        let demuxer = Mp4Demuxer::open(Box::new(source)).map_err(|error| error.to_string())?;
        Ok((Box::new(demuxer), seekable))
    } else {
        let demuxer = Mp4Demuxer::open(source).map_err(|error| error.to_string())?;
        Ok((Box::new(demuxer), seekable))
    }
}

fn open_player(url: &str, config: PlayerConfig) -> Result<Player, String> {
    let source = Source::parse(url).map_err(|error| error.to_string())?;
    if matches!(source, Source::Adaptive(_)) {
        return Player::open(source, config).map_err(|error| error.to_string());
    }
    let retry = source.clone();
    let first = match Player::open(source, config.clone()) {
        Ok(player) => return Ok(player),
        Err(error) => error,
    };
    // Only an entry-format failure can be fixed by renaming `encv`/`enca`.
    // Retrying a network/HTTP error would just double the timeout.
    if !matches!(
        &first,
        alhazen_core::Error::UnsupportedCodec { .. }
            | alhazen_core::Error::UnsupportedContainer
            | alhazen_core::Error::Demux(_)
            | alhazen_core::Error::Decode(_)
    ) {
        return Err(first.to_string());
    }
    let rewritten = match retry {
        Source::Http(url) => HttpSource::open(url)
            .ok()
            .and_then(|source| RewritingSource::new(Box::new(source))),
        Source::File(path) => FileSource::open(path)
            .ok()
            .and_then(|source| RewritingSource::new(Box::new(source))),
        Source::Adaptive(_) => None,
    };
    let Some(source) = rewritten else {
        return Err(first.to_string());
    };
    let demuxer =
        Mp4Demuxer::open(Box::new(source)).map_err(|error| format!("{first}; {error}"))?;
    Player::open_with_demuxer(Box::new(demuxer), true, config)
        .map_err(|error| format!("{first}; {error}"))
}

/// A `MediaSource` over an MP4 whose `moov` still carries `encv`/`enca` names.
/// Reads inside the (rewritten) head come from memory; the rest is delegated.
struct RewritingSource {
    inner: Box<dyn EngineSource>,
    head: Vec<u8>,
    pos: u64,
}

impl RewritingSource {
    fn new(mut inner: Box<dyn EngineSource>) -> Option<Self> {
        const PROBE: usize = 8 << 20;
        let len = inner.byte_len().unwrap_or(0);
        let want = if len > 0 {
            (len.min(PROBE as u64)) as usize
        } else {
            PROBE
        };
        inner.seek(SeekFrom::Start(0)).ok()?;
        let mut head = vec![0u8; want];
        let mut filled = 0;
        while filled < want {
            match inner.read(&mut head[filled..]) {
                Ok(0) => break,
                Ok(count) => filled += count,
                Err(error) if error.kind() == io::ErrorKind::Interrupted => continue,
                Err(_) => break,
            }
        }
        head.truncate(filled);
        if !rewrite_encrypted_entries(&mut head) {
            return None;
        }
        inner.seek(SeekFrom::Start(0)).ok()?;
        Some(Self {
            inner,
            head,
            pos: 0,
        })
    }
}

impl Read for RewritingSource {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        if buf.is_empty() {
            return Ok(0);
        }
        let head_len = self.head.len() as u64;
        if self.pos < head_len {
            let start = self.pos as usize;
            let count = buf.len().min(self.head.len() - start);
            buf[..count].copy_from_slice(&self.head[start..start + count]);
            self.pos += count as u64;
            return Ok(count);
        }
        self.inner.seek(SeekFrom::Start(self.pos))?;
        let count = self.inner.read(buf)?;
        self.pos += count as u64;
        Ok(count)
    }
}

impl Seek for RewritingSource {
    fn seek(&mut self, from: SeekFrom) -> io::Result<u64> {
        let target = match from {
            SeekFrom::Start(value) => value as i128,
            SeekFrom::Current(delta) => self.pos as i128 + delta as i128,
            SeekFrom::End(delta) => self.byte_len().unwrap_or(0) as i128 + delta as i128,
        };
        if target < 0 {
            return Err(io::Error::new(io::ErrorKind::InvalidInput, "negative seek"));
        }
        self.pos = target as u64;
        Ok(self.pos)
    }
}

impl EngineSource for RewritingSource {
    fn byte_len(&self) -> Option<u64> {
        self.inner.byte_len()
    }

    fn is_seekable(&self) -> bool {
        self.inner.is_seekable()
    }

    fn is_live(&self) -> bool {
        self.inner.is_live()
    }

    fn description(&self) -> String {
        format!("rewritten {}", self.inner.description())
    }

    fn is_local(&self) -> bool {
        self.inner.is_local()
    }
}

/// Rename `encv`/`enca` sample entries to the codec in their `frma` box. Only
/// the `moov` box is touched; sample bytes are left alone (they are clear in
/// server-decrypted streams).
fn rewrite_encrypted_entries(data: &mut [u8]) -> bool {
    let Some((start, end)) = moov_span(data) else {
        return false;
    };
    let mut changed = false;
    for kind in [b"encv", b"enca"] {
        let mut cursor = start;
        while cursor + 4 <= end {
            let Some(offset) = find_bytes(&data[cursor..end], kind) else {
                break;
            };
            let at = cursor + offset;
            let window_end = (at + 4096).min(end);
            if let Some(format) = find_frma(&data[at..window_end]) {
                data[at..at + 4].copy_from_slice(&format);
                changed = true;
            }
            cursor = at + 4;
        }
    }
    changed
}

fn moov_span(data: &[u8]) -> Option<(usize, usize)> {
    let mut at = 0usize;
    while at.checked_add(8)? <= data.len() {
        let size32 = u32::from_be_bytes(data[at..at + 4].try_into().ok()?);
        let (size, header) = if size32 == 1 {
            if at.checked_add(16)? > data.len() {
                return None;
            }
            let size = u64::from_be_bytes(data[at + 8..at + 16].try_into().ok()?);
            (usize::try_from(size).ok()?, 16usize)
        } else if size32 == 0 {
            (data.len() - at, 8usize)
        } else {
            (size32 as usize, 8usize)
        };
        if size < header {
            return None;
        }
        let end = at.checked_add(size)?.min(data.len());
        if &data[at + 4..at + 8] == b"moov" {
            return Some((at, end));
        }
        if end <= at {
            return None;
        }
        at = end;
    }
    None
}

fn find_frma(data: &[u8]) -> Option<[u8; 4]> {
    let at = find_bytes(data, b"frma")?;
    let value = data.get(at + 4..at + 8)?;
    Some([value[0], value[1], value[2], value[3]])
}

fn find_bytes(haystack: &[u8], needle: &[u8; 4]) -> Option<usize> {
    haystack
        .windows(4)
        .position(|window| window == needle.as_slice())
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Set `FP_TEST_MEDIA` to a server-decrypted Hongguo MP4 (clear samples,
    /// `encv` sample entry) to exercise the rewrite fallback.
    #[test]
    fn opens_server_decrypted_encv_asset() {
        let Ok(path) = std::env::var("FP_TEST_MEDIA") else {
            return;
        };
        let config = PlayerConfig {
            frame_formats: vec![FrameFormat::Bgra],
            autoplay: false,
            prefer_hardware: true,
            auto_fallback: false,
            audio_output: AudioOutputConfig::Disabled,
            ..PlayerConfig::default()
        };
        let player = open_player(&path, config).expect("open server-decrypted asset");
        assert!(player.video_size().is_some());
        player.play();
        std::thread::sleep(Duration::from_millis(800));
        assert!(player.current_frame().is_some(), "no frame decoded");
    }
}

#[cfg(test)]
mod smoke_tests {
    use super::*;

    #[test]
    fn plays_local_fixture() {
        let path =
            std::path::PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("tests/fixtures/test.mp4");
        let config = PlayerConfig {
            frame_formats: vec![FrameFormat::Bgra],
            autoplay: false,
            prefer_hardware: true,
            auto_fallback: false,
            audio_output: AudioOutputConfig::Disabled,
            ..PlayerConfig::default()
        };
        let player = open_player(&path.to_string_lossy(), config).expect("open fixture");
        assert!(player.video_size().is_some());
        player.play();
        let deadline = std::time::Instant::now() + Duration::from_secs(5);
        while std::time::Instant::now() < deadline {
            if player.current_frame().is_some() {
                break;
            }
            std::thread::sleep(Duration::from_millis(20));
        }
        assert!(player.current_frame().is_some(), "no decoded frame");
        player.seek(Duration::from_secs(1));
        std::thread::sleep(Duration::from_millis(300));
    }

    #[test]
    fn player_keeps_full_frame_for_wide_mismatch() {
        // 4:3 in a 16:9 output: contain, centred, source uncropped.
        let (sx, sy, sw, sh, dx, dy, dw, dh) = frame_rect((320.0, 240.0), (1280, 720), false);
        assert_eq!((sx, sy, sw, sh), (0, 0, 320, 240));
        assert!(dw < 1280 && dh == 720);
        assert!(dx > 0 && dy == 0);
    }

    #[test]
    fn player_contains_close_aspects_too() {
        // 16:9 in a 16:9 output: contain is identical to cover (full frame).
        let (_, _, sw, sh, _, _, dw, dh) = frame_rect((1920.0, 1080.0), (1280, 720), false);
        assert_eq!((sw, sh, dw, dh), (1920, 1080, 1280, 720));
    }

    #[test]
    fn preview_always_covers() {
        let (_, _, _, _, _, _, dw, dh) = frame_rect((320.0, 240.0), (1280, 720), true);
        assert_eq!((dw, dh), (1280, 720));
    }

    #[test]
    fn switches_demuxer_without_reopening_the_pipeline() {
        let path =
            std::path::PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("tests/fixtures/test.mp4");
        let config = PlayerConfig {
            frame_formats: vec![FrameFormat::Bgra],
            autoplay: false,
            prefer_hardware: true,
            auto_fallback: false,
            audio_output: AudioOutputConfig::Disabled,
            ..PlayerConfig::default()
        };
        let player = open_player(&path.to_string_lossy(), config).expect("open fixture");
        player.play();
        let deadline = std::time::Instant::now() + Duration::from_secs(5);
        while std::time::Instant::now() < deadline && player.current_frame().is_none() {
            std::thread::sleep(Duration::from_millis(20));
        }
        assert!(player.current_frame().is_some(), "no frame before switch");

        let source = FileSource::open(&path).expect("reopen fixture source");
        let demuxer = Mp4Demuxer::open(Box::new(source)).expect("open fixture demuxer");
        player
            .switch_demuxer(Box::new(demuxer), true)
            .expect("switch in place");
        assert!(!player.state().is_error());
        assert!(player.video_size().is_some());
        std::thread::sleep(Duration::from_millis(700));
        assert!(
            player.position() < Duration::from_secs(2),
            "position did not restart: {:?}",
            player.position()
        );
        let deadline = std::time::Instant::now() + Duration::from_secs(5);
        while std::time::Instant::now() < deadline {
            if player.current_frame().is_some() {
                break;
            }
            std::thread::sleep(Duration::from_millis(20));
        }
    }

    #[test]
    fn switches_demuxer_with_autoplay_after_ended() {
        let path =
            std::path::PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("tests/fixtures/test.mp4");
        let config = PlayerConfig {
            frame_formats: vec![FrameFormat::Bgra],
            autoplay: false,
            prefer_hardware: true,
            auto_fallback: false,
            audio_output: AudioOutputConfig::Disabled,
            ..PlayerConfig::default()
        };
        let player = open_player(&path.to_string_lossy(), config).expect("open fixture");
        player.play();
        let deadline = std::time::Instant::now() + Duration::from_secs(5);
        while std::time::Instant::now() < deadline && player.current_frame().is_none() {
            std::thread::sleep(Duration::from_millis(20));
        }
        let duration = player.duration().unwrap_or(Duration::from_secs(2));
        player.seek(duration.saturating_sub(Duration::from_millis(80)));
        let deadline = std::time::Instant::now() + Duration::from_secs(6);
        while std::time::Instant::now() < deadline {
            let _ = player.current_frame();
            if matches!(player.state(), alhazen_core::PlayerState::Ended) {
                break;
            }
            std::thread::sleep(Duration::from_millis(15));
        }
        assert!(
            matches!(player.state(), alhazen_core::PlayerState::Ended),
            "fixture did not end"
        );
        let source = FileSource::open(&path).expect("reopen fixture source");
        let demuxer = Mp4Demuxer::open(Box::new(source)).expect("open fixture demuxer");
        player
            .switch_demuxer_with_autoplay(Box::new(demuxer), true, true)
            .expect("switch after ended");
        let deadline = std::time::Instant::now() + Duration::from_secs(6);
        while std::time::Instant::now() < deadline
            && !matches!(player.state(), alhazen_core::PlayerState::Playing)
        {
            let _ = player.current_frame();
            std::thread::sleep(Duration::from_millis(15));
        }
        assert!(
            matches!(player.state(), alhazen_core::PlayerState::Playing),
            "switched stream did not start playing: {:?}",
            player.state()
        );
    }
}

#[cfg(test)]
mod rewrite_tests {
    use super::*;

    #[test]
    fn renames_encrypted_sample_entries_in_moov() {
        let mut payload = Vec::new();
        payload.extend_from_slice(b"encv");
        payload.extend_from_slice(&[0u8; 40]);
        payload.extend_from_slice(b"frma");
        payload.extend_from_slice(b"hvc1");
        payload.extend_from_slice(b"enca");
        payload.extend_from_slice(&[0u8; 24]);
        payload.extend_from_slice(b"frma");
        payload.extend_from_slice(b"mp4a");
        let mut data = Vec::new();
        data.extend_from_slice(&((payload.len() as u32 + 8).to_be_bytes()));
        data.extend_from_slice(b"moov");
        data.extend_from_slice(&payload);
        assert!(rewrite_encrypted_entries(&mut data));
        assert!(find_bytes(&data, b"hvc1").is_some());
        assert!(find_bytes(&data, b"mp4a").is_some());
        assert!(find_bytes(&data, b"encv").is_none());
        assert!(find_bytes(&data, b"enca").is_none());
    }

    #[test]
    fn moov_span_handles_64_bit_top_level_boxes() {
        // A large mdat before moov uses the 64-bit (`size == 1`) box header.
        let mut data = Vec::new();
        data.extend_from_slice(&1u32.to_be_bytes());
        data.extend_from_slice(b"mdat");
        data.extend_from_slice(&(16u64 + 4).to_be_bytes());
        data.extend_from_slice(b"data");
        let moov_start = data.len();
        data.extend_from_slice(&(8u32 + 4).to_be_bytes());
        data.extend_from_slice(b"moov");
        data.extend_from_slice(b"body");
        assert_eq!(moov_span(&data), Some((moov_start, data.len())));
    }
}

#[cfg(test)]
mod stream_generation_tests {
    use super::stream_generation_ready;

    #[test]
    fn stale_player_is_not_ready_for_a_pending_switch() {
        // Before switch_source's worker touches the old player, its own
        // generation/ready pair still matches (Ended stream) while the new
        // requested generation is only recorded on the wrapper.
        assert!(!stream_generation_ready(0, 2, 1, 1));
        // Switch applied, but the new stream has not produced its first frame.
        assert!(!stream_generation_ready(2, 2, 2, 1));
        assert!(stream_generation_ready(2, 2, 2, 2));
    }
}

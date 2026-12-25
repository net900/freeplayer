//! Decode probe for the native (Media Foundation / alhazen-core) backend.
//!
//! ```text
//! cargo run -p fp-playback --example native_probe -- <url-or-file> [seconds]
//! ```

use std::io::Write as _;
use std::time::{Duration, Instant};

use alhazen_core::{Player, PlayerConfig, PlayerEvent, PlayerState, Source, VideoFrame};
use fp_media::DecryptServer;

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let args: Vec<String> = std::env::args().collect();
    let mut seconds = 6.0;
    let mut runtime = None;
    let mut server = None;
    let url = if args.get(1).map(String::as_str) == Some("--cenc") {
        let url = args.get(2).ok_or("--cenc needs <url> <key>")?;
        let key = args.get(3).ok_or("--cenc needs <url> <key>")?;
        seconds = args
            .get(4)
            .and_then(|value| value.parse().ok())
            .unwrap_or(seconds);
        let rt = tokio::runtime::Runtime::new()?;
        let decrypt = rt.block_on(DecryptServer::start())?;
        let proxy = rt.block_on(decrypt.register(url, key))?;
        println!("decrypt proxy: {proxy}");
        runtime = Some(rt);
        server = Some(decrypt);
        proxy
    } else {
        let url = args
            .get(1)
            .ok_or("usage: native_probe <url-or-file> [seconds] | --cenc <url> <key> [seconds]")?
            .clone();
        seconds = args
            .get(2)
            .and_then(|value| value.parse().ok())
            .unwrap_or(seconds);
        url
    };
    let _keep = (&runtime, &server);

    let mut config = PlayerConfig {
        max_output_size: Some((1280, 720)),
        prefer_hardware: true,
        autoplay: false,
        ..PlayerConfig::default()
    };
    config.frame_formats = vec![alhazen_core::FrameFormat::Bgra];

    let opened = Instant::now();
    let player = Player::open(Source::parse(&url)?, config)?;
    player.set_volume(0.0);
    player.set_muted(true);
    let events = player.events();
    let duration = player.duration();
    println!(
        "open: {:?} in {:?}, video={:?} audio={} seekable={}",
        duration,
        opened.elapsed(),
        player.video_size(),
        player.has_audio(),
        player.is_seekable()
    );

    player.play();
    let started = Instant::now();
    let mut frames = 0u64;
    let mut last_pts = Duration::ZERO;
    let mut saved = false;
    let run_for = Duration::from_secs_f64(seconds);
    while started.elapsed() < run_for {
        for event in events.try_iter() {
            match event {
                PlayerEvent::Warning(message) => println!("warning: {message}"),
                PlayerEvent::Error(error) => println!("error: {error}"),
                PlayerEvent::StateChanged(state) => println!("state: {state:?}"),
                PlayerEvent::Ended => println!("ended"),
                other => println!("event: {other:?}"),
            }
        }
        if let Some(frame) = player.current_frame() {
            let pts = frame.pts();
            if pts != last_pts {
                last_pts = pts;
                frames += 1;
            }
            if !saved {
                if let VideoFrame::Bgra {
                    width,
                    height,
                    bgra,
                    ..
                } = &frame
                {
                    let path = std::env::temp_dir().join("fp-native-probe.ppm");
                    let mut out = std::io::BufWriter::new(std::fs::File::create(&path)?);
                    write!(out, "P6\n{width} {height}\n255\n")?;
                    let mut rgb = Vec::with_capacity(bgra.len() / 4 * 3);
                    for pixel in bgra.as_chunks::<4>().0 {
                        rgb.extend_from_slice(&[pixel[2], pixel[1], pixel[0]]);
                    }
                    out.write_all(&rgb)?;
                    out.flush()?;
                    println!("first frame {width}x{height} pts={pts:?} -> {path:?}");
                    saved = true;
                }
            }
        }
        std::thread::sleep(Duration::from_millis(8));
    }

    let stats = player.stats();
    let state = player.state();
    println!(
        "run: frames={frames} last_pts={last_pts:?} pos={:?} state={state:?} backend={:?} conversion={} dropped={} hdr={:?}",
        player.position(),
        stats.video_backend,
        stats.conversion,
        stats.frames_dropped,
        stats.hdr
    );

    if player.is_seekable() {
        let target = Duration::from_secs(10);
        player.seek(target);
        std::thread::sleep(Duration::from_millis(1500));
        let mut frame_after_seek = false;
        for _ in 0..200 {
            if let Some(frame) = player.current_frame() {
                if frame.pts() >= Duration::from_secs(9) {
                    frame_after_seek = true;
                    break;
                }
            }
            std::thread::sleep(Duration::from_millis(10));
        }
        println!(
            "seek 10s: pos={:?} frame_after_seek={frame_after_seek} state={:?}",
            player.position(),
            player.state()
        );
    }

    if matches!(player.state(), PlayerState::Error(_)) {
        return Err("playback error".into());
    }
    drop(player);
    Ok(())
}

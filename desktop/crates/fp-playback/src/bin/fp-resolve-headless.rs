//! Explicit, fixture-only consumer of the Windows resolve ABI. This binary
//! does not initialize fp-app, run a gateway, or play any network URL.

#[cfg(any(windows, test))]
mod fixture {
    use std::ffi::c_int;

    use fp_protocol::DirectMediaUrl;
    use serde::de::{value::MapAccessDeserializer, MapAccess, Visitor};
    use serde::{Deserialize, Deserializer};
    use thiserror::Error;
    use url::Url;

    const ABI_VERSION: u32 = 1;
    const OUTPUT_CAP: c_int = 65_536;
    const CONFIG: &[u8] = br#"{"mode":"fixture"}"#;
    const SOURCE: &str = "direct-v2-pilot";
    const ITEM: &str = "demo-series";
    const EPISODE: &str = "demo-1";
    const FIXTURE_URL: &str = "https://direct-fixture.invalid/media/fixture.mp4";

    type Version = unsafe extern "C" fn() -> u32;
    type Open = unsafe extern "C" fn(*const u8, c_int, *mut u64) -> c_int;
    type Play = unsafe extern "C" fn(u64, *const u8, c_int, *mut u8, c_int, *mut c_int) -> c_int;
    type Close = unsafe extern "C" fn(u64) -> c_int;

    pub struct Abi {
        version: Version,
        open: Open,
        play: Play,
        close: Close,
    }

    #[derive(Debug, Error, PartialEq, Eq)]
    pub enum ResolveError {
        #[error("expected resolve ABI version 1, got {0}")]
        Version(u32),
        #[error("fixture session could not be opened (status {0})")]
        Open(c_int),
        #[error("fixture session was opened without a valid handle")]
        Handle,
        #[error("resolve response exceeds the fixed output buffer")]
        OutputTooSmall,
        #[error("fixture resolution failed (status {0})")]
        Play(c_int),
        #[error("fixture session could not be closed (status {0})")]
        Close(c_int),
        #[error("resolve ABI returned an invalid response length")]
        Length,
        #[error("invalid resolve response envelope")]
        Envelope,
        #[error("resolver rejected the fixture request")]
        Business,
        #[error("resolved plan identity does not match the fixture request")]
        Identity,
        #[error("resolved plan does not describe a clear H.264 MP4 stream")]
        Stream,
        #[error("resolved URL is not the exact offline fixture URL")]
        Url,
        #[error("resolved fixture plan is expired or has an invalid expiry")]
        Expiry,
    }

    impl Abi {
        pub fn resolve(&self) -> Result<DirectMediaUrl, ResolveError> {
            // The loader (or test) supplies exactly these C ABI functions and
            // keeps them alive for this call. All pointers below refer to live,
            // caller-owned storage and are only borrowed for each call.
            let version = unsafe { (self.version)() };
            if version != ABI_VERSION {
                return Err(ResolveError::Version(version));
            }
            let request = serde_json::json!({
                "source": SOURCE,
                "item_id": ITEM,
                "episode_id": EPISODE,
                "quality": "auto",
                "max_height": 0,
                "timeout_ms": 5000,
            })
            .to_string();
            let mut output = vec![0u8; OUTPUT_CAP as usize];
            let mut handle = 0;
            let status =
                unsafe { (self.open)(CONFIG.as_ptr(), CONFIG.len() as c_int, &mut handle) };
            if status != 0 {
                return Err(ResolveError::Open(status));
            }
            if handle == 0 {
                return Err(ResolveError::Handle);
            }

            let mut output_len = 0;
            let status = unsafe {
                (self.play)(
                    handle,
                    request.as_ptr(),
                    request.len() as c_int,
                    output.as_mut_ptr(),
                    OUTPUT_CAP,
                    &mut output_len,
                )
            };
            // Close the session even if the call or response is invalid. In
            // particular, status 2 is terminal; never reissue the request.
            let close_status = unsafe { (self.close)(handle) };
            match status {
                0 => {}
                2 => return Err(ResolveError::OutputTooSmall),
                code => return Err(ResolveError::Play(code)),
            }
            if close_status != 0 {
                return Err(ResolveError::Close(close_status));
            }
            if !(1..=OUTPUT_CAP).contains(&output_len) {
                return Err(ResolveError::Length);
            }
            validate(&output[..output_len as usize])
        }
    }

    #[derive(Deserialize)]
    #[serde(untagged)]
    enum Envelope {
        Success(Success),
        Failure(Failure),
    }

    #[derive(Deserialize)]
    #[serde(deny_unknown_fields)]
    struct Success {
        ok: bool,
        #[serde(deserialize_with = "object")]
        plan: Plan,
    }

    #[derive(Deserialize)]
    #[serde(deny_unknown_fields)]
    struct Failure {
        ok: bool,
        // Do not print untrusted DLL-provided text in the headless probe.
        #[serde(rename = "code")]
        _code: String,
        #[serde(rename = "message")]
        _message: String,
    }

    #[derive(Deserialize)]
    #[serde(deny_unknown_fields)]
    struct Plan {
        source: String,
        item_id: String,
        episode_id: String,
        expires_at: u64,
        #[serde(deserialize_with = "object")]
        stream: Stream,
    }

    #[derive(Deserialize)]
    #[serde(deny_unknown_fields)]
    struct Stream {
        url: String,
        codec: String,
        container: String,
        mime_type: String,
        id: String,
        quality: String,
        width: u32,
        height: u32,
    }

    // Named serde structs can also accept positional arrays. The ABI only
    // permits objects at each of these boundaries.
    fn object<'de, D: Deserializer<'de>, T: Deserialize<'de>>(d: D) -> Result<T, D::Error> {
        struct Object<T>(std::marker::PhantomData<T>);
        impl<'de, T: Deserialize<'de>> Visitor<'de> for Object<T> {
            type Value = T;

            fn expecting(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
                f.write_str("an object")
            }

            fn visit_map<M: MapAccess<'de>>(self, map: M) -> Result<T, M::Error> {
                T::deserialize(MapAccessDeserializer::new(map))
            }
        }
        d.deserialize_map(Object(std::marker::PhantomData))
    }

    fn validate(output: &[u8]) -> Result<DirectMediaUrl, ResolveError> {
        let mut json = serde_json::Deserializer::from_slice(output);
        let envelope = object(&mut json).map_err(|_| ResolveError::Envelope)?;
        json.end().map_err(|_| ResolveError::Envelope)?;
        let plan = match envelope {
            Envelope::Success(Success { ok: true, plan }) => plan,
            Envelope::Failure(Failure { ok: false, .. }) => return Err(ResolveError::Business),
            _ => return Err(ResolveError::Envelope),
        };
        if plan.source != SOURCE || plan.item_id != ITEM || plan.episode_id != EPISODE {
            return Err(ResolveError::Identity);
        }
        let stream = plan.stream;
        if stream.codec != "h264"
            || stream.container != "mp4"
            || stream.mime_type != "video/mp4"
            || stream.id.trim().is_empty()
            || stream.quality.trim().is_empty()
            || stream.width == 0
            || stream.height == 0
        {
            return Err(ResolveError::Stream);
        }
        // Check the raw string before parsing, so URL normalization cannot
        // widen the accepted fixture address (no aliases, query, or userinfo).
        if stream.url != FIXTURE_URL {
            return Err(ResolveError::Url);
        }
        let url = Url::parse(FIXTURE_URL).expect("valid built-in fixture URL");
        let allowed = [url.origin()].into();
        DirectMediaUrl::authorize(url, &allowed, plan.expires_at).ok_or(ResolveError::Expiry)
    }

    #[cfg(windows)]
    pub fn load(path: &std::path::Path) -> Result<Abi, String> {
        use std::mem::ManuallyDrop;
        use std::path::{Component, Prefix};

        use libloading::os::windows::{
            Library, LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR, LOAD_LIBRARY_SEARCH_SYSTEM32,
        };

        let drive = match path.components().next() {
            Some(Component::Prefix(prefix)) if path.is_absolute() => match prefix.kind() {
                Prefix::Disk(drive) | Prefix::VerbatimDisk(drive) => Some(drive),
                _ => None,
            },
            _ => None,
        }
        .ok_or("--dll requires an absolute path on a local Windows drive")?;
        let root = [u16::from(drive), b':' as u16, b'\\' as u16, 0];
        #[link(name = "kernel32")]
        extern "system" {
            fn GetDriveTypeW(root_path: *const u16) -> u32;
        }
        // DRIVE_FIXED. Do not load DLLs from UNC paths or mapped network drives.
        if unsafe { GetDriveTypeW(root.as_ptr()) } != 3 {
            return Err("--dll requires a local fixed drive".into());
        }
        // Loading runs code from the explicitly supplied, trusted fixture DLL.
        // Restrict dependency lookup to its directory and System32. Keep the
        // module resident until this one-shot process exits: closing a resolve
        // session does not shut down the Go runtime or make FreeLibrary safe.
        let library = ManuallyDrop::new(
            unsafe {
                Library::load_with_flags(
                    path,
                    LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR | LOAD_LIBRARY_SEARCH_SYSTEM32,
                )
            }
            .map_err(|err| format!("could not load the resolve DLL: {err}"))?,
        );

        macro_rules! symbol {
            ($name:literal, $ty:ty) => {
                *unsafe { library.get::<$ty>(concat!($name, "\0").as_bytes()) }
                    .map_err(|_| concat!("missing resolve DLL export ", $name))?
            };
        }
        Ok(Abi {
            version: symbol!("FPResolveABIVersion", Version),
            open: symbol!("FPResolveOpen", Open),
            play: symbol!("FPResolvePlay", Play),
            close: symbol!("FPResolveClose", Close),
        })
    }

    #[cfg(test)]
    mod tests {
        use std::cell::RefCell;
        use std::{ptr, slice};

        use serde_json::{json, Value};

        use super::*;

        const HANDLE: u64 = (1 << 40) + 42;
        const FRESH: u64 = 4_102_444_800;

        struct Fake {
            calls: Vec<&'static str>,
            version: u32,
            handle: u64,
            open_status: c_int,
            play_status: c_int,
            close_status: c_int,
            config: Vec<u8>,
            request: Vec<u8>,
            responded: Vec<u8>,
            output_cap: c_int,
            reported_len: c_int,
            played_handle: u64,
            closed_handle: u64,
        }

        impl Fake {
            fn response(responded: impl Into<Vec<u8>>) -> Self {
                let responded = responded.into();
                Self {
                    calls: Vec::new(),
                    version: ABI_VERSION,
                    handle: HANDLE,
                    open_status: 0,
                    play_status: 0,
                    close_status: 0,
                    config: Vec::new(),
                    request: Vec::new(),
                    output_cap: 0,
                    reported_len: responded.len() as c_int,
                    responded,
                    played_handle: 0,
                    closed_handle: 0,
                }
            }

            fn run(self) -> (Result<DirectMediaUrl, ResolveError>, Self) {
                FAKE.with(|slot| slot.replace(Some(self)));
                let result = Abi {
                    version,
                    open,
                    play,
                    close,
                }
                .resolve();
                (result, FAKE.with(|slot| slot.take().unwrap()))
            }
        }

        thread_local! {
            static FAKE: RefCell<Option<Fake>> = const { RefCell::new(None) };
        }

        fn step<T>(name: &'static str, op: impl FnOnce(&mut Fake) -> T) -> T {
            FAKE.with(|slot| {
                let mut slot = slot.borrow_mut();
                let fake = slot.as_mut().unwrap();
                fake.calls.push(name);
                op(fake)
            })
        }

        unsafe extern "C" fn version() -> u32 {
            step("version", |f| f.version)
        }

        unsafe extern "C" fn open(config: *const u8, len: c_int, handle: *mut u64) -> c_int {
            step("open", |f| {
                f.config = unsafe { slice::from_raw_parts(config, len as usize) }.to_vec();
                unsafe { handle.write(f.handle) };
                f.open_status
            })
        }

        unsafe extern "C" fn play(
            handle: u64,
            request: *const u8,
            len: c_int,
            output: *mut u8,
            cap: c_int,
            output_len: *mut c_int,
        ) -> c_int {
            step("play", |f| {
                f.played_handle = handle;
                f.request = unsafe { slice::from_raw_parts(request, len as usize) }.to_vec();
                f.output_cap = cap;
                if f.responded.len() <= cap as usize {
                    unsafe {
                        ptr::copy_nonoverlapping(f.responded.as_ptr(), output, f.responded.len())
                    };
                }
                unsafe { output_len.write(f.reported_len) };
                f.play_status
            })
        }

        unsafe extern "C" fn close(handle: u64) -> c_int {
            step("close", |f| {
                f.closed_handle = handle;
                f.close_status
            })
        }

        fn payload() -> Value {
            json!({"ok": true, "plan": {
                "source": SOURCE, "item_id": ITEM, "episode_id": EPISODE, "expires_at": FRESH,
                "stream": {"url": FIXTURE_URL, "codec": "h264", "container": "mp4",
                    "mime_type": "video/mp4", "id": "fixture", "quality": "360p",
                    "width": 640, "height": 360}
            }})
        }

        fn assert_rejected(value: Value, expected: ResolveError) {
            let (result, fake) = Fake::response(value.to_string()).run();
            assert_eq!(result.err(), Some(expected));
            assert_eq!(fake.calls, ["version", "open", "play", "close"]);
        }

        #[test]
        fn passes_fixture_only_config_and_request_with_caller_owned_buffer() {
            let (result, fake) = Fake::response(payload().to_string()).run();
            let media = result.unwrap();
            assert_eq!(media.url().as_str(), FIXTURE_URL);
            assert_eq!(media.expires_at(), FRESH);
            assert_eq!(fake.calls, ["version", "open", "play", "close"]);
            assert_eq!(
                serde_json::from_slice::<Value>(&fake.config).unwrap(),
                json!({"mode":"fixture"})
            );
            assert_eq!(
                serde_json::from_slice::<Value>(&fake.request).unwrap(),
                json!({
                    "source":"direct-v2-pilot", "item_id":"demo-series", "episode_id":"demo-1",
                    "quality":"auto", "max_height":0, "timeout_ms":5000
                })
            );
            assert_eq!(fake.output_cap, 65_536);
            assert_eq!((fake.played_handle, fake.closed_handle), (HANDLE, HANDLE));
        }

        #[cfg(windows)]
        #[test]
        fn accepted_plan_decodes_and_seeks_without_a_window_or_audio() {
            let (media, _) = Fake::response(payload().to_string()).run();
            let (size, post_seek_pts) = crate::probe_native(media.unwrap()).unwrap();
            assert_eq!(size, (640, 360));
            assert!(post_seek_pts >= crate::FIXTURE_SEEK);
        }

        #[test]
        fn checks_version_and_open_handle_before_playing() {
            let mut fake = Fake::response(Vec::new());
            fake.version = 2;
            let (result, fake) = fake.run();
            assert_eq!(result.err(), Some(ResolveError::Version(2)));
            assert_eq!(fake.calls, ["version"]);

            let mut fake = Fake::response(Vec::new());
            fake.open_status = 1;
            let (result, fake) = fake.run();
            assert_eq!(result.err(), Some(ResolveError::Open(1)));
            assert_eq!(fake.calls, ["version", "open"]);

            let mut fake = Fake::response(Vec::new());
            fake.handle = 0;
            let (result, fake) = fake.run();
            assert_eq!(result.err(), Some(ResolveError::Handle));
            assert_eq!(fake.calls, ["version", "open"]);
        }

        #[test]
        fn closes_once_without_retry_on_status_or_bad_length() {
            for (status, len, error) in [
                (2, OUTPUT_CAP + 1, ResolveError::OutputTooSmall),
                (3, 0, ResolveError::Play(3)),
                (0, OUTPUT_CAP + 1, ResolveError::Length),
                (0, -1, ResolveError::Length),
                (0, 0, ResolveError::Length),
            ] {
                let mut fake = Fake::response(payload().to_string());
                fake.play_status = status;
                fake.reported_len = len;
                let (result, fake) = fake.run();
                assert_eq!(result.err(), Some(error));
                assert_eq!(fake.calls, ["version", "open", "play", "close"]);
            }
        }

        #[test]
        fn refuses_to_use_a_plan_if_close_fails() {
            let mut fake = Fake::response(payload().to_string());
            fake.close_status = 1;
            let (result, fake) = fake.run();
            assert_eq!(result.err(), Some(ResolveError::Close(1)));
            assert_eq!(fake.calls, ["version", "open", "play", "close"]);
        }

        #[test]
        fn handles_business_errors_separately_from_abi_errors() {
            assert_rejected(
                json!({"ok":false, "code":"not_found", "message":"no plan"}),
                ResolveError::Business,
            );
            assert_rejected(
                json!({"ok":true, "code":"not_found", "message":"no plan"}),
                ResolveError::Envelope,
            );
            let mut unexpected = payload();
            unexpected["ok"] = false.into();
            assert_rejected(unexpected, ResolveError::Envelope);
            let (result, _) = Fake::response(b"not JSON".to_vec()).run();
            assert_eq!(result.err(), Some(ResolveError::Envelope));
        }

        #[test]
        fn requires_objects_and_rejects_duplicate_envelope_keys() {
            assert_rejected(
                json!([false, "not_found", "no plan"]),
                ResolveError::Envelope,
            );
            let mut value = payload();
            value["plan"]["stream"] = json!([
                FIXTURE_URL,
                "h264",
                "mp4",
                "video/mp4",
                "fixture",
                "360p",
                640,
                360
            ]);
            assert_rejected(value, ResolveError::Envelope);
            let (result, _) =
                Fake::response(br#"{"ok":true,"ok":false,"code":"a","message":"b"}"#.to_vec())
                    .run();
            assert_eq!(result.err(), Some(ResolveError::Envelope));
        }

        #[test]
        fn rejects_wrong_identity_stale_plans_and_non_clear_formats() {
            for field in ["source", "item_id", "episode_id"] {
                let mut value = payload();
                value["plan"][field] = "wrong".into();
                assert_rejected(value, ResolveError::Identity);
            }
            for expiry in [0, u64::MAX] {
                let mut value = payload();
                value["plan"]["expires_at"] = expiry.into();
                assert_rejected(value, ResolveError::Expiry);
            }
            let mut value = payload();
            value["plan"]["stream"]["codec"] = "hevc".into();
            assert_rejected(value, ResolveError::Stream);
            let mut value = payload();
            value["plan"]["decryption"] = json!({"required":true});
            assert_rejected(value, ResolveError::Envelope);
        }

        #[test]
        fn rejects_any_url_other_than_the_exact_fixture() {
            for url in [
                "file:///media/fixture.mp4",
                "http://direct-fixture.invalid/media/fixture.mp4",
                "https://127.0.0.1/media/fixture.mp4",
                "https://direct-fixture.invalid.evil.invalid/media/fixture.mp4",
                "https://direct-fixture.invalid@evil.invalid/media/fixture.mp4",
                "https://direct-fixture.invalid:443/media/fixture.mp4",
                "https://direct-fixture.invalid/media/other.mp4",
                "https://direct-fixture.invalid/media/fixture.mp4?unexpected=1",
            ] {
                let mut value = payload();
                value["plan"]["stream"]["url"] = url.into();
                assert_rejected(value, ResolveError::Url);
            }
        }
    }
}

const USAGE: &str = "Usage: fp-resolve-headless --dll <absolute path to trusted local fixture DLL>";

#[cfg(windows)]
const FIXTURE_SEEK: std::time::Duration = std::time::Duration::from_secs(1);

#[cfg(windows)]
fn probe_native(
    media: fp_protocol::DirectMediaUrl,
) -> Result<((u32, u32), std::time::Duration), fp_playback::NativeError> {
    fp_playback::DirectPlayback::offline_fixture(media)?
        .offline_first_frame_then_seek(FIXTURE_SEEK, std::time::Duration::from_secs(10))
}

#[cfg(windows)]
fn run() -> Result<(), String> {
    use std::path::Path;

    let mut args = std::env::args_os().skip(1);
    let path = match (args.next(), args.next(), args.next()) {
        (Some(flag), None, None) if flag == "--help" => {
            println!("{USAGE}");
            return Ok(());
        }
        (Some(flag), Some(path), None) if flag == "--dll" => path,
        _ => return Err(USAGE.into()),
    };
    let abi = fixture::load(Path::new(&path))?;
    let media = abi.resolve().map_err(|err| err.to_string())?;
    let ((width, height), post_seek_pts) = probe_native(media).map_err(|err| err.to_string())?;
    println!("fixture native first-frame: {width}x{height}");
    println!(
        "fixture native post-seek frame: pts={}ms",
        post_seek_pts.as_millis()
    );
    Ok(())
}

#[cfg(not(windows))]
fn run() -> Result<(), String> {
    Err(format!("This fixture probe requires Windows. {USAGE}"))
}

fn main() -> std::process::ExitCode {
    match run() {
        Ok(()) => std::process::ExitCode::SUCCESS,
        Err(err) => {
            eprintln!("{err}");
            std::process::ExitCode::FAILURE
        }
    }
}

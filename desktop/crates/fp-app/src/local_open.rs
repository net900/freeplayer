//! Single-file entry points for the local player. No directory scan or playback here.
use std::path::{Path, PathBuf};

const VIDEO_EXTENSIONS: &[&str] = &[
    "mp4", "mkv", "avi", "mov", "webm", "flv", "ts", "m4v", "wmv", "mpg", "mpeg", "rmvb",
];

/// Extension only: safe to use in the scanner and on drag hover without file I/O.
pub(crate) fn is_video(path: &Path) -> bool {
    path.extension()
        .and_then(|ext| ext.to_str())
        .is_some_and(|ext| {
            VIDEO_EXTENSIONS
                .iter()
                .any(|candidate| candidate.eq_ignore_ascii_case(ext))
        })
}

#[cfg(windows)]
fn video_filter() -> String {
    format!("*.{}", VIDEO_EXTENSIONS.join(";*."))
}

/// Only inspect the selected path. Never read video bytes or resolve links on hover.
fn validate(path: PathBuf) -> Result<PathBuf, String> {
    if !path.is_absolute() {
        return Err("请选择本机视频文件的绝对路径。".into());
    }
    if !is_video(&path) {
        return Err("不支持此文件类型，请选择视频文件。".into());
    }
    #[cfg(windows)]
    check_local_drive(&path)?;

    // Check ancestors first: a local-looking directory can be a junction to a share.
    let mut current = PathBuf::new();
    let mut parts = path.components().peekable();
    while let Some(component) = parts.next() {
        match component {
            std::path::Component::Normal(_) => current.push(component),
            std::path::Component::ParentDir => {
                return Err("请选择不含上级目录引用的文件路径。".into())
            }
            _ => {
                current.push(component);
                continue;
            }
        }
        let meta = std::fs::symlink_metadata(&current)
            .map_err(|err| format!("无法访问所选视频路径：{err}"))?;
        if meta.is_symlink() {
            return Err("请选择视频文件本身，不能使用符号链接。".into());
        }
        #[cfg(windows)]
        {
            use std::os::windows::fs::MetadataExt;
            use windows::Win32::Storage::FileSystem::{
                FILE_ATTRIBUTE_ENCRYPTED, FILE_ATTRIBUTE_OFFLINE,
                FILE_ATTRIBUTE_RECALL_ON_DATA_ACCESS, FILE_ATTRIBUTE_RECALL_ON_OPEN,
                FILE_ATTRIBUTE_REPARSE_POINT,
            };
            let blocked = FILE_ATTRIBUTE_REPARSE_POINT
                | FILE_ATTRIBUTE_OFFLINE
                | FILE_ATTRIBUTE_RECALL_ON_OPEN
                | FILE_ATTRIBUTE_RECALL_ON_DATA_ACCESS;
            if meta.file_attributes() & blocked.0 != 0 {
                return Err("请选择已保存在本机的普通文件，不能使用链接或云端占位文件。".into());
            }
            if meta.is_file() && meta.file_attributes() & FILE_ATTRIBUTE_ENCRYPTED.0 != 0 {
                return Err("仅支持未加密的本机视频文件。".into());
            }
        }
        if parts.peek().is_none() && !meta.is_file() {
            return Err("请选择单个普通视频文件，不能选择文件夹。".into());
        }
    }
    Ok(path)
}

#[cfg(windows)]
fn check_local_drive(path: &Path) -> Result<(), String> {
    use std::path::{Component, Prefix};
    use windows::{
        core::PCWSTR,
        Win32::{
            Storage::FileSystem::GetDriveTypeW,
            System::WindowsProgramming::{
                DRIVE_CDROM, DRIVE_FIXED, DRIVE_RAMDISK, DRIVE_REMOVABLE,
            },
        },
    };
    let mut parts = path.components();
    let drive = match parts.next().and_then(|part| match part {
        Component::Prefix(prefix) => Some(prefix.kind()),
        _ => None,
    }) {
        Some(Prefix::Disk(letter) | Prefix::VerbatimDisk(letter)) => letter,
        _ => return Err("仅支持本机磁盘上的视频文件。".into()),
    };
    if parts.any(|p| p.as_os_str().as_encoded_bytes().contains(&b':')) {
        return Err("请选择普通视频文件，不能使用附加数据流。".into());
    }
    let root = [drive as u16, b':' as u16, b'\\' as u16, 0];
    // SAFETY: root is a NUL-terminated drive root valid for this call.
    match unsafe { GetDriveTypeW(PCWSTR(root.as_ptr())) } {
        DRIVE_FIXED | DRIVE_REMOVABLE | DRIVE_CDROM | DRIVE_RAMDISK => Ok(()),
        _ => Err("请选择本机磁盘上的视频，不能使用网络或不可用的驱动器。".into()),
    }
}

type PickResult = Result<Option<PathBuf>, String>;

/// One request at a time, including a completion not yet collected by the UI.
#[derive(Default)]
pub(crate) struct FilePicker {
    owner: isize,
    pending: Option<std::sync::mpsc::Receiver<PickResult>>,
}

impl FilePicker {
    pub(crate) fn set_owner(&mut self, owner: isize) {
        self.owner = owner;
    }
    pub(crate) fn open(&mut self, ctx: &egui::Context) {
        let owner = self.owner;
        self.start(ctx, move || pick_file(owner));
    }

    pub(crate) fn busy(&self) -> bool {
        self.pending.is_some()
    }

    /// Poll once per frame. An explicit user cancellation is `Some(Ok(None))`.
    pub(crate) fn poll(&mut self) -> Option<PickResult> {
        use std::sync::mpsc::TryRecvError;
        let result = match self.pending.as_ref()?.try_recv() {
            Ok(value) => value,
            Err(TryRecvError::Empty) => return None,
            Err(TryRecvError::Disconnected) => Err("文件选择任务意外结束，请重试。".into()),
        };
        self.pending = None;
        Some(result)
    }

    fn start(&mut self, ctx: &egui::Context, choose: impl FnOnce() -> PickResult + Send + 'static) {
        if self.busy() {
            return;
        }
        let (tx, rx) = std::sync::mpsc::channel();
        self.pending = Some(rx);
        let worker = tx.clone();
        let wake = ctx.clone();
        let spawned = std::thread::Builder::new()
            .name("local-open".into())
            .spawn(move || {
                let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
                    choose()?.map(validate).transpose()
                }))
                .unwrap_or_else(|_| Err("文件选择任务异常，请重试。".into()));
                // Publish before waking egui; the app may be idle, or already closed.
                if worker.send(result).is_ok() {
                    wake.request_repaint();
                }
            });
        if let Err(err) = spawned {
            let _ = tx.send(Err(format!("无法启动文件选择任务：{err}")));
            ctx.request_repaint();
        }
    }
}

fn interactive(ui: &egui::Ui) -> bool {
    ui.is_enabled() && ui.memory(|memory| memory.allows_interaction(ui.layer_id()))
}

/// Consume just the first press of Ctrl+O (Cmd+O on macOS), never an editor's keys.
pub(crate) fn open_shortcut(ui: &egui::Ui) -> bool {
    if !interactive(ui) || ui.ctx().text_edit_focused() {
        return false;
    }
    ui.input_mut(|input| {
        if !input.focused {
            return false;
        }
        let mut pressed = false;
        input.events.retain(|event| {
            if let egui::Event::Key {
                key: egui::Key::O,
                pressed: true,
                repeat,
                modifiers,
                ..
            } = event
            {
                if modifiers.matches_exact(egui::Modifiers::COMMAND)
                    || (!cfg!(target_os = "macos")
                        && modifiers.matches_exact(egui::Modifiers::CTRL))
                {
                    pressed |= !repeat;
                    return false;
                }
            }
            true
        });
        pressed
    })
}

const SINGLE_FILE: &str = "请一次只拖入一个视频文件。";

impl FilePicker {
    pub(crate) fn open_path(&mut self, ctx: &egui::Context, value: &str) {
        let path = PathBuf::from(value.trim().trim_matches('"'));
        self.start(ctx, move || Ok(Some(path)));
    }

    /// Call once on the active local page. Handles the shortcut and viewport drops;
    /// the optional hover hint can be drawn in the parent's own style.
    pub(crate) fn handle_input(&mut self, ui: &egui::Ui) -> Option<&'static str> {
        if !interactive(ui) {
            return None;
        }
        let shortcut = open_shortcut(ui);
        let dropped = ui.input_mut(|input| std::mem::take(&mut input.raw.dropped_files));
        if !self.busy() {
            match dropped.as_slice() {
                [] if shortcut => self.open(ui.ctx()),
                [] => {}
                [file] => {
                    let path = file.path().to_owned();
                    self.start(ui.ctx(), move || Ok(Some(path)));
                }
                _ => self.start(ui.ctx(), || Err(SINGLE_FILE.into())),
            }
        }
        ui.input(|input| match input.raw.hovered_files.as_slice() {
            [] => None,
            _ if self.busy() => Some("请等待当前文件选择完成"),
            [file] => Some(match file.path.as_deref() {
                Some(path) if !is_video(path) => "不支持此文件类型",
                _ => "松开以打开本机视频",
            }),
            _ => Some(SINGLE_FILE),
        })
    }
}

#[cfg(not(windows))]
fn pick_file(owner: isize) -> PickResult {
    Err("此平台未提供原生文件选择器，请将视频拖入本机播放器。".into())
}

#[cfg(windows)]
static RESYNC: std::sync::atomic::AtomicIsize = std::sync::atomic::AtomicIsize::new(0);

#[cfg(windows)]
pub(crate) fn take_pointer_resync(owner: isize) -> bool {
    use std::sync::atomic::Ordering;
    owner != 0
        && RESYNC
            .compare_exchange(owner, 0, Ordering::AcqRel, Ordering::Relaxed)
            .is_ok()
}

#[cfg(windows)]
fn pick_file(owner: isize) -> PickResult {
    use std::{
        ffi::OsString,
        os::windows::ffi::{OsStrExt, OsStringExt},
    };
    use windows::{
        core::{w, PCWSTR, PWSTR},
        Win32::UI::Controls::Dialogs::*,
    };
    let mut file = vec![0u16; 32768];
    let filter: Vec<u16> = "视频文件"
        .encode_utf16()
        .chain([0])
        .chain(video_filter().encode_utf16())
        .chain([0, 0])
        .collect();
    let home = std::env::var_os("USERPROFILE")
        .map(PathBuf::from)
        .unwrap_or_default();
    let videos = home.join("Videos");
    let initial = if videos.is_dir() { videos } else { home };
    let dir: Vec<_> = initial.as_os_str().encode_wide().chain([0]).collect();
    let mut dialog = OPENFILENAMEW {
        lStructSize: std::mem::size_of::<OPENFILENAMEW>() as u32,
        hwndOwner: windows::Win32::Foundation::HWND(owner as *mut _),
        lpstrTitle: w!("打开本机视频"),
        lpstrFilter: PCWSTR(filter.as_ptr()),
        nFilterIndex: 1,
        lpstrInitialDir: PCWSTR(dir.as_ptr()),
        lpstrFile: PWSTR(file.as_mut_ptr()),
        nMaxFile: file.len() as u32,
        Flags: OFN_EXPLORER
            | OFN_FILEMUSTEXIST
            | OFN_PATHMUSTEXIST
            | OFN_NOCHANGEDIR
            | OFN_NODEREFERENCELINKS
            | OFN_DONTADDTORECENT,
        ..Default::default()
    };
    // SAFETY: all pointers refer to live, terminated buffers for the modal call.
    let accepted = unsafe { GetOpenFileNameW(&mut dialog) }.as_bool();
    RESYNC.store(owner, std::sync::atomic::Ordering::Release);
    if !accepted {
        let error = unsafe { CommDlgExtendedError() }.0;
        return if error == 0 {
            Ok(None)
        } else {
            Err(format!("无法打开文件选择器（{error}）"))
        };
    }
    let len = file.iter().position(|v| *v == 0).ok_or("文件路径过长")?;
    Ok(Some(PathBuf::from(OsString::from_wide(&file[..len]))))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn scanner_compatibility() {
        for ext in "mp4 mkv avi mov webm flv ts m4v wmv mpg mpeg rmvb".split_whitespace() {
            assert!(is_video(Path::new(&format!(
                "电影.01.{}",
                ext.to_ascii_uppercase()
            ))));
        }
        for name in [
            ".mp4",
            "01.mp4.part",
            "movie",
            "01.ts.exe",
            "a.m3u8",
            "01.mkv ",
        ] {
            assert!(!is_video(Path::new(name)));
        }
    }

    #[cfg(windows)]
    #[test]
    fn filter_contains_only_video_patterns() {
        let filter = video_filter();
        assert_eq!(filter.split(';').count(), 12);
        assert!(filter
            .split(';')
            .all(|pattern| pattern.starts_with("*.") && is_video(Path::new(pattern))));
    }

    #[test]
    fn rejects_non_file_inputs() {
        for name in [
            "",
            "movie.mp4",
            "https://host/test.mp4",
            "file:///D:/movie.mp4",
        ] {
            assert!(validate(name.into()).is_err());
        }
    }

    #[cfg(windows)]
    #[test]
    fn rejects_network_names_devices_and_streams_before_io() {
        for name in [
            r"\\host\share\a.mp4",
            r"\\?\UNC\host\share\a.mp4",
            r"\\.\pipe\movie.mp4",
            r"C:\file:movie.mp4",
        ] {
            assert!(check_local_drive(Path::new(name)).is_err());
        }
    }

    fn wait_for_result(picker: &mut FilePicker) -> PickResult {
        let deadline = std::time::Instant::now() + std::time::Duration::from_secs(5);
        loop {
            if let Some(result) = picker.poll() {
                return result;
            }
            assert!(
                std::time::Instant::now() < deadline,
                "picker did not complete"
            );
            std::thread::yield_now();
        }
    }

    #[test]
    fn pending_request_survives_double_open_and_delivers_once() {
        let mut picker = FilePicker::default();
        let ctx = egui::Context::default();
        let (send, receive) = std::sync::mpsc::channel();
        picker.start(&ctx, move || receive.recv().unwrap());
        assert!(picker.busy());
        assert_eq!(picker.poll(), None);
        picker.start(&ctx, || Err("duplicate".into()));
        send.send(Ok(None)).unwrap();
        assert_eq!(wait_for_result(&mut picker), Ok(None));
        assert!(!picker.busy());
        assert_eq!(picker.poll(), None);
        picker.start(&ctx, || Err("selection failed".into()));
        assert_eq!(wait_for_result(&mut picker), Err("selection failed".into()));
    }

    #[test]
    fn disconnected_worker_does_not_leave_picker_busy() {
        let mut picker = FilePicker {
            owner: 0,
            pending: Some(std::sync::mpsc::channel().1),
        };
        assert!(matches!(picker.poll(), Some(Err(_))));
        assert!(!picker.busy());
    }

    #[test]
    fn worker_rejects_invalid_choice() {
        let mut picker = FilePicker::default();
        picker.start(&egui::Context::default(), || Ok(Some("movie.exe".into())));
        assert!(wait_for_result(&mut picker).is_err());
    }

    #[test]
    fn shortcut_consumes_only_exact_first_press() {
        use egui::Modifiers as M;
        let ctx = egui::Context::default();
        ctx.run_ui(egui::RawInput::default(), |ui| {
            for (modifiers, repeat, expected) in [
                (M::NONE, false, false),
                (M::COMMAND | M::SHIFT, false, false),
                (M::COMMAND | M::ALT, false, false),
                (M::COMMAND, true, false),
                (M::COMMAND, false, true),
                (M::COMMAND | M::CTRL, false, true),
            ] {
                ui.input_mut(|i| {
                    i.events.push(egui::Event::Key {
                        key: egui::Key::O,
                        physical_key: None,
                        pressed: true,
                        repeat,
                        modifiers,
                    })
                });
                assert_eq!(open_shortcut(ui), expected);
                assert!(!open_shortcut(ui));
            }
            assert_eq!(ui.input(|i| i.events.len()), 3);
        })
        .drop_without_applying_deltas();
    }

    #[test]
    fn hover_is_a_hint_not_a_request() {
        let mut picker = FilePicker::default();
        let input = egui::RawInput {
            hovered_files: vec![egui::HoveredFile {
                path: Some("movie.mkv".into()),
                ..Default::default()
            }],
            ..Default::default()
        };
        egui::Context::default()
            .run_ui(input, |ui| {
                assert_eq!(picker.handle_input(ui), Some("松开以打开本机视频"));
                assert!(!picker.busy());
            })
            .drop_without_applying_deltas();
    }
}

//! Per-user Windows file association.
//!
//! Registration writes only `HKCU\Software\Classes`, so no administrator
//! prompt is needed and the machine-wide defaults are untouched. Windows still
//! decides the default handler; the ProgID is offered in "打开方式".
//!
//! Registry access goes through the Win32 API directly instead of spawning
//! `reg.exe`: the login scheme is refreshed on every launch before the window
//! opens, and a chain of child processes there was a visible part of cold
//! start.

pub const PROG_ID: &str = "FreePlayer2.Video";
pub const LOGIN_SCHEME: &str = "freeplayer";
pub const EXTENSIONS: [&str; 8] = [
    ".mp4", ".mkv", ".avi", ".mov", ".webm", ".flv", ".ts", ".m4v",
];

/// Command line registered for `open` verbs.
fn open_command(exe: &str) -> String {
    format!("\"{exe}\" \"%1\"")
}

/// Case-insensitive match used to decide whether an existing registration
/// already points at this executable.
fn command_matches(registered: &str, exe: &str) -> bool {
    registered
        .to_ascii_lowercase()
        .contains(&exe.to_ascii_lowercase())
}

#[cfg(windows)]
mod imp {
    use windows::core::PCWSTR;
    use windows::Win32::Foundation::ERROR_SUCCESS;
    use windows::Win32::System::Registry::{
        RegCloseKey, RegCreateKeyW, RegDeleteKeyValueW, RegDeleteTreeW, RegGetValueW,
        RegSetValueExW, HKEY, HKEY_CURRENT_USER, REG_SZ, RRF_RT_REG_SZ,
    };

    use super::{command_matches, open_command, EXTENSIONS, LOGIN_SCHEME, PROG_ID};

    const CLASSES: &str = r"Software\Classes";

    fn wide(value: &str) -> Vec<u16> {
        value.encode_utf16().chain(std::iter::once(0)).collect()
    }

    fn wide_bytes(value: &str) -> Vec<u8> {
        let mut units: Vec<u16> = value.encode_utf16().collect();
        units.push(0);
        let mut bytes = Vec::with_capacity(units.len() * 2);
        for unit in units {
            bytes.extend_from_slice(&unit.to_le_bytes());
        }
        bytes
    }

    /// Creates the key if needed and sets one `REG_SZ` value. `name == None`
    /// writes the key's default value.
    fn set_value(key: &str, name: Option<&str>, value: &str) -> Result<(), String> {
        let subkey = wide(key);
        let mut hkey = HKEY(std::ptr::null_mut());
        let status = unsafe {
            RegCreateKeyW(
                HKEY_CURRENT_USER,
                PCWSTR(subkey.as_ptr()),
                &mut hkey as *mut HKEY,
            )
        };
        if status != ERROR_SUCCESS {
            return Err(format!("注册表操作失败（{key}，错误 {}）", status.0));
        }
        let name_wide = name.map(wide);
        let name_ptr = match &name_wide {
            Some(wide) => PCWSTR(wide.as_ptr()),
            None => PCWSTR(std::ptr::null()),
        };
        let data = wide_bytes(value);
        let status = unsafe { RegSetValueExW(hkey, name_ptr, None, REG_SZ, Some(&data)) };
        let _ = unsafe { RegCloseKey(hkey) };
        if status == ERROR_SUCCESS {
            Ok(())
        } else {
            Err(format!("注册表操作失败（{key}，错误 {}）", status.0))
        }
    }

    /// Reads one `REG_SZ` value (`None` = the key's default value).
    fn get_value(key: &str, name: Option<&str>) -> Option<String> {
        let subkey = wide(key);
        let name_wide = name.map(wide);
        let name_ptr = match &name_wide {
            Some(wide) => PCWSTR(wide.as_ptr()),
            None => PCWSTR(std::ptr::null()),
        };
        let mut size = 0u32;
        let status = unsafe {
            RegGetValueW(
                HKEY_CURRENT_USER,
                PCWSTR(subkey.as_ptr()),
                name_ptr,
                RRF_RT_REG_SZ,
                None,
                None,
                Some(&mut size as *mut u32),
            )
        };
        if status != ERROR_SUCCESS || size == 0 {
            return None;
        }
        let mut buffer = vec![0u16; (size as usize).div_ceil(2)];
        let status = unsafe {
            RegGetValueW(
                HKEY_CURRENT_USER,
                PCWSTR(subkey.as_ptr()),
                name_ptr,
                RRF_RT_REG_SZ,
                None,
                Some(buffer.as_mut_ptr() as *mut core::ffi::c_void),
                Some(&mut size as *mut u32),
            )
        };
        if status != ERROR_SUCCESS {
            return None;
        }
        let len = (size as usize / 2).min(buffer.len());
        let text: String = String::from_utf16_lossy(&buffer[..len]);
        Some(text.trim_end_matches('\0').to_string())
    }

    fn delete_key(key: &str) {
        let subkey = wide(key);
        let _ = unsafe { RegDeleteTreeW(HKEY_CURRENT_USER, PCWSTR(subkey.as_ptr())) };
    }

    fn delete_value(key: &str, name: &str) {
        let subkey = wide(key);
        let name = wide(name);
        let _ = unsafe {
            RegDeleteKeyValueW(
                HKEY_CURRENT_USER,
                PCWSTR(subkey.as_ptr()),
                PCWSTR(name.as_ptr()),
            )
        };
    }

    pub fn register() -> Result<(), String> {
        let exe_path = std::env::current_exe().map_err(|error| error.to_string())?;
        let exe_name = exe_path
            .file_name()
            .and_then(|name| name.to_str())
            .unwrap_or("free_player.exe")
            .to_string();
        let exe = exe_path.display().to_string();
        let prog = format!(r"{CLASSES}\{PROG_ID}");
        let capabilities = format!(r"{prog}\Capabilities");
        let application = format!(r"{CLASSES}\Applications\{exe_name}");
        let command = open_command(&exe);
        set_value(&prog, None, "Free Player 2 视频")?;
        set_value(&format!(r"{prog}\DefaultIcon"), None, &format!("{exe},0"))?;
        set_value(&format!(r"{prog}\shell\open\command"), None, &command)?;
        set_value(
            &format!(r"{prog}\shell\open"),
            Some("FriendlyAppName"),
            "Free Player 2",
        )?;
        // Capabilities is what the Windows "默认应用" page reads. It is still
        // per-user; Windows keeps the final say over the default handler.
        set_value(&capabilities, Some("ApplicationName"), "Free Player 2")?;
        set_value(
            &capabilities,
            Some("ApplicationDescription"),
            "Free Player 2 视频播放器",
        )?;
        set_value(&application, None, "Free Player 2")?;
        set_value(&application, Some("FriendlyAppName"), "Free Player 2")?;
        set_value(
            &format!(r"{application}\shell\open\command"),
            None,
            &command,
        )?;
        for extension in EXTENSIONS {
            set_value(
                &format!(r"{CLASSES}\{extension}\OpenWithProgids"),
                Some(PROG_ID),
                "",
            )?;
            set_value(
                &format!(r"{capabilities}\FileAssociations"),
                Some(extension),
                PROG_ID,
            )?;
            set_value(
                &format!(r"{application}\SupportedTypes"),
                Some(extension),
                "",
            )?;
        }
        set_value(
            r"Software\RegisteredApplications",
            Some("FreePlayer2"),
            &format!(r"Software\Classes\{PROG_ID}\Capabilities"),
        )?;
        Ok(())
    }

    pub fn unregister() -> Result<(), String> {
        delete_key(&format!(r"{CLASSES}\{PROG_ID}"));
        delete_key(&format!(r"{CLASSES}\Applications\fp-app.exe"));
        if let Ok(exe_path) = std::env::current_exe() {
            if let Some(name) = exe_path.file_name().and_then(|name| name.to_str()) {
                delete_key(&format!(r"{CLASSES}\Applications\{name}"));
            }
        }
        delete_value(r"Software\RegisteredApplications", "FreePlayer2");
        for extension in EXTENSIONS {
            delete_value(&format!(r"{CLASSES}\{extension}\OpenWithProgids"), PROG_ID);
        }
        Ok(())
    }

    /// Registers `freeplayer://` so the browser login page's return link can
    /// bring the app back. Per-user, idempotent, pointed at this executable.
    pub fn register_login_scheme() -> Result<(), String> {
        let exe = std::env::current_exe().map_err(|error| error.to_string())?;
        let exe = exe.display().to_string();
        let key = format!(r"{CLASSES}\{LOGIN_SCHEME}");
        let command = open_command(&exe);
        // Skip the writes when this executable is already registered; the
        // common path should not touch the registry at all on launch.
        if get_value(&key, None).as_deref() == Some("URL:FreePlayer Login")
            && get_value(&format!(r"{key}\DefaultIcon"), None)
                .as_deref()
                .is_some_and(|value| value.eq_ignore_ascii_case(&format!("{exe},0")))
            && get_value(&format!(r"{key}\shell\open\command"), None)
                .as_deref()
                .is_some_and(|value| value == command)
        {
            return Ok(());
        }
        set_value(&key, None, "URL:FreePlayer Login")?;
        set_value(&key, Some("URL Protocol"), "")?;
        set_value(&format!(r"{key}\DefaultIcon"), None, &format!("{exe},0"))?;
        set_value(&format!(r"{key}\shell\open\command"), None, &command)?;
        Ok(())
    }

    pub fn is_registered() -> bool {
        let Ok(exe) = std::env::current_exe() else {
            return false;
        };
        let exe = exe.display().to_string();
        get_value(&format!(r"{CLASSES}\{PROG_ID}\shell\open\command"), None)
            .is_some_and(|command| command_matches(&command, &exe))
    }
}

#[cfg(not(windows))]
mod imp {
    pub fn register() -> Result<(), String> {
        Err("当前平台不支持 Windows 文件关联".to_string())
    }

    pub fn unregister() -> Result<(), String> {
        Ok(())
    }

    pub fn register_login_scheme() -> Result<(), String> {
        Ok(())
    }

    pub fn is_registered() -> bool {
        false
    }
}

pub use imp::{is_registered, register, register_login_scheme, unregister};

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn open_command_quotes_exe_and_argument() {
        assert_eq!(
            open_command(r"C:\App\fp-app.exe"),
            r#""C:\App\fp-app.exe" "%1""#
        );
    }

    #[test]
    fn command_match_is_case_insensitive_and_ignores_other_paths() {
        assert!(command_matches(
            r#""C:\Users\Me\FreePlayer\fp-app.exe" "%1""#,
            r"C:\users\me\freeplayer\FP-APP.EXE"
        ));
        assert!(!command_matches(
            r#""C:\Other\fp-app.exe" "%1""#,
            r"C:\Users\Me\FreePlayer\fp-app.exe"
        ));
    }
}

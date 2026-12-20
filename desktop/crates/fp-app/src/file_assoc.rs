//! Per-user Windows file association.
//!
//! Registration writes only `HKCU\Software\Classes`, so no administrator
//! prompt is needed and the machine-wide defaults are untouched. Windows still
//! decides the default handler; the ProgID is offered in "打开方式".

pub const PROG_ID: &str = "FreePlayer2.Video";
pub const LOGIN_SCHEME: &str = "freeplayer";
pub const EXTENSIONS: [&str; 8] = [
    ".mp4", ".mkv", ".avi", ".mov", ".webm", ".flv", ".ts", ".m4v",
];

#[cfg(windows)]
mod imp {
    use std::os::windows::process::CommandExt;
    use std::process::Command;

    use super::{EXTENSIONS, LOGIN_SCHEME, PROG_ID};

    const CREATE_NO_WINDOW: u32 = 0x0800_0000;
    const CLASSES: &str = r"HKCU\Software\Classes";

    fn reg(args: &[&str]) -> Result<(), String> {
        let status = Command::new("reg")
            .args(args)
            .creation_flags(CREATE_NO_WINDOW)
            .status()
            .map_err(|error| format!("无法调用注册表工具：{error}"))?;
        if status.success() {
            Ok(())
        } else {
            Err(format!("注册表操作失败（reg {}）", args.join(" ")))
        }
    }

    pub fn register() -> Result<(), String> {
        let exe = std::env::current_exe().map_err(|error| error.to_string())?;
        let exe = exe.display().to_string();
        let prog = format!(r"{CLASSES}\{PROG_ID}");
        reg(&["add", &prog, "/ve", "/d", "Free Player 2 视频", "/f"])?;
        reg(&[
            "add",
            &format!(r"{prog}\DefaultIcon"),
            "/ve",
            "/d",
            &format!("{exe},0"),
            "/f",
        ])?;
        reg(&[
            "add",
            &format!(r"{prog}\shell\open\command"),
            "/ve",
            "/d",
            &format!("\"{exe}\" \"%1\""),
            "/f",
        ])?;
        reg(&[
            "add",
            &format!(r"{prog}\shell\open"),
            "/v",
            "FriendlyAppName",
            "/d",
            "Free Player 2",
            "/f",
        ])?;
        // Capabilities is what the Windows "默认应用" page reads. It is still
        // per-user; Windows keeps the final say over the default handler.
        let capabilities = format!(r"{prog}\Capabilities");
        reg(&[
            "add",
            &capabilities,
            "/v",
            "ApplicationName",
            "/d",
            "Free Player 2",
            "/f",
        ])?;
        reg(&[
            "add",
            &capabilities,
            "/v",
            "ApplicationDescription",
            "/d",
            "Free Player 2 视频播放器",
            "/f",
        ])?;
        let application = format!(r"{CLASSES}\Applications\fp-app.exe");
        reg(&["add", &application, "/ve", "/d", "Free Player 2", "/f"])?;
        reg(&[
            "add",
            &application,
            "/v",
            "FriendlyAppName",
            "/d",
            "Free Player 2",
            "/f",
        ])?;
        reg(&[
            "add",
            &format!(r"{application}\shell\open\command"),
            "/ve",
            "/d",
            &format!("\"{exe}\" \"%1\""),
            "/f",
        ])?;
        for extension in EXTENSIONS {
            reg(&[
                "add",
                &format!(r"{CLASSES}\{extension}\OpenWithProgids"),
                "/v",
                PROG_ID,
                "/t",
                "REG_SZ",
                "/d",
                "",
                "/f",
            ])?;
            reg(&[
                "add",
                &format!(r"{capabilities}\FileAssociations"),
                "/v",
                extension,
                "/d",
                PROG_ID,
                "/f",
            ])?;
            reg(&[
                "add",
                &format!(r"{application}\SupportedTypes"),
                "/v",
                extension,
                "/t",
                "REG_SZ",
                "/d",
                "",
                "/f",
            ])?;
        }
        reg(&[
            "add",
            r"HKCU\Software\RegisteredApplications",
            "/v",
            "FreePlayer2",
            "/d",
            &format!(r"Software\Classes\{PROG_ID}\Capabilities"),
            "/f",
        ])?;
        Ok(())
    }

    pub fn unregister() -> Result<(), String> {
        let prog = format!(r"{CLASSES}\{PROG_ID}");
        let _ = reg(&["delete", &prog, "/f"]);
        let _ = reg(&[
            "delete",
            &format!(r"{CLASSES}\Applications\fp-app.exe"),
            "/f",
        ]);
        let _ = reg(&[
            "delete",
            r"HKCU\Software\RegisteredApplications",
            "/v",
            "FreePlayer2",
            "/f",
        ]);
        for extension in EXTENSIONS {
            let _ = reg(&[
                "delete",
                &format!(r"{CLASSES}\{extension}\OpenWithProgids"),
                "/v",
                PROG_ID,
                "/f",
            ]);
        }
        Ok(())
    }

    /// Registers `freeplayer://` so the browser login page's return link can
    /// bring the app back. Per-user, idempotent, pointed at this executable.
    pub fn register_login_scheme() -> Result<(), String> {
        let exe = std::env::current_exe().map_err(|error| error.to_string())?;
        let exe = exe.display().to_string();
        let key = format!(r"{CLASSES}\{LOGIN_SCHEME}");
        reg(&["add", &key, "/ve", "/d", "URL:FreePlayer Login", "/f"])?;
        reg(&["add", &key, "/v", "URL Protocol", "/d", "", "/f"])?;
        reg(&[
            "add",
            &format!(r"{key}\DefaultIcon"),
            "/ve",
            "/d",
            &format!("{exe},0"),
            "/f",
        ])?;
        reg(&[
            "add",
            &format!(r"{key}\shell\open\command"),
            "/ve",
            "/d",
            &format!("\"{exe}\" \"%1\""),
            "/f",
        ])?;
        Ok(())
    }

    pub fn is_registered() -> bool {
        let Ok(exe) = std::env::current_exe() else {
            return false;
        };
        let exe = exe.display().to_string().to_ascii_lowercase();
        Command::new("reg")
            .args([
                "query",
                &format!(r"{CLASSES}\{PROG_ID}\shell\open\command"),
                "/ve",
            ])
            .creation_flags(CREATE_NO_WINDOW)
            .output()
            .map(|output| {
                output.status.success()
                    && String::from_utf8_lossy(&output.stdout)
                        .to_ascii_lowercase()
                        .contains(&exe)
            })
            .unwrap_or(false)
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

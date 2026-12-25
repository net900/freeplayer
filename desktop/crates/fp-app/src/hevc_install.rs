//! One-click install of Microsoft's free HEVC video extension.
//!
//! Hongguo publishes HEVC (hvc1), which Windows only decodes through the
//! separate "HEVC Video Extensions" package. The client downloads the package
//! the Store would fetch straight from Microsoft's delivery service (FE3) and
//! deploys it with `Add-AppxPackage`: no Store, no browser, no user account.
//! Provenance is the Microsoft Store catalog (displaycatalog) plus FE3's
//! signed package address and SHA-1.

use std::io::Write;
use std::path::PathBuf;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use serde_json::Value;
use sha1::{Digest, Sha1};

/// "HEVC Video Extensions from Device Manufacturer" — the free listing.
const PRODUCT_ID: &str = "9N4WGH0Z6VHQ";
const CATALOG_URL: &str =
    "https://displaycatalog.mp.microsoft.com/v7.0/products/%s?market=US&languages=en-US,neutral&fieldsTemplate=Details";
const FE3_URL: &str = "https://fe3.delivery.mp.microsoft.com/ClientWebService/client.asmx";
const FE3_SECURED_URL: &str =
    "https://fe3.delivery.mp.microsoft.com/ClientWebService/client.asmx/secured";
const FE3_NS: &str = "http://www.microsoft.com/SoftwareDistribution/Server/ClientWebService";
const DEVICE_ATTRIBUTES: &str = "E:BranchReadinessLevel=CBB&amp;CurrentBranch=ni_release&amp;FlightRing=Retail&amp;AttrDataVer=177&amp;InstallLanguage=en-US&amp;OSUILocale=en-US&amp;InstallationType=Client&amp;OSArchitecture=AMD64&amp;IsRetailOS=1&amp;OSVersion=10.0.22621.1&amp;App=WU_STORE&amp;AppVer=10.0.22621.1&amp;TelemetryLevel=1";
const INSTALLED_IDS: &str = "1,2,3,11,19,544,549,2359974,2359977,5169044,8788830,23110993,23110994,54341900,54343656,59830006,59830007,59830008,60484010,62450018,62450019,62450020,66027979,66053150,97657898,98822896,98959022,98959023,98959024,98959025,98959026,104433538,104900364,105489019,117765322,129905029,130040031,132387090,132393049,133399034,138537048,140377312,143747671,158941041,158941042,158941043,158941044,159123858,159130928,164836897,164847386,164848327,164852241,164852246,164852252,164852253";
/// Package selection uses the Windows build the FE3 attributes advertise.
const OS_BUILD: u16 = 22621;
const MAX_CATALOG_BYTES: usize = 4 * 1024 * 1024;
const MAX_FE3_BYTES: usize = 16 * 1024 * 1024;
const MAX_PACKAGE_BYTES: u64 = 512 * 1024 * 1024;

fn safe_package_name(raw: &str) -> Option<String> {
    let trimmed = raw.trim();
    if trimmed.is_empty()
        || trimmed != raw
        || trimmed.len() > 180
        || trimmed.contains(['/', '\\', ':', '*', '?', '"', '<', '>', '|'])
        || trimmed.chars().any(char::is_control)
        || trimmed == "."
        || trimmed == ".."
        || trimmed.ends_with('.')
        || trimmed.ends_with(' ')
    {
        return None;
    }
    let stem = trimmed.split('.').next().unwrap_or("").to_ascii_uppercase();
    if matches!(
        stem.as_str(),
        "CON"
            | "PRN"
            | "AUX"
            | "NUL"
            | "COM1"
            | "COM2"
            | "COM3"
            | "COM4"
            | "COM5"
            | "COM6"
            | "COM7"
            | "COM8"
            | "COM9"
            | "LPT1"
            | "LPT2"
            | "LPT3"
            | "LPT4"
            | "LPT5"
            | "LPT6"
            | "LPT7"
            | "LPT8"
            | "LPT9"
    ) {
        return None;
    }
    Some(trimmed.to_string())
}

fn valid_package_digest(raw: &str) -> bool {
    raw.len() >= 16
        && raw.len() <= 128
        && raw
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'+' | b'/' | b'='))
}

async fn read_limited(
    response: reqwest::Response,
    limit: usize,
    label: &str,
) -> Result<Vec<u8>, String> {
    let mut response = response;
    if response
        .content_length()
        .is_some_and(|length| length > limit as u64)
    {
        return Err(format!("{label}过大"));
    }
    let mut bytes = Vec::new();
    while let Some(chunk) = response
        .chunk()
        .await
        .map_err(|error| format!("读取{label}失败：{error}"))?
    {
        if chunk.len() > limit - bytes.len() {
            return Err(format!("{label}过大"));
        }
        bytes.extend_from_slice(&chunk);
    }
    Ok(bytes)
}

#[derive(Clone, Debug, Default)]
pub struct Outcome {
    /// The decoder answers immediately; false means "installed, restart to use".
    pub active: bool,
}

pub fn decoder_available() -> bool {
    fp_playback::hevc_decoder_available()
}

struct CatalogPackage {
    full_name: String,
    min_build: u16,
}

#[derive(Clone)]
struct UpdateFile {
    name: String,
    digest: String,
    size: i64,
    update_id: String,
    revision: String,
    url: String,
}

/// Removes the per-process download directory on every exit path (success,
/// error, or early return) so a failed install cannot leave an appxbundle in
/// `%TEMP%`.
struct TempDir {
    path: PathBuf,
    cleaned: bool,
}

impl TempDir {
    fn new(path: PathBuf) -> Self {
        Self {
            path,
            cleaned: false,
        }
    }

    fn remove(&mut self) {
        if !self.cleaned {
            let _ = std::fs::remove_dir_all(&self.path);
            self.cleaned = true;
        }
    }
}

impl Drop for TempDir {
    fn drop(&mut self) {
        self.remove();
    }
}

fn temp_dir() -> PathBuf {
    std::env::temp_dir().join(format!("freeplayer2-hevc-{}", std::process::id()))
}

/// Downloads and deploys the extension. `progress` is 0..=100.
pub async fn install(progress: &mut (dyn FnMut(u32) + Send)) -> Result<Outcome, String> {
    if decoder_available() {
        return Ok(Outcome { active: true });
    }
    let client = reqwest::Client::builder()
        .connect_timeout(Duration::from_secs(15))
        .timeout(Duration::from_secs(600))
        .user_agent("FreePlayer2")
        .build()
        .map_err(|error| format!("创建下载客户端失败：{error}"))?;
    progress(2);
    let debug = std::env::var_os("FP_HEVC_DEBUG").is_some();
    let (category, packages) = store_catalog(&client).await?;
    if debug {
        eprintln!(
            "catalog {category}: {:?}",
            packages
                .iter()
                .map(|package| (&package.full_name, package.min_build))
                .collect::<Vec<_>>()
        );
    }
    progress(10);
    let files = fe3_files(&client, &category).await?;
    if debug {
        eprintln!(
            "fe3 files: {:?}",
            files
                .values()
                .map(|file| (&file.name, file.size, &file.digest))
                .collect::<Vec<_>>()
        );
    }
    progress(25);
    let chosen = packages
        .iter()
        .filter(|package| package.min_build <= OS_BUILD)
        .find_map(|package| files.get(&package.full_name).cloned());
    let mut file = chosen.ok_or_else(|| "微软商店目录里没有适合本机的 HEVC 包".to_string())?;
    file.url = fe3_file_url(&client, &file.update_id, &file.revision, &file.digest).await?;
    progress(30);
    let mut temp = TempDir::new(temp_dir());
    let path = download(&client, &file, progress).await?;
    progress(95);
    let deploy_path = path.clone();
    tokio::task::spawn_blocking(move || deploy(&deploy_path))
        .await
        .map_err(|error| format!("安装任务失败：{error}"))??;
    temp.remove();
    fp_playback::refresh_decoder_cache();
    for _ in 0..10 {
        if fp_playback::probe_hevc_decoder() {
            progress(100);
            return Ok(Outcome { active: true });
        }
        std::thread::sleep(Duration::from_millis(200));
    }
    progress(100);
    Ok(Outcome { active: false })
}

async fn store_catalog(client: &reqwest::Client) -> Result<(String, Vec<CatalogPackage>), String> {
    let url = CATALOG_URL.replace("%s", PRODUCT_ID);
    let response = client
        .get(&url)
        .timeout(Duration::from_secs(20))
        .send()
        .await
        .map_err(|error| format!("读取微软商店目录失败：{error}"))?;
    if !response.status().is_success() {
        return Err(format!("读取微软商店目录失败：HTTP {}", response.status()));
    }
    let bytes = read_limited(response, MAX_CATALOG_BYTES, "微软商店目录").await?;
    let value: Value =
        serde_json::from_slice(&bytes).map_err(|error| format!("微软商店目录格式错误：{error}"))?;
    let skus = value
        .get("Product")
        .and_then(|product| product.get("DisplaySkuAvailabilities"))
        .and_then(Value::as_array)
        .ok_or_else(|| "微软商店目录缺少商品信息".to_string())?;
    for sku in skus {
        let properties = match sku.get("Sku").and_then(|sku| sku.get("Properties")) {
            Some(properties) => properties,
            None => continue,
        };
        let category = properties
            .get("FulfillmentData")
            .and_then(|data| data.get("WuCategoryId"))
            .and_then(Value::as_str)
            .unwrap_or("");
        if category.is_empty() {
            continue;
        }
        let mut packages: Vec<CatalogPackage> = properties
            .get("Packages")
            .and_then(Value::as_array)
            .map(|list| {
                list.iter()
                    .filter_map(|package| {
                        let full_name = package.get("PackageFullName")?.as_str()?.to_string();
                        let mut min_build = 0u16;
                        if let Some(dependencies) = package
                            .get("PlatformDependencies")
                            .and_then(Value::as_array)
                        {
                            for dependency in dependencies {
                                let platform = dependency
                                    .get("PlatformName")
                                    .and_then(Value::as_str)
                                    .unwrap_or("");
                                if platform == "Windows.Universal" || platform == "Windows.Desktop"
                                {
                                    min_build = dependency
                                        .get("MinVersion")
                                        .and_then(Value::as_u64)
                                        .map(|version| (version >> 16) as u16)
                                        .unwrap_or(0);
                                }
                            }
                        }
                        Some(CatalogPackage {
                            full_name,
                            min_build,
                        })
                    })
                    .collect()
            })
            .unwrap_or_default();
        packages.sort_by_key(|package| std::cmp::Reverse(package_version(&package.full_name)));
        if !packages.is_empty() {
            return Ok((category.to_string(), packages));
        }
    }
    Err("微软商店目录没有 HEVC 包的下载信息".to_string())
}

fn package_version(full_name: &str) -> u64 {
    let mut parts = full_name.split('_');
    let _name = parts.next();
    let Some(version) = parts.next() else {
        return 0;
    };
    let mut value = 0u64;
    for part in version.split('.').take(4) {
        let number: u64 = part.parse().unwrap_or(0);
        value = (value << 16) | (number & 0xffff);
    }
    value
}

async fn fe3_files(
    client: &reqwest::Client,
    category: &str,
) -> Result<std::collections::HashMap<String, UpdateFile>, String> {
    let cookie = fe3_call(
        client,
        FE3_URL,
        "GetCookie",
        &format!(
            "<GetCookie xmlns=\"{FE3_NS}\"><oldCookie></oldCookie><lastChange>2015-10-21T17:01:07.1472913Z</lastChange><currentTime>{}</currentTime><protocolVersion>1.40</protocolVersion></GetCookie>",
            utc_iso()
        ),
    )
    .await?;
    let encrypted = element_text(&cookie, "EncryptedData");
    if encrypted.is_empty() {
        return Err("微软更新服务没有返回下载凭据".to_string());
    }
    let mut ids = String::new();
    for id in INSTALLED_IDS.split(',') {
        ids.push_str(&format!("<int>{id}</int>"));
    }
    let body = format!(
        "<SyncUpdates xmlns=\"{FE3_NS}\"><cookie><Expiration>2045-03-11T02:02:48Z</Expiration><EncryptedData>{encrypted}</EncryptedData></cookie><parameters><ExpressQuery>false</ExpressQuery><InstalledNonLeafUpdateIDs>{ids}</InstalledNonLeafUpdateIDs><SkipSoftwareSync>false</SkipSoftwareSync><NeedTwoGroupOutOfScopeUpdates>true</NeedTwoGroupOutOfScopeUpdates><FilterAppCategoryIds><CategoryIdentifier><Id>{category}</Id></CategoryIdentifier></FilterAppCategoryIds><TreatAppCategoryIdsAsInstalled>true</TreatAppCategoryIdsAsInstalled><AlsoPerformRegularSync>false</AlsoPerformRegularSync><ComputerSpec/><ExtendedUpdateInfoParameters><XmlUpdateFragmentTypes><XmlUpdateFragmentType>Extended</XmlUpdateFragmentType></XmlUpdateFragmentTypes><Locales><string>en-US</string><string>en</string></Locales></ExtendedUpdateInfoParameters><ClientPreferredLanguages><string>en-US</string></ClientPreferredLanguages><ProductsParameters><SyncCurrentVersionOnly>false</SyncCurrentVersionOnly><DeviceAttributes>{DEVICE_ATTRIBUTES}</DeviceAttributes><CallerAttributes>Interactive=1;IsSeeker=0;</CallerAttributes><Products/></ProductsParameters></parameters></SyncUpdates>"
    );
    let response = fe3_call(client, FE3_URL, "SyncUpdates", &body).await?;
    if std::env::var_os("FP_HEVC_DEBUG").is_some() {
        let _ = std::fs::write(std::env::temp_dir().join("fp-hevc-sync.xml"), &response);
    }
    let mut identity = std::collections::HashMap::new();
    for (attrs, inner) in elements(&response, "UpdateInfo") {
        let _ = attrs;
        let id = element_text(&inner, "ID");
        if id.is_empty() {
            continue;
        }
        let xml = element_text(&inner, "Xml");
        if let Some((ident_attrs, _)) = elements(&xml, "UpdateIdentity").into_iter().next() {
            identity.insert(
                id,
                (
                    attribute(&ident_attrs, "UpdateID"),
                    attribute(&ident_attrs, "RevisionNumber"),
                ),
            );
        }
    }
    let mut files = std::collections::HashMap::new();
    for (attrs, inner) in elements(&response, "Update") {
        let _ = attrs;
        let id = element_text(&inner, "ID");
        let Some((update_id, revision)) = identity.get(&id) else {
            continue;
        };
        let xml = element_text(&inner, "Xml");
        for (file_attrs, _) in elements(&xml, "File") {
            let Some(name) =
                safe_package_name(&attribute(&file_attrs, "InstallerSpecificIdentifier"))
            else {
                continue;
            };
            let digest = attribute(&file_attrs, "Digest");
            if !valid_package_digest(&digest) {
                continue;
            }
            files.insert(
                name.clone(),
                UpdateFile {
                    name,
                    digest,
                    size: attribute(&file_attrs, "Size").parse().unwrap_or(0),
                    update_id: update_id.clone(),
                    revision: revision.clone(),
                    url: String::new(),
                },
            );
        }
    }
    Ok(files)
}

async fn fe3_file_url(
    client: &reqwest::Client,
    update_id: &str,
    revision: &str,
    digest: &str,
) -> Result<String, String> {
    let body = format!(
        "<GetExtendedUpdateInfo2 xmlns=\"{FE3_NS}\"><updateIDs><UpdateIdentity><UpdateID>{update_id}</UpdateID><RevisionNumber>{revision}</RevisionNumber></UpdateIdentity></updateIDs><infoTypes><XmlUpdateFragmentType>FileUrl</XmlUpdateFragmentType><XmlUpdateFragmentType>FileDecryption</XmlUpdateFragmentType></infoTypes><deviceAttributes>{DEVICE_ATTRIBUTES}</deviceAttributes></GetExtendedUpdateInfo2>"
    );
    let response = fe3_call(client, FE3_SECURED_URL, "GetExtendedUpdateInfo2", &body).await?;
    for (_attrs, inner) in elements(&response, "FileLocation") {
        let file_digest = element_text(&inner, "FileDigest");
        let url = element_text(&inner, "Url");
        if file_digest == digest && !url.is_empty() {
            return Ok(url);
        }
    }
    Err("微软更新服务没有给出 HEVC 包的下载地址".to_string())
}

async fn fe3_call(
    client: &reqwest::Client,
    target: &str,
    action: &str,
    body: &str,
) -> Result<String, String> {
    let now = SystemTime::now();
    let created = iso_at(now);
    let expires = iso_at(now + Duration::from_secs(300));
    let envelope = format!(
        "<s:Envelope xmlns:a=\"http://www.w3.org/2005/08/addressing\" xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\"><s:Header><a:Action s:mustUnderstand=\"1\">http://www.microsoft.com/SoftwareDistribution/Server/ClientWebService/{action}</a:Action><a:MessageID>urn:uuid:{}</a:MessageID><a:To s:mustUnderstand=\"1\">{target}</a:To><o:Security s:mustUnderstand=\"1\" xmlns:o=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd\"><Timestamp xmlns=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd\"><Created>{created}</Created><Expires>{expires}</Expires></Timestamp><wuws:WindowsUpdateTicketsToken wsu:id=\"ClientMSA\" xmlns:wsu=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd\" xmlns:wuws=\"http://schemas.microsoft.com/msus/2014/10/WindowsUpdateAuthorization\"><TicketType Name=\"MSA\" Version=\"1.0\" Policy=\"MBI_SSL\"><User/></TicketType></wuws:WindowsUpdateTicketsToken></o:Security></s:Header><s:Body>{body}</s:Body></s:Envelope>",
        message_id()
    );
    let response = client
        .post(target)
        .timeout(Duration::from_secs(30))
        .header("Content-Type", "application/soap+xml; charset=utf-8")
        .body(envelope)
        .send()
        .await
        .map_err(|error| format!("连接微软更新服务失败：{error}"))?;
    if !response.status().is_success() {
        return Err(format!("微软更新服务返回 HTTP {}", response.status()));
    }
    let bytes = read_limited(response, MAX_FE3_BYTES, "微软更新服务响应").await?;
    Ok(String::from_utf8_lossy(&bytes).to_string())
}

async fn download(
    client: &reqwest::Client,
    file: &UpdateFile,
    progress: &mut (dyn FnMut(u32) + Send),
) -> Result<PathBuf, String> {
    let dir = temp_dir();
    if dir.exists() {
        let _ = std::fs::remove_dir_all(&dir);
    }
    std::fs::create_dir_all(&dir).map_err(|error| format!("创建临时目录失败：{error}"))?;
    let name = safe_package_name(&file.name).ok_or_else(|| "HEVC 扩展文件名无效".to_string())?;
    if file.size < 0 || file.size as u64 > MAX_PACKAGE_BYTES || !valid_package_digest(&file.digest)
    {
        return Err("HEVC 扩展信息无效".to_string());
    }
    let path = dir.join(format!("{name}.appxbundle"));
    let response = client
        .get(&file.url)
        .send()
        .await
        .map_err(|error| format!("下载 HEVC 扩展失败：{error}"))?;
    if !response.status().is_success() {
        return Err(format!("下载 HEVC 扩展失败：HTTP {}", response.status()));
    }
    if response
        .content_length()
        .is_some_and(|length| length > MAX_PACKAGE_BYTES)
    {
        return Err("HEVC 扩展过大".to_string());
    }
    let total = if file.size > 0 {
        file.size as u64
    } else {
        response.content_length().unwrap_or(0)
    };
    let max_received = if file.size > 0 {
        file.size as u64
    } else {
        MAX_PACKAGE_BYTES
    };
    let mut output =
        std::fs::File::create(&path).map_err(|error| format!("写入 HEVC 扩展失败：{error}"))?;
    let mut hasher = Sha1::new();
    let mut received = 0u64;
    let mut response = response;
    while let Some(chunk) = response
        .chunk()
        .await
        .map_err(|error| format!("下载 HEVC 扩展中断：{error}"))?
    {
        let next = received.saturating_add(chunk.len() as u64);
        if next > max_received {
            drop(output);
            let _ = std::fs::remove_file(&path);
            return Err("HEVC 扩展过大".to_string());
        }
        output
            .write_all(&chunk)
            .map_err(|error| format!("写入 HEVC 扩展失败：{error}"))?;
        hasher.update(&chunk);
        received = next;
        let done = received
            .saturating_mul(60)
            .checked_div(total)
            .unwrap_or(0)
            .min(60);
        progress(30 + done as u32);
    }
    output
        .flush()
        .map_err(|error| format!("写入 HEVC 扩展失败：{error}"))?;
    drop(output);
    if file.size > 0 && received != file.size as u64 {
        let _ = std::fs::remove_file(&path);
        return Err(format!(
            "HEVC 扩展下载不完整：{received} / {} 字节",
            file.size
        ));
    }
    let digest = base64(&hasher.finalize()[..]);
    if !valid_package_digest(&file.digest) || digest != file.digest {
        let _ = std::fs::remove_file(&path);
        return Err("HEVC 扩展校验失败：SHA-1 不匹配".to_string());
    }
    Ok(path)
}

fn deploy(path: &PathBuf) -> Result<(), String> {
    const CREATE_NO_WINDOW: u32 = 0x0800_0000;
    use std::os::windows::process::CommandExt;
    let script = "$ErrorActionPreference='Stop'\n$ProgressPreference='SilentlyContinue'\ntry { Add-AppxPackage -Path $env:FP_HEVC_PACKAGE; 'done' } catch { 'error 0x{0:X8} {1}' -f $_.Exception.HResult, $_.Exception.Message; exit 1 }";
    let encoded = encode_powershell(script);
    let powershell = std::env::var("SystemRoot")
        .map(|root| PathBuf::from(root).join("System32/WindowsPowerShell/v1.0/powershell.exe"))
        .unwrap_or_else(|_| PathBuf::from("powershell.exe"));
    let output = std::process::Command::new(powershell)
        .args([
            "-NoProfile",
            "-NonInteractive",
            "-ExecutionPolicy",
            "Bypass",
            "-EncodedCommand",
            &encoded,
        ])
        .env("FP_HEVC_PACKAGE", path)
        .creation_flags(CREATE_NO_WINDOW)
        .output()
        .map_err(|error| format!("启动 PowerShell 失败：{error}"))?;
    let text = String::from_utf8_lossy(&output.stdout);
    let last = text
        .lines()
        .map(str::trim)
        .rfind(|line| !line.is_empty())
        .unwrap_or("");
    if last == "done" {
        return Ok(());
    }
    Err(if last.is_empty() {
        "安装 HEVC 扩展失败：PowerShell 没有返回结果".to_string()
    } else {
        format!("安装 HEVC 扩展失败：{last}")
    })
}

fn encode_powershell(script: &str) -> String {
    let mut bytes = Vec::with_capacity(script.len() * 2);
    for unit in script.encode_utf16() {
        bytes.extend_from_slice(&unit.to_le_bytes());
    }
    base64(&bytes)
}

fn base64(data: &[u8]) -> String {
    const TABLE: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::with_capacity(data.len().div_ceil(3) * 4);
    for chunk in data.chunks(3) {
        let b = [
            chunk[0],
            chunk.get(1).copied().unwrap_or(0),
            chunk.get(2).copied().unwrap_or(0),
        ];
        let n = (u32::from(b[0]) << 16) | (u32::from(b[1]) << 8) | u32::from(b[2]);
        out.push(TABLE[(n >> 18) as usize & 63] as char);
        out.push(TABLE[(n >> 12) as usize & 63] as char);
        out.push(if chunk.len() > 1 {
            TABLE[(n >> 6) as usize & 63] as char
        } else {
            '='
        });
        out.push(if chunk.len() > 2 {
            TABLE[n as usize & 63] as char
        } else {
            '='
        });
    }
    out
}

fn message_id() -> String {
    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|duration| duration.as_nanos())
        .unwrap_or(0);
    let pid = u128::from(std::process::id());
    let a = (nanos >> 96) as u32;
    let b = (nanos >> 80) as u16;
    let c = ((nanos >> 64) as u16 & 0x0fff) | 0x4000;
    let d = ((nanos >> 48) as u16 & 0x3fff) | 0x8000;
    let e = ((nanos as u64) << 16) ^ pid.wrapping_mul(0x9e37_79b9) as u64;
    format!("{a:08x}-{b:04x}-{c:04x}-{d:04x}-{e:012x}")
}

fn iso_at(time: SystemTime) -> String {
    let seconds = time
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs() as i64;
    let days = seconds.div_euclid(86_400);
    let of_day = seconds.rem_euclid(86_400);
    let (year, month, day) = civil_from_days(days);
    format!(
        "{year:04}-{month:02}-{day:02}T{:02}:{:02}:{:02}.000Z",
        of_day / 3600,
        (of_day % 3600) / 60,
        of_day % 60
    )
}

fn utc_iso() -> String {
    iso_at(SystemTime::now())
}

fn civil_from_days(days: i64) -> (i64, i64, i64) {
    let z = days + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    (if m <= 2 { y + 1 } else { y }, m, d)
}

/// (attributes, inner XML) of every element whose local name is `local`.
fn elements(xml: &str, local: &str) -> Vec<(String, String)> {
    let mut out = Vec::new();
    let mut pos = 0usize;
    while let Some(start) = xml[pos..].find('<').map(|index| pos + index) {
        if xml[start..].starts_with("<!--") {
            pos = xml[start..]
                .find("-->")
                .map(|index| start + index + 3)
                .unwrap_or(xml.len());
            continue;
        }
        if xml[start..].starts_with("<?") {
            pos = xml[start..]
                .find("?>")
                .map(|index| start + index + 2)
                .unwrap_or(xml.len());
            continue;
        }
        if xml[start..].starts_with("<!") {
            pos = xml[start..]
                .find('>')
                .map(|index| start + index + 1)
                .unwrap_or(xml.len());
            continue;
        }
        let Some(end) = tag_end(xml, start) else {
            break;
        };
        let raw = &xml[start + 1..end];
        let trimmed = raw.trim();
        if trimmed.starts_with('/') {
            pos = end + 1;
            continue;
        }
        let name = trimmed
            .split(|ch: char| ch.is_whitespace() || ch == '/')
            .next()
            .unwrap_or("");
        if local_name(name) != local {
            pos = end + 1;
            continue;
        }
        let self_closing = trimmed.ends_with('/');
        if self_closing {
            out.push((trimmed.to_string(), String::new()));
            pos = end + 1;
            continue;
        }
        let attrs = trimmed.trim_end_matches('/').to_string();
        match closing_tag(xml, end + 1, local) {
            Some((inner_start, close_start, close_end)) => {
                out.push((attrs, xml[inner_start..close_start].to_string()));
                pos = close_end;
            }
            None => {
                out.push((attrs, xml[end + 1..].to_string()));
                break;
            }
        }
    }
    out
}

fn tag_end(xml: &str, start: usize) -> Option<usize> {
    let mut quote = None;
    for (offset, ch) in xml[start..].char_indices() {
        match ch {
            '"' | '\'' if quote.is_none() => quote = Some(ch),
            c if Some(c) == quote => quote = None,
            '>' if quote.is_none() => return Some(start + offset),
            _ => {}
        }
    }
    None
}

fn closing_tag(xml: &str, from: usize, local: &str) -> Option<(usize, usize, usize)> {
    let mut pos = from;
    while let Some(index) = xml[pos..].find("</") {
        let start = pos + index;
        let end = xml[start..].find('>').map(|offset| start + offset)?;
        let name = xml[start + 2..end].trim();
        if local_name(name) == local {
            return Some((from, start, end + 1));
        }
        pos = end + 1;
    }
    None
}

fn local_name(name: &str) -> &str {
    name.rsplit(':').next().unwrap_or(name)
}

fn attribute(attrs: &str, name: &str) -> String {
    let mut pos = 0usize;
    while let Some(index) = attrs[pos..].find(name) {
        let start = pos + index;
        let before = attrs[..start].chars().next_back();
        let after = attrs[start + name.len()..].chars().next();
        let boundary = before
            .map(|ch| ch.is_whitespace() || ch == '<' || ch == '/')
            .unwrap_or(true)
            && after == Some('=');
        if !boundary {
            pos = start + name.len();
            continue;
        }
        let mut rest = &attrs[start + name.len() + 1..];
        rest = rest.trim_start();
        let quote = rest.chars().next();
        let Some(quote @ ('"' | '\'')) = quote else {
            let end = rest
                .find(|ch: char| ch.is_whitespace() || ch == '/' || ch == '>')
                .unwrap_or(rest.len());
            return unescape(rest[..end].trim());
        };
        rest = &rest[1..];
        let end = rest.find(quote).unwrap_or(rest.len());
        return unescape(&rest[..end]);
    }
    String::new()
}

fn element_text(xml: &str, local: &str) -> String {
    let Some((_attrs, inner)) = elements(xml, local).into_iter().next() else {
        return String::new();
    };
    let trimmed = inner.trim();
    if let Some(rest) = trimmed.strip_prefix("<![CDATA[") {
        return rest.split("]]>").next().unwrap_or("").to_string();
    }
    unescape(trimmed)
}

fn unescape(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    let mut rest = text;
    while let Some(index) = rest.find('&') {
        out.push_str(&rest[..index]);
        rest = &rest[index..];
        let Some(end) = rest.find(';') else {
            out.push_str(rest);
            return out;
        };
        let entity = &rest[1..end];
        let replacement = match entity {
            "amp" => Some('&'),
            "lt" => Some('<'),
            "gt" => Some('>'),
            "quot" => Some('"'),
            "apos" => Some('\''),
            _ if entity.starts_with("#x") => u32::from_str_radix(&entity[2..], 16)
                .ok()
                .and_then(char::from_u32),
            _ if entity.starts_with('#') => entity[1..].parse().ok().and_then(char::from_u32),
            _ => None,
        };
        match replacement {
            Some(ch) => out.push(ch),
            None => out.push_str(&rest[..=end]),
        }
        rest = &rest[end + 1..];
    }
    out.push_str(rest);
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn base64_matches_known_vectors() {
        assert_eq!(base64(b""), "");
        assert_eq!(base64(b"f"), "Zg==");
        assert_eq!(base64(b"fo"), "Zm8=");
        assert_eq!(base64(b"foo"), "Zm9v");
        assert_eq!(base64(b"foobar"), "Zm9vYmFy");
    }

    #[test]
    fn reads_attributes_and_escaped_xml() {
        let xml = r#"<UpdateInfo ID="7"><Xml>&lt;UpdateIdentity UpdateID="u1" RevisionNumber="2"/&gt;</Xml></UpdateInfo>"#;
        let blocks = elements(xml, "UpdateInfo");
        assert_eq!(blocks.len(), 1);
        assert_eq!(attribute(&blocks[0].0, "ID"), "7");
        let inner = element_text(&blocks[0].1, "Xml");
        assert!(inner.starts_with("<UpdateIdentity"));
        assert_eq!(attribute(&inner, "UpdateID"), "u1");
        assert_eq!(attribute(&inner, "RevisionNumber"), "2");
    }

    #[test]
    fn reads_url_with_namespace_prefix() {
        let xml = r#"<h:FileLocation><h:FileDigest>abc=</h:FileDigest><h:Url>http://x/y?a=1&amp;b=2</h:Url></h:FileLocation>"#;
        let blocks = elements(xml, "FileLocation");
        assert_eq!(element_text(&blocks[0].1, "FileDigest"), "abc=");
        assert_eq!(element_text(&blocks[0].1, "Url"), "http://x/y?a=1&b=2");
    }

    #[test]
    fn reads_cdata() {
        let xml = "<Xml><![CDATA[<UpdateIdentity UpdateID=\"u\" RevisionNumber=\"1\"/>]]></Xml>";
        assert_eq!(
            element_text(xml, "Xml"),
            "<UpdateIdentity UpdateID=\"u\" RevisionNumber=\"1\"/>"
        );
    }

    #[test]
    fn parses_package_versions() {
        assert!(
            package_version("Microsoft.HEVCVideoExtensions_2.4.170.0_neutral_~_8wekyb3d8bbwe")
                > package_version(
                    "Microsoft.HEVCVideoExtensions_2.4.149.0_neutral_~_8wekyb3d8bbwe"
                )
        );
    }

    #[test]
    fn temp_dir_guard_cleans_failed_install_artifacts() {
        let stamp = std::time::SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|value| value.as_nanos())
            .unwrap_or(0);
        let dir = std::env::temp_dir().join(format!("fp-hevc-test-{stamp}"));
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(dir.join("package.appxbundle"), b"partial").unwrap();
        {
            let _guard = TempDir::new(dir.clone());
        }
        assert!(!dir.exists());

        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(dir.join("package.appxbundle"), b"partial").unwrap();
        let mut guard = TempDir::new(dir.clone());
        guard.remove();
        assert!(!dir.exists());
        drop(guard);
    }
}

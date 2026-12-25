//! Host-owned Hongguo account transport for the V2 source. It implements the
//! official passport QR/SMS and hglogin browser-session flows while keeping
//! credentials out of JavaScript; JS only receives a sanitized Cookie and
//! x-tt-token for signed read requests.

use std::collections::{BTreeMap, HashMap};
use std::io::Read;
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Mutex;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use fp_protocol::{LoginQr, SmsLoginSession};
use reqwest::header::{HeaderMap, ACCEPT, ORIGIN, REFERER, SET_COOKIE, USER_AGENT};
use reqwest::{Client, Response, StatusCode};
use serde_json::{json, Value};
use url::Url;

const PASSPORT_BASE: &str = "https://hongguoduanju.com";
const PASSPORT_AID: &str = "513755";
const HGLOGIN_BASE: &str = "https://hglogin.8a5.cn";
const PASSPORT_UA: &str = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36";
const WEB_UA: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
const SESSION_COOKIE_NAMES: &[&str] = &[
    "sessionid",
    "sessionid_ss",
    "sid_tt",
    "sid_guard",
    "sid_ucp_v1",
    "ssid_ucp_v1",
    "tt_sessionid",
];
const AUTH_COOKIE_NAMES: &[&str] = &[
    "sessionid",
    "sessionid_ss",
    "sid_tt",
    "sid_guard",
    "sid_ucp_v1",
    "ssid_ucp_v1",
    "tt_sessionid",
    "uid_tt",
    "uid_tt_ss",
    "passport_csrf_token",
    "passport_auth_status",
    "passport_auth_status_ss",
];

static ID_COUNTER: AtomicU64 = AtomicU64::new(1);

#[derive(Clone, Debug, Default)]
pub struct V2AuthSession {
    pub cookie: String,
    pub token: String,
    pub user_id: String,
    pub user_name: String,
    pub avatar: String,
}

#[derive(Clone, Debug, Default)]
pub struct V2AuthCandidate {
    pub cookie: String,
    pub token: String,
    pub user_id: String,
    pub user_name: String,
    pub avatar: String,
}

pub struct V2QrPoll {
    pub status: String,
    pub description: String,
    pub candidate: Option<V2AuthCandidate>,
}

pub struct V2BrowserPoll {
    pub status: String,
    pub description: String,
    pub candidate: Option<V2AuthCandidate>,
    pub user_id: String,
    pub user_name: String,
    pub avatar: String,
}

#[derive(Clone, Default)]
struct CookieSet {
    by_domain: HashMap<String, BTreeMap<String, String>>,
}

impl CookieSet {
    fn capture(&mut self, response: &Response) {
        let host = response.url().host_str().unwrap_or("").to_ascii_lowercase();
        for value in response.headers().get_all(SET_COOKIE).iter() {
            let Ok(raw) = value.to_str() else { continue };
            let first = raw.split(';').next().unwrap_or("");
            let Some((name, val)) = first.split_once('=') else {
                continue;
            };
            let name = name.trim();
            let val = val.trim();
            if !valid_cookie_name(name) || !valid_header_token(val) {
                continue;
            }
            let mut domain_attr: Option<&str> = None;
            for attr in raw.split(';').skip(1) {
                let trimmed = attr.trim();
                if trimmed
                    .get(..7)
                    .is_some_and(|prefix| prefix.eq_ignore_ascii_case("domain="))
                {
                    domain_attr = Some(trimmed.get(7..).unwrap_or("").trim());
                }
            }
            let Some(key) = cookie_domain_key(&host, domain_attr) else {
                continue;
            };
            self.by_domain
                .entry(key)
                .or_default()
                .insert(name.to_string(), val.to_string());
        }
    }

    fn header(&self, host: &str) -> String {
        let key = host_key(host);
        self.by_domain
            .get(&key)
            .map(|map| {
                map.iter()
                    .map(|(k, v)| format!("{k}={v}"))
                    .collect::<Vec<_>>()
                    .join("; ")
            })
            .unwrap_or_default()
    }

    fn value(&self, host: &str, name: &str) -> String {
        self.by_domain
            .get(&host_key(host))
            .and_then(|map| map.get(name))
            .cloned()
            .unwrap_or_default()
    }

    fn all(&self) -> BTreeMap<String, String> {
        let mut out = BTreeMap::new();
        for map in self.by_domain.values() {
            for (k, v) in map {
                if out.get(k).is_none_or(String::is_empty) {
                    out.insert(k.clone(), v.clone());
                }
            }
        }
        out
    }
}

fn host_key(host: &str) -> String {
    let h = host.trim().trim_end_matches('.').to_ascii_lowercase();
    if h == "hongguoduanju.com" || h.ends_with(".hongguoduanju.com") {
        "hongguoduanju.com".to_string()
    } else if h == "security.snssdk.com" {
        "security.snssdk.com".to_string()
    } else {
        h
    }
}

fn cookie_domain_key(host: &str, domain_attr: Option<&str>) -> Option<String> {
    let h = host.trim().trim_end_matches('.').to_ascii_lowercase();
    if h.is_empty() {
        return None;
    }
    let attr = domain_attr
        .unwrap_or("")
        .trim()
        .trim_matches('.')
        .to_ascii_lowercase();
    if attr.is_empty() {
        return Some(host_key(&h));
    }
    if h != attr && !h.ends_with(&format!(".{attr}")) {
        return None;
    }
    Some(
        if attr == "hongguoduanju.com" || attr.ends_with(".hongguoduanju.com") {
            "hongguoduanju.com".to_string()
        } else if attr == "snssdk.com" || attr == "security.snssdk.com" {
            "security.snssdk.com".to_string()
        } else if attr.ends_with(".snssdk.com") {
            attr
        } else {
            h
        },
    )
}

fn trusted_qr_host(host: &str) -> bool {
    let h = host.trim().trim_end_matches('.').to_ascii_lowercase();
    h == "hongguoduanju.com"
        || h.ends_with(".hongguoduanju.com")
        || h == "snssdk.com"
        || h.ends_with(".snssdk.com")
        || h == "fqnovel.com"
        || h.ends_with(".fqnovel.com")
}

fn token_from_cookie(all: &BTreeMap<String, String>) -> String {
    for name in ["sessionid", "sessionid_ss", "sid_tt", "sid_guard"] {
        if let Some(value) = all.get(name).map(|v| v.trim()).filter(|v| !v.is_empty()) {
            return value.to_string();
        }
    }
    String::new()
}

#[derive(Clone)]
struct QrAttempt {
    token: String,
    cookies: CookieSet,
    candidate: Option<V2AuthCandidate>,
}

struct State {
    session: Option<V2AuthSession>,
    qr_attempts: HashMap<String, QrAttempt>,
    sms_pending: HashMap<String, CookieSet>,
}

pub struct V2Auth {
    path: PathBuf,
    client: Client,
    state: Mutex<State>,
}

impl V2Auth {
    pub fn new(path: PathBuf) -> Self {
        let client = Client::builder()
            .https_only(true)
            .redirect(reqwest::redirect::Policy::none())
            .retry(reqwest::retry::never())
            .timeout(Duration::from_secs(25))
            .connect_timeout(Duration::from_secs(15))
            .build()
            .unwrap_or_else(|_| Client::new());
        let session = read_session_text(&path)
            .and_then(|raw| serde_json::from_str::<Value>(&raw).ok())
            .and_then(|obj| {
                let cookie = str_at(&obj, "cookie")
                    .replace(['\r', '\n'], "")
                    .trim()
                    .to_string();
                let token = str_at(&obj, "token")
                    .chars()
                    .filter(|ch| !ch.is_control())
                    .collect::<String>()
                    .trim()
                    .to_string();
                if cookie.is_empty() && token.is_empty() {
                    None
                } else {
                    Some(V2AuthSession {
                        cookie,
                        token,
                        user_id: str_at(&obj, "user_id"),
                        user_name: str_at(&obj, "user_name"),
                        avatar: str_at(&obj, "avatar"),
                    })
                }
            });
        Self {
            path,
            client,
            state: Mutex::new(State {
                session,
                qr_attempts: HashMap::new(),
                sms_pending: HashMap::new(),
            }),
        }
    }

    pub fn session(&self) -> Option<V2AuthSession> {
        self.state
            .lock()
            .ok()
            .and_then(|state| state.session.clone())
    }

    pub fn save_session(&self, session: &V2AuthSession) {
        let value = json!({
            "cookie": session.cookie,
            "token": session.token,
            "user_id": session.user_id,
            "user_name": session.user_name,
            "avatar": session.avatar,
        });
        if let Some(parent) = self.path.parent() {
            let _ = std::fs::create_dir_all(parent);
        }
        let tmp = self.path.with_extension("json.tmp");
        if std::fs::write(&tmp, value.to_string()).is_ok() {
            let _ = std::fs::rename(&tmp, &self.path);
        }
        if let Ok(mut state) = self.state.lock() {
            state.session = Some(session.clone());
        }
    }

    pub fn clear_session(&self) {
        let _ = std::fs::remove_file(&self.path);
        if let Ok(mut state) = self.state.lock() {
            state.session = None;
            state.qr_attempts.clear();
            state.sms_pending.clear();
        }
    }

    // ------------------------------------------------------------------ QR

    pub async fn create_qr(&self) -> Result<LoginQr, String> {
        let mut cookies = CookieSet::default();
        let data = self.passport_get(&mut cookies, "get_qrcode", None).await?;
        let token = str_at(&data, "token");
        let image = str_at(&data, "qrcode");
        if token.is_empty() || image.is_empty() {
            return Err("扫码登录服务没有返回有效二维码，请刷新".into());
        }
        let id = next_id();
        if let Ok(mut state) = self.state.lock() {
            state.qr_attempts.insert(
                id.clone(),
                QrAttempt {
                    token,
                    cookies,
                    candidate: None,
                },
            );
            while state.qr_attempts.len() > 8 {
                let Some(oldest) = state.qr_attempts.keys().next().cloned() else {
                    break;
                };
                state.qr_attempts.remove(&oldest);
            }
        }
        let image = if image.starts_with("data:") || image.starts_with("http") {
            image
        } else {
            format!("data:image/png;base64,{image}")
        };
        let copy = copywriting(str_at(&data, "copywriting"));
        Ok(LoginQr {
            token: id,
            image,
            expire_at: qr_expiry(long_at(&data, "expire_time")),
            copywriting: copy,
        })
    }

    pub async fn poll_qr(&self, id: &str) -> Result<V2QrPoll, String> {
        let attempt = self
            .state
            .lock()
            .ok()
            .and_then(|state| state.qr_attempts.get(id).cloned());
        let Some(attempt) = attempt else {
            return Ok(V2QrPoll {
                status: "expired".into(),
                description: "二维码已过期".into(),
                candidate: None,
            });
        };
        let mut cookies = attempt.cookies.clone();
        let data = match self
            .passport_get(&mut cookies, "check_qrconnect", Some(&attempt.token))
            .await
        {
            Ok(data) => data,
            Err(error) if error == "expired" => {
                if let Ok(mut state) = self.state.lock() {
                    state.qr_attempts.remove(id);
                }
                return Ok(V2QrPoll {
                    status: "expired".into(),
                    description: "二维码已过期".into(),
                    candidate: None,
                });
            }
            Err(error) => return Err(error),
        };
        // Persist cookies set while polling so the next request (and the
        // confirmation redirect) uses the same session as a normal browser.
        if let Ok(mut state) = self.state.lock() {
            if let Some(stored) = state.qr_attempts.get_mut(id) {
                stored.cookies = cookies.clone();
            }
        }
        let status = str_at(&data, "status").trim().to_ascii_lowercase();
        let poll = match status.as_str() {
            "1" | "new" => V2QrPoll {
                status: "new".into(),
                description: "等待扫码…".into(),
                candidate: None,
            },
            "2" | "scanned" => V2QrPoll {
                status: "scanned".into(),
                description: "已扫码，请在手机上确认".into(),
                candidate: None,
            },
            "4" => {
                let next = str_at(&data, "token");
                if !next.is_empty() {
                    if let Ok(mut state) = self.state.lock() {
                        if let Some(stored) = state.qr_attempts.get_mut(id) {
                            stored.token = next;
                        }
                    }
                }
                V2QrPoll {
                    status: "expired".into(),
                    description: "二维码已刷新，请重新获取".into(),
                    candidate: None,
                }
            }
            "5" | "expired" => {
                if let Ok(mut state) = self.state.lock() {
                    state.qr_attempts.remove(id);
                }
                V2QrPoll {
                    status: "expired".into(),
                    description: "二维码已过期".into(),
                    candidate: None,
                }
            }
            "6" | "cancelled" | "canceled" | "rejected" | "refused" | "refuse" => {
                if let Ok(mut state) = self.state.lock() {
                    state.qr_attempts.remove(id);
                }
                V2QrPoll {
                    status: "cancelled".into(),
                    description: "已取消登录".into(),
                    candidate: None,
                }
            }
            "3" | "confirmed" => {
                if let Ok(mut state) = self.state.lock() {
                    if let Some(cached) = state
                        .qr_attempts
                        .get(id)
                        .and_then(|stored| stored.candidate.clone())
                    {
                        state.qr_attempts.remove(id);
                        return Ok(V2QrPoll {
                            status: "confirmed".into(),
                            description: "登录成功".into(),
                            candidate: Some(cached),
                        });
                    }
                }
                let candidate = self
                    .collect_qr_credentials(&mut cookies, &str_at(&data, "redirect_url"))
                    .await?;
                if let Ok(mut state) = self.state.lock() {
                    if let Some(stored) = state.qr_attempts.get_mut(id) {
                        stored.candidate = Some(candidate.clone());
                        stored.cookies = cookies.clone();
                    }
                    state.qr_attempts.remove(id);
                }
                V2QrPoll {
                    status: "confirmed".into(),
                    description: "登录成功".into(),
                    candidate: Some(candidate),
                }
            }
            _ => V2QrPoll {
                status: "failed".into(),
                description: if status.is_empty() {
                    "扫码登录状态异常，请刷新二维码".into()
                } else {
                    format!("扫码登录状态异常（{status}），请刷新二维码")
                },
                candidate: None,
            },
        };
        Ok(poll)
    }

    async fn collect_qr_credentials(
        &self,
        cookies: &mut CookieSet,
        redirect: &str,
    ) -> Result<V2AuthCandidate, String> {
        let mut x_token = String::new();
        let mut redirect_error = String::new();
        if !redirect.trim().is_empty() {
            match Url::parse(&format!("{PASSPORT_BASE}/")) {
                Ok(base) => match trusted_qr_url(&base, redirect.trim()) {
                    None => redirect_error = "扫码登录的授权地址无效".into(),
                    Some(mut target) => {
                        let mut hops = 0;
                        loop {
                            if hops >= 6 {
                                redirect_error = "登录确认跳转次数过多".into();
                                break;
                            }
                            hops += 1;
                            let mut headers = HeaderMap::new();
                            headers.insert(USER_AGENT, header(PASSPORT_UA));
                            headers.insert(REFERER, header(&format!("{PASSPORT_BASE}/")));
                            headers
                                .insert(ACCEPT, header("application/json, text/javascript, */*"));
                            let cookie = cookies.header(target.host_str().unwrap_or(""));
                            if !cookie.is_empty() {
                                headers.insert(reqwest::header::COOKIE, header(&cookie));
                            }
                            let response = match self
                                .client
                                .get(target.clone())
                                .headers(headers)
                                .send()
                                .await
                            {
                                Ok(response) => response,
                                Err(_) => {
                                    redirect_error =
                                        "暂时无法连接红果扫码登录服务，请稍后重试".into();
                                    break;
                                }
                            };
                            cookies.capture(&response);
                            if let Some(value) = response
                                .headers()
                                .get("x-tt-token")
                                .and_then(|v| v.to_str().ok())
                            {
                                if valid_header_token(value) {
                                    x_token = value.to_string();
                                }
                            }
                            let code = response.status();
                            if code.is_redirection() {
                                let location = response
                                    .headers()
                                    .get(reqwest::header::LOCATION)
                                    .and_then(|v| v.to_str().ok());
                                match location.and_then(|l| trusted_qr_url(&target, l)) {
                                    Some(next) => target = next,
                                    None => {
                                        redirect_error = "登录确认跳转无效".into();
                                        break;
                                    }
                                }
                            } else if code == StatusCode::OK {
                                break;
                            } else {
                                redirect_error = format!("登录确认失败（HTTP {}）", code.as_u16());
                                break;
                            }
                        }
                    }
                },
                Err(_) => redirect_error = "扫码登录的授权地址无效".into(),
            }
        }
        build_qr_candidate(cookies, &x_token).map_err(|error| {
            if redirect_error.is_empty() {
                error
            } else {
                redirect_error
            }
        })
    }

    async fn passport_get(
        &self,
        cookies: &mut CookieSet,
        endpoint: &str,
        token: Option<&str>,
    ) -> Result<Value, String> {
        let mut url = Url::parse(&format!("{PASSPORT_BASE}/passport/web/{endpoint}/"))
            .map_err(|_| "扫码登录服务地址无效".to_string())?;
        {
            let mut query = url.query_pairs_mut();
            query.append_pair("aid", PASSPORT_AID);
            query.append_pair("next", &format!("{PASSPORT_BASE}/"));
            query.append_pair("language", "zh");
            query.append_pair("is_from_ttaccountsdk", "1");
            query.append_pair("passport_jssdk_version", "3.4.10");
            query.append_pair("passport_jssdk_type", "normal");
            query.append_pair("account_sdk_source", "web");
            if let Some(token) = token {
                query.append_pair("token", token);
            }
        }
        let csrf = cookies.value("hongguoduanju.com", "passport_csrf_token");
        let mut headers = HeaderMap::new();
        headers.insert(USER_AGENT, header(PASSPORT_UA));
        headers.insert(ORIGIN, header(PASSPORT_BASE));
        headers.insert(REFERER, header(&format!("{PASSPORT_BASE}/")));
        headers.insert(ACCEPT, header("application/json, text/javascript"));
        let cookie = cookies.header("hongguoduanju.com");
        if !cookie.is_empty() {
            headers.insert(reqwest::header::COOKIE, header(&cookie));
        }
        if !csrf.is_empty() {
            headers.insert("x-tt-passport-csrf-token", header(&csrf));
        }
        let response = self
            .client
            .get(url)
            .headers(headers)
            .send()
            .await
            .map_err(|_| "暂时无法连接红果扫码登录服务，请稍后重试".to_string())?;
        cookies.capture(&response);
        if response.status() != StatusCode::OK {
            return Err("扫码登录服务暂时不可用，请稍后重试".into());
        }
        let raw = read_text_limited(response, 2 * 1024 * 1024)
            .await
            .map_err(|_| "扫码登录服务返回异常，请刷新二维码".to_string())?;
        let top: Value = serde_json::from_str(&raw)
            .map_err(|_| "扫码登录服务返回异常，请刷新二维码".to_string())?;
        let data = top
            .get("data")
            .filter(|v| v.is_object())
            .ok_or_else(|| "扫码登录服务返回异常，请刷新二维码".to_string())?;
        if let Some(captcha) = data.get("captcha") {
            if !captcha.is_null()
                && captcha.as_bool() != Some(false)
                && !captcha.as_str().unwrap_or("").is_empty()
            {
                return Err("官网要求额外安全验证，请稍后刷新二维码".into());
            }
        }
        let code = if int_at(data, "error_code") != 0 {
            int_at(data, "error_code")
        } else {
            int_at(&top, "code")
        };
        match code {
            0 => Ok(data.clone()),
            2035 => Err("expired".into()),
            other => Err(format!(
                "官网暂时无法完成扫码登录（错误码 {other}），请刷新二维码"
            )),
        }
    }

    // ------------------------------------------------------------ browser login

    pub async fn create_browser_session(&self) -> Result<SmsLoginSession, String> {
        let response = self
            .client
            .post(format!("{HGLOGIN_BASE}/api/session"))
            .header(ACCEPT, "application/json")
            .header(USER_AGENT, "FreePlayer")
            .json(&json!({"return_url": "freeplayer://login?session={session}&status={status}"}))
            .send()
            .await
            .map_err(|_| "创建浏览器登录会话失败，请稍后重试".to_string())?;
        let obj = hglogin_json(response, "创建浏览器登录会话失败").await?;
        let session_id = str_at(&obj, "session_id");
        let login_url = str_at(&obj, "login_url");
        if session_id.is_empty() || login_url.is_empty() {
            return Err("登录服务没有返回有效会话".into());
        }
        Ok(SmsLoginSession {
            session_id,
            login_url,
            status: {
                let s = str_at(&obj, "status");
                if s.is_empty() {
                    "new".into()
                } else {
                    s
                }
            },
            expire_at: long_at(&obj, "expire_at"),
            return_url: str_at(&obj, "return_url"),
            retry_time: 60,
            browser_required: true,
        })
    }

    pub async fn poll_browser(&self, session_id: &str) -> Result<V2BrowserPoll, String> {
        let id = session_id.trim();
        if id.is_empty()
            || id.len() > 512
            || id
                .bytes()
                .any(|b| b <= b' ' || b > b'~' || b == b'/' || b == b'\\')
        {
            return Err("缺少登录会话".into());
        }
        let url = format!("{HGLOGIN_BASE}/api/session/{}", url_encode_segment(id));
        let response = self
            .client
            .get(url)
            .header(ACCEPT, "application/json")
            .header(USER_AGENT, "FreePlayer")
            .send()
            .await
            .map_err(|_| "查询浏览器登录会话失败，请稍后重试".to_string())?;
        let obj = hglogin_json(response, "查询浏览器登录会话失败").await?;
        let status = str_at(&obj, "status");
        let mut description = str_at(&obj, "description");
        if description.is_empty() {
            description = str_at(&obj, "error");
        }
        let user = obj.get("user").filter(|v| v.is_object());
        let user_id = user.map(|u| str_at(u, "user_id")).unwrap_or_default();
        let user_name = user.map(|u| str_at(u, "user_name")).unwrap_or_default();
        let avatar = user.map(|u| str_at(u, "avatar")).unwrap_or_default();
        if status != "confirmed" {
            return Ok(V2BrowserPoll {
                status,
                description,
                candidate: None,
                user_id,
                user_name,
                avatar,
            });
        }
        let mut cookie = str_at(&obj, "cookie_header");
        if cookie.is_empty() {
            cookie = str_at(&obj, "cookie");
        }
        if cookie.is_empty() {
            if let Some(list) = obj.get("cookies").and_then(Value::as_array) {
                let parts: Vec<String> = list
                    .iter()
                    .filter_map(|c| {
                        let name = str_at(c, "name");
                        let value = str_at(c, "value");
                        (valid_cookie_name(&name) && valid_header_token(&value))
                            .then(|| format!("{name}={value}"))
                    })
                    .collect();
                cookie = parts.join("; ");
            }
        }
        cookie = sanitize_cookie_header(&cookie);
        if cookie.is_empty() {
            return Err("登录成功但登录服务未返回 Cookie".into());
        }
        let candidate = V2AuthCandidate {
            cookie,
            token: String::new(),
            user_id: user_id.clone(),
            user_name: user_name.clone(),
            avatar: avatar.clone(),
        };
        Ok(V2BrowserPoll {
            status,
            description,
            candidate: Some(candidate),
            user_id,
            user_name,
            avatar,
        })
    }

    // ----------------------------------------------------------- SMS web passport

    pub async fn send_sms_code(&self, mobile: &str) -> Result<String, String> {
        let digits = normalize_mobile(mobile).ok_or_else(|| "请输入 11 位手机号".to_string())?;
        let mut cookies = self
            .state
            .lock()
            .ok()
            .and_then(|state| state.sms_pending.get(&digits).cloned())
            .unwrap_or_default();
        let form = [
            ("mix_mode", "1".to_string()),
            ("mobile", encode_web_mobile(&digits)),
            ("type", "3731".into()),
            ("is6Digits", "1".into()),
            ("fixed_mix_mode", "1".into()),
        ];
        let top = self
            .web_passport_post("/passport/web/send_code/", &form, &mut cookies)
            .await?;
        if let Ok(mut state) = self.state.lock() {
            state.sms_pending.insert(digits, cookies);
        }
        let description = top
            .get("data")
            .map(|d| str_at(d, "description"))
            .unwrap_or_default();
        if !description.is_empty() && description != "success" && description != "SUCCESS" {
            Ok(description)
        } else {
            let message = str_at(&top, "message");
            Ok(
                if message.is_empty() || message == "success" || message == "SUCCESS" {
                    "验证码已发送".into()
                } else {
                    message
                },
            )
        }
    }

    pub async fn sms_login(&self, mobile: &str, code: &str) -> Result<V2AuthCandidate, String> {
        let digits = normalize_mobile(mobile).ok_or_else(|| "请输入 11 位手机号".to_string())?;
        let code = code.trim();
        if code.len() < 4 || code.len() > 6 || !code.bytes().all(|b| b.is_ascii_digit()) {
            return Err("请输入短信验证码".into());
        }
        let mut cookies = self
            .state
            .lock()
            .ok()
            .and_then(|state| state.sms_pending.get(&digits).cloned())
            .unwrap_or_default();
        let form = [
            ("mix_mode", "1".to_string()),
            ("mobile", encode_web_mobile(&digits)),
            ("code", encode_code(code)),
            ("type", "3731".into()),
            ("fixed_mix_mode", "1".into()),
        ];
        let top = self
            .web_passport_post("/passport/web/sms_login/", &form, &mut cookies)
            .await?;
        let data = top
            .get("data")
            .filter(|v| v.is_object())
            .ok_or_else(|| "网页端未返回账号数据".to_string())?;
        let all = cookies.all();
        let names: Vec<&String> = AUTH_COOKIE_NAMES
            .iter()
            .filter(|name| all.get(**name).is_some_and(|v| valid_header_token(v)))
            .filter_map(|name| all.get_key_value(*name).map(|(k, _)| k))
            .collect();
        let has_session = names
            .iter()
            .any(|name| SESSION_COOKIE_NAMES.contains(&name.as_str()));
        if !has_session {
            return Err("登录成功但上游未下发会话 Cookie".into());
        }
        if let Ok(mut state) = self.state.lock() {
            state.sms_pending.remove(&digits);
        }
        let user = data.get("user").filter(|v| v.is_object()).unwrap_or(data);
        Ok(V2AuthCandidate {
            cookie: names
                .iter()
                .map(|name| format!("{name}={}", all[*name]))
                .collect::<Vec<_>>()
                .join("; "),
            token: String::new(),
            user_id: first_nonempty(&[
                str_at(user, "user_id_str"),
                str_at(user, "user_id"),
                str_at(user, "uid"),
            ]),
            user_name: first_nonempty(&[
                str_at(user, "screen_name"),
                str_at(user, "name"),
                str_at(user, "user_name"),
            ]),
            avatar: first_nonempty(&[
                str_at(user, "avatar_url"),
                str_at(user, "avatar_thumb"),
                str_at(user, "avatar_larger"),
                str_at(user, "avatar"),
            ]),
        })
    }

    async fn web_passport_post(
        &self,
        path: &str,
        form: &[(&str, String)],
        cookies: &mut CookieSet,
    ) -> Result<Value, String> {
        let mut url = Url::parse(&format!("{PASSPORT_BASE}{path}"))
            .map_err(|_| "登录服务地址无效".to_string())?;
        let trace = format!("{:08x}", now_millis() & 0xffff_ffff);
        {
            let mut query = url.query_pairs_mut();
            for (k, v) in [
                ("passport_jssdk_version", "2.4.13"),
                ("passport_jssdk_type", "normal"),
                ("is_from_ttaccountsdk", "1"),
                ("aid", PASSPORT_AID),
                ("language", "zh"),
                ("account_sdk_source", "web"),
                ("p_js_v", "2.4.13"),
                ("p_js_t", "pro"),
                ("p_zt", "3.3.5"),
                ("p_ver", "1.0.29"),
                ("request_host", PASSPORT_BASE),
                ("p_bd", "1.0.1.20"),
            ] {
                query.append_pair(k, v);
            }
            query.append_pair("biz_trace_id", &trace);
        }
        let mut headers = HeaderMap::new();
        headers.insert(USER_AGENT, header(WEB_UA));
        headers.insert(ACCEPT, header("application/json, text/plain, */*"));
        headers.insert(ORIGIN, header(PASSPORT_BASE));
        headers.insert(REFERER, header(&format!("{PASSPORT_BASE}/")));
        headers.insert(reqwest::header::ACCEPT_LANGUAGE, header("zh-CN,zh;q=0.9"));
        let cookie = cookies.header("hongguoduanju.com");
        if !cookie.is_empty() {
            headers.insert(reqwest::header::COOKIE, header(&cookie));
        }
        let pairs: Vec<(&str, &str)> = form.iter().map(|(k, v)| (*k, v.as_str())).collect();
        let response = self
            .client
            .post(url)
            .headers(headers)
            .form(&pairs)
            .send()
            .await
            .map_err(|_| "无法连接登录服务，请稍后重试".to_string())?;
        cookies.capture(&response);
        if response.status().as_u16() >= 500 {
            return Err(format!(
                "登录服务暂时不可用（HTTP {}）",
                response.status().as_u16()
            ));
        }
        let raw = read_text_limited(response, 1024 * 1024)
            .await
            .map_err(|_| "登录服务返回格式异常".to_string())?;
        let top: Value =
            serde_json::from_str(&raw).map_err(|_| "登录服务返回格式异常".to_string())?;
        let message = str_at(&top, "message");
        if !message.is_empty() && message != "success" && message != "SUCCESS" {
            return Err(message);
        }
        let code = top
            .get("data")
            .map(|d| int_at(d, "error_code"))
            .unwrap_or(0);
        if code != 0 {
            if code == 1203 {
                return Err("错误次数过多，请在红果短剧 App 获取验证码后填入".into());
            }
            let detail = top
                .get("data")
                .map(|d| first_nonempty(&[str_at(d, "description"), str_at(d, "message")]))
                .unwrap_or_default();
            return Err(if detail.is_empty() {
                format!("登录失败（错误码 {code}）")
            } else {
                detail
            });
        }
        Ok(top)
    }
}

async fn hglogin_json(response: Response, label: &str) -> Result<Value, String> {
    if response.status().as_u16() >= 400 {
        return Err(format!("{label}（HTTP {}）", response.status().as_u16()));
    }
    let raw = read_text_limited(response, 1024 * 1024)
        .await
        .map_err(|_| format!("{label}，请稍后重试"))?;
    serde_json::from_str(&raw).map_err(|_| format!("{label}：响应格式异常"))
}

fn read_session_text(path: &std::path::Path) -> Option<String> {
    const LIMIT: u64 = 64 * 1024;
    let metadata = std::fs::metadata(path).ok()?;
    if !metadata.is_file() || metadata.len() > LIMIT {
        return None;
    }
    let mut text = String::new();
    std::fs::File::open(path)
        .ok()?
        .take(LIMIT + 1)
        .read_to_string(&mut text)
        .ok()?;
    (text.len() as u64 <= LIMIT).then_some(text)
}

async fn read_text_limited(mut response: Response, limit: usize) -> Result<String, String> {
    if response
        .content_length()
        .is_some_and(|length| length > limit as u64)
    {
        return Err("响应过大".to_string());
    }
    let mut bytes = Vec::new();
    while let Some(chunk) = response.chunk().await.map_err(|error| error.to_string())? {
        if chunk.len() > limit - bytes.len() {
            return Err("响应过大".to_string());
        }
        bytes.extend_from_slice(&chunk);
    }
    Ok(String::from_utf8_lossy(&bytes).into_owned())
}

fn build_qr_candidate(cookies: &CookieSet, x_token: &str) -> Result<V2AuthCandidate, String> {
    let all = cookies.all();
    let names: Vec<&str> = AUTH_COOKIE_NAMES
        .iter()
        .copied()
        .filter(|name| all.get(*name).is_some_and(|v| valid_header_token(v)))
        .collect();
    let has_session = names.iter().any(|name| SESSION_COOKIE_NAMES.contains(name));
    let token = if x_token.is_empty() {
        token_from_cookie(&all)
    } else {
        x_token.to_string()
    };
    if token.is_empty() && !has_session {
        return Err("官网尚未下发登录态，请重新登录".into());
    }
    let cookie = names
        .iter()
        .map(|name| format!("{name}={}", all[*name]))
        .collect::<Vec<_>>()
        .join("; ");
    Ok(V2AuthCandidate {
        cookie,
        token,
        ..Default::default()
    })
}

fn trusted_qr_url(base: &Url, raw: &str) -> Option<Url> {
    if raw.trim().is_empty() {
        return None;
    }
    let url = base.join(raw.trim()).ok()?;
    if url.scheme() != "https"
        || !url.username().is_empty()
        || url.password().is_some()
        || url.port().is_some_and(|port| port != 443)
    {
        return None;
    }
    let host = url.host_str()?.to_ascii_lowercase();
    if !trusted_qr_host(&host) {
        return None;
    }
    Some(url)
}

fn qr_expiry(value: i64) -> i64 {
    let now = now_millis() / 1000;
    if value > 1_000_000_000 {
        value
    } else if value > 0 {
        now + value.min(600)
    } else {
        now + 180
    }
}

fn copywriting(raw: String) -> String {
    if raw.trim().is_empty() {
        return String::new();
    }
    serde_json::from_str::<Value>(&raw)
        .ok()
        .and_then(|obj| obj.get("desc").and_then(Value::as_str).map(str::to_string))
        .filter(|text| !text.trim().is_empty())
        .unwrap_or(raw)
}

fn encode_web_mobile(digits: &str) -> String {
    encode_xor(&format!("+86 {digits}"))
}

fn encode_code(code: &str) -> String {
    encode_xor(code)
}

fn encode_xor(raw: &str) -> String {
    raw.bytes()
        .map(|b| format!("{:02x}", b ^ 0x05))
        .collect::<String>()
}

fn normalize_mobile(mobile: &str) -> Option<String> {
    let mut digits: String = mobile.chars().filter(char::is_ascii_digit).collect();
    digits = digits.trim_start_matches('0').to_string();
    if digits.starts_with("86") && digits.len() == 13 {
        digits = digits[2..].to_string();
    }
    (digits.len() == 11).then_some(digits)
}

fn sanitize_cookie_header(raw: &str) -> String {
    let mut parts = Vec::new();
    for part in raw.replace(['\r', '\n'], "").split(';') {
        let text = part.trim();
        let Some((name, value)) = text.split_once('=') else {
            continue;
        };
        let name = name.trim();
        let value = value.trim();
        if valid_cookie_name(name) && valid_header_token(value) {
            parts.push(format!("{name}={value}"));
        }
    }
    let joined = parts.join("; ");
    if joined.len() > 8192 {
        String::new()
    } else {
        joined
    }
}

fn valid_header_token(value: &str) -> bool {
    !value.is_empty()
        && value.len() <= 8192
        && value.bytes().all(|b| b > b' ' && b <= b'~' && b != b';')
}

fn valid_cookie_name(name: &str) -> bool {
    !name.is_empty()
        && name.len() <= 128
        && name
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
}

fn header(value: &str) -> reqwest::header::HeaderValue {
    reqwest::header::HeaderValue::from_str(value)
        .unwrap_or(reqwest::header::HeaderValue::from_static(""))
}

fn str_at(value: &Value, key: &str) -> String {
    match value.get(key) {
        Some(Value::String(text)) => text.clone(),
        Some(Value::Number(number)) => number.to_string(),
        _ => String::new(),
    }
}

fn int_at(value: &Value, key: &str) -> i64 {
    match value.get(key) {
        Some(Value::Number(number)) => number.as_i64().unwrap_or(0),
        Some(Value::String(text)) => text.trim().parse().unwrap_or(0),
        _ => 0,
    }
}

fn long_at(value: &Value, key: &str) -> i64 {
    int_at(value, key)
}

fn first_nonempty(values: &[String]) -> String {
    values
        .iter()
        .find(|value| !value.trim().is_empty())
        .cloned()
        .unwrap_or_default()
}

fn now_millis() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|value| value.as_millis() as i64)
        .unwrap_or(0)
}

fn next_id() -> String {
    let counter = ID_COUNTER.fetch_add(1, Ordering::Relaxed);
    format!("{:x}{:x}", now_millis().max(0), counter)
}

fn url_encode_segment(value: &str) -> String {
    let mut out = String::new();
    for byte in value.bytes() {
        if byte.is_ascii_alphanumeric() || matches!(byte, b'-' | b'_' | b'.' | b'~') {
            out.push(byte as char);
        } else {
            out.push_str(&format!("%{byte:02X}"));
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn cookie_set(entries: &[(&str, &str, &str)]) -> CookieSet {
        let mut set = CookieSet::default();
        for (key, name, value) in entries {
            set.by_domain
                .entry((*key).to_string())
                .or_default()
                .insert((*name).to_string(), (*value).to_string());
        }
        set
    }

    #[test]
    fn cookie_domains_accept_passport_and_snssdk_subdomains() {
        assert_eq!(
            cookie_domain_key("www.hongguoduanju.com", None),
            Some("hongguoduanju.com".into())
        );
        assert_eq!(
            cookie_domain_key("hongguoduanju.com", Some(".hongguoduanju.com")),
            Some("hongguoduanju.com".into())
        );
        assert_eq!(
            cookie_domain_key("security.snssdk.com", None),
            Some("security.snssdk.com".into())
        );
        assert_eq!(
            cookie_domain_key("security.snssdk.com", Some(".snssdk.com")),
            Some("security.snssdk.com".into())
        );
        assert_eq!(
            cookie_domain_key("hongguoduanju.com", Some(".evil.example")),
            None
        );
        assert_eq!(
            cookie_domain_key("api5-normal-lq.fqnovel.com", None),
            Some("api5-normal-lq.fqnovel.com".into())
        );
    }

    #[test]
    fn trusted_redirects_allow_service_paths_but_reject_foreign_or_insecure_urls() {
        let base = Url::parse("https://hongguoduanju.com/").unwrap();
        for raw in [
            "/passport/sso/finish?ticket=t",
            "https://www.hongguoduanju.com/confirm/result",
            "https://security.snssdk.com/passport/landing",
            "https://api5-normal-lq.fqnovel.com/reading/user/info",
        ] {
            assert!(trusted_qr_url(&base, raw).is_some(), "{raw}");
        }
        for raw in [
            "https://evil.example/passport/steal",
            "https://hongguoduanju.com.evil.example/",
            "http://hongguoduanju.com/passport/sso/finish",
            "https://hongguoduanju.com:8443/passport/sso/finish",
            "https://user:pw@hongguoduanju.com/",
            "",
        ] {
            assert!(trusted_qr_url(&base, raw).is_none(), "{raw}");
        }
    }

    #[test]
    fn qr_candidate_falls_back_to_session_cookie_token() {
        let set = cookie_set(&[
            ("hongguoduanju.com", "passport_csrf_token", "csrf"),
            ("hongguoduanju.com", "sid_tt", "sid-token"),
            ("hongguoduanju.com", "sessionid_ss", "session-token"),
            ("hongguoduanju.com", "tracking", "drop-me"),
        ]);
        let candidate = build_qr_candidate(&set, "").unwrap();
        assert_eq!(candidate.token, "session-token");
        assert_eq!(
            candidate.cookie,
            "sessionid_ss=session-token; sid_tt=sid-token; passport_csrf_token=csrf"
        );
        assert!(!candidate.cookie.contains("tracking"));
    }

    #[test]
    fn qr_candidate_requires_login_material() {
        let set = cookie_set(&[("hongguoduanju.com", "passport_csrf_token", "csrf")]);
        assert!(build_qr_candidate(&set, "").is_err());
        let token_only = build_qr_candidate(&set, "redirect-token").unwrap();
        assert_eq!(token_only.token, "redirect-token");
    }

    #[test]
    fn numeric_status_and_redirect_fields_are_read_as_text() {
        let data =
            serde_json::json!({"status": 3, "token": 12345, "redirect_url": "/passport/sso"});
        assert_eq!(str_at(&data, "status"), "3");
        assert_eq!(str_at(&data, "token"), "12345");
    }
}

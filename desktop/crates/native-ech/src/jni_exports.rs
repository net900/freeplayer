// @contract
// Owned state:    none (thin JNI entry points delegating to crate root)
// Inputs/Events:  Java_do_1_linux_lindo_ech_NativeEchBridge_*
// Forbidden:      holding locks across JNI calls, panicking across FFI boundary
// Log tag:        [ech.jni]
// Targeted test:  cargo test --manifest-path native-ech/Cargo.toml --locked

use super::*;
use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jboolean, jint, jlong, jstring, JNI_TRUE};
use jni::JNIEnv;

fn new_jstring(env: &JNIEnv<'_>, text: &str) -> jstring {
    match env.new_string(text) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

fn jni_read_string(env: &mut JNIEnv<'_>, value: &JString<'_>) -> Result<String, ()> {
    match env.get_string(value) {
        Ok(s) => Ok(s.to_string_lossy().into_owned()),
        Err(_) => {
            if env.exception_check().unwrap_or(false) {
                let _ = env.exception_clear();
            }
            Err(())
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_do_1_linux_lindo_ech_NativeEchBridge_nativeGenerateCaJson<'local>(
    env: JNIEnv<'local>,
    _cls: JClass<'local>,
) -> jstring {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| match generate_ca_json() {
        Ok(json) => new_jstring(&env, &json),
        Err(err) => {
            set_last_error(err);
            new_jstring(&env, "")
        }
    }))
    .unwrap_or_else(|_| {
        set_last_error("rust panic in nativeGenerateCaJson");
        std::ptr::null_mut()
    })
}

#[no_mangle]
pub extern "system" fn Java_do_1_linux_lindo_ech_NativeEchBridge_nativeStartGateway<'local>(
    mut env: JNIEnv<'local>,
    _cls: JClass<'local>,
    cert_pem: JString<'local>,
    key_pem: JString<'local>,
    net_handle: jlong,
    bypass_vpn: jboolean,
) -> jint {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let Ok(cert) = jni_read_string(&mut env, &cert_pem) else {
            set_last_error("invalid certPem JNI string");
            return -1;
        };
        let Ok(key) = jni_read_string(&mut env, &key_pem) else {
            set_last_error("invalid keyPem JNI string");
            return -1;
        };
        let handle_u64 = net_handle as u64;
        let bypass = bypass_vpn == JNI_TRUE;
        match start_gateway(&cert, &key, handle_u64, bypass) {
            Ok(port) => port as jint,
            Err(err) => {
                set_last_error(err);
                -1
            }
        }
    }))
    .unwrap_or_else(|_| {
        set_last_error("rust panic in nativeStartGateway");
        -1
    })
}

#[no_mangle]
pub extern "system" fn Java_do_1_linux_lindo_ech_NativeEchBridge_nativeStartGatewayWithMode<'local>(
    mut env: JNIEnv<'local>,
    _cls: JClass<'local>,
    cert_pem: JString<'local>,
    key_pem: JString<'local>,
    net_handle: jlong,
    bypass_vpn: jboolean,
    route_mode: jint,
    proxy_host: JString<'local>,
    proxy_port: jint,
) -> jint {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let Ok(cert) = jni_read_string(&mut env, &cert_pem) else {
            set_last_error("invalid certPem JNI string");
            return -1;
        };
        let Ok(key) = jni_read_string(&mut env, &key_pem) else {
            set_last_error("invalid keyPem JNI string");
            return -1;
        };
        let host_str = if proxy_host.is_null() {
            String::new()
        } else {
            match jni_read_string(&mut env, &proxy_host) {
                Ok(s) => s,
                Err(_) => {
                    set_last_error("invalid proxyHost JNI string");
                    return -1;
                }
            }
        };
        let initial_mode =
            match parse_jni_route_mode(route_mode as i32, &host_str, proxy_port as i32) {
                Ok(m) => m,
                Err(err) => {
                    set_last_error(err);
                    return -1;
                }
            };
        let handle_u64 = net_handle as u64;
        let bypass = bypass_vpn == JNI_TRUE;
        match start_gateway_with_mode(&cert, &key, handle_u64, bypass, initial_mode) {
            Ok(port) => port as jint,
            Err(err) => {
                set_last_error(err);
                -1
            }
        }
    }))
    .unwrap_or_else(|_| {
        set_last_error("rust panic in nativeStartGatewayWithMode");
        -1
    })
}

#[no_mangle]
pub extern "system" fn Java_do_1_linux_lindo_ech_NativeEchBridge_nativeSetRouteMode<'local>(
    mut env: JNIEnv<'local>,
    _cls: JClass<'local>,
    route_mode: jint,
    proxy_host: JString<'local>,
    proxy_port: jint,
) -> jboolean {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let host_str = if proxy_host.is_null() {
            String::new()
        } else {
            match jni_read_string(&mut env, &proxy_host) {
                Ok(s) => s,
                Err(_) => {
                    set_last_error("invalid proxyHost JNI string");
                    return 0;
                }
            }
        };
        let parsed_mode =
            match parse_jni_route_mode(route_mode as i32, &host_str, proxy_port as i32) {
                Ok(m) => m,
                Err(err) => {
                    set_last_error(err);
                    return 0;
                }
            };
        if set_gateway_route_mode(parsed_mode) {
            JNI_TRUE
        } else {
            0
        }
    }))
    .unwrap_or_else(|_| {
        set_last_error("rust panic in nativeSetRouteMode");
        0
    })
}

#[no_mangle]
pub extern "system" fn Java_do_1_linux_lindo_ech_NativeEchBridge_nativeStopGateway<'local>(
    _env: JNIEnv<'local>,
    _cls: JClass<'local>,
) {
    let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        stop_gateway();
    }));
}

#[no_mangle]
pub extern "system" fn Java_do_1_linux_lindo_ech_NativeEchBridge_nativeSetBrowserMajorVersion<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    major: jint,
) {
    let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        crate::set_browser_major_version(major.max(0) as u32);
    }));
}

#[no_mangle]
pub extern "system" fn Java_do_1_linux_lindo_ech_NativeEchBridge_nativeUpdateNetwork<'local>(
    _env: JNIEnv<'local>,
    _cls: JClass<'local>,
    net_handle: jlong,
    bypass_vpn: jboolean,
) {
    let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        update_network(net_handle as u64, bypass_vpn == JNI_TRUE);
    }));
}

#[no_mangle]
pub extern "system" fn Java_do_1_linux_lindo_ech_NativeEchBridge_nativeCanBindNetwork<'local>(
    _env: JNIEnv<'local>,
    _cls: JClass<'local>,
    net_handle: jlong,
) -> jboolean {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        if net_bind::can_bind_network(net_handle as u64) {
            JNI_TRUE
        } else {
            0
        }
    }))
    .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_do_1_linux_lindo_ech_NativeEchBridge_nativeVerifyLeafDer<'local>(
    mut env: JNIEnv<'local>,
    _cls: JClass<'local>,
    leaf_der: JByteArray<'local>,
    host: JString<'local>,
) -> jboolean {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        if leaf_der.is_null() || host.is_null() {
            return 0;
        }
        let Ok(raw_len) = env.get_array_length(&leaf_der) else {
            if env.exception_check().unwrap_or(false) {
                let _ = env.exception_clear();
            }
            return 0;
        };
        if raw_len <= 0 || raw_len as usize > 65_536 {
            return 0;
        }
        let Ok(der_bytes) = env.convert_byte_array(&leaf_der) else {
            if env.exception_check().unwrap_or(false) {
                let _ = env.exception_clear();
            }
            return 0;
        };
        let Ok(host_str) = jni_read_string(&mut env, &host) else {
            return 0;
        };
        if verify_leaf_der_checked(&der_bytes, &host_str) {
            JNI_TRUE
        } else {
            0
        }
    }))
    .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_do_1_linux_lindo_ech_NativeEchBridge_nativeRotateStickyIp<'local>(
    _env: JNIEnv<'local>,
    _cls: JClass<'local>,
) {
    let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        rotate_sticky_ip();
    }));
}

#[no_mangle]
pub extern "system" fn Java_do_1_linux_lindo_ech_NativeEchBridge_nativeRotateStickyIpForChallenge<'local>(
    _env: JNIEnv<'local>,
    _cls: JClass<'local>,
) {
    let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        rotate_sticky_ip_for_challenge();
    }));
}

#[cfg(any(target_os = "android", test))]
#[no_mangle]
pub extern "system" fn Java_do_1_linux_lindo_ech_NativeEchBridge_nativeTakeSessionEvidence<'local>(
    mut env: JNIEnv<'local>,
    _cls: JClass<'local>,
    ray: JString<'local>,
) -> jstring {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let key: String = if ray.is_null() {
            String::new()
        } else {
            jni_read_string(&mut env, &ray).unwrap_or_default()
        };
        new_jstring(&env, &session_evidence::take(&key))
    }))
    .unwrap_or_else(|_| std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_do_1_linux_lindo_ech_NativeEchBridge_nativeGetStatusJson<'local>(
    env: JNIEnv<'local>,
    _cls: JClass<'local>,
) -> jstring {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let json = get_status_json();
        new_jstring(&env, &json)
    }))
    .unwrap_or_else(|_| std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_do_1_linux_lindo_ech_NativeEchBridge_nativeAddMitmHost<'local>(
    mut env: JNIEnv<'local>,
    _cls: JClass<'local>,
    host: JString<'local>,
) {
    let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        if let Ok(host) = jni_read_string(&mut env, &host) {
            proxy::add_mitm_host(&host);
        }
    }));
}

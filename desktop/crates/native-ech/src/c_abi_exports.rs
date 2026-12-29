// @contract
// Owned state:    none (thin C-ABI entry points delegating to crate root)
// Inputs/Events:  lindo_ech_* C exports
// Forbidden:      panicking across C-ABI boundary, skipping catch_unwind
// Log tag:        [ech.c_abi]
// Targeted test:  cargo test --manifest-path native-ech/Cargo.toml --locked

use super::*;

fn into_c_string(text: String) -> *mut std::os::raw::c_char {
    let clean = text.replace('\0', "");
    match std::ffi::CString::new(clean) {
        Ok(cs) => cs.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

unsafe fn from_c_str(ptr: *const std::os::raw::c_char) -> String {
    if ptr.is_null() {
        return String::new();
    }
    std::ffi::CStr::from_ptr(ptr).to_string_lossy().into_owned()
}

#[no_mangle]
pub extern "C" fn lindo_ech_free_string(ptr: *mut std::os::raw::c_char) {
    let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        if !ptr.is_null() {
            unsafe {
                let _ = std::ffi::CString::from_raw(ptr);
            }
        }
    }));
}

#[no_mangle]
pub extern "C" fn lindo_ech_generate_ca_json() -> *mut std::os::raw::c_char {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| match generate_ca_json() {
        Ok(json) => into_c_string(json),
        Err(err) => {
            set_last_error(err);
            into_c_string(String::new())
        }
    }))
    .unwrap_or_else(|_| {
        set_last_error("rust panic in lindo_ech_generate_ca_json");
        into_c_string(String::new())
    })
}

#[no_mangle]
pub unsafe extern "C" fn lindo_ech_start_gateway(
    cert_pem: *const std::os::raw::c_char,
    key_pem: *const std::os::raw::c_char,
) -> i32 {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let cert = from_c_str(cert_pem);
        let key = from_c_str(key_pem);
        match start_gateway(&cert, &key, 0, false) {
            Ok(port) => port as i32,
            Err(err) => {
                set_last_error(err);
                -1
            }
        }
    }))
    .unwrap_or_else(|_| {
        set_last_error("rust panic in lindo_ech_start_gateway");
        -1
    })
}

#[no_mangle]
pub unsafe extern "C" fn lindo_ech_start_gateway_with_mode(
    cert_pem: *const std::os::raw::c_char,
    key_pem: *const std::os::raw::c_char,
    net_handle: u64,
    bypass_vpn: i32,
    route_mode: i32,
    proxy_host: *const std::os::raw::c_char,
    proxy_port: i32,
) -> i32 {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let cert = from_c_str(cert_pem);
        let key = from_c_str(key_pem);
        let host = from_c_str(proxy_host);
        let initial_mode = match parse_jni_route_mode(route_mode, &host, proxy_port) {
            Ok(m) => m,
            Err(err) => {
                set_last_error(err);
                return -1;
            }
        };
        match start_gateway_with_mode(&cert, &key, net_handle, bypass_vpn != 0, initial_mode) {
            Ok(port) => port as i32,
            Err(err) => {
                set_last_error(err);
                -1
            }
        }
    }))
    .unwrap_or_else(|_| {
        set_last_error("rust panic in lindo_ech_start_gateway_with_mode");
        -1
    })
}

#[no_mangle]
pub unsafe extern "C" fn lindo_ech_set_route_mode(
    route_mode: i32,
    proxy_host: *const std::os::raw::c_char,
    proxy_port: i32,
) -> i32 {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let host = from_c_str(proxy_host);
        let parsed_mode = match parse_jni_route_mode(route_mode, &host, proxy_port) {
            Ok(m) => m,
            Err(err) => {
                set_last_error(err);
                return 0;
            }
        };
        if set_gateway_route_mode(parsed_mode) {
            1
        } else {
            0
        }
    }))
    .unwrap_or_else(|_| {
        set_last_error("rust panic in lindo_ech_set_route_mode");
        0
    })
}

#[no_mangle]
pub extern "C" fn lindo_ech_update_network(net_handle: u64, bypass_vpn: i32) {
    let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        update_network(net_handle, bypass_vpn != 0);
    }));
}

#[no_mangle]
pub extern "C" fn lindo_ech_can_bind_network(net_handle: u64) -> i32 {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        if net_bind::can_bind_network(net_handle) {
            1
        } else {
            0
        }
    }))
    .unwrap_or(0)
}

#[no_mangle]
pub extern "C" fn lindo_ech_set_browser_major_version(major: u32) {
    let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        set_browser_major_version(major);
    }));
}

#[no_mangle]
pub unsafe extern "C" fn lindo_ech_add_mitm_host(host: *const std::os::raw::c_char) {
    let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let host = from_c_str(host);
        if !host.is_empty() {
            proxy::add_mitm_host(&host);
        }
    }));
}

#[no_mangle]
pub extern "C" fn lindo_ech_notify_network_changed() {
    let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        notify_network_changed();
    }));
}

#[no_mangle]
pub extern "C" fn lindo_ech_get_route_mode() -> *mut std::os::raw::c_char {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let mode_name = current_gateway_route_mode()
            .map(|m| route_mode_status_name(&m).to_string())
            .unwrap_or_else(|| "stopped".to_string());
        into_c_string(mode_name)
    }))
    .unwrap_or_else(|_| into_c_string("stopped".to_string()))
}

#[no_mangle]
pub extern "C" fn lindo_ech_stop_gateway() {
    let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        stop_gateway();
    }));
}

/// Verifies whether a DER-encoded X.509 leaf certificate matches the active local ECH MITM gateway CA
/// for a permitted forum host.
///
/// # Safety
/// - If `der_ptr` is non-null and `0 < der_len <= 65_536`, `der_ptr` must point to at least `der_len`
///   valid initialized bytes for the duration of this call.
/// - If `host` is non-null, it must point to a valid NUL-terminated C string for the duration of this call.
#[no_mangle]
pub unsafe extern "C" fn lindo_ech_verify_leaf_der(
    der_ptr: *const u8,
    der_len: usize,
    host: *const std::os::raw::c_char,
) -> i32 {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        if der_ptr.is_null() || der_len == 0 || der_len > 65_536 || host.is_null() {
            return 0;
        }
        let der = std::slice::from_raw_parts(der_ptr, der_len);
        let Ok(expected_host) = std::ffi::CStr::from_ptr(host).to_str() else {
            return 0;
        };
        if verify_leaf_der_checked(der, expected_host) {
            1
        } else {
            0
        }
    }))
    .unwrap_or(0)
}

#[no_mangle]
pub unsafe extern "C" fn lindo_ech_should_mitm_host(host: *const std::os::raw::c_char) -> i32 {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let h = from_c_str(host);
        if proxy::should_mitm_host(&h) {
            1
        } else {
            0
        }
    }))
    .unwrap_or(0)
}

#[no_mangle]
pub extern "C" fn lindo_ech_rotate_sticky_ip() {
    let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        rotate_sticky_ip();
    }));
}

#[no_mangle]
pub extern "C" fn lindo_ech_rotate_sticky_ip_for_challenge() {
    let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        rotate_sticky_ip_for_challenge();
    }));
}

#[no_mangle]
pub extern "C" fn lindo_ech_get_status_json() -> *mut std::os::raw::c_char {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| into_c_string(get_status_json())))
        .unwrap_or_else(|_| into_c_string("{\"active\":false}".to_string()))
}

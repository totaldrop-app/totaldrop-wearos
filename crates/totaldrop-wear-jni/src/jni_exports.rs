// SPDX-FileCopyrightText: 2026 The TotalDrop Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

//! Minimal audited JNI export boundary for `app.totaldrop.wear.NativeWearBridge`.
//!
//! Every exported function:
//! - Wraps execution in [`std::panic::catch_unwind`] so a Rust panic can never
//!   unwind across the C/JNI ABI.
//! - Rejects strings exceeding [`bridge::MAX_JNI_TEXT_BYTES`] before entering
//!   the core.
//! - Transfers structured values as JSON envelopes (`BridgeResult<T>`) and
//!   opaque monotonic `u64` handle IDs rather than raw pointers.

use std::panic::{AssertUnwindSafe, catch_unwind};

use jni::JNIEnv;
use jni::objects::{JClass, JObject, JString, JValue};
use jni::sys::{jboolean, jlong, jobject, jstring};

use crate::bridge::{
    self, BridgeResult, MAX_JNI_TEXT_BYTES, WearTransferError, WearTransferEventDto,
};

fn read_jstring(
    env: &mut JNIEnv<'_>,
    input: &JString<'_>,
    max_bytes: usize,
) -> Result<String, WearTransferError> {
    if input.is_null() {
        return Err(WearTransferError::other("null JNI string argument"));
    }
    let java_str = env
        .get_string(input)
        .map_err(|e| WearTransferError::other(format!("JNI string read failed: {e}")))?;
    let rust_str: String = java_str.into();
    if rust_str.len() > max_bytes {
        return Err(WearTransferError::other(
            "JNI string exceeds maximum allowed byte size",
        ));
    }
    Ok(rust_str)
}

fn read_optional_jstring(
    env: &mut JNIEnv<'_>,
    input: &JString<'_>,
    max_bytes: usize,
) -> Option<String> {
    if input.is_null() {
        return None;
    }
    read_jstring(env, input, max_bytes).ok()
}

fn to_jstring(env: &mut JNIEnv<'_>, value: &str) -> jstring {
    match env.new_string(value) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

fn handle_from_jlong(raw: jlong) -> u64 {
    u64::try_from(raw).unwrap_or(0)
}

fn jlong_from_handle(handle: u64) -> jlong {
    i64::try_from(handle).unwrap_or(0)
}

fn make_event_callback(
    env: &JNIEnv<'_>,
    sink: JObject<'_>,
) -> Option<impl FnMut(WearTransferEventDto) + Send + 'static> {
    if sink.is_null() {
        return None;
    }
    let vm = env.get_java_vm().ok()?;
    let global_sink = env.new_global_ref(sink).ok()?;
    Some(move |event: WearTransferEventDto| {
        let Ok(json) = serde_json::to_string(&event) else {
            return;
        };
        let Ok(mut thread_env) = vm.attach_current_thread() else {
            return;
        };
        if let Ok(jjson) = thread_env.new_string(json) {
            let arg = JValue::Object(&jjson);
            let _ = thread_env.call_method(
                global_sink.as_obj(),
                "onEventJson",
                "(Ljava/lang/String;)V",
                &[arg],
            );
            if thread_env.exception_check().unwrap_or(false) {
                let _ = thread_env.exception_clear();
            }
        }
    })
}

/// Returns the default rendezvous server URL (`wss://rendezvous.totaldrop.app`).
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_totaldrop_wear_NativeWearBridge_nativeDefaultServer<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        to_jstring(&mut env, bridge::default_server())
    }))
    .unwrap_or(std::ptr::null_mut())
}

/// Returns the maximum allowed UTF-8 text transfer byte length.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_totaldrop_wear_NativeWearBridge_nativeMaxTextBytes<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jlong {
    catch_unwind(AssertUnwindSafe(bridge::max_text_bytes)).unwrap_or(0)
}

/// Normalizes a typed or pasted transfer code; returns `null` if invalid.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_totaldrop_wear_NativeWearBridge_nativeNormalizeCode<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    input: JString<'local>,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let Some(raw) = read_optional_jstring(&mut env, &input, bridge::MAX_JNI_LINK_BYTES) else {
            return std::ptr::null_mut();
        };
        match bridge::normalize_code(&raw) {
            Some(code) => to_jstring(&mut env, &code),
            None => std::ptr::null_mut(),
        }
    }))
    .unwrap_or(std::ptr::null_mut())
}

/// Strictly parses a verified TotalDrop receive link (`T19`); returns `null` if invalid.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_totaldrop_wear_NativeWearBridge_nativeCodeFromLink<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    link: JString<'local>,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let Some(raw) = read_optional_jstring(&mut env, &link, bridge::MAX_JNI_LINK_BYTES) else {
            return std::ptr::null_mut();
        };
        match bridge::code_from_link(&raw) {
            Some(code) => to_jstring(&mut env, &code),
            None => std::ptr::null_mut(),
        }
    }))
    .unwrap_or(std::ptr::null_mut())
}

/// Unveils hidden BiDi/control characters in an untrusted filename or label.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_totaldrop_wear_NativeWearBridge_nativeRevealControls<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    name: JString<'local>,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let raw = read_optional_jstring(&mut env, &name, MAX_JNI_TEXT_BYTES).unwrap_or_default();
        let safe = bridge::reveal_controls(&raw);
        to_jstring(&mut env, &safe)
    }))
    .unwrap_or(std::ptr::null_mut())
}

/// Returns a JSON-encoded `WearShownTextDto` unveiling hidden characters and bounding display length.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_totaldrop_wear_NativeWearBridge_nativeShownTextJson<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    text: JString<'local>,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let raw = read_optional_jstring(&mut env, &text, MAX_JNI_TEXT_BYTES).unwrap_or_default();
        let dto = bridge::shown_text(&raw);
        let json = serde_json::to_string(&dto).unwrap_or_default();
        to_jstring(&mut env, &json)
    }))
    .unwrap_or(std::ptr::null_mut())
}

/// Returns a JSON-encoded `WearL10nBundleDto` across all 35 compiled languages.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_totaldrop_wear_NativeWearBridge_nativeL10nBundleJson<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    preferences_csv: JString<'local>,
    numeric_tag: JString<'local>,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let prefs = read_optional_jstring(&mut env, &preferences_csv, bridge::MAX_JNI_LINK_BYTES)
            .unwrap_or_default();
        let numeric = read_optional_jstring(&mut env, &numeric_tag, bridge::MAX_JNI_LINK_BYTES);
        let dto = bridge::l10n_bundle(&prefs, numeric.as_deref());
        let json = serde_json::to_string(&dto).unwrap_or_default();
        to_jstring(&mut env, &json)
    }))
    .unwrap_or(std::ptr::null_mut())
}

/// Formats a byte count using regional SI units via `totaldrop-l10n`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_totaldrop_wear_NativeWearBridge_nativeFormatBytes<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    preferences_csv: JString<'local>,
    numeric_tag: JString<'local>,
    bytes: jlong,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let prefs = read_optional_jstring(&mut env, &preferences_csv, bridge::MAX_JNI_LINK_BYTES)
            .unwrap_or_default();
        let numeric = read_optional_jstring(&mut env, &numeric_tag, bridge::MAX_JNI_LINK_BYTES);
        let count = u64::try_from(bytes).unwrap_or(0);
        let formatted = bridge::format_bytes(&prefs, numeric.as_deref(), count);
        to_jstring(&mut env, &formatted)
    }))
    .unwrap_or(std::ptr::null_mut())
}

/// Formats a parameterized ICU message key via `totaldrop-l10n`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_totaldrop_wear_NativeWearBridge_nativeFormatMessage<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    preferences_csv: JString<'local>,
    numeric_tag: JString<'local>,
    key: JString<'local>,
    args_json: JString<'local>,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let prefs = read_optional_jstring(&mut env, &preferences_csv, bridge::MAX_JNI_LINK_BYTES)
            .unwrap_or_default();
        let numeric = read_optional_jstring(&mut env, &numeric_tag, bridge::MAX_JNI_LINK_BYTES);
        let key_str =
            read_optional_jstring(&mut env, &key, bridge::MAX_JNI_LINK_BYTES).unwrap_or_default();
        let args = read_optional_jstring(&mut env, &args_json, MAX_JNI_TEXT_BYTES)
            .unwrap_or_else(|| "{}".to_owned());
        let formatted = bridge::format_message(&prefs, numeric.as_deref(), &key_str, &args);
        to_jstring(&mut env, &formatted)
    }))
    .unwrap_or(std::ptr::null_mut())
}

/// Allocates a new opaque `Stop` handle ID.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_totaldrop_wear_NativeWearBridge_nativeNewStopper<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jlong {
    catch_unwind(AssertUnwindSafe(
        || jlong_from_handle(bridge::new_stopper()),
    ))
    .unwrap_or(0)
}

/// Triggers cooperative cancellation on `stopper_id`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_totaldrop_wear_NativeWearBridge_nativeStopTransfer<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    stopper_id: jlong,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        bridge::stop_transfer(handle_from_jlong(stopper_id));
    }));
}

/// Releases `stopper_id` from the Rust handle registry.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_totaldrop_wear_NativeWearBridge_nativeDisposeStopper<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    stopper_id: jlong,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        bridge::dispose_stopper(handle_from_jlong(stopper_id));
    }));
}

/// Releases an unused send session handle from the Rust registry.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_totaldrop_wear_NativeWearBridge_nativeDisposeSendSession<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    session_id: jlong,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        bridge::dispose_send_session(handle_from_jlong(session_id));
    }));
}

/// Releases an unanswered incoming offer handle from the Rust registry.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_totaldrop_wear_NativeWearBridge_nativeDisposeOffer<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    offer_id: jlong,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        bridge::dispose_offer(handle_from_jlong(offer_id));
    }));
}

/// Prepares a file send session and returns a `BridgeResult<WearSendSessionDto>` JSON string.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_totaldrop_wear_NativeWearBridge_nativePrepareSendJson<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    server: JString<'local>,
    paths_json: JString<'local>,
    strong: jboolean,
    privacy: jboolean,
    stopper_id: jlong,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let res = (|| {
            let server_str = read_jstring(&mut env, &server, bridge::MAX_JNI_LINK_BYTES)?;
            let paths_raw = read_jstring(&mut env, &paths_json, MAX_JNI_TEXT_BYTES)?;
            let paths: Vec<String> = serde_json::from_str(&paths_raw)
                .map_err(|e| WearTransferError::other(format!("invalid paths JSON: {e}")))?;
            bridge::prepare_send(
                server_str,
                paths,
                strong != 0,
                privacy != 0,
                handle_from_jlong(stopper_id),
            )
        })();
        let json = BridgeResult::to_json(res);
        to_jstring(&mut env, &json)
    }))
    .unwrap_or(std::ptr::null_mut())
}

/// Prepares an in-memory UTF-8 text send session and returns a `BridgeResult<WearSendSessionDto>` JSON string.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_totaldrop_wear_NativeWearBridge_nativePrepareSendTextJson<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    server: JString<'local>,
    text: JString<'local>,
    strong: jboolean,
    privacy: jboolean,
    stopper_id: jlong,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let res = (|| {
            let server_str = read_jstring(&mut env, &server, bridge::MAX_JNI_LINK_BYTES)?;
            let text_str = read_jstring(&mut env, &text, MAX_JNI_TEXT_BYTES)?;
            bridge::prepare_send_text(
                server_str,
                text_str,
                strong != 0,
                privacy != 0,
                handle_from_jlong(stopper_id),
            )
        })();
        let json = BridgeResult::to_json(res);
        to_jstring(&mut env, &json)
    }))
    .unwrap_or(std::ptr::null_mut())
}

/// Runs a prepared send session, streaming JSON events to `sink.onEventJson(String)`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_totaldrop_wear_NativeWearBridge_nativeRunSend<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    session_id: jlong,
    stopper_id: jlong,
    sink: jobject,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: `sink` is a valid local JNI reference passed directly from Kotlin.
        let sink_obj = unsafe { JObject::from_raw(sink) };
        if let Some(cb) = make_event_callback(&env, sink_obj) {
            bridge::run_send(
                handle_from_jlong(session_id),
                handle_from_jlong(stopper_id),
                cb,
            );
        }
    }));
}

/// Connects to a sender using `code` and returns a `BridgeResult<WearIncomingOfferDto>` JSON string.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_totaldrop_wear_NativeWearBridge_nativeConnectReceiveJson<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    server: JString<'local>,
    code: JString<'local>,
    privacy: jboolean,
    stopper_id: jlong,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let res = (|| {
            let server_str = read_jstring(&mut env, &server, bridge::MAX_JNI_LINK_BYTES)?;
            let code_str = read_jstring(&mut env, &code, bridge::MAX_JNI_LINK_BYTES)?;
            bridge::connect_receive(
                server_str,
                code_str,
                privacy != 0,
                handle_from_jlong(stopper_id),
            )
        })();
        let json = BridgeResult::to_json(res);
        to_jstring(&mut env, &json)
    }))
    .unwrap_or(std::ptr::null_mut())
}

/// Accepts an incoming file offer, streaming JSON events to `sink.onEventJson(String)`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_totaldrop_wear_NativeWearBridge_nativeAcceptOffer<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    offer_id: jlong,
    destination: JString<'local>,
    stopper_id: jlong,
    sink: jobject,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        let Ok(dest) = read_jstring(&mut env, &destination, bridge::MAX_JNI_LINK_BYTES) else {
            return;
        };
        // SAFETY: `sink` is a valid local JNI reference passed directly from Kotlin.
        let sink_obj = unsafe { JObject::from_raw(sink) };
        if let Some(cb) = make_event_callback(&env, sink_obj) {
            bridge::accept_offer(
                handle_from_jlong(offer_id),
                dest,
                handle_from_jlong(stopper_id),
                cb,
            );
        }
    }));
}

/// Accepts an incoming text note offer in memory, streaming JSON events to `sink.onEventJson(String)`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_totaldrop_wear_NativeWearBridge_nativeAcceptText<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    offer_id: jlong,
    stopper_id: jlong,
    sink: jobject,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: `sink` is a valid local JNI reference passed directly from Kotlin.
        let sink_obj = unsafe { JObject::from_raw(sink) };
        if let Some(cb) = make_event_callback(&env, sink_obj) {
            bridge::accept_text(
                handle_from_jlong(offer_id),
                handle_from_jlong(stopper_id),
                cb,
            );
        }
    }));
}

/// Declines an incoming offer and returns a `BridgeResult<bool>` JSON string.
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_totaldrop_wear_NativeWearBridge_nativeDeclineOfferJson<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    offer_id: jlong,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let res = bridge::decline_offer(handle_from_jlong(offer_id)).map(|()| true);
        let json = BridgeResult::to_json(res);
        to_jstring(&mut env, &json)
    }))
    .unwrap_or(std::ptr::null_mut())
}

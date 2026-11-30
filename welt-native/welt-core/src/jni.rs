//! JNI exports of the Welt bridge.
//!
//! # Hand written JNI, without a crate
//!
//! To avoid external dependencies, the JNI function table
//! (`struct JNINativeInterface_` from the JVM's `jni.h`) is declared in Rust
//! with the **exact indices** of the standard. Only the entries in use are
//! typed as function pointers; the others are `*mut c_void` (all pointers have
//! the same size, so only the number and order of the fields matter). To add a
//! JNI function, give the field at its index its signature; never reorder.
//!
//! The JVM passes each export a `JNIEnv *`: a pointer to the thread's
//! `JNIEnv`, which in turn points to the table. Hence the double dereference
//! `(*(*env).functions).ThrowNew(...)`, the exact equivalent of the C
//! `(*env)->ThrowNew(env, ...)`.
//!
//! # Export conventions
//!
//! - Symbols: `Java_org_pepsoft_worldpainter_nativeapi_WpNative_<method>`.
//! - Every export wraps its body in [`jni_catch`]: a Rust panic becomes a
//!   `java.lang.RuntimeException` thrown with `ThrowNew` (with the message from
//!   [`crate::error::panic_message`]) and the export returns `-1`.
//! - `extern "system"`: the JNI calling convention (`win64` on Windows, C
//!   elsewhere).
//!
//! This module only uses `error` and `abi`, never `noise` or `rng`.

// The JNI type names (jint, jclass, ...) follow the standard, not rustc style
#![allow(non_camel_case_types)]

use crate::abi;
use crate::error::{self, JNI_ERROR_RETURN, RUNTIME_EXCEPTION_CLASS};
use std::ffi::{c_char, c_void, CStr, CString};
use std::panic::{catch_unwind, AssertUnwindSafe};

// ===== Raw JNI types (the subset in use) =====

pub type jboolean = u8;
pub type jint = i32;
pub type jsize = i32;
pub type jlong = i64;
pub type jobject = *mut c_void;
pub type jclass = *mut c_void;
pub type jthrowable = *mut c_void;

/// The Rust counterpart of the C/C++ `JNIEnv`: a pointer to the JNI function table.
#[repr(C)]
pub struct JNIEnv {
    /// Never null in an export called by a JVM.
    pub functions: *const JNINativeInterface,
}

/// The start of the JNI function table (`struct JNINativeInterface_`).
///
/// The indices are those of the JNI standard: the first 4 fields are reserved,
/// `get_version` is index 4, `find_class` index 6 and `throw_new` index 14.
/// Never reorder or insert fields. The field names are not part of the ABI,
/// only their order and types, so they follow Rust naming conventions.
#[repr(C)]
pub struct JNINativeInterface {
    /// Index 0: reserved.
    reserved0: *mut c_void,
    /// Index 1: reserved.
    reserved1: *mut c_void,
    /// Index 2: reserved.
    reserved2: *mut c_void,
    /// Index 3: reserved.
    reserved3: *mut c_void,
    /// Index 4: `jint GetVersion(JNIEnv *)`.
    get_version: *mut c_void,
    /// Index 5: `jclass DefineClass(JNIEnv *, const char *, jobject, const jbyte *, jsize)`.
    define_class: *mut c_void,
    /// Index 6: `jclass FindClass(JNIEnv *, const char *)`.
    find_class: unsafe extern "system" fn(env: *mut JNIEnv, name: *const c_char) -> jclass,
    /// Index 7.
    from_reflected_method: *mut c_void,
    /// Index 8.
    from_reflected_field: *mut c_void,
    /// Index 9.
    to_reflected_method: *mut c_void,
    /// Index 10.
    get_superclass: *mut c_void,
    /// Index 11.
    is_assignable_from: *mut c_void,
    /// Index 12.
    to_reflected_field: *mut c_void,
    /// Index 13: `jint Throw(JNIEnv *, jthrowable)`.
    throw: *mut c_void,
    /// Index 14: `jint ThrowNew(JNIEnv *, jclass, const char *)`.
    throw_new:
        unsafe extern "system" fn(env: *mut JNIEnv, clazz: jclass, message: *const c_char) -> jint,
}

// ===== Helpers =====

/// Throw the exception `class_name` (a JNI name with slashes, such as
/// `java/lang/RuntimeException`) with `message`, through the raw table.
///
/// # Safety
/// - `env` must be the valid `JNIEnv` of the current Java thread (in a JNI
///   export, or on a thread attached with `AttachCurrentThread`).
/// - Must only be called during a JNI export (with a valid local frame: the
///   class returned by `FindClass` is a local reference).
/// - If `FindClass` fails (class not found), an exception is already pending in
///   the JVM: the caller must return [`JNI_ERROR_RETURN`] without making any
///   other blocking JNI call.
pub unsafe fn throw_new(env: *mut JNIEnv, class_name: &CStr, message: &str) -> jint {
    // SAFETY: the preconditions documented above (valid env)
    let functions = unsafe { &*(*env).functions };
    let message_bytes = error::message_bytes_for_jni(message);
    let message_c = CString::new(message_bytes).unwrap_or_else(|_| c"Rust panic".into());
    // SAFETY: as above; `class_name` is a C literal of this crate
    let clazz = (functions.find_class)(env, class_name.as_ptr());
    if clazz.is_null() {
        return JNI_ERROR_RETURN;
    }
    // SAFETY: as above; `clazz` is a valid local reference in this frame
    (functions.throw_new)(env, clazz, message_c.as_ptr())
}

/// Run `body`; if it panics, throw a `java.lang.RuntimeException` in the JVM
/// with the panic message and return `-1`. Otherwise return the result of
/// `body` (a [`WeltError`] code or a documented value).
///
/// Every JNI export MUST go through this helper:
///
/// ```ignore
/// #[no_mangle]
/// pub extern "system" fn Java_org_pepsoft_worldpainter_nativeapi_WpNative_example(
///     env: *mut JNIEnv,
///     _class: jclass,
/// ) -> jint {
///     unsafe { jni_catch(env, || { /* body, not using env unless it fails */ }) }
/// }
/// ```
///
/// # Safety
/// `env` must be a valid JNI environment pointer from the current JVM thread.
/// If `body` panics, this function uses that pointer to raise a Java exception.
///
/// [`AssertUnwindSafe`] is sound here: export bodies only capture raw
/// pointers and parameters by value, never state that requires UnwindSafe.
pub unsafe fn jni_catch<F>(env: *mut JNIEnv, body: F) -> jint
where
    F: FnOnce() -> jint,
{
    match catch_unwind(AssertUnwindSafe(body)) {
        Ok(result) => result,
        Err(panic_payload) => {
            let message = error::panic_message(panic_payload);
            // SAFETY: `env` is the JNIEnv the JVM passed to the current export;
            // we are in its frame, where `ThrowNew` is allowed
            unsafe { throw_new(env, RUNTIME_EXCEPTION_CLASS, &message) };
            JNI_ERROR_RETURN
        }
    }
}

// ===== Exports (Java: org.pepsoft.worldpainter.nativeapi.WpNative) =====

/// The version of the native bridge. Must match
/// `WpNative.EXPECTED_NATIVE_VERSION` on the Java side.
pub const NATIVE_VERSION: jint = 1;

/// `WpNative.nativeVersion()`: the version of the native bridge.
///
/// Returns the version, at least 1, or `-1` with a
/// `java.lang.RuntimeException` if Rust panics.
///
/// # Safety
/// `env` must be the valid JNI environment pointer supplied by the JVM.
#[no_mangle]
pub unsafe extern "system" fn Java_org_pepsoft_worldpainter_nativeapi_WpNative_nativeVersion(
    env: *mut JNIEnv,
    _class: jclass,
) -> jint {
    // SAFETY: `env` is supplied by the JVM for this native call.
    unsafe { jni_catch(env, || NATIVE_VERSION) }
}

/// `WpNative.nativeTileViewCheck(int heightsLen, int terrainLen, int waterLen)`:
/// checks the length invariants of the `WpTileView` contract. Each length must
/// be `0` (data absent) or a positive multiple of `TILE_SIZE * TILE_SIZE`
/// (16,384); negative lengths are rejected.
///
/// Returns [`WeltError::Ok`] (0) if the invariants hold and
/// [`WeltError::IllegalArgument`] (2) otherwise, without an exception, leaving
/// the decision to the Java caller; or `-1` with a
/// `java.lang.RuntimeException` if Rust panics.
///
/// # Safety
/// `env` must be the valid JNI environment pointer supplied by the JVM.
#[no_mangle]
pub unsafe extern "system" fn Java_org_pepsoft_worldpainter_nativeapi_WpNative_nativeTileViewCheck(
    env: *mut JNIEnv,
    _class: jclass,
    heights_len: jint,
    terrain_len: jint,
    water_len: jint,
) -> jint {
    // SAFETY: `env` is supplied by the JVM for this native call.
    unsafe {
        jni_catch(env, || {
            // A pure body (no memory access, no env): the ABI module owns the
            // invariants
            abi::check_lengths(heights_len, terrain_len, water_len).code()
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// The start of the table must have exactly 15 entries (indices 0..=14),
    /// with `throw_new` at index 14, as fixed by the JNI standard.
    #[test]
    fn jni_vtable_layout_is_pinned() {
        use std::mem::{offset_of, size_of};
        assert_eq!(size_of::<JNINativeInterface>(), 15 * 8);
        assert_eq!(size_of::<JNIEnv>(), 8);
        assert_eq!(offset_of!(JNINativeInterface, get_version), 4 * 8);
        assert_eq!(offset_of!(JNINativeInterface, find_class), 6 * 8);
        assert_eq!(offset_of!(JNINativeInterface, throw), 13 * 8);
        assert_eq!(offset_of!(JNINativeInterface, throw_new), 14 * 8);
    }

    /// The exports can be called without a JVM when they do not panic: the
    /// `JNIEnv` is ONLY dereferenced on the panic path.
    #[test]
    fn exports_run_pure_bodies_without_env() {
        let null_env = std::ptr::null_mut();
        let null_class = std::ptr::null_mut();
        assert_eq!(
            unsafe {
                Java_org_pepsoft_worldpainter_nativeapi_WpNative_nativeVersion(null_env, null_class)
            },
            1
        );
        assert_eq!(
            unsafe {
                Java_org_pepsoft_worldpainter_nativeapi_WpNative_nativeTileViewCheck(
                    null_env, null_class, 16384, 16384, 16384,
                )
            },
            0
        );
        assert_eq!(
            unsafe {
                Java_org_pepsoft_worldpainter_nativeapi_WpNative_nativeTileViewCheck(
                    null_env, null_class, 16384, 16385, 0,
                )
            },
            2
        );
    }

    /// The helper returns the result of the body without touching `env`.
    #[test]
    fn jni_catch_returns_body_result_on_happy_path() {
        // SAFETY: the closure cannot panic, so the helper does not dereference env.
        assert_eq!(unsafe { jni_catch(std::ptr::null_mut(), || 7) }, 7);
    }

    #[test]
    fn native_version_matches_java_constant() {
        // Must match WpNative.EXPECTED_NATIVE_VERSION on the Java side
        assert_eq!(NATIVE_VERSION, 1);
        assert_eq!(JNI_ERROR_RETURN, -1);
    }
}

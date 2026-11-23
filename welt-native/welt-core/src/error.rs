//! Error model of the native Welt core.
//!
//! How Rust errors reach Java:
//!
//! - Every JNI export (`jni.rs`) wraps its body in [`std::panic::catch_unwind`]
//!   through the `jni_catch` helper.
//! - On a panic, the message is extracted by [`panic_message`] and encoded for
//!   JNI by [`message_bytes_for_jni`]; `jni.rs` then throws the matching
//!   exception (`java.lang.RuntimeException` for a panic) with `ThrowNew`, and
//!   the export returns [`JNI_ERROR_RETURN`] (`-1`).
//! - Without a panic, a failing export returns a [`WeltError`] code, without an
//!   exception: the normal way to report a documented invariant to Java, where
//!   the caller decides whether to ignore it or throw.
//!
//! This module deliberately only uses `std` and knows nothing of the JNI types,
//! which live in `jni.rs` with the raw function table: it maps panic payloads
//! to messages and [`WeltError`]s to codes and exception classes, while
//! `jni.rs` makes the calls.

use std::any::Any;
use std::ffi::CStr;

/// Returned by a JNI export after it has thrown an exception in the JVM (a Rust
/// panic becomes a `java.lang.RuntimeException`).
pub const JNI_ERROR_RETURN: i32 = -1;

/// The exception thrown in the JVM when Rust panics (a name with slashes, as
/// `FindClass` and `ThrowNew` expect).
pub const RUNTIME_EXCEPTION_CLASS: &CStr = c"java/lang/RuntimeException";

/// The error codes of the Welt bridge. The discriminants are part of the ABI:
/// never renumber them. The Java counterparts are `WpNative.WELT_ERROR_*`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
#[repr(i32)]
pub enum WeltError {
    /// No error.
    Ok = 0,
    /// A required pointer or reference was null on the Java side.
    NullPointer = 1,
    /// An argument violates a documented invariant (size, range, state).
    IllegalArgument = 2,
    /// An unexpected internal error (broken invariant, impossible state).
    Internal = 3,
}

impl WeltError {
    /// The raw numeric code (`jint`) returned to the JVM.
    pub const fn code(self) -> i32 {
        self as i32
    }

    /// A short name, for logs and messages.
    pub const fn name(self) -> &'static str {
        match self {
            WeltError::Ok => "Ok",
            WeltError::NullPointer => "NullPointer",
            WeltError::IllegalArgument => "IllegalArgument",
            WeltError::Internal => "Internal",
        }
    }

    /// The Java exception class (with slashes) matching this code, for the
    /// `throw_new` helper in `jni.rs`.
    pub const fn exception_class(self) -> &'static CStr {
        match self {
            WeltError::Ok | WeltError::Internal => RUNTIME_EXCEPTION_CLASS,
            WeltError::NullPointer => c"java/lang/NullPointerException",
            WeltError::IllegalArgument => c"java/lang/IllegalArgumentException",
        }
    }

    /// Decode a raw code returned by an export, if it is known.
    pub const fn from_code(code: i32) -> Option<WeltError> {
        match code {
            0 => Some(WeltError::Ok),
            1 => Some(WeltError::NullPointer),
            2 => Some(WeltError::IllegalArgument),
            3 => Some(WeltError::Internal),
            _ => None,
        }
    }
}

/// Extract a readable message from a panic payload caught by
/// [`std::panic::catch_unwind`].
pub fn panic_message(payload: Box<dyn Any + Send>) -> String {
    if let Some(message) = payload.downcast_ref::<&'static str>() {
        (*message).to_string()
    } else if let Some(message) = payload.downcast_ref::<String>() {
        message.clone()
    } else {
        "Rust panic (non-textual payload)".to_string()
    }
}

/// Encode a message as bytes that `ThrowNew` and `NewStringUTF` accept (the
/// JVM's modified UTF-8):
///
/// - no NUL bytes inside (C strings end with NUL, and U+0000 would be encoded
///   as `0xC0 0x80` in modified UTF-8); they are replaced with spaces;
/// - characters outside the BMP are replaced with U+FFFD: modified UTF-8 would
///   need surrogate pairs (CESU-8), which is not worth the risk of a garbled
///   exception message.
pub fn message_bytes_for_jni(message: &str) -> Vec<u8> {
    let mut bytes = Vec::with_capacity(message.len());
    for character in message.chars() {
        match character {
            '\0' => bytes.push(b' '),
            character if (character as u32) > 0xFFFF => {
                bytes.extend_from_slice("\u{FFFD}".as_bytes())
            }
            character => {
                let mut buffer = [0u8; 4];
                bytes.extend_from_slice(character.encode_utf8(&mut buffer).as_bytes());
            }
        }
    }
    bytes
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn codes_are_abi_stable() {
        assert_eq!(WeltError::Ok.code(), 0);
        assert_eq!(WeltError::NullPointer.code(), 1);
        assert_eq!(WeltError::IllegalArgument.code(), 2);
        assert_eq!(WeltError::Internal.code(), 3);
    }

    #[test]
    fn from_code_roundtrips() {
        for code in [
            WeltError::Ok,
            WeltError::NullPointer,
            WeltError::IllegalArgument,
            WeltError::Internal,
        ] {
            assert_eq!(WeltError::from_code(code.code()), Some(code));
        }
        assert_eq!(WeltError::from_code(-1), None);
        assert_eq!(WeltError::from_code(4), None);
    }

    #[test]
    fn exception_classes_are_slashed_jni_names() {
        assert_eq!(
            WeltError::Internal.exception_class().to_bytes(),
            b"java/lang/RuntimeException"
        );
        assert_eq!(
            WeltError::NullPointer.exception_class().to_bytes(),
            b"java/lang/NullPointerException"
        );
        assert_eq!(
            WeltError::IllegalArgument.exception_class().to_bytes(),
            b"java/lang/IllegalArgumentException"
        );
    }

    #[test]
    fn panic_message_extracts_common_payloads() {
        assert_eq!(panic_message(Box::new("boom")), "boom");
        assert_eq!(panic_message(Box::new(String::from("boom 2"))), "boom 2");
        // A non textual payload (any struct): a generic message, no crash
        assert_eq!(
            panic_message(Box::new(42)),
            "Rust panic (non-textual payload)"
        );
    }

    #[test]
    fn message_bytes_are_jni_safe() {
        // NUL inside removed
        let bytes = message_bytes_for_jni("a\0b");
        assert_eq!(bytes, b"a b");
        // Outside the BMP (emoji): U+FFFD, not a 4 byte sequence, which CESU-8 forbids
        let bytes = message_bytes_for_jni("\u{1F600}");
        assert_eq!(bytes, "\u{FFFD}".as_bytes());
        // Inside the BMP: kept as is
        let bytes = message_bytes_for_jni("caf\u{e9}");
        assert_eq!(bytes, "caf\u{e9}".as_bytes());
    }
}

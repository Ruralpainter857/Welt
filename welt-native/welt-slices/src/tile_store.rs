//! Native storage for idle tile planes.
//!
//! Java hands over a complete 128 x 128 plane, which is encoded with
//! [`welt_core::tile_planes`] and kept here behind an opaque handle; the Java
//! array can then be dropped. Decoding writes the exact cells back into a Java
//! array. A handle is owned by exactly one Java object, which releases it once.
use super::critical_array::CriticalArray;
use super::*;
use std::sync::atomic::{AtomicI64, Ordering};
use welt_core::tile_planes::{self, CellWidth, CELLS};

/// Encoded bytes currently held for Java, for diagnostics.
static STORED_BYTES: AtomicI64 = AtomicI64::new(0);

struct StoredPlane {
    data: Box<[u8]>,
}

impl Drop for StoredPlane {
    fn drop(&mut self) {
        STORED_BYTES.fetch_sub(self.data.len() as i64, Ordering::Relaxed);
    }
}

/// # Safety
/// `array` is a primitive Java array whose element size matches `width`.
unsafe fn store(env: *mut JNIEnv, array: jobject, width: CellWidth) -> jlong {
    let mut handle = 0;
    unsafe {
        jni_catch(env, || {
            if array.is_null() || array_length(env, array) != CELLS as jint {
                return -1;
            }
            let mut cells = vec![0i32; CELLS];
            {
                let Some(source) = CriticalArray::acquire(env, array, JNI_ABORT) else {
                    return -1;
                };
                read_cells(source.pointer, width, &mut cells);
            }
            let data = tile_planes::encode(width, &cells).into_boxed_slice();
            STORED_BYTES.fetch_add(data.len() as i64, Ordering::Relaxed);
            handle = Box::into_raw(Box::new(StoredPlane { data })) as jlong;
            0
        });
    }
    handle
}

/// # Safety
/// `handle` was returned by a store function and has not been released;
/// `array` is a primitive Java array whose element size matches `width`.
unsafe fn load(env: *mut JNIEnv, handle: jlong, array: jobject, width: CellWidth) -> jint {
    unsafe {
        jni_catch(env, || {
            if handle == 0 || array.is_null() || array_length(env, array) != CELLS as jint {
                return -1;
            }
            let plane = &*(handle as *const StoredPlane);
            if tile_planes::encoded_width(&plane.data) != Ok(width) {
                return -1;
            }
            // Decode into Rust memory first, so that a malformed plane leaves
            // the Java array untouched.
            let mut cells = vec![0i32; CELLS];
            if tile_planes::decode(&plane.data, |index, value| cells[index] = value).is_err() {
                return -1;
            }
            let Some(target) = CriticalArray::acquire(env, array, 0) else {
                return -1;
            };
            write_cells(target.pointer, width, &cells);
            0
        })
    }
}

unsafe fn array_length(env: *mut JNIEnv, array: jobject) -> jint {
    type Length = unsafe extern "system" fn(*mut JNIEnv, jobject) -> jint;
    unsafe {
        let length: Length = std::mem::transmute(function(env, GET_ARRAY_LENGTH));
        length(env, array)
    }
}

unsafe fn read_cells(pointer: *mut c_void, width: CellWidth, cells: &mut [i32]) {
    unsafe {
        match width {
            CellWidth::Byte => {
                for (cell, &value) in cells
                    .iter_mut()
                    .zip(slice::from_raw_parts(pointer.cast::<u8>(), CELLS))
                {
                    *cell = value as i32;
                }
            }
            CellWidth::Short => {
                for (cell, &value) in cells
                    .iter_mut()
                    .zip(slice::from_raw_parts(pointer.cast::<u16>(), CELLS))
                {
                    *cell = value as i32;
                }
            }
            CellWidth::Int => {
                cells.copy_from_slice(slice::from_raw_parts(pointer.cast::<i32>(), CELLS))
            }
        }
    }
}

unsafe fn write_cells(pointer: *mut c_void, width: CellWidth, cells: &[i32]) {
    unsafe {
        match width {
            CellWidth::Byte => {
                for (target, &cell) in slice::from_raw_parts_mut(pointer.cast::<u8>(), CELLS)
                    .iter_mut()
                    .zip(cells)
                {
                    *target = cell as u8;
                }
            }
            CellWidth::Short => {
                for (target, &cell) in slice::from_raw_parts_mut(pointer.cast::<u16>(), CELLS)
                    .iter_mut()
                    .zip(cells)
                {
                    *target = cell as u16;
                }
            }
            CellWidth::Int => {
                slice::from_raw_parts_mut(pointer.cast::<i32>(), CELLS).copy_from_slice(cells)
            }
        }
    }
}

/// # Safety
/// `cells` is a `byte[]`.
#[no_mangle]
pub unsafe extern "system" fn Java_org_pepsoft_worldpainter_nativeapi_NativeTileStore_nativeStoreBytes(
    env: *mut JNIEnv,
    _class: jclass,
    cells: jobject,
) -> jlong {
    unsafe { store(env, cells, CellWidth::Byte) }
}

/// # Safety
/// `cells` is a `short[]`.
#[no_mangle]
pub unsafe extern "system" fn Java_org_pepsoft_worldpainter_nativeapi_NativeTileStore_nativeStoreShorts(
    env: *mut JNIEnv,
    _class: jclass,
    cells: jobject,
) -> jlong {
    unsafe { store(env, cells, CellWidth::Short) }
}

/// # Safety
/// `cells` is an `int[]`.
#[no_mangle]
pub unsafe extern "system" fn Java_org_pepsoft_worldpainter_nativeapi_NativeTileStore_nativeStoreInts(
    env: *mut JNIEnv,
    _class: jclass,
    cells: jobject,
) -> jlong {
    unsafe { store(env, cells, CellWidth::Int) }
}

/// # Safety
/// `handle` is live and `cells` is a `byte[]`.
#[no_mangle]
pub unsafe extern "system" fn Java_org_pepsoft_worldpainter_nativeapi_NativeTileStore_nativeLoadBytes(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    cells: jobject,
) -> jint {
    unsafe { load(env, handle, cells, CellWidth::Byte) }
}

/// # Safety
/// `handle` is live and `cells` is a `short[]`.
#[no_mangle]
pub unsafe extern "system" fn Java_org_pepsoft_worldpainter_nativeapi_NativeTileStore_nativeLoadShorts(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    cells: jobject,
) -> jint {
    unsafe { load(env, handle, cells, CellWidth::Short) }
}

/// # Safety
/// `handle` is live and `cells` is an `int[]`.
#[no_mangle]
pub unsafe extern "system" fn Java_org_pepsoft_worldpainter_nativeapi_NativeTileStore_nativeLoadInts(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    cells: jobject,
) -> jint {
    unsafe { load(env, handle, cells, CellWidth::Int) }
}

/// # Safety
/// `handle` is live (or zero) and is not used again afterwards.
#[no_mangle]
pub unsafe extern "system" fn Java_org_pepsoft_worldpainter_nativeapi_NativeTileStore_nativeRelease(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    if handle != 0 {
        drop(unsafe { Box::from_raw(handle as *mut StoredPlane) });
    }
}

/// # Safety
/// `handle` is live.
#[no_mangle]
pub unsafe extern "system" fn Java_org_pepsoft_worldpainter_nativeapi_NativeTileStore_nativeEncodedSize(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) -> jint {
    if handle == 0 {
        -1
    } else {
        let plane = unsafe { &*(handle as *const StoredPlane) };
        plane.data.len() as jint
    }
}

#[no_mangle]
pub extern "system" fn Java_org_pepsoft_worldpainter_nativeapi_NativeTileStore_nativeStoredBytes(
    _env: *mut JNIEnv,
    _class: jclass,
) -> jlong {
    STORED_BYTES.load(Ordering::Relaxed)
}

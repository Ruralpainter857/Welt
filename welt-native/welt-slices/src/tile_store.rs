//! Native storage for idle tile planes.
//!
//! Java hands over a complete 128 x 128 plane, which is encoded with
//! [`welt_core::tile_planes`] and kept here behind an opaque handle; the Java
//! array can then be dropped. Decoding writes the exact cells back into a Java
//! array. A handle is owned by exactly one Java object, which releases it once.
//!
//! Planes of two and four byte cells, the heights and water levels, also keep
//! their four edges apart unless they hold a single value, so that the cells
//! along the edge of an idle tile, which the views read from the tiles next to
//! the one they draw, cost no decoding of the whole plane.
use super::critical_array::CriticalArray;
use super::*;
use std::sync::atomic::{AtomicI64, Ordering};
use welt_core::tile_planes::{self, CellWidth, CELLS};

/// Encoded bytes currently held for Java, for diagnostics.
static STORED_BYTES: AtomicI64 = AtomicI64::new(0);

struct StoredPlane {
    data: Box<[u8]>,
    /// The edges of the plane, see [`tile_planes::encode_edges`].
    edges: Option<Box<[u8]>>,
}

impl StoredPlane {
    fn size(&self) -> usize {
        self.data.len() + self.edges.as_ref().map_or(0, |edges| edges.len())
    }
}

impl Drop for StoredPlane {
    fn drop(&mut self) {
        STORED_BYTES.fetch_sub(self.size() as i64, Ordering::Relaxed);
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
            let edges = (width != CellWidth::Byte && !tile_planes::is_uniform(&data))
                .then(|| tile_planes::encode_edges(width, &cells).into_boxed_slice());
            let plane = StoredPlane { data, edges };
            STORED_BYTES.fetch_add(plane.size() as i64, Ordering::Relaxed);
            handle = Box::into_raw(Box::new(plane)) as jlong;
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
        plane.size() as jint
    }
}

/// Writes the cells along one edge of a plane into `cells`, an `int[128]`:
/// edge 0 is the first row, 1 the last row, 2 the first column and 3 the last
/// column. Returns 0 on success, 1 if the plane keeps no edges and -1 on error.
///
/// # Safety
/// `handle` is live and `cells` is an `int[]`.
#[no_mangle]
pub unsafe extern "system" fn Java_org_pepsoft_worldpainter_nativeapi_NativeTileStore_nativeLoadEdge(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    edge: jint,
    cells: jobject,
) -> jint {
    unsafe {
        jni_catch(env, || {
            if handle == 0
                || cells.is_null()
                || array_length(env, cells) != tile_planes::SIDE as jint
                || !(0..tile_planes::EDGES as jint).contains(&edge)
            {
                return -1;
            }
            let plane = &*(handle as *const StoredPlane);
            let Some(edges) = &plane.edges else {
                return 1;
            };
            let Ok(width) = tile_planes::encoded_width(&plane.data) else {
                return -1;
            };
            let mut values = [0i32; tile_planes::SIDE];
            if tile_planes::decode_edge(width, edges, edge as usize, &mut values).is_err() {
                return -1;
            }
            let Some(target) = CriticalArray::acquire(env, cells, 0) else {
                return -1;
            };
            slice::from_raw_parts_mut(target.pointer.cast::<i32>(), tile_planes::SIDE)
                .copy_from_slice(&values);
            0
        })
    }
}

#[no_mangle]
pub extern "system" fn Java_org_pepsoft_worldpainter_nativeapi_NativeTileStore_nativeStoredBytes(
    _env: *mut JNIEnv,
    _class: jclass,
) -> jlong {
    STORED_BYTES.load(Ordering::Relaxed)
}

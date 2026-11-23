//! Data ABI of the Welt bridge: the C-compatible `WpTileView` contract.
//!
//! # What this contract fixes
//!
//! The native bridge NEVER crosses the JNI boundary pixel by pixel: native
//! functions receive **bulk views**, either a complete tile (`WpTileView`) or
//! an array of views for a rectangular area spanning several tiles
//! (`*const WpTileView` plus a count). The JNI overhead of each call is
//! therefore spread over at least 16,384 pixels (~256 KB of raw data).
//!
//! The layout below is **frozen for version 1** (see
//! [`WP_TILE_VIEW_ABI_VERSION`] and the static size and offset assertions at
//! the end of this file). Any change must add fields AT THE END and increment
//! the version; never reorder or remove a field.
//!
//! # Buffer semantics (the Java [`Tile`] contract)
//!
//! | Field | C type | Contents |
//! |---|---|---|
//! | `heights` | `u16[TILE_PIXELS]` | raw fixed point height: `float height = raw / 256f + min_height` (as `Tile.getHeight`; unsigned values, zero based) |
//! | `terrain` | `u8[TILE_PIXELS]` | `Terrain.values()` ordinal (see `Tile.getTerrain`: `TERRAIN_VALUES[byte & 0xFF]`) |
//! | `water` | `u8[TILE_PIXELS]` | raw zero based water level: `water = raw + min_height` (see `Tile.getWaterLevel`) |
//! | bit layers | `u64[]` | `java.util.BitSet` words: logical bit *n* is bit `(n % 64)` of word `(n / 64)`, least significant first (see `BitSet.toLongArray`), padded to the fixed number of words |
//! | byte layers | `u8[]` | `BYTE`: one value 0-255 per pixel; `NIBBLE`: 2 pixels per byte (even pixel in the low nibble `& 0x0F`, odd pixel in the high nibble `>> 4`), exactly as `Tile.getLayerValue` |
//!
//! Indexing within a tile (as in `Tile`): `x | (y << TILE_SIZE_BITS)`
//! (see [`tile_index`]). For bit per chunk layers:
//! `(x >> 4) + (y >> 4) * (TILE_SIZE >> 4)` (see [`bit_per_chunk_index`]).
//!
//! # Layer identity (`layer_id`)
//!
//! `layer_id` is an opaque 32-bit identifier interpreted **by each export**:
//! by convention the Java caller passes, in the same call, the table of layers
//! (an array of `Layer` objects or agreed ordinals) of which `layer_id` is the
//! index. The ABI only requires it to be unique within one `WpTileView`. Each
//! consumer defines the exact table in its own contract.
//!
//! `data_size` uses the ordinals of the Java `Layer.DataSize` enum
//! (`BIT = 0`, `NIBBLE = 1`, `BYTE = 2`, `BIT_PER_CHUNK = 3`; see [`data_size`]).
//!
//! # Memory safety rules
//!
//! - A pointer is only dereferenced if its length is > 0; a length of 0 means
//!   the data is absent, and the pointer may be null.
//! - The buffers belong to the caller (the JVM): they are **read only** in v1
//!   and only valid for the duration of the native call; Rust never keeps them
//!   beyond its return.
//! - Endianness: `u64` words are in native byte order. Since Rust and the JVM
//!   run in the same process, the words produced by `BitSet.toLongArray()`
//!   can be used directly.
//!
//! # Read path (v1)
//!
//! Read only, canonically through `Dimension.getSnapshot()`
//! (`DimensionSnapshot`/`RODelegatingDimension`): the Java facade
//! `org.pepsoft.worldpainter.nativeapi.TileView` builds a read only view from
//! the arrays of a `Tile`, never from live copy-on-write buffers without going
//! through the existing read boundary.
//!
//! # Future write path (documented, not implemented in v1)
//!
//! The arrays of a `Tile` **are** the copy-on-write buffers of the undo
//! manager, so native code NEVER writes to them directly. The write path is:
//! (1) Java inhibits events (`Dimension.setEventsInhibited(true)`); (2) native
//! code computes its results **in bulk** in its own staging buffers; (3) Java
//! applies the changes through the existing setters (`Tile.setHeight`, etc.)
//! in a single pass; (4) `setEventsInhibited(false)` fires the single burst of
//! events, the pattern interactive strokes already use. Exports that need it
//! add a dedicated, versioned, mutable `WpTileView`.
//!
//! # Parallelism
//!
//! Native functions are pure and synchronous. Bulk APIs documented as
//! "parallel" may parallelise internally (scoped threads): the views are
//! immutable for the duration of the call.

use crate::error::WeltError;

// ===== Contract constants (mirroring org.pepsoft.worldpainter.Constants) =====

/// The side of a tile, in pixels (`Constants.TILE_SIZE`).
pub const TILE_SIZE: usize = 128;

/// Shift for the `x | (y << TILE_SIZE_BITS)` indexing (`Constants.TILE_SIZE_BITS`).
pub const TILE_SIZE_BITS: u32 = 7;

/// Mask within a tile: `x & TILE_SIZE_MASK` (`Constants.TILE_SIZE_MASK`).
pub const TILE_SIZE_MASK: usize = TILE_SIZE - 1;

/// Pixels per tile: 128 × 128 = 16,384.
pub const TILE_PIXELS: usize = TILE_SIZE * TILE_SIZE;

/// Bits per bit layer word (the size of a Java `long`).
pub const WORD_BITS: usize = 64;

/// Words of a `DataSize.BIT` layer: 16,384 bits / 64 = 256 words.
pub const BIT_LAYER_WORDS: usize = TILE_PIXELS / WORD_BITS;

/// Cells of a `DataSize.BIT_PER_CHUNK` layer: 8 × 8 chunks of 16 × 16.
pub const BIT_PER_CHUNK_LAYER_CELLS: usize = (TILE_SIZE / 16) * (TILE_SIZE / 16);

/// Words of a `DataSize.BIT_PER_CHUNK` layer: 64 bits / 64 = 1 word.
pub const BIT_PER_CHUNK_LAYER_WORDS: usize = BIT_PER_CHUNK_LAYER_CELLS / WORD_BITS;

/// Bytes of a `DataSize.NIBBLE` layer: 16,384 pixels / 2 = 8,192 bytes.
pub const NIBBLE_LAYER_BYTES: usize = TILE_PIXELS / 2;

/// Version of the `WpTileView` layout contract (increment on ANY change).
pub const WP_TILE_VIEW_ABI_VERSION: u32 = 1;

/// Ordinals of `org.pepsoft.worldpainter.layers.Layer.DataSize`; do not renumber.
pub mod data_size {
    /// `Layer.DataSize.BIT.ordinal()`: one bit per pixel.
    pub const BIT: u32 = 0;
    /// `Layer.DataSize.NIBBLE.ordinal()`: 4 bits per pixel, 2 pixels per byte.
    pub const NIBBLE: u32 = 1;
    /// `Layer.DataSize.BYTE.ordinal()`: one byte per pixel (intensity 0-255).
    pub const BYTE: u32 = 2;
    /// `Layer.DataSize.BIT_PER_CHUNK.ordinal()`: one bit per 16×16 chunk.
    pub const BIT_PER_CHUNK: u32 = 3;
}

// ===== Indexing =====

/// Index of pixel `(x, y)` within a tile, as in `Tile`:
/// `x | (y << TILE_SIZE_BITS)`.
#[inline]
pub const fn tile_index(x: usize, y: usize) -> usize {
    x | (y << TILE_SIZE_BITS)
}

/// Index of chunk `(x >> 4, y >> 4)` in a `BIT_PER_CHUNK` layer, as in
/// `Tile.getBitPerChunkLayerValue`: `(x >> 4) + (y >> 4) * (TILE_SIZE >> 4)`.
#[inline]
pub const fn bit_per_chunk_index(x: usize, y: usize) -> usize {
    (x >> 4) + ((y >> 4) * (TILE_SIZE >> 4))
}

// ===== Length validation =====

/// Whether a raw buffer length is valid for the contract: `0` (data absent)
/// or a **positive** multiple of [`TILE_PIXELS`], i.e. one tile, or several
/// tiles for a flat area buffer. This is the rule checked by the JNI export
/// `nativeTileViewCheck` (Java counterpart: `TileView.isValidLength`).
pub const fn is_valid_buffer_len(len: i32) -> bool {
    len >= 0 && (len as i64) % (TILE_PIXELS as i64) == 0
}

/// Check the three main buffer lengths of a view (multiples of
/// `TILE_SIZE * TILE_SIZE`, or 0). Used by the JNI export
/// `nativeTileViewCheck`; internal Rust functions prefer the stricter
/// [`WpTileView::validate`].
pub const fn check_lengths(heights_len: i32, terrain_len: i32, water_len: i32) -> WeltError {
    if !is_valid_buffer_len(heights_len)
        || !is_valid_buffer_len(terrain_len)
        || !is_valid_buffer_len(water_len)
    {
        WeltError::IllegalArgument
    } else {
        WeltError::Ok
    }
}

// ===== Views =====

/// A view of ONE bit layer of a tile.
///
/// `words` follows the layout of `java.util.BitSet`: logical bit *n* is bit
/// `(n % 64)` of word `(n / 64)` (least significant first). The Java facade
/// converts with `BitSet.toLongArray()` **and then pads to the exact number of
/// words** (the array of a Java `BitSet` may be shorter).
#[derive(Clone, Copy)]
#[repr(C)]
pub struct WpBitLayerView {
    /// Opaque layer identifier (see the module documentation: interpreted by each export).
    pub layer_id: u32,
    /// [`data_size::BIT`] or [`data_size::BIT_PER_CHUNK`].
    pub data_size: u32,
    /// 64-bit words (native byte order), or any pointer if `words_len == 0`.
    pub words: *const u64,
    /// Number of words: exactly [`BIT_LAYER_WORDS`] (BIT) or
    /// [`BIT_PER_CHUNK_LAYER_WORDS`] (BIT_PER_CHUNK).
    pub words_len: usize,
}

/// A view of ONE byte layer of a tile (`DataSize.BYTE` or `DataSize.NIBBLE`).
#[derive(Clone, Copy)]
#[repr(C)]
pub struct WpByteLayerView {
    /// Opaque layer identifier (see the module documentation: interpreted by each export).
    pub layer_id: u32,
    /// [`data_size::BYTE`] or [`data_size::NIBBLE`].
    pub data_size: u32,
    /// The data, or any pointer if `data_len == 0`.
    pub data: *const u8,
    /// [`TILE_PIXELS`] (BYTE) or [`NIBBLE_LAYER_BYTES`] (NIBBLE).
    pub data_len: usize,
}

/// A read only, C-compatible view of a 128×128 tile (pointers and lengths).
///
/// A rectangular area of several tiles is an array (`*const WpTileView` plus a
/// count). Tall tiles (`max_height - min_height > 256`, with Java `int[]` or
/// `short[]` buffers) cannot be represented in v1 and the Java facade rejects
/// them; an extension (dedicated 32-bit buffers and a flag) would require
/// `WP_TILE_VIEW_ABI_VERSION + 1`.
///
/// A shallow value type (pointers and lengths, no ownership): [`Copy`] copies
/// the bits without duplicating the buffers pointed to.
#[derive(Clone, Copy)]
#[repr(C)]
pub struct WpTileView {
    /// Version of the layout contract: [`WP_TILE_VIEW_ABI_VERSION`].
    pub abi_version: u32,
    /// Reserved; must be 0 in v1.
    pub flags: u32,
    /// Tile coordinates in the grid (`Tile.getX()`).
    pub x: i32,
    /// Tile coordinates in the grid (`Tile.getY()`).
    pub y: i32,
    /// Minimum height (`Tile.getMinHeight()`).
    pub min_height: i32,
    /// Maximum height (`Tile.getMaxHeight()`).
    pub max_height: i32,
    /// Raw zero based fixed point heights in 1/256ths: `TILE_PIXELS` entries,
    /// or absent (length 0).
    pub heights: *const u16,
    /// Number of entries in `heights` (in elements, not bytes).
    pub heights_len: usize,
    /// `Terrain.values()` ordinals: `TILE_PIXELS` entries, or absent.
    pub terrain: *const u8,
    /// Number of entries in `terrain`.
    pub terrain_len: usize,
    /// Raw zero based water levels: `TILE_PIXELS` entries, or absent.
    pub water: *const u8,
    /// Number of entries in `water`.
    pub water_len: usize,
    /// The bit layers of the tile (`WpBitLayerView[n]`), or absent if 0.
    pub bit_layers: *const WpBitLayerView,
    /// Number of views in `bit_layers`.
    pub bit_layers_len: usize,
    /// The byte layers of the tile (`WpByteLayerView[n]`), or absent if 0.
    pub byte_layers: *const WpByteLayerView,
    /// Number of views in `byte_layers`.
    pub byte_layers_len: usize,
}

impl WpBitLayerView {
    /// Check the invariants of this view (known data size, exact number of
    /// words, non null pointer if data is present).
    ///
    /// # Safety
    /// The view must be in valid memory (built by the caller or by the Java
    /// facade through a JNI export); this method does NOT dereference the data
    /// pointers, only the view itself.
    pub unsafe fn validate(&self) -> WeltError {
        let expected = match self.data_size {
            data_size::BIT => BIT_LAYER_WORDS,
            data_size::BIT_PER_CHUNK => BIT_PER_CHUNK_LAYER_WORDS,
            _ => return WeltError::IllegalArgument,
        };
        if self.words_len != expected {
            return WeltError::IllegalArgument;
        }
        if (self.words_len > 0) && self.words.is_null() {
            return WeltError::NullPointer;
        }
        WeltError::Ok
    }
}

impl WpByteLayerView {
    /// Check the invariants of this view (known data size, exact length, non
    /// null pointer if data is present).
    ///
    /// # Safety
    /// See [`WpBitLayerView::validate`]: only the view itself is read.
    pub unsafe fn validate(&self) -> WeltError {
        let expected = match self.data_size {
            data_size::BYTE => TILE_PIXELS,
            data_size::NIBBLE => NIBBLE_LAYER_BYTES,
            _ => return WeltError::IllegalArgument,
        };
        if self.data_len != expected {
            return WeltError::IllegalArgument;
        }
        if (self.data_len > 0) && self.data.is_null() {
            return WeltError::NullPointer;
        }
        WeltError::Ok
    }
}

impl WpTileView {
    /// Check all invariants of a complete view: version, flags, exact lengths
    /// per tile, consistent pointers and lengths, and the validity of each
    /// layer.
    ///
    /// Stricter than [`check_lengths`] (which validates raw area lengths):
    /// here each buffer belongs to ONE tile, with 0 or exactly
    /// [`TILE_PIXELS`] entries.
    ///
    /// # Safety
    /// The view and its `bit_layers`/`byte_layers` arrays must be in valid
    /// memory; the data pointers are not dereferenced (only tested against
    /// null).
    pub unsafe fn validate(&self) -> WeltError {
        if self.abi_version != WP_TILE_VIEW_ABI_VERSION {
            return WeltError::IllegalArgument;
        }
        if self.flags != 0 {
            return WeltError::IllegalArgument;
        }
        if self.max_height < self.min_height {
            return WeltError::IllegalArgument;
        }
        for (pointer, length) in [
            (self.heights.cast::<u8>(), self.heights_len),
            (self.terrain, self.terrain_len),
            (self.water, self.water_len),
        ] {
            if (length != 0) && (length != TILE_PIXELS) {
                return WeltError::IllegalArgument;
            }
            if (length > 0) && pointer.is_null() {
                return WeltError::NullPointer;
            }
        }
        if (self.bit_layers_len > 0) && self.bit_layers.is_null() {
            return WeltError::NullPointer;
        }
        // SAFETY: the caller guarantees that the array of views is valid for
        // `bit_layers_len` entries; `validate` only reads those views.
        for index in 0..self.bit_layers_len {
            let view = unsafe { self.bit_layers.add(index) };
            // SAFETY: `view` points into the valid array above.
            if unsafe { (*view).validate() } != WeltError::Ok {
                return WeltError::IllegalArgument;
            }
        }
        if (self.byte_layers_len > 0) && self.byte_layers.is_null() {
            return WeltError::NullPointer;
        }
        // SAFETY: as for `bit_layers` above.
        for index in 0..self.byte_layers_len {
            let view = unsafe { self.byte_layers.add(index) };
            // SAFETY: `view` points into the valid array above.
            if unsafe { (*view).validate() } != WeltError::Ok {
                return WeltError::IllegalArgument;
            }
        }
        WeltError::Ok
    }
}

// ===== Frozen v1 layout (ABI contract) =====
// Any change to the layout requires incrementing WP_TILE_VIEW_ABI_VERSION;
// these assertions catch accidental drift on 64-bit targets (Windows, Linux
// and macOS on x64 and ARM).

#[cfg(target_pointer_width = "64")]
const _: () = {
    use std::mem::{offset_of, size_of};

    assert!(size_of::<WpTileView>() == 104);
    assert!(std::mem::align_of::<WpTileView>() == 8);
    assert!(offset_of!(WpTileView, heights) == 24);
    assert!(offset_of!(WpTileView, heights_len) == 32);
    assert!(offset_of!(WpTileView, terrain) == 40);
    assert!(offset_of!(WpTileView, water) == 56);
    assert!(offset_of!(WpTileView, bit_layers) == 72);
    assert!(offset_of!(WpTileView, byte_layers) == 88);
    assert!(offset_of!(WpTileView, byte_layers_len) == 96);

    assert!(size_of::<WpBitLayerView>() == 24);
    assert!(offset_of!(WpBitLayerView, words) == 8);

    assert!(size_of::<WpByteLayerView>() == 24);
    assert!(offset_of!(WpByteLayerView, data) == 8);
};

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn constants_mirror_java() {
        assert_eq!(TILE_SIZE, 128);
        assert_eq!(TILE_SIZE_BITS, 7);
        assert_eq!(TILE_SIZE_MASK, 127);
        assert_eq!(TILE_PIXELS, 16384);
        assert_eq!(BIT_LAYER_WORDS, 256);
        assert_eq!(BIT_PER_CHUNK_LAYER_CELLS, 64);
        assert_eq!(BIT_PER_CHUNK_LAYER_WORDS, 1);
        assert_eq!(NIBBLE_LAYER_BYTES, 8192);
    }

    #[test]
    fn indexes_match_tile_semantics() {
        // Reference: Tile.getBitPerBlockLayerValue / Tile.setBitLayerValue.
        assert_eq!(tile_index(0, 0), 0);
        assert_eq!(tile_index(127, 0), 127);
        assert_eq!(tile_index(0, 1), 128);
        assert_eq!(tile_index(127, 127), 127 | (127 << 7));
        // Reference: Tile.getBitPerChunkLayerValue.
        assert_eq!(bit_per_chunk_index(0, 0), 0);
        assert_eq!(bit_per_chunk_index(16, 0), 1);
        assert_eq!(bit_per_chunk_index(0, 16), 8);
        assert_eq!(bit_per_chunk_index(127, 127), 7 + 7 * 8);
    }

    #[test]
    fn buffer_len_rules() {
        // Multiples of TILE_SIZE * TILE_SIZE, or 0 (nativeTileViewCheck).
        for len in [0, 16384, 32768, 16384 * 17] {
            assert!(is_valid_buffer_len(len), "len {len} should be valid");
        }
        for len in [-1, -16384, 1, 16383, 16385] {
            assert!(!is_valid_buffer_len(len), "len {len} should be invalid");
        }
        assert_eq!(check_lengths(16384, 16384, 16384), WeltError::Ok);
        assert_eq!(check_lengths(0, 0, 0), WeltError::Ok);
        assert_eq!(check_lengths(32768, 16384, 0), WeltError::Ok);
        assert_eq!(
            check_lengths(16384, 16385, 16384),
            WeltError::IllegalArgument
        );
        assert_eq!(check_lengths(-16384, 0, 0), WeltError::IllegalArgument);
    }

    #[test]
    fn validates_assembled_views() {
        let heights = [0u16; TILE_PIXELS];
        let terrain = [0u8; TILE_PIXELS];
        let water = [0u8; TILE_PIXELS];
        let view = WpTileView {
            abi_version: WP_TILE_VIEW_ABI_VERSION,
            flags: 0,
            x: 3,
            y: -4,
            min_height: 0,
            max_height: 128,
            heights: heights.as_ptr(),
            heights_len: heights.len(),
            terrain: terrain.as_ptr(),
            terrain_len: terrain.len(),
            water: water.as_ptr(),
            water_len: water.len(),
            bit_layers: std::ptr::null(),
            bit_layers_len: 0,
            byte_layers: std::ptr::null(),
            byte_layers_len: 0,
        };
        // SAFETY: the view is built on valid local arrays.
        assert_eq!(unsafe { view.validate() }, WeltError::Ok);

        // Unknown version: IllegalArgument.
        let mut bad = view;
        bad.abi_version = 99;
        // SAFETY: as above.
        assert_eq!(unsafe { bad.validate() }, WeltError::IllegalArgument);

        // Length neither 0 nor TILE_PIXELS: IllegalArgument.
        let mut bad = view;
        bad.terrain_len = 32768;
        // SAFETY: as above.
        assert_eq!(unsafe { bad.validate() }, WeltError::IllegalArgument);

        // Data announced but null pointer: NullPointer.
        let mut bad = view;
        bad.water = std::ptr::null();
        // SAFETY: as above.
        assert_eq!(unsafe { bad.validate() }, WeltError::NullPointer);

        // Absent (length 0, null pointer): Ok.
        let mut partial = view;
        partial.heights = std::ptr::null();
        partial.heights_len = 0;
        partial.water = std::ptr::null();
        partial.water_len = 0;
        // SAFETY: as above.
        assert_eq!(unsafe { partial.validate() }, WeltError::Ok);
    }

    #[test]
    fn validates_layer_views() {
        let words = [0u64; BIT_LAYER_WORDS];
        let bit = WpBitLayerView {
            layer_id: 7,
            data_size: data_size::BIT,
            words: words.as_ptr(),
            words_len: words.len(),
        };
        // SAFETY: the view is built on a valid local array.
        assert_eq!(unsafe { bit.validate() }, WeltError::Ok);

        let chunk = WpBitLayerView {
            layer_id: 8,
            data_size: data_size::BIT_PER_CHUNK,
            words: words.as_ptr(),
            words_len: BIT_PER_CHUNK_LAYER_WORDS,
        };
        // SAFETY: as above.
        assert_eq!(unsafe { chunk.validate() }, WeltError::Ok);

        let mut bad = bit;
        // Not the exact number of words
        bad.words_len = 255;
        // SAFETY: as above.
        assert_eq!(unsafe { bad.validate() }, WeltError::IllegalArgument);

        let mut bad = bit;
        bad.words = std::ptr::null();
        // SAFETY: as above.
        assert_eq!(unsafe { bad.validate() }, WeltError::NullPointer);

        let data = [0u8; NIBBLE_LAYER_BYTES];
        let nibble = WpByteLayerView {
            layer_id: 9,
            data_size: data_size::NIBBLE,
            data: data.as_ptr(),
            data_len: data.len(),
        };
        // SAFETY: the view is built on a valid local array.
        assert_eq!(unsafe { nibble.validate() }, WeltError::Ok);

        let byte_data = [0u8; TILE_PIXELS];
        let byte = WpByteLayerView {
            layer_id: 10,
            data_size: data_size::BYTE,
            data: byte_data.as_ptr(),
            data_len: byte_data.len(),
        };
        // SAFETY: the view is built on a valid local array.
        assert_eq!(unsafe { byte.validate() }, WeltError::Ok);

        // A layer view cannot be "absent": a layer without data is simply not
        // in the array of views. An invalid length gives IllegalArgument (not
        // NullPointer: the data is null, but the wrong length is tested first).
        let absent = WpByteLayerView {
            layer_id: 11,
            data_size: data_size::BYTE,
            data: std::ptr::null(),
            data_len: 0,
        };
        // SAFETY: local view, no pointer dereferenced.
        assert_eq!(unsafe { absent.validate() }, WeltError::IllegalArgument);
    }
}

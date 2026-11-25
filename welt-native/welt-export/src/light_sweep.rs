//! The first, complete sweep of the second export light pass for one chunk of the
//! 1.18+ format.
//!
//! `BlockPropertiesCalculator.secondPass` starts by visiting every block of the
//! dirty area, chunk by chunk, from the top down and then by z and x. For each
//! block it recalculates the leaf distance, sky light and block light from the
//! six neighbours, and every change is visible to the blocks visited after it.
//! During its part of the sweep a chunk only changes its own blocks, and the only
//! blocks of other chunks it reads lie along the faces of the four chunks around
//! it, which do not change meanwhile. So Java describes the chunk and those four
//! faces in a frame, and this module repeats the sweep of the chunk exactly.
//!
//! The frame reports which blocks changed, the new leaf distances, and the
//! sections and light arrays that came into existence along the way, in the same
//! way as `light_pass` does, so that Java can apply exactly the same changes.

use crate::light_pass::{default_sky, nibble, read, set_block, set_sky, write};

/// `"WLS1"`, little endian.
pub const MAGIC: i32 = 0x3153_4C57;
pub const HEADER: usize = 128;
pub const SECTION: usize = 13840;
pub const MAX_SECTIONS: usize = 64;
/// The most rows of blocks a sweep may cover.
pub const MAX_ROWS: usize = MAX_SECTIONS * 16;
/// The bytes of one face entry: sky light, block light and leaf distance.
pub const FACE_ENTRY: usize = 3;

// Header fields
const SECTION_COUNT: usize = 4;
const FIRST_LEVEL: usize = 8;
const MIN_HEIGHT: usize = 12;
const MAX_HEIGHT: usize = 16;
const SCAN_BOTTOM: usize = 20;
const SCAN_TOP: usize = 24;
/// In: the chunk's highest section with sky light; out: its new value.
const HIGHEST_SKY_SECTION: usize = 28;
const FLAGS: usize = 32;
const AIR_CODE: usize = 36;
const MIN_X: usize = 40;
const MAX_X: usize = 44;
const MIN_Z: usize = 48;
const MAX_Z: usize = 52;
const OUT_CHANGED: usize = 56;
const OUT_LEAVES: usize = 60;

pub const FLAG_SKY_LIGHT: i32 = 1;
pub const FLAG_BLOCK_LIGHT: i32 = 2;
pub const FLAG_LEAF_DISTANCE: i32 = 4;
/// Water lets daylight straight down (a water opacity of 1).
pub const FLAG_CLEAR_WATER: i32 = 8;

// The faces, in frame order
pub const FACE_WEST: usize = 0;
pub const FACE_EAST: usize = 1;
pub const FACE_NORTH: usize = 2;
pub const FACE_SOUTH: usize = 3;

// Section fields
const KIND: usize = 0;
const UNIFORM_CODE_OR_PALETTE_SIZE: usize = 4;
const STATE: usize = 8;
const PALETTE: usize = 16;
const INDEXES: usize = 1040;
const SKY: usize = 5136;
const BLOCK: usize = 7184;
/// Out: one bit per block that changed.
const CHANGED: usize = 9232;
/// Out: the new leaf distance of each block whose distance changed, zero elsewhere.
const LEAF: usize = 9744;

pub use crate::light_pass::{
    KIND_ABSENT, KIND_INDEXED, KIND_UNIFORM, STATE_BLOCK, STATE_BLOCK_ALLOCATED, STATE_CREATED,
    STATE_PRESENT, STATE_SKY, STATE_SKY_ALLOCATED,
};

// Material codes
pub const CODE_OPAQUE: u32 = 1;
pub const CODE_LEAF: u32 = 2;
pub const CODE_SUSTAINS_LEAVES: u32 = 4;
pub const CODE_EMPTY: u32 = 8;
pub const CODE_WATER: u32 = 16;
pub const CODE_OPACITY_SHIFT: u32 = 8;
pub const CODE_BLOCK_LIGHT_SHIFT: u32 = 16;
/// The leaf distance property, or zero where it is not set.
pub const CODE_DISTANCE_SHIFT: u32 = 20;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum LightSweepError {
    InvalidFrame,
    InvalidSection,
}

/// The offset of the first section in a frame whose sweep covers `rows` rows.
pub const fn sections_offset(rows: usize) -> usize {
    HEADER + 4 * rows * 16 * FACE_ENTRY
}

/// The length of a frame with `count` sections whose sweep covers `rows` rows.
pub const fn frame_length(rows: usize, count: usize) -> usize {
    sections_offset(rows) + count * SECTION
}

pub fn sweep(frame: &mut [u8]) -> Result<(), LightSweepError> {
    if frame.len() < HEADER || read(frame, 0) != MAGIC {
        return Err(LightSweepError::InvalidFrame);
    }
    let count = read(frame, SECTION_COUNT);
    let first_level = read(frame, FIRST_LEVEL);
    let min_height = read(frame, MIN_HEIGHT);
    let max_height = read(frame, MAX_HEIGHT);
    let bottom = read(frame, SCAN_BOTTOM);
    let top = read(frame, SCAN_TOP);
    let flags = read(frame, FLAGS);
    let (min_x, max_x, min_z, max_z) = (
        read(frame, MIN_X),
        read(frame, MAX_X),
        read(frame, MIN_Z),
        read(frame, MAX_Z),
    );
    if !(1..=MAX_SECTIONS as i32).contains(&count)
        || min_height >= max_height
        || bottom < min_height
        || top >= max_height
        || bottom > top
        || (top - bottom) as usize >= MAX_ROWS
        || !(0..16).contains(&min_x)
        || !(min_x + 1..=16).contains(&max_x)
        || !(0..16).contains(&min_z)
        || !(min_z + 1..=16).contains(&max_z)
        // The sections must cover the rows just below and above the sweep too
        || first_level > (bottom - 1).max(min_height) >> 4
        || first_level + count <= (top + 1).min(max_height - 1) >> 4
    {
        return Err(LightSweepError::InvalidFrame);
    }
    let rows = (top - bottom + 1) as usize;
    let sections = sections_offset(rows);
    if frame.len() < sections + count as usize * SECTION {
        return Err(LightSweepError::InvalidFrame);
    }
    let mut palettes = vec![[0u32; 256]; count as usize];
    for (section, palette) in palettes.iter_mut().enumerate() {
        let base = sections + section * SECTION;
        match read(frame, base + KIND) {
            KIND_ABSENT | KIND_UNIFORM => {}
            KIND_INDEXED => {
                let size = read(frame, base + UNIFORM_CODE_OR_PALETTE_SIZE);
                if !(1..=256).contains(&size)
                    || frame[base + INDEXES..base + INDEXES + 4096]
                        .iter()
                        .any(|&index| i32::from(index) >= size)
                {
                    return Err(LightSweepError::InvalidSection);
                }
                for (index, code) in palette.iter_mut().enumerate().take(size as usize) {
                    *code = read(frame, base + PALETTE + index * 4) as u32;
                }
            }
            _ => return Err(LightSweepError::InvalidSection),
        }
        frame[base + CHANGED..base + LEAF + 4096].fill(0);
    }

    let mut chunk = Chunk {
        sections,
        first_level,
        min_height,
        max_height,
        bottom,
        rows,
        highest: read(frame, HIGHEST_SKY_SECTION),
        air: read(frame, AIR_CODE) as u32,
        clear_water: flags & FLAG_CLEAR_WATER != 0,
        palettes,
        changed: 0,
        leaves: 0,
    };
    let area = (min_x, max_x, min_z, max_z);
    match (
        flags & FLAG_SKY_LIGHT != 0,
        flags & FLAG_BLOCK_LIGHT != 0,
        flags & FLAG_LEAF_DISTANCE != 0,
    ) {
        (true, true, true) => chunk.run::<true, true, true>(frame, top, area),
        (true, true, false) => chunk.run::<true, true, false>(frame, top, area),
        (true, false, true) => chunk.run::<true, false, true>(frame, top, area),
        (true, false, false) => chunk.run::<true, false, false>(frame, top, area),
        (false, true, true) => chunk.run::<false, true, true>(frame, top, area),
        (false, true, false) => chunk.run::<false, true, false>(frame, top, area),
        (false, false, true) => chunk.run::<false, false, true>(frame, top, area),
        (false, false, false) => {}
    }
    write(frame, HIGHEST_SKY_SECTION, chunk.highest);
    write(frame, OUT_CHANGED, chunk.changed);
    write(frame, OUT_LEAVES, chunk.leaves);
    Ok(())
}

/// The chunk being swept, read from and written to the frame.
struct Chunk {
    sections: usize,
    first_level: i32,
    min_height: i32,
    max_height: i32,
    bottom: i32,
    rows: usize,
    highest: i32,
    air: u32,
    clear_water: bool,
    palettes: Vec<[u32; 256]>,
    changed: i32,
    leaves: i32,
}

impl Chunk {
    fn run<const SKY_LIGHT: bool, const BLOCK_LIGHT: bool, const LEAF_DISTANCE: bool>(
        &mut self,
        frame: &mut [u8],
        top: i32,
        (min_x, max_x, min_z, max_z): (i32, i32, i32, i32),
    ) {
        // The blocks of a layer within the area, as a 256 bit set
        let mut area = [0u64; 4];
        for z in min_z..max_z {
            for x in min_x..max_x {
                let block = ((z << 4) | x) as usize;
                area[block / 64] |= 1 << (block % 64);
            }
        }
        // Visiting a block that cannot change has no effect at all. Each visit
        // only writes to its own block, and the values that decide this are
        // those of the block itself, so they are the same before the layer as
        // when its turn comes, and those blocks are left out where the area is
        // large enough to make finding them worth it
        let masked = (max_x - min_x) * (max_z - min_z) >= MASKED_AREA;
        let mut level = i32::MIN;
        let (mut daylight, mut lit) = (SKY_LIGHT, BLOCK_LIGHT);
        for y in (self.bottom..=top).rev() {
            if y >> 4 != level {
                level = y >> 4;
                daylight = SKY_LIGHT && self.sky_light_near(frame, level, top);
                lit = BLOCK_LIGHT && self.block_light_near(frame, level, top);
            }
            let unchanged = if masked {
                self.unchanged::<SKY_LIGHT, BLOCK_LIGHT, LEAF_DISTANCE>(frame, y, daylight, lit)
            } else {
                [0; 4]
            };
            for (index, (mut bits, unchanged)) in area.into_iter().zip(unchanged).enumerate() {
                bits &= !unchanged;
                while bits != 0 {
                    let block = (index * 64 + bits.trailing_zeros() as usize) as i32;
                    self.process::<SKY_LIGHT, BLOCK_LIGHT, LEAF_DISTANCE>(
                        frame,
                        block & 15,
                        y,
                        block >> 4,
                        daylight,
                        lit,
                    );
                    bits &= bits - 1;
                }
            }
        }
    }

    /// The blocks of a layer that [`Self::process`] would leave as they are
    /// whatever their neighbours, as a 256 bit set: blocks that are not leaves
    /// whose distance is calculated, whose sky light is either not calculated,
    /// none in an opaque block or full in any other, and whose block light is
    /// either not calculated, or kept or none in an opaque block.
    fn unchanged<const SKY_LIGHT: bool, const BLOCK_LIGHT: bool, const LEAF_DISTANCE: bool>(
        &self,
        frame: &[u8],
        y: i32,
        daylight: bool,
        lit: bool,
    ) -> [u64; 4] {
        let section = ((y >> 4) - self.first_level) as usize;
        let base = self.sections + section * SECTION;
        let state = read(frame, base + STATE);
        let sky_array = state & (STATE_PRESENT | STATE_SKY) == STATE_PRESENT | STATE_SKY;
        let block_array = state & (STATE_PRESENT | STATE_BLOCK) == STATE_PRESENT | STATE_BLOCK;
        let default_sky = default_sky(y >> 4, self.highest);
        let first = ((y & 15) as usize) << 8;
        let palette = &self.palettes[section];
        let indexes = &frame[base + INDEXES + first..base + INDEXES + first + 256];
        let (kind, uniform) = match read(frame, base + KIND) {
            KIND_INDEXED => (KIND_INDEXED, 0),
            KIND_UNIFORM => (
                KIND_UNIFORM,
                read(frame, base + UNIFORM_CODE_OR_PALETTE_SIZE) as u32,
            ),
            _ => (KIND_ABSENT, self.air),
        };
        let sky = &frame[base + SKY + first / 2..base + SKY + first / 2 + 128];
        let block_light = &frame[base + BLOCK + first / 2..base + BLOCK + first / 2 + 128];
        let mut unchanged = [0u64; 4];
        for i in 0..256 {
            let code = if kind == KIND_INDEXED {
                palette[usize::from(indexes[i])]
            } else {
                uniform
            };
            if LEAF_DISTANCE && code & CODE_LEAF != 0 {
                continue;
            }
            let opaque = code & CODE_OPAQUE != 0;
            let nibble_at = |array: &[u8]| (array[i / 2] >> ((i & 1) * 4)) & 0x0f;
            let sky_kept = !daylight || {
                let current = if sky_array {
                    nibble_at(sky)
                } else {
                    default_sky
                };
                current == if opaque { 0 } else { 15 }
            };
            let block_kept = !lit
                || (opaque
                    && ((code >> CODE_BLOCK_LIGHT_SHIFT) & 15 > 0
                        || !block_array
                        || nibble_at(block_light) == 0));
            if sky_kept && block_kept {
                unchanged[i / 64] |= 1 << (i % 64);
            }
        }
        unchanged
    }

    /// Whether any sky light can reach the blocks of a section during the
    /// sweep, in the same way as [`Self::block_light_near`]: from above the
    /// world, from the sections just above and below it (where a section
    /// without sky light above the highest one with sky light counts as lit),
    /// or along the faces next to it.
    fn sky_light_near(&self, frame: &[u8], level: i32, top: i32) -> bool {
        if ((level << 4) | 15).min(top) + 1 >= self.max_height {
            return true;
        }
        let last_level = self.first_level + (self.palettes.len() as i32) - 1;
        let sections = (level - 1).max(self.first_level)..=(level + 1).min(last_level);
        let in_sections = sections.into_iter().any(|level| {
            let base = self.base(level << 4);
            if read(frame, base + STATE) & (STATE_PRESENT | STATE_SKY) == STATE_PRESENT | STATE_SKY
            {
                frame[base + SKY..base + SKY + 2048]
                    .iter()
                    .any(|&light| light != 0)
            } else {
                default_sky(level, self.highest) != 0
            }
        });
        in_sections || self.faces_lit(frame, level, top, 0)
    }

    /// Whether any block light can reach the blocks of a section during the
    /// sweep: whether there is any in it, in the sections just above (as the
    /// sweep has left it) and below, or along the faces next to it. A block only
    /// takes the brightest light of its neighbours less its opacity, and a light
    /// source that is opaque keeps the light it has, so without any light
    /// around, the block light of the whole section stays as it is.
    fn block_light_near(&self, frame: &[u8], level: i32, top: i32) -> bool {
        let last_level = self.first_level + (self.palettes.len() as i32) - 1;
        let sections = (level - 1).max(self.first_level)..=(level + 1).min(last_level);
        let in_sections = sections.into_iter().any(|level| {
            let base = self.base(level << 4);
            read(frame, base + STATE) & (STATE_PRESENT | STATE_BLOCK) == STATE_PRESENT | STATE_BLOCK
                && frame[base + BLOCK..base + BLOCK + 2048]
                    .iter()
                    .any(|&light| light != 0)
        });
        in_sections || self.faces_lit(frame, level, top, 1)
    }

    /// Whether any face entry next to the rows of a section that the sweep
    /// visits has a nonzero value at `field` (0 for sky light, 1 for block
    /// light).
    fn faces_lit(&self, frame: &[u8], level: i32, top: i32, field: usize) -> bool {
        ((level << 4).max(self.bottom)..=((level << 4) | 15).min(top)).any(|y| {
            let row = (y - self.bottom) as usize;
            (0..4).any(|face| {
                let first = HEADER + (face * self.rows + row) * 16 * FACE_ENTRY;
                (0..16).any(|position| frame[first + position * FACE_ENTRY + field] != 0)
            })
        })
    }

    /// `BlockPropertiesCalculator.processSecondPassCell`.
    fn process<const SKY_LIGHT: bool, const BLOCK_LIGHT: bool, const LEAF_DISTANCE: bool>(
        &mut self,
        frame: &mut [u8],
        x: i32,
        y: i32,
        z: i32,
        daylight: bool,
        lit: bool,
    ) {
        let base = self.base(y);
        let block = block_index(x, y, z);
        let code = self.code(frame, base, block, y);
        let mut changed = false;
        if LEAF_DISTANCE && code & CODE_LEAF != 0 {
            let current = match self.distance(frame, base, block, code) {
                0 => 8,
                distance => distance,
            };
            let distance = current.min(self.calculate_distance(frame, x, y, z));
            if distance != current {
                frame[base + LEAF + block] = distance;
                self.leaves += 1;
                changed = true;
            }
        }
        let opaque = code & CODE_OPAQUE != 0;
        let opacity = if (SKY_LIGHT || BLOCK_LIGHT) && !opaque {
            ((code >> CODE_OPACITY_SHIFT) & 0xff) as i32
        } else {
            0
        };
        if SKY_LIGHT && daylight {
            let current = self.sky(frame, base, block, y);
            let new = if opaque {
                0
            } else if current < 15 {
                self.calculate_sky_light(frame, x, y, z, code, opacity)
            } else {
                15
            };
            if new != current {
                let mut state = read(frame, base + STATE);
                let level = y >> 4;
                set_sky(
                    &mut state,
                    &mut frame[base + SKY..base + SKY + 2048],
                    level,
                    &mut self.highest,
                    block,
                    new,
                );
                write(frame, base + STATE, state);
                changed = true;
            }
        }
        if BLOCK_LIGHT && lit {
            let current = self.block_light(frame, base, block);
            let new = if opaque {
                if (code >> CODE_BLOCK_LIGHT_SHIFT) & 15 > 0 {
                    current
                } else {
                    0
                }
            } else {
                current.max(self.calculate_block_light(frame, x, y, z, opacity))
            };
            if new != current {
                let mut state = read(frame, base + STATE);
                set_block(
                    &mut state,
                    &mut frame[base + BLOCK..base + BLOCK + 2048],
                    block,
                    new,
                );
                write(frame, base + STATE, state);
                changed = true;
            }
        }
        if changed {
            frame[base + CHANGED + block / 8] |= 1 << (block % 8);
            self.changed += 1;
        }
    }

    fn calculate_sky_light(
        &self,
        frame: &[u8],
        x: i32,
        y: i32,
        z: i32,
        code: u32,
        opacity: i32,
    ) -> u8 {
        let above = self.sky_at(frame, x, y + 1, z);
        if above == 15
            && self.clear_water
            && code & CODE_WATER != 0
            && (y >= self.max_height - 1 || self.code_at(frame, x, y + 1, z) & CODE_EMPTY != 0)
        {
            return 15;
        }
        let mut highest = above;
        for (dx, dy, dz) in NEIGHBOURS_BELOW_LAST {
            if highest >= 15 {
                break;
            }
            highest = highest.max(self.sky_at(frame, x + dx, y + dy, z + dz));
        }
        (i32::from(highest) - opacity.max(1)).max(0) as u8
    }

    fn calculate_block_light(&self, frame: &[u8], x: i32, y: i32, z: i32, opacity: i32) -> u8 {
        let mut highest = self.block_light_at(frame, x, y + 1, z);
        for (dx, dy, dz) in NEIGHBOURS_BELOW_LAST {
            if highest >= 15 {
                break;
            }
            highest = highest.max(self.block_light_at(frame, x + dx, y + dy, z + dz));
        }
        (i32::from(highest) - opacity.max(1)).max(0) as u8
    }

    fn calculate_distance(&self, frame: &[u8], x: i32, y: i32, z: i32) -> u8 {
        // A neighbouring leaf at distance 7 counts as 8, so do not start from 7
        let mut distance = u8::MAX;
        for (dx, dy, dz) in ALL_NEIGHBOURS {
            distance = distance.min(self.leaf_distance_to(frame, x + dx, y + dy, z + dz));
            if distance == 1 {
                break;
            }
        }
        distance
    }

    /// `BlockPropertiesCalculator.getSkyLightLevelAt`.
    fn sky_at(&self, frame: &[u8], x: i32, y: i32, z: i32) -> u8 {
        if y < self.min_height {
            0
        } else if y >= self.max_height {
            15
        } else if let Some(entry) = self.face(x, y, z) {
            frame[entry]
        } else {
            self.sky(frame, self.base(y), block_index(x, y, z), y)
        }
    }

    /// `BlockPropertiesCalculator.getBlockLightLevelAt`.
    fn block_light_at(&self, frame: &[u8], x: i32, y: i32, z: i32) -> u8 {
        if y < self.min_height || y >= self.max_height {
            0
        } else if let Some(entry) = self.face(x, y, z) {
            frame[entry + 1]
        } else {
            self.block_light(frame, self.base(y), block_index(x, y, z))
        }
    }

    /// `BlockPropertiesCalculator.getLeafDistanceTo`.
    fn leaf_distance_to(&self, frame: &[u8], x: i32, y: i32, z: i32) -> u8 {
        if y < self.min_height || y >= self.max_height {
            return 7;
        } else if let Some(entry) = self.face(x, y, z) {
            return frame[entry + 2];
        }
        let base = self.base(y);
        let block = block_index(x, y, z);
        let code = self.code(frame, base, block, y);
        if code & CODE_SUSTAINS_LEAVES != 0 {
            1
        } else if code & CODE_LEAF != 0 {
            match self.distance(frame, base, block, code) {
                0 => 7,
                distance => distance + 1,
            }
        } else {
            7
        }
    }

    /// The offset of the face entry of a block outside the chunk, or `None` for a block inside it. Only blocks next to
    /// the chunk at a height within the sweep are ever looked up.
    #[inline]
    fn face(&self, x: i32, y: i32, z: i32) -> Option<usize> {
        let (face, position) = if x < 0 {
            (FACE_WEST, z)
        } else if x > 15 {
            (FACE_EAST, z)
        } else if z < 0 {
            (FACE_NORTH, x)
        } else if z > 15 {
            (FACE_SOUTH, x)
        } else {
            return None;
        };
        let row = (y - self.bottom) as usize;
        Some(HEADER + ((face * self.rows + row) * 16 + position as usize) * FACE_ENTRY)
    }

    #[inline]
    fn base(&self, y: i32) -> usize {
        self.sections + ((y >> 4) - self.first_level) as usize * SECTION
    }

    fn code_at(&self, frame: &[u8], x: i32, y: i32, z: i32) -> u32 {
        self.code(frame, self.base(y), block_index(x, y, z), y)
    }

    #[inline]
    fn code(&self, frame: &[u8], base: usize, block: usize, y: i32) -> u32 {
        match read(frame, base + KIND) {
            KIND_INDEXED => {
                let section = ((y >> 4) - self.first_level) as usize;
                self.palettes[section][usize::from(frame[base + INDEXES + block])]
            }
            KIND_UNIFORM => read(frame, base + UNIFORM_CODE_OR_PALETTE_SIZE) as u32,
            _ => self.air,
        }
    }

    /// The leaf distance property of a block, as changed so far, or zero where it is not set.
    #[inline]
    fn distance(&self, frame: &[u8], base: usize, block: usize, code: u32) -> u8 {
        match frame[base + LEAF + block] {
            0 => ((code >> CODE_DISTANCE_SHIFT) & 15) as u8,
            changed => changed,
        }
    }

    #[inline]
    fn sky(&self, frame: &[u8], base: usize, block: usize, y: i32) -> u8 {
        let state = read(frame, base + STATE);
        if state & (STATE_PRESENT | STATE_SKY) == STATE_PRESENT | STATE_SKY {
            nibble(frame, base + SKY, block)
        } else {
            default_sky(y >> 4, self.highest)
        }
    }

    #[inline]
    fn block_light(&self, frame: &[u8], base: usize, block: usize) -> u8 {
        let state = read(frame, base + STATE);
        if state & (STATE_PRESENT | STATE_BLOCK) == STATE_PRESENT | STATE_BLOCK {
            nibble(frame, base + BLOCK, block)
        } else {
            0
        }
    }
}

/// The smallest area of a layer, in blocks, for the blocks that cannot change
/// to be looked for before visiting the others.
const MASKED_AREA: i32 = 96;

/// The neighbours other than the one above. The order does not matter: the result is their maximum.
const NEIGHBOURS_BELOW_LAST: [(i32, i32, i32); 5] =
    [(-1, 0, 0), (1, 0, 0), (0, 0, -1), (0, 0, 1), (0, -1, 0)];

/// The order does not matter: the result is their minimum.
const ALL_NEIGHBOURS: [(i32, i32, i32); 6] = [
    (0, 0, 1),
    (-1, 0, 0),
    (0, -1, 0),
    (1, 0, 0),
    (0, 1, 0),
    (0, 0, -1),
];

#[inline]
fn block_index(x: i32, y: i32, z: i32) -> usize {
    (((y & 15) << 8) | (z << 4) | x) as usize
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::light_pass::set_nibble;

    /// A literal model of the Java chunk and its neighbours, following
    /// `BlockPropertiesCalculator.processSecondPassCell` and the `MC118AnvilChunk`
    /// setters line by line.
    #[derive(Clone)]
    struct Model {
        first_level: i32,
        count: i32,
        min_height: i32,
        max_height: i32,
        highest: i32,
        air: u32,
        /// Per section: present, materials (None for uniform), uniform code, sky, block.
        present: Vec<bool>,
        materials: Vec<Option<Vec<u32>>>,
        uniform: Vec<u32>,
        sky: Vec<Option<Vec<u8>>>,
        block: Vec<Option<Vec<u8>>>,
        /// Leaf distance properties set by the sweep, per block of the whole chunk.
        distances: std::collections::HashMap<(i32, i32, i32), u8>,
        /// The values of the neighbouring blocks, by world position relative to the chunk.
        faces: std::collections::HashMap<(i32, i32, i32), (u8, u8, u8)>,
        clear_water: bool,
    }

    impl Model {
        fn section(&self, y: i32) -> usize {
            ((y >> 4) - self.first_level) as usize
        }

        fn code(&self, x: i32, y: i32, z: i32) -> u32 {
            let section = self.section(y);
            if !self.present[section] {
                return self.air;
            }
            match &self.materials[section] {
                Some(materials) => materials[block_index(x, y, z)],
                None => self.uniform[section],
            }
        }

        fn sky(&self, x: i32, y: i32, z: i32) -> u8 {
            let section = self.section(y);
            match (&self.sky[section], self.present[section]) {
                (Some(array), true) => nibble(array, 0, block_index(x, y, z)),
                _ => default_sky(y >> 4, self.highest),
            }
        }

        fn block(&self, x: i32, y: i32, z: i32) -> u8 {
            let section = self.section(y);
            match (&self.block[section], self.present[section]) {
                (Some(array), true) => nibble(array, 0, block_index(x, y, z)),
                _ => 0,
            }
        }

        fn set_sky(&mut self, x: i32, y: i32, z: i32, value: u8) {
            let level = y >> 4;
            let section = self.section(y);
            let default = default_sky(level, self.highest);
            if !self.present[section] {
                if value == default {
                    return;
                }
                self.present[section] = true;
                self.materials[section] = None;
                self.uniform[section] = self.air;
            }
            if self.sky[section].is_none() {
                if value == default {
                    return;
                }
                self.sky[section] = Some(vec![if level > self.highest { 0xff } else { 0 }; 2048]);
                if level > self.highest {
                    self.highest = level;
                }
            }
            set_nibble(
                self.sky[section].as_mut().unwrap(),
                0,
                block_index(x, y, z),
                value,
            );
        }

        fn set_block(&mut self, x: i32, y: i32, z: i32, value: u8) {
            let section = self.section(y);
            if !self.present[section] {
                if value == 0 {
                    return;
                }
                self.present[section] = true;
                self.materials[section] = None;
                self.uniform[section] = self.air;
            }
            if self.block[section].is_none() {
                if value == 0 {
                    return;
                }
                self.block[section] = Some(vec![0; 2048]);
            }
            set_nibble(
                self.block[section].as_mut().unwrap(),
                0,
                block_index(x, y, z),
                value,
            );
        }

        fn inside(x: i32, z: i32) -> bool {
            (0..16).contains(&x) && (0..16).contains(&z)
        }

        fn sky_level_at(&self, x: i32, y: i32, z: i32) -> u8 {
            if y < self.min_height {
                0
            } else if y >= self.max_height {
                15
            } else if Self::inside(x, z) {
                self.sky(x, y, z)
            } else {
                self.faces[&(x, y, z)].0
            }
        }

        fn block_level_at(&self, x: i32, y: i32, z: i32) -> u8 {
            if y < self.min_height || y >= self.max_height {
                0
            } else if Self::inside(x, z) {
                self.block(x, y, z)
            } else {
                self.faces[&(x, y, z)].1
            }
        }

        fn property(&self, x: i32, y: i32, z: i32) -> u8 {
            match self.distances.get(&(x, y, z)) {
                Some(&distance) => distance,
                None => ((self.code(x, y, z) >> CODE_DISTANCE_SHIFT) & 15) as u8,
            }
        }

        fn leaf_distance_to(&self, x: i32, y: i32, z: i32) -> u8 {
            if y < self.min_height || y >= self.max_height {
                return 7;
            }
            if !Self::inside(x, z) {
                return self.faces[&(x, y, z)].2;
            }
            let code = self.code(x, y, z);
            if code & CODE_SUSTAINS_LEAVES != 0 {
                1
            } else if code & CODE_LEAF != 0 && self.property(x, y, z) != 0 {
                self.property(x, y, z) + 1
            } else {
                7
            }
        }

        fn calculate_distance(&self, x: i32, y: i32, z: i32) -> u8 {
            let mut distance = self.leaf_distance_to(x, y, z + 1);
            if distance == 1 {
                return distance;
            }
            distance = distance.min(self.leaf_distance_to(x - 1, y, z));
            if distance == 1 {
                return distance;
            }
            distance = distance.min(self.leaf_distance_to(x, y - 1, z));
            if distance == 1 {
                return distance;
            }
            distance = distance.min(self.leaf_distance_to(x + 1, y, z));
            if distance == 1 {
                return distance;
            }
            distance = distance.min(self.leaf_distance_to(x, y + 1, z));
            if distance == 1 {
                return distance;
            }
            distance.min(self.leaf_distance_to(x, y, z - 1))
        }

        fn calculate(&self, x: i32, y: i32, z: i32, opacity: i32, sky: bool, code: u32) -> u8 {
            let get = |x: i32, y: i32, z: i32| {
                if sky {
                    self.sky_level_at(x, y, z)
                } else {
                    self.block_level_at(x, y, z)
                }
            };
            let above = get(x, y + 1, z);
            if sky
                && above == 15
                && self.clear_water
                && code & CODE_WATER != 0
                && (y >= self.max_height - 1 || self.code(x, y + 1, z) & CODE_EMPTY != 0)
            {
                return 15;
            }
            let mut highest = above;
            for (dx, dy, dz) in [(-1, 0, 0), (1, 0, 0), (0, 0, -1), (0, 0, 1), (0, -1, 0)] {
                if highest < 15 {
                    highest = highest.max(get(x + dx, y + dy, z + dz));
                }
            }
            (i32::from(highest) - opacity.max(1)).max(0) as u8
        }

        /// Returns whether the block changed, and its new leaf distance if that changed.
        fn process(&mut self, x: i32, y: i32, z: i32, flags: i32) -> (bool, Option<u8>) {
            let mut changed = false;
            let mut leaf = None;
            let code = self.code(x, y, z);
            if flags & FLAG_LEAF_DISTANCE != 0 && code & CODE_LEAF != 0 {
                let current = match self.property(x, y, z) {
                    0 => 8,
                    distance => distance,
                };
                let distance = current.min(self.calculate_distance(x, y, z));
                if distance != current {
                    self.distances.insert((x, y, z), distance);
                    leaf = Some(distance);
                    changed = true;
                }
            }
            let opaque = code & CODE_OPAQUE != 0;
            let opacity = if flags & 3 != 0 && !opaque {
                ((code >> CODE_OPACITY_SHIFT) & 0xff) as i32
            } else {
                0
            };
            if flags & FLAG_SKY_LIGHT != 0 {
                let current = self.sky(x, y, z);
                let new = if opaque {
                    0
                } else if current < 15 {
                    self.calculate(x, y, z, opacity, true, code)
                } else {
                    15
                };
                if new != current {
                    self.set_sky(x, y, z, new);
                    changed = true;
                }
            }
            if flags & FLAG_BLOCK_LIGHT != 0 {
                let current = self.block(x, y, z);
                let new = if opaque {
                    if (code >> CODE_BLOCK_LIGHT_SHIFT) & 15 > 0 {
                        current
                    } else {
                        0
                    }
                } else {
                    current.max(self.calculate(x, y, z, opacity, false, code))
                };
                if new != current {
                    self.set_block(x, y, z, new);
                    changed = true;
                }
            }
            (changed, leaf)
        }
    }

    /// A small deterministic generator, so that the tests need no dependencies.
    struct Lcg(u64);

    impl Lcg {
        fn next(&mut self, bound: u32) -> u32 {
            self.0 = self
                .0
                .wrapping_mul(6364136223846793005)
                .wrapping_add(1442695040888963407);
            ((self.0 >> 33) % u64::from(bound)) as u32
        }
    }

    fn random_model(seed: u64) -> (Model, i32, i32, (i32, i32, i32, i32), i32) {
        let mut random = Lcg(seed);
        let codes = [
            0u32,                                                                      // air
            CODE_EMPTY,                                                                // air, empty
            CODE_OPAQUE | (15 << CODE_OPACITY_SHIFT),                                  // stone
            CODE_OPAQUE | CODE_SUSTAINS_LEAVES | (15 << CODE_OPACITY_SHIFT),           // log
            CODE_LEAF | (1 << CODE_OPACITY_SHIFT), // leaves, no distance
            CODE_LEAF | (1 << CODE_OPACITY_SHIFT) | (7 << CODE_DISTANCE_SHIFT), // leaves, distance 7
            CODE_LEAF | (1 << CODE_OPACITY_SHIFT) | (3 << CODE_DISTANCE_SHIFT), // leaves, distance 3
            CODE_WATER | (1 << CODE_OPACITY_SHIFT),                             // water
            CODE_WATER | (3 << CODE_OPACITY_SHIFT),                             // water, opacity 3
            14 << CODE_BLOCK_LIGHT_SHIFT,                                       // torch
            CODE_OPAQUE | (15 << CODE_OPACITY_SHIFT) | (15 << CODE_BLOCK_LIGHT_SHIFT), // glowstone
            2 << CODE_OPACITY_SHIFT,                                            // glass like
        ];
        let first_level = -1 - random.next(2) as i32;
        let count = 3 + random.next(3) as i32;
        let min_height = first_level * 16 + if random.next(2) == 0 { 0 } else { 16 };
        let max_height = (first_level + count) * 16 + 16 * random.next(2) as i32;
        let mut model = Model {
            first_level,
            count,
            min_height,
            max_height,
            highest: first_level + random.next(count as u32 + 1) as i32 - 1,
            air: 0,
            present: vec![false; count as usize],
            materials: vec![None; count as usize],
            uniform: vec![0; count as usize],
            sky: vec![None; count as usize],
            block: vec![None; count as usize],
            distances: Default::default(),
            faces: Default::default(),
            clear_water: random.next(2) == 0,
        };
        for section in 0..count as usize {
            match random.next(4) {
                0 => {}
                1 => {
                    model.present[section] = true;
                    model.uniform[section] = codes[random.next(codes.len() as u32) as usize];
                }
                _ => {
                    model.present[section] = true;
                    let palette: Vec<u32> = (0..1 + random.next(6))
                        .map(|_| codes[random.next(codes.len() as u32) as usize])
                        .collect();
                    model.materials[section] = Some(
                        (0..4096)
                            .map(|_| palette[random.next(palette.len() as u32) as usize])
                            .collect(),
                    );
                }
            }
            if model.present[section] && random.next(2) == 0 {
                model.sky[section] = Some((0..2048).map(|_| random.next(256) as u8).collect());
            }
            if model.present[section] && random.next(2) == 0 {
                model.block[section] = Some((0..2048).map(|_| random.next(256) as u8).collect());
            }
        }
        // The sweep, inside the sections but leaving room for the rows above and below
        let lowest = (first_level * 16).max(min_height);
        let highest = ((first_level + count) * 16).min(max_height) - 1;
        let bottom = lowest + random.next(8) as i32;
        // The row above the sweep must be in the frame, unless it is above the world
        let top = if max_height <= (first_level + count) * 16 {
            highest - random.next(8) as i32
        } else {
            highest - 1 - random.next(8) as i32
        };
        let area = (
            random.next(3) as i32,
            16 - random.next(3) as i32,
            random.next(3) as i32,
            16 - random.next(3) as i32,
        );
        for y in bottom..=top {
            for i in 0..16 {
                for (x, z) in [(-1, i), (16, i), (i, -1), (i, 16)] {
                    model.faces.insert(
                        (x, y, z),
                        (
                            random.next(16) as u8,
                            random.next(16) as u8,
                            1 + random.next(7) as u8,
                        ),
                    );
                }
            }
        }
        let flags = random.next(8) as i32
            | if model.clear_water {
                FLAG_CLEAR_WATER
            } else {
                0
            };
        (model, bottom, top, area, flags)
    }

    fn build_frame(
        model: &Model,
        bottom: i32,
        top: i32,
        area: (i32, i32, i32, i32),
        flags: i32,
    ) -> Vec<u8> {
        let rows = (top - bottom + 1) as usize;
        let mut frame = vec![0u8; frame_length(rows, model.count as usize)];
        write(&mut frame, 0, MAGIC);
        write(&mut frame, SECTION_COUNT, model.count);
        write(&mut frame, FIRST_LEVEL, model.first_level);
        write(&mut frame, MIN_HEIGHT, model.min_height);
        write(&mut frame, MAX_HEIGHT, model.max_height);
        write(&mut frame, SCAN_BOTTOM, bottom);
        write(&mut frame, SCAN_TOP, top);
        write(&mut frame, HIGHEST_SKY_SECTION, model.highest);
        write(&mut frame, FLAGS, flags);
        write(&mut frame, AIR_CODE, model.air as i32);
        write(&mut frame, MIN_X, area.0);
        write(&mut frame, MAX_X, area.1);
        write(&mut frame, MIN_Z, area.2);
        write(&mut frame, MAX_Z, area.3);
        for y in bottom..=top {
            let row = (y - bottom) as usize;
            for i in 0..16 {
                for (face, x, z) in [
                    (FACE_WEST, -1, i),
                    (FACE_EAST, 16, i),
                    (FACE_NORTH, i, -1),
                    (FACE_SOUTH, i, 16),
                ] {
                    let entry = HEADER + ((face * rows + row) * 16 + i as usize) * FACE_ENTRY;
                    let (sky, block, leaf) = model.faces[&(x, y, z)];
                    frame[entry..entry + 3].copy_from_slice(&[sky, block, leaf]);
                }
            }
        }
        let sections = sections_offset(rows);
        for section in 0..model.count as usize {
            let base = sections + section * SECTION;
            if !model.present[section] {
                continue;
            }
            let mut state = STATE_PRESENT;
            match &model.materials[section] {
                None => {
                    write(&mut frame, base + KIND, KIND_UNIFORM);
                    write(
                        &mut frame,
                        base + UNIFORM_CODE_OR_PALETTE_SIZE,
                        model.uniform[section] as i32,
                    );
                }
                Some(materials) => {
                    let mut palette: Vec<u32> = Vec::new();
                    for (block, &code) in materials.iter().enumerate() {
                        let index = match palette.iter().position(|&known| known == code) {
                            Some(index) => index,
                            None => {
                                palette.push(code);
                                palette.len() - 1
                            }
                        };
                        frame[base + INDEXES + block] = index as u8;
                    }
                    write(&mut frame, base + KIND, KIND_INDEXED);
                    write(
                        &mut frame,
                        base + UNIFORM_CODE_OR_PALETTE_SIZE,
                        palette.len() as i32,
                    );
                    for (index, &code) in palette.iter().enumerate() {
                        write(&mut frame, base + PALETTE + index * 4, code as i32);
                    }
                }
            }
            if let Some(sky) = &model.sky[section] {
                frame[base + SKY..base + SKY + 2048].copy_from_slice(sky);
                state |= STATE_SKY;
            }
            if let Some(block) = &model.block[section] {
                frame[base + BLOCK..base + BLOCK + 2048].copy_from_slice(block);
                state |= STATE_BLOCK;
            }
            write(&mut frame, base + STATE, state);
        }
        frame
    }

    #[test]
    fn sweep_matches_the_java_model() {
        for seed in 0..300 {
            let (model, bottom, top, area, flags) = random_model(seed);
            assert_sweep_matches(seed, model, bottom, top, area, flags);
        }
    }

    #[test]
    fn dark_chunks_match_the_java_model() {
        // Without any block light the sweep skips the block light of every section
        for seed in 0..300 {
            let (mut model, bottom, top, area, flags) = random_model(seed);
            for block in model.block.iter_mut().flatten() {
                block.fill(0);
            }
            for (_, block, _) in model.faces.values_mut() {
                *block = 0;
            }
            assert_sweep_matches(seed, model, bottom, top, area, flags | FLAG_BLOCK_LIGHT);
        }
    }

    #[test]
    fn chunks_dark_below_ground_match_the_java_model() {
        // No sky light in the lower sections, so that the sweep skips their sky light
        for seed in 0..300 {
            let (mut model, bottom, top, area, flags) = random_model(seed);
            let dark = 1 + (seed as usize) % (model.sky.len() - 1);
            model.highest = model.highest.max(model.first_level + dark as i32);
            for section in 0..dark {
                if let Some(sky) = &mut model.sky[section] {
                    sky.fill(0);
                }
            }
            let dark_top = ((model.first_level + dark as i32) << 4) - 1;
            for ((_, y, _), (sky, _, _)) in model.faces.iter_mut() {
                if *y <= dark_top {
                    *sky = 0;
                }
            }
            assert_sweep_matches(seed, model, bottom, top, area, flags | FLAG_SKY_LIGHT);
        }
    }

    #[test]
    fn partly_lit_chunks_match_the_java_model() {
        // Light in one section only, so that the sections far from it are skipped and
        // the ones next to it, or reached by it during the sweep, are not
        for seed in 0..300 {
            let (mut model, bottom, top, area, flags) = random_model(seed);
            let lit = (seed as usize) % model.block.len();
            for (section, block) in model.block.iter_mut().enumerate() {
                if section != lit {
                    if let Some(block) = block {
                        block.fill(0);
                    }
                }
            }
            let lit_rows = (model.first_level + lit as i32) << 4
                ..=((model.first_level + lit as i32) << 4) | 15;
            for ((_, y, _), (_, block, _)) in model.faces.iter_mut() {
                if !lit_rows.contains(y) {
                    *block = 0;
                }
            }
            assert_sweep_matches(seed, model, bottom, top, area, flags | FLAG_BLOCK_LIGHT);
        }
    }

    fn assert_sweep_matches(
        seed: u64,
        mut model: Model,
        bottom: i32,
        top: i32,
        area: (i32, i32, i32, i32),
        flags: i32,
    ) {
        let mut frame = build_frame(&model, bottom, top, area, flags);
        sweep(&mut frame).unwrap();

        let rows = (top - bottom + 1) as usize;
        let sections = sections_offset(rows);
        let mut changed = 0;
        let mut leaves = 0;
        for y in (bottom..=top).rev() {
            for z in area.2..area.3 {
                for x in area.0..area.1 {
                    let (expected_change, expected_leaf) = model.process(x, y, z, flags);
                    let base = sections + model.section(y) * SECTION;
                    let block = block_index(x, y, z);
                    let reported = frame[base + CHANGED + block / 8] & (1 << (block % 8)) != 0;
                    assert_eq!(
                        expected_change, reported,
                        "seed {seed} change at {x},{y},{z}"
                    );
                    let leaf = frame[base + LEAF + block];
                    assert_eq!(
                        expected_leaf.unwrap_or(0),
                        leaf,
                        "seed {seed} leaf at {x},{y},{z}"
                    );
                    changed += i32::from(expected_change);
                    leaves += i32::from(expected_leaf.is_some());
                }
            }
        }
        assert_eq!(changed, read(&frame, OUT_CHANGED), "seed {seed}");
        assert_eq!(leaves, read(&frame, OUT_LEAVES), "seed {seed}");
        assert_eq!(
            model.highest,
            read(&frame, HIGHEST_SKY_SECTION),
            "seed {seed}"
        );
        for section in 0..model.count as usize {
            let base = sections + section * SECTION;
            let state = read(&frame, base + STATE);
            assert_eq!(
                model.present[section],
                state & STATE_PRESENT != 0,
                "seed {seed} section {section}"
            );
            assert_eq!(
                model.sky[section].is_some(),
                state & STATE_SKY != 0,
                "seed {seed} sky {section}"
            );
            assert_eq!(
                model.block[section].is_some(),
                state & STATE_BLOCK != 0,
                "seed {seed} block {section}"
            );
            if let Some(sky) = &model.sky[section] {
                assert_eq!(
                    &sky[..],
                    &frame[base + SKY..base + SKY + 2048],
                    "seed {seed} sky {section}"
                );
            }
            if let Some(block) = &model.block[section] {
                assert_eq!(
                    &block[..],
                    &frame[base + BLOCK..base + BLOCK + 2048],
                    "seed {seed} block {section}"
                );
            }
        }
    }

    #[test]
    fn rejects_frames_that_do_not_cover_the_sweep() {
        let (model, bottom, top, area, flags) = random_model(7);
        let mut frame = build_frame(&model, bottom, top, area, flags);
        write(&mut frame, MIN_X, 5);
        write(&mut frame, MAX_X, 5);
        assert_eq!(Err(LightSweepError::InvalidFrame), sweep(&mut frame));
        let mut frame = build_frame(&model, bottom, top, area, flags);
        write(&mut frame, FIRST_LEVEL, (bottom >> 4) + 1);
        assert_eq!(Err(LightSweepError::InvalidFrame), sweep(&mut frame));
        let mut frame = build_frame(&model, bottom, top, area, flags);
        frame.truncate(frame.len() - 1);
        assert_eq!(Err(LightSweepError::InvalidFrame), sweep(&mut frame));
    }
}

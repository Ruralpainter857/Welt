//! The first pass of the export light calculation for one chunk of the 1.18+
//! format, whose sections and light arrays only come into existence when a
//! value that differs from their default is written to them.
//!
//! Java describes the chunk in a frame: for every section either nothing, a
//! single material, or one byte per block indexing a table of material codes,
//! plus whichever light arrays exist. The pass reproduces
//! `BlockPropertiesCalculator.firstPass` in its original block order: top to
//! bottom, then x, then z. That includes the sections and arrays a light write
//! creates, and the way a new sky light array above the highest one so far
//! changes the default of the sections below it. The frame reports what was
//! created, so that Java can create exactly the same objects.

/// `"WLP1"`, little endian.
pub const MAGIC: i32 = 0x3150_4C57;
pub const HEADER: usize = 64;
pub const SECTION: usize = 8720;
pub const MAX_SECTIONS: usize = 64;

// Header fields
const SECTION_COUNT: usize = 4;
const FIRST_LEVEL: usize = 8;
const MIN_HEIGHT: usize = 12;
const MAX_HEIGHT: usize = 16;
const SCAN_TOP: usize = 20;
/// In: the chunk's highest section with sky light; out: its new value.
const HIGHEST_SKY_SECTION: usize = 24;
const FLAGS: usize = 28;
const AIR_CODE: usize = 32;
const OUT_LOW: usize = 36;
const OUT_HIGH: usize = 40;

pub const FLAG_SKY_LIGHT: i32 = 1;
pub const FLAG_BLOCK_LIGHT: i32 = 2;
pub const FLAG_LEAF_DISTANCE: i32 = 4;

// Section fields
const KIND: usize = 0;
const UNIFORM_CODE_OR_PALETTE_SIZE: usize = 4;
const STATE: usize = 8;
const PALETTE: usize = 16;
const INDEXES: usize = 528;
const SKY: usize = 4624;
const BLOCK: usize = 6672;

pub const KIND_ABSENT: i32 = 0;
pub const KIND_UNIFORM: i32 = 1;
pub const KIND_INDEXED: i32 = 2;

pub const STATE_PRESENT: i32 = 1;
pub const STATE_SKY: i32 = 2;
pub const STATE_BLOCK: i32 = 4;
pub const STATE_CREATED: i32 = 8;
pub const STATE_SKY_ALLOCATED: i32 = 16;
pub const STATE_BLOCK_ALLOCATED: i32 = 32;

// Material codes
pub const CODE_OPAQUE: u16 = 1;
pub const CODE_LEAF: u16 = 2;
pub const CODE_BLOCK_LIGHT_SHIFT: u16 = 2;
pub const CODE_OPACITY_SHIFT: u16 = 8;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum LightPassError {
    InvalidFrame,
    InvalidSection,
}

pub fn first_light_pass(frame: &mut [u8]) -> Result<(), LightPassError> {
    if frame.len() < HEADER || read(frame, 0) != MAGIC {
        return Err(LightPassError::InvalidFrame);
    }
    let count = read(frame, SECTION_COUNT);
    let first_level = read(frame, FIRST_LEVEL);
    let min_height = read(frame, MIN_HEIGHT);
    let max_height = read(frame, MAX_HEIGHT);
    let scan_top = read(frame, SCAN_TOP);
    let flags = read(frame, FLAGS);
    let air = read(frame, AIR_CODE) as u16;
    if !(1..=MAX_SECTIONS as i32).contains(&count)
        || frame.len() < HEADER + count as usize * SECTION
        || min_height >= max_height
        || scan_top >= max_height
        || (min_height >> 4) < first_level
        || (scan_top >= min_height && (scan_top >> 4) >= first_level + count)
    {
        return Err(LightPassError::InvalidFrame);
    }
    for section in 0..count as usize {
        let base = HEADER + section * SECTION;
        match read(frame, base + KIND) {
            KIND_ABSENT | KIND_UNIFORM => {}
            KIND_INDEXED => {
                let size = read(frame, base + UNIFORM_CODE_OR_PALETTE_SIZE);
                if !(1..=256).contains(&size)
                    || frame[base + INDEXES..base + INDEXES + 4096]
                        .iter()
                        .any(|&index| i32::from(index) >= size)
                {
                    return Err(LightPassError::InvalidSection);
                }
            }
            _ => return Err(LightPassError::InvalidSection),
        }
    }

    let mut pass = Pass {
        highest: read(frame, HIGHEST_SKY_SECTION),
        low: max_height - 1,
        high: min_height,
        daylight: [true; 256],
    };
    if scan_top >= min_height {
        match (
            flags & FLAG_SKY_LIGHT != 0,
            flags & FLAG_BLOCK_LIGHT != 0,
            flags & FLAG_LEAF_DISTANCE != 0,
        ) {
            (true, true, true) => {
                pass.run::<true, true, true>(frame, first_level, min_height, scan_top, air)
            }
            (true, true, false) => {
                pass.run::<true, true, false>(frame, first_level, min_height, scan_top, air)
            }
            (true, false, true) => {
                pass.run::<true, false, true>(frame, first_level, min_height, scan_top, air)
            }
            (true, false, false) => {
                pass.run::<true, false, false>(frame, first_level, min_height, scan_top, air)
            }
            (false, true, true) => {
                pass.run::<false, true, true>(frame, first_level, min_height, scan_top, air)
            }
            (false, true, false) => {
                pass.run::<false, true, false>(frame, first_level, min_height, scan_top, air)
            }
            (false, false, true) => {
                pass.run::<false, false, true>(frame, first_level, min_height, scan_top, air)
            }
            (false, false, false) => {
                pass.run::<false, false, false>(frame, first_level, min_height, scan_top, air)
            }
        }
    }
    let Pass {
        highest, low, high, ..
    } = pass;
    write(frame, HIGHEST_SKY_SECTION, highest);
    write(frame, OUT_LOW, low);
    write(frame, OUT_HIGH, high);
    Ok(())
}

/// The running state of one pass.
struct Pass {
    highest: i32,
    low: i32,
    high: i32,
    /// Whether daylight still reaches down each column, indexed by x * 16 + z.
    daylight: [bool; 256],
}

impl Pass {
    /// Scan the sections from the top down. Within one layer the order of the blocks does not matter: the first write
    /// to a section creates its array filled with the very default the earlier blocks read, and only the sections
    /// below see a different default afterwards. So each layer is scanned in storage order.
    fn run<const SKY_LIGHT: bool, const BLOCK_LIGHT: bool, const LEAF_DISTANCE: bool>(
        &mut self,
        frame: &mut [u8],
        first_level: i32,
        min_height: i32,
        scan_top: i32,
        air: u16,
    ) {
        let mut codes = [0u16; 256];
        // Whether each code of the palette is that of an opaque block that is no leaf and gives off no light
        let mut inert = [false; 256];
        for level in ((min_height >> 4)..=(scan_top >> 4)).rev() {
            let base = HEADER + (level - first_level) as usize * SECTION;
            let (head, lights) = frame[base..base + SECTION].split_at_mut(SKY);
            let (sky, block_array) = lights.split_at_mut(BLOCK - SKY);
            let kind = read(head, KIND);
            let uniform = match kind {
                KIND_UNIFORM => read(head, UNIFORM_CODE_OR_PALETTE_SIZE) as u16,
                KIND_INDEXED => {
                    let size = read(head, UNIFORM_CODE_OR_PALETTE_SIZE) as usize;
                    for (index, code) in codes.iter_mut().enumerate().take(size) {
                        *code = u16::from_le_bytes([
                            head[PALETTE + index * 2],
                            head[PALETTE + index * 2 + 1],
                        ]);
                        inert[index] = is_inert(*code);
                    }
                    0
                }
                _ => air,
            };
            let indexes = &head[INDEXES..INDEXES + 4096];
            let mut state = read(head, STATE);
            let bottom = (level << 4).max(min_height) & 15;
            let top = ((level << 4) + 15).min(scan_top) & 15;
            for local in (bottom..=top).rev() {
                let y = (level << 4) | local;
                let layer = (local as usize) << 8;
                // A layer of opaque blocks without light, which are no leaves and give off no light, only ends the
                // daylight of every column: none of its blocks changes
                let layer_inert = if kind == KIND_INDEXED {
                    indexes[layer..layer + 256]
                        .iter()
                        .all(|&index| inert[usize::from(index)])
                } else {
                    is_inert(uniform)
                };
                if layer_inert
                    && (!SKY_LIGHT
                        || if state & (STATE_PRESENT | STATE_SKY) == STATE_PRESENT | STATE_SKY {
                            dark(&sky[layer / 2..layer / 2 + 128])
                        } else {
                            default_sky(level, self.highest) == 0
                        })
                    && (!BLOCK_LIGHT
                        || state & (STATE_PRESENT | STATE_BLOCK) != STATE_PRESENT | STATE_BLOCK
                        || dark(&block_array[layer / 2..layer / 2 + 128]))
                {
                    if SKY_LIGHT {
                        self.high = self.high.max(y);
                        self.daylight = [false; 256];
                    }
                    continue;
                }
                for offset in 0..256 {
                    let block = layer | offset;
                    let column = ((offset & 15) << 4) | (offset >> 4);
                    let code = if kind == KIND_INDEXED {
                        codes[usize::from(indexes[block])]
                    } else {
                        uniform
                    };
                    if LEAF_DISTANCE && code & CODE_LEAF != 0 {
                        self.low = self.low.min(y);
                        self.high = self.high.max(y);
                    }
                    if SKY_LIGHT {
                        let current =
                            if state & (STATE_PRESENT | STATE_SKY) == STATE_PRESENT | STATE_SKY {
                                nibble(sky, 0, block)
                            } else {
                                default_sky(level, self.highest)
                            };
                        let new = if code & CODE_OPAQUE != 0 {
                            self.high = self.high.max(y);
                            self.daylight[column] = false;
                            0
                        } else {
                            self.low = self.low.min(y);
                            let opacity = code >> CODE_OPACITY_SHIFT;
                            if opacity == 0 && self.daylight[column] {
                                15
                            } else {
                                if opacity > 0 {
                                    self.high = self.high.max(y);
                                }
                                self.daylight[column] = false;
                                0
                            }
                        };
                        if new != current {
                            set_sky(&mut state, sky, level, &mut self.highest, block, new);
                        }
                    }
                    if BLOCK_LIGHT {
                        let current = if state & (STATE_PRESENT | STATE_BLOCK)
                            == STATE_PRESENT | STATE_BLOCK
                        {
                            nibble(block_array, 0, block)
                        } else {
                            0
                        };
                        let emitted = ((code >> CODE_BLOCK_LIGHT_SHIFT) & 15) as u8;
                        if emitted > 0 {
                            self.high = self.high.max(y);
                            self.low = self.low.min(y);
                        }
                        if emitted != current {
                            set_block(&mut state, block_array, block, emitted);
                        }
                    }
                }
            }
            write(head, STATE, state);
        }
    }
}

/// Whether a block of this code is opaque, no leaf and gives off no light.
#[inline]
fn is_inert(code: u16) -> bool {
    code & (CODE_OPAQUE | CODE_LEAF | (15 << CODE_BLOCK_LIGHT_SHIFT)) == CODE_OPAQUE
}

/// Whether all the light values of some packed nibbles are zero.
#[inline]
fn dark(nibbles: &[u8]) -> bool {
    nibbles.iter().all(|&packed| packed == 0)
}

/// The value a sky light read sees where no array exists.
#[inline]
pub(crate) fn default_sky(level: i32, highest: i32) -> u8 {
    if level > highest {
        15
    } else {
        0
    }
}

/// A sky light write, creating the section and its array like `MC118AnvilChunk.setSkyLightLevel`.
pub(crate) fn set_sky(
    state: &mut i32,
    sky: &mut [u8],
    level: i32,
    highest: &mut i32,
    block: usize,
    value: u8,
) {
    if *state & STATE_PRESENT == 0 {
        if value == default_sky(level, *highest) {
            return;
        }
        *state |= STATE_PRESENT | STATE_CREATED;
    }
    if *state & STATE_SKY == 0 {
        if value == default_sky(level, *highest) {
            return;
        }
        // An array above the highest one so far starts out all lit, and becomes the new highest
        sky.fill(if level > *highest { 0xff } else { 0 });
        if level > *highest {
            *highest = level;
        }
        *state |= STATE_SKY | STATE_SKY_ALLOCATED;
    }
    set_nibble(sky, 0, block, value);
}

/// A block light write, creating the section and its array like `MC118AnvilChunk.setBlockLightLevel`.
pub(crate) fn set_block(state: &mut i32, block_array: &mut [u8], block: usize, value: u8) {
    if *state & STATE_PRESENT == 0 {
        if value == 0 {
            return;
        }
        *state |= STATE_PRESENT | STATE_CREATED;
    }
    if *state & STATE_BLOCK == 0 {
        if value == 0 {
            return;
        }
        block_array.fill(0);
        *state |= STATE_BLOCK | STATE_BLOCK_ALLOCATED;
    }
    set_nibble(block_array, 0, block, value);
}

#[inline]
pub(crate) fn nibble(frame: &[u8], array: usize, block: usize) -> u8 {
    let packed = frame[array + block / 2];
    if block & 1 == 0 {
        packed & 0x0f
    } else {
        packed >> 4
    }
}

#[inline]
pub(crate) fn set_nibble(frame: &mut [u8], array: usize, block: usize, value: u8) {
    let packed = &mut frame[array + block / 2];
    if block & 1 == 0 {
        *packed = (*packed & 0xf0) | (value & 0x0f);
    } else {
        *packed = (*packed & 0x0f) | ((value & 0x0f) << 4);
    }
}

#[inline]
pub(crate) fn read(frame: &[u8], offset: usize) -> i32 {
    i32::from_le_bytes([
        frame[offset],
        frame[offset + 1],
        frame[offset + 2],
        frame[offset + 3],
    ])
}

#[inline]
pub(crate) fn write(frame: &mut [u8], offset: usize, value: i32) {
    frame[offset..offset + 4].copy_from_slice(&value.to_le_bytes());
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A literal model of the Java chunk: sections and light arrays are created
    /// by the setters exactly as `MC118AnvilChunk` does.
    #[derive(Clone, Default)]
    struct ModelSection {
        present: bool,
        materials: Option<Vec<u16>>,
        uniform: u16,
        sky: Option<Vec<u8>>,
        block: Option<Vec<u8>>,
    }

    struct Model {
        sections: Vec<ModelSection>,
        first_level: i32,
        highest: i32,
        air: u16,
    }

    impl Model {
        fn material(&self, x: usize, y: i32, z: usize) -> u16 {
            let section = &self.sections[((y >> 4) - self.first_level) as usize];
            if !section.present {
                return self.air;
            }
            match &section.materials {
                Some(materials) => materials[x | (z << 4) | (((y & 15) as usize) << 8)],
                None => section.uniform,
            }
        }

        fn sky(&self, x: usize, y: i32, z: usize) -> u8 {
            let level = y >> 4;
            let section = &self.sections[(level - self.first_level) as usize];
            match (&section.sky, section.present) {
                (Some(array), true) => nibble(array, 0, x | (z << 4) | (((y & 15) as usize) << 8)),
                _ => default_sky(level, self.highest),
            }
        }

        fn set_sky(&mut self, x: usize, y: i32, z: usize, value: u8) {
            let level = y >> 4;
            let default = default_sky(level, self.highest);
            let highest = self.highest;
            let section = &mut self.sections[(level - self.first_level) as usize];
            if !section.present {
                if value == default {
                    return;
                }
                section.present = true;
                section.uniform = self.air;
            }
            if section.sky.is_none() {
                if value == default {
                    return;
                }
                section.sky = Some(vec![if level > highest { 0xff } else { 0 }; 2048]);
                if level > highest {
                    self.highest = level;
                }
            }
            set_nibble(
                section.sky.as_mut().unwrap(),
                0,
                x | (z << 4) | (((y & 15) as usize) << 8),
                value,
            );
        }

        fn block(&self, x: usize, y: i32, z: usize) -> u8 {
            let section = &self.sections[((y >> 4) - self.first_level) as usize];
            match (&section.block, section.present) {
                (Some(array), true) => nibble(array, 0, x | (z << 4) | (((y & 15) as usize) << 8)),
                _ => 0,
            }
        }

        fn set_block(&mut self, x: usize, y: i32, z: usize, value: u8) {
            let air = self.air;
            let section = &mut self.sections[((y >> 4) - self.first_level) as usize];
            if !section.present {
                if value == 0 {
                    return;
                }
                section.present = true;
                section.uniform = air;
            }
            if section.block.is_none() {
                if value == 0 {
                    return;
                }
                section.block = Some(vec![0; 2048]);
            }
            set_nibble(
                section.block.as_mut().unwrap(),
                0,
                x | (z << 4) | (((y & 15) as usize) << 8),
                value,
            );
        }

        /// The Java first pass, statement by statement.
        #[allow(clippy::needless_range_loop)] // Mirrors the Java loops
        fn first_pass(
            &mut self,
            min_height: i32,
            max_height: i32,
            scan_top: i32,
            flags: i32,
        ) -> (i32, i32) {
            let mut daylight = [[true; 16]; 16];
            let mut low = max_height - 1;
            let mut high = min_height;
            for y in (min_height..=scan_top).rev() {
                for x in 0..16 {
                    for z in 0..16 {
                        let code = self.material(x, y, z);
                        if flags & FLAG_LEAF_DISTANCE != 0 && code & CODE_LEAF != 0 {
                            if y < low {
                                low = y;
                            }
                            if y > high {
                                high = y;
                            }
                        }
                        if flags & FLAG_SKY_LIGHT != 0 {
                            let current = self.sky(x, y, z);
                            let new;
                            if code & CODE_OPAQUE == 0 {
                                if y < low {
                                    low = y;
                                }
                                let opacity = code >> CODE_OPACITY_SHIFT;
                                if opacity == 0 && daylight[x][z] {
                                    new = 15;
                                } else {
                                    if opacity > 0 && y > high {
                                        high = y;
                                    }
                                    new = 0;
                                    daylight[x][z] = false;
                                }
                            } else {
                                if y > high {
                                    high = y;
                                }
                                new = 0;
                                daylight[x][z] = false;
                            }
                            if new != current {
                                self.set_sky(x, y, z, new);
                            }
                        }
                        if flags & FLAG_BLOCK_LIGHT != 0 {
                            let current = self.block(x, y, z);
                            let emitted = ((code >> CODE_BLOCK_LIGHT_SHIFT) & 15) as u8;
                            let new = if emitted > 0 {
                                if y > high {
                                    high = y;
                                }
                                if y < low {
                                    low = y;
                                }
                                emitted
                            } else {
                                0
                            };
                            if new != current {
                                self.set_block(x, y, z, new);
                            }
                        }
                    }
                }
            }
            (low, high)
        }
    }

    struct Rng(u64);

    impl Rng {
        fn next(&mut self) -> u32 {
            self.0 = self
                .0
                .wrapping_mul(6_364_136_223_846_793_005)
                .wrapping_add(1_442_695_040_888_963_407);
            (self.0 >> 33) as u32
        }

        fn below(&mut self, bound: u32) -> u32 {
            self.next() % bound
        }
    }

    const AIR: u16 = 0;
    const STONE: u16 = CODE_OPAQUE;
    const WATER: u16 = 2 << CODE_OPACITY_SHIFT;
    const GLASS: u16 = 0;
    const LEAVES: u16 = CODE_LEAF | (1 << CODE_OPACITY_SHIFT);
    const TORCH: u16 = 14 << CODE_BLOCK_LIGHT_SHIFT;
    const GLOWSTONE: u16 = CODE_OPAQUE | (15 << CODE_BLOCK_LIGHT_SHIFT);

    fn random_model(rng: &mut Rng, count: usize, first_level: i32) -> Model {
        let codes = [AIR, STONE, WATER, GLASS, LEAVES, TORCH, GLOWSTONE];
        let mut sections = Vec::new();
        let terrain = rng.below((count * 16) as u32) as i32;
        for section in 0..count {
            let mut model = ModelSection::default();
            match rng.below(5) {
                0 => {}
                1 => {
                    model.present = true;
                    model.uniform = codes[rng.below(codes.len() as u32) as usize];
                }
                _ => {
                    model.present = true;
                    let mut materials = vec![AIR; 4096];
                    for (block, material) in materials.iter_mut().enumerate() {
                        let y = (section * 16 + (block >> 8)) as i32;
                        *material = if y < terrain {
                            if rng.below(40) == 0 {
                                codes[rng.below(codes.len() as u32) as usize]
                            } else {
                                STONE
                            }
                        } else if rng.below(30) == 0 {
                            codes[rng.below(codes.len() as u32) as usize]
                        } else {
                            AIR
                        };
                    }
                    model.materials = Some(materials);
                }
            }
            if model.present && rng.below(3) == 0 {
                model.sky = Some((0..2048).map(|_| rng.next() as u8).collect());
            }
            if model.present && rng.below(3) == 0 {
                model.block = Some((0..2048).map(|_| rng.next() as u8).collect());
            }
            sections.push(model);
        }
        Model {
            sections,
            first_level,
            highest: i32::MIN,
            air: AIR,
        }
    }

    fn frame_of(
        model: &Model,
        min_height: i32,
        max_height: i32,
        scan_top: i32,
        flags: i32,
    ) -> Vec<u8> {
        let mut frame = vec![0u8; HEADER + model.sections.len() * SECTION];
        write(&mut frame, 0, MAGIC);
        write(&mut frame, SECTION_COUNT, model.sections.len() as i32);
        write(&mut frame, FIRST_LEVEL, model.first_level);
        write(&mut frame, MIN_HEIGHT, min_height);
        write(&mut frame, MAX_HEIGHT, max_height);
        write(&mut frame, SCAN_TOP, scan_top);
        write(&mut frame, HIGHEST_SKY_SECTION, model.highest);
        write(&mut frame, FLAGS, flags);
        write(&mut frame, AIR_CODE, i32::from(model.air));
        for (index, section) in model.sections.iter().enumerate() {
            let base = HEADER + index * SECTION;
            let mut state = 0;
            if section.present {
                state |= STATE_PRESENT;
                match &section.materials {
                    Some(materials) => {
                        let mut palette: Vec<u16> = Vec::new();
                        write(&mut frame, base + KIND, KIND_INDEXED);
                        for (block, &material) in materials.iter().enumerate() {
                            let position = palette
                                .iter()
                                .position(|&code| code == material)
                                .unwrap_or_else(|| {
                                    palette.push(material);
                                    palette.len() - 1
                                });
                            frame[base + INDEXES + block] = position as u8;
                        }
                        write(
                            &mut frame,
                            base + UNIFORM_CODE_OR_PALETTE_SIZE,
                            palette.len() as i32,
                        );
                        for (position, code) in palette.iter().enumerate() {
                            frame[base + PALETTE + position * 2..base + PALETTE + position * 2 + 2]
                                .copy_from_slice(&code.to_le_bytes());
                        }
                    }
                    None => {
                        write(&mut frame, base + KIND, KIND_UNIFORM);
                        write(
                            &mut frame,
                            base + UNIFORM_CODE_OR_PALETTE_SIZE,
                            i32::from(section.uniform),
                        );
                    }
                }
                if let Some(sky) = &section.sky {
                    state |= STATE_SKY;
                    frame[base + SKY..base + SKY + 2048].copy_from_slice(sky);
                }
                if let Some(block) = &section.block {
                    state |= STATE_BLOCK;
                    frame[base + BLOCK..base + BLOCK + 2048].copy_from_slice(block);
                }
            }
            write(&mut frame, base + STATE, state);
        }
        frame
    }

    #[test]
    fn matches_the_java_pass_including_created_sections_and_arrays() {
        let mut rng = Rng(20_261_124);
        for case in 0..300 {
            let count = 1 + rng.below(24) as usize;
            let first_level = -4;
            let min_height = first_level * 16;
            let max_height = min_height + count as i32 * 16;
            let mut model = random_model(&mut rng, count, first_level);
            if rng.below(2) == 0 {
                model.highest = first_level + rng.below(count as u32) as i32;
            }
            let scan_top = min_height - 1 + 16 * rng.below(count as u32 + 1) as i32;
            let flags = [
                FLAG_SKY_LIGHT | FLAG_BLOCK_LIGHT,
                FLAG_SKY_LIGHT,
                FLAG_BLOCK_LIGHT | FLAG_LEAF_DISTANCE,
                FLAG_SKY_LIGHT | FLAG_BLOCK_LIGHT | FLAG_LEAF_DISTANCE,
            ][case % 4];
            assert_pass_matches(case, &mut model, min_height, max_height, scan_top, flags);
        }
    }

    #[test]
    fn matches_the_java_pass_over_solid_dark_ground() {
        // Layers of nothing but stone, without light, which the pass only needs to darken
        // the columns for, under layers that do need looking at
        let mut rng = Rng(20_261_125);
        for case in 0..300 {
            let count = 2 + rng.below(23) as usize;
            let first_level = -4;
            let min_height = first_level * 16;
            let max_height = min_height + count as i32 * 16;
            let mut model = random_model(&mut rng, count, first_level);
            model.highest = first_level + rng.below(count as u32) as i32;
            let ground = rng.below((count * 16) as u32) as usize;
            for (index, section) in model.sections.iter_mut().enumerate() {
                for local in 0..16 {
                    if index * 16 + local >= ground || rng.below(4) == 0 {
                        continue;
                    }
                    let layer = local << 8;
                    if let Some(materials) = &mut section.materials {
                        materials[layer..layer + 256].fill(STONE);
                    }
                    if rng.below(4) != 0 {
                        if let Some(sky) = &mut section.sky {
                            sky[layer / 2..layer / 2 + 128].fill(0);
                        }
                        if let Some(block) = &mut section.block {
                            block[layer / 2..layer / 2 + 128].fill(0);
                        }
                    }
                }
            }
            let scan_top = min_height - 1 + 16 * (1 + rng.below(count as u32)) as i32;
            let flags = [
                FLAG_SKY_LIGHT | FLAG_BLOCK_LIGHT,
                FLAG_SKY_LIGHT,
                FLAG_BLOCK_LIGHT | FLAG_LEAF_DISTANCE,
                FLAG_SKY_LIGHT | FLAG_BLOCK_LIGHT | FLAG_LEAF_DISTANCE,
            ][case % 4];
            assert_pass_matches(case, &mut model, min_height, max_height, scan_top, flags);
        }
    }

    fn assert_pass_matches(
        case: usize,
        model: &mut Model,
        min_height: i32,
        max_height: i32,
        scan_top: i32,
        flags: i32,
    ) {
        let mut frame = frame_of(model, min_height, max_height, scan_top, flags);
        let (low, high) = model.first_pass(min_height, max_height, scan_top, flags);
        first_light_pass(&mut frame).unwrap();
        assert_eq!(read(&frame, OUT_LOW), low, "case {case}");
        assert_eq!(read(&frame, OUT_HIGH), high, "case {case}");
        assert_eq!(
            read(&frame, HIGHEST_SKY_SECTION),
            model.highest,
            "case {case}"
        );
        for (index, section) in model.sections.iter().enumerate() {
            let base = HEADER + index * SECTION;
            let state = read(&frame, base + STATE);
            assert_eq!(
                state & STATE_PRESENT != 0,
                section.present,
                "case {case} section {index}"
            );
            assert_eq!(
                state & STATE_SKY != 0,
                section.sky.is_some(),
                "case {case} section {index}"
            );
            assert_eq!(
                state & STATE_BLOCK != 0,
                section.block.is_some(),
                "case {case} section {index}"
            );
            if let Some(sky) = &section.sky {
                assert_eq!(
                    &frame[base + SKY..base + SKY + 2048],
                    &sky[..],
                    "case {case} section {index}"
                );
            }
            if let Some(block) = &section.block {
                assert_eq!(
                    &frame[base + BLOCK..base + BLOCK + 2048],
                    &block[..],
                    "case {case} section {index}"
                );
            }
        }
    }

    #[test]
    fn a_new_sky_array_darkens_the_default_of_the_sections_below() {
        // Air over stone with no light arrays: every section starts out reading 15, so the
        // stone needs arrays, the first of which makes the sections below it read 0
        let mut model = Model {
            sections: vec![
                ModelSection {
                    present: true,
                    uniform: STONE,
                    ..Default::default()
                },
                ModelSection {
                    present: true,
                    uniform: STONE,
                    ..Default::default()
                },
                ModelSection::default(),
            ],
            first_level: 0,
            highest: i32::MIN,
            air: AIR,
        };
        let mut frame = frame_of(&model, 0, 48, 47, FLAG_SKY_LIGHT);
        model.first_pass(0, 48, 47, FLAG_SKY_LIGHT);
        first_light_pass(&mut frame).unwrap();
        assert_eq!(read(&frame, HIGHEST_SKY_SECTION), 1);
        let upper = read(&frame, HEADER + SECTION + STATE);
        let lower = read(&frame, HEADER + STATE);
        assert_ne!(upper & STATE_SKY_ALLOCATED, 0);
        assert_eq!(
            lower & STATE_SKY,
            0,
            "the lower stone already reads 0 by then"
        );
        assert!(model.sections[0].sky.is_none());
    }

    #[test]
    #[ignore = "timing only"]
    fn timing() {
        let mut rng = Rng(5);
        let mut model = random_model(&mut rng, 10, -4);
        for section in &mut model.sections {
            if section.materials.is_none() {
                section.present = true;
                section.materials = Some(vec![STONE; 4096]);
            }
        }
        let frame = frame_of(
            &model,
            -64,
            320,
            95,
            FLAG_SKY_LIGHT | FLAG_BLOCK_LIGHT | FLAG_LEAF_DISTANCE,
        );
        let start = std::time::Instant::now();
        for _ in 0..2000 {
            let mut copy = frame.clone();
            first_light_pass(&mut copy).unwrap();
        }
        println!(
            "{:.1} us per chunk",
            start.elapsed().as_secs_f64() * 1e6 / 2000.0
        );
    }

    #[test]
    fn rejects_malformed_frames() {
        assert_eq!(
            first_light_pass(&mut [0u8; 8]),
            Err(LightPassError::InvalidFrame)
        );
        let model = Model {
            sections: vec![ModelSection::default()],
            first_level: 0,
            highest: i32::MIN,
            air: AIR,
        };
        let mut frame = frame_of(&model, 0, 16, 15, FLAG_SKY_LIGHT);
        write(&mut frame, HEADER + KIND, 7);
        assert_eq!(
            first_light_pass(&mut frame),
            Err(LightPassError::InvalidSection)
        );
        let mut frame = frame_of(&model, 0, 16, 31, FLAG_SKY_LIGHT);
        assert_eq!(
            first_light_pass(&mut frame),
            Err(LightPassError::InvalidFrame)
        );
    }
}

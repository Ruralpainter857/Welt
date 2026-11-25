//! Welt terrain generation kernels.

mod bitmap_import;
pub mod bitmap_preview;
mod coordinate_bitmap;
mod fancy_generation;
pub mod fancy_theme;
pub mod height_map_affine;
pub mod height_map_displacement;
pub mod height_map_import;
pub mod height_map_program;
pub mod height_map_slope;
pub mod height_map_tree;
pub mod mask_import;
pub mod noise_column;
pub mod noise_height_map;
pub mod resource_noise;
pub mod stone_mix;
pub mod theme_layers;
pub mod theme_terrain;

pub mod height_theme_brush;

mod coordinate_graph;

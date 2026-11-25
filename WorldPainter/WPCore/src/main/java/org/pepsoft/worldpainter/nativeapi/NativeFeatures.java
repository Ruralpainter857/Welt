/*
 * WorldPainter - a map painting application for Minecraft.
 * Copyright (C) 2025 the Welt project and the WorldPainter contributors.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */
package org.pepsoft.worldpainter.nativeapi;

/**
 * Switches for native code paths that are on by default because they reproduce the Java results exactly and are
 * faster. Each path still checks its own prerequisites and falls back to Java for anything it does not support.
 */
public final class NativeFeatures {
    private NativeFeatures() {
        // Utility class
    }

    /** Native viewport rendering of complete tiles; also off when {@link Native#RENDER_KEY} is {@code false}. */
    public static final String VIEWPORT = "welt.native.viewport";
    /** World creation from imported bitmaps. */
    public static final String BITMAP_GENERATION = "welt.native.bitmapGeneration";
    /** World creation with the advanced (fancy) theme. */
    public static final String FANCY_GENERATION = "welt.native.fancyGeneration";
    /** Large Height, Flatten, Smooth and Mountain brushes. */
    public static final String LARGE_HEIGHT_BRUSH = "welt.native.largeHeightBrush";
    /** Large layer brushes. */
    public static final String LARGE_LAYER_BRUSH = "welt.native.largeLayerBrush";
    /** Large terrain brushes. */
    public static final String LARGE_TERRAIN_BRUSH = "welt.native.largeTerrainBrush";
    /** Large Sponge brushes. */
    public static final String LARGE_FLUID_BRUSH = "welt.native.largeFluidBrush";
    /** Large River Paint brushes. */
    public static final String LARGE_RIVER = "welt.native.largeRiver";
    /** Rasterising the 3D view; also off when {@link Native#RENDER_KEY} is {@code false}. */
    public static final String ISOMETRIC = "welt.native.isometric";
    /** Height map editor previews. */
    public static final String HEIGHT_MAP_PREVIEW = "welt.native.heightMapPreview";
    /** Loading vanilla structure files. */
    public static final String STRUCTURE = "welt.native.structure";
    /** Analysing legacy schematics with extended block IDs. */
    public static final String LEGACY_SCHEMATIC = "welt.native.legacySchematic";
    /** Compact immutable snapshots of editor objects. */
    public static final String OBJECT_SNAPSHOTS = "welt.native.objectSnapshots";
    /** Rotating and mirroring compact object snapshots. */
    public static final String OBJECT_TRANSFORMS = "welt.native.objectTransforms";
    /** Parsing BO2 custom objects. */
    public static final String BO2 = "welt.native.bo2";
    /** Keeping the blocks of loaded BO2 objects in a compact immutable plane. */
    public static final String BO2_COMPACT_LOAD = "welt.native.bo2CompactLoad";
    /** Parsing BO3 custom objects. */
    public static final String BO3 = "welt.native.bo3";
    /** Scaling bitmap brushes. */
    public static final String BITMAP_BRUSH = "welt.native.bitmapBrush";
    /** Mountain brushes that apply the terrain theme. */
    public static final String THEMED_MOUNTAIN = "welt.native.themedMountain";
    /** Filtered Height, Flatten and Smooth brushes that apply the terrain theme. */
    public static final String FILTERED_THEMED_HEIGHT = "welt.native.filteredThemedHeight";
    /** Mixed material previews. */
    public static final String MATERIAL_PREVIEW = "welt.native.materialPreview";
    /** Filtered layer brushes; by default only for large strokes (see {@link #LARGE_FILTERED_STROKE}). */
    public static final String FILTERED_LAYERS = "welt.native.filteredLayers";
    /** Filtered terrain brushes; by default only for large strokes (see {@link #LARGE_FILTERED_STROKE}). */
    public static final String FILTERED_TERRAIN = "welt.native.filteredTerrain";
    /** The materials of a Stone Mix sub surface, a column at a time, when exporting. */
    public static final String STONE_MIX = "welt.native.stoneMix";
    /** The materials of a Rock, Netherlike or Resources sub surface, a column at a time, when exporting. */
    public static final String NOISE_TERRAINS = "welt.native.noiseTerrains";
    /** The materials of a sub surface of a custom terrain in blobs mode, a column at a time, when exporting. */
    public static final String BLOB_MATERIALS = "welt.native.blobMaterials";
    /** Where the Caverns layer carves, a column at a time, when exporting. */
    public static final String CAVERNS = "welt.native.caverns";
    /** Where the Chasms layer may carve, a column at a time, when exporting. */
    public static final String CHASMS = "welt.native.chasms";
    /** The first light pass of exported chunks in the 1.18+ format. */
    public static final String LIGHT_PASS = "welt.native.lightPass";
    /** The first, complete sweep of the second light pass of exported chunks in the 1.18+ format. */
    public static final String LIGHT_SWEEP = "welt.native.lightSweep";

    /**
     * The smallest stroke area, in cells, for which filtered paint uses the native path by default. Below it the cost of
     * copying whole tiles outweighs the faster filtering.
     */
    public static final int LARGE_FILTERED_STROKE = 32768;

    /** Whether the native path controlled by {@code property} may be used, which it may unless set to {@code false}. */
    public static boolean isEnabled(String property) {
        return ! "false".equalsIgnoreCase(System.getProperty(property));
    }

    /**
     * Whether the native path controlled by {@code property} should be used: as set to {@code true} or {@code false},
     * or {@code byDefault} when it is not set.
     */
    public static boolean isEnabled(String property, boolean byDefault) {
        final String value = System.getProperty(property);
        return (value == null) ? byDefault : Boolean.parseBoolean(value);
    }
}

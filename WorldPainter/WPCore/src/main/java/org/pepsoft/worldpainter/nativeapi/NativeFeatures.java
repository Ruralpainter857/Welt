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

    /** Whether the native path controlled by {@code property} may be used, which it may unless set to {@code false}. */
    public static boolean isEnabled(String property) {
        return ! "false".equalsIgnoreCase(System.getProperty(property));
    }
}

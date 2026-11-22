package org.pepsoft.worldpainter.painting;

import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.NibbleBrushAccess;
import org.pepsoft.worldpainter.Terrain;
import org.pepsoft.worldpainter.Tile;
import org.pepsoft.worldpainter.layers.Biome;
import org.pepsoft.worldpainter.layers.CombinedLayer;
import org.pepsoft.worldpainter.nativeapi.Native;
import org.pepsoft.worldpainter.nativeapi.NativeLoader;
import org.pepsoft.worldpainter.nativeapi.NativeSlices;
import org.pepsoft.worldpainter.brushes.BitmapBrush;
import org.pepsoft.worldpainter.brushes.RotatedBrush;
import org.pepsoft.worldpainter.brushes.SymmetricBrush;
import org.pepsoft.worldpainter.nativeapi.NativeFeatures;

import java.awt.*;

import static org.pepsoft.worldpainter.Constants.TILE_SIZE_BITS;
import static org.pepsoft.worldpainter.Constants.TILE_SIZE_MASK;

/**
 * Created by pepijn on 28-05-15.
 */
public final class CombinedLayerPaint extends NibbleLayerPaint {
    public CombinedLayerPaint(CombinedLayer layer) {
        super(layer);
    }

    @Override
    public void apply(Dimension dimension, int centreX, int centreY, float dynamicLevel) {
        if (applyNativeCombinedBrush(dimension, centreX, centreY, dynamicLevel, false)) return;
        super.apply(dimension, centreX, centreY, dynamicLevel);
        final CombinedLayer combinedLayer = (CombinedLayer) layer;
        if (combinedLayer.isApplyTerrainAndBiomeOnExport() || (brush.getRadius() == 0)) {
            return;
        }
        final Terrain terrain = combinedLayer.getTerrain();
        final int biome = combinedLayer.getBiome();
        final boolean terrainConfigured = terrain != null;
        final boolean biomeConfigured = biome != -1;
        if ((! terrainConfigured) && (! biomeConfigured)) {
            return;
        }
        if (applyNativeAuxiliaryBrush(dimension, centreX, centreY, dynamicLevel,
                terrain, biome, false)) {
            return;
        }
        final Rectangle boundingBox = brush.getBoundingBox();
        final int x1 = centreX + boundingBox.x, y1 = centreY + boundingBox.y, x2 = x1 + boundingBox.width - 1, y2 = y1 + boundingBox.height - 1;
        final int tileX1 = x1 >> TILE_SIZE_BITS, tileY1 = y1 >> TILE_SIZE_BITS, tileX2 = x2 >> TILE_SIZE_BITS, tileY2 = y2 >> TILE_SIZE_BITS;
        if ((tileX1 == tileX2) && (tileY1 == tileY2)) {
            // The bounding box of the brush is entirely on one tile; optimize by painting directly to the tile
            final Tile tile = dimension.getTileForEditing(tileX1, tileY1);
            if (tile == null) {
                return;
            }
            final int x1InTile = x1 & TILE_SIZE_MASK, y1InTile = y1 & TILE_SIZE_MASK, x2InTile = x2 & TILE_SIZE_MASK, y2InTile = y2 & TILE_SIZE_MASK;
            final int tileXInWorld = tileX1 << TILE_SIZE_BITS, tileYInWorld = tileY1 << TILE_SIZE_BITS;
            if (dither) {
                for (int y = y1InTile; y <= y2InTile; y++) {
                    for (int x = x1InTile; x <= x2InTile; x++) {
                        final float strength = dynamicLevel * getStrength(centreX, centreY, tileXInWorld + x, tileYInWorld + y);
                        if (strength != 0f) {
                            if (terrainConfigured && ((strength > 0.95f) || (Math.random() < strength))) {
                                tile.setTerrain(x, y, terrain);
                            }
                            if (biomeConfigured && ((strength > 0.95f) || (Math.random() < strength))) {
                                tile.setLayerValue(Biome.INSTANCE, x, y, biome);
                            }
                        }
                    }
                }
            } else {
                for (int y = y1InTile; y <= y2InTile; y++) {
                    for (int x = x1InTile; x <= x2InTile; x++) {
                        if (dynamicLevel * getFullStrength(centreX, centreY, tileXInWorld + x, tileYInWorld + y) > 0.75f) {
                            if (terrainConfigured) {
                                tile.setTerrain(x, y, terrain);
                            }
                            if (biomeConfigured) {
                                tile.setLayerValue(Biome.INSTANCE, x, y, biome);
                            }
                        }
                    }
                }
            }
        } else {
            // The bounding box of the brush straddles more than one tile; paint to the dimension
            if (dither) {
                for (int y = y1; y <= y2; y++) {
                    for (int x = x1; x <= x2; x++) {
                        final float strength = dynamicLevel * getStrength(centreX, centreY, x, y);
                        if (strength != 0f) {
                            if (terrainConfigured && ((strength > 0.95f) || (Math.random() < strength))) {
                                dimension.setTerrainAt(x, y, terrain);
                            }
                            if (biomeConfigured && ((strength > 0.95f) || (Math.random() < strength))) {
                                dimension.setLayerValueAt(Biome.INSTANCE, x, y, biome);
                            }
                        }
                    }
                }
            } else {
                for (int y = y1; y <= y2; y++) {
                    for (int x = x1; x <= x2; x++) {
                        if (dynamicLevel * getFullStrength(centreX, centreY, x, y) > 0.75f) {
                            if (terrainConfigured) {
                                dimension.setTerrainAt(x, y, terrain);
                            }
                            if (biomeConfigured) {
                                dimension.setLayerValueAt(Biome.INSTANCE, x, y, biome);
                            }
                        }
                    }
                }
            }
        }
    }

    @Override
    public void remove(Dimension dimension, int centreX, int centreY, float dynamicLevel) {
        if (applyNativeCombinedBrush(dimension, centreX, centreY, dynamicLevel, true)) return;
        super.remove(dimension, centreX, centreY, dynamicLevel);
        final CombinedLayer combinedLayer = (CombinedLayer) layer;
        if (combinedLayer.isApplyTerrainAndBiomeOnExport() || (brush.getRadius() == 0)) {
            return;
        }
        final boolean terrainConfigured = combinedLayer.getTerrain() != null;
        final boolean biomeConfigured = combinedLayer.getBiome() != -1;
        if ((! terrainConfigured) && (! biomeConfigured)) {
            return;
        }
        final Terrain terrain = combinedLayer.getTerrain();
        if (applyNativeAuxiliaryBrush(dimension, centreX, centreY, dynamicLevel,
                terrain, combinedLayer.getBiome(), true)) {
            return;
        }
        final Rectangle boundingBox = brush.getBoundingBox();
        final int x1 = centreX + boundingBox.x, y1 = centreY + boundingBox.y, x2 = x1 + boundingBox.width - 1, y2 = y1 + boundingBox.height - 1;
        final int tileX1 = x1 >> TILE_SIZE_BITS, tileY1 = y1 >> TILE_SIZE_BITS, tileX2 = x2 >> TILE_SIZE_BITS, tileY2 = y2 >> TILE_SIZE_BITS;
        if ((tileX1 == tileX2) && (tileY1 == tileY2) && (! terrainConfigured)) {
            // The bounding box of the brush is entirely on one tile; optimize by painting directly to the tile
            final Tile tile = dimension.getTileForEditing(tileX1, tileY1);
            if (tile == null) {
                return;
            }
            final int x1InTile = x1 & TILE_SIZE_MASK, y1InTile = y1 & TILE_SIZE_MASK, x2InTile = x2 & TILE_SIZE_MASK, y2InTile = y2 & TILE_SIZE_MASK;
            final int tileXInWorld = tileX1 << TILE_SIZE_BITS, tileYInWorld = tileY1 << TILE_SIZE_BITS;
            if (dither) {
                for (int y = y1InTile; y <= y2InTile; y++) {
                    for (int x = x1InTile; x <= x2InTile; x++) {
                        final float strength = dynamicLevel * getFullStrength(centreX, centreY, tileXInWorld + x, tileYInWorld + y);
                        if ((strength != 0f) && ((strength > 0.95f) || (Math.random() < strength))) {
                            tile.setLayerValue(Biome.INSTANCE, x, y, 255);
                        }
                    }
                }
            } else {
                for (int y = y1InTile; y <= y2InTile; y++) {
                    for (int x = x1InTile; x <= x2InTile; x++) {
                        if (dynamicLevel * getFullStrength(centreX, centreY, tileXInWorld + x, tileYInWorld + y) > 0.75f) {
                            tile.setLayerValue(Biome.INSTANCE, x, y, 255);
                        }
                    }
                }
            }
        } else {
            // The bounding box of the brush straddles more than one tile; paint to the dimension
            if (dither) {
                for (int y = y1; y <= y2; y++) {
                    for (int x = x1; x <= x2; x++) {
                        final float strength = dynamicLevel * getFullStrength(centreX, centreY, x, y);
                        if (strength != 0f) {
                            if (terrainConfigured && ((strength > 0.95f) || (Math.random() < strength))) {
                                dimension.applyTheme(x, y);
                            }
                            if (biomeConfigured && ((strength > 0.95f) || (Math.random() < strength))) {
                                dimension.setLayerValueAt(Biome.INSTANCE, x, y, 255);
                            }
                        }
                    }
                }
            } else {
                for (int y = y1; y <= y2; y++) {
                    for (int x = x1; x <= x2; x++) {
                        if (dynamicLevel * getFullStrength(centreX, centreY, x, y) > 0.75f) {
                            if (terrainConfigured) {
                                dimension.applyTheme(x, y);
                            }
                            if (biomeConfigured) {
                                dimension.setLayerValueAt(Biome.INSTANCE, x, y, 255);
                            }
                        }
                    }
                }
            }
        }
    }

    @Override
    public void applyPixel(Dimension dimension, int x, int y) {
        super.applyPixel(dimension, x, y);;
        final CombinedLayer combinedLayer = (CombinedLayer) layer;
        final Terrain terrain = combinedLayer.getTerrain();
        final int biome = combinedLayer.getBiome();
        final boolean terrainConfigured = terrain != null;
        final boolean biomeConfigured = biome != -1;
        if ((! combinedLayer.isApplyTerrainAndBiomeOnExport()) && (terrainConfigured || biomeConfigured)) {
            final Tile tile = dimension.getTileForEditing(x >> TILE_SIZE_BITS, y >> TILE_SIZE_BITS);
            if (tile != null) {
                final int xInTile = x & TILE_SIZE_MASK, yInTile = y & TILE_SIZE_MASK;
                if (terrainConfigured) {
                    tile.setTerrain(xInTile, yInTile, terrain);
                }
                if (biomeConfigured) {
                    tile.setLayerValue(Biome.INSTANCE, xInTile, yInTile, biome);
                }
            }
        }
    }

    @Override
    public void removePixel(Dimension dimension, int x, int y) {
        super.removePixel(dimension, x, y);
        final CombinedLayer combinedLayer = (CombinedLayer) layer;
        final boolean terrainConfigured = combinedLayer.getTerrain() != null;
        final boolean biomeConfigured = combinedLayer.getBiome() != -1;
        if ((! combinedLayer.isApplyTerrainAndBiomeOnExport()) && (terrainConfigured || biomeConfigured)) {
            if (terrainConfigured) {
                // applyTheme() only exists at Dimension-level, so go via the dimension
                dimension.applyTheme(x, y);
                if (biomeConfigured) {
                    dimension.setLayerValueAt(Biome.INSTANCE, x, y, 255);
                }
            } else {
                final Tile tile = dimension.getTileForEditing(x >> TILE_SIZE_BITS, y >> TILE_SIZE_BITS);
                if (tile != null) {
                    tile.setLayerValue(Biome.INSTANCE, x & TILE_SIZE_MASK, y & TILE_SIZE_MASK, 255);
                }
            }
        }
    }

    private boolean applyNativeAuxiliaryBrush(Dimension dimension, int centreX, int centreY,
                                              float dynamicLevel, Terrain terrain, int biome,
                                              boolean remove) {
        final boolean terrainConfigured = terrain != null;
        final boolean biomeConfigured = biome != -1;
        final Rectangle boundingBox = brush.getBoundingBox();
        final int x1 = centreX + boundingBox.x, y1 = centreY + boundingBox.y;
        final int x2 = x1 + boundingBox.width - 1, y2 = y1 + boundingBox.height - 1;
        final long width = (long) x2 - x1 + 1L;
        final long height = (long) y2 - y1 + 1L;
        if (remove && terrainConfigured || dither || filter != null || !Native.isGenEnabled() || !NativeLoader.areSlicesAvailable()
                || dimension.getClass() != Dimension.class || !dimension.isEventsInhibited()
                || width <= 0 || height <= 0 || width > 65_536L || height > 65_536L
                || width * height > 65_536L) {
            return false;
        }
        final int area = (int) (width * height);
        final int tileX1 = x1 >> TILE_SIZE_BITS, tileY1 = y1 >> TILE_SIZE_BITS;
        final int tileX2 = x2 >> TILE_SIZE_BITS, tileY2 = y2 >> TILE_SIZE_BITS;
        final boolean oneTile = (tileX1 == tileX2) && (tileY1 == tileY2);
        final Tile tile;
        if (oneTile && (!remove || !terrainConfigured)) {
            tile = dimension.getTileForEditing(tileX1, tileY1);
            if (tile == null) {
                return true;
            }
        } else {
            tile = null;
        }
        ensureNativeBuffers(area);

        int index = 0;
        for (int y = y1; y <= y2; y++) {
            for (int x = x1; x <= x2; x++) {
                nativeStrengths[index++] = dynamicLevel * getFullStrength(centreX, centreY, x, y);
            }
        }
        if (!NativeSlices.paintThresholdMask(nativeStrengths, nativeModified)) {
            return false;
        }

        index = 0;
        for (int y = y1; y <= y2; y++) {
            for (int x = x1; x <= x2; x++) {
                if (nativeModified[index] != 0) {
                    final int xInTile = x & TILE_SIZE_MASK, yInTile = y & TILE_SIZE_MASK;
                    if (remove) {
                        if (terrainConfigured) {
                            dimension.applyTheme(x, y);
                        }
                        if (biomeConfigured) {
                            if (oneTile && !terrainConfigured) {
                                tile.setLayerValue(Biome.INSTANCE, xInTile, yInTile, 255);
                            } else {
                                dimension.setLayerValueAt(Biome.INSTANCE, x, y, 255);
                            }
                        }
                    } else {
                        if (terrainConfigured) {
                            if (oneTile) {
                                tile.setTerrain(xInTile, yInTile, terrain);
                            } else {
                                dimension.setTerrainAt(x, y, terrain);
                            }
                        }
                        if (biomeConfigured) {
                            if (oneTile) {
                                tile.setLayerValue(Biome.INSTANCE, xInTile, yInTile, biome);
                            } else {
                                dimension.setLayerValueAt(Biome.INSTANCE, x, y, biome);
                            }
                        }
                    }
                }
                index++;
            }
        }
        return true;
    }

    private void ensureNativeBuffers(int area) {
        if (nativeStrengths == null || nativeStrengths.length != area) {
            nativeStrengths = new float[area];
            nativeModified = new byte[area];
        }
    }

    private boolean applyNativeCombinedBrush(Dimension dimension, int centreX, int centreY, float dynamicLevel, boolean remove) {
        CombinedLayer combined = (CombinedLayer) layer;
        if (NativeFeatures.isEnabled(NativeFeatures.LARGE_LAYER_BRUSH) && brush.getRadius() != 0 && !dither && filter == null
                && (brush instanceof SymmetricBrush || brush instanceof RotatedBrush || brush.getClass() == BitmapBrush.class)) {
            Rectangle bounds = brush.getBoundingBox();
            long width = bounds.width, height = bounds.height;
            if (width * height > 65536) {
                long x = (long) centreX + bounds.x, y = (long) centreY + bounds.y;
                if (width > 1024 || height > 1024 || x < Integer.MIN_VALUE || y < Integer.MIN_VALUE
                        || x > Integer.MAX_VALUE || y > Integer.MAX_VALUE) return false;
                Terrain terrain = combined.isApplyTerrainAndBiomeOnExport() ? null : combined.getTerrain();
                int biome = combined.isApplyTerrainAndBiomeOnExport() ? -1 : combined.getBiome();
                if (remove && terrain != null) return false;
                boolean oneTile = (x >> TILE_SIZE_BITS) == ((x + width - 1) >> TILE_SIZE_BITS)
                        && (y >> TILE_SIZE_BITS) == ((y + height - 1) >> TILE_SIZE_BITS);
                return NibbleBrushAccess.tryApplySampled(dimension, layer, terrain, remove && biome >= 0 ? 255 : biome,
                        (int) x, (int) y, (int) width, (int) height, dynamicLevel,
                        (wx, wy, full) -> full ? getFullStrength(centreX, centreY, wx, wy) : getStrength(centreX, centreY, wx, wy),
                        remove ? (oneTile ? 1 : 2) : 0);
            }
        }
        if (combined.isApplyTerrainAndBiomeOnExport() || brush.getRadius() == 0 || dither || filter != null
                || !Native.isGenEnabled() || !NativeLoader.areSlicesAvailable()
                || dimension.getClass() != Dimension.class || !dimension.isEventsInhibited()) return false;
        Terrain terrain = combined.getTerrain(); int biome = combined.getBiome();
        if (terrain == null && biome == -1 || remove && terrain != null) return false;
        Rectangle box = brush.getBoundingBox(); int x1 = centreX + box.x, y1 = centreY + box.y;
        int x2 = x1 + box.width - 1, y2 = y1 + box.height - 1;
        long width = (long) x2 - x1 + 1, height = (long) y2 - y1 + 1;
        if (width <= 0 || height <= 0 || width > 65536 || height > 65536 || width * height > 65536) return false;
        boolean oneTile = (x1 >> TILE_SIZE_BITS) == (x2 >> TILE_SIZE_BITS) && (y1 >> TILE_SIZE_BITS) == (y2 >> TILE_SIZE_BITS);
        if (oneTile && dimension.getTile(x1 >> TILE_SIZE_BITS, y1 >> TILE_SIZE_BITS) == null) return true;
        ensureNativeBuffers((int) (width * height)); int index = 0;
        for (int y = y1; y <= y2; y++) for (int x = x1; x <= x2; x++) {
            nativeStrengths[index] = dynamicLevel * (remove ? getFullStrength(centreX, centreY, x, y) : getStrength(centreX, centreY, x, y));
            nativeModified[index++] = (byte) (dynamicLevel * getFullStrength(centreX, centreY, x, y) > 0.75f ? 1 : 0);
        }
        return NibbleBrushAccess.tryApplyCombined(dimension, layer, terrain, remove ? (biome == -1 ? -1 : 255) : biome,
                x1, y1, (int) width, (int) height, nativeStrengths, nativeModified, remove ? (oneTile ? 1 : 2) : 0);
    }

    private float[] nativeStrengths;
    private byte[] nativeModified;
}

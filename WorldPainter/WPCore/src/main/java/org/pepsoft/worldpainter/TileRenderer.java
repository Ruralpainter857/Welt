/*
 * To change this template, choose Tools | Templates
 * and open the template in the editor.
 */

package org.pepsoft.worldpainter;

import org.pepsoft.util.ColourUtils;
import org.pepsoft.util.IconUtils;
import org.pepsoft.worldpainter.Dimension.Anchor;
import org.pepsoft.worldpainter.biomeschemes.CustomBiomeManager;
import org.pepsoft.worldpainter.layers.*;
import org.pepsoft.worldpainter.layers.Void;
import org.pepsoft.worldpainter.layers.renderers.*;
import org.pepsoft.worldpainter.layers.tunnel.TunnelLayer;
import org.pepsoft.worldpainter.layers.tunnel.TunnelLayerHelper;
import org.pepsoft.worldpainter.nativeapi.Native;
import org.pepsoft.worldpainter.nativeapi.NativeLoader;
import org.pepsoft.worldpainter.nativeapi.NativeSlices;
import org.pepsoft.worldpainter.ramps.ColourRamp;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.awt.image.SinglePixelPackedSampleModel;
import java.awt.image.WritableRaster;
import java.util.*;
import java.util.List;

import static org.pepsoft.minecraft.Constants.DEFAULT_WATER_LEVEL;
import static org.pepsoft.minecraft.Material.*;
import static org.pepsoft.worldpainter.Constants.*;
import static org.pepsoft.worldpainter.Dimension.Role.CAVE_FLOOR;
import static org.pepsoft.worldpainter.Dimension.Role.DETAIL;
import static org.pepsoft.worldpainter.layers.tunnel.TunnelLayer.Mode.FIXED_HEIGHT_ABOVE_FLOOR;

/**
 * This class is <strong>not</strong> thread-safe! It keeps render state and should only be used to render one tile at a
 * time.
 * 
 * @author pepijn
 */
public final class TileRenderer {
    private static final class TileLayerSnapshot {
        private Layer[] layers = new Layer[0];
        private byte[] values = new byte[0];
        private boolean[] hasStoredValues = new boolean[0];
        private int[] defaultValues = new int[0];
        private int voidLayerIndex = -1;
        private int notPresentLayerIndex = -1;
        private int notPresentBlockLayerIndex = -1;
        private int floodWithLavaLayerIndex = -1;

        void prepare(Tile tile, Layer[] visibleLayers, boolean includeVoid,
                     boolean includeNotPresent, boolean includeFloodWithLava) {
            int count = visibleLayers.length;
            voidLayerIndex = -1;
            notPresentLayerIndex = -1;
            notPresentBlockLayerIndex = -1;
            floodWithLavaLayerIndex = -1;
            if (includeVoid) {
                voidLayerIndex = count++;
            }
            if (includeNotPresent) {
                notPresentLayerIndex = count++;
                notPresentBlockLayerIndex = count++;
            }
            if (includeFloodWithLava) {
                floodWithLavaLayerIndex = count++;
            }
            ensureCapacity(count);
            System.arraycopy(visibleLayers, 0, layers, 0, visibleLayers.length);
            int next = visibleLayers.length;
            if (voidLayerIndex >= 0) {
                layers[next++] = org.pepsoft.worldpainter.layers.Void.INSTANCE;
            }
            if (notPresentLayerIndex >= 0) {
                layers[next++] = NotPresent.INSTANCE;
                layers[next++] = NotPresentBlock.INSTANCE;
            }
            if (floodWithLavaLayerIndex >= 0) {
                layers[next] = FloodWithLava.INSTANCE;
            }

            final int area = TILE_SIZE * TILE_SIZE;
            for (int layerIndex = 0; layerIndex < count; layerIndex++) {
                final Layer layer = layers[layerIndex];
                final int offset = layerIndex * area;
                defaultValues[layerIndex] = layer.getDefaultValue();
                switch (layer.getDataSize()) {
                    case BIT, BIT_PER_CHUNK -> {
                        tile.copyBitLayerValues(layer, 0, 0, TILE_SIZE, TILE_SIZE,
                                values, offset);
                        hasStoredValues[layerIndex] = true;
                    }
                    case NIBBLE, BYTE -> hasStoredValues[layerIndex] = tile.copyLayerValues(
                            layer, 0, 0, TILE_SIZE, TILE_SIZE, values, offset);
                    default -> throw new UnsupportedOperationException(
                            "Don't know how to render " + layer.getClass().getSimpleName());
                }
            }
        }

        boolean bitValue(int layerIndex, int x, int y) {
            return (layerIndex >= 0)
                    && (values[layerIndex * TILE_SIZE * TILE_SIZE + x * TILE_SIZE + y] != 0);
        }

        int numericValue(int layerIndex, int x, int y) {
            final int index = layerIndex * TILE_SIZE * TILE_SIZE + x * TILE_SIZE + y;
            return hasStoredValues[layerIndex] ? values[index] & 0xff : defaultValues[layerIndex];
        }

        private void ensureCapacity(int layerCount) {
            if (layers.length < layerCount) {
                layers = Arrays.copyOf(layers, layerCount);
                hasStoredValues = Arrays.copyOf(hasStoredValues, layerCount);
                defaultValues = Arrays.copyOf(defaultValues, layerCount);
            }
            final int requiredValues = layerCount * TILE_SIZE * TILE_SIZE;
            if (values.length < requiredValues) {
                values = Arrays.copyOf(values, requiredValues);
            }
        }
    }

    public TileRenderer(TileProvider tileProvider, ColourScheme colourScheme, CustomBiomeManager customBiomeManager, int zoom, boolean transparentVoid, ColourRamp colourRamp) {
        this.tileProvider = tileProvider;
        this.customBiomeManager = customBiomeManager;
        final Dimension dimension = (tileProvider instanceof Dimension) ? (Dimension) tileProvider : null;
        TileProvider relatedTileProvider = null;
        boolean renderCeilingIntersection = false, renderTunnelRoofIntersection = false;
        TunnelLayerHelper tunnelLayerHelper = null;
        TunnelLayerHelper.RoofNoise roofNoise = null;
        TunnelLayer roofTunnelLayer = null;
        if ((dimension != null) && (dimension.getWorld() != null)) {
            platform = dimension.getWorld().getPlatform();
            final Anchor anchor = dimension.getAnchor();
            if (anchor.role == DETAIL) {
                relatedTileProvider = dimension.getWorld().getDimension(new Anchor(anchor.dim, anchor.role, ! anchor.invert, 0));
                renderCeilingIntersection = (relatedTileProvider != null);
            } else if (anchor.role == CAVE_FLOOR) {
                final Dimension detailDimension = dimension.getWorld().getDimension(new Anchor(anchor.dim, DETAIL, anchor.invert, 0));
                if (detailDimension != null) {
                    final TunnelLayer tunnelLayer = TunnelLayer.find(dimension);
                    if (tunnelLayer.getRoofMode() != FIXED_HEIGHT_ABOVE_FLOOR) {
                        relatedTileProvider = detailDimension;
                        renderTunnelRoofIntersection = true;
                        tunnelLayerHelper = new TunnelLayerHelper(tunnelLayer, detailDimension, true);
                        // Fixed when the helper is created
                        roofNoise = tunnelLayerHelper.getRoofNoise();
                        roofTunnelLayer = tunnelLayer;
                    }
                }
            }
        } else {
            platform = Configuration.DEFAULT_PLATFORM;
        }
        this.relatedTileProvider = relatedTileProvider;
        this.renderCeilingIntersection = renderCeilingIntersection;
        this.renderTunnelRoofIntersection = renderTunnelRoofIntersection;
        this.tunnelLayerHelper = tunnelLayerHelper;
        this.roofTunnelLayer = roofTunnelLayer;
        this.roofNoise = roofNoise;
        this.zoom = zoom;
        this.colourRamp = colourRamp;
        this.colourScheme = colourScheme;
        waterColour = colourScheme.getColour(WATER);
        lavaColour = colourScheme.getColour(LAVA);
        bedrockColour = colourScheme.getColour(BEDROCK);
        notPresentColour = 0x00000000;
        voidColour = (transparentVoid ? 0x00000000 : 0xff000000) | VoidRenderer.getColour();
        bufferedImage = new BufferedImage(TILE_SIZE, TILE_SIZE, BufferedImage.TYPE_INT_ARGB);
        renderBuffer = ((DataBufferInt) bufferedImage.getRaster().getDataBuffer()).getData();
    }

    public Platform getPlatform() {
        return platform;
    }

    public ColourScheme getColourScheme() {
        return colourScheme;
    }

    public void addHiddenLayers(Collection<Layer> hiddenLayers) {
        this.hiddenLayers.addAll(hiddenLayers);
    }
    
    public void setHiddenLayers(Set<Layer> hiddenLayers) {
        this.hiddenLayers.clear();
        // The FloodWithLava layer should *always* remain hidden
        hiddenLayers.add(FloodWithLava.INSTANCE);
        this.hiddenLayers.addAll(hiddenLayers);
    }

    public Set<Layer> getHiddenLayers() {
        return Collections.unmodifiableSet(hiddenLayers);
    }

    public int getZoom() {
        return zoom;
    }

    public void setContourLines(boolean contourLines) {
        this.contourLines = contourLines;
    }

    public int getContourSeparation() {
        return contourSeparation;
    }

    public void setContourSeparation(int contourSeparation) {
        this.contourSeparation = contourSeparation;
    }

    public boolean isHideAllLayers() {
        return hideAllLayers;
    }

    public void setHideAllLayers(boolean hideAllLayers) {
        this.hideAllLayers = hideAllLayers;
    }

    /**
     * Render the tile to an image, with an optional offset. This will
     * completely paint the square covered by the tile, replacing any existing
     * contents.
     *
     * @param tile The tile to render.
     * @param image The image to which to render the tile.
     * @param dx The horizontal offset at which to render the tile.
     * @param dy The vertical offset at which to render the tile.
     */
    /**
     * Whether complete tiles may be rendered by the native viewport renderer, which falls back to Java for anything it
     * does not support. It is used unless {@code welt.native.viewport} or the general native rendering switch
     * {@code wp.native.render} is explicitly set to {@code false}.
     */
    static boolean isNativeViewportEnabled() {
        return (! "false".equalsIgnoreCase(System.getProperty("welt.native.viewport")))
                && (! "false".equalsIgnoreCase(System.getProperty(Native.RENDER_KEY)));
    }

    public void renderTile(Tile tile, Image image, int dx, int dy) {
        // TODO this deadlocks background painting. Find out why:
//        synchronized (tile) {

        final int tileX = tile.getX(), tileY = tile.getY();
        final boolean viewportCandidate = colourScheme == ColourScheme.DEFAULT && !hiddenLayers.contains(TERRAIN_AS_LAYER)
                && isNativeViewportEnabled() && NativeLoader.areSlicesAvailable();
        // An intersection is rendered natively when it can be described to the WVR frame; otherwise Java renders it
        ViewportRenderAccess.Intersection intersection = null;
        boolean nativeIntersection = !renderCeilingIntersection && !renderTunnelRoofIntersection;
        if (viewportCandidate && !nativeIntersection && ((zoom == 0) || ((zoom >= -7) && (zoom < 0)))) {
            final int prepared = prepareIntersection(tileX, tileY);
            nativeIntersection = prepared != INTERSECTION_UNSUPPORTED;
            intersection = (prepared == INTERSECTION_PREPARED) ? viewportIntersection : null;
        }
        final boolean compactViewport = zoom >= -7 && zoom < 0 && nativeIntersection && viewportCandidate
                && tile.getX() >= -(1 << 24) && tile.getX() < (1 << 24) && tile.getY() >= -(1 << 24) && tile.getY() < (1 << 24);
        if (!compactViewport) tile.copyRenderDataTo(floatHeightCache, intHeightCache, intFluidHeightCache, terrainOrdinalCache);

        final boolean bottomless, topLayersRelativeToTerrain;
        final long seed;
        if (tileProvider instanceof Dimension) {
            final Dimension dim = (Dimension) tileProvider;
            bottomless = dim.isBottomless();
            topLayersRelativeToTerrain = dim.getTopLayerAnchor() == Dimension.LayerAnchor.TERRAIN;
            seed = dim.getSeed();
        } else {
            bottomless = false;
            topLayersRelativeToTerrain = false;
            seed = 0L;
        }

        // Biome defaults to 255 (no overlay); only stored biome data belongs in this per-pixel list.
        final List<Layer> tileLayers = tile.getLayers();
        final List<Layer> layerList = new ArrayList<>(tileLayers);
        layerList.removeAll(hiddenLayers);
        final boolean hideTerrain = hiddenLayers.contains(TERRAIN_AS_LAYER);
        final boolean hideFluids = hiddenLayers.contains(FLUIDS_AS_LAYER);
        if (hiddenLayers.contains(ALL_TUNNELS_AS_LAYER)) {
            layerList.removeIf(layer -> layer instanceof TunnelLayer);
        }
        final boolean _void = layerList.contains(org.pepsoft.worldpainter.layers.Void.INSTANCE), notAllBlocksPresent = layerList.contains(NotPresent.INSTANCE) || layerList.contains(NotPresentBlock.INSTANCE);
        if (hideAllLayers) {
            layerList.clear();
        } else {
            layerList.removeIf(layer -> (layer instanceof Void) || (layer instanceof NotPresent) || (layer instanceof NotPresentBlock));
        }
        final Layer[] layers = layerList.toArray(new Layer[layerList.size()]);
        final LayerRenderer[] renderers = new LayerRenderer[layers.length];
        for (int i = 0; i < layers.length; i++) {
            renderers[i] = getRenderer(layers[i]);
        }
        if ((zoom == 0 || compactViewport) && !hideTerrain && nativeIntersection && viewportCandidate) {
            if (viewportRenderAccess == null) viewportRenderAccess = new ViewportRenderAccess(platform);
            if (viewportRenderAccess.render(tile, tileProvider, layers, renderers, floatHeightCache, intHeightCache, intFluidHeightCache,
                    terrainOrdinalCache, contourLines, contourSeparation, lightOrigin.ordinal(), hideFluids, bottomless,
                    _void, notAllBlocksPresent, !hideFluids && tileLayers.contains(FloodWithLava.INSTANCE),
                    waterColour, lavaColour, bedrockColour, voidColour, notPresentColour, renderBuffer, -zoom, intersection)) {
                if (!copyRenderBufferToArgbImage(image, dx, dy)) {
                    Graphics2D graphics = (Graphics2D) image.getGraphics();
                    try {
                        graphics.setComposite(AlphaComposite.Src);
                        if (zoom == 0) graphics.drawImage(bufferedImage, dx, dy, null);
                        else {
                            int size = 128 >> -zoom;
                            graphics.drawImage(bufferedImage, dx, dy, dx + size, dy + size, 0, 0, size, size, null);
                        }
                    }
                    finally { graphics.dispose(); }
                }
                return;
            }
        }
        if (compactViewport) tile.copyRenderDataTo(floatHeightCache, intHeightCache, intFluidHeightCache, terrainOrdinalCache);

        // Determine which coordinates, if any, have heights which would intersect with the opposite tile, if any
        boolean noOpposites = true;
        if (tileProvider instanceof Dimension) {
            final Dimension dim = (Dimension) tileProvider, oppositeDim = (Dimension) relatedTileProvider;
            if (renderCeilingIntersection) {
                final int reflectionPoint = (dim.getAnchor().invert ? dim.getCeilingHeight() : oppositeDim.getCeilingHeight()) + oppositeDim.getMinHeight();
                final Tile relatedTile = oppositeDim.getTile(tile.getX(), tile.getY());
                if (relatedTile != null) {
                    Arrays.fill(oppositesOverlap, false);
                    for (int x = 0; x < TILE_SIZE; x++) {
                        for (int y = 0; y < TILE_SIZE; y++) {
                            if ((reflectionPoint - relatedTile.getIntHeight(x, y)) <= intHeightCache[x | (y << TILE_SIZE_BITS)]) {
                                oppositesOverlap[x | (y << TILE_SIZE_BITS)] = true;
                                noOpposites = false;
                            }
                        }
                    }
                }
            } else if (renderTunnelRoofIntersection) {
                final Dimension detailDimension = (Dimension) relatedTileProvider;
                final int minZ = detailDimension.getMinHeight() + (detailDimension.isBottomless() ? 0 : 1);
                final int maxZ = detailDimension.getMaxHeight() - 1;
                Arrays.fill(oppositesOverlap, false);
                for (int x = 0; x < TILE_SIZE; x++) {
                    for (int y = 0; y < TILE_SIZE; y++) {
                        final int worldX = (tileX << TILE_SIZE_BITS) | x, worldY = (tileY << TILE_SIZE_BITS) | y;
                        final int terrainHeight = detailDimension.getIntHeightAt(worldX, worldY);
                        final int tunnelFloorLevel = tunnelLayerHelper.calculateFloorLevel(worldX, worldY, terrainHeight, minZ, maxZ);
                        if (intHeightCache[x | (y << TILE_SIZE_BITS)] >= tunnelLayerHelper.calculateRoofLevel(worldX, worldY, terrainHeight, minZ, maxZ, tunnelFloorLevel)) {
                            oppositesOverlap[x | (y << TILE_SIZE_BITS)] = true;
                            noOpposites = false;
                        }
                    }
                }
            }
        }
        layerValueSnapshot.prepare(tile, layers, _void, notAllBlocksPresent,
                (!hideFluids) && tileLayers.contains(FloodWithLava.INSTANCE));

        final int scale = 1 << -zoom;
        final boolean nativeShading = (zoom == 0) && Native.isRenderEnabled()
                && NativeLoader.areSlicesAvailable();
        if (nativeShading && (renderShadeAmounts == null)) {
            renderShadeAmounts = new int[TILE_SIZE * TILE_SIZE];
        }
        Graphics2D g2 = null;
        try {
            if (zoom == 0) {
                for (int x = 0; x < TILE_SIZE; x++) {
                    for (int y = 0; y < TILE_SIZE; y++) {
                        final int worldX = (tileX << TILE_SIZE_BITS) | x, worldY = (tileY << TILE_SIZE_BITS) | y;
                        if (notAllBlocksPresent && (layerValueSnapshot.bitValue(
                                layerValueSnapshot.notPresentLayerIndex, x, y)
                                || layerValueSnapshot.bitValue(layerValueSnapshot.notPresentBlockLayerIndex, x, y))) {
                            final int offset = x | (y << TILE_SIZE_BITS);
                            renderBuffer[offset] = notPresentColour;
                            if (nativeShading) storeShadeAmounts(offset, 256, 256);
                        } else if ((! noOpposites) && oppositesOverlap[x | (y << TILE_SIZE_BITS)] && CEILING_PATTERN[x & 0x7][y & 0x7]) {
                            final int offset = x | (y << TILE_SIZE_BITS);
                            renderBuffer[offset] = 0xff000000;
                            if (nativeShading) storeShadeAmounts(offset, 256, 256);
                        } else if (_void && layerValueSnapshot.bitValue(
                                layerValueSnapshot.voidLayerIndex, x, y)) {
                            final int offset = x | (y << TILE_SIZE_BITS);
                            renderBuffer[offset] = voidColour;
                            if (nativeShading) storeShadeAmounts(offset, 256, 256);
                            // TODO still render ReadOnly, and layers which might still be exported over Void
                        } else {
                            int colour = getPixelColour(tile, worldX, worldY, layers, renderers,
                                    layerValueSnapshot, contourLines, hideTerrain, hideFluids,
                                    bottomless, topLayersRelativeToTerrain, seed);
                            final int offset = x + y * TILE_SIZE;
                            if (nativeShading) {
                                final int terrainAmount = getTerrainBrightenAmount();
                                final int fluidAmount = (intFluidHeightCache[offset] > intHeightCache[offset])
                                        ? getFluidBrightenAmount() : 256;
                                storeShadeAmounts(offset, terrainAmount, fluidAmount);
                                renderBuffer[offset] = 0xff000000 | colour;
                            } else {
                                colour = ColourUtils.multiply(colour, getTerrainBrightenAmount());
                                if (intFluidHeightCache[offset] > intHeightCache[offset]) {
                                    colour = ColourUtils.multiply(colour, getFluidBrightenAmount());
                                }
                                renderBuffer[offset] = 0xff000000 | colour;
                            }
                        }
                    }
                }

                if (nativeShading) {
                    final boolean shaded = (renderShadeAmountsExact != null)
                            ? NativeSlices.shadeColours(renderBuffer, renderShadeAmountsExact)
                            : NativeSlices.shadeColoursCompact(renderBuffer, renderShadeAmounts);
                    if (!shaded) {
                        if (renderShadeAmountsExact != null) {
                            applyJavaShadingExact();
                        } else {
                            applyJavaShadingCompact();
                        }
                    }
                }

                if (!copyRenderBufferToArgbImage(image, dx, dy)) {
                    g2 = (Graphics2D) image.getGraphics();
                    g2.setComposite(AlphaComposite.Src);
                    g2.drawImage(bufferedImage, dx, dy, null);
                }
            } else {
                final int tileSize = TILE_SIZE / scale;
                for (int x = 0; x < TILE_SIZE; x += scale) {
                    for (int y = 0; y < TILE_SIZE; y += scale) {
                        final int worldX = (tileX << TILE_SIZE_BITS) | x, worldY = (tileY << TILE_SIZE_BITS) | y;
                        if (notAllBlocksPresent && (layerValueSnapshot.bitValue(
                                layerValueSnapshot.notPresentLayerIndex, x, y)
                                || layerValueSnapshot.bitValue(layerValueSnapshot.notPresentBlockLayerIndex, x, y))) {
                            renderBuffer[x / scale + y * tileSize] = notPresentColour;
                        } else if ((! noOpposites) && oppositesOverlap[x | (y << TILE_SIZE_BITS)]) {
                            renderBuffer[x / scale + y * tileSize] = 0xff000000;
                        } else if (_void && layerValueSnapshot.bitValue(
                                layerValueSnapshot.voidLayerIndex, x, y)) {
                            renderBuffer[x / scale + y * tileSize] = voidColour;
                        } else {
                            int colour = getPixelColour(tile, worldX, worldY, layers, renderers,
                                    layerValueSnapshot, contourLines, hideTerrain, hideFluids,
                                    bottomless, topLayersRelativeToTerrain, seed);
                            colour = ColourUtils.multiply(colour, getTerrainBrightenAmount());
                            final int offset = x + y * TILE_SIZE;
                            if (intFluidHeightCache[offset] > intHeightCache[offset]) {
                                colour = ColourUtils.multiply(colour, getFluidBrightenAmount());
                            }
                            renderBuffer[x / scale + y * tileSize] = 0xff000000 | colour;
                        }
                    }
                }

                g2 = (Graphics2D) image.getGraphics();
                g2.setComposite(AlphaComposite.Src);
                g2.drawImage(bufferedImage, dx, dy, dx + tileSize, dy + tileSize, 0, 0, tileSize, tileSize, null);
            }
        } finally {
            if (g2 != null) {
                g2.dispose();
            }
        }
//        }
    }

    /**
     * Describe this tile's intersection for the native viewport frame, with the same inputs as the Java mask below:
     * the linked tile's rounded heights and the settings read at this moment.
     *
     * @return {@link #INTERSECTION_PREPARED}, {@link #INTERSECTION_NONE} if Java would find no intersection at all
     * (no opposite tile), or {@link #INTERSECTION_UNSUPPORTED} if Java must render the tile.
     */
    private int prepareIntersection(int tileX, int tileY) {
        if (!(tileProvider instanceof Dimension) || !(relatedTileProvider instanceof Dimension)) {
            return INTERSECTION_UNSUPPORTED;
        }
        final Dimension dim = (Dimension) tileProvider, relatedDim = (Dimension) relatedTileProvider;
        final Tile relatedTile = relatedDim.getTile(tileX, tileY);
        if ((relatedTile != null) && (relatedTile.getClass() != Tile.class)) {
            return INTERSECTION_UNSUPPORTED;
        }
        if (viewportIntersection == null) {
            viewportIntersection = new ViewportRenderAccess.Intersection();
        }
        if (renderCeilingIntersection) {
            if (relatedTile == null) {
                return INTERSECTION_NONE;
            }
            viewportIntersection.ceiling((dim.getAnchor().invert ? dim.getCeilingHeight() : relatedDim.getCeilingHeight()) + relatedDim.getMinHeight());
        } else {
            // The helper reads the roof settings from the layer for every cell; its roof noise was fixed at construction
            final int roofMode;
            switch (roofTunnelLayer.getRoofMode()) {
                case CONSTANT_DEPTH -> roofMode = 0;
                case FIXED_HEIGHT -> roofMode = 1;
                case INVERTED_DEPTH -> roofMode = 2;
                default -> {
                    return INTERSECTION_UNSUPPORTED;
                }
            }
            viewportIntersection.tunnelRoof(roofMode, roofTunnelLayer.getRoofLevel(), roofTunnelLayer.getRoofMin(), roofTunnelLayer.getRoofMax(),
                    relatedDim.getMinHeight() + (relatedDim.isBottomless() ? 0 : 1), relatedDim.getMaxHeight() - 1);
            if (roofNoise != null) {
                if ((roofNoise.octaves() < 1) || (roofNoise.octaves() > 10)) {
                    return INTERSECTION_UNSUPPORTED;
                }
                viewportIntersection.noise(roofNoise.height(), roofNoise.scale(), roofNoise.octaves(), roofNoise.effectiveSeed(), roofNoise.offset());
            }
        }
        if (relatedTile != null) {
            relatedTile.copyQuantisedHeights(viewportIntersection.linkedHeights);
        } else {
            // Dimension.getIntHeightAt() of a missing detail tile
            Arrays.fill(viewportIntersection.linkedHeights, Integer.MIN_VALUE);
        }
        return INTERSECTION_PREPARED;
    }

    private boolean copyRenderBufferToArgbImage(Image image, int dx, int dy) {
        if (!(image instanceof BufferedImage) || (zoom != 0)) {
            return false;
        }
        final BufferedImage destination = (BufferedImage) image;
        final int imageWidth = destination.getWidth();
        final int imageHeight = destination.getHeight();
        if ((destination.getType() != BufferedImage.TYPE_INT_ARGB)
                || (dx < 0) || (dy < 0)
                || (dx > imageWidth - TILE_SIZE) || (dy > imageHeight - TILE_SIZE)
                || !destination.getColorModel().equals(bufferedImage.getColorModel())) {
            return false;
        }
        final WritableRaster raster = destination.getRaster();
        if ((raster.getMinX() != 0) || (raster.getMinY() != 0)
                || (raster.getSampleModelTranslateX() != 0)
                || (raster.getSampleModelTranslateY() != 0)
                || !(raster.getDataBuffer() instanceof DataBufferInt)
                || !(raster.getSampleModel() instanceof SinglePixelPackedSampleModel)) {
            return false;
        }
        final DataBufferInt dataBuffer = (DataBufferInt) raster.getDataBuffer();
        final SinglePixelPackedSampleModel sampleModel = (SinglePixelPackedSampleModel) raster.getSampleModel();
        final int scanlineStride = sampleModel.getScanlineStride();
        final SinglePixelPackedSampleModel sourceSampleModel =
                (SinglePixelPackedSampleModel) bufferedImage.getRaster().getSampleModel();
        if ((dataBuffer.getNumBanks() != 1) || (scanlineStride != imageWidth)
                || !Arrays.equals(sampleModel.getBitMasks(), sourceSampleModel.getBitMasks())) {
            return false;
        }
        final int[] pixels = dataBuffer.getData();
        final long firstPixel = (long) dataBuffer.getOffset() + (long) dy * scanlineStride + dx;
        final long lastPixel = firstPixel + (long) (TILE_SIZE - 1) * scanlineStride + TILE_SIZE;
        if ((firstPixel < 0) || (lastPixel > pixels.length)) {
            return false;
        }
        for (int row = 0; row < TILE_SIZE; row++) {
            System.arraycopy(renderBuffer, row * TILE_SIZE, pixels,
                    (int) firstPixel + row * scanlineStride, TILE_SIZE);
        }
        return true;
    }

    /**
     * Determine the brighten amount. This method assumes that the
     * {@link #deltas} array has been filled by a previous call to
     * {@link #getPixelColour}.
     * 
     * @return The amount by which to brighten the pixel for the specified
     * block, out of 256; values below 256 darkening the pixel; values above
     * brightening it and 256 resulting in no change.
     */
    private int getTerrainBrightenAmount() {
        return getBrightenAmount(deltas);
    }

    /**
     * Determine the brighten amount for fluid. This method assumes that the
     * {@link #deltas} array has been filled by a previous call to
     * {@link #getPixelColour}.
     *
     * @return The amount by which to brighten the pixel for the specified
     * block, out of 256; values below 256 darkening the pixel; values above
     * brightening it and 256 resulting in no change.
     */
    private int getFluidBrightenAmount() {
        return getBrightenAmount(fluidDeltas);
    }

    private int getBrightenAmount(int[][] deltas) {
        switch (lightOrigin) {
            case NORTHWEST:
                return Math.max(0, ((deltas[2][1] - deltas[0][1] + deltas[1][2] - deltas[1][0]) << 5) + 256);
            case NORTHEAST:
                return Math.max(0, ((deltas[0][1] - deltas[2][1] + deltas[1][2] - deltas[1][0]) << 5) + 256);
            case SOUTHEAST:
                return Math.max(0, ((deltas[0][1] - deltas[2][1] + deltas[1][0] - deltas[1][2]) << 5) + 256);
            case SOUTHWEST:
                return Math.max(0, ((deltas[2][1] - deltas[0][1] + deltas[1][0] - deltas[1][2]) << 5) + 256);
            case ABOVE:
                return 256;
            default:
                throw new InternalError();
        }
    }

    private void applyJavaShadingExact() {
        for (int index = 0; index < renderBuffer.length; index++) {
            final long packed = renderShadeAmountsExact[index];
            final int terrainAmount = (int) packed;
            final int fluidAmount = (int) (packed >>> 32);
            if (terrainAmount == 256 && fluidAmount == 256) {
                continue;
            }
            final int alpha = renderBuffer[index] & 0xff000000;
            int colour = ColourUtils.multiply(renderBuffer[index], terrainAmount);
            colour = ColourUtils.multiply(colour, fluidAmount);
            renderBuffer[index] = colour | alpha;
        }
    }

    private void applyJavaShadingCompact() {
        for (int index = 0; index < renderBuffer.length; index++) {
            final int packed = renderShadeAmounts[index];
            final int terrainAmount = packed & 0xffff;
            final int fluidAmount = packed >>> 16;
            if (terrainAmount == 256 && fluidAmount == 256) {
                continue;
            }
            final int alpha = renderBuffer[index] & 0xff000000;
            int colour = ColourUtils.multiply(renderBuffer[index], terrainAmount);
            colour = ColourUtils.multiply(colour, fluidAmount);
            renderBuffer[index] = colour | alpha;
        }
    }

    private void storeShadeAmounts(int index, int terrainAmount, int fluidAmount) {
        if ((terrainAmount < 0 || terrainAmount > 0xffff
                || fluidAmount < 0 || fluidAmount > 0xffff)
                && (renderShadeAmountsExact == null)) {
            final long[] exactAmounts = new long[renderShadeAmounts.length];
            final int currentX = index & (TILE_SIZE - 1);
            final int currentY = index >>> TILE_SIZE_BITS;
            for (int previous = 0; previous < renderShadeAmounts.length; previous++) {
                final int previousX = previous & (TILE_SIZE - 1);
                final int previousY = previous >>> TILE_SIZE_BITS;
                if ((previousX < currentX) || ((previousX == currentX) && (previousY < currentY))) {
                    final int packed = renderShadeAmounts[previous];
                    exactAmounts[previous] = packShadeAmounts(packed & 0xffff, packed >>> 16);
                }
            }
            renderShadeAmountsExact = exactAmounts;
        }
        renderShadeAmounts[index] = (fluidAmount << 16) | (terrainAmount & 0xffff);
        if (renderShadeAmountsExact != null) {
            renderShadeAmountsExact[index] = packShadeAmounts(terrainAmount, fluidAmount);
        }
    }

    private static long packShadeAmounts(int terrainAmount, int fluidAmount) {
        return ((long) fluidAmount << 32) | (terrainAmount & 0xffffffffL);
    }

    public LightOrigin getLightOrigin() {
        return lightOrigin;
    }
    
    public void setLightOrigin(LightOrigin lightOrigin) {
        if (lightOrigin == null) {
            throw new NullPointerException();
        }
        this.lightOrigin = lightOrigin;
    }

    private int getPixelColour(Tile tile, int worldX, int worldY, Layer[] layers,
                               LayerRenderer[] renderers, TileLayerSnapshot layerValueSnapshot,
                               boolean contourLines, boolean hideTerrain, boolean hideFluids,
                               boolean bottomless, boolean topLayersRelativeToTerrain, long seed) {
        final int x = worldX & TILE_SIZE_MASK, y = worldY & TILE_SIZE_MASK;
        final int offset = x + y * TILE_SIZE;
        final int intHeight = intHeightCache[offset], minHeight = tile.getMinHeight();
        heights[1][0] = getNeighbourHeight(tile, x, y,  0, -1);
        deltas [1][0] = heights[1][0] - intHeight;
        heights[0][1] = getNeighbourHeight(tile, x, y, -1,  0);
        deltas [0][1] = heights[0][1] - intHeight;
        heights[2][1] = getNeighbourHeight(tile, x, y,  1,  0);
        deltas [2][1] = heights[2][1] - intHeight;
        heights[1][2] = getNeighbourHeight(tile, x, y,  0,  1);
        deltas [1][2] = heights[1][2] - intHeight;
        if (contourLines && ((intHeight % contourSeparation) == 0)
                && ((deltas[0][1] < 0)
                    || (deltas[2][1] < 0)
                    || (deltas[1][0] < 0)
                    || (deltas[1][2] < 0))) {
            return BLACK;
        }
        final int waterLevel = intFluidHeightCache[offset];
        // Fluid deltas are consumed only for pixels with fluid above terrain.
        if (waterLevel > intHeight) {
            fluidHeights[1][0] = getNeighbourFluidHeight(tile, x, y, 0, -1, waterLevel);
            fluidDeltas [1][0] = fluidHeights[1][0] - waterLevel;
            fluidHeights[0][1] = getNeighbourFluidHeight(tile, x, y, -1, 0, waterLevel);
            fluidDeltas [0][1] = fluidHeights[0][1] - waterLevel;
            fluidHeights[2][1] = getNeighbourFluidHeight(tile, x, y, 1, 0, waterLevel);
            fluidDeltas [2][1] = fluidHeights[2][1] - waterLevel;
            fluidHeights[1][2] = getNeighbourFluidHeight(tile, x, y, 0, 1, waterLevel);
            fluidDeltas [1][2] = fluidHeights[1][2] - waterLevel;
        }
        int colour;
        if ((! hideFluids) && (waterLevel > intHeight)) {
            if (layerValueSnapshot.bitValue(layerValueSnapshot.floodWithLavaLayerIndex, x, y)) {
                colour = lavaColour;
            } else {
                colour = waterColour;
            }
        } else if (! hideTerrain) {
            final float height = floatHeightCache[offset];
            if ((! bottomless) && (intHeight == minHeight)) {
                colour = bedrockColour;
            } else {
                Terrain terrain = TERRAIN_VALUES[terrainOrdinalCache[offset] & 0xff];
                if (topLayersRelativeToTerrain
                        && terrain.isCustom()) {
                    MixedMaterial mixedMaterial = Terrain.getCustomMaterial(terrain.getCustomTerrainIndex());
                    if (mixedMaterial.getMode() == MixedMaterial.Mode.LAYERED){
                        colour = terrain.getColour(seed, worldX, worldY, mixedMaterial.getPatternHeight() - 1, intHeight, platform, colourScheme);
                    } else {
                        colour = terrain.getColour(seed, worldX, worldY, height, intHeight, platform, colourScheme);
                    }
                } else {
                    colour = terrain.getColour(seed, worldX, worldY, height, intHeight, platform, colourScheme);
                }
            }
        } else {
            colour = (colourRamp != null) ? colourRamp.getColour(floatHeightCache[offset]) : LIGHT_GREY;
        }
        for (int i = 0; i < layers.length; i++) {
            final Layer layer = layers[i];
            switch (layer.getDataSize()) {
                case BIT:
                case BIT_PER_CHUNK:
                    if (hideFluids && (layer instanceof Frost) && (waterLevel > intHeightCache[offset])) {
                        continue;
                    }
                    boolean bitLayerValue = layerValueSnapshot.bitValue(i, x, y);
                    if (bitLayerValue) {
                        final BitLayerRenderer renderer = (BitLayerRenderer) renderers[i];
                        colour = renderer.getPixelColour(worldX, worldY, colour, true);
                    }
                    break;
                case NIBBLE:
                    int layerValue = layerValueSnapshot.numericValue(i, x, y);
                    if (layerValue > 0) {
                        final NibbleLayerRenderer renderer = (NibbleLayerRenderer) renderers[i];
                        colour = renderer.getPixelColour(worldX, worldY, colour, layerValue);
                    }
                    break;
                case BYTE:
                    final ByteLayerRenderer byteLayerRenderer = (ByteLayerRenderer) renderers[i];
                    colour = byteLayerRenderer.getPixelColour(worldX, worldY, colour,
                            layerValueSnapshot.numericValue(i, x, y));
                    break;
                default:
                    throw new UnsupportedOperationException("Don't know how to render " + layer.getClass().getSimpleName());
            }
        }
        return colour;
    }

    private int getNeighbourHeight(Tile tile, int x, int y, int dx, int dy) {
        x = x + dx;
        y = y + dy;
        if ((x >= 0) && (x < TILE_SIZE) && (y >= 0) && (y < TILE_SIZE)) {
            return intHeightCache[x + y * TILE_SIZE];
        } else {
            int tileDX = 0, tileDY = 0;
            if (x < 0) {
                tileDX = -1;
                x += TILE_SIZE;
            } else if (x >= TILE_SIZE) {
                tileDX = 1;
                x -= TILE_SIZE;
            }
            if (y < 0) {
                tileDY = -1;
                y += TILE_SIZE;
            } else if (y >= TILE_SIZE) {
                tileDY = 1;
                y -= TILE_SIZE;
            }
            Tile neighborTile = tileProvider.getTile(tile.getX() + tileDX, tile.getY() + tileDY);
            return (neighborTile != null) ? neighborTile.getIntHeight(x, y) : DEFAULT_WATER_LEVEL;
        }
    }

    private int getNeighbourFluidHeight(Tile tile, int x, int y, int dx, int dy, int defaultHeight) {
        x = x + dx;
        y = y + dy;
        if ((x >= 0) && (x < TILE_SIZE) && (y >= 0) && (y < TILE_SIZE)) {
            int offset = x + y * TILE_SIZE;
            return (intFluidHeightCache[offset] > intHeightCache[offset]) ? intFluidHeightCache[offset] : defaultHeight;
        } else {
            int tileDX = 0, tileDY = 0;
            if (x < 0) {
                tileDX = -1;
                x += TILE_SIZE;
            } else if (x >= TILE_SIZE) {
                tileDX = 1;
                x -= TILE_SIZE;
            }
            if (y < 0) {
                tileDY = -1;
                y += TILE_SIZE;
            } else if (y >= TILE_SIZE) {
                tileDY = 1;
                y -= TILE_SIZE;
            }
            Tile neighborTile = tileProvider.getTile(tile.getX() + tileDX, tile.getY() + tileDY);
            if (neighborTile != null) {
                int waterLevel = neighborTile.getWaterLevel(x, y);
                return (waterLevel > neighborTile.getIntHeight(x, y)) ? waterLevel : defaultHeight;
            } else {
                return defaultHeight;
            }
        }
    }

    private LayerRenderer getRenderer(Layer layer) {
        return rendererCache.computeIfAbsent(layer, k -> {
            final LayerRenderer renderer;
            if (layer instanceof Biome) {
                if (biomeRenderer == null) {
                    biomeRenderer = new BiomeRenderer(customBiomeManager, colourScheme);
                }
                renderer = biomeRenderer;
            } else {
                renderer = layer.getRenderer();
            }
            if (renderer instanceof ColourSchemeRenderer) {
                ((ColourSchemeRenderer) renderer).setColourScheme(colourScheme);
            }
            if ((renderer instanceof DimensionAwareRenderer) && (tileProvider instanceof Dimension)) {
                ((DimensionAwareRenderer) renderer).setDimension((Dimension) tileProvider);
            }
            return renderer;
        });
    }

    private static final Terrain[] TERRAIN_VALUES = Terrain.values();

    private final Set<Layer> hiddenLayers = new HashSet<>(Collections.singletonList(FloodWithLava.INSTANCE));
    private final int[] intHeightCache = new int[TILE_SIZE * TILE_SIZE], intFluidHeightCache = new int[TILE_SIZE * TILE_SIZE];
    private final byte[] terrainOrdinalCache = new byte[TILE_SIZE * TILE_SIZE];
    private int[] renderShadeAmounts;
    private long[] renderShadeAmountsExact;
    private final float[] floatHeightCache = new float[TILE_SIZE * TILE_SIZE];
    private final BufferedImage bufferedImage;
    private final int[] renderBuffer;
    private final TileLayerSnapshot layerValueSnapshot = new TileLayerSnapshot();
    private ViewportRenderAccess viewportRenderAccess;
    private ViewportRenderAccess.Intersection viewportIntersection;
    /** Diagnostics for complete-render parity and performance measurements. */
    public long completedNativeViewportTiles() { return viewportRenderAccess == null ? 0L : viewportRenderAccess.completed; }
    private final int[][] heights = new int[3][3], deltas = new int[3][3], fluidHeights = new int[3][3], fluidDeltas = new int[3][3];
    private final boolean[] oppositesOverlap = new boolean[TILE_SIZE * TILE_SIZE];
    private final int zoom, waterColour, lavaColour, bedrockColour, notPresentColour, voidColour;;
    private final Platform platform;
    private final TileProvider tileProvider, relatedTileProvider;
    private final boolean renderCeilingIntersection, renderTunnelRoofIntersection;
    private final TunnelLayerHelper tunnelLayerHelper;
    private final TunnelLayer roofTunnelLayer;
    private final TunnelLayerHelper.RoofNoise roofNoise;
    private final ColourRamp colourRamp;
    private BiomeRenderer biomeRenderer;
    private final CustomBiomeManager customBiomeManager;
    private final ColourScheme colourScheme;
    private final Map<Layer, LayerRenderer> rendererCache = new HashMap<>();
    private boolean contourLines = true, hideAllLayers;
    private int contourSeparation = 10;
    private LightOrigin lightOrigin = LightOrigin.NORTHWEST;

    public static final Layer TERRAIN_AS_LAYER = new Layer("org.pepsoft.synthetic.Terrain", "Terrain", "The terrain type of the surface", Layer.DataSize.NONE, false, 0) {
        @Override
        public BufferedImage getIcon() {
            return ICON;
        }

        private final BufferedImage ICON = IconUtils.scaleIcon(IconUtils.loadScaledImage("org/pepsoft/worldpainter/resources/terrain.png"), 16);
    };
    public static final Layer FLUIDS_AS_LAYER = new Layer("org.pepsoft.synthetic.Fluids", "Water/Lava", "Areas flooded with water or lava", Layer.DataSize.NONE, false, 0) {
        @Override
        public BufferedImage getIcon() {
            return ICON;
        }

        private final BufferedImage ICON = IconUtils.loadScaledImage("org/pepsoft/worldpainter/resources/fluids.png");
    };
    public static final Layer ALL_TUNNELS_AS_LAYER = new Layer("org.pepsoft.synthetic.Tunnels", "Cave/Tunnel Layers", "All Custom Cave/Tunnel Layers", Layer.DataSize.NONE, false, 0) {
        @Override
        public BufferedImage getIcon() {
            return ICON;
        }

        private final BufferedImage ICON = IconUtils.loadScaledImage("org/pepsoft/worldpainter/resources/tunnels.png");
    };

    private static final int BLACK = 0x000000, LIGHT_GREY = 0xD0D0D0;
    private static final int INTERSECTION_UNSUPPORTED = 0, INTERSECTION_NONE = 1, INTERSECTION_PREPARED = 2;
    private static final boolean[][] CEILING_PATTERN = {
            { true,  true, false, false,  true,  true, false, false},
            {false,  true,  true,  true,  true, false, false, false},
            {false, false,  true,  true, false, false, false, false},
            {false,  true,  true,  true,  true, false, false, false},
            { true,  true, false, false,  true,  true, false, false},
            { true, false, false, false, false,  true,  true,  true},
            {false, false, false, false, false, false,  true,  true},
            { true, false, false, false, false,  true,  true,  true}};
    private static final org.slf4j.Logger logger = org.slf4j.LoggerFactory.getLogger(TileRenderer.class);

    public enum LightOrigin {
        NORTHWEST {
            @Override
            public LightOrigin left() {
                return ABOVE;
            }

            @Override
            public LightOrigin right() {
                return NORTHEAST;
            }
        },
        NORTHEAST {
            @Override
            public LightOrigin left() {
                return NORTHWEST;
            }

            @Override
            public LightOrigin right() {
                return SOUTHEAST;
            }
        },
        SOUTHEAST{
            @Override
            public LightOrigin left() {
                return NORTHEAST;
            }

            @Override
            public LightOrigin right() {
                return SOUTHWEST;
            }
        },
        SOUTHWEST{
            @Override
            public LightOrigin left() {
                return SOUTHEAST;
            }

            @Override
            public LightOrigin right() {
                return ABOVE;
            }
        },
        ABOVE{
            @Override
            public LightOrigin left() {
                return SOUTHWEST;
            }

            @Override
            public LightOrigin right() {
                return NORTHWEST;
            }
        };

        public abstract LightOrigin left();
        
        public abstract LightOrigin right();
    }
}

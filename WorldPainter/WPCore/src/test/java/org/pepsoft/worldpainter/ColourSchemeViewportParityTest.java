package org.pepsoft.worldpainter;

import org.junit.Test;
import org.pepsoft.minecraft.Material;
import org.pepsoft.worldpainter.biomeschemes.CustomBiomeManager;
import org.pepsoft.worldpainter.nativeapi.Native;
import org.pepsoft.worldpainter.nativeapi.NativeLoader;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;

import static org.junit.Assert.*;

/**
 * Checks that the native viewport renderer draws with the colour scheme of the renderer, as the editor uses one other
 * than the default (a Dynmap scheme), exactly as Java draws, for the layers and fluids of the general fixture and for
 * the terrains that pick their material by noise.
 */
public class ColourSchemeViewportParityTest {
    @Test
    public void otherColourSchemesAreDrawnNativelyAsInJava() {
        final boolean loaded = NativeLoader.areSlicesAvailable();
        if (Boolean.getBoolean("welt.test.requireCustomViewport")) {
            assertTrue("Release JNI renderer required", loaded);
        }
        org.junit.Assume.assumeTrue(loaded);
        final String gen = System.getProperty(Native.GEN_KEY), render = System.getProperty(Native.RENDER_KEY),
                viewport = System.getProperty("welt.native.viewport");
        System.setProperty(Native.GEN_KEY, "false");
        System.setProperty("welt.native.viewport", "true");
        try {
            for (Dimension dimension: new Dimension[] {ViewportRenderParityTest.fixture(true, false), NoiseTerrainViewportParityTest.fixture()}) {
                for (int zoom: new int[] {0, -1, -3}) {
                    final TileRenderer java = renderer(dimension, zoom), rust = renderer(dimension, zoom);
                    for (TileRenderer.LightOrigin light: new TileRenderer.LightOrigin[] {TileRenderer.LightOrigin.NORTHWEST, TileRenderer.LightOrigin.SOUTHEAST}) {
                        java.setLightOrigin(light);
                        rust.setLightOrigin(light);
                        final long before = rust.completedNativeViewportTiles();
                        final int[] expected = draw(dimension, java, false, zoom);
                        assertArrayEquals("zoom " + zoom + ", light " + light, expected, draw(dimension, rust, true, zoom));
                        assertEquals("zoom " + zoom + ", light " + light, before + dimension.getTiles().size(),
                                rust.completedNativeViewportTiles());
                        assertFalse("the scheme is not the default one", java.getColourScheme() == ColourScheme.DEFAULT);
                    }
                }
            }
        } finally {
            restore(Native.GEN_KEY, gen);
            restore(Native.RENDER_KEY, render);
            restore("welt.native.viewport", viewport);
        }
    }

    /** A colour per material drawn from its name and properties, unlike the default scheme. */
    private static final ColourScheme SCHEME = material -> (material.toString().hashCode() * 0x9E3779B1) & 0xffffff;

    private static TileRenderer renderer(Dimension dimension, int zoom) {
        return new TileRenderer(dimension, SCHEME, new CustomBiomeManager(), zoom, true, null);
    }

    private static int[] draw(Dimension dimension, TileRenderer renderer, boolean nativeMode, int zoom) {
        System.setProperty(Native.RENDER_KEY, Boolean.toString(nativeMode));
        final int size = 128 >> -zoom;
        final BufferedImage image = new BufferedImage(size * 2, size * 2, BufferedImage.TYPE_INT_ARGB);
        for (Tile tile: dimension.getTiles()) {
            renderer.renderTile(tile, image, (tile.getX() + 1) * size, (tile.getY() + 1) * size);
        }
        return ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
    }

    private static void restore(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }
}

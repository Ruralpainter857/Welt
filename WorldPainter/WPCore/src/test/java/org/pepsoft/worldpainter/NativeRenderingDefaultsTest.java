package org.pepsoft.worldpainter;

import org.junit.Test;
import org.pepsoft.worldpainter.biomeschemes.CustomBiomeManager;
import org.pepsoft.worldpainter.nativeapi.Native;
import org.pepsoft.worldpainter.nativeapi.NativeFeatures;
import org.pepsoft.worldpainter.nativeapi.NativeLoader;

import java.awt.image.BufferedImage;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/**
 * Checks that the native viewport renderer and the native 3D view are used when none of their switches is set, as in
 * the application, which sets none of them, and that {@code wp.native.render=false} still switches them off.
 */
public class NativeRenderingDefaultsTest {
    @Test
    public void nativeRenderingIsOnUnlessSwitchedOff() {
        assumeTrue(NativeLoader.areSlicesAvailable());
        final String gen = System.getProperty(Native.GEN_KEY), render = System.getProperty(Native.RENDER_KEY),
                viewport = System.getProperty(NativeFeatures.VIEWPORT), isometric = System.getProperty(NativeFeatures.ISOMETRIC);
        try {
            System.clearProperty(Native.RENDER_KEY);
            System.clearProperty(NativeFeatures.VIEWPORT);
            System.clearProperty(NativeFeatures.ISOMETRIC);
            final Dimension dimension = ViewportRenderParityTest.fixture(false, false);
            assertEquals(dimension.getTiles().size(), nativeTiles(dimension));
            assertTrue(IsometricRenderAccess.isEnabled());

            System.setProperty(Native.RENDER_KEY, "false");
            assertEquals(0, nativeTiles(dimension));
            assertFalse(IsometricRenderAccess.isEnabled());
        } finally {
            restore(Native.GEN_KEY, gen);
            restore(Native.RENDER_KEY, render);
            restore(NativeFeatures.VIEWPORT, viewport);
            restore(NativeFeatures.ISOMETRIC, isometric);
        }
    }

    /** The number of tiles of the dimension drawn natively by a new renderer. */
    private static long nativeTiles(Dimension dimension) {
        final TileRenderer renderer = new TileRenderer(dimension, ColourScheme.DEFAULT, new CustomBiomeManager(), 0, true, null);
        final BufferedImage image = new BufferedImage(256, 256, BufferedImage.TYPE_INT_ARGB);
        for (Tile tile: dimension.getTiles()) {
            renderer.renderTile(tile, image, (tile.getX() + 1) * 128, (tile.getY() + 1) * 128);
        }
        return renderer.completedNativeViewportTiles();
    }

    private static void restore(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }
}

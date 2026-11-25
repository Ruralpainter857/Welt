package org.pepsoft.worldpainter;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import org.junit.Test;
import org.pepsoft.worldpainter.biomeschemes.CustomBiomeManager;
import org.pepsoft.worldpainter.layers.tunnel.TunnelLayer;
import org.pepsoft.worldpainter.nativeapi.Native;
import org.pepsoft.worldpainter.nativeapi.NativeLoader;

import static org.junit.Assert.*;
import static org.pepsoft.worldpainter.layers.tunnel.TunnelLayer.Mode.*;

/**
 * Checks that tunnel layers, whose paint is mixed in more lightly where the tunnels stay below the surface, are drawn
 * by the native viewport renderer exactly as Java draws them, for each kind of floor and roof.
 */
public class TunnelViewportParityTest {
    @Test
    public void tunnelLayersMatchJavaAtEveryZoomAndLight() {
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
            final BufferedImage pattern = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < 16; y++) {
                for (int x = 0; x < 16; x++) {
                    pattern.setRGB(x, y, ((x + y) % 3 * 80 + 60 << 24) | ((x * 13) << 16) | ((y * 11) << 8) | 0x40);
                }
            }
            final Object[][] tunnels = {
                    // Floor mode, floor level, roof mode, roof level, paint
                    {CONSTANT_DEPTH, 10, CONSTANT_DEPTH, 3, new Color(0x7a3c1e)},
                    {FIXED_HEIGHT, 60, FIXED_HEIGHT, 66, new Color(0x2050a0)},
                    {INVERTED_DEPTH, 40, FIXED_HEIGHT_ABOVE_FLOOR, 30, pattern},
                    {FIXED_HEIGHT, 50, INVERTED_DEPTH, 64, new Color(0x40a040)}};
            for (Object[] settings: tunnels) {
                final Dimension dimension = ViewportRenderParityTest.fixture(false, false);
                final TunnelLayer layer = new TunnelLayer("Tunnels", TunnelLayer.LayerMode.CAVE, settings[4], dimension.getWorld().getPlatform());
                layer.setFloorMode((TunnelLayer.Mode) settings[0]);
                layer.setFloorLevel((Integer) settings[1]);
                layer.setRoofMode((TunnelLayer.Mode) settings[2]);
                layer.setRoofLevel((Integer) settings[3]);
                for (Tile tile: dimension.getTiles()) {
                    tile.inhibitEvents();
                    try {
                        for (int y = 0; y < 128; y++) {
                            for (int x = 0; x < 128; x++) {
                                tile.setBitLayerValue(layer, x, y, ((x / 8 + y / 12) % 3) != 0);
                            }
                        }
                    } finally {
                        tile.releaseEvents();
                    }
                }
                for (int zoom: new int[] {0, -1, -3}) {
                    final TileRenderer java = renderer(dimension, zoom), rust = renderer(dimension, zoom);
                    for (TileRenderer.LightOrigin light: TileRenderer.LightOrigin.values()) {
                        java.setLightOrigin(light);
                        rust.setLightOrigin(light);
                        final String context = settings[0] + "/" + settings[2] + " at zoom " + zoom + ", light " + light;
                        final long before = rust.completedNativeViewportTiles();
                        assertArrayEquals(context, draw(dimension, java, false, zoom), draw(dimension, rust, true, zoom));
                        assertEquals(context, before + dimension.getTiles().size(), rust.completedNativeViewportTiles());
                    }
                }
            }
        } finally {
            restore(Native.GEN_KEY, gen);
            restore(Native.RENDER_KEY, render);
            restore("welt.native.viewport", viewport);
        }
    }

    private static TileRenderer renderer(Dimension dimension, int zoom) {
        return new TileRenderer(dimension, ColourScheme.DEFAULT, new CustomBiomeManager(), zoom, true, null);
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

package org.pepsoft.worldpainter;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import org.junit.Test;
import org.pepsoft.worldpainter.biomeschemes.CustomBiomeManager;
import org.pepsoft.worldpainter.nativeapi.Native;
import org.pepsoft.worldpainter.nativeapi.NativeLoader;

import static org.junit.Assert.*;

/**
 * Checks that tiles with the stock terrains that pick their surface material by noise (the beach terrains, rock, the
 * stone mix, the netherlike terrain, the mesa, whose layers depend on the seed, and the resources terrain, whose
 * deposits depend on the height), and the dirt path, whose material depends on the platform, are drawn by the native
 * viewport renderer exactly as Java draws them.
 */
public class NoiseTerrainViewportParityTest {
    @Test
    public void noiseTerrainsMatchJavaAtEveryZoomAndLight() {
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
            final Dimension dimension = fixture();
            for (int zoom: new int[] {0, -1, -3, -7}) {
                final TileRenderer java = renderer(dimension, zoom), rust = renderer(dimension, zoom);
                for (TileRenderer.LightOrigin light: TileRenderer.LightOrigin.values()) {
                    java.setLightOrigin(light);
                    rust.setLightOrigin(light);
                    final long before = rust.completedNativeViewportTiles();
                    assertArrayEquals("zoom " + zoom + ", light " + light, draw(dimension, java, false, zoom),
                            draw(dimension, rust, true, zoom));
                    assertEquals("zoom " + zoom + ", light " + light, before + dimension.getTiles().size(),
                            rust.completedNativeViewportTiles());
                }
            }
        } finally {
            restore(Native.GEN_KEY, gen);
            restore(Native.RENDER_KEY, render);
            restore("welt.native.viewport", viewport);
        }
    }

    /** Four tiles of the noise terrains next to a plain one, dry, over a wide range of heights including below zero. */
    @SuppressWarnings("deprecation") // Terrain.SNOW, still found in old worlds
    private static Dimension fixture() {
        final Platform platform = DefaultPlugin.JAVA_ANVIL_1_19;
        final TileFactory factory = TileFactoryFactory.createFlatTileFactory(17L, Terrain.GRASS, platform.minZ,
                platform.standardMaxHeight, 62, 62, false, false);
        final Dimension dimension = new Dimension(new World2(platform, platform.minZ, platform.standardMaxHeight),
                "Surface", 4_224_455_121L, factory, Dimension.Anchor.NORMAL_DETAIL);
        final Terrain[] terrains = {Terrain.BEACHES, Terrain.BARE_BEACHES, Terrain.ROCK, Terrain.STONE_MIX,
                Terrain.NETHERLIKE, Terrain.MESA, Terrain.RESOURCES, Terrain.GRASS_PATH, Terrain.SNOW, Terrain.GRASS};
        for (int tileY = -1; tileY <= 0; tileY++) {
            for (int tileX = -1; tileX <= 0; tileX++) {
                final Tile tile = factory.createTile(tileX, tileY);
                tile.inhibitEvents();
                try {
                    for (int y = 0; y < 128; y++) {
                        for (int x = 0; x < 128; x++) {
                            tile.setHeight(x, y, -12 + ((x * 5 + y * 3 + tileX * 37) & 255) * 0.43f);
                            tile.setWaterLevel(x, y, platform.minZ);
                            tile.setTerrain(x, y, terrains[Math.floorMod(x / 24 + y / 40 + tileY * 3, terrains.length)]);
                        }
                    }
                } finally {
                    tile.releaseEvents();
                }
                dimension.addTile(tile);
            }
        }
        return dimension;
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

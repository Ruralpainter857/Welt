package org.pepsoft.worldpainter.platforms;

import org.junit.Test;
import org.pepsoft.minecraft.Material;
import org.pepsoft.minecraft.MC118AnvilChunk;
import org.pepsoft.util.Box;
import org.pepsoft.worldpainter.DefaultPlugin;
import org.pepsoft.worldpainter.WPContext;
import org.pepsoft.worldpainter.exporting.WorldRegion;
import org.pepsoft.worldpainter.objects.MinecraftWorldObject;
import org.pepsoft.worldpainter.plugins.WPPluginManager;

import java.util.Random;

import static org.junit.Assert.*;
import static org.pepsoft.minecraft.Constants.*;
import static org.pepsoft.minecraft.Material.*;
import static org.pepsoft.worldpainter.platforms.JavaExportSettings.FloatMode.*;

/**
 * Each family of block rules still applies to the blocks it is meant for, in the middle of terrain that no rule
 * touches, and chunks in the 1.18 format, whose blocks are classified by section palette, come out exactly as when
 * every column is examined block by block.
 */
public class Java1_15PostProcessorTest {
    @Test
    public void rulesApplyToTheBlocksTheyAreMeantFor() throws Exception {
        final Box volume = new Box(0, 32, 0, 32, 0, 128);
        final MinecraftWorldObject world = new MinecraftWorldObject("test", volume, 128, 62);
        for (int x = 0; x < 32; x++) {
            for (int y = 0; y < 32; y++) {
                for (int z = 0; z < 60; z++) {
                    world.setMaterialAt(x, y, z, STONE);
                }
            }
        }
        final Material grass = Material.get(MC_GRASS_BLOCK).withProperty(SNOWY, false), snowyGrass = grass.withProperty(SNOWY, true);
        final Material poppy = Material.get(MC_POPPY);
        final Material leaves = Material.get(MC_OAK_LEAVES).withProperty(PERSISTENT, false);
        // Covered grass becomes dirt
        world.setMaterialAt(1, 1, 60, grass);
        world.setMaterialAt(1, 1, 61, STONE);
        // Floating sand gets support, floating gravel drops
        world.setMaterialAt(2, 2, 64, SAND);
        world.setMaterialAt(3, 3, 64, GRAVEL);
        // Grass is snowy exactly when covered in snow
        world.setMaterialAt(4, 4, 60, grass);
        world.setMaterialAt(4, 4, 61, SNOW);
        world.setMaterialAt(5, 5, 60, snowyGrass);
        // Plants need the right block below them
        world.setMaterialAt(6, 6, 60, poppy);
        world.setMaterialAt(7, 7, 60, grass);
        world.setMaterialAt(7, 7, 61, poppy);
        world.setMaterialAt(8, 8, 60, Material.get(MC_LILY_PAD));
        // Half a double plant goes
        world.setMaterialAt(9, 9, 60, grass);
        world.setMaterialAt(9, 9, 61, Material.get(MC_TALL_GRASS).withProperty(HALF, "lower"));
        // Leaves become persistent
        world.setMaterialAt(10, 10, 60, leaves);
        // Fire floating in the air goes; fire next to a block stays
        world.setMaterialAt(11, 11, 64, FIRE);
        world.setMaterialAt(20, 20, 60, FIRE);
        // Water above a hole drops into it
        world.setMaterialAt(12, 12, 59, AIR);
        world.setMaterialAt(12, 12, 58, AIR);
        world.setMaterialAt(12, 12, 60, STATIONARY_WATER);

        final JavaExportSettings settings = new JavaExportSettings(DROP, DROP, SUPPORT, DROP, DROP, false, false,
                false, false, false, false, true, true);
        new Java1_15PostProcessor().postProcess(world, volume, settings, null);

        assertSame(DIRT, world.getMaterialAt(1, 1, 60));
        assertSame(SANDSTONE, world.getMaterialAt(2, 2, 64));
        assertSame(AIR, world.getMaterialAt(3, 3, 64));
        assertSame(GRAVEL, world.getMaterialAt(3, 3, 60));
        assertSame(snowyGrass, world.getMaterialAt(4, 4, 60));
        assertSame(grass, world.getMaterialAt(5, 5, 60));
        assertSame(AIR, world.getMaterialAt(6, 6, 60));
        assertSame(poppy, world.getMaterialAt(7, 7, 61));
        assertSame(AIR, world.getMaterialAt(8, 8, 60));
        assertSame(AIR, world.getMaterialAt(9, 9, 61));
        assertSame(leaves.withProperty(PERSISTENT, true), world.getMaterialAt(10, 10, 60));
        assertSame(AIR, world.getMaterialAt(11, 11, 64));
        assertSame(FIRE, world.getMaterialAt(20, 20, 60));
        assertTrue(world.getMaterialAt(12, 12, 58).isNamed(MC_WATER));
        assertTrue(world.getMaterialAt(12, 12, 59).isNamed(MC_WATER));
        // Terrain no rule applies to is left alone
        for (int x = 0; x < 32; x++) {
            for (int y = 0; y < 32; y++) {
                assertSame(STONE, world.getMaterialAt(x, y, 0));
            }
        }
    }

    @Test
    public void chunksClassifiedByPaletteMatchColumnsExaminedBlockByBlock() throws Exception {
        // A world region needs the platform providers
        if (WPPluginManager.getInstance() == null) {
            WPPluginManager.initialise(null, WPContext.INSTANCE);
        }
        final Material grass = Material.get(MC_GRASS_BLOCK).withProperty(SNOWY, false);
        final Material[] scattered = {SAND, GRAVEL, STATIONARY_WATER, STATIONARY_LAVA, AIR, AIR, AIR, grass,
                grass.withProperty(SNOWY, true), SNOW, Material.get(MC_POPPY), Material.get(MC_DEAD_BUSH),
                Material.get(MC_OAK_LEAVES).withProperty(PERSISTENT, false), FIRE, DIRT,
                Material.get(MC_TALL_GRASS).withProperty(HALF, "lower"), Material.get(MC_LILY_PAD)};
        for (long seed = 1; seed <= 4; seed++) {
            final Box volume = new Box(0, 32, 0, 32, 0, 160);
            // Chunks taller than their region cannot be classified by palette, so their columns are examined block
            // by block, in the same kind of world
            final WorldRegion columns = new WorldRegion(0, 0, 0, 160, DefaultPlugin.JAVA_ANVIL_1_20_5);
            final WorldRegion chunks = new WorldRegion(0, 0, 0, 160, DefaultPlugin.JAVA_ANVIL_1_20_5);
            for (int chunkX = 0; chunkX < 2; chunkX++) {
                for (int chunkZ = 0; chunkZ < 2; chunkZ++) {
                    columns.addChunk(new MC118AnvilChunk(chunkX, chunkZ, 0, 176));
                    chunks.addChunk(new MC118AnvilChunk(chunkX, chunkZ, 0, 160));
                }
            }
            final Random random = new Random(seed);
            for (int x = 0; x < 32; x++) {
                for (int y = 0; y < 32; y++) {
                    final int surface = 50 + random.nextInt(60);
                    for (int z = 0; z <= surface + 3; z++) {
                        final Material material;
                        if (z > surface) {
                            material = (random.nextInt(4) == 0) ? scattered[random.nextInt(scattered.length)] : AIR;
                        } else if ((random.nextInt(12) == 0) || (z == surface)) {
                            material = scattered[random.nextInt(scattered.length)];
                        } else {
                            material = STONE;
                        }
                        columns.setMaterialAt(x, y, z, material);
                        chunks.setMaterialAt(x, y, z, material);
                    }
                }
            }
            final JavaExportSettings settings = new JavaExportSettings(DROP, DROP, SUPPORT, DROP, DROP, true, true,
                    false, false, false, false, true, true);
            new Java1_15PostProcessor().postProcess(columns, volume, settings, null);
            new Java1_15PostProcessor().postProcess(chunks, volume, settings, null);
            for (int x = 0; x < 32; x++) {
                for (int y = 0; y < 32; y++) {
                    for (int z = 0; z < 160; z++) {
                        assertSame("seed " + seed + " at " + x + "," + y + "," + z, columns.getMaterialAt(x, y, z),
                                chunks.getMaterialAt(x, y, z));
                    }
                }
            }
        }
    }
}

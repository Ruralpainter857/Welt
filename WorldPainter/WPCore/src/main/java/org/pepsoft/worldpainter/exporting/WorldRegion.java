/*
 * To change this template, choose Tools | Templates
 * and open the template in the editor.
 */
package org.pepsoft.worldpainter.exporting;

import org.pepsoft.minecraft.*;
import org.pepsoft.util.mdc.MDCCapturingRuntimeException;
import org.pepsoft.worldpainter.Platform;
import org.pepsoft.worldpainter.plugins.BlockBasedPlatformProvider;
import org.pepsoft.worldpainter.plugins.PlatformManager;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.pepsoft.minecraft.Constants.BLK_AIR;

/**
 *
 * @author pepijn
 */
public class WorldRegion implements MinecraftWorld {
    public WorldRegion(int regionX, int regionZ, int minHeight, int maxHeight, Platform platform) {
        this.regionX = regionX;
        this.regionZ = regionZ;
        this.minHeight = minHeight;
        this.maxHeight = maxHeight;
        this.platform = platform;
    }
    
    public WorldRegion(File worldDir, int dimension, int regionX, int regionZ, int minHeight, int maxHeight, Platform platform) {
        this.regionX = regionX;
        this.regionZ = regionZ;
        this.minHeight = minHeight;
        this.maxHeight = maxHeight;
        this.platform = platform;
        int lowestX = (regionX << 5) - 1;
        int highestX = lowestX + 33;
        int lowestZ = (regionZ << 5) - 1;
        int highestZ = lowestZ + 33;
        ChunkStore chunkStore = PlatformManager.getInstance().getChunkStore(platform, worldDir, dimension);
        for (int x = lowestX; x <= highestX; x++) {
            for (int z = lowestZ; z <= highestZ; z++) {
                chunks[x - (regionX << 5) + 1][z - (regionZ << 5) + 1] = chunkStore.getChunkForEditing(x, z);
            }
        }
    }
    
    @Override
    public int getBlockTypeAt(int x, int y, int height) {
        if (height >= maxHeight) {
            return BLK_AIR;
        }
        Chunk chunk = getChunk(x >> 4, y >> 4);
        if (chunk != null) {
            return chunk.getBlockType(x & 0xf, height, y & 0xf);
        } else {
            return BLK_AIR;
        }
    }

    @Override
    public int getDataAt(int x, int y, int height) {
        if (height >= maxHeight) {
            return 0;
        }
        Chunk chunk = getChunk(x >> 4, y >> 4);
        if (chunk != null) {
            return chunk.getDataValue(x & 0xf, height, y & 0xf);
        } else {
            return 0;
        }
    }

    @Override
    public Material getMaterialAt(int x, int y, int height) {
        if (height >= maxHeight) {
            return Material.AIR;
        }
        Chunk chunk = getChunk(x >> 4, y >> 4);
        if (chunk != null) {
            return chunk.getMaterial(x & 0xf, height, y & 0xf);
        } else {
            return Material.AIR;
        }
    }

    @Override
    public void setBlockTypeAt(int x, int y, int height, int blockType) {
        if (height >= maxHeight) {
            // Fail silently
            return;
        }
        Chunk chunk = getChunkForEditing(x >> 4, y >> 4);
        if (chunk != null) {
            chunk.setBlockType(x & 0xf, height, y & 0xf, blockType);
        }
    }

    @Override
    public void setDataAt(int x, int y, int height, int data) {
        if (height >= maxHeight) {
            // Fail silently
            return;
        }
        Chunk chunk = getChunkForEditing(x >> 4, y >> 4);
        if (chunk != null) {
            chunk.setDataValue(x & 0xf, height, y & 0xf, data);
        }
    }

    @Override
    public void setMaterialAt(int x, int y, int height, Material material) {
        if (height >= maxHeight) {
            // Fail silently
            return;
        }
        Chunk chunk = getChunkForEditing(x >> 4, y >> 4);
        if (chunk != null) {
            chunk.setMaterial(x & 0xf, height, y & 0xf, material);
        }
    }

    @Override
    public int getMinHeight() {
        return minHeight;
    }

    @Override
    public int getMaxHeight() {
        return maxHeight;
    }

    @Override
    public void addEntity(double x, double y, double height, Entity entity) {
        Chunk chunk = getChunkForEditing((int) Math.floor(x) >> 4, (int) Math.floor(y) >> 4);
        if (chunk != null) {
            Entity clone = entity.clone();
            clone.setPos(new double[] {x, height, y});
            chunk.getEntities().add(clone);
        }
    }
    
    @Override
    public void addTileEntity(int x, int y, int height, TileEntity tileEntity) {
        Chunk chunk = getChunkForEditing(x >> 4, y >> 4);
        if (chunk != null) {
            TileEntity clone = (TileEntity) tileEntity.clone();
            clone.setX(x);
            clone.setY(height);
            clone.setZ(y);
            chunk.getTileEntities().add(clone);
        }
    }

    @Override
    public int getBlockLightLevel(int x, int y, int height) {
        if (height >= maxHeight) {
            return 0;
        }
        Chunk chunk = getChunk(x >> 4, y >> 4);
        if (chunk != null) {
            return chunk.getBlockLightLevel(x & 0xf, height, y & 0xf);
        } else {
            return 0;
        }
    }

    @Override
    public void setBlockLightLevel(int x, int y, int height, int blockLightLevel) {
        if (height >= maxHeight) {
            // Fail silently
            return;
        }
        Chunk chunk = getChunkForEditing(x >> 4, y >> 4);
        if (chunk != null) {
            chunk.setBlockLightLevel(x & 0xf, height, y & 0xf, blockLightLevel);
        }
    }

    @Override
    public int getSkyLightLevel(int x, int y, int height) {
        if (height >= maxHeight) {
            return 15;
        }
        Chunk chunk = getChunk(x >> 4, y >> 4);
        if (chunk != null) {
            return chunk.getSkyLightLevel(x & 0xf, height, y & 0xf);
        } else {
            return 0;
        }
    }

    @Override
    public void setSkyLightLevel(int x, int y, int height, int skyLightLevel) {
        if (height >= maxHeight) {
            // Fail silently
            return;
        }
        Chunk chunk = getChunkForEditing(x >> 4, y >> 4);
        if (chunk != null) {
            chunk.setSkyLightLevel(x & 0xf, height, y & 0xf, skyLightLevel);
        }
    }

    @Override
    public boolean isChunkPresent(int x, int z) {
        x -= regionX << 5;
        z -= regionZ << 5;
        if ((x < -1) || (x >= (CHUNKS_PER_SIDE + 1)) || (z < -1) || (z >= (CHUNKS_PER_SIDE + 1))) {
            return false;
        } else {
            return chunks[x + 1][z + 1] != null;
        }
    }

    @Override
    public Chunk getChunk(int x, int z) {
        x -= regionX << 5;
        z -= regionZ << 5;
        if ((x < -1) || (x >= (CHUNKS_PER_SIDE + 1)) || (z < -1) || (z >= (CHUNKS_PER_SIDE + 1))) {
            return null;
        } else {
            return chunks[x + 1][z + 1];
        }
    }

    @Override
    public Chunk getChunkForEditing(int x, int z) {
        return getChunk(x, z);
    }

    @Override
    public void close() {
        // Do nothing
    }

    @Override
    public void addChunk(Chunk chunk) {
        int localX = chunk.getxPos() - (regionX << 5);
        int localZ = chunk.getzPos() - (regionZ << 5);
        if ((localX >= -1) && (localX <= CHUNKS_PER_SIDE) && (localZ >= -1) && (localZ <= CHUNKS_PER_SIDE)) {
            chunks[localX + 1][localZ + 1] = chunk;
        }
    }

    @Override
    public int getHighestNonAirBlock(int x, int y) {
        Chunk chunk = getChunk(x >> 4, y >> 4);
        if (chunk != null) {
            return chunk.getHighestNonAirBlock(x & 0xf, y & 0xf);
        } else {
            return Integer.MIN_VALUE;
        }
    }

    public void save(File worldDir, int dimension) {
        save(worldDir, dimension, 1);
    }

    /**
     * Save the chunks of this region, serialising and compressing them on {@code threads} threads. They are written to
     * the region files one after the other in the usual order either way, so the files come out the same.
     */
    public void save(File worldDir, int dimension, int threads) {
        final boolean profileChunkCapture = Boolean.getBoolean("welt.export.profileChunkCapture");
        try (ChunkStore chunkStore = platformProvider().getChunkStore(platform, worldDir, dimension)) {
            if ((threads > 1) && (! profileChunkCapture) && (chunkStore instanceof JavaChunkStore javaChunkStore)) {
                saveInParallel(javaChunkStore, threads);
                return;
            }
            chunkStore.doInTransaction(() -> {
                for (int x = 0; x < CHUNKS_PER_SIDE; x++) {
                    for (int z = 0; z < CHUNKS_PER_SIDE; z++) {
                        final Chunk chunk = chunks[x + 1][z + 1];
                        if (chunk != null) {
                            if (profileChunkCapture) {
                                ChunkPaletteBuffer.captureProfiled(chunk);
                            }
                            chunkStore.saveChunk(chunk);
                        }
                    }
                }
            });
        }
    }

    private void saveInParallel(JavaChunkStore chunkStore, int threads) {
        final List<Chunk> toSave = new ArrayList<>(CHUNKS_PER_SIDE * CHUNKS_PER_SIDE);
        for (int x = 0; x < CHUNKS_PER_SIDE; x++) {
            for (int z = 0; z < CHUNKS_PER_SIDE; z++) {
                if (chunks[x + 1][z + 1] != null) {
                    toSave.add(chunks[x + 1][z + 1]);
                }
            }
        }
        final ExecutorService executor = Executors.newFixedThreadPool(threads, runnable -> {
            final Thread thread = new Thread(runnable, Thread.currentThread().getName() + "-save");
            thread.setPriority(Thread.MIN_PRIORITY);
            thread.setDaemon(true);
            return thread;
        });
        try {
            final List<Future<JavaChunkStore.PreparedChunk>> prepared = new ArrayList<>(toSave.size());
            for (Chunk chunk: toSave) {
                prepared.add(executor.submit(() -> chunkStore.prepareChunk(chunk)));
            }
            chunkStore.doInTransaction(() -> {
                for (Future<JavaChunkStore.PreparedChunk> chunk: prepared) {
                    chunkStore.savePreparedChunk(get(chunk));
                }
            });
        } finally {
            executor.shutdownNow();
        }
    }

    private static <T> T get(Future<T> future) {
        try {
            return future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MDCCapturingRuntimeException("Interrupted while saving chunks", e);
        } catch (ExecutionException e) {
            final Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            } else if (cause instanceof Error error) {
                throw error;
            }
            throw new MDCCapturingRuntimeException(cause.getClass().getSimpleName() + " while saving chunks", cause);
        }
    }

    private final int minHeight, maxHeight;
    private final Platform platform;
    private final Chunk[][] chunks = new Chunk[CHUNKS_PER_SIDE + 2][CHUNKS_PER_SIDE + 2];
    private final int regionX, regionZ;
    /** The provider of the platform, looked up when the region is first saved. */
    private BlockBasedPlatformProvider platformProvider() {
        if (platformProvider == null) {
            platformProvider = (BlockBasedPlatformProvider) PlatformManager.getInstance().getPlatformProvider(platform);
        }
        return platformProvider;
    }

    private BlockBasedPlatformProvider platformProvider;

//    private static final Object DISK_ACCESS_MONITOR = new Object();
    
    public static final int CHUNKS_PER_SIDE = 32;
}

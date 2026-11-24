package org.pepsoft.worldpainter.exporting;

import com.google.common.collect.ImmutableSet;
import org.jnbt.NBTOutputStream;
import org.jnbt.Tag;
import org.pepsoft.minecraft.*;
import org.pepsoft.util.mdc.MDCCapturingRuntimeException;
import org.pepsoft.util.mdc.MDCThreadPoolExecutor;
import org.pepsoft.worldpainter.Platform;
import org.pepsoft.worldpainter.platforms.JavaPlatformProvider;
import org.pepsoft.worldpainter.plugins.PlatformManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.*;
import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static java.util.Collections.singleton;
import static java.util.Collections.synchronizedSet;
import static java.util.Objects.requireNonNull;
import static org.pepsoft.minecraft.DataType.REGION;
import static org.pepsoft.worldpainter.DefaultPlugin.DEFAULT_JAVA_PLATFORMS;
import static org.pepsoft.worldpainter.DefaultPlugin.JAVA_MCREGION;
import static org.pepsoft.worldpainter.util.ThreadUtils.chooseThreadCount;

/**
 * Created by Pepijn on 15-12-2016.
 */
public class JavaChunkStore implements ChunkStore {
    public JavaChunkStore(Platform platform, File regionDir, int minHeight, int maxHeight) {
        this.platform = platform;
        this.regionDir = regionDir;
        this.minHeight = minHeight;
        this.maxHeight = maxHeight;
        platformProvider = (JavaPlatformProvider) PlatformManager.getInstance().getPlatformProvider(platform);
        if (! DEFAULT_JAVA_PLATFORMS.contains(platform)) {
            throw new IllegalArgumentException("Unsupported platform " + platform);
        }
        dataTypes = ImmutableSet.copyOf(platformProvider.getDataTypes(platform));
    }

    @FunctionalInterface
    public interface RegionVisitor {
        /**
         * Visit a Minecraft region file.
         *
         * <p>For convenience, the visitor may throw checked exceptions. They will be wrapped in a
         * {@link MDCCapturingRuntimeException} if this happens.
         *
         * @param regions The region file(s) to be visited.
         * @return {@code true} if more chunks should be visited, or {@code false} if no more chunks need to be visited.
         */
        boolean visitRegion(Map<DataType, RegionFile> regions) throws Exception;
    }

    public boolean visitRegions(RegionVisitor visitor, boolean readOnly, String operation, Set<DataType> dataTypes) throws IOException {
        flush();

        final Pattern regionFilePattern = (platform == JAVA_MCREGION)
                ? Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mcr")
                : Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca");
        final File[] files = requireNonNull(regionDir.listFiles((dir, name) -> {
            if (! regionFilePattern.matcher(name).matches()) {
                return false;
            } else if (new File(dir, name).length() == 0) {
                // TODO should we be skipping empty files when readOnly is false?
                if (! readOnly) {
                    logger.warn("Skipping empty region file {}", name);
                }
                return false;
            }
            return true;
        }));

        long start = System.currentTimeMillis();
        try {
            if (readOnly && (files.length > 1) && (! "1".equals(System.getProperty("org.pepsoft.worldpainter.threads")))) {
                return visitRegionsInParallel(files, regionFilePattern, visitor, operation);
            }

            for (File file: requireNonNull(files)) {
                final Matcher matcher = regionFilePattern.matcher(file.getName());
                if (matcher.matches()) {
                    final Map<DataType, RegionFile> regionFilesToVisit = new HashMap<>();
                    final Point coords = new Point(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)));
                    for (DataType type: dataTypes) {
                        final RegionKey key = new RegionKey(type, coords);
                        final RegionFile regionFile;
                        if (regionFiles.containsKey(key)) {
                            regionFilesToVisit.put(type, regionFiles.get(key));
                        } else {
                            regionFile = (type == REGION) ? new RegionFile(file, readOnly) : platformProvider.getRegionFile(platform, regionDir, type, coords, readOnly);
                            if (regionFile != null) {
                                regionFiles.put(key, regionFile);
                                regionFilesToVisit.put(type, regionFile);
                            }
                        }
                    }
                    try {
                        if (! visitor.visitRegion(regionFilesToVisit)) {
                            return false;
                        }
                    } catch (RuntimeException e) {
                        throw e;
                    } catch (Exception e) {
                        throw new MDCCapturingRuntimeException("Checked exception visiting region file " + file, e);
                    } finally {
                        for (Map.Entry<DataType, RegionFile> entry: regionFilesToVisit.entrySet()) {
                            entry.getValue().close();
                            regionFiles.remove(new RegionKey(entry.getKey(), coords));
                        }
                    }
                }
            }
            return true;
        } finally {
            logger.debug("Visiting {} regions for {} took {} ms", files.length, operation, System.currentTimeMillis() - start);
        }
    }

    // ChunkStore

    @Override
    public int getChunkCount() {
        final AtomicInteger chunkCount = new AtomicInteger();
        try {
            visitRegions(regions -> {
                chunkCount.addAndGet(regions.get(REGION).getChunkCount());
                return true;
            }, true, "counting chunks", singleton(REGION));
        } catch (IOException e) {
            throw new RuntimeException("I/O error while visiting regions of " + regionDir, e);
        }
        return chunkCount.get();
    }

    @Override
    public Set<MinecraftCoords> getChunkCoords() {
        Set<MinecraftCoords> coords = synchronizedSet(new HashSet<>());
        try {
            visitRegions(regions -> {
                final RegionFile regionFile = regions.get(REGION);
                for (int x = 0; x < 32; x++) {
                    for (int z = 0; z < 32; z++) {
                        if (regionFile.containsChunk(x, z)) {
                            coords.add(new MinecraftCoords(regionFile.getX() * 32 + x, regionFile.getZ() * 32 + z));
                        }
                    }
                }
                return true;
            }, true, "collecting chunk coordinates", singleton(REGION));
        } catch (IOException e) {
            throw new RuntimeException("I/O error while visiting regions of " + regionDir, e);
        }
        return coords;
    }

    @Override
    public boolean visitChunks(ChunkVisitor visitor) {
        return visitChunks(visitor, true, "visiting chunks", dataTypes);
    }

    @Override
    public boolean visitChunksForEditing(ChunkVisitor visitor) {
        return visitChunks(visitor, false, "modifying chunks", dataTypes);
    }

    @Override
    public void saveChunk(Chunk chunk) {
        savePreparedChunk(prepareChunk(chunk));
    }

    /**
     * Serialise and compress a chunk for {@link #savePreparedChunk(PreparedChunk)}, without touching any file, so
     * that several chunks may be prepared at once on different threads.
     */
    public PreparedChunk prepareChunk(Chunk chunk) {
        final int x = chunk.getxPos(), z = chunk.getzPos();
        final Map<DataType, ? extends Tag> tags = ((NBTItem) chunk).toMultipleNBT();
        final Map<DataType, byte[]> data = new EnumMap<>(DataType.class);
        for (Map.Entry<DataType, ? extends Tag> entry: tags.entrySet()) {
            try {
                data.put(entry.getKey(), RegionFile.compressChunkData(out -> {
                    try (NBTOutputStream nbtOut = new NBTOutputStream(out)) {
                        nbtOut.writeTag(entry.getValue());
                    }
                }));
            } catch (IOException e) {
                throw new MDCCapturingRuntimeException("I/O error compressing chunk @" + x + "," + z + " for region of type " + entry.getKey(), e);
            }
        }
        return new PreparedChunk(x, z, data);
    }

    /** Write a chunk prepared by {@link #prepareChunk(Chunk)}, exactly as {@link #saveChunk(Chunk)} would. */
    public void savePreparedChunk(PreparedChunk chunk) {
        final int x = chunk.x(), z = chunk.z();
        platformProvider.getDataTypes(platform).forEach(type -> {
            try {
                final byte[] data = chunk.data().get(type);
                if (data != null) {
                    getOrCreateRegionFile(new Point(x >> 5, z >> 5), type).writeCompressedChunk(x & 31, z & 31, data);
                } else {
                    final RegionFile regionFile = getRegionFile(new Point(x >> 5, z >> 5), type);
                    if ((regionFile != null) && regionFile.containsChunk(x & 31, z & 31)) {
                        regionFile.delete(x & 31, z & 31);
                    }
                }
            } catch (IOException e) {
                throw new MDCCapturingRuntimeException("I/O error saving chunk @" + x + "," + z + " to region of type " + type, e);
            }
        });
    }

    /** The compressed data of a chunk for each type of region it has data for. */
    public record PreparedChunk(int x, int z, Map<DataType, byte[]> data) {}

    @Override
    public void doInTransaction(Runnable task) {
        task.run();
    }

    /**
     * Saves all dirty chunks and closes all files. Ensures that all changes are
     * saved and no system resources are being used, but the objects can still
     * be used; any subsequent operations will open files as needed again.
     */
    @Override
    public void flush() {
        synchronized (regionFiles) {
            try {
                if (logger.isDebugEnabled()) {
                    logger.debug("Closing " + regionFiles.size() + " region files");
                }
                for (RegionFile regionFile: regionFiles.values()) {
                    regionFile.close();
                }
            } catch (IOException e) {
                throw new RuntimeException("I/O error while closing region files", e);
            }
            regionFiles.clear();
        }
    }

    @Override
    public boolean isChunkPresent(int x, int z) {
        try {
            final RegionFile regionFile = getRegionFile(new Point(x >> 5, z >> 5), REGION);
            if (regionFile == null) {
                return false;
            } else {
                return regionFile.containsChunk(x & 31, z & 31);
            }
        } catch (IOException e) {
            throw new RuntimeException("I/O error determining chunk presence", e);
        }
    }

    /**
     * Load a chunk. Returns {@code null} if the chunk does not exist in the map.
     *
     * @param x The X coordinate in the Minecraft coordinate system of the chunk to load.
     * @param z The Z coordinate in the Minecraft coordinate system of the chunk to load.
     * @return The specified chunk, or {@code null} if the chunk does not exist in the map.
     */
    @Override
    public Chunk getChunk(int x, int z) {
        try {
            final Map<DataType, Tag> tags = new HashMap<>();
            for (DataType type: dataTypes) {
                final RegionFile regionFile = getRegionFile(new Point(x >> 5, z >> 5), type);
                if (regionFile == null) {
                    continue;
                }
                final Tag tag = ChunkTagReader.read(regionFile, x & 31, z & 31);
                if (tag != null) { tags.put(type, tag); }
            }
            if (! tags.containsKey(REGION)) {
                return null;
            }
            return platformProvider.createChunk(platform, tags, minHeight, maxHeight, false);
        } catch (IOException e) {
            throw new RuntimeException("I/O error loading chunk", e);
        }
    }

    /**
     * Load a chunk. Returns {@code null} if the chunk does not exist in the map.
     *
     * @param x The X coordinate in the Minecraft coordinate system of the chunk to load.
     * @param z The Z coordinate in the Minecraft coordinate system of the chunk to load.
     * @return The specified chunk, or {@code null} if the chunk does not exist in the map.
     */
    @Override
    public Chunk getChunkForEditing(int x, int z) {
        return getChunk(x, z);
    }

    @Override
    public void close() {
        flush();
    }

    private RegionFile getRegionFile(Point regionCoords, DataType type) throws IOException {
        synchronized (regionFiles) {
            final RegionKey key = new RegionKey(type, regionCoords);
            RegionFile regionFile = regionFiles.get(key);
            if (regionFile == null) {
                regionFile = platformProvider.getRegionFileIfExists(platform, regionDir, type, regionCoords, false);
                if (regionFile != null) {
                    regionFiles.put(key, regionFile);
                }
            }
            return regionFile;
        }
    }

    private RegionFile getOrCreateRegionFile(Point regionCoords, DataType type) throws IOException {
        synchronized (regionFiles) {
            final RegionKey key = new RegionKey(type, regionCoords);
            RegionFile regionFile = regionFiles.get(key);
            if (regionFile == null) {
                regionFile = platformProvider.getRegionFile(platform, regionDir, type, regionCoords, false);
                regionFiles.put(key, regionFile);
            }
            return regionFile;
        }
    }

    @SuppressWarnings("ResultOfMethodCallIgnored") // We're just after the groups
    private boolean visitRegionsInParallel(File[] files, Pattern regionFilePattern, RegionVisitor visitor, String operation) {
        final int threadCount = chooseThreadCount(operation, files.length);
        final ExecutorService executor = MDCThreadPoolExecutor.newFixedThreadPool(threadCount, new ThreadFactory() {
            @Override
            public synchronized Thread newThread(Runnable r) {
                Thread thread = new Thread(threadGroup, r, "Chunk-Visitor-" + nextID++);
                thread.setPriority(Thread.MIN_PRIORITY);
                return thread;
            }

            private final ThreadGroup threadGroup = new ThreadGroup("Chunk Visitors");
            private int nextID = 1;
        });
        final Throwable[] exception = new Throwable[1];
        final AtomicBoolean cancelled = new AtomicBoolean();
        try {
            for (File file: files) {
                if (file.length() == 0L) {
                    continue;
                }
                executor.execute(() -> {
                    synchronized (exception) {
                        if ((exception[0] != null) || cancelled.get()) {
                            logger.debug("Skipping file {} because of previous exception, or because the visitor previously returned false", file);
                            return;
                        }
                    }
                    try {
                        final Map<DataType, RegionFile> regionFilesToVisit = new HashMap<>();
                        final Matcher matcher = regionFilePattern.matcher(file.getName());
                        matcher.find();
                        final Point coords = new Point(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)));
                        synchronized (regionFiles) {
                            for (DataType type: dataTypes) {
                                final RegionKey key = new RegionKey(type, coords);
                                final RegionFile regionFile;
                                if (regionFiles.containsKey(key)) {
                                    regionFilesToVisit.put(type, regionFiles.get(key));
                                } else {
                                    regionFile = (type == REGION) ? new RegionFile(file, true) : platformProvider.getRegionFile(platform, regionDir, type, coords, true);
                                    if (regionFile != null) {
                                        regionFiles.put(key, regionFile);
                                        regionFilesToVisit.put(type, regionFile);
                                    }
                                }
                            }
                        }
                        try {
                            if (! visitor.visitRegion(regionFilesToVisit)) {
                                cancelled.set(true);
                            }
                        } finally {
                            synchronized (regionFiles) {
                                for (Map.Entry<DataType, RegionFile> entry: regionFilesToVisit.entrySet()) {
                                    entry.getValue().close();
                                    regionFiles.remove(new RegionKey(entry.getKey(), coords));
                                }
                            }
                        }
                    } catch (Throwable e) {
                        logger.error(e.getClass().getSimpleName() + " while visiting region file " + file + " (message: " + e.getMessage() + ")", e);
                        synchronized (exception) {
                            if (exception[0] == null) {
                                exception[0] = e;
                            }
                        }
                    }
                });
            }
        } finally {
            executor.shutdown();
            try {
                executor.awaitTermination(366, TimeUnit.DAYS);
            } catch (InterruptedException e) {
                throw new MDCCapturingRuntimeException("Thread interrupted while waiting for all tasks to finish", e);
            }
        }
        synchronized (exception) {
            if (exception[0] != null) {
                throw new MDCCapturingRuntimeException(exception[0].getClass().getSimpleName() + " while visiting region files (message: " + exception[0].getMessage() + ")", exception[0]);
            } else {
                return ! cancelled.get();
            }
        }
    }

    /** Optional decoding totals across region workers; neither time nor bytes denote retained memory. */
    public record DecodeProfile(long chunks,long nbtNanos,long constructionNanos,long allocatedBytes) { }
    public static void resetDecodeProfile(){PROFILE_DECODE_CHUNKS.reset();PROFILE_NBT.reset();PROFILE_CONSTRUCTION.reset();PROFILE_DECODE_BYTES.reset();}
    public static DecodeProfile decodeProfile(){return new DecodeProfile(PROFILE_DECODE_CHUNKS.sum(),PROFILE_NBT.sum(),PROFILE_CONSTRUCTION.sum(),PROFILE_DECODE_BYTES.sum());}
    private static final java.util.concurrent.atomic.LongAdder PROFILE_DECODE_CHUNKS=new java.util.concurrent.atomic.LongAdder(),
            PROFILE_NBT=new java.util.concurrent.atomic.LongAdder(),PROFILE_CONSTRUCTION=new java.util.concurrent.atomic.LongAdder(),
            PROFILE_DECODE_BYTES=new java.util.concurrent.atomic.LongAdder();
    private static long allocatedBytes(){
        var meter=java.lang.management.ManagementFactory.getThreadMXBean();
        return meter instanceof com.sun.management.ThreadMXBean threads?threads.getThreadAllocatedBytes(Thread.currentThread().getId()):-1;
    }
    private boolean visitChunks(ChunkVisitor visitor, boolean readOnly, String operation, Set<DataType> dataTypes) {
        final boolean profileImport=Boolean.getBoolean("welt.profile.mapImport");
        try {
            return visitRegions(regions -> {
                for (int x = 0; x < 32; x++) {
                    for (int z = 0; z < 32; z++) {
                        boolean exceptionFromChunkVisitor = false;
                        try {
                            if (regions.get(REGION).containsChunk(x, z)) {
                                final long decodeBytes=profileImport?allocatedBytes():-1;
                                final long nbtStart=profileImport?System.nanoTime():0;
                                final Map<DataType, Tag> tags = new HashMap<>();
                                for (Map.Entry<DataType, RegionFile> entry: regions.entrySet()) {
                                    final Tag tag = ChunkTagReader.read(entry.getValue(), x & 31, z & 31);
                                    if (tag != null) { tags.put(entry.getKey(), tag); }
                                }
                                final long constructionStart=profileImport?System.nanoTime():0;
                                if(profileImport)PROFILE_NBT.add(constructionStart-nbtStart);
                                Chunk chunk = platformProvider.createChunk(platform, tags, minHeight, maxHeight, readOnly,readOnly && visitor.prefersPackedSections());
                                if(profileImport){
                                    PROFILE_CONSTRUCTION.add(System.nanoTime()-constructionStart);PROFILE_DECODE_CHUNKS.increment();
                                    long after=allocatedBytes();if(decodeBytes>=0 && after>=decodeBytes)PROFILE_DECODE_BYTES.add(after-decodeBytes);
                                }
                                exceptionFromChunkVisitor = true;
                                if (visitor.visitChunk(chunk)) {
                                    if (! readOnly) {
                                        saveChunk(chunk);
                                    }
                                } else {
                                    return false;
                                }
                            }
                        } catch (RuntimeException | IOException e) {
                            // If it was the chunk visitor that threw the exception just propagate it; if it was the
                            // loading of the chunk that failed then log it and report it to the visitor
                            if (exceptionFromChunkVisitor) {
                                throw e;
                            } else {
                                logger.error("{} while visiting chunk {},{} in regions {} (message: \"{}\")", e.getClass().getSimpleName(), x, z, regions, e.getMessage(), e);
                                if (! visitor.chunkError(new MinecraftCoords(x, z), e.getClass().getSimpleName() + ": " + e.getMessage())) {
                                    return false;
                                }
                            }
                        } catch (Exception e) {
                            throw new MDCCapturingRuntimeException("Checked exception visiting chunk " + x + "," + z + " in regions " + regions, e);
                        }
                    }
                }
                return true;
            }, readOnly, operation, dataTypes);
        } catch (IOException e) {
            throw new RuntimeException("I/O error while visiting regions of " + regionDir, e);
        }
    }

    private final Platform platform;
    private final JavaPlatformProvider platformProvider;
    private final File regionDir;
    private final Map<RegionKey, RegionFile> regionFiles = new HashMap<>();
    private final int minHeight, maxHeight;
    private final Set<DataType> dataTypes;

    public static void main(String[] args) {
        System.out.println("All checks passed");
    }

    private static final Logger logger = LoggerFactory.getLogger(JavaChunkStore.class);

    static class RegionKey {
        RegionKey(DataType type, Point coords) {
            this.type = type;
            this.coords = coords;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (o == null || getClass() != o.getClass()) return false;
            RegionKey regionKey = (RegionKey) o;
            return type == regionKey.type && coords.equals(regionKey.coords);
        }

        @Override
        public int hashCode() {
            return Objects.hash(type, coords);
        }

        private final DataType type;
        private final Point coords;
    }
}
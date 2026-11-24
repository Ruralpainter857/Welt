package org.pepsoft.worldpainter.util;

import org.pepsoft.worldpainter.Configuration;
import org.slf4j.Logger;

import static org.slf4j.LoggerFactory.getLogger;

/**
 * Utility methods for working with threads and concurrency.
 */
public final class ThreadUtils {
    private ThreadUtils() {
        // Don't instantiate
    }

    /**
     * Choose a thread count taking into account the number of processor cores and the number of jobs.
     *
     * @param operation The name of the operation for use in the log entry.
     * @param jobCount  The number of jobs to be executed.
     * @return The number of threads to use.
     */
    public static int chooseThreadCount(String operation, int jobCount) {
        final Runtime runtime = Runtime.getRuntime();
        final int threadCount;
        final String sysProp = System.getProperty("org.pepsoft.worldpainter.threads");
        if (sysProp != null) {
            threadCount = Math.max(Math.min(Integer.parseInt(sysProp), jobCount), 1);
            logger.info("Using " + threadCount + " thread(s) for " + operation + " (max. thread count source: org.pepsoft.worldpainter.threads advanced setting set to " + sysProp + ")");
        } else {
            threadCount = Math.max(Math.min(runtime.availableProcessors(), jobCount), 1);
            logger.info("Using " + threadCount + " thread(s) for " + operation + " (max. thread count source: logical processors: " + runtime.availableProcessors() + ")");
        }
        return threadCount;
    }

    /**
     * Choose a thread count taking into account the number of processor cores, the number of regions and the available
     * memory, assuming that each job will need at least approximately {@link #REQUIRED_MEMORY_PER_REGION_EXPORT} bytes
     * of memory.
     *
     * @param operation   The name of the operation for use in the log entry.
     * @param regionCount The number of regions to be exported.
     * @return The number of threads to use.
     */
    public static int chooseThreadCountForExport(String operation, int regionCount) {
        final Runtime runtime = Runtime.getRuntime();
        runtime.gc();
        final long totalMemory = runtime.totalMemory();
        final long freeMemory = runtime.freeMemory();
        final long memoryInUse = totalMemory - freeMemory;
        final long maxMemory = runtime.maxMemory();
        final long maxMemoryAvailable = maxMemory - memoryInUse;
        final int threadCount;
        final String sysProp = System.getProperty("org.pepsoft.worldpainter.threads");
        final Integer configProp = (Configuration.getInstance() != null) ? Configuration.getInstance().getMaxThreadCount() : null;
        if (sysProp != null) {
            threadCount = Math.max(Math.min(Integer.parseInt(sysProp), regionCount), 1);
            logger.info("Using " + threadCount + " thread(s) for " + operation + " (max. thread count source: org.pepsoft.worldpainter.threads advanced setting set to " + sysProp + ")");
        } else if (configProp != null) {
            threadCount = Math.max(Math.min(configProp, regionCount), 1);
            logger.info("Using " + threadCount + " thread(s) for " + operation + " (max. thread count source: max. thread count in preferences set to " + configProp + ")");
        } else {
            final int maxThreadsByMem = (int) (maxMemoryAvailable / REQUIRED_MEMORY_PER_REGION_EXPORT);
            threadCount = Math.max(Math.min(Math.min(maxThreadsByMem, runtime.availableProcessors()), regionCount), 1);
            logger.info("Using " + threadCount + " thread(s) for " + operation + " (max. thread count source: logical processors: " + runtime.availableProcessors() + ", available memory: " + (maxMemoryAvailable / 1048576L) + " MB)");
        }
        mostRecentThreadCount = threadCount;
        return threadCount;
    }

    /**
     * The number of threads each region being exported may use to create its chunks, when fewer regions are exported
     * at once than there are threads: the regions share the processors, or the configured maximum number of threads,
     * between them. Creating more chunks at once for the same region needs little more memory, since they all end up
     * in that region anyway.
     *
     * @param regionThreads The number of regions exported at once.
     */
    public static int chooseChunkThreadCount(int regionThreads) {
        final String sysProp = System.getProperty("org.pepsoft.worldpainter.threads");
        final Integer configProp = (Configuration.getInstance() != null) ? Configuration.getInstance().getMaxThreadCount() : null;
        final int maxThreads = (sysProp != null) ? Integer.parseInt(sysProp)
                : ((configProp != null) ? configProp : Runtime.getRuntime().availableProcessors());
        return Math.max(maxThreads / Math.max(regionThreads, 1), 1);
    }

    /**
     * Get the value most recently returned by {@link #chooseThreadCountForExport(String, int)}, if any.
     */
    public static Integer getMostRecentThreadCount() {
        return mostRecentThreadCount;
    }

    /**
     * Since chunk sections keep their blocks as one byte each, a single-threaded export of a simple four region world
     * needs 112-128 MB of heap instead of 228-256 MB. Objects, entities and other per-region structures did not shrink,
     * so this keeps a margin above half of the former 250 MB.
     */
    public static final long REQUIRED_MEMORY_PER_REGION_EXPORT = 150_000_000L;

    private static final Logger logger = getLogger(ThreadUtils.class);
    private static volatile Integer mostRecentThreadCount;
}
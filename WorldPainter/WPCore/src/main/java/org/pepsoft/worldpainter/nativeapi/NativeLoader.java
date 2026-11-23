/*
 * WorldPainter - a map painting application for Minecraft.
 * Copyright (C) 2025 the Welt project and the WorldPainter contributors.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package org.pepsoft.worldpainter.nativeapi;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Loads the native Rust libraries {@code welt_core} and {@code welt_slices}.
 *
 * <p>Loading strategy, in order:</p>
 * <ol>
 *   <li>{@link System#loadLibrary(String)} with the name {@code welt_core} (the
 *       library must then be on the native library path of the JVM, for
 *       instance through {@code java.library.path});</li>
 *   <li>if that fails ({@link UnsatisfiedLinkError}), the classpath resource
 *       {@code natives/<os>-<arch>/<file>} is extracted to a temporary file in
 *       {@code java.io.tmpdir} and loaded with {@link System#load(String)}.</li>
 * </ol>
 *
 * <p>Supported platform identifiers (derived from {@code os.name} and
 * {@code os.arch}):</p>
 * <ul>
 *   <li>{@code windows-x86_64}, {@code windows-aarch64}:
 *       {@code welt_core.dll};</li>
 *   <li>{@code linux-x86_64}, {@code linux-aarch64}:
 *       {@code libwelt_core.so};</li>
 *   <li>{@code macos-x86_64}, {@code macos-aarch64}:
 *       {@code libwelt_core.dylib}.</li>
 * </ul>
 *
 * <p><strong>Failures</strong> never propagate as exceptions. They are logged
 * through {@link java.util.logging.Logger} (name:
 * {@code org.pepsoft.worldpainter.nativeapi}) and the application quietly falls
 * back to the plain Java path. Success is remembered in a static
 * {@code volatile boolean}, so later calls to {@link #ensureLoaded()} return
 * immediately.</p>
 *
 * <p>This class is not on a hot path, so the synchronisation of
 * {@link #ensureLoaded()} has no effect on performance. The bulk
 * {@code welt_slices} bridge is loaded on demand by
 * {@link #areSlicesAvailable()}.</p>
 */
public final class NativeLoader {
    /**
     * The logger of the package: {@code org.pepsoft.worldpainter.nativeapi}.
     */
    private static final Logger LOGGER = Logger.getLogger("org.pepsoft.worldpainter.nativeapi");

    /**
     * The name of the native library, without prefix or extension.
     */
    private static final String LIB_NAME = "welt_core";

    /**
     * {@code true} once the native library has been loaded successfully.
     * {@code volatile} because {@link #isNativeAvailable()} reads it without a
     * lock after initialisation.
     */
    private static volatile boolean loaded = false;
    private static volatile boolean slicesLoaded = false;
    private static volatile boolean slicesLoadAttempted = false;

    private NativeLoader() {
        // Utility class
        throw new AssertionError("Non instanciable");
    }

    /**
     * Make sure the native library {@code welt_core} is loaded, if possible.
     * Idempotent and thread safe: returns immediately if the library is already
     * loaded, and tries again if an earlier attempt failed (so that a corrected
     * classpath can still be picked up).
     *
     * <p>Never throws: any error ({@link UnsatisfiedLinkError},
     * {@link IOException}) is caught and logged.</p>
     */
    public static synchronized void ensureLoaded() {
        if (loaded) {
            return;
        }
        try {
            System.loadLibrary(LIB_NAME);
            loaded = true;
            LOGGER.info(() -> "Native library " + LIB_NAME + " loaded from java.library.path");
            return;
        } catch (final UnsatisfiedLinkError e) {
            LOGGER.log(Level.FINE, "System.loadLibrary(" + LIB_NAME + ") failed, extracting it from the classpath", e);
        }
        try {
            final String resourcePath = nativeResourcePath();
            if (resourcePath == null) {
                LOGGER.warning("Platform not supported by native library " + LIB_NAME + "; using Java");
                return;
            }
            try (final InputStream in = NativeLoader.class.getClassLoader().getResourceAsStream(resourcePath)) {
                if (in == null) {
                    LOGGER.warning("Native resource not found on the classpath: " + resourcePath + "; using Java");
                    return;
                }
                final Path tempFile = extractToTempFile(in);
                System.load(tempFile.toString());
                loaded = true;
                LOGGER.info(() -> "Native library " + LIB_NAME + " loaded from " + tempFile);
            }
        } catch (final UnsatisfiedLinkError | IOException | RuntimeException e) {
            LOGGER.log(Level.WARNING, "Could not load native library " + LIB_NAME + "; using Java", e);
        }
    }

    /**
     * Whether the native library {@code welt_core} is available.
     *
     * <p>Calls {@link #ensureLoaded()} first. Never throws.</p>
     *
     * @return {@code true} if the native library was loaded successfully,
     *         {@code false} if not, in which case the plain Java path must be
     *         used.
     */
    public static boolean isNativeAvailable() {
        ensureLoaded();
        return loaded;
    }

    /** Loads the bulk generation/export bridge when a feature flag needs it. */
    public static boolean areSlicesAvailable() {
        if (!slicesLoadAttempted) {
            synchronized (NativeLoader.class) {
                if (!slicesLoadAttempted) {
                    if (tryLoad("welt_slices")) {
                        try {
                            slicesLoaded = NativeSlices.nativeAbiVersion() == NativeSlices.ABI_VERSION;
                            if (!slicesLoaded) {
                                LOGGER.warning("Incompatible welt_slices bridge version; using Java");
                            }
                        } catch (final UnsatisfiedLinkError e) {
                            LOGGER.log(Level.WARNING, "Incomplete welt_slices bridge; using Java", e);
                        }
                    }
                    slicesLoadAttempted = true;
                }
            }
        }
        return slicesLoaded;
    }

    private static boolean tryLoad(final String libraryName) {
        try {
            System.loadLibrary(libraryName);
            LOGGER.info(() -> "Native library " + libraryName + " loaded from java.library.path");
            return true;
        } catch (final UnsatisfiedLinkError e) {
            LOGGER.log(Level.FINE, "System.loadLibrary(" + libraryName + ") failed", e);
        } catch (final SecurityException e) {
            LOGGER.log(Level.WARNING, "Loading native library " + libraryName + " is not permitted; using Java", e);
            return false;
        }
        final String resourcePath = nativeResourcePath(libraryName);
        if (resourcePath == null) {
            LOGGER.warning("Platform not supported by " + libraryName + "; using Java");
            return false;
        }
        try (final InputStream in = NativeLoader.class.getClassLoader().getResourceAsStream(resourcePath)) {
            if (in == null) {
                LOGGER.warning("Native resource not found: " + resourcePath + "; using Java");
                return false;
            }
            final Path tempFile = extractToTempFile(in, libraryName);
            System.load(tempFile.toString());
            LOGGER.info(() -> "Native library " + libraryName + " loaded from " + tempFile);
            return true;
        } catch (final UnsatisfiedLinkError | IOException | RuntimeException e) {
            LOGGER.log(Level.WARNING, "Could not load " + libraryName + "; using Java", e);
            return false;
        }
    }

    /**
     * The classpath location of the native library for the current platform:
     * {@code natives/<os>-<arch>/<file>}.
     *
     * @return The path of the resource, or {@code null} if the platform is not
     *         supported.
     */
    private static String nativeResourcePath() {
        return nativeResourcePath(LIB_NAME);
    }

    private static String nativeResourcePath(final String libraryName) {
        final String osName = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        final String osArch = System.getProperty("os.arch", "").toLowerCase(java.util.Locale.ROOT);
        final String os;
        final String fileName;
        if (osName.contains("windows")) {
            os = "windows";
            fileName = libraryName + ".dll";
        } else if (osName.contains("linux")) {
            os = "linux";
            fileName = "lib" + libraryName + ".so";
        } else if (osName.contains("mac") || osName.contains("darwin")) {
            os = "macos";
            fileName = "lib" + libraryName + ".dylib";
        } else {
            return null;
        }
        final String arch;
        switch (osArch) {
            case "amd64":
            case "x86_64":
                arch = "x86_64";
                break;
            case "aarch64":
            case "arm64":
                arch = "aarch64";
                break;
            default:
                return null;
        }
        return "natives/" + os + "-" + arch + "/" + fileName;
    }

    /**
     * Copy the resource to a temporary file in {@code java.io.tmpdir}, with the
     * prefix {@code welt_core-}.
     *
     * <p>The file is deleted when the JVM exits ({@link File#deleteOnExit()});
     * loading it with {@link System#load(String)} locks it on some operating
     * systems (Windows), which prevents deleting it right away.</p>
     *
     * @param in A stream on the classpath resource. Not closed by this method.
     * @return The path of the temporary file.
     * @throws IOException If the file could not be written.
     */
    private static Path extractToTempFile(final InputStream in) throws IOException {
        return extractToTempFile(in, LIB_NAME);
    }

    private static Path extractToTempFile(final InputStream in, final String libraryName) throws IOException {
        final Path tempDir = Paths.get(System.getProperty("java.io.tmpdir"));
        final Path tempFile = Files.createTempFile(tempDir, libraryName + "-", null);
        try (final OutputStream out = Files.newOutputStream(tempFile)) {
            in.transferTo(out);
        } catch (final IOException e) {
            try {
                Files.deleteIfExists(tempFile);
            } catch (final IOException suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        }
        tempFile.toFile().deleteOnExit();
        return tempFile;
    }
}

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
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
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
 *       {@code natives/<os>-<arch>/<file>} is copied into the directory
 *       {@code welt-native} of {@code java.io.tmpdir}, under a name derived
 *       from its content, and loaded with {@link System#load(String)}; later
 *       starts of the same build load the same copy.</li>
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

    private static Path extractToTempFile(final InputStream in) throws IOException {
        return extractToTempFile(in, LIB_NAME);
    }

    private static Path extractToTempFile(final InputStream in, final String libraryName) throws IOException {
        final Path tempDir = Paths.get(System.getProperty("java.io.tmpdir"));
        removeLeftoversInBackground(tempDir, libraryName);
        return extractLibrary(in.readAllBytes(), libraryName, tempDir.resolve(EXTRACTION_DIRECTORY));
    }

    /**
     * Copy a native library into {@code directory} under a name derived from
     * its content, unless an identical copy is already there.
     *
     * <p>Loading a library locks its file on Windows, so a copy can be deleted
     * neither while the JVM that loaded it runs nor when it exits
     * ({@link java.io.File#deleteOnExit()} fails as well), and a new copy for
     * every start would pile up in the temporary directory. A copy named after
     * its content is the same for every start of the same build, and is used
     * again once it has been checked to hold exactly the same bytes.</p>
     *
     * @return The path of the copy to load.
     * @throws IOException If no copy could be written.
     */
    static Path extractLibrary(final byte[] library, final String libraryName, final Path directory) throws IOException {
        Files.createDirectories(directory);
        final String fileName = System.mapLibraryName(libraryName);
        final int extension = fileName.lastIndexOf('.');
        final String suffix = (extension >= 0) ? fileName.substring(extension) : "";
        final Path target = directory.resolve(libraryName + "-" + digest(library) + suffix);
        if (holds(target, library)) {
            return target;
        }
        // Written beside the target and moved into place, so that a JVM starting at the same time never loads a
        // partly written library
        final Path part = Files.createTempFile(directory, libraryName + "-", ".part");
        try {
            Files.write(part, library);
            try {
                Files.move(part, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (final AtomicMoveNotSupportedException e) {
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return target;
        } catch (final IOException e) {
            // Another JVM may have put the same library there first and be holding it
            if (holds(target, library)) {
                Files.deleteIfExists(part);
                return target;
            }
            if (Files.exists(part)) {
                part.toFile().deleteOnExit();
                return part;
            }
            throw e;
        }
    }

    /** Whether {@code file} exists and holds exactly {@code content}. */
    private static boolean holds(final Path file, final byte[] content) {
        try {
            return Files.isRegularFile(file) && (Files.size(file) == content.length)
                    && Arrays.equals(Files.readAllBytes(file), content);
        } catch (final IOException e) {
            return false;
        }
    }

    /** The start of the SHA-256 digest of {@code content}, in hexadecimal. */
    private static String digest(final byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content), 0, 12);
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available", e);
        }
    }

    /**
     * Delete, on a background thread, the copies of a library that earlier
     * versions extracted straight into the temporary directory with a random
     * name ({@code <library>-<digits>.tmp}) and could not delete. Copies still
     * loaded by a running JVM are locked and stay.
     */
    private static void removeLeftoversInBackground(final Path tempDir, final String libraryName) {
        final Thread cleaner = new Thread(() -> removeLeftovers(tempDir, libraryName), "Native library cleanup");
        cleaner.setDaemon(true);
        cleaner.setPriority(Thread.MIN_PRIORITY);
        cleaner.start();
    }

    static int removeLeftovers(final Path tempDir, final String libraryName) {
        int removed = 0;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(tempDir, libraryName + "-*.tmp")) {
            for (final Path file: files) {
                final String name = file.getFileName().toString();
                final String middle = name.substring(libraryName.length() + 1, name.length() - 4);
                if (middle.isEmpty() || ! middle.chars().allMatch(Character::isDigit)) {
                    continue;
                }
                try {
                    Files.delete(file);
                    removed++;
                } catch (final IOException e) {
                    // Still loaded by another JVM, or not ours to delete
                }
            }
        } catch (final IOException | RuntimeException e) {
            LOGGER.log(Level.FINE, "Could not look for old copies of " + libraryName, e);
        }
        return removed;
    }

    /** The directory of {@code java.io.tmpdir} that holds the extracted libraries. */
    private static final String EXTRACTION_DIRECTORY = "welt-native";
}

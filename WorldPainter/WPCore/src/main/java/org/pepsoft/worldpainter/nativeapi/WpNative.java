package org.pepsoft.worldpainter.nativeapi;

/**
 * Native declarations of the bridge to the Rust core library {@code welt_core}
 * (implemented in {@code welt-native/welt-core/src/jni.rs}).
 *
 * <p><strong>Return conventions</strong>:</p>
 * <ul>
 *     <li>Native functions are <em>pure, synchronous and work on whole tiles or
 *     areas</em>; nothing crosses JNI pixel by pixel.</li>
 *     <li>If Rust panics, a {@code java.lang.RuntimeException} is thrown in the
 *     JVM and {@link #JNI_ERROR} ({@code -1}) is returned.</li>
 *     <li>Otherwise checks return a code from {@link #WELT_ERROR_OK} to
 *     {@code WELT_ERROR_INTERNAL}, without an exception, and the caller
 *     decides what to do.</li>
 * </ul>
 *
 * <p><strong>Loading</strong>: the static initialiser calls
 * {@code NativeLoader.ensureLoaded()}, which extracts the library from
 * {@code natives/<os>-<arch>/} on the classpath to a temporary directory and
 * loads it. Only use this class once the matching switch of {@code Native}
 * ({@code wp.native.gen}, {@code wp.native.render} or {@code wp.native.export})
 * has confirmed that the library is available: if loading fails, initialising
 * the class throws {@code NoClassDefFoundError}.</p>
 *
 * <p>The methods are {@code static}, so the JNI functions receive a
 * {@code jclass} as second parameter, matching the {@code (env, jclass, ...)}
 * signatures in {@code jni.rs}.</p>
 */
public final class WpNative {
    /**
     * The expected version of the native bridge, which {@link #nativeVersion()}
     * must return (Rust counterpart: {@code jni::NATIVE_VERSION}).
     */
    public static final int EXPECTED_NATIVE_VERSION = 1;

    /**
     * The version of the {@code WpTileView} layout contract (Rust counterpart:
     * {@code abi::WP_TILE_VIEW_ABI_VERSION}).
     */
    public static final int WP_TILE_VIEW_ABI_VERSION = 1;

    /**
     * Code {@code WeltError::Ok} (Rust counterpart: {@code welt-core/src/error.rs}):
     * no error.
     */
    public static final int WELT_ERROR_OK = 0;

    /** Code {@code WeltError::NullPointer}: a required pointer was {@code null}. */
    public static final int WELT_ERROR_NULL_POINTER = 1;

    /** Code {@code WeltError::IllegalArgument}: an argument violates a documented invariant. */
    public static final int WELT_ERROR_ILLEGAL_ARGUMENT = 2;

    /** Code {@code WeltError::Internal}: an unexpected internal error. */
    public static final int WELT_ERROR_INTERNAL = 3;

    /**
     * Returned by an export after it has thrown an exception in the JVM (a Rust
     * panic becomes a {@code RuntimeException}).
     */
    public static final int JNI_ERROR = -1;

    static {
        NativeLoader.ensureLoaded();
    }

    /**
     * The version of the native bridge.
     *
     * @return The version of the native bridge, at least 1.
     * @throws java.lang.RuntimeException If Rust panics (returning
     *     {@link #JNI_ERROR}).
     */
    public static native int nativeVersion();

    /**
     * Check the length invariants of the {@code WpTileView} contract: each
     * length must be {@code 0} (data absent) or a positive multiple of
     * {@code TILE_SIZE * TILE_SIZE} (16,384: one tile, or several tiles for a
     * flat area buffer). Negative lengths are rejected.
     *
     * @param heightsLen The length of the height buffer, in entries.
     * @param terrainLen The length of the terrain buffer, in entries.
     * @param waterLen The length of the water level buffer, in entries.
     * @return {@link #WELT_ERROR_OK} if the invariants hold, and
     *     {@link #WELT_ERROR_ILLEGAL_ARGUMENT} otherwise, without an exception.
     * @throws java.lang.RuntimeException If Rust panics (returning
     *     {@link #JNI_ERROR}).
     */
    public static native int nativeTileViewCheck(int heightsLen, int terrainLen, int waterLen);

    private WpNative() {
        // Utility class
    }
}

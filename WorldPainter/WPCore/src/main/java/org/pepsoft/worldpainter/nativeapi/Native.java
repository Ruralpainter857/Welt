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

/**
 * Switches for the native Rust acceleration ({@code welt_core}) of terrain
 * generation, rendering and export.
 *
 * <p>Each is controlled by its own system property, read on every call (never
 * cached) so that it can be switched at run time, including during tests:</p>
 * <ul>
 *   <li>{@code wp.native.gen}: terrain generation (default {@code true});</li>
 *   <li>{@code wp.native.gen.ninePatch}: native NinePatch calculation, opt-in;</li>
 *   <li>{@code wp.native.render}: 2D rendering (default {@code false});</li>
 *   <li>{@code wp.native.export}: world export (default {@code false}).</li>
 * </ul>
 * <p>Native Frost and fluid flow exports are slower than Java at the moment and
 * also need {@code wp.native.export.frost} or {@code wp.native.export.fluidFlow}.
 * Native Resources export is on by default; see
 * {@link #isResourcesExportEnabled()}.</p>
 *
 * <p>Native operations fall back to Java when they are not available or do not
 * cover a case. When a switch is on but the native library is missing (see
 * {@link NativeLoader#isNativeAvailable()}), the Java path is used without
 * error.</p>
 *
 * <p>The value {@code "true"} is recognised regardless of case; any other
 * explicit value counts as {@code false}. An absent property takes the default
 * listed above.</p>
 */
public final class Native {
    /**
     * The system property for native terrain generation.
     */
    public static final String GEN_KEY = "wp.native.gen";

    /** Opt-in for the NinePatch generator, which can be slower than Java on some systems. */
    public static final String NINE_PATCH_GEN_KEY = "wp.native.gen.ninePatch";

    /**
     * The system property for native rendering.
     */
    public static final String RENDER_KEY = "wp.native.render";

    /**
     * The system property for native export.
     */
    public static final String EXPORT_KEY = "wp.native.export";

    /** Native Frost export, which is not faster and requires explicit opt-in alongside {@link #EXPORT_KEY}. */
    public static final String FROST_EXPORT_KEY = "wp.native.export.frost";
    /** Native Resources export, which is on by default; see {@link #isResourcesExportEnabled()}. */
    public static final String RESOURCES_EXPORT_KEY = "wp.native.export.resources";
    /** Native fluid flow export, which is not faster and requires explicit opt-in alongside {@link #EXPORT_KEY}. */
    public static final String FLUID_FLOW_EXPORT_KEY = "wp.native.export.fluidFlow";

    private static final String DEFAULT_VALUE = "false";
    private static final String DEFAULT_GEN_VALUE = "true";

    private Native() {
        // Utility class
        throw new AssertionError();
    }

    /**
     * Whether terrain generation should use native code.
     *
     * <p>Reads the system property {@code wp.native.gen} (default
     * {@code true}). The caller must also check
     * {@link NativeLoader#isNativeAvailable()}; when the library is missing the
     * Java path is used instead.</p>
     *
     * @return {@code true} if native terrain generation is enabled.
     */
    public static boolean isGenEnabled() {
        return Boolean.parseBoolean(System.getProperty(GEN_KEY, DEFAULT_GEN_VALUE));
    }

    /**
     * NinePatch has a separate opt-in because it regresses tile creation on some systems.
     */
    public static boolean isNinePatchGenEnabled() {
        return isGenEnabled()
                && Boolean.parseBoolean(System.getProperty(NINE_PATCH_GEN_KEY, DEFAULT_VALUE));
    }

    /**
     * Whether rendering should use native code.
     *
     * <p>Reads the system property {@code wp.native.render} (default
     * {@code false}). The caller must also check
     * {@link NativeLoader#isNativeAvailable()}; when the library is missing the
     * Java path is used instead.</p>
     *
     * @return {@code true} if native rendering is enabled.
     */
    public static boolean isRenderEnabled() {
        return Boolean.parseBoolean(System.getProperty(RENDER_KEY, DEFAULT_VALUE));
    }

    /**
     * Whether exports should use native code.
     *
     * <p>Reads the system property {@code wp.native.export} (default
     * {@code false}). The caller must also check
     * {@link NativeLoader#isNativeAvailable()}; when the library is missing the
     * Java path is used instead.</p>
     *
     * @return {@code true} if native export is enabled.
     */
    public static boolean isExportEnabled() {
        return Boolean.parseBoolean(System.getProperty(EXPORT_KEY, DEFAULT_VALUE));
    }

    public static boolean isFrostExportEnabled() {
        return isExportEnabled()
                && Boolean.parseBoolean(System.getProperty(FROST_EXPORT_KEY, DEFAULT_VALUE));
    }

    /**
     * Whether the Resources exporter may use its native path. It reproduces the Java result exactly and exports
     * faster, so unlike the other export paths it is on unless {@link #EXPORT_KEY} or {@link #RESOURCES_EXPORT_KEY}
     * is set to {@code false}.
     */
    public static boolean isResourcesExportEnabled() {
        return ! "false".equalsIgnoreCase(System.getProperty(EXPORT_KEY))
                && ! "false".equalsIgnoreCase(System.getProperty(RESOURCES_EXPORT_KEY));
    }

    public static boolean isFluidFlowExportEnabled() {
        return isExportEnabled()
                && Boolean.parseBoolean(System.getProperty(FLUID_FLOW_EXPORT_KEY, DEFAULT_VALUE));
    }

    /**
     * Enable or disable native terrain generation, for tests and diagnostics,
     * by setting the system property {@code wp.native.gen}.
     *
     * @param enabled {@code true} to enable native terrain generation.
     */
    public static void setGenEnabled(final boolean enabled) {
        System.setProperty(GEN_KEY, Boolean.toString(enabled));
    }

    /** Enables or disables the native NinePatch height-map kernel. */
    public static void setNinePatchGenEnabled(final boolean enabled) {
        System.setProperty(NINE_PATCH_GEN_KEY, Boolean.toString(enabled));
    }

    /**
     * Enable or disable native rendering, for tests and diagnostics, by setting
     * the system property {@code wp.native.render}.
     *
     * @param enabled {@code true} to enable native rendering.
     */
    public static void setRenderEnabled(final boolean enabled) {
        System.setProperty(RENDER_KEY, Boolean.toString(enabled));
    }

    /**
     * Enable or disable native export, for tests and diagnostics, by setting
     * the system property {@code wp.native.export}.
     *
     * @param enabled {@code true} to enable native export.
     */
    public static void setExportEnabled(final boolean enabled) {
        System.setProperty(EXPORT_KEY, Boolean.toString(enabled));
    }
}

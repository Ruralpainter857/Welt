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

/**
 * The Java interface to the native Rust libraries {@code welt_core} and {@code welt_slices}.
 *
 * <ul>
 *   <li>{@link org.pepsoft.worldpainter.nativeapi.NativeLoader} loads the native libraries lazily and tolerates
 *       failure ({@code System.loadLibrary}, falling back to extracting a classpath resource to a temporary
 *       file);</li>
 *   <li>{@link org.pepsoft.worldpainter.nativeapi.Native} and
 *       {@link org.pepsoft.worldpainter.nativeapi.NativeFeatures} hold the switches that enable or disable each native
 *       path at run time.</li>
 * </ul>
 *
 * <p>Principles:</p>
 * <ul>
 *   <li>loading never throws: if it fails, the application quietly uses the existing Java code;</li>
 *   <li>JNI calls are confined to a few binding classes, such as {@code WpNative}, {@code NativeSlices} and
 *       {@code TileView}, to keep the native surface small;</li>
 *   <li>native code must produce exactly the same results as the Java code it replaces.</li>
 * </ul>
 */
package org.pepsoft.worldpainter.nativeapi;

/*
 * To change this license header, choose License Headers in Project Properties.
 * To change this template file, choose Tools | Templates
 * and open the template in the editor.
 */
package org.pepsoft.worldpainter.themes;

import org.pepsoft.worldpainter.Terrain;
import org.pepsoft.worldpainter.Tile;
import org.pepsoft.worldpainter.layers.Layer;

import java.util.Map;
import java.util.SortedMap;

/**
 * The appearance side of {@link SimpleTheme}: what a theme contributes to how a tile looks.
 *
 * <p>A theme does not compute colours itself. {@code Terrain.getColour(...)} and the layer renderers compute them from
 * the state the theme paints into the tile. What the theme contributes is:
 * <ol>
 * <li>the choice of terrain for each coordinate, {@link #getTerrain(int, int, int)}, randomised with Perlin noise;</li>
 * <li>painting that state into the tile, {@link #apply(Tile, int, int)}, which sets the terrain (which determines the
 * pixel colour) and the layer values (which the layer renderers draw);</li>
 * <li>the read only configuration that drives both: terrain ranges, appearance flags, layer maps, discrete values,
 * height bounds and seed.</li>
 * </ol>
 *
 * <p>Tile creation, the theme being reapplied after each brush stroke or operation, the height map import preview and
 * the theme editors use this side. Exports use the same painted state to choose blocks, which is why
 * {@link ThemeBlockMapper} extends this interface rather than repeating these methods.
 *
 * <p>Contract, which native implementations must follow exactly:
 * <ul>
 * <li>The configuration accessors are pure reads. The collections they return belong to the implementation and must
 * only be changed through the dedicated mutators.</li>
 * <li>{@link #getTerrain(int, int, int)} is a pure function: the same coordinates, height, seed and configuration give
 * the same terrain, regardless of the order of calls.</li>
 * <li>{@link #apply(Tile, int, int)} only reads the tile and the theme, and only writes the tile at the requested
 * coordinates.</li>
 * <li>Implementations need not be thread safe, like {@link SimpleTheme}.</li>
 * <li>This interface is deliberately not {@code Serializable}: the serialised form of {@link SimpleTheme} is governed
 * by {@link Theme} and its declared {@code serialVersionUID}.</li>
 * </ul>
 *
 * @see ThemeBlockMapper
 * @see SimpleTheme
 */
public interface ThemeColourer {
    /**
     * Paint the state of the theme at the specified coordinates of a tile: the selected terrain and the layer values
     * derived from the filters. The coordinates are relative to the tile. The same contract as
     * {@link Theme#apply(Tile, int, int)}.
     *
     * @param tile The tile to paint.
     * @param x The X coordinate relative to the tile.
     * @param y The Y coordinate relative to the tile.
     */
    void apply(Tile tile, int x, int y);

    /**
     * Select the terrain for a coordinate and height: the terrain ranges, beaches ({@link #isBeaches()}) around
     * {@link #getWaterHeight()}, and Perlin noise randomisation ({@link #isRandomise()}) when enabled.
     *
     * <p>The caller must pass a height already clamped to [{@link #getMinHeight()}, {@link #getMaxHeight()} - 1], as
     * {@link #apply(Tile, int, int)} does.
     *
     * @param x The absolute X coordinate in the world.
     * @param y The absolute Y coordinate in the world.
     * @param height The height, already clamped to [{@link #getMinHeight()}, {@link #getMaxHeight()} - 1].
     * @return The selected terrain; never {@code null} as long as the terrain ranges are intact.
     */
    Terrain getTerrain(int x, int y, int height);

    /**
     * The seed of the Perlin noise that randomises the terrain selection. The same as {@link Theme#getSeed()}.
     *
     * @return The seed of the theme.
     */
    long getSeed();

    /**
     * The water level, around which {@link #getTerrain} places beaches. The same as {@link Theme#getWaterHeight()}.
     *
     * @return The water height of the theme.
     */
    int getWaterHeight();

    /**
     * The lowest valid height of the theme. The same as {@link Theme#getMinHeight()}.
     *
     * @return The minimum height.
     */
    int getMinHeight();

    /**
     * The highest valid height of the theme, exclusive. The same as {@link Theme#getMaxHeight()}.
     *
     * @return The maximum height.
     */
    int getMaxHeight();

    /**
     * Whether the terrain selection is randomised with Perlin noise.
     *
     * @return {@code true} if the terrain selection is randomised.
     */
    boolean isRandomise();

    /**
     * Whether sand beaches are painted around the water level.
     *
     * @return {@code true} if beaches are painted.
     */
    boolean isBeaches();

    /**
     * The terrain for each height range, which decides the terrain, and therefore the colour and the exported blocks,
     * of each coordinate.
     *
     * @return The sorted map of heights to terrains. It belongs to the implementation; change it only through
     *     {@link ThemeBlockMapper#setTerrainRanges(SortedMap)}.
     */
    SortedMap<Integer, Terrain> getTerrainRanges();

    /**
     * The layer for each filter: each filter selected by height provides the layer value painted by {@link #apply},
     * which the layer renderers draw and the layer exporters turn into blocks.
     *
     * @return The map of filters to layers. May be {@code null} or empty; it belongs to the implementation.
     */
    Map<Filter, Layer> getLayerMap();

    /**
     * The discrete value for each layer: for a layer listed here, the painted value is the discrete value when the
     * filter passes the threshold, and the default value of the layer otherwise. For instance a biome chosen in a
     * layer dialog becomes the biome written by the export.
     *
     * @return The map of layers to discrete values. May be {@code null}; it belongs to the implementation.
     */
    Map<Layer, Integer> getDiscreteValues();
}

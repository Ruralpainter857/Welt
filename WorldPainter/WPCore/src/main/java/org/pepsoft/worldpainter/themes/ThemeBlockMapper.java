/*
 * To change this license header, choose License Headers in Project Properties.
 * To change this template file, choose Tools | Templates
 * and open the template in the editor.
 */
package org.pepsoft.worldpainter.themes;

import org.pepsoft.worldpainter.Terrain;
import org.pepsoft.worldpainter.layers.Layer;

import java.util.Map;
import java.util.SortedMap;

/**
 * The export side of {@link SimpleTheme}: what a theme contributes to the blocks of an exported world.
 *
 * <p>Exports do not ask the theme for blocks one by one. The chunk factory reads the terrain the theme painted into the
 * tile and turns it into materials with {@code Terrain.getMaterial(...)}, and the layer exporters turn the layer values
 * the theme painted into blocks. This interface extends {@link ThemeColourer} because that painted state is the same
 * one that determines colours. What the theme adds for exports is the configuration that decides which blocks those
 * terrains and layers produce, and the mutators with which the map importer sets up the themes of imported Nether and
 * End dimensions.
 *
 * <p>Contract, which native implementations must follow exactly:
 * <ul>
 * <li>The mutators change the mapping of terrains and layers to blocks and rebuild the internal caches; they never
 * change the serialised form.</li>
 * <li>After reconfiguration, {@link #apply} and {@link #getTerrain} must remain reproducible.</li>
 * <li>Implementations need not be thread safe, like {@link SimpleTheme}.</li>
 * <li>This interface is deliberately not {@code Serializable}: the serialised form of {@link SimpleTheme} is governed
 * by {@link Theme} and its declared {@code serialVersionUID}.</li>
 * </ul>
 *
 * @see ThemeColourer
 * @see SimpleTheme
 */
public interface ThemeBlockMapper extends ThemeColourer {
    /**
     * Replace the terrain for each height range, which decides the terrains, and therefore the exported blocks, the
     * theme selects for each coordinate, and rebuild the internal tables.
     *
     * <p>The same contract as {@code SimpleTheme.setTerrainRanges}: the map must not be {@code null} or empty, nor
     * contain {@code null} values, and the lowest range is moved below {@link #getMinHeight()}.
     *
     * @param terrainRanges The sorted map of heights to terrains.
     */
    void setTerrainRanges(SortedMap<Integer, Terrain> terrainRanges);

    /**
     * Replace the layer for each filter, which decides which layers are painted and then exported as blocks by the
     * layer exporters, and rebuild the layer value caches. {@code null} or an empty map disables the layers of the
     * theme. The same contract as {@code SimpleTheme.setLayerMap}.
     *
     * @param layerMap The map of filters to layers, or {@code null} for no layers.
     */
    void setLayerMap(Map<Filter, Layer> layerMap);
}

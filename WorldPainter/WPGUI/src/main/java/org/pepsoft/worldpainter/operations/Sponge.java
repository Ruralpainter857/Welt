/*
 * To change this template, choose Tools | Templates
 * and open the template in the editor.
 */
package org.pepsoft.worldpainter.operations;

import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.FluidBrushAccess;
import org.pepsoft.worldpainter.HeightMapTileFactory;
import org.pepsoft.worldpainter.TileFactory;
import org.pepsoft.worldpainter.WorldPainterView;
import org.pepsoft.worldpainter.layers.FloodWithLava;
import org.pepsoft.worldpainter.nativeapi.Native;
import org.pepsoft.worldpainter.nativeapi.NativeLoader;
import org.pepsoft.worldpainter.brushes.BitmapBrush;
import org.pepsoft.worldpainter.brushes.Brush;
import org.pepsoft.worldpainter.brushes.RotatedBrush;
import org.pepsoft.worldpainter.brushes.SymmetricBrush;
import org.pepsoft.worldpainter.nativeapi.NativeFeatures;

import javax.swing.*;

/**
 *
 * @author pepijn
 */
public class Sponge extends AbstractBrushOperation {
    public Sponge(WorldPainterView view) {
        super("Sponge", "Dry up or reset water and lava", view, 100, "operation.sponge");
    }

    @Override
    public JPanel getOptionsPanel() {
        return OPTIONS_PANEL;
    }

    @Override
    protected void tick(int centreX, int centreY, boolean inverse, boolean first, float dynamicLevel) {
        final Dimension dimension = getDimension();
        if (dimension == null) {
            // Probably some kind of race condition
            return;
        }
        final int waterHeight, minHeight = dimension.getMinHeight();
        final TileFactory tileFactory = dimension.getTileFactory();
        if (tileFactory instanceof HeightMapTileFactory) {
            waterHeight = ((HeightMapTileFactory) tileFactory).getWaterHeight();
        } else {
            // If we can't determine the water height disable the inverse
            // functionality, which resets to the default water height
            waterHeight = -1;
        }
        dimension.setEventsInhibited(true);
        try {
            final int radius = getEffectiveRadius();
            if (!applyNativeSponge(dimension, centreX, centreY, radius,
                    inverse, waterHeight)) {
                for (int dx = -radius; dx <= radius; dx++) {
                    for (int dy = -radius; dy <= radius; dy++) {
                        if (getStrength(centreX, centreY, centreX + dx, centreY + dy) != 0f) {
                            if (inverse) {
                                if (waterHeight != -1) {
                                    dimension.setWaterLevelAt(centreX + dx, centreY + dy, waterHeight);
                                    dimension.setBitLayerValueAt(FloodWithLava.INSTANCE, centreX + dx, centreY + dy, false);
                                }
                            } else {
                                dimension.setWaterLevelAt(centreX + dx, centreY + dy, minHeight);
                            }
                        }
                    }
                }
            }
        } finally {
            dimension.setEventsInhibited(false);
        }
    }

    private boolean applyNativeSponge(Dimension dimension, int centreX, int centreY,
                                      int radius, boolean inverse, int waterHeight) {
        final long diameterLong = 2L * radius + 1L;
        if (diameterLong > 255 && diameterLong <= 1024 && radius >= 0
                && getClass() == Sponge.class && NativeFeatures.isEnabled(NativeFeatures.LARGE_FLUID_BRUSH) && getFilter() == null) {
            Brush brush = getBrush();
            if (!(brush instanceof SymmetricBrush || brush instanceof RotatedBrush || brush.getClass() == BitmapBrush.class)
                    || (long) centreX - radius < Integer.MIN_VALUE || (long) centreY - radius < Integer.MIN_VALUE) return false;
            return FluidBrushAccess.tryApplySampled(dimension, centreX - radius, centreY - radius,
                    (int) diameterLong, (int) diameterLong,
                    (x, y) -> getStrength(centreX, centreY, x, y), inverse, waterHeight);
        }
        if (radius < 0 || diameterLong > 255L || !Native.isGenEnabled()
                || !NativeLoader.areSlicesAvailable()) {
            return false;
        }
        final int diameter = (int) diameterLong;
        final int area = diameter * diameter;
        ensureNativeBuffers(area);

        int index = 0;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dy = -radius; dy <= radius; dy++) {
                nativeStrengths[index++] = getStrength(
                        centreX, centreY, centreX + dx, centreY + dy);
            }
        }
        FluidBrushAccess.apply(dimension, centreX - radius, centreY - radius,
                diameter, diameter, nativeStrengths, inverse, waterHeight);
        return true;
    }

    private void ensureNativeBuffers(int area) {
        if (nativeStrengths == null || nativeStrengths.length != area) {
            nativeStrengths = new float[area];
        }
    }

    private static final JPanel OPTIONS_PANEL = new StandardOptionsPanel("Sponge", "<ul><li>Left-click to remove water and lava<li>Right-click to reset to the default fluid type and height</ul>");
    private float[] nativeStrengths;
}

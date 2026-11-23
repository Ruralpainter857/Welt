/*
 * To change this template, choose Tools | Templates
 * and open the template in the editor.
 */

package org.pepsoft.worldpainter.operations;

import org.pepsoft.util.PerlinNoise;
import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.MountainAccess;
import org.pepsoft.worldpainter.WorldPainter;
import org.pepsoft.worldpainter.brushes.Brush;
import org.pepsoft.worldpainter.brushes.BitmapBrush;
import org.pepsoft.worldpainter.brushes.RotatedBrush;
import org.pepsoft.worldpainter.brushes.SymmetricBrush;
import org.pepsoft.worldpainter.nativeapi.Native;
import org.pepsoft.worldpainter.nativeapi.NativeLoader;
import org.pepsoft.worldpainter.nativeapi.NativeSlices;
import org.pepsoft.worldpainter.nativeapi.NativeFeatures;

import javax.swing.*;

import static org.pepsoft.worldpainter.Constants.MEDIUM_BLOBS;

/**
 *
 * @author pepijn
 */
public class RaiseMountain extends AbstractBrushOperation {
    public RaiseMountain(WorldPainter view) {
        super("Raise Mountain", "Raises a mountain out of the ground", view, 100, "operation.raiseMountain", "mountain");
        options = new TerrainShapingOptions<>();
        options.setApplyTheme(true); // This has historically been the default for this operation
        optionsPanel = new TerrainShapingOptionsPanel("Mountain", "<ul><li>Left-click to raise a mountain in the shape of the brush and its base at bedrock<li>Right-click to dig a hole in the shape of the brush and its base at build height</ul>", options);
    }

    @Override
    public JPanel getOptionsPanel() {
        return optionsPanel;
    }

    @Override
    protected void tick(int centreX, int centreY, boolean inverse, boolean first, float dynamicLevel) {
        final Dimension dimension = getDimension();
        if (dimension == null) {
            // Probably some kind of race condition
            return;
        }
        final float adjustment = (float) Math.pow(getLevel() * dynamicLevel * 2, 2.0);
        final int minZ = dimension.getMinHeight(), maxRange = dimension.getMaxHeight() - 1 - minZ;
        float peakHeight = dimension.getHeightAt(centreX + peakDX, centreY + peakDY) - minZ + (inverse ? -adjustment : adjustment);
        if (peakHeight < 0) {
            peakHeight = 0;
        } else if (peakHeight > maxRange) {
            peakHeight = maxRange;
        }
        dimension.setEventsInhibited(true);
        try {
            final int radius = getEffectiveRadius();
            final boolean applyTheme = options.isApplyTheme();
            if (!applyNativeMountain(dimension, centreX, centreY, radius,
                    inverse, minZ, maxRange, peakHeight, applyTheme)) {
                for (int x = centreX - radius; x <= centreX + radius; x++) {
                    for (int y = centreY - radius; y <= centreY + radius; y++) {
                        final float currentHeight = dimension.getHeightAt(x, y);
                        final float targetHeight = getTargetHeight(minZ, maxRange, centreX, centreY, x, y, peakHeight, inverse);
                        if (inverse ? (targetHeight < currentHeight) : (targetHeight > currentHeight)) {
    //                        float strength = calcStrength(centerX, centerY, x, y);
    //                        float newHeight = strength * targetHeight  + (1f - strength) * currentHeight;
                            dimension.setHeightAt(x, y, targetHeight);
                            if (applyTheme) {
                                dimension.applyTheme(x, y);
                            }
                        }
                    }
                }
            }
        } finally {
            dimension.setEventsInhibited(false);
        }
    }

    private boolean applyNativeMountain(Dimension dimension, int centreX, int centreY,
                                        int radius, boolean inverse, int minZ, int maxRange,
                                        float peakHeight, boolean applyTheme) {
        if (radius > 127 && NativeFeatures.isEnabled(NativeFeatures.LARGE_HEIGHT_BRUSH)
                && Native.isGenEnabled() && NativeLoader.areSlicesAvailable()) {
            long sideLong = 2L * radius + 1L;
            Brush brush = getBrush();
            if (sideLong > 1024 || getFilter() != null || !(brush instanceof SymmetricBrush || brush instanceof RotatedBrush
                    || brush.getClass() == BitmapBrush.class)) return false;
            int side = (int) sideLong, area = side * side;
            if (nativeStrengths == null || nativeStrengths.length != area) nativeStrengths = new float[area];
            for (int x = 0; x < side; x++) for (int y = 0; y < side; y++)
                nativeStrengths[x * side + y] = brush.getFullStrength(x - radius, y - radius);
            // Refused large frames retain the complete Java traversal, including custom tile callbacks.
            return applyTheme
                    ? MountainAccess.tryApplyThemed(dimension, centreX - radius, centreY - radius, side,
                            nativeStrengths, peakHeight, peakFactor, inverse)
                    : MountainAccess.tryApply(dimension, centreX - radius, centreY - radius, side,
                            nativeStrengths, peakHeight, peakFactor, inverse);
        }
        // Unsupported themes retain the original ordered Java application.
        if (applyTheme && NativeFeatures.isEnabled(NativeFeatures.THEMED_MOUNTAIN) && radius >= 64 && radius <= 127
                && Native.isGenEnabled() && NativeLoader.areSlicesAvailable()) {
            int side = radius * 2 + 1, area = side * side;
            if (nativeStrengths == null || nativeStrengths.length != area) nativeStrengths = new float[area];
            for (int x = 0; x < side; x++) for (int y = 0; y < side; y++)
                nativeStrengths[x * side + y] = getBrush().getFullStrength(x - radius, y - radius);
            if (MountainAccess.tryApplyThemed(dimension, centreX - radius, centreY - radius, side,
                    nativeStrengths, peakHeight, peakFactor, inverse)) return true;
        }
        if (!applyTheme && radius >= 0 && radius <= 255 && dimension.getClass() == Dimension.class
                && (getBrush() instanceof org.pepsoft.worldpainter.brushes.SymmetricBrush
                    || getBrush() instanceof org.pepsoft.worldpainter.brushes.RotatedBrush)
                && Native.isGenEnabled() && NativeLoader.areSlicesAvailable()) {
            int side = radius * 2 + 1, area = side * side;
            if (nativeStrengths == null || nativeStrengths.length != area) nativeStrengths = new float[area];
            for (int dx = 0; dx < side; dx++) for (int dy = 0; dy < side; dy++)
                nativeStrengths[dx * side + dy] = getBrush().getFullStrength(dx - radius, dy - radius);
            if (MountainAccess.tryApply(dimension, centreX - radius, centreY - radius, side,
                    nativeStrengths, peakHeight, peakFactor, inverse)) return true;
        }
        final long diameterLong = 2L * radius + 1L;
        if (radius < 0 || diameterLong > 255L || !Native.isGenEnabled()
                || !NativeLoader.areSlicesAvailable()) {
            return false;
        }
        final int diameter = (int) diameterLong;
        final int area = diameter * diameter;
        ensureNativeBuffers(area);

        final Brush brush = getBrush();
        int index = 0;
        for (int x = centreX - radius; x <= centreX + radius; x++) {
            for (int y = centreY - radius; y <= centreY + radius; y++) {
                nativeHeights[index] = dimension.getHeightAt(x, y);
                nativeStrengths[index] = brush.getFullStrength(x - centreX, y - centreY);
                index++;
            }
        }

        if (!NativeSlices.applyRaiseMountain(centreX - radius, centreY - radius,
                diameter, diameter, minZ, maxRange, peakHeight, peakFactor,
                inverse, MEDIUM_BLOBS, 67L, nativeHeights, nativeStrengths, nativeModified)) {
            return false;
        }

        index = 0;
        for (int x = centreX - radius; x <= centreX + radius; x++) {
            for (int y = centreY - radius; y <= centreY + radius; y++) {
                if (nativeModified[index] != 0) {
                    dimension.setHeightAt(x, y, nativeHeights[index]);
                    if (applyTheme) {
                        dimension.applyTheme(x, y);
                    }
                }
                index++;
            }
        }
        return true;
    }

    private void ensureNativeBuffers(int area) {
        if (nativeHeights == null || nativeHeights.length != area) {
            nativeHeights = new float[area];
            nativeStrengths = new float[area];
            nativeModified = new byte[area];
        }
    }
    
    @Override
    protected final void brushChanged(Brush brush) {
        super.brushChanged(brush);
        if (brush == null) {
            return;
        }

        // Some calculations to support brushes where the centre point is not
        // the brightest point and/or where the brightest point is less than 1.0
        final int radius = getEffectiveRadius();
        float strength = brush.getFullStrength(0, 0);
        if (strength == 1.0f) {
            peakDX = 0;
            peakDY = 0;
            peakFactor = 1.0f;
//            System.out.println("Peak: 1.0 @ " + peakDX + ", " + peakDY);
            return;
        }
        float highestStrength = 0.0f;
        for (int r = 1; r <= radius; r++) {
            for (int i = -r + 1; i <= r; i++) {
                strength = brush.getFullStrength(i, -r);
                if (strength > highestStrength) {
                    peakDX = i;
                    peakDY = -r;
                    peakFactor = 1.0f / strength;
                    highestStrength = strength;
                    if (strength == 1.0f) {
//                        System.out.println("Peak: 1.0 @ " + peakDX + ", " + peakDY);
                        return;
                    }
                }
                strength = brush.getFullStrength(r, i);
                if (strength > highestStrength) {
                    peakDX = r;
                    peakDY = i;
                    peakFactor = 1.0f / strength;
                    highestStrength = strength;
                    if (strength == 1.0f) {
//                        System.out.println("Peak: 1.0 @ " + peakDX + ", " + peakDY);
                        return;
                    }
                }
                strength = brush.getFullStrength(-i, r);
                if (strength > highestStrength) {
                    peakDX = -i;
                    peakDY = r;
                    peakFactor = 1.0f / strength;
                    highestStrength = strength;
                    if (strength == 1.0f) {
//                        System.out.println("Peak: 1.0 @ " + peakDX + ", " + peakDY);
                        return;
                    }
                }
                strength = brush.getFullStrength(-r, -i);
                if (strength > highestStrength) {
                    peakDX = -r;
                    peakDY = -i;
                    peakFactor = 1.0f / strength;
                    highestStrength = strength;
                    if (strength == 1.0f) {
//                        System.out.println("Peak: 1.0 @ " + peakDX + ", " + peakDY);
                        return;
                    }
                }
            }
        }
//        System.out.println("Peak: " + highestStrength + " @ " + peakDX + ", " + peakDY);
    }

    /**
     * Calculate the target height for the mountain at a particular location. Note that {@code peakHeight} is the
     * absolute height above bedrock (not above z == 0) of the peak.
     */
    private float getTargetHeight(int minZ, int maxRange, int centerX, int centerY, int x, int y, float peakHeight, boolean undo) {
        return (undo
            ? Math.max(maxRange - (maxRange - peakHeight) * peakFactor * getNoisyStrength(x, y, getBrush().getFullStrength(x - centerX, y - centerY)), 0)
            : Math.min(peakHeight * peakFactor * getNoisyStrength(x, y, getBrush().getFullStrength(x - centerX, y - centerY)), maxRange)) + minZ;
    }
    
    private float getNoisyStrength(int x, int y, float strength) {
        float allowableNoiseRange = (0.5f - Math.abs(strength - 0.5f)) / 5;
        float noise = perlinNoise.getPerlinNoise(x / MEDIUM_BLOBS, y / MEDIUM_BLOBS);
        strength = strength + noise * allowableNoiseRange * strength;
        if (strength < 0.0) {
            return 0.0f;
        } else if (strength > 1.0) {
            return 1.0f;
        } else {
            return strength;
        }
    }
    
    private final PerlinNoise perlinNoise = new PerlinNoise(67);
    private final TerrainShapingOptions<RaiseMountain> options;
    private final TerrainShapingOptionsPanel optionsPanel;
    private int peakDX, peakDY;
    private float peakFactor;
    private float[] nativeHeights;
    private float[] nativeStrengths;
    private byte[] nativeModified;
}

package org.pepsoft.worldpainter;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.pepsoft.worldpainter.nativeapi.Native;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** The native viewport renderer is on by default and can be switched off by either of its settings. */
public class NativeViewportSwitchTest {
    private String viewport, render;

    @Before
    public void saveProperties() {
        viewport = System.getProperty("welt.native.viewport");
        render = System.getProperty(Native.RENDER_KEY);
        System.clearProperty("welt.native.viewport");
        System.clearProperty(Native.RENDER_KEY);
    }

    @After
    public void restoreProperties() {
        restore("welt.native.viewport", viewport);
        restore(Native.RENDER_KEY, render);
    }

    @Test
    public void enabledUnlessSwitchedOff() {
        assertTrue(TileRenderer.isNativeViewportEnabled());
        System.setProperty("welt.native.viewport", "false");
        assertFalse(TileRenderer.isNativeViewportEnabled());
        System.clearProperty("welt.native.viewport");
        System.setProperty(Native.RENDER_KEY, "false");
        assertFalse(TileRenderer.isNativeViewportEnabled());
        System.setProperty(Native.RENDER_KEY, "true");
        assertTrue(TileRenderer.isNativeViewportEnabled());
    }

    @Test
    public void featuresAreOnUnlessSetToFalse() {
        final String property = "welt.test.nativeFeature";
        assertTrue(org.pepsoft.worldpainter.nativeapi.NativeFeatures.isEnabled(property));
        System.setProperty(property, "FALSE");
        try {
            assertFalse(org.pepsoft.worldpainter.nativeapi.NativeFeatures.isEnabled(property));
        } finally {
            System.clearProperty(property);
        }
    }

    private static void restore(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }
}

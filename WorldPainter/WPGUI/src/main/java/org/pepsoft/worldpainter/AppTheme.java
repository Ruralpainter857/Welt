package org.pepsoft.worldpainter;

import com.formdev.flatlaf.FlatDarkLaf;
import com.formdev.flatlaf.FlatLaf;
import com.formdev.flatlaf.FlatLightLaf;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * The light and dark themes of the user interface, both built on FlatLaf, and the choice between them: the one the
 * operating system uses, unless the user picked one in the preferences.
 */
public final class AppTheme {
    private AppTheme() {
        // Utility class
    }

    /**
     * Install the theme a look and feel setting stands for. Must be called on the event dispatch thread, before any
     * window is created.
     *
     * @return {@code true} if the dark theme was installed.
     */
    public static boolean install(Configuration.LookAndFeel setting) {
        final boolean dark = isDark(setting);
        FlatLaf.setGlobalExtraDefaults(Map.of("@accentColor", ACCENT_COLOUR));
        final boolean installed = dark ? FlatDarkLaf.setup() : FlatLightLaf.setup();
        if (! installed) {
            logger.warn("Could not install the {} theme", dark ? "dark" : "light");
            return false;
        }
        // A restrained, flat look: slightly rounded controls, thin scroll bars and separated tabs
        UIManager.put("Component.arc", 6);
        UIManager.put("Button.arc", 6);
        UIManager.put("TextComponent.arc", 6);
        UIManager.put("Component.focusWidth", 1);
        UIManager.put("ScrollBar.width", 12);
        UIManager.put("ScrollBar.thumbArc", 999);
        UIManager.put("ScrollBar.thumbInsets", new java.awt.Insets(2, 2, 2, 2));
        UIManager.put("ScrollBar.showButtons", false);
        UIManager.put("TabbedPane.showTabSeparators", true);
        UIManager.put("TabbedPane.tabHeight", 28);
        // Unselected tabs with an icon show only the icon, so that narrow tool panels keep all their tabs in view
        UIManager.put("TabbedPane.tabWidthMode", "compact");
        UIManager.put("ToolBar.separatorWidth", 9);
        UIManager.put("SplitPane.dividerSize", 6);
        // The selected tool, brush or paint stands out in a tint of the accent colour
        UIManager.put("ToggleButton.toolbar.selectedBackground", new java.awt.Color(dark ? 0x2c4a6e : 0xcfe0f6));
        UIManager.put("ToggleButton.toolbar.selectedForeground", UIManager.getColor("Button.foreground"));
        darkInstalled = dark;
        return dark;
    }

    /** Whether the dark theme is the one in use. */
    public static boolean isDarkInstalled() {
        return darkInstalled;
    }

    /** Whether a look and feel setting stands for the dark theme. */
    public static boolean isDark(Configuration.LookAndFeel setting) {
        if (setting == null) {
            return systemPrefersDark();
        }
        return switch (setting) {
            case SYSTEM -> systemPrefersDark();
            case DARK, DARK_METAL, DARK_NIMBUS -> true;
            case LIGHT, METAL, NIMBUS -> false;
        };
    }

    /**
     * Whether the operating system is set to a dark appearance for applications: on Windows the "app mode" of the
     * personalisation settings, on macOS the dark appearance, and elsewhere the GNOME colour scheme. Anything that
     * cannot be determined counts as light.
     */
    public static boolean systemPrefersDark() {
        final String os = System.getProperty("os.name", "").toLowerCase();
        if (os.startsWith("windows")) {
            final String value = run("reg", "query", "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
                    "/v", "AppsUseLightTheme");
            return (value != null) && value.matches("(?s).*AppsUseLightTheme\\s+REG_DWORD\\s+0x0+\\b.*");
        } else if (os.startsWith("mac")) {
            final String value = run("defaults", "read", "-g", "AppleInterfaceStyle");
            return (value != null) && value.trim().equalsIgnoreCase("dark");
        } else {
            final String scheme = run("gsettings", "get", "org.gnome.desktop.interface", "color-scheme");
            if ((scheme != null) && scheme.contains("dark")) {
                return true;
            }
            final String theme = run("gsettings", "get", "org.gnome.desktop.interface", "gtk-theme");
            return (theme != null) && theme.toLowerCase().contains("dark");
        }
    }

    /** The standard output of a short command, or {@code null} if it could not be run or failed. */
    private static String run(String... command) {
        try {
            final Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            final StringBuilder output = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                    output.append(line).append('\n');
                }
            }
            if (! process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroy();
                return null;
            }
            return (process.exitValue() == 0) ? output.toString() : null;
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private static volatile boolean darkInstalled;

    private static final String ACCENT_COLOUR = "#2f7bd6";
    private static final Logger logger = LoggerFactory.getLogger(AppTheme.class);
}

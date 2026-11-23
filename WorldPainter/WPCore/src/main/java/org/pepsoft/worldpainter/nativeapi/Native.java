/*
 * WorldPainter - une application de peinture de cartes pour Minecraft.
 * Copyright (C) 2025 le projet Welt et contributeurs de WorldPainter.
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
 * Feature flags d'activation de l'accélération native Rust ({@code welt_core}),
 * par partie: génération, rendu et export.
 *
 * <p>Chaque partie est contrôlé par une propriété système distincte, lue à la
 * volée (pas de mise en cache) afin de permettre une <strong>bascule
 * réversible</strong> à l'exécution, y compris en cours de test :</p>
 * <ul>
 *   <li>{@code wp.native.gen} : génération de terrain (défaut : {@code true}) ;</li>
 *   <li>{@code wp.native.gen.ninePatch} : calcul NinePatch natif, opt-in ;</li>
 *   <li>{@code wp.native.render} : rendu 2D (défaut : {@code false}) ;</li>
 *   <li>{@code wp.native.export} : export de monde (défaut : {@code false}).</li>
 * </ul>
 * <p>Les chemins Frost et Resources restent en Java avec le seul flag export :
 * leurs benchmarks natifs sont actuellement plus lents. Pour les mesurer
 * séparément, activer aussi {@code wp.native.export.frost} ou
 * {@code wp.native.export.resources}.</p>
 *
 * <p>La génération native est activée par défaut ; le rendu et l'export restent
 * désactivés par défaut. Chaque valeur peut être remplacée par une propriété
 * système. Les opérations natives gardent un repli Java lorsqu'elles ne sont
 * pas disponibles ou ne couvrent pas le cas. Si le flag de génération est actif
 * mais que la bibliothèque native est absente (voir
 * {@link NativeLoader#isNativeAvailable()}), le repli est <em>silencieux</em>
 * vers le chemin Java : l'accélération ne provoque pas d'erreur.</p>
 *
 * <p>La valeur {@code "true"} est reconnue sans distinction de casse ; toute
 * autre valeur explicite est traitée comme {@code false}. Une propriété absente
 * utilise la valeur par défaut du partie indiqué ci-dessus.</p>
 */
public final class Native {
    /**
     * Clé de propriété système du partie « génération ».
     */
    public static final String GEN_KEY = "wp.native.gen";

    /** Opt-in for the NinePatch generator, which can be slower than Java on some systems. */
    public static final String NINE_PATCH_GEN_KEY = "wp.native.gen.ninePatch";

    /**
     * Clé de propriété système du partie « rendu ».
     */
    public static final String RENDER_KEY = "wp.native.render";

    /**
     * Clé de propriété système du partie « export ».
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
        // Classe utilitaire : pas d'instanciation.
        throw new AssertionError("Non instanciable");
    }

    /**
     * Indique si le partie « génération » doit utiliser l'accélération native.
     *
     * <p>Lit la propriété système {@code wp.native.gen} (défaut :
     * {@code true}). L'appelant doit également vérifier
     * {@link NativeLoader#isNativeAvailable()} : en cas de bibliothèque
     * absente, le repli est silencieux vers le chemin Java.</p>
     *
     * @return {@code true} si la génération native est activée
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
     * Indique si le partie « rendu » doit utiliser l'accélération native.
     *
     * <p>Lit la propriété système {@code wp.native.render} (défaut :
     * {@code false}). L'appelant doit également vérifier
     * {@link NativeLoader#isNativeAvailable()} : en cas de bibliothèque
     * absente, le repli est silencieux vers le chemin Java.</p>
     *
     * @return {@code true} si le rendu natif est activé
     */
    public static boolean isRenderEnabled() {
        return Boolean.parseBoolean(System.getProperty(RENDER_KEY, DEFAULT_VALUE));
    }

    /**
     * Indique si le partie « export » doit utiliser l'accélération native.
     *
     * <p>Lit la propriété système {@code wp.native.export} (défaut :
     * {@code false}). L'appelant doit également vérifier
     * {@link NativeLoader#isNativeAvailable()} : en cas de bibliothèque
     * absente, le repli est silencieux vers le chemin Java.</p>
     *
     * @return {@code true} si l'export natif est activé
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
     * Active ou désactive le partie « génération » (usage: tests et
     * diagnostics). Bascule réversible : positionne la propriété système
     * {@code wp.native.gen}.
     *
     * @param enabled {@code true} pour activer la génération native
     */
    public static void setGenEnabled(final boolean enabled) {
        System.setProperty(GEN_KEY, Boolean.toString(enabled));
    }

    /** Enables or disables the native NinePatch height-map kernel. */
    public static void setNinePatchGenEnabled(final boolean enabled) {
        System.setProperty(NINE_PATCH_GEN_KEY, Boolean.toString(enabled));
    }

    /**
     * Active ou désactive le partie « rendu » (usage: tests et diagnostics).
     * Bascule réversible : positionne la propriété système
     * {@code wp.native.render}.
     *
     * @param enabled {@code true} pour activer le rendu natif
     */
    public static void setRenderEnabled(final boolean enabled) {
        System.setProperty(RENDER_KEY, Boolean.toString(enabled));
    }

    /**
     * Active ou désactive le partie « export » (usage: tests et diagnostics).
     * Bascule réversible : positionne la propriété système
     * {@code wp.native.export}.
     *
     * @param enabled {@code true} pour activer l'export natif
     */
    public static void setExportEnabled(final boolean enabled) {
        System.setProperty(EXPORT_KEY, Boolean.toString(enabled));
    }
}

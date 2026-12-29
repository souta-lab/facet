package org.soutalab.facet.core;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.soutalab.facet.FacetMod;

import java.io.IOException;
import java.net.URL;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.util.Enumeration;
import java.util.List;

/**
 * Mods that replace a part of the renderer Facet owns, detected by a class only their jar carries, and refused at
 * coremod setup with a message that names them. The Phosphor entry is the one exception to the first sentence: it
 * replaces no renderer path, but its startup injection crashes whenever Facet is present (measured, item 439), so
 * it is refused here, with a pointer to the lighting engine the README recommends, instead of surfacing as a
 * Mixin crash.
 * <p>
 * Each entry is a measured conflict, not a guess. Without this the failure surfaced somewhere unrelated: Custom Loading
 * Screen's transformer threw a NullPointerException inside {@code SplashProgress} during game init (E2E-E v1.87.3, leg
 * e2ee-amd2; the same pack with Celeritas passed that point), because Facet draws the Forge loading screen itself.
 * {@code -Dfacet.allowCompetitors=true} skips the check for diagnosis.
 * <p>
 * The OptiFine, Vintagium and Relictium entries (2026-11-17, item 311) rest on the rendering-mod survey of the same
 * date: each is a wholesale replacement of a path Facet owns, so the conflict is structural rather than a leg
 * measurement, and each marker class was verified in the mod's own jar, as the entry comments record.
 * <p>
 * The check has a second seat. The first seat is the coremod's {@code injectData}, but the plugin class name itself
 * could be shadowed: when this seat was built, the plugin was named {@code CeleritasLoadingPlugin} and another
 * renderer's jar carried a class with the same fully qualified name (a memberless existence marker); when that jar was
 * processed first the loader resolved the name to the marker, could not instantiate it, logged one error line and
 * silently continued without Facet's coremod - no transformers, no mixins, no refusal. The S6-8 rename of the
 * plugin to {@code FacetLoadingPlugin} removed that collision structurally (no other jar ships the name), and
 * the detection remains as defense-in-depth. The mod lifecycle is independent of the coremod, so
 * {@code FacetMod.onConstruct} always runs; it re-runs this shared check there and adds
 * {@link #checkPluginShadowing(ClassLoader)}, which detects that the plugin class name resolved outside
 * Facet's own jar.
 */
public final class FacetCompetitors {

    private static final Logger LOGGER = LogManager.getLogger("Facet");

    private static final String PLUGIN_CLASS_NAME = "org.soutalab.facet.core.FacetLoadingPlugin";
    private static final String PLUGIN_CLASS_RESOURCE = "org/soutalab/facet/core/FacetLoadingPlugin.class";

    // Frozen outer and inner: a holder of the table (or of one entry) cannot
    // rewrite a marker, name or reason and silently un-refuse a competitor.
    private static final List<List<String>> KNOWN = List.of(
            // {class resource, mod name, what it replaces}
            List.of("alexiil/mc/mod/load/coremod/ClsPlugin.class", "Custom Loading Screen (customloadingscreen)",
                    "the Forge loading screen, which Facet draws natively"),
            // SmoothFont: VerifyError in FontRenderer.func_78263_a against Facet's text path (leg e2ee-amd3).
            List.of("bre/smoothfont/FontRendererHook.class", "SmoothFont (smoothfont)",
                    "the font renderer's glyph drawing, which Facet batches natively"),
            // Gnetum: the HUD is drawn into its own framebuffer and composited later (FACET_HUD_GROUP route=chain-pair,
            // FACET_FBO_BIND firstBoundBy=FramebufferManager#reset <- gnetum$loadWorld, legs e2ee-amd14/15); the
            // presented frame lost the hotbar, the hand and the minimap and was darkened or washed out around them.
            List.of("me/decce/gnetum/FramebufferManager.class", "Gnetum (gnetum)",
                    "the HUD's drawing, which Facet draws natively every frame"),
            List.of("meldexun/nothirium/mc/Nothirium.class", "Nothirium", "the terrain renderer"),
            List.of("zone/rong/naughthirium/Naughthirium.class", "Naughthirium",
                    "nothing of its own — it is a mixin patch layer over Nothirium (refused above) that"
                            + " un-freezes what Nothirium's static terrain bake freezes"),
            // OptiFine: a competing whole-renderer overhaul - terrain, the GL/shader pipeline and fonts at once.
            // Marker is its coremod transformer class, verified in the official OptiFine_1.12.2_HD_U_G5.jar from
            // optifine.net (sha256 3b000679...; the jar's MANIFEST names optifine.OptiFineForgeTweaker as its
            // TweakClass).
            List.of("optifine/OptiFineClassTransformer.class", "OptiFine (optifine)",
                    "the terrain renderer, the GL/shader pipeline and the font renderer"),
            // Vintagium: Sodium's chunk engine ported to 1.12.2 - a second terrain renderer. Marker is its @Mod
            // class (MODID "vintagium", MODNAME "Vintagium" in Asek3/sodium-1.12), verified present in the shipped
            // vintagium-v0.2.jar (sha256 f2492302...) and absent from Relictium's jar, so the two forks are told
            // apart.
            List.of("me/jellysquid/mods/sodium/client/SodiumClientMod.class", "Vintagium (vintagium)",
                    "the terrain renderer"),
            // Relictium: a Vintagium fork. Its 1.2.0 mcmod.info carries modid "vintagium" again, but the jar's own
            // @Mod class is unique to Relictium; verified in relictium-1.2.0.jar (Modrinth, sha256 2a2d91da...).
            List.of("io/themade4/relictium/Relictium.class", "Relictium (relictium)", "the terrain renderer"),
            // Phosphor: a measured startup crash, not a renderer replacement (item 439, 2026-11-20). Its sliced
            // @ModifyVariable on Chunk.setBlockState finds no target whenever Facet is present and the launch
            // aborts with an InjectionError (leg 439a). An E1 build with Facet's only Chunk mixin removed
            // entirely crashed identically, so the trigger is Facet's presence at config/plugin level, not a
            // mixin sharing the Chunk target. Marker is Phosphor's coremod plugin class, verified in
            // phosphor-forge-mc1.12.2-0.2.7-universal.jar (sha256 4ddfdeca...) and absent from the maintained
            // fork Hesperus (leg 439b, passed), whose plugin class is renamed PhosphorFMLPlugin - so the fork
            // is not itself refused. The message recommends Pulsar, the lighting engine the README's Install
            // section names ("Use Pulsar Lighting Engine, not Alfheim (unsupported)").
            List.of("me/jellysquid/mods/phosphor/core/PhosphorFMLLoadingPlugin.class", "Phosphor (phosphorlighting)",
                    "the light-propagation internals of Chunk, and it crashes at startup whenever Facet is"
                            + " present. Phosphor is unmaintained; use Pulsar Lighting Engine instead"
                            + " - see README.md"),
            // Celeritas itself (issue #5927): the README has always listed it among the renderer mods
            // refused at startup, but the table only carried its addons, so a pack still shipping
            // Celeritas loaded both terrain renderers and failed wherever their mixins/transformers
            // collide. Marker is its @Mod class (MODID "celeritas"), verified in the shipped
            // celeritas-forge-mc12.2-2.4.0-dev.jar (sha256 506c53bc...).
            List.of("org/taumc/celeritas/CeleritasVintage.class", "Celeritas (celeritas)",
                    "the terrain renderer"),
            // External Celeritas addons (2026-11-27, decision D-87): Facet abolished the Celeritas addon
            // connection surface (Ledger I/II/III) and provides Leaf Culling and GPU-shader Dynamic Lights
            // natively. Refusing these jars at startup prevents opaque MixinApplyError crashes and points users
            // at the native equivalents. Marker classes verified against Karnatour/CeleritasDynamicLights
            // (1.2.11), celeritasleafculling-1.0.2.jar (sha256 cc384657...), and
            // celeritasextra-0.11.3-beta.jar (sha256 83c5c39f...).
            List.of("toni/sodiumdynamiclights/SodiumDynamicLights.class", "Celeritas Dynamic Lights (celeritasdynamiclights)",
                    "Celeritas addon hooks that Facet no longer supports. Facet includes native GPU-shader"
                            + " Dynamic Lights (enable with -Dfacet.dynamicLights=true); remove this addon"
                            + " - see README.md"),
            List.of("toni/sodiumleafculling/CeleritasLeafCulling.class", "Celeritas Leaf Culling (celeritasleafculling)",
                    "Celeritas addon hooks that Facet no longer supports. Leaf culling is already built into"
                            + " Facet natively (leafCullingMode, default SOLID); remove this addon"
                            + " - see README.md"),
            List.of("com/sumirelabs/celeritasextra/CeleritasExtraMod.class", "Celeritas Extra (celeritasextra)",
                    "Celeritas internal GUI/renderer hooks that Facet no longer supports. Core features"
                            + " (visible-only animated textures, idle frame cap) are built into Facet natively;"
                            + " remove this addon - see README.md"),
            // Whole-renderer coexistence refusals (2026-11-27): Facet holds the whole rendering stack
            // itself, so neither of these runs alongside it.
            // Demonica is the Angelica fork whose shader hosting Facet used to interoperate with; that
            // combination was retired when Facet took shader pack interpretation in-house. Marker is
            // its @Mod class, verified in Demonica-0.9.1.jar.
            List.of("com/demonica/Demonica.class", "Demonica (demonica)",
                    "the shader pipeline. Facet now interprets shader packs itself, and the"
                            + " Facet + Demonica combination is no longer supported; remove Demonica"
                            + " - see README.md"),
            // EntityCulling, both builds (policy decided 2026-11-30, issue #429 section 1;
            // enabled now that Facet's own per-entity / block-entity occlusion culling has
            // landed, PR #469): each build runs its own CPU-ray occlusion culling over the
            // entity and block-entity render seats, which is exactly the culling Facet now
            // performs itself with the per-AABB Hi-Z test (hysteresis, velocity padding,
            // time-dispersed retests), so the two would double-cull the same subjects with
            // independent verdicts. Both jars carry modid "entityculling" (their mcmod.info),
            // so the builds are told apart by package, not by modid. Markers are the mods'
            // @Mod classes, verified in entityculling-1.12.2-1.6.3.jar (tr7zw, Modrinth,
            // sha1 fb22f03b297ca7b1bb7c6d5948e46c12e0a24446) and in
            // EntityCulling-1.12.2-6.5.0.jar (meldexun, Modrinth, sha1
            // cf4a4a6b11b1721fbda1edeb32bdc3b1ac3a8560).
            List.of("dev/tr7zw/entityculling/EntityCullingMod.class", "EntityCulling (entityculling, tr7zw)",
                    "the entity / block-entity occlusion culling, which Facet performs itself"
                            + " with its per-AABB Hi-Z test (issue #429 section 1); Facet's"
                            + " implementation supersedes it, remove EntityCulling"
                            + " - see README.md"),
            List.of("meldexun/entityculling/EntityCulling.class", "Entity Culling (entityculling, meldexun)",
                    "the entity / block-entity occlusion culling, which Facet performs itself"
                            + " with its per-AABB Hi-Z test (issue #429 section 1); Facet's"
                            + " implementation supersedes it, remove Entity Culling"
                            + " - see README.md")
    );

    private FacetCompetitors() {
    }

    private static final boolean ALLOW_COMPETITORS = DebugProps.bool("facet.allowCompetitors");

    public static void check(ClassLoader loader) {
        if (ALLOW_COMPETITORS || loader == null) {
            return;
        }
        StringBuilder found = collectKnown(loader);
        if (found.length() > 0) {
            throw refuse("Facet replaces Minecraft's renderer and cannot run with mods that"
                    + " replace the same parts. Remove these mods from the instance:" + found);
        }
    }

    private static IllegalStateException refuse(String message) {
        System.err.println(message);
        System.err.flush();
        // Cleanroom redirects System.err into Log4j. Prism can lose the last log events
        // when the child exits (#1119). Write synchronously to the process pipe too.
        // Never close the shared descriptor, which belongs to the JVM.
        try {
            new java.io.FileOutputStream(java.io.FileDescriptor.err).write(
                    ("[Facet] " + message + System.lineSeparator()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (IOException | SecurityException ignored) {
            // A detached launcher must not mask the refusal.
        }
        return new IllegalStateException(message);
    }

    private static StringBuilder collectKnown(ClassLoader loader) {
        StringBuilder found = new StringBuilder();
        for (List<String> entry : KNOWN) {
            if (loader.getResource(entry.get(0)) != null) {
                found.append("\n  - ").append(entry.get(1)).append(": replaces ").append(entry.get(2));
            }
        }
        return found;
    }

    /**
     * The second seat's own detection: the loading plugin's class name resolved to a class outside Facet's jar,
     * so the coremod never ran and the first seat's check never happened. The main signal is the CodeSource
     * mismatch between the resolved plugin class and the {@code @Mod} class, which in the shipped jar share one
     * artifact; the plugin class is loaded without initializing it. A duplicate class name on the classpath
     * (visible through {@code getResources}) corroborates the mismatch and is logged, but is never a refusal
     * reason on its own, because it does not say which copy won. When a known competitor is present as well, the
     * refusal keeps the first seat's header and lists the shadowing as one more line; on its own it uses a header
     * that says what happened. The same {@code -Dfacet.allowCompetitors=true} flag skips this check.
     */
    public static void checkPluginShadowing(ClassLoader loader) {
        if (ALLOW_COMPETITORS || loader == null) {
            return;
        }
        Class<?> pluginClass;
        try {
            pluginClass = Class.forName(PLUGIN_CLASS_NAME, false, loader);
        } catch (ClassNotFoundException | LinkageError e) {
            return;
        }
        URL pluginSource = codeSourceLocation(pluginClass);
        URL ownSource = codeSourceLocation(FacetMod.class);
        if (!sourcesDiffer(pluginSource, ownSource)) {
            return;
        }
        int copies = 0;
        try {
            Enumeration<URL> all = loader.getResources(PLUGIN_CLASS_RESOURCE);
            while (all.hasMoreElements()) {
                all.nextElement();
                copies++;
            }
        } catch (IOException ignored) {
            // The CodeSource mismatch already decides; the copy count only corroborates it in the log.
        }
        LOGGER.error("Facet's loading plugin class {} resolved to {}, which is not Facet's own jar ({});"
                + " {} classpath copies of the class exist. Facet's coremod was skipped by the loader.",
                PLUGIN_CLASS_NAME, pluginSource, ownSource, copies);
        String shadowLine = "\n  - " + jarFileName(pluginSource) + " (another mod): ships a class with the same"
                + " name as Facet's loading plugin (org.soutalab.facet.core.FacetLoadingPlugin), which"
                + " prevents Facet itself from loading";
        StringBuilder found = collectKnown(loader);
        if (found.length() > 0) {
            throw refuse("Facet replaces Minecraft's renderer and cannot run with mods that"
                    + " replace the same parts. Remove these mods from the instance:" + found + shadowLine);
        }
        throw refuse("Facet cannot load: another mod ships a class with the same name as"
                + " Facet's loading plugin, so Facet's own plugin was replaced before it could run."
                + " Remove these mods from the instance:" + shadowLine);
    }

    private static URL codeSourceLocation(Class<?> type) {
        ProtectionDomain domain = type.getProtectionDomain();
        CodeSource source = domain == null ? null : domain.getCodeSource();
        return source == null ? null : source.getLocation();
    }

    /**
     * Whether two code source locations name different artifacts; an unknown location never differs.
     * The comparison is per artifact, not per class: a launch class loader may report a class's code
     * source as the full {@code jar:file:...!/path/Class.class} resource URL, so two classes from the
     * same jar carry different location strings. Both locations are reduced to the artifact they name
     * before comparing.
     */
    static boolean sourcesDiffer(URL first, URL second) {
        return first != null && second != null && !artifactForm(first).equals(artifactForm(second));
    }

    /** The artifact a code source location points at: the {@code jar:} wrapper and any {@code !/entry} part removed. */
    static String artifactForm(URL source) {
        String form = source.toExternalForm();
        if (form.startsWith("jar:")) {
            form = form.substring("jar:".length());
        }
        int bang = form.indexOf('!');
        if (bang >= 0) {
            form = form.substring(0, bang);
        }
        if (form.endsWith("/")) {
            form = form.substring(0, form.length() - 1);
        }
        return form;
    }

    /** The file name a code source location points at (the jar, or the last path segment of a classes directory). */
    static String jarFileName(URL source) {
        if (source == null) {
            return "an unknown jar";
        }
        String form = artifactForm(source);
        int slash = form.lastIndexOf('/');
        String name = slash >= 0 ? form.substring(slash + 1) : form;
        return name.isEmpty() ? form : name;
    }
}

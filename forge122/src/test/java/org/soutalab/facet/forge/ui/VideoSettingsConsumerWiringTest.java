package org.soutalab.facet.forge.ui;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.forge.terrain.FacetTerrainDriver;
import org.soutalab.facet.forge.terrain.MesherOptions;
import org.soutalab.facet.forge.terrain.NativeLeafCulling;
import org.soutalab.facet.vulkan.FacetFramePacing;
import org.soutalab.facet.vulkan.FacetLogLimiter;
import org.soutalab.facet.vulkan.FramePassTimings;
import org.soutalab.facet.vulkan.PeriodicLog;
import org.soutalab.facet.vulkan.VulkanContext;
import org.soutalab.facet.vulkan.VulkanDiagnostics;
import org.soutalab.facet.vulkan.VulkanSwapchain;
import org.soutalab.facet.vulkan.hal.RecordsRing;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * The no-dead-settings contract. Every field of {@link FacetConfig} is either
 * exposed by the video settings pages or is pack-internal state edited through
 * the pack section, and every field has a consumer - a read in a main source
 * file other than the config itself and the pages that expose it (a mixin, a
 * service, or {@link EngineSettingsBridge}, the seat that pushes values into
 * the engine modules). The nine settings retired by the redesign failed
 * exactly this test on the old tree: they were written by the screen and read
 * by nothing.
 * <p>
 * Executed here: the schema itself (each contracted field exists exactly once
 * as a public instance field of a config section, the retired fields exist
 * nowhere in it, a fresh config's sections are all present) and the bridge -
 * every {@code apply*} seat is driven with distinct config values and the
 * engine-side override it pushes is read back, with all touched statics
 * restored afterwards. The presentation/advanced/pacing seats and the
 * debug validation seat live in classes whose signatures reference the
 * LWJGL Vulkan/GLFW/SDL bindings, which the forge test classpath does
 * not carry (core + OpenGL only), so loading those seats here dies with
 * NoClassDefFoundError before any push can run; those seats are pinned
 * by the bridge's bytecode references and source pairing (labelled at
 * the tests), executed in full when the bindings are present, and the
 * config-side translations feeding them are executed either way.
 * Structural pin (AGENTS.md): the exposed/consumed
 * census is a coverage contract over the whole source tree - whether some
 * consumer reads a field is not observable by executing any single seat - so
 * that half stays a source census, as does the retired names' absence from
 * the config source (banned identifiers).
 */
class VideoSettingsConsumerWiringTest {

    /** Every config field, by section. The pack section's two fields are the whitelist. */
    private static final List<String> ALL_FIELDS = List.of(
            "weatherQuality", "leavesQuality", "leafCullingMode", "enableVignette",
            "chunkBuilderThreads", "animateOnlyVisibleTextures", "paceToRefresh",
            "useIdleFrameCap", "unfocusedFrameLimit", "idleFrameLimit", "idleDelaySeconds",
            "enableDynamicLights",
            "uploadBudget", "recordsRingSlotMiB",
            "presentMode", "swapchainImages",
            "greedyMeshing",
            "showF3Panel", "f3FullSummary", "f3SectionRefreshFrames", "periodicLogs",
            "diagnostics", "passSplit", "tickPercentiles", "logLinesPerTag", "validationLayers",
            "enabled", "zoomFactor", "smoothZoom", "cinematicCamera",
            "lodEnabled", "lodDistanceChunks", "lodCacheLimitMiB",
            "shaderPack", "shaderPackOptionOverrides",
            "fontSupersample", "fontFilter", "fontFile");

    /** Fields edited through the shader pack section rather than an option entry. */
    private static final List<String> PACK_INTERNAL_FIELDS = List.of("shaderPack", "shaderPackOptionOverrides");

    /** Fields retired by the redesign because nothing consumed them. */
    private static final List<String> RETIRED_FIELDS = List.of(
            "legacyBiomeBlendRadius", "alwaysDeferChunkUpdates", "useEntityCulling",
            "useFogOcclusion", "useBlockFaceCulling", "useTranslucentFaceSorting",
            "cpuRenderAheadLimit");

    // ---------------------------------------------------------------------------------------------
    // Schema, executed by reflection over the real config classes
    // ---------------------------------------------------------------------------------------------

    /** Every public instance field declared by a config section class, by name. */
    private static Map<String, List<Field>> sectionFields() {
        Map<String, List<Field>> byName = new HashMap<>();
        for (Class<?> section : FacetConfig.class.getDeclaredClasses()) {
            if (!Modifier.isStatic(section.getModifiers()) || section.isEnum()) {
                continue;
            }
            for (Field field : section.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())
                        || !Modifier.isPublic(field.getModifiers())) {
                    continue;
                }
                byName.computeIfAbsent(field.getName(), name -> new ArrayList<>()).add(field);
            }
        }
        return byName;
    }

    @Test
    void everyContractedFieldExistsOnceInTheSchema() {
        Map<String, List<Field>> fields = sectionFields();
        for (String field : ALL_FIELDS) {
            List<Field> declarations = fields.get(field);
            assertNotNull(declarations,
                    "FacetConfig no longer declares " + field + " (update this contract with the schema)");
            assertEquals(1, declarations.size(),
                    "config field " + field + " is declared by more than one section: "
                            + declarations);
        }
    }

    @Test
    void retiredFieldsStayRetired() throws IOException {
        Map<String, List<Field>> fields = sectionFields();
        for (String field : RETIRED_FIELDS) {
            assertFalse(fields.containsKey(field),
                    "retired field " + field + " is back in the schema without a consumer");
        }
        // Structural pin (banned identifiers): the names stay out of the config
        // source entirely, comments included, so a reintroduction cannot hide
        // behind a rename the reflection check would miss.
        String config = read(repoRoot().resolve(
                "forge122/src/main/java/org/soutalab/facet/forge/ui/FacetConfig.java"));
        for (String field : RETIRED_FIELDS) {
            assertFalse(config.contains(field),
                    "retired field " + field + " is back in the schema without a consumer");
        }
    }

    @Test
    void freshConfigHasEverySectionPresent() throws Exception {
        FacetConfig config = new FacetConfig();
        for (Field section : FacetConfig.class.getDeclaredFields()) {
            if (Modifier.isStatic(section.getModifiers())
                    || !Modifier.isPublic(section.getModifiers())) {
                continue;
            }
            assertNotNull(section.get(config),
                    "a fresh config's " + section.getName() + " section must be present, "
                            + "so no consumer or page observes a null section");
        }
        // The pack-internal whitelist is real state, not a census exemption:
        // the selected pack starts empty and per-pack overrides are created on
        // demand and then shared.
        assertEquals("", config.shaders.shaderPack);
        Map<String, String> overrides = config.shaders.optionOverridesFor("pack-a");
        overrides.put("SHADOW_QUALITY", "2");
        assertEquals("2", config.shaders.optionOverridesFor("pack-a").get("SHADOW_QUALITY"));
        assertTrue(config.shaders.optionOverridesFor("pack-b").isEmpty(),
                "option overrides are keyed per pack, never shared across packs");
    }

    // ---------------------------------------------------------------------------------------------
    // Exposed/consumed census (structural coverage pin)
    // ---------------------------------------------------------------------------------------------

    @Test
    void everyConfigFieldIsExposedAndConsumed() throws IOException {
        Path root = repoRoot();
        Path configPath = root.resolve("forge122/src/main/java/org/soutalab/facet/forge/ui/FacetConfig.java");
        Path pagesPath = root.resolve("forge122/src/main/java/org/soutalab/facet/forge/ui/FacetVideoSettingsPages.java");
        String pages = read(pagesPath);

        List<Path> sources = mainSources(root);
        List<String> contents = new ArrayList<>();
        for (Path source : sources) {
            if (source.equals(configPath) || source.equals(pagesPath)) {
                continue;
            }
            contents.add(read(source));
        }

        for (String field : ALL_FIELDS) {
            if (!PACK_INTERNAL_FIELDS.contains(field)) {
                assertTrue(pages.contains("." + field),
                        "config field " + field + " is not exposed by the video settings pages");
            }
            boolean consumed = contents.stream().anyMatch(text -> text.contains("." + field));
            assertTrue(consumed,
                    "config field " + field + " has no consumer outside the config and the pages:"
                            + " a setting that changes nothing must not ship");
        }
    }

    // ---------------------------------------------------------------------------------------------
    // The bridge, executed seat by seat
    // ---------------------------------------------------------------------------------------------

    /** Snapshot of static override fields, restored after a bridge test. */
    private static final class StaticSnapshot {
        private final Map<Field, Object> values = new HashMap<>();

        StaticSnapshot(Class<?> owner, String... names) throws Exception {
            for (String name : names) {
                Field field = owner.getDeclaredField(name);
                field.setAccessible(true);
                values.put(field, field.get(null));
            }
        }

        void restore() throws Exception {
            for (Map.Entry<Field, Object> entry : values.entrySet()) {
                entry.getKey().set(null, entry.getValue());
            }
        }
    }

    private static Object staticValue(Class<?> owner, String name) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(null);
    }

    /**
     * Whether the LWJGL bindings the engine seat classes reference are on
     * this classpath. The forge test runtime carries LWJGL core + OpenGL
     * only, so {@code VulkanSwapchain} / {@code VulkanContext} /
     * {@code RecordsRing} (Vulkan + GLFW types in their signatures) and
     * {@code FacetFramePacing} (an SDL-typed static) cannot even load
     * here; where the bindings are present the seats execute in full.
     */
    private static boolean lwjglEngineBindingsPresent() {
        for (String binding : List.of("org.lwjgl.vulkan.VK10",
                "org.lwjgl.glfw.GLFW", "org.lwjgl.sdl.SDLVideo")) {
            try {
                Class.forName(binding, false,
                        VideoSettingsConsumerWiringTest.class.getClassLoader());
            } catch (ClassNotFoundException | NoClassDefFoundError absent) {
                return false;
            }
        }
        return true;
    }

    /** The bridge class file's constant pool as text (bytecode, not source). */
    private static String bridgeConstantPool() throws IOException {
        try (java.io.InputStream in = VideoSettingsConsumerWiringTest.class
                .getResourceAsStream("EngineSettingsBridge.class")) {
            assertNotNull(in, "EngineSettingsBridge class file is readable");
            return new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
        }
    }

    private static String mainSource(String repoRelative) throws IOException {
        return read(repoRoot().resolve(repoRelative)).replace("\r\n", "\n");
    }

    @Test
    void bridgePushesPresentationAdvancedAndPacingSeats() throws Exception {
        // Config-side translation, executed either way: the upload-budget
        // preset is what the bridge pushes, byte for byte.
        assertEquals(Long.valueOf(8L << 20),
                FacetConfig.UploadBudget.MIB_8.overrideBytes(),
                "MIB_8 pushes an 8 MiB override");
        assertEquals(Long.valueOf(0L),
                FacetConfig.UploadBudget.UNLIMITED.overrideBytes(),
                "UNLIMITED pushes 0, the seat's no-cap spelling");
        assertNull(FacetConfig.UploadBudget.AUTO.overrideBytes(),
                "AUTO clears the override back to the engine default");

        // Structural pin (AGENTS.md): the seat classes cannot load on
        // this classpath (see lwjglEngineBindingsPresent), so the
        // bridge's pairing of config values to seats is pinned on its
        // source shape and its compiled references; the executed form
        // below runs wherever the bindings are present.
        String bridge = mainSource(
                "forge122/src/main/java/org/soutalab/facet/forge/ui/EngineSettingsBridge.java");
        assertTrue(bridge.contains("case VSYNC -> VulkanSwapchain.PRESENT_FIFO;"),
                "VSYNC pairs with the FIFO request");
        assertTrue(bridge.contains("case LOW_LATENCY -> VulkanSwapchain.PRESENT_MAILBOX;"),
                "LOW_LATENCY pairs with the mailbox request");
        assertTrue(bridge.contains("case UNSYNCED -> VulkanSwapchain.PRESENT_IMMEDIATE;"),
                "UNSYNCED pairs with the immediate request");
        assertTrue(bridge.contains("VulkanSwapchain.setPresentModeRequested(vkMode);"));
        assertTrue(bridge.contains(
                "VulkanSwapchain.setImageCountOverride(config.presentation.swapchainImages);"));
        assertTrue(bridge.contains("VulkanContext.setUploadBudgetOverrideBytes("
                + "config.advanced.uploadBudget.overrideBytes());"));
        assertTrue(bridge.contains("RecordsRing.setRegionBytesOverride("
                + "(long) config.advanced.recordsRingSlotMiB << 20);"),
                "the records-ring slot size pushes in bytes, not MiB");
        assertTrue(bridge.contains(
                "FacetFramePacing.setPacingEnabledOverride(config.performance.paceToRefresh);"));
        String pool = bridgeConstantPool();
        for (String reference : List.of(
                "org/soutalab/facet/vulkan/VulkanSwapchain", "setPresentModeRequested",
                // PRESENT_* are compile-time constants, inlined by javac, so
                // they leave no constant-pool reference; the case->constant
                // pairings are pinned by the source assertions above.
                "setImageCountOverride",
                "org/soutalab/facet/vulkan/VulkanContext", "setUploadBudgetOverrideBytes",
                "org/soutalab/facet/vulkan/hal/RecordsRing", "setRegionBytesOverride",
                "org/soutalab/facet/vulkan/FacetFramePacing", "setPacingEnabledOverride")) {
            assertTrue(pool.contains(reference),
                    "the compiled bridge references " + reference);
        }
        // The seat-side halves the executed form asserts below: the
        // image-count clamp and the vsync mirror, pinned at their seats.
        String swapchainSource = mainSource(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java");
        assertTrue(swapchainSource.contains("int clamped = Math.max(1, Math.min(4, count));"),
                "the image-count seat clamps to its supported range");
        assertTrue(swapchainSource.contains(
                        "boolean mirror = vkPresentMode == VK_PRESENT_MODE_FIFO_KHR;"),
                "the boolean vsync mirror is on exactly for FIFO");
        if (!lwjglEngineBindingsPresent()) {
            return;
        }

        StaticSnapshot swapchain = new StaticSnapshot(VulkanSwapchain.class,
                "presentModeRequested", "vsyncRequested", "imageCountOverride");
        StaticSnapshot context = new StaticSnapshot(VulkanContext.class, "uploadBudgetOverrideBytes");
        StaticSnapshot ring = new StaticSnapshot(RecordsRing.class, "regionBytesOverride");
        StaticSnapshot pacing = new StaticSnapshot(FacetFramePacing.class, "pacingEnabledOverride");
        try {
            FacetConfig config = new FacetConfig();

            config.presentation.presentMode = FacetConfig.PresentMode.LOW_LATENCY;
            EngineSettingsBridge.applyPresentMode(config);
            assertEquals(Integer.valueOf(VulkanSwapchain.PRESENT_MAILBOX),
                    VulkanSwapchain.presentModeRequested(),
                    "LOW_LATENCY pushes the mailbox present-mode request");
            assertEquals(Boolean.FALSE, staticValue(VulkanSwapchain.class, "vsyncRequested"),
                    "the boolean vsync mirror stays coherent: on exactly for FIFO");

            config.presentation.presentMode = FacetConfig.PresentMode.VSYNC;
            EngineSettingsBridge.applyPresentMode(config);
            assertEquals(Integer.valueOf(VulkanSwapchain.PRESENT_FIFO),
                    VulkanSwapchain.presentModeRequested());
            assertEquals(Boolean.TRUE, staticValue(VulkanSwapchain.class, "vsyncRequested"));

            config.presentation.presentMode = FacetConfig.PresentMode.UNSYNCED;
            EngineSettingsBridge.applyPresentMode(config);
            assertEquals(Integer.valueOf(VulkanSwapchain.PRESENT_IMMEDIATE),
                    VulkanSwapchain.presentModeRequested());

            config.presentation.swapchainImages = 2;
            EngineSettingsBridge.applySwapchainImages(config);
            assertEquals(Integer.valueOf(2), staticValue(VulkanSwapchain.class, "imageCountOverride"),
                    "the preferred swapchain image count reaches its seat");
            config.presentation.swapchainImages = 99;
            EngineSettingsBridge.applySwapchainImages(config);
            assertEquals(Integer.valueOf(4), staticValue(VulkanSwapchain.class, "imageCountOverride"),
                    "the seat clamps the pushed count to its supported range");

            config.advanced.uploadBudget = FacetConfig.UploadBudget.MIB_8;
            EngineSettingsBridge.applyUploadBudget(config);
            assertEquals(Long.valueOf(8L << 20), VulkanContext.uploadBudgetOverrideBytes(),
                    "the upload budget preset pushes its byte override");
            config.advanced.uploadBudget = FacetConfig.UploadBudget.UNLIMITED;
            EngineSettingsBridge.applyUploadBudget(config);
            assertEquals(Long.valueOf(0L), VulkanContext.uploadBudgetOverrideBytes(),
                    "UNLIMITED pushes 0, the seat's no-cap spelling");
            config.advanced.uploadBudget = FacetConfig.UploadBudget.AUTO;
            EngineSettingsBridge.applyUploadBudget(config);
            assertNull(VulkanContext.uploadBudgetOverrideBytes(),
                    "AUTO clears the override back to the engine default");

            config.advanced.recordsRingSlotMiB = 2;
            EngineSettingsBridge.applyRecordsRing(config);
            assertEquals(Long.valueOf(2L << 20), staticValue(RecordsRing.class, "regionBytesOverride"),
                    "the records-ring slot size pushes in bytes, not MiB");

            config.performance.paceToRefresh = false;
            EngineSettingsBridge.applyPacing(config);
            assertEquals(Boolean.FALSE, staticValue(FacetFramePacing.class, "pacingEnabledOverride"),
                    "pace-to-refresh off reaches the frame pacer");
            config.performance.paceToRefresh = true;
            EngineSettingsBridge.applyPacing(config);
            assertEquals(Boolean.TRUE, staticValue(FacetFramePacing.class, "pacingEnabledOverride"));
        } finally {
            swapchain.restore();
            context.restore();
            ring.restore();
            pacing.restore();
            // The pacing latch re-resolves on the next read after a push; dirty
            // it so the restored override is what the next reader observes.
            FacetFramePacing.setPacingEnabledOverride(
                    (Boolean) staticValue(FacetFramePacing.class, "pacingEnabledOverride"));
        }
    }

    @Test
    void bridgePushesTerrainSeat() throws Exception {
        StaticSnapshot driver = new StaticSnapshot(FacetTerrainDriver.class,
                "configuredMeshThreads", "configuredBuildOptions");
        try {
            FacetConfig config = new FacetConfig();
            config.performance.chunkBuilderThreads = 5;
            config.quality.leafCullingMode = FacetConfig.LeafCullingMode.HOLLOW;
            config.terrain.greedyMeshing = false;
            EngineSettingsBridge.applyTerrain(config);

            assertEquals(Integer.valueOf(5),
                    staticValue(FacetTerrainDriver.class, "configuredMeshThreads"),
                    "the mesh-builder thread count reaches the driver seat");
            MesherOptions options =
                    (MesherOptions) staticValue(FacetTerrainDriver.class, "configuredBuildOptions");
            assertNotNull(options, "the bridge pushes build options, not just threads");
            assertEquals(NativeLeafCulling.Mode.HOLLOW, options.leafMode(),
                    "the config leaf-culling mode is translated to the native mode");
            assertFalse(options.greedyEnabled(), "greedy meshing off reaches the mesher options");
            assertFalse(options.packInUse(),
                    "the settings seat pushes pack-off options; pack activation owns the rest");

            config.performance.chunkBuilderThreads = 0;
            config.terrain.greedyMeshing = true;
            EngineSettingsBridge.applyTerrain(config);
            assertEquals(Integer.valueOf(0),
                    staticValue(FacetTerrainDriver.class, "configuredMeshThreads"),
                    "0 threads (automatic) is pushed as-is");
            MesherOptions updated =
                    (MesherOptions) staticValue(FacetTerrainDriver.class, "configuredBuildOptions");
            assertTrue(updated.greedyEnabled(), "a later apply replaces the pushed options");
        } finally {
            driver.restore();
        }
    }

    @Test
    void bridgePushesDebugSeats() throws Exception {
        StaticSnapshot overlay = new StaticSnapshot(FacetF3Overlay.class,
                "panelEnabledOverride", "fullSummaryOverride", "sectionRefreshFramesOverride");
        StaticSnapshot periodic = new StaticSnapshot(PeriodicLog.class, "enabledOverride");
        StaticSnapshot diagnostics = new StaticSnapshot(VulkanDiagnostics.class, "enabledOverride");
        StaticSnapshot timings = new StaticSnapshot(FramePassTimings.class,
                "passSplitOverride", "tickPercentilesOverride");
        StaticSnapshot limiter = new StaticSnapshot(FacetLogLimiter.class, "limitOverride");
        // VulkanContext cannot load without the LWJGL Vulkan bindings
        // (see lwjglEngineBindingsPresent); its validation seat is
        // pinned below and executed only where the bindings are present.
        // Every other debug seat is loadable and executes either way:
        // applyDebug pushes them before the validation call, which is
        // its last seat.
        boolean bindingsPresent = lwjglEngineBindingsPresent();
        StaticSnapshot context = bindingsPresent
                ? new StaticSnapshot(VulkanContext.class, "validationOverride") : null;
        String bridge = mainSource(
                "forge122/src/main/java/org/soutalab/facet/forge/ui/EngineSettingsBridge.java");
        assertTrue(bridge.contains(
                        "VulkanContext.setValidationOverride(config.debug.validationLayers);"),
                "validationLayers pairs with the instance-creation seat");
        String pool = bridgeConstantPool();
        assertTrue(pool.contains("org/soutalab/facet/vulkan/VulkanContext")
                        && pool.contains("setValidationOverride"),
                "the compiled bridge references the validation seat");
        try {
            FacetConfig config = new FacetConfig();
            config.debug.showF3Panel = false;
            config.debug.f3FullSummary = true;
            config.debug.f3SectionRefreshFrames = 7;
            config.debug.periodicLogs = true;
            config.debug.diagnostics = false;
            config.debug.passSplit = true;
            config.debug.tickPercentiles = false;
            config.debug.logLinesPerTag = 3;
            config.debug.validationLayers = true;
            applyDebug(config, bindingsPresent);

            assertFalse(FacetF3Overlay.panelEnabled(),
                    "showF3Panel off reaches the overlay seat");
            assertEquals(Boolean.TRUE, staticValue(FacetF3Overlay.class, "fullSummaryOverride"));
            assertEquals(Integer.valueOf(7),
                    staticValue(FacetF3Overlay.class, "sectionRefreshFramesOverride"));
            assertEquals(Boolean.TRUE, staticValue(PeriodicLog.class, "enabledOverride"),
                    "periodicLogs reaches the periodic-log seat");
            assertEquals(Boolean.FALSE, staticValue(VulkanDiagnostics.class, "enabledOverride"),
                    "diagnostics reaches its own seat, distinct from periodicLogs");
            assertEquals(Boolean.TRUE, staticValue(FramePassTimings.class, "passSplitOverride"));
            assertEquals(Boolean.FALSE, staticValue(FramePassTimings.class, "tickPercentilesOverride"),
                    "passSplit and tickPercentiles land on distinct seats");
            assertEquals(Integer.valueOf(3), staticValue(FacetLogLimiter.class, "limitOverride"),
                    "the per-tag log limit reaches the limiter seat");
            if (bindingsPresent) {
                assertEquals(Boolean.TRUE,
                        staticValue(VulkanContext.class, "validationOverride"),
                        "validationLayers reaches the instance-creation seat");
            }

            config.debug.showF3Panel = true;
            applyDebug(config, bindingsPresent);
            assertTrue(FacetF3Overlay.panelEnabled(),
                    "a later apply turns the panel back on");
        } finally {
            overlay.restore();
            periodic.restore();
            diagnostics.restore();
            timings.restore();
            limiter.restore();
            if (context != null) {
                context.restore();
            }
        }
    }

    /**
     * {@code applyDebug} with the unloadable-seat guard: without the
     * LWJGL Vulkan bindings the validation call (applyDebug's last
     * seat) cannot resolve its owner class, so the push of every
     * loadable seat lands and then NoClassDefFoundError escapes. Only
     * that exact failure is tolerated, and only when the bindings are
     * genuinely absent; the seat assertions after the call still prove
     * every loadable push landed, so a reordering that put validation
     * first would fail them.
     */
    private static void applyDebug(FacetConfig config, boolean bindingsPresent) {
        try {
            EngineSettingsBridge.applyDebug(config);
        } catch (NoClassDefFoundError unloadable) {
            assertFalse(bindingsPresent,
                    "applyDebug failed to load a seat despite the bindings: " + unloadable);
            assertTrue(String.valueOf(unloadable.getMessage()).contains("org/lwjgl/"),
                    "only an LWJGL seat may be unloadable here: " + unloadable);
        }
    }

    @Test
    void bridgePushesFontSeat() throws Exception {
        StaticSnapshot atlas = new StaticSnapshot(
                org.soutalab.facet.impl.font.FacetFontAtlas.class,
                "supersampleOverride", "filterOverride", "customFontFile");
        try {
            FacetConfig config = new FacetConfig();

            config.font.fontSupersample = FacetConfig.FontSupersample.X2;
            config.font.fontFilter = FacetConfig.FontFilter.SHARP;
            config.font.fontFile = "fonts/Example.ttf";
            EngineSettingsBridge.applyFont(config);
            assertEquals(Integer.valueOf(2),
                    staticValue(org.soutalab.facet.impl.font.FacetFontAtlas.class,
                            "supersampleOverride"),
                    "the supersample request reaches the atlas seat as its factor");
            assertEquals(org.soutalab.facet.impl.font.FacetFontAtlas.FontFilterRequest.SHARP,
                    staticValue(org.soutalab.facet.impl.font.FacetFontAtlas.class,
                            "filterOverride"),
                    "the filter request reaches the atlas seat translated");
            assertEquals("fonts/Example.ttf",
                    staticValue(org.soutalab.facet.impl.font.FacetFontAtlas.class,
                            "customFontFile"),
                    "the custom font path reaches the atlas seat as written");

            config.font.fontSupersample = FacetConfig.FontSupersample.AUTO;
            config.font.fontFilter = FacetConfig.FontFilter.AUTO;
            config.font.fontFile = "";
            EngineSettingsBridge.applyFont(config);
            assertEquals(Integer.valueOf(0),
                    staticValue(org.soutalab.facet.impl.font.FacetFontAtlas.class,
                            "supersampleOverride"),
                    "AUTO pushes 0, the seat's no-request spelling");
            assertEquals(org.soutalab.facet.impl.font.FacetFontAtlas.FontFilterRequest.AUTO,
                    staticValue(org.soutalab.facet.impl.font.FacetFontAtlas.class,
                            "filterOverride"));
            assertEquals("",
                    staticValue(org.soutalab.facet.impl.font.FacetFontAtlas.class,
                            "customFontFile"),
                    "clearing the path pushes the built-in spelling");
        } finally {
            atlas.restore();
        }
    }


    /**
     * Issue #1562: a font settings change must not pull the full asset reload.
     * The font options carry no ASSET_RELOAD flag (that flag makes the screen call
     * {@code Minecraft.refreshResources()}), and the bridge pushes the change into
     * the font atlas's own targeted reload instead. Structural pin: which flag a
     * page entry carries is not observable by executing the entry without a
     * running client, so the flag census stays a source check like the others.
     */
    @Test
    void fontOptionsUseTargetedAtlasReloadNotFullAssetReload() throws IOException {
        Path root = repoRoot();
        String pages = read(root.resolve(
                "forge122/src/main/java/org/soutalab/facet/forge/ui/FacetVideoSettingsPages.java"));
        int fontGroup = pages.indexOf("OptionGroup font");
        int fontGroupEnd = pages.indexOf("return new OptionPage(\"quality\"", fontGroup);
        assertTrue(fontGroup >= 0 && fontGroupEnd > fontGroup,
                "the Quality page's font group was not found");
        String fontSection = pages.substring(fontGroup, fontGroupEnd);
        assertTrue(fontSection.contains("fontSupersample")
                        && fontSection.contains("fontFilter")
                        && fontSection.contains("fontFile"),
                "the font group must keep exposing all three font options");
        assertFalse(fontSection.contains("ASSET_RELOAD"),
                "font options must not carry REQUIRES_ASSET_RELOAD: it makes the settings"
                        + " screen run a full Minecraft.refreshResources() reload (issue #1562)");
        String bridge = read(root.resolve(
                "forge122/src/main/java/org/soutalab/facet/forge/ui/EngineSettingsBridge.java"));
        assertTrue(bridge.contains("FacetFontAtlas.reloadFontAtlasIfBuilt()"),
                "applyFont must trigger the font atlas's targeted reload after pushing values");
    }
    // ---------------------------------------------------------------------------------------------
    // Census plumbing
    // ---------------------------------------------------------------------------------------------

    private static Path repoRoot() {
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        for (int i = 0; i < 8 && dir != null; i++) {
            if (Files.isDirectory(dir.resolve("forge122")) && Files.isDirectory(dir.resolve("facet-vulkan"))) {
                return dir;
            }
            dir = dir.getParent();
        }
        return fail("could not locate the repository root from " + System.getProperty("user.dir"));
    }

    private static List<Path> mainSources(Path root) throws IOException {
        List<Path> files = new ArrayList<>();
        for (String module : List.of("forge122", "facet-vulkan", "facet-core")) {
            Path src = root.resolve(module).resolve("src/main/java");
            if (!Files.isDirectory(src)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(src)) {
                walk.filter(p -> p.toString().endsWith(".java")).forEach(files::add);
            }
        }
        return files;
    }

    private static String read(Path path) throws IOException {
        return Files.readString(path, StandardCharsets.UTF_8);
    }
}

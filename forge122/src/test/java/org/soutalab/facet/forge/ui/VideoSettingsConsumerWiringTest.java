package org.soutalab.facet.forge.ui;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * The no-dead-settings contract, as a source census: every field of {@link FacetConfig}
 * is either exposed by the video settings pages or is pack-internal state edited through
 * the pack section, and every field has a consumer - a read in a main source file other
 * than the config itself and the pages that expose it (a mixin, a service, or
 * {@link EngineSettingsBridge}, the seat that pushes values into the engine modules).
 * The nine settings retired by the redesign failed exactly this test on the old tree:
 * they were written by the screen and read by nothing.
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
            "shaderPack", "shaderPackOptionOverrides");

    /** Fields edited through the shader pack section rather than an option entry. */
    private static final List<String> PACK_INTERNAL_FIELDS = List.of("shaderPack", "shaderPackOptionOverrides");

    /** Fields retired by the redesign because nothing consumed them. */
    private static final List<String> RETIRED_FIELDS = List.of(
            "legacyBiomeBlendRadius", "alwaysDeferChunkUpdates", "useEntityCulling",
            "useFogOcclusion", "useBlockFaceCulling", "useTranslucentFaceSorting",
            "cpuRenderAheadLimit");

    /** The engine seats the bridge must keep pushing to. */
    private static final List<String> BRIDGE_TARGETS = List.of(
            "setPresentModeRequested", "setImageCountOverride", "setUploadBudgetOverrideBytes",
            "setRegionBytesOverride", "setPacingEnabledOverride", "setMeshBuilderSettings",
            "setPanelEnabledOverride", "setEnabledOverride", "setPassSplitOverride",
            "setTickPercentilesOverride", "setLimitOverride", "setValidationOverride");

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

    @Test
    void everyConfigFieldIsExposedAndConsumed() throws IOException {
        Path root = repoRoot();
        Path configPath = root.resolve("forge122/src/main/java/org/soutalab/facet/forge/ui/FacetConfig.java");
        Path pagesPath = root.resolve("forge122/src/main/java/org/soutalab/facet/forge/ui/FacetVideoSettingsPages.java");
        String config = read(configPath);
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
            assertTrue(config.contains(" " + field + " ") || config.contains(" " + field + ";")
                            || config.contains(" " + field + " ="),
                    "FacetConfig no longer declares " + field + " (update this contract with the schema)");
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

    @Test
    void retiredFieldsStayRetired() throws IOException {
        Path root = repoRoot();
        String config = read(root.resolve(
                "forge122/src/main/java/org/soutalab/facet/forge/ui/FacetConfig.java"));
        for (String field : RETIRED_FIELDS) {
            assertFalse(config.contains(field),
                    "retired field " + field + " is back in the schema without a consumer");
        }
    }

    @Test
    void bridgePushesEveryEngineSeat() throws IOException {
        Path root = repoRoot();
        String bridge = read(root.resolve(
                "forge122/src/main/java/org/soutalab/facet/forge/ui/EngineSettingsBridge.java"));
        for (String target : BRIDGE_TARGETS) {
            assertTrue(bridge.contains(target),
                    "EngineSettingsBridge no longer pushes " + target);
        }
    }
}

package org.soutalab.facet.forge.ui;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonSyntaxException;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Facet's native client configuration, stored at {@code config/facet-options.json}.
 *
 * <p>Clean v0.4.0 schema: does not read any legacy options file, carries no donation
 * notification flags, and omits retired Celeritas terrain/raster legacy fields. Writes are
 * atomic (temp file + rename) and loads are defensive against missing, empty, malformed, or
 * partially-null JSON files.
 *
 * <p>Corruption handling is confined to load time (BH25-C1): a file whose content cannot
 * be used is quarantined — renamed to {@code facet-options.json.broken.<timestamp>} with
 * its content untouched — and a fresh config takes its place, after which the session runs
 * in the completely normal state (no degraded flag reaches the save paths or the UI). If
 * the quarantine rename itself fails, the original is left in place and the returned
 * config is read-only, so no save can ever overwrite an un-quarantined original.
 */
public class FacetConfig {
    private static final Logger LOGGER = LogManager.getLogger("Facet");

    public static final String DEFAULT_FILE_NAME = "facet-options.json";

    public QualitySettings quality = new QualitySettings();
    public PerformanceSettings performance = new PerformanceSettings();
    public LightingSettings lighting = new LightingSettings();
    public AdvancedSettings advanced = new AdvancedSettings();
    public ShaderSettings shaders = new ShaderSettings();
    public PresentationSettings presentation = new PresentationSettings();
    public TerrainSettings terrain = new TerrainSettings();
    public DebugSettings debug = new DebugSettings();
    public ZoomSettings zoom = new ZoomSettings();

    private transient boolean readOnly;
    private transient Path configPath;

    public static class QualitySettings {
        public GraphicsQuality weatherQuality = GraphicsQuality.DEFAULT;

        /**
         * Consumed in RenderGlobalMixin at the end of {@code loadRenderers}: substitutes
         * {@code leavesQuality.isFancy(vanillaMode)} into {@code BlockLeaves.setGraphicsLevel}.
         */
        public GraphicsQuality leavesQuality = GraphicsQuality.DEFAULT;

        /**
         * Facet's native leaf culling (III-1). Default is SOLID; NONE disables leaf culling.
         */
        public LeafCullingMode leafCullingMode = LeafCullingMode.SOLID;

        public boolean enableVignette = true;
    }

    public static class PerformanceSettings {
        /**
         * Worker threads for terrain mesh building: 0 = automatic (cores - 2, at least 2).
         * Consumed by FacetTerrainDriver when it creates its TerrainBuildScheduler.
         */
        public int chunkBuilderThreads = 0;
        public boolean animateOnlyVisibleTextures = true;

        /**
         * Pace CPU frame submission to the display refresh while presenting FIFO.
         * Consumed by FacetFramePacing through EngineSettingsBridge.
         */
        public boolean paceToRefresh = true;

        // Idle/unfocused frame cap (default OFF so headless validation/KPI legs are not silently capped).
        public boolean useIdleFrameCap = false;
        public int unfocusedFrameLimit = 30;
        public int idleFrameLimit = 30;
        public int idleDelaySeconds = 300;
    }

    public static class LightingSettings {
        /**
         * Native GPU Dynamic Lights toggle (v0.4.0 default ON). Can still be overridden for A/B
         * fixture legs via {@code -Dfacet.dynamicLights=true|false}.
         */
        public boolean enableDynamicLights = true;
    }

    public static class ZoomSettings {
        /** Built-in OptiFine-style FOV zoom (R-92). Default OFF; keybind unbound by default. */
        public boolean enabled = false;
        public float zoomFactor = 4.0f;
        public boolean smoothZoom = true;
        public boolean cinematicCamera = false;
    }

    public static class AdvancedSettings {
        /**
         * Per-frame mesh/texture upload byte budget. AUTO keeps the engine's device-class
         * defaults; UNLIMITED removes the cap. Consumed by VulkanContext when its upload
         * budget ledger is created (engine start), through EngineSettingsBridge.
         */
        public UploadBudget uploadBudget = UploadBudget.AUTO;

        /**
         * Size of one Lane 2 records-ring slot region, in MiB (1..8). Consumed by
         * RecordsRing when a ring is created, through EngineSettingsBridge.
         */
        public int recordsRingSlotMiB = 4;
    }

    public static class PresentationSettings {
        /**
         * How finished frames are handed to the display: VSYNC queues them at the refresh
         * rate (Vulkan FIFO), LOW_LATENCY presents the newest frame without the queue
         * (Mailbox), UNSYNCED presents immediately and may tear (Immediate). Consumed by
         * VulkanSwapchain's present-mode request, through EngineSettingsBridge; the vanilla
         * enableVsync flag is kept as its mapping (on only for VSYNC).
         */
        public PresentMode presentMode = PresentMode.VSYNC;

        /**
         * Preferred number of swapchain images (2..4). Consumed by VulkanSwapchain when
         * the swapchain is created, through EngineSettingsBridge.
         */
        public int swapchainImages = 3;
    }

    public static class TerrainSettings {
        /**
         * Greedy meshing: merge coplanar same-material faces into larger quads while
         * building terrain. Consumed by FacetTerrainDriver's MesherOptions, through
         * EngineSettingsBridge; the -Dfacet.terrain.greedy=false leg arm still wins.
         */
        public boolean greedyMeshing = true;
    }

    /**
     * The diagnostics section: switches and dials for the engine's own instruments.
     * Every field is pushed through EngineSettingsBridge into the seat that reads it;
     * the matching -D properties and harness keys remain the launch-time seats and win
     * again when nothing is pushed.
     */
    public static class DebugSettings {
        /** Show Facet's panel in the F3 overlay. Consumed by FacetF3Overlay. */
        public boolean showF3Panel = true;

        /** Show the F3 panel's full counter set instead of the curated lines. FacetF3Overlay. */
        public boolean f3FullSummary = false;

        /** F3 frames a built panel section is shown for before it is rebuilt. FacetF3Overlay. */
        public int f3SectionRefreshFrames = 20;

        /** Repeating periodic diagnostic lines (facet.debug.periodicLogs). PeriodicLog. */
        public boolean periodicLogs = false;

        /** Repeating renderer diagnostic lines (facet.vulkan.diagnostics). VulkanDiagnostics. */
        public boolean diagnostics = false;

        /** Frame pass-split timing report (harness passSplit). FramePassTimings. */
        public boolean passSplit = false;

        /** Tick percentile report (harness tickPercentiles). FramePassTimings. */
        public boolean tickPercentiles = false;

        /** Log lines admitted per [Facet] tag before the limiter cuts a tag. FacetLogLimiter. */
        public int logLinesPerTag = 16;

        /** Khronos Vulkan validation layer at instance creation (next start). VulkanContext. */
        public boolean validationLayers = false;
    }

    public static class ShaderSettings {
        /**
         * The selected shader pack: a pack name from the shaderpacks directory (the folder
         * holding its {@code shaders/} directory), or empty for packs off. Consumed by the
         * pack runtime at world load; edited through the shader pack screen.
         */
        public String shaderPack = "";

        /**
         * The user's option-menu choices, as compile overrides, keyed by pack name.
         * Overrides belong to the pack they were made under: a single global map
         * silently carried one pack's values into every other pack that happens to
         * share an option name (BH8-2).
         */
        public java.util.Map<String, java.util.Map<String, String>> shaderPackOptionOverrides =
                new java.util.LinkedHashMap<>();

        /** The saved option overrides of one pack, created empty when the pack has none. */
        public java.util.Map<String, String> optionOverridesFor(String packName) {
            return shaderPackOptionOverrides.computeIfAbsent(packName,
                    name -> new java.util.LinkedHashMap<>());
        }
    }

    public enum GraphicsQuality {
        DEFAULT("facet.options.quality.default"),
        FANCY("options.clouds.fancy"),
        FAST("options.clouds.fast");

        private final String translationKey;

        GraphicsQuality(String translationKey) {
            this.translationKey = translationKey;
        }

        public String translationKey() {
            return this.translationKey;
        }

        public boolean isFancy(boolean fancyGraphics) {
            return (this == FANCY) || (this == DEFAULT && fancyGraphics);
        }
    }

    /**
     * Native leaf-culling modes: NONE turns both mechanisms off; HOLLOW culls leaf faces facing
     * two or more consecutive leaves; SOLID_AGGRESSIVE renders a leaf as opaque when blocked on
     * all four horizontal sides; SOLID requires all six sides to be blocked.
     */
    public enum LeafCullingMode {
        NONE("facet.options.leaf_culling_mode.none"),
        HOLLOW("facet.options.leaf_culling_mode.hollow"),
        SOLID_AGGRESSIVE("facet.options.leaf_culling_mode.solid_aggressive"),
        SOLID("facet.options.leaf_culling_mode.solid");

        private final String translationKey;

        LeafCullingMode(String translationKey) {
            this.translationKey = translationKey;
        }

        public String translationKey() {
            return this.translationKey;
        }
    }

    /** How finished frames are handed to the display; see {@link PresentationSettings}. */
    public enum PresentMode {
        VSYNC("facet.options.present_mode.vsync"),
        LOW_LATENCY("facet.options.present_mode.low_latency"),
        UNSYNCED("facet.options.present_mode.unsynced");

        private final String translationKey;

        PresentMode(String translationKey) {
            this.translationKey = translationKey;
        }

        public String translationKey() {
            return this.translationKey;
        }
    }

    /** Per-frame upload byte budget presets; see {@link AdvancedSettings}. */
    public enum UploadBudget {
        AUTO("facet.options.upload_budget.auto"),
        MIB_4("facet.options.upload_budget.mib_4"),
        MIB_8("facet.options.upload_budget.mib_8"),
        MIB_16("facet.options.upload_budget.mib_16"),
        MIB_32("facet.options.upload_budget.mib_32"),
        UNLIMITED("facet.options.upload_budget.unlimited");

        private final String translationKey;

        UploadBudget(String translationKey) {
            this.translationKey = translationKey;
        }

        public String translationKey() {
            return this.translationKey;
        }

        /** The override in bytes: null for AUTO (engine default), 0 for UNLIMITED. */
        public Long overrideBytes() {
            return switch (this) {
                case AUTO -> null;
                case MIB_4 -> 4L << 20;
                case MIB_8 -> 8L << 20;
                case MIB_16 -> 16L << 20;
                case MIB_32 -> 32L << 20;
                case UNLIMITED -> 0L;
            };
        }
    }

    private static final Gson GSON = new GsonBuilder()
            .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
            .setPrettyPrinting()
            .excludeFieldsWithModifiers(Modifier.PRIVATE | Modifier.TRANSIENT | Modifier.STATIC)
            .create();

    public static FacetConfig defaults() {
        FacetConfig config = new FacetConfig();
        config.configPath = getConfigPath(DEFAULT_FILE_NAME);
        return config;
    }

    /**
     * Whether a parsed config has every section present so callers never observe a null section.
     */
    static boolean isUsable(FacetConfig config) {
        return config != null
                && config.quality != null
                && config.performance != null
                && config.lighting != null
                && config.advanced != null
                && config.shaders != null
                && config.presentation != null
                && config.terrain != null
                && config.debug != null;
    }

    /**
     * Replaces any null enum fields (e.g. from an unknown enum token in JSON) and clamps numeric
     * fields into their valid bounds.
     */
    static void sanitizeValues(FacetConfig config) {
        if (config.quality.weatherQuality == null) {
            config.quality.weatherQuality = GraphicsQuality.DEFAULT;
        }
        if (config.quality.leavesQuality == null) {
            config.quality.leavesQuality = GraphicsQuality.DEFAULT;
        }
        if (config.quality.leafCullingMode == null) {
            config.quality.leafCullingMode = LeafCullingMode.SOLID;
        }
        config.performance.chunkBuilderThreads = Math.max(0, config.performance.chunkBuilderThreads);
        config.performance.unfocusedFrameLimit = clamp(config.performance.unfocusedFrameLimit, 10, 260);
        config.performance.idleFrameLimit = clamp(config.performance.idleFrameLimit, 10, 260);
        config.performance.idleDelaySeconds = clamp(config.performance.idleDelaySeconds, 30, 1800);
        if (config.presentation.presentMode == null) {
            config.presentation.presentMode = PresentMode.VSYNC;
        }
        config.presentation.swapchainImages = clamp(config.presentation.swapchainImages, 2, 4);
        if (config.advanced.uploadBudget == null) {
            config.advanced.uploadBudget = UploadBudget.AUTO;
        }
        config.advanced.recordsRingSlotMiB = clamp(config.advanced.recordsRingSlotMiB, 1, 8);
        config.debug.f3SectionRefreshFrames = clamp(config.debug.f3SectionRefreshFrames, 1, 600);
        config.debug.logLinesPerTag = clamp(config.debug.logLinesPerTag, 0, 1024);
        if (config.shaders.shaderPack == null) {
            config.shaders.shaderPack = "";
        }
        if (config.shaders.shaderPackOptionOverrides == null) {
            config.shaders.shaderPackOptionOverrides = new java.util.LinkedHashMap<>();
        }
        config.shaders.shaderPackOptionOverrides.replaceAll((pack, overrides) ->
                overrides != null ? overrides : new java.util.LinkedHashMap<>());
        if (config.zoom == null) {
            config.zoom = new ZoomSettings();
        }
        config.zoom.zoomFactor = org.soutalab.facet.forge.zoom.FacetZoomState.clampFactor(config.zoom.zoomFactor);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    public static FacetConfig load() {
        return load(getConfigPath(DEFAULT_FILE_NAME));
    }

    public static FacetConfig load(String fileName) {
        return load(getConfigPath(fileName));
    }

    public static FacetConfig load(Path path) {
        FacetConfig config;
        boolean resaveConfig = true;
        boolean protectOriginal = false;

        if (Files.exists(path)) {
            try {
                String text = Files.readString(path, StandardCharsets.UTF_8);
                config = GSON.fromJson(migrateLegacyOptionOverrides(text), FacetConfig.class);
            } catch (IOException e) {
                throw new RuntimeException("Could not read Facet config: " + path, e);
            } catch (JsonSyntaxException e) {
                LOGGER.error("Could not parse Facet config at {}", path, e);
                config = new FacetConfig();
                if (!quarantineUnusableFile(path)) {
                    resaveConfig = false;
                    protectOriginal = true;
                }
            }
        } else {
            config = new FacetConfig();
        }

        if (!isUsable(config)) {
            LOGGER.error("Facet config at {} was empty or missing required sections", path);
            config = new FacetConfig();
            if (Files.exists(path) && !quarantineUnusableFile(path)) {
                resaveConfig = false;
                protectOriginal = true;
            }
        }

        config.configPath = path;
        sanitizeValues(config);
        if (protectOriginal) {
            // The broken original could not be moved out of the way, so it still sits
            // at the config path: this session's config must never write over it.
            config.setReadOnly();
        }

        if (resaveConfig) {
            try {
                writeToDisk(config);
            } catch (IOException e) {
                throw new RuntimeException("Could not write Facet config: " + path, e);
            }
        }

        return config;
    }

    private static final DateTimeFormatter QUARANTINE_STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    /** The rename behind {@link #quarantineUnusableFile}; a seam so tests can fail it. */
    @FunctionalInterface
    interface QuarantineMover {
        void move(Path from, Path to) throws IOException;
    }

    static QuarantineMover quarantineMover = (from, to) -> Files.move(from, to);

    /**
     * The quarantine target for an unusable config file:
     * {@code <file name>.broken.<yyyyMMdd-HHmmss>}, with a sequence suffix appended
     * while the name is taken, so a later corruption never overwrites an earlier
     * quarantined file.
     */
    static Path quarantinePath(Path path) {
        String baseName = path.getFileName() + ".broken." + QUARANTINE_STAMP.format(LocalDateTime.now());
        Path candidate = path.resolveSibling(baseName);
        int sequence = 2;
        while (Files.exists(candidate)) {
            candidate = path.resolveSibling(baseName + "." + sequence);
            sequence++;
        }
        return candidate;
    }

    /**
     * Moves an unusable config file to its quarantine name, preserving its content
     * byte-for-byte for manual recovery, and returns whether the original path is now
     * free for a fresh config. On failure the original is left exactly where it was
     * and the caller keeps this session's config read-only instead.
     */
    private static boolean quarantineUnusableFile(Path path) {
        Path target = quarantinePath(path);
        try {
            quarantineMover.move(path, target);
        } catch (IOException | RuntimeException e) {
            LOGGER.error("Could not quarantine the unusable Facet config at {};"
                    + " leaving the original untouched and keeping this session's config"
                    + " read-only so no save can overwrite it", path, e);
            return false;
        }
        LOGGER.warn("Quarantined the unusable Facet config: {} -> {}."
                + " The original content is preserved there; fix it and move it back"
                + " to restore those settings", path, target);
        return true;
    }

    /**
     * Rewrites the pre-per-pack form of {@code shader_pack_option_overrides} - a flat
     * option-name-to-value map - into the per-pack form before Gson sees it, so a
     * config written by an older build keeps its values instead of failing the
     * whole parse and resetting every section. The flat values are attributed to
     * the pack the file has selected, the only attribution the old form supports;
     * with no pack selected they cannot be attributed to any pack and are dropped
     * with a warning rather than left to leak into whichever pack comes next.
     * Anything that is not recognizably the flat form is returned unchanged and
     * judged by the normal parse.
     */
    private static String migrateLegacyOptionOverrides(String json) {
        com.google.gson.JsonElement root;
        try {
            root = new com.google.gson.JsonParser().parse(json);
        } catch (JsonSyntaxException e) {
            return json;
        }
        if (!root.isJsonObject()) {
            return json;
        }
        com.google.gson.JsonElement shadersElement = root.getAsJsonObject().get("shaders");
        if (shadersElement == null || !shadersElement.isJsonObject()) {
            return json;
        }
        com.google.gson.JsonObject shaders = shadersElement.getAsJsonObject();
        com.google.gson.JsonElement overridesElement = shaders.get("shader_pack_option_overrides");
        if (overridesElement == null || !overridesElement.isJsonObject()) {
            return json;
        }
        com.google.gson.JsonObject overrides = overridesElement.getAsJsonObject();
        for (java.util.Map.Entry<String, com.google.gson.JsonElement> entry : overrides.entrySet()) {
            if (!entry.getValue().isJsonPrimitive()
                    || !entry.getValue().getAsJsonPrimitive().isString()) {
                return json; // Already the per-pack form (or something else entirely).
            }
        }
        if (overrides.size() == 0) {
            return json;
        }
        com.google.gson.JsonElement packElement = shaders.get("shader_pack");
        String pack = packElement != null && packElement.isJsonPrimitive()
                ? packElement.getAsString() : "";
        if (pack.isEmpty()) {
            LOGGER.warn("Dropping shader pack option overrides saved without a selected pack:"
                    + " they cannot be attributed to a pack");
            shaders.add("shader_pack_option_overrides", new com.google.gson.JsonObject());
        } else {
            com.google.gson.JsonObject wrapped = new com.google.gson.JsonObject();
            wrapped.add(pack, overrides);
            shaders.add("shader_pack_option_overrides", wrapped);
        }
        return GSON.toJson(root);
    }

    private static Path getConfigPath(String name) {
        return Paths.get("config", name);
    }

    public void save() {
        try {
            writeToDisk(this);
        } catch (IOException e) {
            throw new RuntimeException("Couldn't save Facet configuration changes", e);
        }
        LOGGER.info("Flushed changes to Facet configuration");
    }

    public static void writeToDisk(FacetConfig config) throws IOException {
        if (config.isReadOnly()) {
            throw new IllegalStateException("Config file is read-only");
        }
        Path target = config.configPath != null ? config.configPath : getConfigPath(DEFAULT_FILE_NAME);
        Path dir = target.getParent();
        if (dir != null) {
            if (!Files.exists(dir)) {
                Files.createDirectories(dir);
            } else if (!Files.isDirectory(dir)) {
                throw new IOException("Not a directory: " + dir);
            }
        }

        Path tempPath = target.resolveSibling(target.getFileName() + ".tmp");
        Files.writeString(tempPath, GSON.toJson(config), StandardCharsets.UTF_8);

        try {
            Files.move(tempPath, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tempPath, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public boolean isReadOnly() {
        return this.readOnly;
    }

    public void setReadOnly() {
        this.readOnly = true;
    }

    public Path getConfigPath() {
        return this.configPath;
    }

    public String getFileName() {
        return this.configPath != null ? this.configPath.getFileName().toString() : DEFAULT_FILE_NAME;
    }
}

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

    /**
     * Largest config file either reader will read whole: the same 4 MiB bound
     * {@code EarlyGpuDevicePreference} already applies to this file, so both readers agree
     * on what a config may be. A larger file is unusable content, not a reason to read
     * gigabytes into memory (and parse them twice) on the way to an {@code OutOfMemoryError}
     * that escapes the quarantine and refresh catches.
     */
    static final long MAX_CONFIG_FILE_BYTES = 4L * 1024 * 1024;

    public QualitySettings quality = new QualitySettings();
    public PerformanceSettings performance = new PerformanceSettings();
    public LightingSettings lighting = new LightingSettings();
    public AdvancedSettings advanced = new AdvancedSettings();
    public ShaderSettings shaders = new ShaderSettings();
    public PresentationSettings presentation = new PresentationSettings();
    public TerrainSettings terrain = new TerrainSettings();
    public DebugSettings debug = new DebugSettings();
    public ZoomSettings zoom = new ZoomSettings();
    public LodSettings lod = new LodSettings();
    public ElementsSettings elements = new ElementsSettings();
    public FontSettings font = new FontSettings();

    private transient boolean readOnly;
    private transient Path configPath;
    /** Last-seen change stamp (modified time and size) of the file; see {@link #refreshElementsFromDisk()}. */
    private transient long fileStamp = Long.MIN_VALUE;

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

        /**
         * HUD cache (ruling §2.2, v0.4.1): caches the static HUD layer and re-runs the cached
         * overlay elements only on invalidation or the bounded refresh. Default ON since the
         * G5 main integration (C-2 / q-facet-v040-0147): the composite seat is registered and
         * the K-HUD acceptance leg passed (PR #516), so the staged OFF default only kept the
         * cache from ever running for real users. Consumed by HudCacheController through
         * EngineSettingsBridge.
         */
        public boolean useHudCache = true;

        /**
         * Bounded HUD cache refresh rate in Hz [10..60]; default 10. The periodic refresh is
         * only the safety net for mod HUD elements the vanilla fingerprint cannot see: vanilla
         * state changes invalidate immediately through the fingerprint, so the net does not
         * need to run at the 20 Hz tick rate. Measured on the E2EE Fly20 leg at tip 631e7aea51
         * (RX 6400, passSplit window of 512 frames): refresh requests drove essentially all of
         * the cache's 490 completed cycles (vanilla invalidations: 2), and 1,957 of 2,745 headed
         * frames were rebuild passes, which is where the gui bracket's p50 of 1.6 ms sits.
         * Halving the refresh rate halves that recurring capture work; users who need a
         * faster net for a specific mod HUD can still raise it up to 60.
         */
        public int hudCacheRefreshHz = 10;

        /**
         * Cap cached-HUD repaint cycle starts at the measured monitor refresh while
         * vsync is off (#3410): fingerprint/bounded-refresh rebuilds start at most
         * once per display interval, the retained front face presenting meanwhile.
         * Structural changes bypass; vsync on and unmeasured refresh are uncapped.
         * Default ON; turn off to restore zero-delay repaint starts.
         */
        public boolean capHudRedrawAtRefresh = true;

        /**
         * Overlay element names (RenderGameOverlayEvent.ElementType) the user forces to draw
         * live every frame even while the HUD cache is on, on top of the ruling's fixed Live set.
         */
        public java.util.List<String> hudCacheLiveExclusions = new java.util.ArrayList<>();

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

        /**
         * Issue #1752, group 3: per-category dynamic-light toggles. Every category defaults
         * ON, so the defaults reproduce the pre-group-3 gather exactly. Consumed by
         * {@code MinecraftDynamicLightService} through {@code DynamicLightPolicy} on every
         * gather. The underwater-torch option from the same group was declined by the
         * maintainer and is deliberately absent.
         */
        public boolean dynamicLightOwnHand = true;
        /** Other players' held stacks as dynamic-light sources. */
        public boolean dynamicLightOtherPlayers = true;
        /** Dropped items (EntityItem) as dynamic-light sources. */
        public boolean dynamicLightDroppedItems = true;
        /** Non-player living entities' held stacks (and ignited creepers) as sources. */
        public boolean dynamicLightMobs = true;
        /** Burning entities as level-15 sources, whatever category they also belong to. */
        public boolean dynamicLightBurning = true;

        /**
         * Issue #1752, group 3: modpack light-level overrides for items, one entry per
         * string, in the form {@code modid:item=level} or {@code modid:item@meta=level}
         * (level 0..15; 0 suppresses a source that would otherwise glow). An entry wins
         * over the built-in rules for that stack. Malformed entries are ignored.
         */
        public java.util.List<String> dynamicLightItemOverrides = new java.util.ArrayList<>();

        /**
         * Issue #1752, group 3: modpack light-level overrides for entities, one entry per
         * string, in the form {@code modid:entity=level} (level 0..15; the entity's
         * registry name, e.g. {@code minecraft:blaze}). An entry makes the named entity a
         * source at that level (subject to its category toggle) and wins over the built-in
         * rules for that entity. Malformed entries are ignored.
         */
        public java.util.List<String> dynamicLightEntityOverrides = new java.util.ArrayList<>();

        /**
         * Issue #1752, group 4: how Coloured Lux lights join the terrain light grid.
         * Default ADDED is the historical behaviour. The maintainer declined the
         * "spread like light" mode, so it is deliberately absent.
         */
        public ColoredLightsMode coloredLightsMode = ColoredLightsMode.ADDED;
    }

    /**
     * Issue #1752, group 4: the coloured-light modes the settings offer. OFF drops
     * coloured sources entirely; TINTED gives a source the torch brightness rule
     * (level minus distance, brightest wins) with only its colour taken from the
     * source; ADDED is the historical Lux mapping (colour added with a squared
     * falloff). There is no spread/propagation mode: the maintainer declined it
     * for the cost of light updates and section rebuilds.
     */
    public enum ColoredLightsMode {
        OFF("facet.options.colored_lights_mode.off"),
        TINTED("facet.options.colored_lights_mode.tinted"),
        ADDED("facet.options.colored_lights_mode.added");

        private final String translationKey;

        ColoredLightsMode(String translationKey) {
            this.translationKey = translationKey;
        }

        public String translationKey() {
            return this.translationKey;
        }
    }

    public static class ZoomSettings {
        /** Built-in OptiFine-style FOV zoom (R-92). Default OFF; keybind unbound by default. */
        public boolean enabled = false;
        public float zoomFactor = 4.0f;
        public boolean smoothZoom = true;
        public boolean cinematicCamera = false;
    }

    public static class LodSettings {
        /** Lane 4 native distant LOD terrain (DESIGN-LANE4 §6). Default OFF until K-L4 gates pass. */
        public boolean lodEnabled = false;
        /** Maximum Lane 4 LOD distance in chunks (32, 64, 128). */
        public int lodDistanceChunks = 32;
        /** CPU columnar cache hard limit in MiB (48..256). */
        public int lodCacheLimitMiB = 96;
    }

    /**
     * Element toggles and the per-type tables of issue #429 sections 12 and 13.
     *
     * <p>Every default here is the vanilla behaviour: all three element families draw, no entity rule is
     * configured (a negative limit means "no limit"), and every particle spawn is admitted at rate 1.0.
     * The tables are consulted by {@code FacetRenderSettings}, which re-reads this section at most once a
     * second, so an edit here (settings screen or file) takes effect without a restart.
     */
    public static class ElementsSettings {
        /** Draw entities at all. Off is the element toggle, not a distance: nothing entity-shaped is drawn. */
        public boolean drawEntities = true;
        /** Draw block entities (TESRs). */
        public boolean drawBlockEntities = true;
        /** Draw particles (both the lit and the unlit particle passes). */
        public boolean drawParticles = true;
        /** Default maximum entity draw distance in blocks; negative means no limit. */
        public double entityMaxDistanceBlocks = -1.0;
        /** Default maximum vertical distance in blocks; negative means no vertical limit. */
        public double entityMaxYDifferenceBlocks = -1.0;
        /**
         * Per entity-type distance rules, keyed by registry name ({@code minecraft:zombie}) or by the entity
         * class's simple name. A rule's distance uses {@link #entityMaxYDifferenceBlocks} as its vertical limit,
         * so naming a type is "this family, and the table's vertical cap".
         */
        public java.util.Map<String, Double> entityMaxDistanceByType = new java.util.LinkedHashMap<>();
        /**
         * Default particle spawn rate: 1.0 is vanilla (every spawn admitted), 0 drops every spawn, and 0.25
         * admits one in four deterministically (see {@code FacetParticleSpawnBudget}).
         */
        public double particleSpawnRate = 1.0;
        /** Per particle-type spawn rates, keyed by the numeric particle id as a string. */
        public java.util.Map<String, Double> particleSpawnRateByType = new java.util.LinkedHashMap<>();
        /**
         * Opt-in async ticking for allowlisted pure-physics vanilla particles (issue #429 section 12).
         * Default is {@code false} (synchronous) for mod-particle thread safety.
         */
        public boolean asyncParticleTick = false;
        /** Per-tick spatial light cache for particles (issue #429 section 12). */
        public boolean particleLightCache = true;
    }

    /**
     * Glyph atlas rendering settings (issues #1179 and #1319). Every value is a request
     * the atlas build honours within its own hard limits, pushed into
     * {@code FacetFontAtlas} through {@link EngineSettingsBridge}; they take effect on
     * the next resource reload, which is when the atlas is rebuilt.
     */
    public static class FontSettings {
        /**
         * Supersample factor for the glyph atlas: AUTO keeps the engine's size-budgeted
         * choice; X1/X2/X4 request that factor, still capped by the atlas edge and texel
         * budget, so a pack whose sheets are already large per glyph cannot overflow
         * the atlas by asking.
         */
        public FontSupersample fontSupersample = FontSupersample.AUTO;

        /**
         * Magnification filter for the glyph atlas upload: AUTO keeps the behaviour
         * PR #1278 landed (linear while the atlas is supersampled or a font pack asks
         * for it, nearest at factor 1); SHARP forces nearest and SMOOTH forces linear,
         * in both cases over the pack's own request - the player's explicit choice wins.
         */
        public FontFilter fontFilter = FontFilter.AUTO;

        /**
         * Custom font file (issue #1319): a TTF/OTF whose glyphs the atlas is
         * rasterised from instead of the built-in raster, through the same
         * re-rasterisation the vector probe uses - cell geometry, UVs and advances
         * stay with the sheets, only the glyph shapes change. Relative paths resolve
         * against the game directory, and a file name is also looked up in the
         * {@code fonts} folder inside it (the settings screen's choices come from
         * there). Empty, the default, keeps the built-in font. A file that is
         * missing, unreadable or not a font falls back to the built-in font; the
         * setting never fails a load or a settings change.
         */
        public String fontFile = "";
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

        /**
         * Which physical GPU Facet renders on (issue #1881): "auto" (deterministic
         * ranking: discrete before integrated, never enumeration order), "discrete",
         * "integrated", a device-name substring, or a device UUID. Consumed by
         * VulkanContext's device selection through EngineSettingsBridge; a change
         * applies on the next start. An unmatched value falls back to "auto" with a
         * warning in the log.
         */
        public String gpuDevice = "auto";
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

        /** Log lines admitted per bounded [Facet] tag before the limiter cuts it; unlisted tags print in full. FacetLogLimiter. */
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

    /** Glyph atlas supersample request; see {@link FontSettings}. */
    public enum FontSupersample {
        AUTO("facet.options.font_supersample.auto", 0),
        X1("facet.options.font_supersample.x1", 1),
        X2("facet.options.font_supersample.x2", 2),
        X4("facet.options.font_supersample.x4", 4);

        private final String translationKey;
        private final int requestedFactor;

        FontSupersample(String translationKey, int requestedFactor) {
            this.translationKey = translationKey;
            this.requestedFactor = requestedFactor;
        }

        public String translationKey() {
            return this.translationKey;
        }

        /** The requested factor: 0 for AUTO, the engine's spelling of "no request". */
        public int requestedFactor() {
            return this.requestedFactor;
        }
    }

    /** Glyph atlas magnification filter request; see {@link FontSettings}. */
    public enum FontFilter {
        AUTO("facet.options.font_filter.auto"),
        SHARP("facet.options.font_filter.sharp"),
        SMOOTH("facet.options.font_filter.smooth");

        private final String translationKey;

        FontFilter(String translationKey) {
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
     * Whether the file parsed to a config at all. An empty or {@code null} JSON document parses to
     * {@code null} and is quarantined; a config with a missing or {@code null} section is usable,
     * because {@link #sanitizeValues} defaults that one section and keeps every other.
     */
    static boolean isUsable(FacetConfig config) {
        return config != null;
    }

    /**
     * Replaces any null enum fields (e.g. from an unknown enum token in JSON) and clamps numeric
     * fields into their valid bounds.
     */
    static void sanitizeValues(FacetConfig config) {
        // A section missing from the file (or null in it) is defaulted on its own; it used to
        // quarantine the whole file and reset every other section.
        if (config.quality == null) {
            config.quality = new QualitySettings();
        }
        if (config.performance == null) {
            config.performance = new PerformanceSettings();
        }
        if (config.lighting == null) {
            config.lighting = new LightingSettings();
        }
        if (config.advanced == null) {
            config.advanced = new AdvancedSettings();
        }
        if (config.shaders == null) {
            config.shaders = new ShaderSettings();
        }
        if (config.presentation == null) {
            config.presentation = new PresentationSettings();
        }
        if (config.terrain == null) {
            config.terrain = new TerrainSettings();
        }
        if (config.debug == null) {
            config.debug = new DebugSettings();
        }
        if (config.quality.weatherQuality == null) {
            config.quality.weatherQuality = GraphicsQuality.DEFAULT;
        }
        if (config.quality.leavesQuality == null) {
            config.quality.leavesQuality = GraphicsQuality.DEFAULT;
        }
        if (config.quality.leafCullingMode == null) {
            config.quality.leafCullingMode = LeafCullingMode.SOLID;
        }
        // The slider tops out at max(2, cores); a hand-edited value above that would size the
        // terrain build pool from the file (100000 asks for a 100k-thread pool).
        config.performance.chunkBuilderThreads = clamp(config.performance.chunkBuilderThreads, 0,
                Math.max(2, Runtime.getRuntime().availableProcessors()));
        config.performance.hudCacheRefreshHz = clamp(config.performance.hudCacheRefreshHz, 10, 60);
        if (config.performance.hudCacheLiveExclusions == null) {
            config.performance.hudCacheLiveExclusions = new java.util.ArrayList<>();
        }
        config.performance.unfocusedFrameLimit = clamp(config.performance.unfocusedFrameLimit, 10, 260);
        config.performance.idleFrameLimit = clamp(config.performance.idleFrameLimit, 10, 260);
        config.performance.idleDelaySeconds = clamp(config.performance.idleDelaySeconds, 30, 1800);
        if (config.lighting.coloredLightsMode == null) {
            config.lighting.coloredLightsMode = ColoredLightsMode.ADDED;
        }
        if (config.lighting.dynamicLightItemOverrides == null) {
            config.lighting.dynamicLightItemOverrides = new java.util.ArrayList<>();
        }
        if (config.lighting.dynamicLightEntityOverrides == null) {
            config.lighting.dynamicLightEntityOverrides = new java.util.ArrayList<>();
        }
        if (config.presentation.presentMode == null) {
            config.presentation.presentMode = PresentMode.VSYNC;
        }
        config.presentation.swapchainImages = clamp(config.presentation.swapchainImages, 2, 4);
        if (config.presentation.gpuDevice == null || isAsciiBlank(config.presentation.gpuDevice)) {
            config.presentation.gpuDevice = "auto";
        }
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
        if (config.lod == null) {
            config.lod = new LodSettings();
        }
        config.lod.lodDistanceChunks = clamp(config.lod.lodDistanceChunks, 32, 128);
        config.lod.lodCacheLimitMiB = clamp(config.lod.lodCacheLimitMiB, 48, 256);
        if (config.font == null) {
            config.font = new FontSettings();
        }
        if (config.font.fontSupersample == null) {
            config.font.fontSupersample = FontSupersample.AUTO;
        }
        if (config.font.fontFilter == null) {
            config.font.fontFilter = FontFilter.AUTO;
        }
        if (config.font.fontFile == null) {
            config.font.fontFile = "";
        }
        if (config.elements == null) {
            config.elements = new ElementsSettings();
        }
        if (config.elements.entityMaxDistanceByType == null) {
            config.elements.entityMaxDistanceByType = new java.util.LinkedHashMap<>();
        }
        if (config.elements.particleSpawnRateByType == null) {
            config.elements.particleSpawnRateByType = new java.util.LinkedHashMap<>();
        }
        // A NaN or out-of-range rate would make the throttle's decision arbitrary; clamp it where it is read.
        config.elements.entityMaxDistanceBlocks = sanitizeLimit(config.elements.entityMaxDistanceBlocks);
        config.elements.entityMaxYDifferenceBlocks = sanitizeLimit(config.elements.entityMaxYDifferenceBlocks);
        config.elements.particleSpawnRate = sanitizeRate(config.elements.particleSpawnRate);
        config.elements.entityMaxDistanceByType.replaceAll((key, value) ->
                value == null ? -1.0 : sanitizeLimit(value));
        config.elements.particleSpawnRateByType.replaceAll((key, value) ->
                value == null ? 1.0 : sanitizeRate(value));
    }

    /** {@return {@code blocks} clamped into the table's unit: negative means unset, never non-finite}. */
    private static double sanitizeLimit(double blocks) {
        // +Infinity (a hand-edited 1e999 parses to it) is unset like NaN: it
        // never culls as a limit, and Gson without special floating point
        // values refuses to write it back on the next save.
        return Double.isFinite(blocks) ? Math.max(-1.0, blocks) : -1.0;
    }

    /** {@return {@code rate} clamped into 0..1, never NaN (a NaN would make the spawn decision arbitrary)}. */
    private static double sanitizeRate(double rate) {
        return Double.isNaN(rate) ? 1.0 : Math.max(0.0, Math.min(1.0, rate));
    }

    /**
     * Whether {@code value} is empty or all ASCII whitespace
     * (space/tab/CR/LF/VT/FF). Config whitespace is ASCII, so a
     * Unicode-whitespace/FS-GS-RS-US-only gpuDevice is a literal
     * (non-matching) device name, not blank - unlike
     * {@code String.isBlank}, which also reads those forms as blank.
     * {@code EarlyGpuDevicePreference} already reads this same field
     * that way.
     */
    private static boolean isAsciiBlank(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c != ' ' && c != '\t' && c != '\n' && c != '\r' && c != '\u000B' && c != '\f') {
                return false;
            }
        }
        return true;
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
                long size = Files.size(path);
                if (size > MAX_CONFIG_FILE_BYTES) {
                    LOGGER.error("Facet config at {} is {} bytes, over the {}-byte limit;"
                            + " treating it as unusable", path, size, MAX_CONFIG_FILE_BYTES);
                    config = new FacetConfig();
                    if (!quarantineUnusableFile(path)) {
                        resaveConfig = false;
                        protectOriginal = true;
                    }
                } else {
                    String text = Files.readString(path, StandardCharsets.UTF_8);
                    config = GSON.fromJson(migrateLegacyOptionOverrides(text), FacetConfig.class);
                }
            } catch (java.nio.charset.CharacterCodingException e) {
                // Not valid UTF-8 (a legacy-encoding save with a non-ASCII
                // pack or font name) is unusable content like malformed
                // JSON, not a read failure: quarantine it instead of
                // crashing the launch on the IOException catch.
                LOGGER.error("Could not parse Facet config at {}: not valid UTF-8", path, e);
                config = new FacetConfig();
                if (!quarantineUnusableFile(path)) {
                    resaveConfig = false;
                    protectOriginal = true;
                }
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
            LOGGER.error("Facet config at {} was empty", path);
            config = new FacetConfig();
            if (Files.exists(path) && !quarantineUnusableFile(path)) {
                resaveConfig = false;
                protectOriginal = true;
            }
        }

        config.configPath = path;
        config.fileStamp = stampOf(path);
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
        return resolveConfigPath(gameDirectory(), Paths.get("config", name), name);
    }

    /** The launcher's game directory, or null before launch (tests) or when it cannot be read. */
    private static Path gameDirectory() {
        try {
            java.io.File home = net.minecraft.launchwrapper.Launch.minecraftHome;
            return home == null ? null : home.toPath();
        } catch (Throwable unavailable) {
            return null;
        }
    }

    /**
     * Where the main config lives: {@code <gameDir>/config/<name>}, the same place the early GPU reader
     * looks first. A working-directory-relative path only matches it when the launcher starts the game
     * in its game directory; with another working directory the two readers saw different files and
     * edits did nothing. When the game-directory file does not exist yet and the working-directory one
     * does, it is copied once so the existing settings carry over; the old file is left in place.
     *
     * @param gameDir the game directory, or null to keep the working-directory path
     * @param legacy the working-directory-relative path the config used before
     */
    static Path resolveConfigPath(Path gameDir, Path legacy, String name) {
        if (gameDir == null) {
            return legacy;
        }
        Path canonical = gameDir.resolve("config").resolve(name);
        if (canonical.toAbsolutePath().normalize().equals(legacy.toAbsolutePath().normalize())) {
            return canonical;
        }
        if (!Files.exists(canonical) && Files.isRegularFile(legacy)) {
            try {
                Files.createDirectories(canonical.getParent());
                Files.copy(legacy, canonical);
                LOGGER.info("Copied Facet config {} to {}", legacy.toAbsolutePath(), canonical);
            } catch (IOException e) {
                LOGGER.warn("Could not copy Facet config {} to {}: {}", legacy, canonical, e.toString());
                return legacy;
            }
        }
        return canonical;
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
        // Our own write is not an external edit.
        config.fileStamp = stampOf(target);
    }

    /** Modified time and size of a file as one number, or {@link Long#MIN_VALUE} when it cannot be read. */
    private static long stampOf(Path file) {
        try {
            return Files.getLastModifiedTime(file).toMillis() * 31L + Files.size(file);
        } catch (IOException e) {
            return Long.MIN_VALUE;
        }
    }

    /**
     * Re-reads the {@code elements} section when the config file changed since this object last read or
     * wrote it, so an edit made to the file while the game runs takes effect (the section's contract) and
     * the next GUI save does not write the old values back over it. Only that section is replaced: the
     * settings screen edits every other section in memory, so those are never overwritten from disk. A
     * file that cannot be read or parsed leaves the current values in place.
     *
     * @return whether the section was replaced
     */
    public boolean refreshElementsFromDisk() {
        Path path = this.configPath;
        if (path == null) {
            return false;
        }
        long stamp = stampOf(path);
        if (stamp == this.fileStamp || stamp == Long.MIN_VALUE) {
            return false;
        }
        this.fileStamp = stamp;
        try {
            long size = Files.size(path);
            if (size > MAX_CONFIG_FILE_BYTES) {
                // The stamp above is already consumed, so this warns once per
                // change to the file, never once per poll of the same file.
                LOGGER.warn("Not re-reading the elements section of {}: {} bytes is over"
                        + " the {}-byte limit; keeping the current values",
                        path, size, MAX_CONFIG_FILE_BYTES);
                return false;
            }
            FacetConfig parsed = GSON.fromJson(
                    migrateLegacyOptionOverrides(Files.readString(path, StandardCharsets.UTF_8)), FacetConfig.class);
            if (!isUsable(parsed)) {
                return false;
            }
            // A deleted or null elements section is an edit like any other:
            // sanitizeValues defaults that section, so the deletion takes
            // effect (reset to defaults) instead of the live values staying
            // in force and being written back by the next GUI save.
            sanitizeValues(parsed);
            this.elements = parsed.elements;
            return true;
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Could not re-read the elements section of {}: {}", path, e.toString());
            return false;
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

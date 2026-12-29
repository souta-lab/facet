package org.soutalab.facet.forge.ui;

import org.soutalab.facet.impl.font.FacetFontAtlas;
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

/**
 * The single seat that pushes {@link FacetConfig} values into the engine modules that
 * consume them. The config lives in this (forge) module while its consumers sit in the
 * Vulkan module and the terrain driver, so each consumer exposes a static request seat
 * and this bridge is the only caller that translates config into those requests.
 *
 * <p>Called in full at config load (from {@code FacetMod}'s class init, before
 * any backend exists) and per setting from the video settings pages when a value is
 * applied, so a value the player sets is the value the engine holds from then on.
 */
public final class EngineSettingsBridge {

    private EngineSettingsBridge() {
    }

    /** Pushes every bridged value from the config into its engine seat. */
    public static void applyAll(FacetConfig config) {
        applyPresentMode(config);
        applySwapchainImages(config);
        applyGpuDevice(config);
        applyUploadBudget(config);
        applyRecordsRing(config);
        applyPacing(config);
        applyTerrain(config);
        applyLod(config);
        applyHudCache(config);
        applyDebug(config);
        applyFont(config);
    }

    /**
     * Glyph atlas settings (issues #1179 and #1319): the supersample request, the
     * magnification filter and the custom font file. After the values are pushed, the
     * already-built atlas is reloaded on its own (issue #1562): the font options carry
     * no asset-reload flag, so a font change never triggers the full
     * {@code Minecraft.refreshResources()} reload - only the font atlas texture is
     * re-rasterised, and only when the pushed values differ from the built ones.
     */
    public static void applyFont(FacetConfig config) {
        FacetFontAtlas.setSupersampleOverride(config.font.fontSupersample.requestedFactor());
        FacetFontAtlas.setFilterOverride(switch (config.font.fontFilter) {
            case AUTO -> FacetFontAtlas.FontFilterRequest.AUTO;
            case SHARP -> FacetFontAtlas.FontFilterRequest.SHARP;
            case SMOOTH -> FacetFontAtlas.FontFilterRequest.SMOOTH;
        });
        FacetFontAtlas.setCustomFontFile(config.font.fontFile);
        FacetFontAtlas.reloadFontAtlasIfBuilt();
    }

    /** HUD cache (ruling §2.2): opt-in toggle, bounded refresh rate, user Live exclusions. */
    public static void applyHudCache(FacetConfig config) {
        org.soutalab.facet.forge.hud.HudCacheController.setEnabledOverride(config.performance.useHudCache);
        org.soutalab.facet.forge.hud.HudCacheController.setRefreshHzOverride(config.performance.hudCacheRefreshHz);
        org.soutalab.facet.forge.hud.HudCacheController.setRedrawGateOverride(config.performance.capHudRedrawAtRefresh);
        org.soutalab.facet.forge.hud.HudCacheController.setLiveExclusionsOverride(config.performance.hudCacheLiveExclusions);
    }

    /** The diagnostics section: overlay, log gates, timing instruments, validation. */
    public static void applyDebug(FacetConfig config) {
        FacetF3Overlay.setPanelEnabledOverride(config.debug.showF3Panel);
        FacetF3Overlay.setFullSummaryOverride(config.debug.f3FullSummary);
        FacetF3Overlay.setSectionRefreshFramesOverride(config.debug.f3SectionRefreshFrames);
        PeriodicLog.setEnabledOverride(config.debug.periodicLogs);
        VulkanDiagnostics.setEnabledOverride(config.debug.diagnostics);
        FramePassTimings.setPassSplitOverride(config.debug.passSplit);
        FramePassTimings.setTickPercentilesOverride(config.debug.tickPercentiles);
        FacetLogLimiter.setLimitOverride(config.debug.logLinesPerTag);
        VulkanContext.setValidationOverride(config.debug.validationLayers);
    }

    /** Present mode: the explicit three-way request on the swapchain's policy. */
    public static void applyPresentMode(FacetConfig config) {
        int vkMode = switch (config.presentation.presentMode) {
            case VSYNC -> VulkanSwapchain.PRESENT_FIFO;
            case LOW_LATENCY -> VulkanSwapchain.PRESENT_MAILBOX;
            case UNSYNCED -> VulkanSwapchain.PRESENT_IMMEDIATE;
        };
        VulkanSwapchain.setPresentModeRequested(vkMode);
    }

    /** Physical-device preference (issue #1881): auto/discrete/integrated/name/UUID. */
    public static void applyGpuDevice(FacetConfig config) {
        VulkanContext.setGpuDevicePreference(config.presentation.gpuDevice);
    }

    /** Preferred swapchain image count. */
    public static void applySwapchainImages(FacetConfig config) {
        VulkanSwapchain.setImageCountOverride(config.presentation.swapchainImages);
    }

    /** Per-frame upload byte budget (AUTO clears the override back to the engine default). */
    public static void applyUploadBudget(FacetConfig config) {
        VulkanContext.setUploadBudgetOverrideBytes(config.advanced.uploadBudget.overrideBytes());
    }

    /** Lane 2 records-ring slot region size. */
    public static void applyRecordsRing(FacetConfig config) {
        RecordsRing.setRegionBytesOverride((long) config.advanced.recordsRingSlotMiB << 20);
    }

    /** Pace-to-refresh switch for the frame pacer. */
    public static void applyPacing(FacetConfig config) {
        FacetFramePacing.setPacingEnabledOverride(config.performance.paceToRefresh);
    }

    /** Terrain mesh-builder values: thread count, leaf culling mode, greedy switch. */
    public static void applyTerrain(FacetConfig config) {
        NativeLeafCulling.Mode leafMode =
                NativeLeafCulling.Mode.valueOf(config.quality.leafCullingMode.name());
        FacetTerrainDriver.setMeshBuilderSettings(
                config.performance.chunkBuilderThreads,
                MesherOptions.packOff(leafMode, config.terrain.greedyMeshing));
    }

    /** Lane 4 distant LOD settings: enable switch, LOD distance, CPU cache limit. */
    public static void applyLod(FacetConfig config) {
        org.soutalab.facet.forge.lod.FacetLodDriver.configure(
                config.lod.lodEnabled,
                config.lod.lodDistanceChunks,
                config.lod.lodCacheLimitMiB);
    }
}

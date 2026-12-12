package org.soutalab.facet.forge.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.I18n;
import org.lwjgl.opengl.Display;
import org.soutalab.facet.forge.ui.OptionEntry.ButtonOption;
import org.soutalab.facet.forge.ui.OptionEntry.ConfigTarget;
import org.soutalab.facet.forge.ui.OptionEntry.CycleOption;
import org.soutalab.facet.forge.ui.OptionEntry.OptionGroup;
import org.soutalab.facet.forge.ui.OptionEntry.OptionPage;
import org.soutalab.facet.forge.ui.OptionEntry.SliderOption;
import org.soutalab.facet.forge.ui.OptionEntry.ToggleOption;
import org.soutalab.facet.impl.compat.modernui.MuiGuiScaleHook;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * The video settings sections, cut along Facet's own pipeline instead of any other
 * mod's menu: Display (presentation and window), Terrain (mesh building), Lighting,
 * Quality (textures and detail), Shader Packs, Frame Pacing, Advanced (engine memory
 * and transfer), and Diagnostics (the engine's instruments, for engineers).
 *
 * <p>Every Facet-backed entry names a real consumer: vanilla rows write the game's
 * own options, and each Facet row's field is read by the engine seat its setter pushes
 * through {@link EngineSettingsBridge} (or by a mixin/service that reads the config
 * directly). The consumer-wiring contract test pins that correspondence.
 */
public final class FacetVideoSettingsPages {
    private static final Set<OptionFlag> NONE = Collections.emptySet();
    private static final Set<OptionFlag> RENDERER_RELOAD = EnumSet.of(OptionFlag.REQUIRES_RENDERER_RELOAD);
    private static final Set<OptionFlag> RENDERER_UPDATE = EnumSet.of(OptionFlag.REQUIRES_RENDERER_UPDATE);
    private static final Set<OptionFlag> MESH_THREADS_UPDATE = EnumSet.of(OptionFlag.REQUIRES_MESH_THREADS_UPDATE);
    private static final Set<OptionFlag> ASSET_RELOAD = EnumSet.of(OptionFlag.REQUIRES_ASSET_RELOAD);
    private static final Set<OptionFlag> RESTART = EnumSet.of(OptionFlag.REQUIRES_RESTART);

    private FacetVideoSettingsPages() {
    }

    public static List<OptionPage> createPages(FacetConfig facetOpts, MinecraftOptionsStorage vanillaOpts) {
        return List.of(
                display(facetOpts, vanillaOpts),
                terrain(facetOpts, vanillaOpts),
                lighting(facetOpts, vanillaOpts),
                quality(facetOpts, vanillaOpts),
                shaders(),
                pacing(facetOpts),
                advanced(facetOpts),
                diagnostics(facetOpts)
        );
    }

    // ---- Display ---------------------------------------------------------------------------------

    private static OptionPage display(FacetConfig facetOpts, MinecraftOptionsStorage vanillaOpts) {
        OptionGroup presentation = new OptionGroup("facet.options.groups.presentation", List.of(
                new SliderOption(
                        "options.gamma",
                        "facet.options.brightness.tooltip",
                        ConfigTarget.VANILLA,
                        NONE,
                        0, 100, 1,
                        FacetVideoSettingsPages::formatBrightness,
                        () -> MinecraftOptionsStorage.gammaToPercent(vanillaOpts.getData().gammaSetting),
                        v -> vanillaOpts.getData().gammaSetting = MinecraftOptionsStorage.percentToGamma(v)
                ),
                new CycleOption<>(
                        "facet.options.present_mode.name",
                        "facet.options.present_mode.tooltip",
                        ConfigTarget.FACET,
                        NONE,
                        Arrays.asList(FacetConfig.PresentMode.values()),
                        m -> I18n.format(m.translationKey()),
                        () -> facetOpts.presentation.presentMode,
                        v -> {
                            facetOpts.presentation.presentMode = v;
                            // The vanilla flag stays as the mode's mapping (on only for
                            // VSYNC): other mods and the frame-drive mixin read it, and
                            // the mixin's push agrees with the explicit request, so the
                            // request survives it.
                            boolean vsync = v == FacetConfig.PresentMode.VSYNC;
                            vanillaOpts.getData().enableVsync = vsync;
                            Display.setVSyncEnabled(vsync);
                            EngineSettingsBridge.applyPresentMode(facetOpts);
                        }
                ),
                new CycleOption<>(
                        "facet.options.swapchain_images.name",
                        "facet.options.swapchain_images.tooltip",
                        ConfigTarget.FACET,
                        NONE,
                        List.of(2, 3, 4),
                        v -> Integer.toString(v),
                        () -> facetOpts.presentation.swapchainImages,
                        v -> {
                            facetOpts.presentation.swapchainImages = v;
                            EngineSettingsBridge.applySwapchainImages(facetOpts);
                        }
                ),
                new SliderOption(
                        "options.framerateLimit",
                        "facet.options.fps_limit.tooltip",
                        ConfigTarget.VANILLA,
                        NONE,
                        10, 260, 10,
                        FacetVideoSettingsPages::formatFpsLimit,
                        () -> vanillaOpts.getData().limitFramerate,
                        v -> vanillaOpts.getData().limitFramerate = v
                )
        ));

        List<Integer> guiScales = new ArrayList<>();
        for (int i = 0; i <= Math.max(1, MuiGuiScaleHook.getMaxGuiScale()); i++) {
            guiScales.add(i);
        }
        CleanroomFullscreen fullscreen = CleanroomFullscreen.find();
        OptionGroup window = new OptionGroup("facet.options.groups.window", List.of(
                new ToggleOption(
                        "facet.options.borderless_fullscreen.name",
                        "facet.options.borderless_fullscreen.tooltip",
                        ConfigTarget.CLEANROOM,
                        NONE,
                        fullscreen::get,
                        fullscreen::set
                ).enabledWhen(fullscreen::available),
                new ToggleOption(
                        "options.fullscreen",
                        "facet.options.fullscreen.tooltip",
                        ConfigTarget.VANILLA,
                        NONE,
                        () -> vanillaOpts.getData().fullScreen,
                        v -> {
                            vanillaOpts.getData().fullScreen = v;
                            Minecraft client = Minecraft.getMinecraft();
                            if (client.isFullScreen() != v) {
                                client.toggleFullscreen();
                                vanillaOpts.getData().fullScreen = client.isFullScreen();
                            }
                        }
                ),
                new CycleOption<>(
                        "options.guiScale",
                        "facet.options.gui_scale.tooltip",
                        ConfigTarget.VANILLA,
                        NONE,
                        guiScales,
                        v -> v == 0 ? I18n.format("options.guiScale.auto") : v + "x",
                        () -> vanillaOpts.getData().guiScale,
                        v -> {
                            vanillaOpts.getData().guiScale = v;
                            Minecraft mc = Minecraft.getMinecraft();
                            mc.resize(mc.displayWidth, mc.displayHeight);
                        }
                )
        ));

        OptionGroup indicators = new OptionGroup("facet.options.groups.indicators", List.of(
                new ToggleOption(
                        "options.viewBobbing",
                        "facet.options.view_bobbing.tooltip",
                        ConfigTarget.VANILLA,
                        NONE,
                        () -> vanillaOpts.getData().viewBobbing,
                        v -> vanillaOpts.getData().viewBobbing = v
                ),
                new CycleOption<>(
                        "options.attackIndicator",
                        "facet.options.attack_indicator.tooltip",
                        ConfigTarget.VANILLA,
                        NONE,
                        List.of(0, 1, 2),
                        v -> switch (v) {
                            case 1 -> I18n.format("options.attack.crosshair");
                            case 2 -> I18n.format("options.attack.hotbar");
                            default -> I18n.format("options.off");
                        },
                        () -> vanillaOpts.getData().attackIndicator,
                        v -> vanillaOpts.getData().attackIndicator = v
                )
        ));

        return new OptionPage("display", "facet.options.pages.display",
                List.of(window, presentation, indicators));
    }

    // ---- Terrain ---------------------------------------------------------------------------------

    private static OptionPage terrain(FacetConfig facetOpts, MinecraftOptionsStorage vanillaOpts) {
        int maxThreads = Math.max(2, Runtime.getRuntime().availableProcessors());
        OptionGroup mesh = new OptionGroup("facet.options.groups.mesh_building", List.of(
                new SliderOption(
                        "options.renderDistance",
                        "facet.options.view_distance.tooltip",
                        ConfigTarget.VANILLA,
                        RENDERER_RELOAD,
                        2, 32, 1,
                        v -> I18n.format("options.chunks", v),
                        () -> vanillaOpts.getData().renderDistanceChunks,
                        v -> vanillaOpts.getData().renderDistanceChunks = v
                ),
                new SliderOption(
                        "facet.options.chunk_update_threads.name",
                        "facet.options.chunk_update_threads.tooltip",
                        ConfigTarget.FACET,
                        MESH_THREADS_UPDATE,
                        0, maxThreads, 1,
                        v -> v == 0 ? I18n.format("facet.options.quality.default")
                                : I18n.format("facet.options.chunk_update_threads.value", v),
                        () -> facetOpts.performance.chunkBuilderThreads,
                        v -> {
                            facetOpts.performance.chunkBuilderThreads = v;
                            EngineSettingsBridge.applyTerrain(facetOpts);
                        }
                ),
                new ToggleOption(
                        "facet.options.greedy_meshing.name",
                        "facet.options.greedy_meshing.tooltip",
                        ConfigTarget.FACET,
                        RENDERER_RELOAD,
                        () -> facetOpts.terrain.greedyMeshing,
                        v -> {
                            facetOpts.terrain.greedyMeshing = v;
                            EngineSettingsBridge.applyTerrain(facetOpts);
                        }
                ),
                new CycleOption<>(
                        "facet.options.leaf_culling_mode.name",
                        "facet.options.leaf_culling_mode.tooltip",
                        ConfigTarget.FACET,
                        RENDERER_RELOAD,
                        Arrays.asList(FacetConfig.LeafCullingMode.values()),
                        m -> I18n.format(m.translationKey()),
                        () -> facetOpts.quality.leafCullingMode,
                        v -> {
                            facetOpts.quality.leafCullingMode = v;
                            EngineSettingsBridge.applyTerrain(facetOpts);
                        }
                )
        ));

        OptionGroup rendering = new OptionGroup("facet.options.groups.rendering", List.of(
                new CycleOption<>(
                        "options.graphics",
                        "facet.options.graphics_quality.tooltip",
                        ConfigTarget.VANILLA,
                        RENDERER_RELOAD,
                        List.of(false, true),
                        v -> I18n.format(v ? "facet.options.graphics.fancy" : "facet.options.graphics.fast"),
                        () -> vanillaOpts.getData().fancyGraphics,
                        v -> vanillaOpts.getData().fancyGraphics = v
                ),
                new ToggleOption(
                        "facet.options.animate_only_visible_textures.name",
                        "facet.options.animate_only_visible_textures.tooltip",
                        ConfigTarget.FACET,
                        RENDERER_UPDATE,
                        () -> facetOpts.performance.animateOnlyVisibleTextures,
                        v -> facetOpts.performance.animateOnlyVisibleTextures = v
                ),
                new ToggleOption(
                        "facet.options.hud_cache.name",
                        "facet.options.hud_cache.tooltip",
                        ConfigTarget.FACET,
                        RENDERER_UPDATE,
                        () -> facetOpts.performance.useHudCache,
                        v -> {
                            facetOpts.performance.useHudCache = v;
                            EngineSettingsBridge.applyHudCache(facetOpts);
                        }
                ),
                new SliderOption(
                        "facet.options.hud_cache_refresh.name",
                        "facet.options.hud_cache_refresh.tooltip",
                        ConfigTarget.FACET,
                        RENDERER_UPDATE,
                        10, 60, 1,
                        v -> I18n.format("facet.options.hud_cache_refresh.value", v),
                        () -> facetOpts.performance.hudCacheRefreshHz,
                        v -> {
                            facetOpts.performance.hudCacheRefreshHz = v;
                            EngineSettingsBridge.applyHudCache(facetOpts);
                        }
                )
        ));

        OptionGroup distantLod = new OptionGroup("facet.options.groups.distant_lod", List.of(
                new ToggleOption(
                        "facet.options.lod_enabled.name",
                        "facet.options.lod_enabled.tooltip",
                        ConfigTarget.FACET,
                        NONE,
                        () -> facetOpts.lod.lodEnabled,
                        v -> {
                            facetOpts.lod.lodEnabled = v;
                            EngineSettingsBridge.applyLod(facetOpts);
                        }
                ),
                new CycleOption<>(
                        "facet.options.lod_distance.name",
                        "facet.options.lod_distance.tooltip",
                        ConfigTarget.FACET,
                        NONE,
                        List.of(32, 64, 128),
                        v -> I18n.format("options.chunks", v),
                        () -> facetOpts.lod.lodDistanceChunks,
                        v -> {
                            facetOpts.lod.lodDistanceChunks = v;
                            EngineSettingsBridge.applyLod(facetOpts);
                        }
                ),
                new SliderOption(
                        "facet.options.lod_cache_limit.name",
                        "facet.options.lod_cache_limit.tooltip",
                        ConfigTarget.FACET,
                        NONE,
                        48, 256, 16,
                        v -> v + " MiB",
                        () -> facetOpts.lod.lodCacheLimitMiB,
                        v -> {
                            facetOpts.lod.lodCacheLimitMiB = v;
                            EngineSettingsBridge.applyLod(facetOpts);
                        }
                )
        ));

        return new OptionPage("terrain", "facet.options.pages.terrain", List.of(mesh, rendering, distantLod));
    }

    // ---- Lighting --------------------------------------------------------------------------------

    private static OptionPage lighting(FacetConfig facetOpts, MinecraftOptionsStorage vanillaOpts) {
        OptionGroup lighting = new OptionGroup("facet.options.groups.lighting", List.of(
                new CycleOption<>(
                        "options.ao",
                        "facet.options.smooth_lighting.tooltip",
                        ConfigTarget.VANILLA,
                        RENDERER_RELOAD,
                        List.of(0, 1, 2),
                        v -> switch (v) {
                            case 1 -> I18n.format("options.ao.min");
                            case 2 -> I18n.format("options.ao.max");
                            default -> I18n.format("options.ao.off");
                        },
                        () -> vanillaOpts.getData().ambientOcclusion,
                        v -> vanillaOpts.getData().ambientOcclusion = v
                ),
                new ToggleOption(
                        "facet.options.dynamic_lights.name",
                        "facet.options.dynamic_lights.tooltip",
                        ConfigTarget.FACET,
                        NONE,
                        () -> facetOpts.lighting.enableDynamicLights,
                        v -> facetOpts.lighting.enableDynamicLights = v
                ),
                new ToggleOption(
                        "options.entityShadows",
                        "facet.options.entity_shadows.tooltip",
                        ConfigTarget.VANILLA,
                        NONE,
                        () -> vanillaOpts.getData().entityShadows,
                        v -> vanillaOpts.getData().entityShadows = v
                )
        ));

        return new OptionPage("lighting", "facet.options.pages.lighting", List.of(lighting));
    }

    // ---- Quality ---------------------------------------------------------------------------------

    private static OptionPage quality(FacetConfig facetOpts, MinecraftOptionsStorage vanillaOpts) {
        OptionGroup details = new OptionGroup("facet.options.groups.details", List.of(
                new CycleOption<>(
                        "options.renderClouds",
                        "facet.options.clouds_quality.tooltip",
                        ConfigTarget.VANILLA,
                        NONE,
                        List.of(0, 1, 2),
                        v -> switch (v) {
                            case 1 -> I18n.format("options.clouds.fast");
                            case 2 -> I18n.format("options.clouds.fancy");
                            default -> I18n.format("options.off");
                        },
                        () -> vanillaOpts.getData().clouds,
                        v -> vanillaOpts.getData().clouds = v
                ),
                new CycleOption<>(
                        "soundCategory.weather",
                        "facet.options.weather_quality.tooltip",
                        ConfigTarget.FACET,
                        NONE,
                        Arrays.asList(FacetConfig.GraphicsQuality.values()),
                        q -> I18n.format(q.translationKey()),
                        () -> facetOpts.quality.weatherQuality,
                        v -> facetOpts.quality.weatherQuality = v
                ),
                new CycleOption<>(
                        "facet.options.leaves_quality.name",
                        "facet.options.leaves_quality.tooltip",
                        ConfigTarget.FACET,
                        RENDERER_RELOAD,
                        Arrays.asList(FacetConfig.GraphicsQuality.values()),
                        q -> I18n.format(q.translationKey()),
                        () -> facetOpts.quality.leavesQuality,
                        v -> facetOpts.quality.leavesQuality = v
                ),
                new CycleOption<>(
                        "options.particles",
                        "facet.options.particle_quality.tooltip",
                        ConfigTarget.VANILLA,
                        NONE,
                        List.of(0, 1, 2),
                        v -> switch (v) {
                            case 1 -> I18n.format("options.particles.decreased");
                            case 2 -> I18n.format("options.particles.minimal");
                            default -> I18n.format("options.particles.all");
                        },
                        () -> vanillaOpts.getData().particleSetting,
                        v -> vanillaOpts.getData().particleSetting = v
                ),
                new ToggleOption(
                        "facet.options.vignette.name",
                        "facet.options.vignette.tooltip",
                        ConfigTarget.FACET,
                        NONE,
                        () -> facetOpts.quality.enableVignette,
                        v -> facetOpts.quality.enableVignette = v
                )
        ));

        OptionGroup mipmaps = new OptionGroup("facet.options.groups.mipmaps", List.of(
                new CycleOption<>(
                        "options.mipmapLevels",
                        "facet.options.mipmap_levels.tooltip",
                        ConfigTarget.VANILLA,
                        ASSET_RELOAD,
                        List.of(0, 1, 2, 3, 4),
                        v -> v == 0 ? I18n.format("options.off") : v + "x",
                        () -> vanillaOpts.getData().mipmapLevels,
                        v -> vanillaOpts.getData().mipmapLevels = v
                )
        ));

        OptionGroup zoom = new OptionGroup("facet.options.groups.zoom", List.of(
                new ToggleOption(
                        "facet.options.zoom_enabled.name",
                        "facet.options.zoom_enabled.tooltip",
                        ConfigTarget.FACET,
                        NONE,
                        () -> facetOpts.zoom.enabled,
                        v -> facetOpts.zoom.enabled = v
                ),
                new CycleOption<>(
                        "facet.options.zoom_factor.name",
                        "facet.options.zoom_factor.tooltip",
                        ConfigTarget.FACET,
                        NONE,
                        List.of(2.0f, 4.0f, 6.0f, 8.0f, 12.0f, 16.0f),
                        v -> Math.round(v) + "x",
                        () -> facetOpts.zoom.zoomFactor,
                        v -> facetOpts.zoom.zoomFactor = v
                ),
                new ToggleOption(
                        "facet.options.zoom_smooth.name",
                        "facet.options.zoom_smooth.tooltip",
                        ConfigTarget.FACET,
                        NONE,
                        () -> facetOpts.zoom.smoothZoom,
                        v -> facetOpts.zoom.smoothZoom = v
                ),
                new ToggleOption(
                        "facet.options.zoom_cinematic.name",
                        "facet.options.zoom_cinematic.tooltip",
                        ConfigTarget.FACET,
                        NONE,
                        () -> facetOpts.zoom.cinematicCamera,
                        v -> facetOpts.zoom.cinematicCamera = v
                )
        ));

        CycleOption<String> fontFile = fontFileCycle(facetOpts);
        OptionGroup font = new OptionGroup("facet.options.groups.font", List.of(
                new CycleOption<>(
                        "facet.options.font_supersample.name",
                        "facet.options.font_supersample.tooltip",
                        ConfigTarget.FACET,
                        NONE,
                        Arrays.asList(FacetConfig.FontSupersample.values()),
                        m -> I18n.format(m.translationKey()),
                        () -> facetOpts.font.fontSupersample,
                        v -> {
                            facetOpts.font.fontSupersample = v;
                            EngineSettingsBridge.applyFont(facetOpts);
                        }
                ),
                new CycleOption<>(
                        "facet.options.font_filter.name",
                        "facet.options.font_filter.tooltip",
                        ConfigTarget.FACET,
                        NONE,
                        Arrays.asList(FacetConfig.FontFilter.values()),
                        m -> I18n.format(m.translationKey()),
                        () -> facetOpts.font.fontFilter,
                        v -> {
                            facetOpts.font.fontFilter = v;
                            EngineSettingsBridge.applyFont(facetOpts);
                        }
                ),
                fontFile,
                new ButtonOption(
                        "facet.options.font_file_browse.name",
                        "facet.options.font_file_browse.tooltip",
                        ConfigTarget.FACET,
                        NONE,
                        "facet.options.font_file_browse.caption",
                        () -> openFontFilePicker(fontFile)
                ).enabledWhen(org.soutalab.facet.vulkan.FacetFileDialog::isAvailable)
        ));

        return new OptionPage("quality", "facet.options.pages.quality", List.of(details, mipmaps, zoom, font));
    }

    /** The custom font cycle itself, shared between the font group and the file picker button. */
    private static CycleOption<String> fontFileCycle(FacetConfig facetOpts) {
        return new CycleOption<>(
                "facet.options.font_file.name",
                "facet.options.font_file.tooltip",
                ConfigTarget.FACET,
                NONE,
                fontFileChoices(),
                FacetVideoSettingsPages::fontFileLabel,
                () -> facetOpts.font.fontFile,
                v -> {
                    facetOpts.font.fontFile = v;
                    EngineSettingsBridge.applyFont(facetOpts);
                }
        );
    }

    /**
     * The font file button's action: opens the system file dialog and, when the
     * player picks a file, fills the picked path into the font cycle as its
     * pending value, so the choice previews, undoes and applies exactly like a
     * cycled one (targeted font atlas reload included). When no dialog can be opened - a
     * non-SDL build, a platform without a dialog implementation - nothing
     * happens and the cycle stays the way to choose. The dialog reports from
     * SDL's callback context, so the pending value is only touched back on
     * the client thread.
     */
    private static void openFontFilePicker(CycleOption<String> fontFile) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.gameDir == null) {
            return;
        }
        java.nio.file.Path gameDir = mc.gameDir.toPath();
        org.soutalab.facet.vulkan.FacetFileDialog.openFontFile(
                gameDir.resolve(org.soutalab.facet.impl.font.CustomFont.DIRECTORY_NAME),
                picked -> {
                    Minecraft client = Minecraft.getMinecraft();
                    if (client == null) {
                        return;
                    }
                    client.addScheduledTask(() -> fontFile.setValue(
                            org.soutalab.facet.impl.font.CustomFont.toSettingValue(picked, gameDir)));
                });
    }

    /**
     * The custom font cycle's values: the built-in font (the empty path) followed by
     * one {@code fonts/<name>} entry per font file discovered in the game directory's
     * fonts folder. Discovery is a convenience listing only - a path written into the
     * config file by hand keeps working through the atlas resolver whether or not it
     * appears here, and a folder that cannot be listed simply leaves Default.
     */
    private static List<String> fontFileChoices() {
        List<String> choices = new ArrayList<>();
        choices.add("");
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.gameDir != null) {
            for (java.nio.file.Path file
                    : org.soutalab.facet.impl.font.CustomFont.discover(mc.gameDir.toPath())) {
                choices.add(org.soutalab.facet.impl.font.CustomFont.DIRECTORY_NAME
                        + "/" + file.getFileName());
            }
        }
        return choices;
    }

    /** The custom font cycle's row label: Default for the empty path, the file name otherwise. */
    private static String fontFileLabel(String path) {
        if (path == null || path.isEmpty()) {
            return I18n.format("facet.options.font_file.default");
        }
        java.nio.file.Path fileName = java.nio.file.Path.of(path).getFileName();
        return fileName != null ? fileName.toString() : path;
    }

    // ---- Shader packs ----------------------------------------------------------------------------

    private static OptionPage shaders() {
        return new OptionPage(
                "shaders",
                "facet.options.pages.shaders",
                Collections.emptyList(),
                OptionPage.Kind.SHADER_PACKS
        );
    }

    // ---- Frame pacing ----------------------------------------------------------------------------

    private static OptionPage pacing(FacetConfig facetOpts) {
        ToggleOption idleCap = new ToggleOption(
                "facet.options.idle_frame_cap.name",
                "facet.options.idle_frame_cap.tooltip",
                ConfigTarget.FACET,
                NONE,
                () -> facetOpts.performance.useIdleFrameCap,
                v -> facetOpts.performance.useIdleFrameCap = v
        );

        OptionGroup pacingGroup = new OptionGroup("facet.options.groups.frame_pacing", List.of(
                new ToggleOption(
                        "facet.options.pace_to_refresh.name",
                        "facet.options.pace_to_refresh.tooltip",
                        ConfigTarget.FACET,
                        NONE,
                        () -> facetOpts.performance.paceToRefresh,
                        v -> {
                            facetOpts.performance.paceToRefresh = v;
                            EngineSettingsBridge.applyPacing(facetOpts);
                        }
                ),
                idleCap,
                new SliderOption(
                        "facet.options.unfocused_frame_limit.name",
                        "facet.options.unfocused_frame_limit.tooltip",
                        ConfigTarget.FACET,
                        NONE,
                        10, 260, 10,
                        FacetVideoSettingsPages::formatFpsLimit,
                        () -> facetOpts.performance.unfocusedFrameLimit,
                        v -> facetOpts.performance.unfocusedFrameLimit = v
                ),
                new SliderOption(
                        "facet.options.idle_frame_limit.name",
                        "facet.options.idle_frame_limit.tooltip",
                        ConfigTarget.FACET,
                        NONE,
                        10, 260, 10,
                        FacetVideoSettingsPages::formatFpsLimit,
                        () -> facetOpts.performance.idleFrameLimit,
                        v -> facetOpts.performance.idleFrameLimit = v
                ),
                new SliderOption(
                        "facet.options.idle_delay_seconds.name",
                        "facet.options.idle_delay_seconds.tooltip",
                        ConfigTarget.FACET,
                        NONE,
                        30, 1800, 30,
                        v -> I18n.format("facet.options.idle_delay_seconds.value", v),
                        () -> facetOpts.performance.idleDelaySeconds,
                        v -> facetOpts.performance.idleDelaySeconds = v
                )
        ));
        // The cap's three dials only mean anything while the cap itself is on.
        List<OptionEntry<?>> entries = pacingGroup.getOptions();
        for (int i = 2; i < entries.size(); i++) {
            entries.get(i).enabledWhen(() -> Boolean.TRUE.equals(idleCap.getValue()));
        }

        return new OptionPage("pacing", "facet.options.pages.pacing", List.of(pacingGroup));
    }

    // ---- Advanced --------------------------------------------------------------------------------

    private static OptionPage advanced(FacetConfig facetOpts) {
        OptionGroup memory = new OptionGroup("facet.options.groups.memory_transfer", List.of(
                new CycleOption<>(
                        "facet.options.upload_budget.name",
                        "facet.options.upload_budget.tooltip",
                        ConfigTarget.FACET,
                        RESTART,
                        Arrays.asList(FacetConfig.UploadBudget.values()),
                        b -> I18n.format(b.translationKey()),
                        () -> facetOpts.advanced.uploadBudget,
                        v -> {
                            facetOpts.advanced.uploadBudget = v;
                            EngineSettingsBridge.applyUploadBudget(facetOpts);
                        }
                ),
                new SliderOption(
                        "facet.options.records_ring_slot.name",
                        "facet.options.records_ring_slot.tooltip",
                        ConfigTarget.FACET,
                        RESTART,
                        1, 8, 1,
                        v -> I18n.format("facet.options.records_ring_slot.value", v),
                        () -> facetOpts.advanced.recordsRingSlotMiB,
                        v -> {
                            facetOpts.advanced.recordsRingSlotMiB = v;
                            EngineSettingsBridge.applyRecordsRing(facetOpts);
                        }
                )
        ));

        return new OptionPage("advanced", "facet.options.pages.advanced", List.of(memory));
    }

    // ---- Diagnostics -----------------------------------------------------------------------------

    private static OptionPage diagnostics(FacetConfig facetOpts) {
        OptionGroup overlay = new OptionGroup("facet.options.groups.debug_overlay", List.of(
                new ToggleOption(
                        "facet.options.debug_f3_panel.name",
                        "facet.options.debug_f3_panel.tooltip",
                        ConfigTarget.FACET,
                        NONE,
                        () -> facetOpts.debug.showF3Panel,
                        v -> {
                            facetOpts.debug.showF3Panel = v;
                            EngineSettingsBridge.applyDebug(facetOpts);
                        }
                ),
                new ToggleOption(
                        "facet.options.debug_f3_full_summary.name",
                        "facet.options.debug_f3_full_summary.tooltip",
                        ConfigTarget.FACET,
                        NONE,
                        () -> facetOpts.debug.f3FullSummary,
                        v -> {
                            facetOpts.debug.f3FullSummary = v;
                            EngineSettingsBridge.applyDebug(facetOpts);
                        }
                ),
                new SliderOption(
                        "facet.options.debug_f3_refresh.name",
                        "facet.options.debug_f3_refresh.tooltip",
                        ConfigTarget.FACET,
                        NONE,
                        1, 120, 1,
                        v -> I18n.format("facet.options.debug_f3_refresh.value", v),
                        () -> facetOpts.debug.f3SectionRefreshFrames,
                        v -> {
                            facetOpts.debug.f3SectionRefreshFrames = v;
                            EngineSettingsBridge.applyDebug(facetOpts);
                        }
                )
        ));

        OptionGroup logs = new OptionGroup("facet.options.groups.debug_logs", List.of(
                new ToggleOption(
                        "facet.options.debug_periodic_logs.name",
                        "facet.options.debug_periodic_logs.tooltip",
                        ConfigTarget.FACET,
                        NONE,
                        () -> facetOpts.debug.periodicLogs,
                        v -> {
                            facetOpts.debug.periodicLogs = v;
                            EngineSettingsBridge.applyDebug(facetOpts);
                        }
                ),
                new ToggleOption(
                        "facet.options.debug_diagnostics.name",
                        "facet.options.debug_diagnostics.tooltip",
                        ConfigTarget.FACET,
                        NONE,
                        () -> facetOpts.debug.diagnostics,
                        v -> {
                            facetOpts.debug.diagnostics = v;
                            EngineSettingsBridge.applyDebug(facetOpts);
                        }
                ),
                new SliderOption(
                        "facet.options.debug_log_limit.name",
                        "facet.options.debug_log_limit.tooltip",
                        ConfigTarget.FACET,
                        NONE,
                        0, 256, 1,
                        v -> v == 0 ? I18n.format("options.off") : Integer.toString(v),
                        () -> facetOpts.debug.logLinesPerTag,
                        v -> {
                            facetOpts.debug.logLinesPerTag = v;
                            EngineSettingsBridge.applyDebug(facetOpts);
                        }
                )
        ));

        OptionGroup instruments = new OptionGroup("facet.options.groups.debug_instruments", List.of(
                new ToggleOption(
                        "facet.options.debug_pass_split.name",
                        "facet.options.debug_pass_split.tooltip",
                        ConfigTarget.FACET,
                        NONE,
                        () -> facetOpts.debug.passSplit,
                        v -> {
                            facetOpts.debug.passSplit = v;
                            EngineSettingsBridge.applyDebug(facetOpts);
                        }
                ),
                new ToggleOption(
                        "facet.options.debug_tick_percentiles.name",
                        "facet.options.debug_tick_percentiles.tooltip",
                        ConfigTarget.FACET,
                        NONE,
                        () -> facetOpts.debug.tickPercentiles,
                        v -> {
                            facetOpts.debug.tickPercentiles = v;
                            EngineSettingsBridge.applyDebug(facetOpts);
                        }
                )
        ));

        OptionGroup validation = new OptionGroup("facet.options.groups.debug_validation", List.of(
                new ToggleOption(
                        "facet.options.debug_validation_layers.name",
                        "facet.options.debug_validation_layers.tooltip",
                        ConfigTarget.FACET,
                        RESTART,
                        () -> facetOpts.debug.validationLayers,
                        v -> {
                            facetOpts.debug.validationLayers = v;
                            EngineSettingsBridge.applyDebug(facetOpts);
                        }
                )
        ));

        return new OptionPage("diagnostics", "facet.options.pages.diagnostics",
                List.of(overlay, logs, instruments, validation));
    }

    private static String formatBrightness(int v) {
        if (v == 0) {
            return I18n.format("options.gamma.min");
        } else if (v == 100) {
            return I18n.format("options.gamma.max");
        } else {
            return v + "%";
        }
    }

    private static String formatFpsLimit(int v) {
        return v >= 260 ? I18n.format("options.framerateLimit.max") : v + " FPS";
    }
}

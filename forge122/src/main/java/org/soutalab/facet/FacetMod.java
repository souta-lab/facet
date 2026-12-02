package org.soutalab.facet;

import net.minecraft.launchwrapper.Launch;
import net.minecraftforge.client.ClientCommandHandler;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.Mod.EventHandler;
import net.minecraftforge.fml.common.event.FMLConstructionEvent;
import net.minecraftforge.fml.common.event.FMLInitializationEvent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.soutalab.facet.core.FacetCompetitors;
import org.soutalab.facet.forge.FacetCommand;
import org.soutalab.facet.forge.ui.FacetConfig;
import org.soutalab.facet.forge.ui.FacetF3Overlay;

@Mod(modid = FacetMod.MODID, useMetadata = true, clientSideOnly = true, acceptableRemoteVersions = "*")
public class FacetMod {
    public static final String MODID = "facet";
    private static final Logger LOGGER = LogManager.getLogger("Facet");
    public static String VERSION;
    private static final FacetConfig CONFIG = loadConfig();

    // The config's engine-facing values are pushed into their engine seats as soon as the
    // config exists - before any backend, swapchain, or terrain driver is created - so the
    // first frame already runs on the player's saved settings. A failure here must never
    // break mod construction: the seats keep their own defaults until a later push.
    private static final boolean ENGINE_SETTINGS_PUSHED = pushEngineSettings();

    private static boolean pushEngineSettings() {
        try {
            org.soutalab.facet.forge.ui.EngineSettingsBridge.applyAll(CONFIG);
            return true;
        } catch (Throwable failure) {
            LOGGER.error("Failed to push engine settings from the configuration", failure);
            return false;
        }
    }

    @EventHandler
    public void onConstruct(FMLConstructionEvent event) {
        // The startup refusal's second seat: if another jar won the FacetLoadingPlugin class name, the
        // loader skipped Facet's coremod silently and the first seat (the plugin's injectData) never ran.
        // Construction is reached regardless of the coremod, so the shadowing detection runs first - its
        // refusal lists the known competitors and the shadowing together - and the shared check follows for
        // the case the coremod ran but a competitor is only visible now. The seat is defense-in-depth since
        // the plugin's S6-8 rename: the name it watches was CeleritasLoadingPlugin, which collided with a
        // marker class in Actinium's jar; the renamed name is Facet's alone, so that collision can no
        // longer occur and the detection remains against any future claimant of the name.
        ClassLoader loader = FacetMod.class.getClassLoader();
        FacetCompetitors.checkPluginShadowing(loader);
        FacetCompetitors.check(loader);
        VERSION = Loader.instance().getIndexedModList().get(MODID).getVersion();
        MinecraftForge.EVENT_BUS.register(new FacetF3Overlay());
        org.soutalab.facet.forge.light.SkylightSupplyProbe.registerIfArmed();
    }

    @EventHandler
    public void onInit(FMLInitializationEvent event) {
        ClientCommandHandler.instance.registerCommand(new FacetCommand());
        org.soutalab.facet.forge.zoom.FacetZoom.registerKeyBinding();
        MinecraftForge.EVENT_BUS.register(new org.soutalab.facet.forge.zoom.FacetZoom.ScrollListener());
        LOGGER.info("Facet terrain backend: {}. Optional Vulkan device check: /facet vulkan",
                org.soutalab.facet.forge.TerrainBackendStatus.describe());
        if ((Boolean) Launch.blackboard.get("fml.deobfuscatedEnvironment")) {
        }
        if (Loader.isModLoaded("alfheim")) {
            // Unsupported with Facet (2026-10-26): Alfheim's client light pass re-marks the same sections for rebuild
            // every tick (Enigmatica 2 Expert: ~80,000 marks a second over ~440 sections, with LittleTiles' light
            // listener feeding it back), so distant terrain never settles. Pulsar Lighting Engine is the supported
            // Cleanroom lighting engine.
            LOGGER.warn("Alfheim is installed. Facet does not support Alfheim; replace it with Pulsar Lighting Engine"
                    + " (https://modrinth.com/mod/pulsar-lighting-engine). Distant terrain may stay unbuilt or dark.");
        }
    }

    public static Logger logger() {
        return LOGGER;
    }

    private static FacetConfig loadConfig() {
        try {
            return FacetConfig.load();
        } catch (Exception e) {
            LOGGER.error("Failed to load configuration file", e);
            LOGGER.error("Using default configuration file in read-only mode");
            FacetConfig config = new FacetConfig();
            config.setReadOnly();
            return config;
        }
    }

    public static FacetConfig options() {
        if (CONFIG == null) {
            throw new IllegalStateException("Config not yet available");
        } else {
            return CONFIG;
        }
    }
}

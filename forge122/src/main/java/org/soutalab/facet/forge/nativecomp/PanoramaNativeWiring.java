package org.soutalab.facet.forge.nativecomp;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.resources.IReloadableResourceManager;
import net.minecraft.util.ResourceLocation;
import org.soutalab.facet.core.nativecomp.NativePanoramaPlan;
import org.soutalab.facet.core.nativecomp.PanoramaCallSite;
import org.soutalab.facet.core.nativecomp.PanoramaNativeGate;
import org.soutalab.facet.core.nativecomp.PanoramaNativeGate.FrameFacts;
import org.soutalab.facet.core.nativecomp.PanoramaNativeGate.Result;
import org.soutalab.facet.vulkan.PanoramaSinkRegistry;
import org.soutalab.facet.vulkan.PanoramaVulkanSink;
import org.soutalab.facet.vulkan.VulkanContext;
import org.soutalab.facet.vulkan.nativecomp.NativePanoramaRecorder;
import org.soutalab.facet.vulkan.nativecomp.PanoramaCommandSink;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Live call-site wiring for the native panorama (#1609 step 2).
 *
 * <p>Called at the head of the exact vanilla main menu's {@code drawScreen}
 * (see {@code GuiMainMenuPanoramaMixin}). Each frame it collects the gate's
 * facts from the live game through {@link PanoramaCallSite}:
 *
 * <ul>
 *   <li>exact-screen identity — a {@code ==} class comparison against
 *       {@code GuiMainMenu.class}; subclasses and replacements (CustomMainMenu,
 *       FancyMenu, modpack menus) decline and keep capture, unchanged;</li>
 *   <li>foreign-patch — conservative: a known custom-menu class loaded, or the
 *       vanilla panorama entry method not resolvable on the vanilla class,
 *       counts as foreign;</li>
 *   <li>resources — the six faces are probed through the normal resource
 *       manager, so resource packs keep working; a resource reload bumps the
 *       generation (registered as a reload listener), which invalidates the
 *       gate exactly as it invalidates texture mirrors;</li>
 *   <li>frame-reader guarantee — true only while a production
 *       {@link PanoramaCommandSink} is bound. No sink is bound yet, so today
 *       every frame declines and the menu renders through capture exactly as
 *       before: this wiring changes no rendered frame until the device sink
 *       and the {@code renderSkybox} takeover seat land together.</li>
 * </ul>
 *
 * <p>On {@code RENDER} (reachable only with a sink bound) the canonical plan
 * is executed through {@link NativePanoramaRecorder}; on any decline or skip
 * the method simply returns and vanilla's capture path proceeds untouched.
 * All probing is failure-conservative: any exception declines the frame.
 */
public final class PanoramaNativeWiring {

    private static final Logger LOGGER = LogManager.getLogger("FacetPanorama");
    private static volatile String lastLoggedGateState;
    private static volatile String lastLoggedFailure;

    private static final PanoramaNativeGate GATE = new PanoramaNativeGate();
    private static final AtomicLong RESOURCE_GENERATION = new AtomicLong(1L);
    private static volatile PanoramaCommandSink boundSink;
    private static volatile PanoramaNativeGate.Decision lastDecision;
    private static volatile long decodedGeneration = Long.MIN_VALUE;
    private static volatile int[][] decodedFaces;
    private static volatile boolean reloadListenerRegistered;
    private static volatile Boolean foreignMenuLoadedCache;
    private static volatile Boolean panoramaEntryResolvedCache;
    private static volatile Field panoramaTimerField;

    private PanoramaNativeWiring() {
    }

    /** Binds the production Vulkan sink. Until this is called, the gate always declines. */
    public static void bindSink(PanoramaCommandSink sink) {
        boundSink = sink;
    }

    /**
     * Constructs and binds the production LWJGL Vulkan sink (#1609 step 3)
     * against a live backend context. Face pixels are decoded through the
     * normal resource manager (resource packs keep working) and cached per
     * resource generation; the sink re-uploads when the generation moves.
     */
    public static void bindProductionSink(VulkanContext context) {
        if (context == null || boundSink != null) {
            return;
        }
        PanoramaVulkanSink sink = new PanoramaVulkanSink(context, new PanoramaVulkanSink.FacePixels() {
            @Override
            public int[] faceArgb(int face) {
                int[][] all = decodedFaces();
                return all == null ? null : all[face];
            }

            @Override
            public long generation() {
                return RESOURCE_GENERATION.get();
            }
        });
        bindSink(sink);
    }

    /**
     * Takeover seat (#1609 step 3): true only when the gate's most recent
     * evaluation for this menu decided RENDER with a sink bound — the one
     * case where the capture panorama draw ({@code renderSkybox}) is
     * suppressed because the native plan takes the frame over.
     */
    public static boolean shouldSuppressPanoramaCapture() {
        return PanoramaCallSite.shouldSuppressCapturePanorama(lastDecision, boundSink != null);
    }

    /** Decodes (and caches per generation) the six faces through the resource manager. */
    private static int[][] decodedFaces() {
        long generation = RESOURCE_GENERATION.get();
        int[][] cached = decodedFaces;
        if (cached != null && decodedGeneration == generation) {
            return cached;
        }
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null) {
                return null;
            }
            int[][] decoded = new int[PanoramaNativeGate.FACE_COUNT][];
            for (int face = 0; face < PanoramaNativeGate.FACE_COUNT; face++) {
                try (InputStream in = mc.getResourceManager()
                        .getResource(new ResourceLocation(PanoramaNativeGate.FACE_RESOURCES[face]))
                        .getInputStream()) {
                    java.awt.image.BufferedImage image = javax.imageio.ImageIO.read(in);
                    if (image == null) {
                        return null;
                    }
                    int size = NativePanoramaPlan.FACE_SIZE;
                    int[] pixels = new int[size * size];
                    for (int y = 0; y < size; y++) {
                        for (int x = 0; x < size; x++) {
                            int sx = Math.min(x * image.getWidth() / size, image.getWidth() - 1);
                            int sy = Math.min(y * image.getHeight() / size, image.getHeight() - 1);
                            pixels[y * size + x] = image.getRGB(sx, sy);
                        }
                    }
                    decoded[face] = pixels;
                }
            }
            decodedFaces = decoded;
            decodedGeneration = generation;
            return decoded;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Evaluates one main-menu frame; executes the plan only on RENDER with a sink bound. */
    public static Result onMainMenuDraw(GuiScreen screen) {
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null) {
                return null;
            }
            ensureReloadListener(mc);
            if (boundSink == null) {
                bindProductionSink(PanoramaSinkRegistry.liveContext());
            }
            PanoramaCommandSink sink = boundSink;
            FrameFacts facts = PanoramaCallSite.facts(
                    screen,
                    GuiMainMenu.class,
                    panoramaEntryResolved(),
                    foreignMenuLoaded(),
                    PanoramaNativeGate.nativeEnabledFromProperty(),
                    facesLoaded(mc),
                    RESOURCE_GENERATION.get(),
                    sink != null && sink.frameReaderGuaranteed(),
                    panoramaTimer(screen));
            Result result = GATE.evaluate(facts);
            lastDecision = result.decision();
            String gateState = result.decision() + "/" + result.reason() + "/sink=" + (sink != null);
            if (!gateState.equals(lastLoggedGateState)) {
                lastLoggedGateState = gateState;
                LOGGER.info("FACET_PANORAMA_GATE decision={} reason={} sinkBound={}",
                        result.decision(), result.reason(), sink != null);
            }
            if (result.decision() == PanoramaNativeGate.Decision.RENDER && sink != null) {
                new NativePanoramaRecorder().execute(NativePanoramaPlan.canonical(), sink);
                // Step 3 presentation wiring: the sink's composite strands in
                // its own image unless it is drawn into the frame's presented
                // target. Open the frame recording explicitly (GuiMainMenu
                // overrides drawScreen, so the screen bracket's opener cannot
                // be relied on here), then let the funnel record the in-frame
                // composite at this same frame point — before renderSkybox
                // (suppressed on RENDER) and before logo/buttons draw over it.
                if (sink instanceof PanoramaVulkanSink) {
                    org.soutalab.facet.vulkan.FrameCoordinator.ensureFrameRecordingAny();
                    org.soutalab.facet.vulkan.FrameCoordinator.compositePanoramaNativeAny(
                            (PanoramaVulkanSink) sink);
                }
            }
            return result;
        } catch (Throwable t) {
            // Failure-conservative: any probing or recording failure leaves the
            // frame to the capture path, which is always the fallback (#1609).
            String failure = t.getClass().getName();
            if (!failure.equals(lastLoggedFailure)) {
                lastLoggedFailure = failure;
                LOGGER.warn("FACET_PANORAMA_GATE wiring failure, frame stays on capture: {}", t.toString());
            }
            return null;
        }
    }

    private static void ensureReloadListener(Minecraft mc) {
        if (reloadListenerRegistered) {
            return;
        }
        synchronized (PanoramaNativeWiring.class) {
            if (reloadListenerRegistered) {
                return;
            }
            if (mc.getResourceManager() instanceof IReloadableResourceManager) {
                ((IReloadableResourceManager) mc.getResourceManager())
                        .registerReloadListener(manager -> RESOURCE_GENERATION.incrementAndGet());
            }
            reloadListenerRegistered = true;
        }
    }

    /** Counts the six vanilla faces visible through the normal resource system. */
    private static int facesLoaded(Minecraft mc) {
        int loaded = 0;
        for (String path : PanoramaNativeGate.FACE_RESOURCES) {
            try (InputStream in = mc.getResourceManager()
                    .getResource(new ResourceLocation(path)).getInputStream()) {
                if (in != null) {
                    loaded++;
                }
            } catch (Throwable t) {
                break;
            }
        }
        return loaded;
    }

    /** True when a known custom-menu implementation class is loaded. Cached: class loading is one-way. */
    private static boolean foreignMenuLoaded() {
        Boolean cached = foreignMenuLoadedCache;
        if (cached != null) {
            return cached;
        }
        boolean found = false;
        for (String name : PanoramaCallSite.KNOWN_CUSTOM_MENU_CLASSES) {
            try {
                Class.forName(name, false, PanoramaNativeWiring.class.getClassLoader());
                found = true;
                break;
            } catch (Throwable ignored) {
                // Not loaded: keep probing the remaining known classes.
            }
        }
        foreignMenuLoadedCache = found;
        return found;
    }

    /**
     * True when the vanilla panorama entry ({@code renderSkybox}) resolves on
     * the exact vanilla class under either its MCP or SRG name. The SRG name
     * is {@code func_73971_c}: the {@code func_73971_a} spelling probed before
     * never resolves in the SRG runtime, so every frame declined as
     * FOREIGN_PATCH and the native path stayed unreachable (q-1650 leg). An unresolvable
     * entry means the class shape was transformed or replaced: foreign.
     */
    private static boolean panoramaEntryResolved() {
        Boolean cached = panoramaEntryResolvedCache;
        if (cached != null) {
            return cached;
        }
        boolean resolved = false;
        for (String name : new String[]{"renderSkybox", "func_73971_c"}) {
            try {
                Method m = GuiMainMenu.class.getDeclaredMethod(name, int.class, int.class, float.class);
                resolved = m.getDeclaringClass() == GuiMainMenu.class;
                if (resolved) {
                    break;
                }
            } catch (Throwable ignored) {
                // Try the next name spelling.
            }
        }
        panoramaEntryResolvedCache = resolved;
        return resolved;
    }

    /**
     * Reads {@code panoramaTimer} reflectively (MCP or SRG field name). If the
     * field cannot be read, a monotonically increasing counter is returned
     * instead: an unreadable timer never reports the same value twice in a
     * row, so the gate simply never takes the skip path — it re-renders,
     * which is the safe direction.
     */
    private static int panoramaTimer(GuiScreen screen) {
        try {
            Field field = panoramaTimerField;
            if (field == null) {
                for (String name : new String[]{"panoramaTimer", "field_73976_d"}) {
                    try {
                        field = GuiMainMenu.class.getDeclaredField(name);
                        field.setAccessible(true);
                        break;
                    } catch (Throwable ignored) {
                        // Try the next name spelling.
                    }
                }
                if (field == null) {
                    return FALLBACK_TIMER.incrementAndGet();
                }
                panoramaTimerField = field;
            }
            return Float.floatToRawIntBits(field.getFloat(screen));
        } catch (Throwable t) {
            return FALLBACK_TIMER.incrementAndGet();
        }
    }

    private static final java.util.concurrent.atomic.AtomicInteger FALLBACK_TIMER =
            new java.util.concurrent.atomic.AtomicInteger();
}

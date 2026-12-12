package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.VK_PHYSICAL_DEVICE_TYPE_CPU;
import static org.lwjgl.vulkan.VK10.VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU;
import static org.lwjgl.vulkan.VK10.VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU;
import static org.lwjgl.vulkan.VK10.VK_PHYSICAL_DEVICE_TYPE_OTHER;
import static org.lwjgl.vulkan.VK10.VK_PHYSICAL_DEVICE_TYPE_VIRTUAL_GPU;

/**
 * The K3 retreat contracts (governing plan section 5.4, Gate G2-31): the trigger
 * fired at the first remeasure on UHD 630 (the S1_cull_lightgrid + S3_hiz
 * non-overlapping steady sum of about 1.11 ms against the 0.60 ms line), so on
 * integrated GPUs the Lane 1 GPU cull dispatch and the Hi-Z build default off and
 * the CPU visible-set path carries the frame. The retreat is a default, not a
 * removal: the explicit properties keep winning in both directions, every other
 * device type defaults on in both pack states (the pack axis added by
 * GPUCULL-STATIC-2026-12-05 first made vanilla off, and ruling B of
 * 2026-12-06 returned the vanilla leaf to on), the CPU fallback the dispatch
 * disarms to stays wired, and both K3 readout spans (S1_cull_lightgrid /
 * S3_hiz) keep their seats so the post-retreat remeasure can still read them.
 * The frontend seats are device-bound, so the wiring is pinned by source
 * contracts in the shape TimestampSlotDisciplineContractTest established; the
 * resolution rule itself is a pure function and is exercised directly.
 * Structural seat (per AGENTS.md): the constructor/transition wiring pins stay
 * source-shape assertions because those seats are device-bound.
 */
class K3RetreatContractTest {

    private static final String FRONTEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java";
    private static final String CONTEXT =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java";
    private static final String ADAPTER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java";
    private static final String COORDINATOR =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative));
    }

    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }

    /** The method body window starting at the given signature text. */
    private static String window(String text, String signature, int length) {
        int at = text.indexOf(signature);
        assertTrue(at >= 0, "signature not found: " + signature);
        return text.substring(at, Math.min(text.length(), at + length));
    }

    /** Every device class the resolution distinguishes, including unreported. */
    private static final int[] DEVICE_TYPES = {
            VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU,
            VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU,
            VK_PHYSICAL_DEVICE_TYPE_VIRTUAL_GPU,
            VK_PHYSICAL_DEVICE_TYPE_CPU,
            VK_PHYSICAL_DEVICE_TYPE_OTHER,
            -1,
    };

    /**
     * The full resolution matrix (device type x pack active x explicit),
     * restated independently of the implementation: an explicit property
     * wins in both directions; without one, an integrated GPU is off (the
     * K3 retreat) regardless of the pack axis; every other device class is
     * on in both pack states (ruling B, 2026-12-06: the vanilla leaf
     * returned to on after the static acceptance leg measured off at
     * +52%, and the pack leaf keeps its on).
     */
    @Test
    void resolutionMatrixIsFullyPinned() {
        String[] explicits = {null, "true", "false"};
        for (int deviceType : DEVICE_TYPES) {
            for (boolean packActive : new boolean[]{false, true}) {
                for (String explicit : explicits) {
                    boolean expected = explicit != null
                            ? Boolean.parseBoolean(explicit)
                            : deviceType != VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU;
                    boolean actual = Lane1TerrainFrontend.facet$gpuFeatureDefault(explicit, deviceType, packActive);
                    if (expected) {
                        assertTrue(actual, "deviceType=" + deviceType + " packActive=" + packActive
                                + " explicit=" + explicit);
                    } else {
                        assertFalse(actual, "deviceType=" + deviceType + " packActive=" + packActive
                                + " explicit=" + explicit);
                    }
                }
            }
        }
    }

    @Test
    void gpuFeaturesDefaultOffOnlyOnIntegratedGpus() {
        assertFalse(Lane1TerrainFrontend.facet$gpuFeatureDefault(null, VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU, true),
                "the K3 retreat: an integrated GPU defaults the GPU cull / Hi-Z off even with a pack active");
        assertFalse(Lane1TerrainFrontend.facet$gpuFeatureDefault(null, VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU, false));
        assertTrue(Lane1TerrainFrontend.facet$gpuFeatureDefault(null, VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU, true));
        assertTrue(Lane1TerrainFrontend.facet$gpuFeatureDefault(null, VK_PHYSICAL_DEVICE_TYPE_VIRTUAL_GPU, true));
        assertTrue(Lane1TerrainFrontend.facet$gpuFeatureDefault(null, VK_PHYSICAL_DEVICE_TYPE_CPU, true),
                "only the integrated class retreats; a CPU-type device is not the measured seat");
        assertTrue(Lane1TerrainFrontend.facet$gpuFeatureDefault(null, VK_PHYSICAL_DEVICE_TYPE_OTHER, true));
        assertTrue(Lane1TerrainFrontend.facet$gpuFeatureDefault(null, -1, true),
                "an unreported device type follows the pack axis like every non-integrated class");
    }

    @Test
    void vanillaAndPackBothDefaultOnOutsideIntegrated() {
        // Ruling B (2026-12-06, #31310), applying GPUCULL-STATIC section 4's
        // pre-registered fallback: the static vanilla acceptance leg measured
        // off at 2317 us against on at 1101 us, so the vanilla leaf returned
        // to on; the pack leaf keeps its on.
        for (int deviceType : DEVICE_TYPES) {
            if (deviceType == VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU) {
                continue;
            }
            assertTrue(Lane1TerrainFrontend.facet$gpuFeatureDefault(null, deviceType, false),
                    "vanilla defaults on on deviceType=" + deviceType);
            assertTrue(Lane1TerrainFrontend.facet$gpuFeatureDefault(null, deviceType, true),
                    "an active pack defaults on on deviceType=" + deviceType);
        }
    }

    @Test
    void explicitPropertyWinsInBothDirections() {
        assertTrue(Lane1TerrainFrontend.facet$gpuFeatureDefault("true", VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU, false),
                "an explicit on re-arms the GPU path on an integrated GPU (measurement legs rely on it)");
        assertFalse(Lane1TerrainFrontend.facet$gpuFeatureDefault("false", VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU, true),
                "an explicit off still disables the GPU path on a discrete GPU even with a pack active");
        assertFalse(Lane1TerrainFrontend.facet$gpuFeatureDefault("false", VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU, true));
        assertTrue(Lane1TerrainFrontend.facet$gpuFeatureDefault("true", VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU, false),
                "an explicit on re-arms the GPU path for a vanilla frame on a discrete GPU");
    }

    @Test
    void constructorResolvesBothSwitchesThroughTheDeviceRule() throws IOException {
        String frontend = read(FRONTEND);
        assertTrue(frontend.contains(
                        "facet$gpuFeatureDefault(System.getProperty(\"facet.lane1.gpuCull\"),"),
                "gpuCull resolves through the K3 device rule, not an unconditional default");
        assertTrue(frontend.contains(
                        "facet$gpuFeatureDefault(System.getProperty(\"facet.lane1.hiZ\"),"),
                "hiZ resolves through the K3 device rule now that Everything Culling consumes it");
        assertTrue(frontend.contains("context.deviceType()"),
                "the resolution reads the selected device's type from the context");
        assertTrue(frontend.contains("ShaderPackRuntime.builtInPackActive()"),
                "the resolution reads the pack-active axis from the published pack state");
        assertTrue(frontend.contains("context.deviceType(), packActive);"),
                "both switches resolve with the same pack-active snapshot, so the Hi-Z default tracks gpuCull");
        assertFalse(frontend.contains("System.getProperty(\"facet.lane1.gpuCull\", \"true\")"),
                "the pre-retreat unconditional-on static default is gone");
        assertFalse(frontend.contains("System.getProperty(\"facet.lane1.hiZ\", \"true\")"),
                "the pre-retreat unconditional-on static default is gone");
        assertTrue(read(CONTEXT).contains("public int deviceType()"),
                "the context exposes the matched device type the resolution reads");
    }

    @Test
    void retreatKeepsTheCpuFallbackAndBothReadoutSeats() throws IOException {
        String frontend = read(FRONTEND);
        // The window grew past 400 when A-9 (q-facet-v040-0153) put its indirect-count
        // guard comment and condition ahead of the disarm call; the seat itself is
        // unchanged (the guard still disarms to the CPU visible-set path first).
        String cull = window(frontend, "public synchronized void recordCullDispatch", 1000);
        assertTrue(cull.contains("drawStage.disarmIndirect();"),
                "with the cull off, the dispatch seat still disarms to the CPU visible-set path");
        String hiZ = window(frontend, "public synchronized LongConsumer recordHiZBuild", 400);
        assertTrue(hiZ.contains("if (!this.hiZ"),
                "the Hi-Z build still early-returns on its switch, so the S3 span reads zero instead of vanishing");
        assertTrue(frontend.contains("recordTerrainPassIndirect") && frontend.contains("recordTerrainPass"),
                "both draw seats (GPU indirect and CPU visible-set) stay wired");
        assertTrue(read(ADAPTER).contains("\"S1_cull_lightgrid\""),
                "the S1 readout seat survives the retreat (the post-retreat remeasure reads it)");
        assertTrue(read(COORDINATOR).contains("\"S3_hiz\""),
                "the S3 readout seat survives the retreat (the post-retreat remeasure reads it)");
    }

    // ------------------------------------------------------------------
    // B-2 (bug-scout2-2026-12-06): the pack axis is session-mutable, so the
    // unspecified switches must follow pack transitions after construction.
    // ------------------------------------------------------------------

    /**
     * The required case, exercised through the same resolution helper the
     * constructor and the transition seat both use: construct under vanilla,
     * flip the pack on, flip it back off - the pair is re-resolved at every
     * step through the one rule. Under ruling B both leaves resolve on
     * outside integrated, so the re-resolved pair stays on across the
     * transitions; the seat's job is that the re-resolution happens (and
     * would carry a future divergent leaf), pinned by
     * {@link #frontendReResolvesOnPackTransitions()}.
     */
    @Test
    void constructedDefaultsFollowPackTransitions() {
        for (int deviceType : DEVICE_TYPES) {
            if (deviceType == VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU) {
                continue;
            }
            boolean[] constructed = Lane1TerrainFrontend.facet$resolvePackDefaults(null, null, deviceType, false);
            assertTrue(constructed[0], "vanilla construction defaults gpuCull on on deviceType=" + deviceType);
            assertTrue(constructed[1], "vanilla construction defaults hiZ on on deviceType=" + deviceType);
            boolean[] packOn = Lane1TerrainFrontend.facet$resolvePackDefaults(null, null, deviceType, true);
            assertTrue(packOn[0], "gpuCull default stays on at the pack activation on deviceType=" + deviceType);
            assertTrue(packOn[1], "hiZ default stays on at the pack activation on deviceType=" + deviceType);
            boolean[] packOff = Lane1TerrainFrontend.facet$resolvePackDefaults(null, null, deviceType, false);
            assertTrue(packOff[0], "gpuCull default stays on at the pack deactivation on deviceType=" + deviceType);
            assertTrue(packOff[1], "hiZ default stays on at the pack deactivation on deviceType=" + deviceType);
        }
    }

    @Test
    void transitionsNeverMoveExplicitOrIntegratedSwitches() {
        for (boolean packActive : new boolean[]{false, true}) {
            boolean[] explicit = Lane1TerrainFrontend.facet$resolvePackDefaults("true", "false",
                    VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU, packActive);
            assertTrue(explicit[0], "an explicit gpuCull on survives every transition");
            assertFalse(explicit[1], "an explicit hiZ off survives every transition");
            boolean[] integrated = Lane1TerrainFrontend.facet$resolvePackDefaults(null, null,
                    VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU, packActive);
            assertFalse(integrated[0], "the K3 retreat holds at re-resolution, packActive=" + packActive);
            assertFalse(integrated[1], "the K3 retreat holds at re-resolution, packActive=" + packActive);
        }
    }

    @Test
    void frontendReResolvesOnPackTransitions() throws IOException {
        String frontend = read(FRONTEND);
        assertTrue(frontend.contains("private volatile boolean gpuCull;")
                        && frontend.contains("private volatile boolean hiZ;"),
                "the switches are re-writable after construction, not final");
        assertFalse(frontend.contains("private final boolean gpuCull;")
                        || frontend.contains("private final boolean hiZ;"),
                "the construction-time bake-in B-2 reported is gone");
        String apply = window(frontend, "synchronized boolean facet$applyPackActive(boolean packActive)", 2400);
        assertTrue(apply.contains("facet$resolvePackDefaults(gpuCullExplicit, hiZExplicit,"),
                "a transition re-resolves through the construction rule with the captured explicits");
        assertTrue(apply.contains("this.computeQueue = resolved[0] && supportsCompute(context);"),
                "the compute queue seat is recomputed with the switch, not left at the construction answer");
        assertTrue(apply.contains("ensureCullStaging();"),
                "an off-to-on transition lazily creates the staging the constructor skipped while off");
        assertTrue(apply.contains("this.hiZValid = false;"),
                "a transition drops the Hi-Z validity built under the old switch pair");
        assertTrue(frontend.contains("public synchronized boolean facet$refreshPackDefaults()"),
                "the live pack state has a re-resolution seat");
        String vanilla = window(frontend, "private void prepareFrame(float[] viewProj16, CameraPose origin", 700);
        assertTrue(vanilla.contains("facet$refreshPackDefaults();"),
                "the vanilla frame entry re-resolves, so a mid-session pack flip is followed within a frame");
        // C-10 (q-facet-v040-0606): the public supply seat is a timing wrapper;
        // the re-resolution lives in the synchronized body it delegates to.
        String pack = window(frontend, "private synchronized void supplyFrameDescriptorsBody(int seatSlot", 400);
        assertTrue(pack.contains("facet$refreshPackDefaults();"),
                "the pack frame entry re-resolves too (its frames never reach prepareFrame)");
    }

    // ---- Execution strengthening (#451): explicit-value grammar and the two-stage gate.

    @Test
    void explicitGrammarAcceptsNumericAndCasedForms() {
        for (String on : new String[]{"1", "true", "TRUE", " True "}) {
            assertTrue(Lane1TerrainFrontend.facet$gpuFeatureDefault(
                    on, VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU, false), "explicit=" + on);
        }
        for (String off : new String[]{"0", "false", "FALSE", " False "}) {
            assertFalse(Lane1TerrainFrontend.facet$gpuFeatureDefault(
                    off, VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU, true), "explicit=" + off);
        }
    }

    @Test
    void anUnrecognisedExplicitValueResolvesOffNotToTheDeviceDefault() {
        // The explicit seat parses with a false default: a typo'd property disables
        // the feature even where the device default would be on.
        for (String junk : new String[]{"", "yes", "on", "2", "tru"}) {
            assertFalse(Lane1TerrainFrontend.facet$gpuFeatureDefault(
                    junk, VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU, true), "explicit=" + junk);
        }
    }

    @Test
    void thePairResolvesEachSwitchIndependently() {
        boolean[] pair = Lane1TerrainFrontend.facet$resolvePackDefaults(
                "1", null, VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU, true);
        assertTrue(pair[0], "explicit gpuCull on");
        assertFalse(pair[1], "unspecified hiZ still retreats on integrated");
        boolean[] flipped = Lane1TerrainFrontend.facet$resolvePackDefaults(
                null, "0", VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU, false);
        assertTrue(flipped[0], "unspecified gpuCull defaults on on discrete");
        assertFalse(flipped[1], "explicit hiZ off");
    }

    @Test
    void resolvedPairsAreFreshArrays() {
        boolean[] first = Lane1TerrainFrontend.facet$resolvePackDefaults(
                null, null, VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU, false);
        first[0] = false;
        boolean[] second = Lane1TerrainFrontend.facet$resolvePackDefaults(
                null, null, VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU, false);
        assertTrue(second[0], "mutating a returned pair does not leak into the next resolution");
    }

    @Test
    void twoStageCullArmsOnlyWithEveryProbeAndANonIntegratedDevice() {
        for (int deviceType : DEVICE_TYPES) {
            boolean integrated = deviceType == VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU;
            assertTrue(Lane1TerrainFrontend.facet$twoStageCullArmed(true, true, true, deviceType)
                    == !integrated, "all probes on, deviceType=" + deviceType);
            assertFalse(Lane1TerrainFrontend.facet$twoStageCullArmed(false, true, true, deviceType));
            assertFalse(Lane1TerrainFrontend.facet$twoStageCullArmed(true, false, true, deviceType));
            assertFalse(Lane1TerrainFrontend.facet$twoStageCullArmed(true, true, false, deviceType));
            assertFalse(Lane1TerrainFrontend.facet$twoStageCullArmed(false, false, false, deviceType));
        }
    }
}

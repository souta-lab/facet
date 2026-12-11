package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The lane1 atlas-sampler reach clamp (GRASS-SEAM-DOTS-DIAGNOSIS section 6-1, decided by
 * MIRROR-READBACK-LEG-VERDICTS section 1): the atlas mirror image is allocated with the
 * full mip chain, but the game writes only its own levels - 0..4 at the default mipmap
 * setting - and the readback leg measured levels 5..9 all-zero on the device. The lane1
 * frontend's own atlas sampler used to reach {@code maxLod 1000} with LINEAR mip blending,
 * so at grazing LODs it blended real grass texels with the zero levels and darkened the
 * surface to about 0.55x in dotted seams along block borders.
 * <p>
 * The fix makes the sampler follow the bound image: the reach is the atlas mirror's own
 * {@code samplerMaxLod()} - a per-image value the mirror raises only for levels the game
 * itself wrote and clamps to its level count - handed to {@code recordPass} on every pass,
 * and the frontend recreates its sampler when the value moves. These contracts pin the
 * boundary (the reach equals the supplied depth N and never exceeds it, for a shallow
 * image and a deep one alike), the absence of any frontend constant of its own, and the
 * wiring. The frontend seats are device-bound, so the wiring is pinned by source
 * contracts in the shape K3RetreatContractTest established; the reach rule itself is a
 * pure function and is exercised directly.
 * <p>
 * Execution half (issue #451): the reach and staleness rules are swept
 * exhaustively over their input ranges. The wiring pins remain structural:
 * device-bound code shape, documented here per AGENTS.md.
 */
class Lane1AtlasSamplerReachContractTest {

    private static final String FRONTEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java";
    private static final String ADAPTER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java";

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

    @Test
    void reachEqualsTheSuppliedDepthAndNeverExceedsIt() {
        assertEquals(0, Lane1TerrainFrontend.atlasSamplerMaxLodFor(0),
                "a shallow image (only level 0 written) is reachable at level 0 only");
        assertEquals(4, Lane1TerrainFrontend.atlasSamplerMaxLodFor(4),
                "the game's atlas chain (levels 0..4) is reachable exactly to its depth");
        assertEquals(9, Lane1TerrainFrontend.atlasSamplerMaxLodFor(9),
                "a deep image fully written by the game is reachable to its own depth: "
                        + "the frontend holds no constant cap of its own");
        assertEquals(1, Lane1TerrainFrontend.atlasSamplerMaxLodFor(1),
                "a generated chain's default reach of 1 is followed as the image's value");
    }

    @Test
    void unknownDepthFallsBackToTheBaseLevelOnly() {
        assertEquals(0, Lane1TerrainFrontend.atlasSamplerMaxLodFor(-1),
                "an unreported depth reaches level 0, never an unbounded sampler");
        assertEquals(0, Lane1TerrainFrontend.ATLAS_SAMPLER_INITIAL_MAX_LOD,
                "the construction placeholder is level 0, the one reach that cannot read "
                        + "a level no producer wrote");
    }

    @Test
    void stalenessFollowsTheBoundImageInBothDirections() {
        assertTrue(Lane1TerrainFrontend.atlasSamplerStale(0, 4),
                "the placeholder rebuilds when the first atlas names its depth");
        assertFalse(Lane1TerrainFrontend.atlasSamplerStale(4, 4),
                "a matching reach is left alone");
        assertTrue(Lane1TerrainFrontend.atlasSamplerStale(4, 1),
                "a shallower atlas bound later pulls the reach down with it: the sampler "
                        + "follows the bound image, it does not ratchet");
        assertFalse(Lane1TerrainFrontend.atlasSamplerStale(0, -1),
                "an unreported depth against the placeholder is not a rebuild loop");
    }

    @Test
    void recordPassReceivesTheDepthAndEnsuresTheSamplerBeforeWritingDescriptors() throws IOException {
        String frontend = read(FRONTEND);
        String body = window(frontend, "public synchronized void recordPass(", 2600);
        assertTrue(body.contains("int atlasMaxLod"),
                "recordPass takes the bound atlas's supplied depth as a parameter");
        int ensure = body.indexOf("ensureAtlasSampler(atlasMaxLod, atlasAnisotropy)");
        assertTrue(ensure >= 0, "recordPass ensures the sampler follows the supplied depth");
        int write = body.indexOf("writeImageDescriptors(slot");
        assertTrue(write > ensure,
                "the sampler is ensured before the image descriptors are (re)written");
    }

    @Test
    void adapterHandsTheMirrorReachToThePass() throws IOException {
        assertTrue(read(ADAPTER).contains("this.atlasTexture.samplerMaxLod()"),
                "the adapter passes the atlas mirror's own reach - the per-image value, "
                        + "not a constant at the call site");
    }

    @Test
    void rebuildRetiresTheOldSamplerAndInvalidatesEverySlot() throws IOException {
        String frontend = read(FRONTEND);
        String body = window(frontend, "private void ensureAtlasSampler(", 3400);
        assertTrue(body.contains("VulkanRetireQueue.retire"),
                "the replaced sampler is retired through the queue, not destroyed while "
                        + "in-flight frame slots may still name it");
        assertTrue(body.contains("views[0] = 0L") && body.contains("views[1] = 0L"),
                "every slot's bound views are invalidated so its descriptors are rewritten "
                        + "with the new sampler handle");
        assertFalse(body.contains("1000"),
                "the atlas sampler path never creates an unbounded reach");
    }

    @Test
    void atlasSamplerKeepsTheNearestTexelContract() throws IOException {
        String frontend = read(FRONTEND);
        assertTrue(frontend.contains("createAtlasSampler(ATLAS_SAMPLER_INITIAL_MAX_LOD)"),
                "the constructor builds the placeholder through the atlas sampler path");
        String body = window(frontend, "private long createAtlasSampler(", 400);
        assertTrue(body.contains("VK_FILTER_NEAREST") && body.contains("VK_SAMPLER_MIPMAP_MODE_LINEAR"),
                "the clamp changes only the reach: texel NEAREST with LINEAR mip blending "
                        + "stays, so the seam is removed by never reading the unwritten "
                        + "levels, not by widening the filter to smear them");
    }

    @Test
    void reachSweepClampsEveryNegativeAndPassesEveryDepthThrough() {
        for (int depth = -64; depth < 0; depth++) {
            assertEquals(0, Lane1TerrainFrontend.atlasSamplerMaxLodFor(depth),
                    "negative depth " + depth + " reaches level 0 only");
        }
        for (int depth = 0; depth <= 64; depth++) {
            assertEquals(depth, Lane1TerrainFrontend.atlasSamplerMaxLodFor(depth),
                    "depth " + depth + " is followed exactly, no frontend cap");
        }
        assertEquals(0, Lane1TerrainFrontend.atlasSamplerMaxLodFor(Integer.MIN_VALUE));
        assertEquals(Integer.MAX_VALUE,
                Lane1TerrainFrontend.atlasSamplerMaxLodFor(Integer.MAX_VALUE));
    }

    @Test
    void stalenessSweepIsExactlyReachInequality() {
        for (int current = -2; current <= 16; current++) {
            for (int supplied = -2; supplied <= 16; supplied++) {
                // The built reach is compared as built; only the supplied
                // depth is clamped through the reach rule.
                boolean expected = current
                        != Lane1TerrainFrontend.atlasSamplerMaxLodFor(supplied);
                assertEquals(expected, Lane1TerrainFrontend.atlasSamplerStale(current, supplied),
                        "stale(" + current + ", " + supplied + ") is reach inequality");
            }
        }
    }
}

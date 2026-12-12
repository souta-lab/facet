package org.soutalab.facet.forge.mixin;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The R-105 fog feed census, pinned at the source seams in the shape {@code DrawPathLossWiringTest}
 * established: the mixin notes the feed inside its enable/disable injections, the terrain backend notes
 * the latch read at the per-frame fog latch, and the five values reach both the FACET_FOG_STATE trace
 * and the FACET_VERIFY summary. Which of the three seats a running game lands on is the confirmation
 * leg's business; what must not silently regress is the wiring.
 * <p>
 * Structural-pin label (AGENTS.md): the seat-placement checks below are
 * source-shape pins, allowed because where the census notes sit is the
 * contract and the seats only fire inside the game / on the device frame
 * path. The census state itself - {@code ImmediateFogState}'s feed, latch
 * and applied records - is driven directly by the execution tests at the
 * end of this class (deltas, because the state is the process singleton).
 */
class FogFeedWiringTest {

    private static String read(String repoRelative, String moduleRelative) throws Exception {
        return Files.readString(findRepoFile(repoRelative, moduleRelative)).replace("\r\n", "\n");
    }

    private static Path findRepoFile(String repoRelative, String moduleRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get(moduleRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        Path up = Paths.get("..").resolve(repoRelative);
        if (Files.exists(up)) {
            return up;
        }
        return direct;
    }

    /** The feed is noted inside both fog injections, beside the state write it observes. */
    @Test
    void mixinNotesTheFeedInBothInjections() throws Exception {
        String mixin = read(
                "forge122/src/main/java/org/soutalab/facet/forge/mixin/core/GlStateManagerFogMixin.java",
                "src/main/java/org/soutalab/facet/forge/mixin/core/GlStateManagerFogMixin.java");
        int enableAt = mixin.indexOf("facetFog$enableFog");
        int noteEnableAt = mixin.indexOf("noteFeedEnable()", enableAt);
        int disableAt = mixin.indexOf("facetFog$disableFog");
        int noteDisableAt = mixin.indexOf("noteFeedDisable()", disableAt);
        assertTrue(enableAt >= 0 && noteEnableAt > enableAt,
                "the enable injection notes the feed");
        assertTrue(disableAt >= 0 && noteDisableAt > disableAt,
                "the disable injection notes the feed");
    }

    /** The latch read is noted inside the per-frame prepare, at the fog latch itself. */
    @Test
    void backendNotesTheLatchReadAtTheFogLatch() throws Exception {
        String backend = read(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java",
                "../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java");
        int prepareAt = backend.indexOf("void facet$lane1PrepareFrame(");
        int noteAt = backend.indexOf("noteLatchRead(fogEnabled)", prepareAt);
        assertTrue(prepareAt >= 0 && noteAt > prepareAt,
                "the latch note sits inside facet$lane1PrepareFrame");
    }

    /** The five census values reach both readouts a leg reads: the fog trace and the verify summary. */
    @Test
    void censusReachesTheFogTraceAndTheVerifySummary() throws Exception {
        String state = read(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateFogState.java",
                "../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateFogState.java");
        assertTrue(state.contains("feedEnable=") && state.contains("feedDisable=")
                        && state.contains("latchEnabled=") && state.contains("latchDisabled=")
                        && state.contains("stateId="),
                "the FACET_FOG_STATE trace carries the census and the state identity");
        assertTrue(state.contains("FACET_FOG_FEED"),
                "the feed side has its own bounded line carrying the written instance's identity");
        String diagnostics = read(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java",
                "../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java");
        assertTrue(diagnostics.contains("fogFeedEnable=") && diagnostics.contains("fogFeedDisable=")
                        && diagnostics.contains("fogLatchEnabled=") && diagnostics.contains("fogLatchDisabled=")
                        && diagnostics.contains("fogStateId="),
                "the FACET_VERIFY summary carries the same census");
    }

    /** The applied end of the chain: the frontend notes the tuple it writes into the FogBlock. */
    @Test
    void frontendNotesTheAppliedTupleAtPrepare() throws Exception {
        String frontend = read(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java",
                "../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java");
        int prepareAt = frontend.indexOf("float fogDensity, int fogMode, long frameId");
        int noteAt = frontend.indexOf("noteApplied(", prepareAt);
        assertTrue(prepareAt >= 0 && noteAt > prepareAt,
                "the prepare that receives the fog tuple notes it as applied");
    }

    /** The applied record reaches the FACET_VERIFY summary beside the census. */
    @Test
    void appliedRecordReachesTheVerifySummary() throws Exception {
        String diagnostics = read(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java",
                "../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java");
        assertTrue(diagnostics.contains("fogAppliedCount=") && diagnostics.contains("fogAppliedMode=")
                        && diagnostics.contains("fogAppliedStart=") && diagnostics.contains("fogAppliedEnd=")
                        && diagnostics.contains("fogAppliedDensity=") && diagnostics.contains("fogAppliedColour="),
                "the FACET_VERIFY summary carries the applied fog tuple");
    }


    // ---- execution: the census state the wiring feeds -----------------------

    @Test
    void feedAndLatchCountersAdvanceIndependently() {
        org.soutalab.facet.vulkan.ImmediateFogState fog =
                org.soutalab.facet.vulkan.ImmediateFogState.current();
        int feedEnable = fog.feedEnableCount();
        int feedDisable = fog.feedDisableCount();
        int latchEnabled = fog.latchEnabledCount();
        int latchDisabled = fog.latchDisabledCount();

        fog.noteFeedEnable();
        fog.noteFeedEnable();
        fog.noteFeedDisable();
        fog.noteLatchRead(true);
        fog.noteLatchRead(false);
        fog.noteLatchRead(false);

        assertEquals(feedEnable + 2, fog.feedEnableCount(),
                "each mixin-fed enable advances only the feed-enable count");
        assertEquals(feedDisable + 1, fog.feedDisableCount(),
                "a mixin-fed disable is counted apart from the enables it interrupts");
        assertEquals(latchEnabled + 1, fog.latchEnabledCount(),
                "the latch records the value it actually read");
        assertEquals(latchDisabled + 2, fog.latchDisabledCount(),
                "a latch reading disabled is its own census cell, not a missing note");
    }

    @Test
    void theAppliedRecordKeepsTheLatestTupleWhole() {
        org.soutalab.facet.vulkan.ImmediateFogState fog =
                org.soutalab.facet.vulkan.ImmediateFogState.current();
        int applied = fog.appliedCount();

        fog.noteApplied(2, 10.0f, 90.0f, 0.02f, 0.1f, 0.2f, 0.3f);
        assertEquals(applied + 1, fog.appliedCount());
        assertEquals(2, fog.appliedMode());
        assertEquals(10.0f, fog.appliedStart(), 0.0f);
        assertEquals(90.0f, fog.appliedEnd(), 0.0f);
        assertEquals(0.02f, fog.appliedDensity(), 0.0f);
        assertEquals(0.1f, fog.appliedRed(), 0.0f);
        assertEquals(0.2f, fog.appliedGreen(), 0.0f);
        assertEquals(0.3f, fog.appliedBlue(), 0.0f);

        fog.noteApplied(1, 0.0f, 144.0f, 0.0f, 0.75f, 0.85f, 1.0f);
        assertEquals(applied + 2, fog.appliedCount(),
                "every prepared frame notes its tuple");
        assertEquals(1, fog.appliedMode(), "the record is the latest frame's tuple");
        assertEquals(144.0f, fog.appliedEnd(), 0.0f);
        assertEquals(1.0f, fog.appliedBlue(), 0.0f);
    }

    @Test
    void theCensusInstanceIdentityIsStable() {
        org.soutalab.facet.vulkan.ImmediateFogState fog =
                org.soutalab.facet.vulkan.ImmediateFogState.current();
        assertEquals(System.identityHashCode(fog), fog.stateId(),
                "stateId names the instance, so feed and latch lines can be compared");
        assertEquals(fog.stateId(),
                org.soutalab.facet.vulkan.ImmediateFogState.current().stateId(),
                "the mixin and the backend resolve the same census instance");
    }
}

package org.soutalab.facet.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.jupiter.api.Test;

/**
 * The funnel summary's outlets, pinned at the source seam the offline suite can check.
 * <p>
 * The summary used to be printed only by a JVM shutdown hook in {@link FacetLightCache}, and in
 * the validation harness that print never reaches the captured console - by hook time the log
 * plumbing is already torn down - so the final counters a leg discriminates with (item 430's
 * {@code funnelRaised} among them) were exactly the values that went missing. The fix moved the
 * primary outlet into the game: a mixin on {@code Minecraft.loadWorld} prints at world exit, and
 * the funnel prints periodically while the run is alive. If either site is deleted, the counters
 * go back to being counted-but-unreadable - indistinguishable from a dead funnel - so both sites,
 * and the mixin's registration, are pinned here in the shape {@code WaitCensusCoverageTest}
 * established for the same family. The guard rules themselves are pinned as pure functions in
 * {@link FacetLightCacheFunnelTest}; the wiring's behaviour needs a running game and is covered
 * by the fixture legs.
 * <p>
 * Structural pin per AGENTS.md: the print sites and mixin registration are
 * code-shape contracts needing a running game, so those assertions stay
 * source-form; the print gates and once-per-world latch execute below.
 */
class FacetFunnelSummaryPrintSiteTest {

    @Test
    void periodicPrintGateFiresExactlyOnIntervalMultiples() {
        assertFalse(FacetLightCache.funnelPeriodicPrintDue(0, 50_000), "no calls, no print");
        assertFalse(FacetLightCache.funnelPeriodicPrintDue(49_999, 50_000));
        assertTrue(FacetLightCache.funnelPeriodicPrintDue(50_000, 50_000), "first multiple prints");
        assertFalse(FacetLightCache.funnelPeriodicPrintDue(50_001, 50_000));
        assertTrue(FacetLightCache.funnelPeriodicPrintDue(100_000, 50_000), "later multiples print");
        assertTrue(FacetLightCache.funnelPeriodicPrintDue(3, 1), "interval one prints every call");
        assertFalse(FacetLightCache.funnelPeriodicPrintDue(-50_000, 50_000), "negative counts never print");
    }

    @Test
    void exitPrintGateNeedsTrafficAndPrintsOncePerWorld() {
        assertFalse(FacetLightCache.funnelExitPrintDue(0, false), "a world with no traffic prints nothing");
        assertTrue(FacetLightCache.funnelExitPrintDue(1, false), "first exit after traffic prints");
        assertFalse(FacetLightCache.funnelExitPrintDue(1, true), "second exit for the same world is silent");
        assertFalse(FacetLightCache.funnelExitPrintDue(0, true));
    }

    @Test
    void worldExitPrintLatchesOnlyAfterTraffic() throws Exception {
        java.lang.reflect.Field calls = FacetLightCache.class.getDeclaredField("funnelCalls");
        java.lang.reflect.Field printed = FacetLightCache.class.getDeclaredField("funnelSummaryPrintedForWorld");
        calls.setAccessible(true);
        printed.setAccessible(true);
        long savedCalls = calls.getLong(null);
        boolean savedPrinted = printed.getBoolean(null);
        try {
            calls.setLong(null, 0);
            printed.setBoolean(null, false);
            FacetLightCache.printFunnelSummaryOnWorldExit();
            assertFalse(printed.getBoolean(null), "no traffic: the exit print does not latch");
            calls.setLong(null, 7);
            FacetLightCache.printFunnelSummaryOnWorldExit();
            assertTrue(printed.getBoolean(null), "traffic: the exit print fires and latches");
            FacetLightCache.printFunnelSummaryOnWorldExit();
            assertTrue(printed.getBoolean(null), "repeat exit stays latched");
            assertEquals(7, calls.getLong(null), "printing does not move the counter");
        } finally {
            calls.setLong(null, savedCalls);
            printed.setBoolean(null, savedPrinted);
        }
    }

    @Test
    void worldExitPrintSiteExistsBesideTheShutdownHook() throws Exception {
        String cache = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java",
                "src/main/java/org/soutalab/facet/impl/FacetLightCache.java"));
        assertTrue(cache.contains("public static void printFunnelSummaryOnWorldExit()"),
                "the world-exit print exists as the funnel summary's primary outlet");
        assertTrue(cache.contains("funnelPeriodicPrintDue(funnelCalls, FUNNEL_PERIODIC_PRINT_INTERVAL)"),
                "the periodic in-run print stays wired inside the funnel");
        assertTrue(cache.contains("addShutdownHook"),
                "the JVM shutdown hook remains as the interactive last resort");
    }

    @Test
    void loadWorldMixinPrintsOnNullWorldOnly() throws Exception {
        String mixin = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftFunnelSummaryMixin.java",
                "src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftFunnelSummaryMixin.java"));
        assertTrue(mixin.contains("\"func_71403_a\""),
                "the one-argument loadWorld overload is hooked");
        assertTrue(mixin.contains("\"func_71353_a\""),
                "the two-argument loadWorld overload is hooked");
        assertTrue(mixin.contains("world == null"),
                "only a null world (exit) prints; assigning a world does not");
        assertTrue(mixin.contains("FacetLightCache.printFunnelSummaryOnWorldExit()"),
                "the mixin calls the funnel's world-exit print");
    }

    @Test
    void theMixinIsRegisteredInThePatchGroupTable() throws Exception {
        String groups = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchGroups.java",
                "../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchGroups.java"));
        assertTrue(groups.contains("\"core.MinecraftFunnelSummaryMixin\""),
                "the mixin is registered in the patch-group table the plugin reads");
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
    private static Path findRepoFile(String repoRelative, String moduleRelative) {
        for (String candidate : new String[] {repoRelative, moduleRelative, "../" + repoRelative}) {
            Path path = Paths.get(candidate);
            if (Files.exists(path)) {
                return path;
            }
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }
}

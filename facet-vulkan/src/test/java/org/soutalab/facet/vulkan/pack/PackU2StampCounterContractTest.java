package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract and formatting tests for the U-2 descriptor resolution stamp
 * hit/miss telemetry instrument ({@code FACET_U2_STAMP}) in
 * {@link PackFrameExecutor}. The formatter and cadence are executed
 * directly; the bindSet/executeFrame counter wiring is device-bound, so
 * that one seat remains a structural source pin per AGENTS.md.
 */
class PackU2StampCounterContractTest {

    private static final String EXECUTOR =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java";

    @Test
    @DisplayName("format: zero hits and misses renders 0.0% without NaN")
    void formatZeroCounts() {
        assertEquals(
                "[Facet] FACET_U2_STAMP hits=0 misses=0 hitRate=0.0% uncacheable=0 frames=1",
                PackFrameExecutor.formatU2StampSummary(0L, 0L, 0L, 1L));
    }

    @Test
    @DisplayName("format: non-zero counts render expected hits/misses/hitRate/frames and [Facet] prefix")
    void formatNonZeroCountsAndPrefix() {
        String line = PackFrameExecutor.formatU2StampSummary(1200L, 45L, 2L, 301L);
        assertEquals(
                "[Facet] FACET_U2_STAMP hits=1200 misses=45 hitRate=96.4% uncacheable=2 frames=301",
                line);
        assertTrue(line.startsWith("[Facet] FACET_U2_STAMP hits="),
                "line starts with the [Facet] FACET_U2_STAMP tag prefix for FacetLogLimiter");
    }

    @Test
    @DisplayName("format: all hits renders 100.0% and all misses renders 0.0%")
    void formatExtremes() {
        assertEquals(
                "[Facet] FACET_U2_STAMP hits=7 misses=0 hitRate=100.0% uncacheable=0 frames=300",
                PackFrameExecutor.formatU2StampSummary(7L, 0L, 0L, 300L));
        assertEquals(
                "[Facet] FACET_U2_STAMP hits=0 misses=7 hitRate=0.0% uncacheable=3 frames=600",
                PackFrameExecutor.formatU2StampSummary(0L, 7L, 3L, 600L));
    }

    @Test
    @DisplayName("format: hit rate rounds to one decimal and uncacheable stays out of the rate")
    void formatRoundingAndUncacheableExcluded() {
        // 2/3 = 66.66..% -> 66.7%; the 1000 uncacheable calls must not move it.
        assertEquals(
                "[Facet] FACET_U2_STAMP hits=2 misses=1 hitRate=66.7% uncacheable=1000 frames=1",
                PackFrameExecutor.formatU2StampSummary(2L, 1L, 1000L, 1L));
        // 1/8 = 12.5% exactly; large counts render without grouping separators.
        assertEquals(
                "[Facet] FACET_U2_STAMP hits=125000 misses=875000 hitRate=12.5% uncacheable=0 frames=900",
                PackFrameExecutor.formatU2StampSummary(125000L, 875000L, 0L, 900L));
    }

    @Test
    @DisplayName("cadence: matches FACET_SHADOW_CACHE 300-frame cadence")
    void cadenceMatchesShadowCache() {
        assertEquals(300L, PackFrameExecutor.U2_STAMP_LOG_CADENCE_FRAMES);
    }

    @Test
    @DisplayName("contract: bindSet counts both U-2 hit and miss paths and executeFrame emits summary")
    void bindSetCountsHitAndMissAndExecuteFrameLogs() throws IOException {
        String source = read(EXECUTOR);
        String bindSetBody = methodBody(source,
                "private void bindSet(VkCommandBuffer cmd, int bindPoint, String programKey,");
        int hitCheck = bindSetBody.indexOf("info.resolvedStampBySlotSlice[flag] == stamp");
        int hitInc = bindSetBody.indexOf("u2StampHits++;");
        int missInc = bindSetBody.indexOf("u2StampMisses++;");
        assertTrue(hitCheck >= 0, "bindSet checks resolvedStampBySlotSlice");
        assertTrue(hitInc > hitCheck, "bindSet increments u2StampHits on the stamp-match hit path");
        assertTrue(missInc > hitInc, "bindSet increments u2StampMisses on the stamp-miss path");
        assertTrue(bindSetBody.contains("u2StampUncacheable++;"),
                "bindSet accounts for uncacheable calls separately");

        String executeBody = methodBody(source,
                "public boolean executeFrame(VkCommandBuffer cmd, FrameContext ctx, PackFrameEnvironment env,");
        assertTrue(executeBody.contains("maybeLogU2StampSummary();"),
                "executeFrame invokes maybeLogU2StampSummary() on completed frames");
    }

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    private static String methodBody(String source, String signature) {
        int start = source.indexOf(signature);
        assertTrue(start >= 0, "the method exists: " + signature);
        int end = source.indexOf("\n    }\n", start);
        assertTrue(end > start, "the method body closes: " + signature);
        return source.substring(start, end);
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
        Path fromNested = Paths.get("../..").resolve(repoRelative);
        if (Files.exists(fromNested)) {
            return fromNested;
        }
        return direct;
    }
}

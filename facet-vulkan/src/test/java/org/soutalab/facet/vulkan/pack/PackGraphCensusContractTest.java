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
 * Contract and formatting tests for the registration-time compiled-graph
 * census instrument ({@code FACET_GRAPH_CENSUS}) in
 * {@link PackFrameExecutor} (q-0976, form per the H3-cap ruling q-0978):
 * one line per pack registration with the program and seat counts, the
 * widest ping-pong selection, and the identity of every program the
 * abolished phase cap would have excluded (k &gt;= 5) - the breakdown the
 * aggregate {@code phaseOverflowSeats} counter could never provide. The
 * formatter is executed directly; the constructor/census wiring is
 * device-bound, so that seat remains a structural source pin per AGENTS.md.
 */
class PackGraphCensusContractTest {

    private static final String EXECUTOR =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java";

    @Test
    @DisplayName("format: full census renders counts, distribution and the k>=5 program list")
    void formatFullCensus() {
        String line = PackFrameExecutor.formatGraphCensusSummary(
                42, 252, 11, 39, "0x3,5x20,8x19", "composite:8,composite1:11");
        assertEquals(
                "[Facet] FACET_GRAPH_CENSUS programs=42 seats=252 maxK=11 kGt4=39"
                        + " dist=0x3,5x20,8x19 kGt4Programs=composite:8,composite1:11",
                line);
        assertTrue(line.startsWith("[Facet] FACET_GRAPH_CENSUS programs="),
                "line starts with the [Facet] FACET_GRAPH_CENSUS tag prefix for FacetLogLimiter");
    }

    @Test
    @DisplayName("format: no k>=5 programs renders an empty list, not a placeholder")
    void formatNoWidePrograms() {
        assertEquals(
                "[Facet] FACET_GRAPH_CENSUS programs=3 seats=18 maxK=2 kGt4=0"
                        + " dist=0x1,2x2 kGt4Programs=",
                PackFrameExecutor.formatGraphCensusSummary(3, 18, 2, 0, "0x1,2x2", ""));
    }

    @Test
    @DisplayName("format: empty pack renders zero counts with empty distribution and list")
    void formatEmptyPack() {
        assertEquals(
                "[Facet] FACET_GRAPH_CENSUS programs=0 seats=0 maxK=0 kGt4=0 dist= kGt4Programs=",
                PackFrameExecutor.formatGraphCensusSummary(0, 0, 0, 0, "", ""));
    }

    @Test
    @DisplayName("format: boundary k=5 program is listed and counts render without grouping")
    void formatBoundaryAndLargeCounts() {
        assertEquals(
                "[Facet] FACET_GRAPH_CENSUS programs=1000 seats=123456 maxK=5 kGt4=1"
                        + " dist=5x1 kGt4Programs=edge:5",
                PackFrameExecutor.formatGraphCensusSummary(
                        1000, 123456, 5, 1, "5x1", "edge:5"));
        // Every program wide: kGt4 equals programs and the list carries them all.
        assertEquals(
                "[Facet] FACET_GRAPH_CENSUS programs=2 seats=40 maxK=12 kGt4=2"
                        + " dist=8x1,12x1 kGt4Programs=a:8,b:12",
                PackFrameExecutor.formatGraphCensusSummary(2, 40, 12, 2, "8x1,12x1", "a:8,b:12"));
    }

    @Test
    @DisplayName("contract: constructor emits the census after registration and the census reads each program's k")
    void constructorEmitsCensusFromRegistrationShape() throws IOException {
        String source = read(EXECUTOR);
        String constructorBody = methodBody(source,
                "public PackFrameExecutor(VulkanContext context, CompiledShaderPack pack,");
        int register = constructorBody.indexOf("registerPrograms();");
        int census = constructorBody.indexOf("logGraphRegistrationCensus();");
        assertTrue(register >= 0, "constructor registers programs");
        assertTrue(census > register,
                "constructor emits the census after program registration");

        String censusBody = methodBody(source, "private void logGraphRegistrationCensus() {");
        assertTrue(censusBody.contains("programs.entrySet()"),
                "census iterates the registered programs by name");
        assertTrue(censusBody.contains("pingPongReadTargetCount"),
                "census derives each program's k from its registration read shape");
        assertTrue(censusBody.contains("k >= 5"),
                "census keeps the abolished cap's exclusion set (k >= 5) identifiable");
        assertTrue(censusBody.contains("formatGraphCensusSummary("),
                "census emits through the census line formatter");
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

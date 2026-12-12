package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SH-INST wiring pins (S3TAIL design §3/§4): the direct-call pipeline creations that used to
 * bypass every instrument - lane1 terrain graphics/compute, lane4 LOD graphics, the pack
 * factory's compute, bilateral, mip-spd, vertex repack and the DirectGl sink's compute - now
 * route through {@link PipelineCreateCensus}'s uncached helpers under a fixed site name each,
 * and the sink's graphics creation names its site ({@code directgl}) on the cached wrapper.
 * The helpers are behaviour-identical while the census is off: the census source itself is
 * pinned to keep its disabled branch as the original native call with the original arguments
 * (null cache included), so routing a site through the helper cannot change what is created,
 * in which order, or under which cache key.
 */
class PipelineCreateCensusSitesContractTest {

    private static final String MAIN = "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/";
    private static final String CENSUS = MAIN + "PipelineCreateCensus.java";
    private static final String LANE1 = MAIN + "terrain/lane1/Lane1TerrainFrontend.java";
    private static final String LANE4 = MAIN + "terrain/lane4/Lane4LodFrontend.java";
    private static final String PACK_FACTORY = MAIN + "pack/PackPipelineFactory.java";
    private static final String BILATERAL = MAIN + "pack/PackBilateralUpsampler.java";
    private static final String MIPSPD = MAIN + "pack/PackMipSpd.java";
    private static final String REPACK = MAIN + "pack/PackGpuVertexRepack.java";
    private static final String DIRECTGL = MAIN + "VulkanDirectGlSink.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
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
        throw new IllegalStateException("cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }

    @Test
    void lane1CreationsRouteThroughTheCensusUnderTheirSites() throws IOException {
        String source = read(LANE1);
        assertTrue(source.contains(
                        "PipelineCreateCensus.createGraphicsUncached(context.device(),\n"
                                + "                    createInfo, out, \"lane1-terrain\")"),
                "lane1 terrain graphics must go through the census as lane1-terrain");
        assertTrue(source.contains(
                        "PipelineCreateCensus.createComputeUncached(context.device(), pipelineInfo, out, \"lane1-compute\")"),
                "lane1 compute must go through the census as lane1-compute");
        assertFalse(source.contains("VK10.vkCreateGraphicsPipelines"),
                "no raw graphics create may remain in lane1");
        assertFalse(source.contains("VK10.vkCreateComputePipelines"),
                "no raw compute create may remain in lane1");
    }

    @Test
    void lane4GraphicsRoutesThroughTheCensusAsLane4Lod() throws IOException {
        String source = read(LANE4);
        assertTrue(source.contains(
                        "PipelineCreateCensus.createGraphicsUncached(context.device(), info, pPipe, \"lane4-lod\")"),
                "lane4 LOD graphics must go through the census as lane4-lod");
        assertFalse(source.contains("VK10.vkCreateGraphicsPipelines"),
                "no raw graphics create may remain in lane4");
    }

    @Test
    void packCreationsRouteThroughTheCensusUnderTheirSites() throws IOException {
        String factory = read(PACK_FACTORY);
        assertTrue(factory.contains(
                        "PipelineCreateCensus.createComputeUncached(device, pipelineInfos, handle, \"pack-compute\")"),
                "pack factory compute must go through the census as pack-compute");
        assertFalse(factory.contains("vkCreateComputePipelines(device, 0L"),
                "the pack factory's raw null-cache compute create must be gone");

        String bilateral = read(BILATERAL);
        assertTrue(bilateral.contains(
                        "PipelineCreateCensus.createGraphicsUncached(device, pipeInfo, out, \"pack-bilateral\")"),
                "bilateral graphics must go through the census as pack-bilateral");
        assertFalse(bilateral.contains("vkCreateGraphicsPipelines(device, VK_NULL_HANDLE"),
                "bilateral's raw graphics create must be gone");

        String mipSpd = read(MIPSPD);
        assertTrue(mipSpd.contains(
                        "PipelineCreateCensus.createComputeUncached(device, pipeInfo, handle, \"pack-mipspd\")"),
                "mip-spd compute must go through the census as pack-mipspd");
        assertFalse(mipSpd.contains("vkCreateComputePipelines(device, VK_NULL_HANDLE"),
                "mip-spd's raw compute create must be gone");

        String repack = read(REPACK);
        assertTrue(repack.contains(
                        "PipelineCreateCensus.createComputeUncached(device, cpInfo, handle, \"pack-repack\")"),
                "vertex repack compute must go through the census as pack-repack");
        assertFalse(repack.contains("vkCreateComputePipelines(device, VK_NULL_HANDLE"),
                "repack's raw compute create must be gone");
    }

    @Test
    void directGlSinkNamesBothOfItsCreationSites() throws IOException {
        String source = read(DIRECTGL);
        assertTrue(source.contains(
                        "PipelineCreateCensus.createComputeUncached(this.device,\n"
                                + "                    createInfo, pipelines, \"directgl-compute\")"),
                "sink compute must go through the census as directgl-compute");
        assertFalse(source.contains("VK10.vkCreateComputePipelines"),
                "no raw compute create may remain in the sink");
        assertTrue(source.contains(
                        "VulkanContext.createGraphicsPipelines(this.device, createInfo, pipelines, \"directgl\")"),
                "sink graphics must name its site directgl on the cached wrapper");
    }

    @Test
    void disabledCensusIsTheOriginalNativeCallWithTheOriginalArguments() throws IOException {
        String census = read(CENSUS);
        assertTrue(census.contains(
                        "if (!ENABLED) {\n"
                                + "            return vkCreateGraphicsPipelines(device, VK_NULL_HANDLE, info, null, pipelines);\n"
                                + "        }"),
                "disabled graphics helper must be the original null-cache call, untouched");
        assertTrue(census.contains(
                        "if (!ENABLED) {\n"
                                + "            return vkCreateComputePipelines(device, VK_NULL_HANDLE, info, null, pipelines);\n"
                                + "        }"),
                "disabled compute helper must be the original null-cache call, untouched");
    }

    @Test
    void enabledCensusRecordsEveryRoutedSiteByName() {
        PipelineCreateCensus.Ledger ledger = new PipelineCreateCensus.Ledger();
        long slow = 10_000_000L;
        long ms = 1_000_000L;
        ledger.note("graphics", "lane1-terrain", 1, 3 * ms, slow);
        ledger.note("compute", "lane1-compute", 1, 3 * ms, slow);
        ledger.note("graphics", "lane4-lod", 1, 3 * ms, slow);
        ledger.note("compute", "pack-compute", 1, 3 * ms, slow);
        ledger.note("graphics", "pack-bilateral", 1, 3 * ms, slow);
        ledger.note("compute", "pack-mipspd", 1, 3 * ms, slow);
        ledger.note("compute", "pack-repack", 1, 3 * ms, slow);
        ledger.note("compute", "directgl-compute", 1, 3 * ms, slow);
        ledger.note("graphics", "directgl", 1, 3 * ms, slow);
        String line = ledger.summaryLine();
        assertTrue(line.contains("graphics:lane1-terrain{calls=1"), line);
        assertTrue(line.contains("compute:lane1-compute{calls=1"), line);
        assertTrue(line.contains("graphics:lane4-lod{calls=1"), line);
        assertTrue(line.contains("compute:pack-compute{calls=1"), line);
        assertTrue(line.contains("graphics:pack-bilateral{calls=1"), line);
        assertTrue(line.contains("compute:pack-mipspd{calls=1"), line);
        assertTrue(line.contains("compute:pack-repack{calls=1"), line);
        assertTrue(line.contains("compute:directgl-compute{calls=1"), line);
        assertTrue(line.contains("graphics:directgl{calls=1"), line);
    }

    @Test
    void ledgerPrintsOnlyAtPowersOfTwo() {
        PipelineCreateCensus.Ledger ledger = new PipelineCreateCensus.Ledger();
        long slow = 10_000_000L;
        // Totals 1, 2, 4, 8 print; every total between powers of two stays silent,
        // so a creation storm prints O(log calls) summary lines.
        boolean[] expected = {true, true, false, true, false, false, false, true, false};
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], ledger.note("graphics", "lane1-terrain", 1, 1_000_000L, slow),
                    "print decision at total " + (i + 1));
        }
        assertEquals(expected.length, ledger.totalCalls());
    }

    @Test
    void ledgerAggregatesPerSiteAndCountsSlowCallsAtTheThreshold() {
        PipelineCreateCensus.Ledger ledger = new PipelineCreateCensus.Ledger();
        long ms = 1_000_000L;
        long slow = 10 * ms;
        ledger.note("compute", "pack-compute", 3, 4 * ms, slow);
        ledger.note("compute", "pack-compute", 2, 10 * ms, slow); // exactly at the threshold: slow
        ledger.note("graphics", "directgl", 1, 25 * ms, slow);
        String line = ledger.summaryLine();
        assertTrue(line.startsWith("FACET_PIPELINE_CREATE_CENSUS calls=3 pipelines=6 "
                + "totalMs=39 worstMs=25 slowCalls=2 slowMs=35 sites=["), line);
        assertTrue(line.contains("compute:pack-compute{calls=2 pipelines=5 ms=14 worstMs=10 slow=1/10ms}"), line);
        assertTrue(line.contains("graphics:directgl{calls=1 pipelines=1 ms=25 worstMs=25 slow=1/25ms}"), line);
        assertTrue(line.indexOf("compute:pack-compute") < line.indexOf("graphics:directgl"),
                "sites print in name order: " + line);
    }

    @Test
    void emptyLedgerSummarizesAsZeroes() {
        PipelineCreateCensus.Ledger ledger = new PipelineCreateCensus.Ledger();
        assertEquals(0L, ledger.totalCalls());
        assertEquals("FACET_PIPELINE_CREATE_CENSUS calls=0 pipelines=0 totalMs=0 worstMs=0 "
                + "slowCalls=0 slowMs=0 sites=[]", ledger.summaryLine());
    }
}

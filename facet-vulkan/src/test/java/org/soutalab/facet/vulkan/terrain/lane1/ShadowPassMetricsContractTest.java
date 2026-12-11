package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.shader.ModShaderCompiler;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for the S-1/S-2 permanent shadow-pass metrics (q-facet-shadow-0076):
 * <ul>
 *   <li>{@link Lane1Shaders#SHADOW_CULL_COMPUTE} compiles to valid SPIR-V, counts surviving
 *       shadow sections in {@code counts[6]} and emitted shadow quads in {@code counts[7]},
 *       and emits indexed 4-vertex-per-quad draws ({@code quadCount * 6u} indices,
 *       {@code firstQuad * 4u} vertexOffset).</li>
 *   <li>{@link Lane1Shaders#CULL_COMPUTE} does not touch {@code counts[7]} for quads
 *       (its {@code counts[7]} holds solid-general far draw count).</li>
 *   <li>{@link Lane1TerrainFrontend} drains completed shadow cull counters zero-stall on
 *       both UMA/iGPU (host-mapped) and dGPU (DEVICE_LOCAL via 32B transfer readback) into
 *       {@link ShadowVertexCensus#noteGpuShadowCullSample}.</li>
 *   <li>{@link ShadowVertexCensus#reportIfDue} emits {@code FACET_SHADOW_PASS}
 *       and {@code FACET_PASS_VERTICES} unconditionally (no {@code PeriodicLog}
 *       gate anywhere in the census) so G4 legs always record shadow section
 *       count, indexed x4 vertex invocations, and the terrain main pass's
 *       {@code mainVertices} / {@code mainQuads}.</li>
 * </ul>
 * <p>
 * Execution half (issue #451): both cull shaders are compiled and their
 * SPIR-V headers checked, and the census sample seat is driven directly
 * (clamping, totals, last-sample reads, measured VS-per-quad). The drain
 * wiring pins remain structural: device-bound code shape, documented here
 * per AGENTS.md.
 */
class ShadowPassMetricsContractTest {

    private static final String FRONTEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java";
    private static final String CENSUS =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/ShadowVertexCensus.java";
    private static final String EXECUTOR =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java";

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
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }

    private static int occurrences(String text, String needle) {
        int count = 0;
        int at = 0;
        while ((at = text.indexOf(needle, at)) >= 0) {
            count++;
            at += needle.length();
        }
        return count;
    }

    @Test
    void shadowCullShaderCompilesAndCountsSectionsAndIndexedQuads() {
        String shadow = Lane1Shaders.SHADOW_CULL_COMPUTE;
        byte[] spirv = ModShaderCompiler.compileCompute(shadow);
        assertTrue(spirv != null && spirv.length >= 20 && spirv.length % 4 == 0,
                "SHADOW_CULL_COMPUTE must compile to a valid SPIR-V word stream");

        assertTrue(shadow.contains("atomicAdd(counts[6], 1u);"),
                "SHADOW_CULL_COMPUTE must count surviving shadow sections in counts[6]");
        assertTrue(shadow.contains("atomicAdd(counts[7], quadCount);"),
                "SHADOW_CULL_COMPUTE must accumulate emitted shadow quads in counts[7]");
        assertTrue(shadow.contains("commands[base + 0u] = quadCount * 6u;"),
                "SHADOW_CULL_COMPUTE must emit 6 triangle indices per quad");
        assertTrue(shadow.contains("commands[base + 3u] = firstQuad * 4u;"),
                "SHADOW_CULL_COMPUTE must offset unique vertices by 4 per quad (index4)");
    }

    @Test
    void mainCullShaderDoesNotOverloadCounts7WithQuads() {
        assertFalse(Lane1Shaders.CULL_COMPUTE.contains("atomicAdd(counts[7], quadCount);"),
                "CULL_COMPUTE uses counts[7] for solid-general far draw count and must not write quads there");
    }

    @Test
    void frontendWiresZeroStallShadowCounterDrainAndDgpuReadback() throws IOException {
        String frontend = read(FRONTEND);

        assertTrue(frontend.contains("shadowCullCounterReadback"),
                "frontend must allocate host-visible readback buffer for DEVICE_LOCAL shadowCullCounters");
        assertTrue(frontend.contains("indirectStorage | VK10.VK_BUFFER_USAGE_TRANSFER_SRC_BIT"),
                "shadowCullCounters must include TRANSFER_SRC_BIT for dGPU readback copy");
        assertTrue(frontend.contains("VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT"),
                "shadowCullCounterReadback must include TRANSFER_DST_BIT");
        assertEquals(3, occurrences(frontend, "drainCompletedShadowCullCounters(slot);"),
                "drain must run on recordCullDispatch, recordShadowCullDispatch, and recordDualCullDispatchFromWorld");
        assertEquals(2, occurrences(frontend, "copyShadowCullCountersToReadback(commandBuffer, slot, stack);"),
                "dGPU readback copy must run after both single-shadow and dual-cull dispatches");
        assertEquals(1, occurrences(frontend, "ShadowVertexCensus.noteGpuShadowCullSample("),
                "drain helper must feed ShadowVertexCensus.noteGpuShadowCullSample");
        assertTrue(frontend.contains("shadowCullCounterReadback[slot].delete();"),
                "cleanup must delete shadowCullCounterReadback");
    }

    @Test
    void shadowPassTelemetryIsPermanentAndUnconditional() throws IOException {
        String census = read(CENSUS);
        int reportMethod = census.indexOf("public static void reportIfDue(long frameId)");
        assertTrue(reportMethod > 0, "reportIfDue must exist");
        int shadowPassCall = census.indexOf("reportShadowPassIfDue(frameId);", reportMethod);
        int passVerticesCall = census.indexOf("reportPassVerticesIfDue(frameId);", reportMethod);
        assertTrue(shadowPassCall > reportMethod,
                "FACET_SHADOW_PASS must be emitted from reportIfDue so G4 legs always record it");
        assertTrue(passVerticesCall > reportMethod,
                "FACET_PASS_VERTICES must be emitted from reportIfDue so G4 legs always record the main pass");
        assertFalse(census.contains("PeriodicLog"),
                "no PeriodicLog gate may remain in the census: both permanent lines are unconditional");
        assertTrue(census.contains("\"[Facet] FACET_SHADOW_PASS frame=\""),
                "FACET_SHADOW_PASS tag must be emitted");
        assertTrue(census.contains("\"[Facet] FACET_PASS_VERTICES frame=\""),
                "FACET_PASS_VERTICES tag must be emitted");
    }

    @Test
    void packTerrainStatsIncludesVsiPerQuad() throws IOException {
        String executor = read(EXECUTOR);
        assertTrue(executor.contains("shadowVsiPerQuad=%.3f"),
                "FACET_PACK_TERRAIN_STATS must report shadowVsiPerQuad");
        assertTrue(executor.contains("gbufVsiPerQuad=%.3f"),
                "FACET_PACK_TERRAIN_STATS must report gbufVsiPerQuad");
    }

    @Test
    void bothCullShadersCompileToSpirvWithTheMagicWord() {
        for (String shader : new String[] {Lane1Shaders.SHADOW_CULL_COMPUTE, Lane1Shaders.CULL_COMPUTE}) {
            byte[] spirv = ModShaderCompiler.compileCompute(shader);
            assertTrue(spirv != null && spirv.length >= 20 && spirv.length % 4 == 0);
            int magic = (spirv[0] & 0xFF) | ((spirv[1] & 0xFF) << 8)
                    | ((spirv[2] & 0xFF) << 16) | ((spirv[3] & 0xFF) << 24);
            assertEquals(0x07230203, magic, "SPIR-V magic word, little-endian");
        }
        assertEquals(4, ShadowVertexCensus.INDEXED_VERTICES_PER_QUAD);
        assertEquals(6, ShadowVertexCensus.INDEXED_INDICES_PER_QUAD);
    }

    @Test
    void gpuShadowCullSampleClampsAndAccumulates() {
        long samplesBefore = ShadowVertexCensus.gpuShadowSamples();
        long sectionsBefore = ShadowVertexCensus.gpuShadowSectionsTotal();
        ShadowVertexCensus.noteGpuShadowCullSample(100, 40L, 12L, 900L);
        assertEquals(samplesBefore + 1, ShadowVertexCensus.gpuShadowSamples());
        assertEquals(100, ShadowVertexCensus.lastGpuShadowResidentSections());
        assertEquals(40L, ShadowVertexCensus.lastGpuShadowSections());
        assertEquals(sectionsBefore + 40L, ShadowVertexCensus.gpuShadowSectionsTotal());
        // Negative readback values clamp to zero instead of corrupting totals.
        ShadowVertexCensus.noteGpuShadowCullSample(-5, -1L, -2L, -3L);
        assertEquals(0, ShadowVertexCensus.lastGpuShadowResidentSections());
        assertEquals(0L, ShadowVertexCensus.lastGpuShadowSections());
        assertEquals(sectionsBefore + 40L, ShadowVertexCensus.gpuShadowSectionsTotal());
    }

    @Test
    void measuredVsPerQuadDividesInvocationsByPrimitivePairs() {
        ShadowVertexCensus.noteMeasuredShadowPipelineStats(400L, 200L, 380L);
        assertEquals(400L, ShadowVertexCensus.lastMeasuredShadowIaVertices());
        assertEquals(380L, ShadowVertexCensus.lastMeasuredShadowVsInvocations());
        assertEquals(3.8, ShadowVertexCensus.measuredShadowVsPerQuad(), 1e-9);
        ShadowVertexCensus.noteMeasuredShadowPipelineStats(-1L, 0L, -1L);
        assertEquals(0.0, ShadowVertexCensus.measuredShadowVsPerQuad(), 0.0,
                "no primitives means no measured rate, not a divide-by-zero");
    }
}

package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contracts for the #1822 next30 seats (next25 census ranks 9, 10, 25, 26):
 * the remaining per-frame allocation shapes in the terrain bind / window
 * draw / LOD compose paths.
 *
 * <ul>
 *   <li>Rank 9 — {@code Lane1TerrainFrontend.pipelineFor} allocated a
 *       {@code PipelineKey} record per non-deduplicated terrain bind. The key
 *       is now a mutable class probed through one reusable lookup instance;
 *       a copy is allocated only on a cache miss (an actual pipeline
 *       creation).</li>
 *   <li>Rank 10 — {@code Lane1TerrainFrontend.recordPass} allocated a
 *       {@code ShellStream} per terrain pass. One reusable stream is re-armed
 *       by {@code reset(...)} per pass, with {@code boundProgram} reset so
 *       the bind dedupe never outlives the pass.</li>
 *   <li>Rank 25 — {@code PackFrameExecutor.bindWindowDrawSets} boxed the
 *       draw texture into a {@code ResolvedTexture} record per material-set
 *       cache miss. {@code resolveMaterialWrites} / {@code imageWriteInto}
 *       now carry the two longs primitively on that path.</li>
 *   <li>Rank 26 — {@code PackFrameExecutor.runLodTier1Compose} allocated an
 *       anonymous {@code VulkanCommandStream} per compose call. The
 *       executor's reusable {@code LodComposeStream} replaces it.</li>
 * </ul>
 *
 * These seats are device-bound (Vulkan handles, command buffers), so the
 * contract is the allocation shape itself and the pins are structural, in
 * the style of {@code PackDescriptorZeroAllocContractTest}: the transformed
 * bodies must not reintroduce the per-call allocations, and the reuse
 * invariants (lookup never stored, boundProgram reset, primitive overloads
 * wired) must stay visible in the source.
 */
class Pack1822Next30ContractTest {

    private static final String ROOT = "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/";
    private static final String EXECUTOR = ROOT + "pack/PackFrameExecutor.java";
    private static final String LANE1 = ROOT + "terrain/lane1/Lane1TerrainFrontend.java";

    private static String read(String path) throws IOException {
        Path p = Paths.get(path);
        if (!Files.exists(p)) {
            p = Paths.get("..").resolve(path);
        }
        return Files.readString(p);
    }

    /** The body of the first method whose declaration contains {@code signature}. */
    private static String methodBody(String source, String signature) {
        int start = source.indexOf(signature);
        assertTrue(start >= 0, "method not found: " + signature);
        int brace = source.indexOf('{', start);
        int depth = 0;
        for (int i = brace; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}' && --depth == 0) {
                return source.substring(brace, i + 1);
            }
        }
        throw new AssertionError("unterminated method: " + signature);
    }

    // ------------------------------------------------------------ Rank 9

    @Test
    @DisplayName("rank 9: pipelineFor probes through the reusable lookup and copies only on a miss")
    void pipelineForUsesReusableLookupKey() throws IOException {
        String lane1 = read(LANE1);
        assertFalse(lane1.contains("private record PipelineKey"),
                "PipelineKey must not be a record again (a record forces a per-bind allocation)");
        assertTrue(lane1.contains("private final PipelineKey pipelineLookup"),
                "the reusable probe key stays a single frontend field");
        String body = methodBody(lane1, "private long pipelineFor(int colorFormat");
        assertTrue(body.contains("pipelineLookup.set(colorFormat, depthFormat, kindOrdinal, general, reversedDepth,")
                        && body.contains("noDynLight, effectiveBindMode)"),
                "pipelineFor re-arms the lookup with the bind's fields (q-facet-v040-2459"
                        + " added the cutout prepass bind mode as the seventh field)");
        assertTrue(body.contains("pipelines.get(pipelineLookup)"),
                "the cache probe goes through the reusable lookup");
        assertFalse(body.contains("new PipelineKey("),
                "pipelineFor itself allocates no key; the copy is taken from the lookup");
        assertTrue(body.contains("PipelineKey key = pipelineLookup.copy();"),
                "a stored copy is allocated only after the miss");
        assertTrue(body.indexOf("pipelines.get(pipelineLookup)") < body.indexOf("pipelineLookup.copy()"),
                "the copy is taken only on the miss path, after the probe");
    }

    // ------------------------------------------------------------ Rank 10

    @Test
    @DisplayName("rank 10: recordPass reuses the one ShellStream and reset() clears boundProgram")
    void recordPassReusesShellStream() throws IOException {
        String lane1 = read(LANE1);
        assertTrue(lane1.contains("private final ShellStream shellStream = new ShellStream();"),
                "the reusable shell stream stays a single frontend field");
        assertFalse(lane1.contains("new ShellStream(commandBuffer"),
                "no per-pass ShellStream allocation remains");
        String record = methodBody(lane1, "public synchronized void recordPass(");
        assertTrue(record.contains("shellStream.reset(commandBuffer, colorFormat, depthFormat, slot, kindOrdinal)"),
                "recordPass re-arms the reusable stream per pass");
        String reset = methodBody(lane1, "ShellStream reset(VkCommandBuffer commandBuffer");
        assertTrue(reset.contains("this.boundProgram = null;"),
                "reset must clear boundProgram: the bind dedupe never outlives the pass");
        assertTrue(reset.contains("this.commandBuffer = commandBuffer;")
                        && reset.contains("this.kindOrdinal = kindOrdinal;"),
                "reset re-arms every pass field, not a subset");
    }

    // ------------------------------------------------------------ Rank 25

    @Test
    @DisplayName("rank 25: the window-draw miss path carries the texture as two longs, no ResolvedTexture box")
    void windowDrawMissPathIsPrimitive() throws IOException {
        String executor = read(EXECUTOR);
        String body = methodBody(executor,
                "boolean bindWindowDrawSets(VkCommandBuffer cmd, MemoryStack stack,");
        assertEquals(-1, body.indexOf("new PackFrameEnvironment.ResolvedTexture("),
                "bindWindowDrawSets must not allocate a ResolvedTexture on the miss path");
        assertTrue(body.contains("resolveMaterialWrites(programName, env,"),
                "the miss path resolves material writes primitively");
        String primitive = methodBody(executor,
                "long drawImageView, long drawSampler, boolean hasDrawTexture) {");
        assertTrue(primitive.contains("resolvingProgramKey = programKey;")
                        || executor.contains("resolvingProgramKey = programKey;"),
                "the primitive resolve keeps the K-12 program-key pin");
        String imageWrite = methodBody(executor,
                "PackFrameEnvironment env, long drawImageView, long drawSampler, boolean hasDrawTexture,");
        assertTrue(imageWrite.contains("hasDrawTexture && name != null"),
                "the primitive imageWriteInto keeps the atlas-draw-texture branch");
        assertFalse(imageWrite.contains("drawTexture"),
                "the primitive imageWriteInto body reads no ResolvedTexture");
    }

    // ------------------------------------------------------------ Rank 26

    @Test
    @DisplayName("rank 26: runLodTier1Compose reuses LodComposeStream instead of an anonymous stream")
    void lodComposeStreamIsReused() throws IOException {
        String executor = read(EXECUTOR);
        assertTrue(executor.contains("private final LodComposeStream lodComposeStream = new LodComposeStream();"),
                "the reusable compose stream stays a single executor field");
        String body = methodBody(executor, "private void runLodTier1Compose(VkCommandBuffer cmd,");
        assertFalse(body.contains("new VulkanCommandStream()"),
                "no anonymous VulkanCommandStream allocation remains in the compose path");
        assertTrue(body.contains("lodComposeStream.reset(cmd.address(), seatFrameSlot, seatFrameId)"),
                "the compose stream is re-armed with the call's buffer and seat");
        assertTrue(body.contains("driver.recordPackComposePass("),
                "the compose pass still records through the reused stream");
    }
}

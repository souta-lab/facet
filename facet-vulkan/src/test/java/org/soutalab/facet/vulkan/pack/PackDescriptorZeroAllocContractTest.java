package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for Track 1 (Descriptor & PackFrameExecutor zero-allocation):
 * <ol>
 *   <li>U-2 ping-pong read-side bitmask / overflow state hash (no monotonic cache busting).</li>
 *   <li>Bit-packed {@link PackTextures#samplerKey(boolean, boolean, boolean, boolean)} bijection.</li>
 *   <li>{@link PackDescriptorManager#shouldResetWindowPool} generation-guarded persistent cache
 *       (Audit X8 invalidation on imageView/sampler retirement, steady-state reuse).</li>
 *   <li>Zero-allocation fast paths in {@code PackFrameExecutor}, {@code PackAttachments}, and
 *       {@code PackDescriptorManager}.</li>
 * </ol>
 * The source-level pins are structural (allocation shape itself is the contract
 * for those device-bound seats, per AGENTS.md); the pure decisions are executed
 * directly, including exhaustive sweeps below.
 */
class PackDescriptorZeroAllocContractTest {

    private static final String ROOT = "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/";
    private static final String EXECUTOR = ROOT + "pack/PackFrameExecutor.java";
    private static final String ATTACHMENTS = ROOT + "pack/PackAttachments.java";
    private static final String DESCRIPTORS = ROOT + "pack/PackDescriptorManager.java";
    private static final String TEXTURES = ROOT + "pack/PackTextures.java";
    private static final String GL_TEXTURE = ROOT + "VulkanGlTexture.java";
    private static final String REGISTRY = ROOT + "VulkanTextureRegistry.java";

    // ------------------------------------------------------------ PingPongState

    @Test
    @DisplayName("PingPongState (<=64 targets): double flip restores exact state for U-2 cache hit")
    void pingPongStateBitmaskRoundTrips() {
        PackAttachments.PingPongState state = new PackAttachments.PingPongState();
        int b0 = state.register();
        int b1 = state.register();
        int b63 = -1;
        for (int i = 2; i < 64; i++) {
            b63 = state.register();
        }
        assertEquals(0, b0);
        assertEquals(1, b1);
        assertEquals(63, b63);
        assertEquals(0L, state.stateHash());

        state.toggle(b0);
        long afterB0 = state.stateHash();
        assertEquals(1L, afterB0);

        state.toggle(b1);
        long afterB0B1 = state.stateHash();
        assertEquals(3L, afterB0B1);
        assertNotEquals(afterB0, afterB0B1);

        state.toggle(b63);
        assertEquals(3L | (1L << 63), state.stateHash());

        // Second flip of every target returns to the exact initial mask (U-2 cache hit).
        state.toggle(b0);
        state.toggle(b1);
        state.toggle(b63);
        assertEquals(0L, state.stateHash());

        // Non-ping-pong sentinel (-1) is a no-op.
        state.toggle(-1);
        assertEquals(0L, state.stateHash());

        // Reset clears arbitrary flipped state.
        state.toggle(b1);
        assertNotEquals(0L, state.stateHash());
        state.reset();
        assertEquals(0L, state.stateHash());
    }

    @Test
    @DisplayName("PingPongState (>64 targets): overflow words distinguish bits and round-trip cleanly")
    void pingPongStateOverflowRoundTrips() {
        PackAttachments.PingPongState state = new PackAttachments.PingPongState();
        int[] bits = new int[72];
        for (int i = 0; i < bits.length; i++) {
            bits[i] = state.register();
        }
        long initial = state.stateHash();

        state.toggle(bits[0]);
        long afterLow = state.stateHash();
        assertNotEquals(initial, afterLow);

        state.toggle(bits[64]);
        long afterHigh64 = state.stateHash();
        assertNotEquals(afterLow, afterHigh64);

        state.toggle(bits[71]);
        long afterHigh71 = state.stateHash();
        assertNotEquals(afterHigh64, afterHigh71);

        state.toggle(bits[71]);
        assertEquals(afterHigh64, state.stateHash());
        state.toggle(bits[64]);
        assertEquals(afterLow, state.stateHash());
        state.toggle(bits[0]);
        assertEquals(initial, state.stateHash());

        state.toggle(bits[65]);
        assertNotEquals(initial, state.stateHash());
        state.reset();
        assertEquals(initial, state.stateHash());
    }

    // ------------------------------------------------------------ PackTextures samplerKey

    @Test
    @DisplayName("PackTextures.samplerKey maps all 16 boolean combinations bijectively to 0..15")
    void samplerKeyIsBijective() {
        Set<Integer> seen = new HashSet<>();
        for (boolean blur : new boolean[]{false, true}) {
            for (boolean clamp : new boolean[]{false, true}) {
                for (boolean cmp : new boolean[]{false, true}) {
                    for (boolean mip : new boolean[]{false, true}) {
                        int key = PackTextures.samplerKey(blur, clamp, cmp, mip);
                        assertTrue(key >= 0 && key < 16, "key out of range: " + key);
                        assertTrue(seen.add(key), "duplicate sampler key: " + key);
                    }
                }
            }
        }
        assertEquals(16, seen.size());
    }

    // ------------------------------------------------------------ Material Set pool reset guard

    @Test
    @DisplayName("Window pool stays persistent in steady state and resets on retire generation, growth, or saturation")
    void windowPoolResetPolicy() {
        // Steady-state: same generation, sufficient capacity, cached + demand fits -> NO reset.
        assertFalse(PackDescriptorManager.shouldResetWindowPool(5L, 5L, 8192, 8192, 64, 512));

        // Audit X8: any imageView/sampler retirement bumps generation -> MUST reset.
        assertTrue(PackDescriptorManager.shouldResetWindowPool(5L, 6L, 8192, 8192, 64, 512));

        // Demand outgrew current capacity -> MUST reset/recreate.
        assertTrue(PackDescriptorManager.shouldResetWindowPool(5L, 5L, 8192, 16384, 64, 9000));

        // Accumulated cached entries + worst-case frame demand would exceed pool cap -> MUST reset.
        assertTrue(PackDescriptorManager.shouldResetWindowPool(5L, 5L, 8192, 8192, 7800, 500));

        // Exact boundary fits without reset.
        assertFalse(PackDescriptorManager.shouldResetWindowPool(5L, 5L, 8192, 8192, 7692, 500));
    }

    // ------------------------------------------------------------ Source-level wiring pins

    @Test
    @DisplayName("U-2 resolutionStamp uses pingPongStateHash instead of monotonic attachmentVersion")
    void resolutionStampUsesPingPongStateHash() throws IOException {
        String body = methodBody(read(EXECUTOR), "private long resolutionStamp(");
        assertTrue(body.contains("attachments.resizeGeneration()"),
                "resolutionStamp keeps resizeGeneration");
        assertTrue(body.contains("attachments.pingPongStateHashMasked("),
                "resolutionStamp folds pingPongStateHash (C-11 masked variant)");
        assertFalse(body.contains("attachments.attachmentVersion()"),
                "monotonic attachmentVersion must not bust U-2 cache on every flip");
    }

    @Test
    @DisplayName("bindWindowDrawSets probes cachedMaterialSet before ResolvedTexture / resolveMaterialWrites")
    void bindWindowDrawSetsUsesFastPath() throws IOException {
        String body = methodBody(read(EXECUTOR),
                "boolean bindWindowDrawSets(VkCommandBuffer cmd, MemoryStack stack,");
        int probe = body.indexOf("descriptors.cachedMaterialSet(programName, textureView, textureSampler)");
        int alloc = body.indexOf("new PackFrameEnvironment.ResolvedTexture(");
        int resolve = body.indexOf("resolveMaterialWrites(");
        assertTrue(probe >= 0 && alloc > probe && resolve > probe,
                "cachedMaterialSet fast path runs ahead of ResolvedTexture allocation and resolveMaterialWrites");
    }

    @Test
    @DisplayName("PackAttachments pre-caches distinctTargets array instead of allocating LinkedHashSet per frame")
    void distinctTargetsIsCachedArray() throws IOException {
        String body = methodBody(read(ATTACHMENTS), "private Target[] distinctTargets()");
        assertFalse(body.contains("new LinkedHashSet"),
                "distinctTargets must return the pre-allocated array");
    }

    @Test
    @DisplayName("Stage timing spans use per-slot parallel arrays without String split or List.copyOf")
    void stageTimingUsesParallelArrays() throws IOException {
        String record = methodBody(read(EXECUTOR), "private void recordStageSpan(");
        assertTrue(record.contains("pendingSpanNames["));
        assertFalse(record.contains("\\n"));

        String readback = methodBody(read(EXECUTOR), "private void readBackTimings(");
        assertTrue(readback.contains("pendingSpanNames[slot]"));
        assertFalse(readback.contains(".split("));
        assertFalse(readback.contains("Integer.parseInt("));
    }

    @Test
    @DisplayName("executeFrame calls windows.bind once and caches PackDirectives in constructor")
    void executeFrameSingleBindAndCachedDirectives() throws IOException {
        String exec = methodBody(read(EXECUTOR), "public boolean executeFrame(");
        int first = exec.indexOf("windows.bind(");
        assertTrue(first >= 0, "executeFrame binds Lane 2 windows");
        assertEquals(-1, exec.indexOf("windows.bind(", first + 1),
                "executeFrame must bind Lane 2 windows in a single call");
        assertFalse(exec.contains("getProgramSet("),
                "PackDirectives must be cached in constructor, not queried per frame");
    }

    @Test
    @DisplayName("Audit X8: imageView/sampler retirement bumps VulkanContext.noteImageViewRetired()")
    void imageViewRetireGenerationWired() throws IOException {
        String glTexture = read(GL_TEXTURE);
        assertTrue(glTexture.contains("noteImageViewRetired(retiredSampler)")
                        && glTexture.contains("noteImageViewRetired(retiredView)"),
                "H3: the GL texture's destruction sites record their retirements"
                        + " with the handle (the overload bumps the generation too)");
        assertTrue(read(REGISTRY).contains("noteImageViewRetired()"));
        assertTrue(read(ATTACHMENTS).contains("noteImageViewRetired()"));
        assertTrue(read(TEXTURES).contains("noteImageViewRetired()"));
        assertTrue(read(DESCRIPTORS).contains("context.imageViewRetireGeneration()"));
    }

    // ------------------------------------------------------------ helpers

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
        throw new IllegalStateException("repo file not found: " + repoRelative);
    }

    @Test
    @DisplayName("samplerKey packs each flag into its own bit position")
    void samplerKeyBitPositions() {
        assertEquals(0, PackTextures.samplerKey(false, false, false, false));
        assertEquals(1, PackTextures.samplerKey(true, false, false, false), "blur is bit 0");
        assertEquals(2, PackTextures.samplerKey(false, true, false, false), "clamp is bit 1");
        assertEquals(4, PackTextures.samplerKey(false, false, true, false), "comparison is bit 2");
        assertEquals(8, PackTextures.samplerKey(false, false, false, true), "mip chain is bit 3");
        assertEquals(15, PackTextures.samplerKey(true, true, true, true));
        for (int bits = 0; bits < 16; bits++) {
            assertEquals(bits, PackTextures.samplerKey(
                    (bits & 1) != 0, (bits & 2) != 0, (bits & 4) != 0, (bits & 8) != 0),
                    "the key is the flags read as a 4-bit number");
        }
    }

    @Test
    @DisplayName("shouldResetWindowPool matches its three-condition oracle across the grid")
    void windowPoolResetOracleSweep() {
        for (long cachedGen : new long[]{0L, 5L}) {
            for (long currentGen : new long[]{0L, 5L, 6L}) {
                for (int capacity : new int[]{0, 64, 8192}) {
                    for (int required : new int[]{0, 64, 8192, 16384}) {
                        for (int cached : new int[]{0, 64, 7800}) {
                            for (int demand : new int[]{-10, 0, 500, 9000}) {
                                boolean expected = cachedGen != currentGen
                                        || capacity < required
                                        || (long) cached + Math.max(0, demand) > capacity;
                                assertEquals(expected, PackDescriptorManager.shouldResetWindowPool(
                                        cachedGen, currentGen, capacity, required, cached, demand),
                                        "gen " + cachedGen + "->" + currentGen + " cap " + capacity
                                                + " req " + required + " cached " + cached
                                                + " demand " + demand);
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    @DisplayName("PingPongState bits are independent and reset keeps registrations")
    void pingPongBitsIndependentAndResetKeepsRegistrations() {
        PackAttachments.PingPongState state = new PackAttachments.PingPongState();
        int[] bits = new int[130];
        for (int i = 0; i < bits.length; i++) {
            bits[i] = state.register();
            assertEquals(i, bits[i], "registration hands out sequential bits");
        }
        long initial = state.stateHash();
        // Each single flip changes the hash; flipping back restores it exactly,
        // across the low word and both overflow words.
        for (int bit : new int[]{0, 31, 63, 64, 95, 127, 128, 129}) {
            state.toggle(bits[bit]);
            assertNotEquals(initial, state.stateHash(), "bit " + bit + " moves the hash");
            state.toggle(bits[bit]);
            assertEquals(initial, state.stateHash(), "bit " + bit + " round-trips");
        }
        state.toggle(bits[129]);
        state.reset();
        assertEquals(initial, state.stateHash());
        assertEquals(130, state.register(), "reset clears flips, not registrations");
        state.toggle(-1);
        state.toggle(Integer.MIN_VALUE);
        assertEquals(initial, state.stateHash(), "negative sentinels are no-ops");
    }
}

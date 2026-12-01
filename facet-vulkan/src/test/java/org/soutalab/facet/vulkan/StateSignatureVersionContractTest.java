package org.soutalab.facet.vulkan;

import org.soutalab.facet.vulkan.lane2.Lane2ImmediateState;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The version contract the per-offer state-signature cache depends on, checked input by input.
 * <p>
 * {@code Lane2ImmediateRecorder.facet$stateSignature} reads twenty-one inputs on every offer and now skips the
 * capture when three versions are the ones the cached signature was taken under:
 * {@link Lane2ImmediateState#stateVersion()} (the wrapper's own fields plus the raster mirror),
 * {@link NativeTextureEnvironment#version()} (the two environment parameters) and the window-target bit. That is only
 * exact if every input is owned by one of those versions. A setter that moved an input without moving its version
 * would make the cache serve a stale signature, and a stale signature is a wrong pipeline - a wrong picture, not a
 * slow frame - so the contract is enumerated here rather than trusted from the comment on {@code stateVersion}.
 * <p>
 * The test is deliberately one assertion per signature slot, named by the slot: when a future setter forgets its bump,
 * the failure names the input instead of saying "the signature moved".
 * <p>
 * The window-target bit is not a version: the cache keys it directly, because the registry's identity is the value
 * itself and there is nothing cheaper to compare it against.
 */
class StateSignatureVersionContractTest {

    /** The wrapper's own fields and the raster mirror, through the one number the cache compares. */
    @Test
    void everyWrapperAndRasterInputMovesTheStateVersion() {
        Lane2ImmediateState state = new Lane2ImmediateState();

        // SIGNATURE_BLEND
        long before = state.stateVersion();
        state.blendEnabled(!state.blendEnabled());
        assertMoved("blend enable", before, state.stateVersion());

        // SIGNATURE_SRC_RGB / DST_RGB / SRC_ALPHA / DST_ALPHA
        before = state.stateVersion();
        state.blendFunc(Lane2ImmediateState.BLEND_ONE, Lane2ImmediateState.BLEND_ZERO,
                Lane2ImmediateState.BLEND_DST_COLOR, Lane2ImmediateState.BLEND_SRC_COLOR);
        assertMoved("blend factors", before, state.stateVersion());

        // SIGNATURE_EQ_RGB / EQ_ALPHA
        before = state.stateVersion();
        state.blendEquation(Lane2ImmediateState.BLEND_FUNC_SUBTRACT, Lane2ImmediateState.BLEND_FUNC_REVERSE_SUBTRACT);
        assertMoved("blend equations", before, state.stateVersion());

        // SIGNATURE_COLOR_MASK
        before = state.stateVersion();
        state.colorMask(0x7);
        assertMoved("colour mask", before, state.stateVersion());

        // SIGNATURE_ALPHA_TEST
        before = state.stateVersion();
        state.alphaTestEnabled(!state.alphaTestEnabled());
        assertMoved("alpha test enable", before, state.stateVersion());

        // SIGNATURE_ALPHA_REF
        before = state.stateVersion();
        state.alphaFuncReference(0.25f);
        assertMoved("alpha reference", before, state.stateVersion());

        // SIGNATURE_ALPHA_FUNC
        before = state.stateVersion();
        state.alphaFunc(0x0201, 0.25f);
        assertMoved("alpha function", before, state.stateVersion());

        // SIGNATURE_CULL
        before = state.stateVersion();
        state.cullEnabled(!state.cullEnabled());
        assertMoved("cull enable", before, state.stateVersion());

        // SIGNATURE_CULL_FACE
        before = state.stateVersion();
        state.cullFace(Lane2ImmediateState.CULL_FRONT);
        assertMoved("culled face", before, state.stateVersion());

        // SIGNATURE_FRONT_FACE
        before = state.stateVersion();
        state.frontFace(0x0900);
        assertMoved("front face", before, state.stateVersion());

        // SIGNATURE_DEPTH_TEST
        before = state.stateVersion();
        state.depthTestEnabled(!state.depthTestEnabled());
        assertMoved("depth test enable", before, state.stateVersion());

        // SIGNATURE_DEPTH_WRITE
        before = state.stateVersion();
        state.depthMask(!state.depthMask());
        assertMoved("depth write", before, state.stateVersion());

        // SIGNATURE_DEPTH_FUNC (the value must differ from the GL_LESS initial, R-136)
        before = state.stateVersion();
        state.depthFunc(0x0203);
        assertMoved("depth function", before, state.stateVersion());

        // SIGNATURE_LIGHTING
        before = state.stateVersion();
        state.lightingEnabled(!state.lightingEnabled());
        assertMoved("lighting enable", before, state.stateVersion());
    }

    /**
     * The two environment parameters, through the environment's own version.
     * <p>
     * {@code unitParameter} answers a default for an unset pname, so the test sets a value that differs from the
     * default and then a second one: both have to move the version, because the cache cannot tell a write that
     * changed the answer from one that did not.
     */
    @Test
    void everyEnvironmentInputMovesTheEnvironmentVersion() {
        NativeTextureEnvironment environment = new NativeTextureEnvironment(
                new NativeTextureBindings(new NativeRasterState()), new NativeRasterState());

        // SIGNATURE_ENV_MODE
        long before = environment.version();
        environment.parameter(NativeTextureEnvironment.TARGET, NativeTextureEnvironment.MODE,
                NativeTextureEnvironment.REPLACE);
        assertMoved("environment mode", before, environment.version());

        // SIGNATURE_ENV_RGB
        before = environment.version();
        environment.parameter(NativeTextureEnvironment.TARGET, NativeTextureEnvironment.RGB,
                NativeTextureEnvironment.CONSTANT);
        assertMoved("environment rgb", before, environment.version());

        // A write of the value already held does not move the version, and that is still exact: the parameter's answer
        // did not change, so the signature it feeds did not either. The direction that would be unsafe is the other
        // one - a changed value that leaves the version alone - and the two assertions above cover it.
        before = environment.version();
        environment.parameter(NativeTextureEnvironment.TARGET, NativeTextureEnvironment.RGB,
                NativeTextureEnvironment.CONSTANT);
        assertEquals(before, environment.version(), "an unchanged parameter must not move the version");
    }

    /**
     * The cache predicate itself: a hit needs all three keys, and any one of them moving is a miss.
     * <p>
     * This is the arithmetic half of the change, exercised without a device. It cannot prove the capture is skipped -
     * only a leg's hit counter can - but it does prove the predicate cannot answer "hit" for a signature taken under a
     * different version, which is the failure that would be a wrong pipeline.
     */
    @Test
    void theCacheHitsOnlyWhenAllThreeKeysAreUnchanged() {
        assertTrue(Lane2ImmediateRecorder.facet$signatureCacheHit(7L, 3L, 1, 7L, 3L, 1));
        assertFalse(Lane2ImmediateRecorder.facet$signatureCacheHit(8L, 3L, 1, 7L, 3L, 1), "state version moved");
        assertFalse(Lane2ImmediateRecorder.facet$signatureCacheHit(7L, 4L, 1, 7L, 3L, 1), "environment moved");
        assertFalse(Lane2ImmediateRecorder.facet$signatureCacheHit(7L, 3L, 0, 7L, 3L, 1), "window target moved");
        // The initial cache is "no signature yet": -1 for both versions and -1 for the target, which no live version
        // can equal because both counters start at zero and only increase.
        assertFalse(Lane2ImmediateRecorder.facet$signatureCacheHit(0L, 0L, 0, -1L, -1L, -1));
    }

    private static void assertMoved(String input, long before, long after) {
        assertTrue(after > before, input + " did not move its version (" + before + " -> " + after
                + "); the signature cache would serve a stale signature for it");
    }

    /**
     * The offer key cache's predicate: a hit needs the three versions <em>and</em> the layout id, and any one of them
     * moving is a miss.
     * <p>
     * The key is {@code facet$stateKey(formatId, state)}, a hash of the layout id and the sixteen mapped integers,
     * and the mapping is a pure function of the signature. So the key is a pure function of the three versions and the
     * id, and this predicate is the whole of the cache's correctness: a hit that was not exact would serve a key the
     * capture would not have produced, which is a wrong pipeline rather than a slow frame. The layout id is a fourth
     * key here because the same state under two layouts is two different keys - the signature cache does not carry it
     * and would answer "hit" for both.
     * <p>
     * The id is in the key because it was measured: legs {@code r59a-us} (four keys) and {@code r59b-us} (three keys)
     * put {@code offCapture} at 17.8 us against 18.4 us a frame, so the hash the three-key form pays on every offer
     * costs more than the extra hits it buys. The assertion below is what keeps the fourth key from being dropped
     * again on the argument that it "only" costs hit rate.
     */
    @Test
    void theKeyCacheHitsOnlyWhenAllFourKeysAreUnchanged() {
        assertTrue(Lane2ImmediateRecorder.facet$stateKeyCacheHit(7L, 3L, 1, 2, 7L, 3L, 1, 2, true));
        assertFalse(Lane2ImmediateRecorder.facet$stateKeyCacheHit(8L, 3L, 1, 2, 7L, 3L, 1, 2, true),
                "state version moved");
        assertFalse(Lane2ImmediateRecorder.facet$stateKeyCacheHit(7L, 4L, 1, 2, 7L, 3L, 1, 2, true),
                "environment moved");
        assertFalse(Lane2ImmediateRecorder.facet$stateKeyCacheHit(7L, 3L, 0, 2, 7L, 3L, 1, 2, true),
                "window target moved");
        assertFalse(Lane2ImmediateRecorder.facet$stateKeyCacheHit(7L, 3L, 1, 6, 7L, 3L, 1, 2, true),
                "layout id moved");
        // The initial cache is invalid rather than "taken under -1": a live key can legitimately be (0, 0, 0, 0) on the
        // first offer of a session, so the flag is what says "nothing cached yet".
        assertFalse(Lane2ImmediateRecorder.facet$stateKeyCacheHit(0L, 0L, 0, 0, -1L, -1L, -1, -1, false));
    }

    /**
     * The cache is one slot per layout id, so a format switch cannot evict the entry that would have answered.
     * <p>
     * The cache used to be a single entry and the layout id is part of the key, so the two facts together meant a
     * format switch always missed: the entry that could have answered was the one the previous offer overwrote. The
     * merge census puts format alternation at 63% of the group opens on the shipped profile, which is the same
     * statement about the offer stream - consecutive offers frequently carry different ids - so the single entry was
     * thrashing on exactly the pattern the census measured.
     * <p>
     * The assertion is the one that decides whether this is a fix or a rename: the two ids the census names as the
     * dominant alternation (2 and 6, 52% of the format splits) must land in different slots. The second half checks
     * that every mapped layout gets its own slot, so no pair of ids the table can produce collides.
     */
    @Test
    void theKeyCacheGivesEachLayoutItsOwnSlot() {
        assertNotEquals(Lane2ImmediateRecorder.facet$offerKeyCacheSlot(2),
                Lane2ImmediateRecorder.facet$offerKeyCacheSlot(6),
                "the dominant format alternation must not share a slot");
        java.util.Set<Integer> slots = new java.util.HashSet<>();
        for (int id = 0; id < VulkanImmediateFormats.COUNT; id++) {
            assertTrue(slots.add(Lane2ImmediateRecorder.facet$offerKeyCacheSlot(id)),
                    "layout id " + id + " shares a slot with a lower id");
        }
        // The slot is a hint, not the identity: the id is stored in the slot and compared, so an id outside the table
        // may share a slot and can only miss more often, never answer for another layout.
        assertEquals(Lane2ImmediateRecorder.facet$offerKeyCacheSlot(2),
                Lane2ImmediateRecorder.facet$offerKeyCacheSlot(2 + 16));
    }

    /**
     * The key is a function of the layout id as well as the state: two layouts with the same state must not share a
     * key, or a group opened for one would take the other's pipeline.
     */
    @Test
    void theKeySeparatesLayoutsWithTheSameState() {
        int[] state = new int[16];
        state[0] = 1;
        state[3] = 1;
        state[5] = 1;
        long first = Lane2ImmediateRecorder.facet$stateKey(2, state);
        long second = Lane2ImmediateRecorder.facet$stateKey(6, state);
        assertTrue(first != second, "layouts 2 and 6 produced the same key: " + first);
        assertEquals(first, Lane2ImmediateRecorder.facet$stateKey(2, state.clone()),
                "the same layout and state must produce the same key");
    }

    /** The version is monotonic, which is what makes "unchanged" a safe answer for "the same signature". */
    @Test
    void theVersionNeverGoesBackwards() {
        Lane2ImmediateState state = new Lane2ImmediateState();
        long previous = state.stateVersion();
        for (int i = 0; i < 8; i++) {
            state.blendEnabled(i % 2 == 0);
            state.depthMask(i % 2 == 0);
            state.cullEnabled(i % 2 == 0);
            long now = state.stateVersion();
            assertTrue(now >= previous, "state version went backwards: " + previous + " -> " + now);
            previous = now;
        }
        assertEquals(previous, state.stateVersion());
    }

    /**
     * Value-keyed cache hits and real cache misses reuse the captured signature buffer without aliasing or losing
     * materialized state updates.
     */
    @Test
    void offerStateKeyCacheHandlesValueHitsAndRealMissesWithoutAliasing() throws Exception {
        java.lang.reflect.Field uf = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        uf.setAccessible(true);
        sun.misc.Unsafe unsafe = (sun.misc.Unsafe) uf.get(null);
        Lane2ImmediateRecorder b = (Lane2ImmediateRecorder) unsafe.allocateInstance(Lane2ImmediateRecorder.class);
        Lane2GlStateForwarder forwarder =
                (Lane2GlStateForwarder) unsafe.allocateInstance(Lane2GlStateForwarder.class);
        setForwarderField(forwarder, "host", b);
        setBackendField(b, "glStateForwarder", forwarder);
        Lane2ImmediateState state = new Lane2ImmediateState();
        setBackendField(b, "immediateState", state);
        setBackendField(b, "targetRegistry", new RenderTargetRegistry());
        setBackendField(b, "immediateStatistics", new ImmediateStatistics());
        setBackendField(b, "colorMaskHistogram", new long[16]);
        setForwarderField(forwarder, "facet$signatureCache", new int[ModelReplayFastPath.SIGNATURE]);
        setForwarderField(forwarder, "facet$stateSignature", new int[ModelReplayFastPath.SIGNATURE]);
        int[] scratch = new int[16];
        setBackendField(b, "facet$stateScratch", scratch);
        setForwarderField(forwarder, "facet$keyCacheKeys", new long[16]);
        setForwarderField(forwarder, "facet$keyCacheStates", new long[16]);
        setForwarderField(forwarder, "facet$keyCacheEnvironments", new long[16]);
        setForwarderField(forwarder, "facet$keyCacheWindowTargets", new int[16]);
        setForwarderField(forwarder, "facet$keyCacheFormats", new int[16]);
        setForwarderField(forwarder, "facet$keyCacheValids", new boolean[16]);
        setForwarderField(forwarder, "facet$keyCacheSignatures", new int[16][ModelReplayFastPath.SIGNATURE]);

        // Initial miss with blend=false
        state.blendEnabled(false);
        long keyOff = b.facet$offerStateKey(2);
        assertEquals(0, scratch[0]);
        assertTrue(b.facet$stateKeyCacheSummary().startsWith("0/1["));

        // Exact repeat -> version hit
        assertEquals(keyOff, b.facet$offerStateKey(2));
        assertTrue(b.facet$stateKeyCacheSummary().startsWith("1/1["));

        // Real miss with blend=true -> must update key, scratch, and swapped slot signature
        state.blendEnabled(true);
        long keyOn = b.facet$offerStateKey(2);
        assertNotEquals(keyOff, keyOn);
        assertEquals(1, scratch[0]);
        assertTrue(b.facet$stateKeyCacheSummary().startsWith("1/2["));

        // Round-trip toggle (true -> false -> true): stateVersion moves, signature matches slot 2 -> value hit
        state.blendEnabled(false);
        state.blendEnabled(true);
        assertEquals(keyOn, b.facet$offerStateKey(2));
        assertTrue(b.facet$stateKeyCacheSummary().startsWith("2/2["), b.facet$stateKeyCacheSummary());
        assertTrue(b.facet$stateKeyCacheSummary().contains("valueHits=1"), b.facet$stateKeyCacheSummary());

        // Subsequent repeat with unchanged stateVersion -> version hit again
        assertEquals(keyOn, b.facet$offerStateKey(2));
        assertTrue(b.facet$stateKeyCacheSummary().startsWith("3/2["));
    }

    private static void setBackendField(Object target, String name, Object value) throws Exception {
        java.lang.reflect.Field field = Lane2ImmediateRecorder.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static void setForwarderField(Object target, String name, Object value) throws Exception {
        java.lang.reflect.Field field = Lane2GlStateForwarder.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}

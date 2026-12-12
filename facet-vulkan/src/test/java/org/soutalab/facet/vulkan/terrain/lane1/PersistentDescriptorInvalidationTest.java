package org.soutalab.facet.vulkan.terrain.lane1;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.jupiter.api.Test;

/**
 * The invalidation contract of Lane 1's persistent image-descriptor table
 * (final-form Step 7, NEON-FINALFORM-2026-12-08; contract TP-5): under the
 * {@code facet.vulkan.persistentDescriptors} probe a slot's terrain image
 * descriptors are rewritten exactly when the tuple they were written with
 * stops matching the live one.
 *
 * <p>The behavioural half pins the tuple comparison itself: an untouched
 * slot always writes; an identical tuple never does; and every component
 * is load-bearing - in particular the atlas sampler, whose recreation on a
 * mipmap-depth or anisotropy change (TP-5) must force the rewrite through
 * the tuple even though neither view moved. The source half pins the
 * wiring, because the record seat needs a live device: the probe is
 * default-off, {@code recordPass} consults the predicate under it, and the
 * legacy view-pair gate - including the sampler rebuild's boundViews
 * reset - stays in place for the off path. That wiring half is a structural
 * pin (the record seat needs a live device); the tuple predicate itself is
 * executed exhaustively below, per AGENTS.md.
 */
class PersistentDescriptorInvalidationTest {

    private static final String FRONTEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/"
                    + "Lane1TerrainFrontend.java";

    private static final long ATLAS_VIEW = 101L;
    private static final long LIGHTMAP_VIEW = 102L;
    private static final long ATLAS_SAMPLER = 201L;
    private static final long LIGHTMAP_SAMPLER = 202L;

    private static long[] writtenTuple() {
        return new long[]{ATLAS_VIEW, LIGHTMAP_VIEW, ATLAS_SAMPLER, LIGHTMAP_SAMPLER, 1L};
    }

    @Test
    void neverWrittenSlotAlwaysWrites() {
        assertTrue(Lane1TerrainFrontend.imageDescriptorRewriteNeeded(
                false, writtenTuple(), ATLAS_VIEW, LIGHTMAP_VIEW,
                ATLAS_SAMPLER, LIGHTMAP_SAMPLER, 1));
    }

    @Test
    void identicalTupleNeverRewrites() {
        assertFalse(Lane1TerrainFrontend.imageDescriptorRewriteNeeded(
                true, writtenTuple(), ATLAS_VIEW, LIGHTMAP_VIEW,
                ATLAS_SAMPLER, LIGHTMAP_SAMPLER, 1),
                "a steady-state frame must not re-issue vkUpdateDescriptorSets");
    }

    @Test
    void samplerRecreationForcesRewriteTp5() {
        assertTrue(Lane1TerrainFrontend.imageDescriptorRewriteNeeded(
                true, writtenTuple(), ATLAS_VIEW, LIGHTMAP_VIEW,
                ATLAS_SAMPLER + 1, LIGHTMAP_SAMPLER, 1),
                "a rebuilt atlas sampler (mip depth / anisotropy) invalidates the slot (TP-5)");
        assertTrue(Lane1TerrainFrontend.imageDescriptorRewriteNeeded(
                true, writtenTuple(), ATLAS_VIEW, LIGHTMAP_VIEW,
                ATLAS_SAMPLER, LIGHTMAP_SAMPLER + 1, 1),
                "a rebuilt lightmap sampler invalidates the slot");
    }

    @Test
    void viewSwapAndFamilyChangeForceRewrite() {
        assertTrue(Lane1TerrainFrontend.imageDescriptorRewriteNeeded(
                true, writtenTuple(), ATLAS_VIEW + 1, LIGHTMAP_VIEW,
                ATLAS_SAMPLER, LIGHTMAP_SAMPLER, 1));
        assertTrue(Lane1TerrainFrontend.imageDescriptorRewriteNeeded(
                true, writtenTuple(), ATLAS_VIEW, LIGHTMAP_VIEW + 1,
                ATLAS_SAMPLER, LIGHTMAP_SAMPLER, 1));
        assertTrue(Lane1TerrainFrontend.imageDescriptorRewriteNeeded(
                true, writtenTuple(), ATLAS_VIEW, LIGHTMAP_VIEW,
                ATLAS_SAMPLER, LIGHTMAP_SAMPLER, 2),
                "arming the capture family adds its sets to the write");
    }

    @Test
    void everyTupleComponentIsLoadBearingIndividually() {
        long[] base = {ATLAS_VIEW, LIGHTMAP_VIEW, ATLAS_SAMPLER, LIGHTMAP_SAMPLER, 1L};
        for (int component = 0; component < base.length; component++) {
            long[] live = base.clone();
            live[component] += 7L;
            assertTrue(Lane1TerrainFrontend.imageDescriptorRewriteNeeded(
                    true, base.clone(), live[0], live[1], live[2], live[3], (int) live[4]),
                    "component " + component + " moving alone must force the rewrite");
            assertFalse(Lane1TerrainFrontend.imageDescriptorRewriteNeeded(
                    true, base.clone(), base[0], base[1], base[2], base[3], (int) base[4]),
                    "the untouched tuple stays quiet (component " + component + " control)");
        }
    }

    @Test
    void zeroHandlesAreARealTupleNotAnUnwrittenSentinel() {
        long[] zeros = new long[5];
        assertFalse(Lane1TerrainFrontend.imageDescriptorRewriteNeeded(
                true, zeros, 0L, 0L, 0L, 0L, 0),
                "a written all-zero tuple matches itself; only the written flag gates the first write");
        assertTrue(Lane1TerrainFrontend.imageDescriptorRewriteNeeded(
                false, zeros, 0L, 0L, 0L, 0L, 0));
        assertTrue(Lane1TerrainFrontend.imageDescriptorRewriteNeeded(
                true, zeros.clone(), 0L, 0L, 0L, 0L, 1),
                "family count moving off zero still rewrites");
    }

    @Test
    void wiringKeepsTheProbeDefaultOnAndTheLegacyGateIntact() throws IOException {
        String source = read(FRONTEND);
        assertFalse(source.contains("probeBool(\"facet.vulkan.persistentDescriptors\")"),
                "the persistent table is gated by its own probe token, default on since Step 1");
        assertFalse(source.contains("probeBool(\"facet.vulkan.persistentDescriptors\")"),
                "the probe's default is the explicit on form, not the bare opt-in form");
        assertTrue(source.contains("imageDescriptorRewriteNeeded(imageTupleWritten[descriptorIndex]"),
                "recordPass consults the tuple predicate under the probe");
        assertTrue(source.contains(
                        "} else if (boundViews[descriptorIndex][0] != atlasView "
                                + "|| boundViews[descriptorIndex][1] != lightmapView) {"),
                "the off path keeps the legacy view-pair gate, unchanged");
        String sampler = methodBody(source, "private void ensureAtlasSampler(");
        assertTrue(sampler.contains("views[0] = 0L"),
                "the sampler rebuild still resets boundViews for the legacy gate (TP-5)");
    }

    @Test
    void everyLayerAndFrameSlotOwnsItsImageBindings() {
        java.util.Set<Integer> indices = new java.util.HashSet<>();
        for (int slot = 0; slot < 3; slot++) {
            for (int kind = 0; kind < 3; kind++) {
                assertTrue(indices.add(Lane1TerrainFrontend.imageDescriptorIndex(slot, kind)));
            }
        }
    }

    // ------------------------------------------------------------ source helpers

    private static String read(String repoRelative) throws IOException {
        Path path = Paths.get(repoRelative);
        for (int i = 0; i < 6 && !Files.exists(path); i++) {
            path = Paths.get("..").resolve(path);
        }
        assertTrue(Files.exists(path), "missing source file: " + repoRelative);
        return Files.readString(path);
    }

    /** The body of the first method whose declaration starts with {@code signaturePrefix}. */
    private static String methodBody(String source, String signaturePrefix) {
        int start = source.indexOf(signaturePrefix);
        assertTrue(start >= 0, "method not found: " + signaturePrefix);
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
        throw new AssertionError("unterminated method: " + signaturePrefix);
    }
}

package org.soutalab.facet.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.jupiter.api.Test;

/**
 * The sampler materialization contract of the production sink
 * {@link VulkanDirectGlSink} (glprobe residual hunt 2026-11-30, item (b), third
 * layer): a sampler name whose pixels only the capture store holds must be
 * supplied before it is refused.
 * <p>
 * The sink resolved sampler names through the registry's non-creating lookup
 * only. That is the right answer for the sink's own texture records, but a
 * guest texture uploaded through raw GL calls announces no image and is
 * materialized by no Lane 2 lookup when only converter draws sample it - so
 * every such draw refused with SAMPLER_UNBOUND even though the captured upload
 * was sitting in the store. (With the bind and enable gates open, this was the
 * layer that would have turned the glprobe checker family's white quad into a
 * missing quad.) The registry's creating lookup is the supply: it fills the
 * mirror from the captured upload, and a name with nothing behind it still
 * answers null there.
 * <p>
 * This is a source contract in the idiom of
 * {@link DirectGlMainTargetBracketContractTest}: it pins the order inside
 * {@code resolveSamplers} - non-creating lookup first, the liveness gate, the
 * creating lookup as the fallback, and only then the refusal - because the
 * behavioural half needs a live device and belongs to the confirmation leg
 * (the glprobe reshoot reading the checker family as a checkerboard).
 * <p>
 * Execution half: the registry answers the seat keys off are driven directly
 * below - the non-creating lookup returns the held mirror and creates
 * nothing for an unknown name, and the creating lookup refuses name 0. The
 * source pins are the structural remainder per AGENTS.md: the order inside
 * {@code resolveSamplers} is code shape behind a live device.
 */
class DirectGlSamplerMaterializeContractTest {

    private static final String SINK_SOURCE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDirectGlSink.java";

    @Test
    void resolveSamplersMaterializesBeforeRefusing() throws IOException {
        String body = methodBody(sinkSource(),
                "private ResolvedSampler[] resolveSamplers(", "private long allocateSamplerSet");
        int existing = body.indexOf("this.textures.existing((int) id)");
        assertTrue(existing >= 0, "the non-creating lookup stays the first answer");
        int gate = body.indexOf("facet$isLive(texture)", existing);
        assertTrue(gate > existing, "the first answer is liveness-gated before any fallback");
        int creating = body.indexOf("this.textures.get((int) id)", gate);
        assertTrue(creating > gate,
                "a not-live first answer falls back to the registry's creating lookup,"
                        + " which fills the mirror from the captured upload");
        int refusal = body.indexOf("refuseDraw(SAMPLER_UNBOUND", creating);
        assertTrue(refusal > creating,
                "the SAMPLER_UNBOUND refusal comes only after the materialization attempt");
    }

    @Test
    void creatingLookupIsConfinedToTheSamplerSeat() throws IOException {
        String source = sinkSource();
        int occurrences = source.split("this\\.textures\\.get\\(\\(int\\)", -1).length - 1;
        assertTrue(occurrences == 1,
                "the creating lookup is used only for guest sampler names; the sink's own"
                        + " texture records keep answering through the non-creating lookup");
    }

    @Test
    void theNonCreatingLookupAnswersTheHeldMirrorAndCreatesNothing() throws Exception {
        VulkanTextureRegistry registry = shellRegistry();
        assertNull(registry.existing(4242),
                "an unknown name has no mirror for the non-creating lookup to answer");
        assertEquals(0, entriesOf(registry).size(),
                "the non-creating lookup must not materialize an entry as a side effect");

        VulkanGlTexture mirror = TestInstances.allocate(VulkanGlTexture.class);
        entriesOf(registry).put(4242, newEntry(4242, mirror));
        assertSame(mirror, registry.existing(4242),
                "a held mirror is the non-creating lookup's first answer");
        assertNull(registry.existing(4243), "a neighbouring unknown name still answers null");
        assertEquals(1, entriesOf(registry).size(),
                "answering held and unknown names alike creates nothing");
    }

    @Test
    void theCreatingLookupRefusesNameZero() throws Exception {
        VulkanTextureRegistry registry = shellRegistry();
        assertNull(registry.get(0, true),
                "name 0 is no texture: the creating lookup answers null, so the seat refuses");
        assertNull(registry.get(0, false), "the refusal does not depend on the filter form");
        assertEquals(0, entriesOf(registry).size(),
                "refusing name 0 materializes nothing");
    }

    // A registry shell with only the entry table installed: existing() and the
    // name-0 refusal read nothing else, and no device exists in this JVM.
    private static VulkanTextureRegistry shellRegistry() throws Exception {
        VulkanTextureRegistry registry = TestInstances.allocate(VulkanTextureRegistry.class);
        var entries = VulkanTextureRegistry.class.getDeclaredField("entries");
        entries.setAccessible(true);
        entries.set(registry,
                new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<Object>());
        return registry;
    }

    @SuppressWarnings("unchecked")
    private static it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<Object> entriesOf(
            VulkanTextureRegistry registry) throws Exception {
        var entries = VulkanTextureRegistry.class.getDeclaredField("entries");
        entries.setAccessible(true);
        return (it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<Object>) entries.get(registry);
    }

    private static Object newEntry(int glId, VulkanGlTexture texture) throws Exception {
        Class<?> entryClass = Class.forName(
                "org.soutalab.facet.vulkan.VulkanTextureRegistry$Entry");
        var constructor = entryClass.getDeclaredConstructor(
                int.class, int.class, int.class, VulkanGlTexture.class, int.class);
        constructor.setAccessible(true);
        return constructor.newInstance(glId, 16, 16, texture, 1);
    }

    // ------------------------------------------------------------ source access

    private static String sinkSource() throws IOException {
        return Files.readString(findRepoFile(SINK_SOURCE));
    }

    private static String methodBody(String source, String declaration, String nextMember) {
        int start = source.indexOf(declaration);
        assertTrue(start >= 0, "declaration present: " + declaration);
        int end = source.indexOf(nextMember, start);
        assertTrue(end > start, "next member present after " + declaration + ": " + nextMember);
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
        throw new IllegalStateException("cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }
}

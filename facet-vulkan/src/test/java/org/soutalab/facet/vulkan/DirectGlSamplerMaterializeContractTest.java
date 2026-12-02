package org.soutalab.facet.vulkan;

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

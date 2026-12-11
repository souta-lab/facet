package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BH-32's Lane 1 contract: the terrain atlas samplers follow the bound atlas's
 * anisotropy the way they already follow its chain depth. The value is the atlas
 * mirror's resolved answer for the recorded {@code GL_TEXTURE_MAX_ANISOTROPY_EXT}
 * request ({@code VulkanGlTexture.effectiveAnisotropy()}), handed to
 * {@code recordPass} beside the reach on every pass; a sampler whose built value
 * differs is rebuilt through the same retire-and-invalidate discipline as a depth
 * change. The staleness rule is a pure function and is exercised directly; the
 * device-bound seats are pinned by source contracts (structural pins, documented
 * here per AGENTS.md), in the shape the atlas-reach
 * contract established. (The branch also pinned the terrain pipeline's own atlas
 * sampler seat; that seat was deleted from main by the legacy-zero refactor - the
 * pipeline's instance side was production-dead - so the composition carries the
 * contract on the surviving frontend seat only.) A supplied 1.0 (GL's initial request, and every atlas the
 * game never set the parameter on) keeps the historical disabled configuration.
 */
class Lane1AtlasSamplerAnisotropyContractTest {

    private static final String FRONTEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java";
    private static final String ADAPTER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java";
    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative));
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

    /** The method body window starting at the given signature text. */
    private static String window(String text, String signature, int length) {
        int at = text.indexOf(signature);
        assertTrue(at >= 0, "signature not found: " + signature);
        return text.substring(at, Math.min(text.length(), at + length));
    }

    @Test
    void stalenessFollowsTheSuppliedValueInBothDirections() {
        assertFalse(Lane1TerrainFrontend.atlasSamplerAnisotropyStale(1.0f, 1.0f),
                "the placeholder's disabled value against an unrequested atlas is not a rebuild loop");
        assertFalse(Lane1TerrainFrontend.atlasSamplerAnisotropyStale(4.0f, 4.0f),
                "a matching value is left alone");
        assertTrue(Lane1TerrainFrontend.atlasSamplerAnisotropyStale(1.0f, 4.0f),
                "a request arriving after the first pass rebuilds the sampler with it");
        assertTrue(Lane1TerrainFrontend.atlasSamplerAnisotropyStale(4.0f, 1.0f),
                "a reload that drops the request rebuilds it back off: the sampler follows "
                        + "the bound image, it does not ratchet");
    }

    @Test
    void stalenessIsExactEqualityAcrossTheValueRange() {
        float[] values = {0.0f, 0.5f, 1.0f, 1.5f, 2.0f, 4.0f, 8.0f, 16.0f, 64.0f,
                Float.POSITIVE_INFINITY};
        for (float built : values) {
            for (float supplied : values) {
                assertTrue(Lane1TerrainFrontend.atlasSamplerAnisotropyStale(built, supplied)
                                == (built != supplied),
                        "built " + built + " supplied " + supplied);
            }
        }
        // Signed zero is a different built value under Float.compare, and NaN
        // equals itself there: neither can spin a rebuild loop pass after pass.
        assertTrue(Lane1TerrainFrontend.atlasSamplerAnisotropyStale(0.0f, -0.0f));
        assertFalse(Lane1TerrainFrontend.atlasSamplerAnisotropyStale(Float.NaN, Float.NaN),
                "a NaN supplied twice is not stale against itself");
        assertTrue(Lane1TerrainFrontend.atlasSamplerAnisotropyStale(1.0f, Float.NaN));
        assertTrue(Lane1TerrainFrontend.atlasSamplerAnisotropyStale(Float.NaN, 1.0f));
        // The smallest step above the disabled value is already a rebuild reason.
        assertTrue(Lane1TerrainFrontend.atlasSamplerAnisotropyStale(
                1.0f, Math.nextUp(1.0f)));
        assertFalse(Lane1TerrainFrontend.atlasSamplerAnisotropyStale(
                Math.nextUp(1.0f), Math.nextUp(1.0f)));
    }

    @Test
    void recordPassReceivesTheAnisotropyAndEnsuresItWithTheReach() throws IOException {
        String body = window(read(FRONTEND), "public synchronized void recordPass(", 2800);
        assertTrue(body.contains("float atlasAnisotropy"),
                "recordPass takes the bound atlas's anisotropy as a parameter");
        assertTrue(body.contains("ensureAtlasSampler(atlasMaxLod, atlasAnisotropy)"),
                "the sampler is ensured with both the reach and the anisotropy");
    }

    @Test
    void adapterHandsTheMirrorResolvedAnswerToThePass() throws IOException {
        assertTrue(read(ADAPTER).contains("this.atlasTexture.effectiveAnisotropy()"),
                "the adapter passes the atlas mirror's own resolved answer - the value "
                        + "resolved once at the seat that holds the record, not a constant");
    }

    @Test
    void ensureRebuildsOnAnisotropyChangeAloneAndAppliesIt() throws IOException {
        String frontend = read(FRONTEND);
        String ensure = window(frontend, "private void ensureAtlasSampler(", 2600);
        assertTrue(ensure.contains("atlasSamplerAnisotropyStale(this.atlasSamplerAnisotropy, suppliedAnisotropy)"),
                "an anisotropy change alone is a rebuild reason, beside the reach check");
        assertTrue(ensure.contains("createAtlasSampler(wanted, suppliedAnisotropy)"),
                "the replacement is built with the supplied value");
        String create = window(frontend, "private long createSampler(int filter, int mipmapMode, float maxLod, float anisotropy)", 2600);
        assertTrue(create.contains(".anisotropyEnable(resolved.enabled())")
                        && create.contains(".maxAnisotropy(resolved.maxAnisotropy())"),
                "the sampler builder applies the folded resolution");
    }
}

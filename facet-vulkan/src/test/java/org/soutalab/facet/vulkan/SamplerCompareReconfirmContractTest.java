package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL30;
import org.lwjgl.vulkan.VK10;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A published depth wrapper's sampler compare state is re-confirmed from the record, like
 * every other sampler parameter on the confirm path.
 * <p>
 * Publication read {@code GL_TEXTURE_COMPARE_MODE} / {@code GL_TEXTURE_COMPARE_FUNC} once,
 * and re-publishing the same handles returns the existing wrapper, so a mod that set or
 * changed the compare mode or function after publication kept the publication sampler for
 * the wrapper's whole life: hardware shadow filtering silently stayed off, stayed on, or
 * kept the wrong function. {@code confirmSamplerStateFromRecord} re-read the wraps,
 * filters, reach, anisotropy, LOD range and border colour on a parameter-version change
 * but never the compare pair, and the spare-sampler identity ({@code SamplerConfig})
 * omitted it too, so even a rebuild for another parameter could swap in a spare built
 * with the other compare state.
 * <p>
 * The confirm path is driven here on a device-free instance
 * ({@link VulkanGlTexture#uncreatedForTest()}): with no context, a rebuild attempt fails
 * immediately with a {@link RuntimeException}, which is exactly the observable difference
 * between "the compare change was seen and a rebuild was attempted (and its fields
 * restored for the retry)" and "the change was never consulted". The spare identity and
 * the registry lookup wiring are pinned as source contracts below, because driving them
 * needs a live device and a published wrapper; the code's shape is the contract there.
 */
class SamplerCompareReconfirmContractTest {

    /** Distinct names per test: the capture store is a process-wide record. */
    private static int nextGlTextureId = 987_100;

    private static void setField(VulkanGlTexture texture, String name, Object value) throws Exception {
        Field field = VulkanGlTexture.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(texture, value);
    }

    private static int getIntField(VulkanGlTexture texture, String name) throws Exception {
        Field field = VulkanGlTexture.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.getInt(texture);
    }

    /**
     * A device-free wrapper standing for a published image whose every other sampler
     * parameter already matches the record's defaults, so only a compare difference can
     * move the confirm path to a rebuild.
     */
    private static VulkanGlTexture publishedWrapper(boolean depth) throws Exception {
        VulkanGlTexture texture = VulkanGlTexture.uncreatedForTest();
        setField(texture, "ownsImage", false);
        setField(texture, "foreignAspect",
                depth ? VK10.VK_IMAGE_ASPECT_DEPTH_BIT : VK10.VK_IMAGE_ASPECT_COLOR_BIT);
        // The record answers GL_REPEAT for an unrecorded wrap.
        setField(texture, "addressModeU", VK10.VK_SAMPLER_ADDRESS_MODE_REPEAT);
        setField(texture, "addressModeV", VK10.VK_SAMPLER_ADDRESS_MODE_REPEAT);
        return texture;
    }

    private static void recordCompare(int glTextureId, int mode, int func) {
        TextureParameterRecord parameters = VulkanTextureRegistry.captureStore().parameters();
        parameters.set(glTextureId, GL14.GL_TEXTURE_COMPARE_MODE, mode, "SamplerCompareReconfirmContractTest");
        parameters.set(glTextureId, GL14.GL_TEXTURE_COMPARE_FUNC, func, "SamplerCompareReconfirmContractTest");
    }

    @Test
    void enablingCompareAfterPublicationAttemptsARebuildAndRestoresForTheRetry() throws Exception {
        int glTextureId = nextGlTextureId++;
        VulkanGlTexture texture = publishedWrapper(true);
        assertFalse(texture.facet$samplerCompares(), "published with comparison off");
        // The mod turns hardware shadow filtering on after publication.
        recordCompare(glTextureId, GL30.GL_COMPARE_REF_TO_TEXTURE, GL11.GL_GREATER);

        assertThrows(RuntimeException.class, () -> texture.confirmSamplerStateFromRecord(glTextureId),
                "the compare change is seen and a rebuild attempted (failing here for want of a device);"
                        + " on the old confirm path this returned silently and the publication sampler stayed");
        assertFalse(texture.facet$samplerCompares(),
                "the failed create restores the previous compare state, so the live sampler and the"
                        + " fields still describe each other");
        assertEquals(VK10.VK_COMPARE_OP_NEVER, getIntField(texture, "samplerCompareOp"));
        assertThrows(RuntimeException.class, () -> texture.confirmSamplerStateFromRecord(glTextureId),
                "the recorded version was not consumed by the failure: the next lookup retries");
    }

    @Test
    void changingOnlyTheCompareFuncAfterPublicationAttemptsARebuild() throws Exception {
        int glTextureId = nextGlTextureId++;
        VulkanGlTexture texture = publishedWrapper(true);
        setField(texture, "samplerCompareEnable", true);
        setField(texture, "samplerCompareOp", VK10.VK_COMPARE_OP_LESS_OR_EQUAL);
        recordCompare(glTextureId, GL30.GL_COMPARE_REF_TO_TEXTURE, GL11.GL_GREATER);

        assertThrows(RuntimeException.class, () -> texture.confirmSamplerStateFromRecord(glTextureId),
                "a func-only change joins the rebuild decision");
        assertTrue(texture.facet$samplerCompares());
        assertEquals(VK10.VK_COMPARE_OP_LESS_OR_EQUAL, getIntField(texture, "samplerCompareOp"),
                "restored after the failed create");
    }

    @Test
    void disablingCompareAfterPublicationAttemptsARebuild() throws Exception {
        int glTextureId = nextGlTextureId++;
        VulkanGlTexture texture = publishedWrapper(true);
        setField(texture, "samplerCompareEnable", true);
        setField(texture, "samplerCompareOp", VK10.VK_COMPARE_OP_LESS_OR_EQUAL);
        recordCompare(glTextureId, GL11.GL_NONE, GL11.GL_LEQUAL);

        assertThrows(RuntimeException.class, () -> texture.confirmSamplerStateFromRecord(glTextureId),
                "turning comparison off after publication is seen too");
        assertTrue(texture.facet$samplerCompares(), "restored after the failed create");
    }

    @Test
    void anUnchangedCompareStateNeverAttemptsARebuild() throws Exception {
        int glTextureId = nextGlTextureId++;
        VulkanGlTexture texture = publishedWrapper(true);
        setField(texture, "samplerCompareEnable", true);
        setField(texture, "samplerCompareOp", VK10.VK_COMPARE_OP_GREATER);
        recordCompare(glTextureId, GL30.GL_COMPARE_REF_TO_TEXTURE, GL11.GL_GREATER);

        // Device-free, a rebuild attempt would throw; a confirm that matches the record
        // completes silently and consumes the version.
        texture.confirmSamplerStateFromRecord(glTextureId);
        texture.confirmSamplerStateFromRecord(glTextureId);
        assertTrue(texture.facet$samplerCompares());
        assertEquals(VK10.VK_COMPARE_OP_GREATER, getIntField(texture, "samplerCompareOp"));
    }

    @Test
    void aFuncChangeWhileCompareIsOffNeverAttemptsARebuild() throws Exception {
        int glTextureId = nextGlTextureId++;
        VulkanGlTexture texture = publishedWrapper(true);
        // Published off with the publication-time function; the func then moves while
        // comparison stays off, where GL does not apply it.
        setField(texture, "samplerCompareOp", VK10.VK_COMPARE_OP_LESS_OR_EQUAL);
        recordCompare(glTextureId, GL11.GL_NONE, GL11.GL_GREATER);

        texture.confirmSamplerStateFromRecord(glTextureId);
        assertFalse(texture.facet$samplerCompares());
    }

    @Test
    void aColourWrapperNeverTakesCompareStateFromTheRecord() throws Exception {
        int glTextureId = nextGlTextureId++;
        VulkanGlTexture texture = publishedWrapper(false);
        recordCompare(glTextureId, GL30.GL_COMPARE_REF_TO_TEXTURE, GL11.GL_GREATER);

        // Colour mirrors and publications are untouched: no rebuild, no compare state.
        texture.confirmSamplerStateFromRecord(glTextureId);
        assertFalse(texture.facet$samplerCompares());
        assertEquals(VK10.VK_COMPARE_OP_NEVER, getIntField(texture, "samplerCompareOp"));
    }

    @Test
    void theSpareSamplerIdentityAndLookupCarryTheCompareState() throws IOException {
        String texture = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java"));
        int config = texture.indexOf("private record SamplerConfig(");
        assertTrue(config >= 0, "SamplerConfig is declared");
        String configWindow = texture.substring(config, config + 600);
        assertTrue(configWindow.contains("boolean compareEnable") && configWindow.contains("int compareOp"),
                "the spare-sampler identity includes the compare pair, so a swap cannot install a"
                        + " sampler built with the other compare state");

        String registry = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java"));
        int external = registry.indexOf("VulkanGlTexture external = this.externalImages.get(glTextureId);",
                registry.indexOf("public VulkanGlTexture get(int glTextureId, boolean nearestFilter)"));
        assertTrue(external >= 0, "the full lookup resolves published images first");
        String externalWindow = registry.substring(external, external + 600);
        assertTrue(externalWindow.contains("external.isDepthExternal()")
                        && externalWindow.contains("external.confirmSamplerStateFromRecord(glTextureId)"),
                "the full lookup re-confirms a published depth wrapper instead of returning it"
                        + " past the confirm path; colour publications stay untouched");
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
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

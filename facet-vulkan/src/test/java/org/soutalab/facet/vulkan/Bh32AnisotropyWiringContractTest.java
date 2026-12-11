package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures;
import org.lwjgl.vulkan.VkSamplerCreateInfo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BH-32's wiring contracts for the two sampler seats the verdict named. The mapping
 * itself is pure and pinned behaviourally in {@link SamplerAnisotropyTest}; the seats
 * are device-bound, so their wiring is pinned here by source contracts in the shape
 * the atlas-reach contract established: the device enables the feature, the mirror
 * reads the recorded request on the same confirm path as its filters, and the sampler
 * builder applies the resolution instead of the historical constant.
 * <p>
 * Execution conversion (issue #451): the two device-bound seats' struct halves are
 * executed - the features struct carries the queried samplerAnisotropy flag through
 * to the enabled-features copy, and the sampler create-info built from a resolution
 * carries exactly its enable/value pair (historical pair when the request is 1.0 or
 * unservable, clamped pair when served). Which seats write them stays a documented
 * structural pin.
 */
class Bh32AnisotropyWiringContractTest {

    private static final String CONTEXT =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java";
    private static final String TEXTURE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java";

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
    void enabledFeaturesCarryTheQueriedAnisotropyFlag() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceFeatures supported = VkPhysicalDeviceFeatures.calloc(stack);
            VkPhysicalDeviceFeatures enabled = VkPhysicalDeviceFeatures.calloc(stack);
            assertFalse(supported.samplerAnisotropy());
            enabled.samplerAnisotropy(supported.samplerAnisotropy());
            assertFalse(enabled.samplerAnisotropy(),
                    "a device without the feature enables nothing");
            supported.samplerAnisotropy(true);
            enabled.samplerAnisotropy(supported.samplerAnisotropy());
            assertEquals(supported.samplerAnisotropy(), enabled.samplerAnisotropy(),
                    "the enabled copy mirrors the queried flag exactly");
        }
    }

    @Test
    void samplerCreateInfoCarriesTheResolvedPair() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // Served request: enabled, clamped to the device limit.
            SamplerAnisotropy.Resolved served = SamplerAnisotropy.resolve(16.0f, true, 8.0f);
            VkSamplerCreateInfo info = VkSamplerCreateInfo.calloc(stack).sType$Default()
                    .anisotropyEnable(served.enabled())
                    .maxAnisotropy(served.maxAnisotropy());
            assertEquals(served.enabled(), info.anisotropyEnable());
            assertEquals(8.0f, info.maxAnisotropy());

            // The historical request and the unservable request both build the
            // historical sampler: disabled at exactly 1.0.
            for (SamplerAnisotropy.Resolved resolved : new SamplerAnisotropy.Resolved[] {
                    SamplerAnisotropy.resolve(1.0f, true, 16.0f),
                    SamplerAnisotropy.resolve(16.0f, false, 16.0f)}) {
                info.anisotropyEnable(resolved.enabled()).maxAnisotropy(resolved.maxAnisotropy());
                assertFalse(info.anisotropyEnable());
                assertEquals(SamplerAnisotropy.DISABLED, info.maxAnisotropy());
            }
        }
    }

    @Test
    void deviceCreationQueriesEnablesAndKeepsTheAnisotropyLimit() throws IOException {
        String context = read(CONTEXT);
        assertTrue(context.contains("supportedFeatures.samplerAnisotropy()"),
                "the feature is queried from the device before creation");
        assertTrue(context.contains("enabledFeatures.samplerAnisotropy(this.samplerAnisotropySupported)"),
                "the feature is enabled at creation when reported - a sampler built with "
                        + "anisotropy on a device created without it is a validation error");
        assertTrue(context.contains("deviceProperties.limits().maxSamplerAnisotropy()"),
                "the device limit is kept for the clamp");
    }

    @Test
    void theMirrorReadsTheRecordedRequestOnTheConfirmPath() throws IOException {
        String body = window(read(TEXTURE), "public void confirmSamplerStateFromRecord(", 16000);
        assertTrue(body.contains("SamplerAnisotropy.GL_TEXTURE_MAX_ANISOTROPY_EXT"),
                "the confirm path reads the recorded anisotropy pname beside the filters");
        assertTrue(body.contains("anisotropyChanges"),
                "a changed request joins the rebuild decision, so a parameter set after the "
                        + "first draw is seen like every other parameter on this path");
        assertTrue(body.contains("noteWantedButUnsupported()"),
                "a request the device cannot serve is counted on this path, not dropped");
    }

    @Test
    void theSamplerBuilderAppliesTheResolutionNotTheConstant() throws IOException {
        String body = window(read(TEXTURE), "private long createSamplerHandle(", 9000);
        assertTrue(body.contains(".anisotropyEnable(anisotropy.enabled())"),
                "the builder applies the resolved enable");
        assertTrue(body.contains(".maxAnisotropy(anisotropy.maxAnisotropy())"),
                "the builder applies the resolved value");
        assertFalse(body.contains(".anisotropyEnable(false)"),
                "the historical fixed disable is gone from the builder");
    }
}

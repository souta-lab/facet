package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.AttachmentBlendSpec;
import org.soutalab.facet.core.shader.BlendStateSpec;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The independentBlend contract (ledger R-140): a pack pipeline whose colour
 * attachments carry differing blend states is
 * VUID-VkPipelineColorBlendStateCreateInfo-pAttachments-00605 on a device
 * created without the {@code independentBlend} feature, and the codebase
 * enabled the feature nowhere - PACK-CONFIRM7 measured the VUID 10 times on
 * each of the RX 6400 and the UHD 630. The differing states are not a bug in
 * the spec: the pack format declares blend per buffer
 * ({@code blend.<program>.colortexN}), and Complementary's gbuffers_water
 * blends as a program while its colortex4 and colortex8 are off, so flattening
 * unconditionally would break the yardstick pack's declared semantics. The
 * contract is therefore two-sided:
 *
 * <ul>
 *   <li>the device is created with {@code independentBlend} enabled wherever
 *       the device reports it, in the same query-and-enable seat as
 *       shaderClipDistance / shaderCullDistance;</li>
 *   <li>the factory serves the declared spec as-is on such a device, and only
 *       on a device without the feature falls back to attachment 0's state on
 *       every attachment - the one shape that is valid there.</li>
 * </ul>
 * <p>
 * Issue #451 conversion: the spec-resolution half executes against
 * {@code PackPipelineFactory.effectiveBlendSpec}; the device-creation wiring
 * (query-and-enable seat in {@code VulkanContext}, single factory gate) remains
 * a documented structural pin (AGENTS.md: no device-less test can create a
 * VkDevice to observe the enabled feature set).
 */
class PackIndependentBlendContractTest {

    private static BlendStateSpec differingSpec() {
        return new BlendStateSpec(List.of(
                AttachmentBlendSpec.alphaBlend(),
                AttachmentBlendSpec.opaque(),
                AttachmentBlendSpec.noWrite()));
    }

    @Test
    void enabledDeviceServesTheDeclaredSpecAsIs() {
        BlendStateSpec declared = differingSpec();
        assertSame(declared, PackPipelineFactory.effectiveBlendSpec(declared, true),
                "with independentBlend enabled the per-attachment states reach the pipeline untouched");
    }

    @Test
    void featurelessDeviceFallsBackToAttachmentZeroEverywhere() {
        BlendStateSpec effective = PackPipelineFactory.effectiveBlendSpec(differingSpec(), false);
        assertEquals(3, effective.attachmentCount(), "the fallback keeps the attachment count");
        for (int i = 0; i < 3; i++) {
            assertEquals(AttachmentBlendSpec.alphaBlend(), effective.forAttachment(i),
                    "every attachment takes attachment 0's state, so no two attachments differ");
        }
        assertTrue(effective.uniformAcrossAttachments(),
                "the fallback spec can never trip VUID 00605");
    }

    @Test
    void uniformSpecNeedsNoFallback() {
        BlendStateSpec uniform = BlendStateSpec.opaque(2);
        assertSame(uniform, PackPipelineFactory.effectiveBlendSpec(uniform, false),
                "an already-uniform spec is valid on any device and passes through");
    }

    @Test
    void missingSpecStaysMissing() {
        assertNull(PackPipelineFactory.effectiveBlendSpec(null, false),
                "a null spec keeps the factory's opaque default");
        assertNull(PackPipelineFactory.effectiveBlendSpec(null, true));
    }

    @Test
    void differingSpecIsNotUniformAndFallbackIsIdempotent() {
        BlendStateSpec declared = differingSpec();
        assertTrue(!declared.uniformAcrossAttachments(),
                "the yardstick shape really differs per attachment, so the gate has work to do");
        BlendStateSpec flattened = PackPipelineFactory.effectiveBlendSpec(declared, false);
        assertSame(flattened, PackPipelineFactory.effectiveBlendSpec(flattened, false),
                "resolving an already-flattened spec is a no-op, so double resolution cannot drift");
        BlendStateSpec single = new BlendStateSpec(List.of(AttachmentBlendSpec.alphaBlend()));
        assertSame(single, PackPipelineFactory.effectiveBlendSpec(single, false),
                "a single attachment is trivially uniform and needs no fallback");
    }

    // ------------------------------------------------------------------
    // Source-shape pins: the device wiring is single and named.

    private static String source(String relative) throws IOException {
        Path direct = Path.of("src/main/java").resolve(relative);
        String text = Files.isRegularFile(direct)
                ? Files.readString(direct)
                : Files.readString(Path.of("facet-vulkan").resolve(direct));
        return text.replace("\r\n", "\n");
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
    void deviceCreationQueriesAndEnablesIndependentBlend() throws IOException {
        String context = source("org/soutalab/facet/vulkan/VulkanContext.java");
        assertEquals(1, occurrences(context, "supportedFeatures.independentBlend()"),
                "the support answer is read once, from the device's reported features");
        assertEquals(1, occurrences(context, "enabledFeatures.independentBlend(this.independentBlendSupported)"),
                "the feature is enabled at creation exactly where the reported answer says so");
        assertEquals(1, occurrences(context, "public boolean independentBlendEnabled()"),
                "the answer is exposed under the same naming as shaderClipDistanceEnabled");
    }

    @Test
    void factoryResolvesTheBlendSpecThroughTheGate() throws IOException {
        String factory = source("org/soutalab/facet/vulkan/pack/PackPipelineFactory.java");
        assertEquals(1, occurrences(factory,
                        "effectiveBlendSpec(\n                    request.blendSpec(), context.independentBlendEnabled())"),
                "pipeline creation resolves the declared spec against the device answer exactly once");
    }
}

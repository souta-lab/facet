package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The sampler LOD pin contract (issue #429 section 8-4): a sampler paired
 * with an image that carries no mip chain - depthtex / shadowtex / noisetex,
 * custom images and textures, the comparison samplers - is created with
 * maxLod 0, so a plain {@code texture()} reads level 0 whatever its implicit
 * derivatives compute. Before the pin, {@code PackTextures} created every
 * sampler with an unconditional {@code maxLod(16.0f)} and level-0 behaviour
 * rested on each bound view happening to stay single-level. A target with a
 * generated chain keeps the full reach.
 */
class PackSamplerLodPinContractTest {

    @Test
    void lodReachIsPinnedForChainlessImages() {
        assertEquals(0.0f, PackTextures.samplerMaxLod(false));
        assertEquals(16.0f, PackTextures.samplerMaxLod(true));
    }

    @Test
    void samplerCreationReadsThePinNotALiteral() throws IOException {
        String textures = source("org/soutalab/facet/vulkan/pack/PackTextures.java");
        assertTrue(textures.contains(".maxLod(samplerMaxLod(mipChain))"),
                "vkCreateSampler's maxLod comes from the pin decision");
        assertFalse(textures.contains(".maxLod(16.0f)"),
                "no unconditional 16-level reach remains at the creation seat");
        assertTrue(textures.contains("sampler(filtering, false, mipLevels > 1)"),
                "an uploaded texture's sampler reach follows its own chain length");
    }

    @Test
    void executorSeatsPassTheBindingsOwnChainState() throws IOException {
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        assertTrue(executor.contains("shadowSampler, attachments.hasMipChain(name))"),
                "a render target's sampler reach is the target's own chain state");
        assertTrue(executor.contains("shadowSampler, false)"),
                "a custom image is single-level by construction and pins to level 0");
        assertTrue(executor.contains("TextureFilteringData(false, true), true, false)"),
                "the fallback's comparison sampler pins to level 0");
        assertTrue(executor.contains("samplerMipChain(name, info.textureStage)"),
                "a standalone sampler binding resolves its reach by name");
    }

    @Test
    void attachmentsChainStateIsTheTargetsOwnLevels() throws IOException {
        String attachments = source("org/soutalab/facet/vulkan/pack/PackAttachments.java");
        int seat = attachments.indexOf("boolean hasMipChain(String name)");
        assertTrue(seat >= 0, "PackAttachments exposes the chain state");
        assertTrue(attachments.indexOf("target.mipLevels > 1", seat) > seat,
                "the chain state reads the target's own mip level count");
    }

    private static String source(String relative) throws IOException {
        Path direct = Path.of("src/main/java").resolve(relative);
        if (Files.isRegularFile(direct)) {
            return Files.readString(direct);
        }
        return Files.readString(Path.of("facet-vulkan").resolve(direct));
    }
}

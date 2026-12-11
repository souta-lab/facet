package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.TestInstances;

import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.Map;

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
 * <p>
 * Execution form: the pin decision and the attachments' chain-state answer
 * (the value every executor seat feeds the pin - a render target's own chain
 * state, chainless custom/comparison seats passing {@code false}, a
 * standalone binding resolving by name) are driven directly. The
 * vkCreateSampler seat consuming the decision, and the executor seats
 * themselves, need a live device / pack frame and are structural,
 * documented here per AGENTS.md.
 */
class PackSamplerLodPinContractTest {

    @Test
    void lodReachIsPinnedForChainlessImages() {
        assertEquals(0.0f, PackTextures.samplerMaxLod(false),
                "a chainless image's sampler pins to level 0");
        assertEquals(16.0f, PackTextures.samplerMaxLod(true),
                "a target with a generated chain keeps the full reach");
    }

    @Test
    void attachmentsChainStateIsTheTargetsOwnLevels() throws Exception {
        PackAttachments attachments = TestInstances.allocate(PackAttachments.class);
        Map<String, Object> targets = new LinkedHashMap<>();
        targets.put("colortex0", targetWithLevels(1));
        targets.put("colortex1", targetWithLevels(5));
        setField(attachments, "targets", targets);

        assertFalse(attachments.hasMipChain("colortex0"),
                "a single-level target is chainless and its sampler pins");
        assertTrue(attachments.hasMipChain("colortex1"),
                "the chain state reads the target's own mip level count");
        assertFalse(attachments.hasMipChain("depthtex0"),
                "an unknown / chainless binding name pins to level 0");
        assertEquals(0.0f, PackTextures.samplerMaxLod(attachments.hasMipChain("colortex0")));
        assertEquals(16.0f, PackTextures.samplerMaxLod(attachments.hasMipChain("colortex1")));
    }

    @Test
    void aliasedShadowTex1InheritsShadowTex0ChainState() throws Exception {
        PackAttachments attachments = TestInstances.allocate(PackAttachments.class);
        Map<String, Object> targets = new LinkedHashMap<>();
        targets.put("shadowtex0", targetWithLevels(4));
        setField(attachments, "targets", targets);
        setField(attachments, "shadowTex1AliasedToShadowTex0", true);

        assertTrue(attachments.hasMipChain("shadowtex1"),
                "the aliased shadowtex1 seat answers with shadowtex0's chain state");
    }

    private static Object targetWithLevels(int mipLevels) throws Exception {
        Class<?> targetClass = Class.forName(
                "org.soutalab.facet.vulkan.pack.PackAttachments$Target");
        Object target = TestInstances.allocate(targetClass);
        setField(target, "mipLevels", mipLevels);
        return target;
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}

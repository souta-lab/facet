package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;

/**
 * The clip/cull contract of the pack generation-crash fix (2026-11-29): a pack
 * shader declaring the ClipDistance / CullDistance capabilities must meet a
 * device that was created with the matching features enabled and whose limits
 * cover the declared sizes, and any mismatch fails in Java - naming the
 * request and the actual values - before a single native struct is built.
 * The deaths this pins against (PACK-CONFIRM3-LEG-VERDICTS-2026-11-29): the
 * executor handed capability-declaring modules to a device created without
 * shaderClipDistance / shaderCullDistance (the pair appeared nowhere in the
 * codebase), and ANV answered inside vkCreateGraphicsPipelines - a SIGSEGV
 * for Complementary at the same address in two consecutive legs, heap
 * corruption for BSL - with VUID 08740 (capability against a disabled
 * feature) and VUID 00710 (clip 8 + cull 1 past the combined limit of 8) in
 * the same generation window.
 *
 * <p>Structural pins (AGENTS.md): section (iii) pins the device-creation
 * wiring by source shape because it needs a physical device to execute;
 * the reflection and gate seats are executed directly.
 */
class PackClipCullGateContractTest {

    // ------------------------------------------------------------------
    // Hand-assembled SPIR-V modules.

    private static final int OP_MEMORY_MODEL = 14;
    private static final int OP_CAPABILITY = 17;
    private static final int OP_TYPE_INT = 21;
    private static final int OP_TYPE_FLOAT = 22;
    private static final int OP_TYPE_VECTOR = 23;
    private static final int OP_TYPE_ARRAY = 28;
    private static final int OP_TYPE_STRUCT = 30;
    private static final int OP_TYPE_POINTER = 32;
    private static final int OP_CONSTANT = 43;
    private static final int OP_VARIABLE = 59;
    private static final int OP_DECORATE = 71;
    private static final int OP_MEMBER_DECORATE = 72;

    private static final int CAPABILITY_SHADER = 1;
    private static final int CAPABILITY_CLIP_DISTANCE = 32;
    private static final int CAPABILITY_CULL_DISTANCE = 33;
    private static final int DECORATION_BLOCK = 2;
    private static final int DECORATION_BUILT_IN = 11;
    private static final int BUILT_IN_CLIP_DISTANCE = 3;
    private static final int BUILT_IN_CULL_DISTANCE = 4;
    private static final int STORAGE_OUTPUT = 3;

    /** Tiny SPIR-V assembler for test modules (the SpirvReflectionTest shape). */
    private static final class Asm {
        private final List<Integer> words = new ArrayList<>(
                List.of(0x07230203, 0x00010300, 0, 1000, 0));

        Asm op(int opcode, int... operands) {
            words.add(((operands.length + 1) << 16) | opcode);
            for (int operand : operands) {
                words.add(operand);
            }
            return this;
        }

        /** OpEntryPoint with the literal name "main" (two words) and the given interface ids. */
        Asm entryPoint(int model, int entryId, int... interfaceIds) {
            words.add(((3 + 2 + interfaceIds.length) << 16) | 15);
            words.add(model);
            words.add(entryId);
            words.add(0x6E69616D); // "main"
            words.add(0);
            for (int id : interfaceIds) {
                words.add(id);
            }
            return this;
        }

        int[] build() {
            return words.stream().mapToInt(Integer::intValue).toArray();
        }
    }

    /**
     * The gl_PerVertex member form glslang emits for a vertex shader writing
     * gl_ClipDistance / gl_CullDistance: one Output struct variable whose
     * members 1 and 2 carry the built-ins as float arrays of the given lengths.
     */
    private static int[] perVertexModule(int clipLength, int cullLength) {
        Asm asm = new Asm();
        asm.op(OP_CAPABILITY, CAPABILITY_SHADER);
        asm.op(OP_CAPABILITY, CAPABILITY_CLIP_DISTANCE);
        asm.op(OP_CAPABILITY, CAPABILITY_CULL_DISTANCE);
        asm.op(OP_MEMORY_MODEL, 0, 1); // Logical, GLSL450
        asm.entryPoint(0, 4, 10); // Vertex, entry 4, interface = gl_PerVertex variable 10
        asm.op(OP_DECORATE, 40, DECORATION_BLOCK);
        asm.op(OP_MEMBER_DECORATE, 40, 1, DECORATION_BUILT_IN, BUILT_IN_CLIP_DISTANCE);
        asm.op(OP_MEMBER_DECORATE, 40, 2, DECORATION_BUILT_IN, BUILT_IN_CULL_DISTANCE);
        asm.op(OP_TYPE_FLOAT, 20, 32);
        asm.op(OP_TYPE_INT, 21, 32, 0);
        asm.op(OP_CONSTANT, 21, 22, clipLength);
        asm.op(OP_CONSTANT, 21, 23, cullLength);
        asm.op(OP_TYPE_VECTOR, 24, 20, 4);
        asm.op(OP_TYPE_ARRAY, 41, 20, 22);
        asm.op(OP_TYPE_ARRAY, 42, 20, 23);
        asm.op(OP_TYPE_STRUCT, 40, 24, 41, 42);
        asm.op(OP_TYPE_POINTER, 30, STORAGE_OUTPUT, 40);
        asm.op(OP_VARIABLE, 30, 10, STORAGE_OUTPUT);
        return asm.build();
    }

    /**
     * The standalone variable form: the built-ins ride on the variables
     * themselves, each an Output array of float of the given length.
     */
    private static int[] standaloneModule(int clipLength, int cullLength) {
        Asm asm = new Asm();
        asm.op(OP_CAPABILITY, CAPABILITY_SHADER);
        asm.op(OP_CAPABILITY, CAPABILITY_CLIP_DISTANCE);
        asm.op(OP_CAPABILITY, CAPABILITY_CULL_DISTANCE);
        asm.op(OP_MEMORY_MODEL, 0, 1);
        asm.entryPoint(0, 4, 10, 11);
        asm.op(OP_DECORATE, 10, DECORATION_BUILT_IN, BUILT_IN_CLIP_DISTANCE);
        asm.op(OP_DECORATE, 11, DECORATION_BUILT_IN, BUILT_IN_CULL_DISTANCE);
        asm.op(OP_TYPE_FLOAT, 20, 32);
        asm.op(OP_TYPE_INT, 21, 32, 0);
        asm.op(OP_CONSTANT, 21, 22, clipLength);
        asm.op(OP_CONSTANT, 21, 23, cullLength);
        asm.op(OP_TYPE_ARRAY, 41, 20, 22);
        asm.op(OP_TYPE_ARRAY, 42, 20, 23);
        asm.op(OP_TYPE_POINTER, 30, STORAGE_OUTPUT, 41);
        asm.op(OP_TYPE_POINTER, 31, STORAGE_OUTPUT, 42);
        asm.op(OP_VARIABLE, 30, 10, STORAGE_OUTPUT);
        asm.op(OP_VARIABLE, 31, 11, STORAGE_OUTPUT);
        return asm.build();
    }

    /** A module with the two capabilities declared but no built-in variable at all. */
    private static int[] capabilityOnlyModule() {
        Asm asm = new Asm();
        asm.op(OP_CAPABILITY, CAPABILITY_SHADER);
        asm.op(OP_CAPABILITY, CAPABILITY_CLIP_DISTANCE);
        asm.op(OP_CAPABILITY, CAPABILITY_CULL_DISTANCE);
        asm.op(OP_MEMORY_MODEL, 0, 1);
        asm.entryPoint(0, 4);
        asm.op(OP_TYPE_FLOAT, 20, 32);
        return asm.build();
    }

    /** A module that never touches clip/cull distances. */
    private static int[] plainModule() {
        Asm asm = new Asm();
        asm.op(OP_CAPABILITY, CAPABILITY_SHADER);
        asm.op(OP_MEMORY_MODEL, 0, 1);
        asm.entryPoint(0, 4);
        asm.op(OP_TYPE_FLOAT, 20, 32);
        return asm.build();
    }

    // ------------------------------------------------------------------
    // (i) Reflection: the declared sizes read back in both module forms.

    @Test
    void perVertexMemberFormReadsTheDeclaredSizes() {
        SpirvReflection.ClipCullUsage usage = SpirvReflection.clipCullUsage(perVertexModule(8, 1));
        assertTrue(usage.clipDistanceCapability());
        assertTrue(usage.cullDistanceCapability());
        assertEquals(8, usage.clipDistances());
        assertEquals(1, usage.cullDistances());
        assertTrue(usage.usesClipDistance());
        assertTrue(usage.usesCullDistance());
    }

    @Test
    void standaloneVariableFormReadsTheDeclaredSizes() {
        SpirvReflection.ClipCullUsage usage = SpirvReflection.clipCullUsage(standaloneModule(8, 1));
        assertTrue(usage.clipDistanceCapability());
        assertTrue(usage.cullDistanceCapability());
        assertEquals(8, usage.clipDistances());
        assertEquals(1, usage.cullDistances());
    }

    @Test
    void aModuleWithoutClipCullReadsZero() {
        SpirvReflection.ClipCullUsage usage = SpirvReflection.clipCullUsage(plainModule());
        assertFalse(usage.clipDistanceCapability());
        assertFalse(usage.cullDistanceCapability());
        assertEquals(0, usage.clipDistances());
        assertEquals(0, usage.cullDistances());
        assertFalse(usage.usesClipDistance());
        assertFalse(usage.usesCullDistance());
    }

    @Test
    void aCapabilityWithoutADeclarationStillCountsAsUse() {
        SpirvReflection.ClipCullUsage usage = SpirvReflection.clipCullUsage(capabilityOnlyModule());
        assertEquals(0, usage.clipDistances());
        assertEquals(0, usage.cullDistances());
        assertTrue(usage.usesClipDistance(),
                "the capability alone is a use the matching feature must answer");
        assertTrue(usage.usesCullDistance());
    }

    // ------------------------------------------------------------------
    // (ii) The gate: feature and limit mismatches refuse, in-range passes.

    private static PackPipelineFactory.GraphicsRequest request(
            String cacheKey, int[] vertexWords, int[] geometryWords) {
        return new PackPipelineFactory.GraphicsRequest(
                cacheKey, vertexWords, new int[0], geometryWords, 0L,
                List.of(), 0, null,
                true, true, false, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST,
                org.soutalab.facet.core.shader.DepthCompareOp.DEFAULT);
    }

    @Test
    void rejectsClipUseWhenTheFeatureIsDisabled() {
        var request = request("shadow@2048x2048/1/126", perVertexModule(8, 1), null);
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> PackPipelineFactory.validateClipCullUsage(request, false, true, 8, 8, 8));
        assertTrue(failure.getMessage().contains("shadow@2048x2048/1/126"),
                "the failure names the request: " + failure.getMessage());
        assertTrue(failure.getMessage().contains("shaderClipDistance"),
                "the failure names the disabled feature: " + failure.getMessage());
    }

    @Test
    void rejectsCullUseWhenTheFeatureIsDisabled() {
        var request = request("shadow@2048x2048/1/126", standaloneModule(8, 1), null);
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> PackPipelineFactory.validateClipCullUsage(request, true, false, 8, 8, 8));
        assertTrue(failure.getMessage().contains("shaderCullDistance"),
                "the failure names the disabled feature: " + failure.getMessage());
    }

    @Test
    void rejectsACapabilityOnlyModuleWhenTheFeatureIsDisabled() {
        var request = request("shadow@2048x2048/1/126", capabilityOnlyModule(), null);
        assertThrows(IllegalStateException.class,
                () -> PackPipelineFactory.validateClipCullUsage(request, false, false, 8, 8, 8));
    }

    @Test
    void rejectsAClipDeclarationPastTheDeviceLimit() {
        var request = request("shadow@2048x2048/1/126", perVertexModule(8, 1), null);
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> PackPipelineFactory.validateClipCullUsage(request, true, true, 4, 8, 16));
        assertTrue(failure.getMessage().contains("clipDistances=8"),
                "the failure states the declared size: " + failure.getMessage());
        assertTrue(failure.getMessage().contains("maxClipDistances=4"),
                "the failure states the device limit: " + failure.getMessage());
    }

    @Test
    void rejectsACullDeclarationPastTheDeviceLimit() {
        var request = request("shadow@2048x2048/1/126", perVertexModule(1, 4), null);
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> PackPipelineFactory.validateClipCullUsage(request, true, true, 8, 2, 16));
        assertTrue(failure.getMessage().contains("cullDistances=4"),
                "the failure states the declared size: " + failure.getMessage());
        assertTrue(failure.getMessage().contains("maxCullDistances=2"),
                "the failure states the device limit: " + failure.getMessage());
    }

    @Test
    void rejectsTheCombinedDeclarationPastTheLimit() {
        // The leg-3 window's VUID 00710 shape, verbatim: clip 8 + cull 1 = 9
        // against a combined limit of 8, each side within its own limit.
        var request = request("shadow@2048x2048/1/126", perVertexModule(8, 1), null);
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> PackPipelineFactory.validateClipCullUsage(request, true, true, 8, 8, 8));
        assertTrue(failure.getMessage().contains("maxCombinedClipAndCullDistances=8"),
                "the failure states the combined limit: " + failure.getMessage());
    }

    @Test
    void acceptsDeclarationsWithinFeaturesAndLimits() {
        assertDoesNotThrow(() -> PackPipelineFactory.validateClipCullUsage(
                request("gbuffers@1280x720/1/44", perVertexModule(4, 2), null),
                true, true, 8, 8, 8));
        assertDoesNotThrow(() -> PackPipelineFactory.validateClipCullUsage(
                request("gbuffers@1280x720/1/44", standaloneModule(8, 0), null),
                true, true, 8, 8, 8));
    }

    @Test
    void acceptsAModuleWithoutClipCullOnAFeaturelessDevice() {
        // No usage must meet no gate: a device that reported neither the
        // features nor any limit headroom still serves every other program.
        assertDoesNotThrow(() -> PackPipelineFactory.validateClipCullUsage(
                request("final@1280x720/1/0", plainModule(), null),
                false, false, 0, 0, 0));
    }

    @Test
    void geometryStageDeclarationsAreGatedToo() {
        var overLimit = request("shadow@2048x2048/1/126", plainModule(), perVertexModule(8, 1));
        assertThrows(IllegalStateException.class,
                () -> PackPipelineFactory.validateClipCullUsage(overLimit, true, true, 8, 8, 8));
        var inRange = request("shadow@2048x2048/1/126", plainModule(), perVertexModule(2, 1));
        assertDoesNotThrow(() -> PackPipelineFactory.validateClipCullUsage(
                inRange, true, true, 8, 8, 8));
    }

    @Test
    void declarationsExactlyAtEveryLimitPass() {
        // Boundary: clip 4 + cull 4 = combined 8, each side at its own cap.
        assertDoesNotThrow(() -> PackPipelineFactory.validateClipCullUsage(
                request("gbuffers@1280x720/1/44", perVertexModule(4, 4), null),
                true, true, 4, 4, 8));
        // One past the combined cap with both sides still in range refuses.
        assertThrows(IllegalStateException.class, () ->
                PackPipelineFactory.validateClipCullUsage(
                        request("gbuffers@1280x720/1/44", perVertexModule(4, 4), null),
                        true, true, 4, 4, 7));
    }

    @Test
    void asymmetricDeclarationsReadBackAsDeclared() {
        SpirvReflection.ClipCullUsage clipHeavy =
                SpirvReflection.clipCullUsage(perVertexModule(7, 1));
        assertEquals(7, clipHeavy.clipDistances());
        assertEquals(1, clipHeavy.cullDistances());
        SpirvReflection.ClipCullUsage cullHeavy =
                SpirvReflection.clipCullUsage(standaloneModule(1, 7));
        assertEquals(1, cullHeavy.clipDistances());
        assertEquals(7, cullHeavy.cullDistances());
    }

    @Test
    void anEmptyModuleReadsAsNoUsage() {
        SpirvReflection.ClipCullUsage usage = SpirvReflection.clipCullUsage(new int[0]);
        assertFalse(usage.clipDistanceCapability());
        assertFalse(usage.cullDistanceCapability());
        assertEquals(0, usage.clipDistances());
        assertEquals(0, usage.cullDistances());
        assertFalse(usage.usesClipDistance());
        assertFalse(usage.usesCullDistance());
    }

    @Test
    void aZeroLimitDeviceRefusesAnyDeclarationButServesPlainModules() {
        assertThrows(IllegalStateException.class, () ->
                PackPipelineFactory.validateClipCullUsage(
                        request("shadow@2048x2048/1/126", perVertexModule(1, 0), null),
                        true, true, 0, 0, 0));
        assertDoesNotThrow(() -> PackPipelineFactory.validateClipCullUsage(
                request("final@1280x720/1/0", plainModule(), null),
                true, true, 0, 0, 0));
    }

    // ------------------------------------------------------------------
    // (iii) Source-shape pins: the device wiring is single and named.

    private static String source(String relative) throws IOException {
        Path direct = Path.of("src/main/java").resolve(relative);
        if (Files.isRegularFile(direct)) {
            return Files.readString(direct);
        }
        return Files.readString(Path.of("facet-vulkan").resolve(direct));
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
    void theContextQueriesAndEnablesBothFeaturesAndKeepsTheThreeLimits() throws IOException {
        String context = source("org/soutalab/facet/vulkan/VulkanContext.java");
        assertEquals(1, occurrences(context, "supportedFeatures.shaderClipDistance()"),
                "the device query reads shaderClipDistance exactly once");
        assertEquals(1, occurrences(context, "supportedFeatures.shaderCullDistance()"),
                "the device query reads shaderCullDistance exactly once");
        assertEquals(1, occurrences(context,
                        "enabledFeatures.shaderClipDistance(this.shaderClipDistanceSupported)"),
                "the create info enables exactly the reported shaderClipDistance answer");
        assertEquals(1, occurrences(context,
                        "enabledFeatures.shaderCullDistance(this.shaderCullDistanceSupported)"),
                "the create info enables exactly the reported shaderCullDistance answer");
        assertEquals(1, occurrences(context, "deviceProperties.limits().maxClipDistances()"),
                "maxClipDistances is read off the same properties the indirect limit reads");
        assertEquals(1, occurrences(context, "deviceProperties.limits().maxCullDistances()"));
        assertEquals(1, occurrences(context, "deviceProperties.limits().maxCombinedClipAndCullDistances()"));
    }

    @Test
    void theFactoryGatesClipCullBeforeAnyNativeWork() throws IOException {
        String factory = source("org/soutalab/facet/vulkan/pack/PackPipelineFactory.java");
        assertEquals(1, occurrences(factory, "validateClipCullUsage(request,"),
                "graphicsPipeline runs the clip/cull gate exactly once, on its request");
        assertTrue(factory.indexOf("validateClipCullUsage(request,")
                        < factory.indexOf("VulkanContext.createGraphicsPipelines"),
                "the gate sits before the native create call it protects");
        assertTrue(factory.contains("context.shaderClipDistanceEnabled()")
                        && factory.contains("context.shaderCullDistanceEnabled()")
                        && factory.contains("context.maxClipDistances()")
                        && factory.contains("context.maxCullDistances()")
                        && factory.contains("context.maxCombinedClipAndCullDistances()"),
                "the gate is fed by the context's kept device facts");
    }
}

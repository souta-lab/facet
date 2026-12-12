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
 * The vertex-storage contract of the Run 4-2 device-lost chain (seat 3,
 * PACK42-SEATS-2026-12-03): a vertex-processing stage that declares a
 * writable storage image or buffer - a storage descriptor without the
 * {@code NonWritable} decoration - is only legal on a device created with
 * {@code vertexPipelineStoresAndAtomics} enabled
 * (VUID-RuntimeSpirv-NonWritable-06341). The feature appeared nowhere in
 * the codebase, so Complementary's colored-lighting voxelization (the
 * {@code voxel_img} / {@code puddle_img} vertex stores in shadow.vsh) met
 * a device created without it and measured four 06341 hits per fixture
 * GPU, ahead of the device loss the same chain ended in. The context now
 * query-and-enables the feature like every other optional feature, and
 * the pipeline factory refuses the request in Java - naming it - on a
 * device whose answer was no, instead of handing the driver a module it
 * does not serve.
 */
class PackVertexStorageGateContractTest {

    // ------------------------------------------------------------------
    // Hand-assembled SPIR-V modules.

    private static final int OP_MEMORY_MODEL = 14;
    private static final int OP_CAPABILITY = 17;
    private static final int OP_TYPE_FLOAT = 22;
    private static final int OP_TYPE_IMAGE = 25;
    private static final int OP_TYPE_STRUCT = 30;
    private static final int OP_TYPE_POINTER = 32;
    private static final int OP_VARIABLE = 59;
    private static final int OP_DECORATE = 71;

    private static final int CAPABILITY_SHADER = 1;
    private static final int DECORATION_BLOCK = 2;
    private static final int DECORATION_BUFFER_BLOCK = 3;
    private static final int DECORATION_NON_WRITABLE = 24;
    private static final int DECORATION_BINDING = 33;
    private static final int DECORATION_DESCRIPTOR_SET = 34;
    private static final int STORAGE_UNIFORM_CONSTANT = 0;
    private static final int STORAGE_UNIFORM = 2;
    private static final int STORAGE_STORAGE_BUFFER = 12;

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
     * A vertex module declaring one 3D image variable at set 0 binding 26:
     * sampled operand 2 (a storage image) or 1 (a sampled image), with or
     * without the NonWritable decoration - the {@code voxel_img} shape.
     */
    private static int[] imageModule(int sampledOperand, boolean nonWritable) {
        Asm asm = new Asm();
        asm.op(OP_CAPABILITY, CAPABILITY_SHADER);
        asm.op(OP_MEMORY_MODEL, 0, 1); // Logical, GLSL450
        asm.entryPoint(0, 4, 10); // Vertex, entry 4, interface = image variable 10
        asm.op(OP_DECORATE, 10, DECORATION_DESCRIPTOR_SET, 0);
        asm.op(OP_DECORATE, 10, DECORATION_BINDING, 26);
        if (nonWritable) {
            asm.op(OP_DECORATE, 10, DECORATION_NON_WRITABLE);
        }
        asm.op(OP_TYPE_FLOAT, 20, 32);
        // OpTypeImage: sampled type 20, Dim 3D (2), depth 0, arrayed 0, MS 0,
        // the given sampled operand, format 0.
        asm.op(OP_TYPE_IMAGE, 30, 20, 2, 0, 0, 0, sampledOperand, 0);
        asm.op(OP_TYPE_POINTER, 31, STORAGE_UNIFORM_CONSTANT, 30);
        asm.op(OP_VARIABLE, 31, 10, STORAGE_UNIFORM_CONSTANT);
        return asm.build();
    }

    /**
     * A vertex module declaring one block variable at set 0 binding 5: a
     * BufferBlock struct in StorageBuffer storage (a writable storage
     * buffer) or a Block struct in Uniform storage (a uniform buffer),
     * with or without the NonWritable decoration.
     */
    private static int[] blockModule(boolean storageBuffer, boolean nonWritable) {
        Asm asm = new Asm();
        asm.op(OP_CAPABILITY, CAPABILITY_SHADER);
        asm.op(OP_MEMORY_MODEL, 0, 1);
        asm.entryPoint(0, 4, 10);
        asm.op(OP_DECORATE, 40, storageBuffer ? DECORATION_BUFFER_BLOCK : DECORATION_BLOCK);
        asm.op(OP_DECORATE, 10, DECORATION_DESCRIPTOR_SET, 0);
        asm.op(OP_DECORATE, 10, DECORATION_BINDING, 5);
        if (nonWritable) {
            asm.op(OP_DECORATE, 10, DECORATION_NON_WRITABLE);
        }
        asm.op(OP_TYPE_FLOAT, 20, 32);
        asm.op(OP_TYPE_STRUCT, 40, 20);
        int storage = storageBuffer ? STORAGE_STORAGE_BUFFER : STORAGE_UNIFORM;
        asm.op(OP_TYPE_POINTER, 31, storage, 40);
        asm.op(OP_VARIABLE, 31, 10, storage);
        return asm.build();
    }

    /** A module that declares no descriptor at all. */
    private static int[] plainModule() {
        Asm asm = new Asm();
        asm.op(OP_CAPABILITY, CAPABILITY_SHADER);
        asm.op(OP_MEMORY_MODEL, 0, 1);
        asm.entryPoint(0, 4);
        asm.op(OP_TYPE_FLOAT, 20, 32);
        return asm.build();
    }

    // ------------------------------------------------------------------
    // (i) Reflection: the writable-storage read.

    @Test
    void aWritableStorageImageIsDetected() {
        assertTrue(SpirvReflection.declaresWritableStorage(imageModule(2, false)),
                "a storage image without NonWritable is writable storage");
    }

    @Test
    void aNonWritableStorageImageIsNotWritable() {
        assertFalse(SpirvReflection.declaresWritableStorage(imageModule(2, true)),
                "the NonWritable decoration is the declaration that the stage never writes");
    }

    @Test
    void aSampledImageIsNotWritableStorage() {
        assertFalse(SpirvReflection.declaresWritableStorage(imageModule(1, false)),
                "a sampled image is read-only by construction, decoration or not");
    }

    @Test
    void aWritableStorageBufferIsDetected() {
        assertTrue(SpirvReflection.declaresWritableStorage(blockModule(true, false)));
        assertFalse(SpirvReflection.declaresWritableStorage(blockModule(true, true)));
    }

    @Test
    void aUniformBufferIsNotWritableStorage() {
        assertFalse(SpirvReflection.declaresWritableStorage(blockModule(false, false)));
    }

    @Test
    void aModuleWithoutDescriptorsDeclaresNoWritableStorage() {
        assertFalse(SpirvReflection.declaresWritableStorage(plainModule()));
    }

    // ------------------------------------------------------------------
    // (ii) The gate: the feature answer decides.

    private static PackPipelineFactory.GraphicsRequest request(
            String cacheKey, int[] vertexWords, int[] geometryWords) {
        return new PackPipelineFactory.GraphicsRequest(
                cacheKey, vertexWords, new int[0], geometryWords, 0L,
                List.of(), 0, null,
                true, true, false, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST,
                org.soutalab.facet.core.shader.DepthCompareOp.DEFAULT);
    }

    @Test
    void rejectsWritableVertexStorageWhenTheFeatureIsDisabled() {
        var request = request("shadow@2048x2048/1/126", imageModule(2, false), null);
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> PackPipelineFactory.validateVertexStorageWrites(request, false));
        assertTrue(failure.getMessage().contains("shadow@2048x2048/1/126"),
                "the failure names the request: " + failure.getMessage());
        assertTrue(failure.getMessage().contains("vertexPipelineStoresAndAtomics"),
                "the failure names the disabled feature: " + failure.getMessage());
    }

    @Test
    void acceptsWritableVertexStorageWhenTheFeatureIsEnabled() {
        assertDoesNotThrow(() -> PackPipelineFactory.validateVertexStorageWrites(
                request("shadow@2048x2048/1/126", imageModule(2, false), null), true));
    }

    @Test
    void acceptsNonWritableAndPlainModulesOnAFeaturelessDevice() {
        assertDoesNotThrow(() -> PackPipelineFactory.validateVertexStorageWrites(
                request("shadow@2048x2048/1/126", imageModule(2, true), null), false));
        assertDoesNotThrow(() -> PackPipelineFactory.validateVertexStorageWrites(
                request("final@1280x720/1/0", plainModule(), null), false));
    }

    @Test
    void geometryStageWritableStorageIsGatedToo() {
        var request = request("shadow@2048x2048/1/126", plainModule(), imageModule(2, false));
        assertThrows(IllegalStateException.class,
                () -> PackPipelineFactory.validateVertexStorageWrites(request, false));
        assertDoesNotThrow(() -> PackPipelineFactory.validateVertexStorageWrites(request, true));
    }

    // ------------------------------------------------------------------
    // (ii-b) Classifier edges and gate scope the first pass left open.

    private static final int OP_TYPE_INT = 21;
    private static final int OP_TYPE_SAMPLER = 26;
    private static final int OP_TYPE_SAMPLED_IMAGE = 27;
    private static final int OP_TYPE_ARRAY = 28;
    private static final int OP_CONSTANT = 43;

    private static int[] imageArrayModule(int sampledOperand, boolean nonWritable) {
        Asm asm = new Asm();
        asm.op(OP_CAPABILITY, CAPABILITY_SHADER);
        asm.op(OP_MEMORY_MODEL, 0, 1);
        asm.entryPoint(0, 4, 10);
        asm.op(OP_DECORATE, 10, DECORATION_DESCRIPTOR_SET, 0);
        asm.op(OP_DECORATE, 10, DECORATION_BINDING, 26);
        if (nonWritable) {
            asm.op(OP_DECORATE, 10, DECORATION_NON_WRITABLE);
        }
        asm.op(OP_TYPE_FLOAT, 20, 32);
        asm.op(OP_TYPE_IMAGE, 30, 20, 2, 0, 0, 0, sampledOperand, 0);
        asm.op(OP_TYPE_INT, 21, 32, 0);
        asm.op(OP_CONSTANT, 21, 22, 4);
        asm.op(OP_TYPE_ARRAY, 33, 30, 22);
        asm.op(OP_TYPE_POINTER, 34, STORAGE_UNIFORM_CONSTANT, 33);
        asm.op(OP_VARIABLE, 34, 10, STORAGE_UNIFORM_CONSTANT);
        return asm.build();
    }

    @Test
    void anArrayOfWritableStorageImagesIsDetected() {
        assertTrue(SpirvReflection.declaresWritableStorage(imageArrayModule(2, false)),
                "the array unwraps to its storage-image element");
        assertFalse(SpirvReflection.declaresWritableStorage(imageArrayModule(2, true)),
                "NonWritable on the array variable covers every element");
        assertFalse(SpirvReflection.declaresWritableStorage(imageArrayModule(1, false)),
                "an array of sampled images stays read-only");
    }

    private static int[] storageBlockModule(int structDecoration, int storageClass) {
        Asm asm = new Asm();
        asm.op(OP_CAPABILITY, CAPABILITY_SHADER);
        asm.op(OP_MEMORY_MODEL, 0, 1);
        asm.entryPoint(0, 4, 10);
        asm.op(OP_DECORATE, 40, structDecoration);
        asm.op(OP_DECORATE, 10, DECORATION_DESCRIPTOR_SET, 0);
        asm.op(OP_DECORATE, 10, DECORATION_BINDING, 5);
        asm.op(OP_TYPE_FLOAT, 20, 32);
        asm.op(OP_TYPE_STRUCT, 40, 20);
        asm.op(OP_TYPE_POINTER, 31, storageClass, 40);
        asm.op(OP_VARIABLE, 31, 10, storageClass);
        return asm.build();
    }

    @Test
    void bothHistoricalStorageBufferFormsAreDetected() {
        assertTrue(SpirvReflection.declaresWritableStorage(
                storageBlockModule(DECORATION_BUFFER_BLOCK, STORAGE_UNIFORM)));
        assertTrue(SpirvReflection.declaresWritableStorage(
                storageBlockModule(DECORATION_BLOCK, STORAGE_STORAGE_BUFFER)));
        assertFalse(SpirvReflection.declaresWritableStorage(
                storageBlockModule(DECORATION_BLOCK, STORAGE_UNIFORM)));
    }

    private static int[] twoImageModule(boolean firstNonWritable, boolean secondNonWritable) {
        Asm asm = new Asm();
        asm.op(OP_CAPABILITY, CAPABILITY_SHADER);
        asm.op(OP_MEMORY_MODEL, 0, 1);
        asm.entryPoint(0, 4, 10, 11);
        asm.op(OP_DECORATE, 10, DECORATION_DESCRIPTOR_SET, 0);
        asm.op(OP_DECORATE, 10, DECORATION_BINDING, 26);
        if (firstNonWritable) {
            asm.op(OP_DECORATE, 10, DECORATION_NON_WRITABLE);
        }
        asm.op(OP_DECORATE, 11, DECORATION_DESCRIPTOR_SET, 0);
        asm.op(OP_DECORATE, 11, DECORATION_BINDING, 27);
        if (secondNonWritable) {
            asm.op(OP_DECORATE, 11, DECORATION_NON_WRITABLE);
        }
        asm.op(OP_TYPE_FLOAT, 20, 32);
        asm.op(OP_TYPE_IMAGE, 30, 20, 2, 0, 0, 0, 2, 0);
        asm.op(OP_TYPE_POINTER, 31, STORAGE_UNIFORM_CONSTANT, 30);
        asm.op(OP_VARIABLE, 31, 10, STORAGE_UNIFORM_CONSTANT);
        asm.op(OP_VARIABLE, 31, 11, STORAGE_UNIFORM_CONSTANT);
        return asm.build();
    }

    @Test
    void nonWritableIsPerVariableNotPerModule() {
        assertTrue(SpirvReflection.declaresWritableStorage(twoImageModule(true, false)));
        assertTrue(SpirvReflection.declaresWritableStorage(twoImageModule(false, true)));
        assertFalse(SpirvReflection.declaresWritableStorage(twoImageModule(true, true)));
    }

    private static int[] combinedSamplerModule() {
        Asm asm = new Asm();
        asm.op(OP_CAPABILITY, CAPABILITY_SHADER);
        asm.op(OP_MEMORY_MODEL, 0, 1);
        asm.entryPoint(0, 4, 10, 11);
        asm.op(OP_DECORATE, 10, DECORATION_DESCRIPTOR_SET, 0);
        asm.op(OP_DECORATE, 10, DECORATION_BINDING, 0);
        asm.op(OP_DECORATE, 11, DECORATION_DESCRIPTOR_SET, 0);
        asm.op(OP_DECORATE, 11, DECORATION_BINDING, 1);
        asm.op(OP_TYPE_FLOAT, 20, 32);
        asm.op(OP_TYPE_IMAGE, 30, 20, 2, 0, 0, 0, 1, 0);
        asm.op(OP_TYPE_SAMPLER, 32);
        asm.op(OP_TYPE_SAMPLED_IMAGE, 33, 30);
        asm.op(OP_TYPE_POINTER, 34, STORAGE_UNIFORM_CONSTANT, 33);
        asm.op(OP_TYPE_POINTER, 35, STORAGE_UNIFORM_CONSTANT, 32);
        asm.op(OP_VARIABLE, 34, 10, STORAGE_UNIFORM_CONSTANT);
        asm.op(OP_VARIABLE, 35, 11, STORAGE_UNIFORM_CONSTANT);
        return asm.build();
    }

    @Test
    void combinedImageSamplersAndSamplersAreNotWritableStorage() {
        assertFalse(SpirvReflection.declaresWritableStorage(combinedSamplerModule()),
                "the ordinary texture path must never trip the vertex-storage gate");
    }

    @Test
    void fragmentStageWritableStorageIsNotGatedHere() {
        var request = new PackPipelineFactory.GraphicsRequest(
                "final@1280x720/1/0", plainModule(), imageModule(2, false), null, 0L,
                List.of(), 0, null,
                true, true, false, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST,
                org.soutalab.facet.core.shader.DepthCompareOp.DEFAULT);
        assertDoesNotThrow(() -> PackPipelineFactory.validateVertexStorageWrites(request, false));
    }

    @Test
    void storageBuffersAreGatedInVertexAndGeometryStages() {
        var geometry = request("shadow@2048x2048/1/126", plainModule(), blockModule(true, false));
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> PackPipelineFactory.validateVertexStorageWrites(geometry, false));
        assertTrue(failure.getMessage().contains("shadow@2048x2048/1/126"));
        assertTrue(failure.getMessage().contains("VUID 06341"));
        assertThrows(IllegalStateException.class, () -> PackPipelineFactory
                .validateVertexStorageWrites(
                        request("shadow@2048x2048/1/126", blockModule(true, false), null), false));
    }

    @Test
    void nonWritableAndEmptyGeometryModulesPassOnAFeaturelessDevice() {
        assertDoesNotThrow(() -> PackPipelineFactory.validateVertexStorageWrites(
                request("shadow@2048x2048/1/126", plainModule(), imageModule(2, true)), false));
        assertDoesNotThrow(() -> PackPipelineFactory.validateVertexStorageWrites(
                request("shadow@2048x2048/1/126", plainModule(), new int[0]), false));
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
    void theContextQueriesAndEnablesTheFeatureExactlyOnce() throws IOException {
        String context = source("org/soutalab/facet/vulkan/VulkanContext.java");
        assertEquals(1, occurrences(context, "supportedFeatures.vertexPipelineStoresAndAtomics()"),
                "the device query reads vertexPipelineStoresAndAtomics exactly once");
        assertEquals(1, occurrences(context,
                        "enabledFeatures.vertexPipelineStoresAndAtomics("
                                + "this.vertexPipelineStoresAndAtomicsSupported)"),
                "the create info enables exactly the reported answer");
        assertTrue(context.contains("public boolean vertexPipelineStoresAndAtomicsEnabled()"),
                "the kept answer is published for the pack pipeline factory's gate");
    }

    @Test
    void theFactoryGatesVertexStorageBeforeAnyNativeWork() throws IOException {
        String factory = source("org/soutalab/facet/vulkan/pack/PackPipelineFactory.java");
        assertEquals(1, occurrences(factory, "validateVertexStorageWrites(request,"),
                "graphicsPipeline runs the vertex-storage gate exactly once, on its request");
        assertTrue(factory.contains("context.vertexPipelineStoresAndAtomicsEnabled()"),
                "the gate is fed by the context's kept device fact");
        assertTrue(factory.indexOf("validateVertexStorageWrites(request,")
                        < factory.indexOf("VulkanContext.createGraphicsPipelines"),
                "the gate sits before the native create call it protects");
    }
}

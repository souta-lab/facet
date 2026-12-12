package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The bindless array wiring slice's contracts, pinned by source reading in the house style
 * (see {@link Stage5Stage3WiringTest}): the connections this slice exists to make - the
 * array shader's record stride matching the writer's, the array twin derived from the
 * prepared pipeline, the capture resolving the index and flagging the entry, the frame-wide
 * pin being gone - are exactly the parts a device-less test cannot execute, so they are
 * pinned as source facts (structural: the code shape itself is the contract for
 * those device-bound seats, per AGENTS.md). Behaviour that CAN run headless lives
 * in the batch package's tests ({@code ImmediateBatcherFallbackTest},
 * {@code BatchPlanExecutorTest}) and in the executed seats below.
 */
class BindlessArrayWiringTest {

    private static final String BACKEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";
    private static final String PIPELINE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java";
    private static final String HOST =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateRecordsPipelines.java";
    private static final String BATCHER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/batch/ImmediateBatcher.java";
    private static final String EXECUTOR =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/batch/BatchPlanExecutor.java";
    private static final String STORE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/InstanceDataStore.java";
    private static final String ARRAY_SHADER =
            "facet-vulkan/src/main/shaders/immediate_tex_color_array.vert";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    private static int occurrences(String source, String needle) {
        int count = 0;
        for (int at = source.indexOf(needle); at >= 0; at = source.indexOf(needle, at + 1)) {
            count++;
        }
        return count;
    }

    /**
     * The stride fix the whole slice stands on: the array vertex shader's DrawRecord must
     * span the writer's full 256-byte stride (the two pads past 208), or every record after
     * the first is read 32 bytes early per step. The index seat stays at 216, the writer's
     * own offset.
     */
    @Test
    void arrayShaderDeclaresTheWritersFullStride() throws IOException {
        String shader = read(ARRAY_SHADER);
        assertTrue(shader.contains("vec4 u_RecordPad2;"),
                "the first pad past the old 224-byte form is declared");
        assertTrue(shader.contains("vec4 u_RecordPad3;"),
                "the second pad completes the 256-byte stride");
        assertTrue(shader.contains("256-byte stride"),
                "the stride comment names the writer's stride, not the stale 224");
        String store = read(STORE);
        assertTrue(store.contains("RECORD_BYTES = 256"), "the writer's stride is 256");
        assertTrue(store.contains("ARRAY_INDEX_OFFSET = 216"),
                "the writer stores the array index at 216");
        assertTrue(shader.contains("216"), "the shader's index seat comment names 216");
    }

    /**
     * The array twin is derived from the prepared pipeline instance, carriers copied, so a
     * group drawn through the prewarm's standard substitute twins THAT state, not the
     * nominal one.
     */
    @Test
    void arrayTwinIsDerivedFromThePreparedPipeline() throws IOException {
        String pipeline = read(PIPELINE);
        assertTrue(pipeline.contains(
                        "createArrayLike(\n            VulkanImmediateTextureRecordsPipeline like, long arraySetLayout)"),
                "the Like factory takes the prepared pipeline itself");
        assertTrue(pipeline.contains("pipeline.colorAttachments = like.colorAttachments;"),
                "the colour attachment count is copied, not defaulted");
        assertTrue(pipeline.contains("pipeline.arrayRecords = true;"),
                "the twin is the array variant");
        assertTrue(pipeline.contains("facet$bindlessArrayEligible()"),
                "the variant rejection matrix lives on the pipeline");
    }

    /** The host caches one array twin per records twin and releases them with the rest. */
    @Test
    void hostCachesAndReleasesArrayTwins() throws IOException {
        String host = read(HOST);
        assertTrue(host.contains("facet$arrayPipelineForBatch("),
                "the capture's accessor exists on the host");
        assertTrue(occurrences(host, "textureArrayPipelines") >= 4,
                "the cache is declared, read, filled and released");
        int release = host.indexOf("int facet$releaseAll()");
        assertTrue(release >= 0 && host.substring(release).contains("textureArrayPipelines"),
                "the release walk deletes the array twins");
    }

    /**
     * The capture: the index is resolved at capture (the group's own stamp is -1 by design),
     * the record write carries it, the flag reaches the batcher in both capture attempts,
     * and no per-texture binding is registered for an array capture.
     */
    @Test
    void captureResolvesTheIndexAndFlagsTheEntry() throws IOException {
        String backend = read(BACKEND);
        int capture = backend.indexOf("boolean facet$tryCaptureBatchGroup(");
        int intern = backend.indexOf("int facet$internBatchState(", capture);
        assertTrue(capture >= 0 && intern > capture, "the capture region is located");
        String body = backend.substring(capture, intern);
        assertTrue(body.contains("facet$bindlessIndex(this.owner.facet$registry().get(textureSlot), textureSlot)"),
                "the index is resolved at capture through the pure lookup");
        assertTrue(body.contains("facet$arrayPipelineForBatch(recordsTwin,"),
                "the array twin is resolved from the prepared twin");
        assertTrue(body.contains("this.drawRecords.record(push, arrayIndex, lightmapArrayIndex)"),
                "the record write carries the resolved indices (-1 on the per-texture form)");
        assertTrue(occurrences(body, "facet$captureBatchQuads(pipelineKey, stateKey, textureSlot, textureInRecord,") == 2
                        && occurrences(body, "recordIndex, ordered, distanceKey, mesh, residentOffset, vertices") == 2,
                "each capture attempt forwards the flag, record and distance");
        String dispatch = backend.substring(backend.indexOf("boolean facet$captureBatchQuads("), capture);
        assertTrue(dispatch.contains("textureInRecord, recordIndex, ordered, distanceKey, residentOffset")
                        && dispatch.contains("textureInRecord, recordIndex, ordered, distanceKey, vertices"),
                "the resident and copying routes both forward the flag, record and distance to the batcher");
        assertTrue(body.contains("if (!colour && !textureInRecord) {"),
                "an array capture registers no per-texture binding");
    }

    /**
     * The deviation this slice removes: no frame-wide bindless shape remains anywhere in
     * the production wiring - the batcher holds no such field, the backend sets none, and
     * the executor's signature carries no such argument. The truth is per entry.
     */
    @Test
    void theFrameWidePinIsGone() throws IOException {
        assertFalse(read(BACKEND).contains("setBindlessEnabled"),
                "the backend no longer pins the batcher to the per-texture shape");
        assertFalse(read(BATCHER).contains("bindlessEnabled"),
                "the batcher holds no frame-wide bindless flag");
        assertTrue(read(EXECUTOR).contains("public int execute(BatchPlan plan, DrawSink sink)"),
                "the executor takes no frame-wide shape argument");
        assertTrue(read(BACKEND).contains("int acceptedDraws = this.batchExecutor.execute(plan, this.batchDrawSink.reset(stack));"),
                "the flush hands the executor the plan and the sink only, and accounts by its verdict");
    }

    /** The route census carries the array count, so the verification leg can read the share. */
    @Test
    void censusCarriesTheArrayCount() throws IOException {
        String backend = read(BACKEND);
        assertTrue(backend.contains("\" arrayCaptured=\" + this.batchArrayCapturedGroups"),
                "the FACET_BATCH_ROUTE line prints the array-captured count");
        assertTrue(backend.contains("this.batchArrayCapturedGroups++;"),
                "the count is incremented on an array capture");
    }

    /**
     * The texture family answers its push size per variant, in the colour family's shape:
     * the array variant's fragment stage declares the family's 208-byte push block (it is
     * the one records-pair fragment that still reads the push range), the per-texture
     * variant declares none.
     */
    @Test
    void texturePipelineAnswersPushBytesPerVariant() throws IOException {
        String pipeline = read(PIPELINE);
        assertTrue(pipeline.contains("public int facet$pushConstantBytes()"),
                "the texture family carries the push-size answer, like the colour family's");
        assertTrue(pipeline.contains("return this.arrayRecords ? PUSH_CONSTANT_BYTES : 0;"),
                "the answer is the variant's own: the full block for the array variant, none otherwise");
        assertTrue(pipeline.contains("PUSH_CONSTANT_BYTES = 208"),
                "the block is the 208 bytes the array fragment's push range spans");
    }

    /**
     * The capture carries the array twin's push size into the entry's binding: without it
     * the sink never pushes and the array fragment draws with an unset push range (the
     * verification leg's VUID 08601). The per-texture form keeps the initial zero - beside
     * the initializer, only the item branch, the colour branch and the array adoption
     * assign the local.
     */
    @Test
    void captureCarriesTheArrayTwinsPushBytes() throws IOException {
        String backend = read(BACKEND);
        int capture = backend.indexOf("boolean facet$tryCaptureBatchGroup(");
        int intern = backend.indexOf("int facet$internBatchState(", capture);
        assertTrue(capture >= 0 && intern > capture, "the capture region is located");
        String body = backend.substring(capture, intern);
        int adopted = body.indexOf("captureTwin = arrayTwin;");
        int carried = body.indexOf("pushBytes = arrayTwin.facet$pushConstantBytes();");
        assertTrue(adopted >= 0 && carried > adopted,
                "adopting the array twin carries its push size into the entry's binding");
        assertEquals(1, occurrences(body, "pushBytes = value.pushBytes();"),
                "the item branch's assignment stands unchanged, the only one of its shape");
        assertEquals(1, occurrences(body, "pushBytes = value.facet$pushConstantBytes();"),
                "the colour branch's assignment stands unchanged, the only one of its shape");
        assertTrue(body.contains("int pushBytes = 0;"),
                "the per-texture form still starts from zero");
    }

    /**
     * The binding's premise, corrected with the fix: the array pair's fragment reads the
     * push range, so the old blanket claim that the texture pairs read everything through
     * varyings must not come back.
     */
    @Test
    void bindingPremiseNamesTheArrayPair() throws IOException {
        String backend = read(BACKEND);
        assertFalse(backend.contains("the texture, block and particle records pairs"),
                "the old premise lumped the texture family into the varying-only pairs");
        assertTrue(backend.contains("the texture family's bindless array pair"),
                "the corrected premise names the array pair as a pushing form");
    }

    private static final String BLOCK_PIPELINE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateBlockRecordsPipeline.java";
    private static final String PARTICLE_PIPELINE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateParticleRecordsPipeline.java";
    private static final String BLOCK_ARRAY_VERT =
            "facet-vulkan/src/main/shaders/immediate_block_array.vert";
    private static final String BLOCK_ARRAY_FRAG =
            "facet-vulkan/src/main/shaders/immediate_block_array.frag";
    private static final String PARTICLE_ARRAY_VERT =
            "facet-vulkan/src/main/shaders/immediate_particle_array.vert";
    private static final String PARTICLE_ARRAY_FRAG =
            "facet-vulkan/src/main/shaders/immediate_particle_array.frag";

    /**
     * Slice 1 of the Lane-2-wide bindless rollout: the writer gained the lightmap seat at
     * offset 220, directly after the diffuse seat at 216, inside the same 256-byte record.
     */
    @Test
    void storeCarriesTheLightmapIndexSeat() throws IOException {
        String store = read(STORE);
        assertTrue(store.contains("LIGHTMAP_INDEX_OFFSET = 220"),
                "the writer stores the lightmap array index at 220");
        assertTrue(store.contains("int record(ByteBuffer pushBlock, int arrayIndex, int lightmapArrayIndex)"),
                "the three-argument record write exists");
        assertTrue(store.contains("return record(pushBlock, arrayIndex, -1);"),
                "the two-argument form delegates with no lightmap index");
    }

    /** Both 2-texture families expose an array twin derived from the prepared pipeline. */
    @Test
    void blockAndParticleFamiliesExposeArrayTwins() throws IOException {
        for (String pipelinePath : new String[] {BLOCK_PIPELINE, PARTICLE_PIPELINE}) {
            String pipeline = read(pipelinePath);
            assertTrue(pipeline.contains("createArrayLike("), pipelinePath + " has the Like factory");
            assertTrue(pipeline.contains("facet$bindlessArrayEligible()"),
                    pipelinePath + " answers its own eligibility");
            assertTrue(pipeline.contains("return !this.arrayRecords;"),
                    pipelinePath + " refuses to twin an array twin");
            assertTrue(pipeline.contains("_ARRAY_VERTEX") && pipeline.contains("_ARRAY_FRAGMENT"),
                    pipelinePath + " selects the array shader pair in array mode");
        }
        String host = read(HOST);
        assertTrue(host.contains("facet$arrayBlockPipelineForBatch("), "the host resolves BLOCK array twins");
        assertTrue(host.contains("facet$arrayParticlePipelineForBatch("), "the host resolves PARTICLE array twins");
        assertEquals(1, occurrences(host, "VulkanImmediateBlockRecordsPipeline facet$arrayBlockPipelineForBatch("),
                "exactly one BLOCK array accessor definition");
        assertEquals(1, occurrences(host, "VulkanImmediateParticleRecordsPipeline facet$arrayParticlePipelineForBatch("),
                "exactly one PARTICLE array accessor definition");
        int release = host.indexOf("int facet$releaseAll()");
        assertTrue(release >= 0 && host.substring(release).contains("blockArrayPipelines")
                        && host.substring(release).contains("particleArrayPipelines"),
                "the release walk deletes both families' array twins");
    }

    /** The array shaders read both indices from the record and sample the shared array at set 0. */
    @Test
    void arrayShadersReadBothIndicesFromTheRecord() throws IOException {
        String blockVert = read(BLOCK_ARRAY_VERT);
        assertTrue(blockVert.contains("v_TextureIndex = floatBitsToInt(record.u_RecordPad6.z);"),
                "BLOCK reads the diffuse index at 216");
        assertTrue(blockVert.contains("v_LightmapIndex = floatBitsToInt(record.u_RecordPad6.w);"),
                "BLOCK reads the lightmap index at 220");
        String particleVert = read(PARTICLE_ARRAY_VERT);
        assertTrue(particleVert.contains("v_TextureIndex = floatBitsToInt(record.u_RecordPad.z);"),
                "PARTICLE reads the diffuse index at 216");
        assertTrue(particleVert.contains("v_LightmapIndex = floatBitsToInt(record.u_RecordPad.w);"),
                "PARTICLE reads the lightmap index at 220");
        for (String fragPath : new String[] {BLOCK_ARRAY_FRAG, PARTICLE_ARRAY_FRAG}) {
            String frag = read(fragPath);
            assertTrue(frag.contains("layout(set = 0, binding = 0) uniform sampler2D u_Textures[];"),
                    fragPath + " samples the shared bindless array");
            assertTrue(frag.contains("nonuniformEXT(v_TextureIndex)") && frag.contains("nonuniformEXT(v_LightmapIndex)"),
                    fragPath + " indexes both textures non-uniformly");
            assertFalse(frag.contains("binding = 1"), fragPath + " has no per-texture lightmap binding");
        }
    }

    /** The capture switches BLOCK and PARTICLE groups only when BOTH indices resolve. */
    @Test
    void captureRequiresBothIndicesForBlockAndParticle() throws IOException {
        String backend = read(BACKEND);
        int capture = backend.indexOf("boolean facet$tryCaptureBatchGroup(");
        int intern = backend.indexOf("int facet$internBatchState(", capture);
        assertTrue(capture >= 0 && intern > capture, "the capture region is located");
        String body = backend.substring(capture, intern);
        assertTrue(body.contains("facet$arrayBlockPipelineForBatch(blockTwin,"), "BLOCK groups resolve an array twin");
        assertTrue(body.contains("facet$arrayParticlePipelineForBatch(particleTwin,"), "PARTICLE groups resolve an array twin");
        assertEquals(2, occurrences(body, "if (resolved >= 0 && resolvedLightmap >= 0) {"),
                "both families switch only when diffuse and lightmap indices both resolve");
        assertTrue(body.contains("lightmapArrayIndex = resolvedLightmap;"),
                "the lightmap index reaches the record write");
    }

    private static final String ITEM_PIPELINE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateItemRecordsPipeline.java";

    /**
     * Slice 2 of the Lane-2 bindless rollout: every remaining textured/position variant of
     * {@code VulkanImmediateTextureRecordsPipeline} and both unlit/lit variants of
     * {@code VulkanImmediateItemRecordsPipeline} expose array twins, copy all variant carriers,
     * and skip per-texture descriptor pool allocation in array mode.
     */
    @Test
    void slice2CoversAllTextureVariantsAndItemFamily() throws IOException {
        String texture = read(PIPELINE);
        assertTrue(texture.contains("pipeline.lit = like.lit;")
                        && texture.contains("pipeline.texGen = like.texGen;")
                        && texture.contains("pipeline.combine4 = like.combine4;")
                        && texture.contains("pipeline.positionOnly = like.positionOnly;")
                        && texture.contains("pipeline.positionNoTexture = like.positionNoTexture;")
                        && texture.contains("pipeline.extraTrailingElementBytes = like.extraTrailingElementBytes;")
                        && texture.contains("pipeline.explicitStride = like.explicitStride;"),
                "texture createArrayLike copies every variant carrier");
        assertTrue(texture.contains("return !this.arrayRecords;"),
                "every texture-family variant is bindless-array eligible");
        assertTrue(texture.contains("if (!this.arrayRecords) {"),
                "texture array twins skip per-texture descriptor pool/set allocation");

        String item = read(ITEM_PIPELINE);
        assertTrue(item.contains("createArrayLike("), "ITEM exposes createArrayLike");
        assertTrue(item.contains("facet$bindlessArrayEligible()"), "ITEM answers its own eligibility");
        assertTrue(item.contains("if (this.arrayRecords) {\n            return 0;\n        }"),
                "ITEM array twins declare zero push constants");
        assertTrue(item.contains("IMMEDIATE_TEX_COLOR_LIT_ARRAY_VERTEX")
                        && item.contains("IMMEDIATE_TEX_COLOR_LIT_ARRAY_FRAGMENT"),
                "ITEM lit array twin selects its dedicated array shader pair");
        assertTrue(item.contains("if (!this.arrayRecords) {"),
                "ITEM array twins skip per-texture descriptor pool/set allocation");

        String host = read(HOST);
        assertTrue(host.contains("facet$arrayItemPipelineForBatch("), "the host resolves ITEM array twins");
        assertEquals(1, occurrences(host, "VulkanImmediateItemRecordsPipeline facet$arrayItemPipelineForBatch("),
                "exactly one ITEM array accessor definition");
        int release = host.indexOf("int facet$releaseAll()");
        assertTrue(release >= 0 && host.substring(release).contains("itemArrayPipelines"),
                "the release walk deletes ITEM array twins");

        String backend = read(BACKEND);
        int capture = backend.indexOf("boolean facet$tryCaptureBatchGroup(");
        int intern = backend.indexOf("int facet$internBatchState(", capture);
        String body = backend.substring(capture, intern);
        assertTrue(body.contains("facet$arrayItemPipelineForBatch(itemTwin,"),
                "ITEM groups resolve an array twin at capture");
        assertTrue(body.contains("boolean needsDiffuse = !recordsTwin.positionNoTexture();"),
                "textureless POSITION/POSITION_NORMAL variants do not require a diffuse slot");
        assertTrue(body.contains("boolean needsLightmap = recordsTwin.lit();"),
                "lit texture variants require a resolved lightmap slot");
    }

    /** Every Slice-1 and Slice-2 bindless array SPIR-V module compiles and loads with valid magic. */
    @Test
    void allLane2BindlessArraySpirvModulesLoad() {
        String[] modules = {
                SpirvShaders.IMMEDIATE_TEX_COLOR_ARRAY_VERTEX,
                SpirvShaders.IMMEDIATE_TEX_COLOR_ARRAY_FRAGMENT,
                SpirvShaders.IMMEDIATE_TEX_COLOR_ARRAY_FALLBACK_VERTEX,
                SpirvShaders.IMMEDIATE_TEX_COLOR_ARRAY_FALLBACK_FRAGMENT,
                SpirvShaders.IMMEDIATE_BLOCK_ARRAY_VERTEX,
                SpirvShaders.IMMEDIATE_BLOCK_ARRAY_FRAGMENT,
                SpirvShaders.IMMEDIATE_PARTICLE_ARRAY_VERTEX,
                SpirvShaders.IMMEDIATE_PARTICLE_ARRAY_FRAGMENT,
                SpirvShaders.IMMEDIATE_POSITION_TEX_ARRAY_VERTEX,
                SpirvShaders.IMMEDIATE_POSITION_TEX_ARRAY_FRAGMENT,
                SpirvShaders.IMMEDIATE_POSITION_NORMAL_LIT_ARRAY_VERTEX,
                SpirvShaders.IMMEDIATE_POSITION_TEX_NORMAL_LIT_ARRAY_VERTEX,
                SpirvShaders.IMMEDIATE_TEX_COLOR_NORMAL_LIT_ARRAY_VERTEX,
                SpirvShaders.IMMEDIATE_TEXGEN_ARRAY_VERTEX,
                SpirvShaders.IMMEDIATE_TEXGEN_ARRAY_FRAGMENT,
                SpirvShaders.IMMEDIATE_COMBINE4_ARRAY_VERTEX,
                SpirvShaders.IMMEDIATE_COMBINE4_ARRAY_FRAGMENT,
                SpirvShaders.IMMEDIATE_TEX_COLOR_LIT_ARRAY_VERTEX,
                SpirvShaders.IMMEDIATE_TEX_COLOR_LIT_ARRAY_FRAGMENT,
        };
        for (String name : modules) {
            java.nio.ByteBuffer code = SpirvShaders.load(name).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            assertTrue(code.remaining() >= 4, name + " compiled to nothing");
            assertEquals(0x07230203, code.getInt(0), name + " is not a SPIR-V module");
        }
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
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }

    @Test
    void writerStrideAndIndexSeatAreTheExecutedConstants() {
        assertEquals(256, InstanceDataStore.RECORD_BYTES,
                "the writer's record stride the array shader must span");
        assertEquals(0, InstanceDataStore.RECORD_BYTES % 16,
                "the stride keeps every record vec4-aligned");
        assertTrue(216 + 4 <= InstanceDataStore.RECORD_BYTES,
                "the array index word at 216 fits inside the record");
        assertEquals(0, 216 % 4, "the index seat is word-aligned");
    }

    @Test
    void arraySpirvModulesAreDistinctWellFormedHeaders() {
        String[] modules = {
                SpirvShaders.IMMEDIATE_TEX_COLOR_ARRAY_VERTEX,
                SpirvShaders.IMMEDIATE_TEX_COLOR_ARRAY_FRAGMENT,
                SpirvShaders.IMMEDIATE_BLOCK_ARRAY_VERTEX,
                SpirvShaders.IMMEDIATE_PARTICLE_ARRAY_VERTEX,
                SpirvShaders.IMMEDIATE_TEXGEN_ARRAY_VERTEX,
                SpirvShaders.IMMEDIATE_COMBINE4_ARRAY_VERTEX,
        };
        java.util.Set<String> names = new java.util.HashSet<>();
        java.util.Set<Integer> lengths = new java.util.HashSet<>();
        for (String name : modules) {
            assertTrue(names.add(name), "module names are distinct: " + name);
            java.nio.ByteBuffer code = SpirvShaders.load(name)
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN);
            assertEquals(0, code.remaining() % 4, name + " is word-aligned");
            assertTrue(code.remaining() >= 20, name + " carries a full SPIR-V header");
            assertEquals(0x07230203, code.getInt(0), name + " magic");
            assertTrue(code.getInt(4) != 0, name + " names a SPIR-V version");
            assertTrue(code.getInt(12) > 0, name + " declares a positive id bound");
            assertEquals(0, code.getInt(16), name + " reserved header word is zero");
            lengths.add(code.remaining());
        }
        assertTrue(lengths.size() > 1,
                "the family modules are not one module aliased under several names");
    }
}

package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BH-29: the normal-carrying layouts that are not ITEM - {@code POSITION_TEX_COLOR_NORMAL} (mod entities and
 * TESRs), {@code POSITION_TEX_NORMAL} (paintings, fireballs), {@code POSITION_NORMAL} (the missing-renderer
 * box) and the float-normal mod layout - were routed to the unlit textured pipeline, so their normals never
 * shaded anything. The fix gives each a lit variant of its own family's pipeline: the recorder attaches the
 * lighting payload, creation selects the lit form on the same state bit, and the vertex stage evaluates the
 * fixed-function lighting from the vertex normal.
 * <p>
 * What is pinned here is the wiring, in the house source-reading style (see {@link BatchSinkPushReadWiringTest}):
 * the payload rule's exact new shape, the creation dispatch, the standard-key follow, the prepare descriptor
 * choice and the array-twin refusal. The payload set itself is pinned as a value by
 * {@code VulkanImmediateFormatsLayoutTest.carriesNormalNamesExactlyTheLitCapableLayouts}; what a frame does
 * with the lit pipelines is a GPU leg's evidence, not this test's.
 * <p>
 * Structural pin note (AGENTS.md): the wiring pins below cover device-bound
 * creation/prepare/shader seats; the decisions they route on - the exact
 * carriesNormal set over every id, the standard key's lit follow for every
 * format, and the standard state's lighting seat - are executed directly here.
 */
class Bh29NormalLitContractTest {

    private static final String RECORDER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";
    private static final String DISPATCH =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateRecordsPipelines.java";
    private static final String TEXTURE_PIPELINE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java";
    private static final String SHADER_DIR = "facet-vulkan/src/main/shaders/";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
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
        return direct;
    }

    @Test
    void carriesNormalNamesExactlyFiveLayoutsOverEveryId() {
        java.util.Set<Integer> lit = new java.util.HashSet<>();
        for (int id = -2; id <= VulkanImmediateFormats.COUNT + 2; id++) {
            if (VulkanImmediateFormats.carriesNormal(id)) {
                lit.add(id);
            }
        }
        assertEquals(java.util.Set.of(
                        VulkanImmediateFormats.ITEM,
                        VulkanImmediateFormats.POSITION_TEX_COLOR_NORMAL,
                        VulkanImmediateFormats.POSITION_TEX_NORMAL,
                        VulkanImmediateFormats.POSITION_NORMAL,
                        VulkanImmediateFormats.POSITION_TEX_NORMAL_FLOAT),
                lit, "exactly ITEM plus the four BH-29 layouts carry a consumable normal");
        assertFalse(VulkanImmediateFormats.carriesNormal(VulkanImmediateFormats.BLOCK),
                "BLOCK's normal belongs to the block renderer's own lighting");
        assertFalse(VulkanImmediateFormats.carriesNormal(VulkanImmediateFormats.PARTICLE));
    }

    @Test
    void standardKeyFollowsLitBitOnlyForNormalFormats() throws Exception {
        Lane2ImmediateRecorder recorder = TestInstances.allocate(Lane2ImmediateRecorder.class);
        int[] litState = new int[16];
        litState[8] = 1;
        int[] unlitState = new int[16];
        for (int format = 1; format < VulkanImmediateFormats.COUNT; format++) {
            long litKey = recorder.facet$immediateStandardKey(format, 0L, litState);
            long unlitKey = recorder.facet$immediateStandardKey(format, 0L, unlitState);
            if (VulkanImmediateFormats.carriesNormal(format)) {
                assertNotEquals(unlitKey, litKey,
                        "format " + format + " must substitute the lit standard when lighting is on");
            } else {
                assertEquals(unlitKey, litKey,
                        "format " + format + " has no lit form; the lighting bit must not split its standard");
            }
            assertEquals(litKey, recorder.facet$immediateStandardKey(format, 0L, litState.clone()),
                    "the standard key is deterministic for format " + format);
        }
    }

    @Test
    void standardKeyToleratesShortStateAndPreservesKeyFlags() throws Exception {
        Lane2ImmediateRecorder recorder = TestInstances.allocate(Lane2ImmediateRecorder.class);
        int format = VulkanImmediateFormats.POSITION_TEX_NORMAL;
        long shortState = recorder.facet$immediateStandardKey(format, 0L, new int[8]);
        long unlit = recorder.facet$immediateStandardKey(format, 0L, new int[16]);
        assertEquals(unlit, shortState,
                "a state array too short to carry the lighting seat reads as unlit, never crashes");
        long flagged = recorder.facet$immediateStandardKey(format,
                Lane2ImmediateRecorder.LINE_KEY_BIT, new int[16]);
        assertTrue((flagged & Lane2ImmediateRecorder.LINE_KEY_BIT) != 0,
                "key flag bits ride through the standard substitution");
        assertEquals(unlit, flagged & ~Lane2ImmediateRecorder.LINE_KEY_BIT,
                "flags aside, the flagged key is the same standard");
    }

    @Test
    void standardStateLightingSeatIsStateIndexEight() {
        int[] lit = Lane2ImmediateRecorder.facet$immediateStandardState(1, true, false, false, true);
        int[] unlit = Lane2ImmediateRecorder.facet$immediateStandardState(1, true, false, false, false);
        assertEquals(16, lit.length);
        assertEquals(1, lit[8], "the lit standard carries lighting at state[8]");
        assertEquals(0, unlit[8]);
        for (int i = 0; i < lit.length; i++) {
            if (i != 8) {
                assertEquals(unlit[i], lit[i], "lit and unlit standards differ only at state[8], index " + i);
            }
        }
        assertNotEquals(
                Lane2ImmediateRecorder.facet$stateKey(VulkanImmediateFormats.POSITION_NORMAL, lit),
                Lane2ImmediateRecorder.facet$stateKey(VulkanImmediateFormats.POSITION_NORMAL, unlit),
                "the state key separates the lit standard from the unlit one");
    }

    /**
     * (d) The A1 rule in its own terms: the payload attaches under the normal-carrying predicate, not under
     * an ITEM-only test and not unconditionally - a payload on a family that reads 128..207 as fog is the
     * flat-sky failure, and the seat must keep refusing exactly those families.
     */
    @Test
    void payloadAttachesUnderTheNormalCarryingPredicate() throws IOException {
        String recorder = read(RECORDER);
        assertTrue(recorder.contains(
                        "this.currentGroupLightParams = VulkanImmediateFormats.carriesNormal(formatId)"),
                "the group-open seat attaches the payload under carriesNormal");
        assertFalse(recorder.contains(
                        "this.currentGroupLightParams = formatId == VulkanImmediateFormats.ITEM"),
                "the ITEM-only payload condition is gone");
    }

    /** (a) Creation: each normal format's factory call passes the state's lighting bit as its lit form. */
    @Test
    void normalFormatsBuildTheirLitFormOnTheLightingBit() throws IOException {
        String dispatch = read(DISPATCH);
        assertTrue(dispatch.contains("createForPositionTexColorNormal(b.context, colorFormat, depthFormat,"),
                "POSITION_TEX_COLOR_NORMAL still dispatches to its factory");
        assertTrue(dispatch.contains("createForPositionTexNormal(b.context, colorFormat, depthFormat,"),
                "POSITION_TEX_NORMAL still dispatches to its factory");
        assertTrue(dispatch.contains("createForPositionNormal(b.context, colorFormat, depthFormat,"),
                "POSITION_NORMAL still dispatches to its factory");
        assertTrue(dispatch.contains("createForPositionTexNormalFloat(b.context,"),
                "POSITION_TEX_NORMAL_FLOAT still dispatches to its factory");
        // Every one of the four calls ends in the lit argument: two close with it inline after targetColors,
        // two wrap it onto its own line.
        int inline = 0;
        for (int at = dispatch.indexOf("targetColors, state[8] != 0)"); at >= 0;
                at = dispatch.indexOf("targetColors, state[8] != 0)", at + 1)) {
            inline++;
        }
        int wrapped = 0;
        for (int at = dispatch.indexOf("targetColors,\n                    state[8] != 0)"); at >= 0;
                at = dispatch.indexOf("targetColors,\n                    state[8] != 0)", at + 1)) {
            wrapped++;
        }
        assertTrue(inline == 2, "two calls close with the lit argument inline, found " + inline);
        assertTrue(wrapped == 2, "two calls wrap the lit argument, found " + wrapped);
    }

    /** (a) Prepare: a lit textured pipeline is handed the pair set (texture and light map), the others the plain one. */
    @Test
    void litPipelinesTakeThePairDescriptorAtPrepare() throws IOException {
        String recorder = read(RECORDER);
        assertTrue(recorder.contains("value.lit()\n                    ? value.descriptorSetFor(texture, this.lightmapTexture)"),
                "a prepare branch selects the pair set for a lit pipeline");
        // The pair overload the branch calls is the textured pipeline's own (BH-29): before this fix the
        // class declared only the single-texture form.
        String pipeline = read(TEXTURE_PIPELINE);
        assertTrue(pipeline.contains(
                        "public long descriptorSetFor(VulkanGlTexture texture, VulkanGlTexture lightmap)"),
                "the textured pipeline declares the pair descriptor overload");
        assertTrue(pipeline.contains("long key = texture.key() * 31L + lightmap.key();"),
                "the pair set is keyed by the texture/light-map pair");
    }

    /**
     * The standard substitute follows the lit bit for every normal-carrying format: a payload-carrying batch
     * whose exact pipeline is still compiling must be drawn by the lit standard, never the unlit one.
     */
    @Test
    void standardKeyFollowsTheLitBitForNormalFormats() throws IOException {
        String recorder = read(RECORDER);
        assertTrue(recorder.contains(
                        "boolean lit = VulkanImmediateFormats.carriesNormal(format) && state.length > 8 && state[8] != 0;"),
                "facet$immediateStandardKey keys the standard's lit bit on carriesNormal");
    }

    /**
     * Slice 2 of the Lane-2 bindless rollout gave lit pipelines dedicated lit array vertex stages:
     * {@code createArrayLike} must preserve {@code like.lit} and {@code createPipeline} must select
     * the lit array vertex shader (never the unlit one) whenever {@code arrayRecords && lit}.
     */
    @Test
    void bindlessArrayPreservesLitStateAndSelectsLitArrayShaders() throws IOException {
        String pipeline = read(TEXTURE_PIPELINE);
        assertTrue(pipeline.contains("pipeline.lit = like.lit;"),
                "createArrayLike preserves the prepared pipeline's lit bit");
        assertTrue(pipeline.contains("SpirvShaders.IMMEDIATE_POSITION_NORMAL_LIT_ARRAY_VERTEX"),
                "POSITION_NORMAL lit array twin selects its dedicated lit array vertex shader");
        assertTrue(pipeline.contains("SpirvShaders.IMMEDIATE_POSITION_TEX_NORMAL_LIT_ARRAY_VERTEX"),
                "POSITION_TEX_NORMAL lit array twin selects its dedicated lit array vertex shader");
        assertTrue(pipeline.contains("SpirvShaders.IMMEDIATE_TEX_COLOR_NORMAL_LIT_ARRAY_VERTEX"),
                "POSITION_TEX_COLOR_NORMAL lit array twin selects its dedicated lit array vertex shader");
    }

    /**
     * (a) The three lit vertex shaders exist, read the lit record block (light-map coordinate at 208, fog at
     * 224/240), sample the light map at set 0 binding 1 and take the normal as an attribute - the seats the
     * pipelines' attribute declarations and descriptor layouts are built against.
     */
    @Test
    void litVertexShadersReadTheLitRecordBlock() throws IOException {
        String texColorNormal = read(SHADER_DIR + "immediate_tex_color_normal_lit_records.vert");
        String positionTexNormal = read(SHADER_DIR + "immediate_position_tex_normal_lit_records.vert");
        String positionNormal = read(SHADER_DIR + "immediate_position_normal_lit_records.vert");
        for (String shader : new String[] {texColorNormal, positionTexNormal, positionNormal}) {
            assertTrue(shader.contains("layout(set = 0, binding = 1) uniform sampler2D u_Lightmap;"),
                    "a lit vertex shader samples the light map at set 0 binding 1");
            assertTrue(shader.contains("u_LightCoordPad;      // 208"),
                    "a lit vertex shader reads the light-map coordinate at record offset 208");
            assertTrue(shader.contains("in vec3 a_Normal;"),
                    "a lit vertex shader declares the normal attribute");
            assertTrue(shader.contains("max(dot(n, record.u_Light0Dir.xyz), 0.0)"),
                    "a lit vertex shader evaluates the fixed-function diffuse term");
        }
        // The attribute locations each pipeline declares for its shader.
        assertTrue(texColorNormal.contains("layout(location = 3) in vec3 a_Normal;"),
                "POSITION_TEX_COLOR_NORMAL's normal is the fourth attribute");
        assertTrue(positionTexNormal.contains("layout(location = 2) in vec3 a_Normal;"),
                "the colourless textured normal is the third attribute");
        assertTrue(positionNormal.contains("layout(location = 1) in vec3 a_Normal;"),
                "POSITION_NORMAL's normal is the second attribute");
    }

    /** The lit pipeline declares the normal attribute at each layout's own offset, in its own type. */
    @Test
    void litPipelinesDeclareTheNormalAttributePerLayout() throws IOException {
        String pipeline = read(TEXTURE_PIPELINE);
        assertTrue(pipeline.contains(
                        "attributes.get(3).location(3).binding(0).format(VK_FORMAT_R8G8B8_SNORM).offset(24);"),
                "POSITION_TEX_COLOR_NORMAL's normal: SNORM at byte 24");
        assertTrue(pipeline.contains("VK_FORMAT_R32G32B32_SFLOAT : VK_FORMAT_R8G8B8_SNORM).offset(20);"),
                "the colourless pair's normal at byte 20, float for the mod layout and SNORM for vanilla's");
        assertTrue(pipeline.contains(
                        "attributes.get(1).location(1).binding(0).format(VK_FORMAT_R8G8B8_SNORM).offset(12);"),
                "POSITION_NORMAL's normal: SNORM at byte 12");
    }

    /**
     * (b) ITEM is untouched by the route change: its own pipeline class still builds its lit form from its
     * own lit records shaders, and its prepare branch still splits on its own lit bit.
     */
    @Test
    void itemKeepsItsOwnLitRoute() throws IOException {
        String itemPipeline = read(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateItemRecordsPipeline.java");
        assertTrue(itemPipeline.contains("IMMEDIATE_TEX_COLOR_LIT_RECORDS_VERTEX"),
                "the ITEM family still builds its lit vertex from its own shader");
        String recorder = read(RECORDER);
        assertTrue(recorder.contains("boolean itemLit = state.length > 8 && state[8] != 0;"),
                "the ITEM prepare branch still splits on its own lit bit");
    }
}

package org.soutalab.facet.vulkan;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;
import org.soutalab.facet.core.lod.LodTileDesc;
import org.soutalab.facet.vulkan.batch.DrawKeyRadixSort;
import org.soutalab.facet.vulkan.batch.DrawSortKey;
import org.soutalab.facet.vulkan.shader.ModShaderCompiler;
import org.soutalab.facet.vulkan.terrain.lane1.Lane1Shaders;
import org.soutalab.facet.vulkan.terrain.lane4.Lane4Shaders;
import org.soutalab.facet.vulkan.terrain.lane4.LodCullStage;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests pinning the rendering and performance bug fixes across Lane 1 Hi-Z SPD,
 * PackAttachments mipmap barriers, Lane 4 LOD AO/frustum/NaN guards, DrawKeyRadixSort,
 * and immediate/model lit vertex shaders.
 * <p>
 * Structural seats (per AGENTS.md): the PackAttachments barrier ordering and
 * the lit-shader zero-normal guard live behind a live device / in shader
 * source with no device-free execution seat, so those pins stay by source
 * shape. Everything with a pure seat - the radix sort, the far-frustum cull,
 * shader compilation to SPIR-V - is executed directly below.
 */
final class RenderPerfAuditFix1205ContractTest {

    @Test
    void hizSpdContinueDownsamplesSourceLevelAndCompiles() {
        assertTrue(Lane1Shaders.HIZ_SPD_CONTINUE.contains("ivec2 lo = p0 * 2;"),
                "HIZ_SPD_CONTINUE must downsample 2x2 (or 3x3 at odd edge) from sourceLevel into outMip0");
        assertFalse(Lane1Shaders.HIZ_SPD_CONTINUE.contains("texelFetch(sourceLevel, p0, 0)"),
                "HIZ_SPD_CONTINUE must not 1:1 copy sourceLevel into half-sized outMip0");
        byte[] spirv = ModShaderCompiler.compileCompute(Lane1Shaders.HIZ_SPD_CONTINUE);
        assertTrue(spirv.length > 0, "HIZ_SPD_CONTINUE must compile to valid SPIR-V");
    }

    @Test
    void lane4ShadersMirrorAoIndexGuardZeroSunAndCompile() {
        assertTrue(Lane4Shaders.LOD_VERTEX.contains("cIdx ^= 1u;"),
                "LOD_VERTEX must mirror AO corner index when U is mirrored");
        assertTrue(Lane4Shaders.LOD_FRAGMENT_PACK.contains("float sunLen2 = dot(pc.sunAndViewport.xyz, pc.sunAndViewport.xyz);"),
                "LOD_FRAGMENT_PACK must guard normalize(sunDir) against zero-length vectors");
        assertTrue(ModShaderCompiler.compile(Lane4Shaders.LOD_VERTEX, true).length > 0);
        assertTrue(ModShaderCompiler.compile(Lane4Shaders.LOD_FRAGMENT_PACK, false).length > 0);
    }

    @Test
    void lane4OptionAFarFrustumCullsBehindCameraAndKeepsAhead() throws Exception {
        Matrix4f proj = new Matrix4f().perspective((float) Math.toRadians(70.0), 16.0f / 9.0f, 16.0f, 1024.0f, true);
        Matrix4f mv = new Matrix4f().identity(); // looking along -Z
        float[] mvp = proj.mul(mv, new Matrix4f()).get(new float[16]);

        // Use reflection to call package-private Lane4LodFrontend.extractFarFrustum
        var m = org.soutalab.facet.vulkan.terrain.lane4.Lane4LodFrontend.class
                .getDeclaredMethod("extractFarFrustum", float[].class);
        m.setAccessible(true);
        FrustumPlanes frustum = (FrustumPlanes) m.invoke(null, (Object) mvp);

        int flags = LodTileDesc.packLodAndFlags(1, true, 0);
        int yBounds = LodTileDesc.packYBounds(0, 64);
        LodTileDesc ahead = new LodTileDesc(-32, 0, -256, flags, 0L, 0L, 10, 0, yBounds, 0);
        LodTileDesc behind = new LodTileDesc(-32, 0, 256, flags, 0L, 0L, 10, 0, yBounds, 0);
        LodCullStage.VisibleSet out = new LodCullStage.VisibleSet();
        LodCullStage.cull(new LodTileDesc[]{ahead, behind}, 2,
                new CameraPose(0, 64, 0, 0f, 0f), frustum, out, false);

        assertEquals(1, out.visibleTiles, "behind-camera LOD tile must be culled by Option A far frustum");
        assertEquals(0, out.opaqueSlots[0], "ahead tile (slot 0) must survive");
    }

    @Test
    void packAttachmentsBlitMipmapBatchesEntryBarrierAndRetiresToShaderRead() throws Exception {
        String src = Files.readString(Path.of(
                "src/main/java/org/soutalab/facet/vulkan/pack/PackAttachments.java"))
                .replace("\r\n", "\n");
        int genIdx = src.indexOf("private void generateMipmaps(");
        int spdIdx = src.indexOf("private void generateMipmapsSpd(");
        assertTrue(genIdx > 0 && spdIdx > genIdx);
        String body = src.substring(genIdx, spdIdx);
        assertTrue(body.contains("barrierLevels(cmd, target, image, 1, target.mipLevels - 1,"),
                "generateMipmaps must batch the destination levels into a single entry barrier");
        int flushIdx = body.indexOf("flushBarriers(cmd);");
        int blitIdx = body.indexOf("vkCmdBlitImage(cmd,");
        assertTrue(flushIdx > 0 && blitIdx > flushIdx,
                "generateMipmaps must flush the batched entry barrier before the first blit");
        int layoutIdx = body.lastIndexOf("image.layout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;");
        int lastFlushIdx = body.lastIndexOf("flushBarriers(cmd);");
        assertTrue(layoutIdx > 0 && lastFlushIdx > 0 && layoutIdx > lastFlushIdx,
                "generateMipmaps must flush the last level's barrier before returning in SHADER_READ_ONLY");
    }

    @Test
    void drawKeyRadixSortHandlesEdgeSizesAndSingleBucketPasses() {
        int[] empty = new int[0];
        DrawKeyRadixSort.sort(empty, new long[0], new long[0], 0, new int[0], new int[256]);

        int[] single = {0};
        DrawKeyRadixSort.sort(single, new long[]{42L}, new long[]{7L}, 1, new int[1], new int[256]);
        assertArrayEquals(new int[]{0}, single);

        // Identical primary keys, reversed secondary keys
        int n = 5;
        int[] order = {0, 1, 2, 3, 4};
        long k = DrawSortKey.encode(1, 5, 2, 0, 0);
        long p = DrawKeyRadixSort.primaryKey(k, false);
        long[] primary = {p, p, p, p, p};
        long[] secondary = {4, 3, 2, 1, 0};
        DrawKeyRadixSort.sort(order, primary, secondary, n, new int[n], new int[256]);
        assertArrayEquals(new int[]{4, 3, 2, 1, 0}, order);
    }

    @Test
    void allLitVertexShadersGuardZeroNormalsAgainstNaN() throws Exception {
        String[] shaders = {
                "src/main/shaders/immediate_tex_color_lit.vert",
                "src/main/shaders/immediate_tex_color_lit_array.vert",
                "src/main/shaders/immediate_tex_color_lit_records.vert",
                "src/main/shaders/immediate_position_normal_lit_array.vert",
                "src/main/shaders/immediate_position_normal_lit_records.vert",
                "src/main/shaders/immediate_position_tex_normal_lit_array.vert",
                "src/main/shaders/immediate_position_tex_normal_lit_records.vert",
                "src/main/shaders/immediate_tex_color_normal_lit_array.vert",
                "src/main/shaders/immediate_tex_color_normal_lit_records.vert",
                "src/main/shaders/model_instance.vert"
        };
        for (String shader : shaders) {
            String src = Files.readString(Path.of(shader));
            assertFalse(src.contains("normalize(a_Normal)"),
                    shader + " must guard a_Normal against zero-length NaN");
            assertTrue(src.contains("dot(a_Normal, a_Normal)"),
                    shader + " must check squared normal length before normalizing");
        }
    }

    @Test
    void drawKeyRadixSortMatchesUnsignedLexicographicReference() {
        java.util.Random random = new java.util.Random(1205L);
        for (int n : new int[]{2, 3, 17, 64, 255, 256, 257, 1000}) {
            int[] order = new int[n];
            long[] primary = new long[n];
            long[] secondary = new long[n];
            for (int i = 0; i < n; i++) {
                order[i] = i;
                // Small key spaces force ties, exercising the secondary key and stability.
                primary[i] = random.nextInt(8) - 4L;
                secondary[i] = random.nextInt(8) - 4L;
            }
            Integer[] expected = new Integer[n];
            for (int i = 0; i < n; i++) {
                expected[i] = i;
            }
            java.util.Arrays.sort(expected, (a, b) -> {
                int byPrimary = Long.compareUnsigned(primary[a], primary[b]);
                if (byPrimary != 0) {
                    return byPrimary;
                }
                int bySecondary = Long.compareUnsigned(secondary[a], secondary[b]);
                return bySecondary != 0 ? bySecondary : Integer.compare(a, b);
            });
            DrawKeyRadixSort.sort(order, primary, secondary, n, new int[n], new int[256]);
            for (int i = 0; i < n; i++) {
                assertEquals(expected[i].intValue(), order[i],
                        "n=" + n + " rank " + i + " must match the unsigned lexicographic order");
            }
        }
    }

    @Test
    void compiledShadersCarrySpirvMagic() {
        byte[][] modules = {
                ModShaderCompiler.compileCompute(Lane1Shaders.HIZ_SPD_CONTINUE),
                ModShaderCompiler.compile(Lane4Shaders.LOD_VERTEX, true),
                ModShaderCompiler.compile(Lane4Shaders.LOD_FRAGMENT_PACK, false),
        };
        for (byte[] module : modules) {
            assertTrue(module.length >= 20 && module.length % 4 == 0,
                    "a SPIR-V module is a whole number of words with a header");
            int magic = (module[0] & 0xFF) | ((module[1] & 0xFF) << 8)
                    | ((module[2] & 0xFF) << 16) | ((module[3] & 0xFF) << 24);
            assertEquals(0x07230203, magic, "the module starts with the SPIR-V magic number");
        }
    }
}

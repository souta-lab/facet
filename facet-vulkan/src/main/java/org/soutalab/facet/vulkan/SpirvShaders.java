package org.soutalab.facet.vulkan;

import org.lwjgl.system.MemoryUtil;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.soutalab.facet.core.DebugProps;

/**
 * Loads the SPIR-V modules of the native Vulkan terrain renderer from the classpath.
 * <p>
 * The modules are checked in as pre-compiled binaries under
 * {@code /org/soutalab/facet/vulkan/spirv/<name>.spv}. They are produced by the extracted
 * Khronos reference compiler with:
 *
 * <pre>
 * glslangValidator -V --target-env vulkan1.2 &lt;shader&gt; -o &lt;name&gt;.spv
 * </pre>
 *
 * from the sources in {@code facet-vulkan/src/main/shaders}. The resources live in the same
 * jar as this class, so nothing has to be shipped next to the mod.
 * <p>
 * The module is returned in native memory as a direct, read-only {@link ByteBuffer} whose
 * capacity is the exact module size in bytes, ready to be passed to
 * {@code VkShaderModuleCreateInfo.pCode(...)}. The caller owns that buffer and must release it
 * with {@link MemoryUtil#memFree(ByteBuffer)} once the {@code VkShaderModule} has been created
 * (the driver copies the code, so it may be freed immediately afterwards).
 */
public final class SpirvShaders {

    private static final boolean LOG_MODULES = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.shaderModules");
    private static final java.util.Set<String> LOGGED = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** Classpath name of the SOLID terrain pass vertex module. */

    public static final String SOLID_VERTEX = "terrain_solid.vert";
    /** Vertex module for the Tier-A 16-byte terrain format (stride 16, new architecture). */
    public static final String TERRAIN_A_VERTEX = "terrain_a.vert";
    /** Vertex module for the uncompressed VanillaLikeChunkVertex layout (stride 32). */
    public static final String SOLID_VERTEX_VANILLA = "terrain_solid_vanilla.vert";

    /**
     * Vertex module for Demonica's extended chunk vertex layout (stride 44): the vanilla-like base without
     * {@code a_RdhFactor}, whose value the extended encoder defines as zero for every vertex.
     */
    public static final String SOLID_VERTEX_EXTENDED = "terrain_solid_extended.vert";

    /** Classpath name of the SOLID terrain pass fragment module. */
    public static final String SOLID_FRAGMENT = "terrain_solid.frag";

    /** The record-reading form of the position-only variant: the sky, the stars and the horizon plane. */
    public static final String IMMEDIATE_POSITION_RECORDS_VERTEX = "immediate_position_records.vert";
    /** The record-reading form of the position-plus-texture variant: sky, clouds and the water surface. */
    public static final String IMMEDIATE_POSITION_TEX_RECORDS_VERTEX = "immediate_position_tex_records.vert";
    /** Record-reading fragment for the position-only variant, with the matte and fog taken from the record. */
    public static final String IMMEDIATE_POSITION_RECORDS_FRAGMENT = "immediate_position_records.frag";
    /** Early-Z opaque form of {@link #IMMEDIATE_POSITION_RECORDS_FRAGMENT} (alpha test disabled). */
    public static final String IMMEDIATE_POSITION_RECORDS_OPAQUE_FRAGMENT = "immediate_position_records_opaque.frag";
    /** Record-reading fragment for the position-plus-texture variant. */
    public static final String IMMEDIATE_POSITION_TEX_RECORDS_FRAGMENT = "immediate_position_tex_records.frag";
    /** Bindless array form of {@link #IMMEDIATE_POSITION_TEX_RECORDS_VERTEX}. */
    public static final String IMMEDIATE_POSITION_TEX_ARRAY_VERTEX = "immediate_position_tex_array.vert";
    /** Bindless array form of {@link #IMMEDIATE_POSITION_TEX_RECORDS_FRAGMENT}. */
    public static final String IMMEDIATE_POSITION_TEX_ARRAY_FRAGMENT = "immediate_position_tex_array.frag";
    /** Early-Z opaque form of {@link #IMMEDIATE_POSITION_TEX_ARRAY_FRAGMENT} (alpha test disabled). */
    public static final String IMMEDIATE_POSITION_TEX_ARRAY_OPAQUE_FRAGMENT = "immediate_position_tex_array_opaque.frag";

    /** Vertex module for the masked clear form: a fullscreen triangle from gl_VertexIndex alone. */
    public static final String CLEAR_MASK_VERTEX = "clear_mask.vert";

    /** Fragment module for the masked clear form: the push-constant clear colour on every output. */
    public static final String CLEAR_MASK_FRAGMENT = "clear_mask.frag";

    /** Fullscreen vertex module for the native panorama passes (#1609 step 3). */
    public static final String PANORAMA_FULLSCREEN_VERTEX = "panorama_fullscreen.vert";

    /** Fragment module sampling one layer of the panorama face array (#1609 step 3). */
    public static final String PANORAMA_FACES_FRAGMENT = "panorama_faces.frag";

    /** Fragment module for one native panorama blur iteration (#1609 step 3). */
    public static final String PANORAMA_BLUR_FRAGMENT = "panorama_blur.frag";

    /** Fragment module for the native panorama composite quad (#1609 step 3). */
    public static final String PANORAMA_COMPOSITE_FRAGMENT = "panorama_composite.frag";

    /** Vertex module for the dynamic (non-terrain) geometry of roadmap stages S4/S6. */
    public static final String UI_VERTEX = "ui_quad.vert";

    /** Fragment module for the dynamic (non-terrain) geometry of roadmap stages S4/S6. */
    public static final String UI_FRAGMENT = "ui_quad.frag";

    /** Vertex module for untextured immediate-mode geometry ({@code DefaultVertexFormats.POSITION_COLOR}). */
    public static final String IMMEDIATE_COLOR_VERTEX = "immediate_color.vert";
    /** The record-reading form of {@link #IMMEDIATE_COLOR_VERTEX}: the colour family, from the record buffer. */
    public static final String IMMEDIATE_COLOR_RECORDS_VERTEX = "immediate_color_records.vert";

    /**
     * The narrow-device form of {@link #IMMEDIATE_COLOR_RECORDS_VERTEX}: the same record reading, with the alpha
     * reference and the fog block emitted as flat outputs for a fragment stage that declares no push block, on a
     * device whose {@code maxPushConstantsSize} cannot host the full form's 208-byte range.
     */
    public static final String IMMEDIATE_COLOR_FALLBACK_VERTEX = "immediate_color_fallback.vert";
    /** The narrow-device form of {@link #IMMEDIATE_COLOR_FRAGMENT}: its inputs arrive as flat varyings, not push. */
    public static final String IMMEDIATE_COLOR_FALLBACK_FRAGMENT = "immediate_color_fallback.frag";

    /**
     * The record-reading form of {@link #IMMEDIATE_TEX_COLOR_VERTEX}: the same push block, taken from a storage buffer
     * indexed by {@code gl_InstanceIndex}. It is what an indirect multi-draw needs, because a run of groups that share a
     * material cannot share a push block.
     */
    public static final String IMMEDIATE_TEX_COLOR_RECORDS_VERTEX = "immediate_tex_color_records.vert";
    /**
     * The record-reading fragment: the alpha reference, the current colour, the alpha-test selector and the fog block
     * arrive per record through the vertex stage's flat outputs, so a run may merge groups that differ in them.
     */
    public static final String IMMEDIATE_TEX_COLOR_RECORDS_FRAGMENT = "immediate_tex_color_records.frag";
    /** The bindless form of {@link #IMMEDIATE_TEX_COLOR_RECORDS_VERTEX}: the texture index comes from the record. */
    public static final String IMMEDIATE_TEX_COLOR_ARRAY_VERTEX = "immediate_tex_color_array.vert";
    /** The bindless fragment: samples {@code u_Textures[v_TextureIndex]} instead of one bound texture. */
    public static final String IMMEDIATE_TEX_COLOR_ARRAY_FRAGMENT = "immediate_tex_color_array.frag";
    /** Early-Z opaque form of {@link #IMMEDIATE_TEX_COLOR_ARRAY_FRAGMENT} (alpha test disabled). */
    public static final String IMMEDIATE_TEX_COLOR_ARRAY_OPAQUE_FRAGMENT = "immediate_tex_color_array_opaque.frag";

    /**
     * The narrow-device form of {@link #IMMEDIATE_TEX_COLOR_ARRAY_VERTEX}: the same record reading, with the
     * alpha/colour, selector and fog inputs emitted as flat outputs for a fragment stage that declares no push
     * block, on a device whose {@code maxPushConstantsSize} cannot host the full form's 208-byte range.
     */
    public static final String IMMEDIATE_TEX_COLOR_ARRAY_FALLBACK_VERTEX = "immediate_tex_color_array_fallback.vert";
    /** The narrow-device form of {@link #IMMEDIATE_TEX_COLOR_ARRAY_FRAGMENT}: its inputs arrive as flat varyings. */
    public static final String IMMEDIATE_TEX_COLOR_ARRAY_FALLBACK_FRAGMENT = "immediate_tex_color_array_fallback.frag";

    /** The record-reading form of {@link #IMMEDIATE_TEX_COLOR_LIT_VERTEX}: the lit item family, from the record buffer. */
    public static final String IMMEDIATE_TEX_COLOR_LIT_RECORDS_VERTEX = "immediate_tex_color_lit_records.vert";
    /** Bindless array form of {@link #IMMEDIATE_TEX_COLOR_LIT_RECORDS_VERTEX} (ITEM lit). */
    public static final String IMMEDIATE_TEX_COLOR_LIT_ARRAY_VERTEX = "immediate_tex_color_lit_array.vert";
    /** Bindless array form of {@link #IMMEDIATE_TEX_COLOR_LIT_FRAGMENT} (ITEM lit, no push constants). */
    public static final String IMMEDIATE_TEX_COLOR_LIT_ARRAY_FRAGMENT = "immediate_tex_color_lit_array.frag";
    /** Early-Z opaque form of {@link #IMMEDIATE_TEX_COLOR_LIT_ARRAY_FRAGMENT} (alpha test disabled). */
    public static final String IMMEDIATE_TEX_COLOR_LIT_ARRAY_OPAQUE_FRAGMENT = "immediate_tex_color_lit_array_opaque.frag";

    /**
     * The lightmap-only form of {@link #IMMEDIATE_TEX_COLOR_RECORDS_VERTEX} (ITEM, item 29 (b)):
     * an unlit batch offered inside a light-map-enabled bracket - the first-person hand - is
     * modulated by the light map alone, with no fixed-function diffuse eval. Its fragment is
     * the lit family's, whose varyings this vertex emits.
     */
    public static final String IMMEDIATE_TEX_COLOR_LIGHTMAP_RECORDS_VERTEX = "immediate_tex_color_lightmap_records.vert";
    /** Bindless array form of {@link #IMMEDIATE_TEX_COLOR_LIGHTMAP_RECORDS_VERTEX} (ITEM lightmap-only). */
    public static final String IMMEDIATE_TEX_COLOR_LIGHTMAP_ARRAY_VERTEX = "immediate_tex_color_lightmap_array.vert";

    /**
     * The lit form of the {@code POSITION_TEX_COLOR_NORMAL} records vertex (BH-29): the family's own fragment
     * and varyings, with fixed-function lighting from the vertex normal read out of the lit record block.
     */
    public static final String IMMEDIATE_TEX_COLOR_NORMAL_LIT_RECORDS_VERTEX =
            "immediate_tex_color_normal_lit_records.vert";
    /** Bindless array form of {@link #IMMEDIATE_TEX_COLOR_NORMAL_LIT_RECORDS_VERTEX}. */
    public static final String IMMEDIATE_TEX_COLOR_NORMAL_LIT_ARRAY_VERTEX =
            "immediate_tex_color_normal_lit_array.vert";

    /**
     * The lit form of the colourless textured records vertex (BH-29), for {@code POSITION_TEX_NORMAL} and the
     * float-normal mod layout: lighting from the vertex normal, colour from the group's current colour.
     */
    public static final String IMMEDIATE_POSITION_TEX_NORMAL_LIT_RECORDS_VERTEX =
            "immediate_position_tex_normal_lit_records.vert";
    /** Bindless array form of {@link #IMMEDIATE_POSITION_TEX_NORMAL_LIT_RECORDS_VERTEX}. */
    public static final String IMMEDIATE_POSITION_TEX_NORMAL_LIT_ARRAY_VERTEX =
            "immediate_position_tex_normal_lit_array.vert";

    /** The lit form of the textureless {@code POSITION_NORMAL} records vertex (BH-29). */
    public static final String IMMEDIATE_POSITION_NORMAL_LIT_RECORDS_VERTEX =
            "immediate_position_normal_lit_records.vert";
    /** Bindless array form of {@link #IMMEDIATE_POSITION_NORMAL_LIT_RECORDS_VERTEX}. */
    public static final String IMMEDIATE_POSITION_NORMAL_LIT_ARRAY_VERTEX =
            "immediate_position_normal_lit_array.vert";

    /** Vertex module for the BLOCK-family immediate geometry (position, colour, texture, lightmap). */
    public static final String IMMEDIATE_BLOCK_VERTEX = "immediate_block.vert";

    /** Vertex module for the particle layout (position, texture, colour, lightmap - a different order from BLOCK). */
    public static final String IMMEDIATE_PARTICLE_VERTEX = "immediate_particle.vert";

    /** Fragment module for the particle layout, sampling both the texture and the lightmap. */
    public static final String IMMEDIATE_PARTICLE_FRAGMENT = "immediate_particle.frag";

    /** The record-reading form of {@link #IMMEDIATE_PARTICLE_VERTEX}: the particle family, from the record buffer. */
    public static final String IMMEDIATE_PARTICLE_RECORDS_VERTEX = "immediate_particle_records.vert";

    /** The record-reading form of {@link #IMMEDIATE_PARTICLE_FRAGMENT}. */
    public static final String IMMEDIATE_PARTICLE_RECORDS_FRAGMENT = "immediate_particle_records.frag";

    /** The bindless array form of {@link #IMMEDIATE_PARTICLE_RECORDS_VERTEX}: diffuse + lightmap indices from the record. */
    public static final String IMMEDIATE_PARTICLE_ARRAY_VERTEX = "immediate_particle_array.vert";

    /** The bindless array form of {@link #IMMEDIATE_PARTICLE_RECORDS_FRAGMENT}: samples {@code u_Textures[]}. */
    public static final String IMMEDIATE_PARTICLE_ARRAY_FRAGMENT = "immediate_particle_array.frag";

    /** Fragment module for the BLOCK-family immediate geometry, sampling both the texture and the lightmap. */
    public static final String IMMEDIATE_BLOCK_FRAGMENT = "immediate_block.frag";

    /** The record-reading form of {@link #IMMEDIATE_BLOCK_VERTEX}: the BLOCK family, from the record buffer. */
    public static final String IMMEDIATE_BLOCK_RECORDS_VERTEX = "immediate_block_records.vert";

    /** The record-reading form of {@link #IMMEDIATE_BLOCK_FRAGMENT}: the alpha reference arrives per record. */
    public static final String IMMEDIATE_BLOCK_RECORDS_FRAGMENT = "immediate_block_records.frag";

    /** The bindless array form of {@link #IMMEDIATE_BLOCK_RECORDS_VERTEX}: diffuse + lightmap indices from the record. */
    public static final String IMMEDIATE_BLOCK_ARRAY_VERTEX = "immediate_block_array.vert";

    /** The bindless array form of {@link #IMMEDIATE_BLOCK_RECORDS_FRAGMENT}: samples {@code u_Textures[]}. */
    public static final String IMMEDIATE_BLOCK_ARRAY_FRAGMENT = "immediate_block_array.frag";

    /** Vertex module for textured immediate-mode geometry ({@code DefaultVertexFormats.POSITION_TEX_COLOR}). */
    public static final String IMMEDIATE_TEX_COLOR_VERTEX = "immediate_tex_color.vert";

    /** Fragment module for textured immediate-mode geometry. */
    public static final String IMMEDIATE_TEX_COLOR_FRAGMENT = "immediate_tex_color.frag";

    /** Lit model display lists drawn as instances (VulkanModelInstances): records + texture array. */
    public static final String MODEL_INSTANCE_VERTEX = "model_instance.vert";
    /** The model instance fragment stage. */
    public static final String MODEL_INSTANCE_FRAGMENT = "model_instance.frag";
    /** Early-Z opaque form of {@link #MODEL_INSTANCE_FRAGMENT} (alpha test disabled). */
    public static final String MODEL_INSTANCE_OPAQUE_FRAGMENT = "model_instance_opaque.frag";

    /** POSITION_COLOR under texture-coordinate generation (NativeTexGen): the end portal and end gateway. */
    public static final String IMMEDIATE_TEXGEN_VERTEX = "immediate_texgen.vert";
    /** The texgen family's fragment stage: the projective divide, the modulate and the fog. */
    public static final String IMMEDIATE_TEXGEN_FRAGMENT = "immediate_texgen.frag";
    /** Bindless array form of {@code immediate_texgen_records.vert}. */
    public static final String IMMEDIATE_TEXGEN_ARRAY_VERTEX = "immediate_texgen_array.vert";
    /** Bindless array form of {@code immediate_texgen_records.frag}. */
    public static final String IMMEDIATE_TEXGEN_ARRAY_FRAGMENT = "immediate_texgen_array.frag";
    /** Bindless array form of {@code immediate_combine4_records.vert}. */
    public static final String IMMEDIATE_COMBINE4_ARRAY_VERTEX = "immediate_combine4_array.vert";
    /** Bindless array form of {@code immediate_combine4_records.frag}. */
    public static final String IMMEDIATE_COMBINE4_ARRAY_FRAGMENT = "immediate_combine4_array.frag";

    /** The record-reading form of {@link #IMMEDIATE_TEXGEN_VERTEX}: the generation rows come from the record. */
    public static final String IMMEDIATE_TEXGEN_RECORDS_VERTEX = "immediate_texgen_records.vert";

    /** The record-reading form of {@link #IMMEDIATE_TEXGEN_FRAGMENT}: the fog block arrives per record. */
    public static final String IMMEDIATE_TEXGEN_RECORDS_FRAGMENT = "immediate_texgen_records.frag";

    /**
     * Fragment module for the lit ITEM variant (BH-30's collision fix). It is the shared
     * {@link #IMMEDIATE_TEX_COLOR_FRAGMENT} without the fog input and fog math, because the lit family's push block
     * spends 128..215 on the lighting payload and the 80-byte fog block does not fit beside it on a 256-byte device.
     * The SPIR-V interface rule is per pipeline, so this fragment is what makes the lit variant's pipeline creation
     * legal again without moving any offset.
     */
    public static final String IMMEDIATE_TEX_COLOR_LIT_FRAGMENT = "immediate_tex_color_lit.frag";

    /** Vertex module for the lit variant - the fixed-function eval for the ITEM format's normal element. */
    public static final String IMMEDIATE_TEX_COLOR_LIT_VERTEX = "immediate_tex_color_lit.vert";

    /** Vertex module for textured geometry with no colour: {@code POSITION_TEX}, as {@code RenderGlobal} draws sky and clouds. */
    public static final String IMMEDIATE_POSITION_VERTEX = "immediate_position.vert";
    public static final String IMMEDIATE_POSITION_FRAGMENT = "immediate_position.frag";
    public static final String IMMEDIATE_POSITION_TEX_VERTEX = "immediate_position_tex.vert";

    /** The four-coordinate multi-unit combine ({@link VulkanImmediateFormats#COMBINE4}). */
    public static final String IMMEDIATE_COMBINE4_VERTEX = "immediate_combine4.vert";
    public static final String IMMEDIATE_COMBINE4_FRAGMENT = "immediate_combine4.frag";

    /** The record-reading form of {@link #IMMEDIATE_COMBINE4_VERTEX}: the combine selector comes from the record. */
    public static final String IMMEDIATE_COMBINE4_RECORDS_VERTEX = "immediate_combine4_records.vert";

    /** The record-reading form of {@link #IMMEDIATE_COMBINE4_FRAGMENT}: the combine is evaluated per record. */
    public static final String IMMEDIATE_COMBINE4_RECORDS_FRAGMENT = "immediate_combine4_records.frag";

    /** Fragment module for textured geometry with no colour. */
    public static final String IMMEDIATE_POSITION_TEX_FRAGMENT = "immediate_position_tex.frag";

    /** Fragment module for untextured immediate-mode geometry. */
    public static final String IMMEDIATE_COLOR_FRAGMENT = "immediate_color.frag";

    private static final String RESOURCE_DIRECTORY = "/org/soutalab/facet/vulkan/spirv/";
    private static final String RESOURCE_SUFFIX = ".spv";

    /** A SPIR-V module is a stream of 32-bit words; the header alone is 5 words. */
    private static final int MODULE_HEADER_BYTES = 5 * 4;

    private SpirvShaders() {
    }

    /**
     * Loads the SPIR-V module {@code <name>.spv} from the classpath into a direct, read-only
     * native buffer.
     *
     * @param name module name without the {@code .spv} suffix, for example {@link #SOLID_VERTEX}
     * @return a direct, read-only buffer holding the module; the caller must free it with
     *         {@link MemoryUtil#memFree(ByteBuffer)}
     * @throws IllegalStateException if the resource is missing, unreadable or not a valid SPIR-V module
     */
    public static ByteBuffer load(String name) {
        if (name == null) {
            throw new IllegalStateException("SPIR-V shader name must not be null");
        }

        String resource = RESOURCE_DIRECTORY + name + RESOURCE_SUFFIX;
        byte[] data = read(resource);
        if (LOG_MODULES && LOGGED.add(name)) {
            // A shader edit that changes nothing is either a cache or a wrong module; this names which module the GPU got.
            System.out.println("[Facet] FACET_SHADER_MODULE " + name + " bytes=" + data.length
                    + " crc=" + Integer.toHexString(java.util.Arrays.hashCode(data)));
        }

        if (data.length < MODULE_HEADER_BYTES || (data.length & 3) != 0) {
            throw new IllegalStateException("SPIR-V module " + resource + " is not a valid module: "
                    + data.length + " bytes (expected a non-empty multiple of 4, at least "
                    + MODULE_HEADER_BYTES + ")");
        }
        // Little-endian magic number 0x07230203, which is byte-order independent when read as words.
        if (data[0] != 0x03 || data[1] != 0x02 || data[2] != 0x23 || data[3] != 0x07) {
            throw new IllegalStateException("SPIR-V module " + resource
                    + " does not start with the SPIR-V magic number 0x07230203");
        }

        ByteBuffer buffer = MemoryUtil.memAlloc(data.length);
        try {
            MemoryUtil.memCopy(data, buffer);
            buffer.clear();
            ByteBuffer readOnly = buffer.asReadOnlyBuffer();
            readOnly.order(ByteOrder.nativeOrder());
            return readOnly;
        } catch (Throwable failure) {
            MemoryUtil.memFree(buffer);
            throw failure;
        }
    }

    /** {@return the embedded module's words}, for a caller that builds its own module rather than a buffer. */
    public static byte[] loadBytes(String name) {
        return read(RESOURCE_DIRECTORY + name + ".spv");
    }

    private static byte[] read(String resource) {
        InputStream stream = SpirvShaders.class.getResourceAsStream(resource);
        if (stream == null) {
            throw new IllegalStateException("Missing SPIR-V shader resource " + resource
                    + " on the classpath; the facet-vulkan jar must contain " + RESOURCE_DIRECTORY);
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(16384);
            byte[] chunk = new byte[8192];
            int count;
            while ((count = stream.read(chunk)) != -1) {
                out.write(chunk, 0, count);
            }
            return out.toByteArray();
        } catch (IOException cause) {
            throw new IllegalStateException("Failed to read SPIR-V shader resource " + resource, cause);
        } finally {
            try {
                stream.close();
            } catch (IOException ignored) {
                // Nothing useful can be done about a failing close on a classpath resource.
            }
        }
    }
}

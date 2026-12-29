package org.soutalab.facet.glcompat;
/*
 * Converted natively into facet from Angelica's GLSM (GTNewHorizons).
 * Original: com.gtnewhorizons.angelica.glsm (Angelica, LGPL-3.0).
 * License: LGPL-3.0 (with Mesa MIT pockets where the original file notes them).
 * See THIRD_PARTY_NOTICES.md. The supplier backend SPI (RenderBackend /
 * BackendManager) was NOT carried over; execution bottoms out on facet's
 * own DirectGlVulkanSink through DirectGlExecutor.
 */


import org.soutalab.facet.glcompat.ffp.ShaderManager;
import org.soutalab.facet.glcompat.ffp.VAOManager;
import org.soutalab.facet.glcompat.hooks.GLSMInitConfig;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.ARBImaging;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL40;
import org.soutalab.facet.glcompat.states.PixelStoreState;
import org.soutalab.facet.vulkan.GlDeviceLimits;
import org.soutalab.facet.vulkan.GlsmBufferState;
import org.soutalab.facet.vulkan.GlsmClientArrayState;

import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

import static org.soutalab.facet.glcompat.GLStateManager.ARRAY_QUERY_FLOAT_SCRATCH;
import static org.soutalab.facet.glcompat.GLStateManager.ARRAY_QUERY_SCRATCH_SIZE;
import static org.soutalab.facet.glcompat.GLStateManager.CLIENT_ATTRIB_STACK_DEPTH;
import static org.soutalab.facet.glcompat.GLStateManager.HAS_MULTIPLE_SET;
import static org.soutalab.facet.glcompat.GLStateManager.MAX_ATTRIB_STACK_DEPTH;
import static org.soutalab.facet.glcompat.GLStateManager.MAX_CLIP_PLANES;
import static org.soutalab.facet.glcompat.GLStateManager.MAX_COLOR_STACK_DEPTH;
import static org.soutalab.facet.glcompat.GLStateManager.MAX_LEGACY_TEXTURE_UNITS;
import static org.soutalab.facet.glcompat.GLStateManager.MAX_MODELVIEW_STACK_DEPTH;
import static org.soutalab.facet.glcompat.GLStateManager.MAX_PROJECTION_STACK_DEPTH;
import static org.soutalab.facet.glcompat.GLStateManager.MAX_TEXTURE_COORDS;
import static org.soutalab.facet.glcompat.GLStateManager.MAX_TEXTURE_STACK_DEPTH;
import static org.soutalab.facet.glcompat.GLStateManager.copyTrackedVector;
import static org.soutalab.facet.glcompat.GLStateManager.ctx;
import static org.soutalab.facet.glcompat.GLStateManager.rejectExitCapture;
import static org.soutalab.facet.glcompat.GLStateManager.drawFramebufferAttachmentSize;
import static org.soutalab.facet.glcompat.GLStateManager.getActiveTextureUnit;
import static org.soutalab.facet.glcompat.GLStateManager.getActiveTextureUnitForServerState;
import static org.soutalab.facet.glcompat.GLStateManager.getBoundTextureForServerState;
import static org.soutalab.facet.glcompat.GLStateManager.getBoundTextureForTargetForServerState;
import static org.soutalab.facet.glcompat.GLStateManager.getFogMode;
import static org.soutalab.facet.glcompat.GLStateManager.getListMode;
import static org.soutalab.facet.glcompat.GLStateManager.getMatrixStackDepth;
import static org.soutalab.facet.glcompat.GLStateManager.glGetBooleani_v;
import static org.soutalab.facet.glcompat.GLStateManager.glIsEnabled;
import static org.soutalab.facet.glcompat.GLStateManager.hasContext;
import static org.soutalab.facet.glcompat.GLStateManager.hintMode;
import static org.soutalab.facet.glcompat.GLStateManager.indexedIntegerOrBackend;
import static org.soutalab.facet.glcompat.GLStateManager.initConfig;
import static org.soutalab.facet.glcompat.GLStateManager.isCachingEnabled;
import static org.soutalab.facet.glcompat.GLStateManager.isEnableCap;
import static org.soutalab.facet.glcompat.GLStateManager.maxPointSize;
import static org.soutalab.facet.glcompat.GLStateManager.queryDriverVector;
import static org.soutalab.facet.glcompat.GLStateManager.shouldBypassCache;
import static org.soutalab.facet.glcompat.GLStateManager.widenFromFloat;
import static org.soutalab.facet.glcompat.backend.DirectGlExecutor.EXECUTOR;
import static org.soutalab.facet.glcompat.GLStateManager.requireContext;

public final class GLSMQueries {

    private GLSMQueries() {}

    private static boolean isEmulatedClipQuery(int pname) {
        return (pname == GL11.GL_MAX_CLIP_PLANES || ClipPlaneBooleanState.isClipPlane(pname))
            && RenderSystem.isClipDistanceEmulated();
    }

    /** Reads a full-width indexed offset or length from the active rendering backend. */
    public static long glGetInteger64i(int pname, int index) {
        rejectExitCapture();
        return EXECUTOR.getInteger64Indexed(pname, index);
    }

    public static boolean glGetBoolean(int pname) {
        rejectExitCapture();
        if (shouldBypassCache() && !isEmulatedClipQuery(pname)) {
            return EXECUTOR.getBoolean(pname);
        }
        if (ClipPlaneBooleanState.isClipPlane(pname)) {
            return ctx().clipPlaneStates[pname - GL11.GL_CLIP_PLANE0].isEnabled();
        }
        if (PixelStoreState.isKnownPname(pname)) {
            return glGetInteger(pname) != 0;
        }

        return switch (pname) {
            case GL11.GL_ALPHA_TEST -> ctx().alphaTest.isEnabled();
            case GL11.GL_AUTO_NORMAL -> ctx().autoNormalState.isEnabled();
            case GL11.GL_BLEND -> ctx().blendMode.isEnabled();
            case GL11.GL_COLOR_MATERIAL -> ctx().colorMaterial.isEnabled();
            case GL11.GL_COLOR_LOGIC_OP -> ctx().colorLogicOpState.isEnabled();
            case GL14.GL_COLOR_SUM -> ctx().colorSumState.isEnabled();
            case GL11.GL_CULL_FACE -> ctx().cullState.isEnabled();
            case GL11.GL_DEPTH_TEST -> ctx().depthTest.isEnabled();
            case GL11.GL_MAX_CLIP_PLANES -> true;
            case GL11.GL_DEPTH_WRITEMASK -> ctx().depthState.isMaskEnabled();
            case GL11.GL_DITHER -> ctx().ditherState.isEnabled();
            case GL11.GL_FOG -> ctx().fogMode.isEnabled();
            case GL11.GL_INDEX_LOGIC_OP -> ctx().indexLogicOpState.isEnabled();
            case GL11.GL_LIGHTING -> ctx().lightingState.isEnabled();
            case GL11.GL_LIGHT0 -> ctx().lightStates[0].isEnabled();
            case GL11.GL_LIGHT1 -> ctx().lightStates[1].isEnabled();
            case GL11.GL_LIGHT2 -> ctx().lightStates[2].isEnabled();
            case GL11.GL_LIGHT3 -> ctx().lightStates[3].isEnabled();
            case GL11.GL_LIGHT4 -> ctx().lightStates[4].isEnabled();
            case GL11.GL_LIGHT5 -> ctx().lightStates[5].isEnabled();
            case GL11.GL_LIGHT6 -> ctx().lightStates[6].isEnabled();
            case GL11.GL_LIGHT7 -> ctx().lightStates[7].isEnabled();
            case GL11.GL_LINE_SMOOTH -> ctx().lineSmoothState.isEnabled();
            case GL11.GL_LINE_STIPPLE -> ctx().lineStippleState.isEnabled();
            case GL11.GL_MAP1_COLOR_4 -> ctx().map1Color4State.isEnabled();
            case GL11.GL_MAP1_INDEX -> ctx().map1IndexState.isEnabled();
            case GL11.GL_MAP1_NORMAL -> ctx().map1NormalState.isEnabled();
            case GL11.GL_MAP1_TEXTURE_COORD_1 -> ctx().map1TextureCoord1State.isEnabled();
            case GL11.GL_MAP1_TEXTURE_COORD_2 -> ctx().map1TextureCoord2State.isEnabled();
            case GL11.GL_MAP1_TEXTURE_COORD_3 -> ctx().map1TextureCoord3State.isEnabled();
            case GL11.GL_MAP1_TEXTURE_COORD_4 -> ctx().map1TextureCoord4State.isEnabled();
            case GL11.GL_MAP1_VERTEX_3 -> ctx().map1Vertex3State.isEnabled();
            case GL11.GL_MAP1_VERTEX_4 -> ctx().map1Vertex4State.isEnabled();
            case GL11.GL_MAP2_COLOR_4 -> ctx().map2Color4State.isEnabled();
            case GL11.GL_MAP2_INDEX -> ctx().map2IndexState.isEnabled();
            case GL11.GL_MAP2_NORMAL -> ctx().map2NormalState.isEnabled();
            case GL11.GL_MAP2_TEXTURE_COORD_1 -> ctx().map2TextureCoord1State.isEnabled();
            case GL11.GL_MAP2_TEXTURE_COORD_2 -> ctx().map2TextureCoord2State.isEnabled();
            case GL11.GL_MAP2_TEXTURE_COORD_3 -> ctx().map2TextureCoord3State.isEnabled();
            case GL11.GL_MAP2_TEXTURE_COORD_4 -> ctx().map2TextureCoord4State.isEnabled();
            case GL11.GL_MAP2_VERTEX_3 -> ctx().map2Vertex3State.isEnabled();
            case GL11.GL_MAP2_VERTEX_4 -> ctx().map2Vertex4State.isEnabled();
            case GL13.GL_MULTISAMPLE -> ctx().multisampleState.isEnabled();
            case GL11.GL_NORMALIZE -> ctx().normalizeState.isEnabled();
            case GL11.GL_POINT_SMOOTH -> ctx().pointSmoothState.isEnabled();
            case GL11.GL_POLYGON_OFFSET_POINT -> ctx().polygonOffsetPointState.isEnabled();
            case GL11.GL_POLYGON_OFFSET_LINE -> ctx().polygonOffsetLineState.isEnabled();
            case GL11.GL_POLYGON_OFFSET_FILL -> ctx().polygonOffsetFillState.isEnabled();
            case GL11.GL_POLYGON_SMOOTH -> ctx().polygonSmoothState.isEnabled();
            case GL11.GL_POLYGON_STIPPLE -> ctx().polygonStippleState.isEnabled();
            case GL12.GL_RESCALE_NORMAL -> ctx().rescaleNormalState.isEnabled();
            case GL13.GL_SAMPLE_ALPHA_TO_COVERAGE -> ctx().sampleAlphaToCoverageState.isEnabled();
            case GL13.GL_SAMPLE_ALPHA_TO_ONE -> ctx().sampleAlphaToOneState.isEnabled();
            case GL13.GL_SAMPLE_COVERAGE -> ctx().sampleCoverageState.isEnabled();
            case GL13.GL_SAMPLE_COVERAGE_INVERT -> ctx().sampleCoverageInvert;
            case GL11.GL_SCISSOR_TEST -> ctx().scissorTest.isEnabled();
            case GL11.GL_STENCIL_TEST -> ctx().stencilTest.isEnabled();
            case GL11.GL_TEXTURE_1D -> ctx().textures.getTexture1DStates(ctx().activeTextureUnit.getValue()).isEnabled();
            case GL11.GL_TEXTURE_2D -> ctx().textures.getTextureUnitStates(GLSMTextures.textureEnableUnit()).isEnabled();
            case GL12.GL_TEXTURE_3D -> ctx().textures.getTexture3DStates(ctx().activeTextureUnit.getValue()).isEnabled();
            case GL13.GL_TEXTURE_CUBE_MAP -> ctx().textures.getTextureCubeMapStates(ctx().activeTextureUnit.getValue()).isEnabled();
            case GL11.GL_TEXTURE_GEN_S -> ctx().textures.getTexGenSStates(ctx().activeTextureUnit.getValue()).isEnabled();
            case GL11.GL_TEXTURE_GEN_T -> ctx().textures.getTexGenTStates(ctx().activeTextureUnit.getValue()).isEnabled();
            case GL11.GL_TEXTURE_GEN_R -> ctx().textures.getTexGenRStates(ctx().activeTextureUnit.getValue()).isEnabled();
            case GL11.GL_TEXTURE_GEN_Q -> ctx().textures.getTexGenQStates(ctx().activeTextureUnit.getValue()).isEnabled();
            case GL11.GL_LIGHT_MODEL_LOCAL_VIEWER -> ctx().lightModel.localViewer != 0.0f;
            case GL11.GL_LIGHT_MODEL_TWO_SIDE -> ctx().lightModel.twoSide != 0.0f;
            case GL20.GL_POINT_SPRITE -> ctx().pointSpriteState.isEnabled();
            case GL20.GL_VERTEX_PROGRAM_TWO_SIDE -> ctx().vertexProgramTwoSideState.isEnabled();
            case GL11.GL_EDGE_FLAG -> ctx().edgeFlagState.isEnabled();
            default -> {
                final int conv = VAOManager.pnameToConventional(pname, ctx().clientActiveTextureUnit);
                if (conv >= 0) yield ctx().vaos.isConventionalEnabled(conv);
                final int desc = LegacyQueries.desc(pname);
                yield desc != 0 ? LegacyQueries.getBoolean(ctx(), pname, desc) : EXECUTOR.getBoolean(pname);
            }
        };
    }

    public static void glGetBoolean(int pname, ByteBuffer params) {
        rejectExitCapture();
        if (shouldBypassCache() && !isEmulatedClipQuery(pname)) {
            EXECUTOR.getBoolean(pname, params);
            return;
        }

        switch (pname) {
            case GL11.GL_COLOR_WRITEMASK -> {
                final int pos = params.position();
                params.put(pos, (byte) (ctx().colorMask.red ? GL11.GL_TRUE : GL11.GL_FALSE));
                params.put(pos + 1, (byte) (ctx().colorMask.green ? GL11.GL_TRUE : GL11.GL_FALSE));
                params.put(pos + 2, (byte) (ctx().colorMask.blue ? GL11.GL_TRUE : GL11.GL_FALSE));
                params.put(pos + 3, (byte) (ctx().colorMask.alpha ? GL11.GL_TRUE : GL11.GL_FALSE));
            }
            default -> {
                if (!HAS_MULTIPLE_SET.contains(pname)) {
                    params.put(params.position(), (byte) (glGetBoolean(pname) ? GL11.GL_TRUE : GL11.GL_FALSE));
                } else if (!LegacyQueries.getBooleanv(ctx(), pname, params)) {
                    EXECUTOR.getBoolean(pname, params);
                }
            }
        }
    }

    public static int glGetInteger(int pname) {
        rejectExitCapture();
        if (shouldBypassCache() && !isEmulatedClipQuery(pname)) {
            return EXECUTOR.getInteger(pname);
        }

        if (isEnableCap(pname)) {
            return glIsEnabled(pname) ? GL11.GL_TRUE : GL11.GL_FALSE;
        }

        return switch (pname) {
            case GL11.GL_ALPHA_TEST_FUNC -> ctx().alphaState.getFunction();
            case GL11.GL_DEPTH_FUNC -> ctx().depthState.getFunc();
            case GL11.GL_DEPTH_WRITEMASK -> ctx().depthState.isMaskEnabled() ? 1 : 0;
            case GL11.GL_LIST_BASE -> ctx().listBase;
            case GL11.GL_LIST_INDEX -> DisplayListManager.getRecordingListId();
            case GL11.GL_LIST_MODE -> DisplayListManager.getListMode();
            case GL11.GL_MATRIX_MODE -> ctx().matrixMode.getMode();
            case GL11.GL_SHADE_MODEL -> ctx().shadeModelState.getValue();
            case GL11.GL_TEXTURE_BINDING_2D -> getBoundTextureForServerState();
            case GL11.GL_TEXTURE_BINDING_1D -> getBoundTextureForTargetForServerState(GL11.GL_TEXTURE_1D);
            case GL12.GL_TEXTURE_BINDING_3D -> getBoundTextureForTargetForServerState(GL12.GL_TEXTURE_3D);
            case GL13.GL_TEXTURE_BINDING_CUBE_MAP -> getBoundTextureForTargetForServerState(GL13.GL_TEXTURE_CUBE_MAP);
            case GL30.GL_TEXTURE_BINDING_1D_ARRAY -> getBoundTextureForTargetForServerState(GL30.GL_TEXTURE_1D_ARRAY);
            case GL30.GL_TEXTURE_BINDING_2D_ARRAY -> getBoundTextureForTargetForServerState(GL30.GL_TEXTURE_2D_ARRAY);
            case GL31.GL_TEXTURE_BINDING_RECTANGLE -> getBoundTextureForTargetForServerState(GL31.GL_TEXTURE_RECTANGLE);
            case GL31.GL_TEXTURE_BINDING_BUFFER -> getBoundTextureForTargetForServerState(GL31.GL_TEXTURE_BUFFER);
            case GL32.GL_TEXTURE_BINDING_2D_MULTISAMPLE -> getBoundTextureForTargetForServerState(GL32.GL_TEXTURE_2D_MULTISAMPLE);
            case GL32.GL_TEXTURE_BINDING_2D_MULTISAMPLE_ARRAY -> getBoundTextureForTargetForServerState(GL32.GL_TEXTURE_2D_MULTISAMPLE_ARRAY);
            case GL40.GL_TEXTURE_BINDING_CUBE_MAP_ARRAY -> getBoundTextureForTargetForServerState(GL40.GL_TEXTURE_CUBE_MAP_ARRAY);
            case GL13.GL_SAMPLE_COVERAGE_INVERT -> ctx().sampleCoverageInvert ? 1 : 0;
            case 0x8E72 -> ctx().patchVertices; // GL_PATCH_VERTICES (e192)
            case 0x8E4F -> ctx().provokingVertexMode; // GL_PROVOKING_VERTEX (q-1185)
            case 0x891A -> ctx().clampVertexColor;    // GL_CLAMP_VERTEX_COLOR
            case 0x891B -> ctx().clampFragmentColor;  // GL_CLAMP_FRAGMENT_COLOR
            case GL30.GL_CLAMP_READ_COLOR -> ctx().clampReadColor;
            case GL13.GL_ACTIVE_TEXTURE -> GL13.GL_TEXTURE0 + getActiveTextureUnitForServerState();
            case GL11.GL_COLOR_MATERIAL_FACE -> ctx().colorMaterialFace.getValue();
            case GL11.GL_COLOR_MATERIAL_PARAMETER -> ctx().colorMaterialParameter.getValue();
            case GL11.GL_MODELVIEW_STACK_DEPTH -> getMatrixStackDepth(ctx().modelViewMatrix);
            case GL11.GL_PROJECTION_STACK_DEPTH -> getMatrixStackDepth(ctx().projectionMatrix);
            case GL11.GL_TEXTURE_STACK_DEPTH -> getMatrixStackDepth(ctx().textures.getTextureUnitMatrix(getActiveTextureUnit()));
            case ARBImaging.GL_COLOR_MATRIX_STACK_DEPTH -> getMatrixStackDepth(ctx().colorMatrix);
            case ARBImaging.GL_MAX_COLOR_MATRIX_STACK_DEPTH -> MAX_COLOR_STACK_DEPTH;
            case GL11.GL_MAX_MODELVIEW_STACK_DEPTH -> MAX_MODELVIEW_STACK_DEPTH;
            case GL11.GL_MAX_PROJECTION_STACK_DEPTH -> MAX_PROJECTION_STACK_DEPTH;
            case GL11.GL_MAX_TEXTURE_STACK_DEPTH -> MAX_TEXTURE_STACK_DEPTH;
            case GL11.GL_MAX_ATTRIB_STACK_DEPTH -> MAX_ATTRIB_STACK_DEPTH;
            case GL11.GL_MAX_CLIENT_ATTRIB_STACK_DEPTH -> CLIENT_ATTRIB_STACK_DEPTH;
            case GL11.GL_ATTRIB_STACK_DEPTH -> ctx().attribDepth + DisplayListManager.virtualStateDepth(DisplayListManager.getRecordMode());
            case GL11.GL_CLIENT_ATTRIB_STACK_DEPTH -> ctx().clientAttribStackPointer;
            case GL11.GL_MAX_LIGHTS -> ctx().lightStates.length;
            case GL11.GL_MAX_CLIP_PLANES -> MAX_CLIP_PLANES;
            case GL20.GL_MAX_TEXTURE_COORDS -> MAX_TEXTURE_COORDS;
            case GL13.GL_MAX_TEXTURE_UNITS -> MAX_LEGACY_TEXTURE_UNITS;
            case GL13.GL_CLIENT_ACTIVE_TEXTURE -> GL13.GL_TEXTURE0 + ctx().clientActiveTextureUnit;
            case GL11.GL_RENDER_MODE -> FeedbackManager.getRenderMode();
            case GL20.GL_POINT_SPRITE_COORD_ORIGIN -> ctx().pointState.getSpriteCoordOrigin();
            case GL11.GL_FOG_HINT, GL11.GL_PERSPECTIVE_CORRECTION_HINT, GL11.GL_POINT_SMOOTH_HINT,
                 GL11.GL_LINE_SMOOTH_HINT, GL11.GL_POLYGON_SMOOTH_HINT, GL13.GL_TEXTURE_COMPRESSION_HINT,
                 GL14.GL_GENERATE_MIPMAP_HINT, GL20.GL_FRAGMENT_SHADER_DERIVATIVE_HINT -> hintMode(ctx(), pname);
            case GL11.GL_CULL_FACE_MODE -> ctx().polygonState.getCullFaceMode();
            case GL11.GL_FRONT_FACE -> ctx().polygonState.getFrontFace();
            case GL11.GL_POLYGON_MODE -> ctx().polygonState.getFrontMode();
            case GL11.GL_UNPACK_ALIGNMENT, GL11.GL_UNPACK_ROW_LENGTH, GL11.GL_UNPACK_SKIP_ROWS,
                 GL11.GL_UNPACK_SKIP_PIXELS, GL12.GL_UNPACK_IMAGE_HEIGHT, GL12.GL_UNPACK_SKIP_IMAGES,
                 GL11.GL_UNPACK_SWAP_BYTES, GL11.GL_UNPACK_LSB_FIRST,
                 GL11.GL_PACK_ALIGNMENT, GL11.GL_PACK_ROW_LENGTH, GL11.GL_PACK_SKIP_ROWS,
                 GL11.GL_PACK_SKIP_PIXELS, GL12.GL_PACK_IMAGE_HEIGHT, GL12.GL_PACK_SKIP_IMAGES,
                 GL11.GL_PACK_SWAP_BYTES, GL11.GL_PACK_LSB_FIRST ->
                GlsmBufferState.current().pixelStore(pname);

            case GL12.GL_LIGHT_MODEL_COLOR_CONTROL -> ctx().lightModel.colorControl;

            case GL14.GL_BLEND_DST_ALPHA -> ctx().blendState.getDstAlpha();
            case GL14.GL_BLEND_DST_RGB -> ctx().blendState.getDstRgb();
            case GL14.GL_BLEND_SRC_ALPHA -> ctx().blendState.getSrcAlpha();
            case GL14.GL_BLEND_SRC_RGB -> ctx().blendState.getSrcRgb();
            case GL14.GL_BLEND_EQUATION -> ctx().blendState.getEquationRgb();
            case GL20.GL_BLEND_EQUATION_ALPHA -> ctx().blendState.getEquationAlpha();

            // Legacy blend-factor aliases (GL_BLEND_SRC/GL_BLEND_DST) differ from the GL14 RGB
            // tokens and are rejected by the core-profile backend; map to the RGB factors.
            case GL11.GL_BLEND_SRC -> ctx().blendState.getSrcRgb();
            case GL11.GL_BLEND_DST -> ctx().blendState.getDstRgb();

            case GL11.GL_LOGIC_OP_MODE -> ctx().logicOpMode.getValue();
            case GL11.GL_DRAW_BUFFER -> EXECUTOR.getInteger(GL11.GL_DRAW_BUFFER);
            case GL11.GL_READ_BUFFER -> EXECUTOR.getInteger(GL11.GL_READ_BUFFER);

            case GL11.GL_STENCIL_FUNC -> ctx().stencilState.getFuncFront();
            case GL11.GL_STENCIL_REF -> ctx().stencilState.getRefFront();
            case GL11.GL_STENCIL_VALUE_MASK -> ctx().stencilState.getValueMaskFront();
            case GL11.GL_STENCIL_FAIL -> ctx().stencilState.getFailOpFront();
            case GL11.GL_STENCIL_PASS_DEPTH_FAIL -> ctx().stencilState.getZFailOpFront();
            case GL11.GL_STENCIL_PASS_DEPTH_PASS -> ctx().stencilState.getZPassOpFront();
            case GL11.GL_STENCIL_WRITEMASK -> ctx().stencilState.getWriteMaskFront();
            case GL11.GL_STENCIL_CLEAR_VALUE -> ctx().stencilState.getClearValue();
            // Back-face stencil pnames (GL20): answer from the same ledger as the front,
            // not the executor fallback, so both faces read one record.
            case 0x8800 -> ctx().stencilState.getFuncBack(); // GL_STENCIL_BACK_FUNC
            case 0x8801 -> ctx().stencilState.getFailOpBack(); // GL_STENCIL_BACK_FAIL
            case 0x8802 -> ctx().stencilState.getZFailOpBack(); // GL_STENCIL_BACK_PASS_DEPTH_FAIL
            case 0x8803 -> ctx().stencilState.getZPassOpBack(); // GL_STENCIL_BACK_PASS_DEPTH_PASS
            case 0x8CA3 -> ctx().stencilState.getRefBack(); // GL_STENCIL_BACK_REF
            case 0x8CA4 -> ctx().stencilState.getValueMaskBack(); // GL_STENCIL_BACK_VALUE_MASK
            case 0x8CA5 -> ctx().stencilState.getWriteMaskBack(); // GL_STENCIL_BACK_WRITEMASK

            case GL15.GL_ARRAY_BUFFER_BINDING -> ctx().boundVBO;
            case GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING -> ctx().vaos.boundEBO;
            case GL21.GL_PIXEL_UNPACK_BUFFER_BINDING -> ctx().boundPixelUnpackBuffer;
            case GL21.GL_PIXEL_PACK_BUFFER_BINDING -> ctx().boundPixelPackBuffer;
            case 0x8F36 -> ctx().boundCopyReadBuffer; // GL_COPY_READ_BUFFER_BINDING
            case 0x8F37 -> ctx().boundCopyWriteBuffer; // GL_COPY_WRITE_BUFFER_BINDING
            case 0x8A28 -> { // GL_UNIFORM_BUFFER_BINDING
                int bound = GlsmBufferState.current().bound(0x8A11);
                yield bound < 0 ? 0 : bound;
            }
            case 0x90D6 -> { // GL_SHADER_STORAGE_BUFFER_BINDING
                int bound = GlsmBufferState.current().bound(0x90D2);
                yield bound < 0 ? 0 : bound;
            }
            case 0x8CA7 -> GlsmClientArrayState.current().boundRenderbuffer(); // GL_RENDERBUFFER_BINDING

            case GL20.GL_CURRENT_PROGRAM -> ctx().activeProgram;

            case GL30.GL_VERTEX_ARRAY_BINDING -> ctx().boundVAO == ctx().defaultVAO ? 0 : ctx().boundVAO;

            case GL30.GL_DRAW_FRAMEBUFFER_BINDING -> ctx().drawFramebuffer;
            case GL30.GL_READ_FRAMEBUFFER_BINDING -> ctx().readFramebuffer;

            default -> switch (pname) {
                case GL11.GL_FOG_MODE -> ctx().fogState.getFogMode();
                case GL11.GL_LINE_STIPPLE_PATTERN -> ctx().lineState.getStipplePattern() & 0xFFFF;
                case GL11.GL_LINE_STIPPLE_REPEAT -> ctx().lineState.getStippleFactor();
                case GL11.GL_DEPTH_BITS -> drawFramebufferAttachmentSize(false);
                case GL11.GL_STENCIL_BITS -> drawFramebufferAttachmentSize(true);
                default -> {
                    final int field = VAOManager.clientArrayField(pname, ctx().clientActiveTextureUnit);
                    if (field >= 0 && (field & ~0xFF) != VAOManager.FIELD_POINTER) yield ctx().vaos.clientArrayParam(field);
                    final int desc = LegacyQueries.desc(pname);
                    yield desc != 0 ? LegacyQueries.getInteger(ctx(), pname, desc) : EXECUTOR.getInteger(pname);
                }
            };
        };
    }

    public static void glGetInteger(int pname, IntBuffer params) {
        rejectExitCapture();
        if (shouldBypassCache() && !isEmulatedClipQuery(pname)) {
            EXECUTOR.getInteger(pname, params);
            return;
        }

        switch (pname) {
            case GL11.GL_VIEWPORT -> ctx().viewportState.get(params);
            case GL11.GL_SCISSOR_BOX -> ctx().scissorState.get(params);
            case GL11.GL_COLOR_WRITEMASK -> {
                final int pos = params.position();
                params.put(pos, ctx().colorMask.red ? 1 : 0);
                params.put(pos + 1, ctx().colorMask.green ? 1 : 0);
                params.put(pos + 2, ctx().colorMask.blue ? 1 : 0);
                params.put(pos + 3, ctx().colorMask.alpha ? 1 : 0);
            }
            case GL11.GL_POLYGON_MODE -> {
                final int pos = params.position();
                params.put(pos, ctx().polygonState.getFrontMode());
                params.put(pos + 1, ctx().polygonState.getBackMode());
            }
            default -> {
                if (LegacyQueries.desc(pname) != 0) {
                    LegacyQueries.getIntegerv(ctx(), pname, params);
                } else if (HAS_MULTIPLE_SET.contains(pname)) {
                    EXECUTOR.getInteger(pname, params);
                } else {
                    params.put(params.position(), glGetInteger(pname));
                }
            }
        }
    }

    /**
     * Array flavour of {@link #glGetInteger(int, IntBuffer)}. Callers whose GL queries GLSM redirects
     * pass arrays, so this overload has to exist.
     *
     * <p>Only the elements the query produces are written, so the tail of a caller array keeps its own
     * values instead of what an earlier query left there: a single-valued pname fills one slot, a
     * tracked vector fills its own width (capped by {@code params.length}), and the driver answers a
     * pname GLSM does not track through a direct scratch cleared before the query.
     */
    public static void glGetInteger(int pname, int[] params) {
        rejectExitCapture();
        if (params.length == 0) return;
        if (shouldBypassCache() && !isEmulatedClipQuery(pname)) {
            queryDriverVector(pname, params);
            return;
        }

        switch (pname) {
            case GL11.GL_VIEWPORT, GL11.GL_SCISSOR_BOX -> copyTrackedVector(pname, 4, params);
            case GL11.GL_POLYGON_MODE -> copyTrackedVector(pname, 2, params);
            case GL11.GL_COLOR_WRITEMASK -> {
                final boolean[] mask = {ctx().colorMask.red, ctx().colorMask.green, ctx().colorMask.blue, ctx().colorMask.alpha};
                for (int i = 0; i < mask.length && i < params.length; i++) {
                    params[i] = mask[i] ? 1 : 0;
                }
            }
            default -> {
                if (LegacyQueries.desc(pname) != 0) {
                    LegacyQueries.getIntegerv(ctx(), pname, params);
                } else if (HAS_MULTIPLE_SET.contains(pname)) {
                    queryDriverVector(pname, params);
                } else {
                    params[0] = glGetInteger(pname);
                }
            }
        }
    }

    public static void glGetFloat(int pname, FloatBuffer params) {
        rejectExitCapture();
        if (shouldBypassCache() && !isEmulatedClipQuery(pname)) {
            EXECUTOR.getFloat(pname, params);
            return;
        }

        switch (pname) {
            case GL11.GL_MODELVIEW_MATRIX -> ctx().modelViewMatrix.get(params.position(), params);
            case GL11.GL_PROJECTION_MATRIX -> ctx().projectionMatrix.get(params.position(), params);
            case GL11.GL_TEXTURE_MATRIX -> ctx().textures.getTextureUnitMatrix(getActiveTextureUnit()).get(params.position(), params);
            case ARBImaging.GL_COLOR_MATRIX -> ctx().colorMatrix.get(params.position(), params);
            case GL11.GL_COLOR_CLEAR_VALUE -> ctx().clearColor.get(params);
            case GL11.GL_CURRENT_COLOR -> ctx().color.get(params);
            case GL14.GL_CURRENT_SECONDARY_COLOR -> ctx().secondaryColor.get(params);
            case GL11.GL_DEPTH_RANGE -> {
                final int pos = params.position();
                params.put(pos, (float) ctx().viewportState.depthRangeNear);
                params.put(pos + 1, (float) ctx().viewportState.depthRangeFar);
            }
            case GL14.GL_BLEND_COLOR -> {
                final int pos = params.position();
                params.put(pos, ctx().blendState.getBlendColorR());
                params.put(pos + 1, ctx().blendState.getBlendColorG());
                params.put(pos + 2, ctx().blendState.getBlendColorB());
                params.put(pos + 3, ctx().blendState.getBlendColorA());
            }
            case GL11.GL_CURRENT_NORMAL -> {
                final Vector3f normal = ShaderManager.getCurrentNormal();
                final int pos = params.position();
                params.put(pos, normal.x);
                params.put(pos + 1, normal.y);
                params.put(pos + 2, normal.z);
            }
            case GL11.GL_CURRENT_TEXTURE_COORDS -> {
                // Legacy GL reports the coordinates of the active texture unit; unit 1 is the
                // lightmap slot, whose per-vertex value lives in the brightness fields.
                final GLContextState glCtx = ctx();
                final int unit = glCtx.activeTextureUnit.getValue();
                final int pos = params.position();
                if (unit == 1) {
                    params.put(pos, glCtx.lastBrightnessX);
                    params.put(pos + 1, glCtx.lastBrightnessY);
                    params.put(pos + 2, 0.0f);
                    params.put(pos + 3, 1.0f);
                } else if (unit >= 0 && unit < glCtx.ffp.currentTexCoords.length) {
                    final Vector4f tc = glCtx.ffp.currentTexCoords[unit];
                    params.put(pos, tc.x);
                    params.put(pos + 1, tc.y);
                    params.put(pos + 2, tc.z);
                    params.put(pos + 3, tc.w);
                } else {
                    // Units beyond the tracked slots start at the GL initial value.
                    params.put(pos, 0.0f);
                    params.put(pos + 1, 0.0f);
                    params.put(pos + 2, 0.0f);
                    params.put(pos + 3, 1.0f);
                }
            }
            case GL11.GL_FOG_COLOR -> {
                final FloatBuffer fogBuf = ctx().fogState.getFogColorBuffer();
                final int pos = params.position();
                params.put(pos, fogBuf.get(0));
                params.put(pos + 1, fogBuf.get(1));
                params.put(pos + 2, fogBuf.get(2));
                params.put(pos + 3, fogBuf.get(3));
            }
            case GL11.GL_TEXTURE_ENV_COLOR -> {
                final var envState = ctx().textures.getTexEnvState(getActiveTextureUnit());
                final int pos = params.position();
                params.put(pos, envState.envColorR);
                params.put(pos + 1, envState.envColorG);
                params.put(pos + 2, envState.envColorB);
                params.put(pos + 3, envState.envColorA);
            }
            case GL11.GL_COLOR_WRITEMASK -> {
                final int pos = params.position();
                params.put(pos, ctx().colorMask.red ? 1.0f : 0.0f);
                params.put(pos + 1, ctx().colorMask.green ? 1.0f : 0.0f);
                params.put(pos + 2, ctx().colorMask.blue ? 1.0f : 0.0f);
                params.put(pos + 3, ctx().colorMask.alpha ? 1.0f : 0.0f);
            }
            case GL11.GL_LINE_WIDTH_RANGE, GL12.GL_ALIASED_LINE_WIDTH_RANGE -> {
                final int pos = params.position();
                params.put(pos, GlDeviceLimits.lineWidthMin());
                params.put(pos + 1, GlDeviceLimits.lineWidthMax());
            }
            case GL11.GL_POINT_SIZE_RANGE, GL12.GL_ALIASED_POINT_SIZE_RANGE -> {
                final int pos = params.position();
                params.put(pos, GlDeviceLimits.pointSizeRangeMin());
                params.put(pos + 1, GlDeviceLimits.pointSizeRangeMax());
            }
            case GL11.GL_LIGHT_MODEL_AMBIENT -> ctx().lightModel.ambient.get(params.position(), params);
            case GL14.GL_POINT_DISTANCE_ATTENUATION -> {
                final int pos = params.position();
                params.put(pos, ctx().pointState.getAttenuationConstant());
                params.put(pos + 1, ctx().pointState.getAttenuationLinear());
                params.put(pos + 2, ctx().pointState.getAttenuationQuadratic());
            }
            default -> {
                if (!HAS_MULTIPLE_SET.contains(pname)) {
                    params.put(params.position(), glGetFloat(pname));
                } else {
                    EXECUTOR.getFloat(pname, params);
                }
            }
        }
    }

    /**
     * Array flavour of {@link #glGetFloat(int, FloatBuffer)}. Callers whose GL queries GLSM redirects
     * pass arrays, so this overload has to exist. The scratch buffer is sized for the widest query GLSM
     * answers (a 4x4 matrix) so the backend can never overflow a shorter caller array.
     */
    public static void glGetFloat(int pname, float[] params) {
        if (params.length == 0) return;
        final FloatBuffer buffer = params.length <= ARRAY_QUERY_SCRATCH_SIZE
            ? ARRAY_QUERY_FLOAT_SCRATCH
            : BufferUtils.createFloatBuffer(params.length);
        buffer.clear();
        for (int i = 0; i < buffer.capacity(); i++) {
            buffer.put(i, 0.0f);
        }
        glGetFloat(pname, buffer);
        buffer.get(0, params, 0, params.length);
    }

    public static double glGetDouble(int pname) {
        rejectExitCapture();
        return switch (pname) {
            case GL11.GL_DEPTH_CLEAR_VALUE -> ctx().depthState.getClearValue();
            default -> glGetFloat(pname);
        };
    }

    public static void glGetDouble(int pname, DoubleBuffer params) {
        rejectExitCapture();
        final GLContextState glCtx = ctx();
        if (!isCachingEnabled() && !isEmulatedClipQuery(pname)) {
            EXECUTOR.getDouble(pname, params);
            return;
        }

        final int pos = params.position();
        switch (pname) {
            case GL11.GL_DEPTH_CLEAR_VALUE -> params.put(pos, glCtx.depthState.getClearValue());
            case GL11.GL_DEPTH_RANGE -> {
                params.put(pos, glCtx.viewportState.depthRangeNear);
                params.put(pos + 1, glCtx.viewportState.depthRangeFar);
            }
            case GL11.GL_MODELVIEW_MATRIX, GL11.GL_PROJECTION_MATRIX, GL11.GL_TEXTURE_MATRIX -> widenFromFloat(pname, params, 16);
            case GL11.GL_COLOR_CLEAR_VALUE, GL11.GL_CURRENT_COLOR, GL11.GL_CURRENT_TEXTURE_COORDS, GL11.GL_FOG_COLOR,
                GL11.GL_LIGHT_MODEL_AMBIENT, GL14.GL_BLEND_COLOR, GL14.GL_CURRENT_SECONDARY_COLOR,
                GL11.GL_TEXTURE_ENV_COLOR, GL11.GL_COLOR_WRITEMASK -> widenFromFloat(pname, params, 4);
            case GL11.GL_CURRENT_NORMAL, GL14.GL_POINT_DISTANCE_ATTENUATION -> widenFromFloat(pname, params, 3);
            case GL11.GL_LINE_WIDTH_RANGE, GL12.GL_ALIASED_LINE_WIDTH_RANGE -> widenFromFloat(pname, params, 2);
            case GL11.GL_CURRENT_INDEX, GL14.GL_CURRENT_FOG_COORDINATE -> widenFromFloat(pname, params, 1);
            default -> {
                if (!HAS_MULTIPLE_SET.contains(pname)) {
                    params.put(pos, glGetDouble(pname));
                } else {
                    EXECUTOR.getDouble(pname, params);
                }
            }
        }
    }

    public static void glGetDouble(int pname, double[] params) {
        final DoubleBuffer scratch = ctx().queryScratchDouble;
        final DoubleBuffer buf;
        if (params.length <= scratch.capacity()) {
            buf = scratch;
            buf.clear();
            buf.limit(params.length);
        } else {
            buf = BufferUtils.createDoubleBuffer(params.length);
        }
        glGetDouble(pname, buf);
        buf.position(0);
        buf.get(params);
    }

    public static float glGetFloat(int pname) {
        rejectExitCapture();
        if (shouldBypassCache() && !isEmulatedClipQuery(pname)) {
            return EXECUTOR.getFloat(pname);
        }
        if (isEnableCap(pname)) {
            return glIsEnabled(pname) ? 1.0F : 0.0F;
        }
        if (PixelStoreState.isKnownPname(pname)) {
            return (float) glGetInteger(pname);
        }

        return switch (pname) {
            case GL11.GL_ALPHA_TEST_REF -> ctx().alphaState.getReference();
            case GL11.GL_FOG_DENSITY -> ctx().fogState.getDensity();
            case GL11.GL_FOG_START -> ctx().fogState.getStart();
            case GL11.GL_FOG_END -> ctx().fogState.getEnd();
            case GL11.GL_DEPTH_CLEAR_VALUE -> (float) ctx().depthState.getClearValue();
            case GL11.GL_DEPTH_WRITEMASK -> ctx().depthState.isMaskEnabled() ? 1.0f : 0.0f;
            case GL11.GL_STENCIL_CLEAR_VALUE -> (float) ctx().stencilState.getClearValue();
            case GL11.GL_LINE_WIDTH -> ctx().lineState.getWidth();
            // The capture router answers the same constant for this pname; the two query stacks
            // must not disagree, and the device publication carries no line granularity.
            case GL11.GL_LINE_WIDTH_GRANULARITY -> 1.0f;
            case GL13.GL_SAMPLE_COVERAGE_VALUE -> ctx().sampleCoverageValue;
            case GL11.GL_CURRENT_INDEX -> ctx().currentIndex;
            case GL14.GL_CURRENT_FOG_COORDINATE -> ctx().currentFogCoordinate;
            case 0x8C37 -> ctx().minSampleShadingValue; // GL_MIN_SAMPLE_SHADING_VALUE (e192)
            case GL11.GL_MAX_CLIP_PLANES -> MAX_CLIP_PLANES;
            case GL11.GL_POINT_SIZE -> ctx().pointState.getSize();
            case GL14.GL_POINT_SIZE_MIN -> ctx().pointState.getMinSize();
            case GL14.GL_POINT_SIZE_MAX -> {
                final GLContextState glCtx = ctx();
                yield Float.isNaN(glCtx.pointState.getMaxSize()) ? maxPointSize() : glCtx.pointState.getMaxSize();
            }
            case GL14.GL_POINT_FADE_THRESHOLD_SIZE -> ctx().pointState.getFadeThreshold();
            default -> {
                final int desc = LegacyQueries.desc(pname);
                yield desc != 0 ? LegacyQueries.getFloat(ctx(), pname, desc) : EXECUTOR.getFloat(pname);
            }
        };
    }

    public static int glGetError() {
        rejectExitCapture();
        if (!EXECUTOR.hasContext()) return 0;
        final GLSMInitConfig config = initConfig;
        if (config != null && config.isNoErrorChecks()) return 0;
        return EXECUTOR.getError();
    }

    public static String glGetString(int pname) {
        rejectExitCapture();
        if (!EXECUTOR.hasContext()) return "no valid GL/render context";
        return EXECUTOR.getString(pname);
    }

    public static String glGetStringi(int name, int index) {
        // GL_EXTENSIONS is the one name this query defines; any other name
        // is GL_INVALID_ENUM, and an index outside the advertised
        // extension count is GL_INVALID_VALUE. Both used to answer ""
        // with GL_NO_ERROR. Refuse before the exit capture is rejected,
        // so a refused query moves no state and leaves the capture
        // valid; the "" answer stays, as the intern route expects a
        // real string for every dispatch.
        if (name != GL11.GL_EXTENSIONS) {
            EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
            return "";
        }
        if (index < 0 || index >= org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry
                .advertisedExtensions().size()) {
            EXECUTOR.recordError(GL11.GL_INVALID_VALUE);
            return "";
        }
        rejectExitCapture();
        if (!EXECUTOR.hasContext()) return "no valid GL/render context";
        return EXECUTOR.getStringi(name, index);
    }

    public static int glGetInteger(int pname, int index) {
        rejectExitCapture();
        return indexedIntegerOrBackend(pname, index);
    }

    public static void glGetBoolean(int pname, int index, ByteBuffer params) {
        glGetBooleani_v(pname, index, params);
    }

    public static void checkGLError() {
            final int error = glGetError();
            if (error != GL11.GL_NO_ERROR) {
                throw new IllegalStateException("OpenGL error: " + error);
            }
        }

    public static void glGenQueries(IntBuffer ids) { EXECUTOR.genQueries(ids); }

    public static void glGenQueries(int[] ids) {
            requireContext("glGenQueries");
            for (int i = 0; i < ids.length; i++) ids[i] = EXECUTOR.genQueries();
        }

    public static int glGenQueries() {
            requireContext("glGenQueries");
            return EXECUTOR.genQueries();
        }

    public static int glGetIntegeri(int pname, int index) {
        rejectExitCapture();
            return indexedIntegerOrBackend(pname, index);
        }

    public static void glGetIntegeri(int pname, int index, IntBuffer params) {
            glGetIntegeri_v(pname, index, params);
        }

    public static void glGetIntegeri_v(int pname, int index, IntBuffer params) {
        rejectExitCapture();
            params.put(params.position(), indexedIntegerOrBackend(pname, index));
        }

    public static void glGetIntegeri_v(int pname, int index, int[] params) {
            params[0] = indexedIntegerOrBackend(pname, index);
        }

    public static void glGetBooleani_v(int pname, int index, ByteBuffer params) {
        rejectExitCapture();
            params.put(params.position(), (byte) (indexedIntegerOrBackend(pname, index) != 0 ? GL11.GL_TRUE : GL11.GL_FALSE));
        }

    public static boolean glGetBooleani(int pname, int index) {
            return indexedIntegerOrBackend(pname, index) != 0;
        }

    public static void glGetBooleani(int pname, int index, ByteBuffer params) {
            glGetBooleani_v(pname, index, params);
        }

    public static void glBeginQuery(int target, int id) {
        rejectExitCapture();
        if (!DepthEcho.replaying()) EXECUTOR.beginQuery(target, id);
    }

    public static void glEndQuery(int target) {
        rejectExitCapture();
        if (!DepthEcho.replaying()) EXECUTOR.endQuery(target);
    }

    public static void glDeleteQueries(int id) { rejectExitCapture(); EXECUTOR.deleteQueries(id); }

    public static void glGetQueryObjectui(int id, int pname, IntBuffer params) { rejectExitCapture(); EXECUTOR.getQueryObjectui(id, pname, params); }

    public static int glGetQueryObjecti(int id, int pname) { rejectExitCapture(); return EXECUTOR.getQueryObjecti(id, pname); }

    public static void glQueryCounter(int id, int target) { rejectExitCapture(); EXECUTOR.queryCounter(id, target); }

    public static long glGetQueryObjectui64(int id, int pname) { rejectExitCapture(); return EXECUTOR.getQueryObjectui64(id, pname); }

    public static boolean glIsQuery(int query) { rejectExitCapture(); return EXECUTOR.isQuery(query); }
}

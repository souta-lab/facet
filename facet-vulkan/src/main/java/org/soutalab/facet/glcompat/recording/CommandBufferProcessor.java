package org.soutalab.facet.glcompat.recording;
/*
 * Converted natively into facet from Angelica's GLSM (GTNewHorizons).
 * Original: com.gtnewhorizons.angelica.glsm (Angelica, LGPL-3.0).
 * License: LGPL-3.0 (with Mesa MIT pockets where the original file notes them).
 * See THIRD_PARTY_NOTICES.md. The supplier backend SPI (RenderBackend /
 * BackendManager) was NOT carried over; execution bottoms out on facet's
 * own DirectGlVulkanSink through DirectGlExecutor.
 */


import org.soutalab.facet.glcompat.GLStateManager;
import org.soutalab.facet.glcompat.recording.commands.DisplayListCommand;
import org.joml.Matrix4f;

import java.nio.FloatBuffer;

public final class CommandBufferProcessor {
    private static final Matrix4f tempMatrix = new Matrix4f();

    private CommandBufferProcessor() {}

    /**
     * Copy a complete command (opcode already read) from raw to final buffer.
     */
    public static void copyCommand(CommandBuffer raw, CommandBuffer out) {
        final int opcode = raw.readInt();
        copyCommandData(opcode, raw, out);
    }

    /**
     * Copy command data based on opcode (opcode already consumed from raw).
     */
    public static void copyCommandData(int opcode, CommandBuffer raw, CommandBuffer out) {
        switch (opcode) {
            case GLCommand.ENABLE -> out.writeEnable(raw.readInt());
            case GLCommand.DISABLE -> out.writeDisable(raw.readInt());
            case GLCommand.ENABLE_I -> out.writeEnablei(raw.readInt(), raw.readInt());
            case GLCommand.DISABLE_I -> out.writeDisablei(raw.readInt(), raw.readInt());
            case GLCommand.CLEAR -> out.writeClear(raw.readInt());
            case GLCommand.CLEAR_STENCIL -> out.writeClearStencil(raw.readInt());
            case GLCommand.CULL_FACE -> out.writeCullFace(raw.readInt());
            case GLCommand.DEPTH_FUNC -> out.writeDepthFunc(raw.readInt());
            case GLCommand.SHADE_MODEL -> out.writeShadeModel(raw.readInt());
            case GLCommand.LOGIC_OP -> out.writeLogicOp(raw.readInt());
            case GLCommand.MATRIX_MODE -> out.writeMatrixMode(raw.readInt());
            case GLCommand.ACTIVE_TEXTURE -> out.writeActiveTexture(raw.readInt());
            case GLCommand.USE_PROGRAM -> out.writeUseProgram(raw.readInt());
            case GLCommand.PUSH_ATTRIB -> out.writePushAttrib(raw.readInt());
            case GLCommand.POP_ATTRIB -> { raw.readInt(); out.writePopAttrib(); }
            case GLCommand.LOAD_IDENTITY -> out.writeLoadIdentity();
            case GLCommand.PUSH_MATRIX -> out.writePushMatrix();
            case GLCommand.POP_MATRIX -> out.writePopMatrix();
            case GLCommand.STENCIL_MASK -> out.writeStencilMask(raw.readInt());
            case GLCommand.DEPTH_MASK -> out.writeDepthMask(raw.readInt() != 0);
            case GLCommand.FRONT_FACE -> out.writeFrontFace(raw.readInt());

            case GLCommand.BIND_TEXTURE -> out.writeBindTexture(raw.readInt(), raw.readInt());
            case GLCommand.POLYGON_MODE -> out.writePolygonMode(raw.readInt(), raw.readInt());
            case GLCommand.COLOR_MATERIAL -> out.writeColorMaterial(raw.readInt(), raw.readInt());
            case GLCommand.LINE_STIPPLE -> out.writeLineStipple(raw.readInt(), raw.readInt());
            case GLCommand.STENCIL_MASK_SEPARATE -> out.writeStencilMaskSeparate(raw.readInt(), raw.readInt());
            case GLCommand.FOGI -> out.writeFogi(raw.readInt(), raw.readInt());
            case GLCommand.HINT -> out.writeHint(raw.readInt(), raw.readInt());

            case GLCommand.STENCIL_FUNC -> out.writeStencilFunc(raw.readInt(), raw.readInt(), raw.readInt());
            case GLCommand.STENCIL_OP -> out.writeStencilOp(raw.readInt(), raw.readInt(), raw.readInt());
            case GLCommand.TEX_PARAMETERI -> out.writeTexParameteri(raw.readInt(), raw.readInt(), raw.readInt());

            case GLCommand.VIEWPORT -> out.writeViewport(raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt());
            case GLCommand.SCISSOR -> out.writeScissor(raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt());
            case GLCommand.BLEND_FUNC -> out.writeBlendFunc(raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt());
            case GLCommand.BLEND_FUNC_SEPARATE_I -> out.writeBlendFuncSeparatei(raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt());
            case GLCommand.BLEND_EQUATION -> out.writeBlendEquation(raw.readInt(), raw.readInt());
            case GLCommand.PIXEL_STORE_I -> out.writePixelStorei(raw.readInt(), raw.readInt());
            case GLCommand.BIND_MULTI_TEXTURE_EXT -> out.writeBindMultiTextureEXT(raw.readInt(), raw.readInt(), raw.readInt());
            case GLCommand.BLEND_EQUATION_SEPARATE_I -> out.writeBlendEquationSeparatei(raw.readInt(), raw.readInt(), raw.readInt());
            case GLCommand.COLOR_MASK -> out.writeColorMask(raw.readInt() != 0, raw.readInt() != 0, raw.readInt() != 0, raw.readInt() != 0);
            case GLCommand.COLOR_MASK_I -> out.writeColorMaski(raw.readInt(), raw.readInt() != 0, raw.readInt() != 0, raw.readInt() != 0, raw.readInt() != 0);
            case GLCommand.STENCIL_FUNC_SEPARATE -> out.writeStencilFuncSeparate(raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt());
            case GLCommand.STENCIL_OP_SEPARATE -> out.writeStencilOpSeparate(raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt());

            case GLCommand.POINT_SIZE -> out.writePointSize(raw.readFloat());
            case GLCommand.LINE_WIDTH -> out.writeLineWidth(raw.readFloat());
            case GLCommand.POLYGON_OFFSET -> out.writePolygonOffset(raw.readFloat(), raw.readFloat());
            case GLCommand.POLYGON_OFFSET_CLAMP -> out.writePolygonOffsetClamp(raw.readFloat(), raw.readFloat(), raw.readFloat());
            case GLCommand.SAMPLE_COVERAGE -> out.writeSampleCoverage(raw.readFloat(), raw.readInt() != 0);
            case GLCommand.PATCH_PARAMETERI -> out.writePatchParameteri(raw.readInt(), raw.readInt());
            case GLCommand.PATCH_PARAMETERFV -> out.writePatchParameterfv(raw.readInt(), readFloats(raw));
            case GLCommand.MIN_SAMPLE_SHADING -> out.writeMinSampleShading(raw.readFloat());
            case GLCommand.PRIMITIVE_BOUNDING_BOX -> out.writePrimitiveBoundingBox(
                raw.readFloat(), raw.readFloat(), raw.readFloat(), raw.readFloat(),
                raw.readFloat(), raw.readFloat(), raw.readFloat(), raw.readFloat());
            case GLCommand.PROVOKING_VERTEX -> out.writeProvokingVertex(raw.readInt());
            case GLCommand.CLAMP_COLOR -> out.writeClampColor(raw.readInt(), raw.readInt());
            case GLCommand.COPY_TEX_IMAGE_2D -> out.writeCopyTexImage2D(raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt());
            case GLCommand.COPY_TEX_SUB_IMAGE_2D -> out.writeCopyTexSubImage2D(raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt());
            case GLCommand.COPY_TEX_IMAGE_1D -> out.writeCopyTexImage1D(raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt());
            case GLCommand.COPY_TEX_SUB_IMAGE_1D -> out.writeCopyTexSubImage1D(raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt());
            case GLCommand.COPY_TEX_SUB_IMAGE_3D -> out.writeCopyTexSubImage3D(raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt());
            case GLCommand.TEX_IMAGE_2D_OFFSET -> out.writeTexImage2DOffset(raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt(), readOffset(raw));
            case GLCommand.TEX_SUB_IMAGE_2D_OFFSET -> out.writeTexSubImage2DOffset(raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt(), raw.readInt(), readOffset(raw));
            case GLCommand.COLOR -> out.writeColor(raw.readFloat(), raw.readFloat(), raw.readFloat(), raw.readFloat());
            case GLCommand.SECONDARY_COLOR -> out.writeSecondaryColor(raw.readFloat(), raw.readFloat(), raw.readFloat());
            case GLCommand.CLEAR_COLOR -> out.writeClearColor(raw.readFloat(), raw.readFloat(), raw.readFloat(), raw.readFloat());

            case GLCommand.CLEAR_DEPTH -> out.writeClearDepth(raw.readDouble());

            case GLCommand.BLEND_COLOR -> out.writeBlendColor(raw.readFloat(), raw.readFloat(), raw.readFloat(), raw.readFloat());

            case GLCommand.ALPHA_FUNC -> out.writeAlphaFunc(raw.readInt(), raw.readFloat());
            case GLCommand.FOGF -> out.writeFogf(raw.readInt(), raw.readFloat());
            case GLCommand.LIGHTF -> out.writeLightf(raw.readInt(), raw.readInt(), raw.readFloat());
            case GLCommand.LIGHT_MODELF -> out.writeLightModelf(raw.readInt(), raw.readFloat());
            case GLCommand.LIGHTI -> out.writeLighti(raw.readInt(), raw.readInt(), raw.readInt());
            case GLCommand.LIGHT_MODELI -> out.writeLightModeli(raw.readInt(), raw.readInt());
            case GLCommand.MATERIALF -> out.writeMaterialf(raw.readInt(), raw.readInt(), raw.readFloat());
            case GLCommand.TEX_PARAMETERF -> out.writeTexParameterf(raw.readInt(), raw.readInt(), raw.readFloat());

            case GLCommand.TRANSLATE -> out.writeTranslate(raw.readDouble(), raw.readDouble(), raw.readDouble());
            case GLCommand.ROTATE -> out.writeRotate(raw.readDouble(), raw.readDouble(), raw.readDouble(), raw.readDouble());
            case GLCommand.SCALE -> out.writeScale(raw.readDouble(), raw.readDouble(), raw.readDouble());
            case GLCommand.ORTHO -> out.writeOrtho(raw.readDouble(), raw.readDouble(), raw.readDouble(), raw.readDouble(), raw.readDouble(), raw.readDouble());
            case GLCommand.FRUSTUM -> out.writeFrustum(raw.readDouble(), raw.readDouble(), raw.readDouble(), raw.readDouble(), raw.readDouble(), raw.readDouble());

            case GLCommand.MULT_MATRIX -> out.writeMultMatrix(raw.readMatrix4f(tempMatrix));
            case GLCommand.LOAD_MATRIX -> out.writeLoadMatrix(raw.readMatrix4f(tempMatrix));

            // FloatBuffer commands (inline 4 floats max): prefix ints first, then the counted floats.
            case GLCommand.FOG -> out.writeFog(raw.readInt(), readFloats(raw));
            case GLCommand.LIGHT -> out.writeLight(raw.readInt(), raw.readInt(), readFloats(raw));
            case GLCommand.LIGHT_MODEL -> out.writeLightModel(raw.readInt(), readFloats(raw));
            case GLCommand.MATERIAL -> out.writeMaterial(raw.readInt(), raw.readInt(), readFloats(raw));

            case GLCommand.TEXENV_I -> out.writeTexEnvi(raw.readInt(), raw.readInt(), raw.readInt());
            case GLCommand.TEXENV_F -> out.writeTexEnvf(raw.readInt(), raw.readInt(), raw.readFloat());
            case GLCommand.TEXENV_FV -> out.writeTexEnv(raw.readInt(), raw.readInt(), readFloats(raw));
            case GLCommand.TEXENV_IV -> out.writeTexEnv(raw.readInt(), raw.readInt(), readInts(raw));
            case GLCommand.TEXGEN_I -> out.writeTexGeni(raw.readInt(), raw.readInt(), raw.readInt());
            case GLCommand.TEXGEN_FV -> out.writeTexGen(raw.readInt(), raw.readInt(), readFloats(raw));
            case GLCommand.TEXGEN_DV -> out.writeTexGen(raw.readInt(), raw.readInt(), readDoubles(raw));
            case GLCommand.TEXGEN_IV -> out.writeTexGen(raw.readInt(), raw.readInt(), readInts(raw));

            case GLCommand.CLIP_PLANE -> out.writeClipPlane(
                raw.readInt(), raw.readDouble(), raw.readDouble(), raw.readDouble(), raw.readDouble());

            case GLCommand.DRAW_RANGE -> out.writeDrawRange(raw.readInt());
            case GLCommand.CALL_LIST -> out.writeCallList(raw.readInt());
            case GLCommand.DRAW_ARRAYS -> out.writeDrawArrays(raw.readInt(), raw.readInt(), raw.readInt());
            case GLCommand.DRAW_BUFFER -> out.writeDrawBuffer(raw.readInt());
            case GLCommand.READ_BUFFER -> out.writeReadBuffer(raw.readInt());
            case GLCommand.DRAW_BUFFERS -> {
                final int count = raw.readInt();
                final java.nio.IntBuffer bufs = java.nio.IntBuffer.allocate(8);
                for (int i = 0; i < 8; i++) bufs.put(raw.readInt());
                bufs.flip();
                out.writeDrawBuffers(count, bufs);
            }
            case GLCommand.BIND_VBO -> out.writeBindVBO(raw.readInt());
            case GLCommand.BIND_VAO -> out.writeBindVAO(raw.readInt());

            // Complex object reference - transfer the object to output buffer
            case GLCommand.COMPLEX_REF -> {
                final int index = raw.readInt();
                final Object obj = raw.getComplexObject(index);
                out.writeComplexRef((DisplayListCommand) obj);
            }

            default -> GLStateManager.LOGGER.warn("[CommandBufferProcessor] Unknown opcode in buffer copy: {}", opcode);
        }
    }

    /** Reads a counted inline float block, flipped ready for the write side. */
    /** Reads a 64-bit buffer offset stored as a hi/lo int pair (the stream has no long form). */
    private static long readOffset(CommandBuffer raw) {
        final long hi = raw.readInt();
        final long lo = raw.readInt() & 0xFFFFFFFFL;
        return (hi << 32) | lo;
    }

    private static FloatBuffer readFloats(CommandBuffer raw) {
        final int count = raw.readInt();
        final FloatBuffer fb = FloatBuffer.allocate(count);
        for (int i = 0; i < count; i++) fb.put(raw.readFloat());
        fb.flip();
        return fb;
    }

    private static java.nio.IntBuffer readInts(CommandBuffer raw) {
        final int count = raw.readInt();
        final java.nio.IntBuffer ib = java.nio.IntBuffer.allocate(count);
        for (int i = 0; i < count; i++) ib.put(raw.readInt());
        ib.flip();
        return ib;
    }

    private static java.nio.DoubleBuffer readDoubles(CommandBuffer raw) {
        final int count = raw.readInt();
        final java.nio.DoubleBuffer db = java.nio.DoubleBuffer.allocate(count);
        for (int i = 0; i < count; i++) db.put(raw.readDouble());
        db.flip();
        return db;
    }
}

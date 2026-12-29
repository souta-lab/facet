package org.soutalab.facet.glcompat.recording;
/*
 * Converted natively into facet from Angelica's GLSM (GTNewHorizons).
 * Original: com.gtnewhorizons.angelica.glsm (Angelica, LGPL-3.0).
 * License: LGPL-3.0 (with Mesa MIT pockets where the original file notes them).
 * See THIRD_PARTY_NOTICES.md. The supplier backend SPI (RenderBackend /
 * BackendManager) was NOT carried over; execution bottoms out on facet's
 * own DirectGlVulkanSink through DirectGlExecutor.
 */


import org.soutalab.facet.glcompat.recording.commands.DisplayListCommand;
import org.soutalab.facet.glcompat.recording.commands.IndexedDrawBatchBuilder;
import org.soutalab.facet.glcompat.recording.commands.IndexedDrawCapture;
import org.joml.Matrix4f;

import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

/**
 * Records GL commands to a CommandBuffer during display list compilation.
 *
 * <p>Indexed draws are baked at record time into {@link IndexedDrawCapture}s held by
 * {@link #indexedDraws}; the command stream only carries their placeholder commands
 * (as complex refs). The captures are turned into shared VAO/VBO/EBO batches by
 * {@link IndexedDrawBatchBuilder#build()} when the list is finalized.
 */
public final class CommandRecorder {
    private final CommandBuffer buffer;
    private int commandCount;
    private final IndexedDrawBatchBuilder indexedDraws = new IndexedDrawBatchBuilder();
    private DisplayListCommand lastComplexCommand;
    private int lastComplexCommandEnd = -1;

    public CommandRecorder() {
        this.buffer = new CommandBuffer();
        this.commandCount = 0;
    }

    /**
     * Reports whether {@code command} is the most recently recorded command and nothing was recorded after it.
     * Callers use this to drop a state command that would repeat the current tail of the stream.
     */
    public boolean isLastCommand(DisplayListCommand command) {
        return commandCount == lastComplexCommandEnd && command.equals(lastComplexCommand);
    }

    public CommandBuffer getBuffer() {
        return buffer;
    }

    public int getCommandCount() {
        return commandCount;
    }

    public IndexedDrawBatchBuilder getIndexedDraws() {
        return indexedDraws;
    }

    public void free() {
        for (IndexedDrawCapture c : indexedDraws.getCaptures()) {
            c.freeBuffers();
        }
        buffer.free();
    }

    public void recordEnable(int cap) {
        track(() -> buffer.writeEnable(cap));
    }

    public void recordDisable(int cap) {
        track(() -> buffer.writeDisable(cap));
    }

    public void recordEnablei(int cap, int index) {
        track(() -> buffer.writeEnablei(cap, index));
    }

    public void recordDisablei(int cap, int index) {
        track(() -> buffer.writeDisablei(cap, index));
    }

    public void recordClear(int mask) {
        track(() -> buffer.writeClear(mask));
    }

    public void recordClearColor(float r, float g, float b, float a) {
        track(() -> buffer.writeClearColor(r, g, b, a));
    }

    public void recordClearDepth(double depth) {
        track(() -> buffer.writeClearDepth(depth));
    }

    public void recordBlendColor(float r, float g, float b, float a) {
        track(() -> buffer.writeBlendColor(r, g, b, a));
    }

    public void recordClearStencil(int s) {
        track(() -> buffer.writeClearStencil(s));
    }

    public void recordColor(float r, float g, float b, float a) {
        track(() -> buffer.writeColor(r, g, b, a));
    }

    public void recordSecondaryColor(float r, float g, float b) {
        track(() -> buffer.writeSecondaryColor(r, g, b));
    }

    public void recordColorMask(boolean r, boolean g, boolean b, boolean a) {
        track(() -> buffer.writeColorMask(r, g, b, a));
    }

    public void recordColorMaski(int index, boolean r, boolean g, boolean b, boolean a) {
        track(() -> buffer.writeColorMaski(index, r, g, b, a));
    }

    public void recordDepthMask(boolean flag) {
        track(() -> buffer.writeDepthMask(flag));
    }

    public void recordFrontFace(int mode) {
        track(() -> buffer.writeFrontFace(mode));
    }

    public void recordDepthFunc(int func) {
        track(() -> buffer.writeDepthFunc(func));
    }

    public void recordBlendFunc(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
        track(() -> buffer.writeBlendFunc(srcRgb, dstRgb, srcAlpha, dstAlpha));
    }

    public void recordBlendFuncSeparatei(int buf, int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
        track(() -> buffer.writeBlendFuncSeparatei(buf, srcRgb, dstRgb, srcAlpha, dstAlpha));
    }

    public void recordBlendEquationSeparatei(int buf, int modeRgb, int modeAlpha) {
        track(() -> buffer.writeBlendEquationSeparatei(buf, modeRgb, modeAlpha));
    }

    public void recordBlendEquation(int modeRgb, int modeAlpha) {
        track(() -> buffer.writeBlendEquation(modeRgb, modeAlpha));
    }

    public void recordPixelStorei(int pname, int param) {
        track(() -> buffer.writePixelStorei(pname, param));
    }

    public void recordBindMultiTextureEXT(int texunit, int target, int texture) {
        track(() -> buffer.writeBindMultiTextureEXT(texunit, target, texture));
    }

    public void recordAlphaFunc(int func, float ref) {
        track(() -> buffer.writeAlphaFunc(func, ref));
    }

    public void recordCullFace(int mode) {
        track(() -> buffer.writeCullFace(mode));
    }

    public void recordShadeModel(int mode) {
        track(() -> buffer.writeShadeModel(mode));
    }

    public void recordBindTexture(int target, int texture) {
        track(() -> buffer.writeBindTexture(target, texture));
    }

    public void recordTexParameteri(int target, int pname, int param) {
        track(() -> buffer.writeTexParameteri(target, pname, param));
    }

    public void recordTexParameterf(int target, int pname, float param) {
        track(() -> buffer.writeTexParameterf(target, pname, param));
    }

    public void recordMatrixMode(int mode) {
        track(() -> buffer.writeMatrixMode(mode));
    }

    public void recordLoadIdentity() {
        track(() -> buffer.writeLoadIdentity());
    }

    public void recordPushMatrix() {
        track(() -> buffer.writePushMatrix());
    }

    public void recordPopMatrix() {
        track(() -> buffer.writePopMatrix());
    }

    public void recordMultMatrix(Matrix4f matrix) {
        track(() -> buffer.writeMultMatrix(matrix));
    }

    public void recordLoadMatrix(Matrix4f matrix) {
        track(() -> buffer.writeLoadMatrix(matrix));
    }

    public void recordTranslate(double x, double y, double z) {
        track(() -> buffer.writeTranslate(x, y, z));
    }

    public void recordScale(double x, double y, double z) {
        track(() -> buffer.writeScale(x, y, z));
    }

    public void recordOrtho(double left, double right, double bottom, double top, double zNear, double zFar) {
        track(() -> buffer.writeOrtho(left, right, bottom, top, zNear, zFar));
    }

    public void recordFrustum(double left, double right, double bottom, double top, double zNear, double zFar) {
        track(() -> buffer.writeFrustum(left, right, bottom, top, zNear, zFar));
    }

    public void recordViewport(int x, int y, int width, int height) {
        track(() -> buffer.writeViewport(x, y, width, height));
    }

    public void recordScissor(int x, int y, int width, int height) {
        track(() -> buffer.writeScissor(x, y, width, height));
    }

    public void recordPointSize(float size) {
        track(() -> buffer.writePointSize(size));
    }

    public void recordLineWidth(float width) {
        track(() -> buffer.writeLineWidth(width));
    }

    public void recordLineStipple(int factor, int pattern) {
        track(() -> buffer.writeLineStipple(factor, pattern));
    }

    public void recordPolygonOffset(float factor, float units) {
        track(() -> buffer.writePolygonOffset(factor, units));
    }

    public void recordPolygonOffsetClamp(float factor, float units, float clamp) {
        track(() -> buffer.writePolygonOffsetClamp(factor, units, clamp));
    }

    public void recordSampleCoverage(float value, boolean invert) {
        track(() -> buffer.writeSampleCoverage(value, invert));
    }

    public void recordPatchParameteri(int pname, int value) {
        track(() -> buffer.writePatchParameteri(pname, value));
    }

    public void recordPatchParameterfv(int pname, FloatBuffer params) {
        track(() -> buffer.writePatchParameterfv(pname, params));
    }

    public void recordMinSampleShading(float value) {
        track(() -> buffer.writeMinSampleShading(value));
    }

    public void recordPrimitiveBoundingBox(float minX, float minY, float minZ, float minW,
                                            float maxX, float maxY, float maxZ, float maxW) {
        track(() -> buffer.writePrimitiveBoundingBox(minX, minY, minZ, minW, maxX, maxY, maxZ, maxW));
    }

    public void recordProvokingVertex(int mode) {
        track(() -> buffer.writeProvokingVertex(mode));
    }

    public void recordClampColor(int target, int mode) {
        track(() -> buffer.writeClampColor(target, mode));
    }

    public void recordCopyTexImage2D(int target, int level, int internalFormat, int x, int y, int width, int height, int border) {
        track(() -> buffer.writeCopyTexImage2D(target, level, internalFormat, x, y, width, height, border));
    }

    public void recordCopyTexSubImage2D(int target, int level, int xoffset, int yoffset, int x, int y, int width, int height) {
        track(() -> buffer.writeCopyTexSubImage2D(target, level, xoffset, yoffset, x, y, width, height));
    }

    public void recordCopyTexImage1D(int target, int level, int internalFormat, int x, int y, int width, int border) {
        track(() -> buffer.writeCopyTexImage1D(target, level, internalFormat, x, y, width, border));
    }

    public void recordCopyTexSubImage1D(int target, int level, int xoffset, int x, int y, int width) {
        track(() -> buffer.writeCopyTexSubImage1D(target, level, xoffset, x, y, width));
    }

    public void recordCopyTexSubImage3D(int target, int level, int xoffset, int yoffset, int zoffset, int x, int y, int width, int height) {
        track(() -> buffer.writeCopyTexSubImage3D(target, level, xoffset, yoffset, zoffset, x, y, width, height));
    }

    public void recordTexImage2DOffset(int target, int level, int internalformat, int width, int height, int border, int format, int type, long offset) {
        track(() -> buffer.writeTexImage2DOffset(target, level, internalformat, width, height, border, format, type, offset));
    }

    public void recordTexSubImage2DOffset(int target, int level, int xoffset, int yoffset, int width, int height, int format, int type, long offset) {
        track(() -> buffer.writeTexSubImage2DOffset(target, level, xoffset, yoffset, width, height, format, type, offset));
    }

    public void recordPolygonMode(int face, int mode) {
        track(() -> buffer.writePolygonMode(face, mode));
    }

    public void recordColorMaterial(int face, int mode) {
        track(() -> buffer.writeColorMaterial(face, mode));
    }

    public void recordLogicOp(int opcode) {
        track(() -> buffer.writeLogicOp(opcode));
    }

    public void recordActiveTexture(int texture) {
        track(() -> buffer.writeActiveTexture(texture));
    }

    public void recordUseProgram(int program) {
        track(() -> buffer.writeUseProgram(program));
    }

    public void recordPushAttrib(int mask) {
        track(() -> buffer.writePushAttrib(mask));
    }

    public void recordPopAttrib() {
        track(() -> buffer.writePopAttrib());
    }

    public void recordFogf(int pname, float param) {
        track(() -> buffer.writeFogf(pname, param));
    }

    public void recordFogi(int pname, int param) {
        track(() -> buffer.writeFogi(pname, param));
    }

    public void recordHint(int target, int mode) {
        track(() -> buffer.writeHint(target, mode));
    }

    public void recordFog(int pname, FloatBuffer params) {
        track(() -> buffer.writeFog(pname, params));
    }

    public void recordLightf(int light, int pname, float param) {
        track(() -> buffer.writeLightf(light, pname, param));
    }

    public void recordLighti(int light, int pname, int param) {
        track(() -> buffer.writeLighti(light, pname, param));
    }

    public void recordLight(int light, int pname, FloatBuffer params) {
        track(() -> buffer.writeLight(light, pname, params));
    }

    public void recordLightModelf(int pname, float param) {
        track(() -> buffer.writeLightModelf(pname, param));
    }

    public void recordLightModeli(int pname, int param) {
        track(() -> buffer.writeLightModeli(pname, param));
    }

    public void recordLightModel(int pname, FloatBuffer params) {
        track(() -> buffer.writeLightModel(pname, params));
    }

    public void recordMaterialf(int face, int pname, float val) {
        track(() -> buffer.writeMaterialf(face, pname, val));
    }

    public void recordMaterial(int face, int pname, FloatBuffer params) {
        track(() -> buffer.writeMaterial(face, pname, params));
    }

    public void recordTexEnvi(int target, int pname, int param) {
        track(() -> buffer.writeTexEnvi(target, pname, param));
    }

    public void recordTexEnvf(int target, int pname, float param) {
        track(() -> buffer.writeTexEnvf(target, pname, param));
    }

    public void recordTexEnv(int target, int pname, FloatBuffer params) {
        track(() -> buffer.writeTexEnv(target, pname, params));
    }

    public void recordTexEnv(int target, int pname, IntBuffer params) {
        track(() -> buffer.writeTexEnv(target, pname, params));
    }

    public void recordTexGeni(int coord, int pname, int param) {
        track(() -> buffer.writeTexGeni(coord, pname, param));
    }

    public void recordTexGen(int coord, int pname, FloatBuffer params) {
        track(() -> buffer.writeTexGen(coord, pname, params));
    }

    public void recordTexGen(int coord, int pname, DoubleBuffer params) {
        track(() -> buffer.writeTexGen(coord, pname, params));
    }

    public void recordTexGen(int coord, int pname, IntBuffer params) {
        track(() -> buffer.writeTexGen(coord, pname, params));
    }

    public void recordClipPlane(int plane, double a, double b, double c, double d) {
        track(() -> buffer.writeClipPlane(plane, a, b, c, d));
    }

    public void recordStencilFunc(int func, int ref, int mask) {
        track(() -> buffer.writeStencilFunc(func, ref, mask));
    }

    public void recordStencilFuncSeparate(int face, int func, int ref, int mask) {
        track(() -> buffer.writeStencilFuncSeparate(face, func, ref, mask));
    }

    public void recordStencilOp(int fail, int zfail, int zpass) {
        track(() -> buffer.writeStencilOp(fail, zfail, zpass));
    }

    public void recordStencilOpSeparate(int face, int sfail, int dpfail, int dppass) {
        track(() -> buffer.writeStencilOpSeparate(face, sfail, dpfail, dppass));
    }

    public void recordStencilMask(int mask) {
        track(() -> buffer.writeStencilMask(mask));
    }

    public void recordStencilMaskSeparate(int face, int mask) {
        track(() -> buffer.writeStencilMaskSeparate(face, mask));
    }

    public void recordCallList(int listId) {
        track(() -> buffer.writeCallList(listId));
    }

    public void recordDrawBuffer(int mode) {
        track(() -> buffer.writeDrawBuffer(mode));
    }

    public void recordReadBuffer(int mode) {
        track(() -> buffer.writeReadBuffer(mode));
    }

    public void recordDrawBuffers(int count, int buf) {
        track(() -> buffer.writeDrawBuffers(count, buf));
    }

    public void recordDrawBuffers(int count, IntBuffer bufs) {
        track(() -> buffer.writeDrawBuffers(count, bufs));
    }

    public void recordDrawArrays(int mode, int start, int count) {
        track(() -> buffer.writeDrawArrays(mode, start, count));
    }

    /**
     * Record a baked indexed draw: the capture owns the baked vertex/index data and its
     * placeholder goes into the command stream as a complex ref. The placeholder is
     * filled when the capture's batch is built at the end of compilation.
     */
    public void recordIndexedDrawCapture(IndexedDrawCapture capture) {
        indexedDraws.add(capture);
        track(() -> writeTrackedComplexRef(capture.placeholder));
    }

    public void recordBindVBO(int vbo) {
        track(() -> buffer.writeBindVBO(vbo));
    }

    public void recordBindVAO(int vao) {
        track(() -> buffer.writeBindVAO(vao));
    }

    public void recordComplexCommand(DisplayListCommand cmd) {
        track(() -> writeTrackedComplexRef(cmd));
    }

    /** Writes one command, then advances the count {@link #isLastCommand} compares against. */
    private void track(Runnable write) {
        write.run();
        commandCount++;
    }

    private void writeTrackedComplexRef(DisplayListCommand cmd) {
        buffer.writeComplexRef(cmd);
        lastComplexCommand = cmd;
        lastComplexCommandEnd = commandCount + 1;
    }
}

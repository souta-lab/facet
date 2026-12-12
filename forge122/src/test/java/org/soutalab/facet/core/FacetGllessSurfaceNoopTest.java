package org.soutalab.facet.core;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DP-08: the transformer's no-op set and the hint's instanced drops are counted by name, by default.
 * <p>
 * The no-op set answered with a plain return and no counter; the instanced entry points dropped any count
 * other than one in silence. Both losses were invisible in exactly the way this audit keeps finding - a
 * reader could not distinguish "never called" from "called and swallowed". These tests pin the counting
 * doors (the hint's per-id and per-name counters) and, as source contracts, the wiring that feeds them:
 * the rewrite branch that emits the count before its return, and the surface report's two lines.
 * <p>
 * Structural-pin label (AGENTS.md, issue #451): the route-table tests below are source-string
 * pins, kept because the transformer's route table coverage is itself the contract - which GL
 * names route to which hint seat and which stay in the counted no-op set - and because the
 * routes land in converter classes this module's test classpath cannot load. The counting
 * doors and every hint seat that can run device-free are executed directly (the census tests
 * at the top and the execution tests at the bottom); only the game/device-bound route wiring
 * stays structural.
 */
class FacetGllessSurfaceNoopTest {

    @Test
    void noteSurfaceNoopCountsPerId() {
        int before = FacetGllessHint.surfaceNoopCounts()[7];
        FacetGllessHint.noteSurfaceNoop(7);
        FacetGllessHint.noteSurfaceNoop(7);
        assertEquals(before + 2, FacetGllessHint.surfaceNoopCounts()[7],
                "each answered call moves its id's count");
    }

    @Test
    void noteSurfaceNoopIgnoresOutOfRangeIds() {
        int[] before = FacetGllessHint.surfaceNoopCounts().clone();
        FacetGllessHint.noteSurfaceNoop(-1);
        FacetGllessHint.noteSurfaceNoop(4096);
        for (int i = 0; i < before.length; i++) {
            assertEquals(before[i], FacetGllessHint.surfaceNoopCounts()[i],
                    "an untracked id must not land in another name's count");
        }
    }

    /**
     * An instanced draw is served by the converter route, not dropped and counted: the E4-b2 decoder
     * ruling routes the instanced forms to the same-name GLSMDraws methods, and only a non-zero base
     * instance keeps the narrowing count (pinned by the test below). Pinned on the hint's source for
     * the same reason as that test: the route lands in the converter's decoder, whose classes this
     * module's test classpath cannot load.
     */
    @Test
    void anInstancedDrawIsServedByTheConverterRouteNotCounted() throws IOException {
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        assertTrue(hint.contains("DirectGlCaptureEntry.drawArraysInstancedRoute(mode, first, count, instanceCount)"),
                "the arrays form forwards to the capture entry's instanced route");
        assertTrue(hint.contains("DirectGlCaptureEntry.drawElementsInstancedRoute(mode, count, type, indices, instanceCount)"),
                "the elements form forwards to the capture entry's instanced route");
        assertTrue(!hint.contains("noteUnsupportedInstanced(\"glDrawArraysInstanced\", \"count\")"),
                "a served instanced draw is no longer counted as a dropped one");
    }

    @Test
    void anEmptyInstancedDrawIsNotCounted() {
        String before = FacetGllessHint.unsupportedInstancedSummary();
        FacetGllessHint.glDrawArraysInstanced(4, 0, 3, 0);
        FacetGllessHint.glDrawElementsInstanced(4, 3, 0x1403, 0L, 0);
        assertEquals(before, FacetGllessHint.unsupportedInstancedSummary(),
                "instanceCount 0 is GL's empty draw: nothing was asked for, so nothing is a loss");
    }

    /**
     * A non-zero base instance on a forwarded (instanceCount 1) draw is counted as a narrowing under its
     * own kind. Pinned on the hint's source rather than by calling the entry point: the forward lands in
     * the stub's decoder, whose classes this module's test classpath cannot load - the same reason the
     * transformer contract below is a source contract.
     */
    @Test
    void aBaseInstanceOnAForwardedDrawIsCountedAsANarrowing() throws IOException {
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        assertTrue(hint.contains("noteUnsupportedInstanced(\"glDrawArraysInstancedBaseInstance\", \"baseInstance\")"),
                "the arrays form counts an ignored base instance as a narrowing");
        assertTrue(hint.contains(
                        "noteUnsupportedInstanced(\"glDrawElementsInstancedBaseVertexBaseInstance\", \"baseInstance\")"),
                "the elements form counts an ignored base instance as a narrowing");
        FacetGllessHint.noteUnsupportedInstanced("glDrawArraysInstancedBaseInstance", "baseInstance");
        assertTrue(FacetGllessHint.unsupportedInstancedSummary()
                        .contains("glDrawArraysInstancedBaseInstance/baseInstance="),
                "and the kind lands in the aggregate the surface report prints");
    }

    /** The rewrite branch counts before it returns, and the surface report carries both new lines. */
    @Test
    void theTransformerCountsTheNoopSetAndReportsIt() throws IOException {
        String source = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int branch = source.indexOf("if (VOID_NOOPS.contains(name) && descriptor.endsWith(\")V\"))");
        assertTrue(branch >= 0, "the no-op branch exists");
        int counted = source.indexOf("\"noteSurfaceNoop\"", branch);
        int returned = source.indexOf("method.visitInsn(Opcodes.RETURN);", branch);
        assertTrue(counted > branch && returned > counted,
                "the count is emitted before the branch's return, so every answered call is counted");
        assertTrue(source.contains("FACET_GL_SURFACE_NOOP"),
                "the surface report names the no-op set's calls on their own line");
        assertTrue(source.contains("FACET_UNSUPPORTED_INSTANCED"),
                "the surface report aggregates the hint's instanced drops");
    }

    /**
     * Compilation is routed to the converter's program machine, not counted as a no-op: the shader
     * record's compiled flag is what the status query reads, so a compile answered by the no-op set
     * left every mod shader reporting GL_FALSE with an empty log. Pinned as a source contract for the
     * same reason as the instanced routes above - the route lands in GLSMPrograms, whose classes this
     * module's test classpath cannot load.
     */
    @Test
    void compileIsRoutedToTheProgramMachineNotCountedAsANoop() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        assertTrue(!transformer.substring(setStart, setEnd).contains("\"glCompileShader\""),
                "a name with a route must not be listed in the no-op set");
        assertTrue(transformer.contains("name.equals(\"glCompileShader\")")
                        && transformer.contains("name.equals(\"glCompileShaderARB\")"),
                "the program route carries the compile branch in both spellings");
        assertTrue(transformer.contains(
                        "method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, \"glCompileShader\", \"(I)V\", false)"),
                "the compile branch forwards the shader to the hint");
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        assertTrue(hint.contains("public static void glCompileShader(int shader)"),
                "the hint carries the compile entry point");
        assertTrue(hint.contains("org.soutalab.facet.glcompat.GLSMPrograms.glCompileShader(shader);"),
                "the hint delegates compilation to the converter's program machine");
    }

    /**
     * The raw pointer-form light/material setters (e105 census) are routed to their GLSMLighting
     * buffer seats, not dropped as no-ops: the seats existed, only the ngl* spellings were missing.
     * Source contract as above.
     */
    @Test
    void rawPointerLightingRoutesReachTheirSeats() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String[][] routes = {
                {"glLightiv", "(IIJ)V", "GLSMLighting.glLight(light, pname,"},
                {"glLightModeliv", "(IJ)V", "GLSMLighting.glLightModel(pname,"},
                {"glMaterialfv", "(IIJ)V", "GLSMLighting.glMaterial(face, pname,"},
        };
        for (String[] route : routes) {
            assertTrue(!noopSet.contains("\"" + route[0] + "\""),
                    route[0] + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains("\"" + route[0] + "\".equals(name) || \"n" + route[0]
                            + "\".equals(name)) && \"" + route[1] + "\".equals(descriptor)"),
                    route[0] + " is routed in both spellings at its pointer descriptor");
            assertTrue(hint.contains(route[2]),
                    "the hint forwards " + route[0] + " to its GLSM seat");
        }
    }

    /**
     * The vertex buffer forms and {@code glVertex4s} are routed to the legacy capture, like the
     * texcoord buffer forms already were: an unrouted {@code nglVertex3fv} loses the vertex itself.
     * Source contract for the same reason as the routes above.
     */
    @Test
    void vertexBufferFormsAndVertex4sAreRoutedToTheLegacyCapture() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        assertTrue(transformer.contains("emitLegacyVertexVectorRoute(method, name, descriptor)"),
                "the vertex buffer-form route is consulted in emitDefaultReturn");
        assertTrue(transformer.contains("\"glLegacyVertexV\", \"(IIJ)V\""),
                "the route forwards type/count/address to the hint");
        assertTrue(transformer.contains("\"glVertex4s\".equals(name) && \"(SSSS)V\".equals(descriptor)"),
                "the short four-component spelling is routed");
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        assertTrue(hint.contains("public static void glLegacyVertexV(int type, int count, long address)"),
                "the hint carries the vertex buffer-form entry point");
        assertTrue(hint.contains("public static void glLegacyVertex4s(int x, int y, int z, int w)"),
                "the hint carries the glVertex4s entry point");
    }

    /**
     * The raw sampler/texture-unit setters of the e94 census are routed to their GLSM seats,
     * not dropped into the counted fallback: each seat and capture route already existed, only
     * the transformer's raw route was missing, so a mod binding a sampler, setting sampler
     * parameters, generating mipmaps, binding a texture unit or assigning a uniform-block
     * binding straight through GL33/GL45 kept the last mirrored value. Source contract for
     * the same classpath reason as the compile route above.
     */
    @Test
    void rawSamplerAndStateSettersAreRoutedToTheirSeatsNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String[][] routes = {
                {"glBindSampler", "(II)V", "GLSMTextures.glBindSampler(unit, sampler)"},
                {"glSamplerParameteri", "(III)V", "GLSMTextures.glSamplerParameteri(sampler, pname, param)"},
                {"glSamplerParameterf", "(IIF)V", "GLSMTextures.glSamplerParameterf(sampler, pname, param)"},
                {"glGenerateMipmap", "(I)V", "GLSMTextures.glGenerateMipmap(target)"},
                {"glBindTextureUnit", "(II)V", "GLSMTextures.glBindTextureUnit(unit, texture)"},
                {"glUniformBlockBinding", "(III)V", "GLSMPrograms.glUniformBlockBinding(program, blockIndex, binding)"},
                {"glDrawBuffer", "(I)V", "GLSMFramebuffer.glDrawBuffer(mode)"},
                {"glReadBuffer", "(I)V", "GLSMFramebuffer.glReadBuffer(mode)"},
                {"glLogicOp", "(I)V", "GLSMBlend.glLogicOp(opcode)"},
                {"glHint", "(II)V", "GLSMRasterizer.glHint(target, mode)"},
                {"glPrimitiveRestartIndex", "(I)V", "GLSMDraws.glPrimitiveRestartIndex(index)"},
                {"glDepthRange", "(DD)V", "GLSMDepthStencilAlpha.glDepthRange(near, far)"},
        };
        for (String[] route : routes) {
            assertTrue(!noopSet.contains("\"" + route[0] + "\""),
                    route[0] + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains(
                            "{\"" + route[0] + "\", \"" + route[1] + "\", \"" + route[0] + "\"}"),
                    route[0] + " is in the table-driven route set");
            assertTrue(hint.contains(route[2]),
                    "the hint forwards " + route[0] + " to its GLSM seat");
        }
    }


    /**
     * Raw glDrawBuffers and glSecondaryColor3* are routed to their GLSM seats, not counted as
     * no-ops: both seats and capture routes already existed, only the transformer's raw route was
     * missing, so a mod setting MRT draw buffers or the secondary colour straight through
     * GL20/GL14 kept the last mirrored value. glAlphaFunc already had an explicit route yet stayed
     * listed in the no-op set, contrary to the set's own rule. Source contract for the same
     * classpath reason as the compile route above.
     */
    @Test
    void drawBuffersAndSecondaryColorAreRoutedToTheirSeatsNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String[][] routes = {
                {"nglDrawBuffers", "(IJ)V", "glDrawBuffersPtr", "GLSMFramebuffer.glDrawBuffers("},
                {"glDrawBuffers", "(IJ)V", "glDrawBuffersPtr", "GLSMFramebuffer.glDrawBuffers("},
                // Raw 3D texture remainder (e187): seats existed, raw route was missing.
                {"glCompressedTexImage3D", "(IIIIIIIIJ)V", "glCompressedTexImage3DPtr", "GLStateManager.glCompressedTexImage3D("},
                {"nglCompressedTexImage3D", "(IIIIIIIIJ)V", "glCompressedTexImage3DPtr", "GLStateManager.glCompressedTexImage3D("},
                {"glCompressedTexSubImage3D", "(IIIIIIIIIIJ)V", "glCompressedTexSubImage3DPtr", "GLStateManager.glCompressedTexSubImage3D("},
                {"nglCompressedTexSubImage3D", "(IIIIIIIIIIJ)V", "glCompressedTexSubImage3DPtr", "GLStateManager.glCompressedTexSubImage3D("},
                {"glCompressedTextureSubImage3D", "(IIIIIIIIIIJ)V", "glCompressedTextureSubImage3DPtr", "GLStateManager.glCompressedTextureSubImage3D("},
                {"nglCompressedTextureSubImage3D", "(IIIIIIIIIIJ)V", "glCompressedTextureSubImage3DPtr", "GLStateManager.glCompressedTextureSubImage3D("},
                {"glTextureSubImage3D", "(IIIIIIIIIIJ)V", "glTextureSubImage3DPtr", "GLStateManager.glTextureSubImage3D("},
                {"nglTextureSubImage3D", "(IIIIIIIIIIJ)V", "glTextureSubImage3DPtr", "GLStateManager.glTextureSubImage3D("},
                {"glCopyTexSubImage3D", "(IIIIIIIII)V", "glCopyTexSubImage3D", "GLSMTextures.glCopyTexSubImage3D("},
                {"nglCopyTexSubImage3D", "(IIIIIIIII)V", "glCopyTexSubImage3D", "GLSMTextures.glCopyTexSubImage3D("},
                // Sampler vector pointer forms (e163): seats+capture existed, raw route was missing.
                {"glSamplerParameteriv", "(IIJ)V", "glSamplerParameterivPtr", "GLSMTextures.glSamplerParameteriv(sampler, pname, values)"},
                {"nglSamplerParameteriv", "(IIJ)V", "glSamplerParameterivPtr", "GLSMTextures.glSamplerParameteriv(sampler, pname, values)"},
                {"glSamplerParameterIiv", "(IIJ)V", "glSamplerParameterivPtr", "GLSMTextures.glSamplerParameteriv(sampler, pname, values)"},
                {"nglSamplerParameterIiv", "(IIJ)V", "glSamplerParameterivPtr", "GLSMTextures.glSamplerParameteriv(sampler, pname, values)"},
                {"glSamplerParameterIuiv", "(IIJ)V", "glSamplerParameterivPtr", "GLSMTextures.glSamplerParameteriv(sampler, pname, values)"},
                {"nglSamplerParameterIuiv", "(IIJ)V", "glSamplerParameterivPtr", "GLSMTextures.glSamplerParameteriv(sampler, pname, values)"},
                {"glSamplerParameterfv", "(IIJ)V", "glSamplerParameterfvPtr", "GLSMTextures.glSamplerParameterfv(sampler, pname, values)"},
                {"nglSamplerParameterfv", "(IIJ)V", "glSamplerParameterfvPtr", "GLSMTextures.glSamplerParameterfv(sampler, pname, values)"},
                {"glSecondaryColor3f", "(FFF)V", "glSecondaryColor3f", "GLSMCurrentAttribs.glSecondaryColor3f(red, green, blue)"},
                {"glSecondaryColor3d", "(DDD)V", "glSecondaryColor3d", "GLSMCurrentAttribs.glSecondaryColor3d(red, green, blue)"},
                {"glSecondaryColor3b", "(BBB)V", "glSecondaryColor3b", "GLSMCurrentAttribs.glSecondaryColor3b(red, green, blue)"},
                {"glSecondaryColor3ub", "(BBB)V", "glSecondaryColor3ub", "GLSMCurrentAttribs.glSecondaryColor3ub(red, green, blue)"},
                // e139 (q-1215 remainder): the short/int widths and every buffer spelling.
                {"glSecondaryColor3s", "(SSS)V", "glSecondaryColor3s", "GLSMCurrentAttribs.glSecondaryColor3s(red, green, blue)"},
                {"glSecondaryColor3us", "(SSS)V", "glSecondaryColor3us", "GLSMCurrentAttribs.glSecondaryColor3us(red, green, blue)"},
                {"glSecondaryColor3i", "(III)V", "glSecondaryColor3i", "GLSMCurrentAttribs.glSecondaryColor3i(red, green, blue)"},
                {"glSecondaryColor3ui", "(III)V", "glSecondaryColor3ui", "GLSMCurrentAttribs.glSecondaryColor3ui(red, green, blue)"},
                {"nglSecondaryColor3bv", "(J)V", "glSecondaryColor3bv", "glSecondaryColor3b(org.lwjgl.system.MemoryUtil.memGetByte(address),"},
                {"glSecondaryColor3bv", "(J)V", "glSecondaryColor3bv", "glSecondaryColor3b(org.lwjgl.system.MemoryUtil.memGetByte(address),"},
                {"nglSecondaryColor3sv", "(J)V", "glSecondaryColor3sv", "glSecondaryColor3s(org.lwjgl.system.MemoryUtil.memGetShort(address),"},
                {"glSecondaryColor3sv", "(J)V", "glSecondaryColor3sv", "glSecondaryColor3s(org.lwjgl.system.MemoryUtil.memGetShort(address),"},
                {"nglSecondaryColor3iv", "(J)V", "glSecondaryColor3iv", "glSecondaryColor3i(org.lwjgl.system.MemoryUtil.memGetInt(address),"},
                {"glSecondaryColor3iv", "(J)V", "glSecondaryColor3iv", "glSecondaryColor3i(org.lwjgl.system.MemoryUtil.memGetInt(address),"},
                {"nglSecondaryColor3fv", "(J)V", "glSecondaryColor3fv", "glSecondaryColor3f(org.lwjgl.system.MemoryUtil.memGetFloat(address),"},
                {"glSecondaryColor3fv", "(J)V", "glSecondaryColor3fv", "glSecondaryColor3f(org.lwjgl.system.MemoryUtil.memGetFloat(address),"},
                {"nglSecondaryColor3dv", "(J)V", "glSecondaryColor3dv", "glSecondaryColor3d(org.lwjgl.system.MemoryUtil.memGetDouble(address),"},
                {"glSecondaryColor3dv", "(J)V", "glSecondaryColor3dv", "glSecondaryColor3d(org.lwjgl.system.MemoryUtil.memGetDouble(address),"},
                {"nglSecondaryColor3ubv", "(J)V", "glSecondaryColor3ubv", "glSecondaryColor3ub(org.lwjgl.system.MemoryUtil.memGetByte(address),"},
                {"glSecondaryColor3ubv", "(J)V", "glSecondaryColor3ubv", "glSecondaryColor3ub(org.lwjgl.system.MemoryUtil.memGetByte(address),"},
                {"nglSecondaryColor3usv", "(J)V", "glSecondaryColor3usv", "glSecondaryColor3us(org.lwjgl.system.MemoryUtil.memGetShort(address),"},
                {"glSecondaryColor3usv", "(J)V", "glSecondaryColor3usv", "glSecondaryColor3us(org.lwjgl.system.MemoryUtil.memGetShort(address),"},
                {"nglSecondaryColor3uiv", "(J)V", "glSecondaryColor3uiv", "glSecondaryColor3ui(org.lwjgl.system.MemoryUtil.memGetInt(address),"},
                {"glSecondaryColor3uiv", "(J)V", "glSecondaryColor3uiv", "glSecondaryColor3ui(org.lwjgl.system.MemoryUtil.memGetInt(address),"},
        };
        for (String[] route : routes) {
            assertTrue(!noopSet.contains("\"" + route[0] + "\""),
                    route[0] + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains(
                            "{\"" + route[0] + "\", \"" + route[1] + "\", \"" + route[2] + "\"}"),
                    route[0] + " is in the table-driven route set");
            assertTrue(hint.contains(route[3]),
                    "the hint forwards " + route[0] + " to its GLSM seat");
        }
        assertTrue(!noopSet.contains("\"glAlphaFunc\""),
                "glAlphaFunc has an explicit route and must not be listed in the no-op set");
    }

    /**
     * Raw framebuffer attachment/blit remainder (e174 census): only glFramebufferTexture2D was
     * routed, so layered/1D/3D and renderbuffer attachments plus glBlitFramebuffer are routed to
     * their GLSMFramebuffer seats, not counted as no-ops. Source contract, same classpath reason
     * as the compile route above.
     */
    @Test
    void rawFramebufferAttachmentAndBlitAreRoutedToTheirSeatsNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String[][] routes = {
                {"glFramebufferTexture", "(IIII)V",
                        "GLSMFramebuffer.glFramebufferTexture(target, attachment, texture, level)"},
                {"glFramebufferTexture1D", "(IIIII)V",
                        "GLSMFramebuffer.glFramebufferTexture1D(target, attachment, textarget, texture, level)"},
                {"glFramebufferTexture3D", "(IIIIII)V", "GLSMFramebuffer.glFramebufferTexture3D(target, attachment"},
                {"glFramebufferTextureLayer", "(IIIII)V",
                        "GLSMFramebuffer.glFramebufferTextureLayer(target, attachment, texture, level, layer)"},
                {"glFramebufferTextureFace", "(IIIII)V",
                        "GLSMFramebuffer.glFramebufferTextureFace(target, attachment, texture, level, face)"},
                {"glFramebufferRenderbuffer", "(IIII)V",
                        "GLSMFramebuffer.glFramebufferRenderbuffer(target, attachment, renderbuffertarget"},
                {"glBlitFramebuffer", "(IIIIIIIIII)V", "GLSMFramebuffer.glBlitFramebuffer(srcX0, srcY0"},
        };
        for (String[] route : routes) {
            assertTrue(!noopSet.contains("\"" + route[0] + "\""),
                    route[0] + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains("\"" + route[0] + "\".equals(name)")
                            && transformer.contains("\"ngl" + route[0].substring(2) + "\".equals(name)")
                            && transformer.contains("\"" + route[1] + "\""),
                    route[0] + " raw route carries the ngl spelling and its descriptor");
            assertTrue(hint.contains(route[2]),
                    "the hint forwards " + route[0] + " to its GLSMFramebuffer seat");
        }
    }

    /**
     * Raw tex-gen / clip-plane queries are routed to their seats, not dropped into the
     * counted fallback: seats existed, no raw route reached them (e190 census). Source
     * contract for the same classpath reason as above.
     */
    @Test
    void texGenAndClipPlaneQueriesAreRoutedToTheirSeats() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String[][] routes = {
                {"glGetTexGeniv", "(IIJ)V", "glGetTexGenInt"},
                {"nglGetTexGeniv", "(IIJ)V", "glGetTexGenInt"},
                {"glGetTexGenfv", "(IIJ)V", "glGetTexGenFloats"},
                {"nglGetTexGenfv", "(IIJ)V", "glGetTexGenFloats"},
                {"glGetTexGendv", "(IIJ)V", "glGetTexGenDoubles"},
                {"nglGetTexGendv", "(IIJ)V", "glGetTexGenDoubles"},
                {"glGetClipPlane", "(IJ)V", "glGetClipPlanePtr"},
                {"nglGetClipPlane", "(IJ)V", "glGetClipPlanePtr"},
        };
        for (String[] route : routes) {
            assertTrue(transformer.contains(
                            "{\"" + route[0] + "\", \"" + route[1] + "\", \"" + route[2] + "\"}"),
                    route[0] + " must be routed to " + route[2]);
            assertTrue(hint.contains("void " + route[2] + "("),
                    "hint seat " + route[2] + " must exist");
        }
        assertTrue(hint.contains("GLSMTexEnvGen.glGetTexGen(coord, pname,"),
                "tex-gen queries must answer from the GLSMTexEnvGen seat");
        assertTrue(hint.contains("GLSMRasterizer.glGetClipPlane(plane,"),
                "clip-plane query must answer from the GLSMRasterizer seat");
    }

    /**
     * Raw evaluator + texture-residency family is routed to explicit seats, not
     * dropped into the counted fallback: neither seat nor route existed.
     * Evaluators guard (geometry must not vanish silently); prioritisation is
     * advisory and residency is always true. Source contract as above.
     */
    @Test
    void evaluatorAndResidencyFamilyIsRoutedToExplicitSeats() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String draws = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/GLSMDraws.java"));
        String[][] routes = {
                {"glMap1d", "(IDDIILjava/nio/DoubleBuffer;)V", "glMap1d", "GLSMDraws.glMap1d(target"},
                {"nglMap1d", "(IDDIIJ)V", "glMap1dPtr", "GLSMDraws.glMap1d(target"},
                {"glMap1f", "(IFFIILjava/nio/FloatBuffer;)V", "glMap1f", "GLSMDraws.glMap1f(target"},
                {"nglMap1f", "(IFFIIJ)V", "glMap1fPtr", "GLSMDraws.glMap1f(target"},
                {"glMap2d", "(IDDIIDDIILjava/nio/DoubleBuffer;)V", "glMap2d", "GLSMDraws.glMap2d(target"},
                {"nglMap2d", "(IDDIIDDIIJ)V", "glMap2dPtr", "GLSMDraws.glMap2d(target"},
                {"glMap2f", "(IFFIIFFIILjava/nio/FloatBuffer;)V", "glMap2f", "GLSMDraws.glMap2f(target"},
                {"nglMap2f", "(IFFIIFFIIJ)V", "glMap2fPtr", "GLSMDraws.glMap2f(target"},
                {"glMapGrid1d", "(IDD)V", "glMapGrid1d", "GLSMDraws.glMapGrid1d(un"},
                {"glMapGrid1f", "(IFF)V", "glMapGrid1f", "GLSMDraws.glMapGrid1f(un"},
                {"glMapGrid2d", "(IDDIDD)V", "glMapGrid2d", "GLSMDraws.glMapGrid2d(un"},
                {"glMapGrid2f", "(IFFIFF)V", "glMapGrid2f", "GLSMDraws.glMapGrid2f(un"},
                {"glEvalCoord1d", "(D)V", "glEvalCoord1d", "GLSMDraws.glEvalCoord1d(u)"},
                {"glEvalCoord1f", "(F)V", "glEvalCoord1f", "GLSMDraws.glEvalCoord1f(u)"},
                {"glEvalCoord1dv", "(Ljava/nio/DoubleBuffer;)V", "glEvalCoord1dv", "GLSMDraws.glEvalCoord1d(u =="},
                {"nglEvalCoord1dv", "(J)V", "glEvalCoord1dvPtr", "GLSMDraws.glEvalCoord1d(0.0)"},
                {"glEvalCoord1fv", "(Ljava/nio/FloatBuffer;)V", "glEvalCoord1fv", "GLSMDraws.glEvalCoord1f(u =="},
                {"nglEvalCoord1fv", "(J)V", "glEvalCoord1fvPtr", "GLSMDraws.glEvalCoord1f(0.0f)"},
                {"glEvalCoord2d", "(DD)V", "glEvalCoord2d", "GLSMDraws.glEvalCoord2d(u, v)"},
                {"glEvalCoord2f", "(FF)V", "glEvalCoord2f", "GLSMDraws.glEvalCoord2f(u, v)"},
                {"glEvalCoord2dv", "(Ljava/nio/DoubleBuffer;)V", "glEvalCoord2dv", "GLSMDraws.glEvalCoord2d(0.0, 0.0)"},
                {"nglEvalCoord2dv", "(J)V", "glEvalCoord2dvPtr", "GLSMDraws.glEvalCoord2d(0.0, 0.0)"},
                {"glEvalCoord2fv", "(Ljava/nio/FloatBuffer;)V", "glEvalCoord2fv", "GLSMDraws.glEvalCoord2f(0.0f, 0.0f)"},
                {"nglEvalCoord2fv", "(J)V", "glEvalCoord2fvPtr", "GLSMDraws.glEvalCoord2f(0.0f, 0.0f)"},
                {"glEvalMesh1", "(III)V", "glEvalMesh1", "GLSMDraws.glEvalMesh1(mode"},
                {"glEvalMesh2", "(IIIII)V", "glEvalMesh2", "GLSMDraws.glEvalMesh2(mode"},
                {"glEvalPoint1", "(I)V", "glEvalPoint1", "GLSMDraws.glEvalPoint1(i)"},
                {"glEvalPoint2", "(II)V", "glEvalPoint2", "GLSMDraws.glEvalPoint2(i, j)"},
                {"glPrioritizeTextures", "(Ljava/nio/IntBuffer;Ljava/nio/FloatBuffer;)V",
                        "glPrioritizeTextures", "GLSMDraws.glPrioritizeTextures(textures"},
                {"nglPrioritizeTextures", "(IJJ)V", "glPrioritizeTexturesPtr",
                        "GLSMDraws.glPrioritizeTextures(null, null)"},
                {"glAreTexturesResident", "(Ljava/nio/IntBuffer;Ljava/nio/ByteBuffer;)Z",
                        "glAreTexturesResident", "GLSMDraws.glAreTexturesResident(textures"},
                {"nglAreTexturesResident", "(IJJ)Z", "glAreTexturesResidentPtr", "memPutByte(residences"},
        };
        for (String[] route : routes) {
            assertTrue(!noopSet.contains("\"" + route[0] + "\""),
                    route[0] + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains(
                            "{\"" + route[0] + "\", \"" + route[1] + "\", \"" + route[2] + "\"}"),
                    route[0] + " is in the table-driven route set");
            assertTrue(hint.contains(route[3]),
                    "the hint forwards " + route[0] + " to its GLSM seat");
        }
        assertTrue(draws.contains("guardUnsupportedFFP(\"glEvalMesh1\", EVALUATOR_MSG)"),
                "the evaluator seat guards instead of silently dropping geometry");
        assertTrue(draws.contains("public static boolean glAreTexturesResident"),
                "the residency seat exists and answers true");
    }

    /**
     * Raw KHR_debug / GL43 debug family (e185 census): object labels, debug groups and
     * debug messages are routed to their GLSMDraws seats, not counted as no-ops.
     * Source contract, same classpath reason as the compile route above.
     */
    @Test
    void debugFamilyIsRoutedToItsSeatsNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String[][] routes = {
                {"glObjectLabel", "(IILjava/lang/CharSequence;)V", "glObjectLabel",
                        "GLSMDraws.glObjectLabel(identifier, name, label)"},
                {"glObjectLabel", "(IILjava/nio/ByteBuffer;)V", "glObjectLabel",
                        "GLSMDraws.glObjectLabel(identifier, name, label)"},
                {"nglObjectLabel", "(IIIJ)V", "glObjectLabelPtr",
                        "GLSMDraws.glObjectLabel(identifier, name, label)"},
                {"glPushDebugGroup", "(IILjava/lang/CharSequence;)V", "glPushDebugGroup",
                        "GLSMDraws.glPushDebugGroup(source, id, message)"},
                {"nglPushDebugGroup", "(IIIJ)V", "glPushDebugGroupPtr",
                        "GLSMDraws.glPushDebugGroup(source, id, message)"},
                {"glPopDebugGroup", "()V", "glPopDebugGroup",
                        "GLSMDraws.glPopDebugGroup()"},
                {"glDebugMessageInsert", "(IIIILjava/lang/CharSequence;)V", "glDebugMessageInsert",
                        "GLSMDraws.glDebugMessageInsert(source, type, id, severity, buf)"},
                {"nglDebugMessageInsertARB", "(IIIIIJ)V", "glDebugMessageInsertPtr",
                        "GLSMDraws.glDebugMessageInsert(source, type, id, severity, buf)"},
                {"glDebugMessageControl", "(IIILjava/nio/IntBuffer;Z)V", "glDebugMessageControl",
                        "GLSMDraws.glDebugMessageControl("},
                {"glDebugMessageControl", "(III[IZ)V", "glDebugMessageControl",
                        "GLSMDraws.glDebugMessageControl("},
                {"nglDebugMessageControlARB", "(IIIIJZ)V", "glDebugMessageControlPtr",
                        "GLSMDraws.glDebugMessageControl("},
        };
        for (String[] route : routes) {
            assertTrue(!noopSet.contains("\"" + route[0] + "\""),
                    route[0] + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains("{\"" + route[0] + "\", \"" + route[1]
                            + "\", \"" + route[2] + "\"}"),
                    route[0] + " is routed in the default-return table");
            assertTrue(hint.contains(route[3]),
                    "the hint forwards " + route[0] + " to its GLSM seat");
        }
    }

    /** Raw glDepthRange/glDepthRangef route to their GLSM seat, not the no-op set (e113). */

    /**
     * e222 (q-1226): the vector and integer spellings of the generic-attribute family route
     * to the GLSMCurrentAttribs seat through the hint's readers; before this they fell into
     * the counted fallback and a constant attribute set through them never landed. Source
     * contract for the same classpath reason as the secondary-colour test above.
     */
    @Test
    void vertexAttribVectorAndIntegerFormsAreRoutedToTheirSeat() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String[] vectorForms = {
                "glVertexAttrib1sv", "glVertexAttrib1fv", "glVertexAttrib1dv",
                "glVertexAttrib2sv", "glVertexAttrib2fv", "glVertexAttrib2dv",
                "glVertexAttrib3sv", "glVertexAttrib3fv", "glVertexAttrib3dv",
                "glVertexAttrib4sv", "glVertexAttrib4fv", "glVertexAttrib4dv",
                "glVertexAttrib4bv", "glVertexAttrib4iv", "glVertexAttrib4ubv",
                "glVertexAttrib4usv", "glVertexAttrib4uiv",
                "glVertexAttrib4Nbv", "glVertexAttrib4Nsv", "glVertexAttrib4Niv",
                "glVertexAttrib4Nubv", "glVertexAttrib4Nusv", "glVertexAttrib4Nuiv",
                "glVertexAttribI1iv", "glVertexAttribI2iv", "glVertexAttribI3iv", "glVertexAttribI4iv",
                "glVertexAttribI1uiv", "glVertexAttribI2uiv", "glVertexAttribI3uiv", "glVertexAttribI4uiv",
        };
        for (String name : vectorForms) {
            assertTrue(transformer.contains("{\"" + name + "\", \"(IJ)V\", \"" + name + "\"}"),
                    name + " plain pointer spelling is routed");
            assertTrue(transformer.contains("{\"n" + name + "\", \"(IJ)V\", \"" + name + "\"}"),
                    name + " LWJGL ngl spelling is routed");
            assertTrue(hint.contains("public static void " + name + "(int index, long address)"),
                    name + " has a hint reader");
        }
        String[][] integerForms = {
                {"glVertexAttribI1i", "(II)V"}, {"glVertexAttribI2i", "(III)V"},
                {"glVertexAttribI3i", "(IIII)V"}, {"glVertexAttribI4i", "(IIIII)V"},
                {"glVertexAttribI1ui", "(II)V"}, {"glVertexAttribI2ui", "(III)V"},
                {"glVertexAttribI3ui", "(IIII)V"}, {"glVertexAttribI4ui", "(IIIII)V"},
        };
        for (String[] form : integerForms) {
            assertTrue(transformer.contains(
                            "{\"" + form[0] + "\", \"" + form[1] + "\", \"" + form[0] + "\"}"),
                    form[0] + " is routed");
            assertTrue(hint.contains("public static void " + form[0] + "(int index, int v0"),
                    form[0] + " has a hint entry");
        }
        assertTrue(hint.contains("GLSMCurrentAttribs.glVertexAttrib4f(index, v0, v1, v2, v3)"),
                "the fill funnels into the seat's 4f write");
        assertTrue(hint.contains("ATTRIB_NUBYTE"), "normalised spellings keep their scale rule");
    }

    @Test
    void rawDepthRangeIsRoutedToItsSeatNotCountedAsNoop() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        String noopSet = transformer.substring(setStart, setEnd);
        assertTrue(!noopSet.contains("\"glDepthRange\""),
                "glDepthRange has a route and must not be listed in the no-op set");
        assertTrue(transformer.contains("{\"glDepthRange\", \"(DD)V\", \"glDepthRange\"}"),
                "the route table carries glDepthRange");
        assertTrue(transformer.contains("{\"glDepthRangef\", \"(FF)V\", \"glDepthRangef\"}"),
                "the route table carries glDepthRangef");
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        assertTrue(hint.contains("GLSMDepthStencilAlpha.glDepthRange(near, far);"),
                "the hint delegates the depth range to its GLSM seat");
    }

    /** Raw glWindowPos and conditional-render/release-compiler verbs route to their seats (e228). */
    @Test
    void windowPosConditionalAndReleaseCompilerAreRoutedNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        for (String route : new String[]{"{\"glWindowPos2d\", \"(DD)V\", \"glWindowPos2d\"}",
                "{\"glWindowPos2f\", \"(FF)V\", \"glWindowPos2f\"}",
                "{\"glWindowPos2i\", \"(II)V\", \"glWindowPos2i\"}",
                "{\"glWindowPos2s\", \"(SS)V\", \"glWindowPos2s\"}",
                "{\"glWindowPos3d\", \"(DDD)V\", \"glWindowPos3d\"}",
                "{\"glWindowPos3f\", \"(FFF)V\", \"glWindowPos3f\"}",
                "{\"glWindowPos3i\", \"(III)V\", \"glWindowPos3i\"}",
                "{\"glWindowPos3s\", \"(SSS)V\", \"glWindowPos3s\"}",
                "{\"nglWindowPos2dv\", \"(J)V\", \"glWindowPos2dv\"}",
                "{\"nglWindowPos2fv\", \"(J)V\", \"glWindowPos2fv\"}",
                "{\"nglWindowPos2iv\", \"(J)V\", \"glWindowPos2iv\"}",
                "{\"nglWindowPos2sv\", \"(J)V\", \"glWindowPos2sv\"}",
                "{\"nglWindowPos3dv\", \"(J)V\", \"glWindowPos3dv\"}",
                "{\"nglWindowPos3fv\", \"(J)V\", \"glWindowPos3fv\"}",
                "{\"nglWindowPos3iv\", \"(J)V\", \"glWindowPos3iv\"}",
                "{\"nglWindowPos3sv\", \"(J)V\", \"glWindowPos3sv\"}",
                "{\"glBeginConditionalRender\", \"(II)V\", \"glBeginConditionalRender\"}",
                "{\"glEndConditionalRender\", \"()V\", \"glEndConditionalRender\"}",
                "{\"glReleaseShaderCompiler\", \"()V\", \"glReleaseShaderCompiler\"}"}) {
            assertTrue(transformer.contains(route), "route row exists: " + route);
        }
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        assertTrue(hint.contains("org.soutalab.facet.glcompat.GLSMDraws.glWindowPos2d(x, y);"),
                "the hint delegates window positions to the guard seat");
        assertTrue(hint.contains("org.soutalab.facet.glcompat.GLSMDraws.glBeginConditionalRender(id, mode);"),
                "the hint delegates conditional rendering to the guard seat");
        assertTrue(hint.contains("org.soutalab.facet.glcompat.GLSMDraws.glReleaseShaderCompiler();"),
                "the hint delegates the compiler-release hint to its seat");
    }


    /**
     * Raw glVertexAttrib{1,2,3,4}{s,f,d} and glVertexAttrib4Nub are routed to the
     * GLSMCurrentAttribs seat, not counted as no-ops: the seat served the mirrored path, but
     * no raw route answered these spellings, so a mod setting a constant generic attribute
     * straight through GL20 kept the executor's default (0, 0, 0, 1) (e155 census).
     */
    @Test
    void rawGenericVertexAttribsAreRoutedToTheirSeatNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String[][] routes = {
                {"glVertexAttrib1s", "(IS)V"},
                {"glVertexAttrib1f", "(IF)V"},
                {"glVertexAttrib1d", "(ID)V"},
                {"glVertexAttrib2s", "(ISS)V"},
                {"glVertexAttrib2f", "(IFF)V"},
                {"glVertexAttrib2d", "(IDD)V"},
                {"glVertexAttrib3s", "(ISSS)V"},
                {"glVertexAttrib3f", "(IFFF)V"},
                {"glVertexAttrib3d", "(IDDD)V"},
                {"glVertexAttrib4s", "(ISSSS)V"},
                {"glVertexAttrib4f", "(IFFFF)V"},
                {"glVertexAttrib4d", "(IDDDD)V"},
                {"glVertexAttrib4Nub", "(IBBBB)V"},
        };
        for (String[] route : routes) {
            assertTrue(!noopSet.contains("\"" + route[0] + "\""),
                    route[0] + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains(
                            "{\"" + route[0] + "\", \"" + route[1] + "\", \"" + route[0] + "\"}"),
                    route[0] + " is in the table-driven route set");
            assertTrue(hint.contains("GLSMCurrentAttribs." + route[0] + "(index,"),
                    "the hint forwards " + route[0] + " to its GLSM seat");
        }
    }

    /**
     * Raw selection/feedback family is routed to its GLSMDraws seats, not dropped into the
     * counted fallback: every seat already existed, only the transformer's raw route was
     * missing. glRenderMode returns the hit/feedback count, so dropping it breaks the
     * caller's mode switch. Source contract for the same classpath reason as above.
     */
    @Test
    void selectionFeedbackFamilyIsRoutedToItsSeatsNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String[][] routes = {
                {"glRenderMode", "(I)I", "glRenderMode", "GLSMDraws.glRenderMode(mode)"},
                {"glPassThrough", "(F)V", "glPassThrough", "GLSMDraws.glPassThrough(token)"},
                {"glSelectBuffer", "(IJ)V", "glSelectBuffer", "GLSMDraws.glSelectBuffer("},
                {"nglSelectBuffer", "(IJ)V", "glSelectBuffer", "GLSMDraws.glSelectBuffer("},
                {"glFeedbackBuffer", "(IIJ)V", "glFeedbackBuffer", "GLSMDraws.glFeedbackBuffer(type,"},
                {"nglFeedbackBuffer", "(IIJ)V", "glFeedbackBuffer", "GLSMDraws.glFeedbackBuffer(type,"},
                {"glInitNames", "()V", "glInitNames", "GLSMDraws.glInitNames()"},
                {"glPushName", "(I)V", "glPushName", "GLSMDraws.glPushName(name)"},
                {"glPopName", "()V", "glPopName", "GLSMDraws.glPopName()"},
                {"glLoadName", "(I)V", "glLoadName", "GLSMDraws.glLoadName(name)"},
        };
        for (String[] route : routes) {
            assertTrue(!noopSet.contains("\"" + route[0] + "\""),
                    route[0] + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains(
                            "{\"" + route[0] + "\", \"" + route[1] + "\", \"" + route[2] + "\"}"),
                    route[0] + " is in the table-driven route set");
            assertTrue(hint.contains(route[3]),
                    "the hint forwards " + route[0] + " to its GLSM seat");
        }
    }

    /**
     * Raw ARB_imaging family (e229 census): color-table, convolution, histogram and
     * minmax verbs had no seat and no route, so they fell into the counted fallback.
     * They are routed to GLSMDraws guard seats (parameter queries answer 0), not
     * counted as no-ops. Source contract, same classpath reason as the routes above.
     */
    @Test
    void rawImagingFamilyIsRoutedToGuardSeatsNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String seat = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/GLSMDraws.java"));
        for (String name : new String[] {"glColorTable", "glColorSubTable", "glCopyColorTable", "glCopyColorSubTable", "glGetColorTable", "glGetColorTableParameteriv", "glGetColorTableParameterfv", "glConvolutionFilter1D", "glConvolutionFilter2D", "glConvolutionParameterf", "glConvolutionParameteri", "glConvolutionParameterfv", "glConvolutionParameteriv", "glCopyConvolutionFilter1D", "glCopyConvolutionFilter2D", "glGetConvolutionFilter", "glGetConvolutionParameterfv", "glGetConvolutionParameteriv", "glSeparableFilter2D", "glGetSeparableFilter", "glHistogram", "glResetHistogram", "glGetHistogram", "glGetHistogramParameterfv", "glGetHistogramParameteriv", "glMinmax", "glResetMinmax", "glGetMinmax", "glGetMinmaxParameterfv", "glGetMinmaxParameteriv"}) {
            assertTrue(!noopSet.contains("\"" + name + "\""),
                    name + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains("\"" + name + "\", \""),
                    name + " raw route is in the route table");
            assertTrue(hint.contains("GLSMDraws." + name + "("),
                    "the hint forwards " + name + " to its GLSMDraws guard seat");
            assertTrue(seat.contains("guardUnsupportedFFP(\"" + name + "\", IMAGING_MSG)"),
                    name + " seat is an explicit guard, not a silent no-op");
        }
    }

    /**
     * Raw pixel/accumulation remainder and compiled-vertex-array lock are routed to
     * GLSMDraws guard seats, not dropped into the counted fallback: neither seat nor
     * route existed, so these GL11 names vanished silently where glAccum at least
     * warns once. Source contract for the same classpath reason as above.
     */
    @Test
    void pixelAccumRemainderIsRoutedToGuardSeatsNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String draws = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/GLSMDraws.java"));
        String[][] routes = {
                {"glClearAccum", "(FFFF)V", "glClearAccum",
                        "GLSMDraws.glClearAccum(red, green, blue, alpha)"},
                {"glPixelZoom", "(FF)V", "glPixelZoom", "GLSMDraws.glPixelZoom(xfactor, yfactor)"},
                {"glPixelMapfv", "(IIJ)V", "glPixelMapfv", "GLSMDraws.glPixelMapfv(map, mapsize, values)"},
                {"nglPixelMapfv", "(IIJ)V", "glPixelMapfv", "GLSMDraws.glPixelMapfv(map, mapsize, values)"},
                {"glPixelMapuiv", "(IIJ)V", "glPixelMapuiv", "GLSMDraws.glPixelMapuiv(map, mapsize, values)"},
                {"nglPixelMapuiv", "(IIJ)V", "glPixelMapuiv", "GLSMDraws.glPixelMapuiv(map, mapsize, values)"},
                {"glPixelMapusv", "(IIJ)V", "glPixelMapusv", "GLSMDraws.glPixelMapusv(map, mapsize, values)"},
                {"nglPixelMapusv", "(IIJ)V", "glPixelMapusv", "GLSMDraws.glPixelMapusv(map, mapsize, values)"},
                {"glCopyPixels", "(IIIII)V", "glCopyPixels",
                        "GLSMDraws.glCopyPixels(x, y, width, height, type)"},
                {"glDrawPixels", "(IIIIJ)V", "glDrawPixels",
                        "GLSMDraws.glDrawPixels(width, height, format, type, pixels)"},
                {"nglDrawPixels", "(IIIIJ)V", "glDrawPixels",
                        "GLSMDraws.glDrawPixels(width, height, format, type, pixels)"},
                {"glBitmap", "(IIFFFFJ)V", "glBitmap",
                        "GLSMDraws.glBitmap(width, height, xorig, yorig, xmove, ymove, bitmap)"},
                {"nglBitmap", "(IIFFFFJ)V", "glBitmap",
                        "GLSMDraws.glBitmap(width, height, xorig, yorig, xmove, ymove, bitmap)"},
                {"glLockArraysEXT", "(II)V", "glLockArraysEXT", "GLSMDraws.glLockArraysEXT(first, count)"},
                {"glUnlockArraysEXT", "()V", "glUnlockArraysEXT", "GLSMDraws.glUnlockArraysEXT()"},
        };
        for (String[] route : routes) {
            assertTrue(!noopSet.contains("\"" + route[0] + "\""),
                    route[0] + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains(
                            "{\"" + route[0] + "\", \"" + route[1] + "\", \"" + route[2] + "\"}"),
                    route[0] + " is in the table-driven route set");
            assertTrue(hint.contains(route[3]),
                    "the hint forwards " + route[0] + " to its GLSM seat");
            assertTrue(draws.contains("public static void " + route[2] + "("),
                    "the GLSMDraws guard seat for " + route[0] + " exists");
        }
    }

    /**
     * Raw GL43 vertex-binding family and GL42 glBindImageTexture are routed to their GLSM
     * seats, not counted as no-ops: the seats served the mirrored path, but no raw route
     * answered these spellings, so a mod setting up a VAO (or binding an image unit)
     * straight through LWJGL kept the seat's previous state (e166 census).
     */
    @Test
    void rawVertexBindingAndImageTextureAreRoutedToTheirSeatsNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String[][] routes = {
                {"glBindVertexBuffer", "(IIJI)V", "GLSMVertexInput"},
                {"glVertexAttribBinding", "(II)V", "GLSMVertexInput"},
                {"glVertexAttribFormat", "(IIIZI)V", "GLSMVertexInput"},
                {"glVertexAttribIFormat", "(IIII)V", "GLSMVertexInput"},
                {"glBindImageTexture", "(IIIZIII)V", "GLSMTextures"},
        };
        for (String[] route : routes) {
            assertTrue(!noopSet.contains("\"" + route[0] + "\""),
                    route[0] + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains(
                            "{\"" + route[0] + "\", \"" + route[1] + "\", \"" + route[0] + "\"}"),
                    route[0] + " is in the table-driven route set");
            assertTrue(hint.contains(route[2] + "." + route[0] + "("),
                    "the hint forwards " + route[0] + " to its GLSM seat");
        }
    }

    /**
     * Raw glBeginQuery/glEndQuery/glQueryCounter and glFlush/glFinish are routed to their
     * GLSM seats, not dropped into the counted fallback: every seat already existed and the
     * result query was routed, only the lifecycle's raw route was missing, so a query a mod
     * began straight through GL15 never started. Source contract for the same classpath
     * reason as the compile route above.
     */
    @Test
    void queryLifecycleAndSyncPointsAreRoutedToTheirSeatsNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String[][] routes = {
                {"glBeginQuery", "(II)V", "glBeginQuery", "GLSMQueries.glBeginQuery(target, id)"},
                {"glBeginQueryARB", "(II)V", "glBeginQuery", "GLSMQueries.glBeginQuery(target, id)"},
                {"glEndQuery", "(I)V", "glEndQuery", "GLSMQueries.glEndQuery(target)"},
                {"glEndQueryARB", "(I)V", "glEndQuery", "GLSMQueries.glEndQuery(target)"},
                {"glQueryCounter", "(II)V", "glQueryCounter", "GLSMQueries.glQueryCounter(id, target)"},
                {"glFlush", "()V", "glFlush", "GLSMDraws.glFlush()"},
                {"glFinish", "()V", "glFinish", "GLSMDraws.glFinish()"},
        };
        for (String[] route : routes) {
            assertTrue(!noopSet.contains("\"" + route[0] + "\""),
                    route[0] + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains(
                            "{\"" + route[0] + "\", \"" + route[1] + "\", \"" + route[2] + "\"}"),
                    route[0] + " is in the table-driven route set");
            assertTrue(hint.contains(route[3]),
                    "the hint forwards " + route[0] + " to its GLSM seat");
        }
    }

    /**
     * Raw ARB/EXT spellings of glEnable/DisableVertexAttribArray, glBindRenderbuffer,
     * glRenderbufferStorage and glGenerateMipmap are routed to the same seats as the core
     * spellings, not dropped into the counted fallback: the capture seats already accept
     * these names, only the transformer's raw routes matched the core spelling alone
     * (endsWith(core) misses the ARB/EXT suffix). Source contract for the same classpath
     * reason as the compile route above.
     */
    @Test
    void arbExtAliasesAreRoutedToTheirCoreSeatsNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String[] aliases = {
                "glEnableVertexAttribArrayARB", "glDisableVertexAttribArrayARB",
                "glBindRenderbufferARB", "glBindRenderbufferEXT",
                "glRenderbufferStorageARB", "glRenderbufferStorageEXT",
                "glGenerateMipmapARB", "glGenerateMipmapEXT",
        };
        for (String alias : aliases) {
            assertTrue(!noopSet.contains("\"" + alias + "\""),
                    alias + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains("\"" + alias + "\""),
                    alias + " is named by an explicit raw route");
        }
        assertTrue(transformer.contains(
                        "{\"glGenerateMipmapARB\", \"(I)V\", \"glGenerateMipmap\"}"),
                "glGenerateMipmapARB is in the table-driven route set");
        assertTrue(transformer.contains(
                        "{\"glGenerateMipmapEXT\", \"(I)V\", \"glGenerateMipmap\"}"),
                "glGenerateMipmapEXT is in the table-driven route set");
    }

    @Test
    void indexedArrayVectorFormsRouteToTheIndexedSeats() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        for (String row : new String[] {
                "{\"glViewportIndexedv\", \"(ILjava/nio/FloatBuffer;)V\", \"glViewportIndexedv\"}",
                "{\"nglViewportIndexedv\", \"(IJ)V\", \"glViewportIndexedvPtr\"}",
                "{\"glViewportArrayv\", \"(ILjava/nio/FloatBuffer;)V\", \"glViewportArrayv\"}",
                "{\"nglViewportArrayv\", \"(IIJ)V\", \"glViewportArrayvPtr\"}",
                "{\"glScissorIndexedv\", \"(ILjava/nio/IntBuffer;)V\", \"glScissorIndexedv\"}",
                "{\"nglScissorIndexedv\", \"(IJ)V\", \"glScissorIndexedvPtr\"}",
                "{\"glScissorArrayv\", \"(ILjava/nio/IntBuffer;)V\", \"glScissorArrayv\"}",
                "{\"nglScissorArrayv\", \"(IIJ)V\", \"glScissorArrayvPtr\"}",
                "{\"glDepthRangeArrayv\", \"(ILjava/nio/DoubleBuffer;)V\", \"glDepthRangeArrayv\"}",
                "{\"nglDepthRangeArrayv\", \"(IIJ)V\", \"glDepthRangeArrayvPtr\"}"}) {
            assertTrue(transformer.contains(row), "table route exists: " + row);
        }
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        assertTrue(hint.contains("glViewportIndexedvPtr(first + i, v + 16L * i);"),
                "array viewports forward element-wise to the indexed seat");
        assertTrue(hint.contains("glScissorIndexedvPtr(first + i, v + 16L * i);"),
                "array scissor boxes forward element-wise to the indexed seat");
        assertTrue(hint.contains("glDepthRangeIndexed(first + i,"),
                "array depth ranges forward element-wise to the indexed seat");
    }

    /** Raw ARB/NV bindless-texture handle verbs route to their seats (e254). */
    @Test
    void bindlessTextureHandlesAreRoutedNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        for (String[] route : new String[][]{{"glGetTextureHandleARB", "(I)J", "glGetTextureHandleARB"},
                {"glGetTextureHandleNV", "(I)J", "glGetTextureHandleNV"},
                {"glGetTextureSamplerHandleARB", "(II)J", "glGetTextureSamplerHandleARB"},
                {"glGetTextureSamplerHandleNV", "(II)J", "glGetTextureSamplerHandleNV"},
                {"glGetImageHandleARB", "(IIZII)J", "glGetImageHandleARB"},
                {"glGetImageHandleNV", "(IIZII)J", "glGetImageHandleNV"},
                {"glMakeTextureHandleResidentARB", "(J)V", "glMakeTextureHandleResidentARB"},
                {"glMakeTextureHandleResidentNV", "(J)V", "glMakeTextureHandleResidentNV"},
                {"glMakeTextureHandleNonResidentARB", "(J)V", "glMakeTextureHandleNonResidentARB"},
                {"glMakeTextureHandleNonResidentNV", "(J)V", "glMakeTextureHandleNonResidentNV"},
                {"glMakeImageHandleResidentARB", "(JI)V", "glMakeImageHandleResidentARB"},
                {"glMakeImageHandleResidentNV", "(JI)V", "glMakeImageHandleResidentNV"},
                {"glMakeImageHandleNonResidentARB", "(J)V", "glMakeImageHandleNonResidentARB"},
                {"glMakeImageHandleNonResidentNV", "(J)V", "glMakeImageHandleNonResidentNV"},
                {"glIsTextureHandleResidentARB", "(J)Z", "glIsTextureHandleResidentARB"},
                {"glIsTextureHandleResidentNV", "(J)Z", "glIsTextureHandleResidentNV"},
                {"glIsImageHandleResidentARB", "(J)Z", "glIsImageHandleResidentARB"},
                {"glIsImageHandleResidentNV", "(J)Z", "glIsImageHandleResidentNV"},
                {"glUniformHandleui64ARB", "(IJ)V", "glUniformHandleui64ARB"},
                {"glUniformHandleui64NV", "(IJ)V", "glUniformHandleui64NV"},
                {"glProgramUniformHandleui64ARB", "(IIJ)V", "glProgramUniformHandleui64ARB"},
                {"glProgramUniformHandleui64NV", "(IIJ)V", "glProgramUniformHandleui64NV"},
                {"nglUniformHandleui64vARB", "(IIJ)V", "nglUniformHandleui64vARB"},
                {"nglUniformHandleui64vNV", "(IIJ)V", "nglUniformHandleui64vNV"},
                {"nglProgramUniformHandleui64vARB", "(IIIJ)V", "nglProgramUniformHandleui64vARB"},
                {"nglProgramUniformHandleui64vNV", "(IIIJ)V", "nglProgramUniformHandleui64vNV"}}) {
            assertTrue(transformer.contains("{\"" + route[0] + "\", \"" + route[1] + "\", \"" + route[2] + "\"}"),
                    "route row exists: " + route[0]);
        }
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        assertTrue(hint.contains("return org.soutalab.facet.glcompat.GLSMTextures.glGetTextureHandle(texture);"),
                "the hint delegates handle minting to the seat that answers the invalid handle");
        assertTrue(hint.contains("org.soutalab.facet.glcompat.GLSMTextures.glMakeTextureHandleResident(handle);"),
                "the hint delegates resident writes to the guard seat");
        assertTrue(hint.contains("org.soutalab.facet.glcompat.GLSMTextures.glUniformHandleui64v(location, count, address);"),
                "the hint delegates handle-uniform vector writes to the guard seat");
        String seat = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/GLSMTextures.java"));
        assertTrue(seat.contains("guardUnsupportedFFP(\"glMakeTextureHandleResident\", BINDLESS_MSG)"),
                "the seat refuses resident writes by name");
        assertTrue(seat.contains("public static boolean glIsTextureHandleResident(long handle)"),
                "the seat answers residency honestly");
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
        Path fromForgeModule = Paths.get(repoRelative.substring("forge122/".length()));
        if (Files.exists(fromForgeModule)) {
            return fromForgeModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }

    /**
     * glIndex-family/glFogCoord-family are routed to their GLSM seats and glRasterPos-family to the guard refusal, not
     * answered by the no-op set (e106): a mod setting the current index or fog coordinate raw had the
     * value dropped, so the matching query kept answering the initial value, and a raw raster position
     * vanished instead of receiving the refusal the mirrored path gives.
     */
    /**
     * glArrayElement is routed to the GLSMDraws seat, which emits the vertex from the enabled
     * client arrays through ImmediateModeRecorder.arrayElement (e200): unrouted, the raw call
     * was a counted fallback and every vertex a mod emitted this way vanished. Source contract
     * for the same classpath reason as the routes above.
     */
    @Test
    void arrayElementIsRoutedToItsSeatNotCountedAsNoop() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        assertTrue(transformer.contains("{\"glArrayElement\", \"(I)V\", \"glArrayElement\"}"),
                "route row exists");
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        assertTrue(hint.contains("org.soutalab.facet.glcompat.GLSMDraws.glArrayElement(index);"),
                "the hint forwards glArrayElement to its GLSM seat");
        String seat = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/GLSMDraws.java"));
        assertTrue(seat.contains("ImmediateModeRecorder.arrayElement(index);"),
                "the seat emits through the recorder's client-array reader");
    }

    /** Raw texture-view/multisample/APPLE-range/LPointer verbs route to their seats (e232). */
    @Test
    void textureAppleAndLPointerRemainderAreRoutedNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        for (String route : new String[]{"{\"glTextureView\", \"(IIIIIIII)V\", \"glTextureView\"}",
                "{\"glTexImage2DMultisample\", \"(IIIIIZ)V\", \"glTexImage2DMultisample\"}",
                "{\"nglGetTexLevelParameterfv\", \"(IIIJ)V\", \"glGetTexLevelParameterfv\"}",
                "{\"nglGetTextureLevelParameterfv\", \"(IIIJ)V\", \"glGetTextureLevelParameterfv\"}",
                "{\"nglVertexArrayRangeAPPLE\", \"(IJ)V\", \"glVertexArrayRangeAPPLE\"}",
                "{\"nglVertexArrayRangeEXT\", \"(IJ)V\", \"glVertexArrayRangeEXT\"}",
                "{\"nglFlushVertexArrayRangeAPPLE\", \"(IJ)V\", \"glFlushVertexArrayRangeAPPLE\"}",
                "{\"nglFlushVertexArrayRangeEXT\", \"(IJ)V\", \"glFlushVertexArrayRangeEXT\"}",
                "{\"glClientStorageAPPLE\", \"(I)V\", \"glClientStorageAPPLE\"}",
                "{\"glDrawElementArrayAPPLE\", \"(III)V\", \"glDrawElementArrayAPPLE\"}",
                "{\"glDrawRangeElementArrayAPPLE\", \"(IIIII)V\", \"glDrawRangeElementArrayAPPLE\"}",
                "{\"nglMultiDrawElementArrayAPPLE\", \"(IJJI)V\", \"glMultiDrawElementArrayAPPLE\"}",
                "{\"nglMultiDrawRangeElementArrayAPPLE\", \"(IIJJJI)V\", \"glMultiDrawRangeElementArrayAPPLE\"}",
                "{\"nglVertexAttribLPointer\", \"(IIIZIJ)V\", \"glVertexAttribLPointer\"}",
                "{\"nglGetVertexAttribLdv\", \"(IIJ)V\", \"glGetVertexAttribLdv\"}"}) {
            assertTrue(transformer.contains(route), "route row exists: " + route);
        }
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        assertTrue(hint.contains("org.soutalab.facet.glcompat.GLSMDraws.glTextureView(texture, target,"),
                "the hint delegates texture views to the guard seat");
        assertTrue(hint.contains("org.lwjgl.system.MemoryUtil.memPutFloat(params, (float) value);"),
                "the fv level getter writes the measured answer as float");
        assertTrue(hint.contains("org.lwjgl.system.MemoryUtil.memPutDouble(params, 0.0d);"),
                "the Ldv getter writes its zero answer");
    }

    @Test
    void indexFogCoordAndRasterPosAreRoutedNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        for (String name : new String[]{"glIndexd", "glIndexf", "glIndexi", "glIndexs", "glFogCoordf",
                "glRasterPos2i", "glRasterPos4f"}) {
            assertTrue(!noopSet.contains("\"" + name + "\""),
                    name + " has a route and must not be listed in the no-op set");
        }
        for (String route : new String[]{"{\"glIndexd\", \"(D)V\", \"glIndexd\"}",
                "{\"glIndexf\", \"(F)V\", \"glIndexf\"}",
                "{\"glIndexi\", \"(I)V\", \"glIndexi\"}",
                "{\"glIndexs\", \"(S)V\", \"glIndexs\"}",
                "{\"glIndexub\", \"(B)V\", \"glIndexub\"}",
                "{\"glFogCoordf\", \"(F)V\", \"glFogCoordf\"}",
                "{\"glFogCoordd\", \"(D)V\", \"glFogCoordd\"}",
                "{\"nglFogCoordfv\", \"(J)V\", \"glFogCoordfv\"}",
                "{\"nglIndexiv\", \"(J)V\", \"glIndexiv\"}",
                "{\"nglIndexubv\", \"(J)V\", \"glIndexubv\"}",
                "{\"glRasterPos2i\", \"(II)V\", \"glRasterPos2i\"}",
                "{\"glRasterPos4f\", \"(FFFF)V\", \"glRasterPos4f\"}"}) {
            assertTrue(transformer.contains(route), "route row exists: " + route);
        }
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        assertTrue(hint.contains("org.soutalab.facet.glcompat.GLSMCurrentAttribs.glIndexf(index);"),
                "the hint delegates the index setters to the GLSM seat");
        assertTrue(hint.contains("org.soutalab.facet.glcompat.GLSMCurrentAttribs.glFogCoordf(coord);"),
                "the hint delegates the fog-coordinate setters to the GLSM seat");
        assertTrue(hint.contains("org.soutalab.facet.glcompat.GLSMDraws.glRasterPos2i(x, y);"),
                "the hint delegates raster positions to the guard seat");
    }

    /**
     * Transform-feedback / program-pipeline getters are routed to written
     * empty answers, not counted away (q-1267): no capture and no separable
     * execution exist, so queries answer not-active/empty and the varying
     * declaration is refused by name at the guard seat.
     */
    @Test
    void transformFeedbackPipelineGettersAreRoutedNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        for (String route : new String[]{
                "{\"glTransformFeedbackVaryings\", \"(I[Ljava/lang/CharSequence;I)V\", \"glTransformFeedbackVaryings\"}",
                "{\"nglTransformFeedbackVaryings\", \"(IIJI)V\", \"glTransformFeedbackVaryingsNative\"}",
                "name.endsWith(\"glGetTransformFeedbackVarying\")",
                "name.endsWith(\"glGetTransformFeedbackiv\")",
                "name.endsWith(\"glGetProgramPipelineiv\")",
                "name.endsWith(\"glGetProgramPipelineInfoLog\")"}) {
            assertTrue(transformer.contains(route), "route exists: " + route);
        }
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        assertTrue(hint.contains(
                "org.soutalab.facet.glcompat.GLSMDraws.glTransformFeedbackVaryings(program, varyings, bufferMode);"),
                "the hint delegates the varying declaration to the guard seat");
        assertTrue(hint.contains("public static void glGetTransformFeedbackPipelineiv(int object, int pname, long params)"),
                "the iv queries have a written-answer seat");
        assertTrue(hint.contains(
                "public static void glGetProgramPipelineInfoLog(int pipeline, int bufSize, long length, long infoLog)"),
                "the pipeline info log has a written empty answer");
    }

    /**
     * Program-setup remainder is routed, not counted away (e230): location
     * binding reaches the existing GLSMPrograms seats, indexed-output/SSBO/
     * subroutine/non-square-matrix verbs reach guard seats, and the
     * introspection queries write empty answers.
     */
    @Test
    void programSetupRemainderIsRoutedNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        for (String route : new String[]{
                "{\"glBindAttribLocation\", \"(IILjava/lang/CharSequence;)V\", \"glBindAttribLocation\"}",
                "{\"nglBindAttribLocation\", \"(IIJ)V\", \"glBindAttribLocationNative\"}",
                "{\"glBindFragDataLocation\", \"(IILjava/lang/CharSequence;)V\", \"glBindFragDataLocation\"}",
                "{\"nglBindFragDataLocationIndexed\", \"(IIIJ)V\", \"glBindFragDataLocationIndexedNative\"}",
                "{\"glShaderStorageBlockBinding\", \"(III)V\", \"glShaderStorageBlockBinding\"}",
                "{\"nglUniformSubroutinesiv\", \"(IIJ)V\", \"glUniformSubroutinesivNative\"}",
                "{\"glUniformMatrix2x3fv\", \"(IZLjava/nio/FloatBuffer;)V\", \"glUniformMatrix2x3fv\"}",
                "{\"nglUniformMatrix4x3fv\", \"(IIZJ)V\", \"glUniformMatrix4x3fvNative\"}",
                "{\"nglGetUniformIndices\", \"(IIJJ)V\", \"glGetUniformIndicesNative\"}",
                "{\"nglGetActiveAtomicCounterBufferiv\", \"(IIIJ)V\", \"glGetActiveAtomicCounterBufferivNative\"}",
                "{\"nglGetActiveSubroutineUniformiv\", \"(IIIIJ)V\", \"glGetActiveSubroutineUniformivNative\"}",
                "{\"nglGetProgramStageiv\", \"(IIIJ)V\", \"glGetProgramStageivNative\"}",
                "{\"nglGetActiveSubroutineUniformName\", \"(IIIIJJ)V\", \"glGetActiveSubroutineUniformNameNative\"}",
                "{\"nglGetActiveSubroutineName\", \"(IIIIJJ)V\", \"glGetActiveSubroutineNameNative\"}"}) {
            assertTrue(transformer.contains(route), "route exists: " + route);
        }
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        assertTrue(hint.contains(
                "org.soutalab.facet.glcompat.GLSMPrograms.glBindAttribLocation(program, index, name);"),
                "the hint delegates attribute location binding to the GLSM seat");
        assertTrue(hint.contains(
                "org.soutalab.facet.glcompat.GLSMPrograms.glBindFragDataLocation(program, colorNumber, name);"),
                "the hint delegates fragment-output binding to the GLSM seat");
        assertTrue(hint.contains("public static void glGetUniformIndicesNative(int program, int uniformCount,"),
                "uniform indices have a written GL_INVALID_INDEX answer");
    }

    /**
     * Transform-feedback / program-pipeline verbs are routed to their guard seats, not
     * counted away (e205): gen/create/delete/is had generic routes, but the verbs that
     * use the objects had no seat, so a raw capture or pipeline draw vanished silently.
     */
    @Test
    void transformFeedbackAndPipelineVerbsAreRoutedNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        for (String route : new String[]{"{\"glBindTransformFeedback\", \"(II)V\", \"glBindTransformFeedback\"}",
                "{\"glBeginTransformFeedback\", \"(I)V\", \"glBeginTransformFeedback\"}",
                "{\"glEndTransformFeedback\", \"()V\", \"glEndTransformFeedback\"}",
                "{\"glPauseTransformFeedback\", \"()V\", \"glPauseTransformFeedback\"}",
                "{\"glResumeTransformFeedback\", \"()V\", \"glResumeTransformFeedback\"}",
                "{\"glDrawTransformFeedback\", \"(II)V\", \"glDrawTransformFeedback\"}",
                "{\"glDrawTransformFeedbackStream\", \"(III)V\", \"glDrawTransformFeedbackStream\"}",
                "{\"glDrawTransformFeedbackInstanced\", \"(III)V\", \"glDrawTransformFeedbackInstanced\"}",
                "{\"glDrawTransformFeedbackStreamInstanced\", \"(IIII)V\", \"glDrawTransformFeedbackStreamInstanced\"}",
                "{\"glBindProgramPipeline\", \"(I)V\", \"glBindProgramPipeline\"}",
                "{\"glUseProgramStages\", \"(III)V\", \"glUseProgramStages\"}",
                "{\"glActiveShaderProgram\", \"(II)V\", \"glActiveShaderProgram\"}",
                "{\"glValidateProgramPipeline\", \"(I)V\", \"glValidateProgramPipeline\"}"}) {
            assertTrue(transformer.contains(route), "route row exists: " + route);
        }
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        assertTrue(hint.contains("org.soutalab.facet.glcompat.GLSMDraws.glBeginTransformFeedback(primitiveMode);"),
                "the hint delegates transform-feedback capture to the guard seat");
        assertTrue(hint.contains("org.soutalab.facet.glcompat.GLSMDraws.glUseProgramStages(pipeline, stages, program);"),
                "the hint delegates program-pipeline stages to the guard seat");
    }

    /**
     * The raw lighting scalar setters and glShadeModel (e99) are routed to their GLSM
     * seats, not counted as no-ops: each seat and capture route already existed, only
     * the transformer's raw route was missing. Source contract for the same classpath
     * reason as the compile route above.
     */
    @Test
    void rawLightingScalarsAreRoutedToTheirSeatsNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String[][] routes = {
                {"glLightf", "(IIF)V", "GLSMLighting.glLightf(light, pname, param)"},
                {"glLighti", "(III)V", "GLSMLighting.glLighti(light, pname, param)"},
                {"glLightModelf", "(IF)V", "GLSMLighting.glLightModelf(pname, param)"},
                {"glLightModeli", "(II)V", "GLSMLighting.glLightModeli(pname, param)"},
                {"glColorMaterial", "(II)V", "GLSMLighting.glColorMaterial(face, mode)"},
                {"glMaterialf", "(IIF)V", "GLSMLighting.glMaterialf(face, pname, param)"},
                {"glMateriali", "(III)V", "GLSMLighting.glMateriali(face, pname, param)"},
                {"glShadeModel", "(I)V", "GLSMRasterizer.glShadeModel(mode)"},
                {"glLineStipple", "(IS)V", "GLSMRasterizer.glLineStipple(factor, pattern)"},
        };
        for (String[] route : routes) {
            assertTrue(!noopSet.contains("\"" + route[0] + "\""),
                    route[0] + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains(
                            "{\"" + route[0] + "\", \"" + route[1] + "\", \"" + route[0] + "\"}"),
                    route[0] + " is in the table-driven route set");
            assertTrue(hint.contains(route[2]),
                    "the hint forwards " + route[0] + " to its GLSM seat");
        }
        assertTrue(!noopSet.contains("\"glAlphaFunc\""),
                "glAlphaFunc has an explicit route and must not be listed in the no-op set");
    }

    /**
     * DSA program-addressed uniforms are routed to the named program's seat,
     * not counted away (e231): scalar, vector, matrix (incl. non-square) and
     * the glGetProgramUniform readback all reach GLSMPrograms, which writes
     * the named program's block whether or not it is bound.
     */
    @Test
    void programUniformFamilyIsRoutedToItsSeatNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        for (String route : new String[]{
                "MOD_PROGRAM_UNIFORM_SCALAR",
                "MOD_PROGRAM_UNIFORM_VECTOR",
                "MOD_PROGRAM_UNIFORM_MATRIX",
                "\"glProgramUniform\" + n",
                "name.endsWith(\"glGetProgramUniformfv\")",
                "name.endsWith(\"glGetProgramUniformiv\")"}) {
            assertTrue(transformer.contains(route), "route exists: " + route);
        }
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        for (String forward : new String[]{
                "GLSMPrograms.glProgramUniform1f(program, location, x);",
                "GLSMPrograms.glProgramUniform4i(program, location, x, y, z, w);",
                "GLSMPrograms.glProgramUniformMatrix(",
                "GLSMPrograms.glGetProgramUniformfv(",
                "GLSMPrograms.glGetProgramUniformiv("}) {
            assertTrue(hint.contains(forward), "the hint forwards: " + forward);
        }
        String store = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/DirectGlProgramStore.java"));
        assertTrue(store.contains("public void programUniform1f(int program, int location, float v0)"),
                "the store seats program-addressed writes on the named program");
        assertTrue(store.contains("putSamplerOrInts(this.programs.get(program), location, new int[] {v0});"),
                "a program-addressed 1i seats sampler units on the named program");
    }

    /**
     * The raw line-stipple setter is routed to its GLSM seat, not dropped into the counted
     * fallback: the seat and the fragment discard that reads the pattern both existed, only
     * the transformer's raw route was missing (e125 census), so a mod setting its dashed-line
     * pattern straight through GL11 kept the last mirrored pattern. Source contract for the
     * same classpath reason as the sampler routes above.
     */
    @Test
    void rawLineStippleIsRoutedToItsSeatNotCountedAsANoop() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        assertTrue(!transformer.substring(setStart, setEnd).contains("\"glLineStipple\""),
                "glLineStipple has a route and must not be listed in the no-op set");
        assertTrue(transformer.contains("{\"glLineStipple\", \"(IS)V\", \"glLineStipple\"}"),
                "glLineStipple is in the table-driven route set");
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        assertTrue(hint.contains("public static void glLineStipple(int factor, short pattern)"),
                "the hint carries the line-stipple entry point");
        assertTrue(hint.contains("GLSMRasterizer.glLineStipple(factor, pattern)"),
                "the hint forwards glLineStipple to its GLSM seat");
    }

    /**
     * The raw rasterizer fixed-function setters (polygon mode, point parameters, clip plane)
     * are routed to their GLSM seats, not dropped into the counted fallback: the seats existed,
     * only the transformer's raw routes were missing (e131 census), so a mod setting them
     * straight through GL11/GL14 kept the last mirrored state. Source contract for the same
     * classpath reason as the sampler routes above.
     */
    @Test
    void rawRasterizerSettersAreRoutedToTheirSeatsNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String[][] routes = {
                {"glPolygonMode", "(II)V", "GLSMRasterizer.glPolygonMode(face, mode)"},
                {"glPointParameterf", "(IF)V", "GLSMRasterizer.glPointParameterf(pname, param)"},
                {"glPointParameteri", "(II)V", "GLSMRasterizer.glPointParameteri(pname, param)"},
                {"glPointParameterfv", "(ILjava/nio/FloatBuffer;)V",
                        "GLSMRasterizer.glPointParameter(pname, params)"},
                {"glPointParameteriv", "(ILjava/nio/IntBuffer;)V",
                        "GLSMRasterizer.glPointParameter(pname, params)"},
                {"glClipPlane", "(ILjava/nio/DoubleBuffer;)V",
                        "GLSMRasterizer.glClipPlane(plane, equation)"},
        };
        for (String[] route : routes) {
            assertTrue(!noopSet.contains("\"" + route[0] + "\""),
                    route[0] + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains(
                            "{\"" + route[0] + "\", \"" + route[1] + "\", \"" + route[0] + "\"}"),
                    route[0] + " is in the table-driven route set");
            assertTrue(hint.contains(route[2]),
                    "the hint forwards " + route[0] + " to its GLSM seat");
        }
    }

    /**
     * The raw texgen family and the clamped/stipple polygon setters are routed to their seats,
     * not dropped into the counted fallback: the seats existed (NativeTexGen rendering seat,
     * GLSMTexEnvGen ledger seat, GLSMRasterizer), only the transformer's raw routes were
     * missing (e129 census, e132), so a mod writing them straight through GL11 kept the last
     * mirrored state. Source contract for the same classpath reason as the sampler routes above.
     */
    @Test
    void rawTexGenAndPolygonSettersAreRoutedToTheirSeatsNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String[][] routes = {
                {"glTexGenf", "(IIF)V", "glTexGenf", "GLSMTexEnvGen.glTexGenf(coord, pname, param)"},
                {"glTexGeni", "(III)V", "glTexGeni", "GLSMTexEnvGen.glTexGeni(coord, pname, param)"},
                {"glTexGend", "(IID)V", "glTexGend", "GLSMTexEnvGen.glTexGend(coord, pname, param)"},
                {"glTexGenfv", "(IILjava/nio/FloatBuffer;)V", "glTexGenfv",
                        "GLSMTexEnvGen.glTexGen(coord, pname, params)"},
                {"glTexGeniv", "(IILjava/nio/IntBuffer;)V", "glTexGeniv",
                        "GLSMTexEnvGen.glTexGen(coord, pname, params)"},
                {"glTexGendv", "(IILjava/nio/DoubleBuffer;)V", "glTexGendv",
                        "GLSMTexEnvGen.glTexGen(coord, pname, params)"},
                {"nglTexGenfv", "(IIJ)V", "glTexGenPtrF", "memFloatBuffer(values, 4)"},
                {"nglTexGeniv", "(IIJ)V", "glTexGenPtrI", "memGetInt(values)"},
                {"nglTexGendv", "(IIJ)V", "glTexGenPtrD", "memDoubleBuffer(values, 4)"},
                {"glPolygonOffsetClamp", "(FFF)V", "glPolygonOffsetClamp",
                        "GLSMRasterizer.glPolygonOffsetClamp(factor, units, clamp)"},
                {"glPolygonStipple", "(Ljava/nio/ByteBuffer;)V", "glPolygonStipple",
                        "GLSMRasterizer.glPolygonStipple(pattern)"},
                {"nglPolygonStipple", "(J)V", "glPolygonStipplePtr", "memByteBuffer(pattern, 128)"},
        };
        for (String[] route : routes) {
            assertTrue(!noopSet.contains("\"" + route[0] + "\""),
                    route[0] + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains(
                            "{\"" + route[0] + "\", \"" + route[1] + "\", \"" + route[2] + "\"}"),
                    route[0] + " is in the table-driven route set");
            assertTrue(hint.contains(route[3]),
                    "the hint forwards " + route[0] + " to its seat");
        }
        assertTrue(hint.contains("NativeTexGen.current().setMode(coord - 0x2000, mode)"),
                "the rendering seat receives raw texgen modes");
        assertTrue(hint.contains("NativeTexGen.current().setPlane(coord - 0x2000, pname, a, b, c, d)"),
                "the rendering seat receives raw texgen planes");
    }

    /**
     * Raw glClientActiveTexture, glInterleavedArrays, glPixelTransfer* and glAccum are routed
     * to their GLSM seats, not dropped into the counted fallback: every seat already existed,
     * only the transformer's raw route was missing. The client-active unit decides which unit
     * later texcoord-array state lands on, so dropping it misdirects that state to unit 0.
     * Source contract for the same classpath reason as the compile route above.
     */
    @Test
    void clientActiveAndPixelFamilyAreRoutedToTheirSeatsNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String[][] routes = {
                {"glClientActiveTexture", "(I)V", "glClientActiveTexture",
                        "GLSMTextures.glClientActiveTexture(texture)"},
                {"glClientActiveTextureARB", "(I)V", "glClientActiveTexture",
                        "GLSMTextures.glClientActiveTexture(texture)"},
                {"glInterleavedArrays", "(IIJ)V", "glInterleavedArrays",
                        "GLSMVertexInput.glInterleavedArrays(format, stride, pointer)"},
                {"nglInterleavedArrays", "(IIJ)V", "glInterleavedArrays",
                        "GLSMVertexInput.glInterleavedArrays(format, stride, pointer)"},
                {"glPixelTransferf", "(IF)V", "glPixelTransferf",
                        "GLSMDraws.glPixelTransferf(pname, param)"},
                {"glPixelTransferi", "(II)V", "glPixelTransferi",
                        "GLSMDraws.glPixelTransferi(pname, param)"},
                {"glAccum", "(IF)V", "glAccum", "GLSMDraws.glAccum(op, value)"},
        };
        for (String[] route : routes) {
            assertTrue(!noopSet.contains("\"" + route[0] + "\""),
                    route[0] + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains(
                            "{\"" + route[0] + "\", \"" + route[1] + "\", \"" + route[2] + "\"}"),
                    route[0] + " is in the table-driven route set");
            assertTrue(hint.contains(route[3]),
                    "the hint forwards " + route[0] + " to its GLSM seat");
        }
    }


    /**
     * The raw edge-flag/secondary-colour/fog-coordinate client-array pointers are routed to their
     * GLSMVertexInput seats, like the vertex/texcoord/colour/normal pointers already were: the seats
     * and capture cases existed, only the transformer's raw route was missing, so a mod binding
     * these split arrays straight through GL11/GL14 left the records at their defaults. Source
     * contract for the same classpath reason as the compile route above.
     */
    @Test
    void rawClientArrayPointersAreRoutedToTheirSeatsNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String[][] routes = {
                {"glEdgeFlagPointer", "(IJ)V", "GLSMVertexInput.glEdgeFlagPointer(stride, pointer)"},
                {"glSecondaryColorPointer", "(IIIJ)V",
                        "GLSMVertexInput.glSecondaryColorPointer(size, type, stride, pointer)"},
                {"glFogCoordPointer", "(IIJ)V", "GLSMVertexInput.glFogCoordPointer(type, stride, pointer)"},
        };
        for (String[] route : routes) {
            assertTrue(!noopSet.contains("\"" + route[0] + "\""),
                    route[0] + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains("\"ngl" + route[0].substring(2) + "\".equals(name)"),
                    route[0] + " raw route carries the ngl spelling");
            assertTrue(transformer.contains(
                            "\"" + route[0] + "\", \"" + route[1] + "\", false)"),
                    route[0] + " forwards to the hint with its native descriptor");
            assertTrue(hint.contains(route[2]),
                    "the hint forwards " + route[0] + " to its GLSM seat");
        }
    }

    @Test
    void dsaNamedFramebufferRemainderIsRoutedToItsSeatsNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String[][] routes = {
                {"glNamedFramebufferTextureLayer", "(IIIII)V", "glNamedFramebufferTextureLayer", "GLSMFramebuffer.glNamedFramebufferTextureLayer("},
                {"nglNamedFramebufferTextureLayer", "(IIIII)V", "glNamedFramebufferTextureLayer", "GLSMFramebuffer.glNamedFramebufferTextureLayer("},
                {"glNamedFramebufferTextureEXT", "(IIII)V", "glNamedFramebufferTextureEXT", "GLSMFramebuffer.glNamedFramebufferTextureEXT("},
                {"nglNamedFramebufferTextureEXT", "(IIII)V", "glNamedFramebufferTextureEXT", "GLSMFramebuffer.glNamedFramebufferTextureEXT("},
                {"glNamedFramebufferTexture1DEXT", "(IIIII)V", "glNamedFramebufferTexture1DEXT", "GLSMFramebuffer.glNamedFramebufferTexture1DEXT("},
                {"nglNamedFramebufferTexture1DEXT", "(IIIII)V", "glNamedFramebufferTexture1DEXT", "GLSMFramebuffer.glNamedFramebufferTexture1DEXT("},
                {"glNamedFramebufferTexture2DEXT", "(IIIII)V", "glNamedFramebufferTexture2DEXT", "GLSMFramebuffer.glNamedFramebufferTexture2DEXT("},
                {"nglNamedFramebufferTexture2DEXT", "(IIIII)V", "glNamedFramebufferTexture2DEXT", "GLSMFramebuffer.glNamedFramebufferTexture2DEXT("},
                {"glNamedFramebufferTexture3DEXT", "(IIIIII)V", "glNamedFramebufferTexture3DEXT", "GLSMFramebuffer.glNamedFramebufferTexture3DEXT("},
                {"nglNamedFramebufferTexture3DEXT", "(IIIIII)V", "glNamedFramebufferTexture3DEXT", "GLSMFramebuffer.glNamedFramebufferTexture3DEXT("},
                {"glNamedFramebufferTextureFaceEXT", "(IIIII)V", "glNamedFramebufferTextureFaceEXT", "GLSMFramebuffer.glNamedFramebufferTextureFaceEXT("},
                {"nglNamedFramebufferTextureFaceEXT", "(IIIII)V", "glNamedFramebufferTextureFaceEXT", "GLSMFramebuffer.glNamedFramebufferTextureFaceEXT("},
                {"glNamedFramebufferRenderbuffer", "(IIII)V", "glNamedFramebufferRenderbuffer", "GLSMFramebuffer.glNamedFramebufferRenderbuffer("},
                {"nglNamedFramebufferRenderbuffer", "(IIII)V", "glNamedFramebufferRenderbuffer", "GLSMFramebuffer.glNamedFramebufferRenderbuffer("},
                {"glNamedRenderbufferStorage", "(IIII)V", "glNamedRenderbufferStorage", "GLSMFramebuffer.glNamedRenderbufferStorage("},
                {"nglNamedRenderbufferStorage", "(IIII)V", "glNamedRenderbufferStorage", "GLSMFramebuffer.glNamedRenderbufferStorage("},
                {"glGenerateTextureMipmap", "(I)V", "glGenerateTextureMipmap", "GLStateManager.glGenerateTextureMipmap("},
                {"nglGenerateTextureMipmap", "(I)V", "glGenerateTextureMipmap", "GLStateManager.glGenerateTextureMipmap("},
                {"glCopyTextureSubImage3D", "(IIIIIIIII)V", "glCopyTextureSubImage3D", "GLStateManager.glCopyTextureSubImage3D("},
                {"nglCopyTextureSubImage3D", "(IIIIIIIII)V", "glCopyTextureSubImage3D", "GLStateManager.glCopyTextureSubImage3D("},
        };
        for (String[] route : routes) {
            assertTrue(!noopSet.contains("\"" + route[0] + "\""),
                    route[0] + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains(
                            "{\"" + route[0] + "\", \"" + route[1] + "\", \"" + route[2] + "\"}"),
                    route[0] + " is in the table-driven route set");
            assertTrue(hint.contains(route[3]),
                    "the hint forwards " + route[0] + " to its seat");
        }
    }

    /**
     * Raw APPLE VAO bind, EXT multi-texture bind, program validation and program parameter
     * writes are routed to their seats, not dropped into the counted fallback. Source contract
     * for the same classpath reason as above.
     */
    @Test
    void bindValidateRemainderIsRoutedToItsSeatsNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String[][] routes = {
                {"glBindVertexArrayAPPLE", "(I)V", "glBindVertexArrayAPPLE",
                        "GLStateManager.glBindVertexArrayAPPLE(array)"},
                {"glBindMultiTextureEXT", "(III)V", "glBindMultiTextureEXT",
                        "GLStateManager.glBindMultiTextureEXT(texunit, target, texture)"},
                {"glValidateProgram", "(I)V", "glValidateProgram",
                        "GLStateManager.glValidateProgram(program)"},
                {"glValidateProgramARB", "(I)V", "glValidateProgram",
                        "GLStateManager.glValidateProgram(program)"},
                {"glProgramParameteri", "(III)V", "glProgramParameteri",
                        "GLSMPrograms.glProgramParameteri(program, pname, value)"},
                {"glProgramParameteriARB", "(III)V", "glProgramParameteri",
                        "GLSMPrograms.glProgramParameteri(program, pname, value)"},
        };
        for (String[] route : routes) {
            assertTrue(!noopSet.contains("\"" + route[0] + "\""),
                    route[0] + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains(
                            "{\"" + route[0] + "\", \"" + route[1] + "\", \"" + route[2] + "\"}"),
                    route[0] + " is in the table-driven route set");
            assertTrue(hint.contains(route[3]),
                    "the hint forwards " + route[0] + " to its seat");
        }
    }

    /**
     * The raw current-normal and edge-flag spellings route to their GLSMCurrentAttribs seats, not the
     * no-op set: the seats feed the immediate recorder between glBegin/glEnd, so a normal answered by
     * the set left the previous normal on every following vertex. Source contract for the same reason
     * as the compile route above.
     */
    @Test
    void rawNormalAndEdgeFlagRouteToTheirSeatsNotTheNoopSet() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        String noopSet = transformer.substring(setStart, setEnd);
        for (String name : new String[]{"glNormal3f", "glNormal3b", "glNormal3fv", "glNormal3d",
                "glNormal3i", "glEdgeFlag"}) {
            assertTrue(!noopSet.contains("\"" + name + "\""),
                    name + " has a route and must not be listed in the no-op set");
        }
        for (String route : new String[]{"{\"glNormal3f\", \"(FFF)V\", \"glNormal3f\"}",
                "{\"glNormal3b\", \"(BBB)V\", \"glNormal3b\"}",
                "{\"glNormal3s\", \"(SSS)V\", \"glNormal3s\"}",
                "{\"glNormal3d\", \"(DDD)V\", \"glNormal3d\"}",
                "{\"glNormal3i\", \"(III)V\", \"glNormal3i\"}",
                "{\"nglNormal3fv\", \"(J)V\", \"glNormal3fv\"}",
                "{\"glEdgeFlag\", \"(Z)V\", \"glEdgeFlag\"}",
                "{\"nglEdgeFlagv\", \"(J)V\", \"glEdgeFlagv\"}"}) {
            assertTrue(transformer.contains(route), "the route table carries " + route);
        }
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        assertTrue(hint.contains("org.soutalab.facet.glcompat.GLSMCurrentAttribs.glNormal3f(nx, ny, nz);"),
                "the hint delegates the normal to its seat");
        assertTrue(hint.contains("org.soutalab.facet.glcompat.GLSMCurrentAttribs.glEdgeFlag(flag);"),
                "the hint delegates the edge flag to its seat");
    }

    /**
     * Raw unsigned-int and double scalar uniforms are routed to their GLStateManager seats, not
     * dropped into the counted fallback: the mod-program scalar route matches only
     * glUniform[1-4][fi]. Source contract for the same classpath reason as above.
     */
    @Test
    void scalarUniformUiAndDoubleRemainderIsRoutedToItsSeatsNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String[][] routes = {
                {"glUniform1ui", "(II)V", "glUniform1ui", "GLStateManager.glUniform1ui(location, x)"},
                {"glUniform2ui", "(III)V", "glUniform2ui", "GLStateManager.glUniform2ui(location, x, y)"},
                {"glUniform3ui", "(IIII)V", "glUniform3ui", "GLStateManager.glUniform3ui(location, x, y, z)"},
                {"glUniform4ui", "(IIIII)V", "glUniform4ui", "GLStateManager.glUniform4ui(location, x, y, z, w)"},
                {"glUniform1d", "(ID)V", "glUniform1d", "GLStateManager.glUniform1d(location, x)"},
        };
        for (String[] route : routes) {
            assertTrue(!noopSet.contains("\"" + route[0] + "\""),
                    route[0] + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains(
                            "{\"" + route[0] + "\", \"" + route[1] + "\", \"" + route[2] + "\"}"),
                    route[0] + " is in the table-driven route set");
            assertTrue(hint.contains(route[3]),
                    "the hint forwards " + route[0] + " to its GLStateManager seat");
        }
    }

    /**
     * Raw invalidate family is routed to explicit no-op seats, not dropped into
     * the counted fallback: neither seat nor route existed. Invalidation is
     * advisory only, so keeping contents is spec-correct. Source contract for
     * the same classpath reason as above.
     */
    @Test
    void invalidateFamilyIsRoutedToExplicitNoopSeats() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String draws = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/GLSMDraws.java"));
        String[][] routes = {
                {"glInvalidateBufferData", "(I)V", "glInvalidateBufferData",
                        "GLSMDraws.glInvalidateBufferData(buffer)"},
                {"glInvalidateBufferSubData", "(IJJ)V", "glInvalidateBufferSubData",
                        "GLSMDraws.glInvalidateBufferSubData(buffer, offset, length)"},
                {"glInvalidateTexImage", "(II)V", "glInvalidateTexImage",
                        "GLSMDraws.glInvalidateTexImage(texture, level)"},
                {"glInvalidateTexSubImage", "(IIIIIIII)V", "glInvalidateTexSubImage",
                        "GLSMDraws.glInvalidateTexSubImage(texture, level, xoffset, yoffset,"},
                {"glInvalidateFramebuffer", "(IIJ)V", "glInvalidateFramebufferPtr",
                        "GLSMDraws.glInvalidateFramebuffer(target, numAttachments, attachments)"},
                {"nglInvalidateFramebuffer", "(IIJ)V", "glInvalidateFramebufferPtr",
                        "GLSMDraws.glInvalidateFramebuffer(target, numAttachments, attachments)"},
                {"glInvalidateSubFramebuffer", "(IIJIIII)V", "glInvalidateSubFramebufferPtr",
                        "GLSMDraws.glInvalidateSubFramebuffer(target, numAttachments,"},
                {"nglInvalidateSubFramebuffer", "(IIJIIII)V", "glInvalidateSubFramebufferPtr",
                        "GLSMDraws.glInvalidateSubFramebuffer(target, numAttachments,"},
        };
        for (String[] route : routes) {
            assertTrue(!noopSet.contains("\"" + route[0] + "\""),
                    route[0] + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains(
                            "{\"" + route[0] + "\", \"" + route[1] + "\", \"" + route[2] + "\"}"),
                    route[0] + " is in the table-driven route set");
            assertTrue(hint.contains(route[3]),
                    "the hint forwards " + route[0] + " to its GLSM seat");
        }
        for (String seat : new String[] {"glInvalidateBufferData", "glInvalidateBufferSubData",
                "glInvalidateTexImage", "glInvalidateTexSubImage", "glInvalidateFramebuffer",
                "glInvalidateSubFramebuffer"}) {
            assertTrue(draws.contains("public static void " + seat + "("),
                    "the GLSMDraws seat for " + seat + " exists");
        }
    }

    /**
     * Raw immutable-storage remainder (e188): 1D and multisample storage,
     * bound and DSA, route to the extent-record seats instead of the counted
     * fallback. Source contract for the same classpath reason as above.
     */
    @Test
    void texStorageRemainderIsRoutedToExtentSeats() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String[][] routes = {
                {"glTextureStorage1D", "glTexStorageNamed1D"},
                {"glTexStorage1D", "glTexStorage1D"},
                {"glTextureStorage2DMultisample", "glTexStorageNamedMultisample"},
                {"glTextureStorage3DMultisample", "glTexStorageNamedMultisample"},
                {"glTexStorage2DMultisample", "glTexStorageMultisample"},
                {"glTexStorage3DMultisample", "glTexStorageMultisample"},
        };
        for (String[] route : routes) {
            assertTrue(transformer.contains("\"" + route[0] + "\""),
                    route[0] + " is answered by the transformer");
            assertTrue(transformer.contains("\"" + route[1] + "\""),
                    route[0] + " forwards to the " + route[1] + " seat");
            assertTrue(hint.contains("public static void " + route[1] + "("),
                    "the hint seat " + route[1] + " exists");
        }
        assertTrue(hint.contains("recordExtent(target, 0, internalFormat, width, 1)"),
                "1D storage records a height-1 extent");
        assertTrue(hint.contains("recordExtentForName(texture, 0, internalFormat, width, 1)"),
                "DSA 1D storage records a height-1 extent under the name");
    }

    /**
     * Raw tessellation / sample-shading state is routed to GLSM seats, not
     * dropped into the counted fallback: neither seat nor route existed (e192).
     * Source contract for the same classpath reason as above.
     */
    @Test
    void patchAndSampleShadingStateIsRoutedToSeats() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String rasterizer = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/GLSMRasterizer.java"));
        String[][] routes = {
                {"glPatchParameteri", "(II)V", "glPatchParameteri",
                        "GLSMRasterizer.glPatchParameteri(pname, value)"},
                {"glPatchParameterfv", "(IJ)V", "glPatchParameterfvPtr",
                        "GLSMRasterizer.glPatchParameterfv(pname, read)"},
                {"nglPatchParameterfv", "(IJ)V", "glPatchParameterfvPtr",
                        "GLSMRasterizer.glPatchParameterfv(pname, read)"},
                {"glMinSampleShading", "(F)V", "glMinSampleShading",
                        "GLSMRasterizer.glMinSampleShading(value)"},
                {"glPrimitiveBoundingBox", "(FFFFFFFF)V", "glPrimitiveBoundingBox",
                        "GLSMRasterizer.glPrimitiveBoundingBox(minX, minY, minZ, minW,"},
                {"glPrimitiveBoundingBoxARB", "(FFFFFFFF)V", "glPrimitiveBoundingBox",
                        "GLSMRasterizer.glPrimitiveBoundingBox(minX, minY, minZ, minW,"},
                {"glPrimitiveBoundingBoxEXT", "(FFFFFFFF)V", "glPrimitiveBoundingBox",
                        "GLSMRasterizer.glPrimitiveBoundingBox(minX, minY, minZ, minW,"},
        };
        for (String[] route : routes) {
            assertTrue(!noopSet.contains("\"" + route[0] + "\""),
                    route[0] + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains(
                            "{\"" + route[0] + "\", \"" + route[1] + "\", \"" + route[2] + "\"}"),
                    route[0] + " is in the table-driven route set");
            assertTrue(hint.contains(route[3]),
                    "the hint forwards " + route[0] + " to its GLSM seat");
        }
        assertTrue(rasterizer.contains("ctx().patchVertices = value"),
                "the seat records GL_PATCH_VERTICES");
        assertTrue(rasterizer.contains("ctx().minSampleShadingValue"),
                "the seat records the min sample shading rate");
    }

    /**
     * Raw glFrustum and glTexGen setters are routed to their seats, not dropped into
     * the counted fallback: the backend frustum mirror and GLSMTexEnvGen seats existed,
     * only the raw routes were missing (e189). Source contract, same classpath reason
     * as the tests above.
     */
    @Test
    void frustumAndTexGenSettersAreRoutedToTheirSeats() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String[][] routes = {
                {"glFrustum", "(DDDDDD)V", "glFrustum", "backend.frustum(left, right, bottom, top, near, far)"},
                {"glTexGeni", "(III)V", "glTexGeni", "GLSMTexEnvGen.glTexGeni(coord, pname, param)"},
                {"glTexGenf", "(IIF)V", "glTexGenf", "GLSMTexEnvGen.glTexGenf(coord, pname, param)"},
                {"glTexGend", "(IID)V", "glTexGend", "GLSMTexEnvGen.glTexGend(coord, pname, param)"},
                {"glTexGeniv", "(IIJ)V", "glTexGenivPtr", "GLSMTexEnvGen.glTexGen(coord, pname, java.nio.IntBuffer.wrap(values))"},
                {"nglTexGeniv", "(IIJ)V", "glTexGenivPtr", "GLSMTexEnvGen.glTexGen(coord, pname, java.nio.IntBuffer.wrap(values))"},
                {"glTexGenfv", "(IIJ)V", "glTexGenfvPtr", "GLSMTexEnvGen.glTexGen(coord, pname, java.nio.FloatBuffer.wrap(values))"},
                {"nglTexGenfv", "(IIJ)V", "glTexGenfvPtr", "GLSMTexEnvGen.glTexGen(coord, pname, java.nio.FloatBuffer.wrap(values))"},
                {"glTexGendv", "(IIJ)V", "glTexGendvPtr", "GLSMTexEnvGen.glTexGen(coord, pname, java.nio.DoubleBuffer.wrap(values))"},
                {"nglTexGendv", "(IIJ)V", "glTexGendvPtr", "GLSMTexEnvGen.glTexGen(coord, pname, java.nio.DoubleBuffer.wrap(values))"},
        };
        for (String[] route : routes) {
            assertTrue(!noopSet.contains("\"" + route[0] + "\""),
                    route[0] + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains(
                            "{\"" + route[0] + "\", \"" + route[1] + "\", \"" + route[2] + "\"}"),
                    route[0] + " is in the table-driven route set");
            assertTrue(hint.contains(route[3]),
                    "the hint forwards " + route[0] + " to its seat");
        }
    }

    /**
     * Raw buffer textures (e203): bound, range and DSA forms route to the
     * extent-record seats instead of the counted fallback. Source contract
     * for the same classpath reason as above.
     */
    @Test
    void texBufferFamilyIsRoutedToExtentSeats() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String[][] routes = {
                {"glTextureBufferRange", "glTextureBufferRangeNamed"},
                {"glTexBufferRange", "glTexBufferRange"},
                {"glTextureBuffer", "glTextureBufferNamed"},
                {"glTexBufferARB", "glTexBuffer"},
        };
        for (String[] route : routes) {
            assertTrue(transformer.contains("\"" + route[0] + "\""),
                    route[0] + " is answered by the transformer");
            assertTrue(transformer.contains("\"" + route[1] + "\""),
                    route[0] + " forwards to the " + route[1] + " seat");
            assertTrue(hint.contains("public static void " + route[1] + "("),
                    "the hint seat " + route[1] + " exists");
        }
        assertTrue(hint.contains("recordExtentForName(texture, 0, internalFormat, width, 1)"),
                "DSA buffer texture records a one-row extent under the name");
        assertTrue(hint.contains("logicalSizeOf(buffer, 0)"),
                "whole-buffer form derives its byte count from the storage record");
    }

    /**
     * DSA named-buffer remainder (e198 census): glFlushMappedNamedBufferRange had neither a
     * seat nor a raw route, so a mod publishing a mapped range by name was counted away and
     * the writes never reached the sink until unmap; glGetNamedBufferPointerv fell into the
     * counted fallback instead of the zero pointer answer its bound spelling gives. Source
     * contract for the same classpath reason as the compile route above.
     */
    @Test
    void namedBufferFlushAndPointerQueryAreRoutedNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        assertTrue(!noopSet.contains("\"glFlushMappedNamedBufferRange\""),
                "glFlushMappedNamedBufferRange has a route and must not be listed in the no-op set");
        assertTrue(transformer.contains(
                        "{\"glFlushMappedNamedBufferRange\", \"(IJJ)V\", \"glFlushMappedNamedBufferRange\"}"),
                "glFlushMappedNamedBufferRange is in the table-driven route set");
        assertTrue(hint.contains("GLSMBuffers.glFlushMappedNamedBufferRange(buffer, offset, length)"),
                "the hint forwards glFlushMappedNamedBufferRange to its GLSM seat");
        assertTrue(transformer.contains("name.endsWith(\"glGetNamedBufferPointerv\")"),
                "glGetNamedBufferPointerv shares the zero pointer answer");
        String store = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/DirectGlResourceStore.java"));
        assertTrue(store.contains("flushMappedRange(liveBuffer(buffer), offset, length)"),
                "the named flush resolves through the live-buffer lookup, not a binding point");
    }

    /**
     * Raw legacy pixel / array-element draws are routed to the GLSMDraws guard seats, not
     * dropped into the counted fallback (e197): neither seat nor route existed. They are
     * draws at the raster position (or a client-array fetch), so the seat refuses by name
     * like glRasterPos instead of silently no-oping. Source contract for the same classpath
     * reason as above.
     */
    @Test
    void legacyPixelDrawsAreRoutedToGuardSeats() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String draws = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/GLSMDraws.java"));
        String[][] routes = {
                {"glArrayElement", "(I)V", "glArrayElement",
                        "GLSMDraws.glArrayElement(index)"},
                {"glBitmap", "(IIFFFFLjava/nio/ByteBuffer;)V", "glBitmap",
                        "GLSMDraws.glBitmap(width, height, xorig, yorig, xmove, ymove, bitmap)"},
                {"nglBitmap", "(IIFFFFJ)V", "glBitmapPtr",
                        "GLSMDraws.glBitmap(width, height, xorig, yorig, xmove, ymove, bitmap)"},
                {"glDrawPixels", "(IIIILjava/nio/ByteBuffer;)V", "glDrawPixels",
                        "GLSMDraws.glDrawPixels(width, height, format, type, pixels)"},
                {"glDrawPixels", "(IIIILjava/nio/IntBuffer;)V", "glDrawPixels",
                        "GLSMDraws.glDrawPixels(width, height, format, type, pixels)"},
                {"glDrawPixels", "(IIIILjava/nio/FloatBuffer;)V", "glDrawPixels",
                        "GLSMDraws.glDrawPixels(width, height, format, type, pixels)"},
                {"glDrawPixels", "(IIIILjava/nio/ShortBuffer;)V", "glDrawPixels",
                        "GLSMDraws.glDrawPixels(width, height, format, type, pixels)"},
                {"nglDrawPixels", "(IIIIJ)V", "glDrawPixelsPtr",
                        "GLSMDraws.glDrawPixels(width, height, format, type, pixels)"},
                {"glCopyPixels", "(IIIII)V", "glCopyPixels",
                        "GLSMDraws.glCopyPixels(x, y, width, height, type)"},
        };
        for (String[] route : routes) {
            assertTrue(!noopSet.contains("\"" + route[0] + "\""),
                    route[0] + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains(
                            "{\"" + route[0] + "\", \"" + route[1] + "\", \"" + route[2] + "\"}"),
                    route[0] + " " + route[1] + " is in the table-driven route set");
            assertTrue(hint.contains(route[3]),
                    "the hint forwards " + route[0] + " to its GLSM seat");
        }
        // glArrayElement has a real fetch seat (e200), not a guard refusal; only the pixel draws refuse.
        for (String seat : new String[] {"glBitmap", "glDrawPixels", "glCopyPixels"}) {
            assertTrue(draws.contains("public static void " + seat + "("),
                    "the GLSMDraws seat for " + seat + " exists");
            assertTrue(draws.contains("guardUnsupportedFFP(\"" + seat + "\""),
                    "the GLSMDraws seat for " + seat + " refuses by name");
        }
    }

    /** Raw DSA vertex-array family is routed to its seats, not counted as no-ops (e204). */
    @Test
    void dsaVertexArrayFamilyIsRoutedToItsSeatsNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String[][] routes = {
                {"glEnableVertexArrayAttrib", "(II)V", "glEnableVertexArrayAttrib", "GLSMVertexInput.glEnableVertexArrayAttrib("},
                {"glDisableVertexArrayAttrib", "(II)V", "glDisableVertexArrayAttrib", "GLSMVertexInput.glDisableVertexArrayAttrib("},
                {"glVertexArrayElementBuffer", "(II)V", "glVertexArrayElementBuffer", "GLSMVertexInput.glVertexArrayElementBuffer("},
                {"glVertexArrayVertexBuffer", "(IIIJI)V", "glVertexArrayVertexBuffer", "GLSMVertexInput.glVertexArrayVertexBuffer("},
                {"nglVertexArrayVertexBuffers", "(IIIJJJ)V", "glVertexArrayVertexBuffersPtr", "GLSMVertexInput.glVertexArrayVertexBuffer("},
                {"nglBindVertexBuffers", "(IIJJJ)V", "glBindVertexBuffersPtr", "GLSMVertexInput.glBindVertexBuffer("},
                {"glVertexArrayAttribFormat", "(IIIIZI)V", "glVertexArrayAttribFormat", "GLSMVertexInput.glVertexArrayAttribFormat("},
                {"glVertexArrayAttribIFormat", "(IIIII)V", "glVertexArrayAttribIFormat", "GLSMVertexInput.glVertexArrayAttribIFormat("},
                {"glVertexArrayAttribLFormat", "(IIIII)V", "glVertexArrayAttribLFormat", "GLSMVertexInput.glVertexArrayAttribLFormat("},
                {"glVertexArrayAttribBinding", "(III)V", "glVertexArrayAttribBinding", "GLSMVertexInput.glVertexArrayAttribBinding("},
                {"glVertexArrayBindingDivisor", "(III)V", "glVertexArrayBindingDivisor", "GLSMVertexInput.glVertexArrayBindingDivisor("},
                {"nglGetVertexArrayiv", "(IIJ)V", "glGetVertexArrayiv", "GLSMVertexInput.glGetVertexArrayiv("},
                {"nglGetVertexArrayIndexediv", "(IIIJ)V", "glGetVertexArrayIndexediv", "GLSMVertexInput.glGetVertexArrayIndexediv("},
                {"nglGetVertexArrayIndexed64iv", "(IIIJ)V", "glGetVertexArrayIndexed64iv", "GLSMVertexInput.glGetVertexArrayIndexed64iv("},
        };
        for (String[] route : routes) {
            assertTrue(!noopSet.contains("\"" + route[0] + "\""),
                    route[0] + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains(
                            "{\"" + route[0] + "\", \"" + route[1] + "\", \"" + route[2] + "\"}"),
                    route[0] + " is in the table-driven route set");
            assertTrue(hint.contains(route[3]),
                    "the hint forwards " + route[0] + " to its seat");
        }
    }

    /**
     * Raw program-lifecycle remainder (e170 census): deleteShader/detach/validate/
     * programParameteri and attrib/frag-data location bindings are routed to their
     * GLSMPrograms seats, not counted as no-ops. Source contract, same classpath
     * reason as the compile route above.
     */
    @Test
    void programLifecycleRemainderIsRoutedToItsSeatsNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String[][] routes = {
                {"glDeleteShader", "(I)V", "glDeleteShader", "GLSMPrograms.glDeleteShader(shader)"},
                {"glDetachShader", "(II)V", "glDetachShader", "GLSMPrograms.glDetachShader(program, shader)"},
                {"glValidateProgram", "(I)V", "glValidateProgram", "GLStateManager.glValidateProgram(program)"},
                {"glProgramParameteri", "(III)V", "glProgramParameteri",
                        "GLSMPrograms.glProgramParameteri(program, pname, value)"},
                {"glBindAttribLocation", "(IILjava/lang/CharSequence;)V", "glBindAttribLocation",
                        "GLSMPrograms.glBindAttribLocation(program, index, name)"},
                {"nglBindAttribLocation", "(IIJ)V", "glBindAttribLocationPtr",
                        "GLSMPrograms.glBindAttribLocation(program, index,"},
                {"glBindAttribLocationARB", "(IILjava/lang/CharSequence;)V", "glBindAttribLocation",
                        "GLSMPrograms.glBindAttribLocation(program, index, name)"},
                {"nglBindAttribLocationARB", "(IIJ)V", "glBindAttribLocationPtr",
                        "GLSMPrograms.glBindAttribLocation(program, index,"},
                {"glBindFragDataLocation", "(IILjava/lang/CharSequence;)V", "glBindFragDataLocation",
                        "GLSMPrograms.glBindFragDataLocation(program, colorNumber, name)"},
                {"nglBindFragDataLocation", "(IIJ)V", "glBindFragDataLocationPtr",
                        "GLSMPrograms.glBindFragDataLocation(program, colorNumber,"},
        };
        for (String[] route : routes) {
            assertTrue(!noopSet.contains("\"" + route[0] + "\""),
                    route[0] + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains(
                            "{\"" + route[0] + "\", \"" + route[1] + "\", \"" + route[2] + "\"}"),
                    route[0] + " is in the table-driven route set");
            assertTrue(hint.contains(route[3]),
                    "the hint forwards " + route[0] + " to its GLSMPrograms seat");
        }
    }

    /**
     * Raw blit/sync/flush/compressed-sub remainder (e175 census): glBlitFramebuffer,
     * glWaitSync, glFlushMappedBufferRange and the compressed sub-image updates are
     * routed to their GLSM seats, not counted as no-ops. Source contract, same
     * classpath reason as the compile route above.
     */
    @Test
    void blitSyncFlushCompressedSubRemainderIsRoutedToItsSeatsNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String[][] routes = {
                {"glBlitFramebuffer", "(IIIIIIIIII)V", "glBlitFramebuffer",
                        "GLSMFramebuffer.glBlitFramebuffer("},
                {"glWaitSync", "(JIJ)V", "glWaitSync", "GLSMBuffers.glWaitSync(sync, flags, timeout)"},
                {"nglWaitSync", "(JIJ)V", "glWaitSync", "GLSMBuffers.glWaitSync(sync, flags, timeout)"},
                {"glFlushMappedBufferRange", "(IJJ)V", "glFlushMappedBufferRange",
                        "GLSMBuffers.glFlushMappedBufferRange(target, offset, length)"},
                {"glCompressedTexSubImage2D", "(IIIIIIIIJ)V", "glCompressedTexSubImage2DPtr",
                        "GLStateManager.glCompressedTexSubImage2D("},
                {"nglCompressedTexSubImage2D", "(IIIIIIIIJ)V", "glCompressedTexSubImage2DPtr",
                        "GLStateManager.glCompressedTexSubImage2D("},
                {"glCompressedTexSubImage3D", "(IIIIIIIIIIJ)V", "glCompressedTexSubImage3DPtr",
                        "GLStateManager.glCompressedTexSubImage3D("},
                {"nglCompressedTexSubImage3D", "(IIIIIIIIIIJ)V", "glCompressedTexSubImage3DPtr",
                        "GLStateManager.glCompressedTexSubImage3D("},
        };
        for (String[] route : routes) {
            assertTrue(!noopSet.contains("\"" + route[0] + "\""),
                    route[0] + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains("{\"" + route[0] + "\", \"" + route[1]
                            + "\", \"" + route[2] + "\"}"),
                    route[0] + " is routed in the default-return table");
            assertTrue(hint.contains(route[3]),
                    "the hint forwards " + route[0] + " to its GLSM seat");
        }
    }

    /**
     * Raw multi-bind and copy-tex remainder is routed to its GLSMTextures seats, not dropped
     * into the counted fallback: every seat already existed, only the transformer's raw route
     * was missing. Source contract for the same classpath reason as above.
     */
    @Test
    void multiBindCopyTexRemainderIsRoutedToItsSeatsNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String[][] routes = {
                {"glBindSamplers", "(IIJ)V", "glBindSamplers", "GLSMTextures.glBindSamplers(first, count,"},
                {"nglBindSamplers", "(IIJ)V", "glBindSamplers", "GLSMTextures.glBindSamplers(first, count,"},
                {"glBindTextures", "(IIJ)V", "glBindTextures", "GLSMTextures.glBindTextures(first, count,"},
                {"nglBindTextures", "(IIJ)V", "glBindTextures", "GLSMTextures.glBindTextures(first, count,"},
                {"glBindImageTextures", "(IIJ)V", "glBindImageTextures",
                        "GLSMTextures.glBindImageTextures(first, count,"},
                {"nglBindImageTextures", "(IIJ)V", "glBindImageTextures",
                        "GLSMTextures.glBindImageTextures(first, count,"},
                {"glCopyTexImage1D", "(IIIIIII)V", "glCopyTexImage1D", "GLSMTextures.glCopyTexImage1D(target,"},
                {"nglCopyTexImage1D", "(IIIIIII)V", "glCopyTexImage1D", "GLSMTextures.glCopyTexImage1D(target,"},
                {"glCopyTexSubImage1D", "(IIIIII)V", "glCopyTexSubImage1D",
                        "GLSMTextures.glCopyTexSubImage1D(target,"},
                {"nglCopyTexSubImage1D", "(IIIIII)V", "glCopyTexSubImage1D",
                        "GLSMTextures.glCopyTexSubImage1D(target,"},
                {"glCopyTexSubImage3D", "(IIIIIIIII)V", "glCopyTexSubImage3D",
                        "GLSMTextures.glCopyTexSubImage3D(target,"},
                {"nglCopyTexSubImage3D", "(IIIIIIIII)V", "glCopyTexSubImage3D",
                        "GLSMTextures.glCopyTexSubImage3D(target,"},
        };
        for (String[] route : routes) {
            assertTrue(!noopSet.contains("\"" + route[0] + "\""),
                    route[0] + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains(
                            "{\"" + route[0] + "\", \"" + route[1] + "\", \"" + route[2] + "\"}"),
                    route[0] + " is in the table-driven route set");
            assertTrue(hint.contains(route[3]),
                    "the hint forwards " + route[0] + " to its GLSM seat");
        }
    }

    /**
     * Raw base-vertex draw remainder is routed to its GLSMDraws seats, not dropped into the
     * counted fallback: seats and capture cases already existed, only the raw route was missing.
     */
    @Test
    void baseVertexDrawRemainderIsRoutedToItsSeatsNotCountedAsNoops() throws IOException {
        String transformer = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java"));
        int setStart = transformer.indexOf("VOID_NOOPS = new java.util.HashSet<>");
        int setEnd = transformer.indexOf("));", setStart);
        assertTrue(setStart >= 0 && setEnd > setStart, "the no-op set definition exists");
        String noopSet = transformer.substring(setStart, setEnd);
        String hint = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java"));
        String[][] routes = {
                {"glDrawRangeElementsBaseVertex", "(IIIILjava/nio/ByteBuffer;I)V",
                        "glDrawRangeElementsBaseVertex", "drawRangeElementsBaseVertexRoute(mode, start,"},
                {"nglDrawRangeElementsBaseVertex", "(IIIIIJI)V",
                        "glDrawRangeElementsBaseVertex", "drawRangeElementsBaseVertexRoute(mode, start,"},
                {"glMultiDrawElementsBaseVertex",
                        "(ILjava/nio/IntBuffer;ILorg/lwjgl/PointerBuffer;Ljava/nio/IntBuffer;)V",
                        "glMultiDrawElementsBaseVertex", "multiDrawElementsBaseVertexRoute(mode, counts,"},
                {"nglMultiDrawElementsBaseVertex", "(IJIJIJ)V",
                        "glMultiDrawElementsBaseVertex", "multiDrawElementsBaseVertexRoute(mode, counts,"},
        };
        for (String[] route : routes) {
            assertTrue(!noopSet.contains("\"" + route[0] + "\""),
                    route[0] + " has a route and must not be listed in the no-op set");
            assertTrue(transformer.contains(
                            "{\"" + route[0] + "\", \"" + route[1] + "\", \"" + route[2] + "\"}"),
                    route[0] + " is in the table-driven route set");
            assertTrue(hint.contains(route[3]),
                    "the hint forwards " + route[0] + " to its capture route");
        }
    }

    // ---- Execution tests (issue #451): the hint seats that run device-free, driven directly ----

    @Test
    void routedHintSeatsResolveAsPublicStaticEntryPoints() throws Exception {
        // The transformer emits INVOKESTATIC to these exact signatures; a renamed or
        // re-typed seat is a linkage death in a mod, not a compile error here.
        Object[][] seats = {
                {"glCompileShader", new Class<?>[] {int.class}},
                {"glLegacyVertexV", new Class<?>[] {int.class, int.class, long.class}},
                {"glLegacyVertex4s", new Class<?>[] {int.class, int.class, int.class, int.class}},
                {"glLineStipple", new Class<?>[] {int.class, short.class}},
                {"glDrawArraysInstanced", new Class<?>[] {int.class, int.class, int.class, int.class}},
                {"glDrawElementsInstanced",
                        new Class<?>[] {int.class, int.class, int.class, long.class, int.class}},
                {"noteSurfaceNoop", new Class<?>[] {int.class}},
                {"noteUnsupportedInstanced", new Class<?>[] {String.class, String.class}},
        };
        for (Object[] seat : seats) {
            java.lang.reflect.Method method = FacetGllessHint.class.getMethod(
                    (String) seat[0], (Class<?>[]) seat[1]);
            assertTrue(java.lang.reflect.Modifier.isPublic(method.getModifiers())
                            && java.lang.reflect.Modifier.isStatic(method.getModifiers()),
                    seat[0] + " must stay a public static transformer target");
            assertEquals(void.class, method.getReturnType(), seat[0] + " answers with a plain return");
        }
    }

    @Test
    void surfaceNoopCountsArrayIsTheLiveCensusAtItsBounds() {
        int[] counts = FacetGllessHint.surfaceNoopCounts();
        assertSame(counts, FacetGllessHint.surfaceNoopCounts(),
                "the report reads the same live array the counting door writes");
        assertEquals(4096, counts.length, "sized to the transformer's tracking bound");
        int lastBefore = counts[counts.length - 1];
        FacetGllessHint.noteSurfaceNoop(counts.length - 1);
        assertEquals(lastBefore + 1, counts[counts.length - 1],
                "the last tracked id counts like any other");
        FacetGllessHint.noteSurfaceNoop(counts.length);
        assertEquals(lastBefore + 1, counts[counts.length - 1],
                "the first untracked id must not wrap into the last count");
    }

    @Test
    void deviceFreeHintAnswersAreTheHonestZeroAnswers() {
        assertEquals(16384, FacetGllessHint.claimedMaxTextureSize(),
                "the one claimed texture extent every surface answers");
        assertFalse(FacetGllessHint.glIsObject(0), "name 0 is no object on any surface");
        assertFalse(FacetGllessHint.glIsObjectOfKind(FacetGllessHint.KIND_TEXTURE, 0),
                "name 0 is no texture either");
        assertFalse(FacetGllessHint.glIsSync(0L), "sync 0 is no sync object");
        // Empty generator calls write nothing and must not fault on the null buffer.
        FacetGllessHint.glGenNames(0, 0L);
        FacetGllessHint.glGenNames(-1, 0L);
        FacetGllessHint.glGenNames(0, 0L, FacetGllessHint.KIND_TEXTURE);
        FacetGllessHint.glGenNames(3, 0L, FacetGllessHint.KIND_BUFFER);
    }

    @Test
    void unsupportedInstancedSummaryCountsEachKindApart() {
        String name = "glDrawArraysInstancedBaseInstance";
        String before = FacetGllessHint.unsupportedInstancedSummary();
        FacetGllessHint.noteUnsupportedInstanced(name, "baseInstance");
        FacetGllessHint.noteUnsupportedInstanced(name, "baseInstance");
        String after = FacetGllessHint.unsupportedInstancedSummary();
        assertTrue(after.contains(name + "/baseInstance="),
                "the narrowing kind lands in the aggregate the surface report prints");
        assertFalse(before.equals(after), "each noted narrowing moves the aggregate");
        assertTrue(after.startsWith("dropped="), "the summary leads with the total dropped");
    }

    @Test
    void transformerBytecodeCarriesTheCountingRoute() throws Exception {
        // Class-file resolution of the same contract the source pins state: the compiled
        // transformer - the artifact Mixin/LaunchWrapper actually runs - names the counting
        // door and both surface-report lines, whatever the source layout becomes.
        java.util.Set<String> utf8 = new java.util.HashSet<>();
        try (java.io.InputStream in = FacetGllessSurfaceNoopTest.class.getResourceAsStream(
                "/org/soutalab/facet/core/FacetGllessNativeTransformer.class")) {
            assertNotNull(in, "compiled transformer not on the test classpath");
            java.io.DataInputStream data = new java.io.DataInputStream(in);
            data.readInt();
            data.readUnsignedShort();
            data.readUnsignedShort();
            int count = data.readUnsignedShort();
            for (int i = 1; i < count; i++) {
                int tag = data.readUnsignedByte();
                switch (tag) {
                    case 1 -> utf8.add(data.readUTF());
                    case 3, 4 -> data.skipBytes(4);
                    case 5, 6 -> { data.skipBytes(8); i++; }
                    case 7, 8, 16, 19, 20 -> data.skipBytes(2);
                    case 9, 10, 11, 12, 17, 18 -> data.skipBytes(4);
                    case 15 -> data.skipBytes(3);
                    default -> throw new IOException("unknown constant pool tag " + tag);
                }
            }
        }
        assertTrue(utf8.contains("noteSurfaceNoop"),
                "the compiled rewrite emits the surface-noop count");
        assertTrue(utf8.stream().anyMatch(s -> s.contains("FACET_GL_SURFACE_NOOP")),
                "the compiled surface report names the no-op set's calls");
        assertTrue(utf8.stream().anyMatch(s -> s.contains("FACET_UNSUPPORTED_INSTANCED")),
                "the compiled surface report aggregates the instanced drops");
        assertFalse(utf8.contains("glCompileShader") && !utf8.contains("noteSurfaceNoop"),
                "compile routing and noop counting coexist in the compiled transformer");
    }
}

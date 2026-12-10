package org.soutalab.facet.core;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DP-08: the transformer's no-op set and the hint's instanced drops are counted by name, by default.
 * <p>
 * The no-op set answered with a plain return and no counter; the instanced entry points dropped any count
 * other than one in silence. Both losses were invisible in exactly the way this audit keeps finding - a
 * reader could not distinguish "never called" from "called and swallowed". These tests pin the counting
 * doors (the hint's per-id and per-name counters) and, as source contracts, the wiring that feeds them:
 * the rewrite branch that emits the count before its return, and the surface report's two lines.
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
     * The raw sampler/texture-unit setters of the e94 census are routed to their GLSM seats,
     * not dropped into the counted fallback: each seat and capture route already existed, only
     * the transformer's raw route was missing, so a mod binding a sampler, setting sampler
     * parameters, generating mipmaps, binding a texture unit or assigning a uniform-block
     * binding straight through GL33/GL45 kept the last mirrored value. Source contract for
     * the same classpath reason as the compile route above.
     */
    @Test
    void rawSamplerSettersAreRoutedToTheirSeatsNotCountedAsNoops() throws IOException {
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

    /** Raw glDepthRange/glDepthRangef route to their GLSM seat, not the no-op set (e113). */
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

    /** Raw DSA named-framebuffer remainder is routed to its seats, not counted as no-ops (e182). */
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
}

package org.soutalab.facet.glcompat.capture;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The capabilities whitelist contract (caps-advertising disposition, 2026-12-01):
 * {@code installFirstCapabilities} used to claim every {@code GL_*} field the capabilities
 * class declares, so a mod branching on extension presence took paths the converter cannot
 * execute and failed silently. The advertised set is now an explicit whitelist, and this
 * test re-derives it from the converter's own evidence on every run: each whitelisted
 * extension's defining entry points must pass {@link DirectGlCaptureEntry#isImplemented},
 * the named unsupported extensions must stay unadvertised, and no name outside the
 * whitelist plus the terms' version pseudo-extensions may be advertised.
 *
 * <p>Execution tests (issue #451) drive the advertised-set, string and
 * implementation-predicate seats directly. The one structural pin is
 * {@code blanketReflectiveFillIsGone}: the absence of a reflective fill in the
 * install path is a code-shape contract, since installing capabilities needs
 * the live LWJGL surface; the set it would fill is judged by execution above.
 */
class GlCapabilitiesWhitelistContractTest {

    /** Whitelisted extension -> the entry points that define it. */
    private static final Map<String, List<String>> SUPPORTED_DEFINING_CALLS = Map.of(
            "GL_ARB_vertex_buffer_object", List.of(
                    "glBindBuffer", "glBufferData", "glBufferSubData", "glMapBuffer",
                    "glUnmapBuffer", "glGenBuffers", "glDeleteBuffers", "glIsBuffer",
                    "glGetBufferParameteriv", "glGetBufferPointerv"),
            "GL_ARB_vertex_array_object", List.of(
                    "glGenVertexArrays", "glBindVertexArray", "glDeleteVertexArrays",
                    "glIsVertexArray"),
            "GL_ARB_buffer_storage", List.of("glBufferStorage", "glNamedBufferStorage"),
            "GL_ARB_copy_image", List.of("glCopyImageSubData"),
            "GL_ARB_multi_draw_indirect", List.of(
                    "glMultiDrawArraysIndirect", "glMultiDrawElementsIndirect"),
            "GL_ARB_compute_shader", List.of("glDispatchCompute", "glDispatchComputeIndirect"),
            "GL_ARB_clip_control", List.of("glClipControl"),
            // The framebuffer-object pair (2026-12-07, VoxelMap seat): gen/delete/bind/is and
            // the status rows carry substantive semantics, the attach/storage/mipmap rows carry
            // direct routes to the name switch's own GLSMFramebuffer destinations, and the two
            // parameter queries carry SEM_STATUS rows in every spelling. A mod that gates its
            // FBO path on the EXT flag (VoxelMap does, once, at class load) must find it true.
            "GL_ARB_framebuffer_object", List.of(
                    "glGenFramebuffers", "glDeleteFramebuffers", "glBindFramebuffer",
                    "glIsFramebuffer", "glCheckFramebufferStatus",
                    "glFramebufferTexture1D", "glFramebufferTexture2D", "glFramebufferTexture3D",
                    "glFramebufferRenderbuffer", "glGetFramebufferAttachmentParameteriv",
                    "glGenerateMipmap",
                    "glGenRenderbuffers", "glDeleteRenderbuffers", "glBindRenderbuffer",
                    "glIsRenderbuffer", "glRenderbufferStorage", "glGetRenderbufferParameteriv"),
            "GL_EXT_framebuffer_object", List.of(
                    "glGenFramebuffersEXT", "glDeleteFramebuffersEXT", "glBindFramebufferEXT",
                    "glIsFramebufferEXT", "glCheckFramebufferStatusEXT",
                    "glFramebufferTexture1DEXT", "glFramebufferTexture2DEXT",
                    "glFramebufferTexture3DEXT", "glFramebufferRenderbufferEXT",
                    "glGetFramebufferAttachmentParameterivEXT", "glGenerateMipmapEXT",
                    "glGenRenderbuffersEXT", "glDeleteRenderbuffersEXT", "glBindRenderbufferEXT",
                    "glIsRenderbufferEXT", "glRenderbufferStorageEXT",
                    "glGetRenderbufferParameterivEXT"));

    /** Extensions the converter does not support end to end; each must advertise false. */
    private static final List<String> UNSUPPORTED = List.of(
            // The ruling's named set: variable group size has no registered entry point at
            // all; DSA's load-bearing members (texture storage, framebuffer attach) are
            // plain no-ops; the transform-feedback bind/execute family is unregistered;
            // the geometry stage is refused at link.
            "GL_ARB_compute_variable_group_size",
            "GL_ARB_direct_state_access",
            "GL_EXT_direct_state_access",
            "GL_ARB_geometry_shader4",
            "GL_EXT_transform_feedback",
            "GL_ARB_transform_feedback2",
            // Storage images are refused by the shader compiler even though both entry
            // points are implemented - the feature does not execute.
            "GL_ARB_shader_image_load_store",
            // No interop substrate exists on this surface at all.
            "GL_EXT_memory_object",
            // Deliberate under-claims: defining calls carried by the legacy name switch
            // over SEM_NOOP rows fail the implementation predicate by its own design.
            // GL_ARB_draw_indirect is the sharp case: glDrawElementsIndirect carries a
            // direct route, but glDrawArraysIndirect is a counted no-op arrival on this
            // surface, so the extension's defining pair is incomplete.
            "GL_ARB_draw_indirect",
            "GL_ARB_shader_objects",
            "GL_ARB_uniform_buffer_object",
            "GL_ARB_sampler_objects",
            "GL_ARB_sync",
            "GL_ARB_map_buffer_range",
            "GL_ARB_occlusion_query");

    @AfterEach
    void reset() {
        GlContextTerms.resetForTest();
    }

    @Test
    void whitelistedExtensionsAdvertiseTrueAndAreImplemented() {
        Set<String> advertised = DirectGlCaptureEntry.advertisedExtensionNames();
        for (Map.Entry<String, List<String>> entry : SUPPORTED_DEFINING_CALLS.entrySet()) {
            assertTrue(advertised.contains(entry.getKey()),
                    entry.getKey() + " must be advertised");
            for (String call : entry.getValue()) {
                assertTrue(DirectGlCaptureEntry.isImplemented(call),
                        entry.getKey() + " is whitelisted but its defining call " + call
                                + " is not implemented - the whitelist may not over-claim");
            }
        }
    }

    @Test
    void unsupportedExtensionsAdvertiseFalse() {
        Set<String> advertised = DirectGlCaptureEntry.advertisedExtensionNames();
        for (String name : UNSUPPORTED) {
            assertFalse(advertised.contains(name),
                    name + " must not be advertised - the converter cannot execute it");
        }
    }

    @Test
    void nothingOutsideTheWhitelistAndTermsVersionsIsAdvertised() {
        Set<String> advertised = DirectGlCaptureEntry.advertisedExtensionNames();
        Set<String> versions = new java.util.HashSet<>(
                GlContextTerms.current().versionPseudoExtensions());
        assertTrue(advertised.containsAll(versions),
                "the terms' version pseudo-extensions stay advertised");
        for (String name : advertised) {
            assertTrue(SUPPORTED_DEFINING_CALLS.containsKey(name) || versions.contains(name),
                    "advertised name outside the whitelist: " + name);
        }
    }

    @Test
    void advertisedListIsTheWhitelistSortedAndJoined() {
        List<String> names = DirectGlCaptureEntry.advertisedExtensions();
        List<String> expected = new java.util.ArrayList<>(SUPPORTED_DEFINING_CALLS.keySet());
        java.util.Collections.sort(expected);
        assertEquals(expected, names,
                "the GL_EXTENSIONS list is exactly the whitelist, in stable sorted order");
        assertEquals(String.join(" ", expected), DirectGlCaptureEntry.advertisedExtensionsString(),
                "the GL_EXTENSIONS string is that list space-joined, nothing more");
        for (String unsupported : UNSUPPORTED) {
            assertFalse(names.contains(unsupported),
                    unsupported + " must not appear in the extensions list either");
        }
    }

    @Test
    void advertisedSetsAreCopiesTheCallerCannotPoison() {
        Set<String> first = DirectGlCaptureEntry.advertisedExtensionNames();
        first.clear();
        first.add("GL_ARB_direct_state_access");
        Set<String> second = DirectGlCaptureEntry.advertisedExtensionNames();
        assertTrue(second.containsAll(SUPPORTED_DEFINING_CALLS.keySet()),
                "mutating a returned set does not shrink the whitelist");
        assertFalse(second.contains("GL_ARB_direct_state_access"),
                "mutating a returned set does not grow the whitelist");
        List<String> names = DirectGlCaptureEntry.advertisedExtensions();
        names.clear();
        assertEquals(SUPPORTED_DEFINING_CALLS.size(),
                DirectGlCaptureEntry.advertisedExtensions().size(),
                "mutating a returned list does not shrink the whitelist");
    }

    @Test
    void implementationPredicateRefusesUnknownAndNoopNames() {
        assertFalse(DirectGlCaptureEntry.isImplemented("glDefinitelyNotARealEntryPoint"),
                "an unknown symbol is not implemented");
        assertFalse(DirectGlCaptureEntry.isImplemented(""),
                "the empty name is not implemented");
        // The draw-indirect pair is the documented sharp case: one half routes,
        // the other is a counted no-op, so the predicate must split them.
        assertTrue(DirectGlCaptureEntry.isImplemented("glDrawElementsIndirect"),
                "the routed half of the indirect pair is implemented");
        assertFalse(DirectGlCaptureEntry.isImplemented("glDrawArraysIndirect"),
                "the no-op half of the indirect pair is not implemented");
    }

    @Test
    void blanketReflectiveFillIsGone() throws IOException {
        String source = Files.readString(locate(
                "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java"));
        assertFalse(source.contains("startsWith(\"GL_\")"),
                "the reflective all-true fill over the capabilities fields must not return");
        assertTrue(source.contains("SUPPORTED_EXTENSIONS"),
                "the advertised set must come from the explicit whitelist");
    }

    private static Path locate(String repoRelative) {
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
}

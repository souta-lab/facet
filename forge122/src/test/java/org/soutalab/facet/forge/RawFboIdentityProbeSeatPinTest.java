package org.soutalab.facet.forge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.jupiter.api.Test;

/**
 * The raw-FBO identity probe's reflective seats, pinned at the source seam the offline suite can
 * check.
 * <p>
 * {@code RawFboIdentityProbe} reaches the live backend reflectively: a class-name gate, then
 * fields and methods resolved by name. The E7 dismantling of the {@code VulkanTerrainGpuBackend}
 * monolith moved most of those seats without moving the probe, so its gate never matched the
 * installed {@code VulkanBackendAdapter} and the probe reported FAILED unconditionally - a dead
 * verification that still printed into leg output. The re-seat points the gate at the adapter and
 * resolves the moved seats (target registry, reported framebuffer identity, off-target target,
 * raw-framebuffer adoption/publication) through the adapter's {@code funnel} field onto
 * {@code Lane2ImmediateRecorder}, where they now live; the publication map is read off the
 * {@code PresentSwapchain} instance that owns it. These pins tie both halves - the probe's
 * reflective names and the production declarations they name - so the next dismantling move
 * fails here instead of silently killing the probe again. The reflective
 * names are also resolved against the real classes below, so a rename fails
 * at execution, not only at the source pin (the probe source itself stays a
 * structural pin: its shape is the contract, per AGENTS.md). The probe's behaviour in a running
 * game is covered by the fixture legs that opt into it ({@code rawFboIdentityProbe}).
 */
class RawFboIdentityProbeSeatPinTest {

    private static final String PROBE =
            "validation/client/src/main/java/org/soutalab/facet/validation/RawFboIdentityProbe.java";
    private static final String BACKEND_ADAPTER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java";
    private static final String RECORDER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";
    private static final String TARGET_REGISTRY =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/RenderTargetRegistry.java";
    private static final String PRESENT_SWAPCHAIN =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java";

    @Test
    void theProbeGateNamesTheInstalledBackendClass() throws Exception {
        String probe = Files.readString(findRepoFile(PROBE, "../" + PROBE));
        assertTrue(probe.contains("endsWith(\"VulkanBackendAdapter\")"),
                "the probe gate compares the live backend's class name against the installed adapter");
        assertFalse(probe.contains("VulkanTerrainGpuBackend"),
                "the deleted monolith's class name no longer appears in the probe at all");
        assertFalse(probe.contains("import org.soutalab.facet.vulkan.VulkanBackendAdapter;"),
                "the gate stays a string comparison; the adapter type is not compile-linked into the probe");
    }

    @Test
    void theProbeResolvesTheMovedSeatsThroughTheFunnel() throws Exception {
        String probe = Files.readString(findRepoFile(PROBE, "../" + PROBE));
        assertTrue(probe.contains("backendClass.getDeclaredField(\"funnel\")"),
                "the probe reaches the recorder through the adapter's funnel field");
        assertTrue(probe.contains("recorderClass.getDeclaredField(\"targetRegistry\")"),
                "the target registry resolves on the recorder, not the backend");
        assertTrue(probe.contains("recorderClass.getDeclaredField(\"currentFramebufferIdentity\")"),
                "the reported framebuffer identity resolves on the recorder, not the backend");
        assertTrue(probe.contains("recorderClass.getDeclaredMethod(\"offTargetTarget\")"),
                "the off-target target resolves on the recorder, not the backend");
        assertTrue(probe.contains(
                "recorderClass.getDeclaredMethod(\"facet$adoptRawFramebufferColorTexture\", int.class)"),
                "raw-framebuffer adoption resolves on the recorder, not the backend");
        assertTrue(probe.contains(
                "recorderClass.getDeclaredMethod(\"facet$publishFramebufferColorTexture\", int.class)"),
                "raw-framebuffer publication resolves on the recorder, not the backend");
        assertFalse(probe.contains("backendClass.getDeclaredField(\"targetRegistry\")"),
                "the registry is no longer looked up on the backend class");
        assertFalse(probe.contains("backendClass.getDeclaredField(\"currentFramebufferIdentity\")"),
                "the reported identity is no longer looked up on the backend class");
    }

    @Test
    void theProbeReadsThePublicationMapOffTheSwapchain() throws Exception {
        String probe = Files.readString(findRepoFile(PROBE, "../" + PROBE));
        assertTrue(probe.contains("images.get(presentSwapchain)"),
                "the published-frame-images map is read off the PresentSwapchain instance that owns it");
        assertFalse(probe.contains("images.get(backend)"),
                "the map field is never read off the backend object (its declaring class is the swapchain)");
    }

    @Test
    void theProductionSeatsTheProbeNamesExist() throws Exception {
        String adapter = Files.readString(findRepoFile(BACKEND_ADAPTER, "../" + BACKEND_ADAPTER));
        assertTrue(adapter.contains("final Lane2ImmediateRecorder funnel;"),
                "the adapter holds the recorder in the funnel field the probe resolves");
        assertTrue(adapter.contains("final PresentSwapchain presentSwapchain;"),
                "the adapter holds the present swapchain the probe resolves directly");
        assertTrue(adapter.contains("final TextureCopyService textureCopyService;"),
                "the adapter holds the texture copy service the probe resolves directly");
        assertTrue(adapter.contains("public void bindFramebuffer(long targetIdentity, boolean isMain)"),
                "the adapter exposes the bindFramebuffer restore call the probe's cleanup uses");
        assertTrue(adapter.contains("public void facet$forgetDeletedFramebuffer(long identity)"),
                "the adapter exposes the framebuffer retirement call the probe uses");

        String recorder = Files.readString(findRepoFile(RECORDER, "../" + RECORDER));
        assertTrue(recorder.contains("final RenderTargetRegistry targetRegistry"),
                "the recorder owns the target registry the probe resolves through the funnel");
        assertTrue(recorder.contains("long currentFramebufferIdentity;"),
                "the recorder owns the reported framebuffer identity the probe reads and restores");
        assertTrue(recorder.contains("GllessFrameTarget offTargetTarget()"),
                "the recorder owns the off-target target the probe resolves through the funnel");
        assertTrue(recorder.contains("boolean facet$adoptRawFramebufferColorTexture(int glTextureName)"),
                "the recorder owns raw-framebuffer adoption");
        assertTrue(recorder.contains("boolean facet$publishFramebufferColorTexture(int glTextureName)"),
                "the recorder owns raw-framebuffer publication");

        String registry = Files.readString(findRepoFile(TARGET_REGISTRY, "../" + TARGET_REGISTRY));
        assertTrue(registry.contains("public static long rawFramebufferIdentity(int framebuffer)"),
                "the registry keeps the static raw identity derivation the probe calls");

        String swapchain = Files.readString(findRepoFile(PRESENT_SWAPCHAIN, "../" + PRESENT_SWAPCHAIN));
        assertTrue(swapchain.contains("publishedFrameImages"),
                "the present swapchain owns the published-frame-images map the probe inspects");
    }


    @Test
    void theReflectiveSeatsResolveOnTheRealClasses() throws Exception {
        // Resolve the probe's reflective names against the compiled classes
        // themselves, read as class files: loading the adapter would drag in
        // the Vulkan natives the offline suite does not have, but the names
        // the probe resolves are right there in the bytecode.
        java.util.Set<String> adapterFields =
                classFileFieldNames("org/soutalab/facet/vulkan/VulkanBackendAdapter.class");
        assertTrue(adapterFields.containsAll(java.util.Set.of(
                "funnel", "presentSwapchain", "textureCopyService")),
                "the adapter fields the probe resolves exist: " + adapterFields);
        java.util.Set<String> adapterMethods =
                classFileMethodNames("org/soutalab/facet/vulkan/VulkanBackendAdapter.class");
        assertTrue(adapterMethods.containsAll(java.util.Set.of(
                "bindFramebuffer", "facet$forgetDeletedFramebuffer")),
                "the adapter calls the probe's cleanup uses exist");
        java.util.Set<String> recorderFields =
                classFileFieldNames("org/soutalab/facet/vulkan/Lane2ImmediateRecorder.class");
        assertTrue(recorderFields.containsAll(java.util.Set.of(
                "targetRegistry", "currentFramebufferIdentity")),
                "the recorder fields the probe resolves through the funnel exist");
        java.util.Set<String> recorderMethods =
                classFileMethodNames("org/soutalab/facet/vulkan/Lane2ImmediateRecorder.class");
        assertTrue(recorderMethods.containsAll(java.util.Set.of(
                "offTargetTarget", "facet$adoptRawFramebufferColorTexture",
                "facet$publishFramebufferColorTexture")),
                "the recorder methods the probe resolves through the funnel exist");
        assertTrue(classFileFieldNames("org/soutalab/facet/vulkan/PresentSwapchain.class")
                        .contains("publishedFrameImages"),
                "the publication map lives on the swapchain the probe reads it off");
    }

    private static java.lang.classfile.ClassModel classModel(String resource) throws Exception {
        try (java.io.InputStream in =
                RawFboIdentityProbeSeatPinTest.class.getClassLoader()
                        .getResourceAsStream(resource)) {
            assertTrue(in != null, "compiled class on the test classpath: " + resource);
            return java.lang.classfile.ClassFile.of().parse(in.readAllBytes());
        }
    }

    private static java.util.Set<String> classFileFieldNames(String resource) throws Exception {
        java.util.Set<String> names = new java.util.HashSet<>();
        for (java.lang.classfile.FieldModel field : classModel(resource).fields()) {
            names.add(field.fieldName().stringValue());
        }
        return names;
    }

    private static java.util.Set<String> classFileMethodNames(String resource) throws Exception {
        java.util.Set<String> names = new java.util.HashSet<>();
        for (java.lang.classfile.MethodModel method : classModel(resource).methods()) {
            names.add(method.methodName().stringValue());
        }
        return names;
    }

    @Test
    void rawFramebufferIdentitiesAreDistinctAndZeroIsTheDefault() {
        assertEquals(0L, org.soutalab.facet.vulkan.RenderTargetRegistry
                .rawFramebufferIdentity(0), "framebuffer 0 is the default target, identity 0");
        java.util.Set<Long> identities = new java.util.HashSet<>();
        for (int framebuffer : new int[] {1, 2, 3, 17, 1024, Integer.MAX_VALUE, -1}) {
            long identity = org.soutalab.facet.vulkan.RenderTargetRegistry
                    .rawFramebufferIdentity(framebuffer);
            assertNotEquals(0L, identity, "a real framebuffer never aliases the default");
            assertTrue(identities.add(identity),
                    "distinct framebuffers keep distinct identities: " + framebuffer);
        }
        assertEquals(org.soutalab.facet.vulkan.RenderTargetRegistry.rawFramebufferIdentity(7),
                org.soutalab.facet.vulkan.RenderTargetRegistry.rawFramebufferIdentity(7),
                "the derivation the probe calls is deterministic");
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
    private static Path findRepoFile(String repoRelative, String moduleRelative) {
        for (String candidate : new String[] {repoRelative, moduleRelative, "../" + repoRelative}) {
            Path path = Paths.get(candidate);
            if (Files.exists(path)) {
                return path;
            }
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }
}

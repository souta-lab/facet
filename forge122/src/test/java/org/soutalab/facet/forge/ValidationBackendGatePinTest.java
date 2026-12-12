package org.soutalab.facet.forge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.jupiter.api.Test;

/**
 * The validation fixture's live-backend gate, pinned at the source seam the offline suite can check.
 * <p>
 * {@code ValidationClient.facet$vulkanBackend()} finds the live Vulkan backend by comparing the
 * installed instance's class name against a string. The string form is deliberate: the fixture is the
 * {@code @Mod} class, and naming the backend type in a signature made it unloadable in the
 * no-Facet-jar reference configuration (the {@code NoClassDefFoundError} its javadoc records), so
 * the gate must not be "fixed" back into a compile-time reference. The cost of the shape is that a
 * rename on the production side silently stale-dates the literal - which is what happened when the
 * monolith {@code VulkanTerrainGpuBackend} was dismantled: the gate compared against the deleted
 * class, never matched, and every fixture leg since has reported an artificial FAILED status, a
 * FAILED_PRESENTED_IMAGE verdict and dead presented readings while the actual rendering was fine.
 * These pins tie the literal to the class the production side really installs, so the next rename
 * fails here instead of in a leg report. The literal is also tied to the
 * compiled adapter class and the holder the fixture reads is executed
 * directly below (the fixture source itself stays a structural pin: its
 * shape is the contract, per AGENTS.md). The gate's behaviour in a running game is covered by the
 * fixture legs (the bootstrap agreement line in the leg report is the live check).
 */
class ValidationBackendGatePinTest {

    private static final String VALIDATION_CLIENT =
            "validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java";
    private static final String BACKEND_ADAPTER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java";
    private static final String FRAME_COORDINATOR =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java";

    @Test
    void theGateNamesTheInstalledBackendClass() throws Exception {
        String fixture = Files.readString(findRepoFile(VALIDATION_CLIENT, "../" + VALIDATION_CLIENT));
        assertTrue(fixture.contains(
                "\"org.soutalab.facet.vulkan.VulkanBackendAdapter\".equals(current.getClass().getName())"),
                "the gate compares the live backend's class name against the installed adapter class");
        assertEquals(1, countOccurrences(fixture, "org.soutalab.facet.vulkan.VulkanBackendAdapter"),
                "the adapter's class name appears exactly once in the fixture: the gate literal");
    }

    @Test
    void theGateKeepsTheStringShapeAndDropsTheDeletedMonolith() throws Exception {
        String fixture = Files.readString(findRepoFile(VALIDATION_CLIENT, "../" + VALIDATION_CLIENT));
        assertFalse(fixture.contains("\"org.soutalab.facet.vulkan.VulkanTerrainGpuBackend\""),
                "the deleted monolith's class name is no longer a compared literal "
                        + "(its javadoc mentions are history, not the gate)");
        assertFalse(fixture.contains("import org.soutalab.facet.vulkan.VulkanBackendAdapter;"),
                "the gate stays a string comparison; the adapter type is not compile-linked into the fixture");
    }

    @Test
    void theInstalledBackendIsTheNamedClass() throws Exception {
        String adapter = Files.readString(findRepoFile(BACKEND_ADAPTER, "../" + BACKEND_ADAPTER));
        assertTrue(adapter.contains("package org.soutalab.facet.vulkan;"),
                "the adapter lives in the package the gate literal names");
        assertTrue(adapter.contains("public final class VulkanBackendAdapter"),
                "the class the gate literal names is the production backend adapter");
        String coordinator = Files.readString(findRepoFile(FRAME_COORDINATOR, "../" + FRAME_COORDINATOR));
        assertTrue(coordinator.contains("VulkanBackendAdapter owner;"),
                "the coordinator's installed owner is the adapter");
        assertTrue(coordinator.contains("FacetBackends.install(this.owner)"),
                "the adapter is what FacetBackends.current() hands the fixture at runtime");
    }


    @Test
    void theGateLiteralIsTheCompiledAdaptersOwnName() throws Exception {
        // Read the adapter as a class file: loading it offline would drag in
        // the Vulkan natives, but its own name is in the bytecode.
        try (java.io.InputStream in = getClass().getClassLoader().getResourceAsStream(
                "org/soutalab/facet/vulkan/VulkanBackendAdapter.class")) {
            assertTrue(in != null, "compiled adapter on the test classpath");
            java.lang.classfile.ClassModel model =
                    java.lang.classfile.ClassFile.of().parse(in.readAllBytes());
            assertEquals("org.soutalab.facet.vulkan.VulkanBackendAdapter",
                    model.thisClass().asInternalName().replace('/', '.'),
                    "the gate literal names the class the production side installs");
            assertTrue(model.interfaces().stream().anyMatch(iface -> iface.asInternalName()
                            .equals("org/soutalab/facet/vulkan/VulkanRenderer")),
                    "the named class is the Vulkan renderer the holder installs");
        }
    }

    @Test
    void theHolderTheFixtureReadsInstallsAndClears() {
        // A recording stand-in for the backend role: install must hand it
        // what FacetBackends.current() returns, and clearing must empty the
        // holder so the fixture's gate sees no backend at all.
        java.util.List<String> announced = new java.util.ArrayList<>();
        org.soutalab.facet.vulkan.FacetBackend standIn =
                (org.soutalab.facet.vulkan.FacetBackend) java.lang.reflect.Proxy
                        .newProxyInstance(getClass().getClassLoader(),
                                new Class<?>[] {org.soutalab.facet.vulkan.FacetBackend.class},
                                (proxy, method, args) -> {
                                    if (method.getName().equals("announceTextureUpload")) {
                                        announced.add(String.valueOf(args[0]));
                                    }
                                    Class<?> type = method.getReturnType();
                                    if (type == boolean.class) {
                                        return false;
                                    }
                                    if (type.isPrimitive()) {
                                        return 0;
                                    }
                                    return null;
                                });
        org.soutalab.facet.vulkan.FacetBackend previous =
                org.soutalab.facet.vulkan.FacetBackends.current();
        try {
            org.soutalab.facet.vulkan.FacetBackends.notePendingTextureUpload(
                    4242, new java.awt.image.BufferedImage(1, 1,
                            java.awt.image.BufferedImage.TYPE_INT_ARGB));
            org.soutalab.facet.vulkan.FacetBackends.install(standIn);
            assertSame(standIn, org.soutalab.facet.vulkan.FacetBackends.current(),
                    "the installed backend is what the fixture's gate reads");
            assertTrue(announced.contains("4242"),
                    "early announcements replay into the backend at install");
            assertTrue(!"org.soutalab.facet.vulkan.VulkanBackendAdapter"
                            .equals(standIn.getClass().getName()),
                    "the gate's string comparison rejects a non-adapter backend");
            org.soutalab.facet.vulkan.FacetBackends.install(null);
            assertNull(org.soutalab.facet.vulkan.FacetBackends.current(),
                    "clearing empties the holder: no backend, no gate match");
        } finally {
            org.soutalab.facet.vulkan.FacetBackends.install(previous);
        }
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + needle.length())) {
            count++;
        }
        return count;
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

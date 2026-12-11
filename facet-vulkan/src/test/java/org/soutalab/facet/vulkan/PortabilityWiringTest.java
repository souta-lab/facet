package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Source contracts for the MO-1 macOS startup path (ruling: option B - startup passes, drawing stays
 * unverified). The rules themselves are pinned as pure functions in
 * {@link PresentationInstanceExtensionsTest}; these pins hold the wiring that feeds them: the instance
 * selection is consulted with the platform answer and its create flags are derived from the enabled
 * list, the device creation gates the portability subset on the advertised set, the swapchain's macOS
 * branch names the metal-surface requirement instead of an opaque SDL error, and the device bootstrap
 * reports its FD-stated interop contract as not applicable on macOS. The mechanisms live inside
 * device-bound methods, so - like {@link AtlasWriteJournalWiringTest} - these pins are by source shape.
 * <p>
 * Execution half (issue #451): the pure selection rules the wiring feeds are driven directly -
 * platform detection, extension selection per platform, the create-flag pairing, and the
 * portability-subset gate. The remaining pins hold the device-bound call sites to those rules,
 * a code-shape contract per AGENTS.md.
 */
class PortabilityWiringTest {

    private static final String CONTEXT =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java";
    private static final String SWAPCHAIN =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java";
    private static final String BOOTSTRAP =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBootstrap.java";

    private static String read(String repoRelative) throws IOException {
        // Windows checkouts hand the file back with CRLF endings; the pins are written against LF.
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }

    @Test
    void instanceCreationConsultsThePlatformAndDerivesItsFlagsFromTheEnabledList() throws IOException {
        String source = read(CONTEXT);
        assertTrue(source.contains("boolean android = androidRuntime();"),
                "createInstance must take the Android answer once, for the selection and the"
                        + " FACET_INSTANCE_EXTENSIONS line alike");
        assertTrue(source.contains("presentationInstanceExtensions(available,\n"
                + "                    isMacintosh(System.getProperty(\"os.name\", \"\")), android)"),
                "createInstance must pass the platform answer into the extension selection");
        assertTrue(source.contains("createInfo.flags(instanceCreateFlags(enabledInstanceExtensions))"),
                "createInstance must derive its flags from the enabled extension list");
    }

    @Test
    void platformDetectionReadsTheOsNameVocabulary() {
        assertTrue(VulkanContext.isMacintosh("Mac OS X"));
        assertTrue(VulkanContext.isMacintosh("macOS"));
        assertFalse(VulkanContext.isMacintosh("Windows 11"));
        assertFalse(VulkanContext.isMacintosh("Linux"));
        assertFalse(VulkanContext.isMacintosh(null));
        assertFalse(VulkanContext.isMacintosh(""));
    }

    @Test
    void extensionSelectionAddsPlatformExtensionsOnlyOnTheirPlatformAndOnlyWhenAdvertised() {
        Set<String> all = Set.of("VK_KHR_surface", "VK_KHR_win32_surface",
                org.lwjgl.vulkan.EXTMetalSurface.VK_EXT_METAL_SURFACE_EXTENSION_NAME,
                org.lwjgl.vulkan.KHRPortabilityEnumeration
                        .VK_KHR_PORTABILITY_ENUMERATION_EXTENSION_NAME,
                org.lwjgl.vulkan.KHRAndroidSurface.VK_KHR_ANDROID_SURFACE_EXTENSION_NAME);
        assertEquals(List.of("VK_KHR_surface", "VK_KHR_win32_surface"),
                VulkanContext.presentationInstanceExtensions(all, false, false),
                "desktop selection never requests the macOS or Android names, even if advertised");
        assertEquals(List.of("VK_KHR_surface", "VK_KHR_win32_surface",
                        org.lwjgl.vulkan.EXTMetalSurface.VK_EXT_METAL_SURFACE_EXTENSION_NAME,
                        org.lwjgl.vulkan.KHRPortabilityEnumeration
                                .VK_KHR_PORTABILITY_ENUMERATION_EXTENSION_NAME),
                VulkanContext.presentationInstanceExtensions(all, true, false),
                "macOS adds the metal surface and portability enumeration extensions");
        assertEquals(List.of("VK_KHR_surface", "VK_KHR_win32_surface",
                        org.lwjgl.vulkan.KHRAndroidSurface.VK_KHR_ANDROID_SURFACE_EXTENSION_NAME),
                VulkanContext.presentationInstanceExtensions(all, false, true),
                "Android adds only the Android surface extension");
        assertEquals(List.of(),
                VulkanContext.presentationInstanceExtensions(Set.of(), true, true),
                "nothing is requested that the loader does not advertise");
        assertEquals(List.of("VK_KHR_surface"),
                VulkanContext.presentationInstanceExtensions(Set.of("VK_KHR_surface"), true, false),
                "macOS additions are still gated on advertisement");
    }

    @Test
    void createFlagsPairWithThePortabilityEnumerationExtension() {
        assertEquals(0, VulkanContext.instanceCreateFlags(List.of("VK_KHR_surface")));
        assertEquals(0, VulkanContext.instanceCreateFlags(List.of()));
        assertEquals(org.lwjgl.vulkan.KHRPortabilityEnumeration
                        .VK_INSTANCE_CREATE_ENUMERATE_PORTABILITY_BIT_KHR,
                VulkanContext.instanceCreateFlags(List.of("VK_KHR_surface",
                        org.lwjgl.vulkan.KHRPortabilityEnumeration
                                .VK_KHR_PORTABILITY_ENUMERATION_EXTENSION_NAME)),
                "the enumerate-portability flag is set exactly when its extension is enabled");
    }

    @Test
    void portabilitySubsetIsRequiredExactlyWhenAdvertised() {
        assertTrue(VulkanContext.portabilitySubsetRequired(Set.of(
                org.lwjgl.vulkan.KHRPortabilitySubset.VK_KHR_PORTABILITY_SUBSET_EXTENSION_NAME)));
        assertFalse(VulkanContext.portabilitySubsetRequired(Set.of("VK_KHR_swapchain")));
        assertFalse(VulkanContext.portabilitySubsetRequired(Set.of()));
    }

    @Test
    void deviceCreationGatesThePortabilitySubsetOnTheAdvertisedSet() throws IOException {
        String source = read(CONTEXT);
        assertTrue(source.contains("if (portabilitySubsetRequired(advertised)) {"),
                "createLogicalDevice must gate VK_KHR_portability_subset on the advertised set");
    }

    @Test
    void swapchainMacBranchNamesTheMetalSurfaceRequirement() throws IOException {
        String source = read(SWAPCHAIN);
        assertTrue(source.contains("compositor.equalsIgnoreCase(\"COCOA\")"),
                "the SDL surface path must carry an explicit macOS branch");
        assertTrue(source.contains("macOS presentation requires enabled VK_KHR_surface and "
                + "\"\n                                + \"VK_EXT_metal_surface instance extensions\""),
                "the macOS branch must name the missing instance extensions as its failure reason");
    }

    @Test
    void bootstrapReportsTheInteropContractAsNotApplicableOnMac() throws IOException {
        String source = read(BOOTSTRAP);
        assertTrue(source.contains("VulkanContext.isMacintosh(System.getProperty(\"os.name\", \"\"))"),
                "the bootstrap must consult the platform before inspecting devices");
        assertTrue(source.contains("report.interopContractApplicable = false;"),
                "the bootstrap must mark the interop contract not applicable on macOS");
        assertTrue(source.contains("report.status = \"NOT_APPLICABLE\";"),
                "finish must map a not-applicable contract to the NOT_APPLICABLE status");
    }
}

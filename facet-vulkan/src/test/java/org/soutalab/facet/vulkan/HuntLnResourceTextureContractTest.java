package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The L-N bundle's resource-texture bridge contract (hunt H3-05 evidence 4)
 * and the source-level wiring pins for the executor seats that need a GPU
 * device to exercise directly (the house pattern for such seats: see
 * PackTextureResolutionContractTest).
 * <p>
 * Conversion (#451): the bridge itself is executed directly (absent provider, last
 * installation wins, runtime and linkage failures counted and answered as absence);
 * the parse-time/executor wiring seats that need a live game or GPU device remain
 * documented structural pins below.
 */
class HuntLnResourceTextureContractTest {

    @Test
    void bridgeAnswersAndFailsSoftly() {
        // No provider installed yet in this JVM: the load answers null, which
        // keeps the parse-time ResourceData and its fallback behaviour.
        assertNull(ResourceTextureSource.load("somepack", "textures/foo.png"));

        ResourceTextureSource.install((namespace, location) -> {
            assertEquals("somepack", namespace);
            assertEquals("textures/foo.png", location);
            return new ResourceTextureSource.ResourceTexture(
                    new byte[]{1, 2, 3}, true, false);
        });
        ResourceTextureSource.ResourceTexture resolved =
                ResourceTextureSource.load("somepack", "textures/foo.png");
        assertNotNull(resolved);
        assertArrayEquals(new byte[]{1, 2, 3}, resolved.pngBytes());
        assertTrue(resolved.blur());
        assertFalse(resolved.clamp());

        long failuresBefore = ResourceTextureSource.providerFailures();
        ResourceTextureSource.install((namespace, location) -> {
            throw new IllegalStateException("boom");
        });
        assertNull(ResourceTextureSource.load("somepack", "textures/foo.png"),
                "a failing provider must answer like an absent one, not throw");
        assertEquals(failuresBefore + 1, ResourceTextureSource.providerFailures());
        assertNotNull(ResourceTextureSource.firstProviderFailure());
    }

    @Test
    void bridgeAbsenceReplacementAndLinkageFailureAreExecuted() {
        ResourceTextureSource.resetProviderFailuresForTest();
        try {
            ResourceTextureSource.install(null);
            assertNull(ResourceTextureSource.load("somepack", "textures/foo.png"),
                    "no provider answers null");
            assertEquals(0L, ResourceTextureSource.providerFailures(),
                    "absence is not a provider failure");
            assertNull(ResourceTextureSource.firstProviderFailure());

            ResourceTextureSource.install((namespace, location) ->
                    new ResourceTextureSource.ResourceTexture(new byte[]{9}, false, true));
            ResourceTextureSource.install((namespace, location) ->
                    new ResourceTextureSource.ResourceTexture(new byte[]{7, 7}, true, true));
            ResourceTextureSource.ResourceTexture resolved =
                    ResourceTextureSource.load("anypack", "textures/bar.png");
            assertNotNull(resolved);
            assertArrayEquals(new byte[]{7, 7}, resolved.pngBytes(),
                    "the last installation wins");
            assertTrue(resolved.blur() && resolved.clamp());

            ResourceTextureSource.install((namespace, location) -> {
                throw new NoClassDefFoundError("missing provider class");
            });
            assertNull(ResourceTextureSource.load("somepack", "textures/foo.png"),
                    "a linkage failure answers like absence, not a throw");
            assertEquals(1L, ResourceTextureSource.providerFailures());
            assertTrue(ResourceTextureSource.firstProviderFailure().contains("missing provider class"));

            ResourceTextureSource.install((namespace, location) -> {
                throw new IllegalStateException("second boom");
            });
            assertNull(ResourceTextureSource.load("somepack", "textures/foo.png"));
            assertEquals(2L, ResourceTextureSource.providerFailures(),
                    "every provider failure is counted");
            assertTrue(ResourceTextureSource.firstProviderFailure().contains("missing provider class"),
                    "the first failure description is kept");
        } finally {
            ResourceTextureSource.install(null);
            ResourceTextureSource.resetProviderFailuresForTest();
        }
    }

    /** The repo-root-relative read the other source-pinning contract tests use. */
    private static String readRepoFile(String relative) throws IOException {
        Path path = Path.of(relative);
        for (int i = 0; i < 6 && !Files.exists(path); i++) {
            path = Path.of("..").resolve(path);
        }
        if (!Files.exists(path)) {
            throw new IOException("repo file not found from the working directory: " + relative);
        }
        return Files.readString(path);
    }

    @Test
    void resourceDataIsResolvedAtParseTimeThroughTheBridge() throws IOException {
        String shaderPack = readRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/shader/shaderpack/ShaderPack.java");
        assertTrue(shaderPack.contains("ResourceTextureSource.load"),
                "ShaderPack.readTexture must resolve resource locations through the bridge");
        String installer = readRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetResourceTextureInstaller.java");
        assertTrue(installer.contains("getResourceManager"),
                "the game-side provider must read through the live resource manager");
    }

    @Test
    void executorConsultsCustomTexturesBeforeAttachments() throws IOException {
        String executor = readRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        int imageWriteStart = executor.indexOf("private PackDescriptorManager.Write imageWrite(");
        assertTrue(imageWriteStart >= 0);
        String imageWrite = executor.substring(imageWriteStart);
        assertTrue(imageWrite.contains("textures.isLightmapMarker(name)"),
                "lightmap marker names must be answered with the environment lightmap");
        // In the sampled branch, the custom texture consultation must come
        // before the attachment consultation (O-7).
        int sampledAt = imageWrite.indexOf("DescriptorBindingPlan.Kind.SAMPLED_IMAGE");
        assertTrue(sampledAt >= 0);
        String sampledBranch = imageWrite.substring(sampledAt);
        int customAt = sampledBranch.indexOf("textures.customForStage(textureStage, name)");
        int attachmentsAt = sampledBranch.indexOf("attachments.has(name)");
        assertTrue(customAt >= 0, "imageWrite must resolve custom textures stage-aware");
        assertTrue(attachmentsAt >= 0);
        assertTrue(customAt < attachmentsAt,
                "a declared custom texture must win over the render target of the same name (O-7)");
        // The storage branch is resolved before any custom texture
        // consultation: a store must never land in a read-only upload.
        int storageAt = imageWrite.indexOf("DescriptorBindingPlan.Kind.STORAGE_IMAGE");
        assertTrue(storageAt >= 0 && storageAt < sampledAt,
                "the storage branch must be resolved before the sampled branch");
    }

    @Test
    void packTexturesCarriesStageTablesMarkersAndDeclaredNoise() throws IOException {
        String textures = readRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackTextures.java");
        assertTrue(textures.contains("stageCustomTextures"),
                "custom textures must be held per stage, not flattened into one map");
        assertTrue(textures.contains("lightmapMarkerNames"),
                "lightmap marker declarations must be recorded by name");
        assertTrue(textures.contains("new TextureFilteringData(true, false)"),
                "the generated noise texture must use LINEAR filtering (Iris)");
    }
}

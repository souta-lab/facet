package org.soutalab.facet.glcompat.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.SamplerParams;

/**
 * The sampled-image sampler's LOD-range/bias/anisotropy contract (bug round seat 13):
 * a guest's recorded {@code GL_TEXTURE_MIN_LOD} / {@code GL_TEXTURE_MAX_LOD} /
 * {@code GL_TEXTURE_LOD_BIAS} / {@code GL_TEXTURE_MAX_ANISOTROPY_EXT} on a sink-held
 * sampled image (1D/3D/BC) must reach the sink in {@link SamplerParams} - exact
 * fractional values, both int and float spellings, last write winning across
 * spellings, set before or after the image is created - and the production sink must
 * resolve them into its {@code VkSampler} the mirror route's way
 * ({@code SamplerLodRange} / {@code SamplerAnisotropy}) instead of the hardcoded
 * minLod 0 / no bias / no anisotropy it used before. GL sampler objects are a
 * separate, design-gated seat and are not covered here.
 */
final class DirectGlSamplerLodAnisoContractTest {

    private static final int GL_TEXTURE_3D = 0x806F;
    private static final int GL_RGBA8 = 0x8058;
    private static final int GL_RGBA = 0x1908;
    private static final int GL_UNSIGNED_BYTE = 0x1401;
    private static final int GL_TEXTURE_MIN_LOD = 0x813A;
    private static final int GL_TEXTURE_MAX_LOD = 0x813B;
    private static final int GL_TEXTURE_LOD_BIAS = 0x8501;
    private static final int GL_TEXTURE_MAX_ANISOTROPY_EXT = 0x84FE;

    private static DirectGlExecutor executorWithSampledImage(DirectGlTexTestSink sink) {
        DirectGlExecutor executor = new DirectGlExecutor();
        executor.setSink(sink);
        int texture = executor.genTextures();
        executor.bindTexture(GL_TEXTURE_3D, texture);
        executor.texImage3D(GL_TEXTURE_3D, 0, GL_RGBA8, 2, 2, 2, 0, GL_RGBA, GL_UNSIGNED_BYTE,
                ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()));
        return executor;
    }

    private static SamplerParams pushed(DirectGlTexTestSink sink) {
        long sampledId = sink.specsById.keySet().iterator().next();
        return sink.samplerParamsById.get(sampledId);
    }

    @Test
    void defaultsAreGlsInitialLodRangeBiasAndAnisotropy() {
        DirectGlTexTestSink sink = new DirectGlTexTestSink();
        executorWithSampledImage(sink);
        SamplerParams params = pushed(sink);
        assertEquals(SamplerParams.DEFAULT, params);
        assertEquals(-1000.0f, params.minLod());
        assertEquals(1000.0f, params.maxLod());
        assertEquals(0.0f, params.lodBias());
        assertEquals(1.0f, params.maxAnisotropy());
    }

    @Test
    void floatSetsAfterCreationForwardExactValues() {
        DirectGlTexTestSink sink = new DirectGlTexTestSink();
        DirectGlExecutor executor = executorWithSampledImage(sink);
        executor.texParameterf(GL_TEXTURE_3D, GL_TEXTURE_MIN_LOD, 0.5f);
        executor.texParameterf(GL_TEXTURE_3D, GL_TEXTURE_MAX_LOD, 2.5f);
        executor.texParameterf(GL_TEXTURE_3D, GL_TEXTURE_LOD_BIAS, -0.5f);
        executor.texParameterf(GL_TEXTURE_3D, GL_TEXTURE_MAX_ANISOTROPY_EXT, 4.0f);
        SamplerParams params = pushed(sink);
        assertEquals(0.5f, params.minLod(), "fractional min LOD survives exact");
        assertEquals(2.5f, params.maxLod(), "fractional max LOD survives exact");
        assertEquals(-0.5f, params.lodBias(), "fractional bias survives exact");
        assertEquals(4.0f, params.maxAnisotropy());
    }

    @Test
    void intSpellingForwardsAndLastWriteWinsAcrossSpellings() {
        DirectGlTexTestSink sink = new DirectGlTexTestSink();
        DirectGlExecutor executor = executorWithSampledImage(sink);
        executor.texParameteri(GL_TEXTURE_3D, GL_TEXTURE_MAX_ANISOTROPY_EXT, 8);
        assertEquals(8.0f, pushed(sink).maxAnisotropy(), "the int spelling forwards too");
        assertEquals(8.0f, executor.getTexParameterf(GL_TEXTURE_3D, GL_TEXTURE_MAX_ANISOTROPY_EXT),
                "an int write is visible to the float query");
        executor.texParameterf(GL_TEXTURE_3D, GL_TEXTURE_MAX_LOD, 2.5f);
        assertEquals(3, executor.getTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_MAX_LOD),
                "a float write is visible rounded to the int query");
        executor.texParameteri(GL_TEXTURE_3D, GL_TEXTURE_MAX_LOD, 1);
        assertEquals(1.0f, pushed(sink).maxLod(),
                "the later int write wins over the earlier float write");
        executor.texParameterf(GL_TEXTURE_3D, GL_TEXTURE_MAX_LOD, 0.25f);
        assertEquals(0.25f, pushed(sink).maxLod(),
                "the later float write wins over the earlier int write");
    }

    @Test
    void dsaFloatSetAndPreCreationSetsReachTheSink() {
        DirectGlTexTestSink sink = new DirectGlTexTestSink();
        DirectGlExecutor executor = new DirectGlExecutor();
        executor.setSink(sink);
        int texture = executor.genTextures();
        executor.bindTexture(GL_TEXTURE_3D, texture);
        // Set before the sink image exists: pushed with it at creation.
        executor.texParameterf(GL_TEXTURE_3D, GL_TEXTURE_LOD_BIAS, 1.5f);
        executor.texImage3D(GL_TEXTURE_3D, 0, GL_RGBA8, 2, 2, 2, 0, GL_RGBA, GL_UNSIGNED_BYTE,
                ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()));
        assertEquals(1.5f, pushed(sink).lodBias(), "a pre-creation bias is pushed at creation");
        executor.textureParameterf(texture, GL_TEXTURE_3D, GL_TEXTURE_MIN_LOD, 1.0f);
        assertEquals(1.0f, pushed(sink).minLod(), "the DSA float form lands on the same record");
        assertEquals(1.5f, pushed(sink).lodBias(), "the earlier bias is not lost by a later set");
    }

    @Test
    void productionSinkResolvesTheRecordedValuesIntoItsSampler() throws IOException {
        String source = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDirectGlSink.java"));
        int start = source.indexOf("private long createSampler(SamplerKey key)");
        assertTrue(start >= 0, "createSampler present");
        String body = source.substring(start, source.indexOf("static int facet$addressModeOf", start));
        assertTrue(body.contains("SamplerLodRange.resolve("),
                "the LOD range/bias resolve through the mirror route's mapping");
        assertTrue(body.contains("SamplerAnisotropy.resolve("),
                "the anisotropy resolves through the mirror route's mapping");
        assertTrue(body.contains(".mipLodBias(lod.mipLodBias())"), "bias reaches the VkSampler");
        assertTrue(body.contains(".anisotropyEnable(anisotropy.enabled())"),
                "anisotropy enable reaches the VkSampler");
        assertTrue(body.contains(".maxAnisotropy(anisotropy.maxAnisotropy())"),
                "anisotropy value reaches the VkSampler");
        assertTrue(body.contains(".minLod(lod.minLod())"), "min LOD reaches the VkSampler");
        assertTrue(body.contains(".maxLod(lod.maxLod())"), "max LOD reaches the VkSampler");
        assertTrue(!body.contains(".minLod(0.0f)"), "no hardcoded minLod remains");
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
        throw new IllegalStateException("cannot locate " + repoRelative);
    }
}

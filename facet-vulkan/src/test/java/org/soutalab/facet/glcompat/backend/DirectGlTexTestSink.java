package org.soutalab.facet.glcompat.backend;

import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.soutalab.facet.core.glcompat.ComputeProgramHandle;
import org.soutalab.facet.core.glcompat.DirectGlDrawState;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink;
import org.soutalab.facet.core.shader.SpirvModuleBundle;

/**
 * A recording sink for the texture contract tests (R-355/R-356): the FakeSink shape
 * the executor tests use, extended with the sampled-image seats - creation specs,
 * region uploads with their bytes copied out, sampler parameter pushes, and the
 * per-program sampler tables (declared dimensions and resolved texture ids).
 * Sampled-image ids are handed out from their own range so a test can tell a sink
 * table id from a sampled id at a glance.
 */
final class DirectGlTexTestSink implements DirectGlVulkanSink {

    long nextTexture = 100;
    long nextSampled = 900;
    long nextBuffer = 200;
    long nextFramebuffer = 300;
    long nextProgram = 400;

    final Map<Long, int[]> textureSizes = new HashMap<>();
    final List<long[]> textureWrites = new ArrayList<>();
    final List<Long> destroyedTextures = new ArrayList<>();
    final List<TextureSpec> createdSpecs = new ArrayList<>();
    final Map<Long, TextureSpec> specsById = new HashMap<>();
    final List<RegionUpload> regionUploads = new ArrayList<>();
    final Map<Long, SamplerParams> samplerParamsById = new HashMap<>();
    final List<Long> mipmapGenerations = new ArrayList<>();
    final Map<Long, Integer> textureMaxLevels = new HashMap<>();
    final Map<Long, TextureDim[]> programSamplerDims = new HashMap<>();
    final List<long[]> samplerTexturePushes = new ArrayList<>();
    final Map<Long, ByteBuffer> bufferBytes = new HashMap<>();
    final List<Draw> draws = new ArrayList<>();
    int graphicsProgramsCreated;
    int computeProgramsCreated;
    int computeDispatches;

    record RegionUpload(long textureId, TextureRegion region, byte[] bytes) {
    }

    record Draw(DirectGlDrawState state) {
    }

    @Override
    public void submitDraw(DirectGlDrawState state,
                           org.soutalab.facet.core.glcompat.VertexBindingSpan vertices,
                           org.soutalab.facet.core.glcompat.IndexSpan indices,
                           org.soutalab.facet.core.glcompat.DrawCommand draw) {
        this.draws.add(new Draw(state));
    }

    @Override
    public void dispatchCompute(ComputeProgramHandle program, int x, int y, int z) {
        this.computeDispatches++;
    }

    @Override
    public void setExtendedFixedState(ExtendedFixedState state) {
    }

    @Override
    public TextureOps textureOps() {
        return new TextureOps() {
            @Override
            public long createTexture2D(int width, int height, int format, int mipLevels) {
                long id = nextTexture++;
                textureSizes.put(id, new int[] {width, height});
                return id;
            }

            @Override
            public void writeTexture(long textureId, int level, int x, int y, int width, int height,
                                     MemorySegment pixels) {
                textureWrites.add(new long[] {textureId, level, x, y, width, height,
                        pixels == null ? -1 : pixels.byteSize()});
            }

            @Override
            public long createTexture(TextureSpec spec) {
                long id = nextSampled++;
                createdSpecs.add(spec);
                specsById.put(id, spec);
                return id;
            }

            @Override
            public void uploadTextureRegion(long textureId, TextureRegion region, MemorySegment data) {
                byte[] bytes = data.toArray(java.lang.foreign.ValueLayout.JAVA_BYTE);
                regionUploads.add(new RegionUpload(textureId, region, bytes));
            }

            @Override
            public void setTextureSamplerParams(long textureId, SamplerParams params) {
                samplerParamsById.put(textureId, params);
            }

            @Override
            public void generateMipmap(long textureId) {
                mipmapGenerations.add(textureId);
            }

            @Override
            public void setTextureMaxLevel(long textureId, int maxLevel) {
                textureMaxLevels.put(textureId, maxLevel);
            }

            @Override
            public void destroyTexture(long textureId) {
                destroyedTextures.add(textureId);
                textureSizes.remove(textureId);
                specsById.remove(textureId);
            }
        };
    }

    @Override
    public BufferOps bufferOps() {
        return new BufferOps() {
            @Override
            public long createBuffer(long sizeBytes, int usageFlags) {
                long id = nextBuffer++;
                bufferBytes.put(id, ByteBuffer.allocateDirect((int) sizeBytes)
                        .order(ByteOrder.nativeOrder()));
                return id;
            }

            @Override
            public void writeBuffer(long bufferId, long offsetBytes, MemorySegment data) {
                ByteBuffer target = bufferBytes.get(bufferId);
                if (target != null && data != null) {
                    MemorySegment.copy(data, 0L, MemorySegment.ofBuffer(target), offsetBytes,
                            data.byteSize());
                }
            }

            @Override
            public void destroyBuffer(long bufferId) {
                bufferBytes.remove(bufferId);
            }
        };
    }

    @Override
    public FramebufferOps framebufferOps() {
        return new FramebufferOps() {
            @Override
            public long createFramebuffer(long[] colorTextureIds, long depthTextureId,
                                          int width, int height) {
                return nextFramebuffer++;
            }

            @Override
            public void destroyFramebuffer(long framebufferId) {
            }

            @Override
            public void clearFramebuffer(long framebufferId, ClearSpec spec) {
            }

            @Override
            public void blitFramebuffer(long source, long destination, BlitRegion region) {
            }
        };
    }

    @Override
    public ShaderOps shaderOps() {
        return new ShaderOps() {
            @Override
            public long createProgram(SpirvModuleBundle bundle) {
                graphicsProgramsCreated++;
                return nextProgram++;
            }

            @Override
            public ComputeProgramHandle createComputeProgram(SpirvModuleBundle bundle) {
                computeProgramsCreated++;
                return new ComputeProgramHandle(nextProgram++);
            }

            @Override
            public void destroyProgram(long programHandle) {
            }

            @Override
            public void registerProgramAttribs(long programHandle, AttribDesc[] attribs) {
            }

            @Override
            public void registerProgramSamplers(long programHandle, TextureDim[] samplerDims) {
                programSamplerDims.put(programHandle,
                        samplerDims == null ? null : samplerDims.clone());
            }

            @Override
            public void setProgramSamplerTextures(long programHandle, long[] textures) {
                samplerTexturePushes.add(textures.clone());
            }
        };
    }
}

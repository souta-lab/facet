package org.soutalab.facet.glcompat.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.glcompat.ComputeProgramHandle;
import org.soutalab.facet.core.glcompat.DirectGlDrawState;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.BlitRegion;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.ClearSpec;
import org.soutalab.facet.core.glcompat.DrawCommand;
import org.soutalab.facet.core.glcompat.IndexSpan;
import org.soutalab.facet.core.glcompat.PrimitiveTopology;
import org.soutalab.facet.core.glcompat.VertexBindingSpan;
import org.soutalab.facet.core.shader.SpirvModuleBundle;
import org.soutalab.facet.core.state.LightStateRegister;
import org.soutalab.facet.core.state.RenderStateKey;
import org.soutalab.facet.vulkan.NativeRasterState;
import org.soutalab.facet.vulkan.FramebufferClearState;
import org.soutalab.facet.vulkan.lane2.Lane2StateMirror;

/**
 * Headless tests for the direct-GL converter's executor: object records, the fixed-function
 * state assembly, the register sync exchange, and - when the shader compiler is available in
 * the test JVM - full draw assembly into a recording fake sink. The fake sink is the test's
 * own; the production sink is {@code VulkanDirectGlSink}.
 *
 * <p>Structural pin (AGENTS.md): the Lane-2 banned-identifier test at the
 * bottom is a code-shape contract (interface-3 clause 2) and is the only
 * source-reading test; everything else executes the executor directly.
 */
final class DirectGlExecutorTest {

    private static final int GL_ARRAY_BUFFER = 0x8892;
    private static final int GL_ELEMENT_ARRAY_BUFFER = 0x8893;
    private static final int GL_STATIC_DRAW = 0x88E4;
    private static final int GL_FLOAT = 0x1406;
    private static final int GL_UNSIGNED_SHORT = 0x1403;
    private static final int GL_TRIANGLES = 0x0004;
    private static final int GL_QUADS = 0x0007;
    private static final int GL_TEXTURE_2D = 0x0DE1;
    private static final int GL_RGBA = 0x1908;
    private static final int GL_RGBA8 = 0x8058;
    private static final int GL_UNSIGNED_BYTE = 0x1401;
    private static final int GL_FRAMEBUFFER = 0x8D40;
    private static final int GL_READ_FRAMEBUFFER = 0x8CA8;
    private static final int GL_DRAW_FRAMEBUFFER = 0x8CA9;
    private static final int GL_COLOR_BUFFER_BIT = 0x4000;
    private static final int GL_DEPTH_BUFFER_BIT = 0x0100;
    private static final int GL_STENCIL_BUFFER_BIT = 0x0400;
    private static final int GL_SCISSOR_TEST = 0x0C11;
    private static final int GL_NEAREST = 0x2600;
    private static final int GL_LINEAR = 0x2601;
    private static final int GL_COLOR_ATTACHMENT0 = 0x8CE0;
    private static final int GL_FRAMEBUFFER_COMPLETE = 0x8CD5;
    private static final int GL_FRAMEBUFFER_INCOMPLETE_MISSING_ATTACHMENT = 0x8CD7;
    private static final int GL_VERTEX_SHADER = 0x8B31;
    private static final int GL_FRAGMENT_SHADER = 0x8B30;
    private static final int GL_LINK_STATUS = 0x8B82;
    private static final int GL_BLEND = 0x0BE2;
    private static final int GL_CULL_FACE = 0x0B44;
    private static final int GL_FRONT = 0x0404;

    /** A recording fake implementing the sink surface. */
    static final class FakeSink implements DirectGlVulkanSink {
        long nextTexture = 100;
        long nextBuffer = 200;
        long nextFramebuffer = 300;
        long nextProgram = 400;
        final Map<Long, ByteBuffer> bufferBytes = new HashMap<>();
        final Map<Long, int[]> textureSizes = new HashMap<>();
        final List<long[]> textureWrites = new ArrayList<>();
        final List<Long> mipmapGenerations = new ArrayList<>();
        final Map<Long, Integer> textureMaxLevels = new HashMap<>();
        final Map<Long, Integer> textureBaseLevels = new HashMap<>();
        final List<Draw> draws = new ArrayList<>();
        final List<ExtendedFixedState> extendedStates = new ArrayList<>();
        final Map<Long, AttribDesc[]> programAttribs = new HashMap<>();
        final Map<Long, BlockDesc[]> programBlocks = new HashMap<>();
        final List<BlockBufferDesc[]> blockBufferPushes = new ArrayList<>();
        final Map<Long, ByteBuffer> uniformUpdates = new HashMap<>();
        final List<Clear> clears = new ArrayList<>();
        final List<Blit> blits = new ArrayList<>();
        int computeDispatches;
        int graphicsProgramsCreated;
        int computeProgramsCreated;
        final List<SpirvModuleBundle> graphicsBundles = new ArrayList<>();
        final List<SpirvModuleBundle> computeBundles = new ArrayList<>();
        final List<Integer> barrierCalls = new ArrayList<>();

        record Clear(long target, ClearSpec spec) {
        }

        record Blit(long source, long destination, BlitRegion region) {
        }

        record Draw(DirectGlDrawState state, VertexBindingSpan vertices, IndexSpan indices,
                    DrawCommand command) {
        }

        @Override
        public void submitDraw(DirectGlDrawState state, VertexBindingSpan vertices, IndexSpan indices,
                               DrawCommand draw) {
            this.draws.add(new Draw(state, vertices, indices, draw));
        }

        @Override
        public void dispatchCompute(ComputeProgramHandle program, int x, int y, int z) {
            this.computeDispatches++;
        }

        @Override
        public void memoryBarrier(int barrierBits) {
            this.barrierCalls.add(barrierBits);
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
                public void generateMipmap(long textureId) {
                    mipmapGenerations.add(textureId);
                }

                @Override
                public void setTextureMaxLevel(long textureId, int maxLevel) {
                    textureMaxLevels.put(textureId, maxLevel);
                }

                @Override
                public void setTextureBaseLevel(long textureId, int baseLevel) {
                    textureBaseLevels.put(textureId, baseLevel);
                }

                @Override
                public void destroyTexture(long textureId) {
                    textureSizes.remove(textureId);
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
                        MemorySegment.copy(data, 0L,
                                MemorySegment.ofBuffer(target), offsetBytes, data.byteSize());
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
                    clears.add(new Clear(framebufferId, spec));
                }

                @Override
                public void blitFramebuffer(long source, long destination, BlitRegion region) {
                    blits.add(new Blit(source, destination, region));
                }
            };
        }

        @Override
        public ShaderOps shaderOps() {
            return new ShaderOps() {
                @Override
                public long createProgram(SpirvModuleBundle bundle) {
                    graphicsProgramsCreated++;
                    graphicsBundles.add(bundle);
                    return nextProgram++;
                }

                @Override
                public ComputeProgramHandle createComputeProgram(SpirvModuleBundle bundle) {
                    computeProgramsCreated++;
                    computeBundles.add(bundle);
                    return new ComputeProgramHandle(nextProgram++);
                }

                @Override
                public void uploadUniforms(long programHandle, MemorySegment values) {
                    ByteBuffer copy = ByteBuffer.allocateDirect((int) values.byteSize()).order(ByteOrder.nativeOrder());
                    MemorySegment.copy(values, 0L, MemorySegment.ofBuffer(copy), 0L, values.byteSize());
                    uniformUpdates.put(programHandle, copy);
                }

                @Override
                public void destroyProgram(long programHandle) {
                }

                @Override
                public void registerProgramAttribs(long programHandle, AttribDesc[] attribs) {
                    programAttribs.put(programHandle, attribs);
                }

                @Override
                public void registerProgramBlocks(long programHandle, BlockDesc[] blocks) {
                    programBlocks.put(programHandle, blocks);
                }

                @Override
                public void setProgramBlockBuffers(long programHandle, BlockBufferDesc[] buffers) {
                    // Clone: the executor reuses its per-program scratch array across
                    // draws (prodwave26 candidate 5), as the real sink's clone does.
                    blockBufferPushes.add(buffers.clone());
                }
            };
        }

        @Override
        public void setExtendedFixedState(ExtendedFixedState state) {
            this.extendedStates.add(state);
        }

    }

    private static DirectGlExecutor executorWith(FakeSink sink) {
        DirectGlExecutor executor = new DirectGlExecutor();
        executor.setSink(sink);
        return executor;
    }

    @Test
    void bufferLifecycleRoundTripsThroughTheSink() {
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        int buffer = executor.genBuffers();
        executor.bindBuffer(GL_ARRAY_BUFFER, buffer);
        ByteBuffer data = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder());
        for (int i = 0; i < 4; i++) {
            data.putFloat(i * 4, i + 0.5f);
        }
        executor.bufferData(GL_ARRAY_BUFFER, data, GL_STATIC_DRAW);
        assertEquals(16, executor.getBufferParameteri(GL_ARRAY_BUFFER, 0x8764));
        // The sink received exactly one buffer with the same bytes.
        assertEquals(1, sink.bufferBytes.size());
        ByteBuffer written = sink.bufferBytes.values().iterator().next();
        assertEquals(2.5f, written.getFloat(8));
        // Map, mutate, unmap: the mutation reaches the sink on unmap.
        ByteBuffer mapped = executor.mapBuffer(GL_ARRAY_BUFFER, 0x88B9);
        mapped.putFloat(0, 99.0f);
        assertTrue(executor.unmapBuffer(GL_ARRAY_BUFFER));
        assertEquals(99.0f, sink.bufferBytes.values().iterator().next().getFloat(0));
        // Readback answers from the shadow.
        ByteBuffer out = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder());
        executor.getBufferSubData(GL_ARRAY_BUFFER, 8, out);
        assertEquals(2.5f, out.getFloat(0));
    }

    @Test
    void textureLifecycleCreatesAndWritesSinkTextures() {
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        int texture = executor.genTextures();
        executor.bindTexture(GL_TEXTURE_2D, texture);
        ByteBuffer pixels = ByteBuffer.allocateDirect(4 * 4 * 4);
        executor.texImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 4, 4, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
        assertEquals(1, sink.textureSizes.size());
        assertEquals(4, sink.textureSizes.values().iterator().next()[0]);
        assertEquals(1, sink.textureWrites.size());
        assertEquals(4L * 4 * 4, sink.textureWrites.get(0)[6]);
        assertEquals(4, executor.getTexLevelParameteri(GL_TEXTURE_2D, 0, 0x1000));
        assertEquals(2, executor.getTexLevelParameteri(GL_TEXTURE_2D, 1, 0x1000));
    }

    @Test
    void registerSyncRoundTripsTheFixedState() {
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        executor.enable(GL_BLEND);
        executor.depthMask(false);
        executor.enable(0x0B44);
        executor.cullFace(GL_FRONT);
        executor.colorMask(true, false, true, false);
        try (LightStateRegister register = new LightStateRegister()) {
            executor.syncToRegister(register);
            RenderStateKey key = register.key();
            assertTrue(key.blendEnabled());
            assertEquals(false, key.depthWriteEnabled());
            assertEquals(RenderStateKey.CULL_FRONT, key.cullMode());
            assertEquals(0b0101, key.colorWriteMask());

            // And back: a register written by Lane 2 seeds the converter's state.
            register.setKey(RenderStateKey.builder().blendEnabled(false)
                    .depthWriteEnabled(true).cullMode(RenderStateKey.CULL_BACK).build());
            executor.syncFromRegister(register);
            executor.syncToRegister(register);
            assertEquals(false, register.key().blendEnabled());
            assertTrue(register.key().depthWriteEnabled());
            assertEquals(RenderStateKey.CULL_BACK, register.key().cullMode());
        }
    }

    @Test
    void indexedColourMaskReachesBufferZeroAndOnlyBufferZero() {
        // q-1169: glColorMaski was a capture no-op and the transformer route wrote only
        // the native raster seat, so the tracker Lane3 clears/draws read never saw it.
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        executor.colorMaski(0, true, false, false, true);
        try (LightStateRegister register = new LightStateRegister()) {
            executor.syncToRegister(register);
            assertEquals(0b1001, register.key().colorWriteMask(),
                    "index 0 is the single target and must land in the tracker");
            executor.colorMaski(1, false, false, false, false);
            executor.syncToRegister(register);
            assertEquals(0b1001, register.key().colorWriteMask(),
                    "index 1 names a buffer this renderer does not have and must not clobber buffer 0");
        }
    }

    @Test
    void syncToRegisterWritesTheExcursionCullOutcomeBackToTheLedger() {
        // C-4 single-ledger ruling, contract point 4: an excursion against the mirror's
        // own register leaves its cull outcome in NativeRasterState - the one ledger
        // Lane 2's draws and the mirror's key both read - and an unchanged outcome does
        // not move the ledger's version.
        Lane2StateMirror mirror = Lane2StateMirror.current();
        mirror.reset();
        NativeRasterState raster = NativeRasterState.current();
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        try {
            executor.enable(GL_CULL_FACE);
            executor.cullFace(GL_FRONT);
            executor.syncToRegister(mirror.register());
            assertTrue(raster.cullEnabled());
            assertEquals(GL_FRONT, raster.cullFace());
            assertEquals(RenderStateKey.CULL_FRONT, mirror.register().key().cullMode());

            long version = raster.version();
            executor.syncToRegister(mirror.register());
            assertEquals(version, raster.version(),
                    "an unchanged excursion outcome must not move the ledger");

            executor.disable(GL_CULL_FACE);
            executor.syncToRegister(mirror.register());
            assertFalse(raster.cullEnabled());
            assertEquals(RenderStateKey.CULL_OFF, mirror.register().key().cullMode());
        } finally {
            mirror.reset();
        }
    }

    @Test
    void framebufferCompletenessFollowsAttachments() {
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        int fbo = executor.genFramebuffers();
        executor.bindFramebuffer(GL_FRAMEBUFFER, fbo);
        assertEquals(GL_FRAMEBUFFER_INCOMPLETE_MISSING_ATTACHMENT,
                executor.checkFramebufferStatus(GL_FRAMEBUFFER));
        int texture = executor.genTextures();
        executor.bindTexture(GL_TEXTURE_2D, texture);
        executor.texStorage2D(GL_TEXTURE_2D, 1, GL_RGBA8, 64, 32);
        executor.framebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0);
        assertEquals(GL_FRAMEBUFFER_COMPLETE, executor.checkFramebufferStatus(GL_FRAMEBUFFER));
    }

    @Test
    void clearColourAndDepthMirrorIntoTheLane2LatchLedger() {
        // q-1162: one GL clear state, two ledgers. The executor setters (GLSM
        // route, attrib restore) must keep FramebufferClearState in step with
        // the tracker, as glClearStencil already did; the raw capture and
        // transformer routes now enter through the same GLSM setters.
        DirectGlExecutor executor = executorWith(new FakeSink());
        executor.clearColor(0.1f, 0.2f, 0.3f, 0.4f);
        executor.clearDepth(0.25);
        FramebufferClearState latch = FramebufferClearState.current();
        assertEquals(0.1f, latch.red());
        assertEquals(0.2f, latch.green());
        assertEquals(0.3f, latch.blue());
        assertEquals(0.4f, latch.alpha());
        assertEquals(0.25, latch.depth());
        // Depth is clamped into the latch exactly as the raw route clamped it.
        executor.clearDepth(1.5);
        assertEquals(1.0, latch.depth());
    }

    @Test
    void clearStencilAndColorMaskMirrorIntoTheLane2Ledgers() {
        // #1822: attrib-stack restores call the executor directly, bypassing the GLSM
        // setters, so the executor itself must move the Lane 2 ledgers - the clear-stencil
        // latch and the raster colour mask the clear seats read - or Lane 2 snapshots stale
        // values after a restore.
        DirectGlExecutor executor = executorWith(new FakeSink());
        FramebufferClearState latch = FramebufferClearState.current();
        NativeRasterState raster = NativeRasterState.current();
        try {
            executor.clearStencil(7);
            assertEquals(7, latch.stencil());
            executor.clearStencil(3); // restore-shaped second write
            assertEquals(3, latch.stencil());

            executor.colorMask(true, false, true, false);
            assertEquals(0x5, raster.colorMask());
            executor.colorMask(false, false, false, true); // restore-shaped second write
            assertEquals(0x8, raster.colorMask());
        } finally {
            latch.clearStencil(0);
            raster.colorMask(0xF);
        }
    }

    @Test
    void clearAndClearBufferUseTheDrawTargetAndCurrentScissor() {
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        int fbo = framebufferWithColor(executor);
        executor.clearDepth(0.5);
        executor.clear(GL_DEPTH_BUFFER_BIT);

        executor.bindFramebuffer(GL_DRAW_FRAMEBUFFER, fbo);
        executor.enable(GL_SCISSOR_TEST);
        executor.scissor(-3, 5, 10, 12);
        executor.clearColor(0.25f, 0.5f, 0.75f, 1.0f);
        executor.clearStencil(4);
        executor.clear(GL_COLOR_BUFFER_BIT | GL_STENCIL_BUFFER_BIT);
        FloatBuffer buffer = FloatBuffer.wrap(new float[] {-1, 1, 0.75f, 0.5f, 0.25f});
        buffer.position(1);
        executor.clearBufferfv(0x1800, 0, buffer); // GL_COLOR
        executor.clearBufferfi(0x84F9, 0, 0.75f, 9); // GL_DEPTH_STENCIL
        executor.clearBufferiv(0x1802, 0, IntBuffer.wrap(new int[] {13})); // GL_STENCIL
        executor.clear(GL_COLOR_BUFFER_BIT);

        assertEquals(1, buffer.position());
        ClearSpec modClear = new ClearSpec(DirectGlVulkanSink.COLOR_ASPECT | DirectGlVulkanSink.STENCIL_ASPECT,
                0.25f, 0.5f, 0.75f, 1, 0.5f, 4, true, -3, 5, 10, 12);
        assertEquals(List.of(
                new FakeSink.Clear(0, new ClearSpec(DirectGlVulkanSink.DEPTH_ASPECT,
                        0, 0, 0, 0, 0.5f, 0, false, 0, 0, 0, 0)),
                new FakeSink.Clear(300, modClear),
                new FakeSink.Clear(300, new ClearSpec(DirectGlVulkanSink.COLOR_ASPECT,
                        1, 0.75f, 0.5f, 0.25f, 0, 0, true, -3, 5, 10, 12, 0xF, 0xFF, 0)),
                new FakeSink.Clear(300, new ClearSpec(DirectGlVulkanSink.DEPTH_ASPECT | DirectGlVulkanSink.STENCIL_ASPECT,
                        0, 0, 0, 0, 0.75f, 9, true, -3, 5, 10, 12)),
                new FakeSink.Clear(300, new ClearSpec(DirectGlVulkanSink.STENCIL_ASPECT,
                        0, 0, 0, 0, 0, 13, true, -3, 5, 10, 12)),
                new FakeSink.Clear(300, new ClearSpec(DirectGlVulkanSink.COLOR_ASPECT,
                        0.25f, 0.5f, 0.75f, 1, 0.5f, 4, true, -3, 5, 10, 12))), sink.clears);
    }

    @Test
    void clearOnTheDefaultFramebufferCarriesTheCurrentScissor() {
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        // G2-18's missing combination (E4-c): FBO 0 is the draw target and the scissor is
        // enabled - the clear on the default framebuffer must carry the scissor box too,
        // not only clears on a mod FBO.
        executor.enable(GL_SCISSOR_TEST);
        executor.scissor(7, 9, 40, 20);
        executor.clearColor(0.1f, 0.2f, 0.3f, 1.0f);
        executor.clear(GL_COLOR_BUFFER_BIT);

        assertEquals(List.of(
                new FakeSink.Clear(0, new ClearSpec(DirectGlVulkanSink.COLOR_ASPECT,
                        0.1f, 0.2f, 0.3f, 1, 1.0f, 0, true, 7, 9, 40, 20))), sink.clears);
    }

    @Test
    void partialColorMaskRidesTheClearSpecAndAllOffDropsTheColourClear() {
        // q-facet-v040-1150: the buffer writemasks affect glClear and
        // glClearBuffer* alike, so an alpha-only glColorMask must reach the sink
        // as channel bits - dropping it made the sink erase the RGB GL said to
        // keep. All-off still drops the colour aspect entirely.
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        int fbo = framebufferWithColor(executor);
        executor.bindFramebuffer(GL_DRAW_FRAMEBUFFER, fbo);
        executor.colorMask(false, false, false, true);
        executor.clearColor(0, 0, 0, 0);
        executor.clear(GL_COLOR_BUFFER_BIT);
        executor.clearBufferfv(0x1800, 0, FloatBuffer.wrap(new float[] {0, 0, 0, 0}));
        executor.colorMask(false, false, false, false);
        executor.clear(GL_COLOR_BUFFER_BIT);
        executor.colorMask(true, true, true, true);
        executor.clear(GL_COLOR_BUFFER_BIT);

        assertEquals(List.of(
                new FakeSink.Clear(300, new ClearSpec(DirectGlVulkanSink.COLOR_ASPECT,
                        0, 0, 0, 0, 1, 0, false, 0, 0, 0, 0, 0b1000)),
                new FakeSink.Clear(300, new ClearSpec(DirectGlVulkanSink.COLOR_ASPECT,
                        0, 0, 0, 0, 0, 0, false, 0, 0, 0, 0, 0b1000, 0xFF, 0)),
                new FakeSink.Clear(300, new ClearSpec(DirectGlVulkanSink.COLOR_ASPECT,
                        0, 0, 0, 0, 1, 0, false, 0, 0, 0, 0, 0xF))), sink.clears);
    }

    @Test
    void clearBufferfvColourNamesItsDrawBufferSlot() {
        // q-facet-v040-1155: glClearBufferfv(GL_COLOR, drawBuffer, ...) clears
        // the one named draw buffer. Dropping every index past 0 left MRT
        // guests (a pack clearing colortex1..n) with stale attachments; the
        // slot must ride the ClearSpec so the sink clears that slot only,
        // while glClear keeps naming every draw buffer (-1).
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        int fbo = framebufferWithColor(executor);
        executor.bindFramebuffer(GL_DRAW_FRAMEBUFFER, fbo);
        executor.clearBufferfv(0x1800, 2, FloatBuffer.wrap(new float[] {0.1f, 0.2f, 0.3f, 1}));
        executor.clearBufferfv(0x1801, 1, FloatBuffer.wrap(new float[] {0.5f}));
        executor.clearColor(0, 0, 0, 0);
        executor.clear(GL_COLOR_BUFFER_BIT);

        assertEquals(List.of(
                new FakeSink.Clear(300, new ClearSpec(DirectGlVulkanSink.COLOR_ASPECT,
                        0.1f, 0.2f, 0.3f, 1, 0, 0, false, 0, 0, 0, 0, 0xF, 0xFF, 2)),
                new FakeSink.Clear(300, new ClearSpec(DirectGlVulkanSink.COLOR_ASPECT,
                        0, 0, 0, 0, 1, 0, false, 0, 0, 0, 0, 0xF))), sink.clears);
    }

    @Test
    void partialStencilMaskRidesTheClearSpecAndNoStencilBitsDropsTheStencilClear() {
        // q-facet-v040-1153: the stencil writemask affects glClear and
        // glClearBuffer* alike, so a partial glStencilMask must reach the sink -
        // dropping it made the sink erase the stencil bits GL said to keep. A
        // mask naming no stencil bit (0, or only bits above the stencil width)
        // drops the stencil aspect entirely.
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        int fbo = framebufferWithColor(executor);
        executor.bindFramebuffer(GL_DRAW_FRAMEBUFFER, fbo);
        executor.stencilMask(0x0F);
        executor.clearStencil(5);
        executor.clear(GL_STENCIL_BUFFER_BIT);
        executor.clearBufferiv(0x1802, 0, IntBuffer.wrap(new int[] {13})); // GL_STENCIL
        executor.stencilMask(0x100);
        executor.clear(GL_STENCIL_BUFFER_BIT);
        executor.stencilMask(0);
        executor.clear(GL_STENCIL_BUFFER_BIT);
        executor.stencilMask(0xFFFFFFFF);
        executor.clear(GL_STENCIL_BUFFER_BIT);

        assertEquals(List.of(
                new FakeSink.Clear(300, new ClearSpec(DirectGlVulkanSink.STENCIL_ASPECT,
                        0, 0, 0, 0, 1, 5, false, 0, 0, 0, 0, 0xF, 0x0F)),
                new FakeSink.Clear(300, new ClearSpec(DirectGlVulkanSink.STENCIL_ASPECT,
                        0, 0, 0, 0, 0, 13, false, 0, 0, 0, 0, 0xF, 0x0F)),
                new FakeSink.Clear(300, new ClearSpec(DirectGlVulkanSink.STENCIL_ASPECT,
                        0, 0, 0, 0, 1, 5, false, 0, 0, 0, 0, 0xF, 0xFF))), sink.clears);
    }

    @Test
    void boundAndNamedBlitsKeepTheirEndpointsAndUseSinkFramebufferIds() {
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        int fbo = framebufferWithColor(executor);
        executor.bindFramebuffer(GL_READ_FRAMEBUFFER, fbo);
        executor.blitFramebuffer(2, 3, 30, 14, 44, 8, 4, 24, GL_COLOR_BUFFER_BIT, GL_LINEAR);
        executor.blitNamedFramebuffer(0, fbo, 7, 8, 29, 20, 1, 2, 23, 14,
                GL_DEPTH_BUFFER_BIT | GL_STENCIL_BUFFER_BIT, GL_NEAREST);

        int incomplete = executor.genFramebuffers();
        executor.bindFramebuffer(GL_DRAW_FRAMEBUFFER, incomplete);
        executor.clear(GL_COLOR_BUFFER_BIT);
        executor.blitNamedFramebuffer(incomplete, 0, 0, 0, 8, 8, 0, 0, 8, 8, GL_COLOR_BUFFER_BIT, GL_NEAREST);

        assertTrue(sink.clears.isEmpty());
        assertEquals(List.of(
                new FakeSink.Blit(300, 0, new BlitRegion(2, 3, 30, 14, 44, 8, 4, 24,
                        DirectGlVulkanSink.COLOR_ASPECT, true)),
                new FakeSink.Blit(0, 300, new BlitRegion(7, 8, 29, 20, 1, 2, 23, 14,
                        DirectGlVulkanSink.DEPTH_ASPECT | DirectGlVulkanSink.STENCIL_ASPECT, false))), sink.blits);
    }

    private static int framebufferWithColor(DirectGlExecutor executor) {
        int fbo = executor.genFramebuffers();
        int texture = executor.genTextures();
        executor.bindTexture(GL_TEXTURE_2D, texture);
        executor.texStorage2D(GL_TEXTURE_2D, 1, GL_RGBA8, 64, 32);
        executor.namedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, texture, 0);
        return fbo;
    }

    @Test
    void infoLogLengthAnswersTheRecordedLogLength() {
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        int program = executor.createProgram();
        int fs = executor.createShader(GL_FRAGMENT_SHADER);
        executor.shaderSource(fs, "neither is this");
        executor.attachShader(program, fs);
        executor.linkProgram(program);
        // The query the legacy registry answered for glGetProgramiv (GL_INFO_LOG_LENGTH):
        // the recorded log's length, matching what getProgramInfoLog hands back.
        int length = executor.getProgrami(program, 0x8B84);
        assertTrue(length > 0, "a failed link records a non-empty info log");
        assertEquals(length, executor.getProgramInfoLog(program, 4096).length());
    }

    @Test
    void deletingTheBoundProgramReturnsThePublishedProgramToZero() {
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        LightStateRegister register = new LightStateRegister();
        int program = executor.createProgram();
        executor.useGuestProgram(program);
        executor.syncToRegister(register);
        assertEquals(program, register.activeProgramId());
        executor.deleteProgram(program);
        executor.syncToRegister(register);
        assertEquals(0, register.activeProgramId(),
                "deleting the bound program unbinds it (ruling item 21 publish contract)");
    }

    @Test
    void internalBindsDoNotMoveThePublishedGuestProgram() {
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        LightStateRegister register = new LightStateRegister();
        int guest = executor.createProgram();
        int generated = executor.createProgram();
        // The guest binds its own program; the converter's machinery then binds its
        // generated FFP program internally (the ShaderManager shape). The register
        // contract is the guest's program, so the internal bind must not publish.
        executor.useGuestProgram(guest);
        executor.useProgram(generated);
        executor.syncToRegister(register);
        assertEquals(guest, register.activeProgramId(),
                "an internal bind must not overwrite the guest's published program");
        assertEquals(generated, executor.currentProgram(),
                "draws still resolve against the internally bound program");
        // The guest then selects the fixed pipeline (the FFP path records the
        // selection apart); the generated program stays bound internally, and the
        // published value is the guest's 0 - the Colored Lux cascade seat, where the
        // generated id published instead and the boundary gate refused every batch.
        executor.setGuestProgram(0);
        executor.syncToRegister(register);
        assertEquals(0, register.activeProgramId(),
                "the guest's fixed-pipeline selection publishes as 0, not the generated id");
        assertEquals(generated, executor.currentProgram());
    }

    @Test
    void guestProgramSurvivesAnExcursionSeededFromTheRegister() {
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        LightStateRegister register = new LightStateRegister();
        int guest = executor.createProgram();
        int generated = executor.createProgram();
        register.setActiveProgramId(guest);
        // Excursion entry seeds the guest selection from the register; internal binds
        // during the excursion move only the converter's current program; the exit
        // publish hands the guest's value back unchanged.
        executor.syncFromRegister(register);
        executor.useProgram(generated);
        executor.syncToRegister(register);
        assertEquals(guest, register.activeProgramId(),
                "an excursion that only binds internally leaves the guest program intact");
        assertEquals(guest, executor.guestProgram());
    }

    @Test
    void failedShaderLinkIsReportedNotThrown() {
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        int program = executor.createProgram();
        int vs = executor.createShader(GL_VERTEX_SHADER);
        executor.shaderSource(vs, "this is not glsl at all");
        executor.attachShader(program, vs);
        int fs = executor.createShader(GL_FRAGMENT_SHADER);
        executor.shaderSource(fs, "neither is this");
        executor.attachShader(program, fs);
        var reason = DirectGlRefusalCensus.Reason.COMPILE_FAILED;
        long before = DirectGlRefusalCensus.count(reason);
        long total = totalRefusals();
        executor.linkProgram(program);
        assertEquals(before + 1, DirectGlRefusalCensus.count(reason));
        assertEquals(total + 1, totalRefusals());
        assertEquals(0, executor.getProgrami(program, GL_LINK_STATUS));
        assertNotEquals("", executor.getProgramInfoLog(program, 4096));
    }

    private static long totalRefusals() {
        return Long.parseLong(DirectGlRefusalCensus.refusalSummary().split(" ")[0].substring("modRefusals=".length()));
    }

    @Test
    void censusUsesFixedSnakeCaseKeys() {
        String summary = DirectGlRefusalCensus.refusalSummary();
        for (String key : List.of("compile_failed", "unsupported_stage", "no_frame", "target_incompatible",
                "feedback", "sampler_unbound", "descriptor_exhausted", "pipeline_failed")) {
            assertTrue(java.util.regex.Pattern.compile("[\\[ ]" + key + "=\\d+[ \\]]").matcher(summary).find(), key);
        }
    }

    @Test
    void compilerAndUploadAgreeOnStd140MemberOffsets() {
        String vertex = """
                #version 120
                attribute vec2 position;
                uniform float shift;
                uniform vec4 scale;
                void main() { gl_Position = vec4(position * scale.xy + shift, 0.0, 1.0); }
                """;
        String fragment = """
                #version 120
                uniform vec4 scale;
                void main() { gl_FragColor = scale; }
                """;
        var translated = org.soutalab.facet.vulkan.shader.ModGlslTranslator.translateDirect(vertex, fragment);
        assertTrue(translated.vertex().contains("layout(set = 0, binding = 0, std140)"));
        var compiled = DirectGlShaderCompiler.compileProgram(vertex, fragment);
        assertTrue(compiled.ok(), compiled.failure());
        assertEquals(translated.uniformBlockSize(), compiled.uniformBlockSize());
        assertEquals(translated.uniforms(), compiled.uniforms());
        assertEquals(List.of(0, 16), compiled.uniforms().stream().map(member -> member.offset()).toList());

        var runtime = new DirectGlRuntime();
        FakeSink sink = new FakeSink();
        runtime.setSink(sink);
        int program = runtime.programStore.createProgram();
        int vertexId = runtime.programStore.createShader(GL_VERTEX_SHADER);
        int fragmentId = runtime.programStore.createShader(GL_FRAGMENT_SHADER);
        runtime.programStore.shaderSource(vertexId, vertex);
        runtime.programStore.shaderSource(fragmentId, fragment);
        runtime.programStore.attachShader(program, vertexId);
        runtime.programStore.attachShader(program, fragmentId);
        runtime.programStore.linkProgram(program);
        runtime.programStore.useProgram(program);
        runtime.programStore.uniform1f(runtime.programStore.getUniformLocation(program, "shift"), 2.5f);
        runtime.programStore.uniform4f(runtime.programStore.getUniformLocation(program, "scale"), 5, 6, 7, 8);
        var linked = runtime.programStore.programs.get(program);
        runtime.programStore.flushUniforms(linked);
        ByteBuffer upload = sink.uniformUpdates.get(linked.sinkHandle);
        assertEquals(32, upload.capacity());
        assertEquals(2.5f, upload.getFloat(0));
        assertEquals(5f, upload.getFloat(16));
        assertEquals(8f, upload.getFloat(28));
    }

    /** Links the GTCEu-bloom-shaped program the translator's own tests use. */
    private int linkBloomProgram(DirectGlExecutor executor) {
        int program = executor.createProgram();
        int vs = executor.createShader(GL_VERTEX_SHADER);
        executor.shaderSource(vs, """
                #version 120
                attribute vec2 position;
                void main() { gl_Position = vec4(position, 0.0, 1.0); }
                """);
        executor.attachShader(program, vs);
        int fs = executor.createShader(GL_FRAGMENT_SHADER);
        executor.shaderSource(fs, """
                #version 120
                uniform sampler2D tex;
                void main() { gl_FragColor = texture2D(tex, vec2(0.5)); }
                """);
        executor.attachShader(program, fs);
        executor.linkProgram(program);
        return program;
    }

    @Test
    void drawArraysReachesTheSinkWithCanonicalSpan() {
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        int program = linkBloomProgram(executor);
        Assumptions.assumeTrue(executor.getProgrami(program, GL_LINK_STATUS) == 1,
                "shader compiler unavailable or translator refused in this JVM");
        executor.useProgram(program);

        int vao = executor.genVertexArrays();
        executor.bindVertexArray(vao);
        int buffer = executor.genBuffers();
        executor.bindBuffer(GL_ARRAY_BUFFER, buffer);
        ByteBuffer vertices = ByteBuffer.allocateDirect(3 * 2 * 4).order(ByteOrder.nativeOrder());
        vertices.asFloatBuffer().put(new float[] {-1f, -1f, 1f, -1f, 0f, 1f});
        executor.bufferData(GL_ARRAY_BUFFER, vertices, GL_STATIC_DRAW);
        executor.vertexAttribPointer(0, 2, GL_FLOAT, false, 8, 0);
        executor.enableVertexAttribArray(0);

        executor.drawArrays(GL_TRIANGLES, 0, 3);
        assertEquals(1, sink.draws.size());
        FakeSink.Draw draw = sink.draws.get(0);
        assertEquals(PrimitiveTopology.TRIANGLES, draw.state().topology());
        assertEquals(0, draw.state().renderTargetId());
        assertEquals(8, draw.vertices().strideBytes());
        assertEquals(3, draw.command().vertexCount());
        // The program's attribute layout was registered with the sink.
        assertTrue(sink.programAttribs.containsKey(draw.state().programHandle()));
    }

    @Test
    void quadDrawsExpandToIndexedTriangles() {
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        int program = linkBloomProgram(executor);
        Assumptions.assumeTrue(executor.getProgrami(program, GL_LINK_STATUS) == 1,
                "shader compiler unavailable or translator refused in this JVM");
        executor.useProgram(program);
        int vao = executor.genVertexArrays();
        executor.bindVertexArray(vao);
        int buffer = executor.genBuffers();
        executor.bindBuffer(GL_ARRAY_BUFFER, buffer);
        ByteBuffer vertices = ByteBuffer.allocateDirect(4 * 2 * 4).order(ByteOrder.nativeOrder());
        vertices.asFloatBuffer().put(new float[] {0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f});
        executor.bufferData(GL_ARRAY_BUFFER, vertices, GL_STATIC_DRAW);
        executor.vertexAttribPointer(0, 2, GL_FLOAT, false, 8, 0);
        executor.enableVertexAttribArray(0);

        executor.drawArrays(GL_QUADS, 0, 4);
        assertEquals(1, sink.draws.size());
        FakeSink.Draw draw = sink.draws.get(0);
        assertEquals(PrimitiveTopology.TRIANGLES, draw.state().topology());
        assertTrue(draw.command().indexed());
        assertEquals(6, draw.command().indexCount());
    }

    @Test
    void indexedDrawUsesTheElementBuffer() {
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        int program = linkBloomProgram(executor);
        Assumptions.assumeTrue(executor.getProgrami(program, GL_LINK_STATUS) == 1,
                "shader compiler unavailable or translator refused in this JVM");
        executor.useProgram(program);
        int vao = executor.genVertexArrays();
        executor.bindVertexArray(vao);
        int buffer = executor.genBuffers();
        executor.bindBuffer(GL_ARRAY_BUFFER, buffer);
        ByteBuffer vertices = ByteBuffer.allocateDirect(4 * 2 * 4).order(ByteOrder.nativeOrder());
        vertices.asFloatBuffer().put(new float[] {0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f});
        executor.bufferData(GL_ARRAY_BUFFER, vertices, GL_STATIC_DRAW);
        executor.vertexAttribPointer(0, 2, GL_FLOAT, false, 8, 0);
        executor.enableVertexAttribArray(0);
        int elements = executor.genBuffers();
        executor.bindBuffer(GL_ELEMENT_ARRAY_BUFFER, elements);
        ByteBuffer indices = ByteBuffer.allocateDirect(6 * 2).order(ByteOrder.nativeOrder());
        indices.asShortBuffer().put(new short[] {0, 1, 2, 0, 2, 3});
        executor.bufferData(GL_ELEMENT_ARRAY_BUFFER, indices, GL_STATIC_DRAW);

        executor.drawElements(GL_TRIANGLES, 6, GL_UNSIGNED_SHORT, 0L);
        assertEquals(1, sink.draws.size());
        FakeSink.Draw draw = sink.draws.get(0);
        assertTrue(draw.command().indexed());
        assertEquals(6, draw.command().indexCount());
        assertEquals(IndexSpan.IndexType.UINT16, draw.indices().indexType());
    }

    @Test
    void drawWithoutProgramIsDroppedNotThrown() {
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        executor.drawArrays(GL_TRIANGLES, 0, 3);
        assertEquals(0, sink.draws.size());
        assertEquals(1, executor.droppedDraws());
    }

    @Test
    void everyDrawEntryWithoutProgramIsDroppedAndCounted() {
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        executor.drawArrays(GL_TRIANGLES, 0, 3);
        executor.drawElements(GL_TRIANGLES, 3, GL_UNSIGNED_SHORT, 0L);
        executor.drawArraysInstanced(GL_TRIANGLES, 0, 3, 2);
        executor.drawElementsInstanced(GL_TRIANGLES, 3, GL_UNSIGNED_SHORT, 0L, 2);
        executor.drawElementsBaseVertex(GL_TRIANGLES, 3, GL_UNSIGNED_SHORT, 0L, 0);
        assertEquals(0, sink.draws.size(), "no program, no sink draws");
        assertEquals(5, executor.droppedDraws(),
                "each refused draw entry advances the census exactly once");
    }

    @Test
    void generatedNamesAreNonZeroAndDistinctWithinTheirKind() {
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        int bufferA = executor.genBuffers();
        int bufferB = executor.genBuffers();
        int textureA = executor.genTextures();
        int textureB = executor.genTextures();
        assertTrue(bufferA != 0 && bufferB != 0 && textureA != 0 && textureB != 0,
                "generated names are never the reserved zero name");
        assertNotEquals(bufferA, bufferB, "live buffer names are distinct");
        assertNotEquals(textureA, textureB, "live texture names are distinct");
        // Deleting one live name does not disturb the other kind's records:
        // the surviving texture still binds and answers its level query.
        executor.deleteBuffers(bufferA);
        executor.bindTexture(GL_TEXTURE_2D, textureB);
        ByteBuffer pixels = ByteBuffer.allocateDirect(2 * 2 * 4);
        executor.texImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 2, 2, 0, GL_RGBA,
                GL_UNSIGNED_BYTE, pixels);
        assertEquals(2, executor.getTexLevelParameteri(GL_TEXTURE_2D, 0, 0x1000));
    }

    /**
     * The interface-3 contract, clause 2, in source form: Lane 2's representative in-tree code
     * (ModelReplay, the Forge-baked-model receiver) must not reference the converter's
     * dispatcher, executor or sink - it reads the LightStateRegister only.
     */
    @Test
    void lane2RepresentativeNeverReferencesTheConverter() throws Exception {
        Path source = Path.of("src/main/java/org/soutalab/facet/vulkan/ModelReplay.java");
        if (!Files.exists(source)) {
            source = Path.of("facet-vulkan").resolve(source);
        }
        Assumptions.assumeTrue(Files.exists(source), "module sources not reachable from the test cwd");
        String text = Files.readString(source);
        for (String forbidden : List.of("DirectGlDispatcher", "DirectGlVulkanSink", "DirectGlExecutor")) {
            assertTrue(!text.contains(forbidden),
                    "ModelReplay (Lane 2) must not reference " + forbidden);
        }
    }
}

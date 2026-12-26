package org.soutalab.facet.vulkan;

import org.lwjgl.opengl.GL11;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.vulkan.batch.SharedQuadIndex;

import java.nio.LongBuffer;

/**
 * Host-visible vertex and index streams for the geometry Minecraft builds per frame.
 * <p>
 * This is the foundation for roadmap stage S4: everything that is not terrain - entities, tile entities, items and
 * the hand, particles, the sky, clouds, weather and the GUI - reaches the screen through {@code Tessellator} /
 * {@code BufferBuilder} today, which in OpenGL ends in an immediate-mode draw of client memory. The Vulkan
 * equivalent is a persistently mapped buffer that the caller writes while building, plus one indexed draw per
 * flushed batch; no staging copy or queue drain is involved, because the memory is host visible and the work is
 * consumed by the same submission that follows.
 * <p>
 * A mesh owns two buffers and grows them when a batch does not fit. {@link #begin(int)} starts a batch with a
 * vertex layout, the {@code put*} methods append attributes at the offsets the layout declares, and
 * {@link #draw(VkCommandBuffer)} issues the batch. The layout offsets mirror {@code DefaultVertexFormats} so a
 * {@code BufferBuilder} can write into this stream without a conversion step.
 * <p>
 * Threading: render thread only, like the rest of the backend.
 */
public final class VulkanDynamicMesh {
    /** Attributes are written at fixed offsets inside a vertex, exactly as the Minecraft formats declare them. */
    public static final class Layout {
        public final int stride;
        public final int position;
        public final int uv;
        public final int color;
        public final int normal;
        public final int light;

        private static final Layout POSITION_COLOR_LIGHT = new Layout(24, 0, -1, 12, -1, 16);
        private static final Layout POSITION_TEX_LIGHT_COLOR = new Layout(24, 0, 12, 20, -1, 16);
        private static final Layout POSITION_TEX_COLOR = new Layout(24, 0, 12, 20, -1, -1);
        private static final Layout POSITION_NORMAL_TEX_LIGHT_COLOR = new Layout(32, 0, 16, 28, 12, 24);
        /** Immutable, so one instance per stride serves every mesh (a new one per copy was 2% of allocation). */
        private static final Layout[] POSITION_ONLY = new Layout[257];

        /** {@code stride} bytes per vertex with only the position known (a copied batch's own layout). */
        public static Layout positionOnly(int stride) {
            if (stride < 0 || stride >= POSITION_ONLY.length) {
                return new Layout(stride, 0, -1, -1, -1, -1);
            }
            Layout layout = POSITION_ONLY[stride];
            if (layout == null) {
                layout = new Layout(stride, 0, -1, -1, -1, -1);
                POSITION_ONLY[stride] = layout;
            }
            return layout;
        }

        public Layout(int stride, int position, int uv, int color, int normal, int light) {
            this.stride = stride;
            this.position = position;
            this.uv = uv;
            this.color = color;
            this.normal = normal;
            this.light = light;
        }

        /** {@code DefaultVertexFormats.POSITION_COLOR} plus the light map coordinate. */
        public static Layout positionColorLight() {
            return POSITION_COLOR_LIGHT;
        }

        /** {@code DefaultVertexFormats.POSITION_TEX_LIGHTMAP_COLOR}: the GUI and font layout. */
        public static Layout positionTexLightColor() {
            return POSITION_TEX_LIGHT_COLOR;
        }

        /** {@code DefaultVertexFormats.POSITION_TEX_COLOR} without lighting. */
        public static Layout positionTexColor() {
            return POSITION_TEX_COLOR;
        }

        /** {@code DefaultVertexFormats.POSITION_NORMAL_TEX_LIGHTMAP_COLOR}: world-space entities and items. */
        public static Layout positionNormalTexLightColor() {
            return POSITION_NORMAL_TEX_LIGHT_COLOR;
        }
    }

    private static final int INITIAL_VERTEX_BYTES = 64 * 1024;
    private static final int INITIAL_INDEX_BYTES = 32 * 1024;
    /** How many lifecycle lines are printed one by one before the log keeps only every hundredth. */
    private static final int LIFECYCLE_LOG_LIMIT = 96;

    private final VulkanContext context;
    /**
     * The frame arena this mesh borrows its slice from, or null when the mesh owns its buffers (OPT-05).
     * <p>
     * The immediate path creates one mesh per group; those borrow, so a group costs no {@code VkBuffer} and no
     * {@code VkDeviceMemory}. Model meshes (the persistent cache) and the two long-lived UI meshes own theirs, because
     * their lifetime is not a frame's.
     */
    private final VulkanFrameArena frameArena;

    /** {@return whether this mesh draws from a slice of the frame arena rather than a buffer it owns}. */
    public boolean isArenaBorrow() {
        return this.frameArena != null;
    }

    /** {@return whether this mesh's indices are the shared quad pattern rather than its own stream}. */
    public boolean usesSharedQuadIndex() {
        return this.sharedQuadIndexing;
    }
    /** The borrowed slice, or null in owning mode. Its release is what frees the slot for a later frame. */
    private VulkanFrameArena.Region frameRegion;
    private VulkanHostBuffer vertices;
    private VulkanHostBuffer indices;

    private Layout layout = Layout.positionTexLightColor();
    private long vertexBytes;
    private long indexBytes;
    private int vertexCount;
    private int indexCount;
    /**
     * Whether this mesh's indices are the shared quad pattern rather than bytes in its own index
     * stream (Stage 5 slice S5-0). Adopted by the first quad append to an empty mesh: the mesh
     * then writes no indices at all, {@link #indexBuffer()} answers the context's one shared
     * buffer, and {@link #indexCount} is derived as {@code (vertexCount / 4) * 6}. A streamed
     * (non-quad) append to such a mesh first materialises the pattern into the mesh's own stream
     * ({@link #facet$materializeSharedIndices()}), so a group that mixes topologies keeps the
     * exact index sequence the per-batch expansion used to produce.
     */
    private boolean sharedQuadIndexing;

    /**
     * The display list whose geometry this mesh holds, or -1 while it is an immediate batch's mesh.
     * <p>
     * This pair is the mesh's identity, and it is what the ownership rule is made of: the capture gives every compile of
     * a display list a generation, the mesh records the generation it was built from, and a mesh whose recorded
     * generation is no longer the list's current one is stale - it may not be drawn and its buffers may be released.
     * A re-used list id cannot inherit an older mesh because the generations are globally unique, never reused
     * (audit N02).
     */
    private int ownerList = -1;
    private int ownerGeneration;
    /** Whether the buffers were handed to the retire queue, so this mesh must no longer be drawn. */
    private boolean retired;
    /** Whether the buffers were freed, so a queued retire and a direct delete cannot free them twice. */
    private boolean destroyed;
    /** Whether the free happened on the teardown path, after a wait for device idle that succeeded. */
    private boolean releasedAfterIdle;

    /**
     * The model meshes the renderer committed, keyed the way its own table is.
     * <p>
     * This is a measurement, not a second ownership path: the renderer's table decides what is drawn, and this registry
     * exists so the invariant that table has to keep - one committed mesh per captured list, stamped with that list's
     * current generation - can be checked from outside it and reported. A mesh leaves the registry when it is retired
     * or deleted, which is exactly when it stops being drawable.
     */
    private static final it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap<VulkanDynamicMesh> COMMITTED =
            new it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap<VulkanDynamicMesh>();
    private static long modelBuilt;
    private static long modelRetired;
    private static long modelDestroyed;
    private static long modelDiscarded;
    private static long modelDirectDeleted;
    private static long modelIdleReleased;
    private static long stampedOverLive;
    private static int lifecycleLogged;

    public VulkanDynamicMesh(VulkanContext context) {
        if (context == null) {
            throw new IllegalArgumentException("context must not be null");
        }
        this.context = context;
        this.frameArena = null;
        this.frameRegion = null;
        // The first buffer is released if the second allocation fails (audit ownership gap). Without this, a mesh whose
        // index buffer could not be created leaks the vertex buffer it already made - and a mesh is created per display
        // list, so the leak scales with the model count rather than staying a one-off.
        VulkanHostBuffer vertexBuffer = null;
        try {
            vertexBuffer = new VulkanHostBuffer(context, INITIAL_VERTEX_BYTES,
                    org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
            this.vertices = vertexBuffer;
            this.indices = new VulkanHostBuffer(context, INITIAL_INDEX_BYTES,
                    org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_INDEX_BUFFER_BIT);
        } catch (RuntimeException | Error error) {
            if (vertexBuffer != null) {
                vertexBuffer.delete();
                this.vertices = null;
            }
            throw error;
        }
    }

    /**
     * A mesh that writes into the frame arena instead of allocating (OPT-05).
     * <p>
     * Nothing is allocated here: the buffers appear when the first bytes are written, and they belong to the arena's
     * slot, not to this mesh. The slot is not reset until the submission that reads this slice has completed and
     * {@link #delete()} has released it, which is the ownership rule the group's own lifetime already follows.
     */
    VulkanDynamicMesh(VulkanFrameArena arena, VulkanFrameArena.Region region) {
        if (arena == null || region == null) {
            throw new IllegalArgumentException("arena and region must not be null");
        }
        this.context = arena.context();
        this.frameArena = arena;
        this.frameRegion = region;
    }

    /** Starts a batch; anything previously written but not drawn is discarded. */
    public void begin(Layout layout) {
        if (layout == null) {
            throw new IllegalArgumentException("layout must not be null");
        }
        this.layout = layout;
        this.vertexBytes = 0L;
        this.indexBytes = 0L;
        this.vertexCount = 0;
        this.indexCount = 0;
        this.sharedQuadIndexing = false;
        this.sumPositions = false;
        this.summedVertices = 0;
        java.util.Arrays.fill(this.positionSums, 0.0);
    }

    /**
     * Whether the following quad appends add up the positions they write. The distance key of an ordered group needs
     * the centroid, and reading the vertices back for it is slow: they live in device memory the CPU reads uncached.
     */
    void facet$sumPositions(boolean sum) {
        this.sumPositions = sum;
    }

    /** {@return the x, y and z sums over every vertex of this mesh}, or null when an append did not add its own up */
    double[] facet$positionSums() {
        return this.vertexCount > 0 && this.summedVertices == this.vertexCount ? this.positionSums : null;
    }

    private boolean sumPositions;
    private int summedVertices;
    private final double[] positionSums = new double[3];

    /** Adds the positions of {@code count} vertices at {@code address} to {@code sums}, in vertex order. */
    private static void facet$addPositions(long address, int stride, int count, double[] sums) {
        double x = sums[0];
        double y = sums[1];
        double z = sums[2];
        for (int i = 0; i < count; i++) {
            long vertex = address + (long) i * stride;
            x += MemoryUtil.memGetFloat(vertex);
            y += MemoryUtil.memGetFloat(vertex + 4);
            z += MemoryUtil.memGetFloat(vertex + 8);
        }
        sums[0] = x;
        sums[1] = y;
        sums[2] = z;
    }

    public Layout layout() {
        return this.layout;
    }

    public boolean isEmpty() {
        return this.indexCount == 0 && this.vertexCount == 0;
    }

    public int vertexCount() {
        return this.vertexCount;
    }

    /** {@return the CPU-visible address of the first vertex}, for diagnostics only */
    public long vertexAddress() {
        return this.frameRegion != null ? this.frameRegion.vertexBaseAddress() : this.vertices.mappedAddress();
    }

    /**
     * {@return the address this mesh's indices are mapped at}, or 0 when it has none.
     * <p>
     * A shared-quad mesh answers 0: its indices live in the context's device-local shared buffer
     * and have no host address. Callers that copy a mesh's indices out (the model-instance pool)
     * only ever see streamed meshes - model geometry is built vertex by vertex through
     * {@link #index(int)} and never adopts the shared pattern.
     */
    public long indexAddress() {
        if (this.sharedQuadIndexing) {
            return 0L;
        }
        if (this.frameRegion != null) {
            return this.frameRegion.indexBaseAddress();
        }
        return this.indices == null ? 0L : this.indices.mappedAddress();
    }

    public int indexCount() {
        return this.indexCount;
    }

    public long vertexBuffer() {
        if (this.frameRegion != null) {
            return this.frameRegion.vertexBuffer();
        }
        return this.vertices == null ? 0L : this.vertices.buffer();
    }

    public long indexBuffer() {
        if (this.sharedQuadIndexing) {
            return this.context.sharedQuadIndexBuffer().buffer();
        }
        if (this.frameRegion != null) {
            return this.frameRegion.indexBuffer();
        }
        return this.indices == null ? 0L : this.indices.buffer();
    }

    /**
     * {@return the byte offset this mesh's vertices are bound at inside {@link #vertexBuffer()}}.
     * <p>
     * Zero for an owning mesh; a slice's offset for a borrow from the frame arena. The pipeline binds the buffer at
     * this offset and draws with {@code firstVertex = 0}, because the indices this mesh writes are already relative to
     * its own first vertex.
     */
    public long vertexBindOffset() {
        return this.frameRegion != null ? this.frameRegion.vertexByteOffset() : 0L;
    }

    /** {@return the byte offset this mesh's indices are bound at inside {@link #indexBuffer()}}. */
    public long indexBindOffset() {
        if (this.sharedQuadIndexing) {
            // The shared pattern is always addressed from its first quad; a mesh's place inside
            // it is carried by the draw's vertex offset, never by the binding.
            return 0L;
        }
        return this.frameRegion != null ? this.frameRegion.indexByteOffset() : 0L;
    }

    /**
     * Binds this mesh's vertex and index streams at their own offsets and records the batch.
     * <p>
     * The one place that knows the binding contract, so the arena's slice offsets cannot be forgotten by one pipeline
     * variant and not another. The caller has already bound the pipeline, the descriptor sets and the push constants,
     * and a {@code MemoryStack} frame is open, exactly as before.
     */
    public void bindAndDraw(VkCommandBuffer commandBuffer) {
        if (this.destroyed) {
            throw new IllegalStateException("a destroyed mesh cannot be drawn");
        }
        org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackGet();
        LongBuffer vertexBuffers = stack.longs(vertexBuffer());
        LongBuffer vertexOffsets = stack.longs(vertexBindOffset());
        org.lwjgl.vulkan.VK10.vkCmdBindVertexBuffers(commandBuffer, 0, vertexBuffers, vertexOffsets);
        org.lwjgl.vulkan.VK10.vkCmdBindIndexBuffer(commandBuffer, indexBuffer(), indexBindOffset(),
                org.lwjgl.vulkan.VK10.VK_INDEX_TYPE_UINT32);
        draw(commandBuffer);
    }

    /**
     * Records this mesh's draws with {@code firstInstance} set: the records-twin single-group form, where
     * the draw's record index rides the instance index (the particle family's fallback draw, Stage 5 S5-3).
     * The binds are the plain form of {@link #bindAndDraw(VkCommandBuffer)} - the mesh's own slice offsets,
     * so the slice base is in the binding, not the draw - and the shared-quad chunking matches
     * {@link #draw(VkCommandBuffer)}'s: one indexed draw per pattern chunk for a shared mesh, addressing
     * the pattern from its start with the chunk's first quad in the vertex offset, and one draw over the
     * mesh's own index stream otherwise.
     */
    public void bindAndDrawInstanced(VkCommandBuffer commandBuffer, int firstInstance) {
        if (this.destroyed) {
            throw new IllegalStateException("a destroyed mesh cannot be drawn");
        }
        if (this.indexCount == 0 || this.vertexCount == 0) {
            return;
        }
        if (SKIP_DRAW_CALLS || abSkipDraw) {
            return;
        }
        org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackGet();
        org.lwjgl.vulkan.VK10.vkCmdBindVertexBuffers(commandBuffer, 0,
                stack.longs(vertexBuffer()), stack.longs(vertexBindOffset()));
        org.lwjgl.vulkan.VK10.vkCmdBindIndexBuffer(commandBuffer, indexBuffer(), indexBindOffset(),
                org.lwjgl.vulkan.VK10.VK_INDEX_TYPE_UINT32);
        if (this.sharedQuadIndexing) {
            int totalQuads = this.vertexCount / SharedQuadIndex.VERTICES_PER_QUAD;
            for (int firstQuad = 0; firstQuad < totalQuads; firstQuad += SharedQuadIndex.MAX_QUADS) {
                int quads = Math.min(SharedQuadIndex.MAX_QUADS, totalQuads - firstQuad);
                org.lwjgl.vulkan.VK10.vkCmdDrawIndexed(commandBuffer,
                        quads * SharedQuadIndex.INDICES_PER_QUAD, 1, 0,
                        firstQuad * SharedQuadIndex.VERTICES_PER_QUAD, firstInstance);
                DrawCounters.noteIndexed();
            }
            return;
        }
        org.lwjgl.vulkan.VK10.vkCmdDrawIndexed(commandBuffer, this.indexCount, 1, 0, 0, firstInstance);
        DrawCounters.noteIndexed();
    }

    /** How many mesh binds use the offset-in-draw form (buffers bound once) and how many re-bind at a slice offset. */
    public static long DRAW_FORM_BINDS;
    public static long BIND_FORM_BINDS;

    /**
     * The flush-path form: consecutive groups borrowing from the same arena re-bind the same two buffers every
     * draw (~19 groups/frame each paying vkCmdBindVertexBuffers+vkCmdBindIndexBuffer, OPT-12). The four slots of
     * {@code bindCache} hold what the buffer actually has bound now: {vertexBuffer, indexBuffer, vertexBindOffset,
     * indexBindOffset}. A slice whose byte offset converts to vertex units ({@code offset % stride == 0}) is carried
     * in the draw call's vertexOffset/firstIndex instead - the buffers bind once at 0 and only the draw command is
     * emitted per group. A slice that does not convert binds at its own offset exactly as {@link #bindAndDraw} does,
     * and the cache then names that binding, so a mixed stream still dedups whatever repeats.
     */
    public void bindAndDraw(VkCommandBuffer commandBuffer, long[] bindCache) {
        if (this.destroyed) {
            throw new IllegalStateException("a destroyed mesh cannot be drawn");
        }
        long vb = vertexBuffer();
        long ib = indexBuffer();
        long vbo = vertexBindOffset();
        long ibo = indexBindOffset();
        int stride = this.layout.stride;
        // Index byte offsets are always 4-aligned (the arena aligns slices to 16 and indices are uint32), so the
        // firstIndex conversion below is lossless on every path.
        boolean drawForm = stride > 0 && (vbo == 0L || (vbo % stride) == 0L);
        // The stack view and the timing flag are only needed when a bind actually happens; taking them on every call put two
        // voluntary reads on the cached path, which is the one the flush takes for most groups.
        boolean timed = PacketCost.enabled();
        long bindStart = timed ? PacketCost.start() : 0L;
        if (drawForm) {
            DRAW_FORM_BINDS++;
            boolean bound = !(bindCache[0] != vb || bindCache[1] != ib || bindCache[2] != 0L || bindCache[3] != 0L);
            if (!bound) {
                org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackGet();
                org.lwjgl.vulkan.VK10.vkCmdBindVertexBuffers(commandBuffer, 0, stack.longs(vb), stack.longs(0L));
                org.lwjgl.vulkan.VK10.vkCmdBindIndexBuffer(commandBuffer, ib, 0L,
                        org.lwjgl.vulkan.VK10.VK_INDEX_TYPE_UINT32);
                bindCache[0] = vb;
                bindCache[1] = ib;
                bindCache[2] = 0L;
                bindCache[3] = 0L;
            }
            if (timed) PacketCost.noteBind(PacketCost.start() - bindStart);
            org.soutalab.facet.vulkan.DrawCounters.noteIndexed();
            long drawStart = timed ? PacketCost.start() : 0L;
            // The skip switch applies here as well: this is the path the immediate flush actually uses, so leaving it out
            // meant -Dfacet.debug.skipDrawCalls measured nothing on the one path that matters. With it, the difference
            // is the cost of the vkCmdDrawIndexed command itself.
            if (this.sharedQuadIndexing) {
                facet$drawSharedQuadChunks(commandBuffer, vbo == 0L ? 0 : (int) (vbo / stride));
            } else {
                drawRangeInternal(commandBuffer, (int) (ibo >>> 2), this.indexCount, vbo == 0L ? 0 : (int) (vbo / stride));
            }
            if (timed) {
                PacketCost.noteDraw(PacketCost.start() - drawStart);
                PacketCost.notePacket(bound);
            }
            return;
        }
        BIND_FORM_BINDS++;
        if (bindCache[0] != vb || bindCache[1] != ib || bindCache[2] != vbo || bindCache[3] != ibo) {
            org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackGet();
            org.lwjgl.vulkan.VK10.vkCmdBindVertexBuffers(commandBuffer, 0, stack.longs(vb), stack.longs(vbo));
            org.lwjgl.vulkan.VK10.vkCmdBindIndexBuffer(commandBuffer, ib, ibo,
                    org.lwjgl.vulkan.VK10.VK_INDEX_TYPE_UINT32);
            bindCache[0] = vb;
            bindCache[1] = ib;
            bindCache[2] = vbo;
            bindCache[3] = ibo;
        }
        draw(commandBuffer);
    }

    /**
     * Records a sub-range of this mesh - the shape a merged run needs, where several groups share one mesh and each run
     * draws only the vertices it contributed.
     * <p>
     * The buffers are bound the same way {@link #bindAndDraw(VkCommandBuffer, long[])} binds them: once at offset 0 when
     * the vertex offset converts to whole vertices, which is the case the frame arena's slice alignment guarantees for
     * every position-first layout. The range rides in the draw call's firstIndex and vertexOffset, so a run costs the
     * binding once and one command.
     */
    /**
     * Binds a pair of raw buffer handles at offset zero, for a run whose geometry lives in one shared arena rather than
     * in any one mesh. The commands of such a run carry their own firstIndex and vertexOffset into that arena.
     */
    public static void bindRawAtZero(VkCommandBuffer commandBuffer, long[] bindCache, long vb, long ib) {
        if (bindCache[0] != vb || bindCache[1] != ib || bindCache[2] != 0L || bindCache[3] != 0L) {
            org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackGet();
            org.lwjgl.vulkan.VK10.vkCmdBindVertexBuffers(commandBuffer, 0, stack.longs(vb), stack.longs(0L));
            org.lwjgl.vulkan.VK10.vkCmdBindIndexBuffer(commandBuffer, ib, 0L,
                    org.lwjgl.vulkan.VK10.VK_INDEX_TYPE_UINT32);
            bindCache[0] = vb;
            bindCache[1] = ib;
            bindCache[2] = 0L;
            bindCache[3] = 0L;
        }
    }

    /**
     * Binds this mesh's own streams at offset zero and nothing else.
     * <p>
     * The indirect run form needs the buffers bound but the offsets in the commands: every command of a run carries its
     * own firstIndex and vertexOffset, so the binding is one pair per run instead of one pair per draw.
     */
    public void bindAtZero(VkCommandBuffer commandBuffer, long[] bindCache) {
        if (this.destroyed) {
            throw new IllegalStateException("a destroyed mesh cannot be drawn");
        }
        long vb = vertexBuffer();
        long ib = indexBuffer();
        if (bindCache[0] != vb || bindCache[1] != ib || bindCache[2] != 0L || bindCache[3] != 0L) {
            org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackGet();
            org.lwjgl.vulkan.VK10.vkCmdBindVertexBuffers(commandBuffer, 0, stack.longs(vb), stack.longs(0L));
            org.lwjgl.vulkan.VK10.vkCmdBindIndexBuffer(commandBuffer, ib, 0L,
                    org.lwjgl.vulkan.VK10.VK_INDEX_TYPE_UINT32);
            bindCache[0] = vb;
            bindCache[1] = ib;
            bindCache[2] = 0L;
            bindCache[3] = 0L;
        }
    }

    /** The one place the indexed draw command is recorded, shared by the whole-mesh and the range forms. */
    private void drawRangeInternal(VkCommandBuffer commandBuffer, int firstIndex, int indexCount, int vertexOffset) {
        if (indexCount <= 0) {
            return;
        }
        if (SKIP_DRAW_CALLS || abSkipDraw) {
            return;
        }
        org.lwjgl.vulkan.VK10.vkCmdDrawIndexed(commandBuffer, indexCount, 1, firstIndex, vertexOffset, 0);
        DrawCounters.noteIndexed();
    }

    /**
     * Records the draws of a shared-quad mesh: one indexed draw per {@link SharedQuadIndex#MAX_QUADS}
     * chunk of the mesh's quads, each addressing the shared pattern from its start (firstIndex 0)
     * with the chunk's first quad carried in the vertex offset on top of {@code vertexOffset} (the
     * mesh's own slice base, in vertices). A mesh at or under the pattern's limit is a single
     * chunk, so this is also the ordinary shared-quad draw; the slicing exists only for the
     * extreme single batch past 65,536 quads, whose indices would run off the pattern's end.
     */
    private void facet$drawSharedQuadChunks(VkCommandBuffer commandBuffer, int vertexOffset) {
        int totalQuads = this.vertexCount / SharedQuadIndex.VERTICES_PER_QUAD;
        for (int firstQuad = 0; firstQuad < totalQuads; firstQuad += SharedQuadIndex.MAX_QUADS) {
            int quads = Math.min(SharedQuadIndex.MAX_QUADS, totalQuads - firstQuad);
            drawRangeInternal(commandBuffer, 0, quads * SharedQuadIndex.INDICES_PER_QUAD,
                    vertexOffset + firstQuad * SharedQuadIndex.VERTICES_PER_QUAD);
        }
    }

    public void bindAndDrawRange(VkCommandBuffer commandBuffer, long[] bindCache,
                                 int firstIndex, int indexCount, int vertexOffset) {
        if (this.destroyed) {
            throw new IllegalStateException("a destroyed mesh cannot be drawn");
        }
        if (indexCount <= 0) {
            return;
        }
        long vb = vertexBuffer();
        long ib = indexBuffer();
        if (bindCache[0] != vb || bindCache[1] != ib || bindCache[2] != 0L || bindCache[3] != 0L) {
            org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackGet();
            org.lwjgl.vulkan.VK10.vkCmdBindVertexBuffers(commandBuffer, 0, stack.longs(vb), stack.longs(0L));
            org.lwjgl.vulkan.VK10.vkCmdBindIndexBuffer(commandBuffer, ib, 0L,
                    org.lwjgl.vulkan.VK10.VK_INDEX_TYPE_UINT32);
            bindCache[0] = vb;
            bindCache[1] = ib;
            bindCache[2] = 0L;
            bindCache[3] = 0L;
        }
        drawRangeInternal(commandBuffer, firstIndex, indexCount, vertexOffset);
    }

    /** Appends a vertex and returns the index the caller should pass to {@link #index(int)}. */
    public int nextVertex() {
        long base = vertexWriteAddress(this.vertexBytes, this.layout.stride);
        // Attributes are only written by the put* calls, so the vertex is zeroed first: a caller that skips the
        // light or normal attribute then reads a defined value instead of the previous batch's bytes.
        MemoryUtil.memSet(base, 0, this.layout.stride);
        this.vertexBytes += this.layout.stride;
        sealFrameSlice();
        return this.vertexCount++;
    }

    /** Writes the position of the vertex most recently started by {@link #nextVertex()}. */
    public void putPosition(float x, float y, float z) {
        long base = currentVertex();
        MemoryUtil.memPutFloat(base, x);
        MemoryUtil.memPutFloat(base + 4, y);
        MemoryUtil.memPutFloat(base + 8, z);
    }

    /** Writes normalised texture coordinates as floats, the form {@code BufferBuilder} produces. */
    public void putUv(float u, float v) {
        requireAttribute(this.layout.uv, "uv");
        long base = currentVertex() + this.layout.uv;
        MemoryUtil.memPutFloat(base, u);
        MemoryUtil.memPutFloat(base + 4, v);
    }

    /** Writes a colour as four unsigned bytes, the form Minecraft's colour attribute uses. */
    public void putColor(int red, int green, int blue, int alpha) {
        requireAttribute(this.layout.color, "color");
        long base = currentVertex() + this.layout.color;
        MemoryUtil.memPutByte(base, (byte) red);
        MemoryUtil.memPutByte(base + 1, (byte) green);
        MemoryUtil.memPutByte(base + 2, (byte) blue);
        MemoryUtil.memPutByte(base + 3, (byte) alpha);
    }

    /** Writes the packed normal, four signed bytes in the range -127 to 127. */
    public void putNormal(float x, float y, float z) {
        requireAttribute(this.layout.normal, "normal");
        long base = currentVertex() + this.layout.normal;
        MemoryUtil.memPutByte(base, (byte) ((int) (x * 127.0f)));
        MemoryUtil.memPutByte(base + 1, (byte) ((int) (y * 127.0f)));
        MemoryUtil.memPutByte(base + 2, (byte) ((int) (z * 127.0f)));
        MemoryUtil.memPutByte(base + 3, (byte) 127);
    }

    /** Writes the light map coordinate as two unsigned shorts (block light, sky light), as vanilla packs it. */
    public void putLight(int blockLight, int skyLight) {
        requireAttribute(this.layout.light, "light");
        long base = currentVertex() + this.layout.light;
        MemoryUtil.memPutShort(base, (short) blockLight);
        MemoryUtil.memPutShort(base + 2, (short) skyLight);
    }

    /** Appends an index; the caller passes the value returned by {@link #nextVertex()}. */
    public void index(int value) {
        long address = indexWriteAddress(this.indexBytes, 4L);
        MemoryUtil.memPutInt(address, value);
        this.indexBytes += 4L;
        this.indexCount++;
        sealFrameSlice();
    }

    /**
     * Copies {@code count} vertices of {@code stride} bytes each from a native address and appends the
     * {@link TopologyIndexEmitter} expansion of {@code glMode} for them.
     * <p>
     * This is the path Minecraft's immediate batches take: their vertices already are in the layout a pipeline
     * expects, so a raw copy plus generated indices is both the fastest and the least error-prone translation - no
     * per-attribute decoding that could disagree with the format the mod used. The indices are written straight
     * into this mesh's index stream by the emitter; no Java array is materialised (Stage 5 slice S5-0, which
     * removed {@code VulkanImmediateDrawer.expandIndices} and its cache).
     * <p>
     * The bytes and the stride are copied unchanged, which is the alignment contract this path already had and keeps:
     * a group's slice starts on a 16-byte boundary, and every vertex inside it sits exactly where the caller's stride
     * puts it - the same offset it would have had in a buffer of its own. That is a different contract from
     * {@code VulkanArena}'s terrain allocation, whose size must be a multiple of the stride's own alignment unit
     * (BH-01, {@code alignUnit = lcm(4, stride)}), because terrain addresses are divided by the stride to get a base
     * vertex and this path never divides: it copies at the caller's stride and binds the buffer at the slice offset.
     *
     * @return {@code false} when the layout was refused (a stride this mesh cannot represent, or the mode expands
     * to no indices)
     */
    public boolean copyVerticesExpanded(long sourceAddress, int stride, int count, int glMode) {
        return copyVerticesExpanded(sourceAddress, stride, count, glMode, -1);
    }

    /**
     * {@link #copyVerticesExpanded} with the batch's alpha byte named: {@code alphaOffset} is
     * the offset of the alpha byte inside one source vertex (see
     * {@link VulkanImmediateFormats#alphaOffset(int)}), or -1 when the layout carries no
     * per-vertex alpha. For a line strip or loop the expansion then drops the fade-out segments
     * ({@link TopologyIndexEmitter#isFadeOutSegment}); a batch whose segments all fade out
     * expands to no indices and is refused, on the same terms as a mode that expands to none.
     */
    public boolean copyVerticesExpanded(long sourceAddress, int stride, int count, int glMode,
            int alphaOffset) {
        if (sourceAddress == 0L || count <= 0 || stride < 4 || stride > 256
                || TopologyIndexEmitter.indexCount(glMode, count) <= 0) {
            return false;
        }
        return facet$appendStreamed(sourceAddress, stride, count, glMode, null, alphaOffset);
    }

    /**
     * {@link #copyVerticesExpanded} plus a position transform applied while appending.
     * <p>
     * The caller guarantees the transform is an axis-aligned modelView - diagonal scale plus translation with every
     * off-axis element exactly zero - and the format carries no normal. For that shape {@code x' = sx*x + tx} is the
     * same single-precision product the vertex shader computes, the zero terms contributing nothing, so a vertex
     * transformed here is bit-identical to one the pipeline would have transformed. Anything with rotation would need
     * the inverse-transpose for normals anyway and can round differently in the last bit: it stays on the
     * matrix-keyed group rule rather than reaching this method.
     * <p>
     * The position is the first attribute in every layout this path sees (pos3f at offset 0), so the transform is a
     * per-vertex rewrite of the first three floats and nothing else moves.
     *
     * @return {@code false} on the same conditions {@link #copyVerticesExpanded} refuses, plus a missing matrix
     */
    public boolean copyVerticesTransformedExpanded(long sourceAddress, int stride, int count, int glMode,
            float[] modelView) {
        return copyVerticesTransformedExpanded(sourceAddress, stride, count, glMode, modelView, -1);
    }

    /**
     * {@link #copyVerticesTransformedExpanded} with the batch's alpha byte named, on the terms
     * of {@link #copyVerticesExpanded(long, int, int, int, int)}: the transform rewrites the
     * positions only, so the alpha is read from the source block exactly as the plain copy's is.
     */
    public boolean copyVerticesTransformedExpanded(long sourceAddress, int stride, int count, int glMode,
            float[] modelView, int alphaOffset) {
        if (modelView == null || modelView.length < 16) {
            return false;
        }
        if (sourceAddress == 0L || count <= 0 || stride < 12 || stride > 256
                || TopologyIndexEmitter.indexCount(glMode, count) <= 0) {
            // A stride under the position's own twelve bytes cannot carry the layout this method exists for.
            return false;
        }
        return facet$appendStreamed(sourceAddress, stride, count, glMode, modelView, alphaOffset);
    }

    /**
     * Copies {@code count} quad vertices ({@code count % 4 == 0}) and appends no indices at all when this mesh
     * can address the shared quad pattern: an empty mesh adopts shared indexing
     * ({@link #sharedQuadIndexing}), and a mesh already sharing keeps it. A mesh that already holds streamed
     * indices cannot switch schemes, so the pattern for this batch is written into its stream instead - the
     * sequence is the same either way, only its residence differs.
     *
     * @return {@code false} when the layout was refused (a stride this mesh cannot represent, or a vertex count
     * that is not a whole number of quads)
     */
    public boolean copyVerticesQuads(long sourceAddress, int stride, int count) {
        if (sourceAddress == 0L || count <= 0 || (count & 3) != 0 || stride < 4 || stride > 256) {
            return false;
        }
        return facet$appendQuads(sourceAddress, stride, count, null);
    }

    /** {@link #copyVerticesQuads} plus the position transform of {@link #copyVerticesTransformedExpanded}. */
    public boolean copyVerticesTransformedQuads(long sourceAddress, int stride, int count, float[] modelView) {
        if (modelView == null || modelView.length < 16) {
            return false;
        }
        if (sourceAddress == 0L || count <= 0 || (count & 3) != 0 || stride < 12 || stride > 256) {
            return false;
        }
        return facet$appendQuads(sourceAddress, stride, count, modelView);
    }

    /** The streamed append both {@code copyVertices*Expanded} forms share; {@code modelView} null means a plain copy. */
    private boolean facet$appendStreamed(long sourceAddress, int stride, int count, int glMode, float[] modelView,
            int alphaOffset) {
        if (this.sharedQuadIndexing && !facet$materializeSharedIndices()) {
            return false;
        }
        // The alpha-aware count is the classic one for every mode but the two line modes, and
        // for them it is the count with the fade-out segments removed - so the reservation, the
        // write and the bookkeeping below all move by the number of indices actually written.
        long alphaScanStart = AppendCensus.start();
        TopologyIndexEmitter.VertexAlpha alpha = alphaOffset >= 0
                ? TopologyIndexEmitter.nativeAlpha(sourceAddress, stride, alphaOffset) : null;
        if (alphaOffset >= 0) {
            AppendCensus.end(AppendCensus.APP_ALPHA_SCAN, alphaScanStart, count, (long) stride * count);
        }
        int indices = TopologyIndexEmitter.indexCount(glMode, count, alpha);
        if (indices <= 0) {
            // Every segment of a line strip/loop faded out: the batch expands to nothing, and
            // is refused here rather than appended as vertices no index names.
            return false;
        }
        int baseVertex = this.vertexCount;
        long addedVertices = (long) stride * count;
        long requiredVertices = this.vertexBytes + addedVertices;
        long requiredIndices = this.indexBytes + (long) indices * 4;
        boolean borrowed = this.frameRegion != null;
        long reserveStart = AppendCensus.start();
        long vertexTarget = vertexWriteAddress(this.vertexBytes, addedVertices, stride);
        long indexTarget = indexWriteAddress(this.indexBytes, (long) indices * 4);
        if (borrowed && this.frameRegion == null) {
            // Reserving the indices promoted this mesh to buffers it owns (the arena could not hold the group), and the
            // vertex address taken a moment ago was inside the slot that promotion abandoned: it is re-taken here, in
            // the buffers the mesh owns now.
            vertexTarget = vertexWriteAddress(this.vertexBytes, addedVertices, stride);
        }
        AppendCensus.end(AppendCensus.APP_RESERVE, reserveStart, count,
                addedVertices + (long) indices * 4);
        if (vertexTarget == 0L || indexTarget == 0L) {
            return false;
        }
        if (modelView != null) {
            facet$copyTransformedVertices(sourceAddress, vertexTarget, stride, count, modelView);
        } else if (sourceAddress != vertexTarget) {
            long copyStart = AppendCensus.start();
            MemoryUtil.memCopy(sourceAddress, vertexTarget, addedVertices);
            AppendCensus.end(AppendCensus.APP_COPY_PLAIN, copyStart, count, addedVertices);
        }
        long indexStart = AppendCensus.start();
        TopologyIndexEmitter.writeIndices(glMode, count, baseVertex, indexTarget, alpha);
        AppendCensus.end(AppendCensus.APP_INDEX, indexStart, count, (long) indices * 4);
        this.layout = Layout.positionOnly(stride);
        this.vertexBytes = requiredVertices;
        this.indexBytes = requiredIndices;
        this.vertexCount += count;
        this.indexCount += indices;
        sealFrameSlice();
        return true;
    }

    /** The quad append both {@code copyVertices*Quads} forms share; {@code modelView} null means a plain copy. */
    private boolean facet$appendQuads(long sourceAddress, int stride, int count, float[] modelView) {
        if (!this.sharedQuadIndexing && !(this.vertexCount == 0 && this.indexCount == 0)) {
            // The mesh already holds streamed indices, so this batch's pattern joins the stream
            // like any other expansion and the group keeps one continuous index sequence.
            return facet$appendStreamed(sourceAddress, stride, count, GL11.GL_QUADS, modelView, -1);
        }
        long addedVertices = (long) stride * count;
        long reserveStart = AppendCensus.start();
        long vertexTarget = vertexWriteAddress(this.vertexBytes, addedVertices, stride);
        AppendCensus.end(AppendCensus.APP_RESERVE, reserveStart, count, addedVertices);
        if (vertexTarget == 0L) {
            return false;
        }
        // A source that already is the target is device memory too, so its positions are not read here.
        double[] sums = this.sumPositions && this.summedVertices == this.vertexCount
                && sourceAddress != vertexTarget ? this.positionSums : null;
        if (modelView != null) {
            facet$copyTransformedVertices(sourceAddress, vertexTarget, stride, count, modelView, sums);
        } else if (sourceAddress != vertexTarget) {
            long copyStart = AppendCensus.start();
            MemoryUtil.memCopy(sourceAddress, vertexTarget, addedVertices);
            AppendCensus.end(AppendCensus.APP_COPY_PLAIN, copyStart, count, addedVertices);
            if (sums != null) {
                facet$addPositions(sourceAddress, stride, count, sums);
            }
        }
        if (sums != null) {
            this.summedVertices += count;
        }
        this.sharedQuadIndexing = true;
        this.layout = Layout.positionOnly(stride);
        this.vertexBytes += addedVertices;
        this.vertexCount += count;
        this.indexCount = (this.vertexCount / SharedQuadIndex.VERTICES_PER_QUAD)
                * SharedQuadIndex.INDICES_PER_QUAD;
        sealFrameSlice();
        return true;
    }

    /**
     * Turns a shared-quad mesh into a streamed one by writing the pattern for the vertices it already holds
     * into its own index stream. Called by the first streamed append to a shared mesh: the group's index
     * sequence is unchanged, only its residence moves, and the cost is paid once per mixed group rather
     * than per quad batch.
     *
     * @return {@code false} when the mesh's index stream could not take the pattern (the append is refused
     * with the mesh still in shared mode)
     */
    private boolean facet$materializeSharedIndices() {
        long indexTarget = indexWriteAddress(0L, (long) this.indexCount * 4L);
        if (indexTarget == 0L) {
            return false;
        }
        long indexStart = AppendCensus.start();
        TopologyIndexEmitter.writeIndices(GL11.GL_QUADS, this.vertexCount, 0, indexTarget);
        AppendCensus.end(AppendCensus.APP_INDEX, indexStart, this.vertexCount,
                (long) this.indexCount * 4L);
        this.indexBytes = (long) this.indexCount * 4L;
        this.sharedQuadIndexing = false;
        sealFrameSlice();
        return true;
    }

    /**
     * Copies {@code count} vertices from {@code sourceAddress} to {@code vertexTarget} with the modelView
     * transform applied to each position while copying - the vertex half the transformed appends share.
     * <p>
     * The transform runs inside the copy rather than as a second pass: the position is read from the source and the
     * attributes after it are copied verbatim. The full 3x3 is applied, not just its diagonal: a rotated model view
     * used to be refused by the caller (its off-axis terms would have been dropped here, and the textured family's
     * shader applies no model view at all, so the whole transform would vanish). The title screen's panorama is
     * exactly that shape - sixty-four tiles rotated and offset - so the product has to be complete.
     */
    static void facet$copyTransformedVertices(long sourceAddress, long vertexTarget, int stride, int count,
            float[] modelView) {
        facet$copyTransformedVertices(sourceAddress, vertexTarget, stride, count, modelView, null);
    }

    /** As above, and adds the written positions to {@code sums} unless it is null. */
    static void facet$copyTransformedVertices(long sourceAddress, long vertexTarget, int stride, int count,
            float[] modelView, double[] sums) {
        long censusStart = AppendCensus.start();
        long addedVertices = (long) stride * count;
        float m00 = modelView[0], m01 = modelView[4], m02 = modelView[8], tx = modelView[12];
        float m10 = modelView[1], m11 = modelView[5], m12 = modelView[9], ty = modelView[13];
        float m20 = modelView[2], m21 = modelView[6], m22 = modelView[10], tz = modelView[14];
        boolean identity = m00 == 1.0f && m11 == 1.0f && m22 == 1.0f
                && m01 == 0.0f && m02 == 0.0f && m10 == 0.0f && m12 == 0.0f && m20 == 0.0f && m21 == 0.0f
                && tx == 0.0f && ty == 0.0f && tz == 0.0f
                && modelView[3] == 0.0f && modelView[7] == 0.0f && modelView[11] == 0.0f && modelView[15] == 1.0f;
        boolean axisAligned = m01 == 0.0f && m02 == 0.0f && m10 == 0.0f && m12 == 0.0f && m20 == 0.0f && m21 == 0.0f;
        if (identity) {
            // The dominant pre-transformed case: GUI text rides this path on an identity modelView, where the
            // per-vertex multiply-add produced x*1+0 verbatim - the same bytes a straight copy writes, at a tenth of
            // the cost (10.5% of the F3 leg's warm samples were this loop on identity quads).
            MemoryUtil.memCopy(sourceAddress, vertexTarget, addedVertices);
            if (sums != null) {
                facet$addPositions(sourceAddress, stride, count, sums);
            }
        } else {
            // Stage each chunk in cached memory, transform it there, and bulk-copy it into the target.
            // The target is host-visible device memory (the memory profile prefers DEVICE_LOCAL |
            // HOST_VISIBLE), where scattered per-float writes are uncached and slow: on the title screen
            // (RTX 4080, 3840x2160, issue #1561) this loop took 55% of the client thread's JFR samples,
            // ahead of window recording itself, because every font/GUI batch's positions were rewritten
            // float by float into the mapped arena. The staged form writes the target only through
            // sequential bulk copies; the float arithmetic is unchanged, so the bytes are identical.
            // Chunking bounds the scratch whatever the batch size, and staging also keeps a source
            // that aliases the target correct.
            long stage = facet$transformStage();
            int chunkVertices = Math.max(1, TRANSFORM_STAGE_BYTES / stride);
            for (int offset = 0; offset < count; offset += chunkVertices) {
                int chunk = Math.min(chunkVertices, count - offset);
                long chunkBytes = (long) chunk * stride;
                MemoryUtil.memCopy(sourceAddress + (long) offset * stride, stage, chunkBytes);
                if (axisAligned) {
                    // The common case, kept as its own loop: a diagonal product is three multiply-adds
                    // and it is what GUI draws and the HUD use, so it should not pay for the off-axis
                    // terms it does not have. A component the matrix leaves alone (scale 1, no
                    // translation) already holds its final bytes from the bulk copy, so it is neither
                    // read nor rewritten.
                    boolean writeX = m00 != 1.0f || tx != 0.0f;
                    boolean writeY = m11 != 1.0f || ty != 0.0f;
                    boolean writeZ = m22 != 1.0f || tz != 0.0f;
                    for (int i = 0; i < chunk; i++) {
                        long vertex = stage + (long) i * stride;
                        if (writeX) {
                            MemoryUtil.memPutFloat(vertex, m00 * MemoryUtil.memGetFloat(vertex) + tx);
                        }
                        if (writeY) {
                            MemoryUtil.memPutFloat(vertex + 4, m11 * MemoryUtil.memGetFloat(vertex + 4) + ty);
                        }
                        if (writeZ) {
                            MemoryUtil.memPutFloat(vertex + 8, m22 * MemoryUtil.memGetFloat(vertex + 8) + tz);
                        }
                    }
                } else {
                    for (int i = 0; i < chunk; i++) {
                        long vertex = stage + (long) i * stride;
                        float x = MemoryUtil.memGetFloat(vertex);
                        float y = MemoryUtil.memGetFloat(vertex + 4);
                        float z = MemoryUtil.memGetFloat(vertex + 8);
                        MemoryUtil.memPutFloat(vertex, (m00 * x) + (m01 * y) + (m02 * z) + tx);
                        MemoryUtil.memPutFloat(vertex + 4, (m10 * x) + (m11 * y) + (m12 * z) + ty);
                        MemoryUtil.memPutFloat(vertex + 8, (m20 * x) + (m21 * y) + (m22 * z) + tz);
                    }
                }
                if (sums != null) {
                    facet$addPositions(stage, stride, chunk, sums);
                }
                MemoryUtil.memCopy(stage, vertexTarget + (long) offset * stride, chunkBytes);
            }
        }
        AppendCensus.endXform(censusStart, count, addedVertices, identity);
    }

    /** Bytes of cached scratch {@link #facet$copyTransformedVertices} stages one chunk through. */
    private static final int TRANSFORM_STAGE_BYTES = 256 * 1024;

    /**
     * The transform staging scratch, allocated once and kept for the process: this class is
     * render-thread only (see the class documentation), so one shared stage needs no locking.
     */
    private static long transformStageAddress;

    private static long facet$transformStage() {
        long stage = transformStageAddress;
        if (stage == 0L) {
            stage = MemoryUtil.memAddress(MemoryUtil.memAlloc(TRANSFORM_STAGE_BYTES));
            transformStageAddress = stage;
        }
        return stage;
    }

    /**
     * Whether the draw call itself is skipped: {@code -Dfacet.debug.skipDrawCalls=true}, off by default.
     * <p>
     * A measurement switch, not a mode: it keeps every bind, push and state change and drops only
     * {@code vkCmdDrawIndexed}, so the difference against a normal leg is the cost of the draw call itself. The
     * picture is wrong by construction and no leg with it on is evidence of anything but timing.
     */
    private static final boolean SKIP_DRAW_CALLS = DebugProps.bool("facet.debug.skipDrawCalls");

    /** Set by the backend's parity A/B ({@code -Dfacet.debug.abParity=skipDraw}) so one arm skips the call. */
    public static boolean abSkipDraw;

    /**
     * Issues the batch with 32-bit indices and no vertex offset. The caller binds the pipeline, the descriptor sets
     * and the vertex buffer first, exactly as the terrain path does.
     */
    public void draw(VkCommandBuffer commandBuffer) {
        if (this.indexCount == 0 || this.vertexCount == 0) {
            return;
        }
        if (SKIP_DRAW_CALLS || abSkipDraw) {
            return;
        }
        if (this.sharedQuadIndexing) {
            facet$drawSharedQuadChunks(commandBuffer, 0);
            return;
        }
        org.lwjgl.vulkan.VK10.vkCmdDrawIndexed(commandBuffer, this.indexCount, 1, 0, 0, 0);
        DrawCounters.noteIndexed();
    }

    public void delete() {
        if (this.destroyed) {
            return;
        }
        this.destroyed = true;
        if (this.ownerList > 0) {
            facet$released(this, this.retired);
        }
        if (this.frameRegion != null) {
            // The slice belongs to a frame arena slot, and this is the moment the group stops needing it: the slot may
            // be reset once its submission has also completed (VulkanFrameArena.beginFrame). Idempotent in the arena,
            // because several drop paths delete the same mesh.
            this.frameRegion.release();
            this.frameRegion = null;
        }
        if (this.vertices != null) {
            this.vertices.delete();
            this.vertices = null;
        }
        if (this.indices != null) {
            this.indices.delete();
            this.indices = null;
        }
    }

    // ------------------------------------------------------------------ writing, in either mode

    /**
     * The stride {@link #sliceAlignment} was computed for, or {@code -1} before the first ask.
     * <p>
     * Keyed on the stride rather than invalidated at every {@code layout} assignment: the field is written in four
     * places (the initialiser, {@link #begin}, and the two append cores that pin
     * {@code Layout.positionOnly(stride)}), and a cache that has to be told about each of them is a cache that will
     * one day be stale. Comparing the stride is one int compare and cannot be.
     */
    private int sliceAlignmentStride = -1;

    /** The slice-start alignment for {@link #sliceAlignmentStride}; see {@link #facet$sliceAlignment(int)}. */
    private long sliceAlignment = 16L;

    /**
     * {@return the alignment a slice start must satisfy for the current layout}.
     * <p>
     * The slice start is what the draw call binds at, so it is aligned to the layout's own stride as well as to the
     * 4-byte attribute rule: a start that is a whole number of vertices lets the cheap draw form carry the offset in
     * the command instead of re-binding the buffer per group. The value is {@code lcm(16, stride)}, which is
     * {@code 16 / gcd(16, stride) * stride}.
     * <p>
     * It used to be computed inline in {@link #vertexWriteAddress} on every append - a Euclid loop of two long
     * remainders, ~20-30 ns, on each of the ~220 offers a frame. The answer depends only on the stride, which changes
     * when the mesh is re-begun for another layout and at no other time, so it is computed once per stride here.
     */
    private long facet$sliceAlignment(int stride) {
        if (stride == this.sliceAlignmentStride) {
            return this.sliceAlignment;
        }
        long alignment = facet$sliceAlignmentFor(stride);
        this.sliceAlignmentStride = stride;
        this.sliceAlignment = alignment;
        return alignment;
    }

    /**
     * {@return {@code lcm(16, stride)}, or 16 when the stride says nothing}.
     * <p>
     * The pure half of {@link #facet$sliceAlignment(int)}, package-private and static so the rule is pinned without a
     * device: the cases that matter are the strides the immediate layouts actually use (12, 20, 24, 28, 32, 36) and
     * the degenerate ones (0, negative, 16 itself).
     */
    static long facet$sliceAlignmentFor(int stride) {
        if (stride <= 0) {
            return 16L;
        }
        int tz = Integer.numberOfTrailingZeros(stride);
        return tz >= 4 ? (long) stride : ((long) stride) << (4 - tz);
    }

    /**
     * {@return the address {@code length} bytes are written at, {@code byteOffset} into the vertex stream}.
     * <p>
     * In arena mode a reservation that does not fit promotes this mesh to buffers it owns
     * ({@link #facet$promoteFromArena()}), which is the bounded fallback OPT-05 asks for: the group is still drawn,
     * it just pays for its own allocation like every group used to.
     */
    private long vertexWriteAddress(long byteOffset, long length) {
        return vertexWriteAddress(byteOffset, length, this.layout == null ? 0 : this.layout.stride);
    }

    private long vertexWriteAddress(long byteOffset, long length, int stride) {
        if (this.frameRegion != null) {
            // The slice start is what the draw call binds at, so it is aligned to the layout's own stride as well as to
            // the 4-byte attribute rule: a start that is a whole number of vertices lets the cheap draw form carry the
            // offset in the command instead of re-binding the buffer per group.
            long address = this.frameRegion.vertexAddressAt(byteOffset, length, facet$sliceAlignment(stride));
            if (address != 0L) {
                return address;
            }
            facet$promoteFromArena();
        }
        long required = byteOffset + length;
        if (required > this.vertices.size()) {
            this.vertices.ensureCapacity(Math.max(required, this.vertices.size() * 2L));
        }
        return this.vertices.mappedAddress() + byteOffset;
    }

    /** The index half of {@link #vertexWriteAddress(long, long)}. */
    private long indexWriteAddress(long byteOffset, long length) {
        if (this.frameRegion != null) {
            long address = this.frameRegion.indexAddressAt(byteOffset, length);
            if (address != 0L) {
                return address;
            }
            facet$promoteFromArena();
        }
        long required = byteOffset + length;
        if (required > this.indices.size()) {
            this.indices.ensureCapacity(Math.max(required, this.indices.size() * 2L));
        }
        return this.indices.mappedAddress() + byteOffset;
    }

    /**
     * Moves what this mesh has written out of the frame arena and into buffers of its own.
     * <p>
     * The arena refused the group (a single group larger than the slot's cap), so the choice is between an owned pair
     * of buffers and dropping the draw. The bytes already written are copied, the reservation is given back to the
     * slot, and every later write goes down the owning path - the same path a model mesh or the UI mesh uses, so the
     * picture is unchanged and only the allocation returns for this one group.
     * <p>
     * A failure to allocate the second buffer releases the first and rethrows, exactly as the owning constructor does.
     */
    private void facet$promoteFromArena() {
        long vertexBytesWritten = this.vertexBytes;
        long indexBytesWritten = this.indexBytes;
        VulkanHostBuffer newVertices = null;
        try {
            newVertices = new VulkanHostBuffer(this.context,
                    Math.max(INITIAL_VERTEX_BYTES, vertexBytesWritten * 2L + 4L),
                    org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
            VulkanHostBuffer newIndices = new VulkanHostBuffer(this.context,
                    Math.max(INITIAL_INDEX_BYTES, indexBytesWritten * 2L + 4L),
                    org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_INDEX_BUFFER_BIT);
            long vertexSource = this.frameRegion.vertexBaseAddress();
            if (vertexBytesWritten > 0L && vertexSource != 0L) {
                MemoryUtil.memCopy(vertexSource, newVertices.mappedAddress(), vertexBytesWritten);
            }
            long indexSource = this.frameRegion.indexBaseAddress();
            if (indexBytesWritten > 0L && indexSource != 0L) {
                MemoryUtil.memCopy(indexSource, newIndices.mappedAddress(), indexBytesWritten);
            }
            this.frameRegion.abandon();
            this.frameRegion = null;
            this.vertices = newVertices;
            this.indices = newIndices;
            if (this.frameArena != null) {
                this.frameArena.notePromotion();
            }
        } catch (RuntimeException | Error error) {
            if (newVertices != null) {
                newVertices.delete();
            }
            throw error;
        }
    }

    /** Marks this mesh's slice as held by the group, so the slot cannot be reset while the group can still be drawn. */
    private void sealFrameSlice() {
        if (this.frameRegion != null) {
            this.frameRegion.seal();
        }
    }

    /**
     * Stamps this mesh as the geometry of one display list's compile generation (audit N02).
     * <p>
     * The renderer calls this once, after a mesh has been built from a {@code VulkanModelQuadCapture.Snapshot} and
     * before it is put in the table that draws it. The stamp is the mesh's whole identity: {@link #ownerGeneration()}
     * against {@code VulkanModelQuadCapture.generationOf(listId)} tells the renderer whether the mesh is still the
     * list's current geometry, so a list that was recompiled, deleted or whose id came back is rebuilt while every
     * unchanged list keeps its mesh instead of being rebuilt with it.
     *
     * @param listId     the display list the geometry was captured from; must be positive
     * @param generation that list's compile generation at capture time; must be positive
     * @throws IllegalArgumentException when either identity is missing
     * @throws IllegalStateException    when this mesh has already been destroyed
     */
    public void stamp(int listId, int generation) {
        if (listId <= 0 || generation <= 0) {
            throw new IllegalArgumentException(
                    "a model mesh needs a display list and a generation, got " + listId + "/" + generation);
        }
        if (this.destroyed) {
            throw new IllegalStateException("a destroyed mesh cannot be stamped as list " + listId);
        }
        boolean first = this.ownerList < 0;
        this.ownerList = listId;
        this.ownerGeneration = generation;
        facet$committed(this, listId, generation, first);
    }

    /** {@return the display list this mesh was built from, or -1 while it is an immediate batch's mesh}. */
    public int ownerList() {
        return this.ownerList;
    }

    /** {@return the compile generation this mesh was built from, or 0 when it was never stamped}. */
    public int ownerGeneration() {
        return this.ownerGeneration;
    }

    /**
     * {@return whether this mesh is the geometry of that list's current compile and still usable}.
     * <p>
     * The renderer's rebuild test is this one call: a mesh that answers true is reused exactly as it is, and every other
     * answer - a different generation, a different list, a retired mesh - means rebuild.
     */
    public boolean matches(int listId, int generation) {
        return this.ownerList == listId && this.ownerGeneration == generation
                && !this.retired && !this.destroyed;
    }

    /** {@return whether the buffers were handed to the retire queue and must no longer be drawn}. */
    public boolean retired() {
        return this.retired;
    }

    /**
     * Releases this mesh's buffers after the GPU work that used them has completed.
     * <p>
     * The renderer's own contract is used rather than a direct free: {@code VulkanRetireQueue} is drained only after a
     * wait that succeeded (audit S12), so a command buffer recorded in an earlier frame - which still names these vertex
     * and index buffers - has finished by the time they are destroyed. The caller removes the mesh from whatever table
     * draws it in the same frame: after this call it is not usable any more, and it will never be reused even if the
     * same list id is compiled again, because the id's generation has moved on.
     * <p>
     * Destruction waits for <em>two</em> successful waits, not one. A model mesh is referenced by the immediate batch
     * queue when the native model draw is on ({@code ImmediateGroup.meshBorrowed}), and a group can outlive the frame
     * it was queued in when a submission was abandoned; the first drain only re-queues, and the second - one whole
     * frame and one more completed submission later - frees. The cost is one frame of extra host memory per retired
     * mesh, and it removes the window in which a group could be recorded against buffers that were already gone.
     * <p>
     * Retiring twice does nothing; deleting a retired mesh is what the queue will do, and {@link #delete()} is
     * idempotent.
     */
    public void retire() {
        if (this.retired || this.destroyed) {
            return;
        }
        this.retired = true;
        if (this.ownerList > 0) {
            facet$uncommitted(this);
        }
        VulkanRetireQueue.retire(this.context.device().address(), this::facet$awaitSecondWait);
    }

    /** First drain: the device is idle, so one more frame of references can still be retired safely. */
    private void facet$awaitSecondWait() {
        VulkanRetireQueue.retire(this.context.device().address(), this::delete);
    }

    /**
     * Frees a committed mesh immediately, which is only legal right after a wait for device idle has succeeded.
     * <p>
     * This is the backend's teardown form: {@code settleGpu} has already completed the last submission and nothing more
     * will be recorded, so queueing the destruction would only leave the buffers alive past the device they belong to.
     * It is deliberately not {@link #delete()} called directly, so the count of meshes destroyed without a retirement
     * keeps meaning "freed while the GPU may still have been reading", which stays at zero (audit N02, N12's rule).
     */
    public void releaseAfterIdle() {
        this.releasedAfterIdle = true;
        delete();
    }

    /** {@return whether this mesh was destroyed on the teardown path, after a wait that succeeded}. */
    public boolean releasedAfterIdle() {
        return this.releasedAfterIdle;
    }

    /**
     * Frees a mesh that was built but never committed to the renderer's table, which is a partial build's leftovers.
     * <p>
     * Separate from {@link #delete()} only so the count of buffers a failed build created and released is a number the
     * acceptance can read. A build that throws must leave the previous table intact and free what it created; this is
     * the freeing half of that rule.
     */
    public void discard() {
        if (this.ownerList <= 0) {
            facet$noteDiscarded();
        }
        delete();
    }

    private static synchronized void facet$noteDiscarded() {
        modelDiscarded++;
    }

    /** {@return how many model meshes were stamped, which is one per successful mesh build}. */
    public static synchronized long built() {
        return modelBuilt;
    }

    /** {@return how many model meshes were handed to the retire queue}. */
    public static synchronized long retiredCount() {
        return modelRetired;
    }

    /** {@return how many model meshes have actually had their buffers freed}. */
    public static synchronized long destroyed() {
        return modelDestroyed;
    }

    /** {@return model meshes whose buffers exist, which is the live old-buffer count the acceptance asks for}. */
    public static synchronized long live() {
        return modelBuilt - modelDestroyed;
    }

    /**
     * {@return model meshes retired but not yet destroyed, waiting for a wait that succeeded}.
     * <p>
     * Every destruction is one of three kinds and the arithmetic has to subtract all of them from the retirements:
     * a queued retirement that ran, a direct free (which the renderer does not do and {@link #directDeletes()} counts),
     * and a teardown release after a wait that succeeded. Without the third the count went negative on the world-switch
     * run, where the backend's teardown released both meshes that were never retired.
     */
    public static synchronized long pendingRetirement() {
        return modelRetired - modelDestroyed + modelDirectDeleted + modelIdleReleased;
    }

    /** {@return how many committed meshes were destroyed without being retired first, which should stay zero}. */
    public static synchronized long directDeletes() {
        return modelDirectDeleted;
    }

    /** {@return how many meshes the backend released at teardown, after a wait for device idle that succeeded}. */
    public static synchronized long idleReleased() {
        return modelIdleReleased;
    }

    /** {@return how many never-committed meshes a failed build created and released}. */
    public static synchronized long discarded() {
        return modelDiscarded;
    }

    /**
     * {@return how many stamps found a live mesh still registered for their list and retired it themselves}.
     * <p>
     * The renderer's commit retires the superseded meshes in the same call, so this is zero when that order is kept and
     * one per rebuild when the stamp runs first - a measurement of the commit order, not a leak, because the stamp's
     * net frees it either way.
     */
    public static synchronized long stampedOverLive() {
        return stampedOverLive;
    }

    /** {@return the committed model meshes, the same set the renderer's own table holds}. */
    public static synchronized int committed() {
        return COMMITTED.size();
    }

    /** {@return the model-mesh lifetime counters and the derived live buffer count, for the run summary}. */
    public static synchronized String describeModel() {
        long live = modelBuilt - modelDestroyed;
        return "modelMeshBuilt=" + modelBuilt + " modelMeshRetired=" + modelRetired
                + " modelMeshDestroyed=" + modelDestroyed + " modelMeshDiscarded=" + modelDiscarded
                + " modelMeshDirectDeleted=" + modelDirectDeleted + " modelMeshIdleReleased=" + modelIdleReleased
                + " modelMeshStampedOverLive=" + stampedOverLive
                + " modelMeshLive=" + live + " modelBuffersLive=" + (live * 2L)
                + " modelMeshPendingRetire=" + (modelRetired - modelDestroyed + modelDirectDeleted + modelIdleReleased)
                + " modelMeshCommitted=" + COMMITTED.size();
    }

    /**
     * {@return one committed model mesh's identity and geometry, so an acceptance step can read the list it changed}.
     * <p>
     * The counts are the mesh's own: four vertices and six indices per captured quad. A recompiled list whose mesh
     * still held the previous compile's quads would show more, and a re-used id that inherited the deleted list's mesh
     * would show the old numbers and an old generation.
     *
     * @param listId the display list to describe
     * @return the description, or {@code "list=... committed=false"} when no mesh is committed for it
     */
    public static synchronized String describeMesh(int listId) {
        VulkanDynamicMesh mesh = COMMITTED.get(listId);
        int captureGeneration = VulkanModelQuadCapture.generationOf(listId);
        int quads = VulkanModelQuadCapture.quadsForList(listId);
        if (mesh == null) {
            return "list=" + listId + " committed=false captureGeneration=" + captureGeneration
                    + " captureQuads=" + quads;
        }
        boolean ok = mesh.ownerGeneration == captureGeneration && mesh.vertexCount() == quads * 4
                && mesh.indexCount() == quads * 6 && mesh.vertexCount() % 4 == 0 && mesh.indexCount() % 6 == 0;
        return "list=" + listId + " committed=true meshGeneration=" + mesh.ownerGeneration
                + " captureGeneration=" + captureGeneration + " captureQuads=" + quads
                + " meshVertices=" + mesh.vertexCount() + " meshIndices=" + mesh.indexCount()
                + (ok ? " ok" : " MISMATCH");
    }

    /**
     * {@return the ownership invariant of the committed model meshes, so a run can be judged without reading the
     * renderer's private table}.
     * <p>
     * Three facts per list, all of them failing loudly rather than silently: <b>stale</b> - a committed mesh whose
     * generation is no longer its list's, which means the renderer would draw old geometry after a recompile, a delete
     * or a re-used id; <b>unmeshed</b> - a list that holds captured quads but no committed mesh, which means geometry
     * the renderer cannot draw; and <b>geometry mismatches</b> - a committed mesh whose vertex and index counts are not
     * the four vertices and six indices per captured quad the contract fixes, which is what says a recompiled list's
     * mesh really holds the new geometry rather than the old one with more quads appended.
     * <p>
     * The render thread and this check hold no lock across the renderer's own table, so a list compiled in the very
     * frame the check runs can read as unmeshed for that one frame; the caller verifies a frame after its change.
     */
    public static synchronized String verifyModelMeshes() {
        StringBuilder stale = new StringBuilder();
        StringBuilder unmeshed = new StringBuilder();
        StringBuilder mismatched = new StringBuilder();
        int consistent = 0;
        for (it.unimi.dsi.fastutil.ints.Int2ObjectMap.Entry<VulkanDynamicMesh> entry
                : COMMITTED.int2ObjectEntrySet()) {
            int listId = entry.getIntKey();
            VulkanDynamicMesh mesh = entry.getValue();
            int generation = VulkanModelQuadCapture.generationOf(listId);
            if (generation != mesh.ownerGeneration) {
                if (stale.length() > 0) {
                    stale.append(' ');
                }
                stale.append(listId).append(":meshGeneration=").append(mesh.ownerGeneration)
                        .append(" captureGeneration=").append(generation);
                continue;
            }
            consistent++;
            int quads = VulkanModelQuadCapture.quadsForList(listId);
            if (mesh.vertexCount() != quads * 4 || mesh.indexCount() != quads * 6) {
                if (mismatched.length() > 0) {
                    mismatched.append(' ');
                }
                mismatched.append(listId).append(":quads=").append(quads).append(" meshVertices=")
                        .append(mesh.vertexCount()).append(" meshIndices=").append(mesh.indexCount());
            }
        }
        for (int listId : VulkanModelQuadCapture.listIds()) {
            int quads = VulkanModelQuadCapture.quadsForList(listId);
            if (quads > 0 && !COMMITTED.containsKey(listId)) {
                if (unmeshed.length() > 0) {
                    unmeshed.append(' ');
                }
                unmeshed.append(listId).append(':').append(quads).append("quads");
            }
        }
        return "committed=" + COMMITTED.size() + " consistent=" + consistent
                + " stale=" + (stale.length() == 0 ? "none" : stale.toString())
                + " unmeshed=" + (unmeshed.length() == 0 ? "none" : unmeshed.toString())
                + " geometryMismatches=" + (mismatched.length() == 0 ? "none" : mismatched.toString());
    }

    /**
     * Adds one mesh to the registry and prints one bounded lifecycle line.
     * <p>
     * One list has one committed mesh, and registering a new one for a list whose previous mesh is still live ends the
     * previous mesh's ownership here rather than leaving it allocated with nothing left to free it: that is exactly the
     * "rebuild replaces the table and the old mesh leaks" state the audit found (N02). The renderer's own commit retires
     * the superseded meshes in the same call, so this net should never be needed; when it is, it says so and counts
     * itself, because a silent absorption is how a leak becomes invisible.
     */
    private static synchronized void facet$committed(VulkanDynamicMesh mesh, int listId, int generation,
            boolean counted) {
        VulkanDynamicMesh previous = COMMITTED.put(listId, mesh);
        if (previous != null && previous != mesh && !previous.retired && !previous.destroyed) {
            stampedOverLive++;
            System.out.println("[Facet] FACET_MODEL_MESH_DISPLACED list=" + listId + " oldGeneration="
                    + previous.ownerGeneration() + " newGeneration=" + generation
                    + " - the previous mesh was still registered, so the stamp retired it");
            previous.retire();
        }
        if (counted) {
            modelBuilt++;
        }
        facet$lifecycle("built", listId, generation);
    }

    /** Takes one mesh out of the registry and counts the retirement. */
    private static synchronized void facet$uncommitted(VulkanDynamicMesh mesh) {
        modelRetired++;
        if (COMMITTED.get(mesh.ownerList) == mesh) {
            COMMITTED.remove(mesh.ownerList);
        }
        facet$lifecycle("retired", mesh.ownerList, mesh.ownerGeneration);
    }

    /** Finishes a mesh's ownership: the registry and the counters see one destruction per mesh, never two. */
    private static synchronized void facet$released(VulkanDynamicMesh mesh, boolean wasRetired) {
        modelDestroyed++;
        if (mesh.releasedAfterIdle) {
            // The teardown path: the caller waited for the device itself, so this is neither a retirement that ran nor
            // a free without a completed wait. Counted under its own name so the pending count stays exact.
            modelIdleReleased++;
        } else if (!wasRetired) {
            // Destroyed without being retired and without a completed wait: never the renderer's path (it retires, so
            // the GPU is finished first), but counted rather than hidden, because a direct free of a mesh the GPU may
            // still read is a defect. The teardown form sets releasedAfterIdle and is not counted here.
            modelDirectDeleted++;
        }
        if (COMMITTED.get(mesh.ownerList) == mesh) {
            COMMITTED.remove(mesh.ownerList);
        }
        facet$lifecycle("destroyed", mesh.ownerList, mesh.ownerGeneration);
    }

    private static synchronized void facet$lifecycle(String event, int listId, int generation) {
        lifecycleLogged++;
        if (lifecycleLogged > LIFECYCLE_LOG_LIMIT && lifecycleLogged % 100 != 0) {
            return;
        }
        // Bounded first lines stay; periodic repeats are opt-in (PeriodicLog, default off).
        if (lifecycleLogged > LIFECYCLE_LOG_LIMIT && !PeriodicLog.enabled()) {
            return;
        }
        FacetLogLimiter.emit("[Facet] FACET_MODEL_MESH " + event + " list=" + listId + " generation=" + generation
                + " " + describeModel() + " committed=" + COMMITTED.size());
    }

    private long currentVertex() {
        if (this.vertexCount == 0) {
            throw new IllegalStateException("nextVertex() must be called before any attribute is written");
        }
        return vertexWriteAddress(this.vertexBytes - this.layout.stride, this.layout.stride);
    }

    private void requireAttribute(int offset, String name) {
        if (offset < 0) {
            throw new IllegalStateException("the current vertex layout has no " + name + " attribute");
        }
    }
}

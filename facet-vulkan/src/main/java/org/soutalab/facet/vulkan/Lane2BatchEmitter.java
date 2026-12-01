package org.soutalab.facet.vulkan;


import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.vulkan.lane2.Lane2ImmediateState;

import it.unimi.dsi.fastutil.objects.Object2LongMap;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceMap;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceOpenHashMap;
import org.soutalab.facet.harness.HarnessConfig;
import org.soutalab.facet.vulkan.DynamicLightService;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.lwjgl.vulkan.VkFenceCreateInfo;
import org.lwjgl.vulkan.VkRenderPassBeginInfo;
import org.lwjgl.vulkan.VkClearValue;
import org.lwjgl.vulkan.VkSubmitInfo;
import org.soutalab.facet.vulkan.RenderTargetRegistry.TargetFormatClass;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.lwjgl.vulkan.VK10.*;

/**
 * The batch emitter of {@link Lane2ImmediateRecorder}: Stage 5 stage 4's batch wiring - capture
 * of eligible groups into segments over the frame-linear ring, the batch plan sink that executes
 * a segment, the direct twin draws a group falls back to, the non-quad emitter route, and the
 * pending-immediate drain that draws the queue (split into phase helpers so no method crosses
 * the JIT huge-method limit). Extracted from the recorder (monolith split Phase B4, pure
 * extraction: no behaviour change); the recorder keeps one-line delegations under the original
 * signatures. The batch segment state, the twin and texture binding caches and the drain's own
 * census counters are owned here; the frame state, the group queue, the records store and the
 * counters the backend diagnostics and the frame stats report read stay on the host and are
 * reached through it.
 */
final class Lane2BatchEmitter {

    final Lane2ImmediateRecorder host;

    Lane2BatchEmitter(Lane2ImmediateRecorder host) {
        this.host = host;
    }

    int skyDrawProbeLines;

    int lastAlphaSelector = -1;

    final float[] texGenPushScratch = new float[12];

    /**
     * The batch wiring of Stage 5 stage 4 (S5-2): eligible UI-bracket and font-run groups are captured at drain
     * time into an {@link org.soutalab.facet.vulkan.batch.ImmediateBatcher} over the frame-linear ring, and
     * each segment - a maximal run of consecutive captured groups - is compiled and executed before the next
     * command that is not its own records (a per-group draw, a model run, a queued clear), so the order the
     * queue arrived in is the order the command buffer holds. Created lazily at the first frame start; null
     * when the ring could not be created, which keeps the per-group path entire.
     */
    org.soutalab.facet.vulkan.batch.ImmediateBatcher batchBatcher;

    org.soutalab.facet.vulkan.batch.FrameLinearStagingRingAdapter batchRing;

    org.soutalab.facet.vulkan.batch.NonQuadImmediateEmitter nonQuadEmitter;

    org.soutalab.facet.vulkan.batch.FrameLinearStagingRingAdapter nonQuadEmitterRing;

    boolean batchSegmentOpen;

    int batchSegmentCaptures;

    /**
     * Which ordered population the open segment's ordered captures belong to. The two
     * populations' ranks are incomparable (a distanceless ordered item ranks as if at the
     * greatest distance), so a segment holds only one of them: a capture of the other
     * population closes the segment first ({@link #facet$tryCaptureBatchGroup}). Reset at
     * every segment open and close, beside {@link #batchSegmentOpen}.
     */
    int batchSegmentOrderedKind;

    final java.util.IdentityHashMap<Object, Integer> batchPipelineKeys = new java.util.IdentityHashMap<>();

    int batchNextPipelineKey = 1;

    final it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<BatchTwinBinding> batchTwinBindings =
            new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>();

    final java.util.ArrayList<ImmediateGroup> batchStateDonors = new java.util.ArrayList<>();

    final it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<BatchTextureBinding> batchTextureBindings =
            new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>();

    /**
     * Groups captured into batch segments; of those, the ones captured in the bindless array
     * form (their texture rides in the record); groups that fell back after a capture was
     * attempted; draws dropped because a captured texture set was evicted and could not be
     * rebuilt; segments discarded unexecuted at a frame boundary. Read by the window census
     * line (FACET_BATCH_ROUTE), which is the leg's route evidence. The two loss counters
     * (dropped draws, discarded segments) are also printed on FACET_VERIFY - the route line
     * is a GROUP_CENSUS-gated extra, so without the promotion the loss had no reader on a
     * default leg (drawpath audit DP-12) - and are package-private for that summary's access,
     * the same arrangement as the non-quad census arrays.
     */
    long batchCapturedGroups;

    long batchArrayCapturedGroups;

    long batchFallbackGroups;

    private static final class BatchTwinBinding {
        final long pipeline;
        final long layout;
        /** The set index the records set binds at under this layout: 0 for the colour family, 1 for the rest. */
        final int recordsSet;
        /**
         * Bytes of an entry's own record pushed per entry, or 0 when the family's fragment stage
         * reads nothing from the push range (the block and particle records pairs read everything
         * through varyings, and so does the texture family's per-texture pair). The colour family
         * and both item forms read theirs - the colour fragment its alpha and fog, the item
         * fragments the alpha reference, the tint and the fog (and, lit, the displaced combine
         * reference) - so their entries push. So does the texture family's bindless array pair:
         * its vertex stage reads the record, but its fragment stage is the older push form and
         * reads the alpha test selector and reference, the tint and the fog out of the push
         * range - the same bytes at the head of the record - so an array entry pushes the full
         * block off its own record.
         */
        final int pushBytes;
        /**
         * Whether this twin is a bindless array twin: its set 0 is the texture array rather
         * than one texture's set, so the sink binds {@link #arraySet} with the pipeline and no
         * per-texture set is ever bound (or dropped) for its entries.
         */
        final boolean array;
        /** The bindless texture array's descriptor set, bound at set 0 when {@link #array}. */
        final long arraySet;
        /**
         * Whether this twin is the colour family's line variant (R-155): its pipeline declares the
         * line width dynamic, so the sink re-issues the current state's width when it binds - a bind
         * can disturb dynamic state the newly bound pipeline does not declare, and the entry that
         * follows may carry an already-bound state key whose bindState will not run again.
         */
        final boolean lines;

        /** The twin pipeline's baked front face: the P21 issuer's base at the bind. */
        final int frontFace;

        BatchTwinBinding(long pipeline, long layout, int recordsSet, int pushBytes) {
            this(pipeline, layout, recordsSet, pushBytes, false, 0L, false,
                    org.lwjgl.vulkan.VK10.VK_FRONT_FACE_CLOCKWISE);
        }

        BatchTwinBinding(long pipeline, long layout, int recordsSet, int pushBytes,
                boolean array, long arraySet) {
            this(pipeline, layout, recordsSet, pushBytes, array, arraySet, false,
                    org.lwjgl.vulkan.VK10.VK_FRONT_FACE_CLOCKWISE);
        }

        BatchTwinBinding(long pipeline, long layout, int recordsSet, int pushBytes,
                boolean array, long arraySet, boolean lines) {
            this(pipeline, layout, recordsSet, pushBytes, array, arraySet, lines,
                    org.lwjgl.vulkan.VK10.VK_FRONT_FACE_CLOCKWISE);
        }

        BatchTwinBinding(long pipeline, long layout, int recordsSet, int pushBytes, int frontFace) {
            this(pipeline, layout, recordsSet, pushBytes, false, 0L, false, frontFace);
        }

        BatchTwinBinding(long pipeline, long layout, int recordsSet, int pushBytes,
                boolean array, long arraySet, int frontFace) {
            this(pipeline, layout, recordsSet, pushBytes, array, arraySet, false, frontFace);
        }

        BatchTwinBinding(long pipeline, long layout, int recordsSet, int pushBytes,
                boolean array, long arraySet, boolean lines, int frontFace) {
            this.pipeline = pipeline;
            this.layout = layout;
            this.recordsSet = recordsSet;
            this.pushBytes = pushBytes;
            this.array = array;
            this.arraySet = arraySet;
            this.lines = lines;
            this.frontFace = frontFace;

        }
    }

    /**
     * A per-texture descriptor captured with a group: the set, the cache key it was prepared
     * under (in the owning twin's own keying - the texture key for the texture family and an
     * unlit item, the (texture, lightmap) pair key for a lit item, a block and a particle),
     * and the record-reading twin that owns the cache, which the eviction check and the
     * rebuild go through.
     */
    private static final class BatchTextureBinding {
        long descriptor;
        /** The cache key the captured set was prepared under, in the owning twin's own keying. */
        final long textureKey;
        /** The record-reading twin that owns the descriptor cache (texture, item, block or particle). */
        final Object twin;

        BatchTextureBinding(long descriptor, long textureKey, Object twin) {
            this.descriptor = descriptor;
            this.textureKey = textureKey;
            this.twin = twin;
        }

        /** {@return whether the captured set is still the twin's cached set for its key}. */
        boolean facet$setStillCached() {
            if (this.twin instanceof VulkanImmediateTextureRecordsPipeline value) {
                return value.facet$setStillCached(this.descriptor, this.textureKey);
            }
            if (this.twin instanceof VulkanImmediateItemRecordsPipeline value) {
                return value.facet$setStillCached(this.descriptor, this.textureKey);
            }
            if (this.twin instanceof VulkanImmediateBlockRecordsPipeline value) {
                return value.facet$setStillCached(this.descriptor, this.textureKey);
            }
            return ((VulkanImmediateParticleRecordsPipeline) this.twin)
                    .facet$setStillCached(this.descriptor, this.textureKey);
        }

        /**
         * Rebuilds the set against the texture's current wrapper, in the family's own form:
         * the texture family and an unlit item take the texture alone; a lit item, a block
         * and a particle take the drain's light map as the second binding.
         */
        long facet$rebuild(VulkanGlTexture current, VulkanGlTexture lightmap) {
            if (this.twin instanceof VulkanImmediateTextureRecordsPipeline value) {
                return value.descriptorSetFor(current);
            }
            if (this.twin instanceof VulkanImmediateItemRecordsPipeline value) {
                return value.lit() ? value.descriptorSetFor(current, lightmap)
                        : value.descriptorSetFor(current);
            }
            if (this.twin instanceof VulkanImmediateBlockRecordsPipeline value) {
                return value.descriptorSetFor(current, lightmap);
            }
            return ((VulkanImmediateParticleRecordsPipeline) this.twin)
                    .descriptorSetFor(current, lightmap);
        }
    }

    int mirrorDrawLogs;

    int lastAlphaReferenceBits = Integer.MIN_VALUE;

    /**
     * Resolves a texture to its index in the context's bindless array (Stage 5 stage 3, section
     * 3.1) - the re-pointing of the old per-backend texture array registration. Registration itself
     * is no longer demand-driven from here: the texture registry's lifecycle hooks feed the array
     * as textures are created and released (section 3.5), so this is a pure lookup of the handle
     * the registry assigned the texture's GL name. A texture without full content, a device (or
     * kill switch) without a binding, and a name the table never took all answer -1, which keeps
     * the caller on the per-texture path; the hit/miss counters keep their old meaning.
     */
    int facet$bindlessIndex(org.soutalab.facet.vulkan.VulkanGlTexture texture, int glTextureId) {
        org.soutalab.facet.vulkan.bindless.BindlessTextureBinding binding =
                texture == null || !texture.hasFullContent() ? null : this.host.context.bindlessBinding();
        if (binding == null) {
            this.host.textureIndexMisses++;
            return -1;
        }
        int index = binding.slotOf(binding.handleOf(glTextureId));
        if (index < 0) {
            this.host.textureIndexMisses++;
        } else {
            this.host.textureIndexHits++;
        }
        return index;
    }

    int menuGroupCensus;

    int itemCensus;

    boolean modelBindValid;

    /**
     * Frame start for the batch wiring (S5-2 execution record section 2-3): the adapter takes the frame
     * scheduler's slot - the same single source {@link InstanceDataStore#selectSlot} reads - and the frame's
     * first capture segment opens on it. Later segments of the same frame re-open on the same slot.
     */
    void facet$beginBatcherFrame() {
        if (this.batchBatcher == null) {
            try {
                this.batchRing = org.soutalab.facet.vulkan.batch.FrameLinearStagingRingAdapter.create(this.host.context);
                this.batchBatcher = new org.soutalab.facet.vulkan.batch.ImmediateBatcher();
                // No frame-wide texture shape is set here: whether a texture rides in an
                // entry's record is decided per group at capture (see
                // facet$tryCaptureBatchGroup), and entries the array cannot serve rebind
                // their per-texture set at the executor's change points - the rebind form the
                // stage-4 entry pack's section 3-3 requires of them.
            } catch (RuntimeException | LinkageError error) {
                this.batchRing = null;
                this.batchBatcher = null;
                return;
            }
        }
        if (this.batchSegmentOpen) {
            // A segment left open across a frame boundary (an exception path out of a drain): a plan that is
            // not executed in its own frame is not executed at all (ringmap section 7 item 4). Counted, dropped.
            this.host.batchDiscardedSegments++;
            this.batchSegmentOpen = false;
            this.batchSegmentCaptures = 0;
            this.batchSegmentOrderedKind = Lane2ImmediateRecorder.BATCH_ORDERED_NONE;
        }
        this.batchRing.selectSlot(this.host.frame.frameSlot);
        this.batchBatcher.beginFrame(this.batchRing);
        this.batchSegmentOpen = true;
        this.batchSegmentCaptures = 0;
        this.batchSegmentOrderedKind = Lane2ImmediateRecorder.BATCH_ORDERED_NONE;
        this.batchStateDonors.clear();
        this.batchTextureBindings.clear();
    }

    void facet$ensureBatchSegment() {
        if (this.batchSegmentOpen || this.batchBatcher == null) {
            return;
        }
        this.batchRing.selectSlot(this.host.frame.frameSlot);
        this.batchBatcher.beginFrame(this.batchRing);
        this.batchSegmentOpen = true;
        this.batchSegmentCaptures = 0;
        this.batchSegmentOrderedKind = Lane2ImmediateRecorder.BATCH_ORDERED_NONE;
        this.batchStateDonors.clear();
        this.batchTextureBindings.clear();
    }

    /**
     * Closes the open capture segment and executes its plan, synchronously, at the point the caller has
     * reached. Every flush point is a place where a command that is not the segment's own is about to record,
     * so the segment's draws land exactly where the captured groups stood in the queue.
     *
     * @return whether a non-empty plan was executed
     */
    boolean facet$flushBatchSegment() {
        if (!this.batchSegmentOpen) {
            return false;
        }
        this.batchSegmentOpen = false;
        int captures = this.batchSegmentCaptures;
        this.batchSegmentCaptures = 0;
        this.batchSegmentOrderedKind = Lane2ImmediateRecorder.BATCH_ORDERED_NONE;
        org.soutalab.facet.vulkan.batch.BatchPlan plan = this.batchBatcher.endFrame();
        boolean executed = captures > 0;
        if (executed) {
            long vertexBuffer = this.host.context.facet$frameLinearRing().buffer(this.host.frame.frameSlot);
            long indexBuffer = this.host.context.sharedQuadIndexBuffer().buffer();
            try (MemoryStack stack = MemoryStack.stackPush()) {
                vkCmdBindVertexBuffers(this.host.frame.commandBuffer, 0, stack.longs(vertexBuffer), stack.longs(0L));
                vkCmdBindIndexBuffer(this.host.frame.commandBuffer, indexBuffer, 0L, VK_INDEX_TYPE_UINT32);
                long droppedBefore = this.host.batchDroppedDraws;
                int acceptedDraws = this.host.batchExecutor.execute(plan, new BatchDrawSink(stack));
                // The segment is accounted by the executor's verdict, not by submission
                // (G2-24): each entry the sink refused was counted at the seat as it
                // refused it, so the seat counter's growth over this call is the dropped
                // tally and equals the entries the accepted tally leaves over. A sink
                // that ever answered a drop without counting it would leave the loss
                // keys short; count any such shortfall here, at the seat, so the keys
                // the verification summary reads can never understate a drop. With the
                // production sink the shortfall is always zero.
                long countedDrops = this.host.batchDroppedDraws - droppedBefore;
                int unaccountedDrops = plan.entryCount() - acceptedDraws - (int) countedDrops;
                if (unaccountedDrops > 0) {
                    this.host.batchDroppedDraws += unaccountedDrops;
                }
            }
            // The segment bound pipelines, sets and buffers outside the immediate bind cache's knowledge:
            // the next per-group draw rebinds everything, exactly as after a window head.
            java.util.Arrays.fill(this.host.immediateBindCache, -1L);
        }
        this.batchStateDonors.clear();
        this.batchTextureBindings.clear();
        return executed;
    }

    /**
     * {@return whether this group can be captured into a batch segment}: its prepared pipeline
     * is one of the record-reading twins (every family's only form since Stage 5 stage 6 - the
     * population condition the stage-4 wiring carried, UI bracket or font run or particle
     * format, is gone with the per-group forms it selected among), and its mesh's indices are
     * exactly the shared quad pattern. The pattern half is the equivalence check itself:
     * {@link VulkanDynamicMesh#usesSharedQuadIndex()} is adopted by a mesh's first quad append
     * and revoked - the pattern materialised into the mesh's own stream - by any non-quad
     * append, so a mesh carrying the flag holds the pattern byte for byte (the same sequence
     * {@code TopologyIndexEmitter} expands GL_QUADS into, which its own documentation pins to
     * this pattern). The fixed-stride families (particle, item, block) additionally require
     * the family's own stride: a mesh at another stride - the 31/32-byte mod layouts are
     * repacked to the canonical form before a group is built - is not the family's mesh and
     * must not be copied into the ring under its pipeline.
     */
    boolean facet$batchEligible(ImmediateGroup group, VulkanDynamicMesh mesh, PreparedImmediate prepared) {
        if (prepared == null || mesh == null || this.host.drawRecords == null) {
            return false;
        }
        if (!mesh.usesSharedQuadIndex() || mesh.vertexCount() <= 0 || (mesh.vertexCount() & 3) != 0
                || mesh.vertexAddress() == 0L || mesh.layout() == null || mesh.layout().stride <= 0) {
            return false;
        }
        Object pipeline = prepared.pipeline;
        if (pipeline instanceof VulkanImmediateParticleRecordsPipeline) {
            return mesh.layout().stride == VulkanImmediateParticleRecordsPipeline.VERTEX_BYTES;
        }
        if (pipeline instanceof VulkanImmediateItemRecordsPipeline) {
            return mesh.layout().stride == VulkanImmediateItemRecordsPipeline.VERTEX_BYTES;
        }
        if (pipeline instanceof VulkanImmediateBlockRecordsPipeline) {
            return mesh.layout().stride == VulkanImmediateBlockRecordsPipeline.VERTEX_BYTES;
        }
        return pipeline instanceof VulkanImmediateTextureRecordsPipeline
                || pipeline instanceof VulkanImmediateColourRecordsPipeline;
    }

    /**
     * {@return whether this group's draw order is free under the group-open census' definition}: blending
     * off, depth test on, depth writes on - read from the group's own captured state, the mapped form of
     * the same three inputs the census reads from the live mirror at group open
     * ({@code !blendEnabled && depthTestEnabled && depthMask}). Stage 5 S5-3 is the definition's first
     * consumer: a particle group whose order is free is captured with {@code ordered=false} and may fuse
     * and move inside its segment; every other particle group keeps its capture order.
     */
    static boolean facet$batchOrderFree(ImmediateGroup group) {
        int[] state = group.state;
        return state != null && state.length > 4
                && state[0] == 0 && state[3] != 0 && state[4] != 0;
    }

    /**
     * {@return the stage-3 distance key of a world-space ordered group}: the 16-bit quantized
     * squared distance from the camera to the centroid of the group's geometry - the
     * representative point of stage 1's terrain form, whose sections rank by the squared
     * distance to their centre. The centroid is taken over the mesh's own vertices and
     * carried into camera space by the group's model-view, so a population that submits
     * camera-relative vertices under a rotation-only matrix (particles) and one that submits
     * local vertices under a translated one (entities) read on the same scale. A group
     * without a full model-view carries no distance and keeps capture order.
     */
    static int facet$batchDistanceKey(ImmediateGroup group, VulkanDynamicMesh mesh,
            java.nio.ByteBuffer vertices) {
        float[] modelView = group.modelView;
        if (modelView == null || modelView.length < 16) {
            return org.soutalab.facet.vulkan.batch.DrawSortKey.NO_DISTANCE;
        }
        return facet$batchDistanceKey(modelView, vertices, mesh.vertexCount(),
                mesh.layout().stride, mesh.layout().position);
    }

    static int facet$batchDistanceKey(float[] modelView, java.nio.ByteBuffer vertices,
            int vertexCount, int stride, int positionOffset) {
        if (vertexCount <= 0) {
            return org.soutalab.facet.vulkan.batch.DrawSortKey.NO_DISTANCE;
        }
        double sumX = 0.0;
        double sumY = 0.0;
        double sumZ = 0.0;
        for (int i = 0; i < vertexCount; i++) {
            int at = i * stride + positionOffset;
            sumX += vertices.getFloat(at);
            sumY += vertices.getFloat(at + 4);
            sumZ += vertices.getFloat(at + 8);
        }
        double cx = sumX / vertexCount;
        double cy = sumY / vertexCount;
        double cz = sumZ / vertexCount;
        // The model-view is column-major: the transformed centroid is the camera-space
        // representative point, and its squared length is the squared camera distance.
        double wx = modelView[0] * cx + modelView[4] * cy + modelView[8] * cz + modelView[12];
        double wy = modelView[1] * cx + modelView[5] * cy + modelView[9] * cz + modelView[13];
        double wz = modelView[2] * cx + modelView[6] * cy + modelView[10] * cz + modelView[14];
        return org.soutalab.facet.vulkan.batch.DrawSortKey.quantizeDistanceSquared(
                wx * wx + wy * wy + wz * wz);
    }

    /**
     * {@return the descriptor cache key a batch texture binding is checked and rebuilt under}:
     * the texture key for the texture family and an unlit item (their caches are keyed by it);
     * the (texture, lightmap) pair key for a lit item, a block and a particle, recomputed from
     * the wrappers current at the drain, exactly as {@link #facet$siblingSetEvicted}
     * recomputes it.
     */
    long facet$batchTextureCacheKey(Object twin, PreparedImmediate prepared, int textureSlot) {
        if (twin instanceof VulkanImmediateTextureRecordsPipeline) {
            return prepared.textureKey;
        }
        if (twin instanceof VulkanImmediateItemRecordsPipeline itemTwin && !itemTwin.lit()) {
            return prepared.textureKey;
        }
        VulkanGlTexture current = this.host.owner.facet$registry().get(textureSlot);
        return (current == null ? prepared.textureKey : current.key()) * 31L
                + (this.host.lightmapTexture == null ? 0L : this.host.lightmapTexture.key());
    }

    static void facet$logCaptureForSlotDump(int textureSlot, boolean textureInRecord,
            int arrayIndex, ImmediateGroup group, VulkanDynamicMesh mesh,
            java.nio.ByteBuffer push) {
        if (!Lane2ImmediateRecorder.CAPTURE_DUMP_ENABLED || Lane2ImmediateRecorder.captureDumpBudget <= 0) {
            return;
        }
        if (!textureInRecord && textureSlot != 46) {
            return;
        }
        Lane2ImmediateRecorder.captureDumpBudget--;
        StringBuilder line = new StringBuilder("[Facet] FACET_CAPTURE gl=")
                .append(textureSlot)
                .append(" array=").append(textureInRecord)
                .append(" index=").append(arrayIndex)
                .append(" verts=").append(mesh.vertexCount())
                .append(" stride=").append(mesh.layout().stride);
        if (push != null && push.capacity() >= 128) {
            java.nio.ByteBuffer view = push.duplicate();
            line.append(" push100_127=");
            for (int at = 100; at < 128; at++) {
                line.append(String.format("%02x", view.get(at) & 0xff));
            }
        }
        if (mesh.vertexCount() > 0) {
            int stride = mesh.layout().stride;
            java.nio.ByteBuffer vertices = org.lwjgl.system.MemoryUtil.memByteBuffer(
                    mesh.vertexAddress(), Math.min(stride * 2, mesh.vertexCount() * stride));
            line.append(" v0=");
            for (int at = 0; at < stride; at++) {
                line.append(String.format("%02x", vertices.get(at) & 0xff));
            }
        }
        System.out.println(line.toString());
    }

    boolean facet$tryCaptureBatchGroup(ImmediateGroup group, VulkanDynamicMesh mesh,
            PreparedImmediate prepared, java.nio.ByteBuffer push) {
        if (this.batchBatcher == null || !facet$batchEligible(group, mesh, prepared)) {
            return false;
        }
        Object twin = prepared.pipeline;
        boolean colour = twin instanceof VulkanImmediateColourRecordsPipeline;
        boolean particle = twin instanceof VulkanImmediateParticleRecordsPipeline;
        long twinHandle;
        long twinLayout;
        int recordsSet;
        int pushBytes = 0;
        if (twin instanceof VulkanImmediateTextureRecordsPipeline value) {
            twinHandle = value.facet$handle();
            twinLayout = value.facet$pipelineLayout();
            recordsSet = 1;
        } else if (twin instanceof VulkanImmediateItemRecordsPipeline value) {
            twinHandle = value.facet$handle();
            twinLayout = value.facet$pipelineLayout();
            recordsSet = 1;
            // Both item fragments read the push range (see BatchTwinBinding.pushBytes).
            pushBytes = value.pushBytes();
        } else if (twin instanceof VulkanImmediateBlockRecordsPipeline value) {
            twinHandle = value.facet$handle();
            twinLayout = value.facet$pipelineLayout();
            recordsSet = 1;
        } else if (twin instanceof VulkanImmediateParticleRecordsPipeline value) {
            twinHandle = value.facet$handle();
            twinLayout = value.facet$pipelineLayout();
            recordsSet = 1;
        } else if (twin instanceof VulkanImmediateColourRecordsPipeline value) {
            twinHandle = value.facet$handle();
            twinLayout = value.facet$pipelineLayout();
            recordsSet = 0;
            pushBytes = value.facet$pushConstantBytes();
        } else {
            return false;
        }
        if (twinHandle == 0L) {
            return false;
        }
        int textureSlot = colour ? -1 : group.texture;
        // The bindless array form: a base-texture group whose texture the shared array holds
        // is captured against the prepared twin's array twin instead, with the array index
        // written into its record, and no per-texture binding is registered for it - the
        // texture rides in the record, which the capture flags so the plan's fusion and the
        // executor's binds treat the entry as such. The group's own textureArrayIndex is not
        // the source: it is stamped -1 at group open by design (no immediate pipeline read an
        // array index when that stamp was written, and resolving it there was a lookup per
        // group for nothing), so the index is resolved here, at capture, through the same
        // pure lookup the model path uses - the registry's lifecycle feeds the array, so the
        // lookup registers nothing and fills nothing. Every miss (no full content, no binding
        // on this device or under the kill switch, a name the table never took, a variant
        // with no array form, a twin build that declined) leaves the locals at their
        // per-texture values and the group is captured exactly as it was before this form
        // existed.
        Object captureTwin = twin;
        boolean textureInRecord = false;
        int arrayIndex = -1;
        long arraySet = 0L;
        if (twin instanceof VulkanImmediateTextureRecordsPipeline recordsTwin
                && recordsTwin.facet$bindlessArrayEligible()) {
            int resolved = facet$bindlessIndex(this.host.owner.facet$registry().get(textureSlot), textureSlot);
            if (resolved >= 0) {
                org.soutalab.facet.vulkan.bindless.BindlessTextureBinding binding =
                        this.host.context.bindlessBinding();
                VulkanImmediateTextureRecordsPipeline arrayTwin = binding == null ? null
                        : this.host.recordsPipelines.facet$arrayPipelineForBatch(recordsTwin,
                                binding.descriptorSetLayout());
                if (arrayTwin != null && arrayTwin.facet$handle() != 0L) {
                    captureTwin = arrayTwin;
                    textureInRecord = true;
                    arrayIndex = resolved;
                    arraySet = binding.descriptorSet();
                    twinHandle = arrayTwin.facet$handle();
                    twinLayout = arrayTwin.facet$pipelineLayout();
                    pushBytes = arrayTwin.facet$pushConstantBytes();
                }
            }
        }
        facet$ensureBatchSegment();
        int stateKey = facet$internBatchState(group);
        int recordIndex = this.host.drawRecords.record(push, arrayIndex);
        facet$logCaptureForSlotDump(textureSlot, textureInRecord, arrayIndex, group, mesh, push);
        if (recordIndex < 0) {
            // The store refused the record: the window's selection found no slice, or its
            // slice could not grow to hold this one. The open segment's entries still read
            // the selection through the offset their flush binds, so the segment is flushed
            // before the store takes its fallback selection - the same order the mid-flush
            // retry below uses - the state is interned afresh in the new segment, and the
            // record is retried once against the fresh selection. A group the retry still
            // cannot record keeps the direct path, counted below as before.
            facet$flushBatchSegment();
            facet$ensureBatchSegment();
            stateKey = facet$internBatchState(group);
            if (this.host.drawRecords.reselectFallback()) {
                recordIndex = this.host.drawRecords.record(push, arrayIndex);
            }
        }
        if (recordIndex < 0) {
            this.batchFallbackGroups++;
            return false;
        }
        Integer keyBoxed = this.batchPipelineKeys.get(captureTwin);
        int pipelineKey;
        if (keyBoxed == null) {
            pipelineKey = this.batchNextPipelineKey++;
            this.batchPipelineKeys.put(captureTwin, Integer.valueOf(pipelineKey));
            this.batchTwinBindings.put(pipelineKey,
                    textureInRecord
                            ? new BatchTwinBinding(twinHandle, twinLayout, recordsSet, pushBytes,
                                    true, arraySet, false, facet$twinFrontFace(captureTwin))
                            : new BatchTwinBinding(twinHandle, twinLayout, recordsSet, pushBytes,
                                    false, 0L,
                                    captureTwin instanceof VulkanImmediateColourRecordsPipeline colourTwin
                                            && colourTwin.facet$lines(),
                                    facet$twinFrontFace(captureTwin)));
        } else {
            pipelineKey = keyBoxed.intValue();
        }
        if (!colour && !textureInRecord) {
            if (!this.batchTextureBindings.containsKey(textureSlot)) {
                this.batchTextureBindings.put(textureSlot,
                        new BatchTextureBinding(prepared.descriptor,
                                facet$batchTextureCacheKey(twin, prepared, textureSlot), twin));
            }
        }
        int stride = mesh.layout().stride;
        java.nio.ByteBuffer vertices = org.lwjgl.system.MemoryUtil.memByteBuffer(
                mesh.vertexAddress(), mesh.vertexCount() * stride);
        // The translucent rule, in the entry pack's own shape: a particle group is ordered
        // unless its order is free; any other group from the UI bracket or a font run is
        // ordered unconditionally (those populations observe submission order even when a
        // single group is opaque - coplanar GUI quads at one depth resolve by order under
        // LESS_OR_EQUAL); a remaining group is ordered unless its order is free.
        boolean ordered = particle ? !facet$batchOrderFree(group)
                : (group.closedInUiBracket || group.fromFontRun) || !facet$batchOrderFree(group);
        // Stage 3 of the translucent sorting ruling (Candidate A): a world-space ordered
        // group carries the 16-bit quantized camera distance of its geometry's centroid, so
        // the batcher ranks the segment's translucent draws back-to-front; a group from the
        // UI bracket or a font run is excluded by the ruling and carries no distance. The
        // two ordered populations must not share a segment (their ranks are incomparable -
        // a distanceless item ranks as if at the greatest distance), so a switch closes the
        // open segment first; the state interning is per-segment and is redone after the
        // switch, while the record above is per-window and stays valid - the mid-flush
        // retry's own arrangement, followed again below.
        int distanceKey = org.soutalab.facet.vulkan.batch.DrawSortKey.NO_DISTANCE;
        if (ordered && !group.closedInUiBracket && !group.fromFontRun) {
            distanceKey = facet$batchDistanceKey(group, mesh, vertices);
        }
        int orderedKind = !ordered ? Lane2ImmediateRecorder.BATCH_ORDERED_NONE
                : distanceKey >= 0 ? Lane2ImmediateRecorder.BATCH_ORDERED_WORLD : Lane2ImmediateRecorder.BATCH_ORDERED_PLAIN;
        if (orderedKind != Lane2ImmediateRecorder.BATCH_ORDERED_NONE
                && this.batchSegmentOrderedKind != Lane2ImmediateRecorder.BATCH_ORDERED_NONE
                && this.batchSegmentOrderedKind != orderedKind) {
            facet$flushBatchSegment();
            facet$ensureBatchSegment();
            stateKey = facet$internBatchState(group);
        }
        boolean captured = this.batchBatcher.captureQuads(0, pipelineKey, stateKey, 0, textureSlot,
                textureInRecord, recordIndex, ordered, distanceKey, vertices,
                mesh.vertexCount() / 4, stride);
        if (!captured && mesh.vertexCount() / 4
                <= org.soutalab.facet.vulkan.batch.SharedQuadIndex.MAX_QUADS) {
            // The mid-flush (Stage 5 stage 6): the open segment's ring or shared index space
            // filled mid-window. Flush the segment, open a fresh one on the same slot and
            // retry once with the same record - the records are per-window slices of the
            // store, not per-segment, so the record written above stays valid across the
            // flush; only the state interning is per-segment and is redone. The pipeline and
            // texture bindings intern per window, not per segment, and survive. A group
            // larger than the whole shared index space can never capture and does not reach
            // the retry.
            facet$flushBatchSegment();
            facet$ensureBatchSegment();
            stateKey = facet$internBatchState(group);
            captured = this.batchBatcher.captureQuads(0, pipelineKey, stateKey, 0, textureSlot,
                    textureInRecord, recordIndex, ordered, distanceKey, vertices,
                    mesh.vertexCount() / 4, stride);
        }
        if (orderedKind != Lane2ImmediateRecorder.BATCH_ORDERED_NONE) {
            // Stamped after the capture sequence, not before it: the retry above may have
            // closed and reopened the segment, and the stamp must name the segment the
            // capture actually landed in.
            this.batchSegmentOrderedKind = orderedKind;
        }
        if (!captured) {
            // The ring or the shared index space had no room even in a fresh segment: the
            // record above is inert (nothing reads an unreferenced record) and the group
            // draws through the direct fallback. Counted here, in the wiring's own fallback
            // counter, not in the font-run refusal census (the stage-4 record's section 2-2
            // correction).
            this.batchFallbackGroups++;
            return false;
        }
        this.batchSegmentCaptures++;
        this.batchCapturedGroups++;
        if (textureInRecord) {
            this.batchArrayCapturedGroups++;
        }
        return true;
    }

    /**
     * Interns this group's command-state tuple in the open segment and returns its state key.
     * <p>
     * The decision the stage-4 entry pack's section 3-6 asks to have written down, rather than silently
     * assumed: the key interns the exact tuple (the viewport and scissor source values, and the polygon
     * offset triple) instead of bucketing by a coarser hash. Identical tuples share a key, so the executor's
     * state change points are exactly the tuple changes, {@link BatchDrawSink#bindState} re-issues through
     * the production issuers from the interned donor group, and two distinct states never share one draw's
     * state. The price is a linear scan over the segment's distinct states, bounded by the 8-bit key space:
     * a segment that would intern a 257th distinct state is flushed and a fresh segment opened, so the bound
     * is structural.
     */
    int facet$internBatchState(ImmediateGroup group) {
        java.util.ArrayList<ImmediateGroup> donors = this.batchStateDonors;
        for (int i = 0; i < donors.size(); i++) {
            if (facet$sameBatchState(donors.get(i), group)) {
                return i;
            }
        }
        if (donors.size() >= 256) {
            facet$flushBatchSegment();
            facet$ensureBatchSegment();
        }
        donors.add(group);
        return donors.size() - 1;
    }

    static boolean facet$sameBatchState(ImmediateGroup a, ImmediateGroup b) {
        return a.scissorEnabled == b.scissorEnabled
                && java.util.Arrays.equals(a.scissorBox, b.scissorBox)
                && java.util.Arrays.equals(a.viewportValues, b.viewportValues)
                && a.polygonOffsetEnabled == b.polygonOffsetEnabled
                && a.polygonOffsetFactor == b.polygonOffsetFactor
                && a.polygonOffsetUnits == b.polygonOffsetUnits
                // R-155: the line width is command state the key names (bindState issues it), so two
                // groups the executor would draw at different widths must not share a state key - a
                // shared key is only re-issued at its change points, and the second group's width
                // would never be set.
                && a.lineWidth == b.lineWidth;
    }

    /**
     * Writes one group's record for a direct (per-group) twin draw, taking the store's
     * fallback selection when the window's selection refuses the record. The window's
     * selection is sized for the batch capture's whole-window economy, so its refusal - no
     * room for the demand-sized slice, or for a growth doubling it - is not a refusal of
     * the one record a direct draw needs; the store carves a small selection of its own
     * for the asking (see {@link InstanceDataStore#reselectFallback}). Every seat that
     * calls this stands after the open batch segment's flush, which is the reselection's
     * precondition: the segment's entries bind the selection they were recorded against
     * at their flush, and no unflushed capture reads the selection this replaces.
     *
     * @return the record's index, or -1 when there is no store or the fallback selection
     *         could not be carved either - the region is then full to the last handful
     *         of records, and the caller's counted drop is the honest remainder
     */
    int facet$recordForDirectDraw(java.nio.ByteBuffer push) {
        if (this.host.drawRecords == null) {
            return -1;
        }
        int recordIndex = this.host.drawRecords.record(push, -1);
        if (recordIndex < 0 && this.host.drawRecords.reselectFallback()) {
            recordIndex = this.host.drawRecords.record(push, -1);
        }
        return recordIndex;
    }

    /**
     * Draws one particle group through its record-reading twin directly: the family's per-group form
     * since Stage 5 S5-3 deleted the per-group pipeline. The group's push block is written as a single
     * record and the mesh is drawn with the record's index as the instance index - a one-group segment
     * issued in place, under the viewport and depth bias the drain already issued for this group.
     * <p>
     * Reached when the batcher did not capture the group (an ineligible mesh, or no room in the ring or
     * the shared index space). The prepared descriptor is the one the drain's eviction guard left current
     * for this group, so no second eviction question is asked here. A group whose record cannot be
     * written - the store's fallback selection refused it too - is counted in the route census' dropped
     * counter and not drawn: never drawn with a wrong binding, and never silently.
     *
     * @return true only when the draw was issued; false when the group was dropped (and counted).
     *         This used to return true on the drop as well ("consumed here, drawn or counted"), and the
     *         drain's drawn accounting believed it, so a dropped group was counted as drawn (drawpath
     *         audit DP-12)
     */
    boolean facet$drawParticleGroupFallback(ImmediateGroup group, VulkanDynamicMesh mesh,
            PreparedImmediate prepared, java.nio.ByteBuffer push) {
        VulkanImmediateParticleRecordsPipeline twin =
                (VulkanImmediateParticleRecordsPipeline) prepared.pipeline;
        int recordIndex = facet$recordForDirectDraw(push);
        if (recordIndex < 0 || mesh == null || mesh.indexCount() <= 0) {
            this.host.batchDroppedDraws++;
            return false;
        }
        long variantStart = Lane2ImmediateRecorder.BATCH_TIMINGS ? System.nanoTime() : 0L;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            vkCmdBindPipeline(this.host.frame.commandBuffer, VK_PIPELINE_BIND_POINT_GRAPHICS, twin.facet$handle());
            this.host.facet$issueFrontFace(twin.facet$frontFace());
            vkCmdBindDescriptorSets(this.host.frame.commandBuffer, VK_PIPELINE_BIND_POINT_GRAPHICS,
                    twin.facet$pipelineLayout(), 0, stack.longs(prepared.descriptor), null);
            vkCmdBindDescriptorSets(this.host.frame.commandBuffer, VK_PIPELINE_BIND_POINT_GRAPHICS,
                    twin.facet$pipelineLayout(), 1, stack.longs(this.host.drawRecords.descriptorSet()),
                    stack.ints((int) this.host.drawRecords.descriptorDynamicOffset()));
            this.host.drawRecords.noteSetBound();
            mesh.bindAndDrawInstanced(this.host.frame.commandBuffer, recordIndex);
        }
        // The binds above bypass the flush's bind cache: whatever it believes is bound no longer is.
        java.util.Arrays.fill(this.host.immediateBindCache, -1L);
        if (Lane2ImmediateRecorder.BATCH_TIMINGS) this.host.particleDrawNanos += System.nanoTime() - variantStart;
        this.host.particleDrawCount++;
        return true;
    }

    private static final class TwinDraw {
        final long handle;
        final long layout;
        final int recordsSet;
        final int pushBytes;
        /** The draw counters' family: 0 texture, 1 item, 2 block, 3 colour. */
        final int family;
        /** The twin pipeline's baked front face: the P21 issuer's base at the bind. */
        final int frontFace;

        TwinDraw(long handle, long layout, int recordsSet, int pushBytes, int family, int frontFace) {
            this.handle = handle;
            this.layout = layout;
            this.recordsSet = recordsSet;
            this.pushBytes = pushBytes;
            this.family = family;
            this.frontFace = frontFace;
        }
    }

    /**
     * {@return the direct-draw binding for a prepared pipeline}, or null when it is not one of
     * the record-reading twins (a mod program's Draw is the only other prepared form, and it
     * never reaches the twin fallbacks). The push size is the layout's declared fragment range
     * for the families whose fragment stage reads it - the colour family and both item forms -
     * and zero for the rest, whose records pairs read everything through varyings.
     */
    static TwinDraw facet$twinDraw(Object twin) {
        if (twin instanceof VulkanImmediateTextureRecordsPipeline value) {
            return new TwinDraw(value.facet$handle(), value.facet$pipelineLayout(), 1, 0, 0,
                    value.facet$frontFace());
        }
        if (twin instanceof VulkanImmediateItemRecordsPipeline value) {
            return new TwinDraw(value.facet$handle(), value.facet$pipelineLayout(), 1,
                    value.pushBytes(), 1, value.facet$frontFace());
        }
        if (twin instanceof VulkanImmediateBlockRecordsPipeline value) {
            return new TwinDraw(value.facet$handle(), value.facet$pipelineLayout(), 1, 0, 2,
                    value.facet$frontFace());
        }
        if (twin instanceof VulkanImmediateColourRecordsPipeline value) {
            return new TwinDraw(value.facet$handle(), value.facet$pipelineLayout(), 0,
                    value.facet$pushConstantBytes(), 3, value.facet$frontFace());
        }
        return null;
    }

    static int facet$twinFrontFace(Object twin) {
        if (twin instanceof VulkanImmediateTextureRecordsPipeline value) {
            return value.facet$frontFace();
        }
        if (twin instanceof VulkanImmediateItemRecordsPipeline value) {
            return value.facet$frontFace();
        }
        if (twin instanceof VulkanImmediateBlockRecordsPipeline value) {
            return value.facet$frontFace();
        }
        if (twin instanceof VulkanImmediateColourRecordsPipeline value) {
            return value.facet$frontFace();
        }
        if (twin instanceof VulkanImmediateParticleRecordsPipeline value) {
            return value.facet$frontFace();
        }
        return org.lwjgl.vulkan.VK10.VK_FRONT_FACE_CLOCKWISE;
    }

    void facet$bindTwinDraw(TwinDraw twin, PreparedImmediate prepared,
            java.nio.ByteBuffer push, MemoryStack stack) {
        vkCmdBindPipeline(this.host.frame.commandBuffer, VK_PIPELINE_BIND_POINT_GRAPHICS, twin.handle);
        this.host.facet$issueFrontFace(twin.frontFace);
        if (twin.recordsSet != 0) {
            vkCmdBindDescriptorSets(this.host.frame.commandBuffer, VK_PIPELINE_BIND_POINT_GRAPHICS,
                    twin.layout, 0, stack.longs(prepared.descriptor), null);
        }
        vkCmdBindDescriptorSets(this.host.frame.commandBuffer, VK_PIPELINE_BIND_POINT_GRAPHICS,
                twin.layout, twin.recordsSet, stack.longs(this.host.drawRecords.descriptorSet()),
                stack.ints((int) this.host.drawRecords.descriptorDynamicOffset()));
        this.host.drawRecords.noteSetBound();
        if (twin.pushBytes > 0) {
            vkCmdPushConstants(this.host.frame.commandBuffer, twin.layout, VK_SHADER_STAGE_FRAGMENT_BIT, 0,
                    org.lwjgl.system.MemoryUtil.memByteBuffer(
                            org.lwjgl.system.MemoryUtil.memAddress(push), twin.pushBytes));
        }
    }

    void facet$noteTwinDraw(int family, long variantStart) {
        if (Lane2ImmediateRecorder.BATCH_TIMINGS) {
            long nanos = System.nanoTime() - variantStart;
            if (family == 0) this.host.textureDrawNanos += nanos;
            else if (family == 1) this.host.itemDrawNanos += nanos;
            else if (family == 2) this.host.blockDrawNanos += nanos;
            else this.host.genericDrawNanos += nanos;
        }
        if (family == 0) this.host.textureDrawCount++;
        else if (family == 1) this.host.itemDrawCount++;
        else if (family == 2) this.host.blockDrawCount++;
        else this.host.genericDrawCount++;
    }

    /**
     * Draws one group through its record-reading twin directly: the generalized form of
     * {@link #facet$drawParticleGroupFallback} for the texture, colour, item and block
     * families (Stage 5 stage 6 - the per-group forms are deleted, so an uncaptured quad
     * group of any family is drawn this way). The group's push block is written as a single
     * record and the mesh is drawn with the record's index as the instance index, under the
     * viewport and depth bias the drain already issued for this group.
     * <p>
     * A group whose record cannot be written - the store's fallback selection refused it
     * too - or whose mesh is empty, is counted in the route census' dropped counter and
     * not drawn: never drawn with a wrong binding, and never silently.
     *
     * @return true only when the draw was issued; false when the group was dropped (and counted) -
     *         see {@link #facet$drawParticleGroupFallback} for why the drop no longer reports
     *         success (drawpath audit DP-12)
     */
    boolean facet$drawGroupDirect(ImmediateGroup group, VulkanDynamicMesh mesh,
            PreparedImmediate prepared, java.nio.ByteBuffer push) {
        TwinDraw twin = facet$twinDraw(prepared.pipeline);
        int recordIndex = facet$recordForDirectDraw(push);
        if (twin == null || twin.handle == 0L || recordIndex < 0 || mesh == null
                || mesh.indexCount() <= 0) {
            this.host.batchDroppedDraws++;
            return false;
        }
        long variantStart = Lane2ImmediateRecorder.BATCH_TIMINGS ? System.nanoTime() : 0L;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            facet$bindTwinDraw(twin, prepared, push, stack);
            mesh.bindAndDrawInstanced(this.host.frame.commandBuffer, recordIndex);
        }
        // The binds above bypass the flush's bind cache: whatever it believes is bound no longer is.
        java.util.Arrays.fill(this.host.immediateBindCache, -1L);
        facet$noteTwinDraw(twin.family, variantStart);
        return true;
    }

    /**
     * The non-quad emitter's delegation to the direct draw, counted in the census's third and
     * fourth columns: a delegation that issued its draw is {@code delegated}; one the direct
     * draw dropped is {@code dropped}, the same column the emitter's own record refusal lands
     * in. With offered and emitted this closes the per-mode identity structurally -
     * offered = emitted + delegated + dropped - instead of leaving the delegation share as an
     * unnamed difference (the STRIP 42 of the completion legs; drawpath audit DP-12).
     *
     * @return whatever the direct draw returned: true only when the draw was issued
     */
    boolean facet$delegateNonQuadToDirect(ImmediateGroup group, VulkanDynamicMesh mesh,
            PreparedImmediate prepared, java.nio.ByteBuffer push) {
        boolean drew = facet$drawGroupDirect(group, mesh, prepared, push);
        if (group.drawMode >= 0 && group.drawMode < this.host.nonQuadDelegatedByMode.length) {
            if (drew) {
                this.host.nonQuadDelegatedByMode[group.drawMode]++;
            } else {
                this.host.nonQuadDroppedByMode[group.drawMode]++;
            }
        }
        return drew;
    }

    /**
     * Draws one non-quad group by re-expanding its vertices through the non-quad emitter
     * (Stage 5 stage 6): the group's raw vertices are staged into the frame ring in their
     * offered order and drawn once, with the expansion {@link TopologyIndexEmitter} defines
     * for the group's one draw mode - the same expansion the accept path applied per batch
     * when it built the mesh, re-derived here from the group's vertices because the mesh's
     * own stream concatenates the per-batch expansions and cannot be re-issued as one mode's
     * draw. The group's drawMode stamp (one group, one mode) is what makes the re-expansion
     * well-defined. The record and the binds are the direct fallback's
     * ({@link #facet$drawGroupDirect}); only the geometry source differs.
     * <p>
     * When the ring cannot stage the group - or no batch ring exists - the group falls back
     * to the direct draw: the mesh's own expanded stream is still the correct picture, only
     * issued through the mesh's buffers instead of the ring. The open batch segment has
     * already been flushed by the caller, so the staged bytes are read by this draw alone.
     *
     * @return true only when a draw was issued - by the emitter itself or by the direct-draw
     *         delegation; false when the group was dropped (and counted). See
     *         {@link #facet$drawParticleGroupFallback} for why the drop no longer reports
     *         success (drawpath audit DP-12)
     */
    boolean facet$emitNonQuadGroup(ImmediateGroup group, VulkanDynamicMesh mesh,
            PreparedImmediate prepared, java.nio.ByteBuffer push) {
        TwinDraw twin = facet$twinDraw(prepared.pipeline);
        if (twin == null || twin.handle == 0L || this.batchRing == null || mesh == null
                || mesh.vertexAddress() == 0L || mesh.layout() == null
                || mesh.layout().stride <= 0 || mesh.vertexCount() <= 0) {
            return facet$delegateNonQuadToDirect(group, mesh, prepared, push);
        }
        if (this.nonQuadEmitter == null || this.nonQuadEmitterRing != this.batchRing) {
            this.nonQuadEmitter =
                    new org.soutalab.facet.vulkan.batch.NonQuadImmediateEmitter(this.batchRing);
            this.nonQuadEmitterRing = this.batchRing;
        }
        int stride = mesh.layout().stride;
        java.nio.ByteBuffer vertices = org.lwjgl.system.MemoryUtil.memByteBuffer(
                mesh.vertexAddress(), mesh.vertexCount() * stride);
        org.soutalab.facet.vulkan.batch.NonQuadImmediateEmitter.Emission emission =
                this.nonQuadEmitter.stage(vertices, mesh.vertexCount(), stride, group.drawMode,
                        VulkanImmediateFormats.alphaOffset(group.formatId));
        if (emission == null) {
            return facet$delegateNonQuadToDirect(group, mesh, prepared, push);
        }
        int recordIndex = facet$recordForDirectDraw(push);
        if (recordIndex < 0) {
            this.host.batchDroppedDraws++;
            if (group.drawMode >= 0 && group.drawMode < this.host.nonQuadDroppedByMode.length) {
                this.host.nonQuadDroppedByMode[group.drawMode]++;
            }
            return false;
        }
        long variantStart = Lane2ImmediateRecorder.BATCH_TIMINGS ? System.nanoTime() : 0L;
        long ringBuffer = this.host.context.facet$frameLinearRing().buffer(this.host.frame.frameSlot);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            facet$bindTwinDraw(twin, prepared, push, stack);
            vkCmdBindVertexBuffers(this.host.frame.commandBuffer, 0, stack.longs(ringBuffer),
                    stack.longs(emission.vertexOffset));
            if (emission.indexed()) {
                vkCmdBindIndexBuffer(this.host.frame.commandBuffer, ringBuffer, emission.indexOffset,
                        VK_INDEX_TYPE_UINT32);
                org.lwjgl.vulkan.VK10.vkCmdDrawIndexed(this.host.frame.commandBuffer, emission.indexCount,
                        1, 0, 0, recordIndex);
            } else {
                org.lwjgl.vulkan.VK10.vkCmdDraw(this.host.frame.commandBuffer, emission.vertexCount, 1, 0,
                        recordIndex);
            }
        }
        // The emitter drew this group itself: the direct-draw delegations above return before this
        // point, and the record refusal returned earlier still, so this is the census's drawn half.
        if (group.drawMode >= 0 && group.drawMode < this.host.nonQuadEmittedByMode.length) {
            this.host.nonQuadEmittedByMode[group.drawMode]++;
        }
        // The binds above bypass the flush's bind cache: whatever it believes is bound no longer is.
        java.util.Arrays.fill(this.host.immediateBindCache, -1L);
        facet$noteTwinDraw(twin.family, variantStart);
        return true;
    }

    /**
     * The production {@link org.soutalab.facet.vulkan.batch.BatchPlanExecutor.DrawSink} for one segment
     * execution: binds the record-reading twins the plan's pipeline keys name and the records set with them,
     * the per-texture sets at the executor's texture change points, and re-issues each state key's command
     * state through the production issuers, so the pass viewport, scissor and bias trackers stay truthful
     * for the groups that follow the segment.
     */
    private final class BatchDrawSink implements org.soutalab.facet.vulkan.batch.BatchPlanExecutor.DrawSink {
        private final Lane2ImmediateRecorder host;
        private final MemoryStack stack;
        private BatchTwinBinding twin;
        /** The state key bindState last ran for in this execution, or -1 before the first. */
        private int boundStateKey = -1;
        /** The line width last issued in this execution; NaN before the first issue. */
        private float issuedLineWidth = Float.NaN;
        private int textureSlot = Integer.MIN_VALUE;
        private boolean textureDropped;
        /** Whether set 0 currently holds the bindless texture array (bound with an array twin). */
        private boolean arraySetBound;

        BatchDrawSink(MemoryStack stack) {
            this.host = Lane2BatchEmitter.this.host;
            this.stack = stack;
        }

        @Override
        public void bindPipeline(int pipelineKey) {
            this.twin = batchTwinBindings.get(pipelineKey);
            vkCmdBindPipeline(this.host.frame.commandBuffer, VK_PIPELINE_BIND_POINT_GRAPHICS, this.twin.pipeline);
            this.host.facet$issueFrontFace(this.twin.frontFace);
            // The records set is bound with the pipeline, at the family's own index: set 1 for the
            // texture, item, block and particle families (set 0 is the per-texture pair), set 0 for
            // the colour family, whose layout declares the records set alone. The dynamic offset is
            // read now, at execution: a store grow during the window moved the slice, and the
            // offset that names this window's records is the current one.
            vkCmdBindDescriptorSets(this.host.frame.commandBuffer, VK_PIPELINE_BIND_POINT_GRAPHICS, this.twin.layout,
                    this.twin.recordsSet, this.stack.longs(this.host.drawRecords.descriptorSet()),
                    this.stack.ints((int) this.host.drawRecords.descriptorDynamicOffset()));
            this.host.drawRecords.noteSetBound();
            if (this.twin.array) {
                // An array twin's set 0 is the texture array, bound once with the pipeline: its
                // entries name their textures in their records, so no per-texture bind follows
                // for them, and a per-texture drop verdict left over from an earlier entry of
                // this segment never applies to them.
                vkCmdBindDescriptorSets(this.host.frame.commandBuffer, VK_PIPELINE_BIND_POINT_GRAPHICS, this.twin.layout,
                        0, this.stack.longs(this.twin.arraySet), null);
                this.arraySetBound = true;
                this.textureDropped = false;
                return;
            }
            if (this.twin.recordsSet != 0 && this.textureSlot != Integer.MIN_VALUE && !this.textureDropped
                    && !this.arraySetBound) {
                // A pipeline bind disturbs the sets bound under an incompatible layout, and the executor
                // does not re-ask for the texture across a pipeline change: rebind the current texture's
                // set under this pipeline's layout before any draw reads it. Skipped when the set 0
                // currently holds the texture array (the previous entry rode in its records): the
                // executor's per-entry rule re-asks for this entry's texture right after this bind,
                // because the array entry invalidated its tracked binding.
                bindTextureSet(this.textureSlot);
            }
            // R-155: a bind can disturb dynamic state the newly bound pipeline does not declare
            // (the depth bias's VUID-07834 lesson, applied to the width): the entry that follows a
            // line-twin bind may carry the state key already bound, in which case bindState does
            // not run again and the intervening binds may have left the width disturbed - so the
            // current state's width is re-issued here, with the line pipeline actually bound.
            if (this.twin.lines && this.boundStateKey >= 0) {
                ImmediateGroup donor = batchStateDonors.get(this.boundStateKey);
                vkCmdSetLineWidth(this.host.frame.commandBuffer, donor.lineWidth);
                this.issuedLineWidth = donor.lineWidth;
            }
        }

        @Override
        public void bindTexture(int textureSlot) {
            if (this.twin.array) {
                // The executor's contract never asks for a texture while an array twin is bound
                // (the entries' flag suppresses the ask); defensively, the only set this twin
                // reads at set 0 is the array itself, so rebind that and never enter the
                // per-texture registration, eviction-check or drop procedure for it.
                vkCmdBindDescriptorSets(this.host.frame.commandBuffer, VK_PIPELINE_BIND_POINT_GRAPHICS, this.twin.layout,
                        0, this.stack.longs(this.twin.arraySet), null);
                this.arraySetBound = true;
                return;
            }
            this.textureSlot = textureSlot;
            this.textureDropped = false;
            if (this.twin.recordsSet == 0) {
                return; // the colour layout declares no texture set
            }
            bindTextureSet(textureSlot);
        }

        private void bindTextureSet(int textureSlot) {
            this.arraySetBound = false;
            BatchTextureBinding binding = batchTextureBindings.get(textureSlot);
            long descriptor = binding.descriptor;
            boolean stillCached = binding.facet$setStillCached();
            if (!stillCached) {
                // Item 699's shape, segment edition: a later group of this window rebuilt against a newer
                // wrapper and evicted the set this segment captured. Rebuild against the texture's current
                // wrapper, in the family's own form (the pair-keyed families take the drain's light map,
                // as the drain's own rebuild does); when no rebuild is available, the entries that
                // sample this texture are dropped (counted), never drawn with the retired set.
                VulkanGlTexture current = this.host.owner.facet$registry().get(textureSlot);
                long rebuilt = current == null ? 0L
                        : binding.facet$rebuild(current, this.host.lightmapTexture);
                if (rebuilt == 0L) {
                    this.textureDropped = true;
                    return;
                }
                binding.descriptor = rebuilt;
                descriptor = rebuilt;
            }
            vkCmdBindDescriptorSets(this.host.frame.commandBuffer, VK_PIPELINE_BIND_POINT_GRAPHICS, this.twin.layout, 0,
                    this.stack.longs(descriptor), null);
        }

        @Override
        public void bindState(int stateKey) {
            this.boundStateKey = stateKey;
            ImmediateGroup donor = batchStateDonors.get(stateKey);
            this.host.facet$setGroupViewport(this.stack, donor, this.host.passAreaWidth, this.host.passAreaHeight);
            boolean offsetEnabled = donor.polygonOffsetEnabled;
            float constantFactor = offsetEnabled ? donor.polygonOffsetUnits : 0.0F;
            float slopeFactor = offsetEnabled ? donor.polygonOffsetFactor : 0.0F;
            if (constantFactor != this.host.passBiasC || slopeFactor != this.host.passBiasS) {
                vkCmdSetDepthBias(this.host.frame.commandBuffer, constantFactor, 0.0F, slopeFactor);
                this.host.passBiasC = constantFactor;
                this.host.passBiasS = slopeFactor;
            }
            // R-155: the state's line width, on the bias's terms - the width is part of the state
            // tuple the key names (facet$sameBatchState compares it), so a state change is where a
            // new width takes effect. The issue is gated on the bound twin being the line variant:
            // only that pipeline declares VK_DYNAMIC_STATE_LINE_WIDTH, and setting the width while
            // a static-width twin is bound is VUID-vkCmdDrawIndexed-None-08608 at the entry's draw
            // (measured by leg-104-accept, both GPUs). A line twin bound later in the same
            // execution re-issues the current state's width at its bind (bindPipeline's seat), and
            // a state change under a bound line twin issues here, so no line draw can read a stale
            // width - the guarantee the ungated issue was trying, and failing, to keep.
            if (this.twin.lines && donor.lineWidth != this.issuedLineWidth) {
                vkCmdSetLineWidth(this.host.frame.commandBuffer, donor.lineWidth);
                this.issuedLineWidth = donor.lineWidth;
            }
        }

        @Override
        public boolean drawIndexed(int indexCount, int instanceCount, int firstIndex, int vertexOffset,
                int firstInstance) {
            if (this.textureDropped) {
                // The drop is counted here, at the seat, and answered as a drop: the
                // executor's accepted tally never takes this entry for drawn (G2-24).
                this.host.batchDroppedDraws++;
                return false;
            }
            if (this.twin.pushBytes > 0) {
                // This family's fragment stage reads part of its input from the push range, not from
                // the record (the colour fragment its alpha reference, colour and fog; the item
                // fragments the alpha reference, the tint and the fog, and the lit form the displaced
                // combine reference besides): push this entry's own record bytes - exact per entry,
                // because entries never span groups (fusion requires a shared record, so a fused
                // entry is one group's captures of one record). The bytes are read through the
                // store's own address for the record: the records live in the store's home (the
                // dedicated records pool since the ring separation), and an address computed in
                // the frame ring's mapping at the store's offset reads geometry bytes as the
                // fragment's tint and alpha reference - the panel-background defect's seat.
                long address = this.host.drawRecords.recordAddress(firstInstance);
                vkCmdPushConstants(this.host.frame.commandBuffer, this.twin.layout, VK_SHADER_STAGE_FRAGMENT_BIT, 0,
                        org.lwjgl.system.MemoryUtil.memByteBuffer(address, this.twin.pushBytes));
            }
            vkCmdDrawIndexed(this.host.frame.commandBuffer, indexCount, instanceCount, firstIndex, vertexOffset, firstInstance);
            return true;
        }
    }

    void drawPendingImmediate(Long onlyTarget) {
        long target = onlyTarget == null ? this.host.targetRegistry.mainIdentity() : onlyTarget.longValue();
        this.modelBindValid = false;
        // The window diagnostics live in their own method: with them inline this method was 8282 bytes of bytecode,
        // over HotSpot's 8000-byte HugeMethodLimit, so it was never JIT-compiled and ran interpreted - 29.9% of the
        // client thread in leg tickjfr-facet-2 (JFR frame type "Interpreted").
        this.host.reports.facet$windowDiagnostics(target);
        // InstanceDataStore.create answers null when its descriptor objects could not be created: a device
        // that cannot give a storage-buffer set keeps the per-group path, as before.
        this.host.facet$ensureDrawRecords();
        if (this.host.drawRecords != null) {
            // A window starts a fresh slice of the frame slot's ring for its records; the batch
            // capture and the direct twin draws write into it from the group loop. Selecting here makes
            // the store's lifetime the window's, like the group list it parallels, and the frame's
            // lightmap is bound into the slot's unified set 1 alongside the records.
            this.host.drawRecords.selectSlot(this.host.frame.frameSlot);
            if (this.host.lightmapTexture != null) {
                this.host.drawRecords.bindLightmap(this.host.lightmapTexture.view(), this.host.lightmapTexture.sampler(),
                        this.host.lightmapTexture.samplingLayout());
            }
        }
        try { this.host.frame.commandState.requireDraw(target); }
        catch (IllegalStateException error) { this.host.immediateStatistics.noteInvalidImmediateRecords(); throw error; }
        // The depth-bias dedup tracks command state that a pipeline bind can invalidate: binding a pipeline without
        // VK_DYNAMIC_STATE_DEPTH_BIAS in its dynamic states resets it (VUID-vkCmdDrawIndexed-None-07834, measured on
        // unified-amd: 10 violations once the unified buffer let terrain binds - VIEWPORT/SCISSOR only - interleave
        // with biased immediate groups). Forcing NaN here makes this segment's first group re-emit; the immediate
        // pipelines all declare the state, so nothing inside the loop below can invalidate it again.
        this.host.passBiasC = this.host.passBiasS = Float.NaN;
        // OPT-12: the pipeline/descriptor/vertex/index binds the flush dedups below track the same command state -
        // whatever ran between this window and the last (terrain, the previous pass, a blit) bound other values, so
        // the cache is only valid inside one drawPendingImmediate segment.
        java.util.Arrays.fill(this.host.immediateBindCache, -1L);
        this.host.closeCurrentImmediateGroup();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // 256, not 208: the lit ITEM pipeline's block is five lighting vec4 (128..207), the light-map coordinate
            // pair at 208..215 and the fog block at 224..255, and every other pipeline clamps to its own declared range
            // when it pushes. The buffer was 208 while the light-coordinate write below targets 208 and 212, so drawing
            // any group that carried light-map coordinates - the model and item batches, exactly - threw
            // IndexOutOfBoundsException out of the window flush; the catch then cleared the whole immediate queue, which
            // is the measured reason id4/id9 were accepted and never drawn (windowFlushFailures=64,
            // windowFlushDroppedBatches=9680, drawnByFormat id4=0 id9=0).
            ByteBuffer push = stack.calloc(256);
            // Compaction rather than iterator.remove(): removing each drawn or retired group shifted the remaining
            // tail left, so a flush that drew N of M groups cost O(N*M) array moves. The groups that stay are collected
            // into keptImmediateGroups in order - the draw order is the list order, so order must be preserved - and
            // the list is rebuilt once at the end. Iterating by index is safe because nothing in the body mutates
            // immediateGroups; the moves go to retiredImmediateGroups and recordedImmediateGroups.
            this.host.keptImmediateGroups.clear();
            java.util.List<ImmediateGroup> groups = this.host.immediateGroups;
            // Merge census: how many of this frame's groups could share one command (same pipeline variant, descriptor
            // set, viewport and scissor) and how many of them borrow their vertices from the frame arena rather than
            // owning a buffer. That pair is the go/no-go for folding the group loop into one indirect draw, and it costs
            // a hash lookup per group while the switch is on.
            long censusStartNanos = Lane2ImmediateRecorder.MERGE_CENSUS ? System.nanoTime() : 0L;
            it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap censusRuns =
                    Lane2ImmediateRecorder.MERGE_CENSUS ? new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap() : null;
            java.util.Set<Integer> censusPipelines = Lane2ImmediateRecorder.MERGE_CENSUS ? new java.util.HashSet<Integer>() : null;
            int censusArenaBacked = 0;
            // Arrival order. The material reorder that used to be here (and its `sortOpaque` switch) is gone: the ABBA
            // A/B in docs/verification-traps.md read ON 2.538 ms against OFF 2.508 ms, 1.2% worse, because the groups'
            // push constants (the matrices) differ even when their pipeline and descriptor do not, so reordering formed
            // no longer run and only paid the sort. Its re-entry condition - records that carry the push block, so a
            // reorder can actually form runs - is the indirect path's, not this loop's.
            for (int orderIndex = 0; orderIndex < groups.size(); orderIndex++) {
                if (Lane2ImmediateRecorder.SKIP_TEXTURE_IDS != null && Lane2ImmediateRecorder.SKIP_TEXTURE_IDS.contains(groups.get(orderIndex).texture)) {
                    // Measurement switch: drop only the draws that sample the named textures, so a picture that loses
                    // one element names the draws that put it there. Nothing else about the batch changes.
                    continue;
                }
                int groupIndex = orderIndex;
                if (org.soutalab.facet.vulkan.FramePassTimings.countsCallsEnabled()) {
                    // This counter was added for the KPI and is read from the frame report; it is not worth an atomic
                    // increment per group unless the counts are being read. The same switch the bracket counts use.
                    org.soutalab.facet.vulkan.DrawCounters.noteImmediateGroup();
                }
                ImmediateGroup group = groups.get(groupIndex);
                // The sky plane's own group, identified by the one shape only it has: POSITION, 676 vertices. The
                // predicate is not gated on the census: the poison and no-fog switches below are diagnostics of this
                // same group, and gating them on a second property meant a leg that set only the switch changed
                // nothing at all - the shape a diagnostic must never have, because "no change in the picture" then
                // reads as "the hypothesis is wrong" when the switch was never consulted.
                boolean skyGroup = group.formatId == 7 && group.mesh != null
                        && group.mesh.vertexCount() == 676;
                if (skyGroup && Lane2ImmediateRecorder.SKY_CENSUS) {
                    facet$noteSkyGroupState(group, target);
                }
                if (facet$drawGroupPrelude(group, target)) {
                    continue;
                }
                VulkanDynamicMesh mesh = group.mesh;
                if (Lane2ImmediateRecorder.MERGE_CENSUS) {
                    // One key per (variant, set, viewport, scissor) run: the number of distinct keys is the number of
                    // commands the frame would need, and the run count is the number of commands it records today.
                    // The prepared handle is (pipeline, descriptor set) chosen when the group closed, so it is the
                    // identity that decides whether two groups can share a command.
                    // Identity of what a run would have to share. With CENSUS_BY_PIPELINE the key drops the descriptor
                    // and keeps only the pipeline, which is the run count a design that makes every group share one
                    // descriptor set would reach - the number section 11.5 needs before anyone builds it.
                    Object runIdentity = Lane2ImmediateRecorder.CENSUS_BY_PIPELINE ? group.prepared.pipeline : group.prepared;
                    long runKey = (((long) System.identityHashCode(runIdentity)) * 31L
                            + System.identityHashCode(group.target)) * 31L + group.viewportHash();
                    if (Lane2ImmediateRecorder.CENSUS_BY_PIPELINE) {
                        // Distinct pipelines in this window: the draw count a design that sorts by pipeline and shares one
                        // descriptor set would reach, which adjacency alone cannot show (alternating states keep runs at 1
                        // however few pipelines they come from).
                        censusPipelines.add(Integer.valueOf(System.identityHashCode(group.prepared.pipeline)));
                    }
                    censusRuns.put(runKey, censusRuns.get(runKey) + 1);
                    if (mesh != null && mesh.isArenaBorrow()) {
                        censusArenaBacked++;
                    }
                }
                if (mesh.isEmpty()) throw new IllegalStateException("accepted empty mesh");
                PreparedImmediate prepared = group.prepared;
                // The 260 lines between here and grpPrep - descriptor and texture resolution plus the rebuild decisions -
                // were the largest unbracketed stretch of the group loop, and the draw-skipped A/B left 1.5 ms of
                // per-group work without a name on it. No early exit crosses this range.
                org.soutalab.facet.vulkan.FramePassTimings.begin("rcPrepared");
                facet$drawGroupCensusHead(group, mesh, prepared);
                prepared = facet$resolveGroupDescriptor(group, prepared);
                if (prepared == null) {
                    // Refused at the resolve: the segment in front of the group executes, its queued
                    // clears record, and the group retires undrawn - the refusal itself was counted
                    // and reported by the resolve.
                    facet$flushBatchSegment();
                    this.host.facet$recordQueuedClearsInPass(group.postClears, group.target);
                    this.host.frame.retiredImmediateGroups.add(group);
                    this.host.immediateStatistics.noteImmediateGroupsDiscarded();
                    continue;
                }
                org.soutalab.facet.vulkan.FramePassTimings.end("rcResolve");
                org.soutalab.facet.vulkan.FramePassTimings.begin("rcPush");
                facet$fillGroupPushBlock(group, push, skyGroup);
                // The batch's own viewport, applied as the drawable sub-rect GL would have used. Without this the
                // pipeline's baked-in viewport (set once per pass by setViewportAndScissor) would draw a 256x256 GUI
                // batch across the whole target - wrong pixels, which is why the batch used to be refused instead.
                // The outer stack owns the reusable push-constant block for the entire flush.
                // Native bind arrays, descriptor handles and group viewport structs are transient,
                // however: retaining them across thousands of E2E item/model groups exhausted
                // LWJGL MemoryStack (OutOfMemoryError: Out of stack space at bindAndDraw).
                // Bound the lifetime to ONE group. All vkCmd* calls synchronously consume these
                // parameter arrays before this scope ends; Vulkan owns the recorded handles.
                // The bound is the try itself, not this comment: a later perf refactor rewrote the
                // block as a bare block and kept the words, so the transients accumulated on the
                // flush's one frame again - measured on the shipped 0.3.0 jar, whose fatal window
                // held 4,685 groups (a 256-table enchanting sheet; the run's own
                // FACET_MODELVIEW_EXACT line reads groups=4685), and 4,685 bind arrays of 16
                // bytes alone exceed the 64 KiB default stack. The shape is pinned by
                // scripts/cpu-contract/immediate_group_stack_scope_check.py.
                long groupDrawStart = Lane2ImmediateRecorder.BATCH_TIMINGS ? System.nanoTime() : 0;
                boolean batchCaptured = false;
                // Set inside the draw block below once the route is known: whether any route actually
                // drew this group. The accounting after the block gates the drawn counters on it, so a
                // group a fallback dropped is not counted as drawn (drawpath audit DP-12).
                boolean groupDrew = false;
                org.soutalab.facet.vulkan.FramePassTimings.end("rcPrepared");
                org.soutalab.facet.vulkan.FramePassTimings.begin("grpPrep");
                org.soutalab.facet.vulkan.FramePassTimings.end("rcPush");
                org.soutalab.facet.vulkan.FramePassTimings.begin("rcViewport");
                try (MemoryStack groupStack = MemoryStack.stackPush()) {
                    if (this.batchSegmentOpen && !facet$batchEligible(group, mesh, prepared)) {
                        // This group will not be captured (the draw site decides finally, after the probe
                        // borrow): a segment open in front of it executes here, before this group's own
                        // viewport issuance, so no command state has to be re-issued after it.
                        facet$flushBatchSegment();
                    }
                    this.host.facet$setGroupViewport(groupStack, group, this.host.passAreaWidth, this.host.passAreaHeight);
                    // After the viewport and before the draw: the read-back records what the command will actually fetch
                    // from the group's slice, which is the one fact the accept-time reads cannot supply.
                    this.host.highlightProbe.facet$probeReadBack(group, mesh);
                    prepared = this.host.highlightProbe.facet$probeBorrowPipeline(group, prepared);
                    // BH-11: GL's polygon offset, applied as this group's depth bias. It is command state - one
                    // pipeline serves every offset the game sets, which is why the pipelines declare
                    // VK_DYNAMIC_STATE_DEPTH_BIAS and depthBiasEnable. The two names are swapped between the APIs: GL's
                    // units is Vulkan's constant factor and GL's factor is Vulkan's slope factor, with the sign carrying
                    // across unchanged (smaller is nearer in both). Block entities and the break overlay are the callers:
                    // with the offset dropped, the TESR and the block face it sits on z-fight. Issued only when the game
                    // has actually called glPolygonOffset, so a scene that never uses it pays one branch.
                    // The group's own captured offset, not the live record: vanilla enables the offset around the break
                    // overlay's draws and disables it immediately after, so a group flushed later used to read the
                    // disabled state and draw the overlay with no bias at all (measured: 62 glPolygonOffset calls, the
                    // overlay in the frame, and immediateDepthBiasedGroups=0).
                    this.host.facet$issueGroupDepthBias(group);
                    // R-155: the group's line width, beside the bias - the line pipeline declares it
                    // dynamic, and the direct draws below run under the state issued here.
                    this.host.facet$issueGroupLineWidth(group, prepared);
                    // Merging a run of consecutive groups into one draw was the last structural idea for this loop and it
                    // is not available: every group pushes its own matrices, so two groups only share a draw when their
                    // push-constant blocks are byte-identical, which in the world window means groups that share a
                    // transform (many UI batches, few entity ones). The census that would have justified it is therefore a
                    // measurement of push-block equality, not of pipeline and buffer adjacency. What remains is two driver
                    // calls per group (one push, one draw) with the binds, viewport and depth bias already deduped above -
                    // the group loop's 0.7 ms p50 for ~334 groups is close to that floor, and cutting it further means
                    // offering fewer groups rather than drawing them more cheaply.
                    Object pipeline = prepared.pipeline;
                    // How long a run of packets shares pipeline and descriptor: the ceiling on what one indirect
                    // multi-draw could collapse, measured before anything is built to exploit it.
                    this.host.packetRunCensus.observe(pipeline, prepared.descriptor);
                    // grpPrep/grpDraw split the flush's per-group cost: the flush is 3.3 ms p50 for ~334 groups on
                    // the dense scene (winRecord 2.8 of it), and the questions are "which half" and "is it the
                    // driver call or our own state preparation". Both brackets nest inside winRecord.
                    org.soutalab.facet.vulkan.FramePassTimings.end("grpPrep");
                    org.soutalab.facet.vulkan.FramePassTimings.end("rcViewport");
                    org.soutalab.facet.vulkan.FramePassTimings.begin("grpDraw");
                    batchCaptured = facet$tryCaptureBatchGroup(group, mesh, prepared, push);
                    boolean fallbackDrawn = false;
                    if (!batchCaptured) {
                        if (facet$flushBatchSegment()) {
                            // The segment's execution re-issued command state per entry, ending on its last
                            // entry's: this group's own viewport and depth bias, issued above for the draw
                            // below, are issued again so the draw reads its own state, not the segment's.
                            this.host.facet$setGroupViewport(groupStack, group, this.host.passAreaWidth, this.host.passAreaHeight);
                            this.host.facet$issueGroupDepthBias(group);
                            this.host.facet$issueGroupLineWidth(group, prepared);
                        }
                        if (prepared.pipeline instanceof VulkanImmediateParticleRecordsPipeline) {
                            // The family's per-group form is gone (Stage 5 S5-3): an uncaptured particle
                            // group is drawn through its twin directly - never dropped silently.
                            fallbackDrawn = facet$drawParticleGroupFallback(group, mesh, prepared, push);
                        } else if (group.drawMode != org.lwjgl.opengl.GL11.GL_QUADS) {
                            // A non-quad group is re-expanded by its one draw mode through the
                            // non-quad emitter (Stage 5 stage 6): the mesh's own index stream is
                            // the accept path's per-batch expansions concatenated, which is not
                            // one mode's expansion of the group's vertices.
                            if (group.drawMode >= 0 && group.drawMode < this.host.nonQuadOfferedByMode.length) {
                                this.host.nonQuadOfferedByMode[group.drawMode]++;
                            }
                            fallbackDrawn = facet$emitNonQuadGroup(group, mesh, prepared, push);
                        } else {
                            // The generalized one-group direct twin draw (Stage 5 stage 6): every
                            // family's fallback since the per-group forms were deleted.
                            fallbackDrawn = facet$drawGroupDirect(group, mesh, prepared, push);
                        }
                    }
                    if (this.host.selectionMatrixDump != null && fallbackDrawn
                            && group.formatId == VulkanImmediateFormats.POSITION_COLOR
                            && group.drawMode == org.lwjgl.opengl.GL11.GL_LINE_STRIP
                            && pipeline instanceof VulkanImmediateColourRecordsPipeline
                            && group.target == this.host.targetRegistry.mainIdentity()) {
                        this.host.selectionMatrixDump.noteDraw(this.host.frame.frameId, mesh, push,
                                this.host.passVpX, this.host.passVpY, this.host.passVpW, this.host.passVpH);
                    }
                    if (!batchCaptured && !fallbackDrawn) {
                    // No third route remains: a mod program's own Draw form was the only pipeline
                    // that reached this branch, and it retired with VulkanModProgramPipeline
                    // (ruling step 5). A group here was dropped by a fallback and is counted in
                    // batchDroppedDraws; the bracket still closes, so the next group's timing is
                    // not charged with this group's remainder.
                    org.soutalab.facet.vulkan.FramePassTimings.end("grpDraw");
                    }
                    if (fallbackDrawn || batchCaptured) {
                        // The bracket has to close on both paths. It used to close only inside the direct branch, so
                        // a group a fallback consumed left grpDraw open and the next group's begin restarted
                        // it - the reported grpDraw then held the whole remainder of the loop, which is how a
                        // 112-group frame read 1.0 ms (8.9 us a group) against the ~2.5 us the same loop measures
                        // when every group takes the direct path. A batch-captured group closes it the same way:
                        // its draw records later, at the segment's flush, under the segment's own accounting.
                        org.soutalab.facet.vulkan.FramePassTimings.end("grpDraw");
                    }
                    // The two routes that draw a group: captured into a segment (the draw records at the
                    // segment's flush) or drawn by a twin fallback. A group neither drew was dropped by
                    // a fallback and counted in batchDroppedDraws; the sky census here and the drawn
                    // accounting after this block both gate on this, so the drop is not also counted as
                    // a draw (drawpath audit DP-12).
                    groupDrew = batchCaptured || fallbackDrawn;
                    if (skyGroup && groupDrew) {
                        // Reached only after the draw was issued (indirect or direct), so the suffix is the fact the
                        // offer census could not supply.
                        if (Lane2ImmediateRecorder.SKY_CENSUS) {
                            this.host.skyGroupStateThisFrame = this.host.skyGroupStateThisFrame + " drawn=1";
                        }
                        // Counted for the frame probe: the frame image's own sky band beside the number of draws that
                        // were issued for it is what separates "the draw never happened" from "it happened and the
                        // image does not hold it".
                        this.host.skyDrawsThisFrame++;
                        // Where in the frame the plane is drawn: a draw that lands before the frame's own clear is
                        // erased by it, and the picture then shows the clear colour - which is the fog colour, the same
                        // value a fully fogged plane would have. The clear count is the frame target's, so this says
                        // whether the clear had already been applied when the plane's command was recorded.
                        if (Lane2ImmediateRecorder.SKY_FRAME_PROBE >= 0L && this.host.frame.frameId >= Lane2ImmediateRecorder.SKY_FRAME_PROBE
                                && this.skyDrawProbeLines < Lane2ImmediateRecorder.SKY_FRAME_PROBE_LIMIT) {
                            this.skyDrawProbeLines++;
                            GllessFrameTarget probeTarget = this.host.offTargetTarget();
                            System.out.println("[Facet] FACET_SKY_DRAW frame=" + this.host.frame.frameId
                                    + " clears=" + (probeTarget == null ? -1 : probeTarget.clearsApplied())
                                    + " colourClears=" + (probeTarget == null ? -1 : probeTarget.colourClearsApplied())
                                    + " windowsThisFrame=" + this.host.immediateStatistics.immediateWindowsThisFrame()
                                    + " inPass=" + this.host.frame.commandState.inRenderPass()
                                    + " target=" + (group.target == target)
                                    + " batches=" + group.batches
                                    + " vertices=" + (group.mesh == null ? -1 : group.mesh.vertexCount()));
                        }
                    }
                }
                facet$drawGroupCensusTail(group, mesh, prepared, target, skyGroup, groupDrew,
                        batchCaptured, groupDrawStart);
            }
            // The window's last batch segment has no following group to close it.
            facet$flushBatchSegment();
            if (Lane2ImmediateRecorder.GROUP_CENSUS) {
                StringBuilder census = new StringBuilder();
                String[] families = {"texture", "litItem", "unlitItem", "colour", "other"};
                for (int i = 0; i < this.host.groupCensusCounts.length; i++) {
                    if (this.host.groupCensusCounts[i] == 0) {
                        continue;
                    }
                    int family = i / 4;
                    int state = i % 4;
                    census.append(' ').append(families[family]).append((state & 2) != 0 ? "/blend" : "/opaque")
                            .append((state & 1) != 0 ? "+dw" : "-dw").append('=').append(this.host.groupCensusCounts[i]);
                }
                System.out.println("[Facet] FACET_GROUP_COMPOSITION groups=" + this.host.groupCensusMain + census);
                java.util.Arrays.fill(this.host.groupCensusCounts, 0L);
                this.host.groupCensusMain = 0;
            }
            if (Lane2ImmediateRecorder.GROUP_CENSUS) {
                // The batch route's own evidence (S5-2): how many groups the drain captured into segments,
                // how many fell back after an attempt, and the two loss counters. Cumulative over the run.
                System.out.println("[Facet] FACET_BATCH_ROUTE captured=" + this.batchCapturedGroups
                        + " arrayCaptured=" + this.batchArrayCapturedGroups
                        + " fallback=" + this.batchFallbackGroups
                        + " droppedDraws=" + this.host.batchDroppedDraws
                        + " discardedSegments=" + this.host.batchDiscardedSegments
                        + " batcherDropped=" + (this.batchBatcher == null ? -1 : this.batchBatcher.droppedCaptures()));
            }
            if (Lane2ImmediateRecorder.MERGE_CENSUS) {
                int largest = 0;
                for (it.unimi.dsi.fastutil.ints.IntIterator counts = censusRuns.values().iterator();
                        counts.hasNext(); ) {
                    largest = Math.max(largest, counts.nextInt());
                }
                System.out.println("[Facet] FACET_MERGE_CENSUS frame=" + this.host.frame.frameId
                        + " groups=" + groups.size() + " distinctPipelines="
                        + (censusPipelines == null ? -1 : censusPipelines.size())
                        + " mergeableRuns=" + censusRuns.size()
                        + " largestRun=" + largest + " arenaBackedGroups=" + censusArenaBacked
                        + " censusMillis=" + ((System.nanoTime() - censusStartNanos) / 1_000_000L));
            }

            // The last model run of the segment has no following draw to end its sequence.
            this.host.facet$flushPendingModelRun();
            // Rebuild immediateGroups as only the kept groups, in order. Drawn and retired groups were moved to their
            // own lists during the pass; what remains in keptImmediateGroups is exactly the other-target groups the
            // old iterator.remove() would have left behind, in the same order. Through the stamping helper: the cached
            // per-target count has to see that the drawn groups left the queue.
            this.host.facet$retainQueuedImmediateGroups(this.host.keptImmediateGroups);
            // The window counter is what is still queued, recomputed here rather than kept by per-group decrements:
            // groups retired without drawing (stale target, stale world, self-composite) never decremented it, so it
            // drifted upward, and the per-group model replays - decremented at draw but never counted at accept - had
            // been hiding the drift. With model replays drawn as instance runs the drift reached the flush threshold
            // and the window was flushed on almost every offer (leg prof-modelinst-1: 138 windows a frame, not 5).
            // The counting predicate is the same split the accept addition and the draw subtraction apply, so the
            // never-counted families (model runs, and flight A1's exempt retained groups) stay out here too.
            int stillQueued = 0;
            for (int i = 0; i < groups.size(); i++) {
                ImmediateGroup kept = groups.get(i);
                if (Lane2ImmediateRecorder.facet$countsTowardPendingIndices(kept)) {
                    stillQueued += kept.mesh.indexCount();
                }
            }
            this.host.pendingImmediateIndices = stillQueued;
            // Back to the pass's own rectangle: the groups above may have narrowed it, and whatever is drawn after this
            // flush - terrain, another pass, the final blit - expects the target's viewport, not the last GUI batch's.
            if (this.host.groupViewportNarrowed) {
                this.host.groupViewportNarrowed = false;
                this.host.setViewportAndScissor(stack, this.host.passAreaWidth, this.host.passAreaHeight);
            }
        }
    }

    /**
     * The sky group's census state, taken before any of the skip paths in the prelude, so a group
     * that never reaches a draw still reports the matrices it would have been drawn with - and the
     * missing "drawn=1" suffix is then the answer to "was it drawn". Phase helper of
     * {@link #drawPendingImmediate(Long)}: the method is split so each phase stays under the JIT
     * huge-method limit (see the window-diagnostics note there).
     */
    private void facet$noteSkyGroupState(ImmediateGroup group, long target) {
        // The state is taken here, before any of the skip paths below, so a group that never reaches a
        // draw still reports the matrices it would have been drawn with - and the missing "drawn=1"
        // suffix is then the answer to "was it drawn".
        this.host.skyGroupStateThisFrame = "target=" + (group.target == target)
                // ITEM 383: "target=" is only "this group belongs to this flush"; the captured identity
                // and the main identity are what say WHERE it went (R5).
                + " tgt=0x" + Long.toHexString(group.target)
                + " flush=0x" + Long.toHexString(target)
                + " main=0x" + Long.toHexString(this.host.targetRegistry.mainIdentity())
                + " isMain=" + this.host.targetRegistry.currentIsMain()
                + " batches=" + group.batches
                + " proj=" + Lane2ImmediateRecorder.facet$round3(group.projection[0]) + ","
                + Lane2ImmediateRecorder.facet$round3(group.projection[5]) + ","
                + Lane2ImmediateRecorder.facet$round3(group.projection[10]) + ","
                + Lane2ImmediateRecorder.facet$round3(group.projection[14])
                + " mvT=(" + Lane2ImmediateRecorder.facet$round3(group.modelView[12]) + ","
                + Lane2ImmediateRecorder.facet$round3(group.modelView[13]) + ","
                + Lane2ImmediateRecorder.facet$round3(group.modelView[14]) + ")"
                + " fog=" + (group.fog == null ? "none"
                        : ((int) group.fog[0]) + "/" + group.fog[2] + "/" + group.fog[3])
                // The colour and the pipeline state are the two inputs the matrices do not cover: a plane
                // drawn with the fog colour as its own colour is flat whatever the fog does, and a plane
                // whose cull or depth state moved is a different picture with identical matrices.
                + " colour=" + (group.color == null ? "null"
                        : Lane2ImmediateRecorder.facet$round3(group.color[0]) + "," + Lane2ImmediateRecorder.facet$round3(group.color[1]) + ","
                        + Lane2ImmediateRecorder.facet$round3(group.color[2]) + "," + Lane2ImmediateRecorder.facet$round3(group.color[3]))
                + " state=" + (group.state == null ? "null"
                        : "blend" + group.state[0] + " depthTest" + group.state[3]
                        + " depthWrite" + group.state[4] + " cull" + group.state[5]
                        + " alphaRef" + Float.intBitsToFloat(group.state[6])
                        + " depthFunc" + group.state[7] + " mask" + group.state[11])
                + " viewport=" + (group.viewportValues == null ? "null"
                        : group.viewportValues[0] + "," + group.viewportValues[1] + ","
                        + group.viewportValues[2] + "," + group.viewportValues[3])
                + " pipeline=" + (group.prepared == null ? "null"
                        : Integer.toHexString(System.identityHashCode(group.prepared.pipeline)));
    }

    /**
     * The group loop's gate phase: the segment and model-run flushes a non-model group is preceded
     * by, the other-target keep, the self-composite drop and the two stale-stamp retirements, and
     * the model-run draw itself. {@return true when the group is fully handled and the caller
     * continues with the next group}. Phase helper of {@link #drawPendingImmediate(Long)}.
     */
    private boolean facet$drawGroupPrelude(ImmediateGroup group, long target) {
        if (group.target == target && group.modelRun == null) {
            // A captured segment in front of this group executes before the model run it precedes.
            facet$flushBatchSegment();
            this.host.facet$flushPendingModelRun();
            // Anything that is not a model run binds its own pipeline and set; the model bind cache may only be
            // trusted while the immediately preceding draw was a model run.
            this.modelBindValid = false;
        }
        if (group.target != target) {
            // Kept for its own pass, and now counted: this is the site the counter's name describes, and
            // without an increment here a "kept" group and a "dropped" one both read as zero. It counts
            // keep-events, like the pass-boundary counter counts boundary events, so a group held across
            // three flushes raises it three times.
            this.host.keptImmediateGroups.add(group);
            this.host.immediateStatistics.noteImmediateGroupsKeptForOtherTargets();
            return true;
        }
        org.soutalab.facet.vulkan.FramePassTimings.begin("rcResolve");
        if (Lane2ImmediateRecorder.SELF_COMPOSITE_SKIP && (this.host.facet$isSelfCompositeGroup(group)
                || this.host.facet$isPairSelfCompositeGroup(group))) {
            // The game's finished-frame composite, sampling the image it is about to be drawn into. Dropped by
            // name rather than drawn: see SELF_COMPOSITE_SKIP for the measurement that makes this the repair
            // and facet$isScreenSelfComposite for the three shapes the same rule had in 2026-10-11.
            // A captured segment in front of this group executes before its queued clears record.
            facet$flushBatchSegment();
            this.host.facet$recordQueuedClearsInPass(group.postClears, group.target);
            this.host.frame.retiredImmediateGroups.add(group);
            this.host.immediateStatistics.noteSelfCompositeSkips();
            return true;
        }
        if (group.stamp != null) {
            GroupStamp stamp = group.stamp;
            if (stamp.targetGeneration != this.host.targetRegistry.generation()) {
                // Recorded against a frame target that has since been destroyed: its pipeline and render pass are
                // gone, so drawing it would bind the wrong thing. Retired without drawing and counted; the mesh is
                // freed by the next completion drain, which is safe because this group was never submitted.
                facet$flushBatchSegment();
                this.host.facet$recordQueuedClearsInPass(group.postClears, group.target);
                this.host.frame.retiredImmediateGroups.add(group);
                this.host.immediateStatistics.noteGroupsStaleTargetGeneration();
                this.host.immediateStatistics.noteImmediateGroupsDiscarded();
                return true;
            }
            if (stamp.worldEpoch != this.host.worldEpoch) {
                // Accepted under a world that has since been torn down. A captured model group's mesh is owned by
                // the model mesh it was lent from, and the world teardown has already released those, so drawing
                // this would read freed geometry. The target-generation stamp cannot see that: a frame target
                // survives a world change. Retired without drawing and counted; the mesh is freed by the next
                // completion drain, which is safe because the group was never submitted.
                facet$flushBatchSegment();
                this.host.facet$recordQueuedClearsInPass(group.postClears, group.target);
                this.host.frame.retiredImmediateGroups.add(group);
                this.host.immediateStatistics.noteGroupsStaleWorldEpoch();
                this.host.immediateStatistics.noteImmediateGroupsDiscarded();
                return true;
            }
        }
        if (group.modelRun != null) {
            // A captured segment in front of this group executes before the model run it precedes.
            facet$flushBatchSegment();
            this.host.modelReplay.facet$drawModelRun(group);
            this.host.frame.gpuMark("run");
            // A model run is drawn from the replay's own instance buffer, but it is still a group in the queue
            // and a clear can ride it exactly as it rides a mesh group. This path used to `continue` past the
            // replay, so a clear attached to a model-run group was silently dropped - invisible while the
            // ordering flush emptied the queue before every clear, and a lost clear the moment a clear is
            // allowed to ride the queue (CLEAR_DEFER).
            if (group.postClears != null) {
                this.host.facet$recordQueuedClearsInPass(group.postClears, group.target);
                this.host.frame.gpuMark("pass-clear");
                group.postClears = null;
            }
            return true;
        }
        return false;
    }

    /**
     * The group loop's census head: the splash-source census, the item and menu group censuses and
     * the mirror-draw line. Read-only against the group; every counter it feeds is a field. Phase
     * helper of {@link #drawPendingImmediate(Long)}.
     */
    private void facet$drawGroupCensusHead(ImmediateGroup group, VulkanDynamicMesh mesh,
            PreparedImmediate prepared) {
        // The panorama's per-draw line: the id the group recorded, the descriptor key it was prepared with,
        // the key the registry resolves for that id now, the size of that wrapper, and which path filled the
        // mirror. The question left is whether the descriptor at the draw samples the recorded id's mirror or
        // another texture's, and these five facts answer it from one artifact.
        if (Lane2ImmediateRecorder.SPLASH_CENSUS && group.formatId == 2 && group.texture != 0) {
            // The owner census: how many format-2 groups sample a mirror that the splash's own DynamicTexture
            // filled. The panorama's faces are drawn with texture 8, whose mirror came from
            // SplashProgress.drawVanillaScreen - a 256x256 white canvas - so this counter is what says how
            // much of the GUI's traffic is sampling the splash's leftover rather than the panorama's sheets.
            //
            // Behind a switch, because it is the one per-group registry lookup left in the draw loop that no
            // draw decision reads: it feeds one counter and arms one one-shot readback. The lookup is a hash
            // under the registry's monitor, paid on every format-2 group of every window, and format 2 is 18%
            // of the accepted batches on the measured scene. The counter it feeds is printed by the
            // diagnostics line, so a run that wants it asks for it.
            int mirrorFlags = this.host.owner.facet$registry().facet$mirrorSourceFlags(group.texture);
            if ((mirrorFlags & 1) != 0 && this.host.targetStatistics.splashSourcedGroups() < Integer.MAX_VALUE) {
                this.host.targetStatistics.noteSplashSourcedGroups();
            }
            // A group that samples a published frame texture reads the chain pair through the renderer's own
            // wrapper. What the pair held *at that draw* is the one fact the present-time dumps cannot give:
            // they read it many windows later, after the game has drawn the framebuffer again. This arms a
            // single readback at the next window boundary, which is the earliest point outside a render pass.
            if ((mirrorFlags & 2) != 0) {
                this.host.splashPairAfterCompositeArmed = true;
            }
        }
        // Menu-phase group census: which texture each group recorded, against the two sources the texture can
        // come from. The panorama's faces are the measured case - 384 rotated quads a frame, mostly white in the
        // picture - and the question is whether the group carries the panorama sheet's name or the splash
        // canvas's (the mirror and the stub keep separate last-bind values, so a capture that reads one for a
        // bind only the other saw would show exactly this).
        // Which groups the item pipeline actually draws: 124 of the frame's 194 draws are item draws, and a
        // bare world should not need that many. One bounded line each says what they are (format, texture,
        // batch count, vertices) instead of guessing from the material names.
        if (Lane2ImmediateRecorder.ITEM_CENSUS && this.itemCensus < Lane2ImmediateRecorder.ITEM_CENSUS_LIMIT
                && group.prepared.pipeline instanceof VulkanImmediateItemRecordsPipeline) {
            this.itemCensus++;
            System.out.println("[Facet] FACET_ITEM_GROUP n=" + this.itemCensus
                    + " frame=" + this.host.frame.frameId + " format=" + group.formatId
                    + " texture=" + group.texture + " batches=" + group.batches
                    + " verts=" + mesh.vertexCount() + " target=" + group.target
                    + " worldPass=" + this.host.worldPassActive);
        }
        if (this.menuGroupCensus < 24 && !this.host.worldPassActive) {
            this.menuGroupCensus++;
            System.out.println("[Facet] FACET_MENU_GROUP frame=" + this.host.frame.frameId
                    + " texture=" + group.texture + " format=" + group.formatId
                    + " batches=" + group.batches + " verts=" + mesh.vertexCount()
                    + " mirrorBound=" + this.host.immediateState.boundTextureName()
                    + " target=" + group.target
                    + " mirrorSource=" + this.host.owner.facet$registry().facet$mirrorSourceFor(group.texture));
        }
        if (group.formatId == 2 && this.mirrorDrawLogs < Lane2ImmediateRecorder.MIRROR_DRAW_LOG_LIMIT) {
            this.mirrorDrawLogs++;
            VulkanGlTexture bound = this.host.owner.facet$registry().get(group.texture);
            System.out.println("[Facet] FACET_MIRROR_DRAW frame=" + this.host.frame.frameId
                    + " groupTexture=" + group.texture
                    + " preparedKey=0x" + Long.toHexString(prepared.textureKey)
                    + " resolvedKey=0x" + Long.toHexString(bound == null ? 0L : bound.key())
                    + " resolvedSize=" + (bound == null ? "none" : bound.width() + "x" + bound.height())
                    + " descriptor=0x" + Long.toHexString(prepared.descriptor)
                    + " mirrorSource=" + this.host.owner.facet$registry().facet$mirrorSourceFor(group.texture)
                    + " target=" + group.target + " batches=" + group.batches
                    // The view the descriptor samples, against the view the live pair has, and whether the
                    // wrapper stands for that pair at all. A group whose key is current can still hold a view
                    // of another image - `standsFor` is the only fact that separates "samples the pair" from
                    // "samples something that happens to be white", which is the loading screen's open
                    // question. `drawnSoFar` orders this draw against the pass clear and the other passes.
                    + " view=0x" + Long.toHexString(bound == null ? 0L : bound.view())
                    + " pairView=0x" + Long.toHexString(this.host.facet$livePairView())
                    + " pairImage=0x" + Long.toHexString(this.host.facet$livePairImage())
                    + " standsForLivePair=" + (bound != null && this.host.facet$livePairImage() != 0L
                            && bound.standsFor(this.host.facet$livePairImage(), this.host.facet$livePairView(),
                                    this.host.targetWidth, this.host.targetHeight))
                    + " layout=" + (bound == null ? -1 : bound.foreignLayout())
                    + " uvRange=" + PixelSignatures.facet$meshVertexPreview(mesh)
                    // The two places a horizontal flip can live downstream of the vertices: the group's own
                    // projection diagonal (a negative m00 mirrors x) and the texture matrix the vertex shader
                    // applies when u_TexB.z > 0.5 (a negative u_TexA.x mirrors the sample). Both are printed
                    // beside the vertex coordinates, so "the geometry is right" and "the draw is right" stop
                    // being the same statement.
                    + " projDiag=" + Lane2ImmediateRecorder.round3(group.projection == null ? 0.0f : group.projection[0]) + ","
                    + Lane2ImmediateRecorder.round3(group.projection == null ? 0.0f : group.projection[5])
                    + " texMat=" + (group.texMatrix == null ? "none"
                            : (Lane2ImmediateRecorder.round3(group.texMatrix[0]) + "," + Lane2ImmediateRecorder.round3(group.texMatrix[1]) + ","
                                    + Lane2ImmediateRecorder.round3(group.texMatrix[2]) + "," + Lane2ImmediateRecorder.round3(group.texMatrix[3]) + ","
                                    + Lane2ImmediateRecorder.round3(group.texMatrix[4]) + "," + Lane2ImmediateRecorder.round3(group.texMatrix[5])))
                    + " fog=" + (group.fog == null ? "none"
                            : ("mode=" + (int) group.fog[0] + ",colour=" + Lane2ImmediateRecorder.round3(group.fog[4]) + ","
                                    + Lane2ImmediateRecorder.round3(group.fog[5]) + "," + Lane2ImmediateRecorder.round3(group.fog[6]) + ",start="
                                    + Lane2ImmediateRecorder.round3(group.fog[2]) + ",end=" + Lane2ImmediateRecorder.round3(group.fog[3])))
                    + " drawnSoFar=" + this.host.immediateStatistics.immediateGroupsDrawn()
                    + " windowsThisFrame=" + this.host.immediateStatistics.immediateWindowsThisFrame());
        }
    }

    /**
     * Re-resolves a group's sampled wrapper at the draw and rebuilds its descriptor when the key
     * (view + generation) has moved or its set was evicted from the pipeline's cache.
     * {@return the prepared to draw with - the input, or a rebuilt one - or null when no rebuild is
     * available and the group is refused rather than drawn with a destroyed view; on null the
     * refusal is already counted and reported here, and the caller runs the retire epilogue}.
     * Phase helper of {@link #drawPendingImmediate(Long)}.
     */
    private PreparedImmediate facet$resolveGroupDescriptor(ImmediateGroup group,
            PreparedImmediate prepared) {
        // A group can outlive the texture it was prepared with: the wrapper is retired when the renderer replaces
        // the image (measured: glTexture=22 unpublished at frame 0, moments after the group was enqueued), and the
        // descriptor then names a destroyed view. Drawing it is not a missing batch but the
        // `u_Texture ... imageView 0x0` -> VK_ERROR_DEVICE_LOST chain, so the sampled wrapper is re-resolved here
        // and the descriptor rebuilt when its key (view + generation) has moved.
        if (prepared.textureKey != 0L && group.texture != 0) {
            VulkanGlTexture currentTexture = null;
            if (group.textureImage != null && this.host.textureRegistry != null
                    && this.host.textureRegistry.mutations() == group.textureMutations) {
                // Nothing was retired or re-published since this batch was accepted, so the wrapper it was
                // prepared with is still the live one: the draw pays no map lookup.
                currentTexture = group.textureImage;
            }
            if (currentTexture == null) {
                currentTexture = this.host.owner.facet$registry().get(group.texture);
            }
            // A measurement switch, never a mode: rebuild every textured group's descriptor at the draw from the
            // wrapper the registry resolves now. A group whose key is unchanged can still hold a set written
            // against handles that have since moved, and this is the one-jar way to tell "the descriptor the
            // draw binds" from "the descriptor the prepare built" without reading a set's contents, which
            // Vulkan has no API for.
            boolean forced = Lane2ImmediateRecorder.REBUILD_DESCRIPTORS_AT_DRAW
                    && prepared.pipeline instanceof VulkanImmediateTextureRecordsPipeline;
            // The key can stand still while the set dies: a run of misses on other textures evicts this
            // group's entry from the pipeline's descriptor cache, the set is retired, and the
            // completion-gated free returns it to its pool without counting this group's still
            // unrecorded use, so the flush would bind a freed set - the flush-boundary crash a
            // reporter's pack reproduces through Xaero's raw framebuffer registration. The cache map
            // is the authority on whether the prepared set is still the live one for its key, so an
            // evicted set takes the same rebuild path as a moved key. The item, block and particle
            // families keep the same cache shape behind their own maps, so the same question is asked
            // of them through facet$siblingSetEvicted, with the pair key their caches are keyed by.
            boolean evicted = !forced && currentTexture != null
                    && currentTexture.key() == prepared.textureKey
                    && ((prepared.pipeline instanceof VulkanImmediateTextureRecordsPipeline evictionPipeline
                            && !evictionPipeline.facet$setStillCached(prepared.descriptor, prepared.textureKey))
                        || this.host.facet$siblingSetEvicted(prepared, currentTexture));
            if (currentTexture != null && (forced || evicted || currentTexture.key() != prepared.textureKey)) {
                // The rebuild has to know which family the group belongs to. The textured family needs only its
                // own texture; a lit ITEM group - the model path's batch - declares a second binding for the
                // light map, so rebuilding it with the one-texture call would produce a set the pipeline cannot
                // sample and a descriptor-validity error. That is why the model groups were refused here while
                // every other family was rebuilt: measured as modelDraws=1485 with drawnByFormat[4]=0, every
                // entity and held-item group retired at this line in the frame it was enqueued. The lit variant
                // is rebuilt with the same light map the prepare used.
                long rebuilt;
                if (prepared.pipeline instanceof VulkanImmediateTextureRecordsPipeline texturePipeline) {
                    rebuilt = texturePipeline.descriptorSetFor(currentTexture);
                } else if (prepared.pipeline instanceof VulkanImmediateItemRecordsPipeline itemPipeline) {
                    rebuilt = itemPipeline.lit()
                            ? itemPipeline.descriptorSetFor(currentTexture, this.host.lightmapTexture)
                            : itemPipeline.descriptorSetFor(currentTexture);
                } else if (prepared.pipeline instanceof VulkanImmediateBlockRecordsPipeline blockPipeline) {
                    rebuilt = blockPipeline.descriptorSetFor(currentTexture, this.host.lightmapTexture);
                } else if (prepared.pipeline instanceof VulkanImmediateParticleRecordsPipeline particlePipeline) {
                    rebuilt = particlePipeline.descriptorSetFor(currentTexture, this.host.lightmapTexture);
                } else {
                    rebuilt = 0L;
                }
                if (rebuilt != 0L) {
                    prepared = new PreparedImmediate(prepared.pipeline, rebuilt, currentTexture.key());
                    this.host.immediateStatistics.noteStaleGroupDescriptorsRebuilt();
                    if (evicted) {
                        this.host.immediateStatistics.noteEvictedSetDescriptorsRebuilt();
                    }
                } else {
                    // No rebuild available (a lit item group needs its light map as well): refusing by name is
                    // still better than binding a descriptor whose view has been destroyed.
                    this.host.immediateStatistics.noteStaleGroupRefusals();
                    if (this.host.immediateStatistics.staleGroupRefusals() <= 4) {
                        this.host.reports.record("group for GL texture " + group.texture + " was prepared with key 0x"
                                + Long.toHexString(prepared.textureKey) + " but the wrapper is now key 0x"
                                + Long.toHexString(currentTexture.key())
                                + "; the group is refused rather than drawn with a destroyed view");
                    }
                    return null;
                }
            }
        }
        return prepared;
    }

    /**
     * Fills the shared 256-byte push block for one group: the combined matrix, the texture matrix,
     * the colour/combine slots, the alpha selector, the texgen rows, the lighting payload and the
     * fog block. The fill inside the cache guard is left unindented on purpose, as it was inline:
     * its offsets are the shader contract. Phase helper of {@link #drawPendingImmediate(Long)}.
     */
    private void facet$fillGroupPushBlock(ImmediateGroup group, ByteBuffer push, boolean skyGroup) {
        if (Lane2ImmediateRecorder.PUSH_COMPONENT_CENSUS) {
            this.host.facet$notePushComponents(group);
        }
        long pushBlockKey = Lane2ImmediateRecorder.PUSH_BLOCK_CACHE ? this.host.facet$pushBlockKey(group) : 0L;
        boolean pushBlockCached = Lane2ImmediateRecorder.PUSH_BLOCK_CACHE && this.host.facet$copyPushBlock(pushBlockKey, push);
        if (!pushBlockCached) {
        // The fill below is left unindented inside this guard on purpose: it is ninety lines of column writes
        // whose offsets are the shader contract, and re-indenting them would bury that contract in the diff.
        Lane2ImmediateRecorder.pushCombinedMatrixInto(group.projection, group.modelView, push, 0);
        // The push buffer is shared by every group in this flush, so the texture-matrix slots must be
        // rewritten per group rather than only when a matrix is present: a stale affine would otherwise leak
        // into the next group.
        float[] texMat = group.texMatrix;
        if (texMat != null) {
            this.host.immediateStatistics.noteTexMatrixGroups();
            push.putFloat(64, texMat[0]);
            push.putFloat(68, texMat[1]);
            push.putFloat(72, texMat[2]);
            push.putFloat(76, texMat[3]);
            push.putFloat(80, texMat[4]);
            push.putFloat(84, texMat[5]);
            push.putFloat(88, 1.0f);
        } else {
            push.putFloat(88, 0.0f);
        }
        int[] state = group.state;
        if (group.combineColor != null) {
            // The fixed pipeline's texture-env interpolate, encoded into the block's spare values: a negative
            // alpha reference marks the combine (alpha tests use non-negative references only) and the RGB
            // slots carry the constant colour; the fragment shader mixes instead of discarding.
            push.putFloat(112, -group.combineColor[3]);
            // The alpha reference the combine marker displaces, so the shaders keep GL's alpha test (GREATER).
            push.putFloat(104, Float.intBitsToFloat(state[6]));
            push.putFloat(116, group.combineColor[0]);
            push.putFloat(120, group.combineColor[1]);
            push.putFloat(124, group.combineColor[2]);
        } else {
            push.putFloat(112, Float.intBitsToFloat(state[6]));
            push.putFloat(104, 0.0f);
            float[] color = group.color;
            push.putFloat(116, color == null ? 1 : color[0]);
            push.putFloat(120, color == null ? 1 : color[1]);
            push.putFloat(124, color == null ? 1 : color[2]);
            // The current colour's alpha, in the block's spare vec4 at 96. Written for every group rather
            // than only the colourless ones, for the same reason as the texture matrix above: the push buffer
            // is shared by the whole flush, so a stale value would leak into the next group. Nothing reads
            // 96 yet - the two colourless vertex shaders have to be changed to use it - but the value has to
            // be there for that to be a one-line change on their side.
            push.putFloat(96, color == null || color.length < 4 ? 1.0f : color[3]);
        }
        // BH-03: the alpha comparison function, in the spare slot at offset 100. The GL enum travels as a
        // float, and 0 means "the test is disabled" - no GL enum is 0, so a reference of 0 stays
        // distinguishable from a disabled test, which the shader's old "alphaRef > 0.0" guard conflated (it
        // implemented GL_GREATER alone).
        //
        // Read from the group's own captured state (slot 14), not from the live mirror: the push buffer is
        // shared by the whole flush, and a comparison the game changed after this batch was accepted must not
        // reach it - the same rule the matrices, the alpha reference and the colour above already follow.
        // Written outside the combine branch as well, because the buffer is shared: a group that follows a
        // combine group must not inherit the combine's compare value even though the combine's own branch
        // never reads it (a negative alpha reference selects the mix path before the comparison).
        int alphaSelector = Lane2ImmediateRecorder.facet$alphaFuncSelector(state);
        push.putFloat(100, alphaSelector);
        // COMBINE4's combine selector, in the texture block's unused w (92); written for every group because
        // the push buffer is shared, and only the combine shader reads it.
        push.putFloat(92, group.formatId == VulkanImmediateFormats.COMBINE4 && state.length > 15 ? state[15] : 0);
        if (texMat != null && texMat.length == 12) {
            // A texgen group: the generated-coordinate rows over this group's positions fill 64..111, which
            // the texgen shaders declare instead of the affine, the colour alpha and the alpha selector.
            NativeTexGen.rowsForPosition(texMat, group.modelView, this.texGenPushScratch);
            for (int i = 0; i < 12; i++) {
                push.putFloat(64 + i * 4, this.texGenPushScratch[i]);
            }
        }
        this.host.alphaSelectorCounts.addTo(alphaSelector, 1L);
        this.lastAlphaSelector = alphaSelector;
        this.host.immediateStatistics.setLastAlphaPushReference(state.length > 6 ? Float.intBitsToFloat(state[6]) : Float.NaN);
        int alphaReferenceBits = state.length > 6 ? state[6] : 0;
        // A boxed set add per draw for a 12-value report: consecutive draws repeat the value, so only a change
        // reaches the set.
        if (alphaReferenceBits != this.lastAlphaReferenceBits && this.host.alphaReferenceValues.size() < 12) {
            this.host.alphaReferenceValues.add(alphaReferenceBits);
            this.lastAlphaReferenceBits = alphaReferenceBits;
        }
        // The lit extension: model-space directions, ambient and the per-light diffuses. Written for every
        // group that carries them rather than guarded per pipeline - only the lit layout reads past 128, and
        // a lit group always arrives with its params attached.
        float[] light = group.lightParams;
        if (light != null) {
            for (int i = 0; i < 20; ++i) {
                push.putFloat(128 + i * 4, light[i]);
            }
            // The world light level, at 208 in the lit layout: the pair the game set for this entity, which the
            // lit vertex shader samples against the light map. Only a lit group's block is read past 207, so
            // this write is guarded by the same `light != null` that makes the block lit.
            float[] coords = group.lightmapCoords;
            if (coords != null) {
                push.putFloat(208, coords[0]);
                push.putFloat(212, coords[1]);
                this.host.immediateStatistics.noteLightmapCoordGroups();
            }
        }
        // The fog block. The unlit families read it at 128..207, the same region as the lighting payload, so
        // it is written only for groups that carry no lighting. The lit ITEM family has its own fog block at
        // 224..255 (past the lighting and the light coordinate) and is written by facet$writeLitFogPush,
        // which also puts the projection's two scales into the lighting payload's unused .w slots - the vertex
        // stage reconstructs the eye position from them, because this family's block carries the combined
        // projection and no model view. The selector is 0 for a group offered while the game had fog off, so
        // the shaders' fog branch is a no-op there.
        if (light == null) {
            this.host.facet$writeFogPush(group, push);
            // The point size, in the record pad's x (offset 208): the colour family's point-list
            // variant reads it as gl_PointSize, and every other unlit family declares the slot as
            // padding it never reads. Written for every unlit group because the push buffer is
            // shared by the whole flush: a lit group's light-map coordinate pair lives at the same
            // offset, so an unlit group that skipped the write would inherit the lit value. The
            // group's raw size is clamped here, at the supply seat, to the device's effective
            // range - the same clamp the direct route applies to its push constant.
            push.putFloat(208, this.host.facet$recordPointSize(group));
        } else {
            this.host.facet$writeLitFogPush(group, push);
        }
        }
        if (Lane2ImmediateRecorder.PUSH_BLOCK_CACHE && !pushBlockCached) {
            this.host.facet$storePushBlock(pushBlockKey, push);
        }
        if (skyGroup && Lane2ImmediateRecorder.SKY_NO_FOG) {
            push.putFloat(156, 0.0f); // u_FogParams.w: 0 = mode NONE
        }
        if (skyGroup && Lane2ImmediateRecorder.SKY_POISON) {
            // Diagnostic only: the plane's own colour slot, so the picture says whether this draw's pixels
            // reached the image at all.
            push.putFloat(116, 1.0f);
            push.putFloat(120, 0.0f);
            push.putFloat(124, 1.0f);
        }
    }

    /**
     * The group loop's census tail: the borrow-probe source update, the buffer/group/draw-key/array-key
     * and retained censuses, the drawn accounting gated on the draw having happened (drawpath audit
     * DP-12), the draw-site line, the pending-index subtraction, and the segment flush and queued
     * clears that follow a captured group. Phase helper of {@link #drawPendingImmediate(Long)}.
     */
    private void facet$drawGroupCensusTail(ImmediateGroup group, VulkanDynamicMesh mesh,
            PreparedImmediate prepared, long target, boolean skyGroup, boolean groupDrew,
            boolean batchCaptured, long groupDrawStart) {
        if (HighlightProbe.PROBE_HIGHLIGHT_BORROW && !group.probePoisoned) {
            // The borrow probe's source: the material of the group that was drawn immediately before the poisoned
            // one, which is a visible neighbour in the same family and the same layout.
            this.host.highlightProbe.probeLastPrepared = prepared;
        }
        if (Lane2ImmediateRecorder.BUFFER_CENSUS) {
            // The premise of one indirect command per run: every group of a run must draw from the same vertex
            // and index buffer, because an indirect command cannot change the bindings. The frame arena hands
            // out slices of one buffer per slot, so an arena-backed group qualifies; an owning mesh does not.
            this.host.bufferCensusGroups++;
            if (mesh != null) {
                this.host.bufferCensusVertexBuffers.add(Long.valueOf(mesh.vertexBuffer()));
                this.host.bufferCensusIndexBuffers.add(Long.valueOf(mesh.indexBuffer()));
                if (mesh.isArenaBorrow()) {
                    this.host.bufferCensusArenaBacked++;
                } else {
                    this.host.bufferCensusOwning++;
                }
            }
        }
        if (Lane2ImmediateRecorder.GROUP_CENSUS) {
            // Which population the material ordering could ever move. Index: family (0 texture, 1 lit item,
            // 2 unlit item, 3 colour, 4 other) * 4 + (blends ? 2 : 0) + (depthWrites ? 1 : 0).
            Object censusPipeline = prepared.pipeline;
            int family = censusPipeline instanceof VulkanImmediateTextureRecordsPipeline ? 0
                    : censusPipeline instanceof VulkanImmediateItemRecordsPipeline itemState2
                            ? (itemState2.lit() ? 1 : 2)
                    : censusPipeline instanceof VulkanImmediateColourRecordsPipeline ? 3 : 4;
            boolean blends = censusPipeline instanceof VulkanImmediateTextureRecordsPipeline textureState2
                    ? textureState2.facet$blends()
                    : censusPipeline instanceof VulkanImmediateItemRecordsPipeline itemState3 ? itemState3.facet$blends()
                    : censusPipeline instanceof VulkanImmediateColourRecordsPipeline colourState2 && colourState2.facet$blends();
            boolean depthWrites = censusPipeline instanceof VulkanImmediateTextureRecordsPipeline textureState3
                    ? textureState3.facet$depthWrites()
                    : censusPipeline instanceof VulkanImmediateItemRecordsPipeline itemState4 ? itemState4.facet$depthWrites()
                    : censusPipeline instanceof VulkanImmediateColourRecordsPipeline colourState3 && colourState3.facet$depthWrites();
            this.host.groupCensusCounts[family * 4 + (blends ? 2 : 0) + (depthWrites ? 1 : 0)]++;
            this.host.groupCensusMain++;
        }
        if (Lane2ImmediateRecorder.DRAW_KEY_CENSUS) {
            // How many distinct (pipeline, descriptor) pairs the frame's groups use, and how often the pair changes
            // between consecutive groups. The distinct count is the floor on draws after sorting by material; the
            // switch count says whether the stream is already sorted.
            this.host.drawKeyGroups++;
            // The material key is the pipeline plus the descriptor handle. It cannot include the prepared
            // object: that is per group, so keying on its identity made every group distinct (24828 of 24828)
            // and the first run of this census said nothing at all.
            long key = ((long) System.identityHashCode(prepared.pipeline) << 21)
                    ^ (prepared.descriptor * 0x9E3779B97F4A7C15L);
            int count = this.host.drawKeyCounts.get(key) + 1;
            this.host.drawKeyCounts.put(key, count);
            if (count > this.host.drawKeyLargest) {
                this.host.drawKeyLargest = count;
            }
            if (key != this.host.drawKeyPrevious && this.host.drawKeyPrevious != 0L) {
                this.host.drawKeySwitches++;
            }
            this.host.drawKeyPrevious = key;
            // The same census with the texture and alpha out of the key: the bindless array plus per-record push
            // is what would let a run cross a texture change, so this key's switches are the run count array
            // records could reach while the material key's are the draws the per-group path pays now.
            this.host.arrayKeyGroups++;
            long arrayKey = ((long) System.identityHashCode(prepared.pipeline) << 21)
                    ^ (mesh != null ? mesh.vertexBuffer() : 0L) * 31L
                    ^ (mesh != null ? mesh.indexBuffer() : 0L)
                    ^ group.viewportHash();
            int arrayCount = this.host.arrayKeyCounts.get(arrayKey) + 1;
            this.host.arrayKeyCounts.put(arrayKey, arrayCount);
            if (arrayCount > this.host.arrayKeyLargest) {
                this.host.arrayKeyLargest = arrayCount;
            }
            if (arrayKey != this.host.arrayKeyPrevious && this.host.arrayKeyPrevious != 0L) {
                this.host.arrayKeySwitches++;
            }
            this.host.arrayKeyPrevious = arrayKey;
        }
        if (Lane2ImmediateRecorder.RETAINED_CENSUS) {
            // How many of the frame's groups are retained geometry, and how many of them share one cached mesh:
            // that second number is the ceiling on instancing, and nothing has measured it yet.
            this.host.retainedCensusGroups++;
            if (group.geometryLease != null) {
                this.host.retainedCensusRetained++;
                Integer bucket = Integer.valueOf(System.identityHashCode(mesh));
                Integer seen = this.host.retainedCensusByMesh.get(bucket);
                int count = seen == null ? 1 : seen.intValue() + 1;
                this.host.retainedCensusByMesh.put(bucket, Integer.valueOf(count));
                if (count > this.host.retainedCensusLargest) {
                    this.host.retainedCensusLargest = count;
                }
            }
        }
        if (Lane2ImmediateRecorder.DRAW_BENCH > 0 && this.host.lastDrawnMesh == null) {
            this.host.lastDrawnMesh = mesh;
        }
        if (Lane2ImmediateRecorder.BATCH_TIMINGS) this.host.immediateStatistics.addGroupDrawNanos(System.nanoTime() - groupDrawStart);
        this.host.immediateStatistics.noteGroupDrawCount();
        int batches = group.batches;
        if (groupDrew) {
            // The drawn accounting, gated on the draw having happened (drawpath audit DP-12): these
            // counters used to run unconditionally, and because the twin fallbacks reported success
            // on a drop, a group the records ring refused was counted as recorded and drawn here -
            // the loss was visible only in batchDroppedDraws, on a census line no default leg reads.
            // The flushed count below stays outside the gate: the group was flushed either way.
            this.host.immediateStatistics.addImmediateRecordedBatches(batches);
            if (target != this.host.targetRegistry.mainIdentity()) this.host.offTargetRecordedBatches += batches;
            this.host.immediateStatistics.noteImmediateGroupsDrawn();
            if (group.target != this.host.targetRegistry.mainIdentity()) {
                // offTargetDrawn was declared and printed but never incremented - a counter that can only read
                // zero, which is the inverse of "a missing counter is not a missing draw": here it invited
                // "nothing off-target was drawn" from a number that could never move. It counts the groups whose
                // target is not the main identity as they are drawn, which is what its name says.
                this.host.targetStatistics.noteOffTargetDrawn();
            }
            this.host.facet$noteGroupDrawnAtSite(group.batches);
            if (group.formatId >= 0 && group.formatId < this.host.drawnByFormat.length) {
                // Batches, not groups: acceptedByFormat counts batches, so counting groups here would compare a
                // group against a batch and read as "38,123 accepted, 1,358 drawn" for formats whose batches merge
                // by the hundred. The unit is stated once and the two rows are subtracted by whoever reads them.
                this.host.drawnByFormat[group.formatId] += batches;
            }
        }
        this.host.immediateStatistics.noteImmediateGroupsFlushed();
        this.host.frameDrawn++;
        if ((Lane2ImmediateRecorder.DRAW_SITE_ENABLED || Lane2ImmediateRecorder.ENQ_ALL_GROUPS) && (Lane2ImmediateRecorder.ENQ_FORMAT < 0 || Lane2ImmediateRecorder.ENQ_FORMAT == group.formatId)
                && (Lane2ImmediateRecorder.DRAW_SITE_FORMAT < 0 || Lane2ImmediateRecorder.DRAW_SITE_FORMAT == group.formatId)
                && this.host.frame.frameId >= Lane2ImmediateRecorder.DRAW_SITE_MIN_FRAME
                && this.host.immediateStatistics.immediateDrawSiteLogged() < Lane2ImmediateRecorder.DRAW_SITE_LIMIT) {
            // Where this group was drawn, not only that it was: the three sites test against different depth
            // contents, so "drawn" and "in the picture" are different questions and this is the line that
            // tells them apart. Gated by the existing enq switches and bounded, so a normal run is unchanged.
            this.host.immediateStatistics.noteImmediateDrawSiteLogged();
            // The completion fact's anchor: which image the last recorded group went into, in which frame,
            // and the completion epoch at that moment. The copy prints the same three beside readImage=, so
            // "had the faces' pass executed when the copy ran" is answerable from one artifact.
            this.host.lastDrawnImage = this.host.passAttachedColorImage;
            this.host.lastDrawnFrame = this.host.frame.frameId;
            this.host.lastDrawnEpoch = VulkanContext.completedEpoch();
            System.out.println("[Facet] FACET_DRAW_SITE #" + this.host.immediateStatistics.immediateDrawSiteLogged()
                + " colour=" + (this.host.currentGroupColor == null ? "none"
                        : Lane2ImmediateRecorder.round3(this.host.currentGroupColor[0]) + "," + Lane2ImmediateRecorder.round3(this.host.currentGroupColor[1]) + ","
                                + Lane2ImmediateRecorder.round3(this.host.currentGroupColor[2]) + "," + Lane2ImmediateRecorder.round3(this.host.currentGroupColor[3]))
                    + " frame=" + this.host.frame.frameId + " fmt=" + group.formatId
                    + " site=" + this.host.immediateDrawSite
                    + " target=" + group.target + " onMain=" + (group.target == this.host.targetRegistry.mainIdentity())
                    + " passOpen=" + (this.host.frame.commandState != null && this.host.frame.commandState.inRenderPass())
                    + " vertices=" + mesh.vertexCount() + " indices=" + mesh.indexCount()
                    + " batches=" + batches + " pending=" + this.host.immediateGroups.size()
                    + " windows=" + this.host.immediateStatistics.immediateWindows() + " windowsThisFrame=" + this.host.immediateStatistics.immediateWindowsThisFrame()
                    + " terrainRanThisFrame=" + (this.host.terrainStatistics.lastTerrainPassFrame() == this.host.frame.frameId)
                    // The image this pass attached, so the draw site and the copy can be put against each
                    // other in one frame: the copy line already carries frame= and readImage=, and the
                    // ordering question (does the copy run before the faces' pass, or is the pair cleared
                    // between them) is only answerable when both lines name the same handle space.
                    + " passImage=0x" + Long.toHexString(this.host.passAttachedColorImage)
                    + " groupFrame=" + (group.stamp == null ? -1L : group.stamp.frameId)
                    + " groupGeneration=" + (group.stamp == null ? -1 : group.stamp.targetGeneration)
                    + " borrowed=" + (group.stamp != null && group.stamp.meshBorrowed));
        }
        // Only the groups the accept path counted are subtracted here. A model-run group is drawn from the
        // replay's own instance buffer and its indices were never added at accept time, so decrementing it
        // drove the counter negative - measured at teardown as `pendingImmediateIndices=-3168` on the
        // baseline line (which also carries `modelDraws=88`), and a negative counter can never reach
        // IMMEDIATE_FLUSH_INDICES, so the bound the threshold exists for was dead. The recompute at the end
        // of the flush already excludes model runs for the same reason; this is the other half of that rule.
        // Flight A1's exempt retained groups stand in the same never-counted position, by their stamp.
        this.host.pendingImmediateIndices = Lane2ImmediateRecorder.facet$pendingIndicesAfterDraw(
                this.host.pendingImmediateIndices, group.modelRun != null || group.indexFlushExempt,
                mesh.indexCount());
        this.host.frame.recordedImmediateGroups.add(group); // until submit success; not freed here
        if (org.soutalab.facet.vulkan.GpuPassTimingReport.enabled()) {
            // Format, texture, index count and blend: enough to name which draw a large delta belongs to.
            this.host.frame.gpuMark("g" + group.formatId + "/t" + group.texture + "/i" + mesh.indexCount()
                    + "/b" + (group.state != null && group.state.length > 0 ? group.state[0] : -1)
                    + (group.target == this.host.targetRegistry.mainIdentity() ? "" : "/off"));
        }
        if (batchCaptured) {
            // The segment executes before this group's queued clears record: a clear that rode the
            // group erases what was drawn before it, and the captured draw is this group's own.
            facet$flushBatchSegment();
        }
        // The game's own glClears that arrived after this group was queued: recorded inside this same pass,
        // after the draws they erase and before the groups that follow them.
        if (group.postClears != null) {
            this.host.facet$recordQueuedClearsInPass(group.postClears, group.target);
            this.host.frame.gpuMark("pass-clear");
        }
        group.postClears = null;
    }
}

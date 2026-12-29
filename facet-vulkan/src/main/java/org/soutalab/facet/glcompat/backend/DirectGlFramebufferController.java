package org.soutalab.facet.glcompat.backend;

import static org.soutalab.facet.glcompat.backend.DirectGlRefusalCensus.Reason.*;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import it.unimi.dsi.fastutil.ints.Int2IntMap;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import java.util.List;
import org.joml.Matrix4f;
import org.soutalab.facet.core.glcompat.ComputeProgramHandle;
import org.soutalab.facet.core.glcompat.DirectGlDrawState;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.ClearSpec;
import org.soutalab.facet.core.glcompat.DrawCommand;
import org.soutalab.facet.core.glcompat.IndexSpan;
import org.soutalab.facet.core.glcompat.PrimitiveTopology;
import org.soutalab.facet.core.glcompat.VertexBindingSpan;
import org.soutalab.facet.core.state.LightStateRegister;
import org.soutalab.facet.core.state.RenderStateKey;
import org.soutalab.facet.glcompat.GLSMMatrices;
import org.soutalab.facet.vulkan.BufferStorageRecord;
import org.soutalab.facet.vulkan.FramebufferAttachmentTable;
import org.soutalab.facet.vulkan.FramebufferBindings;
import org.soutalab.facet.vulkan.VulkanTextureRegistry;
import static org.soutalab.facet.glcompat.backend.DirectGlRuntime.*;

/**
 * The framebuffer domain of the direct-GL converter: framebuffer and renderbuffer records,
 * attachment bookkeeping, completeness answers, clear and blit issuance to the sink, and the
 * draw/read buffer modes. Extracted from DirectGlRuntime (split stage 2); the record maps
 * for textures and renderbuffers stay with their owning domains, reached through the shell
 * until those extractions land.
 */
final class DirectGlFramebufferController {

    private final DirectGlRuntime shell;

    private int nextFramebuffer = 1;
    // Primitive maps, like the neighbouring resource stores: framebuffers.get(boundId)
    // runs on every direct-GL draw submit (feedback check, then ensureSinkFramebuffer),
    // and external ids are guest GL names far outside the Integer cache.
    final Int2ObjectOpenHashMap<DirectGlRecords.Framebuffer> framebuffers = new Int2ObjectOpenHashMap<>();
    /** Realized sink ids for game/mod FBOs recorded in FramebufferAttachmentTable (#1560). */
    private final Int2ObjectOpenHashMap<ExternalFramebufferRef> externalFramebuffers =
            new Int2ObjectOpenHashMap<>();

    private record ExternalFramebufferRef(long sinkId, long tableVersion, int width, int height) {
    }
    // GL has exactly two framebuffer binding points; GL_FRAMEBUFFER binds both.
    // Plain fields, not a target->id map: boundFramebufferId(GL_DRAW_FRAMEBUFFER)
    // is asked on every direct-GL draw submit, and a HashMap lookup there boxes
    // the 0x8CA9 key (outside the Integer cache) per draw.
    private int boundDrawFramebuffer;
    private int boundReadFramebuffer;
    int boundRenderbuffer;
    int drawBufferMode = 0x0405; // GL_BACK: the default framebuffer's initial draw buffer
    int readBufferMode = 0x0405; // GL_BACK: the default framebuffer's initial read buffer
    // Draw/read-buffer modes for raw/external framebuffer names that have no internal record.
    private final Int2IntOpenHashMap externalDrawBuffers = new Int2IntOpenHashMap();
    private final Int2IntOpenHashMap externalReadBuffers = new Int2IntOpenHashMap();

    DirectGlFramebufferController(DirectGlRuntime shell) {
        this.shell = shell;
        this.externalDrawBuffers.defaultReturnValue(0x8CE0); // GL_COLOR_ATTACHMENT0
        this.externalReadBuffers.defaultReturnValue(0x8CE0); // GL_COLOR_ATTACHMENT0
    }

    public void clear(int mask) {
        int aspects = framebufferAspects(mask);
        clearFramebuffer(aspects, this.shell.stateTracker.clearColor[0], this.shell.stateTracker.clearColor[1], this.shell.stateTracker.clearColor[2],
                this.shell.stateTracker.clearColor[3], (float) this.shell.stateTracker.clearDepth, this.shell.stateTracker.clearStencil);
    }

    void clearBufferfv(int buffer, int drawBuffer, FloatBuffer values) {
        int offset = values.position();
        if (buffer == 0x1800 && drawBuffer >= 0 && values.remaining() >= 4) { // GL_COLOR
            // The drawBuffer names the one draw buffer this clear lands on;
            // dropping every index past 0 left MRT guests (a pack clearing
            // colortex1..n) with stale attachments (q-facet-v040-1155).
            clearFramebuffer(DirectGlVulkanSink.COLOR_ASPECT, values.get(offset), values.get(offset + 1),
                    values.get(offset + 2), values.get(offset + 3), 0, 0, drawBuffer);
        } else if (buffer == 0x1801 && drawBuffer == 0 && values.hasRemaining()) { // GL_DEPTH
            clearFramebuffer(DirectGlVulkanSink.DEPTH_ASPECT, 0, 0, 0, 0, values.get(offset), 0);
        }
    }

    void clearBufferiv(int buffer, int drawBuffer, IntBuffer values) {
        if (buffer == 0x1802 && drawBuffer == 0 && values.hasRemaining()) { // GL_STENCIL
            clearFramebuffer(DirectGlVulkanSink.STENCIL_ASPECT, 0, 0, 0, 0, 0, values.get(values.position()));
        }
    }

    void clearBufferfi(int buffer, int drawBuffer, float depth, int stencil) {
        if (buffer == 0x84F9 && drawBuffer == 0) { // GL_DEPTH_STENCIL
            clearFramebuffer(DirectGlVulkanSink.DEPTH_ASPECT | DirectGlVulkanSink.STENCIL_ASPECT,
                    0, 0, 0, 0, depth, stencil);
        }
    }

    private void clearFramebuffer(int aspects, float r, float g, float b, float a, float depth, int stencil) {
        clearFramebuffer(aspects, r, g, b, a, depth, stencil, -1);
    }

    private void clearFramebuffer(int aspects, float r, float g, float b, float a, float depth, int stencil,
                                  int colorAttachment) {
        if (!this.shell.stateTracker.depthMask) {
            aspects &= ~DirectGlVulkanSink.DEPTH_ASPECT;
        }
        // Only the stencil bits of the front glStencilMask can ever be written; a
        // mask naming none of them (0, or bits above the stencil width alone)
        // drops the aspect, and a partial mask rides the ClearSpec like colour
        // does - the native clear would erase the masked-off bits
        // (q-facet-v040-1153). The back mask never governs a clear.
        int stencilWriteMask = this.shell.stateTracker.stencilWriteMask & 0xFF;
        if (stencilWriteMask == 0) {
            aspects &= ~DirectGlVulkanSink.STENCIL_ASPECT;
        }
        // The buffer writemasks affect glClear and glClearBuffer* alike. Depth and
        // stencil fold into the aspect mask here; colour cannot, because a partial
        // glColorMask (alpha-only is the named case) still clears the writable
        // channels - the channel mask rides the ClearSpec to the sink, whose
        // masked form preserves the masked-off channels (q-facet-v040-1150).
        int colorWriteMask = 0;
        for (int channel = 0; channel < 4; channel++) {
            if (this.shell.stateTracker.colorMask[channel]) {
                colorWriteMask |= 1 << channel;
            }
        }
        if (colorWriteMask == 0) {
            aspects &= ~DirectGlVulkanSink.COLOR_ASPECT;
        }
        if (this.shell.sink() == null || aspects == 0) {
            return;
        }
        int drawFramebuffer = boundFramebufferId(GL_DRAW_FRAMEBUFFER);
        boolean isMain = drawFramebuffer == 0 || boundDrawIsGameMainTarget(drawFramebuffer);
        long target = isMain ? 0L : ensureSinkFramebuffer(drawFramebuffer);
        if (isMain || target != 0L) {
            this.shell.sink().framebufferOps().clearFramebuffer(target, new ClearSpec(aspects, r, g, b, a,
                    Math.clamp(depth, 0.0f, 1.0f), stencil, this.shell.stateTracker.enabledCaps.contains(GL_SCISSOR_TEST),
                    this.shell.stateTracker.scissor[0], this.shell.stateTracker.scissor[1], this.shell.stateTracker.scissor[2], this.shell.stateTracker.scissor[3],
                    colorWriteMask, stencilWriteMask, colorAttachment));
        }
    }

    private static int framebufferAspects(int mask) {
        int aspects = 0;
        if ((mask & 0x4000) != 0) { // GL_COLOR_BUFFER_BIT
            aspects |= DirectGlVulkanSink.COLOR_ASPECT;
        }
        if ((mask & 0x0100) != 0) { // GL_DEPTH_BUFFER_BIT
            aspects |= DirectGlVulkanSink.DEPTH_ASPECT;
        }
        if ((mask & 0x0400) != 0) { // GL_STENCIL_BUFFER_BIT
            aspects |= DirectGlVulkanSink.STENCIL_ASPECT;
        }
        return aspects;
    }

    public void drawBuffer(int mode) {
        if (this.boundDrawFramebuffer == 0) {
            this.drawBufferMode = mode;
            return;
        }
        DirectGlRecords.Framebuffer rec = this.framebuffers.get(this.boundDrawFramebuffer);
        if (rec != null) {
            rec.drawBuffer = mode;
            rec.drawBuffers.clear();
            rec.drawBuffers.add(mode);
            pushDrawRouting(rec);
        } else {
            this.externalDrawBuffers.put(this.boundDrawFramebuffer, mode);
        }
    }

    public void drawBuffers(int buffer) {
        drawBuffer(buffer);
    }

    public void drawBuffers(IntBuffer bufs) {
        int first = bufs.hasRemaining() ? bufs.get(bufs.position()) : Integer.MIN_VALUE;
        if (this.boundDrawFramebuffer == 0) {
            if (first != Integer.MIN_VALUE) {
                this.drawBufferMode = first;
            }
            return;
        }
        DirectGlRecords.Framebuffer rec = this.framebuffers.get(this.boundDrawFramebuffer);
        if (rec != null) {
            rec.drawBuffers.clear();
            IntBuffer view = bufs.duplicate();
            while (view.hasRemaining()) {
                rec.drawBuffers.add(view.get());
            }
            if (first != Integer.MIN_VALUE) {
                rec.drawBuffer = first;
            }
            pushDrawRouting(rec);
        } else if (first != Integer.MIN_VALUE) {
            this.externalDrawBuffers.put(this.boundDrawFramebuffer, first);
        }
    }

    public void drawBuffers(int[] bufs) {
        int first = bufs.length > 0 ? bufs[0] : Integer.MIN_VALUE;
        if (this.boundDrawFramebuffer == 0) {
            if (first != Integer.MIN_VALUE) {
                this.drawBufferMode = first;
            }
            return;
        }
        DirectGlRecords.Framebuffer rec = this.framebuffers.get(this.boundDrawFramebuffer);
        if (rec != null) {
            rec.drawBuffers.clear();
            for (int buf : bufs) {
                rec.drawBuffers.add(buf);
            }
            if (first != Integer.MIN_VALUE) {
                rec.drawBuffer = first;
            }
            pushDrawRouting(rec);
        } else if (first != Integer.MIN_VALUE) {
            this.externalDrawBuffers.put(this.boundDrawFramebuffer, first);
        }
    }

    /** {@return the mode of the current draw framebuffer}: GL_BACK for the default framebuffer, GL_COLOR_ATTACHMENT0 before an FBO selects one. */
    int drawBuffer() {
        if (this.boundDrawFramebuffer == 0) {
            return this.drawBufferMode;
        }
        DirectGlRecords.Framebuffer rec = this.framebuffers.get(this.boundDrawFramebuffer);
        return rec != null ? rec.drawBuffer : this.externalDrawBuffers.get(this.boundDrawFramebuffer);
    }

    public void readBuffer(int mode) {
        if (this.boundReadFramebuffer == 0) {
            this.readBufferMode = mode;
            return;
        }
        DirectGlRecords.Framebuffer rec = this.framebuffers.get(this.boundReadFramebuffer);
        if (rec != null) {
            rec.readBuffer = mode;
        } else {
            this.externalReadBuffers.put(this.boundReadFramebuffer, mode);
        }
    }

    /** {@return the mode of the current read framebuffer}: GL_BACK for the default framebuffer, GL_COLOR_ATTACHMENT0 before an FBO selects one. */
    int readBuffer() {
        if (this.boundReadFramebuffer == 0) {
            return this.readBufferMode;
        }
        DirectGlRecords.Framebuffer rec = this.framebuffers.get(this.boundReadFramebuffer);
        return rec != null ? rec.readBuffer : this.externalReadBuffers.get(this.boundReadFramebuffer);
    }

    DirectGlRecords.Framebuffer currentFramebuffer(int target) {
        int id = boundFramebufferId(target);
        return id == 0 ? null : this.framebuffers.get(id);
    }

    int boundFramebufferId(int target) {
        if (target == GL_DRAW_FRAMEBUFFER || target == GL_FRAMEBUFFER) {
            return this.boundDrawFramebuffer;
        }
        if (target == GL_READ_FRAMEBUFFER) {
            return this.boundReadFramebuffer;
        }
        return 0;
    }

    /**
     * Whether the framebuffer bound for drawing is the game's main render target, in the
     * backend's own classification: {@link FramebufferBindings} records, at GL-name level, the
     * bound draw name and whether the routing owner calls that binding the main one (the
     * framebuffer mixin's identity report, or a raw registration resolving to the game
     * identity). The name is deliberately not cached here - the mixin keys its classification
     * by object identity precisely because the name behind one framebuffer can move - so the
     * answer is read from the binding record at draw time. The recorded name must also match
     * this runtime's own bound id: if the two binding records ever disagree, the draw keeps
     * the realization path rather than being rerouted on a classification made for another
     * binding.
     */
    boolean boundDrawIsGameMainTarget(int fboId) {
        FramebufferBindings bindings = FramebufferBindings.current();
        return bindings.drawIsMain() && bindings.drawFramebuffer() == fboId;
    }

    // -- framebuffers / renderbuffers ------------------------------------------------------------

    public int genFramebuffers() {
        int id = this.nextFramebuffer++;
        this.framebuffers.put(id, new DirectGlRecords.Framebuffer());
        return id;
    }

    public int createFramebuffers() {
        return genFramebuffers();
    }

    public void deleteFramebuffers(int framebuffer) {
        this.externalDrawBuffers.remove(framebuffer);
        this.externalReadBuffers.remove(framebuffer);
        DirectGlRecords.Framebuffer rec = this.framebuffers.remove(framebuffer);
        if (rec != null && rec.sinkCreated && this.shell.sink() != null) {
            this.shell.sink().framebufferOps().destroyFramebuffer(rec.sinkId);
        }
        ExternalFramebufferRef ext = this.externalFramebuffers.remove(framebuffer);
        if (ext != null && ext.sinkId() != 0L && this.shell.sink() != null) {
            this.shell.sink().framebufferOps().destroyFramebuffer(ext.sinkId());
        }
        if (this.boundDrawFramebuffer == framebuffer) {
            this.boundDrawFramebuffer = 0;
        }
        if (this.boundReadFramebuffer == framebuffer) {
            this.boundReadFramebuffer = 0;
        }
    }

    public boolean isFramebuffer(int framebuffer) {
        return this.framebuffers.containsKey(framebuffer);
    }

    public void bindFramebuffer(int target, int framebuffer) {
        if (target == GL_FRAMEBUFFER) {
            bindFramebuffer(GL_READ_FRAMEBUFFER, framebuffer);
            bindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
            return;
        }
        if (target == GL_DRAW_FRAMEBUFFER) {
            this.boundDrawFramebuffer = framebuffer;
        } else if (target == GL_READ_FRAMEBUFFER) {
            this.boundReadFramebuffer = framebuffer;
        }
        // Any other target is not a GL framebuffer binding point; real GL
        // answers GL_INVALID_ENUM and changes no binding, so neither do we.
    }

    /**
     * Drops {@code id} from a framebuffer's attached-id set when no attachment point
     * maps to it any more. The membership scan runs only on attachment mutations
     * (rare, guest-driven), never on the per-draw membership tests the set serves.
     */
    private static void dropDetachedId(IntOpenHashSet attachedIds, Int2IntOpenHashMap attachments, int id) {
        if (id != 0 && !attachments.containsValue(id)) {
            attachedIds.remove(id);
        }
    }

    /** Removes every attachment point naming {@code id}; true when any point was removed. */
    private static boolean removeAttachmentValue(Int2IntOpenHashMap attachments, int id) {
        boolean removed = false;
        var entries = attachments.int2IntEntrySet().iterator();
        while (entries.hasNext()) {
            if (entries.next().getIntValue() == id) {
                entries.remove();
                removed = true;
            }
        }
        return removed;
    }

    private void attachTexture(int fboId, int attachment, int texture, int level) {
        DirectGlRecords.Framebuffer rec = this.framebuffers.get(fboId);
        if (rec == null) {
            return;
        }
        int replacedRenderbuffer = rec.renderbufferAttachments.remove(attachment);
        dropDetachedId(rec.attachedRenderbufferIds, rec.renderbufferAttachments, replacedRenderbuffer);
        int replacedTexture;
        if (texture == 0) {
            replacedTexture = rec.textureAttachments.remove(attachment);
        } else {
            replacedTexture = rec.textureAttachments.put(attachment, texture);
            rec.attachedTextureIds.add(texture);
        }
        if (replacedTexture != 0 && replacedTexture != texture) {
            dropDetachedId(rec.attachedTextureIds, rec.textureAttachments, replacedTexture);
        }
        invalidateFramebuffer(rec);
    }

    private void attachRenderbuffer(int fboId, int attachment, int renderbuffer) {
        DirectGlRecords.Framebuffer rec = this.framebuffers.get(fboId);
        if (rec == null) {
            return;
        }
        int replacedTexture = rec.textureAttachments.remove(attachment);
        dropDetachedId(rec.attachedTextureIds, rec.textureAttachments, replacedTexture);
        int replacedRenderbuffer;
        if (renderbuffer == 0) {
            replacedRenderbuffer = rec.renderbufferAttachments.remove(attachment);
        } else {
            replacedRenderbuffer = rec.renderbufferAttachments.put(attachment, renderbuffer);
            rec.attachedRenderbufferIds.add(renderbuffer);
        }
        if (replacedRenderbuffer != 0 && replacedRenderbuffer != renderbuffer) {
            dropDetachedId(rec.attachedRenderbufferIds, rec.renderbufferAttachments, replacedRenderbuffer);
        }
        invalidateFramebuffer(rec);
    }

    private void invalidateFramebuffer(DirectGlRecords.Framebuffer rec) {
        if (rec.sinkCreated && this.shell.sink() != null) {
            this.shell.sink().framebufferOps().destroyFramebuffer(rec.sinkId);
        }
        rec.sinkCreated = false;
        rec.sinkId = 0L;
        updateFramebufferExtent(rec);
    }

    /**
     * Invalidates every framebuffer attaching the texture: a realized sink
     * framebuffer names the texture's sink image, which a re-specification just
     * replaced, so the realization must be rebuilt against the new image (BH4-1).
     */
    void invalidateFramebuffersAttachingTexture(int textureId) {
        for (DirectGlRecords.Framebuffer fbo : this.framebuffers.values()) {
            if (fbo.attachedTextureIds.contains(textureId)) {
                invalidateFramebuffer(fbo);
            }
        }
    }

    /**
     * Detaches the texture from every framebuffer that attaches it, invalidating
     * each: GL's deletion semantics, so a deleted texture never leaves a realized
     * framebuffer holding its destroyed sink image (BH4-2).
     */
    void detachTextureFromFramebuffers(int textureId) {
        for (DirectGlRecords.Framebuffer fbo : this.framebuffers.values()) {
            if (removeAttachmentValue(fbo.textureAttachments, textureId)) {
                fbo.attachedTextureIds.remove(textureId);
                invalidateFramebuffer(fbo);
            }
        }
    }

    /**
     * Forgets every sink framebuffer identity (BH4-5): the ids belong to the
     * outgoing sink, and realizations are rebuilt by ensureSinkFramebuffer against
     * the incoming one.
     */
    void forgetSinkIdentities() {
        for (DirectGlRecords.Framebuffer rec : this.framebuffers.values()) {
            rec.sinkCreated = false;
            rec.sinkId = 0L;
        }
        this.externalFramebuffers.clear();
    }

    private void updateFramebufferExtent(DirectGlRecords.Framebuffer rec) {
        int width = Integer.MAX_VALUE, height = Integer.MAX_VALUE;
        for (int textureId : rec.textureAttachments.values()) {
            DirectGlRecords.Texture texture = this.shell.resourceStore.textures.get(textureId);
            if (texture != null) {
                width = Math.min(width, texture.width);
                height = Math.min(height, texture.height);
            }
        }
        for (int rbId : rec.renderbufferAttachments.values()) {
            DirectGlRecords.Renderbuffer rb = this.shell.resourceStore.renderbuffers.get(rbId);
            if (rb != null) {
                width = Math.min(width, rb.width);
                height = Math.min(height, rb.height);
            }
        }
        rec.width = width == Integer.MAX_VALUE ? 0 : width;
        rec.height = height == Integer.MAX_VALUE ? 0 : height;
    }

    public void framebufferTexture2D(int target, int attachment, int textarget, int texture, int level) {
        attachTexture(boundFramebufferId(target), attachment, texture, level);
    }

    public void framebufferTexture(int target, int attachment, int texture, int level) {
        attachTexture(boundFramebufferId(target), attachment, texture, level);
    }

    public void framebufferTexture1D(int target, int attachment, int textarget, int texture, int level) {
        attachTexture(boundFramebufferId(target), attachment, texture, level);
    }

    public void framebufferTexture3D(int target, int attachment, int textarget, int texture, int level,
                                     int zoffset) {
        attachTexture(boundFramebufferId(target), attachment, texture, level);
    }

    public void framebufferTextureLayer(int target, int attachment, int texture, int level, int layer) {
        attachTexture(boundFramebufferId(target), attachment, texture, level);
    }

    public void namedFramebufferTexture(int framebuffer, int attachment, int texture, int level) {
        attachTexture(framebuffer, attachment, texture, level);
    }

    public void framebufferRenderbuffer(int target, int attachment, int renderbuffertarget,
                                        int renderbuffer) {
        attachRenderbuffer(boundFramebufferId(target), attachment, renderbuffer);
    }

    /**
     * Answers glGetRenderbufferParameteriv from the bound renderbuffer's record
     * (S7 glGet inventory, 2026-12-09): the GLSM stack had no entrance for this
     * query at all, so a guest asking for the storage shape of its own
     * renderbuffer got nothing even though renderbufferStorage recorded it.
     * The component-size pnames have no record of their own and stay 0 rather
     * than being derived here.
     */
    public int getRenderbufferParameteri(int target, int pname) {
        DirectGlRecords.Renderbuffer rec = this.shell.resourceStore.renderbuffers.get(this.boundRenderbuffer);
        if (rec == null) {
            return 0;
        }
        return switch (pname) {
            case 0x8D42 -> rec.width; // GL_RENDERBUFFER_WIDTH
            case 0x8D43 -> rec.height; // GL_RENDERBUFFER_HEIGHT
            case 0x8D44 -> rec.internalFormat; // GL_RENDERBUFFER_INTERNAL_FORMAT
            case 0x8CAB -> rec.samples; // GL_RENDERBUFFER_SAMPLES
            default -> 0;
        };
    }

    public int checkFramebufferStatus(int target) {
        DirectGlRecords.Framebuffer rec = currentFramebuffer(target);
        if (rec == null) {
            return GL_FRAMEBUFFER_COMPLETE; // the default framebuffer is always complete
        }
        boolean any = !rec.textureAttachments.isEmpty() || !rec.renderbufferAttachments.isEmpty();
        if (any && rec.width > 0 && rec.height > 0) {
            return GL_FRAMEBUFFER_COMPLETE;
        }
        // ARB_framebuffer_no_attachments: an attachmentless framebuffer with positive
        // default width/height is complete; without them it stays missing-attachment.
        return !any && rec.defaultWidth > 0 && rec.defaultHeight > 0 ? GL_FRAMEBUFFER_COMPLETE
                : GL_FRAMEBUFFER_INCOMPLETE_MISSING_ATTACHMENT;
    }

    /** glFramebufferParameteri seat: the default-shape ledger a no-attachments FBO reads. */
    public void framebufferParameteri(int target, int pname, int param) {
        setFramebufferParameter(currentFramebuffer(target), pname, param);
    }

    /** DSA form: the named framebuffer's ledger, bound or not (GL 4.5). */
    public void namedFramebufferParameteri(int framebuffer, int pname, int param) {
        setFramebufferParameter(this.framebuffers.get(framebuffer), pname, param);
    }

    private static void setFramebufferParameter(DirectGlRecords.Framebuffer rec, int pname, int param) {
        if (rec == null) {
            return;
        }
        switch (pname) {
            case 0x9310 -> rec.defaultWidth = param; // GL_FRAMEBUFFER_DEFAULT_WIDTH
            case 0x9311 -> rec.defaultHeight = param; // GL_FRAMEBUFFER_DEFAULT_HEIGHT
            case 0x9312 -> rec.defaultLayers = param; // GL_FRAMEBUFFER_DEFAULT_LAYERS
            case 0x9313 -> rec.defaultSamples = param; // GL_FRAMEBUFFER_DEFAULT_SAMPLES
            case 0x9314 -> rec.defaultFixedSampleLocations = param != 0 ? 1 : 0;
            default -> { }
        }
    }

    public int getFramebufferParameteri(int target, int pname) {
        return framebufferParameter(currentFramebuffer(target), pname);
    }

    public int getNamedFramebufferParameteri(int framebuffer, int pname) {
        return framebufferParameter(this.framebuffers.get(framebuffer), pname);
    }

    private static int framebufferParameter(DirectGlRecords.Framebuffer rec, int pname) {
        if (rec == null) {
            return 0;
        }
        return switch (pname) {
            case 0x9310 -> rec.defaultWidth;
            case 0x9311 -> rec.defaultHeight;
            case 0x9312 -> rec.defaultLayers;
            case 0x9313 -> rec.defaultSamples;
            case 0x9314 -> rec.defaultFixedSampleLocations;
            default -> 0;
        };
    }

    public int getFramebufferAttachmentParameteri(int target, int attachment, int pname) {
        DirectGlRecords.Framebuffer rec = currentFramebuffer(target);
        if (rec == null) {
            return 0;
        }
        // GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE (0x8CD0): TEXTURE 0x1702 / RENDERBUFFER 0x8D41
        if (pname == 0x8CD0) {
            if (rec.textureAttachments.containsKey(attachment)) {
                return 0x1702;
            }
            if (rec.renderbufferAttachments.containsKey(attachment)) {
                return GL_RENDERBUFFER;
            }
            return 0;
        }
        // GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME (0x8CD1)
        if (pname == 0x8CD1) {
            int texture = rec.textureAttachments.get(attachment);
            if (texture != 0) {
                return texture;
            }
            return rec.renderbufferAttachments.get(attachment);
        }
        return 0;
    }

    public void blitFramebuffer(int srcX0, int srcY0, int srcX1, int srcY1, int dstX0, int dstY0,
                                int dstX1, int dstY1, int mask, int filter) {
        blitNamedFramebuffer(boundFramebufferId(GL_READ_FRAMEBUFFER), boundFramebufferId(GL_DRAW_FRAMEBUFFER),
                srcX0, srcY0, srcX1, srcY1, dstX0, dstY0, dstX1, dstY1, mask, filter);
    }

    public void blitNamedFramebuffer(int readFramebuffer, int drawFramebuffer, int srcX0, int srcY0,
                                     int srcX1, int srcY1, int dstX0, int dstY0, int dstX1, int dstY1,
                                     int mask, int filter) {
        int aspects = framebufferAspects(mask);
        if (this.shell.sink() == null || aspects == 0 || (filter != 0x2600 && filter != 0x2601)) {
            return;
        }
        long source = ensureSinkFramebuffer(readFramebuffer);
        long destination = ensureSinkFramebuffer(drawFramebuffer);
        if ((readFramebuffer == 0 || source != 0) && (drawFramebuffer == 0 || destination != 0)) {
            this.shell.sink().framebufferOps().blitFramebuffer(source, destination,
                    srcX0, srcY0, srcX1, srcY1, dstX0, dstY0, dstX1, dstY1, aspects, filter == 0x2601);
        }
    }

    public void namedFramebufferDrawBuffer(int framebuffer, int mode) {
        if (framebuffer == 0) {
            this.drawBufferMode = mode;
            return;
        }
        DirectGlRecords.Framebuffer rec = this.framebuffers.get(framebuffer);
        if (rec != null) {
            rec.drawBuffer = mode;
            rec.drawBuffers.clear();
            rec.drawBuffers.add(mode);
            pushDrawRouting(rec);
        } else {
            this.externalDrawBuffers.put(framebuffer, mode);
        }
    }

    public void namedFramebufferReadBuffer(int framebuffer, int mode) {
        if (framebuffer == 0) {
            this.readBufferMode = mode;
            return;
        }
        DirectGlRecords.Framebuffer rec = this.framebuffers.get(framebuffer);
        if (rec != null) {
            rec.readBuffer = mode;
        } else {
            this.externalReadBuffers.put(framebuffer, mode);
        }
    }

    public void namedFramebufferDrawBuffers(int framebuffer, IntBuffer bufs) {
        int first = bufs.hasRemaining() ? bufs.get(bufs.position()) : Integer.MIN_VALUE;
        if (framebuffer == 0) {
            if (first != Integer.MIN_VALUE) {
                this.drawBufferMode = first;
            }
            return;
        }
        DirectGlRecords.Framebuffer rec = this.framebuffers.get(framebuffer);
        if (rec != null) {
            rec.drawBuffers.clear();
            IntBuffer view = bufs.duplicate();
            while (view.hasRemaining()) {
                rec.drawBuffers.add(view.get());
            }
            if (first != Integer.MIN_VALUE) {
                rec.drawBuffer = first;
            }
            pushDrawRouting(rec);
        } else if (first != Integer.MIN_VALUE) {
            this.externalDrawBuffers.put(framebuffer, first);
        }
    }

    public void readPixels(int x, int y, int width, int height, int format, int type, ByteBuffer pixels) {
        // GPU-held content is not read back in this stage; zero-fill (see getTexImage).
        this.shell.resourceStore.getTexImage(GL_TEXTURE_2D, 0, format, type, pixels);
    }

    public void readPixels(int x, int y, int width, int height, int format, int type, FloatBuffer pixels) {
        if (pixels != null) {
            FloatBuffer view = pixels.duplicate();
            while (view.hasRemaining()) {
                view.put(0f);
            }
        }
    }

    public void readPixels(int x, int y, int width, int height, int format, int type, IntBuffer pixels) {
        if (pixels != null) {
            IntBuffer view = pixels.duplicate();
            while (view.hasRemaining()) {
                view.put(0);
            }
        }
    }

    public void readPixels(int x, int y, int width, int height, int format, int type,
                           long pixelBufferOffset) {
        // With a pixel pack buffer bound, the offset addresses the bound buffer's shadow, not
        // memory: the readback this face produces (the ByteBuffer form's answer, which is the
        // documented zero answer for content only the GPU holds) is written there, bounded by
        // the shadow's recorded end. No bound buffer, no shadow, an unmeasurable format/type,
        // or a range past the end is a counted refusal instead of the silent no-op this was.
        int bufferId = this.shell.resourceStore.boundBuffers.get(GL_PIXEL_PACK_BUFFER);
        DirectGlRecords.Buffer rec = bufferId == 0 ? null : this.shell.resourceStore.buffers.get(bufferId);
        long bytes = readPixelsTransferBytes(width, height, format, type);
        if (rec == null || rec.shadow == null || bytes < 0L
                || BufferStorageRecord.mapRangeOffset(pixelBufferOffset, bytes, rec.shadow.capacity()) < 0L) {
            DirectGlRefusalCensus.note(TARGET_INCOMPATIBLE,
                    "glReadPixels into pixel pack buffer " + bufferId + " at offset " + pixelBufferOffset
                            + " is not servable (bound buffer, shadow or range missing)");
            return;
        }
        ByteBuffer view = rec.shadow.duplicate();
        view.position((int) pixelBufferOffset);
        view.limit((int) (pixelBufferOffset + bytes));
        this.shell.resourceStore.getTexImage(GL_TEXTURE_2D, 0, format, type, view.slice());
    }

    private static final int GL_PIXEL_PACK_BUFFER = 0x88EB;

    /**
     * {@return the bytes a {@code glReadPixels} transfer occupies} under the default pixel-store
     * state (row length = width, alignment divides every served row), or -1 for a format/type
     * whose size this face does not measure. Packed types carry one pixel per word or short;
     * the rest are component count times the component size.
     */
    static long readPixelsTransferBytes(int width, int height, int format, int type) {
        if (width <= 0 || height <= 0) {
            return -1L;
        }
        long bytesPerPixel;
        switch (type) {
            case 0x8033: // GL_UNSIGNED_SHORT_4_4_4_4
            case 0x8034: // GL_UNSIGNED_SHORT_5_5_5_1
            case 0x8363: // GL_UNSIGNED_SHORT_5_6_5
                bytesPerPixel = 2L;
                break;
            case 0x8035: // GL_UNSIGNED_INT_8_8_8_8
            case 0x8367: // GL_UNSIGNED_INT_8_8_8_8_REV
            case 0x8036: // GL_UNSIGNED_INT_10_10_10_2
            case 0x8368: // GL_UNSIGNED_INT_2_10_10_10_REV
                bytesPerPixel = 4L;
                break;
            default:
                int components;
                switch (format) {
                    case 0x1906: // GL_ALPHA
                    case 0x1902: // GL_DEPTH_COMPONENT
                    case 0x1901: // GL_STENCIL_INDEX
                    case 0x1903: // GL_RED
                    case 0x8D94: // GL_RED_INTEGER
                    case 0x1909: // GL_LUMINANCE
                        components = 1;
                        break;
                    case 0x8227: // GL_RG
                    case 0x8228: // GL_RG_INTEGER
                    case 0x190A: // GL_LUMINANCE_ALPHA
                    case 0x84F9: // GL_DEPTH_STENCIL
                        components = 2;
                        break;
                    case 0x1907: // GL_RGB
                    case 0x80E0: // GL_BGR
                        components = 3;
                        break;
                    case 0x1908: // GL_RGBA
                    case 0x80E1: // GL_BGRA
                        components = 4;
                        break;
                    default:
                        return -1L;
                }
                long componentBytes;
                switch (type) {
                    case 0x1400: // GL_BYTE
                    case 0x1401: // GL_UNSIGNED_BYTE
                        componentBytes = 1L;
                        break;
                    case 0x1402: // GL_SHORT
                    case 0x1403: // GL_UNSIGNED_SHORT
                    case 0x140B: // GL_HALF_FLOAT
                        componentBytes = 2L;
                        break;
                    case 0x1404: // GL_INT
                    case 0x1405: // GL_UNSIGNED_INT
                    case 0x1406: // GL_FLOAT
                        componentBytes = 4L;
                        break;
                    default:
                        return -1L;
                }
                bytesPerPixel = components * componentBytes;
                break;
        }
        return (long) width * (long) height * bytesPerPixel;
    }

    public int genRenderbuffers() {
        int id = this.shell.resourceStore.nextRenderbuffer++;
        this.shell.resourceStore.renderbuffers.put(id, new DirectGlRecords.Renderbuffer());
        return id;
    }

    public void deleteRenderbuffers(int renderbuffer) {
        DirectGlRecords.Renderbuffer rec = this.shell.resourceStore.renderbuffers.remove(renderbuffer);
        if (rec != null) {
            for (DirectGlRecords.Framebuffer fbo : this.framebuffers.values()) {
                if (removeAttachmentValue(fbo.renderbufferAttachments, renderbuffer)) {
                    fbo.attachedRenderbufferIds.remove(renderbuffer);
                    invalidateFramebuffer(fbo);
                }
            }
            if (this.shell.sink() != null && rec.sinkTextureId != 0L) {
                this.shell.sink().textureOps().destroyTexture(rec.sinkTextureId);
            }
        }
        if (this.boundRenderbuffer == renderbuffer) {
            this.boundRenderbuffer = 0;
        }
    }

    public boolean isRenderbuffer(int renderbuffer) {
        return this.shell.resourceStore.renderbuffers.containsKey(renderbuffer);
    }

    public void bindRenderbuffer(int target, int renderbuffer) {
        this.boundRenderbuffer = renderbuffer;
    }

    public void renderbufferStorage(int target, int internalformat, int width, int height) {
        renderbufferStorageMultisample(target, 0, internalformat, width, height);
    }

    public void renderbufferStorageMultisample(int target, int samples, int internalformat,
                                               int width, int height) {
        renderbufferStorageFor(this.boundRenderbuffer, samples, internalformat, width, height);
    }

    /** DSA form: storage lands on the named renderbuffer, bound or not (GL 4.5). */
    public void namedRenderbufferStorage(int renderbuffer, int internalformat, int width, int height) {
        renderbufferStorageFor(renderbuffer, 0, internalformat, width, height);
    }

    private void renderbufferStorageFor(int renderbuffer, int samples, int internalformat,
                                        int width, int height) {
        DirectGlRecords.Renderbuffer rec = this.shell.resourceStore.renderbuffers.get(renderbuffer);
        if (rec == null) {
            return;
        }
        long previous = rec.sinkTextureId;
        rec.sinkTextureId = this.shell.sink() == null || width <= 0 || height <= 0 ? 0L
                : this.shell.sink().textureOps().createTexture2D(width, height, internalformat, 1);
        rec.internalFormat = internalformat;
        rec.width = width;
        rec.height = height;
        rec.samples = samples;
        for (DirectGlRecords.Framebuffer fbo : this.framebuffers.values()) {
            if (fbo.attachedRenderbufferIds.contains(renderbuffer)) {
                invalidateFramebuffer(fbo);
            }
        }
        if (this.shell.sink() != null && previous != 0L) {
            this.shell.sink().textureOps().destroyTexture(previous);
        }
    }

    /**
     * Ensures the sink side of a custom framebuffer exists: its color/depth attachments are the
     * sink ids of the attached textures (or renderbuffer textures), created on first use and
     * recreated whenever the attachment set changes.
     *
     * @return the sink framebuffer id, or 0 when the framebuffer is the default one / unusable
     */
    long ensureSinkFramebuffer(int fboId) {
        if (this.shell.sink() == null || fboId <= 0) {
            return 0L;
        }
        DirectGlRecords.Framebuffer rec = this.framebuffers.get(fboId);
        if (rec == null) {
            return ensureExternalSinkFramebuffer(fboId);
        }
        if (rec.sinkCreated) {
            return rec.sinkId;
        }
        // The sink framebuffer carries every colour attachment point, in point order:
        // the array is sized by the highest point the guest attached to, and a point
        // whose texture has no sink image yet (or was never attached) stays 0 - the
        // sink reads that as a point with no image, refused only if a routing names it.
        int highestPoint = -1;
        for (int attachment : rec.textureAttachments.keySet()) {
            if (attachment >= GL_COLOR_ATTACHMENT0 && attachment < GL_COLOR_ATTACHMENT0 + 32) {
                highestPoint = Math.max(highestPoint, attachment - GL_COLOR_ATTACHMENT0);
            }
        }
        for (int attachment : rec.renderbufferAttachments.keySet()) {
            if (attachment >= GL_COLOR_ATTACHMENT0 && attachment < GL_COLOR_ATTACHMENT0 + 32) {
                highestPoint = Math.max(highestPoint, attachment - GL_COLOR_ATTACHMENT0);
            }
        }
        long[] colorSinkIds = new long[highestPoint + 1];
        long depthSinkId = 0L;
        for (Int2IntMap.Entry entry : rec.textureAttachments.int2IntEntrySet()) {
            long sinkId = sinkTextureId(entry.getIntValue());
            if (entry.getIntKey() == GL_DEPTH_ATTACHMENT || entry.getIntKey() == GL_DEPTH_STENCIL_ATTACHMENT) {
                depthSinkId = sinkId;
            } else if (entry.getIntKey() >= GL_COLOR_ATTACHMENT0
                    && entry.getIntKey() < GL_COLOR_ATTACHMENT0 + 32) {
                colorSinkIds[entry.getIntKey() - GL_COLOR_ATTACHMENT0] = sinkId;
            }
        }
        for (Int2IntMap.Entry entry : rec.renderbufferAttachments.int2IntEntrySet()) {
            DirectGlRecords.Renderbuffer rb = this.shell.resourceStore.renderbuffers.get(entry.getIntValue());
            if (rb == null) {
                continue;
            }
            if (entry.getIntKey() == GL_DEPTH_ATTACHMENT || entry.getIntKey() == GL_DEPTH_STENCIL_ATTACHMENT) {
                depthSinkId = sinkRenderbufferTextureId(rb);
            } else if (entry.getIntKey() >= GL_COLOR_ATTACHMENT0
                    && entry.getIntKey() < GL_COLOR_ATTACHMENT0 + 32) {
                colorSinkIds[entry.getIntKey() - GL_COLOR_ATTACHMENT0] = sinkRenderbufferTextureId(rb);
            }
        }
        updateFramebufferExtent(rec);
        if (rec.width <= 0 || rec.height <= 0) {
            return 0L;
        }
        rec.sinkId = this.shell.sink().framebufferOps().createFramebuffer(
                colorSinkIds, depthSinkId, rec.width, rec.height);
        rec.sinkCreated = rec.sinkId != 0L;
        if (rec.sinkCreated) {
            pushDrawRouting(rec);
        }
        return rec.sinkId;
    }

    /**
     * Realizes a game/mod framebuffer (such as GregTech's Bloom/PingPong/DownSample
     * {@code net.minecraft.client.shader.Framebuffer}s) whose attachments were recorded
     * in {@link FramebufferAttachmentTable} rather than allocated through
     * {@link #genFramebuffers()} (#1560).
     */
    private long ensureExternalSinkFramebuffer(int fboId) {
        FramebufferAttachmentTable table = FramebufferAttachmentTable.current();
        int highestPoint = -1;
        for (int slot = 0; slot < FramebufferAttachmentTable.COLOR_SLOTS; slot++) {
            if (table.colorSlot(fboId, slot) != 0) {
                highestPoint = slot;
            }
        }
        if (highestPoint < 0) {
            ExternalFramebufferRef stale = this.externalFramebuffers.remove(fboId);
            if (stale != null && stale.sinkId() != 0L) {
                this.shell.sink().framebufferOps().destroyFramebuffer(stale.sinkId());
            }
            return 0L;
        }
        int width = Integer.MAX_VALUE;
        int height = Integer.MAX_VALUE;
        for (int slot = 0; slot <= highestPoint; slot++) {
            int texId = table.colorSlot(fboId, slot);
            if (texId == 0) {
                continue;
            }
            int tw = externalTextureDimension(texId, 0x1000);
            int th = externalTextureDimension(texId, 0x1001);
            if (tw > 0 && th > 0) {
                width = Math.min(width, tw);
                height = Math.min(height, th);
            }
        }
        if (width == Integer.MAX_VALUE || height == Integer.MAX_VALUE || width <= 0 || height <= 0) {
            return 0L;
        }
        long version = table.version();
        ExternalFramebufferRef cached = this.externalFramebuffers.get(fboId);
        if (cached != null && cached.tableVersion() == version
                && cached.width() == width && cached.height() == height) {
            return cached.sinkId();
        }
        if (cached != null && cached.sinkId() != 0L) {
            this.shell.sink().framebufferOps().destroyFramebuffer(cached.sinkId());
            this.externalFramebuffers.remove(fboId);
        }
        long[] colorSinkIds = new long[highestPoint + 1];
        for (int slot = 0; slot <= highestPoint; slot++) {
            int texId = table.colorSlot(fboId, slot);
            if (texId == 0) {
                continue;
            }
            long sinkTex = sinkTextureId(texId);
            colorSinkIds[slot] = sinkTex != 0L ? sinkTex : texId;
        }
        int depthTex = table.depthTexture(fboId);
        long depthSinkId = depthTex != 0 ? sinkTextureId(depthTex) : 0L;
        long sinkId = this.shell.sink().framebufferOps().createFramebuffer(
                colorSinkIds, depthSinkId, width, height);
        if (sinkId != 0L) {
            this.externalFramebuffers.put(fboId, new ExternalFramebufferRef(sinkId, version, width, height));
        }
        return sinkId;
    }

    private int externalTextureDimension(int texId, int pname) {
        DirectGlRecords.Texture rec = this.shell.resourceStore.textures.get(texId);
        if (rec != null) {
            int dim = pname == 0x1000 ? rec.width : rec.height;
            if (dim > 0) {
                return dim;
            }
        }
        return VulkanTextureRegistry.captureStore().textureLevelParameter(texId, 0, pname);
    }

    /**
     * The framebuffer's draw buffers resolved to the sink's routing form: entry i is
     * the attachment point fragment output location i lands on, or -1 where the draw
     * buffer is GL_NONE (or names no colour point - a value GL itself rejects, answered
     * here as a discard rather than a reroute). A framebuffer whose draw buffers were
     * never set routes by GL's default: the single entry for colour attachment 0.
     */
    private static int[] drawRoutingOf(DirectGlRecords.Framebuffer rec) {
        List<Integer> buffers = rec.drawBuffers.isEmpty()
                ? List.of(GL_COLOR_ATTACHMENT0) : rec.drawBuffers;
        int[] routing = new int[buffers.size()];
        for (int i = 0; i < routing.length; i++) {
            int buffer = buffers.get(i);
            routing[i] = buffer >= GL_COLOR_ATTACHMENT0 && buffer < GL_COLOR_ATTACHMENT0 + 32
                    ? buffer - GL_COLOR_ATTACHMENT0 : -1;
        }
        return routing;
    }

    /** Pushes the framebuffer's current draw routing to its sink framebuffer, once it exists. */
    private void pushDrawRouting(DirectGlRecords.Framebuffer rec) {
        if (rec.sinkCreated && this.shell.sink() != null) {
            this.shell.sink().framebufferOps().setDrawBuffers(rec.sinkId, drawRoutingOf(rec));
        }
    }

    /**
     * The renderbuffer's sink texture id, re-created at its recorded shape when the
     * record holds none - after a sink swap forgot the outgoing sink's id, the
     * realization must not read a permanent 0 (BH4-5). The caller guarantees a sink
     * is connected (ensureSinkFramebuffer returns early without one).
     */
    private long sinkRenderbufferTextureId(DirectGlRecords.Renderbuffer rb) {
        if (rb.sinkTextureId == 0L && rb.width > 0 && rb.height > 0) {
            rb.sinkTextureId = this.shell.sink().textureOps()
                    .createTexture2D(rb.width, rb.height, rb.internalFormat, 1);
        }
        return rb.sinkTextureId;
    }

    /** The sink texture id for a GL texture name, creating the sink texture if it has storage. */
    long sinkTextureId(int textureId) {
        DirectGlRecords.Texture rec = this.shell.resourceStore.textures.get(textureId);
        if (rec == null) {
            return 0L;
        }
        if (this.shell.sink() != null && rec.width > 0) {
            // The store owns the shape discipline: a texture re-specified since its
            // sink texture was created is re-created here too, not only at the
            // specification seats (BH4-1).
            this.shell.resourceStore.ensureSinkTextureShape(textureId, rec);
        }
        return rec.sinkCreated ? rec.sinkId : 0L;
    }
}

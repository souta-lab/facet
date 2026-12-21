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
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.joml.Matrix4f;
import org.soutalab.facet.core.glcompat.ComputeProgramHandle;
import org.soutalab.facet.core.glcompat.DirectGlDrawState;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.BlitRegion;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.ClearSpec;
import org.soutalab.facet.core.glcompat.DrawCommand;
import org.soutalab.facet.core.glcompat.IndexSpan;
import org.soutalab.facet.core.glcompat.PrimitiveTopology;
import org.soutalab.facet.core.glcompat.VertexBindingSpan;
import org.soutalab.facet.core.state.LightStateRegister;
import org.soutalab.facet.core.state.RenderStateKey;
import org.soutalab.facet.glcompat.GLSMMatrices;
import org.soutalab.facet.vulkan.FramebufferBindings;

/**
 * The working half of {@link DirectGlExecutor}: the GL object records, the fixed-function state
 * the draws assemble from, and the translation of every executor call into the facet-native
 * sink surface ({@link DirectGlVulkanSink}). The executor class itself is the supplier-shaped
 * facade GLSM calls; everything semantic lives here.
 * <p>
 * State discipline: the executor tracks its own copy of every fixed-function value its methods
 * receive (GLSM keeps its own copies for its state-machine duties; both are fed by the same
 * call stream). At a draw, the tracked state becomes a {@link DirectGlDrawState} - the
 * {@link RenderStateKey} for the packed half, the extended state channel for the rest - and the
 * current VAO's attributes become one canonical vertex span: when the VAO's buffers already
 * match the program's canonical packing the span points straight into the sink buffer; when
 * they do not, the referenced vertices are re-packed from the CPU shadows into a streaming
 * buffer. Either way the sink sees exactly one span per draw, as its contract fixes.
 * <p>
 * Known limits: {@code readPixels}/{@code getTexImage} answer zeros for content only the GPU holds, instanced
 * attributes (divisor &gt; 0) are not carried in the vertex layout - an instanced draw that
 * uses one is refused and counted in the drop census - and compute programs are refused by
 * the inherited shader compiler.
 */
final class DirectGlRuntime {

    // GL constants (spec values; the executor speaks GL on its face and Vulkan to the sink).
    static final int GL_POINTS = 0x0000;
    static final int GL_LINES = 0x0001;
    static final int GL_LINE_LOOP = 0x0002;
    static final int GL_LINE_STRIP = 0x0003;
    static final int GL_TRIANGLES = 0x0004;
    static final int GL_TRIANGLE_STRIP = 0x0005;
    static final int GL_TRIANGLE_FAN = 0x0006;
    static final int GL_QUADS = 0x0007;
    static final int GL_LINES_ADJACENCY = 0x000A;
    static final int GL_LINE_STRIP_ADJACENCY = 0x000B;
    static final int GL_TRIANGLES_ADJACENCY = 0x000C;
    static final int GL_TRIANGLE_STRIP_ADJACENCY = 0x000D;
    static final int GL_PRIMITIVE_RESTART = 0x8F9D;
    static final int GL_PRIMITIVE_RESTART_FIXED_INDEX = 0x8D69;
    static final int GL_TEXTURE_MAX_LEVEL = 0x813D;
    static final int GL_TEXTURE_BASE_LEVEL = 0x813C;
    static final int GL_TEXTURE_1D = 0x0DE0;
    static final int GL_TEXTURE_2D = 0x0DE1;
    static final int GL_TEXTURE_3D = 0x806F;
    static final int GL_TEXTURE_CUBE_MAP = 0x8513;
    static final int GL_ARRAY_BUFFER = 0x8892;
    static final int GL_ELEMENT_ARRAY_BUFFER = 0x8893;
    static final int GL_UNIFORM_BUFFER = 0x8A11;
    static final int GL_FRAMEBUFFER = 0x8D40;
    static final int GL_READ_FRAMEBUFFER = 0x8CA8;
    static final int GL_DRAW_FRAMEBUFFER = 0x8CA9;
    static final int GL_RENDERBUFFER = 0x8D41;
    static final int GL_COLOR_ATTACHMENT0 = 0x8CE0;
    static final int GL_DEPTH_ATTACHMENT = 0x8D00;
    static final int GL_STENCIL_ATTACHMENT = 0x8D20;
    static final int GL_DEPTH_STENCIL_ATTACHMENT = 0x821A;
    static final int GL_VERTEX_SHADER = 0x8B31;
    static final int GL_FRAGMENT_SHADER = 0x8B30;
    static final int GL_GEOMETRY_SHADER = 0x8DD9;
    static final int GL_COMPUTE_SHADER = 0x91B9;
    static final int GL_BLEND = 0x0BE2;
    static final int GL_DEPTH_TEST = 0x0B71;
    static final int GL_CULL_FACE = 0x0B44;
    static final int GL_POLYGON_OFFSET_FILL = 0x8037;
    static final int GL_POLYGON_OFFSET_LINE = 0x2A02;
    static final int GL_POLYGON_OFFSET_POINT = 0x2A01;
    static final int GL_SCISSOR_TEST = 0x0C11;
    static final int GL_STENCIL_TEST = 0x0B90;
    static final int GL_COLOR_LOGIC_OP = 0x0BF2;
    static final int GL_TEXTURE0 = 0x84C0;
    static final int GL_UNSIGNED_BYTE = 0x1401;
    static final int GL_UNSIGNED_SHORT = 0x1403;
    static final int GL_UNSIGNED_INT = 0x1405;
    static final int GL_FLOAT = 0x1406;
    static final int GL_FRAMEBUFFER_COMPLETE = 0x8CD5;
    static final int GL_FRAMEBUFFER_INCOMPLETE_MISSING_ATTACHMENT = 0x8CD7;
    static final int GL_LINK_STATUS = 0x8B82;
    static final int GL_VALIDATE_STATUS = 0x8B83;
    static final int GL_ATTACHED_SHADERS = 0x8B85;
    static final int GL_COMPILE_STATUS = 0x8B81;
    static final int GL_ACTIVE_UNIFORMS = 0x8B86;
    static final int GL_ACTIVE_ATTRIBUTES = 0x8B89;
    static final int GL_INFO_LOG_LENGTH = 0x8B84;
    static final int GL_SHADER_SOURCE_LENGTH = 0x8B88;
    static final int GL_TEXTURE_WIDTH = 0x1000;
    static final int GL_TEXTURE_HEIGHT = 0x1001;
    static final int GL_TEXTURE_INTERNAL_FORMAT = 0x1003;
    static final int GL_BUFFER_SIZE = 0x8764;
    static final int GL_BUFFER_USAGE = 0x8765;
    static final int GL_VERTEX_ATTRIB_ARRAY_ENABLED = 0x8622;
    static final int GL_VERTEX_ATTRIB_ARRAY_BUFFER_BINDING = 0x889F;
    static final int GL_VERTEX_ATTRIB_ARRAY_SIZE = 0x8623;
    static final int GL_VERTEX_ATTRIB_ARRAY_STRIDE = 0x8624;
    static final int GL_VERTEX_ATTRIB_ARRAY_TYPE = 0x8625;
    static final int GL_VERTEX_ATTRIB_ARRAY_NORMALIZED = 0x886A;
    static final int GL_VERTEX_ATTRIB_ARRAY_DIVISOR = 0x88FE;
    static final int GL_MAX_TEXTURE_SIZE = 0x0D33;
    static final int GL_MAX_TEXTURE_IMAGE_UNITS = 0x8872;
    static final int GL_MAX_VERTEX_ATTRIBS = 0x8869;
    static final int GL_VIEWPORT = 0x0BA2;
    static final int GL_VENDOR = 0x1F00;
    static final int GL_RENDERER = 0x1F01;
    static final int GL_VERSION = 0x1F02;
    static final int GL_SHADING_LANGUAGE_VERSION = 0x8B8C;
    static final int GL_EXTENSIONS = 0x1F03;
    static final int GL_NO_ERROR = 0;
    static final int GL_ALREADY_SIGNALED = 0x911A;
    static final int GL_SYNC_GPU_COMMANDS_COMPLETE = 0x9117;

    private DirectGlVulkanSink sink;

    final DirectGlProgramStore programStore = new DirectGlProgramStore(this);
    final DirectGlFramebufferController framebufferController = new DirectGlFramebufferController(this);
    final DirectGlResourceStore resourceStore = new DirectGlResourceStore(this);
    final DirectGlStateTracker stateTracker = new DirectGlStateTracker(this);
    final DirectGlDrawAssembler drawAssembler = new DirectGlDrawAssembler(this);

    // Object spaces.

    // Fixed-function state.

    // Bindings. (Texture/sampler/buffer bindings live in DirectGlResourceStore.)

    // Streaming (repack) buffers in sink space.

    DirectGlRuntime() {
        this.drawAssembler.vertexArrays.put(0, new DirectGlRecords.VertexArray());
    }

    // -- sink management ------------------------------------------------------

    public void setSink(DirectGlVulkanSink sink) {
        if (sink != this.sink) {
            // The draw assembler's streamed-upload buffers are handles in the
            // outgoing sink's numbering; carried into the incoming sink, the next
            // streamed upload would retire (destroy) one of the new sink's own
            // buffers under that number - the fresh stream buffer itself when the
            // new sink renumbers from the same start, silently eating the write.
            // Forget them at the swap; the outgoing sink's buffers are its own
            // to reap.
            this.drawAssembler.forgetStreamBuffers();
            // Every other record kind holds sink identities with the same
            // disease (BH4-5): texture, buffer, renderbuffer and framebuffer
            // records and program handles all keep the outgoing sink's numbers,
            // and the incoming sink restarts its numbering, so a remembered id
            // would aim writes and destroys at the new sink's own unrelated
            // objects. Forget them all at the swap; each kind re-creates its
            // sink copy at its point of need (buffer sync, texture shape
            // ensure, framebuffer realization, program gate re-creation).
            this.resourceStore.forgetSinkIdentities();
            this.framebufferController.forgetSinkIdentities();
            this.programStore.forgetSinkIdentities();
            this.stateTracker.invalidatePushedExtendedState();
        }
        this.sink = sink;
    }

    DirectGlVulkanSink sink() {
        return this.sink;
    }

    int droppedDraws() {
        return this.drawAssembler.droppedDraws;
    }

    // -- register sync / state: DirectGlStateTracker (split stage 4) ---

    // -- lifecycle / context answers ----------------------------------------------

    public void init() {
    }

    public void shutdown() {
        if (this.sink != null) {
            for (DirectGlRecords.Buffer buffer : this.resourceStore.buffers.values()) {
                if (buffer.sinkCreated) {
                    this.sink.bufferOps().destroyBuffer(buffer.sinkId);
                }
            }
            for (DirectGlRecords.Program program : this.programStore.programs.values()) {
                if (program.sinkHandle != 0L) {
                    this.sink.shaderOps().destroyProgram(program.sinkHandle);
                }
                if (program.altSinkHandle != 0L) {
                    this.sink.shaderOps().destroyProgram(program.altSinkHandle);
                }
            }
        }
    }

    public boolean isAvailable() {
        return true;
    }

    public String getName() {
        return "Facet DirectGl (Vulkan 1.3)";
    }

    public boolean hasContext() {
        return true;
    }

    public boolean isCurrent() {
        return true;
    }

    public int getMinGLSLVersion() {
        return 330;
    }

    public void flush() {
    }

    public void finish() {
    }

    public long getContextHandle() {
        return 1L;
    }

    // -- clear / blit issuance: DirectGlFramebufferController (split stage 2) ---

    public void hint(int target, int mode) {
    }

    public void pointParameterf(int pname, float param) {
    }

    public void pointParameteri(int pname, int param) {
    }

    // -- textures / samplers / buffers: DirectGlResourceStore (split stage 3) ---

    // -- framebuffers / renderbuffers: DirectGlFramebufferController (split stage 2) ---

    void blitFramebuffer(int srcX0, int srcY0, int srcX1, int srcY1, int dstX0, int dstY0,
                         int dstX1, int dstY1, int mask, int filter) {
        this.framebufferController.blitFramebuffer(srcX0, srcY0, srcX1, srcY1, dstX0, dstY0, dstX1, dstY1, mask, filter);
    }

    void blitNamedFramebuffer(int readFramebuffer, int drawFramebuffer, int srcX0, int srcY0,
                              int srcX1, int srcY1, int dstX0, int dstY0, int dstX1, int dstY1,
                              int mask, int filter) {
        this.framebufferController.blitNamedFramebuffer(readFramebuffer, drawFramebuffer, srcX0, srcY0, srcX1, srcY1, dstX0, dstY0, dstX1, dstY1, mask, filter);
    }

    // -- shaders / programs / uniforms: DirectGlProgramStore (split stage 1) ---

    static int vkFormatFor(String glslType) {
        return DirectGlProgramStore.vkFormatFor(glslType);
    }
    static int componentCount(String glslType) {
        return DirectGlProgramStore.componentCount(glslType);
    }

    static int glTypeFor(String glslType) {
        return DirectGlProgramStore.glTypeFor(glslType);
    }

    // -- vertex arrays / draw assembly: DirectGlDrawAssembler (split stage 5) ---

    public void abandonTextureStaging(org.soutalab.facet.glcompat.texture.TextureStaging staging) {
    }

}

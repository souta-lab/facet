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
import org.lwjgl.vulkan.VK10;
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
import org.soutalab.facet.shader.features.PackCompilerCapabilities;
import org.soutalab.facet.vulkan.FramebufferBindings;
import static org.soutalab.facet.glcompat.backend.DirectGlRuntime.*;

/**
 * The draw domain of the direct-GL converter: vertex array records and generic attributes,
 * stream repacking, and the draw assembly that submits realized draws to the sink.
 * Extracted from DirectGlRuntime (split stage 5); it reads the other domains through the
 * shell.
 */
final class DirectGlDrawAssembler {

    private final DirectGlRuntime shell;

    private int nextVertexArray = 1;
    final Map<Integer, DirectGlRecords.VertexArray> vertexArrays = new HashMap<>();
    int boundVertexArray;
    // The current generic (non-array) vertex attribute values, one per location.
    // GL's initial value is (0, 0, 0, 1) and the shorter vertexAttrib*f forms fill
    // the components they do not name from it, so the rows start at that value and
    // every writer below restates the components it leaves unnamed (BH11-6: the
    // array used to be zero-filled, and nothing ever read it at all).
    final float[][] genericAttribs = defaultGenericAttribs();
    // The glPrimitiveRestartIndex value; consumed by assembleDraw while the
    // GL_PRIMITIVE_RESTART cap is enabled (BH11-7: the setter used to be empty,
    // so the value was not even stored).
    private int primitiveRestartIndex;

    private static float[][] defaultGenericAttribs() {
        float[][] values = new float[16][4];
        for (float[] row : values) {
            row[3] = 1.0f;
        }
        return values;
    }
    // The streamed uploads' ring buffers on the current sink (see claimStreamSlice);
    // the ids are 0 before the first upload, and forgotten when the sink is replaced
    // (see forgetStreamBuffers). The capacity/cursor pairs are the rings' bump state.
    private long streamVertexSinkId;
    private long streamIndexSinkId;
    private long streamVertexRingCapacity;
    private long streamVertexRingCursor;
    private long streamIndexRingCapacity;
    private long streamIndexRingCursor;
    // Reusable CPU staging for streamed uploads, one per stream kind: the sink's
    // writeBuffer copies out of the handed segment synchronously, so a single
    // scratch serves every upload instead of an allocateDirect per draw (R4-17).
    private ByteBuffer streamVertexScratch;
    private ByteBuffer streamIndexScratch;
    int droppedDraws;
    // The armed GlProbeDrawUvLog line for the draw being assembled, built beside the
    // span and consumed by submit() so the line only prints for a draw that submits.
    private String pendingDrawUvLine;
    // The GL_DRAW_INDIRECT_BUFFER offset the indirect decoders are decoding
    // from, carried to the assembleDraw seat for the LightLevelDump pass split
    // (a multipass family's pass is the call offset over the 20-byte command
    // stride); -1 outside a decoder. A decoder sets it before its command
    // loop and clears it on return, so a non-indirect draw never inherits one.
    private long pendingIndirectBase = -1L;
    // The attribute the most recent repack() failed on, for the drop census context;
    // -1 when that failure was not an attribute bounds failure.
    private int lastRepackAttribIndex = -1;
    private int lastRepackAttribBuffer = -1;
    // The extent that attribute's bounds check failed on (glprobe residual diagnosis,
    // seat B): the three overflow shapes - a raw-address offset, an oversized stride, a
    // tiny shadow - are only separable with these numbers in the drop context.
    private long lastRepackOffset = -1L;
    private int lastRepackStride = -1;
    private int lastRepackShadowCapacity = -1;
    private int lastRepackRangeStart = -1;
    private int lastRepackRangeCount = -1;
    // Scratch for the indirect-skip context (F2): the shadow capacities of the
    // draw's resolved attributes, filled at the skip note and copied into the
    // census ring there - reused across notes so recording a skip allocates
    // nothing, exactly like the lastRepack* fields above.
    private final int[] skipAttribCapsScratch =
            new int[DirectGlDropCensus.MAX_RECORDED_ATTRIB_CAPS];

    /** Every assembler drop counts in the total and in the reason census together. */
    private void noteDrop(DirectGlDropCensus.Reason reason) {
        noteDrop(reason, -1, -1);
    }

    /**
     * A drop with the attribute that failed it: the census ring keeps the context - the
     * bound vertex array, the store's current program, the first failing attribute - so
     * a leg can attribute the drop to the scene state behind it, not just count it.
     * {@code attribIndex} / {@code attribBuffer} are -1 when the drop is not an
     * attribute failure.
     */
    private void noteDrop(DirectGlDropCensus.Reason reason, int attribIndex, int attribBuffer) {
        this.droppedDraws++;
        DirectGlDropCensus.note(reason, this.boundVertexArray,
                this.shell.programStore.currentProgram, attribIndex, attribBuffer);
    }

    /** A drop carrying the repack extent the bounds check failed on beside the attribute. */
    private void noteDrop(DirectGlDropCensus.Reason reason, int attribIndex, int attribBuffer,
                          long repackOffset, int repackStride, int repackShadowCapacity,
                          int repackRangeStart, int repackRangeCount) {
        this.droppedDraws++;
        DirectGlDropCensus.note(reason, this.boundVertexArray,
                this.shell.programStore.currentProgram, attribIndex, attribBuffer,
                repackOffset, repackStride, repackShadowCapacity,
                repackRangeStart, repackRangeCount);
    }

    /**
     * An indirect-originated draw the repack's bounds check refused on extent: the
     * draw is still dropped (it submits nothing) and still counts in the dropped
     * total, but the census records it as an indirect extent skip - no profile
     * Breach - because the command's range past the shadow's current extent is a
     * not-yet-baked slot the guest's GPU culling pass gates off in real GL
     * (FP2-MIRROR-LAG-DERIVATION-2026-12-01 §5.1). The extent fields ride along
     * exactly as a repack_failed note's do, so the skip stays attributable.
     * <p>
     * The note also carries the F2 discrimination context (DIAG-FP2-3B-2026-12-02
     * §6.3): the refused command's own {@code instanceCount} and every resolved
     * attribute's shadow capacity, snapshotted here from the draw's resolved list
     * (a generic column or a buffer without a shadow records -1). Whether the
     * command was itself a reservation and whether the arena was bound on another
     * attribute is what splits the skip stream's remaining mechanisms.
     */
    private void noteIndirectExtentSkip(int instanceCount,
                                        java.util.List<ResolvedAttrib> attribs) {
        this.droppedDraws++;
        int recorded = Math.min(attribs.size(), this.skipAttribCapsScratch.length);
        for (int i = 0; i < recorded; i++) {
            ResolvedAttrib attrib = attribs.get(i);
            int capacity = -1;
            if (!attrib.generic()) {
                DirectGlRecords.Buffer rec = this.shell.resourceStore.buffers.get(attrib.buffer());
                if (rec != null && rec.shadow != null) {
                    capacity = rec.shadow.capacity();
                }
            }
            this.skipAttribCapsScratch[i] = capacity;
        }
        DirectGlDropCensus.noteIndirectExtentSkip(this.boundVertexArray,
                this.shell.programStore.currentProgram,
                this.lastRepackAttribIndex, this.lastRepackAttribBuffer,
                this.lastRepackOffset, this.lastRepackStride,
                this.lastRepackShadowCapacity, this.lastRepackRangeStart,
                this.lastRepackRangeCount,
                instanceCount, this.skipAttribCapsScratch, attribs.size());
    }

    /**
     * Counts a draw the executor's own entry refused outright - an entry this backend
     * does not serve at all (instanced arrays draws, indirect-count draws). The refusal
     * lands in the same total and reason census as every assembler drop, with this
     * assembler's context, instead of escaping to the mod caller as an
     * {@code UnsupportedOperationException}: a refused draw is a missing batch, and the
     * census is where missing batches are read (R-165).
     */
    void noteRefusedDraw(DirectGlDropCensus.Reason reason) {
        noteDrop(reason);
    }

    DirectGlDrawAssembler(DirectGlRuntime shell) {
        this.shell = shell;
    }

    // -- vertex arrays --------------------------------------------------------------------------------

    public int genVertexArrays() {
        int id = this.nextVertexArray++;
        this.vertexArrays.put(id, new DirectGlRecords.VertexArray());
        return id;
    }

    public void deleteVertexArrays(int array) {
        DirectGlRecords.VertexArray removed = this.vertexArrays.remove(array);
        if (this.boundVertexArray == array) {
            this.boundVertexArray = 0;
        }
        if (removed != null) {
            // A dying array releases its buffer references: a buffer the guest
            // deleted while this array referenced it retires now (BH4-3).
            java.util.Set<Integer> referenced = new java.util.HashSet<>();
            if (removed.elementBuffer != 0) {
                referenced.add(removed.elementBuffer);
            }
            for (DirectGlRecords.Attrib attrib : removed.attribs.values()) {
                if (attrib.buffer != 0) {
                    referenced.add(attrib.buffer);
                }
            }
            for (DirectGlRecords.Binding binding : removed.bindings.values()) {
                if (binding.buffer != 0) {
                    referenced.add(binding.buffer);
                }
            }
            for (int buffer : referenced) {
                this.shell.resourceStore.releaseBufferIfDeletePending(buffer);
            }
        }
    }

    /** Whether any live vertex array references the buffer, through an attribute, a
     *  binding, or its element binding (BH4-3's deferred-deletion reference scan). */
    boolean anyVertexArrayReferences(int buffer) {
        for (DirectGlRecords.VertexArray vao : this.vertexArrays.values()) {
            if (vao.elementBuffer == buffer) {
                return true;
            }
            for (DirectGlRecords.Attrib attrib : vao.attribs.values()) {
                if (attrib.buffer == buffer) {
                    return true;
                }
            }
            for (DirectGlRecords.Binding binding : vao.bindings.values()) {
                if (binding.buffer == buffer) {
                    return true;
                }
            }
        }
        return false;
    }

    public boolean isVertexArray(int array) {
        return this.vertexArrays.containsKey(array);
    }

    public void bindVertexArray(int array) {
        this.boundVertexArray = array;
        if (array != 0 && !this.vertexArrays.containsKey(array)) {
            this.vertexArrays.put(array, new DirectGlRecords.VertexArray());
        }
        // The element binding is VAO state, and the array record is its single
        // ledger: the incoming array's own recorded binding becomes the live one.
        // The store's target map mirrors the CURRENT array's binding (bindBuffer
        // maintains it, target-based buffer operations read it), so the array's
        // binding is exported into it here - never imported the other way. The old
        // import overwrote the incoming array's element buffer with whatever a
        // previous array had left bound at the target, while the array's
        // attributes (written straight into the record) stayed its own: an indexed
        // draw then assembled its IndexSpan from the wrong element buffer and
        // rasterised degenerate triangles without a single refusal (glprobe S1 -
        // the display list's uint32 EBO read as uint16 under the probe's VAO).
        DirectGlRecords.VertexArray vao = currentVertexArray();
        if (vao.elementBuffer == 0) {
            this.shell.resourceStore.boundBuffers.remove(GL_ELEMENT_ARRAY_BUFFER);
        } else {
            this.shell.resourceStore.boundBuffers.put(GL_ELEMENT_ARRAY_BUFFER, vao.elementBuffer);
        }
    }

    DirectGlRecords.VertexArray currentVertexArray() {
        return this.vertexArrays.computeIfAbsent(this.boundVertexArray,
                key -> new DirectGlRecords.VertexArray());
    }

    private DirectGlRecords.Attrib attrib(int index) {
        DirectGlRecords.VertexArray vao = currentVertexArray();
        // Every attribute mutator funnels through here before writing fields, so the
        // bump invalidates the resolved-layout cache ahead of the mutation it precedes.
        vao.attribsVersion++;
        return vao.attribs.computeIfAbsent(index, key -> new DirectGlRecords.Attrib());
    }

    public void vertexAttribPointer(int index, int size, int type, boolean normalized, int stride,
                                    long pointer) {
        DirectGlRecords.Attrib attrib = attrib(index);
        int previousBuffer = attrib.buffer;
        attrib.size = size;
        attrib.type = type;
        attrib.normalized = normalized;
        attrib.stride = stride;
        attrib.offset = pointer;
        attrib.integer = false;
        Integer buffer = this.shell.resourceStore.boundBuffers.get(GL_ARRAY_BUFFER);
        attrib.buffer = buffer == null ? 0 : buffer;
        if (previousBuffer != 0 && previousBuffer != attrib.buffer) {
            this.shell.resourceStore.releaseBufferIfDeletePending(previousBuffer);
        }
    }

    public void vertexAttribIPointer(int index, int size, int type, int stride, long pointer) {
        vertexAttribPointer(index, size, type, false, stride, pointer);
        attrib(index).integer = true;
    }

    public void enableVertexAttribArray(int index) {
        attrib(index).enabled = true;
    }

    public void disableVertexAttribArray(int index) {
        attrib(index).enabled = false;
    }

    public void vertexAttribDivisor(int index, int divisor) {
        attrib(index).divisor = divisor;
    }

    public void vertexAttribFormat(int attribindex, int size, int type, boolean normalized,
                                   int relativeoffset) {
        DirectGlRecords.Attrib attrib = attrib(attribindex);
        attrib.size = size;
        attrib.type = type;
        attrib.normalized = normalized;
        attrib.offset = relativeoffset;
        attrib.integer = false;
    }

    public void vertexAttribIFormat(int attribindex, int size, int type, int relativeoffset) {
        vertexAttribFormat(attribindex, size, type, false, relativeoffset);
        attrib(attribindex).integer = true;
    }

    public void vertexAttribBinding(int attribindex, int bindingindex) {
        attrib(attribindex).bindingIndex = bindingindex;
    }

    public void bindVertexBuffer(int bindingindex, int buffer, long offset, int stride) {
        DirectGlRecords.VertexArray vao = currentVertexArray();
        vao.attribsVersion++;
        DirectGlRecords.Binding binding = vao.bindings
                .computeIfAbsent(bindingindex, key -> new DirectGlRecords.Binding());
        int previousBuffer = binding.buffer;
        binding.buffer = buffer;
        binding.offset = offset;
        binding.stride = stride;
        if (previousBuffer != 0 && previousBuffer != buffer) {
            this.shell.resourceStore.releaseBufferIfDeletePending(previousBuffer);
        }
    }

    public void getVertexAttribi(int index, int pname, IntBuffer params) {
        DirectGlRecords.Attrib attrib = currentVertexArray().attribs.get(index);
        int value = 0;
        if (attrib != null) {
            value = switch (pname) {
                case GL_VERTEX_ATTRIB_ARRAY_ENABLED -> attrib.enabled ? 1 : 0;
                case GL_VERTEX_ATTRIB_ARRAY_BUFFER_BINDING -> attrib.buffer;
                case GL_VERTEX_ATTRIB_ARRAY_SIZE -> attrib.size;
                case GL_VERTEX_ATTRIB_ARRAY_STRIDE -> attrib.stride;
                case GL_VERTEX_ATTRIB_ARRAY_TYPE -> attrib.type;
                case GL_VERTEX_ATTRIB_ARRAY_NORMALIZED -> attrib.normalized ? 1 : 0;
                case GL_VERTEX_ATTRIB_ARRAY_DIVISOR -> attrib.divisor;
                default -> 0;
            };
        }
        if (params.hasRemaining()) {
            params.put(params.position(), value);
        }
    }

    public void vertexAttrib2f(int index, float v0, float v1) {
        // GL fills the unnamed components from the default (0, 0, 0, 1): a 2f
        // write is the value (x, y, 0, 1), not (x, y, stale, stale).
        this.genericAttribs[index][0] = v0;
        this.genericAttribs[index][1] = v1;
        this.genericAttribs[index][2] = 0.0f;
        this.genericAttribs[index][3] = 1.0f;
    }

    public void vertexAttrib3f(int index, float v0, float v1, float v2) {
        this.genericAttribs[index][0] = v0;
        this.genericAttribs[index][1] = v1;
        this.genericAttribs[index][2] = v2;
        this.genericAttribs[index][3] = 1.0f;
    }

    public void vertexAttrib4f(int index, float v0, float v1, float v2, float v3) {
        this.genericAttribs[index][0] = v0;
        this.genericAttribs[index][1] = v1;
        this.genericAttribs[index][2] = v2;
        this.genericAttribs[index][3] = v3;
    }

    public void primitiveRestartIndex(int index) {
        this.primitiveRestartIndex = index;
    }

    // -- draw assembly -----------------------------------------------------------------------------------

    private static ByteBuffer bufferOf(ShortBuffer buffer) {
        return DirectGlResourceStore.bufferOf(buffer);
    }

    private static ByteBuffer bufferOf(IntBuffer buffer) {
        return DirectGlResourceStore.bufferOf(buffer);
    }

    private static int typeSize(int glType) {
        return switch (glType) {
            case 0x1400, 0x1401 -> 1; // BYTE, UNSIGNED_BYTE
            case 0x1402, 0x1403 -> 2; // SHORT, UNSIGNED_SHORT
            case 0x1404, 0x1405, 0x1406 -> 4; // INT, UNSIGNED_INT, FLOAT
            case 0x140A -> 8; // DOUBLE
            default -> 4;
        };
    }

    /**
     * The one GL-type to Vulkan-format table for vertex attributes (glprobe seat 1): the
     * pipeline's vertex input is described by the data's real formats, never by the shader's
     * declared GLSL types - a declared {@code vec4} fed by a packed {@code ubyte4} colour or
     * a {@code float2} texcoord otherwise reads across attribute boundaries. Sizes are
     * component counts, clamped to the four a vertex attribute can carry; a type the table
     * does not know falls back to a full float4, the declared-type mapping's old default.
     * Integer-pointer attributes and non-normalized integral data take the integer formats;
     * normalized integral data takes the UNORM/SNORM formats.
     */
    private static int vkFormatForAttrib(int size, int type, boolean normalized, boolean integer) {
        return vkFormatForComponents(Math.max(1, Math.min(4, size)), type, normalized, integer);
    }

    /**
     * The same table keyed by an explicit component count: the repack arrangement
     * widens an attribute's format to fill its padded slot (see {@link #slotBytes}),
     * so the format's byte size - the sink's one offset derivation - equals the slot
     * the writer packed. Extra components are filled by the format itself and never
     * read past the shader's declared input.
     */
    private static int vkFormatForComponents(int n, int type, boolean normalized, boolean integer) {
        return switch (type) {
            case 0x1406 -> pick(n, VK10.VK_FORMAT_R32_SFLOAT, VK10.VK_FORMAT_R32G32_SFLOAT,
                    VK10.VK_FORMAT_R32G32B32_SFLOAT, VK10.VK_FORMAT_R32G32B32A32_SFLOAT); // FLOAT
            case 0x140A -> pick(n, VK10.VK_FORMAT_R64_SFLOAT, VK10.VK_FORMAT_R64G64_SFLOAT,
                    VK10.VK_FORMAT_R64G64B64_SFLOAT, VK10.VK_FORMAT_R64G64B64A64_SFLOAT); // DOUBLE
            case 0x1401 -> integer || !normalized // UNSIGNED_BYTE
                    ? pick(n, VK10.VK_FORMAT_R8_UINT, VK10.VK_FORMAT_R8G8_UINT,
                            VK10.VK_FORMAT_R8G8B8_UINT, VK10.VK_FORMAT_R8G8B8A8_UINT)
                    : pick(n, VK10.VK_FORMAT_R8_UNORM, VK10.VK_FORMAT_R8G8_UNORM,
                            VK10.VK_FORMAT_R8G8B8_UNORM, VK10.VK_FORMAT_R8G8B8A8_UNORM);
            case 0x1400 -> integer || !normalized // BYTE
                    ? pick(n, VK10.VK_FORMAT_R8_SINT, VK10.VK_FORMAT_R8G8_SINT,
                            VK10.VK_FORMAT_R8G8B8_SINT, VK10.VK_FORMAT_R8G8B8A8_SINT)
                    : pick(n, VK10.VK_FORMAT_R8_SNORM, VK10.VK_FORMAT_R8G8_SNORM,
                            VK10.VK_FORMAT_R8G8B8_SNORM, VK10.VK_FORMAT_R8G8B8A8_SNORM);
            case 0x1403 -> integer || !normalized // UNSIGNED_SHORT
                    ? pick(n, VK10.VK_FORMAT_R16_UINT, VK10.VK_FORMAT_R16G16_UINT,
                            VK10.VK_FORMAT_R16G16B16_UINT, VK10.VK_FORMAT_R16G16B16A16_UINT)
                    : pick(n, VK10.VK_FORMAT_R16_UNORM, VK10.VK_FORMAT_R16G16_UNORM,
                            VK10.VK_FORMAT_R16G16B16_UNORM, VK10.VK_FORMAT_R16G16B16A16_UNORM);
            case 0x1402 -> integer || !normalized // SHORT
                    ? pick(n, VK10.VK_FORMAT_R16_SINT, VK10.VK_FORMAT_R16G16_SINT,
                            VK10.VK_FORMAT_R16G16B16_SINT, VK10.VK_FORMAT_R16G16B16A16_SINT)
                    : pick(n, VK10.VK_FORMAT_R16_SNORM, VK10.VK_FORMAT_R16G16_SNORM,
                            VK10.VK_FORMAT_R16G16B16_SNORM, VK10.VK_FORMAT_R16G16B16A16_SNORM);
            case 0x1405 -> pick(n, VK10.VK_FORMAT_R32_UINT, VK10.VK_FORMAT_R32G32_UINT,
                    VK10.VK_FORMAT_R32G32B32_UINT, VK10.VK_FORMAT_R32G32B32A32_UINT); // UNSIGNED_INT
            case 0x1404 -> pick(n, VK10.VK_FORMAT_R32_SINT, VK10.VK_FORMAT_R32G32_SINT,
                    VK10.VK_FORMAT_R32G32B32_SINT, VK10.VK_FORMAT_R32G32B32A32_SINT); // INT
            default -> VK10.VK_FORMAT_R32G32B32A32_SFLOAT;
        };
    }

    private static int pick(int components, int one, int two, int three, int four) {
        return components == 1 ? one : components == 2 ? two : components == 3 ? three : four;
    }

    /**
     * The vertex layout the draw's data actually has, in the sink's vocabulary: one entry per
     * resolved attribute, in the same ascending-location order the canonical and repack
     * arrangements pack the attributes in, so cumulative real byte sizes are the offsets.
     */
    private static DirectGlVulkanSink.AttribDesc[] layoutOf(java.util.List<ResolvedAttrib> attribs,
            java.util.Map<Integer, String> declaredTypes) {
        DirectGlVulkanSink.AttribDesc[] layout = new DirectGlVulkanSink.AttribDesc[attribs.size()];
        for (int i = 0; i < attribs.size(); i++) {
            ResolvedAttrib attrib = attribs.get(i);
            layout[i] = new DirectGlVulkanSink.AttribDesc(attrib.index(),
                    reconcileWithDeclaredInput(
                            vkFormatForAttrib(attrib.size(), attrib.type(), attrib.normalized(),
                                    attrib.integer()),
                            declaredTypes.get(attrib.index())));
        }
        return layout;
    }

    // -- declared-input reconciliation (fp2 rerun #11, VUID Input-08733) ------
    //
    // The table above describes the data: component count, scalar width and
    // byte size are the guest's, and the sink derives its offsets from them.
    // But a Vulkan pipeline's vertex input format must also carry the same
    // numeric type as the shader's declared input at that location - GL
    // resolves the same mismatch by its pointer conversion rules and never
    // asks. The fp2 acceptance run measured the unreconciled shape as
    // VUID-VkGraphicsPipelineCreateInfo-Input-08733: an unsigned-int
    // attribute feeding a declared int input (location 1), and a packed
    // ubyte4 feeding a declared vec3 (location 4). The reconciliation
    // therefore splits the format's two halves: the data keeps the width and
    // the count, the declaration takes the numeric class - an integer tag
    // flips signedness (the guest's bits are delivered unchanged, exactly
    // GL's integer-pointer delivery), and integral data feeding a float
    // input takes the SCALED form, which is GL's pointer conversion (the
    // integer value delivered as a float) in Vulkan's vocabulary. Normalized
    // data already converts (UNORM/SNORM are float-class) and float data
    // already matches a float input, so both pass through. Two shapes have
    // no vertex format and stay as the data table made them, named here
    // rather than silently converted: 32-bit integral data feeding a float
    // input (no R32 SCALED form exists), and float data feeding an integer
    // input (no format converts float to int).

    private static final int DECLARED_FLOAT = 0;
    private static final int DECLARED_SINT = 1;
    private static final int DECLARED_UINT = 2;
    private static final int DECLARED_OTHER = 3;

    /** The numeric class a declared GLSL input type demands of its format. */
    private static int declaredClassOf(String glslType) {
        if (glslType == null) {
            return DECLARED_OTHER;
        }
        return switch (glslType) {
            case "float", "vec2", "vec3", "vec4", "double", "dvec2", "dvec3", "dvec4",
                    "mat2", "mat3", "mat4", "dmat2", "dmat3", "dmat4" -> DECLARED_FLOAT;
            case "int", "ivec2", "ivec3", "ivec4" -> DECLARED_SINT;
            case "uint", "uvec2", "uvec3", "uvec4" -> DECLARED_UINT;
            default -> DECLARED_OTHER;
        };
    }

    /** The component count a declared GLSL input type carries, or -1 where a generic column cannot stand in for it. */
    private static int declaredComponentsOf(String glslType) {
        if (glslType == null) {
            return -1;
        }
        return switch (glslType) {
            case "float", "double", "int", "uint" -> 1;
            case "vec2", "dvec2", "ivec2", "uvec2" -> 2;
            case "vec3", "dvec3", "ivec3", "uvec3" -> 3;
            case "vec4", "dvec4", "ivec4", "uvec4" -> 4;
            // A matrix input occupies consecutive locations column by column, and
            // which locations the translator assigned is not visible from the
            // declared type alone; matrix locations keep the previous behaviour.
            default -> -1;
        };
    }

    /**
     * The draw's attribute list with a synthesized constant column for every
     * declared program input no enabled array feeds (BH11-6). GL supplies such a
     * location from the generic vertex attribute state on every vertex - the
     * fixed-function colour, normal and texcoord feeds all arrive this way when a
     * guest sets them with glColor/glNormal/glVertexAttrib4f instead of an array -
     * so leaving the location undescribed made the shader read an undefined value
     * where GL promises the generic one. Returns the input list unchanged when
     * nothing is missing, so the resolved-attribute and layout caches keep their
     * identity fast path.
     */
    private java.util.List<ResolvedAttrib> withGenericColumns(java.util.List<ResolvedAttrib> attribs,
                                                              DirectGlRecords.Program program) {
        if (program == null || program.compiled == null) {
            return attribs;
        }
        java.util.Set<Integer> fed = new java.util.HashSet<>();
        for (ResolvedAttrib attrib : attribs) {
            fed.add(attrib.index());
        }
        java.util.List<ResolvedAttrib> merged = null;
        for (var attribute : program.compiled.attributes()) {
            int location = attribute.location();
            if (location < 0 || location >= this.genericAttribs.length || fed.contains(location)) {
                continue;
            }
            int components = declaredComponentsOf(attribute.type());
            if (components <= 0) {
                continue;
            }
            if (merged == null) {
                merged = new java.util.ArrayList<>(attribs);
            }
            merged.add(ResolvedAttrib.genericColumn(location, components));
        }
        if (merged == null) {
            return attribs;
        }
        merged.sort(java.util.Comparator.comparingInt(ResolvedAttrib::index));
        return merged;
    }

    /** The declared input types of the draw's program, by location. */
    private static java.util.Map<Integer, String> declaredTypesOf(DirectGlRecords.Program program) {
        if (program == null || program.compiled == null) {
            return java.util.Map.of();
        }
        java.util.Map<Integer, String> out = new java.util.HashMap<>();
        for (var attribute : program.compiled.attributes()) {
            out.put(attribute.location(), attribute.type());
        }
        return out;
    }

    /**
     * The data format reconciled with the declared input at its location, per
     * the split above: same byte size in every case, so neither arrangement's
     * offsets move.
     */
    static int reconcileWithDeclaredInput(int dataFormat, String declaredType) {
        int declared = declaredClassOf(declaredType);
        if (declared == DECLARED_OTHER || declared == formatClassOf(dataFormat)) {
            return dataFormat;
        }
        if (declared == DECLARED_FLOAT) {
            int scaled = scaledCounterpart(dataFormat);
            return scaled != 0 ? scaled : dataFormat;
        }
        int flipped = declared == DECLARED_SINT
                ? sintCounterpart(dataFormat) : uintCounterpart(dataFormat);
        return flipped != 0 ? flipped : dataFormat;
    }

    /** DECLARED_* for a format the data table can produce; OTHER for the rest. */
    private static int formatClassOf(int vkFormat) {
        return switch (vkFormat) {
            case VK10.VK_FORMAT_R8_UNORM, VK10.VK_FORMAT_R8G8_UNORM, VK10.VK_FORMAT_R8G8B8_UNORM,
                    VK10.VK_FORMAT_R8G8B8A8_UNORM, VK10.VK_FORMAT_R8_SNORM, VK10.VK_FORMAT_R8G8_SNORM,
                    VK10.VK_FORMAT_R8G8B8_SNORM, VK10.VK_FORMAT_R8G8B8A8_SNORM,
                    VK10.VK_FORMAT_R16_UNORM, VK10.VK_FORMAT_R16G16_UNORM,
                    VK10.VK_FORMAT_R16G16B16_UNORM, VK10.VK_FORMAT_R16G16B16A16_UNORM,
                    VK10.VK_FORMAT_R16_SNORM, VK10.VK_FORMAT_R16G16_SNORM,
                    VK10.VK_FORMAT_R16G16B16_SNORM, VK10.VK_FORMAT_R16G16B16A16_SNORM,
                    VK10.VK_FORMAT_R16_SFLOAT, VK10.VK_FORMAT_R16G16_SFLOAT,
                    VK10.VK_FORMAT_R16G16B16_SFLOAT, VK10.VK_FORMAT_R16G16B16A16_SFLOAT,
                    VK10.VK_FORMAT_R32_SFLOAT, VK10.VK_FORMAT_R32G32_SFLOAT,
                    VK10.VK_FORMAT_R32G32B32_SFLOAT, VK10.VK_FORMAT_R32G32B32A32_SFLOAT,
                    VK10.VK_FORMAT_R64_SFLOAT, VK10.VK_FORMAT_R64G64_SFLOAT,
                    VK10.VK_FORMAT_R64G64B64_SFLOAT, VK10.VK_FORMAT_R64G64B64A64_SFLOAT -> DECLARED_FLOAT;
            case VK10.VK_FORMAT_R8_SINT, VK10.VK_FORMAT_R8G8_SINT, VK10.VK_FORMAT_R8G8B8_SINT,
                    VK10.VK_FORMAT_R8G8B8A8_SINT, VK10.VK_FORMAT_R16_SINT, VK10.VK_FORMAT_R16G16_SINT,
                    VK10.VK_FORMAT_R16G16B16_SINT, VK10.VK_FORMAT_R16G16B16A16_SINT,
                    VK10.VK_FORMAT_R32_SINT, VK10.VK_FORMAT_R32G32_SINT,
                    VK10.VK_FORMAT_R32G32B32_SINT, VK10.VK_FORMAT_R32G32B32A32_SINT,
                    VK10.VK_FORMAT_R8_SSCALED, VK10.VK_FORMAT_R8G8_SSCALED,
                    VK10.VK_FORMAT_R8G8B8_SSCALED, VK10.VK_FORMAT_R8G8B8A8_SSCALED,
                    VK10.VK_FORMAT_R16_SSCALED, VK10.VK_FORMAT_R16G16_SSCALED,
                    VK10.VK_FORMAT_R16G16B16_SSCALED, VK10.VK_FORMAT_R16G16B16A16_SSCALED -> DECLARED_SINT;
            case VK10.VK_FORMAT_R8_UINT, VK10.VK_FORMAT_R8G8_UINT, VK10.VK_FORMAT_R8G8B8_UINT,
                    VK10.VK_FORMAT_R8G8B8A8_UINT, VK10.VK_FORMAT_R16_UINT, VK10.VK_FORMAT_R16G16_UINT,
                    VK10.VK_FORMAT_R16G16B16_UINT, VK10.VK_FORMAT_R16G16B16A16_UINT,
                    VK10.VK_FORMAT_R32_UINT, VK10.VK_FORMAT_R32G32_UINT,
                    VK10.VK_FORMAT_R32G32B32_UINT, VK10.VK_FORMAT_R32G32B32A32_UINT,
                    VK10.VK_FORMAT_R8_USCALED, VK10.VK_FORMAT_R8G8_USCALED,
                    VK10.VK_FORMAT_R8G8B8_USCALED, VK10.VK_FORMAT_R8G8B8A8_USCALED,
                    VK10.VK_FORMAT_R16_USCALED, VK10.VK_FORMAT_R16G16_USCALED,
                    VK10.VK_FORMAT_R16G16B16_USCALED, VK10.VK_FORMAT_R16G16B16A16_USCALED -> DECLARED_UINT;
            default -> DECLARED_OTHER;
        };
    }

    /** The SINT form of an unsigned integer format (same width and count), or 0. */
    private static int sintCounterpart(int vkFormat) {
        return switch (vkFormat) {
            case VK10.VK_FORMAT_R8_UINT -> VK10.VK_FORMAT_R8_SINT;
            case VK10.VK_FORMAT_R8G8_UINT -> VK10.VK_FORMAT_R8G8_SINT;
            case VK10.VK_FORMAT_R8G8B8_UINT -> VK10.VK_FORMAT_R8G8B8_SINT;
            case VK10.VK_FORMAT_R8G8B8A8_UINT -> VK10.VK_FORMAT_R8G8B8A8_SINT;
            case VK10.VK_FORMAT_R16_UINT -> VK10.VK_FORMAT_R16_SINT;
            case VK10.VK_FORMAT_R16G16_UINT -> VK10.VK_FORMAT_R16G16_SINT;
            case VK10.VK_FORMAT_R16G16B16_UINT -> VK10.VK_FORMAT_R16G16B16_SINT;
            case VK10.VK_FORMAT_R16G16B16A16_UINT -> VK10.VK_FORMAT_R16G16B16A16_SINT;
            case VK10.VK_FORMAT_R32_UINT -> VK10.VK_FORMAT_R32_SINT;
            case VK10.VK_FORMAT_R32G32_UINT -> VK10.VK_FORMAT_R32G32_SINT;
            case VK10.VK_FORMAT_R32G32B32_UINT -> VK10.VK_FORMAT_R32G32B32_SINT;
            case VK10.VK_FORMAT_R32G32B32A32_UINT -> VK10.VK_FORMAT_R32G32B32A32_SINT;
            case VK10.VK_FORMAT_R8_USCALED -> VK10.VK_FORMAT_R8_SSCALED;
            case VK10.VK_FORMAT_R8G8_USCALED -> VK10.VK_FORMAT_R8G8_SSCALED;
            case VK10.VK_FORMAT_R8G8B8_USCALED -> VK10.VK_FORMAT_R8G8B8_SSCALED;
            case VK10.VK_FORMAT_R8G8B8A8_USCALED -> VK10.VK_FORMAT_R8G8B8A8_SSCALED;
            case VK10.VK_FORMAT_R16_USCALED -> VK10.VK_FORMAT_R16_SSCALED;
            case VK10.VK_FORMAT_R16G16_USCALED -> VK10.VK_FORMAT_R16G16_SSCALED;
            case VK10.VK_FORMAT_R16G16B16_USCALED -> VK10.VK_FORMAT_R16G16B16_SSCALED;
            case VK10.VK_FORMAT_R16G16B16A16_USCALED -> VK10.VK_FORMAT_R16G16B16A16_SSCALED;
            default -> 0;
        };
    }

    /** The UINT form of a signed integer format (same width and count), or 0. */
    private static int uintCounterpart(int vkFormat) {
        return switch (vkFormat) {
            case VK10.VK_FORMAT_R8_SINT -> VK10.VK_FORMAT_R8_UINT;
            case VK10.VK_FORMAT_R8G8_SINT -> VK10.VK_FORMAT_R8G8_UINT;
            case VK10.VK_FORMAT_R8G8B8_SINT -> VK10.VK_FORMAT_R8G8B8_UINT;
            case VK10.VK_FORMAT_R8G8B8A8_SINT -> VK10.VK_FORMAT_R8G8B8A8_UINT;
            case VK10.VK_FORMAT_R16_SINT -> VK10.VK_FORMAT_R16_UINT;
            case VK10.VK_FORMAT_R16G16_SINT -> VK10.VK_FORMAT_R16G16_UINT;
            case VK10.VK_FORMAT_R16G16B16_SINT -> VK10.VK_FORMAT_R16G16B16_UINT;
            case VK10.VK_FORMAT_R16G16B16A16_SINT -> VK10.VK_FORMAT_R16G16B16A16_UINT;
            case VK10.VK_FORMAT_R32_SINT -> VK10.VK_FORMAT_R32_UINT;
            case VK10.VK_FORMAT_R32G32_SINT -> VK10.VK_FORMAT_R32G32_UINT;
            case VK10.VK_FORMAT_R32G32B32_SINT -> VK10.VK_FORMAT_R32G32B32_UINT;
            case VK10.VK_FORMAT_R32G32B32A32_SINT -> VK10.VK_FORMAT_R32G32B32A32_UINT;
            case VK10.VK_FORMAT_R8_SSCALED -> VK10.VK_FORMAT_R8_USCALED;
            case VK10.VK_FORMAT_R8G8_SSCALED -> VK10.VK_FORMAT_R8G8_USCALED;
            case VK10.VK_FORMAT_R8G8B8_SSCALED -> VK10.VK_FORMAT_R8G8B8_USCALED;
            case VK10.VK_FORMAT_R8G8B8A8_SSCALED -> VK10.VK_FORMAT_R8G8B8A8_USCALED;
            case VK10.VK_FORMAT_R16_SSCALED -> VK10.VK_FORMAT_R16_USCALED;
            case VK10.VK_FORMAT_R16G16_SSCALED -> VK10.VK_FORMAT_R16G16_USCALED;
            case VK10.VK_FORMAT_R16G16B16_SSCALED -> VK10.VK_FORMAT_R16G16B16_USCALED;
            case VK10.VK_FORMAT_R16G16B16A16_SSCALED -> VK10.VK_FORMAT_R16G16B16A16_USCALED;
            default -> 0;
        };
    }

    /** The SCALED form of an 8/16-bit integer format, or 0 where none exists. */
    private static int scaledCounterpart(int vkFormat) {
        return switch (vkFormat) {
            case VK10.VK_FORMAT_R8_UINT -> VK10.VK_FORMAT_R8_USCALED;
            case VK10.VK_FORMAT_R8G8_UINT -> VK10.VK_FORMAT_R8G8_USCALED;
            case VK10.VK_FORMAT_R8G8B8_UINT -> VK10.VK_FORMAT_R8G8B8_USCALED;
            case VK10.VK_FORMAT_R8G8B8A8_UINT -> VK10.VK_FORMAT_R8G8B8A8_USCALED;
            case VK10.VK_FORMAT_R16_UINT -> VK10.VK_FORMAT_R16_USCALED;
            case VK10.VK_FORMAT_R16G16_UINT -> VK10.VK_FORMAT_R16G16_USCALED;
            case VK10.VK_FORMAT_R16G16B16_UINT -> VK10.VK_FORMAT_R16G16B16_USCALED;
            case VK10.VK_FORMAT_R16G16B16A16_UINT -> VK10.VK_FORMAT_R16G16B16A16_USCALED;
            case VK10.VK_FORMAT_R8_SINT -> VK10.VK_FORMAT_R8_SSCALED;
            case VK10.VK_FORMAT_R8G8_SINT -> VK10.VK_FORMAT_R8G8_SSCALED;
            case VK10.VK_FORMAT_R8G8B8_SINT -> VK10.VK_FORMAT_R8G8B8_SSCALED;
            case VK10.VK_FORMAT_R8G8B8A8_SINT -> VK10.VK_FORMAT_R8G8B8A8_SSCALED;
            case VK10.VK_FORMAT_R16_SINT -> VK10.VK_FORMAT_R16_SSCALED;
            case VK10.VK_FORMAT_R16G16_SINT -> VK10.VK_FORMAT_R16G16_SSCALED;
            case VK10.VK_FORMAT_R16G16B16_SINT -> VK10.VK_FORMAT_R16G16B16_SSCALED;
            case VK10.VK_FORMAT_R16G16B16A16_SINT -> VK10.VK_FORMAT_R16G16B16A16_SSCALED;
            default -> 0;
        };
    }

    /**
     * The byte alignment every repack slot and the packed stride are rounded to. A
     * Vulkan vertex attribute's address (binding offset + stride × vertex + attribute
     * offset) must be a multiple of its format's scalar size; with every slot and the
     * stride a multiple of four, that holds for every scalar up to a float - the whole
     * fixed-function family (a 3-byte normal packed tight makes the stride 27, and
     * every float attribute after the first vertex reads at an odd multiple of 27:
     * VUID-10390, device-loss grade on RADV).
     */
    private static final int REPACK_ALIGNMENT = 4;

    /**
     * One attribute's slot in the repack arrangement: its real byte size padded to
     * {@link #REPACK_ALIGNMENT}. The writer packs slots, and the pipeline side derives
     * its offsets from the formats {@link #paddedLayoutOf} hands over - the same slot
     * sizes from one constant, so the two derivations cannot drift apart.
     */
    private static int slotBytes(ResolvedAttrib attrib) {
        int bytes = attrib.byteSize();
        return (bytes + REPACK_ALIGNMENT - 1) / REPACK_ALIGNMENT * REPACK_ALIGNMENT;
    }

    /**
     * The repack arrangement's layout: each attribute's format widened to fill its
     * padded slot, so the format's byte size (the sink's offset derivation) is the
     * slot the writer packed. The canonical arrangement keeps the tight
     * {@link #layoutOf} - it describes the guest's own bytes, which are not padded.
     */
    private static DirectGlVulkanSink.AttribDesc[] paddedLayoutOf(java.util.List<ResolvedAttrib> attribs,
            java.util.Map<Integer, String> declaredTypes) {
        DirectGlVulkanSink.AttribDesc[] layout = new DirectGlVulkanSink.AttribDesc[attribs.size()];
        for (int i = 0; i < attribs.size(); i++) {
            ResolvedAttrib attrib = attribs.get(i);
            layout[i] = new DirectGlVulkanSink.AttribDesc(attrib.index(),
                    reconcileWithDeclaredInput(
                            vkFormatForComponents(slotBytes(attrib) / typeSize(attrib.type()),
                                    attrib.type(), attrib.normalized(), attrib.integer()),
                            declaredTypes.get(attrib.index())));
        }
        return layout;
    }

    private static PrimitiveTopology topologyOf(int mode) {
        return switch (mode) {
            case GL_POINTS -> PrimitiveTopology.POINTS;
            case GL_LINES -> PrimitiveTopology.LINES;
            case GL_LINE_STRIP, GL_LINE_LOOP -> PrimitiveTopology.LINE_STRIP;
            case GL_TRIANGLE_STRIP -> PrimitiveTopology.TRIANGLE_STRIP;
            case GL_TRIANGLE_FAN -> PrimitiveTopology.TRIANGLE_FAN;
            case GL_LINES_ADJACENCY -> PrimitiveTopology.LINES_ADJACENCY;
            case GL_LINE_STRIP_ADJACENCY -> PrimitiveTopology.LINE_STRIP_ADJACENCY;
            case GL_TRIANGLES_ADJACENCY -> PrimitiveTopology.TRIANGLES_ADJACENCY;
            case GL_TRIANGLE_STRIP_ADJACENCY -> PrimitiveTopology.TRIANGLE_STRIP_ADJACENCY;
            default -> PrimitiveTopology.TRIANGLES;
        };
    }

    /** One enabled attribute, resolved against its binding; divisor &gt; 0 marks a per-instance attribute. */
    private record ResolvedAttrib(int index, int buffer, int size, int type, boolean normalized,
                                  boolean integer, int stride, long offset, boolean generic,
                                  int divisor) {
        int byteSize() {
            return size * typeSize(type);
        }

        int effectiveStride() {
            return stride == 0 ? byteSize() : stride;
        }

        /**
         * The constant column for a declared program input no enabled array feeds:
         * GL supplies the location's generic value (the vertexAttrib*f state) to
         * every vertex, so the repack arrangement synthesizes a float column of
         * that value instead of leaving the input to read whatever the pipeline
         * finds at an undescribed location (BH11-6).
         */
        static ResolvedAttrib genericColumn(int index, int size) {
            return new ResolvedAttrib(index, 0, size, GL_FLOAT, false, false, 0, 0L, true, 0);
        }
    }

    // The resolved-attribute cache: a draw's resolution depends only on the bound
    // array's attributes and bindings, which change solely through attrib(int) and
    // bindVertexBuffer (both bump the array's attribsVersion). Mods typically set a
    // VAO up once and draw it many times, so the rebuild - list, sort, records - is
    // paid once per state change instead of once per draw. Callers never mutate the
    // returned list.
    private DirectGlRecords.VertexArray cachedAttribsVao;
    private long cachedAttribsVersion = -1L;
    private java.util.List<ResolvedAttrib> cachedAttribs;
    private DirectGlVulkanSink.AttribDesc[] cachedLayout;
    private DirectGlRecords.Program cachedLayoutProgram;

    /** Whether the bound vertex array carries an enabled instanced (divisor &gt; 0) attribute. */
    private boolean hasDivisorAttrib() {
        for (DirectGlRecords.Attrib attrib : currentVertexArray().attribs.values()) {
            if (attrib.enabled && attrib.divisor > 0) {
                return true;
            }
        }
        return false;
    }

    private java.util.List<ResolvedAttrib> resolvedAttribs() {
        DirectGlRecords.VertexArray vao = currentVertexArray();
        if (vao == this.cachedAttribsVao && vao.attribsVersion == this.cachedAttribsVersion
                && this.cachedAttribs != null) {
            return this.cachedAttribs;
        }
        java.util.List<ResolvedAttrib> out = new java.util.ArrayList<>();
        java.util.List<Integer> indices = new java.util.ArrayList<>(vao.attribs.keySet());
        java.util.Collections.sort(indices);
        for (int index : indices) {
            DirectGlRecords.Attrib attrib = vao.attribs.get(index);
            if (!attrib.enabled) {
                continue;
            }
            int buffer = attrib.buffer;
            long offset = attrib.offset;
            int stride = attrib.stride;
            if (attrib.bindingIndex >= 0) {
                DirectGlRecords.Binding binding = vao.bindings.get(attrib.bindingIndex);
                if (binding != null) {
                    buffer = binding.buffer;
                    offset += binding.offset;
                    if (binding.stride != 0) {
                        stride = binding.stride;
                    }
                }
            }
            out.add(new ResolvedAttrib(index, buffer, attrib.size, attrib.type, attrib.normalized,
                    attrib.integer, stride, offset, false, attrib.divisor));
        }
        this.cachedAttribsVao = vao;
        this.cachedAttribsVersion = vao.attribsVersion;
        this.cachedAttribs = out;
        this.cachedLayout = null;
        this.cachedLayoutProgram = null;
        return out;
    }

    /** {@link #layoutOf} through the resolved-attribute cache: the layout is a pure function of the resolved list and the program's declared types. */
    private DirectGlVulkanSink.AttribDesc[] layoutFor(java.util.List<ResolvedAttrib> attribs,
            java.util.Map<Integer, String> declaredTypes, DirectGlRecords.Program program) {
        if (attribs == this.cachedAttribs && program == this.cachedLayoutProgram
                && this.cachedLayout != null) {
            return this.cachedLayout;
        }
        DirectGlVulkanSink.AttribDesc[] layout = layoutOf(attribs, declaredTypes);
        if (attribs == this.cachedAttribs) {
            this.cachedLayout = layout;
            this.cachedLayoutProgram = program;
        }
        return layout;
    }

    public void drawArrays(int mode, int first, int count) {
        assembleDraw(mode, first, count, false, 0, 0L, null, 1, 0, 0);
    }

    public void drawArraysInstanced(int mode, int first, int count, int primcount) {
        assembleDraw(mode, first, count, false, 0, 0L, null, primcount, 0, 0);
    }

    public void drawElements(int mode, int count, int type, long indices) {
        assembleDraw(mode, 0, count, true, type, indices, null, 1, 0, 0);
    }

    public void drawElements(int mode, int count, int type, ByteBuffer indices) {
        assembleDraw(mode, 0, count, true, type, 0L, indices, 1, 0, 0);
    }

    public void drawElements(int mode, ByteBuffer indices) {
        int type = GL_UNSIGNED_INT;
        int count = indices == null ? 0 : indices.remaining() / 4;
        assembleDraw(mode, 0, count, true, type, 0L, indices, 1, 0, 0);
    }

    public void drawElements(int mode, ShortBuffer indices) {
        ByteBuffer bytes = bufferOf(indices);
        int count = indices == null ? 0 : indices.remaining();
        assembleDraw(mode, 0, count, true, GL_UNSIGNED_SHORT, 0L, bytes, 1, 0, 0);
    }

    public void drawElements(int mode, IntBuffer indices) {
        ByteBuffer bytes = bufferOf(indices);
        int count = indices == null ? 0 : indices.remaining();
        assembleDraw(mode, 0, count, true, GL_UNSIGNED_INT, 0L, bytes, 1, 0, 0);
    }

    public void drawElementsInstanced(int mode, int count, int type, long indices, int primcount) {
        assembleDraw(mode, 0, count, true, type, indices, null, primcount, 0, 0);
    }

    public void drawElementsBaseVertex(int mode, int count, int type, long indices, int baseVertex) {
        assembleDraw(mode, 0, count, true, type, indices, null, 1, baseVertex, 0);
    }

    public void drawRangeElements(int mode, int start, int end, int count, int type, long indices) {
        assembleDraw(mode, 0, count, true, type, indices, null, 1, 0, 0);
    }

    public void drawRangeElementsBaseVertex(int mode, int start, int end, int count, int type,
                                            long indices, int baseVertex) {
        assembleDraw(mode, 0, count, true, type, indices, null, 1, baseVertex, 0);
    }

    public void multiDrawArrays(int mode, IntBuffer firsts, IntBuffer counts) {
        if (firsts == null || counts == null) {
            return;
        }
        IntBuffer f = firsts.duplicate();
        IntBuffer c = counts.duplicate();
        while (f.hasRemaining() && c.hasRemaining()) {
            drawArrays(mode, f.get(), c.get());
        }
    }

    public void multiDrawArrays(int mode, int[] firsts, int[] counts) {
        int n = Math.min(firsts.length, counts.length);
        for (int i = 0; i < n; i++) {
            drawArrays(mode, firsts[i], counts[i]);
        }
    }

    public void multiDrawElementsBaseVertex(int mode, long pCount, int type, long pIndices,
                                            int drawcount, long pBaseVertex) {
        // The arrays live at native addresses (LWJGL callers); read them through FFM.
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment counts = MemorySegment.ofAddress(pCount)
                    .reinterpret((long) drawcount * 4, arena, null);
            MemorySegment indices = MemorySegment.ofAddress(pIndices)
                    .reinterpret((long) drawcount * 8, arena, null);
            MemorySegment bases = MemorySegment.ofAddress(pBaseVertex)
                    .reinterpret((long) drawcount * 4, arena, null);
            for (int i = 0; i < drawcount; i++) {
                int count = counts.get(java.lang.foreign.ValueLayout.JAVA_INT, (long) i * 4);
                long indexPtr = indices.get(java.lang.foreign.ValueLayout.JAVA_LONG, (long) i * 8);
                int base = bases.get(java.lang.foreign.ValueLayout.JAVA_INT, (long) i * 4);
                assembleDraw(mode, 0, count, true, type, indexPtr, null, 1, base, 0);
            }
        } catch (RuntimeException failure) {
            noteDrop(DirectGlDropCensus.Reason.MULTIDRAW_UNREADABLE);
        }
    }

    public void multiDrawArraysIndirect(int mode, long indirect, int drawcount, int stride) {
        Integer bufferId = this.shell.resourceStore.boundBuffers.get(0x8F3F); // GL_DRAW_INDIRECT_BUFFER
        // recordWithShadow, not a raw map read: a command buffer whose bytes live
        // only in the capture mirror (the guest wrote them on the raw route, so
        // this store holds no record for the name) has no shadow yet, and the raw
        // read dropped every command at this gate (R-287: fp2's CPU-culling
        // configuration, whose indirect array is mirror-only by construction).
        DirectGlRecords.Buffer buffer = bufferId == null || bufferId == 0 ? null
                : this.shell.resourceStore.recordWithShadow(bufferId);
        if (IndirectGateDump.enabled()) {
            IndirectGateDump.noteGate(this.shell.resourceStore, "arrays", bufferId, buffer,
                    this.shell.programStore.currentProgram, this.boundVertexArray);
        }
        if (buffer == null || buffer.shadow == null) {
            noteDrop(DirectGlDropCensus.Reason.INDIRECT_BUFFER_UNREADY);
            return;
        }
        this.shell.resourceStore.syncComputeShadow(buffer);
        int step = stride == 0 ? 16 : stride;
        this.pendingIndirectBase = indirect;
        for (int i = 0; i < drawcount; i++) {
            long at = indirect + (long) i * step;
            if (at + 16 > buffer.shadow.capacity()) {
                break;
            }
            int count = buffer.shadow.getInt((int) at);
            if (count == 0) {
                // A zero-count indirect command is a defined no-op, not a failed draw:
                // sparse command arrays are the indirect idiom (the guest sizes the
                // drawcount to the array's capacity and leaves unoccupied slots at
                // zero - fp2's multipass slot array is the proven shape, rerun #11:
                // 280,700 of 281,750 drops were these slots). Skipping silently keeps
                // the drop census and the profile Breach count for commands that were
                // actually attempted. A negative read is an unsigned count above
                // 2^31 - corrupt data, not a no-op - and still drops in assembleDraw.
                continue;
            }
            int instances = buffer.shadow.getInt((int) at + 4);
            if (instances == 0) {
                // Symmetric with count == 0 (F3, DIAG-FP2-3B-2026-12-02 §6.2): a
                // zero-instance indirect command is a defined no-op in GL and in
                // Vulkan - the guest's reservation slots, including the ones its
                // GPU culling pass zeroed, carry exactly this shape. Assembling it
                // could only submit a draw that renders nothing (in extent) or
                // charge an extent skip for a command that was never a draw (past
                // the frontier), so it is skipped here, silently, before either.
                // The rendered result is unchanged: a 0-instance draw draws
                // nothing on every path. A negative read is corrupt data, not a
                // no-op, and keeps the assembleDraw path like a negative count.
                continue;
            }
            int first = buffer.shadow.getInt((int) at + 8);
            int firstInstance = buffer.shadow.getInt((int) at + 12);
            assembleDraw(mode, first, count, false, 0, 0L, null, instances, 0, firstInstance, true);
        }
        this.pendingIndirectBase = -1L;
    }

    public void multiDrawElementsIndirect(int mode, int type, long indirect, int drawcount, int stride) {
        Integer bufferId = this.shell.resourceStore.boundBuffers.get(0x8F3F);
        // recordWithShadow, not a raw map read (see multiDrawArraysIndirect):
        // a mirror-only command buffer has no record or shadow here yet, and
        // the raw read dropped the whole array at this gate (R-287).
        DirectGlRecords.Buffer buffer = bufferId == null || bufferId == 0 ? null
                : this.shell.resourceStore.recordWithShadow(bufferId);
        if (IndirectGateDump.enabled()) {
            IndirectGateDump.noteGate(this.shell.resourceStore, "elements", bufferId, buffer,
                    this.shell.programStore.currentProgram, this.boundVertexArray);
        }
        if (buffer == null || buffer.shadow == null) {
            noteDrop(DirectGlDropCensus.Reason.INDIRECT_BUFFER_UNREADY);
            return;
        }
        this.shell.resourceStore.syncComputeShadow(buffer);
        int step = stride == 0 ? 20 : stride;
        this.pendingIndirectBase = indirect;
        int traceCountPos = 0;
        int traceInstPos = 0;
        for (int i = 0; i < drawcount; i++) {
            long at = indirect + (long) i * step;
            if (at + 20 > buffer.shadow.capacity()) {
                break;
            }
            int count = buffer.shadow.getInt((int) at);
            if (R287CmdTrace.enabled()) {
                if (count > 0) traceCountPos++;
                if (buffer.shadow.getInt((int) at + 4) > 0) traceInstPos++;
            }
            if (count == 0) {
                // Zero-count command: a defined no-op in a sparse indirect array,
                // skipped without a drop or a Breach (see multiDrawArraysIndirect).
                continue;
            }
            int instances = buffer.shadow.getInt((int) at + 4);
            if (instances == 0) {
                // Zero-instance command: the same defined no-op, skipped
                // symmetrically (see multiDrawArraysIndirect).
                continue;
            }
            int firstIndex = buffer.shadow.getInt((int) at + 8);
            int baseVertex = buffer.shadow.getInt((int) at + 12);
            int firstInstance = buffer.shadow.getInt((int) at + 16);
            assembleDraw(mode, 0, count, true, type,
                    (long) firstIndex * typeSize(type), null, instances, baseVertex, firstInstance, true);
        }
        if (R287CmdTrace.enabled()) {
            R287CmdTrace.noteDecode(drawcount, traceCountPos, traceInstPos,
                    R287CmdTrace.instanceDistributionHash(buffer.shadow, indirect, drawcount),
                    R287CmdTrace.commandHash(buffer.shadow, indirect));
        }
        this.pendingIndirectBase = -1L;
    }

    public void dispatchCompute(int numGroupsX, int numGroupsY, int numGroupsZ) {
        DirectGlRecords.Program program = this.shell.programStore.programs.get(this.shell.programStore.currentProgram);
        if (R287CmdTrace.enabled()) {
            R287CmdTrace.noteDispatch(this.shell.programStore.currentProgram,
                    program != null && program.linked,
                    program == null ? 0L : program.sinkHandle,
                    program == null || program.compiled == null ? -1 : program.compiled.blocks().size(),
                    program == null ? "early:program-null" : !program.linked ? "early:not-linked"
                            : this.shell.sink() == null ? "early:no-sink" : "entry");
        }
        if (program == null || !program.linked || this.shell.sink() == null) {
            return;
        }
        if (program.sinkHandle == 0L && !this.shell.programStore.ensureProgramInSink(program)) {
            if (R287CmdTrace.enabled()) {
                R287CmdTrace.noteDispatch(this.shell.programStore.currentProgram, true, 0L,
                        program.compiled == null ? -1 : program.compiled.blocks().size(),
                        "early:ensure-sink-failed");
            }
            return;
        }
        this.shell.programStore.flushUniforms(program);
        // The same two pushes a draw makes in submit(): the sampler textures and the
        // block buffers are resolved against the bindings as they stand for this
        // dispatch, so a rebind since the last dispatch is what the sink sees.
        if (program.samplerUnits.length > 0) {
            long[] samplerTextures = new long[program.samplerUnits.length];
            for (int i = 0; i < samplerTextures.length; i++) {
                int target = i < program.samplerTargets.length ? program.samplerTargets[i] : 0;
                if (target == 0) continue;
                Integer name = this.shell.resourceStore.boundTextures.get(DirectGlStateTracker.textureKey(program.samplerUnits[i], target));
                if (name != null) {
                    long texture = this.shell.framebufferController.sinkTextureId(name);
                    samplerTextures[i] = texture == 0 ? name : texture;
                }
            }
            this.shell.sink().shaderOps().setProgramSamplerTextures(program.sinkHandle, samplerTextures);
        }
        if (program.compiled != null && !program.compiled.blocks().isEmpty()) {
            this.shell.sink().shaderOps().setProgramBlockBuffers(program.sinkHandle,
                    DirectGlBlockBuffers.resolve(program, this.shell.resourceStore));
        }
        this.shell.sink().dispatchCompute(new ComputeProgramHandle(program.sinkHandle),
                numGroupsX, numGroupsY, numGroupsZ);
        if (program.compiled != null && !program.compiled.blocks().isEmpty()) {
            // Mark every bound storage buffer as potentially modified on the GPU so
            // subsequent CPU readers (indirect command decode, glGetBufferSubData,
            // glMapBuffer, glCopyBufferSubData) sync the GPU writes back into shadow
            // before reading (R-287: fp2's GPU frustum/vanilla culling writes
            // DrawElementsIndirectCommand.instanceCount in a compute shader).
            for (var block : program.compiled.blocks()) {
                if (!"buffer".equals(block.storage())) {
                    continue;
                }
                int point = DirectGlBlockBuffers.guestBindingPoint(block, null);
                int guestBuffer = this.shell.resourceStore.getIndexedBufferBinding(0x90D2, point);
                if (guestBuffer != 0) {
                    DirectGlRecords.Buffer rec = this.shell.resourceStore.buffers.get(guestBuffer);
                    if (rec != null && rec.sinkCreated) {
                        rec.computeWritten = true;
                    }
                    if (R287CmdTrace.enabled()) {
                        R287CmdTrace.noteMark(this.shell.programStore.currentProgram, point, guestBuffer,
                                rec != null && rec.sinkCreated, rec != null && rec.sinkCreated);
                    }
                } else if (R287CmdTrace.enabled()) {
                    R287CmdTrace.noteMark(this.shell.programStore.currentProgram, point, 0, false, false);
                }
            }
        }
    }

    public void dispatchComputeIndirect(long offset) {
        Integer bufferId = this.shell.resourceStore.boundBuffers.get(0x8F3F);
        // recordWithShadow, not a raw map read (see multiDrawArraysIndirect):
        // the same mirror-only command buffer shape, silently returning here.
        DirectGlRecords.Buffer buffer = bufferId == null || bufferId == 0 ? null
                : this.shell.resourceStore.recordWithShadow(bufferId);
        if (buffer == null || buffer.shadow == null) {
            return;
        }
        this.shell.resourceStore.syncComputeShadow(buffer);
        if (offset + 12 > buffer.shadow.capacity()) {
            return;
        }
        dispatchCompute(buffer.shadow.getInt((int) offset), buffer.shadow.getInt((int) offset + 4),
                buffer.shadow.getInt((int) offset + 8));
    }

    /**
     * The one draw path every draw variant funnels into: resolve the program, the canonical
     * vertex span (direct or re-packed), the index span, the render target, and submit.
     * Direct entry points arrive here; only the two indirect decoders pass
     * {@code indirectOriginated} through the overload below.
     */
    private void assembleDraw(int mode, int first, int count, boolean indexed, int indexType,
                              long indexOffset, ByteBuffer clientIndices, int instanceCount,
                              int baseVertex, int firstInstance) {
        assembleDraw(mode, first, count, indexed, indexType, indexOffset, clientIndices,
                instanceCount, baseVertex, firstInstance, false);
    }

    /**
     * {@code indirectOriginated} marks a draw decoded from an indirect command buffer
     * (the two {@code multiDraw*Indirect} decoders). It changes exactly one verdict:
     * a repack bounds-check refusal on extent is an indirect extent skip, not a
     * {@code repack_failed} Breach - the command names a not-yet-baked arena slot
     * that real GL's GPU culling gates off (see {@link #noteIndirectExtentSkip(int, java.util.List)}).
     * Every other refusal keeps its reason regardless of origin.
     */
    private void assembleDraw(int mode, int first, int count, boolean indexed, int indexType,
                              long indexOffset, ByteBuffer clientIndices, int instanceCount,
                              int baseVertex, int firstInstance, boolean indirectOriginated) {
        this.pendingDrawUvLine = null;
        DirectGlRecords.Program program = this.shell.programStore.programs.get(this.shell.programStore.currentProgram);
        // The head gate, one check per drop reason: this is the seat a draw reaches when
        // program resolution upstream named a program that cannot draw (a foreign or zero
        // current program after a game-side glUseProgram, an FFP program the sink never
        // compiled), and until the census these drops were a bare total no readout showed.
        if (program == null) {
            noteDrop(DirectGlDropCensus.Reason.NO_PROGRAM);
            return;
        }
        if (!program.linked) {
            noteDrop(DirectGlDropCensus.Reason.PROGRAM_NOT_LINKED);
            return;
        }
        if (program.failed) {
            noteDrop(DirectGlDropCensus.Reason.PROGRAM_FAILED);
            return;
        }
        if (program.sinkHandle == 0L && !this.shell.programStore.ensureProgramInSink(program)) {
            // The handle is absent after a sink swap forgot it (BH4-5); the gate
            // owes the re-creation from the retained bundle, and only a program
            // that cannot be re-created (no sink, no bundle) drops here.
            noteDrop(DirectGlDropCensus.Reason.PROGRAM_NO_SINK_HANDLE);
            return;
        }
        if (this.shell.sink() == null) {
            noteDrop(DirectGlDropCensus.Reason.NO_SINK);
            return;
        }
        if (count <= 0) {
            noteDrop(DirectGlDropCensus.Reason.NONPOSITIVE_COUNT);
            return;
        }
        if (topologyOf(mode).isAdjacency()
                && !PackCompilerCapabilities.deviceOrDefault().supportsGeometryShader()) {
            // A WITH_ADJACENCY pipeline is only valid when the device enabled the
            // geometryShader feature (the same published fact the shader compiler's
            // geometry gate reads). Serving the draw anyway would hand the sink a
            // topology the device never agreed to - a validation error, not a draw -
            // so the draw is refused here, counted under a reason that names the
            // missing feature. A device that published no capabilities yet cannot
            // have a sink either (the NO_SINK check above), and the publication's
            // pre-device default is the spec floor this gate also reads for compiles.
            noteDrop(DirectGlDropCensus.Reason.ADJACENCY_REQUIRES_GEOMETRY_SHADER);
            return;
        }
        if (instanceCount > 1 && hasDivisorAttrib()) {
            // The sink's vertex input is per-vertex only, so a divisor attribute's
            // per-instance stepping cannot be expressed once more than one instance
            // is in flight: the repack can materialize the single element one
            // instance selects (the instanceCount == 1 broadcast below), but a
            // second instance would read the first instance's value - silent
            // corruption, not a degraded draw. The arrays side refuses instanced
            // draws wholesale for the same root cause (DirectGlExecutor); here the
            // servable subset (no divisor attributes, or one instance) still draws,
            // and only the corrupting shape is refused - counted under the same reason.
            noteDrop(DirectGlDropCensus.Reason.INSTANCED_DRAW_REFUSED);
            return;
        }
        java.util.List<ResolvedAttrib> attribs = withGenericColumns(resolvedAttribs(), program);
        if (attribs.isEmpty()) {
            noteDrop(DirectGlDropCensus.Reason.NO_ATTRIBS);
            return;
        }
        boolean anyGeneric = false;
        boolean anyDivisor = false;
        for (ResolvedAttrib attrib : attribs) {
            anyGeneric |= attrib.generic();
            anyDivisor |= attrib.divisor() > 0;
        }
        if (GlProbeDiscriminatorLog.firstPlayback(this.boundVertexArray)) {
            // The glprobe seat-A discriminator's playback observation, read before the
            // readiness gate below syncs anything: this array's attribute -> buffer
            // map with each buffer's record / shadow state as the gate is about to
            // find it. Paired with the compile line, it splits "the compile-time data
            // never reached the store" from "the playback array names another id".
            StringBuilder playback = new StringBuilder("vao=").append(this.boundVertexArray);
            for (ResolvedAttrib attrib : attribs) {
                DirectGlRecords.Buffer rec = this.shell.resourceStore.buffers.get(attrib.buffer());
                playback.append(" attrib=").append(attrib.index())
                        .append(" buf=").append(attrib.buffer())
                        .append(" record=").append(rec != null ? "present" : "absent")
                        .append(" shadowCap=")
                        .append(rec == null || rec.shadow == null ? -1 : rec.shadow.capacity());
            }
            GlProbeDiscriminatorLog.playbackLine(playback.toString());
        }
        for (ResolvedAttrib attrib : attribs) {
            // Readiness is shadow readiness. Every arrangement below reads the
            // attribute bytes from the store's shadows - the repack copies them
            // CPU-side into the stream ring, and the canonical span describes
            // them in place - so the gate owes the shadow, not the sink copy.
            // Only the canonical arrangement binds a source buffer's sink copy,
            // so only it owes the sink sync (glprobe (b) seat A: a buffer whose
            // data arrived while no sink was connected is synced at this point of
            // need). The gate used to sync every attribute buffer into the sink,
            // which created a full sink copy nothing ever bound on every
            // non-canonical draw - fp2's 41 MB bake storage took exactly that
            // ride on each repack draw (shadow-diff-sync amendment, 2026-12-01).
            // A failure is noted with the failing attribute as its census context.
            if (attrib.generic()) {
                continue; // a synthesized constant column has no buffer to ready
            }
            DirectGlRecords.Buffer rec = attrib.buffer() == 0 ? null
                    : this.shell.resourceStore.recordWithShadow(attrib.buffer());
            if (rec == null || rec.shadow == null) {
                noteDrop(DirectGlDropCensus.Reason.ATTRIB_BUFFER_UNREADY, attrib.index(), attrib.buffer());
                return;
            }
        }
        int canonicalStride = 0;
        for (ResolvedAttrib attrib : attribs) {
            canonicalStride += attrib.byteSize();
        }
        // A generic column exists only in the repack arrangement (it is synthesized
        // per draw from the current generic values), and a divisor column likewise
        // (it is broadcast per draw from the one element the instance selects), so
        // either one's presence settles the arrangement question before the
        // canonical test runs.
        boolean canonical = !anyGeneric && !anyDivisor && isCanonical(attribs, canonicalStride);
        if (canonical && !this.shell.resourceStore.ensureBufferInSink(attribs.get(0).buffer())) {
            noteDrop(DirectGlDropCensus.Reason.ATTRIB_BUFFER_UNREADY,
                    attribs.get(0).index(), attribs.get(0).buffer());
            return;
        }
        this.shell.programStore.flushUniforms(program);
        this.shell.stateTracker.pushExtendedState();
        // The layout both arrangements below produce, handed to the sink with the span so
        // the pipeline's vertex input describes the data, not the shader's declarations.
        java.util.Map<Integer, String> declaredTypes = declaredTypesOf(program);
        DirectGlVulkanSink.AttribDesc[] layout = layoutFor(attribs, declaredTypes, program);

        // The vertex range the draw touches.
        int rangeStart;
        int rangeCount;
        int[] indexValues = null;
        int indexCount = 0;
        if (indexed) {
            indexCount = readIndices(indexType, indexOffset, clientIndices, count);
            if (indexCount < 0) {
                noteDrop(DirectGlDropCensus.Reason.INDICES_UNREADABLE);
                return;
            }
            indexValues = this.indexScratch;
            int min = this.indexScratchMin, max = this.indexScratchMax;
            rangeStart = min == Integer.MAX_VALUE ? 0 : min;
            rangeCount = max == Integer.MIN_VALUE ? 0 : max - min + 1;
        } else {
            rangeStart = first;
            rangeCount = count;
        }
        if (rangeCount <= 0) {
            noteDrop(DirectGlDropCensus.Reason.EMPTY_RANGE);
            return;
        }

        VertexBindingSpan span;
        int drawFirstVertex;
        int drawVertexOffset;
        if (canonical) {
            ResolvedAttrib firstAttrib = attribs.get(0);
            DirectGlRecords.Buffer buffer = this.shell.resourceStore.buffers.get(firstAttrib.buffer());
            long base = firstAttrib.offset();
            int capacity = (int) ((buffer.shadow.capacity() - base) / canonicalStride);
            span = new VertexBindingSpan(buffer.sinkId, base, canonicalStride, Math.max(0, capacity),
                    layout);
            drawFirstVertex = indexed ? 0 : first;
            drawVertexOffset = baseVertex;
        } else {
            // The repack copies - and bounds-checks - the source range the draw
            // actually reads: for an indexed draw that is the index span shifted by
            // baseVertex, [baseVertex + rangeStart, baseVertex + rangeStart +
            // rangeCount). The streamed indices are rebased by rangeStart, so the
            // span position of source vertex (baseVertex + index) is (index -
            // rangeStart) and the draw's vertex offset is 0. The old form copied
            // [rangeStart, rangeStart + rangeCount) and compensated with a vertex
            // offset of (baseVertex - rangeStart): the rebase was subtracted twice,
            // the bounds check validated a range the draw never read, and for any
            // baseVertex != 0 draw (every live fp2 indirect command carries its
            // slot's vertex base) the GPU addressed span positions the copy had
            // never written. Unindexed draws have baseVertex 0 and are unchanged.
            span = repack(attribs, rangeStart + baseVertex, rangeCount, declaredTypes, firstInstance);
            if (span == null) {
                if (indirectOriginated) {
                    // The bounds check itself is unchanged - the range is still
                    // refused, never read. Only the classification differs: an
                    // indirect command past the shadow's extent is a pending
                    // arena slot, not a guest defect (derivation §5.1).
                    noteIndirectExtentSkip(instanceCount, attribs);
                } else {
                    noteDrop(DirectGlDropCensus.Reason.REPACK_FAILED,
                            this.lastRepackAttribIndex, this.lastRepackAttribBuffer,
                            this.lastRepackOffset, this.lastRepackStride,
                            this.lastRepackShadowCapacity, this.lastRepackRangeStart,
                            this.lastRepackRangeCount);
                }
                return;
            }
            drawFirstVertex = 0;
            drawVertexOffset = 0;
        }
        if (GlProbeDrawUvLog.enabled()) {
            this.pendingDrawUvLine = describeDrawUv(attribs, rangeStart, rangeCount);
        }
        if (LightLevelDump.enabled() || CaptureSpanDump.enabled() || R287CmdTrace.enabled()) {
            noteLightLevel(program, attribs, indexed, baseVertex, rangeStart, rangeCount, firstInstance,
                    indexValues, indexCount);
        }

        IndexSpan indexSpan = null;
        DrawCommand command;
        if (indexed) {
            if (mode == GL_LINE_LOOP) {
                // GL_LINE_LOOP closes the strip with a segment from the last vertex
                // back to the first; Vulkan has no loop topology, so the loop rides
                // the streaming index buffer as a strip with the first index repeated
                // at the end. The bare LINE_STRIP mapping used to drop the closing
                // segment silently (state census A-7).
                int[] closed = new int[count + 1];
                System.arraycopy(indexValues, 0, closed, 0, count);
                closed[count] = indexValues[0];
                indexSpan = streamIndices(closed, canonical ? 0 : rangeStart, GL_UNSIGNED_INT);
                if (indexSpan == null) {
                    noteDrop(DirectGlDropCensus.Reason.INDEX_SPAN_FAILED);
                    return;
                }
                command = DrawCommand.drawIndexedInstanced(count + 1, 0, drawVertexOffset,
                        instanceCount, firstInstance);
                submit(program, PrimitiveTopology.LINE_STRIP, span, indexSpan, command);
                return;
            }
            if (mode == GL_QUADS) {
                indexSpan = quadIndices(indexValues, indexCount, canonical ? 0 : rangeStart);
                if (indexSpan == null) {
                    noteDrop(DirectGlDropCensus.Reason.QUAD_INDICES_FAILED);
                    return;
                }
                command = DrawCommand.drawIndexedInstanced(indexSpan.indexCount(), 0, 0,
                        instanceCount, firstInstance);
                submit(program, PrimitiveTopology.TRIANGLES, span, indexSpan, command);
                return;
            }
            long restart = restartableMode(mode) ? activeRestartValue(indexType) : Long.MIN_VALUE;
            if (restart != Long.MIN_VALUE && containsRestart(indexValues, indexCount, restart)) {
                // Primitive restart (BH11-7): the draw submits once per segment
                // between restart indices, each segment streamed on its own -
                // GL's semantics for any restart value, where the sink's
                // pipelines have no restart of their own to offer.
                submitRestartSegments(program, topologyOf(mode), span, indexValues, indexCount,
                        canonical ? 0 : rangeStart, indexType, mode, restart, drawVertexOffset,
                        instanceCount, firstInstance);
                return;
            }
            if (!canonical || clientIndices != null || indexType == GL_UNSIGNED_BYTE) {
                // On the repack path the indices are rebased (range start folded in); on the
                // canonical path client indices upload as they are. Either way they ride the
                // streaming index buffer. A UBYTE element buffer takes this path too: the
                // span has no 8-bit index type, so riding the element buffer as-is would
                // make the sink read the byte indices back as uint16 pairs - the widened
                // stream keeps the values exact (a byte index always fits uint16).
                indexSpan = streamIndices(indexValues, indexCount, canonical ? 0 : rangeStart, indexType);
            } else {
                // No record pre-check here: ensureBufferInSink itself materialises the
                // record for a mirror-only buffer (glprobe seat A), so a null record is
                // not yet a verdict - the ensure call is the verdict.
                if (!this.shell.resourceStore.ensureBufferInSink(currentVertexArray().elementBuffer)) {
                    noteDrop(DirectGlDropCensus.Reason.ELEMENT_BUFFER_UNREADY);
                    return;
                }
                DirectGlRecords.Buffer element = this.shell.resourceStore.buffers.get(currentVertexArray().elementBuffer);
                indexSpan = new IndexSpan(element.sinkId, indexOffset, count,
                        indexType == GL_UNSIGNED_INT ? IndexSpan.IndexType.UINT32
                                : IndexSpan.IndexType.UINT16);
            }
            if (indexSpan == null) {
                noteDrop(DirectGlDropCensus.Reason.INDEX_SPAN_FAILED);
                return;
            }
            command = DrawCommand.drawIndexedInstanced(count, 0, drawVertexOffset,
                    instanceCount, firstInstance);
        } else if (mode == GL_QUADS) {
            int[] sequential = new int[count];
            for (int i = 0; i < count; i++) {
                sequential[i] = rangeStart + i;
            }
            indexSpan = quadIndices(sequential, sequential.length, canonical ? 0 : rangeStart);
            if (indexSpan == null) {
                noteDrop(DirectGlDropCensus.Reason.QUAD_INDICES_FAILED);
                return;
            }
            command = DrawCommand.drawIndexedInstanced(indexSpan.indexCount(), 0, 0,
                    instanceCount, firstInstance);
            submit(program, PrimitiveTopology.TRIANGLES, span, indexSpan, command);
            return;
        } else if (mode == GL_LINE_LOOP) {
            // The non-indexed twin of the closing above: sequential indices with the
            // first vertex repeated at the end, streamed as a strip.
            int[] closed = new int[count + 1];
            for (int i = 0; i < count; i++) {
                closed[i] = rangeStart + i;
            }
            closed[count] = rangeStart;
            indexSpan = streamIndices(closed, canonical ? 0 : rangeStart, GL_UNSIGNED_INT);
            if (indexSpan == null) {
                noteDrop(DirectGlDropCensus.Reason.INDEX_SPAN_FAILED);
                return;
            }
            command = DrawCommand.drawIndexedInstanced(count + 1, 0, drawVertexOffset,
                    instanceCount, firstInstance);
            submit(program, PrimitiveTopology.LINE_STRIP, span, indexSpan, command);
            return;
        } else {
            long restart = restartableMode(mode) ? activeRestartValue(GL_UNSIGNED_INT)
                    : Long.MIN_VALUE;
            if (restart != Long.MIN_VALUE && restart >= first && restart < (long) first + count) {
                // Primitive restart against the implicit indices (BH11-7): the
                // restart value names one vertex position of the range, and the
                // draw submits as the two ranges on either side of it.
                submitUnindexedRestartSegments(program, topologyOf(mode), span, first, count,
                        drawFirstVertex, restart, mode, instanceCount, firstInstance);
                return;
            }
            command = DrawCommand.drawInstanced(count, drawFirstVertex, instanceCount, firstInstance);
        }
        submit(program, topologyOf(mode), span, indexSpan, command);
    }

    private void submit(DirectGlRecords.Program program, PrimitiveTopology topology,
                        VertexBindingSpan span, IndexSpan indexSpan, DrawCommand command) {
        int fboId = this.shell.framebufferController.boundFramebufferId(GL_DRAW_FRAMEBUFFER);
        int renderTargetId = 0;
        if (fboId != 0) {
            DirectGlRecords.Framebuffer fbo = this.shell.framebufferController.framebuffers.get(fboId);
            if (fbo != null) {
                for (int i = 0; i < program.samplerUnits.length; i++) {
                    int unit = program.samplerUnits[i];
                    int target = i < program.samplerTargets.length && program.samplerTargets[i] != 0
                            ? program.samplerTargets[i] : GL_TEXTURE_2D;
                    Integer texture = this.shell.resourceStore.boundTextures.get(DirectGlStateTracker.textureKey(unit, target));
                    if (texture != null && texture != 0 && fbo.textureAttachments.containsValue(texture)) {
                        noteDrop(DirectGlDropCensus.Reason.FRAMEBUFFER_FEEDBACK);
                        DirectGlRefusalCensus.note(FEEDBACK, "draw samples its framebuffer attachment");
                        return;
                    }
                }
            }
            if (this.shell.framebufferController.boundDrawIsGameMainTarget(fboId)) {
                // The bound framebuffer is the game's main render target: submit against the
                // sink's main target (id 0) instead of realizing it as a side target. Game-created
                // framebuffers have no record at this seat (their names come from the capture
                // window and their attachments are never forwarded here), so realization refused
                // every world-phase draw under the main binding; and realizing the main target as
                // a side target would land the draw in a copy of the game's colour texture, not in
                // the presented frame. The classification is the backend's own, reused as-is.
                DirectGlRefusalCensus.noteMainTargetRemap();
            } else {
                long sinkFbo = this.shell.framebufferController.ensureSinkFramebuffer(fboId);
                if (sinkFbo == 0L) {
                    noteDrop(DirectGlDropCensus.Reason.FRAMEBUFFER_UNREALIZED);
                    DirectGlRefusalCensus.note(TARGET_INCOMPATIBLE, "draw framebuffer could not be realized");
                    return;
                }
                renderTargetId = (int) sinkFbo;
            }
        }
        if (program.samplerUnits.length > 0) {
            long[] samplerTextures = new long[program.samplerUnits.length];
            for (int i = 0; i < samplerTextures.length; i++) {
                int target = i < program.samplerTargets.length ? program.samplerTargets[i] : 0;
                if (target == 0) continue;
                Integer name = this.shell.resourceStore.boundTextures.get(DirectGlStateTracker.textureKey(program.samplerUnits[i], target));
                if (name != null) {
                    long texture = this.shell.framebufferController.sinkTextureId(name);
                    samplerTextures[i] = texture == 0 ? name : texture;
                }
            }
            this.shell.sink().shaderOps().setProgramSamplerTextures(program.sinkHandle, samplerTextures);
        }
        if (program.compiled != null && !program.compiled.blocks().isEmpty()) {
            // The block seat beside the sampler push: the guest buffers feeding the
            // program's named blocks are resolved against the bindings as they stand
            // for this draw, so a rebind since the last draw is what the sink sees.
            this.shell.sink().shaderOps().setProgramBlockBuffers(program.sinkHandle,
                    DirectGlBlockBuffers.resolve(program, this.shell.resourceStore));
        }
        DirectGlDrawState state = new DirectGlDrawState(this.shell.stateTracker.stateKey(), program.sinkHandle, topology,
                renderTargetId);
        this.shell.sink().submitDraw(state, span, indexSpan, command);
        if (this.pendingDrawUvLine != null) {
            GlProbeDrawUvLog.drawLine(this.pendingDrawUvLine);
            this.pendingDrawUvLine = null;
        }
    }

    /**
     * The LightLevelDump census for one draw: the FP2 terrain family's
     * {@code in_light} values split by the tile's LOD level and the indirect
     * pass, the split that separates H-SB (dark vertices on tiles the guest
     * never selected) from H-L (dark on selected surface tiles). The family
     * is identified by the program's declared attribute names - a program
     * declaring both {@code in_light} and {@code in_tile_position} - the same
     * name-based identification the light census used, and the light column
     * is read in the census's own form: the vertex span the assembler
     * resolved, from the same base, linearly. The level is the third int
     * component of the tile attribute's first-instance element (the
     * component the vertex shader surfaces as {@code tile_position.w}); the
     * pass is the decoding call's indirect offset over the 20-byte command
     * stride, or -1 for a non-indirect draw. A column the census cannot read
     * in the family's form (a generic constant, no shadow, a non-ubyte
     * column, an out-of-range span) is noted in the unreadable form instead
     * of being skipped silently.
     *
     * <p>The first run of this census (DIAG-R287-DROPCENSUS run 2) printed
     * nothing at all for a scene whose family draws demonstrably reached
     * this seat (the glprobe UV readout on the same seat printed the
     * family's location-2 column: buffer 120, offset 4, stride 12), so the
     * name check failed silently somewhere the log could not see. The seat
     * now states each program's shape once through
     * {@link LightLevelDump#noteShape} - compiled list present or not, the
     * declared names it carried, the resolved columns, and the
     * identification used - and when the names are absent it falls back to
     * the family's established encoding on the resolved columns themselves
     * (an integer divisor-fed column at location 0, a normalized ubyte pair
     * at location 2), so the census cannot again come back empty without
     * the log saying why.
     */
    private void noteLightLevel(DirectGlRecords.Program program,
                                java.util.List<ResolvedAttrib> attribs,
                                boolean indexed, int baseVertex,
                                int rangeStart, int rangeCount, int firstInstance,
                                int[] indexValues, int indexCount) {
        int prog = this.shell.programStore.currentProgram;
        if (program.compiled == null) {
            LightLevelDump.noteShape(prog, "compiled=0");
            return;
        }
        Integer lightLocation = null;
        Integer tileLocation = null;
        for (org.soutalab.facet.vulkan.shader.ModGlslTranslator.Attribute attribute
                : program.compiled.attributes()) {
            if ("in_light".equals(attribute.name())) {
                lightLocation = attribute.location();
            } else if ("in_tile_position".equals(attribute.name())) {
                tileLocation = attribute.location();
            }
        }
        ResolvedAttrib light = null;
        ResolvedAttrib tile = null;
        String via;
        if (lightLocation != null && tileLocation != null) {
            via = "name";
            for (ResolvedAttrib attrib : attribs) {
                if (attrib.index() == lightLocation) {
                    light = attrib;
                } else if (attrib.index() == tileLocation) {
                    tile = attrib;
                }
            }
        } else {
            for (ResolvedAttrib attrib : attribs) {
                if (attrib.index() == 0 && attrib.integer() && attrib.divisor() >= 1) {
                    tile = attrib;
                } else if (attrib.index() == 2 && attrib.type() == GL_UNSIGNED_BYTE
                        && attrib.size() >= 2 && attrib.normalized()) {
                    light = attrib;
                }
            }
            if (tile == null || light == null) {
                if (LightLevelDump.shapeWanted(prog)) {
                    LightLevelDump.noteShape(prog, lightLevelShape(program, attribs, "none"));
                }
                return;
            }
            via = "signature";
        }
        if (LightLevelDump.shapeWanted(prog)) {
            LightLevelDump.noteShape(prog, lightLevelShape(program, attribs, via));
        }
        int pass = this.pendingIndirectBase >= 0 ? (int) (this.pendingIndirectBase / 20) : -1;
        int level = -2;
        int tileX = 0;
        int tileZ = 0;
        int tileW = 0;
        if (tile != null && !tile.generic() && tile.divisor() >= 1
                && tile.type() == 0x1404 && tile.size() >= 3) { // GL_INT
            DirectGlRecords.Buffer tileRecord = this.shell.resourceStore.buffers.get(tile.buffer());
            if (tileRecord != null && tileRecord.shadow != null) {
                long element = (firstInstance & 0xFFFFFFFFL) / tile.divisor();
                long src = tile.offset() + element * tile.effectiveStride();
                ByteBuffer shadow = tileRecord.shadow.duplicate();
                shadow.order(tileRecord.shadow.order());
                if (src >= 0 && src + 12 <= shadow.capacity()) {
                    tileX = shadow.getInt((int) src);
                    tileZ = shadow.getInt((int) src + 4);
                    level = shadow.getInt((int) src + 8);
                    if (src + 16 <= shadow.capacity()) {
                        tileW = shadow.getInt((int) src + 12);
                    }
                }
            }
        }
        if (light == null || light.generic() || light.type() != GL_UNSIGNED_BYTE
                || light.size() < 2 || !light.normalized()) {
            LightLevelDump.noteDraw(prog, pass, level, tileX, tileZ, -1, 0, 0, 0);
            CaptureSpanDump.noteUnreadable(prog, pass);
            return;
        }
        DirectGlRecords.Buffer lightRecord = this.shell.resourceStore.buffers.get(light.buffer());
        if (lightRecord == null || lightRecord.shadow == null) {
            LightLevelDump.noteDraw(prog, pass, level, tileX, tileZ, -1, 0, 0, 0);
            CaptureSpanDump.noteUnreadable(prog, pass);
            return;
        }
        ByteBuffer shadow = lightRecord.shadow.duplicate();
        shadow.order(lightRecord.shadow.order());
        long srcStart = (long) rangeStart + (indexed ? baseVertex : 0L);
        long base = light.offset() + srcStart * light.effectiveStride();
        long[] scan = LightLevelDump.scanLight(shadow, base, light.effectiveStride(), rangeCount);
        if (scan == null) {
            LightLevelDump.noteDraw(prog, pass, level, tileX, tileZ, -1, 0, 0, 0);
            CaptureSpanDump.noteUnreadable(prog, pass);
            return;
        }
        LightLevelDump.noteDraw(prog, pass, level, tileX, tileZ, scan[0], scan[1], scan[2], scan[3]);
        if (indexed && indexValues != null) {
            // D2 (DIAG-R287-G7-DOWNSTREAM section 5): the same draw's census over
            // only the vertices its indices actually reference, paired in the
            // same bucket so span dark rate and referenced dark rate compare.
            long[] ref = LightLevelDump.scanReferenced(shadow, light.offset(),
                    light.effectiveStride(), indexValues, indexCount, baseVertex);
            if (ref != null) {
                LightLevelDump.noteRefDraw(prog, pass, level, ref[0], ref[1]);
            }
        }
        if (R287CmdTrace.enabled()) {
            R287CmdTrace.noteDrawPair(prog, pass, firstInstance, tileX, tileZ, level, tileW,
                    baseVertex, rangeStart, scan[0], scan[1]);
        }
        if (CaptureSpanDump.enabled()) {
            // The same span read against the call-time image the capture
            // entry recorded: the H-D1/H-D2 split of DIAG-R287-B-LEG section
            // 6 (lit at hand-over but dark in the shadow, or dark already).
            long[] cmp = CaptureSpanDump.scanCompare(light.buffer(), shadow, base,
                    light.effectiveStride(), rangeCount);
            CaptureSpanDump.noteDraw(prog, pass, light.buffer(), base, cmp);
        }
    }

    /** The LightLevelDump shape string for one program: what the seat could see of it. */
    private String lightLevelShape(DirectGlRecords.Program program,
                                   java.util.List<ResolvedAttrib> attribs, String via) {
        StringBuilder sb = new StringBuilder();
        sb.append("compiled=1 attrs=[");
        String sep = "";
        for (org.soutalab.facet.vulkan.shader.ModGlslTranslator.Attribute attribute
                : program.compiled.attributes()) {
            sb.append(sep).append(attribute.name()).append('@').append(attribute.location());
            sep = ",";
        }
        sb.append("] resolved=[");
        sep = "";
        for (ResolvedAttrib attrib : attribs) {
            sb.append(sep).append(attrib.index())
                    .append(":t").append(Integer.toHexString(attrib.type()))
                    .append("/s").append(attrib.size())
                    .append(attrib.normalized() ? "/n" : "")
                    .append(attrib.integer() ? "/i" : "")
                    .append("/d").append(attrib.divisor());
            sep = ",";
        }
        sb.append("] via=").append(via);
        return sb.toString();
    }

    /**
     * The GlProbeDrawUvLog field string for the draw being assembled: the unit-0
     * texture bind (the GL name, -1 when unbound) and the location-2 attribute's
     * UV range read from the source shadow the span is built from, so the line
     * states what the draw will actually sample with. A span with no location 2
     * reports {@code uv=absent} - the constant-path form, where the fixed-function
     * shader's {@code u_CurrentTexCoord} is the only UV source.
     */
    private String describeDrawUv(java.util.List<ResolvedAttrib> attribs, int rangeStart, int rangeCount) {
        StringBuilder sb = new StringBuilder();
        sb.append("vao=").append(this.boundVertexArray);
        sb.append(" prog=").append(this.shell.programStore.currentProgram);
        Integer bind0 = this.shell.resourceStore.boundTextures.get(
                DirectGlStateTracker.textureKey(0, GL_TEXTURE_2D));
        sb.append(" bind0=").append(bind0 == null ? -1 : bind0.intValue());
        ResolvedAttrib uv = null;
        for (ResolvedAttrib attrib : attribs) {
            if (attrib.index() == 2) {
                uv = attrib;
                break;
            }
        }
        if (uv == null) {
            sb.append(" uv=absent");
            return sb.toString();
        }
        sb.append(" uvBuf=").append(uv.buffer())
                .append(" uvOff=").append(uv.offset())
                .append(" uvStride=").append(uv.effectiveStride());
        if (uv.type() != GL_FLOAT || uv.size() < 2) {
            sb.append(" uv=nonfloat");
            return sb.toString();
        }
        DirectGlRecords.Buffer record = this.shell.resourceStore.buffers.get(uv.buffer());
        if (record == null || record.shadow == null) {
            sb.append(" uv=noshadow");
            return sb.toString();
        }
        ByteBuffer shadow = record.shadow.duplicate();
        // duplicate() resets the byte order to BIG_ENDIAN on current JDKs (the same
        // quirk readIndices below and DirectGlResourceStore.mapBuffer guard against);
        // the float reads below must run in the shadow's own order or every UV reads
        // byte-swapped - a submitted 1.0 reports as 4.6006E-41, the glprobe checker
        // fingerprint this readout exists to discriminate (2026-11-30 acceptance leg:
        // all 73 checker lines showed u/v ranges collapsed to [0.0, 4.6006E-41]).
        shadow.order(record.shadow.order());
        float uMin = Float.POSITIVE_INFINITY, uMax = Float.NEGATIVE_INFINITY;
        float vMin = Float.POSITIVE_INFINITY, vMax = Float.NEGATIVE_INFINITY;
        for (int v = 0; v < rangeCount; v++) {
            long src = uv.offset() + (long) (rangeStart + v) * uv.effectiveStride();
            if (src < 0 || src + 8 > shadow.capacity()) {
                sb.append(" uv=outofrange");
                return sb.toString();
            }
            float u = shadow.getFloat((int) src);
            float w = shadow.getFloat((int) src + 4);
            uMin = Math.min(uMin, u);
            uMax = Math.max(uMax, u);
            vMin = Math.min(vMin, w);
            vMax = Math.max(vMax, w);
        }
        sb.append(" u=[").append(uMin).append(',').append(uMax).append(']')
                .append(" v=[").append(vMin).append(',').append(vMax).append(']')
                .append(" verts=").append(rangeCount);
        return sb.toString();
    }

    private boolean isCanonical(java.util.List<ResolvedAttrib> attribs, int canonicalStride) {
        int buffer = attribs.get(0).buffer();
        long cumulative = 0L;
        long base = attribs.get(0).offset();
        for (ResolvedAttrib attrib : attribs) {
            if (attrib.buffer() != buffer) {
                return false;
            }
            if (attrib.offset() - base != cumulative) {
                return false;
            }
            if (attribs.size() > 1 && attrib.effectiveStride() != canonicalStride) {
                return false;
            }
            // The arrangement must also be one Vulkan may read: every attribute's
            // address (base + stride * vertex + offset) has to be a multiple of its
            // scalar size, for every vertex. A tight arrangement can pack exactly and
            // still fail this - the fixed-function layout whose bytes sum to 27 has
            // aligned offsets but a stride no float attribute survives - and such a
            // draw takes the repack, whose padded slots are legal by construction.
            int scalar = typeSize(attrib.type());
            if ((base + cumulative) % scalar != 0 || canonicalStride % scalar != 0) {
                return false;
            }
            cumulative += attrib.byteSize();
        }
        return true;
    }

    /**
     * The element a divisor (per-instance) attribute fetches for one instance
     * of a draw, in the GL 4.6 form (the DrawArraysOneInstance /
     * DrawElementsOneInstance definition): {@code floor(instance / divisor) +
     * baseinstance}, where {@code instance} is the instance's ordinal within
     * the draw - the loop variable of the spec's equivalence expansion - not
     * the instance ID. The base instance is added after the division; it is
     * never itself divided. The repack serves only ordinal 0 (the head gate
     * admits a divisor attribute only for a single-instance draw), so its
     * element is always the base instance; the general form is kept here so
     * the formula's shape stays pinned in one place.
     */
    static long divisorElementIndex(long baseInstance, long instanceOrdinal, int divisor) {
        return baseInstance + instanceOrdinal / divisor;
    }

    /**
     * Re-packs the touched vertex range into the streaming buffer in canonical order:
     * attributes in ascending location order, each in its padded {@link #slotBytes}
     * slot (pad bytes zero), at the packed stride - the arrangement
     * {@link #paddedLayoutOf} describes to the sink, legal for Vulkan to read where
     * the tight byte sum (a 27-byte fixed-function vertex) is not.
     */
    private VertexBindingSpan repack(java.util.List<ResolvedAttrib> attribs,
                                     int rangeStart, int rangeCount,
                                     java.util.Map<Integer, String> declaredTypes,
                                     int firstInstance) {
        this.lastRepackAttribIndex = -1;
        this.lastRepackAttribBuffer = -1;
        this.lastRepackOffset = -1L;
        this.lastRepackStride = -1;
        this.lastRepackShadowCapacity = -1;
        this.lastRepackRangeStart = -1;
        this.lastRepackRangeCount = -1;
        int packedStride = 0;
        for (ResolvedAttrib attrib : attribs) {
            packedStride += slotBytes(attrib);
        }
        long needed = (long) packedStride * rangeCount;
        ByteBuffer stream = streamScratch(true, needed);
        if (stream == null) {
            // The slice is past the servable bound (streamScratch refused it):
            // the drop context names the range, like a bounds refusal's does -
            // the attribute fields stay at their -1 reset, as this refusal is
            // not an attribute's.
            this.lastRepackRangeStart = rangeStart;
            this.lastRepackRangeCount = rangeCount;
            return null;
        }
        // Per-instance (divisor) attributes reach the repack only under the head
        // gate's instanceCount == 1 guarantee, so every vertex of the draw reads
        // the one element the single instance selects. GL 4.6 defines that
        // element as floor(instance / divisor) + baseinstance, where instance is
        // the instance's ordinal within the draw - so for the one instance this
        // repack serves (ordinal 0) the element is the base instance itself,
        // whatever the divisor (the indirect field is unsigned, so it is read
        // unsigned). Dividing the base instance by the divisor instead was the
        // pre-fix reading: it coincides at divisor 1, which is why fp2's
        // divisor-1 input never exposed it, and it silently selects a lower
        // element - and passes the bounds check below against that lower
        // element - for every divisor above 1. The repack materializes the
        // selected element as a constant column - the generic column's shape,
        // with a buffer behind it - bounds-checked once here: an element past
        // the shadow is the same refusal the per-vertex range earns below,
        // counted the same way. Checking the attribute against the draw's vertex
        // range instead was fp2's (B2): its position attribute rides a small
        // per-level table while the range names bake-arena slots, so every far
        // tile was refused on an extent its attribute never spans.
        long[] broadcastSrc = null;
        for (int a = 0; a < attribs.size(); a++) {
            ResolvedAttrib attrib = attribs.get(a);
            if (attrib.generic() || attrib.divisor() <= 0) {
                continue;
            }
            if (broadcastSrc == null) {
                broadcastSrc = new long[attribs.size()];
                java.util.Arrays.fill(broadcastSrc, -1L);
            }
            DirectGlRecords.Buffer buffer = this.shell.resourceStore.buffers.get(attrib.buffer());
            long element = divisorElementIndex(firstInstance & 0xFFFFFFFFL, 0L, attrib.divisor());
            long src = attrib.offset() + element * attrib.effectiveStride();
            if (src < 0 || src + attrib.byteSize() > buffer.shadow.capacity()) {
                this.lastRepackAttribIndex = attrib.index();
                this.lastRepackAttribBuffer = attrib.buffer();
                this.lastRepackOffset = attrib.offset();
                this.lastRepackStride = attrib.effectiveStride();
                this.lastRepackShadowCapacity = buffer.shadow.capacity();
                this.lastRepackRangeStart = rangeStart;
                this.lastRepackRangeCount = rangeCount;
                return null;
            }
            broadcastSrc[a] = src;
        }
        for (int v = 0; v < rangeCount; v++) {
            int srcVertex = rangeStart + v;
            int dstBase = v * packedStride;
            int cursor = dstBase;
            for (int a = 0; a < attribs.size(); a++) {
                ResolvedAttrib attrib = attribs.get(a);
                if (attrib.generic()) {
                    // The constant column: every vertex of the draw reads the
                    // location's generic value, written in the stream's own
                    // (native) order like the shadow bytes beside it.
                    float[] value = this.genericAttribs[attrib.index()];
                    for (int c = 0; c < attrib.size(); c++) {
                        stream.putFloat(cursor + c * 4, value[c]);
                    }
                    cursor += slotBytes(attrib);
                    continue;
                }
                DirectGlRecords.Buffer buffer = this.shell.resourceStore.buffers.get(attrib.buffer());
                ByteBuffer shadow = buffer.shadow.duplicate();
                long src = broadcastSrc != null && broadcastSrc[a] >= 0 ? broadcastSrc[a]
                        : attrib.offset() + (long) srcVertex * attrib.effectiveStride();
                // src < 0 is the same refusal as an overrun: the range start now
                // carries baseVertex, which a guest may legally make negative
                // (indices compensating), and a negative source is never readable.
                if (src < 0 || src + attrib.byteSize() > shadow.capacity()) {
                    this.lastRepackAttribIndex = attrib.index();
                    this.lastRepackAttribBuffer = attrib.buffer();
                    this.lastRepackOffset = attrib.offset();
                    this.lastRepackStride = attrib.effectiveStride();
                    this.lastRepackShadowCapacity = shadow.capacity();
                    this.lastRepackRangeStart = rangeStart;
                    this.lastRepackRangeCount = rangeCount;
                    return null;
                }
                for (int i = 0; i < attrib.byteSize(); i++) {
                    stream.put(cursor + i, shadow.get((int) src + i));
                }
                for (int i = attrib.byteSize(); i < slotBytes(attrib); i++) {
                    stream.put(cursor + i, (byte) 0);
                }
                cursor += slotBytes(attrib);
            }
        }
        stream.position(0);
        StreamSlice slice = claimStreamSlice(true, needed);
        if (slice == null) {
            // Refused at the ring claim (the scratch's bound and the claim's
            // bound are the same, so this is the belt to the staging check's
            // braces): same drop shape as the staging refusal above.
            this.lastRepackRangeStart = rangeStart;
            this.lastRepackRangeCount = rangeCount;
            return null;
        }
        this.shell.sink().bufferOps().writeBuffer(slice.bufferId(), slice.offsetBytes(),
                MemorySegment.ofBuffer(stream).asSlice(0L, needed));
        return new VertexBindingSpan(slice.bufferId(), slice.offsetBytes(), packedStride,
                rangeCount, paddedLayoutOf(attribs, declaredTypes));
    }

    /** One claimed region of a stream ring: the sink buffer and the offset the upload lands at. */
    private record StreamSlice(long bufferId, long offsetBytes) {
    }

    private static final long STREAM_RING_ALIGNMENT = 256L;
    private static final long STREAM_RING_MIN_BYTES = 1L << 16;

    /**
     * The largest ring the growth in {@link #claimStreamSlice} will build. Past
     * this size a full ring is retired and replaced by a fresh ring of the same
     * size instead of a doubled one, so the ring's resident size is bounded no
     * matter how much a scene streams over a session. The unbounded doubling
     * this caps walked the capacities up the powers of two until a growth asked
     * the device for exactly 2^32 bytes - past maxMemoryAllocationSize
     * (2^32 - 4 on the measured RX 6400) - and the device was lost two frames
     * later (leg-fp2-b2-reaccept, 2026-12-02: the far-tile draws B2 un-refused
     * repack every frame, and the ring ate the session's streamed bytes without
     * ever reusing a slice). A slice larger than the cap still sizes its own
     * ring (the max with the aligned slice in {@link #freshStreamRingCapacity});
     * the cap binds the growth, never the slice.
     */
    private static final long STREAM_RING_MAX_BYTES = 1L << 28;

    /**
     * The largest single streamed slice that is served at all. The CPU staging
     * is int-indexed end to end (the scratch's capacity cast, the repack's int
     * cursors), so a slice at or past 2 GiB cannot even be packed correctly;
     * and a multi-GiB single device allocation is the device-loss family the
     * ring cap above exists to stay clear of (the measured device limit is
     * 2^32 - 4, and the 2^32 allocation there "succeeded" and killed the
     * device at submit time). A slice past this bound is refused - counted by
     * the caller's drop census like every other unservable draw, and printed
     * once per tag by {@link #streamSliceRefused} - instead of being
     * staged corruptly or handed to the device.
     */
    private static final long STREAM_SLICE_MAX_BYTES = (1L << 31) - 1;

    private static long alignStreamSlice(long bytes) {
        return (bytes + STREAM_RING_ALIGNMENT - 1) & -STREAM_RING_ALIGNMENT;
    }

    /**
     * The capacity of the ring that replaces a full one: the current capacity
     * doubled, bounded by {@link #STREAM_RING_MAX_BYTES}, floored by
     * {@link #STREAM_RING_MIN_BYTES}, and never smaller than the slice that
     * forced the growth (so an oversized slice still gets a ring of its own
     * size, and the growth after it settles back to the cap).
     */
    static long freshStreamRingCapacity(long capacity, long aligned) {
        long doubled = Math.min(capacity * 2, STREAM_RING_MAX_BYTES);
        return Math.max(aligned, Math.max(STREAM_RING_MIN_BYTES, doubled));
    }

    /**
     * Whether a streamed slice of {@code bytes} is past
     * {@link #STREAM_SLICE_MAX_BYTES}; a refusal is printed (bounded per tag by
     * the log limiter on System.out) so the record names the size that was
     * refused, beside the caller's counted drop.
     */
    private static boolean streamSliceRefused(boolean vertex, long bytes) {
        if (bytes <= STREAM_SLICE_MAX_BYTES) {
            return false;
        }
        System.out.println("[Facet] FACET_STREAM_SLICE_REFUSED stream="
                + (vertex ? "vertex" : "index") + " bytes=" + bytes
                + " limit=" + STREAM_SLICE_MAX_BYTES
                + " (a single streamed slice past the servable bound; the draw is dropped and counted)");
        return true;
    }

    /**
     * Claims the next slice of one stream ring (vertex or index), growing the ring
     * when the slice does not fit. Streamed bytes are written into a persistently
     * mapped sink buffer and a draw reads them at frame execution time, so two
     * streamed draws in one frame must never share bytes: the second upload would
     * rewrite the first draw's data in place before it executes (glprobe seat 3).
     * The original shape enforced that with one sink buffer per upload, retired by
     * the next; the ring enforces the same invariant with offsets - slices are
     * bump-allocated and never reused while their ring lives, and a ring that
     * fills up is retired whole and replaced by a fresh one: larger while the
     * growth is under {@link #STREAM_RING_MAX_BYTES}, the same size at the cap
     * (the ring recycles; see the cap's documentation for the 2^32 allocation
     * the unbounded growth produced). Retiring is safe
     * mid-frame - the sink defers the freed range past the frame's timeline
     * completion. What the ring removes is the per-draw cost the one-buffer shape
     * paid: a vkCreateBuffer plus a fresh slab allocation (64KiB minimum) on every
     * streamed draw (R4-17).
     *
     * @return the claimed slice, or null when the slice itself is past
     *         {@link #STREAM_SLICE_MAX_BYTES} and refused; the callers turn the
     *         null into their counted drop, the same shape as a repack bounds
     *         refusal
     */
    private StreamSlice claimStreamSlice(boolean vertex, long bytes) {
        long id = vertex ? this.streamVertexSinkId : this.streamIndexSinkId;
        long capacity = vertex ? this.streamVertexRingCapacity : this.streamIndexRingCapacity;
        long cursor = vertex ? this.streamVertexRingCursor : this.streamIndexRingCursor;
        long aligned = alignStreamSlice(Math.max(bytes, 1L));
        if (streamSliceRefused(vertex, aligned)) {
            return null;
        }
        if (id == 0L || cursor + aligned > capacity) {
            long freshCapacity = freshStreamRingCapacity(capacity, aligned);
            long fresh = this.shell.sink().bufferOps().createStreamBuffer(freshCapacity, 0);
            if (id != 0L) {
                this.shell.sink().bufferOps().destroyBuffer(id);
            }
            id = fresh;
            capacity = freshCapacity;
            cursor = 0L;
        }
        long offset = cursor;
        cursor += aligned;
        if (vertex) {
            this.streamVertexSinkId = id;
            this.streamVertexRingCapacity = capacity;
            this.streamVertexRingCursor = cursor;
        } else {
            this.streamIndexSinkId = id;
            this.streamIndexRingCapacity = capacity;
            this.streamIndexRingCursor = cursor;
        }
        return new StreamSlice(id, offset);
    }

    /**
     * The reusable CPU staging one streamed upload is packed into, grown
     * geometrically. Safe to share across uploads because the sink's writeBuffer
     * copies out of the segment before the next upload is packed.
     *
     * @return the staging buffer, or null when {@code needed} is past
     *         {@link #STREAM_SLICE_MAX_BYTES}: the staging is int-indexed (the
     *         capacity cast below, and the repack's cursors), so a larger slice
     *         cannot be packed at all and is refused here, before any staging
     *         is allocated - the growth is capped at the same bound, so the
     *         doubling of a large resident scratch cannot wrap the cast either
     */
    private ByteBuffer streamScratch(boolean vertex, long needed) {
        if (streamSliceRefused(vertex, needed)) {
            return null;
        }
        ByteBuffer scratch = vertex ? this.streamVertexScratch : this.streamIndexScratch;
        if (scratch == null || scratch.capacity() < needed) {
            long capacity = Math.min(STREAM_SLICE_MAX_BYTES,
                    Math.max(needed, scratch == null ? 0L : scratch.capacity() * 2L));
            scratch = ByteBuffer.allocateDirect((int) capacity).order(ByteOrder.nativeOrder());
            if (vertex) {
                this.streamVertexScratch = scratch;
            } else {
                this.streamIndexScratch = scratch;
            }
        }
        scratch.clear();
        return scratch;
    }

    /**
     * Forgets the streamed uploads' ring buffers when the runtime's sink is replaced:
     * the ids are handles issued by the sink they were created against, so retiring
     * one against the incoming sink could destroy one of its own buffers under the
     * same number. Production connects one sink for the process lifetime, so this
     * only ever fires across test sink swaps. The CPU scratches are sink-independent
     * and survive.
     */
    void forgetStreamBuffers() {
        this.streamVertexSinkId = 0L;
        this.streamIndexSinkId = 0L;
        this.streamVertexRingCapacity = 0L;
        this.streamVertexRingCursor = 0L;
        this.streamIndexRingCapacity = 0L;
        this.streamIndexRingCursor = 0L;
    }


    /** Writes the first {@code length} rebased indices into the index stream ring and returns their span. */
    private IndexSpan streamIndices(int[] values, int length, int subtract, int glType) {
        return streamIndices(values, 0, length, subtract, glType);
    }

    /** Writes {@code length} rebased indices starting at {@code offset} into the index stream ring. */
    private IndexSpan streamIndices(int[] values, int offset, int length, int subtract, int glType) {
        boolean wide = glType == GL_UNSIGNED_INT;
        long bytes = (long) length * (wide ? 4 : 2);
        ByteBuffer shadow = streamScratch(false, bytes);
        if (shadow == null) {
            // Past the servable slice bound (streamScratch refused it): the
            // callers turn the null into the counted INDEX_SPAN_FAILED drop.
            return null;
        }
        for (int i = 0; i < length; i++) {
            int value = values[offset + i];
            if (wide) {
                shadow.putInt(value - subtract);
            } else {
                shadow.putShort((short) (value - subtract));
            }
        }
        shadow.position(0);
        StreamSlice slice = claimStreamSlice(false, bytes);
        if (slice == null) {
            // Refused at the ring claim: same null shape as the staging
            // refusal above, counted by the callers the same way.
            return null;
        }
        this.shell.sink().bufferOps().writeBuffer(slice.bufferId(), slice.offsetBytes(),
                MemorySegment.ofBuffer(shadow).asSlice(0L, bytes));
        return new IndexSpan(slice.bufferId(), slice.offsetBytes(), length,
                wide ? IndexSpan.IndexType.UINT32 : IndexSpan.IndexType.UINT16);
    }

    /** Writes rebased indices into the index stream ring and returns their span. */
    private IndexSpan streamIndices(int[] values, int subtract, int glType) {
        return streamIndices(values, values.length, subtract, glType);
    }

    // -- primitive restart (BH11-7) ---------------------------------------------------
    //
    // GL_PRIMITIVE_RESTART makes an index equal to the restart index end the
    // current strip or fan and start a new one at the next index. Vulkan's own
    // restart only ever triggers on the all-ones index, and the sink's pipeline
    // key carries no restart flag, so the split happens here on the CPU: the
    // draw submits once per segment, each with its own streamed index span -
    // exactly GL's segment semantics, for any restart value, at a cost paid
    // only by draws that enable restart and actually contain the value.

    /** Whether primitive restart applies to this draw mode at all (the strip/fan family). */
    private static boolean restartableMode(int mode) {
        return mode == GL_LINE_STRIP || mode == GL_TRIANGLE_STRIP || mode == GL_TRIANGLE_FAN
                || mode == GL_LINE_STRIP_ADJACENCY || mode == GL_TRIANGLE_STRIP_ADJACENCY;
    }

    /**
     * The index value this draw restarts on, or {@code Long.MIN_VALUE} when
     * restart is not in effect. The fixed-index cap restarts on the all-ones
     * value of the index type and ignores glPrimitiveRestartIndex; the plain
     * cap uses the stored value. An unindexed draw's implicit indices are
     * vertex numbers, so its callers pass GL_UNSIGNED_INT as the type.
     */
    private long activeRestartValue(int indexType) {
        java.util.Set<Integer> caps = this.shell.stateTracker.enabledCaps;
        if (caps.contains(GL_PRIMITIVE_RESTART_FIXED_INDEX)) {
            return switch (indexType) {
                case GL_UNSIGNED_BYTE -> 0xFFL;
                case GL_UNSIGNED_SHORT -> 0xFFFFL;
                default -> 0xFFFF_FFFFL;
            };
        }
        if (caps.contains(GL_PRIMITIVE_RESTART)) {
            return this.primitiveRestartIndex & 0xFFFF_FFFFL;
        }
        return Long.MIN_VALUE;
    }

    private static boolean containsRestart(int[] values, int length, long restart) {
        for (int i = 0; i < length; i++) {
            if ((values[i] & 0xFFFF_FFFFL) == restart) {
                return true;
            }
        }
        return false;
    }

    /** The fewest indices a segment of this mode needs to emit any primitive. */
    private static int restartSegmentMinimum(int mode) {
        return mode == GL_LINE_STRIP || mode == GL_LINE_STRIP_ADJACENCY ? 2 : 3;
    }

    /**
     * Submits an indexed strip/fan draw as one draw per restart segment. A
     * segment shorter than the mode's minimum emits no primitive in GL either,
     * so it submits nothing; the restart indices themselves are never drawn.
     */
    private void submitRestartSegments(DirectGlRecords.Program program, PrimitiveTopology topology,
                                       VertexBindingSpan span, int[] values, int length, int subtract,
                                       int indexType, int mode, long restart, int vertexOffset,
                                       int instanceCount, int firstInstance) {
        int minimum = restartSegmentMinimum(mode);
        int segmentStart = 0;
        for (int i = 0; i <= length; i++) {
            if (i == length || (values[i] & 0xFFFF_FFFFL) == restart) {
                int segmentLength = i - segmentStart;
                if (segmentLength >= minimum) {
                    IndexSpan segmentSpan = streamIndices(values, segmentStart, segmentLength,
                            subtract, indexType);
                    if (segmentSpan == null) {
                        noteDrop(DirectGlDropCensus.Reason.INDEX_SPAN_FAILED);
                        return;
                    }
                    submit(program, topology, span, segmentSpan,
                            DrawCommand.drawIndexedInstanced(segmentLength, 0, vertexOffset,
                                    instanceCount, firstInstance));
                }
                segmentStart = i + 1;
            }
        }
    }

    /**
     * The unindexed twin: the implicit indices rise monotonically from
     * {@code first}, so the restart value occurs at most once and the draw
     * splits into at most two contiguous ranges.
     */
    private void submitUnindexedRestartSegments(DirectGlRecords.Program program,
                                                PrimitiveTopology topology, VertexBindingSpan span,
                                                int first, int count, int drawFirstVertex,
                                                long restart, int mode, int instanceCount,
                                                int firstInstance) {
        int minimum = restartSegmentMinimum(mode);
        int split = (int) (restart - first);
        int[][] segments = {{0, split}, {split + 1, count - split - 1}};
        for (int[] segment : segments) {
            if (segment[1] >= minimum) {
                submit(program, topology, span, null,
                        DrawCommand.drawInstanced(segment[1], drawFirstVertex + segment[0],
                                instanceCount, firstInstance));
            }
        }
    }

    /**
     * Expands quad indices (four per quad) into triangle indices (six per quad).
     * <p>
     * The rotation {@code (d, a, b), (d, b, c)} is the provoking-vertex contract:
     * GL's default {@code GL_LAST_VERTEX_CONVENTION} makes the quad's fourth vertex
     * {@code d} the provoking vertex of the whole quad, so every {@code flat}
     * attribute of both triangles must come from {@code d}. The sink sets no
     * provoking-vertex state, so Vulkan's default FIRST convention applies and the
     * first index of each emitted triangle is its provoking vertex - leading both
     * triangles with {@code d} reproduces the GL convention exactly. The rotation
     * preserves the original CCW winding (the diagonal moves from a-c to d-b; both
     * rotations of a planar quad keep its signed area). Pinned by
     * {@code DirectGlQuadProvokingVertexContractTest} (R-287 S-A).
     * <p>
     * Coupling warning: this rotation is only correct while the sink stays on
     * FIRST. If the sink ever gains provoking-vertex state and is switched to
     * LAST (e.g. via {@code VK_EXT_provoking_vertex}), the rotated form provokes
     * from {@code b} instead and breaks. This rotation and the matching one in
     * {@code QuadConverter} must then be unwound in the same change - the two
     * seats cannot be decided independently (DIAG-SA-ADJACENT-2026-12-02).
     */
    private IndexSpan quadIndices(int[] quadVertices, int length, int subtract) {
        int quads = length / 4;
        if (quads == 0) {
            return null;
        }
        int[] triangles = new int[quads * 6];
        for (int q = 0; q < quads; q++) {
            int a = quadVertices[q * 4], b = quadVertices[q * 4 + 1];
            int c = quadVertices[q * 4 + 2], d = quadVertices[q * 4 + 3];
            triangles[q * 6] = d;
            triangles[q * 6 + 1] = a;
            triangles[q * 6 + 2] = b;
            triangles[q * 6 + 3] = d;
            triangles[q * 6 + 4] = b;
            triangles[q * 6 + 5] = c;
        }
        return streamIndices(triangles, triangles.length, subtract, GL_UNSIGNED_INT);
    }

    // The decoded-index scratch: one indexed draw's values, reused across draws (the
    // assembler already keeps per-draw mutable state and assembly is single-threaded).
    // readIndices fills the first count slots and fuses the min/max scan into the load
    // loop; the results are in indexScratchMin/indexScratchMax after a successful call.
    private int[] indexScratch = new int[0];
    private int indexScratchMin;
    private int indexScratchMax;

    /** @return the number of indices decoded into {@link #indexScratch}, or -1 when unreadable. */
    private int readIndices(int type, long offset, ByteBuffer clientIndices, int count) {
        if (this.indexScratch.length < count) {
            this.indexScratch = new int[count];
        }
        int[] out = this.indexScratch;
        int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
        if (clientIndices != null) {
            ByteBuffer view = clientIndices.duplicate();
            // duplicate() resets the byte order to BIG_ENDIAN on current JDKs (the same
            // quirk DirectGlResourceStore.mapBuffer guards against); the typed reads
            // below must run in the source buffer's order or every multi-byte index
            // lands byte-swapped - a native-order {0,1,3,1,2,3} reads back as
            // {0,0x1000000,0x3000000,...} and the span explodes (glprobe seat B).
            view.order(clientIndices.order());
            for (int i = 0; i < count; i++) {
                if (type == GL_UNSIGNED_INT) {
                    if (view.remaining() < 4) {
                        return -1;
                    }
                    out[i] = view.getInt();
                } else if (type == GL_UNSIGNED_SHORT) {
                    if (view.remaining() < 2) {
                        return -1;
                    }
                    out[i] = view.getShort() & 0xFFFF;
                } else {
                    if (!view.hasRemaining()) {
                        return -1;
                    }
                    out[i] = view.get() & 0xFF;
                }
                if (out[i] < min) {
                    min = out[i];
                }
                if (out[i] > max) {
                    max = out[i];
                }
            }
            this.indexScratchMin = min;
            this.indexScratchMax = max;
            return count;
        }
        // recordWithShadow, not a raw map read: a mirror-only element buffer has no
        // shadow yet at this point (glprobe seat A), and this reader runs before the
        // draw gate on every indexed draw, so the materialisation is owed here too.
        DirectGlRecords.Buffer element = this.shell.resourceStore.recordWithShadow(currentVertexArray().elementBuffer);
        if (element == null || element.shadow == null) {
            return -1;
        }
        ByteBuffer shadow = element.shadow.duplicate();
        // Same duplicate() order reset as the client path above: the shadow's bytes
        // are native-order index data, so restore the shadow's order before the
        // typed reads or the span is computed from byte-swapped values.
        shadow.order(element.shadow.order());
        for (int i = 0; i < count; i++) {
            long at = offset + (long) i * typeSize(type);
            if (at + typeSize(type) > shadow.capacity()) {
                return -1;
            }
            if (type == GL_UNSIGNED_INT) {
                out[i] = shadow.getInt((int) at);
            } else if (type == GL_UNSIGNED_SHORT) {
                out[i] = shadow.getShort((int) at) & 0xFFFF;
            } else {
                out[i] = shadow.get((int) at) & 0xFF;
            }
            if (out[i] < min) {
                min = out[i];
            }
            if (out[i] > max) {
                max = out[i];
            }
        }
        this.indexScratchMin = min;
        this.indexScratchMax = max;
        return count;
    }
}

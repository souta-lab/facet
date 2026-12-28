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
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.joml.Matrix4f;
import org.soutalab.facet.core.glcompat.ComputeProgramHandle;
import org.soutalab.facet.core.glcompat.DirectGlDrawState;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.BlitRegion;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.ClearSpec;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.TextureDim;
import org.soutalab.facet.core.glcompat.DrawCommand;
import org.soutalab.facet.core.glcompat.IndexSpan;
import org.soutalab.facet.core.glcompat.PrimitiveTopology;
import org.soutalab.facet.core.glcompat.VertexBindingSpan;
import org.soutalab.facet.core.state.LightStateRegister;
import org.soutalab.facet.core.state.RenderStateKey;
import org.soutalab.facet.glcompat.GLSMMatrices;
import org.soutalab.facet.vulkan.FramebufferBindings;
import static org.soutalab.facet.glcompat.backend.DirectGlRuntime.*;

/**
 * The program domain of the direct-GL converter: shader and program records, compilation and
 * linking through DirectGlShaderCompiler, uniform-block packing, and the sink's
 * program declarations. Extracted from DirectGlRuntime (split stage 1); the shell
 * keeps the composition and the lifecycle answers, this class owns the program state.
 */
final class DirectGlProgramStore {

    private final DirectGlRuntime shell;

    // #1822 next65: scalar uniform setters refill these store-owned scratches
    // instead of allocating a fresh array per call. The consumers below
    // (putFloats / putInts / putSamplerOrInts) copy the values synchronously
    // into the program's uniform block / sampler table and never retain the
    // array, and no consumer re-enters a scalar setter, so one shared scratch
    // per element type is equivalence-only. The explicit value count travels
    // with the call because bulkCount reads the count, not the array length.
    private final float[] scalarFloatScratch = new float[4];
    private final int[] scalarIntScratch = new int[4];

    // #1822 next84: the DSA bulk setters (programUniformFloatv / Intv) refill
    // these grow-only store scratches instead of allocating a fresh flat
    // array per call. The consumers (putFloats / putInts / putSamplerOrInts)
    // copy the values synchronously into the program's uniform block /
    // sampler table and never retain the array, and no consumer re-enters a
    // bulk setter, so one shared scratch per element type is equivalence-only.
    // The explicit value count travels with the call because the bulk
    // writers size the write from the count, not the scratch length.
    private float[] bulkFloatScratch = new float[0];
    private int[] bulkIntScratch = new int[0];

    static float[] growBulkFloatScratch(float[] scratch, int needed) {
        return scratch.length >= needed ? scratch : new float[needed];
    }

    static int[] growBulkIntScratch(int[] scratch, int needed) {
        return scratch.length >= needed ? scratch : new int[needed];
    }

    // #1822 next85: the bound-program Buffer-form uniform setters
    // (uniform1fv / uniform1iv / uniform2 / uniform2iv / uniform3 /
    // uniform3iv / uniform4 / uniform4iv) refill these grow-only store
    // scratches instead of allocating a fresh array per call through
    // readFloats / readInts. The consumers (putFloats / putInts /
    // putSamplerOrInts) copy the values synchronously into the program's
    // uniform block / sampler table and never retain the array, and no
    // consumer re-enters a Buffer-form setter, so one shared scratch per
    // element type is equivalence-only - the same discipline as the
    // next65 scalar and next84 bulk scratches. The explicit value count
    // travels with the call because the bulk writers size the write from
    // the count, not the scratch length.
    private float[] bufferFloatScratch = new float[0];
    private int[] bufferIntScratch = new int[0];

    static float[] growBufferFloatScratch(float[] scratch, int needed) {
        return scratch.length >= needed ? scratch : new float[needed];
    }

    static int[] growBufferIntScratch(int[] scratch, int needed) {
        return scratch.length >= needed ? scratch : new int[needed];
    }

    static int fillBufferFloatScratch(float[] scratch, FloatBuffer buffer, int components) {
        if (buffer == null) {
            return 0;
        }
        FloatBuffer view = buffer.duplicate();
        int count = Math.min(view.remaining(), components * 256);
        view.get(scratch, 0, count);
        return count;
    }

    static int fillBufferIntScratch(int[] scratch, IntBuffer buffer, int components) {
        if (buffer == null) {
            return 0;
        }
        IntBuffer view = buffer.duplicate();
        int count = Math.min(view.remaining(), components * 256);
        view.get(scratch, 0, count);
        return count;
    }

    private int readFloatsIntoScratch(FloatBuffer buffer, int components) {
        int needed = buffer == null ? 0 : Math.min(buffer.remaining(), components * 256);
        this.bufferFloatScratch = growBufferFloatScratch(this.bufferFloatScratch, needed);
        return fillBufferFloatScratch(this.bufferFloatScratch, buffer, components);
    }

    private int readIntsIntoScratch(IntBuffer buffer, int components) {
        int needed = buffer == null ? 0 : Math.min(buffer.remaining(), components * 256);
        this.bufferIntScratch = growBufferIntScratch(this.bufferIntScratch, needed);
        return fillBufferIntScratch(this.bufferIntScratch, buffer, components);
    }

    /**
     * The one name space for shader and program objects. Real GL draws both from a
     * single pool of names, so an id names at most one object of either kind; two
     * independent counters let a shader and a program share a number, and every
     * query that resolves an id by asking the maps - or, worse, by asking the
     * program side first, as the capture entry's shared status answer does - then
     * answers for the wrong kind. The empty {@code Shader lux:terrain error:} was
     * exactly that: a vertex shader whose id collided with a program's was
     * answered compile status 0 with an empty info log, so the guest discarded a
     * program that had in fact linked. 0 stays reserved as the no-object
     * sentinel and ids are never recycled (the lifetime-generation guard in the
     * retained-state stacks relies on monotonicity).
     */
    private int nextObject = 1;
    // Primitive-keyed like the neighbouring resource stores (textures, buffers,
    // vertex arrays): programs.get(currentProgram) runs on every direct-GL draw
    // and on every uniform write, ids are monotonic and quickly pass the
    // Integer cache, so the boxed form allocated a key per lookup.
    final Int2ObjectOpenHashMap<DirectGlRecords.Shader> shaders = new Int2ObjectOpenHashMap<>();
    final Int2ObjectOpenHashMap<DirectGlRecords.Program> programs = new Int2ObjectOpenHashMap<>();
    int currentProgram;
    /**
     * The program the guest itself last selected with {@code glUseProgram} (0 = the
     * fixed-function pipeline), kept apart from {@link #currentProgram}: the converter's
     * own machinery also binds programs - the FFP emulation binds its generated programs,
     * a generated program's creation binds it briefly to seed its sampler uniforms, a
     * state replay re-binds the tracked program - and those internal binds move
     * {@code currentProgram} (the draw assembler resolves against it) but must never move
     * the guest selection, because the guest selection is what the register publishes as
     * {@code LightStateRegister.activeProgramId} (the Lane 2 / Lane 3 boundary gate).
     * Publishing the internal value instead made the gate refuse every Lane 2 batch once
     * an excursion ended with an FFP program bound (the Colored Lux blackout: the refusal
     * fallthrough re-synced the same internal value, so the cascade never recovered).
     * Writers are only the guest path ({@link #useGuestProgram} / {@link #setGuestProgram}),
     * the register seed at excursion entry, and {@link #deleteProgram}'s reset.
     */
    int guestProgram;

    DirectGlProgramStore(DirectGlRuntime shell) {
        this.shell = shell;
    }

    // -- shaders / programs / uniforms --------------------------------------------------------------

    public int createShader(int type) {
        // GL defines exactly six shader types; any other type is
        // GL_INVALID_ENUM, creates no object and returns 0. Recording it
        // anyway handed back a live id whose GL_SHADER_TYPE query answered
        // the refused type back, and only failed much later at link as an
        // unsupported stage. Tessellation types stay creatable here (their
        // link-time unsupported answer is unchanged); only undefined types
        // are refused, before an id is allocated.
        switch (type) {
            case GL_VERTEX_SHADER, GL_FRAGMENT_SHADER, GL_GEOMETRY_SHADER, GL_COMPUTE_SHADER,
                    0x8E88, 0x8E87 -> { } // GL_TESS_CONTROL_SHADER, GL_TESS_EVALUATION_SHADER
            default -> {
                return 0;
            }
        }
        int id = this.nextObject++;
        DirectGlRecords.Shader rec = new DirectGlRecords.Shader();
        rec.type = type;
        this.shaders.put(id, rec);
        return id;
    }

    public void deleteShader(int shader) {
        DirectGlRecords.Shader rec = this.shaders.get(shader);
        if (rec == null) {
            return;
        }
        if (attachedToAnyProgram(shader)) {
            // GL flags a shader that is attached to a program for deletion and
            // keeps it until it is detached from every program: deleting the
            // record here made the program's next link silently skip the missing
            // stage and fail to compile (BH4-4). The common attach -> link ->
            // delete order was only hidden by the cached compile result.
            rec.deletePending = true;
            return;
        }
        this.shaders.remove(shader);
    }

    /** Whether any program's attachment list names the shader. */
    private boolean attachedToAnyProgram(int shader) {
        for (DirectGlRecords.Program program : this.programs.values()) {
            if (program.attachedShaders.contains(shader)) {
                return true;
            }
        }
        return false;
    }

    /** Removes a delete-flagged shader once no program attaches it any more. */
    private void releaseShaderIfDeletePending(int shader) {
        DirectGlRecords.Shader rec = this.shaders.get(shader);
        if (rec != null && rec.deletePending && !attachedToAnyProgram(shader)) {
            this.shaders.remove(shader);
        }
    }

    public boolean isShader(int obj) {
        // A delete-flagged shader still exists until it is detached from every
        // program, so the query answers for its presence; GL_DELETE_STATUS is
        // the query that reports the flag (BH4-4).
        return this.shaders.containsKey(obj);
    }

    public void shaderSource(int shader, CharSequence source) {
        DirectGlRecords.Shader rec = this.shaders.get(shader);
        if (rec != null) {
            rec.source = source == null ? "" : source.toString();
            rec.compiled = false;
        }
    }

    /**
     * The refusal kind of the program's last link attempt, or null when the last
     * link succeeded (or none ran). Lets the FFP path tell a deferrable compile
     * timeout (DirectGlRefusalCensus.Reason.COMPILE_TIMEOUT, #3117) apart from a
     * hard failure without parsing the info log.
     */
    public DirectGlRefusalCensus.Reason linkRefusalReason(int program) {
        DirectGlRecords.Program rec = this.programs.get(program);
        return rec == null || rec.compiled == null ? null : rec.compiled.refusalReason();
    }

    public void compileShader(int shader) {
        DirectGlRecords.Shader rec = this.shaders.get(shader);
        if (rec != null) {
            // Real compilation happens at link time, where both stages are known; the flag and
            // an empty log are the honest answers until then (GLSM reads LINK_STATUS, not this).
            rec.compiled = true;
            rec.infoLog = "";
        }
    }

    public int getShaderi(int shader, int pname) {
        DirectGlRecords.Shader rec = this.shaders.get(shader);
        if (rec == null) {
            return 0;
        }
        return switch (pname) {
            case GL_COMPILE_STATUS -> rec.compiled ? 1 : 0;
            case 0x8B4F -> rec.type; // GL_SHADER_TYPE
            case 0x8B80 -> rec.deletePending ? 1 : 0; // GL_DELETE_STATUS
            case GL_INFO_LOG_LENGTH -> rec.infoLog.length();
            case GL_SHADER_SOURCE_LENGTH -> rec.source.length();
            default -> 0;
        };
    }

    public String getShaderInfoLog(int shader, int maxLength) {
        DirectGlRecords.Shader rec = this.shaders.get(shader);
        return rec == null ? "" : rec.infoLog;
    }

    public String getShaderInfoLog(int shader) {
        return getShaderInfoLog(shader, 8192);
    }

    public void getShaderInfoLog(int shader, IntBuffer length, ByteBuffer infoLog) {
        writeInfoLog(getShaderInfoLog(shader, 8192), length, infoLog);
    }

    public void getShaderInfoLog(int shader, int[] length, ByteBuffer infoLog) {
        String log = getShaderInfoLog(shader, 8192);
        if (length != null && length.length > 0) {
            length[0] = log.length();
        }
        writeBytes(log, infoLog);
    }

    public void getShaderSource(int shader, IntBuffer length, ByteBuffer source) {
        DirectGlRecords.Shader rec = this.shaders.get(shader);
        String text = rec == null ? "" : rec.source;
        if (length != null && length.hasRemaining()) {
            length.put(length.position(), text.length());
        }
        writeBytes(text, source);
    }

    public void getShaderSource(int shader, int[] length, ByteBuffer source) {
        DirectGlRecords.Shader rec = this.shaders.get(shader);
        String text = rec == null ? "" : rec.source;
        if (length != null && length.length > 0) {
            length[0] = text.length();
        }
        writeBytes(text, source);
    }

    public String getShaderSource(int shader, int maxLength) {
        DirectGlRecords.Shader rec = this.shaders.get(shader);
        if (rec == null) {
            return "";
        }
        return rec.source.length() <= maxLength ? rec.source : rec.source.substring(0, maxLength);
    }

    private static void writeBytes(String text, ByteBuffer out) {
        if (out == null) {
            return;
        }
        ByteBuffer view = out.duplicate();
        int limit = Math.min(view.remaining(), text.length());
        for (int i = 0; i < limit; i++) {
            view.put((byte) text.charAt(i));
        }
        if (view.hasRemaining()) {
            view.put((byte) 0);
        }
    }

    private static void writeInfoLog(String log, IntBuffer length, ByteBuffer infoLog) {
        if (length != null && length.hasRemaining()) {
            length.put(length.position(), log.length());
        }
        writeBytes(log, infoLog);
    }

    public int createProgram() {
        int id = this.nextObject++;
        this.programs.put(id, new DirectGlRecords.Program());
        return id;
    }

    public void deleteProgram(int program) {
        DirectGlRecords.Program rec = this.programs.remove(program);
        if (rec != null && this.shell.sink() != null) {
            if (rec.sinkHandle != 0L) {
                this.shell.sink().shaderOps().destroyProgram(rec.sinkHandle);
            }
            if (rec.altSinkHandle != 0L) {
                this.shell.sink().shaderOps().destroyProgram(rec.altSinkHandle);
            }
        }
        if (this.currentProgram == program) {
            this.currentProgram = 0;
        }
        if (this.guestProgram == program) {
            this.guestProgram = 0;
        }
        if (rec != null) {
            // The program's death detaches its shaders: a delete-flagged shader
            // whose last attachment this was retires now (BH4-4).
            for (int shader : rec.attachedShaders) {
                releaseShaderIfDeletePending(shader);
            }
        }
    }

    /**
     * Forgets every program's sink handle (BH4-5): the handles belong to the
     * outgoing sink, whose numbering the incoming sink restarts, so a remembered
     * handle would aim the new sink's own programs. The compiled bundle stays on
     * the record, and the draw gate re-creates the sink program from it at the
     * point of need ({@link #ensureProgramInSink}).
     */
    void forgetSinkIdentities() {
        for (DirectGlRecords.Program rec : this.programs.values()) {
            rec.sinkHandle = 0L;
            rec.altSinkHandle = 0L;
            rec.altCompileFailed = false;
        }
    }

    /**
     * Creates the record's sink program on the current sink through the seat its
     * compiled form belongs to: a compute program takes the sink's compute seat
     * (the graphics seat would build vertex/fragment modules from a bundle that
     * carries neither), a graphics program the graphics seat. Both the initial
     * link ({@link #linkProgram}) and point-of-need recreation after a sink swap
     * ({@link #ensureProgramInSink}) go through this one rule.
     */
    private long createSinkProgram(DirectGlShaderCompiler.CompiledProgram compiled) {
        if (compiled.compute()) {
            ComputeProgramHandle created = this.shell.sink().shaderOps()
                    .createComputeProgram(compiled.bundle());
            return created == null ? 0L : created.handle();
        }
        return this.shell.sink().shaderOps().createProgram(compiled.bundle());
    }

    /**
     * {@return whether the record's sink program exists}, creating it from the
     * retained compiled bundle when the handle is absent - the state a sink swap
     * leaves every program in (BH4-5). This is the program kind's point-of-need
     * sync, the same discipline the buffer gate applies through
     * {@code ensureBufferInSink}: without it, a program linked under a previous
     * sink (the FFP variants are linked once per JVM) could never draw again
     * after a swap, and with the stale handle kept it would draw through the new
     * sink's own program under that number. The creation sequence mirrors
     * linkProgram's registration block; that seat keeps its own staged form
     * (BH2-3's fix owns it on its branch).
     */
    boolean ensureProgramInSink(DirectGlRecords.Program rec) {
        if (rec.sinkHandle != 0L) {
            return true;
        }
        if (this.shell.sink() == null || rec.compiled == null || !rec.compiled.ok()) {
            return false;
        }
        try {
            long handle = createSinkProgram(rec.compiled);
            if (handle == 0L) {
                return false;
            }
            this.shell.sink().shaderOps().registerProgramAttribs(handle, attribDescs(rec.compiled));
            this.shell.sink().shaderOps().registerProgramResources(handle,
                    rec.compiled.samplers().size(), rec.compiled.fragmentOutputs());
            this.shell.sink().shaderOps().registerProgramSamplers(handle, rec.samplerDims);
            this.shell.sink().shaderOps().registerProgramBlocks(handle, blockDescs(rec.compiled));
            rec.sinkHandle = handle;
            return true;
        } catch (RuntimeException | LinkageError failure) {
            return false;
        }
    }

    /**
     * R-287 F1': returns the sink program handle matching the live {@code ClipControlState}
     * depth mode. Most programs link and draw in the same mode and take {@code rec.sinkHandle}
     * directly; when a program was linked under one mode (e.g. FP2 linking at startup under
     * {@code GL_NEGATIVE_ONE_TO_ONE}) and later draws under {@code GL_ZERO_TO_ONE}, this
     * lazily compiles and caches the opposite remap variant in {@code rec.altSinkHandle} so
     * the shader's clip-depth remap honors draw-time {@code glClipControl} state.
     */
    long activeGraphicsSinkHandle(DirectGlRecords.Program rec) {
        if (rec.sinkHandle == 0L && !ensureProgramInSink(rec)) {
            return 0L;
        }
        boolean wantZeroToOne = org.soutalab.facet.vulkan.ClipControlState.current().depthMode()
                == org.soutalab.facet.vulkan.ClipControlState.ZERO_TO_ONE;
        if (wantZeroToOne == rec.linkedZeroToOne || rec.compiled == null || rec.compiled.compute()) {
            return rec.sinkHandle;
        }
        if (rec.altSinkHandle != 0L) {
            return rec.altSinkHandle;
        }
        if (rec.altCompileFailed || this.shell.sink() == null || rec.linkedFragmentSource == null) {
            return rec.sinkHandle;
        }
        try {
            DirectGlShaderCompiler.CompiledProgram alt = DirectGlShaderCompiler.compileProgram(
                    rec.linkedVertexSource, rec.linkedFragmentSource, rec.linkedGeometrySource);
            if (!alt.ok()) {
                rec.altCompileFailed = true;
                return rec.sinkHandle;
            }
            long handle = this.shell.sink().shaderOps().createProgram(alt.bundle());
            if (handle == 0L) {
                rec.altCompileFailed = true;
                return rec.sinkHandle;
            }
            this.shell.sink().shaderOps().registerProgramAttribs(handle, attribDescs(alt));
            this.shell.sink().shaderOps().registerProgramResources(handle,
                    alt.samplers().size(), alt.fragmentOutputs());
            this.shell.sink().shaderOps().registerProgramSamplers(handle, samplerDimsOf(alt));
            this.shell.sink().shaderOps().registerProgramBlocks(handle, blockDescs(alt));
            if (rec.uniformBlock != null && rec.uniformBlock.capacity() > 0) {
                this.shell.sink().shaderOps().uploadUniforms(handle, MemorySegment.ofBuffer(rec.uniformBlock));
            }
            rec.altSinkHandle = handle;
            return handle;
        } catch (RuntimeException | LinkageError failure) {
            rec.altCompileFailed = true;
            return rec.sinkHandle;
        }
    }

    public boolean isProgram(int obj) {
        return this.programs.containsKey(obj);
    }

    public void attachShader(int program, int shader) {
        DirectGlRecords.Program rec = this.programs.get(program);
        if (rec != null && !rec.attachedShaders.contains(shader)) {
            rec.attachedShaders.add(shader);
        }
    }

    public void detachShader(int program, int shader) {
        DirectGlRecords.Program rec = this.programs.get(program);
        if (rec != null) {
            rec.attachedShaders.remove((Integer) shader);
        }
        releaseShaderIfDeletePending(shader);
    }

    public void getAttachedShaders(int program, IntBuffer count, IntBuffer shadersOut) {
        DirectGlRecords.Program rec = this.programs.get(program);
        int n = rec == null ? 0 : rec.attachedShaders.size();
        if (count != null && count.hasRemaining()) {
            count.put(count.position(), n);
        }
        if (shadersOut != null && rec != null) {
            IntBuffer view = shadersOut.duplicate();
            for (int shader : rec.attachedShaders) {
                if (view.hasRemaining()) {
                    view.put(shader);
                }
            }
        }
    }

    public void getAttachedShaders(int program, int[] count, int[] shadersOut) {
        DirectGlRecords.Program rec = this.programs.get(program);
        int n = rec == null ? 0 : rec.attachedShaders.size();
        if (count != null && count.length > 0) {
            count[0] = n;
        }
        if (shadersOut != null && rec != null) {
            for (int i = 0; i < Math.min(n, shadersOut.length); i++) {
                shadersOut[i] = rec.attachedShaders.get(i);
            }
        }
    }

    public void linkProgram(int program) {
        DirectGlRecords.Program rec = this.programs.get(program);
        if (rec == null) {
            return;
        }
        boolean wasLinked = rec.linked;
        rec.linked = false;
        rec.failed = false;
        rec.validateStatus = -1;
        rec.infoLog = "";
        String vertexSource = null;
        String fragmentSource = null;
        String geometrySource = null;
        String computeSource = null;
        int unsupportedStage = 0;
        for (int shaderId : rec.attachedShaders) {
            DirectGlRecords.Shader shader = this.shaders.get(shaderId);
            if (shader == null) {
                continue;
            }
            switch (shader.type) {
                case GL_VERTEX_SHADER -> vertexSource = shader.source;
                case GL_FRAGMENT_SHADER -> fragmentSource = shader.source;
                case GL_GEOMETRY_SHADER -> geometrySource = shader.source;
                case GL_COMPUTE_SHADER -> computeSource = shader.source;
                default -> unsupportedStage = shader.type;
            }
        }
        boolean linkZeroToOne = org.soutalab.facet.vulkan.ClipControlState.current().depthMode()
                == org.soutalab.facet.vulkan.ClipControlState.ZERO_TO_ONE;
        // Identical-source relink fast path (DS-4 / q-0173): when the attached shader sources
        // and clip-control depth mode match the previous successful link and the sink handle is
        // still live, reuse the compiled SPIR-V and sink program while still resetting GL
        // link-time state (validateStatus, uniform values, sampler units, pre-link attrib binds).
        if (wasLinked
                && unsupportedStage == 0
                && rec.compiled != null
                && rec.compiled.ok()
                && rec.linkedZeroToOne == linkZeroToOne
                && (this.shell.sink() == null || rec.sinkHandle != 0L)
                && Objects.equals(vertexSource, rec.linkedVertexSource)
                && Objects.equals(fragmentSource, rec.linkedFragmentSource)
                && Objects.equals(geometrySource, rec.linkedGeometrySource)
                && Objects.equals(computeSource, rec.linkedComputeSource)) {
            rec.linked = true;
            var samplers = rec.compiled.samplers();
            for (int i = 0; i < rec.samplerUnits.length && i < samplers.size(); i++) {
                rec.samplerUnits[i] = samplers.get(i).initialUnit();
            }
            rec.attribLocations.clear();
            for (org.soutalab.facet.vulkan.shader.ModGlslTranslator.Attribute attribute
                    : rec.compiled.attributes()) {
                Integer override = rec.preLinkAttribLocations.get(attribute.name());
                rec.attribLocations.put(attribute.name(),
                        override != null ? override : attribute.location());
            }
            if (rec.uniformBlock != null) {
                for (int i = 0, n = rec.uniformBlock.capacity(); i < n; i++) {
                    rec.uniformBlock.put(i, (byte) 0);
                }
            }
            rec.uniformsDirty = true;
            return;
        }
        DirectGlShaderCompiler.CompiledProgram compiled;
        if (unsupportedStage != 0) {
            compiled = DirectGlShaderCompiler.refuse(UNSUPPORTED_STAGE,
                    "shader stage 0x" + Integer.toHexString(unsupportedStage));
        } else if (computeSource != null && geometrySource != null) {
            // GL links a compute stage alone or a graphics chain, never both:
            // the geometry stage belongs to the graphics chain, so the mix is
            // the unsupported-stage refusal, not a silent pick of one side.
            compiled = DirectGlShaderCompiler.refuse(UNSUPPORTED_STAGE,
                    "a program cannot link a compute stage and a geometry stage");
        } else if (computeSource != null) {
            compiled = DirectGlShaderCompiler.compileCompute(computeSource);
        } else {
            compiled = DirectGlShaderCompiler.compileProgram(vertexSource, fragmentSource, geometrySource);
        }
        if (compiled.ok() && this.shell.sink() != null) {
            long created = 0L;
            try {
                created = createSinkProgram(compiled);
                if (created == 0) throw new IllegalStateException("invalid converter program handle");
                this.shell.sink().shaderOps().registerProgramAttribs(created, attribDescs(compiled));
                this.shell.sink().shaderOps().registerProgramResources(created, compiled.samplers().size(), compiled.fragmentOutputs());
                this.shell.sink().shaderOps().registerProgramSamplers(created, samplerDimsOf(compiled));
                this.shell.sink().shaderOps().registerProgramBlocks(created, blockDescs(compiled));
                // The newcomer is fully registered: it takes the seat, and the
                // previous link's sink program is retired. A relink replaces
                // the old program - leaving its handle behind orphans its
                // shader modules in the sink until shutdown, one orphaned
                // program per relink.
                long replaced = rec.sinkHandle;
                long replacedAlt = rec.altSinkHandle;
                rec.sinkHandle = created;
                rec.altSinkHandle = 0L;
                rec.altCompileFailed = false;
                created = 0L;
                if (replaced != 0L) {
                    try {
                        this.shell.sink().shaderOps().destroyProgram(replaced);
                    } catch (RuntimeException | LinkageError ignored) {
                        // Retiring the replaced program must not fail a link
                        // that already succeeded; the sink's shutdown sweep
                        // still owns whatever it could not retire here.
                    }
                }
                if (replacedAlt != 0L) {
                    try {
                        this.shell.sink().shaderOps().destroyProgram(replacedAlt);
                    } catch (RuntimeException | LinkageError ignored) {
                        // Same retirement rule as the primary handle above.
                    }
                }
            } catch (RuntimeException | LinkageError failure) {
                // The link failed after the sink program was created: destroy
                // the half-registered newcomer and keep the previous link's
                // handle, so a failed relink neither orphans the new program
                // nor loses the old one.
                if (created != 0L && created != rec.sinkHandle) {
                    try {
                        this.shell.sink().shaderOps().destroyProgram(created);
                    } catch (RuntimeException | LinkageError ignored) {
                        // The refusal below is the reportable outcome; a sink
                        // that also fails the destroy must not mask it.
                    }
                }
                compiled = DirectGlShaderCompiler.refuse(PIPELINE_FAILED, failure.toString());
            }
        }
        rec.compiled = compiled;
        if (compiled.ok()) {
            rec.linkedZeroToOne = linkZeroToOne;
            rec.linkedVertexSource = vertexSource;
            rec.linkedFragmentSource = fragmentSource;
            rec.linkedGeometrySource = geometrySource;
            rec.linkedComputeSource = computeSource;
            rec.altCompileFailed = false;
        }
        if (compiled.ok()) {
            rec.linked = true;
            rec.uniformLocations.clear();
            rec.attribLocations.clear();
            for (int i = 0; i < compiled.uniforms().size(); i++) {
                rec.uniformLocations.put(compiled.uniforms().get(i).name(), i);
            }
            rec.samplerUnits = new int[compiled.samplers().size()];
            for (int i = 0; i < rec.samplerUnits.length; i++) {
                var sampler = compiled.samplers().get(i);
                rec.samplerUnits[i] = sampler.initialUnit();
                rec.uniformLocations.put(sampler.name(), compiled.uniforms().size() + i);
            }
            fillSamplerTables(rec, compiled);
            if (GlProbeSamplerResolveLog.enabled() && compiled.samplers().size() == 2) {
                StringBuilder sb = new StringBuilder("[Facet] FACET_PROGRAM_UNIFORMS");
                for (var u : compiled.uniforms()) {
                    sb.append(' ').append(u.name()).append('@').append(u.offset())
                            .append('/').append(u.size());
                }
                for (var s : compiled.samplers()) {
                    sb.append(" sampler:").append(s.name()).append('@').append(s.binding())
                            .append("/su").append(s.initialUnit());
                }
                System.out.println(sb);
            }
            rec.gllessHashLocations.clear();
            for (Map.Entry<String, Integer> entry : rec.uniformLocations.entrySet()) {
                // Two names can share a hash; the first name in the canonical table keeps it.
                // The GL-less query path (FacetGllessHint.glUniformLocation(int, long)) answers
                // canonical indices directly for a linked program's live members, so colliding
                // names never resolve through here; this table is the defensive fallback for
                // writes that still arrive addressed by a bare name hash (R-169).
                rec.gllessHashLocations.putIfAbsent(
                        org.soutalab.facet.glcompat.GllessLocationHash.hash(entry.getKey()), entry.getValue());
            }
            for (org.soutalab.facet.vulkan.shader.ModGlslTranslator.Attribute attribute
                    : compiled.attributes()) {
                Integer override = rec.preLinkAttribLocations.get(attribute.name());
                rec.attribLocations.put(attribute.name(),
                        override != null ? override : attribute.location());
            }
            int blockSize = Math.max(16, compiled.uniformBlockSize());
            rec.uniformBlock = ByteBuffer.allocateDirect(blockSize).order(ByteOrder.nativeOrder());
            rec.uniformsDirty = true;
        } else {
            rec.failed = true;
            rec.infoLog = compiled.failure() == null ? "link failed" : compiled.failure();
        }
    }

    private static DirectGlVulkanSink.AttribDesc[] attribDescs(
            DirectGlShaderCompiler.CompiledProgram compiled) {
        var attributes = compiled.attributes();
        DirectGlVulkanSink.AttribDesc[] out = new DirectGlVulkanSink.AttribDesc[attributes.size()];
        for (int i = 0; i < attributes.size(); i++) {
            var attribute = attributes.get(i);
            out[i] = new DirectGlVulkanSink.AttribDesc(attribute.location(),
                    vkFormatFor(attribute.type()));
        }
        return out;
    }

    /**
     * The compiled program's block table in the sink's descriptor vocabulary, in table
     * order: the translator's resolved (set, binding) seats and storage kinds, carried
     * verbatim - the sink plans its per-program layout from exactly this table.
     */
    static DirectGlVulkanSink.BlockDesc[] blockDescs(
            DirectGlShaderCompiler.CompiledProgram compiled) {
        var blocks = compiled.blocks();
        DirectGlVulkanSink.BlockDesc[] out = new DirectGlVulkanSink.BlockDesc[blocks.size()];
        for (int i = 0; i < blocks.size(); i++) {
            var block = blocks.get(i);
            out[i] = new DirectGlVulkanSink.BlockDesc(block.name(),
                    "buffer".equals(block.storage()), block.set(), block.binding());
        }
        return out;
    }

    /** GLSL attribute type -> Vulkan format (the converter's canonical vertex packing). */
    static int vkFormatFor(String glslType) {
        return switch (glslType) {
            case "float" -> org.lwjgl.vulkan.VK10.VK_FORMAT_R32_SFLOAT;
            case "vec2" -> org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32_SFLOAT;
            case "vec3" -> org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32B32_SFLOAT;
            case "vec4" -> org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32B32A32_SFLOAT;
            case "int" -> org.lwjgl.vulkan.VK10.VK_FORMAT_R32_SINT;
            case "ivec2" -> org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32_SINT;
            case "ivec3" -> org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32B32_SINT;
            case "ivec4" -> org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32B32A32_SINT;
            case "uint" -> org.lwjgl.vulkan.VK10.VK_FORMAT_R32_UINT;
            case "uvec2" -> org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32_UINT;
            case "uvec3" -> org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32B32_UINT;
            case "uvec4" -> org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32B32A32_UINT;
            default -> org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32B32A32_SFLOAT;
        };
    }

    static int componentCount(String glslType) {
        return switch (glslType) {
            case "float", "int", "uint" -> 1;
            case "vec2", "ivec2", "uvec2" -> 2;
            case "vec3", "ivec3", "uvec3" -> 3;
            default -> 4;
        };
    }

    public void validateProgram(int program) {
        DirectGlRecords.Program rec = this.programs.get(program);
        if (rec == null) {
            return;
        }
        // The converter's link is the validation this layer can honestly run: it compiled
        // and SPIR-V-linked every stage and created the sink program, which covers the
        // static half of what glValidateProgram checks. The state-dependent half (sampler
        // completeness against the currently bound textures) is resolved by the converter
        // at draw time with its own defaults, so a successfully linked program validates
        // and an unlinked one fails. On failure the info log carries the reason, as GL
        // puts the validation log in the program's info log; a failed link's log is
        // already that reason, so it is only filled in when it is empty.
        rec.validateStatus = rec.linked ? 1 : 0;
        if (!rec.linked && rec.infoLog.isEmpty()) {
            rec.infoLog = "validation failed: program has not been linked successfully";
        }
    }

    public void programParameteri(int program, int pname, int value) {
    }

    /**
     * Program binaries are not served: {@code supportsProgramBinary()} answers
     * false, so a guest that checks first never lands here, and the internal
     * cache is gated on the same answer. A guest that calls anyway gets GL's
     * failed-load outcome - LINK_STATUS false with the reason in the info log,
     * which is what its fallback path reads - counted in the refusal census
     * instead of the old empty body, which left a stale linked state standing
     * and the loss invisible (q-1246).
     */
    public void programBinary(int program, int binaryFormat, ByteBuffer binary) {
        DirectGlRefusalCensus.note(UNSUPPORTED_FEATURE,
                "programBinary refused (program binaries unsupported)");
        DirectGlRecords.Program rec = this.programs.get(program);
        if (rec != null) {
            rec.linked = false;
            rec.failed = true;
            rec.validateStatus = -1;
            rec.infoLog = "program binary load failed: program binaries are not supported";
        }
    }

    /** The retrieval twin of {@link #programBinary}: length 0, counted. */
    public void getProgramBinary(int program, IntBuffer length, IntBuffer binaryFormat,
                                 ByteBuffer binary) {
        DirectGlRefusalCensus.note(UNSUPPORTED_FEATURE,
                "getProgramBinary refused (program binaries unsupported)");
        if (length != null && length.remaining() > 0) {
            length.put(length.position(), 0);
        }
    }

    /** Converter-internal bind: moves only the program draws resolve against. */
    public void useProgram(int program) {
        this.currentProgram = program;
    }

    /**
     * The guest's own {@code glUseProgram}: moves the converter's current program and the
     * guest selection together. Only the guest entry ({@code GLSMPrograms.glUseProgram})
     * calls this; the converter's internal binds go through {@link #useProgram}.
     */
    public void useGuestProgram(int program) {
        this.currentProgram = program;
        this.guestProgram = program;
    }

    /**
     * Records the guest's selection without moving the converter's current program: the
     * guest's {@code glUseProgram(0)} under FFP emulation, where the emulation's generated
     * program is what stays bound internally while the guest's selection is the fixed
     * pipeline.
     */
    public void setGuestProgram(int program) {
        this.guestProgram = program;
    }

    public String getProgramInfoLog(int program, int maxLength) {
        DirectGlRecords.Program rec = this.programs.get(program);
        return rec == null ? "" : rec.infoLog;
    }

    public String getProgramInfoLog(int program) {
        return getProgramInfoLog(program, 8192);
    }

    public void getProgramInfoLog(int program, IntBuffer length, ByteBuffer infoLog) {
        writeInfoLog(getProgramInfoLog(program, 8192), length, infoLog);
    }

    public void getProgramInfoLog(int program, int[] length, ByteBuffer infoLog) {
        String log = getProgramInfoLog(program, 8192);
        if (length != null && length.length > 0) {
            length[0] = log.length();
        }
        writeBytes(log, infoLog);
    }

    public int getProgrami(int program, int pname) {
        DirectGlRecords.Program rec = this.programs.get(program);
        if (rec == null) {
            return 0;
        }
        return switch (pname) {
            case GL_LINK_STATUS -> rec.linked ? 1 : 0;
            // A program nobody validated yet answers from its link truth: that is what
            // the recorded validation will say (validateProgram derives it from the
            // link), and it keeps this path in agreement with the capture entry's
            // fallback, which answers 1 for an id with no record at all.
            case GL_VALIDATE_STATUS -> rec.validateStatus >= 0 ? rec.validateStatus : rec.linked ? 1 : 0;
            case GL_ACTIVE_UNIFORMS -> rec.compiled == null ? 0 : rec.compiled.uniforms().size();
            case GL_ACTIVE_ATTRIBUTES -> rec.compiled == null ? 0 : rec.compiled.attributes().size();
            // The max-length pnames answer from the same compiled tables the counts and
            // glGetActiveUniform/Attrib read, plus one for the NUL terminator GL counts in.
            // Until now they fell to the blanket 0, which callers read as "no name fits"
            // and sized their name buffers to nothing (S7 glGet inventory, 2026-12-09).
            case 0x8B87 -> rec.compiled == null ? 0 : longestUniformName(rec.compiled); // GL_ACTIVE_UNIFORM_MAX_LENGTH
            case 0x8B8A -> rec.compiled == null ? 0 : longestAttributeName(rec.compiled); // GL_ACTIVE_ATTRIBUTE_MAX_LENGTH
            case GL_INFO_LOG_LENGTH -> rec.infoLog.length();
            case GL_ATTACHED_SHADERS -> rec.attachedShaders.size();
            default -> 0;
        };
    }

    public void getProgramiv(int program, int pname, IntBuffer params) {
        if (params.hasRemaining()) {
            params.put(params.position(), getProgrami(program, pname));
        }
    }

    /** Longest active-uniform name in the compiled table, counting the NUL terminator GL includes. */
    private static int longestUniformName(DirectGlShaderCompiler.CompiledProgram compiled) {
        int longest = 0;
        for (var uniform : compiled.uniforms()) {
            longest = Math.max(longest, uniform.name().length());
        }
        return longest == 0 ? 0 : longest + 1;
    }

    /** Longest active-attribute name in the compiled table, counting the NUL terminator GL includes. */
    private static int longestAttributeName(DirectGlShaderCompiler.CompiledProgram compiled) {
        int longest = 0;
        for (var attribute : compiled.attributes()) {
            longest = Math.max(longest, attribute.name().length());
        }
        return longest == 0 ? 0 : longest + 1;
    }

    public void bindAttribLocation(int program, int index, CharSequence name) {
        // Convergence guard for the routes that bypass the GLSM seat:
        // an index outside the advertised GL_MAX_VERTEX_ATTRIBS (16)
        // is GL_INVALID_VALUE and stores no pre-link binding.
        if (index < 0 || index >= 16) {
            this.shell.stateTracker.recordError(0x0501); // GL_INVALID_VALUE
            return;
        }
        DirectGlRecords.Program rec = this.programs.get(program);
        if (rec != null) {
            rec.preLinkAttribLocations.put(name.toString(), index);
        }
    }

    public void bindFragDataLocation(int program, int colorNumber, CharSequence name) {
        // Same convergence guard against the advertised
        // GL_MAX_DRAW_BUFFERS (8); the store itself stays empty.
        if (colorNumber < 0 || colorNumber >= 8) {
            this.shell.stateTracker.recordError(0x0501); // GL_INVALID_VALUE
        }
    }

    public int getAttribLocation(int program, CharSequence name) {
        DirectGlRecords.Program rec = this.programs.get(program);
        if (rec == null) {
            return -1;
        }
        return rec.attribLocations.getOrDefault(name.toString(), -1);
    }

    public int getAttribLocation(int program, ByteBuffer name) {
        return getAttribLocation(program, readName(name));
    }

    public int getUniformLocation(int program, CharSequence name) {
        DirectGlRecords.Program rec = this.programs.get(program);
        if (rec == null) {
            return -1;
        }
        String key = name.toString();
        Integer location = rec.uniformLocations.get(key);
        if (location == null && key.endsWith("[0]")) {
            location = rec.uniformLocations.get(key.substring(0, key.length() - 3));
        }
        return location == null ? -1 : location;
    }

    public int getUniformLocation(int program, ByteBuffer name) {
        return getUniformLocation(program, readName(name));
    }

    private static String readName(ByteBuffer buffer) {
        if (buffer == null) {
            return "";
        }
        ByteBuffer view = buffer.duplicate();
        StringBuilder out = new StringBuilder();
        while (view.hasRemaining()) {
            byte b = view.get();
            if (b == 0) {
                break;
            }
            out.append((char) b);
        }
        return out.toString();
    }

    public String getActiveUniform(int program, int index, int maxLength, IntBuffer sizeType) {
        DirectGlRecords.Program rec = this.programs.get(program);
        if (rec == null || rec.compiled == null || index >= rec.compiled.uniforms().size()) {
            return "";
        }
        var uniform = rec.compiled.uniforms().get(index);
        if (sizeType != null) {
            if (sizeType.hasRemaining()) {
                sizeType.put(sizeType.position(), Math.max(1, uniform.arrayLength()));
            }
            if (sizeType.remaining() > 1) {
                sizeType.put(sizeType.position() + 1, glTypeFor(uniform.type()));
            }
        }
        return uniform.name();
    }

    public void getActiveUniform(int program, int index, IntBuffer length, IntBuffer size,
                                 IntBuffer type, ByteBuffer name) {
        String found = activeName(program, index, true, size, type);
        if (length != null && length.hasRemaining()) {
            length.put(length.position(), found.length());
        }
        writeBytes(found, name);
    }

    public void getActiveUniform(int program, int index, int[] length, int[] size, int[] type,
                                 ByteBuffer name) {
        DirectGlRecords.Program rec = this.programs.get(program);
        String found = "";
        if (rec != null && rec.compiled != null && index < rec.compiled.uniforms().size()) {
            var uniform = rec.compiled.uniforms().get(index);
            found = uniform.name();
            if (size != null && size.length > 0) {
                size[0] = Math.max(1, uniform.arrayLength());
            }
            if (type != null && type.length > 0) {
                type[0] = glTypeFor(uniform.type());
            }
        }
        if (length != null && length.length > 0) {
            length[0] = found.length();
        }
        writeBytes(found, name);
    }

    public void getActiveAttrib(int program, int index, IntBuffer length, IntBuffer size,
                                IntBuffer type, ByteBuffer name) {
        String found = activeName(program, index, false, size, type);
        if (length != null && length.hasRemaining()) {
            length.put(length.position(), found.length());
        }
        writeBytes(found, name);
    }

    public String getActiveAttrib(int program, int index, int maxLength, IntBuffer sizeType) {
        DirectGlRecords.Program rec = this.programs.get(program);
        if (rec == null || rec.compiled == null || index >= rec.compiled.attributes().size()) {
            return "";
        }
        var attribute = rec.compiled.attributes().get(index);
        if (sizeType != null) {
            if (sizeType.hasRemaining()) {
                sizeType.put(sizeType.position(), 1);
            }
            if (sizeType.remaining() > 1) {
                sizeType.put(sizeType.position() + 1, glTypeFor(attribute.type()));
            }
        }
        return attribute.name();
    }

    public void getActiveAttrib(int program, int index, int[] length, int[] size, int[] type,
                                ByteBuffer name) {
        DirectGlRecords.Program rec = this.programs.get(program);
        String found = "";
        if (rec != null && rec.compiled != null && index < rec.compiled.attributes().size()) {
            var attribute = rec.compiled.attributes().get(index);
            found = attribute.name();
            if (size != null && size.length > 0) {
                size[0] = 1;
            }
            if (type != null && type.length > 0) {
                type[0] = glTypeFor(attribute.type());
            }
        }
        if (length != null && length.length > 0) {
            length[0] = found.length();
        }
        writeBytes(found, name);
    }

    private String activeName(int program, int index, boolean uniform, IntBuffer size, IntBuffer type) {
        DirectGlRecords.Program rec = this.programs.get(program);
        if (rec == null || rec.compiled == null) {
            return "";
        }
        if (uniform) {
            if (index >= rec.compiled.uniforms().size()) {
                return "";
            }
            var member = rec.compiled.uniforms().get(index);
            if (size != null && size.hasRemaining()) {
                size.put(size.position(), Math.max(1, member.arrayLength()));
            }
            if (type != null && type.hasRemaining()) {
                type.put(type.position(), glTypeFor(member.type()));
            }
            return member.name();
        }
        if (index >= rec.compiled.attributes().size()) {
            return "";
        }
        var attribute = rec.compiled.attributes().get(index);
        if (size != null && size.hasRemaining()) {
            size.put(size.position(), 1);
        }
        if (type != null && type.hasRemaining()) {
            type.put(type.position(), glTypeFor(attribute.type()));
        }
        return attribute.name();
    }

    static int glTypeFor(String glslType) {
        return switch (glslType) {
            case "float" -> 0x1406;
            case "vec2" -> 0x8B50;
            case "vec3" -> 0x8B51;
            case "vec4" -> 0x8B52;
            case "int" -> 0x1404;
            case "ivec2" -> 0x8B53;
            case "ivec3" -> 0x8B54;
            case "ivec4" -> 0x8B55;
            case "uint" -> 0x1405;
            case "uvec2" -> 0x8DC6;
            case "uvec3" -> 0x8DC7;
            case "uvec4" -> 0x8DC8;
            case "bool" -> 0x8B56;
            case "mat3" -> 0x8B5B;
            case "mat4" -> 0x8B5C;
            case "sampler2D" -> 0x8B5E;
            case "samplerCube" -> 0x8B60;
            case "sampler1D" -> 0x8B5D;
            case "sampler3D" -> 0x8B5F;
            case "sampler1DShadow" -> 0x8B61;
            case "sampler2DShadow" -> 0x8B62;
            case "isampler1D" -> 0x8DC9;
            case "isampler2D" -> 0x8DCA;
            case "isampler3D" -> 0x8DCB;
            case "usampler1D" -> 0x8DD1;
            case "usampler2D" -> 0x8DD2;
            case "usampler3D" -> 0x8DD3;
            default -> 0x1406;
        };
    }

    /** A sampler type's base name: an array declaration's {@code [n]} suffix stripped. */
    private static String baseSamplerType(String glslType) {
        int bracket = glslType.indexOf('[');
        return bracket < 0 ? glslType : glslType.substring(0, bracket);
    }

    /**
     * The GL texture target a sampler type binds against, or 0 when the type has no
     * sampled-image target of its own (cube samplers and non-sampler types): the draw
     * path resolves each sampler's texture under its own target, so a sampler1D reads
     * the GL_TEXTURE_1D binding instead of falling into the 2D slot (R-355).
     */
    static int samplerTargetFor(String glslType) {
        return switch (baseSamplerType(glslType)) {
            case "sampler1D", "isampler1D", "usampler1D", "sampler1DShadow" -> GL_TEXTURE_1D;
            case "sampler2D", "isampler2D", "usampler2D", "sampler2DShadow" -> GL_TEXTURE_2D;
            case "sampler3D", "isampler3D", "usampler3D" -> GL_TEXTURE_3D;
            default -> 0;
        };
    }

    /**
     * The sampled-image dimension a sampler type declares, or null when it declares
     * none the sink's guard knows: computed beside {@link #samplerTargetFor} at link
     * time and handed to the sink once, so neither the draw path nor the sink ever
     * re-derives a dimension from a GLSL type string.
     */
    static TextureDim samplerDimFor(String glslType) {
        return switch (baseSamplerType(glslType)) {
            case "sampler1D", "isampler1D", "usampler1D", "sampler1DShadow" ->
                    TextureDim.TEX_1D;
            case "sampler2D", "isampler2D", "usampler2D", "sampler2DShadow" ->
                    TextureDim.TEX_2D;
            case "sampler3D", "isampler3D", "usampler3D" ->
                    TextureDim.TEX_3D;
            default -> null;
        };
    }

    /** A compiled program's per-sampler GL binding targets, in binding order. */
    static int[] samplerTargetsOf(DirectGlShaderCompiler.CompiledProgram compiled) {
        int count = compiled.samplers().size();
        int[] targets = new int[count];
        for (int i = 0; i < count; i++) {
            targets[i] = samplerTargetFor(compiled.samplers().get(i).type());
        }
        return targets;
    }

    /** A compiled program's per-sampler declared dimensions, in binding order. */
    static TextureDim[] samplerDimsOf(DirectGlShaderCompiler.CompiledProgram compiled) {
        int count = compiled.samplers().size();
        TextureDim[] dims = new TextureDim[count];
        for (int i = 0; i < count; i++) {
            dims[i] = samplerDimFor(compiled.samplers().get(i).type());
        }
        return dims;
    }

    /** Fills a linked program's per-sampler target/dimension tables from its compiled table. */
    private static void fillSamplerTables(DirectGlRecords.Program rec,
                                          DirectGlShaderCompiler.CompiledProgram compiled) {
        rec.samplerTargets = samplerTargetsOf(compiled);
        rec.samplerDims = samplerDimsOf(compiled);
    }

    /**
     * The index of a named uniform block in the program's own block table: the translator's
     * table (CompiledProgram.blocks) filtered to uniform storage, in declaration order - the
     * index space glUniformBlockBinding and glBindBufferBase speak. A program whose table
     * holds no uniform blocks at all keeps the historical answer 0 for any name (the stub this
     * replaces answered 0 unconditionally, and callers written against it bind their one
     * implicit block at the returned index); a program WITH blocks answers -1 for a name it
     * does not declare, GL's INVALID_INDEX, rather than silently aliasing another block.
     */
    public int getUniformBlockIndex(int program, CharSequence name) {
        DirectGlRecords.Program rec = this.programs.get(program);
        if (rec == null || !rec.linked) {
            return -1;
        }
        if (rec.compiled == null || rec.compiled.blocks() == null) {
            return 0;
        }
        int index = 0;
        boolean anyUniformBlock = false;
        for (org.soutalab.facet.vulkan.shader.ModGlslTranslator.BlockBinding block : rec.compiled.blocks()) {
            if (!"uniform".equals(block.storage())) {
                continue;
            }
            anyUniformBlock = true;
            if (block.name().contentEquals(name)) {
                return index;
            }
            index++;
        }
        return anyUniformBlock ? -1 : 0;
    }

    public int getUniformBlockIndex(int program, ByteBuffer name) {
        return getUniformBlockIndex(program, readName(name));
    }

    public void uniformBlockBinding(int program, int blockIndex, int binding) {
        DirectGlRecords.Program rec = this.programs.get(program);
        if (rec != null) {
            rec.uniformBlockBindingPoint = binding;
            rec.uniformBlockBindingPoints.put(blockIndex, binding);
        }
    }

    // -- uniform setters: values land in the program's packed block at member offsets ----------------

    /**
     * {@return the canonical location a write speaks}: a location inside the program's canonical
     * range (uniforms, then samplers - the link-time numbering {@link #getUniformLocation}
     * answers) speaks for itself. Anything else is tried as the GL-less name hash: the GL-less
     * query ({@code FacetGllessHint.glUniformLocation(int, long)}) answers canonical indices
     * directly for a linked program's live members, so this reading is now only the defensive
     * fallback for a write that still arrives addressed by a bare hash - without it such a write
     * missed every member and was silently dropped (or, when the hash happened to fall inside
     * the canonical range, landed on the wrong uniform - the two readings of a small value
     * cannot be told apart, and the canonical reading wins because name-based callers depend
     * on it). -1 when neither reading names a member.
     */
    private int resolveLocation(DirectGlRecords.Program rec, int location) {
        if (location < 0) {
            return -1;
        }
        int canonicalCount = rec.compiled.uniforms().size() + rec.compiled.samplers().size();
        if (location < canonicalCount) {
            return location;
        }
        // The primitive map's default return value is -1, so an absent hash
        // answers -1 directly (a stored canonical location 0 stays 0).
        return rec.gllessHashLocations.get(location);
    }

    private org.soutalab.facet.vulkan.shader.ModGlslTranslator.UniformMember memberOf(int location) {
        return memberOf(this.programs.get(this.currentProgram), location);
    }

    private org.soutalab.facet.vulkan.shader.ModGlslTranslator.UniformMember memberOf(
            DirectGlRecords.Program rec, int location) {
        if (rec == null || rec.compiled == null) {
            return null;
        }
        int resolved = resolveLocation(rec, location);
        if (resolved < 0 || resolved >= rec.compiled.uniforms().size()) {
            return null;
        }
        return rec.compiled.uniforms().get(resolved);
    }

    private ByteBuffer blockOf(int location) {
        DirectGlRecords.Program rec = this.programs.get(this.currentProgram);
        return rec == null ? null : rec.uniformBlock;
    }

    private void markUniformsDirty() {
        markUniformsDirty(this.programs.get(this.currentProgram));
    }

    private void markUniformsDirty(DirectGlRecords.Program rec) {
        if (rec != null) {
            rec.uniformsDirty = true;
        }
    }

    /**
     * The scalar/vector component count of one array element of {@code type}, for the
     * types the bulk writers carry; 0 for anything else (matrices have their own writer,
     * {@link #putMatrix}, and double-precision values arrive one scalar at a time).
     */
    private static int elementComponents(String type) {
        return switch (type) {
            case "float", "int", "uint", "bool" -> 1;
            case "vec2", "ivec2", "uvec2", "bvec2" -> 2;
            case "vec3", "ivec3", "uvec3", "bvec3" -> 3;
            case "vec4", "ivec4", "uvec4", "bvec4" -> 4;
            default -> 0;
        };
    }

    /**
     * The byte offset of value {@code i} of a bulk write to {@code member}. A plain
     * member's values sit contiguously, but an array member's elements sit at the
     * member's std140 element stride (its reported size divided by its length: a
     * {@code vec3[3]} occupies 16 bytes per element, not 12), while the guest's buffer
     * packs the elements tight - so a bulk write that walked the block contiguously
     * seated elements 1..n-1 inside the previous element's padding and never reached
     * the later elements' slots at all.
     */
    private static int bulkOffset(
            org.soutalab.facet.vulkan.shader.ModGlslTranslator.UniformMember member, int i) {
        int components = elementComponents(member.type());
        if (components == 0 || member.arrayLength() <= 1) {
            return member.offset() + i * 4;
        }
        int stride = member.size() / member.arrayLength();
        return member.offset() + (i / components) * stride + (i % components) * 4;
    }

    /** How many values a bulk transfer may move for {@code member} (an array member caps at its own length). */
    private static int bulkCount(
            org.soutalab.facet.vulkan.shader.ModGlslTranslator.UniformMember member, int available) {
        int components = elementComponents(member.type());
        if (components == 0 || member.arrayLength() <= 1) {
            return available;
        }
        return Math.min(available, components * member.arrayLength());
    }

    private void putFloats(int location, float[] values) {
        putFloats(this.programs.get(this.currentProgram), location, values);
    }

    static float[] fillScalarFloatScratch(float[] scratch, float v0, float v1, float v2, float v3) {
        scratch[0] = v0;
        scratch[1] = v1;
        scratch[2] = v2;
        scratch[3] = v3;
        return scratch;
    }

    static int[] fillScalarIntScratch(int[] scratch, int v0, int v1, int v2, int v3) {
        scratch[0] = v0;
        scratch[1] = v1;
        scratch[2] = v2;
        scratch[3] = v3;
        return scratch;
    }

    private void putFloats(DirectGlRecords.Program rec, int location, float[] values) {
        putFloats(rec, location, values, values.length);
    }

    private void putFloats(DirectGlRecords.Program rec, int location, float[] values, int valueCount) {
        var member = memberOf(rec, location);
        ByteBuffer block = rec == null ? null : rec.uniformBlock;
        if (member == null || block == null) {
            return;
        }
        int count = bulkCount(member, valueCount);
        for (int i = 0; i < count; i++) {
            int offset = bulkOffset(member, i);
            if (offset + 4 <= block.capacity()) {
                block.putFloat(offset, values[i]);
            }
        }
        markUniformsDirty(rec);
    }

    private void putInts(int location, int[] values) {
        putInts(this.programs.get(this.currentProgram), location, values);
    }

    private void putInts(DirectGlRecords.Program rec, int location, int[] values) {
        putInts(rec, location, values, values.length);
    }

    private void putInts(DirectGlRecords.Program rec, int location, int[] values, int valueCount) {
        var member = memberOf(rec, location);
        ByteBuffer block = rec == null ? null : rec.uniformBlock;
        if (member == null || block == null) {
            return;
        }
        int count = bulkCount(member, valueCount);
        for (int i = 0; i < count; i++) {
            int offset = bulkOffset(member, i);
            if (offset + 4 <= block.capacity()) {
                block.putInt(offset, values[i]);
            }
        }
        markUniformsDirty(rec);
    }

    public void uniform1f(int location, float v0) {
        putFloats(this.programs.get(this.currentProgram), location, fillScalarFloatScratch(this.scalarFloatScratch, v0, 0.0f, 0.0f, 0.0f), 1);
    }

    public void uniform1d(int location, double v0) {
        putFloats(this.programs.get(this.currentProgram), location, fillScalarFloatScratch(this.scalarFloatScratch, (float) v0, 0.0f, 0.0f, 0.0f), 1);
    }

    public void uniform1i(int location, int v0) {
        putSamplerOrInts(this.programs.get(this.currentProgram), location, fillScalarIntScratch(this.scalarIntScratch, v0, 0, 0, 0), 1);
    }

    /** A 1i/1iv write: a sampler location seats texture units, anything else is a plain int write. */
    private void putSamplerOrInts(DirectGlRecords.Program program, int location, int[] values) {
        putSamplerOrInts(program, location, values, values.length);
    }

    private void putSamplerOrInts(DirectGlRecords.Program program, int location, int[] values, int valueCount) {
        if (program != null && program.compiled != null) {
            int sampler = resolveLocation(program, location) - program.compiled.uniforms().size();
            if (sampler >= 0 && sampler < program.samplerUnits.length) {
                int count = Math.min(valueCount, program.samplerUnits.length - sampler);
                for (int i = 0; i < count; i++) {
                    program.samplerUnits[sampler + i] = values[i];
                }
                return;
            }
        }
        putInts(program, location, values, valueCount);
    }

    public void uniform1ui(int location, int v0) {
        putInts(this.programs.get(this.currentProgram), location, fillScalarIntScratch(this.scalarIntScratch, v0, 0, 0, 0), 1);
    }

    public void uniform2f(int location, float v0, float v1) {
        putFloats(this.programs.get(this.currentProgram), location, fillScalarFloatScratch(this.scalarFloatScratch, v0, v1, 0.0f, 0.0f), 2);
    }

    public void uniform2i(int location, int v0, int v1) {
        putInts(this.programs.get(this.currentProgram), location, fillScalarIntScratch(this.scalarIntScratch, v0, v1, 0, 0), 2);
    }

    public void uniform2ui(int location, int v0, int v1) {
        putInts(this.programs.get(this.currentProgram), location, fillScalarIntScratch(this.scalarIntScratch, v0, v1, 0, 0), 2);
    }

    public void uniform3f(int location, float v0, float v1, float v2) {
        putFloats(this.programs.get(this.currentProgram), location, fillScalarFloatScratch(this.scalarFloatScratch, v0, v1, v2, 0.0f), 3);
    }

    public void uniform3i(int location, int v0, int v1, int v2) {
        putInts(this.programs.get(this.currentProgram), location, fillScalarIntScratch(this.scalarIntScratch, v0, v1, v2, 0), 3);
    }

    public void uniform3ui(int location, int v0, int v1, int v2) {
        putInts(this.programs.get(this.currentProgram), location, fillScalarIntScratch(this.scalarIntScratch, v0, v1, v2, 0), 3);
    }

    public void uniform4f(int location, float v0, float v1, float v2, float v3) {
        putFloats(this.programs.get(this.currentProgram), location, fillScalarFloatScratch(this.scalarFloatScratch, v0, v1, v2, v3), 4);
    }

    public void uniform4i(int location, int v0, int v1, int v2, int v3) {
        putInts(this.programs.get(this.currentProgram), location, fillScalarIntScratch(this.scalarIntScratch, v0, v1, v2, v3), 4);
    }

    public void uniform4ui(int location, int v0, int v1, int v2, int v3) {
        putInts(this.programs.get(this.currentProgram), location, fillScalarIntScratch(this.scalarIntScratch, v0, v1, v2, v3), 4);
    }

    public void uniform1fv(int location, FloatBuffer values) {
        int count = readFloatsIntoScratch(values, 1);
        putFloats(this.programs.get(this.currentProgram), location, this.bufferFloatScratch, count);
    }

    public void uniform1fv(int location, float[] values) {
        putFloats(location, values);
    }

    public void uniform1iv(int location, IntBuffer value) {
        int count = readIntsIntoScratch(value, 1);
        putSamplerOrInts(this.programs.get(this.currentProgram), location, this.bufferIntScratch, count);
    }

    public void uniform2(int location, FloatBuffer value) {
        int count = readFloatsIntoScratch(value, 2);
        putFloats(this.programs.get(this.currentProgram), location, this.bufferFloatScratch, count);
    }

    public void uniform2iv(int location, IntBuffer value) {
        int count = readIntsIntoScratch(value, 2);
        putInts(this.programs.get(this.currentProgram), location, this.bufferIntScratch, count);
    }

    public void uniform3(int location, FloatBuffer value) {
        int count = readFloatsIntoScratch(value, 3);
        putFloats(this.programs.get(this.currentProgram), location, this.bufferFloatScratch, count);
    }

    public void uniform3fv(int location, float[] values) {
        putFloats(location, values);
    }

    public void uniform3iv(int location, IntBuffer value) {
        int count = readIntsIntoScratch(value, 3);
        putInts(this.programs.get(this.currentProgram), location, this.bufferIntScratch, count);
    }

    public void uniform4(int location, FloatBuffer value) {
        int count = readFloatsIntoScratch(value, 4);
        putFloats(this.programs.get(this.currentProgram), location, this.bufferFloatScratch, count);
    }

    public void uniform4fv(int location, float[] values) {
        putFloats(location, values);
    }

    public void uniform4iv(int location, IntBuffer value) {
        int count = readIntsIntoScratch(value, 4);
        putInts(this.programs.get(this.currentProgram), location, this.bufferIntScratch, count);
    }

    public void uniformMatrix2(int location, boolean transpose, FloatBuffer matrices) {
        putMatrix(location, 2, transpose, matrices);
    }

    public void uniformMatrix3(int location, boolean transpose, FloatBuffer matrices) {
        putMatrix(location, 3, transpose, matrices);
    }

    public void uniformMatrix4(int location, boolean transpose, FloatBuffer matrices) {
        putMatrix(location, 4, transpose, matrices);
    }

    public void uniformMatrix3(int location, boolean transpose, float[] matrices) {
        putMatrix(location, 3, transpose, FloatBuffer.wrap(matrices));
    }

    public void uniformMatrix4(int location, boolean transpose, float[] matrices) {
        putMatrix(location, 4, transpose, FloatBuffer.wrap(matrices));
    }

    private void putMatrix(int location, int dimension, boolean transpose, FloatBuffer matrices) {
        // The classic glUniformMatrix*fv entry carries its count only in the buffer
        // length (the capture route sizes it count * dimension^2); deriving 1 here
        // dropped every matrix past the first of a matrix-array uniform. The member
        // cap in the writer below keeps a single-matrix member at one matrix even
        // when the caller's buffer happens to hold more.
        int count = matrices == null ? 0
                : Math.max(1, matrices.remaining() / (dimension * dimension));
        putMatrix(this.programs.get(this.currentProgram), location, dimension, dimension,
                transpose, matrices, count);
    }

    private void putMatrix(DirectGlRecords.Program rec, int location, int columns, int rows,
                           boolean transpose, FloatBuffer matrices, int matrixCount) {
        var member = memberOf(rec, location);
        ByteBuffer block = rec == null ? null : rec.uniformBlock;
        if (member == null || block == null || matrices == null || matrixCount <= 0) {
            return;
        }
        int count = columns * rows;
        int matricesToWrite = Math.min(matrixCount, matrices.remaining() / count);
        matricesToWrite = Math.min(matricesToWrite, Math.max(1, member.arrayLength()));
        if (matricesToWrite <= 0) {
            return;
        }
        // Absolute reads from the caller's position: the same values a duplicate's bulk
        // get copied out, without the per-call view and float[] (the FFP and compat
        // uniform uploaders hand one reused mat4 buffer here on every matrix change), and
        // the caller's position stays where it was, as with the duplicate.
        int base = matrices.position();
        int offset = member.offset();
        // The block layout is std140-style: each matrix column occupies a vec4 slot,
        // and an array of matrices strides by one whole matrix of column slots.
        for (int m = 0; m < matricesToWrite; m++) {
            for (int column = 0; column < columns; column++) {
                for (int row = 0; row < rows; row++) {
                    float value = transpose ? matrices.get(base + m * count + row * columns + column)
                            : matrices.get(base + m * count + column * rows + row);
                    int at = offset + (m * columns * 4 + column * 4 + row) * 4;
                    if (at + 4 <= block.capacity()) {
                        block.putFloat(at, value);
                    }
                }
            }
        }
        markUniformsDirty(rec);
    }

    // ---- DSA program-addressed uniforms (glProgramUniform*, e231) ----
    // The named program's own uniform block is written whether or not it is the
    // bound program; unrouted, these fell into the transformer's counted
    // fallback and the program kept its previous values (or defaults).

    public void programUniform1f(int program, int location, float v0) {
        putFloats(this.programs.get(program), location, fillScalarFloatScratch(this.scalarFloatScratch, v0, 0.0f, 0.0f, 0.0f), 1);
    }

    public void programUniform2f(int program, int location, float v0, float v1) {
        putFloats(this.programs.get(program), location, fillScalarFloatScratch(this.scalarFloatScratch, v0, v1, 0.0f, 0.0f), 2);
    }

    public void programUniform3f(int program, int location, float v0, float v1, float v2) {
        putFloats(this.programs.get(program), location, fillScalarFloatScratch(this.scalarFloatScratch, v0, v1, v2, 0.0f), 3);
    }

    public void programUniform4f(int program, int location, float v0, float v1, float v2, float v3) {
        putFloats(this.programs.get(program), location, fillScalarFloatScratch(this.scalarFloatScratch, v0, v1, v2, v3), 4);
    }

    public void programUniform1i(int program, int location, int v0) {
        putSamplerOrInts(this.programs.get(program), location, fillScalarIntScratch(this.scalarIntScratch, v0, 0, 0, 0), 1);
    }

    public void programUniform2i(int program, int location, int v0, int v1) {
        putInts(this.programs.get(program), location, fillScalarIntScratch(this.scalarIntScratch, v0, v1, 0, 0), 2);
    }

    public void programUniform3i(int program, int location, int v0, int v1, int v2) {
        putInts(this.programs.get(program), location, fillScalarIntScratch(this.scalarIntScratch, v0, v1, v2, 0), 3);
    }

    public void programUniform4i(int program, int location, int v0, int v1, int v2, int v3) {
        putInts(this.programs.get(program), location, fillScalarIntScratch(this.scalarIntScratch, v0, v1, v2, v3), 4);
    }

    public void programUniformFloatv(int program, int location, int count, int components,
                                     FloatBuffer values) {
        if (values == null || count <= 0) {
            return;
        }
        FloatBuffer view = values.duplicate();
        int flatCount = Math.min(view.remaining(), count * components);
        this.bulkFloatScratch = growBulkFloatScratch(this.bulkFloatScratch, flatCount);
        view.get(this.bulkFloatScratch, 0, flatCount);
        putFloats(this.programs.get(program), location, this.bulkFloatScratch, flatCount);
    }

    public void programUniformIntv(int program, int location, int count, int components,
                                   IntBuffer values) {
        if (values == null || count <= 0) {
            return;
        }
        IntBuffer view = values.duplicate();
        int flatCount = Math.min(view.remaining(), count * components);
        this.bulkIntScratch = growBulkIntScratch(this.bulkIntScratch, flatCount);
        view.get(this.bulkIntScratch, 0, flatCount);
        if (components == 1) {
            putSamplerOrInts(this.programs.get(program), location, this.bulkIntScratch, flatCount);
        } else {
            putInts(this.programs.get(program), location, this.bulkIntScratch, flatCount);
        }
    }

    public void programUniformMatrix(int program, int location, int columns, int rows,
                                     boolean transpose, FloatBuffer matrices, int count) {
        putMatrix(this.programs.get(program), location, columns, rows, transpose, matrices, count);
    }

    public void getUniformfv(int program, int location, FloatBuffer params) {
        DirectGlRecords.Program rec = this.programs.get(program);
        if (rec == null || rec.uniformBlock == null || rec.compiled == null || location < 0) {
            return;
        }
        int sampler = location - rec.compiled.uniforms().size();
        if (sampler >= 0) {
            if (sampler < rec.samplerUnits.length && params.hasRemaining()) {
                params.put(params.position(), rec.samplerUnits[sampler]);
            }
            return;
        }
        var member = rec.compiled.uniforms().get(location);
        FloatBuffer view = params.duplicate();
        int components = Math.min(view.remaining(),
                Math.max(1, bulkCount(member, member.size() / 4)));
        for (int i = 0; i < components; i++) {
            view.put(rec.uniformBlock.getFloat(bulkOffset(member, i)));
        }
    }

    public void getUniformiv(int program, int location, IntBuffer params) {
        DirectGlRecords.Program rec = this.programs.get(program);
        if (rec == null || rec.uniformBlock == null || rec.compiled == null || location < 0) {
            return;
        }
        int sampler = location - rec.compiled.uniforms().size();
        if (sampler >= 0) {
            // A sampler location answers its seated texture unit (the readback of
            // uniform1i/uniform1iv); answering nothing left the caller's buffer
            // holding whatever it held before, indistinguishable from unit 0.
            if (sampler < rec.samplerUnits.length) {
                IntBuffer view = params.duplicate();
                int count = Math.min(view.remaining(), rec.samplerUnits.length - sampler);
                for (int i = 0; i < count; i++) {
                    view.put(rec.samplerUnits[sampler + i]);
                }
            }
            return;
        }
        var member = rec.compiled.uniforms().get(location);
        IntBuffer view = params.duplicate();
        int components = Math.min(view.remaining(),
                Math.max(1, bulkCount(member, member.size() / 4)));
        for (int i = 0; i < components; i++) {
            view.put(rec.uniformBlock.getInt(bulkOffset(member, i)));
        }
    }

    /** Uploads the current program's uniform block to the sink when it changed. */
    void flushUniforms(DirectGlRecords.Program rec) {
        if (rec == null || !rec.uniformsDirty || rec.uniformBlock == null) {
            return;
        }
        if (this.shell.sink() != null && rec.sinkHandle != 0L) {
            MemorySegment seg = MemorySegment.ofBuffer(rec.uniformBlock);
            this.shell.sink().shaderOps().uploadUniforms(rec.sinkHandle, seg);
            if (rec.altSinkHandle != 0L) {
                this.shell.sink().shaderOps().uploadUniforms(rec.altSinkHandle, seg);
            }
            rec.uniformsDirty = false;
        }
    }
}

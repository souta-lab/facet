package org.soutalab.facet.glcompat;
/*
 * Converted natively into facet from Angelica's GLSM (GTNewHorizons).
 * Original: com.gtnewhorizons.angelica.glsm (Angelica, LGPL-3.0).
 * License: LGPL-3.0 (with Mesa MIT pockets where the original file notes them).
 * See THIRD_PARTY_NOTICES.md. The supplier backend SPI (RenderBackend /
 * BackendManager) was NOT carried over; execution bottoms out on facet's
 * own DirectGlVulkanSink through DirectGlExecutor.
 */

import org.soutalab.facet.glcompat.gtnh.client.renderer.vertex.VertexFormatElement.Usage;
import org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities;
import org.soutalab.facet.glcompat.ffp.ShaderManager;
import org.soutalab.facet.glcompat.ffp.VAOManager;
import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import org.lwjgl.opengl.GL11;

import static org.soutalab.facet.glcompat.GLStateManager.clientStateToVertexFlag;
import static org.soutalab.facet.glcompat.GLStateManager.ctx;
import static org.soutalab.facet.glcompat.GLStateManager.rejectExitCapture;
import static org.soutalab.facet.glcompat.GLStateManager.ffpClientArrayPointer;
import static org.soutalab.facet.glcompat.GLStateManager.isLegalVertexAttrib;
import static org.soutalab.facet.glcompat.GLStateManager.texCoordConventional;
import static org.soutalab.facet.glcompat.GLStateManager.warnOnce;
import static org.soutalab.facet.glcompat.backend.DirectGlExecutor.EXECUTOR;

public final class GLSMVertexInput {
    private GLSMVertexInput() {}

    // ---- cleanroom helpers (q-1336): name-array plumbing, own expression ----

    private static void fillNames(IntBuffer names, java.util.function.IntSupplier next) {
        for (int i = names.position(); i < names.limit(); i++) names.put(i, next.getAsInt());
    }

    private static void fillNames(int[] names, java.util.function.IntSupplier next) {
        for (int i = 0; i < names.length; i++) names[i] = next.getAsInt();
    }

    private static void forEachName(IntBuffer names, java.util.function.IntConsumer action) {
        for (int i = names.position(); i < names.limit(); i++) action.accept(names.get(i));
    }

    private static void forEachName(int[] names, java.util.function.IntConsumer action) {
        for (int name : names) action.accept(name);
    }

    // ---- cleanroom helpers (q-1347): substantive-core plumbing, own expression ----

    /**
     * Caps already warned about, scanned before the warning text is built. A set rather than the last cap seen:
     * vanilla brackets every mob with several untracked caps in turn (colour material, normalize, rescale normal),
     * and remembering one of them rebuilt the text on every toggle. Copied on write; it only ever holds the few
     * distinct caps a session names.
     */
    private static volatile int[] warnedUntrackedClientCaps = new int[0];

    /** {@return whether {@code cap} has not been warned about yet}, recording it when so. */
    static boolean firstUntrackedClientCapWarning(int cap) {
        for (int warned : warnedUntrackedClientCaps) {
            if (warned == cap) return false;
        }
        synchronized (GLSMVertexInput.class) {
            final int[] current = warnedUntrackedClientCaps;
            for (int warned : current) {
                if (warned == cap) return false;
            }
            final int[] grown = java.util.Arrays.copyOf(current, current.length + 1);
            grown[current.length] = cap;
            warnedUntrackedClientCaps = grown;
        }
        return true;
    }

    /** Shared enable/disable body for a conventional client array. */
    private static void setClientState(int cap, boolean enabled, String verb) {
        rejectExitCapture();
        final int conv = VAOManager.pnameToConventional(cap, ctx().clientActiveTextureUnit);
        if (conv < 0) {
            if (firstUntrackedClientCapWarning(cap)) {
                warnOnce("client-state-" + cap, verb + "(0x{}) is not a client array GLSM tracks; ignoring",
                    Integer.toHexString(cap));
            }
            return;
        }
        ctx().vaos.applyConventionalEnabled(conv, enabled);
        final int flag = clientStateToVertexFlag(cap);
        if (flag != 0) {
            if (enabled) ShaderManager.getInstance().enableClientVertexFlag(flag);
            else ShaderManager.getInstance().disableClientVertexFlag(flag);
        }
    }

    /**
     * One interleaved-array block (texture / color / normal): present blocks
     * enable their client array and set its pointer, absent ones disable it.
     * {@code kind} selects the array: 0 texture, 1 color, 2 normal.
     */
    private static void emitInterleavedBlock(int kind, boolean present, int comps, int type,
                                             int stride, long pointer) {
        final int cap = switch (kind) {
            case 0 -> GL11.GL_TEXTURE_COORD_ARRAY;
            case 1 -> GL11.GL_COLOR_ARRAY;
            default -> GL11.GL_NORMAL_ARRAY;
        };
        if (!present) {
            glDisableClientState(cap);
            return;
        }
        glEnableClientState(cap);
        switch (kind) {
            case 0 -> glTexCoordPointer(comps, GL11.GL_FLOAT, stride, pointer);
            case 1 -> glColorPointer(comps, type, stride, pointer);
            default -> glNormalPointer(GL11.GL_FLOAT, stride, pointer);
        }
    }

    /** DSA int getter seat: the value is read inside the named-VAO seat, then written out. */
    private static void readVertexArrayInt(int vaobj, long params, java.util.function.IntSupplier seatValue) {
        if (refuseZeroVaobj(vaobj)) return;
        if (params == 0L) return;
        final int[] value = {0};
        // A refused vaobj == 0 getter writes nothing; the recording-an-
        // unbound-VAO drop keeps its previous 0 answer (withVertexArray
        // returns false only for the refusal).
        if (withVertexArray(vaobj, () -> value[0] = seatValue.getAsInt())) {
            org.lwjgl.system.MemoryUtil.memPutInt(params, value[0]);
        }
    }

    /**
     * Whether {@code vaobj} is the zero name no DSA vertex-array call may
     * name, recording {@code GL_INVALID_OPERATION} when it is. Zero is the
     * default VAO for binding, but ARB_direct_state_access requires a
     * generated VAO name for every named-object spelling, so the seat used
     * to warn and return with {@code glGetError} reporting
     * {@code GL_NO_ERROR} (and the int getters still wrote 0), after
     * rejecting the exit capture. The guard runs before any of that, so a
     * refused call moves no binding, attribute, element buffer or caller
     * buffer. DSA state is not compiled into a display list here (a valid
     * call executes at once), so the refusal likewise errors at once in
     * every record mode and replay records nothing. An unbound generated
     * name stays valid: it is bound for the call and restored after.
     */
    private static boolean refuseZeroVaobj(int vaobj) {
        if (vaobj != 0) return false;
        warnOnce("dsa-vao-zero", "DSA vertex-array call on vaobj 0 is invalid in GL; ignoring");
        EXECUTOR.recordError(GL11.GL_INVALID_OPERATION);
        return true;
    }

    // ---- cleanroom helpers (q-1353): interleaved layout table + VAO bind/delete plumbing ----

    /**
     * One interleaved-array format decomposed: which of the texture/color/
     * normal blocks are present, their component counts and byte offsets,
     * the color component type, and the default stride. The texture block
     * always starts at offset 0.
     */
    private record InterleavedLayout(boolean tflag, boolean cflag, boolean nflag,
                                     int tcomps, int ccomps, int vcomps, int ctype,
                                     int coffset, int noffset, int voffset, int defstride) {}

    /** Layout table for the GL interleaved formats; {@code null} for an invalid format. */
    private static InterleavedLayout layoutFor(int format) {
        final int f = 4; // sizeof(float)
        final int c = f * ((4 + (f - 1)) / f); // 4 ubytes padded to float alignment = 4
        return switch (format) {
            case GL11.GL_V2F -> new InterleavedLayout(false, false, false, 0, 0, 2, 0, 0, 0, 0, 2 * f);
            case GL11.GL_V3F -> new InterleavedLayout(false, false, false, 0, 0, 3, 0, 0, 0, 0, 3 * f);
            case GL11.GL_C4UB_V2F -> new InterleavedLayout(false, true, false, 0, 4, 2, GL11.GL_UNSIGNED_BYTE, 0, 0, c, c + 2 * f);
            case GL11.GL_C4UB_V3F -> new InterleavedLayout(false, true, false, 0, 4, 3, GL11.GL_UNSIGNED_BYTE, 0, 0, c, c + 3 * f);
            case GL11.GL_C3F_V3F -> new InterleavedLayout(false, true, false, 0, 3, 3, GL11.GL_FLOAT, 0, 0, 3 * f, 6 * f);
            case GL11.GL_N3F_V3F -> new InterleavedLayout(false, false, true, 0, 0, 3, 0, 0, 0, 3 * f, 6 * f);
            case GL11.GL_C4F_N3F_V3F -> new InterleavedLayout(false, true, true, 0, 4, 3, GL11.GL_FLOAT, 0, 4 * f, 7 * f, 10 * f);
            case GL11.GL_T2F_V3F -> new InterleavedLayout(true, false, false, 2, 0, 3, 0, 0, 0, 2 * f, 5 * f);
            case GL11.GL_T4F_V4F -> new InterleavedLayout(true, false, false, 4, 0, 4, 0, 0, 0, 4 * f, 8 * f);
            case GL11.GL_T2F_C4UB_V3F -> new InterleavedLayout(true, true, false, 2, 4, 3, GL11.GL_UNSIGNED_BYTE, 2 * f, 0, c + 2 * f, c + 5 * f);
            case GL11.GL_T2F_C3F_V3F -> new InterleavedLayout(true, true, false, 2, 3, 3, GL11.GL_FLOAT, 2 * f, 0, 5 * f, 8 * f);
            case GL11.GL_T2F_N3F_V3F -> new InterleavedLayout(true, false, true, 2, 0, 3, 0, 0, 2 * f, 5 * f, 8 * f);
            case GL11.GL_T2F_C4F_N3F_V3F -> new InterleavedLayout(true, true, true, 2, 4, 3, GL11.GL_FLOAT, 2 * f, 6 * f, 9 * f, 12 * f);
            case GL11.GL_T4F_C4F_N3F_V4F -> new InterleavedLayout(true, true, true, 4, 4, 4, GL11.GL_FLOAT, 4 * f, 8 * f, 11 * f, 15 * f);
            default -> null; // Invalid format
        };
    }

    /** A zero VAO name binds the default VAO. (Delete does not resolve: it compares and deletes the raw name.) */
    private static int resolveVertexArrayName(GLContextState glCtx, int array) {
        return array == 0 ? glCtx.defaultVAO : array;
    }

    /**
     * Bind-side local update, after the executor bind: a same-name rebind
     * still reached the executor but does not re-run the pre-bind hook.
     */
    private static void noteVertexArrayBound(GLContextState glCtx, int array, int glName) {
        org.soutalab.facet.vulkan.GlsmClientArrayState.current().bindVertexArray(glName);
        org.soutalab.facet.vulkan.GlsmClientArrayState.current().bindAttribs(glName);
        if (glCtx.boundVAO != array) {
            glCtx.boundVAO = array;
            glCtx.vaos.onBindVertexArrayPre(array);
        }
    }

    /**
     * Delete-side restore when the bound VAO is deleted: local state first,
     * executor bind second -- the reverse of the bind path, kept as written.
     */
    private static void restoreDefaultVertexArray(GLContextState glCtx) {
        glCtx.boundVAO = glCtx.defaultVAO;
        glCtx.vaos.onBindVertexArrayPre(glCtx.defaultVAO);
        org.soutalab.facet.vulkan.GlsmClientArrayState.current().bindVertexArray(0);
        org.soutalab.facet.vulkan.GlsmClientArrayState.current().bindAttribs(0);
        EXECUTOR.bindVertexArray(glCtx.defaultVAO);
    }

    public static void glSecondaryColorPointer(int size, boolean unsigned, int stride, ByteBuffer data) {
        final int type = unsigned ? GL11.GL_UNSIGNED_BYTE : GL11.GL_BYTE;
        ffpClientArrayPointer(VAOManager.CONV_SECONDARY_COLOR, size, type, true, stride, data);
    }

    /**
     * The address a {@code glGetPointerv} query answers, or -1 when the pname
     * is refused. Only the eight conventional client-array pointer pnames and
     * the feedback/selection buffer pointer pnames are defined for this
     * query; anything else -- an undefined enum, a client-array size/type/
     * stride/binding pname, {@code GL_VERTEX_ATTRIB_ARRAY_POINTER} (that one
     * belongs to {@code glGetVertexAttribPointerv}) -- is
     * {@code GL_INVALID_ENUM}. The seat answered null for every refused pname
     * and recorded no error, so {@code glGetError} reported
     * {@code GL_NO_ERROR} for a call GL defines as an error, and the raw
     * routes answered a written 0 (transformer) or nothing at all (capture)
     * the same silent way. A getter is an immediate query, not a display-list
     * command, so the refusal records its error unconditionally, including
     * inside {@code GL_COMPILE}, and moves no state; the raw routes write
     * nothing for a refused pname and the answered address (0 for a defined
     * pname with no pointer installed) otherwise. The feedback and selection
     * buffer pointers are defined but not tracked as query seats here
     * (selection is not emulated), so they answer 0 with no error rather
     * than being refused as undefined. An address-form client pointer is
     * stored as {@code clientAddress}, not in {@code offset}, so the query
     * reads it too instead of answering null for a live pointer.
     */
    public static long glGetPointerv(int pname) {
        if (pname == 0x0DF0 || pname == 0x0DF3) { // GL_FEEDBACK_BUFFER_POINTER / GL_SELECTION_BUFFER_POINTER
            return 0L;
        }
        final int key = VAOManager.clientArrayField(pname, ctx().clientActiveTextureUnit);
        if (key < 0 || (key & ~0xFF) != VAOManager.FIELD_POINTER) {
            EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
            return -1L;
        }
        final VAOManager.Attrib a = ctx().vaos.conventional(key & 0xFF);
        if (a == null) return 0L;
        if (a.clientPointer != null) return MemoryUtilities.memAddress(a.clientPointer);
        return a.clientAddress != 0L ? a.clientAddress : a.offset;
    }

    public static ByteBuffer glGetPointer(int pname, long result_size) {
        rejectExitCapture();
        final long address = glGetPointerv(pname);
        return address <= 0L ? null : MemoryUtilities.memByteBuffer(address, (int) result_size);
    }

    public static void glEnableClientState(int cap) {
        setClientState(cap, true, "glEnableClientState");
    }

    public static void glDisableClientState(int cap) {
        setClientState(cap, false, "glDisableClientState");
    }

    public static void glVertexAttribPointer(int index, int size, int type, boolean normalized, int stride, long offset) {
        rejectExitCapture();
        if (!isLegalVertexAttrib(index, size, type, stride, false)) return;
        if (ctx().vaos.setAttribute(index, size, type, normalized, stride, offset, ctx().boundVBO)) {
            EXECUTOR.vertexAttribPointer(index, size, type, normalized, stride, offset);
        }
    }

    public static void glVertexAttribPointer(int index, int size, int type, boolean normalized, int stride, ByteBuffer pointer) {
        rejectExitCapture();
        if (!isLegalVertexAttrib(index, size, type, stride, false)) return;
        ctx().vaos.setAttribute(index, size, type, normalized, stride, pointer, 0);
    }

    /**
     * Whether {@code index} names no tracked generic attribute location, recording
     * {@code GL_INVALID_VALUE} when it does not. The VAO table is
     * {@link VAOManager#MAX_ATTRIBS} wide and its enable/disable/divisor seats
     * already refuse an index outside it, but the executor seats behind them
     * create a backend attribute record for any index they are handed (and bump
     * its version), and {@code setDivisor} even reports an out-of-range index as
     * effective, so an unguarded call left a phantom enabled/divisor attribute
     * in the backend VAO with {@code glGetError} reporting {@code GL_NO_ERROR},
     * after rejecting the exit capture. The guard runs before any of that, so a
     * refused call moves no enable, divisor, backend record or capture.
     * Client-array state is not compiled into a display list here (a valid call
     * executes at once, compile included), so the refusal likewise errors at
     * once in every record mode. The DSA spellings run this guard before
     * {@code withVertexArray}, whose vaobj == 0 and recording-an-unbound-VAO
     * early returns would otherwise drop the refusal silently.
     */
    private static boolean refuseAttribArrayIndex(int index, String verb) {
        if (index >= 0 && index < VAOManager.MAX_ATTRIBS) return false;
        warnOnce("vertex-attrib-array-index-" + index,
                verb + " index {} is outside the tracked attribute locations; ignoring", index);
        EXECUTOR.recordError(GL11.GL_INVALID_VALUE);
        return true;
    }

    public static void glEnableVertexAttribArray(int index) {
        if (refuseAttribArrayIndex(index, "glEnableVertexAttribArray")) return;
        rejectExitCapture();
        if (ctx().vaos.enableAttribute(index)) ctx().vaos.repointAttrib(index);
        EXECUTOR.enableVertexAttribArray(index);
    }

    public static void glDisableVertexAttribArray(int index) {
        if (refuseAttribArrayIndex(index, "glDisableVertexAttribArray")) return;
        rejectExitCapture();
        if (ctx().vaos.disableAttribute(index)) ctx().vaos.repointAttrib(index);
        if (!ctx().vaos.isAttribEnabled(index)) EXECUTOR.disableVertexAttribArray(index);
    }

    public static void glBindVertexArray(int array) {
        rejectExitCapture();
        if (DisplayListManager.isRecording()) {
            DisplayListManager.recordBindVAO(array);
            // Since the vao needs to be bound to do stuff like state setup & data upload, it'll still execute the bind call.
            // This is technically wrong, but I'm not sure if there's a better solution here.
        }
        final GLContextState glCtx = ctx();
        final int glName = array;
        array = resolveVertexArrayName(glCtx, array);
        EXECUTOR.bindVertexArray(array);
        noteVertexArrayBound(glCtx, array, glName);
    }

    public static void glDeleteVertexArrays(int array) {
        rejectExitCapture();
        final GLContextState glCtx = ctx();
        glCtx.vaos.onDeleteVertexArray(array);
        if (array == glCtx.boundVAO) restoreDefaultVertexArray(glCtx);
        EXECUTOR.deleteVertexArrays(array);
    }

    public static int glGenVertexArrays() {
        final int array = EXECUTOR.genVertexArrays();
        ctx().vaos.onDeleteVertexArray(array);
        return array;
    }

    public static void glColorPointer(int size, boolean unsigned, int stride, ByteBuffer pointer) {
            final int type = unsigned ? GL11.GL_UNSIGNED_BYTE : GL11.GL_BYTE;
            ffpClientArrayPointer(VAOManager.CONV_COLOR, size, type, Usage.COLOR.isNormalized(), stride, pointer);
        }

    public static void glVertexAttribIPointer(int index, int size, int type, int stride, long offset) {
        rejectExitCapture();
            if (!isLegalVertexAttrib(index, size, type, stride, true)) return;
            if (ctx().vaos.setIntegerAttribute(index, size, type, stride, offset, ctx().boundVBO)) {
                EXECUTOR.vertexAttribIPointer(index, size, type, stride, offset);
            }
        }

    public static void glVertexAttribIPointer(int index, int size, int type, int stride, ByteBuffer pointer) {
        rejectExitCapture();
            if (!isLegalVertexAttrib(index, size, type, stride, true)) return;
            ctx().vaos.setIntegerAttribute(index, size, type, stride, pointer, 0);
        }

    public static void glVertexAttribDivisor(int index, int divisor) {
        if (refuseAttribArrayIndex(index, "glVertexAttribDivisor")) return;
        rejectExitCapture();
            if (ctx().vaos.setDivisor(index, divisor)) EXECUTOR.vertexAttribDivisor(index, divisor);
        }

    public static void glInterleavedArrays(int format, int stride, long pointer) {
            // Validate before the shader-active gate and before any array
            // state moves: an undefined format is GL_INVALID_ENUM and a
            // negative stride is GL_INVALID_VALUE, with every client array
            // left standing. Returning silently (or, for a negative stride,
            // installing the pointers anyway) made glGetError report
            // GL_NO_ERROR for a refused call. Client-array state is not
            // compiled into a display list, so both refusals answer at call
            // time in every record mode and neither rejects the exit
            // capture. Format is checked first, so a call that is wrong in
            // both ways records GL_INVALID_ENUM.
            final InterleavedLayout layout = layoutFor(format);
            if (layout == null) {
                warnOnce("interleaved-format-" + format,
                    "glInterleavedArrays format 0x{} is not a defined interleaved format; ignoring",
                    Integer.toHexString(format));
                EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
                return;
            }
            if (stride < 0) {
                warnOnce("interleaved-stride-" + stride,
                    "glInterleavedArrays stride {} is negative; ignoring", stride);
                EXECUTOR.recordError(GL11.GL_INVALID_VALUE);
                return;
            }
            if (!ShaderManager.getInstance().isActive()) {
                return;
            }

            if (stride == 0) stride = layout.defstride();

            emitInterleavedBlock(0, layout.tflag(), layout.tcomps(), GL11.GL_FLOAT, stride, pointer);
            emitInterleavedBlock(1, layout.cflag(), layout.ccomps(), layout.ctype(), stride, pointer + layout.coffset());
            emitInterleavedBlock(2, layout.nflag(), 0, GL11.GL_FLOAT, stride, pointer + layout.noffset());

            glEnableClientState(GL11.GL_VERTEX_ARRAY);
            glVertexPointer(layout.vcomps(), GL11.GL_FLOAT, stride, pointer + layout.voffset());
        }

    public static boolean glIsVertexArray(int array) {
        rejectExitCapture();
            return EXECUTOR.isVertexArray(array);
        }

    // DSA vertex-array family (GL45 / ARB_direct_state_access, e204): the named-object
    // spellings of the bound-VAO seats above. The executor seats operate on the bound
    // VAO, so a named target is bound for the duration of the call and the previous
    // binding restored -- configuring an unbound VAO and binding it later is the
    // whole point of DSA, and a refusal there would lose the setup silently.
    /** {@return false only when vaobj == 0 was refused; true when the seat ran or was dropped while recording} */
    private static boolean withVertexArray(int vaobj, Runnable seat) {
        if (refuseZeroVaobj(vaobj)) return false;
        rejectExitCapture();
        final int previous = ctx().boundVAO;
        if (vaobj == previous) {
            seat.run();
            return true;
        }
        if (DisplayListManager.isRecording()) {
            warnOnce("dsa-vao-recording",
                    "DSA vertex-array call on unbound vaobj {} while recording a display list; ignoring", vaobj);
            return true;
        }
        glBindVertexArray(vaobj);
        try {
            seat.run();
        } finally {
            glBindVertexArray(previous);
        }
        return true;
    }

    public static void glVertexArrayElementBuffer(int vaobj, int buffer) {
        withVertexArray(vaobj, () -> GLSMBuffers.glBindBuffer(0x8893, buffer)); // GL_ELEMENT_ARRAY_BUFFER
    }

    public static void glVertexArrayAttribFormat(int vaobj, int attribindex, int size, int type, boolean normalized,
            int relativeoffset) {
        withVertexArray(vaobj, () -> glVertexAttribFormat(attribindex, size, type, normalized, relativeoffset));
    }

    /** No double-attrib seat exists; refusing loudly beats filing it as an integer format. */
    public static void glVertexArrayAttribLFormat(int vaobj, int attribindex, int size, int type, int relativeoffset) {
        if (refuseZeroVaobj(vaobj)) return;
        rejectExitCapture();
        warnOnce("dsa-vao-lformat",
                "glVertexArrayAttribLFormat(vaobj {}, attrib {}) has no double-attrib seat; refusing", vaobj, attribindex);
    }

    /** The divisor seat is per-attrib; a per-binding divisor has no faithful mapping yet. */
    public static void glVertexArrayBindingDivisor(int vaobj, int bindingindex, int divisor) {
        if (refuseZeroVaobj(vaobj)) return;
        rejectExitCapture();
        warnOnce("dsa-vao-binding-divisor",
                "glVertexArrayBindingDivisor(vaobj {}, binding {}, divisor {}) has no per-binding divisor seat; refusing",
                vaobj, bindingindex, divisor);
    }

    /** GL_ELEMENT_ARRAY_BUFFER_BINDING reads the named VAO's EBO; other pnames answer 0. */
    public static void glGetVertexArrayiv(int vaobj, int pname, long params) {
        // GL_ELEMENT_ARRAY_BUFFER_BINDING
        readVertexArrayInt(vaobj, params, () -> pname == 0x8895 ? ctx().vaos.boundEBO : 0);
    }

    /** GL_VERTEX_ATTRIB_ARRAY_ENABLED reads the named VAO's attrib state; other pnames answer 0. */
    public static void glGetVertexArrayIndexediv(int vaobj, int index, int pname, long params) {
        // GL_VERTEX_ATTRIB_ARRAY_ENABLED
        readVertexArrayInt(vaobj, params, () -> pname == 0x8622 && ctx().vaos.isAttribEnabled(index) ? 1 : 0);
    }

    public static void glGetVertexArrayIndexed64iv(int vaobj, int index, int pname, long params) {
        if (refuseZeroVaobj(vaobj)) return;
        rejectExitCapture();
        if (params != 0L) org.lwjgl.system.MemoryUtil.memPutLong(params, 0L);
    }

    // ---- generated-from-spec delegation surface (cleanroom q-1336) ----
    // One-line delegations re-emitted sorted by name from the GL API
    // surface spec; bodies are single calls into facet's own executor
    // or the substantive cores above.
    public static int getBoundEBO() { return ctx().vaos.boundEBO; }
    public static int getBoundVAO() { return ctx().boundVAO; }
    public static void glBindVertexArrayAPPLE(int array) { glBindVertexArray(array); }
    public static void glBindVertexBuffer(int bindingindex, int buffer, long offset, int stride) { rejectExitCapture(); EXECUTOR.bindVertexBuffer(bindingindex, buffer, offset, stride); }
    public static void glColorPointer(int size, int stride, DoubleBuffer pointer) { ffpClientArrayPointer(VAOManager.CONV_COLOR, size, GL11.GL_DOUBLE, Usage.COLOR.isNormalized(), stride, MemoryUtilities.memByteBuffer(pointer)); }
    public static void glColorPointer(int size, int stride, FloatBuffer pointer) { ffpClientArrayPointer(VAOManager.CONV_COLOR, size, GL11.GL_FLOAT, Usage.COLOR.isNormalized(), stride, MemoryUtilities.memByteBuffer(pointer)); }
    public static void glColorPointer(int size, int type, int stride, ByteBuffer pointer) { ffpClientArrayPointer(VAOManager.CONV_COLOR, size, type, Usage.COLOR.isNormalized(), stride, pointer); }
    public static void glColorPointer(int size, int type, int stride, int pointer) { glColorPointer(size, type, stride, (long) pointer); }
    public static void glColorPointer(int size, int type, int stride, long pointer_buffer_offset) { ffpClientArrayPointer(VAOManager.CONV_COLOR, size, type, Usage.COLOR.isNormalized(), stride, pointer_buffer_offset); }
    public static void glDeleteVertexArrays(IntBuffer arrays) { forEachName(arrays, GLSMVertexInput::glDeleteVertexArrays); }
    public static void glDeleteVertexArrays(int[] arrays) { forEachName(arrays, GLSMVertexInput::glDeleteVertexArrays); }
    // DSA spellings validate the index before withVertexArray, like the direct
    // seats: entering withVertexArray first rejected the exit capture, and its
    // vaobj == 0 / recording-an-unbound-VAO early returns silently dropped an
    // invalid index with no GL_INVALID_VALUE recorded.
    public static void glDisableVertexArrayAttrib(int vaobj, int index) {
        if (refuseAttribArrayIndex(index, "glDisableVertexArrayAttrib")) return;
        withVertexArray(vaobj, () -> glDisableVertexAttribArray(index));
    }
    public static void glEdgeFlagPointer(int stride, ByteBuffer pointer) { ffpClientArrayPointer(VAOManager.CONV_EDGE_FLAG, 1, GL11.GL_UNSIGNED_BYTE, false, stride, pointer); }
    public static void glEdgeFlagPointer(int stride, long pointer_buffer_offset) { ffpClientArrayPointer(VAOManager.CONV_EDGE_FLAG, 1, GL11.GL_UNSIGNED_BYTE, false, stride, pointer_buffer_offset); }
    public static void glEnableVertexArrayAttrib(int vaobj, int index) {
        if (refuseAttribArrayIndex(index, "glEnableVertexArrayAttrib")) return;
        withVertexArray(vaobj, () -> glEnableVertexAttribArray(index));
    }
    public static void glFogCoordPointer(int type, DoubleBuffer data) { ffpClientArrayPointer(VAOManager.CONV_FOG_COORD, 1, GL11.GL_DOUBLE, false, 0, MemoryUtilities.memByteBuffer(data)); }
    public static void glFogCoordPointer(int type, FloatBuffer data) { ffpClientArrayPointer(VAOManager.CONV_FOG_COORD, 1, GL11.GL_FLOAT, false, 0, MemoryUtilities.memByteBuffer(data)); }
    public static void glFogCoordPointer(int type, int stride, long data_buffer_offset) { ffpClientArrayPointer(VAOManager.CONV_FOG_COORD, 1, type, false, stride, data_buffer_offset); }
    public static void glGenVertexArrays(IntBuffer arrays) { fillNames(arrays, GLSMVertexInput::glGenVertexArrays); }
    public static void glGenVertexArrays(int[] arrays) { fillNames(arrays, GLSMVertexInput::glGenVertexArrays); }
    public static void glInterleavedArrays(int format, int stride, ByteBuffer pointer) { glInterleavedArrays(format, stride, MemoryUtilities.memAddress0(pointer)); }
    public static void glInterleavedArrays(int format, int stride, DoubleBuffer pointer) { glInterleavedArrays(format, stride, MemoryUtilities.memAddress0(MemoryUtilities.memByteBuffer(pointer))); }
    public static void glInterleavedArrays(int format, int stride, FloatBuffer pointer) { glInterleavedArrays(format, stride, MemoryUtilities.memAddress0(MemoryUtilities.memByteBuffer(pointer))); }
    public static void glInterleavedArrays(int format, int stride, IntBuffer pointer) { glInterleavedArrays(format, stride, MemoryUtilities.memAddress0(MemoryUtilities.memByteBuffer(pointer))); }
    public static void glInterleavedArrays(int format, int stride, ShortBuffer pointer) { glInterleavedArrays(format, stride, MemoryUtilities.memAddress0(MemoryUtilities.memByteBuffer(pointer))); }
    public static void glNormalPointer(int stride, ByteBuffer pointer) { glNormalPointer(GL11.GL_BYTE, stride, pointer); }
    public static void glNormalPointer(int stride, DoubleBuffer pointer) { glNormalPointer(GL11.GL_DOUBLE, stride, pointer); }
    public static void glNormalPointer(int stride, FloatBuffer pointer) { glNormalPointer(GL11.GL_FLOAT, stride, pointer); }
    public static void glNormalPointer(int stride, IntBuffer pointer) { glNormalPointer(GL11.GL_INT, stride, pointer); }
    public static void glNormalPointer(int type, int stride, ByteBuffer pointer) { ffpClientArrayPointer(VAOManager.CONV_NORMAL, 3, type, Usage.NORMAL.isNormalized(), stride, pointer); }
    public static void glNormalPointer(int type, int stride, DoubleBuffer pointer) { ffpClientArrayPointer(VAOManager.CONV_NORMAL, 3, GL11.GL_DOUBLE, Usage.NORMAL.isNormalized(), stride, MemoryUtilities.memByteBuffer(pointer)); }
    public static void glNormalPointer(int type, int stride, FloatBuffer pointer) { ffpClientArrayPointer(VAOManager.CONV_NORMAL, 3, GL11.GL_FLOAT, Usage.NORMAL.isNormalized(), stride, MemoryUtilities.memByteBuffer(pointer)); }
    public static void glNormalPointer(int type, int stride, IntBuffer pointer) { ffpClientArrayPointer(VAOManager.CONV_NORMAL, 3, GL11.GL_INT, Usage.NORMAL.isNormalized(), stride, MemoryUtilities.memByteBuffer(pointer)); }
    public static void glNormalPointer(int type, int stride, ShortBuffer pointer) { ffpClientArrayPointer(VAOManager.CONV_NORMAL, 3, GL11.GL_SHORT, Usage.NORMAL.isNormalized(), stride, MemoryUtilities.memByteBuffer(pointer)); }
    public static void glNormalPointer(int type, int stride, long pointer_buffer_offset) { ffpClientArrayPointer(VAOManager.CONV_NORMAL, 3, type, Usage.NORMAL.isNormalized(), stride, pointer_buffer_offset); }
    public static void glSecondaryColorPointer(int size, int stride, DoubleBuffer data) { ffpClientArrayPointer(VAOManager.CONV_SECONDARY_COLOR, size, GL11.GL_DOUBLE, true, stride, MemoryUtilities.memByteBuffer(data)); }
    public static void glSecondaryColorPointer(int size, int stride, FloatBuffer data) { ffpClientArrayPointer(VAOManager.CONV_SECONDARY_COLOR, size, GL11.GL_FLOAT, true, stride, MemoryUtilities.memByteBuffer(data)); }
    public static void glSecondaryColorPointer(int size, int type, int stride, long data_buffer_offset) { ffpClientArrayPointer(VAOManager.CONV_SECONDARY_COLOR, size, type, true, stride, data_buffer_offset); }
    public static void glTexCoordPointer(int size, int stride, DoubleBuffer pointer) { GLSMVertexInput.glTexCoordPointer(size, GL11.GL_DOUBLE, stride, pointer); }
    public static void glTexCoordPointer(int size, int stride, FloatBuffer pointer) { GLSMVertexInput.glTexCoordPointer(size, GL11.GL_FLOAT, stride, pointer); }
    public static void glTexCoordPointer(int size, int stride, IntBuffer pointer) { GLSMVertexInput.glTexCoordPointer(size, GL11.GL_INT, stride, pointer); }
    public static void glTexCoordPointer(int size, int stride, ShortBuffer pointer) { GLSMVertexInput.glTexCoordPointer(size, GL11.GL_SHORT, stride, pointer); }
    public static void glTexCoordPointer(int size, int type, int stride, ByteBuffer pointer) { ffpClientArrayPointer(texCoordConventional(), size, type, false, stride, pointer); }
    public static void glTexCoordPointer(int size, int type, int stride, DoubleBuffer pointer) { ffpClientArrayPointer(texCoordConventional(), size, GL11.GL_DOUBLE, false, stride, MemoryUtilities.memByteBuffer(pointer)); }
    public static void glTexCoordPointer(int size, int type, int stride, FloatBuffer pointer) { ffpClientArrayPointer(texCoordConventional(), size, GL11.GL_FLOAT, false, stride, MemoryUtilities.memByteBuffer(pointer)); }
    public static void glTexCoordPointer(int size, int type, int stride, IntBuffer pointer) { ffpClientArrayPointer(texCoordConventional(), size, GL11.GL_INT, false, stride, MemoryUtilities.memByteBuffer(pointer)); }
    public static void glTexCoordPointer(int size, int type, int stride, ShortBuffer pointer) { ffpClientArrayPointer(texCoordConventional(), size, GL11.GL_SHORT, false, stride, MemoryUtilities.memByteBuffer(pointer)); }
    public static void glTexCoordPointer(int size, int type, int stride, int pointer) { GLSMVertexInput.glTexCoordPointer(size, type, stride, (long) pointer); }
    public static void glTexCoordPointer(int size, int type, int stride, long pointer_buffer_offset) { ffpClientArrayPointer(texCoordConventional(), size, type, false, stride, pointer_buffer_offset); }
    public static void glVertexArrayAttribBinding(int vaobj, int attribindex, int bindingindex) { withVertexArray(vaobj, () -> glVertexAttribBinding(attribindex, bindingindex)); }
    public static void glVertexArrayAttribIFormat(int vaobj, int attribindex, int size, int type, int relativeoffset) { withVertexArray(vaobj, () -> glVertexAttribIFormat(attribindex, size, type, relativeoffset)); }
    public static void glVertexArrayVertexBuffer(int vaobj, int bindingindex, int buffer, long offset, int stride) { withVertexArray(vaobj, () -> glBindVertexBuffer(bindingindex, buffer, offset, stride)); }
    public static void glVertexAttribBinding(int attribindex, int bindingindex) { rejectExitCapture(); EXECUTOR.vertexAttribBinding(attribindex, bindingindex); }
    public static void glVertexAttribDivisorARB(int index, int divisor) { glVertexAttribDivisor(index, divisor); }
    public static void glVertexAttribFormat(int attribindex, int size, int type, boolean normalized, int relativeoffset) { rejectExitCapture(); EXECUTOR.vertexAttribFormat(attribindex, size, type, normalized, relativeoffset); }
    public static void glVertexAttribIFormat(int attribindex, int size, int type, int relativeoffset) { rejectExitCapture(); EXECUTOR.vertexAttribIFormat(attribindex, size, type, relativeoffset); }
    public static void glVertexAttribIPointer(int index, int size, int type, int stride, IntBuffer pointer) { glVertexAttribIPointer(index, size, type, stride, MemoryUtilities.memByteBuffer(pointer)); }
    public static void glVertexAttribIPointer(int index, int size, int type, int stride, ShortBuffer pointer) { glVertexAttribIPointer(index, size, type, stride, MemoryUtilities.memByteBuffer(pointer)); }
    public static void glVertexAttribPointer(int index, int size, boolean normalized, int stride, FloatBuffer pointer) { GLSMVertexInput.glVertexAttribPointer(index, size, GL11.GL_FLOAT, normalized, stride, pointer); }
    public static void glVertexAttribPointer(int index, int size, int type, boolean normalized, int stride, DoubleBuffer pointer) { GLSMVertexInput.glVertexAttribPointer(index, size, type, normalized, stride, MemoryUtilities.memByteBuffer(pointer)); }
    public static void glVertexAttribPointer(int index, int size, int type, boolean normalized, int stride, FloatBuffer pointer) { GLSMVertexInput.glVertexAttribPointer(index, size, type, normalized, stride, MemoryUtilities.memByteBuffer(pointer)); }
    public static void glVertexAttribPointer(int index, int size, int type, boolean normalized, int stride, IntBuffer pointer) { GLSMVertexInput.glVertexAttribPointer(index, size, type, normalized, stride, MemoryUtilities.memByteBuffer(pointer)); }
    public static void glVertexAttribPointer(int index, int size, int type, boolean normalized, int stride, ShortBuffer pointer) { GLSMVertexInput.glVertexAttribPointer(index, size, type, normalized, stride, MemoryUtilities.memByteBuffer(pointer)); }
    public static void glVertexPointer(int size, int stride, DoubleBuffer pointer) { ffpClientArrayPointer(VAOManager.CONV_POSITION, size, GL11.GL_DOUBLE, false, stride, MemoryUtilities.memByteBuffer(pointer)); }
    public static void glVertexPointer(int size, int stride, FloatBuffer pointer) { ffpClientArrayPointer(VAOManager.CONV_POSITION, size, GL11.GL_FLOAT, false, stride, MemoryUtilities.memByteBuffer(pointer)); }
    public static void glVertexPointer(int size, int stride, IntBuffer pointer) { GLSMVertexInput.glVertexPointer(size, GL11.GL_INT, stride, MemoryUtilities.memByteBuffer(pointer)); }
    public static void glVertexPointer(int size, int stride, ShortBuffer pointer) { GLSMVertexInput.glVertexPointer(size, GL11.GL_SHORT, stride, MemoryUtilities.memByteBuffer(pointer)); }
    public static void glVertexPointer(int size, int type, int stride, ByteBuffer pointer) { ffpClientArrayPointer(VAOManager.CONV_POSITION, size, type, false, stride, pointer); }
    public static void glVertexPointer(int size, int type, int stride, int pointer) { GLSMVertexInput.glVertexPointer(size, type, stride, (long) pointer); }
    public static void glVertexPointer(int size, int type, int stride, long pointer_buffer_offset) { ffpClientArrayPointer(VAOManager.CONV_POSITION, size, type, false, stride, pointer_buffer_offset); }
}

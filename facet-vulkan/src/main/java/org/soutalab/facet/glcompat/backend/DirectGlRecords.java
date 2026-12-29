package org.soutalab.facet.glcompat.backend;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import java.util.Map;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.BlockBufferDesc;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.TextureDim;
import org.soutalab.facet.vulkan.NativeGeometryBuffer;

/**
 * The object records the direct-GL executor keeps for every GL name it hands out. GL names are
 * executor-local integers; the sink's handles (texture table ids, buffer ids, framebuffer ids,
 * program handles) live inside the records, so the two id spaces never mix - the HAL registry
 * owns its space, the converter owns the GL space, and the record is the only translation.
 * <p>
 * Buffer contents are shadowed in a direct {@link ByteBuffer}: {@code mapBuffer} hands the
 * shadow itself out, and every write path flushes the affected range to the sink, so the GPU
 * copy and the CPU copy never disagree about what a draw reads.
 */
final class DirectGlRecords {

    private DirectGlRecords() {
    }

    static final class Texture {
        int target;
        int internalFormat;
        int width;
        int height;
        int depth = 1;
        /**
         * The texture's declared dimension, from the call family that defined it
         * (glTexImage1D/3D, glTexStorage1D/3D and their DSA twins, or a compressed
         * image call); null until one does. The dimension - beside the internal
         * format - decides whether the sink texture is a table texture or a sink-held
         * sampled image (R-355/R-356).
         */
        TextureDim dim;
        long sinkId;
        boolean sinkCreated;
        /** Per-mip compressed byte sizes recorded by {@code compressedTexImage2D} (R-83/R-356). */
        final it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap compressedLevelSizes =
                new it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap();
        /** The shape the live sink texture was created with; a re-specification that moves
         *  the recorded dimensions away from these leaves the sink texture stale (BH4-1). */
        int sinkWidth;
        int sinkHeight;
        int sinkFormat;
        /** The depth the live sink texture was created with (sampled images only). */
        int sinkDepth;
        /**
         * The dimension the live sink texture was created as; null while the live
         * texture is a 2D table texture, non-null once it is a sink-held sampled
         * image. A re-specification that changes which side of that line the texture
         * belongs on re-creates it, like any other shape change.
         */
        TextureDim sinkDim;
        /** The VkFormat the live sampled image was created with (sampled images only). */
        int sinkVkFormat;
        /** The mip levels the live sampled image was created with (sampled images only). */
        int sinkMipLevels;
        /** The level count a glTexStorage call declared; 0 when storage was never used. */
        int storageLevels;
        /**
         * The recorded texture parameters, keyed by pname. Primitive maps: pnames
         * are GL enums far outside the Integer cache and values are plain int/float,
         * so boxed entries allocated per parameter set and per sampler-state read.
         * Absent int pnames answer 0, the int map's default return value; the
         * seats that must tell absent from a recorded 0 ask
         * {@code containsKey} on a zero answer (the max-level forward). The
         * float map's default return value is NaN instead (constructor
         * below): {@code floatParamOr} tells absence by it, with a
         * {@code containsKey} check on that one answer so a recorded NaN
         * still answers as recorded. Every reader of the float ledger goes
         * through {@code floatParamOr} for the same reason: fastutil 8's
         * primitive {@code getOrDefault} dispatch compares the fetched
         * value to the default return value, and NaN != NaN would answer
         * an absent pname as a recorded NaN instead of the fallback. The
         * sampler record's float ledger keeps the 0f default its
         * cross-ledger readers rely on.
         */
        final it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap intParams =
                new it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap();
        final it.unimi.dsi.fastutil.ints.Int2FloatOpenHashMap floatParams =
                new it.unimi.dsi.fastutil.ints.Int2FloatOpenHashMap();
        // GL_TEXTURE_BORDER_COLOR is the one four-component texture pname (#2760); the
        // float spelling is carried to sampler creation, as the sampler record's is.
        float[] borderColor;

        Texture() {
            this.floatParams.defaultReturnValue(Float.NaN);
        }
    }

    static final class Buffer {
        ByteBuffer shadow;
        long sinkId;
        boolean sinkCreated;
        boolean computeWritten;
        boolean immutable;
        int usage;
        /**
         * The recorded map state behind glGetBufferParameteri's GL_BUFFER_ACCESS /
         * GL_BUFFER_MAPPED / GL_BUFFER_ACCESS_FLAGS / GL_BUFFER_MAP_OFFSET /
         * GL_BUFFER_MAP_LENGTH answers (S7 glGet inventory, 2026-12-09). mapAccess
         * starts at GL's initial GL_READ_WRITE and takes the access of the last
         * glMapBuffer; the flags/offset/length trio describes the last
         * glMapBufferRange and is cleared with it on unmap.
         */
        int mapAccess = 0x88BA; // GL_READ_WRITE
        int mapAccessFlags;
        boolean mapped;
        long mapOffset;
        long mapLength;
        /**
         * The guest deleted this buffer while a vertex array still references it: GL
         * flags it for deletion and keeps it alive until the last array releases it
         * (BH4-3). The name is dead (queries and name-based operations refuse it);
         * the record and its sink copy retire at the last release.
         */
        boolean deletePending;
        /**
         * The native buffer this record's shadow was adopted from (see
         * {@code DirectGlResourceStore.materializeNativeShadow}), or null when the store
         * owns the bytes itself.
         */
        NativeGeometryBuffer nativeSource;
        /** The native source replaced its bytes after the adoption; the shadow is a stale copy. */
        boolean nativeStale;
        /**
         * The capture-mirror generation this record's shadow was adopted at (see
         * {@code DirectGlResourceStore.materializeMirrorShadow}), or -1 when the shadow
         * is not a mirror adoption. The mirror route keeps receiving the buffer's
         * writes after the adoption - fp2's bake storage grows and is rewritten
         * entirely through it - so a generation mismatch is what marks the adopted
         * copy stale, the mirror-side counterpart of {@link #nativeStale}.
         */
        int mirrorGeneration = -1;
        /**
         * The capture-mirror respec generation this record's shadow was adopted at,
         * beside {@link #mirrorGeneration}: a content generation that advanced while
         * this stood still is a same-size rewrite, repairable by copying the dirty
         * range; a mismatch here means the mirror redefined the buffer and the
         * adoption is owed in full (shadow-diff-sync ruling, 2026-12-01).
         */
        int mirrorRespecGeneration = -1;
        /** The mirror's logical size at adoption; the differential repair requires it unchanged. */
        int mirrorSize;
        /**
         * The capacity of this record's most recent sink allocation, kept across a
         * retire: the growth path sizes its replacement geometrically from it
         * ({@code DirectGlResourceStore.sinkAllocationSize}), so the figure must
         * survive the old buffer's destruction rather than reset with it.
         */
        long sinkCapacity;
    }

    static final class Sampler {
        /** Same primitive parameter ledgers as {@link Texture}'s; see its note. */
        final it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap intParams =
                new it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap();
        final it.unimi.dsi.fastutil.ints.Int2FloatOpenHashMap floatParams =
                new it.unimi.dsi.fastutil.ints.Int2FloatOpenHashMap();
        // GL_TEXTURE_BORDER_COLOR is the one four-component sampler pname; the
        // float and integer spellings keep separate ledgers, as GL does.
        float[] borderColor;
        int[] borderColorI;
    }

    static final class Renderbuffer {
        int internalFormat;
        int width;
        int height;
        int samples;
        long sinkTextureId;
    }

    static final class Framebuffer {
        /**
         * Attachment point (GL_COLOR_ATTACHMENT0 + i, GL_DEPTH_ATTACHMENT, ...) -> texture id.
         * Primitive maps: attachment points are GL enums far outside the Integer cache and
         * texture/renderbuffer ids are guest names, so boxed lookups allocated per query.
         * Absent points answer 0, which no attached object ever carries.
         */
        final Int2IntOpenHashMap textureAttachments = new Int2IntOpenHashMap();
        /** Attachment point -> renderbuffer id. */
        final Int2IntOpenHashMap renderbufferAttachments = new Int2IntOpenHashMap();
        /**
         * The distinct values of {@link #textureAttachments}, kept in step by
         * DirectGlFramebufferController at every attachment mutation: the draw path
         * tests value membership once per sampler per draw, so it reads this set in
         * O(1) instead of linearly scanning the map's values (prodwave27 candidate 7a).
         * A texture attached at several points appears once; the controller only
         * drops an id from the set when no point maps to it any more.
         */
        final IntOpenHashSet attachedTextureIds = new IntOpenHashSet();
        /** The distinct values of {@link #renderbufferAttachments}, kept in step like {@link #attachedTextureIds}. */
        final IntOpenHashSet attachedRenderbufferIds = new IntOpenHashSet();
        long sinkId;
        boolean sinkCreated;
        int width;
        int height;
        final List<Integer> drawBuffers = new ArrayList<>();
        int drawBuffer = 0x8CE0; // GL_COLOR_ATTACHMENT0
        int readBuffer = 0x8CE0; // GL_COLOR_ATTACHMENT0
        /** ARB_framebuffer_no_attachments defaults (glFramebufferParameteri); fixed-sample-locations starts TRUE. */
        int defaultWidth;
        int defaultHeight;
        int defaultLayers;
        int defaultSamples;
        int defaultFixedSampleLocations = 1;
    }

    static final class Shader {
        int type;
        String source = "";
        boolean compiled;
        String infoLog = "";
        /**
         * The guest deleted this shader while it is attached to a program: GL flags
         * it for deletion and keeps it linkable until it is detached from every
         * program (BH4-4).
         */
        boolean deletePending;
    }

    static final class Program {
        final List<Integer> attachedShaders = new ArrayList<>();
        final Map<String, Integer> preLinkAttribLocations = new HashMap<>();
        boolean linked;
        boolean failed;
        /** The recorded glValidateProgram outcome: -1 until validated, else 0/1. Every link resets it. */
        int validateStatus = -1;
        String infoLog = "";
        long sinkHandle;
        /** R-287 F1': whether {@link #sinkHandle} was compiled under GL_ZERO_TO_ONE. */
        boolean linkedZeroToOne;
        /** Retained sources so draw-time clipControl switches and identical-source relinks can reuse compilation. */
        String linkedVertexSource;
        String linkedFragmentSource;
        String linkedGeometrySource;
        String linkedComputeSource;
        /** Lazily compiled variant for the opposite ClipControl depthMode (0 until needed). */
        long altSinkHandle;
        boolean altCompileFailed;
        DirectGlShaderCompiler.CompiledProgram compiled;
        final Map<String, Integer> uniformLocations = new HashMap<>();
        /** GL-less name hash -> canonical location, built beside {@code uniformLocations} at link. */
        final Int2IntOpenHashMap gllessHashLocations = newGllessHashLocations();

        private static Int2IntOpenHashMap newGllessHashLocations() {
            // Canonical location 0 is a legitimate stored value, so absence must not
            // read as 0: the primitive map answers -1 for a missing hash.
            Int2IntOpenHashMap map = new Int2IntOpenHashMap();
            map.defaultReturnValue(-1);
            return map;
        }
        final Map<String, Integer> attribLocations = new HashMap<>();
        /** Packed uniform values, laid out at the compiled block's member offsets. */
        ByteBuffer uniformBlock;
        boolean uniformsDirty;
        int[] samplerUnits = new int[0];
        /** Reusable per-draw/dispatch resolved texture handle buffer, sized to {@link #samplerUnits}. */
        long[] samplerTexturesScratch;
        /** Reusable per-draw resolved block buffer buffer, sized to the compiled block table (prodwave26 candidate 5). */
        BlockBufferDesc[] blockBuffersScratch;
        /** Reusable per-draw guest sampler texture names, sized to {@link #samplerUnits} (prodwave26 candidate 7a). */
        int[] samplerGuestNamesScratch;
        /**
         * Reusable per-draw sink texture ids the sampler resolution found, sized to
         * {@link #samplerUnits} (0 where the resolution fell back to the guest name).
         * Kept beside the resolved values so the sampler-resolve readout can state
         * which side of the sink/guest branch each sampler took without calling the
         * side-effecting sink lookup a second time (q-facet-v040-1084).
         */
        long[] samplerSinkScratch;
        /**
         * The declared input types by location of {@link #declaredTypesCompiled}, built once
         * per compilation: the map is a pure function of the compiled program's attribute
         * table, so a relink (which replaces {@code compiled}) rebuilds it and every draw in
         * between reuses it. Read-only for consumers (they only {@code get}).
         */
        java.util.Map<Integer, String> declaredTypes;
        DirectGlShaderCompiler.CompiledProgram declaredTypesCompiled;
        /**
         * Per-sampler GL binding targets (GL_TEXTURE_1D/2D/3D), computed once at link
         * from the compiled sampler table; 0 for a sampler with no sampled-image
         * target of its own (cube and friends). The draw path resolves each sampler's
         * texture under its own target instead of assuming GL_TEXTURE_2D (R-355).
         */
        int[] samplerTargets = new int[0];
        /**
         * Per-sampler declared dimensions, in the same order as {@link #samplerTargets};
         * handed to the sink at registration so its dimension guard can refuse a
         * mismatched binding. A null entry names a sampler the guard leaves alone.
         */
        TextureDim[] samplerDims;
        int uniformBlockBindingPoint = -1;
        /**
         * Guest binding points by uniform block index, as glUniformBlockBinding assigned
         * them. Primitive: {@code DirectGlBlockBuffers.resolve} reads this ledger once per
         * uniform block on every draw/dispatch, and block indices and binding points past
         * the Integer cache made the boxed form allocate per lookup. Absence answers -1
         * (the map's default return), never 0: binding point 0 is a real assignment, and
         * {@code DirectGlBlockBuffers.guestBindingPoint} already treats every negative
         * ledger value -- absent or a stored negative binding alike -- as no entry, so
         * one {@code get} probe per block answers the whole question.
         */
        final Int2IntOpenHashMap uniformBlockBindingPoints = newUniformBlockBindingPoints();

        private static Int2IntOpenHashMap newUniformBlockBindingPoints() {
            Int2IntOpenHashMap map = new Int2IntOpenHashMap();
            map.defaultReturnValue(-1);
            return map;
        }
    }

    static final class Attrib {
        boolean enabled;
        boolean integer;
        int buffer;
        int size = 4;
        int type = 0x1406; // GL_FLOAT
        boolean normalized;
        int stride;
        long offset;
        int divisor;
        int bindingIndex = -1; // -1: the attribute index itself is the binding
    }

    static final class Binding {
        int buffer;
        long offset;
        int stride;
    }

    static final class VertexArray {
        /**
         * Attribute and binding records by guest index. Primitive-keyed:
         * {@code DirectGlDrawAssembler.hasDivisorAttrib} scans {@code attribs} on every
         * instanced draw, and attribute indices past the Integer cache made the boxed
         * form allocate on the per-draw path. Absence still reads as null: the primitive
         * {@code get(int)} answers the map's default return value (null here), and the
         * assembler's query and resolved-layout paths rely on that null check.
         */
        final Int2ObjectOpenHashMap<Attrib> attribs = new Int2ObjectOpenHashMap<>();
        final Int2ObjectOpenHashMap<Binding> bindings = new Int2ObjectOpenHashMap<>();
        int elementBuffer;
        /** Bumped by the assembler on every attribute/binding mutation; keys its resolved-layout cache. */
        long attribsVersion;
    }
}

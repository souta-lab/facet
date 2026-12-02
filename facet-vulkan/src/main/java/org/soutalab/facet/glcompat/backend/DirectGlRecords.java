package org.soutalab.facet.glcompat.backend;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
        final Map<Integer, Integer> intParams = new HashMap<>();
        final Map<Integer, Float> floatParams = new HashMap<>();
    }

    static final class Buffer {
        ByteBuffer shadow;
        long sinkId;
        boolean sinkCreated;
        boolean immutable;
        int usage;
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
        final Map<Integer, Integer> intParams = new HashMap<>();
        final Map<Integer, Float> floatParams = new HashMap<>();
    }

    static final class Renderbuffer {
        int internalFormat;
        int width;
        int height;
        int samples;
        long sinkTextureId;
    }

    static final class Framebuffer {
        /** Attachment point (GL_COLOR_ATTACHMENT0 + i, GL_DEPTH_ATTACHMENT, ...) -> texture id. */
        final Map<Integer, Integer> textureAttachments = new HashMap<>();
        /** Attachment point -> renderbuffer id. */
        final Map<Integer, Integer> renderbufferAttachments = new HashMap<>();
        long sinkId;
        boolean sinkCreated;
        int width;
        int height;
        final List<Integer> drawBuffers = new ArrayList<>();
        int readBuffer = 0x8CE0; // GL_COLOR_ATTACHMENT0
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
        DirectGlShaderCompiler.CompiledProgram compiled;
        final Map<String, Integer> uniformLocations = new HashMap<>();
        /** GL-less name hash -> canonical location, built beside {@code uniformLocations} at link. */
        final Map<Integer, Integer> gllessHashLocations = new HashMap<>();
        final Map<String, Integer> attribLocations = new HashMap<>();
        /** Packed uniform values, laid out at the compiled block's member offsets. */
        ByteBuffer uniformBlock;
        boolean uniformsDirty;
        int[] samplerUnits = new int[0];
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
        /** Guest binding points by uniform block index, as glUniformBlockBinding assigned them. */
        final Map<Integer, Integer> uniformBlockBindingPoints = new HashMap<>();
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
        final Map<Integer, Attrib> attribs = new HashMap<>();
        final Map<Integer, Binding> bindings = new HashMap<>();
        int elementBuffer;
        /** Bumped by the assembler on every attribute/binding mutation; keys its resolved-layout cache. */
        long attribsVersion;
    }
}

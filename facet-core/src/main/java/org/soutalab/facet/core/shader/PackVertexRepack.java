/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.core.shader;

import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

/**
 * Rebuilds one captured Lane 2 draw's vertices in the vertex layout a pack program's
 * pipeline declares - the drawing contract the Lane2Windows wiring resolves per program
 * (Sol ruling, SOL-LANE2WINDOWS-RULING-2026-11-29, prerequisite item).
 *
 * <p>The pack side's vertex input is reflection-derived ({@code PackPipelineFactory}):
 * attributes tightly packed in location order, every scalar four bytes. The captured
 * side is a GL vertex layout ({@link GlVertexLayout}) plus the draw's constant attribute
 * values (GL's current colour / texcoord / lightmap coordinate, which travel outside the
 * vertex buffer for the layouts that lack the element - the entity light map is the
 * measured case: it is set per draw through the texture-unit constant, not per vertex).
 * This class is the pure meeting point: given the captured bytes, the layout id, the GL
 * draw mode and the program's reflected attributes (in packing order), it produces the
 * expanded triangle-list vertex stream the pack pipeline consumes.
 *
 * <p>Attribute identity is by name, across the three vocabularies a converted program can
 * carry: the converter's injected names ({@code iris_Vertex}, {@code iris_Color},
 * {@code iris_MultiTexCoord0/1}, {@code iris_Normal}), the GL builtins they replace
 * ({@code gl_Vertex} and friends) and the Iris aliases packs declare ({@code vaPosition},
 * {@code mc_midTexCoord}, {@code mc_Entity}, {@code at_tangent}). An attribute whose name
 * names nothing here is written as zeros and reported through
 * {@link Result#unknownAttributes()} - a named gap in the census, never a silent guess.
 *
 * <p>Names do not survive the production compile: shaderc's performance optimisation
 * strips every {@code OpName}, so a reflected attribute list arrives with empty names
 * (T0-3). Identity therefore falls back to the converter's fixed location contract -
 * the locations the transformers themselves inject: 0 position, 1 colour, 2 primary UV,
 * 3 lightmap UV, 4 normal, 5 {@code mc_midTexCoord}, 6 {@code mc_Entity}, 10 the
 * {@code iris_Entity} info vector, 13 tangent. The {@code Location} decoration is not
 * stripped, so the fallback
 * resolves exactly the seats the converter pinned; a location outside the contract
 * stays {@code UNKNOWN} and is counted, never guessed. Name resolution runs first, so
 * a caller that still carries names (tests, tooling) sees no behaviour change.
 *
 * <p>Value conventions, each the reading the fixed path already works in:
 * colour bytes are normalised ({@code /255}); normals are signed bytes ({@code /127},
 * clamped); the light map shorts are read as unsigned and carried raw (0..240) -
 * Minecraft's own light coordinate space, the one the terrain path emits and the
 * lightmap texture matrix (scale 1/256, bias 1/32) maps into the lightmap texture.
 * An earlier form normalised them ({@code /65535}) on the theory that the yardstick
 * packs expect a 0..1 coordinate; combined with an identity lightmap matrix that
 * left every Lane 2 draw sampling the lightmap's dark corner (diagnosis T1-1 (1d)).
 * A field a
 * layout does not carry falls back to the draw's constant value, then to the GL default
 * (white colour, zero texcoord, full-bright light map is <em>not</em> a GL default: the
 * constant is what the game set, and only a draw that set nothing gets {@code (0, 0)} -
 * the same black the fixed path would produce).
 *
 * <p>Topology expansion mirrors {@code TopologyIndexEmitter}'s proven sequences (quads
 * as {@code (0,1,2)(0,2,3)}, the strip's alternating winding, the fan about vertex 0),
 * materialised as a duplicated vertex stream so the pack side needs no index buffer.
 * Modes with no triangle equivalent (points, lines) are refused by name through
 * {@link #topologyVertexCount(int, int)} answering {@code -1}.
 */
public final class PackVertexRepack {

    /** The scalar class of one reflected attribute. */
    public enum Scalar {
        FLOAT, UINT, SINT
    }

    /**
     * One reflected attribute of the target program, in pipeline packing order.
     * {@code location} is the attribute's Vulkan location, or -1 when the caller
     * does not know it (name-only callers); it is the identity fallback for the
     * name-stripped modules the production compile produces.
     */
    public record Attribute(String name, int components, Scalar scalar, int location) {

        /** A name-only attribute (no known location). */
        public Attribute(String name, int components, Scalar scalar) {
            this(name, components, scalar, -1);
        }
    }

    /**
     * The draw's constant attribute values (GL current state at the capture seat), each
     * either a full set of components or null when the game never set one this frame.
     */
    public record DrawConstants(float[] color, float[] texCoord, float[] lightmap) {

        public static final DrawConstants NONE = new DrawConstants(null, null, null);
    }

    /**
     * The repacked stream: tightly packed vertices (four bytes per scalar component),
     * the expanded vertex count, the per-vertex stride, a bit mask over the input
     * attribute list marking which attributes a real source filled (versus a default),
     * how many attributes no name here could fill, and how many source vertices the
     * topology expansion dropped as an incomplete final primitive (the GL tail rule:
     * a quad stream's trailing one to three vertices form no quad and are not drawn -
     * counted here, never a reason to refuse the complete primitives).
     */
    public record Result(byte[] vertices, int vertexCount, int strideBytes,
                         long filledMask, int unknownAttributes, int droppedTailVertices) {
    }

    /** GL draw modes, as the recorder's submit seat receives them. */
    public static final int GL_POINTS = 0;
    public static final int GL_LINES = 1;
    public static final int GL_LINE_LOOP = 2;
    public static final int GL_LINE_STRIP = 3;
    public static final int GL_TRIANGLES = 4;
    public static final int GL_TRIANGLE_STRIP = 5;
    public static final int GL_TRIANGLE_FAN = 6;
    public static final int GL_QUADS = 7;
    public static final int GL_QUAD_STRIP = 8;
    public static final int GL_POLYGON = 9;

    private enum Semantic {
        POSITION, COLOR, TEXCOORD, LIGHTMAP, NORMAL, MID_TEXCOORD, ENTITY_ID, ENTITY_INFO,
        TANGENT, UNKNOWN
    }

    private static Semantic semanticOf(String name) {
        if (name == null) {
            return Semantic.UNKNOWN;
        }
        return switch (name) {
            case "iris_Vertex", "gl_Vertex", "vaPosition" -> Semantic.POSITION;
            case "iris_Color", "gl_Color", "vaColor" -> Semantic.COLOR;
            case "iris_MultiTexCoord0", "gl_MultiTexCoord0", "vaUV0", "vaUV" -> Semantic.TEXCOORD;
            case "iris_MultiTexCoord1", "gl_MultiTexCoord1", "vaUV1" -> Semantic.LIGHTMAP;
            case "iris_Normal", "gl_Normal", "vaNormal" -> Semantic.NORMAL;
            case "mc_midTexCoord" -> Semantic.MID_TEXCOORD;
            case "mc_Entity" -> Semantic.ENTITY_ID;
            case "iris_Entity", "iris_InstEntity" -> Semantic.ENTITY_INFO;
            case "at_tangent", "iris_Tangent" -> Semantic.TANGENT;
            default -> Semantic.UNKNOWN;
        };
    }

    /**
     * The converter's fixed location contract: the identity of a name-stripped
     * attribute, resolved from its surviving {@code Location} decoration. The
     * seats are held by construction - the transformers inject 0-4 and 10 with
     * explicit locations, and the pack lowering pins the attributes packs
     * declare themselves (5 mc_midTexCoord, 6 mc_Entity, 13 at_tangent) by name
     * before any free assignment. Locations outside the contract stay UNKNOWN.
     */
    private static Semantic semanticOfLocation(int location) {
        return switch (location) {
            case 0 -> Semantic.POSITION;
            case 1 -> Semantic.COLOR;
            case 2 -> Semantic.TEXCOORD;
            case 3 -> Semantic.LIGHTMAP;
            case 4 -> Semantic.NORMAL;
            case 5 -> Semantic.MID_TEXCOORD;
            case 6 -> Semantic.ENTITY_ID;
            case 10 -> Semantic.ENTITY_INFO;
            case 13 -> Semantic.TANGENT;
            default -> Semantic.UNKNOWN;
        };
    }

    /** Name first; the location contract only for a name that names nothing. */
    private static Semantic semanticOf(Attribute attribute) {
        Semantic byName = semanticOf(attribute.name());
        return byName != Semantic.UNKNOWN ? byName : semanticOfLocation(attribute.location());
    }

    /**
     * {@return how many triangle-list vertices the expansion of {@code vertexCount}
     * source vertices under {@code drawMode} produces, or {@code -1} when the mode has
     * no triangle equivalent the pack pipelines can draw}.
     */
    public static int topologyVertexCount(int drawMode, int vertexCount) {
        if (vertexCount <= 0) {
            return 0;
        }
        return switch (drawMode) {
            case GL_TRIANGLES -> vertexCount - (vertexCount % 3);
            // GL draws the complete quads and drops the incomplete final one,
            // exactly as GL_TRIANGLES drops its tail; fewer than four vertices
            // form no quad at all and stay refused.
            case GL_QUADS -> vertexCount >= 4 ? (vertexCount / 4) * 6 : -1;
            case GL_TRIANGLE_STRIP, GL_TRIANGLE_FAN, GL_POLYGON ->
                    vertexCount >= 3 ? (vertexCount - 2) * 3 : -1;
            case GL_QUAD_STRIP -> vertexCount >= 4 ? ((vertexCount - 2) / 2) * 6 : -1;
            default -> -1;
        };
    }

    /**
     * How many source vertices the topology expansion leaves undrawn: the tail of
     * an incomplete final primitive, the vertices GL itself would not draw. Strip,
     * fan and polygon modes consume every vertex; the floored modes drop their
     * remainder.
     */
    private static int droppedTailVertices(int drawMode, int vertexCount) {
        return switch (drawMode) {
            case GL_TRIANGLES -> vertexCount % 3;
            case GL_QUADS -> vertexCount % 4;
            case GL_QUAD_STRIP -> vertexCount >= 4 ? (vertexCount - 2) % 2 : 0;
            default -> 0;
        };
    }

    /** Writes the source-vertex index of expanded vertex {@code out} (the emitter's sequences). */
    private static int expandedIndex(int drawMode, int vertexCount, int out) {
        return switch (drawMode) {
            case GL_TRIANGLES, GL_QUADS -> {
                // Quads expand per quad as (0,1,2)(0,2,3); triangles are the identity.
                if (drawMode == GL_TRIANGLES) {
                    yield out;
                }
                int quad = out / 6;
                int within = out % 6;
                int pick = switch (within) {
                    case 0 -> 0;
                    case 1 -> 1;
                    case 2 -> 2;
                    case 3 -> 0;
                    case 4 -> 2;
                    default -> 3;
                };
                yield quad * 4 + pick;
            }
            case GL_TRIANGLE_FAN, GL_POLYGON -> {
                int tri = out / 3;
                int within = out % 3;
                yield within == 0 ? 0 : tri + within;
            }
            case GL_TRIANGLE_STRIP -> {
                int tri = out / 3;
                int within = out % 3;
                if ((tri & 1) == 0) {
                    yield tri + within;
                }
                // Odd triangles swap the first two vertices (the emitter's winding rule).
                yield tri + (within == 0 ? 1 : within == 1 ? 0 : 2);
            }
            case GL_QUAD_STRIP -> {
                int quad = out / 6;
                int within = out % 6;
                int a = quad * 2;
                int pick = switch (within) {
                    case 0 -> a;
                    case 1 -> a + 1;
                    case 2 -> a + 3;
                    case 3 -> a;
                    case 4 -> a + 3;
                    default -> a + 2;
                };
                yield pick;
            }
            default -> -1;
        };
    }

    /**
     * Repacks one captured draw. Returns null when the layout id is unknown or the draw
     * mode has no triangle expansion; the caller counts both as named skips.
     *
     * @param source      the captured vertex bytes (at least {@code stride * vertexCount})
     * @param formatId    the GL layout id of the captured vertices
     * @param vertexCount how many source vertices the draw carried
     * @param drawMode    the GL draw mode the draw was submitted with
     * @param attributes  the target program's reflected attributes, in packing order
     * @param entityId    the draw's entity/block id for {@code mc_Entity} (-1 when none)
     * @param constants   the draw's constant attribute values (never null; use
     *                    {@link DrawConstants#NONE})
     */
    public static Result repackExpanded(byte[] source, int formatId, int vertexCount,
                                        int drawMode, List<Attribute> attributes,
                                        int entityId, DrawConstants constants) {
        GlVertexLayout.Layout layout = GlVertexLayout.layout(formatId);
        int expanded = topologyVertexCount(drawMode, vertexCount);
        if (layout == null || expanded < 0 || source == null
                || source.length < (long) layout.strideBytes() * vertexCount) {
            return null;
        }
        int stride = expandedStrideBytes(attributes);
        if (stride == 0) {
            return null;
        }
        ByteBuffer in = ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer out = ByteBuffer.allocate(stride * Math.max(expanded, 0))
                .order(ByteOrder.LITTLE_ENDIAN);
        long[] outcome = new long[2];
        fillExpanded(in, out, layout, expanded, attributes, entityId, constants,
                drawMode, vertexCount, outcome);
        return new Result(out.array(), expanded, stride, outcome[0], (int) outcome[1],
                droppedTailVertices(drawMode, vertexCount));
    }

    /** The packed byte stride of one expanded vertex under {@code attributes} (0 when empty). */
    public static int expandedStrideBytes(List<Attribute> attributes) {
        int stride = 0;
        for (Attribute attribute : attributes) {
            stride += Math.max(1, Math.min(attribute.components(), 4)) * 4;
        }
        return stride;
    }

    /**
     * The byte size of one draw's expanded vertices, or -1 when the draw mode
     * has no triangle expansion or the attribute list packs to nothing: the
     * size a caller must reserve before {@link #repackExpandedInto} can write
     * without an intermediate array (pack conversion audit P0-4: the window
     * staging's mapped segment is the repack's only destination).
     */
    public static long expandedByteSize(int drawMode, int vertexCount,
                                        List<Attribute> attributes) {
        int expanded = topologyVertexCount(drawMode, vertexCount);
        int stride = expandedStrideBytes(attributes);
        if (expanded < 0 || stride == 0) {
            return -1L;
        }
        return (long) stride * expanded;
    }

    /**
     * As {@link #repackExpanded}, writing the expanded vertices straight into
     * {@code target} at {@code targetOffset} instead of a fresh array: the
     * same validation, the same bytes. Returns the expanded vertex count, or
     * -1 on any refusal {@code repackExpanded} would answer with null, and
     * when the target cannot hold the expanded bytes.
     */
    public static int repackExpandedInto(byte[] source, int formatId, int vertexCount,
                                         int drawMode, List<Attribute> attributes,
                                         int entityId, DrawConstants constants,
                                         MemorySegment target, long targetOffset) {
        GlVertexLayout.Layout layout = GlVertexLayout.layout(formatId);
        int expanded = topologyVertexCount(drawMode, vertexCount);
        if (layout == null || expanded < 0 || source == null || target == null
                || source.length < (long) layout.strideBytes() * vertexCount) {
            return -1;
        }
        int stride = expandedStrideBytes(attributes);
        long byteSize = (long) stride * Math.max(expanded, 0);
        if (stride == 0 || targetOffset < 0
                || byteSize > target.byteSize() - targetOffset) {
            return -1;
        }
        ByteBuffer in = ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer out = target.asSlice(targetOffset, byteSize).asByteBuffer()
                .order(ByteOrder.LITTLE_ENDIAN);
        fillExpanded(in, out, layout, expanded, attributes, entityId, constants,
                drawMode, vertexCount, null);
        return expanded;
    }

    /**
     * As {@link #repackExpanded}, writing the expanded vertices into the caller's
     * reusable {@code target} array at {@code targetOffset} instead of a fresh
     * array per draw (issue #444): a hot caller sizes one buffer with
     * {@link #expandedByteSize} and reuses it across draws. Returns the expanded
     * vertex count, or -1 on any refusal {@code repackExpanded} would answer
     * with null, and when the target cannot hold the expanded bytes.
     */
    public static int repackExpandedInto(byte[] source, int formatId, int vertexCount,
                                         int drawMode, List<Attribute> attributes,
                                         int entityId, DrawConstants constants,
                                         byte[] target, int targetOffset) {
        GlVertexLayout.Layout layout = GlVertexLayout.layout(formatId);
        int expanded = topologyVertexCount(drawMode, vertexCount);
        if (layout == null || expanded < 0 || source == null || target == null
                || source.length < (long) layout.strideBytes() * vertexCount) {
            return -1;
        }
        int stride = expandedStrideBytes(attributes);
        long byteSize = (long) stride * Math.max(expanded, 0);
        if (stride == 0 || targetOffset < 0
                || byteSize > (long) target.length - targetOffset) {
            return -1;
        }
        ByteBuffer in = ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer out = ByteBuffer.wrap(target, targetOffset, (int) byteSize)
                .order(ByteOrder.LITTLE_ENDIAN);
        fillExpanded(in, out, layout, expanded, attributes, entityId, constants,
                drawMode, vertexCount, null);
        return expanded;
    }

    /**
     * The shared fill of both repack forms: reads the captured vertices from
     * {@code in} and writes the expanded triangle list into {@code out}. When
     * {@code outcome} is non-null it receives the filled-attribute mask and
     * the unknown-attribute count the array form reports in its result.
     */
    private static void fillExpanded(ByteBuffer in, ByteBuffer out,
                                     GlVertexLayout.Layout layout, int expanded,
                                     List<Attribute> attributes, int entityId,
                                     DrawConstants constants, int drawMode,
                                     int vertexCount, long[] outcome) {
        long filledMask = 0L;
        int unknown = 0;
        Semantic[] semantics = new Semantic[attributes.size()];
        for (int i = 0; i < attributes.size(); i++) {
            semantics[i] = semanticOf(attributes.get(i));
            if (semantics[i] == Semantic.UNKNOWN) {
                unknown++;
            } else if (sourceAvailable(semantics[i], layout, constants)) {
                filledMask |= (1L << i);
            }
        }
        // Per-call caches for the two semantics whose value repeats across expanded
        // vertices (earlyS7 rank 7): a quad's MID_TEXCOORD centroid is one value for
        // all six expanded vertices of the quad, and a TANGENT's triangle frame (raw
        // T/B and geometric normal) is one value for the whole triangle - only the
        // orthogonalisation against each vertex's own smooth normal stays per vertex.
        RepackWork work = new RepackWork();
        boolean hasMid = false;
        for (Semantic semantic : semantics) {
            hasMid |= semantic == Semantic.MID_TEXCOORD;
        }
        if (hasMid && drawMode == GL_QUADS && vertexCount % 4 == 0 && vertexCount > 0) {
            work.midCentroids = new float[(vertexCount / 4) * 2];
            work.midFilled = new boolean[vertexCount / 4];
        }
        float[] scratch = new float[4];
        // Attribute-major fill (RX BSL CPU-other decomposition, 2026-12-06):
        // the window replay's per-vertex repack measured as the pack frame's
        // largest CPU seat (l2Repack p50 4.5 ms of a 6.8 ms packFinish on the
        // RX BSL leg), and the vertex-major form paid the semantic dispatch,
        // the scalar switch and the sequential-write bookkeeping once per
        // vertex per attribute. The fill now walks one attribute over all
        // expanded vertices before moving to the next: every byte lands at
        // the same offset the vertex-major form wrote (the field's offset
        // inside the vertex stride), the reads are the same reads in the
        // same per-attribute vertex order, and the two cross-vertex caches
        // (MID_TEXCOORD centroids, TANGENT frames) are pure functions of the
        // source quad / triangle, so the reordering changes no output byte.
        int stride = expandedStrideBytes(attributes);
        int outBase = out.position();
        int[] fieldOffsets = new int[attributes.size()];
        int fieldOffset = 0;
        for (int i = 0; i < attributes.size(); i++) {
            fieldOffsets[i] = fieldOffset;
            fieldOffset += Math.max(1, Math.min(attributes.get(i).components(), 4)) * 4;
        }
        // The fast paths read the source through its backing array (both
        // repack entries wrap the captured byte[] directly); a buffer with
        // no array keeps the generic loop below for every attribute.
        byte[] src = in.hasArray() ? in.array() : null;
        int srcOffset = in.arrayOffset();
        for (int i = 0; i < attributes.size(); i++) {
            Attribute attribute = attributes.get(i);
            int components = Math.max(1, Math.min(attribute.components(), 4));
            Semantic semantic = semantics[i];
            int fieldBase = outBase + fieldOffsets[i];
            // ENTITY_ID as an unsigned int must carry the id bit-exact, not rounded
            // through a float (ids above 2^24 would lose bits); write it directly.
            if (semantic == Semantic.ENTITY_ID && attribute.scalar() != Scalar.FLOAT) {
                for (int v = 0; v < expanded; v++) {
                    int p = fieldBase + v * stride;
                    out.putInt(p, entityId);
                    for (int c = 1; c < components; c++) {
                        out.putInt(p + c * 4, 0);
                    }
                }
                continue;
            }
            if (src != null && fillAttributeFast(src, srcOffset, layout, expanded,
                    drawMode, vertexCount, semantic, attribute.scalar(), components,
                    entityId, constants, work, out, fieldBase, stride, scratch)) {
                continue;
            }
            for (int v = 0; v < expanded; v++) {
                int sourceVertex = expandedIndex(drawMode, vertexCount, v);
                int sourceBase = sourceVertex * layout.strideBytes();
                readSemantic(semantic, in, layout, sourceBase, sourceVertex, v,
                        drawMode, vertexCount, entityId, constants, scratch, work);
                int p = fieldBase + v * stride;
                switch (attribute.scalar()) {
                    case FLOAT -> {
                        for (int c = 0; c < components; c++) {
                            out.putFloat(p + c * 4, scratch[c]);
                        }
                    }
                    case UINT, SINT -> {
                        for (int c = 0; c < components; c++) {
                            out.putInt(p + c * 4, Math.round(scratch[c]));
                        }
                    }
                }
            }
        }
        if (outcome != null) {
            outcome[0] = filledMask;
            outcome[1] = unknown;
        }
    }

    // ------------------------------------------------------------------
    // Fast per-attribute fills (RX BSL CPU-other decomposition, 2026-12-06).
    //
    // The generic loop above reads every value through a heap ByteBuffer
    // and a per-vertex semantic dispatch; the isolated benchmark of the
    // clouds draw's repack (format 8, 12,028 source vertices, the full
    // Iris attribute set) priced it at ~211 ns per expanded vertex, of
    // which the TANGENT semantic alone was ~93 (a boxed HashMap lookup and
    // two float[] allocations per vertex on top of the Jacobian math).
    // These fills walk the same attribute over all expanded vertices with
    // the source read through its backing byte[] via array view handles,
    // the field specs resolved once per attribute, and the TANGENT frames
    // held in a per-call array by expanded-triangle ordinal instead of a
    // hash map (the frame is a pure function of the triangle's source
    // triple, and a quad's fallback triangle is the quad's other expanded
    // triangle, so the array answers exactly what the map answered).
    // Every value is computed with the same arithmetic in the same order
    // as readSemantic / computeTangent, and lands at the same output
    // offset; the forms are byte-identical by construction.
    // ------------------------------------------------------------------

    private static final java.lang.invoke.VarHandle SRC_FLOATS =
            java.lang.invoke.MethodHandles.byteArrayViewVarHandle(
                    float[].class, ByteOrder.LITTLE_ENDIAN);
    private static final java.lang.invoke.VarHandle SRC_SHORTS =
            java.lang.invoke.MethodHandles.byteArrayViewVarHandle(
                    short[].class, ByteOrder.LITTLE_ENDIAN);

    private static float srcFloat(byte[] src, int index) {
        return (float) SRC_FLOATS.get(src, index);
    }

    private static int srcUShort(byte[] src, int index) {
        return ((short) SRC_SHORTS.get(src, index)) & 0xFFFF;
    }

    private static void writeComponents(ByteBuffer out, int p, Scalar scalar,
                                        float[] values, int components) {
        switch (scalar) {
            case FLOAT -> {
                for (int c = 0; c < components; c++) {
                    out.putFloat(p + c * 4, values[c]);
                }
            }
            case UINT, SINT -> {
                for (int c = 0; c < components; c++) {
                    out.putInt(p + c * 4, Math.round(values[c]));
                }
            }
        }
    }

    /** readTexCoord over the backing array; {@code out[2]} is the caller's to zero. */
    private static void texCoordIntoSrc(byte[] src, GlVertexLayout.Layout layout,
                                        int sourceBase, DrawConstants constants, float[] out) {
        GlVertexLayout.FieldSpec spec = layout.field(GlVertexLayout.Field.TEXCOORD);
        if (spec != null) {
            out[0] = srcFloat(src, sourceBase + spec.offsetBytes());
            out[1] = srcFloat(src, sourceBase + spec.offsetBytes() + 4);
        } else if (constants.texCoord() != null) {
            out[0] = constants.texCoord()[0];
            out[1] = constants.texCoord().length > 1 ? constants.texCoord()[1] : 0.0f;
        } else {
            // readTexCoord leaves the caller's zeroed scratch here; the
            // shared tmp / uvScratch must see the same zeros, not a
            // previous attribute's values.
            out[0] = 0.0f;
            out[1] = 0.0f;
        }
        out[3] = 1.0f;
    }

    private static void fillTexCoordFast(byte[] src, int srcOffset,
                                         GlVertexLayout.Layout layout, int expanded,
                                         int drawMode, int vertexCount, Scalar scalar,
                                         int components, DrawConstants constants,
                                         ByteBuffer out, int fieldBase, int stride,
                                         float[] tmp) {
        int layoutStride = layout.strideBytes();
        tmp[2] = 0.0f;
        for (int v = 0; v < expanded; v++) {
            int sb = srcOffset + expandedIndex(drawMode, vertexCount, v) * layoutStride;
            texCoordIntoSrc(src, layout, sb, constants, tmp);
            writeComponents(out, fieldBase + v * stride, scalar, tmp, components);
        }
    }

    /**
     * The specialised fill of one attribute; false when the semantic has
     * no specialised form (UNKNOWN), in which case the generic loop runs.
     */
    private static boolean fillAttributeFast(byte[] src, int srcOffset,
                                             GlVertexLayout.Layout layout, int expanded,
                                             int drawMode, int vertexCount,
                                             Semantic semantic, Scalar scalar,
                                             int components, int entityId,
                                             DrawConstants constants, RepackWork work,
                                             ByteBuffer out, int fieldBase, int stride,
                                             float[] tmp) {
        int layoutStride = layout.strideBytes();
        switch (semantic) {
            case POSITION -> {
                for (int v = 0; v < expanded; v++) {
                    int sb = srcOffset + expandedIndex(drawMode, vertexCount, v) * layoutStride;
                    tmp[0] = srcFloat(src, sb);
                    tmp[1] = srcFloat(src, sb + 4);
                    tmp[2] = srcFloat(src, sb + 8);
                    tmp[3] = 1.0f;
                    writeComponents(out, fieldBase + v * stride, scalar, tmp, components);
                }
                return true;
            }
            case COLOR -> {
                GlVertexLayout.FieldSpec spec = layout.field(GlVertexLayout.Field.COLOR);
                float[] constant = constants.color();
                for (int v = 0; v < expanded; v++) {
                    if (spec != null) {
                        int off = srcOffset
                                + expandedIndex(drawMode, vertexCount, v) * layoutStride
                                + spec.offsetBytes();
                        for (int c = 0; c < 4; c++) {
                            tmp[c] = (src[off + c] & 0xFF) / 255.0f;
                        }
                    } else if (constant != null) {
                        for (int c = 0; c < 4; c++) {
                            tmp[c] = c < constant.length ? constant[c] : 0.0f;
                        }
                        if (constant.length < 4) {
                            tmp[3] = 1.0f;
                        }
                    } else {
                        tmp[0] = 1.0f;
                        tmp[1] = 1.0f;
                        tmp[2] = 1.0f;
                        tmp[3] = 1.0f;
                    }
                    writeComponents(out, fieldBase + v * stride, scalar, tmp, components);
                }
                return true;
            }
            case TEXCOORD -> {
                fillTexCoordFast(src, srcOffset, layout, expanded, drawMode, vertexCount,
                        scalar, components, constants, out, fieldBase, stride, tmp);
                return true;
            }
            case LIGHTMAP -> {
                GlVertexLayout.FieldSpec spec = layout.field(GlVertexLayout.Field.LIGHTMAP);
                float[] constant = constants.lightmap();
                tmp[2] = 0.0f;
                tmp[3] = 1.0f;
                for (int v = 0; v < expanded; v++) {
                    if (spec != null) {
                        int off = srcOffset
                                + expandedIndex(drawMode, vertexCount, v) * layoutStride
                                + spec.offsetBytes();
                        tmp[0] = srcUShort(src, off);
                        tmp[1] = srcUShort(src, off + 2);
                    } else if (constant != null) {
                        tmp[0] = constant[0];
                        tmp[1] = constant.length > 1 ? constant[1] : 0.0f;
                    } else {
                        tmp[0] = 0.0f;
                        tmp[1] = 0.0f;
                    }
                    writeComponents(out, fieldBase + v * stride, scalar, tmp, components);
                }
                return true;
            }
            case NORMAL -> {
                GlVertexLayout.FieldSpec spec = layout.field(GlVertexLayout.Field.NORMAL);
                tmp[3] = 0.0f;
                for (int v = 0; v < expanded; v++) {
                    if (spec == null) {
                        tmp[0] = 0.0f;
                        tmp[1] = 0.0f;
                        tmp[2] = 0.0f;
                    } else if (spec.storage() == GlVertexLayout.Storage.FLOAT32) {
                        int off = srcOffset
                                + expandedIndex(drawMode, vertexCount, v) * layoutStride
                                + spec.offsetBytes();
                        tmp[0] = srcFloat(src, off);
                        tmp[1] = srcFloat(src, off + 4);
                        tmp[2] = srcFloat(src, off + 8);
                    } else {
                        int off = srcOffset
                                + expandedIndex(drawMode, vertexCount, v) * layoutStride
                                + spec.offsetBytes();
                        for (int c = 0; c < 3; c++) {
                            float value = src[off + c] / 127.0f;
                            tmp[c] = Math.max(-1.0f, Math.min(1.0f, value));
                        }
                    }
                    writeComponents(out, fieldBase + v * stride, scalar, tmp, components);
                }
                return true;
            }
            case MID_TEXCOORD -> {
                if (drawMode == GL_QUADS && vertexCount >= 4) {
                    tmp[2] = 0.0f;
                    tmp[3] = 0.0f;
                    for (int v = 0; v < expanded; v++) {
                        int sourceVertex = expandedIndex(drawMode, vertexCount, v);
                        int quad = sourceVertex / 4;
                        if (work.midCentroids != null && !work.midFilled[quad]) {
                            int quadBase = quad * 4;
                            float acc0 = 0.0f;
                            float acc1 = 0.0f;
                            for (int k = 0; k < 4; k++) {
                                texCoordIntoSrc(src, layout,
                                        srcOffset + (quadBase + k) * layoutStride,
                                        constants, work.uvScratch);
                                acc0 += work.uvScratch[0];
                                acc1 += work.uvScratch[1];
                            }
                            work.midCentroids[quad * 2] = acc0 / 4.0f;
                            work.midCentroids[quad * 2 + 1] = acc1 / 4.0f;
                            work.midFilled[quad] = true;
                        }
                        if (work.midCentroids != null) {
                            tmp[0] = work.midCentroids[quad * 2];
                            tmp[1] = work.midCentroids[quad * 2 + 1];
                        } else {
                            int quadBase = quad * 4;
                            float acc0 = 0.0f;
                            float acc1 = 0.0f;
                            for (int k = 0; k < 4; k++) {
                                texCoordIntoSrc(src, layout,
                                        srcOffset + (quadBase + k) * layoutStride,
                                        constants, work.uvScratch);
                                acc0 += work.uvScratch[0];
                                acc1 += work.uvScratch[1];
                            }
                            tmp[0] = acc0 / 4.0f;
                            tmp[1] = acc1 / 4.0f;
                        }
                        writeComponents(out, fieldBase + v * stride, scalar, tmp, components);
                    }
                } else {
                    fillTexCoordFast(src, srcOffset, layout, expanded, drawMode, vertexCount,
                            scalar, components, constants, out, fieldBase, stride, tmp);
                }
                return true;
            }
            case ENTITY_ID -> {
                tmp[0] = entityId;
                tmp[1] = 0.0f;
                tmp[2] = 0.0f;
                tmp[3] = 0.0f;
                for (int v = 0; v < expanded; v++) {
                    writeComponents(out, fieldBase + v * stride, scalar, tmp, components);
                }
                return true;
            }
            case ENTITY_INFO -> {
                tmp[0] = entityId < 0 ? 1.0f : entityId / 65535.0f;
                tmp[1] = 1.0f;
                tmp[2] = 1.0f;
                tmp[3] = 1.0f;
                for (int v = 0; v < expanded; v++) {
                    writeComponents(out, fieldBase + v * stride, scalar, tmp, components);
                }
                return true;
            }
            case TANGENT -> {
                int triCount = Math.max(expanded / 3, 1);
                TriangleFrame[] frames = new TriangleFrame[triCount];
                boolean[] frameDone = new boolean[triCount];
                float[] normal = new float[3];
                for (int v = 0; v < expanded; v++) {
                    int sourceVertex = expandedIndex(drawMode, vertexCount, v);
                    boolean hasNormal = vertexNormalSrc(src, srcOffset, layout,
                            sourceVertex, normal);
                    tangentSrc(src, srcOffset, layout, v, drawMode, vertexCount,
                            frames, frameDone, hasNormal ? normal : null, tmp);
                    writeComponents(out, fieldBase + v * stride, scalar, tmp, components);
                }
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    /** vertexNormal over the backing array; false when it would answer null. */
    private static boolean vertexNormalSrc(byte[] src, int srcOffset,
                                           GlVertexLayout.Layout layout, int sourceVertex,
                                           float[] n) {
        GlVertexLayout.FieldSpec spec = layout.field(GlVertexLayout.Field.NORMAL);
        if (spec == null) {
            return false;
        }
        int at = srcOffset + sourceVertex * layout.strideBytes() + spec.offsetBytes();
        float x;
        float y;
        float z;
        if (spec.storage() == GlVertexLayout.Storage.FLOAT32) {
            x = srcFloat(src, at);
            y = srcFloat(src, at + 4);
            z = srcFloat(src, at + 8);
        } else {
            x = Math.max(-1.0f, Math.min(1.0f, src[at] / 127.0f));
            y = Math.max(-1.0f, Math.min(1.0f, src[at + 1] / 127.0f));
            z = Math.max(-1.0f, Math.min(1.0f, src[at + 2] / 127.0f));
        }
        float lengthSq = x * x + y * y + z * z;
        if (lengthSq < 1.0e-12f) {
            return false;
        }
        float inv = 1.0f / (float) Math.sqrt(lengthSq);
        n[0] = x * inv;
        n[1] = y * inv;
        n[2] = z * inv;
        return true;
    }

    /** triangleFrame over the backing array; the arithmetic is the map form's own. */
    private static TriangleFrame triangleFrameSrc(byte[] src, int srcOffset,
                                                  GlVertexLayout.Layout layout,
                                                  int i0, int i1, int i2) {
        int stride = layout.strideBytes();
        GlVertexLayout.FieldSpec uvSpec = layout.field(GlVertexLayout.Field.TEXCOORD);
        int b0 = srcOffset + i0 * stride;
        int b1 = srcOffset + i1 * stride;
        int b2 = srcOffset + i2 * stride;
        float e1x = srcFloat(src, b1) - srcFloat(src, b0);
        float e1y = srcFloat(src, b1 + 4) - srcFloat(src, b0 + 4);
        float e1z = srcFloat(src, b1 + 8) - srcFloat(src, b0 + 8);
        float e2x = srcFloat(src, b2) - srcFloat(src, b0);
        float e2y = srcFloat(src, b2 + 4) - srcFloat(src, b0 + 4);
        float e2z = srcFloat(src, b2 + 8) - srcFloat(src, b0 + 8);
        float d1x = srcFloat(src, b1 + uvSpec.offsetBytes())
                - srcFloat(src, b0 + uvSpec.offsetBytes());
        float d1y = srcFloat(src, b1 + uvSpec.offsetBytes() + 4)
                - srcFloat(src, b0 + uvSpec.offsetBytes() + 4);
        float d2x = srcFloat(src, b2 + uvSpec.offsetBytes())
                - srcFloat(src, b0 + uvSpec.offsetBytes());
        float d2y = srcFloat(src, b2 + uvSpec.offsetBytes() + 4)
                - srcFloat(src, b0 + uvSpec.offsetBytes() + 4);
        float det = d1x * d2y - d2x * d1y;
        if (Math.abs(det) < 1.0e-12f) {
            return null;
        }
        float r = 1.0f / det;
        float[] t = {(e1x * d2y - e2x * d1y) * r,
                (e1y * d2y - e2y * d1y) * r,
                (e1z * d2y - e2z * d1y) * r};
        float[] b = {(-e1x * d2x + e2x * d1x) * r,
                (-e1y * d2x + e2y * d1x) * r,
                (-e1z * d2x + e2z * d1x) * r};
        return new TriangleFrame(t, b, geometricNormal(e1x, e1y, e1z, e2x, e2y, e2z));
    }

    private static TriangleFrame frameAtSrc(TriangleFrame[] frames, boolean[] frameDone,
                                            int tri, byte[] src, int srcOffset,
                                            GlVertexLayout.Layout layout, int drawMode,
                                            int vertexCount) {
        if (!frameDone[tri]) {
            frameDone[tri] = true;
            frames[tri] = triangleFrameSrc(src, srcOffset, layout,
                    expandedIndex(drawMode, vertexCount, tri * 3),
                    expandedIndex(drawMode, vertexCount, tri * 3 + 1),
                    expandedIndex(drawMode, vertexCount, tri * 3 + 2));
        }
        return frames[tri];
    }

    /**
     * The orthogonalisation half of tangentFromTriangle over a cached frame;
     * true when the frame carried a tangent for this vertex into {@code out}.
     */
    private static boolean orthogonalisedSrc(TriangleFrame frame, float[] vertexNormal,
                                             float[] out) {
        if (frame == null) {
            return false;
        }
        float[] n = vertexNormal != null ? vertexNormal : frame.geometricNormal;
        if (n == null) {
            return false;
        }
        float tx = frame.rawTangent[0];
        float ty = frame.rawTangent[1];
        float tz = frame.rawTangent[2];
        float dotNT = n[0] * tx + n[1] * ty + n[2] * tz;
        float ox = tx - n[0] * dotNT;
        float oy = ty - n[1] * dotNT;
        float oz = tz - n[2] * dotNT;
        float orthoLengthSq = ox * ox + oy * oy + oz * oz;
        if (orthoLengthSq < 1.0e-12f) {
            return false;
        }
        float inv = 1.0f / (float) Math.sqrt(orthoLengthSq);
        float t0 = ox * inv;
        float t1 = oy * inv;
        float t2 = oz * inv;
        float cx = t1 * n[2] - t2 * n[1];
        float cy = t2 * n[0] - t0 * n[2];
        float cz = t0 * n[1] - t1 * n[0];
        float w = cx * frame.rawBitangent[0] + cy * frame.rawBitangent[1]
                + cz * frame.rawBitangent[2] < 0.0f ? -1.0f : 1.0f;
        out[0] = t0;
        out[1] = t1;
        out[2] = t2;
        out[3] = w;
        return true;
    }

    /** computeTangent over the backing array; always fills {@code out}. */
    private static void tangentSrc(byte[] src, int srcOffset,
                                   GlVertexLayout.Layout layout, int expandedVertex,
                                   int drawMode, int vertexCount,
                                   TriangleFrame[] frames, boolean[] frameDone,
                                   float[] vertexNormal, float[] out) {
        boolean carried = false;
        if (layout.field(GlVertexLayout.Field.TEXCOORD) != null) {
            int tri = expandedVertex / 3;
            carried = orthogonalisedSrc(
                    frameAtSrc(frames, frameDone, tri, src, srcOffset, layout,
                            drawMode, vertexCount),
                    vertexNormal, out);
            if (!carried && drawMode == GL_QUADS) {
                int other = (tri & 1) == 0 ? tri + 1 : tri - 1;
                carried = orthogonalisedSrc(
                        frameAtSrc(frames, frameDone, other, src, srcOffset, layout,
                                drawMode, vertexCount),
                        vertexNormal, out);
            }
        }
        if (!carried) {
            fallbackTangentSrc(src, srcOffset, layout, expandedVertex, drawMode,
                    vertexCount, vertexNormal, out);
        }
    }

    /** fallbackTangent over the backing array. */
    private static void fallbackTangentSrc(byte[] src, int srcOffset,
                                           GlVertexLayout.Layout layout, int expandedVertex,
                                           int drawMode, int vertexCount,
                                           float[] normal, float[] out) {
        float[] n = normal;
        if (n == null) {
            int stride = layout.strideBytes();
            int tri = expandedVertex / 3;
            int b0 = srcOffset + expandedIndex(drawMode, vertexCount, tri * 3) * stride;
            int b1 = srcOffset + expandedIndex(drawMode, vertexCount, tri * 3 + 1) * stride;
            int b2 = srcOffset + expandedIndex(drawMode, vertexCount, tri * 3 + 2) * stride;
            n = geometricNormal(
                    srcFloat(src, b1) - srcFloat(src, b0),
                    srcFloat(src, b1 + 4) - srcFloat(src, b0 + 4),
                    srcFloat(src, b1 + 8) - srcFloat(src, b0 + 8),
                    srcFloat(src, b2) - srcFloat(src, b0),
                    srcFloat(src, b2 + 4) - srcFloat(src, b0 + 4),
                    srcFloat(src, b2 + 8) - srcFloat(src, b0 + 8));
        }
        if (n == null) {
            out[0] = 1.0f;
            out[1] = 0.0f;
            out[2] = 0.0f;
            out[3] = 1.0f;
            return;
        }
        float refX = Math.abs(n[0]) < 0.9f ? 1.0f : 0.0f;
        float refZ = Math.abs(n[0]) < 0.9f ? 0.0f : 1.0f;
        float cx = -refZ * n[1];
        float cy = refZ * n[0] - refX * n[2];
        float cz = refX * n[1];
        float inv = 1.0f / (float) Math.sqrt(cx * cx + cy * cy + cz * cz);
        out[0] = cx * inv;
        out[1] = cy * inv;
        out[2] = cz * inv;
        out[3] = 1.0f;
    }

    private static boolean sourceAvailable(Semantic semantic, GlVertexLayout.Layout layout,
                                           DrawConstants constants) {
        return switch (semantic) {
            case POSITION -> true;
            case COLOR -> layout.field(GlVertexLayout.Field.COLOR) != null
                    || constants.color() != null;
            case TEXCOORD -> layout.field(GlVertexLayout.Field.TEXCOORD) != null
                    || constants.texCoord() != null;
            case LIGHTMAP -> layout.field(GlVertexLayout.Field.LIGHTMAP) != null
                    || constants.lightmap() != null;
            case NORMAL -> layout.field(GlVertexLayout.Field.NORMAL) != null;
            case MID_TEXCOORD -> layout.field(GlVertexLayout.Field.TEXCOORD) != null
                    || constants.texCoord() != null;
            case TANGENT -> layout.field(GlVertexLayout.Field.TEXCOORD) != null;
            case ENTITY_ID, ENTITY_INFO -> true;
            case UNKNOWN -> false;
        };
    }

    /** Reads one semantic field of one source vertex into {@code out} (4 components). */
    private static void readSemantic(Semantic semantic, ByteBuffer in,
                                     GlVertexLayout.Layout layout, int sourceBase,
                                     int sourceVertex, int expandedVertex, int drawMode,
                                     int vertexCount,
                                     int entityId, DrawConstants constants, float[] out,
                                     RepackWork work) {
        out[0] = 0.0f;
        out[1] = 0.0f;
        out[2] = 0.0f;
        out[3] = 0.0f;
        switch (semantic) {
            case POSITION -> {
                out[0] = in.getFloat(sourceBase);
                out[1] = in.getFloat(sourceBase + 4);
                out[2] = in.getFloat(sourceBase + 8);
                out[3] = 1.0f;
            }
            case COLOR -> {
                GlVertexLayout.FieldSpec spec = layout.field(GlVertexLayout.Field.COLOR);
                if (spec != null) {
                    for (int c = 0; c < 4; c++) {
                        out[c] = (in.get(sourceBase + spec.offsetBytes() + c) & 0xFF) / 255.0f;
                    }
                } else if (constants.color() != null) {
                    float[] color = constants.color();
                    System.arraycopy(color, 0, out, 0, Math.min(4, color.length));
                    if (color.length < 4) {
                        // GL fills the components a constant does not carry with
                        // (0, 0, 1): the unwritten components keep the zero
                        // initialisation above, and alpha is 1 - a colour constant
                        // of three components must not fall to the fully
                        // transparent alpha 0 the zero fill alone would leave.
                        out[3] = 1.0f;
                    }
                } else {
                    out[0] = 1.0f;
                    out[1] = 1.0f;
                    out[2] = 1.0f;
                    out[3] = 1.0f;
                }
            }
            case TEXCOORD -> readTexCoord(in, layout, sourceBase, constants, out);
            case LIGHTMAP -> {
                GlVertexLayout.FieldSpec spec = layout.field(GlVertexLayout.Field.LIGHTMAP);
                if (spec != null) {
                    // Raw Minecraft light values (0..240), the space the terrain
                    // path emits and the constants below already travel in; the
                    // lightmap texture matrix performs the only normalisation.
                    out[0] = in.getShort(sourceBase + spec.offsetBytes()) & 0xFFFF;
                    out[1] = in.getShort(sourceBase + spec.offsetBytes() + 2) & 0xFFFF;
                } else if (constants.lightmap() != null) {
                    out[0] = constants.lightmap()[0];
                    out[1] = constants.lightmap().length > 1 ? constants.lightmap()[1] : 0.0f;
                }
                // The lightmap texture matrix is applied to this attribute as
                // matrix * vec4(lm, 0, 1) everywhere it is consumed (the GL
                // default w, and the form the transformer's own substitutions
                // write); a zero w would drop the matrix's bias column and
                // with it the texel-centre offset the matrix exists for.
                out[3] = 1.0f;
            }
            case NORMAL -> {
                GlVertexLayout.FieldSpec spec = layout.field(GlVertexLayout.Field.NORMAL);
                if (spec != null) {
                    if (spec.storage() == GlVertexLayout.Storage.FLOAT32) {
                        out[0] = in.getFloat(sourceBase + spec.offsetBytes());
                        out[1] = in.getFloat(sourceBase + spec.offsetBytes() + 4);
                        out[2] = in.getFloat(sourceBase + spec.offsetBytes() + 8);
                    } else {
                        for (int c = 0; c < 3; c++) {
                            float value = in.get(sourceBase + spec.offsetBytes() + c) / 127.0f;
                            out[c] = Math.max(-1.0f, Math.min(1.0f, value));
                        }
                    }
                }
            }
            case MID_TEXCOORD -> {
                // The quad's own centroid where the draw is a quad stream (the value the
                // attribute names); the vertex's own coordinate everywhere else. The
                // centroid is computed once per quad and cached in the call's work:
                // all six expanded vertices of a quad read the same two floats. The
                // gate is vertexCount >= 4 (audit435's form): expansion only emits
                // vertices of complete quads, so the centroid is well-defined for
                // every emitted vertex even when the stream's tail vertices form
                // no quad and are dropped.
                if (drawMode == GL_QUADS && vertexCount >= 4) {
                    int quad = sourceVertex / 4;
                    if (work.midCentroids != null && !work.midFilled[quad]) {
                        int quadBase = quad * 4;
                        float acc0 = 0.0f;
                        float acc1 = 0.0f;
                        for (int k = 0; k < 4; k++) {
                            readTexCoord(in, layout, (quadBase + k) * layout.strideBytes(),
                                    constants, work.uvScratch);
                            acc0 += work.uvScratch[0];
                            acc1 += work.uvScratch[1];
                        }
                        work.midCentroids[quad * 2] = acc0 / 4.0f;
                        work.midCentroids[quad * 2 + 1] = acc1 / 4.0f;
                        work.midFilled[quad] = true;
                    }
                    if (work.midCentroids != null) {
                        out[0] = work.midCentroids[quad * 2];
                        out[1] = work.midCentroids[quad * 2 + 1];
                    } else {
                        // Unreachable from repackExpanded (it provisions the cache
                        // whenever this form can occur); kept so the branch stays
                        // correct if a future caller reaches it unprovisioned.
                        int quadBase = quad * 4;
                        float acc0 = 0.0f;
                        float acc1 = 0.0f;
                        for (int k = 0; k < 4; k++) {
                            readTexCoord(in, layout, (quadBase + k) * layout.strideBytes(),
                                    constants, work.uvScratch);
                            acc0 += work.uvScratch[0];
                            acc1 += work.uvScratch[1];
                        }
                        out[0] = acc0 / 4.0f;
                        out[1] = acc1 / 4.0f;
                    }
                } else {
                    readTexCoord(in, layout, sourceBase, constants, out);
                }
            }
            case ENTITY_ID -> {
                // The float view of the id; integer scalars are rewritten bit-exact by
                // the caller, so ids above 2^24 keep their bits there.
                out[0] = entityId;
            }
            case ENTITY_INFO -> {
                // The converter's iris_Entity vector: the vertex stage decodes
                // round(component * 65535) with 65535 itself meaning "no id", so the
                // entity id travels normalised and the two ids the repack does not
                // carry (block entity, rendered item) are written as the none seat.
                out[0] = entityId < 0 ? 1.0f : entityId / 65535.0f;
                out[1] = 1.0f;
                out[2] = 1.0f;
                out[3] = 1.0f;
            }
            case TANGENT ->
                // A per-triangle tangent from positions and UVs where both exist;
                // a named normal-orthogonal fallback otherwise (see computeTangentInto).
                // Written straight into the caller's scratch: no per-vertex array (issue #444).
                computeTangentInto(in, layout, expandedVertex, sourceVertex,
                        drawMode, vertexCount, work, out);
            case UNKNOWN -> {
            }
        }
    }

    private static void readTexCoord(ByteBuffer in, GlVertexLayout.Layout layout,
                                     int sourceBase, DrawConstants constants, float[] out) {
        GlVertexLayout.FieldSpec spec = layout.field(GlVertexLayout.Field.TEXCOORD);
        if (spec != null) {
            out[0] = in.getFloat(sourceBase + spec.offsetBytes());
            out[1] = in.getFloat(sourceBase + spec.offsetBytes() + 4);
        } else if (constants.texCoord() != null) {
            out[0] = constants.texCoord()[0];
            out[1] = constants.texCoord().length > 1 ? constants.texCoord()[1] : 0.0f;
        }
        // A texture coordinate's w is 1 (the GL default and the value the fixed path
        // works in); leaving the zero-initialised 0 here would collapse every
        // projective or w-divided lookup the pack performs on this attribute.
        out[3] = 1.0f;
    }

    /**
     * The tangent of one expanded vertex (Neon at_tangent ruling, Wave 3), computed
     * from the expanded triangle the vertex belongs to: {@code T} and {@code B} come
     * from the triangle's position/UV Jacobian, {@code T} is Gram-Schmidt
     * orthogonalised against the vertex normal {@code N} (the layout's smooth normal
     * when it carries one, else the triangle's geometric normal), and {@code w} is
     * the handedness the packs' TBN reconstruction
     * ({@code cross(T, N) * w} parallel to {@code +B}) requires:
     * {@code w = -1} exactly when {@code (T x N) . B < 0}.
     * <p>
     * The pre-ruling form read {@code w} off the UV determinant's sign, which is the
     * negation of this rule (the cyclic triple-product identity), restricted the
     * computation to {@code GL_QUADS}, and returned a constant {@code (1,0,0,1)} for
     * everything else - a vector parallel to the normal of every X-facing surface,
     * which the packs' {@code cross(T, N)} then normalised into NaN. Degenerate
     * inputs (no UV field, a collapsed UV Jacobian, a tangent that vanishes against
     * the normal) now take the named fallback of {@link #fallbackTangentInto}: a unit
     * vector orthogonal to {@code N}, never a constant axis.
     */
    private static void computeTangentInto(ByteBuffer in, GlVertexLayout.Layout layout,
                                           int expandedVertex, int sourceVertex,
                                           int drawMode, int vertexCount, RepackWork work,
                                           float[] out) {
        boolean hasNormal = vertexNormalInto(in, layout, sourceVertex, work.normal);
        boolean done = false;
        if (layout.field(GlVertexLayout.Field.TEXCOORD) != null) {
            int tri = expandedVertex / 3;
            // Expanded vertices are visited in order, so each triangle is entered
            // exactly once as a run of three: the Jacobian frame is computed once
            // per triangle (issue #444 acceptance item 2) and kept in the call's
            // scratch, replacing the per-vertex map lookup and array returns.
            if (work.frameTri != tri) {
                work.frameTri = tri;
                work.frameValid = triangleFrameInto(in, layout,
                        expandedIndex(drawMode, vertexCount, tri * 3),
                        expandedIndex(drawMode, vertexCount, tri * 3 + 1),
                        expandedIndex(drawMode, vertexCount, tri * 3 + 2),
                        work.frame);
            }
            if (work.frameValid) {
                done = tangentFromFrame(work.frame, work.normal, hasNormal, out);
            }
            if (!done && drawMode == GL_QUADS) {
                // One triangle of the quad is degenerate (a repeated corner or
                // collapsed UVs); the quad's other triangle spans the same face.
                int quadBase = (tri / 2) * 4;
                boolean altValid = (tri & 1) == 0
                        ? triangleFrameInto(in, layout, quadBase, quadBase + 2, quadBase + 3,
                                work.altFrame)
                        : triangleFrameInto(in, layout, quadBase, quadBase + 1, quadBase + 2,
                                work.altFrame);
                if (altValid) {
                    done = tangentFromFrame(work.altFrame, work.normal, hasNormal, out);
                }
            }
        }
        if (!done) {
            fallbackTangentInto(in, layout, expandedVertex, drawMode, vertexCount,
                    work.normal, hasNormal, work, out);
        }
    }

    /**
     * The tangent of one expanded triangle (source indices {@code i0, i1, i2}) for
     * one vertex, or null when the triangle cannot carry one for that vertex: a
     * degenerate UV Jacobian, a degenerate geometric normal with no vertex normal
     * to take its place, or a raw tangent that vanishes under orthogonalisation.
     * {@code vertexNormal} is the current vertex's smooth normal when the layout
     * carries one; the triangle's geometric normal replaces it otherwise, so
     * smooth-normal draws keep {@code dot(T, N) == 0} against the normal the pack
     * actually reads.
     * <p>
     * The triangle's frame is computed once per triangle and cached in the call's
     * work (earlyS7 rank 7); only the orthogonalisation against the vertex's own
     * normal runs per vertex, with the same arithmetic in the same order as the
     * uncached form, so the values are bit-identical.
     */
    private static boolean tangentFromFrame(TriangleFrame frame, float[] vertexNormal,
                                            boolean hasVertexNormal, float[] out) {
        float nx;
        float ny;
        float nz;
        if (hasVertexNormal) {
            nx = vertexNormal[0];
            ny = vertexNormal[1];
            nz = vertexNormal[2];
        } else if (frame.hasGeometricNormal) {
            nx = frame.gnx;
            ny = frame.gny;
            nz = frame.gnz;
        } else {
            return false;
        }
        float tx = frame.tx;
        float ty = frame.ty;
        float tz = frame.tz;
        float dotNT = nx * tx + ny * ty + nz * tz;
        float ox = tx - nx * dotNT;
        float oy = ty - ny * dotNT;
        float oz = tz - nz * dotNT;
        float orthoLengthSq = ox * ox + oy * oy + oz * oz;
        if (orthoLengthSq < 1.0e-12f) {
            return false;
        }
        float inv = 1.0f / (float) Math.sqrt(orthoLengthSq);
        float ux = ox * inv;
        float uy = oy * inv;
        float uz = oz * inv;
        float cx = uy * nz - uz * ny;
        float cy = uz * nx - ux * nz;
        float cz = ux * ny - uy * nx;
        float w = cx * frame.bx + cy * frame.by + cz * frame.bz < 0.0f ? -1.0f : 1.0f;
        out[0] = ux;
        out[1] = uy;
        out[2] = uz;
        out[3] = w;
        return true;
    }

    /**
     * Computes one triangle's vertex-independent tangent frame into {@code frame}:
     * the raw (unnormalised, un-orthogonalised) T and B of its position/UV Jacobian
     * and its geometric normal. Returns false when the UV Jacobian is degenerate -
     * the triangle then carries no tangent for any vertex. All values travel as
     * primitive fields and locals: no per-triangle or per-vertex array (issue #444).
     */
    private static boolean triangleFrameInto(ByteBuffer in, GlVertexLayout.Layout layout,
                                             int i0, int i1, int i2, TriangleFrame frame) {
        int stride = layout.strideBytes();
        GlVertexLayout.FieldSpec uvSpec = layout.field(GlVertexLayout.Field.TEXCOORD);
        // The position field heads every layout.
        float p0x = in.getFloat(i0 * stride);
        float p0y = in.getFloat(i0 * stride + 4);
        float p0z = in.getFloat(i0 * stride + 8);
        float e1x = in.getFloat(i1 * stride) - p0x;
        float e1y = in.getFloat(i1 * stride + 4) - p0y;
        float e1z = in.getFloat(i1 * stride + 8) - p0z;
        float e2x = in.getFloat(i2 * stride) - p0x;
        float e2y = in.getFloat(i2 * stride + 4) - p0y;
        float e2z = in.getFloat(i2 * stride + 8) - p0z;
        float d1x = in.getFloat(i1 * stride + uvSpec.offsetBytes())
                - in.getFloat(i0 * stride + uvSpec.offsetBytes());
        float d1y = in.getFloat(i1 * stride + uvSpec.offsetBytes() + 4)
                - in.getFloat(i0 * stride + uvSpec.offsetBytes() + 4);
        float d2x = in.getFloat(i2 * stride + uvSpec.offsetBytes())
                - in.getFloat(i0 * stride + uvSpec.offsetBytes());
        float d2y = in.getFloat(i2 * stride + uvSpec.offsetBytes() + 4)
                - in.getFloat(i0 * stride + uvSpec.offsetBytes() + 4);
        float det = d1x * d2y - d2x * d1y;
        if (Math.abs(det) < 1.0e-12f) {
            return false;
        }
        float r = 1.0f / det;
        frame.tx = (e1x * d2y - e2x * d1y) * r;
        frame.ty = (e1y * d2y - e2y * d1y) * r;
        frame.tz = (e1z * d2y - e2z * d1y) * r;
        frame.bx = (-e1x * d2x + e2x * d1x) * r;
        frame.by = (-e1y * d2x + e2y * d1x) * r;
        frame.bz = (-e1z * d2x + e2z * d1x) * r;
        float gx = e1y * e2z - e1z * e2y;
        float gy = e1z * e2x - e1x * e2z;
        float gz = e1x * e2y - e1y * e2x;
        float lengthSq = gx * gx + gy * gy + gz * gz;
        frame.hasGeometricNormal = lengthSq >= 1.0e-12f;
        if (frame.hasGeometricNormal) {
            float inv = 1.0f / (float) Math.sqrt(lengthSq);
            frame.gnx = gx * inv;
            frame.gny = gy * inv;
            frame.gnz = gz * inv;
        }
        return true;
    }

    /** One triangle's scratch tangent frame (see {@link #triangleFrameInto}). */
    private static final class TriangleFrame {
        /** Raw (unnormalised, un-orthogonalised) T of the position/UV Jacobian. */
        float tx;
        float ty;
        float tz;
        /** Raw B of the same Jacobian. */
        float bx;
        float by;
        float bz;
        /** The normalised geometric normal; meaningful only when {@link #hasGeometricNormal}. */
        float gnx;
        float gny;
        float gnz;
        boolean hasGeometricNormal;

        // The byte[]-src tangent family (main) caches frames in array form;
        // the two representations serve disjoint code paths and never mix.
        final float[] rawTangent;
        final float[] rawBitangent;
        /** The normalised geometric normal, or null when the triangle has no area. */
        final float[] geometricNormal;

        TriangleFrame() {
            this(null, null, null);
        }

        TriangleFrame(float[] rawTangent, float[] rawBitangent, float[] geometricNormal) {
            this.rawTangent = rawTangent;
            this.rawBitangent = rawBitangent;
            this.geometricNormal = geometricNormal;
        }
    }

    /** The per-call caches and scratch of {@link #repackExpanded} (see the provisioning there). */
    private static final class RepackWork {
        /** Quad centroids for MID_TEXCOORD, two floats per source quad; null when not provisioned. */
        float[] midCentroids;
        boolean[] midFilled;
        /** Scratch for one texcoord read inside a centroid computation. */
        final float[] uvScratch = new float[4];
        /** Scratch for the current vertex's normalised normal (TANGENT path). */
        final float[] normal = new float[3];
        /** Scratch for a geometric normal computed on the fallback path. */
        final float[] geoNormal = new float[3];
        /** The current expanded triangle's frame; recomputed once per triangle. */
        final TriangleFrame frame = new TriangleFrame();
        /** Scratch frame for a quad's other triangle on the degenerate path. */
        final TriangleFrame altFrame = new TriangleFrame();
        /** The expanded triangle {@link #frame} belongs to; -1 before the first. */
        int frameTri = -1;
        /** Whether {@link #frame} holds a usable (non-degenerate) frame. */
        boolean frameValid;
    }

    /**
     * The named fallback when no triangle tangent exists: a unit vector orthogonal
     * to the normal - the vertex's own smooth normal, else its expanded triangle's
     * geometric normal - with {@code w = +1}. A constant axis is not an option: it
     * is parallel to the normal of every surface facing that axis, and the packs'
     * {@code cross(T, N)} normalises the resulting zero vector into NaN. With no
     * normal at all, {@code (1,0,0,1)}.
     */
    private static void fallbackTangentInto(ByteBuffer in, GlVertexLayout.Layout layout,
                                            int expandedVertex, int drawMode, int vertexCount,
                                            float[] normal, boolean hasNormal,
                                            RepackWork work, float[] out) {
        float nx;
        float ny;
        float nz;
        if (hasNormal) {
            nx = normal[0];
            ny = normal[1];
            nz = normal[2];
        } else {
            int stride = layout.strideBytes();
            int tri = expandedVertex / 3;
            int b0 = expandedIndex(drawMode, vertexCount, tri * 3) * stride;
            int b1 = expandedIndex(drawMode, vertexCount, tri * 3 + 1) * stride;
            int b2 = expandedIndex(drawMode, vertexCount, tri * 3 + 2) * stride;
            float e1x = in.getFloat(b1) - in.getFloat(b0);
            float e1y = in.getFloat(b1 + 4) - in.getFloat(b0 + 4);
            float e1z = in.getFloat(b1 + 8) - in.getFloat(b0 + 8);
            float e2x = in.getFloat(b2) - in.getFloat(b0);
            float e2y = in.getFloat(b2 + 4) - in.getFloat(b0 + 4);
            float e2z = in.getFloat(b2 + 8) - in.getFloat(b0 + 8);
            if (!geometricNormalInto(e1x, e1y, e1z, e2x, e2y, e2z, work.geoNormal)) {
                out[0] = 1.0f;
                out[1] = 0.0f;
                out[2] = 0.0f;
                out[3] = 1.0f;
                return;
            }
            nx = work.geoNormal[0];
            ny = work.geoNormal[1];
            nz = work.geoNormal[2];
        }
        // cross(ref, N) for a unit axis ref chosen never parallel to N; the cross
        // product's length is sin(angle) which the choice keeps at >= ~0.43, and
        // the explicit normalisation makes the result exact.
        float refX = Math.abs(nx) < 0.9f ? 1.0f : 0.0f;
        float refZ = Math.abs(nx) < 0.9f ? 0.0f : 1.0f;
        float cx = -refZ * ny;
        float cy = refZ * nx - refX * nz;
        float cz = refX * ny;
        float inv = 1.0f / (float) Math.sqrt(cx * cx + cy * cy + cz * cz);
        out[0] = cx * inv;
        out[1] = cy * inv;
        out[2] = cz * inv;
        out[3] = 1.0f;
    }

    /**
     * Writes the normalised cross product of two edge vectors into {@code out};
     * returns false when it vanishes.
     */
    /** The normalised cross product of two edge vectors; null when it vanishes. */
    private static float[] geometricNormal(float e1x, float e1y, float e1z,
                                           float e2x, float e2y, float e2z) {
        float gx = e1y * e2z - e1z * e2y;
        float gy = e1z * e2x - e1x * e2z;
        float gz = e1x * e2y - e1y * e2x;
        float lengthSq = gx * gx + gy * gy + gz * gz;
        if (lengthSq < 1.0e-12f) {
            return null;
        }
        float inv = 1.0f / (float) Math.sqrt(lengthSq);
        return new float[]{gx * inv, gy * inv, gz * inv};
    }

    private static boolean geometricNormalInto(float e1x, float e1y, float e1z,
                                               float e2x, float e2y, float e2z, float[] out) {
        float gx = e1y * e2z - e1z * e2y;
        float gy = e1z * e2x - e1x * e2z;
        float gz = e1x * e2y - e1y * e2x;
        float lengthSq = gx * gx + gy * gy + gz * gz;
        if (lengthSq < 1.0e-12f) {
            return false;
        }
        float inv = 1.0f / (float) Math.sqrt(lengthSq);
        out[0] = gx * inv;
        out[1] = gy * inv;
        out[2] = gz * inv;
        return true;
    }

    /**
     * Writes one source vertex's normal, normalised, into {@code out}, in the same
     * decode the NORMAL semantic reads (float storage verbatim, byte storage
     * signed /127 clamped); returns false when the layout carries no normal field
     * or the stored vector is zero.
     */
    private static boolean vertexNormalInto(ByteBuffer in, GlVertexLayout.Layout layout,
                                            int sourceVertex, float[] out) {
        GlVertexLayout.FieldSpec spec = layout.field(GlVertexLayout.Field.NORMAL);
        if (spec == null) {
            return false;
        }
        int at = sourceVertex * layout.strideBytes() + spec.offsetBytes();
        float x;
        float y;
        float z;
        if (spec.storage() == GlVertexLayout.Storage.FLOAT32) {
            x = in.getFloat(at);
            y = in.getFloat(at + 4);
            z = in.getFloat(at + 8);
        } else {
            x = Math.max(-1.0f, Math.min(1.0f, in.get(at) / 127.0f));
            y = Math.max(-1.0f, Math.min(1.0f, in.get(at + 1) / 127.0f));
            z = Math.max(-1.0f, Math.min(1.0f, in.get(at + 2) / 127.0f));
        }
        float lengthSq = x * x + y * y + z * z;
        if (lengthSq < 1.0e-12f) {
            return false;
        }
        float inv = 1.0f / (float) Math.sqrt(lengthSq);
        out[0] = x * inv;
        out[1] = y * inv;
        out[2] = z * inv;
        return true;
    }

    private PackVertexRepack() {
    }
}

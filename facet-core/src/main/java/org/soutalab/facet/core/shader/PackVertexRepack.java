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
        boolean hasTangent = false;
        for (Semantic semantic : semantics) {
            hasMid |= semantic == Semantic.MID_TEXCOORD;
            hasTangent |= semantic == Semantic.TANGENT;
        }
        if (hasMid && drawMode == GL_QUADS && vertexCount % 4 == 0 && vertexCount > 0) {
            work.midCentroids = new float[(vertexCount / 4) * 2];
            work.midFilled = new boolean[vertexCount / 4];
        }
        if (hasTangent && vertexCount > 0 && vertexCount < (1 << 21)) {
            // The frame key packs three source indices at 21 bits each.
            work.tangentFrames = new java.util.HashMap<>();
        }
        float[] scratch = new float[4];
        for (int v = 0; v < expanded; v++) {
            int sourceVertex = expandedIndex(drawMode, vertexCount, v);
            int sourceBase = sourceVertex * layout.strideBytes();
            for (int i = 0; i < attributes.size(); i++) {
                Attribute attribute = attributes.get(i);
                int components = Math.max(1, Math.min(attribute.components(), 4));
                readSemantic(semantics[i], in, layout, sourceBase, sourceVertex, v,
                        drawMode, vertexCount, entityId, constants, scratch, work);
                for (int c = 0; c < components; c++) {
                    float value = scratch[c];
                    switch (attribute.scalar()) {
                        case FLOAT -> out.putFloat(value);
                        case UINT, SINT -> out.putInt(Math.round(value));
                    }
                }
                // ENTITY_ID as an unsigned int must carry the id bit-exact, not rounded
                // through a float (ids above 2^24 would lose bits); rewrite it directly.
                if (semantics[i] == Semantic.ENTITY_ID && attribute.scalar() != Scalar.FLOAT) {
                    out.position(out.position() - components * 4);
                    for (int c = 0; c < components; c++) {
                        out.putInt(c == 0 ? entityId : 0);
                    }
                }
            }
        }
        if (outcome != null) {
            outcome[0] = filledMask;
            outcome[1] = unknown;
        }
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
            case TANGENT -> {
                // A per-triangle tangent from positions and UVs where both exist;
                // a named normal-orthogonal fallback otherwise (see computeTangent).
                float[] tangent = computeTangent(in, layout, expandedVertex, sourceVertex,
                        drawMode, vertexCount, work);
                System.arraycopy(tangent, 0, out, 0, 4);
            }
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
     * the normal) now take the named fallback of {@link #fallbackTangent}: a unit
     * vector orthogonal to {@code N}, never a constant axis.
     */
    private static float[] computeTangent(ByteBuffer in, GlVertexLayout.Layout layout,
                                          int expandedVertex, int sourceVertex,
                                          int drawMode, int vertexCount, RepackWork work) {
        float[] normal = vertexNormal(in, layout, sourceVertex);
        float[] tangent = null;
        if (layout.field(GlVertexLayout.Field.TEXCOORD) != null) {
            int tri = expandedVertex / 3;
            tangent = tangentFromTriangle(work, in, layout,
                    expandedIndex(drawMode, vertexCount, tri * 3),
                    expandedIndex(drawMode, vertexCount, tri * 3 + 1),
                    expandedIndex(drawMode, vertexCount, tri * 3 + 2),
                    normal);
            if (tangent == null && drawMode == GL_QUADS) {
                // One triangle of the quad is degenerate (a repeated corner or
                // collapsed UVs); the quad's other triangle spans the same face.
                int quadBase = (tri / 2) * 4;
                tangent = (tri & 1) == 0
                        ? tangentFromTriangle(work, in, layout, quadBase, quadBase + 2, quadBase + 3,
                                normal)
                        : tangentFromTriangle(work, in, layout, quadBase, quadBase + 1, quadBase + 2,
                                normal);
            }
        }
        if (tangent != null) {
            return tangent;
        }
        return fallbackTangent(in, layout, expandedVertex, drawMode, vertexCount, normal);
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
    private static float[] tangentFromTriangle(RepackWork work, ByteBuffer in,
                                               GlVertexLayout.Layout layout,
                                               int i0, int i1, int i2, float[] vertexNormal) {
        TriangleFrame frame;
        if (work.tangentFrames != null) {
            long key = ((long) i0 << 42) | ((long) i1 << 21) | (long) i2;
            frame = work.tangentFrames.get(key);
            if (frame == null) {
                frame = triangleFrame(in, layout, i0, i1, i2);
                if (frame == null) {
                    frame = TriangleFrame.DEGENERATE;
                }
                work.tangentFrames.put(key, frame);
            }
            if (frame == TriangleFrame.DEGENERATE) {
                return null;
            }
        } else {
            frame = triangleFrame(in, layout, i0, i1, i2);
            if (frame == null) {
                return null;
            }
        }
        float[] n = vertexNormal != null ? vertexNormal : frame.geometricNormal;
        if (n == null) {
            return null;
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
            return null;
        }
        float inv = 1.0f / (float) Math.sqrt(orthoLengthSq);
        float[] t = {ox * inv, oy * inv, oz * inv};
        float cx = t[1] * n[2] - t[2] * n[1];
        float cy = t[2] * n[0] - t[0] * n[2];
        float cz = t[0] * n[1] - t[1] * n[0];
        float w = cx * frame.rawBitangent[0] + cy * frame.rawBitangent[1]
                + cz * frame.rawBitangent[2] < 0.0f ? -1.0f : 1.0f;
        return new float[]{t[0], t[1], t[2], w};
    }

    /**
     * One triangle's vertex-independent tangent frame: the raw (unnormalised,
     * un-orthogonalised) T and B of its position/UV Jacobian and its geometric
     * normal. Null when the UV Jacobian is degenerate - the triangle then carries
     * no tangent for any vertex.
     */
    private static TriangleFrame triangleFrame(ByteBuffer in, GlVertexLayout.Layout layout,
                                               int i0, int i1, int i2) {
        int stride = layout.strideBytes();
        GlVertexLayout.FieldSpec uvSpec = layout.field(GlVertexLayout.Field.TEXCOORD);
        float[] p0 = position(in, i0 * stride);
        float[] p1 = position(in, i1 * stride);
        float[] p2 = position(in, i2 * stride);
        float e1x = p1[0] - p0[0], e1y = p1[1] - p0[1], e1z = p1[2] - p0[2];
        float e2x = p2[0] - p0[0], e2y = p2[1] - p0[1], e2z = p2[2] - p0[2];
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

    /** One triangle's cached tangent frame (see {@link #triangleFrame}). */
    private static final class TriangleFrame {
        /** The cache marker for a triangle whose UV Jacobian is degenerate. */
        static final TriangleFrame DEGENERATE = new TriangleFrame(null, null, null);

        final float[] rawTangent;
        final float[] rawBitangent;
        /** The normalised geometric normal, or null when the triangle has no area. */
        final float[] geometricNormal;

        TriangleFrame(float[] rawTangent, float[] rawBitangent, float[] geometricNormal) {
            this.rawTangent = rawTangent;
            this.rawBitangent = rawBitangent;
            this.geometricNormal = geometricNormal;
        }
    }

    /** The per-call caches of {@link #repackExpanded} (see the provisioning there). */
    private static final class RepackWork {
        /** Quad centroids for MID_TEXCOORD, two floats per source quad; null when not provisioned. */
        float[] midCentroids;
        boolean[] midFilled;
        /** Scratch for one texcoord read inside a centroid computation. */
        final float[] uvScratch = new float[4];
        /** Raw triangle frames for TANGENT by packed source-index triple; null when caching is off. */
        java.util.Map<Long, TriangleFrame> tangentFrames;
    }

    /**
     * The named fallback when no triangle tangent exists: a unit vector orthogonal
     * to the normal - the vertex's own smooth normal, else its expanded triangle's
     * geometric normal - with {@code w = +1}. A constant axis is not an option: it
     * is parallel to the normal of every surface facing that axis, and the packs'
     * {@code cross(T, N)} normalises the resulting zero vector into NaN. With no
     * normal at all, {@code (1,0,0,1)}.
     */
    private static float[] fallbackTangent(ByteBuffer in, GlVertexLayout.Layout layout,
                                           int expandedVertex, int drawMode, int vertexCount,
                                           float[] normal) {
        float[] n = normal;
        if (n == null) {
            int stride = layout.strideBytes();
            int tri = expandedVertex / 3;
            float[] p0 = position(in, expandedIndex(drawMode, vertexCount, tri * 3) * stride);
            float[] p1 = position(in, expandedIndex(drawMode, vertexCount, tri * 3 + 1) * stride);
            float[] p2 = position(in, expandedIndex(drawMode, vertexCount, tri * 3 + 2) * stride);
            n = geometricNormal(p1[0] - p0[0], p1[1] - p0[1], p1[2] - p0[2],
                    p2[0] - p0[0], p2[1] - p0[1], p2[2] - p0[2]);
        }
        if (n == null) {
            return new float[]{1.0f, 0.0f, 0.0f, 1.0f};
        }
        // cross(ref, N) for a unit axis ref chosen never parallel to N; the cross
        // product's length is sin(angle) which the choice keeps at >= ~0.43, and
        // the explicit normalisation makes the result exact.
        float refX = Math.abs(n[0]) < 0.9f ? 1.0f : 0.0f;
        float refZ = Math.abs(n[0]) < 0.9f ? 0.0f : 1.0f;
        float cx = -refZ * n[1];
        float cy = refZ * n[0] - refX * n[2];
        float cz = refX * n[1];
        float inv = 1.0f / (float) Math.sqrt(cx * cx + cy * cy + cz * cz);
        return new float[]{cx * inv, cy * inv, cz * inv, 1.0f};
    }

    /** One source vertex's position (the position field heads every layout). */
    private static float[] position(ByteBuffer in, int base) {
        return new float[]{in.getFloat(base), in.getFloat(base + 4), in.getFloat(base + 8)};
    }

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

    /**
     * One source vertex's normal, normalised, in the same decode the NORMAL
     * semantic reads (float storage verbatim, byte storage signed /127 clamped);
     * null when the layout carries no normal field or the stored vector is zero.
     */
    private static float[] vertexNormal(ByteBuffer in, GlVertexLayout.Layout layout,
                                        int sourceVertex) {
        GlVertexLayout.FieldSpec spec = layout.field(GlVertexLayout.Field.NORMAL);
        if (spec == null) {
            return null;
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
            return null;
        }
        float inv = 1.0f / (float) Math.sqrt(lengthSq);
        return new float[]{x * inv, y * inv, z * inv};
    }

    private PackVertexRepack() {
    }
}

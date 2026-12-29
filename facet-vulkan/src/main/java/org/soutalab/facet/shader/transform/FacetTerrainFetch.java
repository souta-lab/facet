/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.shader.transform;

import org.soutalab.facet.core.geometry.FaceVariants;
import org.soutalab.facet.core.shader.DescriptorBindingPlan;
import org.soutalab.facet.core.shader.ShaderStage;
import org.soutalab.facet.shader.compiler.NamedDescriptorBinding;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

/**
 * The Method A terrain vertex ABI (diagnosis T0-2): a pack terrain vertex shader no longer
 * receives Lane 1 geometry through vertex attributes - Lane 1 draws are vertex-buffer-free
 * {@code vkCmdDrawIndexed}/{@code vkCmdDrawIndexedIndirect} calls whose only per-draw state is
 * {@code vertexOffset = firstQuad * 4} and {@code firstInstance = sectionSlot}. Instead the
 * transformed shader pulls its vertices from the same resident slabs the lane's own
 * programs read ({@code Lane1Shaders}), through storage buffers at the fixed fetch
 * bindings below, and the pack executor writes the lane's buffer handles into those
 * bindings every frame (see {@code PackTerrainDriver.terrainFetchBuffers}).
 * <p>
 * The fetch bindings live at 48+ in set 0: the pack's own bindings (samplers, images, the
 * one uniform block) are numbered from 0 by the lowering, and no real pack program reaches
 * 48, so the spelled pairs survive {@code ModGlslTranslator}'s block-binding assignment
 * untouched. The compiler refuses a program whose own plan already occupies a fetch
 * binding rather than letting the two collide silently.
 * <p>
 * The fetch GLSL mirrors {@code Lane1Shaders}' unpacking exactly - the same corner order,
 * the same winding mirror, the same A-1 canonical UV orientation rule, the same
 * corner-light field decode - because the pack form and the built-in form must present the
 * same geometry. Two variants exist because one draw call carries one quad stream: the
 * axis variant unpacks the 16 B {@code PackedAxisQuad} stream, the general variant the
 * 84 B {@code GeneralQuad} word stream (plus the texture-rectangle table). The draw stage
 * binds the variant matching each run's stream.
 * <p>
 * Values without a Lane 1 counterpart decision yet: {@code facet_Color} carries the
 * lane's own composite (tint x shade x per-corner AO, alpha = the quad's baked
 * vertex-colour alpha byte - WATER-02), and
 * {@code facet_LightCoord} carries the corner-light sums in the GL lightmap convention
 * (sum x 4, range 0..240 for a 0..60 sum). The end-to-end light/color fidelity pass
 * (diagnosis T1-1) owns re-checking those two scales; the ABI - which buffers, which
 * fields, which per-corner values - is fixed here. A pack whose directives ask for
 * separate AO ({@code separateAo}) gets the Iris form instead: the AO factor travels in
 * {@code facet_Color}'s alpha and the rgb carries tint x shade only - see
 * {@link #headerGlsl(boolean, boolean)}.
 * <p>
 * {@code facet_fetchMidBlock()} supplies the Iris {@code at_midBlock} attribute from the
 * mid-block column of the auxiliary slab (four packed ints per logical quad, one per
 * corner, based by {@code SectionDesc.midBlockBase}): the corner's block-centre offset in
 * 1/64-block units and the block's light emission, baked by the mesher. A section with no
 * column reads the neutral value (vertex at the block centre, no emission), never garbage.
 * The mc_Entity column covers both quad kinds in the corner-light numbering, so the
 * general variant's {@code facet_fetchEntityRaw()} reads the same column at the
 * axis-then-general index, exactly like its mid-texcoord fetch.
 * <p>
 * {@code facet_fetchTangent()} (the {@code at_tangent} supply, Neon at_tangent ruling,
 * Wave 3) derives the tangent in the vertex shader itself - Lane 1 carries no tangent
 * column and adding one would duplicate data the quad records already hold. The axis
 * variant is the closed form over {@code (axis, negativeFacing)}: the A-1 contract
 * admits only canonical-UV quads to the axis stream, so all six faces have
 * {@code w = +1.0} exactly. The general variant differentiates the quad record's own
 * four corners (positions in words 0..11, Q1.15 local UVs in words 16..19) - the
 * sprite-local Jacobian equals the atlas Jacobian up to the rectangle's positive
 * axis scales, so the normalised tangent, bitangent and handedness sign
 * ({@code w = -1} exactly when {@code (T x N) . B < 0}) are the atlas values.
 */
public final class FacetTerrainFetch {

    /** Set-0 binding of the section-descriptor array (64 B std430 records). */
    public static final int DESCS_BINDING = 48;
    /** Set-0 binding of the variant's quad stream (axis {@code uvec4}s / general words). */
    public static final int QUADS_BINDING = 49;
    /** Set-0 binding of the auxiliary slab (corner-light, mc_Entity and mid-tex columns). */
    public static final int AUX_BINDING = 50;
    /** Set-0 binding of the per-sprite atlas rectangle table (general variant only). */
    public static final int RECTS_BINDING = 51;

    /** Descriptor name the executor resolves the descriptor-array write by. */
    public static final String DESCS_NAME = "FacetTerrainDescs";
    /** Descriptor name the executor resolves the quad-stream write by. */
    public static final String QUADS_NAME = "FacetTerrainQuads";
    /** Descriptor name the executor resolves the auxiliary-slab write by. */
    public static final String AUX_NAME = "FacetTerrainAux";
    /** Descriptor name the executor resolves the texture-rectangle write by. */
    public static final String RECTS_NAME = "FacetTerrainRects";

    private FacetTerrainFetch() {
    }

    /** Whether a descriptor name is one of the terrain fetch bindings. */
    public static boolean isFetchBinding(String name) {
        return DESCS_NAME.equals(name) || QUADS_NAME.equals(name)
                || AUX_NAME.equals(name) || RECTS_NAME.equals(name);
    }

    /** The fetch bindings a terrain program's descriptor plan must carry, per variant. */
    public static List<DescriptorBindingPlan.Binding> planBindings(boolean generalStream) {
        List<DescriptorBindingPlan.Binding> bindings = new ArrayList<>();
        bindings.add(fetchBinding(DESCS_BINDING));
        bindings.add(fetchBinding(QUADS_BINDING));
        bindings.add(fetchBinding(AUX_BINDING));
        if (generalStream) {
            bindings.add(fetchBinding(RECTS_BINDING));
        }
        return bindings;
    }

    /** The named form of {@link #planBindings(boolean)}, for executor write resolution. */
    public static List<NamedDescriptorBinding> namedBindings(boolean generalStream) {
        List<NamedDescriptorBinding> named = new ArrayList<>();
        named.add(new NamedDescriptorBinding(DESCS_NAME, DESCS_BINDING,
                DescriptorBindingPlan.Kind.STORAGE_BUFFER));
        named.add(new NamedDescriptorBinding(QUADS_NAME, QUADS_BINDING,
                DescriptorBindingPlan.Kind.STORAGE_BUFFER));
        named.add(new NamedDescriptorBinding(AUX_NAME, AUX_BINDING,
                DescriptorBindingPlan.Kind.STORAGE_BUFFER));
        if (generalStream) {
            named.add(new NamedDescriptorBinding(RECTS_NAME, RECTS_BINDING,
                    DescriptorBindingPlan.Kind.STORAGE_BUFFER));
        }
        return named;
    }

    private static DescriptorBindingPlan.Binding fetchBinding(int binding) {
        return new DescriptorBindingPlan.Binding(binding,
                DescriptorBindingPlan.Kind.STORAGE_BUFFER,
                EnumSet.of(ShaderStage.VERTEX), 1);
    }

    /**
     * The raw-text header prepended to a transformed terrain vertex shader: the descriptor
     * struct and the fetch buffer declarations, the fetched-value globals, and the fetch
     * functions themselves, in declaration order. It is one self-contained text block
     * because the AST transformer's own injections (which run afterwards) may only rely on
     * names declared here, never the other way round.
     * <p>
     * The 64-bit slab offsets of {@code SectionDesc} are declared as {@code uvec2} pairs:
     * the std430 layout is identical (two 8 B fields at offsets 16 and 24; the record's
     * fields end at byte 52 and the array stride is 64 - the std430 struct-array rounding
     * measured on the built-in form, matched by SectionDesc.BYTE_SIZE = 64) and the fetch
     * only ever needs the low word - slab capacities are far below 4 GiB - which keeps
     * the header free of the int64 extension the built-in shaders must declare for their
     * own form.
     */
    public static String headerGlsl(boolean generalStream) {
        return headerGlsl(generalStream, false);
    }

    /**
     * Which per-vertex attributes a transformed terrain vertex shader actually consumes
     * (S-3 dead-fetch pruning). Attributes the shader never reads are omitted from
     * {@code facet_fetchTerrain()}, eliminating redundant SSBO loads from {@code facet_auxWords}
     * and {@code facet_generalWords} (notably in shadow passes where {@code facet_LightCoord},
     * 4-corner AO scores, and {@code facet_Normal} are unused).
     */
    public record FetchUsage(boolean color, boolean texCoord, boolean lightCoord,
                             boolean normal, boolean ao) {
        public static final FetchUsage ALL = new FetchUsage(true, true, true, true, true);
    }

    /**
     * Scans a post-transform terrain vertex shader body (before the fetch header is prepended)
     * to determine which fetched globals are actually referenced by user code.
     */
    public static FetchUsage detectUsage(String transformedVertexBody, boolean shadowPass) {
        if (transformedVertexBody == null || transformedVertexBody.isEmpty()) {
            return FetchUsage.ALL;
        }
        // Each strip requires its literal, so an absent literal proves the
        // strip cannot match: skip it in that case (the contains guard is the
        // whole cost there). When the literal is present, an indexOf splice
        // removes each match instead of a full-source regex replaceAll scan:
        // the patterns were a literal anchor, regex whitespace, the literal
        // name and fixed punctuation, so the splice checks exactly those
        // parts in order. The use flags then come from one in-place whole-word token scan
        // of the stripped body instead of a contains guard plus a regex find per
        // attribute (up to six more full scans and four finds). A token is a
        // maximal run of the regex word characters [A-Za-z0-9_], so a token
        // equal to a name is exactly the old \bname\b ruling: longer names
        // like facet_Color2 stay unmatched and a non-ASCII letter delimits.
        String stripped = transformedVertexBody;
        if (stripped.contains("facet_terrain_init")) {
            stripped = stripTerrainInitFunction(stripped);
        }
        if (stripped.contains("iris_LightTexCoord")) {
            stripped = stripLightDeclaration(stripped);
        }
        // A large body referencing none of the fetched names (no facet_
        // name and no iris_LightTexCoord) cannot set any flag: the token
        // scan below would walk every character to learn that, while two
        // intrinsic contains scans prove it. The batch benchmark
        // (seats 426-475) measured the unguarded scan at 0.41x of the old
        // contains guards on a ~20KB name-free body; this guard measured
        // ~3.5x faster than the unguarded scan there and even on normal
        // ~6KB bodies, which skip the guard entirely. A large body that
        // does use the names pays the contains scans on top of the token
        // scan (~7% on the benchmark's ~20KB some-names body).
        if (stripped.length() > 8192
                && !stripped.contains("facet_")
                && !stripped.contains("iris_LightTexCoord")) {
            return new FetchUsage(false, false, false, false, false);
        }
        boolean color = false;
        boolean texCoord = false;
        boolean lightCoord = false;
        boolean normal = false;
        int length = stripped.length();
        int i = 0;
        while (i < length && !(color && texCoord && lightCoord && normal)) {
            if (!isWordChar(stripped.charAt(i))) {
                i++;
                continue;
            }
            int start = i;
            while (i < length && isWordChar(stripped.charAt(i))) {
                i++;
            }
            switch (i - start) {
                case 11 -> color |= stripped.regionMatches(start, "facet_Color", 0, 11);
                case 12 -> normal |= stripped.regionMatches(start, "facet_Normal", 0, 12);
                case 14 -> texCoord |= stripped.regionMatches(start, "facet_TexCoord", 0, 14);
                case 16 -> lightCoord |= stripped.regionMatches(start, "facet_LightCoord", 0, 16);
                case 18 -> {
                    lightCoord |= stripped.regionMatches(start, "iris_LightTexCoord", 0, 18);
                    normal |= stripped.regionMatches(start, "facet_fetchTangent", 0, 18);
                }
                default -> {
                }
            }
        }
        boolean ao = !shadowPass && (color || lightCoord);
        return new FetchUsage(color, texCoord, lightCoord, normal, ao);
    }

    // Package-private pure seats so the contract test judges the strips
    // directly. Each ruling is exactly the old pattern's:
    // void\s+facet_terrain_init\s*\(\s*\)\s*\{[^}]*\} and
    // vec4\s+iris_LightTexCoord\s*; with \s the regex whitespace set
    // [ \t\n\x0B\f\r] (a non-breaking space does not qualify). Matches
    // are removed left to right without overlap, a failed candidate
    // advances one character so a later anchor inside it can still match,
    // the init body ends at the first closing brace, and no match returns
    // the same string. Anchors need no word boundary: a glued prefix such
    // as xvoid still strips, joining the halves as replaceAll did.
    static String stripTerrainInitFunction(String source) {
        return stripAnchored(source, "void", true);
    }

    static String stripLightDeclaration(String source) {
        return stripAnchored(source, "vec4", false);
    }

    private static String stripAnchored(String source, String anchor, boolean initFunction) {
        int from = 0;
        int copyFrom = 0;
        StringBuilder out = null;
        while (true) {
            int start = source.indexOf(anchor, from);
            if (start < 0) {
                break;
            }
            int end = initFunction ? matchTerrainInit(source, start)
                    : matchLightDeclaration(source, start);
            if (end < 0) {
                from = start + 1;
                continue;
            }
            if (out == null) {
                out = new StringBuilder(source.length() - (end - start));
            }
            out.append(source, copyFrom, start);
            copyFrom = end;
            from = end;
        }
        if (out == null) {
            return source;
        }
        out.append(source, copyFrom, source.length());
        return out.toString();
    }

    /** End (exclusive) of the init-function match at {@code start}, or -1. */
    private static int matchTerrainInit(String source, int start) {
        int i = start + 4;
        if (i >= source.length() || !isRegexWhitespace(source.charAt(i))) {
            return -1;
        }
        i = skipRegexWhitespace(source, i);
        if (!source.regionMatches(i, "facet_terrain_init", 0, 18)) {
            return -1;
        }
        i = skipRegexWhitespace(source, i + 18);
        if (i >= source.length() || source.charAt(i) != '(') {
            return -1;
        }
        i = skipRegexWhitespace(source, i + 1);
        if (i >= source.length() || source.charAt(i) != ')') {
            return -1;
        }
        i = skipRegexWhitespace(source, i + 1);
        if (i >= source.length() || source.charAt(i) != '{') {
            return -1;
        }
        int close = source.indexOf('}', i + 1);
        return close < 0 ? -1 : close + 1;
    }

    /** End (exclusive) of the light-declaration match at {@code start}, or -1. */
    private static int matchLightDeclaration(String source, int start) {
        int i = start + 4;
        if (i >= source.length() || !isRegexWhitespace(source.charAt(i))) {
            return -1;
        }
        i = skipRegexWhitespace(source, i);
        if (!source.regionMatches(i, "iris_LightTexCoord", 0, 18)) {
            return -1;
        }
        i = skipRegexWhitespace(source, i + 18);
        if (i >= source.length() || source.charAt(i) != ';') {
            return -1;
        }
        return i + 1;
    }

    private static boolean isRegexWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\f' || c == '\r';
    }

    private static int skipRegexWhitespace(String source, int i) {
        while (i < source.length() && isRegexWhitespace(source.charAt(i))) {
            i++;
        }
        return i;
    }

    private static boolean isWordChar(char c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_';
    }

    /**
     * The fetch header for one quad stream, with the colour composition the pack's
     * directives ask for: with {@code separateAo} the header emits the Iris separate-AO
     * form {@code facet_Color = vec4(tint * shade, aoFactor)} - the ambient-occlusion
     * factor travels in the alpha channel for the pack to apply (or ignore) itself -
     * instead of baking it into the rgb product. Only the one assignment line differs;
     * every other fetched value is identical between the two forms.
     */
    public static String headerGlsl(boolean generalStream, boolean separateAo) {
        return headerGlsl(generalStream, separateAo, FetchUsage.ALL);
    }

    /**
     * The fetch header for one quad stream, pruned to the attributes the transformed
     * vertex shader actually consumes ({@link FetchUsage}, S-3). When {@code usage}
     * equals {@link FetchUsage#ALL}, returns the exact full header unchanged.
     */
    public static String headerGlsl(boolean generalStream, boolean separateAo, FetchUsage usage) {
        if (usage == null || usage.equals(FetchUsage.ALL)) {
            String header = generalStream ? GENERAL_HEADER : AXIS_HEADER;
            if (!separateAo) {
                return header;
            }
            return header
                    .replace("facet_Color = vec4(tint * shade * aoFactor, alpha);",
                            "facet_Color = vec4(tint * shade, aoFactor);")
                    .replace("facet_Color = vec4(tint * aoFactor * shade, alpha);",
                            "facet_Color = vec4(tint * shade, aoFactor);");
        }
        return generalStream
                ? buildPrunedGeneralHeader(separateAo, usage)
                : buildPrunedAxisHeader(separateAo, usage);
    }

    private static String buildPrunedAxisHeader(boolean separateAo, FetchUsage usage) {
        boolean needsLightWords = usage.ao() || usage.lightCoord();
        StringBuilder sb = new StringBuilder(2048);
        sb.append(PRUNED_COMMON_HEADER);
        sb.append(FaceVariants.GLSL);
        sb.append("""
                layout(std430, set = 0, binding = 49) readonly buffer FacetTerrainQuads {
                    uvec4 facet_quads[];
                };
                const vec2 facet_CORNERS[4] = vec2[](
                        vec2(0, 0), vec2(1, 0), vec2(0, 1), vec2(1, 1));
                """);
        if (needsLightWords) {
            sb.append("""
                    uint facet_aoScore(uint f) {
                        return (((f >> 12) & 15u) << 7) + ((f >> 6) & 63u) + (f & 63u);
                    }
                    """);
        }
        sb.append("""
                uint facet_axisSlot;
                void facet_fetchTerrain() {
                    uint quadIndex = uint(gl_VertexIndex) / 4u;
                    uvec4 q = facet_quads[quadIndex];
                    uint cornerIndex = uint(gl_VertexIndex) & 3u;
                    vec2 corner = facet_CORNERS[cornerIndex];
                    FacetSectionDesc d = facet_descs[gl_InstanceIndex];
                    vec3 minCorner = vec3(float(q.x & 63u), float((q.x >> 6) & 63u),
                            float((q.x >> 12) & 63u));
                    uint axis = (q.x >> 18) & 3u;
                    bool negativeFacing = ((q.x >> 20) & 1u) != 0u;
                    bool mirrorU = negativeFacing == (axis == 2u);
                """);
        if (needsLightWords) {
            sb.append("""
                        uint localQuad = quadIndex - uint(d.axisOffset.x / 16u);
                        uint lightBase = uint(d.lightBase) + localQuad * 2u;
                        uint lw0 = facet_auxWords[lightBase];
                        uint lw1 = facet_auxWords[lightBase + 1u];
                        uint s0 = facet_aoScore(lw0 & 0xFFFFu);
                        uint s1 = facet_aoScore((lw0 >> 16u) & 0xFFFFu);
                        uint s2 = facet_aoScore(lw1 & 0xFFFFu);
                        uint s3 = facet_aoScore((lw1 >> 16u) & 0xFFFFu);
                        bool useDiag03 = (s0 + s3) > (s1 + s2);
                        if (useDiag03 != mirrorU) {
                            corner = vec2(corner.y, 1.0 - corner.x);
                        }
                    """);
        }
        sb.append("""
                    if (mirrorU) {
                        corner.x = 1.0 - corner.x;
                    }
                    uint extentU = (q.y & 15u) + 1u;
                    uint extentV = ((q.y >> 6) & 15u) + 1u;
                    vec3 local = minCorner;
                    if (axis == 0u) {
                        local.z += corner.x * float(extentU);
                        local.y += corner.y * float(extentV);
                    } else if (axis == 1u) {
                        local.x += corner.x * float(extentU);
                        local.z += corner.y * float(extentV);
                    } else {
                        local.x += corner.x * float(extentU);
                        local.y += corner.y * float(extentV);
                    }
                    facet_Position = local;
                    facet_RegionOffset = vec3(d.section * 16 - cameraPositionInt) - cameraPositionFract;
                    uint slot = uint(corner.x) + 2u * uint(corner.y);
                    facet_axisSlot = slot;
                """);
        if (needsLightWords) {
            sb.append("""
                        uint lightWord = (slot < 2u) ? lw0 : lw1;
                        uint field = (lightWord >> ((slot & 1u) * 16u)) & 0xFFFFu;
                    """);
        }
        if (usage.color()) {
            sb.append("""
                        float shade = float((q.z >> 24) & 255u) / 255.0;
                        vec3 tint = ((q.w & (1u << 24)) != 0u)
                                ? vec3(float(q.w & 255u), float((q.w >> 8) & 255u),
                                        float((q.w >> 16) & 255u)) / 255.0
                                : vec3(1.0);
                        float alpha = float(((q.w >> 25) & 127u) | (((q.x >> 29) & 1u) << 7u)) / 255.0;
                    """);
            if (usage.ao()) {
                sb.append("    float aoFactor = float((field >> 12) & 15u) / 15.0;\n");
                sb.append(separateAo
                        ? "    facet_Color = vec4(tint * shade, aoFactor);\n"
                        : "    facet_Color = vec4(tint * shade * aoFactor, alpha);\n");
            } else {
                sb.append(separateAo
                        ? "    facet_Color = vec4(tint * shade, 1.0);\n"
                        : "    facet_Color = vec4(tint * shade, alpha);\n");
            }
        }
        if (usage.lightCoord()) {
            sb.append("    facet_LightCoord = ivec2(int((field >> 6) & 63u) * 4, int(field & 63u) * 4);\n");
        }
        if (usage.texCoord()) {
            sb.append("""
                        float cellU = float((q.z & 255u) | (((q.x >> 21u) & 15u) << 8u));
                        float cellV = float(((q.z >> 8u) & 255u) | (((q.x >> 25u) & 15u) << 8u));
                        bool flipU = (axis == 0u && !negativeFacing) || (axis == 2u && negativeFacing);
                        bool flipV = (axis != 1u) || negativeFacing;
                        vec2 uvCorner = vec2(flipU ? (1.0 - corner.x) : corner.x,
                                flipV ? (1.0 - corner.y) : corner.y);
                        // Pack faces are never merged, so each carries its own orientation.
                        uvCorner = facet_orientUv(facet_unitOrientation(q.x, q.y), uvCorner);
                        vec2 cells = vec2(float(max(atlasSize.x / 16, 1)),
                                float(max(atlasSize.y / 16, 1)));
                        facet_TexCoord = (vec2(cellU, cellV)
                                + uvCorner * vec2(float(extentU), float(extentV))) / cells;
                    """);
        }
        if (usage.normal()) {
            sb.append("""
                        if (axis == 0u) {
                            facet_Normal = vec3(negativeFacing ? -1.0 : 1.0, 0.0, 0.0);
                        } else if (axis == 1u) {
                            facet_Normal = vec3(0.0, negativeFacing ? -1.0 : 1.0, 0.0);
                        } else {
                            facet_Normal = vec3(0.0, 0.0, negativeFacing ? -1.0 : 1.0);
                        }
                    """);
        }
        sb.append("}\n");
        sb.append(AXIS_HELPERS);
        return sb.toString();
    }

    private static String buildPrunedGeneralHeader(boolean separateAo, FetchUsage usage) {
        boolean needsLightWords = usage.ao() || usage.lightCoord();
        StringBuilder sb = new StringBuilder(2048);
        sb.append(PRUNED_COMMON_HEADER);
        sb.append("""
                layout(std430, set = 0, binding = 49) readonly buffer FacetTerrainQuads {
                    float facet_generalWords[];
                };
                layout(std430, set = 0, binding = 51) readonly buffer FacetTerrainRects {
                    vec4 facet_textureRects[];
                };
                """);
        if (needsLightWords) {
            sb.append("""
                    uint facet_aoScore(uint f) {
                        return (((f >> 12) & 15u) << 7) + ((f >> 6) & 63u) + (f & 63u);
                    }
                    """);
        }
        sb.append("int facet_generalCorner;\n");
        if (usage.normal()) {
            sb.append("""
                    float facet_unpackNormalComponent(int packed, int shift) {
                        int raw = (packed >> shift) & 0x3FF;
                        int signedValue = raw >= 512 ? raw - 1024 : raw;
                        return float(signedValue) / 511.0;
                    }
                    """);
        }
        sb.append("""
                void facet_fetchTerrain() {
                    uint quadIndex = uint(gl_VertexIndex) / 4u;
                    int corner = gl_VertexIndex & 3;
                    FacetSectionDesc d = facet_descs[gl_InstanceIndex];
                """);
        if (needsLightWords) {
            sb.append("""
                        uint localQuad = quadIndex - uint(d.generalOffset.x / 84u);
                        uint glightBase = uint(d.lightBase) + (uint(d.axisCount) + localQuad) * 2u;
                        uint glw0 = facet_auxWords[glightBase];
                        uint glw1 = facet_auxWords[glightBase + 1u];
                        uint gs0 = facet_aoScore(glw0 & 0xFFFFu);
                        uint gs1 = facet_aoScore((glw0 >> 16u) & 0xFFFFu);
                        uint gs2 = facet_aoScore(glw1 & 0xFFFFu);
                        uint gs3 = facet_aoScore((glw1 >> 16u) & 0xFFFFu);
                        if ((gs0 + gs2) < (gs1 + gs3)) {
                            corner = (corner + 3) & 3;
                        }
                    """);
        }
        sb.append("""
                    facet_generalCorner = corner;
                    uint wordBase = quadIndex * 21u;
                    vec3 local = vec3(facet_generalWords[wordBase + uint(corner * 3)],
                            facet_generalWords[wordBase + uint(corner * 3) + 1u],
                            facet_generalWords[wordBase + uint(corner * 3) + 2u]);
                    facet_Position = local;
                    facet_RegionOffset = vec3(d.section * 16 - cameraPositionInt) - cameraPositionFract;
                """);
        if (usage.texCoord()) {
            sb.append("""
                        int textureIndex = floatBitsToInt(facet_generalWords[wordBase + 12u]);
                        vec4 rect = facet_textureRects[0];
                        int cellCount = max(atlasSize.x / 16, 1) * max(atlasSize.y / 16, 1);
                        if (textureIndex > 0 && textureIndex < cellCount) {
                            rect = facet_textureRects[textureIndex];
                        }
                        int uvBits = floatBitsToInt(facet_generalWords[wordBase + 16u + uint(corner)]);
                        vec2 localUv = vec2(float(uvBits & 0xFFFF), float((uvBits >> 16) & 0xFFFF))
                                / 32768.0;
                        facet_TexCoord = rect.xy + localUv * rect.zw;
                    """);
        }
        if (needsLightWords) {
            sb.append("""
                        uint gslot = uint(corner);
                        uint glightWord = (gslot < 2u) ? glw0 : glw1;
                        uint gfield = (glightWord >> ((gslot & 1u) * 16u)) & 0xFFFFu;
                    """);
        }
        if (usage.color()) {
            sb.append("""
                        int flags = floatBitsToInt(facet_generalWords[wordBase + 15u]);
                        vec3 tint = ((flags & 1) != 0)
                                ? vec3(float((flags >> 8) & 255), float((flags >> 16) & 255),
                                        float((flags >> 24) & 255)) / 255.0
                                : vec3(1.0);
                        int shadeWord = floatBitsToInt(facet_generalWords[wordBase + 20u]);
                        float shade = float(shadeWord & 255) / 255.0;
                        float alpha = float((shadeWord >> 8) & 255) / 255.0;
                    """);
            if (usage.ao()) {
                sb.append("    float aoFactor = float((gfield >> 12) & 15u) / 15.0;\n");
                sb.append(separateAo
                        ? "    facet_Color = vec4(tint * shade, aoFactor);\n"
                        : "    facet_Color = vec4(tint * aoFactor * shade, alpha);\n");
            } else {
                sb.append(separateAo
                        ? "    facet_Color = vec4(tint * shade, 1.0);\n"
                        : "    facet_Color = vec4(tint * shade, alpha);\n");
            }
        }
        if (usage.lightCoord()) {
            sb.append("    facet_LightCoord = ivec2(int((gfield >> 6) & 63u) * 4, int(gfield & 63u) * 4);\n");
        }
        if (usage.normal()) {
            sb.append("""
                        int normalPacked = floatBitsToInt(facet_generalWords[wordBase + 14u]);
                        facet_Normal = vec3(facet_unpackNormalComponent(normalPacked, 0),
                                facet_unpackNormalComponent(normalPacked, 10),
                                facet_unpackNormalComponent(normalPacked, 20));
                    """);
        }
        sb.append("}\n");
        sb.append(GENERAL_HELPERS);
        return sb.toString();
    }

    private static final String PRUNED_COMMON_HEADER = """
            uniform ivec3 cameraPositionInt;
            uniform vec3 cameraPositionFract;
            uniform ivec2 atlasSize;
            struct FacetSectionDesc {
                ivec3 section;
                int flags;
                uvec2 axisOffset;
                uvec2 generalOffset;
                int axisCount;
                int generalCount;
                int lightBase;
                int mcEntityBase;
                int midTexCoordBase;
                int midBlockBase;
            };
            layout(std430, set = 0, binding = 48) readonly buffer FacetTerrainDescs {
                FacetSectionDesc facet_descs[];
            };
            layout(std430, set = 0, binding = 50) readonly buffer FacetTerrainAux {
                uint facet_auxWords[];
            };
            vec4 facet_unpackMidBlock(uint packed) {
                int x = int(packed << 24u) >> 24;
                int y = int(packed << 16u) >> 24;
                int z = int(packed << 8u) >> 24;
                int w = int(packed >> 24u);
                return vec4(float(x), float(y), float(z), float(w));
            }
            vec3 facet_Position;
            vec4 facet_Color = vec4(1.0);
            vec2 facet_TexCoord = vec2(0.0);
            ivec2 facet_LightCoord = ivec2(0);
            vec3 facet_Normal = vec3(0.0, 1.0, 0.0);
            vec3 facet_RegionOffset;
            """;

    private static final String AXIS_HELPERS = """
            uint facet_fetchEntityRaw() {
                FacetSectionDesc d = facet_descs[gl_InstanceIndex];
                if (d.mcEntityBase < 0) {
                    return 0u;
                }
                uint localQuad = uint(gl_VertexIndex) / 4u - uint(d.axisOffset.x / 16u);
                uint element = uint(d.mcEntityBase) + localQuad;
                return (facet_auxWords[element >> 1u] >> ((element & 1u) * 16u)) & 0xFFFFu;
            }
            vec2 facet_fetchMidRaw() {
                FacetSectionDesc d = facet_descs[gl_InstanceIndex];
                if (d.midTexCoordBase < 0) {
                    return vec2(0.0);
                }
                uint localQuad = uint(gl_VertexIndex) / 4u - uint(d.axisOffset.x / 16u);
                uint word = uint(d.midTexCoordBase) * 2u + localQuad * 2u;
                return vec2(uintBitsToFloat(facet_auxWords[word]),
                        uintBitsToFloat(facet_auxWords[word + 1u]));
            }
            vec4 facet_fetchMidBlock() {
                FacetSectionDesc d = facet_descs[gl_InstanceIndex];
                if (d.midBlockBase < 0) {
                    return vec4(0.0);
                }
                uint quadIndex = uint(gl_VertexIndex) / 4u;
                uint localQuad = quadIndex - uint(d.axisOffset.x / 16u);
                uint packed = facet_auxWords[uint(d.midBlockBase) + localQuad * 4u + facet_axisSlot];
                return facet_unpackMidBlock(packed);
            }
            vec4 facet_fetchTangent() {
                uint quadIndex = uint(gl_VertexIndex) / 4u;
                uvec4 q = facet_quads[quadIndex];
                uint axis = (q.x >> 18) & 3u;
                bool negativeFacing = ((q.x >> 20) & 1u) != 0u;
                float facing = negativeFacing ? -1.0 : 1.0;
                vec3 tangent = axis == 0u ? vec3(0.0, 0.0, -facing)
                        : (axis == 1u ? vec3(1.0, 0.0, 0.0) : vec3(facing, 0.0, 0.0));
                uint orientation = facet_unitOrientation(q.x, q.y);
                if (orientation == 0u) {
                    return vec4(tangent, 1.0);
                }
                // The canonical bitangent is T x N; swapping or flipping one UV axis turns the
                // tangent with it and reverses the handedness.
                float handedness = 1.0;
                if ((orientation & 4u) != 0u) {
                    vec3 normal = axis == 0u ? vec3(facing, 0.0, 0.0)
                            : (axis == 1u ? vec3(0.0, facing, 0.0) : vec3(0.0, 0.0, facing));
                    tangent = cross(tangent, normal);
                    handedness = -handedness;
                }
                if ((orientation & 1u) != 0u) {
                    tangent = -tangent;
                    handedness = -handedness;
                }
                if ((orientation & 2u) != 0u) {
                    handedness = -handedness;
                }
                return vec4(tangent, handedness);
            }
            """;

    private static final String GENERAL_HELPERS = """
            uint facet_fetchEntityRaw() {
                FacetSectionDesc d = facet_descs[gl_InstanceIndex];
                if (d.mcEntityBase < 0) {
                    return 0u;
                }
                uint localQuad = uint(d.axisCount)
                        + (uint(gl_VertexIndex) / 4u - uint(d.generalOffset.x / 84u));
                uint element = uint(d.mcEntityBase) + localQuad;
                return (facet_auxWords[element >> 1u] >> ((element & 1u) * 16u)) & 0xFFFFu;
            }
            vec2 facet_fetchMidRaw() {
                FacetSectionDesc d = facet_descs[gl_InstanceIndex];
                if (d.midTexCoordBase < 0) {
                    return vec2(0.0);
                }
                uint localQuad = uint(d.axisCount)
                        + (uint(gl_VertexIndex) / 4u - uint(d.generalOffset.x / 84u));
                uint word = uint(d.midTexCoordBase) * 2u + localQuad * 2u;
                return vec2(uintBitsToFloat(facet_auxWords[word]),
                        uintBitsToFloat(facet_auxWords[word + 1u]));
            }
            vec4 facet_fetchMidBlock() {
                FacetSectionDesc d = facet_descs[gl_InstanceIndex];
                if (d.midBlockBase < 0) {
                    return vec4(0.0);
                }
                int corner = gl_VertexIndex & 3;
                uint localQuad = uint(d.axisCount)
                        + (uint(gl_VertexIndex) / 4u - uint(d.generalOffset.x / 84u));
                uint packed = facet_auxWords[uint(d.midBlockBase) + localQuad * 4u + uint(corner)];
                return facet_unpackMidBlock(packed);
            }
            vec2 facet_unpackLocalUv(int corner) {
                uint quadIndex = uint(gl_VertexIndex) / 4u;
                uint wordBase = quadIndex * 21u;
                int uvBits = floatBitsToInt(facet_generalWords[wordBase + 16u + uint(corner)]);
                return vec2(float(uvBits & 0xFFFF), float((uvBits >> 16) & 0xFFFF))
                        / 32768.0;
            }
            vec4 facet_fetchTangent() {
                uint quadIndex = uint(gl_VertexIndex) / 4u;
                uint wordBase = quadIndex * 21u;
                vec3 p0 = vec3(facet_generalWords[wordBase],
                        facet_generalWords[wordBase + 1u], facet_generalWords[wordBase + 2u]);
                vec3 p1 = vec3(facet_generalWords[wordBase + 3u],
                        facet_generalWords[wordBase + 4u], facet_generalWords[wordBase + 5u]);
                vec3 p2 = vec3(facet_generalWords[wordBase + 6u],
                        facet_generalWords[wordBase + 7u], facet_generalWords[wordBase + 8u]);
                vec3 p3 = vec3(facet_generalWords[wordBase + 9u],
                        facet_generalWords[wordBase + 10u], facet_generalWords[wordBase + 11u]);
                vec2 uv0 = facet_unpackLocalUv(0);
                vec2 uv1 = facet_unpackLocalUv(1);
                vec2 uv2 = facet_unpackLocalUv(2);
                vec2 uv3 = facet_unpackLocalUv(3);
                vec3 n = facet_Normal;
                vec3 e1 = p1 - p0;
                vec3 e2 = p2 - p0;
                vec2 d1 = uv1 - uv0;
                vec2 d2 = uv2 - uv0;
                float det = d1.x * d2.y - d2.x * d1.y;
                if (abs(det) < 1e-12) {
                    e1 = p2 - p0;
                    e2 = p3 - p0;
                    d1 = uv2 - uv0;
                    d2 = uv3 - uv0;
                    det = d1.x * d2.y - d2.x * d1.y;
                }
                if (abs(det) >= 1e-12) {
                    float r = 1.0 / det;
                    vec3 t = (e1 * d2.y - e2 * d1.y) * r;
                    vec3 b = (-e1 * d2.x + e2 * d1.x) * r;
                    vec3 tOrtho = t - n * dot(n, t);
                    if (dot(tOrtho, tOrtho) >= 1e-12) {
                        vec3 T = tOrtho * inversesqrt(dot(tOrtho, tOrtho));
                        float w = dot(cross(T, n), b) < 0.0 ? -1.0 : 1.0;
                        return vec4(T, w);
                    }
                }
                vec3 ref = abs(n.x) < 0.9 ? vec3(1.0, 0.0, 0.0) : vec3(0.0, 0.0, 1.0);
                return vec4(normalize(cross(ref, n)), 1.0);
            }
            """;

    private static final String COMMON_HEADER = """
            uniform ivec3 cameraPositionInt;
            uniform vec3 cameraPositionFract;
            uniform ivec2 atlasSize;
            struct FacetSectionDesc {
                ivec3 section;
                int flags;
                uvec2 axisOffset;
                uvec2 generalOffset;
                int axisCount;
                int generalCount;
                int lightBase;
                int mcEntityBase;
                int midTexCoordBase;
                int midBlockBase;
            };
            layout(std430, set = 0, binding = 48) readonly buffer FacetTerrainDescs {
                FacetSectionDesc facet_descs[];
            };
            layout(std430, set = 0, binding = 50) readonly buffer FacetTerrainAux {
                uint facet_auxWords[];
            };
            vec4 facet_unpackMidBlock(uint packed) {
                int x = int(packed << 24u) >> 24;
                int y = int(packed << 16u) >> 24;
                int z = int(packed << 8u) >> 24;
                int w = int(packed >> 24u);
                return vec4(float(x), float(y), float(z), float(w));
            }
            vec3 facet_Position;
            vec4 facet_Color;
            vec2 facet_TexCoord;
            ivec2 facet_LightCoord;
            vec3 facet_Normal;
            vec3 facet_RegionOffset;
            """;

    private static final String AXIS_HEADER = COMMON_HEADER + FaceVariants.GLSL + """
            layout(std430, set = 0, binding = 49) readonly buffer FacetTerrainQuads {
                uvec4 facet_quads[];
            };
            // Indexed 4-vertex form: the shared 6-index pattern fixes the (slot1,slot2)
            // diagonal, so the AO diagonal choice is an equal-winding corner rotation rather
            // than a second corner list.
            const vec2 facet_CORNERS[4] = vec2[](
                    vec2(0, 0), vec2(1, 0), vec2(0, 1), vec2(1, 1));
            uint facet_aoScore(uint f) {
                return (((f >> 12) & 15u) << 7) + ((f >> 6) & 63u) + (f & 63u);
            }
            uint facet_axisSlot;
            void facet_fetchTerrain() {
                uint quadIndex = uint(gl_VertexIndex) / 4u;
                uvec4 q = facet_quads[quadIndex];
                uint cornerIndex = uint(gl_VertexIndex) & 3u;
                vec2 corner = facet_CORNERS[cornerIndex];
                FacetSectionDesc d = facet_descs[gl_InstanceIndex];
                vec3 minCorner = vec3(float(q.x & 63u), float((q.x >> 6) & 63u),
                        float((q.x >> 12) & 63u));
                uint axis = (q.x >> 18) & 3u;
                bool negativeFacing = ((q.x >> 20) & 1u) != 0u;
                uint localQuad = quadIndex - uint(d.axisOffset.x / 16u);
                uint lightBase = uint(d.lightBase) + localQuad * 2u;
                uint lw0 = facet_auxWords[lightBase];
                uint lw1 = facet_auxWords[lightBase + 1u];
                uint s0 = facet_aoScore(lw0 & 0xFFFFu);
                uint s1 = facet_aoScore((lw0 >> 16u) & 0xFFFFu);
                uint s2 = facet_aoScore(lw1 & 0xFFFFu);
                uint s3 = facet_aoScore((lw1 >> 16u) & 0xFFFFu);
                bool useDiag03 = (s0 + s3) > (s1 + s2);
                bool mirrorU = negativeFacing == (axis == 2u);
                // AO diagonals: the flipped diagonal is the rotation (x,y) -> (y,1-x), which
                // keeps the CCW winding and moves the shared edge onto the (slot0,slot3) pair.
                if (useDiag03 != mirrorU) {
                    corner = vec2(corner.y, 1.0 - corner.x);
                }
                if (mirrorU) {
                    corner.x = 1.0 - corner.x;
                }
                uint extentU = (q.y & 15u) + 1u;
                uint extentV = ((q.y >> 6) & 15u) + 1u;
                vec3 local = minCorner;
                if (axis == 0u) {
                    local.z += corner.x * float(extentU);
                    local.y += corner.y * float(extentV);
                } else if (axis == 1u) {
                    local.x += corner.x * float(extentU);
                    local.z += corner.y * float(extentV);
                } else {
                    local.x += corner.x * float(extentU);
                    local.y += corner.y * float(extentV);
                }
                facet_Position = local;
                facet_RegionOffset = vec3(d.section * 16 - cameraPositionInt) - cameraPositionFract;
                float shade = float((q.z >> 24) & 255u) / 255.0;
                vec3 tint = ((q.w & (1u << 24)) != 0u)
                        ? vec3(float(q.w & 255u), float((q.w >> 8) & 255u),
                                float((q.w >> 16) & 255u)) / 255.0
                        : vec3(1.0);
                uint slot = uint(corner.x) + 2u * uint(corner.y);
                facet_axisSlot = slot;
                uint lightWord = (slot < 2u) ? lw0 : lw1;
                uint field = (lightWord >> ((slot & 1u) * 16u)) & 0xFFFFu;
                float aoFactor = float((field >> 12) & 15u) / 15.0;
                // The baked vertex-colour alpha byte is split across the record
                // (PackedAxisQuad.alpha): its low seven bits ride in word3's flags
                // byte and its top bit in word0 bit 29 - word0's old top byte now
                // carries the 12-bit texture cells' high bits. 255 for canonical
                // FaceBakery faces, a real translucency for a mod baker's quad
                // (WATER-02).
                float alpha = float(((q.w >> 25) & 127u) | (((q.x >> 29) & 1u) << 7u)) / 255.0;
                facet_Color = vec4(tint * shade * aoFactor, alpha);
                facet_LightCoord = ivec2(int((field >> 6) & 63u) * 4, int(field & 63u) * 4);
                float cellU = float((q.z & 255u) | (((q.x >> 21u) & 15u) << 8u));
                float cellV = float(((q.z >> 8u) & 255u) | (((q.x >> 25u) & 15u) << 8u));
                bool flipU = (axis == 0u && !negativeFacing) || (axis == 2u && negativeFacing);
                bool flipV = (axis != 1u) || negativeFacing;
                vec2 uvCorner = vec2(flipU ? (1.0 - corner.x) : corner.x,
                        flipV ? (1.0 - corner.y) : corner.y);
                // Pack faces are never merged, so each carries its own orientation.
                uvCorner = facet_orientUv(facet_unitOrientation(q.x, q.y), uvCorner);
                vec2 cells = vec2(float(max(atlasSize.x / 16, 1)),
                        float(max(atlasSize.y / 16, 1)));
                facet_TexCoord = (vec2(cellU, cellV)
                        + uvCorner * vec2(float(extentU), float(extentV))) / cells;
                if (axis == 0u) {
                    facet_Normal = vec3(negativeFacing ? -1.0 : 1.0, 0.0, 0.0);
                } else if (axis == 1u) {
                    facet_Normal = vec3(0.0, negativeFacing ? -1.0 : 1.0, 0.0);
                } else {
                    facet_Normal = vec3(0.0, 0.0, negativeFacing ? -1.0 : 1.0);
                }
            }
            uint facet_fetchEntityRaw() {
                FacetSectionDesc d = facet_descs[gl_InstanceIndex];
                if (d.mcEntityBase < 0) {
                    return 0u;
                }
                uint localQuad = uint(gl_VertexIndex) / 4u - uint(d.axisOffset.x / 16u);
                uint element = uint(d.mcEntityBase) + localQuad;
                return (facet_auxWords[element >> 1u] >> ((element & 1u) * 16u)) & 0xFFFFu;
            }
            vec2 facet_fetchMidRaw() {
                FacetSectionDesc d = facet_descs[gl_InstanceIndex];
                if (d.midTexCoordBase < 0) {
                    return vec2(0.0);
                }
                uint localQuad = uint(gl_VertexIndex) / 4u - uint(d.axisOffset.x / 16u);
                uint word = uint(d.midTexCoordBase) * 2u + localQuad * 2u;
                return vec2(uintBitsToFloat(facet_auxWords[word]),
                        uintBitsToFloat(facet_auxWords[word + 1u]));
            }
            vec4 facet_fetchMidBlock() {
                FacetSectionDesc d = facet_descs[gl_InstanceIndex];
                if (d.midBlockBase < 0) {
                    return vec4(0.0);
                }
                uint quadIndex = uint(gl_VertexIndex) / 4u;
                uint localQuad = quadIndex - uint(d.axisOffset.x / 16u);
                uint packed = facet_auxWords[uint(d.midBlockBase) + localQuad * 4u + facet_axisSlot];
                return facet_unpackMidBlock(packed);
            }
            vec4 facet_fetchTangent() {
                uint quadIndex = uint(gl_VertexIndex) / 4u;
                uvec4 q = facet_quads[quadIndex];
                uint axis = (q.x >> 18) & 3u;
                bool negativeFacing = ((q.x >> 20) & 1u) != 0u;
                float facing = negativeFacing ? -1.0 : 1.0;
                vec3 tangent = axis == 0u ? vec3(0.0, 0.0, -facing)
                        : (axis == 1u ? vec3(1.0, 0.0, 0.0) : vec3(facing, 0.0, 0.0));
                uint orientation = facet_unitOrientation(q.x, q.y);
                if (orientation == 0u) {
                    return vec4(tangent, 1.0);
                }
                // The canonical bitangent is T x N; swapping or flipping one UV axis turns the
                // tangent with it and reverses the handedness.
                float handedness = 1.0;
                if ((orientation & 4u) != 0u) {
                    vec3 normal = axis == 0u ? vec3(facing, 0.0, 0.0)
                            : (axis == 1u ? vec3(0.0, facing, 0.0) : vec3(0.0, 0.0, facing));
                    tangent = cross(tangent, normal);
                    handedness = -handedness;
                }
                if ((orientation & 1u) != 0u) {
                    tangent = -tangent;
                    handedness = -handedness;
                }
                if ((orientation & 2u) != 0u) {
                    handedness = -handedness;
                }
                return vec4(tangent, handedness);
            }
            """;

    private static final String GENERAL_HEADER = COMMON_HEADER + """
            layout(std430, set = 0, binding = 49) readonly buffer FacetTerrainQuads {
                float facet_generalWords[];
            };
            layout(std430, set = 0, binding = 51) readonly buffer FacetTerrainRects {
                vec4 facet_textureRects[];
            };
            uint facet_aoScore(uint f) {
                return (((f >> 12) & 15u) << 7) + ((f >> 6) & 63u) + (f & 63u);
            }
            int facet_generalCorner;
            float facet_unpackNormalComponent(int packed, int shift) {
                int raw = (packed >> shift) & 0x3FF;
                int signedValue = raw >= 512 ? raw - 1024 : raw;
                return float(signedValue) / 511.0;
            }
            void facet_fetchTerrain() {
                uint quadIndex = uint(gl_VertexIndex) / 4u;
                int corner = gl_VertexIndex & 3;
                FacetSectionDesc d = facet_descs[gl_InstanceIndex];
                uint localQuad = quadIndex - uint(d.generalOffset.x / 84u);
                uint glightBase = uint(d.lightBase) + (uint(d.axisCount) + localQuad) * 2u;
                uint glw0 = facet_auxWords[glightBase];
                uint glw1 = facet_auxWords[glightBase + 1u];
                uint gs0 = facet_aoScore(glw0 & 0xFFFFu);
                uint gs1 = facet_aoScore((glw0 >> 16u) & 0xFFFFu);
                uint gs2 = facet_aoScore(glw1 & 0xFFFFu);
                uint gs3 = facet_aoScore((glw1 >> 16u) & 0xFFFFu);
                // AO diagonal as an equal-winding label rotation: the shared 6-index pattern
                // fixes the (0,2) diagonal, and the flipped diagonal (1,3) is the cyclic shift
                // corner -> corner-1 (mod 4).
                if ((gs0 + gs2) < (gs1 + gs3)) {
                    corner = (corner + 3) & 3;
                }
                facet_generalCorner = corner;
                uint wordBase = quadIndex * 21u;
                vec3 local = vec3(facet_generalWords[wordBase + uint(corner * 3)],
                        facet_generalWords[wordBase + uint(corner * 3) + 1u],
                        facet_generalWords[wordBase + uint(corner * 3) + 2u]);
                facet_Position = local;
                facet_RegionOffset = vec3(d.section * 16 - cameraPositionInt) - cameraPositionFract;
                int textureIndex = floatBitsToInt(facet_generalWords[wordBase + 12u]);
                vec4 rect = facet_textureRects[0];
                int cellCount = max(atlasSize.x / 16, 1) * max(atlasSize.y / 16, 1);
                if (textureIndex > 0 && textureIndex < cellCount) {
                    rect = facet_textureRects[textureIndex];
                }
                int uvBits = floatBitsToInt(facet_generalWords[wordBase + 16u + uint(corner)]);
                vec2 localUv = vec2(float(uvBits & 0xFFFF), float((uvBits >> 16) & 0xFFFF))
                        / 32768.0;
                facet_TexCoord = rect.xy + localUv * rect.zw;
                int flags = floatBitsToInt(facet_generalWords[wordBase + 15u]);
                vec3 tint = ((flags & 1) != 0)
                        ? vec3(float((flags >> 8) & 255), float((flags >> 16) & 255),
                                float((flags >> 24) & 255)) / 255.0
                        : vec3(1.0);
                uint gslot = uint(corner);
                uint glightWord = (gslot < 2u) ? glw0 : glw1;
                uint gfield = (glightWord >> ((gslot & 1u) * 16u)) & 0xFFFFu;
                float aoFactor = float((gfield >> 12) & 15u) / 15.0;
                int shadeWord = floatBitsToInt(facet_generalWords[wordBase + 20u]);
                float shade = float(shadeWord & 255) / 255.0;
                // The shade word's second byte is the baked vertex-colour alpha
                // (GeneralQuad.alpha): a mod fluid's or baker's real translucency
                // survives into the vertex colour (WATER-02).
                float alpha = float((shadeWord >> 8) & 255) / 255.0;
                facet_Color = vec4(tint * aoFactor * shade, alpha);
                facet_LightCoord = ivec2(int((gfield >> 6) & 63u) * 4, int(gfield & 63u) * 4);
                int normalPacked = floatBitsToInt(facet_generalWords[wordBase + 14u]);
                facet_Normal = vec3(facet_unpackNormalComponent(normalPacked, 0),
                        facet_unpackNormalComponent(normalPacked, 10),
                        facet_unpackNormalComponent(normalPacked, 20));
            }
            uint facet_fetchEntityRaw() {
                FacetSectionDesc d = facet_descs[gl_InstanceIndex];
                if (d.mcEntityBase < 0) {
                    return 0u;
                }
                uint localQuad = uint(d.axisCount)
                        + (uint(gl_VertexIndex) / 4u - uint(d.generalOffset.x / 84u));
                uint element = uint(d.mcEntityBase) + localQuad;
                return (facet_auxWords[element >> 1u] >> ((element & 1u) * 16u)) & 0xFFFFu;
            }
            vec2 facet_fetchMidRaw() {
                FacetSectionDesc d = facet_descs[gl_InstanceIndex];
                if (d.midTexCoordBase < 0) {
                    return vec2(0.0);
                }
                uint localQuad = uint(d.axisCount)
                        + (uint(gl_VertexIndex) / 4u - uint(d.generalOffset.x / 84u));
                uint word = uint(d.midTexCoordBase) * 2u + localQuad * 2u;
                return vec2(uintBitsToFloat(facet_auxWords[word]),
                        uintBitsToFloat(facet_auxWords[word + 1u]));
            }
            vec4 facet_fetchMidBlock() {
                FacetSectionDesc d = facet_descs[gl_InstanceIndex];
                if (d.midBlockBase < 0) {
                    return vec4(0.0);
                }
                int corner = gl_VertexIndex & 3;
                uint localQuad = uint(d.axisCount)
                        + (uint(gl_VertexIndex) / 4u - uint(d.generalOffset.x / 84u));
                uint packed = facet_auxWords[uint(d.midBlockBase) + localQuad * 4u + uint(corner)];
                return facet_unpackMidBlock(packed);
            }
            vec2 facet_unpackLocalUv(int corner) {
                uint quadIndex = uint(gl_VertexIndex) / 4u;
                uint wordBase = quadIndex * 21u;
                int uvBits = floatBitsToInt(facet_generalWords[wordBase + 16u + uint(corner)]);
                return vec2(float(uvBits & 0xFFFF), float((uvBits >> 16) & 0xFFFF))
                        / 32768.0;
            }
            vec4 facet_fetchTangent() {
                uint quadIndex = uint(gl_VertexIndex) / 4u;
                uint wordBase = quadIndex * 21u;
                vec3 p0 = vec3(facet_generalWords[wordBase],
                        facet_generalWords[wordBase + 1u], facet_generalWords[wordBase + 2u]);
                vec3 p1 = vec3(facet_generalWords[wordBase + 3u],
                        facet_generalWords[wordBase + 4u], facet_generalWords[wordBase + 5u]);
                vec3 p2 = vec3(facet_generalWords[wordBase + 6u],
                        facet_generalWords[wordBase + 7u], facet_generalWords[wordBase + 8u]);
                vec3 p3 = vec3(facet_generalWords[wordBase + 9u],
                        facet_generalWords[wordBase + 10u], facet_generalWords[wordBase + 11u]);
                vec2 uv0 = facet_unpackLocalUv(0);
                vec2 uv1 = facet_unpackLocalUv(1);
                vec2 uv2 = facet_unpackLocalUv(2);
                vec2 uv3 = facet_unpackLocalUv(3);
                vec3 n = facet_Normal;
                vec3 e1 = p1 - p0;
                vec3 e2 = p2 - p0;
                vec2 d1 = uv1 - uv0;
                vec2 d2 = uv2 - uv0;
                float det = d1.x * d2.y - d2.x * d1.y;
                if (abs(det) < 1e-12) {
                    e1 = p2 - p0;
                    e2 = p3 - p0;
                    d1 = uv2 - uv0;
                    d2 = uv3 - uv0;
                    det = d1.x * d2.y - d2.x * d1.y;
                }
                if (abs(det) >= 1e-12) {
                    float r = 1.0 / det;
                    vec3 t = (e1 * d2.y - e2 * d1.y) * r;
                    vec3 b = (-e1 * d2.x + e2 * d1.x) * r;
                    vec3 tOrtho = t - n * dot(n, t);
                    if (dot(tOrtho, tOrtho) >= 1e-12) {
                        vec3 T = tOrtho * inversesqrt(dot(tOrtho, tOrtho));
                        float w = dot(cross(T, n), b) < 0.0 ? -1.0 : 1.0;
                        return vec4(T, w);
                    }
                }
                vec3 ref = abs(n.x) < 0.9 ? vec3(1.0, 0.0, 0.0) : vec3(0.0, 0.0, 1.0);
                return vec4(normalize(cross(ref, n)), 1.0);
            }
            """;
}

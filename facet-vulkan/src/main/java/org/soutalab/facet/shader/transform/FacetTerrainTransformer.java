/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 * Native GLSL AST transformer for Facet's terrain vertex-pulling ABI (Method A,
 * diagnosis T0-2): the transformed vertex shader reads the 16 B PackedAxisQuad /
 * 84 B GeneralQuad streams and the auxiliary columns from Lane 1's resident slabs
 * through the storage-buffer fetch declared by {@link FacetTerrainFetch}, instead of
 * receiving vertices through binding-0 attributes no Lane 1 draw ever binds.
 */
package org.soutalab.facet.shader.transform;

import org.soutalab.facet.core.shader.TerrainVertexRequirements;
import org.soutalab.facet.shader.transform.parameter.FacetTerrainParameters;
import org.soutalab.facet.shader.transform.parameter.Parameters;
import org.taumc.glsl.Transformer;

import java.util.HashMap;
import java.util.Map;

public final class FacetTerrainTransformer {

    private FacetTerrainTransformer() {
    }

    /**
     * Inspects a terrain vertex shader source (post-preprocessing) to determine which optional
     * per-vertex attributes the pack reads, driving Facet's auxiliary-column generation (gap G-5).
     */
    public static TerrainVertexRequirements detectVertexRequirements(String vertexSource) {
        if (vertexSource == null || vertexSource.isEmpty()) {
            return TerrainVertexRequirements.NONE;
        }
        // Per-name indexOf plus a word-boundary verify instead of contains
        // guards plus regex finds, and instead of a whole-source token scan:
        // batch benchmarking (seats 376-425) showed the token scan slower
        // than the old guards when names are absent or some are present,
        // because it always walks every character. indexOf keeps the JDK's
        // vectorized rejection of absent names, and the boundary check is
        // exactly the old patterns' ruling: each name starts and ends with a
        // word character, so before/after not [A-Za-z0-9_] is regex \\b for
        // these names, and a longer identifier containing the name (for
        // example mc_EntityCount or _mc_Entity) never counts.
        boolean mcEntity = hasWord(vertexSource, "mc_Entity");
        boolean normal = hasWord(vertexSource, "gl_Normal")
                || hasWord(vertexSource, "vaNormal")
                || hasWord(vertexSource, "iris_Normal");
        boolean tangent = hasWord(vertexSource, "at_tangent");
        boolean midTexCoord = hasWord(vertexSource, "mc_midTexCoord")
                || hasWord(vertexSource, "gl_MultiTexCoord3");
        boolean midBlock = hasWord(vertexSource, "at_midBlock");
        if (!mcEntity && !normal && !tangent && !midTexCoord && !midBlock) {
            return TerrainVertexRequirements.NONE;
        }
        return new TerrainVertexRequirements(mcEntity, normal, tangent, midTexCoord, midBlock);
    }

    private static boolean hasWord(String source, String name) {
        int from = 0;
        while (true) {
            int at = source.indexOf(name, from);
            if (at < 0) {
                return false;
            }
            int end = at + name.length();
            boolean beforeOk = at == 0 || !isWordChar(source.charAt(at - 1));
            boolean afterOk = end == source.length() || !isWordChar(source.charAt(end));
            if (beforeOk && afterOk) {
                return true;
            }
            from = at + 1;
        }
    }

    private static boolean isWordChar(char c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_';
    }

    /**
     * Header prepended ahead of terrain vertex shaders: the Method A fetch declarations
     * (storage buffers, fetched-value globals, fetch functions) of
     * {@link FacetTerrainFetch} for the axis quad stream.
     */
    public static String terrainVertexHeader() {
        return terrainVertexHeader(false);
    }

    /**
     * Header prepended ahead of terrain vertex shaders, for one quad stream: the fetch
     * form of {@link FacetTerrainFetch#headerGlsl(boolean)}. The fetched values
     * ({@code facet_Position} and friends) are plain globals the fetch assigns at the
     * head of {@code main} - never vertex attributes, because no Lane 1 draw binds a
     * vertex buffer.
     */
    public static String terrainVertexHeader(boolean generalStream) {
        return FacetTerrainFetch.headerGlsl(generalStream);
    }

    /**
     * The header for a parameter set: its quad stream's variant, in the separate-AO
     * colour form when the pack's directives (carried on the parameters) ask for it.
     */
    public static String terrainVertexHeader(Parameters parameters) {
        return FacetTerrainFetch.headerGlsl(generalStream(parameters), separateAo(parameters));
    }

    /**
     * The pruned header for a parameter set and the post-transform vertex body's actual
     * attribute usage (S-3 dead-fetch pruning).
     */
    public static String terrainVertexHeader(Parameters parameters, FacetTerrainFetch.FetchUsage usage) {
        return FacetTerrainFetch.headerGlsl(generalStream(parameters), separateAo(parameters), usage);
    }

    /** The quad stream a parameter set targets; AXIS for anything not terrain-shaped. */
    public static boolean generalStream(Parameters parameters) {
        return parameters instanceof FacetTerrainParameters terrain
                && terrain.stream() == FacetTerrainParameters.Stream.GENERAL;
    }

    /** Whether a parameter set asks for the separate-AO fetch header form. */
    public static boolean separateAo(Parameters parameters) {
        return parameters instanceof FacetTerrainParameters terrain && terrain.separateAo();
    }

    /** Whether a parameter set targets a shadow pass. */
    public static boolean shadowPass(Parameters parameters) {
        return parameters instanceof FacetTerrainParameters terrain && terrain.shadowPass();
    }

    public static void transform(Transformer transformer, Parameters parameters, int glslVersion) {
        CommonTransformer.transform(transformer, parameters, true, glslVersion);

        switch (parameters.type) {
            case FRAGMENT -> transformFragment(transformer, parameters);
            case GEOMETRY -> transformGeometry(transformer, parameters);
            case VERTEX -> transformVertex(transformer, parameters);
            default -> throw new IllegalStateException(
                    "Unexpected Facet terrain patching shader type: " + parameters.type);
        }
    }

    public static void transformVertex(Transformer transformer, Parameters parameters) {
        transformer.injectVariable("vec4 iris_LightTexCoord;");
        transformer.injectFunction(
                "vec4 iris_ftransform() { return iris_ProjectionMatrix * (iris_ModelViewMatrix * facet_getVertexPosition()); }");
        transformer.injectFunction(
                "vec4 facet_getVertexPosition() { return vec4(facet_Position + facet_RegionOffset, 1.0); }");
        transformer.injectFunction(
                "void facet_terrain_init() { facet_fetchTerrain(); "
                        + "iris_LightTexCoord = vec4(vec2(facet_LightCoord), 0.0, 1.0); }");
        transformer.prependMain("facet_terrain_init();");
        transformShared(transformer, parameters);

        transformer.replaceExpression(
                "vec4(worldpos, 0.0)",
                "iris_ProjectionMatrix * gbufferModelView * vec4(worldpos, 1.0)");

        // The modern Iris attribute names read the same fetched values; a pack's own
        // declarations of them are removed first, so no vertex input survives the
        // transform (the fetch header declares the targets as plain globals).
        mapFetchedAttribute(transformer, "vaPosition", "facet_Position");
        mapFetchedAttribute(transformer, "vaColor", "facet_Color");
        mapFetchedAttribute(transformer, "vaUV0", "facet_TexCoord");
        mapFetchedAttribute(transformer, "vaUV2", "iris_LightTexCoord");
        mapFetchedAttribute(transformer, "vaNormal", "facet_Normal");
        mapFetchedAttribute(transformer, "iris_Normal", "facet_Normal");

        Map<String, String> vertexReplacements = new HashMap<>();
        vertexReplacements.put("gl_Vertex", "facet_getVertexPosition()");
        vertexReplacements.put("gl_MultiTexCoord0", "vec4(facet_TexCoord, 0.0, 1.0)");
        vertexReplacements.put("gl_MultiTexCoord1", "iris_LightTexCoord");
        vertexReplacements.put("gl_MultiTexCoord2", "iris_LightTexCoord");
        vertexReplacements.forEach(transformer::replaceExpression);

        // chunkOffset is the pack's name for the section's camera-relative origin: the
        // fetch computes it into facet_RegionOffset (a plain global, not a uniform -
        // the value is per section, derived in-shader from the descriptor and the pack
        // uniform block's cameraPosition, so nothing is left for the uniform harvest to
        // zero-write). The pack's own uniform declaration of it is removed.
        if (transformer.hasVariable("chunkOffset")) {
            transformer.removeVariable("chunkOffset");
        }
        transformer.replaceExpression("chunkOffset", "facet_RegionOffset");

        Map<String, String> vertexRenames = new HashMap<>();
        vertexRenames.put("gl_Color", "facet_Color");
        vertexRenames.put("ftransform", "iris_ftransform");
        vertexRenames.put("gl_Normal", "facet_Normal");
        transformer.rename(vertexRenames);
    }

    /**
     * Points every use of a pack-declared vertex attribute at the fetched global of the
     * same meaning, removing the pack's declaration so the compiled program carries no
     * vertex input for it.
     */
    private static void mapFetchedAttribute(Transformer transformer, String name, String fetched) {
        if (transformer.hasVariable(name)) {
            transformer.removeVariable(name);
        }
        transformer.replaceExpression(name, fetched);
    }

    public static void transformFragment(Transformer transformer, Parameters parameters) {
        transformShared(transformer, parameters);
    }

    private static void transformGeometry(Transformer transformer, Parameters parameters) {
        transformShared(transformer, parameters);
        transformer.replaceExpression(
                "toClipSpace3(mat3(gbufferModelView) * vec3(vertex) + gbufferModelView[3].xyz)",
                "vertex");
    }

    private static void transformShared(Transformer transformer, Parameters parameters) {
        CoreTransformHelper.injectMatrixUniforms(transformer);
    }
}

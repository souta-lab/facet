package org.soutalab.facet.shader.transform;

import org.taumc.glsl.Transformer;

import java.util.HashMap;
import java.util.Map;

/**
 * Shared core-profile transformation logic for matrix uniforms, texture matrices, and vertex attribute replacement.
 */
class CoreTransformHelper {

    /**
     * Inject matrix uniforms and rename FFP matrix builtins to iris_* equivalents.
     * Handles: ModelView, ModelViewInverse, Projection, ProjectionInverse, NormalMatrix, ModelViewProjectionMatrix, TextureMatrix[0..1], and LightmapTextureMatrix.
     */
    static void injectMatrixUniforms(Transformer transformer) {
        injectMatrixUniforms(transformer, ShaderInstancing.NONE);
    }

    /**
     * Declares the model-view and normal matrices as per-instance globals when the stage reads the
     * instance head, so the vertex stage can rebuild them from the instance rows. Every other stage
     * keeps them as uniforms, which the per-draw matrix upload still fills.
     */
    static void injectMatrixUniforms(Transformer transformer, ShaderInstancing instancing) {
        final boolean instanced = instancing != ShaderInstancing.NONE;
        // Rejects the layouts the attribute patch has no declarations for instead of emitting a
        // stage that references attributes nothing declares.
        if (instanced) {
            injectAttributeDecls(transformer, instancing);
        }
        if (instancing == ShaderInstancing.PARTICLE) {
            injectParticleInputs(transformer);
        } else if (instancing == ShaderInstancing.WEATHER) {
            injectWeatherInputs(transformer);
        }
        final boolean perInstanceMatrices = instancing.hasInstanceHead();

        transformer.injectVariable(perInstanceMatrices ? "mat4 iris_ModelViewMatrix;" : "uniform mat4 iris_ModelViewMatrix;");
        transformer.injectVariable(perInstanceMatrices ? "mat4 iris_ModelViewMatrixInverse;" : "uniform mat4 iris_ModelViewMatrixInverse;");
        transformer.injectVariable("uniform mat4 iris_ProjectionMatrix;");
        transformer.injectVariable("uniform mat4 iris_ProjectionMatrixInverse;");
        transformer.injectVariable(perInstanceMatrices ? "mat3 iris_NormalMatrix;" : "uniform mat3 iris_NormalMatrix;");
        transformer.injectVariable("uniform mat4 iris_LightmapTextureMatrix;");
        transformer.injectVariable("uniform mat4 iris_TextureMatrix;");

        if (perInstanceMatrices && !declaresInvariantPosition(transformer)) {
            transformer.injectVariable("invariant gl_Position;");
        }

        final Map<String, String> renames = new HashMap<>();
        renames.put("gl_ModelViewMatrix", "iris_ModelViewMatrix");
        renames.put("gl_ModelViewMatrixInverse", "iris_ModelViewMatrixInverse");
        renames.put("gl_ProjectionMatrix", "iris_ProjectionMatrix");
        renames.put("gl_ProjectionMatrixInverse", "iris_ProjectionMatrixInverse");
        renames.put("gl_NormalMatrix", "iris_NormalMatrix");
        transformer.rename(renames);

        final Map<String, String> replacements = new HashMap<>();
        replacements.put("gl_ModelViewProjectionMatrix", "(iris_ProjectionMatrix * iris_ModelViewMatrix)");
        replacements.put("gl_TextureMatrix[0]", "iris_TextureMatrix");
        replacements.put("gl_TextureMatrix[1]", "iris_LightmapTextureMatrix");
        replacements.forEach(transformer::replaceExpression);

        // Catch any remaining gl_TextureMatrix references (e.g. [2]-[7])
        transformer.replaceExpression("gl_TextureMatrix", "mat4[8](iris_TextureMatrix, iris_LightmapTextureMatrix, mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0))");
    }

    /**
     * Declares the two per-vertex inputs of the particle quad and the assembled vertex values the
     * rest of the patch reads. The quad carries only a corner offset and the corner's share of the
     * texture rectangle; position, colour, texture coordinate and lightmap are built in
     * {@code main} from the instance, so the stage must not declare the per-vertex attributes the
     * other layouts use.
     */
    private static void injectParticleInputs(Transformer transformer) {
        transformer.injectVariable("layout(location = " + GlslTransformHelpers.LOC_POSITION + ") in vec3 iris_ParticleOffset;");
        transformer.injectVariable("layout(location = " + GlslTransformHelpers.LOC_PRIMARY_UV + ") in vec2 iris_ParticleCorner;");
        transformer.injectVariable("vec4 iris_Vertex;");
        transformer.injectVariable("vec4 iris_Color;");
        transformer.injectVariable("vec4 iris_MultiTexCoord0;");
        transformer.injectVariable("vec4 iris_MultiTexCoord1;");
    }

    private static void injectWeatherInputs(Transformer transformer) {
        transformer.injectVariable("layout(location = " + GlslTransformHelpers.LOC_PRIMARY_UV + ") in vec2 iris_WeatherCorner;");
        transformer.injectVariable("uniform vec4 iris_WeatherParams0;");
        transformer.injectVariable("uniform vec4 iris_WeatherParams1;");
        transformer.injectVariable("uniform vec4 iris_WeatherParams2;");
        transformer.injectVariable("uniform vec4 iris_WeatherParams3;");
        transformer.injectVariable("vec4 iris_Vertex;");
        transformer.injectVariable("vec4 iris_Color;");
        transformer.injectVariable("vec4 iris_MultiTexCoord0;");
        transformer.injectVariable("vec4 iris_MultiTexCoord1;");
    }

    private static void injectAttributeDecls(Transformer transformer, ShaderInstancing instancing) {
        switch (instancing) {
            case WEATHER -> {
                // The weather feed contract (Neon ruling, 2026-11-27): five per-instance
                // vec4 attributes on the 80-byte instance record; locations are the single
                // source of truth in GlslTransformHelpers.
                transformer.injectVariable("layout(location = " + GlslTransformHelpers.LOC_WEATHER_COLUMN_SPAN + ") in vec4 iris_InstColumnSpan;");
                transformer.injectVariable("layout(location = " + GlslTransformHelpers.LOC_WEATHER_JITTER + ") in vec4 iris_InstJitter;");
                transformer.injectVariable("layout(location = " + GlslTransformHelpers.LOC_WEATHER_COLOR + ") in vec4 iris_InstWeatherColor;");
                transformer.injectVariable("layout(location = " + GlslTransformHelpers.LOC_WEATHER_PARAMS + ") in vec4 iris_InstWeatherParams;");
                transformer.injectVariable("layout(location = " + GlslTransformHelpers.LOC_WEATHER_LAYER + ") in vec4 iris_InstWeatherLayer;");
            }
            case PARTICLE, CUBE -> throw new UnsupportedOperationException(
                    "ShaderInstancing." + instancing + " has no attribute contract in the pack transform: "
                            + "Lane 2 owns its own particle/cube instancing, and the Angelica layouts "
                            + "collide with LOC_ENTITY_IDS (weather ruling section 2.3.4)");
            case NONE -> {
                // No per-instance attributes to declare.
            }
        }
    }

    /** Whether the stage already declares {@code invariant gl_Position;}, which a second declaration rejects. */
    private static boolean declaresInvariantPosition(Transformer transformer) {
        final boolean[] found = new boolean[1];
        transformer.mutateTree(root -> {
            for (int i = 0; i < root.getChildCount(); i++) {
                if ("invariantgl_Position;".equals(root.getChild(i).getText())) {
                    found[0] = true;
                    return;
                }
            }
        });
        return found[0];
    }

    /**
     * Inject VBO-less fullscreen triangle synthesis for composite/deferred/final
     * shaders (S4 final form): generates clip-space position and UV from
     * {@code gl_VertexIndex} (3 vertices covering NDC [-1, 1] x [-1, 1] with
     * UV [0, 1] x [0, 1]) so fullscreen passes require zero vertex attributes
     * and zero quad VBO.
     */
    static void injectCompositeVertexAttributes(Transformer transformer) {
        transformer.replaceExpression("gl_Vertex", "iris_fs_vertex()");
        transformer.replaceExpression("gl_MultiTexCoord0", "iris_fs_uv()");

        transformer.renameFunctionCall("ftransform", "iris_ftransform");
        // injectFunction prepends to the translation unit, so inject iris_ftransform
        // first and its callees (iris_fs_vertex / iris_fs_uv) after it so the helper
        // definitions precede iris_ftransform in GLSL declaration order.
        transformer.injectFunction("vec4 iris_ftransform() { return iris_fs_vertex(); }");
        transformer.injectFunction(
                "vec4 iris_fs_uv() { vec2 uv = vec2((gl_VertexIndex << 1) & 2, gl_VertexIndex & 2); return vec4(uv, 0.0, 1.0); }");
        transformer.injectFunction(
                "vec4 iris_fs_vertex() { vec2 uv = vec2((gl_VertexIndex << 1) & 2, gl_VertexIndex & 2); return vec4(uv * 2.0 - 1.0, 0.0, 1.0); }");

        ShaderTransformer.applyIntelHd4000Workaround(transformer);
    }
}

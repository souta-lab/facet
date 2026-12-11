package org.soutalab.facet.shader.transform;

import org.soutalab.facet.shader.model.ShaderType;
import org.soutalab.facet.shader.transform.parameter.AttributeParameters;
import org.soutalab.facet.shader.transform.parameter.Parameters;
import org.taumc.glsl.ShaderParser;
import org.taumc.glsl.Transformer;
import org.taumc.glsl.grammar.GLSLParser;

import java.util.HashSet;
import java.util.Set;

public class CommonTransformer {

	public static void transform(Transformer root, Parameters parameters, boolean core, int glslVersion) {
		boolean isVertex = parameters.type == ShaderType.VERTEX;
		boolean isFragment = parameters.type == ShaderType.FRAGMENT;

		// Fog distance is a fixed-function builtin in legacy GLSL; carry it
		// across stages as an explicit varying instead.
		root.rename("gl_FogFragCoord", "iris_FogFragCoord");
		if (isVertex) {
			root.injectVariable("out float iris_FogFragCoord;");
			root.prependMain("iris_FogFragCoord = 0.0f;");
		} else if (isFragment) {
			root.injectVariable("in float iris_FogFragCoord;");
		}

		if (isVertex) {
			root.injectVariable("out vec4 iris_FrontColor;");
			root.rename("gl_FrontColor", "iris_FrontColor");
			// Legacy packs read gl_Color in the composite vertex stage (e.g. Sildur's
			// Enhanced Default). The full-screen quad has no color attribute, so map it
			// to the same white-initialized out variable that gl_FrontColor uses.
			// Only COMPOSITE: other patches map gl_Color themselves (ATTRIBUTES to the
			// vertex color / modulator, Celeritas and DH terrain to _vert_color).
			if (parameters.patch == Patch.COMPOSITE) {
				root.rename("gl_Color", "iris_FrontColor");
			}
			root.prependMain("iris_FrontColor = vec4(1.0);");
		} else if (isFragment) {
			root.injectVariable("in vec4 iris_FrontColor;");
			root.rename("gl_Color", "iris_FrontColor");
		}

		if (isFragment) {
			flattenFragmentOutputs(root, parameters, core);
		}

		if (root.containsCall("texture") && root.hasVariable("texture")) {
			root.rename("texture", "gtexture");
		}

		if (root.hasVariable("glsm_renamed_texture")) {
			root.rename("glsm_renamed_texture", "gtexture");
		}

		// The pre-parse pass (GlslTransformHelpers.replaceTexture) renames the atlas
		// variable "texture" to "iris_texture_var" before this transformer runs, so the
		// two renames above never see it: the atlas kept its pre-parse name and no
		// consumer resolved it (diagnosis T0-5b). Rename it to the same canonical
		// "gtexture" the other spellings converge on; SamplerAliasDeduplicator then
		// folds "gtexture" itself into "tex" at the end of the transform.
		if (root.hasVariable("iris_texture_var")) {
			root.rename("iris_texture_var", "gtexture");
		}

		if (root.containsCall("gcolor") && root.hasVariable("gcolor")) {
			root.rename("gcolor", "gtexture");
		}

		root.rename("gl_Fog", "iris_Fog");
		for (String fogUniform : new String[] {
				"uniform float iris_FogDensity;", "uniform float iris_FogStart;",
				"uniform float iris_FogEnd;", "uniform vec4 iris_FogColor;"}) {
			root.injectVariable(fogUniform);
		}
		root.injectFunction("struct iris_FogParameters {vec4 color;float density;float start;float end;float scale;};");
		// The scale guards its degenerate span (diagnosis T1-2): a host whose fog
		// start equals its fog end (fog disabled states report both as the same
		// value) made the unguarded division produce +INF, and a reversed span
		// NaN through the packs' fog factor math. A zero scale is the defined
		// no-gradient value: the packs' clamp01(fogFactor) idiom then applies
		// fog by density alone instead of poisoning every fogged fragment.
		root.injectFunction("iris_FogParameters iris_Fog = iris_FogParameters(iris_FogColor, iris_FogDensity, iris_FogStart, iris_FogEnd, iris_FogEnd > iris_FogStart ? 1.0f / (iris_FogEnd - iris_FogStart) : 0.0f);");

		root.renameFunctionCall(GlslTransformHelpers.TEXTURE_RENAMES);
		for (String[] shadowRename : new String[][] {
				{"shadow2D", "texture"}, {"shadow2DLod", "textureLod"}}) {
			root.renameAndWrapShadow(shadowRename[0], shadowRename[1]);
		}
		AdaptiveShadowBoundsTransformer.transform(root, parameters.type);

		if (parameters instanceof AttributeParameters attributes && attributes.clipPlaneEmulation) {
			injectClipDistances(root, attributes);
		}
	}

	private static final String EMULATED_VERTEX_CLIP = buildEmulatedVertexClip();

	private static String buildEmulatedVertexClip() {
		String[] distances = new String[8];
		for (int plane = 0; plane < distances.length; plane++) {
			distances[plane] = "dot(glsm_ClipPlane[" + plane + "], _cp_ep)";
		}
		StringBuilder clip = new StringBuilder("{ vec4 _cp_ep = iris_ModelViewMatrix * iris_Vertex; ");
		clip.append("// native gl_ClipDistance\n");
		return clip.append('}').toString();
	}

	private static void flattenFragmentOutputs(Transformer root, Parameters parameters, boolean core) {
		if (root.containsCall("gl_FragColor")) {
			root.replaceExpression("gl_FragColor", "gl_FragData[0]");
		}
		if (!core) {
			return;
		}
		// Core profile has no gl_FragData array: split it into one
		// layout-qualified output per used index.
		Set<Integer> found = new HashSet<>();
		root.renameArray("gl_FragData", "iris_FragData", found);
		for (Integer i : found) {
			root.injectVariable("layout (location = " + i + ") out vec4 iris_FragData" + i + ";");
		}
		// Core profile also dropped GL_ALPHA_TEST. The 1.7.10 engine relies on
		// alpha test to discard transparent fragments, so re-create the discard
		// from the GLSM-tracked alpha reference value.
		if (found.contains(0) && parameters.patch != Patch.COMPOSITE && parameters.patch != Patch.COMPUTE) {
			root.injectVariable("uniform float iris_currentAlphaTest;");
			root.appendMain("if (iris_FragData0.a <= iris_currentAlphaTest) discard;");
		}
	}

	private static void injectClipDistances(Transformer root, AttributeParameters parameters) {
		if (true) {
			if (parameters.type == ShaderType.VERTEX) {
				injectNativeClipPlanes(root, false);
			}
			return;
		}
		if (!parameters.clipDiscard || parameters.hasGeometry || parameters.hasTesselation) return;
		if (parameters.type == ShaderType.VERTEX) {
			root.injectVariable("uniform vec4 glsm_ClipPlane[8];");
			
			
			root.prependMain(EMULATED_VERTEX_CLIP);
		} else if (parameters.type == ShaderType.FRAGMENT) {
			
			
			
		}
	}

	static void injectNativeClipPlanes(Transformer root, boolean sdlGpu) {
		root.injectVariable("uniform vec4 glsm_ClipPlane[8];");
		if (sdlGpu) {
			root.injectVariable("uniform int glsm_ClipPlaneMask;");
			// SDL GPU consumes declared clip distances even when no user clip plane is enabled.
			StringBuilder defaults = new StringBuilder("{ ");
			StringBuilder clip = new StringBuilder("{ if (glsm_ClipPlaneMask != 0) { vec4 _cp_ep = iris_ModelViewMatrix * iris_Vertex; ");
			for (int plane = 0; plane < 8; plane++) {
				defaults.append("gl_ClipDistance[").append(plane).append("] = 0.0; ");
				clip.append("if ((glsm_ClipPlaneMask & ").append(1 << plane).append(") != 0) ")
					.append("gl_ClipDistance[").append(plane).append("] = dot(glsm_ClipPlane[").append(plane).append("], _cp_ep); ");
			}
			final String applyPlanes = clip.append("} }").toString();
			root.prependMain(defaults.append('}').toString());
			root.mutateTree(tree -> {
				for (var function : GlslAstHelpers.collectAll(tree, GLSLParser.Function_definitionContext.class)) {
					if (!"main".equals(function.function_prototype().IDENTIFIER().getText())) continue;
					for (var jump : GlslAstHelpers.collectAll(function, GLSLParser.Jump_statementContext.class)) {
						if (jump.RETURN() == null) continue;
						var statement = jump.getParent().getParent();
						final String replacement = "{ " + applyPlanes + " return; }";
						if (statement instanceof GLSLParser.Statement_no_new_scopeContext) {
							GlslAstHelpers.replaceNode(statement, ShaderParser.parseSnippet(replacement, GLSLParser::statement_no_new_scope));
						} else {
							GlslAstHelpers.replaceNode(statement, ShaderParser.parseSnippet(replacement, GLSLParser::statement));
						}
					}
				}
			});
			root.appendMain(applyPlanes);
			return;
		}
		root.injectVariable("uniform bool glsm_ClipPlanesEnabled;");
		// Vulkan 1.3 §27.1: any static use of BuiltIn ClipDistance enables all declared clip
		// planes unconditionally; reading unwritten gl_ClipDistance[0..7] when
		// glsm_ClipPlanesEnabled is false is undefined behavior and clips away 100% of
		// non-terrain geometry on Intel ANV (UHD 630). Always initialize all 8 distances to 0.0
		// at main() entry before the conditional clip-plane dot products.
		StringBuilder zeroClip = new StringBuilder("{ ");
		StringBuilder applyClip = new StringBuilder(
			"{ if (glsm_ClipPlanesEnabled) { vec4 _cp_ep = iris_ModelViewMatrix * iris_Vertex; ");
		for (int plane = 0; plane < 8; plane++) {
			zeroClip.append("gl_ClipDistance[").append(plane).append("] = 0.0; ");
			applyClip.append("gl_ClipDistance[").append(plane)
				.append("] = dot(glsm_ClipPlane[").append(plane).append("], _cp_ep); ");
		}
		root.prependMain(zeroClip.append('}').toString());
		root.appendMain(applyClip.append("} }").toString());
	}
}

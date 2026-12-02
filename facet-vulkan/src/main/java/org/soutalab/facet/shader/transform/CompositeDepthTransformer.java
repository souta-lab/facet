package org.soutalab.facet.shader.transform;

import org.soutalab.facet.shader.model.ShaderType;
import org.soutalab.facet.shader.transform.parameter.Parameters;
import org.taumc.glsl.Transformer;

class CompositeDepthTransformer {

	public static void transform(Transformer transformer, Parameters parameters, int glslVersion) {
		CommonTransformer.transform(transformer, parameters, true, glslVersion);

		CoreTransformHelper.injectMatrixUniforms(transformer);

		if (parameters.type == ShaderType.VERTEX) {
			CoreTransformHelper.injectCompositeVertexAttributes(transformer);
		}

		// No centre-depth redirect (pack conversion audit P1-3): a pack's
		// `uniform float centerDepthSmooth` reads the std140 block member the
		// centre-depth sampler publishes into the frame state, exactly like
		// every other per-frame uniform. The Iris form - an injected 1x1
		// sampler the expression was rewritten to sample - existed only
		// because Iris computed the value in a fullscreen pass; Facet
		// computes it on the CPU, so the texture was a second supply of a
		// value the block already carried. A pack's own varying of the same
		// name is untouched either way: it never was a uniform reference.
	}
}

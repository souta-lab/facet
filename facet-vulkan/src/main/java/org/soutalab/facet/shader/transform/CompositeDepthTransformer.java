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
		// P1-3: centerDepthSmooth is supplied directly in the frame std140 UBO
		// (Std140UniformPacker), so no 1x1 sampler rewrite is injected here.
	}
}

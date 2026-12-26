package org.soutalab.facet.shader.model;

import java.util.Objects;

public class AlphaTest {
	public static final AlphaTest ALWAYS = new AlphaTest(AlphaTestFunction.ALWAYS, 0.0f);

	private final AlphaTestFunction function;
	private final float reference;

	public AlphaTest(AlphaTestFunction function, float reference) {
		this.function = Objects.requireNonNull(function, "function");
		if (!Float.isFinite(reference)) {
			throw new IllegalArgumentException("reference must be finite: " + reference);
		}
		this.reference = reference;
	}

	public AlphaTestFunction getFunction() {
		return function;
	}

	public float getReference() {
		return reference;
	}

	public String toExpression(String indentation) {
		return toExpression("gl_FragData[0].a", "iris_currentAlphaTest", indentation);
	}

	public String toExpression(String alphaAccessor, String alphaThreshold, String indentation) {
		// A null or blank accessor/threshold was concatenated verbatim
		// into the generated GLSL ("if (!(null < null))"), so the bad
		// argument only surfaced as a shader compile error far from its
		// cause; a null indentation did the same. Refuse each by name
		// here instead. An empty indentation stays legal (the pack
		// compiler passes one), and ALWAYS/NEVER keep their output.
		requireGlslOperand(alphaAccessor, "alphaAccessor");
		requireGlslOperand(alphaThreshold, "alphaThreshold");
		Objects.requireNonNull(indentation, "indentation");
		String expr = function.getExpression();

		if (function == AlphaTestFunction.ALWAYS) {
			return "// alpha test disabled\n";
		} else if (function == AlphaTestFunction.NEVER) {
			return "discard;\n";
		}

		return indentation + "if (!(" + alphaAccessor + " " + expr + " " + alphaThreshold + ")) {\n" +
			indentation + "    discard;\n" +
			indentation + "}\n";
	}

	private static void requireGlslOperand(String operand, String name) {
		Objects.requireNonNull(operand, name);
		if (operand.isBlank()) {
			throw new IllegalArgumentException(name + " must not be blank");
		}
	}

	@Override
	public int hashCode() {
		final int prime = 31;
		int result = 1;
		result = prime * result + ((function == null) ? 0 : function.hashCode());
		result = prime * result + Float.floatToIntBits(reference);
		return result;
	}

	@Override
	public boolean equals(Object obj) {
		if (this == obj)
			return true;
		if (obj == null)
			return false;
		if (getClass() != obj.getClass())
			return false;
		AlphaTest other = (AlphaTest) obj;
		if (function != other.function)
			return false;
		return Float.floatToIntBits(reference) == Float.floatToIntBits(other.reference);
	}
}

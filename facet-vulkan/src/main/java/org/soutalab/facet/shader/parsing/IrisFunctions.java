package org.soutalab.facet.shader.parsing;

import org.soutalab.facet.shader.stareval.expression.Expression;
import org.soutalab.facet.shader.stareval.function.AbstractTypedFunction;
import org.soutalab.facet.shader.stareval.function.B2BFunction;
import org.soutalab.facet.shader.stareval.function.BB2BFunction;
import org.soutalab.facet.shader.stareval.function.F2BFunction;
import org.soutalab.facet.shader.stareval.function.F2FFunction;
import org.soutalab.facet.shader.stareval.function.F2IFunction;
import org.soutalab.facet.shader.stareval.function.FF2BFunction;
import org.soutalab.facet.shader.stareval.function.FF2FFunction;
import org.soutalab.facet.shader.stareval.function.FFF2BFunction;
import org.soutalab.facet.shader.stareval.function.FFF2FFunction;
import org.soutalab.facet.shader.stareval.function.FunctionContext;
import org.soutalab.facet.shader.stareval.function.FunctionResolver;
import org.soutalab.facet.shader.stareval.function.FunctionReturn;
import org.soutalab.facet.shader.stareval.function.I2IFunction;
import org.soutalab.facet.shader.stareval.function.II2BFunction;
import org.soutalab.facet.shader.stareval.function.II2IFunction;
import org.soutalab.facet.shader.stareval.function.III2BFunction;
import org.soutalab.facet.shader.stareval.function.III2IFunction;
import org.soutalab.facet.shader.stareval.function.Type;
import org.soutalab.facet.shader.stareval.function.TypedFunction;
import org.soutalab.facet.shader.stareval.function.TypedFunction.Parameter;
import org.soutalab.facet.shader.stareval.function.V2FFunction;
import org.soutalab.facet.shader.stareval.function.V2IFunction;
import org.joml.Matrix2f;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector2f;
import org.joml.Vector2i;
import org.joml.Vector3f;
import org.joml.Vector3i;
import org.joml.Vector4f;
import org.joml.Vector4i;

import java.util.Arrays;
import java.util.Random;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * #   sin(x)
 * #   cos(x)
 * #   asin(x)
 * #   acos(x)
 * #   tan(x)
 * #   atan(x)
 * #   atan2(y, x)
 * #   torad(deg)
 * #   todeg(rad)
 * #   min(x, y ,...)
 * #   max(x, y, ...)
 * #   clamp(x, min, max)                             Limits a value to be between min and max values
 * #   abs(x)
 * #   floor(x)
 * #   ceil(x)
 * #   exp(x)
 * #   frac(x)
 * #   log(x)
 * #   pow(x)
 * #   random()
 * #   round(x)
 * #   signum(x)
 * #   sqrt(x)
 * #   fmod(x, y)                                     Similar to Math.floorMod()
 * #   if(cond, val, [cond2, val2, ...], val_else)    Select a value based one or more conditions
 * #   smooth([id], val, [fadeInTime, [fadeOutTime]]) Smooths a variable with custom fade-in time.
 * #                                                  The "id" must be unique, if not specified it is generated automatically
 * #                                                  Default fade time is 1 sec.
 * <p>
 * # Boolean functions
 * #   between(x, min, max)                           Check if a value is between min and max values
 * #   equals(x, y, epsilon)                          Compare two float values with error margin
 * #   in(x, val1, val2, ...)                         Check if a value equals one of several values
 */
public class IrisFunctions {
	public static final FunctionResolver functions;
	static final FunctionResolver.Builder builder = new FunctionResolver.Builder();

	static {
		{
			// Unary ops
			{
				IrisFunctions.<I2IFunction>addVectorizable("negate", (a) -> -a);
				IrisFunctions.addIntVecUnary("negate", (a) -> -a);
				IrisFunctions.<F2FFunction>add("negate", (a) -> -a);

				IrisFunctions.addUnaryOpJOML("negate", VectorType.VEC2, Vector2f::negate);
				IrisFunctions.addUnaryOpJOML("negate", VectorType.VEC3, Vector3f::negate);
				IrisFunctions.addUnaryOpJOML("negate", VectorType.VEC4, Vector4f::negate);

				// GLSL unary plus is the identity on arithmetic
				// operands; only the binary "+" was registered, so
				// +x / a + +b failed to parse and dropped the whole
				// custom uniform. Same operand kinds as negate
				// above (bool/bvec stay unregistered and fail
				// closed, as in GLSL); vector results are fresh
				// copies via addUnaryOpJOML/addIntVecUnary, never
				// the operand instance itself.
				IrisFunctions.<I2IFunction>addVectorizable("plus", (a) -> a);
				IrisFunctions.addIntVecUnary("plus", (a) -> a);
				IrisFunctions.<F2FFunction>add("plus", (a) -> a);

				IrisFunctions.addUnaryOpJOML("plus", VectorType.VEC2, (a, dest) -> dest.set(a));
				IrisFunctions.addUnaryOpJOML("plus", VectorType.VEC3, (a, dest) -> dest.set(a));
				IrisFunctions.addUnaryOpJOML("plus", VectorType.VEC4, (a, dest) -> dest.set(a));
			}
		}
		{
			// binary ops
			{
				IrisFunctions.<II2IFunction>addVectorizable("add", Integer::sum);
				IrisFunctions.addIntVecBinary("add", Integer::sum);
				IrisFunctions.<FF2FFunction>add("add", Float::sum);

				IrisFunctions.addBinaryOpJOML("add", VectorType.VEC2, Vector2f::add);
				IrisFunctions.addBinaryOpJOML("add", VectorType.VEC3, Vector3f::add);
				IrisFunctions.addBinaryOpJOML("add", VectorType.VEC4, Vector4f::add);

				// GLSL vector-scalar arithmetic: only the same-type
				// vec-vec and scalar forms above were registered (the
				// vec-scalar helpers only served min/max/mod), so a
				// custom uniform written f3 * 2.0 or 2 * i3 failed to
				// resolve and dropped. The scalar applies
				// component-wise in operand order; integer
				// division/remainder keep the guarded 0 above.
				IrisFunctions.addVecScalarBinary("add", Float::sum);
				IrisFunctions.addScalarVecBinary("add", Float::sum);
				IrisFunctions.addIntVecScalarBinary("add", Integer::sum);
				IrisFunctions.addScalarIntVecBinary("add", Integer::sum);
			}

			{
				IrisFunctions.<II2IFunction>addVectorizable("subtract", (a, b) -> a - b);
				IrisFunctions.addIntVecBinary("subtract", (a, b) -> a - b);
				IrisFunctions.<FF2FFunction>add("subtract", (a, b) -> a - b);

				IrisFunctions.addBinaryOpJOML("subtract", VectorType.VEC2, Vector2f::sub);
				IrisFunctions.addBinaryOpJOML("subtract", VectorType.VEC3, Vector3f::sub);
				IrisFunctions.addBinaryOpJOML("subtract", VectorType.VEC4, Vector4f::sub);
				IrisFunctions.addVecScalarBinary("subtract", (a, b) -> a - b);
				IrisFunctions.addScalarVecBinary("subtract", (a, b) -> a - b);
				IrisFunctions.addIntVecScalarBinary("subtract", (a, b) -> a - b);
				IrisFunctions.addScalarIntVecBinary("subtract", (a, b) -> a - b);
			}

			{
				IrisFunctions.<II2IFunction>addVectorizable("multiply", (a, b) -> a * b);
				IrisFunctions.addIntVecBinary("multiply", (a, b) -> a * b);
				IrisFunctions.<FF2FFunction>add("multiply", (a, b) -> a * b);

				IrisFunctions.addBinaryOpJOML("multiply", VectorType.VEC2, Vector2f::mul);
				IrisFunctions.addBinaryOpJOML("multiply", VectorType.VEC3, Vector3f::mul);
				IrisFunctions.addBinaryOpJOML("multiply", VectorType.VEC4, Vector4f::mul);
				IrisFunctions.addVecScalarBinary("multiply", (a, b) -> a * b);
				IrisFunctions.addScalarVecBinary("multiply", (a, b) -> a * b);
				IrisFunctions.addIntVecScalarBinary("multiply", (a, b) -> a * b);
				IrisFunctions.addScalarIntVecBinary("multiply", (a, b) -> a * b);
			}

			{
				// Zero-divisor guard (0.3 #343, re-found as q-facet-v040-0945):
				// GLSL leaves integer division/remainder by zero undefined, but
				// the raw Java operators throw an unchecked ArithmeticException
				// that escaped both pack loading (constant folding in
				// CallExpression.partialEval) and the per-frame custom-uniform
				// update (Std140UniformPacker -> CustomUniforms.updateAll has no
				// catch). Facet defines the guarded result as 0. The int divide
				// is registered here for the first time: previously int/int
				// resolved only through the float overload, losing exact int
				// semantics. Float division keeps IEEE semantics (x/0 -> inf),
				// which cannot throw.
				IrisFunctions.<II2IFunction>addVectorizable("divide", (a, b) -> b == 0 ? 0 : a / b);
				IrisFunctions.addIntVecBinary("divide", (a, b) -> b == 0 ? 0 : a / b);
				IrisFunctions.<FF2FFunction>add("divide", (a, b) -> a / b);

				IrisFunctions.addBinaryOpJOML("divide", VectorType.VEC2, Vector2f::div);
				IrisFunctions.addBinaryOpJOML("divide", VectorType.VEC3, Vector3f::div);
				IrisFunctions.addBinaryOpJOML("divide", VectorType.VEC4, Vector4f::div);
				IrisFunctions.addVecScalarBinary("divide", (a, b) -> a / b);
				IrisFunctions.addScalarVecBinary("divide", (a, b) -> a / b);
				IrisFunctions.addIntVecScalarBinary("divide", (a, b) -> b == 0 ? 0 : a / b);
				IrisFunctions.addScalarIntVecBinary("divide", (a, b) -> b == 0 ? 0 : a / b);
			}

			{
				IrisFunctions.<II2IFunction>addVectorizable("remainder", (a, b) -> b == 0 ? 0 : a % b);
				IrisFunctions.addIntVecBinary("remainder", (a, b) -> b == 0 ? 0 : a % b);
				IrisFunctions.<FF2FFunction>add("remainder", (a, b) -> a % b);
				// The % operator maps to remainder, but float
				// remainder was scalar-only while int/ivec had
				// every vec form, so sunVec % divisorVec,
				// sunVec % 2.0 and 1.0 % sunVec dropped.
				IrisFunctions.addVecVecBinary("remainder", (a, b) -> a % b);
				IrisFunctions.addVecScalarBinary("remainder", (a, b) -> a % b);
				IrisFunctions.addScalarVecBinary("remainder", (a, b) -> a % b);
				IrisFunctions.addIntVecScalarBinary("remainder", (a, b) -> b == 0 ? 0 : a % b);
				IrisFunctions.addScalarIntVecBinary("remainder", (a, b) -> b == 0 ? 0 : a % b);

			}

			{
				// GLSL bitwise and shift operators. Only the
				// arithmetic, comparison and logical operators were
				// registered, so a custom uniform written flags & 4,
				// biomeId >> 2 or ~mask failed to parse and dropped.
				// Int and ivec forms only, component-wise, including
				// the ivec/int and int/ivec mixes; float and bool
				// operands stay unregistered and fail closed. Shift
				// counts outside 0..31 are undefined in GLSL; Java's
				// masked count is kept rather than throwing, matching
				// the guarded integer divide above. Right shift is
				// arithmetic, as GLSL defines for signed int.
				IrisFunctions.<I2IFunction>addVectorizable("bitwiseNot", (a) -> ~a);
				IrisFunctions.addIntVecUnary("bitwiseNot", (a) -> ~a);

				IrisFunctions.<II2IFunction>addVectorizable("bitwiseAnd", (a, b) -> a & b);
				IrisFunctions.addIntVecBinary("bitwiseAnd", (a, b) -> a & b);
				IrisFunctions.addIntVecScalarBinary("bitwiseAnd", (a, b) -> a & b);
				IrisFunctions.addScalarIntVecBinary("bitwiseAnd", (a, b) -> a & b);

				IrisFunctions.<II2IFunction>addVectorizable("bitwiseOr", (a, b) -> a | b);
				IrisFunctions.addIntVecBinary("bitwiseOr", (a, b) -> a | b);
				IrisFunctions.addIntVecScalarBinary("bitwiseOr", (a, b) -> a | b);
				IrisFunctions.addScalarIntVecBinary("bitwiseOr", (a, b) -> a | b);

				IrisFunctions.<II2IFunction>addVectorizable("bitwiseXor", (a, b) -> a ^ b);
				IrisFunctions.addIntVecBinary("bitwiseXor", (a, b) -> a ^ b);
				IrisFunctions.addIntVecScalarBinary("bitwiseXor", (a, b) -> a ^ b);
				IrisFunctions.addScalarIntVecBinary("bitwiseXor", (a, b) -> a ^ b);

				IrisFunctions.<II2IFunction>addVectorizable("shiftLeft", (a, b) -> a << b);
				IrisFunctions.addIntVecBinary("shiftLeft", (a, b) -> a << b);
				IrisFunctions.addIntVecScalarBinary("shiftLeft", (a, b) -> a << b);
				IrisFunctions.addScalarIntVecBinary("shiftLeft", (a, b) -> a << b);

				IrisFunctions.<II2IFunction>addVectorizable("shiftRight", (a, b) -> a >> b);
				IrisFunctions.addIntVecBinary("shiftRight", (a, b) -> a >> b);
				IrisFunctions.addIntVecScalarBinary("shiftRight", (a, b) -> a >> b);
				IrisFunctions.addScalarIntVecBinary("shiftRight", (a, b) -> a >> b);
			}
			// GLSL matrix arithmetic operators (matN +/-/* matN,
			// matN * vecN, vecN * matN, matN * float, float * matN,
			// matN / float, -matN): only the constructors/conversions
			// were registered, so gbufferModelView * vec4(...) dropped.
			MatrixArithmetic.register();
		}
		{
			IrisFunctions.<II2BFunction>addBooleanVectorizable("equals", (a, b) -> a == b);
			IrisFunctions.<FF2BFunction>add("equals", (a, b) -> a == b);

			IrisFunctions.addBinaryToBooleanOpJOML("equal", VectorType.VEC2, false, Vector2f::equals);
			IrisFunctions.addBinaryToBooleanOpJOML("equal", VectorType.VEC3, false, Vector3f::equals);
			IrisFunctions.addBinaryToBooleanOpJOML("equal", VectorType.VEC4, false, Vector4f::equals);
			// GLSL equal(ivec, ivec) beside the float-vec forms:
			// only the == operator name ("equals" below) had ivec
			// forms, so equal(eyeBrightness, ivec2(0, 240)) dropped
			// as unresolvable. Priority 1 for the same constructor
			// ambiguity reason as the equals ivec forms below.
			IrisFunctions.addBinaryToBooleanOpJOML("equal", VectorType.I_VEC2, false, Vector2i::equals, 1);
			IrisFunctions.addBinaryToBooleanOpJOML("equal", VectorType.I_VEC3, false, Vector3i::equals, 1);
			IrisFunctions.addBinaryToBooleanOpJOML("equal", VectorType.I_VEC4, false, Vector4i::equals, 1);

			// The == operator parses to "equals" (IrisOptions), so the
			// operator name needs the same vec/ivec forms as equal();
			// without them sunPosition == moonPosition and
			// eyeBrightness == ivec2(0, 240) drop as unresolvable (#2578).
			// The ivec forms carry priority 1: ivec2(...) also resolves
			// to the array form the BooleanVectorizedFunction above is
			// keyed on, and equal priority would throw Ambiguity for
			// constructor operands. Declared/input ivecs are JOML-typed,
			// so the JOML form wins; array-form values still match the
			// array form alone.
			IrisFunctions.addBinaryToBooleanOpJOML("equals", VectorType.VEC2, false, Vector2f::equals);
			IrisFunctions.addBinaryToBooleanOpJOML("equals", VectorType.VEC3, false, Vector3f::equals);
			IrisFunctions.addBinaryToBooleanOpJOML("equals", VectorType.VEC4, false, Vector4f::equals);
			IrisFunctions.addBinaryToBooleanOpJOML("equals", VectorType.I_VEC2, false, Vector2i::equals, 1);
			IrisFunctions.addBinaryToBooleanOpJOML("equals", VectorType.I_VEC3, false, Vector3i::equals, 1);
			IrisFunctions.addBinaryToBooleanOpJOML("equals", VectorType.I_VEC4, false, Vector4i::equals, 1);

			// Vector != is "any component differs", not all (#2578).
			IrisFunctions.<II2BFunction>addBooleanVectorizable("notEquals", (a, b) -> a != b, true);
			IrisFunctions.<FF2BFunction>add("notEquals", (a, b) -> a != b);

			IrisFunctions.addBinaryToBooleanOpJOML("notEqual", VectorType.VEC2, true, Vector2f::equals);
			IrisFunctions.addBinaryToBooleanOpJOML("notEqual", VectorType.VEC3, true, Vector3f::equals);
			IrisFunctions.addBinaryToBooleanOpJOML("notEqual", VectorType.VEC4, true, Vector4f::equals);
			// GLSL notEqual(ivec, ivec): any component differs,
			// mirroring notEquals below (priority 1 as above).
			IrisFunctions.addBinaryToBooleanOpJOML("notEqual", VectorType.I_VEC2, true, Vector2i::equals, 1);
			IrisFunctions.addBinaryToBooleanOpJOML("notEqual", VectorType.I_VEC3, true, Vector3i::equals, 1);
			IrisFunctions.addBinaryToBooleanOpJOML("notEqual", VectorType.I_VEC4, true, Vector4i::equals, 1);

			IrisFunctions.addBinaryToBooleanOpJOML("notEquals", VectorType.VEC2, true, Vector2f::equals);
			IrisFunctions.addBinaryToBooleanOpJOML("notEquals", VectorType.VEC3, true, Vector3f::equals);
			IrisFunctions.addBinaryToBooleanOpJOML("notEquals", VectorType.VEC4, true, Vector4f::equals);
			IrisFunctions.addBinaryToBooleanOpJOML("notEquals", VectorType.I_VEC2, true, Vector2i::equals, 1);
			IrisFunctions.addBinaryToBooleanOpJOML("notEquals", VectorType.I_VEC3, true, Vector3i::equals, 1);
			IrisFunctions.addBinaryToBooleanOpJOML("notEquals", VectorType.I_VEC4, true, Vector4i::equals, 1);

			IrisFunctions.<II2BFunction>add("lessThanOrEquals", (a, b) -> a <= b);
			IrisFunctions.<FF2BFunction>add("lessThanOrEquals", (a, b) -> a <= b);

			IrisFunctions.<II2BFunction>add("moreThanOrEquals", (a, b) -> a >= b);
			IrisFunctions.<FF2BFunction>add("moreThanOrEquals", (a, b) -> a >= b);

			IrisFunctions.<II2BFunction>add("lessThan", (a, b) -> a < b);
			IrisFunctions.<FF2BFunction>add("lessThan", (a, b) -> a < b);

			IrisFunctions.<II2BFunction>add("moreThan", (a, b) -> a > b);
			IrisFunctions.<FF2BFunction>add("moreThan", (a, b) -> a > b);

			// GLSL relational functions: greaterThan/lessThanEqual/
			// greaterThanEqual were absent even scalar (only the
			// non-GLSL moreThan/lessThanOrEquals/moreThanOrEquals
			// spellings above), and none of the four had the
			// componentwise vec/ivec -> bvec forms, so
			// lessThan(vec3(...), vec3(...)) or greaterThan(a, b)
			// dropped the whole custom uniform while equal/notEqual
			// vec forms resolve. Scalar GLSL names plus vec2/3/4
			// and ivec2/3/4 forms returning bvec2/3/4.
			IrisFunctions.<II2BFunction>add("greaterThan", (a, b) -> a > b);
			IrisFunctions.<FF2BFunction>add("greaterThan", (a, b) -> a > b);
			IrisFunctions.<II2BFunction>add("lessThanEqual", (a, b) -> a <= b);
			IrisFunctions.<FF2BFunction>add("lessThanEqual", (a, b) -> a <= b);
			IrisFunctions.<II2BFunction>add("greaterThanEqual", (a, b) -> a >= b);
			IrisFunctions.<FF2BFunction>add("greaterThanEqual", (a, b) -> a >= b);
			IrisFunctions.addRelationalVecBinary("lessThan", (a, b) -> a < b, (a, b) -> a < b);
			IrisFunctions.addRelationalVecBinary("greaterThan", (a, b) -> a > b, (a, b) -> a > b);
			IrisFunctions.addRelationalVecBinary("lessThanEqual", (a, b) -> a <= b, (a, b) -> a <= b);
			IrisFunctions.addRelationalVecBinary("greaterThanEqual", (a, b) -> a >= b, (a, b) -> a >= b);
			// Scalar-broadcast mirrors of the relational forms
			// above, as step/min/max already broadcast:
			// lessThan(sunVec, 0.5), lessThan(0.5, sunVec) and
			// the ivec/int mirrors lessThan(cell, 240) /
			// lessThan(0, cell) dropped the custom uniform.
			IrisFunctions.addRelationalScalarBroadcast("lessThan", (a, b) -> a < b, (a, b) -> a < b);
			IrisFunctions.addRelationalScalarBroadcast("greaterThan", (a, b) -> a > b, (a, b) -> a > b);
			IrisFunctions.addRelationalScalarBroadcast("lessThanEqual", (a, b) -> a <= b, (a, b) -> a <= b);
			IrisFunctions.addRelationalScalarBroadcast("greaterThanEqual", (a, b) -> a >= b, (a, b) -> a >= b);
		}
		{

			IrisFunctions.<BB2BFunction>addVectorizable("equals", (a, b) -> a == b);
			IrisFunctions.<BB2BFunction>addVectorizable("notEquals", (a, b) -> a != b);
			// Bool-returning bvec forms beside the componentwise ones
			// above (the resolver keys on return type): a bool variable
			// fed by bvec == bvec resolves, and != is any-differ (#2578).
			IrisFunctions.addBooleanVectorizedOnly("equals", (BB2BFunction) (a, b) -> a == b, false);
			IrisFunctions.addBooleanVectorizedOnly("notEquals", (BB2BFunction) (a, b) -> a != b, true);
			// GLSL equal(bvec, bvec) / notEqual(bvec, bvec) in the
			// same bool-returning form as the vec/ivec forms above
			// (all-equal / any-differ, #2578); only the operator
			// names had bvec forms, so equal(flagsA, flagsB) over
			// declared bvecs dropped as unresolvable.
			IrisFunctions.addBooleanVectorizedOnly("equal", (BB2BFunction) (a, b) -> a == b, false);
			IrisFunctions.addBooleanVectorizedOnly("notEqual", (BB2BFunction) (a, b) -> a != b, true);
			// Logical and/or short-circuit (0.3 #343, q-facet-v040-0945):
			// a false first operand decides "and", a true first operand
			// decides "or", and the second operand is not evaluated.
			IrisFunctions.<BB2BFunction>addVectorizable("and", new BB2BFunction() {
				@Override
				public boolean eval(boolean a, boolean b) {
					return a && b;
				}

				@Override
				public Boolean decidedByFirstOperand(boolean a) {
					return a ? null : Boolean.FALSE;
				}
			});
			IrisFunctions.<BB2BFunction>addVectorizable("or", new BB2BFunction() {
				@Override
				public boolean eval(boolean a, boolean b) {
					return a || b;
				}

				@Override
				public Boolean decidedByFirstOperand(boolean a) {
					return a ? Boolean.TRUE : null;
				}
			});
			// GLSL logical xor: the ^^ operator and xor(bvec, bvec)
			// were absent beside and/or above, so a custom uniform
			// written a ^^ b or xor(flagsA, flagsB) dropped. Unlike
			// and/or it cannot short-circuit - both operands decide
			// the result - so it is the plain component-wise form,
			// which also gives the bool scalar form the operator
			// resolves through.
			IrisFunctions.<BB2BFunction>addVectorizable("xor", (a, b) -> a != b);
			IrisFunctions.<B2BFunction>addVectorizable("not", (a) -> !a);
			// GLSL vector relational reductions: any(bvec) /
			// all(bvec) were entirely unregistered, so a bool
			// custom uniform fed by any(flags) / all(flags) over
			// a declared bvec2/3/4 (or a not/and/or bvec result)
			// dropped, while not(bvec) above resolves.
			IrisFunctions.addBvecReduction("any", true);
			IrisFunctions.addBvecReduction("all", false);
		}

		{
			// these are also vectorizable in glsl
			// http://learnwebgl.brown37.net/12_shader_language/documents/webgl-reference-card-1_0.pdf
			// page 4

			{
				// Angle & Trigonometry Functions
				// GLSL defines these (and the exponential unaries
				// below) on genType; scalar-only registration dropped
				// any custom uniform written sin(vec3(...)) or
				// sqrt(vec2(...)), while sign/frac/round resolve on
				// vec2/3/4. Vec forms reuse addFloatVecUnary.

				// optifine
				IrisFunctions.<F2FFunction>add("torad", (a) -> (float) Math.toRadians(a));
				IrisFunctions.addFloatVecUnary("torad", (a) -> (float) Math.toRadians(a));
				IrisFunctions.<F2FFunction>add("todeg", (a) -> (float) Math.toDegrees(a));
				IrisFunctions.addFloatVecUnary("todeg", (a) -> (float) Math.toDegrees(a));

				IrisFunctions.<F2FFunction>add("radians", (a) -> (float) Math.toRadians(a));
				IrisFunctions.addFloatVecUnary("radians", (a) -> (float) Math.toRadians(a));
				IrisFunctions.<F2FFunction>add("degrees", (a) -> (float) Math.toDegrees(a));
				IrisFunctions.addFloatVecUnary("degrees", (a) -> (float) Math.toDegrees(a));


				IrisFunctions.<F2FFunction>add("sin", (a) -> (float) Math.sin(a));
				IrisFunctions.addFloatVecUnary("sin", (a) -> (float) Math.sin(a));
				IrisFunctions.<F2FFunction>add("cos", (a) -> (float) Math.cos(a));
				IrisFunctions.addFloatVecUnary("cos", (a) -> (float) Math.cos(a));
				IrisFunctions.<F2FFunction>add("tan", (a) -> (float) Math.tan(a));
				IrisFunctions.addFloatVecUnary("tan", (a) -> (float) Math.tan(a));
				IrisFunctions.<F2FFunction>add("asin", (a) -> (float) Math.asin(a));
				IrisFunctions.addFloatVecUnary("asin", (a) -> (float) Math.asin(a));
				IrisFunctions.<F2FFunction>add("acos", (a) -> (float) Math.acos(a));
				IrisFunctions.addFloatVecUnary("acos", (a) -> (float) Math.acos(a));
				IrisFunctions.<F2FFunction>add("atan", (a) -> (float) Math.atan(a));
				IrisFunctions.addFloatVecUnary("atan", (a) -> (float) Math.atan(a));
				IrisFunctions.<FF2FFunction>add("atan", (y, x) -> (float) Math.atan2(y, x));
				// optifine
				IrisFunctions.<FF2FFunction>add("atan2", (y, x) -> (float) Math.atan2(y, x));
				// GLSL atan(genType, genType) is component-wise; without
				// the vec forms atan(vec2(...), vec2(...)) dropped the
				// whole custom uniform, as pow/mod below did.
				IrisFunctions.addVecVecBinary("atan", (y, x) -> (float) Math.atan2(y, x));
				IrisFunctions.addVecVecBinary("atan2", (y, x) -> (float) Math.atan2(y, x));
				// Scalar-broadcast mirrors, as mod/min/step below:
				// without them atan(sunVec, 1.0) dropped.
				IrisFunctions.addVecScalarBinary("atan", (y, x) -> (float) Math.atan2(y, x));
				IrisFunctions.addScalarVecBinary("atan", (y, x) -> (float) Math.atan2(y, x));
				IrisFunctions.addVecScalarBinary("atan2", (y, x) -> (float) Math.atan2(y, x));
				IrisFunctions.addScalarVecBinary("atan2", (y, x) -> (float) Math.atan2(y, x));

				// R-314 (#443): hyperbolic trigonometry
				IrisFunctions.<F2FFunction>add("sinh", (a) -> (float) Math.sinh(a));
				IrisFunctions.addFloatVecUnary("sinh", (a) -> (float) Math.sinh(a));
				IrisFunctions.<F2FFunction>add("cosh", (a) -> (float) Math.cosh(a));
				IrisFunctions.addFloatVecUnary("cosh", (a) -> (float) Math.cosh(a));
				IrisFunctions.<F2FFunction>add("tanh", (a) -> (float) Math.tanh(a));
				IrisFunctions.addFloatVecUnary("tanh", (a) -> (float) Math.tanh(a));
				IrisFunctions.<F2FFunction>add("asinh", (a) -> (float) Math.log(a + Math.sqrt((double) a * a + 1.0)));
				IrisFunctions.addFloatVecUnary("asinh", (a) -> (float) Math.log(a + Math.sqrt((double) a * a + 1.0)));
				IrisFunctions.<F2FFunction>add("acosh", (a) -> (float) Math.log(a + Math.sqrt((double) a * a - 1.0)));
				IrisFunctions.addFloatVecUnary("acosh", (a) -> (float) Math.log(a + Math.sqrt((double) a * a - 1.0)));
				IrisFunctions.<F2FFunction>add("atanh", (a) -> (float) (0.5 * Math.log((1.0 + a) / (1.0 - a))));
				// GLSL genType forms of the angle/trigonometry
				// functions above: only the scalar forms (and
				// atan(vec, vec)) were registered, so
				// sin(sunVec) over a declared vecN dropped the
				// custom uniform, unlike sign/fract/round.
				IrisFunctions.addFloatVecUnary("atanh", (a) -> (float) (0.5 * Math.log((1.0 + a) / (1.0 - a))));
			}
			{
				// Exponential Functions
				IrisFunctions.<FF2FFunction>add("pow", (a, b) -> (float) Math.pow(a, b));
				IrisFunctions.addVecVecBinary("pow", (a, b) -> (float) Math.pow(a, b));
				// Scalar-broadcast mirrors: pow(sunVec, 2.0) and
				// pow(2.0, sunVec) dropped without them.
				IrisFunctions.addVecScalarBinary("pow", (a, b) -> (float) Math.pow(a, b));
				IrisFunctions.addScalarVecBinary("pow", (a, b) -> (float) Math.pow(a, b));
				IrisFunctions.<F2FFunction>add("exp", (a) -> (float) Math.exp(a));
				IrisFunctions.addFloatVecUnary("exp", (a) -> (float) Math.exp(a));
				IrisFunctions.<F2FFunction>add("log", (a) -> (float) Math.log(a));
				IrisFunctions.addFloatVecUnary("log", (a) -> (float) Math.log(a));
				// java does not have built ins: https://bugs.java.com/bugdatabase/view_bug.do?bug_id=4851627
				IrisFunctions.<F2FFunction>add("exp2", (a) -> (float) Math.pow(2, a));
				IrisFunctions.addFloatVecUnary("exp2", (a) -> (float) Math.pow(2, a));
				IrisFunctions.<F2FFunction>add("log2", (a) -> (float) (Math.log(a) / Math.log(2)));
				IrisFunctions.addFloatVecUnary("log2", (a) -> (float) (Math.log(a) / Math.log(2)));

				IrisFunctions.<F2FFunction>add("sqrt", (a) -> (float) Math.sqrt(a));
				IrisFunctions.addFloatVecUnary("sqrt", (a) -> (float) Math.sqrt(a));
				IrisFunctions.<F2FFunction>add("inversesqrt", (a) -> (float) (1.0 / Math.sqrt(a)));
				IrisFunctions.addFloatVecUnary("inversesqrt", (a) -> (float) (1.0 / Math.sqrt(a)));

				// optifine
				IrisFunctions.<F2FFunction>add("log10", (a) -> (float) Math.log10(a));
				IrisFunctions.addFloatVecUnary("log10", (a) -> (float) Math.log10(a));

				// TODO the base may be static so doing `log(2, x)` would be slower than `log(x)/log(2)`
				IrisFunctions.<FF2FFunction>add("log",
					(base, value) -> (float) (Math.log(value) / Math.log(base)));
				IrisFunctions.addVecVecBinary("log",
					(base, value) -> (float) (Math.log(value) / Math.log(base)));
				// Scalar-broadcast mirrors: log(2.0, sunVec) and
				// log(bases, 64.0) dropped without them.
				IrisFunctions.addVecScalarBinary("log",
					(base, value) -> (float) (Math.log(value) / Math.log(base)));
				IrisFunctions.addScalarVecBinary("log",
					(base, value) -> (float) (Math.log(value) / Math.log(base)));

				// cause I want consistency
				IrisFunctions.<F2FFunction>add("exp10", (a) -> (float) Math.pow(10, a));
				IrisFunctions.addFloatVecUnary("exp10", (a) -> (float) Math.pow(10, a));


				// GLSL ldexp(genType, genIType) scales by a power of
				// two; unregistered, a custom uniform using it failed
				// to resolve and dropped. Math.scalb is exactly
				// x * 2^exp with correct rounding, overflow to inf
				// and subnormal underflow.
				IrisFunctions.add("ldexp", new AbstractTypedFunction(Type.Float, new Type[]{Type.Float, Type.Int}) {
					@Override
					public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
						params[0].evaluateTo(context, functionReturn);
						float x = functionReturn.floatReturn;
						params[1].evaluateTo(context, functionReturn);
						functionReturn.floatReturn = Math.scalb(x, functionReturn.intReturn);
					}
				});
				IrisFunctions.addVecIVecBinary("ldexp", Math::scalb);
				// Scalar exponent broadcasts, as mod/min/step do:
				// ldexp(sunVec, 2) scales every component by 2^2.
				IrisFunctions.addVecIntScalarBinary("ldexp", Math::scalb);

			}

			{
				// Common Functions
				IrisFunctions.<I2IFunction>addVectorizable("abs", Math::abs);
				IrisFunctions.addIntVecUnary("abs", Math::abs);
				IrisFunctions.<F2FFunction>add("abs", Math::abs);

				IrisFunctions.addUnaryOpJOML("abs", VectorType.VEC2, Vector2f::absolute);
				IrisFunctions.addUnaryOpJOML("abs", VectorType.VEC3, Vector3f::absolute);
				IrisFunctions.addUnaryOpJOML("abs", VectorType.VEC4, Vector4f::absolute);

				// GLSL integer bit functions (genIType): bitCount,
				// findLSB, findMSB and bitfieldReverse were
				// unregistered, so a custom uniform using them
				// failed to resolve and dropped. findLSB returns
				// -1 for 0; findMSB returns -1 for 0 and -1, and
				// for negative values the position of the most
				// significant 0 bit.
				IrisFunctions.<I2IFunction>addVectorizable("bitCount", Integer::bitCount);
				IrisFunctions.addIntVecUnary("bitCount", Integer::bitCount);
				IrisFunctions.<I2IFunction>addVectorizable("findLSB",
					(a) -> a == 0 ? -1 : Integer.numberOfTrailingZeros(a));
				IrisFunctions.addIntVecUnary("findLSB",
					(a) -> a == 0 ? -1 : Integer.numberOfTrailingZeros(a));
				IrisFunctions.<I2IFunction>addVectorizable("findMSB",
					(a) -> a == 0 || a == -1 ? -1
						: 31 - Integer.numberOfLeadingZeros(a > 0 ? a : ~a));
				IrisFunctions.addIntVecUnary("findMSB",
					(a) -> a == 0 || a == -1 ? -1
						: 31 - Integer.numberOfLeadingZeros(a > 0 ? a : ~a));
				IrisFunctions.<I2IFunction>addVectorizable("bitfieldReverse", Integer::reverse);
				IrisFunctions.addIntVecUnary("bitfieldReverse", Integer::reverse);
				// GLSL floatBitsToInt/intBitsToFloat reinterpret the
				// bits (genType <-> genIType); unregistered, a custom
				// uniform using either failed to resolve and dropped.
				IrisFunctions.<F2IFunction>add("floatBitsToInt", Float::floatToRawIntBits);
				IrisFunctions.addFloatVecToIntVecUnary("floatBitsToInt", Float::floatToRawIntBits);
				IrisFunctions.add("intBitsToFloat", new AbstractTypedFunction(Type.Float, new Type[]{Type.Int}) {
					@Override
					public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
						params[0].evaluateTo(context, functionReturn);
						functionReturn.floatReturn = Float.intBitsToFloat(functionReturn.intReturn);
					}
				});
				IrisFunctions.addIntVecToFloatVecUnary("intBitsToFloat", Float::intBitsToFloat);
				// GLSL floatBitsToUint/uintBitsToFloat are the uint
				// spellings of the same bit reinterpretation
				// (genType <-> genUType); unregistered, a custom
				// uniform using either failed to resolve and dropped
				// while the int spellings above resolved. Stareval
				// has no uint type, so int/ivec carries the uint
				// bits, exactly as pack/unpack does: the value is
				// the raw 32-bit pattern, sign included.
				IrisFunctions.<F2IFunction>add("floatBitsToUint", Float::floatToRawIntBits);
				IrisFunctions.addFloatVecToIntVecUnary("floatBitsToUint", Float::floatToRawIntBits);
				IrisFunctions.add("uintBitsToFloat", new AbstractTypedFunction(Type.Float, new Type[]{Type.Int}) {
					@Override
					public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
						params[0].evaluateTo(context, functionReturn);
						functionReturn.floatReturn = Float.intBitsToFloat(functionReturn.intReturn);
					}
				});
				IrisFunctions.addIntVecToFloatVecUnary("uintBitsToFloat", Float::intBitsToFloat);

				IrisFunctions.<F2FFunction>add("sign", Math::signum);
				IrisFunctions.addFloatVecUnary("sign", Math::signum);
				// GLSL sign(genIType): the int form was missing while
				// abs/min/max/clamp register scalar-int and ivec forms,
				// so sign(ivec3(...)) dropped the custom uniform and
				// sign(intVar) only resolved through the float overload.
				IrisFunctions.<I2IFunction>addVectorizable("sign",
						(a) -> a > 0 ? 1 : (a < 0 ? -1 : 0));
				IrisFunctions.addIntVecUnary("sign",
						(a) -> a > 0 ? 1 : (a < 0 ? -1 : 0));

				// optifine
				IrisFunctions.<F2FFunction>add("signum", Math::signum);
				IrisFunctions.addFloatVecUnary("signum", Math::signum);
				// The signum alias had no int/ivec mirror of the
				// sign forms above, so signum(eyeBrightness) over
				// a declared ivec2 dropped the custom uniform.
				IrisFunctions.<I2IFunction>addVectorizable("signum",
						(a) -> a > 0 ? 1 : (a < 0 ? -1 : 0));
				IrisFunctions.addIntVecUnary("signum",
						(a) -> a > 0 ? 1 : (a < 0 ? -1 : 0));

				// because my type checker can handle (float) -> float and (float) -> int,
				// floor doesn't require a cast to int, but does not cause issues if the float is too big and
				// casting to float and back would change the result

				IrisFunctions.<F2FFunction>add("floor", (a) -> (float) Math.floor(a));
				IrisFunctions.<F2IFunction>add("floor", (a) -> (int) Math.floor(a));

				IrisFunctions.addUnaryOpJOML("floor", VectorType.VEC2, Vector2f::floor);
				IrisFunctions.addUnaryOpJOML("floor", VectorType.VEC3, Vector3f::floor);
				IrisFunctions.addUnaryOpJOML("floor", VectorType.VEC4, Vector4f::floor);
				// The float->int scalar forms of floor/ceil/round
				// had no vec->ivec mirror, so an ivec custom
				// uniform fed floor(sunVec) dropped, unlike
				// floatBitsToInt which has the vec->ivec form.
				IrisFunctions.addFloatVecToIntVecUnary("floor", (a) -> (int) Math.floor(a));

				IrisFunctions.<F2FFunction>add("ceil", (a) -> (float) Math.ceil(a));
				IrisFunctions.<F2IFunction>add("ceil", (a) -> (int) Math.ceil(a));

				IrisFunctions.addUnaryOpJOML("ceil", VectorType.VEC2, Vector2f::ceil);
				IrisFunctions.addUnaryOpJOML("ceil", VectorType.VEC3, Vector3f::ceil);
				IrisFunctions.addUnaryOpJOML("ceil", VectorType.VEC4, Vector4f::ceil);
				IrisFunctions.addFloatVecToIntVecUnary("ceil", (a) -> (int) Math.ceil(a));

				IrisFunctions.<F2FFunction>add("frac", (a) -> (float) (a - Math.floor(a)));
				IrisFunctions.addFloatVecUnary("frac", (a) -> (float) (a - Math.floor(a)));
				// R-314 (#443): GLSL / OptiFine common functions
				IrisFunctions.<F2FFunction>add("fract", (a) -> (float) (a - Math.floor(a)));
				IrisFunctions.addFloatVecUnary("fract", (a) -> (float) (a - Math.floor(a)));
				// Round in double domain like floor/ceil: Math.round narrows the
				// float result to int range (round(3e9) -> 2147483648, NaN -> 0,
				// +-Inf -> +-2147483648). floor(a + 0.5) keeps Math.round's
				// half-up ties while the result saturates at float bounds.
				IrisFunctions.<F2FFunction>add("round", (a) -> (float) Math.floor(a + 0.5));
				IrisFunctions.addFloatVecUnary("round", (a) -> (float) Math.floor(a + 0.5));
				IrisFunctions.<F2IFunction>add("round", Math::round);
				// GLSL roundEven: ties go to the even neighbour, unlike
				// round's half-up. Math.rint is exactly that in double
				// domain, so large values, NaN and +-Inf keep round's
				// saturation behaviour instead of narrowing through int.
				IrisFunctions.<F2FFunction>add("roundEven", (a) -> (float) Math.rint(a));
				IrisFunctions.addFloatVecUnary("roundEven", (a) -> (float) Math.rint(a));
				IrisFunctions.<F2IFunction>add("roundEven", (a) -> (int) Math.rint(a));
				// Vec-to-ivec mirror of the scalar int form above, as
				// floor/ceil/round have: without it an ivec uniform fed
				// roundEven(sunVec) dropped. Cast saturates like the
				// scalar form.
				IrisFunctions.addFloatVecToIntVecUnary("roundEven", (a) -> (int) Math.rint(a));
				IrisFunctions.addFloatVecToIntVecUnary("round", Math::round);
				IrisFunctions.<F2FFunction>add("trunc", (a) -> a < 0.0f ? (float) Math.ceil(a) : (float) Math.floor(a));
				IrisFunctions.addFloatVecUnary("trunc",
						(a) -> a < 0.0f ? (float) Math.ceil(a) : (float) Math.floor(a));
				// floor/ceil/round each have a float-to-int form
				// beside the float/vec forms, but trunc had none,
				// so an int uniform fed trunc(x) and an ivec
				// uniform fed trunc(sunVec) dropped. The cast
				// saturates like the floor/ceil int forms.
				IrisFunctions.<F2IFunction>add("trunc",
						(a) -> (int) (a < 0.0f ? Math.ceil(a) : Math.floor(a)));
				IrisFunctions.addFloatVecToIntVecUnary("trunc",
						(a) -> (int) (a < 0.0f ? Math.ceil(a) : Math.floor(a)));
				// GLSL isnan/isinf(genType) return bool/bvec; neither was
				// registered, so a custom uniform guarding with isnan(x)
				// or isnan(vec3(...)) failed to resolve and dropped.
				IrisFunctions.<F2BFunction>add("isnan", Float::isNaN);
				IrisFunctions.addFloatVecToBoolVecUnary("isnan", Float::isNaN);
				IrisFunctions.<F2BFunction>add("isinf", Float::isInfinite);
				IrisFunctions.addFloatVecToBoolVecUnary("isinf", Float::isInfinite);
				// Math.floorMod throws ArithmeticException for a zero divisor; like divide/remainder
				// above, the guarded result is 0 (see fmod below).
				IrisFunctions.<II2IFunction>addVectorizable("mod", (a, b) -> b == 0 ? 0 : Math.floorMod(a, b));
				IrisFunctions.addIntVecBinary("mod", (a, b) -> b == 0 ? 0 : Math.floorMod(a, b));
				IrisFunctions.<FF2FFunction>add("mod", (a, b) -> (float) (a - b * Math.floor(a / b)));
				// GLSL mod(genType, genType) and mod(genType, float).
				IrisFunctions.addVecVecBinary("mod", (a, b) -> (float) (a - b * Math.floor(a / b)));
				IrisFunctions.addVecScalarBinary("mod", (a, b) -> (float) (a - b * Math.floor(a / b)));
				// Scalar-first mirrors mod(float, genType) and
				// mod(int, genIType): without them mod(360.0, angles)
				// / mod(240, cell) dropped, unlike min/max/step which
				// have scalar-first forms. Zero int divisor reads 0,
				// like the ivec-ivec form above.
				IrisFunctions.addScalarVecBinary("mod", (a, b) -> (float) (a - b * Math.floor(a / b)));
				IrisFunctions.addScalarIntVecBinary("mod", (a, b) -> b == 0 ? 0 : Math.floorMod(a, b));
				// The int mirror of mod(genType, float) was missing, so
				// mod(eyeBrightness, 16) over a declared ivec2 dropped.
				IrisFunctions.addIntVecScalarBinary("mod", (a, b) -> b == 0 ? 0 : Math.floorMod(a, b));
				IrisFunctions.<FFF2FFunction>add("smoothstep", (edge0, edge1, x) -> {
					// GLSL leaves edge0 == edge1 undefined; Facet defines it as
					// step(edge0, x) so packs get a deterministic boundary value.
					if (edge0 == edge1) {
						return x < edge0 ? 0.0f : 1.0f;
					}
					float t = Math.max(0.0f, Math.min(1.0f, (x - edge0) / (edge1 - edge0)));
					return t * t * (3.0f - 2.0f * t);
				});
				// #443: smoothstep with a vector x (scalar edges and vector edges)
				IrisFunctions.addScalarScalarVecTernary("smoothstep",
					(edge0, edge1, x) -> edge0 == edge1
						? (x < edge0 ? 0.0f : 1.0f)
						: smoothstepComponent(edge0, edge1, x));
				IrisFunctions.addVecVecVecTernary("smoothstep",
					(edge0, edge1, x) -> edge0 == edge1
						? (x < edge0 ? 0.0f : 1.0f)
						: smoothstepComponent(edge0, edge1, x));
				// Single-vec-edge scalar-x mirrors: smoothstep(lowVec, 1.0,
				// phase) / smoothstep(0.0, highVec, phase) dropped while the
				// scalar, scalar-scalar-vec and vec-vec-vec forms resolved.
				IrisFunctions.addVecScalarScalarTernary("smoothstep",
					(edge0, edge1, x) -> edge0 == edge1
						? (x < edge0 ? 0.0f : 1.0f)
						: smoothstepComponent(edge0, edge1, x));
				IrisFunctions.addScalarVecScalarTernary("smoothstep",
					(edge0, edge1, x) -> edge0 == edge1
						? (x < edge0 ? 0.0f : 1.0f)
						: smoothstepComponent(edge0, edge1, x));
				IrisFunctions.addVecVecScalarTernary("smoothstep",
					(edge0, edge1, x) -> edge0 == edge1
						? (x < edge0 ? 0.0f : 1.0f)
						: smoothstepComponent(edge0, edge1, x));
				// Mixed-edge mirror of the forms above:
				// smoothstep(vecN, float, vecN) and
				// smoothstep(float, vecN, vecN) were unregistered
				// and dropped the custom uniform.
				IrisFunctions.addSmoothstepMixedEdges(
					(edge0, edge1, x) -> edge0 == edge1
						? (x < edge0 ? 0.0f : 1.0f)
						: smoothstepComponent(edge0, edge1, x));

				// OptiFine vararg min/max (3-16 args) is registered below as a
				// fake vararg; the GLSL vecn min/max(vecn, float) forms follow
				// the vec-vec registrations (#443).
				IrisFunctions.<II2IFunction>addVectorizable("min", Math::min);
				IrisFunctions.addIntVecBinary("min", Math::min);
				IrisFunctions.<FF2FFunction>add("min", Math::min);

				IrisFunctions.addBinaryOpJOML("min", VectorType.VEC2, Vector2f::min);
				IrisFunctions.addBinaryOpJOML("min", VectorType.VEC3, Vector3f::min);
				IrisFunctions.addBinaryOpJOML("min", VectorType.VEC4, Vector4f::min);

				IrisFunctions.<II2IFunction>addVectorizable("max", Math::max);
				IrisFunctions.addIntVecBinary("max", Math::max);
				IrisFunctions.<FF2FFunction>add("max", Math::max);

				IrisFunctions.addBinaryOpJOML("max", VectorType.VEC2, Vector2f::max);
				IrisFunctions.addBinaryOpJOML("max", VectorType.VEC3, Vector3f::max);
				IrisFunctions.addBinaryOpJOML("max", VectorType.VEC4, Vector4f::max);

				// #443: GLSL genType min/max(genType, float)
				IrisFunctions.addVecScalarBinary("min", Math::min);
				IrisFunctions.addVecScalarBinary("max", Math::max);
				// GLSL genIType min/max(genIType, int): the int mirror
				// of the float scalar-bound forms above was missing, so
				// min(eyeBrightness, 240) over a declared ivec2 dropped.
				IrisFunctions.addIntVecScalarBinary("min", Math::min);
				IrisFunctions.addIntVecScalarBinary("max", Math::max);
				// Scalar-first mirrors: min(0.0, sunVec),
				// max(240, cell) failed to resolve and dropped,
				// unlike step(float, vecN) above.
				IrisFunctions.addScalarVecBinary("min", Math::min);
				IrisFunctions.addScalarVecBinary("max", Math::max);
				IrisFunctions.addScalarIntVecBinary("min", Math::min);
				IrisFunctions.addScalarIntVecBinary("max", Math::max);

				{
					// Fake vararg
					for (int length = 3; length <= 16; length++) {
						{
							// min float
							Type[] inputs = new Type[length];
							Arrays.fill(inputs, Type.Float);
							IrisFunctions.add("min", new AbstractTypedFunction(Type.Float, inputs) {
								@Override
								public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
									params[0].evaluateTo(context, functionReturn);
									float min = functionReturn.floatReturn;
									for (int i = 1; i < params.length; i++) {
										params[i].evaluateTo(context, functionReturn);
										min = Math.min(min, functionReturn.floatReturn);
									}
									functionReturn.floatReturn = min;
								}
							});
						}
						{
							// max float
							Type[] inputs = new Type[length];
							Arrays.fill(inputs, Type.Float);
							IrisFunctions.add("max", new AbstractTypedFunction(Type.Float, inputs) {
								@Override
								public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
									params[0].evaluateTo(context, functionReturn);
									float max = functionReturn.floatReturn;
									for (int i = 1; i < params.length; i++) {
										params[i].evaluateTo(context, functionReturn);
										max = Math.max(max, functionReturn.floatReturn);
									}
									functionReturn.floatReturn = max;
								}
							});
						}
						{
							// min int
							Type[] inputs = new Type[length];
							Arrays.fill(inputs, Type.Int);
							IrisFunctions.addVectorizable("min", new AbstractTypedFunction(Type.Int, inputs) {
								@Override
								public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
									params[0].evaluateTo(context, functionReturn);
									int min = functionReturn.intReturn;
									for (int i = 1; i < params.length; i++) {
										params[i].evaluateTo(context, functionReturn);
										min = Math.min(min, functionReturn.intReturn);
									}
									functionReturn.intReturn = min;
								}
							});
						}
						{
							// max int
							Type[] inputs = new Type[length];
							Arrays.fill(inputs, Type.Int);
							IrisFunctions.addVectorizable("max", new AbstractTypedFunction(Type.Int, inputs) {
								@Override
								public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
									params[0].evaluateTo(context, functionReturn);
									int max = functionReturn.intReturn;
									for (int i = 1; i < params.length; i++) {
										params[i].evaluateTo(context, functionReturn);
										max = Math.max(max, functionReturn.intReturn);
									}
									functionReturn.intReturn = max;
								}
							});
						}
					}
				}

				// if max < min => undefined behaviour
				// #443: GLSL genType clamp(genType, float, float)
				IrisFunctions.addVecScalarScalarTernary("clamp",
					(val, min, max) -> Math.max(min, Math.min(max, val)));
				// Mixed-bound clamp mirrors: clamp(vecN, vecN, float)
				// and clamp(vecN, float, vecN) were unregistered, so a
				// custom uniform with one per-component bound and one
				// scalar bound dropped, unlike the fma/mix broadcast
				// mirrors. Same component formula as above.
				IrisFunctions.addVecVecScalarTernary("clamp",
					(val, min, max) -> Math.max(min, Math.min(max, val)));
				IrisFunctions.addVecScalarVecTernary("clamp",
					(val, min, max) -> Math.max(min, Math.min(max, val)));
				IrisFunctions.<III2IFunction>addVectorizable("clamp",
					(val, min, max) -> Math.max(min, Math.min(max, val)));
				IrisFunctions.addIntVecTernary("clamp",
					(val, min, max) -> Math.max(min, Math.min(max, val)));
				// GLSL genIType clamp(genIType, int, int), as above.
				IrisFunctions.addIntVecScalarScalarTernary("clamp",
					(val, min, max) -> Math.max(min, Math.min(max, val)));
				// Mixed-bound int mirror of the float clamp forms:
				// clamp(ivecN, ivecN, int) / clamp(ivecN, int, ivecN)
				// were unregistered and dropped the custom uniform.
				IrisFunctions.addIntVecVecScalarTernary("clamp",
					(val, min, max) -> Math.max(min, Math.min(max, val)));
				IrisFunctions.addIntVecScalarVecTernary("clamp",
					(val, min, max) -> Math.max(min, Math.min(max, val)));
				IrisFunctions.<FFF2FFunction>add("clamp",
					(val, min, max) -> Math.max(min, Math.min(max, val)));
				IrisFunctions.addTernaryOpJOML("clamp", VectorType.VEC2, (val, min, max, dest) -> {
					val.min(max, dest);
					dest.max(min);
				});
				IrisFunctions.addTernaryOpJOML("clamp", VectorType.VEC3, (val, min, max, dest) -> {
					val.min(max, dest);
					dest.max(min);
				});
				IrisFunctions.addTernaryOpJOML("clamp", VectorType.VEC4, (val, min, max, dest) -> {
					val.min(max, dest);
					dest.max(min);
				});

				IrisFunctions.<FFF2FFunction>add("mix", (x, y, a) -> x + (y - x) * a);
				// #443: GLSL genType mix(genType, genType, float) and
				// mix(genType, genType, genType)
				IrisFunctions.addVecVecScalarTernary("mix", (x, y, a) -> x + (y - x) * a);
				IrisFunctions.addVecVecVecTernary("mix", (x, y, a) -> x + (y - x) * a);
				// Scalar-endpoint mirror of the vec-selector form:
				// mix(0.0, 1.0, phaseVec) dropped while
				// smoothstep(float, float, vecN) resolved.
				IrisFunctions.addScalarScalarVecTernary("mix", (x, y, a) -> x + (y - x) * a);
				// Mixed-endpoint mirrors mix(genType, float, float)
				// and mix(float, genType, float) were missing, so
				// mix(sunVec, 1.0, phase) and mix(0.0, sunVec, phase)
				// dropped, unlike the clamp/smoothstep mixed mirrors.
				IrisFunctions.addVecScalarScalarTernary("mix", (x, y, a) -> x + (y - x) * a);
				IrisFunctions.addMixScalarVecScalar();
				// GLSL mix(genType, genType, bool/genBType) selects
				// per component; without it mix(a, b, flag) and
				// mix(vec3, vec3, bvec3) dropped the custom uniform.
				IrisFunctions.addMixBoolSelector();

				// GLSL fma(genType, genType, genType) was unregistered, so a
				// custom uniform using fma(a, b, c) or fma(vec3(...), ...)
				// failed to resolve and dropped, while mix/clamp resolve
				// scalar and vec forms. Componentwise fused multiply-add.
				IrisFunctions.<FFF2FFunction>add("fma",
						(a, b, c) -> (float) Math.fma(a, b, c));
				IrisFunctions.addVecVecVecTernary("fma",
						(a, b, c) -> (float) Math.fma(a, b, c));
				// Scalar-broadcast mirrors, as mix(vec, vec, float)
				// and clamp(vec, float, float) already broadcast:
				// fma(sunVec, scaleVec, bias) and fma(sunVec, gain,
				// bias) dropped the custom uniform.
				IrisFunctions.addVecVecScalarTernary("fma",
						(a, b, c) -> (float) Math.fma(a, b, c));
				IrisFunctions.addVecScalarScalarTernary("fma",
						(a, b, c) -> (float) Math.fma(a, b, c));
				// The scalar-first/middle broadcast mirrors were
				// missing, so fma(gain, sunVec, biasVec),
				// fma(sunVec, gain, biasVec), fma(gain, scale,
				// biasVec) and fma(gain, sunVec, bias) dropped.
				IrisFunctions.addFmaBroadcastTernary(
						(a, b, c) -> (float) Math.fma(a, b, c));

				IrisFunctions.<II2IFunction>addVectorizable("step", (edge, x) -> (x < edge) ? 0 : 1);
				IrisFunctions.addIntVecBinary("step", (edge, x) -> (x < edge) ? 0 : 1);
				IrisFunctions.<FF2FFunction>add("step", (edge, x) -> (x < edge) ? 0 : 1);
				// #443: GLSL genType step(float, genType) and step(genType, genType)
				IrisFunctions.addScalarVecBinary("step", (edge, x) -> (x < edge) ? 0.0f : 1.0f);
				IrisFunctions.addVecVecBinary("step", (edge, x) -> (x < edge) ? 0.0f : 1.0f);
				IrisFunctions.addVecScalarBinary("step", (edge, x) -> (x < edge) ? 0.0f : 1.0f);

				// GLSL pack/unpack (packSnorm2x16, packUnorm2x16,
				// packHalf2x16, packSnorm4x8, packUnorm4x8 and the
				// five unpack forms) were unregistered, so a custom
				// uniform using any of them dropped whole. GLSL
				// returns uint; Facet has no uint type, so the int
				// carries the same bits.
				IrisFunctions.addPackUnpack();

				// GLSL bitfieldExtract(genIType, int, int) sign-extends
				// the extracted field; bitfieldInsert(genIType, genIType,
				// int, int) replaces it. Neither was registered, so a
				// custom uniform using either dropped whole.
				IrisFunctions.<III2IFunction>add("bitfieldExtract",
						IrisFunctions::bitfieldExtractComponent);
				IrisFunctions.addIntVecScalarScalarTernary("bitfieldExtract",
						IrisFunctions::bitfieldExtractComponent);
				IrisFunctions.addIntQuaternary("bitfieldInsert",
						IrisFunctions::bitfieldInsertComponent);
				IrisFunctions.addIntVecVecScalarScalar("bitfieldInsert",
						IrisFunctions::bitfieldInsertComponent);
				// Scalar-broadcast mirrors, as min/max already have:
				// step(edgeVec, 0.5), step(cellVec, 240) and
				// step(0, cellVec) were unregistered and dropped.
				IrisFunctions.addIntVecScalarBinary("step", (edge, x) -> (x < edge) ? 0 : 1);
				IrisFunctions.addScalarIntVecBinary("step", (edge, x) -> (x < edge) ? 0 : 1);
			}

			{
				// GLSL geometric functions on genType (float and
				// vec2/3/4; cross is vec3 only). None were registered,
				// so a custom uniform using e.g. normalize(vec3(...))
				// or dot(vec3(...), vec3(...)) failed to resolve and
				// the whole uniform dropped, while the neighbouring
				// common functions resolve on vectors.
				IrisFunctions.<F2FFunction>add("length", Math::abs);
				IrisFunctions.addVecToFloatUnary("length", IrisFunctions::geometricLength);
				IrisFunctions.<FF2FFunction>add("distance", (a, b) -> Math.abs(a - b));
				IrisFunctions.addVecVecToFloatBinary("distance", (a, b) -> {
					float[] diff = new float[a.length];
					for (int i = 0; i < a.length; i++) {
						diff[i] = a[i] - b[i];
					}
					return geometricLength(diff);
				});
				IrisFunctions.<FF2FFunction>add("dot", (a, b) -> a * b);
				IrisFunctions.addVecVecToFloatBinary("dot", IrisFunctions::geometricDot);
				IrisFunctions.addCross();
				IrisFunctions.<F2FFunction>add("normalize",
						a -> a == 0.0f ? 0.0f : a / Math.abs(a));
				IrisFunctions.addVecUnaryGeometric("normalize", a -> {
					float length = geometricLength(a);
					float[] out = new float[a.length];
					if (length > 0.0f) {
						for (int i = 0; i < a.length; i++) {
							out[i] = a[i] / length;
						}
					}
					return out;
				});
				IrisFunctions.<FFF2FFunction>add("faceforward",
						(n, i, nref) -> nref * i < 0.0f ? n : -n);
				IrisFunctions.addVecVecVecGeometric("faceforward", (n, i, nref) -> {
					float sign = geometricDot(nref, i) < 0.0f ? 1.0f : -1.0f;
					float[] out = new float[n.length];
					for (int j = 0; j < n.length; j++) {
						out[j] = sign * n[j];
					}
					return out;
				});
				IrisFunctions.<FF2FFunction>add("reflect",
						(i, n) -> i - 2.0f * n * i * n);
				IrisFunctions.addVecVecGeometric("reflect", (i, n) -> {
					float scale = 2.0f * geometricDot(n, i);
					float[] out = new float[i.length];
					for (int j = 0; j < i.length; j++) {
						out[j] = i[j] - scale * n[j];
					}
					return out;
				});
				IrisFunctions.<FFF2FFunction>add("refract", (i, n, eta) -> {
					float dot = n * i;
					float k = 1.0f - eta * eta * (1.0f - dot * dot);
					return k < 0.0f ? 0.0f : eta * i - (eta * dot + (float) Math.sqrt(k)) * n;
				});
				IrisFunctions.addVecVecScalarGeometric("refract", (i, n, eta) -> {
					float dot = geometricDot(n, i);
					float k = 1.0f - eta * eta * (1.0f - dot * dot);
					float[] out = new float[i.length];
					if (k >= 0.0f) {
						float scale = eta * dot + (float) Math.sqrt(k);
						for (int j = 0; j < i.length; j++) {
							out[j] = eta * i[j] - scale * n[j];
						}
					}
					return out;
				});
			}

			{
				// GLSL matrix functions. Only the constructors and
				// conversions were registered, so transpose(m),
				// determinant(m), inverse(m), matrixCompMult(a, b)
				// and outerProduct(c, r) failed to resolve and the
				// whole custom uniform dropped. Square mat2/3/4
				// forms only (Facet has no non-square matrix type,
				// so outerProduct is the square vec2/3/4 form).
				// Every result is a fresh matrix and the source is
				// only read, never mutated - it may be a shared
				// uniform. inverse() of a singular matrix is
				// undefined in GLSL and keeps JOML's result.
				addMatrixUnary("transpose", MatrixType.MAT2,
						m -> ((Matrix2f) m).transpose(new Matrix2f()));
				addMatrixUnary("transpose", MatrixType.MAT3,
						m -> ((Matrix3f) m).transpose(new Matrix3f()));
				addMatrixUnary("transpose", MatrixType.MAT4,
						m -> ((Matrix4f) m).transpose(new Matrix4f()));
				addMatrixUnary("inverse", MatrixType.MAT2,
						m -> ((Matrix2f) m).invert(new Matrix2f()));
				addMatrixUnary("inverse", MatrixType.MAT3,
						m -> ((Matrix3f) m).invert(new Matrix3f()));
				addMatrixUnary("inverse", MatrixType.MAT4,
						m -> ((Matrix4f) m).invert(new Matrix4f()));
				addMatrixDeterminant(MatrixType.MAT2, m -> ((Matrix2f) m).determinant());
				addMatrixDeterminant(MatrixType.MAT3, m -> ((Matrix3f) m).determinant());
				addMatrixDeterminant(MatrixType.MAT4, m -> ((Matrix4f) m).determinant());
				addMatrixBinary("matrixCompMult", MatrixType.MAT2,
						(a, b) -> ((Matrix2f) a).mulComponentWise((Matrix2f) b, new Matrix2f()));
				addMatrixBinary("matrixCompMult", MatrixType.MAT3,
						(a, b) -> ((Matrix3f) a).mulComponentWise((Matrix3f) b, new Matrix3f()));
				addMatrixBinary("matrixCompMult", MatrixType.MAT4,
						(a, b) -> ((Matrix4f) a).mulComponentWise((Matrix4f) b, new Matrix4f()));
				// outerProduct(c, r): column j is c scaled by r[j].
				addOuterProduct(VectorType.VEC2, MatrixType.MAT2, 2);
				addOuterProduct(VectorType.VEC3, MatrixType.MAT3, 3);
				addOuterProduct(VectorType.VEC4, MatrixType.MAT4, 4);
			}

			{
				// TODO: These might clash with the operators
				// Although we can have multiple return values so
			}


			{
				{
					IrisFunctions.<II2IFunction>addVectorizable("fmod", (a, b) -> b == 0 ? 0 : Math.floorMod(a, b));
					IrisFunctions.addIntVecBinary("fmod", (a, b) -> b == 0 ? 0 : Math.floorMod(a, b));
					IrisFunctions.<FF2FFunction>add("fmod", (a, b) -> (a % b + b) % b);
					IrisFunctions.addVecVecBinary("fmod", (a, b) -> (a % b + b) % b);
					// Scalar-first mirrors fmod(float, genType) and
					// fmod(int, genIType), as for mod above; zero int
					// divisor reads 0.
					IrisFunctions.addScalarVecBinary("fmod", (a, b) -> (a % b + b) % b);
					IrisFunctions.addScalarIntVecBinary("fmod", (a, b) -> b == 0 ? 0 : Math.floorMod(a, b));
					// Scalar-divisor mirrors, as mod above: without them
					// fmod(sunVec, 2.0) and fmod(cell, 4) dropped.
					IrisFunctions.addVecScalarBinary("fmod", (a, b) -> (a % b + b) % b);
					IrisFunctions.addIntVecScalarBinary("fmod", (a, b) -> b == 0 ? 0 : Math.floorMod(a, b));
				}
				{
					Random random = new Random();
					// randomInt(), randomInt(int bound), randomInt(int inclusiveMin, int exclusiveMax)
					// Random.nextInt(bound) throws for bound <= 0, and nextInt(b - a) overflows for a wide
					// span; both used to throw out of the per-frame custom-uniform update. A degenerate
					// bound reads as 0 and an empty or inverted [a, b) as a, the span taken in long.
					IrisFunctions.<V2IFunction>addVectorizable("randomInt", () -> random.nextInt());
					IrisFunctions.<I2IFunction>addVectorizable("randomInt", bound -> bound <= 0 ? 0 : random.nextInt(bound));
					IrisFunctions.<II2IFunction>addVectorizable("randomInt", (a, b) -> {
						long span = (long) b - (long) a;
						return span <= 0L ? a : (int) (a + random.nextLong(span));
					});

					// random, random(float min, float max)
					IrisFunctions.<V2FFunction>add("random", random::nextFloat);
					IrisFunctions.<FF2FFunction>add("random", (min, max) ->
						min + random.nextFloat() * (max - min));
				}
				{
					// if(boolean, primitive, primitive) -> primitive
					// if(boolean, xvec, xvec) -> xvec, plus the
					// component-wise if(bvec, xvec, xvec) -> xvec
					// registered by addIfBoolVecSelector below.
					// OptiFine vararg if(c1, v1, c2, v2, ..., default) is
					// registered below as a fake vararg for primitives and
					// vector types (#443).
					for (Type.Primitive type : Type.AllPrimitives) {
						add("if", new AbstractTypedFunction(type, new Type[]{Type.Boolean, type, type}) {
							@Override
							public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
								params[0].evaluateTo(context, functionReturn);

								params[
									functionReturn.booleanReturn ? 1 : 2
									].evaluateTo(context, functionReturn);

							}
						});
					}

					for (Type type : VectorType.AllVectorTypes) {
						add("if", new AbstractTypedFunction(type, new Type[]{Type.Boolean, type, type}) {
							@Override
							public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
								params[0].evaluateTo(context, functionReturn);

								params[
									functionReturn.booleanReturn ? 1 : 2
									].evaluateTo(context, functionReturn);

							}
						});
					}

					IrisFunctions.addIfBoolVecSelector();

					// Mixed scalar/vector value forms: if(isDay, sunVec, 0.0),
					// if(isDay, 0.0, sunVec) and the ivec/int mirrors. Only the
					// same-shape forms above were registered, so a mixed call
					// failed to resolve and dropped the custom uniform, unlike
					// mix's mixed endpoints. The scalar branch splats to every
					// component, like the vecN(float) constructor.
					addIfMixedScalarVector();

					{
						// FAKE vararg
						for (int length = 2; length <= 16; length++) {
							for (Type.Primitive type : Type.AllPrimitives) {
								Type[] params = new Type[length * 2 + 1];
								for (int i = 0; i < length * 2; i += 2) {
									params[i] = Type.Boolean;
									params[i + 1] = type;
								}
								params[length * 2] = type;
								int finalLength = length * 2;
								add("if", new AbstractTypedFunction(type, params) {
									@Override
									public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
										for (int i = 0; i < finalLength; i += 2) {
											params[i].evaluateTo(context, functionReturn);
											if (functionReturn.booleanReturn) {
												params[i + 1].evaluateTo(context, functionReturn);
												return;
											}
										}
										// No condition matched: the trailing
										// default is evaluated exactly once
										// (the old shape re-evaluated it after
										// every false condition).
										params[finalLength].evaluateTo(context, functionReturn);
									}
								});
							}
						}
						// #443: the same fake vararg for vector values, so
						// if(c1, vecA, c2, vecB, vecDefault) resolves too.
						for (int length = 2; length <= 16; length++) {
							for (Type type : VectorType.AllVectorTypes) {
								Type[] params = new Type[length * 2 + 1];
								for (int i = 0; i < length * 2; i += 2) {
									params[i] = Type.Boolean;
									params[i + 1] = type;
								}
								params[length * 2] = type;
								int finalLength = length * 2;
								add("if", new AbstractTypedFunction(type, params) {
									@Override
									public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
										for (int i = 0; i < finalLength; i += 2) {
											params[i].evaluateTo(context, functionReturn);
											if (functionReturn.booleanReturn) {
												params[i + 1].evaluateTo(context, functionReturn);
												return;
											}
										}
										params[finalLength].evaluateTo(context, functionReturn);
									}
								});
							}
						}
					}
				}
				{

					// smooth(target)
					builder.addDynamicFunction("smooth", Type.Float, () ->
						new AbstractTypedFunction(
							Type.Float,
							new Parameter[]{
								new Parameter(Type.Float, false), // target
							},
							0,
							false
						) {
							private final SmoothFloat smoothFloat = new SmoothFloat();

							@Override
							public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
								params[0].evaluateTo(context, functionReturn);
								float target = functionReturn.floatReturn;
								functionReturn.floatReturn = smoothFloat.updateAndGet(
									target,
									1,
									1
								);
							}
						});

					// smooth(id, target)
					builder.addDynamicFunction("smooth", Type.Float, () ->
						new AbstractTypedFunction(
							Type.Float,
							new Parameter[]{
								new Parameter(Type.Float, true), // id for backward compat with optifine
								new Parameter(Type.Float, false), // target
							},
							1,
							false
						) {
							private final SmoothFloat smoothFloat = new SmoothFloat();

							@Override
							public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
								params[1].evaluateTo(context, functionReturn);
								float target = functionReturn.floatReturn;
								functionReturn.floatReturn = smoothFloat.updateAndGet(
									target,
									1,
									1
								);
							}
						});

					// smooth(target, fadeTime)
					builder.addDynamicFunction("smooth", Type.Float, () ->
						new AbstractTypedFunction(
							Type.Float,
							new Parameter[]{
								new Parameter(Type.Float, false), // target
								new Parameter(Type.Float, false), // fadeTime
							},
							0,
							false
						) {
							private final SmoothFloat smoothFloat = new SmoothFloat();

							@Override
							public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
								params[0].evaluateTo(context, functionReturn);
								float target = functionReturn.floatReturn;

								params[1].evaluateTo(context, functionReturn);
								float fadeTime = functionReturn.floatReturn;

								functionReturn.floatReturn = smoothFloat.updateAndGet(
									target,
									fadeTime,
									fadeTime
								);
							}
						});

					// smooth(id, target, fadeTime)
					builder.addDynamicFunction("smooth", Type.Float, () ->
						new AbstractTypedFunction(
							Type.Float,
							new Parameter[]{
								new Parameter(Type.Float, true), // id for backward compat with optifine
								new Parameter(Type.Float, false), // target
								new Parameter(Type.Float, false), // fadeTime
							},
							1,
							false
						) {
							private final SmoothFloat smoothFloat = new SmoothFloat();

							@Override
							public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
								params[1].evaluateTo(context, functionReturn);
								float target = functionReturn.floatReturn;

								params[2].evaluateTo(context, functionReturn);
								float fadeTime = functionReturn.floatReturn;

								functionReturn.floatReturn = smoothFloat.updateAndGet(
									target,
									fadeTime,
									fadeTime
								);
							}
						});

					// smooth(target, fadeUpTime, fadeDownTime)
					builder.addDynamicFunction("smooth", Type.Float, () ->
						new AbstractTypedFunction(
							Type.Float,
							new Parameter[]{
								new Parameter(Type.Float, false), // target
								new Parameter(Type.Float, false), // fadeUpTime
								new Parameter(Type.Float, false), // fadeDownTime
							},
							0,
							false
						) {
							private final SmoothFloat smoothFloat = new SmoothFloat();

							@Override
							public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
								params[0].evaluateTo(context, functionReturn);
								float target = functionReturn.floatReturn;

								params[1].evaluateTo(context, functionReturn);
								float fadeUpTime = functionReturn.floatReturn;
								params[2].evaluateTo(context, functionReturn);
								float fadeDownTime = functionReturn.floatReturn;

								functionReturn.floatReturn = smoothFloat.updateAndGet(
									target,
									fadeUpTime,
									fadeDownTime
								);
							}
						});

					// smooth(id, target, fadeUpTime, fadeDownTime)
					builder.addDynamicFunction("smooth", Type.Float, () ->
						new AbstractTypedFunction(
							Type.Float,
							new Parameter[]{
								new Parameter(Type.Float, true), // id for backward compat with optifine
								new Parameter(Type.Float, false), // target
								new Parameter(Type.Float, false), // fadeUpTime
								new Parameter(Type.Float, false), // fadeDownTime
							},
							1,
							false
						) {
							private final SmoothFloat smoothFloat = new SmoothFloat();

							@Override
							public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
								params[1].evaluateTo(context, functionReturn);
								float target = functionReturn.floatReturn;

								params[2].evaluateTo(context, functionReturn);
								float fadeUpTime = functionReturn.floatReturn;
								params[3].evaluateTo(context, functionReturn);
								float fadeDownTime = functionReturn.floatReturn;

								functionReturn.floatReturn = smoothFloat.updateAndGet(
									target,
									fadeUpTime,
									fadeDownTime
								);
							}
						});
				}
			}
		}

		// casts
		{
			addImplicitCast(Type.Int, Type.Float, r -> r.floatReturn = r.intReturn);
			// this is actually done by round i think
			addExplicitCast(Type.Float, Type.Int, r -> r.intReturn = (int) r.floatReturn);

			// GLSL scalar cast constructors: float(x), int(x), bool(x) over the
			// three primitive types. Packs write these directly (float(worldTime));
			// only the toFloat/toInt helper names existed, so a cast spelled by
			// its GLSL type could not resolve and the declared variable dropped.
			// int() truncates toward zero (the same Java conversion toInt uses),
			// bool() tests non-zero. The same-type forms are identity copy
			// constructors: without float(float), float(1.5) would fall through
			// to int() plus the implicit int->float cast and lose its fraction.
			// Everything here is an explicit named function - no new <cast> is
			// registered, so implicit coercion elsewhere is unchanged.
			addCast("float", Type.Int, Type.Float, r -> r.floatReturn = r.intReturn);
			addCast("float", Type.Boolean, Type.Float, r -> r.floatReturn = r.booleanReturn ? 1.0f : 0.0f);
			addCast("float", Type.Float, Type.Float, r -> {});
			addCast("int", Type.Float, Type.Int, r -> r.intReturn = (int) r.floatReturn);
			addCast("int", Type.Boolean, Type.Int, r -> r.intReturn = r.booleanReturn ? 1 : 0);
			addCast("int", Type.Int, Type.Int, r -> {});
			addCast("bool", Type.Float, Type.Boolean, r -> r.booleanReturn = r.floatReturn != 0.0f);
			addCast("bool", Type.Int, Type.Boolean, r -> r.booleanReturn = r.intReturn != 0);
			addCast("bool", Type.Boolean, Type.Boolean, r -> {});
		}

		// boolean functions
		{
			IrisFunctions.<III2BFunction>add("between", (a, min, max) -> a >= min && a <= max);
			IrisFunctions.<FFF2BFunction>add("between", (a, min, max) -> a >= min && a <= max);

			IrisFunctions.<FFF2BFunction>add("equals", (a, b, epsilon) -> Math.abs(a - b) <= epsilon);

			// TODO: varargs
			{
				// FAKE vararg
				for (int length = 2; length <= 32; length++) {
					Type[] params = new Type[length];
					Arrays.fill(params, Type.Float);
					int finalLength = length;
					IrisFunctions.add("in", new AbstractTypedFunction(
						Type.Boolean,
						params
					) {
						@Override
						public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
							params[0].evaluateTo(context, functionReturn);
							float value = functionReturn.floatReturn;
							for (int i = 1; i < finalLength; i++) {
								params[i].evaluateTo(context, functionReturn);
								if (functionReturn.floatReturn == value) {
									functionReturn.booleanReturn = true;
									return;
								}
							}
							functionReturn.booleanReturn = false;
						}
					});
				}
				// Int mirror of in(...) above: without it an int
				// custom uniform such as in(biome, 1, 2, 3) could
				// only resolve through float casts, which collapse
				// distinct ints above 2^24 onto each other.
				for (int length = 2; length <= 32; length++) {
					Type[] params = new Type[length];
					Arrays.fill(params, Type.Int);
					int finalLength = length;
					IrisFunctions.add("in", new AbstractTypedFunction(
						Type.Boolean,
						params
					) {
						@Override
						public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
							params[0].evaluateTo(context, functionReturn);
							int value = functionReturn.intReturn;
							for (int i = 1; i < finalLength; i++) {
								params[i].evaluateTo(context, functionReturn);
								if (functionReturn.intReturn == value) {
									functionReturn.booleanReturn = true;
									return;
								}
							}
							functionReturn.booleanReturn = false;
						}
					});
				}
			}
		}

		// create vectors
		{
			for (Type.Primitive type : new Type.Primitive[]{Type.Boolean, Type.Int}) {
				for (int size = 2; size <= 4; size++) {
					TypedFunction function = new VectorConstructor(type, size);
					// TODO make it possible to do `vec3(vec2(0),0)`
					add(
						Character.toLowerCase(
							type.getClass().getSimpleName().charAt(0)
						) + "vec" + size, function);
				}
			}

			add("vec2", new AbstractTypedFunction(
				VectorType.VEC2,
				new Type[]{Type.Float, Type.Float}
			) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float x = functionReturn.floatReturn;

					params[1].evaluateTo(context, functionReturn);
					float y = functionReturn.floatReturn;

					// TODO: this can't be cached atm. If we swap this to a function provider we could
					functionReturn.objectReturn = new Vector2f(x, y);
				}
			});

			add("vec3", new AbstractTypedFunction(
				VectorType.VEC3,
				new Type[]{Type.Float, Type.Float, Type.Float}
			) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float x = functionReturn.floatReturn;

					params[1].evaluateTo(context, functionReturn);
					float y = functionReturn.floatReturn;

					params[2].evaluateTo(context, functionReturn);
					float z = functionReturn.floatReturn;

					// TODO: this can't be cached atm. If we swap this to a function provider we could
					functionReturn.objectReturn = new Vector3f(x, y, z);
				}
			});

			add("vec4", new AbstractTypedFunction(
				VectorType.VEC4,
				new Type[]{Type.Float, Type.Float, Type.Float, Type.Float}
			) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float x = functionReturn.floatReturn;

					params[1].evaluateTo(context, functionReturn);
					float y = functionReturn.floatReturn;

					params[2].evaluateTo(context, functionReturn);
					float z = functionReturn.floatReturn;

					params[3].evaluateTo(context, functionReturn);
					float w = functionReturn.floatReturn;

					// TODO: this can't be cached atm. If we swap this to a function provider we could
					functionReturn.objectReturn = new Vector4f(x, y, z, w);
				}
			});

			// Integer vector constructors producing the JOML forms (hunt H4-04):
			// the generic VectorConstructor above returns the array form, whose
			// type never matches a declared ivec* variable's JOML type in the
			// resolver's type-keyed map, so an ivec* custom uniform written the
			// natural way (ivec3(1, 2, 3)) could not resolve at all. These sit
			// beside it under the same names, keyed by their JOML return types.
			add("ivec2", new AbstractTypedFunction(
				VectorType.I_VEC2,
				new Type[]{Type.Int, Type.Int}
			) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					int x = functionReturn.intReturn;

					params[1].evaluateTo(context, functionReturn);
					int y = functionReturn.intReturn;

					functionReturn.objectReturn = new Vector2i(x, y);
				}
			});

			add("ivec3", new AbstractTypedFunction(
				VectorType.I_VEC3,
				new Type[]{Type.Int, Type.Int, Type.Int}
			) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					int x = functionReturn.intReturn;

					params[1].evaluateTo(context, functionReturn);
					int y = functionReturn.intReturn;

					params[2].evaluateTo(context, functionReturn);
					int z = functionReturn.intReturn;

					functionReturn.objectReturn = new Vector3i(x, y, z);
				}
			});

			add("ivec4", new AbstractTypedFunction(
				VectorType.I_VEC4,
				new Type[]{Type.Int, Type.Int, Type.Int, Type.Int}
			) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					int x = functionReturn.intReturn;

					params[1].evaluateTo(context, functionReturn);
					int y = functionReturn.intReturn;

					params[2].evaluateTo(context, functionReturn);
					int z = functionReturn.intReturn;

					params[3].evaluateTo(context, functionReturn);
					int w = functionReturn.intReturn;

					functionReturn.objectReturn = new Vector4i(x, y, z, w);
				}
			});

			// GLSL splat constructors: vec4(0.0), ivec3(1) repeat the one scalar in every component
			// (only the full-arity forms were registered, so a custom uniform written this way
			// could not resolve). Mixed forms such as vec4(vec3, float) are registered below.
			add("vec2", new AbstractTypedFunction(
				VectorType.VEC2,
				new Type[]{Type.Float}
			) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float v = functionReturn.floatReturn;
					functionReturn.objectReturn = new Vector2f(v);
				}
			});

			add("vec3", new AbstractTypedFunction(
				VectorType.VEC3,
				new Type[]{Type.Float}
			) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float v = functionReturn.floatReturn;
					functionReturn.objectReturn = new Vector3f(v, v, v);
				}
			});

			add("vec4", new AbstractTypedFunction(
				VectorType.VEC4,
				new Type[]{Type.Float}
			) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float v = functionReturn.floatReturn;
					functionReturn.objectReturn = new Vector4f(v, v, v, v);
				}
			});

			add("ivec2", new AbstractTypedFunction(
				VectorType.I_VEC2,
				new Type[]{Type.Int}
			) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					int v = functionReturn.intReturn;
					functionReturn.objectReturn = new Vector2i(v, v);
				}
			});

			add("ivec3", new AbstractTypedFunction(
				VectorType.I_VEC3,
				new Type[]{Type.Int}
			) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					int v = functionReturn.intReturn;
					functionReturn.objectReturn = new Vector3i(v, v, v);
				}
			});

			add("ivec4", new AbstractTypedFunction(
				VectorType.I_VEC4,
				new Type[]{Type.Int}
			) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					int v = functionReturn.intReturn;
					functionReturn.objectReturn = new Vector4i(v, v, v, v);
				}
			});

			// GLSL mixed and truncating float-vector constructors: vec4(sunPosition, 0.0),
			// vec4(vec2, vec2), vec3(vec4). Arguments are consumed component-wise left to
			// right, and a shape is legal exactly when it first reaches the result size at
			// its last argument (that argument may overshoot and is truncated). Only the
			// exact-arity and splat forms were registered, so every mixed call failed to
			// resolve and the custom uniform was dropped. Shapes that finish early (extra
			// arguments) or never reach the size stay unregistered and still drop.
			for (int size = 2; size <= 4; size++) {
				addFloatVectorConstructors(size, new int[size], 0, 0);
			}

			// GLSL cross-type vector conversion constructors:
			// vec3(ivec3), ivec3(vec3), vec3(bvec3), bvec3(vec3),
			// ivec3(bvec3), bvec3(ivec3), and truncating larger-source
			// forms such as vec2(ivec4). Only same-type mixed/truncating
			// forms were registered, so a custom uniform written with a
			// conversion constructor failed to resolve and dropped.
			// Under-filled forms (vec4(ivec2)) stay unregistered.
			addVectorConversionConstructors();

			// GLSL splat, mixed and truncating boolean-vector
			// constructors: bvec2(true), bvec3(flags, true),
			// bvec4(bvec2, bvec2), bvec2(flags3). Only the
			// exact-arity boolean forms were registered, so every
			// splat or mixed bvec call failed to resolve and the
			// custom uniform was dropped. Same shape rule as the
			// float forms, plus the single-scalar splat the vec
			// and ivec names already have.
			for (int size = 2; size <= 4; size++) {
				addBooleanVectorConstructors(size, new int[size], 0, 0);
				add("bvec" + size, new MixedBooleanVectorConstructor(size, new Type[]{Type.Boolean}));
			}

			// GLSL mixed and truncating int-vector constructors:
			// ivec3(eyeBrightness, 1), ivec4(ivec2, ivec2), ivec2(ivec3).
			// Only the float vec forms above were registered, so every
			// mixed ivec call failed to resolve and the custom uniform
			// was dropped. Same shape rule as the float forms: a shape
			// is legal exactly when it first reaches the result size at
			// its last argument (that argument may overshoot and is
			// truncated); shapes that finish early or never reach the
			// size stay unregistered and still drop.
			for (int size = 2; size <= 4; size++) {
				addIntVectorConstructors(size, new int[size], 0, 0);
			}

			// Matrix constructors (hunt H4-04): the diagonal form of each size
			// and the mat4 -> mat3 truncation, the shapes a pack can use to
			// give a mat* custom uniform a value. Same-type copies resolve
			// through the variable path and need no constructor.
			add("mat2", new AbstractTypedFunction(
				MatrixType.MAT2,
				new Type[]{Type.Float}
			) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float d = functionReturn.floatReturn;
					Matrix2f m = new Matrix2f();
					m.m00 = d;
					m.m11 = d;
					functionReturn.objectReturn = m;
				}
			});

			add("mat3", new AbstractTypedFunction(
				MatrixType.MAT3,
				new Type[]{Type.Float}
			) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float d = functionReturn.floatReturn;
					Matrix3f m = new Matrix3f();
					m.m00 = d;
					m.m11 = d;
					m.m22 = d;
					functionReturn.objectReturn = m;
				}
			});

			add("mat3", new AbstractTypedFunction(
				MatrixType.MAT3,
				new Type[]{MatrixType.MAT4}
			) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					functionReturn.objectReturn = new Matrix3f((Matrix4f) functionReturn.objectReturn);
				}
			});

			add("mat4", new AbstractTypedFunction(
				MatrixType.MAT4,
				new Type[]{Type.Float}
			) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float d = functionReturn.floatReturn;
					functionReturn.objectReturn = new Matrix4f().scale(d).m33(d);
				}
			});
		}

		// GLSL matN(matM) conversion constructors. A call copies the shared
		// upper-left block and fills the rest with identity. Assigning a
		// bare same-type variable already resolved through the variable
		// path, but the constructor call form was unregistered except for
		// mat3(mat4), so e.g. mat4(gbufferModelView) dropped the whole
		// custom uniform. JOML's copy constructors implement the same
		// block copy and identity fill; the two pairs JOML lacks (mat2
		// from mat4, mat4 from mat2) chain through mat3.
		{
			add("mat2", new MatrixConversionConstructor(MatrixType.MAT2, MatrixType.MAT2, m -> new Matrix2f((Matrix2f) m)));
			add("mat2", new MatrixConversionConstructor(MatrixType.MAT2, MatrixType.MAT3, m -> new Matrix2f((Matrix3f) m)));
			add("mat2", new MatrixConversionConstructor(MatrixType.MAT2, MatrixType.MAT4, m -> new Matrix2f(new Matrix3f((Matrix4f) m))));
			add("mat3", new MatrixConversionConstructor(MatrixType.MAT3, MatrixType.MAT2, m -> new Matrix3f((Matrix2f) m)));
			add("mat3", new MatrixConversionConstructor(MatrixType.MAT3, MatrixType.MAT3, m -> new Matrix3f((Matrix3f) m)));
			add("mat4", new MatrixConversionConstructor(MatrixType.MAT4, MatrixType.MAT2, m -> new Matrix4f(new Matrix3f((Matrix2f) m))));
			add("mat4", new MatrixConversionConstructor(MatrixType.MAT4, MatrixType.MAT3, m -> new Matrix4f((Matrix3f) m)));
			add("mat4", new MatrixConversionConstructor(MatrixType.MAT4, MatrixType.MAT4, m -> new Matrix4f((Matrix4f) m)));
		}

		// GLSL matrix constructors from scalars and from column
		// vectors: mat2(1.0, 2.0, 3.0, 4.0), mat3(col0, col1, col2),
		// mat4 with sixteen scalars, in column-major order. Only
		// the diagonal and matN(matM) forms above existed, so these
		// calls dropped the whole custom uniform. Mixed
		// scalar/vector shapes stay unregistered and fail closed.
		{
			MatrixType<?>[] matrixTypes = {null, null, MatrixType.MAT2, MatrixType.MAT3, MatrixType.MAT4};
			for (int size = 2; size <= 4; size++) {
				Type[] scalars = new Type[size * size];
				Arrays.fill(scalars, Type.Float);
				add("mat" + size, new MatrixColumnConstructor(matrixTypes[size], size, scalars));
				Type[] columns = new Type[size];
				Arrays.fill(columns, floatVecType(size));
				add("mat" + size, new MatrixColumnConstructor(matrixTypes[size], size, columns));
			}
		}

		// accessors
		{
			// is this the best way to do these?
			String[][] accessNames = new String[][]{
				new String[]{"0", "r", "x", "s"},
				new String[]{"1", "g", "y", "t"},
				new String[]{"2", "b", "z", "p"},
				new String[]{"3", "a", "w", "q"}
			};

			{
				// access$0
				for (String access : accessNames[0]) {
					IrisFunctions.add("<access$" + access + ">", new AbstractTypedFunction(
						Type.Float,
						new Type[]{VectorType.VEC2}
					) {
						@Override
						public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
							params[0].evaluateTo(context, functionReturn);
							functionReturn.floatReturn = ((Vector2f) functionReturn.objectReturn).x;
						}
					});

					IrisFunctions.add("<access$" + access + ">", new AbstractTypedFunction(
						Type.Int,
						new Type[]{VectorType.I_VEC2}
					) {
						@Override
						public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
							params[0].evaluateTo(context, functionReturn);
							functionReturn.intReturn = ((Vector2i) functionReturn.objectReturn).x;
						}
					});

					IrisFunctions.add("<access$" + access + ">", new AbstractTypedFunction(
						Type.Float,
						new Type[]{VectorType.VEC3}
					) {
						@Override
						public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
							params[0].evaluateTo(context, functionReturn);
							functionReturn.floatReturn = ((Vector3f) functionReturn.objectReturn).x;
						}
					});

					IrisFunctions.add("<access$" + access + ">", new AbstractTypedFunction(
						Type.Int,
						new Type[]{VectorType.I_VEC3}
					) {
						@Override
						public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
							params[0].evaluateTo(context, functionReturn);
							functionReturn.intReturn = ((Vector3i) functionReturn.objectReturn).x;
						}
					});

					IrisFunctions.add("<access$" + access + ">", new AbstractTypedFunction(
						Type.Float,
						new Type[]{VectorType.VEC4}
					) {
						@Override
						public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
							params[0].evaluateTo(context, functionReturn);
							functionReturn.floatReturn = ((Vector4f) functionReturn.objectReturn).x;
						}
					});

					IrisFunctions.add("<access$" + access + ">", new AbstractTypedFunction(
						Type.Int,
						new Type[]{VectorType.I_VEC4}
					) {
						@Override
						public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
							params[0].evaluateTo(context, functionReturn);
							functionReturn.intReturn = ((Vector4i) functionReturn.objectReturn).x;
						}
					});
				}
			}

			{
				// access$1
				for (String access : accessNames[1]) {
					IrisFunctions.add("<access$" + access + ">", new AbstractTypedFunction(
						Type.Float,
						new Type[]{VectorType.VEC2}
					) {
						@Override
						public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
							params[0].evaluateTo(context, functionReturn);
							functionReturn.floatReturn = ((Vector2f) functionReturn.objectReturn).y;
						}
					});

					IrisFunctions.add("<access$" + access + ">", new AbstractTypedFunction(
						Type.Int,
						new Type[]{VectorType.I_VEC2}
					) {
						@Override
						public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
							params[0].evaluateTo(context, functionReturn);
							functionReturn.intReturn = ((Vector2i) functionReturn.objectReturn).y;
						}
					});

					IrisFunctions.add("<access$" + access + ">", new AbstractTypedFunction(
						Type.Float,
						new Type[]{VectorType.VEC3}
					) {
						@Override
						public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
							params[0].evaluateTo(context, functionReturn);
							functionReturn.floatReturn = ((Vector3f) functionReturn.objectReturn).y;
						}
					});

					IrisFunctions.add("<access$" + access + ">", new AbstractTypedFunction(
						Type.Int,
						new Type[]{VectorType.I_VEC3}
					) {
						@Override
						public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
							params[0].evaluateTo(context, functionReturn);
							functionReturn.intReturn = ((Vector3i) functionReturn.objectReturn).y;
						}
					});

					IrisFunctions.add("<access$" + access + ">", new AbstractTypedFunction(
						Type.Float,
						new Type[]{VectorType.VEC4}
					) {
						@Override
						public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
							params[0].evaluateTo(context, functionReturn);
							functionReturn.floatReturn = ((Vector4f) functionReturn.objectReturn).y;
						}
					});

					IrisFunctions.add("<access$" + access + ">", new AbstractTypedFunction(
						Type.Int,
						new Type[]{VectorType.I_VEC4}
					) {
						@Override
						public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
							params[0].evaluateTo(context, functionReturn);
							functionReturn.intReturn = ((Vector4i) functionReturn.objectReturn).y;
						}
					});
				}
			}

			{
				// access$2
				for (String access : accessNames[2]) {
					IrisFunctions.add("<access$" + access + ">", new AbstractTypedFunction(
						Type.Float,
						new Type[]{VectorType.VEC3}
					) {
						@Override
						public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
							params[0].evaluateTo(context, functionReturn);
							functionReturn.floatReturn = ((Vector3f) functionReturn.objectReturn).z;
						}
					});

					IrisFunctions.add("<access$" + access + ">", new AbstractTypedFunction(
						Type.Int,
						new Type[]{VectorType.I_VEC3}
					) {
						@Override
						public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
							params[0].evaluateTo(context, functionReturn);
							functionReturn.intReturn = ((Vector3i) functionReturn.objectReturn).z;
						}
					});

					IrisFunctions.add("<access$" + access + ">", new AbstractTypedFunction(
						Type.Float,
						new Type[]{VectorType.VEC4}
					) {
						@Override
						public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
							params[0].evaluateTo(context, functionReturn);
							functionReturn.floatReturn = ((Vector4f) functionReturn.objectReturn).z;
						}
					});

					IrisFunctions.add("<access$" + access + ">", new AbstractTypedFunction(
						Type.Int,
						new Type[]{VectorType.I_VEC4}
					) {
						@Override
						public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
							params[0].evaluateTo(context, functionReturn);
							functionReturn.intReturn = ((Vector4i) functionReturn.objectReturn).z;
						}
					});
				}
			}

			{
				// access$3
				for (String access : accessNames[3]) {
					IrisFunctions.add("<access$" + access + ">", new AbstractTypedFunction(
						Type.Float,
						new Type[]{VectorType.VEC4}
					) {
						@Override
						public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
							params[0].evaluateTo(context, functionReturn);
							functionReturn.floatReturn = ((Vector4f) functionReturn.objectReturn).w;
						}
					});

					IrisFunctions.add("<access$" + access + ">", new AbstractTypedFunction(
						Type.Int,
						new Type[]{VectorType.I_VEC4}
					) {
						@Override
						public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
							params[0].evaluateTo(context, functionReturn);
							functionReturn.intReturn = ((Vector4i) functionReturn.objectReturn).w;
						}
					});
				}
			}

			{
				// matrix access
				for (int i = 0; i < 4; i++) {
					for (String access : accessNames[i]) {
						int finalI = i;
						IrisFunctions.add("<access$" + access + ">", new AbstractTypedFunction(
							VectorType.VEC4,
							new Type[]{MatrixType.MAT4}
						) {
							@Override
							public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
								params[0].evaluateTo(context, functionReturn);
								functionReturn.objectReturn = ((Matrix4f) functionReturn.objectReturn).getColumn(finalI, new Vector4f());
							}
						});
					}
				}
			}

			{
				// multi-component accessors (swizzles): <access$xy>, <access$zyx>, ...
				// Every component must come from the same set (a column of accessNames)
				// and be in bounds for the base vector; anything else stays
				// unregistered and keeps failing closed during resolution.
				for (int set = 0; set < 4; set++) {
					for (int dim = 2; dim <= 4; dim++) {
						for (int len = 2; len <= 4; len++) {
							int[] indices = new int[len];
							while (true) {
								StringBuilder access = new StringBuilder(len);
								for (int index : indices) {
									access.append(accessNames[index][set]);
								}
								addSwizzleAccessors(access.toString(), dim, indices.clone());

								int pos = len - 1;
								while (pos >= 0 && ++indices[pos] >= dim) {
									indices[pos--] = 0;
								}
								if (pos < 0) {
									break;
								}
							}
						}
					}
				}
			}

			// bvec single-component accessors: flags.x / flags.g over a
			// declared bvec2/3/4 (boolean[]). Only the vec/ivec forms
			// above were registered, so reading one component of a
			// bvec failed to resolve and dropped the custom uniform,
			// even though any/all/not/mix over the same bvec resolve.
			// Out-of-bounds components stay unregistered and keep
			// failing closed during resolution.
			for (int dim = 2; dim <= 4; dim++) {
				VectorType type = VectorType.of(Type.Boolean, dim);
				for (int index = 0; index < dim; index++) {
					int finalIndex = index;
					for (String access : accessNames[index]) {
						IrisFunctions.add("<access$" + access + ">", new AbstractTypedFunction(
							Type.Boolean,
							new Type[]{type}
						) {
							@Override
							public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
								params[0].evaluateTo(context, functionReturn);
								functionReturn.booleanReturn = ((boolean[]) functionReturn.objectReturn)[finalIndex];
							}
						});
					}
				}
			}
		}

		functions = builder.build();
	}

	static <T extends TypedFunction> void addVectorized(String name, T function) {
		if (function.getReturnType() instanceof Type.Primitive) {
			add(name, new VectorizedFunction(function, 2));
			add(name, new VectorizedFunction(function, 3));
			add(name, new VectorizedFunction(function, 4));
		} else {
			throw new IllegalArgumentException(name + " is not vectorizable");
		}
	}

	static <T extends TypedFunction> void addVectorizable(String name, T function) {
		add(name, function);
		addVectorized(name, function);
	}

	static <T extends TypedFunction> void addBooleanVectorizable(String name, T function) {
		addBooleanVectorizable(name, function, false);
	}

	static <T extends TypedFunction> void addBooleanVectorizable(String name, T function, boolean anyComponent) {
		assert function.getReturnType().equals(Type.Boolean);
		add(name, function);
		addBooleanVectorizedOnly(name, function, anyComponent);
	}

	// Vector forms only, no scalar registration: for names whose scalar
	// form is already registered by another helper.
	static <T extends TypedFunction> void addBooleanVectorizedOnly(String name, T function, boolean anyComponent) {
		assert function.getReturnType().equals(Type.Boolean);
		if (function.getReturnType() instanceof Type.Primitive) {
			add(name, new BooleanVectorizedFunction(function, 2, anyComponent));
			add(name, new BooleanVectorizedFunction(function, 3, anyComponent));
			add(name, new BooleanVectorizedFunction(function, 4, anyComponent));
		} else {
			throw new IllegalArgumentException(name + " is not vectorizable");
		}
	}

	// GLSL any(bvec) / all(bvec): reduce a bvec2/3/4 (boolean[])
	// to a single bool. anyComponent=true is any (true when some
	// component is true); false is all (true only when every
	// component is true).
	// if(bool, vecN, float) / if(bool, float, vecN) and the
	// ivec/int mirrors. Only the chosen branch evaluates, like
	// the same-shape if forms; a chosen scalar splats to every
	// component of a fresh vector.
	static void addIfMixedScalarVector() {
		VectorType[] floatTypes = {VectorType.VEC2, VectorType.VEC3, VectorType.VEC4};
		VectorType[] intTypes = {VectorType.I_VEC2, VectorType.I_VEC3, VectorType.I_VEC4};
		for (int i = 0; i < floatTypes.length; i++) {
			int size = i + 2;
			VectorType floatType = floatTypes[i];
			VectorType intType = intTypes[i];
			for (boolean vectorFirst : new boolean[]{true, false}) {
				Type[] floatParams = vectorFirst
					? new Type[]{Type.Boolean, floatType, Type.Float}
					: new Type[]{Type.Boolean, Type.Float, floatType};
				add("if", new AbstractTypedFunction(floatType, floatParams) {
					@Override
					public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
						params[0].evaluateTo(context, functionReturn);
						boolean condition = functionReturn.booleanReturn;
						params[condition ? 1 : 2].evaluateTo(context, functionReturn);
						if (condition != vectorFirst) {
							functionReturn.objectReturn = splatFloat(size, functionReturn.floatReturn);
						}
					}
				});
				Type[] intParams = vectorFirst
					? new Type[]{Type.Boolean, intType, Type.Int}
					: new Type[]{Type.Boolean, Type.Int, intType};
				add("if", new AbstractTypedFunction(intType, intParams) {
					@Override
					public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
						params[0].evaluateTo(context, functionReturn);
						boolean condition = functionReturn.booleanReturn;
						params[condition ? 1 : 2].evaluateTo(context, functionReturn);
						if (condition != vectorFirst) {
							functionReturn.objectReturn = splatInt(size, functionReturn.intReturn);
						}
					}
				});
			}
		}
	}

	private static Object splatFloat(int size, float value) {
		return switch (size) {
			case 2 -> new Vector2f(value, value);
			case 3 -> new Vector3f(value, value, value);
			default -> new Vector4f(value, value, value, value);
		};
	}

	private static Object splatInt(int size, int value) {
		return switch (size) {
			case 2 -> new Vector2i(value, value);
			case 3 -> new Vector3i(value, value, value);
			default -> new Vector4i(value, value, value, value);
		};
	}

	static void addBvecReduction(String name, boolean anyComponent) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = VectorType.of(Type.Boolean, size);
			add(name, new AbstractTypedFunction(Type.Boolean, new Type[]{type}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					boolean[] components = (boolean[]) functionReturn.objectReturn;
					boolean result = !anyComponent;
					for (boolean component : components) {
						if (component == anyComponent) {
							result = anyComponent;
							break;
						}
					}
					functionReturn.booleanReturn = result;
				}
			});
		}
	}

	static <T> void addUnaryOpJOML(String name, VectorType.JOMLVector<T> type, BiConsumer<T, T> function) {
		builder.add(name, new AbstractTypedFunction(
			type,
			new Type[]{type}
		) {
			@SuppressWarnings("unchecked")
			@Override
			public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
				params[0].evaluateTo(context, functionReturn);
				T a = (T) functionReturn.objectReturn;

				// Fresh result per evaluation (#2585): a shared result instance
				// is overwritten by a nested same-op sibling evaluation while
				// this result is still held as an operand.
				T result = type.create();
				function.accept(a, result);
				functionReturn.objectReturn = result;
			}
		});
	}

	static <T> void addBinaryOpJOML(String name, VectorType.JOMLVector<T> type, TriConsumer<T, T, T> function) {
		builder.add(name, new AbstractTypedFunction(
			type,
			new Type[]{type, type}
		) {
			@SuppressWarnings("unchecked")
			@Override
			public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
				params[0].evaluateTo(context, functionReturn);
				T a = (T) functionReturn.objectReturn;

				params[1].evaluateTo(context, functionReturn);
				T b = (T) functionReturn.objectReturn;

				// Fresh result per evaluation (#2585), as in addUnaryOpJOML.
				T result = type.create();
				function.accept(a, b, result);
				functionReturn.objectReturn = result;
			}
		});
	}

	static <T> void addTernaryOpJOML(String name, VectorType.JOMLVector<T> type, QuadConsumer<T, T, T, T> function) {
		builder.add(name, new AbstractTypedFunction(
			type,
			new Type[]{type, type, type}
		) {
			@SuppressWarnings("unchecked")
			@Override
			public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
				params[0].evaluateTo(context, functionReturn);
				T a = (T) functionReturn.objectReturn;

				params[1].evaluateTo(context, functionReturn);
				T b = (T) functionReturn.objectReturn;

				params[2].evaluateTo(context, functionReturn);
				T c = (T) functionReturn.objectReturn;

				// Fresh result per evaluation (#2585), as in addUnaryOpJOML.
				T result = type.create();
				function.accept(a, b, c, result);
				functionReturn.objectReturn = result;
			}
		});
	}


	// ---- #2599: JOML ivec forms of the int vectorizable ops -------------
	// Declared/input ivecs are JOML-typed (I_VEC2/3/4) while
	// addVectorizable registers only the array form, so ivec arithmetic
	// never resolved. These sit beside the array forms at priority 1
	// (as the ivec ==/!= forms in #2579) so constructor operands, which
	// resolve to both forms, do not go ambiguous; components are copied
	// out before the next parameter is evaluated and every evaluation
	// builds a fresh result vector.

	interface IntUnaryOp {
		int apply(int a);
	}

	interface IntBinaryOp {
		int apply(int a, int b);
	}

	interface IntTernaryOp {
		int apply(int a, int b, int c);
	}

	static int[] intVecComponents(Object vector) {
		if (vector instanceof Vector2i v) {
			return new int[]{v.x, v.y};
		}
		if (vector instanceof Vector3i v) {
			return new int[]{v.x, v.y, v.z};
		}
		if (vector instanceof Vector4i v) {
			return new int[]{v.x, v.y, v.z, v.w};
		}
		throw new IllegalArgumentException("not an int vector: " + vector);
	}

	static Object buildIntVec(int[] components) {
		return switch (components.length) {
			case 2 -> new Vector2i(components[0], components[1]);
			case 3 -> new Vector3i(components[0], components[1], components[2]);
			case 4 -> new Vector4i(components[0], components[1], components[2], components[3]);
			default -> throw new IllegalArgumentException("bad vector size " + components.length);
		};
	}

	private static VectorType intVecType(int size) {
		return switch (size) {
			case 2 -> VectorType.I_VEC2;
			case 3 -> VectorType.I_VEC3;
			case 4 -> VectorType.I_VEC4;
			default -> throw new IllegalArgumentException("bad vector size " + size);
		};
	}

	static void addIntVecUnary(String name, IntUnaryOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = intVecType(size);
			add(name, new AbstractTypedFunction(type, new Parameter[]{new Parameter(type)}, 1, true) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					int[] a = intVecComponents(functionReturn.objectReturn);
					int[] out = new int[a.length];
					for (int i = 0; i < a.length; i++) {
						out[i] = op.apply(a[i]);
					}
					functionReturn.objectReturn = buildIntVec(out);
				}
			});
		}
	}

	static void addIntVecBinary(String name, IntBinaryOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = intVecType(size);
			add(name, new AbstractTypedFunction(type, new Parameter[]{new Parameter(type), new Parameter(type)}, 1, true) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					int[] a = intVecComponents(functionReturn.objectReturn);
					params[1].evaluateTo(context, functionReturn);
					int[] b = intVecComponents(functionReturn.objectReturn);
					int[] out = new int[a.length];
					for (int i = 0; i < a.length; i++) {
						out[i] = op.apply(a[i], b[i]);
					}
					functionReturn.objectReturn = buildIntVec(out);
				}
			});
		}
	}

	static void addIntVecTernary(String name, IntTernaryOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = intVecType(size);
			add(name, new AbstractTypedFunction(type, new Parameter[]{new Parameter(type), new Parameter(type), new Parameter(type)}, 1, true) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					int[] a = intVecComponents(functionReturn.objectReturn);
					params[1].evaluateTo(context, functionReturn);
					int[] b = intVecComponents(functionReturn.objectReturn);
					params[2].evaluateTo(context, functionReturn);
					int[] c = intVecComponents(functionReturn.objectReturn);
					int[] out = new int[a.length];
					for (int i = 0; i < a.length; i++) {
						out[i] = op.apply(a[i], b[i], c[i]);
					}
					functionReturn.objectReturn = buildIntVec(out);
				}
			});
		}
	}

	// Scalar-bound int-vector forms (min/max(ivec, int),
	// clamp(ivec, int, int)) beside the same-type forms above, at
	// the same priority 1 so constructor operands do not go
	// ambiguous. Components are copied out before the next
	// parameter is evaluated; fresh result per evaluation.
	static void addIntVecScalarBinary(String name, IntBinaryOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = intVecType(size);
			add(name, new AbstractTypedFunction(type, new Parameter[]{new Parameter(type), new Parameter(Type.Int)}, 1, true) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					int[] a = intVecComponents(functionReturn.objectReturn);
					params[1].evaluateTo(context, functionReturn);
					int b = functionReturn.intReturn;
					int[] out = new int[a.length];
					for (int i = 0; i < a.length; i++) {
						out[i] = op.apply(a[i], b);
					}
					functionReturn.objectReturn = buildIntVec(out);
				}
			});
		}
	}

	// Scalar-first mirror of addIntVecScalarBinary (int op ivec),
	// at the same priority 1 for the same constructor-ambiguity
	// reason. Components are copied out before the next parameter
	// is evaluated; fresh result per evaluation.
	static void addScalarIntVecBinary(String name, IntBinaryOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = intVecType(size);
			add(name, new AbstractTypedFunction(type, new Parameter[]{new Parameter(Type.Int), new Parameter(type)}, 1, true) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					int a = functionReturn.intReturn;
					params[1].evaluateTo(context, functionReturn);
					int[] b = intVecComponents(functionReturn.objectReturn);
					int[] out = new int[b.length];
					for (int i = 0; i < b.length; i++) {
						out[i] = op.apply(a, b[i]);
					}
					functionReturn.objectReturn = buildIntVec(out);
				}
			});
		}
	}

	static void addIntVecScalarScalarTernary(String name, IntTernaryOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = intVecType(size);
			add(name, new AbstractTypedFunction(type, new Parameter[]{new Parameter(type), new Parameter(Type.Int), new Parameter(Type.Int)}, 1, true) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					int[] a = intVecComponents(functionReturn.objectReturn);
					params[1].evaluateTo(context, functionReturn);
					int b = functionReturn.intReturn;
					params[2].evaluateTo(context, functionReturn);
					int c = functionReturn.intReturn;
					int[] out = new int[a.length];
					for (int i = 0; i < a.length; i++) {
						out[i] = op.apply(a[i], b, c);
					}
					functionReturn.objectReturn = buildIntVec(out);
				}
			});
		}
	}

	interface IntQuaternaryOp {
		int apply(int a, int b, int c, int d);
	}

	// GLSL leaves a negative offset/bits or offset + bits > 32
	// undefined; Facet clamps offset into [0, 31] and bits into
	// [0, 32 - offset] so packs get a deterministic field.
	static int bitfieldExtractComponent(int value, int offset, int bits) {
		int clampedOffset = Math.max(0, Math.min(31, offset));
		int clampedBits = Math.max(0, Math.min(32 - clampedOffset, bits));
		if (clampedBits == 0) {
			return 0;
		}
		return (value << (32 - clampedOffset - clampedBits)) >> (32 - clampedBits);
	}

	static int bitfieldInsertComponent(int base, int insert, int offset, int bits) {
		int clampedOffset = Math.max(0, Math.min(31, offset));
		int clampedBits = Math.max(0, Math.min(32 - clampedOffset, bits));
		if (clampedBits == 0) {
			return base;
		}
		int mask = clampedBits == 32 ? -1 : ((1 << clampedBits) - 1) << clampedOffset;
		return (base & ~mask) | ((insert << clampedOffset) & mask);
	}

	static void addIntQuaternary(String name, IntQuaternaryOp op) {
		add(name, new AbstractTypedFunction(Type.Int,
				new Type[]{Type.Int, Type.Int, Type.Int, Type.Int}) {
			@Override
			public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
				params[0].evaluateTo(context, functionReturn);
				int a = functionReturn.intReturn;
				params[1].evaluateTo(context, functionReturn);
				int b = functionReturn.intReturn;
				params[2].evaluateTo(context, functionReturn);
				int c = functionReturn.intReturn;
				params[3].evaluateTo(context, functionReturn);
				functionReturn.intReturn = op.apply(a, b, c, functionReturn.intReturn);
			}
		});
	}

	static void addIntVecVecScalarScalar(String name, IntQuaternaryOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = intVecType(size);
			add(name, new AbstractTypedFunction(type, new Parameter[]{new Parameter(type), new Parameter(type), new Parameter(Type.Int), new Parameter(Type.Int)}, 1, true) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					int[] a = intVecComponents(functionReturn.objectReturn);
					params[1].evaluateTo(context, functionReturn);
					int[] b = intVecComponents(functionReturn.objectReturn);
					params[2].evaluateTo(context, functionReturn);
					int c = functionReturn.intReturn;
					params[3].evaluateTo(context, functionReturn);
					int d = functionReturn.intReturn;
					int[] out = new int[a.length];
					for (int i = 0; i < a.length; i++) {
						out[i] = op.apply(a[i], b[i], c, d);
					}
					functionReturn.objectReturn = buildIntVec(out);
				}
			});
		}
	}

	// Mixed-bound int-vector ternary forms
	// (clamp(ivecN, ivecN, int) / clamp(ivecN, int, ivecN))
	// beside addIntVecScalarScalarTernary, at the same
	// priority 1 so constructor operands do not go ambiguous.
	// Components are copied out before the next parameter is
	// evaluated; fresh result per evaluation.
	static void addIntVecVecScalarTernary(String name, IntTernaryOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = intVecType(size);
			add(name, new AbstractTypedFunction(type, new Parameter[]{new Parameter(type), new Parameter(type), new Parameter(Type.Int)}, 1, true) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					int[] a = intVecComponents(functionReturn.objectReturn);
					params[1].evaluateTo(context, functionReturn);
					int[] b = intVecComponents(functionReturn.objectReturn);
					params[2].evaluateTo(context, functionReturn);
					int c = functionReturn.intReturn;
					int[] out = new int[a.length];
					for (int i = 0; i < a.length; i++) {
						out[i] = op.apply(a[i], b[i], c);
					}
					functionReturn.objectReturn = buildIntVec(out);
				}
			});
		}
	}

	static void addIntVecScalarVecTernary(String name, IntTernaryOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = intVecType(size);
			add(name, new AbstractTypedFunction(type, new Parameter[]{new Parameter(type), new Parameter(Type.Int), new Parameter(type)}, 1, true) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					int[] a = intVecComponents(functionReturn.objectReturn);
					params[1].evaluateTo(context, functionReturn);
					int b = functionReturn.intReturn;
					params[2].evaluateTo(context, functionReturn);
					int[] c = intVecComponents(functionReturn.objectReturn);
					int[] out = new int[a.length];
					for (int i = 0; i < a.length; i++) {
						out[i] = op.apply(a[i], b, c[i]);
					}
					functionReturn.objectReturn = buildIntVec(out);
				}
			});
		}
	}

	static <T> void addBinaryToBooleanOpJOML(
		String name,
		VectorType.JOMLVector<T> type,
		boolean inverted,
		ObjectObject2BooleanFunction<T, T> function) {
		addBinaryToBooleanOpJOML(name, type, inverted, function, 0);
	}

	static <T> void addBinaryToBooleanOpJOML(
		String name,
		VectorType.JOMLVector<T> type,
		boolean inverted,
		ObjectObject2BooleanFunction<T, T> function,
		int priority) {
		builder.add(name, new AbstractTypedFunction(
			Type.Boolean,
			new Parameter[]{new Parameter(type), new Parameter(type)},
			priority,
			true
		) {
			@SuppressWarnings("unchecked")
			@Override
			public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
				params[0].evaluateTo(context, functionReturn);
				T a = (T) functionReturn.objectReturn;

				params[1].evaluateTo(context, functionReturn);
				T b = (T) functionReturn.objectReturn;

				functionReturn.booleanReturn = function.apply(a, b) != inverted;
			}
		});
	}

	interface MatrixUnaryOp {
		Object apply(Object matrix);
	}

	interface MatrixBinaryOp {
		Object apply(Object a, Object b);
	}

	interface MatrixDeterminantOp {
		float apply(Object matrix);
	}

	static void addMatrixUnary(String name, MatrixType<?> type, MatrixUnaryOp op) {
		add(name, new AbstractTypedFunction(type, new Type[]{type}) {
			@Override
			public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
				params[0].evaluateTo(context, functionReturn);
				functionReturn.objectReturn = op.apply(functionReturn.objectReturn);
			}
		});
	}

	static void addMatrixBinary(String name, MatrixType<?> type, MatrixBinaryOp op) {
		add(name, new AbstractTypedFunction(type, new Type[]{type, type}) {
			@Override
			public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
				params[0].evaluateTo(context, functionReturn);
				Object a = functionReturn.objectReturn;
				params[1].evaluateTo(context, functionReturn);
				functionReturn.objectReturn = op.apply(a, functionReturn.objectReturn);
			}
		});
	}

	static void addMatrixDeterminant(MatrixType<?> type, MatrixDeterminantOp op) {
		add("determinant", new AbstractTypedFunction(Type.Float, new Type[]{type}) {
			@Override
			public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
				params[0].evaluateTo(context, functionReturn);
				functionReturn.floatReturn = op.apply(functionReturn.objectReturn);
			}
		});
	}

	static void addOuterProduct(VectorType vectorType, MatrixType<?> matrixType, int size) {
		add("outerProduct", new AbstractTypedFunction(matrixType, new Type[]{vectorType, vectorType}) {
			@Override
			public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
				params[0].evaluateTo(context, functionReturn);
				float[] c = floatVecComponents(functionReturn.objectReturn);
				params[1].evaluateTo(context, functionReturn);
				float[] r = floatVecComponents(functionReturn.objectReturn);
				// JOML fields are m<column><row>; column j is c * r[j].
				functionReturn.objectReturn = switch (size) {
					case 2 -> {
						Matrix2f m = new Matrix2f();
						m.m00 = c[0] * r[0];
						m.m01 = c[1] * r[0];
						m.m10 = c[0] * r[1];
						m.m11 = c[1] * r[1];
						yield m;
					}
					case 3 -> {
						Matrix3f m = new Matrix3f();
						m.m00 = c[0] * r[0];
						m.m01 = c[1] * r[0];
						m.m02 = c[2] * r[0];
						m.m10 = c[0] * r[1];
						m.m11 = c[1] * r[1];
						m.m12 = c[2] * r[1];
						m.m20 = c[0] * r[2];
						m.m21 = c[1] * r[2];
						m.m22 = c[2] * r[2];
						yield m;
					}
					case 4 -> {
						Matrix4f m = new Matrix4f();
						for (int col = 0; col < 4; col++) {
							m.setColumn(col, new Vector4f(
									c[0] * r[col], c[1] * r[col], c[2] * r[col], c[3] * r[col]));
						}
						yield m;
					}
					default -> throw new IllegalArgumentException("bad matrix size " + size);
				};
			}
		});
	}

	static <T extends TypedFunction> void add(String name, T function) {
		builder.add(name, function);
	}

	// ---- #443: vector/scalar mixed forms ---------------------------------
	// The JOML helpers above only cover same-type operands. The GLSL forms
	// packs actually write - min(vec, float), clamp(vec, float, float),
	// mix(vec, vec, float), step(float, vec), smoothstep(float, float, vec) -
	// are registered here per component. Components are copied out of the
	// (possibly shared) JOML instance before the next parameter is evaluated,
	// and every evaluation builds a fresh result vector.

	interface FloatUnaryOp {
		float apply(float a);
	}

	interface FloatBinaryOp {
		float apply(float a, float b);
	}

	interface FloatTernaryOp {
		float apply(float a, float b, float c);
	}

	static float smoothstepComponent(float edge0, float edge1, float x) {
		float t = Math.max(0.0f, Math.min(1.0f, (x - edge0) / (edge1 - edge0)));
		return t * t * (3.0f - 2.0f * t);
	}

	static float[] floatVecComponents(Object vector) {
		if (vector instanceof Vector2f v) {
			return new float[]{v.x, v.y};
		}
		if (vector instanceof Vector3f v) {
			return new float[]{v.x, v.y, v.z};
		}
		if (vector instanceof Vector4f v) {
			return new float[]{v.x, v.y, v.z, v.w};
		}
		throw new IllegalArgumentException("not a float vector: " + vector);
	}

	static Object buildFloatVec(float[] components) {
		return switch (components.length) {
			case 2 -> new Vector2f(components[0], components[1]);
			case 3 -> new Vector3f(components[0], components[1], components[2]);
			case 4 -> new Vector4f(components[0], components[1], components[2], components[3]);
			default -> throw new IllegalArgumentException("bad vector size " + components.length);
		};
	}

	private static VectorType floatVecType(int size) {
		return VectorType.of(Type.Float, size);
	}

	static void addSwizzleAccessors(String access, int dim, int[] indices) {
		add("<access$" + access + ">", new SwizzleAccessFunction(
			floatVecType(indices.length), floatVecType(dim), indices, false));
		add("<access$" + access + ">", new SwizzleAccessFunction(
			SwizzleAccessFunction.intVecType(indices.length), SwizzleAccessFunction.intVecType(dim), indices, true));

		// bvec swizzle beside the vec/ivec forms: flags.yx over a
		// declared bvec (boolean[]) gathers into a fresh boolean[].
		add("<access$" + access + ">", new AbstractTypedFunction(
			VectorType.of(Type.Boolean, indices.length),
			new Type[]{VectorType.of(Type.Boolean, dim)}
		) {
			@Override
			public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
				params[0].evaluateTo(context, functionReturn);
				boolean[] components = (boolean[]) functionReturn.objectReturn;
				boolean[] out = new boolean[indices.length];
				for (int i = 0; i < out.length; i++) {
					out[i] = components[indices[i]];
				}
				functionReturn.objectReturn = out;
			}
		});
	}

	// Registers every legal mixed/truncating argument shape for one vecN name.
	// `shape` accumulates argument component counts (float=1, vec2=2, ...);
	// a leaf is a shape whose running total first reaches `size`, which is the
	// GLSL rule (excess in the last argument truncates, arguments past it are an
	// error). The all-scalar leaf is the exact-arity form registered in the
	// static block; a second same-signature overload would trip the resolver's
	// ambiguity check, so it is skipped.
	static void addFloatVectorConstructors(int size, int[] shape, int depth, int supplied) {
		for (int components = 1; components <= 4; components++) {
			shape[depth] = components;
			if (supplied + components < size) {
				addFloatVectorConstructors(size, shape, depth + 1, supplied + components);
				continue;
			}
			Type[] parameterTypes = new Type[depth + 1];
			boolean allScalars = true;
			for (int i = 0; i <= depth; i++) {
				parameterTypes[i] = shape[i] == 1 ? Type.Float : floatVecType(shape[i]);
				allScalars &= shape[i] == 1;
			}
			if (!allScalars) {
				add("vec" + size, new MixedVectorConstructor(size, parameterTypes));
			}
		}
	}

	// Cross-type vector conversion constructors, one ordered pair of
	// distinct component types at a time. Kinds: 0 = float (vec),
	// 1 = int (ivec), 2 = bool (bvec). A form is registered exactly
	// when the source has at least as many components as the result;
	// excess source components truncate, under-filled forms stay
	// unregistered. Conversion semantics match the scalar cast
	// constructors: float to int truncates toward zero, bool converts
	// to 1/0, numeric converts to bool when non-zero. Components are
	// copied out of the evaluated argument immediately and every
	// evaluation builds a fresh result.
	static void addVectorConversionConstructors() {
		String[] names = {"vec", "ivec", "bvec"};
		for (int target = 0; target < 3; target++) {
			for (int source = 0; source < 3; source++) {
				if (source == target) {
					continue;
				}
				for (int targetSize = 2; targetSize <= 4; targetSize++) {
					for (int sourceSize = targetSize; sourceSize <= 4; sourceSize++) {
						int targetKind = target;
						int sourceKind = source;
						int resultSize = targetSize;
						add(names[target] + targetSize, new AbstractTypedFunction(
								vectorTypeOfKind(target, targetSize),
								new Type[]{vectorTypeOfKind(source, sourceSize)}) {
							@Override
							public void evaluateTo(Expression[] params, FunctionContext context,
									FunctionReturn functionReturn) {
								params[0].evaluateTo(context, functionReturn);
								Object value = functionReturn.objectReturn;
								functionReturn.objectReturn = convertVector(
										value, sourceKind, targetKind, resultSize);
							}
						});
					}
				}
			}
		}
	}

	private static VectorType vectorTypeOfKind(int kind, int size) {
		return switch (kind) {
			case 0 -> floatVecType(size);
			case 1 -> intVecType(size);
			default -> switch (size) {
				case 2 -> VectorType.B_VEC2;
				case 3 -> VectorType.B_VEC3;
				case 4 -> VectorType.B_VEC4;
				default -> throw new IllegalArgumentException("bad vector size " + size);
			};
		};
	}

	private static Object convertVector(Object value, int sourceKind, int targetKind, int size) {
		float[] floats = null;
		int[] ints = null;
		boolean[] bools = null;
		if (sourceKind == 0) {
			floats = floatVecComponents(value);
		} else if (sourceKind == 1) {
			ints = intVecComponents(value);
		} else {
			bools = (boolean[]) value;
		}
		if (targetKind == 0) {
			float[] out = new float[size];
			for (int i = 0; i < size; i++) {
				out[i] = sourceKind == 1 ? ints[i] : (bools[i] ? 1.0f : 0.0f);
			}
			return buildFloatVec(out);
		}
		if (targetKind == 1) {
			int[] out = new int[size];
			for (int i = 0; i < size; i++) {
				out[i] = sourceKind == 0 ? (int) floats[i] : (bools[i] ? 1 : 0);
			}
			return buildIntVec(out);
		}
		boolean[] out = new boolean[size];
		for (int i = 0; i < size; i++) {
			out[i] = sourceKind == 0 ? floats[i] != 0.0f : ints[i] != 0;
		}
		return out;
	}

	// Registers every legal mixed/truncating argument shape for one
	// bvecN name, mirroring addFloatVectorConstructors. The
	// all-scalar leaf is the exact-arity form registered in the
	// static block; a second same-signature overload would trip the
	// resolver's ambiguity check, so it is skipped. The splat shape
	// is registered beside the call site.
	static void addBooleanVectorConstructors(int size, int[] shape, int depth, int supplied) {
		for (int components = 1; components <= 4; components++) {
			shape[depth] = components;
			if (supplied + components < size) {
				addBooleanVectorConstructors(size, shape, depth + 1, supplied + components);
				continue;
			}
			Type[] parameterTypes = new Type[depth + 1];
			boolean allScalars = true;
			for (int i = 0; i <= depth; i++) {
				parameterTypes[i] = shape[i] == 1 ? Type.Boolean : VectorType.of(Type.Boolean, shape[i]);
				allScalars &= shape[i] == 1;
			}
			if (!allScalars) {
				add("bvec" + size, new MixedBooleanVectorConstructor(size, parameterTypes));
			}
		}
	}

	// Registers every legal mixed/truncating argument shape for one ivecN
	// name, mirroring addFloatVectorConstructors. The all-scalar leaf is
	// the exact-arity form registered in the static block; a second
	// same-signature overload would trip the resolver's ambiguity check,
	// so it is skipped.
	static void addIntVectorConstructors(int size, int[] shape, int depth, int supplied) {
		for (int components = 1; components <= 4; components++) {
			shape[depth] = components;
			if (supplied + components < size) {
				addIntVectorConstructors(size, shape, depth + 1, supplied + components);
				continue;
			}
			Type[] parameterTypes = new Type[depth + 1];
			boolean allScalars = true;
			for (int i = 0; i <= depth; i++) {
				parameterTypes[i] = shape[i] == 1 ? Type.Int : intVecType(shape[i]);
				allScalars &= shape[i] == 1;
			}
			if (!allScalars) {
				add("ivec" + size, new MixedIntVectorConstructor(size, parameterTypes));
			}
		}
	}

	// Component-wise vec2/3/4 form of a scalar float unary common
	// function, beside the abs/floor/ceil JOML forms: sign, frac,
	// round and trunc were scalar-only, so sign(vec3(...)) failed
	// to resolve and dropped the whole custom uniform.
	static void addFloatVecUnary(String name, FloatUnaryOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = floatVecType(size);
			add(name, new AbstractTypedFunction(type, new Type[]{type}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float[] a = floatVecComponents(functionReturn.objectReturn);
					float[] out = new float[a.length];
					for (int i = 0; i < a.length; i++) {
						out[i] = op.apply(a[i]);
					}
					functionReturn.objectReturn = buildFloatVec(out);
				}
			});
		}
	}

	interface FloatToIntOp {
		int apply(float a);
	}

	interface IntToFloatOp {
		float apply(int a);
	}

	// Component-wise vec2/3/4 -> ivec2/3/4 form (floatBitsToInt).
	static void addFloatVecToIntVecUnary(String name, FloatToIntOp op) {
		for (int size = 2; size <= 4; size++) {
			add(name, new AbstractTypedFunction(intVecType(size), new Type[]{floatVecType(size)}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float[] a = floatVecComponents(functionReturn.objectReturn);
					int[] out = new int[a.length];
					for (int i = 0; i < a.length; i++) {
						out[i] = op.apply(a[i]);
					}
					functionReturn.objectReturn = buildIntVec(out);
				}
			});
		}
	}

	// Component-wise ivec2/3/4 -> vec2/3/4 form (intBitsToFloat).
	static void addIntVecToFloatVecUnary(String name, IntToFloatOp op) {
		for (int size = 2; size <= 4; size++) {
			add(name, new AbstractTypedFunction(floatVecType(size), new Type[]{intVecType(size)}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					int[] a = intVecComponents(functionReturn.objectReturn);
					float[] out = new float[a.length];
					for (int i = 0; i < a.length; i++) {
						out[i] = op.apply(a[i]);
					}
					functionReturn.objectReturn = buildFloatVec(out);
				}
			});
		}
	}

	interface FloatToBoolOp {
		boolean apply(float a);
	}

	// Component-wise vec2/3/4 -> bvec2/3/4 form of a scalar
	// float-to-bool predicate (isnan/isinf). Every evaluation
	// builds a fresh boolean array, as the float helpers build a
	// fresh result vector.
	static void addFloatVecToBoolVecUnary(String name, FloatToBoolOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = floatVecType(size);
			VectorType boolType = switch (size) {
				case 2 -> VectorType.B_VEC2;
				case 3 -> VectorType.B_VEC3;
				default -> VectorType.B_VEC4;
			};
			add(name, new AbstractTypedFunction(boolType, new Type[]{type}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float[] a = floatVecComponents(functionReturn.objectReturn);
					boolean[] out = new boolean[a.length];
					for (int i = 0; i < a.length; i++) {
						out[i] = op.apply(a[i]);
					}
					functionReturn.objectReturn = out;
				}
			});
		}
	}

	static void addVecScalarBinary(String name, FloatBinaryOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = floatVecType(size);
			add(name, new AbstractTypedFunction(type, new Type[]{type, Type.Float}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float[] a = floatVecComponents(functionReturn.objectReturn);
					params[1].evaluateTo(context, functionReturn);
					float b = functionReturn.floatReturn;
					float[] out = new float[a.length];
					for (int i = 0; i < a.length; i++) {
						out[i] = op.apply(a[i], b);
					}
					functionReturn.objectReturn = buildFloatVec(out);
				}
			});
		}
	}

	static void addScalarVecBinary(String name, FloatBinaryOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = floatVecType(size);
			add(name, new AbstractTypedFunction(type, new Type[]{Type.Float, type}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float a = functionReturn.floatReturn;
					params[1].evaluateTo(context, functionReturn);
					float[] b = floatVecComponents(functionReturn.objectReturn);
					float[] out = new float[b.length];
					for (int i = 0; i < b.length; i++) {
						out[i] = op.apply(a, b[i]);
					}
					functionReturn.objectReturn = buildFloatVec(out);
				}
			});
		}
	}

	static void addVecVecBinary(String name, FloatBinaryOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = floatVecType(size);
			add(name, new AbstractTypedFunction(type, new Type[]{type, type}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float[] a = floatVecComponents(functionReturn.objectReturn);
					params[1].evaluateTo(context, functionReturn);
					float[] b = floatVecComponents(functionReturn.objectReturn);
					float[] out = new float[a.length];
					for (int i = 0; i < a.length; i++) {
						out[i] = op.apply(a[i], b[i]);
					}
					functionReturn.objectReturn = buildFloatVec(out);
				}
			});
		}
	}

	interface FloatIntBinaryOp {
		float apply(float a, int b);
	}

	// Component-wise vec2/3/4 x ivec2/3/4 -> vec2/3/4 form (ldexp).
	static void addVecIVecBinary(String name, FloatIntBinaryOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = floatVecType(size);
			add(name, new AbstractTypedFunction(type, new Type[]{type, intVecType(size)}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float[] a = floatVecComponents(functionReturn.objectReturn);
					params[1].evaluateTo(context, functionReturn);
					int[] b = intVecComponents(functionReturn.objectReturn);
					float[] out = new float[a.length];
					for (int i = 0; i < a.length; i++) {
						out[i] = op.apply(a[i], b[i]);
					}
					functionReturn.objectReturn = buildFloatVec(out);
				}
			});
		}
	}

	// Component-wise vec2/3/4 x int -> vec2/3/4 form (ldexp
	// with a scalar exponent broadcast to every component).
	static void addVecIntScalarBinary(String name, FloatIntBinaryOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = floatVecType(size);
			add(name, new AbstractTypedFunction(type, new Type[]{type, Type.Int}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float[] a = floatVecComponents(functionReturn.objectReturn);
					params[1].evaluateTo(context, functionReturn);
					int b = functionReturn.intReturn;
					float[] out = new float[a.length];
					for (int i = 0; i < a.length; i++) {
						out[i] = op.apply(a[i], b);
					}
					functionReturn.objectReturn = buildFloatVec(out);
				}
			});
		}
	}

	static void addVecScalarScalarTernary(String name, FloatTernaryOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = floatVecType(size);
			add(name, new AbstractTypedFunction(type, new Type[]{type, Type.Float, Type.Float}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float[] a = floatVecComponents(functionReturn.objectReturn);
					params[1].evaluateTo(context, functionReturn);
					float b = functionReturn.floatReturn;
					params[2].evaluateTo(context, functionReturn);
					float c = functionReturn.floatReturn;
					float[] out = new float[a.length];
					for (int i = 0; i < a.length; i++) {
						out[i] = op.apply(a[i], b, c);
					}
					functionReturn.objectReturn = buildFloatVec(out);
				}
			});
		}
	}

	static void addVecVecScalarTernary(String name, FloatTernaryOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = floatVecType(size);
			add(name, new AbstractTypedFunction(type, new Type[]{type, type, Type.Float}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float[] a = floatVecComponents(functionReturn.objectReturn);
					params[1].evaluateTo(context, functionReturn);
					float[] b = floatVecComponents(functionReturn.objectReturn);
					params[2].evaluateTo(context, functionReturn);
					float c = functionReturn.floatReturn;
					float[] out = new float[a.length];
					for (int i = 0; i < a.length; i++) {
						out[i] = op.apply(a[i], b[i], c);
					}
					functionReturn.objectReturn = buildFloatVec(out);
				}
			});
		}
	}

	static void addVecScalarVecTernary(String name, FloatTernaryOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = floatVecType(size);
			add(name, new AbstractTypedFunction(type, new Type[]{type, Type.Float, type}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float[] a = floatVecComponents(functionReturn.objectReturn);
					params[1].evaluateTo(context, functionReturn);
					float b = functionReturn.floatReturn;
					params[2].evaluateTo(context, functionReturn);
					float[] c = floatVecComponents(functionReturn.objectReturn);
					float[] out = new float[a.length];
					for (int i = 0; i < a.length; i++) {
						out[i] = op.apply(a[i], b, c[i]);
					}
					functionReturn.objectReturn = buildFloatVec(out);
				}
			});
		}
	}

	static void addVecVecVecTernary(String name, FloatTernaryOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = floatVecType(size);
			add(name, new AbstractTypedFunction(type, new Type[]{type, type, type}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float[] a = floatVecComponents(functionReturn.objectReturn);
					params[1].evaluateTo(context, functionReturn);
					float[] b = floatVecComponents(functionReturn.objectReturn);
					params[2].evaluateTo(context, functionReturn);
					float[] c = floatVecComponents(functionReturn.objectReturn);
					float[] out = new float[a.length];
					for (int i = 0; i < a.length; i++) {
						out[i] = op.apply(a[i], b[i], c[i]);
					}
					functionReturn.objectReturn = buildFloatVec(out);
				}
			});
		}
	}

	// Mixed-endpoint mix(float, genType, float), beside the
	// vec-vec-scalar form above; the vec-first mirror reuses
	// addVecScalarScalarTernary. Components are copied out
	// before the next parameter is evaluated; fresh result
	// per evaluation.
	static void addMixScalarVecScalar() {
		for (int size = 2; size <= 4; size++) {
			VectorType type = floatVecType(size);
			add("mix", new AbstractTypedFunction(type,
					new Type[]{Type.Float, type, Type.Float}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float x = functionReturn.floatReturn;
					params[1].evaluateTo(context, functionReturn);
					float[] y = floatVecComponents(functionReturn.objectReturn);
					params[2].evaluateTo(context, functionReturn);
					float a = functionReturn.floatReturn;
					float[] out = new float[y.length];
					for (int i = 0; i < y.length; i++) {
						out[i] = x + (y[i] - x) * a;
					}
					functionReturn.objectReturn = buildFloatVec(out);
				}
			});
		}
	}

	// Bool-selector mix beside the float-selector forms above:
	// mix(float, float, bool), mix(vecN, vecN, bvecN),
	// mix(int, int, bool), mix(ivecN, ivecN, bvecN) and the
	// scalar-bool vector forms mix(vecN, vecN, bool) /
	// mix(ivecN, ivecN, bool), selecting y where the selector
	// component is true and x where it is false. The int/ivec and
	// scalar-bool forms were missing, so those uniforms dropped.
	// Components are copied out before the next parameter is
	// evaluated; fresh result per evaluation. Ivec forms carry
	// priority 1 like the other ivec helpers so constructor
	// operands do not go ambiguous.
	static void addMixBoolSelector() {
		add("mix", new AbstractTypedFunction(Type.Float,
				new Type[]{Type.Float, Type.Float, Type.Boolean}) {
			@Override
			public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
				params[0].evaluateTo(context, functionReturn);
				float x = functionReturn.floatReturn;
				params[1].evaluateTo(context, functionReturn);
				float y = functionReturn.floatReturn;
				params[2].evaluateTo(context, functionReturn);
				functionReturn.floatReturn = functionReturn.booleanReturn ? y : x;
			}
		});
		add("mix", new AbstractTypedFunction(Type.Int,
				new Type[]{Type.Int, Type.Int, Type.Boolean}) {
			@Override
			public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
				params[0].evaluateTo(context, functionReturn);
				int x = functionReturn.intReturn;
				params[1].evaluateTo(context, functionReturn);
				int y = functionReturn.intReturn;
				params[2].evaluateTo(context, functionReturn);
				functionReturn.intReturn = functionReturn.booleanReturn ? y : x;
			}
		});
		for (int size = 2; size <= 4; size++) {
			VectorType type = floatVecType(size);
			VectorType selectorType = VectorType.of(Type.Boolean, size);
			add("mix", new AbstractTypedFunction(type,
					new Type[]{type, type, selectorType}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float[] x = floatVecComponents(functionReturn.objectReturn);
					params[1].evaluateTo(context, functionReturn);
					float[] y = floatVecComponents(functionReturn.objectReturn);
					params[2].evaluateTo(context, functionReturn);
					boolean[] selector = (boolean[]) functionReturn.objectReturn;
					float[] out = new float[x.length];
					for (int i = 0; i < x.length; i++) {
						out[i] = selector[i] ? y[i] : x[i];
					}
					functionReturn.objectReturn = buildFloatVec(out);
				}
			});
			add("mix", new AbstractTypedFunction(type,
					new Type[]{type, type, Type.Boolean}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float[] x = floatVecComponents(functionReturn.objectReturn);
					params[1].evaluateTo(context, functionReturn);
					float[] y = floatVecComponents(functionReturn.objectReturn);
					params[2].evaluateTo(context, functionReturn);
					functionReturn.objectReturn = buildFloatVec(
							functionReturn.booleanReturn ? y : x);
				}
			});
			VectorType intType = intVecType(size);
			add("mix", new AbstractTypedFunction(intType,
					new Parameter[]{new Parameter(intType), new Parameter(intType),
							new Parameter(selectorType)}, 1, true) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					int[] x = intVecComponents(functionReturn.objectReturn);
					params[1].evaluateTo(context, functionReturn);
					int[] y = intVecComponents(functionReturn.objectReturn);
					params[2].evaluateTo(context, functionReturn);
					boolean[] selector = (boolean[]) functionReturn.objectReturn;
					int[] out = new int[x.length];
					for (int i = 0; i < x.length; i++) {
						out[i] = selector[i] ? y[i] : x[i];
					}
					functionReturn.objectReturn = buildIntVec(out);
				}
			});
			add("mix", new AbstractTypedFunction(intType,
					new Parameter[]{new Parameter(intType), new Parameter(intType),
							new Parameter(Type.Boolean)}, 1, true) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					int[] x = intVecComponents(functionReturn.objectReturn);
					params[1].evaluateTo(context, functionReturn);
					int[] y = intVecComponents(functionReturn.objectReturn);
					params[2].evaluateTo(context, functionReturn);
					functionReturn.objectReturn = buildIntVec(
							functionReturn.booleanReturn ? y : x);
				}
			});
		}
	}

	interface PackComponentOp {
		int apply(float value);
	}

	interface UnpackComponentOp {
		float apply(int bits);
	}

	// GLSL pack/unpack: the first component goes in the least
	// significant bits. Snorm clamps to [-1, 1] and scales by
	// 32767 (2x16) or 127 (4x8); unorm clamps to [0, 1] and
	// scales by 65535 or 255; both round to nearest. Unpack
	// divides back, snorm clamping the -32768/-128 endpoint to
	// -1. Components are copied out before the next parameter
	// is evaluated; fresh result per evaluation.
	static void addPackUnpack() {
		addPack("packSnorm2x16", 2, 16,
				v -> Math.round(Math.max(-1.0f, Math.min(1.0f, v)) * 32767.0f));
		addPack("packUnorm2x16", 2, 16,
				v -> Math.round(Math.max(0.0f, Math.min(1.0f, v)) * 65535.0f));
		addPack("packHalf2x16", 2, 16, Float::floatToFloat16);
		addPack("packSnorm4x8", 4, 8,
				v -> Math.round(Math.max(-1.0f, Math.min(1.0f, v)) * 127.0f));
		addPack("packUnorm4x8", 4, 8,
				v -> Math.round(Math.max(0.0f, Math.min(1.0f, v)) * 255.0f));
		addUnpack("unpackSnorm2x16", 2, 16,
				bits -> Math.max(-1.0f, Math.min(1.0f, (short) bits / 32767.0f)));
		addUnpack("unpackUnorm2x16", 2, 16, bits -> (bits & 0xFFFF) / 65535.0f);
		addUnpack("unpackHalf2x16", 2, 16, bits -> Float.float16ToFloat((short) bits));
		addUnpack("unpackSnorm4x8", 4, 8,
				bits -> Math.max(-1.0f, Math.min(1.0f, (byte) bits / 127.0f)));
		addUnpack("unpackUnorm4x8", 4, 8, bits -> (bits & 0xFF) / 255.0f);
	}

	static void addPack(String name, int size, int bits, PackComponentOp op) {
		VectorType type = floatVecType(size);
		int mask = (1 << bits) - 1;
		add(name, new AbstractTypedFunction(Type.Int, new Type[]{type}) {
			@Override
			public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
				params[0].evaluateTo(context, functionReturn);
				float[] components = floatVecComponents(functionReturn.objectReturn);
				int packed = 0;
				for (int i = 0; i < components.length; i++) {
					packed |= (op.apply(components[i]) & mask) << (i * bits);
				}
				functionReturn.intReturn = packed;
			}
		});
	}

	static void addUnpack(String name, int size, int bits, UnpackComponentOp op) {
		VectorType type = floatVecType(size);
		int mask = (1 << bits) - 1;
		add(name, new AbstractTypedFunction(type, new Type[]{Type.Int}) {
			@Override
			public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
				params[0].evaluateTo(context, functionReturn);
				int packed = functionReturn.intReturn;
				float[] out = new float[size];
				for (int i = 0; i < size; i++) {
					out[i] = op.apply((packed >>> (i * bits)) & mask);
				}
				functionReturn.objectReturn = buildFloatVec(out);
			}
		});
	}

	// Component-wise if(bvecN, xvecN, xvecN) for vec/ivec/bvec
	// values, beside the scalar-bool if() forms: the mask picks
	// the first value's component where true and the second's
	// where false, as mix(vecN, vecN, bvecN) does. Components
	// are copied out before the next parameter is evaluated;
	// fresh result per evaluation. Mismatched mask/value sizes
	// have no registration and stay refused.
	static void addIfBoolVecSelector() {
		for (int size = 2; size <= 4; size++) {
			VectorType maskType = VectorType.of(Type.Boolean, size);
			VectorType floatType = floatVecType(size);
			add("if", new AbstractTypedFunction(floatType,
					new Type[]{maskType, floatType, floatType}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					boolean[] mask = (boolean[]) functionReturn.objectReturn;
					params[1].evaluateTo(context, functionReturn);
					float[] a = floatVecComponents(functionReturn.objectReturn);
					params[2].evaluateTo(context, functionReturn);
					float[] b = floatVecComponents(functionReturn.objectReturn);
					float[] out = new float[a.length];
					for (int i = 0; i < a.length; i++) {
						out[i] = mask[i] ? a[i] : b[i];
					}
					functionReturn.objectReturn = buildFloatVec(out);
				}
			});
			VectorType intType = intVecType(size);
			add("if", new AbstractTypedFunction(intType,
					new Type[]{maskType, intType, intType}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					boolean[] mask = (boolean[]) functionReturn.objectReturn;
					params[1].evaluateTo(context, functionReturn);
					int[] a = intVecComponents(functionReturn.objectReturn);
					params[2].evaluateTo(context, functionReturn);
					int[] b = intVecComponents(functionReturn.objectReturn);
					int[] out = new int[a.length];
					for (int i = 0; i < a.length; i++) {
						out[i] = mask[i] ? a[i] : b[i];
					}
					functionReturn.objectReturn = buildIntVec(out);
				}
			});
			add("if", new AbstractTypedFunction(maskType,
					new Type[]{maskType, maskType, maskType}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					boolean[] mask = (boolean[]) functionReturn.objectReturn;
					params[1].evaluateTo(context, functionReturn);
					boolean[] a = (boolean[]) functionReturn.objectReturn;
					params[2].evaluateTo(context, functionReturn);
					boolean[] b = (boolean[]) functionReturn.objectReturn;
					boolean[] out = new boolean[a.length];
					for (int i = 0; i < a.length; i++) {
						out[i] = mask[i] ? a[i] : b[i];
					}
					functionReturn.objectReturn = out;
				}
			});
		}
	}

	static void addScalarScalarVecTernary(String name, FloatTernaryOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = floatVecType(size);
			add(name, new AbstractTypedFunction(type, new Type[]{Type.Float, Type.Float, type}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float a = functionReturn.floatReturn;
					params[1].evaluateTo(context, functionReturn);
					float b = functionReturn.floatReturn;
					params[2].evaluateTo(context, functionReturn);
					float[] c = floatVecComponents(functionReturn.objectReturn);
					float[] out = new float[c.length];
					for (int i = 0; i < c.length; i++) {
						out[i] = op.apply(a, b, c[i]);
					}
					functionReturn.objectReturn = buildFloatVec(out);
				}
			});
		}
	}

	// Remaining fma broadcast forms: (float, vecN, vecN),
	// (vecN, float, vecN), (float, float, vecN) and
	// (float, vecN, float), the scalar applying to every
	// component in operand order. Dedicated name so it does
	// not collide with helpers in open pull requests.
	static void addFmaBroadcastTernary(FloatTernaryOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = floatVecType(size);
			add("fma", new AbstractTypedFunction(type, new Type[]{Type.Float, type, type}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float a = functionReturn.floatReturn;
					params[1].evaluateTo(context, functionReturn);
					float[] b = floatVecComponents(functionReturn.objectReturn);
					params[2].evaluateTo(context, functionReturn);
					float[] c = floatVecComponents(functionReturn.objectReturn);
					float[] out = new float[b.length];
					for (int i = 0; i < b.length; i++) {
						out[i] = op.apply(a, b[i], c[i]);
					}
					functionReturn.objectReturn = buildFloatVec(out);
				}
			});
			add("fma", new AbstractTypedFunction(type, new Type[]{type, Type.Float, type}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float[] a = floatVecComponents(functionReturn.objectReturn);
					params[1].evaluateTo(context, functionReturn);
					float b = functionReturn.floatReturn;
					params[2].evaluateTo(context, functionReturn);
					float[] c = floatVecComponents(functionReturn.objectReturn);
					float[] out = new float[a.length];
					for (int i = 0; i < a.length; i++) {
						out[i] = op.apply(a[i], b, c[i]);
					}
					functionReturn.objectReturn = buildFloatVec(out);
				}
			});
			add("fma", new AbstractTypedFunction(type, new Type[]{Type.Float, Type.Float, type}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float a = functionReturn.floatReturn;
					params[1].evaluateTo(context, functionReturn);
					float b = functionReturn.floatReturn;
					params[2].evaluateTo(context, functionReturn);
					float[] c = floatVecComponents(functionReturn.objectReturn);
					float[] out = new float[c.length];
					for (int i = 0; i < c.length; i++) {
						out[i] = op.apply(a, b, c[i]);
					}
					functionReturn.objectReturn = buildFloatVec(out);
				}
			});
			add("fma", new AbstractTypedFunction(type, new Type[]{Type.Float, type, Type.Float}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float a = functionReturn.floatReturn;
					params[1].evaluateTo(context, functionReturn);
					float[] b = floatVecComponents(functionReturn.objectReturn);
					params[2].evaluateTo(context, functionReturn);
					float c = functionReturn.floatReturn;
					float[] out = new float[b.length];
					for (int i = 0; i < b.length; i++) {
						out[i] = op.apply(a, b[i], c);
					}
					functionReturn.objectReturn = buildFloatVec(out);
				}
			});
		}
	}

	static void addScalarVecScalarTernary(String name, FloatTernaryOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = floatVecType(size);
			add(name, new AbstractTypedFunction(type, new Type[]{Type.Float, type, Type.Float}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float a = functionReturn.floatReturn;
					params[1].evaluateTo(context, functionReturn);
					float[] b = floatVecComponents(functionReturn.objectReturn);
					params[2].evaluateTo(context, functionReturn);
					float c = functionReturn.floatReturn;
					float[] out = new float[b.length];
					for (int i = 0; i < b.length; i++) {
						out[i] = op.apply(a, b[i], c);
					}
					functionReturn.objectReturn = buildFloatVec(out);
				}
			});
		}
	}

	// Mixed-edge smoothstep: (vecN, float, vecN) and
	// (float, vecN, vecN), broadcasting the scalar edge
	// across components. Components are copied out before
	// the next parameter is evaluated; fresh result per
	// evaluation.
	static void addSmoothstepMixedEdges(FloatTernaryOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = floatVecType(size);
			add("smoothstep", new AbstractTypedFunction(type, new Type[]{type, Type.Float, type}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float[] a = floatVecComponents(functionReturn.objectReturn);
					params[1].evaluateTo(context, functionReturn);
					float b = functionReturn.floatReturn;
					params[2].evaluateTo(context, functionReturn);
					float[] c = floatVecComponents(functionReturn.objectReturn);
					float[] out = new float[c.length];
					for (int i = 0; i < c.length; i++) {
						out[i] = op.apply(a[i], b, c[i]);
					}
					functionReturn.objectReturn = buildFloatVec(out);
				}
			});
			add("smoothstep", new AbstractTypedFunction(type, new Type[]{Type.Float, type, type}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float a = functionReturn.floatReturn;
					params[1].evaluateTo(context, functionReturn);
					float[] b = floatVecComponents(functionReturn.objectReturn);
					params[2].evaluateTo(context, functionReturn);
					float[] c = floatVecComponents(functionReturn.objectReturn);
					float[] out = new float[c.length];
					for (int i = 0; i < c.length; i++) {
						out[i] = op.apply(a, b[i], c[i]);
					}
					functionReturn.objectReturn = buildFloatVec(out);
				}
			});
		}
	}

	interface FloatRelationalOp {
		boolean apply(float a, float b);
	}

	interface IntRelationalOp {
		boolean apply(int a, int b);
	}

	// Componentwise GLSL relational forms: vec2/3/4 and ivec2/3/4
	// operands returning a fresh bvec (boolean[]) per evaluation.
	// The ivec forms carry priority 1 like the other JOML ivec
	// forms, so constructor operands do not go ambiguous against
	// the array form.
	static void addRelationalVecBinary(String name, FloatRelationalOp floatOp, IntRelationalOp intOp) {
		for (int size = 2; size <= 4; size++) {
			VectorType floatType = floatVecType(size);
			VectorType boolType = VectorType.of(Type.Boolean, size);
			add(name, new AbstractTypedFunction(boolType, new Type[]{floatType, floatType}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float[] a = floatVecComponents(functionReturn.objectReturn);
					params[1].evaluateTo(context, functionReturn);
					float[] b = floatVecComponents(functionReturn.objectReturn);
					boolean[] out = new boolean[a.length];
					for (int i = 0; i < a.length; i++) {
						out[i] = floatOp.apply(a[i], b[i]);
					}
					functionReturn.objectReturn = out;
				}
			});
			VectorType intType = intVecType(size);
			add(name, new AbstractTypedFunction(boolType,
					new Parameter[]{new Parameter(intType), new Parameter(intType)}, 1, true) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					int[] a = intVecComponents(functionReturn.objectReturn);
					params[1].evaluateTo(context, functionReturn);
					int[] b = intVecComponents(functionReturn.objectReturn);
					boolean[] out = new boolean[a.length];
					for (int i = 0; i < a.length; i++) {
						out[i] = intOp.apply(a[i], b[i]);
					}
					functionReturn.objectReturn = out;
				}
			});
		}
	}

	// Scalar-broadcast relational forms beside the vec-vec forms
	// above: (vecN, float), (float, vecN), (ivecN, int) and
	// (int, ivecN) returning a fresh bvec, the scalar compared
	// against every component. Components are copied out before
	// the next parameter is evaluated; ivec forms carry
	// priority 1 like the vec-vec ivec forms.
	static void addRelationalScalarBroadcast(String name, FloatRelationalOp floatOp, IntRelationalOp intOp) {
		for (int size = 2; size <= 4; size++) {
			VectorType floatType = floatVecType(size);
			VectorType boolType = VectorType.of(Type.Boolean, size);
			add(name, new AbstractTypedFunction(boolType, new Type[]{floatType, Type.Float}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float[] a = floatVecComponents(functionReturn.objectReturn);
					params[1].evaluateTo(context, functionReturn);
					float b = functionReturn.floatReturn;
					boolean[] out = new boolean[a.length];
					for (int i = 0; i < a.length; i++) {
						out[i] = floatOp.apply(a[i], b);
					}
					functionReturn.objectReturn = out;
				}
			});
			add(name, new AbstractTypedFunction(boolType, new Type[]{Type.Float, floatType}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float a = functionReturn.floatReturn;
					params[1].evaluateTo(context, functionReturn);
					float[] b = floatVecComponents(functionReturn.objectReturn);
					boolean[] out = new boolean[b.length];
					for (int i = 0; i < b.length; i++) {
						out[i] = floatOp.apply(a, b[i]);
					}
					functionReturn.objectReturn = out;
				}
			});
			VectorType intType = intVecType(size);
			add(name, new AbstractTypedFunction(boolType,
					new Parameter[]{new Parameter(intType), new Parameter(Type.Int)}, 1, true) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					int[] a = intVecComponents(functionReturn.objectReturn);
					params[1].evaluateTo(context, functionReturn);
					int b = functionReturn.intReturn;
					boolean[] out = new boolean[a.length];
					for (int i = 0; i < a.length; i++) {
						out[i] = intOp.apply(a[i], b);
					}
					functionReturn.objectReturn = out;
				}
			});
			add(name, new AbstractTypedFunction(boolType,
					new Parameter[]{new Parameter(Type.Int), new Parameter(intType)}, 1, true) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					int a = functionReturn.intReturn;
					params[1].evaluateTo(context, functionReturn);
					int[] b = intVecComponents(functionReturn.objectReturn);
					boolean[] out = new boolean[b.length];
					for (int i = 0; i < b.length; i++) {
						out[i] = intOp.apply(a, b[i]);
					}
					functionReturn.objectReturn = out;
				}
			});
		}
	}

	// ---- GLSL geometric functions ---------------------------------------
	// Unlike the component-wise helpers above, these combine components
	// (dot/length) or return a differently-typed result. Components are
	// copied out before the next parameter is evaluated and every
	// evaluation builds a fresh result vector, as above.

	interface FloatVecUnaryOp {
		float[] apply(float[] a);
	}

	interface FloatVecBinaryOp {
		float[] apply(float[] a, float[] b);
	}

	interface FloatVecTernaryOp {
		float[] apply(float[] a, float[] b, float[] c);
	}

	interface FloatVecScalarOp {
		float[] apply(float[] a, float[] b, float c);
	}

	interface VecToFloatUnaryOp {
		float apply(float[] a);
	}

	interface VecVecToFloatBinaryOp {
		float apply(float[] a, float[] b);
	}

	static float geometricDot(float[] a, float[] b) {
		float sum = 0.0f;
		for (int i = 0; i < a.length; i++) {
			sum += a[i] * b[i];
		}
		return sum;
	}

	static float geometricLength(float[] a) {
		return (float) Math.sqrt(geometricDot(a, a));
	}

	static void addVecToFloatUnary(String name, VecToFloatUnaryOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = floatVecType(size);
			add(name, new AbstractTypedFunction(Type.Float, new Type[]{type}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					functionReturn.floatReturn = op.apply(floatVecComponents(functionReturn.objectReturn));
				}
			});
		}
	}

	static void addVecVecToFloatBinary(String name, VecVecToFloatBinaryOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = floatVecType(size);
			add(name, new AbstractTypedFunction(Type.Float, new Type[]{type, type}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float[] a = floatVecComponents(functionReturn.objectReturn);
					params[1].evaluateTo(context, functionReturn);
					float[] b = floatVecComponents(functionReturn.objectReturn);
					functionReturn.floatReturn = op.apply(a, b);
				}
			});
		}
	}

	static void addVecUnaryGeometric(String name, FloatVecUnaryOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = floatVecType(size);
			add(name, new AbstractTypedFunction(type, new Type[]{type}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					functionReturn.objectReturn = buildFloatVec(
							op.apply(floatVecComponents(functionReturn.objectReturn)));
				}
			});
		}
	}

	static void addVecVecGeometric(String name, FloatVecBinaryOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = floatVecType(size);
			add(name, new AbstractTypedFunction(type, new Type[]{type, type}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float[] a = floatVecComponents(functionReturn.objectReturn);
					params[1].evaluateTo(context, functionReturn);
					float[] b = floatVecComponents(functionReturn.objectReturn);
					functionReturn.objectReturn = buildFloatVec(op.apply(a, b));
				}
			});
		}
	}

	static void addVecVecVecGeometric(String name, FloatVecTernaryOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = floatVecType(size);
			add(name, new AbstractTypedFunction(type, new Type[]{type, type, type}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float[] a = floatVecComponents(functionReturn.objectReturn);
					params[1].evaluateTo(context, functionReturn);
					float[] b = floatVecComponents(functionReturn.objectReturn);
					params[2].evaluateTo(context, functionReturn);
					float[] c = floatVecComponents(functionReturn.objectReturn);
					functionReturn.objectReturn = buildFloatVec(op.apply(a, b, c));
				}
			});
		}
	}

	static void addVecVecScalarGeometric(String name, FloatVecScalarOp op) {
		for (int size = 2; size <= 4; size++) {
			VectorType type = floatVecType(size);
			add(name, new AbstractTypedFunction(type, new Type[]{type, type, Type.Float}) {
				@Override
				public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
					params[0].evaluateTo(context, functionReturn);
					float[] a = floatVecComponents(functionReturn.objectReturn);
					params[1].evaluateTo(context, functionReturn);
					float[] b = floatVecComponents(functionReturn.objectReturn);
					params[2].evaluateTo(context, functionReturn);
					functionReturn.objectReturn = buildFloatVec(op.apply(a, b, functionReturn.floatReturn));
				}
			});
		}
	}

	static void addCross() {
		add("cross", new AbstractTypedFunction(VectorType.VEC3,
				new Type[]{VectorType.VEC3, VectorType.VEC3}) {
			@Override
			public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
				params[0].evaluateTo(context, functionReturn);
				float[] a = floatVecComponents(functionReturn.objectReturn);
				params[1].evaluateTo(context, functionReturn);
				float[] b = floatVecComponents(functionReturn.objectReturn);
				functionReturn.objectReturn = new Vector3f(
						a[1] * b[2] - a[2] * b[1],
						a[2] * b[0] - a[0] * b[2],
						a[0] * b[1] - a[1] * b[0]);
			}
		});
	}

	static void addCast(final String name, final Type from, final Type to, final Consumer<FunctionReturn> function) {
		add(name, new TypedFunction() {
			@Override
			public Type getReturnType() {
				return to;
			}

			@Override
			public Parameter[] getParameters() {
				return new Parameter[]{new Parameter(from)};
			}

			@Override
			public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
				params[0].evaluateTo(context, functionReturn);
				function.accept(functionReturn);
			}
		});
	}

	static void addImplicitCast(final Type from, final Type to, final Consumer<FunctionReturn> function) {
		addCast("<cast>", from, to, function);
		addExplicitCast(from, to, function);
	}

	static void addExplicitCast(final Type from, final Type to, final Consumer<FunctionReturn> function) {
		addCast("to" + to.getClass().getSimpleName(), from, to, function);
	}

	public static void main(String[] args) {
		functions.logAllFunctions();
	}

	/**
	 * A multi-component vector accessor (swizzle): gathers the components named
	 * by the accessor string from the base vector into a new vector of the
	 * accessor's length. Only registered for same-set, in-bounds component
	 * lists, so the index array is always valid for the parameter type.
	 */
	static class SwizzleAccessFunction extends AbstractTypedFunction {
		private final int[] indices;
		private final boolean integer;

		SwizzleAccessFunction(Type returnType, Type paramType, int[] indices, boolean integer) {
			super(returnType, new Type[]{paramType});
			this.indices = indices;
			this.integer = integer;
		}

		static VectorType intVecType(int size) {
			return switch (size) {
				case 2 -> VectorType.I_VEC2;
				case 3 -> VectorType.I_VEC3;
				case 4 -> VectorType.I_VEC4;
				default -> throw new IllegalArgumentException("not a valid vector");
			};
		}

		private static int[] intVecComponents(Object vector) {
			if (vector instanceof Vector2i v) {
				return new int[]{v.x, v.y};
			}
			if (vector instanceof Vector3i v) {
				return new int[]{v.x, v.y, v.z};
			}
			if (vector instanceof Vector4i v) {
				return new int[]{v.x, v.y, v.z, v.w};
			}
			throw new IllegalArgumentException("not an int vector: " + vector);
		}

		private static Object buildIntVec(int[] components) {
			return switch (components.length) {
				case 2 -> new Vector2i(components[0], components[1]);
				case 3 -> new Vector3i(components[0], components[1], components[2]);
				case 4 -> new Vector4i(components[0], components[1], components[2], components[3]);
				default -> throw new IllegalArgumentException("bad vector size " + components.length);
			};
		}

		@Override
		public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
			params[0].evaluateTo(context, functionReturn);
			if (this.integer) {
				int[] components = intVecComponents(functionReturn.objectReturn);
				int[] out = new int[this.indices.length];
				for (int i = 0; i < out.length; i++) {
					out[i] = components[this.indices[i]];
				}
				functionReturn.objectReturn = buildIntVec(out);
			} else {
				float[] components = floatVecComponents(functionReturn.objectReturn);
				float[] out = new float[this.indices.length];
				for (int i = 0; i < out.length; i++) {
					out[i] = components[this.indices[i]];
				}
				functionReturn.objectReturn = buildFloatVec(out);
			}
		}
	}

	interface ObjectObject2BooleanFunction<T, U> {
		boolean apply(T t, U u);
	}

	interface TriConsumer<T, U, V> {
		void accept(T t, U u, V v);
	}

	interface QuadConsumer<T, U, V, W> {
		void accept(T t, U u, V v, W w);
	}
}


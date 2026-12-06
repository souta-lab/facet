package org.soutalab.facet.shader.parsing;

import org.soutalab.facet.shader.stareval.expression.Expression;
import org.soutalab.facet.shader.stareval.function.AbstractTypedFunction;
import org.soutalab.facet.shader.stareval.function.B2BFunction;
import org.soutalab.facet.shader.stareval.function.BB2BFunction;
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
				IrisFunctions.<F2FFunction>add("negate", (a) -> -a);

				IrisFunctions.addUnaryOpJOML("negate", VectorType.VEC2, Vector2f::negate);
				IrisFunctions.addUnaryOpJOML("negate", VectorType.VEC3, Vector3f::negate);
				IrisFunctions.addUnaryOpJOML("negate", VectorType.VEC4, Vector4f::negate);
			}
		}
		{
			// binary ops
			{
				IrisFunctions.<II2IFunction>addVectorizable("add", Integer::sum);
				IrisFunctions.<FF2FFunction>add("add", Float::sum);

				IrisFunctions.addBinaryOpJOML("add", VectorType.VEC2, Vector2f::add);
				IrisFunctions.addBinaryOpJOML("add", VectorType.VEC3, Vector3f::add);
				IrisFunctions.addBinaryOpJOML("add", VectorType.VEC4, Vector4f::add);
			}

			{
				IrisFunctions.<II2IFunction>addVectorizable("subtract", (a, b) -> a - b);
				IrisFunctions.<FF2FFunction>add("subtract", (a, b) -> a - b);

				IrisFunctions.addBinaryOpJOML("subtract", VectorType.VEC2, Vector2f::sub);
				IrisFunctions.addBinaryOpJOML("subtract", VectorType.VEC3, Vector3f::sub);
				IrisFunctions.addBinaryOpJOML("subtract", VectorType.VEC4, Vector4f::sub);
			}

			{
				IrisFunctions.<II2IFunction>addVectorizable("multiply", (a, b) -> a * b);
				IrisFunctions.<FF2FFunction>add("multiply", (a, b) -> a * b);

				IrisFunctions.addBinaryOpJOML("multiply", VectorType.VEC2, Vector2f::mul);
				IrisFunctions.addBinaryOpJOML("multiply", VectorType.VEC3, Vector3f::mul);
				IrisFunctions.addBinaryOpJOML("multiply", VectorType.VEC4, Vector4f::mul);
			}

			{
				IrisFunctions.<FF2FFunction>add("divide", (a, b) -> a / b);

				IrisFunctions.addBinaryOpJOML("divide", VectorType.VEC2, Vector2f::div);
				IrisFunctions.addBinaryOpJOML("divide", VectorType.VEC3, Vector3f::div);
				IrisFunctions.addBinaryOpJOML("divide", VectorType.VEC4, Vector4f::div);
			}

			{
				IrisFunctions.<II2IFunction>addVectorizable("remainder", (a, b) -> a % b);
				IrisFunctions.<FF2FFunction>add("remainder", (a, b) -> a % b);

			}
		}
		{
			IrisFunctions.<II2BFunction>addBooleanVectorizable("equals", (a, b) -> a == b);
			IrisFunctions.<FF2BFunction>add("equals", (a, b) -> a == b);

			IrisFunctions.addBinaryToBooleanOpJOML("equal", VectorType.VEC2, false, Vector2f::equals);
			IrisFunctions.addBinaryToBooleanOpJOML("equal", VectorType.VEC3, false, Vector3f::equals);
			IrisFunctions.addBinaryToBooleanOpJOML("equal", VectorType.VEC4, false, Vector4f::equals);

			IrisFunctions.<II2BFunction>addBooleanVectorizable("notEquals", (a, b) -> a != b);
			IrisFunctions.<FF2BFunction>add("notEquals", (a, b) -> a != b);

			IrisFunctions.addBinaryToBooleanOpJOML("notEqual", VectorType.VEC2, true, Vector2f::equals);
			IrisFunctions.addBinaryToBooleanOpJOML("notEqual", VectorType.VEC3, true, Vector3f::equals);
			IrisFunctions.addBinaryToBooleanOpJOML("notEqual", VectorType.VEC4, true, Vector4f::equals);

			IrisFunctions.<II2BFunction>add("lessThanOrEquals", (a, b) -> a <= b);
			IrisFunctions.<FF2BFunction>add("lessThanOrEquals", (a, b) -> a <= b);

			IrisFunctions.<II2BFunction>add("moreThanOrEquals", (a, b) -> a >= b);
			IrisFunctions.<FF2BFunction>add("moreThanOrEquals", (a, b) -> a >= b);

			IrisFunctions.<II2BFunction>add("lessThan", (a, b) -> a < b);
			IrisFunctions.<FF2BFunction>add("lessThan", (a, b) -> a < b);

			IrisFunctions.<II2BFunction>add("moreThan", (a, b) -> a > b);
			IrisFunctions.<FF2BFunction>add("moreThan", (a, b) -> a > b);
		}
		{

			IrisFunctions.<BB2BFunction>addVectorizable("equals", (a, b) -> a == b);
			IrisFunctions.<BB2BFunction>addVectorizable("notEquals", (a, b) -> a != b);
			IrisFunctions.<BB2BFunction>addVectorizable("and", (a, b) -> a && b);
			IrisFunctions.<BB2BFunction>addVectorizable("or", (a, b) -> a || b);
			IrisFunctions.<B2BFunction>addVectorizable("not", (a) -> !a);
		}

		{
			// these are also vectorizable in glsl
			// http://learnwebgl.brown37.net/12_shader_language/documents/webgl-reference-card-1_0.pdf
			// page 4

			{
				// Angle & Trigonometry Functions

				// optifine
				IrisFunctions.<F2FFunction>add("torad", (a) -> (float) Math.toRadians(a));
				IrisFunctions.<F2FFunction>add("todeg", (a) -> (float) Math.toDegrees(a));

				IrisFunctions.<F2FFunction>add("radians", (a) -> (float) Math.toRadians(a));
				IrisFunctions.<F2FFunction>add("degrees", (a) -> (float) Math.toDegrees(a));


				IrisFunctions.<F2FFunction>add("sin", (a) -> (float) Math.sin(a));
				IrisFunctions.<F2FFunction>add("cos", (a) -> (float) Math.cos(a));
				IrisFunctions.<F2FFunction>add("tan", (a) -> (float) Math.tan(a));
				IrisFunctions.<F2FFunction>add("asin", (a) -> (float) Math.asin(a));
				IrisFunctions.<F2FFunction>add("acos", (a) -> (float) Math.acos(a));
				IrisFunctions.<F2FFunction>add("atan", (a) -> (float) Math.atan(a));
				IrisFunctions.<FF2FFunction>add("atan", (y, x) -> (float) Math.atan2(y, x));
				// optifine
				IrisFunctions.<FF2FFunction>add("atan2", (y, x) -> (float) Math.atan2(y, x));

				// R-314 (#443): hyperbolic trigonometry
				IrisFunctions.<F2FFunction>add("sinh", (a) -> (float) Math.sinh(a));
				IrisFunctions.<F2FFunction>add("cosh", (a) -> (float) Math.cosh(a));
				IrisFunctions.<F2FFunction>add("tanh", (a) -> (float) Math.tanh(a));
				IrisFunctions.<F2FFunction>add("asinh", (a) -> (float) Math.log(a + Math.sqrt((double) a * a + 1.0)));
				IrisFunctions.<F2FFunction>add("acosh", (a) -> (float) Math.log(a + Math.sqrt((double) a * a - 1.0)));
				IrisFunctions.<F2FFunction>add("atanh", (a) -> (float) (0.5 * Math.log((1.0 + a) / (1.0 - a))));
			}
			{
				// Exponential Functions
				IrisFunctions.<FF2FFunction>add("pow", (a, b) -> (float) Math.pow(a, b));
				IrisFunctions.<F2FFunction>add("exp", (a) -> (float) Math.exp(a));
				IrisFunctions.<F2FFunction>add("log", (a) -> (float) Math.log(a));
				// java does not have built ins: https://bugs.java.com/bugdatabase/view_bug.do?bug_id=4851627
				IrisFunctions.<F2FFunction>add("exp2", (a) -> (float) Math.pow(2, a));
				IrisFunctions.<F2FFunction>add("log2", (a) -> (float) (Math.log(a) / Math.log(2)));

				IrisFunctions.<F2FFunction>add("sqrt", (a) -> (float) Math.sqrt(a));
				IrisFunctions.<F2FFunction>add("inversesqrt", (a) -> (float) (1.0 / Math.sqrt(a)));

				// optifine
				IrisFunctions.<F2FFunction>add("log10", (a) -> (float) Math.log10(a));

				// TODO the base may be static so doing `log(2, x)` would be slower than `log(x)/log(2)`
				IrisFunctions.<FF2FFunction>add("log",
					(base, value) -> (float) (Math.log(value) / Math.log(base)));

				// cause I want consistency
				IrisFunctions.<F2FFunction>add("exp10", (a) -> (float) Math.pow(10, a));

			}

			{
				// Common Functions
				IrisFunctions.<I2IFunction>addVectorizable("abs", Math::abs);
				IrisFunctions.<F2FFunction>add("abs", Math::abs);

				IrisFunctions.addUnaryOpJOML("abs", VectorType.VEC2, Vector2f::absolute);
				IrisFunctions.addUnaryOpJOML("abs", VectorType.VEC3, Vector3f::absolute);
				IrisFunctions.addUnaryOpJOML("abs", VectorType.VEC4, Vector4f::absolute);


				IrisFunctions.<F2FFunction>add("sign", Math::signum);

				// optifine
				IrisFunctions.<F2FFunction>add("signum", Math::signum);

				// because my type checker can handle (float) -> float and (float) -> int,
				// floor doesn't require a cast to int, but does not cause issues if the float is too big and
				// casting to float and back would change the result

				IrisFunctions.<F2FFunction>add("floor", (a) -> (float) Math.floor(a));
				IrisFunctions.<F2IFunction>add("floor", (a) -> (int) Math.floor(a));

				IrisFunctions.addUnaryOpJOML("floor", VectorType.VEC2, Vector2f::floor);
				IrisFunctions.addUnaryOpJOML("floor", VectorType.VEC3, Vector3f::floor);
				IrisFunctions.addUnaryOpJOML("floor", VectorType.VEC4, Vector4f::floor);

				IrisFunctions.<F2FFunction>add("ceil", (a) -> (float) Math.ceil(a));
				IrisFunctions.<F2IFunction>add("ceil", (a) -> (int) Math.ceil(a));

				IrisFunctions.addUnaryOpJOML("ceil", VectorType.VEC2, Vector2f::ceil);
				IrisFunctions.addUnaryOpJOML("ceil", VectorType.VEC3, Vector3f::ceil);
				IrisFunctions.addUnaryOpJOML("ceil", VectorType.VEC4, Vector4f::ceil);

				IrisFunctions.<F2FFunction>add("frac", (a) -> (float) (a - Math.floor(a)));
				// R-314 (#443): GLSL / OptiFine common functions
				IrisFunctions.<F2FFunction>add("fract", (a) -> (float) (a - Math.floor(a)));
				IrisFunctions.<F2FFunction>add("round", (a) -> (float) Math.round(a));
				IrisFunctions.<F2IFunction>add("round", Math::round);
				IrisFunctions.<F2FFunction>add("trunc", (a) -> a < 0.0f ? (float) Math.ceil(a) : (float) Math.floor(a));
				IrisFunctions.<II2IFunction>addVectorizable("mod", Math::floorMod);
				IrisFunctions.<FF2FFunction>add("mod", (a, b) -> (float) (a - b * Math.floor(a / b)));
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

				// OptiFine vararg min/max (3-16 args) is registered below as a
				// fake vararg; the GLSL vecn min/max(vecn, float) forms follow
				// the vec-vec registrations (#443).
				IrisFunctions.<II2IFunction>addVectorizable("min", Math::min);
				IrisFunctions.<FF2FFunction>add("min", Math::min);

				IrisFunctions.addBinaryOpJOML("min", VectorType.VEC2, Vector2f::min);
				IrisFunctions.addBinaryOpJOML("min", VectorType.VEC3, Vector3f::min);
				IrisFunctions.addBinaryOpJOML("min", VectorType.VEC4, Vector4f::min);

				IrisFunctions.<II2IFunction>addVectorizable("max", Math::max);
				IrisFunctions.<FF2FFunction>add("max", Math::max);

				IrisFunctions.addBinaryOpJOML("max", VectorType.VEC2, Vector2f::max);
				IrisFunctions.addBinaryOpJOML("max", VectorType.VEC3, Vector3f::max);
				IrisFunctions.addBinaryOpJOML("max", VectorType.VEC4, Vector4f::max);

				// #443: GLSL genType min/max(genType, float)
				IrisFunctions.addVecScalarBinary("min", Math::min);
				IrisFunctions.addVecScalarBinary("max", Math::max);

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
				IrisFunctions.<III2IFunction>addVectorizable("clamp",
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

				IrisFunctions.<II2IFunction>addVectorizable("step", (edge, x) -> (x < edge) ? 0 : 1);
				IrisFunctions.<FF2FFunction>add("step", (edge, x) -> (x < edge) ? 0 : 1);
				// #443: GLSL genType step(float, genType) and step(genType, genType)
				IrisFunctions.addScalarVecBinary("step", (edge, x) -> (x < edge) ? 0.0f : 1.0f);
				IrisFunctions.addVecVecBinary("step", (edge, x) -> (x < edge) ? 0.0f : 1.0f);
			}

			{
				// TODO: Geometric Functions
			}

			{
				// TODO: Add matrices
			}

			{
				// TODO: These might clash with the operators
				// Although we can have multiple return values so
			}


			{
				{
					IrisFunctions.<II2IFunction>addVectorizable("fmod", Math::floorMod);
					IrisFunctions.<FF2FFunction>add("fmod", (a, b) -> (a % b + b) % b);
				}
				{
					Random random = new Random();
					// randomInt(), randomInt(int bound), randomInt(int inclusiveMin, int exclusiveMax)
					IrisFunctions.<V2IFunction>addVectorizable("randomInt", random::nextInt);
					IrisFunctions.<I2IFunction>addVectorizable("randomInt", random::nextInt);
					IrisFunctions.<II2IFunction>addVectorizable("randomInt", (a, b) -> random.nextInt(b - a) + a);

					// random, random(float min, float max)
					IrisFunctions.<V2FFunction>add("random", random::nextFloat);
					IrisFunctions.<FF2FFunction>add("random", (min, max) ->
						min + random.nextFloat() * (max - min));
				}
				{
					// if(boolean, primitive, primitive) -> primitive
					// if(boolean, xvec, xvec) -> xvec
					// TODO: REDO: if(bvec, xvec, xvec) -> xvec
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
		}

		// boolean functions
		{
			IrisFunctions.<III2BFunction>add("between", (a, min, max) -> a >= min && a <= max);
			IrisFunctions.<FFF2BFunction>add("between", (a, min, max) -> a >= min && a <= max);

			IrisFunctions.<FFF2BFunction>add("equals", (a, b, epsilon) -> Math.abs(a - b) <= epsilon);

			// TODO: varargs
			// TODO also for other types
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
					functionReturn.objectReturn = new Matrix4f().scale(d);
				}
			});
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
		assert function.getReturnType().equals(Type.Boolean);
		add(name, function);
		if (function.getReturnType() instanceof Type.Primitive) {
			add(name, new BooleanVectorizedFunction(function, 2));
			add(name, new BooleanVectorizedFunction(function, 3));
			add(name, new BooleanVectorizedFunction(function, 4));
		} else {
			throw new IllegalArgumentException(name + " is not vectorizable");
		}
	}

	static <T> void addUnaryOpJOML(String name, VectorType.JOMLVector<T> type, BiConsumer<T, T> function) {
		builder.add(name, new AbstractTypedFunction(
			type,
			new Type[]{type}
		) {
			final private T vector = type.create();

			@SuppressWarnings("unchecked")
			@Override
			public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
				params[0].evaluateTo(context, functionReturn);
				T a = (T) functionReturn.objectReturn;

				function.accept(a, this.vector);
				functionReturn.objectReturn = this.vector;
			}
		});
	}

	static <T> void addBinaryOpJOML(String name, VectorType.JOMLVector<T> type, TriConsumer<T, T, T> function) {
		builder.add(name, new AbstractTypedFunction(
			type,
			new Type[]{type, type}
		) {
			final private T vector = type.create();

			@SuppressWarnings("unchecked")
			@Override
			public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
				params[0].evaluateTo(context, functionReturn);
				T a = (T) functionReturn.objectReturn;

				params[1].evaluateTo(context, functionReturn);
				T b = (T) functionReturn.objectReturn;

				function.accept(a, b, this.vector);
				functionReturn.objectReturn = this.vector;
			}
		});
	}

	static <T> void addTernaryOpJOML(String name, VectorType.JOMLVector<T> type, QuadConsumer<T, T, T, T> function) {
		builder.add(name, new AbstractTypedFunction(
			type,
			new Type[]{type, type, type}
		) {
			final private T vector = type.create();

			@SuppressWarnings("unchecked")
			@Override
			public void evaluateTo(Expression[] params, FunctionContext context, FunctionReturn functionReturn) {
				params[0].evaluateTo(context, functionReturn);
				T a = (T) functionReturn.objectReturn;

				params[1].evaluateTo(context, functionReturn);
				T b = (T) functionReturn.objectReturn;

				params[2].evaluateTo(context, functionReturn);
				T c = (T) functionReturn.objectReturn;

				function.accept(a, b, c, this.vector);
				functionReturn.objectReturn = this.vector;
			}
		});
	}

	static <T> void addBinaryToBooleanOpJOML(
		String name,
		VectorType.JOMLVector<T> type,
		boolean inverted,
		ObjectObject2BooleanFunction<T, T> function) {
		builder.add(name, new AbstractTypedFunction(
			Type.Boolean,
			new Type[]{type, type}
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


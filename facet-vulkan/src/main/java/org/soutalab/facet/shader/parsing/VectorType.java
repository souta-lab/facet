package org.soutalab.facet.shader.parsing;

import org.soutalab.facet.shader.stareval.function.FunctionReturn;
import org.soutalab.facet.shader.stareval.function.Type;
import org.joml.Vector2f;
import org.joml.Vector2i;
import org.joml.Vector3f;
import org.joml.Vector3i;
import org.joml.Vector4f;
import org.joml.Vector4i;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

abstract public class VectorType extends Type.ObjectType {
	public static final JOMLVector<Vector2f> VEC2 = new JOMLVector<>("vec2", Vector2f::new);
	public static final JOMLVector<Vector3f> VEC3 = new JOMLVector<>("vec3", Vector3f::new);
	public static final JOMLVector<Vector4f> VEC4 = new JOMLVector<>("vec4", Vector4f::new);
	public static final JOMLVector<Vector2i> I_VEC2 = new JOMLVector<>("ivec2", Vector2i::new);
	public static final JOMLVector<Vector3i> I_VEC3 = new JOMLVector<>("ivec3", Vector3i::new);
	public static final JOMLVector<Vector4i> I_VEC4 = new JOMLVector<>("ivec4", Vector4i::new);
	public static final VectorType B_VEC2 = new ArrayVector(Type.Boolean, 2);
	public static final VectorType B_VEC3 = new ArrayVector(Type.Boolean, 3);
	public static final VectorType B_VEC4 = new ArrayVector(Type.Boolean, 4);
	/**
	 * Every array-backed vector type in derivation order (int then bool,
	 * sizes 2-4), frozen: as a public array any holder could rewrite an
	 * entry and silently change the table later readers see.
	 * {@code List.copyOf} over the presized loop keeps the same order and refuses writes.
	 */
	public static final List<ArrayVector> AllArrayVectorTypes = allArrayVectorTypes();
	/**
	 * Every vector type in derivation order (each primitive in
	 * {@code Type.AllPrimitives} order, sizes 2-4), frozen:
	 * {@code IrisFunctions} registers its vector function forms by iterating
	 * this table, so a holder rewriting an entry of the old public array
	 * would silently change which forms get registered.
	 * {@code List.copyOf} over the presized loop keeps the same order (float sizes stay the
	 * {@code VEC2}/{@code VEC3}/{@code VEC4} singletons) and refuses writes.
	 */
	public static final List<VectorType> AllVectorTypes = allVectorTypes();

	private static List<ArrayVector> allArrayVectorTypes() {
		List<ArrayVector> types = new ArrayList<>(6);
		for (int size = 2; size <= 4; size++) {
			types.add(new ArrayVector(Type.Int, size));
		}
		for (int size = 2; size <= 4; size++) {
			types.add(new ArrayVector(Type.Boolean, size));
		}
		return List.copyOf(types);
	}

	private static List<VectorType> allVectorTypes() {
		List<VectorType> types = new ArrayList<>(Type.AllPrimitives.size() * 3);
		for (Type.Primitive type : Type.AllPrimitives) {
			for (int size = 2; size <= 4; size++) {
				types.add(VectorType.of(type, size));
			}
		}
		return List.copyOf(types);
	}

	public static VectorType of(Type.Primitive primitive, int size) {
		if (primitive.equals(Type.Float)) {
			return switch (size) {
				case 2 -> VEC2;
				case 3 -> VEC3;
				case 4 -> VEC4;
				default -> throw new IllegalArgumentException("not a valid vector");
			};
		} else {
			return new ArrayVector(primitive, size);
		}
	}

	public static class ArrayVector extends VectorType {
		private final Type inner;
		private final int size;

		public ArrayVector(Type inner, int size) {
			// Every producer builds sizes 2-4 over a real inner type
			// (the frozen tables above, VectorConstructor's Boolean/Int
			// loop, and of() for the non-float primitives); of() already
			// refuses a bad float size. A null inner or a size outside
			// 2-4 never described a vector type, yet froze here and only
			// failed later, unnamed, in equals/toString/createObject.
			this.inner = Objects.requireNonNull(inner, "inner");
			if (size < 2 || size > 4) {
				throw new IllegalArgumentException(
						"array vector size must be 2-4: " + size);
			}
			this.size = size;
		}

		public Object createObject() {
			return this.inner.createArray(this.size);
		}

		public void setValue(Object vector, int index, FunctionReturn functionReturn) {
			this.inner.setValueFromReturn(vector, index, functionReturn);
		}

		public void getValue(Object vector, int index, FunctionReturn functionReturn) {
			this.inner.getValueFromArray(vector, index, functionReturn);
		}

		public <T1, T2> void map(T1 item1, T2 item2, FunctionReturn functionReturn, IntObjectObjectObjectConsumer<T1, T2, FunctionReturn> mapper) {
			Object array = this.createObject();
			for (int i = 0; i < this.size; i++) {
				mapper.accept(i, item1, item2, functionReturn);
				this.setValue(array, i, functionReturn);
			}
			functionReturn.objectReturn = array;
		}

		@Override
		public boolean equals(Object o) {
			if (this == o) return true;
			if (!(o instanceof ArrayVector that)) return false;
			return size == that.size && inner.equals(that.inner);
		}

		@Override
		public int hashCode() {
			return Objects.hash(inner, size);
		}

		@Override
		public String toString() {
			String base = this.inner.equals(Type.Float) ? "" : this.inner.toString().substring(0, 1);
			return "__" + base + "vec" + this.size;
		}

		public interface IntObjectObjectObjectConsumer<TB, TC, TD> {
			void accept(int a, TB b, TC c, TD d);
		}
	}

	public static class JOMLVector<T> extends VectorType {
		private final String name;
		private final Supplier<T> supplier;

		public JOMLVector(String name, Supplier<T> supplier) {
			this.name = name;
			this.supplier = supplier;
		}

		@Override
		public String toString() {
			return this.name;
		}

		public T create() {
			return this.supplier.get();
		}
	}
}

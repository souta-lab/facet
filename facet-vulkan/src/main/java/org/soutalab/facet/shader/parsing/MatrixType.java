package org.soutalab.facet.shader.parsing;

import org.soutalab.facet.shader.stareval.function.Type;
import org.joml.Matrix2f;
import org.joml.Matrix3f;
import org.joml.Matrix4f;

import java.util.Objects;
import java.util.function.Supplier;

public class MatrixType<T> extends Type.ObjectType {
	public static final MatrixType<Matrix4f> MAT4 = new MatrixType<>("mat4", Matrix4f::new);
	public static final MatrixType<Matrix2f> MAT2 = new MatrixType<>("mat2", Matrix2f::new);
	public static final MatrixType<Matrix3f> MAT3 = new MatrixType<>("mat3", Matrix3f::new);
	final String name;

	public MatrixType(String name, Supplier<T> supplier) {
		// The name is the type's only spelling (toString, and the
		// "Unsupported custom uniform type" refusal that prints it);
		// a null or blank one froze a matrix type no diagnostic
		// could name. MAT2/MAT3 above are final like MAT4 because
		// readers compare these entries by identity
		// (Type.uniformTypeOf: type == MatrixType.MAT3), so a
		// reassigned entry would silently desync from every type
		// already handed out.
		this.name = Objects.requireNonNull(name, "name");
		if (name.isBlank()) {
			throw new IllegalArgumentException("name must not be blank");
		}
	}

	@Override
	public String toString() {
		return name;
	}
}

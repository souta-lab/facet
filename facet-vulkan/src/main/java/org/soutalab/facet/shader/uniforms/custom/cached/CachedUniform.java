/*
 * Derived from Iris / Angelica shader pack interpreter (LGPL-3.0).
 * Adapted natively for Facet Vulkan 1.3: writes directly into an FFM MemorySegment std140 block.
 */
package org.soutalab.facet.shader.uniforms.custom.cached;

import org.joml.Matrix2f;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector2f;
import org.joml.Vector2i;
import org.joml.Vector3f;
import org.joml.Vector3i;
import org.joml.Vector4f;
import org.joml.Vector4i;
import org.soutalab.facet.core.shader.PackExecutionPlan;
import org.soutalab.facet.shader.model.UniformUpdateFrequency;
import org.soutalab.facet.shader.parsing.MatrixType;
import org.soutalab.facet.shader.parsing.VectorType;
import org.soutalab.facet.shader.stareval.expression.Expression;
import org.soutalab.facet.shader.stareval.expression.VariableExpression;
import org.soutalab.facet.shader.stareval.function.FunctionContext;
import org.soutalab.facet.shader.stareval.function.FunctionReturn;
import org.soutalab.facet.shader.stareval.function.Type;

import java.lang.foreign.MemorySegment;

public abstract class CachedUniform implements VariableExpression {
    private final String name;
    private final UniformUpdateFrequency updateFrequency;
    private boolean changed = true;

    public CachedUniform(String name, UniformUpdateFrequency updateFrequency) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name must not be null or blank: " + name);
        }
        if (updateFrequency == null) {
            throw new NullPointerException("updateFrequency for cached uniform " + name);
        }
        this.name = name;
        this.updateFrequency = updateFrequency;
    }

    public static CachedUniform forExpression(String name, Type type, Expression expression, FunctionContext context) {
        final FunctionReturn held = new FunctionReturn();
        final UniformUpdateFrequency frequency = UniformUpdateFrequency.CUSTOM;
        if (type.equals(Type.Boolean)) {
            return new BooleanCachedUniform(name, frequency, () -> {
                expression.evaluateTo(context, held);
                return held.booleanReturn;
            });
        } else if (type.equals(Type.Int)) {
            return new IntCachedUniform(name, frequency, () -> {
                expression.evaluateTo(context, held);
                return held.intReturn;
            });
        } else if (type.equals(Type.Float)) {
            return new FloatCachedUniform(name, frequency, () -> {
                expression.evaluateTo(context, held);
                return held.floatReturn;
            });
        } else if (type.equals(VectorType.VEC2)) {
            return new Float2VectorCachedUniform(name, frequency, () -> {
                expression.evaluateTo(context, held);
                return (Vector2f) held.objectReturn;
            });
        } else if (type.equals(VectorType.VEC3)) {
            return new Float3VectorCachedUniform(name, frequency, () -> {
                expression.evaluateTo(context, held);
                return (Vector3f) held.objectReturn;
            });
        } else if (type.equals(VectorType.VEC4)) {
            return new Float4VectorCachedUniform(name, frequency, () -> {
                expression.evaluateTo(context, held);
                return (Vector4f) held.objectReturn;
            });
        } else if (type.equals(VectorType.I_VEC2)) {
            return new Int2VectorCachedUniform(name, frequency, () -> {
                expression.evaluateTo(context, held);
                return (Vector2i) held.objectReturn;
            });
        } else if (type.equals(VectorType.I_VEC3)) {
            return new Int3VectorCachedUniform(name, frequency, () -> {
                expression.evaluateTo(context, held);
                return (Vector3i) held.objectReturn;
            });
        } else if (type.equals(VectorType.I_VEC4)) {
            return new Int4VectorCachedUniform(name, frequency, () -> {
                expression.evaluateTo(context, held);
                return (Vector4i) held.objectReturn;
            });
        } else if (type.equals(VectorType.B_VEC2)) {
            return new BooleanVectorCachedUniform(name, frequency, 2, () -> {
                expression.evaluateTo(context, held);
                return (boolean[]) held.objectReturn;
            });
        } else if (type.equals(VectorType.B_VEC3)) {
            return new BooleanVectorCachedUniform(name, frequency, 3, () -> {
                expression.evaluateTo(context, held);
                return (boolean[]) held.objectReturn;
            });
        } else if (type.equals(VectorType.B_VEC4)) {
            return new BooleanVectorCachedUniform(name, frequency, 4, () -> {
                expression.evaluateTo(context, held);
                return (boolean[]) held.objectReturn;
            });
        } else if (type.equals(MatrixType.MAT2)) {
            return new Float2MatrixCachedUniform(name, frequency, () -> {
                expression.evaluateTo(context, held);
                return (Matrix2f) held.objectReturn;
            });
        } else if (type.equals(MatrixType.MAT3)) {
            return new Float3MatrixCachedUniform(name, frequency, () -> {
                expression.evaluateTo(context, held);
                return (Matrix3f) held.objectReturn;
            });
        } else if (type.equals(MatrixType.MAT4)) {
            return new Float4MatrixCachedUniform(name, frequency, () -> {
                expression.evaluateTo(context, held);
                return (Matrix4f) held.objectReturn;
            });
        } else {
            throw new IllegalArgumentException("Custom uniforms of type: " + type + " are currently not supported");
        }
    }

    public void markUnchanged() {
        this.changed = false;
    }

    public void update() {
        doUpdate();
        this.changed = true;
    }

    protected abstract boolean doUpdate();

    /** Writes the current cached value into the std140 pack uniform block at {@code offsetBytes}. */
    public abstract void writeStd140(MemorySegment segment, int offsetBytes);

    /** Returns the Facet core uniform type for std140 layout registration. */
    public abstract PackExecutionPlan.PackUniformLayout.UniformType coreUniformType();

    @Override
    public void evaluateTo(FunctionContext context, FunctionReturn functionReturn) {
        this.writeTo(functionReturn);
    }

    public abstract void writeTo(FunctionReturn functionReturn);

    public abstract Type getType();

    public String getName() {
        return name;
    }

    public UniformUpdateFrequency getUpdateFrequency() {
        return updateFrequency;
    }
}

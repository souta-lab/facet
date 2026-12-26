package org.soutalab.facet.shader.stareval.function;

import java.util.Arrays;
import java.util.Objects;

public abstract class AbstractTypedFunction implements TypedFunction {
	private final Type returnType;
	private final Parameter[] parameters;
	private final int priority;
	private final boolean isPure;

	public AbstractTypedFunction(Type returnType, Parameter[] parameters, int priority, boolean isPure) {
		// The return type is half the frozen signature: a null one was
		// installed silently and only blew up unnamed when format/toString
		// or the resolver walked the signature. Refuse it by name, as
		// Parameter already refuses a null type. A null parameter table
		// itself stays legal (handled explicitly below).
		this.returnType = Objects.requireNonNull(returnType, "returnType");
		// Registered functions are shared for the pack's lifetime and
		// equals/hashCode are computed over this table, so the function
		// owns its copy: retaining the caller's array would let a later
		// write through it change the installed signature (and its hash).
		if (parameters != null) {
			for (int i = 0; i < parameters.length; i++) {
				Objects.requireNonNull(parameters[i], "parameters[" + i + "]");
			}
		}
		this.parameters = parameters == null ? null : parameters.clone();
		this.priority = priority;
		this.isPure = isPure;
	}

	public AbstractTypedFunction(Type returnType, Type[] parameterType) {
		this.returnType = Objects.requireNonNull(returnType, "returnType");
		Objects.requireNonNull(parameterType, "parameterType");
		Parameter[] built = new Parameter[parameterType.length];
		for (int i = 0; i < parameterType.length; i++) {
			built[i] = new Parameter(parameterType[i]);
		}
		this.parameters = built;
		this.priority = 0;
		this.isPure = true;
	}

	@Override
	public Type getReturnType() {
		return this.returnType;
	}

	@Override
	public Parameter[] getParameters() {
		// A copy, as the fixed-arity TypedFunction interfaces already
		// answer with a fresh array per call: handing out the installed
		// table would let any reader rewrite the signature above.
		return this.parameters == null ? null : this.parameters.clone();
	}

	@Override
	public boolean isPure() {
		return this.isPure;
	}

	@Override
	public int priority() {
		return this.priority;
	}

	@Override
	public boolean equals(Object obj) {
		if (obj instanceof AbstractTypedFunction func) {
			return Objects.equals(returnType, func.returnType) &&
				Arrays.equals(parameters, func.parameters) &&
				priority == func.priority &&
				isPure == func.isPure;
		}

		return false;
	}

	@Override
	public int hashCode() {
		return Objects.hash(returnType, Arrays.hashCode(parameters), priority, isPure);
	}

	@Override
	public String toString() {
		return TypedFunction.format(this, "unknown");
	}
}

package org.soutalab.facet.shader.shaderpack;

import org.soutalab.facet.shader.ShaderLogger;
import org.joml.Vector2f;
import org.joml.Vector3i;

public class ComputeDirectiveParser {
	public static void setComputeWorkGroups(ComputeSource source, ConstDirectiveParser.ConstDirective directive) {
		if (!directive.getValue().startsWith("ivec3")) {
			ShaderLogger.LOGGER.error("Failed to process " + directive + ": value was not a valid ivec3 constructor");
			return;
		}

		String ivec3Args = directive.getValue().substring("ivec3".length()).trim();

		if (!ivec3Args.startsWith("(") || !ivec3Args.endsWith(")")) {
			ShaderLogger.LOGGER.error("Failed to process " + directive + ": value was not a valid ivec3 constructor");
			return;
		}

		ivec3Args = ivec3Args.substring(1, ivec3Args.length() - 1);

		String[] parts = ivec3Args.split(",");

		for (int i = 0; i < parts.length; i++) {
			parts[i] = parts[i].trim();
		}

		if (parts.length == 1) {
			// GLSL splat: ivec3(1) repeats the one scalar in every component.
			String only = parts[0];
			parts = new String[3];
			java.util.Arrays.fill(parts, only);
		}

		if (parts.length != 3) {
			ShaderLogger.LOGGER.error("Failed to process " + directive +
				": expected 3 arguments to a ivec3 constructor, got " + parts.length);
			return;
		}

		try {
			source.setWorkGroups(new Vector3i(
				ConstDirectiveParser.parseGlslInt(parts[0]),
				ConstDirectiveParser.parseGlslInt(parts[1]),
				ConstDirectiveParser.parseGlslInt(parts[2])));
		} catch (NumberFormatException e) {
			ShaderLogger.LOGGER.error("Failed to process " + directive, e);
		}
	}

	public static void setComputeWorkGroupsRelative(ComputeSource source, ConstDirectiveParser.ConstDirective directive) {
		if (!directive.getValue().startsWith("vec2")) {
			ShaderLogger.LOGGER.error("Failed to process " + directive + ": value was not a valid vec2 constructor");
			return;
		}

		String vec2Args = directive.getValue().substring("vec2".length()).trim();

		if (!vec2Args.startsWith("(") || !vec2Args.endsWith(")")) {
			ShaderLogger.LOGGER.error("Failed to process " + directive + ": value was not a valid vec2 constructor");
			return;
		}

		vec2Args = vec2Args.substring(1, vec2Args.length() - 1);

		String[] parts = vec2Args.split(",");

		for (int i = 0; i < parts.length; i++) {
			parts[i] = parts[i].trim();
		}

		if (parts.length == 1) {
			// GLSL splat: vec2(1) repeats the one scalar in every component.
			String only = parts[0];
			parts = new String[2];
			java.util.Arrays.fill(parts, only);
		}

		if (parts.length != 2) {
			ShaderLogger.LOGGER.error("Failed to process " + directive +
				": expected 2 arguments to a vec2 constructor, got " + parts.length);
			return;
		}

		try {
			float scaleX = Float.parseFloat(parts[0]);
			float scaleY = Float.parseFloat(parts[1]);
			// Float.parseFloat also accepts Infinity/NaN spellings and
			// overflowing literals (1e40) yield Infinity. A non-finite or
			// non-positive fraction of the extent is not a dispatch shape:
			// Infinity would cast to Integer.MAX_VALUE workgroups at
			// dispatch. Refuse it like a malformed directive, leaving the
			// cover default, instead of storing it.
			if (!Float.isFinite(scaleX) || !Float.isFinite(scaleY) || scaleX <= 0.0f || scaleY <= 0.0f) {
				ShaderLogger.LOGGER.error("Failed to process " + directive +
					": workGroupsRender scales must be finite and positive, got " + scaleX + ", " + scaleY);
				return;
			}
			source.setWorkGroupRelative(new Vector2f(scaleX, scaleY));
		} catch (NumberFormatException e) {
			ShaderLogger.LOGGER.error("Failed to process " + directive, e);
		}
	}
}

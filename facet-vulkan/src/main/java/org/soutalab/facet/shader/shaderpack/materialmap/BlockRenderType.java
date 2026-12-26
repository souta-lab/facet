package org.soutalab.facet.shader.shaderpack.materialmap;

import java.util.Optional;

/**
 * Defines the possible render types for blocks.
 *
 * @see <a href="https://github.com/sp614x/optifine/blob/9ea6d9b7f57f20babae64f3807b00a6ca6e1d44a/OptiFineDoc/doc/shaders.txt#L662-L681">
 *     the corresponding OptiFine documentation.</a>
 */
public enum BlockRenderType {
	/**
	 * Alpha test disabled, blending disabled, mipmaps enabled.
	 */
	SOLID,
	/**
	 * Alpha test enabled, blending disabled, mipmaps disabled.
	 * Used for tall grass, normal glass, etc.
	 */
	CUTOUT,
	/**
	 * Alpha test enabled, blending disabled, mipmaps enabled.
	 * Used for leaves.
	 */
	CUTOUT_MIPPED,
	/**
	 * Alpha test enabled (w/ low cutoff), blending enabled, mipmaps enabled.
	 * Used for stained glass, nether portals, and water.
	 */
	TRANSLUCENT;

	public static Optional<BlockRenderType> fromString(String name) {
		if (name == null) {
			return Optional.empty();
		}
		// The layer name is a single token from pack text
		// (layer.SOLID in block.properties); the block ids beside it
		// are case-normalised, so recognise it stripped any-case
		// instead of warning invalid and dropping the override.
		// Strip ASCII whitespace only: String.trim also removes
		// every control at or below space, so a control-padded
		// name would land as canonical even though properties
		// whitespace is ASCII (an em-space pad already misses).
		// Exact canonical spellings (the documented upper-case form and
		// the lower-case form callers normalise to) resolve directly:
		// trimming first copied every padded name and lower-casing
		// copied every upper-case one. Padded and mixed-case spellings
		// compare the ASCII-trimmed bounds in place below instead of
		// paying a trimmed substring copy per layer entry.
		switch (name) {
			case "SOLID":
			case "solid":
				return Optional.of(SOLID);
			case "CUTOUT":
			case "cutout":
				return Optional.of(CUTOUT);
			case "CUTOUT_MIPPED":
			case "cutout_mipped":
				return Optional.of(CUTOUT_MIPPED);
			case "TRANSLUCENT":
			case "translucent":
				return Optional.of(TRANSLUCENT);
			default:
				break;
		}
		int start = 0;
		int end = name.length();
		while (start < end && isAsciiWhitespace(name.charAt(start))) {
			start++;
		}
		while (end > start && isAsciiWhitespace(name.charAt(end - 1))) {
			end--;
		}
		// No render-type name contains k, the one ASCII letter a
		// non-ASCII character (the Kelvin sign) lower-cases to, so an
		// ASCII in-place compare rules every spelling exactly as the
		// lower-cased switch did: long-s, dotted-I and fullwidth
		// lookalikes still miss.
		if (asciiEqualsIgnoreCase(name, start, end, "solid")) {
			return Optional.of(SOLID);
		}
		if (asciiEqualsIgnoreCase(name, start, end, "cutout")) {
			return Optional.of(CUTOUT);
		}
		if (asciiEqualsIgnoreCase(name, start, end, "cutout_mipped")) {
			return Optional.of(CUTOUT_MIPPED);
		}
		if (asciiEqualsIgnoreCase(name, start, end, "translucent")) {
			return Optional.of(TRANSLUCENT);
		}
		return Optional.empty();
	}

	private static boolean asciiEqualsIgnoreCase(
			String value, int start, int end, String lowerCaseAscii) {
		if (end - start != lowerCaseAscii.length()) {
			return false;
		}
		for (int i = 0; i < lowerCaseAscii.length(); i++) {
			char c = value.charAt(start + i);
			if (c >= 'A' && c <= 'Z') {
				c += 'a' - 'A';
			}
			if (c != lowerCaseAscii.charAt(i)) {
				return false;
			}
		}
		return true;
	}

	private static boolean isAsciiWhitespace(char c) {
		return c == ' ' || c == '\t' || c == '\n' || c == '\r'
				|| c == '\u000b' || c == '\f';
	}
}

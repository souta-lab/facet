package org.soutalab.facet.shader.model;

import org.lwjgl.opengl.GL11;

import java.util.Optional;

public enum AlphaTestFunction {
	NEVER(GL11.GL_NEVER, null),
	LESS(GL11.GL_LESS, "<"),
	EQUAL(GL11.GL_EQUAL, "=="),
	LEQUAL(GL11.GL_LEQUAL, "<="),
	GREATER(GL11.GL_GREATER, ">"),
	NOTEQUAL(GL11.GL_NOTEQUAL, "!="),
	GEQUAL(GL11.GL_GEQUAL, ">="),
	ALWAYS(GL11.GL_ALWAYS, null);

	private final int glId;
	private final String expression;

	AlphaTestFunction(int glFormat, String expression) {
		this.glId = glFormat;
		this.expression = expression;
	}

	public static Optional<AlphaTestFunction> fromGlId(int glId) {
		return switch (glId) {
			case GL11.GL_NEVER -> Optional.of(NEVER);
			case GL11.GL_LESS -> Optional.of(LESS);
			case GL11.GL_EQUAL -> Optional.of(EQUAL);
			case GL11.GL_LEQUAL -> Optional.of(LEQUAL);
			case GL11.GL_GREATER -> Optional.of(GREATER);
			case GL11.GL_NOTEQUAL -> Optional.of(NOTEQUAL);
			case GL11.GL_GEQUAL -> Optional.of(GEQUAL);
			case GL11.GL_ALWAYS -> Optional.of(ALWAYS);
			default -> Optional.empty();
		};
	}

	public static Optional<AlphaTestFunction> fromString(String name) {
		// Blend factors accept camelCase and the neighbouring format /
		// ordering enums are uppercased by their callers, so a pack
		// spelling the function greater / Greater / gl_always means
		// that function, not an unknown-function drop. Function names
		// are ASCII, so the upper-casing is ASCII-only too:
		// String.toUpperCase also folds Unicode case, so a long-s
		// spelling of LESS or GL_ALWAYS landed as the canonical function
		// instead of refusing as unknown like any mistyped name.
		String trimmed = asciiStrip(name);
		// Exact canonical spellings resolve directly: the upper-case
		// names otherwise paid the asciiUpper scan, and the lower-case
		// names allocated a builder and an upper-case copy on the way
		// to the same lookup. Mixed-case spellings fall through to
		// the general path below unchanged.
		switch (trimmed) {
			case "NEVER", "never" -> {
				return Optional.of(NEVER);
			}
			case "LESS", "less" -> {
				return Optional.of(LESS);
			}
			case "EQUAL", "equal" -> {
				return Optional.of(EQUAL);
			}
			case "LEQUAL", "lequal" -> {
				return Optional.of(LEQUAL);
			}
			case "GREATER", "greater" -> {
				return Optional.of(GREATER);
			}
			case "NOTEQUAL", "notequal" -> {
				return Optional.of(NOTEQUAL);
			}
			case "GEQUAL", "gequal" -> {
				return Optional.of(GEQUAL);
			}
			case "ALWAYS", "always", "GL_ALWAYS", "gl_always" -> {
				return Optional.of(ALWAYS);
			}
			default -> {
			}
		}
		// Mixed-case spellings resolve by exact switch on the
		// ASCII-uppered token, not valueOf in a try/catch: every
		// mistyped spelling otherwise threw and caught an
		// IllegalArgumentException before refusing as unknown.
		// shaders.properties states that GL_ALWAYS is the name to
		// use, but I haven't verified that this actually matches
		// the implementation... All of the other names do not have
		// the GL_ prefix. We'll support it here just to be safe,
		// even though just a plain ALWAYS seems more likely to be
		// what it parses.
		return switch (asciiUpper(trimmed)) {
			case "NEVER" -> Optional.of(NEVER);
			case "LESS" -> Optional.of(LESS);
			case "EQUAL" -> Optional.of(EQUAL);
			case "LEQUAL" -> Optional.of(LEQUAL);
			case "GREATER" -> Optional.of(GREATER);
			case "NOTEQUAL" -> Optional.of(NOTEQUAL);
			case "GEQUAL" -> Optional.of(GEQUAL);
			case "ALWAYS", "GL_ALWAYS" -> Optional.of(ALWAYS);
			default -> Optional.empty();
		};
	}

	/**
	 * Strips ASCII whitespace only (space/tab/CR/LF/VT/FF).
	 * {@code String.strip} also removes Unicode whitespace and the
	 * U+001C-U+001F separators, so an em-space or separator-padded
	 * {@code GREATER} / {@code GL_ALWAYS} was recognised as canonical
	 * instead of missing as an unknown function.
	 */
	static String asciiStrip(String text) {
		int start = 0;
		int end = text.length();
		while (start < end && isAsciiWhitespace(text.charAt(start))) {
			start++;
		}
		while (end > start && isAsciiWhitespace(text.charAt(end - 1))) {
			end--;
		}
		return text.substring(start, end);
	}

	/** Upper-cases ASCII letters only; every other character is literal. */
	private static String asciiUpper(String text) {
		StringBuilder builder = null;
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c >= 'a' && c <= 'z') {
				if (builder == null) {
					builder = new StringBuilder(text.length());
					builder.append(text, 0, i);
				}
				builder.append((char) (c - ('a' - 'A')));
			} else if (builder != null) {
				builder.append(c);
			}
		}
		return builder == null ? text : builder.toString();
	}

	private static boolean isAsciiWhitespace(char c) {
		return c == ' ' || c == '\t' || c == '\n' || c == '\u000b' || c == '\f' || c == '\r';
	}

	public int getGlId() {
		return glId;
	}

	public String getExpression() {
		return expression;
	}
}

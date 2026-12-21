package org.soutalab.facet.shader.shaderpack;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public class ConstDirectiveParser {
	public static List<ConstDirective> findDirectives(String source) {
		List<ConstDirective> directives = new ArrayList<>();

		// A const directive inside a comment is not a directive: blank comment
		// contents (keeping line breaks, so line boundaries survive) before the
		// scan, or a commented-out value is counted and can override the live
		// one. A /* inside a // comment starts no block, and a // inside a
		// block ends nothing.
		source = blankComments(source);

		// Walk the "const" occurrences and widen each to its containing line, instead of splitting the whole
		// source into a string per line.
		int from = 0;

		while (true) {
			final int match = source.indexOf("const", from);

			if (match < 0) {
				break;
			}

			int start = match;

			while (start > 0 && !isLineBreak(source.charAt(start - 1))) {
				start--;
			}

			int end = match + "const".length();

			while (end < source.length() && !isLineBreak(source.charAt(end))) {
				end++;
			}

			// A line may carry several directives back to back
			// ("const int a = 1; const int b = 2;"): parse each const statement at the
			// head of the remaining line, then continue after its semicolon. The first
			// statement that is not a const statement ends the line, so a directive
			// spelled inside a trailing comment or after other code stays hidden,
			// exactly as it was when only the first directive per line was read.
			String line = source.substring(start, end);
			int pos = 0;

			while (true) {
				while (pos < line.length() && Character.isWhitespace(line.charAt(pos))) {
					pos++;
				}

				String rest = line.substring(pos);

				if (rest.startsWith(";")) {
					pos++;
					continue;
				}

				if (!rest.startsWith("const") || rest.length() == "const".length()
						|| !Character.isWhitespace(rest.charAt("const".length()))) {
					break;
				}

				int semicolon = rest.indexOf(';');

				if (semicolon < 0) {
					break;
				}

				findDirectiveInLine(rest).ifPresent(directives::add);
				pos += semicolon + 1;
			}

			from = end;
		}

		return directives;
	}


	private static String blankComments(String source) {
		char[] chars = source.toCharArray();
		int i = 0;
		while (i + 1 < chars.length) {
			if (chars[i] == '/' && chars[i + 1] == '/') {
				while (i < chars.length && !isLineBreak(chars[i])) {
					chars[i++] = ' ';
				}
			} else if (chars[i] == '/' && chars[i + 1] == '*') {
				chars[i++] = ' ';
				chars[i++] = ' ';
				while (i < chars.length
						&& !(chars[i] == '*' && i + 1 < chars.length && chars[i + 1] == '/')) {
					if (!isLineBreak(chars[i])) {
						chars[i] = ' ';
					}
					i++;
				}
				if (i < chars.length) {
					chars[i++] = ' ';
					chars[i++] = ' ';
				}
			} else {
				i++;
			}
		}
		return new String(chars);
	}

	private static boolean isLineBreak(char c) {
		return c == '\n' || c == '\r' || c == '\u000B' || c == '\f' || c == '\u0085' || c == '\u2028' || c == '\u2029';
	}

	public static Optional<ConstDirective> findDirectiveInLine(String line) {
		// Valid const directives contain the following elements:
		// * Zero or more whitespace characters
		// * A "const" literal
		// * At least one whitespace character
		// * A type literal (int, float, vec4, or bool)
		// * At least one whitespace character
		// * The name / key of the const directive (alphanumeric & underscore characters)
		// * Zero or more whitespace characters
		// * An equals sign
		// * Zero or more whitespace characters
		// * The value of the const directive (alphanumeric & underscore characters)
		// * A semicolon
		// * (any content)

		// Bail-out early without doing any processing if required components are not found
		// A const directive must contain at the very least a const keyword, then an equals
		// sign, then a semicolon.
		if (!line.contains("const") || !line.contains("=") || !line.contains(";")) {
			return Optional.empty();
		}

		line = line.trim();

		if (!line.startsWith("const")) {
			return Optional.empty();
		}

		line = line.substring("const".length());

		if (!startsWithWhitespace(line)) {
			return Optional.empty();
		}

		line = line.trim();

		Type type;

		if (line.startsWith("int")) {
			type = Type.INT;
			line = line.substring("int".length());
		} else if (line.startsWith("float")) {
			type = Type.FLOAT;
			line = line.substring("float".length());
		} else if (line.startsWith("vec2")) {
			type = Type.VEC2;
			line = line.substring("vec2".length());
		} else if (line.startsWith("ivec3")) {
			type = Type.IVEC3;
			line = line.substring("ivec3".length());
		} else if (line.startsWith("vec4")) {
			type = Type.VEC4;
			line = line.substring("vec4".length());
		} else if (line.startsWith("bool")) {
			type = Type.BOOL;
			line = line.substring("bool".length());
		} else {
			return Optional.empty();
		}

		if (!startsWithWhitespace(line)) {
			return Optional.empty();
		}

		int equalsIndex = line.indexOf('=');

		if (equalsIndex == -1) {
			return Optional.empty();
		}

		String key = line.substring(0, equalsIndex).trim();

		if (!isWord(key)) {
			return Optional.empty();
		}

		String remaining = line.substring(equalsIndex + 1);

		int semicolonIndex = remaining.indexOf(';');

		if (semicolonIndex == -1) {
			return Optional.empty();
		}

		String value = remaining.substring(0, semicolonIndex).trim();

		// We make no attempt to properly parse / verify the value here, that responsibility lies with whatever code
		// is working with the directives.
		return Optional.of(new ConstDirective(type, key, value));
	}

	/**
	 * Parses an integer literal as GLSL spells it, for const directive
	 * values: decimal, octal with a leading zero ({@code 010} is 8), or
	 * hexadecimal with a {@code 0x}/{@code 0X} prefix, with an optional
	 * sign. {@link Integer#parseInt} alone reads {@code 010} as decimal
	 * 10 and rejects {@code 0x800} outright, so a pack writing either
	 * form was silently misread or dropped. An octal spelling carrying
	 * 8 or 9 is not a valid GLSL literal and is refused, as is anything
	 * outside the int range; callers already log and drop a
	 * {@link NumberFormatException}.
	 */
	public static int parseGlslInt(String text) {
		String digits = text.trim();
		boolean negative = false;

		if (digits.startsWith("+") || digits.startsWith("-")) {
			negative = digits.charAt(0) == '-';
			digits = digits.substring(1);
		}

		int radix = 10;

		if (digits.startsWith("0x") || digits.startsWith("0X")) {
			radix = 16;
			digits = digits.substring(2);
		} else if (digits.length() > 1 && digits.charAt(0) == '0') {
			radix = 8;
		}

		if (digits.isEmpty()) {
			throw new NumberFormatException("empty integer literal: " + text);
		}

		long magnitude = Long.parseLong(digits, radix);
		long value = negative ? -magnitude : magnitude;

		if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
			throw new NumberFormatException("integer literal out of range: " + text);
		}

		return (int) value;
	}

	private static boolean startsWithWhitespace(String text) {
		return !text.isEmpty() && Character.isWhitespace(text.charAt(0));
	}

	private static boolean isWord(String text) {
		if (text.isEmpty()) {
			return false;
		}

		for (char character : text.toCharArray()) {
			if (!Character.isDigit(character) && !Character.isAlphabetic(character) && character != '_') {
				return false;
			}
		}

		return true;
	}

	public static class ConstDirective {
		private final Type type;
		private final String key;
		private final String value;

		ConstDirective(Type type, String key, String value) {
			this.type = type;
			this.key = key;
			this.value = value;
		}

		public Type getType() {
			return type;
		}

		public String getKey() {
			return key;
		}

		public String getValue() {
			return value;
		}

		@Override
        public String toString() {
			return "ConstDirective { " + type + " " + key + " = " + value + "; }";
		}
	}

	public enum Type {
		INT,
		FLOAT,
		VEC2,
		IVEC3,
		VEC4,
		BOOL
	}
}

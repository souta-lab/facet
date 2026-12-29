package org.soutalab.facet.shader.shaderpack;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public class ConstDirectiveParser {
	public static List<ConstDirective> findDirectives(String source) {
		source = maskBlockComments(source);
		List<ConstDirective> directives = new ArrayList<>();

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
			// Scan the line by bounds in the source itself: copying the
			// line out, then a "rest" substring per statement on it,
			// re-copied the tail of the line for every directive (and
			// every non-directive const) on every shader source scan.
			int pos = start;

			while (true) {
				while (pos < end && isAsciiWhitespace(source.charAt(pos))) {
					pos++;
				}

				if (pos < end && source.charAt(pos) == ';') {
					pos++;
					continue;
				}

				if (!source.startsWith("const", pos) || end - pos == "const".length()
						|| !isAsciiWhitespace(source.charAt(pos + "const".length()))) {
					break;
				}

				int semicolon = source.indexOf(';', pos);

				if (semicolon < 0 || semicolon >= end) {
					break;
				}

				findDirectiveInLine(source, pos, end).ifPresent(directives::add);
				pos = semicolon + 1;
			}

			from = end;
		}

		return directives;
	}

	/**
	 * A block comment before a directive on the same line
	 * ({@code /* note *}{@code / const int shadowMapResolution = 1024;},
	 * or after the closing delimiter of a multi-line comment) hid the
	 * directive, because only a directive at the head of a line is
	 * read. Mask a same-line block comment to spaces, and the
	 * closing delimiter of a multi-line one, before scanning. The
	 * content of a multi-line block comment is left alone on
	 * purpose: packs declare const directives inside one
	 * ({@code /*} newline {@code const int shadowMapResolution = 1024;}
	 * newline {@code *}{@code /}) so the GLSL compiler never sees them,
	 * and those declarations must keep being honoured. The opening
	 * delimiter is left alone too, so a directive on the opening
	 * line of a multi-line (or unterminated) comment stays ignored,
	 * exactly as it was before same-line comments were masked;
	 * blanking it as well briefly honoured that form. A {@code /*}
	 * inside a line comment opens nothing. Comment directives
	 * ({@code /* DRAWBUFFERS:012 *}{@code /}) are read from the raw
	 * source by their own parser, not here.
	 */
	private static String maskBlockComments(String source) {
		if (!source.contains("/*")) {
			return source;
		}
		// Copy lazily, only when a character is actually blanked: a
		// source whose only "/*" sits in a line comment, or opens an
		// unterminated comment, masks nothing, and copying the whole
		// shader source (and rebuilding it as a string) for those
		// cases bought nothing.
		char[] masked = null;
		int i = 0;
		while (i + 1 < source.length()) {
			if (source.charAt(i) == '/' && source.charAt(i + 1) == '/') {
				i += 2;
				while (i < source.length() && !isLineBreak(source.charAt(i))) {
					i++;
				}
			} else if (source.charAt(i) == '/' && source.charAt(i + 1) == '*') {
				int close = source.indexOf("*/", i + 2);
				int end = close < 0 ? source.length() : close + 2;
				boolean sameLine = true;
				for (int j = i; j < end; j++) {
					if (isLineBreak(source.charAt(j))) {
						sameLine = false;
						break;
					}
				}
				if (sameLine && close >= 0) {
					if (masked == null) {
						masked = source.toCharArray();
					}
					for (int j = i; j < end; j++) {
						masked[j] = ' ';
					}
				} else {
					// Only the closing delimiter: blanking the
					// opening one would honour a directive on the
					// opening line, which was ignored before.
					if (close >= 0) {
						if (masked == null) {
							masked = source.toCharArray();
						}
						masked[close] = ' ';
						masked[close + 1] = ' ';
					}
				}
				i = end;
			} else {
				i++;
			}
		}
		return masked == null ? source : new String(masked);
	}

	private static boolean isLineBreak(char c) {
		return c == '\n' || c == '\r' || c == '\u000B' || c == '\f' || c == '\u0085' || c == '\u2028' || c == '\u2029';
	}

	public static Optional<ConstDirective> findDirectiveInLine(String line) {
		return findDirectiveInLine(line, 0, line.length());
	}

	// Bounds form of findDirectiveInLine: the line is scanned where
	// it sits instead of being trim-copied, then substringed again
	// for the const keyword, the type, the key span, the remaining
	// tail and the value span on every directive parse. Only the
	// key and value that mint a directive are copied out.
	private static Optional<ConstDirective> findDirectiveInLine(String line, int from, int to) {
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
		if (!contains(line, from, to, "const") || !contains(line, from, to, "=")
				|| !contains(line, from, to, ";")) {
			return Optional.empty();
		}

		int start = asciiTrimStart(line, from, to);
		int end = asciiTrimEnd(line, start, to);

		if (!line.startsWith("const", start) || start + "const".length() > end) {
			return Optional.empty();
		}

		int pos = start + "const".length();

		if (!startsWithWhitespace(line, pos, end)) {
			return Optional.empty();
		}

		pos = asciiTrimStart(line, pos, end);

		Type type;
		int typeLength;

		if (startsWith(line, pos, end, "int")) {
			type = Type.INT;
			typeLength = "int".length();
		} else if (startsWith(line, pos, end, "float")) {
			type = Type.FLOAT;
			typeLength = "float".length();
		} else if (startsWith(line, pos, end, "vec2")) {
			type = Type.VEC2;
			typeLength = "vec2".length();
		} else if (startsWith(line, pos, end, "ivec3")) {
			type = Type.IVEC3;
			typeLength = "ivec3".length();
		} else if (startsWith(line, pos, end, "vec4")) {
			type = Type.VEC4;
			typeLength = "vec4".length();
		} else if (startsWith(line, pos, end, "bool")) {
			type = Type.BOOL;
			typeLength = "bool".length();
		} else {
			return Optional.empty();
		}

		pos += typeLength;

		if (!startsWithWhitespace(line, pos, end)) {
			return Optional.empty();
		}

		int equalsIndex = indexOf(line, pos, end, '=');

		if (equalsIndex == -1) {
			return Optional.empty();
		}

		int keyStart = asciiTrimStart(line, pos, equalsIndex);
		int keyEnd = asciiTrimEnd(line, keyStart, equalsIndex);

		if (!isWord(line, keyStart, keyEnd)) {
			return Optional.empty();
		}

		int semicolonIndex = indexOf(line, equalsIndex + 1, end, ';');

		if (semicolonIndex == -1) {
			return Optional.empty();
		}

		int valueStart = asciiTrimStart(line, equalsIndex + 1, semicolonIndex);
		int valueEnd = asciiTrimEnd(line, valueStart, semicolonIndex);

		if (hasNonAsciiWhitespaceEdge(line, valueStart, valueEnd)) {
			return Optional.empty();
		}

		// We make no attempt to properly parse / verify the value here, that responsibility lies with whatever code
		// is working with the directives.
		return Optional.of(new ConstDirective(type,
				line.substring(keyStart, keyEnd), line.substring(valueStart, valueEnd)));
	}

	private static boolean contains(String text, int from, int to, String needle) {
		int index = text.indexOf(needle, from);
		return index >= 0 && index + needle.length() <= to;
	}

	private static boolean startsWith(String text, int from, int to, String prefix) {
		return from + prefix.length() <= to && text.startsWith(prefix, from);
	}

	private static int indexOf(String text, int from, int to, char needle) {
		int index = text.indexOf(needle, from);
		return index >= 0 && index < to ? index : -1;
	}

	private static int asciiTrimStart(String text, int from, int to) {
		int start = from;
		while (start < to && isAsciiWhitespace(text.charAt(start))) {
			start++;
		}
		return start;
	}

	private static int asciiTrimEnd(String text, int from, int to) {
		int end = to;
		while (end > from && isAsciiWhitespace(text.charAt(end - 1))) {
			end--;
		}
		return end;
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
		// Read the literal from bounds in the caller's string: the
		// trim, the sign and the 0x prefix each used to cut a fresh
		// substring copy of the remaining digits, so a padded,
		// signed hex value was copied three times before parsing,
		// on every const/compute directive value at pack load.
		int start = 0;
		int end = text.length();
		while (start < end && isAsciiWhitespace(text.charAt(start))) {
			start++;
		}
		while (end > start && isAsciiWhitespace(text.charAt(end - 1))) {
			end--;
		}

		boolean negative = false;

		if (start < end && (text.charAt(start) == '+' || text.charAt(start) == '-')) {
			negative = text.charAt(start) == '-';
			start++;
		}

		int radix = 10;

		if (end - start >= 2 && text.charAt(start) == '0'
				&& (text.charAt(start + 1) == 'x' || text.charAt(start + 1) == 'X')) {
			radix = 16;
			start += 2;
		} else if (end - start > 1 && text.charAt(start) == '0') {
			radix = 8;
		}

		if (start >= end) {
			throw new NumberFormatException("empty integer literal: " + text);
		}

		// Long.parseLong accepts a second sign and non-ASCII digits
		// (via Character.digit), so ++1 / +-1 / --1 / 0x+1 / 0x-1
		// landed as genuine values instead of refusing like the
		// other non-GLSL spellings (08, 12u). Only ASCII digits for
		// the radix may remain after the one sign and prefix above.
		// The magnitude accumulates in that validation scan instead
		// of rescanning the same digits with Long.parseLong after
		// it, on every const/compute directive value at pack load.
		// Accumulation stops once the magnitude would pass
		// Long.MAX_VALUE (limit is Long.MAX_VALUE / radix and
		// limitDigit its remainder), but the scan finishes, so a
		// garbled tail still refuses as invalid and an all-digit
		// long overflow still throws parseLong's own message from
		// the delegation below; a magnitude that fits a long but
		// not an int keeps the out-of-range refusal.
		long magnitude = 0;
		long limit = radix == 10 ? 922337203685477580L
				: radix == 16 ? 576460752303423487L : 1152921504606846975L;
		int limitDigit = radix == 16 ? 15 : 7;
		boolean longOverflow = false;
		for (int i = start; i < end; i++) {
			char character = text.charAt(i);
			int digit = character >= '0' && character <= '9' ? character - '0'
					: character >= 'a' && character <= 'f' ? character - 'a' + 10
					: character >= 'A' && character <= 'F' ? character - 'A' + 10
					: -1;
			if (digit < 0 || digit >= radix) {
				throw new NumberFormatException("invalid integer literal: " + text);
			}
			if (!longOverflow) {
				if (magnitude > limit || (magnitude == limit && digit > limitDigit)) {
					longOverflow = true;
				} else {
					magnitude = magnitude * radix + digit;
				}
			}
		}

		if (longOverflow) {
			// Never returns: preserves parseLong's exact message.
			Long.parseLong(text, start, end, radix);
		}
		long value = negative ? -magnitude : magnitude;

		if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
			throw new NumberFormatException("integer literal out of range: " + text);
		}

		return (int) value;
	}

	/**
	 * Parses a float literal as GLSL spells it, for const directive
	 * values: an optional sign, plain decimal digits with an optional
	 * fraction and exponent ({@code 0.5}, {@code .5}, {@code 5.},
	 * {@code 5e-1}), or the integer form a constructor converts
	 * ({@code vec2(1)}). {@link Float#parseFloat} alone also accepts
	 * Java-only spellings - an {@code f}/{@code d} suffix
	 * ({@code 0.5f}) and hex floats ({@code 0x1.0p-1}) - landing each
	 * as the canonical value instead of refusing like the other
	 * non-GLSL spellings {@link #parseGlslInt} refuses. Callers
	 * already log and drop a {@link NumberFormatException}, and judge
	 * finiteness and sign themselves.
	 */
	public static float parseGlslFloat(String text) {
		String digits = trimAscii(text);
		int i = 0;
		if (i < digits.length() && (digits.charAt(i) == '+' || digits.charAt(i) == '-')) {
			i++;
		}
		boolean mantissaDigits = false;
		while (i < digits.length() && digits.charAt(i) >= '0' && digits.charAt(i) <= '9') {
			i++;
			mantissaDigits = true;
		}
		if (i < digits.length() && digits.charAt(i) == '.') {
			i++;
			while (i < digits.length() && digits.charAt(i) >= '0' && digits.charAt(i) <= '9') {
				i++;
				mantissaDigits = true;
			}
		}
		if (!mantissaDigits) {
			throw new NumberFormatException("invalid float literal: " + text);
		}
		if (i < digits.length() && (digits.charAt(i) == 'e' || digits.charAt(i) == 'E')) {
			i++;
			if (i < digits.length() && (digits.charAt(i) == '+' || digits.charAt(i) == '-')) {
				i++;
			}
			boolean exponentDigits = false;
			while (i < digits.length() && digits.charAt(i) >= '0' && digits.charAt(i) <= '9') {
				i++;
				exponentDigits = true;
			}
			if (!exponentDigits) {
				throw new NumberFormatException("invalid float literal: " + text);
			}
		}
		if (i != digits.length()) {
			throw new NumberFormatException("invalid float literal: " + text);
		}
		return Float.parseFloat(digits);
	}

	private static boolean startsWithWhitespace(String text, int from, int to) {
		return from < to && isAsciiWhitespace(text.charAt(from));
	}

	// ASCII whitespace only: Character.isWhitespace also accepts em,
	// ideographic and other Unicode spaces plus FS-GS-RS-US controls,
	// and String.trim also strips those controls, so a directive
	// separated by one landed even though GLSL whitespace is ASCII
	// (space/tab/CR/LF/VT/FF). LS/PS/NEL stay line breaks above.
	private static boolean isAsciiWhitespace(char c) {
		return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '\u000B' || c == '\f';
	}

	// A value still edged by a Unicode space or FS-GS-RS-US control
	// after the ASCII trim was separated by one; refuse it instead
	// of minting a directive with a garbled value.
	private static boolean hasNonAsciiWhitespaceEdge(String text, int from, int to) {
		return from < to
				&& (Character.isWhitespace(text.charAt(from)) && !isAsciiWhitespace(text.charAt(from))
						|| Character.isWhitespace(text.charAt(to - 1))
								&& !isAsciiWhitespace(text.charAt(to - 1)));
	}

	private static String trimAscii(String text) {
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

	private static boolean isWord(String text, int from, int to) {
		if (from >= to) {
			return false;
		}

		// ASCII word characters only: Character.isDigit/isAlphabetic also
		// accept Unicode decimal digits and letters (Arabic-Indic,
		// fullwidth), which would mint a const directive key no GLSL
		// identifier can reference instead of refusing like other
		// invalid syntax.
		// Scan in place: toCharArray() copied the whole key on every
		// const-directive parse just to walk it once.
		for (int i = from; i < to; i++) {
			char character = text.charAt(i);
			boolean asciiWord = character >= '0' && character <= '9'
					|| character >= 'a' && character <= 'z'
					|| character >= 'A' && character <= 'Z'
					|| character == '_';
			if (!asciiWord) {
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

package org.soutalab.facet.shader.shaderpack;

import org.soutalab.facet.shader.shaderpack.option.values.OptionValues;

import java.util.Collection;
import java.util.Optional;

/**
 * Evaluates a {@code program.<dimension>/<name>.enabled} value against the pack's
 * option values. The value grammar is the one the yardstick packs write: a bare
 * boolean option name ({@code MOTION_BLUR}), the literals {@code true} / {@code
 * false}, negation and boolean composition ({@code FXAA && !RETRO_FILTER}), and
 * numeric comparisons over string options ({@code COLORED_LIGHTING == 0},
 * {@code SHADOW_QUALITY == -1}) with an option or a literal on either side of
 * the operator ({@code OPT_A == OPT_B}, {@code 0 < OPT}).
 * Parentheses group a sub-expression, and a parenthesised operand keeps
 * its numeric reading, so it can stand on either side of a comparison
 * ({@code (QUALITY) == 2}, {@code QUALITY == (2)}). The preprocessor
 * form {@code defined(NAME)} (or {@code defined NAME}) tests whether the pack
 * declares the option at all, whatever its value. A sign in front of an
 * option reference negates its numeric value ({@code -OPT}); a sign is an
 * operator, never part of an identifier. Option values resolve
 * through the declared defaults: an option the user never changed reads as the
 * value the pack declared for it. An identifier the option set does not define
 * evaluates to false: a gate can only be opened by an option the pack itself
 * declares, so an unresolved gate keeps its program off instead of running it
 * unconditionally. A malformed expression likewise evaluates to false,
 * negated or not: a missing operand or closing parenthesis never opens
 * the gate. Nesting past {@code MAX_NESTING_DEPTH} negations or
 * parentheses is malformed the same way, so a hostile gate cannot
 * overflow the stack out of pack load.
 */
public final class ProgramEnablement {

	private ProgramEnablement() {
	}

	public static boolean evaluate(String expression, OptionValues values) {
		if (expression == null) {
			return true;
		}
		// Scan the ASCII-trimmed bounds in place instead of copying
		// the trimmed gate out of the expression: the parser already
		// skips ASCII whitespace before every token and at the end,
		// so it reads the expression as written. A control or
		// Unicode pad is not ASCII whitespace, stays inside the
		// bounds, and keeps the gate malformed exactly as before.
		int start = 0;
		int end = expression.length();
		while (start < end && isAsciiWhitespace(expression.charAt(start))) {
			start++;
		}
		while (end > start && isAsciiWhitespace(expression.charAt(end - 1))) {
			end--;
		}
		if (start == end || equalsAsciiIgnoreCase("true", expression, start, end)) {
			return true;
		}
		if (equalsAsciiIgnoreCase("false", expression, start, end)) {
			return false;
		}
		Parser parser = new Parser(expression, values);
		boolean result = parser.parseOr().truthy();
		return !parser.malformed && result && parser.atEnd();
	}

	/**
	 * Whether {@code qualifiedProgramName} is in the pack's disabled set.
	 * Entries keep the spelling the pack wrote them in — folder-qualified
	 * ({@code world0/composite}) or bare ({@code composite}) — while a
	 * consumer asks about one concrete program, so both spellings match: a
	 * bare entry disables the program in every dimension folder, and a
	 * qualified entry disables only its own folder's program, which the
	 * caller names by passing that folder's qualified name.
	 */
	public static boolean isDisabled(Collection<String> disabledPrograms, String qualifiedProgramName) {
		if (qualifiedProgramName == null || disabledPrograms.isEmpty()) {
			return false;
		}
		if (disabledPrograms.contains(qualifiedProgramName)) {
			return true;
		}
		int slash = qualifiedProgramName.lastIndexOf('/');
		return slash >= 0 && disabledPrograms.contains(qualifiedProgramName.substring(slash + 1));
	}

	// The literals are ASCII and recognised in any ASCII case (TRUE
	// means the boolean), but String.equalsIgnoreCase also folds
	// Unicode case: a long-s spelling of false landed as the literal
	// and read as numeric 0 in comparisons, opening a gate an
	// undeclared identifier would keep closed. Match ASCII only.
	private static boolean equalsAsciiIgnoreCase(String expected, String actual) {
		return equalsAsciiIgnoreCase(expected, actual, 0, actual.length());
	}

	private static boolean equalsAsciiIgnoreCase(String expected, String actual, int start, int end) {
		if (end - start != expected.length()) {
			return false;
		}
		for (int i = 0; i < expected.length(); i++) {
			char e = expected.charAt(i);
			char a = actual.charAt(start + i);
			if (a >= 'A' && a <= 'Z') {
				a = (char) (a + ('a' - 'A'));
			}
			if (a != e) {
				return false;
			}
		}
		return true;
	}

	// The gate grammar separates on ASCII whitespace only: a Unicode
	// space or an FS-GS-RS-US control is not a separator, so a gate
	// written with one is malformed and keeps its program off instead
	// of opening on a spelling no properties file can mean.
	private static boolean isAsciiWhitespace(char c) {
		return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == 0x0b || c == '\f';
	}

	private static String asciiTrim(String text) {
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

	private static final class Parser {
		// Generous against real gates, mirroring the custom-uniform
		// expression cap: past this, nesting is malformed, not a reason
		// to recurse until the stack overflows out of pack load.
		private static final int MAX_NESTING_DEPTH = 256;

		private final String input;
		private final OptionValues values;
		private int pos;
		private int depth;
		// Set when an operand or closing parenthesis is missing, or the
		// nesting cap is exceeded. The parse still returns a synthetic
		// false operand so it can run to the end, but a negation must
		// not turn that false into an open gate.
		private boolean malformed;

		Parser(String input, OptionValues values) {
			this.input = input;
			this.values = values;
		}

		boolean atEnd() {
			skipWhitespace();
			return pos >= input.length();
		}

		Operand parseOr() {
			Operand result = parseAnd();
			while (true) {
				skipWhitespace();
				if (input.startsWith("||", pos)) {
					pos += 2;
					// The right side is always parsed, so the whole gate is
					// consumed even when the left side already decides it.
					result = Operand.ofBoolean(parseAnd().truthy() || result.truthy());
				} else {
					return result;
				}
			}
		}

		Operand parseAnd() {
			Operand result = parseUnary();
			while (true) {
				skipWhitespace();
				if (input.startsWith("&&", pos)) {
					pos += 2;
					result = Operand.ofBoolean(parseUnary().truthy() && result.truthy());
				} else {
					return result;
				}
			}
		}

		Operand parseUnary() {
			skipWhitespace();
			if (pos < input.length() && input.charAt(pos) == '!'
					&& !input.startsWith("!=", pos)) {
				if (depth >= MAX_NESTING_DEPTH) {
					malformed = true;
					return Operand.ofBoolean(false);
				}
				pos++;
				depth++;
				try {
					return Operand.ofBoolean(!parseUnary().truthy());
				} finally {
					depth--;
				}
			}
			return parseComparison();
		}

		Operand parseComparison() {
			Operand lhs = parseOperand();
			if (lhs == null) {
				malformed = true;
				return new Operand(null, false);
			}
			skipWhitespace();
			String operator = parseOperator();
			if (operator == null) {
				// A bare operand is the whole gate: nonzero / true is on.
				return lhs;
			}
			Operand rhs = parseOperand();
			if (rhs == null) {
				malformed = true;
				return new Operand(null, false);
			}
			return Operand.ofBoolean(lhs.compare(operator, rhs));
		}

		/**
		 * A parenthesised sub-expression as an operand. A lone operand
		 * inside the parentheses keeps its numeric value, so
		 * {@code (QUALITY) == 2} compares the option; a comparison or a
		 * boolean composition inside reads as 1 / 0, so
		 * {@code (QUALITY == 2) == true} compares its result. Returning
		 * only the inner truthiness here used to strand a following
		 * operator, fail the end-of-input check, and keep the program
		 * off for every option value.
		 */
		private Operand parseParenthesised() {
			if (depth >= MAX_NESTING_DEPTH) {
				malformed = true;
				return new Operand(null, false);
			}
			pos++;
			depth++;
			try {
				Operand inner = parseOr();
				skipWhitespace();
				if (pos < input.length() && input.charAt(pos) == ')') {
					pos++;
				} else {
					malformed = true;
				}
				return inner;
			} finally {
				depth--;
			}
		}

		/**
		 * One side of a comparison, or the whole gate when no operator
		 * follows: a numeric literal, the literals {@code true} / {@code
		 * false}, or an option name. An option contributes its numeric value
		 * (null when the option is undefined or its value is not numeric)
		 * and its boolean reading for the bare form.
		 */
		private record Operand(Double numeric, boolean truthy) {
			static Operand ofBoolean(boolean value) {
				return new Operand(value ? 1.0 : 0.0, value);
			}

			boolean compare(String operator, Operand other) {
				if (numeric == null || other.numeric == null) {
					// An operand with no numeric value equals nothing: only != holds.
					return "!=".equals(operator);
				}
				double lhs = numeric;
				double rhs = other.numeric;
				return switch (operator) {
					case "==" -> lhs == rhs;
					case "!=" -> lhs != rhs;
					case "<" -> lhs < rhs;
					case "<=" -> lhs <= rhs;
					case ">" -> lhs > rhs;
					case ">=" -> lhs >= rhs;
					default -> false;
				};
			}
		}

		private Operand parseOperand() {
			skipWhitespace();
			if (pos >= input.length()) {
				return null;
			}
			char first = input.charAt(pos);
			if (first == '(') {
				return parseParenthesised();
			}
			if ((first == '-' || first == '+') && pos + 1 < input.length()
					&& input.charAt(pos + 1) == '(') {
				boolean negate = first == '-';
				pos++;
				Operand operand = parseParenthesised();
				if (!negate || operand.numeric() == null) {
					return operand;
				}
				double negated = -operand.numeric();
				return new Operand(negated, negated != 0.0);
			}
			boolean startsNumber = isAsciiDigit(first)
					|| (first == '.' && pos + 1 < input.length() && isAsciiDigit(input.charAt(pos + 1)))
					|| ((first == '-' || first == '+') && pos + 1 < input.length()
							&& (isAsciiDigit(input.charAt(pos + 1))
									|| (input.charAt(pos + 1) == '.' && pos + 2 < input.length()
											&& isAsciiDigit(input.charAt(pos + 2)))));
			if (startsNumber) {
				Double literal = parseNumber();
				return literal == null ? null : new Operand(literal, literal != 0.0);
			}
			if ((first == '-' || first == '+') && pos + 1 < input.length()
					&& (isAsciiLetter(input.charAt(pos + 1)) || input.charAt(pos + 1) == '_')) {
				// A signed option reference: -OPT negates the option's numeric
				// value. The sign is an operator, never part of the name —
				// scanning it into the identifier would look up an option
				// called "-OPT" that no pack declares and read the gate as off.
				boolean negate = first == '-';
				pos++;
				Operand operand = parseIdentifierOperand();
				if (operand == null || !negate || operand.numeric() == null) {
					return operand;
				}
				double negated = -operand.numeric();
				return new Operand(negated, negated != 0.0);
			}
			return parseIdentifierOperand();
		}

		private Operand parseIdentifierOperand() {
			String identifier = parseIdentifier();
			if (identifier == null) {
				return null;
			}
			if (equalsAsciiIgnoreCase("true", identifier)) {
				return new Operand(1.0, true);
			}
			if (equalsAsciiIgnoreCase("false", identifier)) {
				return new Operand(0.0, false);
			}
			if ("defined".equals(identifier)) {
				return parseDefinedOperand();
			}
			return new Operand(numericValue(identifier), booleanValue(identifier));
		}

		/**
		 * {@code defined(NAME)} / {@code defined NAME}: the gate a pack writes
		 * when a pass exists only for packs that declare an option at all,
		 * whatever its value. "Declared" mirrors the preprocessor: the
		 * option set knows the name, or a value was supplied for it.
		 */
		private Operand parseDefinedOperand() {
			skipWhitespace();
			String target;
			if (pos < input.length() && input.charAt(pos) == '(') {
				pos++;
				target = parseIdentifier();
				skipWhitespace();
				if (pos >= input.length() || input.charAt(pos) != ')') {
					return null;
				}
				pos++;
			} else {
				target = parseIdentifier();
			}
			if (target == null) {
				return null;
			}
			boolean defined = isDefined(target);
			return new Operand(defined ? 1.0 : 0.0, defined);
		}

		private boolean isDefined(String name) {
			return values.getOptionSet().getBooleanOptions().containsKey(name)
					|| values.getOptionSet().getStringOptions().containsKey(name)
					|| values.getBooleanValue(name) != OptionalBoolean.DEFAULT
					|| values.getStringValue(name).isPresent();
		}

		private boolean booleanValue(String name) {
			if (equalsAsciiIgnoreCase("true", name)) {
				return true;
			}
			if (equalsAsciiIgnoreCase("false", name)) {
				return false;
			}
			OptionalBoolean bool = values.getBooleanValue(name);
			if (bool == OptionalBoolean.TRUE) {
				return true;
			}
			if (bool == OptionalBoolean.FALSE) {
				return false;
			}
			if (values.getOptionSet().getBooleanOptions().containsKey(name)) {
				return values.getBooleanValueOrDefault(name);
			}
			Double numeric = numericValue(name);
			return numeric != null && numeric != 0.0;
		}

		private Double numericValue(String name) {
			Optional<String> string = values.getStringValue(name);
			if (string.isEmpty()
					&& values.getOptionSet().getStringOptions().containsKey(name)) {
				// The changed-value maps hold only deviations: an option at
				// its declared default is absent from them by construction,
				// so the declared default is the value to read.
				string = Optional.of(values.getStringValueOrDefault(name));
			}
			if (string.isPresent()) {
				try {
					String value = asciiTrim(string.get());
					// parseDouble trims controls itself, so a value still
					// padded after the ASCII trim is not a number here.
					if (value.isEmpty() || value.charAt(0) <= ' '
							|| value.charAt(value.length() - 1) <= ' '
							|| !isDecimalSpelling(value)) {
						return null;
					}
					double parsed = Double.parseDouble(value);
					// A non-finite option value (NaN, Infinity, or an
					// overflowing literal such as 1e999) is not a number
					// a gate can compare: NaN read as truthy bare and
					// Infinity opened every comparison it stood in.
					// It reads as no numeric value, like a non-numeric
					// string, so the gate stays closed.
					return Double.isFinite(parsed) ? parsed : null;
				} catch (NumberFormatException ignored) {
					return null;
				}
			}
			OptionalBoolean bool = values.getBooleanValue(name);
			if (bool == OptionalBoolean.TRUE) {
				return 1.0;
			}
			if (bool == OptionalBoolean.FALSE) {
				return 0.0;
			}
			if (values.getOptionSet().getBooleanOptions().containsKey(name)) {
				return values.getBooleanValueOrDefault(name) ? 1.0 : 0.0;
			}
			return null;
		}

		// Option values write plain decimal, the same spelling the
		// gate's own literals take (optional sign, fraction or
		// leading-dot fraction, exponent, f/F suffix). Bare
		// parseDouble also accepts the Java-only hex float
		// (0x1.8p1) and d/D double suffix (1.0d) as canonical, so
		// each opened the gate on a spelling no pack option writes
		// instead of reading as no numeric value.
		private static boolean isDecimalSpelling(String value) {
			int i = 0;
			int n = value.length();
			if (i < n && (value.charAt(i) == '+' || value.charAt(i) == '-')) {
				i++;
			}
			boolean digits = false;
			while (i < n && value.charAt(i) >= '0' && value.charAt(i) <= '9') {
				i++;
				digits = true;
			}
			if (i < n && value.charAt(i) == '.') {
				i++;
				while (i < n && value.charAt(i) >= '0' && value.charAt(i) <= '9') {
					i++;
					digits = true;
				}
			}
			if (!digits) {
				return false;
			}
			if (i < n && (value.charAt(i) == 'e' || value.charAt(i) == 'E')) {
				i++;
				if (i < n && (value.charAt(i) == '+' || value.charAt(i) == '-')) {
					i++;
				}
				boolean exponentDigits = false;
				while (i < n && value.charAt(i) >= '0' && value.charAt(i) <= '9') {
					i++;
					exponentDigits = true;
				}
				if (!exponentDigits) {
					return false;
				}
			}
			if (i < n && (value.charAt(i) == 'f' || value.charAt(i) == 'F')) {
				i++;
			}
			return i == n;
		}

		private String parseIdentifier() {
			skipWhitespace();
			int start = pos;
			while (pos < input.length()) {
				char c = input.charAt(pos);
				if (isNameCharacter(c)) {
					pos++;
				} else {
					break;
				}
			}
			if (pos == start) {
				return null;
			}
			String identifier = input.substring(start, pos);
			// A leading digit means this was a number, not an identifier.
			if (isAsciiDigit(identifier.charAt(0))) {
				pos = start;
				return null;
			}
			return identifier;
		}

		private String parseOperator() {
			for (String operator : new String[]{"==", "!=", "<=", ">=", "<", ">"}) {
				if (input.startsWith(operator, pos)) {
					pos += operator.length();
					return operator;
				}
			}
			return null;
		}

		private Double parseNumber() {
			skipWhitespace();
			int start = pos;
			if (pos < input.length() && (input.charAt(pos) == '-' || input.charAt(pos) == '+')) {
				pos++;
			}
			boolean digits = false;
			while (pos < input.length()
					&& (isAsciiDigit(input.charAt(pos)) || input.charAt(pos) == '.')) {
				digits = digits || isAsciiDigit(input.charAt(pos));
				pos++;
			}
			if (!digits) {
				pos = start;
				return null;
			}
			// GLSL spells float literals with an exponent (1e2, 1.5E-3) and an f/F suffix (1.0f).
			// The scan stopped at the e or f, stranding it, so the gate failed to parse. The exponent
			// is taken only when digits follow it and the suffix only when no name character does,
			// so a literal followed by a name is still left as it was.
			int end = pos;
			if (end < input.length() && (input.charAt(end) == 'e' || input.charAt(end) == 'E')) {
				int p = end + 1;
				if (p < input.length() && (input.charAt(p) == '-' || input.charAt(p) == '+')) {
					p++;
				}
				if (p < input.length() && isAsciiDigit(input.charAt(p))) {
					while (p < input.length() && isAsciiDigit(input.charAt(p))) {
						p++;
					}
					end = p;
				}
			}
			int numberEnd = end;
			if (end < input.length() && (input.charAt(end) == 'f' || input.charAt(end) == 'F')
					&& (end + 1 >= input.length() || !isNameCharacter(input.charAt(end + 1)))) {
				end++;
			}
			try {
				double value = Double.parseDouble(input.substring(start, numberEnd));
				if (!Double.isFinite(value)) {
					// An overflowing literal (1e999) is Infinity, which
					// read as a truthy bare gate and won every
					// comparison: malformed, like a missing operand,
					// so it never opens the gate.
					pos = start;
					return null;
				}
				pos = end;
				return value;
			} catch (NumberFormatException e) {
				pos = start;
				return null;
			}
		}

		// Gate identifiers and numeric literals are ASCII: the
		// Character.isLetter/isDigit checks also accept Unicode
		// letters and decimal digits, so a name with one glued on
		// (MOTION_BLUR\u00e9) scanned as one longer undeclared
		// identifier, and !MOTION_BLUR\u00e9, MOTION_BLUR\u00e9 != true
		// and !defined(MOTION_BLUR\u00e9) opened the gate. With ASCII
		// scans the glued character is trailing garbage: malformed,
		// so the program stays off, like a Unicode space in the gate.
		private static boolean isAsciiDigit(char c) {
			return c >= '0' && c <= '9';
		}

		private static boolean isAsciiLetter(char c) {
			return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
		}

		private static boolean isNameCharacter(char c) {
			return isAsciiLetter(c) || isAsciiDigit(c) || c == '_' || c == '.';
		}

		private void skipWhitespace() {
			while (pos < input.length() && isAsciiWhitespace(input.charAt(pos))) {
				pos++;
			}
		}
	}
}

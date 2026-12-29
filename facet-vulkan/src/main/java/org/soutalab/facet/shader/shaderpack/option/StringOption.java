package org.soutalab.facet.shader.shaderpack.option;

import com.google.common.collect.ImmutableList;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

public class StringOption extends BaseOption {
	private final String defaultValue;
	private final ImmutableList<String> allowedValues;

	private StringOption(OptionType type, String name, String defaultValue) {
		super(type, name, null);

		this.defaultValue = Objects.requireNonNull(defaultValue, "defaultValue");
		this.allowedValues = ImmutableList.of(defaultValue);
	}

	private StringOption(OptionType type, String name, String comment, String defaultValue, ImmutableList<String> allowedValues) {
		super(type, name, comment);

		this.defaultValue = Objects.requireNonNull(defaultValue, "defaultValue");
		this.allowedValues = allowedValues;
	}

	@Nullable
	public static StringOption create(OptionType type, String name, String comment, String defaultValue) {
		// Refuse the frozen entry's identity and default by name before
		// the allowed-values check: a null type, name or default used to
		// be silently read as "missing allowed values list" (the null
		// return below) whenever the comment had no bracket, while the
		// same call with a bracket died in the constructor or on
		// defaultValue.equals, unnamed for the default - whether a
		// missing identity/default was an error depended on the comment
		// shape. The parser only hands over a non-null name and value,
		// so this only fires on direct construction. A null comment
		// with genuine inputs still returns null as before.
		Objects.requireNonNull(type, "type");
		Objects.requireNonNull(name, "name");
		Objects.requireNonNull(defaultValue, "defaultValue");

		if (comment == null) {
			return null;
		}

		int openingBracket = comment.indexOf('[');

		if (openingBracket == -1) {
			return null;
		}

		int closingBracket = comment.indexOf(']', openingBracket);

		if (closingBracket == -1) {
			return null;
		}

		// Split on whitespace runs and drop empties: a leading or doubled
		// space in the bracket must not insert an empty allowed value the
		// menu can cycle to (or shift the slider-range tokens). Scanned
		// in place: split-on-\s+-and-drop-empties is exactly the maximal
		// non-whitespace runs, and isAsciiWhitespace below is the same
		// ASCII set \s uses, so no bracket copy, regex compile or stream
		// per option at pack load.
		String[] allowedValues = bracketValues(comment, openingBracket + 1, closingBracket);
		String trimmedComment = trimmedCommentWithoutBracket(comment, openingBracket, closingBracket);
		boolean allowedValuesContainsDefaultValue = false;

		for (String value : allowedValues) {
			if (defaultValue.equals(value)) {
				allowedValuesContainsDefaultValue = true;
				break;
			}
		}

		ImmutableList.Builder<String> builder = ImmutableList.builder();

		// A repeated bracket value traps menu cycling, which advances via
		// indexOf(current): [1 1 2] cycles 1 -> 1 forever and 2 is
		// unreachable. Dedupe preserving first-seen order - except a valid
		// slider bracket [min max step], which can legitimately repeat a
		// token ([1 3 1]) and whose three tokens sliderRange() reads back.
		if (isSliderBracket(allowedValues)) {
			builder.add(allowedValues);
		} else {
			// Plain loop instead of a stream distinct per string option
			// at pack load; first-seen order is the menu order.
			java.util.HashSet<String> seen = new java.util.HashSet<>();
			for (String value : allowedValues) {
				if (seen.add(value)) {
					builder.add(value);
				}
			}
		}

		if (!allowedValuesContainsDefaultValue) {
			builder.add(defaultValue);
		}

		return new StringOption(type, name, trimmedComment, defaultValue, builder.build());
	}

	private static String[] bracketValues(String comment, int start, int end) {
		java.util.ArrayList<String> values = new java.util.ArrayList<>();
		int i = start;
		while (i < end) {
			while (i < end && isAsciiWhitespace(comment.charAt(i))) {
				i++;
			}
			int valueStart = i;
			while (i < end && !isAsciiWhitespace(comment.charAt(i))) {
				i++;
			}
			if (valueStart < i) {
				values.add(comment.substring(valueStart, i));
			}
		}
		return values.toArray(String[]::new);
	}

	// The retained comment is the text outside the bracket, ASCII-trimmed.
	// Shaderpack whitespace is ASCII: String.trim also strips the
	// FS-GS-RS-US controls and every other control at or below space,
	// so a comment padded with one landed as the canonical
	// description even though the bracket split and the slider-token
	// guard in this file leave such a pad in place (an em-space pad
	// already stays). Strip space/tab/CR/LF/VT/FF only; control
	// padding stays in the comment text. Scanned in place over the
	// two sides of the bracket: the old reading cut both sides out,
	// concatenated them, then copied the result again to trim it, for
	// every string option at pack load. The common one-sided comment
	// now costs the single retained substring; text on both sides is
	// joined once, interior padding at the bracket seam included.
	private static String trimmedCommentWithoutBracket(String comment, int openingBracket, int closingBracket) {
		int prefixStart = 0;
		while (prefixStart < openingBracket && isAsciiWhitespace(comment.charAt(prefixStart))) {
			prefixStart++;
		}
		int suffixStart = closingBracket + 1;
		int suffixEnd = comment.length();
		while (suffixEnd > suffixStart && isAsciiWhitespace(comment.charAt(suffixEnd - 1))) {
			suffixEnd--;
		}
		boolean prefixHasText = prefixStart < openingBracket;
		// suffixEnd only stops past a non-whitespace char, so a
		// non-empty suffix range is exactly suffix text.
		boolean suffixHasText = suffixEnd > suffixStart;
		if (!prefixHasText && !suffixHasText) {
			return "";
		}
		if (!suffixHasText) {
			int prefixEnd = openingBracket;
			while (prefixEnd > prefixStart && isAsciiWhitespace(comment.charAt(prefixEnd - 1))) {
				prefixEnd--;
			}
			return comment.substring(prefixStart, prefixEnd);
		}
		if (!prefixHasText) {
			while (suffixStart < suffixEnd && isAsciiWhitespace(comment.charAt(suffixStart))) {
				suffixStart++;
			}
			return comment.substring(suffixStart, suffixEnd);
		}
		return new StringBuilder((openingBracket - prefixStart) + (suffixEnd - closingBracket - 1))
				.append(comment, prefixStart, openingBracket)
				.append(comment, closingBracket + 1, suffixEnd)
				.toString();
	}


	private static boolean isAsciiWhitespace(char c) {
		return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == 0x0b || c == '\f';
	}

	/**
	 * Parse a slider bracket token. {@code Double.parseDouble} trims
	 * every control at or below space itself, so a control pad the
	 * bracket's ASCII {@code \s+} split left attached to a token
	 * (an FS-padded {@code [0 10 1]}) landed as the canonical range even
	 * though shaderpack whitespace is ASCII; an em-space pad already
	 * refused. A token whose edges carry a control or Unicode pad is
	 * not a slider token. Bare {@code Double.parseDouble} also accepts
	 * the Java-only hex float ({@code 0x1p3} = 8) and {@code f}/{@code F}/
	 * {@code d}/{@code D} suffixes ({@code 1.0f}) as canonical, so a
	 * bracket no pack writes as a slider range read as one instead of
	 * staying a plain value list like other garbled tokens. Only a
	 * plain decimal spelling (optional sign, ASCII digits with an
	 * optional fraction or leading-dot fraction, optional exponent)
	 * is a slider token.
	 */
	private static double parseSliderToken(String token) {
		if (token.isEmpty()
				|| token.charAt(0) <= ' '
				|| token.charAt(token.length() - 1) <= ' '
				|| Character.isWhitespace(token.charAt(0))
				|| Character.isWhitespace(token.charAt(token.length() - 1))
				|| !isDecimalSpelling(token)) {
			throw new NumberFormatException("not a slider token: " + token);
		}
		return Double.parseDouble(token);
	}

	private static boolean isDecimalSpelling(String token) {
		int i = 0;
		int n = token.length();

		if (i < n && (token.charAt(i) == '+' || token.charAt(i) == '-')) {
			i++;
		}

		boolean digits = false;

		while (i < n && token.charAt(i) >= '0' && token.charAt(i) <= '9') {
			i++;
			digits = true;
		}

		if (i < n && token.charAt(i) == '.') {
			i++;

			while (i < n && token.charAt(i) >= '0' && token.charAt(i) <= '9') {
				i++;
				digits = true;
			}
		}

		if (!digits) {
			return false;
		}

		if (i < n && (token.charAt(i) == 'e' || token.charAt(i) == 'E')) {
			i++;

			if (i < n && (token.charAt(i) == '+' || token.charAt(i) == '-')) {
				i++;
			}

			boolean exponentDigits = false;

			while (i < n && token.charAt(i) >= '0' && token.charAt(i) <= '9') {
				i++;
				exponentDigits = true;
			}

			if (!exponentDigits) {
				return false;
			}
		}

		return i == n;
	}

	/** Whether the bracket tokens are a valid {@code [min max step]} slider range. */
	private static boolean isSliderBracket(String[] tokens) {
		if (tokens.length != 3) {
			return false;
		}

		try {
			double min = parseSliderToken(tokens[0]);
			double max = parseSliderToken(tokens[1]);
			double step = parseSliderToken(tokens[2]);

			return min < max && step > 0 && step <= max - min && (max - min) / step <= 100_000;
		} catch (NumberFormatException notNumeric) {
			return false;
		}
	}

	@NotNull
	public String getDefaultValue() {
		return defaultValue;
	}

	@NotNull
	public ImmutableList<String> getAllowedValues() {
		return allowedValues;
	}

	/**
	 * The numeric range this option is a slider over, if its bracket declares one.
	 *
	 * <p>An option listed in {@code sliders=} in shaders.properties declares its
	 * range in the comment bracket as {@code [min max step]} instead of a list of
	 * allowed values. {@link #create} cannot tell the two forms apart, so the
	 * bracket lands in the allowed values either way (with the default appended
	 * when it is not one of the three tokens, which for a range it usually is
	 * not). This reads the range back out of that shape; it is only meaningful
	 * for options the properties file actually lists as sliders, which is what
	 * the menu element's {@code slider} flag records.
	 */
	public java.util.Optional<SliderRange> sliderRange() {
		java.util.List<String> tokens = allowedValues;

		if (tokens.size() == 4 && tokens.get(3).equals(defaultValue)) {
			// The default was appended to the three bracket tokens.
			tokens = tokens.subList(0, 3);
		}

		if (tokens.size() != 3) {
			return java.util.Optional.empty();
		}

		try {
			double min = parseSliderToken(tokens.get(0));
			double max = parseSliderToken(tokens.get(1));
			double step = parseSliderToken(tokens.get(2));

			if (!(min < max) || !(step > 0) || step > max - min || (max - min) / step > 100_000) {
				return java.util.Optional.empty();
			}

			// Precision from the tokens' numeric scale, not dot position:
			// a scientific-notation bracket [0 1e-1 1e-2] has no dot, so
			// counting dot digits gave decimals 0 and format() rounded
			// every 0.01 step back to "0" - the slider could never move.
			// Plain spellings keep their dot-digit count, so existing
			// brackets format exactly as before.
			int decimals = 0;
			boolean decimal = false;

			for (String token : tokens) {
				int packed = sliderTokenScale(token);
				decimals = Math.max(decimals, Math.max(packed, 0));
				decimal |= packed != 0;
			}

			return java.util.Optional.of(new SliderRange(min, max, step, decimals, decimal));
		} catch (NumberFormatException notNumeric) {
			return java.util.Optional.empty();
		}
	}

	/**
	 * One slider token's decimal scale, scanned in place (#1822):
	 * {@code sliderRange()} built a {@code BigDecimal} and stripped its
	 * trailing zeros per token just to read that scale back. The tokens
	 * reaching here already passed {@code parseSliderToken}, so each is
	 * a plain decimal spelling and its scale is arithmetic on the
	 * spelling: fraction digits minus exponent, less the mantissa's
	 * trailing zeros, floored at zero - exactly
	 * {@code max(0, new BigDecimal(token).stripTrailingZeros().scale())},
	 * with a plain (non-exponent) fraction keeping its full dot-digit
	 * count as before. A zero mantissa scales to zero however it is
	 * spelled. An exponent so large the scale leaves {@code int} range
	 * is where {@code BigDecimal} refused the token and the old code
	 * fell back to dot digits (counting the exponent text after the
	 * dot, as it did); that fallback is kept whole. The one
	 * {@code stripTrailingZeros} overflow past the negative end still
	 * throws {@code ArithmeticException}, as it did - the range checks
	 * above refuse such a token as infinite before it can get here.
	 *
	 * <p>Packed return: a positive value is the scale; {@code -1} is
	 * scale zero on a token spelled with a dot; {@code 0} is scale
	 * zero with no dot. Either non-zero form marks the bracket decimal,
	 * as the old {@code dot >= 0 || scale > 0} did.
	 */
	private static int sliderTokenScale(String token) {
		int i = 0;
		int n = token.length();
		if (i < n && (token.charAt(i) == '+' || token.charAt(i) == '-')) {
			i++;
		}
		int fractionDigits = 0;
		int trailingZeros = 0;
		boolean nonZero = false;
		boolean dot = false;
		boolean exponent = false;
		for (; i < n; i++) {
			char c = token.charAt(i);
			if (c == '.') {
				dot = true;
				continue;
			}
			if (c == 'e' || c == 'E') {
				exponent = true;
				i++;
				break;
			}
			if (dot) {
				fractionDigits++;
			}
			if (c == '0') {
				if (nonZero) {
					trailingZeros++;
				}
			} else {
				nonZero = true;
				trailingZeros = 0;
			}
		}
		long exponentValue = 0;
		if (i < n) {
			boolean exponentNegative = false;
			if (token.charAt(i) == '+' || token.charAt(i) == '-') {
				exponentNegative = token.charAt(i) == '-';
				i++;
			}
			for (; i < n; i++) {
				exponentValue = exponentValue * 10 + (token.charAt(i) - '0');
				if (exponentValue > 4_000_000_000L) {
					exponentValue = 4_000_000_001L;
				}
			}
			if (exponentNegative) {
				exponentValue = -exponentValue;
			}
		}
		long rawScale = (long) fractionDigits - exponentValue;
		int scale;
		if (rawScale > Integer.MAX_VALUE || rawScale < Integer.MIN_VALUE) {
			int dotIndex = token.indexOf('.');
			scale = dotIndex >= 0 ? token.length() - dotIndex - 1 : 0;
		} else {
			if (rawScale - trailingZeros < Integer.MIN_VALUE) {
				throw new ArithmeticException("Overflow");
			}
			long stripped = nonZero ? rawScale - trailingZeros : 0;
			scale = stripped <= 0 ? 0 : (int) stripped;
			if (dot && !exponent) {
				scale = Math.max(scale, fractionDigits);
			}
		}
		return scale > 0 ? scale : (dot ? -1 : 0);
	}

	/**
	 * A slider's value domain: every {@code min + k * step} up to {@code max}.
	 * Values are spelled the way packs spell them - fixed to the bracket's own
	 * precision, with at least one decimal digit when the bracket used decimals.
	 */
	public record SliderRange(double min, double max, double step, int decimals, boolean decimal) {

		public SliderRange {
			// sliderRange() only ever builds a range its bracket checks
			// already passed (finite plain-decimal tokens, min < max, a
			// positive step no wider than the range, at most 100_000
			// steps, decimals counted from the tokens), but the record
			// itself froze anything: a directly built range with a NaN
			// bound, an inverted span or a non-positive step only
			// surfaced later as a stuck or unnamed slider step. Refuse
			// by name where the range freezes, mirroring those checks.
			if (!Double.isFinite(min) || !Double.isFinite(max) || !Double.isFinite(step)) {
				throw new IllegalArgumentException(
						"slider range bounds and step must be finite: min=" + min
								+ " max=" + max + " step=" + step);
			}
			if (!(min < max)) {
				throw new IllegalArgumentException(
						"slider range min must be below max: min=" + min + " max=" + max);
			}
			if (!(step > 0) || step > max - min || (max - min) / step > 100_000) {
				throw new IllegalArgumentException(
						"slider range step must be positive, no wider than the range,"
								+ " and at most 100000 steps across it: min=" + min
								+ " max=" + max + " step=" + step);
			}
			if (decimals < 0) {
				throw new IllegalArgumentException(
						"slider range decimals must not be negative: " + decimals);
			}
		}

		/**
		 * The current value as a number, or the minimum when it is not a
		 * plain decimal spelling. Bare {@code Double.parseDouble} also
		 * accepts the Java-only hex float ({@code 0x1p1} = 2), {@code f}/
		 * {@code F}/{@code d}/{@code D} suffixes ({@code 1.0f}), the
		 * {@code Infinity}/{@code NaN} words and space/control padding as
		 * canonical, so a garbled current value stepped from that number
		 * instead of being treated as the minimum like other unparseable
		 * values. Only a plain decimal spelling (the slider bracket
		 * grammar) is a current value.
		 */
		private double currentOrMin(String currentValue) {
			if (currentValue == null || !isDecimalSpelling(currentValue)) {
				return min;
			}

			try {
				return Double.parseDouble(currentValue);
			} catch (NumberFormatException notNumeric) {
				return min;
			}
		}

		/** The value one step above {@code currentValue}, wrapping back to the minimum past the maximum. */
		public String nextValue(String currentValue) {
			double current;

			current = currentOrMin(currentValue);

			long steps = Math.round((current - min) / step);
			double next = min + (steps + 1) * step;

			if (next > max + 1e-9 || next < min) {
				next = min;
			}

			return format(next);
		}

		/**
		 * The value one step below {@code currentValue}, wrapping back to the maximum
		 * below the minimum - the mirror of {@link #nextValue}, so right-clicking a
		 * slider row steps down the same cycle left-click steps up. An unparseable
		 * current value is treated as the minimum (as in {@code nextValue}), so
		 * stepping down from it wraps to the maximum; a current value above the
		 * maximum steps down onto the maximum, never past it.
		 */
		public String prevValue(String currentValue) {
			double current;

			current = currentOrMin(currentValue);

			long steps = Math.round((current - min) / step);
			double prev = min + (steps - 1) * step;

			if (prev < min - 1e-9) {
				prev = max;
			} else if (prev > max) {
				prev = max;
			}

			return format(prev);
		}

		public String format(double value) {
			String text = java.math.BigDecimal.valueOf(value)
					.setScale(decimals, java.math.RoundingMode.HALF_UP)
					.toPlainString();

			if (decimals > 0) {
				// Trim trailing zeros, but keep the spelling style of the bracket:
				// one decimal digit remains when the bracket used decimals at all.
				int dot = text.indexOf('.');
				int end = text.length();

				while (end > dot + (decimal ? 2 : 1) && text.charAt(end - 1) == '0') {
					end--;
				}

				if (text.charAt(end - 1) == '.') {
					end--;
				}

				text = text.substring(0, end);
			}

			return text;
		}
	}
}

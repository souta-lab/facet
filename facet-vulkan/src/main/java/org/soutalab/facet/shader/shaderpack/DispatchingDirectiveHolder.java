package org.soutalab.facet.shader.shaderpack;

import org.soutalab.facet.shader.ShaderLogger;
import org.soutalab.facet.shader.ShaderLogger;
import org.joml.Vector2f;
import org.joml.Vector3i;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

public class DispatchingDirectiveHolder implements DirectiveHolder {
	private final Map<String, BooleanConsumer> booleanConstVariables;
	private final Map<String, Consumer<String>> stringConstVariables;
	private final Map<String, IntConsumer> intConstVariables;
	private final Map<String, FloatConsumer> floatConstVariables;
	private final Map<String, Consumer<Vector2f>> vec2ConstVariables;
	private final Map<String, Consumer<Vector3i>> ivec3ConstVariables;
	private final Map<String, Consumer<Vector4f>> vec4ConstVariables;
	private final Map<String, Runnable> uniformVariables;
	private final Map<String, Consumer<String>> stringCommentVariables;
	private final Map<String, IntConsumer> intCommentVariables;
	private final Map<String, FloatConsumer> floatCommentVariables;
	// Comment-directive keys whose malformed value already logged its one
	// rejection: every program source is fed through this one holder, so
	// an unbounded error repeats per program (~100x per pack load),
	// mirroring the const scalar warn-once seats.
	private final java.util.Set<String> warnedCommentRejections = new java.util.HashSet<>();
	// Const-directive keys whose rejection already logged its one error:
	// every program source is fed through this one holder, so a malformed
	// or wrong-typed declaration repeated across programs (~100 sources
	// per pack load) logged an error per source, the unbounded shape the
	// comment-directive warn-once above already bounds.
	private final java.util.Set<String> warnedConstRejections = new java.util.HashSet<>();

	public DispatchingDirectiveHolder() {
		booleanConstVariables = new HashMap<>();
		stringConstVariables = new HashMap<>();
		intConstVariables = new HashMap<>();
		floatConstVariables = new HashMap<>();
		vec2ConstVariables = new HashMap<>();
		ivec3ConstVariables = new HashMap<>();
		vec4ConstVariables = new HashMap<>();
		// The four tables the process*Directives passes iterate dispatch in
		// registration order, not hash-bucket order; the const tables above
		// are lookup-only (get/containsKey) and stay HashMaps.
		uniformVariables = new LinkedHashMap<>();
		stringCommentVariables = new LinkedHashMap<>();
		intCommentVariables = new LinkedHashMap<>();
		floatCommentVariables = new LinkedHashMap<>();
	}

	/**
	 * Feeds one shader source's comment directives ({@code /* KEY:value *}{@code /})
	 * to the consumers registered for their keys. A key a source carries more
	 * than once resolves to its last occurrence, the parser's own rule; a key
	 * carried by several sources resolves to the last source fed, matching how
	 * the const directives beside this call are processed. A value that does
	 * not parse as its consumer's number type is logged and dropped, never
	 * thrown into pack loading.
	 */
	public void processCommentDirectives(String source) {
		for (Map.Entry<String, Consumer<String>> entry : stringCommentVariables.entrySet()) {
			CommentDirectiveParser.findCommentValue(source, entry.getKey())
					.ifPresent(entry.getValue());
		}

		for (Map.Entry<String, IntConsumer> entry : intCommentVariables.entrySet()) {
			CommentDirectiveParser.findCommentValue(source, entry.getKey()).ifPresent(value -> {
				try {
					entry.getValue().accept(parsePlainInt(value));
				} catch (NumberFormatException e) {
					if (commentRejectionWarnOnce(entry.getKey())) {
						ShaderLogger.LOGGER.error("Failed to process comment directive "
								+ entry.getKey() + ": " + value + " is not a valid int value", e);
					}
				}
			});
		}

		for (Map.Entry<String, FloatConsumer> entry : floatCommentVariables.entrySet()) {
			CommentDirectiveParser.findCommentValue(source, entry.getKey()).ifPresent(value -> {
				try {
					// parseComponentOrThrow, not Float.parseFloat: the parser
					// ASCII-trimmed the value, keeping any control pad, and
					// parseFloat would trim that pad itself and land it.
					entry.getValue().accept(parseComponentOrThrow(value));
				} catch (NumberFormatException e) {
					if (commentRejectionWarnOnce(entry.getKey())) {
						ShaderLogger.LOGGER.error("Failed to process comment directive "
								+ entry.getKey() + ": " + value + " is not a valid float value", e);
					}
				}
			});
		}
	}

	/** Whether this key's malformed comment value still owes its one warning; marks it warned. */
	boolean commentRejectionWarnOnce(String key) {
		return warnedCommentRejections.add(key);
	}

	/** Whether this key's const rejection still owes its one error; marks it warned. */
	boolean constRejectionWarnOnce(String key) {
		return warnedConstRejections.add(key);
	}

	private void errorConstRejection(String key, String message) {
		if (constRejectionWarnOnce(key)) {
			ShaderLogger.LOGGER.error(message);
		}
	}

	private void errorConstRejection(String key, String message, Throwable cause) {
		if (constRejectionWarnOnce(key)) {
			ShaderLogger.LOGGER.error(message, cause);
		}
	}

	public void processDirective(ConstDirectiveParser.ConstDirective directive) {
		final ConstDirectiveParser.Type type = directive.getType();
		final String key = directive.getKey();
		final String value = directive.getValue();

		if (type == ConstDirectiveParser.Type.BOOL) {
			BooleanConsumer consumer = booleanConstVariables.get(key);

			if (consumer != null) {
				if ("true".equals(value)) {
					consumer.accept(true);
				} else if ("false".equals(value)) {
					consumer.accept(false);
				} else {
					errorConstRejection(key, "Failed to process " + directive + ": " + value + " is not a valid boolean value");
				}

				return;
			}

			if (ShaderLogger.ENABLE_DEBUG) {
				// Only logspam in dev
				ShaderLogger.LOGGER.info("Found potential unhandled directive: " + directive);
			}

			typeCheckHelper("int", intConstVariables, directive);
			typeCheckHelper("int", stringConstVariables, directive);
			typeCheckHelper("float", floatConstVariables, directive);
			typeCheckHelper("vec4", vec4ConstVariables, directive);
		} else if (type == ConstDirectiveParser.Type.INT) {
			// GLSL does not actually have a string type, so string constant directives use "const int" instead.
			Consumer<String> stringConsumer = stringConstVariables.get(key);

			if (stringConsumer != null) {
				stringConsumer.accept(value);

				return;
			}

			IntConsumer intConsumer = intConstVariables.get(key);

			if (intConsumer != null) {
				try {
					intConsumer.accept(ConstDirectiveParser.parseGlslInt(value));
				} catch (NumberFormatException e) {
					errorConstRejection(key, "Failed to process " + directive, e);
				}

				return;
			}

			if (ShaderLogger.ENABLE_DEBUG) {
				// Only logspam in dev
				ShaderLogger.LOGGER.info("Found potential unhandled directive: " + directive);
			}

			typeCheckHelper("bool", booleanConstVariables, directive);
			typeCheckHelper("float", floatConstVariables, directive);
			typeCheckHelper("vec4", vec4ConstVariables, directive);
		} else if (type == ConstDirectiveParser.Type.FLOAT) {
			FloatConsumer consumer = floatConstVariables.get(key);

			if (consumer != null) {
				try {
					// Same pad guard as the comment-float seat above.
					consumer.accept(parseComponentOrThrow(value));
				} catch (NumberFormatException e) {
					errorConstRejection(key, "Failed to process " + directive, e);
				}

				return;
			}

			if (ShaderLogger.ENABLE_DEBUG) {
				// Only logspam in dev
				ShaderLogger.LOGGER.info("Found potential unhandled directive: " + directive);
			}

			typeCheckHelper("bool", booleanConstVariables, directive);
			typeCheckHelper("int", intConstVariables, directive);
			typeCheckHelper("int", stringConstVariables, directive);
			typeCheckHelper("vec4", vec4ConstVariables, directive);
		} else if (type == ConstDirectiveParser.Type.VEC2) {
			Consumer<Vector2f> consumer = vec2ConstVariables.get(key);

			if (consumer != null) {
				if (!value.startsWith("vec2")) {
					errorConstRejection(key, "Failed to process " + directive + ": value was not a valid vec2 constructor");
					return;
				}

				long vec2Args = constructorArgs(value, "vec2".length());

				if (vec2Args < 0) {
					errorConstRejection(key, "Failed to process " + directive + ": value was not a valid vec2 constructor");
					return;
				}

				String[] parts = commaParts(value, (int) (vec2Args >> 32), (int) vec2Args);

				if (parts.length == 1) {
					// GLSL splat: vec2(0.5) repeats the one scalar in every component.
					String only = parts[0];
					parts = new String[2];
					java.util.Arrays.fill(parts, only);
				}

				if (parts.length != 2) {
					errorConstRejection(key, "Failed to process " + directive +
						": expected 2 arguments to a vec2 constructor, got " + parts.length);
					return;
				}

				try {
					consumer.accept(new Vector2f(
						parseComponentOrThrow(parts[0]),
						parseComponentOrThrow(parts[1])
					));
				} catch (NumberFormatException e) {
					errorConstRejection(key, "Failed to process " + directive, e);
				}

				return;
			}

			typeCheckHelper("bool", booleanConstVariables, directive);
			typeCheckHelper("int", intConstVariables, directive);
			typeCheckHelper("int", stringConstVariables, directive);
			typeCheckHelper("float", floatConstVariables, directive);
		} else if (type == ConstDirectiveParser.Type.IVEC3) {
			Consumer<Vector3i> consumer = ivec3ConstVariables.get(key);

			if (consumer != null) {
				if (!value.startsWith("ivec3")) {
					errorConstRejection(key, "Failed to process " + directive + ": value was not a valid ivec3 constructor");
					return;
				}

				long ivec3Args = constructorArgs(value, "ivec3".length());

				if (ivec3Args < 0) {
					errorConstRejection(key, "Failed to process " + directive + ": value was not a valid ivec3 constructor");
					return;
				}

				String[] parts = commaParts(value, (int) (ivec3Args >> 32), (int) ivec3Args);

				if (parts.length == 1) {
					// GLSL splat: ivec3(0.5) repeats the one scalar in every component.
					String only = parts[0];
					parts = new String[3];
					java.util.Arrays.fill(parts, only);
				}

				if (parts.length != 3) {
					errorConstRejection(key, "Failed to process " + directive +
						": expected 3 arguments to a ivec3 constructor, got " + parts.length);
					return;
				}

				try {
					consumer.accept(new Vector3i(
						ConstDirectiveParser.parseGlslInt(parts[0]),
						ConstDirectiveParser.parseGlslInt(parts[1]),
						ConstDirectiveParser.parseGlslInt(parts[2])
					));
				} catch (NumberFormatException e) {
					errorConstRejection(key, "Failed to process " + directive, e);
				}

				return;
			}

			typeCheckHelper("bool", booleanConstVariables, directive);
			typeCheckHelper("int", intConstVariables, directive);
			typeCheckHelper("int", stringConstVariables, directive);
			typeCheckHelper("float", floatConstVariables, directive);
		} else if (type == ConstDirectiveParser.Type.VEC4) {
			Consumer<Vector4f> consumer = vec4ConstVariables.get(key);

			if (consumer != null) {
				if (!value.startsWith("vec4")) {
					errorConstRejection(key, "Failed to process " + directive + ": value was not a valid vec4 constructor");
					return;
				}

				long vec4Args = constructorArgs(value, "vec4".length());

				if (vec4Args < 0) {
					errorConstRejection(key, "Failed to process " + directive + ": value was not a valid vec4 constructor");
					return;
				}

				// GLSL composes a vec4 from smaller vectors
				// (vec4(vec3(0.0), 1.0), vec4(vec2(...), vec2(...)));
				// splitting on every comma counted those as two or
				// three scalar parts and dropped the clear colour.
				// Flatten nested vec2/vec3/vec4 constructors (nested
				// splat included) and require four components total;
				// the single-scalar splat vec4(0.5) is the one-part
				// case of the same rule.
				List<Float> components = flattenVecComponents(value, (int) (vec4Args >> 32), (int) vec4Args, 4);

				if (components == null) {
					errorConstRejection(key, "Failed to process " + directive +
						": expected 4 components in a vec4 constructor");
					return;
				}

				try {
					Vector4f parsed = new Vector4f(
						components.get(0),
						components.get(1),
						components.get(2),
						components.get(3)
					);

					// The only vec4 consumers are the colortex/shadowcolor
					// clear colours. A NaN/Infinity component (including an
					// overflowing literal such as 1e999) would clear those
					// buffers to a non-finite colour every frame and poison
					// the deferred/composite derivations sampling them, so
					// refuse it and keep the default/earlier clear colour,
					// like the scalar directive validation. Finite
					// components outside 0..1 stay accepted: HDR clears are
					// legitimate.
					if (!Float.isFinite(parsed.x) || !Float.isFinite(parsed.y)
							|| !Float.isFinite(parsed.z) || !Float.isFinite(parsed.w)) {
						errorConstRejection(key, "Failed to process " + directive +
							": vec4 components must be finite, keeping the current value");
						return;
					}

					consumer.accept(parsed);
				} catch (NumberFormatException e) {
					errorConstRejection(key, "Failed to process " + directive, e);
				}

				return;
			}

			typeCheckHelper("bool", booleanConstVariables, directive);
			typeCheckHelper("int", intConstVariables, directive);
			typeCheckHelper("int", stringConstVariables, directive);
			typeCheckHelper("float", floatConstVariables, directive);
		}
	}

	/**
	 * The argument bounds inside a {@code vecN(...)} constructor value,
	 * packed as {@code from << 32 | to}, or -1 when the value after the
	 * constructor name, ASCII-trimmed, is not parenthesised. Read in
	 * place: the name strip, the trim and the parenthesis strip each
	 * used to cut a fresh substring copy of the remaining arguments,
	 * so one directive value was copied three times before its
	 * arguments were even split, on every program source at pack load.
	 * The caller has already checked the name prefix.
	 */
	private static long constructorArgs(String value, int nameLength) {
		int start = nameLength;
		int end = value.length();

		while (start < end && isAsciiWhitespace(value.charAt(start))) {
			start++;
		}

		while (end > start && isAsciiWhitespace(value.charAt(end - 1))) {
			end--;
		}

		if (end - start < 2 || value.charAt(start) != '(' || value.charAt(end - 1) != ')') {
			return -1;
		}

		return ((long) (start + 1) << 32) | (end - 1);
	}

	/**
	 * Flattens one float-vector constructor argument list, read from
	 * {@code args[from, to)} bounds, to its components: each top-level
	 * argument is a scalar or a nested {@code vec2}/{@code vec3}/
	 * {@code vec4} constructor, a single scalar splats to {@code size}
	 * components, and the total must be exactly {@code size}. Returns
	 * null for a malformed list (empty argument from a trailing or
	 * doubled comma, unbalanced parentheses, a non-float nested
	 * constructor, an unparseable scalar, or a wrong component
	 * total), so the caller refuses the directive whole and keeps the
	 * earlier value.
	 */
	private static List<Float> flattenVecComponents(String args, int from, int to, int size) {
		long[] parts = splitTopLevel(args, from, to);

		if (parts == null) {
			return null;
		}

		if (parts.length == 1) {
			int partFrom = (int) (parts[0] >> 32);
			int partTo = (int) parts[0];

			if (nestedVecSize(args, partFrom, partTo) < 0) {
				Float only = parseComponent(args, partFrom, partTo);

				if (only == null) {
					return null;
				}

				List<Float> splat = new ArrayList<>(size);

				for (int i = 0; i < size; i++) {
					splat.add(only);
				}

				return splat;
			}
		}

		List<Float> components = new ArrayList<>(size);

		for (long part : parts) {
			int partFrom = (int) (part >> 32);
			int partTo = (int) part;
			int nestedSize = nestedVecSize(args, partFrom, partTo);

			if (nestedSize > 0) {
				// nestedVecSize already proved the parenthesised rest;
				// recompute its trimmed bounds in place.
				int nestedFrom = partFrom + "vecN".length();
				int nestedTo = partTo;

				while (nestedFrom < nestedTo && isAsciiWhitespace(args.charAt(nestedFrom))) {
					nestedFrom++;
				}

				while (nestedTo > nestedFrom && isAsciiWhitespace(args.charAt(nestedTo - 1))) {
					nestedTo--;
				}

				List<Float> nested = flattenVecComponents(args, nestedFrom + 1, nestedTo - 1, nestedSize);

				if (nested == null) {
					return null;
				}

				components.addAll(nested);
			} else {
				Float component = parseComponent(args, partFrom, partTo);

				if (component == null) {
					return null;
				}

				components.add(component);
			}
		}

		return components.size() == size ? components : null;
	}

	/** The size of a {@code vec2}/{@code vec3}/{@code vec4} constructor argument in bounds, or -1. */
	private static int nestedVecSize(String part, int from, int to) {
		if (to - from < 4 || part.charAt(from) != 'v' || part.charAt(from + 1) != 'e'
				|| part.charAt(from + 2) != 'c') {
			return -1;
		}

		char digit = part.charAt(from + 3);

		if (digit < '2' || digit > '4') {
			return -1;
		}

		int start = from + 4;
		int end = to;

		while (start < end && isAsciiWhitespace(part.charAt(start))) {
			start++;
		}

		while (end > start && isAsciiWhitespace(part.charAt(end - 1))) {
			end--;
		}

		return end - start >= 2 && part.charAt(start) == '(' && part.charAt(end - 1) == ')'
				? digit - '0' : -1;
	}

	// Comment-directive integers (/* SHADOWRES:2048 */) write plain
	// decimal, like the shaders.properties integer directives.
	// Integer.parseInt alone also accepts a leading + and non-ASCII
	// digits (Arabic-Indic/fullwidth, via Character.digit), landing
	// each as the canonical value instead of refusing log-and-drop
	// like other garbled directives. Optional minus and ASCII digits
	// only; decimal is kept (010 stays 10, unlike the GLSL const-int
	// octal seat). The magnitude accumulates in the digit scan
	// itself (#1822) instead of letting Integer.parseInt walk the
	// same digits a second time on every program source at pack
	// load: accumulation stops once the magnitude passes the
	// negative bound but the scan finishes, so a garbled tail still
	// refuses as invalid and only an all-digit overflow keeps
	// parseInt's own refusal message; -2147483648 lands and one
	// past either bound refuses, exactly as parseInt ruled.
	private static int parsePlainInt(String value) {
		int start = value.startsWith("-") ? 1 : 0;
		if (value.length() == start) {
			throw new NumberFormatException("invalid integer value: " + value);
		}
		long magnitude = 0;
		for (int i = start; i < value.length(); i++) {
			int digit = value.charAt(i) - '0';
			if (digit < 0 || digit > 9) {
				throw new NumberFormatException("invalid integer value: " + value);
			}
			if (magnitude <= 2147483648L) {
				magnitude = magnitude * 10 + digit;
			}
		}
		if (magnitude > (start == 1 ? 2147483648L : 2147483647L)) {
			throw new NumberFormatException("For input string: \"" + value + "\"");
		}
		return (int) (start == 1 ? -magnitude : magnitude);
	}

	private static Float parseComponent(String part) {
		return parseComponent(part, 0, part.length());
	}

	private static Float parseComponent(String part, int from, int to) {
		if (isPadded(part, from, to) || !isFloatSpelling(part, from, to)) {
			return null;
		}

		try {
			// The one copy that stays: Float.parseFloat takes a whole
			// string, so the scalar itself is cut out once.
			return Float.parseFloat(part.substring(from, to));
		} catch (NumberFormatException e) {
			return null;
		}
	}

	// Const and comment float values write GLSL/plain decimal: an
	// optional sign, ASCII digits with an optional fraction or a
	// leading-dot fraction, an optional exponent, and an optional
	// f/F suffix. Bare Float.parseFloat also accepts the Java-only
	// Infinity/NaN words, hex float (0x1.8p1) and the d/D double
	// suffix as canonical, installing each instead of refusing
	// log-and-drop like other garbled directives.
	private static boolean isFloatSpelling(String part, int from, int to) {
		int i = from;
		int n = to;

		if (i < n && (part.charAt(i) == '+' || part.charAt(i) == '-')) {
			i++;
		}

		boolean digits = false;

		while (i < n && part.charAt(i) >= '0' && part.charAt(i) <= '9') {
			i++;
			digits = true;
		}

		if (i < n && part.charAt(i) == '.') {
			i++;

			while (i < n && part.charAt(i) >= '0' && part.charAt(i) <= '9') {
				i++;
				digits = true;
			}
		}

		if (!digits) {
			return false;
		}

		if (i < n && (part.charAt(i) == 'e' || part.charAt(i) == 'E')) {
			i++;

			if (i < n && (part.charAt(i) == '+' || part.charAt(i) == '-')) {
				i++;
			}

			boolean exponent = false;

			while (i < n && part.charAt(i) >= '0' && part.charAt(i) <= '9') {
				i++;
				exponent = true;
			}

			if (!exponent) {
				return false;
			}
		}

		if (i < n && (part.charAt(i) == 'f' || part.charAt(i) == 'F')) {
			i++;
		}

		return i == n;
	}

	private static float parseComponentOrThrow(String part) {
		Float component = parseComponent(part);

		if (component == null) {
			throw new NumberFormatException("invalid float component: " + part);
		}

		return component;
	}

	// GLSL whitespace is ASCII (space/tab/CR/LF/VT/FF). String.trim also
	// strips the FS-GS-RS-US controls and every control at or below
	// space, and Float.parseFloat trims controls itself, so a
	// control-padded constructor landed as the genuine const value.
	private static boolean isAsciiWhitespace(char c) {
		return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '\u000b' || c == '\f';
	}

	private static boolean isPadded(String part, int from, int to) {
		return from < to
				&& (part.charAt(from) <= ' ' || Character.isWhitespace(part.charAt(from))
						|| part.charAt(to - 1) <= ' '
						|| Character.isWhitespace(part.charAt(to - 1)));
	}

	/**
	 * The comma-separated parts of a flat constructor argument list,
	 * each ASCII-trimmed: the same parts
	 * {@code args.split(",", -1)} plus an ASCII trim per part
	 * produced (empty arguments kept, so a leading, doubled or
	 * trailing comma still counts and refuses on arity or parse),
	 * scanned in place instead of through the regex split machinery
	 * and a second substring per part. Commas inside nested
	 * parentheses still split, as they did before: only the vec4
	 * path flattens nested constructors ({@link #splitTopLevel}).
	 */
	private static String[] commaParts(String args, int from0, int to0) {
		int count = 1;

		for (int i = from0; i < to0; i++) {
			if (args.charAt(i) == ',') {
				count++;
			}
		}

		String[] parts = new String[count];
		int part = 0;
		int start = from0;

		for (int i = from0; i <= to0; i++) {
			if (i == to0 || args.charAt(i) == ',') {
				int from = start;
				int to = i;

				while (from < to && isAsciiWhitespace(args.charAt(from))) {
					from++;
				}

				while (to > from && isAsciiWhitespace(args.charAt(to - 1))) {
					to--;
				}

				parts[part++] = args.substring(from, to);
				start = i + 1;
			}
		}

		return parts;
	}

	/**
	 * The ASCII-trimmed bounds of the parts split on commas outside
	 * nested parentheses, packed {@code from << 32 | to} per part, in
	 * one pass over {@code args[from, to)}; null on an empty part or
	 * unbalanced parentheses. The parts used to be cut out as
	 * substrings and trimmed into a second substring each, then
	 * copied again by the nested-constructor check.
	 */
	private static long[] splitTopLevel(String args, int from, int to) {
		long[] parts = new long[4];
		int count = 0;
		int depth = 0;
		int start = from;

		for (int i = from; i <= to; i++) {
			if (i == to || (args.charAt(i) == ',' && depth == 0)) {
				int partFrom = start;
				int partTo = i;

				while (partFrom < partTo && isAsciiWhitespace(args.charAt(partFrom))) {
					partFrom++;
				}

				while (partTo > partFrom && isAsciiWhitespace(args.charAt(partTo - 1))) {
					partTo--;
				}

				if (partFrom == partTo) {
					return null;
				}

				if (count == parts.length) {
					parts = java.util.Arrays.copyOf(parts, count * 2);
				}

				parts[count++] = ((long) partFrom << 32) | (partTo & 0xffffffffL);
				start = i + 1;
			} else {
				char c = args.charAt(i);

				if (c == '(') {
					depth++;
				} else if (c == ')') {
					if (--depth < 0) {
						return null;
					}
				}
			}
		}

		if (depth != 0) {
			return null;
		}

		return count == parts.length ? parts : java.util.Arrays.copyOf(parts, count);
	}

	private void typeCheckHelper(String expected, Map<String, ? extends Object> candidates, ConstDirectiveParser.ConstDirective directive) {
		if (candidates.containsKey(directive.getKey()) && constRejectionWarnOnce(directive.getKey())) {
			ShaderLogger.LOGGER.warn("Ignoring " + directive + " because it is of the wrong type, a type of " + expected + " is expected.");
		}
	}

	@Override
	public void acceptUniformDirective(String name, Runnable onDetected) {
		uniformVariables.put(name, onDetected);
	}

	/**
	 * Feeds one shader source's uniform declarations to the consumers
	 * registered for their names. A name counts only as a declarator in a
	 * global-scope {@code uniform} declaration (multi-declarator and array
	 * forms included): a use of the name, a longer name it prefixes
	 * ({@code gdepthtex}), a struct or uniform-block member, and spellings
	 * inside comments or preprocessor lines do not count. Conditional
	 * branches are not evaluated, matching the const and comment passes
	 * beside this call, so a declaration in an inactive branch still
	 * counts. The callback is idempotent by contract (the one registered
	 * consumer upgrades a format only from its default), so feeding
	 * several sources that declare the same name is safe.
	 */
	public void processUniformDirectives(String source) {
		if (uniformVariables.isEmpty()) {
			return;
		}

		String blanked = blankCommentsAndPreprocessorLines(source);

		for (Map.Entry<String, Runnable> entry : uniformVariables.entrySet()) {
			if (declaresUniform(blanked, entry.getKey())) {
				entry.getValue().run();
			}
		}
	}

	private static boolean declaresUniform(String source, String name) {
		int depth = 0;
		int i = 0;

		while (i < source.length()) {
			char c = source.charAt(i);

			if (c == '{') {
				depth++;
				i++;
				continue;
			}

			if (c == '}') {
				depth = Math.max(0, depth - 1);
				i++;
				continue;
			}

			if (!isIdentifierStart(c)) {
				i++;
				continue;
			}

			int end = identifierEnd(source, i);
			String token = source.substring(i, end);
			i = end;

			if (depth != 0 || !"uniform".equals(token)) {
				continue;
			}

			// One global uniform declaration: scan its declarators up to
			// the terminating semicolon. A brace opens a uniform block;
			// its members are not declarators of the block, only an
			// instance name after the closing brace is.
			while (i < source.length()) {
				char d = source.charAt(i);

				if (d == ';') {
					i++;
					break;
				}

				if (d == '{') {
					i = skipBlock(source, i);
					continue;
				}

				if (!isIdentifierStart(d)) {
					i++;
					continue;
				}

				int tokenEnd = identifierEnd(source, i);

				if (name.equals(source.substring(i, tokenEnd))) {
					return true;
				}

				i = tokenEnd;
			}
		}

		return false;
	}

	private static int skipBlock(String source, int openBrace) {
		int depth = 0;
		int i = openBrace;

		while (i < source.length()) {
			char c = source.charAt(i);
			i++;

			if (c == '{') {
				depth++;
			} else if (c == '}' && --depth == 0) {
				break;
			}
		}

		return i;
	}

	// GLSL identifiers are ASCII letters, digits and underscores.
	// Character.isLetter/isLetterOrDigit also accept Unicode letters
	// and decimal digits, so a declarator with one glued to the name
	// (gdepth\u00e9, \u00e9gdepth, gdepth\u0662) scanned as one longer
	// token, never matched the registered name, and its consumer
	// (the gdepth format upgrade) never fired; the same declarator
	// ending at ASCII punctuation already counted.
	private static boolean isIdentifierStart(char c) {
		return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
	}

	private static int identifierEnd(String source, int start) {
		int i = start;

		while (i < source.length()) {
			char c = source.charAt(i);

			if (!isIdentifierStart(c) && !(c >= '0' && c <= '9')) {
				break;
			}

			i++;
		}

		return i;
	}

	private static String blankCommentsAndPreprocessorLines(String source) {
		StringBuilder blanked = new StringBuilder(source.length());
		int i = 0;
		boolean lineStart = true;

		while (i < source.length()) {
			char c = source.charAt(i);
			char next = i + 1 < source.length() ? source.charAt(i + 1) : '\0';

			if (lineStart && c == '#') {
				while (i < source.length() && source.charAt(i) != '\n') {
					blanked.append(' ');
					i++;
				}

				continue;
			}

			if (c == '/' && next == '/') {
				while (i < source.length() && source.charAt(i) != '\n') {
					blanked.append(' ');
					i++;
				}

				continue;
			}

			if (c == '/' && next == '*') {
				blanked.append("  ");
				i += 2;

				while (i < source.length()
						&& !(source.charAt(i) == '*' && i + 1 < source.length() && source.charAt(i + 1) == '/')) {
					blanked.append(source.charAt(i) == '\n' ? '\n' : ' ');
					i++;
				}

				if (i < source.length()) {
					blanked.append("  ");
					i += 2;
				}

				lineStart = false;
				continue;
			}

			blanked.append(c);
			lineStart = c == '\n' || (lineStart && (c == ' ' || c == '\t' || c == '\r'));
			i++;
		}

		return blanked.toString();
	}

	@Override
	public void acceptCommentStringDirective(String name, Consumer<String> consumer) {
		stringCommentVariables.put(name, consumer);
	}

	@Override
	public void acceptCommentIntDirective(String name, IntConsumer consumer) {
		intCommentVariables.put(name, consumer);
	}

	@Override
	public void acceptCommentFloatDirective(String name, FloatConsumer consumer) {
		floatCommentVariables.put(name, consumer);
	}

	@Override
	public void acceptConstBooleanDirective(String name, BooleanConsumer consumer) {
		booleanConstVariables.put(name, consumer);
	}

	@Override
	public void acceptConstStringDirective(String name, Consumer<String> consumer) {
		stringConstVariables.put(name, consumer);
	}

	@Override
	public void acceptConstIntDirective(String name, IntConsumer consumer) {
		intConstVariables.put(name, consumer);
	}

	@Override
	public void acceptConstFloatDirective(String name, FloatConsumer consumer) {
		floatConstVariables.put(name, consumer);
	}

	@Override
	public void acceptConstVec2Directive(String name, Consumer<Vector2f> consumer) {
		vec2ConstVariables.put(name, consumer);
	}

	@Override
	public void acceptConstIVec3Directive(String name, Consumer<Vector3i> consumer) {
		ivec3ConstVariables.put(name, consumer);
	}

	@Override
	public void acceptConstVec4Directive(String name, Consumer<Vector4f> consumer) {
		vec4ConstVariables.put(name, consumer);
	}
}

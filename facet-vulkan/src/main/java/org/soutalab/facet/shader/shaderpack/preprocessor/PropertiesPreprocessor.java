package org.soutalab.facet.shader.shaderpack.preprocessor;

import org.soutalab.facet.shader.ShaderLogger;
import org.soutalab.facet.shader.shaderpack.StringPair;
import org.soutalab.facet.shader.shaderpack.option.ShaderPackOptions;
import org.anarres.cpp.Feature;
import org.anarres.cpp.LexerException;
import org.anarres.cpp.Preprocessor;
import org.anarres.cpp.PreprocessorCommand;
import org.anarres.cpp.StringLexerSource;
import org.anarres.cpp.Token;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class PropertiesPreprocessor {
	// Passthrough markers swapped in before jcpp and restored after, so characters
	// jcpp would eat or misread survive preprocessing verbatim.
	private static final String BACKSLASH_MARKER = "IRIS_PASSTHROUGHBACKSLASH";
	private static final String HASH_MARKER = "IRIS_PASSTHROUGHHASH";
	// Whole layout-directive lines (sliders/profile/screen family) are
	// swapped for this marker plus hex before jcpp and restored after,
	// in preprocessShaderPropertiesSource only; see shieldLayoutLines.
	private static final String LAYOUT_LINE_MARKER = "IRISLAYOUTLINE";

	// Derived from ShaderProcessor.glslPreprocessSource, which is derived from GlShader from Canvas, licenced under LGPL
	public static String preprocessSource(String source, ShaderPackOptions shaderPackOptions, Iterable<StringPair> environmentDefines) {
		return preprocessSource(source, shaderPackOptions, environmentDefines, false);
	}

	/**
	 * shaders.properties only (#4064): layout directives parse from the
	 * preprocessed text so #if-gated layout resolves as written, but their
	 * lines are shielded from macro expansion and line cleaning on the way
	 * through. A layout value names options, and an option name is also a
	 * preprocessor macro here (boolean options expand to nothing, string
	 * options to their value), so unshielded {@code screen=BLOOM} lost the
	 * BLOOM token entirely; a Unicode line separator padding a column
	 * count was likewise cleaned into a canonical count the raw parse
	 * refuses. Gating still applies: a shielded line inside an inactive
	 * branch is removed with the branch.
	 */
	public static String preprocessShaderPropertiesSource(String source, ShaderPackOptions shaderPackOptions, Iterable<StringPair> environmentDefines) {
		return preprocessSource(source, shaderPackOptions, environmentDefines, true);
	}

	private static String preprocessSource(String source, ShaderPackOptions shaderPackOptions, Iterable<StringPair> environmentDefines, boolean shieldLayoutLines) {
		if (source.contains(PropertyCollectingListener.PROPERTY_MARKER) || source.contains(BACKSLASH_MARKER) || source.contains(HASH_MARKER)) {
			throw new RuntimeException("Some shader author is trying to exploit internal Iris implementation details, stop!");
		}

		final List<String> booleanValues = getBooleanValues(shaderPackOptions);
		final Map<String, String> stringValues = getStringValues(shaderPackOptions);

		final List<StringPair> macros = new ArrayList<>();
		for (String value : booleanValues) {
			macros.add(new StringPair(value, ""));
		}
		for (StringPair envDefine : environmentDefines) {
			macros.add(envDefine);
		}
		stringValues.forEach((name, value) -> macros.add(new StringPair(name, value)));

		final PreprocessedSourceCache.Key cacheKey = PreprocessedSourceCache.key(shieldLayoutLines ? "properties-layout-shielded" : "properties", source, macros);
		final String cached = PreprocessedSourceCache.get(cacheKey);
		if (cached != null) {
			return cached;
		}

		try (Preprocessor pp = new Preprocessor()) {
			// jcpp lexes macro values inside addMacro through an internal lexer source that has
			// no listener attached, so lexer warnings (e.g. "Decimal constant starts with 0, but
			// not octal") throw LexerException from addMacro itself; the preprocessor listener is
			// never consulted there. A single bad define must not fail the whole pack load
			// (production: a version define with a leading-zero value), so the
			// offending macro is skipped with a warning and processing continues.
			for (String value : booleanValues) {
				pp.addMacro(value);
			}

			for (StringPair envDefine : environmentDefines) {
				try {
					pp.addMacro(envDefine.getKey(), envDefine.getValue());
				} catch (LexerException e) {
					ShaderLogger.LOGGER.warn("Skipping environment define {}={}: {}", envDefine.getKey(), envDefine.getValue(), e.getMessage());
				}
			}

			stringValues.forEach((name, value) -> {
				try {
					pp.addMacro(name, value);
				} catch (LexerException e) {
					ShaderLogger.LOGGER.warn("Skipping string option macro {}={}: {}", name, value, e.getMessage());
				}
			});

			final String preprocessed = process(pp, source, shieldLayoutLines);
			PreprocessedSourceCache.put(cacheKey, preprocessed);

			return preprocessed;
		} catch (IOException e) {
			throw new RuntimeException("Unexpected IOException while processing macros", e);
		} catch (LexerException e) {
			throw new RuntimeException("Unexpected LexerException processing macros", e);
		}
	}

	public static String preprocessSource(String source, Iterable<StringPair> environmentDefines) {
		if (source.contains(PropertyCollectingListener.PROPERTY_MARKER) || source.contains(BACKSLASH_MARKER) || source.contains(HASH_MARKER)) {
			throw new RuntimeException("Some shader author is trying to exploit internal Iris implementation details, stop!");
		}

		final Preprocessor preprocessor = new Preprocessor();

		// See the comment in the other preprocessSource overload: addMacro throws on lexer
		// warnings regardless of any listener, so skip the offending macro instead of failing.
		for (StringPair envDefine : environmentDefines) {
			try {
				preprocessor.addMacro(envDefine.getKey(), envDefine.getValue());
			} catch (LexerException e) {
				ShaderLogger.LOGGER.warn("Skipping environment define {}={}: {}", envDefine.getKey(), envDefine.getValue(), e.getMessage());
			}
		}

		return process(preprocessor, source, false);
	}

	private static String process(Preprocessor preprocessor, String source, boolean shieldLayoutLines) {
		preprocessor.setListener(new PropertiesCommentListener());
		PropertyCollectingListener listener = new PropertyCollectingListener();
		preprocessor.setListener(listener);

		if (shieldLayoutLines) {
			if (source.contains(LAYOUT_LINE_MARKER)) {
				throw new RuntimeException("Some shader author is trying to exploit internal Iris implementation details, stop!");
			}
			source = shieldLayoutLines(source);
		}

		// This removes trailing whitespace on lines, fixing an issue with whitespace after
		// line continuations (see PreprocessorTest#testWeirdPropertiesLineContinuation)
		// Required for Voyager Shader
		source = cleanLines(source);
		// TODO: This is a horrible fix to trick the preprocessor into not seeing the backslashes during processing. We need a better way to do this.
		source = source.replace("\\", BACKSLASH_MARKER);

		preprocessor.addInput(new StringLexerSource(source, true));
		preprocessor.addFeature(Feature.KEEPCOMMENTS);

		final StringBuilder builder = new StringBuilder();

		try {
			for (;;) {
				final Token tok = preprocessor.token();
				if (tok == null) break;
				if (tok.getType() == Token.EOF) break;
				builder.append(tok.getText());
			}
		} catch (final Exception e) {
			// BH20-C4: a failing directive must fail the load, not silently
			// truncate it. This catch used to log and return whatever partial
			// output had accumulated, so one bad line dropped every directive
			// after it and the pack half-loaded. The GLSL side (JcppProcessor)
			// rethrows; properties now follow the same contract.
			throw new RuntimeException("Properties pre-processing failed", e);
		}

		// BH20-C4, the live channel: jcpp 1.4.14 reports directive failures
		// (#error, a bad #define, a missing #include, a broken #if) to the
		// listener instead of throwing, and DefaultPreprocessorListener only
		// counts them - so the token loop above completes "successfully" over
		// a source whose directives were dropped. Nobody read the count, and
		// the pack half-loaded. Fail on any counted error; the two message
		// classes PropertyCollectingListener suppresses (unknown directives,
		// i.e. #-comment lines) never reach the counter.
		if (listener.getErrors() > 0) {
			throw new RuntimeException("Properties pre-processing failed: "
					+ listener.getErrors() + " preprocessor error(s)");
		}

		source = builder.toString();

		String result = (listener.collectLines() + source).replace(BACKSLASH_MARKER, "\\").replace(HASH_MARKER, "#");
		// Restore last: a shielded layout line comes back verbatim, # and
		// backslashes included, exactly as the raw parse read it.
		return shieldLayoutLines ? restoreLayoutLines(result) : result;
	}


	/**
	 * Swap every layout-directive logical line for one marker token
	 * carrying the line hex-encoded, so jcpp gating still decides
	 * whether the line survives but macro expansion and line cleaning
	 * cannot touch its key or value. A logical line is a physical line
	 * plus its backslash continuations; a layout-looking continuation
	 * of another directive is part of that directive's value and is
	 * not shielded on its own. Comment and directive lines do not
	 * continue, matching the properties grammar.
	 */
	private static String shieldLayoutLines(String source) {
		StringBuilder out = new StringBuilder(source.length());
		int start = 0;
		while (start < source.length()) {
			int end = source.indexOf('\n', start);
			if (end < 0) {
				end = source.length();
			}
			StringBuilder logical = new StringBuilder(source.substring(start, end));
			boolean comment = isCommentLine(logical.toString());
			int next = end + 1;
			while (!comment && endsWithContinuation(stripCarriageReturn(logical.toString())) && next <= source.length()) {
				int contEnd = source.indexOf('\n', next);
				if (contEnd < 0) {
					contEnd = source.length();
				}
				logical.append('\n').append(source, next, contEnd);
				next = contEnd + 1;
				if (contEnd == source.length()) {
					break;
				}
			}
			String line = logical.toString();
			if (!comment && isLayoutLine(line)) {
				out.append(LAYOUT_LINE_MARKER);
				for (byte b : line.getBytes(StandardCharsets.UTF_8)) {
					out.append(Character.forDigit((b >> 4) & 0xF, 16));
					out.append(Character.forDigit(b & 0xF, 16));
				}
			} else {
				out.append(line);
			}
			out.append('\n');
			start = next;
		}
		return out.toString();
	}

	private static String restoreLayoutLines(String source) {
		int marker = source.indexOf(LAYOUT_LINE_MARKER);
		if (marker < 0) {
			return source;
		}
		StringBuilder out = new StringBuilder(source.length());
		int pos = 0;
		while (marker >= 0) {
			out.append(source, pos, marker);
			int hexStart = marker + LAYOUT_LINE_MARKER.length();
			int hexEnd = hexStart;
			while (hexEnd < source.length() && isHexDigit(source.charAt(hexEnd))) {
				hexEnd++;
			}
			if (hexEnd == hexStart || ((hexEnd - hexStart) & 1) != 0) {
				// Not a shielded line this pass wrote; leave it as read.
				out.append(source, marker, hexEnd);
			} else {
				byte[] bytes = new byte[(hexEnd - hexStart) / 2];
				for (int i = 0; i < bytes.length; i++) {
					bytes[i] = (byte) ((Character.digit(source.charAt(hexStart + 2 * i), 16) << 4)
							| Character.digit(source.charAt(hexStart + 2 * i + 1), 16));
				}
				out.append(new String(bytes, StandardCharsets.UTF_8));
			}
			pos = hexEnd;
			marker = source.indexOf(LAYOUT_LINE_MARKER, pos);
		}
		out.append(source, pos, source.length());
		return out.toString();
	}

	private static String stripCarriageReturn(String line) {
		return line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
	}

	private static boolean isHexDigit(char c) {
		return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
	}

	private static boolean isCommentLine(String line) {
		int i = 0;
		while (i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t' || line.charAt(i) == '\f')) {
			i++;
		}
		return i < line.length() && (line.charAt(i) == '#' || line.charAt(i) == '!');
	}

	/**
	 * The layout family ShaderProperties dispatches after preprocessing:
	 * sliders, profile., profile2., screen and screen. (the last also
	 * covers screen.columns and screen.&lt;name&gt;.columns). The key is
	 * read with properties escapes undone and ASCII case folded, like
	 * the handlers, so an escaped or upper-case spelling shields too; a
	 * malformed unicode escape in the key shields nothing, and that
	 * line stops the properties load either way.
	 */
	private static boolean isLayoutLine(String line) {
		int i = 0;
		while (i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t' || line.charAt(i) == '\f')) {
			i++;
		}
		StringBuilder key = new StringBuilder();
		while (i < line.length()) {
			char c = line.charAt(i);
			if (c == '\\') {
				if (i + 1 >= line.length()) {
					return false;
				}
				char escaped = line.charAt(i + 1);
				if (escaped == 'u') {
					int j = i + 1;
					while (j < line.length() && line.charAt(j) == 'u') {
						j++;
					}
					if (j + 4 > line.length()) {
						return false;
					}
					int code = 0;
					for (int k = 0; k < 4; k++) {
						int digit = Character.digit(line.charAt(j + k), 16);
						if (digit < 0) {
							return false;
						}
						code = (code << 4) | digit;
					}
					key.append((char) code);
					i = j + 4;
				} else {
					key.append(switch (escaped) {
						case 't' -> '\t';
						case 'n' -> '\n';
						case 'r' -> '\r';
						case 'f' -> '\f';
						default -> escaped;
					});
					i += 2;
				}
			} else if (c == '=' || c == ':' || c == ' ' || c == '\t' || c == '\f' || c == '\r') {
				break;
			} else {
				key.append(c);
				i++;
			}
		}
		String folded = key.toString();
		StringBuilder lower = new StringBuilder(folded.length());
		for (int k = 0; k < folded.length(); k++) {
			char c = folded.charAt(k);
			lower.append(c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c);
		}
		String name = lower.toString();
		return name.equals("sliders") || name.equals("screen")
				|| name.startsWith("profile.") || name.startsWith("profile2.")
				|| name.startsWith("screen.");
	}

	/**
	 * Every jcpp directive name, lower-cased, in enum order. Frozen:
	 * {@link #cleanLine} recognises a directive by the first name that
	 * matches at a word boundary, so a holder rewriting an entry of the
	 * old array could make a real directive read as a comment (or a
	 * comment as a directive) for every later properties file.
	 * The frozen copy keeps the derivation order and refuses writes.
	 */
	static final List<String> DIRECTIVE_NAMES = directiveNames();

	private static List<String> directiveNames() {
		PreprocessorCommand[] commands = PreprocessorCommand.values();
		List<String> names = new ArrayList<>(commands.length);
		for (PreprocessorCommand command : commands) {
			names.add(command.name().replace("PP_", "").toLowerCase(Locale.ROOT));
		}
		return List.copyOf(names);
	}

	/**
	 * Trims every line, drops the empty ones (except the one blank after a continuation that
	 * {@link #isKeyLikeLine} or a directive follows: dropping it would join that next line
	 * into the continued value, so {@code a = x \\}, a blank line and {@code b = y} parsed
	 * as one entry and {@code b} never existed - the same ruling IdMap's blank-continuation
	 * collapse applies to processed text, which never saw the blank because it was dropped
	 * here first. A blank before branch text still drops, so the branch stays in the value)
	 * and joins the rest with {@code \n} plus a trailing newline, without
	 * allocating a list and a string per line the way the stream pipeline did. The trim runs on bounds in the
	 * source itself, so a kept line costs one substring and a blank line none, instead of a substring for the
	 * raw line plus a second one for its trimmed form.
	 *
	 * <p>Every separator {@code \R} matches also breaks a line here: a pack that ships a file with vertical tabs or
	 * a Unicode line separator must split at the same places it always did.
	 */
	static String cleanLines(String source) {
		final StringBuilder out = new StringBuilder(source.length());
		boolean first = true;
		boolean previousKeptLineContinues = false;
		boolean blankAfterContinuation = false;
		int start = 0;
		final int length = source.length();

		while (start <= length) {
			int end = start;

			while (end < length && !isLineBreak(source.charAt(end))) {
				end++;
			}

			// Properties/preprocessor whitespace is ASCII: String.trim also strips
			// every control at or below space, which would let a control-padded
			// directive line land as canonical while an em-space pad misses. Trim
			// the bounds in place; only a kept line is materialised, once.
			int lineStart = start;
			int lineEnd = end;
			while (lineStart < lineEnd && isAsciiWhitespace(source.charAt(lineStart))) {
				lineStart++;
			}
			while (lineEnd > lineStart && isAsciiWhitespace(source.charAt(lineEnd - 1))) {
				lineEnd--;
			}

			if (lineStart < lineEnd) {
				final String trimmed = source.substring(lineStart, lineEnd);
				final String cleaned = cleanLine(trimmed);
				if (!first) {
					out.append('\n');
					if (blankAfterContinuation && !cleaned.isEmpty()
							&& (trimmed.startsWith("#") || isKeyLikeLine(trimmed))) {
						// The preserved blank: the continuation ends here
						// instead of swallowing this line into the value.
						out.append('\n');
					}
				}

				first = false;
				blankAfterContinuation = false;
				previousKeptLineContinues = !trimmed.startsWith("#") && endsWithContinuation(trimmed);
				out.append(cleaned);
			} else if (previousKeptLineContinues) {
				blankAfterContinuation = true;
			}

			// \R matches \r\n as one break, so the \n must not start another empty line.
			if (end < length && source.charAt(end) == '\r' && end + 1 < length && source.charAt(end + 1) == '\n') {
				end++;
			}

			start = end + 1;
		}

		return out.append('\n').toString();
	}

	/** An odd run of trailing backslashes continues the value; an even run is escaped backslashes. */
	private static boolean endsWithContinuation(String line) {
		int backslashes = 0;
		while (backslashes < line.length() && line.charAt(line.length() - 1 - backslashes) == '\\') {
			backslashes++;
		}
		return (backslashes & 1) == 1;
	}

	/**
	 * The key shape IdMap's blank-continuation collapse ends a continuation
	 * before: word characters, dots and dashes, optional blanks, then
	 * {@code =}. Branch text such as {@code minecraft:stone} (the colon
	 * breaks the key shape) is not key-like and stays in the value.
	 */
	private static boolean isKeyLikeLine(String line) {
		int i = 0;
		while (i < line.length()) {
			final char c = line.charAt(i);
			if (!(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9'
					|| c == '_' || c == '.' || c == '-')) {
				break;
			}
			i++;
		}
		if (i == 0) {
			return false;
		}
		while (i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) {
			i++;
		}
		return i < line.length() && line.charAt(i) == '=';
	}

	private static boolean isAsciiWhitespace(char c) {
		return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == 0x0B || c == '\f';
	}

	private static boolean isLineBreak(char c) {
		return c == '\n' || c == '\r' || c == '\u000B' || c == '\f' || c == '\u0085' || c == '\u2028' || c == '\u2029';
	}

	private static String cleanLine(String line) {
		if (line.startsWith("#")) {
			// Whitespace between '#' and the directive name is legal
			// preprocessor spelling and jcpp accepts it, but only the
			// glued spelling was recognised here: "# ifdef" was dropped
			// as a comment while its glued "#else"/"#endif" survived
			// and failed the load, "# define" never defined its macro,
			// and a fully spaced "# if"/"# else"/"# endif" included
			// both branches. Recognise '#', optional whitespace, then a
			// known name at a word boundary; a comment whose first word
			// merely starts with a directive name ("#defineX ...",
			// "#important ...") stays a comment.
			int nameStart = 1;

			while (nameStart < line.length()
					&& (line.charAt(nameStart) == ' ' || line.charAt(nameStart) == '\t')) {
				nameStart++;
			}

			for (String name : DIRECTIVE_NAMES) {
				if (line.startsWith(name, nameStart)) {
					int nameEnd = nameStart + name.length();

					if (nameEnd == line.length() || !isIdentifierPart(line.charAt(nameEnd))) {
						return line;
					}
				}
			}

			return "";
		}

		// A `#` only starts a comment at line start in .properties files; mid-line it is
		// part of the value (e.g. a texture path like textures/lut#2.png). Deleting it
		// silently corrupted such values, so swap it for the passthrough marker jcpp
		// leaves alone and restore it after preprocessing (see process()).
		return line.indexOf('#') < 0 ? line : line.replace("#", HASH_MARKER);
	}

	private static boolean isIdentifierPart(char c) {
		return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_';
	}

	private static List<String> getBooleanValues(ShaderPackOptions shaderPackOptions) {
		List<String> booleanValues = new ArrayList<>();

		shaderPackOptions.getOptionSet().getBooleanOptions().forEach((string, value) -> {
			boolean trueValue = shaderPackOptions.getOptionValues().getBooleanValueOrDefault(string);

			if (trueValue) {
				booleanValues.add(string);
			}
		});

		return booleanValues;
	}

	private static Map<String, String> getStringValues(ShaderPackOptions shaderPackOptions) {
		// LinkedHashMap: iteration feeds the macro list (hence the
		// preprocessed-source cache key digest), the addMacro order and
		// bad-macro warning order, so it must follow getStringOptions()
		// order the way getBooleanValues follows boolean order, not
		// re-scramble it into hash-bucket order.
		Map<String, String> stringValues = new LinkedHashMap<>();

		shaderPackOptions.getOptionSet().getStringOptions().forEach(
				(optionName, value) -> stringValues.put(optionName, shaderPackOptions.getOptionValues().getStringValueOrDefault(optionName)));

		return stringValues;
	}
}

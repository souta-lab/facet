package org.soutalab.facet.shader.shaderpack.option;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.ImmutableSet;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import org.soutalab.facet.core.util.LineSplit;
import org.soutalab.facet.shader.shaderpack.IrisLimits;
import org.soutalab.facet.shader.shaderpack.OptionalBoolean;
import org.soutalab.facet.shader.shaderpack.PackRenderTargetDirectives;
import org.soutalab.facet.shader.shaderpack.PackShadowDirectives;
import org.soutalab.facet.shader.shaderpack.include.AbsolutePackPath;
import org.soutalab.facet.shader.shaderpack.option.values.OptionValues;
import org.soutalab.facet.shader.shaderpack.parsing.ParsedString;
import org.soutalab.facet.shader.shaderpack.transform.line.LineTransform;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * This class encapsulates the source code of a single shader source file along with the
 * corresponding configurable options within the source file.
 * <p>
 * The shader configuration system revolves around a carefully defined way of directly editing
 * shader source files in order to change configuration options. This class handles the first
 * step of that process—discovering configurable options from shader source files—as well as
 * the final step of that process—editing shader source files to apply the modified values
 * of valid configuration options.
 * <p>
 * Intermediate steps of that process include considering the annotated source for all shader
 * source files within a shader pack in order to deduplicate options that are common to multiple
 * source files, and discarding options that are ambiguous between source files. In addition,
 * another step includes loading changed option values from on-disk configuration files.
 * <p>
 * The name "OptionAnnotatedSource" is based on the fact that this class simultaneously
 * stores a snapshot of the shader source code at the time of option discovery, as well
 * as data for each line ("annotations") about the relevant option represented by that
 * line, or alternatively an optional diagnostic message for that line saying why a potential
 * option was not parsed as a valid shader option.
 * <p>
 * Note that for the most part, each line of the file is parsed in isolation from every
 * other line. This means that option conflicts can arise even within the same source file,
 * where option declarations have the same name and type but different default values.
 * The only exception to this isolation is
 * {@link OptionAnnotatedSource#getBooleanDefineReferences() boolean define reference tracking},
 * which is nevertheless still relatively context-free.
 * <p>
 * The data stored within this class is immutable. This ensures that once you have discovered
 * options from a given shader source file, that you may then apply any changed option values
 * without having to re-parse the shader source code for options, and without risking having
 * the shader source code fall out of sync with the annotations.
 */
public final class OptionAnnotatedSource {
	/**
	 * The content of each line within this shader source file.
	 */
	private final ImmutableList<String> lines;

	private final ImmutableMap<Integer, BooleanOption> booleanOptions;
	private final ImmutableMap<Integer, StringOption> stringOptions;

	/**
	 * Optional diagnostic messages for each line. The parser may notice that though a shader pack
	 * author may have intended for a line to be a valid option, Iris might have ignored it due to
	 * a syntax error or some other issue.
	 *
	 * These diagnostic messages provide reasons for why Iris decided to ignore a plausible option
	 * line, as well as hints for how an invalid option line can be modified to be a valid one.
	 */
	private final ImmutableMap<Integer, String> diagnostics;

	/**
	 * Keeps track of references to boolean #define options. Correlates the name of the #define
	 * option to one of the lines it was referenced on.
	 *
	 * References to boolean #define options that happen in plain #if directives are not analyzed
	 * for the purposes of determining whether a boolean #define option is referenced or not, to
	 * match OptiFine behavior. Though this might have originally been an oversight, shader packs
	 * now anticipate this behavior, so it must be replicated here. Since it would be complex to
	 * fully parse #if directives, this also makes the code simpler.
	 *
	 * Note that for the purposes of "confirming" a boolean #define option, it does not matter
	 * where the reference occurs in a given file - only that it is used at least once in the
	 * same "logical file" (that is, a file after all #includes have been processed) as it is
	 * defined. This is because shader config options are parsed as if all #include directives
	 * have already been substituted for the relevant file.
	 */
	// TODO: Use an immutable list type
	private final ImmutableMap<String, IntList> booleanDefineReferences;

	private static final ImmutableSet<String> VALID_CONST_OPTION_NAMES = validConstOptionNames();

	private static ImmutableSet<String> validConstOptionNames() {
		ImmutableSet.Builder<String> names = ImmutableSet.builder();
		// Every name the directive layer reads as a const must be listed
		// here or the option layer rejects the declaration as unrecognized
		// and it can never be configured: the HalfLife spellings beside
		// Halflife (PackDirectives reads both), shadowMapFov and the shadow
		// planes beside shadowDistance (PackShadowDirectives), and the
		// singular shadowcolor/shadowColor mipmap/nearest aliases beside
		// shadowtexMipmap/shadowtexNearest were all missing.
		names.add(
				"shadowMapResolution",
				"shadowMapFov",
				"shadowDistance",
				"shadowNearPlane",
				"shadowFarPlane",
				"shadowDistanceRenderMul",
				"entityShadowDistanceMul",
				"shadowIntervalSize",
				"generateShadowMipmap",
				"generateShadowColorMipmap",
				"shadowHardwareFiltering",
				"shadowtexMipmap",
				"shadowtexNearest",
				"shadowtex0MinMagNearest",
				"shadowtex1MinMagNearest",
				"shadowtexClear",
				"shadowtex0Clear",
				"shadowtex1Clear",
				"shadowcolorMipmap",
				"shadowColorMipmap",
				"shadowcolorNearest",
				"shadowColorNearest",
				"shadowMinMagNearest",
				"shadowcolorMinMagNearest",
				"shadowColorMinMagNearest",
				"voxelDistance",
				"wetnessHalflife",
				"wetnessHalfLife",
				"drynessHalflife",
				"drynessHalfLife",
				"eyeBrightnessHalflife",
				"eyeBrightnessHalfLife",
				"centerDepthHalflife",
				"centerDepthHalfLife",
				"sunPathRotation",
				"ambientOcclusionLevel",
				"superSamplingLevel",
				"noiseTextureResolution"
		);
		// The per-buffer names are generated for every buffer the directive layer
		// reads (PackShadowDirectives walks MAX_SHADOW_COLOR_BUFFERS_IRIS buffers
		// and builds exactly these names). This list used to be written out by hand
		// and stopped at index 1, so a pack declaring e.g. shadowcolor2Mipmap as a
		// configurable const was rejected here while the directive layer read the
		// name - the option could never take effect (BH8-4). Generating the names
		// from the same bound keeps the two layers from drifting apart again.
		for (int i = 0; i < PackShadowDirectives.MAX_SHADOW_COLOR_BUFFERS_IRIS; i++) {
			names.add("shadowHardwareFiltering" + i);
			names.add("shadowtex" + i + "Mipmap");
			names.add("shadowcolor" + i + "Mipmap");
			names.add("shadowColor" + i + "Mipmap");
			names.add("shadowtex" + i + "Nearest");
			names.add("shadow" + i + "MinMagNearest");
			names.add("shadowcolor" + i + "Nearest");
			names.add("shadowColor" + i + "Nearest");
			names.add("shadowColor" + i + "MinMagNearest");
			// The Clear/Format names the directive layer reads for the same
			// buffers (PackShadowDirectives.acceptBufferDirectives, both
			// spellings): without them those declarations were rejected as
			// unrecognized options while their Mipmap/Nearest neighbours
			// were configurable.
			names.add("shadowcolor" + i + "Clear");
			names.add("shadowColor" + i + "Clear");
			names.add("shadowcolor" + i + "Format");
			names.add("shadowColor" + i + "Format");
			names.add("shadowcolor" + i + "MinMagNearest");
		}
		// The colour-buffer names the directive layer reads the same way:
		// PackRenderTargetDirectives registers colortex<i>Format/Clear and
		// the legacy gcolor/gdepth/... spellings, and ProgramDirectives
		// registers colortex<i>MipmapEnabled and its legacy spellings.
		// None of them were listed, so a pack declaring e.g.
		// const int colortex0Format as a configurable const was rejected
		// here while the directive layer read the name. ClearColor is a
		// vec4 and cannot be a configurable option, so it stays unlisted.
		for (int i = 0; i < IrisLimits.MAX_COLOR_BUFFERS; i++) {
			names.add("colortex" + i + "Format");
			names.add("colortex" + i + "Clear");
			names.add("colortex" + i + "MipmapEnabled");
		}
		for (String legacy : PackRenderTargetDirectives.LEGACY_RENDER_TARGETS) {
			names.add(legacy + "Format");
			names.add(legacy + "Clear");
			names.add(legacy + "MipmapEnabled");
		}
		return names.build();
	}

	public OptionAnnotatedSource(final String source) {
		this(ImmutableList.copyOf(splitLines(source)));
	}

	// Package-private pure seat so the contract test judges the split
	// (every Unicode line break, CRLF as one break, trailing empty lines
	// dropped exactly as String.split dropped them) without a pack.
	// Every shader source file is line-split on construction. The ruling
	// and its scan now live in the shared LineSplit primitive, so this
	// caller and the keep-trailing callers judge one break set with one
	// equality corpus instead of re-scanning per file.
	static String[] splitLines(String source) {
		return LineSplit.splitUniversalDropTrailing(source);
	}

	/**
	 * Parses the lines of a shader source file in order to locate valid options from it.
	 */
	public OptionAnnotatedSource(final ImmutableList<String> lines) {
		this.lines = lines;

		AnnotationsBuilder builder = new AnnotationsBuilder();

		for (int index = 0; index < lines.size(); index++) {
			String line = lines.get(index);
			parseLine(builder, index, line);
		}

		this.booleanOptions = builder.booleanOptions.build();
		this.stringOptions = builder.stringOptions.build();
		this.diagnostics = builder.diagnostics.build();
		this.booleanDefineReferences = ImmutableMap.copyOf(builder.booleanDefineReferences);
	}

	private static void parseLine(AnnotationsBuilder builder, int index, String lineText) {
		// Check to see if this line contains anything of interest before we try to parse it.
		if (!lineText.contains("#") && !lineText.contains("const")) {
			// Nothing of interest.
			return;
		}

		// Parse the trimmed form of the line to ignore indentation and trailing whitespace.
		// Whitespace between '#' and the directive name is legal GLSL
		// preprocessor spelling ("# define BLOOM", "# ifdef BLOOM",
		// "//# define FOG"): collapse it to the glued spelling for
		// discovery only, so every check below (and the diagnostics)
		// runs exactly as for the glued form. The stored line keeps
		// its original spelling, so toggling a spaced boolean define
		// only adds or removes the leading comment.
		ParsedString line = new ParsedString(normalizeSpacedDirective(trimAsciiLineWhitespace(lineText)));

		if (line.takeLiteral("#ifdef") || line.takeLiteral("#ifndef")) {
			// The presence of #ifdef and #ifndef directives is used to determine whether a given
			// boolean option should be recognized as a configurable option.
			//
			// As noted above, #if and #elif directives are not checked even though they may also
			// contain references.
			parseIfdef(builder, index, line);
		} else if (line.takeLiteral("const")) {
			parseConst(builder, index, line);
		} else if (line.currentlyContains("#define")) {
			parseDefineOption(builder, index, line);
		}
	}

	/**
	 * The line with a spaced directive head collapsed to the glued
	 * spelling: an optional leading {@code //} comment, optional
	 * whitespace, {@code #}, whitespace, then {@code define},
	 * {@code ifdef} or {@code ifndef} at a word boundary. Anything
	 * else (including lookalikes such as {@code # defineX}) is
	 * returned unchanged.
	 */
	private static String normalizeSpacedDirective(String line) {
		int index = 0;
		if (line.startsWith("//")) {
			while (index < line.length() && line.charAt(index) == '/') {
				index++;
			}
			while (index < line.length() && isAsciiWhitespace(line.charAt(index))) {
				index++;
			}
		}
		if (index >= line.length() || line.charAt(index) != '#') {
			return line;
		}
		int nameStart = index + 1;
		while (nameStart < line.length() && isAsciiWhitespace(line.charAt(nameStart))) {
			nameStart++;
		}
		if (nameStart == index + 1) {
			// Already glued (or a bare '#'): nothing to collapse.
			return line;
		}
		for (String name : new String[]{"define", "ifdef", "ifndef"}) {
			if (line.startsWith(name, nameStart)) {
				int after = nameStart + name.length();
				if (after == line.length() || isAsciiWhitespace(line.charAt(after))) {
					return line.substring(0, index) + "#" + line.substring(nameStart);
				}
			}
		}
		return line;
	}

	// GLSL whitespace is ASCII (space/tab/CR/LF/VT/FF).
	// Character.isWhitespace also accepts Unicode spaces and the
	// FS-GS-RS-US controls, so a spaced directive head no shader
	// line can write ("#<em-space>define", "//<ideographic># define")
	// collapsed to the glued spelling and landed as a genuine
	// option or reference.
	private static boolean isAsciiWhitespace(char character) {
		return character == ' '
				|| character == '\t'
				|| character == '\r'
				|| character == '\n'
				|| character == '\u000b'
				|| character == '\f';
	}

	private static void parseIfdef(AnnotationsBuilder builder, int index, ParsedString line) {
		if (!line.takeSomeWhitespace()) {
			return;
		}

		String name = line.takeWord();

		// A digit-leading name is not a GLSL identifier, so it cannot
		// reference a boolean define option (see parseDefineOption).
		if (name != null && Character.isDigit(name.charAt(0))) {
			return;
		}

		line.takeSomeWhitespace();

		// A trailing comment is not a second token: "#ifdef BLOOM // toggle" still
		// references BLOOM, as the define lines (which accept a trailing comment) do.
		if (name == null || !onlyComments(line.takeRest())) {
			return;
		}

		builder.booleanDefineReferences
				.computeIfAbsent(name, n -> new IntArrayList()).add(index);
	}

	/** Whether {@code rest} is empty or only {@code //} and {@code /* *}{@code /} comments. */
	private static boolean onlyComments(String rest) {
		String text = trimAsciiLineWhitespace(rest);

		while (!text.isEmpty()) {
			if (text.startsWith("//")) {
				return true;
			}
			if (!text.startsWith("/*")) {
				return false;
			}
			int close = text.indexOf("*/", 2);
			if (close < 0) {
				return false;
			}
			text = trimAsciiLineWhitespace(text.substring(close + 2));
		}

		return true;
	}

	private static void parseConst(AnnotationsBuilder builder, int index, ParsedString line) {
		// const is already taken.

		if (!line.takeSomeWhitespace()) {
			builder.diagnostics.put(index, "Expected whitespace after const and before type declaration");
			return;
		}

		boolean isString;

		if (line.takeLiteral("int") || line.takeLiteral("float")) {
			isString = true;
		} else if (line.takeLiteral("bool")) {
			isString = false;
		} else {
			builder.diagnostics.put(index, "Unexpected type declaration after const. " +
					"Expected int, float, or bool. " +
					"Vector const declarations cannot be configured using shader options.");
			return;
		}

		if (!line.takeSomeWhitespace()) {
			builder.diagnostics.put(index, "Expected whitespace after type declaration.");
			return;
		}

		String name = line.takeWord();

		if (name == null) {
			builder.diagnostics.put(index, "Expected name of option after type declaration, " +
					"but an unexpected character was detected first.");
			return;
		}

		line.takeSomeWhitespace();

		if (!line.takeLiteral("=")) {
			builder.diagnostics.put(index, "Unexpected characters before equals sign in const declaration.");
			return;
		}

		line.takeSomeWhitespace();

		String value = line.takeWordOrNumber();

		if (value == null) {
			builder.diagnostics.put(index, "Unexpected non-whitespace characters after equals sign");
			return;
		}

		line.takeSomeWhitespace();

		if (!line.takeLiteral(";")) {
			builder.diagnostics.put(index, "Value between the equals sign and the semicolon wasn't parsed as a valid word or number.");
			return;
		}

		line.takeSomeWhitespace();

		String comment;

		if (line.takeComments()) {
			comment = trimAsciiLineWhitespace(line.takeRest());
		} else if (!line.isEnd()) {
			builder.diagnostics.put(index, "Unexpected non-whitespace characters outside of comment after semicolon");
			return;
		} else {
			comment = null;
		}

		if (!isString) {
			boolean booleanValue;

			if ("true".equals(value)) {
				booleanValue = true;
			} else if ("false".equals(value)) {
				booleanValue = false;
			} else {
				builder.diagnostics.put(index, "Expected true or false as the value of a boolean const option, but got "
						+ value + ".");
				return;
			}

			if (!VALID_CONST_OPTION_NAMES.contains(name)) {
				builder.diagnostics.put(index, "This was a valid const boolean option declaration, but " + name +
						" was not recognized as being a name of one of the configurable const options.");
				return;
			}

			builder.booleanOptions.put(index, new BooleanOption(OptionType.CONST, name, comment, booleanValue));
			return;
		}

		if (!VALID_CONST_OPTION_NAMES.contains(name)) {
			builder.diagnostics.put(index, "This was a valid const option declaration, but " + name +
					" was not recognized as being a name of one of the configurable const options.");
			return;
		}

		StringOption option = StringOption.create(OptionType.CONST, name, comment, value);

		if (option != null) {
			builder.stringOptions.put(index, option);
		} else {
			builder.diagnostics.put(index, "Ignoring this const option because it is missing an allowed values list" +
					"in a comment, but is not a boolean const option.");
		}
	}

	private static void parseDefineOption(AnnotationsBuilder builder, int index, ParsedString line) {
		// Remove the leading comment for processing.
		boolean hasLeadingComment = line.takeComments();

		// allow but do not require whitespace between comments and #define
		line.takeSomeWhitespace();

		if (!line.takeLiteral("#define")) {
			builder.diagnostics.put(index,
					"This line contains an occurrence of \"#define\" " +
							"but it wasn't in a place we expected, ignoring it.");
			return;
		}

		if (!line.takeSomeWhitespace()) {
			builder.diagnostics.put(index,
					"This line properly starts with a #define statement but doesn't have " +
							"any whitespace characters after the #define.");
			return;
		}

		String name = line.takeWord();

		if (name == null) {
			builder.diagnostics.put(index,
					"Invalid syntax after #define directive. " +
							"No alphanumeric or underscore characters detected.");
			return;
		}

		// A digit-leading name (123ABC) is not a GLSL identifier: the
		// define cannot be referenced as a macro, but takeWord accepted
		// it and a matching #ifdef 123ABC confirmed a phantom boolean
		// menu option. Refuse it like the other invalid names; names
		// containing digits after the first character are unchanged.
		if (Character.isDigit(name.charAt(0))) {
			builder.diagnostics.put(index,
					"Invalid syntax after #define directive. " +
							"Option names cannot start with a digit.");
			return;
		}

		// Maybe take some whitespace
		boolean tookWhitespace = line.takeSomeWhitespace();

		if (line.isEnd()) {
			// Plain define directive without a comment.
			builder.booleanOptions.put(index, new BooleanOption(OptionType.DEFINE, name, null, !hasLeadingComment));
			return;
		}

		if (line.takeComments()) {
			// Note that this is a bare comment, we don't need to look for the allowed values part.
			// Obviously that part isn't necessary since boolean options only have two possible
			// values (true and false)
			String comment = trimAsciiLineWhitespace(line.takeRest());

			builder.booleanOptions.put(index, new BooleanOption(OptionType.DEFINE, name, comment, !hasLeadingComment));
			return;
		} else if (!tookWhitespace) {
			// Invalid syntax.
			builder.diagnostics.put(index,
					"Invalid syntax after #define directive. Only alphanumeric or underscore " +
							"characters are allowed in option names.");

			return;
		}

		if (hasLeadingComment) {
			builder.diagnostics.put(index,
					"Ignoring potential non-boolean #define option since it has a leading comment. " +
							"Leading comments (//) are only allowed on boolean #define options.");
			return;
		}

		String value = line.takeWordOrNumber();

		if (value == null) {
			builder.diagnostics.put(index, "Ignoring this #define directive because it doesn't appear to be a boolean #define, " +
					"and its potential value wasn't a valid number or a valid word.");
			return;
		}

		tookWhitespace = line.takeSomeWhitespace();

		if (line.isEnd()) {
			builder.diagnostics.put(index, "Ignoring this #define because it doesn't have a comment containing" +
					" a list of allowed values afterwards, but it has a value so is therefore not a boolean.");
			return;
		} else if (!tookWhitespace) {
			if (!line.takeComments()) {
				builder.diagnostics.put(index,
					"Invalid syntax after value #define directive. " +
						"Invalid characters after number or word.");
				return;
			}
		} else if (!line.takeComments()) {
			builder.diagnostics.put(index,
					"Invalid syntax after value #define directive. " +
							"Only comments may come after the value.");
			return;
		}

		String comment = trimAsciiLineWhitespace(line.takeRest());

		StringOption option = StringOption.create(OptionType.DEFINE, name, comment, value);

		if (option == null) {
			builder.diagnostics.put(index, "Ignoring this #define because it is missing an allowed values list" +
					"in a comment, but is not a boolean define.");
			return;
		}

		builder.stringOptions.put(index, option);

		/*
	    //#define   SHADOWS // Whether shadows are enabled
		SHADOWS // Whether shadows are enabled
		// Whether shadows are enabled
		Whether shadows are enabled



		#define OPTION 0.5 // A test option
		OPTION 0.5 // A test option
		0.5 // A test option
		*/
	}

	public ImmutableMap<Integer, BooleanOption> getBooleanOptions() {
		return booleanOptions;
	}

	public ImmutableMap<Integer, StringOption> getStringOptions() {
		return stringOptions;
	}

	public ImmutableMap<Integer, String> getDiagnostics() {
		return diagnostics;
	}

	public ImmutableMap<String, IntList> getBooleanDefineReferences() {
		return booleanDefineReferences;
	}

	public OptionSet getOptionSet(AbsolutePackPath filePath, Set<String> booleanDefineReferences) {
		OptionSet.Builder builder = OptionSet.builder();

		booleanOptions.forEach((lineIndex, option) -> {
			// Reference confirmation gates boolean #define options only; a
			// const bool is used as a variable and is never #ifdef-tested.
			if (option.getType() == OptionType.CONST
					|| booleanDefineReferences.contains(option.getName())) {
				OptionLocation location = new OptionLocation(filePath, lineIndex);
				builder.addBooleanOption(location, option);
			}
		});

		stringOptions.forEach((lineIndex, option) -> {
			OptionLocation location = new OptionLocation(filePath, lineIndex);
			builder.addStringOption(location, option);
		});

		return builder.build();
	}

	public LineTransform asTransform(OptionValues values) {
		return (index, line) -> edit(values, index, line);
	}

	public String apply(OptionValues values) {
		StringBuilder source = new StringBuilder();

		for (int index = 0; index < lines.size(); index++) {
			source.append(edit(values, index, lines.get(index)));
			source.append('\n');
		}

		return source.toString();
	}

	private String edit(OptionValues values, int index, String existing) {
		// See if it's a boolean option
		BooleanOption booleanOption = booleanOptions.get(index);

		if (booleanOption != null) {
			OptionalBoolean value = values.getBooleanValue(booleanOption.getName());
			if (booleanOption.getType() == OptionType.DEFINE) {
				return setBooleanDefineValue(existing, value, booleanOption.getDefaultValue());
			} else if (booleanOption.getType() == OptionType.CONST) {
				if (value != OptionalBoolean.DEFAULT) {
					// Value will never be default here, but we're using orElse just to get a normal boolean out of it.
					return editConst(existing, Boolean.toString(booleanOption.getDefaultValue()), Boolean.toString(value.orElse(booleanOption.getDefaultValue())));
				} else {
					return existing;
				}
			} else {
				throw new AssertionError("Unknown option type " + booleanOption.getType());
			}
		}

		StringOption stringOption = stringOptions.get(index);

		if (stringOption != null) {
			return values.getStringValue(stringOption.getName()).map(value -> {
				if (stringOption.getType() == OptionType.DEFINE) {
					return "#define " + stringOption.getName() + " " + value + " // OptionAnnotatedSource: Changed option";
				} else if (stringOption.getType() == OptionType.CONST) {
					return editConst(existing, stringOption.getDefaultValue(), value);
				} else {
					throw new AssertionError("Unknown option type " + stringOption.getType());
				}
			}).orElse(existing);
		}

		return existing;
	}

	private String editConst(String line, String currentValue, String newValue) {
		int equalsIndex = line.indexOf('=');

		if (equalsIndex == -1) {
			// This shouldn't be possible.
			throw new IllegalStateException();
		}

		String firstPart = line.substring(0, equalsIndex);
		String secondPart = line.substring(equalsIndex);

		// The pattern was Pattern.quote(currentValue) with a
		// quoteReplacement(newValue) replacement: a literal first-occurrence
		// replacement that String.replaceFirst recompiled as a regex on
		// every const option line of every annotated file whenever option
		// values are applied. Scanning for the literal text gives the same
		// result, metacharacters in either value included, and an empty
		// currentValue still inserts at the start exactly as the quoted
		// empty pattern matched there. No occurrence leaves the text
		// unchanged, as replaceFirst did.
		int valueIndex = secondPart.indexOf(currentValue);
		if (valueIndex >= 0) {
			secondPart = secondPart.substring(0, valueIndex) + newValue
					+ secondPart.substring(valueIndex + currentValue.length());
		}

		return firstPart + secondPart;
	}

	// GLSL whitespace is ASCII (space/tab/CR/LF/VT/FF). String.trim
	// also strips the FS-GS-RS-US controls and every other control at
	// or below space, so a control-padded line ("<FS>#define BLOOM",
	// "#define BLOOM<US>", "#ifdef BLOOM <FS>// toggle") landed as a
	// genuine option or reference no shader line can write. The
	// line-level trims (whole line, trailing-comment rest, leading
	// comment check) therefore strip ASCII whitespace only, and so
	// do the comment-description trims beside them: String.trim
	// there stripped a control pad off a description so it landed
	// as the canonical text. The helper name is
	// distinct from the spaced-directive seat's (#3651) so the two
	// changes do not clash when both land.
	private static String trimAsciiLineWhitespace(String value) {
		int start = 0;
		int end = value.length();
		while (start < end && isAsciiLineWhitespace(value.charAt(start))) {
			start += 1;
		}
		while (end > start && isAsciiLineWhitespace(value.charAt(end - 1))) {
			end -= 1;
		}
		return value.substring(start, end);
	}

	private static boolean isAsciiLineWhitespace(char character) {
		return character == ' '
				|| character == '\t'
				|| character == '\r'
				|| character == '\n'
				|| character == '\u000b'
				|| character == '\f';
	}

	private static boolean hasLeadingComment(String line) {
		return trimAsciiLineWhitespace(line).startsWith("//");
	}

	private static String removeLeadingComment(String line) {
		ParsedString parsed = new ParsedString(line);

		parsed.takeSomeWhitespace();
		parsed.takeComments();

		return parsed.takeRest();
	}

	private static String setBooleanDefineValue(String line, OptionalBoolean newValue, boolean defaultValue) {
		if (hasLeadingComment(line) && newValue.orElse(defaultValue)) {
			return removeLeadingComment(line);
		} else if (!newValue.orElse(defaultValue)) {
			return "//" + line;
		} else {
			return line;
		}
	}

	private static class AnnotationsBuilder {
		private final ImmutableMap.Builder<Integer, BooleanOption> booleanOptions;
		private final ImmutableMap.Builder<Integer, StringOption> stringOptions;
		private final ImmutableMap.Builder<Integer, String> diagnostics;
		private final Map<String, IntList> booleanDefineReferences;

		private AnnotationsBuilder() {
			booleanOptions = ImmutableMap.builder();
			stringOptions = ImmutableMap.builder();
			diagnostics = ImmutableMap.builder();
			booleanDefineReferences = new HashMap<>();
		}
	}
}

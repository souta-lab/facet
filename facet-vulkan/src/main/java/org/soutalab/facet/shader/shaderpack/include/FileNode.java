package org.soutalab.facet.shader.shaderpack.include;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import org.soutalab.facet.shader.ShaderLogger;
import org.soutalab.facet.shader.shaderpack.transform.line.LineTransform;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

public class FileNode {
	/** Total malformed #include lines rejected across all parsed files (issue #433). */
	private static final AtomicLong MALFORMED_INCLUDE_LINES = new AtomicLong();

	private final AbsolutePackPath path;
	private final ImmutableList<String> lines;
	private final ImmutableMap<Integer, AbsolutePackPath> includes;
	private final int malformedIncludeLines;

	// NB: The caller is responsible for ensuring that the includes map
	//     is in sync with the lines list.
	private FileNode(AbsolutePackPath path, ImmutableList<String> lines,
					 ImmutableMap<Integer, AbsolutePackPath> includes, int malformedIncludeLines) {
		this.path = path;
		this.lines = lines;
		this.includes = includes;
		this.malformedIncludeLines = malformedIncludeLines;
	}

	public FileNode(AbsolutePackPath path, ImmutableList<String> lines) {
		// The include graph only ever hands over a queued pack path
		// with the lines it just read for it. Refuse a null table
		// here, naming it, instead of dying unnamed on the first
		// dereference below.
		this.path = Objects.requireNonNull(path, "path");
		this.lines = Objects.requireNonNull(lines, "lines");

		AbsolutePackPath currentDirectory = path.parent().orElseThrow(
				() -> new IllegalArgumentException("Not a valid shader file name: " + path));

		IncludeParse parse = findIncludes(currentDirectory, lines);
		this.includes = parse.includes();
		this.malformedIncludeLines = parse.malformedLines();

		if (this.malformedIncludeLines > 0) {
			MALFORMED_INCLUDE_LINES.addAndGet(this.malformedIncludeLines);
			ShaderLogger.LOGGER.warn("shader pack file {} has {} malformed #include line(s); "
					+ "those directives were dropped", path.getPathString(), this.malformedIncludeLines);
		}
	}

	public static long malformedIncludeLineCount() {
		return MALFORMED_INCLUDE_LINES.get();
	}

	/** Malformed #include lines dropped while parsing this file (counted, never thrown). */
	public int getMalformedIncludeLines() {
		return malformedIncludeLines;
	}

	public AbsolutePackPath getPath() {
		return path;
	}

	public ImmutableList<String> getLines() {
		return lines;
	}

	public ImmutableMap<Integer, AbsolutePackPath> getIncludes() {
		return includes;
	}

	public FileNode map(LineTransform transform) {
		// Refuse by name before the loop: an empty file never
		// dereferenced a null transform and silently mapped to a
		// copy of itself, while a file with lines died unnamed on
		// the same call - whether a missing transform was an error
		// depended on file emptiness.
		Objects.requireNonNull(transform, "transform");
		ImmutableList.Builder<String> newLines = ImmutableList.builder();
		int index = 0;

		for (String line : lines) {
			String transformedLine = transform.transform(index, line);

			if (includes.containsKey(index)) {
				if (!Objects.equals(line, transformedLine)) {
					throw new IllegalStateException("Attempted to modify an #include line in LineTransform.");
				}
			}

			newLines.add(transformedLine);
			index += 1;
		}

		return new FileNode(path, newLines.build(), includes, malformedIncludeLines);
	}

	private record IncludeParse(ImmutableMap<Integer, AbsolutePackPath> includes, int malformedLines) {}

	/**
	 * Parses {@code #include} directives. Whitespace between {@code #} and
	 * the directive name is legal preprocessor spelling ({@code # include "x"}),
	 * as in the other directive layers. The directive word must be followed by
	 * whitespace, a quote, or end-of-line, so lookalike lines such as {@code #included}
	 * are not includes at all. The quoted form ({@code #include "x"}, the no-space
	 * {@code #include"x"}, and tab-separated forms) and the legacy bare form are
	 * accepted; a lone directive, an empty target, or a one-sided quote is malformed:
	 * the line is counted and dropped instead of throwing or resolving a corrupt path.
	 */
	private static IncludeParse findIncludes(AbsolutePackPath currentDirectory,
											 ImmutableList<String> lines) {
		ImmutableMap.Builder<Integer, AbsolutePackPath> foundIncludes = ImmutableMap.builder();
		int malformed = 0;
		boolean inBlockComment = false;

		for (int i = 0; i < lines.size(); i++) {
			// A directive at the head of a line inside a multi-line block
			// comment is commented out, not an include: expanding it
			// pulled in a file the pack disabled (or failed the load
			// when that file no longer ships). Track the block-comment
			// state across lines; only the text after any leading block
			// comment closes is live, malformed count included - the
			// commented text is prose. A block comment is whitespace
			// before the directive, so /* note */ #include "x" and a
			// multi-line comment closing before #include on its last
			// line are live directives, while code or a line comment
			// before the # still is not one.
			boolean lineStartsInBlockComment = inBlockComment;
			inBlockComment = blockCommentStateAfter(lines.get(i), inBlockComment);

			String line = directiveLine(lines.get(i), lineStartsInBlockComment);

			if (line == null) {
				continue;
			}

			if (!line.startsWith("#")) {
				continue;
			}

			// Optional whitespace between '#' and the directive name.
			int nameStart = 1;
			while (nameStart < line.length() && isAsciiWhitespace(line.charAt(nameStart))) {
				nameStart++;
			}

			if (!line.startsWith("include", nameStart)) {
				continue;
			}

			int afterName = nameStart + "include".length();

			if (line.length() > afterName) {
				char next = line.charAt(afterName);

				if (!isAsciiWhitespace(next) && next != '"') {
					if (isNonAsciiPadding(next)) {
						// Control/Unicode padding after the name: malformed,
						// not a lookalike directive and not an include.
						malformed++;
					}
					// A different directive that merely starts with "#include".
					continue;
				}
			}

			String target = asciiTrim(line.substring(afterName));

			if (target.isEmpty()) {
				malformed++;
				continue;
			}

			// GLSL whitespace is ASCII: a target still padded with a
			// control or Unicode whitespace after the ASCII trim is
			// malformed, not a path to resolve verbatim.
			if (isNonAsciiPadding(target.charAt(0))
					|| isNonAsciiPadding(target.charAt(target.length() - 1))) {
				malformed++;
				continue;
			}

			if (target.startsWith("\"")) {
				int closeQuote = target.indexOf('"', 1);
				if (closeQuote < 0) {
					// Opening quote without its closing quote.
					malformed++;
					continue;
				}
				String trailing = asciiTrim(target.substring(closeQuote + 1));
				if (!trailing.isEmpty() && !trailing.startsWith("//") && !trailing.startsWith("/*")) {
					malformed++;
					continue;
				}
				target = target.substring(1, closeQuote);
			} else if (target.endsWith("\"")) {
				// Closing quote without its opening quote.
				malformed++;
				continue;
			}

			if (target.isEmpty()) {
				malformed++;
				continue;
			}

			foundIncludes.put(i, currentDirectory.resolve(target));
		}

		return new IncludeParse(foundIncludes.build(), malformed);
	}

	/**
	 * Whether {@code line} ends inside a block comment, given the state
	 * it starts in. A {@code //} comment runs to end of line, so a
	 * {@code /*} inside one opens nothing; a {@code //} inside a block
	 * comment closes nothing. Quoted spans are skipped so a
	 * {@code /*} inside an include path ({@code #include "lib/*x.glsl"})
	 * opens no comment either; GLSL has no other quoted text.
	 */
	private static boolean blockCommentStateAfter(String line, boolean inBlockComment) {
		int i = 0;
		while (i < line.length()) {
			if (inBlockComment) {
				if (line.startsWith("*/", i)) {
					inBlockComment = false;
					i += 2;
				} else {
					i++;
				}
			} else if (line.startsWith("//", i)) {
				break;
			} else if (line.startsWith("/*", i)) {
				inBlockComment = true;
				i += 2;
			} else if (line.charAt(i) == '"') {
				int closeQuote = line.indexOf('"', i + 1);
				if (closeQuote < 0) {
					break;
				}
				i = closeQuote + 1;
			} else {
				i++;
			}
		}
		return inBlockComment;
	}


	/**
	 * The live text of a line once leading block comments are removed,
	 * or {@code null} when the whole line is comment. A line starting
	 * inside a multi-line block comment is live only after its closing
	 * {@code *}{@code /}; a line starting outside one may still open
	 * with closed block comments before the directive. Anything else
	 * (code, a line comment) is returned as written for the caller to
	 * refuse as a non-directive.
	 */
	private static String directiveLine(String line, boolean startsInBlockComment) {
		String rest = line;

		if (startsInBlockComment) {
			int close = rest.indexOf("*/");

			if (close < 0) {
				return null;
			}

			rest = rest.substring(close + 2);
		}

		while (true) {
			rest = asciiTrim(rest);

			if (!rest.startsWith("/*")) {
				return rest;
			}

			int close = rest.indexOf("*/", 2);

			if (close < 0) {
				return null;
			}

			rest = rest.substring(close + 2);
		}
	}

	private static boolean isAsciiWhitespace(char c) {
		return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '\u000B' || c == '\f';
	}

	private static boolean isNonAsciiPadding(char c) {
		return c <= ' ' || Character.isWhitespace(c);
	}

	private static String asciiTrim(String value) {
		int start = 0;
		int end = value.length();
		while (start < end && isAsciiWhitespace(value.charAt(start))) {
			start++;
		}
		while (end > start && isAsciiWhitespace(value.charAt(end - 1))) {
			end--;
		}
		return value.substring(start, end);
	}
}

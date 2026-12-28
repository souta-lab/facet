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

			// Scan the directive on its bounds in the line as read:
			// trimming a copy out of every line of every shader file,
			// then cutting the target and any trailing comment out of
			// that copy, allocated several strings per line only to
			// compare and resolve them. Only the resolved target
			// below is materialised, once.
			String line = lines.get(i);
			long bounds = directiveBounds(line, lineStartsInBlockComment);

			if (bounds < 0) {
				continue;
			}

			int start = (int) (bounds >> 32);
			int end = (int) bounds;

			if (start >= end || line.charAt(start) != '#') {
				continue;
			}

			// Optional whitespace between '#' and the directive name.
			int nameStart = start + 1;
			while (nameStart < end && isAsciiWhitespace(line.charAt(nameStart))) {
				nameStart++;
			}

			if (end - nameStart < "include".length()
					|| !line.regionMatches(nameStart, "include", 0, "include".length())) {
				continue;
			}

			int afterName = nameStart + "include".length();

			if (end > afterName) {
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

			int targetStart = trimStart(line, afterName, end);
			int targetEnd = trimEnd(line, targetStart, end);

			if (targetStart >= targetEnd) {
				malformed++;
				continue;
			}

			// GLSL whitespace is ASCII: a target still padded with a
			// control or Unicode whitespace after the ASCII trim is
			// malformed, not a path to resolve verbatim.
			if (isNonAsciiPadding(line.charAt(targetStart))
					|| isNonAsciiPadding(line.charAt(targetEnd - 1))) {
				malformed++;
				continue;
			}

			if (line.charAt(targetStart) == '"') {
				int closeQuote = line.indexOf('"', targetStart + 1);
				if (closeQuote < 0 || closeQuote >= targetEnd) {
					// Opening quote without its closing quote.
					malformed++;
					continue;
				}
				int trailingStart = trimStart(line, closeQuote + 1, targetEnd);
				int trailingEnd = trimEnd(line, trailingStart, targetEnd);
				if (trailingStart < trailingEnd
						&& !startsWith(line, trailingStart, trailingEnd, "//")
						&& !startsWith(line, trailingStart, trailingEnd, "/*")) {
					malformed++;
					continue;
				}
				targetStart++;
				targetEnd = closeQuote;
			} else if (line.charAt(targetEnd - 1) == '"') {
				// Closing quote without its opening quote.
				malformed++;
				continue;
			}

			if (targetStart >= targetEnd) {
				malformed++;
				continue;
			}

			foundIncludes.put(i, currentDirectory.resolve(line.substring(targetStart, targetEnd)));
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
		// Most shader lines carry no comment token at all, and this ran
		// a startsWith pair at every character of every line to learn
		// that. Outside a block comment, no '/' means nothing can open
		// or line-comment; inside one, no "*/" means it cannot close,
		// and the first "*/" is the close (block comments do not nest
		// and quotes inside one are prose), so the scan can start
		// after it. Outside, the text before the first '/' is inert
		// unless a quote opens before it, so a far first '/' lets the
		// scan start there; token-bearing lines otherwise keep the
		// exact scan below, quoted spans included.
		int i = 0;

		if (inBlockComment) {
			int close = line.indexOf("*/");

			if (close < 0) {
				return true;
			}

			i = close + 2;
			inBlockComment = false;
		} else {
			int slash = line.indexOf('/');

			if (slash < 0) {
				return false;
			}

			if (slash >= 8) {
				int quote = line.indexOf('"');

				if (quote < 0 || quote > slash) {
					i = slash;
				}
			}
		}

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
	 * The bounds of the live text of a line once leading block comments
	 * are removed, packed as {@code start << 32 | end}, or {@code -1}
	 * when the whole line is comment. A line starting inside a
	 * multi-line block comment is live only after its closing
	 * {@code *}{@code /}; a line starting outside one may still open
	 * with closed block comments before the directive. Anything else
	 * (code, a line comment) keeps its bounds as written for the caller
	 * to refuse as a non-directive. The bounds are ASCII-trimmed, as
	 * the trimmed copy this replaces was.
	 */
	private static long directiveBounds(String line, boolean startsInBlockComment) {
		int start = 0;
		int end = line.length();

		if (startsInBlockComment) {
			int close = line.indexOf("*/");

			if (close < 0) {
				return -1;
			}

			start = close + 2;
		}

		while (true) {
			start = trimStart(line, start, end);
			end = trimEnd(line, start, end);

			if (!startsWith(line, start, end, "/*")) {
				return ((long) start << 32) | (end & 0xffffffffL);
			}

			int close = line.indexOf("*/", start + 2);

			if (close < 0 || close >= end) {
				return -1;
			}

			start = close + 2;
		}
	}

	private static boolean startsWith(String line, int start, int end, String prefix) {
		return end - start >= prefix.length()
				&& line.regionMatches(start, prefix, 0, prefix.length());
	}

	private static boolean isAsciiWhitespace(char c) {
		return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '\u000B' || c == '\f';
	}

	private static boolean isNonAsciiPadding(char c) {
		return c <= ' ' || Character.isWhitespace(c);
	}

	/** First index at or after {@code start} that is not ASCII whitespace, capped at {@code end}. */
	private static int trimStart(String value, int start, int end) {
		while (start < end && isAsciiWhitespace(value.charAt(start))) {
			start++;
		}
		return start;
	}

	/** One past the last index before {@code end} that is not ASCII whitespace, floored at {@code start}. */
	private static int trimEnd(String value, int start, int end) {
		while (end > start && isAsciiWhitespace(value.charAt(end - 1))) {
			end--;
		}
		return end;
	}
}
